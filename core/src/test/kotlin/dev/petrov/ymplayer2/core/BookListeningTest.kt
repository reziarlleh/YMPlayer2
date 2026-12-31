package dev.petrov.ymplayer2.core

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BookListeningTest {
    private val owner = BookOwner("owner", "1")
    private var active: BookOwner? = owner
    private var online = true
    private var time = 200L
    private val book = Audiobook("71", "Book", chapterCount = 3)
    private val rows = (1..3).map { Track("yandex:1$it:71", "Part $it", "Reader", "Book",
        Source.YANDEX, 300, false, albumId = book.id) }
    private val details = AudiobookDetails(book, rows)
    private val saved = mutableMapOf<BookOwner, BookListeningState>()
    private val disk = object : BookListeningStorage {
        override fun load(owner: BookOwner) = saved[owner] ?: BookListeningState(owner)
        override fun store(owner: BookOwner, before: BookListeningState, after: BookListeningState) {
            saved[owner] = after
        }
    }
    private val sent = mutableListOf<BookChapterPoint>()
    private var server = emptyList<BookChapterPoint>()
    private val cursors = mutableListOf<String?>()
    private val events = mutableListOf<BookChapterPoint>()
    private var rejectEvent = false
    private var delayWrite = false
    private var currentBook: BookContinuation? = BookContinuation(book, "13")
    private val api = object : BookListeningApi {
        override suspend fun sync(owner: BookOwner, cursor: String?): BookProgressPage {
            cursors += cursor
            return BookProgressPage("cursor", server)
        }
        override suspend fun write(owner: BookOwner, point: BookChapterPoint) {
            if (delayWrite) delay(500)
            sent += point
        }
        override suspend fun report(owner: BookOwner, point: BookChapterPoint) {
            if (rejectEvent) throw MusicException(MusicFailure.NETWORK)
            events += point
        }
        override suspend fun lastBook(owner: BookOwner) = currentBook
    }
    private val catalog = object : AudiobookApi {
        override suspend fun chapters(owner: BookOwner, id: String) = details
        override suspend fun books(owner: BookOwner, query: String, page: Int) = error("Not a search")
    }
    private fun TestScope.player() = BookListening(backgroundScope, disk, api, catalog, { active }, { online }, { time })
        .also { it.bind(owner) }
    private fun BookListening.pause(seconds: Int) = heard(owner, book, rows[2], 3, seconds, false, false, true)

    @Test fun emptyLandingAllowsRestoredServerPositionWithoutInventingACard() = runTest {
        currentBook = null
        server = listOf(BookChapterPoint("12", 28, 300, false, 35))
        val player = player()
        val resume = player.resolve(owner, details, followAccount = true)!!
        assertEquals("yandex:12:71", resume.chapterId)
        assertEquals(28, resume.seconds)
        assertNull(player.resolveContinuation(owner))
        assertNull(player.state.value.continuation)
        server = emptyList()
        assertNull(player.resolve(owner, details, followAccount = true))
        assertTrue(events.isEmpty())
    }

    @Test fun implicitResumeFollowsServerEvenWhenChosenChapterHasNoProgress() = runTest {
        val other = Audiobook("72", "Other")
        val parked = AudiobookDetails(other, listOf(rows.first().copy(id = "yandex:21:72", albumId = "72")))
        server = listOf(BookChapterPoint("12", 10, 300, false, 100),
            BookChapterPoint("21", 42, 300, false, 150))
        val player = player()
        val resume = player.resolve(owner, parked, followAccount = true)!!
        assertEquals("yandex:13:71", resume.chapterId)
        assertEquals(0, resume.seconds)
        val explicit = player.resolve(owner, parked, "yandex:21:72")!!
        assertEquals(42, explicit.seconds)
        assertEquals("yandex:21:72", explicit.chapterId)
        assertTrue(events.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun listeningHasOneStartAndOneEndAndSeeksAreNotListeningTime() = runTest {
        val player = player()
        fun frame(position: Int) = player.heard(owner, book, rows[2], 3, position, true, false, true)
        frame(4)
        runCurrent()
        time += 21_000
        frame(25)
        runCurrent()
        time += 1_000
        frame(135)
        player.pause(135)
        runCurrent()
        player.pause(135)
        player.manual(owner, details, rows.first(), true)
        runCurrent()
        assertEquals(2, events.size)
        val start = events.first().play!!
        val end = events.last().play!!
        assertEquals(start.playId, end.playId)
        assertEquals(4, start.start)
        assertEquals(21, end.heard)
        assertTrue(end.paused)
        assertNull(player.state.value.point(rows[2])!!.play)
    }

    @Test fun historyRetryAfterRestartNeverWritesAnAcknowledgedPositionTwice() = runTest {
        val player = player()
        rejectEvent = true
        player.pause(23)
        runCurrent()
        assertNull(player.state.value.point(rows[2])!!.pending)
        assertNotNull(player.state.value.point(rows[2])!!.play)
        assertEquals(MusicFailure.NETWORK, player.state.value.historyIssue)
        server = listOf(sent.single().copy(pending = null, play = null))
        rejectEvent = false
        val restored = player()
        runCurrent()
        assertEquals(sent.single().play, events.single().play)
        assertNull(restored.state.value.point(rows[2])!!.play)
        assertNull(restored.state.value.historyIssue)
    }

    @Test fun continueFromAnotherDeviceWithoutShelfThenRespectRewindAndSilentPause() = runTest {
        server = listOf(BookChapterPoint("11", 300, 300, true, 90), BookChapterPoint("12", 300, 300, true, 95),
            BookChapterPoint("13", 134, 300, false, 100))
        val player = player()
        player.refresh(owner)
        runCurrent()
        val mark = player.state.value.marks.single()
        assertEquals(rows[2].id, mark.chapterId)
        assertEquals(134, details.start(mark)!!.seconds)
        assertTrue(sent.isEmpty())
        player.pause(151)
        runCurrent()
        server = server.take(2) + BookChapterPoint("13", 24, 300, false, 250)
        player.refresh(owner)
        runCurrent()
        player.pause(151) // A passive checkpoint by the old engine must not undo a seek on another device.
        runCurrent()
        assertEquals(24, player.state.value.marks.single().seconds)
        assertEquals(listOf<String?>(null, null), cursors)
        assertEquals(151, sent.single().seconds)
        assertTrue(player.state.value.point(rows[0])!!.finished)
    }

    @Test fun onlyTheAccountChoosesTheContinuationEvenWhenAnotherBookmarkIsNewer() = runTest {
        val other = Audiobook("72", "Other", chapterCount = 2)
        val newer = BookMark(other, "yandex:22:72", 2, 17, updatedAt = 200)
        saved[owner] = BookListeningState(owner, listOf(newer))
        server = listOf(BookChapterPoint("13", 134, 300, false, 100))
        val player = player()
        player.refresh(owner)
        runCurrent()
        assertEquals(book, player.state.value.continuation)
        assertEquals(1, player.state.value.marks.size)
        assertNull(player.state.value.mark(other.id))
        currentBook = BookContinuation(other, "22")
        player.refresh(owner)
        runCurrent()
        assertEquals(other, player.state.value.continuation)
        currentBook = null
        player.refresh(owner)
        runCurrent()
        assertNull(player.state.value.continuation)
        assertEquals(134, player.state.value.mark(book.id)!!.seconds)
        assertNull(player.state.value.mark(other.id))
        assertTrue(sent.isEmpty())
    }

    @Test fun offlineEditsSurviveRestartAndNewerRemotePositionWinsBeforeUpload() = runTest {
        online = false
        val player = player()
        player.pause(125)
        player.manual(owner, details, rows[0], true)
        assertEquals(125, player.state.value.marks.single().seconds)
        assertTrue(sent.isEmpty())
        server = listOf(BookChapterPoint("13", 42, 300, false, 300))
        online = true
        val restored = player()
        runCurrent()
        assertEquals(42, restored.state.value.marks.single().seconds)
        assertEquals(ChapterEdit.FINISHED, sent.single().pending)
        assertEquals("11", sent.single().id)
        assertNull(restored.state.value.point(rows[0])!!.pending)
        assertNull(restored.state.value.point(rows[2])!!.pending)
    }

    @Test fun aSlowReplyDoesNotClearANewerManualChangeOrLeakToAnotherAccount() = runTest {
        val player = player()
        delayWrite = true
        player.manual(owner, details, rows[0], true)
        runCurrent()
        player.manual(owner, details, rows[0], false)
        advanceTimeBy(501)
        assertEquals(ChapterEdit.UNFINISHED, player.state.value.point(rows[0])!!.pending)
        active = BookOwner("owner", "2")
        player.bind(active)
        advanceTimeBy(1_000)
        assertTrue(player.state.value.marks.isEmpty())
        assertEquals(1, sent.size)
        assertEquals(ChapterEdit.UNFINISHED, saved[owner]!!.point(rows[0])!!.pending)
        active = owner
        player.bind(owner)
        advanceTimeBy(501)
        assertEquals(ChapterEdit.UNFINISHED, sent.last().pending)
        assertFalse(player.state.value.point(rows[0])!!.finished)
    }

    @Test fun confirmedAccountOverridesFastClockAndClearsMissingChapterAfterRestart() = runTest {
        val old = BookMark(book, rows[1].id, 2, 123, updatedAt = 9_999)
        saved[owner] = BookListeningState(owner, listOf(old),
            mapOf("12" to BookChapterPoint("12", 123, 300, false, 9_999)), cursor = "old")
        server = listOf(BookChapterPoint("12", 7, 300, false, 120), BookChapterPoint("13", 13, 300, false, 110))
        val player = player()
        assertEquals(rows[2].id, player.resolve(owner, details)!!.chapterId)
        assertEquals(13, player.state.value.marks.single().seconds)
        assertEquals(7, player.resolve(owner, details, rows[1].id)!!.seconds)
        currentBook = BookContinuation(book, "12")
        server = listOf(BookChapterPoint("12", 4, 300, false, 100))
        assertEquals(4, player.resolve(owner, details)!!.seconds)
        assertNull(player.state.value.point(rows[2]))
        currentBook = null
        server = emptyList()
        assertEquals(details.start(), player.resolve(owner, details))
        assertNull(saved[owner]!!.mark("71"))
        assertTrue(saved[owner]!!.points.isEmpty())
        assertTrue(cursors.all { it == null })
        assertTrue(sent.isEmpty())
    }

    @Test fun offlineRequiresLocalAudioAndUploadsTheActualNewPositionWhenReconnected() = runTest {
        saved[owner] = BookListeningState(owner, listOf(BookMark(book, rows[2].id, 3, 88, updatedAt = 100)))
        online = false
        val player = player()
        assertNull(player.resolve(owner, details))
        assertEquals(MusicFailure.NETWORK, player.state.value.issue)
        assertEquals(88, player.resolve(owner, details, offline = true)!!.seconds)
        player.pause(107)
        assertTrue(sent.isEmpty())
        server = listOf(BookChapterPoint("13", 88, 300, false, 100))
        online = true
        player.reconnect()
        runCurrent()
        assertEquals(107, sent.single().seconds)
        assertNull(player.state.value.point(rows[2])!!.pending)
    }

    @Test fun changingAnUnrelatedManualMarkKeepsTheServerPosition() = runTest {
        currentBook = BookContinuation(book, "12")
        server = listOf(BookChapterPoint("12", 244, 300, false, 130))
        val player = player()
        player.resolve(owner, details)
        player.manual(owner, details, rows.first(), true)
        player.opened(owner, details)
        assertEquals(244, player.state.value.mark(book.id)!!.seconds)
        player.manual(owner, details, rows[1], true)
        assertEquals(3, player.state.value.marks.single().chapterNumber)
        assertEquals(0, player.state.value.marks.single().seconds)
    }
}
