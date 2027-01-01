package dev.petrov.ymplayer2.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.designsystem.*
import dev.petrov.ymplayer2.designsystem.skin.UiIcon
import dev.petrov.ymplayer2.localization.*

@Composable internal fun BookContents(state: BookCatalogState, selected: Audiobook, listening: BookListeningState?,
    playback: PlaybackState, player: PlaybackController, catalog: BookCatalog, shelf: BookShelfState,
    downloads: BookDownloadsState?, exporter: AudioExportAccess?, onRetry: () -> Unit, onMark: (AudiobookDetails, Track, Boolean) -> Unit,
    play: (BookStart) -> Unit) {
    val owner = state.owner ?: return
    // A Search field can still own the IME when its screen leaves composition on API 23.
    // The contents have no editor. Close the IME on the destination window as well.
    val view = androidx.compose.ui.platform.LocalView.current
    val imeVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    LaunchedEffect(view, selected.id, imeVisible) {
        if (imeVisible) {
            withFrameNanos { }
            val ime = view.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as android.view.inputmethod.InputMethodManager
            ime.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }
    val details = downloads?.cached(selected.id) ?: state.details
    val book = details?.book ?: selected
    val complete = remember(details) { details?.completeContents() == true }
    val file = downloads?.current?.cached(book.id) != null || downloads.savedOnShelf(book.id)
    val offline = listening?.issue == MusicFailure.NETWORK && file
    val ready = listening != null && (offline || listening.received && listening.issue == null && !listening.syncing)
    val mark = listening?.takeIf { ready }?.mark(book.id)
    val start = remember(details, mark) { details?.start(mark) }
    val playingId = playback.current?.id?.takeIf { playback.profileId == owner.profileId &&
        playback.origin.book == BookOrigin(book.id, owner.accountId) && (playback.playing || playback.buffering ||
            (mark != null && !mark.finished && mark.chapterId == it && mark.seconds == playback.positionSeconds)) }
    val list = rememberLazyListState()
    var expanded by rememberSaveable(book.id) { mutableStateOf(false) }
    val length = remember(details) { details?.chapters?.sumOf { it.durationSeconds.toLong() }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() }
    val active = remember(playingId, details) { details?.chapters?.indexOfFirst { it.id == playingId } ?: -1 }
    // The entire header is one lazy item. Only a chapter change can move the viewport.
    LaunchedEffect(active, book.id) {
        if (active >= 0) {
            withFrameNanos { }
            val layout = list.layoutInfo
            val row = layout.visibleItemsInfo.firstOrNull { it.index == active + 1 }
            if (row == null || row.offset < 0 || row.offset + row.size > layout.viewportEndOffset)
                list.scrollToItem(active + 1)
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("book_contents"), state = list,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item("edition") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    BookCover(book, Modifier.size(88.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(book.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("book_title"))
                        if (book.credits.isNotBlank()) Text(book.credits, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val info = listOfNotNull(book.year?.toString(), length?.takeIf { it > 0 }?.let(::bookTime)).joinToString(" · ")
                        if (info.isNotBlank()) Text(info, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (details == null) {
                    if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.issue?.let { BookIssue(it, catalog::retry) }
                } else {
                    if (listening?.syncing == true) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (listening?.issue != null && !offline) {
                        BookIssue(listening.issue!!, onRetry)
                    } else if (offline) {
                        TextButton(onRetry, Modifier.prismFocus().testTag("book_progress_retry")) {
                            SkinIcon(UiIcon.REFRESH, null)
                            Spacer(Modifier.width(6.dp))
                            Text(tr(Msg.books_progress_error), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (mark != null) Text(mark.label(), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("book_progress"))
                    if (!ready && active < 0) return@Column
                    if (start != null) {
                        Button({
                            if (active >= 0 && playback.playing && playback.error == null) player.toggle() else play(start)
                        }, Modifier.fillMaxWidth().heightIn(min = 48.dp).prismFocus().testTag("book_play"), enabled = ready || active >= 0 && playback.playing) {
                            val pause = active >= 0 && playback.playing
                            SkinIcon(if (pause) UiIcon.PAUSE else UiIcon.PLAY, null)
                            Spacer(Modifier.width(8.dp))
                            Text(tr(when {
                                pause -> Msg.msg_65530fd463ea
                                mark == null -> Msg.books_play
                                mark.finished -> Msg.books_over
                                else -> Msg.books_resume
                            }))
                        }
                    } else Text(tr(if (mark == null) Msg.books_unavailable else Msg.books_missing_mark),
                        color = MaterialTheme.colorScheme.error)
                    BookActions(book, shelf, catalog, downloads, complete, export = exporter?.let { access ->
                        {
                            val export = BookMp3Export(owner, details, tr(Msg.books_unknown_author))
                            access.ask(AudioExportRequest(owner.profileId, book.title, book = export))
                        }
                    })
                    if (details.needsBookOption && downloads?.cached(book.id) == null)
                        Text(tr(Msg.books_option), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (details.description.isNotBlank()) {
                        TextButton({ expanded = !expanded }, Modifier.prismFocus().testTag("book_description")) {
                            Text(tr(if (expanded) Msg.books_hide else Msg.books_description))
                            SkinIcon(if (expanded) UiIcon.UP else UiIcon.DOWN, null)
                        }
                        if (expanded) Text(details.description, style = MaterialTheme.typography.bodyMedium)
                    }
                    BookHeading(tr(Msg.books_chapter_count, details.chapters.size))
                }
            }
        }
        if (details != null) {
            itemsIndexed(details.chapters, key = { _, chapter -> chapter.id }) { index, chapter ->
                val point = listening?.takeIf { ready }?.point(chapter)
                val finished = point?.finished == true
                val saved = if (finished) 0 else point?.seconds ?: 0
                val current = index == active
                val highlighted = current || playingId == null && mark?.chapterId == chapter.id && !mark.finished
                val colors = MaterialTheme.colorScheme
                val enabled = ready && chapter.available
                Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                    .background(if (highlighted) colors.secondaryContainer else colors.surfaceContainer)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).prismFocus()
                        .clickable(enabled = enabled, role = Role.Button) {
                            if (current && playback.playing && playback.error == null) player.toggle()
                            else details.start(selected = chapter.id)?.let {
                                play(it.copy(seconds = saved.coerceIn(0, (chapter.durationSeconds - 1).coerceAtLeast(0))))
                            }
                        }.testTag("book_chapter_$index").padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        Column(Modifier.weight(1f)) {
                            Text(chapter.title, style = MaterialTheme.typography.bodyMedium,
                                color = if (chapter.available) colors.onSurface else colors.onSurfaceVariant)
                            if (finished) Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                SkinIcon(UiIcon.CHECK, null, Modifier.size(16.dp))
                                Text(tr(Msg.books_finished), Modifier.testTag("book_done_$index"),
                                    style = MaterialTheme.typography.labelMedium, color = colors.primary)
                            } else if (saved > 0 && chapter.durationSeconds > saved) {
                                Text(tr(Msg.books_chapter_remaining, bookTime(chapter.durationSeconds - saved)),
                                    Modifier.testTag("book_remaining_$index"), style = MaterialTheme.typography.labelMedium,
                                    color = colors.primary)
                            }
                        }
                        if (current) SkinIcon(UiIcon.NOW_PLAYING, tr(Msg.books_current))
                        else if (chapter.available) Text(bookTime(chapter.durationSeconds),
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        else SkinIcon(UiIcon.BLOCK, tr(Msg.books_chapter_disabled))
                        Box {
                            var menu by remember { mutableStateOf(false) }
                            ActionIcon(UiIcon.MORE, tr(Msg.msg_7e6258d504ba, chapter.title), { menu = true },
                                Modifier.testTag("book_more_$index"), enabled = ready)
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(tr(if (finished) Msg.books_mark_unlistened else Msg.books_mark_listened)) },
                                    modifier = Modifier.testTag("book_mark_$index"),
                                    onClick = { menu = false; onMark(details, chapter, !finished) })
                            }
                        }
                    }
                    if (current) BookChapterControls(playback, player)
                }
            }
        }
    }
}

@Composable private fun BookChapterControls(state: PlaybackState, player: PlaybackController) {
    val track = state.current ?: return
    val duration = track.durationSeconds.coerceAtLeast(1)
    var drag by remember(track.id) { mutableStateOf<Float?>(null) }
    val position = (drag?.toInt() ?: state.positionSeconds).coerceIn(0, duration)
    val label = tr(Msg.books_current)
    Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 6.dp).testTag("book_active_row")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(bookTime(position), style = MaterialTheme.typography.labelMedium)
            Slider(value = drag ?: position.toFloat(), onValueChange = { drag = it },
                onValueChangeFinished = { drag?.let { player.seek(it.toInt()) }; drag = null },
                modifier = Modifier.weight(1f).testTag("book_slider").semantics { contentDescription = label }
                    .horizontalSliderNavigation { player.seek((position + it * 5).coerceIn(0, duration)) },
                valueRange = 0f..duration.toFloat(), enabled = track.durationSeconds > 0)
            Text(bookTime(duration), style = MaterialTheme.typography.labelMedium)
        }
        if (state.buffering) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(trMessage(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            ActionIcon(UiIcon.PREVIOUS, tr(Msg.books_previous), { player.skip(-1) }, Modifier.testTag("book_prev"), state.canSkipPrevious)
            FilledIconButton(player::toggle, Modifier.size(48.dp).prismFocus().testTag("book_toggle")) {
                SkinIcon(if (state.playing) UiIcon.PAUSE else UiIcon.PLAY,
                    tr(if (state.playing) Msg.msg_65530fd463ea else Msg.msg_bdd37eb21746))
            }
            ActionIcon(UiIcon.NEXT, tr(Msg.books_next), { player.skip(1) }, Modifier.testTag("book_next"), state.canSkipNext)
            BookSeekButtons(state, player)
            ActionIcon(UiIcon.STOP, tr(Msg.msg_3396400da0c4), player::stop, Modifier.testTag("book_stop"))
        }
    }
}
