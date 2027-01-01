package dev.petrov.ymplayer2.offline

import android.content.Context
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.datasource.*
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/** One user-requested operation, separate from likes sync and playback. No writes to the source collection. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioExporter(private val context: Context, private val accounts: AccountAuth, private val music: OnlineMusicApi,
    private val offline: OfflineMusic, private val locations: CacheLocationAccess, private val scope: CoroutineScope,
    private val books: BookDownloads? = null,
    private val diagnostic: (OperationDiagnostic) -> Unit = {}) : AudioExportAccess {
    private val prefs = context.getSharedPreferences("mp3-export", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(AudioExportState(template = prefs.getString("template", ExportFileName.DEFAULT)!!.take(300),
        quality = Mp3Quality.from(prefs.getInt("kbps", 320))))
    override val state = mutable.asStateFlow()
    private var job: Job? = null
    private var requestedAccount: String? = null
    private fun pending() = runCatching { org.json.JSONObject(prefs.getString("temporary", "{}")!!) }.getOrElse { org.json.JSONObject() }
    private fun savePending(value: org.json.JSONObject) {
        if (!prefs.edit().putString("temporary", value.toString()).commit()) throw IOException("Cannot save export recovery")
    }
    private fun forgetTemporary(name: String) {
        val journal = pending()
        journal.keys().asSequence().toList().filter { journal.optString(it) == name }.forEach(journal::remove)
        savePending(journal)
    }
    private fun temporary(folder: StorageNode, prefix: String): StorageNode {
        val file = StorageNode.temporary(folder, prefix) // Unverified output must never have a .mp3 extension.
        try { savePending(pending().put(file.uri.toString(), file.name)) }
        catch (e: Exception) { runCatching { file.delete() }; throw e }
        return file
    }
    private fun discardTemporary(file: StorageNode) {
        runCatching {
            // Forget a successful deletion immediately: querying its old URI may throw afterwards.
            if (file.currentName() != file.name || file.delete()) forgetTemporary(file.name)
        }
    }
    private fun recoverTemporary() {
        val journal = pending()
        for (key in journal.keys().asSequence().toList()) {
            val expected = journal.optString(key)
            if (!expected.startsWith(".YMPlayer2-") || !expected.endsWith(".part")) { journal.remove(key); continue }
            try {
                val uri = Uri.parse(key)
                val file = if (uri.scheme == "file") StorageNode.file(context, java.io.File(uri.path!!)) else StorageNode.tree(context, uri)
                // Some providers keep the document ID on rename. Never remove an already-published MP3.
                if (file.currentName() != expected || file.delete()) journal.remove(key)
            } catch (_: Exception) { /* Unavailable media retains its recovery record until it is accessible. */ }
        }
        savePending(journal)
    }
    override fun ask(request: AudioExportRequest) {
        val book = request.book
        if (book != null && book.owner != accounts.state.value.bookOwner()) return
        if (!state.value.running) {
            requestedAccount = accounts.state.value.account?.id
            val quality = if (book == null) prefs.getInt("kbps", 320) else prefs.getInt("book-kbps", 128)
            mutable.value = AudioExportState(request, state.value.template, quality = Mp3Quality.from(quality))
        }
    }
    override fun template(value: String) {
        if (state.value.running || state.value.request?.book != null) return
        val text = value.take(300)
        mutable.value = state.value.copy(template = text)
        prefs.edit().putString("template", text).apply()
    }
    override fun dismiss() { if (!state.value.running) mutable.value = state.value.copy(request = null) }
    override fun quality(value: Mp3Quality) {
        if (state.value.running) return
        mutable.value = state.value.copy(quality = value)
        prefs.edit().putInt(if (state.value.request?.book == null) "kbps" else "book-kbps", value.kbps).apply()
    }
    override fun cancel() { job?.cancel() }
    fun lastDestination(): String? = prefs.getString("destination", null)
    fun report(message: String) { mutable.value = state.value.copy(message = message) }
    override fun start(destination: String) {
        val before = state.value; val request = before.request ?: return
        if (before.running || locations.state.value.moving || !request.accepts(before.template)) return
        val book = request.book
        if (book != null && book.owner != accounts.state.value.bookOwner()) return
        val profile = accounts.state.value.profileId
        if (profile != request.profile || accounts.state.value.account?.id != requestedAccount) return
        val account = accounts.state.value.account?.id
        val bookQuality = AudioQuality.entries.firstOrNull { it.targetKbps == before.quality.kbps } ?: AudioQuality.HIGH
        mutable.value = before.copy(running = true, completed = 0, failed = 0, total = 0, message = "Подготовка экспорта MP3…")
        job = scope.launch {
            var message = "Экспорт MP3 завершён."
            try {
                withContext(Dispatchers.IO) {
                    recoverTemporary()
                    val root = Uri.parse(destination).let { if (it.scheme == "file") StorageNode.file(context, java.io.File(it.path!!)) else StorageNode.tree(context, it) }
                    if (!root.isDirectory) throw IOException("Destination unavailable")
                    val folder = if (book == null) root else root.directory(book.authorFolder).directory(book.bookFolder)
                    prefs.edit().putString("destination", destination).apply()
                    val tracks = book?.details?.chapters ?: request.tracks ?: resolve(request)
                    mutable.value = state.value.copy(total = tracks.size)
                    if (tracks.isEmpty()) throw IOException("No tracks")
                    val names = folder.listFiles().orEmpty().mapTo(mutableSetOf()) { it.name.lowercase(Locale.ROOT) }
                    val writer = Mp3AudioWriter(context)
                    var bookCover: Mp3Picture? = null
                    for (index in tracks.indices) {
                        val track = book?.track(index) ?: tracks[index]
                        currentCoroutineContext().ensureActive()
                        if (accounts.state.value.profileId != profile || accounts.state.value.account?.id != account) throw CancellationException("Profile changed")
                        if (locations.state.value.moving) throw CancellationException("Cache location changed")
                        mutable.value = state.value.copy(current = track.title, message = "Экспорт MP3…")
                        var temp: StorageNode? = null
                        var downloaded: StorageNode? = null
                        try {
                            val expected = (track.durationSeconds.toLong().coerceAtLeast(1) * before.quality.kbps * 125L) + 64 * 1024
                            if (folder.usableSpace < expected + 16L * 1024 * 1024) throw IOException("Недостаточно места для экспорта MP3.")
                            val source = when {
                                book != null -> books?.audio(book.owner, book.details.book.id, track.id)
                                    ?: music.stream(profile, track.id, bookQuality)
                                track.source == Source.YANDEX -> offline.audio(profile, track.id)
                                    ?: music.stream(profile, track.id, AudioQuality.HIGH)
                                else -> track.uri ?: throw IOException("Audio unavailable")
                            }
                            val input = if (Uri.parse(source).scheme in listOf("http", "https")) {
                                downloaded = temporary(folder, ".YMPlayer2-source-")
                                download(source, downloaded!!, folder, expected,
                                    if (book != null) BookFileStore.CHAPTER_LIMIT else 128L * 1024 * 1024)
                                downloaded!!.uri.toString()
                            } else source
                            val cover = if (book == null) coverForExport(profile, track, input) else {
                                if (index == 0) bookCover = track.artworkUri?.let { readExportCover(it) }
                                bookCover ?: embeddedPicture(context, Uri.parse(input))?.let(::mp3Picture)
                            }
                            if (folder.usableSpace < expected + (cover?.bytes?.size ?: 0) + 16L * 1024 * 1024)
                                throw IOException("Недостаточно места для экспорта MP3.")
                            temp = temporary(folder, ".YMPlayer2-export-")
                            temp.outputStream().buffered().use { output ->
                                writer.write(input, track, index, tracks.size, output, before.quality, cover)
                            }
                            currentCoroutineContext().ensureActive()
                            if (accounts.state.value.profileId != profile || accounts.state.value.account?.id != account) throw CancellationException("Profile changed")
                            validate(temp, track.durationSeconds)
                            val base = book?.fileName(index) ?: ExportFileName.render(before.template, track, index, tracks.size)
                            var name = base; var suffix = 2
                            while (name.lowercase(Locale.ROOT) in names || folder.child(name).exists()) {
                                name = base.removeSuffix(".mp3") + " (${suffix++}).mp3"
                            }
                            val result = temp.rename(name)
                            names += name.lowercase(Locale.ROOT)
                            if (!result.isFile) throw IOException("Export publication failed")
                            forgetTemporary(temp.name)
                            mutable.value = state.value.copy(completed = state.value.completed + 1)
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            reportFailure(e)
                            mutable.value = state.value.copy(failed = state.value.failed + 1)
                            if (e.message == "Недостаточно места для экспорта MP3.") throw e
                        } finally {
                            temp?.let(::discardTemporary)
                            downloaded?.let(::discardTemporary)
                            recoverTemporary()
                        }
                    }
                    if (state.value.failed > 0) message = "Экспорт завершён с ошибками. Готовые MP3 сохранены."
                }
            } catch (e: CancellationException) { message = "Экспорт отменён. Готовые MP3 сохранены." }
            catch (e: Exception) { reportFailure(e); message = when (e.message) {
                "Недостаточно места для экспорта MP3." -> e.message!!
                "Не удалось определить свободное место. Выберите папку на устройстве или USB." -> e.message!!
                else -> "Не удалось завершить экспорт MP3. Проверьте доступ к папке, сеть и свободное место."
            } }
            finally { mutable.value = state.value.copy(running = false, current = "", message = message) }
        }
    }
    private fun StorageNode.directory(name: String): StorageNode {
        val directory = child(name)
        if (!directory.mkdirs() || directory.currentName() != name) throw IOException("Cannot open book folder")
        return directory
    }

    private fun reportFailure(error: Throwable) {
        val status = generateSequence(error) { it.cause }.take(20)
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        diagnostic(diagnosticFailure(DiagnosticOperation.MP3_EXPORT, error, httpStatus = status))
    }
    private suspend fun coverForExport(profile: String, track: Track, input: String): Mp3Picture? {
        val cached = if (track.source == Source.YANDEX) offline.cachedTrack(profile, track.id)?.artworkUri else null
        cached?.let { readExportCover(it) }?.let { return it }
        embeddedPicture(context, Uri.parse(input))?.let(::mp3Picture)?.let { return it }
        return track.artworkUri?.takeUnless { it == cached }?.let { readExportCover(it) }
    }
    private suspend fun readExportCover(reference: String): Mp3Picture? {
        currentCoroutineContext().ensureActive()
        return try {
            val uri = Uri.parse(reference)
            val bytes = when (uri.scheme) {
                "file", "content" -> context.contentResolver.openInputStream(uri)?.use { it.readCoverBytes() }
                "http", "https" -> DataSourceInputStream(
                    DefaultHttpDataSource.Factory().setUserAgent("Yandex-Music-API")
                        .setConnectTimeoutMs(8000).setReadTimeoutMs(8000).createDataSource(), DataSpec(uri)
                ).use { it.readCoverBytes() }
                else -> null
            }
            bytes?.let(::mp3Picture)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // The audio is still exportable when the cover cannot be read.
            null
        }
    }
    private suspend fun download(uri: String, target: StorageNode, folder: StorageNode, outputBytes: Long, limit: Long) {
        val data = DefaultHttpDataSource.Factory().setUserAgent("Yandex-Music-API").setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000).createDataSource()
        try {
            val length = data.open(DataSpec(Uri.parse(uri)))
            if (length > limit) throw IOException("Audio too large")
            if (length > 0 && folder.usableSpace < length + outputBytes + 16L * 1024 * 1024) throw IOException("Недостаточно места для экспорта MP3.")
            target.outputStream().buffered().use { stream ->
                val buffer = ByteArray(128 * 1024); var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = data.read(buffer, 0, buffer.size); if (count < 0) break
                    total += count
                    if (total > limit) throw IOException("Audio too large")
                    if (folder.usableSpace < count + outputBytes + 16L * 1024 * 1024) throw IOException("Недостаточно места для экспорта MP3.")
                    stream.write(buffer, 0, count)
                }
                if (total == 0L || length > 0 && total != length) throw IOException("Incomplete audio")
            }
        } finally { data.close() }
    }
    private suspend fun resolve(request: AudioExportRequest): List<Track> {
        val entity = request.entity ?: throw IOException("Export source missing")
        require(entity.kind in listOf(MusicKind.PLAYLISTS, MusicKind.ALBUMS))
        val tracks = mutableListOf<Track>(); val visited = mutableSetOf<Int>(); var page: Int? = 0
        while (page != null) {
            currentCoroutineContext().ensureActive()
            if (!visited.add(page) || page !in 0..1000) throw IOException("Invalid catalog pagination")
            val data = music.page(request.profile, MusicRequest(kind = MusicKind.TRACKS, entity = entity), page)
            tracks += data.entries.mapNotNull { it.track }
            page = data.nextPage
        }
        return tracks
    }
    private suspend fun validate(file: StorageNode, durationSeconds: Int) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, file.uri, null)
            val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "audio/mpeg" }
                ?: throw IOException("Not MP3")
            extractor.selectTrack(index)
            val buffer = java.nio.ByteBuffer.allocate(64 * 1024); var packets = 0; var first = 0L; var last = 0L; var delta = 0L
            while (extractor.sampleTrackIndex >= 0) {
                currentCoroutineContext().ensureActive()
                buffer.clear(); if (extractor.readSampleData(buffer, 0) <= 0) throw IOException("Incomplete MP3")
                if (packets == 0) first = extractor.sampleTime else delta = extractor.sampleTime - last
                last = extractor.sampleTime; packets++; if (!extractor.advance()) break
            }
            if (packets == 0 || durationSeconds > 0 && (last - first + delta) / 1000 + 5000 < durationSeconds * 1000L) throw IOException("Truncated MP3")
        } finally { extractor.release() }
    }
}
