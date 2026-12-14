package org.olcbox.app.ui.components

import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal actual object VkBrowserLogin {
    private val json = Json { ignoreUnknownKeys = true }

    actual fun isSupported(): Boolean = findChromiumExecutable() != null

    actual suspend fun login(): Result<VkBrowserSession> = withContext(Dispatchers.IO) {
        runCatching {
            val exe = findChromiumExecutable()
                ?: error("Не найден Chromium-браузер (Edge, Chrome, Chromium, Brave или Яндекс Браузер). Войдите вручную через Cookie ниже.")
            val debugPort = ServerSocket(0).use { it.localPort }
            val profileDir = Files.createTempDirectory("yptun-vk-login-").toFile()

            val cmd = listOf(
                exe.absolutePath,
                "--app=https://vk.com/",
                "--user-data-dir=${profileDir.absolutePath}",
                "--remote-debugging-port=$debugPort",
                "--remote-allow-origins=*",
                "--window-size=480,740",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-extensions",
                "--disable-sync",
                "--new-window",
            )
            val process = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .apply { redirectOutput(ProcessBuilder.Redirect.DISCARD) }
                .start()

            try {
                val http = HttpClient.newBuilder()
                    .proxy(HttpClient.Builder.NO_PROXY)
                    .connectTimeout(Duration.ofSeconds(3))
                    .build()

                val wsUrl = waitForDebugTarget(http, debugPort)
                    ?: error(
                        if (!process.isAlive) {
                            "Окно браузера закрылось до запуска отладчика (порт $debugPort)"
                        } else {
                            "Отладчик браузера не ответил на 127.0.0.1:$debugPort"
                        }
                    )

                val cdp = CdpSession.connect(http, wsUrl)
                try {
                    val ua = runCatching {
                        val evalResp = cdp.call(
                            "Runtime.evaluate",
                            buildJsonObject {
                                put("expression", "navigator.userAgent")
                                put("returnByValue", true)
                            }
                        )
                        evalResp["result"]?.jsonObject
                            ?.get("result")?.jsonObject
                            ?.get("value")?.jsonPrimitive?.contentOrNull
                            .orEmpty()
                    }.getOrDefault("")

                    while (!cdp.isClosed) {
                        val cookies = runCatching { fetchVkCookies(cdp) }.getOrNull() ?: break
                        if (hasRemixSid(cookies)) {
                            // Give VK a moment to finish writing redirect cookies across vk.com/vk.ru.
                            delay(500)
                            val finalCookies = runCatching { fetchVkCookies(cdp) }.getOrNull()
                                ?.takeIf { it.isNotBlank() } ?: cookies
                            return@runCatching VkBrowserSession(cookies = finalCookies, userAgent = ua)
                        }
                        delay(600)
                    }
                    error("Окно авторизации закрыто до завершения входа (cookie remixsid не получена)")
                } finally {
                    runCatching { cdp.call("Browser.close") }
                    cdp.close()
                }
            } finally {
                terminateProcess(process)
                runCatching { profileDir.deleteRecursively() }
            }
        }
    }

    private suspend fun waitForDebugTarget(
        http: HttpClient,
        port: Int,
    ): String? {
        val req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/json"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build()
        repeat(60) {
            val wsUrl = runCatching {
                val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
                if (resp.statusCode() == 200) {
                    val arr = json.parseToJsonElement(resp.body()).jsonArray
                    arr.firstNotNullOfOrNull { el ->
                        val obj = el.jsonObject
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull
                        val url = obj["webSocketDebuggerUrl"]?.jsonPrimitive?.contentOrNull
                        if (type == "page" && !url.isNullOrBlank()) url else null
                    }
                } else null
            }.getOrNull()
            if (wsUrl != null) return wsUrl
            delay(250)
        }
        return null
    }

    private fun fetchVkCookies(cdp: CdpSession): String {
        val resp = cdp.call("Network.getAllCookies")
        val cookiesArr = resp["result"]?.jsonObject?.get("cookies")?.jsonArray ?: return ""
        val merged = linkedMapOf<String, String>()
        for (item in cookiesArr) {
            val c = item.jsonObject
            val domain = c["domain"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            if (!isVkDomain(domain)) continue
            val name = c["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val value = c["value"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (name.isNotEmpty() && value.isNotEmpty() && value != "deleted") {
                merged[name] = value
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun isVkDomain(domain: String): Boolean {
        val d = domain.trimStart('.')
        return d == "vk.com" || d.endsWith(".vk.com") ||
            d == "vk.ru" || d.endsWith(".vk.ru") ||
            d == "vk.me" || d.endsWith(".vk.me")
    }

    private fun hasRemixSid(cookieHeader: String): Boolean {
        if (cookieHeader.isBlank()) return false
        return cookieHeader.split(';').any { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) false
            else {
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                k == "remixsid" && v.isNotEmpty() && v != "deleted"
            }
        }
    }

    private fun terminateProcess(process: Process) {
        if (!process.isAlive) return
        runCatching {
            process.descendants().forEach { runCatching { it.destroy() } }
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.descendants().forEach { runCatching { it.destroyForcibly() } }
                process.destroyForcibly()
            }
        }
    }

    private fun findChromiumExecutable(): File? {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val candidates = when {
            os.contains("win") -> {
                val pf = System.getenv("ProgramFiles").orEmpty()
                val pf86 = System.getenv("ProgramFiles(x86)").orEmpty()
                val local = System.getenv("LocalAppData").orEmpty()
                listOfNotNull(
                    pf86.takeIf { it.isNotBlank() }?.let { "$it\\Microsoft\\Edge\\Application\\msedge.exe" },
                    pf.takeIf { it.isNotBlank() }?.let { "$it\\Microsoft\\Edge\\Application\\msedge.exe" },
                    pf.takeIf { it.isNotBlank() }?.let { "$it\\Google\\Chrome\\Application\\chrome.exe" },
                    pf86.takeIf { it.isNotBlank() }?.let { "$it\\Google\\Chrome\\Application\\chrome.exe" },
                    local.takeIf { it.isNotBlank() }?.let { "$it\\Google\\Chrome\\Application\\chrome.exe" },
                    pf.takeIf { it.isNotBlank() }?.let { "$it\\BraveSoftware\\Brave-Browser\\Application\\brave.exe" },
                    local.takeIf { it.isNotBlank() }?.let { "$it\\Yandex\\YandexBrowser\\Application\\browser.exe" },
                ).map(::File)
            }
            os.contains("mac") -> listOf(
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
                "/Applications/Chromium.app/Contents/MacOS/Chromium",
                "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser",
            ).map(::File)
            else -> {
                val names = listOf(
                    "google-chrome",
                    "google-chrome-stable",
                    "chromium",
                    "chromium-browser",
                    "microsoft-edge",
                    "microsoft-edge-stable",
                    "brave-browser",
                    "yandex-browser",
                )
                val pathDirs = System.getenv("PATH").orEmpty()
                    .split(File.pathSeparatorChar)
                    .filter { it.isNotBlank() } + listOf("/usr/bin", "/usr/local/bin", "/snap/bin")
                pathDirs.flatMap { dir -> names.map { name -> File(dir, name) } }
            }
        }
        return candidates.firstOrNull { it.isFile && it.canExecute() }
    }

    private class CdpSession private constructor(
        private val ws: WebSocket,
        private val pending: ConcurrentHashMap<Int, CompletableFuture<JsonObject>>,
        private val closedRef: java.util.concurrent.atomic.AtomicBoolean,
    ) {
        private val nextId = AtomicInteger(1)
        val isClosed: Boolean get() = closedRef.get()

        fun call(method: String, params: JsonObject? = null): JsonObject {
            val id = nextId.getAndIncrement()
            val fut = CompletableFuture<JsonObject>()
            pending[id] = fut
            val msg = buildJsonObject {
                put("id", id)
                put("method", method)
                if (params != null) put("params", params)
            }.toString()
            ws.sendText(msg, true).get(3, TimeUnit.SECONDS)
            return fut.get(5, TimeUnit.SECONDS)
        }

        fun close() {
            pending.values.forEach { it.cancel(true) }
            pending.clear()
            runCatching { ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(1, TimeUnit.SECONDS) }
            runCatching { ws.abort() }
        }

        companion object {
            fun connect(http: HttpClient, wsUrl: String): CdpSession {
                val pending = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()
                val closedRef = java.util.concurrent.atomic.AtomicBoolean(false)
                val buf = StringBuilder()
                val listener = object : WebSocket.Listener {
                    override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                        buf.append(data)
                        if (last) {
                            val raw = buf.toString()
                            buf.setLength(0)
                            runCatching {
                                val obj = json.parseToJsonElement(raw).jsonObject
                                val id = obj["id"]?.jsonPrimitive?.intOrNull
                                if (id != null) {
                                    pending.remove(id)?.complete(obj)
                                }
                            }
                        }
                        webSocket.request(1)
                        return null
                    }

                    override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                        closedRef.set(true)
                        val ex = IllegalStateException("CDP closed: $statusCode $reason")
                        pending.values.forEach { it.completeExceptionally(ex) }
                        pending.clear()
                        return null
                    }

                    override fun onError(webSocket: WebSocket, error: Throwable) {
                        closedRef.set(true)
                        pending.values.forEach { it.completeExceptionally(error) }
                        pending.clear()
                    }
                }
                val ws = http.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .buildAsync(URI.create(wsUrl), listener)
                    .get(5, TimeUnit.SECONDS)
                return CdpSession(ws, pending, closedRef)
            }
        }
    }
}
