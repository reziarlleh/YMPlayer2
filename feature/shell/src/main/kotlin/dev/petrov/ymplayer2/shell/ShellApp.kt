package dev.petrov.ymplayer2.shell

import dev.petrov.ymplayer2.localization.*

import android.os.SystemClock
import kotlinx.coroutines.delay
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.designsystem.*
import dev.petrov.ymplayer2.designsystem.skin.*

private data class Destination(val route: String, val label: String, val icon: UiIcon)
private val mainDestinations get() = listOf(
    Destination("player", tr(Msg.msg_dff16f6f70a1), UiIcon.PLAYER),
    Destination("library", tr(Msg.msg_0a20ddc9928f), UiIcon.LIBRARY),
    Destination("search", tr(Msg.msg_180f58ab9753), UiIcon.SEARCH),
    Destination("radio", trMessage("Радио"), UiIcon.RADIO),
    Destination("clips", tr(Msg.msg_6daecbeea4b6), UiIcon.CLIPS),
    Destination("books", tr(Msg.books_nav), UiIcon.BOOKS),
)

@Composable fun ShellApp(model: ShellModel, version: String, addFolder: (Source) -> Unit = {}, folderIssue: String? = null, skin: AppSkin = PrismSkin, onExit: () -> Unit = {}, equalizer: (Boolean) -> Unit = {}, syncOffline: () -> Unit = { model.offline?.sync() }, diagnostics: DiagnosticsAccess? = null, openClips: (() -> Unit)? = null, sideBar: SideBarAccess? = null, updates: UpdateAccess? = null, skins: SkinRepository? = null, importSkin: () -> Unit = {}, diagnosticScreen: (String, Boolean, Int, Int) -> Unit = { _, _, _, _ -> }, initialRoute: String = "player", onRouteChanged: (String, List<String>) -> Unit = { _, _ -> }, initialOnlineSource: Boolean = false, saveSearchSource: (Boolean) -> Unit = {}, internet: InternetConnection? = null, initialTheme: String = "dark", saveTheme: (String) -> Unit = {}, cacheLocation: CacheLocationAccess? = null, pickCacheFolder: () -> Unit = {}, resetCacheFolder: () -> Unit = {}, exporter: AudioExportAccess? = null, pickExportFolder: () -> Unit = {}, auditOffline: () -> Unit = { model.offline?.verifyAndRepair() }, confirmCacheFolder: ((String) -> Unit)? = null, playbackStart: PlaybackStartPreferences? = null,
    mediaFiles: LocalMediaFiles? = null, initialCloudLibrary: Boolean = initialOnlineSource, saveCloudLibrary: (Boolean) -> Unit = {},
    waveFallback: WaveFallbackPreferences? = null, initialParents: List<String>? = null) {
    val output by model.player.state.collectAsStateWithLifecycle()
    val music = if (output.origin.book == null) model.player else model.music
    val playback = if (music === model.player) output else key(music) { music.state.collectAsStateWithLifecycle().value }
    val startModes = playbackStart?.state?.collectAsStateWithLifecycle()?.value
    val reserveOptions = waveFallback?.state?.collectAsStateWithLifecycle()?.value
    val profiles = model.catalog.users?.state?.collectAsStateWithLifecycle()?.value ?: model.catalog.profiles
    val exporting = exporter?.state?.collectAsStateWithLifecycle()?.value?.running == true
    val radioPlayback = model.radio?.playback?.collectAsStateWithLifecycle()?.value
    val library by model.library.collectAsStateWithLifecycle()
    val demo = model.local == null
    val destinations = mainDestinations.filterNot { it.route == "books" && model.bookCatalog == null }
    var savedRoute by rememberSaveable { mutableStateOf(initialRoute) }
    // Video is a separate Activity. Keep the underlying section, including an old restored Bundle.
    // Event handlers must read the latest destination even before the next UI frame.
    val route by remember(initialRoute) { derivedStateOf {
        if (savedRoute == "clips") initialRoute.takeUnless { it == "clips" } ?: "player" else savedRoute
    } }
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    val accountRequest by model.accountContinuation.collectAsStateWithLifecycle()
    val authState = model.accounts?.state?.collectAsStateWithLifecycle()?.value
    val accountCatalog = model.online?.catalog?.collectAsStateWithLifecycle()?.value
    fun localProfile() = model.catalog.profiles.firstOrNull { it.id == model.player.state.value.profileId }?.isLocal == true
    var artistFrom by rememberSaveable { mutableStateOf("player") }
    var parents by rememberSaveable {
        mutableStateOf(if (destinations.any { it.route == initialRoute }) emptyList()
            else initialParents ?: legacyParents(initialRoute))
    }
    var exitAt by remember { mutableStateOf<Long?>(null) }
    val cancelExit: () -> Unit = remember { { exitAt = null } }
    val density = LocalDensity.current
    var theme by rememberSaveable { mutableStateOf(initialTheme) }
    var demoCatalogState by rememberSaveable { mutableStateOf(CatalogState.READY) }
    var collectionTrack by remember(playback.profileId) { mutableStateOf<Track?>(null) }
    var onlineSource by rememberSaveable(playback.profileId) { mutableStateOf(initialOnlineSource && !localProfile()) }
    var cloudLibrary by rememberSaveable(playback.profileId) { mutableStateOf(initialCloudLibrary && !localProfile()) }
    LaunchedEffect(cloudLibrary) { saveCloudLibrary(cloudLibrary) }
    LaunchedEffect(onlineSource) { saveSearchSource(onlineSource) }
    var searchQuery by rememberSaveable(playback.profileId) { mutableStateOf("") }
    val holder = rememberSaveableStateHolder()
    val navigationRoute = if (route in listOf("playlists", "favorites", "folders", "history", "recent")) "library" else route
    val navigateDirect: (String) -> Unit = {
        cancelExit()
        if (it == "clips") {
            openClips?.invoke()
        } else {
            if (route == "account" && it != "account") model.accounts?.cancel()
            if (route == "artist" && it != "artist") model.online?.closeArtistCard()
            parents = sectionPath(parents, route, it, destinations.any { tab -> tab.route == it })
            savedRoute = it
            // Artist details are loaded in memory only. Restore the screen below them on cold start.
            if (it == "artist") onRouteChanged(artistFrom, parents.dropLast(1))
            else onRouteChanged(it, parents)
        }
    }
    fun requestAccount(action: AccountAction) = model.requestAccount(action, route)
    val navigate: (String) -> Unit = { destination ->
        val kind = when (destination) {
            "books" -> AccountActionKind.BOOKS
            "account" -> AccountActionKind.ACCOUNT; "radio" -> AccountActionKind.RADIO
            "clips" -> AccountActionKind.CLIPS; "offline" -> AccountActionKind.OFFLINE_LIST
            else -> null
        }
        if (localProfile() && kind != null) requestAccount(AccountAction(kind))
        else { model.cancelAccountAction(); navigateDirect(destination) }
    }
    LaunchedEffect(accountRequest, playback.profileId, playback.connected, authState, accountCatalog?.profileId, accountCatalog?.phase, profiles) {
        val pending = accountRequest ?: return@LaunchedEffect
        val target = pending.targetProfile ?: return@LaunchedEffect
        if (profiles.none { it.id == target && it.canSignIn }) { model.cancelAccountAction(); return@LaunchedEffect }
        if (playback.profileId != target || authState?.profileId != target || authState.phase == AuthPhase.LOADING) return@LaunchedEffect
        if (authState.phase != AuthPhase.SIGNED_IN) { navigateDirect("account"); return@LaunchedEffect }
        if (profiles.firstOrNull { it.id == target }?.provisional == true) return@LaunchedEffect
        if (model.online != null && (accountCatalog?.profileId != target || !accountCatalog.enabled)) return@LaunchedEffect
        if (!playback.connected || !model.consumeAccountAction(pending)) return@LaunchedEffect
        when (pending.action.kind) {
            AccountActionKind.ACCOUNT -> navigateDirect("account")
            AccountActionKind.CLIPS -> { navigateDirect(pending.returnRoute); navigateDirect("clips") }
            AccountActionKind.RADIO -> navigateDirect("radio")
            AccountActionKind.BOOKS -> navigateDirect("books")
            AccountActionKind.MY_WAVE -> { navigateDirect("player"); model.player.playMyWave() }
            AccountActionKind.OFFLINE_PLAY -> { navigateDirect("player"); model.player.playOffline() }
            AccountActionKind.OFFLINE_LIST -> navigateDirect("offline")
            AccountActionKind.YANDEX_LIBRARY, AccountActionKind.YANDEX_SEARCH -> {
                if (pending.action.kind == AccountActionKind.YANDEX_SEARCH) {
                    onlineSource = true; searchQuery = pending.action.query
                    navigateDirect("search")
                } else { cloudLibrary = true; navigateDirect("library") }
            }
            AccountActionKind.ARTIST -> pending.action.artist?.let {
                artistFrom = pending.returnRoute; model.online?.openArtistCard(it); navigateDirect("artist")
            }
        }
    }
    val openArtist: (ArtistRef) -> Unit = { artist ->
        if (localProfile()) requestAccount(AccountAction(AccountActionKind.ARTIST, artist = artist)) else model.online?.let { music ->
            if (route != "artist") artistFrom = route
            music.openArtistCard(artist)
            navigate("artist")
        }
    }
    val closeArtist: () -> Unit = { navigate(artistFrom) }
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activeRoute by rememberUpdatedState(route)
    DisposableEffect(lifecycle, model.taste, model.radio) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) cancelExit()
            if (event == Lifecycle.Event.ON_RESUME && activeRoute == "radio") model.radio?.refreshCollection()
            if (event == Lifecycle.Event.ON_RESUME) model.taste?.let { taste ->
                // Pick up marks changed in Yandex while this app was in the background.
                if (taste.state.value.signedIn) TasteKind.entries.filter { !taste.state.value.shelf(it).busy }.forEach(taste::refresh)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // A separate window (for example a station card) handles its own Back presses.
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (!focused) cancelExit() }
    LaunchedEffect(exitAt) {
        if (exitAt != null) {
            delay(2_000)
            cancelExit()
        }
    }
    BackHandler {
        val parent = parents.lastOrNull()
        if (parent != null) {
            navigate(parent)
        } else {
            val now = SystemClock.elapsedRealtime()
            if (exitAt?.let { now - it in 0L until 2_000L } == true) {
                cancelExit()
                onExit()
            } else exitAt = now
        }
    }
    val scale = LocalInterfaceScale.current
    val skinState = skins?.state?.collectAsStateWithLifecycle()?.value
    val editingSkin = route == "skins"
    val editingScale = route == "interface_scale"
    DisposableEffect(editingSkin, editingScale, playback.profileId) {
        onDispose {
            if (editingSkin) skins?.cancelPreview()
            if (editingScale) scale?.cancel?.invoke()
        }
    }
    val visibleSkin = if (editingSkin) skinState?.displayed ?: skin else skin
    val backdrop = if (editingSkin) skinState?.backdrop else skinState?.background
    CompositionLocalProvider(LocalCancelExit provides cancelExit) {
    PrismTheme(theme, visibleSkin) {
        BoxWithConstraints(Modifier.fillMaxSize().skinBackground(backdrop ?: visibleSkin.backdrop, MaterialTheme.colorScheme).safeDrawingPadding()) {
            val rail = maxWidth >= 600.dp || (LocalUnscaledConfiguration.current?.screenWidthDp ?: maxWidth.value.toInt()) >= 480 && maxWidth > maxHeight * 1.3f
            val widePlayer = maxWidth >= 960.dp && maxHeight >= 500.dp
            val showBottomLabels = maxWidth / destinations.size >= 48.dp
            val short = maxHeight < 480.dp
            // Give text entry room on short windows; playback continues while its bar is hidden.
            val typingInShortWindow = short && WindowInsets.ime.getBottom(density) > 0
            val imeVisible = WindowInsets.ime.getBottom(density) > 0
            SideEffect { diagnosticScreen(route, imeVisible, maxWidth.value.toInt(), maxHeight.value.toInt()) }
            Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().testTag("shell_layout")) {
                if (!typingInShortWindow) Row(Modifier.fillMaxWidth().testTag("shell_header").padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (route != "player") ActionIcon(UiIcon.BACK, tr(Msg.msg_1a9fb1f3cf8e), { dispatcher?.onBackPressed() }, Modifier.testTag("navigate_up"))
                    Column(Modifier.weight(1f).heightIn(min = 48.dp).prismFocus().clickable(onClickLabel = tr(Msg.msg_eca626bab07b), role = Role.Button) { aboutOpen = true }.testTag("about_logo").padding(vertical = 6.dp)) {
                        WideBrandLogo(Modifier.widthIn(max = 188.dp).fillMaxWidth().height(30.dp), "YMPlayer2")
                        if (route != "player") Text(if (demo) tr(Msg.msg_bbb42f6a25b6) else if (version.contains("beta", ignoreCase = true)) tr(Msg.msg_5e66b30bc941) else tr(Msg.msg_f4d6290e6f4b), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ActionIcon(UiIcon.PROFILE, tr(Msg.msg_30c61037264b), { navigate("profiles") }, Modifier.testTag("profiles"))
                    ActionIcon(UiIcon.SETTINGS, tr(Msg.msg_985b5e0f2ccf), { navigate("settings") }, Modifier.testTag("settings"))
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    // Rail sizing uses the space remaining below the common header.
                    val railSpace = (maxHeight - 8.dp - 4.dp * (destinations.size - 1)) / destinations.size
                    val compactRail = railSpace < 72.dp || density.fontScale > 1.3f
                    val tinyRail = railSpace < 57.dp
                    val railItemHeight = railSpace.coerceIn(0.dp, if (compactRail) 76.dp else 80.dp)
                    Row(Modifier.fillMaxSize()) {
                        if (rail) NavigationRail(Modifier.fillMaxHeight().testTag("shell_rail").then(if (compactRail && !tinyRail) Modifier.width(112.dp) else Modifier)
                            .then(if (route != "player") Modifier.verticalScroll(rememberScrollState()) else Modifier),
                            containerColor = Color.Transparent) {
                            destinations.forEach { item ->
                                NavigationRailItem(navigationRoute == item.route, { navigate(item.route) },
                                    { SkinIcon(item.icon, if (item.route == "books") tr(Msg.books_title) else trMessage(item.label)) }, Modifier.height(railItemHeight).testTag("nav_${item.route}").prismFocus(),
                                    label = if (tinyRail) null else ({ Text(trMessage(item.label),
                                        fontSize = if (compactRail) 10.sp else 12.sp,
                                        maxLines = 2, textAlign = TextAlign.Center) }))
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            val onlinePlayer = playback.origin.source != PlaybackSource.OFFLINE &&
                                (playback.wave || playback.origin.source == PlaybackSource.YANDEX_LIKES ||
                                    playback.current?.let { it.source == Source.YANDEX && !it.offline } == true)
                            val needsInternet = route == "radio" || route == "artist" || route == "account" || route == "books" ||
                                route == "library" && cloudLibrary || route == "search" && onlineSource && searchQuery.isNotBlank() || route == "player" && onlinePlayer
                            if (needsInternet) key(route, playback.profileId, onlineSource) {
                                InternetNotice(internet) { manual ->
                                    model.accounts?.retryAccount()
                                    when (route) {
                                        "radio" -> {
                                            model.radio?.refresh()
                                            if (manual && radioPlayback?.issue == RadioIssue.NETWORK)
                                                model.radio?.audio?.play()
                                        }
                                        "library", "artist" -> model.online?.reconnect()
                                        "search" -> if (searchQuery.isNotBlank()) model.yandexSearch?.reconnect()
                                        "books" -> model.bookCatalog?.let { if (it.state.value.issue == MusicFailure.NETWORK) it.retry() }
                                        "player" -> if (manual && !playback.playing && (playback.waveIssue != null || playback.error != null)) music.retryPlayback()
                                    }
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                // Each route/profile owns its scroll, filters, detail and text field state.
                                holder.SaveableStateProvider("${playback.profileId}:$route") {
                                    when (route) {
                                        "player", "interface_scale" -> PlayerViewportFit { PlayerScreen(playback, music, widePlayer, short, { navigate("queue") }, demo, { navigate("folders") }, model.taste, { navigate("account") }, openArtist, equalizer, model.cloudPlaylists, model.collections, model.offline,
                                            accountAction = { requestAccount(AccountAction(it)) }, lyrics = model.lyrics) }
                                        "artist" -> model.online?.let { OnlineScreen(it, music, false, { navigate("account") }, model.taste, artist = openArtist, standalone = true, closeArtist = closeArtist, playlists = model.cloudPlaylists, exporter = exporter) }
                                        "library" -> LibraryWorkspace(model, playback, mediaFiles, cloudLibrary,
                                            chooseSource = { cloud ->
                                                if (cloud && localProfile()) requestAccount(AccountAction(AccountActionKind.YANDEX_LIBRARY))
                                                else cloudLibrary = cloud
                                            }, navigate = navigate, openArtist = openArtist, exporter = exporter,
                                            demoCatalogState = demoCatalogState, resetDemoCatalog = { demoCatalogState = CatalogState.READY })
                                        "search" -> SearchWorkspace(model, library, onlineSource, searchQuery,
                                            onQueryChange = { searchQuery = it }, showSources = !typingInShortWindow,
                                            chooseYandex = { enabled ->
                                                if (enabled && localProfile()) requestAccount(AccountAction(AccountActionKind.YANDEX_SEARCH, searchQuery))
                                                else onlineSource = enabled
                                            },
                                            signIn = { navigate("account") }, waveStarted = { navigate("player") },
                                            openArtist = openArtist, showTrackActions = { collectionTrack = it }, exporter = exporter)
                                        "playlists", "favorites" -> LocalPlaylistWorkspace(model, playback, mediaFiles, route == "favorites", navigate)
                                        "queue" -> QueueScreen(playback, music, model.taste, openArtist)
                                        "offline" -> model.offline?.let { offline -> OfflineScreen(offline, music, exporter?.let { e -> { e.ask(AudioExportRequest(playback.profileId, trMessage("Мне нравится · офлайн"), tracks = offline.tracks(playback.profileId))) } }) }
                                        "history" -> HistoryScreen(model, openArtist)
                                        "recent" -> RecentScreen(model) { collectionTrack = it }
                                        "profiles" -> ProfilesScreen(profiles, playback.profileId, model.accounts?.let { { navigate("account") } },
                                            model.catalog.users, settings = { navigate("profile_settings") }, created = {
                                                model.requestAccount(AccountAction(AccountActionKind.ACCOUNT), "profiles")
                                                model.selectAccount(it)
                                            }) {
                                            model.cancelAccountAction(restoreOrigin = false)
                                            model.player.switchProfile(it); navigateDirect("player")
                                        }
                                        "account" -> model.accounts?.let { auth -> profiles.firstOrNull { it.id == playback.profileId }?.let { profile ->
                                            AccountScreen(auth, profile) {
                                                val previous = model.accountContinuation.value?.returnRoute ?: "profiles"
                                                auth.cancel(); model.cancelAccountAction(); navigateDirect(previous)
                                            }
                                        } }
                                        "quality" -> model.audioQuality?.let { AudioQualityScreen(it) }
                                        "offline_settings" -> model.offline?.let { OfflineSettingsScreen(it, syncOffline, { navigate("account") }, quality = model.audioQuality) }
                                        "profile_cache" -> model.offline?.let { OfflineSettingsScreen(it, syncOffline, { navigate("account") }, cacheLocation, pickCacheFolder, resetCacheFolder, exporting, auditOffline, confirmCacheFolder ?: { value: String -> cacheLocation?.confirm(value); Unit }, profileCache = true, openTracks = { navigate("offline") }) }
                                        "profile_settings" -> profiles.firstOrNull { it.id == playback.profileId }?.let { profile ->
                                            ProfileSettingsScreen(profile, theme, { saveTheme(it); theme = it }, skins?.let { { navigate("skins") } },
                                                { navigate("language") }, { navigate("interface_scale") }, if (profile.isLocal || model.offline == null) null else { { navigate("profile_cache") } },
                                                startMode = startModes?.get(profile.id) ?: playbackStart?.let { PlaybackStartMode.AUTO },
                                                setStartMode = { playbackStart?.set(profile.id, it) },
                                                fallback = reserveOptions?.let { if (profile.isLocal) null else it[profile.id] ?: WaveFallbackOptions() },
                                                setFallback = { waveFallback?.set(profile.id, it) },
                                                bookDownloads = if (profile.isLocal) null else model.bookCatalog?.downloads)
                                        }
                                        "settings" -> SettingsScreen(version, demoCatalogState, { demoCatalogState = it }, demo, model.offline?.let { { navigate("offline_settings") } }, model.audioQuality?.let { { navigate("quality") } }, diagnostics?.let { { navigate("diagnostics") } }, sideBar?.let { { navigate("sidebar") } }, updates?.let { { navigate("updates") } }, about = { aboutOpen = true })
                                        "language" -> LanguageScreen()
                                        "skins" -> skins?.let { SkinsScreen(it, importSkin) }
                                        "diagnostics" -> diagnostics?.let { DiagnosticsScreen(it) }
                                        "sidebar" -> sideBar?.let { SideBarScreen(it) }
                                        "updates" -> updates?.let { UpdateScreen(version, it) }
                                        "folders" -> FoldersScreen(library, addFolder, model::refresh, model::forgetFolder, folderIssue)
                                        "radio" -> model.radio?.let { RadioScreen(it, { navigate("account") }) }
                                        "books" -> model.bookCatalog?.let { catalog ->
                                            AudiobooksScreen(catalog, output, model.player, authState, navigation = model.bookNavigation, exporter = exporter,
                                                signIn = { requestAccount(AccountAction(AccountActionKind.BOOKS)) },
                                                refreshAccount = { model.accounts?.retryAccount() })
                                        }
                                    }
                                }
                                if (exitAt != null) Snackbar(
                                    Modifier.align(Alignment.BottomCenter).padding(16.dp).testTag("exit_hint")
                                ) {
                                    Text(tr(Msg.msg_5779b6589ef5))
                                }
                            }
                            if (route !in listOf("radio", "interface_scale") && !typingInShortWindow && radioPlayback?.ownsOutput == true) model.radio?.let { RadioMiniPlayer(it) { navigate("radio") } }
                            else if (route !in listOf("player", "radio", "interface_scale") && !typingInShortWindow) {
                                val book = output.origin.book
                                val selected = if (route == "books") model.bookCatalog?.state?.collectAsStateWithLifecycle()?.value?.selected else null
                                if (book == null || output.current == null) {
                                    if (route != "books" || playback.current != null)
                                        MiniPlayer(playback, model.player, { navigate("player") }, { navigate("queue") })
                                } else if (selected?.id != book.id) {
                                    val openBook = {
                                        output.current?.let { track ->
                                            model.bookCatalog?.open(Audiobook(book.id, output.origin.title, track.artist,
                                                track.artworkUri, output.queueCount))
                                        }
                                        navigate("books")
                                    }
                                    MiniPlayer(output, model.player, openBook, openBook)
                                }
                            }
                            if (!rail && !typingInShortWindow) NavigationBar(containerColor = Color.Transparent) {
                                destinations.forEach { item ->
                                    NavigationBarItem(navigationRoute == item.route, { navigate(item.route) },
                                        { SkinIcon(item.icon, if (item.route == "books") tr(Msg.books_title) else trMessage(item.label)) }, Modifier.testTag("nav_${item.route}").prismFocus(),
                                        label = if (!showBottomLabels) null else ({
                                            BasicText(trMessage(item.label), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.labelMedium.copy(color = LocalContentColor.current),
                                                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 12.sp))
                                        }))
                                }
                            }
                            collectionTrack?.let { track -> model.collections?.let { store ->
                                TrackCollectionDialog(track, store, playback.profileId, demo || model.local is IndexedLocalLibrary || library.tracks.any { it.id == track.id }, { collectionTrack = null })
                            } }
                            SectionBackHandler(collectionTrack != null) { collectionTrack = null }
                        }
                    }
                }
            }
            if (editingScale) InterfaceScaleScreen { navigate("profile_settings") }
            }
            model.cloudPlaylists?.let { CloudPlaylistDialog(it) }
        }
        if (aboutOpen) AboutDialog(version) { aboutOpen = false }
        if (accountRequest?.targetProfile == null && accountRequest != null) AccountChoiceDialog(profiles, model.catalog.users,
            dismiss = { model.cancelAccountAction() },
            select = model::selectAccount, created = model::selectAccount)
        if (exporter != null) AudioExportDialog(exporter, pickExportFolder)
        if (updates != null) {
            val updateState by updates.state.collectAsStateWithLifecycle()
            val offer = updateState.offer
            if (updateState.prompt && offer != null) UpdatePrompt(updates, offer)
        }
    }
    }
}

@Composable private fun MiniPlayer(state: PlaybackState, player: PlaybackController, open: () -> Unit, queue: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(open, Modifier.weight(1f).prismFocus().testTag("mini_open")) {
                Column(Modifier.fillMaxWidth()) {
                    Text(if (state.origin.book != null) state.origin.title else state.current?.title ?: tr(Msg.msg_39c3c9622cdc),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val subtitle = if (state.origin.book != null) state.current?.title else state.current?.artistLabel()
                    Text("${subtitle.orEmpty()} · ${secondsLabel(state.positionSeconds)}", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ActionIcon(if (state.playing) UiIcon.PAUSE else UiIcon.PLAY, if (state.playing) tr(Msg.msg_65530fd463ea) else tr(Msg.msg_bdd37eb21746), player::toggle, Modifier.testTag("mini_play"), state.current?.available == true)
            if (state.origin.book != null) ActionIcon(UiIcon.BOOKS, tr(Msg.books_chapters), queue)
            else ActionIcon(UiIcon.QUEUE, tr(Msg.msg_cb297d129add), queue)
        }
    }
}
