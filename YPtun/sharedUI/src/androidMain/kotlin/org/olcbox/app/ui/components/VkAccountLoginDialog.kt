package org.olcbox.app.ui.components

import android.app.Activity
import android.content.Intent
import android.webkit.CookieManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.olcbox.app.data.model.AppBehaviorSettings
import org.olcbox.app.vpn.data.KEY_ANDROID_APP_BEHAVIOR
import org.olcbox.app.vpn.data.vpnPrefDataStore

@Composable
fun VkAccountLoginDialog(
    disclaimerAccepted: Boolean = true,
    onAcceptDisclaimer: () -> Unit = {},
    onDismiss: () -> Unit,
    onAuthenticated: (cookies: String, userAgent: String) -> Unit,
) {
    val context = LocalContext.current
    var accepted by remember(disclaimerAccepted) { mutableStateOf(disclaimerAccepted) }
    var launched by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val cookies = result.data?.getStringExtra(VkLoginActivity.EXTRA_COOKIES).orEmpty()
            val ua = result.data?.getStringExtra(VkLoginActivity.EXTRA_USER_AGENT).orEmpty()
            if (cookies.isNotBlank()) {
                onAuthenticated(cookies, ua)
            } else {
                onDismiss()
            }
        } else {
            onDismiss()
        }
    }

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

    LaunchedEffect(accepted) {
        if (accepted && !launched) {
            launched = true
            launcher.launch(Intent(context, VkLoginActivity::class.java))
        }
    }
}

@Composable
internal actual fun VkTurnAccountCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by context.vpnPrefDataStore.data.collectAsState(initial = null)
    val json = remember { Json { ignoreUnknownKeys = true; encodeDefaults = true } }
    val behavior = remember(prefs) {
        val raw = prefs?.get(KEY_ANDROID_APP_BEHAVIOR)
        if (raw.isNullOrBlank()) AppBehaviorSettings()
        else runCatching { json.decodeFromString(AppBehaviorSettings.serializer(), raw) }.getOrDefault(AppBehaviorSettings())
    }
    var showDialog by remember { mutableStateOf(false) }

    fun saveSession(cookies: String, ua: String) {
        scope.launch {
            context.vpnPrefDataStore.edit { p ->
                val cur = p[KEY_ANDROID_APP_BEHAVIOR]
                    ?.let { runCatching { json.decodeFromString(AppBehaviorSettings.serializer(), it) }.getOrNull() }
                    ?: AppBehaviorSettings()
                val updated = cur.copy(vkAccountCookies = cookies, vkAccountUserAgent = ua)
                p[KEY_ANDROID_APP_BEHAVIOR] = json.encodeToString(AppBehaviorSettings.serializer(), updated)
            }
        }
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
                text = "Аккаунт VK (freeturn / qWDTT / Turnable)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (loggedIn) {
                    "Вход в VK выполнен ✓ — используется для получения TURN-ключей."
                } else {
                    "Если анонимный вход в звонок отключён VK, войдите в аккаунт VK перед подключением."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showDialog = true }) {
                    Text(if (loggedIn) "Обновить вход VK" else "Войти в VK")
                }
                if (loggedIn) {
                    OutlinedButton(onClick = {
                        runCatching { CookieManager.getInstance().removeAllCookies(null) }
                        saveSession("", "")
                    }) {
                        Text("Выйти")
                    }
                }
            }
        }
    }

    if (showDialog) {
        VkAccountLoginDialog(
            disclaimerAccepted = behavior.vkAuthDisclaimerAccepted,
            onAcceptDisclaimer = {
                scope.launch {
                    context.vpnPrefDataStore.edit { p ->
                        val cur = p[KEY_ANDROID_APP_BEHAVIOR]
                            ?.let { runCatching { json.decodeFromString(AppBehaviorSettings.serializer(), it) }.getOrNull() }
                            ?: AppBehaviorSettings()
                        p[KEY_ANDROID_APP_BEHAVIOR] = json.encodeToString(
                            AppBehaviorSettings.serializer(),
                            cur.copy(vkAuthDisclaimerAccepted = true),
                        )
                    }
                }
            },
            onDismiss = { showDialog = false },
            onAuthenticated = { cookies, ua ->
                showDialog = false
                saveSession(cookies, ua)
            },
        )
    }
}
