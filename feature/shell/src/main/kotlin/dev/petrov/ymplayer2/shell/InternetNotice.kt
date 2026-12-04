package dev.petrov.ymplayer2.shell

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import dev.petrov.ymplayer2.core.*
import dev.petrov.ymplayer2.designsystem.SkinIcon
import dev.petrov.ymplayer2.designsystem.prismFocus
import dev.petrov.ymplayer2.designsystem.skin.UiIcon
import dev.petrov.ymplayer2.localization.trMessage

@Composable internal fun InternetNotice(connection: InternetConnection?, onReconnect: (Boolean) -> Unit) {
    if (connection == null) return
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reconnect by rememberUpdatedState(onReconnect)
    val check = remember(connection, lifecycle) { InternetCheck(connection, scope, {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) reconnect(it)
    }) }
    DisposableEffect(check) { onDispose(check::close) }
    val status by check.state.collectAsStateWithLifecycle()
    if (status != InternetStatus.CONNECTED) BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("internet_notice")) {
        if (status == InternetStatus.WAITING) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("internet_waiting"))
        else {
            val message = trMessage("Отсутствует интернет")
            val retry = trMessage("Повторить подключение")
            val messageStyle = MaterialTheme.typography.bodyMedium
            val buttonStyle = MaterialTheme.typography.labelLarge
            val measure = rememberTextMeasurer()
            val showRetryLabel = with(LocalDensity.current) {
                val messageWidth = measure.measure(message, messageStyle, maxLines = 1).size.width.toDp()
                val buttonWidth = measure.measure(retry, buttonStyle, maxLines = 1).size.width.toDp() + 20.dp
                messageWidth + maxOf(64.dp, buttonWidth) + 8.dp <= maxWidth
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(message, Modifier.weight(1f).testTag("internet_message"), style = messageStyle,
                    color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val button = Modifier.prismFocus().testTag("internet_retry")
                if (showRetryLabel) {
                    OutlinedButton(check::retry, button, contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Text(retry, style = buttonStyle, maxLines = 1)
                    }
                } else {
                    IconButton(check::retry, button) { SkinIcon(UiIcon.REFRESH, retry) }
                }
            }
        }
    }
}
