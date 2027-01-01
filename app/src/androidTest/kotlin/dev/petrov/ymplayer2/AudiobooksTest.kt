package dev.petrov.ymplayer2

import android.view.KeyEvent
import dev.petrov.ymplayer2.playback.handleScreenKey
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import androidx.media3.session.MediaSession
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.localization.AppLanguages
import dev.petrov.ymplayer2.yandex.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AudiobooksTest {
    @get:Rule val compose = createAndroidComposeRule<OnlineTestActivity>()
    private val fixture get() = compose.activity.harness
    private val player get() = fixture.player
    private val owner = BookOwner("owner", "1")
    private fun waitFor(test: () -> Boolean) = compose.waitUntil(30_000, test)
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun visible(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun marks(key: BookOwner = owner) = runBlocking { player.bookmarks(key).first() }
    private fun click(tag: String) { node(tag).performClick() }
    private fun showChapter(index: Int) {
        node("book_contents").performScrollToNode(hasTestTag("book_chapter_$index"))
        node("book_chapter_$index").assertIsDisplayed()
    }
    @Before fun prepare() {
        waitFor { fixture.library.state.value.ready && player.state.value.connected }
        compose.runOnIdle {
            player.stop()
            player.switchProfile("owner")
            player.clearQueue()
        }
        runBlocking { fixture.library.state.value.roots.forEach { fixture.library.forgetFolder(it.uri) } }
        compose.activity.contentResolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), "fixtures", null, null)
        runBlocking { fixture.library.addFolder(TestMusicProvider.tree.toString(), Source.LOCAL) }
        waitFor { fixture.library.testTracks.size == 2 && fixture.online.state.value.signedIn }
    }
    @After fun stop() { compose.runOnIdle { player.stop() } }

    @Test fun bookMp3DialogAndLocalFilesUseEditionOrderWithoutChangingMusicOrShelf() {
        val exporter = fixture.audioExporter
        val old = exporter.state.value
        val folder = File(compose.activity.cacheDir, "book-mp3-" + java.util.UUID.randomUUID())
        assertTrue(folder.mkdir())
        val book = fixture.books.first.copy(title = "Мария Иванова. «Путешествие по островам»", credits = "Иван Смирнов")
        try {
            compose.runOnIdle {
                AppLanguages.select("ru")
                fixture.books.source = object : AudiobookApi {
                    override suspend fun books(owner: BookOwner, query: String, page: Int) = AudiobookPage(listOf(book))
                    override suspend fun chapters(owner: BookOwner, id: String) = fixture.books.details(book)
                }
                exporter.template("{bad}")
            }
            click("nav_books")
            waitFor { visible("book_71") }
            click("book_71")
            waitFor { visible("book_export_mp3") }
            node("book_export_mp3").performScrollTo().assertIsEnabled()
            capture("mp3-action")
            compose.runOnIdle { AppLanguages.select("en") }
            capture("mp3-action-en")
            compose.runOnIdle { AppLanguages.select("ru") }
            click("book_export_mp3")
            node("export_template").assertDoesNotExist()
            node("export_template_help").assertDoesNotExist()
            node("export_name_preview").assertTextEquals("Мария Иванова / Путешествие по островам / 01. Часть 1.mp3")
            node("export_choose_folder").assertIsEnabled()
            click("export_quality_128")
            InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(250, 5_000)
            capture("mp3")
            compose.runOnIdle { AppLanguages.select("en") }
            waitFor { compose.onAllNodesWithText("Export MP3").fetchSemanticsNodes().isNotEmpty() }
            // The export dialog has its own window, drawn after the activity.
            InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(250, 5_000)
            capture("mp3-en")
            compose.runOnIdle { AppLanguages.select("ru"); exporter.start(Uri.fromFile(folder).toString()) }
            compose.waitUntil(120_000) { !exporter.state.value.running }
            assertEquals(exporter.state.value.toString(), 3, exporter.state.value.completed)
            val work = File(folder, "Мария Иванова/Путешествие по островам")
            assertEquals(listOf("01. Часть 1.mp3", "02. Часть 2.mp3", "03. Часть 3.mp3"), work.list()?.sorted())
            assertEquals("{bad}", exporter.state.value.template)
            assertTrue(fixture.books.favorites.isEmpty() && fixture.books.sent.isEmpty() && fixture.books.reported.isEmpty())
            assertFalse(player.state.value.playing)
        } finally {
            compose.runOnIdle { exporter.cancel(); AppLanguages.select("ru") }
            waitFor { !exporter.state.value.running }
            compose.runOnIdle { exporter.dismiss(); exporter.template(old.template); exporter.quality(old.quality) }
            folder.deleteRecursively()
        }
    }

    @Test fun separateSearchBackRotationClearAndEmptyResults() {
        click("nav_search")
        node("books_search").assertDoesNotExist()
        click("source_yandex")
        node("online_query").performTextReplacement("music")
        node("online_query").performImeAction()
        waitFor { compose.activity.search.state.value.request.query == "music" }
        assertTrue(fixture.books.requests.isEmpty())
        // Short screens hide the bottom navigation until the IME has closed.
        waitFor { visible("nav_books") }
        click("nav_books")
        waitFor { visible("book_71") }
        node("online_query").assertDoesNotExist()
        node("books_search").performTextReplacement("маяка")
        node("books_search").performImeAction()
        waitFor { visible("book_72") && !visible("book_71") }
        click("book_72")
        waitFor { visible("book_play") }
        compose.activityRule.scenario.recreate()
        node("book_title").assertTextEquals(fixture.books.second.title)
        click("navigate_up")
        node("books_search").assertTextContains("маяка")
        click("nav_search")
        node("online_query").assertTextContains("music")
        node("books_search").assertDoesNotExist()
        click("nav_books")
        node("books_search").assertTextContains("маяка")
        node("books_search").performTextReplacement("Ничего")
        node("books_search").performImeAction()
        waitFor { visible("books_empty") }
        click("books_clear")
        waitFor { visible("book_71") && visible("book_72") }
        assertEquals("music", compose.activity.search.state.value.request.query)
        assertTrue(fixture.online.tracksForPlayback("owner").none { it.albumId in setOf("71", "72") })
    }

    @Test fun retryWithoutLosingQueryOrOpeningMusic() {
        compose.runOnIdle { fixture.books.fail = MusicFailure.NETWORK }
        click("nav_books")
        waitFor { visible("books_retry") }
        compose.runOnIdle { fixture.books.fail = null }
        click("books_retry")
        waitFor { visible("book_71") }
        compose.runOnIdle { fixture.books.fail = MusicFailure.ACCESS }
        click("book_71")
        waitFor { visible("books_retry") }
        node("book_play").assertDoesNotExist()
        compose.runOnIdle { fixture.books.fail = null }
        click("books_retry")
        waitFor { visible("book_play") }
        assertTrue(fixture.resolved.isEmpty())
        assertNull(player.state.value.current)
    }

    @Test fun selectedChapterPlaysInOrderAndResumesIndependentlyAfterMusicAndRestart() {
        compose.runOnIdle { player.setShuffle(true) }
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        showChapter(1)
        click("book_chapter_1")
        waitFor { player.state.value.current?.id == "yandex:12:71" && player.state.value.positionSeconds > 0 }
        node("nav_books").assertIsSelected()
        waitFor { visible("book_slider") }
        node("book_slider").assertIsDisplayed()
        node("mini_open").assertDoesNotExist()
        node("lyrics_toggle").assertDoesNotExist()
        node("book_seek_-15").assertExists()
        node("shuffle_mode").assertDoesNotExist()
        node("repeat_mode").assertDoesNotExist()
        click("nav_search")
        waitFor { visible("mini_open") }
        click("mini_open")
        waitFor { visible("book_seek_-15") }
        node("nav_books").assertIsSelected()
        assertFalse(player.state.value.shuffle)
        assertEquals(RepeatMode.OFF, player.state.value.repeatMode)
        assertFalse(player.state.value.continueWave)
        assertEquals(listOf("yandex:11:71","yandex:12:71","yandex:13:71"),
            runBlocking { player.queuePage(0).items.map { it.id } })
        compose.runOnIdle { player.seek(20) }
        click("book_seek_-15")
        waitFor { player.state.value.positionSeconds in 5..9 }
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing }
        val position = player.state.value.positionSeconds
        assertEquals(position, marks().single().seconds)
        assertEquals(2, marks().single().chapterNumber)
        compose.runOnIdle { player.playBook(owner, fixture.books.details(fixture.books.second).start()!!) }
        waitFor { player.state.value.current?.id == "yandex:21:72" && player.state.value.positionSeconds > 0 }
        compose.runOnIdle { player.seek(13); player.stop() }
        waitFor { !player.state.value.playing }
        assertEquals(2, marks().size)
        assertEquals(13, marks().first { it.book.id == "72" }.seconds)
        assertTrue(marks(BookOwner("owner", "2")).isEmpty())
        assertTrue(marks(BookOwner("road", "1")).isEmpty())
        compose.runOnIdle { player.playCatalogTracks(listOf(fixture.onlineTrack(1)), null, PlaybackOrigin(PlaybackSource.LIST)) }
        waitFor { player.state.value.current?.albumId == "7" && player.state.value.playing }
        assertTrue(player.state.value.shuffle)
        compose.runOnIdle { player.toggle(); fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.albumId == "7" }
        click("nav_books")
        if (visible("book_contents")) click("navigate_up")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_progress") }
        click("book_play")
        waitFor { player.state.value.current?.id == "yandex:12:71" && player.state.value.playing }
        assertTrue(player.state.value.positionSeconds >= position)
        compose.runOnIdle { player.toggle() }
        val restored = player.state.value.positionSeconds
        compose.runOnIdle { fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.id == "yandex:12:71" }
        assertEquals(BookOrigin("71", "1"), player.state.value.origin.book)
        assertFalse(player.state.value.playing)
        assertEquals(restored, player.state.value.positionSeconds)
        compose.runOnIdle { player.switchProfile("road") }
        waitFor { player.state.value.profileId == "road" && fixture.auth.state.value.bookOwner()?.accountId == "2" }
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        node("book_progress").assertDoesNotExist()
        assertTrue(marks(BookOwner("road", "2")).isEmpty())
    }

    @Test fun accountBookReplacesPausedEditionAndRecentChapterIsNotALike() {
        val books = fixture.books
        val first = books.details(books.first)
        val other = books.details(books.second)
        compose.runOnIdle {
            AppLanguages.select("ru")
            books.continuation = BookContinuation(books.second, "21")
            player.playBook(owner, other.start()!!)
        }
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing && books.reported.lastOrNull()?.play?.paused == true }
        val before = books.reported.size
        compose.runOnIdle {
            books.favorites[owner] = mutableSetOf("72")
            books.continuation = BookContinuation(books.first, "12")
            books.recent = listOf(RecentBook(books.first, first.chapters[1].id, "${books.first.title}. Часть 2", 30))
            books.remote[owner] = mutableMapOf("12" to BookChapterPoint("12", 9, 30, false, 100),
                "21" to BookChapterPoint("21", 17, 30, false, 200))
        }
        click("nav_books")
        waitFor { visible("books_continue") && player.state.value.current?.id == "yandex:12:71" &&
            player.state.value.positionSeconds == 9 }
        node("book_71").assert(hasAnyAncestor(hasTestTag("books_continue")))
        assertFalse(player.state.value.playing)
        capture("resume")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("resume-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        click("books_shelf_tab")
        waitFor { visible("recent_yandex:12:71") && visible("book_72") }
        node("book_71").assertDoesNotExist()
        capture("shelf")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("shelf-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        assertEquals(before, books.reported.size)
        click("recent_yandex:12:71_play")
        waitFor { player.state.value.playing && player.state.value.current?.id == "yandex:12:71" &&
            player.state.value.positionSeconds >= 9 }
        waitFor { books.reported.lastOrNull()?.id == "12" }
        assertEquals(setOf("72"), books.favorites[owner])
        compose.runOnIdle { player.toggle() }
        click("books_catalog_tab")
        waitFor { visible("book_71_play") && !player.state.value.playing }
        compose.runOnIdle { books.continuation = BookContinuation(books.second, "21") }
        click("book_71_play")
        waitFor { player.state.value.playing && player.state.value.current?.id == "yandex:21:72" &&
            player.state.value.positionSeconds >= 17 }
    }

    @Test fun twoLocalPositionsDoNotAddASecondCardOrReplaceAnEmptyAccountResult() {
        compose.runOnIdle {
            AppLanguages.select("ru")
            val books = fixture.books
            val extra = books.details(books.third)
            books.remote[owner] = mutableMapOf("12" to BookChapterPoint("12", 9, 30, false,
                System.currentTimeMillis() - 5000))
            books.continuation = BookContinuation(books.first, "12")
            player.bookListening.heard(owner, extra.book, extra.chapters.first(), 1, 14, false, false, false)
        }
        click("nav_books")
        waitFor { visible("books_continue") && marks().size == 2 && visible("book_72") }
        val inContinue = hasAnyAncestor(hasTestTag("books_continue"))
        node("book_71").assert(inContinue)
        node("book_73").assertDoesNotExist()
        capture("continue")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("continue-en")
        compose.runOnIdle {
            AppLanguages.select("ru")
            fixture.books.continuation = BookContinuation(fixture.books.third, "31")
            player.bookListening.refresh(owner)
        }
        waitFor { visible("book_73") }
        node("book_73").assert(inContinue)
        node("book_71").assert(!inContinue)
        compose.runOnIdle {
            fixture.books.continuation = null
            player.bookListening.refresh(owner)
        }
        waitFor { !visible("books_continue") }
        node("book_73").assertDoesNotExist()
        compose.onNodeWithText("Продолжить слушать").assertDoesNotExist()
        assertEquals(2, marks().size)
        click("book_71")
        waitFor { visible("book_progress") }
        assertEquals(9, marks().single { it.book.id == "71" }.seconds)
    }

    @Test fun resumeFromServerManualMarksAndRewindFromAnotherDevice() {
        val now = System.currentTimeMillis() - 10_000
        compose.runOnIdle {
            AppLanguages.select("ru")
            fixture.books.continuation = BookContinuation(fixture.books.first, "13")
            fixture.books.remote[owner] = mutableMapOf(
                "11" to BookChapterPoint("11", 30, 30, true, now - 2),
                "12" to BookChapterPoint("12", 30, 30, true, now - 1),
                "13" to BookChapterPoint("13", 12, 30, false, now))
        }
        click("nav_books")
        waitFor { marks().singleOrNull()?.seconds == 12 && visible("book_71") }
        click("book_71")
        waitFor { visible("book_progress") }
        showChapter(2)
        node("book_chapter_2").assertTextContains("Осталось", substring = true)
        node("book_chapter_1").assertTextContains("Прослушано")
        capture("progress")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("progress-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        click("book_more_1")
        node("book_mark_1").assertTextContains("Отметить как непрослушанную").performClick()
        waitFor { fixture.books.sent.lastOrNull()?.pending == ChapterEdit.UNFINISHED }
        click("book_more_1")
        node("book_mark_1").assertTextContains("Отметить как прослушанную").performClick()
        waitFor { fixture.books.sent.lastOrNull()?.pending == ChapterEdit.FINISHED }
        assertEquals(12, marks().single().seconds)
        assertTrue(fixture.books.favorites[owner].isNullOrEmpty())
        assertFalse(player.state.value.playing)
        node("book_contents").performScrollToIndex(0)
        click("book_play")
        // playWhenReady also covers buffering. Wait until the clock advances past the restored 12 s.
        waitFor {
            val playback = player.state.value
            playback.current?.id == "yandex:13:71" && playback.playing &&
                !playback.buffering && playback.positionSeconds > 12
        }
        assertTrue(player.state.value.positionSeconds in 13..18)
        compose.runOnIdle { player.seek(20); player.toggle() }
        waitFor { !player.state.value.playing && fixture.books.remote[owner]?.get("13")?.seconds == 20 }
        val scenario = compose.activityRule.scenario
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        scenario.onActivity { activity ->
            activity.harness.books.remote.getValue(owner)["13"] =
                BookChapterPoint("13", 5, 30, false, System.currentTimeMillis())
        }
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor { marks().singleOrNull()?.seconds == 5 }
        assertFalse(player.state.value.playing)
        node("book_contents").performScrollToIndex(0)
        click("book_play")
        waitFor { player.state.value.playing && player.state.value.positionSeconds in 5..10 }
        compose.runOnIdle { player.skip(-1) }
        waitFor { player.state.value.index == 1 && player.state.value.playing }
        assertFalse(fixture.books.remote.getValue(owner).getValue("13").finished)
    }

    @Test fun pausedBookUsesNewAccountChapterBeforePlayAndAfterEngineRestart() {
        val books = fixture.books
        fun site(chapter: String, seconds: Int) {
            books.continuation = BookContinuation(books.first, chapter)
            books.remote.getOrPut(owner) { mutableMapOf() }[chapter] =
                BookChapterPoint(chapter, seconds, 30, false, 1234)
        }
        compose.runOnIdle { site("11", 3) }
        click("nav_books")
        waitFor { visible("books_continue") }
        click("book_71")
        waitFor { visible("book_play") }
        click("book_play")
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 4 }
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing && books.sent.isNotEmpty() }
        val before = books.sent.size
        compose.runOnIdle { site("12", 11) }
        click("book_toggle")
        waitFor { player.state.value.current?.id == "yandex:12:71" && player.state.value.positionSeconds >= 12 }
        assertTrue(books.sent.drop(before).none { it.id == "11" })
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing && books.remote[owner]?.get("12")?.seconds == player.state.value.positionSeconds }
        val sent = books.sent.size
        compose.runOnIdle { site("13", 6); fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.id == "yandex:13:71" }
        assertFalse(player.state.value.playing)
        assertEquals(6, player.state.value.positionSeconds)
        assertEquals(sent, books.sent.size)
        compose.runOnIdle { site("13", 2) }
        node("book_contents").performScrollToIndex(0)
        node("book_play").assertIsDisplayed().performClick()
        waitFor { player.state.value.playing && player.state.value.positionSeconds in 2..4 }
    }

    @Test fun bookNeverReplacesMusicScreenOrMusicQueueAcrossRestart() {
        val ids = fixture.library.testTracks.map { it.id }
        compose.runOnIdle { player.playQueue(ids, ids.last()) }
        waitFor { player.state.value.current?.id == ids.last() && player.state.value.positionSeconds > 0 }
        compose.runOnIdle { player.toggle() }
        val seconds = player.state.value.positionSeconds
        assertTrue(fixture.books.sent.isEmpty())
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        click("book_play")
        waitFor { player.state.value.origin.book != null && player.state.value.positionSeconds > 0 }
        click("nav_player")
        waitFor { visible("player_play") }
        assertTrue(player.state.value.playing)
        node("book_seek_-15").assertDoesNotExist()
        assertEquals(ids.last(), player.musicPlayer.state.value.current?.id)
        assertEquals(seconds, player.musicPlayer.state.value.positionSeconds)
        assertFalse(player.musicPlayer.state.value.playing)
        assertEquals(ids, runBlocking { player.musicPlayer.queuePage(0).items.map(Track::id) })
        compose.runOnIdle { player.toggle(); fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.origin.book != null &&
            player.musicPlayer.state.value.current?.id == ids.last() }
        assertEquals(ids, runBlocking { player.musicPlayer.queuePage(0).items.map(Track::id) })
        val sent = fixture.books.sent.size
        click("player_play")
        waitFor { player.state.value.current?.id == ids.last() && player.state.value.playing }
        assertNull(player.state.value.origin.book)
        assertTrue(player.state.value.positionSeconds >= seconds)
        compose.runOnIdle { player.toggle() }
        assertEquals(sent, fixture.books.sent.size)
    }

    @Test fun backFromPlayingBookReachesBooksAndOnlyTwoRootPressesRequestExit() {
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        click("book_play")
        waitFor { player.state.value.origin.book != null && player.state.value.playing }
        val chapter = player.state.value.current?.id
        fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        back()
        waitFor { visible("books_search") }
        node("nav_books").assertIsSelected()
        node("exit_hint").assertDoesNotExist()
        back()
        node("exit_hint").assertExists()
        node("nav_books").assertIsSelected()
        assertFalse(compose.activity.isFinishing)
        assertEquals(chapter, player.state.value.current?.id)
        assertTrue(player.state.value.playing)
        assertTrue(node("exit_hint").fetchSemanticsNode().boundsInRoot.bottom <=
            node("mini_play").fetchSemanticsNode().boundsInRoot.top)
        capture("back")
        click("settings")
        node("exit_hint").assertDoesNotExist()
        back()
        node("nav_books").assertIsSelected()
        node("exit_hint").assertDoesNotExist()
        compose.runOnIdle { AppLanguages.select("en") }
        click("navigate_up")
        node("exit_hint").assertExists()
        assertFalse(compose.activity.isFinishing)
        capture("back-en")
        compose.runOnIdle { AppLanguages.select("ru") }
    }

    @Test fun returningToBookReopensTheEditionAndReadsNewAccountProgress() {
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        val screen = compose.activityRule.scenario
        screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        screen.onActivity { activity ->
            val model = androidx.lifecycle.ViewModelProvider(activity)[dev.petrov.ymplayer2.shell.ShellModel::class.java]
            requireNotNull(model.bookCatalog).bind(null)
            activity.harness.books.continuation = BookContinuation(activity.harness.books.first, "12")
            activity.harness.books.remote[owner] = mutableMapOf("12" to BookChapterPoint("12", 14, 30, false, 1))
        }
        screen.recreate()
        screen.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor { visible("book_progress") }
        node("nav_books").assertIsSelected()
        assertEquals(14, marks().single().seconds)
        assertTrue(fixture.books.sent.isEmpty())
        assertFalse(player.state.value.playing)
    }

    private fun catalogKey(code: Int, screen: MutableStateFlow<BookCatalogState>? = null) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            assertTrue(player.handleScreenKey(KeyEvent(action, code), books = true, screen = screen))
    }

    @Test fun coldRestoreAndHardwarePlayFollowTheAccountToAnotherBook() {
        val books = fixture.books
        compose.runOnIdle {
            books.continuation = BookContinuation(books.second, "21")
            player.playBook(owner, books.details(books.second).start()!!)
        }
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing && books.reported.lastOrNull()?.play?.paused == true }
        val sent = books.sent.size
        compose.runOnIdle {
            books.remote[owner]!!["13"] = BookChapterPoint("13", 14, 30, false, 100)
            books.continuation = BookContinuation(books.first, "13")
            fixture.restartEngine()
        }
        waitFor { player.state.value.connected && player.state.value.current?.id == "yandex:13:71" }
        assertFalse(player.state.value.playing)
        assertEquals(14, player.state.value.positionSeconds)
        assertEquals(sent, books.sent.size)
        compose.runOnIdle {
            books.remote[owner]!!["22"] = BookChapterPoint("22", 6, 30, false, 150)
            books.continuation = BookContinuation(books.second, "22")
            catalogKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        waitFor { player.state.value.current?.id == "yandex:22:72" &&
            player.state.value.playing && player.state.value.positionSeconds in 6..10 }
        assertTrue(books.sent.drop(sent).none { it.id == "13" })
    }

    @Test fun singleCatalogPlayWaitsForColdAccountQueueAndLatestChapter() {
        val books = fixture.books
        val account = CompletableDeferred<Unit>()
        val progress = CompletableDeferred<Unit>()
        compose.runOnIdle { player.playBook(owner, books.details(books.first).start()!!) }
        waitFor { player.state.value.playing && player.state.value.positionSeconds > 0 }
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing && books.sent.isNotEmpty() }
        compose.runOnIdle {
            fixture.closeEngineForColdRestore()
            fixture.auth.activate("road")
            fixture.accountReadGate = account
            fixture.auth.activate("owner")
            books.progressGate = progress
            fixture.restartEngine()
            assertEquals(AuthPhase.LOADING, fixture.auth.state.value.phase)
            assertNull(player.bookListening.state.value.owner)
            catalogKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            assertFalse(player.state.value.playing)
            account.complete(Unit)
        }
        waitFor { player.bookListening.state.value.syncing }
        compose.runOnIdle {
            assertFalse(player.state.value.playing)
            books.continuation = BookContinuation(books.first, "13")
            books.remote[owner] = mutableMapOf("13" to BookChapterPoint("13", 9, 30, false, 456))
            progress.complete(Unit)
        }
        waitFor { player.state.value.playing && player.state.value.current?.id == "yandex:13:71" &&
            player.state.value.positionSeconds in 9..13 }
        assertEquals("71", player.state.value.origin.book?.id)
    }

    @Test fun catalogPlayJoinsThePendingContinuationWithoutStartingMusic() {
        val progress = CompletableDeferred<Unit>()
        val books = fixture.books
        compose.runOnIdle {
            books.progressGate = progress
            player.bookListening.refresh(owner)
            assertTrue(player.bookListening.state.value.syncing)
            catalogKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            assertFalse(player.state.value.playing)
            books.continuation = BookContinuation(books.second, "22")
            books.remote[owner] = mutableMapOf("22" to BookChapterPoint("22", 12, 30, false, 123))
            progress.complete(Unit)
        }
        waitFor { player.state.value.playing && player.state.value.current?.id == "yandex:22:72" &&
            player.state.value.positionSeconds in 12..16 }
        assertTrue(fixture.resolved.all { it.second == "yandex:22:72" })
    }

    @Test fun restoringTheChapterListDuringPlayKeepsTheSameRequest() {
        val books = fixture.books
        val progress = CompletableDeferred<Unit>()
        val screen = MutableStateFlow(BookCatalogState())
        compose.runOnIdle {
            books.continuation = BookContinuation(books.first, "12")
            books.remote[owner] = mutableMapOf("12" to BookChapterPoint("12", 8, 30, false, 123))
            books.progressGate = progress
            catalogKey(KeyEvent.KEYCODE_MEDIA_PLAY, screen)
        }
        waitFor { player.bookListening.state.value.syncing }
        compose.runOnIdle {
            screen.value = BookCatalogState(owner, selected = books.first, details = books.details(books.first))
            progress.complete(Unit)
        }
        waitFor { player.state.value.playing && player.state.value.current?.id == "yandex:12:71" &&
            player.state.value.positionSeconds in 8..12 }
    }

    @Test fun playWaitsForTheSelectedContentsWithoutSubstitutingCatalogOrMusic() {
        val books = fixture.books
        val screen = MutableStateFlow(BookCatalogState(owner, selected = books.second, loading = true))
        compose.runOnIdle {
            books.continuation = BookContinuation(books.first, "11")
            catalogKey(KeyEvent.KEYCODE_MEDIA_PLAY, screen)
        }
        compose.runOnIdle {
            assertFalse(player.state.value.playing)
            screen.value = screen.value.copy(loading = false, details = books.details(books.second))
        }
        waitFor { player.state.value.playing && player.state.value.current?.id == "yandex:21:72" }
        assertTrue(fixture.resolved.all { it.second == "yandex:21:72" })
    }

    @Test fun cancelledCatalogPlayCannotStartAfterInitialization() {
        val books = fixture.books
        for (cancel in listOf(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_HEADSETHOOK, null)) {
            val progress = CompletableDeferred<Unit>()
            compose.runOnIdle {
                books.continuation = BookContinuation(books.first, "11")
                books.progressGate = progress
                player.bookListening.refresh(owner)
                catalogKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                if (cancel != null) catalogKey(cancel) else assertTrue(player.cancelPendingBookPlay())
                assertFalse(player.cancelPendingBookPlay())
                progress.complete(Unit)
            }
            waitFor { !player.bookListening.state.value.syncing }
            compose.runOnIdle {
                assertNull(player.state.value.origin.book)
                assertFalse(player.state.value.playing)
                assertTrue(fixture.resolved.isEmpty())
            }
        }
    }

    @Test fun physicalKeysFollowTheVisibleSectionWithoutMixingTheQueues() {
        val ids = fixture.library.testTracks.map { it.id }
        val details = fixture.books.details(fixture.books.first)
        val screen = MutableStateFlow(BookCatalogState(owner, selected = details.book, details = details))
        fun press(code: Int, books: Boolean, consume: Boolean = true) = compose.runOnIdle {
            assertEquals(consume, player.handleScreenKey(KeyEvent(KeyEvent.ACTION_DOWN, code), books, screen))
            assertEquals(consume, player.handleScreenKey(KeyEvent(KeyEvent.ACTION_UP, code), books, screen))
        }
        compose.runOnIdle { player.playQueue(ids, ids.first()) }
        waitFor { player.state.value.current?.id == ids.first() && player.state.value.positionSeconds > 0 }
        press(KeyEvent.KEYCODE_MEDIA_NEXT, books = false, consume = false)
        press(KeyEvent.KEYCODE_MEDIA_PLAY, books = true)
        waitFor { player.state.value.current?.id == details.chapters.first().id && player.state.value.positionSeconds > 0 }
        press(KeyEvent.KEYCODE_MEDIA_NEXT, books = true)
        waitFor { player.state.value.current?.id == details.chapters[1].id && player.state.value.positionSeconds > 0 }
        press(KeyEvent.KEYCODE_MEDIA_PAUSE, books = true)
        waitFor { !player.state.value.playing }
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, books = false)
        waitFor { player.state.value.current?.id == ids.first() && player.state.value.playing }
        assertNull(player.state.value.origin.book)
        assertEquals(ids, runBlocking { player.queuePage(0).items.map(Track::id) })
        press(KeyEvent.KEYCODE_MEDIA_PLAY, books = true)
        waitFor { player.state.value.current?.id == details.chapters[1].id && player.state.value.playing }
    }

    @Test fun missingConnectionAndNoBookFilesForbidLocalResume() {
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        compose.runOnIdle { fixture.internet.available.value = false }
        click("book_play")
        waitFor { visible("books_retry") }
        assertTrue(fixture.resolved.isEmpty())
        assertTrue(fixture.books.sent.isEmpty())
        node("book_play").assertDoesNotExist()
        assertFalse(player.state.value.playing)
        compose.runOnIdle { fixture.internet.available.value = true }
        click("books_retry")
        waitFor { visible("book_play") }
        assertFalse(player.state.value.playing)
    }

    @Test fun naturalTransitionAndFinishRestartFromFirstChapter() {
        val details = fixture.books.details(fixture.books.first)
        compose.runOnIdle { player.playBook(owner, details.start(selected = details.chapters[1].id)!!) }
        waitFor { player.state.value.index == 1 && player.state.value.positionSeconds > 0 }
        compose.runOnIdle { player.seek(28) }
        waitFor { player.state.value.index == 2 && player.state.value.positionSeconds > 0 }
        assertEquals(3, marks().single().chapterNumber)
        assertEquals(true, fixture.books.remote[owner]?.get("12")?.finished)
        assertNull(fixture.books.remote[owner]?.get("11"))
        compose.runOnIdle { player.seek(28) }
        waitFor { !player.state.value.playing && marks().singleOrNull()?.finished == true }
        assertEquals(true, fixture.books.remote[owner]?.get("13")?.finished)
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_progress") }
        click("book_play")
        waitFor { player.state.value.current?.id == "yandex:11:71" && player.state.value.playing }
    }

    @Test fun failedPlaybackDoesNotOverwriteHeardPosition() {
        val details = fixture.books.details(fixture.books.first)
        compose.runOnIdle { player.playBook(owner, details.start()!!) }
        waitFor { player.state.value.positionSeconds > 0 }
        compose.runOnIdle { player.seek(14); player.toggle() }
        val heard = marks().single()
        compose.runOnIdle {
            fixture.streamFailure = MusicFailure.ACCESS
            player.playBook(owner, details.start(selected = details.chapters.last().id)!!)
        }
        waitFor { player.state.value.error != null }
        assertEquals(heard, marks().single())
        compose.runOnIdle { player.playBook(BookOwner("owner", "2"), details.start()!!) }
        assertEquals(details.chapters.last().id, player.state.value.current?.id)
    }

    @Test fun genreFilterAndShelfRemainIndependentOfMusic() {
        click("nav_books")
        waitFor { visible("book_71") }
        click("books_genres_tab")
        click("books_genre_mystery")
        waitFor { visible("book_72") }
        node("book_71").assertDoesNotExist()
        click("navigate_up")
        waitFor { visible("books_genre_mystery") }
        node("books_search").performTextReplacement("а")
        node("books_search").performImeAction()
        waitFor { visible("book_71") && visible("book_72") }
        click("books_filter")
        node("books_choice_2025").performScrollTo().performClick()
        click("books_apply")
        waitFor { visible("book_72") && !visible("book_71") }
        click("book_72")
        waitFor { visible("book_favorite") }
        click("book_favorite")
        waitFor { fixture.books.favorites[owner]?.contains("72") == true }
        click("navigate_up")
        waitFor { visible("book_72") }
        node("book_71").assertDoesNotExist()
        click("books_shelf_tab")
        waitFor { visible("book_72") && visible("books_auto") }
        click("book_72")
        click("book_favorite")
        waitFor { fixture.books.favorites[owner]?.isEmpty() == true }
        click("navigate_up")
        waitFor { visible("books_auto") && !visible("book_72") }
        node("books_downloads_tab").assertDoesNotExist()
        node("books_recent").assertDoesNotExist()
        assertTrue(fixture.resolved.isEmpty())
        assertTrue(fixture.downloads.state.value.ready.isEmpty())
    }

    @Test fun returnFromAnotherAppRefreshesShelfAndRemovesOnlyItsPermanentCopy() {
        val manager = fixture.downloads
        val id = fixture.books.first.id
        fun changeOutsidePlayer(liked: Boolean) {
            val scenario = compose.activityRule.scenario
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.onActivity { activity ->
                activity.harness.books.favorites[owner] = if (liked) mutableSetOf(id) else mutableSetOf()
            }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        click("nav_books")
        waitFor { visible("books_shelf_tab") && manager.state.value.owner == owner }
        click("books_shelf_tab")
        waitFor { manager.accountShelf.state.value.liked?.isEmpty() == true }
        node("books_auto").assertIsOff().performClick()
        changeOutsidePlayer(true)
        waitFor { visible("book_71") && id in manager.state.value.ready }
        val path = runBlocking { manager.audio(owner, id, "yandex:11:71") }!!
        val file = File(Uri.parse(path).path!!)
        assertTrue(file.isFile)
        compose.runOnIdle { fixture.books.fail = MusicFailure.NETWORK }
        click("books_refresh")
        waitFor { manager.accountShelf.state.value.issue == MusicFailure.NETWORK }
        assertTrue(visible("book_71") && file.isFile)
        compose.runOnIdle { fixture.books.fail = null }
        changeOutsidePlayer(false)
        waitFor { !visible("book_71") && !file.exists() }
        assertTrue(manager.accountShelf.state.value.liked!!.isEmpty())
        assertTrue(manager.state.value.ready.isEmpty())
    }

    @Test fun entireBookSurvivesAccountSwitchOfflineAndPublishesMetadata() {
        val cover = File(compose.activity.cacheDir, "test-book-art.png")
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff4588ab.toInt())
        cover.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        compose.runOnIdle { fixture.books.cover = Uri.fromFile(cover).toString() }
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_favorite") && fixture.downloads.state.value.owner == owner }
        compose.runOnIdle { fixture.downloads.automatic(owner, true) }
        click("book_favorite")
        waitFor { fixture.downloads.state.value.ready["71"] != null || fixture.downloads.state.value.failed.isNotEmpty() }
        assertTrue(fixture.downloads.state.value.failed.toString(), fixture.downloads.state.value.failed.isEmpty())
        assertEquals(3, fixture.resolved.size)
        assertNotNull(fixture.downloads.state.value.ready.getValue("71").book.artwork)
        compose.runOnIdle {
            fixture.books.fail = MusicFailure.NETWORK
            fixture.streamFailure = MusicFailure.NETWORK
            fixture.internet.available.value = false
            player.switchProfile("road")
        }
        waitFor { fixture.downloads.state.value.owner?.profileId == "road" }
        assertTrue(fixture.downloads.state.value.ready.isEmpty())
        assertNull(runBlocking { fixture.downloads.audio(owner, "71", "yandex:11:71") })
        compose.runOnIdle { player.switchProfile("owner") }
        // Returning to this profile restores the edition directly, including without a connection.
        waitFor { fixture.downloads.state.value.ready["71"] != null && visible("book_complete") }
        node("book_title").assertTextContains(fixture.books.first.title)
        lateinit var session: MediaSession
        lateinit var controller: MediaController
        compose.runOnIdle {
            session = MediaSession.Builder(compose.activity, fixture.systemPlayer).setId("book-meta").build()
            controller = MediaController(compose.activity, session.platformToken)
        }
        try {
            click("book_play")
            waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
            waitFor { controller.metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART) != null }
            val metadata = controller.metadata!!
            assertEquals(fixture.books.first.title, metadata.getString(MediaMetadata.METADATA_KEY_ALBUM))
            assertEquals(fixture.books.first.credits, metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))
            assertTrue(metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty().contains("Часть 1"))
            assertTrue(metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty().contains(fixture.books.first.title))
            controller.transportControls.skipToNext()
            waitFor { player.state.value.current?.id == "yandex:12:71" && player.state.value.playing &&
                controller.metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.contains("Часть 2") == true }
            waitFor { visible("book_slider") }
            compose.runOnIdle { player.seek(12); player.toggle() }
            waitFor { !player.state.value.playing && player.state.value.positionSeconds >= 12 }
            capture("playing")
            compose.runOnIdle { AppLanguages.select("en") }
            capture("playing-en")
            compose.runOnIdle { AppLanguages.select("ru") }
            assertEquals(3, fixture.resolved.size)
        } finally { compose.runOnIdle { session.release() } }
        compose.runOnIdle { fixture.restartEngine() }
        waitFor { player.state.value.current?.id == "yandex:12:71" && player.state.value.connected }
        click("book_toggle")
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 13 }
        assertEquals(3, fixture.resolved.size)
        compose.runOnIdle { player.stop() }
        compose.runOnIdle {
            fixture.books.fail = null
            fixture.streamFailure = null
            fixture.internet.available.value = true
        }
        node("book_contents").performScrollToNode(hasTestTag("book_favorite"))
        click("book_favorite")
        waitFor { fixture.downloads.state.value.ready.isEmpty() }
        assertFalse(marks().isEmpty())
    }

    @Test fun automaticDownloadsOnlySavedBooksAndResumesCheckedChapters() {
        val first = fixture.books.first
        val second = fixture.books.second
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        compose.runOnIdle {
            fixture.books.favorites[owner] = mutableSetOf(first.id)
            fixture.streamGates = mapOf("yandex:12:71" to gate)
        }
        click("nav_books")
        waitFor { visible("books_shelf_tab") && fixture.downloads.state.value.owner == owner }
        click("books_shelf_tab")
        node("books_auto").assertIsOff().performClick()
        waitFor { fixture.downloads.state.value.done == 1 && fixture.resolved.size == 2 }
        assertTrue(fixture.downloads.state.value.ready.isEmpty())
        click("books_pause")
        waitFor { fixture.downloads.state.value.paused }
        compose.runOnIdle { fixture.internet.available.value = false }
        gate.complete(Unit)
        click("books_retry_download")
        waitFor { fixture.downloads.state.value.waiting }
        compose.runOnIdle {
            fixture.internet.available.value = true
            fixture.downloads.retryWaiting()
        }
        waitFor { first.id in fixture.downloads.state.value.ready }
        assertEquals(1, fixture.resolved.count { it.second == "yandex:11:71" })
        assertFalse(fixture.downloads.state.value.requested(second.id))
        compose.onNodeWithTag("books_ready_71", useUnmergedTree = true).assertIsDisplayed()
        capture("shelf-offline")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("shelf-offline-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        click("books_settings")
        waitFor { visible("books_settings_done") }
        node("books_current_setting").assertIsOff()
        node("books_shelf_setting").assertIsOn()
        capture("settings")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("settings-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        click("books_settings_done")
        node("books_auto").assertIsOn().performClick()
        assertFalse(fixture.downloads.state.value.auto)
        assertTrue(first.id in fixture.downloads.state.value.ready)
        val file = File(Uri.parse(runBlocking { fixture.downloads.audio(owner, "71", "yandex:11:71") }!!).path!!)
        click("book_71")
        waitFor { visible("book_favorite") }
        compose.runOnIdle { fixture.books.fail = MusicFailure.NETWORK }
        node("book_favorite").performScrollTo().performClick()
        waitFor { visible("book_shelf_error") }
        assertTrue(first.id in fixture.downloads.state.value.ready)
        assertTrue(file.isFile)
        compose.runOnIdle { fixture.books.fail = null }
        node("book_favorite").performScrollTo().performClick()
        waitFor { !file.exists() }
        assertTrue(fixture.books.favorites[owner].orEmpty().isEmpty())
        assertFalse(first.id in fixture.downloads.state.value.ready)
        assertNull(runBlocking { fixture.downloads.audio(owner, "71", "yandex:11:71") })
    }

    @Test fun unavailableChapterIsNotPublishedAsACompleteBook() {
        compose.runOnIdle {
            fixture.brokenStreamTrackIds = setOf("yandex:12:71")
            fixture.books.favorites[owner] = mutableSetOf(fixture.books.first.id)
            fixture.downloads.automatic(owner, true)
        }
        waitFor { "71" in fixture.downloads.state.value.failed }
        assertTrue(fixture.downloads.state.value.ready.isEmpty())
        compose.runOnIdle {
            fixture.brokenStreamTrackIds = emptySet()
            fixture.downloads.retry(owner)
        }
        waitFor { "71" in fixture.downloads.state.value.ready }
        assertEquals(1, fixture.resolved.count { it.second == "yandex:11:71" })
    }

    @Test fun twoMostRecentlyPlayedBooksRotateWithoutChangingTheShelf() {
        val manager = fixture.downloads
        val first = fixture.books.first
        val second = fixture.books.second
        val third = fixture.books.third
        fun listen(book: Audiobook) {
            compose.runOnIdle { player.playBook(owner, fixture.books.details(book).start()!!) }
            waitFor { player.state.value.current?.albumId == book.id && player.state.value.playing &&
                manager.state.value.current.ready?.book?.id == book.id }
        }
        click("nav_books")
        waitFor { visible("books_shelf_tab") && manager.state.value.owner == owner }
        click("books_shelf_tab")
        click("books_settings")
        node("books_current_setting").assertIsOff().performClick()
        node("books_current_setting").assertIsOn()
        node("books_shelf_setting").assertIsOff()
        click("books_settings_done")
        click("books_catalog_tab")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        node("book_save").assertDoesNotExist()
        assertNull(manager.state.value.current.book)
        assertTrue(fixture.resolved.isEmpty())
        click("book_play")
        waitFor { manager.state.value.current.ready?.book?.id == "71" }
        node("book_contents").performScrollToIndex(0)
        node("book_complete").assertDoesNotExist()
        node("books_pause").assertDoesNotExist()
        val path = runBlocking { manager.audio(owner, "71", "yandex:11:71") }!!
        assertTrue(File(Uri.parse(path).path!!).isFile)
        listen(second)
        assertEquals(first.id, manager.state.value.current.previousReady?.book?.id)
        val secondPath = runBlocking { manager.audio(owner, "72", "yandex:21:72") }!!
        compose.runOnIdle {
            fixture.streamFailure = MusicFailure.NETWORK
            fixture.books.fail = MusicFailure.NETWORK
            fixture.internet.available.value = false
            player.switchProfile("road")
        }
        waitFor { manager.state.value.owner?.profileId == "road" }
        assertFalse(manager.state.value.current.enabled)
        assertTrue(manager.state.value.ready.isEmpty())
        compose.runOnIdle { player.switchProfile("owner") }
        waitFor { manager.state.value.current.previousReady?.book?.id == first.id && player.state.value.connected }
        compose.runOnIdle { AppLanguages.select("ru") }
        click("nav_books")
        if (visible("book_contents")) click("navigate_up")
        waitFor { visible("books_catalog") && player.bookListening.state.value.issue == MusicFailure.NETWORK }
        node("books_continue").assertDoesNotExist()
        compose.onNodeWithText("Доступно офлайн").assertDoesNotExist()
        compose.onNodeWithTag("books_ready_71", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("books_ready_72", useUnmergedTree = true).assertDoesNotExist()
        val requests = fixture.resolved.size
        listen(first)
        assertEquals(second.id, manager.state.value.current.previousReady?.book?.id)
        assertEquals(requests, fixture.resolved.size)
        assertTrue(manager.state.value.favorites.orEmpty().isEmpty())
        assertTrue(manager.state.value.ready.isEmpty())
        compose.runOnIdle {
            fixture.streamFailure = null
            fixture.books.fail = null
            fixture.internet.available.value = true
        }
        listen(third)
        assertEquals(first.id, manager.state.value.current.previousReady?.book?.id)
        assertTrue(File(Uri.parse(path).path!!).isFile)
        assertFalse(File(Uri.parse(secondPath).path!!).exists())
        assertNull(runBlocking { manager.audio(owner, "72", "yandex:21:72") })
        compose.runOnIdle { manager.cacheCurrent(owner, false) }
        waitFor { !File(Uri.parse(path).path!!).exists() }
        assertNull(manager.state.value.current.ready)
    }

    @Test fun portableFolderAttachedBeforeShelfIsAdoptedWithoutDownload() {
        val manager = fixture.downloads
        val book = fixture.books.first
        val resolver = compose.activity.contentResolver
        val control = Uri.parse("content://dev.petrov.ymplayer2.test.control")
        resolver.call(control, "storage-reset", null, null)
        resolver.call(control, "storage-space", (2L * 1024 * 1024 * 1024).toString(), null)
        fun attach() {
            compose.runOnIdle { manager.changeFolder(owner, TestStorageProvider.tree.toString()) }
            waitFor { !manager.state.value.folder.moving }
            assertNull(manager.state.value.folder.issue)
            assertNotNull(manager.state.value.folder.label)
        }
        fun switch(profile: String) {
            compose.runOnIdle { player.switchProfile(profile) }
            waitFor { manager.state.value.owner?.profileId == profile }
        }
        waitFor { manager.state.value.owner == owner }
        attach()
        compose.runOnIdle {
            fixture.books.favorites[owner] = mutableSetOf(book.id)
            manager.automatic(owner, true)
        }
        waitFor { book.id in manager.state.value.ready }
        val path = runBlocking { manager.audio(owner, book.id, "yandex:11:71") }!!
        assertEquals("content", Uri.parse(path).scheme)
        val calls = fixture.resolved.size
        switch("road")
        runBlocking { manager.removeProfile(owner.profileId) }
        compose.runOnIdle { fixture.internet.available.value = false }
        switch("owner")
        assertNull(manager.state.value.favorites)
        assertFalse(manager.state.value.auto)
        attach()
        assertTrue(manager.state.value.ready.isEmpty())
        switch("road")
        switch("owner")
        assertTrue(manager.state.value.ready.isEmpty())
        compose.runOnIdle { manager.refresh(owner, listOf(book)) }
        assertEquals(path, runBlocking { manager.audio(owner, book.id, "yandex:11:71") })
        assertTrue(book.id in manager.state.value.ready)
        assertEquals(calls, fixture.resolved.size)
        compose.runOnIdle { manager.refresh(owner, emptyList()) }
        waitFor {
            runCatching { resolver.openInputStream(Uri.parse(path))?.use { it.read() } }.getOrNull() == null
        }
        assertTrue(manager.state.value.ready.isEmpty())
    }

    @Test fun shelfFolderMovesToSafAndBackAndDoesNotTouchListeningCache() {
        val manager = fixture.downloads
        val first = fixture.books.first
        val second = fixture.books.second
        val resolver = compose.activity.contentResolver
        fun control(method: String, arg: String? = null) {
            resolver.call(Uri.parse("content://dev.petrov.ymplayer2.test.control"), method, arg, null)
        }
        fun move(tree: Uri?) {
            compose.runOnIdle { manager.changeFolder(owner, tree?.toString()) }
            waitFor { !manager.state.value.folder.moving }
        }
        fun path() = runBlocking { manager.audio(owner, first.id, "yandex:11:71") }!!
        control("storage-reset")
        waitFor { manager.state.value.owner == owner }
        compose.runOnIdle {
            fixture.books.favorites[owner] = mutableSetOf(first.id)
            manager.automatic(owner, true)
        }
        waitFor { first.id in manager.state.value.ready }
        val initial = path()
        compose.runOnIdle {
            manager.cacheCurrent(owner, true)
            player.playBook(owner, fixture.books.details(second).start()!!)
        }
        waitFor { manager.state.value.current.ready?.book?.id == second.id }
        val current = runBlocking { manager.audio(owner, second.id, "yandex:21:72") }!!
        assertEquals("file", Uri.parse(current).scheme)
        control("storage-space", "1000")
        move(TestStorageProvider.tree)
        assertEquals(BookDownloadIssue.SPACE, manager.state.value.folder.issue)
        assertNull(manager.state.value.folder.label)
        assertEquals(initial, path())
        control("storage-space", (2L * 1024 * 1024 * 1024).toString())
        control("storage-fail-write", "true")
        move(TestStorageProvider.tree)
        assertNotNull(manager.state.value.folder.issue)
        assertEquals(initial, path())
        control("storage-fail-write", "false")
        move(TestStorageProvider.tree)
        assertNull(manager.state.value.folder.issue)
        val external = path()
        assertEquals("content", Uri.parse(external).scheme)
        assertFalse(File(Uri.parse(initial).path!!).exists())
        assertEquals(current, runBlocking { manager.audio(owner, second.id, "yandex:21:72") })
        val calls = fixture.resolved.size
        control("storage-unavailable", "true")
        try {
            move(null)
            assertEquals(BookDownloadIssue.STORAGE, manager.state.value.folder.issue)
            assertNotNull(manager.state.value.folder.label)
            assertTrue(first.id in manager.state.value.ready)
        } finally { control("storage-unavailable", "false") }
        assertEquals(external, path())
        compose.runOnIdle {
            fixture.streamFailure = MusicFailure.NETWORK
            fixture.internet.available.value = false
            player.playBook(owner, manager.state.value.ready.getValue(first.id).start()!!)
        }
        waitFor { player.state.value.current?.albumId == first.id && player.state.value.playing &&
            manager.state.value.current.ready?.book?.id == first.id }
        val separate = path()
        assertEquals("file", Uri.parse(separate).scheme)
        assertNotEquals(external, separate)
        assertEquals(calls, fixture.resolved.size)
        move(null)
        assertNull(manager.state.value.folder.issue)
        assertTrue(File(Uri.parse(initial).path!!).isFile)
        assertEquals(separate, path())
        compose.runOnIdle { manager.refresh(owner, emptyList()) }
        waitFor { !File(Uri.parse(initial).path!!).exists() }
        assertTrue(manager.state.value.ready.isEmpty())
        assertEquals(separate, path())
        assertTrue(File(Uri.parse(separate).path!!).isFile)
    }

    /** Explicit opt-in to public metadata only. No login, audio, account ID or token leaves the emulator. */
    @Test fun publicBookCatalogAndContents() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("yandexLiveProbe") == "true")
        val transport = HttpsMusicTransport()
        val api = YandexAudiobooks(YandexMusicApi(fixture.auth, MusicTransport { url, _, form ->
            require(form == null && ("/search/instant/mixed?type=podcast&filter=book" in url || "/with-tracks?" in url ||
                "/non-music/category/" in url))
            transport.request(url, null, null)
        }))
        val book = runBlocking {
            val browse = api.browse(owner, null)
            assertTrue(browse.books.isNotEmpty() && browse.genres.isNotEmpty())
            val genre = browse.genres.first { it.id == "audiobooks_fantasy" }
            val fantasy = api.browse(owner, genre)
            assertTrue(fantasy.books.isNotEmpty())
            val page = api.books(owner, "Мастер и Маргарита", 0)
            assertEquals(page.books.size, page.books.distinctBy(Audiobook::id).size)
            val book = page.books.first { it.id == "5402601" }
            val chapters = api.chapters(owner, book.id)
            assertEquals(33, chapters.chapters.size)
            assertTrue(chapters.chapters.all { it.albumId == book.id && it.durationSeconds > 0 })
            val large = api.chapters(owner, "16167015")
            assertTrue(large.chapters.size > 200)
            assertEquals(large.chapters.size, large.chapters.distinctBy(Track::id).size)
            val report = org.json.JSONObject().put("api", android.os.Build.VERSION.SDK_INT)
                .put("genres", browse.genres.size).put("catalog", browse.books.size).put("fantasy", fantasy.books.size)
                .put("editions", page.books.size).put("chapters", chapters.chapters.size)
                .put("multiplePages", large.chapters.size).put("credentials", false).put("audio", false)
            File(compose.activity.getExternalFilesDir(null), "books-public.json").writeText(report.toString(2))
            book
        }
        compose.runOnIdle { fixture.books.source = api }
        click("nav_books")
        waitFor { visible("books_screen") }
        click("books_genres_tab")
        waitFor { compose.onAllNodes(hasTestTag("books_catalog").and(hasScrollAction())).fetchSemanticsNodes().isNotEmpty() }
        waitFor { !visible("books_loading") }
        capture("genres")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("genres-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        node("books_search").performClick().performTextReplacement("Мастер и Маргарита")
        waitFor { visible("book_${book.id}") }
        node("books_search").performImeAction()
        compose.runOnIdle {
            val window = compose.activity.window
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
        waitFor { visible("nav_books") }
        node("book_${book.id}").assertIsDisplayed()
        waitFor { compose.onAllNodesWithTag("book_cover_${book.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        capture("catalog")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("catalog-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        click("book_${book.id}")
        waitFor { visible("book_play") }
        node("book_title").assertTextEquals(book.title)
        waitFor { compose.onAllNodesWithTag("book_cover_${book.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        waitFor { node("book_favorite").fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled).not() }
        capture("contents")
        compose.runOnIdle { AppLanguages.select("en") }
        capture("contents-en")
        compose.runOnIdle { AppLanguages.select("ru") }
        showChapter(32)
        assertTrue(fixture.resolved.isEmpty())
    }
    private fun capture(label: String) {
        compose.waitForIdle()
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        try {
            File(compose.activity.getExternalFilesDir(null), "books-$label.png").outputStream().use {
                image.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { image.recycle() }
    }

    private fun key(code: Int, shown: BookCatalogState? = null) = compose.runOnIdle {
        val screen = shown?.let { MutableStateFlow(it) }
        catalogKey(code, screen)
    }

    private fun pauseMusic(): String {
        val ids = fixture.library.testTracks.map { it.id }
        compose.runOnIdle { player.playQueue(ids, ids.first()) }
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
        compose.runOnIdle { player.toggle() }
        waitFor { !player.state.value.playing }
        assertFalse(dev.petrov.ymplayer2.playback.LaunchStateStore(fixture.context).read("owner").playing)
        return ids.first()
    }

    private fun playFirst() {
        val b = fixture.books
        compose.runOnIdle {
            b.continuation = BookContinuation(b.first, "11")
            player.playBook(owner, b.details(b.first).start()!!)
        }
        waitFor { player.state.value.playing && player.state.value.positionSeconds >= 1 }
    }

    @Test fun failedBookLaunchDoesNotArmPausedMusic() {
        val id = pauseMusic()
        val launch = dev.petrov.ymplayer2.playback.LaunchStateStore(fixture.context)
        click("nav_books")
        waitFor { visible("book_71") }
        click("book_71")
        waitFor { visible("book_play") }
        compose.runOnIdle { fixture.internet.available.value = false }
        click("book_play")
        waitFor { player.bookListening.state.value.issue == MusicFailure.NETWORK }
        compose.waitForIdle()
        assertEquals(id, player.state.value.current?.id)
        assertFalse(player.state.value.playing)
        val intent = launch.read("owner")
        compose.runOnIdle { fixture.restartEngine() }
        waitFor { player.state.value.connected && player.state.value.current?.id == id }
        compose.runOnIdle { player.resumeOnLaunch() }
        Thread.sleep(1800)
        assertFalse("After failed book start intent=$intent, musicStarted=${player.state.value.playing}",
            intent.playing || player.state.value.playing)
    }

    @Test fun pauseWhenReadingAnotherSynopsisStopsAudibleBook() {
        playFirst()
        val b = fixture.books
        key(KeyEvent.KEYCODE_MEDIA_PAUSE, BookCatalogState(owner, selected = b.second, details = b.details(b.second)))
        Thread.sleep(550)
        assertFalse("Media Pause consumed, still playing ${player.state.value.current?.id}", player.state.value.playing)
    }

    @Test fun pauseDuringExplicitBookStartCancelsPlay() = cancelExplicit(KeyEvent.KEYCODE_MEDIA_PAUSE)
    @Test fun stopDuringExplicitBookStartCancelsPlay() = cancelExplicit(KeyEvent.KEYCODE_MEDIA_STOP)

    private fun cancelExplicit(code: Int) {
        val b = fixture.books
        val progress = CompletableDeferred<Unit>()
        val details = b.details(b.first)
        compose.runOnIdle {
            b.progressGate = progress
            player.playBook(owner, details.start()!!)
        }
        waitFor { player.bookListening.state.value.syncing }
        try {
            key(code, BookCatalogState(owner, selected = b.first, details = details))
        } finally { progress.complete(Unit) }
        waitFor { !player.bookListening.state.value.syncing }
        Thread.sleep(1400)
        assertFalse("Key $code delivered before sync completed, still started ${player.state.value.current?.id}",
            player.state.value.playing)
    }

    @Test fun seekOnPausedChapterDoesNotCreateExtraPlays() {
        playFirst()
        compose.runOnIdle { player.toggle() }
        waitFor { fixture.books.reported.lastOrNull()?.play?.paused == true }
        val prior = fixture.books.reported.size
        for (i in listOf(8, 16, 22)) {
            compose.runOnIdle { player.seek(i) }
            waitFor { player.state.value.positionSeconds == i }
        }
        assertFalse(player.state.value.playing)
        assertEquals("Paused seeks sent new plays: " + fixture.books.reported.map { it.seconds to it.play?.heard },
            prior, fixture.books.reported.size)
    }

    @Test fun detachedEmptyTreeCanReturnToDefaultFolder() {
        val manager = fixture.downloads
        val control = Uri.parse("content://dev.petrov.ymplayer2.test.control")
        fun reset() { compose.activity.contentResolver.call(control, "storage-reset", null, null) }
        waitFor { manager.state.value.owner == owner }
        reset()
        compose.runOnIdle { manager.changeFolder(owner, TestStorageProvider.tree.toString()) }
        waitFor { !manager.state.value.folder.moving }
        assertNotNull(manager.state.value.folder.label)
        assertTrue(manager.state.value.ready.isEmpty())
        fun missing(value: Boolean) {
            compose.activity.contentResolver.call(control, "storage-unavailable", value.toString(), null)
        }
        missing(true)
        try {
            compose.runOnIdle { manager.changeFolder(owner, null) }
            waitFor { !manager.state.value.folder.moving }
            assertNull("Old tree is gone. Folder after return: ${manager.state.value.folder}", manager.state.value.folder.label)
        } finally { missing(false) }
    }

    @Test fun transientNetworkFailureDoesNotStrandDownload() {
        val manager = fixture.downloads
        val id = fixture.books.first.id
        waitFor { manager.state.value.owner == owner }
        compose.runOnIdle {
            fixture.books.favorites[owner] = mutableSetOf(id)
            fixture.streamFailure = MusicFailure.NETWORK
            manager.automatic(owner, true)
        }
        waitFor { manager.state.value.failed[id] == BookDownloadIssue.NETWORK }
        val attempts = fixture.resolved.size
        compose.runOnIdle {
            fixture.streamFailure = null
            fixture.internet.available.value = false
            manager.retryWaiting()
            fixture.internet.available.value = true
            manager.retryWaiting()
            manager.accountShelf.refresh(force = true)
        }
        waitFor { !manager.accountShelf.state.value.busy }
        waitFor { id in manager.state.value.ready }
        val s = manager.state.value
        assertTrue("Before=$attempts after=${fixture.resolved.size} waiting=${s.waiting} failed=${s.failed}",
            fixture.resolved.size > attempts)
    }

    @Test fun reconnectPreservesManualDownloadPause() {
        val manager = fixture.downloads
        val id = fixture.books.first.id
        waitFor { manager.state.value.owner == owner }
        compose.runOnIdle {
            fixture.books.favorites[owner] = mutableSetOf(id)
            fixture.streamFailure = MusicFailure.NETWORK
            manager.automatic(owner, true)
        }
        waitFor { manager.state.value.failed[id] == BookDownloadIssue.NETWORK }
        val calls = fixture.resolved.size
        compose.runOnIdle {
            manager.pause(owner)
            fixture.streamFailure = null
            manager.retryWaiting()
            manager.accountShelf.refresh(force = true)
        }
        waitFor { !manager.accountShelf.state.value.busy }
        assertTrue(manager.state.value.paused)
        assertEquals(calls, fixture.resolved.size)
        compose.runOnIdle { manager.retry(owner) }
        waitFor { id in manager.state.value.ready }
    }

    @Test fun recentPlayDoesNotSilentlyIgnoreAnUnavailableChapter() {
        pauseMusic()
        val b = fixture.books
        compose.runOnIdle {
            AppLanguages.select("ru")
            b.recent = listOf(RecentBook(b.first, "yandex:19:71", "Глава 4", 30))
        }
        click("nav_books")
        waitFor { visible("books_shelf_tab") }
        click("books_shelf_tab")
        waitFor { visible("recent_yandex:19:71_play") }
        click("recent_yandex:19:71_play")
        waitFor { player.bookListening.state.value.failedRecent != null }
        node("recent_yandex:19:71").assert(hasText("Глава недоступна"))
        assertNull(player.state.value.error)
        assertFalse(player.state.value.playing)
        val sync = player.bookListening.state.value
        assertTrue("Missing chapter, playerError=${player.state.value.error}, progressIssue=${sync.issue}, received=${sync.received}",
            player.state.value.error != null || sync.issue != null || sync.continuationIssue != null)
        click("recent_yandex:19:71")
        waitFor { visible("book_contents") }
        assertFalse(player.state.value.playing)
    }

    @Test fun retryRepairsMissingChapterInDownloadedBook() {
        val manager = fixture.downloads
        val id = fixture.books.first.id
        val chapter = fixture.books.details(fixture.books.first).chapters.first().id
        waitFor { manager.state.value.owner == owner }
        compose.runOnIdle {
            fixture.books.favorites[owner] = mutableSetOf(id)
            manager.automatic(owner, true)
        }
        waitFor { id in manager.state.value.ready }
        fun track() = runBlocking { manager.audio(owner, id, chapter) }
        val uri = Uri.parse(requireNotNull(track()))
        assertEquals("file", uri.scheme)
        val home = File(fixture.context.noBackupFilesDir, "audiobooks").canonicalPath
        val file = File(requireNotNull(uri.path)).canonicalFile
        require(file.path.startsWith(home + File.separator))
        val moved = File(file.path + ".removed")
        val before = fixture.resolved.size
        require(!moved.exists() && file.renameTo(moved))
        try {
            assertNull(track())
            compose.runOnIdle { manager.retry(owner) }
            waitFor { !manager.accountShelf.state.value.busy }
            waitFor { fixture.resolved.size > before && id in manager.state.value.ready && file.isFile }
            assertNotNull(track())
            assertEquals(listOf(chapter), fixture.resolved.drop(before).map { it.second })
        } finally {
            if (!file.exists()) check(moved.renameTo(file))
        }
    }
}
