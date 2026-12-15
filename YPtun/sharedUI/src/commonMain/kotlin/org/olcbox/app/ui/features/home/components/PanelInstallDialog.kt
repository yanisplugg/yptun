package org.olcbox.app.ui.features.home.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.olcbox.app.GeneratedAppInfo
import org.olcbox.app.ui.components.SettingsChoiceChips
import org.olcbox.app.ui.features.locations.components.SshAuthFields
import org.olcbox.app.vpn.panel.PanelInstallOptions
import org.olcbox.app.vpn.panel.PanelInstallResult
import org.olcbox.app.vpn.panel.rememberPanelServerInstaller

/**
 * Диалог установки и открытия Панели YPtun (Docker + веб-интерфейс + агент нод) на Debian/Ubuntu VPS.
 * Устанавливает версию панели, соответствующую версии клиента (GeneratedAppInfo.VERSION),
 * а в разделе артефактов панели доступны автозагрузка ядер с GitHub.
 */
@Composable
internal fun PanelInstallDialog(
    onDismiss: () -> Unit,
) {
    val installer = rememberPanelServerInstaller()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current

    var ip by remember { mutableStateOf("") }
    var sshPort by remember { mutableStateOf("22") }
    var login by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var usePrivateKey by remember { mutableStateOf(false) }
    var privateKey by remember { mutableStateOf("") }
    var keyPassphrase by remember { mutableStateOf("") }
    var panelPort by remember { mutableStateOf("8081") }
    var exposePublicly by remember { mutableStateOf(false) }
    var panelUrl by remember { mutableStateOf("") }
    var adminUser by remember { mutableStateOf("admin") }
    var adminPassword by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<PanelInstallResult?>(null) }
    val logs = remember { mutableStateListOf<String>() }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Панель YPtun (v${GeneratedAppInfo.VERSION})") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Разворачивает Docker-контейнер Панели YPtun на Debian/Ubuntu VPS. " +
                        "В самой панели в разделе «Серверные части» можно в 1 клик загрузить ядра с GitHub под версию клиента ${GeneratedAppInfo.VERSION}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val done = result
                if (done != null) {
                    Text(
                        "Панель установлена (ветка/тег: ${done.installedRef}).",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "Админка: ${done.adminUrl}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        "SSH-туннель (если без домена):\n${done.sshTunnelCmd}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { clipboard.setText(AnnotatedString(done.sshTunnelCmd)) }) {
                            Text("Копировать SSH")
                        }
                        TextButton(onClick = { runCatching { uriHandler.openUri(done.adminUrl) } }) {
                            Text("Открыть панель")
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = ip,
                            onValueChange = { ip = it },
                            label = { Text("IP или домен VPS") },
                            placeholder = { Text("203.0.113.7") },
                            singleLine = true,
                            enabled = !running,
                            modifier = Modifier.weight(2f),
                        )
                        OutlinedTextField(
                            value = sshPort,
                            onValueChange = { sshPort = it },
                            label = { Text("SSH") },
                            singleLine = true,
                            enabled = !running,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedTextField(
                        value = login,
                        onValueChange = { login = it.trim() },
                        label = { Text("Логин SSH") },
                        singleLine = true,
                        enabled = !running,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SshAuthFields(
                        useKey = usePrivateKey,
                        onUseKeyChange = { usePrivateKey = it },
                        password = password,
                        onPasswordChange = { password = it },
                        privateKey = privateKey,
                        onPrivateKeyChange = { privateKey = it },
                        passphrase = keyPassphrase,
                        onPassphraseChange = { keyPassphrase = it },
                        enabled = !running,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = panelPort,
                            onValueChange = { v -> panelPort = v.filter(Char::isDigit) },
                            label = { Text("Порт панели") },
                            singleLine = true,
                            enabled = !running,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = panelUrl,
                            onValueChange = { panelUrl = it },
                            label = { Text("Домен / URL (опц.)") },
                            placeholder = { Text("https://panel.example.org") },
                            singleLine = true,
                            enabled = !running,
                            modifier = Modifier.weight(2f),
                        )
                    }
                    Text(
                        "Доступ к панели:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SettingsChoiceChips(
                        options = listOf(
                            false to "Localhost (SSH / Proxy)",
                            true to "По IP / домену (0.0.0.0)",
                        ),
                        selected = exposePublicly,
                    ) { if (!running) exposePublicly = it }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = adminUser,
                            onValueChange = { adminUser = it },
                            label = { Text("Логин админа") },
                            singleLine = true,
                            enabled = !running,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = adminPassword,
                            onValueChange = { adminPassword = it },
                            label = { Text("Пароль админа") },
                            singleLine = true,
                            enabled = !running,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1.3f),
                        )
                    }
                }

                if (logs.isNotEmpty()) {
                    HorizontalDivider()
                    logs.takeLast(12).forEach { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                error?.let { msg ->
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            if (result != null) {
                TextButton(onClick = onDismiss) { Text("Готово") }
            } else {
                TextButton(
                    enabled = !running,
                    onClick = {
                        val parsedPort = sshPort.trim().toIntOrNull() ?: 22
                        val parsedPanelPort = panelPort.trim().toIntOrNull() ?: 8081
                        error = null
                        logs.clear()
                        running = true
                        scope.launch {
                            val res = installer.install(
                                PanelInstallOptions(
                                    host = ip.trim(),
                                    sshPort = parsedPort,
                                    sshUser = login.trim().ifEmpty { "root" },
                                    sshPassword = if (usePrivateKey) "" else password,
                                    sshPrivateKey = if (usePrivateKey) privateKey else "",
                                    panelPort = parsedPanelPort,
                                    exposePublicly = exposePublicly,
                                    panelUrl = panelUrl.trim(),
                                    adminUser = adminUser.trim().ifEmpty { "admin" },
                                    adminPassword = adminPassword,
                                ),
                                onLog = { line -> logs.add(line) },
                            )
                            running = false
                            res.onSuccess { result = it }
                                .onFailure { error = it.message ?: "Ошибка установки панели" }
                        }
                    },
                ) {
                    if (running) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Установка…")
                    } else {
                        Text("Установить панель")
                    }
                }
            }
        },
        dismissButton = {
            if (result == null) {
                TextButton(enabled = !running, onClick = onDismiss) { Text("Отмена") }
            }
        },
    )
}
