package dev.petrov.ymplayer2.playback

import android.view.KeyEvent
import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/** The account and its catalog are published separately during cold start. */
internal suspend fun OnlineMusic.awaitBookOwner(profile: String): BookOwner? {
    val (auth, catalog) = accounts.state.combine(catalog) { account, tracks -> account to tracks }
        .first { (account, tracks) ->
            when {
                account.profileId.isNotEmpty() && account.profileId != profile -> true
                account.phase == AuthPhase.LOADING -> false
                account.phase != AuthPhase.SIGNED_IN -> true
                account.account == null -> account.issue != null
                else -> tracks.profileId == profile && tracks.enabled
            }
        }
    return auth.bookOwner()?.takeIf { it.profileId == profile && catalog.profileId == profile && catalog.enabled }
}

fun KeyEvent.isScreenMediaKey() = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
    KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP,
    KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> true
    else -> false
}

/** Only physical events use the visible destination. A controller action still belongs to its own session. */
fun AndroidPlayback.handleScreenKey(event: KeyEvent, books: Boolean, screen: StateFlow<BookCatalogState>? = null): Boolean {
    if (!event.isScreenMediaKey()) return false
    val press = event.deviceId to event.keyCode
    // A DOWN can synchronously replace a book with music. Its UP still belongs to the same command.
    if (event.action == KeyEvent.ACTION_UP) return routedMediaKeys.remove(press)
    if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return press in routedMediaKeys
    routedMediaKeys.remove(press)
    if (carClipOutputActive) return false
    val output = state.value
    val reading = output.origin.book
    // Ordinary media, the radio and car clients retain Media3's normal handling.
    if (!books && (reading == null || radioMode)) return false
    val key = event.keyCode
    val toggle = key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || key == KeyEvent.KEYCODE_HEADSETHOOK
    routedMediaKeys.add(press)

    val owner = bookListening.state.value.owner?.takeIf { it.profileId == output.profileId }
    val shown = screen?.value?.takeIf { it.owner == owner }
    val readingHere = books && !radioMode && reading != null && reading.accountId == owner?.accountId
    val current = readingHere && (shown?.selected == null || shown.selected?.id == reading.id)
    if (books) {
        if (toggle && cancelPendingBookPlay()) return true
        // Pause/Stop act on the audible edition even while browsing another one.
        if (key == KeyEvent.KEYCODE_MEDIA_PAUSE || key == KeyEvent.KEYCODE_MEDIA_STOP) {
            cancelPendingBookPlay()
            if (readingHere) {
                if (key == KeyEvent.KEYCODE_MEDIA_STOP) stop() else sessionPause()
            }
            return true
        }
        if (toggle && readingHere && output.playing) {
            sessionPause()
            return true
        }
        if ((toggle || key == KeyEvent.KEYCODE_MEDIA_PLAY) && (!current || !output.playing)) {
            requestBookPlay(screen)
            return true
        }
        // A key in the catalog must never operate the underlying music queue.
        if (!current) return true
    }
    val target: PlaybackController = if (books) this else musicPlayer
    val playing = target.state.value.playing
    when {
        toggle -> target.toggle()
        key == KeyEvent.KEYCODE_MEDIA_PLAY && !playing -> target.toggle()
        key == KeyEvent.KEYCODE_MEDIA_PAUSE && playing -> target.toggle()
        key == KeyEvent.KEYCODE_MEDIA_STOP && (playing || books) -> target.stop()
        key == KeyEvent.KEYCODE_MEDIA_NEXT && target.state.value.canSkipNext -> target.skip(1)
        key == KeyEvent.KEYCODE_MEDIA_PREVIOUS && target.state.value.canSkipPrevious -> target.skip(-1)
        key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> target.seek(target.state.value.positionSeconds + 30)
        key == KeyEvent.KEYCODE_MEDIA_REWIND -> target.seek((target.state.value.positionSeconds - 15).coerceAtLeast(0))
    }
    return true
}
