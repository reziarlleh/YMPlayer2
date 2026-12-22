package dev.petrov.ymplayer2.shell

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.petrov.ymplayer2.designsystem.*
import dev.petrov.ymplayer2.localization.trMessage
import kotlin.math.roundToInt

@Composable internal fun InterfaceScaleScreen(close: () -> Unit) {
    val scale = LocalInterfaceScale.current ?: return
    val percent = scale.percent
    // Only the controls stay stationary while the real player changes under the slider.
    CompositionLocalProvider(LocalDensity provides (LocalUnscaledDensity.current ?: LocalDensity.current),
        LocalConfiguration provides (LocalUnscaledConfiguration.current ?: LocalConfiguration.current)) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp).testTag("scale_editor")) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ scale.preview(percent - 10) }, Modifier.prismFocus().testTag("scale_decrease"),
                        enabled = percent > InterfaceScalePreferences.MIN) { Text("−") }
                    Slider(percent.toFloat(), { scale.preview(it.roundToInt()) },
                        Modifier.weight(1f).prismFocus().horizontalSliderNavigation { scale.preview(percent + it * 10) }
                            .testTag("scale_slider"), valueRange = 50f..200f, steps = 14)
                    TextButton({ scale.preview(percent + 10) }, Modifier.prismFocus().testTag("scale_increase"),
                        enabled = percent < InterfaceScalePreferences.MAX) { Text("+") }
                    Text("$percent%", Modifier.width(68.dp).testTag("scale_value"), maxLines = 1)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({ scale.preview(100) }, Modifier.prismFocus().testTag("scale_reset")) { Text("100%") }
                    TextButton({ scale.cancel(); close() }, Modifier.prismFocus().testTag("scale_cancel")) { Text(trMessage("Отмена")) }
                    Button({ scale.applyPreview(); close() }, Modifier.prismFocus().testTag("scale_apply")) { Text(trMessage("Применить")) }
                }
            }
        }
    }
}
