package dev.petrov.ymplayer2.library

import android.content.Context
import dev.petrov.ymplayer2.core.LibraryRoot
import dev.petrov.ymplayer2.core.LocalLibrary
import dev.petrov.ymplayer2.core.MediaFileEntry
import dev.petrov.ymplayer2.core.SongLyrics
import dev.petrov.ymplayer2.core.Track
import dev.petrov.ymplayer2.core.parseSongLyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Resolve the companion file through the existing, granted music tree. */
class LocalLyrics(context: Context, private val library: LocalLibrary) {
    private val storage = LocalFileStorage(context.applicationContext.contentResolver) { library.state.value.roots }

    suspend fun load(track: Track): SongLyrics? = withContext(Dispatchers.IO) {
        val root = library.state.value.roots.firstOrNull { it.uri == track.rootId } ?: return@withContext null
        val folder = parentFolder(root, track.folder) ?: return@withContext null
        val files = storage.list(folder).filterNot { it.directory }
        val audio = files.firstOrNull { it.uri == track.uri && it.trackId == track.id } ?: return@withContext null
        val name = audio.name.substringBeforeLast('.') + ".lrc"
        val textFile = files.firstOrNull { it.name == name }
            ?: files.singleOrNull { it.name.equals(name, ignoreCase = true) }
        val lyrics = textFile?.let { storage.input(it).use { input -> readLyrics(input) } }?.let(::parseSongLyrics)
        lyrics ?: storage.input(audio).use(::readId3Lyrics)
    }

    private suspend fun parentFolder(root: LibraryRoot, path: String): MediaFileEntry? {
        var folder = storage.root(root)
        if (path == root.name) return folder
        val prefix = root.name + " / "
        if (!path.startsWith(prefix)) return null
        for (name in path.removePrefix(prefix).split(" / ")) {
            currentCoroutineContext().ensureActive()
            folder = storage.list(folder).singleOrNull { it.directory && it.name == name } ?: return null
        }
        return folder
    }

    private suspend fun readLyrics(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > 256 * 1024) return null
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        val utf16 = bytes.size >= 2 && ((bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
            (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()))
        return bytes.toString(if (utf16) Charsets.UTF_16 else Charsets.UTF_8)
    }
}
