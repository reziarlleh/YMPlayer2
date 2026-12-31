package dev.petrov.ymplayer2

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.yandex.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URL
import javax.net.ssl.HttpsURLConnection

@RunWith(AndroidJUnit4::class)
class OnlineAdapterTest {
    private suspend fun auth(scope: CoroutineScope): AccountAuth {
        val session = AccountSession(YandexAccount("123", "Fixture"), OAuthCredentials("fixture-token", null, null))
        return AccountAuth(DemoCatalog().profiles, object : DeviceAuthApi {
            override val configured = true
            override suspend fun requestCode(profileId: String): DeviceChallenge = error("not used")
            override suspend fun poll(code: DeviceChallenge): TokenPoll = error("not used")
            override suspend fun account(credentials: OAuthCredentials) = session.account!!
        }, object : AccountStore {
            override suspend fun read(profileId: String) = session
            override suspend fun write(profileId: String, session: AccountSession?) = Unit
        }, scope).also { it.activate("owner"); yield() }
    }
    private fun track(id: Int, available: Boolean = true) = """{"id":$id,"title":"Track $id","durationMs":61000,"available":$available,"artists":[{"id":5,"name":"Artist"}],"albums":[{"id":7,"title":"Album","coverUri":"avatars.yandex.net/get-music/fixture/%%"}]}"""

    @Test fun compactBookLandingChapterHistoryAndLikesAreSeparate() = runBlocking {
        val owner = BookOwner("owner", "123")
        val edition = """{"id":71,"type":"audiobook","metaType":"podcast","title":"Book","trackCount":12}"""
        val short = """{"id":71,"albumType":"audiobook","title":"Book"}"""
        val chapter = """{"id":16,"title":"Part 6","durationMs":61000,"albums":[$edition]}"""
        var current = """{"album":$short,"track":$chapter}"""
        val posts = mutableListOf<JSONObject>()
        val music = YandexMusicApi(auth(this), object : MusicTransport {
            override suspend fun request(url: String, token: String?, form: List<Pair<String, String>>?): String {
                assertNull(form)
                return when (url.substringAfter("api.music.yandex.net")) {
                    "/landing-blocks/non-music/continue-listen?type=ALL" ->
                        """{"result":{"lastPlayed":{"type":"album","data":$current}}}"""
                    "/non-music/bookshelf/recently-played?page=0&pageSize=20" ->
                        """{"result":{"typeForFrom":"bookshelf-recently-played","pager":{"page":0,"perPage":1,"total":1},
                            "entities":[{"type":"album","album":$edition,"track":$chapter}]}}"""
                    "/non-music/bookshelf/liked?page=0&pageSize=50" ->
                        """{"result":{"typeForFrom":"bookshelf-liked","pager":{"page":0,"perPage":1,"total":1},
                            "entities":[{"album":{"id":72,"type":"audiobook","title":"Other"}}]}}"""
                    else -> error(url)
                }
            }
            override suspend fun json(url: String, token: String, body: String): String {
                assertTrue(url.startsWith("https://api.music.yandex.net/plays?clientNow="))
                assertEquals("fixture-token", token)
                posts += JSONObject(body).getJSONArray("plays").getJSONObject(0)
                return ""
            }
        })
        val books = YandexAudiobooks(music)
        val sync = YandexBookListening(music, books)
        val landing = sync.lastBook(owner)!!
        assertEquals("16", landing.trackId)
        assertEquals(12, landing.book.chapterCount)
        current = """{"album":$short,"track":{"id":16}}"""
        assertEquals("71", sync.lastBook(owner)!!.book.id)
        current = """{"album":{"id":9,"albumType":"podcast","title":"Other"},"track":$chapter}"""
        assertNull(sync.lastBook(owner))
        val history = books.recentlyPlayed(owner, 0)
        assertNull(history.nextPage)
        assertEquals(RecentBook(landing.book, "yandex:16:71", "Part 6", 61), history.items.single())
        assertEquals("72", books.shelf(owner).single().id)
        assertTrue(posts.isEmpty())
        val point = BookChapterPoint("16", 13, 61, false, 15000, play = BookPlaybackEvent("71", "listen", 3000, 1, 12, true))
        sync.report(owner, point)
        val play = posts.single()
        assertEquals("16", play.getString("trackId"))
        assertEquals("71", play.getString("albumId"))
        assertEquals(12, play.getInt("totalPlayedSeconds"))
        assertEquals(13, play.getInt("endPositionSeconds"))
        assertTrue(play.getBoolean("pause"))
    }

    @Test fun bookProgressKeepsCursorRawIdsAndSeparateManualCommands() = runBlocking {
        val owner = BookOwner("owner", "123")
        val posts = mutableListOf<String>()
        val cursor = "2026-12-28T23:25:19.200Z"
        var landing: String? = null
        val requests = mutableListOf<String>()
        val transport = object : MusicTransport {
            override suspend fun json(url: String, token: String, body: String): String {
                assertEquals("https://api.music.yandex.net/streams/progress/sync", url)
                assertEquals("fixture-token", token)
                val data = JSONObject(body)
                assertEquals(0, data.getJSONArray("trackStreams").length())
                requests += data.getString("lastSyncTimestamp")
                return """{"result":{"lastSyncTimestamp":"$cursor","trackStreams":[
                    {"trackId":"146774807","positionSec":3282.0,"trackLengthSec":3282.29,"finished":true,"timestamp":"2026-12-28T19:00:12Z"},
                    {"trackId":146774808,"finished":true,"timestamp":"2026-12-28T23:00:00+0300"},
                    {"trackId":"146774809:40003345","positionSec":1395.4,"trackLengthSec":3554.54,"finished":false,"timestamp":"2026-12-28T23:25:19.200Z"}]}}"""
            }
            override suspend fun request(url: String, token: String?, form: List<Pair<String, String>>?): String {
                assertEquals("fixture-token", token)
                if (url.endsWith("/landing-blocks/non-music/continue-listen?type=ALL")) {
                    assertNull(form)
                    return landing ?: """{"result":{"lastPlayed":{"data":{"track":{"id":146774809},
                        "album":{"id":40003345,"type":"audiobook","title":"Book"}}}}}"""
                }
                assertTrue(url.startsWith("https://api.music.yandex.net/streams/progress/"))
                assertNotNull(form)
                posts += url.substringAfter("/progress/")
                return """{"result":"ok"}"""
            }
        }
        val music = YandexMusicApi(auth(this), transport)
        val api = YandexBookListening(music, YandexAudiobooks(music))
        val page = api.sync(owner, null)
        assertEquals(listOf("146774807", "146774808", "146774809"), page.points.map { it.id })
        assertEquals(java.time.Instant.parse("2026-12-28T20:00:00Z").toEpochMilli(), page.points[1].updatedAt)
        assertTrue(page.points.take(2).all { it.finished })
        val current = page.points.last()
        assertEquals("146774809", current.id)
        assertEquals(1395, current.seconds)
        assertEquals("40003345", api.lastBook(owner)!!.book.id)
        landing = """{"result":{"bookshelf":{"bookCount":3}}}"""
        assertNull(api.lastBook(owner))
        landing = """{"result":{"lastPlayed":{"data":{"album":{"id":9,"type":"podcast","title":"Talk"}}}}}"""
        assertNull(api.lastBook(owner))
        api.sync(owner, page.cursor)
        assertEquals(listOf("1970-01-01T00:00:00.000Z", cursor), requests)
        assertTrue(posts.isEmpty())
        api.write(owner, current.copy(pending = ChapterEdit.POSITION))
        api.write(owner, current.copy(pending = ChapterEdit.FINISHED))
        api.write(owner, current.copy(pending = ChapterEdit.UNFINISHED))
        assertEquals("save-current?trackId=146774809&positionSec=1395&trackLengthSec=3554&finished=false&timestamp=2026-12-28T23%3A25%3A19.200Z", posts[0])
        assertEquals("mark-finished?trackId=146774809", posts[1])
        assertEquals("mark-unfinished?trackId=146774809", posts[2])
        try {
            api.write(owner.copy(accountId = "999"), current.copy(pending = ChapterEdit.POSITION))
            fail("Wrong account accepted")
        } catch (e: MusicException) { assertEquals(MusicFailure.SIGN_IN, e.failure) }
        assertEquals(3, posts.size)
    }

    @Test fun booksUseServerFilterAndNeverLeakIntoMusicSearch() = runBlocking {
        val book = """{"id":99,"type":"audiobook","title":"Story","artists":[{"name":"Reader"}],"trackCount":2,"coverUri":"avatars.yandex.net/test/%%"}"""
        val tale = """{"id":100,"type":"fairy-tale","title":"Tale"}"""
        val podcast = """{"id":98,"type":"podcast","title":"Talk"}"""
        val chapter = """{"id":123,"type":"audiobook","title":"Part I","albums":[$book]}"""
        val api = YandexMusicApi(auth(this), MusicTransport { url, token, form ->
            assertEquals("fixture-token", token)
            assertNull(form)
            when {
                "filter=book" in url -> {
                    assertTrue(url.endsWith("type=podcast&filter=book&page=1&pageSize=40&text=hello+%26+world"))
                    """{"result":{"lastPage":false,"results":[
                        {"type":"podcast","podcast":$book},{"type":"podcast_episode","podcast_episode":$chapter},
                        {"type":"podcast","podcast":$podcast},{"type":"podcast","podcast":$tale},
                        {"type":"podcast","podcast":{"type":"audiobook","id":"../path","title":"Rejected"}},
                        {"type":"track","track":${track(1)}}]}}"""
                }
                "/instant/mixed" in url -> """{"result":{"results":[{"type":"album","album":$book},{"type":"track","track":$chapter},{"type":"track","track":${track(1)}}]}}"""
                "type=track" in url -> """{"result":{"tracks":{"results":[$chapter,${track(1)}]}}}"""
                else -> """{"result":{"albums":{"results":[$book,$tale,{"id":42,"title":"Music"}]}}}"""
            }
        })
        val page = YandexAudiobooks(api).books(BookOwner("owner", "123"), "hello & world", 1)
        assertEquals(listOf("99", "100"), page.books.map { it.id })
        assertEquals(2, page.nextPage)
        assertEquals("Reader", page.books.first().credits)
        assertEquals("https://avatars.yandex.net/test/400x400", page.books.first().artwork)
        assertEquals("Music", api.page("owner", MusicRequest("q", MusicKind.ALBUMS), 0).entries.single().title)
        assertEquals("yandex:1:7", api.page("owner", MusicRequest("q"), 0).entries.single().id)
        assertEquals("yandex:1:7", api.page("owner", MusicRequest("q", topSearch = true), 0).entries.single().id)
    }

    @Test fun mixedAlbumLikesStayOutOfMusicAndAChapterIsNotAPlayableSong() = runBlocking {
        val book = """{"id":99,"type":"audiobook","title":"Book"}"""
        val songAlbum = """{"id":7,"type":"album","title":"Music"}"""
        val chapter = """{"id":123,"title":"Chapter","albums":[$book]}"""
        val favoriteBooks = (1..50).joinToString(",") { """{"album":{"id":${it+100},"type":"audiobook","title":"Shelf $it"}}""" }
        val music = YandexMusicApi(auth(this), MusicTransport { url, _, form ->
            assertNull(form)
            when {
                "/likes/albums?" in url -> """{"result":[$favoriteBooks,{"album":$book},{"album":$songAlbum}]}"""
                "/artists/5/direct-albums" in url -> """{"result":{"albums":[$book,$songAlbum]}}"""
                "/artists/5/brief-info" in url -> """{"result":{"popularTracks":[$chapter,${track(1)}]}}"""
                "/albums/99/with-tracks" in url -> """{"result":{"id":99,"type":"audiobook","title":"Book","volumes":[[$chapter]]}}"""
                "/non-music/bookshelf/liked?" in url -> """{"result":{"pager":{"page":0,"perPage":1,"total":1},"entities":[{"type":"album","album":$book}]}}"""
                else -> error("Unexpected request $url")
            }
        })
        val albums = music.page("owner", MusicRequest(kind = MusicKind.ALBUMS, collection = true), 0)
        assertEquals("7", albums.entries.single().entity!!.id)
        assertNull(albums.nextPage)
        assertEquals(setOf("7"), YandexTasteApi(music).taste("owner", TasteKind.ALBUM).liked)
        val artist = MusicEntity("5", "Artist", MusicKind.ARTISTS)
        assertEquals("7", music.page("owner", MusicRequest(entity = artist, kind = MusicKind.ALBUMS), 0).entries.single().entity!!.id)
        assertEquals("yandex:1:7", music.page("owner", MusicRequest(entity = artist), 0).entries.single().id)
        val oldLink = MusicRequest(entity = MusicEntity("99", "Book", MusicKind.ALBUMS))
        assertEquals(MusicFailure.UNAVAILABLE,
            (runCatching { music.page("owner", oldLink, 0) }.exceptionOrNull() as MusicException).failure)
        val books = YandexAudiobooks(music)
        val owner = BookOwner("owner", "123")
        assertEquals("99", books.shelf(owner).single().id)
        assertEquals("yandex:123:99", books.chapters(owner, "99").chapters.single().id)
    }

    @Test fun bookPagesPreserveVolumesAndChapterAccessAndCheckEdition() = runBlocking {
        val owner = BookOwner("owner", "123")
        val pages = mutableListOf<String>()
        val api = YandexAudiobooks(YandexMusicApi(auth(this), MusicTransport { url, _, _ ->
            pages += url
            val page = if ("page=0" in url) 0 else 1
            val tracks = if (page == 0) """[[${track(8)}],[${track(2, false)}]]""" else """[[${track(9)}]]"""
            """{"result":{"id":123,"type":"audiobook","title":"Edition","availableForOptions":["bookmate"],
                "pager":{"page":$page,"perPage":2,"total":3},"volumes":$tracks}}"""
        }))
        val details = api.chapters(owner, "123")
        assertEquals(listOf("yandex:8:123", "yandex:2:123", "yandex:9:123"), details.chapters.map(Track::id))
        assertEquals("Edition", details.chapters.first().album)
        assertFalse(details.chapters[1].available)
        assertTrue(details.needsBookOption)
        assertEquals(2, pages.size)
        assertTrue(pages.last().endsWith("/albums/123/with-tracks?page=1&page-size=100"))
        assertEquals(MusicFailure.SIGN_IN, (runCatching { api.chapters(owner.copy(accountId = "other"), "123") }.exceptionOrNull() as MusicException).failure)
        assertEquals(MusicFailure.RESPONSE, (runCatching { api.chapters(owner, "12/34") }.exceptionOrNull() as MusicException).failure)
        assertEquals(2, pages.size)
        assertEquals(MusicFailure.RESPONSE, (runCatching { api.chapters(owner, "999") }.exceptionOrNull() as MusicException).failure)
    }

    @Test fun bookShelfPaginatesActualEditionsAndRejectsIncompleteUpdates() = runBlocking {
        val owner = BookOwner("owner", "123")
        val one = """{"id":9,"type":"audiobook","title":"One","trackCount":3,"likesCount":7}"""
        val two = """{"id":10,"type":"fairy-tale","title":"Two"}"""
        val requests = mutableListOf<String>()
        var response: String? = null
        val client = YandexAudiobooks(YandexMusicApi(auth(this), MusicTransport { url, token, form ->
            assertEquals("fixture-token", token)
            requests += url
            when {
                form != null -> {
                    assertTrue(form.isEmpty())
                    if (url.endsWith("/remove")) "ok" else """{"result":"ok"}"""
                }
                response != null -> checkNotNull(response)
                "page=0" in url -> """{"result":{"pager":{"page":0,"total":3,"perPage":2},
                    "entities":[{"type":"album","album":$one},{"type":"track","track":{"albums":[$one]}}]}}"""
                else -> """{"result":{"pager":{"page":1,"total":3,"perPage":2},"entities":[{"type":"album","album":$two}]}}"""
            }
        }))
        val shelf = client.shelf(owner)
        assertEquals(listOf("9", "10"), shelf.map { it.id })
        assertEquals(7L, shelf.first().likes)
        assertTrue(requests.first().endsWith("/non-music/bookshelf/liked?page=0&pageSize=50"))
        assertTrue(requests.last().endsWith("/non-music/bookshelf/liked?page=1&pageSize=50"))
        client.favorite(owner, "9", true)
        assertTrue(requests.last().endsWith("/users/123/likes/albums/add?album-id=9"))
        client.favorite(owner, "9", false)
        assertTrue(requests.last().endsWith("/users/123/likes/albums/9/remove"))
        // Actual shapes from the signed-in site before and after a single album like.
        response = """{"result":{"typeForFrom":"bookshelf-liked","pager":{"page":0,"perPage":0,"total":0}}}"""
        assertTrue(client.shelf(owner).isEmpty())
        response = """{"result":{"typeForFrom":"bookshelf-liked","pager":{"page":0,"perPage":1,"total":1},
            "entities":[{"type":"album","album":$one,"track":{},"listeningDate":0}]}}"""
        assertEquals(listOf("9"), client.shelf(owner).map { it.id })
        for (invalid in listOf(
            """{"typeForFrom":"bookshelf-liked"}""",
            """{"typeForFrom":"bookshelf-recently-played","pager":{"page":0,"perPage":0,"total":0}}""",
            """{"pager":{"page":0,"total":3,"perPage":2},"entities":[]}""",
            """{"pager":{"page":0,"total":1,"perPage":0},"entities":[]}""",
            """{"pager":{"page":0,"total":0,"perPage":0},"entities":[{"album":$one}]}""",
            """{"pager":{"page":0,"total":1,"perPage":1},"entities":[{}]}"""
        )) {
            response = """{"result":$invalid}"""
            assertEquals(MusicFailure.RESPONSE, (runCatching { client.shelf(owner) }.exceptionOrNull() as MusicException).failure)
        }
        val calls = requests.size
        assertEquals(MusicFailure.SIGN_IN,
            (runCatching { client.favorite(owner.copy(accountId = "456"), "9", true) }.exceptionOrNull() as MusicException).failure)
        assertEquals(calls, requests.size)
    }

    @Test fun pagedSearchUsesSingularTypeAndPreservesUnavailableItems() = runBlocking {
        val auth = auth(this)
        val api = YandexMusicApi(auth, MusicTransport { url, token, form ->
            assertTrue(url.contains("type=track&page=1")); assertTrue(url.contains("text=hello+%26+world"))
            assertEquals("fixture-token", token); assertNull(form)
            """{"result":{"tracks":{"total":80,"perPage":20,"results":[${track(1)},${track(2, false)}]}}}"""
        })
        val result = api.page("owner", MusicRequest("hello & world"), 1)
        assertEquals(2, result.nextPage); assertEquals(listOf("yandex:1:7", "yandex:2:7"), result.entries.map { it.id })
        assertFalse(result.entries.last().track!!.available)
        assertTrue(result.entries.all { it.track!!.source == Source.YANDEX && !it.track!!.offline && it.track!!.uri == null })
        assertEquals("https://avatars.yandex.net/get-music/fixture/400x400", result.entries.first().track!!.artworkUri)
    }
    @Test fun mixedSearchPreservesServerOrderAndLaunchesTheReturnedGenre() = runBlocking {
        val station = "micro-genre:jazz-instrument"
        val api = YandexMusicApi(auth(this), object : MusicTransport {
            override suspend fun request(url: String, token: String?, form: List<Pair<String, String>>?): String {
                assertEquals("fixture-token", token)
                assertTrue(url.contains("/search/instant/mixed?type=track,album,artist,playlist,wave&page=0&pageSize=20&text="))
                assertNull(form)
                return """
                    {"result":{"lastPage":false,"perPage":20,"results":[
                      {"type":"playlist","playlist":{"kind":4,"owner":{"uid":55},"title":"Instrumental","trackCount":2}},
                      {"type":"wave","wave":{"id":{"type":"micro-genre","tag":"jazz-instrument"},
                        "seeds":["$station"],"title":"Инструментальный джаз",
                        "image":"avatars.mds.yandex.net/get-music-misc/fixture/%%"}},
                      {"type":"artist","artist":{"id":5,"name":"Instrumentals"}},
                      {"type":"wave","wave":{"id":{"type":"genre","tag":"allrock"},"title":"Рок"}},
                      {"type":"wave","wave":{"seeds":["https://example.org"],"title":"Malformed"}}
                    ]}}
                """.trimIndent()
            }
            override suspend fun json(url: String, token: String, body: String): String {
                assertTrue(url.endsWith("/rotor/session/new"))
                val seeds = JSONObject(body).getJSONArray("seeds")
                assertEquals(1, seeds.length())
                assertEquals(station, seeds.getString(0))
                return """{"result":{"radioSessionId":"genre-session","batchId":"genre-batch","sequence":[{"track":""" +
                    track(9) + "}]}}"
            }
        })
        val result = api.page("owner", MusicRequest("инструментал", topSearch = true), 0)
        assertEquals(listOf("PLAYLISTS:55:4", "wave:$station", "ARTISTS:null:5", "wave:genre:allrock"), result.entries.map(MusicEntry::id))
        assertEquals(1, result.nextPage)
        val genre = result.entries[1].wave!!
        assertEquals("https://avatars.mds.yandex.net/get-music-misc/fixture/200x200", genre.artworkUri)
        val batch = YandexWaveApi(api).start("owner", genre.request)
        assertEquals(station, batch.request.station)
        assertEquals("genre-session", batch.sessionId)
        assertEquals("yandex:9:7", batch.tracks.single().track.id)
    }
    @Test fun entitySearchMapsPlaylistOwnerAndAlbumDetailsKeepDiscOrder() = runBlocking {
        val api = YandexMusicApi(auth(this), MusicTransport { url, _, _ -> when {
            url.contains("type=playlist") -> """{"result":{"playlists":{"total":1,"results":[{"kind":4,"owner":{"uid":55},"title":"Road","trackCount":2}]}}}"""
            url.contains("/users/55/playlists/4") -> """{"result":{"tracks":[{"track":${track(9)}},{"track":${track(3)}}]}}"""
            else -> """{"result":{"id":7,"title":"Album","artists":[{"name":"Fallback"}],"volumes":[[${track(9)}],[${track(3)}]]}}"""
        } })
        val list = api.page("owner", MusicRequest("Road", MusicKind.PLAYLISTS), 0).entries.single().entity!!
        assertEquals("55", list.ownerId)
        assertEquals(listOf("yandex:9:7", "yandex:3:7"), api.page("owner", MusicRequest(entity = list), 0).entries.map { it.id })
        assertEquals(listOf("yandex:9:7", "yandex:3:7"), api.page("owner", MusicRequest(entity = MusicEntity("7", "Album", MusicKind.ALBUMS)), 0).entries.map { it.id })
    }
    @Test fun playlistMixedReferencesAndBatchRepliesKeepOriginalOrder() = runBlocking {
        val api = YandexMusicApi(auth(this), MusicTransport { url, _, form ->
            if (url.endsWith("/tracks")) {
                assertEquals(listOf("with-positions" to "true", "track-ids" to "3:7", "track-ids" to "1:7"), form)
                """{"result":[${track(1)},${track(3)}]}"""
            } else """{"result":{"tracks":[{"id":3,"albumId":7},{"track":${track(2)}},{"id":1,"albumId":7}]}}"""
        })
        val result = api.page("owner", MusicRequest(entity = MusicEntity("4", "List", MusicKind.PLAYLISTS, "55")), 0)
        assertEquals(listOf("yandex:3:7", "yandex:2:7", "yandex:1:7"), result.entries.map { it.id })
    }
    @Test fun likedCollectionOnlyResolvesOnePageOfMetadata() = runBlocking {
        var requested = 0
        val rows = (1..75).joinToString(",") { """{"id":$it,"albumId":7}""" }
        val api = YandexMusicApi(auth(this), MusicTransport { url, _, form ->
            if (url.endsWith("/tracks")) {
                requested = form!!.count { it.first == "track-ids" }
                assertEquals("51:7", form.first { it.first == "track-ids" }.second)
                """{"result":[${track(51)}]}"""
            } else {
                assertTrue(url.contains("/users/123/likes/tracks"))
                """{"result":{"library":{"tracks":[$rows]}}}"""
            }
        })
        val result = api.page("owner", MusicRequest(collection = true), 1)
        assertEquals(25, requested); assertNull(result.nextPage)
    }
    @Test fun artistAlbumPagerControlsNextPage() = runBlocking {
        val api = YandexMusicApi(auth(this), MusicTransport { url, _, _ ->
            assertTrue(url.contains("/artists/5/direct-albums?page=1&page-size=50&sort-by=year"))
            """{"result":{"pager":{"total":101,"perPage":50},"albums":[{"id":7,"title":"Album"}]}}"""
        })
        assertEquals(2, api.page("owner", MusicRequest(kind = MusicKind.ALBUMS, entity = MusicEntity("5", "Artist", MusicKind.ARTISTS)), 1).nextPage)
    }
    @Test fun artistPopularTracksKeepServerOrder() = runBlocking {
        val api = YandexMusicApi(auth(this), MusicTransport { url, _, _ ->
            assertTrue(url.endsWith("/artists/5/brief-info"))
            """{"result":{"artist":{"id":5,"name":"Artist"},"popularTracks":[${track(9)},${track(2)}],"albums":[]}}"""
        })
        val page = api.page("owner", MusicRequest(entity = MusicEntity("5", "Artist", MusicKind.ARTISTS)), 0)
        assertEquals(listOf("yandex:9:7", "yandex:2:7"), page.entries.map { it.id }); assertNull(page.nextPage)
    }
    @Test fun streamRejectsPreviewAndSendsNoOAuthToInfoServer() = runBlocking {
        val api = YandexMusicApi(auth(this), MusicTransport { url, token, _ ->
            if (url.endsWith("download-info")) {
                assertEquals("fixture-token", token)
                """{"result":[{"codec":"mp3","bitrateInKbps":999,"preview":true,"downloadInfoUrl":"https://evil.example/x"},{"codec":"mp3","bitrateInKbps":320,"downloadInfoUrl":"https://storage.yandex.net/info"}]}"""
            } else {
                assertEquals("https://storage.yandex.net/info", url); assertNull(token)
                "<download-info><host>storage.yandex.net</host><path>/abc.mp3</path><ts>123</ts><s>salt</s></download-info>"
            }
        })
        val result = api.stream("owner", "yandex:1:7")
        assertEquals("https://storage.yandex.net/get-mp3/" + java.security.MessageDigest.getInstance("MD5")
            .digest("XGRlBW9FXlekgbPrRHuSiAabc.mp3salt".toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) } + "/123/abc.mp3", result)
    }
    @Test fun previewOnlyAndUntrustedXmlAreRejected() = runBlocking {
        val api = YandexMusicApi(auth(this), MusicTransport { _, _, _ -> """{"result":[{"codec":"mp3","preview":true}]}""" })
        assertEquals(MusicFailure.UNAVAILABLE, (runCatching { api.stream("owner", "yandex:1") }.exceptionOrNull() as MusicException).failure)
        assertTrue(runCatching { YandexMusicApi.buildDirectLink("<!DOCTYPE root [<!ENTITY x SYSTEM 'file:///secret'>]><root>&x;</root>") }.isFailure)
        assertFalse(isYandexMediaUrl("https://storage.yandex.net.evil.example/info"))
        assertFalse(isYandexMediaUrl("https://user:password@storage.yandex.net/info"))
        assertTrue(runCatching { YandexMusicApi.secureUrl("file:///secret") }.isFailure)
    }
    @Test fun directLinkPreservesHexTimestampFromLiveYandexResponse() {
        // Live public XML for Titanik, 2026-09-12: ts=1a093e33038. 1.x treats it as text.
        for (ts in listOf("1a093e33038", "0001A093E33038")) {
            val xml = "<download-info><host>api.music.yandex.net</host><path>/abc.mp3</path><ts>$ts</ts><s>salt</s></download-info>"
            assertEquals("https://api.music.yandex.net/get-mp3/2f148641ff189e7401af984377ed413d/$ts/abc.mp3", YandexMusicApi.buildDirectLink(xml))
        }
    }
    @Test fun defaultAudioSelectionMatchesLegacyAutoIncludingOtherCodecs() = runBlocking {
        for ((variants, expected) in listOf(
            """{"codec":"aac","bitrateInKbps":192,"downloadInfoUrl":"https://storage.yandex.net/aac"}""" to "aac",
            """{"codec":"aac","bitrateInKbps":320,"downloadInfoUrl":"https://storage.yandex.net/aac"},{"codec":"mp3","bitrateInKbps":320,"downloadInfoUrl":"https://storage.yandex.net/mp3"}""" to "mp3",
            """{"codec":"aac","bitrateInKbps":320,"downloadInfoUrl":"https://storage.yandex.net/aac"},{"codec":"mp3","bitrateInKbps":192,"downloadInfoUrl":"https://storage.yandex.net/mp3"}""" to "aac"
        )) {
            var fetched = false
            val api = YandexMusicApi(auth(this), MusicTransport { url, token, _ ->
                if (url.endsWith("download-info")) """{"result":[$variants]}""" else {
                    assertEquals("https://storage.yandex.net/$expected", url); assertNull(token); fetched = true
                    "<download-info><host>storage.yandex.net</host><path>/abc.mp3</path><ts>1a093e33038</ts><s>salt</s></download-info>"
                }
            })
            assertTrue(api.stream("owner", "yandex:1:7").contains("/1a093e33038/abc.mp3")); assertTrue(fetched)
        }
    }
    @Test fun opaqueTimestampCannotChangeUriStructure() {
        for (ts in listOf("", "../a", "a/b", "a?x=1", "a#x", "a%2fb", "a b")) {
            val xml = "<download-info><host>storage.yandex.net</host><path>/abc.mp3</path><ts>$ts</ts><s>salt</s></download-info>"
            assertTrue(runCatching { YandexMusicApi.buildDirectLink(xml) }.isFailure)
        }
    }
    @Test fun transientHtmlErrorsAreClassifiedBeforeParsingAndRedirectsDoNotLeakOAuth() = runBlocking {
        for ((code, expected) in listOf(503 to MusicFailure.NETWORK, 429 to MusicFailure.NETWORK, 403 to MusicFailure.ACCESS, 404 to MusicFailure.UNAVAILABLE, 302 to MusicFailure.RESPONSE)) {
            val transport = HttpsMusicTransport { object : HttpsURLConnection(URL("https://api.music.yandex.net/test")) {
                override fun getResponseCode() = code
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun connect() = Unit
                override fun getCipherSuite() = "fixture"
                override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
                override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
            } }
            assertEquals(expected, (runCatching { transport.request("https://api.music.yandex.net/test", "fixture", null) }.exceptionOrNull() as MusicException).failure)
        }
        var opened = false
        val transport = HttpsMusicTransport { opened = true; error("should not open") }
        assertTrue(runCatching { transport.request("https://storage.yandex.net/test", "fixture", null) }.isFailure)
        assertFalse(opened)
    }
}
