package org.olcbox.app.vpn.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.olcbox.app.data.model.RoutingProfile
import org.olcbox.app.desktop.DesktopPaths
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

/**
 * Desktop port of Android's GeoAssetManager: makes sure xray-core's geoip.dat / geosite.dat are
 * present under `<appData>/geo/`, downloading them (following redirects) atomically into `.tmp`
 * files before replacing existing databases.
 */
internal object JvmGeoAssets {

    private const val GEOIP_FILE = "geoip.dat"
    private const val GEOSITE_FILE = "geosite.dat"
    private const val GEOIP_SOURCE_MARKER = ".geoip.source"
    private const val GEOSITE_SOURCE_MARKER = ".geosite.source"
    private const val MIN_DAT_BYTES = 50_000L
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 120_000
    private const val MAX_REDIRECTS = 8

    const val DEFAULT_GEOIP_URL = RoutingProfile.DEFAULT_GEOIP_URL
    const val DEFAULT_GEOSITE_URL = RoutingProfile.DEFAULT_GEOSITE_URL

    private val downloadLock = Any()
    @Volatile
    private var backgroundRefreshRunning = false

    data class DownloadResult(
        val success: Boolean,
        val bytes: Long = 0L,
        val error: String? = null,
    )

    /** Set by DesktopVpnManager while connected so downloads can ride the active VPN proxy. */
    @Volatile
    var activeProxy: Triple<String, Int, Pair<String, String>?>? = null

    fun assetDir(): File =
        DesktopPaths.appDataDir().resolve("geo").toFile().apply { if (!exists()) mkdirs() }

    fun hasAssets(): Boolean {
        val dir = assetDir()
        val ip = File(dir, GEOIP_FILE)
        val site = File(dir, GEOSITE_FILE)
        return ip.isFile && ip.length() >= MIN_DAT_BYTES && site.isFile && site.length() >= MIN_DAT_BYTES
    }

    private fun hasAssetsFor(ipUrl: String, siteUrl: String): Boolean {
        if (!hasAssets()) return false
        val dir = assetDir()
        val ipSrc = runCatching { File(dir, GEOIP_SOURCE_MARKER).readText().trim() }.getOrDefault("")
        val siteSrc = runCatching { File(dir, GEOSITE_SOURCE_MARKER).readText().trim() }.getOrDefault("")
        return ipSrc == ipUrl && siteSrc == siteUrl
    }

    private fun writeMarker(dir: File, markerName: String, url: String) {
        runCatching { File(dir, markerName).writeText(url) }
    }

    /**
     * Downloads both databases from [geoipUrl] / [geositeUrl] on [Dispatchers.IO]. When [httpProxyHost]
     * and [httpProxyPort] are provided (e.g. an active VPN session's HTTP proxy), tries downloading
     * through it first and falls back to direct connection on failure. Existing files remain intact
     * if any download fails.
     */
    suspend fun download(
        geoipUrl: String,
        geositeUrl: String,
        httpProxyHost: String? = null,
        httpProxyPort: Int = 0,
        proxyAuth: Pair<String, String>? = null,
    ): DownloadResult = withContext(Dispatchers.IO) {
        synchronized(downloadLock) {
            val dir = assetDir()
            val ipUrl = geoipUrl.ifBlank { DEFAULT_GEOIP_URL }
            val siteUrl = geositeUrl.ifBlank { DEFAULT_GEOSITE_URL }
            val proxy = if (!httpProxyHost.isNullOrBlank() && httpProxyPort in 1..65535) {
                Proxy(Proxy.Type.HTTP, InetSocketAddress(httpProxyHost, httpProxyPort))
            } else null

            val attempts: List<Pair<Proxy?, Pair<String, String>?>> = if (proxy != null) {
                listOf(proxy to proxyAuth, Proxy.NO_PROXY to null)
            } else {
                listOf(null to null) // use JVM default ProxySelector (honors system proxy if any)
            }

            var lastErr: Throwable? = null
            for ((p, auth) in attempts) {
                val res = runCatching {
                    val ipBytes = downloadTo(ipUrl, File(dir, GEOIP_FILE), p, auth)
                    writeMarker(dir, GEOIP_SOURCE_MARKER, ipUrl)
                    val siteBytes = downloadTo(siteUrl, File(dir, GEOSITE_FILE), p, auth)
                    writeMarker(dir, GEOSITE_SOURCE_MARKER, siteUrl)
                    DownloadResult(success = true, bytes = ipBytes + siteBytes)
                }
                if (res.isSuccess) return@synchronized res.getOrThrow()
                lastErr = res.exceptionOrNull()
            }
            DownloadResult(
                success = false,
                error = lastErr?.message ?: lastErr?.javaClass?.simpleName ?: "download failed",
            )
        }
    }

    /**
     * Non-blocking check for connect-time routing: returns true immediately when both `.dat` files
     * are already cached locally (and triggers a background refresh if their source URLs changed).
     * When missing, starts a single background download and returns false so the connect never stalls
     * for minutes waiting on GitHub before a VPN tunnel exists (the engine falls back cleanly to
     * sing-box / stripped geo selectors and picks up the databases on the next connect).
     */
    fun ensureAssets(geoipUrl: String, geositeUrl: String): Boolean {
        val ipUrl = geoipUrl.ifBlank { DEFAULT_GEOIP_URL }
        val siteUrl = geositeUrl.ifBlank { DEFAULT_GEOSITE_URL }
        if (hasAssetsFor(ipUrl, siteUrl)) return true
        startBackgroundRefresh(ipUrl, siteUrl)
        return hasAssets()
    }

    private fun startBackgroundRefresh(ipUrl: String, siteUrl: String) {
        if (backgroundRefreshRunning) return
        backgroundRefreshRunning = true
        val thread = Thread({
            try {
                synchronized(downloadLock) {
                    if (hasAssetsFor(ipUrl, siteUrl)) return@synchronized
                    val dir = assetDir()
                    runCatching {
                        downloadTo(ipUrl, File(dir, GEOIP_FILE), proxy = null, proxyAuth = null)
                        writeMarker(dir, GEOIP_SOURCE_MARKER, ipUrl)
                        downloadTo(siteUrl, File(dir, GEOSITE_FILE), proxy = null, proxyAuth = null)
                        writeMarker(dir, GEOSITE_SOURCE_MARKER, siteUrl)
                    }
                }
            } finally {
                backgroundRefreshRunning = false
            }
        }, "yptun-geo-refresh")
        thread.isDaemon = true
        thread.start()
    }

    private fun downloadTo(
        urlString: String,
        target: File,
        proxy: Proxy?,
        proxyAuth: Pair<String, String>?,
    ): Long {
        var current = urlString
        var redirects = 0
        var conn: HttpURLConnection? = null
        while (true) {
            val url = URL(current)
            val opened = if (proxy != null) url.openConnection(proxy) else url.openConnection()
            conn = (opened as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "olcbox-vpn")
                setRequestProperty("Accept", "application/octet-stream")
                if (proxy != null && proxyAuth != null && proxyAuth.first.isNotBlank()) {
                    val token = Base64.getEncoder()
                        .encodeToString("${proxyAuth.first}:${proxyAuth.second}".toByteArray(Charsets.UTF_8))
                    setRequestProperty("Proxy-Authorization", "Basic $token")
                }
            }
            val code = conn.responseCode
            if (code in intArrayOf(
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307, 308,
                )
            ) {
                val next = conn.getHeaderField("Location")
                conn.disconnect()
                require(!next.isNullOrBlank() && ++redirects <= MAX_REDIRECTS) { "bad redirect from $current" }
                current = URL(url, next).toString()
                continue
            }
            require(code in 200..299) { "HTTP $code for $current" }
            break
        }

        val c = requireNotNull(conn)
        val expectedLen = c.contentLengthLong
        val tmp = File(target.parentFile, "${target.name}.tmp")
        var total = 0L
        try {
            c.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        total += n
                    }
                }
            }
            require(total >= MIN_DAT_BYTES) { "${target.name} too small ($total bytes)" }
            if (expectedLen > 0) {
                require(total == expectedLen) { "${target.name} truncated ($total of $expectedLen bytes)" }
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return total
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        } finally {
            c.disconnect()
        }
    }
}
