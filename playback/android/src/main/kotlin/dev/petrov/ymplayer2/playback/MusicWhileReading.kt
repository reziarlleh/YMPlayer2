package dev.petrov.ymplayer2.playback

import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The music screen can browse its parked queue without taking audio focus away from a book. */
internal class MusicWhileReading(
    private val output: PlaybackController,
    music: PlaybackState,
    private val page: suspend (Int, Int) -> CatalogPage<Track>,
    private val activate: (() -> Unit) -> Unit,
) : PlaybackController by output {
    override val state = MutableStateFlow(music.copy(playing = false, buffering = false, waveLoading = false)).asStateFlow()
    override fun positionMillis() = state.value.positionSeconds * 1000L
    override suspend fun queuePage(offset: Int, limit: Int) = page(offset, limit)
    override fun toggle() = activate(output::toggle)
    override fun stop() = activate(output::stop)
    override fun seek(seconds: Int) = activate { output.seek(seconds) }
    override fun skip(direction: Int) = activate { output.skip(direction) }
    override fun select(trackId: String) = activate { output.select(trackId) }
    override fun setRepeatMode(mode: RepeatMode) = activate { output.setRepeatMode(mode) }
    override fun setShuffle(enabled: Boolean) = activate { output.setShuffle(enabled) }
    override fun setContinueWave(enabled: Boolean) = activate { output.setContinueWave(enabled) }
    override fun enqueue(trackId: String) = activate { output.enqueue(trackId) }
    override fun enqueueMany(trackIds: List<String>) = activate { output.enqueueMany(trackIds) }
    override fun enqueueNext(trackIds: List<String>) = activate { output.enqueueNext(trackIds) }
    override fun moveInQueue(trackId: String, toIndex: Int) = activate { output.moveInQueue(trackId, toIndex) }
    override fun removeFromQueue(trackId: String) = activate { output.removeFromQueue(trackId) }
    override fun clearQueue() = activate(output::clearQueue)
    override fun retryPlayback() = activate(output::retryPlayback)
    override fun retryWave() = activate(output::retryWave)
}
