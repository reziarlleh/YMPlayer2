package dev.petrov.ymplayer2.yandex

import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime

/** Account playback progress is independent of the bookshelf, music likes and audio downloads. */
class YandexBookListening(
    private val music: YandexMusicApi,
    private val books: YandexAudiobooks,
) : BookListeningApi {
    private suspend fun <T> account(owner: BookOwner, action: suspend (String) -> T): T =
        music.account(owner.profileId) { token, uid ->
            if (uid != owner.accountId) throw MusicException(MusicFailure.SIGN_IN)
            action(token)
        }

    override suspend fun sync(owner: BookOwner, cursor: String?): BookProgressPage = account(owner) { token ->
        val body = JSONObject().put("lastSyncTimestamp", cursor ?: "1970-01-01T00:00:00.000Z")
            .put("trackStreams", JSONArray())
        val result = music.api(token, "/streams/progress/sync", json = body) as JSONObject
        withContext(Dispatchers.Default) {
            val next = result.getString("lastSyncTimestamp")
            require(instant(next) != null)
            val rows = result.optJSONArray("trackStreams")
            require(rows != null || result.isNull("trackStreams"))
            val points = rows?.objects().orEmpty().mapNotNull { row ->
                val id = row.optString("trackId").bookTrackId().takeIf { it.matches(TRACK) } ?: return@mapNotNull null
                // Never advance past a chapter whose server timestamp we could not read.
                val time = instant(row.optString("timestamp")) ?: throw MusicException(MusicFailure.RESPONSE)
                val length = row.optDouble("trackLengthSec", 0.0).toInt().coerceAtLeast(0)
                val seconds = row.optDouble("positionSec", 0.0).toInt().coerceAtLeast(0)
                BookChapterPoint(id, seconds, length, row.optBoolean("finished"), time)
            }
            if (rows != null && rows.length() > 0 && points.isEmpty()) throw MusicException(MusicFailure.RESPONSE)
            BookProgressPage(next, points)
        }
    }

    override suspend fun write(owner: BookOwner, point: BookChapterPoint) = account(owner) { token ->
        require(point.id.matches(TRACK))
        val command = when (point.pending) {
            ChapterEdit.FINISHED -> "mark-finished?trackId=${point.id}"
            ChapterEdit.UNFINISHED -> "mark-unfinished?trackId=${point.id}"
            ChapterEdit.POSITION -> {
                val time = URLEncoder.encode(Instant.ofEpochMilli(point.updatedAt).toString(), "UTF-8")
                "save-current?trackId=${point.id}&positionSec=${point.seconds}&trackLengthSec=${point.length}" +
                    "&finished=${point.finished}&timestamp=$time"
            }
            null -> return@account
        }
        music.acknowledge(token, "/streams/progress/$command", emptyList())
    }

    override suspend fun report(owner: BookOwner, point: BookChapterPoint) = account(owner) { token ->
        val play = point.play ?: return@account
        require(point.id.matches(TRACK) && play.album.matches(TRACK))
        val event = JSONObject().put("from", "album").put("context", "album").put("contextItem", play.album)
            .put("playId", play.playId).put("trackId", point.id).put("albumId", play.album)
            .put("timestamp", Instant.ofEpochMilli(point.updatedAt).toString())
            .put("startTimestamp", Instant.ofEpochMilli(play.startedAt).toString())
            .put("startPositionSeconds", play.start).put("endPositionSeconds", point.seconds)
            .put("totalPlayedSeconds", play.heard).put("trackLengthSeconds", point.length)
            .put("pause", play.paused)
        val now = URLEncoder.encode(Instant.now().toString(), "UTF-8")
        music.acknowledge(token, "/plays?clientNow=$now", JSONObject().put("plays", JSONArray().put(event)))
    }

    override suspend fun lastBook(owner: BookOwner): BookContinuation? = account(owner) { token ->
        val result = music.api(token, "/landing-blocks/non-music/continue-listen?type=ALL") as JSONObject
        val data = result.optJSONObject("lastPlayed")?.optJSONObject("data") ?: return@account null
        val track = data.optJSONObject("track")
        // continue-listen sends a compact album (albumType). The chapter embeds the full
        // edition (type, artists and trackCount). Never substitute a different compilation.
        val summary = data.optJSONObject("album")
        val id = summary?.optString("id")?.takeIf { it.isNotBlank() }
        val full = track?.optJSONArray("albums")?.objects()?.firstOrNull {
            it.isBook() && (id == null || it.optString("id") == id)
        }
        val book = full?.let(books::editionOf) ?: summary?.let(books::editionOf) ?: return@account null
        BookContinuation(book, track?.optString("id")?.bookTrackId()?.takeIf { it.matches(TRACK) })
    }

    private fun instant(value: String): Long? = runCatching {
        // Android's desugared Instant.parse accepts UTC but can reject a numeric UTC offset.
        val normalized = value.replace(OFFSET) { "${it.groupValues[1]}:${it.groupValues[2]}" }
        OffsetDateTime.parse(normalized).toInstant().toEpochMilli()
    }.getOrNull()

    private companion object {
        val TRACK = Regex("[0-9]{1,30}")
        val OFFSET = Regex("([+-][0-9]{2})([0-9]{2})$")
    }
}
