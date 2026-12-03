package dev.petrov.ymplayer2

import android.content.ComponentName
import android.content.Intent
import android.media.browse.MediaBrowser as PlatformBrowser
import android.media.session.MediaController as PlatformController
import android.os.Bundle
import android.net.Uri
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.petrov.ymplayer2.playback.AudioService
import dev.petrov.ymplayer2.core.Source
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SystemBrowserTest {
    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test fun tvCardHasExplicitOpenAndStopIntents() {
        val app = context.applicationContext as PlayerApplication
        context.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { app.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        val screen = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        try {
            awaitState { app.playback.state.value.connected && app.library.testTracks.isNotEmpty() }
            main { app.playback.playQueue(listOf(app.library.testTracks.first().id)) }
            awaitState { app.playback.state.value.playing && notifications.activeNotifications.any { it.id == 1001 } }
            val card = notifications.activeNotifications.first { it.id == 1001 }.notification
            val tv = androidx.core.app.NotificationCompat.TvExtender(card)
            assertTrue("The notification must be available on Android TV", tv.isAvailableOnTv)
            assertNotNull("TV Open must have its own activity PendingIntent", tv.contentIntent)
            assertNotNull("TV Stop must have its own media PendingIntent", tv.deleteIntent)
            assertTrue(tv.contentIntent!!.isActivity)
        } finally {
            main { app.playback.stop() }; screen.close()
            runBlocking { app.library.forgetFolder(TestMusicProvider.tree.toString()) }
        }
    }
    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test fun tvDismissalStopsRadioAndDoesNotRestartItsRetryOrOnAirPolling() {
        val app = context.applicationContext as PlayerApplication
        context.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        // Radio is started by the user in the foreground. API35 audio-focus rules
        // reject a fresh start from a headless, idle service; that isn't TV dismissal.
        val screen = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        val browser = MediaBrowser.Builder(context, SessionToken(context, service)).buildAsync().get(20, TimeUnit.SECONDS)
        val field = dev.petrov.ymplayer2.playback.AndroidRadio::class.java.getDeclaredField("api").apply { isAccessible = true }
        val api = field.get(app.radio) as dev.petrov.ymplayer2.core.RadioApi
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val station = dev.petrov.ymplayer2.core.RadioStation("system-stop-fixture", "Radio fixture")
        val audio = android.provider.DocumentsContract.buildDocumentUriUsingTree(TestMusicProvider.tree, "one.wav").toString()
        val fixture = object : dev.petrov.ymplayer2.core.RadioApi by api {
            override suspend fun stream(station: dev.petrov.ymplayer2.core.RadioStation, region: String?) = dev.petrov.ymplayer2.core.RadioStream(station, "fixture", audio)
            override suspend fun onAir(stationSlug: String, streamSlug: String): dev.petrov.ymplayer2.core.RadioOnAir {
                calls.incrementAndGet(); return dev.petrov.ymplayer2.core.RadioOnAir("On air", "Fixture", 1000)
            }
        }
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        try {
            awaitState { app.playback.state.value.connected }
            main { field.set(app.radio, fixture); app.radio.switchProfile("owner"); app.radio.play(station) }
            awaitState { app.radio.state.value.playing && notifications.activeNotifications.any { it.notification.deleteIntent != null } }
            val card = notifications.activeNotifications.first { it.notification.deleteIntent != null }
            val tvStop = androidx.core.app.NotificationCompat.TvExtender(card.notification).deleteIntent
            assertNotNull("Radio Stop must be exposed to the TV panel", tvStop)
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            tvStop!!.send()
            awaitState { !app.radio.state.value.playing && !app.radio.state.value.buffering && !app.radio.state.value.reconnecting && notifications.activeNotifications.none { it.id == card.id } }
            val stoppedCalls = calls.get(); Thread.sleep(6100) // Radio polling clamps its period to at least 5 seconds.
            assertEquals(stoppedCalls, calls.get())
            assertFalse(app.radio.state.value.playing)
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            main { app.radio.play(station) }; awaitState { app.radio.state.value.playing }
            main { browser.stop() }; awaitState { !app.radio.state.value.playing && notifications.activeNotifications.none { it.id == card.id } }
        } finally { main { app.radio.release(); field.set(app.radio, api); browser.release() }; screen.close() }
    }
    @Test fun notificationDismissalStopsPlaybackRemovesCardAndAllowsNextPlay() {
        val app = context.applicationContext as PlayerApplication
        context.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { app.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        val screen = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        val browser = MediaBrowser.Builder(context, SessionToken(context, service)).buildAsync().get(20, TimeUnit.SECONDS)
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        try {
            awaitState { app.playback.state.value.connected && app.library.testTracks.isNotEmpty() }
            val id = app.library.testTracks.first().id
            main { app.playback.playQueue(listOf(id)) }
            awaitState { app.playback.state.value.playing && notifications.activeNotifications.any { it.notification.deleteIntent != null } }
            val card = notifications.activeNotifications.first { it.notification.deleteIntent != null }
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED) // TV Home, with music still playing.
            card.notification.deleteIntent.send()
            awaitState { !app.playback.state.value.playing && notifications.activeNotifications.none { it.id == card.id } }
            screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            main { app.playback.playQueue(listOf(id)) }
            awaitState { app.playback.state.value.playing && notifications.activeNotifications.any { it.id == card.id } }
            main { browser.stop() }
            awaitState { !app.playback.state.value.playing && notifications.activeNotifications.none { it.id == card.id } }
        } finally { main { app.playback.stop(); browser.release() }; screen.close(); runBlocking { app.library.forgetFolder(TestMusicProvider.tree.toString()) } }
    }
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    @Test fun backgroundServiceSwitchesStationsFromSystemMediaButtons() {
        val app = context.applicationContext as PlayerApplication
        context.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        val screen = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        val browser = MediaBrowser.Builder(context, SessionToken(context, service)).buildAsync().get(20, TimeUnit.SECONDS)
        val field = dev.petrov.ymplayer2.playback.AndroidRadio::class.java.getDeclaredField("api").apply { isAccessible = true }
        val original = field.get(app.radio)
        val audio = android.provider.DocumentsContract.buildDocumentUriUsingTree(TestMusicProvider.tree, "one.wav").toString()
        val fixture = RadioFixtureApi { audio }
        val stations = listOf(fixture.one, fixture.two)
        val lineup = dev.petrov.ymplayer2.core.RadioLineup(dev.petrov.ymplayer2.core.RadioListSource(
            dev.petrov.ymplayer2.core.RadioListKind.ALL), stations, 0, null)
        try {
            awaitState { app.playback.state.value.connected }
            main { field.set(app.radio, fixture); app.radio.play(stations.first(), lineup = lineup) }
            awaitState { app.radio.state.value.playing }
            val notifications = context.getSystemService(android.app.NotificationManager::class.java)
            fun token() = notifications.activeNotifications.firstNotNullOfOrNull {
                androidx.core.os.BundleCompat.getParcelable(it.notification.extras, android.app.Notification.EXTRA_MEDIA_SESSION, android.media.session.MediaSession.Token::class.java)
            }
            awaitState { token() != null }
            val controller = main { PlatformController(context, requireNotNull(token())) }
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            fun key(code: Int) { main {
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            } }
            val response = kotlinx.coroutines.CompletableDeferred<Unit>()
            main { fixture.gate = response }
            key(KeyEvent.KEYCODE_MEDIA_NEXT)
            awaitState { app.radio.state.value.buffering && app.radio.state.value.station?.slug == fixture.two.slug }
            Thread.sleep(2_500)
            main { response.complete(Unit); fixture.gate = null }
            awaitState { app.radio.state.value.playing && app.radio.state.value.station?.slug == fixture.two.slug }
            key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            awaitState { app.radio.state.value.playing && app.radio.state.value.station?.slug == fixture.one.slug }
            main { browser.stop() }
            awaitState { !app.radio.state.value.playing }
        } finally {
            main { app.radio.release(); field.set(app.radio, original); browser.release() }
            screen.close()
        }
    }
    private val context get() = instrumentation.targetContext
    private val service get() = ComponentName(context, AudioService::class.java)
    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }
    private fun awaitState(block: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!block() && System.currentTimeMillis() < until) Thread.sleep(50)
        assertTrue("Expected player state was not reached", block())
    }
    private fun sendButton(code: Int) {
        val button = Intent(Intent.ACTION_MEDIA_BUTTON).setClassName(context,
            "androidx.media3.session.MediaButtonReceiver")
        context.sendBroadcast(button.putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code)))
        context.sendBroadcast(button.putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_UP, code)))
    }

    @Test fun media3BrowserPublishesOnlyLegacySourcesAndRejectsInjectedMedia() {
        val browser = MediaBrowser.Builder(context, SessionToken(context, service)).buildAsync().get(20, TimeUnit.SECONDS)
        try {
            val root = main { browser.getLibraryRoot(null) }.get(20, TimeUnit.SECONDS).value!!
            assertEquals("ymp_root", root.mediaId)
            assertTrue(root.mediaMetadata.isBrowsable == true)
            val children = main { browser.getChildren(root.mediaId, 0, 10, null) }.get(20, TimeUnit.SECONDS).value!!
            assertEquals(listOf("ymp_my_wave", "ymp_liked_cache"), children.map { it.mediaId })
            assertTrue(children.all { it.mediaMetadata.isPlayable == true && it.localConfiguration == null })
            assertEquals(listOf("ymp_liked_cache"), main { browser.getChildren(root.mediaId, 1, 1, null) }
                .get(20, TimeUnit.SECONDS).value!!.map { it.mediaId })
            assertTrue(main { browser.getChildren(root.mediaId, Int.MAX_VALUE, Int.MAX_VALUE, null) }
                .get(20, TimeUnit.SECONDS).value!!.isEmpty())
            assertEquals("ymp_liked_cache", main { browser.getItem("ymp_liked_cache") }.get(20, TimeUnit.SECONDS).value?.mediaId)
            assertNull(main { browser.getItem("file:///private") }.get(20, TimeUnit.SECONDS).value)

            val before = main { browser.mediaItemCount }
            instrumentation.runOnMainSync {
                browser.setMediaItem(MediaItem.Builder().setMediaId("not-a-source")
                    .setUri("file:///private").build())
            }
            instrumentation.waitForIdleSync()
            assertEquals(before, main { browser.mediaItemCount })
        } finally {
            instrumentation.runOnMainSync { browser.release() }
        }
    }

    @Test fun platformBrowserCanBrowseSameRootWithoutStartingPlayback() {
        val connected = CountDownLatch(1)
        val childrenReady = CountDownLatch(1)
        var rootId: String? = null
        var loadedChildren: List<PlatformBrowser.MediaItem>? = null
        lateinit var browser: PlatformBrowser
        browser = main { PlatformBrowser(context, service, object : PlatformBrowser.ConnectionCallback() {
            override fun onConnected() {
                rootId = browser.root
                browser.subscribe(browser.root ?: "", object : PlatformBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<PlatformBrowser.MediaItem>) {
                        loadedChildren = children
                        childrenReady.countDown()
                    }
                })
                connected.countDown()
            }
            override fun onConnectionFailed() { connected.countDown() }
        }, Bundle.EMPTY) }
        try {
            instrumentation.runOnMainSync { browser.connect() }
            assertTrue("Platform browser could not connect", connected.await(20, TimeUnit.SECONDS))
            assertEquals("ymp_root", rootId)
            assertTrue("Platform browser did not receive children", childrenReady.await(20, TimeUnit.SECONDS))
            assertEquals(listOf("ymp_my_wave", "ymp_liked_cache"), loadedChildren?.map { it.mediaId })
            assertTrue(loadedChildren.orEmpty().all { it.isPlayable && it.description.mediaUri == null })
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                val ready = CountDownLatch(1)
                val pageIds = AtomicReference<List<String?>>()
                val options = Bundle().apply {
                    putInt(PlatformBrowser.EXTRA_PAGE, 1)
                    putInt(PlatformBrowser.EXTRA_PAGE_SIZE, 1)
                }
                main { browser.subscribe(requireNotNull(rootId), options, object : PlatformBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<PlatformBrowser.MediaItem>, options: Bundle) {
                        pageIds.set(children.map { it.mediaId })
                        ready.countDown()
                    }
                }) }
                assertTrue("Platform browser did not receive the requested page", ready.await(20, TimeUnit.SECONDS))
                assertEquals(listOf("ymp_liked_cache"), pageIds.get())
            }

            fun item(id: String): PlatformBrowser.MediaItem? {
                val ready = CountDownLatch(1)
                val value = AtomicReference<PlatformBrowser.MediaItem?>()
                main { browser.getItem(id, object : PlatformBrowser.ItemCallback() {
                    override fun onItemLoaded(item: PlatformBrowser.MediaItem?) {
                        value.set(item)
                        ready.countDown()
                    }
                    override fun onError(itemId: String) { ready.countDown() }
                }) }
                assertTrue("Platform browser did not respond to getItem($id)", ready.await(20, TimeUnit.SECONDS))
                return value.get()
            }
            assertEquals("ymp_liked_cache", item("ymp_liked_cache")?.mediaId)
            assertNull(item("file:///private"))
            assertFalse((context.applicationContext as PlayerApplication).playback.state.value.playing)
        } finally {
            instrumentation.runOnMainSync { browser.disconnect() }
        }
    }

    @Test fun selectedEmptyLikedCacheDoesNotResumeThePreviousLocalQueue() {
        val app = context.applicationContext as PlayerApplication
        context.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { app.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        val browser = MediaBrowser.Builder(context, SessionToken(context, service)).buildAsync().get(20, TimeUnit.SECONDS)
        try {
            awaitState { app.playback.state.value.connected && app.library.testTracks.isNotEmpty() }
            assertTrue("Fixture expects no signed-in offline cache", app.offline.state.value.tracks.isEmpty())
            val id = app.library.testTracks.first().id
            main { app.playback.playQueue(listOf(id)) }
            awaitState { app.playback.state.value.current?.id == id && app.playback.state.value.playing }
            main { browser.pause() }
            awaitState { !app.playback.state.value.playing }

            main { browser.setMediaItem(MediaItem.Builder().setMediaId("ymp_liked_cache").build()) }
            main { browser.play() }
            Thread.sleep(800)
            assertFalse("An empty cache must not resume the old queue", app.playback.state.value.playing)
            // Since build98 an explicit Offline selection immediately replaces the old queue,
            // including an empty cache. Keep the stronger no-fallback/source assertions.
            assertEquals(dev.petrov.ymplayer2.core.PlaybackSource.OFFLINE, app.playback.state.value.origin.source)
            assertNull(app.playback.state.value.current)
            assertTrue(app.playback.state.value.queue.isEmpty())

            val connected = CountDownLatch(1)
            val legacy = main { PlatformBrowser(context, service, object : PlatformBrowser.ConnectionCallback() {
                override fun onConnected() { connected.countDown() }
                override fun onConnectionFailed() { connected.countDown() }
            }, Bundle.EMPTY) }
            try {
                main { legacy.connect() }
                assertTrue(connected.await(20, TimeUnit.SECONDS))
                assertTrue(legacy.isConnected)
                main { PlatformController(context, legacy.sessionToken).transportControls.playFromMediaId("ymp_liked_cache", null) }
                Thread.sleep(800)
                assertFalse("Legacy playFromMediaId must use the empty cache, not the old queue", app.playback.state.value.playing)
                assertEquals(dev.petrov.ymplayer2.core.PlaybackSource.OFFLINE, app.playback.state.value.origin.source)
                assertNull(app.playback.state.value.current)
            } finally {
                main { legacy.disconnect() }
            }
        } finally {
            main { app.playback.stop(); browser.release() }
            runBlocking { app.library.forgetFolder(TestMusicProvider.tree.toString()) }
        }
    }

    @Test fun mediaButtonRestartsStoppedServiceAndResumesSavedLocalTrack() {
        val app = context.applicationContext as PlayerApplication
        context.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { app.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        val screen = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        try {
            main { app.playback.connect() }
            awaitState { app.playback.state.value.connected && app.library.testTracks.size >= 2 }
            val tracks = app.library.testTracks.take(2).map { it.id }
            val track = tracks.first()
            main { app.playback.playQueue(tracks) }
            awaitState { app.playback.state.value.current?.id == track && app.playback.state.value.playing }
            main { app.playback.seek(7); app.playback.toggle() }
            awaitState { !app.playback.state.value.playing && app.playback.state.value.positionSeconds >= 7 }
            screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            val engine = dev.petrov.ymplayer2.playback.AndroidPlayback::class.java.getDeclaredField("engine").apply { isAccessible = true }
            val previous = main { engine.get(app.playback) }
            assertNotNull(previous)
            assertTrue(context.stopService(Intent(context, AudioService::class.java)))
            // A replacement can attach between polls; compare actual engine identities.
            awaitState { main { engine.get(app.playback) } !== previous }

            sendButton(KeyEvent.KEYCODE_MEDIA_PLAY)
            try {
                awaitState { app.playback.state.value.connected && app.playback.state.value.playing &&
                    app.playback.state.value.current?.id == track && app.playback.state.value.positionSeconds >= 7 }
            } catch (error: AssertionError) {
                throw AssertionError("Resume button state: ${app.playback.state.value}; expected=$track", error)
            }
            val connected = CountDownLatch(1)
            val browser = main { PlatformBrowser(context, service, object : PlatformBrowser.ConnectionCallback() {
                override fun onConnected() { connected.countDown() }
                override fun onConnectionFailed() { connected.countDown() }
            }, Bundle.EMPTY) }
            try {
                main { browser.connect() }
                assertTrue(connected.await(20, TimeUnit.SECONDS))
                assertTrue(browser.isConnected)
                val controller = main { PlatformController(context, browser.sessionToken) }
                fun activeButton(code: Int) = main {
                    controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
                activeButton(KeyEvent.KEYCODE_MEDIA_PAUSE)
                awaitState { !app.playback.state.value.playing }
                activeButton(KeyEvent.KEYCODE_MEDIA_PLAY)
                awaitState { app.playback.state.value.playing }
                activeButton(KeyEvent.KEYCODE_MEDIA_NEXT)
                awaitState { app.playback.state.value.current?.id == tracks[1] && app.playback.state.value.playing }
            } finally {
                main { browser.disconnect() }
            }
        } finally {
            main { app.playback.stop() }
            screen.close()
            runBlocking { app.library.forgetFolder(TestMusicProvider.tree.toString()) }
        }
    }
}
