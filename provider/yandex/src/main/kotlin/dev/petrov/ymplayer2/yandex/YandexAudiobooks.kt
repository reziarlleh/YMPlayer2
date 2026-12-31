package dev.petrov.ymplayer2.yandex

import dev.petrov.ymplayer2.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/** The book filter returns both editions and matching chapters, wrapped as podcasts/episodes. */
class YandexAudiobooks(private val music: YandexMusicApi) : AudiobookApi {
    override suspend fun browse(owner: BookOwner, genre: BookGenre?): AudiobookPage =
        music.account(owner.profileId) { token, uid ->
            if (uid != owner.accountId) throw MusicException(MusicFailure.SIGN_IN)
            val category = genre?.id ?: "AUDIOBOOKS_MENU"
            require(category.matches(CATEGORY_ID))
            withContext(Dispatchers.Default) {
                val page = music.api(token, "/non-music/category/$category") as JSONObject
                val genres = linkedMapOf<String, BookGenre>()
                val books = linkedMapOf<String, Audiobook>()
                for (block in page.getJSONArray("blocks").objects()) {
                    for (entry in block.optJSONArray("entities")?.objects().orEmpty()) {
                        val data = entry.optJSONObject("data") ?: continue
                        when (entry.optString("type")) {
                            "album" -> data.edition()?.let { books.putIfAbsent(it.id, it) }
                            "category" -> {
                                val id = data.text("categoryId")
                                // Most of the visible titles are baked into tiles. The text field can be U+2063.
                                val name = data.text("voiceTitle").ifBlank { data.text("title").trim('\u2063') }
                                if (id.matches(CATEGORY_ID) && name.isNotBlank()) genres[id] = BookGenre(id, name)
                            }
                        }
                    }
                }
                if (books.isEmpty() && genres.isEmpty()) throw MusicException(MusicFailure.RESPONSE)
                AudiobookPage(books.values.toList(), genres = genres.values.toList())
            }
        }

    override suspend fun recentlyPlayed(owner: BookOwner, page: Int): RecentBooksPage =
        music.account(owner.profileId) { token, uid ->
            if (uid != owner.accountId) throw MusicException(MusicFailure.SIGN_IN)
            require(page >= 0)
            val response = music.api(token, "/non-music/bookshelf/recently-played?page=$page&pageSize=20") as JSONObject
            val section = response.text("typeForFrom")
            if (section.isNotEmpty() && section != "bookshelf-recently-played") throw MusicException(MusicFailure.RESPONSE)
            val pager = response.optJSONObject("pager") ?: throw MusicException(MusicFailure.RESPONSE)
            val size = pager.optInt("perPage", -1)
            val total = pager.optLong("total", -1)
            if (pager.optInt("page", -1) != page || total < 0 || size < 0) throw MusicException(MusicFailure.RESPONSE)
            val rows = response.optJSONArray("entities")
            if (total == 0L && page == 0 && (rows == null || rows.length() == 0))
                return@account RecentBooksPage(emptyList())
            if (rows == null || size == 0 || rows.length() == 0) throw MusicException(MusicFailure.RESPONSE)
            val items = rows.objects().mapNotNull { row ->
                val track = row.optJSONObject("track")
                val album = row.optJSONObject("album")?.takeIf { it.isBook() }
                    ?: track?.optJSONArray("albums")?.objects()?.firstOrNull { it.isBook() }
                    ?: return@mapNotNull null // Podcasts can share this endpoint with audiobooks.
                val book = album.edition() ?: return@mapNotNull null
                val raw = track?.optString("id")?.bookTrackId()?.takeIf { it.matches(EDITION_ID) }
                RecentBook(book, raw?.let { "yandex:$it:${book.id}" }, track?.text("title").orEmpty(),
                    ((track?.optLong("durationMs") ?: 0L) / 1000L).toInt().coerceAtLeast(0))
            }
            RecentBooksPage(items, (page + 1).takeIf { (page + 1L) * size < total })
        }

    override suspend fun shelf(owner: BookOwner): List<Audiobook> =
        music.account(owner.profileId) { token, uid ->
            if (uid != owner.accountId) throw MusicException(MusicFailure.SIGN_IN)
            val result = linkedMapOf<String, Audiobook>()
            var page = 0
            var received = 0L
            var expectedTotal: Long? = null
            while (true) {
                val response = music.api(token, "/non-music/bookshelf/liked?page=$page&pageSize=50") as JSONObject
                // A missing page must never be interpreted as permission to delete offline books.
                val section = response.text("typeForFrom")
                if (section.isNotEmpty() && section != "bookshelf-liked") throw MusicException(MusicFailure.RESPONSE)
                val pager = response.optJSONObject("pager") ?: throw MusicException(MusicFailure.RESPONSE)
                val total = pager.optLong("total", -1)
                val perPage = pager.optInt("perPage", -1)
                val entities = response.optJSONArray("entities")
                val count = entities?.length() ?: 0
                if (pager.optInt("page", -1) != page || total < 0 || perPage < 0 ||
                    (expectedTotal != null && total != expectedTotal)) throw MusicException(MusicFailure.RESPONSE)
                // Yandex omits entities and reports perPage = 0 for an authenticated empty shelf.
                if (total == 0L && page == 0 && count == 0 && (entities != null ||
                        section == "bookshelf-liked" && response.isNull("entities"))) break
                if (entities == null || count == 0 || perPage == 0 ||
                    count.toLong() != minOf(perPage.toLong(), total - received)) throw MusicException(MusicFailure.RESPONSE)
                expectedTotal = total
                for (i in 0 until count) {
                    val row = entities.optJSONObject(i) ?: throw MusicException(MusicFailure.RESPONSE)
                    val album = row.optJSONObject("album") ?: row.optJSONObject("track")
                        ?.optJSONArray("albums")?.objects()?.firstOrNull { it.isBook() }
                        ?: throw MusicException(MusicFailure.RESPONSE)
                    val edition = album.edition() ?: throw MusicException(MusicFailure.RESPONSE)
                    result.putIfAbsent(edition.id, edition)
                }
                received += count
                if (received == total) break
                if (++page > 200) throw MusicException(MusicFailure.NO_PROGRESS)
            }
            result.values.toList()
        }

    override suspend fun favorite(owner: BookOwner, id: String, add: Boolean) {
        require(id.matches(EDITION_ID))
        music.account(owner.profileId) { token, uid ->
            if (uid != owner.accountId) throw MusicException(MusicFailure.SIGN_IN)
            // The account's shelf uses the single-edition like endpoints. Both are POSTs without a body.
            val action = if (add) "add?album-id=$id" else "$id/remove"
            val result = music.api(token, "/users/$uid/likes/albums/$action", form = emptyList())
            if (result != "ok") throw MusicException(MusicFailure.RESPONSE)
        }
    }

    override suspend fun books(owner: BookOwner, query: String, page: Int): AudiobookPage =
        music.account(owner.profileId) { token, uid ->
            if (uid != owner.accountId) throw MusicException(MusicFailure.SIGN_IN)
            require(page in 0..1000)
            val text = URLEncoder.encode(query.trim().take(200).ifBlank { "Аудиокниги" }, "UTF-8")
            val path = "/search/instant/mixed?type=podcast&filter=book&page=$page&pageSize=40&text=$text"
            withContext(Dispatchers.Default) {
                val response = music.api(token, path) as JSONObject
                val rows = response.getJSONArray("results").objects()
                val editions = rows.mapNotNull { row ->
                    val item = when (row.optString("type")) {
                        "podcast" -> row.optJSONObject("podcast")
                        "podcast_episode" -> row.optJSONObject("podcast_episode")
                            ?.optJSONArray("albums")?.objects()?.firstOrNull { it.isBook() }
                        else -> null
                    }
                    item?.edition()
                }.distinctBy(Audiobook::id)
                val more = rows.isNotEmpty() && !response.optBoolean("lastPage", true)
                AudiobookPage(editions, if (more) page + 1 else null)
            }
        }

    override suspend fun chapters(owner: BookOwner, id: String): AudiobookDetails =
        music.account(owner.profileId) { token, uid ->
            if (uid != owner.accountId) throw MusicException(MusicFailure.SIGN_IN)
            require(id.matches(EDITION_ID))
            withContext(Dispatchers.Default) {
                val chapters = linkedMapOf<String, Track>()
                var page = 0
                var first: JSONObject? = null
                do {
                    val path = "/albums/$id/with-tracks?page=$page&page-size=100"
                    val album = music.api(token, path) as JSONObject
                    if (album.optString("id") != id || !album.isBook()) throw MusicException(MusicFailure.RESPONSE)
                    if (first == null) first = album
                    val volumes = album.getJSONArray("volumes")
                    val previous = chapters.size
                    for (volume in 0 until volumes.length()) {
                        for (item in volumes.getJSONArray(volume).objects()) {
                            val track = music.decodeTrack(item, album) ?: continue
                            // A chapter may also belong to a compilation. Keep the edition selected by the user.
                            val key = "yandex:${item.getString("id")}:$id"
                            chapters[key] = track.copy(id = key, albumId = id, album = album.text("title"),
                                available = track.available && (album.optBoolean("available", true) ||
                                    album.optBoolean("availablePartially")))
                        }
                    }
                    val pager = album.optJSONObject("pager") ?: break
                    if (pager.optInt("page", page) != page) throw MusicException(MusicFailure.RESPONSE)
                    val perPage = pager.optInt("perPage", 100)
                    if (perPage < 1 || (page + 1L) * perPage >= pager.optLong("total", 0)) break
                    if (chapters.size == previous || ++page > 100) throw MusicException(MusicFailure.NO_PROGRESS)
                } while (true)
                val album = checkNotNull(first)
                val book = album.edition() ?: throw MusicException(MusicFailure.RESPONSE)
                if (chapters.isEmpty()) throw MusicException(MusicFailure.UNAVAILABLE)
                val options = album.optJSONArray("availableForOptions")
                AudiobookDetails(book.copy(chapterCount = maxOf(book.chapterCount, chapters.size)), chapters.values.toList(),
                    album.text("shortDescription", 2000).ifBlank { album.text("description", 2000) },
                    options != null && (0 until options.length()).any { options.optString(it) == "bookmate" })
            }
        }

    internal fun editionOf(album: JSONObject) = album.edition()

    private fun JSONObject.edition(): Audiobook? {
        if (!isBook()) return null
        val id = optString("id").takeIf { it.matches(EDITION_ID) } ?: return null
        val title = text("title").ifBlank { return null }
        val credits = optJSONArray("artists")?.objects().orEmpty().map { it.text("name") }
            .filter(String::isNotBlank).distinct().joinToString(", ").take(500)
        val cover = text("coverUri", 2048).ifBlank { optJSONObject("cover")?.text("uri", 2048).orEmpty() }
        val artwork = cover.takeIf(String::isNotBlank)?.let {
            runCatching { YandexMusicApi.secureUrl(it.replace("%%", "400x400")) }.getOrNull()
        }
        return Audiobook(id, title, credits, artwork, optInt("trackCount").coerceAtLeast(0),
            optInt("year").takeIf { it in 1..9999 }, optLong("likesCount").coerceAtLeast(0))
    }

    private fun JSONObject.text(name: String, limit: Int = 500) =
        (opt(name) as? String)?.trim()?.take(limit).orEmpty()

    private companion object {
        val EDITION_ID = Regex("[0-9]{1,30}")
        val CATEGORY_ID = Regex("[A-Za-z0-9_-]{1,120}")
    }
}

internal fun JSONObject.isBook(): Boolean = when (optString("type").ifBlank { optString("albumType") }
    .lowercase().replace('_', '-')) {
    "audiobook", "audio-book", "fairy-tale" -> true
    else -> false
}

internal fun JSONObject.isBookResult(): Boolean {
    val item = optJSONObject("track") ?: this
    return item.isBook() || item.optJSONObject("album")?.isBook() == true ||
        item.optJSONArray("albums")?.objects()?.any { it.isBook() } == true
}
