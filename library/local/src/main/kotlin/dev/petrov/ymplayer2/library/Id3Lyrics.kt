package dev.petrov.ymplayer2.library

import dev.petrov.ymplayer2.core.LyricLine
import dev.petrov.ymplayer2.core.SongLyrics
import dev.petrov.ymplayer2.core.parseSongLyrics
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/** Read the uncompressed lyrics frames of a normal ID3v2.3/v2.4 header. */
internal fun readId3Lyrics(source: InputStream): SongLyrics? {
    val input = DataInputStream(source.buffered())
    return try { readTagLyrics(input) } catch (_: EOFException) { null }
}

private fun readTagLyrics(input: DataInputStream): SongLyrics? {
    val header = ByteArray(10).also { input.readFully(it) }
    if (String(header, 0, 3, Charsets.US_ASCII) != "ID3" || header[5] != 0.toByte()) return null
    val version = header[3].toInt()
    if (version !in 3..4) return null
    var remaining = readNumber(header, 6, synchsafe = true).takeIf { it in 0L..(16L * 1024 * 1024) }?.toInt() ?: return null
    var plain: SongLyrics? = null
    val frame = ByteArray(10)
    while (remaining >= frame.size) {
        input.readFully(frame)
        if (frame[0] == 0.toByte()) break
        remaining -= frame.size
        val size = readNumber(frame, 4, synchsafe = version == 4).takeIf { it in 0L..remaining.toLong() }?.toInt() ?: break
        val id = String(frame, 0, 4, Charsets.US_ASCII)
        if (id in setOf("USLT", "SYLT") && frame[9] == 0.toByte() && size in 5..256 * 1024) {
            val bytes = ByteArray(size).also { input.readFully(it) }
            val lyrics = decodeLyricsFrame(bytes, id == "SYLT")
            if (lyrics is SongLyrics.Timed) return lyrics
            if (plain == null) plain = lyrics
        } else if (input.skipBytes(size) != size) break
        remaining -= size
    }
    return plain
}

private fun decodeLyricsFrame(bytes: ByteArray, synchronized: Boolean): SongLyrics? {
    val encoding = bytes[0].toInt()
    val description = if (synchronized) 6 else 4
    if (encoding !in 0..3 || bytes.size <= description) return null
    val width = if (encoding == 1 || encoding == 2) 2 else 1
    var cursor = textEnd(bytes, description, width)?.plus(width) ?: return null
    val utf16LittleEndian = encoding == 1 && (hasLittleEndianMark(bytes, description) || hasLittleEndianMark(bytes, cursor))
    val charset = when (encoding) {
        0 -> Charsets.ISO_8859_1
        1 -> if (utf16LittleEndian) Charsets.UTF_16LE else Charsets.UTF_16BE
        2 -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    if (!synchronized) return parseSongLyrics(String(bytes, cursor, bytes.size - cursor, charset).trimEnd('\u0000'))
    if (bytes[5].toInt() !in 0..1) return null
    val parts = mutableListOf<LyricLine>()
    while (cursor < bytes.size) {
        val end = textEnd(bytes, cursor, width) ?: break
        val stamp = end + width
        if (stamp > bytes.size - 4) break
        val text = String(bytes, cursor, end - cursor, charset).removePrefix("\uFEFF")
        parts += LyricLine(readNumber(bytes, stamp, synchsafe = false), text)
        cursor = stamp + 4
    }
    if (parts.none { it.text.isNotBlank() }) return null
    // Timestamp format 1 counts MPEG frames. Milliseconds can be shown directly.
    if (bytes[4] != 2.toByte()) return parseSongLyrics(parts.joinToString("\n", transform = LyricLine::text))
    val lines = parts.groupBy(LyricLine::positionMillis).toSortedMap().map { (position, sameTime) ->
        LyricLine(position, sameTime.joinToString("\n", transform = LyricLine::text).trim())
    }
    return SongLyrics.Timed(lines)
}

private fun textEnd(bytes: ByteArray, start: Int, width: Int): Int? =
    (start..bytes.size - width step width).firstOrNull { index ->
        bytes[index] == 0.toByte() && (width == 1 || bytes[index + 1] == 0.toByte())
    }

private fun hasLittleEndianMark(bytes: ByteArray, start: Int) =
    start + 1 < bytes.size && bytes[start] == 0xff.toByte() && bytes[start + 1] == 0xfe.toByte()

private fun readNumber(bytes: ByteArray, offset: Int, synchsafe: Boolean): Long {
    var number = 0L
    for (index in offset until offset + 4) {
        val byte = bytes[index].toInt() and 0xff
        if (synchsafe && byte > 127) return -1
        number = (number shl if (synchsafe) 7 else 8) + byte
    }
    return number
}
