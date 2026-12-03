package dev.petrov.ymplayer2.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.designsystem.*
import dev.petrov.ymplayer2.designsystem.skin.*
import dev.petrov.ymplayer2.localization.*
import kotlinx.coroutines.CancellationException

/** Browse sample tracks in the demo or use the local index when the file browser is unavailable. */
@Composable
internal fun CatalogScreen(
    tracks: List<Track>,
    player: PlaybackController,
    state: CatalogState,
    demo: Boolean,
    folders: () -> Unit,
    indexed: IndexedLocalLibrary?,
    retry: () -> Unit,
) {
    var source by rememberSaveable { mutableStateOf<Source?>(null) }
    var offline by rememberSaveable { mutableStateOf(false) }
    var availableOnly by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf(Category.TRACKS) }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var descending by rememberSaveable { mutableStateOf(false) }
    val holder = rememberSaveableStateHolder()
    val playback by player.state.collectAsState()
    val queuedIds = playback.explicitQueueIds ?: remember(playback.queue) { playback.queue.mapTo(hashSetOf(), Track::id) }
    val sources = remember(tracks) { tracks.mapTo(linkedSetOf(), Track::source) }
    val filter = CatalogFilter(source, offline || state == CatalogState.OFFLINE, availableOnly)
    val currentDetail = detail
    val grouped = currentDetail == null && category != Category.TRACKS
    val dimension = category.dimension()
    val selection = rememberTrackSelection(playback.profileId, filter, category, currentDetail, descending, state)
    val loaded = state == CatalogState.READY || state == CatalogState.OFFLINE
    var visibleCount by rememberSaveable(filter, category, currentDetail, descending) { mutableIntStateOf(80) }
    val revision = indexed?.indexRevision
    BackHandler(detail != null) { detail = null }

    val groupBatches = remember(indexed, revision, filter, dimension, descending) {
        mutableMapOf<Int, CatalogPage<CatalogGroup>>()
    }
    val trackBatches = remember(indexed, revision, filter, dimension, currentDetail, descending) {
        mutableMapOf<Int, CatalogPage<Track>>()
    }
    val diskGroups by key(indexed, revision, filter, dimension, descending, visibleCount, grouped) {
        produceState<Result<CatalogPage<CatalogGroup>>?>(null) {
            if (indexed != null && grouped) value = catalogResult {
                readPages(groupBatches, visibleCount) { offset ->
                    indexed.pageGroups(filter, dimension, descending, offset, 80)
                }
            }
        }
    }
    val diskTracks by key(indexed, revision, filter, dimension, currentDetail, descending, visibleCount, grouped) {
        produceState<Result<CatalogPage<Track>>?>(null) {
            if (indexed != null && !grouped) value = catalogResult {
                readPages(trackBatches, visibleCount) { offset ->
                    indexed.pageTracks(filter, descending, currentDetail, dimension, offset, 80)
                }
            }
        }
    }
    val groups = if (indexed != null) diskGroups?.getOrNull()
    else if (loaded && grouped) remember(tracks, filter, category, descending, visibleCount) {
        CatalogQueries.groups(tracks, filter, { it.group(category) }, descending, limit = visibleCount)
    } else null
    val page = if (indexed != null) diskTracks?.getOrNull()
    else if (loaded && !grouped) remember(tracks, filter, category, currentDetail, descending, visibleCount) {
        CatalogQueries.tracks(tracks, filter, descending, currentDetail, { it.group(category) }, limit = visibleCount)
    } else null
    val result = if (grouped) diskGroups else diskTracks
    val indexLoading = indexed != null && result == null
    val indexFailed = result?.isFailure == true
    val maxVisible = if (indexed != null) Int.MAX_VALUE else 50_000
    val hasMore = (groups?.hasMore == true || page?.hasMore == true) && visibleCount < maxVisible

    Column(Modifier.fillMaxSize()) {
        if (selection.active) SelectionToolbar(selection, player)
        holder.SaveableStateProvider(currentDetail ?: "root") {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("catalog_list"),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (currentDetail != null) ActionIcon(UiIcon.BACK, tr(Msg.msg_b0f0ab86be80), { detail = null })
                        Text(currentDetail?.let { localGroupLabel(it, category) } ?: tr(Msg.msg_0a20ddc9928f),
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (loaded && !grouped && !selection.active) OutlinedButton({ selection.active = true },
                            Modifier.prismFocus().testTag("bulk_start")) { Text(tr(Msg.bulk_select)) }
                    }
                }
                if (!demo && currentDetail == null) item {
                    OutlinedButton(folders, Modifier.prismFocus().testTag("manage_folders")) {
                        SkinIcon(UiIcon.FOLDER, null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr(Msg.msg_8f458964546a))
                    }
                }
                if (currentDetail == null && loaded) {
                    item {
                        ChoiceRow(category.name, Modifier.fillMaxWidth()) { choice ->
                            Category.entries.filter { demo || it != Category.PLAYLISTS }.forEach { item ->
                                FilterChip(category == item, { category = item }, { Text(trMessage(item.label)) },
                                    choice(item.name).prismFocus().testTag("category_${item.name}"))
                            }
                        }
                    }
                    item {
                        ChoiceRow(source?.name ?: "ALL", Modifier.fillMaxWidth()) { choice ->
                            FilterChip(source == null, { source = null }, { Text(tr(Msg.msg_71e214e1477f)) },
                                choice("ALL").prismFocus().testTag("filter_all"))
                            Source.entries.filter { it in sources }.forEach { item ->
                                FilterChip(source == item, { source = item }, { Text(trMessage(item.label)) },
                                    choice(item.name).prismFocus().testTag("filter_${item.name}"))
                            }
                        }
                    }
                    item {
                        ChoiceRow(if (availableOnly && !offline) "available" else "offline", Modifier.fillMaxWidth()) { choice ->
                            FilterChip(offline, { offline = !offline }, { Text(tr(Msg.msg_8514965e4ae0)) },
                                choice("offline").prismFocus().testTag("filter_offline"))
                            FilterChip(availableOnly, { availableOnly = !availableOnly }, { Text(tr(Msg.msg_20c3a85f6767)) },
                                choice("available").prismFocus().testTag("filter_available"))
                            AssistChip({ descending = !descending }, { Text(tr(if (descending) Msg.msg_cb3d171cdbfd else Msg.msg_fa58ba03d4c5)) },
                                choice("sort").prismFocus())
                        }
                    }
                }
                when {
                    state == CatalogState.ERROR -> item {
                        CatalogMessage(tr(Msg.msg_f7be0cbd0b8a), tr(Msg.msg_e3c30e30adb9), retry, tr(Msg.msg_5189135a6110))
                    }
                    state == CatalogState.EMPTY -> item {
                        CatalogMessage(tr(Msg.msg_f8480d481387), tr(Msg.msg_7e57673a5d4c), retry, tr(Msg.msg_ee9181d5fe7d))
                    }
                    indexLoading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    indexFailed -> item {
                        CatalogMessage(tr(Msg.msg_293a0bf80248), tr(Msg.msg_c6087f7e1289), retry, tr(Msg.msg_603e460bf59c))
                    }
                    (groups?.total ?: page?.total ?: 0) == 0 -> item {
                        CatalogMessage(tr(Msg.msg_480fae1c4bc9), tr(Msg.msg_d555eba48a2d), {
                            source = null
                            offline = false
                            availableOnly = false
                        }, tr(Msg.msg_407f871778d3))
                    }
                    else -> {
                        if (state == CatalogState.OFFLINE) item {
                            Text(tr(Msg.msg_ded8b330175a), color = MaterialTheme.colorScheme.primary)
                        }
                        if (grouped) items(groups?.items.orEmpty(), key = { "local:${it.name}" }) { group ->
                            Surface(onClick = { detail = group.name }, modifier = Modifier.fillMaxWidth().prismFocus(),
                                shape = MaterialTheme.shapes.medium) {
                                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    TrackArtwork(group.sample, Modifier.size(64.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(localGroupLabel(group.name, category), fontWeight = FontWeight.Bold,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(tr(Msg.msg_29c90888994f, group.count), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    SkinIcon(UiIcon.FORWARD, tr(Msg.msg_ea1f40824607))
                                }
                            }
                        } else {
                            item {
                                Text(tr(Msg.msg_12e3d1e9d948, page?.total ?: 0) + if (demo) tr(Msg.msg_73e0d3beed31) else "",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            items(page?.items.orEmpty(), key = Track::id) { track ->
                                TrackRow(track, play = { player.select(track.id) }, enqueue = { player.enqueue(track.id) },
                                    queued = track.id in queuedIds || playback.automaticLocal && track.source != Source.YANDEX &&
                                        (playback.automaticSource == null || playback.automaticSource == track.source),
                                    checked = if (selection.active) selection.contains(track.id) else null,
                                    toggleSelection = if (selection.active) ({ selection.toggle(track) }) else null)
                            }
                        }
                        if (hasMore) item {
                            OutlinedButton({ visibleCount += minOf(80, maxVisible - visibleCount) },
                                Modifier.fillMaxWidth().prismFocus().testTag("catalog_more")) { Text(tr(Msg.msg_fc0f3616f567)) }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun <T> readPages(
    batches: MutableMap<Int, CatalogPage<T>>,
    visibleCount: Int,
    read: suspend (Int) -> CatalogPage<T>,
): CatalogPage<T> {
    for (offset in 0 until visibleCount step 80) {
        val page = batches[offset] ?: read(offset).also { batches[offset] = it }
        if (!page.hasMore) break
    }
    return CatalogPage(batches.toSortedMap().values.flatMap { it.items }, batches[0]?.total ?: 0, 0)
}

private suspend fun <T> catalogResult(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}

private fun Category.dimension() = when (this) {
    Category.ALBUMS -> CatalogDimension.ALBUMS
    Category.ARTISTS -> CatalogDimension.ARTISTS
    Category.GENRES -> CatalogDimension.GENRES
    Category.FOLDERS -> CatalogDimension.FOLDERS
    Category.TRACKS, Category.PLAYLISTS -> CatalogDimension.TRACKS
}

@Composable private fun CatalogMessage(title: String, description: String, action: () -> Unit, label: String) {
    Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(action, Modifier.prismFocus()) { Text(label) }
    }
}
