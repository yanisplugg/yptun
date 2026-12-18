package org.olcbox.app.vpn.ios

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.olcbox.app.data.model.EngineType
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.TrafficSettings
import org.olcbox.app.ios.IosCoreBridge
import platform.Foundation.NSData
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.closeFile
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.seekToEndOfFile
import platform.Foundation.writeData
import platform.Foundation.NSURL
import platform.NetworkExtension.NEDNSOverHTTPSSettings
import platform.NetworkExtension.NEDNSOverTLSSettings
import platform.NetworkExtension.NEDNSSettings
import platform.NetworkExtension.NEIPv4Route
import platform.NetworkExtension.NEIPv4Settings
import platform.NetworkExtension.NEIPv6Route
import platform.NetworkExtension.NEIPv6Settings
import platform.NetworkExtension.NEPacketTunnelNetworkSettings
import platform.NetworkExtension.NEPacketTunnelProvider
import kotlin.coroutines.resume
import kotlin.random.Random

/**
 * What the app hands the extension for one connect, written to the App Group container right before
 * `startVPNTunnel` — so a start from iOS Settings / Control Center reuses the last choice.
 */
@Serializable
data class IosTunnelRequest(
    val location: LocationConfig,
    val deviceId: String,
)

/**
 * The packet-tunnel extension's Kotlin half. Swift's PacketTunnelProvider owns only what Kotlin can't
 * reach from a non-Mac build: the gomobile cores ([IosCoreBridge]) and hev-socks5-tunnel. Everything
 * else — picking and starting the cores, the tunnel's addresses/routes/DNS, the bridge config — is here.
 *
 * Topology = Android's: every engine leaves a SOCKS5 on 127.0.0.1:[SOCKS_PORT]; hev reads the utun and
 * feeds it into that SOCKS, answering DNS itself from a mapped pool (mapdns) so names reach the core.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosTunnelSession(
    private val core: IosCoreBridge,
    private val provider: NEPacketTunnelProvider,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = IosEngineController(core) { log(it) }
    private var watchdog: Job? = null
    private var reloadJob: Job? = null
    private var engineType: EngineType? = null

    /** The hev-socks5-tunnel YAML running now; [reload] can only swap cores that fit the same bridge. */
    private var bridgeConfig: String? = null

    /**
     * Proxy mode: the HTTP port the device's proxy settings must point at, 0 in TUN mode. Swift reads
     * it after [start] reports success with an empty bridge config and applies NEProxySettings itself.
     */
    var httpProxyPort: Int = 0
        private set

    /**
     * Starts the cores and applies the tunnel settings; [completion] gets the hev-socks5-tunnel YAML to
     * run, or an error text (then nothing is left running).
     */
    fun start(completion: (hevConfig: String?, error: String?) -> Unit) {
        openLogSession()
        startLogPump()
        scope.launch {
            val result = runCatching {
                val request = IosSharedStore.readText(REQUEST_FILE)
                    ?.let { json.decodeFromString(IosTunnelRequest.serializer(), it) }
                    ?: error("Нет активной локации — выберите её в приложении")
                val location = request.location.normalized()
                val vkAuthReady = runCatching {
                    val b = IosSharedStore.loadAppBehavior()
                    b.vkAuthEnabled && b.vkAuthToken.isNotBlank()
                }.getOrDefault(false)
                check(location.isComplete(vkAuthReady)) { "Локация настроена не полностью" }
                log("Connecting ${location.displayName()} (engine=${location.engine})")

                val user = ""
                val pass = ""
                withTimeout(28_000) {
                    engine.start(location, SOCKS_PORT, user, pass, request.deviceId)
                }
                engineType = location.engine

                val traffic = IosSharedStore.loadTraffic()

                // Proxy mode: no packets are captured, so there is no bridge to run and no routes to
                // install — the app tells the system to send proxy-aware traffic to the core's own HTTP
                // listener instead. An empty bridge config is how Swift is told to take that path. The
                // engine reports 0 when its exit is a bare SOCKS listener with no HTTP in front of it
                // (Stealth, MasterDNS without a proxy); then this falls back to the normal tunnel rather
                // than raising one that carries nothing.
                httpProxyPort = engine.httpProxyPort

                val bypassLan = IosSharedStore.loadRouting().bypassLan
                applyNetworkSettings(traffic.mtu, bypassLan, location)
                log("Tunnel settings applied (mtu=${traffic.mtu}, bypassLan=$bypassLan)")
                bridgeConfigFor(location, traffic, user, pass).also { bridgeConfig = it }
            }
            result.onSuccess {
                startWatchdog()
                completion(it, null)
            }.onFailure {
                val rawMsg = it.message ?: "Не удалось подключиться"
                val message = if (it is kotlinx.coroutines.TimeoutCancellationException) {
                    "Таймаут подключения: сервер не ответил за 28 сек"
                } else {
                    rawMsg
                }
                log("Connect failed: $message")
                IosSharedStore.writeText(ERROR_FILE, message)
                engine.stopAll()
                completion(null, message)
            }
        }
    }

    fun stop() {
        log("Stopping (session #${IosSharedStore.readText(SESSION_COUNT_FILE)?.trim().orEmpty()})")
        reloadJob?.cancel()
        watchdog?.cancel()
        engine.stopAll()
        scope.cancel()
    }

    /**
     * Hot-reloads the tunnel session with a newly requested location without tearing down the
     * system NEPacketTunnelProvider adapter.
     */
    fun reload(completion: (error: String?) -> Unit) {
        log("Reloading tunnel session for new location...")
        reloadJob?.cancel()
        reloadJob = scope.launch {
            val request = runCatching {
                IosSharedStore.readText(REQUEST_FILE)
                    ?.let { json.decodeFromString(IosTunnelRequest.serializer(), it) }
            }.getOrNull()
            val nextLocation = request?.location?.normalized()
            // hev keeps running across a reload, so its UDP mode / IPv6 / timeouts must suit the new
            // engine too (a TCP-only core behind a UDP-capable bridge loses all UDP, and vice versa).
            // Otherwise leave everything as it is and let the app restart the tunnel.
            val vkAuthReadyReload = runCatching {
                val b = IosSharedStore.loadAppBehavior()
                b.vkAuthEnabled && b.vkAuthToken.isNotBlank()
            }.getOrDefault(false)
            if (nextLocation != null && nextLocation.isComplete(vkAuthReadyReload) &&
                bridgeConfigFor(nextLocation, IosSharedStore.loadTraffic(), "", "") != bridgeConfig
            ) {
                log("Switch to engine=${nextLocation.engine} needs a new bridge — full restart")
                completion(RELOAD_NEEDS_RESTART)
                return@launch
            }
            val result = runCatching {
                watchdog?.cancel()
                engine.stopAll()
                IosNet.awaitLocalPortClosed(SOCKS_PORT, 1500)

                val next = request ?: error("Нет активной локации — выберите её в приложении")
                val location = next.location.normalized()
                check(location.isComplete(vkAuthReadyReload)) { "Локация настроена не полностью" }
                log("Switching to ${location.displayName()} (engine=${location.engine})")

                val user = ""
                val pass = ""
                withTimeout(5_000) {
                    engine.start(location, SOCKS_PORT, user, pass, next.deviceId)
                }
                engineType = location.engine

                val traffic = IosSharedStore.loadTraffic()
                httpProxyPort = engine.httpProxyPort

                val bypassLan = IosSharedStore.loadRouting().bypassLan
                applyNetworkSettings(traffic.mtu, bypassLan, location)
                log("Tunnel settings applied for ${location.displayName()}")
            }
            result.onSuccess {
                startWatchdog()
                completion(null)
            }.onFailure {
                val rawMsg = it.message ?: "Не удалось переключить сервер"
                val message = if (it is kotlinx.coroutines.TimeoutCancellationException) {
                    "Таймаут подключения: сервер не ответил за 5 сек"
                } else {
                    rawMsg
                }
                log("Reload failed: $message")
                IosSharedStore.writeText(ERROR_FILE, message)
                completion(message)
                // The old core is already gone: a tunnel left up now swallows every packet with nothing
                // behind it. Close it, the same as a failed start or a core the watchdog finds dead.
                engine.stopAll()
                provider.cancelTunnelWithError(null)
            }
        }
    }

    /**
     * Opens the log for one tunnel session.
     *
     * It used to be wiped on every connect, which erased the one piece of evidence that matters when
     * the tunnel keeps coming back by itself: whether the previous session ended with a "Stopping"
     * line (the user or the app asked for it) or simply stopped mid-sentence (iOS killed the
     * extension — over its memory budget, say — and restarted it). Now the file is only cleared once
     * it gets large, and each session opens with a numbered banner, so a restart loop is plainly
     * visible in the log sheet. sing-box appends to this same file, which is why the banner is
     * written before the cores start.
     */
    private fun openLogSession() {
        if (IosSharedStore.fileSize(LOG_FILE) > MAX_LOG_BYTES) IosSharedStore.writeText(LOG_FILE, "")
        val session = (IosSharedStore.readText(SESSION_COUNT_FILE)?.trim()?.toIntOrNull() ?: 0) + 1
        IosSharedStore.writeText(SESSION_COUNT_FILE, session.toString())
        val buildVersion = platform.Foundation.NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleVersion") as? String ?: "unknown"
        val shortVersion = platform.Foundation.NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "unknown"
        log("===== tunnel session #$session (build $buildVersion, v$shortVersion) =====")
    }

    /**
     * App → extension request/response (NETunnelProviderSession.sendProviderMessage): "status" returns
     * the pending VK captcha URL (empty when none); "wdtt-captcha:<token>" hands a solved WDTT captcha
     * to the core.
     */
    fun handleAppMessage(message: String): String = when {
        message == "status" -> engine.pendingCaptchaUrl
        message.startsWith("wdtt-captcha:") -> {
            core.wdttPushCaptcha(message.removePrefix("wdtt-captcha:"))
            ""
        }
        else -> ""
    }

    private suspend fun applyNetworkSettings(mtu: Int, bypassLan: Boolean, location: LocationConfig) {
        val extraExcludedIps = mutableListOf<String>()
        var remoteAddr = TUN_IPV4_REMOTE

        // For MasterDNS: resolvers MUST bypass the tunnel, otherwise outgoing DNS queries to the resolver
        // loop back into utun and cause an instant deadlock!
        if (location.engine == EngineType.MasterDns) {
            location.masterDns?.resolverList()?.forEach { endpoint ->
                val host = endpoint.substringBeforeLast(':').trim().removePrefix("[").removeSuffix("]")
                if (host.isNotEmpty()) {
                    if (host.matches(Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$"""))) {
                        extraExcludedIps.add(host)
                        if (remoteAddr == TUN_IPV4_REMOTE) {
                            remoteAddr = host
                        }
                    } else {
                        val resolved = core.resolveHostIpv4(host)
                        resolved.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { ip ->
                            extraExcludedIps.add(ip)
                            if (remoteAddr == TUN_IPV4_REMOTE) {
                                remoteAddr = ip
                            }
                        }
                    }
                }
            }
            log("MasterDNS resolver bypass IPs: ${extraExcludedIps.distinct().joinToString()}")
        }

        // For OpenFlux: carrier hosts (Mail.ru, Cups, Yandex, OneMe) MUST bypass the tunnel, otherwise the
        // underlying collaborative WebSocket connection gets trapped in utun and causes an instant deadlock!
        if (location.engine == EngineType.OpenFlux) {
            val docUrl = location.openFlux?.docUrl.orEmpty()
            val transport = location.openFlux?.transport.orEmpty().lowercase()
            val candidateHosts = mutableListOf<String>()
            val hostFromUrl = docUrl.substringAfter("://").substringBefore('/').substringBefore(':').trim()
            if (hostFromUrl.isNotEmpty()) candidateHosts.add(hostFromUrl)
            if (docUrl.contains("mail.ru", ignoreCase = true) || transport == "mailru") {
                candidateHosts.add("cloud.mail.ru")
                candidateHosts.add("docs.datacloudmail.ru")
                candidateHosts.add("datacloudmail.ru")
            } else if (docUrl.contains("cups.online", ignoreCase = true) || transport == "cupsonline") {
                candidateHosts.add("cups.online")
            } else if (docUrl.contains("oneme", ignoreCase = true) || transport == "oneme") {
                candidateHosts.add("ws-api.oneme.ru")
                candidateHosts.add("web.max.ru")
                candidateHosts.add("oneme.ru")
            } else if (docUrl.contains("yandex", ignoreCase = true) || transport == "yandex" || transport == "vyandex") {
                candidateHosts.add("docs.yandex.ru")
                candidateHosts.add("volga.yandex.ru")
                candidateHosts.add("disk.yandex.ru")
                candidateHosts.add("push.yandex.ru")
                candidateHosts.add("doc.yandex.net")
            }
            candidateHosts.distinct().forEach { host ->
                if (host.matches(Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$"""))) {
                    extraExcludedIps.add(host)
                    if (remoteAddr == TUN_IPV4_REMOTE) {
                        remoteAddr = host
                    }
                } else {
                    val resolved = core.resolveHostIpv4(host)
                    resolved.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { ip ->
                        extraExcludedIps.add(ip)
                        if (remoteAddr == TUN_IPV4_REMOTE) {
                            remoteAddr = ip
                        }
                    }
                }
            }
            log("OpenFlux carrier bypass IPs: ${extraExcludedIps.distinct().joinToString()}")
        }

        // For VkTurn (CSQTT, WDTT, freeturn): carrier hosts (VK, OKCDN, OK.ru) and peer IP MUST bypass
        // the tunnel, otherwise the underlying TURN relay and peer UDP packets loop back into utun and cause an instant deadlock!
        if (location.engine == EngineType.VkTurn) {
            val vk = location.vkturn
            val candidateHosts = mutableListOf<String>()
            // 1. Peer endpoint (first candidate so remoteAddr becomes the peer IP)
            val csqttPeer = vk?.csqttPeer.orEmpty().substringBeforeLast(':').trim().removePrefix("[").removeSuffix("]")
            if (csqttPeer.isNotEmpty()) candidateHosts.add(csqttPeer)
            val wdttPeer = vk?.wdttPeer.orEmpty().substringBeforeLast(':').trim().removePrefix("[").removeSuffix("]")
            if (wdttPeer.isNotEmpty()) candidateHosts.add(wdttPeer)
            val freeturnUri = vk?.uri.orEmpty()
            if (freeturnUri.isNotEmpty()) {
                val host = freeturnUri.substringAfter("://").substringBefore('/').substringBefore(':').trim()
                if (host.isNotEmpty()) candidateHosts.add(host)
            }
            vk?.extraFreeturnUris?.forEach { extraUri ->
                val host = extraUri.substringAfter("://").substringBefore('/').substringBefore(':').trim()
                if (host.isNotEmpty()) candidateHosts.add(host)
            }
            // 2. Explicit TURN override hosts if configured
            val csqttTurnHost = vk?.csqtt?.turnHost.orEmpty().trim()
            if (csqttTurnHost.isNotEmpty()) candidateHosts.add(csqttTurnHost)
            val wdttTurnHost = vk?.wdttPlus?.turnHost.orEmpty().trim()
            if (wdttTurnHost.isNotEmpty()) candidateHosts.add(wdttTurnHost)

            // 3. VK Calls and TURN control infrastructure
            candidateHosts.add("calls.okcdn.ru")
            candidateHosts.add("turn.okcdn.ru")
            candidateHosts.add("turn-msk.okcdn.ru")
            candidateHosts.add("turn-spb.okcdn.ru")
            candidateHosts.add("api.vk.me")
            candidateHosts.add("api.vk.com")
            candidateHosts.add("vk.com")
            candidateHosts.add("login.vk.ru")
            candidateHosts.add("api.vk.ru")
            candidateHosts.add("id.vk.ru")
            candidateHosts.add("vk.ru")
            candidateHosts.add("api.ok.ru")
            candidateHosts.add("ok.ru")
            candidateHosts.add("okcdn.ru")

            // 4. DNS resolvers used by VK-TURN cores prior to tunnel
            candidateHosts.add("77.88.8.8")
            candidateHosts.add("77.88.8.1")
            candidateHosts.add("1.1.1.1")
            candidateHosts.add("8.8.8.8")

            candidateHosts.distinct().forEach { host ->
                if (host.matches(Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$"""))) {
                    extraExcludedIps.add(host)
                    if (remoteAddr == TUN_IPV4_REMOTE) {
                        remoteAddr = host
                    }
                } else {
                    val resolved = core.resolveHostIpv4(host)
                    resolved.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { ip ->
                        extraExcludedIps.add(ip)
                        if (remoteAddr == TUN_IPV4_REMOTE) {
                            remoteAddr = ip
                        }
                    }
                }
            }
            log("VkTurn carrier & peer bypass IPs: ${extraExcludedIps.distinct().joinToString()}")
        }

        val settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress = remoteAddr)
        settings.setMTU(NSNumber(int = mtu))
        settings.setIPv4Settings(
            NEIPv4Settings(addresses = listOf(TUN_IPV4_ADDRESS), subnetMasks = listOf("255.255.255.0")).apply {
                setIncludedRoutes(listOf(NEIPv4Route.defaultRoute()))
                val excluded = mutableListOf<NEIPv4Route>()
                if (bypassLan) {
                    excluded.addAll(LAN_ROUTES.map { (addr, mask) -> NEIPv4Route(destinationAddress = addr, subnetMask = mask) })
                }
                extraExcludedIps.distinct().forEach { ip ->
                    excluded.add(NEIPv4Route(destinationAddress = ip, subnetMask = "255.255.255.255"))
                }
                if (excluded.isNotEmpty()) {
                    setExcludedRoutes(excluded)
                }
            }
        )
        // Always capture IPv6 so raw IPv6 can't leak past the tunnel; hev refuses it when IPv4 is
        // forced, which blackholes it instead.
        settings.setIPv6Settings(
            NEIPv6Settings(addresses = listOf(TUN_IPV6_ADDRESS), networkPrefixLengths = listOf(NSNumber(int = 126))).apply {
                setIncludedRoutes(listOf(NEIPv6Route.defaultRoute()))
            }
        )
        val traffic = IosSharedStore.loadTraffic()
        val rawRemoteDns = traffic.remoteDns.trim()
        val dnsSettings: NEDNSSettings = if (location.engine == EngineType.MasterDns) {
            NEDNSSettings(servers = listOf(MAPDNS_ADDRESS)).apply { setMatchDomains(listOf("")) }
        } else {
            createIosDnsSettings(rawRemoteDns)
        }
        settings.setDNSSettings(dnsSettings)
        val error = suspendCancellableCoroutine { cont ->
            provider.setTunnelNetworkSettings(settings) { err -> cont.resume(err?.localizedDescription) }
        }
        if (error != null) throw IllegalStateException("Не удалось применить настройки туннеля: $error")
    }

    private fun createIosDnsSettings(raw: String): NEDNSSettings {
        val s = raw.trim()
        if (s.isEmpty()) return NEDNSSettings(servers = listOf(MAPDNS_ADDRESS)).apply { setMatchDomains(listOf("")) }

        val scheme = s.substringBefore("://", "").lowercase()
        val hasScheme = s.contains("://")
        val rest = if (hasScheme) s.substringAfter("://") else s
        val authority = rest.substringBefore('/')
        val host = if (authority.startsWith("[")) authority.substringAfter('[').substringBefore(']')
        else if (authority.count { it == ':' } == 1) authority.substringBefore(':') else authority
        val path = rest.substringAfter('/', "").trim()

        // 1. DoT (DNS-over-TLS)
        if (scheme == "tls" || scheme == "dot") {
            val (serverName, ips) = when {
                host == "1.1.1.1" || host == "1.0.0.1" || host.contains("cloudflare", ignoreCase = true) || host == "one.one.one.one" ->
                    "one.one.one.one" to listOf("1.1.1.1", "1.0.0.1")
                host == "8.8.8.8" || host == "8.8.4.4" || host.contains("google", ignoreCase = true) ->
                    "dns.google" to listOf("8.8.8.8", "8.8.4.4")
                host == "9.9.9.9" || host == "149.112.112.112" || host.contains("quad9", ignoreCase = true) ->
                    "dns.quad9.net" to listOf("9.9.9.9", "149.112.112.112")
                host.contains("adguard", ignoreCase = true) ->
                    "dns.adguard-dns.com" to listOf("94.140.14.14", "94.140.15.15")
                host.matches(Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")) ->
                    host to listOf(host)
                else ->
                    host to listOf(MAPDNS_ADDRESS)
            }
            return NEDNSOverTLSSettings(servers = ips).apply {
                this.serverName = serverName
                setMatchDomains(listOf(""))
            }
        }

        // 2. DoH (DNS-over-HTTPS)
        val isDohScheme = scheme == "https" || scheme == "doh"
        val isKnownDohHost = host in setOf(
            "1.1.1.1", "1.0.0.1", "cloudflare-dns.com", "one.one.one.one",
            "8.8.8.8", "8.8.4.4", "dns.google", "dns.google.com",
            "9.9.9.9", "149.112.112.112", "dns.quad9.net",
            "223.5.5.5", "223.6.6.6", "dns.alidns.com",
            "dns.adguard.com", "dns.adguard-dns.com"
        )

        if (isDohScheme || isKnownDohHost) {
            val (dohUrl, ips) = when {
                host == "1.1.1.1" || host == "1.0.0.1" || host.contains("cloudflare", ignoreCase = true) || host == "one.one.one.one" ->
                    "https://1.1.1.1/dns-query" to listOf("1.1.1.1", "1.0.0.1")
                host == "8.8.8.8" || host == "8.8.4.4" || host.contains("google", ignoreCase = true) ->
                    "https://8.8.8.8/dns-query" to listOf("8.8.8.8", "8.8.4.4")
                host == "9.9.9.9" || host == "149.112.112.112" || host.contains("quad9", ignoreCase = true) ->
                    "https://9.9.9.9/dns-query" to listOf("9.9.9.9", "149.112.112.112")
                host == "223.5.5.5" || host == "223.6.6.6" || host.contains("alidns", ignoreCase = true) ->
                    "https://223.5.5.5/dns-query" to listOf("223.5.5.5", "223.6.6.6")
                host.contains("adguard", ignoreCase = true) ->
                    "https://94.140.14.14/dns-query" to listOf("94.140.14.14", "94.140.15.15")
                else -> {
                    val effectivePath = if (path.isEmpty() || path == "dns-query") "dns-query" else path
                    val url = "https://$host/$effectivePath"
                    val bootstrapIp = if (host.matches(Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$"""))) host else MAPDNS_ADDRESS
                    url to listOf(bootstrapIp)
                }
            }
            return NEDNSOverHTTPSSettings(servers = ips).apply {
                serverURL = NSURL.URLWithString(dohUrl)
                setMatchDomains(listOf(""))
            }
        }

        // 3. Plain UDP/TCP or DoQ (fallback to hev-socks5-tunnel mapdns pool)
        return NEDNSSettings(servers = listOf(MAPDNS_ADDRESS)).apply { setMatchDomains(listOf("")) }
    }

    private fun bridgeConfigFor(location: LocationConfig, traffic: TrafficSettings, user: String, pass: String): String =
        hevConfig(
            mtu = traffic.mtu,
            user = user,
            pass = pass,
            tcpOnlyUdp = location.engine in TCP_ONLY_ENGINES,
            dropIpv6 = location.engine == EngineType.VkTurn ||
                location.engine == EngineType.MasterDns ||
                location.engine == EngineType.OpenFlux ||
                traffic.domainStrategy == "ipv4_only",
            slowTunnel = location.engine in SLOW_ENGINES,
        )

    private fun hevConfig(
        mtu: Int,
        user: String,
        pass: String,
        tcpOnlyUdp: Boolean,
        dropIpv6: Boolean,
        slowTunnel: Boolean,
    ): String = """
        tunnel:
          mtu: $mtu
          ipv4: $TUN_IPV4_ADDRESS
          ${if (dropIpv6) "# ipv6 disabled (IPv4 only/preferred)" else "ipv6: '$TUN_IPV6_ADDRESS'"}

        socks5:
          address: 127.0.0.1
          port: $SOCKS_PORT
          udp: '${if (tcpOnlyUdp) "tcp" else "udp"}'
          pipeline: false
          ${if (user.isNotBlank()) "username: '$user'\n          password: '$pass'" else "# no auth"}

        mapdns:
          address: $MAPDNS_ADDRESS
          port: 53
          network: 100.64.0.0
          netmask: 255.192.0.0
          cache-size: 2048

        misc:
          task-stack-size: 16384
          tcp-buffer-size: 4096
          max-session-count: 512
          connect-timeout: ${if (slowTunnel) 30000 else 10000}
          tcp-read-write-timeout: 300000
          udp-read-write-timeout: 60000
          log-level: warn
    """.trimIndent()

    /** A dead core means a tunnel that carries nothing — drop it so iOS shows "disconnected". */
    private fun startWatchdog() {
        watchdog = scope.launch {
            var failCount = 0
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MS)
                val type = engineType ?: continue
                if (!engine.coreRunning(type)) {
                    failCount++
                    val maxFails = if (type in SLOW_ENGINES) 6 else 3
                    log("Core check failed ($failCount/$maxFails)")
                    if (failCount >= maxFails) {
                        log("Core stopped unexpectedly — closing the tunnel")
                        engine.stopAll()
                        provider.cancelTunnelWithError(null)
                        return@launch
                    }
                } else {
                    failCount = 0
                }
            }
        }
    }

    private fun startLogPump() {
        scope.launch {
            while (isActive) {
                val line = core.pollLog(1_000)
                if (line.isNotEmpty()) {
                    if (!line.startsWith("openflux: <-") && !line.startsWith("openflux: ->")) {
                        log(line)
                    }
                }
            }
        }
    }

    fun log(line: String) {
        IosSharedStore.appendLog(line)
    }

    private fun credential(length: Int): String =
        buildString(length) { repeat(length) { append(ALPHABET[Random.nextInt(ALPHABET.length)]) } }

    companion object {
        const val REQUEST_FILE = "tunnel_request.json"
        const val LOG_FILE = IosSharedStore.TUNNEL_LOG_FILE
        /** Why the last connect failed ("" after a good one) — the app shows it as the error. */
        const val ERROR_FILE = "tunnel_error.txt"
        /** [reload]'s answer when the new location needs a different bridge: the app restarts instead. */
        const val RELOAD_NEEDS_RESTART = "restart-required"
        /** Monotonic counter of tunnel sessions, so the log banner says which one this is. */
        private const val SESSION_COUNT_FILE = "tunnel_sessions.txt"
        /** The log is cleared only once it passes this; see [openLogSession]. */
        private const val MAX_LOG_BYTES = 512L * 1024

        private const val SOCKS_PORT = 10808
        /** Loopback is shared between processes on iOS, so other apps reach the extension's listener. */
        const val PROXY_HOST = "127.0.0.1"
        // TEST-NET-2 (RFC 5737): outside FakeDNS pool (198.18.0.0/15) and LAN bypass ranges
        private const val TUN_IPV4_ADDRESS = "198.51.100.1"
        private const val TUN_IPV4_REMOTE = "198.51.100.2"
        private const val TUN_IPV6_ADDRESS = "fdfe:dcba:9876::1"
        private const val MAPDNS_ADDRESS = "1.1.1.1"
        private const val WATCHDOG_INTERVAL_MS = 5_000L
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

        /** Engines whose SOCKS carries TCP only: hev tunnels UDP over TCP for them. */
        private val TCP_ONLY_ENGINES = setOf(EngineType.Stealth, EngineType.MasterDns, EngineType.OpenFlux)
        private val SLOW_ENGINES = setOf(EngineType.MasterDns, EngineType.OpenFlux, EngineType.VkTurn)

        private val LAN_ROUTES = listOf(
            "10.0.0.0" to "255.0.0.0",
            "127.0.0.0" to "255.0.0.0",
            "169.254.0.0" to "255.255.0.0",
            "172.16.0.0" to "255.240.0.0",
            "192.168.0.0" to "255.255.0.0",
            "224.0.0.0" to "240.0.0.0",
            "255.255.255.255" to "255.255.255.255",
        )

        internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    }
}
