@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package dev.petrov.ymplayer2

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.petrov.ymplayer2.core.RepeatMode
import dev.petrov.ymplayer2.core.Source
import dev.petrov.ymplayer2.core.Track
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<OnlineTestActivity>()
    private val fixture get() = compose.activity.harness
    private val player get() = fixture.player
    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(20_000, condition)
    private fun awaitPanel() {
        waitFor { compose.onAllNodesWithTag("lyrics_panel").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("lyrics_panel").assertIsDisplayed()
    }

    @Before fun prepare() {
        waitFor { fixture.library.state.value.ready && player.state.value.connected }
        compose.runOnIdle { player.stop(); player.switchProfile("owner"); player.clearQueue() }
        runBlocking { fixture.library.state.value.roots.forEach { fixture.library.forgetFolder(it.uri) } }
        val control = Uri.parse("content://dev.petrov.ymplayer2.test.control")
        fixture.context.contentResolver.call(control, "fixtures", null, null)
        val lyrics = (0..39).joinToString("\n") { "[00:${it.toString().padStart(2, '0')}.00] Строка $it" }
        fixture.context.contentResolver.call(control, "lyrics", lyrics, null)
        runBlocking { fixture.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { fixture.library.testTracks.size == 2 }
    }

    @After fun stop() { compose.runOnIdle { player.stop() } }

    @Test fun safLyricsFollowSeekHandleManualScrollAndKeepTheMediaSession() {
        val tracks = fixture.library.testTracks
        val first = tracks.single { it.fileName == "one.wav" }
        compose.runOnIdle {
            player.setRepeatMode(RepeatMode.OFF)
            player.setShuffle(false)
            player.playQueue(tracks.map(Track::id), first.id)
        }
        waitFor { player.state.value.current?.id == first.id && player.state.value.playing }
        lateinit var metadata: androidx.media3.common.MediaMetadata
        compose.runOnIdle {
            player.sessionPause()
            player.seek(7)
            metadata = fixture.systemPlayer.mediaMetadata
        }
        if (InstrumentationRegistry.getArguments().getString("expectLandscape") == "true")
            compose.onNodeWithTag("player_controls").assertIsDisplayed()
        val queue = compose.onNodeWithTag("player_queue").assertIsDisplayed()
        val queueTargetWidth = queue.fetchSemanticsNode().boundsInRoot.width
        compose.onNodeWithTag("lyrics_toggle").performClick()
        awaitPanel()
        assertTrue(queue.fetchSemanticsNode().boundsInRoot.width >= queueTargetWidth - 1f)
        compose.onNodeWithTag("lyrics_current_line").assertTextEquals("Строка 7")
        compose.runOnIdle { player.seek(11) }
        compose.onNodeWithTag("lyrics_current_line").assertTextEquals("Строка 11")
        compose.onNodeWithTag("lyrics_lines").performTouchInput { swipeUp() }
        compose.onNodeWithTag("lyrics_follow").assertIsDisplayed().performClick()
        compose.onNodeWithTag("lyrics_current_line").assertTextEquals("Строка 11")
        compose.runOnIdle {
            assertEquals(metadata, fixture.systemPlayer.mediaMetadata)
            assertFalse(player.state.value.playing)
            assertEquals(11, player.state.value.positionSeconds)
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.onNodeWithTag("lyrics_panel").assertDoesNotExist()
        assertEquals(first.id, player.state.value.current?.id)

        compose.onNodeWithTag("lyrics_toggle").performClick()
        awaitPanel()
        compose.runOnIdle { player.select(tracks.single { it.id != first.id }.id) }
        waitFor { player.state.value.current?.id != first.id }
        compose.onNodeWithTag("lyrics_notice").assertIsDisplayed()
        compose.onNodeWithTag("lyrics_panel").assertDoesNotExist()
        compose.runOnIdle { player.select(first.id) }
        waitFor { player.state.value.current?.id == first.id }
        awaitPanel()
    }
}
