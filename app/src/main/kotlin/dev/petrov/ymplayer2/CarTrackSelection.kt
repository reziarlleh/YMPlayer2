package dev.petrov.ymplayer2

import dev.petrov.ymplayer2.core.MusicPage
import dev.petrov.ymplayer2.core.Track
import dev.petrov.ymplayer2.playback.CatalogQueuePages
import kotlinx.coroutines.flow.flow

internal class CarTrackSelection(val tracks: List<Track>, val remaining: CatalogQueuePages?)

internal suspend fun prepareCarTracks(selected: MusicPage, selectedPage: Int, trackId: String?, search: Boolean,
    load: suspend (Int) -> MusicPage): CarTrackSelection {
    suspend fun page(number: Int) = if (number == selectedPage) selected else load(number)
    var number = if (trackId != null || search) selectedPage else 0
    var current = page(number)
    var tracks = current.playableTracks()
    // "Play all" starts with the first playable track in catalog order.
    while (!search && trackId == null && tracks.isEmpty()) {
        number = current.forwardFrom(number) ?: break
        current = page(number)
        tracks = current.playableTracks()
    }
    require(tracks.isNotEmpty() && (trackId == null || tracks.any { it.id == trackId }))
    if (search) return CarTrackSelection(tracks, null)

    val before = if (trackId != null && number > 0) flow<List<Track>> {
        for (previous in number - 1 downTo 0) emit(page(previous).playableTracks())
    } else null
    val after = current.forwardFrom(number)?.let { first ->
        flow<List<Track>> {
            var next: Int? = first
            while (next != null) {
                val result = page(next)
                emit(result.playableTracks())
                next = result.forwardFrom(next)
            }
        }
    }
    return CarTrackSelection(tracks, if (before == null && after == null) null else CatalogQueuePages(before, after))
}

private fun MusicPage.forwardFrom(number: Int) = nextPage?.takeIf { it in (number + 1)..1000 }
private fun MusicPage.playableTracks() = entries.mapNotNull { it.track?.takeIf(Track::available) }
