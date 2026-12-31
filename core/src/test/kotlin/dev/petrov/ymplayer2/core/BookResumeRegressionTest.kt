package dev.petrov.ymplayer2.core

import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BookResumeRegressionTest {
    private val owner = BookOwner("profile", "1")
    private var online = true
    private fun book(n: Int): AudiobookDetails {
        val b = Audiobook("$n", "Book $n", chapterCount = 3)
        return AudiobookDetails(b, (1..3).map { Track("yandex:$n$it:$n", "Part $it", "Reader", b.title,
            Source.YANDEX, 300, false, albumId = b.id) })
    }
    private val a = book(1)
    private val b = book(2)
    private var landing: BookContinuation? = BookContinuation(a.book, "11")
    private var server = mutableMapOf("11" to BookChapterPoint("11", 5, 300, false, 100))
    private var storage = BookListeningState(owner)
    private var reportError = false
    private val reports = mutableListOf<BookChapterPoint>()
    private val catalog = object : AudiobookApi {
        override suspend fun books(owner: BookOwner, query: String, page: Int) = error("no search")
        override suspend fun chapters(owner: BookOwner, id: String) = if (id == "1") a else b
    }
    private val data = object : BookListeningStorage {
        override fun load(owner: BookOwner) = storage
        override fun store(owner: BookOwner, before: BookListeningState, after: BookListeningState) { storage = after }
    }
    private val api = object : BookListeningApi {
        override suspend fun sync(owner: BookOwner, cursor: String?) = BookProgressPage("cursor", server.values.toList())
        override suspend fun lastBook(owner: BookOwner) = landing
        override suspend fun write(owner: BookOwner, point: BookChapterPoint) {
            server[point.id] = point.copy(pending = null, play = null)
        }
        override suspend fun report(owner: BookOwner, point: BookChapterPoint) {
            if (reportError) throw MusicException(MusicFailure.NETWORK)
            reports.add(point)
            val album = point.play!!.album
            landing = BookContinuation(catalog.chapters(owner, album).book, point.id)
        }
    }
    private fun TestScope.player() = BookListening(backgroundScope, data, api, catalog, { owner }, { online }, { 2000L })
        .also { it.bind(owner) }

    @Test fun firstResumeAfterReconnectFollowsConfirmedBook() = runTest {
        val reader = player()
        online = false
        reader.heard(owner, b.book, b.chapters.first(), 1, 25, false, false, false)
        assertTrue(reports.isEmpty())
        online = true
        val first = reader.resolve(owner, b, offline = true, followAccount = true)
        assertEquals("21", landing!!.trackId)
        assertEquals(25, server["21"]!!.seconds)
        val next = reader.resolve(owner, b, offline = true, followAccount = true)
        assertEquals("First=${first?.chapterId}, after second query=${next?.chapterId}, service=${landing?.trackId}",
            "yandex:21:2", first?.chapterId)
    }

    @Test fun recentAutoRefreshDoesNotDiscardAdditionalPages() = runTest {
        val api = object : AudiobookApi by catalog {
            override suspend fun recentlyPlayed(owner: BookOwner, page: Int) = RecentBooksPage(
                listOf(RecentBook(if(page == 0) a.book else b.book)), if (page == 0) 1 else null)
        }
        val shelf = BookShelf(api, backgroundScope)
        shelf.bind(owner)
        shelf.refreshRecent()
        runCurrent()
        shelf.refreshRecent(more=true)
        runCurrent()
        assertEquals(2, shelf.state.value.recent.size)
        shelf.refreshRecent()
        runCurrent()
        assertEquals("After timer refresh", 2, shelf.state.value.recent.size)
    }

    @Test fun olderFailedHistoryDoesNotReplaceNewerBookAfterRetry() = runTest {
        val reader = player()
        reportError = true
        reader.heard(owner, a.book, a.chapters.first(), 1, 16, false, false, false)
        runCurrent()
        assertTrue(reports.isEmpty())
        reportError = false
        reader.heard(owner, b.book, b.chapters.first(), 1, 27, false, false, false)
        runCurrent()
        assertEquals("21", landing?.trackId)
        assertEquals(listOf("11","21"),reports.map { it.id })
    }

    @Test fun pausedRewindIsNotCountedAsAnotherSession() = runTest {
        val reader = player()
        reader.heard(owner, a.book, a.chapters.first(), 1, 3, true, false, false)
        runCurrent()
        reader.heard(owner, a.book, a.chapters.first(), 1, 9, false, false, false)
        runCurrent()
        reader.heard(owner, a.book, a.chapters.first(), 1, 4, false, false, false)
        runCurrent()
        assertEquals(4, server["11"]!!.seconds)
        assertEquals(1,reports.map { it.play!!.playId }.distinct().size)
    }
}
