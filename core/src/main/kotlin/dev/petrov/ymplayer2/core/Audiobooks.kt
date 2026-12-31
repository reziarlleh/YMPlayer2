package dev.petrov.ymplayer2.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class BookOwner(val profileId: String, val accountId: String)

fun AccountAuthState.bookOwner(): BookOwner? {
    val id = account?.id?.takeIf(String::isNotBlank) ?: return null
    return if (phase == AuthPhase.SIGNED_IN) BookOwner(profileId, id) else null
}

data class Audiobook(
    val id: String, val title: String, val credits: String = "", val artwork: String? = null,
    val chapterCount: Int = 0, val year: Int? = null, val likes: Long = 0,
)

data class BookGenre(val id: String, val title: String)
data class AudiobookPage(val books: List<Audiobook>, val nextPage: Int? = null,
    val genres: List<BookGenre> = emptyList())
data class BookMark(
    val book: Audiobook, val chapterId: String, val chapterNumber: Int, val seconds: Int,
    val finished: Boolean = false, val updatedAt: Long = 0,
)

data class AudiobookDetails(
    val book: Audiobook, val chapters: List<Track>, val description: String = "",
    val needsBookOption: Boolean = false,
) {
    /** A missing or replaced chapter must never inherit another chapter's timestamp. */
    fun start(mark: BookMark? = null, selected: String? = null): BookStart? {
        val saved = mark?.takeIf { selected == null && !it.finished && it.book.id == book.id }
        val target = selected ?: saved?.chapterId
        val chapter = if (target != null) chapters.firstOrNull { it.id == target && it.available }
            else chapters.firstOrNull(Track::available)
        chapter ?: return null
        val seconds = (saved?.seconds ?: 0).coerceIn(0, (chapter.durationSeconds - 1).coerceAtLeast(0))
        return BookStart(this, chapter.id, seconds, selected != null)
    }
}

data class BookStart(val details: AudiobookDetails, val chapterId: String, val seconds: Int, val explicitChapter: Boolean = false)
data class BookOrigin(val id: String, val accountId: String)

interface AudiobookPlayback {
    /** The music screen never consumes the active book queue. */
    val musicPlayer: PlaybackController
    val bookListening: BookListening
    fun bookmarks(owner: BookOwner): Flow<List<BookMark>>
    fun playBook(owner: BookOwner, start: BookStart)
    fun continueBook(owner: BookOwner, recent: RecentBook? = null)
    suspend fun refreshBookSession(owner: BookOwner)
}

/** Yandex history is chapter based. It has no effect on shelf membership or downloads. */
data class RecentBook(val book: Audiobook, val chapterId: String? = null,
    val chapterTitle: String = "", val durationSeconds: Int = 0)
data class RecentBooksPage(val items: List<RecentBook>, val nextPage: Int? = null)

interface AudiobookApi {
    suspend fun browse(owner: BookOwner, genre: BookGenre?): AudiobookPage = books(owner, "", 0)
    suspend fun recentlyPlayed(owner: BookOwner, page: Int): RecentBooksPage = RecentBooksPage(emptyList())
    suspend fun shelf(owner: BookOwner): List<Audiobook> = throw MusicException(MusicFailure.UNAVAILABLE)
    suspend fun favorite(owner: BookOwner, id: String, add: Boolean) { throw MusicException(MusicFailure.UNAVAILABLE) }
    suspend fun books(owner: BookOwner, query: String, page: Int): AudiobookPage
    suspend fun chapters(owner: BookOwner, id: String): AudiobookDetails
}

data class BookCatalogState(
    val owner: BookOwner? = null, val query: String = "", val books: List<Audiobook> = emptyList(),
    val nextPage: Int? = null, val selected: Audiobook? = null, val details: AudiobookDetails? = null,
    val loading: Boolean = false, val issue: MusicFailure? = null, val loaded: Boolean = false,
    val genres: List<BookGenre> = emptyList(), val genre: BookGenre? = null,
)

/** A screen-scoped cursor. No mutation of the music browser, search history or playback lookup cache. */
class BookCatalog(private val api: AudiobookApi, private val scope: CoroutineScope,
    val downloads: BookDownloads? = null) {
    val shelf = downloads?.accountShelf ?: BookShelf(api, scope) { owner, books -> downloads?.refresh(owner, books) }
    private val mutable = MutableStateFlow(BookCatalogState())
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var job: Job? = null

    fun bind(owner: BookOwner?) {
        if (owner == state.value.owner) return
        cancel()
        if (downloads?.accountShelf == null) shelf.bind(owner)
        mutable.value = BookCatalogState(owner = owner)
    }

    fun show(owner: BookOwner, restore: Audiobook? = null) {
        bind(owner)
        val s = state.value
        if (!s.loading && !s.loaded && s.selected == null && s.issue == null) {
            if (restore != null) open(restore) else load(0)
        }
    }

    fun browse(genre: BookGenre?) {
        val s = state.value
        if (s.owner == null) return
        cancel()
        mutable.value = BookCatalogState(owner = s.owner, genre = genre, genres = s.genres)
        load(0)
    }

    fun search(query: String, debounce: Boolean = true) {
        val s = state.value
        val text = query.take(200)
        if (s.owner == null || s.query == text && s.selected == null) return
        cancel()
        mutable.value = BookCatalogState(owner = s.owner, query = text, genres = s.genres)
        load(0, debounce && text.isNotBlank())
    }

    fun more() {
        val s = state.value
        if (s.selected == null && !s.loading) s.nextPage?.let { load(it) }
    }

    fun retry() {
        val s = state.value
        if (!s.loading) s.selected?.let(::open) ?: load(s.nextPage ?: 0)
    }

    fun open(book: Audiobook) {
        val s = state.value
        val owner = s.owner ?: return
        request(s.copy(selected = book, details = null)) {
            val offline = downloads?.state?.value?.forOwner(owner)?.cached(book.id)
            val details = offline ?: api.chapters(owner, book.id)
            if (details.book.id != book.id) throw MusicException(MusicFailure.RESPONSE)
            // Search and contents may use different Yandex image hosts for the very same edition.
            val artwork = if (offline != null) offline.book.artwork else
                book.artwork?.takeIf { it.startsWith("https://") } ?: details.book.artwork
            copy(details = details.copy(book = details.book.copy(artwork = artwork,
                credits = details.book.credits.ifBlank { book.credits })))
        }
    }

    fun back() {
        if (state.value.selected == null) return
        cancel()
        mutable.value = state.value.copy(selected = null, details = null, loading = false, issue = null)
        if (!state.value.loaded) load(0)
    }

    private fun load(page: Int, debounce: Boolean = false) {
        val s = state.value
        val owner = s.owner ?: return
        request(s) {
            if (debounce) delay(350)
            if (query.isBlank() && page == 0) {
                val result = api.browse(owner, genre)
                return@request copy(books = result.books.distinctBy(Audiobook::id),
                    genres = if (genre == null) result.genres else genres,
                    nextPage = result.nextPage, loaded = true)
            }
            val editions = books.associateByTo(linkedMapOf(), Audiobook::id)
            var current = page
            var next: Int?
            // One edition can occupy several consecutive pages of matching chapters.
            do {
                val result = api.books(owner, query.trim(), current)
                result.books.forEach { editions.putIfAbsent(it.id, it) }
                next = result.nextPage?.takeIf { it > current && it <= 1000 }
                current = next ?: break
            } while (editions.size == books.size && current - page < 3)
            copy(books = editions.values.toList(), nextPage = next, loaded = true)
        }
    }

    private fun cancel() {
        generation++
        job?.cancel()
        job = null
    }

    private fun request(before: BookCatalogState, action: suspend BookCatalogState.() -> BookCatalogState) {
        cancel()
        val ticket = generation
        val snapshot = before.copy(loading = true, issue = null)
        mutable.value = snapshot
        job = scope.launch {
            val result = try { snapshot.action() }
            catch (e: CancellationException) { throw e }
            catch (e: MusicException) { snapshot.copy(issue = e.failure) }
            catch (_: Exception) { snapshot.copy(issue = MusicFailure.RESPONSE) }
            if (ticket == generation) mutable.value = result.copy(loading = false)
        }
    }
}
