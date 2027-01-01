package dev.petrov.ymplayer2.core

/** The same complete, ordered edition is required for shelf storage and for a standalone copy. */
fun AudiobookDetails.completeContents(): Boolean =
    chapters.isNotEmpty() && (book.chapterCount <= 0 || chapters.size == book.chapterCount) &&
        chapters.all { it.available && it.source == Source.YANDEX && it.albumId == book.id } &&
        chapters.mapTo(hashSetOf()) { it.id }.size == chapters.size

/** The artists on a Yandex book can be narrators. Only split an author from the edition title. */
class BookMp3Export(val owner: BookOwner, val details: AudiobookDetails, unknownAuthor: String) {
    init { require(details.completeContents()) }

    private val edition = details.book.title.trim()
    private val separator = quotedWork.find(edition) ?: work.find(edition)
    private val author = separator?.let { edition.substring(0, it.range.first).trim() }
        .orEmpty().ifBlank { unknownAuthor }
    private val rawTitle = separator?.let { edition.substring(it.range.last + 1).trim() } ?: edition
    private val title = rawTitle.removeSurrounding("«", "»").removeSurrounding("“", "”")
        .removeSurrounding("\"").trim().ifBlank { details.book.id }
    val authorFolder = ExportFileName.safe(author)
    val bookFolder = ExportFileName.safe(title)
    private val prefixes = listOf(edition, rawTitle, title).distinct().sortedByDescending { it.length }

    private fun section(index: Int): String {
        val chapter = details.chapters[index]
        val text = chapter.title.trim().removeSuffix(".mp3")
        val prefix = prefixes.firstOrNull { name ->
            text.startsWith(name, ignoreCase = true) &&
                (text.length == name.length || text[name.length] in delimiters)
        }
        val label = text.drop(prefix?.length ?: 0).trimStart { it in delimiters }
        // An existing catalogue ordinal is redundant only if it is the same number.
        val match = ordinal.find(label)
        return when {
            label == chapter.id.substringAfter(':').substringBefore(':') -> ""
            match?.groupValues?.get(1)?.toIntOrNull() == index + 1 -> label.drop(match.range.last + 1)
            else -> label
        }
    }

    fun fileName(index: Int): String {
        val number = (index + 1).toString().padStart(details.chapters.size.toString().length.coerceAtLeast(2), '0')
        val label = section(index)
        return ExportFileName.safe(if (label.isBlank()) number else "$number. $label") + ".mp3"
    }

    /** Export metadata is never written back to the playback queue or the account. */
    fun track(index: Int): Track = details.chapters[index].copy(
        title = section(index).ifBlank { (index + 1).toString() },
        artist = author, album = title, artworkUri = details.book.artwork ?: details.chapters[index].artworkUri,
    )

    private companion object {
        const val delimiters = " \t\n\r.:–—-"
        val quotedWork = Regex("""(?:\.\s+|\s+[—–-]\s+)(?=[«“"])""")
        // Keep initials such as "А. С." together, including in unquoted album names.
        val work = Regex("""(?<=\p{L}\p{L})\.\s+(?=\S)|\s+[—–-]\s+(?=\S)""")
        val ordinal = Regex("""^(\d+)(?:[.)]\s+|\s+[—–-]\s+|$)""")
    }
}
