package dev.petrov.ymplayer2.core

import org.junit.Assert.*
import org.junit.Test

class SongLyricsTest {
    @Test fun repeatedTimestampsOffsetAndSeekUseTheSortedTimeline() {
        val lyrics = parseSongLyrics("\uFEFF[ti:Fixture]\n[00:04.01][00:01.4] First\n[00:01.400] Translation\n[00:02.005]\n[offset:-250]") as SongLyrics.Timed
        assertEquals(listOf(1150L, 1755L, 3760L), lyrics.lines.map(LyricLine::positionMillis))
        assertEquals("First\nTranslation", lyrics.lines.first().text)
        assertEquals("", lyrics.lines[1].text)
        assertEquals(-1, lyrics.lineAt(1149))
        assertEquals(0, lyrics.lineAt(1150))
        assertEquals(2, lyrics.lineAt(3761))
    }

    @Test fun plainLyricsPreserveParagraphsAndOnlyMetadataIsEmpty() {
        assertEquals(SongLyrics.Plain("First\n\nSecond"), parseSongLyrics("[ar:Fixture]\nFirst\r\n\r\nSecond"))
        assertNull(parseSongLyrics("[ti:Fixture]\n[00:00.00]\n"))
    }
}
