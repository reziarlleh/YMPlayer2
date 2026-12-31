@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package dev.petrov.ymplayer2

import android.content.Intent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.petrov.ymplayer2.core.Source
import dev.petrov.ymplayer2.core.CatalogFilter
import dev.petrov.ymplayer2.core.CatalogDimension
import dev.petrov.ymplayer2.core.RepeatMode
import dev.petrov.ymplayer2.core.IndexedLocalLibrary
import dev.petrov.ymplayer2.core.Track
import dev.petrov.ymplayer2.core.LocalPlaybackWindow
import dev.petrov.ymplayer2.playback.AndroidPlayback
import dev.petrov.ymplayer2.playback.AudioService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.json.JSONObject
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LocalPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val graph get() = compose.activity.application as PlayerApplication
    private val player get() = graph.playback
    private val library get() = graph.library
    private val localProfile = dev.petrov.ymplayer2.core.UserProfiles.LOCAL_PROFILE_ID
    private lateinit var roadProfile: String
    private lateinit var guestProfile: String
    private fun fixtureProfile(id: String, name: String) = runBlocking {
        library.profiles.firstOrNull { it.id == id || it.name == name } ?: graph.users.create(name)
    }
    private fun provider(method: String, arg: String? = null) = compose.activity.contentResolver.call(android.net.Uri.parse("content://dev.petrov.ymplayer2.test.control"), method, arg, null)
    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(15000, condition)
    private fun engineIdentity() = compose.runOnIdle {
        AndroidPlayback::class.java.getDeclaredField("engine").apply { isAccessible = true }.get(player)
    }

    @Before fun fixtures() {
        // Navigation is now durable. Each independent fixture explicitly selects its starting screen.
        compose.onNodeWithTag("nav_player").performClick()
        waitFor { library.state.value.ready && !library.state.value.scanning && player.state.value.connected }
        roadProfile = fixtureProfile("road", "Fixture road").id
        guestProfile = fixtureProfile("guest", "Fixture guest").id
        compose.runOnIdle { player.stop() }
        runBlocking { library.state.value.roots.forEach { library.forgetFolder(it.uri) } }
        provider("fixtures")
        runBlocking { library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { library.testTracks.size == 2 }
        // Profile restores are asynchronous; do not queue a tour of all profiles
        // against one outgoing profile's command generation.
        for (profile in listOf(localProfile, roadProfile, guestProfile)) {
            compose.runOnIdle { player.switchProfile(profile) }
            waitFor { player.state.value.profileId == profile }
            compose.runOnIdle { player.chooseSource(null); player.setRepeatMode(RepeatMode.OFF); player.setShuffle(false) }
            waitFor { player.state.value.automaticLocal && player.state.value.queueCount == 2 &&
                player.state.value.repeatMode == RepeatMode.OFF && !player.state.value.shuffle }
        }
        compose.runOnIdle { player.switchProfile(localProfile) }
        waitFor { player.state.value.profileId == localProfile && player.state.value.queueCount == 2 }
    }
    @After fun stop() { compose.runOnIdle { player.stop() }; provider("unavailable", "false") }

    @Test fun realUntaggedMediaStoresEmptyTagsAndDisplaysTranslatedArtist() {
        val tracks = library.testTracks
        assertTrue(tracks.all { it.artist.isEmpty() && it.album.isEmpty() && it.genre.isEmpty() })
        compose.runOnIdle { dev.petrov.ymplayer2.localization.AppLanguages.select("en"); player.select(tracks.first().id) }
        try {
            compose.onAllNodesWithText("Unknown artist").onFirst().assertIsDisplayed()
            compose.onNodeWithTag("nav_library").performClick()
            compose.onNodeWithTag("catalog_list").performScrollToNode(hasTestTag("track_${tracks.first().id}"))
            compose.onNodeWithTag("track_${tracks.first().id}").assert(hasText("Unknown artist")).assertIsDisplayed()
        } finally { compose.runOnIdle { dev.petrov.ymplayer2.localization.AppLanguages.select("ru") } }
    }
    @Test fun historyRecordsAudiblePlaybackAndOpensFromLibraryWithConfirmedClear() {
        runBlocking { graph.history.clear(localProfile) }
        val track = library.testTracks.first()
        compose.runOnIdle { player.clearQueue() }
        waitFor { player.state.value.queueCount == 0 }
        compose.runOnIdle { player.enqueue(track.id) }
        waitFor { player.state.value.current?.id == track.id && !player.state.value.playing }
        assertEquals(0, runBlocking { graph.history.page(localProfile).total })
        compose.runOnIdle { player.toggle() }
        waitFor { runBlocking { graph.history.page(localProfile).total == 1 } }
        compose.runOnIdle { player.stop() }
        val entry = runBlocking { graph.history.page(localProfile).items.single() }
        assertEquals(track.id, entry.track.id); assertNull(entry.track.uri)
        compose.onNodeWithTag("nav_library").performClick()
        compose.onNodeWithTag("library_more").performClick()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("open_history").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithTag("open_history").assertIsFocused().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
        compose.onNodeWithTag("history_list").assertIsDisplayed()
        compose.onNodeWithTag("track_${track.id}").assertIsDisplayed()
        compose.onNodeWithTag("history_clear").performClick()
        assertEquals(1, runBlocking { graph.history.page(localProfile).total })
        compose.onNodeWithTag("history_clear_confirm").performClick()
        waitFor { runBlocking { graph.history.page(localProfile).total == 0 } }
        compose.onNodeWithTag("history_empty").assertIsDisplayed()
        assertEquals(2, library.testTracks.size)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("library_more").assertIsDisplayed()
    }

    @Test fun recentlyAddedUsesSafIndexAndRemoteNavigationWithoutRescanReordering() {
        val first = runBlocking { library.pageRecentTracks().items.map { it.id } }
        assertEquals(2, first.size)
        runBlocking { library.refresh() }
        assertEquals(first, runBlocking { library.pageRecentTracks().items.map { it.id } })
        compose.onNodeWithTag("nav_library").performClick()
        compose.onNodeWithTag("library_more").performClick()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("open_recent").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithTag("open_recent").assertIsFocused().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
        compose.onNodeWithTag("recent_list").assertIsDisplayed()
        compose.onNodeWithTag("track_${first.first()}").assertIsDisplayed().performClick()
        waitFor { player.state.value.current?.id == first.first() }
        compose.runOnIdle { player.stop() }
        compose.onNodeWithTag("recent_USB").performClick()
        compose.onNodeWithTag("recent_empty").assertIsDisplayed()
        compose.onNodeWithTag("recent_LOCAL").performClick()
        compose.onNodeWithTag("track_${first.first()}").assertIsDisplayed()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("library_more").assertIsDisplayed()
    }

    @Test fun recentlyAddedLoadsNextPageAndRetainsDisconnectedUsbRows() {
        provider("bulk", "81")
        runBlocking { library.refresh() }
        val rows = runBlocking { library.pageRecentTracks(limit = 100).items }
        assertEquals(83, rows.size)
        compose.onNodeWithTag("nav_library").performClick()
        compose.onNodeWithTag("library_more").performClick()
        compose.onNodeWithTag("open_recent").performClick()
        waitFor { compose.onAllNodesWithTag("track_${rows.first().id}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("recent_list").performScrollToNode(hasTestTag("recent_more"))
        compose.onNodeWithTag("recent_more").performClick()
        waitFor { compose.onAllNodesWithTag("recent_more").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("recent_list").performScrollToNode(hasTestTag("track_${rows.last().id}"))
        compose.onNodeWithTag("track_${rows.last().id}").assertIsDisplayed()
        provider("unavailable", "true")
        runBlocking { library.refresh() }
        val unavailable = runBlocking { library.pageRecentTracks(limit = 100) }
        assertEquals(rows.map { it.id }, unavailable.items.map { it.id })
        assertTrue(unavailable.items.none { it.available })
    }

    @Test fun bulkPlaylistCommitIsAtomicOrderedPersistentAndProfileScoped() = runBlocking {
        val store = graph.collections
        waitFor { store.state.value.ready }
        val ids = library.testTracks.map { it.id }.asReversed()
        val name = "Batch-${System.nanoTime()}"
        assertTrue(store.edit(localProfile, dev.petrov.ymplayer2.core.CollectionEdit.CreateMany(name, ids + ids.first())))
        val list = store.state.value.profile(localProfile).playlists.single { it.name == name }
        try {
            assertEquals(ids, list.tracks.map { it.id })
            assertFalse(store.edit(localProfile, dev.petrov.ymplayer2.core.CollectionEdit.AddMany(list.id, listOf(ids.first(), "missing"))))
            assertEquals(ids, store.state.value.profile(localProfile).playlists.single { it.id == list.id }.tracks.map { it.id })
            assertFalse(store.state.value.profile(roadProfile).playlists.any { it.id == list.id })
            store.reload()
            assertEquals(ids, store.state.value.profile(localProfile).playlists.single { it.id == list.id }.tracks.map { it.id })
        } finally { store.edit(localProfile, dev.petrov.ymplayer2.core.CollectionEdit.Delete(list.id)) }
    }

    @Test fun bulkSelectionSurvivesLocalSearchPaginationAndAddsInChosenOrder() {
        provider("bulk", "81")
        runBlocking { library.refresh() }
        val rows = runBlocking { library.pageTracks(CatalogFilter(query = "bulk"), limit = 100).items }
        val first = rows[5]; val last = rows.last()
        val store = graph.collections
        waitFor { store.state.value.ready }
        val name = "Selection-${System.nanoTime()}"
        assertTrue(runBlocking { store.edit(localProfile, dev.petrov.ymplayer2.core.CollectionEdit.Create(name)) })
        val list = store.state.value.profile(localProfile).playlists.single { it.name == name }
        compose.runOnIdle { player.clearQueue() }
        waitFor { player.state.value.queueCount == 0 }
        fun action(tag: String) {
            waitFor { compose.onAllNodesWithTag("local_search_loading").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("catalog_list").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).performClick()
        }
        try {
            compose.onNodeWithTag("nav_search").performClick()
            compose.onNodeWithTag("search_input").performTextInput("bulk")
            compose.onNodeWithTag("search_input").performImeAction()
            action("bulk_start")
            action("select_${first.id}")
            action("catalog_more")
            action("select_${last.id}")
            compose.onNodeWithTag("select_${last.id}").assertIsOn()
            compose.onNodeWithTag("bulk_count").assertTextContains("2", substring = true)
            assertFalse(player.state.value.playing)
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            if (bitmap != null) {
                java.io.File(compose.activity.getExternalFilesDir(null), "bulk-ui.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            compose.onNodeWithTag("bulk_playlist").performClick()
            compose.onNodeWithTag("bulk_playlist_${list.id}").performClick()
            waitFor { store.state.value.profile(localProfile).playlists.single { it.id == list.id }.tracks.size == 2 }
            assertEquals(listOf(first.id, last.id), store.state.value.profile(localProfile).playlists.single { it.id == list.id }.tracks.map { it.id })
            action("bulk_start")
            action("select_${last.id}")
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("select_${last.id}").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
            compose.onNodeWithTag("select_${last.id}").assertIsFocused().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
            compose.onNodeWithTag("select_${last.id}").assertIsOff()
            compose.onNodeWithTag("select_${last.id}").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
            action("select_${first.id}")
            compose.onNodeWithTag("bulk_enqueue").performClick()
            waitFor { player.state.value.queueCount == 2 }
            assertEquals(listOf(last.id, first.id), runBlocking { player.queuePage(0).items.map { it.id } })
            assertFalse(player.state.value.playing)
        } finally { runBlocking { store.edit(localProfile, dev.petrov.ymplayer2.core.CollectionEdit.Delete(list.id)) } }
    }

    @Test fun recentBulkSelectionCreatesLocalPlaylistThroughNameDialog() {
        val store = graph.collections
        waitFor { store.state.value.ready }
        val ids = runBlocking { library.pageRecentTracks().items.map { it.id } }
        val name = "Recent-batch-${System.nanoTime()}"
        compose.onNodeWithTag("nav_library").performClick()
        compose.onNodeWithTag("library_more").performClick()
        compose.onNodeWithTag("open_recent").performClick()
        compose.onNodeWithTag("bulk_start").performClick()
        for (id in ids) {
            compose.onNodeWithTag("recent_list").performScrollToNode(hasTestTag("select_$id"))
            compose.onNodeWithTag("select_$id").performClick()
        }
        compose.onNodeWithTag("bulk_playlist").performClick()
        compose.onNodeWithTag("bulk_new_playlist").performClick()
        compose.onNodeWithTag("playlist_name").performTextInput(name)
        compose.onNodeWithTag("playlist_save").performClick()
        waitFor { store.state.value.profile(localProfile).playlists.any { it.name == name } }
        val list = store.state.value.profile(localProfile).playlists.single { it.name == name }
        try {
            assertEquals(ids, list.tracks.map { it.id })
            waitFor { compose.onAllNodesWithTag("bulk_start").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("bulk_start").assertIsDisplayed()
        } finally { runBlocking { store.edit(localProfile, dev.petrov.ymplayer2.core.CollectionEdit.Delete(list.id)) } }
    }

    @Test fun bulkSelectionResetsOnQueryProfileSectionAndBack() {
        compose.onNodeWithTag("nav_search").performClick()
        fun action(tag: String) {
            waitFor { compose.onAllNodesWithTag("local_search_loading").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("catalog_list").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).performClick()
        }
        fun query(value: String) {
            compose.onNodeWithTag("catalog_list").performScrollToNode(hasTestTag("search_input"))
            compose.onNodeWithTag("search_input").performTextReplacement(value)
            compose.onNodeWithTag("search_input").performImeAction()
        }
        query("one")
        val id = library.testTracks.first { it.title.contains("one", true) }.id
        action("bulk_start"); action("select_$id")
        query("on")
        action("bulk_start")
        compose.onNodeWithTag("bulk_count").assertTextContains("0", substring = true)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("bulk_start").assertIsDisplayed()
        action("bulk_start"); action("select_$id")
        compose.runOnIdle { player.switchProfile(roadProfile) }
        waitFor { player.state.value.profileId == roadProfile }
        query("one")
        action("bulk_start")
        compose.onNodeWithTag("bulk_count").assertTextContains("0", substring = true)
        compose.onNodeWithTag("nav_library").performClick()
        compose.onNodeWithTag("bulk_start").performClick()
        compose.onNodeWithTag("files_play_selected").assertIsNotEnabled()
    }

    @Test fun unsupportedAiffIsExcludedEvenWithAudioMimeAndWavExtensionFallbackRemains() = runBlocking {
        provider("unsupportedFormats", "true")
        try {
            library.refresh()
            val tracks = library.testTracks
            assertEquals(3, tracks.size)
            assertTrue(tracks.any { it.uri?.contains("fallback.WAV") == true })
            assertFalse(tracks.any { it.uri?.contains("ignored.") == true || it.uri?.contains("audio-aiff") == true })
        } finally { provider("unsupportedFormats", "false"); library.refresh() }
    }

    @Test fun diskIndexPaginatesGroupsAndRetainsUnavailableDocuments() = runBlocking {
        val first = library.pageTracks(CatalogFilter(), limit = 1)
        val second = library.pageTracks(CatalogFilter(), offset = 1, limit = 1)
        assertEquals(2, first.total)
        assertEquals(2, second.total)
        assertTrue(first.hasMore)
        assertNotEquals(first.items.single().id, second.items.single().id)
        assertEquals(second.items.single().id, library.adjacentTrack(first.items.single().id, 1)?.id)
        val initialWindow = requireNotNull(library.playbackWindow(first.items.single().id, Source.LOCAL))
        assertEquals(0, initialWindow.index)
        assertEquals(2, initialWindow.visible.total)
        assertEquals(listOf(first.items.single().id, second.items.single().id), initialWindow.media.map { it.id })
        assertNull(library.playbackWindow(first.items.single().id, Source.USB))
        assertEquals(first.items.single().id, library.adjacentTrack(second.items.single().id, -1)?.id)
        assertNull(library.adjacentTrack(second.items.single().id, 1))
        assertEquals(first.items.single().id, library.adjacentTrack(second.items.single().id, 1, wrap = true)?.id)
        assertNull(library.adjacentTrack(first.items.single().id, 1, Source.USB))
        assertEquals(1, library.pageTracks(CatalogFilter(query = "one")).total)
        assertEquals(0, library.pageTracks(CatalogFilter(source = Source.USB)).total)
        val groups = library.pageGroups(CatalogFilter(), CatalogDimension.FOLDERS)
        assertEquals(2, groups.items.sumOf { it.count })

        provider("unavailable", "true")
        library.refresh()
        val unavailable = library.pageTracks(CatalogFilter())
        assertEquals(first.items.map { it.id }.toSet() + second.items.map { it.id }, unavailable.items.map { it.id }.toSet())
        assertTrue(unavailable.items.none { it.available })
        assertTrue(requireNotNull(library.playbackWindow(first.items.single().id)).media.isEmpty())
        assertNull(library.adjacentTrack(first.items.single().id, 1))
        assertEquals(0, library.pageTracks(CatalogFilter(availableOnly = true)).total)
        provider("unavailable", "false")
        library.refresh()
        assertEquals(2, library.pageTracks(CatalogFilter(availableOnly = true)).total)
    }

    @Test fun localSearchReadsDiskIndexAndOpensSelectedTrack() {
        val id = library.testTracks.single { it.title == "one" }.id
        compose.onNodeWithTag("nav_search").performClick()
        compose.onNodeWithTag("search_input").performTextInput("one")
        compose.onNodeWithTag("catalog_list").performScrollToNode(hasTestTag("track_$id"))
        compose.onNodeWithTag("track_$id").assertIsDisplayed().performClick()
        waitFor { player.state.value.current?.id == id }
    }

    @Test fun indexedSelectionsRestoreAndQueuedCommandsNeverEnumerateSnapshot() {
        provider("bulk", "60")
        runBlocking { library.refresh() }
        val order = runBlocking { library.pageTracks(CatalogFilter(), limit = 100).items }
        val context = object : ContextWrapper(compose.activity) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("cursor-test-$name", mode)
        }
        context.getSharedPreferences("playback", Context.MODE_PRIVATE).edit().clear().commit()
        var gate: CompletableDeferred<Unit>? = null
        val indexed = object : IndexedLocalLibrary by library {
            override fun tracks(profileId: String): List<Track> = error("Full catalog snapshot must not be enumerated")
            override suspend fun playbackWindow(currentId: String?, source: Source?): LocalPlaybackWindow? {
                gate?.await()
                return library.playbackWindow(currentId, source)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var cursor: AndroidPlayback
        lateinit var engine: ExoPlayer
        compose.runOnIdle {
            cursor = AndroidPlayback(context, indexed, scope)
            engine = ExoPlayer.Builder(context).build()
            cursor.attach(engine)
        }
        try {
            waitFor { cursor.state.value.connected && cursor.state.value.queueCount == 62 }
            assertEquals(order.first().id, cursor.state.value.current?.id)
            gate = CompletableDeferred()
            compose.runOnIdle { cursor.select(order[50].id); cursor.seek(7); cursor.sessionPause() }
            assertFalse(cursor.state.value.playing)
            gate.complete(Unit); gate = null
            waitFor { cursor.state.value.current?.id == order[50].id && cursor.state.value.positionSeconds == 7 && !cursor.state.value.playing }
            assertFalse(cursor.state.value.playing)
            assertFalse(compose.runOnIdle { engine.playWhenReady })
            assertEquals(46, cursor.state.value.queueOffset)
            assertTrue(compose.runOnIdle { engine.mediaItemCount } <= 29)
            compose.runOnIdle {
                engine.setMediaItems(listOf(engine.currentMediaItem!!), 0, 7_000)
                cursor.skip(1)
            }
            waitFor { cursor.state.value.current?.id == order[51].id && !cursor.state.value.playing }
            compose.runOnIdle { cursor.select(order[50].id); cursor.seek(7); cursor.sessionPause() }
            waitFor { cursor.state.value.current?.id == order[50].id && cursor.state.value.positionSeconds == 7 && !cursor.state.value.playing }
            compose.runOnIdle { cursor.detach(); engine.release() }
            compose.waitForIdle()
            compose.runOnIdle { engine = ExoPlayer.Builder(context).build(); cursor.attach(engine) }
            waitFor { cursor.state.value.connected && cursor.state.value.current?.id == order[50].id }
            assertEquals(7, cursor.state.value.positionSeconds)
            assertFalse(cursor.state.value.playing)
            compose.runOnIdle { engine.clearMediaItems(); cursor.setRepeatMode(RepeatMode.ALL) }
            waitFor { compose.runOnIdle { engine.mediaItemCount > 0 } && cursor.state.value.current?.id == order[50].id }
            compose.runOnIdle { cursor.setRepeatMode(RepeatMode.ONE); cursor.setRepeatMode(RepeatMode.OFF) }
            provider("unavailable", "true"); runBlocking { library.refresh() }
            waitFor { cursor.state.value.current?.available == false }
            assertEquals(7, cursor.state.value.positionSeconds)
            provider("unavailable", "false"); runBlocking { library.refresh() }
            waitFor { cursor.state.value.current?.available == true }
            assertEquals(7, cursor.state.value.positionSeconds)
            assertFalse(cursor.state.value.playing)
            compose.runOnIdle { cursor.chooseSource(Source.USB) }
            waitFor { cursor.state.value.queueCount == 0 }
            compose.runOnIdle { cursor.select(order[50].id); cursor.sessionPause() }
            waitFor { cursor.state.value.current?.id == order[50].id && !cursor.state.value.playing }
            assertNull(cursor.state.value.automaticSource)
            compose.runOnIdle { cursor.chooseSource(Source.LOCAL) }
            waitFor { cursor.state.value.current?.id == order.first().id }
            compose.runOnIdle { cursor.switchProfile(guestProfile); cursor.chooseSource(Source.LOCAL) }
            waitFor { cursor.state.value.profileId == guestProfile && cursor.state.value.queueCount == 62 }
            assertFalse(cursor.state.value.playing)
            compose.runOnIdle { cursor.setRepeatMode(RepeatMode.ALL); cursor.select(order.last().id); cursor.seek(29) }
            waitFor { cursor.state.value.current?.id == order.first().id }
            assertTrue(compose.runOnIdle { engine.mediaItemCount } <= 29)
            compose.runOnIdle { cursor.setShuffle(true); cursor.sessionPause() }
            waitFor { cursor.state.value.shuffle && !cursor.state.value.playing &&
                compose.runOnIdle { engine.mediaItemCount <= 3 } }
            val shuffledCurrent = cursor.state.value.current!!.id
            compose.runOnIdle { cursor.skip(1) }
            waitFor { cursor.state.value.current?.id != shuffledCurrent }
            val restoredId = cursor.state.value.current!!.id
            compose.runOnIdle { cursor.detach(); engine.release() }
            compose.waitForIdle()
            compose.runOnIdle { engine = ExoPlayer.Builder(context).build(); cursor.attach(engine) }
            waitFor { cursor.state.value.connected && cursor.state.value.current?.id == restoredId &&
                cursor.state.value.shuffle && cursor.state.value.repeatMode == RepeatMode.OFF }
            assertFalse(cursor.state.value.playing)
            assertTrue(compose.runOnIdle { engine.mediaItemCount } <= 3)
        } finally {
            compose.runOnIdle { cursor.detach(); engine.release(); scope.cancel() }
        }
    }

    @Test fun independentRootsKeepTheirRowsAndCountsWhenOneScanFailsOrIsForgotten() {
        provider("duplicateFirst", "true")
        provider("grantSecondary")
        runBlocking { library.addFolder(TestMusicProvider.secondaryTree.toString(), Source.USB) }
        assertEquals(listOf(2, 1), library.state.value.roots.map { it.trackCount })
        assertEquals(3, library.testTracks.size)
        assertTrue(library.state.value.tracks.isEmpty())
        provider("secondaryUnavailable", "true"); runBlocking { library.refresh() }
        assertEquals(2, library.testTracks.count { it.available })
        assertFalse(library.testTracks.single { it.source == Source.USB }.available)
        assertNotNull(library.state.value.roots.last().issue)
        assertEquals(listOf(2, 1), library.state.value.roots.map { it.trackCount })
        runBlocking { library.forgetFolder(TestMusicProvider.tree.toString()) }
        assertEquals(1, library.testTracks.size)
        assertEquals(TestMusicProvider.secondaryTree.toString(), library.state.value.roots.single().uri)
        provider("secondaryUnavailable", "false"); runBlocking { library.refresh() }
        assertTrue(library.testTracks.single().available)
        runBlocking { library.forgetFolder(TestMusicProvider.secondaryTree.toString()) }
        assertTrue(library.testTracks.isEmpty())
        assertTrue(library.state.value.roots.isEmpty())
        provider("grant")
        compose.activity.contentResolver.openFileDescriptor(android.provider.DocumentsContract.buildDocumentUriUsingTree(TestMusicProvider.tree, "one.wav"), "r")!!.use {
            assertTrue(it.statSize > 0)
        }
    }

    @Test fun manualReferencesUseSelectedIdsAndKeepCommandOrderDuringIo() {
        provider("bulk", "60"); runBlocking { library.refresh() }
        val order = library.testTracks
        assertEquals(62, library.state.value.roots.single().trackCount)
        assertTrue(library.state.value.tracks.isEmpty())
        val context = object : ContextWrapper(compose.activity) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("references-test-$name", mode)
        }
        context.getSharedPreferences("playback", Context.MODE_PRIVATE).edit().clear().commit()
        val requested = java.util.concurrent.CopyOnWriteArrayList<Set<String>>()
        var gate: CompletableDeferred<Unit>? = null
        val indexed = object : IndexedLocalLibrary by library {
            override fun tracks(profileId: String): List<Track> = error("A manual list must not read the entire catalog")
            override suspend fun tracksByIds(ids: Collection<String>): Map<String, Track> {
                requested += ids.toSet()
                gate?.await()
                return library.tracksByIds(ids)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var cursor: AndroidPlayback
        lateinit var engine: ExoPlayer
        compose.runOnIdle { cursor = AndroidPlayback(context, indexed, scope); engine = ExoPlayer.Builder(context).build(); cursor.attach(engine) }
        try {
            waitFor { cursor.state.value.connected && cursor.state.value.queueCount == 62 }
            val selected = listOf(order[50].id, order[4].id, order[20].id)
            gate = CompletableDeferred()
            compose.runOnIdle { cursor.playQueue(selected, order[4].id); cursor.seek(7); cursor.sessionPause() }
            assertFalse(cursor.state.value.playing)
            gate.complete(Unit); gate = null
            waitFor { cursor.state.value.current?.id == order[4].id && cursor.state.value.positionSeconds == 7 && !cursor.state.value.playing }
            assertEquals(selected, cursor.state.value.queue.map(Track::id))
            compose.runOnIdle { cursor.moveInQueue(order[20].id, 0); cursor.removeFromQueue(order[50].id); cursor.enqueue(order[33].id) }
            val edited = listOf(order[20].id, order[4].id, order[33].id)
            waitFor { cursor.state.value.queue.map(Track::id) == edited }
            assertEquals(order[4].id, cursor.state.value.current?.id)
            assertEquals(7, cursor.state.value.positionSeconds)
            compose.runOnIdle { cursor.setRepeatMode(RepeatMode.ALL); cursor.setShuffle(true) }
            waitFor { cursor.state.value.shuffle && cursor.state.value.repeatMode == RepeatMode.OFF }
            compose.runOnIdle { cursor.detach(); engine.release() }
            compose.waitForIdle()
            compose.runOnIdle { engine = ExoPlayer.Builder(context).build(); cursor.attach(engine) }
            waitFor { cursor.state.value.connected && cursor.state.value.queue.map(Track::id) == edited }
            assertEquals(7, cursor.state.value.positionSeconds)
            assertTrue(cursor.state.value.shuffle); assertEquals(RepeatMode.OFF, cursor.state.value.repeatMode)
            assertFalse(cursor.state.value.playing)
            provider("unavailable", "true"); runBlocking { library.refresh() }
            waitFor { cursor.state.value.current?.available == false }
            assertEquals(7, cursor.state.value.positionSeconds)
            provider("unavailable", "false"); runBlocking { library.refresh() }
            try { waitFor { cursor.state.value.current?.available == true } }
            catch (e: Exception) { throw AssertionError("Manual recovery: ${cursor.state.value}; catalog=${library.state.value}; requested=${requested.size}", e) }
            assertEquals(edited, cursor.state.value.queue.map(Track::id))
            assertFalse(cursor.state.value.playing)
            assertTrue(requested.isNotEmpty() && requested.all { it.size <= 3 })
        } finally { compose.runOnIdle { cursor.detach(); engine.release(); scope.cancel() } }
    }

    @Test fun largeManualOrderUsesThreeMediaItemsAndRestoresAllReferences() {
        provider("bulk", "60"); runBlocking { library.refresh() }
        waitFor { player.state.value.queueCount == 62 }
        val rows = library.testTracks.reversed()
        val ids = rows.map(Track::id)
        val context = object : ContextWrapper(compose.activity) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("large-references-test-$name", mode)
        }
        context.getSharedPreferences("playback", 0).edit().clear().commit()
        val requested = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val indexed = object : IndexedLocalLibrary by library {
            override fun tracks(profileId: String): List<Track> = error("No full metadata snapshot")
            override suspend fun tracksByIds(ids: Collection<String>): Map<String, Track> {
                requested += ids.size
                return library.tracksByIds(ids)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var cursor: AndroidPlayback
        lateinit var engine: ExoPlayer
        compose.runOnIdle { cursor = AndroidPlayback(context, indexed, scope); engine = ExoPlayer.Builder(context).build(); cursor.attach(engine) }
        try {
            waitFor { cursor.state.value.connected }
            compose.runOnIdle { cursor.playQueue(ids, ids[10]) }
            waitFor { cursor.state.value.referenceQueue && cursor.state.value.current?.id == ids[10] && cursor.state.value.playing }
            compose.runOnIdle { cursor.seek(7); cursor.toggle() }
            waitFor { cursor.state.value.referenceQueue && cursor.state.value.current?.id == ids[10] && !cursor.state.value.playing && cursor.state.value.positionSeconds == 7 }
            assertEquals(62, cursor.state.value.queueCount)
            assertTrue(cursor.state.value.queue.size <= 3)
            assertTrue(compose.runOnIdle { engine.mediaItemCount } <= 3)
            assertTrue(requested.all { it <= 3 })
            assertTrue(ids[55] in cursor.state.value.explicitQueueIds.orEmpty())
            compose.runOnIdle { cursor.moveInQueue(ids[55], 0); cursor.removeFromQueue(ids[45]) }
            val edited = ids.toMutableList().apply { add(0, removeAt(55)); remove(ids[45]) }
            waitFor { cursor.state.value.queueCount == 61 && cursor.state.value.index == edited.indexOf(ids[10]) }
            assertEquals(7, cursor.state.value.positionSeconds)
            assertEquals(edited.subList(50, 57), runBlocking { cursor.queuePage(50, 7).items.map(Track::id) })
            requested.clear()
            compose.runOnIdle { cursor.enqueue(ids[45]); cursor.setRepeatMode(RepeatMode.ALL); cursor.setShuffle(true) }
            waitFor { cursor.state.value.queueCount == 62 && cursor.state.value.shuffle && cursor.state.value.repeatMode == RepeatMode.OFF }
            val first = cursor.state.value.current!!.id
            val visited = mutableSetOf<String>()
            repeat(62) {
                val current = cursor.state.value.current!!.id
                assertTrue("Repeated manual shuffle ID", visited.add(current))
                compose.runOnIdle { cursor.skip(1) }
                waitFor { cursor.state.value.current?.id != current }
                assertTrue(compose.runOnIdle { engine.mediaItemCount } <= 3)
            }
            assertEquals(ids.toSet(), visited)
            assertEquals(first, cursor.state.value.current?.id)
            assertTrue(requested.all { it <= 3 })
            compose.runOnIdle { cursor.seek(7); cursor.detach(); engine.release() }
            val saved = JSONObject(context.getSharedPreferences("playback", 0).getString("queue:$localProfile", "{}")!!)
            assertTrue(saved.getBoolean("referenceOrder"))
            assertEquals(0, saved.getJSONArray("ids").length())
            assertEquals(1, saved.getJSONArray("tracks").length())
            assertEquals(62, org.json.JSONArray(context.getSharedPreferences("playback", 0).getString("references:$localProfile", "[]")!!).length())
            assertFalse(saved.getJSONArray("tracks").getJSONObject(0).has("uri"))
            compose.runOnIdle { engine = ExoPlayer.Builder(context).build(); cursor.attach(engine) }
            waitFor { cursor.state.value.connected && cursor.state.value.current?.id == first && cursor.state.value.queueCount == 62 }
            assertEquals(7, cursor.state.value.positionSeconds)
            assertFalse(cursor.state.value.playing)
            assertTrue(cursor.state.value.shuffle)
            assertTrue(compose.runOnIdle { engine.mediaItemCount } <= 3)
            runBlocking { library.forgetFolder(TestMusicProvider.tree.toString()) }
            waitFor { cursor.state.value.current?.available == false }
            assertEquals(62, cursor.state.value.queueCount)
            val missing = runBlocking { cursor.queuePage(50, 3) }
            assertTrue(missing.items.none(Track::available))
            assertTrue(missing.items.all { it.title in rows.map(Track::title) })
            // Selecting the removed folder again grants a fresh URI permission via the picker.
            provider("grant")
            runBlocking { library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
            assertNull(library.state.value.issue)
            waitFor { cursor.state.value.current?.available == true }
            assertFalse(cursor.state.value.playing)
            assertEquals(7, cursor.state.value.positionSeconds)
        } finally { compose.runOnIdle { cursor.detach(); engine.release(); scope.cancel() } }
    }

    @Test fun legacyManualCheckpointMigratesWithoutChangingOrderOrPosition() {
        val tracks = library.testTracks.reversed()
        val context = object : ContextWrapper(compose.activity) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("legacy-references-test-$name", mode)
        }
        val old = JSONObject().put("ids", org.json.JSONArray(tracks.map(Track::id)))
            .put("tracks", org.json.JSONArray(tracks.map { JSONObject().put("id", it.id).put("title", it.title)
                .put("artist", it.artist).put("source", it.source.name).put("duration", it.durationSeconds).put("tint", it.tint) }))
            .put("current", tracks.first().id).put("position", 9).put("followLibrary", false)
        val prefs = context.getSharedPreferences("playback", 0)
        prefs.edit().clear().putString("profile", localProfile).putString("queue:$localProfile", old.toString())
            .putString("repeat:$localProfile", "ALL").putBoolean("shuffle:$localProfile", true).commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var cursor: AndroidPlayback
        lateinit var engine: ExoPlayer
        compose.runOnIdle { cursor = AndroidPlayback(context, library, scope); engine = ExoPlayer.Builder(context).build(); cursor.attach(engine) }
        try {
            waitFor { cursor.state.value.connected && cursor.state.value.current?.id == tracks.first().id }
            assertEquals(9, cursor.state.value.positionSeconds)
            assertFalse(cursor.state.value.playing)
            assertTrue(cursor.state.value.shuffle); assertEquals(RepeatMode.OFF, cursor.state.value.repeatMode)
            assertEquals(tracks.map(Track::id), runBlocking { cursor.queuePage(0, 3).items.map(Track::id) })
            val converted = JSONObject(prefs.getString("queue:$localProfile", "{}")!!)
            assertTrue(converted.getBoolean("referenceOrder"))
            assertEquals(0, converted.getJSONArray("ids").length())
            assertEquals(tracks.map(Track::id), org.json.JSONArray(prefs.getString("references:$localProfile", "[]")!!).let { rows ->
                (0 until rows.length()).map { rows.getJSONObject(it).getString("id") }
            })
            assertTrue(compose.runOnIdle { engine.mediaItemCount } <= 3)
        } finally { compose.runOnIdle { cursor.detach(); engine.release(); scope.cancel() } }
    }

    @Test fun refreshRequestedDuringOldScanRechecksNewlyAvailableStorage() = runBlocking {
        provider("unavailable", "true"); provider("holdScan")
        try {
            val old = async(Dispatchers.IO) { library.refresh() }
            assertTrue(withContext(Dispatchers.IO) { provider("waitScan")?.getBoolean("entered") == true })
            provider("unavailable", "false")
            // UNDISTPATCHED records this request before releasing the older scan's query.
            val current = async(start = CoroutineStart.UNDISPATCHED) { library.refresh() }
            provider("releaseScan")
            old.await(); current.await()
            val rows = library.pageTracks(CatalogFilter()).items
            assertEquals(2, rows.size)
            assertTrue(rows.all(Track::available))
            assertNull(library.state.value.roots.single().issue)
        } finally { provider("unavailable", "false"); provider("releaseScan") }
    }

    @Test fun followedLibraryCheckpointIsCompactAndRestoresItsOrder() {
        provider("extra")
        runBlocking { library.refresh() }
        waitFor { player.state.value.queue.size == 4 }
        val order = player.state.value.queue.map { it.id }
        val selected = order[1]
        compose.runOnIdle { player.select(selected); player.seek(7) }
        val prefs = graph.getSharedPreferences("playback", 0)
        waitFor { player.state.value.current?.id == selected && player.state.value.positionSeconds >= 7 &&
            JSONObject(prefs.getString("queue:$localProfile", "{}")!!).optString("current") == selected }
        val saved = JSONObject(prefs.getString("queue:$localProfile", "{}")!!)
        assertTrue(saved.getBoolean("followLibrary"))
        assertEquals(0, saved.getJSONArray("ids").length())
        assertEquals(1, saved.getJSONArray("tracks").length())
        assertEquals(selected, saved.getJSONArray("tracks").getJSONObject(0).getString("id"))
        compose.runOnIdle { compose.activity.stopService(Intent(compose.activity, AudioService::class.java)) }
        waitFor { !player.state.value.connected }
        compose.runOnIdle { player.connect() }
        waitFor { player.state.value.connected && player.state.value.queue.map { it.id } == order }
        assertEquals(selected, player.state.value.current?.id)
        assertTrue(player.state.value.positionSeconds >= 7)
        assertFalse(player.state.value.playing)
    }

    @Test fun followedLibraryKeepsMedia3WindowBoundedAcrossSelectionsAndModes() {
        provider("bulk", "60")
        runBlocking { library.refresh() }
        waitFor { player.state.value.queueCount == 62 }
        val order = runBlocking { player.queuePage(0, 62).items.map { it.id } }
        val indexedWindow = runBlocking { requireNotNull(library.playbackWindow(order[25])) }
        assertEquals(25, indexedWindow.index)
        assertEquals(62, indexedWindow.visible.total)
        assertEquals(21, indexedWindow.visible.offset)
        assertEquals(order.subList(21, 50), indexedWindow.visible.items.map { it.id })
        assertEquals(order.subList(21, 50), indexedWindow.media.map { it.id })
        assertTrue(player.state.value.automaticLocal)
        assertTrue(player.state.value.queue.size <= 29)
        val browser = MediaBrowser.Builder(compose.activity,
            SessionToken(compose.activity, ComponentName(compose.activity, AudioService::class.java)))
            .buildAsync().get(20, TimeUnit.SECONDS)
        try {
            assertTrue(compose.runOnIdle { browser.mediaItemCount } <= 29)
            compose.runOnIdle { player.select(order[24]); player.seek(29) }
            waitFor { player.state.value.current?.id == order[25] && player.state.value.queueOffset == 21 }
            assertTrue(compose.runOnIdle { browser.mediaItemCount } <= 29)
            compose.runOnIdle { player.skip(1) }
            waitFor { player.state.value.current?.id == order[26] && player.state.value.queueOffset == 22 }
            compose.runOnIdle { player.select(order[50]) }
            waitFor { player.state.value.current?.id == order[50] }
            assertTrue(compose.runOnIdle { browser.mediaItemCount } <= 29)
            compose.runOnIdle { player.setRepeatMode(RepeatMode.ONE); player.select(order[24]); player.skip(1) }
            waitFor { player.state.value.current?.id == order[25] }
            compose.runOnIdle { player.setRepeatMode(RepeatMode.OFF) }
            compose.runOnIdle { player.select(order[2]); player.skip(-1) }
            waitFor { player.state.value.current?.id == order[1] }
            compose.runOnIdle { player.setShuffle(true) }
            waitFor { compose.runOnIdle { browser.shuffleModeEnabled && browser.mediaItemCount <= 3 } }
            compose.runOnIdle { player.setShuffle(false); player.setRepeatMode(RepeatMode.ALL) }
            waitFor { compose.runOnIdle { !browser.shuffleModeEnabled && browser.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ALL && browser.mediaItemCount <= 29 } }
            compose.runOnIdle { player.setRepeatMode(RepeatMode.OFF) }
            waitFor { compose.runOnIdle { browser.mediaItemCount } <= 29 }
            assertEquals(order, runBlocking { player.queuePage(0, 62).items.map { it.id } })
            assertTrue(player.state.value.queue.size <= 29)
        } finally {
            compose.runOnIdle { browser.release() }
        }
    }

    @Test fun automaticShuffleVisitsAllIdsAndRepeatsWithoutFullMetadataQueue() {
        provider("bulk", "60"); runBlocking { library.refresh() }
        waitFor { player.state.value.queueCount == 62 }
        val ids = runBlocking { library.playableTrackIds(Source.LOCAL) }.toSet()
        val browser = MediaBrowser.Builder(compose.activity,
            SessionToken(compose.activity, ComponentName(compose.activity, AudioService::class.java)))
            .buildAsync().get(20, TimeUnit.SECONDS)
        try {
            compose.runOnIdle { browser.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL; browser.shuffleModeEnabled = true }
            waitFor { player.state.value.shuffle && player.state.value.repeatMode == RepeatMode.OFF &&
                compose.runOnIdle { browser.mediaItemCount <= 3 && browser.shuffleModeEnabled } }
            val first = player.state.value.current!!.id
            val visited = mutableSetOf<String>()
            repeat(ids.size) {
                val current = player.state.value.current!!.id
                assertTrue("Repeated ID before completing shuffle pass", visited.add(current))
                compose.runOnIdle { browser.seekToNextMediaItem() }
                waitFor { player.state.value.current?.id != current }
                assertTrue(compose.runOnIdle { browser.mediaItemCount } <= 3)
            }
            assertEquals(ids, visited)
            assertEquals(first, player.state.value.current?.id)
            compose.runOnIdle { browser.seekToPreviousMediaItem() }
            waitFor { player.state.value.current?.id != first }
            val previous = player.state.value.current!!.id
            compose.runOnIdle { browser.seekToNextMediaItem() }
            waitFor { player.state.value.current?.id == first }
            assertNotEquals(previous, first)
            compose.runOnIdle { browser.shuffleModeEnabled = false; browser.repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF }
            waitFor { !player.state.value.shuffle && player.state.value.repeatMode == RepeatMode.OFF }
        } finally { compose.runOnIdle { browser.release() } }
    }

    @Test fun safMetadataAndRealAudioContinueInBackground() {
        assertEquals(setOf("one", "two"), library.testTracks.map { it.title }.toSet())
        assertTrue(library.testTracks.all { it.durationSeconds == 30 && it.sizeBytes > 900000 })
        assertTrue(library.testTracks.any { it.folder.contains("nested") })
        compose.onNodeWithTag("player_play").performClick()
        waitFor { player.state.value.positionSeconds >= 2 && player.state.value.playing && !player.state.value.buffering }
        waitFor {
            graph.getSystemService(android.app.NotificationManager::class.java).activeNotifications.any {
                it.notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE != 0
            }
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val before = player.state.value.positionSeconds
        // This state comes from ExoPlayer's AudioTrack clock, not a demo timer.
        waitFor { player.state.value.positionSeconds >= before + 2 }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnIdle { player.seek(10); player.skip(1) }
        waitFor { player.state.value.current?.title == "two" && player.state.value.positionSeconds >= 1 }
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing }
        assertNull(player.state.value.error)
    }

    @Suppress("DEPRECATION")
    @Test fun transientExternalAudioFocusPausesAndRestoresPlayback() {
        val manager = compose.activity.getSystemService(AudioManager::class.java)
        val listener = AudioManager.OnAudioFocusChangeListener { }
        val request = if (android.os.Build.VERSION.SDK_INT >= 26) AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { }
            .build() else null
        compose.runOnIdle { player.select(library.testTracks.first().id) }
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, if (android.os.Build.VERSION.SDK_INT >= 26 && request != null) manager.requestAudioFocus(request)
                else manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT))
            waitFor { !player.state.value.playing }
        } finally {
            if (android.os.Build.VERSION.SDK_INT >= 26 && request != null) manager.abandonAudioFocusRequest(request) else manager.abandonAudioFocus(listener)
        }
        waitFor { player.state.value.playing }
    }

    @Test fun profileCheckpointsAndServiceRestartStayPaused() {
        compose.runOnIdle { player.seek(7); player.switchProfile(guestProfile) }
        waitFor { player.state.value.profileId == guestProfile }
        assertFalse(player.state.value.playing)
        compose.runOnIdle { player.seek(12); player.switchProfile(localProfile) }
        waitFor { player.state.value.profileId == localProfile && player.state.value.positionSeconds == 7 }
        assertEquals(7, player.state.value.positionSeconds)
        compose.activityRule.scenario.recreate()
        waitFor { player.state.value.positionSeconds == 7 }
        assertEquals(7, player.state.value.positionSeconds)
        val previous = engineIdentity()
        compose.runOnIdle { compose.activity.stopService(Intent(compose.activity, AudioService::class.java)) }
        waitFor { engineIdentity() !== previous }
        compose.runOnIdle { player.connect() }
        waitFor { player.state.value.connected && player.state.value.positionSeconds == 7 }
        assertFalse(player.state.value.playing)
        compose.runOnIdle { player.switchProfile(guestProfile) }
        waitFor { player.state.value.positionSeconds == 12 }
        assertFalse(player.state.value.playing)
    }

    @Test fun missingRootKeepsIndexAndForgetLeavesOriginalReadable() {
        val tracks = library.testTracks
        compose.runOnIdle { player.toggle() }
        waitFor { player.state.value.positionSeconds >= 1 }
        provider("unavailable", "true")
        runBlocking { library.refresh() }
        waitFor { !player.state.value.playing }
        assertEquals(tracks.map { it.id }, library.testTracks.map { it.id })
        assertTrue(library.testTracks.none { it.available })
        assertNotNull(library.state.value.roots.single().issue)
        provider("unavailable", "false")
        runBlocking { library.refresh() }
        waitFor { player.state.value.queue.size == 2 }
        assertTrue(library.testTracks.all { it.available })
        runBlocking { library.forgetFolder(TestMusicProvider.tree.toString()) }
        waitFor { player.state.value.queue.isEmpty() }
        provider("grant")
        runBlocking { library.addFolder(TestMusicProvider.tree.toString(), Source.USB) }
        assertEquals(2, library.testTracks.size)
        assertTrue(library.testTracks.all { it.source == Source.USB })
    }

    @Test fun brokenAudioReportsErrorAndNextTrackStillPlays() {
        provider("corrupt")
        runBlocking { library.refresh() }
        val broken = library.testTracks.single { it.title == "broken" }
        compose.runOnIdle { player.select(broken.id) }
        waitFor { player.state.value.error != null }
        assertFalse(player.state.value.playing)
        compose.runOnIdle { player.select(library.testTracks.single { it.title == "one" }.id) }
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
        assertNull(player.state.value.error)
        compose.runOnIdle { player.select(broken.id) }
        waitFor { player.state.value.error != null }
        compose.runOnIdle { player.removeFromQueue(broken.id) }
        waitFor { player.state.value.queue.none { it.id == broken.id } && player.state.value.error == null }
        assertNull(player.state.value.error)
        assertFalse(player.state.value.playing)
    }
    @Test fun queueEditsKeepAudioClockAndPersistIntentionalEmptyQueue() {
        val one = library.testTracks.single { it.title == "one" }.id
        val two = library.testTracks.single { it.title == "two" }.id
        compose.runOnIdle { player.select(one); player.seek(7) }
        waitFor { player.state.value.positionSeconds >= 8 }
        compose.runOnIdle { player.moveInQueue(one, 1); player.removeFromQueue(two) }
        waitFor { player.state.value.queue.size == 1 && player.state.value.positionSeconds >= 9 }
        assertEquals(one, player.state.value.current?.id)
        assertTrue(player.state.value.playing)
        compose.runOnIdle { player.enqueue(two); player.enqueue(two); player.moveInQueue(two, -1) }
        waitFor { player.state.value.queue.map(Track::id) == listOf(one, two) }
        assertEquals(listOf(one, two), player.state.value.queue.map { it.id })
        assertTrue(player.state.value.positionSeconds >= 9)
        compose.runOnIdle { player.removeFromQueue(one) }
        waitFor { player.state.value.current?.id == two && !player.state.value.playing }
        compose.runOnIdle { player.clearQueue() }
        runBlocking { library.refresh() }
        assertTrue(player.state.value.queue.isEmpty())
        val previous = engineIdentity()
        compose.runOnIdle { compose.activity.stopService(Intent(compose.activity, AudioService::class.java)) }
        waitFor { engineIdentity() !== previous }
        compose.runOnIdle { player.connect() }
        waitFor { player.state.value.connected }
        assertTrue(player.state.value.queue.isEmpty())
        compose.runOnIdle { player.enqueue(two) }
        waitFor { player.state.value.current?.id == two }
        assertEquals(two, player.state.value.current?.id)
        assertFalse(player.state.value.playing)
    }
    @Test fun nativeRepeatAndShufflePersistPerProfileAndVisitEveryTrack() {
        provider("extra"); runBlocking { library.refresh() }
        waitFor { player.state.value.queue.size == 4 }
        val order = player.state.value.queue.map { it.id }
        val first = order.first()
        compose.runOnIdle { player.select(first); player.setRepeatMode(RepeatMode.ONE); player.seek(29) }
        waitFor { player.state.value.positionSeconds in 1..4 && player.state.value.playing }
        assertEquals(first, player.state.value.current?.id)
        compose.runOnIdle { player.skip(1) }
        waitFor { player.state.value.current?.id == order[1] }
        compose.runOnIdle { player.select(order.last()); player.setRepeatMode(RepeatMode.ALL); player.seek(29) }
        waitFor { player.state.value.current?.id == first }
        compose.runOnIdle { player.setShuffle(true) }
        val visited = mutableListOf<String>()
        repeat(order.size) {
            val id = player.state.value.current!!.id
            visited += id
            compose.runOnIdle { player.skip(1) }
            waitFor { player.state.value.current?.id != id }
        }
        assertEquals(order.toSet(), visited.toSet())
        assertEquals(first, player.state.value.current?.id)
        assertEquals(order, player.state.value.queue.map { it.id })
        compose.runOnIdle { player.switchProfile(guestProfile) }
        assertEquals(RepeatMode.OFF, player.state.value.repeatMode); assertFalse(player.state.value.shuffle)
        compose.runOnIdle { player.switchProfile(localProfile) }
        assertEquals(RepeatMode.OFF, player.state.value.repeatMode); assertTrue(player.state.value.shuffle)
        compose.runOnIdle { compose.activity.stopService(Intent(compose.activity, AudioService::class.java)) }
        waitFor { !player.state.value.connected }
        compose.runOnIdle { player.connect() }
        waitFor { player.state.value.connected }
        assertEquals(RepeatMode.OFF, player.state.value.repeatMode); assertTrue(player.state.value.shuffle)
        assertFalse(player.state.value.playing)
    }
    @Test fun modeAndQueueControlsOperateTheRealPlayer() {
        val one = library.testTracks.single { it.title == "one" }.id
        val two = library.testTracks.single { it.title == "two" }.id
        compose.onNodeWithTag("repeat_mode").performClick()
        compose.onNodeWithTag("shuffle_mode").performClick()
        assertEquals(RepeatMode.OFF, player.state.value.repeatMode); assertTrue(player.state.value.shuffle)
        compose.onNodeWithTag("player_queue").performClick()
        compose.onNodeWithTag("queue_edit").performClick()
        compose.onNodeWithTag("queue_down_$one").performScrollTo().performClick()
        waitFor { player.state.value.queue.map { it.id } == listOf(two, one) }
        assertEquals(listOf(two, one), player.state.value.queue.map { it.id })
        compose.onNodeWithTag("queue_remove_$one").performScrollTo().performClick()
        waitFor { player.state.value.queue.map { it.id } == listOf(two) }
        assertEquals(listOf(two), player.state.value.queue.map { it.id })
        compose.onNodeWithTag("queue_clear").performClick()
        waitFor { player.state.value.queue.isEmpty() }
        assertTrue(player.state.value.queue.isEmpty())
        compose.onNodeWithTag("nav_search").performClick()
        compose.onNodeWithTag("search_input").performTextInput("one")
        compose.onNodeWithTag("search_input").performImeAction()
        waitFor { compose.onAllNodesWithTag("local_search_loading").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("catalog_list").performScrollToNode(hasTestTag("enqueue_$one"))
        compose.onNodeWithTag("enqueue_$one").performClick()
        waitFor { player.state.value.queue.map { it.id } == listOf(one) }
        assertEquals(listOf(one), player.state.value.queue.map { it.id }); assertFalse(player.state.value.playing)
    }

    @Test fun queueLoadsFarRowsWithoutLosingDirectSelection() {
        provider("bulk", "100")
        runBlocking { library.refresh() }
        waitFor { player.state.value.queueCount == 102 }
        assertTrue(player.state.value.automaticLocal)
        assertTrue(player.state.value.queue.size <= 29)
        val diskPage = runBlocking { player.queuePage(80, 22) }
        val target = diskPage.items[15]
        assertEquals(102, diskPage.total)
        assertEquals(library.testTracks.subList(80, 102).map { it.id }, diskPage.items.map { it.id })
        compose.onNodeWithTag("player_queue").performClick()
        compose.onNodeWithTag("queue_list").performScrollToIndex(95)
        waitFor { compose.onAllNodesWithTag("track_card_${target.id}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("track_${target.id}").performClick()
        waitFor { player.state.value.current?.id == target.id && player.state.value.playing }
        assertTrue(player.state.value.queue.size <= 29)
        assertTrue(player.state.value.index in player.state.value.queueOffset until
            player.state.value.queueOffset + player.state.value.queue.size)
        compose.runOnIdle { player.moveInQueue(target.id, 94) }
        waitFor { player.state.value.referenceQueue && player.state.value.queueCount == 102 }
        assertTrue(player.state.value.queue.size <= 3)
        assertEquals(target.id, player.state.value.current?.id)
    }
}
