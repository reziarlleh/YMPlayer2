package dev.petrov.ymplayer2

import dev.petrov.ymplayer2.core.*

/** Isolated test catalog. The audio resolver in OnlineHarness uses only the SAF test recordings. */
class BookFixture : AudiobookApi, BookListeningApi {
    val remote = mutableMapOf<BookOwner, MutableMap<String, BookChapterPoint>>()
    val sent = mutableListOf<BookChapterPoint>()
    val reported = mutableListOf<BookChapterPoint>()
    override suspend fun report(owner: BookOwner, point: BookChapterPoint) { reported += point }
    var recent = emptyList<RecentBook>()
    override suspend fun recentlyPlayed(owner: BookOwner, page: Int) = RecentBooksPage(recent)
    var continuation: BookContinuation? = null
    var progressGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    override suspend fun sync(owner: BookOwner, cursor: String?): BookProgressPage {
        progressGate?.await()
        return BookProgressPage("fixture", remote[owner].orEmpty().values.toList())
    }
    override suspend fun write(owner: BookOwner, point: BookChapterPoint) {
        sent += point
        remote.getOrPut(owner) { mutableMapOf() }[point.id] = point.copy(pending = null, play = null)
    }
    override suspend fun lastBook(owner: BookOwner) = continuation

    val requests = mutableListOf<Pair<String, Int>>()
    var fail: MusicFailure? = null
    var source: AudiobookApi? = null
    var cover: String? = null
    val first = Audiobook("71", "Путешествие по островам", "Мария Иванова", chapterCount = 3, year = 2024)
    val second = Audiobook("72", "Загадка маяка", "Иван Смирнов", chapterCount = 3, year = 2025)
    val third = Audiobook("73", "Третья книга", "Алексей Петров", chapterCount = 3, year = 2023)
    val shelf = listOf(first, second)
    val favorites = mutableMapOf<BookOwner, MutableSet<String>>()
    override suspend fun browse(owner: BookOwner, genre: BookGenre?): AudiobookPage {
        source?.let { return it.browse(owner, genre) }
        return books(owner, "", 0).copy(books = if (genre == null) shelf else listOf(second),
            genres = listOf(BookGenre("mystery", "Детективы")))
    }
    override suspend fun shelf(owner: BookOwner): List<Audiobook> {
        fail?.let { throw MusicException(it) }
        // A public catalog probe is anonymous. Account likes always belong to this fixture.
        return shelf.filter { it.id in favorites[owner].orEmpty() }
    }
    override suspend fun favorite(owner: BookOwner, id: String, add: Boolean) {
        fail?.let { throw MusicException(it) }
        check(source == null)
        val ids = favorites.getOrPut(owner) { mutableSetOf() }
        if (add) ids.add(id) else ids.remove(id)
    }
    override suspend fun books(owner: BookOwner, query: String, page: Int): AudiobookPage {
        requests += query to page
        fail?.let { throw MusicException(it) }
        source?.let { return it.books(owner, query, page) }
        return AudiobookPage(shelf.filter { it.title.contains(query, true) || it.credits.contains(query, true) })
    }
    override suspend fun chapters(owner: BookOwner, id: String): AudiobookDetails {
        fail?.let { throw MusicException(it) }
        source?.let { return it.chapters(owner, id) }
        return details((shelf + third).first { it.id == id })
    }
    fun details(book: Audiobook) = AudiobookDetails(book.copy(artwork = cover), (1..3).map { number ->
        val raw = (when (book.id) { first.id -> 10; second.id -> 20; else -> 30 }) + number
        Track("yandex:$raw:${book.id}", "Часть $number", book.credits, book.title, Source.YANDEX,
            30, offline = false, albumId = book.id)
    }, "Тестовое издание для проверки оглавления.", true)
}
