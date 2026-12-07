package org.olcbox.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp

private fun normalizeCookieInput(raw: String): String {
    var s = raw.trim()
    if (s.startsWith("cookie:", ignoreCase = true)) {
        s = s.substringAfter(':').trim()
    }
    return s.lines().joinToString("; ") { it.trim().trimEnd(';') }.trim()
}

@Composable
fun VkAccountLoginDialog(
    initialCookies: String,
    initialUserAgent: String,
    disclaimerAccepted: Boolean = true,
    onAcceptDisclaimer: () -> Unit = {},
    onDismiss: () -> Unit,
    onSave: (cookies: String, userAgent: String) -> Unit,
    onClear: () -> Unit,
) {
    var accepted by remember(disclaimerAccepted) { mutableStateOf(disclaimerAccepted) }
    if (!accepted) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Предупреждение") },
            text = {
                Text(
                    "Используя авторизацию через аккаунт VK (freeturn, qWDTT, Turnable), вы действуете на свой страх и риск.\n\n" +
                        "Мы не несём ответственности за возможные блокировки аккаунтов, ограничения доступа и любые санкции со стороны VK."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    accepted = true
                    onAcceptDisclaimer()
                }) {
                    Text("Понятно, продолжить")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Отмена")
                }
            },
        )
        return
    }

    val uriHandler = LocalUriHandler.current
    var cookies by remember(initialCookies) { mutableStateOf(initialCookies) }
    var userAgent by remember(initialUserAgent) { mutableStateOf(initialUserAgent) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Аккаунт VK") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Используется ядрами freeturn, qWDTT и Turnable для подключения к звонкам VK. " +
                        "Откройте vk.com, войдите в аккаунт и вставьте заголовок Cookie (с remixsid=...) из DevTools браузера.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { runCatching { uriHandler.openUri("https://vk.com") } },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Открыть vk.com в браузере")
                }
                OutlinedTextField(
                    value = cookies,
                    onValueChange = { cookies = it },
                    label = { Text("VK Cookie (remixsid=...)") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = userAgent,
                    onValueChange = { userAgent = it },
                    label = { Text("User-Agent (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(normalizeCookieInput(cookies), userAgent.trim()) },
                enabled = normalizeCookieInput(cookies).isNotBlank(),
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initialCookies.isNotBlank()) {
                    TextButton(onClick = onClear) {
                        Text("Выйти", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Отмена")
                }
            }
        },
    )
}
