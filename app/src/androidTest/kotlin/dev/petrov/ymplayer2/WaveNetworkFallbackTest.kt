@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package dev.petrov.ymplayer2

import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WaveNetworkFallbackTest {
    @get:Rule val compose = createAndroidComposeRule<OnlineTestActivity>()
    private val fixture get() = compose.activity.harness
    private val player get() = fixture.player
    private val state get() = player.state.value
    private val profile = "owner"
    private val tail = CompletableDeferred<Unit>()

    private fun waitFor(timeoutMillis: Long = 25_000, condition: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMillis, condition)
        } catch (error: Throwable) {
            throw AssertionError("Source=${state.origin.source}, track=${state.current?.id}, position=${state.positionSeconds}, reserve=${state.waveReserveActive}, wave=${state.wave}, queue=${state.queue.map(Track::id)}, playing=${state.playing}, issue=${state.waveIssue}, requests=${fixture.waveRequests}", error)
        }
    }

    @Before fun prepare() {
        waitFor { fixture.library.state.value.ready && state.connected }
        compose.runOnIdle {
            player.stop()
            player.switchProfile(profile)
            player.clearQueue()
            fixture.waveRequestGates = mapOf(3 to tail)
        }
        runBlocking { fixture.library.state.value.roots.forEach { fixture.library.forgetFolder(it.uri) } }
        fixture.context.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { fixture.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { fixture.library.testTracks.size == 2 && fixture.taste.state.value.shelf(TasteKind.ARTIST).ready }
    }

    @After fun stop() = compose.runOnIdle { player.stop() }

    private fun seekNearEnd() = compose.runOnIdle { player.seek(state.current!!.durationSeconds - 1) }

    private fun drainPreparedWave(source: WaveReserveSource) {
        compose.runOnIdle {
            fixture.waveFallback.set(profile, WaveFallbackOptions(true, source))
            player.playMyWave()
        }
        waitFor { state.playing && state.current?.id == "yandex:1:7" && "yandex:2:7" in player.bufferedWaveAudioIds() }
        compose.runOnIdle { fixture.internet.available.value = false }
        seekNearEnd()
        waitFor { state.playing && state.current?.id == "yandex:2:7" }
        assertFalse("Prepared Wave audio must still play", state.waveReserveActive)
        seekNearEnd()
    }

    @Test fun localReserveStartsAtZeroAndNewWaveWaitsForTheReserveTrackToEnd() {
        val tracks = fixture.library.testTracks
        val folder = LocalListTarget("folder:wave-network-test", "Network test")
        compose.runOnIdle { player.playList(tracks.map(Track::id), tracks.last().id, folder.origin()) }
        waitFor { state.playing && state.origin.localList == folder }
        compose.runOnIdle { player.seek(12); player.setRepeatMode(RepeatMode.ALL) }
        waitFor { state.positionSeconds in 12..14 && state.repeatMode == RepeatMode.ALL }

        drainPreparedWave(WaveReserveSource.LOCAL)
        waitFor { state.waveReserveActive && state.playing && state.origin.localList == folder }
        assertEquals(tracks.last().id, state.current?.id)
        assertEquals(RepeatMode.ALL, state.repeatMode)
        assertTrue("Reserve starts at the beginning", state.positionSeconds in 0..2)

        compose.runOnIdle { fixture.waveInitialId = 41; fixture.internet.available.value = true }
        waitFor(8_500) { fixture.waveSelections.size == 2 }
        waitFor { "yandex:41:7" in player.bufferedWaveAudioIds() }
        assertEquals(folder, state.origin.localList)
        assertTrue(state.playing)
        seekNearEnd()
        waitFor { state.playing && state.origin.source == PlaybackSource.MY_WAVE && state.current?.id == "yandex:41:7" }
        assertTrue("New Wave starts at the beginning", state.positionSeconds in 0..2)
        assertFalse(state.waveReserveActive)
        assertTrue(state.wave)
        compose.onNodeWithTag("player_source_wave").assertIsSelected()
        for (tag in listOf("repeat_mode", "shuffle_mode", "continue_wave_mode"))
            compose.onNodeWithTag(tag).assertDoesNotExist()
        waitFor { state.queueCount == 10 && !state.waveLoading }
        assertTrue(state.queue.all { it.id in player.bufferedWaveAudioIds() })
        assertEquals(1, fixture.resolved.count { it == profile to "yandex:41:7" })
        assertEquals(2, fixture.waveSelections.size)
        seekNearEnd()
        waitFor { state.playing && state.wave && state.current?.id == "yandex:42:7" }
    }

    @Test fun offlineReserveStartsAtZeroAndPauseCancelsAnInFlightReturn() {
        compose.runOnIdle {
            fixture.offline.setEnabled(true)
            fixture.tasteLists[profile to TasteKind.TRACK] = TasteList(setOf("11", "12"))
            fixture.taste.refresh(TasteKind.TRACK)
        }
        waitFor { fixture.offline.state.value.owner != null && fixture.taste.state.value.shelf(TasteKind.TRACK).list.liked == setOf("11", "12") }
        compose.runOnIdle { fixture.offline.sync() }
        waitFor { fixture.offline.state.value.tracks.size == 2 && !fixture.offline.state.value.running }
        compose.runOnIdle { player.playOffline() }
        waitFor { state.origin.source == PlaybackSource.OFFLINE && state.playing }
        val savedTrack = state.current?.id
        compose.runOnIdle { player.seek(11) }
        waitFor { state.positionSeconds in 11..13 }

        drainPreparedWave(WaveReserveSource.OFFLINE)
        waitFor { state.waveReserveActive && state.origin.source == PlaybackSource.OFFLINE && state.playing }
        assertEquals(savedTrack, state.current?.id)
        assertTrue(state.positionSeconds in 0..2)

        val download = CompletableDeferred<Unit>()
        compose.runOnIdle {
            fixture.streamGates = mapOf("yandex:41:7" to download)
            fixture.waveInitialId = 41
            fixture.internet.available.value = true
        }
        waitFor { fixture.waveSelections.size == 2 }
        compose.runOnIdle { fixture.systemPlayer.pause(); download.complete(Unit) }
        waitFor { !state.playing && !state.waveReserveActive }
        val position = state.positionSeconds
        SystemClock.sleep(1_200)
        assertEquals(PlaybackSource.OFFLINE, state.origin.source)
        assertEquals(position, state.positionSeconds)
        assertFalse(state.playing)
    }

    @Test fun emptyReserveDoesNotReplaceWaveAndItContinuesWhenTheNetworkReturns() {
        compose.runOnIdle { fixture.offline.setEnabled(false) }
        drainPreparedWave(WaveReserveSource.OFFLINE)
        waitFor { state.origin.source == PlaybackSource.MY_WAVE && !state.playing && state.waveIssue != null }
        assertEquals("yandex:2:7", state.current?.id)
        assertFalse(state.waveReserveActive)
        compose.runOnIdle { fixture.internet.available.value = true; tail.complete(Unit) }
        waitFor { state.playing && state.origin.source == PlaybackSource.MY_WAVE && state.current?.id == "yandex:3:7" }
        assertFalse(state.waveReserveActive)
    }

    @Test fun reconnectBeforeExhaustingTheWaveFillsTheSameQueue() {
        compose.runOnIdle {
            fixture.waveFallback.set(profile, WaveFallbackOptions(true, WaveReserveSource.LOCAL))
            player.playMyWave()
        }
        waitFor { state.playing && state.current?.id == "yandex:1:7" && 3 in fixture.waveRequests }
        val prepared = state.queue.map(Track::id)
        assertEquals(listOf("yandex:1:7", "yandex:2:7"), prepared)
        compose.runOnIdle { player.seek(6); fixture.internet.available.value = false }
        waitFor { state.positionSeconds >= 6 }
        SystemClock.sleep(1_100)
        // The pre-loss request stays suspended. The same cursor must be tried again after reconnect.
        compose.runOnIdle {
            fixture.waveRequestGates = emptyMap()
            fixture.waveInitialId = 41
            fixture.internet.available.value = true
        }
        waitFor { state.queueCount == 10 && !state.waveLoading }
        assertEquals(1, fixture.waveSelections.size)
        assertEquals(prepared, state.queue.take(prepared.size).map(Track::id))
        assertEquals("yandex:1:7", state.current?.id)
        assertTrue(state.playing && state.wave && state.positionSeconds >= 6)
        assertFalse(state.waveReserveActive)
        assertTrue(state.queue.all { it.id in player.bufferedWaveAudioIds() })
    }

    @Test fun profileControlsSetTheReserveAndCanTurnItOffAgain() {
        compose.onNodeWithTag("profiles").performClick()
        compose.onNodeWithTag("profiles_list").performScrollToNode(hasTestTag("profile_settings"))
        compose.onNodeWithTag("profile_settings").performClick()
        compose.onNodeWithTag("profile_settings_list").performScrollToNode(hasTestTag("profile_wave_fallback"))
        compose.onNodeWithTag("profile_wave_fallback").performClick()
        val enabled = compose.onNodeWithTag("wave_fallback_enabled")
        enabled.assertIsOff().performClick()
        compose.onNodeWithTag("wave_fallback_source_LOCAL").performScrollTo().performClick()
        compose.onNodeWithTag("wave_fallback_return_manual").performScrollTo().performClick()
        assertEquals(WaveFallbackOptions(true, WaveReserveSource.LOCAL, false), fixture.waveFallback.options(profile))
        enabled.performScrollTo().performClick()
        enabled.assertIsOff()
        assertFalse(fixture.waveFallback.options(profile).enabled)
        assertEquals(WaveFallbackOptions(), fixture.waveFallback.options("guest"))
    }
}
