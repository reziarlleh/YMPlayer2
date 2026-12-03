package dev.petrov.ymplayer2

import dev.petrov.ymplayer2.core.MusicEntry
import dev.petrov.ymplayer2.core.MusicPage
import dev.petrov.ymplayer2.core.Source
import dev.petrov.ymplayer2.core.Track
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CarTrackSelectionTest {
    private fun page(next: Int?, vararg ids: String) = MusicPage(ids.map { id ->
        MusicEntry(id, id, "", track = Track(id, id, "", "", Source.YANDEX, 10, false))
    }, next)

    @Test fun choosingATrackStartsWithTheVisiblePage() = runBlocking {
        val calls = mutableListOf<Int>()
        val selection = prepareCarTracks(page(3, "middle"), 2, "middle", false) { number ->
            calls += number
            when (number) {
                0 -> page(1, "first")
                1 -> page(2, "previous")
                3 -> page(null, "next")
                else -> error("Unexpected page")
            }
        }
        assertEquals(listOf("middle"), selection.tracks.map(Track::id))
        assertTrue(calls.isEmpty())
        assertEquals(listOf("previous", "first"), selection.remaining!!.before!!.toList().flatten().map(Track::id))
        assertEquals(listOf("next"), selection.remaining.after!!.toList().flatten().map(Track::id))
        assertEquals(listOf(1, 0, 3), calls)
    }

    @Test fun playAllUsesFirstPlayablePageAndReusesTheVisiblePage() = runBlocking {
        val calls = mutableListOf<Int>()
        val selection = prepareCarTracks(page(null, "last"), 2, null, false) { number ->
            calls += number
            when (number) {
                0 -> page(1)
                1 -> page(2, "first")
                else -> error("The visible page should be reused")
            }
        }
        assertEquals(listOf("first"), selection.tracks.map(Track::id))
        assertEquals(listOf(0, 1), calls)
        assertNull(selection.remaining!!.before)
        assertEquals(listOf("last"), selection.remaining.after!!.toList().flatten().map(Track::id))
        assertEquals(listOf(0, 1), calls)
    }

    @Test fun voiceSearchPlaysOnlyTheSearchPage() = runBlocking {
        val selection = prepareCarTracks(page(1, "hit"), 0, "hit", true) { error("Search must not load another page") }
        assertEquals(listOf("hit"), selection.tracks.map(Track::id))
        assertNull(selection.remaining)
    }
}
