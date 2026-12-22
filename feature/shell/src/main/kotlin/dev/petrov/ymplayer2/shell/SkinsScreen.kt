package dev.petrov.ymplayer2.shell

import dev.petrov.ymplayer2.localization.*

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.petrov.ymplayer2.designsystem.*
import dev.petrov.ymplayer2.designsystem.skin.*

@Composable internal fun SkinsScreen(repository: SkinRepository, import: () -> Unit) {
    val state by repository.state.collectAsStateWithLifecycle()
    var remove by remember { mutableStateOf<SkinChoice?>(null) }
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val selected = if (state.preview == null) state.background else state.previewBackground
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("skins_list"),
            contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text(tr(Msg.msg_6dd43bf971fd), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(tr(Msg.msg_de13383c3766, state.active.name), Modifier.testTag("skin_active"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.issue?.let { item { Text(trMessage(it), Modifier.testTag("skin_issue"), color = MaterialTheme.colorScheme.error) } }
            item {
                Text(tr(Msg.skin_backdrop), style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (pattern in listOf(null) + Backdrop.entries) {
                        val label = when (pattern) {
                            null -> Msg.skin_default_bg
                            Backdrop.PLAIN -> Msg.skin_plain
                            Backdrop.AURORA -> Msg.skin_aurora
                            Backdrop.WAVES -> Msg.skin_waves
                            Backdrop.WEAVE -> Msg.skin_weave
                            Backdrop.GRID -> Msg.skin_grid
                        }
                        FilterChip(selected == pattern, { repository.previewBackground(pattern) },
                            { Text(tr(label)) }, Modifier.prismFocus().testTag("skin_bg_${pattern?.name ?: "default"}"))
                    }
                }
            }
            items(state.choices, key = { it.skin.id }) { choice ->
                val colors = if (dark) choice.skin.dark else choice.skin.light
                val chosen = state.displayed.id == choice.skin.id
                OutlinedCard(onClick = { repository.preview(choice.skin.id) },
                    modifier = Modifier.fillMaxWidth().prismFocus().testTag("skin_choose_${choice.skin.id}"),
                    colors = CardDefaults.outlinedCardColors(containerColor = colors.background, contentColor = colors.onBackground)) {
                    Row(Modifier.fillMaxWidth().skinBackground(choice.skin.backdrop, colors).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(24.dp).background(colors.primary, CircleShape))
                        Text(choice.skin.name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        if (choice.removable && choice.skin.id != state.active.id)
                            TextButton({ remove = choice }, Modifier.prismFocus().testTag("skin_remove_${choice.skin.id}")) {
                                Text(tr(Msg.msg_be99b1361201), color = colors.primary)
                            }
                        if (chosen) SkinIcon(UiIcon.CHECK, tr(Msg.msg_54b80039a9ec), tint = colors.primary)
                    }
                }
            }
            item { OutlinedButton(import, Modifier.fillMaxWidth().prismFocus().testTag("skin_import"), enabled = !state.busy) {
                SkinIcon(UiIcon.ADD, null)
                Spacer(Modifier.width(8.dp))
                Text(tr(Msg.msg_9065b44df928))
            } }
            item { OutlinedButton({ repository.preview("prism") }, Modifier.fillMaxWidth().prismFocus().testTag("skin_restore")) {
                Text(tr(Msg.msg_66c5d76f8451))
            } }
        }
        state.preview?.let { preview ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Text(tr(Msg.msg_c05d6b17ae05, preview.skin.name), fontWeight = FontWeight.Bold,
                    maxLines = 1, modifier = Modifier.testTag("skin_preview_name"))
                if (preview.removable) Text(listOf(preview.author, preview.description).filter { it.isNotBlank() }.joinToString(" · "),
                    maxLines = 2, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ repository.cancelPreview() }, Modifier.weight(1f).prismFocus().testTag("skin_cancel")) { Text(tr(Msg.msg_8fbe9b75cbdf)) }
                    Button({ repository.applyPreview() }, Modifier.weight(1f).prismFocus().testTag("skin_apply"), enabled = !state.busy) { Text(tr(Msg.msg_e15f960d93eb)) }
                }
            }
        }
    }
    remove?.let { choice -> AlertDialog(onDismissRequest = { remove = null }, title = { Text(tr(Msg.msg_f91135efb9aa, choice.skin.name)) }, text = { Text(tr(Msg.msg_d73874ba53a6)) },
        confirmButton = { TextButton({ repository.remove(choice.skin.id); remove = null }, Modifier.prismFocus()) { Text(tr(Msg.msg_be99b1361201)) } },
        dismissButton = { TextButton({ remove = null }, Modifier.prismFocus()) { Text(tr(Msg.msg_8fbe9b75cbdf)) } }) }
}
