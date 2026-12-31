package dev.petrov.ymplayer2

import dev.petrov.ymplayer2.localization.*

import android.os.Bundle
import android.content.Intent
import android.content.ActivityNotFoundException
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import dev.petrov.ymplayer2.core.AuthPhase
import dev.petrov.ymplayer2.core.Source
import dev.petrov.ymplayer2.shell.ShellApp
import dev.petrov.ymplayer2.shell.ShellModel

class MainActivity : ComponentActivity() {
    // Foreground keys and MediaSession share the same screen-aware router.
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        (application as PlayerApplication).handleHardwareButton(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        (application as PlayerApplication).handleHardwareButton(event) || super.onKeyUp(keyCode, event)

    private lateinit var sideBar: SideBarCoordinator
    private lateinit var updates: UpdateCoordinator
    override fun onResume() {
        super.onResume()
        (application as PlayerApplication).diagnostics.refreshEnvironment()
        if (::updates.isInitialized) updates.resume(this)
    }
    override fun onPause() {
        if (::updates.isInitialized) updates.detach(this)
        super.onPause()
    }
    override fun onStop() {
        val graph = application as PlayerApplication
        graph.diagnostics.record(dev.petrov.ymplayer2.core.OperationDiagnostic(
            dev.petrov.ymplayer2.core.DiagnosticOperation.APP_BACKGROUND,
            elapsedRealtimeMillis = android.os.SystemClock.elapsedRealtime()))
        graph.playback.saveForExit()
        graph.radio.saveForExit()
        graph.navigation.edit().commit()
        graph.radioNavigation.edit().commit()
        graph.uiStopped(this, isChangingConfigurations)
        super.onStop()
    }
    override fun onStart() {
        super.onStart()
        (application as PlayerApplication).uiStarted(this)
        (application as PlayerApplication).diagnostics.record(dev.petrov.ymplayer2.core.OperationDiagnostic(
            dev.petrov.ymplayer2.core.DiagnosticOperation.APP_FOREGROUND,
            elapsedRealtimeMillis = android.os.SystemClock.elapsedRealtime()))
        (application as PlayerApplication).restoreLaunch(freshActivity = false)
        if (::sideBar.isInitialized) sideBar.refresh()
        (application as PlayerApplication).accounts.retryAccount()
        lifecycleScope.launch { (application as PlayerApplication).library.refresh() }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sideBar = SideBarCoordinator(this)
        updates = ViewModelProvider(this, viewModelFactory {
            initializer { UpdateCoordinator(applicationContext) }
        })[UpdateCoordinator::class.java]
        updates.checkOnLaunch()
        val graph = application as PlayerApplication
        val restoreClips = graph.restoreLaunch(freshActivity = savedInstanceState == null)
        val journal = graph.diagnostics
        lifecycleScope.launch(Dispatchers.IO) { journal.record(DiagnosticEvent.APP_OPEN) }
        fun observe(events: kotlinx.coroutines.flow.Flow<DiagnosticEvent?>) {
            lifecycleScope.launch {
                events.distinctUntilChanged().filterNotNull().collect { event ->
                    withContext(Dispatchers.IO) { journal.record(event) }
                }
            }
        }
        observe(graph.library.state.map { when {
            it.scanning -> DiagnosticEvent.LIBRARY_SCAN_STARTED
            it.issue != null -> DiagnosticEvent.LIBRARY_ERROR
            it.ready -> DiagnosticEvent.LIBRARY_SCAN_FINISHED
            else -> null
        } })
        observe(graph.accounts.state.map { when (it.phase) {
            AuthPhase.REQUESTING -> DiagnosticEvent.AUTH_CODE_REQUESTED
            AuthPhase.WAITING, AuthPhase.VERIFYING -> DiagnosticEvent.AUTH_WAITING
            AuthPhase.SIGNED_IN -> DiagnosticEvent.AUTH_SIGNED_IN
            AuthPhase.ERROR -> DiagnosticEvent.AUTH_ERROR
            AuthPhase.SIGNED_OUT -> DiagnosticEvent.AUTH_SIGNED_OUT
            else -> null
        } })
        observe(graph.playback.state.map { when {
            it.error != null -> DiagnosticEvent.PLAYBACK_ERROR
            it.waveIssue != null -> DiagnosticEvent.WAVE_ERROR
            it.playing -> DiagnosticEvent.PLAYBACK_STARTED
            it.current != null -> DiagnosticEvent.PLAYBACK_PAUSED
            else -> null
        } })
        observe(graph.radio.state.map { when {
            it.reconnecting -> DiagnosticEvent.RADIO_RECONNECTING
            it.issue != null -> DiagnosticEvent.RADIO_ERROR
            it.buffering -> DiagnosticEvent.RADIO_CONNECTING
            it.playing -> DiagnosticEvent.RADIO_STARTED
            it.ownsOutput -> DiagnosticEvent.RADIO_STOPPED
            else -> null
        } })
        observe(graph.offline.state.map { when {
            it.running -> DiagnosticEvent.OFFLINE_SYNC_STARTED
            it.audioFailures > 0 || it.coverFailures > 0 -> DiagnosticEvent.OFFLINE_SYNC_ERROR
            it.ready && it.total > 0 -> DiagnosticEvent.OFFLINE_SYNC_FINISHED
            else -> null
        } })
        val equalizer = EqualizerLauncher(this, graph.playback::audioSessionId)
        setContent { dev.petrov.ymplayer2.designsystem.InterfaceScale {
            val model: ShellModel = viewModel(factory = viewModelFactory {
                initializer {
                    ShellModel(graph.library, graph.playback, createSavedStateHandle(), graph.collections, graph.accounts, graph.online, graph.taste, graph.offline, graph.audioQuality, graph.cloudPlaylists, graph.history, graph.radioCatalog, lyrics = graph.lyrics, books = graph.audiobooks, downloads = graph.bookDownloads,
                        bookNavigation = graph.getSharedPreferences("book-navigation", MODE_PRIVATE))
                }
            })
            DisposableEffect(model.bookCatalog) {
                graph.bookScreen = model.bookCatalog
                onDispose { if (graph.bookScreen === model.bookCatalog) graph.bookScreen = null }
            }
            var source by rememberSaveable { mutableStateOf(Source.LOCAL) }
            var pickerIssue by rememberSaveable { mutableStateOf<String?>(null) }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) model.addFolder(uri.toString(), source)
            }
            val skinState by graph.skins.state.collectAsStateWithLifecycle()
            val activeProfile by graph.playback.state.collectAsStateWithLifecycle()
            val appearance = remember(activeProfile.profileId) { dev.petrov.ymplayer2.designsystem.ThemePreferences(applicationContext, activeProfile.profileId) }
            var folderMethods by remember { mutableStateOf(false) }
            var mountedPicker by remember { mutableStateOf(false) }
            val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) mountedPicker = true
                else pickerIssue = trMessage("Разрешите чтение накопителя для YMPlayer или используйте системный выбор папки.")
            }
            val openSystemFolder: () -> Unit = {
                folderMethods = false; mountedPicker = false
                try { picker.launch(null) }
                catch (_: ActivityNotFoundException) {
                    if (android.os.Build.VERSION.SDK_INT <= 29) folderMethods = true
                    pickerIssue = tr(Msg.msg_5e9967fcef8f)
                }
            }
            if (folderMethods || mountedPicker) dev.petrov.ymplayer2.designsystem.PrismTheme(appearance.read(), skinState.active) {
            if (folderMethods) androidx.compose.material3.AlertDialog(onDismissRequest = { folderMethods = false },
                title = { androidx.compose.material3.Text(trMessage("Добавить папку")) },
                text = { androidx.compose.material3.Text(trMessage("Если системный выбор не видит USB, выберите папку на накопителе напрямую.")) },
                confirmButton = { androidx.compose.material3.TextButton(onClick = openSystemFolder) {
                    androidx.compose.material3.Text(trMessage("Системный выбор папки"))
                } }, dismissButton = { androidx.compose.material3.TextButton(onClick = {
                    folderMethods = false
                    storagePermission.launch(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                }) { androidx.compose.material3.Text(trMessage("Папка на накопителе")) } })
            if (mountedPicker) MountedFolderPicker({ mountedPicker = false }, openSystemFolder) { folder ->
                mountedPicker = false
                model.addFolder(android.net.Uri.fromFile(folder).toString(), source)
            }
            }
            val skinPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) graph.skins.inspect(uri)
            }
            val startTransfer: (String, String?) -> Unit = { action, destination ->
                try {
                    val command = Intent(this, FileTransferService::class.java).setAction(action).putExtra("destination", destination)
                    if (action == FileTransferService.MOVE || action == FileTransferService.CONNECT) {
                        val cached = graph.offline.state.value
                        val owner = cached.owner
                        if (cached.enabled && owner != null) {
                            command.putExtra("cacheProfile", owner.profileId).putExtra("cacheAccount", owner.accountId)
                            androidx.core.content.ContextCompat.startForegroundService(this, command)
                        }
                    } else androidx.core.content.ContextCompat.startForegroundService(this, command)
                }
                catch (_: Exception) {
                    if (action == FileTransferService.MOVE || action == FileTransferService.CONNECT) graph.cacheLocation.report("Не удалось запустить перенос кэша.")
                    else graph.audioExporter.report("Не удалось запустить экспорт MP3.")
                }
            }
            var cachePickerProfile by rememberSaveable { mutableStateOf<String?>(null) }
            var cachePickerAccount by rememberSaveable { mutableStateOf<String?>(null) }
            val cachePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    val cached = graph.offline.state.value
                    val owner = cached.owner
                    if (cached.enabled && owner != null && owner.profileId == cachePickerProfile && owner.accountId == cachePickerAccount)
                        startTransfer(FileTransferService.MOVE, uri.toString())
                } catch (_: Exception) { graph.cacheLocation.report("Не удалось получить доступ к выбранной папке.") }
            }
            val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) try {
                    rememberExportFolderAccess(uri)
                    startTransfer(FileTransferService.EXPORT, uri.toString())
                } catch (_: Exception) { graph.audioExporter.report("Не удалось получить доступ к выбранной папке.") }
            }
            val openExportFolder: () -> Unit = {
                try { exportPicker.launch(null) }
                catch (_: ActivityNotFoundException) {
                    graph.audioExporter.report("Не найден системный выбор папки. Установите DocumentsUI или совместимый файловый менеджер.")
                }
            }
            val newLibraryFolder: () -> Unit = {
                if (android.os.Build.VERSION.SDK_INT <= 29) folderMethods = true else openSystemFolder()
            }
            var savedFolders by remember { mutableStateOf<List<AllowedFolder>>(emptyList()) }
            var choosingExport by remember { mutableStateOf(false) }
            var folderLookup by remember { mutableStateOf<Job?>(null) }
            val chooseFolder: (Boolean) -> Unit = { export ->
                folderLookup?.cancel()
                val roots = graph.library.state.value.roots.mapTo(hashSetOf()) { it.uri }
                val request = graph.audioExporter.state.value.request
                val recent = if (export) graph.audioExporter.lastDestination() else null
                folderLookup = lifecycleScope.launch {
                    val choices = withContext(Dispatchers.IO) { allowedFolders(export, roots, recent) }
                    if (!export || request != null && graph.audioExporter.state.value.request == request) {
                        choosingExport = export
                        savedFolders = choices
                        if (choices.isEmpty()) {
                            if (export) openExportFolder() else newLibraryFolder()
                        }
                    }
                }
            }
            if (savedFolders.isNotEmpty()) dev.petrov.ymplayer2.designsystem.PrismTheme(appearance.read(), skinState.active) {
                AllowedFolderDialog(savedFolders, select = { folder ->
                    savedFolders = emptyList()
                    if (choosingExport) startTransfer(FileTransferService.EXPORT, folder) else model.addFolder(folder, source)
                }, another = {
                    savedFolders = emptyList()
                    if (choosingExport) openExportFolder() else newLibraryFolder()
                }, dismiss = { savedFolders = emptyList() })
            }
            key(activeProfile.profileId) { ShellApp(model, BuildConfig.VERSION_NAME, skin = skinState.active, skins = graph.skins,
                mediaFiles = graph.mediaFiles,
                initialCloudLibrary = graph.navigation.getBoolean("library-online:${activeProfile.profileId}", graph.navigation.getBoolean("online", false)),
                saveCloudLibrary = { graph.navigation.edit().putBoolean("library-online:${activeProfile.profileId}", it).apply() },
                playbackStart = graph.playbackStart,
                waveFallback = graph.waveFallback,
                initialTheme = appearance.read(), saveTheme = appearance::save,
                initialRoute = graph.shellRoute(),
                internet = graph.internet,
                initialParents = graph.navigation.getString("route_parents", null)?.split('/')?.filter { it.isNotEmpty() },
                onRouteChanged = { route, parents ->
                    if (route != "books") graph.playback.cancelPendingBookPlay()
                    graph.navigation.edit().putString("route", route)
                        .putString("route_parents", parents.joinToString("/")).apply()
                },
                initialOnlineSource = graph.navigation.getBoolean("online", false),
                saveSearchSource = { online -> graph.navigation.edit().putBoolean("online", online).apply() }, importSkin = {
                try { skinPicker.launch(arrayOf("*/*")) }
                catch (_: ActivityNotFoundException) { graph.skins.report(tr(Msg.msg_80cedf587a28)) }
            }, diagnostics = journal, diagnosticScreen = journal::screen, sideBar = sideBar, updates = updates, openClips = {
                startActivity(Intent(this, ClipActivity::class.java).putExtra(ClipActivity.EXTRA_PLAY, true))
            }, addFolder = {
                source = it; pickerIssue = null
                chooseFolder(false)
            }, cacheLocation = graph.cacheLocation, exporter = graph.audioExporter,
                pickCacheFolder = {
                    try {
                        val owner = graph.offline.state.value.takeIf { it.enabled }?.owner
                        cachePickerProfile = owner?.profileId
                        cachePickerAccount = owner?.accountId
                        if (owner != null) cachePicker.launch(null)
                    }
                    catch (_: ActivityNotFoundException) { graph.cacheLocation.report("Не найден системный выбор папки. Установите DocumentsUI или совместимый файловый менеджер.") }
                }, resetCacheFolder = { startTransfer(FileTransferService.MOVE, null) },
                confirmCacheFolder = { startTransfer(FileTransferService.CONNECT, it) },
                pickExportFolder = { chooseFolder(true) }, folderIssue = pickerIssue, onExit = ::finish, equalizer = equalizer::open, syncOffline = {
                try { androidx.core.content.ContextCompat.startForegroundService(this, android.content.Intent(this, OfflineSyncService::class.java)) }
                catch (_: Exception) { graph.offline.report(tr(Msg.msg_91cf8019c9e4)) }
            }, auditOffline = {
                try { androidx.core.content.ContextCompat.startForegroundService(this, Intent(this, OfflineSyncService::class.java).putExtra(OfflineSyncService.VERIFY, true)) }
                catch (_: Exception) { graph.offline.report(tr(Msg.msg_91cf8019c9e4)) }
            }) }
        } }
        if (restoreClips) startActivity(Intent(this, ClipActivity::class.java))
    }
}
