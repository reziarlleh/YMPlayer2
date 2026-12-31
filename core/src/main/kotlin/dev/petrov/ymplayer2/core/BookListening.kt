package dev.petrov.ymplayer2.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Yandex identifies a stream by the chapter's track ID, independently of its album. */
fun String.bookTrackId(): String = removePrefix("yandex:").substringBefore(':')

enum class ChapterEdit { POSITION, FINISHED, UNFINISHED }

data class BookChapterPoint(
    val id: String, val seconds: Int, val length: Int, val finished: Boolean, val updatedAt: Long,
    val pending: ChapterEdit? = null,
    val play: BookPlaybackEvent? = null,
)

data class BookProgressPage(val cursor: String, val points: List<BookChapterPoint>)
data class BookContinuation(val book: Audiobook, val trackId: String?)

interface BookListeningApi {
    suspend fun sync(owner: BookOwner, cursor: String?): BookProgressPage
    suspend fun write(owner: BookOwner, point: BookChapterPoint)
    suspend fun report(owner: BookOwner, point: BookChapterPoint) = Unit
    suspend fun lastBook(owner: BookOwner): BookContinuation?
}

data class BookListeningState(
    val owner: BookOwner? = null,
    val marks: List<BookMark> = emptyList(),
    val points: Map<String, BookChapterPoint> = emptyMap(),
    val cursor: String? = null,
    val issue: MusicFailure? = null,
    val syncing: Boolean = false,
    /** Only the current edition returned by Yandex for this session. Never derived from local history. */
    val continuation: Audiobook? = null,
    val continuationTrack: String? = null,
    val continuationIssue: MusicFailure? = null,
    val historyIssue: MusicFailure? = null,
    /** Never persisted. Bookmarks from a cold start must wait for an account read or a confirmed offline file. */
    val received: Boolean = false,
    val failedRecent: RecentBook? = null,
) {
    fun point(chapter: Track): BookChapterPoint? {
        val id = chapter.id.bookTrackId()
        val synced = points[id]
        if (synced != null || received) return synced
        // A legacy Build 180 bookmark is usable only before the first full account read, while offline.
        val saved = chapter.albumId?.let(::mark)?.takeIf { it.chapterId == chapter.id } ?: return null
        return BookChapterPoint(id, saved.seconds, chapter.durationSeconds, saved.finished, saved.updatedAt)
    }
    fun mark(book: String): BookMark? = marks.firstOrNull { it.book.id == book }
    fun withMark(value: BookMark): BookListeningState {
        if (mark(value.book.id) == value) return this
        return copy(marks = (listOf(value) + marks.filterNot { it.book.id == value.book.id }).sortedByDescending { it.updatedAt })
    }

    /** A full read replaces acknowledged local data, even when the device clock was ahead of Yandex. */
    fun reconcile(details: AudiobookDetails, authoritative: Boolean = false): BookListeningState {
        val rows = details.chapters
        val old = mark(details.book.id)
        val hint = continuationTrack.takeIf { authoritative && continuation?.id == details.book.id }
        val known = rows.mapIndexedNotNull { i, track -> point(track)?.let { i to it } }
        if (known.isEmpty()) {
            val index = rows.indexOfFirst { it.id.bookTrackId() == hint }
            if (index >= 0) return withMark(BookMark(details.book, rows[index].id, index + 1, 0))
            return if (authoritative && old != null) copy(marks = marks - old) else this
        }
        val latest = known.maxBy { it.second.updatedAt }
        if (!authoritative && old != null && old.updatedAt >= latest.second.updatedAt) {
            val number = rows.indexOfFirst { it.id == old.chapterId } + 1
            return if (number > 0 && number != old.chapterNumber)
                withMark(old.copy(book = details.book, chapterNumber = number)) else this
        }
        val hinted = known.firstOrNull { it.second.id == hint && !it.second.finished }
        val unstarted = rows.indexOfFirst { it.id.bookTrackId() == hint && point(it) == null }
        val partial = known.filter { !it.second.finished && it.second.seconds > 0 }.maxByOrNull { it.second.updatedAt }
        val playing = when {
            latest.second.pending == ChapterEdit.POSITION && !latest.second.finished -> latest
            hinted != null -> hinted
            else -> partial
        }
        val allFinished = rows.all { point(it)?.finished == true }
        val start = when {
            allFinished -> rows.lastIndex
            unstarted >= 0 && latest.second.pending != ChapterEdit.POSITION -> unstarted
            playing != null -> playing.first
            !latest.second.finished -> latest.first
            else -> rows.indices.firstOrNull { it > latest.first && point(rows[it])?.finished != true }
                ?: rows.indices.first { point(rows[it])?.finished != true }
        }
        val selected = rows[start]
        val seconds = point(selected)?.seconds ?: 0
        return withMark(BookMark(details.book, selected.id, start + 1, seconds, allFinished, latest.second.updatedAt))
    }
}

interface BookListeningStorage {
    fun load(owner: BookOwner): BookListeningState
    fun store(owner: BookOwner, before: BookListeningState, after: BookListeningState)
}

/**
 * Single writer on the playback scope. Actions made offline retain their original time.
 * Network replies can update a bookmark, but can never start, seek or interrupt the player.
 */
class BookListening(
    private val scope: CoroutineScope,
    private val storage: BookListeningStorage,
    private val api: BookListeningApi?,
    private val catalog: AudiobookApi?,
    private val activeOwner: () -> BookOwner?,
    private val connected: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutable = MutableStateFlow(BookListeningState())
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var retry: Job? = null
    private var needsRead = false
    private var needsWrite = false
    private var opened: AudiobookDetails? = null
    private var continuationDetails: AudiobookDetails? = null
    private var lastFlush = 0L
    private val plays = BookPlaybackEvents()
    private var reportedPlay: String? = null
    private var lastFrame: Pair<String, Int>? = null
    private var held: String? = null

    fun bind(owner: BookOwner?) {
        if (state.value.owner == owner) return
        work?.cancel()
        retry?.cancel()
        work = null
        retry = null
        opened = null
        continuationDetails = null
        held = null
        reportedPlay = null
        plays.reset()
        lastFrame = null
        lastFlush = 0L
        previousTime = 0L
        needsRead = false
        needsWrite = false
        mutable.value = if (owner == null) BookListeningState() else storage.load(owner).copy(
            continuation = null, continuationTrack = null, received = false, syncing = false, issue = null)
        if (owner != null && state.value.points.values.any { it.pending != null || it.play != null }) request(read = true)
    }

    private fun allowed(owner: BookOwner): Boolean {
        if (activeOwner() != owner) return false
        bind(owner)
        return true
    }

    private fun update(next: BookListeningState) {
        val owner = next.owner ?: return
        val old = mutable.value
        if (old.owner != owner || old == next) return
        storage.store(owner, old, next)
        mutable.value = next
    }

    /** Show a failed resume on its history row without putting the music engine into an error state. */
    fun recentFailed(owner: BookOwner, recent: RecentBook, failure: MusicFailure) {
        if (activeOwner() == owner && state.value.owner == owner)
            mutable.value = state.value.copy(failedRecent = recent, continuationIssue = failure)
    }

    fun refresh(owner: BookOwner) {
        if (allowed(owner)) request(read = true)
    }

    /** Catalog Play without a restored queue uses only the edition returned by this account read. */
    suspend fun resolveContinuation(owner: BookOwner): BookStart? {
        if (!allowed(owner) || api == null) return null
        if (!state.value.syncing) request(read = true)
        work?.join()
        currentCoroutineContext().ensureActive()
        return accountStart(owner)
    }

    private fun accountStart(owner: BookOwner): BookStart? {
        val result = state.value
        if (result.owner != owner || activeOwner() != owner || !result.received || result.syncing ||
            result.issue != null || result.continuationIssue != null || !connected()) return null
        val details = continuationDetails?.takeIf { it.book.id == result.continuation?.id } ?: return null
        return details.start(result.mark(details.book.id))
    }

    fun opened(owner: BookOwner, details: AudiobookDetails) {
        if (!allowed(owner)) return
        opened = details
        val current = state.value
        if (current.received && !current.syncing && current.issue == null)
            update(current.reconcile(details, authoritative = true))
    }

    /** Used by the book screen, MediaSession and launch restore. Never start from a pre-request UI snapshot. */
    suspend fun resolve(owner: BookOwner, details: AudiobookDetails, selected: String? = null,
        offline: Boolean = false, followAccount: Boolean = false): BookStart? {
        if (!allowed(owner) || api == null) return null
        opened = details
        request(read = true)
        work?.join()
        currentCoroutineContext().ensureActive()
        val result = state.value
        if (result.owner != owner || activeOwner() != owner) return null
        val fresh = result.received && result.issue == null && connected()
        if (!fresh && !(offline && (result.issue == MusicFailure.NETWORK || !connected()))) return null
        // Only implicit Resume follows the account to another edition. An explicit selection always wins.
        val resume = fresh && followAccount && selected == null
        if (resume && result.continuationIssue != null) return null
        if (resume && result.continuation != null && result.continuation.id != details.book.id)
            return accountStart(owner)
        val positions = result.reconcile(details, authoritative = fresh)
        update(positions)
        val mark = positions.mark(details.book.id)
        // An empty landing block does not invalidate progress the service just supplied for
        // a restored queue. It cannot create a card or select an arbitrary local title.
        if (resume && result.continuation == null && (mark == null || mark.finished)) return null
        val target = details.start(mark, selected) ?: return null
        if (selected == null) return target
        val chapter = details.chapters.first { it.id == selected }
        val saved = positions.point(chapter)?.takeUnless { it.finished }?.seconds ?: 0
        return target.copy(seconds = saved.coerceIn(0, (chapter.durationSeconds - 1).coerceAtLeast(0)))
    }

    private var previousTime = 0L
    private fun eventTime() = maxOf(now(), previousTime + 1).also { previousTime = it }

    fun manual(owner: BookOwner, details: AudiobookDetails, chapter: Track, finished: Boolean) {
        if (!allowed(owner) || chapter.albumId != details.book.id || details.chapters.none { it.id == chapter.id }) return
        val old = state.value
        val id = chapter.id.bookTrackId()
        val edit = if (finished) ChapterEdit.FINISHED else ChapterEdit.UNFINISHED
        val time = eventTime()
        val point = BookChapterPoint(id, if (finished) chapter.durationSeconds else 0, chapter.durationSeconds, finished, time, edit)
        val before = old.mark(details.book.id)
        val next = old.copy(points = old.points + (id to point))
        // Toggling a different row must not move the listener away from a partially heard chapter.
        if (lastFrame?.first == id) held = id.takeIf { finished }
        if (before != null && !before.finished && before.chapterId != chapter.id && before.seconds > 0) {
            update(next)
        } else update(next.reconcile(details))
        request()
    }

    fun beginChapter(id: String) {
        if (held == id.bookTrackId()) held = null
        plays.reset()
        lastFrame = null
    }

    fun heard(owner: BookOwner, book: Audiobook, chapter: Track, number: Int, seconds: Int,
        playing: Boolean, completed: Boolean, lastChapter: Boolean, following: Track? = null) {
        if (!allowed(owner) || chapter.albumId != book.id || !chapter.available) return
        val id = chapter.id.bookTrackId()
        val duration = chapter.durationSeconds.coerceAtLeast(0)
        val position = if (completed) duration else if (duration > 0) seconds.coerceIn(0, duration) else seconds.coerceAtLeast(0)
        val frame = id to position
        if (held == id && !completed) return
        if (held != id) held = null
        if (lastFrame == frame && playing == plays.active() && (!completed || state.value.points[id]?.finished == true)) {
            if (!playing && state.value.points[id]?.pending != null) request()
            return
        }
        val time = eventTime()
        val switched = lastFrame?.first != id
        if (switched) plays.reset()
        // A seek after Pause changes progress only. Preserve any unacknowledged end event.
        val report = if (!playing && !completed && !switched && !plays.active()) state.value.points[id]?.play
            else plays.sample(book.id, position, time, playing, completed)
        lastFrame = frame
        val edition = opened?.book?.takeIf { it.id == book.id } ?: book
        val mark = if (completed && !lastChapter && following != null && following.albumId == book.id)
            BookMark(edition, following.id, number + 1, 0, false, time)
        else BookMark(edition, chapter.id, number, position, completed && lastChapter, time)
        val point = BookChapterPoint(id, position, duration, completed, time, ChapterEdit.POSITION, report)
        val old = state.value
        update(old.copy(points = old.points + (id to point),
            continuationTrack = old.continuationTrack.takeUnless { old.continuation?.id == book.id }).withMark(mark))
        if (!playing || completed || switched || time - lastFlush >= 20_000L) {
            lastFlush = time
            request()
        }
    }

    fun flush() {
        if (state.value.points.values.any { it.pending != null || it.play != null }) request()
    }

    fun reconnect() {
        if (state.value.issue != null || state.value.points.values.any { it.pending != null || it.play != null }) request(read = true)
    }

    private fun request(read: Boolean = false) {
        val owner = state.value.owner ?: return
        val service = api ?: return
        if (activeOwner() != owner) return
        needsRead = needsRead || read
        needsWrite = true
        if (!connected()) {
            needsRead = true
            mutable.value = state.value.copy(issue = MusicFailure.NETWORK, syncing = false, continuation = null, continuationTrack = null)
            return
        }
        if (read) mutable.value = state.value.copy(syncing = true)
        if (work?.isActive == true || !read && retry?.isActive == true) return
        retry?.cancel()
        work = scope.launch(start = CoroutineStart.LAZY) {
            try {
                while (needsRead || needsWrite) {
                    val pull = needsRead
                    needsRead = false
                    needsWrite = false
                    if (pull) {
                        mutable.value = state.value.copy(syncing = true)
                        // A delta cannot disprove an old bookmark, a reset chapter or a fast device clock.
                        // Read the current title last, including when Play arrived during account startup.
                        val progress = try { Result.success(service.sync(owner, null)) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { Result.failure(e) }
                        ensureActive()
                        if (activeOwner() != owner) return@launch
                        // Keep a readable account card even if the progress endpoint failed.
                        if (progress.isFailure) readContinuation(owner, service, reconcile = false)
                        val page = progress.getOrThrow()
                        ensureActive()
                        if (activeOwner() != owner) return@launch
                        val old = state.value
                        val points = page.points.associateByTo(mutableMapOf()) { it.id }
                        // Only unsent actions can compete with the server, never an acknowledged bookmark.
                        for ((id, local) in old.points) {
                            val remote = points[id]
                            if (local.pending != null && (remote?.updatedAt ?: Long.MIN_VALUE) < local.updatedAt) {
                                points[id] = local
                            } else if (local.play != null && remote != null && remote.updatedAt <= local.updatedAt &&
                                remote.seconds == local.seconds && remote.finished == local.finished) {
                                // Progress succeeded, but delivery of the same listening event was interrupted.
                                points[id] = remote.copy(play = local.play)
                            }
                        }
                        val marks = old.marks.mapNotNull { mark ->
                            val point = points[mark.chapterId.bookTrackId()] ?: return@mapNotNull null
                            mark.copy(seconds = point.seconds, updatedAt = point.updatedAt,
                                finished = point.finished && mark.chapterNumber == mark.book.chapterCount)
                        }
                        update(old.copy(points = points, marks = marks, cursor = page.cursor,
                            issue = null, received = true))
                    }
                    val pending = state.value.points.values.filter { it.pending != null || it.play != null }
                        .sortedBy { it.updatedAt }
                    var historyIssue: MusicFailure? = null
                    for (point in pending) {
                        if (activeOwner() != owner) return@launch
                        if (state.value.points[point.id] != point) continue
                        if (point.pending != null) {
                            service.write(owner, point)
                            ensureActive()
                            if (activeOwner() != owner) return@launch
                            acknowledge(point, point.copy(pending = null))
                        }
                        // Only the start and end use /plays. The intervening checkpoints update progress.
                        val play = point.play ?: continue
                        if (play.paused || point.finished || reportedPlay != play.playId) {
                            try {
                                service.report(owner, point)
                                ensureActive()
                                if (activeOwner() != owner) return@launch
                                reportedPlay = play.playId
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                ensureActive()
                                historyIssue = (e as? MusicException)?.failure ?: MusicFailure.RESPONSE
                                continue
                            }
                        }
                        acknowledge(point.copy(pending = null), point.copy(pending = null, play = null))
                    }
                    // The service can change lastBook as soon as it accepts offline reports.
                    // Read it once, after sending only the edits that survived the server merge.
                    if (pull) {
                        readContinuation(owner, service, reconcile = true)
                        if (activeOwner() != owner) return@launch
                    }
                    mutable.value = state.value.copy(issue = null, historyIssue = historyIssue, syncing = needsRead)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) {
                ensureActive()
                if (state.value.owner != owner) return@launch
                val issue = (e as? MusicException)?.failure ?: MusicFailure.RESPONSE
                mutable.value = state.value.copy(issue = issue, syncing = false)
                needsRead = true
                if (issue == MusicFailure.NETWORK && connected()) retry = scope.launch {
                    delay(30_000)
                    retry = null
                    if (activeOwner() == owner && connected()) request(read = true)
                }
            }
        }
        work?.start()
    }

    private fun acknowledge(before: BookChapterPoint, after: BookChapterPoint) {
        val latest = state.value
        if (latest.points[before.id] == before) update(latest.copy(points = latest.points + (before.id to after)))
    }

    private suspend fun readContinuation(owner: BookOwner, service: BookListeningApi, reconcile: Boolean) {
        var error: MusicFailure? = null
        val current = try { service.lastBook(owner) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            error = (e as? MusicException)?.failure ?: MusicFailure.RESPONSE
            null
        }
        currentCoroutineContext().ensureActive()
        if (activeOwner() != owner || state.value.owner != owner) return
        mutable.value = state.value.copy(continuation = current?.book, continuationTrack = current?.trackId,
            continuationIssue = error, failedRecent = null)
        if (reconcile) {
            opened?.let { update(state.value.reconcile(it, authoritative = true)) }
            refreshContinuation(owner, current)
        }
    }

    private suspend fun refreshContinuation(owner: BookOwner, current: BookContinuation?) {
        continuationDetails = continuationDetails?.takeIf { it.book.id == current?.book?.id }
        if (current == null) return
        // Use only the edition identified by the service, even if its contents are unavailable.
        val details = opened?.takeIf { it.book.id == current.book.id } ?: continuationDetails
            ?: try { catalog?.chapters(owner, current.book.id) ?: return }
            catch (e: CancellationException) { throw e }
            catch (e: MusicException) {
                if (activeOwner() == owner) mutable.value = state.value.copy(continuationIssue = e.failure)
                return
            }
        currentCoroutineContext().ensureActive()
        if (activeOwner() != owner || details.book.id != current.book.id) return
        continuationDetails = details
        update(state.value.reconcile(details, authoritative = true))
    }
}
