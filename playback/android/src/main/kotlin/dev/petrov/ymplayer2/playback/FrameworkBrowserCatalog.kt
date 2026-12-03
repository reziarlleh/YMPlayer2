package dev.petrov.ymplayer2.playback

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.legacy.MediaBrowserCompat
import androidx.media3.session.legacy.MediaBrowserServiceCompat.Result
import androidx.media3.session.legacy.MediaDescriptionCompat
import androidx.media3.session.legacy.MediaSessionManager.RemoteUserInfo

/** Only framework-binder reads of the same public catalog used by an ordinary connected client. */
@androidx.annotation.OptIn(UnstableApi::class)
@SuppressLint("RestrictedApi")
internal object FrameworkBrowserCatalog {
    @JvmStatic
    fun loadChildren(browser: RemoteUserInfo, parentId: String?, result: Result<List<MediaBrowserCompat.MediaItem>>,
        options: Bundle?): Boolean {
        if (!isAnonymousFrameworkBrowser(browser) || parentId != BrowserSources.ROOT) return false
        val page = options?.getInt(MediaBrowserCompat.EXTRA_PAGE, 0) ?: 0
        val size = options?.getInt(MediaBrowserCompat.EXTRA_PAGE_SIZE, 0) ?: 0
        val children = if (page >= 0 && size > 0) BrowserSources.children(parentId, page, size)
            else BrowserSources.children(parentId, 0, Int.MAX_VALUE)
        result.sendResult(children.map(::legacyItem))
        return true
    }

    @JvmStatic
    fun loadItem(browser: RemoteUserInfo, mediaId: String?, result: Result<MediaBrowserCompat.MediaItem>): Boolean {
        if (!isAnonymousFrameworkBrowser(browser)) return false
        val item = mediaId?.let(BrowserSources::item) ?: return false
        result.sendResult(legacyItem(item))
        return true
    }

    private fun isAnonymousFrameworkBrowser(browser: RemoteUserInfo): Boolean =
        Build.VERSION.SDK_INT < 28 && browser.packageName == RemoteUserInfo.LEGACY_CONTROLLER &&
            browser.pid == RemoteUserInfo.UNKNOWN_PID && browser.uid == RemoteUserInfo.UNKNOWN_UID

    private fun legacyItem(item: MediaItem): MediaBrowserCompat.MediaItem {
        val metadata = item.mediaMetadata
        val description = MediaDescriptionCompat.Builder().setMediaId(item.mediaId)
            .setTitle(metadata.title).setSubtitle(metadata.subtitle).build()
        val flags = if (metadata.isBrowsable == true) MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
            else MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        return MediaBrowserCompat.MediaItem(description, flags)
    }
}
