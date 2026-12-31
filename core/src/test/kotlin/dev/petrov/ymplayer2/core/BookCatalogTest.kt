package dev.petrov.ymplayer2.core

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BookCatalogTest {
    private val owner = BookOwner("profile", "11")
    private val book = Audiobook("1", "Book", chapterCount = 2)
    private val track = Track("yandex:2:1", "Two", "Reader", book.title, Source.YANDEX, 180, false, albumId = book.id)
    private val edition = AudiobookDetails(book, listOf(track.copy(id = "yandex:1:1", title = "One"), track))
    private val requests = mutableListOf<Pair<String, Int>>()
    private var response: suspend (String, Int) -> AudiobookPage = { _, _ -> AudiobookPage(listOf(book)) }
    private var chapters: suspend (String) -> AudiobookDetails = { edition }
    private val api = object : AudiobookApi {
        override suspend fun books(owner: BookOwner, query: String, page: Int): AudiobookPage {
            requests += query to page
            return response(query, page)
        }
        override suspend fun chapters(owner: BookOwner, id: String) = chapters(id)
    }

    @Test fun requestsOnlyWhenOpenedAndPreservesIndependentSearchOnBack() = runTest {
        val catalog = BookCatalog(api, backgroundScope)
        catalog.bind(owner)
        runCurrent()
        assertTrue(requests.isEmpty())
        catalog.show(owner)
        runCurrent()
        catalog.search("R")
        catalog.search("  Reader  ")
        advanceTimeBy(351)
        assertEquals(listOf("" to 0, "Reader" to 0), requests)
        catalog.open(book)
        runCurrent()
        assertEquals(edition, catalog.state.value.details)
        catalog.back()
        catalog.show(owner)
        runCurrent()
        assertNull(catalog.state.value.details)
        assertEquals("  Reader  ", catalog.state.value.query)
        assertEquals(listOf(book), catalog.state.value.books)
        assertEquals(2, requests.size)
    }

    @Test fun ignoresOldResultsAfterAnotherQueryAndAccountChange() = runTest {
        val handle = CompletableDeferred<Unit>()
        response = { query, _ ->
            if (query == "old") withContext(NonCancellable) { handle.await() }
            AudiobookPage(listOf(book.copy(title = query)))
        }
        val catalog = BookCatalog(api, backgroundScope)
        catalog.bind(owner)
        catalog.search("old", false)
        runCurrent()
        catalog.search("new", false)
        runCurrent()
        handle.complete(Unit)
        runCurrent()
        assertEquals("new", catalog.state.value.books.single().title)
        val delayed = CompletableDeferred<Unit>()
        chapters = { withContext(NonCancellable) { delayed.await() }; edition }
        catalog.open(book)
        runCurrent()
        val next = owner.copy(accountId = "12")
        catalog.bind(next)
        delayed.complete(Unit)
        runCurrent()
        assertEquals(BookCatalogState(owner = next), catalog.state.value)
        catalog.bind(null)
        catalog.search("ignored")
        runCurrent()
        assertEquals(BookCatalogState(), catalog.state.value)
    }

    @Test fun pagesOfRepeatedChaptersAreDeduplicatedAndBounded() = runTest {
        response = { _, page ->
            AudiobookPage(listOf(book, if (page < 4) book else book.copy(id = "2")), page + 1)
        }
        val catalog = BookCatalog(api, backgroundScope)
        catalog.show(owner)
        runCurrent()
        catalog.more()
        runCurrent()
        assertEquals(listOf(0, 1, 2, 3), requests.map { it.second })
        assertEquals(4, catalog.state.value.nextPage)
        catalog.more()
        runCurrent()
        assertEquals(listOf("1", "2"), catalog.state.value.books.map { it.id })
    }

    @Test fun retriesFailedPageAndFailedContentsWithoutLosingBooks() = runTest {
        response = { _, page ->
            if (page == 1) throw MusicException(MusicFailure.NETWORK)
            AudiobookPage(listOf(book), 1)
        }
        val catalog = BookCatalog(api, backgroundScope)
        catalog.show(owner)
        runCurrent()
        catalog.more()
        runCurrent()
        assertEquals(MusicFailure.NETWORK, catalog.state.value.issue)
        response = { _, _ -> AudiobookPage(listOf(book.copy(id = "3"))) }
        catalog.retry()
        runCurrent()
        assertEquals(1, requests.last().second)
        assertEquals(2, catalog.state.value.books.size)
        chapters = { edition.copy(book = book.copy(id = "wrong")) }
        catalog.open(book)
        runCurrent()
        assertEquals(MusicFailure.RESPONSE, catalog.state.value.issue)
        chapters = { edition }
        catalog.retry()
        runCurrent()
        assertEquals(edition, catalog.state.value.details)
        assertNull(catalog.state.value.issue)
    }

    @Test fun filtersKeepUnknownYearsLastAndNeverChangeTheServerOrder() {
        val books = listOf(book.copy(title = "В", likes = 5), book.copy(id = "2", year = 2025, chapterCount = 1, title = "Б"),
            book.copy(id = "3", year = 2023, likes = 11, title = "А"))
        fun ids(order: BookOrder) = BookFilter(order).apply(books).map { it.id }
        assertEquals(listOf("2", "3", "1"), ids(BookOrder.NEWEST))
        assertEquals(listOf("3", "2", "1"), ids(BookOrder.OLDEST))
        assertEquals(listOf("3", "1", "2"), ids(BookOrder.POPULAR))
        assertEquals(listOf("3", "2", "1"), ids(BookOrder.TITLE))
        assertEquals(listOf("1", "2", "3"), ids(BookOrder.ORIGINAL))
        assertEquals(listOf(books[1]), BookFilter(chapters = ChapterFilter.ONE, year = 2025).apply(books))
        assertEquals(listOf(books.first(), books.last()), BookFilter(chapters = ChapterFilter.MANY).apply(books))
        assertTrue(BookFilter(chapters = ChapterFilter.ONE, year = 2023).apply(books).isEmpty())
    }

    @Test fun recentPagesKeepServerOrderAndNeverDriveDownloadsOrCrossAccounts() = runTest {
        val liked = book.copy(id = "99")
        val snapshots = mutableListOf<List<Audiobook>>()
        var failHistory = false
        val source = object : AudiobookApi by api {
            override suspend fun shelf(owner: BookOwner) = listOf(liked)
            override suspend fun recentlyPlayed(owner: BookOwner, page: Int): RecentBooksPage {
                if (failHistory) throw MusicException(MusicFailure.NETWORK)
                val id = if (page == 0) track.id else edition.chapters.first().id
                return RecentBooksPage(listOf(RecentBook(book, id)), if (page == 0) 1 else null)
            }
        }
        val shelf = BookShelf(source, backgroundScope) { _, books -> snapshots += books }
        shelf.bind(owner)
        shelf.refresh()
        shelf.refreshRecent()
        runCurrent()
        shelf.refreshRecent(more = true)
        runCurrent()
        failHistory = true
        shelf.refreshRecent()
        runCurrent()
        assertEquals(MusicFailure.NETWORK, shelf.state.value.recentIssue)
        assertEquals(listOf(track.id, edition.chapters.first().id), shelf.state.value.recent.map { it.chapterId })
        assertEquals(listOf(liked), snapshots.single())
        assertEquals(listOf(liked), shelf.state.value.liked)
        shelf.bind(owner.copy(accountId = "2"))
        assertTrue(shelf.state.value.recent.isEmpty())
        assertNull(shelf.state.value.liked)
    }

    @Test fun shelfPreservesLastSuccessOnWriteFailureAndCannotLeakAcrossAccounts() = runTest {
        val gate = CompletableDeferred<Unit>()
        val changes = mutableListOf<Boolean>()
        val other = book.copy(id = "9876", title = "Added elsewhere")
        val snapshots = mutableListOf<List<Audiobook>>()
        val source = object : AudiobookApi by api {
            override suspend fun shelf(owner: BookOwner): List<Audiobook> {
                gate.await()
                return if (changes.isEmpty()) listOf(book) else listOf(other)
            }
            override suspend fun favorite(owner: BookOwner, id: String, add: Boolean) {
                changes.add(add)
                if (add) throw MusicException(MusicFailure.ACCESS)
            }
        }
        val shelf = BookShelf(source, backgroundScope) { _, books -> snapshots += books }
        shelf.bind(owner)
        shelf.refresh()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(book), shelf.state.value.liked)
        shelf.toggle(book)
        runCurrent()
        assertEquals(listOf(other), shelf.state.value.liked)
        shelf.toggle(book)
        runCurrent()
        assertEquals(listOf(false, true), changes)
        assertEquals(listOf(other), shelf.state.value.liked)
        assertEquals(listOf(listOf(book), listOf(other)), snapshots)
        assertEquals(MusicFailure.ACCESS, shelf.state.value.issue)
        shelf.bind(owner.copy(accountId = "12"))
        assertNull(shelf.state.value.liked)
    }

    @Test fun failedReadAfterUnlikeDoesNotInventAnEmptyShelfOrDeleteFiles() = runTest {
        var online = true
        var removed = false
        val saved = mutableListOf<List<Audiobook>>()
        val source = object : AudiobookApi by api {
            override suspend fun favorite(owner: BookOwner, id: String, add: Boolean) {
                assertFalse(add)
                removed = true
                online = false
            }
            override suspend fun shelf(owner: BookOwner): List<Audiobook> {
                if (!online) throw MusicException(MusicFailure.NETWORK)
                return if (removed) emptyList() else listOf(book)
            }
        }
        val shelf = BookShelf(source, backgroundScope) { _, books -> saved += books }
        shelf.bind(owner)
        shelf.refresh()
        runCurrent()
        shelf.toggle(book)
        runCurrent()
        assertTrue(removed)
        assertEquals(MusicFailure.NETWORK, shelf.state.value.issue)
        assertEquals(listOf(book), shelf.state.value.liked)
        assertEquals(listOf(listOf(book)), saved)
        online = true
        shelf.refresh(force = true)
        runCurrent()
        assertEquals(emptyList<Audiobook>(), shelf.state.value.liked)
        assertEquals(listOf(listOf(book), emptyList()), saved)
        shelf.restore(owner, listOf(book))
        assertEquals(emptyList<Audiobook>(), shelf.state.value.liked)
    }

    @Test fun cachedContentsOpenWithoutNetworkOnlyForTheirOwner() = runTest {
        val downloads = object : BookDownloads {
            override val state = kotlinx.coroutines.flow.MutableStateFlow(BookDownloadsState(owner, mapOf(book.id to edition)))
            override fun automatic(owner: BookOwner, enabled: Boolean) = Unit
            override fun pause(owner: BookOwner) = Unit
            override fun changeFolder(owner: BookOwner, uri: String?) = Unit
            override fun folderError(owner: BookOwner) = Unit
            override fun retry(owner: BookOwner) = Unit
            override fun refresh(owner: BookOwner, favorites: List<Audiobook>) = Unit
            override fun cacheCurrent(owner: BookOwner, enabled: Boolean) = Unit
            override fun listening(owner: BookOwner, book: Audiobook, chapter: String) = Unit
            override suspend fun audio(owner: BookOwner, book: String, track: String): String? = null
        }
        chapters = { throw MusicException(MusicFailure.NETWORK) }
        val catalog = BookCatalog(api, backgroundScope, downloads)
        catalog.bind(owner)
        catalog.open(book)
        runCurrent()
        assertEquals(edition, catalog.state.value.details)
        catalog.bind(owner.copy(profileId = "other"))
        catalog.open(book)
        runCurrent()
        assertNull(catalog.state.value.details)
        assertEquals(MusicFailure.NETWORK, catalog.state.value.issue)
    }

    @Test fun startUsesChapterIdentityAndExplicitChapterRestartsAtZero() {
        val mark = BookMark(book, track.id, 2, 33)
        assertEquals(33, edition.start(mark)?.seconds)
        assertEquals(179, edition.start(mark.copy(seconds = 2000))?.seconds)
        assertEquals(0, edition.start(mark, track.id)?.seconds)
        assertEquals(edition.chapters.first().id, edition.start(mark.copy(finished = true))?.chapterId)
        assertEquals(edition.chapters.first().id, edition.start(mark.copy(book = book.copy(id = "other")))?.chapterId)
        assertNull(edition.start(mark.copy(chapterId = "missing")))
        assertNull(edition.copy(chapters = listOf(track.copy(available = false))).start())
        assertNull(edition.copy(chapters = listOf(track.copy(available = false))).start(mark))
    }
}
