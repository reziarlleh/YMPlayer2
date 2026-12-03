package dev.petrov.ymplayer2.playback

import dev.petrov.ymplayer2.core.Track
import kotlinx.coroutines.flow.Flow

/** Pages next to the initial selection, in order of increasing distance from it. */
class CatalogQueuePages(val before: Flow<List<Track>>?, val after: Flow<List<Track>>?)

internal class CatalogQueueExpansion(val order: ReferencePlaybackOrder, val profile: String, val account: String?,
    pages: CatalogQueuePages) {
    var before = pages.before != null
    var after = pages.after != null
    var skip: CatalogQueueSkip? = null

    fun waiting(direction: Int, wrap: Boolean) =
        if (wrap) before || after else if (direction < 0) before else after
}

internal data class CatalogQueueSkip(val direction: Int, val trackId: String?, val revision: Long)
internal data class CatalogQueueChunk(val direction: Int, val tracks: List<Track>?)
