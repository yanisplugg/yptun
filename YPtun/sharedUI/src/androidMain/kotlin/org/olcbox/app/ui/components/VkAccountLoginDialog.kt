package org.olcbox.app.ui.components

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Message
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.olcbox.app.data.model.AppBehaviorSettings
import org.olcbox.app.vpn.data.KEY_ANDROID_APP_BEHAVIOR
import org.olcbox.app.vpn.data.vpnPrefDataStore

private val VK_COOKIE_ORIGINS = listOf(
    "https://vk.com",
    "https://vk.ru",
    "https://m.vk.com",
    "https://m.vk.ru",
    "https://login.vk.ru",
    "https://login.vk.com",
    "https://id.vk.com",
    "https://id.vk.ru",
)

private fun collectVkCookies(): String {
    val cm = CookieManager.getInstance()
    cm.flush()
    val merged = linkedMapOf<String, String>()
    for (origin in VK_COOKIE_ORIGINS) {
        val raw = cm.getCookie(origin).orEmpty()
        for (part in raw.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                merged[name] = value
            }
        }
    }
    return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

private fun hasVkSessionCookie(cookieHeader: String): Boolean {
    if (cookieHeader.isBlank()) return false
    val keys = cookieHeader.split(';')
        .mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null
            else {
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty() && v != "deleted") k else null
            }
        }
        .toSet()
    // Only remixsid marks an authenticated VK session (remixnsid can be issued before full login).
    return "remixsid" in keys
}

private fun handleNonHttpVkUrl(view: WebView?, rawUrl: String?): Boolean {
    val url = rawUrl?.trim().orEmpty()
    if (url.isEmpty()) return false
    val lower = url.lowercase()
    if (lower.startsWith("http://") || lower.startsWith("https://")) return false
    if (lower.startsWith("intent://")) {
        val fallback = Regex("(?:^|;)S\\.browser_fallback_url=([^;]+)").find(url)?.groupValues?.getOrNull(1)
            ?.let { Uri.decode(it) }
        if (!fallback.isNullOrBlank() && (fallback.startsWith("http://") || fallback.startsWith("https://"))) {
            view?.loadUrl(fallback)
        }
    }
    // Block vk://, vkid://, intent://, etc. so WebView stays on the web login flow instead of ERR_UNKNOWN_URL_SCHEME.
    return true
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VkAccountLoginDialog(
    disclaimerAccepted: Boolean = true,
    onAcceptDisclaimer: () -> Unit = {},
    onDismiss: () -> Unit,
    onAuthenticated: (cookies: String, userAgent: String) -> Unit,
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

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var captured by remember { mutableStateOf(false) }

    fun finishIfReady(force: Boolean) {
        if (captured) return
        val wv = webViewRef ?: return
        val cookies = collectVkCookies()
        if (force && cookies.isNotBlank() || hasVkSessionCookie(cookies)) {
            captured = true
            val ua = runCatching { wv.settings.userAgentString }.getOrDefault("")
            onAuthenticated(cookies, ua)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(0.95f),
            shape = MaterialTheme.shapes.large,
            tonalElevation = 3.dp,
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Вход в аккаунт VK",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { finishIfReady(force = true) }) {
                        Icon(Icons.Rounded.Check, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Готово")
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
                    }
                }
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(true)
                            settings.userAgentString = settings.userAgentString
                                .replace("; wv)", ")")
                                .replace("; wv;", ";")
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            webChromeClient = object : WebChromeClient() {
                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?,
                                ): Boolean {
                                    val targetUrl = view?.hitTestResult?.extra
                                    if (!targetUrl.isNullOrBlank() && !handleNonHttpVkUrl(view, targetUrl)) {
                                        view.loadUrl(targetUrl)
                                        return false
                                    }
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                    val temp = WebView(ctx).apply {
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
                                                val u = request?.url?.toString()
                                                if (!u.isNullOrBlank() && !handleNonHttpVkUrl(this@apply, u)) {
                                                    this@apply.loadUrl(u)
                                                }
                                                destroy()
                                                return true
                                            }
                                        }
                                    }
                                    transport.webView = temp
                                    resultMsg.sendToTarget()
                                    return true
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    return handleNonHttpVkUrl(view, request?.url?.toString())
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    finishIfReady(force = false)
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    finishIfReady(force = false)
                                }
                            }
                            webViewRef = this
                            loadUrl("https://m.vk.com/")
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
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
