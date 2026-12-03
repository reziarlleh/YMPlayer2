package dev.petrov.ymplayer2.yandex

import android.util.Base64
import dev.petrov.ymplayer2.core.LyricsProvider
import dev.petrov.ymplayer2.core.MusicException
import dev.petrov.ymplayer2.core.MusicFailure
import dev.petrov.ymplayer2.core.SongLyrics
import dev.petrov.ymplayer2.core.Track
import dev.petrov.ymplayer2.core.parseSongLyrics
import org.json.JSONObject
import java.net.URLEncoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Same authenticated lyrics protocol as the open Yandex Music API client. */
class YandexLyrics(private val music: YandexMusicApi, private val seconds: () -> Long = { System.currentTimeMillis() / 1000 }) : LyricsProvider {
    override suspend fun load(profileId: String, track: Track): SongLyrics? {
        val id = track.id.substringAfter("yandex:", "").substringBefore(':')
        if (!id.matches(TRACK_NUMBER)) return null
        return music.account(profileId) { token, _ -> fetch(token, id, "LRC") ?: fetch(token, id, "TEXT") }
    }

    private suspend fun fetch(token: String, id: String, format: String): SongLyrics? {
        val timestamp = seconds()
        val signature = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(ANDROID_LYRICS_KEY.toByteArray(Charsets.UTF_8), algorithm))
            Base64.encodeToString(doFinal("$id$timestamp".toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }
        val path = "/tracks/$id/lyrics?format=$format&timeStamp=$timestamp&sign=${URLEncoder.encode(signature, "UTF-8")}"
        return try {
            val response = music.api(token, path) as? JSONObject ?: throw MusicException(MusicFailure.RESPONSE)
            val url = response.optString("downloadUrl").takeIf(String::isNotBlank) ?: return null
            val text = music.publicLyrics(url)
            if (text.length > 256 * 1024) throw MusicException(MusicFailure.RESPONSE)
            parseSongLyrics(text)
        } catch (error: MusicException) {
            if (error.failure == MusicFailure.UNAVAILABLE) null else throw error
        }
    }

    private companion object {
        private val TRACK_NUMBER = Regex("[0-9]{1,30}")
        // Public client protocol constant. OAuth is still required to get the lyrics URL.
        private const val ANDROID_LYRICS_KEY = "p93jhgh689SBReK6ghtw62"
    }
}
