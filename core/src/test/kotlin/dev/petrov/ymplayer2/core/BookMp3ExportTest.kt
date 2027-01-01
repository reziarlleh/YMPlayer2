package dev.petrov.ymplayer2.core

import org.junit.Assert.*
import org.junit.Test

class BookMp3ExportTest {
    private val owner = BookOwner("owner", "1")

    private fun edition(title: String, vararg labels: String): AudiobookDetails {
        val book = Audiobook("71", title, "Чтец", chapterCount = labels.size)
        return AudiobookDetails(book, labels.mapIndexed { i, label ->
            Track("yandex:" + (101 + i) + ":71", label, book.credits, title,
                Source.YANDEX, 30, offline = false, albumId = book.id)
        })
    }

    private fun export(details: AudiobookDetails) = BookMp3Export(owner, details, "Неизвестный автор")

    @Test fun separatesAuthorFromNarratorAndStripsOnlyTheEditionPrefix() {
        val name = "Джордж Мартин. «Рыцарь Семи Королевств»"
        val details = edition(name, "$name. Часть 1", "Рыцарь Семи Королевств. Часть 2", "Эпилог")
        val book = export(details)
        assertEquals("Джордж Мартин", book.authorFolder)
        assertEquals("Рыцарь Семи Королевств", book.bookFolder)
        assertEquals(listOf("01. Часть 1.mp3", "02. Часть 2.mp3", "03. Эпилог.mp3"),
            details.chapters.indices.map(book::fileName))
        assertEquals("Часть 1", book.track(0).title)
        assertEquals("Джордж Мартин", book.track(0).artist)
        assertEquals("Рыцарь Семи Королевств", book.track(0).album)
        assertEquals("Чтец", details.chapters.first().artist)
        assertEquals("01. Глава 1.mp3", export(edition("Михаил Булгаков. Мастер и Маргарита",
            "Мастер и Маргарита. Глава 1")).fileName(0))
    }

    @Test fun keepsContentsOrderAndMakesSafePathsForEveryLevel() {
        val book = export(edition("А. С. Пушкин. Сказки/Стихи", "01. Вступление", "Вступление", "Часть: 8/2", ""))
        assertEquals("А. С. Пушкин", book.authorFolder)
        assertEquals("Сказки_Стихи", book.bookFolder)
        assertEquals("01. Вступление.mp3", book.fileName(0))
        assertEquals("02. Вступление.mp3", book.fileName(1))
        assertEquals("03. Часть_ 8_2.mp3", book.fileName(2))
        assertEquals("04.mp3", book.fileName(3))
        val unknown = export(edition("Книга", *Array(105) { "Отрывок" }))
        assertEquals("Неизвестный автор", unknown.authorFolder)
        assertEquals("Книга", unknown.bookFolder)
        assertEquals("001. Отрывок.mp3", unknown.fileName(0))
        assertEquals("105. Отрывок.mp3", unknown.fileName(104))
        assertEquals((0..104).map(unknown::fileName), (0..104).map(unknown::fileName).sorted())
    }

    @Test fun neverSilentlyRenumbersAnIncompleteEditionOrDependsOnTheMusicTemplate() {
        val full = edition("Книга", "Первая", "Вторая")
        val first = full.chapters.first()
        assertFalse(full.copy(chapters = listOf(first)).completeContents())
        assertFalse(full.copy(chapters = listOf(first, first)).completeContents())
        assertFalse(full.copy(chapters = full.chapters.map { it.copy(available = false) }).completeContents())
        assertTrue(AudioExportRequest("owner", "Книга", book = export(full)).accepts("{bad}"))
        assertFalse(AudioExportRequest("owner", "Музыка", tracks = full.chapters).accepts("{bad}"))
    }
}
