package dev.petrov.ymplayer2.offline

import android.content.Context
import android.os.SystemClock
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Only the shelf is portable. The two-book listening cache always lives in the profile's private storage. */
class BookDownloadManager(
    context: Context, private val scope: CoroutineScope, private val auth: StateFlow<AccountAuthState>,
    private val api: AudiobookApi, private val stream: suspend (BookOwner, String) -> String,
    private val network: () -> Boolean, private val foreground: () -> Unit = {},
) : BookDownloads {
    private val shelfFiles = BookFileStore(context)
    private val playbackFiles = BookFileStore(context, temporary = true)
    private val prefs by lazy { context.getSharedPreferences("book-downloads", Context.MODE_PRIVATE) }
    private val mutable = MutableStateFlow(BookDownloadsState())
    override val state = mutable.asStateFlow()
    private var worker: Job? = null
    override val accountShelf = BookShelf(api, scope, ::refresh)
    private var moving: Job? = null
    private val deleteShelf = mutableSetOf<String>()
    private val deleteCurrent = mutableSetOf<String>()
    // A portable folder can be attached before the first successful shelf response.
    // Keep matching files available for adoption, without presenting them as favorites.
    private var unlisted = emptyMap<String, AudiobookDetails>()
    private var delayedShelf: Pair<BookOwner, List<Audiobook>>? = null
    private var delayedListening: Triple<BookOwner, Audiobook, String>? = null

    init {
        scope.launch {
            auth.map { it.bookOwner() }.distinctUntilChanged().collectLatest { owner ->
                cancelWorker()
                accountShelf.bind(owner)
                moving?.cancel()
                mutable.value = BookDownloadsState()
                deleteShelf.clear()
                deleteCurrent.clear()
                unlisted = emptyMap()
                if (owner != null) restore(owner)
                delayedShelf = null
                delayedListening = null
            }
        }
    }

    private fun key(owner: BookOwner) = BookFileStore.hash(owner.profileId) + ":" + BookFileStore.hash(owner.accountId)
    private fun current(owner: BookOwner) = auth.value.bookOwner() == owner && state.value.owner == owner
    private fun permitted() = runCatching { network() }.getOrDefault(false)

    private suspend fun restore(owner: BookOwner) {
        val (initial, json, onDisk) = withContext(Dispatchers.IO) {
            val row = runCatching { JSONObject(prefs.getString(key(owner), "{}")!!) }.getOrDefault(JSONObject())
            val books = row.optJSONArray("favorites")?.let { rows ->
                (0 until rows.length()).mapNotNull { i ->
                    runCatching { BookFileStore.decodeBook(rows.getJSONObject(i)) }.getOrNull()
                }.distinctBy { it.id }
            }
            val auto = row.optBoolean("auto")
            val temporary = row.optBoolean("cacheCurrent")
            val book = row.optJSONObject("current")?.let { runCatching { BookFileStore.decodeBook(it) }.getOrNull() }
            val previous = row.optJSONObject("previous")?.let { runCatching { BookFileStore.decodeBook(it) }.getOrNull() }
                ?.takeIf { temporary && it.id != book?.id }
            fun deleting(name: String): Set<String> {
                val ids = row.optJSONArray(name) ?: return emptySet()
                return (0 until ids.length()).mapTo(hashSetOf()) { ids.optString(it) }
            }
            val deletingCurrent = deleting("deleteCurrent")
            val older = previous?.takeUnless { it.id in deletingCurrent }?.let { playbackFiles.completed(owner, it.id) }
            val cached = if (temporary && book != null && book.id !in deletingCurrent) playbackFiles.completed(owner, book.id) else null
            val onDisk = shelfFiles.completedShelf(owner) - deleting("deleteShelf")
            val ids = books.orEmpty().mapTo(hashSetOf()) { it.id }
            val ready = onDisk.filterKeys { it in ids }
            val restored = BookDownloadsState(owner, ready, books.orEmpty().filter { auto && it.id !in ready },
                auto = auto, paused = row.optBoolean("paused"), favorites = books, folder = shelfFiles.folder(owner),
                current = CurrentBookCache(temporary, book, row.optString("chapter").takeIf(String::isNotBlank), cached,
                    previous = previous, previousReady = older))
            Triple(restored, row, onDisk)
        }
        if (auth.value.bookOwner() != owner) return
        fun restoreDeletes(name: String, ids: MutableSet<String>) {
            val deleted = json.optJSONArray(name) ?: return
            for (i in 0 until deleted.length()) ids.add(deleted.optString(i))
        }
        restoreDeletes("deleteShelf", deleteShelf)
        restoreDeletes("deleteCurrent", deleteCurrent)
        unlisted = onDisk - initial.ready.keys
        mutable.value = initial
        accountShelf.restore(owner, initial.favorites)
        delayedListening?.takeIf { it.first == owner }?.let { listening(owner, it.second, it.third) }
        val recent = delayedShelf?.takeIf { it.first == owner }
        if (recent != null) syncShelfFiles(owner, recent.second) else {
            pump(owner)
            requestShelf(owner)
        }
    }

    private fun persist() {
        val value = state.value
        val owner = value.owner ?: return
        val json = JSONObject().put("auto", value.auto).put("paused", value.paused)
            .put("cacheCurrent", value.current.enabled).put("chapter", value.current.chapter)
            .put("current", value.current.book?.let { BookFileStore.encodeBook(it) })
            .put("previous", value.current.previous?.let { BookFileStore.encodeBook(it) })
            .put("favorites", value.favorites?.let { books -> JSONArray(books.map { BookFileStore.encodeBook(it) }) })
            .put("deleteShelf", JSONArray(deleteShelf)).put("deleteCurrent", JSONArray(deleteCurrent))
        prefs.edit().putString(key(owner), json.toString()).apply()
    }

    override fun cacheCurrent(owner: BookOwner, enabled: Boolean) {
        if (!current(owner) || state.value.current.enabled == enabled) return
        val cache = state.value.current
        val id = cache.book?.id
        cancelWorker()
        if (!enabled) {
            if (id != null) deleteCurrent.add(id)
            cache.previous?.let { deleteCurrent.add(it.id) }
        }
        mutable.value = state.value.copy(current = CurrentBookCache(enabled, cache.book, cache.chapter),
            paused = if (enabled) false else state.value.paused)
        persist()
        pump(owner)
    }

    /** Triggered by the first audible frame, never by browsing, showing the cover or preparing a failed item. */
    override fun listening(owner: BookOwner, book: Audiobook, chapter: String) {
        if (auth.value.bookOwner() != owner) return
        if (!current(owner)) {
            delayedListening = Triple(owner, book, chapter)
            return
        }
        val old = state.value.current
        if (old.book?.id == book.id) {
            if (old.chapter != chapter) {
                mutable.value = state.value.copy(current = old.copy(chapter = chapter))
                persist()
            }
            return
        }
        if (old.enabled) {
            cancelWorker()
            old.previous?.takeIf { it.id != book.id }?.let { deleteCurrent.add(it.id) }
        }
        mutable.value = state.value.copy(current = CurrentBookCache(old.enabled, book, chapter,
            ready = old.previousReady?.takeIf { it.book.id == book.id },
            previous = old.book?.takeIf { old.enabled }, previousReady = old.ready))
        persist()
        pump(owner)
    }

    override fun automatic(owner: BookOwner, enabled: Boolean) {
        if (!current(owner) || state.value.folder.moving || enabled == state.value.auto) return
        if (!enabled) {
            if (!state.value.cachingCurrent) cancelWorker()
            state.value.pending.forEach { deleteShelf.add(it.id) }
        }
        mutable.value = state.value.copy(auto = enabled,
            pending = emptyList(), failed = emptyMap(), paused = if (enabled) false else state.value.paused)
        val known = state.value.favorites
        if (enabled && known != null) syncShelfFiles(owner, known) else {
            persist()
            pump(owner)
        }
        if (enabled) requestShelf(owner)
    }

    /** Only accepted server membership changes can remove a shelf download. A failed read never means empty. */
    override fun refresh(owner: BookOwner, favorites: List<Audiobook>) {
        if (auth.value.bookOwner() != owner) return
        if (!current(owner) || state.value.folder.moving) {
            delayedShelf = owner to favorites
            return
        }
        syncShelfFiles(owner, favorites)
    }

    private fun syncShelfFiles(owner: BookOwner, favorites: List<Audiobook>) {
        val books = favorites.distinctBy { it.id }
        val ids = books.mapTo(hashSetOf()) { it.id }
        val before = state.value
        val removed = before.favorites.orEmpty().map { it.id }.filter { it !in ids }
        if (removed.isNotEmpty()) {
            cancelWorker()
            deleteShelf.addAll(removed)
        }
        val adopted = unlisted.filterKeys { it in ids && it !in deleteShelf }
        unlisted = unlisted - adopted.keys
        val ready = before.ready.filterKeys { it in ids } + adopted
        val pending = if (before.auto) books.filterNot { it.id in ready } else emptyList()
        mutable.value = state.value.copy(favorites = books, ready = ready, pending = pending,
            failed = before.failed.filterKeys { it in ids })
        persist()
        pump(owner)
    }

    private fun requestShelf(owner: BookOwner) {
        val before = state.value
        if (!current(owner) || !before.auto || before.paused || before.folder.moving) return
        accountShelf.refresh(force = true)
    }

    override fun retry(owner: BookOwner) {
        if (!current(owner) || state.value.folder.moving) return
        val before = state.value
        mutable.value = before.copy(paused = false, failed = emptyMap(), current = before.current.copy(issue = null),
            folder = before.folder.copy(issue = null))
        persist()
        pump(owner)
        requestShelf(owner)
        // Explicit repair also checks books that have not been opened. No rescan on periodic refresh.
        if (before.ready.isNotEmpty()) scope.launch {
            val missing = withContext(Dispatchers.IO) {
                if (!shelfFiles.accessible(owner)) return@withContext null
                try {
                    before.ready.filterKeys { id ->
                        ensureActive()
                        shelfFiles.completed(owner, id) == null
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
            if (missing == null) missingFiles(owner, before.ready, accessible = false)
            else if (missing.isNotEmpty())
                missingFiles(owner, missing, withContext(Dispatchers.IO) { shelfFiles.accessible(owner) })
        }
    }

    /** Called on reconnection and at 30-second intervals, never from the failed task itself. */
    fun retryWaiting() {
        val before = state.value
        val owner = before.owner ?: return
        if (!current(owner)) return
        if (accountShelf.state.value.issue == MusicFailure.NETWORK) accountShelf.refresh(force = true)
        if (before.paused || before.folder.moving || !permitted()) return
        val retryCache = before.current.issue == BookDownloadIssue.NETWORK
        val retryShelf = before.auto && BookDownloadIssue.NETWORK in before.failed.values
        if (retryCache || retryShelf) {
            mutable.value = before.copy(
                current = if (retryCache) before.current.copy(issue = null) else before.current,
                failed = before.failed.filterValues { it != BookDownloadIssue.NETWORK })
        }
        if (before.waiting || retryCache || retryShelf) pump(owner)
    }

    /** Only invalidate the exact copy checked on IO. A move or a newer download may already have replaced it. */
    private fun missingFiles(owner: BookOwner, checked: Map<String, AudiobookDetails>, accessible: Boolean) {
        val s = state.value
        if (!current(owner) || s.folder.moving) return
        val missing = checked.filter { (id, copy) -> s.ready[id] === copy }.keys
        if (missing.isEmpty()) return
        if (!accessible) {
            folderError(owner)
            return
        }
        val ready = s.ready - missing
        val pending = if (s.auto) s.favorites.orEmpty().filter { it.id !in ready } else emptyList()
        mutable.value = s.copy(ready = ready, pending = pending)
        pump(owner)
    }

    override fun pause(owner: BookOwner) {
        if (!current(owner)) return
        if (state.value.folder.moving) {
            moving?.cancel()
            return
        }
        cancelWorker()
        mutable.value = state.value.copy(paused = true, waiting = false)
        persist()
        pump(owner)
    }

    private fun cancelWorker() {
        worker?.cancel()
        worker = null
        mutable.value = state.value.copy(active = null, cachingCurrent = false, done = 0, total = 0)
    }

    private data class Task(val book: Audiobook, val temporary: Boolean)

    private fun next(): Task? {
        val s = state.value
        if (s.paused) return null
        val cache = s.current
        if (cache.enabled && cache.book != null && cache.ready == null && cache.issue == null)
            return Task(checkNotNull(cache.book), true)
        return s.pending.firstOrNull { it.id !in s.failed }?.let { Task(it, false) }
    }

    private suspend fun cleanup(owner: BookOwner) {
        for ((files, queue) in listOf(shelfFiles to deleteShelf, playbackFiles to deleteCurrent)) {
            for (id in queue.toList()) {
                currentCoroutineContext().ensureActive()
                val success = try { withContext(Dispatchers.IO) { files.remove(owner, id) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
                if (!current(owner)) return
                if (success) queue.remove(id)
                else folderError(owner)
            }
        }
        persist()
    }

    private fun pump(owner: BookOwner) {
        if (!current(owner) || worker?.isActive == true || state.value.folder.moving) return
        if (next() == null && deleteCurrent.isEmpty() && deleteShelf.isEmpty()) {
            mutable.value = state.value.copy(waiting = false)
            return
        }
        worker = scope.launch(start = CoroutineStart.LAZY) {
            if (deleteShelf.isNotEmpty() || deleteCurrent.isNotEmpty()) cleanup(owner)
            var started = false
            while (current(owner) && !state.value.folder.moving) {
                ensureActive()
                val task = next() ?: break
                val book = task.book
                val listening = state.value.current
                val other = if (task.temporary) state.value.ready[book.id] else listening.cached(book.id)
                if (other == null && !permitted()) {
                    mutable.value = state.value.copy(waiting = true)
                    break
                }
                mutable.value = state.value.copy(active = book.id, cachingCurrent = task.temporary,
                    done = 0, total = book.chapterCount, waiting = false)
                // Playback has its own service. Only shelf transfers need a separate download notification.
                if (!task.temporary && !started) {
                    started = true
                    runCatching { foreground() }
                }
                try {
                    val details = other ?: api.chapters(owner, book.id)
                    ensureActive()
                    if (!current(owner)) return@launch
                    if (details.book.id != book.id) throw MusicException(MusicFailure.RESPONSE)
                    mutable.value = state.value.copy(total = details.chapters.size)
                    val job = coroutineContext.job
                    val complete = withContext(Dispatchers.IO) {
                        var last = -5000L
                        var online = false
                        val destination = if (task.temporary) playbackFiles else shelfFiles
                        val alternative = if (task.temporary) shelfFiles else playbackFiles
                        destination.save(owner, details, stream = { id ->
                            val path = if (other != null) alternative.audio(owner, book.id, id) else null
                            path ?: if (permitted()) stream(owner, id) else throw MusicException(MusicFailure.NETWORK)
                        }, allowed = {
                            val now = SystemClock.elapsedRealtime()
                            if (now - last >= 1000) { online = other != null || permitted(); last = now }
                            online && job.isActive && auth.value.bookOwner() == owner
                        }, progress = { done ->
                            scope.launch {
                                if (job.isActive && current(owner) && state.value.active == book.id &&
                                    state.value.cachingCurrent == task.temporary) mutable.value = state.value.copy(done = done)
                            }
                        }, first = if (listening.book?.id == book.id) listening.chapter else null)
                    }
                    ensureActive()
                    if (!current(owner)) return@launch
                    val before = state.value
                    mutable.value = if (task.temporary) before.copy(current = before.current.copy(ready = complete))
                        else before.copy(ready = before.ready + (book.id to complete), pending = before.pending.filterNot { it.id == book.id })
                    persist()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    ensureActive()
                    if (!current(owner)) return@launch
                    if (!permitted() && other == null) {
                        mutable.value = state.value.copy(waiting = true)
                        break
                    }
                    val issue = issue(e)
                    val before = state.value
                    mutable.value = if (task.temporary) before.copy(current = before.current.copy(issue = issue))
                        else before.copy(failed = before.failed + (book.id to issue))
                    if (issue == BookDownloadIssue.SPACE && !task.temporary) break
                }
            }
            if (current(owner)) mutable.value = state.value.copy(active = null, cachingCurrent = false, done = 0, total = 0)
        }
        worker?.start()
    }

    private fun issue(e: Exception) = when (e) {
        is OfflineException -> BookDownloadIssue.SPACE
        is MusicException -> when (e.failure) {
            MusicFailure.SIGN_IN, MusicFailure.ACCESS, MusicFailure.UNAVAILABLE -> BookDownloadIssue.ACCESS
            MusicFailure.NETWORK -> BookDownloadIssue.NETWORK
            else -> BookDownloadIssue.INCOMPLETE
        }
        is androidx.media3.datasource.HttpDataSource.HttpDataSourceException -> BookDownloadIssue.NETWORK
        is IOException, is SecurityException -> BookDownloadIssue.STORAGE
        else -> BookDownloadIssue.INCOMPLETE
    }

    override suspend fun audio(owner: BookOwner, book: String, track: String) = withContext(Dispatchers.IO) {
        if (auth.value.bookOwner() != owner) return@withContext null
        val s = state.value.forOwner(owner)
        suspend fun local(files: BookFileStore): String? = try { files.audio(owner, book, track) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        val temporary = if (s == null || s.current.contains(book)) local(playbackFiles) else null
        val path = temporary ?: if (s == null || s.requested(book)) local(shelfFiles) else null
        if (path == null && s != null && !s.folder.moving) {
            val ready = s.ready[book]
            if (ready != null && ready.chapters.any { it.id == track }) {
                val accessible = shelfFiles.accessible(owner)
                // Audio requests can block a playback thread. Never wait on the UI scope here.
                scope.launch { missingFiles(owner, mapOf(book to ready), accessible) }
            }
        }
        path?.takeIf { auth.value.bookOwner() == owner }
    }

    override fun folderError(owner: BookOwner) {
        if (current(owner)) mutable.value = state.value.copy(folder = state.value.folder.copy(issue = BookDownloadIssue.STORAGE))
    }

    override fun changeFolder(owner: BookOwner, uri: String?) {
        val before = state.value
        if (!current(owner) || before.folder.moving) return
        cancelWorker()
        mutable.value = state.value.copy(folder = before.folder.copy(moving = true, issue = null))
        runCatching { foreground() }
        moving = scope.launch {
            var error: BookDownloadIssue? = null
            try {
                if (deleteShelf.isNotEmpty()) cleanup(owner)
                if (deleteShelf.isNotEmpty()) throw IOException("Unfinished book removal")
                val ids = before.ready.keys + before.pending.map { it.id }
                val found = withContext(Dispatchers.IO) {
                    shelfFiles.move(owner, uri, ids, before.ready.keys, { current(owner) }) { done, total ->
                        scope.launch {
                            if (current(owner) && state.value.folder.moving) mutable.value = state.value.copy(
                                folder = state.value.folder.copy(moved = done, count = total))
                        }
                    }
                }
                if (!current(owner)) return@launch
                val favorites = before.favorites.orEmpty()
                val favoriteIds = favorites.mapTo(hashSetOf()) { it.id }
                val ready = found.filterKeys { it in favoriteIds }
                unlisted = found - ready.keys
                mutable.value = state.value.copy(ready = ready, failed = emptyMap(),
                    pending = favorites.filter { before.auto && it.id !in ready })
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = issue(e) }
            finally {
                if (current(owner)) {
                    mutable.value = state.value.copy(folder = shelfFiles.folder(owner).copy(issue = error))
                    val pending = delayedShelf
                    delayedShelf = null
                    if (pending?.first == owner) syncShelfFiles(owner, pending.second)
                    else pump(owner)
                }
            }
        }
    }

    suspend fun removeProfile(profile: String) = withContext(Dispatchers.IO) {
        val keys = prefs.all.keys.filter { it.startsWith(BookFileStore.hash(profile) + ":") }
        prefs.edit().apply { keys.forEach { remove(it) } }.commit()
        shelfFiles.removeProfile(profile)
        playbackFiles.removeProfile(profile)
    }
}
