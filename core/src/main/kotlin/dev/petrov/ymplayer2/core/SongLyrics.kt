package dev.petrov.ymplayer2.core

fun interface LyricsProvider {
    suspend fun load(profileId: String, track: Track): SongLyrics?
}

sealed interface SongLyrics {
    data class Plain(val text: String) : SongLyrics
    data class Timed(val lines: List<LyricLine>) : SongLyrics {
        fun lineAt(positionMillis: Long): Int {
            val index = lines.binarySearchBy(positionMillis, selector = LyricLine::positionMillis)
            return if (index >= 0) index else -index - 2
        }
    }
}

data class LyricLine(val positionMillis: Long, val text: String)

private val LRC_TIME = Regex("\\[(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?]")
private val LRC_METADATA = Regex("\\[([a-z]+):([^]]*)]", RegexOption.IGNORE_CASE)

/** Parse plain lyrics or LRC, including repeated timestamps and the file-wide offset. */
fun parseSongLyrics(raw: String): SongLyrics? {
    val timed = mutableListOf<LyricLine>()
    val plain = mutableListOf<String>()
    var offset = 0L
    for (line in raw.trimStart('\uFEFF').lineSequence()) {
        val content = line.trim()
        val metadata = LRC_METADATA.matchEntire(content)
        if (metadata != null) {
            if (metadata.groupValues[1].equals("offset", ignoreCase = true))
                offset = metadata.groupValues[2].trim().toIntOrNull()?.toLong() ?: offset
            continue
        }
        var endOfTimestamps = 0
        val times = mutableListOf<Long>()
        for (match in LRC_TIME.findAll(content)) {
            if (match.range.first != endOfTimestamps) break
            val seconds = match.groupValues[2].toInt()
            if (seconds >= 60) break
            val minutes = match.groupValues[1].toLong()
            val milliseconds = match.groupValues[3].padEnd(3, '0').toInt()
            times += (minutes * 60 + seconds) * 1000 + milliseconds
            endOfTimestamps = match.range.last + 1
        }
        if (times.isEmpty()) plain += line
        else times.forEach { timed += LyricLine(it, content.substring(endOfTimestamps).trim()) }
    }
    if (timed.any { it.text.isNotEmpty() }) {
        val lines = timed.groupBy { (it.positionMillis + offset).coerceAtLeast(0) }
            .toSortedMap().map { (position, sameTime) ->
                LyricLine(position, sameTime.map(LyricLine::text).distinct().joinToString("\n").trim())
            }
        return SongLyrics.Timed(lines)
    }
    return plain.joinToString("\n").trim().takeIf(String::isNotBlank)?.let { SongLyrics.Plain(it) }
}
