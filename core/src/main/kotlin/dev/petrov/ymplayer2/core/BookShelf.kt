package dev.petrov.ymplayer2.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class CurrentBookCache(
    val enabled: Boolean = false, val book: Audiobook? = null, val chapter: String? = null,
    val ready: AudiobookDetails? = null, val issue: BookDownloadIssue? = null,
    val previous: Audiobook? = null, val previousReady: AudiobookDetails? = null,
) {
    fun contains(id: String) = enabled && (book?.id == id || previous?.id == id)
    fun cached(id: String): AudiobookDetails? = if (!enabled) null else
        ready?.takeIf { it.book.id == id } ?: previousReady?.takeIf { it.book.id == id }
}

data class BookDownloadsState(
    val owner: BookOwner? = null,
    val ready: Map<String, AudiobookDetails> = emptyMap(),
    val pending: List<Audiobook> = emptyList(),
    val active: String? = null, val done: Int = 0, val total: Int = 0,
    val auto: Boolean = false, val waiting: Boolean = false, val paused: Boolean = false,
    val favorites: List<Audiobook>? = null, val folder: BookFolder = BookFolder(),
    val current: CurrentBookCache = CurrentBookCache(), val cachingCurrent: Boolean = false,
    val failed: Map<String, BookDownloadIssue> = emptyMap(),
) {
    fun forOwner(key: BookOwner) = takeIf { owner == key }
    fun requested(id: String) = id in ready || pending.any { it.id == id }
    fun cached(id: String) = current.cached(id) ?: ready[id]
}

data class BookFolder(val label: String? = null, val moving: Boolean = false,
    val moved: Int = 0, val count: Int = 0, val issue: BookDownloadIssue? = null)

enum class BookDownloadIssue { ACCESS, SPACE, NETWORK, STORAGE, INCOMPLETE }

interface BookDownloads {
    val accountShelf: BookShelf? get() = null
    val state: StateFlow<BookDownloadsState>
    fun cacheCurrent(owner: BookOwner, enabled: Boolean)
    fun listening(owner: BookOwner, book: Audiobook, chapter: String)
    fun automatic(owner: BookOwner, enabled: Boolean)
    fun refresh(owner: BookOwner, favorites: List<Audiobook>)
    fun retry(owner: BookOwner)
    fun pause(owner: BookOwner)
    fun changeFolder(owner: BookOwner, uri: String?)
    fun folderError(owner: BookOwner)
    suspend fun audio(owner: BookOwner, book: String, track: String): String?
}

data class BookShelfState(
    val owner: BookOwner? = null, val liked: List<Audiobook>? = null,
    val busy: Boolean = false, val issue: MusicFailure? = null, val changeFailed: Boolean = false,
    val recent: List<RecentBook> = emptyList(), val nextRecent: Int? = null,
    val recentBusy: Boolean = false, val recentIssue: MusicFailure? = null,
)

/**
 * A single account feed for the UI and the offline worker. Only a complete response from
 * Yandex determines membership and order. A local file or playback mark cannot add a book.
 */
class BookShelf(
    private val api: AudiobookApi, private val scope: CoroutineScope,
    private val onSnapshot: (BookOwner, List<Audiobook>) -> Unit = { _, _ -> },
) {
    private val mutable = MutableStateFlow(BookShelfState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var recentJob: Job? = null
    private var recentPages = 0

    fun bind(owner: BookOwner?) {
        if (state.value.owner == owner) return
        job?.cancel()
        recentJob?.cancel()
        recentPages = 0
        mutable.value = BookShelfState(owner)
    }

    fun restore(owner: BookOwner, snapshot: List<Audiobook>?) {
        val before = state.value
        if (before.owner == owner && before.liked == null && snapshot != null)
            mutable.value = before.copy(liked = snapshot)
    }

    fun refresh(force: Boolean = false) {
        if (!force && state.value.liked != null) return
        request()
    }

    // Separate request and error state. A broken history page must not affect the liked snapshot.
    fun refreshRecent(more: Boolean = false) {
        val before = state.value
        val owner = before.owner ?: return
        if (before.recentBusy) return
        val page = if (more) before.nextRecent ?: return else 0
        mutable.value = before.copy(recentBusy = true, recentIssue = null)
        recentJob = scope.launch {
            try {
                // Refresh the expanded range atomically. A failed page keeps the old snapshot.
                val rows = if (more) before.recent.toMutableList() else mutableListOf()
                var next: Int? = page
                var loaded = if (more) recentPages else 0
                val target = if (more) loaded + 1 else recentPages.coerceAtLeast(1)
                while (loaded < target) {
                    val index = next ?: break
                    val result = api.recentlyPlayed(owner, index)
                    ensureActive()
                    if (state.value.owner != owner) return@launch
                    rows.addAll(result.items)
                    next = result.nextPage?.takeIf { it > index }
                    loaded++
                }
                recentPages = loaded
                mutable.value = state.value.copy(recent = rows, nextRecent = next, recentBusy = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureActive()
                if (state.value.owner == owner) mutable.value = state.value.copy(recentBusy = false,
                    recentIssue = (e as? MusicException)?.failure ?: MusicFailure.RESPONSE)
            }
        }
    }

    fun toggle(book: Audiobook) {
        val liked = state.value.liked ?: return
        request(book.id, add = liked.none { it.id == book.id })
    }

    private fun request(id: String? = null, add: Boolean = false) {
        val before = state.value
        val owner = before.owner ?: return
        if (before.busy) return
        mutable.value = before.copy(busy = true, issue = null, changeFailed = false)
        job = scope.launch {
            try {
                if (id != null) {
                    api.favorite(owner, id, add)
                    ensureActive()
                }
                val books = api.shelf(owner)
                ensureActive()
                if (mutable.value.owner != owner) return@launch
                // A successful POST does not describe the rest of the shelf or its order.
                val confirmed = id == null || books.any { it.id == id } == add
                mutable.value = mutable.value.copy(liked = books, busy = false,
                    issue = if (confirmed) null else MusicFailure.RESPONSE, changeFailed = !confirmed)
                onSnapshot(owner, books)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureActive()
                if (mutable.value.owner == owner) mutable.value = mutable.value.copy(busy = false,
                    issue = (e as? MusicException)?.failure ?: MusicFailure.RESPONSE, changeFailed = id != null)
            }
        }
    }
}

enum class BookOrder { ORIGINAL, POPULAR, NEWEST, OLDEST, TITLE }
enum class ChapterFilter { ALL, ONE, MANY }

data class BookFilter(val order: BookOrder = BookOrder.ORIGINAL,
    val chapters: ChapterFilter = ChapterFilter.ALL, val year: Int? = null) {
    fun apply(books: List<Audiobook>): List<Audiobook> {
        val matches = books.filter { book ->
            (year == null || book.year == year) && when (chapters) {
                ChapterFilter.ALL -> true
                ChapterFilter.ONE -> book.chapterCount == 1
                ChapterFilter.MANY -> book.chapterCount > 1
            }
        }
        return when (order) {
            BookOrder.ORIGINAL -> matches
            BookOrder.POPULAR -> matches.sortedByDescending { it.likes }
            BookOrder.NEWEST -> matches.sortedByDescending { it.year }
            BookOrder.OLDEST -> matches.sortedBy { it.year ?: Int.MAX_VALUE }
            BookOrder.TITLE -> matches.sortedBy { it.title.lowercase() }
        }
    }
}
