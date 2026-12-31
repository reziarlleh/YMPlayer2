package dev.petrov.ymplayer2.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import org.json.JSONArray
import org.json.JSONObject

enum class AudioServiceEvent { CREATED, DESTROYED, RESUMPTION_REQUESTED, RESUMPTION_AVAILABLE }
interface PlaybackHost {
    val playback: AndroidPlayback
    val radio: AndroidRadio? get() = null
    val carCatalog: CarCatalog? get() = null
    fun onAudioServiceEvent(event: AudioServiceEvent) = Unit
    fun handleHardwareButton(event: android.view.KeyEvent): Boolean = false
}

/** Main-thread command adapter. The service alone creates/releases the audio engine. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AndroidPlayback(private val context: Context, private val library: LocalLibrary, private val scope: CoroutineScope, private val online: OnlineMusic? = null,
    private val taste: MusicTaste? = null, private val waveApi: MyWaveApi? = null, private val offline: OfflineMusic? = null,
    private val streamQuality: () -> AudioQuality = { AudioQuality.AUTO },
    private val listened: (String, Track) -> Unit = { _, _ -> },
    private val waveFeedbackResult: (Boolean) -> Unit = {},
    private val diagnostic: (OperationDiagnostic) -> Unit = {},
    private val networkAvailable: () -> Boolean = { true },
    private val waveFallback: WaveFallbackPreferences = WaveFallbackPreferences(),
    private val collections: () -> CollectionsState? = { null },
    private val waveArtwork: suspend (Track) -> Unit = {},
    private val bookDownloads: BookDownloads? = null,
    bookListeningApi: BookListeningApi? = null, private val bookCatalog: AudiobookApi? = null) : PlaybackController, AudiobookPlayback {
    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val localBookmarks = LocalListBookmarks(context)
    override val bookListening = BookListening(scope, BookProgress(context), bookListeningApi, bookCatalog,
        { online?.accounts?.state?.value?.bookOwner() }, networkAvailable)
    private var audibleChapter: Pair<BookOwner, String>? = null
    private val launchState = LaunchStateStore(context)
    private val waveArtworkScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private var reserveNetwork: Boolean? = null
    private var reserveNetworkSince = 0L
    private var reserveRetryAt = 0L
    private var waveReturnAttempts = 0
    private var waveFallbackJob: Job? = null
    private var waveFallbackRevision = 0L
    private data class WaveReturn(val batch: WaveBatch, val quality: AudioQuality, val ownedAudioUri: String?)
    private var preparedWaveReturn: WaveReturn? = null
    private var waveReturnArmed = false
    private var removingServiceTask = false
    private var launchRevisionValue = 0L
    /** Fences a launch waiting for account restoration against newer transport/source commands. */
    val launchRevision: Long get() = launchRevisionValue
    private var launchResumeGeneration = 0L
    private var launchResumeProfile: String? = null
    private var launchResumeJob: Job? = null
    private var launchResumeFailure: DiagnosticCategory? = null
    private var launchResumeAttempts = 0
    private var launchResumeAfterAttach = false
    private var pendingInterfacePlay: Pair<String, Long>? = null
    private var pendingBookPlay: Job? = null
    private var launchPreparePaused = false
    private val mutable = MutableStateFlow(PlaybackState(prefs.getString("profile", null)
        ?.takeIf { id -> library.profiles.any { it.id == id } } ?: library.profiles.first().id, emptyList(), connected = false))
    override val state = mutable.asStateFlow()
    init {
        mutable.value = state.value.copy(localLists = localBookmarks.history(state.value.profileId))
        if (online != null) scope.launch {
            online.accounts.state.map { it.bookOwner() }.distinctUntilChanged().collect(bookListening::bind)
        }
    }
    override val waveSettings = waveApi?.let { api -> online?.let { music -> WaveSettings(music.accounts, api, scope,
        read = { key -> runCatching { JSONObject(prefs.getString("waveSettings:$key", "{}")!!).let { json ->
            json.keys().asSequence().associateWith { json.getString(it) }
        } }.getOrDefault(emptyMap()) },
        write = { key, choices -> prefs.edit().putString("waveSettings:$key", JSONObject(choices).toString()).apply() }) } }
    internal var radio: AndroidRadio? = null
    private var borrowedOutput: PlaybackOutput? = null
    private val engineBorrowed get() = borrowedOutput != null
    internal val routedMediaKeys = mutableSetOf<Pair<Int, Int>>()
    internal val radioMode get() = borrowedOutput == PlaybackOutput.RADIO
    internal var carClips: CarClipAudio? = null
        private set

    fun startCarClips(factory: (ExoPlayer, () -> Unit) -> CarClipAudio) {
        carClips?.let { it.play(); return }
        val player = engine ?: return
        if (radioMode) radio?.release()
        borrowEngine(PlaybackOutput.CLIPS)
        carClips = factory(player) { modeListeners.toList().forEach { it() } }
        carClips?.play()
    }

    val carClipOutputActive get() = carClips != null

    private fun releaseCarClips(preserveIntent: Boolean = false) {
        carClips?.close(preserveIntent)
        carClips = null
    }
    /** Preserve the Music checkpoint before lending the service engine to a live station. */
    internal fun yieldToRadio() {
        if (radioMode) {
            // Keep the paused station in the MediaSession while the next stream URL resolves.
            // Clearing the timeline drops the foreground service before the next audio focus request.
            engine?.pause()
            return
        }
        releaseCarClips()
        borrowEngine(PlaybackOutput.RADIO)
    }

    private fun borrowEngine(output: PlaybackOutput) {
        cancelWaveFallback()
        supersedeLaunchResume()
        cancelCatalogPages()
        cancelPendingSource(recover = false)
        if (!engineBorrowed && ready && !restoring) { publish(); checkpoint() }
        if (state.value.origin.book != null) bookListening.flush()
        borrowedOutput = output
        indexedSelectionGeneration++; indexedWindowJob?.cancel(); indexedWindowJob = null
        restoring = false; pending.clear(); deferredReconcile = false
        cancelWaveWork(discardAudio = false)
        engine?.let { it.pause(); it.stop(); it.clearMediaItems() }
        mutable.value = state.value.copy(playing = false, buffering = false)
        modeListeners.toList().forEach { it() }
    }
    private var engine: ExoPlayer? = null
    private var job: Job? = null
    private var updating = false
    private var restoring = false
    private val pending = ArrayDeque<() -> Unit>()
    private var pendingSourceAction: (() -> Unit)? = null
    private var pendingOfflineOwner: OfflineOwner? = null
    private var pendingSourceLaunch: Pair<String, LaunchState>? = null
    private var ready = false
    private var followLibrary = true
    private var logicalQueue = emptyList<Track>()
    private var catalogExpansion: CatalogQueueExpansion? = null
    private var catalogPageJob: Job? = null
    private var referenceOrder: ReferencePlaybackOrder? = null
        set(value) {
            if (field !== value) cancelCatalogPages()
            field = value
        }
    private var persistedReferenceOrder: ReferencePlaybackOrder? = null
    private var persistedReferenceRevision = -1L
    private var activeOfflineOwner: OfflineOwner? = null
    private var persistedOfflineOrder: Any? = null
    private var persistedOfflineRevision = -1L
    private var persistedOfflineOwner: OfflineOwner? = null
    private var localMediaEntries = emptyMap<String, Pair<Int, Track>>()
    private var indexedWindowJob: Job? = null
    private var indexedSelectionGeneration = 0L
    private var deferredReconcile = false
    private val indexedOrder = (library as? IndexedLocalLibrary)?.let(::IndexedPlaybackOrder)
    private val modeListeners = mutableSetOf<() -> Unit>()
    private var notifiedRepeat: RepeatMode? = null
    private var notifiedShuffle: Boolean? = null
    private var notifiedNavigation: Pair<Boolean, Boolean>? = null
    private var savedHistoryStamp: Triple<String, Long, String?>? = null
    private var completedListItem: Pair<String, String>? = null
    private var waitingId: String? = null
    private var waveBatch: WaveBatch? = null
    private var activeWaveRequest = WaveRequest()
    private var waveAccountId: String? = null
    private val waveItems = linkedMapOf<String, WaveTrack>()
    private val waveHistory = WaveHistory()
    private var waveJob: Job? = null
    private var waveCurrentAudioJob: Job? = null
    private var waveCurrentAudioId: String? = null
    private var waveCurrentAudioQuality: AudioQuality? = null
    private var waveGeneration = 0L
    private var waveAdvance = false
    private var automaticWaveAdvance = false
    private var waveResume = false
    private var waveStarted: String? = null
    private var pendingWaveBatch: WaveBatch? = null
    private val waveRecovery = WaveRecovery()
    private val waveAudio = WaveAudioBuffer(context) { profile ->
        online?.accounts?.state?.value?.takeIf { it.profileId == profile }?.account?.id
    }
    private var failedWaveTracks = 0
    private var waveTrackErrorJob: Job? = null
    private var wavePausePending = false
    private var lastAudible: Pair<String, String>? = null

    fun connect() { context.startService(Intent(context, AudioService::class.java)) }
    /** Only an explicit application launch requests automatic playback; service creation stays silent. */
    fun resumeOnLaunch() = resumeOnLaunch(launchRevision)
    /** Explicit opt-in policy. Reuse the cancellable launch path without replacing the selection. */
    fun playOnInterfaceOpen(expectedRevision: Long) {
        if (expectedRevision != launchRevision || engineBorrowed) return
        // Connected means an engine exists, not that its saved selection is restored.
        // Retain the explicit ON request until metadata is ready; newer commands cancel it.
        if (!ready || restoring) {
            pendingInterfacePlay = state.value.profileId to expectedRevision
            if (engine == null) connect()
            return
        }
        pendingInterfacePlay = null
        val current = state.value
        if (current.current == null && !current.wave) return
        val player = engine
        if (player?.isPlaying == true || player?.playWhenReady == true && player.playbackState == Player.STATE_BUFFERING) return
        launchState.write(current.profileId, PlaybackOutput.MUSIC, true)
        resumeOnLaunch(expectedRevision)
    }
    /** Repair a broken saved session on foreground return; leave healthy playback and manual Pause/Stop alone. */
    fun restoreForegroundSessionIfNeeded() {
        val player = engine ?: return
        if (!needsForegroundRepair(player)) return
        val revision = launchRevision
        scope.launch {
            // Let queued Media3 focus/noisy callbacks persist their newer intent first.
            yield()
            if (engine === player && revision == launchRevision && needsForegroundRepair(player)) resumeOnLaunch(revision)
        }
    }
    private fun needsForegroundRepair(player: ExoPlayer): Boolean {
        val current = state.value
        val saved = launchState.read(current.profileId)
        if (engineBorrowed || !ready || restoring || pending.isNotEmpty() || current.pendingSource != null ||
            saved.output != PlaybackOutput.MUSIC || saved.stopped || launchResumeProfile != null || launchPreparePaused ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false
        if (saved.playing && (waveTrackErrorJob?.isActive == true || waveRecovery.retryAtMillis != null ||
                current.waveLoading && waveAdvance)) return false
        if (current.current?.available != true && !(saved.playing && current.wave && current.current == null && remoteEnabled(current.profileId))) return false
        return player.playbackState == Player.STATE_IDLE || player.mediaItemCount == 0 || player.playerError != null ||
            saved.playing && (!player.playWhenReady || current.waveIssue != null && player.playbackState == Player.STATE_ENDED)
    }
    fun resumeOnLaunch(expectedRevision: Long) {
        val profile = state.value.profileId
        val saved = launchState.read(profile)
        if (expectedRevision != launchRevision || saved.output != PlaybackOutput.MUSIC || saved.stopped) return
        recordSession(DiagnosticOperation.SESSION_RESTORE, SessionStateReason.LAUNCH)
        cancelLaunchResume()
        if (!saved.playing) {
            val ticket = launchResumeGeneration
            command(launchResume = true) {
                if (ticket == launchResumeGeneration && launchState.read(profile) == saved) {
                    launchPreparePaused = true
                    prepareLaunchPause()
                }
            }
            return
        }
        val ticket = ++launchResumeGeneration
        launchResumeProfile = profile
        launchResumeAttempts = 0
        val started = android.os.SystemClock.elapsedRealtime()
        var attempted = started
        val delays = longArrayOf(5_000, 10_000, 20_000, 40_000, 60_000, 60_000)
        diagnostic(OperationDiagnostic(DiagnosticOperation.LAUNCH_RESUME_WAIT, attempt = 0))
        launchResumeJob = scope.launch {
            try {
                while (ticket == launchResumeGeneration) {
                    delay(500)
                    if (!launchResumeValid(profile)) { cancelLaunchResume(); return@launch }
                    val player = engine
                    if (player?.isPlaying == true) {
                        cancelLaunchResume(DiagnosticOperation.LAUNCH_RESUME_STARTED); return@launch
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - started >= 300_000) {
                        cancelLaunchResume(DiagnosticOperation.LAUNCH_RESUME_EXHAUSTED); return@launch
                    }
                    val failure = launchResumeFailure ?: continue
                    // No request while offline, buffering, restoring metadata or doing normal wave retries.
                    if (!networkAvailable() || player == null || !ready || restoring || pending.isNotEmpty() ||
                        state.value.pendingSource != null || player.playbackState == Player.STATE_BUFFERING ||
                        state.value.wave && (state.value.waveLoading || waveTrackErrorJob?.isActive == true || waveRecovery.retryAtMillis != null)) continue
                    if (player.playerError == null && state.value.waveIssue == null) continue
                    if (launchResumeAttempts >= delays.size) {
                        cancelLaunchResume(DiagnosticOperation.LAUNCH_RESUME_EXHAUSTED); return@launch
                    }
                    if (now - attempted < delays[launchResumeAttempts]) continue
                    launchResumeAttempts++
                    attempted = now
                    launchResumeFailure = null
                    diagnostic(OperationDiagnostic(DiagnosticOperation.LAUNCH_RESUME_RETRY, failure, attempt = launchResumeAttempts))
                    if (state.value.wave) waveRecovery.reset()
                    requestLaunchPlay(ticket, profile)
                }
            } finally {
                if (ticket == launchResumeGeneration) cancelLaunchResume()
            }
        }
        requestLaunchPlay(ticket, profile)
    }
    private fun launchResumeValid(profile: String) = state.value.profileId == profile && !engineBorrowed &&
        launchState.read(profile) == LaunchState(PlaybackOutput.MUSIC, true)
    private fun requestLaunchPlay(ticket: Long, profile: String) = command(playing = true, launchResume = true) {
        if (ticket == launchResumeGeneration && launchResumeValid(profile)) playSession()
    }
    private fun launchSourceFailed(category: DiagnosticCategory) {
        if (launchResumeProfile == null) return
        if (category !in setOf(DiagnosticCategory.NETWORK, DiagnosticCategory.SERVER)) { cancelLaunchResume(); return }
        launchResumeFailure = category
        diagnostic(OperationDiagnostic(DiagnosticOperation.LAUNCH_RESUME_WAIT, category, attempt = launchResumeAttempts))
    }
    private fun cancelLaunchResume(event: DiagnosticOperation = DiagnosticOperation.LAUNCH_RESUME_CANCELLED) {
        val active = launchResumeProfile != null
        launchResumeGeneration++
        launchResumeProfile = null
        launchResumeAfterAttach = false
        pendingInterfacePlay = null
        launchResumeFailure = null
        launchPreparePaused = false
        launchResumeJob?.cancel(); launchResumeJob = null
        if (active) diagnostic(OperationDiagnostic(event, attempt = launchResumeAttempts))
    }
    private fun supersedeLaunchResume() {
        launchRevisionValue++
        cancelLaunchResume()
        cancelPendingBookPlay()
    }
    /** Foreground restoration prepares a saved Pause, without turning it into Play or Stop. */
    private fun prepareLaunchPause() {
        val player = engine ?: return
        if (!launchPreparePaused || waitingId != null) return
        // A failed paused source waits for Play/Retry; Pause must not create an error -> prepare loop.
        if (player.playerError != null) { launchPreparePaused = false; return }
        if (restoreEmptyEngine(resume = false) || player.mediaItemCount == 0) return
        launchPreparePaused = false
        if (!player.playWhenReady && !launchState.read(state.value.profileId).stopped &&
            player.playbackState in setOf(Player.STATE_IDLE, Player.STATE_ENDED))
            player.prepare()
    }
    fun pauseForClips() = sessionPause()
    fun saveForExit() {
        if (!engineBorrowed && ready && !restoring) { publish(); checkpoint() }
        prefs.edit().commit()
        launchState.flush()
    }
    fun audioSessionId(): Int = engine?.audioSessionId ?: 0

    override suspend fun queuePage(offset: Int, limit: Int): CatalogPage<Track> {
        require(offset >= 0 && limit in 1..500 && offset <= Int.MAX_VALUE - limit)
        referenceOrder?.let { order ->
            val snapshot = order.references
            val from = offset.coerceAtMost(snapshot.size)
            val selected = snapshot.subList(from, (from + limit).coerceAtMost(snapshot.size))
            return CatalogPage(resolveReferences(selected), snapshot.size, offset)
        }
        val indexed = library as? IndexedLocalLibrary ?: return super<PlaybackController>.queuePage(offset, limit)
        if (!followLibrary) return super<PlaybackController>.queuePage(offset, limit)
        val profile = state.value.profileId
        val source = prefs.getString("source:$profile", null)?.let { runCatching { Source.valueOf(it) }.getOrNull() }
        val revision = indexed.indexRevision
        val page = indexed.pageTracks(CatalogFilter(source = source), offset = offset, limit = limit)
        if (!followLibrary || state.value.profileId != profile)
            return super<PlaybackController>.queuePage(offset, limit)
        if (indexed.indexRevision != revision || prefs.getString("source:$profile", null) != source?.name) {
            val currentSource = prefs.getString("source:$profile", null)
                ?.let { runCatching { Source.valueOf(it) }.getOrNull() }
            return indexed.pageTracks(CatalogFilter(source = currentSource), offset = offset, limit = limit)
        }
        return page
    }

    /** A media-button receiver may create the service before the local catalog has loaded.
     * Only describe the saved item here; the normal profile-scoped restore resolves its URI. */
    internal fun resumptionItem(): MediaItem? {
        val profile = state.value.profileId
        val saved = runCatching { JSONObject(prefs.getString("queue:$profile", "")!!) }.getOrNull() ?: return null
        val currentId = saved.optString("current")
        val rows = saved.optJSONArray("tracks")
        val item = (0 until (rows?.length() ?: 0)).mapNotNull { rows?.optJSONObject(it) }
            .firstOrNull { it.optString("id") == currentId }
        val wave = saved.optBoolean("wave", false)
        if (item == null && !wave) return null
        val title = item?.optString("title")?.takeIf { it.isNotBlank() } ?: "Моя волна"
        val artist = item?.optString("artist")?.takeIf { it.isNotBlank() }
        val album = item?.optString("album")?.takeIf { it.isNotBlank() }
        return MediaItem.Builder().setMediaId(BrowserSources.RESUME)
            .setUri("ymplayer2://browser/${BrowserSources.RESUME}")
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
                .setAlbumTitle(album).setDisplayTitle(title).setSubtitle(artist).setDescription(album)
                .setIsPlayable(true).build()).build()
    }

    internal fun attach(player: ExoPlayer) {
        check(engine == null)
        engine = player
        // Connection describes the engine's lifetime, independently of whether
        // an empty/unavailable account-scoped source can produce metadata.
        mutable.value = state.value.copy(connected = true)
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { if (engine === player && !engineBorrowed && !updating && !restoring && ready) {
                publish()
                recordAudible(player)
                if (referenceOrder != null && events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                    startDiskWork { refreshReferenceWindow(preserveCurrent = true) }
                }
                if (usesBoundedLocalWindow() && events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                    if (library is IndexedLocalLibrary) engine?.let(::refreshIndexedWindow)
                    else syncQueue(activeQueue())
                }
                checkpoint(); maintainWave(); maintainIndexedOrder()
            } }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (engine !== player || engineBorrowed) return
                if (isPlaying) cancelLaunchResume(DiagnosticOperation.LAUNCH_RESUME_STARTED)
                if (!isPlaying) lastAudible = null
                if (isPlaying && state.value.wave && !updating && !restoring) {
                    filterWave()
                    val id = player.currentMediaItem?.mediaId
                    if (id != null && id != waveStarted) { waveStarted = id; feedback(id, WaveFeedback.STARTED) }
                }
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (engine !== player || engineBorrowed) return
                val old = oldPosition.mediaItem?.mediaId
                if (!updating && !restoring && old != null && old != newPosition.mediaItem?.mediaId &&
                    state.value.origin.book != null && old == state.value.current?.id) {
                    saveBookPosition(completed = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                        seconds = (oldPosition.positionMs / 1000).toInt(), leaving = true)
                    bookListening.flush()
                    audibleChapter = null
                }
                if (!updating && !restoring && old != newPosition.mediaItem?.mediaId && old == waveStarted) {
                    feedback(old, if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) WaveFeedback.FINISHED else WaveFeedback.SKIP,
                        (oldPosition.positionMs / 1000).toInt())
                    waveStarted = null
                }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (engine !== player || engineBorrowed) return
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) lastAudible = null
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (engine !== player || engineBorrowed) return
                if (!updating && !restoring && playbackState == Player.STATE_ENDED && state.value.waveReserveActive &&
                    waveFallback.options(state.value.profileId).automaticReturn && musicWantsPlay() &&
                    (player.playWhenReady || waveReturnArmed)) {
                    if (waveReturnArmed) finishWaveReturn(player, atNaturalEnd = true)
                    return
                }
                if (!engineBorrowed && !updating && playbackState == Player.STATE_ENDED && player.playWhenReady && !waitingForCatalogPage(1) &&
                    state.value.continueWave && !state.value.wave) {
                    player.currentMediaItem?.mediaId?.let { completedListItem = state.value.profileId to it }
                }
                if (!updating && !restoring && playbackState == Player.STATE_ENDED && player.playbackState == Player.STATE_ENDED &&
                    !state.value.wave && !state.value.continueWave && !waitingForCatalogPage(1) && player.currentMediaItem != null &&
                    launchState.read(state.value.profileId).playing) {
                    writeMusicIntent(false, reason = SessionStateReason.LIST_ENDED)
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (engine !== player || engineBorrowed) return
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && waveReturnArmed) {
                    finishWaveReturn(player, atNaturalEnd = false)
                    return
                }
                if (!playWhenReady && !player.playWhenReady && reason in setOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
                        Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) {
                    cancelWaveFallback()
                    supersedeLaunchResume()
                    freezeWaveSelection()
                    // Media3 also reports a reason change for false -> false after an explicit Stop.
                    writeMusicIntent(false, stopped = launchState.read(state.value.profileId).stopped,
                        reason = if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
                            SessionStateReason.AUDIO_FOCUS_LOSS else SessionStateReason.AUDIO_BECOMING_NOISY)
                    if (state.value.wave && state.value.current != null && !launchState.read(state.value.profileId).stopped) {
                        launchPreparePaused = true
                        prepareLaunchPause()
                    }
                }
                if (!playWhenReady && !updating && !restoring && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                    completedListItem = null
                // Media3 can deliver our internal pause after the surrounding command returns.
                if (!playWhenReady && wavePausePending && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    wavePausePending = false
                    return
                }
                if (!updating && !restoring && state.value.wave && waveAdvance) waveResume = playWhenReady
            }
            override fun onPlayerError(error: PlaybackException) {
                if (engine !== player || engineBorrowed) return
                val failureDiagnostic = mediaFailureDiagnostic(DiagnosticOperation.AUDIO_PLAYBACK, error)
                diagnostic(failureDiagnostic)
                launchSourceFailed(failureDiagnostic.category)
                val remote = state.value.current?.source == Source.YANDEX
                val failure = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<MusicException>().firstOrNull()?.failure
                if (remote && state.value.wave && launchState.read(state.value.profileId).playing &&
                    (player.playWhenReady || waveAdvance && waveResume) &&
                    (failureDiagnostic.category in setOf(DiagnosticCategory.UNAVAILABLE, DiagnosticCategory.DECODER) ||
                        failure == null && error.errorCode in 3000..3999) && failedWaveTracks++ < 3) {
                    recoverWaveTrack()
                    return
                }
                mutable.value = state.value.copy(playing = false, buffering = false, error = if (remote)
                    failure?.message() ?: "Не удалось воспроизвести музыку Яндекса. Проверьте сеть и доступ к треку; нажмите воспроизведение для повтора."
                    else "Не удалось воспроизвести файл. Проверьте носитель или выберите другой трек.")
                if (remote && state.value.wave && (player.playWhenReady || waveAdvance && waveResume) &&
                    failureDiagnostic.category in setOf(DiagnosticCategory.NETWORK, DiagnosticCategory.SERVER) &&
                    launchResumeProfile == null && launchResumeValid(state.value.profileId)) {
                    val revision = launchRevision
                    scope.launch {
                        yield()
                        if (engine === player && revision == launchRevision && launchResumeProfile == null &&
                            launchResumeValid(state.value.profileId) && player.playerError != null) resumeOnLaunch(revision)
                    }
                }
                if (!remote) scope.launch { library.refresh() }
            }
        })
        recordSession(DiagnosticOperation.SESSION_RESTORE, SessionStateReason.METADATA_ONLY)
        pendingSourceAction?.let { action -> pendingSourceAction = null; action() }
        // A wave restores only its own small checkpoint; local/USB scanning is unrelated.
        val savedWave = runCatching { JSONObject(prefs.getString("queue:${state.value.profileId}", "{}")!!)
            .optBoolean("wave", false) }.getOrDefault(false)
        if (!engineBorrowed && !ready && state.value.pendingSource == null && savedWave) {
            ready = true
            restore(state.value.profileId)
            drainPending()
        }
        job = scope.launch {
            online?.let { music -> launch {
                var previous: OnlineCatalogState? = null
                music.catalog.combine(music.accounts.state) { catalog, _ -> catalog }.collect { catalog ->
                    // Same-profile SIGNED_IN -> LOADING is AccountAuth.signOut(), not cold loading.
                    if (catalog.profileId == state.value.profileId && previous?.profileId == catalog.profileId &&
                        previous?.phase == AuthPhase.SIGNED_IN && catalog.phase == AuthPhase.LOADING &&
                        state.value.origin.source != PlaybackSource.OFFLINE &&
                        (state.value.wave || state.value.current?.source == Source.YANDEX)) {
                        supersedeLaunchResume()
                        writeMusicIntent(false, reason = SessionStateReason.ACCOUNT_SIGNED_OUT)
                    }
                    previous = catalog
                    reconcileOnline()
                }
            } }
            offline?.let { cache -> launch { cache.state.collect { snapshot ->
                if (state.value.pendingSource == PlaybackSource.OFFLINE) {
                    val owner = snapshot.owner
                    if (!snapshot.enabled || owner?.profileId?.let { it != state.value.profileId } == true ||
                        pendingOfflineOwner?.let { it != owner } == true) cancelPendingSource()
                    else if (owner != null) pendingOfflineOwner = owner
                }
                if (ready && !restoring) reconcileOnline()
            } } }
            taste?.let { preferences ->
                launch { preferences.state.collect { filterWave() } }
                launch { preferences.changes.collect { change ->
                    if (change.owner == online?.accounts?.state?.value?.account?.id?.let { OfflineOwner(state.value.profileId, it) } &&
                        change.mutation.action == TasteAction.BLOCK) filterWave(change.mutation.target)
                } }
            }
            launch {
                library.state.collect { catalog ->
                    if (engineBorrowed || !catalog.ready || catalog.scanning) return@collect
                    // Offline owns no local/USB scan dependency; do not replace its pending selection.
                    if (state.value.pendingSource == PlaybackSource.OFFLINE) return@collect
                    if (!ready) {
                        ready = true
                        restore(state.value.profileId)
                        drainPending()
                    } else reconcile()
                }
            }
            while (isActive) {
                delay(500)
                // Until metadata arrives the engine may still describe the outgoing profile.
                if (!engineBorrowed && ready && !restoring) {
                    publish(); engine?.let(::recordAudible); maintainWaveFallback(); maintainWave(); maintainIndexedOrder()
                    if (state.value.playing && lastSavedSecond != state.value.positionSeconds) checkpoint()
                }
            }
        }
    }

    private fun recordAudible(player: Player) {
        val current = state.value.current ?: return
        val key = state.value.profileId to current.id
        if (player.isPlaying && current.id == player.currentMediaItem?.mediaId && key != lastAudible) {
            lastAudible = key
            if (state.value.origin.book != null) {
                val origin = state.value.origin
                audibleChapter = online?.accounts?.state?.value?.bookOwner()?.let { owner ->
                    if (audibleChapter != (owner to current.id)) bookListening.beginChapter(current.id)
                    val book = origin.book
                    if (book != null && book.accountId == owner.accountId && current.albumId == book.id)
                        bookDownloads?.listening(owner, Audiobook(book.id, origin.title, current.artist,
                            current.artworkUri, state.value.queueCount), current.id)
                    owner to current.id
                }
            } else listened(state.value.profileId, current)
        }
    }

    internal fun detach() {
        // Service teardown is not a newer user command. Keep only an actual
        // in-flight foreground Play request; a metadata-only attach stays silent.
        if (launchResumeProfile?.let(::launchResumeValid) == true) launchResumeAfterAttach = true
        else if (pendingInterfacePlay != (state.value.profileId to launchRevision)) supersedeLaunchResume()
        cancelPendingSource(recover = false)
        cancelCatalogPages()
        cancelWaveFallbackWork()
        reserveNetwork = null
        lastAudible = null
        if (ready && !restoring) { publish(); checkpoint() }
        recordSession(DiagnosticOperation.SESSION_RELEASE, SessionStateReason.SERVICE_RELEASE)
        indexedSelectionGeneration++
        indexedWindowJob?.cancel(); indexedWindowJob = null; restoring = false
        cancelWave(discardAudio = false)
        releaseCarClips(preserveIntent = true)
        borrowedOutput = null
        job?.cancel(); job = null; engine = null; ready = false
        // A later service-only attach restores metadata silently; it must not overwrite
        // the durable foreground Play request with the new engine's initial pause.
        mutable.value = state.value.copy(playing = false, buffering = false, connected = false)
    }

    private fun restorePendingLaunch() {
        pendingSourceLaunch?.let { (profile, saved) ->
            // An uncommitted source choice must not turn the old paused source into autoplay
            // when cache access/account is cancelled. A newer explicit command writes next.
            if (launchState.read(profile) == LaunchState(PlaybackOutput.MUSIC, true))
                launchState.write(profile, saved.output, saved.playing, saved.stopped)
        }
        pendingSourceLaunch = null
    }

    private fun cancelPendingSource(recover: Boolean = true) {
        if (state.value.pendingSource == null && pendingSourceAction == null) return
        indexedSelectionGeneration++
        indexedWindowJob?.cancel(); indexedWindowJob = null
        pendingSourceAction = null; pendingOfflineOwner = null; restoring = false
        restorePendingLaunch()
        mutable.value = state.value.copy(pendingSource = null)
        // A local-ready event may have arrived while Offline deliberately bypassed it.
        if (recover && !ready && engine != null && library.state.value.ready && !library.state.value.scanning) {
            ready = true
            restore(state.value.profileId)
            drainPending()
        }
    }

    private fun command(playing: Boolean? = null, requestedSource: PlaybackSource? = null, launchResume: Boolean = false,
        stopped: Boolean = false, intentReason: SessionStateReason = SessionStateReason.COMMAND,
        keepWaveFallback: Boolean = false, action: () -> Unit) {
        if (!launchResume && !keepWaveFallback && (playing != null || requestedSource != null)) cancelWaveFallback()
        if (!launchResume && (playing != null || requestedSource != null)) supersedeLaunchResume()
        val launchTicket = launchResumeGeneration
        cancelPendingSource(recover = requestedSource == null)
        if (!engineBorrowed && ready && !restoring && state.value.origin.source == PlaybackSource.OFFLINE) {
            publish(); saveOfflineBookmark()
        }
        if (!engineBorrowed && ready && !restoring && state.value.origin.localList != null) {
            publish(); saveLocalBookmark()
        }
        if (!engineBorrowed && ready && !restoring && state.value.origin.book != null) {
            publish(); saveBookPosition()
        }
        val saved = launchState.read(state.value.profileId)
        // Persist explicit intent before waiting for metadata. Seek/ordering do not
        // implicitly pause, and a queued Play must survive process death as Play.
        val requested = playing ?: (saved.output == PlaybackOutput.MUSIC && saved.playing)
        if (playing == false) freezeWaveSelection()
        if (engineBorrowed) {
            if (radioMode) radio?.release() else releaseCarClips()
            borrowedOutput = null
            if (!ready && library.state.value.ready && !library.state.value.scanning) ready = true
            if (ready && engine != null && requestedSource == null) restore(state.value.profileId)
            modeListeners.toList().forEach { it() }
        }
        // The outgoing radio's stop persists RADIO/paused. Claim the new music
        // owner afterwards, still before queuing any slow metadata operation.
        launchState.write(state.value.profileId, PlaybackOutput.MUSIC, requested,
            if (playing == null) saved.stopped else !playing && stopped)
        if (playing != null || requestedSource != null) recordSession(DiagnosticOperation.SESSION_INTENT,
            if (launchResume) SessionStateReason.LAUNCH else if (requestedSource != null) SessionStateReason.SOURCE_SELECTION else intentReason)
        if (requestedSource != null) {
            // This is only a visible request. The old queue/origin/bookmarks remain intact until
            // the account's cached metadata is ready, so no wave item becomes an offline bookmark.
            cancelCatalogPages()
            indexedSelectionGeneration++; indexedWindowJob?.cancel(); indexedWindowJob = null
            restoring = false; pending.clear()
            pendingOfflineOwner = offline?.state?.value?.owner
            pendingSourceLaunch = state.value.profileId to saved
            mutable.value = state.value.copy(pendingSource = requestedSource, error = null)
        }
        val execute = execute@{
            // A stale queued launch must neither run nor checkpoint the new engine's
            // initial pause over a newer Play waiting in the same metadata queue.
            if (launchResume && launchTicket != launchResumeGeneration) return@execute
            try { action() }
            finally {
                if (ready && engine != null && !restoring) { publish(); checkpoint() }
            }
        }
        if (requestedSource != null) {
            if (engine != null) execute()
            else { pendingSourceAction = execute; connect() }
        }
        else if (ready && engine != null && !restoring) execute()
        else { pending.addLast(execute); if (!ready || engine == null) connect() }
    }

    private fun drainPending() {
        while (ready && engine != null && !restoring && pending.isNotEmpty()) pending.removeFirst().invoke()
        if (ready && engine != null && !restoring) pendingInterfacePlay?.let { (profile, revision) ->
            pendingInterfacePlay = null
            if (state.value.profileId == profile) playOnInterfaceOpen(revision)
        }
        if (launchResumeAfterAttach && ready && engine != null && !restoring) {
            launchResumeAfterAttach = false
            launchResumeProfile?.takeIf(::launchResumeValid)?.let { requestLaunchPlay(launchResumeGeneration, it) }
        }
    }

    private fun diskCommand(playing: Boolean? = null, action: suspend () -> Unit) = command(playing) { startDiskWork(action = action) }

    /** Reuse the selection gate so commands issued during metadata IO keep their order. */
    private fun startDiskWork(completed: (() -> Unit)? = null, action: suspend () -> Unit) {
        val player = engine ?: return
        val profile = state.value.profileId
        val generation = ++indexedSelectionGeneration
        indexedWindowJob?.cancel()
        restoring = true
        indexedWindowJob = scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (engine === player && state.value.profileId == profile) {
                    player.pause()
                    mutable.value = state.value.copy(playing = false, buffering = false,
                        error = "Не удалось прочитать медиатеку. Обновите папки с музыкой и повторите выбор.")
                }
            } finally {
                finishDiskWork(player, generation, completed)
            }
        }
    }

    private fun finishDiskWork(player: ExoPlayer, generation: Long, completed: (() -> Unit)? = null) {
        if (generation != indexedSelectionGeneration) return
        restoring = false
        pendingOfflineOwner = null
        restorePendingLaunch()
        if (state.value.pendingSource != null) mutable.value = state.value.copy(pendingSource = null)
        if (!ready || engine !== player) return
        if (deferredReconcile) {
            deferredReconcile = false
            reconcileOnline()
            if (!restoring) reconcile()
        } else completed?.invoke()
        if (!restoring) filterWave()
        drainPending()
        if (!restoring) { publish(); checkpoint() }
    }

    private suspend fun localTracksByIds(profile: String, ids: Collection<String>): Map<String, Track> {
        if (ids.isEmpty()) return emptyMap()
        val indexed = library as? IndexedLocalLibrary
            ?: return library.tracks(profile).filter { it.id in ids }.associateBy(Track::id)
        var revision: Long
        var tracks: Map<String, Track>
        do {
            revision = indexed.indexRevision
            tracks = indexed.tracksByIds(ids)
        } while (indexed.indexRevision != revision)
        return tracks
    }

    private suspend fun editableQueue(): List<Track> {
        return activeQueue()
    }

    private suspend fun referencesFor(ids: Collection<String>): List<PlaybackReference> {
        val indexed = library as? IndexedLocalLibrary ?: return ids.distinct().mapNotNull { id ->
            knownTracks(state.value.profileId).find { it.id == id }?.let(PlaybackReference::from)
        }
        val local = indexed.referencesByIds(ids)
        val remote = knownTracks(state.value.profileId).associateBy(Track::id)
        return ids.distinct().mapNotNull { id -> local[id]?.let(::PlaybackReference)
            ?: remote[id]?.let(PlaybackReference::from) }
    }

    private suspend fun editableReferences(): List<PlaybackReference> {
        referenceOrder?.let { return it.references }
        val indexed = library as? IndexedLocalLibrary
        if (!followLibrary || indexed == null) return logicalQueue.map(PlaybackReference::from)
        val source = prefs.getString("source:${state.value.profileId}", null)?.let { runCatching { Source.valueOf(it) }.getOrNull() }
        return referencesFor(indexed.catalogTrackIds(source))
    }

    private suspend fun resolveReferences(refs: List<PlaybackReference>, source: PlaybackSource = state.value.origin.source,
        book: BookOrigin? = state.value.origin.book): List<Track> {
        val profile = state.value.profileId
        if (book != null) {
            val owner = BookOwner(profile, book.accountId)
            val allowed = online?.accounts?.state?.value?.bookOwner() == owner
            val saved = bookDownloads?.state?.value?.forOwner(owner)?.cached(book.id)
            return refs.map { ref ->
                val chapter = saved?.chapters?.firstOrNull { it.id == ref.id }
                chapter?.copy(available = allowed) ?: ref.remoteTrack(allowed && ref.albumId == book.id)
            }
        }
        if (source == PlaybackSource.OFFLINE) return refs.map { ref ->
            offline?.cachedTrack(profile, ref.id)?.copy(id = ref.id) ?: ref.remoteTrack(false)
        }
        val local = localTracksByIds(profile, refs.filter { it.saved.source != Source.YANDEX }.map(PlaybackReference::id))
        // Saved queue labels may still carry available=false from account LOADING.
        // Only a current API row can override availability of a persisted reference.
        val remote = online?.tracksForPlayback(profile).orEmpty().associateBy(Track::id)
        return refs.map { ref -> if (ref.saved.source != Source.YANDEX) ref.saved.resolve(local)
            else (remote[ref.id] ?: ref.remoteTrack(remoteEnabled(profile))).let {
                (offline?.decorate(profile, it) ?: it).let { track -> track.copy(available = track.available && remoteEnabled(profile)) }
            }
        }
    }

    private suspend fun resolveReference(ref: PlaybackReference) = resolveReferences(listOf(ref)).single()

    private suspend fun setReferences(refs: List<PlaybackReference>, preferred: String? = state.value.current?.id,
        position: Int = state.value.positionSeconds, resume: Boolean = state.value.playing, preserveCurrent: Boolean = true,
        pages: CatalogQueuePages? = null) {
        cancelCatalogPages()
        val order = referenceOrder ?: ReferencePlaybackOrder()
        order.replace(refs)
        referenceOrder = order
        followLibrary = false
        logicalQueue = emptyList()
        val loading = pages?.let {
            CatalogQueueExpansion(order, state.value.profileId, online?.accounts?.state?.value?.account?.id, it)
        }
        catalogExpansion = loading
        try { refreshReferenceWindow(preferred, position, resume, preserveCurrent) }
        catch (error: Exception) {
            if (catalogExpansion === loading) cancelCatalogPages()
            throw error
        }
        if (pages != null && loading != null) loadCatalogPages(loading, pages)
    }

    private suspend fun refreshReferenceWindow(id: String? = engine?.currentMediaItem?.mediaId ?: state.value.current?.id,
        position: Int = state.value.positionSeconds, resume: Boolean = state.value.playing, preserveCurrent: Boolean = true,
        preserveError: Boolean = false) {
        val order = referenceOrder ?: return
        val player = engine ?: return
        val selected = order.reference(id) ?: order.references.getOrNull(state.value.index.coerceAtMost((order.references.size - 1).coerceAtLeast(0)))
        val current = selected?.let { resolveReference(it) }
        val index = order.index(current?.id).coerceAtLeast(0)
        val from = (index - 1).coerceIn(0, (order.references.size - 3).coerceAtLeast(0))
        val visible = resolveReferences(order.references.drop(from).take(3))
        val previous = current?.let { adjacentReference(order, it.id, -1) }
        val next = current?.let { adjacentReference(order, it.id, 1) }
        val media = (if (previous?.id == next?.id) listOfNotNull(current, next) else listOfNotNull(previous, current, next))
            .filter(Track::available).distinctBy(Track::id).map { order.index(it.id) to it }
        val keepAudio = preserveCurrent && current?.available == true && player.currentMediaItem?.mediaId == current.id
        updating = true
        try {
            applyOrderingModes()
            localMediaEntries = media.associate { it.second.id to it }
            waitingId = current?.takeIf { !it.available }?.id
            mutable.value = state.value.copy(queue = visible, index = index, queueOffset = from,
                queueTotal = order.references.size, currentTrack = current, automaticLocal = false,
                automaticSource = null, referenceQueue = true, explicitQueueIds = order.ids,
                queueRevision = order.revision + ((library as? IndexedLocalLibrary)?.indexRevision ?: 0),
                positionSeconds = if (keepAudio) (player.currentPosition / 1000).toInt() else position.coerceIn(0, current?.durationSeconds ?: 0),
                playing = resume && current?.available == true, connected = true,
                error = state.value.error.takeIf { preserveError },
                previousAvailable = previous != null || waitingForCatalogPage(-1),
                nextAvailable = next != null || waitingForCatalogPage(1))
            if (keepAudio) syncPlayerItems(player, media)
            else {
                player.pause()
                if (waitingId != null || media.isEmpty()) player.clearMediaItems()
                else player.setMediaItems(media.map { it.second.mediaItem(state.value.profileId, state.value.origin.book) },
                    media.indexOfFirst { it.second.id == current?.id }.coerceAtLeast(0), state.value.positionSeconds.toLong() * 1000)
                if (current?.available == true && !launchState.read(state.value.profileId).stopped) {
                    player.prepare()
                    if (resume && launchState.read(state.value.profileId).playing) player.play()
                }
            }
        } finally { updating = false }
        prepareLaunchPause(); publish(); checkpoint()
    }

    private suspend fun skipReference(direction: Int, resume: Boolean = engine?.playWhenReady == true) {
        val order = referenceOrder ?: return
        val currentId = state.value.current?.id
        val next = adjacentReference(order, currentId, direction)
        if (next == null) {
            if (waitingForCatalogPage(direction)) {
                catalogExpansion?.skip = CatalogQueueSkip(direction, currentId, launchRevision)
                return
            }
            engine?.pause(); publish(); checkpoint(); return
        }
        catalogExpansion?.skip = null
        refreshReferenceWindow(next.id, 0, resume, preserveCurrent = false)
    }

    private fun waitingForCatalogPage(direction: Int) = catalogExpansion?.waiting(direction,
        state.value.shuffle || state.value.repeatMode == RepeatMode.ALL) == true

    private suspend fun adjacentReference(order: ReferencePlaybackOrder, id: String?, direction: Int) =
        order.adjacent(id, direction, state.value.shuffle, state.value.repeatMode, ::resolveReference,
            allowWrap = !waitingForCatalogPage(direction))

    override fun toggle() {
        // Execute the action shown by the UI, using the same paths as MediaSession.
        // In particular Play must not become Pause because a failed EOF still has waveResume=true.
        if (state.value.playing) pauseSession(SessionStateReason.COMMAND)
        else command(playing = true, keepWaveFallback = true) { playSession() }
    }
    override fun stop() = stopSession(SessionStateReason.COMMAND)
    /** Player.stop releases playback resources, not the playlist or its selected position.
     * Notification dismissal uses this same command; it must never erase a paused wave. */
    internal fun sessionStop() = command(playing = false, stopped = launchState.read(state.value.profileId).stopped,
        intentReason = SessionStateReason.CONTROLLER_STOP) {
        val player = engine ?: return@command
        publish()
        cancelWaveWork(discardAudio = false)
        player.pause(); player.stop()
        publish(); checkpoint()
    }
    /** Our TV panel's explicit Stop button has the same reset semantics as the app's button. */
    internal fun notificationStop() = stopSession(SessionStateReason.NOTIFICATION_STOP)
    private fun stopSession(reason: SessionStateReason) = command(playing = false, stopped = true, intentReason = reason) {
        val player = engine ?: return@command
        player.pause()
        if (state.value.wave) {
            // Explicit Stop starts a fresh wave next time; Pause/detach retain the full window.
            val heard = heardWaveHistory()
            cancelWaveWork()
            waveBatch = null; waveItems.clear(); waveHistory.restore(heard)
            load(emptyList(), 0, 0)
            waveAdvance = true
        } else if (state.value.origin.book == null) {
            // Stopping Offline/a local list must not erase a separately parked wave.
            cancelWaveWork(discardAudio = false)
            mutable.value = state.value.copy(positionSeconds = 0)
            player.seekTo(0)
        }
        player.stop(); publish(); checkpoint()
    }
    override fun positionMillis(): Long {
        val player = engine
        if (player == null || engineBorrowed || android.os.Looper.myLooper() != player.applicationLooper ||
            waitingId != null || player.currentMediaItem?.mediaId != state.value.current?.id) return super.positionMillis()
        return player.currentPosition.coerceAtLeast(0L)
    }
    override fun seek(seconds: Int) = command {
        val duration = state.value.current?.durationSeconds ?: 0
        val position = seconds.coerceIn(0, duration)
        if (waitingId != null) mutable.value = state.value.copy(positionSeconds = position)
        else engine?.seekTo(position.toLong() * 1000)
        publish(); checkpoint()
    }
    override fun skip(direction: Int) = command {
        val player = engine ?: return@command
        if (direction == 0) return@command
        waveTrackErrorJob?.cancel(); waveTrackErrorJob = null; automaticWaveAdvance = false
        mutable.value = state.value.copy(error = null)
        if (referenceOrder != null) {
            startDiskWork { skipReference(if (direction > 0) 1 else -1) }
            return@command
        }
        if (waitingId != null) {
            if (library is IndexedLocalLibrary && usesBoundedLocalWindow()) {
                loadIndexedSelection(waitingId, 0, resume = false, direction = if (direction > 0) 1 else -1)
                return@command
            }
            val queue = activeQueue()
            val range = if (direction > 0) (state.value.index + 1 until queue.size).toList() else (state.value.index - 1 downTo 0).toList()
            val index = range.firstOrNull { queue[it].available }
                ?: if (state.value.repeatMode == RepeatMode.ALL) queue.indices.firstOrNull { queue[it].available } else null
            if (index != null) load(queue, index, 0)
            return@command
        }
        when {
            direction > 0 && player.hasNextMediaItem() -> player.seekToNextMediaItem()
            direction < 0 && player.hasPreviousMediaItem() -> player.seekToPreviousMediaItem()
            usesBoundedLocalWindow() && skipOutsideWindow(direction, player) -> return@command
            direction > 0 && state.value.wave -> {
                feedback(waveStarted, WaveFeedback.SKIP, state.value.positionSeconds); waveStarted = null
                waveAdvance = true; waveResume = player.playWhenReady
                pauseForWaveWait(player)
                fetchWave(); return@command
            }
            else -> player.pause()
        }
        player.prepare(); publish(); checkpoint()
    }
    override fun select(trackId: String) = command(playing = true) {
        if (referenceOrder?.ids?.contains(trackId) == true) {
            startDiskWork {
                val ref = referenceOrder?.reference(trackId) ?: return@startDiskWork
                if (resolveReference(ref).available) refreshReferenceWindow(trackId, 0, resume = true, preserveCurrent = false)
            }
            return@command
        }
        if (library is IndexedLocalLibrary && trackId.startsWith("local:") &&
            (followLibrary || logicalQueue.none { it.id == trackId })) {
            cancelWave()
            followLibrary = true
            // Selecting from search may cross the currently selected source filter.
            loadIndexedSelection(trackId, 0, resume = true, allowSourceChange = true, rejectUnavailable = true)
            return@command
        }
        val queue = if (followLibrary && library is IndexedLocalLibrary) emptyList() else activeQueue()
        val index = queue.indexOfFirst { it.id == trackId }
        if (index >= 0 && !queue[index].available) return@command
        val tracks = if (index < 0) knownTracks(state.value.profileId).filter { it.available } else emptyList()
        if (index < 0 && tracks.none { it.id == trackId }) return@command
        mutable.value = state.value.copy(error = null)
        if (index >= 0) {
            waveAdvance = false
            waveTrackErrorJob?.cancel(); waveTrackErrorJob = null
            val player = engine ?: return@command
            val mediaIndex = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == trackId }
            if (waitingId != null || mediaIndex == null) load(queue, index, 0)
            else player.seekTo(mediaIndex, 0)
        }
        else {
            cancelWave()
            followLibrary = tracks.first { it.id == trackId }.source != Source.YANDEX
            prefs.edit().remove("source:${state.value.profileId}").apply()
            val next = if (followLibrary) tracks.filter { it.source != Source.YANDEX } else tracks.filter { it.source == Source.YANDEX }
            if (library is IndexedLocalLibrary) {
                startDiskWork { setReferences(next.map(PlaybackReference::from), trackId, 0, resume = true, preserveCurrent = false) }
                return@command
            }
            load(next, next.indexOfFirst { it.id == trackId }, 0)
        }
        engine?.prepare(); engine?.play()
    }
    override fun switchProfile(profileId: String) = command {
        if (profileId == state.value.profileId || library.profiles.none { it.id == profileId }) return@command
        cancelWaveFallback()
        supersedeLaunchResume()
        engine?.pause(); publish(); checkpoint()
        cancelWave()
        launchState.write(profileId, PlaybackOutput.MUSIC, false)
        restore(profileId)
    }
    override fun chooseSource(source: Source?) = command(playing = false) {
        cancelWave()
        referenceOrder = null
        prefs.edit().putString("source:${state.value.profileId}", source?.name).apply()
        followLibrary = true
        indexedOrder?.reset()
        applyOrderingModes()
        if (library is IndexedLocalLibrary && usesBoundedLocalWindow()) {
            loadIndexedSelection(null, 0, resume = false)
            return@command
        }
        val queue = defaultQueue(state.value.profileId)
        load(queue, queue.indexOfFirst { it.available }.coerceAtLeast(0), 0)
    }

    override fun setRepeatMode(mode: RepeatMode) = command { if (!state.value.wave && state.value.origin.book == null) changeOrdering(state.value.withRepeat(mode)) }
    override fun setShuffle(enabled: Boolean) = command { if (!state.value.wave && state.value.origin.book == null) changeOrdering(state.value.withShuffle(enabled)) }
    override fun setContinueWave(enabled: Boolean) = command {
        if (!state.value.wave && (!enabled || state.value.origin.wave != null)) changeOrdering(state.value.withContinuation(enabled))
    }
    private fun changeOrdering(next: PlaybackState) {
        val before = state.value
        if (before.shuffle != next.shuffle) { referenceOrder?.resetShuffle(); indexedOrder?.reset() }
        val bounded = usesBoundedLocalWindow()
        val queue = if (referenceOrder == null && !(followLibrary && indexedOrder != null)) activeQueue() else emptyList()
        // Engine listeners must see a complete logical mode transition, never half of it.
        updating = true
        try { mutable.value = next; applyOrderingModes() } finally { updating = false }
        when {
            referenceOrder != null -> { checkpoint(); startDiskWork { refreshReferenceWindow() } }
            followLibrary && indexedOrder != null -> {
                checkpoint()
                loadIndexedSelection(next.current?.id, next.positionSeconds, next.playing, preserveCurrent = true)
            }
            bounded != usesBoundedLocalWindow() -> syncQueue(queue)
            else -> { publish(); checkpoint() }
        }
    }
    override fun enqueue(trackId: String) = enqueueMany(listOf(trackId))
    // Editing a named playlist's playback queue does not edit the playlist itself.
    private fun editingLocalSnapshot() = state.value.origin.localList?.let { it.playlistId == null && it != LocalListTarget.favorites } == true
    override fun enqueueMany(trackIds: List<String>) = placeInQueue(trackIds, next = false)
    override fun enqueueNext(trackIds: List<String>) = placeInQueue(trackIds, next = true)
    private fun placeInQueue(trackIds: List<String>, next: Boolean) = diskCommand {
        if (next && !state.value.supportsQueueOrdering) return@diskCommand
        val ids = trackIds.distinct()
        val known = knownTracks(state.value.profileId).associateBy(Track::id) + localTracksByIds(state.value.profileId, ids)
        val tracks = ids.mapNotNull { known[it]?.takeIf(Track::available) }
        if (tracks.isEmpty()) return@diskCommand
        if (library is IndexedLocalLibrary) {
            val refs = editableReferences()
            val additions = tracks.map(PlaybackReference::from)
            val updated = if (next) refs.withNextGroup(additions, state.value.current?.id, PlaybackReference::id)
                else (refs + additions).distinctBy(PlaybackReference::id)
            if (updated == refs) return@diskCommand
            cancelWave(keepLocalList = editingLocalSnapshot() && updated.none { it.saved.source == Source.YANDEX })
            setReferences(updated)
            return@diskCommand
        }
        val queue = editableQueue()
        val updated = if (next) queue.withNextGroup(tracks, state.value.current?.id, Track::id)
            else (queue + tracks).distinctBy(Track::id)
        if (updated == queue) return@diskCommand
        cancelWave(keepLocalList = editingLocalSnapshot() && updated.none { it.source == Source.YANDEX })
        followLibrary = false
        syncQueue(updated)
    }
    override fun moveInQueue(trackId: String, toIndex: Int) = diskCommand {
        if (state.value.origin.book != null) return@diskCommand
        if (library is IndexedLocalLibrary) {
            val refs = editableReferences()
            val from = refs.indexOfFirst { it.id == trackId }
            if (from < 0 || toIndex !in refs.indices || from == toIndex) return@diskCommand
            cancelWave(keepLocalList = editingLocalSnapshot())
            setReferences(refs.toMutableList().apply { add(toIndex, removeAt(from)) })
            return@diskCommand
        }
        val queue = editableQueue()
        val from = queue.indexOfFirst { it.id == trackId }
        if (from < 0 || toIndex !in queue.indices || from == toIndex) return@diskCommand
        cancelWave(keepLocalList = editingLocalSnapshot())
        followLibrary = false
        syncQueue(queue.toMutableList().apply { add(toIndex, removeAt(from)) })
    }
    override fun removeFromQueue(trackId: String) = diskCommand {
        if (state.value.origin.book != null) return@diskCommand
        if (library is IndexedLocalLibrary) {
            val refs = editableReferences()
            if (refs.none { it.id == trackId }) return@diskCommand
            val before = state.value
            val removingCurrent = before.current?.id == trackId
            cancelWave(keepLocalList = editingLocalSnapshot())
            if (removingCurrent) engine?.pause()
            setReferences(refs.filterNot { it.id == trackId }, if (removingCurrent) null else before.current?.id,
                if (removingCurrent) 0 else before.positionSeconds, before.playing && !removingCurrent)
            return@diskCommand
        }
        val queue = editableQueue()
        val index = queue.indexOfFirst { it.id == trackId }
        if (index < 0) return@diskCommand
        cancelWave(keepLocalList = editingLocalSnapshot())
        followLibrary = false
        // Removing the current item must not unexpectedly start its successor.
        if (state.value.current?.id == trackId) { engine?.pause(); mutable.value = state.value.copy(error = null) }
        syncQueue(queue.filterNot { it.id == trackId })
    }
    override fun clearQueue() = command(playing = false) {
        val waveKey = myWaveBookmarkKey().takeIf { state.value.wave && state.value.origin.source == PlaybackSource.MY_WAVE }
        cancelWave(discardAudio = state.value.wave)
        waveKey?.let { prefs.edit().remove(it).apply() }
        followLibrary = false
        mutable.value = state.value.copy(error = null)
        load(emptyList(), 0, 0)
    }
    override fun playQueue(trackIds: List<String>, startId: String?) = diskCommand(playing = true) {
        playResolvedQueue(trackIds, startId)
    }
    override fun playList(trackIds: List<String>, startId: String?, origin: PlaybackOrigin) = diskCommand(playing = true) {
        playResolvedQueue(trackIds, startId, origin)
    }
    override fun bookmarks(owner: BookOwner) = bookListening.state.map {
        if (it.owner == owner) it.marks else emptyList()
    }.distinctUntilChanged()

    private var parkedMusic: MusicWhileReading? = null
    override val musicPlayer: PlaybackController
        get() {
            val current = state.value
            if (current.origin.book == null) return this
            return parkedMusic?.takeIf { it.state.value.profileId == current.profileId }
                ?: musicView(PlaybackState(current.profileId, emptyList(), localLists = current.localLists), emptyList())
        }

    private fun musicView(music: PlaybackState, refs: List<PlaybackReference>) =
        MusicWhileReading(this, music, page = { offset, limit ->
            val local = library as? IndexedLocalLibrary
            if (music.automaticLocal && local != null) {
                local.pageTracks(CatalogFilter(source = music.automaticSource), offset = offset, limit = limit)
            } else {
                val page = refs.drop(offset).take(limit)
                CatalogPage(resolveReferences(page, music.origin.source, book = null), refs.size, offset)
            }
        }, activate = { action ->
            val profile = music.profileId
            if (profile == state.value.profileId) {
                if (state.value.origin.book == null) action()
                else command(playing = false) {
                    engine?.pause()
                    publish()
                    checkpoint()
                    restore(profile, musicOnly = true)
                    if (restoring) pending.addLast { if (state.value.profileId == profile && state.value.origin.book == null) action() }
                    else action()
                }
            }
        })

    /** Save once on the music-to-book boundary, never on subsequent chapter or book changes. */
    private fun parkMusic() {
        publish()
        checkpoint()
        val music = state.value
        val profile = music.profileId
        parkedMusic = musicView(music, referenceOrder?.references ?: music.queue.map(PlaybackReference::from))
        prefs.edit().putString("music:queue:$profile", prefs.getString("queue:$profile", null))
            .putString("music:references:$profile", if (referenceOrder != null) prefs.getString("references:$profile", null) else null)
            .apply()
    }

    private suspend fun restoreParkedMusic(profile: String) {
        val json = parkedQueue(profile) ?: return
        val origin = readOrigin(json)
        val labels = if (json.optBoolean("referenceOrder")) prefs.getString("music:references:$profile", null) else null
        val refs = withContext(Dispatchers.Default) {
            val rows = labels?.let { runCatching { JSONArray(it) }.getOrNull() } ?: json.optJSONArray("tracks")
            (0 until (rows?.length() ?: 0)).mapNotNull { i ->
                runCatching { PlaybackReference.read(rows!!.getJSONObject(i)) }.getOrNull()
            }
        }
        val index = refs.indexOfFirst { it.id == json.optString("current") }.coerceAtLeast(0)
        val from = (index - 1).coerceAtLeast(0)
        val visible = resolveReferences(refs.drop(from).take(3), origin.source, book = null)
        val music = PlaybackState(profile, visible, index, json.optInt("position"), origin = origin,
            wave = json.optBoolean("wave"), queueOffset = from, queueTotal = refs.size,
            automaticLocal = json.optBoolean("followLibrary"), localLists = localBookmarks.history(profile),
            automaticSource = prefs.getString("source:$profile", null)?.let { runCatching { Source.valueOf(it) }.getOrNull() },
            previousAvailable = index > 0, nextAvailable = index < refs.lastIndex,
            repeatMode = runCatching { RepeatMode.valueOf(json.getString("repeat")) }.getOrDefault(RepeatMode.OFF),
            shuffle = json.optBoolean("shuffle"), continueWave = json.optBoolean("continueWave"))
        parkedMusic = musicView(music, refs)
    }

    private fun parkedQueue(profile: String) = runCatching { JSONObject(prefs.getString("music:queue:$profile", "")!!) }
        .getOrNull()?.takeUnless { it.optJSONObject("origin")?.has("book") == true }

    private fun ownsBook(owner: BookOwner) = state.value.profileId == owner.profileId &&
        online?.accounts?.state?.value?.bookOwner() == owner && remoteEnabled(owner.profileId)

    private suspend fun bookStart(owner: BookOwner, details: AudiobookDetails, selected: String? = null,
        followAccount: Boolean = false): BookStart? {
        if (!ownsBook(owner)) return null
        val files = bookDownloads?.state?.value?.forOwner(owner)
        val id = details.book.id
        val offline = files?.current?.cached(id) != null || (files?.auto == true && id in files.ready)
        val start = bookListening.resolve(owner, details, selected, offline, followAccount) ?: return null
        if ((!networkAvailable() || bookListening.state.value.issue == MusicFailure.NETWORK) &&
            bookDownloads?.audio(owner, id, start.chapterId) == null) return null
        return start.takeIf { ownsBook(owner) }
    }

    fun cancelPendingBookPlay(): Boolean {
        val job = pendingBookPlay ?: return false
        pendingBookPlay = null
        job.cancel()
        return true
    }

    override fun continueBook(owner: BookOwner, recent: RecentBook?) {
        if (online?.accounts?.state?.value?.bookOwner() == owner) requestBookPlay(null, recent, owner)
    }

    /** One physical Play, even before the queue, account or chapter list has been restored. */
    internal fun requestBookPlay(screen: StateFlow<BookCatalogState>?, recent: RecentBook? = null,
        requestedOwner: BookOwner? = null, explicit: BookStart? = null) {
        val music = online ?: return
        if (pendingBookPlay != null && requestedOwner == null) return
        val profile = state.value.profileId
        val expected = requestedOwner ?: music.accounts.state.value.bookOwner()
        val initialScreen = screen?.value?.takeIf { it.owner != null }
        supersedeLaunchResume()
        val request = scope.launch(start = CoroutineStart.LAZY) {
            val owner = music.awaitBookOwner(profile) ?: return@launch
            if ((expected != null && expected != owner) || !ownsBook(owner)) return@launch
            val selected = (initialScreen ?: screen?.value)?.selected?.id
            val reading = state.value.origin.book?.takeIf {
                requestedOwner == null && !radioMode && (selected == null || selected == it.id)
            }
            val start = when {
                explicit != null -> bookStart(owner, explicit.details, explicit.chapterId.takeIf { explicit.explicitChapter })
                recent != null -> {
                    val details = bookDownloads?.state?.value?.forOwner(owner)?.cached(recent.book.id)
                        ?: try { bookCatalog?.chapters(owner, recent.book.id) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            ensureActive()
                            bookListening.recentFailed(owner, recent, (e as? MusicException)?.failure ?: MusicFailure.RESPONSE)
                            null
                        } ?: return@launch
                    bookStart(owner, details, recent.chapterId)
                }
                reading != null -> {
                    if (state.value.playing) return@launch
                    val refs = referenceOrder?.references ?: logicalQueue.map(PlaybackReference::from)
                    bookStart(owner, bookDetails(reading, refs), followAccount = selected == null)
                }
                selected != null -> {
                    val shown = screen?.first { it.owner != owner || it.selected?.id != selected || !it.loading }
                        ?: return@launch
                    val details = shown.details?.takeIf { it.book.id == selected && shown.owner == owner } ?: return@launch
                    bookStart(owner, details)
                }
                else -> bookListening.resolveContinuation(owner)
            }
            ensureActive()
            if (!ownsBook(owner)) return@launch
            // Compose may finish restoring the same edition while the progress request is in flight.
            val visible = screen?.value?.selected?.id
            if (visible != selected && (initialScreen != null || visible != start?.details?.book?.id)) return@launch
            if (start == null) {
                val issue = bookListening.state.value.issue ?: MusicFailure.UNAVAILABLE
                if (recent != null) bookListening.recentFailed(owner, recent, issue)
                else if (reading != null) mutable.value = state.value.copy(error = issue.message())
                return@launch
            }
            // Only now claim the output. No music Play intent is written while the target is unknown.
            pendingBookPlay = null
            if (reading != null) {
                if (state.value.origin.book == reading && !state.value.playing) {
                    command(playing = true, keepWaveFallback = true) {
                        mutable.value = state.value.copy(error = null)
                        resumeBook(reading, start)
                    }
                }
            } else startBookQueue(owner, start)
        }
        pendingBookPlay = request
        request.invokeOnCompletion { if (pendingBookPlay === request) pendingBookPlay = null }
        if (radioMode || ready && engine != null && !restoring) request.start()
        else {
            pending.addLast { request.start() }
            if (engine == null) connect()
        }
    }

    override fun playBook(owner: BookOwner, start: BookStart) {
        // Resolve outside the music command queue. A cancelled or failed selection
        // must never write a Play checkpoint for the previous source.
        if (ownsBook(owner)) requestBookPlay(null, requestedOwner = owner, explicit = start)
    }

    private fun AudiobookDetails.playableChapters() =
        chapters.filter { it.source == Source.YANDEX && it.albumId == book.id && it.available }
            .map { it.copy(album = book.title, artist = book.credits.ifBlank { it.artist }, artworkUri = book.artwork ?: it.artworkUri) }

    private fun Audiobook.origin(owner: BookOwner) =
        PlaybackOrigin(PlaybackSource.LIST, title, book = BookOrigin(id, owner.accountId))

    // Only a parked book can follow changes made on another device. Never interrupt audio or claim music.
    override suspend fun refreshBookSession(owner: BookOwner) {
        val revision = launchRevision
        val start = bookListening.resolveContinuation(owner) ?: return
        fun updatePaused() {
            val output = state.value
            if (!ownsBook(owner) || engineBorrowed || launchRevision != revision || pendingBookPlay != null ||
                output.origin.book == null || output.playing || output.buffering || engine?.playWhenReady == true ||
                (output.current?.id == start.chapterId && output.positionSeconds == start.seconds)) return
            startDiskWork { applyBookCheckpoint(owner, start, resume = false) }
        }
        if (ready && !restoring && engine != null) updatePaused()
        else if (engine != null && !engineBorrowed) pending.addLast(::updatePaused)
    }

    private suspend fun applyBookCheckpoint(owner: BookOwner, start: BookStart, resume: Boolean) {
        val chapters = start.details.playableChapters()
        if (!ownsBook(owner) || chapters.none { it.id == start.chapterId }) return
        // A remotely changed position is not a new local listening event.
        audibleChapter = null
        lastAudible = null
        mutable.value = state.value.copy(origin = start.details.book.origin(owner), error = null)
        setReferences(chapters.map(PlaybackReference::from), start.chapterId, start.seconds, resume, preserveCurrent = false)
    }

    private fun startBookQueue(owner: BookOwner, start: BookStart) {
        val chapters = start.details.playableChapters()
        if (!ownsBook(owner) || chapters.none { it.id == start.chapterId }) return
        val origin = start.details.book.origin(owner)
        val before = launchState.read(owner.profileId)
        diskCommand(playing = true) {
            val revision = launchRevision
            fun valid() = ownsBook(owner) && launchRevision == revision && launchState.read(owner.profileId).playing
            if (!valid()) return@diskCommand
            if (state.value.origin.book == null) parkMusic()
            val point = LocalListPosition(start.chapterId, start.seconds, RepeatMode.OFF, false)
            val started = playResolvedQueue(chapters.map(Track::id), start.chapterId, origin, point,
                savedRefs = chapters.map(PlaybackReference::from), canCommit = ::valid)
            if (!started && valid() && before.output == PlaybackOutput.MUSIC)
                launchState.write(owner.profileId, before.output, before.playing, before.stopped)
        }
    }

    private fun bookDetails(origin: BookOrigin, refs: List<PlaybackReference>): AudiobookDetails {
        val tracks = refs.filter { it.albumId == origin.id }.map { it.remoteTrack(true) }
        val first = tracks.firstOrNull()
        return AudiobookDetails(Audiobook(origin.id, state.value.origin.title, first?.artist.orEmpty(),
            first?.artworkUri, tracks.size), tracks)
    }

    /** Media buttons, the mini player, the paused chapter and launch all use the same account gate. */
    private fun resumeBook(origin: BookOrigin, resolved: BookStart? = null) {
        if (engine?.isPlaying == true) return
        val owner = BookOwner(state.value.profileId, origin.accountId)
        val refs = referenceOrder?.references ?: logicalQueue.map(PlaybackReference::from)
        val revision = launchRevision
        startDiskWork {
            val start = resolved ?: bookStart(owner, bookDetails(origin, refs), followAccount = true)
            if (state.value.origin.book != origin || revision != launchRevision || !ownsBook(owner) ||
                !launchState.read(owner.profileId).playing) return@startDiskWork
            if (start == null) {
                val error = bookListening.state.value.issue ?: MusicFailure.UNAVAILABLE
                mutable.value = state.value.copy(error = error.message())
                return@startDiskWork
            }
            if (origin.id != start.details.book.id) {
                applyBookCheckpoint(owner, start, resume = true)
                return@startDiskWork
            }
            audibleChapter = null
            lastAudible = null
            if (referenceOrder != null) {
                refreshReferenceWindow(start.chapterId, start.seconds, resume = true, preserveCurrent = false)
            } else {
                val index = logicalQueue.indexOfFirst { it.id == start.chapterId }
                if (index >= 0) load(logicalQueue, index, start.seconds, resume = true)
            }
        }
    }

    private fun saveBookPosition(completed: Boolean = engine?.playbackState == Player.STATE_ENDED,
        seconds: Int = state.value.positionSeconds, leaving: Boolean = false) {
        val current = state.value
        val origin = current.origin.book ?: return
        if (engineBorrowed || current.error != null) return
        val track = current.current ?: return
        val owner = online?.accounts?.state?.value?.bookOwner() ?: return
        // Preparing an inaccessible chapter or silently restoring a queue cannot overwrite a heard position.
        if (current.profileId != owner.profileId || origin.accountId != owner.accountId ||
            audibleChapter != (owner to track.id)) return
        val book = Audiobook(origin.id, current.origin.title, track.artist, track.artworkUri, current.queueCount)
        bookListening.heard(owner, book, track, current.index + 1, seconds, current.playing && !leaving, completed,
            lastChapter = current.index == current.queueCount - 1,
            following = current.queue.getOrNull(current.index - current.queueOffset + 1))
    }
    /** Rows came from the active account's API independently of the visible phone search. */
    fun playCatalogTracks(tracks: List<Track>, first: String?, origin: PlaybackOrigin, pages: CatalogQueuePages? = null) = diskCommand(playing = true) {
        val references = tracks.filter { it.source == Source.YANDEX && it.available }.map(PlaybackReference::from)
        playResolvedQueue(references.map(PlaybackReference::id), first, origin, savedRefs = references, pages = pages)
    }

    private fun cancelCatalogPages() {
        catalogExpansion = null
        catalogPageJob?.cancel()
        catalogPageJob = null
    }

    private fun loadCatalogPages(loading: CatalogQueueExpansion, pages: CatalogQueuePages) {
        catalogPageJob = scope.launch {
            channelFlow {
                fun read(direction: Int, flow: Flow<List<Track>>?) {
                    if (flow == null) return
                    launch {
                        try { flow.collect { send(CatalogQueueChunk(direction, it)) } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { diagnostic(diagnosticFailure(DiagnosticOperation.HTTP, error)) }
                        finally { if (isActive) send(CatalogQueueChunk(direction, null)) }
                    }
                }
                read(-1, pages.before)
                read(1, pages.after)
            }.collect { applyCatalogPage(loading, it) }
        }
    }

    private fun applyCatalogPage(loading: CatalogQueueExpansion, chunk: CatalogQueueChunk) {
        if (loading !== catalogExpansion) return
        val account = online?.accounts?.state?.value
        if (engineBorrowed || state.value.profileId != loading.profile || account == null || account.profileId != loading.profile ||
            account.phase != AuthPhase.SIGNED_IN || account.account?.id != loading.account) {
            cancelCatalogPages()
            return
        }
        if (restoring) {
            pending.addLast { applyCatalogPage(loading, chunk) }
            return
        }
        val player = engine ?: return
        if (chunk.tracks == null) {
            if (chunk.direction < 0) loading.before = false else loading.after = false
        } else {
            val references = chunk.tracks.filter { it.source == Source.YANDEX && it.available }.map(PlaybackReference::from)
            if (references.isEmpty()) return
            val known = loading.order.references
            loading.order.replace(if (chunk.direction < 0) references + known else known + references)
        }
        startDiskWork(completed = { maintainIndexedOrder() }) {
            val current = player.currentMediaItem?.mediaId ?: state.value.current?.id
            val skip = loading.skip?.takeIf { it.trackId == current && it.revision == launchRevision }
            loading.skip = skip
            val playing = player.playWhenReady && launchState.read(loading.profile).playing
            val ended = playing && player.playbackState == Player.STATE_ENDED
            val direction = skip?.direction ?: 1.takeIf { ended }
            val target = direction?.let { adjacentReference(loading.order, current, it) }
            if (target != null) {
                loading.skip = null
                refreshReferenceWindow(target.id, 0, playing, preserveCurrent = false)
            } else {
                if (skip != null && !waitingForCatalogPage(skip.direction)) loading.skip = null
                if (ended && !waitingForCatalogPage(1) && !state.value.continueWave)
                    writeMusicIntent(false, reason = SessionStateReason.LIST_ENDED)
                refreshReferenceWindow(id = current, resume = playing, preserveError = true)
            }
            if (!loading.before && !loading.after) catalogExpansion = null
        }
    }
    fun resumeFromCar() = sessionPlay()
    override fun resumeLocalList(target: LocalListTarget, members: List<SavedTrack>?) {
        val profile = state.value.profileId
        val before = launchState.read(profile)
        diskCommand(playing = true) {
            if (state.value.profileId != profile) return@diskCommand
            val active = state.value
            val sameMembers = members == null || members.map(SavedTrack::id) ==
                (referenceOrder?.references?.map(PlaybackReference::id) ?: logicalQueue.map(Track::id))
            if (active.origin.localList?.key == target.key && active.current?.available == true && sameMembers) {
                if (active.origin.localList != target) mutable.value = active.copy(origin = target.origin())
                if (!active.playing) playSession()
                return@diskCommand
            }
            val revision = launchRevision
            val refs = members?.map(::PlaybackReference) ?: withContext(Dispatchers.IO) { localBookmarks.references(profile, target) }
            val point = localBookmarks.position(profile, target)
            if (!playResolvedQueue(refs.map(PlaybackReference::id), point?.trackId, target.origin(), point, refs)) {
                if (before.output == PlaybackOutput.MUSIC && revision == launchRevision)
                    launchState.write(profile, before.output, before.playing, before.stopped)
                mutable.value = state.value.copy(error = "Треки списка недоступны. Проверьте подключение накопителя.")
            }
        }
    }

    override fun pinLocalList(target: LocalListTarget, pinned: Boolean) {
        val s = state.value
        mutable.value = s.copy(localLists = localBookmarks.pin(s.profileId, target, pinned))
    }

    private suspend fun playResolvedQueue(trackIds: List<String>, startId: String?, origin: PlaybackOrigin = PlaybackOrigin(PlaybackSource.LIST),
        point: LocalListPosition? = null, savedRefs: List<PlaybackReference>? = null, pages: CatalogQueuePages? = null,
        reserve: Boolean = false, canCommit: () -> Boolean = { true }): Boolean {
        if (library is IndexedLocalLibrary) {
            val refs = savedRefs ?: referencesFor(trackIds)
            if (refs.isEmpty()) return false
            val order = ReferencePlaybackOrder().apply { replace(refs) }
            // Validate the requested list using its source, while the outgoing
            // source/bookmark remains intact until a playable item is found.
            suspend fun resolveSelected(ref: PlaybackReference) = resolveReferences(listOf(ref), origin.source, origin.book).single()
            val preferred = order.reference(startId)?.let { resolveSelected(it) }
            if (!reserve && point != null && preferred?.available == false) return false
            val selected = preferred?.takeIf(Track::available)
                ?: order.adjacent(null, 1, point?.shuffle ?: state.value.shuffle, RepeatMode.OFF, ::resolveSelected) ?: return false
            if (!canCommit()) return false
            cancelWave()
            activeOfflineOwner = null
            setListOrigin(origin.withLocalTarget(refs), point)
            referenceOrder = order
            setReferences(refs, selected.id, point?.takeIf { it.trackId == selected.id }?.seconds ?: 0,
                resume = true, preserveCurrent = false, pages = pages)
            return true
        }
        val known = knownTracks(state.value.profileId).associateBy(Track::id) + localTracksByIds(state.value.profileId, trackIds)
        val queue = trackIds.distinct().mapNotNull { known[it]?.takeIf(Track::available) }
        if (queue.isEmpty() || !reserve && point != null && point.trackId in trackIds && queue.none { it.id == point.trackId } ||
            !canCommit()) return false
        cancelWave()
        activeOfflineOwner = null
        setListOrigin(origin.withLocalTarget(savedRefs ?: queue.map(PlaybackReference::from)), point)
        followLibrary = false
        val index = queue.indexOfFirst { it.id == startId }.coerceAtLeast(0)
        load(queue, index, point?.takeIf { it.trackId == queue[index].id }?.seconds ?: 0)
        engine?.prepare(); engine?.play()
        return true
    }

    private fun setListOrigin(origin: PlaybackOrigin, point: LocalListPosition?) {
        val next = state.value.copy(origin = origin)
        mutable.value = if (point == null) next else next.withRepeat(point.repeat).withShuffle(point.shuffle)
    }

    override fun playMyWave() = command(playing = true) {
        val request = waveSettings?.request(state.value.profileId) ?: WaveRequest()
        val sameWave = state.value.wave && state.value.origin.source == PlaybackSource.MY_WAVE &&
            activeWaveRequest.station == request.station && activeWaveRequest.settings.toSet() == request.settings.toSet()
        // A source button resumes the selection, including one just restored by switchProfile.
        // A changed request or an empty selection after explicit Stop starts a fresh session.
        if (sameWave && (state.value.current != null || state.value.waveLoading)) playSession()
        else if (!restoreMyWaveBookmark(request)) startWave(request, PlaybackSource.MY_WAVE)
    }
    override fun playWave(request: WaveRequest) = command(playing = true) { startWave(request, PlaybackSource.OBJECT_WAVE) }
    private fun startWave(request: WaveRequest, source: PlaybackSource, prepared: WaveBatch? = null) {
        if (waveApi == null || !remoteEnabled(state.value.profileId)) return
        val savedHistory = if (source == PlaybackSource.MY_WAVE) prefs.getString(myWaveHistoryKey(), "[]") else null
        cancelWave(discardAudio = prepared == null); followLibrary = false; referenceOrder = null; activeWaveRequest = request
        waveAccountId = online?.accounts?.state?.value?.account?.id
        if (source == PlaybackSource.MY_WAVE) myWaveBookmarkKey()?.let { prefs.edit().remove(it).apply() }
        savedHistory?.let { runCatching { JSONArray(it) }.getOrNull()?.let { rows ->
            waveHistory.restore((0 until rows.length()).map { rows.optString(it) })
        } }
        mutable.value = state.value.copy(wave = true, repeatMode = RepeatMode.OFF, shuffle = false, continueWave = false,
            origin = PlaybackOrigin(source, request.title, request))
        engine?.repeatMode = Player.REPEAT_MODE_OFF; engine?.shuffleModeEnabled = false
        if (prepared != null) {
            val first = prepared.tracks.single()
            waveAudio.retain(state.value.profileId, setOf(first.track.id))
            waveBatch = prepared
            waveItems[first.track.id] = first
            waveHistory.remember(first.track.tasteTarget().key)
            feedback(first.track.id, WaveFeedback.RADIO_STARTED)
            preloadWaveArtwork(first.track)
            load(listOf(first.track), 0, 0, resume = true)
            fetchWave()
            return
        }
        load(emptyList(), 0, 0)
        waveAdvance = true; waveResume = true
        fetchWave()
    }
    /** A source bookmark uses the same bounded checkpoint as process restoration;
     * it never borrows Offline's position, ordering or durable Stop marker. */
    private fun restoreMyWaveBookmark(request: WaveRequest): Boolean {
        val profile = state.value.profileId
        if (waveApi == null || !remoteEnabled(profile)) return false
        val account = online?.accounts?.state?.value?.takeIf { it.profileId == profile }?.account?.id ?: return false
        val key = myWaveBookmarkKey(profile, account) ?: return false
        val json = runCatching { JSONObject(prefs.getString(key, "")!!) }.getOrNull() ?: return false
        val selection = json.optJSONObject("waveSelection")?.let { runCatching { it.readWaveRequest() }.getOrNull() } ?: return false
        val ids = json.optJSONArray("ids") ?: return false
        val current = json.optString("current")
        if (json.optString("waveAccount") != account || !json.optBoolean("wave") ||
            json.optJSONObject("origin")?.optString("source") != PlaybackSource.MY_WAVE.name ||
            selection.station != request.station || selection.settings.toSet() != request.settings.toSet() ||
            current.isBlank() || (0 until ids.length()).none { ids.optString(it) == current }) return false
        cancelWave(discardAudio = false)
        followLibrary = false; referenceOrder = null; activeOfflineOwner = null
        mutable.value = state.value.copy(origin = PlaybackOrigin(PlaybackSource.MY_WAVE, request.title, request))
        finishReferenceRestore(profile, json, emptyMap())
        playSession()
        return true
    }
    private fun heardWaveHistory(): List<String> {
        val upcoming = logicalQueue.drop(state.value.index + 1).mapTo(hashSetOf()) { it.tasteTarget().key }
        return waveHistory.seen.filterNot { it in upcoming }
    }
    override fun playOffline() = playOfflineLikes()
    internal fun playOfflineLikes() = command(playing = true, requestedSource = PlaybackSource.OFFLINE) {
        startDiskWork {
            val profile = state.value.profileId
            restoreOfflineQueue(profile, resume = true)
        }
    }

    private fun offlineKey(owner: OfflineOwner) = "${owner.profileId}:${owner.accountId}"
    /** Only local metadata is awaited. Actual selected audio still passes OfflineStore.audio checks. */
    private suspend fun restoreOfflineQueue(profile: String, resume: Boolean, current: JSONObject? = null,
        reserve: Boolean = false, canCommit: () -> Boolean = { true }): Boolean {
        val cache = offline
        if (cache == null || reserve && !cache.state.value.enabled) {
            if (!reserve) selectEmptyOfflineQueue(profile)
            return false
        }
        // Automatic reserve uses the ready snapshot. An account/cache still loading
        // must allow the local alternative (or another attempt) without holding commands.
        val cached = if (reserve) cache.tracks(profile).takeIf { cache.state.value.ready }.orEmpty() else cache.readyTracks(profile)
        val tracks = cached.filter { it.available && it.offline }
        if (state.value.profileId != profile || !canCommit()) return false
        val owner = cache.state.value.owner?.takeIf { it.profileId == profile }
        if (!cache.state.value.enabled || owner == null) {
            if (!reserve) selectEmptyOfflineQueue(profile)
            return false
        }
        if (reserve && tracks.isEmpty() || tracks.any { cache.cachedTrack(profile, it.id) == null }) return false
        val key = offlineKey(owner)
        val bookmark = runCatching { JSONObject(prefs.getString("offlineState:$key", "")!!) }.getOrNull()
        val saved = current?.takeIf { it.optString("offlineAccount", owner.accountId) == owner.accountId }
            ?: bookmark
        val ids = runCatching { JSONArray(prefs.getString("offlineOrder:$key", "[]")) }.getOrNull()
        val byId = tracks.associateBy(Track::id)
        val order = (0 until (ids?.length() ?: 0)).mapNotNull { byId[ids!!.optString(it)] }
        val retained = order.mapTo(hashSetOf(), Track::id)
        val queue = order + tracks.filterNot { it.id in retained }
        val selected = queue.firstOrNull { it.id == saved?.optString("current") } ?: queue.firstOrNull()
        val position = if (!reserve && selected?.id == saved?.optString("current")) saved?.optInt("position", 0) ?: 0 else 0
        val repeat = saved?.optString("repeat")?.takeIf(String::isNotBlank)
            ?: bookmark?.optString("repeat")?.takeIf(String::isNotBlank)
            ?: if (saved != null && saved === current) prefs.getString("repeat:$profile", "OFF") else "OFF"
        val shuffle = if (saved?.has("shuffle") == true) saved.optBoolean("shuffle")
            else bookmark?.optBoolean("shuffle") ?: (saved != null && saved === current && prefs.getBoolean("shuffle:$profile", false))
        ready = true // The selected cached source is independent of an unrelated local/USB scan.
        pendingSourceLaunch = null // The prepared source now owns the explicit Play request.
        cancelWave(); followLibrary = false; referenceOrder = null; activeOfflineOwner = owner
        mutable.value = state.value.copy(origin = PlaybackOrigin(PlaybackSource.OFFLINE), recommendations = false,
            continueWave = false).withRepeat(runCatching { RepeatMode.valueOf(repeat ?: "OFF") }.getOrDefault(RepeatMode.OFF))
            .withShuffle(shuffle)
        applyOrderingModes()
        if (library is IndexedLocalLibrary) {
            setReferences(queue.map(PlaybackReference::from), selected?.id, position, resume = resume, preserveCurrent = false)
        } else {
            load(queue, queue.indexOfFirst { it.id == selected?.id }.coerceAtLeast(0), position)
            if (selected != null) { engine?.prepare(); if (resume) engine?.play() }
        }
        return true
    }

    /** A headless media client can select Offline without an account or enabled cache.
     * Commit that explicit empty source instead of leaving a resumable unrelated queue. */
    private fun selectEmptyOfflineQueue(profile: String) {
        if (state.value.profileId != profile || state.value.pendingSource != PlaybackSource.OFFLINE) return
        pendingSourceLaunch = null
        cancelWave(); followLibrary = false; referenceOrder = null; activeOfflineOwner = null
        mutable.value = state.value.copy(origin = PlaybackOrigin(PlaybackSource.OFFLINE), recommendations = false,
            continueWave = false).withRepeat(RepeatMode.OFF).withShuffle(false)
        launchState.write(profile, PlaybackOutput.MUSIC, false, stopped = true)
        ready = true
        load(emptyList(), 0, 0)
    }

    private fun saveOfflineBookmark() {
        val state = state.value
        val owner = activeOfflineOwner ?: return
        if (state.origin.source != PlaybackSource.OFFLINE || owner.profileId != state.profileId ||
            offline?.state?.value?.owner != owner || state.current == null) return
        val key = offlineKey(owner)
        val editor = prefs.edit().putString("offlineState:$key", JSONObject().put("current", state.current?.id)
            .put("position", state.positionSeconds).put("repeat", state.repeatMode.name).put("shuffle", state.shuffle)
            .put("playing", launchState.read(state.profileId).playing).toString())
        val order = referenceOrder ?: logicalQueue
        val revision = referenceOrder?.revision ?: 0L
        if (persistedOfflineOwner != owner || persistedOfflineOrder !== order || persistedOfflineRevision != revision) {
            editor.putString("offlineOrder:$key", JSONArray(referenceOrder?.references?.map(PlaybackReference::id)
                ?: logicalQueue.map(Track::id)).toString())
            persistedOfflineOwner = owner; persistedOfflineOrder = order; persistedOfflineRevision = revision
        }
        editor.apply()
    }
    override fun playRecommendedQueue(trackIds: List<String>, startId: String?, origin: PlaybackOrigin) = diskCommand(playing = true) {
        if (!playResolvedQueue(trackIds, startId, origin)) return@diskCommand
        mutable.value = state.value.copy(recommendations = true)
        filterWave(); checkpoint()
    }
    override fun retryWave() = command {
        if (!state.value.wave) return@command
        waveRecovery.reset(); failedWaveTracks = 0
        fetchWave()
    }
    override fun retryPlayback() {
        val saved = launchState.read(state.value.profileId)
        if (saved.output != PlaybackOutput.MUSIC || !saved.playing || saved.stopped || engineBorrowed) return
        // The launch path rechecks both revision and durable intent after every async boundary.
        resumeOnLaunch(launchRevision)
    }
    internal fun sessionPlay() = command(playing = true, intentReason = SessionStateReason.CONTROLLER, keepWaveFallback = true) { playSession() }
    /** Observe a facade request before it changes durable intent; never changes playback itself. */
    internal fun recordControllerCommand(command: SessionTransportCommand, origin: SessionCommandOrigin, packageName: String?) {
        recordSessionRequest(DiagnosticOperation.SESSION_COMMAND, origin, packageName, command = command)
    }
    internal fun recordMediaButton(button: SessionMediaButton, keyCode: Int, action: SessionKeyAction, repeat: Int,
        eventTime: Long, downTime: Long, origin: SessionCommandOrigin, packageName: String?) {
        recordSessionRequest(DiagnosticOperation.SESSION_MEDIA_BUTTON, origin, packageName,
            button = button, keyCode = keyCode, action = action, repeat = repeat, eventTime = eventTime, downTime = downTime)
    }
    private fun recordSessionRequest(operation: DiagnosticOperation, origin: SessionCommandOrigin, packageName: String?,
        command: SessionTransportCommand? = null, button: SessionMediaButton? = null, keyCode: Int? = null,
        action: SessionKeyAction? = null, repeat: Int? = null, eventTime: Long? = null, downTime: Long? = null) {
        val saved = launchState.read(state.value.profileId)
        val music = saved.output == PlaybackOutput.MUSIC
        val player = engine
        diagnostic(OperationDiagnostic(operation,
            intent = if (!music) null else when {
                saved.playing -> SessionIntent.PLAY; saved.stopped -> SessionIntent.STOP; else -> SessionIntent.PAUSE
            }, positionSeconds = if (music) state.value.positionSeconds else null, engineState = player?.playbackState,
            transportCommand = command, controllerOrigin = origin, controllerPackage = packageName,
            elapsedRealtimeMillis = android.os.SystemClock.elapsedRealtime(),
            mediaButton = button, keyCode = keyCode, keyAction = action, keyRepeat = repeat,
            keyEventMillis = eventTime, keyDownMillis = downTime, playWhenReady = player?.playWhenReady,
            isPlaying = player?.isPlaying, suppressionReason = player?.playbackSuppressionReason))
    }
    private fun playSession() {
        mutable.value = state.value.copy(error = null)
        state.value.origin.book?.let { resumeBook(it); return }
        waveRecovery.reset(); failedWaveTracks = 0
        waveResume = true
        if (state.value.wave && state.value.current == null && state.value.origin.source == PlaybackSource.MY_WAVE &&
            waveSettings?.state?.value?.let { it.profileId == state.value.profileId && it.signedIn } == true) {
            val request = waveSettings!!.request(state.value.profileId)
            activeWaveRequest = request
            mutable.value = state.value.copy(origin = PlaybackOrigin(PlaybackSource.MY_WAVE, request.title, request))
        }
        val player = engine
        if (state.value.wave && player?.playbackState == Player.STATE_ENDED) {
            automaticWaveAdvance = false
            if (player.hasNextMediaItem()) {
                waveAdvance = false; player.seekToNextMediaItem(); player.prepare(); player.play(); return
            }
            waveAdvance = true
        }
        if (state.value.wave && (waveAdvance || state.value.current == null)) {
            waveAdvance = true
            if (!state.value.waveLoading) fetchWave()
            publish()
        }
        else if (waitingId != null) engine?.play()
        else if (!restoreEmptyEngine(resume = true)) {
            if (player?.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player?.prepare(); player?.play()
        }
    }
    internal fun sessionPause() {
        // Media3's default onTaskRemoved calls setPlayWhenReady(false) as service cleanup,
        // including for a silent metadata-only engine. It is not a new user Pause.
        if (removingServiceTask) {
            supersedeLaunchResume()
            freezeWaveSelection(); engine?.pause(); publish(); checkpoint()
            recordSession(DiagnosticOperation.SESSION_RELEASE, SessionStateReason.SERVICE_TASK_REMOVED)
        } else pauseSession(SessionStateReason.CONTROLLER)
    }
    private fun pauseSession(reason: SessionStateReason) = command(playing = false, intentReason = reason) {
        waveResume = false; engine?.pause(); publish(); checkpoint()
        if (state.value.wave && state.value.current != null) {
            launchPreparePaused = true
            prepareLaunchPause()
        }
    }
    internal fun onServiceTaskRemoved(remove: () -> Unit) {
        val previous = removingServiceTask
        removingServiceTask = true
        try { remove() } finally { removingServiceTask = previous }
    }

    /** A cleared service engine is not an erased logical selection or a new Stop. */
    private fun restoreEmptyEngine(resume: Boolean): Boolean {
        val player = engine ?: return false
        val current = state.value.current ?: return false
        if (waitingId != null || player.mediaItemCount != 0 || !current.available) return false
        val position = state.value.positionSeconds
        when {
            referenceOrder != null -> startDiskWork { refreshReferenceWindow(current.id, position, resume, preserveCurrent = false) }
            followLibrary && indexedOrder != null && usesBoundedLocalWindow() ->
                loadIndexedSelection(current.id, position, resume, preserveCurrent = false)
            else -> load(logicalQueue, state.value.index, position, resume)
        }
        return true
    }
    internal fun sessionRepeatMode(mode: Int) = setRepeatMode(mode.toRepeatMode())
    internal fun sessionRepeatMode(): Int = state.value.repeatMode.toPlayerMode()
    internal fun sessionShuffle(): Boolean = state.value.shuffle
    internal fun addModeListener(listener: () -> Unit) { modeListeners += listener }
    internal fun radioCommandsChanged() { if (engineBorrowed) modeListeners.toList().forEach { it() } }
    internal fun removeModeListener(listener: () -> Unit) { modeListeners -= listener }

    private fun applyOrderingModes() {
        val player = engine ?: return
        if (referenceOrder != null || followLibrary && indexedOrder != null) {
            // ALL follows the catalog boundary rather than looping this small engine window.
            player.repeatMode = if (state.value.repeatMode == RepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            player.shuffleModeEnabled = false
        } else {
            player.repeatMode = if (state.value.shuffle) Player.REPEAT_MODE_ALL else state.value.repeatMode.toPlayerMode()
            player.shuffleModeEnabled = state.value.shuffle
        }
        if (notifiedRepeat != state.value.repeatMode || notifiedShuffle != state.value.shuffle) {
            notifiedRepeat = state.value.repeatMode; notifiedShuffle = state.value.shuffle
            modeListeners.toList().forEach { it() }
        }
    }

    private fun maintainIndexedOrder() {
        val player = engine ?: return
        if (state.value.waveReserveActive && player.playbackState == Player.STATE_ENDED) completedListItem = null
        if (!state.value.continueWave || state.value.wave || completedListItem?.first != state.value.profileId ||
            completedListItem?.second != player.currentMediaItem?.mediaId) completedListItem = null
        if (waitingForCatalogPage(1) && player.playbackState == Player.STATE_ENDED) return
        if (ready && !restoring && !updating && !state.value.wave && state.value.continueWave &&
            !state.value.canSkipNext && (player.playbackState == Player.STATE_ENDED && player.playWhenReady || completedListItem != null)) {
            completedListItem = null
            diagnostic(OperationDiagnostic(DiagnosticOperation.LIST_CONTINUATION, accepted = state.value.index + 1,
                returned = state.value.queueCount))
            state.value.origin.wave?.let { startWave(it, PlaybackSource.OBJECT_WAVE) }
            return
        }
        if (referenceOrder != null) {
            if (ready && !restoring && !updating && player.playbackState == Player.STATE_ENDED &&
                player.playWhenReady && (state.value.repeatMode == RepeatMode.ALL || state.value.shuffle))
                startDiskWork { skipReference(1, resume = true) }
            return
        }
        if (!ready || restoring || updating || indexedOrder == null || !followLibrary || indexedWindowJob?.isActive == true) return
        if (player.playbackState == Player.STATE_ENDED && player.playWhenReady &&
            (state.value.repeatMode == RepeatMode.ALL || state.value.shuffle))
            loadIndexedSelection(player.currentMediaItem?.mediaId, 0, resume = true, direction = 1)
    }
    /** Pause freezes selection too: late automatic recovery must not checkpoint the next track at zero. */
    private fun freezeWaveSelection() {
        waveResume = false
        waveTrackErrorJob?.cancel(); waveTrackErrorJob = null
        if (automaticWaveAdvance) waveAdvance = false
        automaticWaveAdvance = false
    }

    private fun musicWantsPlay(profile: String = state.value.profileId): Boolean =
        launchState.read(profile).let { it.output == PlaybackOutput.MUSIC && it.playing && !it.stopped }

    private fun waveReserveKey(origin: PlaybackOrigin): String? = when (origin.source) {
        PlaybackSource.OFFLINE -> "offline"
        PlaybackSource.LIST, PlaybackSource.LOCAL_FAVORITES -> origin.localList?.key
        else -> null
    }

    private fun reserveAccount(profile: String): String? =
        online?.accounts?.state?.value?.takeIf { it.profileId == profile }?.account?.id

    private fun saveWaveReserve(profile: String, account: String) {
        val source = waveReserveKey(state.value.origin) ?: return
        prefs.edit().putString("waveReserve:$profile", JSONObject().put("source", source).put("account", account).toString()).apply()
        mutable.value = state.value.copy(waveReserveActive = true)
        checkpoint()
    }

    private fun restoredReserveAccount(profile: String, origin: PlaybackOrigin): String? {
        val source = waveReserveKey(origin) ?: return null
        return runCatching {
            val record = JSONObject(prefs.getString("waveReserve:$profile", null) ?: return null)
            record.optString("account").takeIf { it.isNotBlank() && record.optString("source") == source }
        }.getOrNull()
    }

    private fun cancelWaveFallbackWork() {
        waveFallbackRevision++
        waveFallbackJob?.cancel(); waveFallbackJob = null
        preparedWaveReturn?.let { pending ->
            pending.ownedAudioUri?.let { waveAudio.discard(state.value.profileId, pending.batch.tracks.single().track.id, it) }
        }
        preparedWaveReturn = null
        if (waveReturnArmed) {
            waveReturnArmed = false
            engine?.setPauseAtEndOfMediaItems(false)
        }
    }

    private fun cancelWaveFallback() {
        cancelWaveFallbackWork()
        val current = state.value
        if (current.waveReserveActive || prefs.contains("waveReserve:${current.profileId}")) {
            prefs.edit().remove("waveReserve:${current.profileId}").apply()
            mutable.value = current.copy(waveReserveActive = false)
        }
        reserveRetryAt = 0L
        waveReturnAttempts = 0
    }

    private fun maintainWaveFallback() {
        val player = engine ?: return
        val current = state.value
        val profile = current.profileId
        val options = waveFallback.options(profile)
        val now = android.os.SystemClock.elapsedRealtime()
        val onlineNow = networkAvailable()
        if (reserveNetwork != onlineNow) {
            if (reserveNetwork == false && onlineNow && current.wave && current.origin.source == PlaybackSource.MY_WAVE) {
                // Restart only the interrupted fetch. Keep the current item, prepared audio and Yandex cursor.
                cancelWaveFetch()
                if (waveRecovery.failure == MusicFailure.NETWORK || current.waveIssue == MusicFailure.NETWORK.message()) {
                    waveRecovery.reset()
                    mutable.value = state.value.copy(waveIssue = null)
                }
                logicalQueue.forEach(::preloadWaveArtwork)
            }
            reserveNetwork = onlineNow
            reserveNetworkSince = now
            reserveRetryAt = 0L
            waveReturnAttempts = 0
            cancelWaveFallbackWork()
        }
        if (!options.enabled) {
            if (current.waveReserveActive) {
                cancelWaveFallback()
                if (player.playbackState == Player.STATE_ENDED) writeMusicIntent(false, reason = SessionStateReason.LIST_ENDED)
            }
            if (current.origin.source == PlaybackSource.MY_WAVE && current.waveIssue == MusicFailure.NETWORK.message())
                mutable.value = state.value.copy(waveIssue = null)
            return
        }
        val account = reserveAccount(profile)
        val phase = online?.accounts?.state?.value?.takeIf { it.profileId == profile }?.phase
        val signedOut = phase == AuthPhase.SIGNED_OUT || phase == AuthPhase.GUEST || phase == AuthPhase.UNCONFIGURED
        if (current.waveReserveActive && (signedOut || account != null && account != restoredReserveAccount(profile, current.origin))) {
            cancelWaveFallback()
            return
        }
        if (!options.automaticReturn && (waveFallbackJob?.isActive == true || waveReturnArmed || preparedWaveReturn != null))
            cancelWaveFallbackWork()
        if (account == null || !musicWantsPlay(profile) || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
            current.pendingSource != null || waveFallbackJob?.isActive == true || now < reserveRetryAt) return
        if (current.origin.source == PlaybackSource.MY_WAVE && current.current != null &&
            player.playbackState == Player.STATE_ENDED && (player.playWhenReady || waveAdvance && waveResume) &&
            !onlineNow && now - reserveNetworkSince >= 5_000) {
            startWaveReserve(profile, account, options, player)
        } else if (current.waveReserveActive && options.automaticReturn && onlineNow && now - reserveNetworkSince >= 5_000 &&
            waveReturnAttempts < 3 && player.playWhenReady && (player.isPlaying || player.playbackState == Player.STATE_ENDED)) {
            if (preparedWaveReturn == null) prepareWaveReturn(profile, account)
            else armWaveReturn(player)
        }
    }

    private fun startWaveReserve(profile: String, account: String, options: WaveFallbackOptions, player: ExoPlayer) {
        val revision = waveFallbackRevision
        fun valid() = revision == waveFallbackRevision && engine === player && !engineBorrowed &&
            state.value.profileId == profile && state.value.origin.source == PlaybackSource.MY_WAVE &&
            reserveAccount(profile) == account && waveFallback.options(profile) == options && !networkAvailable() &&
            musicWantsPlay(profile) && player.playbackState == Player.STATE_ENDED
        reserveRetryAt = android.os.SystemClock.elapsedRealtime() + 10_000
        // The prepared audio is exhausted. A stalled request for the remote tail
        // no longer owns the UI, and can be started afresh on reconnect.
        cancelWaveFetch()
        // Keep local selection and manual commands serialised through the existing disk gate.
        startDiskWork {
            val useOffline = options.source != WaveReserveSource.LOCAL &&
                restoreOfflineQueue(profile, resume = true, reserve = true, canCommit = ::valid)
            val useLocal = !useOffline && options.source != WaveReserveSource.OFFLINE && valid() && playLocalReserve(profile, ::valid)
            if ((useOffline || useLocal) && revision == waveFallbackRevision && state.value.profileId == profile) {
                saveWaveReserve(profile, account)
                supersedeLaunchResume()
            } else if (valid() && state.value.waveIssue == null) {
                mutable.value = state.value.copy(waveIssue = MusicFailure.NETWORK.message())
            }
        }
    }

    private suspend fun playLocalReserve(profile: String, canCommit: () -> Boolean): Boolean {
        val lists = collections()?.takeIf { it.ready }?.profile(profile)
        val target = localBookmarks.history(profile).recent.firstOrNull { it != LocalListTarget.favorites || !lists?.favorites.isNullOrEmpty() }
            ?: LocalListTarget.favorites.takeIf { !lists?.favorites.isNullOrEmpty() } ?: return false
        val refs = when {
            target == LocalListTarget.favorites -> lists?.favorites?.map(::PlaybackReference).orEmpty()
            target.playlistId != null -> lists?.playlists?.find { it.id == target.playlistId }?.tracks?.map(::PlaybackReference).orEmpty()
            else -> withContext(Dispatchers.IO) { localBookmarks.references(profile, target) }
        }
        if (refs.isEmpty()) return false
        val point = localBookmarks.position(profile, target)?.copy(seconds = 0)
        return playResolvedQueue(refs.map(PlaybackReference::id), point?.trackId, target.origin(), point, refs,
            reserve = true, canCommit = canCommit)
    }

    private fun waveReturnAllowed(profile: String, account: String): Boolean {
        val current = state.value
        val options = waveFallback.options(profile)
        return current.profileId == profile && current.waveReserveActive && !engineBorrowed && musicWantsPlay(profile) &&
            options.enabled && options.automaticReturn && networkAvailable() && reserveAccount(profile) == account &&
            restoredReserveAccount(profile, current.origin) == account
    }

    private fun prepareWaveReturn(profile: String, account: String) {
        val api = waveApi ?: return
        val music = online ?: return
        val request = waveSettings?.request(profile) ?: WaveRequest()
        val quality = streamQuality()
        val revision = waveFallbackRevision
        fun valid() = revision == waveFallbackRevision && waveReturnAllowed(profile, account) &&
            request == (waveSettings?.request(profile) ?: WaveRequest()) && streamQuality() == quality
        val history = WaveHistory().apply {
            runCatching { JSONArray(prefs.getString(myWaveHistoryKey(), "[]")!!) }.getOrNull()?.let { rows ->
                restore((0 until rows.length()).map { rows.optString(it) })
            }
        }
        waveReturnAttempts++
        waveFallbackJob = scope.launch {
            var downloaded: Pair<String, String>? = null
            try {
                val batch = withTimeoutOrNull(30_000) {
                    taste?.requireRecommendationFilters(profile)
                    val next = WaveLoader(api, diagnostic).load(profile, null, history.personalWaveExclusions(emptySet()), request) {
                        taste?.state?.value?.allows(it) != false
                    }
                    val track = next.tracks.single().track
                    preloadWaveArtwork(track)
                    val uri = waveAudio.prepare(profile, track, valid = ::valid) { music.api.stream(profile, track.id, quality) }
                    downloaded = uri?.let { track.id to it }
                    next
                }
                if (batch != null && valid()) {
                    preparedWaveReturn = WaveReturn(batch, quality, downloaded?.second)
                    downloaded = null
                    engine?.let(::armWaveReturn)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (valid()) diagnostic(wavePreparationDiagnostic(error))
            } finally {
                downloaded?.let { (id, uri) -> waveAudio.discard(profile, id, uri) }
                if (revision == waveFallbackRevision) reserveRetryAt =
                    if (preparedWaveReturn == null) android.os.SystemClock.elapsedRealtime() + 10_000 else 0L
            }
        }
    }

    private fun armWaveReturn(player: ExoPlayer) {
        if (player.playbackState == Player.STATE_ENDED && player.playWhenReady) finishWaveReturn(player, atNaturalEnd = true)
        else if (player.isPlaying && !waveReturnArmed) {
            waveReturnArmed = true
            player.setPauseAtEndOfMediaItems(true)
        }
    }

    private fun finishWaveReturn(player: ExoPlayer, atNaturalEnd: Boolean) {
        val profile = state.value.profileId
        val account = reserveAccount(profile)
        val prepared = preparedWaveReturn
        val batch = prepared?.batch
        val request = waveSettings?.request(profile) ?: WaveRequest()
        val track = batch?.tracks?.singleOrNull()?.track
        val playable = account != null && batch != null && track != null && prepared.quality == streamQuality() && waveReturnAllowed(profile, account) &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && batch.request == request &&
            taste?.state?.value?.allows(track) != false && waveAudio.uri(profile, track.id) != null
        if (playable) {
            publish(); checkpoint()
            preparedWaveReturn = null // The new Wave now owns this completed file.
            cancelWaveFallback()
            startWave(request, PlaybackSource.MY_WAVE, prepared = batch)
        } else {
            cancelWaveFallbackWork()
            if (!atNaturalEnd && musicWantsPlay(profile)) player.play()
        }
    }
    private fun cancelWaveWork(discardAudio: Boolean = true) {
        launchPreparePaused = false
        completedListItem = null
        waveArtworkScope.coroutineContext.cancelChildren()
        waveGeneration++; waveJob?.cancel(); waveJob = null
        waveCurrentAudioJob?.cancel(); waveCurrentAudioJob = null; waveCurrentAudioId = null; waveCurrentAudioQuality = null
        waveTrackErrorJob?.cancel(); waveTrackErrorJob = null
        pendingWaveBatch = null; waveRecovery.reset()
        if (discardAudio) waveAudio.clear(state.value.profileId) else waveAudio.cancelPending()
        failedWaveTracks = 0; wavePausePending = false
        waveAdvance = false; automaticWaveAdvance = false; waveResume = false; waveStarted = null
        mutable.value = state.value.copy(waveLoading = false, waveIssue = null)
    }

    private fun cancelWaveFetch() {
        if (waveJob?.isActive == true) waveGeneration++
        waveJob?.cancel(); waveJob = null
        if (state.value.waveLoading) mutable.value = state.value.copy(waveLoading = false)
    }
    private fun cancelWave(discardAudio: Boolean = false, keepLocalList: Boolean = false) {
        // A source change suspends a wave; it is not the user's explicit Stop.
        // Snapshot before the new list replaces queue:profile or lends its engine.
        if (state.value.wave && !engineBorrowed) { publish(); checkpoint() }
        if (state.value.origin.book != null) {
            saveBookPosition(leaving = true)
            bookListening.flush()
            audibleChapter = null
            lastAudible = null
            val profile = state.value.profileId
            mutable.value = state.value.withRepeat(runCatching {
                RepeatMode.valueOf(prefs.getString("repeat:$profile", "OFF")!!)
            }.getOrDefault(RepeatMode.OFF)).withShuffle(prefs.getBoolean("shuffle:$profile", false))
        }
        cancelWaveWork(discardAudio)
        waveBatch = null; waveItems.clear(); waveHistory.clear()
        activeWaveRequest = WaveRequest()
        waveAccountId = null
        val origin = state.value.origin.takeIf { keepLocalList && it.localList != null } ?: PlaybackOrigin()
        mutable.value = state.value.copy(wave = false, recommendations = false, origin = origin, continueWave = false)
    }
    private fun feedback(id: String?, type: WaveFeedback, seconds: Int = 0) {
        val api = waveApi ?: return
        val item = waveItems[id] ?: return
        val profile = state.value.profileId
        if (item.batchId.isBlank()) { waveFeedbackResult(false); return }
        scope.launch {
            try { api.feedback(profile, item, type, seconds); waveFeedbackResult(true) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { waveFeedbackResult(false) /* Feedback must not stop audio. */ }
        }
    }
    private fun maintainWave() {
        if (engineBorrowed) return
        val player = engine ?: return
        if (!state.value.wave || updating || restoring || !ready || !remoteEnabled(state.value.profileId)) return
        if (waveTrackErrorJob?.isActive == true) return
        if (player.isPlaying && player.currentMediaItem?.mediaId != waveStarted) {
            waveStarted = player.currentMediaItem?.mediaId; feedback(waveStarted, WaveFeedback.STARTED)
        }
        if (player.isPlaying && player.currentPosition >= 1_000) failedWaveTracks = 0
        if (player.playbackState == Player.STATE_ENDED && player.playWhenReady && !waveAdvance) {
            feedback(waveStarted, WaveFeedback.FINISHED, state.value.positionSeconds); waveStarted = null
            waveAdvance = true; automaticWaveAdvance = true; waveResume = true
            // Background prefetch failure must not consume the end-of-track recovery budget.
            if (state.value.waveIssue != null && waveRecovery.retryAtMillis == null && !waveRecovery.fatal) {
                waveRecovery.reset()
                mutable.value = state.value.copy(waveIssue = null)
            }
        }
        val retained = WaveQueueWindow.retain(logicalQueue, state.value.current?.id)
        if (retained != logicalQueue) syncQueue(retained)
        waveAudio.retain(state.value.profileId, logicalQueue.mapTo(hashSetOf(), Track::id) + pendingWaveBatch?.tracks.orEmpty().map { it.track.id })
        if (waveCurrentAudioId != null && logicalQueue.none { it.id == waveCurrentAudioId }) {
            waveCurrentAudioJob?.cancel(); waveCurrentAudioJob = null; waveCurrentAudioId = null
        }
        if (state.value.waveLoading || state.value.origin.source == PlaybackSource.MY_WAVE &&
            waveFallback.options(state.value.profileId).enabled && !networkAvailable()) return
        val needed = waveAdvance && waveResume || player.isPlaying &&
            (WaveQueueWindow.needsMore(logicalQueue, state.value.current?.id) || !player.hasNextMediaItem() ||
                state.value.current?.id?.let { waveAudio.uri(state.value.profileId, it) == null } == true ||
                logicalQueue.drop(state.value.index + 1).any { waveAudio.uri(state.value.profileId, it.id) == null })
        if (needed && (state.value.waveIssue == null || waveRecovery.due(android.os.SystemClock.elapsedRealtime()))) fetchWave()
    }
    private fun pauseForWaveWait(player: ExoPlayer) {
        if (player.playWhenReady) wavePausePending = true
        updating = true
        try { player.pause() } finally { updating = false }
    }
    private fun recoverWaveTrack() {
        val player = engine ?: return
        val ticket = waveGeneration; val failed = player.currentMediaItem?.mediaId
        feedback(waveStarted, WaveFeedback.SKIP, state.value.positionSeconds); waveStarted = null
        waveAdvance = true; automaticWaveAdvance = true; waveResume = player.playWhenReady
        pauseForWaveWait(player)
        mutable.value = state.value.copy(error = null)
        waveTrackErrorJob?.cancel()
        waveTrackErrorJob = scope.launch {
            delay(300) // Same failed-track continuation boundary as 1.x, with cancellation/intent guards.
            if (ticket != waveGeneration || failed != player.currentMediaItem?.mediaId || !automaticWaveAdvance ||
                !launchState.read(state.value.profileId).playing) return@launch
            if (player.hasNextMediaItem()) {
                val resume = waveResume
                waveAdvance = false; automaticWaveAdvance = false; player.seekToNextMediaItem(); player.prepare()
                if (resume) player.play()
            } else if (!state.value.waveLoading) fetchWave()
        }
    }
    private fun fetchWave() {
        val api = waveApi ?: return
        if (!state.value.wave || state.value.waveLoading) return
        val ticket = waveGeneration; val profile = state.value.profileId
        val account = online?.accounts?.state?.value?.account?.id
        fun valid() = ticket == waveGeneration && profile == state.value.profileId && state.value.wave && !engineBorrowed &&
            remoteEnabled(profile) && account == online?.accounts?.state?.value?.account?.id
        waveRecovery.consume()
        mutable.value = state.value.copy(waveLoading = true, waveIssue = null)
        waveJob = scope.launch {
            try {
                taste?.requireRecommendationFilters(profile)
                cacheCurrentWaveAudio(profile, ticket, account)
                var rejected = 0
                while (valid()) {
                    val retained = WaveQueueWindow.retain(logicalQueue, state.value.current?.id)
                    if (retained != logicalQueue) syncQueue(retained)
                    // Stop/recreation may retain metadata whose temporary audio no longer exists.
                    // Prepare that immediate successor before asking the server for any new tail.
                    val queued = logicalQueue.drop(state.value.index + 1).firstOrNull { waveAudio.uri(profile, it.id) == null }
                        ?: logicalQueue.take(state.value.index).takeIf {
                            logicalQueue.size >= WaveQueueWindow.MAX_ITEMS && !waveAdvance && pendingWaveBatch == null
                        }?.firstOrNull { waveAudio.uri(profile, it.id) == null }
                    if (queued == null && logicalQueue.size >= WaveQueueWindow.MAX_ITEMS && !waveAdvance) break
                    // The current stream starts without this worker. Only current and next may
                    // download together; further tail audio waits for those priority downloads.
                    if (logicalQueue.size - state.value.index >= 2 && queued?.id != logicalQueue.getOrNull(state.value.index + 1)?.id)
                        waveCurrentAudioJob?.join()
                    val candidate = if (queued != null) waveBatch?.copy(tracks = listOfNotNull(waveItems[queued.id]))
                        ?: throw MusicException(MusicFailure.NO_PROGRESS)
                    else pendingWaveBatch ?: run {
                        val excluded = if (state.value.origin.source == PlaybackSource.MY_WAVE)
                            waveHistory.personalWaveExclusions(logicalQueue.mapTo(hashSetOf()) { it.tasteTarget().key })
                        else waveHistory.seen
                        WaveLoader(api, diagnostic).load(profile, waveBatch, excluded, activeWaveRequest) {
                            taste?.state?.value?.allows(it) != false
                        }.also { pendingWaveBatch = it }
                    }
                    val item = candidate.tracks.single()
                    val quality = streamQuality()
                    try {
                        waveAudio.retain(profile, logicalQueue.mapTo(hashSetOf(), Track::id) + item.track.id)
                        preloadWaveArtwork(item.track)
                        if (state.value.current != null) waveAudio.prepare(profile, item.track,
                            valid = { valid() && quality == streamQuality() }) {
                            online!!.api.stream(profile, item.track.id, quality)
                        }
                        ensureActive()
                        if (!valid()) return@launch
                        if (taste?.state?.value?.allows(item.track) == false) throw MusicException(MusicFailure.UNAVAILABLE)
                    } catch (e: MusicException) {
                        if (e.failure != MusicFailure.UNAVAILABLE) throw e
                        // Reject only this candidate; keep the current audio and advance the cursor.
                        waveItems[item.track.id] = item
                        waveHistory.remember(item.track.tasteTarget().key, refreshRecency = queued == null)
                        if (queued == null) waveBatch = candidate
                        pendingWaveBatch = null
                        if (queued != null) syncQueue(logicalQueue.filterNot { it.id == item.track.id })
                        waveAudio.retain(profile, logicalQueue.mapTo(hashSetOf(), Track::id))
                        diagnostic(mediaFailureDiagnostic(DiagnosticOperation.AUDIO_PREPARE, e))
                        if (++rejected >= 4) throw e
                        continue
                    }
                    val first = waveBatch == null
                    if (queued == null) waveBatch = candidate
                    pendingWaveBatch = null
                    waveItems[item.track.id] = item
                    waveHistory.remember(item.track.tasteTarget().key, refreshRecency = queued == null)
                    if (first) feedback(item.track.id, WaveFeedback.RADIO_STARTED)
                    val before = state.value.current?.id
                    val next = (WaveQueueWindow.retain(logicalQueue, before) + item.track).distinctBy(Track::id)
                        .take(WaveQueueWindow.MAX_ITEMS)
                    syncQueue(next)
                    if (automaticWaveAdvance && !launchState.read(profile).playing) freezeWaveSelection()
                    if (waveAdvance) {
                        val resume = waveResume
                        val target = if (before == null) 0 else next.indexOfFirst { it.id == before } + 1
                        waveAdvance = false; automaticWaveAdvance = false
                        load(next, target.coerceAtMost(next.lastIndex), 0)
                        engine?.prepare(); if (resume) engine?.play()
                    }
                    cacheCurrentWaveAudio(profile, ticket, account)
                    rejected = 0
                    while (waveItems.size > 4000) waveItems.remove(waveItems.keys.first())
                    waveRecovery.reset()
                    checkpoint()
                }
                mutable.value = state.value.copy(waveLoading = false, waveIssue = null)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (ticket == waveGeneration) {
                    val failureDiagnostic = if (e is MusicException && e.failure == MusicFailure.NO_PROGRESS)
                        OperationDiagnostic(DiagnosticOperation.WAVE_DRAIN, DiagnosticCategory.NO_PROGRESS)
                    else wavePreparationDiagnostic(e)
                    diagnostic(failureDiagnostic)
                    launchSourceFailed(failureDiagnostic.category)
                    val failure = if (isWaveStorageFailure(e)) MusicFailure.STORAGE else
                        (e as? MusicException)?.failure ?: if (e is java.io.IOException) MusicFailure.NETWORK else MusicFailure.RESPONSE
                    val retry = waveRecovery.failed(android.os.SystemClock.elapsedRealtime(), failure)
                    mutable.value = state.value.copy(waveLoading = false,
                        waveIssue = "Моя волна: " + failure.message() + if (retry) " Повторим автоматически (${waveRecovery.attempts}/3)." else "")
                }
            } finally {
                // A changed quality/taste can cancel just this candidate without cancelling
                // the playing wave. The next maintenance pass retries its retained metadata.
                if (ticket == waveGeneration) mutable.value = state.value.copy(waveLoading = false)
            }
        }
    }
    private fun preloadWaveArtwork(track: Track) {
        if (track.artworkUri == null || !networkAvailable()) return
        waveArtworkScope.launch {
            try { waveArtwork(track) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Artwork remains optional for a playable track. */ }
        }
    }
    private fun cacheCurrentWaveAudio(profile: String, ticket: Long, account: String?) {
        val current = state.value.current ?: return
        if (waveAudio.uri(profile, current.id) != null || waveCurrentAudioId == current.id &&
            waveCurrentAudioQuality == streamQuality() && waveCurrentAudioJob?.isActive == true) return
        waveCurrentAudioJob?.cancel()
        waveCurrentAudioId = current.id
        val quality = streamQuality()
        waveCurrentAudioQuality = quality
        waveCurrentAudioJob = scope.launch {
            try {
                waveAudio.prepare(profile, current, valid = { ticket == waveGeneration && profile == state.value.profileId &&
                    state.value.wave && !engineBorrowed && remoteEnabled(profile) && account == online?.accounts?.state?.value?.account?.id
                }) { online!!.api.stream(profile, current.id, quality) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (ticket == waveGeneration) diagnostic(wavePreparationDiagnostic(e)) }
        }
    }
    private fun isWaveStorageFailure(error: Exception) = generateSequence<Throwable>(error) { it.cause }
        .take(20).any { it is WaveAudioStorageException || it is MusicException && it.failure == MusicFailure.STORAGE }
    private fun wavePreparationDiagnostic(error: Exception) = if (isWaveStorageFailure(error))
        OperationDiagnostic(DiagnosticOperation.AUDIO_PREPARE, DiagnosticCategory.STORAGE)
        else mediaFailureDiagnostic(DiagnosticOperation.AUDIO_PREPARE, error)
    private fun filterWave(explicitBlock: TasteTarget? = null) {
        if (engineBorrowed) return
        val preferences = taste?.state?.value ?: return
        if (!ready || restoring || !(state.value.wave || state.value.recommendations) || preferences.profileId != state.value.profileId || !preferences.signedIn) return
        // Background refresh must not rewrite a paused selection/window. A new explicit dislike may.
        if (explicitBlock == null && engine?.playWhenReady != true && !(waveAdvance && waveResume)) return
        fun explicitlyBlocks(track: Track) = when (explicitBlock?.kind) {
            TasteKind.TRACK -> track.tasteTarget().key == explicitBlock.key
            TasteKind.ARTIST -> track.artists.any { it.id == explicitBlock.key }
            else -> false
        }
        val selected = state.value.current?.id
        fun allows(track: Track) = !explicitlyBlocks(track) && (track.id == selected || preferences.allows(track))
        referenceOrder?.let { order ->
            val next = order.references.filter { allows(if (it.saved.source == Source.YANDEX) it.remoteTrack(true) else it.saved.resolve(emptyMap())) }
            if (next == order.references) return
            val before = state.value
            val blocked = before.current?.let(::explicitlyBlocks) == true
            val successor = order.references.drop(before.index + 1).firstOrNull { it in next }
            startDiskWork { setReferences(next, if (blocked) successor?.id else before.current?.id,
                if (blocked) 0 else before.positionSeconds, before.playing && (!blocked || successor != null), preserveCurrent = !blocked) }
            return
        }
        val next = logicalQueue.filter(::allows)
        if (next == logicalQueue) return
        val blockedCurrent = state.value.current?.let(::explicitlyBlocks) == true
        val successor = logicalQueue.drop(state.value.index + 1).firstOrNull(::allows)
        val resume = engine?.playWhenReady == true || waveAdvance && waveResume
        if (blockedCurrent) { feedback(state.value.current?.id, WaveFeedback.DISLIKE); waveStarted = null }
        syncQueue(next)
        if (blockedCurrent) {
            if (successor != null) { load(next, next.indexOf(successor), 0); engine?.prepare(); if (resume) engine?.play() }
            else if (state.value.wave) { waveAdvance = true; waveResume = resume; fetchWave() }
        }
    }

    private fun defaultQueue(profile: String): List<Track> {
        val source = prefs.getString("source:$profile", null)
        val tracks = library.tracks(profile)
        return if (source == null) tracks else tracks.filter { it.source.name == source }
    }

    // Indexed commands use editableReferences(); this fallback serves in-memory libraries.
    private fun activeQueue(): List<Track> = if (followLibrary && library is IndexedLocalLibrary && usesBoundedLocalWindow())
        defaultQueue(state.value.profileId) else logicalQueue

    private fun PlaybackState.withQueueView(all: List<Track>, absoluteIndex: Int): PlaybackState {
        val indexed = library as? IndexedLocalLibrary
        if (followLibrary && indexed != null) {
            val from = (absoluteIndex - 4).coerceAtLeast(0)
            val until = (absoluteIndex + 25).coerceAtMost(all.size).coerceAtLeast(from)
            val source = prefs.getString("source:$profileId", null)?.let { runCatching { Source.valueOf(it) }.getOrNull() }
            return copy(queue = all.subList(from, until).toList(), index = absoluteIndex,
                queueOffset = from, queueTotal = all.size, currentTrack = all.getOrNull(absoluteIndex),
                automaticLocal = true, automaticSource = source, queueRevision = indexed.indexRevision,
                referenceQueue = false, explicitQueueIds = null)
        }
        return copy(queue = all, index = absoluteIndex, queueOffset = 0, queueTotal = null,
            currentTrack = null, automaticLocal = false, automaticSource = null, queueRevision = 0,
            referenceQueue = false, explicitQueueIds = null)
    }

    // Indexed automatic playback gives Media3 nearby items, independently of ordering modes.
    private fun usesBoundedLocalWindow() = followLibrary && (indexedOrder != null ||
        engine?.shuffleModeEnabled == false && engine?.repeatMode != Player.REPEAT_MODE_ALL)

    private fun playableQueue(queue: List<Track>, index: Int): List<Pair<Int, Track>> {
        if (!usesBoundedLocalWindow()) {
            var contiguous = true
            return queue.mapIndexedNotNull { i, track ->
                // Never let Media3 jump over a missing B to a ready C. Repair B before exposing C.
                if (state.value.wave && i > index)
                    contiguous = contiguous && track.available && waveAudio.uri(state.value.profileId, track.id) != null
                if (track.available && contiguous) i to track else null
            }
        }
        val previous = ArrayDeque<Pair<Int, Track>>()
        for (i in index - 1 downTo 0) if (queue[i].available) {
            previous.addFirst(i to queue[i]); if (previous.size == 4) break
        }
        val upcoming = ArrayList<Pair<Int, Track>>(25)
        for (i in index.coerceAtLeast(0) until queue.size) if (queue[i].available) {
            upcoming += i to queue[i]; if (upcoming.size == 25) break
        }
        return previous + upcoming
    }

    private fun refreshIndexedWindow(player: ExoPlayer) {
        val indexed = library as? IndexedLocalLibrary ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        val profile = state.value.profileId
        val source = prefs.getString("source:$profile", null)?.let { runCatching { Source.valueOf(it) }.getOrNull() }
        val revision = indexed.indexRevision
        indexedWindowJob?.cancel()
        indexedWindowJob = scope.launch {
            val window = indexedOrder!!.window(id, source, state.value.shuffle, state.value.repeatMode) ?: return@launch
            if (engine !== player || !ready || !usesBoundedLocalWindow() || state.value.profileId != profile ||
                indexed.indexRevision != revision || player.currentMediaItem?.mediaId != id ||
                prefs.getString("source:$profile", null) != source?.name || !window.current.available) return@launch
            val positions = window.visible.items.mapIndexed { offset, track ->
                track.id to window.visible.offset + offset
            }.toMap()
            val playable = window.media.map { (positions[it.id] ?: -1) to it }
            val before = state.value
            updating = true
            try {
                localMediaEntries = playable.associate { it.second.id to it }
                mutable.value = before.copy(queue = window.visible.items, index = window.index,
                    queueOffset = window.visible.offset, queueTotal = window.visible.total,
                    currentTrack = window.current, automaticLocal = true, automaticSource = source,
                    queueRevision = revision)
                syncPlayerItems(player, playable)
            } finally { updating = false }
            publish(); checkpoint()
        }
    }

    private fun syncPlayerItems(player: ExoPlayer, playable: List<Pair<Int, Track>>) {
        val keep = playable.mapTo(hashSetOf()) { it.second.id }
        for (i in player.mediaItemCount - 1 downTo 0) if (player.getMediaItemAt(i).mediaId !in keep) player.removeMediaItem(i)
        playable.forEachIndexed { index, (_, track) ->
            val from = (index until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == track.id }
            if (from == null) player.addMediaItem(index, track.mediaItem(state.value.profileId, state.value.origin.book))
            else {
                if (from != index) player.moveMediaItem(from, index)
                if (player.getMediaItemAt(index) != track.mediaItem(state.value.profileId, state.value.origin.book)) player.replaceMediaItem(index, track.mediaItem(state.value.profileId, state.value.origin.book))
            }
        }
    }

    /** Resolve an automatic local selection from the index, never a catalog snapshot.
     * Commands arriving during IO retain their order and run as soon as the selection is ready. */
    private fun loadIndexedSelection(id: String?, position: Int, resume: Boolean,
        fallbackFirst: Boolean = false, allowSourceChange: Boolean = false, direction: Int? = null,
        preserveCurrent: Boolean = false, rejectUnavailable: Boolean = false) {
        val indexed = library as? IndexedLocalLibrary ?: return
        referenceOrder = null
        val player = engine ?: return
        val profile = state.value.profileId
        val source = prefs.getString("source:$profile", null)?.let { runCatching { Source.valueOf(it) }.getOrNull() }
        val generation = ++indexedSelectionGeneration
        indexedWindowJob?.cancel()
        restoring = true
        indexedWindowJob = scope.launch {
            try {
                var selectedSource = source
                var window: LocalPlaybackWindow?
                var revision: Long
                var anchor = id
                var observedEngineId: String?
                do {
                    // An empty engine can still have a saved anchor. Retry only if the engine
                    // changed during IO, not merely because that saved ID is not loaded yet.
                    observedEngineId = player.currentMediaItem?.mediaId
                    if (preserveCurrent && waitingId == null) anchor = observedEngineId ?: id
                    selectedSource = source
                    revision = indexed.indexRevision
                    val selected = if (direction == null) anchor else indexedOrder!!.adjacent(anchor, direction, source,
                        state.value.shuffle, state.value.repeatMode)?.id
                    window = if (direction != null && selected == null) null else indexedOrder!!.window(selected, source,
                        state.value.shuffle, state.value.repeatMode)
                    if (window == null && id != null && allowSourceChange && direction == null) {
                        window = indexedOrder!!.window(id, null, state.value.shuffle, state.value.repeatMode)
                        if (window != null) selectedSource = null
                    }
                    if (window == null && fallbackFirst) window = indexedOrder!!.window(null, source, state.value.shuffle, state.value.repeatMode)
                } while (isActive && (indexed.indexRevision != revision || preserveCurrent && waitingId == null &&
                    player.currentMediaItem?.mediaId != observedEngineId))
                if (engine !== player || !ready || state.value.profileId != profile || !usesBoundedLocalWindow() ||
                    prefs.getString("source:$profile", null) != source?.name) return@launch
                if (window == null && id != null && !fallbackFirst) {
                    if (direction != null) { player.pause(); publish(); checkpoint() }
                    return@launch
                }
                if (rejectUnavailable && window?.current?.available != true) return@launch
                if (selectedSource != source) prefs.edit().remove("source:$profile").apply()
                val positions = window?.visible?.items?.mapIndexed { offset, track ->
                    track.id to window.visible.offset + offset
                }?.toMap().orEmpty()
                val playable = window?.media.orEmpty().map { (positions[it.id] ?: -1) to it }
                updating = true
                try {
                    logicalQueue = emptyList()
                    localMediaEntries = playable.associate { it.second.id to it }
                    waitingId = window?.current?.takeIf { !it.available }?.id
                    val current = window?.current
                    val seconds = if (current != null && current.id == id) position.coerceIn(0, current.durationSeconds) else 0
                    val preserve = preserveCurrent && current?.available == true && player.currentMediaItem?.mediaId == current.id
                    if (!preserve) player.pause()
                    mutable.value = state.value.copy(queue = window?.visible?.items.orEmpty(), index = window?.index ?: 0,
                        queueOffset = window?.visible?.offset ?: 0, queueTotal = window?.visible?.total ?: 0,
                        currentTrack = window?.current, automaticLocal = true, automaticSource = selectedSource,
                        queueRevision = revision, positionSeconds = seconds, playing = false, connected = true, error = null,
                        referenceQueue = false, explicitQueueIds = null)
                    if (waitingId != null || playable.isEmpty()) { player.pause(); player.clearMediaItems() }
                    else if (preserve) syncPlayerItems(player, playable)
                    else player.setMediaItems(playable.map { it.second.mediaItem(profile, state.value.origin.book) },
                        playable.indexOfFirst { it.second.id == window?.current?.id }.coerceAtLeast(0), seconds.toLong() * 1000)
                } finally { updating = false }
                if (resume && waitingId == null && playable.isNotEmpty()) { player.prepare(); player.play() }
                publish(); checkpoint()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (engine === player && state.value.profileId == profile) {
                    player.pause()
                    mutable.value = state.value.copy(playing = false, buffering = false,
                        error = "Не удалось прочитать медиатеку. Обновите папки с музыкой и повторите выбор.")
                }
            } finally {
                finishDiskWork(player, generation)
            }
        }
    }

    private fun skipOutsideWindow(direction: Int, player: ExoPlayer): Boolean {
        if (library is IndexedLocalLibrary) {
            loadIndexedSelection(state.value.current?.id, 0, resume = player.playWhenReady, direction = if (direction > 0) 1 else -1)
            return true
        }
        val queue = activeQueue()
        val range = if (direction > 0) state.value.index + 1 until queue.size
            else state.value.index - 1 downTo 0
        val target = range.firstOrNull { queue[it].available } ?: return false
        val resume = player.playWhenReady
        load(queue, target, 0)
        player.prepare()
        if (resume) player.play()
        return true
    }

    private fun remoteEnabled(profile: String) = online?.catalog?.value?.let { it.profileId == profile && it.enabled } == true &&
        (state.value.origin.book?.let { it.accountId == online.accounts.state.value.bookOwner()?.accountId } ?: true) &&
        (!state.value.wave || waveAccountId == null || online?.accounts?.state?.value?.account?.id == waveAccountId)
    private fun knownTracks(profile: String): List<Track> = (if (library is IndexedLocalLibrary) emptyList() else library.tracks(profile)) + if (remoteEnabled(profile))
        (logicalQueue.filter { it.source == Source.YANDEX } + state.value.queue.filter { it.source == Source.YANDEX } + online!!.tracksForPlayback(profile) + offline?.tracks(profile).orEmpty())
            .associateBy(Track::id).values.map { offline?.decorate(profile, it) ?: it } else emptyList()

    /** Called on the Media3 loader thread, never the main thread. No token or signed URI enters a MediaItem. */
    internal fun resolveStream(profile: String, trackId: String): String {
        val book = state.value.origin.book
        if (book != null) {
            val owner = BookOwner(profile, book.accountId)
            if (state.value.profileId != profile || online?.accounts?.state?.value?.bookOwner() != owner)
                throw java.io.IOException("Audiobook account changed")
            val saved = bookDownloads?.let { runBlocking { it.audio(owner, book.id, trackId) } }
            if (state.value.origin.book != book || online.accounts.state.value.bookOwner() != owner)
                throw java.io.IOException("Audiobook session changed")
            if (saved != null) return saved
        } else if (profile == state.value.profileId && offline?.cachedTrack(profile, trackId) != null)
            runBlocking { offline?.audio(profile, trackId) }?.let { return it }
        if (profile == state.value.profileId && state.value.origin.source == PlaybackSource.OFFLINE)
            throw java.io.IOException("Offline audio is unavailable")
        val music = online ?: throw java.io.IOException("Online source unavailable")
        if (state.value.wave && profile == state.value.profileId && remoteEnabled(profile)) waveAudio.uri(profile, trackId)?.let { return it }
        val quality = streamQuality()
        return try { runBlocking { withTimeout(60_000) { music.api.stream(profile, trackId, quality) } } }
        catch (e: Exception) { throw java.io.IOException("Online source unavailable", e) }
    }
    internal fun bufferedWaveAudioIds() = waveAudio.ids()

    private fun readOrigin(json: JSONObject?): PlaybackOrigin {
        val savedOrigin = json?.optJSONObject("origin")
        return savedOrigin?.let { PlaybackOrigin(
            runCatching { PlaybackSource.valueOf(it.getString("source")) }.getOrDefault(PlaybackSource.DEVICE),
            it.optString("title"), it.optJSONObject("wave")?.let { wave -> runCatching { wave.readWaveRequest() }.getOrNull() },
            it.optJSONObject("localList")?.let { list -> runCatching { list.localListTarget() }.getOrNull() },
            it.optJSONObject("book")?.let { book -> runCatching { BookOrigin(book.getString("id"), book.getString("account")) }.getOrNull() }) } ?: PlaybackOrigin()
    }

    private fun restore(profile: String, musicOnly: Boolean = false) {
        val validProfile = profile.takeIf { id -> library.profiles.any { it.id == id } } ?: library.profiles.first().id
        // Main.immediate collectors may run inside StateFlow.value assignment. Read the target
        // checkpoint before notifying them, and do not reconcile an outgoing queue into that profile.
        val json = if (musicOnly) parkedQueue(validProfile)
            else runCatching { JSONObject(prefs.getString("queue:$validProfile", "")!!) }.getOrNull()
        parkedMusic = null
        // Persist the chosen profile even if its asynchronous restore is interrupted.
        // Its saved track/position stay untouched until that restore finishes.
        prefs.edit().putString("profile", validProfile).apply()
        restoring = true
        var indexedRestore = false
        try {
        // Offline may be the launch source while a full wave is parked separately.
        cancelWave(discardAudio = false)
        activeOfflineOwner = null
        indexedOrder?.reset()
        referenceOrder = null
        logicalQueue = emptyList()
        mutable.value = state.value.copy(profileId = validProfile, queue = emptyList(), index = 0, positionSeconds = 0,
            localLists = localBookmarks.history(validProfile),
            playing = false, error = null, queueOffset = 0, queueTotal = null, currentTrack = null,
            automaticLocal = false, automaticSource = null, queueRevision = 0, referenceQueue = false, explicitQueueIds = null)
        online?.accounts?.activate(validProfile)
        val ids = json?.optJSONArray("ids")
        followLibrary = json?.optBoolean("followLibrary", ids == null || ids.length() == 0) ?: true
        val origin = readOrigin(json)
        mutable.value = state.value.copy(origin = origin, waveReserveActive = waveFallback.options(validProfile).enabled &&
            restoredReserveAccount(validProfile, origin) != null)
            .withRepeat(if (origin.book != null) RepeatMode.OFF else runCatching { RepeatMode.valueOf(prefs.getString("repeat:$validProfile", "OFF")!!) }.getOrDefault(RepeatMode.OFF))
            .withShuffle(origin.book == null && prefs.getBoolean("shuffle:$validProfile", false))
            .withContinuation(json?.optBoolean("continueWave", false) == true)
        applyOrderingModes()
        if (origin.source == PlaybackSource.OFFLINE && offline != null) {
            indexedRestore = true
            startDiskWork { restoreOfflineQueue(validProfile, resume = false, current = json) }
            return
        }
        if (followLibrary && library is IndexedLocalLibrary && usesBoundedLocalWindow()) {
            indexedRestore = true
            loadIndexedSelection(json?.optString("current")?.takeIf(String::isNotBlank),
                json?.optInt("position", 0) ?: 0, resume = false, fallbackFirst = true)
            return
        }
        val wanted = if (followLibrary) emptySet() else (0 until (ids?.length() ?: 0)).mapTo(hashSetOf()) { ids!!.optString(it) }
        if (json?.optBoolean("wave", false) == true) {
            finishReferenceRestore(validProfile, json, emptyMap())
        } else if (library is IndexedLocalLibrary) {
            indexedRestore = true
            val rows = if (json?.optBoolean("referenceOrder", false) == true)
                runCatching { JSONArray(prefs.getString(if (musicOnly) "music:references:$validProfile" else "references:$validProfile", "[]")) }.getOrNull()
                else json?.optJSONArray("tracks")
            val saved = (0 until (rows?.length() ?: 0)).mapNotNull { i -> runCatching { PlaybackReference.read(rows!!.getJSONObject(i)) }.getOrNull() }.associateBy(PlaybackReference::id)
            val refs = if (json?.optBoolean("referenceOrder", false) == true) saved.values.toList()
                else (0 until (ids?.length() ?: 0)).mapNotNull { saved[ids!!.optString(it)] }
            startDiskWork(::reconcileOnline) {
                mutable.value = state.value.copy(recommendations = json?.optBoolean("recommendations", false) == true,
                    origin = origin.withLocalTarget(refs))
                val restored = origin.book?.let { book ->
                    restoreParkedMusic(validProfile)
                    bookStart(BookOwner(validProfile, book.accountId), bookDetails(book, refs), followAccount = true)
                }
                if (restored != null && origin.book?.id != restored.details.book.id) {
                    applyBookCheckpoint(BookOwner(validProfile, requireNotNull(origin.book).accountId), restored, resume = false)
                    return@startDiskWork
                }
                setReferences(refs, restored?.chapterId ?: json?.optString("current"),
                    restored?.seconds ?: if (origin.book == null) json?.optInt("position", 0) ?: 0 else 0,
                    resume = false, preserveCurrent = false)
            }
            return
        } else {
            val localById = if (wanted.isEmpty()) emptyMap() else library.tracks(validProfile)
                .filter { it.id in wanted }.associateBy(Track::id)
            finishReferenceRestore(validProfile, json, localById)
        }
        } finally { if (!indexedRestore) restoring = false }
        reconcileOnline()
    }

    private fun finishReferenceRestore(validProfile: String, json: JSONObject?, localById: Map<String, Track>) {
        val ids = json?.optJSONArray("ids")
        val references = json?.optJSONArray("tracks")
        val saved = (0 until (references?.length() ?: 0)).mapNotNull { index -> runCatching {
            val item = references!!.getJSONObject(index)
            if (item.getString("source") == Source.YANDEX.name) Track(item.getString("id"), item.getString("title"), item.getString("artist"),
                item.optString("album"), Source.YANDEX, item.getInt("duration"), false, available = remoteEnabled(validProfile),
                genre = "", folder = "Яндекс Музыка", artworkUri = item.optString("artwork").takeIf { it.isNotBlank() },
                artists = item.optJSONArray("artists")?.let { rows -> (0 until rows.length()).map { rows.getJSONObject(it).let { ArtistRef(it.getString("id"), it.getString("name")) } } }.orEmpty(),
                albumId = item.optString("albumId").takeIf { it.isNotBlank() })
            else SavedTrack(item.getString("id"), item.getString("title"), item.getString("artist"), Source.valueOf(item.getString("source")), item.getInt("duration"), item.getInt("tint")).resolve(localById)
        }.getOrNull() }.associateBy(Track::id)
        val restoredTracks = if (followLibrary) defaultQueue(validProfile) else (0 until (ids?.length() ?: 0)).mapNotNull { localById[ids?.optString(it)] ?: saved[ids?.optString(it)] }.distinctBy(Track::id)
        val stoppedWave = json?.optBoolean("wave", false) == true && launchState.read(validProfile).stopped
        // Old builds (or an interrupted checkpoint) may still have tracks behind a durable Stop.
        val queue = if (stoppedWave) emptyList() else restoredTracks
        val current = json?.optString("current")
        val index = queue.indexOfFirst { it.id == current }.takeIf { it >= 0 } ?: queue.indexOfFirst { it.available }.coerceAtLeast(0)
        val position = if (queue.getOrNull(index)?.id == current) json?.optInt("position", 0) ?: 0 else 0
        if (!followLibrary && json?.optBoolean("wave") != true)
            mutable.value = state.value.copy(origin = state.value.origin.withLocalTarget(queue.map(PlaybackReference::from)))
        mutable.value = state.value.copy(recommendations = json?.optBoolean("recommendations", false) == true)
        if (json?.optBoolean("wave", false) == true && waveApi != null) {
            waveAccountId = json.optString("waveAccount").takeIf { it.isNotBlank() }
                ?: waveAudio.accountId(validProfile)
                ?: online?.accounts?.state?.value?.takeIf { it.profileId == validProfile }?.account?.id
            val selection = json.optJSONObject("waveSelection")
            activeWaveRequest = selection?.let { WaveRequest(it.optString("station", "user:onyourwave"),
                it.optString("title", "Моя волна"), it.optJSONArray("settings")?.let { seeds ->
                    (0 until seeds.length()).map { i -> seeds.getString(i) }
                }.orEmpty()) } ?: WaveRequest()
            val batches = json.optJSONObject("waveBatches")
            val sessions = json.optJSONObject("waveSessions")
            val savedSeen = json.optJSONArray("waveSeen")
            val oldFuture = if (stoppedWave) restoredTracks.drop(restoredTracks.indexOfFirst { it.id == current } + 1)
                .mapTo(hashSetOf()) { it.tasteTarget().key } else emptySet()
            waveHistory.restore((0 until (savedSeen?.length() ?: 0)).map { savedSeen!!.optString(it) }.filterNot { it in oldFuture })
            queue.forEach { waveHistory.remember(it.tasteTarget().key) }
            queue.forEach {
                val session = if (sessions?.has(it.id) == true) sessions.optString(it.id) else json.optString("waveSession")
                waveItems[it.id] = WaveTrack(it, batches?.optString(it.id).orEmpty(), activeWaveRequest.station, session)
            }
            waveBatch = WaveBatch(emptyList(), json.optString("waveSession"), json.optString("waveCursor"), activeWaveRequest)
                .takeUnless { stoppedWave || queue.isEmpty() && it.sessionId.isBlank() && it.cursor.isBlank() }
            // All restored successors already belong to this window. Repair missing files from
            // waveItems; never replay one as a new batch and rewind the saved server cursor.
            mutable.value = state.value.copy(wave = true, repeatMode = RepeatMode.OFF, shuffle = false, continueWave = false,
                origin = originForRestoredWave(state.value.origin, activeWaveRequest))
            engine?.repeatMode = Player.REPEAT_MODE_OFF; engine?.shuffleModeEnabled = false
        }
        // All prepared candidates are already in the heard/queued filter. Keeping
        // only the old three-item window would silently lose the other seven.
        val restoredQueue = if (state.value.wave) WaveQueueWindow.retain(queue, queue.getOrNull(index)?.id) else queue
        if (state.value.wave) {
            waveAudio.retain(validProfile, restoredQueue.mapTo(hashSetOf(), Track::id))
            restoredQueue.forEach(::preloadWaveArtwork)
        }
        load(restoredQueue, if (state.value.wave) index - (index - 1).coerceAtLeast(0) else index, position)
    }

    private fun reconcileOnline() {
        if (engineBorrowed) return
        if (state.value.origin.source == PlaybackSource.OFFLINE) {
            if (ready && !restoring) reconcile()
            else if (restoring) deferredReconcile = true
            return
        }
        val remote = online?.catalog?.value ?: return
        if (!ready || remote.profileId != state.value.profileId) return
        if (restoring) { deferredReconcile = true; return }
        val book = state.value.origin.book
        val account = online.accounts.state.value.bookOwner()
        if (book != null && account != null && account.profileId == state.value.profileId && account.accountId != book.accountId) {
            supersedeLaunchResume()
            writeMusicIntent(false, reason = SessionStateReason.ACCOUNT_SIGNED_OUT)
            cancelWave()
            referenceOrder = null
            load(emptyList(), 0, 0)
            return
        }
        if (state.value.wave) {
            val account = online?.accounts?.state?.value?.takeIf { it.profileId == state.value.profileId }?.account?.id
            if (waveAccountId == null) waveAccountId = account
            else if (remote.enabled && account != null && account != waveAccountId) {
                // Re-entering the same account keeps the window; a different account must not inherit it.
                supersedeLaunchResume()
                writeMusicIntent(false, reason = SessionStateReason.ACCOUNT_SIGNED_OUT)
                cancelWave(discardAudio = true); clearMyWaveBookmarks(); syncQueue(emptyList())
                return
            }
        }
        // A temporarily unreadable account is not a logout and must not destroy its checkpoint.
        if (remote.phase in setOf(AuthPhase.SIGNED_OUT, AuthPhase.GUEST, AuthPhase.UNCONFIGURED)) {
            if (state.value.wave || state.value.current?.source == Source.YANDEX) {
                supersedeLaunchResume()
                writeMusicIntent(false, reason = SessionStateReason.ACCOUNT_SIGNED_OUT)
            }
            cancelWave(discardAudio = true, keepLocalList = true)
            clearMyWaveBookmarks()
            referenceOrder?.let { order ->
                val keep = order.references.filter { it.saved.source != Source.YANDEX }
                if (keep != order.references) {
                    val before = state.value
                    val retained = before.current?.id in keep.map(PlaybackReference::id)
                    startDiskWork { setReferences(keep, if (retained) before.current?.id else null,
                        if (retained) before.positionSeconds else 0, before.playing && retained) }
                }
                return
            }
            val keep = logicalQueue.filter { it.source != Source.YANDEX }
            if (keep != logicalQueue) syncQueue(keep)
        } else reconcile()
    }

    private fun reconcile() {
        if (engineBorrowed) return
        if (!ready) return
        if (restoring) { deferredReconcile = true; return }
        val state = state.value
        if (state.wave) {
            reconcileReferences(emptyMap())
            return
        }
        if (referenceOrder != null) {
            val resume = state.playing || waitingId != null && engine?.playWhenReady == true
            startDiskWork { refreshReferenceWindow(id = state.current?.id, position = state.positionSeconds, resume = resume) }
            return
        }
        if (followLibrary && library is IndexedLocalLibrary && usesBoundedLocalWindow()) {
            val source = prefs.getString("source:${state.profileId}", null)
                ?.let { runCatching { Source.valueOf(it) }.getOrNull() }
            if (state.automaticLocal && state.queueRevision == library.indexRevision && state.automaticSource == source) return
            loadIndexedSelection(state.current?.id, state.positionSeconds, resume = state.playing, fallbackFirst = true, preserveCurrent = true)
            return
        }
        val wanted = if (followLibrary) emptySet() else logicalQueue.mapTo(hashSetOf(), Track::id)
        if (library is IndexedLocalLibrary) {
            startDiskWork { reconcileReferences(localTracksByIds(state.profileId, wanted)) }
            return
        }
        val localById = if (wanted.isEmpty()) emptyMap() else library.tracks(state.profileId)
            .filter { it.id in wanted }.associateBy(Track::id)
        reconcileReferences(localById)
    }

    private fun reconcileReferences(localById: Map<String, Track>) {
        val state = state.value
        if (state.origin.source == PlaybackSource.OFFLINE) {
            val next = logicalQueue.map { track -> offline?.cachedTrack(state.profileId, track.id)?.copy(id = track.id)
                ?: track.copy(available = false, offline = false, uri = null) }
            if (next != logicalQueue) syncQueue(next)
            return
        }
        val wanted = logicalQueue.mapTo(hashSetOf(), Track::id)
        val remoteById = if (wanted.isEmpty()) emptyMap() else online?.catalog?.value
            ?.takeIf { it.profileId == state.profileId && it.enabled }?.tracks.orEmpty().asSequence()
            .filter { it.id in wanted }.associateBy(Track::id)
        val tracksById = localById + remoteById
        val next = if (followLibrary) defaultQueue(state.profileId) else logicalQueue.map { track ->
            if (track.source == Source.YANDEX) (tracksById[track.id] ?: track.copy(available = true, offline = false)).let {
                val decorated = offline?.decorate(state.profileId, it) ?: it
                decorated.copy(available = decorated.available && remoteEnabled(state.profileId))
            }
            else tracksById[track.id] ?: track.copy(available = false, uri = null)
        }
        if (next == logicalQueue) return
        syncQueue(next)
    }

    /** Logical references survive disconnects; the engine only receives playable items. */
    private fun syncQueue(next: List<Track>) {
        applyOrderingModes()
        val before = state.value
        val preferred = next.indexOfFirst { it.id == before.current?.id }
        val index = if (preferred >= 0) preferred else before.index.coerceAtMost((next.size - 1).coerceAtLeast(0))
        if (waitingId != null || engine?.currentMediaItem == null || next.getOrNull(index)?.available == false || preferred < 0) {
            // The foreground launch may request Play before the account collector
            // makes this saved item playable. Replacing its metadata must retain
            // that request; an explicit Pause/Stop has already cleared it.
            val resume = preferred >= 0 && engine?.playWhenReady == true
            load(next, index, if (preferred >= 0) before.positionSeconds else 0, resume = resume)
            return
        }
        val player = engine ?: return
        val playable = playableQueue(next, index)
        val bounded = followLibrary && library is IndexedLocalLibrary && usesBoundedLocalWindow()
        logicalQueue = if (bounded) emptyList() else next
        localMediaEntries = if (bounded) playable.associate { it.second.id to it } else emptyMap()
        updating = true
        try {
            mutable.value = before.withQueueView(next, index)
            syncPlayerItems(player, playable)
        } finally { updating = false }
        publish(); checkpoint()
    }

    private fun load(queue: List<Track>, index: Int, position: Int, resume: Boolean = false) {
        val player = engine ?: return
        referenceOrder = null
        applyOrderingModes()
        updating = true
        try {
            player.pause()
            val playable = playableQueue(queue, index)
            val bounded = followLibrary && library is IndexedLocalLibrary && usesBoundedLocalWindow()
            logicalQueue = if (bounded) emptyList() else queue
            localMediaEntries = if (bounded) playable.associate { it.second.id to it } else emptyMap()
            waitingId = queue.getOrNull(index)?.takeIf { !it.available }?.id
            mutable.value = state.value.withQueueView(queue, index).copy(
                positionSeconds = position.coerceIn(0, queue.getOrNull(index)?.durationSeconds ?: 0),
                playing = false, connected = true, error = null)
            if (waitingId != null || playable.isEmpty()) player.clearMediaItems()
            else player.setMediaItems(playable.map { it.second.mediaItem(state.value.profileId, state.value.origin.book) },
                playable.indexOfFirst { it.second.id == state.value.current?.id }.coerceAtLeast(0), state.value.positionSeconds.toLong() * 1000)
            if (resume && launchState.read(state.value.profileId).playing) {
                if (waitingId == null && playable.isNotEmpty()) player.prepare()
                player.play()
            }
        } finally { updating = false }
        prepareLaunchPause(); publish(); checkpoint()
    }

    private fun publish() {
        if (engineBorrowed) return
        val player = engine ?: return
        val before = state.value
        val engineId = player.currentMediaItem?.mediaId
        val id = waitingId ?: engineId ?: before.current?.id
        val base = if (referenceOrder != null || followLibrary && library is IndexedLocalLibrary && usesBoundedLocalWindow()) {
            val entry = localMediaEntries[id]
            before.copy(index = entry?.first?.takeIf { it >= 0 } ?: before.index,
                currentTrack = entry?.second ?: before.current)
        } else {
            val index = logicalQueue.indexOfFirst { it.id == id }.coerceAtLeast(0)
            before.withQueueView(logicalQueue, index)
        }
        mutable.value = base.copy(
            positionSeconds = if (waitingId != null || engineId == null && base.current?.id == before.current?.id)
                before.positionSeconds else (player.currentPosition.coerceAtLeast(0) / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            playing = if (state.value.wave && waveAdvance && state.value.waveLoading) waveResume else waitingId == null &&
                player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                player.playbackState != Player.STATE_ENDED && player.playerError == null,
            buffering = waitingId == null && player.playbackState == Player.STATE_BUFFERING,
            repeatMode = before.repeatMode, shuffle = before.shuffle,
            previousAvailable = if (referenceOrder != null) base.previousAvailable else player.hasPreviousMediaItem(),
            nextAvailable = if (referenceOrder != null) base.nextAvailable else player.hasNextMediaItem())
        val navigation = state.value.canSkipPrevious to state.value.canSkipNext
        if (navigation != notifiedNavigation) {
            notifiedNavigation = navigation
            modeListeners.toList().forEach { it() }
        }
    }
    private fun myWaveHistoryKey() = "myWaveSeen:${state.value.profileId}:${online?.accounts?.state?.value?.account?.id.orEmpty()}"
    private fun myWaveBookmarkKey(profile: String = state.value.profileId, account: String? = waveAccountId
        ?: online?.accounts?.state?.value?.takeIf { it.profileId == profile }?.account?.id): String? =
        account?.takeIf(String::isNotBlank)?.let { "myWaveState:$profile:$it" }
    private fun clearMyWaveBookmarks() {
        val prefix = "myWaveState:${state.value.profileId}:"
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith(prefix) }.forEach { remove(it) } }.apply()
    }
    private fun writeMusicIntent(playing: Boolean, stopped: Boolean = false, reason: SessionStateReason) {
        if (launchState.read(state.value.profileId).output != PlaybackOutput.MUSIC) return
        launchState.write(state.value.profileId, PlaybackOutput.MUSIC, playing, stopped)
        recordSession(DiagnosticOperation.SESSION_INTENT, reason)
    }
    private fun recordSession(operation: DiagnosticOperation, reason: SessionStateReason) {
        val saved = launchState.read(state.value.profileId)
        if (saved.output != PlaybackOutput.MUSIC) return
        val position = if (state.value.current != null) state.value.positionSeconds else runCatching {
            JSONObject(prefs.getString("queue:${state.value.profileId}", "{}")!!).optInt("position", 0)
        }.getOrDefault(0)
        diagnostic(OperationDiagnostic(operation, intent = when {
            saved.playing -> SessionIntent.PLAY; saved.stopped -> SessionIntent.STOP; else -> SessionIntent.PAUSE
        }, reason = reason, positionSeconds = position, engineState = engine?.playbackState))
    }
    private fun checkpoint() {
        if (state.value.wave && state.value.origin.source == PlaybackSource.MY_WAVE) {
            val stamp = Triple(myWaveHistoryKey(), waveHistory.revision, state.value.current?.id)
            if (savedHistoryStamp != stamp) {
                savedHistoryStamp = stamp
                // Queue membership prevents duplicate prefetch in this session, but
                // downloading future audio does not mean the listener has heard it.
                // Keep those candidates in the queue checkpoint, not durable history.
                val upcoming = logicalQueue.drop(state.value.index + 1).mapTo(hashSetOf()) { it.tasteTarget().key }
                prefs.edit().putString(stamp.first, JSONArray(waveHistory.seen.filterNot { it in upcoming }).toString()).apply()
            }
        }
        if (engineBorrowed) return
        saveLocalBookmark()
        saveBookPosition()
        val state = state.value
        // Commands, focus/disconnect and a finite list's end own the durable transport.
        // Metadata, service cleanup and internal wave pauses only checkpoint selection/progress.
        saveOfflineBookmark()
        lastSavedSecond = state.positionSeconds
        val editor = prefs.edit().putString("profile", state.profileId)
        if (state.origin.book == null) editor.putString("repeat:${state.profileId}", state.repeatMode.name)
            .putBoolean("shuffle:${state.profileId}", state.shuffle)
        // An automatically followed library is reconstructed from its index. Save only
        // the current item's label for media-button resumption before that index loads.
        val references = if (followLibrary || referenceOrder != null) listOfNotNull(state.current) else state.queue
        val json = JSONObject().put("ids", JSONArray(if (followLibrary || referenceOrder != null) emptyList<String>() else state.queue.map(Track::id)))
            .put("current", state.current?.id).put("position", state.positionSeconds).put("followLibrary", followLibrary)
            .put("tracks", JSONArray(references.map { JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist)
                .put("source", it.source.name).put("duration", it.durationSeconds).put("tint", it.tint).put("album", it.album).put("artwork", it.artworkUri)
                .put("albumId", it.albumId).put("artists", JSONArray(it.artists.map { artist -> JSONObject().put("id", artist.id).put("name", artist.name) })) }))
            .put("wave", state.wave).put("waveSession", waveBatch?.sessionId).put("waveCursor", waveBatch?.cursor)
            .put("waveAccount", waveAccountId.takeIf { state.wave })
            .put("waveSeen", JSONArray(if (state.wave) waveHistory.seen.toList() else emptyList<String>()))
            .put("waveSelection", if (state.wave) JSONObject().put("station", activeWaveRequest.station)
                .put("title", activeWaveRequest.title).put("settings", JSONArray(activeWaveRequest.settings)) else JSONObject.NULL)
            .put("origin", JSONObject().put("source", state.origin.source.name).put("title", state.origin.title)
                .put("book", state.origin.book?.let { JSONObject().put("id", it.id).put("account", it.accountId) })
                .put("localList", state.origin.localList?.json())
                .put("wave", state.origin.wave?.json() ?: JSONObject.NULL))
            .put("continueWave", state.continueWave)
            .put("repeat", state.repeatMode.name).put("shuffle", state.shuffle)
            .put("offlineAccount", activeOfflineOwner?.takeIf { state.origin.source == PlaybackSource.OFFLINE }?.accountId)
            .put("recommendations", state.recommendations)
            .put("waveBatches", JSONObject().apply { if (state.wave) state.queue.forEach { track -> put(track.id, waveItems[track.id]?.batchId) } })
            .put("waveSessions", JSONObject().apply { if (state.wave) state.queue.forEach { track -> put(track.id, waveItems[track.id]?.sessionId.orEmpty()) } })
        json.put("referenceOrder", referenceOrder != null)
        referenceOrder?.let { order ->
            if (persistedReferenceOrder !== order || persistedReferenceRevision != order.revision) {
                editor.putString("references:${state.profileId}", JSONArray(order.references.map(PlaybackReference::json)).toString())
                persistedReferenceOrder = order; persistedReferenceRevision = order.revision
            }
        }
        val encoded = json.toString()
        editor.putString("queue:${state.profileId}", encoded)
        if (state.wave && state.origin.source == PlaybackSource.MY_WAVE) myWaveBookmarkKey()?.let { key ->
            if (state.current != null) editor.putString(key, encoded) else editor.remove(key)
        }
        editor.apply()
    }
    private fun saveLocalBookmark() {
        val s = state.value
        if (s.current == null || s.wave || followLibrary || engineBorrowed) return
        val order = referenceOrder
        fun references() = order?.references ?: logicalQueue.map(PlaybackReference::from)
        var origin = s.origin
        if (origin.localList == null) {
            if (!s.playing || origin.source != PlaybackSource.DEVICE || s.current?.source == Source.YANDEX) return
            val identity = order ?: logicalQueue
            if (untrackedOrder === identity && untrackedRevision == order?.revision) return
            origin = PlaybackOrigin(PlaybackSource.LIST).withLocalTarget(references())
            if (origin.localList == null) {
                untrackedOrder = identity
                untrackedRevision = order?.revision
                return
            }
        }
        val history = localBookmarks.record(s, requireNotNull(origin.localList), order ?: logicalQueue, order?.revision ?: 0, ::references)
        if (s.localLists != history || s.origin != origin) mutable.value = s.copy(localLists = history, origin = origin)
    }
    private var untrackedOrder: Any? = null
    private var untrackedRevision: Long? = null
    private var lastSavedSecond = -1
}

private fun Track.mediaItem(profile: String, book: BookOrigin?): MediaItem {
    val label = if (book == null || album.isBlank() || title.contains(album, ignoreCase = true)) title else {
        val prefix = title.substringBefore(". ")
        when {
            title.isBlank() || album.endsWith(title, ignoreCase = true) -> album
            prefix.length >= 4 && album.endsWith(prefix, ignoreCase = true) -> "$album — ${title.substringAfter(". ")}"
            else -> "$album — $title"
        }
    }
    return MediaItem.Builder().setMediaId(id).setUri(if (source == Source.YANDEX)
        Uri.Builder().scheme("ymplayer2").authority("yandex").appendPath(profile).appendPath(id).build().toString() else uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(label).setArtist(artist).setAlbumTitle(album)
            .setDisplayTitle(label).setSubtitle(artist).setDescription(album)
            .setArtworkUri(artworkUri?.let(Uri::parse)).build()).build()
}
private fun RepeatMode.toPlayerMode() = when (this) { RepeatMode.OFF -> Player.REPEAT_MODE_OFF; RepeatMode.ALL -> Player.REPEAT_MODE_ALL; RepeatMode.ONE -> Player.REPEAT_MODE_ONE }
private fun Int.toRepeatMode() = when (this) { Player.REPEAT_MODE_ALL -> RepeatMode.ALL; Player.REPEAT_MODE_ONE -> RepeatMode.ONE; else -> RepeatMode.OFF }

private fun WaveRequest.json() = JSONObject().put("station", station).put("title", title).put("settings", JSONArray(settings))
private fun JSONObject.readWaveRequest() = WaveRequest(getString("station"), optString("title"),
    optJSONArray("settings")?.let { seeds -> (0 until seeds.length()).map { seeds.getString(it) } }.orEmpty())
private fun originForRestoredWave(origin: PlaybackOrigin, request: WaveRequest) =
    if (origin.source in setOf(PlaybackSource.MY_WAVE, PlaybackSource.OBJECT_WAVE)) origin.copy(wave = request)
    else PlaybackOrigin(PlaybackSource.MY_WAVE, request.title, request)
