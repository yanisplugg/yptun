package org.olcbox.app.ui.features.locations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Shared VPS management actions (restart backend / uninstall from VPS / close) for all server
 * install dialogs. FlowRow prevents horizontal clipping on narrow phone screens.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServerDialogDismissActions(
    running: Boolean,
    canManage: Boolean,
    succeeded: Boolean,
    onRestart: () -> Unit,
    onUninstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = org.olcbox.app.ui.i18n.LocalStrings.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TextButton(
            enabled = !running && canManage,
            onClick = onRestart,
        ) { Text(s.serverRestart) }
        TextButton(
            enabled = !running && canManage,
            onClick = onUninstall,
        ) {
            Text(
                s.serverUninstallVps,
                color = if (!running && canManage) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                }
            )
        }
        TextButton(onClick = onDismiss, enabled = !running) {
            Text(if (succeeded) s.serverClose else s.serverCancel)
        }
    }
}

internal fun CoroutineScope.launchServerAction(
    log: MutableList<String>,
    setRunning: (Boolean) -> Unit,
    setResult: (Result<String>?) -> Unit,
    block: suspend () -> Result<String>,
) {
    setRunning(true)
    setResult(null)
    log.clear()
    launch {
        val res = block()
        res.exceptionOrNull()?.let { log.add("ОШИБКА: ${it.message}") }
        setResult(res)
        setRunning(false)
    }
}
