package dev.petrov.ymplayer2

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.playback.CatalogQueuePages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnlinePlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<OnlineTestActivity>()
    private val fixture get() = compose.activity.harness
    private val player get() = fixture.player
    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(20000, condition)
    @Before fun prepare() {
        waitFor { fixture.library.state.value.ready && player.state.value.connected }
        compose.runOnIdle {
            player.stop(); player.switchProfile("owner"); player.clearQueue()
            player.setRepeatMode(RepeatMode.OFF); player.setShuffle(false)
        }
        runBlocking { fixture.library.state.value.roots.forEach { fixture.library.forgetFolder(it.uri) } }
        compose.activity.contentResolver.call(android.net.Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { fixture.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { fixture.library.testTracks.size == 2 && compose.activity.search.state.value.signedIn }
    }
    @After fun stop() { compose.runOnIdle { player.stop() } }

    @Test fun playingTheVisibleCarPageDoesNotWaitForItsNeighbours() {
        val previous = fixture.onlineTrack(6)
        val selected = fixture.onlineTrack(7)
        val following = fixture.onlineTrack(8)
        val before = CompletableDeferred<Unit>()
        val after = CompletableDeferred<Unit>()
        compose.runOnIdle {
            player.playCatalogTracks(listOf(selected), selected.id, PlaybackOrigin(PlaybackSource.LIST),
                CatalogQueuePages(
                    before = flow { before.await(); emit(listOf(previous)) },
                    after = flow { after.await(); emit(listOf(following)) },
                ))
        }
        waitFor { player.state.value.let { it.current?.id == selected.id && it.playing && it.positionSeconds >= 1 } }
        assertEquals(1, player.state.value.queueCount)
        assertTrue(player.state.value.canSkipNext && player.state.value.canSkipPrevious)
        compose.runOnIdle { player.skip(-1) }
        assertEquals(selected.id, player.state.value.current?.id)
        before.complete(Unit)
        waitFor { player.state.value.current?.id == previous.id && player.state.value.playing }
        compose.runOnIdle { player.skip(1) }
        waitFor { player.state.value.current?.id == selected.id && player.state.value.positionSeconds >= 1 }
        val position = player.state.value.positionSeconds
        after.complete(Unit)
        waitFor { player.state.value.queueCount == 3 }
        assertEquals(listOf(previous.id, selected.id, following.id), runBlocking { player.queuePage(0).items.map(Track::id) })
        assertEquals(selected.id, player.state.value.current?.id)
        assertTrue(player.state.value.positionSeconds >= position)
    }

    @Test fun aFailedAndLateCarPageCannotReplaceCurrentPlayback() {
        checkLateCarPage(switchProfile = false)
    }

    @Test fun switchingProfilesCancelsCarPagesFromThePreviousAccount() {
        checkLateCarPage(switchProfile = true)
    }

    private fun checkLateCarPage(switchProfile: Boolean) {
        val selected = fixture.onlineTrack(7)
        val release = CompletableDeferred<Unit>()
        val loading = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        compose.runOnIdle {
            player.playCatalogTracks(listOf(selected), selected.id, PlaybackOrigin(PlaybackSource.LIST),
                CatalogQueuePages(
                    before = flow { throw MusicException(MusicFailure.NETWORK) },
                    after = flow {
                        try {
                            loading.complete(Unit)
                            release.await()
                            emit(listOf(fixture.onlineTrack(8)))
                        } finally { cancelled.complete(Unit) }
                    },
                ))
        }
        waitFor { loading.isCompleted && player.state.value.current?.id == selected.id && player.state.value.playing }
        if (switchProfile) {
            compose.runOnIdle { player.switchProfile("road") }
            waitFor { cancelled.isCompleted && player.state.value.profileId == "road" }
            release.complete(Unit)
            assertFalse(runBlocking { player.queuePage(0).items.any { it.source == Source.YANDEX } })
            return
        }
        val nextSelection = fixture.library.testTracks.first().id
        compose.runOnIdle { player.playQueue(listOf(nextSelection)) }
        waitFor { cancelled.isCompleted && player.state.value.current?.id == nextSelection && player.state.value.playing }
        release.complete(Unit)
        assertEquals(listOf(nextSelection), runBlocking { player.queuePage(0).items.map(Track::id) })
    }

    @Test fun carListContinuesWhenThePageEndsBeforeTheNextPageArrives() {
        checkCarPageAtEnd(RepeatMode.OFF)
    }

    @Test fun carListDoesNotWrapAnIncompletePageInRepeatAll() {
        checkCarPageAtEnd(RepeatMode.ALL)
    }

    private fun checkCarPageAtEnd(repeat: RepeatMode) {
        val previous = fixture.onlineTrack(6)
        val selected = fixture.onlineTrack(7)
        val following = fixture.onlineTrack(8)
        val after = CompletableDeferred<Unit>()
        compose.runOnIdle {
            player.setRepeatMode(repeat)
            player.playCatalogTracks(listOf(previous, selected), selected.id, PlaybackOrigin(PlaybackSource.LIST),
                CatalogQueuePages(before = null, after = flow { after.await(); emit(listOf(following)) }))
        }
        waitFor { player.state.value.current?.id == selected.id && player.state.value.playing }
        compose.runOnIdle { fixture.systemPlayer.let { it.seekTo((it.duration - 250).coerceAtLeast(0)) } }
        waitFor { !player.state.value.playing && player.state.value.current?.id == selected.id }
        after.complete(Unit)
        waitFor { player.state.value.current?.id == following.id && player.state.value.playing }
    }

    private fun search(query: String = "fixture") {
        compose.onNodeWithTag("nav_search").performClick(); compose.onNodeWithTag("source_yandex").performClick()
        compose.onNodeWithTag("online_list").performScrollToNode(hasTestTag("online_query"))
        compose.onNodeWithTag("online_query").performTextReplacement(query)
        compose.onNodeWithTag("online_query").performImeAction()
        try { waitFor { compose.activity.search.state.value.loaded && compose.activity.search.state.value.request.query == query } }
        catch (e: Throwable) { throw AssertionError("Fixture search state: ${compose.activity.search.state.value}; requests=${fixture.requests}", e) }
        val label = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("m5Screenshot")
        if (label != null && label.matches(Regex("[a-z0-9-]+"))) {
            compose.waitForIdle()
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            java.io.File(compose.activity.getExternalFilesDir(null), "m5-$label.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    private fun action(tag: String) { compose.onNodeWithTag("online_list").performScrollToNode(hasTestTag(tag)); compose.onNodeWithTag(tag).performClick() }
    @Test fun topSearchPaginatesReturnsFromDetailsAndPlaysGenreWave() {
        val jazz = WaveRequest("micro-genre:jazz-instrument", "Инструментальный джаз")
        val rock = WaveRequest("micro-genre:instrumental-rock", "Инструментальный рок")
        val album = MusicEntity("7", "Тестовый альбом", MusicKind.ALBUMS)
        val firstPage = listOf(MusicEntry("album:7", album.title, "Альбом", entity = album),
            MusicEntry("wave:jazz", jazz.title, "", wave = WaveSearchResult(jazz)))
        compose.runOnIdle {
            fixture.topSearchPages = mapOf(0 to MusicPage(firstPage, 1),
                1 to MusicPage(listOf(MusicEntry("wave:rock", rock.title, "", wave = WaveSearchResult(rock)))))
        }
        search("инструментал")
        compose.onNodeWithTag("online_kind_TOP").assertIsSelected()
        assertEquals(firstPage, compose.activity.search.state.value.entries)
        action("online_entity_7")
        waitFor { compose.activity.search.state.value.request.entity == album }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor { compose.activity.search.state.value.request.entity == null && compose.activity.search.state.value.entries == firstPage }
        action("online_kind_TRACKS")
        waitFor { compose.activity.search.state.value.loaded && !compose.activity.search.state.value.request.topSearch }
        assertTrue(compose.activity.search.state.value.entries.all { it.track != null })
        action("online_kind_TOP")
        waitFor { compose.activity.search.state.value.loaded && compose.activity.search.state.value.entries == firstPage }
        action("online_more")
        waitFor { compose.activity.search.state.value.entries.size == 3 && compose.activity.search.state.value.nextPage == null }
        action("online_wave:rock")
        waitFor { player.state.value.playing && player.state.value.origin.source == PlaybackSource.OBJECT_WAVE }
        assertEquals(rock, fixture.waveSelections.last())
        assertEquals(rock, player.state.value.origin.wave)
    }
    @Test fun onlineQueueStreamsLazilyAndRecoversPausedWithoutSignedUrls() {
        search(); action("online_more"); waitFor { compose.activity.search.state.value.entries.size == 2 }
        assertTrue(fixture.resolved.isEmpty())
        action("online_play_all")
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
        assertEquals(Source.YANDEX, player.state.value.current!!.source)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val before = player.state.value.positionSeconds; waitFor { player.state.value.positionSeconds >= before + 2 }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnIdle { player.seek(8); player.skip(1) }
        waitFor { player.state.value.current!!.id == "yandex:2:7" && player.state.value.positionSeconds >= 1 }
        compose.runOnIdle { player.seek(9); player.toggle() }
        val checkpoint = fixture.checkpointText()
        assertFalse(checkpoint.contains("https://")); assertFalse(checkpoint.contains("content://")); assertFalse(checkpoint.contains("fixture-1"))
        compose.runOnIdle { fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.id == "yandex:2:7" }
        assertEquals(9, player.state.value.positionSeconds); assertFalse(player.state.value.playing)
        compose.runOnIdle { player.toggle() }; waitFor { player.state.value.positionSeconds >= 10 }
        assertTrue(fixture.resolved.all { it.first == "owner" })
    }
    @Test fun logoutRemovesOnlineQueueButRetainsLocalTracks() {
        search(); action("online_play_all"); waitFor { player.state.value.positionSeconds >= 1 }
        val local = fixture.library.testTracks.first().id
        compose.runOnIdle { player.enqueue(local); fixture.auth.signOut() }
        waitFor { !compose.activity.search.state.value.signedIn && player.state.value.queue.none { it.source == Source.YANDEX } }
        assertEquals(listOf(local), player.state.value.queue.map { it.id }); assertFalse(player.state.value.playing)
        assertFalse(fixture.checkpointText().contains("yandex:"))
    }
    @Test fun historyReplaysOnlineTrackAfterLookupCacheAndQueueWereCleared() {
        runBlocking { fixture.history.clear("owner") }
        search(); action("online_play_all")
        waitFor { player.state.value.positionSeconds >= 1 }
        assertEquals("yandex:1:7", runBlocking { fixture.history.page("owner").items.first().track.id })
        compose.runOnIdle { player.stop(); player.clearQueue() }
        compose.onNodeWithTag("nav_library").performClick()
        compose.onNodeWithTag("library_more").performClick()
        compose.onNodeWithTag("open_history").performClick()
        compose.runOnIdle { player.switchProfile("road") }
        waitFor { fixture.online.catalog.value.profileId == "road" }
        compose.runOnIdle { player.switchProfile("owner") }
        waitFor { fixture.online.catalog.value.profileId == "owner" && fixture.online.catalog.value.enabled }
        assertTrue(fixture.online.tracksForPlayback("owner").isEmpty())
        waitFor { compose.onAllNodesWithTag("track_yandex:1:7").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("track_yandex:1:7").performTouchInput {
            // The artist name has its own action; target the play area, not the row center.
            click(androidx.compose.ui.geometry.Offset(width - 12f, height / 2f))
        }
        try { waitFor { player.state.value.current?.id == "yandex:1:7" && player.state.value.positionSeconds >= 1 } }
        catch (e: Throwable) { throw AssertionError("History replay: player=${player.state.value}; auth=${fixture.auth.state.value.phase}; resolved=${fixture.resolved}", e) }
        assertNull(runBlocking { fixture.history.page("owner").items.first().track.uri })
    }
    @Test fun lateStreamCannotStartAfterProfileSwitch() {
        search(); compose.runOnIdle { fixture.streamDelayMillis = 1500 }; action("online_play_all")
        waitFor { fixture.resolved.isNotEmpty() }
        compose.runOnIdle { player.switchProfile("road") }
        waitFor { player.state.value.profileId == "road" && fixture.auth.state.value.profileId == "road" }
        compose.waitUntil(5000) { compose.activity.search.state.value.profileId == "road" }
        Thread.sleep(1800)
        assertFalse(player.state.value.playing); assertTrue(player.state.value.queue.none { it.source == Source.YANDEX })
    }
    @Test fun unavailableStreamShowsRetryableErrorAndNextAttemptPlays() {
        search(); compose.runOnIdle { fixture.streamFailure = MusicFailure.NETWORK }; action("online_play_all")
        waitFor { player.state.value.error != null }
        assertFalse(player.state.value.playing)
        compose.runOnIdle { fixture.streamFailure = null; player.toggle() }
        waitFor { player.state.value.positionSeconds >= 1 && player.state.value.playing }
        assertNull(player.state.value.error)
    }
    @Test fun detailsBackAndRetryLeaveExistingAudioAlone() {
        val local = fixture.library.testTracks.first().id
        compose.runOnIdle { player.playQueue(listOf(local)) }; waitFor { player.state.value.positionSeconds >= 1 }
        search(); action("online_kind_ALBUMS"); waitFor { compose.activity.search.state.value.entries.firstOrNull()?.entity != null }
        action("online_entity_7"); waitFor { compose.activity.search.state.value.request.entity != null }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor { compose.activity.search.state.value.request.entity == null }
        assertEquals(MusicKind.ALBUMS, compose.activity.search.state.value.request.kind)
        compose.runOnIdle { fixture.failure = MusicFailure.NETWORK }
        action("online_kind_TRACKS")
        waitFor { compose.activity.search.state.value.issue != null }
        compose.runOnIdle { fixture.failure = null }; action("online_retry")
        waitFor { compose.activity.search.state.value.loaded && compose.activity.search.state.value.issue == null }
        assertEquals(local, player.state.value.current!!.id); assertTrue(player.state.value.playing)
    }
}
