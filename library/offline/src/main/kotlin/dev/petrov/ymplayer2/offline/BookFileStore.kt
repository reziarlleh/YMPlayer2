package dev.petrov.ymplayer2.offline

import android.content.Context
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest

/** Private, account-bound book files. No URLs for playback, credentials or raw ids in filenames. */
internal class BookFileStore(context: Context, temporary: Boolean = false) {
    private val media = LikedFileStore(context)
    private val writer = Mutex()
    private val folders = BookFolders(context, temporary)
    private fun root(owner: BookOwner, id: String) = folders.root(owner).child(hash(id))
    private fun StorageNode.chapter(id: String) = child(hash(id) + ".audio")
    private fun StorageNode.index() = child("contents.json")
    private fun StorageNode.cover() = child("artwork.cover")

    fun folder(owner: BookOwner) = folders.folder(owner)

    /** A missing private directory can be recreated. An inaccessible SAF binding must be retained. */
    fun accessible(owner: BookOwner): Boolean = try {
        folders.readable(owner)
        true
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }
    suspend fun remove(owner: BookOwner, id: String) = writer.withLock { folders.remove(owner, id) }
    suspend fun removeProfile(profile: String) = writer.withLock { folders.removeProfile(profile) }

    suspend fun move(owner: BookOwner, uri: String?, ids: Set<String>, required: Set<String>,
        allowed: () -> Boolean, progress: (Int, Int) -> Unit): Map<String, AudiobookDetails> = writer.withLock {
        folders.move(owner, uri, ids, required, allowed, progress) { target ->
            val imported = linkedMapOf<String, AudiobookDetails>()
            val entries = target.listFiles() ?: throw IOException("Book folder unavailable")
            for (folder in entries) {
                currentCoroutineContext().ensureActive()
                if (!EDITION_FOLDER.matches(folder.name) || !folder.isDirectory) continue
                val details = read(folder, null) ?: continue
                if (details.chapters.all { track ->
                    val file = folder.chapter(track.id)
                    media.valid(file, track.durationSeconds * 1000L, true, reuseProof = false, limit = CHAPTER_LIMIT)
                }) imported[details.book.id] = details
            }
            imported
        }
    }

    /** Enumerate a removable directory once, even for a shelf with hundreds of editions. */
    suspend fun completedShelf(owner: BookOwner): Map<String, AudiobookDetails> {
        val entries = try { folders.readable(owner)?.listFiles().orEmpty() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { return emptyMap() }
        val books = linkedMapOf<String, AudiobookDetails>()
        for (folder in entries) {
            currentCoroutineContext().ensureActive()
            if (!EDITION_FOLDER.matches(folder.name)) continue
            val details = read(folder, null) ?: continue
            books[details.book.id] = details
        }
        return books
    }

    /** Fast startup check. The file checksum is verified separately when resolving a chapter. */
    fun completed(owner: BookOwner, id: String): AudiobookDetails? = read(root(owner, id), id)

    private fun read(folder: StorageNode, expectedId: String?): AudiobookDetails? = try {
        val items = folder.listSnapshot().orEmpty().associateBy { it.name }
        require((items["contents.json"]?.bytes ?: 0) in 1..16_777_216)
        val json = JSONObject(folder.index().readText())
        val edition = decodeBook(json.getJSONObject("edition"))
        val id = edition.id
        require(id.matches(EDITION_ID) && (expectedId == null || id == expectedId) && folder.name == hash(id))
        val book = if ((items["artwork.cover"]?.bytes ?: 0) > 0)
            edition.copy(artwork = folder.cover().uri.toString()) else edition.copy(artwork = null)
        val rows = json.getJSONArray("chapters")
        require(rows.length() == book.chapterCount && rows.length() in 1..10000)
        val seen = hashSetOf<String>()
        val chapters = List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            val trackId = row.getString("id")
            require(seen.add(trackId) && CHAPTER_ID.matches(trackId) && trackId.endsWith(":$id"))
            val file = folder.chapter(trackId)
            val bytes = items[file.name]?.bytes ?: 0
            require(bytes in 1..CHAPTER_LIMIT && bytes == row.getLong("bytes") &&
                file.name + ".invalid" !in items && items[file.name + ".sha256"]?.bytes == 64L)
            Track(trackId, row.getString("title").take(500), row.getString("artist").take(500), book.title,
                Source.YANDEX, row.getInt("seconds").coerceAtLeast(0), offline = true, artworkUri = book.artwork,
                albumId = id, genre = "", folder = "")
        }
        AudiobookDetails(book, chapters, json.optString("description").take(2000), json.optBoolean("option"))
    } catch (_: Exception) { null }

    suspend fun audio(owner: BookOwner, book: String, id: String): String? {
        val file = root(owner, book).chapter(id)
        return if (file.isFile && media.valid(file, 0, true, limit = CHAPTER_LIMIT)) file.uri.toString() else null
    }

    suspend fun save(owner: BookOwner, details: AudiobookDetails, stream: suspend (String) -> String,
        allowed: () -> Boolean, progress: (Int) -> Unit, first: String? = null): AudiobookDetails = writer.withLock {
        val book = details.book
        val chapters = details.chapters
        if (chapters.isEmpty() || (book.chapterCount > 0 && book.chapterCount != chapters.size) ||
            chapters.map { it.id }.toSet().size != chapters.size ||
            chapters.any { !it.available || it.source != Source.YANDEX || it.albumId != book.id })
            throw MusicException(MusicFailure.UNAVAILABLE)
        val folder = folders.writable(owner).child(hash(book.id))
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create book directory")
        folders.clearPartialFiles(folder)
        fun checkOwner() {
            if (!allowed()) throw MusicException(MusicFailure.NETWORK)
        }
        val cover = folder.cover()
        val art = book.artwork
        if (!art.isNullOrBlank() && !cover.exists()) {
            checkOwner()
            try { media.download(art, cover, 8L * 1024 * 1024, 0, false, allowed, ::checkOwner) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { checkOwner() } // Missing artwork does not prevent listening.
        }
        val rows = JSONArray()
        val start = chapters.indexOfFirst { it.id == first }.coerceAtLeast(0)
        val ordered = if (start == 0) chapters else chapters.drop(start) + chapters.take(start)
        val sizes = hashMapOf<String, Long>()
        for ((index, chapter) in ordered.withIndex()) {
            currentCoroutineContext().ensureActive()
            checkOwner()
            val file = folder.chapter(chapter.id)
            val duration = chapter.durationSeconds * 1000L
            if (!media.valid(file, duration, true, limit = CHAPTER_LIMIT)) {
                val url = stream(chapter.id)
                checkOwner()
                media.download(url, file, CHAPTER_LIMIT, duration, true, allowed, ::checkOwner)
            }
            sizes[chapter.id] = file.length()
            progress(index + 1)
        }
        for (chapter in chapters) rows.put(JSONObject().put("id", chapter.id).put("title", chapter.title)
            .put("artist", chapter.artist).put("seconds", chapter.durationSeconds).put("bytes", sizes.getValue(chapter.id)))
        currentCoroutineContext().ensureActive()
        checkOwner()
        val json = JSONObject().put("edition", encodeBook(book.copy(chapterCount = chapters.size)))
            .put("chapters", rows).put("description", details.description).put("option", details.needsBookOption)
        val index = folder.index()
        val temp = StorageNode.temporary(folder, "book-index-")
        try {
            temp.writeBytes(json.toString().toByteArray(Charsets.UTF_8))
            index.replace(temp)
        } finally { temp.delete() }
        completed(owner, book.id) ?: throw IOException("Incomplete book")
    }

    companion object {
        private val EDITION_ID = Regex("[0-9]{1,30}")
        private val EDITION_FOLDER = Regex("[0-9a-f]{64}")
        private val CHAPTER_ID = Regex("yandex:[0-9]{1,30}:[0-9]{1,30}")
        private const val CHAPTER_LIMIT = 1024L * 1024 * 1024
        private val digits = "0123456789abcdef".toCharArray()
        fun hash(value: String) = buildString {
            for (byte in MessageDigest.getInstance("SHA-256").digest(value.toByteArray())) {
                append(digits[(byte.toInt() ushr 4) and 15])
                append(digits[byte.toInt() and 15])
            }
        }

        fun encodeBook(b: Audiobook): JSONObject = JSONObject().put("id", b.id).put("title", b.title)
            .put("credits", b.credits).put("cover", b.artwork?.takeIf { it.startsWith("https://") })
            .put("count", b.chapterCount).put("year", b.year).put("likes", b.likes)

        fun decodeBook(json: JSONObject) = Audiobook(json.getString("id"), json.getString("title"),
            json.optString("credits"), json.optString("cover").takeIf(String::isNotBlank), json.optInt("count"),
            json.optInt("year").takeIf { it > 0 }, json.optLong("likes"))
    }
}
