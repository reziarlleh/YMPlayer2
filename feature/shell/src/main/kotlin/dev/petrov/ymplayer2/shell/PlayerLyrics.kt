package dev.petrov.ymplayer2.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.petrov.ymplayer2.core.LyricsProvider
import dev.petrov.ymplayer2.core.PlaybackController
import dev.petrov.ymplayer2.core.PlaybackState
import dev.petrov.ymplayer2.core.SongLyrics
import dev.petrov.ymplayer2.core.Track
import dev.petrov.ymplayer2.designsystem.prismFocus
import dev.petrov.ymplayer2.localization.Msg
import dev.petrov.ymplayer2.localization.tr
import dev.petrov.ymplayer2.localization.trMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

internal sealed interface LyricsDisplay {
    data object Loading : LyricsDisplay
    data object Missing : LyricsDisplay
    data object Failed : LyricsDisplay
    data class Ready(val lyrics: SongLyrics) : LyricsDisplay
}

@Composable internal fun rememberLyrics(provider: LyricsProvider, profile: String, track: Track, attempt: Int): LyricsDisplay =
    key(provider, profile, track.id, track.uri, attempt) {
        val display by produceState<LyricsDisplay>(LyricsDisplay.Loading) {
            value = try { provider.load(profile, track)?.let { LyricsDisplay.Ready(it) } ?: LyricsDisplay.Missing }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { LyricsDisplay.Failed }
        }
        display
    }

@Composable internal fun LyricsNotice(display: LyricsDisplay, retry: () -> Unit) {
    val message = when (display) {
        LyricsDisplay.Loading -> tr(Msg.lyrics_loading)
        LyricsDisplay.Missing -> tr(Msg.lyrics_missing)
        LyricsDisplay.Failed -> tr(Msg.lyrics_failed)
        is LyricsDisplay.Ready -> return
    }
    Row(Modifier.fillMaxWidth().testTag("lyrics_notice"), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (display == LyricsDisplay.Failed) TextButton(retry, Modifier.prismFocus().testTag("lyrics_retry")) {
            Text(trMessage("Повторить"))
        }
    }
}

@Composable internal fun PlayerLyrics(lyrics: SongLyrics, state: PlaybackState, player: PlaybackController, modifier: Modifier) {
    val timed = lyrics as? SongLyrics.Timed
    val lines = remember(lyrics) {
        when (lyrics) {
            is SongLyrics.Plain -> lyrics.text.lines()
            is SongLyrics.Timed -> lyrics.lines.map { it.text }
        }
    }
    var following by remember { mutableStateOf(true) }
    val active = if (timed == null) -1 else {
        val position by produceState(player.positionMillis(), player, state.playing, state.positionSeconds) {
            value = player.positionMillis()
            while (state.playing) {
                delay(100)
                value = player.positionMillis()
            }
        }
        timed.lineAt(position)
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val manualScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) following = false
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(active, following) {
        if (following) {
            val target = (active - 1).coerceAtLeast(0)
            if (abs(list.firstVisibleItemIndex - target) > 6) list.scrollToItem(target)
            else list.animateScrollToItem(target)
        }
    }
    val keyStep = with(LocalDensity.current) { 80.dp.toPx() }
    Column(modifier.fillMaxWidth().testTag("lyrics_panel")) {
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().testTag("lyrics_lines")
            .nestedScroll(manualScroll).prismFocus().onPreviewKeyEvent { event ->
                val direction = when (event.key) {
                    Key.DirectionUp -> -1
                    Key.DirectionDown -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type != KeyEventType.KeyDown || (direction < 0 && !list.canScrollBackward) ||
                    (direction > 0 && !list.canScrollForward)) return@onPreviewKeyEvent false
                following = false
                scope.launch { list.scrollBy(direction * keyStep) }
                true
            }.focusable(), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            itemsIndexed(lines) { index, line ->
                val current = index == active && line.isNotBlank()
                val appearance = if (current) Modifier.testTag("lyrics_current_line").semantics { selected = true }
                    .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium) else Modifier
                Text(line.ifEmpty { " " }, Modifier.fillMaxWidth().then(appearance).padding(horizontal = 10.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
        }
        if (timed != null && !following) TextButton({ following = true }, Modifier.align(Alignment.End).prismFocus().testTag("lyrics_follow")) {
            Text(tr(Msg.lyrics_follow))
        }
    }
}
