package dev.petrov.ymplayer2.library

import dev.petrov.ymplayer2.core.LyricLine
import dev.petrov.ymplayer2.core.SongLyrics
import org.junit.Assert.*
import org.junit.Test

class Id3LyricsTest {
    @Test fun readsTheUtf16PlainFrame() {
        val payload = byteArrayOf(1) + "rus".toByteArray() + "\u0000".toByteArray(Charsets.UTF_16) +
            "Первая\nВторая".toByteArray(Charsets.UTF_16)
        assertEquals(SongLyrics.Plain("Первая\nВторая"), readId3Lyrics(tag("USLT", payload).inputStream()))
    }

    @Test fun readsMillisecondTimecodesAndIgnoresATruncatedFrame() {
        val payload = byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(2, 1, 0) +
            "First".toByteArray() + byteArrayOf(0, 0, 0, 3, 0xe8.toByte()) +
            "Second".toByteArray() + byteArrayOf(0, 0, 0, 7, 0xd0.toByte())
        val sample = tag("SYLT", payload)
        assertEquals(SongLyrics.Timed(listOf(LyricLine(1000, "First"), LyricLine(2000, "Second"))),
            readId3Lyrics(sample.inputStream()))
        assertNull(readId3Lyrics(sample.copyOf(sample.size - 2).inputStream()))
    }

    private fun tag(frame: String, payload: ByteArray): ByteArray {
        require(payload.size < 117)
        val header = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, (10 + payload.size).toByte())
        return header + frame.toByteArray() + byteArrayOf(0, 0, 0, payload.size.toByte(), 0, 0) + payload
    }
}
