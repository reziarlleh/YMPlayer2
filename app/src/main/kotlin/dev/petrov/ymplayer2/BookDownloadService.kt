package dev.petrov.ymplayer2

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.petrov.ymplayer2.core.BookDownloadsState
import dev.petrov.ymplayer2.localization.*
import kotlinx.coroutines.*

/** Independent of music playback and music sync. Never holds a wake lock while waiting for Wi-Fi. */
class BookDownloadService : Service() {
    private val downloads get() = (application as PlayerApplication).bookDownloads
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:BookDownloads")
            .apply { setReferenceCounted(false) }
    }
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PAUSE) {
            downloads.state.value.owner?.let(downloads::pause)
            finish()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, tr(Msg.books_title), NotificationManager.IMPORTANCE_LOW))
        val notification = notification(downloads.state.value)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, notification)
        if (watching?.isActive == true) return START_NOT_STICKY
        watching = scope.launch {
            downloads.state.collect { state ->
                if ((state.active == null || state.cachingCurrent) && !state.folder.moving) {
                    finish()
                    cancel()
                } else {
                    if (!wakeLock.isHeld) wakeLock.acquire(6 * 60 * 60 * 1000L)
                    if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                        manager.notify(ID, notification(state))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        downloads.state.value.owner?.let(downloads::pause)
        finish()
    }

    private fun finish() {
        if (wakeLock.isHeld) wakeLock.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private fun notification(state: BookDownloadsState): Notification {
        val open = PendingIntent.getActivity(this, 41, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 42, Intent(this, BookDownloadService::class.java).setAction(PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val moving = state.folder.moving
        val done = if (moving) state.folder.moved else state.done
        val count = if (moving) state.folder.count else state.total
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(state.pending.firstOrNull { it.id == state.active }?.title ?: tr(Msg.books_title))
            .setContentText(tr(if (moving) Msg.books_moving else Msg.books_downloading, done, count))
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
            .setCategory(Notification.CATEGORY_PROGRESS).setProgress(count, done, count == 0)
            .addAction(0, tr(if (moving) Msg.msg_8fbe9b75cbdf else Msg.msg_65530fd463ea), pause).build()
    }

    companion object {
        private const val CHANNEL = "book-downloads"
        private const val ID = 207
        private const val PAUSE = "dev.petrov.ymplayer2.PAUSE_BOOK_DOWNLOADS"
    }
}
