package dev.petrov.ymplayer2.offline

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.offline.BookFileStore.Companion.hash
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** The selected tree may also contain the music cache and unrelated user documents. */
internal class BookFolders(private val context: Context, private val temporary: Boolean) {
    private val prefs by lazy { context.getSharedPreferences("book-folders", Context.MODE_PRIVATE) }
    private val managed = Regex("(?:[0-9a-f]{64}\\.audio|artwork\\.cover)(?:\\.sha256|\\.invalid)?|contents\\.json")
    private val partial = Regex("(?:download|book-index|book-copy)-[0-9a-f-]{36}\\.part")
    private val home get() = File(context.noBackupFilesDir, if (temporary) "current-audiobook" else "audiobooks")
    private fun key(owner: BookOwner) = hash(owner.profileId) + ":" + hash(owner.accountId)
    private fun binding(owner: BookOwner) = if (temporary) null else prefs.getString(key(owner), null)
    private fun external(owner: BookOwner, tree: String): StorageNode {
        val uri = Uri.parse(tree)
        val base = when (uri.scheme) {
            "content" -> StorageNode.tree(context, uri)
            "file" -> StorageNode.file(context, File(requireNotNull(uri.path)))
            else -> throw IOException("Invalid book folder")
        }
        return base.child("YMPlayer2-Books-" + hash(owner.accountId).take(24))
    }

    private fun base(owner: BookOwner, tree: String?): StorageNode = if (tree == null)
        StorageNode.file(context, home.resolve(hash(owner.profileId)).resolve(hash(owner.accountId)))
        else external(owner, tree)

    fun root(owner: BookOwner) = base(owner, binding(owner))

    fun folder(owner: BookOwner): BookFolder {
        val uri = binding(owner)?.let(Uri::parse) ?: return BookFolder()
        val label = if (uri.scheme == "content") DocumentsContract.getTreeDocumentId(uri) else uri.path
        return BookFolder(label ?: uri.lastPathSegment ?: uri.toString())
    }

    private fun checkRoot(root: StorageNode, owner: BookOwner, create: Boolean) {
        if (!root.isDirectory && (!create || !root.mkdirs())) throw IOException("Book folder unavailable")
        val marker = root.child("ymplayer2-books.id")
        if (marker.exists()) {
            if (marker.length() != 64L || marker.readText() != hash(owner.accountId)) throw IOException("Different book owner")
        } else {
            if (!create || !root.listFiles().isNullOrEmpty()) throw IOException("Unrecognized book folder")
            marker.writeBytes(hash(owner.accountId).toByteArray())
        }
    }

    fun writable(owner: BookOwner): StorageNode = root(owner).also { checkRoot(it, owner, true) }

    fun readable(owner: BookOwner): StorageNode? {
        val folder = root(owner)
        if (binding(owner) != null) checkRoot(folder, owner, false)
        return folder.takeIf { it.isDirectory }
    }

    fun clearPartialFiles(folder: StorageNode) {
        folder.listFiles()?.filter { partial.matches(it.name) && !it.isDirectory }?.forEach { it.delete() }
    }

    /** A detached volume is not an empty shelf. Retain the binding and deletion request for the next mount. */
    fun remove(owner: BookOwner, bookId: String): Boolean {
        val root = readable(owner) ?: return true
        val folder = root.child(hash(bookId))
        val entries = folder.listFiles() ?: return !folder.exists()
        val removed = entries.filter { managed.matches(it.name) || partial.matches(it.name) }
            .all { !it.isDirectory && it.delete() }
        // File.delete only removes an empty local directory. SAF delete could remove unrelated children.
        if (removed && binding(owner) == null) folder.delete()
        return removed
    }

    fun removeProfile(profile: String) {
        if (temporary) {
            home.resolve(hash(profile)).deleteRecursively()
            return
        }
        val prefix = hash(profile) + ":"
        val keys = prefs.all.keys.filter { it.startsWith(prefix) }
        prefs.edit().apply { keys.forEach { remove(it) } }.commit()
        // The private directory is owned by the app. User-chosen trees survive profile removal.
        home.resolve(hash(profile)).deleteRecursively()
    }

    private data class Entry(val file: StorageNode, val bytes: Long, val target: StorageNode)

    /** Commit the binding only after preflight, full read-back and validation. Until then the source stays live. */
    suspend fun move(owner: BookOwner, tree: String?, ids: Set<String>, required: Set<String>,
        allowed: () -> Boolean, progress: (Int, Int) -> Unit,
        verify: suspend (StorageNode) -> Map<String, AudiobookDetails>): Map<String, AudiobookDetails> {
        check(!temporary)
        val previous = binding(owner)
        // An empty binding can be dropped without even opening the old SAF volume.
        // Never pretend to have moved known downloads or pending deletions.
        val detachEmpty = previous != null && tree == null && ids.isEmpty() && required.isEmpty()
        val source = if (detachEmpty) null else base(owner, previous)
        val target = base(owner, tree)
        if (tree != null && prefs.all.any { (k, v) -> k != key(owner) && k.endsWith(":" + hash(owner.accountId)) && v == tree })
            throw IOException("Folder already assigned to another profile")
        if (previous != null && source != null) checkRoot(source, owner, false)
        checkRoot(target, owner, true)
        if (previous == tree) return verify(target)
        if (source?.exists() == true) {
            val from = source.uri
            val to = target.uri
            if (from == to || from.scheme == "content" && to.scheme == "content" &&
                from.authority == to.authority && DocumentsContract.getDocumentId(from) == DocumentsContract.getDocumentId(to))
                return verify(target)
        }
        val plans = ids.flatMap { id ->
            val folder = checkNotNull(source).child(hash(id))
            val to = target.child(hash(id))
            val entries = if (folder.exists()) folder.listSnapshot() ?: throw IOException("Cannot read book files") else emptyList()
            if (id in required && entries.none { it.name == "contents.json" }) throw IOException("Book index missing")
            entries.filter { it.isFile && managed.matches(it.name) }
                .sortedBy { it.name == "contents.json" }.map { Entry(it.node, it.bytes, to.child(it.name)) }
        }
        val bytes = plans.sumOf { if (it.target.exists()) 0L else it.bytes }
        if (bytes > target.usableSpace - 16L * 1024 * 1024) throw OfflineException("Insufficient space")
        val probe = StorageNode.temporary(target, "book-copy-")
        try {
            probe.writeBytes(byteArrayOf(1))
            val renamed = probe.rename("book-copy-" + java.util.UUID.randomUUID() + ".part")
            try { check(renamed.length() == 1L) } finally { renamed.delete() }
        } finally { probe.delete() }
        progress(0, plans.size)
        for ((index, plan) in plans.withIndex()) {
            currentCoroutineContext().ensureActive()
            check(allowed())
            val parent = checkNotNull(plan.target.parentFile)
            if (!parent.mkdirs()) throw IOException("Cannot create book folder")
            if (plan.target.exists()) {
                if (plan.target.length() != plan.bytes || !digest(plan.file).contentEquals(digest(plan.target)))
                    throw IOException("Conflicting file in book folder")
            } else {
                val temp = StorageNode.temporary(parent, "book-copy-")
                try {
                    val hash = temp.outputStream().buffered().use { digest(plan.file, it) }
                    if (plan.bytes != temp.length() || !hash.contentEquals(digest(temp))) throw IOException("Incomplete book copy")
                    plan.target.replace(temp)
                } finally { temp.delete() }
            }
            progress(index + 1, plans.size)
        }
        val books = verify(target)
        if (!books.keys.containsAll(required)) throw IOException("Missing chapters after transfer")
        currentCoroutineContext().ensureActive()
        check(allowed())
        if (!prefs.edit().putString(key(owner), tree).commit()) {
            prefs.edit().putString(key(owner), previous).apply()
            throw IOException("Cannot save book folder")
        }
        // Only remove exact files verified above. Never delete the selected folder or arbitrary documents.
        plans.forEach { runCatching { it.file.delete() } }
        return books
    }

    private suspend fun digest(file: StorageNode, copy: java.io.OutputStream? = null): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                sha.update(buffer, 0, count)
                copy?.write(buffer, 0, count)
            }
        }
        return sha.digest()
    }
}
