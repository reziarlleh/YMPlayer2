package dev.petrov.ymplayer2.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RepeatMode { OFF, ALL, ONE;
    fun next() = entries[(ordinal + 1) % entries.size]
}

data class PlaybackState(
    val profileId: String,
    val queue: List<Track>,
    val index: Int = 0,
    val positionSeconds: Int = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val error: String? = null,
    val connected: Boolean = true,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val shuffle: Boolean = false,
    val wave: Boolean = false, val waveLoading: Boolean = false, val waveIssue: String? = null,
    val recommendations: Boolean = false,
    /** Disk-backed playback exposes only nearby metadata; index remains absolute. */
    val queueOffset: Int = 0, val queueTotal: Int? = null, val currentTrack: Track? = null,
    val automaticLocal: Boolean = false, val automaticSource: Source? = null, val queueRevision: Long = 0,
    val referenceQueue: Boolean = false, val explicitQueueIds: Set<String>? = null,
    val origin: PlaybackOrigin = PlaybackOrigin(), val continueWave: Boolean = false,
    val previousAvailable: Boolean? = null, val nextAvailable: Boolean? = null,
    /** Requested source while local metadata is being prepared; never a committed queue origin. */
    val pendingSource: PlaybackSource? = null,
    val localLists: LocalListHistory = LocalListHistory(),
    val waveReserveActive: Boolean = false,
) {
    val current: Track? get() = currentTrack ?: queue.getOrNull(index - queueOffset)
    val queueCount: Int get() = queueTotal ?: queue.size
    val supportsQueueOrdering: Boolean get() = connected && queueCount > 0 && !wave && origin.book == null
    val canSkipPrevious: Boolean get() = connected && current != null && (previousAvailable ?:
        (queue.take((index - queueOffset).coerceAtLeast(0)).any(Track::available) ||
            !wave && (shuffle || repeatMode == RepeatMode.ALL) && queue.any(Track::available)))
    val canSkipNext: Boolean get() = connected && current != null && (nextAvailable ?:
        (queue.drop((index - queueOffset + 1).coerceAtLeast(0)).any(Track::available) ||
            !wave && (shuffle || repeatMode == RepeatMode.ALL) && queue.any(Track::available)))
}

interface PlaybackController {
    val state: StateFlow<PlaybackState>
    val waveSettings: WaveSettings? get() = null
    fun positionMillis(): Long = state.value.positionSeconds.toLong() * 1000
    /** A page in the current logical order. Implementations may resolve metadata from disk. */
    suspend fun queuePage(offset: Int, limit: Int = 80): CatalogPage<Track> {
        require(offset >= 0 && limit in 1..500 && offset <= Int.MAX_VALUE - limit)
        val queue = state.value.queue
        val from = offset.coerceAtMost(queue.size)
        return CatalogPage(queue.subList(from, (from + limit).coerceAtMost(queue.size)), queue.size, offset)
    }
    fun toggle()
    fun stop()
    fun seek(seconds: Int)
    fun skip(direction: Int)
    fun select(trackId: String)
    fun switchProfile(profileId: String)
    fun chooseSource(source: Source?)
    fun setRepeatMode(mode: RepeatMode)
    fun setShuffle(enabled: Boolean)
    fun setContinueWave(enabled: Boolean) = Unit
    fun enqueue(trackId: String)
    fun enqueueMany(trackIds: List<String>) { trackIds.distinct().forEach(::enqueue) }
    fun enqueueNext(trackIds: List<String>)
    fun moveInQueue(trackId: String, toIndex: Int)
    fun removeFromQueue(trackId: String)
    fun clearQueue()
    fun playQueue(trackIds: List<String>, startId: String? = null)
    /** Resume My Wave; reselecting it preserves the queue/position. Stop or new settings reset it. */
    fun playMyWave() = Unit
    fun playWave(request: WaveRequest) = Unit
    fun playOffline() = Unit
    fun playList(trackIds: List<String>, startId: String? = null, origin: PlaybackOrigin) = playQueue(trackIds, startId)
    /** Null membership restores a folder/selection snapshot. Named playlists supply their current members. */
    fun resumeLocalList(target: LocalListTarget, members: List<SavedTrack>? = null) {
        if (members != null) playList(members.map(SavedTrack::id), origin = target.origin())
    }
    fun pinLocalList(target: LocalListTarget, pinned: Boolean) = Unit
    fun retryWave() = Unit
    /** Retry preparation only if playback is still requested; never changes Pause/Stop to Play. */
    fun retryPlayback() = Unit
    fun playRecommendedQueue(trackIds: List<String>, startId: String? = null, origin: PlaybackOrigin = PlaybackOrigin(PlaybackSource.LIST)) = playList(trackIds, startId, origin)
}

data class PlaybackCheckpoint(val profileId: String, val queueIds: List<String>, val currentId: String?, val positionSeconds: Int,
    val repeatMode: RepeatMode = RepeatMode.OFF, val shuffle: Boolean = false,
    val origin: PlaybackOrigin = PlaybackOrigin(), val continueWave: Boolean = false)

fun PlaybackState.checkpoint() = PlaybackCheckpoint(profileId, queue.map(Track::id), current?.id, positionSeconds, repeatMode, shuffle, origin, continueWave)

/** Commands are serialized by the caller (UI thread). No timer and no sound in M1. */
class DemoPlaybackController(private val catalog: Catalog, restored: PlaybackCheckpoint? = null) : PlaybackController {
    private val sessions = mutableMapOf<String, PlaybackState>()
    private val mutableState = MutableStateFlow(restore(restored))
    override val state = mutableState.asStateFlow()
    private fun initial(id: String) = PlaybackState(id, catalog.tracks(id))
    private fun restore(checkpoint: PlaybackCheckpoint?): PlaybackState {
        if (checkpoint == null || catalog.profiles.none { it.id == checkpoint.profileId }) return initial(catalog.profiles.first().id)
        val allowed = catalog.tracks(checkpoint.profileId).associateBy(Track::id)
        val queue = checkpoint.queueIds.distinct().mapNotNull(allowed::get)
        val index = queue.indexOfFirst { it.id == checkpoint.currentId }.coerceAtLeast(0)
        return PlaybackState(checkpoint.profileId, queue, index,
            checkpoint.positionSeconds.coerceIn(0, queue.getOrNull(index)?.durationSeconds ?: 0),
            origin = checkpoint.origin).withRepeat(checkpoint.repeatMode).withShuffle(checkpoint.shuffle).withContinuation(checkpoint.continueWave)
    }

    override fun toggle() {
        val s = state.value
        if (s.current?.available == true) mutableState.value = s.copy(playing = !s.playing)
    }
    override fun stop() { mutableState.value = state.value.copy(playing = false, positionSeconds = 0) }
    override fun seek(seconds: Int) {
        mutableState.value = state.value.copy(positionSeconds = seconds.coerceIn(0, state.value.current?.durationSeconds ?: 0))
    }
    override fun skip(direction: Int) {
        if (direction == 0) return
        val s = state.value
        val order = s.queue.indices.filter { s.queue[it].available }.let { if (s.shuffle) it.shuffled(kotlin.random.Random(42)) else it }
        val position = order.indexOf(s.index)
        val step = direction.compareTo(0)
        val next = order.getOrNull(position + step) ?: if ((s.shuffle || s.repeatMode == RepeatMode.ALL) && order.isNotEmpty()) order[if (step > 0) 0 else order.lastIndex] else null
        mutableState.value = if (next == null) s.copy(playing = false) else s.copy(index = next, positionSeconds = 0)
    }
    override fun select(trackId: String) {
        val s = state.value
        val track = catalog.tracks(s.profileId).firstOrNull { it.id == trackId && it.available } ?: return
        val queue = if (s.queue.any { it.id == trackId }) s.queue else catalog.tracks(s.profileId)
        mutableState.value = s.copy(queue = queue, index = queue.indexOf(track), positionSeconds = 0, playing = true)
    }
    override fun switchProfile(profileId: String) {
        if (catalog.profiles.none { it.id == profileId } || state.value.profileId == profileId) return
        val s = state.value.copy(playing = false)
        sessions[s.profileId] = s
        mutableState.value = (sessions[profileId] ?: initial(profileId)).copy(playing = false)
    }
    override fun chooseSource(source: Source?) {
        val s = state.value
        val queue = catalog.tracks(s.profileId).filter { source == null || it.source == source }
        mutableState.value = PlaybackState(s.profileId, queue, index = queue.indexOfFirst { it.available }.coerceAtLeast(0), repeatMode = s.repeatMode, shuffle = s.shuffle)
    }
    override fun setRepeatMode(mode: RepeatMode) { mutableState.value = state.value.withRepeat(mode) }
    override fun setShuffle(enabled: Boolean) { mutableState.value = state.value.withShuffle(enabled) }
    override fun setContinueWave(enabled: Boolean) { mutableState.value = state.value.withContinuation(enabled) }
    override fun enqueue(trackId: String) {
        val s = state.value
        val track = catalog.tracks(s.profileId).find { it.id == trackId && it.available } ?: return
        if (s.queue.none { it.id == trackId }) mutableState.value = s.copy(queue = s.queue + track)
    }
    override fun enqueueNext(trackIds: List<String>) {
        val before = state.value
        val available = catalog.tracks(before.profileId).filter(Track::available).associateBy(Track::id)
        val updated = before.queue.withNextGroup(trackIds.mapNotNull(available::get), before.current?.id, Track::id)
        mutableState.value = before.copy(queue = updated, index = updated.indexOfFirst { it.id == before.current?.id }.coerceAtLeast(0))
    }
    override fun moveInQueue(trackId: String, toIndex: Int) {
        val s = state.value
        val from = s.queue.indexOfFirst { it.id == trackId }
        if (from < 0 || toIndex !in s.queue.indices) return
        val queue = s.queue.toMutableList().apply { add(toIndex, removeAt(from)) }
        mutableState.value = s.copy(queue = queue, index = queue.indexOfFirst { it.id == s.current?.id }.coerceAtLeast(0))
    }
    override fun removeFromQueue(trackId: String) {
        val s = state.value
        val queue = s.queue.filterNot { it.id == trackId }
        if (queue.size == s.queue.size) return
        val removingCurrent = s.current?.id == trackId
        mutableState.value = s.copy(queue = queue,
            index = if (removingCurrent) s.index.coerceAtMost((queue.size - 1).coerceAtLeast(0)) else queue.indexOfFirst { it.id == s.current?.id }.coerceAtLeast(0),
            positionSeconds = if (removingCurrent) 0 else s.positionSeconds, playing = s.playing && !removingCurrent)
    }
    override fun clearQueue() { mutableState.value = state.value.copy(queue = emptyList(), index = 0, positionSeconds = 0, playing = false) }
    override fun playQueue(trackIds: List<String>, startId: String?) {
        val allowed = catalog.tracks(state.value.profileId).filter { it.available }.associateBy(Track::id)
        val queue = trackIds.distinct().mapNotNull(allowed::get)
        if (queue.isEmpty()) return
        mutableState.value = state.value.copy(queue = queue, index = queue.indexOfFirst { it.id == startId }.coerceAtLeast(0), positionSeconds = 0, playing = true, error = null, origin = PlaybackOrigin(), continueWave = false)
    }
    override fun playList(trackIds: List<String>, startId: String?, origin: PlaybackOrigin) {
        playQueue(trackIds, startId)
        if (state.value.queue.any { it.id in trackIds }) mutableState.value = state.value.copy(origin = origin)
    }
}
