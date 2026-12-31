package dev.petrov.ymplayer2.shell

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalCancelExit = staticCompositionLocalOf<() -> Unit> { {} }

/** A press used to leave a detail, folder or selection never counts toward an exit. */
@Composable
internal fun SectionBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val cancelExit = LocalCancelExit.current
    LaunchedEffect(enabled) { if (enabled) cancelExit() }
    BackHandler(enabled) {
        cancelExit()
        onBack()
    }
}

/** Only screens inside a section have parents. A tab selection always starts a new path. */
internal fun sectionPath(parents: List<String>, from: String, to: String, root: Boolean): List<String> {
    if (root) return emptyList()
    if (to == from) return parents
    val existing = parents.indexOf(to)
    if (existing >= 0) return parents.take(existing)
    // The artist card is transient. Its underlying destination already belongs to the path.
    return if (from == "artist") parents else parents + from
}

/** Upgrading a pre-184 installation can leave a detail route without its parent path. */
internal fun legacyParents(route: String): List<String> = when (route) {
    "quality", "diagnostics", "sidebar", "updates", "offline_settings" -> listOf("settings")
    "skins", "language", "interface_scale", "profile_cache" -> listOf("profiles", "profile_settings")
    "profile_settings", "account" -> listOf("profiles")
    "offline" -> listOf("profiles", "profile_settings", "profile_cache")
    "playlists", "favorites", "folders", "history", "recent" -> listOf("library")
    else -> emptyList()
}
