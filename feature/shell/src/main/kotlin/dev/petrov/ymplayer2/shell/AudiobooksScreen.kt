package dev.petrov.ymplayer2.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.designsystem.*
import dev.petrov.ymplayer2.designsystem.skin.UiIcon
import dev.petrov.ymplayer2.localization.*

@Composable internal fun AudiobooksScreen(catalog: BookCatalog, playback: PlaybackState,
    player: PlaybackController, auth: AccountAuthState?, signIn: () -> Unit, refreshAccount: () -> Unit,
    navigation: android.content.SharedPreferences? = null, exporter: AudioExportAccess? = null) {
    val account = auth?.takeIf { it.profileId == playback.profileId }
    val owner = account?.bookOwner()
    val state by catalog.state.collectAsStateWithLifecycle()
    val location = owner?.let { "${it.profileId}:${it.accountId}" }
    LaunchedEffect(owner) {
        if (owner != null) {
            // Persist only the destination. Chapter and time always come through BookListening.
            val edition = navigation?.getString("$location:edition", null)
            val title = navigation?.getString("$location:title", null)
            catalog.show(owner, if (edition != null && title != null) Audiobook(edition, title) else null)
        }
    }
    if (owner == null || state.owner != owner) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr(Msg.books_title), style = MaterialTheme.typography.headlineSmall)
            when {
                owner != null || account == null || account.phase == AuthPhase.LOADING || account.updatingAccount ->
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                account.phase == AuthPhase.SIGNED_IN -> {
                    account.issue?.let { Text(trIssue(it)) }
                    Button(refreshAccount, Modifier.prismFocus()) { Text(tr(Msg.msg_3f8a4e233c3e)) }
                }
                else -> {
                    Text(trMessage(MusicFailure.SIGN_IN.message()))
                    Button(signIn, Modifier.prismFocus().testTag("books_sign_in")) { Text(tr(Msg.account_connect)) }
                }
            }
        }
        return
    }
    key(owner) {
        val books = player as? AudiobookPlayback
        val progress = books?.bookListening
        val listening = progress?.state?.collectAsStateWithLifecycle()?.value?.takeIf { it.owner == owner }
        val accountShelf by catalog.shelf.state.collectAsStateWithLifecycle()
        val shelf = accountShelf.takeIf { it.owner == owner } ?: BookShelfState()
        val downloads = catalog.downloads?.state?.collectAsStateWithLifecycle()?.value?.forOwner(owner)
        var section by rememberSaveable {
            mutableStateOf(BookSection.entries.firstOrNull { it.name == navigation?.getString("$location:section", null) }
                ?: BookSection.CATALOG)
        }
        val selected = state.selected
        LaunchedEffect(section, selected?.id, state.loaded, state.loading) {
            if (navigation != null && (selected != null || state.loaded || state.loading)) {
                navigation.edit().putString("$location:section", section.name)
                    .putString("$location:edition", selected?.id).putString("$location:title", selected?.title).apply()
            }
        }
        val grid = key(state.query, section, state.genre) { rememberLazyGridState() }
        var filter by rememberSaveable(state.query, state.genre, section, stateSaver = bookFilterSaver) {
            mutableStateOf(BookFilter())
        }
        fun switch(page: BookSection) {
            if (state.query.isNotEmpty() || state.genre != null) catalog.browse(null)
            else if (page == BookSection.GENRES && state.genres.isEmpty() && !state.loading) catalog.browse(null)
            section = page
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle, progress, owner, section, selected?.id) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                do {
                    books?.refreshBookSession(owner)
                    if (selected != null || section != BookSection.CATALOG) break
                    delay(60_000)
                } while (true)
            }
        }
        LaunchedEffect(progress, state.details) {
            state.details?.let { progress?.opened(owner, it) }
        }
        LaunchedEffect(lifecycle, shelf.owner, section, selected?.id) {
            if (shelf.owner != owner) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Pick up changes made on the website or in the official app, including after a task switch.
                if (selected != null || section == BookSection.SHELF) {
                    while (true) {
                        catalog.shelf.refresh(force = true)
                        if (selected == null) catalog.shelf.refreshRecent()
                        delay(60_000)
                    }
                } else if (catalog.downloads?.state?.value?.forOwner(owner)?.auto == true) {
                    catalog.shelf.refresh(force = true)
                }
            }
        }
        SectionBackHandler(selected != null || section != BookSection.CATALOG || state.query.isNotBlank() || state.genre != null) {
            when {
                selected != null -> catalog.back()
                state.genre != null -> catalog.browse(null)
                else -> switch(BookSection.CATALOG)
            }
        }
        if (selected == null) {
            BookBrowser(state, grid, listening, catalog, section, ::switch, shelf, downloads, filter,
                refresh = { progress?.refresh(owner) },
                play = { recent -> books?.continueBook(owner, recent) },
                playing = playback.origin.book?.takeIf { playback.playing && it.accountId == owner.accountId }?.id,
                playingChapter = playback.current?.id, pause = player::toggle) { filter = it }
        } else {
            BookContents(state, selected, listening, playback, player, catalog, shelf, downloads, exporter,
                onRetry = { progress?.refresh(owner) },
                onMark = { details, chapter, finished -> progress?.manual(owner, details, chapter, finished) },
                play = { start -> books?.playBook(owner, start) })
        }
    }
}

private enum class BookSection(val title: Msg) {
    CATALOG(Msg.books_home), GENRES(Msg.radio_3a856dcd9b2f), SHELF(Msg.books_my_shelf)
}

@Composable private fun BookBrowser(state: BookCatalogState, grid: LazyGridState,
    listening: BookListeningState?, catalog: BookCatalog, section: BookSection, switch: (BookSection) -> Unit,
    shelf: BookShelfState, downloads: BookDownloadsState?,
    filter: BookFilter, refresh: () -> Unit, play: (RecentBook?) -> Unit, playing: String?,
    playingChapter: String?, pause: () -> Unit, onFilter: (BookFilter) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val manager = catalog.downloads
    val shelfIssue = shelf.issue
    val home = section == BookSection.CATALOG && state.query.isBlank()
    val genres = section == BookSection.GENRES && state.genre == null
    val searching = state.query.isNotBlank() && section == BookSection.CATALOG
    val resume = listening?.continuation?.takeIf { home }
    val byId = remember(listening, downloads) {
        when {
            listening == null || listening.syncing -> emptyMap()
            listening.received && listening.issue == null -> listening.marks.associateBy { it.book.id }
            listening.issue == MusicFailure.NETWORK -> listening.marks.filter {
                downloads?.current?.cached(it.book.id) != null || downloads.savedOnShelf(it.book.id)
            }.associateBy { it.book.id }
            else -> emptyMap()
        }
    }
    val fromShelf = shelf.liked
    var expandedRecent by rememberSaveable(shelf.owner?.accountId) { mutableStateOf(false) }
    val matches = remember(state.books, resume?.id, section, fromShelf, filter, genres) {
        when (section) {
            BookSection.CATALOG -> filter.apply(state.books.filterNot { it.id == resume?.id })
            BookSection.GENRES -> if (genres) emptyList() else filter.apply(state.books)
            BookSection.SHELF -> fromShelf.orEmpty()
        }
    }
    var filtering by remember { mutableStateOf(false) }
    fun dismissKeyboard() {
        keyboard?.hide()
        focus.clearFocus()
    }
    fun open(book: Audiobook) {
        dismissKeyboard()
        catalog.open(book)
    }
    if (filtering) BookFilterDialog(filter, state.books, { filtering = false }) {
        onFilter(it)
        filtering = false
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("books_screen")) {
        OutlinedTextField(state.query, {
            if (section != BookSection.CATALOG) switch(BookSection.CATALOG)
            catalog.search(it)
        }, Modifier.fillMaxWidth().testTag("books_search").prismFocus(),
            label = { Text(tr(Msg.books_title)) }, placeholder = { Text(tr(Msg.books_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { dismissKeyboard() }),
            leadingIcon = { SkinIcon(UiIcon.SEARCH, null) },
            trailingIcon = { if (state.query.isNotEmpty()) ActionIcon(UiIcon.CLOSE, tr(Msg.msg_6e1f7baa472f),
                { catalog.search("") }, Modifier.testTag("books_clear")) })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BookSection.entries.forEach { page ->
                FilterChip(
                    selected = section == page && !searching,
                    onClick = { dismissKeyboard(); switch(page) },
                    label = { Text(tr(page.title)) },
                    modifier = Modifier.prismFocus().testTag("books_${page.name.lowercase()}_tab"))
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(if (genres) 155.dp else 312.dp), state = grid,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("books_catalog"),
            contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (section == BookSection.SHELF) {
                item("shelf", span = { GridItemSpan(maxLineSpan) }) {
                    BookShelfHeader(manager, downloads, shelf) {
                        catalog.shelf.refresh(force = true)
                        catalog.shelf.refreshRecent()
                        refresh()
                    }
                }
                if (shelf.recent.isNotEmpty() || shelf.recentIssue != null || shelf.recentBusy || shelf.nextRecent != null) {
                    item("recent", span = { GridItemSpan(maxLineSpan) }) {
                        BookHeading(tr(Msg.books_recent))
                    }
                    val history = if (expandedRecent) shelf.recent else shelf.recent.take(3)
                    items(history.size, key = { "recent:$it" }) { index ->
                        val entry = history[index]
                        val book = entry.book
                        val chapter = entry.chapterId?.bookTrackId()
                        val point = chapter?.let { listening?.points?.get(it) }
                        val failure = listening?.continuationIssue?.takeIf { listening.failedRecent == entry }
                        val subtitle = when {
                            failure == MusicFailure.UNAVAILABLE && chapter != null -> tr(Msg.books_chapter_disabled)
                            failure != null -> bookIssueLabel(failure)
                            point?.finished == true -> tr(Msg.books_finished)
                            point != null && point.seconds > 0 && point.length > point.seconds ->
                                tr(Msg.books_chapter_remaining, bookTime(point.length - point.seconds))
                            entry.durationSeconds > 0 -> bookTime(entry.durationSeconds)
                            else -> ""
                        }
                        val active = playing == book.id && (entry.chapterId == null || entry.chapterId == playingChapter)
                        BookCard(book, null, ::open, title = entry.chapterTitle.ifBlank { book.title },
                            info = subtitle, tag = "recent_${entry.chapterId ?: book.id}",
                            playing = active, action = if (active) pause else { { play(entry) } })
                    }
                    item("more_recent", span = { GridItemSpan(maxLineSpan) }) {
                        val error = shelf.recentIssue
                        when {
                            shelf.recentBusy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            error != null -> BookIssue(error) { catalog.shelf.refreshRecent() }
                            history.size < shelf.recent.size || shelf.nextRecent != null ->
                                TextButton({
                                    if (history.size == shelf.recent.size) catalog.shelf.refreshRecent(more = true)
                                    expandedRecent = true
                                }, Modifier.prismFocus().testTag("books_recent_more")) {
                                    Text(tr(Msg.msg_c6826c783794))
                                }
                        }
                    }
                }
                item("later", span = { GridItemSpan(maxLineSpan) }) { BookHeading(tr(Msg.books_later)) }
            }
            val syncError = listening?.continuationIssue ?: listening?.historyIssue ?: listening?.issue
            if (home && syncError != null && (resume != null || syncError != MusicFailure.NETWORK)) {
                item("continue_retry", span = { GridItemSpan(maxLineSpan) }) {
                    BookIssue(syncError, refresh)
                }
            }
            if (resume != null) {
                item("continue", span = { GridItemSpan(maxLineSpan) }) { BookHeading(tr(Msg.books_shelf)) }
                item("continue:${resume.id}", span = { GridItemSpan(maxLineSpan) }) {
                    val local = downloads?.cached(resume.id)
                    Box(Modifier.testTag("books_continue")) {
                        BookCard(local?.book ?: resume, byId[resume.id], ::open, offline = downloads.savedOnShelf(resume.id),
                            playing = playing == resume.id, action = if (playing == resume.id) pause else { { play(null) } })
                    }
                }
            }
            if (genres) {
                items(state.genres, key = { "genre:${it.id}" }) { genre ->
                    FilledTonalButton({ catalog.browse(genre) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .prismFocus().testTag("books_genre_${genre.id}"), shape = MaterialTheme.shapes.medium,
                        contentPadding = PaddingValues(10.dp)) {
                        Text(genre.title, Modifier.weight(1f))
                        SkinIcon(UiIcon.FORWARD, null, Modifier.size(16.dp))
                    }
                }
            }
            if (searching || state.genre != null || home && matches.isNotEmpty()) {
                item("heading", span = { GridItemSpan(maxLineSpan) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.genre != null) ActionIcon(UiIcon.BACK, tr(Msg.radio_3a856dcd9b2f), { catalog.browse(null) })
                        Box(Modifier.weight(1f)) { BookHeading(state.genre?.title ?: tr(when {
                            searching -> Msg.books_results
                            else -> Msg.books_catalog
                        })) }
                        if ((searching || state.genre != null) && state.books.isNotEmpty())
                            TextButton({ dismissKeyboard(); filtering = true }, Modifier.prismFocus().testTag("books_filter")) {
                                SkinIcon(if (filter == BookFilter()) UiIcon.EQUALIZER else UiIcon.CHECK, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr(Msg.books_filter))
                            }
                    }
                }
            }
            items(matches, key = { it.id }) { book ->
                val onShelf = section == BookSection.SHELF
                val waiting = onShelf && downloads?.pending?.any { it.id == book.id } == true
                val cover = downloads?.cached(book.id)?.book?.artwork ?: book.artwork
                BookCard(book.copy(artwork = cover), byId[book.id], ::open,
                    offline = downloads.savedOnShelf(book.id),
                    transfer = downloads?.takeIf { waiting })
            }
            // Never anchor an initially empty grid to the footer as the first results arrive.
            item(if (state.loaded || matches.isNotEmpty()) "footer" else "initial", span = { GridItemSpan(maxLineSpan) }) {
                val empty = matches.isEmpty() && resume == null && (!genres || state.genres.isEmpty())
                val issue = state.issue
                when {
                    section == BookSection.SHELF -> when {
                        shelf.busy && empty -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        shelfIssue != null && fromShelf == null -> BookIssue(shelfIssue) { catalog.shelf.refresh(force = true) }
                        empty && fromShelf != null -> Text(tr(if (shelf.recent.isEmpty()) Msg.books_no_likes else Msg.books_later_empty))
                        else -> Unit
                    }
                    state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().testTag("books_loading"))
                    issue != null -> BookIssue(issue, catalog::retry)
                    else -> Column {
                        if (state.loaded && empty) Text(tr(if (filter == BookFilter()) Msg.msg_480fae1c4bc9 else Msg.books_no_matches),
                            Modifier.padding(vertical = 12.dp).testTag("books_empty"))
                        if (state.nextPage != null) OutlinedButton(catalog::more, Modifier.prismFocus().testTag("books_more")) {
                            Text(tr(Msg.msg_c6826c783794))
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun BookHeading(title: String) {
    Text(title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable internal fun BookCover(book: Audiobook, modifier: Modifier) {
    val frame = modifier.clip(MaterialTheme.shapes.medium)
    PublicArtwork(book.artwork, tr(Msg.msg_70daf92e717a, book.title), frame, ContentScale.Crop, "book_cover_${book.id}") {
        Box(frame.background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            SkinIcon(UiIcon.BOOKS, null, Modifier.fillMaxSize(.55f), MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Composable private fun BookCard(book: Audiobook, mark: BookMark?, open: (Audiobook) -> Unit,
    offline: Boolean = false, transfer: BookDownloadsState? = null,
    title: String = book.title, info: String? = null, tag: String = "book_${book.id}",
    playing: Boolean = false, action: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).prismFocus()
        .clickable(role = Role.Button) { open(book) }.testTag(tag),
        shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BookCover(book, Modifier.size(76.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (book.credits.isNotBlank()) Text(book.credits, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val label = info ?: if (mark != null) mark.label() else listOfNotNull(book.year?.toString(),
                    book.chapterCount.takeIf { it > 0 }?.let { tr(Msg.books_chapter_count, it) }).joinToString("   •   ")
                if (label.isNotBlank()) Text(label, style = MaterialTheme.typography.labelMedium,
                    color = if (mark != null) colors.primary else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (transfer != null) BookTransferProgress(book.id, transfer)
            }
            if (offline) SkinIcon(UiIcon.OFFLINE, tr(Msg.books_available),
                Modifier.size(24.dp).testTag("books_ready_${book.id}"), colors.primary)
            if (action != null) ActionIcon(if (playing) UiIcon.PAUSE else UiIcon.PLAY,
                tr(if (playing) Msg.msg_65530fd463ea else Msg.books_play), action, Modifier.testTag("${tag}_play"))
            else if (!offline) SkinIcon(UiIcon.FORWARD, null, Modifier.size(20.dp), colors.onSurfaceVariant)
        }
    }
}

internal fun BookMark.label() = if (finished) tr(Msg.books_finished)
    else tr(Msg.books_position, chapterNumber, book.chapterCount, bookTime(seconds))

internal fun bookTime(seconds: Int): String = if (seconds >= 3600)
    "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else secondsLabel(seconds)

@Composable internal fun BookSeekButtons(state: PlaybackState, player: PlaybackController) {
    val duration = state.current?.durationSeconds ?: 0
    for (step in listOf(-15, 30)) {
        val hint = tr(if (step < 0) Msg.books_rewind else Msg.books_forward)
        FilledTonalButton({ player.seek((state.positionSeconds + step).coerceIn(0, duration)) },
            Modifier.heightIn(min = 48.dp).prismFocus().testTag("book_seek_$step").semantics { contentDescription = hint },
            enabled = duration > 0, contentPadding = PaddingValues(horizontal = 10.dp)) {
            Text(if (step > 0) "+$step" else "−15")
        }
        Spacer(Modifier.width(6.dp))
    }
}

@Composable private fun bookIssueLabel(failure: MusicFailure) = when (failure) {
    MusicFailure.UNAVAILABLE, MusicFailure.ACCESS -> tr(Msg.books_unavailable)
    MusicFailure.NO_PROGRESS -> trMessage(MusicFailure.RESPONSE.message())
    else -> trMessage(failure.message())
}

@Composable internal fun BookIssue(failure: MusicFailure, retry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(bookIssueLabel(failure), color = MaterialTheme.colorScheme.error)
        OutlinedButton(retry, Modifier.prismFocus().testTag("books_retry")) { Text(tr(Msg.msg_5189135a6110)) }
    }
}
