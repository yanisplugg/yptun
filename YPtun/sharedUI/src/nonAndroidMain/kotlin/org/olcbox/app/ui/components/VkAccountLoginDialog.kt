package org.olcbox.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
    val scope = rememberCoroutineScope()
    val browserSupported = remember { VkBrowserLogin.isSupported() }
    var browserJob by remember { mutableStateOf<Job?>(null) }
    var browserError by remember { mutableStateOf<String?>(null) }
    var cookies by remember(initialCookies) { mutableStateOf(initialCookies) }
    var userAgent by remember(initialUserAgent) { mutableStateOf(initialUserAgent) }
    val browserRunning = browserJob != null

    AlertDialog(
        onDismissRequest = {
            browserJob?.cancel()
            onDismiss()
        },
        title = { Text("Аккаунт VK") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Используется ядрами freeturn, qWDTT и Turnable для подключения к звонкам VK. " +
                        "Войдите через мини-браузер (cookie сохранится автоматически) или вставьте Cookie вручную.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (browserSupported) {
                    Button(
                        enabled = !browserRunning,
                        onClick = {
                            browserError = null
                            browserJob = scope.launch {
                                val res = VkBrowserLogin.login()
                                browserJob = null
                                res.onSuccess { session ->
                                    cookies = session.cookies
                                    if (session.userAgent.isNotBlank()) {
                                        userAgent = session.userAgent
                                    }
                                    onSave(session.cookies, session.userAgent.ifBlank { userAgent.trim() })
                                }.onFailure { err ->
                                    if (err !is kotlinx.coroutines.CancellationException) {
                                        browserError = err.message ?: "Не удалось выполнить вход через браузер"
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (browserRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Ожидание входа в окне VK…")
                        } else {
                            Text("Войти через мини-браузер")
                        }
                    }
                    if (browserRunning) {
                        Text(
                            "Войдите в VK в открывшемся окне — после входа оно закроется автоматически.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    browserError?.let { err ->
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                OutlinedButton(
                    enabled = !browserRunning,
                    onClick = { runCatching { uriHandler.openUri("https://vk.com") } },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Открыть vk.com в обычном браузере")
                }
                OutlinedTextField(
                    value = cookies,
                    onValueChange = { cookies = it },
                    enabled = !browserRunning,
                    label = { Text("VK Cookie (remixsid=...)") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = userAgent,
                    onValueChange = { userAgent = it },
                    enabled = !browserRunning,
                    label = { Text("User-Agent (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(normalizeCookieInput(cookies), userAgent.trim()) },
                enabled = !browserRunning && normalizeCookieInput(cookies).isNotBlank(),
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initialCookies.isNotBlank() && !browserRunning) {
                    TextButton(onClick = onClear) {
                        Text("Выйти", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = {
                    browserJob?.cancel()
                    onDismiss()
                }) {
                    Text("Отмена")
                }
            }
        },
    )
}
