package org.olcbox.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.olcbox.app.vpn.desktop.JvmVpnSettings

@Composable
internal actual fun VkTurnAccountCard() {
    var behavior by remember { mutableStateOf(JvmVpnSettings.loadAppBehavior()) }
    var showDialog by remember { mutableStateOf(false) }

    fun saveSession(cookies: String, ua: String) {
        val updated = JvmVpnSettings.loadAppBehavior().copy(
            vkAccountCookies = cookies,
            vkAccountUserAgent = ua,
        )
        JvmVpnSettings.saveAppBehavior(updated)
        behavior = updated
    }

    val loggedIn = behavior.hasVkAccountSession()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Аккаунт VK (freeturn / qWDTT)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (loggedIn) {
                    "Сессия VK сохранена ✓ — используется для получения TURN-ключей."
                } else {
                    "Если анонимный вход в звонок отключён VK, укажите Cookie аккаунта VK."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showDialog = true }) {
                    Text(if (loggedIn) "Настроить VK" else "Войти в VK (Cookie)")
                }
                if (loggedIn) {
                    OutlinedButton(onClick = { saveSession("", "") }) {
                        Text("Выйти")
                    }
                }
            }
        }
    }

    if (showDialog) {
        VkAccountLoginDialog(
            initialCookies = behavior.vkAccountCookies,
            initialUserAgent = behavior.vkAccountUserAgent,
            disclaimerAccepted = behavior.vkAuthDisclaimerAccepted,
            onAcceptDisclaimer = {
                val updated = JvmVpnSettings.loadAppBehavior().copy(vkAuthDisclaimerAccepted = true)
                JvmVpnSettings.saveAppBehavior(updated)
                behavior = updated
            },
            onDismiss = { showDialog = false },
            onSave = { cookies, ua ->
                showDialog = false
                saveSession(cookies, ua)
            },
            onClear = {
                showDialog = false
                saveSession("", "")
            },
        )
    }
}
