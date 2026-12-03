package dev.petrov.ymplayer2.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class RadioListKind { ALL, FAVOURITES, CITY, GENRE, SEARCH }

data class RadioListSource(val kind: RadioListKind, val value: String = "") {
    val region: String? get() = value.takeIf { kind == RadioListKind.CITY }
    suspend fun page(api: RadioApi, profile: String, cursor: String?) = when (kind) {
        RadioListKind.ALL -> api.stations(null, cursor)
        RadioListKind.FAVOURITES -> api.favourites(profile, null, cursor)
        RadioListKind.CITY -> api.city(value, cursor)
        RadioListKind.GENRE -> api.genre(value, null, cursor)
        RadioListKind.SEARCH -> api.search(value, null, cursor)
    }
}

internal fun RadioCatalogState.listSource(favourites: Boolean = false): RadioListSource = when {
    favourites -> RadioListSource(RadioListKind.FAVOURITES)
    query.isNotBlank() -> RadioListSource(RadioListKind.SEARCH, query.trim())
    tab == RadioTab.CITIES && filter != null -> RadioListSource(RadioListKind.CITY, filter.slug)
    tab == RadioTab.GENRES && filter != null -> RadioListSource(RadioListKind.GENRE, filter.slug)
    else -> RadioListSource(RadioListKind.ALL)
}

/** Retains the station list selected for listening while the user browses another screen. */
data class RadioLineup(val source: RadioListSource, val stations: List<RadioStation>, val index: Int, val cursor: String?,
    val loop: Boolean = false) {
    val canPrevious get() = step(-1) != null || needsFavouriteTail
    val canNext get() = step(1) != null || cursor != null
    val needsFavouriteTail get() = loop && source.kind == RadioListKind.FAVOURITES && cursor != null && index <= 0

    fun aligned(station: RadioStation?): RadioLineup {
        if (station == null) return copy(index = -1)
        val exact = stations.indexOfFirst { it.slug == station.slug && it.streamSlug == station.streamSlug }
        return copy(index = if (exact >= 0) exact else stations.indexOfFirst { it.slug == station.slug })
    }

    fun step(direction: Int): Int? {
        if (stations.isEmpty() || direction == 0) return null
        if (index < 0) return if (direction > 0) 0 else stations.lastIndex.takeUnless { needsFavouriteTail }
        val target = index + direction.compareTo(0)
        if (target in stations.indices) return target
        if (!loop || cursor != null || stations.size < 2) return null
        return if (direction > 0) 0 else stations.lastIndex
    }

    suspend fun loadNextPage(api: RadioApi, profile: String): RadioLineup {
        val visited = mutableSetOf(cursor)
        var lineup = this
        repeat(MAX_PAGES_WITHOUT_PROGRESS) {
            currentCoroutineContext().ensureActive()
            val page = source.page(api, profile, lineup.cursor)
            val stations = lineup.stations + page.stations
            val rows = if (source.kind == RadioListKind.FAVOURITES) stations.distinctBy { it.slug }
                else stations.distinctBy { it.slug to it.streamSlug }
            val next = page.cursor?.takeIf { page.hasNext && it.isNotBlank() && visited.add(it) }
            lineup = lineup.copy(stations = rows, cursor = next)
            if (next == null || rows.size > this.stations.size) return lineup
        }
        return lineup.copy(cursor = null)
    }

    private companion object {
        const val MAX_PAGES_WITHOUT_PROGRESS = 5
    }
}

internal fun RadioCatalogState.browseLineup(): RadioLineup {
    val useFavourites = tab == RadioTab.COLLECTION && query.isBlank() && collectionFavourites
    val rows = if (useFavourites) favourites else stations
    val next = if (useFavourites) favouritesCursor.takeIf { favouritesHaveNext } else cursor.takeIf { hasNext }
    return RadioLineup(listSource(useFavourites), rows, -1, next, loop = true)
}
