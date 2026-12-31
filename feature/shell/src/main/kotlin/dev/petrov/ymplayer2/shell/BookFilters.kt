package dev.petrov.ymplayer2.shell

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.designsystem.prismFocus
import dev.petrov.ymplayer2.localization.*

internal val bookFilterSaver = listSaver<BookFilter, Int>(
    save = { listOf(it.order.ordinal, it.chapters.ordinal, it.year ?: 0) },
    restore = { BookFilter(BookOrder.entries[it[0]], ChapterFilter.entries[it[1]], it[2].takeIf { year -> year > 0 }) }
)

@Composable internal fun BookFilterDialog(filter: BookFilter, books: List<Audiobook>, dismiss: () -> Unit,
    apply: (BookFilter) -> Unit) {
    var value by rememberSaveable(stateSaver = bookFilterSaver) { mutableStateOf(filter) }
    val years = remember(books) { books.mapNotNull { it.year }.distinct().sortedDescending() }
    val count = remember(books, value) { value.apply(books).size }
    AlertDialog(onDismissRequest = dismiss, modifier = Modifier.testTag("books_filter_dialog"),
        title = { Text(tr(Msg.books_filter)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr(Msg.books_filter_info, count, books.size), style = MaterialTheme.typography.bodyMedium)
                BookHeading(tr(Msg.books_order))
                BookChoices(BookOrder.entries, value.order, { value = value.copy(order = it) }) {
                    tr(when (it) {
                        BookOrder.ORIGINAL -> Msg.books_original
                        BookOrder.POPULAR -> Msg.books_popular
                        BookOrder.NEWEST -> Msg.files_sort_newest
                        BookOrder.OLDEST -> Msg.files_sort_oldest
                        BookOrder.TITLE -> Msg.books_alphabetic
                    })
                }
                BookHeading(tr(Msg.books_chapters))
                BookChoices(ChapterFilter.entries, value.chapters, { value = value.copy(chapters = it) }) {
                    tr(when (it) {
                        ChapterFilter.ALL -> Msg.books_any
                        ChapterFilter.ONE -> Msg.books_one
                        ChapterFilter.MANY -> Msg.books_many
                    })
                }
                if (years.isNotEmpty()) {
                    BookHeading(tr(Msg.books_year))
                    BookChoices(listOf(null) + years, value.year, { value = value.copy(year = it) }) {
                        it?.toString() ?: tr(Msg.books_any)
                    }
                }
                TextButton({ value = BookFilter() }, Modifier.prismFocus().testTag("books_filter_reset")) {
                    Text(tr(Msg.msg_407f871778d3))
                }
            }
        }, confirmButton = {
            Button({ apply(value) }, Modifier.prismFocus().testTag("books_apply")) { Text(tr(Msg.msg_ef05d57959cf)) }
        }, dismissButton = {
            TextButton(dismiss, Modifier.prismFocus()) { Text(tr(Msg.msg_8fbe9b75cbdf)) }
        })
}

@Composable private fun <T> BookChoices(items: List<T>, selected: T, select: (T) -> Unit, text: (T) -> String) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in items) FilterChip(option == selected, { select(option) }, { Text(text(option)) },
            Modifier.prismFocus().testTag("books_choice_$option"))
    }
}
