@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package dev.petrov.ymplayer2

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.playback.AndroidPlayback
import dev.petrov.ymplayer2.playback.onlineDataSourceFactory
import dev.petrov.ymplayer2.playback.sessionPlayer
import dev.petrov.ymplayer2.shell.*
import kotlinx.coroutines.*

/** Explicit debug-only provider fixture. Real Media3, isolated checkpoints, no Yandex/user credentials. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OnlineHarness(app: Application) : AndroidViewModel(app) {
    val internet = FixtureInternetConnection()
    var profileOverrides: List<Profile>? = null
    val library: IndexedLocalLibrary = object : IndexedLocalLibrary by (app as PlayerApplication).library {
        // These are explicit test identities, independent of the real app's editable user list.
        override val profiles get() = profileOverrides ?: DemoCatalog().profiles
        override val users: UserProfiles? = null
    }
    private fun fixtureTracks(): List<Track> = runBlocking { library.pageTracks(CatalogFilter(), limit = 2).items }
    internal val context = object : ContextWrapper(app) {
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("online-fixture-$name", mode)
        override fun getFilesDir() = java.io.File(super.getFilesDir(), "online-fixture").apply { mkdirs() }
        private val bookTestFolder by lazy { java.io.File(super.getCacheDir(), "book-fixture-" + java.util.UUID.randomUUID()) }
        override fun getNoBackupFilesDir() = bookTestFolder.apply { mkdirs() }
    }
    init {
        for (name in listOf("playback", "local-list-queues", "local-list-progress", "book-progress", "book-navigation", "book-downloads", "book-folders"))
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        // Each harness starts independently. The test provider is destructively reset by
        // individual fixtures; its old folder bindings must not survive into another test.
        for (name in listOf("offline-location", "offline-locations-v2"))
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }
    private val sessions = mutableMapOf("owner" to session("1"), "road" to session("2"))
    var accountReadGate: CompletableDeferred<Unit>? = null
    val auth = AccountAuth({ library.profiles }, object : DeviceAuthApi {
        override val configured = true
        override suspend fun requestCode(profileId: String): DeviceChallenge = error("fixture login not supported")
        override suspend fun poll(code: DeviceChallenge): TokenPoll = error("fixture login not supported")
        override suspend fun account(credentials: OAuthCredentials) = YandexAccount("1", "Тестовый слушатель")
    }, object : AccountStore {
        override suspend fun read(profileId: String): AccountSession? {
            accountReadGate?.await()
            return sessions[profileId]
        }
        override suspend fun write(profileId: String, session: AccountSession?) { if (session == null) sessions.remove(profileId) else sessions[profileId] = session }
    }, viewModelScope)
    var failure: MusicFailure? = null
    @Volatile var testStream: String? = null
    @Volatile var streamFailure: MusicFailure? = null
    @Volatile var streamHttpStatus: Int? = null
    @Volatile var streamDelayMillis = 0L
    @Volatile var brokenStreamTrackIds: Set<String> = emptySet()
    @Volatile var streamGates: Map<String, CompletableDeferred<Unit>> = emptyMap()
    val resolved = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
    var requests = 0
    var onlineTrackCount = 2
    var topSearchPages = emptyMap<Int, MusicPage>()
    val cloudRows = mutableMapOf("owner" to mutableListOf(CloudPlaylist("77", "1", "Дорожный плейлист")),
        "road" to mutableListOf(CloudPlaylist("88", "2", "Другой аккаунт")))
    val cloudWrites = mutableListOf<String>()
    var cloudGate: CompletableDeferred<Unit>? = null
    var cloudFailAdd = false
    val cloudTracks = mutableMapOf<String, List<CloudPlaylistEntry>>()
    val cloudRevisions = mutableMapOf<String, Long>()
    var cloudFailAfterEdit = false
    fun seedCloudEditor() {
        cloudTracks["owner:77"] = listOf(CloudPlaylistEntry("1", "7", "Первый трек", "Первый исполнитель"),
            CloudPlaylistEntry("2", "7", "Второй трек", "Второй исполнитель"), CloudPlaylistEntry("1", "7", "Первый трек", "Первый исполнитель"))
        cloudRows.getValue("owner")[0] = cloudRows.getValue("owner")[0].copy(trackCount = 3)
        cloudRevisions["owner:77"] = 1
    }
    val online = OnlineMusic(auth, object : OnlineMusicApi {
        override suspend fun page(profileId: String, request: MusicRequest, page: Int): MusicPage {
            requests++; delay(50)
            failure?.let { throw MusicException(it) }
            if (request.query == "empty") return MusicPage(emptyList())
            if (request.topSearch && request.entity == null && topSearchPages.isNotEmpty())
                return topSearchPages[page] ?: MusicPage(emptyList())
            if (request.kind == MusicKind.PLAYLISTS && request.entity == null) return MusicPage(cloudRows[profileId].orEmpty().map {
                MusicEntry("PLAYLISTS:${it.ownerId}:${it.id}", it.title, "${it.trackCount} треков", entity = it.entity())
            })
            if (request.entity?.kind == MusicKind.ARTISTS && request.kind == MusicKind.ALBUMS) return MusicPage(listOf(MusicEntry("album:7", "Тестовый альбом", "Альбом", entity = MusicEntity("7", "Тестовый альбом", MusicKind.ALBUMS))))
            if (request.kind == MusicKind.ARTISTS && request.entity == null) return MusicPage(listOf(MusicEntry("artist:5", "Первый исполнитель", "Исполнитель", entity = MusicEntity("5", "Первый исполнитель", MusicKind.ARTISTS))))
            if (request.kind != MusicKind.TRACKS && request.entity == null) return MusicPage(listOf(MusicEntry("album:7", "Тестовый альбом", "Два трека", entity = MusicEntity("7", "Тестовый альбом", MusicKind.ALBUMS))))
            val rows = (1..onlineTrackCount).map { id ->
                val track = onlineTrack(id)
                MusicEntry(track.id, track.title, track.artist, track)
            }
            return MusicPage(if (page == 0) rows.take(1) else rows.drop(1), if (page == 0 && rows.size > 1) 1 else null)
        }
        override suspend fun stream(profileId: String, trackId: String, quality: AudioQuality): String = auth.withSession(profileId) {
            resolvedQualities += trackId to quality
            resolved += profileId to trackId
            delay(streamDelayMillis)
            streamGates[trackId]?.await()
            testStream?.let { return@withSession it }
            streamFailure?.let { throw MusicException(it, streamHttpStatus) }
            if (trackId in brokenStreamTrackIds) return@withSession android.provider.DocumentsContract.buildDocumentUriUsingTree(
                android.net.Uri.parse(fixtureTracks().first().uri), "broken.wav").toString()
            fixtureTracks()[(trackId.removePrefix("yandex:").substringBefore(':').toInt() - 1) % 2].uri!!
        }
    }, viewModelScope)
    val cloudPlaylists = CloudPlaylists(auth, object : CloudPlaylistApi {
        override suspend fun list(owner: PlaylistOwner) = cloudRows[owner.profileId].orEmpty().toList()
        override suspend fun create(owner: PlaylistOwner, title: String): CloudPlaylist {
            cloudWrites += "create:${owner.profileId}"; cloudGate?.await()
            val p = CloudPlaylist("${100 + cloudWrites.size}", owner.accountId, title)
            cloudRows.getOrPut(owner.profileId) { mutableListOf() }.add(p); return p
        }
        override suspend fun add(owner: PlaylistOwner, playlist: CloudPlaylist, track: Track): CloudPlaylist {
            cloudWrites += "add:${playlist.id}"; cloudGate?.await()
            if (cloudFailAdd) throw MusicException(MusicFailure.NETWORK)
            val updated = playlist.copy(trackCount = playlist.trackCount + 1)
            val key = "${owner.profileId}:${playlist.id}"
            cloudTracks[key] = cloudTracks[key].orEmpty() + CloudPlaylistEntry(track.cloudTrackKey()!!.first, track.cloudTrackKey()!!.second, track.title, track.artist)
            cloudRevisions[key] = (cloudRevisions[key] ?: 1) + 1
            val rows = cloudRows.getValue(owner.profileId); rows[rows.indexOfFirst { it.id == playlist.id }] = updated
            return updated
        }
        override suspend fun delete(owner: PlaylistOwner, playlist: CloudPlaylist) {
            cloudWrites += "delete:${playlist.id}"; cloudGate?.await()
            cloudRows.getValue(owner.profileId).removeAll { it.id == playlist.id }
        }
        override suspend fun load(owner: PlaylistOwner, playlist: CloudPlaylist): CloudPlaylistSnapshot {
            val key = "${owner.profileId}:${playlist.id}"
            return CloudPlaylistSnapshot(cloudRows.getValue(owner.profileId).first { it.id == playlist.id }, cloudRevisions[key] ?: 1, cloudTracks[key].orEmpty())
        }
        override suspend fun rename(owner: PlaylistOwner, snapshot: CloudPlaylistSnapshot, title: String): CloudPlaylistSnapshot {
            cloudWrites += "rename:$title"; cloudGate?.await()
            val rows = cloudRows.getValue(owner.profileId); val index = rows.indexOfFirst { it.id == snapshot.playlist.id }
            rows[index] = rows[index].copy(title = title)
            cloudRevisions["${owner.profileId}:${snapshot.playlist.id}"] = snapshot.revision + 1
            if (cloudFailAfterEdit) throw MusicException(MusicFailure.NETWORK)
            return load(owner, snapshot.playlist)
        }
        override suspend fun edit(owner: PlaylistOwner, snapshot: CloudPlaylistSnapshot, change: CloudTrackEdit): CloudPlaylistSnapshot {
            cloudWrites += "edit:$change"; cloudGate?.await()
            val key = "${owner.profileId}:${snapshot.playlist.id}"
            if ((cloudRevisions[key] ?: 1) != snapshot.revision) throw MusicException(MusicFailure.RESPONSE, 409)
            val tracks = snapshot.edited(change); cloudTracks[key] = tracks; cloudRevisions[key] = snapshot.revision + 1
            val rows = cloudRows.getValue(owner.profileId); val index = rows.indexOfFirst { it.id == snapshot.playlist.id }
            rows[index] = rows[index].copy(trackCount = tracks.size)
            if (cloudFailAfterEdit) throw MusicException(MusicFailure.NETWORK)
            return load(owner, snapshot.playlist)
        }
    }, viewModelScope, online::playlistChanged)
    var collaborators = false
    var longLabels = false
    val equalizerRequests = mutableListOf<Boolean>()
    fun onlineTrack(id: Int): Track = fixtureTracks()[(id - 1) % 2].copy(id = "yandex:$id:7", title = if (longLabels) "Очень длинное название композиции — концертная версия с дополнительными исполнителями $id" else "Онлайн: трек $id",
        source = Source.YANDEX, offline = false, uri = null, artworkUri = null, artists = listOf(ArtistRef(if (id % 2 == 1) "5" else "6", if (id % 2 == 1) "Первый исполнитель" else "Второй исполнитель")) + if (collaborators) listOf(ArtistRef("8", "Совместный исполнитель")) else emptyList(), albumId = "7")
    val tasteLists = mutableMapOf<Pair<String, TasteKind>, TasteList>()
    val tasteWrites = mutableListOf<Pair<TasteTarget, TasteAction>>()
    var tasteReadGate: CompletableDeferred<Unit>? = null
    var tasteReadFailure: MusicFailure? = null
    val taste = MusicTaste(auth, object : MusicTasteApi {
        override suspend fun taste(profileId: String, kind: TasteKind): TasteList {
            tasteReadGate?.await()
            tasteReadFailure?.let { throw MusicException(it) }
            return tasteLists[profileId to kind] ?: TasteList()
        }
        override suspend fun react(profileId: String, target: TasteTarget, action: TasteAction) {
            tasteWrites += target to action
            val key = profileId to target.kind; val old = tasteLists[key] ?: TasteList()
            tasteLists[key] = when (action) {
                TasteAction.LIKE -> old.copy(liked = old.liked + target.key, blocked = old.blocked - target.key)
                TasteAction.UNLIKE -> old.copy(liked = old.liked - target.key)
                TasteAction.BLOCK -> old.copy(blocked = old.blocked + target.key, liked = old.liked - target.key)
                TasteAction.UNBLOCK -> old.copy(blocked = old.blocked - target.key)
            }
        }
    }, viewModelScope, online::refreshCollection)
    var offlineArtwork: String? = null
    var offlineSnapshotOverride: LikedSnapshot? = null
    val audioQuality = loadAudioQuality(context)
    val resolvedQualities = java.util.concurrent.CopyOnWriteArrayList<Pair<String, AudioQuality>>()
    fun restoredAudioQuality() = loadAudioQuality(context).state.value
    var offlineNetwork = true
    val offlineStore = dev.petrov.ymplayer2.offline.LikedFileStore(context)
    val offline = OfflineMusic(auth, taste, object : LikedMusicApi {
        override suspend fun keys(profileId: String) = offlineSnapshotOverride?.keys ?: tasteLists[profileId to TasteKind.TRACK]?.listKeys().orEmpty()
        override suspend fun snapshot(profileId: String): LikedSnapshot {
            failure?.let { throw MusicException(it) }
            offlineSnapshotOverride?.let { return it }
            val keys = keys(profileId)
            return LikedSnapshot(keys, keys.map { onlineTrack(it.toInt()).copy(artworkUri = offlineArtwork) })
        }
        private fun TasteList.listKeys() = liked - blocked
    }, online.api, offlineStore, viewModelScope, network = { offlineNetwork }, cacheQuality = { audioQuality.state.value.cache })
    val cacheLocation: dev.petrov.ymplayer2.offline.CacheLocationController by lazy {
        dev.petrov.ymplayer2.offline.CacheLocationController(offlineStore, offline, viewModelScope) { audioExporter.state.value.running }
    }
    val audioExporter: dev.petrov.ymplayer2.offline.AudioExporter by lazy {
        dev.petrov.ymplayer2.offline.AudioExporter(context, auth, online.api, offline, cacheLocation, viewModelScope, books = downloads)
    }
    var waveDelayMillis = 100L
    var waveInitialId = 1
    var waveRequestGates: Map<Int, CompletableDeferred<Unit>> = emptyMap()
    var waveArtworkUris: Map<Int, String> = emptyMap()
    var waveArtworkLoader: suspend (Track) -> Unit = {}
    var waveFailure: MusicFailure? = null
    var waveFailuresRemaining = 0
    val waveRequests = mutableListOf<Int>()
    var waveEchoOnce: Int? = null
    var waveRecoveryNeedsDrainedCursor = false
    var waveHistoryReply = emptyList<Int>()
    val waveRecoveryCursors = mutableListOf<String?>()
    val waveFeedback = mutableListOf<Triple<String, WaveTrack, WaveFeedback>>()
    val waveSelections = mutableListOf<WaveRequest>()
    var waveOptionsFailure: MusicFailure? = null
    val waveApi = object : MyWaveApi {
        private suspend fun batch(id: Int): WaveBatch {
            waveRequests += id
            delay(waveDelayMillis); waveRequestGates[id]?.await(); waveFailure?.let { throw MusicException(it) }
            if (waveFailuresRemaining > 0) { waveFailuresRemaining--; throw MusicException(MusicFailure.NETWORK) }
            val session = if (waveRecoveryNeedsDrainedCursor) "" else "session"
            val track = onlineTrack(id).copy(artworkUri = waveArtworkUris[id])
            return WaveBatch(listOf(WaveTrack(track, "batch$id", sessionId = session)), session, id.toString())
        }
        private suspend fun repeatedHistory(request: WaveRequest): WaveBatch = batch(4).copy(
            tracks = listOf(1, 2, 3, 1, 2).map { WaveTrack(onlineTrack(it), "repeated4") }, request = request)
        private suspend fun historyReply(request: WaveRequest): WaveBatch = batch(waveHistoryReply.last()).let { tail ->
            tail.copy(tracks = waveHistoryReply.map { WaveTrack(onlineTrack(it), "history", sessionId = tail.sessionId) }, request = request)
        }
        override suspend fun start(profileId: String) = batch(waveInitialId)
        override suspend fun start(profileId: String, request: WaveRequest): WaveBatch {
            waveSelections += request
            return batch(waveInitialId).copy(request = request)
        }
        override suspend fun next(profileId: String, previous: WaveBatch): WaveBatch {
            if (waveHistoryReply.isNotEmpty()) return historyReply(previous.request)
            if (waveRecoveryNeedsDrainedCursor && previous.cursor in setOf("3", "4"))
                return repeatedHistory(previous.request)
            val id = waveEchoOnce ?: previous.cursor.toInt() + 1
            waveEchoOnce = null
            return batch(id).copy(request = previous.request)
        }
        override suspend fun recover(profileId: String, previous: WaveBatch?, request: WaveRequest): WaveBatch {
            if (waveHistoryReply.isNotEmpty()) return historyReply(request)
            if (!waveRecoveryNeedsDrainedCursor) return start(profileId, request)
            waveRecoveryCursors += previous?.cursor
            return if (previous?.cursor == "4") batch(5).copy(request = request) else repeatedHistory(request)
        }
        override suspend fun options(profileId: String, language: String): WaveOptions {
            waveOptionsFailure?.let { throw MusicException(it) }
            return WaveOptions(listOf(
                WaveOptionGroup("contexts", "Под занятие", listOf(WaveOption("user:onyourwave", "Любое", true), WaveOption("activity:road-trip", "В дороге"))),
                WaveOptionGroup("diversity", "По характеру", listOf(WaveOption("settingDiversity:default", "Любое", true), WaveOption("settingDiversity:discover", "Незнакомое"))),
                WaveOptionGroup("moodEnergy", "Под настроение", listOf(WaveOption("settingMoodEnergy:all", "Любое", true), WaveOption("settingMoodEnergy:calm", "Спокойное"))),
                WaveOptionGroup("language", "По языку", listOf(WaveOption("settingLanguage:any", "Любой", true), WaveOption("settingLanguage:russian", "Казахский")))))
        }
        override suspend fun feedback(profileId: String, item: WaveTrack, type: WaveFeedback, playedSeconds: Int) { waveFeedback += Triple(profileId, item, type) }
    }
    val collections = dev.petrov.ymplayer2.library.LocalCollections(context, library, viewModelScope)
    val mediaFiles = dev.petrov.ymplayer2.library.LocalFileManager(context, (app as PlayerApplication).library, collections)
    private val localLyrics = dev.petrov.ymplayer2.library.LocalLyrics(context, library)
    val lyrics = LyricsProvider { _, track -> if (track.source == Source.YANDEX) null else localLyrics.load(track) }
    val history = dev.petrov.ymplayer2.library.ListeningHistory(context, viewModelScope, "fixture-history.db")
    val launchDiagnostics = java.util.concurrent.CopyOnWriteArrayList<OperationDiagnostic>()
    val waveFallback = WaveFallbackPreferences()
    val books = BookFixture()
    val downloads = dev.petrov.ymplayer2.offline.BookDownloadManager(context, viewModelScope, auth.state, books,
        stream = { owner, id -> online.api.stream(owner.profileId, id, audioQuality.state.value.cache) },
        network = { internet.available.value })
    val player = AndroidPlayback(context, library, viewModelScope, online, taste, waveApi, offline, streamQuality = { audioQuality.state.value.stream }, listened = history::record,
        diagnostic = { launchDiagnostics += it }, networkAvailable = { internet.available.value },
        waveFallback = waveFallback, collections = { collections.state.value }, waveArtwork = { waveArtworkLoader(it) }, bookDownloads = downloads,
        bookListeningApi = books, bookCatalog = books)
    val radioApi = RadioFixtureApi { fixtureTracks().first().uri!! }
    val radio = dev.petrov.ymplayer2.playback.AndroidRadio(context, player, radioApi, viewModelScope)
    val radioCatalog = RadioController(auth, radioApi, radio, viewModelScope)
    val systemPlayer get() = sessionPlayer(engine!!, player)
    private var engine: ExoPlayer? = null
    init { createEngine() }
    private fun createEngine() {
        engine = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(context)
            .setDataSourceFactory(onlineDataSourceFactory(context) { profile, track -> player.resolveStream(profile, track) })).build().also { player.attach(it); radio.attach(it) }
    }
    fun restartEngine() { radio.detach(); player.detach(); engine?.release(); createEngine() }
    fun closeEngineForColdRestore() { radio.detach(); player.detach(); engine?.release(); engine = null }
    fun enableNoisyForTest() { engine?.setHandleAudioBecomingNoisy(true) }
    fun enableAudioFocusForTest() {
        engine?.setAudioAttributes(androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
    }
    fun checkpointText() = context.getSharedPreferences("playback", Context.MODE_PRIVATE).getString("queue:owner", "").orEmpty()
    override fun onCleared() { radio.detach(); player.detach(); engine?.release(); super.onCleared() }
    private fun session(id: String) = AccountSession(YandexAccount(id, "Тестовый слушатель"), OAuthCredentials("fixture-$id", null, null))
}

class FixtureInternetConnection : InternetConnection {
    override val available = kotlinx.coroutines.flow.MutableStateFlow(true)
    var refreshes = 0
    override fun refresh() { refreshes++ }
}

class OnlineTestActivity : ComponentActivity() {
    lateinit var search: OnlineMusic
        private set
    val harness get() = ViewModelProvider(this)[OnlineHarness::class.java]
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.petrov.ymplayer2.localization.AppLanguages.initialize(this, "fixture-language", "ru"); enableEdgeToEdge()
        setContent { dev.petrov.ymplayer2.designsystem.InterfaceScale {
            val model: ShellModel = viewModel(factory = viewModelFactory {
                initializer { ShellModel(harness.library, harness.player, createSavedStateHandle(), collections = harness.collections, accounts = harness.auth, online = harness.online, taste = harness.taste, offline = harness.offline, audioQuality = harness.audioQuality, cloudPlaylists = harness.cloudPlaylists, history = harness.history, radio = harness.radioCatalog, lyrics = harness.lyrics, books = harness.books, downloads = harness.downloads,
                    bookNavigation = harness.context.getSharedPreferences("book-navigation", MODE_PRIVATE)) }
            })
            search = requireNotNull(model.yandexSearch)
            ShellApp(model, "Online fixture", onExit = ::finish, equalizer = { harness.equalizerRequests += it }, internet = harness.internet,
                cacheLocation = harness.cacheLocation, exporter = harness.audioExporter, mediaFiles = harness.mediaFiles,
                waveFallback = harness.waveFallback)
        } }
    }
}
