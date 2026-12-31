package dev.petrov.ymplayer2.core

import java.util.UUID

/** A single listening session, separate from the chapter bookmark and manual finished flag. */
data class BookPlaybackEvent(
    val album: String, val playId: String, val startedAt: Long, val start: Int,
    val heard: Int, val paused: Boolean,
)

internal class BookPlaybackEvents {
    private var active: BookPlaybackEvent? = null
    private var previousPosition = 0
    private var previousTime = 0L

    fun reset() { active = null }
    fun active() = active != null

    fun sample(album: String, position: Int, time: Long, playing: Boolean, finished: Boolean): BookPlaybackEvent {
        val last = active?.takeIf { it.album == album }
        val play = last ?: BookPlaybackEvent(album, UUID.randomUUID().toString(), time, position, 0, false)
        // A seek moves the position but must not count skipped content as listened time.
        val delta = position - previousPosition
        val heard = if (last != null && delta > 0 && delta <= (time - previousTime) / 1000 + 1) delta else 0
        previousPosition = position
        previousTime = time
        val current = play.copy(heard = play.heard + heard, paused = !playing && !finished)
        active = current.takeIf { playing && !finished }
        return current
    }
}
