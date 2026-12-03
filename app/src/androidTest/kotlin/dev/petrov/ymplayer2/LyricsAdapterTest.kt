package dev.petrov.ymplayer2

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.yandex.MusicTransport
import dev.petrov.ymplayer2.yandex.YandexLyrics
import dev.petrov.ymplayer2.yandex.YandexMusicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsAdapterTest {
    private val track = DemoCatalog().tracks("owner").first().copy(id = "yandex:123:9", source = Source.YANDEX)

    private suspend fun provider(scope: CoroutineScope, transport: MusicTransport): YandexLyrics {
        val session = AccountSession(YandexAccount("1", "Fixture"), OAuthCredentials("fixture-only", null, null))
        val accounts = AccountAuth(DemoCatalog().profiles, object : DeviceAuthApi {
            override val configured = true
            override suspend fun requestCode(profileId: String) = error("unused")
            override suspend fun poll(code: DeviceChallenge) = error("unused")
            override suspend fun account(credentials: OAuthCredentials) = session.account!!
        }, object : AccountStore {
            override suspend fun read(profileId: String) = session
            override suspend fun write(profileId: String, session: AccountSession?) = Unit
        }, scope)
        accounts.activate("owner")
        yield()
        return YandexLyrics(YandexMusicApi(accounts, transport)) { 1700000000L }
    }

    @Test fun requestsSyncedLyricsByTrackNumberAndDoesNotSendOAuthToTheDownload() = runBlocking {
        val request = provider(this, MusicTransport { url, token, _ ->
            when {
                url.startsWith("https://api.music.yandex.net/tracks/123/lyrics?format=LRC&timeStamp=1700000000&sign=") -> {
                    assertEquals("fixture-only", token)
                    """{"result":{"downloadUrl":"https://storage.yandex.net/fixture.lrc"}}"""
                }
                url == "https://storage.yandex.net/fixture.lrc" -> {
                    assertNull(token)
                    "[00:05.10]Fixture line"
                }
                else -> error("Unexpected lyrics request")
            }
        })
        assertEquals(SongLyrics.Timed(listOf(LyricLine(5100, "Fixture line"))), request.load("owner", track))
    }

    @Test fun unavailableTimecodesFallBackToPlainText() = runBlocking {
        val request = provider(this, MusicTransport { url, token, _ ->
            when {
                "format=LRC" in url -> throw MusicException(MusicFailure.UNAVAILABLE, 404)
                "format=TEXT" in url -> """{"result":{"downloadUrl":"https://storage.yandex.net/fixture.txt"}}"""
                url.endsWith("fixture.txt") -> { assertNull(token); "Plain text" }
                else -> error("Unexpected lyrics request")
            }
        })
        assertEquals(SongLyrics.Plain("Plain text"), request.load("owner", track))
    }
}
