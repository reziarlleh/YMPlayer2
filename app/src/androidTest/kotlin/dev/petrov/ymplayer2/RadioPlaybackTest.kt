@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package dev.petrov.ymplayer2

import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.media3.common.Player
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RadioPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<OnlineTestActivity>()
    private val f get() = compose.activity.harness
    private fun waitFor(test: () -> Boolean) {
        try { compose.waitUntil(25000, test) }
        catch (e: Throwable) { throw AssertionError("Radio=${f.radio.state.value}; Music=${f.player.state.value}; requests=${f.radioApi.requests}", e) }
    }
    @Before fun prepare() {
        waitFor { f.library.state.value.ready && f.player.state.value.connected }
        compose.runOnIdle { f.player.stop(); f.player.switchProfile("owner"); f.player.clearQueue() }
        runBlocking { f.library.state.value.roots.forEach { f.library.forgetFolder(it.uri) } }
        compose.activity.contentResolver.call(android.net.Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { f.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { f.library.testTracks.size == 2 && f.radio.state.value.profileId == "owner" }
    }
    @After fun stop() { compose.runOnIdle { f.radio.release(); f.player.stop() } }
    @Test fun pagingErrorLeavesStationPlayingAndLateNextCannotUndoStop() {
        val stations = (0..21).map { f.radioApi.one.copy(slug = "page-$it") }
        val line = RadioLineup(RadioListSource(RadioListKind.ALL), stations.take(20), 19, "20")
        compose.runOnIdle {
            f.radioApi.catalogRows = stations.take(20) + List(20) { stations[19] } + stations.drop(20)
            f.radioApi.onNextPage = { throw RadioException(RadioIssue.NETWORK) }
            f.radio.play(stations[19], lineup = line)
        }
        waitFor { f.radio.state.value.playing }
        compose.runOnIdle { f.systemPlayer.seekToNextMediaItem() }
        waitFor { f.radio.state.value.listIssue == RadioIssue.NETWORK }
        assertEquals(stations[19], f.radio.state.value.station)
        assertTrue(f.radio.state.value.playing && f.radio.state.value.canNext)
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle {
            f.radioApi.onNextPage = { withContext(NonCancellable) { gate.await() } }
            f.systemPlayer.seekToNextMediaItem()
            f.systemPlayer.seekToNext()
        }
        waitFor { f.radioApi.catalogCursors.count { it == "20" } == 2 }
        compose.runOnIdle { f.radio.stop(); gate.complete(Unit) }
        compose.waitForIdle()
        assertEquals(stations[19], f.radio.state.value.station)
        assertFalse(f.radio.state.value.playing)
        compose.runOnIdle { f.radioApi.onNextPage = null; f.radio.play(); f.systemPlayer.seekToNext() }
        waitFor { f.radio.state.value.station == stations[20] && f.radio.state.value.playing }
        assertTrue("Next should fetch the page after the duplicates", "40" in f.radioApi.catalogCursors)
        assertNull(f.radio.state.value.listIssue)
    }
    @Test fun favouriteDetailUsesItsOwnListAndStoppedNavigationIsSilentAfterProfileReload() {
        val first = f.radioApi.one
        val second = f.radioApi.two
        compose.runOnIdle {
            f.radioApi.likes["owner"] = setOf(first.slug, second.slug)
            f.radioApi.catalogRows = listOf(second, first)
        }
        compose.onNodeWithTag("nav_radio").performClick()
        waitFor { f.radioCatalog.state.value.favourites.size == 2 && f.radioCatalog.state.value.stations.size == 2 }
        compose.onNode(hasTestTag("radio_station_${first.slug}") and hasAnyAncestor(hasTestTag("radio_favourites"))).performClick()
        compose.onNodeWithTag("radio_detail_play").performClick()
        waitFor { f.radio.state.value.station?.slug == first.slug && f.radio.state.value.playing }
        assertTrue(f.radio.state.value.canPrevious)
        compose.onNodeWithTag("radio_detail_back").performClick()
        compose.onNodeWithTag("radio_next").performClick()
        waitFor { f.radio.state.value.station?.slug == second.slug && f.radio.state.value.playing }
        compose.onNodeWithTag("radio_next").assertIsEnabled().performClick()
        waitFor { f.radio.state.value.station?.slug == first.slug && f.radio.state.value.playing }
        compose.onNodeWithTag("radio_previous").assertIsEnabled().performClick()
        waitFor { f.radio.state.value.station?.slug == second.slug && f.radio.state.value.playing }
        compose.onNodeWithTag("radio_stop").assertIsDisplayed().assertIsEnabled().performClick()
        waitFor { !f.radio.state.value.playing }
        compose.runOnIdle {
            f.radio.switchProfile("guest")
            assertFalse(f.radio.state.value.canPrevious)
            f.radio.restoreOnLaunch("owner", false)
        }
        compose.onNodeWithTag("radio_previous").performClick()
        waitFor { f.radio.state.value.station?.slug == first.slug }
        assertFalse(f.radio.state.value.playing || f.radio.state.value.buffering)
        compose.onNodeWithTag("radio_previous").assertIsEnabled()
        compose.onNodeWithTag("radio_play").performClick()
        waitFor { f.radio.state.value.playing && f.radio.state.value.station?.slug == first.slug }
    }
    @Test fun mediaCommandsFollowTheOpenRadioListWithoutRestartingTheCurrentStation() {
        val first = f.radioApi.one
        val second = f.radioApi.two
        val outsider = first.copy(slug = "outside", name = "Другой эфир")
        compose.runOnIdle {
            f.radioApi.likes["owner"] = setOf(first.slug, second.slug)
            f.radioApi.catalogRows = listOf(first, outsider, second)
        }
        compose.onNodeWithTag("nav_radio").performClick()
        waitFor { f.radioCatalog.state.value.favourites.size == 2 && f.radioCatalog.state.value.stations.size == 3 }
        compose.runOnIdle { f.radioCatalog.play(outsider) }
        fun playing(station: RadioStation) = waitFor { f.radio.state.value.station?.slug == station.slug && f.radio.state.value.playing }
        fun next() = compose.runOnIdle { f.systemPlayer.seekToNextMediaItem() }
        fun previous() = compose.runOnIdle { f.systemPlayer.seekToPreviousMediaItem() }
        playing(outsider)
        next(); playing(second)
        next(); playing(first)
        next(); playing(outsider)

        compose.runOnIdle { f.radioCatalog.play(first, fromFavourites = true) }
        playing(first)
        previous(); playing(second)
        next(); playing(first)

        val starts = f.radioApi.requests
        compose.onNodeWithTag("radio_tab_ALL").performClick()
        waitFor { f.radioCatalog.state.value.stations.size == 3 && f.radio.state.value.canNext }
        assertEquals(starts, f.radioApi.requests)
        assertEquals(first.slug, f.radio.state.value.station?.slug)
        next(); playing(outsider)

        compose.onNodeWithTag("radio_tab_CITIES").performClick()
        compose.onNodeWithTag("radio_city_moscow").performClick()
        waitFor { f.radioCatalog.state.value.stations.singleOrNull()?.slug == first.slug && f.radio.state.value.canNext }
        next(); playing(first)
        assertFalse(f.radio.state.value.canNext)

        compose.onNodeWithTag("radio_tab_GENRES").performClick()
        compose.onNodeWithTag("radio_genre_rock").performClick()
        waitFor { f.radioCatalog.state.value.stations.singleOrNull()?.slug == second.slug && f.radio.state.value.canPrevious }
        previous(); playing(second)
        assertFalse(f.radio.state.value.canPrevious)

        compose.onNodeWithTag("radio_tab_COLLECTION").performClick()
        waitFor { f.radio.state.value.canNext && f.radioCatalog.state.value.favourites.size == 2 }
        next(); playing(first)
    }
    @Test fun tabsGlobalSearchAndStationCollectionAreUsable() {
        compose.onNodeWithTag("nav_radio").performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithTag("radio_station_one").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("radio_collection").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10000f) }
        capture("radio-collection.png")
        compose.onNodeWithTag("radio_station_play_one").performScrollTo().assertIsDisplayed().performClick()
        waitFor { f.radio.state.value.playing && f.radio.state.value.onAir.title.isNotBlank() }
        compose.onNodeWithTag("radio_like").performClick()
        waitFor { "one" in f.radioCatalog.state.value.favouriteSlugs }
        compose.onNodeWithTag("radio_favourites").assertExists()
        compose.onNodeWithTag("radio_like").performClick()
        waitFor { f.radioCatalog.state.value.favouriteSlugs.isEmpty() }
        compose.onNodeWithTag("radio_tab_CITIES").performClick()
        compose.onNodeWithTag("radio_city_moscow").performClick()
        waitFor { f.radioCatalog.state.value.filter?.slug == "moscow" && !f.radioCatalog.state.value.busy }
        compose.onNodeWithTag("radio_search").performTextInput("Рок")
        waitFor { f.radioCatalog.state.value.stations.singleOrNull()?.slug == "two" }
        compose.onNodeWithTag("mini_radio_toggle").performClick()
        waitFor { !f.radio.state.value.playing && !f.radio.state.value.buffering }
        compose.onNodeWithTag("mini_radio_toggle").assertIsEnabled().performClick()
        waitFor { f.radio.state.value.playing }
    }
    @Test fun radioBorrowsEngineWithoutOverwritingMusicCheckpointAndSessionModes() {
        val tracks = f.library.testTracks
        compose.runOnIdle { f.player.playQueue(tracks.map { it.id }, tracks.first().id) }
        waitFor { f.player.state.value.current?.id == tracks.first().id }
        waitFor { f.player.state.value.positionSeconds >= 2 }
        compose.runOnIdle { f.radio.play(f.radioApi.one) }
        waitFor { f.radio.state.value.playing }
        assertFalse(f.player.state.value.playing)
        val checkpoint = f.checkpointText()
        compose.runOnIdle {
            val session = f.systemPlayer
            assertFalse(session.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            assertFalse(session.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
            assertFalse(session.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))
            session.pause()
        }
        waitFor { !f.radio.state.value.playing }
        compose.runOnIdle { f.systemPlayer.play() }
        waitFor { f.radio.state.value.playing }
        assertEquals(checkpoint, f.checkpointText())
        compose.runOnIdle { f.player.toggle() }
        waitFor { f.player.state.value.playing && f.player.state.value.positionSeconds >= 2 }
        assertFalse(f.radio.state.value.ownsOutput)
        assertEquals(tracks.first().id, f.player.state.value.current?.id)
    }
    @Test fun stopAndProfileChangeCancelPendingStreamAndReconnect() {
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { f.radioApi.gate = gate; f.radio.play(f.radioApi.one) }
        waitFor { f.radioApi.requests > 0 }
        compose.runOnIdle { f.radio.stop(); gate.complete(Unit) }
        compose.waitForIdle(); assertFalse(f.radio.state.value.playing)
        compose.runOnIdle { f.radioApi.gate = null; f.radioApi.failures = 1; f.radio.play(f.radioApi.one) }
        waitFor { f.radio.state.value.reconnecting }
        compose.runOnIdle { f.player.switchProfile("road") }
        waitFor { f.radio.state.value.profileId == "road" }
        Thread.sleep(2500)
        assertFalse(f.radio.state.value.playing); assertFalse(f.radio.state.value.ownsOutput)
    }
    @Test fun rotationRetainsStationAndStreamAndPlayerControls() {
        compose.onNodeWithTag("nav_radio").performClick()
        compose.runOnIdle { f.radio.play(f.radioApi.one) }
        waitFor { f.radio.state.value.playing }
        val requests = f.radioApi.requests
        capture("radio-before-rotation.png")
        compose.runOnIdle { compose.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        waitFor { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("radio_screen").assertExists()
        waitFor { f.radio.state.value.playing }
        assertEquals(requests, f.radioApi.requests)
        compose.onNodeWithTag("radio_stop").assertIsDisplayed()
        capture("radio-landscape.png")
        compose.onNodeWithTag("radio_stop").performClick()
    }

    @Test fun stationIconsOpenDetailsWhilePlayAndLikeRemainSeparate() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("nav_radio").performClick(); compose.onNodeWithTag("radio_tab_ALL").performClick()
        waitFor { f.radioCatalog.state.value.stations.isNotEmpty() && !f.radioCatalog.state.value.busy }
        compose.onNodeWithTag("radio_station_like_one").performClick()
        waitFor { "one" in f.radioCatalog.state.value.favouriteSlugs }
        assertNull(f.radioCatalog.state.value.detail); assertFalse(f.radio.state.value.playing)
        compose.onNodeWithTag("radio_station_play_one").performClick(); waitFor { f.radio.state.value.playing }
        val requests = f.radioApi.requests
        compose.onNodeWithTag("radio_station_one").performClick()
        compose.onNodeWithTag("radio_station_detail").assertIsDisplayed()
        compose.onNodeWithTag("radio_station_description").assertTextEquals("Описание тестовой радиостанции")
        assertEquals(requests, f.radioApi.requests)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("exit_hint").assertDoesNotExist()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("exit_hint").assertExists()
        compose.onNodeWithTag("nav_radio").assertIsSelected()
        compose.onNodeWithTag("radio_tab_ALL").assertIsSelected()
        compose.onNodeWithTag("radio_station_detail").assertDoesNotExist()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("radio_station_one").fetchSemanticsNodes().any { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false } } }
        compose.onNodeWithTag("radio_station_one").assertIsFocused()
        assertEquals(RadioTab.ALL, f.radioCatalog.state.value.tab)
    }
    @Test fun gridLoadsToEndAndDetailBackPreservesScrollAndFocus() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.runOnIdle { f.radioApi.catalogRows = (0 until 64).map { f.radioApi.one.copy(slug = "grid-$it", name = "Station $it") } }
        compose.onNodeWithTag("nav_radio").performClick(); compose.onNodeWithTag("radio_tab_ALL").performClick()
        waitFor { f.radioCatalog.state.value.stations.size >= 20 && !f.radioCatalog.state.value.busy }
        while (f.radioCatalog.state.value.hasNext) {
            val previous = f.radioCatalog.state.value.stations.size
            compose.onNodeWithTag("radio_grid").performScrollToIndex(previous - 1)
            waitFor { f.radioCatalog.state.value.stations.size > previous }
        }
        assertEquals(64, f.radioCatalog.state.value.stations.size)
        compose.onNodeWithTag("radio_grid").performScrollToIndex(40)
        val icon = compose.onNodeWithTag("radio_station_grid-40")
        icon.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.waitForIdle()
        val before = icon.fetchSemanticsNode().boundsInRoot
        icon.performClick(); compose.onNodeWithTag("radio_station_detail").assertIsDisplayed()
        capture("radio-station-detail.png")
        compose.onNodeWithTag("radio_detail_back").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("radio_station_grid-40").fetchSemanticsNodes().any { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false } } }
        icon.assertIsFocused().assertIsDisplayed()
        assertEquals(before, icon.fetchSemanticsNode().boundsInRoot)
        capture("radio-grid.png")
    }
    private fun capture(name: String) {
        val file = java.io.File(compose.activity.getExternalFilesDir(null), name)
        // Compose cannot capture a dialog window before API28; the platform
        // screenshot still records the actual rendered window on API23–27.
        if (android.os.Build.VERSION.SDK_INT < 28) {
            val bitmap = requireNotNull(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            try { file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
            finally { bitmap.recycle() }
        } else file.outputStream().use { (if (name == "radio-station-detail.png") compose.onNodeWithTag("radio_station_detail") else compose.onRoot()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun collectionCarouselLoadsAllPagesWithoutManualMoreButton() {
        compose.runOnIdle { f.radioApi.catalogRows = (0 until 64).map { f.radioApi.one.copy(slug = "carousel-$it", name = "Station $it") } }
        compose.onNodeWithTag("nav_radio").performClick()
        waitFor { f.radioCatalog.state.value.stations.size >= 20 && !f.radioCatalog.state.value.busy }
        compose.onNodeWithTag("radio_collection").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10000f) }
        while (f.radioCatalog.state.value.hasNext) {
            val previous = f.radioCatalog.state.value.stations.size
            compose.onNodeWithTag("radio_stations").performScrollToIndex(previous - 1)
            waitFor { f.radioCatalog.state.value.stations.size > previous }
        }
        assertEquals(64, f.radioCatalog.state.value.stations.size)
        compose.onNodeWithTag("radio_stations_more").assertDoesNotExist()
        capture("radio-carousel.png")
    }
    @Test fun remoteFocusVisitsSelectedTabAndStationAndControls() {
        org.junit.Assume.assumeTrue(compose.activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION)
        // Earlier touch tests can leave the device in touch mode; remote focus needs non-touch mode.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("nav_radio").performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithTag("radio_station_one").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("radio_tab_COLLECTION").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithTag("radio_tab_COLLECTION").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag("radio_tab_CITIES").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithTag("radio_tab_COLLECTION").assertIsFocused()
        compose.onNodeWithTag("radio_station_play_one").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithTag("radio_station_play_one").performKeyInput { pressKey(Key.DirectionCenter) }
        waitFor { f.radio.state.value.playing }
        compose.onNodeWithTag("radio_stop").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithTag("radio_stop").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithTag("radio_like").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        waitFor { "one" in f.radioCatalog.state.value.favouriteSlugs }
    }
    @Test fun recoverableFailureResolvesFreshStreamAndUpdatesOnAir() {
        compose.runOnIdle { f.radioApi.failures = 1; f.radio.play(f.radioApi.one) }
        waitFor { f.radio.state.value.playing && f.radio.state.value.onAir.title.isNotEmpty() }
        assertEquals(2, f.radioApi.requests); assertFalse(f.radio.state.value.reconnecting)
    }
}
