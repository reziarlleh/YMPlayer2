package dev.petrov.ymplayer2.shell

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.designsystem.*
import dev.petrov.ymplayer2.designsystem.skin.UiIcon
import dev.petrov.ymplayer2.localization.*

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun BookActions(book: Audiobook, shelf: BookShelfState, catalog: BookCatalog,
    downloads: BookDownloadsState?, complete: Boolean, export: (() -> Unit)?) {
    val liked = shelf.liked?.any { it.id == book.id }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ catalog.shelf.toggle(book) }, Modifier.prismFocus().testTag("book_favorite"),
            enabled = liked != null && !shelf.busy) {
            SkinIcon(if (liked == true) UiIcon.FAVORITE else UiIcon.FAVORITE_OFF, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(tr(if (liked == true) Msg.books_remove_shelf else Msg.books_add_shelf))
        }
        if (shelf.busy) CircularProgressIndicator(Modifier.padding(start = 10.dp).size(20.dp), strokeWidth = 2.dp)
        else if (shelf.issue != null) ActionIcon(UiIcon.REFRESH, tr(Msg.msg_5189135a6110),
            { catalog.shelf.refresh(force = true) })
        if (export != null) OutlinedButton(export, Modifier.prismFocus().testTag("book_export_mp3"), enabled = complete) {
            Text(tr(Msg.books_mp3))
        }
    }
    if (shelf.issue != null && (shelf.changeFailed || downloads?.cached(book.id) == null))
        Text(tr(Msg.books_shelf_error), modifier = Modifier.testTag("book_shelf_error"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    val manager = catalog.downloads ?: return
    if (downloads == null) return
    when {
        downloads.savedOnShelf(book.id) -> Text(tr(Msg.books_available), color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("book_complete"))
        downloads.auto && downloads.requested(book.id) -> {
            BookTransferProgress(book.id, downloads)
            TransferActions(manager, downloads)
        }
        !complete -> Text(tr(Msg.books_partial), style = MaterialTheme.typography.bodySmall)
    }
}

// Temporary playback files never give a book a shelf download badge.
internal fun BookDownloadsState?.savedOnShelf(id: String) = this?.auto == true && id in ready

@Composable internal fun BookShelfHeader(manager: BookDownloads?, state: BookDownloadsState?,
    shelf: BookShelfState, refresh: () -> Unit) {
    val owner = state?.owner
    var settings by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (manager != null && state != null && owner != null) BookCheck(tr(Msg.books_auto), state.auto, "books_auto",
                    enabled = !state.folder.moving) { manager.automatic(owner, it) }
                else BookHeading(tr(Msg.books_my_shelf))
            }
            if (manager != null && owner != null)
                ActionIcon(UiIcon.SETTINGS, tr(Msg.books_settings), { settings = true }, Modifier.testTag("books_settings"))
            ActionIcon(UiIcon.REFRESH, tr(Msg.msg_5189135a6110), refresh,
                Modifier.testTag("books_refresh"), enabled = !shelf.busy)
        }
        if (shelf.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (shelf.issue != null && shelf.liked != null)
            Text(tr(Msg.books_shelf_error), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (state != null && manager != null) {
            FolderStatus(state.folder)
            if (state.waiting && state.auto && state.pending.isNotEmpty()) Text(tr(Msg.books_network), style = MaterialTheme.typography.bodySmall)
            TransferActions(manager, state)
            if (settings) BookSettingsDialog(manager, state) { settings = false }
        }
    }
}

@Composable private fun TransferActions(manager: BookDownloads, state: BookDownloadsState) {
    val owner = state.owner ?: return
    if (state.folder.moving || !state.auto || state.cachingCurrent || state.pending.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.active != null) OutlinedButton({ manager.pause(owner) }, Modifier.prismFocus().testTag("books_pause")) {
            Text(tr(Msg.msg_65530fd463ea))
        }
        if (state.paused || state.waiting || state.failed.isNotEmpty() || state.folder.issue != null)
            OutlinedButton({ manager.retry(owner) }, Modifier.prismFocus().testTag("books_retry_download")) {
                Text(tr(if (state.paused) Msg.books_resume else Msg.msg_5189135a6110))
            }
    }
}

@Composable internal fun BookTransferProgress(id: String, state: BookDownloadsState) {
    val issue = state.failed[id]
    val active = state.active == id && !state.cachingCurrent
    Text(when {
        issue != null -> tr(when (issue) {
            BookDownloadIssue.ACCESS -> Msg.books_unavailable
            BookDownloadIssue.SPACE -> Msg.books_space
            BookDownloadIssue.NETWORK -> Msg.books_network
            BookDownloadIssue.STORAGE -> Msg.books_storage
            BookDownloadIssue.INCOMPLETE -> Msg.books_partial
        })
        active -> tr(Msg.books_downloading, state.done, state.total)
        state.paused -> tr(Msg.msg_65530fd463ea)
        state.waiting -> tr(Msg.books_network)
        else -> tr(Msg.books_queued)
    }, style = MaterialTheme.typography.bodySmall,
        color = if (issue == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    if (active && state.total > 0)
        LinearProgressIndicator(progress = { state.done.toFloat() / state.total }, Modifier.fillMaxWidth())
}

@Composable private fun BookCheck(text: String, checked: Boolean, tag: String, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).prismFocus().testTag(tag)
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, enabled = enabled)
        Text(text, style = MaterialTheme.typography.bodyLarge, color = if (enabled)
            MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun BookSettingsDialog(manager: BookDownloads, state: BookDownloadsState, dismiss: () -> Unit) {
    val owner = state.owner ?: return
    val context = LocalContext.current
    val folder = state.folder
    var pickedProfile by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedAccount by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && owner.profileId == pickedProfile && owner.accountId == pickedAccount && manager.state.value.owner == owner) {
            try {
                context.contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                manager.changeFolder(owner, uri.toString())
            } catch (_: Exception) { manager.folderError(owner) }
        }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr(Msg.books_settings)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BookCheck(tr(Msg.books_cache), state.current.enabled, "books_current_setting") { manager.cacheCurrent(owner, it) }
            Text(tr(Msg.books_cache_info), style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            BookCheck(tr(Msg.books_auto), state.auto, "books_shelf_setting", enabled = !folder.moving) {
                manager.automatic(owner, it)
            }
            Text(tr(Msg.books_auto_info), style = MaterialTheme.typography.bodySmall)
            BookHeading(tr(Msg.books_folder))
            Text(folder.label ?: trMessage("Внутренняя память приложения"), style = MaterialTheme.typography.bodyMedium)
            FolderStatus(folder)
            if (!folder.moving) {
                OutlinedButton({
                    pickedProfile = owner.profileId
                    pickedAccount = owner.accountId
                    try { picker.launch(null) } catch (_: Exception) { manager.folderError(owner) }
                }, Modifier.fillMaxWidth().prismFocus().testTag("books_pick_folder")) { Text(tr(Msg.books_choose)) }
                if (folder.label != null) TextButton({ manager.changeFolder(owner, null) },
                    Modifier.prismFocus().testTag("books_default_folder")) { Text(tr(Msg.books_default)) }
            }
        }
    }, confirmButton = {
        Button(dismiss, Modifier.prismFocus().testTag("books_settings_done")) { Text(tr(Msg.msg_ef05d57959cf)) }
    })
}

@Composable private fun FolderStatus(folder: BookFolder) {
    if (folder.moving) {
        Text(tr(Msg.books_moving, folder.moved, folder.count), style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (folder.issue != null) Text(tr(if (folder.issue == BookDownloadIssue.SPACE) Msg.books_space else Msg.books_folder_error),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}
