package dev.petrov.ymplayer2.playback

import android.content.Context
import dev.petrov.ymplayer2.core.*
import org.json.JSONObject

/** A page and its cursor are persisted together. Keep the original book keys from build 180. */
internal class BookProgress(context: Context) : BookListeningStorage {
    private val prefs by lazy { context.getSharedPreferences("book-progress", Context.MODE_PRIVATE) }
    private fun prefix(owner: BookOwner) = "${owner.profileId}:${owner.accountId}:"

    override fun load(owner: BookOwner): BookListeningState {
        val prefix = prefix(owner)
        val marks = mutableListOf<BookMark>()
        val points = mutableMapOf<String, BookChapterPoint>()
        var cursor: String? = null
        var damaged = false
        for ((key, encoded) in prefs.all) {
            if (!key.startsWith(prefix)) continue
            val name = key.removePrefix(prefix)
            if (name == "cursor") { cursor = encoded as? String; continue }
            try {
                val row = JSONObject(encoded as String)
                if (name.startsWith("chapter:")) {
                    val id = name.removePrefix("chapter:")
                    points[id] = BookChapterPoint(id, row.getInt("seconds"), row.getInt("length"),
                        row.getBoolean("finished"), row.getLong("updated"),
                        row.optString("pending").takeIf { it.isNotBlank() }?.let(ChapterEdit::valueOf),
                        row.optJSONObject("play")?.let { play ->
                            BookPlaybackEvent(play.getString("album"), play.getString("id"), play.getLong("time"),
                                play.getInt("start"), play.getInt("heard"), play.getBoolean("paused"))
                        })
                } else {
                    val book = Audiobook(row.getString("id"), row.getString("title"), row.optString("credits"),
                        row.optString("artwork").takeIf(String::isNotBlank), row.getInt("count"))
                    marks += BookMark(book, row.getString("chapter"), row.getInt("number"),
                        row.getInt("seconds"), row.optBoolean("finished"), row.optLong("updated"))
                }
            } catch (_: Exception) { damaged = true }
        }
        return BookListeningState(owner, marks.sortedByDescending { it.updatedAt }, points, cursor.takeUnless { damaged })
    }

    override fun store(owner: BookOwner, before: BookListeningState, after: BookListeningState) {
        val prefix = prefix(owner)
        val editor = prefs.edit()
        // A complete account snapshot can remove a chapter or clear an entire bookmark.
        if (before.points !== after.points) for (id in before.points.keys)
            if (id !in after.points) editor.remove(prefix + "chapter:" + id)
        if (before.marks !== after.marks) for (mark in before.marks)
            if (after.mark(mark.book.id) == null) editor.remove(prefix + mark.book.id)
        if (before.cursor != after.cursor) editor.putString(prefix + "cursor", after.cursor)
        if (before.marks !== after.marks) for (mark in after.marks) {
            val book = mark.book
            if (before.mark(book.id) == mark) continue
            val row = JSONObject().put("id", book.id).put("title", book.title).put("credits", book.credits)
                .put("artwork", book.artwork).put("count", book.chapterCount).put("chapter", mark.chapterId)
                .put("number", mark.chapterNumber).put("seconds", mark.seconds).put("finished", mark.finished)
                .put("updated", mark.updatedAt)
            editor.putString(prefix + book.id, row.toString())
        }
        if (before.points !== after.points) for ((id, point) in after.points) {
            if (before.points[id] == point) continue
            val row = JSONObject().put("seconds", point.seconds).put("length", point.length)
                .put("finished", point.finished).put("updated", point.updatedAt).put("pending", point.pending?.name)
            point.play?.let { play ->
                row.put("play", JSONObject().put("album", play.album).put("id", play.playId)
                    .put("time", play.startedAt).put("start", play.start).put("heard", play.heard).put("paused", play.paused))
            }
            editor.putString(prefix + "chapter:" + id, row.toString())
        }
        editor.apply()
    }
}
