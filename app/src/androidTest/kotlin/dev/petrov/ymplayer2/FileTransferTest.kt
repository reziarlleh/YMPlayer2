@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package dev.petrov.ymplayer2

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.localization.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class FileTransferTest {
    @get:Rule val compose = createAndroidComposeRule<OnlineTestActivity>()
    private val h get() = compose.activity.harness
    private val resolver get() = compose.activity.contentResolver
    private val owner = OfflineOwner("owner", "1")
    private fun waitFor(block: () -> Boolean) = compose.waitUntil(120_000, block)
    private fun control(method: String, arg: String? = null) { resolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), method, arg, null) }
    @Before fun setup() {
        waitFor { h.library.state.value.ready && h.player.state.value.connected }
        control("storage-reset")
        compose.runOnIdle { h.player.stop(); h.player.switchProfile("owner"); h.offline.setEnabled(true); h.audioExporter.cancel(); h.cacheLocation.move(null) }
        waitFor { !h.cacheLocation.state.value.moving && h.offline.state.value.ready && h.offline.state.value.owner == owner }
        compose.runOnIdle { h.offline.clear() }; waitFor { h.offline.state.value.ready && h.offline.state.value.tracks.isEmpty() }
        runBlocking { h.library.state.value.roots.forEach { h.library.forgetFolder(it.uri) } }
        control("fixtures")
        runBlocking { h.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { h.library.testTracks.size == 2 }
        compose.runOnIdle { h.tasteLists["owner" to TasteKind.TRACK] = TasteList(setOf("1", "2")); h.taste.refresh(TasteKind.TRACK) }
        waitFor { !h.taste.state.value.shelf(TasteKind.TRACK).busy }
        compose.runOnIdle { h.offline.sync() }
        waitFor { !h.offline.state.value.running && h.offline.state.value.tracks.size == 2 }
    }
    @After fun cleanup() {
        control("storage-fail-write", "false"); control("storage-space", (2L * 1024 * 1024 * 1024).toString())
        compose.runOnIdle { h.audioExporter.cancel(); h.cacheLocation.cancel(); h.player.stop() }
        waitFor { !h.audioExporter.state.value.running && !h.cacheLocation.state.value.moving }
        if (h.offline.state.value.owner != null) {
            compose.runOnIdle { h.offline.clear() }; waitFor { h.offline.state.value.ready }
            compose.runOnIdle { h.cacheLocation.move(null) }; waitFor { !h.cacheLocation.state.value.moving }
        }
    }
    private fun move() {
        compose.runOnIdle { h.cacheLocation.move(TestStorageProvider.tree.toString()) }
        waitFor { !h.cacheLocation.state.value.moving && h.offline.state.value.ready }
    }
    private fun hash(uri: String) = resolver.openInputStream(Uri.parse(uri))!!.use { MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() }
    private fun entries(tree: Uri, doc: Uri = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))): List<Pair<String, Uri>> {
        val children = Docs.buildChildDocumentsUriUsingTree(doc, Docs.getDocumentId(doc))
        return resolver.query(children, arrayOf(Docs.Document.COLUMN_DOCUMENT_ID, Docs.Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use { c ->
            buildList { while (c.moveToNext()) add(c.getString(1) to Docs.buildDocumentUriUsingTree(doc, c.getString(0))) }
        }
    }
    @Test fun movePreservesBytesAndCatalogAndOfflinePlaybackThenReturnsInternal() {
        val otherOwner = OfflineOwner("other-profile", "other-account")
        val original = h.library.testTracks.first().copy(id = "yandex:other-upload:7", source = Source.YANDEX)
        runBlocking { h.offlineStore.sync(otherOwner, original, { original.uri!! }, { true }, {}) }
        val otherHash = hash(runBlocking { h.offlineStore.audio(otherOwner, original.id) }!!)
        val old = h.offline.state.value.tracks.associate { it.id to it.uri!! }
        val hashes = old.mapValues { hash(it.value) }
        move()
        assertTrue(h.cacheLocation.state.value.toString(), h.cacheLocation.state.value.external)
        assertEquals(hashes, h.offline.state.value.tracks.associate { it.id to hash(it.uri!!) })
        assertTrue(old.values.none { File(Uri.parse(it).path!!).exists() })
        assertEquals(2, runBlocking { dev.petrov.ymplayer2.offline.LikedFileStore(h.context).load(owner) }.size)
        assertEquals(otherHash, hash(runBlocking { h.offlineStore.audio(otherOwner, original.id) }!!))
        h.offlineNetwork = false
        compose.runOnIdle { h.player.playOffline() }
        waitFor { h.player.state.value.playing && h.player.state.value.positionSeconds > 1 }
        assertEquals(PlaybackSource.OFFLINE, h.player.state.value.origin.source)
        compose.runOnIdle { h.player.stop(); h.cacheLocation.move(null) }
        waitFor { !h.cacheLocation.state.value.moving && h.offline.state.value.ready }
        assertFalse(h.cacheLocation.state.value.external)
        assertEquals(hashes, h.offline.state.value.tracks.associate { it.id to hash(it.uri!!) })
    }
    @Test fun insufficientCapacityAndProviderFailureKeepOriginalCache() {
        val old = h.offline.state.value.tracks.associate { it.id to it.uri!! }
        control("storage-space", "1"); move()
        assertFalse(h.cacheLocation.state.value.external)
        assertTrue(h.cacheLocation.state.value.message!!.contains("Недостаточно"))
        assertTrue(entries(TestStorageProvider.tree).isEmpty())
        control("storage-space", (2L * 1024 * 1024 * 1024).toString()); control("storage-fail-write", "true"); move()
        assertFalse(h.cacheLocation.state.value.external)
        assertEquals(old, h.offline.state.value.tracks.associate { it.id to it.uri!! })
        assertEquals(2, runBlocking { h.offlineStore.load(owner) }.size)
    }
    @Test fun interruptedCopyAndRestartRecoveryPreserveSourceAndRemovePartialFolder() {
        val old = h.offline.state.value.tracks.associate { it.id to hash(it.uri!!) }
        try {
            runBlocking { h.offlineStore.move(TestStorageProvider.tree.toString()) { done, _ -> if (done > 0) throw CancellationException("fixture cancellation") } }
            fail("Expected interrupted copy")
        } catch (_: CancellationException) { }
        assertTrue(entries(TestStorageProvider.tree).isEmpty())
        assertEquals(old, runBlocking { h.offlineStore.load(owner) }.associate { it.id to hash(it.uri!!) })
        val parent = Docs.buildDocumentUriUsingTree(TestStorageProvider.tree, "store")
        val partial = Docs.createDocument(resolver, parent, Docs.Document.MIME_TYPE_DIR, "YMPlayer2-offline-interrupted")!!
        h.context.getSharedPreferences("offline-location", 0).edit().putString("pending", partial.toString()).commit()
        assertEquals(2, runBlocking { dev.petrov.ymplayer2.offline.LikedFileStore(h.context).catalog(owner) }.size)
        assertTrue(entries(TestStorageProvider.tree).isEmpty())
        assertFalse(h.context.getSharedPreferences("offline-location", 0).contains("pending"))
    }
    @Test fun exportCancellationRetainsReadyMp3AndRemovesTemporaryFiles() {
        val tracks = List(50) { h.offline.state.value.tracks.first() }
        compose.runOnIdle { h.audioExporter.ask(AudioExportRequest("owner", "Cancel", tracks = tracks)); h.audioExporter.template("cancel-{number}"); h.audioExporter.start(TestStorageProvider.exportTree.toString()) }
        waitFor { h.audioExporter.state.value.completed > 0 }
        compose.runOnIdle { h.audioExporter.cancel() }; waitFor { !h.audioExporter.state.value.running }
        val rows = entries(TestStorageProvider.exportTree)
        assertEquals(h.audioExporter.state.value.completed, rows.size)
        assertTrue(rows.all { it.first.endsWith(".mp3") })
        assertTrue(rows.isNotEmpty()); rows.forEach { assertMp3(it.second) }
    }
    @Test fun disabledGlobalCacheRejectsFolderChangesAndRetainsTheConfiguredPath() {
        val previous = h.cacheLocation.state.value.label
        compose.runOnIdle { h.offline.setEnabled(false); h.cacheLocation.move(TestStorageProvider.tree.toString()) }
        waitFor { !h.cacheLocation.state.value.enabled }
        assertFalse(h.cacheLocation.state.value.moving)
        assertEquals(previous, h.cacheLocation.state.value.label)
        assertTrue(entries(TestStorageProvider.tree).isEmpty())
        compose.runOnIdle { h.offline.setEnabled(true) }
        waitFor { h.offline.state.value.ready }
        assertEquals(2, h.offline.state.value.tracks.size)
    }
    @Test fun controllerUsesTheSelectedProfilesOwnFolder() {
        val original = h.offline.state.value.tracks.associate { it.id to hash(it.uri!!) }
        move(); assertTrue(h.cacheLocation.state.value.external)
        compose.runOnIdle { h.player.switchProfile("road") }
        waitFor { h.offline.state.value.owner == OfflineOwner("road", "2") && h.offline.state.value.ready && h.cacheLocation.state.value.owner == OfflineOwner("road", "2") }
        assertFalse(h.cacheLocation.state.value.external)
        compose.runOnIdle { h.player.switchProfile("owner") }
        waitFor { h.offline.state.value.owner == owner && h.offline.state.value.ready && h.cacheLocation.state.value.owner == owner }
        assertTrue(h.cacheLocation.state.value.external)
        assertEquals(original, h.offline.state.value.tracks.associate { it.id to hash(it.uri!!) })
    }
    @Test fun selectingExistingCacheAsksForConfirmationAndGlobalDisableCancelsTheSelection() {
        move()
        val original = h.offline.state.value.tracks.associate { it.id to it.uri }
        compose.runOnIdle { h.cacheLocation.move(TestStorageProvider.tree.toString()) }
        waitFor { h.cacheLocation.state.value.selection != null && !h.cacheLocation.state.value.moving }
        assertEquals(original, h.offline.state.value.tracks.associate { it.id to it.uri })
        compose.runOnIdle { h.offline.setEnabled(false) }
        waitFor { h.cacheLocation.state.value.selection == null }
        compose.runOnIdle { h.cacheLocation.confirm("0"); h.offline.setEnabled(true) }
        waitFor { h.offline.state.value.ready }
        assertEquals(original, h.offline.state.value.tracks.associate { it.id to it.uri })
    }
    @Test fun blockedSyncResolutionDoesNotBlockAnAlreadyCachedTrack() {
        val damaged = h.offline.state.value.tracks.first { it.tasteTarget().key == "1" }
        File(Uri.parse(damaged.uri).path!!).writeBytes(byteArrayOf(1, 2, 3))
        val entered = CompletableDeferred<Unit>(); val gate = CompletableDeferred<String>()
        runBlocking {
            val sync = launch { h.offlineStore.sync(owner, damaged, { entered.complete(Unit); gate.await() }, { true }, {}) }
            try {
                withTimeout(5000) { entered.await() }
                assertNotNull("A stalled network resolver must not block cached playback", withTimeout(5000) { h.offlineStore.audio(owner, "yandex:2:7") })
            } finally { sync.cancelAndJoin() }
        }
    }
    @Test fun movingALikedCachePreservesThePausedWaveQueueAndItsNextTrack() {
        compose.runOnIdle { h.player.playMyWave() }
        waitFor { h.player.state.value.playing && h.player.state.value.positionSeconds >= 1 }
        compose.runOnIdle { h.player.toggle() }
        waitFor { !h.player.state.value.playing && h.player.state.value.queue.size >= 10 }
        val before = h.player.state.value
        move()
        assertFalse(h.player.state.value.playing)
        assertEquals(before.current?.id, h.player.state.value.current?.id)
        assertEquals(before.queue.map { it.id }, h.player.state.value.queue.map { it.id })
        assertTrue(h.player.state.value.positionSeconds >= before.positionSeconds - 1)
        val next = before.queue[before.queue.indexOfFirst { it.id == before.current?.id } + 1].id
        compose.runOnIdle { h.player.toggle(); h.player.skip(1) }
        waitFor { h.player.state.value.playing && h.player.state.value.current?.id == next }
    }
    private fun export(request: AudioExportRequest, template: String) {
        compose.runOnIdle { h.audioExporter.ask(request); h.audioExporter.template(template); h.audioExporter.start(TestStorageProvider.exportTree.toString()) }
        waitFor { !h.audioExporter.state.value.running }
        assertEquals(h.audioExporter.state.value.toString(), 0, h.audioExporter.state.value.failed)
        assertEquals(h.audioExporter.state.value.toString(), request.tracks?.size ?: 2, h.audioExporter.state.value.completed)
    }
    private fun read(uri: String) = resolver.openInputStream(Uri.parse(uri))!!.use { it.readBytes() }
    private fun embedded(uri: String): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(compose.activity, Uri.parse(uri))
            retriever.embeddedPicture
        } finally { retriever.release() }
    }
    private fun withoutId3(bytes: ByteArray): ByteArray {
        if (String(bytes, 0, 3, Charsets.US_ASCII) != "ID3") return bytes
        var size = 0
        for (index in 6..9) size = (size shl 7) or (bytes[index].toInt() and 127)
        return bytes.copyOfRange(10 + size, bytes.size)
    }
    @Test fun mp3CacheAndOldCacheExportUseRealEmbeddedArtwork() {
        val instruments = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val source = File.createTempFile("cover-source", ".mp3", h.context.cacheDir)
        val picture = File.createTempFile("expected-cover", ".png", h.context.cacheDir)
        try {
            val mpeg = withoutId3(instruments.context.assets.open("cover.mp3").use { it.readBytes() })
            source.writeBytes(mpeg)
            val bitmap = Bitmap.createBitmap(17, 13, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(69, 115, 208))
            picture.outputStream().use { stream -> assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) }
            bitmap.recycle()
            val expected = picture.readBytes()
            val origin = Uri.fromFile(source).toString()
            val pictureUri = Uri.fromFile(picture).toString()
            val input = Track("yandex:embedded-mp3", "Мой трек", "Исполнитель", "Альбом", Source.YANDEX,
                0, false, artworkUri = pictureUri)
            val fresh = runBlocking { h.offlineStore.sync(owner, input, { origin }, { true }, {}).track }!!
            val freshFile = File(Uri.parse(fresh.uri!!).path!!)
            assertFalse(File(freshFile.parentFile, freshFile.nameWithoutExtension + ".cover").exists())
            assertArrayEquals(expected, embedded(fresh.uri!!))
            assertArrayEquals(expected, read(fresh.artworkUri!!))
            assertArrayEquals(mpeg, withoutId3(freshFile.readBytes()))

            RandomAccessFile(freshFile, "rw").use {
                val offset = it.length() - 1
                it.seek(offset)
                val last = it.readUnsignedByte()
                it.seek(offset)
                it.writeByte(last xor 1)
            }
            assertArrayEquals(expected, embedded(fresh.uri!!))
            assertTrue(picture.delete())
            var audioReplaced = false
            val repaired = runBlocking {
                h.offlineStore.sync(owner, input, { audioReplaced = true; origin }, { true }, {})
            }
            assertTrue(audioReplaced)
            assertFalse(repaired.audioFailed)
            assertFalse(repaired.coverFailed)
            assertArrayEquals(expected, embedded(repaired.track!!.uri!!))
            assertArrayEquals(mpeg, withoutId3(freshFile.readBytes()))
            picture.writeBytes(expected)

            val oldInput = input.copy(id = "yandex:3:7")
            val before = runBlocking { h.offlineStore.sync(owner, oldInput.copy(artworkUri = null), { origin }, { true }, {}).track }!!
            val audio = File(Uri.parse(before.uri!!).path!!)
            val oldCover = File(audio.parentFile, audio.nameWithoutExtension + ".cover")
            oldCover.writeBytes(expected)
            val coverHash = MessageDigest.getInstance("SHA-256").digest(expected)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            File(oldCover.parentFile, oldCover.name + ".sha256").writeText(coverHash)
            val metadata = File(audio.parentFile, audio.nameWithoutExtension + ".json")
            metadata.writeText(org.json.JSONObject(metadata.readText()).put("artwork", pictureUri)
                .put("coverSource", pictureUri).put("coverBytes", oldCover.length()).toString())
            assertTrue(picture.delete())
            val requests = h.resolvedQualities.size
            compose.runOnIdle {
                h.tasteLists["owner" to TasteKind.TRACK] = TasteList(setOf("3"))
                h.offlineSnapshotOverride = LikedSnapshot(setOf("3"), listOf(oldInput))
                h.offline.sync()
            }
            waitFor { !h.offline.state.value.running && h.offline.state.value.tracks.singleOrNull()?.id == oldInput.id }
            val oldTrack = h.offline.state.value.tracks.single()
            h.offlineNetwork = false
            h.streamFailure = MusicFailure.NETWORK
            export(AudioExportRequest("owner", "Legacy", tracks = listOf(oldTrack)), "legacy-{number}")
            assertArrayEquals(expected, embedded(entries(TestStorageProvider.exportTree).single().second.toString()))
            assertEquals(TestStorageProvider.exportTree.toString(), h.audioExporter.lastDestination())
            assertTrue("A regular export still has access to the legacy cover", oldCover.exists())

            compose.runOnIdle {
                h.offlineNetwork = true
                h.offline.verifyAndRepair()
            }
            waitFor { !h.offline.state.value.running }
            val fixed = h.offline.state.value
            assertEquals(0, fixed.audioFailures)
            assertEquals(0, fixed.coverFailures)
            assertEquals(requests, h.resolvedQualities.size)
            assertFalse(oldCover.exists())
            assertArrayEquals(mpeg, withoutId3(audio.readBytes()))
            assertArrayEquals(expected, embedded(fixed.tracks.single().uri!!))
            val reopened = runBlocking { dev.petrov.ymplayer2.offline.LikedFileStore(h.context).catalog(owner) }
            assertArrayEquals(expected, read(reopened.first { it.id == oldInput.id }.artworkUri!!))
            move()
            val moved = h.offline.state.value.tracks.single()
            assertEquals("content", Uri.parse(moved.uri!!).scheme)
            assertArrayEquals(expected, read(moved.artworkUri!!))

            val wav = h.library.testTracks.first().copy(artworkUri = moved.artworkUri)
            export(AudioExportRequest("owner", "WAV", tracks = listOf(wav)), "wav-{number}")
            val transcoded = entries(TestStorageProvider.exportTree).single { it.first.startsWith("wav-") }.second
            assertMp3(transcoded)
            assertArrayEquals(expected, embedded(transcoded.toString()))
        } finally {
            source.delete()
            picture.delete()
        }
    }
    private fun assertMp3(uri: Uri) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(compose.activity, uri, null)
            val format = extractor.getTrackFormat(0)
            assertEquals("audio/mpeg", format.getString(MediaFormat.KEY_MIME))
            // Legacy extractors may omit duration for a SAF descriptor. Check
            // the complete real packet timeline instead of optional metadata.
            extractor.selectTrack(0)
            val packet = java.nio.ByteBuffer.allocate(4 * 1024 * 1024)
            var lastTime = -1L
            while (extractor.sampleTrackIndex >= 0) {
                packet.clear()
                val read = extractor.readSampleData(packet, 0)
                if (read < 0) break
                assertTrue(read > 0)
                assertTrue(extractor.sampleTime >= lastTime)
                lastTime = extractor.sampleTime
                if (!extractor.advance()) break
            }
            assertTrue(lastTime > 20_000_000)
            assertTrue(resolver.openInputStream(uri)!!.use { val bytes = ByteArray(3); it.read(bytes) == 3 && bytes.contentEquals("ID3".toByteArray()) })
        } finally { extractor.release() }
    }
    @Test fun savedBookExportsToNestedSafWithoutAConnectionAndKeepsExistingFiles() {
        val bookOwner = BookOwner("owner", "1")
        val edition = h.books.first
        compose.runOnIdle {
            h.books.favorites[bookOwner] = mutableSetOf(edition.id)
            h.downloads.automatic(bookOwner, true)
            h.downloads.refresh(bookOwner, listOf(edition))
        }
        waitFor { edition.id in h.downloads.state.value.ready }
        val cached = h.downloads.state.value.ready.getValue(edition.id)
        val request = AudioExportRequest("owner", edition.title, book = BookMp3Export(bookOwner, cached, "Неизвестный автор"))
        val tree = TestStorageProvider.exportTree
        val calls = h.resolved.size
        val old = h.audioExporter.state.value.quality
        try {
            compose.runOnIdle {
                h.streamFailure = MusicFailure.NETWORK
                h.audioExporter.ask(request)
                h.audioExporter.quality(Mp3Quality.KBPS128)
            }
            fun save() {
                compose.runOnIdle { h.audioExporter.start(tree.toString()) }
                waitFor { !h.audioExporter.state.value.running }
                assertEquals(h.audioExporter.state.value.toString(), 3, h.audioExporter.state.value.completed)
                assertEquals(calls, h.resolved.size)
            }
            save()
            val author = entries(tree).single()
            assertEquals("Неизвестный автор", author.first)
            val work = entries(tree, author.second).single()
            assertEquals(edition.title, work.first)
            val files = entries(tree, work.second).sortedBy { it.first }
            assertEquals(listOf("01. Часть 1.mp3", "02. Часть 2.mp3", "03. Часть 3.mp3"), files.map { it.first })
            files.forEach { assertMp3(it.second) }
            val first = hash(files.first().second.toString())
            save()
            assertEquals(1, entries(tree).size)
            assertEquals(6, entries(tree, work.second).size)
            assertEquals(first, hash(files.first().second.toString()))
        } finally {
            compose.runOnIdle { h.audioExporter.dismiss(); h.audioExporter.quality(old); h.streamFailure = null }
        }
    }

    @Test fun offlineWavExportsRealMp3WithoutNetworkAndNeverOverwritesCollision() {
        val calls = h.resolvedQualities.size; h.offlineNetwork = false
        val request = AudioExportRequest("owner", "Offline", tracks = h.offline.state.value.tracks)
        export(request, "{number} - {title}")
        val first = entries(TestStorageProvider.exportTree)
        assertEquals(2, first.size); first.forEach { assertMp3(it.second) }
        val hashes = first.associate { it.first to hash(it.second.toString()) }
        export(request, "{number} - {title}")
        val all = entries(TestStorageProvider.exportTree)
        assertEquals(4, all.size); assertEquals(2, all.count { it.first.endsWith(" (2).mp3") })
        assertEquals(hashes, all.filter { it.first in hashes }.associate { it.first to hash(it.second.toString()) })
        assertEquals(calls, h.resolvedQualities.size)
    }
    @Test fun newExportCleansInterruptedPartsButKeepsPublishedFilesWithStableDocumentIds() {
        val parent = Docs.buildDocumentUriUsingTree(TestStorageProvider.exportTree, "export")
        val partName = ".YMPlayer2-export-recovery.part"
        val part = Docs.createDocument(resolver, parent, "application/octet-stream", partName)!!
        resolver.openOutputStream(part)!!.use { it.write(byteArrayOf(1, 2, 3)) }
        val ready = Docs.createDocument(resolver, parent, "audio/mpeg", "kept.mp3")!!
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("cover.mp3").use { input -> resolver.openOutputStream(ready)!!.use(input::copyTo) }
        val before = hash(ready.toString())
        h.context.getSharedPreferences("mp3-export", 0).edit().putString("temporary", org.json.JSONObject()
            .put(part.toString(), partName).put(ready.toString(), ".YMPlayer2-export-already-renamed.part").toString()).commit()
        export(AudioExportRequest("owner", "Recovery", tracks = h.offline.state.value.tracks), "recovered-{number}")
        assertEquals(3, entries(TestStorageProvider.exportTree).size)
        assertEquals(before, hash(ready.toString()))
        assertFalse(entries(TestStorageProvider.exportTree).any { it.first.endsWith(".part") })
        assertEquals("{}", h.context.getSharedPreferences("mp3-export", 0).getString("temporary", null))
    }
    @Test fun anExportDialogFromThePreviousAccountCannotStartAfterSignOut() {
        compose.runOnIdle { h.audioExporter.ask(AudioExportRequest("owner", "Old account", tracks = h.offline.state.value.tracks)); h.auth.signOut() }
        waitFor { h.auth.state.value.phase == AuthPhase.SIGNED_OUT }
        compose.runOnIdle { h.audioExporter.start(TestStorageProvider.exportTree.toString()) }
        assertFalse(h.audioExporter.state.value.running)
        assertTrue(entries(TestStorageProvider.exportTree).isEmpty())
    }
    private fun withRemoteRecording(paddingMiB: Int = 0, use: (String) -> Unit) {
        val source = resolver.openInputStream(Uri.parse(h.library.testTracks.first().uri))!!.use { it.readBytes() }
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val headers = java.util.concurrent.atomic.AtomicReference<List<String>>()
        val worker = Thread {
          runCatching { server.accept().use { client ->
                val input = client.getInputStream().bufferedReader(); val lines = mutableListOf<String>()
                while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break; lines += line }
                headers.set(lines)
                client.getOutputStream().use { output ->
                    output.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${source.size + paddingMiB * 1024 * 1024}\r\nConnection: close\r\n\r\n".toByteArray())
                    output.write(source)
                    if (paddingMiB > 0) {
                        val zero = ByteArray(1024 * 1024)
                        repeat(paddingMiB) { output.write(zero) }
                    }
                }
            } }
        }.apply { isDaemon = true; start() }
        try {
            use("http://127.0.0.1:${server.localPort}/fixture.wav")
            assertTrue(headers.get().any { it.equals("User-Agent: Yandex-Music-API", true) })
        } finally { server.close(); worker.join(2000) }
    }

    @Test fun bookSourceCanExceedTheSongDownloadLimit() {
        // Keep the synthetic WAV short, but exercise the full stream and byte count over loopback.
        val edition = h.books.first.copy(title = "А. Петров. «Острова»", chapterCount = 1)
        val full = h.books.details(edition)
        val book = BookMp3Export(BookOwner("owner", "1"), full.copy(chapters = full.chapters.take(1)), "Неизвестный автор")
        val directory = File(compose.activity.cacheDir, "large-book-" + java.util.UUID.randomUUID())
        assertTrue(directory.mkdir())
        try {
            withRemoteRecording(paddingMiB = 128) { url ->
                compose.runOnIdle {
                    h.testStream = url
                    h.audioExporter.ask(AudioExportRequest("owner", edition.title, book = book))
                    h.audioExporter.start(Uri.fromFile(directory).toString())
                }
                waitFor { !h.audioExporter.state.value.running }
                assertEquals(h.audioExporter.state.value.toString(), 1, h.audioExporter.state.value.completed)
                val output = File(directory, "А. Петров/Острова/01. Часть 1.mp3")
                assertEquals(listOf(output), directory.walk().filter { it.isFile }.toList())
                assertMp3(Uri.fromFile(output))
            }
        } finally {
            compose.runOnIdle { h.testStream = null; h.audioExporter.cancel() }
            waitFor { !h.audioExporter.state.value.running }
            directory.deleteRecursively()
        }
    }

    @Test fun remoteSourceIsDownloadedToDestinationWithTheWorkingMusicUserAgent() {
        withRemoteRecording { url ->
            val track = h.library.testTracks.first().copy(uri = url)
            compose.runOnIdle { h.audioExporter.ask(AudioExportRequest("owner", "Network", tracks = listOf(track))); h.audioExporter.template("network-{number}"); h.audioExporter.start(TestStorageProvider.exportTree.toString()) }
            waitFor { !h.audioExporter.state.value.running }
            assertEquals(h.audioExporter.state.value.toString(), 1, h.audioExporter.state.value.completed)
            assertEquals(0, h.audioExporter.state.value.failed)
            val rows = entries(TestStorageProvider.exportTree); assertEquals(1, rows.size); assertMp3(rows.single().second)
            assertEquals("{}", h.context.getSharedPreferences("mp3-export", 0).getString("temporary", null))
        }
    }
    @Test fun albumAndPlaylistExportFetchEveryPage() {
        export(AudioExportRequest("owner", "Album", entity = MusicEntity("7", "Album", MusicKind.ALBUMS)), "album-{number}")
        export(AudioExportRequest("owner", "Playlist", entity = MusicEntity("1:7", "Playlist", MusicKind.PLAYLISTS)), "list-{number}")
        assertEquals(setOf("album-01.mp3", "album-02.mp3", "list-01.mp3", "list-02.mp3"), entries(TestStorageProvider.exportTree).map { it.first }.toSet())
    }
    @Test fun templateHelpPreviewValidationAndPersistence() {
        compose.runOnIdle { h.audioExporter.ask(AudioExportRequest("owner", "Offline", tracks = h.offline.state.value.tracks)) }
        compose.onNodeWithTag("export_template").performTextReplacement("{number}_{title}.MP3")
        compose.onNodeWithTag("export_name_preview").assertTextContains("01_", substring = true)
        compose.onNodeWithTag("export_template_help").performClick()
        compose.onNodeWithText("Переменные шаблона").assertIsDisplayed()
        compose.onNodeWithTag("export_help_close").performClick()
        compose.onNodeWithTag("export_template").performTextReplacement("{unknown}")
        compose.onNodeWithTag("export_choose_folder").assertIsNotEnabled()
        compose.onNodeWithTag("export_template").performTextReplacement("{artist} - {title}")
        compose.onNodeWithTag("export_choose_folder").assertIsEnabled()
        assertEquals("{artist} - {title}", h.context.getSharedPreferences("mp3-export", 0).getString("template", null))
    }
    @Test fun exportQualityHasExplicitChoicesAndPersistsWithoutChangingPlayback() {
        val before = h.player.state.value.current?.id
        compose.runOnIdle { h.audioExporter.ask(AudioExportRequest("owner", "Offline", tracks = h.offline.state.value.tracks)) }
        for (kbps in listOf(128, 192, 256, 320)) compose.onNodeWithTag("export_quality_$kbps").assertExists()
        compose.onNodeWithTag("export_quality_auto").assertDoesNotExist()
        compose.onNodeWithTag("export_quality_192").performScrollTo().performClick().assertIsSelected()
        assertEquals(Mp3Quality.KBPS192, h.audioExporter.state.value.quality)
        assertEquals(192, h.context.getSharedPreferences("mp3-export", 0).getInt("kbps", 0))
        compose.runOnIdle { h.audioExporter.dismiss(); h.audioExporter.ask(AudioExportRequest("owner", "Again", tracks = h.offline.state.value.tracks)) }
        compose.onNodeWithTag("export_quality_192").assertIsSelected()
        assertEquals(before, h.player.state.value.current?.id)
    }
    @Test fun exportDialogAndHelpFollowAllEightLanguagesWithoutTranslatingTrackNames() {
        val track = h.offline.state.value.tracks.first().copy(title = "My Original Title", artist = "Original Artist")
        compose.runOnIdle { h.audioExporter.ask(AudioExportRequest("owner", "User collection", tracks = listOf(track))); h.audioExporter.template(ExportFileName.DEFAULT) }
        try {
            for (language in AppLanguages.available) {
                compose.runOnIdle { AppLanguages.select(language.tag) }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText(trMessage("Экспорт MP3")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(trMessage("Экспорт MP3")).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText(trMessage("Качество MP3")).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText(trMessage("Битрейт: 192 кбит/с")).assertExists()
                compose.onNodeWithTag("export_name_preview").assertTextContains("Original Artist - My Original Title", substring = true)
                compose.onNodeWithTag("export_template_help").performScrollTo().performClick()
                compose.onNodeWithText(trMessage("Переменные шаблона")).performScrollTo().assertIsDisplayed()
                val help = compose.onAllNodes(hasText("{number}", substring = true)).fetchSemanticsNodes()
                assertTrue(language.tag, help.isNotEmpty())
                compose.onNodeWithTag("export_help_close").performClick()
                if (language.tag in listOf("ru", "en")) {
                    compose.waitForIdle()
                    Thread.sleep(150) // Wait for the platform window to draw the already-verified Compose state.
                    val instrument = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                    instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
                        File(compose.activity.getExternalFilesDir(null), "export-${language.tag}.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
                    }
                }
            }
        } finally { compose.runOnIdle { AppLanguages.select("ru") } }
    }
}
