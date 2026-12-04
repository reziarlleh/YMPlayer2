@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package dev.petrov.ymplayer2

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MyWavePlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<OnlineTestActivity>()
    private val fixture get() = compose.activity.harness
    private val player get() = fixture.player
    private fun waitFor(condition: () -> Boolean) {
        try { compose.waitUntil(25000, condition) }
        catch (e: Throwable) { throw AssertionError("Wave state=${player.state.value}; requests=${fixture.waveRequests}; resolved=${fixture.resolved}; buffered=${player.bufferedWaveAudioIds()}", e) }
    }
    @Before fun prepare() {
        waitFor { fixture.library.state.value.ready && player.state.value.connected }
        compose.runOnIdle { player.stop(); player.switchProfile("owner"); player.clearQueue() }
        runBlocking { fixture.library.state.value.roots.forEach { fixture.library.forgetFolder(it.uri) } }
        compose.activity.contentResolver.call(android.net.Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { fixture.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { fixture.library.testTracks.size == 2 && fixture.taste.state.value.shelf(TasteKind.ARTIST).ready }
    }
    @After fun stop() { compose.runOnIdle { player.stop() } }
    @Test fun activeWaveShortcutKeepsPlayingTheSameTrackPositionAndQueue() = reselectSavedWave(paused = false)
    @Test fun pausedWaveShortcutResumesTheSameTrackPositionAndQueue() = reselectSavedWave(paused = true)
    @Test fun lateWaveArtworkStartsDuringAudioPreparationWithoutHoldingTheQueue() {
        val last = "yandex:10:7"
        val audio = CompletableDeferred<Unit>()
        val artworkStarted = CompletableDeferred<Unit>()
        val artwork = CompletableDeferred<Unit>()
        compose.runOnIdle {
            fixture.streamGates = mapOf(last to audio)
            fixture.waveArtworkUris = mapOf(10 to "https://avatars.yandex.net/fixture/400x400")
            fixture.waveArtworkLoader = { track ->
                if (track.id == last) {
                    artworkStarted.complete(Unit)
                    artwork.await()
                }
            }
        }
        start()
        waitFor { artworkStarted.isCompleted && fixture.resolved.any { it.second == last } }
        assertTrue(player.state.value.playing)
        assertFalse(player.state.value.queue.any { it.id == last })
        audio.complete(Unit)
        waitFor { player.state.value.queue.size == 10 && last in player.bufferedWaveAudioIds() }
        assertFalse(artwork.isCompleted)
        artwork.complete(Unit)
    }

    private fun reselectSavedWave(paused: Boolean) {
        start()
        waitFor { player.state.value.queue.size == 10 && !player.state.value.waveLoading && player.bufferedWaveAudioIds().size == 10 }
        compose.runOnIdle { player.seek(4); if (paused) player.sessionPause() }
        waitFor { player.state.value.positionSeconds in 4..5 && player.state.value.playing != paused }
        val saved = player.state.value
        val audio = player.bufferedWaveAudioIds()
        val starts = fixture.waveSelections.size
        compose.onNodeWithTag("player_source_wave").performClick()
        waitFor { player.state.value.playing }
        val resumed = player.state.value
        assertEquals("Selecting the active wave must not request a new session", starts, fixture.waveSelections.size)
        assertEquals(saved.current?.id, resumed.current?.id)
        assertTrue("Expected ${saved.positionSeconds}, got ${resumed.positionSeconds}", resumed.positionSeconds in saved.positionSeconds..saved.positionSeconds + 2)
        assertEquals(saved.queue.map(Track::id), resumed.queue.map(Track::id))
        assertEquals(audio, player.bufferedWaveAudioIds())
    }
    @Test fun waveShortcutAfterExplicitStopStartsAFreshWave() {
        start()
        compose.runOnIdle { player.seek(4); player.stop() }
        waitFor { !player.state.value.playing && player.state.value.current == null && player.state.value.queue.isEmpty() }
        val starts = fixture.waveSelections.size
        compose.onNodeWithTag("player_source_wave").performClick()
        waitFor { player.state.value.playing && player.state.value.current != null }
        assertEquals(starts + 1, fixture.waveSelections.size)
        assertTrue(player.state.value.positionSeconds in 0..2)
    }
    @Test fun repeatedWaveShortcutWhileTheFirstTrackLoadsKeepsTheSameRequest() {
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { fixture.waveRequestGates = mapOf(1 to gate) }
        compose.onNodeWithTag("player_source_wave").performClick()
        waitFor { player.state.value.waveLoading && fixture.waveSelections.size == 1 }
        compose.onNodeWithTag("player_source_wave").performClick()
        compose.waitForIdle()
        assertEquals(1, fixture.waveSelections.size)
        compose.runOnIdle { gate.complete(Unit) }
        waitFor { player.state.value.playing && player.state.value.current != null }
        assertEquals(1, fixture.waveSelections.size)
    }
    @Test fun localProfileWaveShortcutResumesTheSavedTrackPositionAndCompleteQueue() {
        compose.runOnIdle {
            fixture.profileOverrides = listOf(UserProfiles.localProfile()) + DemoCatalog().profiles.map {
                it.copy(accountConnected = it.id == "owner")
            }
        }
        start()
        waitFor { player.state.value.queue.size == 10 && !player.state.value.waveLoading && player.bufferedWaveAudioIds().size == 10 }
        compose.runOnIdle { player.seek(4); player.sessionPause() }
        waitFor { !player.state.value.playing && player.state.value.positionSeconds == 4 }
        val saved = player.state.value
        val ids = saved.queue.map(Track::id)
        val audio = player.bufferedWaveAudioIds()
        val starts = fixture.waveSelections.size
        compose.runOnIdle { player.switchProfile("local") }
        waitFor { player.state.value.profileId == "local" && fixture.auth.state.value.phase == AuthPhase.GUEST }
        compose.onNodeWithTag("player_source_wave").performClick()
        compose.onNodeWithTag("account_choice_owner").performClick()
        waitFor { player.state.value.profileId == "owner" && player.state.value.playing }
        val resumed = player.state.value
        assertEquals("Account choice must not start a fresh wave", starts, fixture.waveSelections.size)
        assertEquals("The saved track must survive the direct shortcut", saved.current?.id, resumed.current?.id)
        assertTrue("Expected saved position4, got ${resumed.positionSeconds}", resumed.positionSeconds in 4..6)
        assertEquals(ids, resumed.queue.map(Track::id))
        assertEquals(audio, player.bufferedWaveAudioIds())
    }
    @Test fun uncachedFirstStreamDoesNotWaitForUnrelatedOfflineAuditLock() {
        compose.runOnIdle { fixture.offline.clear() }
        waitFor { fixture.offline.state.value.ready && fixture.offline.state.value.tracks.isEmpty() }
        val lock = fixture.offlineStore.javaClass.getDeclaredField("lock").apply { isAccessible = true }.get(fixture.offlineStore) as Mutex
        runBlocking {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val audit = launch(Dispatchers.IO) { lock.withLock { entered.complete(Unit); release.await() } }
            entered.await()
            try {
                val stream = withTimeout(3000) { withContext(Dispatchers.IO) { player.resolveStream("owner", "yandex:1:7") } }
                assertTrue(stream.startsWith("content://"))
                assertFalse("The unrelated audit is still blocked", audit.isCompleted)
            } finally { release.complete(Unit); audit.join() }
        }
    }
    private fun start() {
        compose.onNodeWithTag("player_source_wave").performClick()
        waitFor { player.state.value.positionSeconds >= 1 && player.state.value.queue.size >= 2 }
    }
    @Test fun fastStartPrefetchAutomaticContinuationAndPausedRestore() {
        runBlocking { fixture.history.clear("owner") }
        start()
        assertTrue(player.state.value.wave)
        assertEquals(listOf("yandex:1:7"), runBlocking { fixture.history.page("owner").items.map { it.track.id } })
        compose.runOnIdle { player.seek(player.state.value.current!!.durationSeconds - 1) }
        waitFor { player.state.value.current?.id == "yandex:2:7" && player.state.value.positionSeconds >= 1 }
        waitFor { fixture.waveFeedback.any { it.third == WaveFeedback.FINISHED && it.second.track.id == "yandex:1:7" } }
        assertTrue(fixture.waveFeedback.any { it.third == WaveFeedback.STARTED && it.second.track.id == "yandex:2:7" })
        val history = runBlocking { fixture.history.page("owner").items }
        assertEquals(listOf("yandex:2:7", "yandex:1:7"), history.map { it.track.id })
        compose.runOnIdle { player.toggle(); fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.id == "yandex:2:7" }
        assertFalse(player.state.value.playing); assertTrue(player.state.value.wave)
        assertEquals("6", player.state.value.current!!.artists.single().id)
        assertEquals(history, runBlocking { fixture.history.page("owner").items })
        assertFalse(fixture.checkpointText().contains("fixture-"))
        compose.runOnIdle { player.toggle() }
        waitFor { player.state.value.positionSeconds >= 2 }
    }
    @Test fun restoredUpcomingTrackCanBeSelectedBeforeItsBufferExists() {
        start()
        compose.runOnIdle { player.toggle(); fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.id == "yandex:1:7" }
        assertFalse(player.state.value.playing)
        assertTrue("Complete prepared audio must survive service recreation", "yandex:2:7" in player.bufferedWaveAudioIds())
        compose.runOnIdle { player.select("yandex:2:7") }
        waitFor { player.state.value.current?.id == "yandex:2:7" && player.state.value.positionSeconds >= 1 }
        waitFor { "yandex:3:7" in player.bufferedWaveAudioIds() }
        assertTrue(player.state.value.wave)
    }
    @Test fun restartDoesNotForgetTracksOutsideTheSmallPlaybackQueue() {
        start()
        for (id in 2..3) {
            waitFor { player.state.value.queue.size - player.state.value.index >= 2 }
            compose.runOnIdle { player.skip(1) }
            waitFor { player.state.value.current?.id == "yandex:$id:7" && player.state.value.positionSeconds >= 1 }
        }
        waitFor { player.state.value.queue.any { it.id == "yandex:4:7" } && !player.state.value.waveLoading }
        assertFalse(player.state.value.queue.any { it.id == "yandex:1:7" })
        compose.runOnIdle { player.toggle(); fixture.restartEngine() }
        waitFor { player.state.value.connected && !player.state.value.waveLoading }
        compose.runOnIdle { fixture.waveEchoOnce = 1; player.select("yandex:4:7") }
        waitFor { player.state.value.current?.id == "yandex:4:7" && player.state.value.queue.any { it.id == "yandex:5:7" } }
        assertFalse(player.state.value.queue.any { it.id == "yandex:1:7" })
    }
    @Test fun transientThirdTrackRequestDoesNotEndWaveAfterSecondTrack() {
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { fixture.waveRequestGates = mapOf(3 to gate) }
        start()
        compose.runOnIdle { fixture.waveFailuresRemaining = 3; gate.complete(Unit); player.seek(player.state.value.current!!.durationSeconds - 1) }
        waitFor { player.state.value.current?.id == "yandex:2:7" }
        assertTrue("A transient error may clear before the next track starts", fixture.launchDiagnostics.any {
            it.operation == DiagnosticOperation.AUDIO_PREPARE && it.category == DiagnosticCategory.NETWORK })
        compose.runOnIdle { player.seek(player.state.value.current!!.durationSeconds - 1) }
        waitFor { player.state.value.current?.id == "yandex:3:7" && player.state.value.positionSeconds >= 1 }
        for (id in 4..7) {
            waitFor { player.state.value.queue.size - player.state.value.index >= 2 && player.state.value.queue.size <= WaveQueueWindow.MAX_ITEMS }
            compose.runOnIdle { player.seek(player.state.value.current!!.durationSeconds - 1) }
            waitFor { player.state.value.current?.id == "yandex:$id:7" && player.state.value.positionSeconds >= 1 }
        }
        assertTrue(player.state.value.wave); assertTrue(player.state.value.playing)
        assertEquals(0, fixture.waveFailuresRemaining)
        assertTrue(fixture.waveFeedback.any { it.third == WaveFeedback.FINISHED && it.second.track.id == "yandex:6:7" })
    }
    @Test fun repeatedSessionlessBatchRecoversFromDrainedCursorAndContinuesAfterThirdTrack() {
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { fixture.waveRecoveryNeedsDrainedCursor = true; fixture.streamGates = mapOf("yandex:6:7" to gate) }
        start()
        for (id in 2..3) {
            waitFor { player.state.value.queue.size - player.state.value.index >= 2 }
            compose.runOnIdle { player.seek(player.state.value.current!!.durationSeconds - 1) }
            waitFor { player.state.value.current?.id == "yandex:$id:7" && player.state.value.positionSeconds >= 1 }
            assertTrue(player.state.value.queue.size <= WaveQueueWindow.MAX_ITEMS)
        }
        // The server then echoes five heard entries at cursor4 twice. Recovery must
        // use that drained cursor, not cursor3 from before the unsuccessful requests.
        waitFor { player.state.value.queue.lastOrNull()?.id == "yandex:5:7" }
        assertEquals("yandex:3:7", player.state.value.current?.id)
        assertTrue("yandex:5:7" in player.bufferedWaveAudioIds())
        assertEquals(listOf("4"), fixture.waveRecoveryCursors)
        assertEquals(listOf(1, 2, 3, 4, 4, 5), fixture.waveRequests.take(6))
        assertFalse(player.state.value.queue.any { it.id == "yandex:1:7" })
        compose.runOnIdle { gate.complete(Unit); player.seek(player.state.value.current!!.durationSeconds - 1) }
        waitFor { player.state.value.current?.id == "yandex:5:7" && player.state.value.positionSeconds >= 1 }
        waitFor { player.state.value.queue.any { it.id == "yandex:6:7" } }
        assertTrue(player.state.value.wave && player.state.value.playing)
        assertTrue(player.state.value.queue.size <= WaveQueueWindow.MAX_ITEMS)
        assertTrue(player.state.value.queue.none { it.id in setOf("yandex:1:7", "yandex:2:7") })
        assertEquals(listOf("yandex:1:7", "yandex:2:7", "yandex:3:7", "yandex:5:7"),
            fixture.waveFeedback.filter { it.third == WaveFeedback.STARTED }.map { it.second.track.id })
    }
    @Test fun nextAudioIsCompleteEarlyAndPlaysWithoutAnotherNetworkResolution() {
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { fixture.streamGates = mapOf("yandex:3:7" to gate) }
        start()
        assertTrue(player.state.value.positionSeconds < 10)
        waitFor { player.bufferedWaveAudioIds() == setOf("yandex:1:7", "yandex:2:7") }
        assertEquals(1, fixture.resolved.count { it.second == "yandex:2:7" })
        compose.runOnIdle { fixture.streamFailure = MusicFailure.NETWORK; player.seek(player.state.value.current!!.durationSeconds - 1) }
        waitFor { player.state.value.current?.id == "yandex:2:7" && player.state.value.positionSeconds >= 2 }
        assertTrue(player.state.value.playing)
        assertEquals(1, fixture.resolved.count { it.second == "yandex:2:7" })
        compose.runOnIdle { fixture.streamFailure = null; gate.complete(Unit) }
        waitFor { "yandex:3:7" in player.bufferedWaveAudioIds() }
        assertTrue(player.bufferedWaveAudioIds().containsAll(setOf("yandex:2:7", "yandex:3:7")))
    }
    @Test fun personalWaveContinuesWhenServerOnlyOffersOlderTracksFromHistory() {
        val account = requireNotNull(fixture.auth.state.value.account)
        val history = org.json.JSONArray((10..31).map(Int::toString)).toString()
        val nextAudio = CompletableDeferred<Unit>()
        compose.runOnIdle {
            fixture.context.getSharedPreferences("playback", android.content.Context.MODE_PRIVATE).edit()
                .putString("myWaveSeen:owner:${account.id}", history).apply()
            fixture.waveHistoryReply = (10..14).toList()
            fixture.streamGates = mapOf("yandex:10:7" to nextAudio)
        }
        compose.onNodeWithTag("player_source_wave").performClick()
        waitFor { fixture.resolved.any { it.second == "yandex:10:7" } }
        compose.runOnIdle {
            assertEquals(listOf(1, 14), fixture.waveRequests)
            nextAudio.complete(Unit)
        }
        assertEquals("yandex:1:7", player.state.value.current?.id)
        waitFor { player.state.value.queue.any { it.id == "yandex:10:7" } }
        compose.runOnIdle { player.seek(player.state.value.current!!.durationSeconds - 1) }
        waitFor { player.state.value.current?.id == "yandex:10:7" && player.state.value.playing }
        waitFor { player.state.value.queue.any { it.id == "yandex:11:7" } }
        assertEquals(1, player.state.value.queue.count { it.id == "yandex:10:7" })
    }
    @Test fun badFirstAudioAndBadFutureAudioAreSkippedWithoutStoppingGoodTrack() {
        compose.runOnIdle { fixture.brokenStreamTrackIds = setOf("yandex:1:7", "yandex:3:7"); player.playMyWave() }
        waitFor { player.state.value.current?.id == "yandex:2:7" && player.state.value.positionSeconds >= 1 }
        waitFor { player.state.value.queue.any { it.id == "yandex:4:7" } }
        assertTrue(player.state.value.playing)
        assertFalse(player.state.value.queue.any { it.id == "yandex:3:7" })
        compose.runOnIdle { player.seek(player.state.value.current!!.durationSeconds - 1) }
        waitFor { player.state.value.current?.id == "yandex:4:7" && player.state.value.positionSeconds >= 1 }
        assertTrue(fixture.tasteWrites.isEmpty())
    }
    @Test fun pauseDuringDelayedErrorRecoveryKeepsExactTrackAndPosition() = pausedErrorRecovery()
    @Test fun noisyCallbackDuringDelayedErrorRecoveryKeepsExactTrackAndPosition() = pausedErrorRecovery(noisy = true)
    private fun pausedErrorRecovery(noisy: Boolean = false) {
        start()
        waitFor { player.state.value.current?.id in player.bufferedWaveAudioIds() }
        val paused = java.util.concurrent.atomic.AtomicBoolean()
        val position = java.util.concurrent.atomic.AtomicLong()
        val selected = player.state.value.current!!.id
        compose.runOnIdle {
            val raw = fixture.javaClass.getDeclaredField("engine").apply { isAccessible = true }
                .get(fixture) as androidx.media3.exoplayer.ExoPlayer
            raw.addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    position.set(raw.currentPosition)
                    if (noisy) {
                        // The actual Media3 receiver's listener, including its reason when already internally paused.
                        val listener = raw.javaClass.getDeclaredField("componentListener").apply { isAccessible = true }.get(raw)
                        listener.javaClass.getDeclaredMethod("onAudioBecomingNoisy").apply { isAccessible = true }.invoke(listener)
                    } else fixture.systemPlayer.pause()
                    paused.set(true)
                }
            })
            val cached = android.net.Uri.parse(player.resolveStream("owner", selected))
            assertEquals("file", cached.scheme)
            assertTrue(java.io.File(cached.path!!).delete())
            fixture.brokenStreamTrackIds = setOf(selected)
            raw.stop()
            raw.seekTo(7_000)
            raw.prepare(); raw.play()
        }
        waitFor { paused.get() }
        Thread.sleep(1200) // Past the production 300ms recovery and a checkpoint tick.
        assertTrue("Fault must occur midway through the selected track", position.get() >= 7_000)
        assertEquals("Pause must cancel automatic selection, not only audio", selected, player.state.value.current?.id)
        assertEquals(7, player.state.value.positionSeconds)
        assertFalse(player.state.value.playing)
        assertFalse(dev.petrov.ymplayer2.playback.LaunchStateStore(fixture.context).read("owner").playing)
        val saved = org.json.JSONObject(fixture.checkpointText())
        assertEquals(selected, saved.getString("current")); assertEquals(7, saved.getInt("position"))
        compose.runOnIdle { fixture.brokenStreamTrackIds = emptySet(); fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.id == selected }
        assertEquals(7, player.state.value.positionSeconds)
        assertFalse(player.state.value.playing)
    }
    @Test fun endWaitsForExistingAudioPrefetchAndPauseStillWins() {
        val gate = CompletableDeferred<Unit>()
        val next = CompletableDeferred<Unit>()
        val ended = java.util.concurrent.atomic.AtomicBoolean()
        compose.runOnIdle { fixture.streamGates = mapOf("yandex:2:7" to gate, "yandex:4:7" to next); player.playMyWave() }
        waitFor { player.state.value.positionSeconds >= 1 && fixture.resolved.any { it.second == "yandex:2:7" } }
        compose.runOnIdle {
            fixture.systemPlayer.addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == androidx.media3.common.Player.STATE_ENDED) ended.set(true)
                }
            })
            player.seek(player.state.value.current!!.durationSeconds - 1)
        }
        waitFor { ended.get() }
        var pausedPosition = 0
        compose.runOnIdle { fixture.systemPlayer.pause(); pausedPosition = player.state.value.positionSeconds; gate.complete(Unit) }
        waitFor { "yandex:3:7" in player.bufferedWaveAudioIds() }
        assertEquals("yandex:1:7", player.state.value.current?.id)
        // At EOS Media3 can clamp the rounded duration to the final audio sample.
        assertTrue(player.state.value.positionSeconds in (pausedPosition - 1)..pausedPosition)
        assertFalse(player.state.value.playing)
        assertEquals(1, fixture.resolved.count { it.second == "yandex:2:7" })
        compose.runOnIdle { fixture.systemPlayer.play() }
        waitFor { player.state.value.current?.id == "yandex:2:7" && player.state.value.positionSeconds >= 1 }
        waitFor { player.state.value.queue.lastOrNull()?.id == "yandex:3:7" }
        compose.runOnIdle { player.skip(1) }
        waitFor { fixture.resolved.any { it.second == "yandex:4:7" } }
        compose.runOnIdle { player.stop(); next.complete(Unit) }
        compose.waitForIdle()
        assertTrue(player.state.value.wave); assertFalse(player.state.value.playing)
        assertTrue(player.bufferedWaveAudioIds().isEmpty())
    }
    @Test fun systemPauseDuringNextRequestCannotRestartAudioOnLateReply() {
        compose.runOnIdle { fixture.waveDelayMillis = 1800; player.playMyWave() }
        waitFor { player.state.value.positionSeconds >= 1 && player.state.value.waveLoading }
        compose.runOnIdle { fixture.systemPlayer.seekToNext(); fixture.systemPlayer.pause() }
        waitFor { player.state.value.current?.id == "yandex:2:7" }
        assertFalse(player.state.value.playing)
        compose.runOnIdle { fixture.systemPlayer.play() }
        waitFor { player.state.value.positionSeconds >= 1 && player.state.value.playing }
        assertTrue(fixture.waveFeedback.any { it.third == WaveFeedback.SKIP && it.second.track.id == "yandex:1:7" })
    }
    @Test fun artistBanDropsPrefetchAndCurrentTrackBanSkipsWithoutBanningArtist() {
        start()
        compose.runOnIdle { fixture.taste.react(TasteTarget(TasteKind.ARTIST, "6", "Второй исполнитель"), TasteAction.BLOCK) }
        waitFor { player.state.value.queue.none { it.artists.any { artist -> artist.id == "6" } } }
        compose.runOnIdle { fixture.taste.react(player.state.value.current!!.tasteTarget(), TasteAction.BLOCK) }
        waitFor { player.state.value.current?.id == "yandex:3:7" && player.state.value.positionSeconds >= 1 }
        assertEquals(setOf("1"), fixture.taste.state.value.shelf(TasteKind.TRACK).list.blocked)
        assertEquals(setOf("6"), fixture.taste.state.value.shelf(TasteKind.ARTIST).list.blocked)
        assertTrue(fixture.waveFeedback.any { it.third == WaveFeedback.DISLIKE && it.second.track.id == "yandex:1:7" })
    }
    @Test fun lateWaveCannotReplaceManualQueueOrNewProfile() {
        compose.runOnIdle { fixture.waveDelayMillis = 1200; player.playMyWave() }
        waitFor { player.state.value.waveLoading }
        val local = fixture.library.testTracks.first().id
        compose.runOnIdle { player.playQueue(listOf(local)) }
        waitFor { player.state.value.positionSeconds >= 2 }
        assertFalse(player.state.value.wave); assertEquals(local, player.state.value.current?.id)
        compose.runOnIdle { player.playMyWave(); player.switchProfile("road") }
        waitFor { player.state.value.profileId == "road" && fixture.online.state.value.signedIn }
        Thread.sleep(1500)
        assertFalse(player.state.value.wave); assertFalse(player.state.value.playing)
        assertTrue(player.state.value.queue.none { it.source == Source.YANDEX })
    }
    @Test fun banningArtistAlsoRemovesUpcomingTracksFromRecommendedPlaylist() {
        compose.runOnIdle { fixture.online.collection() }
        waitFor { fixture.online.state.value.loaded }
        compose.runOnIdle { fixture.online.more() }
        waitFor { fixture.online.state.value.entries.size == 2 }
        compose.runOnIdle { player.playRecommendedQueue(fixture.online.state.value.entries.map { it.id }) }
        waitFor { player.state.value.positionSeconds >= 1 }
        compose.runOnIdle { fixture.taste.react(TasteTarget(TasteKind.ARTIST, "6", "Artist"), TasteAction.BLOCK) }
        waitFor { player.state.value.queue.size == 1 }
        assertEquals("yandex:1:7", player.state.value.current!!.id)
        assertTrue(player.state.value.playing); assertTrue(player.state.value.recommendations)
        assertFalse(player.state.value.wave)
    }
    @Test fun accessFailureDoesNotRetryAutomaticallyAtStartOrAtEnd() {
        compose.runOnIdle { fixture.waveFailure = MusicFailure.ACCESS; player.playMyWave() }
        waitFor { player.state.value.waveIssue != null }
        val startRequests = fixture.waveRequests.size
        Thread.sleep(1800)
        assertEquals(startRequests, fixture.waveRequests.size)
        val gate = CompletableDeferred<Unit>()
        compose.runOnIdle { fixture.waveRequestGates = mapOf(3 to gate); fixture.waveFailure = null; player.retryWave() }
        waitFor { player.state.value.positionSeconds >= 1 && player.state.value.queue.size == 2 }
        compose.runOnIdle { fixture.waveFailure = MusicFailure.ACCESS; gate.complete(Unit); player.seek(29) }
        waitFor { player.state.value.current?.id == "yandex:2:7" && player.state.value.waveIssue != null }
        val endRequests = fixture.waveRequests.size
        compose.runOnIdle { player.seek(29) }
        waitFor { player.state.value.positionSeconds >= 30 }
        Thread.sleep(1800)
        assertEquals(endRequests, fixture.waveRequests.size)
        assertFalse(player.state.value.playing)
    }
    @Test fun failureCanRetryAndUiTargetsTrackArtistAndAlbumIndividually() {
        compose.runOnIdle { fixture.waveFailure = MusicFailure.NETWORK; player.playMyWave() }
        waitFor { player.state.value.waveIssue != null }
        compose.runOnIdle { fixture.waveFailure = null }
        compose.onNodeWithTag("wave_retry").performClick()
        waitFor { player.state.value.positionSeconds >= 1 }
        compose.onNodeWithTag("player_taste_TRACK_1_like").performClick()
        waitFor { "1" in fixture.taste.state.value.shelf(TasteKind.TRACK).list.liked }
        compose.onNodeWithTag("player_more").performClick()
        compose.onNodeWithTag("taste_ARTIST_5_like").performScrollTo().performClick()
        compose.onNodeWithTag("taste_ALBUM_7_like").performScrollTo().performClick()
        waitFor { "7" in fixture.taste.state.value.shelf(TasteKind.ALBUM).list.liked }
        assertEquals(setOf("1"), fixture.taste.state.value.shelf(TasteKind.TRACK).list.liked)
        assertEquals(setOf("5"), fixture.taste.state.value.shelf(TasteKind.ARTIST).list.liked)
        assertTrue(fixture.tasteWrites.all { it.second == TasteAction.LIKE })
        val label = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("m6Screenshot")
        if (label != null && label.matches(Regex("[a-z0-9-]+"))) {
            compose.waitForIdle()
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            java.io.File(compose.activity.getExternalFilesDir(null), "m6-$label.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
