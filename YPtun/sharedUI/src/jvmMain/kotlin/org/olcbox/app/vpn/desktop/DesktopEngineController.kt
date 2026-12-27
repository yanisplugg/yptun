package org.olcbox.app.vpn.desktop

import kotlinx.coroutines.delay
import org.olcbox.app.data.importer.ShareLinkParser
import org.olcbox.app.data.importer.VkTurnComposer
import org.olcbox.app.data.model.EngineType
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.MasterDnsConfig
import org.olcbox.app.data.model.ProxyCore
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.RoutingProfile
import org.olcbox.app.data.model.VkTurnConfig
import org.olcbox.app.desktop.DesktopToast
import org.olcbox.app.desktop.DesktopUriLauncher
import org.olcbox.app.desktop.DesktopPaths
import org.olcbox.app.vpn.singbox.SingBoxConfig
import org.olcbox.app.vpn.xray.XrayConfig
import org.olcbox.app.data.model.WarpMode
import org.olcbox.app.data.model.WarpProtocol
import org.olcbox.app.vpn.warp.WarpHelper
import org.olcbox.app.vpn.warp.WarpRelay
import org.olcbox.app.vpn.telegram.WarpConfigGenerator
import org.olcbox.app.vpn.telegram.TelegramProxyStore
import org.olcbox.app.vpn.zapret.ZapretSocksServer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Desktop port of OlcboxVpnService's engine orchestration (Android): starts the right core(s)
 * for a location via [YpTunCore] (the in-process Go runtime) and leaves a SOCKS5 endpoint on
 * `listenHost:listenPort` for the TUN bridge / system proxy that DesktopVpnManager owns.
 *
 * Differences from Android: no VpnService binding/protection (the TUN controller routes the
 * proxy server around the tunnel; sing-box uses native auto_detect_interface), no notifications,
 * and settings come from [JvmVpnSettings] JSON files instead of DataStore.
 */
internal class DesktopEngineController(
    private val log: (String) -> Unit,
) {
    var activeProxyCore: ProxyCore = ProxyCore.SingBox
        private set

    private val logSink: (String) -> Unit = { line -> log(line) }

    /** olcRTC's local SOCKS port when chaining; sing-box dials its outbound through it. */
    private fun chainOlcrtcPort(socksPort: Int) = socksPort + 1

    /** AmneziaWG's local SOCKS port (awgproxy). */
    private fun awgLocalPort(socksPort: Int) = socksPort + 2

    /** Trust Tunnel's local SOCKS port (AdGuard client, SOCKS-only mode). Matches Android's offset. */
    private fun trustTunnelLocalPort(socksPort: Int) = socksPort + 5

    /** SSTP's local SOCKS port (kazcores/sstp). Matches Android's offset. */
    private fun sstpLocalPort(socksPort: Int) = socksPort + 7

    private val trustTunnel = DesktopTrustTunnel(log)
    private val openFlux = DesktopOpenFlux(log)
    private val snolc = DesktopSnolc(log)
    private val csqtt = org.olcbox.app.vpn.csqtt.CsqttBridge(log)
    private val zapretRoot = DesktopZapretRoot(log)
    private val mieru = DesktopMieru(log)

    val isSupported: Boolean get() = YpTunCore.isAvailable

    init {
        YpTunCore.logSinks.add(logSink)
    }

    fun close() {
        YpTunCore.logSinks.remove(logSink)
    }

    /**
     * When set (desktop TUN mode with split tunneling), the sing-box config gets its own tun
     * inbound + per-process rules; [tunHandledInCore] then tells the manager to skip tun2socks.
     */
    private var tunRequest: TunRequest? = null

    private data class TunRequest(
        val splitMode: String,
        val processes: List<String>,
        val excludeAddresses: List<String>,
    )

    /** True after [start] when sing-box owns the TUN itself (no external tun2socks needed). */
    private val extraTunExcludeAddresses = mutableSetOf<String>()
    var tunHandledInCore: Boolean = false
        private set

    private val requestedTun: Boolean get() = tunRequest != null

    /**
     * Starts the engine(s) for [location]; on return the SOCKS5 endpoint is accepting connections.
     * Throws with a user-facing message on failure (caller stops everything via [stopAll]).
     *
     * [tunViaSingBox]: desktop TUN mode wants sing-box to own the TUN (per-process split
     * tunneling). Honored only when the location ends up on the sing-box core; check
     * [tunHandledInCore] afterwards.
     */
    suspend fun start(
        location: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
        tunViaSingBox: Boolean = false,
        splitTunnelMode: String = SingBoxConfig.SPLIT_TUNNEL_ALL,
        splitTunnelProcesses: List<String> = emptyList(),
        // Upstream server IPs to carve out of the in-core TUN (see SingBoxConfig.tunExcludeAddresses).
        tunExcludeAddresses: List<String> = emptyList(),
    ) {
        tunRequest = if (tunViaSingBox) {
            TunRequest(splitTunnelMode, splitTunnelProcesses, tunExcludeAddresses)
        } else {
            null
        }
        tunHandledInCore = false
        extraTunExcludeAddresses.clear()
        masterDnsProxyActive = false
        openFluxProxyActive = false
        snolcProxyActive = false
        singBoxFrontActive = false
        mieruActive = false
        val config = location.normalized()
        when (config.engine) {
            EngineType.Stealth -> startStealth(config, listenHost, listenPort, socksUsername, socksPassword, deviceId)
            EngineType.Standard,
            EngineType.Chain -> startSingBoxOrXray(config, listenHost, listenPort, socksUsername, socksPassword, deviceId)
            EngineType.VkTurn ->
                startVkTurn(config, listenHost, listenPort, socksUsername, socksPassword, deviceId)
            EngineType.MasterDns -> startMasterDns(config, listenHost, listenPort, socksUsername, socksPassword)
            EngineType.OpenFlux -> startOpenFlux(config, listenHost, listenPort, socksUsername, socksPassword)
            EngineType.Snolc -> startSnolc(config, listenHost, listenPort, socksUsername, socksPassword)
            EngineType.Zapret -> startZapret(config, listenHost, listenPort, socksUsername, socksPassword)
        }
        if (requestedTun && !tunHandledInCore) {
            log("Per-process split tunneling unavailable (core is ${activeProxyCore}); falling back to tun2socks for all apps")
        }
    }

    /**
     * Path of sing-box's fakeip cache (see [SingBoxConfig.build]'s `cacheFilePath`). Only one sing-box
     * ever runs in-process (YpTunCore is a single global), so every tunnel shares the one db — which is
     * what keeps a synthetic IP bound to its domain when the user switches locations or reconnects.
     */
    private fun singBoxCachePath(): String =
        DesktopPaths.appDataDir().resolve("singbox-cache.db").toString()

    /**
     * sing-box's log file. sing-box opens it O_APPEND and never rotates it, and the desktop configs
     * run at `debug` — left alone the file grows without bound (hundreds of MB after a few sessions,
     * with the disk writes showing up as UI stutter). Drop it at start once it is past
     * [MAX_SINGBOX_LOG_BYTES]; the current session is what diagnostics actually need.
     */
    private fun singBoxLogPath(): String {
        val path = DesktopPaths.appDataDir().resolve("singbox.log")
        runCatching {
            if (java.nio.file.Files.exists(path) &&
                java.nio.file.Files.size(path) > MAX_SINGBOX_LOG_BYTES
            ) {
                java.nio.file.Files.delete(path)
            }
        }
        return path.toString()
    }

    fun stopAll() {
        trustTunnel.stop()
        openFlux.stop()
        snolc.stop()
        mieru.stop()
        zapretServer.stop()
        zapretRoot.stop()
        csqtt.stop()
        roomPool?.stop()
        roomPool = null
        YpTunCore.stopAll()
        // [start] is the only other place these are reset, and the olcRTC (Stealth) path never calls
        // it — it runs the olcrtc subprocess instead. So a stale tunHandledInCore=true, left by the
        // previous sing-box session, made the manager skip tun2socks on the NEXT olcRTC connect: the
        // log said "Windows TUN owned by sing-box" while nothing owned it and no TUN existed at all.
        tunHandledInCore = false
        extraTunExcludeAddresses.clear()
        masterDnsProxyActive = false
        openFluxProxyActive = false
        snolcProxyActive = false
        singBoxFrontActive = false
        mieruActive = false
        mieruActive = false
    }

    fun coreRunning(engine: EngineType): Boolean = when (engine) {
        EngineType.Stealth -> olcrtcRunning()
        EngineType.Standard -> if (mieruActive) mieru.isRunning() && (!singBoxFrontActive || YpTunCore.sbRunning()) else proxyCoreRunning()
        EngineType.Chain -> olcrtcRunning() && proxyCoreRunning()
        EngineType.VkTurn -> (YpTunCore.ftRunning() || YpTunCore.wdttRunning() || csqtt.isRunning()) && proxyCoreRunning()
        // MasterDNS raises its own local forwarder; with a proxy-over-MasterDNS a proxy core fronts it.
        EngineType.MasterDns -> YpTunCore.masterDnsRunning() && (!masterDnsProxyActive || proxyCoreRunning())
        // OpenFlux is a subprocess; in TUN mode a sing-box front owns the adapter in front of it.
        EngineType.OpenFlux -> openFlux.isRunning() &&
            if (openFluxProxyActive) proxyCoreRunning() else (!singBoxFrontActive || YpTunCore.sbRunning())
        // snolc: subprocess serving the session-login SOCKS itself (RFC 1929 patch, real UDP ASSOCIATE).
        EngineType.Snolc -> snolc.isRunning() && (!snolcProxyActive || proxyCoreRunning())
        EngineType.Zapret -> zapretServer.isRunning && (!singBoxFrontActive || YpTunCore.sbRunning())
    }

    /** True when the active MasterDNS engine also fronts a proxy core (proxy-over-MasterDNS). */
    private var masterDnsProxyActive: Boolean = false

    /** True when a proxy core fronts the OpenFlux tunnel (proxy-over-OpenFlux). */
    private var openFluxProxyActive: Boolean = false

    /** True when a proxy core fronts the snolc tunnel (proxy-over-snolc). */
    private var snolcProxyActive: Boolean = false

    /** True while a sing-box front owns the TUN in front of the Xray core (see [startSingBoxFront]). */
    private var singBoxFrontActive: Boolean = false

    /** True while the standalone Mieru subprocess serves the active Standard location. */
    private var mieruActive: Boolean = false

    private fun proxyCoreRunning(): Boolean = if (activeProxyCore == ProxyCore.Xray) {
        // With a front, the tunnel is only alive while BOTH halves are — a dead front means the TUN
        // has no reader at all, which the watchdog must see as "disconnected".
        YpTunCore.xrayRunning() && (!singBoxFrontActive || YpTunCore.sbRunning())
    } else {
        YpTunCore.sbRunning()
    }

    // ---------------------------------------------------------------------------------------
    // Stealth (olcrtc in-process)

    private suspend fun startStealth(
        config: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        requirePortFree(listenPort) { "SOCKS port $listenPort is still in use" }
        YpTunCore.rtcSetSocksListenHost(listenHost)
        applyTelemostCookies(config)
        YpTunCore.rtcApplyTransportOptions(config)
        startOlcrtcSocks(config, listenHost, listenPort, socksUsername, socksPassword, deviceId)
        log("olcRTC ready on $listenHost:$listenPort")
    }

    /** The multi-room balancer in front of the olcRTC rooms, or null for the single-room core. */
    private var roomPool: DesktopRoomPool? = null

    /** True while the olcRTC SOCKS is up: any multi-room room, or the single-room core. */
    private fun olcrtcRunning(): Boolean =
        if (roomPool != null) YpTunCore.rtcRoomsRunning() > 0 else YpTunCore.rtcRunning()

    /**
     * Brings up the olcRTC SOCKS on [port]: MULTI-ROOM (round-robin balancer over the main room + each
     * extra) when [config] asks for it, otherwise the single-room core. Shared by Stealth and Chain. On a
     * multi-room failure it cleans up and falls back to single-room so the user is never left offline.
     * Rooms share the bridge credentials (loopback-only, password-protected).
     */
    private suspend fun startOlcrtcSocks(
        config: LocationConfig,
        host: String,
        port: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        if (config.usesMultiRoom()) {
            val specs = config.multiRoomSpecs().map {
                DesktopRoomPool.RoomSpec(
                    carrier = it.provider.ifBlank { config.bypassProvider },
                    transport = it.transport.ifBlank { config.transport },
                    room = it.room,
                    clientId = deviceId,
                    keyHex = it.key,
                )
            }
            log("Starting olcRTC MULTI-ROOM: ${specs.size} room(s) + round-robin balancer on $host:$port")
            val pool = DesktopRoomPool(log)
            roomPool = pool
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                pool.start(specs, host, port, socksUsername, socksPassword)
            }
            if (ok) return
            log("Multi-room failed to start — falling back to single room")
            runCatching { pool.stop() }
            roomPool = null
        } else {
            log("Starting olcRTC provider=${config.bypassProvider}, transport=${config.transport}, room=${config.id}")
        }
        YpTunCore.rtcStart(
            carrier = config.bypassProvider,
            transport = config.transport,
            roomId = config.id,
            clientId = deviceId,
            keyHex = config.key,
            socksPort = port,
            socksUser = socksUsername,
            socksPass = socksPassword,
        )
        YpTunCore.rtcWaitReady(MOBILE_READY_TIMEOUT_MS)
    }

    private fun applyTelemostCookies(config: LocationConfig) {
        val behavior = JvmVpnSettings.loadAppBehavior()
        val use = behavior.telemostCookiesEnabled &&
            behavior.telemostCookies.isNotBlank() &&
            LocationConfig.normalizeProvider(config.bypassProvider) == LocationConfig.PROVIDER_TELEMOST
        runCatching { YpTunCore.rtcSetTelemostCookies(if (use) behavior.telemostCookies.trim() else "") }
        if (use) log("Applied Telemost cookies")
    }

    /**
     * A cascade only exists if the MAIN can open a TCP connection to the SECOND's server. Two hops
     * that resolve to the SAME machine cannot: a node's own routing normally refuses connections
     * back to itself (loop protection), which presents as "cascade connects and nothing loads" with
     * nothing wrong on our side at all.
     *
     * [ProxyProfile.isSameNodeAs] only compares the configured host, so two different hostnames on one
     * box slip past it — exactly the case in the user's subscription, where both hops resolved to
     * 185.230.141.216. Say so out loud instead of leaving the user to guess; the cascade is still
     * attempted, because a CDN-fronted pair can legitimately share an address.
     */
    private fun warnIfCascadeHopsShareAnAddress(main: ProxyProfile, second: ProxyProfile) {
        val mainIps = resolveAll(main.server)
        if (mainIps.isEmpty()) return
        val secondIps = resolveAll(second.server)
        if (secondIps.isEmpty()) return
        val shared = mainIps intersect secondIps
        if (shared.isEmpty()) return
        log(
            "WARNING: the cascade's two hops resolve to the SAME address (${shared.joinToString()}) — " +
                "'${main.displayName()}' would have to dial '${second.displayName()}' on its own machine, " +
                "which most servers refuse. If nothing loads, pick a 2nd proxy on a different server."
        )
    }

    private fun resolveAll(host: String): Set<String> = runCatching {
        java.net.InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.toSet()
    }.getOrDefault(emptySet())

    /**
     * Replace the proxy server domain with a host-resolved IPv4 (keeping the original host as TLS
     * SNI), so the core dials by IP and never re-resolves the server name per-connection through the
     * in-config bootstrap DNS (which stalled on desktop). No-op if the server is blank, already an IP,
     * a local address, or resolution fails (then the core resolves it as before).
     */
    private fun dialByServerIp(profile: ProxyProfile): ProxyProfile {
        val host = profile.server
        if (host.isBlank() || host == "127.0.0.1") return profile
        val looksLikeIp = host.count { it == '.' } == 3 && host.all { it.isDigit() || it == '.' } ||
            host.contains(':')
        if (looksLikeIp) return profile
        val ip = runCatching {
            java.net.InetAddress.getAllByName(host)
                .filterIsInstance<java.net.Inet4Address>()
                .firstOrNull()?.hostAddress
        }.getOrNull()
        if (ip.isNullOrBlank()) {
            log("Could not host-resolve $host; letting the core resolve it")
            return profile
        }
        log("Dialing proxy server by IP $ip (SNI=${profile.sni.ifBlank { host }})")
        return profile.copy(server = ip, sni = profile.sni.ifBlank { host })
    }

    // ---------------------------------------------------------------------------------------
    // Standard / Chain (sing-box or xray, mirrors OlcboxVpnService.startSingBoxCore)

    private suspend fun startSingBoxOrXray(
        config: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        val profile = config.proxy
        check(profile != null && profile.isComplete()) { "No proxy configured" }
        if (profile.type == ProxyProfile.TYPE_MIERU) {
            check(config.engine == EngineType.Standard) { "Mieru supports Standard mode only (not olcRTC Chain)" }
            check(!config.warpEnabled) { "WARP chaining is not supported for the standalone Mieru core" }
            val mieruPort = if (requestedTun) listenPort + 8 else listenPort
            log("Starting Mieru on 127.0.0.1:$mieruPort")
            mieru.start(
                shareLink = profile.mieruConfig,
                listenPort = mieruPort,
                username = if (requestedTun) null else socksUsername,
                password = if (requestedTun) null else socksPassword,
            )
            mieruActive = true
            if (requestedTun) {
                val routing = loadRoutingExpandingAsn()
                val traffic = JvmVpnSettings.loadTraffic()
                startSingBoxFront(
                    xrayPort = mieruPort,
                    listenHost = listenHost,
                    listenPort = listenPort,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    routing = routing,
                    traffic = traffic,
                    blockQuic = false,
                )
                singBoxFrontActive = true
                tunHandledInCore = true
            }
            return
        }

        val chained = config.engine == EngineType.Chain
        val chainPort = chainOlcrtcPort(listenPort)
        // Optional SECOND/cascade proxy: traffic exits via it, dialing THROUGH the main.
        //
        // Deliberately NOT run through [dialByServerIp]. That fix exists for the MAIN hop, whose
        // socket really is opened here — but the second hop is dialed BY THE MAIN PROXY, from the exit
        // server's vantage point, so pinning it to an address resolved on this machine is wrong twice
        // over: a censored/poisoned local resolver hands the exit a blackhole IP (TCP connects, TLS
        // completes against nothing, no traffic ever flows — the reported symptom), and even a healthy
        // local answer can be the wrong endpoint for geo-routed DNS. Leaving the domain in place lets
        // the main proxy resolve it, which is what Android does and what the cascade expects.
        //
        // Foolproofing (ported from Android): drop a 2nd proxy that points at the SAME node as the
        // main — a proxy into itself cannot work, and a bad import/subscription can produce one.
        val configuredSecondProfile = config.proxy2?.takeIf { it.isComplete() }?.let { second ->
            if (profile.isComplete() && profile.isSameNodeAs(second)) {
                log("2nd (cascade) proxy is the same node as the main — a cascade into itself is impossible; ignoring it (exit via the main)")
                null
            } else {
                warnIfCascadeHopsShareAnAddress(profile, second)
                second
            }
        }

        // ---- Cloudflare WARP (WireGuard or AmneziaWG) on the client or the server side ----
        // Both protocols run in the awgproxy engine (plain WG = the INI without obfuscation), like on Android:
        //  Client side: awgproxy SOCKS on awgLocalPort; the main proxy dials through it.
        //  Server side: awgproxy SOCKS is the exit; its UDP rides the main proxy through a core relay (warpRelay).
        val explicitWarpAwg = configuredSecondProfile?.takeIf {
            config.warpEnabled && config.warpMode == WarpMode.Client &&
                config.warpProtocol == WarpProtocol.Awg &&
                it.type == ProxyProfile.TYPE_AMNEZIAWG &&
                it.awgConfig.isNotBlank()
        }
        val cascadeExit = configuredSecondProfile.takeUnless { explicitWarpAwg != null }
        var warpAwgIni: String? = null
        var warpChainPort: Int? = null
        var warpRelay: WarpRelay? = null
        var secondProfile = cascadeExit
        if (config.warpEnabled) {
            val serverSide = config.warpMode == WarpMode.Server
            val awg = config.warpProtocol == WarpProtocol.Awg
            log("WARP: enabled - ${if (serverSide) "server side (VLESS -> WARP)" else "client side (WARP -> VLESS)"}, protocol ${if (awg) "AmneziaWG" else "WireGuard"}")
            if (!serverSide && !awg) {
                log("WARP: plain WireGuard on the client side goes to Cloudflare directly over UDP and many ISPs block it - if the handshake never completes, choose AmneziaWG")
            }
            val isRawXray = !profile.rawXrayConfig.isNullOrBlank()
            val skipReason = when {
                chained -> "olcRTC chain mode already owns the base tunnel"
                !isRawXray && profile.type !in setOf(
                    ProxyProfile.TYPE_VLESS, ProxyProfile.TYPE_VMESS, ProxyProfile.TYPE_TROJAN, ProxyProfile.TYPE_SHADOWSOCKS
                ) -> "WARP supports VLESS/VMess/Trojan/Shadowsocks, this is ${profile.type}"
                else -> null
            }
            if (skipReason != null) {
                log("WARNING: WARP skipped: $skipReason")
            } else {
                val clientAwg = awg && !serverSide
                var ini = explicitWarpAwg?.awgConfig ?: TelegramProxyStore.loadConfig()
                if (explicitWarpAwg == null) {
                    if (!ini.isNullOrBlank() && !ini.contains("PrivateKey", ignoreCase = true)) ini = null
                    if (clientAwg && !ini.isNullOrBlank() && !WarpHelper.isUsableCachedAccount(ini, requireI1 = true)) {
                        log("WARP: cached client AWG config is missing valid Reserved/I1, regenerating...")
                        ini = null
                    }
                    if (!clientAwg && !ini.isNullOrBlank() && !WarpHelper.isUsableCachedAccount(ini, requireI1 = false)) {
                        log("WARP: cached config is missing valid Reserved, regenerating...")
                        ini = null
                    }

                    if (ini.isNullOrBlank()) {
                        log("WARP: generating Cloudflare WARP config...")
                        ini = runCatching { WarpConfigGenerator.generate(log, officialFirst = !clientAwg) }
                            .onFailure { log("WARP: generation failed: ${it.message}") }.getOrNull()
                        if (ini != null) {
                            runCatching { TelegramProxyStore.saveConfig(ini) }
                        }
                    }
                }
                if (ini == null) {
                    log("WARNING: failed to obtain a WARP config, proceeding WITHOUT WARP")
                } else {
                    val engineIni = if (clientAwg) ini
                        else WarpHelper.engineIni(ini, awg, initPackets = !serverSide, targetPort = 894)
                    if (serverSide) {
                        // An IP, never a domain: the core would resolve a domain through its own DNS, which is
                        // routed through this very tunnel.
                        val (rawHost, port) = WarpHelper.endpointOf(ini)
                        val relay = WarpRelay(listenPort = listenPort + 3, targetHost = WarpHelper.pinnedHost(rawHost), targetPort = port)
                        warpRelay = relay
                        warpAwgIni = WarpHelper.withEndpoint(engineIni, "127.0.0.1:${relay.listenPort}")
                        secondProfile = localSocksProfile("WARP", awgLocalPort(listenPort))
                    } else {
                        warpAwgIni = engineIni
                        warpChainPort = awgLocalPort(listenPort)
                    }
                }
            }
        }

        val isClientWarp = warpAwgIni != null && warpRelay == null && profile.rawXrayConfig.isNullOrBlank()
        if (isClientWarp) secondProfile = profile

        requirePortFree(listenPort) { "SOCKS port $listenPort is still in use" }

        // WARP over AmneziaWG/WireGuard on the CLIENT side: raise awgproxy first - the main proxy dials through its
        // SOCKS. (On the SERVER side awgproxy starts AFTER the core, whose relay it sends its UDP to.)
        val resolvedClientWarpExit: ProxyProfile? = if (isClientWarp) {
            val host = profile.server
            val looksLikeIp = host.isBlank() || host == "127.0.0.1" || host.contains(':') ||
                (host.count { it == '.' } == 3 && host.all { it.isDigit() || it == '.' })
            val ip = if (looksLikeIp) null else runCatching {
                java.net.InetAddress.getAllByName(host)
                    .filterIsInstance<java.net.Inet4Address>()
                    .firstOrNull()?.hostAddress
            }.getOrNull()
            if (!ip.isNullOrBlank()) {
                log("WARP: resolved exit server $host -> $ip (avoids awgproxy DNS lookup on 1.1.1.1)")
                WarpHelper.exitByIp(profile, ip)
            } else {
                profile
            }
        } else {
            null
        }
        if (warpAwgIni != null && warpRelay == null) {
            val exitTarget = resolvedClientWarpExit ?: profile
            val ini = if (config.warpProtocol == WarpProtocol.Awg) {
                suspend fun probe(candidates: List<String>): String? = candidates.firstOrNull { candidate ->
                    val (host, port) = WarpHelper.endpointOf(candidate)
                    val reserved = WarpHelper.isUsableCachedAccount(candidate, requireI1 = false)
                    log("WARP: probing AmneziaWG via $host:$port (Reserved=$reserved)")
                    startWarpAwg(candidate, listenPort)
                    val ready = checkWarpSocks(exitTarget, awgLocalPort(listenPort))
                    log(if (ready) "WARP: tunnel passed traffic to ${exitTarget.server}:${exitTarget.serverPort}" else "WARP: tunnel check failed")
                    if (!ready) runCatching { YpTunCore.awgStop() }
                    ready
                }
                log("WARP: AmneziaWG core ${YpTunCore.awgVersion()}")
                if (explicitWarpAwg != null) log("WARP: using selected AmneziaWG location config")
                val candidates = if (explicitWarpAwg != null) listOf(warpAwgIni)
                else WarpHelper.clientAwgCandidates(warpAwgIni)
                probe(candidates) ?: run {
                    check(explicitWarpAwg == null) {
                        "WARP: selected AmneziaWG location failed to connect to VLESS."
                    }
                    log("WARP: current account failed the probe. Registering a new Cloudflare account.")
                    val fresh = WarpConfigGenerator.registerClientAccount()
                    val ready = probe(WarpHelper.clientAwgCandidates(fresh))
                        ?: error("WARP: the new Cloudflare account could not pass AmneziaWG traffic.")
                    TelegramProxyStore.saveConfig(fresh)
                    ready
                }
            } else {
                warpAwgIni.also { startWarpAwg(it, listenPort) }
            }
            // Carve the live WARP/AWG endpoint IP out of the Windows in-core TUN so awgproxy's own
            // WireGuard UDP packets never loop back into the tunnel (deadlock).
            val (warpHost, _) = WarpHelper.endpointOf(ini)
            val warpExcludes = buildList {
                add(WarpHelper.pinnedHost(warpHost))
                if (explicitWarpAwg == null) {
                    add("162.159.192.1")
                    add("188.114.99.4")
                }
            }.distinct()
            extraTunExcludeAddresses += warpExcludes
            log("WARP: excluding ${warpExcludes.joinToString()} from in-core TUN")
        }

        if (chained) {
            applyTelemostCookies(config)
            YpTunCore.rtcApplyTransportOptions(config)
            startOlcrtcSocks(config, "127.0.0.1", chainPort, socksUsername, socksPassword, deviceId)
            log("olcRTC chain ready on 127.0.0.1:$chainPort")
        }

        // AmneziaWG raises a local SOCKS (awgproxy) that sing-box routes through — a full UDP tunnel
        // modeled as a socks outbound. Hysteria2 is a NATIVE sing-box outbound since the 1.13 upgrade
        // (the old hysteria2proxy bridge and its YpHy2* exports are gone), so it is passed straight
        // through; like AWG it carries UDP/QUIC itself, so QUIC stays unblocked.
        val isAwg = profile.type == ProxyProfile.TYPE_AMNEZIAWG
        val isHy2 = profile.type == ProxyProfile.TYPE_HYSTERIA2
        val isTuic = profile.type == ProxyProfile.TYPE_TUIC
        // Trust Tunnel (AdGuard) — like AmneziaWG, raises a local SOCKS5 (its own client, SOCKS-only)
        // that the proxy routes through; a full TCP/UDP tunnel over HTTP2/QUIC.
        val isTrustTunnel = profile.type == ProxyProfile.TYPE_TRUSTTUNNEL
        val isSstp = profile.type == ProxyProfile.TYPE_SSTP
        val isOpenVpn = profile.type == ProxyProfile.TYPE_OPENVPN
        val hasOpenVpn = isOpenVpn || secondProfile?.type == ProxyProfile.TYPE_OPENVPN
        val effectiveProfile = when {
            isClientWarp -> localSocksProfile("WARP", awgLocalPort(listenPort))
            isAwg -> {
                val (awgHost, _) = WarpHelper.endpointOf(profile.awgConfig)
                if (awgHost.isNotBlank()) {
                    runCatching { java.net.InetAddress.getByName(awgHost).hostAddress }
                        .getOrNull()?.takeIf { it.isNotBlank() }?.let { extraTunExcludeAddresses += it }
                }
                prepareAmneziaWgProxy(profile, listenPort)
            }
            isTrustTunnel -> prepareTrustTunnelProxy(profile, listenPort)
            isSstp -> prepareSstpProxy(profile, listenPort)
            isHy2 || isTuic -> profile
            // Dial the proxy server by its host-resolved IP (keeping the original host as TLS SNI) so
            // sing-box never re-resolves the server domain per-connection through the bootstrap DNS.
            // That bootstrap (AliDNS 223.5.5.5) is slow/unreachable from RU on desktop → "lookup
            // <server>: context deadline exceeded" killed every connection while only IP-based apps
            // (Telegram) survived. The host OS resolver does this once, reliably.
            else -> dialByServerIp(profile)
        }
        val isLocalUdpTunnel = isAwg || isHy2 || isTuic || isTrustTunnel || isSstp || hasOpenVpn || isClientWarp

        val traffic = JvmVpnSettings.loadTraffic()
        val routing = loadRoutingExpandingAsn()
        val profilesState = JvmVpnSettings.loadRoutingProfiles()
        val routingProfile = resolveProfileExpandingAsn(profilesState, config.routingProfileId)
        if (routingProfile == null) {
            log("Routing: NO profile applied — all traffic via proxy")
        } else {
            log("Routing: applying '${routingProfile.displayName()}'")
        }

        // The app-wide engine choice applies only when this server's own core is "Auto"; an explicit
        // per-server choice still wins (resolvedCore decides).
        val globalCore = JvmVpnSettings.loadAppBehavior().globalProxyCore
        val rustCoreChoice = if (!isClientWarp && !hasOpenVpn) {
            val geoAvailable = if (routingProfile?.needsGeoFiles() == true &&
                effectiveProfile.rawXrayConfig.isNullOrBlank() &&
                !effectiveProfile.requiresXray() &&
                effectiveProfile.rawOutbound.isNullOrBlank()
            ) ensureGeoAssetPath(routingProfile).isNotEmpty() else true
            org.olcbox.app.vpn.RustPlan.chooseCore(
                location = config,
                profile = effectiveProfile,
                secondProfile = secondProfile,
                routingProfile = routingProfile,
                traffic = traffic,
                globalCore = globalCore,
                geoAvailable = geoAvailable,
            )
        } else null
        if (rustCoreChoice != null) {
            activeProxyCore = rustCoreChoice.first
            rustCoreChoice.second?.let { log(it) }
        } else {
        activeProxyCore = when {
            isAwg || isHy2 || isTuic || isTrustTunnel || isSstp || hasOpenVpn -> ProxyCore.SingBox
            isClientWarp && profile.requiresXray() -> ProxyCore.Xray
            isClientWarp -> config.copy(proxy = profile, proxy2 = null).resolvedCore(globalCore)
            else -> config.resolvedCore(globalCore)
        }
        val profileWantsXray = routingProfile != null && routingProfile.dnsHosts.isNotEmpty()
        if (!effectiveProfile.rawXrayConfig.isNullOrBlank()) {
            if (activeProxyCore != ProxyCore.Xray) log("Raw Xray config present → forcing Xray core")
            activeProxyCore = ProxyCore.Xray
        }
        if (activeProxyCore == ProxyCore.SingBox &&
            (traffic.blockRuDomains || profileWantsXray) &&
            effectiveProfile.rawOutbound.isNullOrBlank() &&
            effectiveProfile.type in XRAY_SUPPORTED_TYPES
        ) {
            activeProxyCore = ProxyCore.Xray
            log(
                if (profileWantsXray) "Switching to Xray core for routing profile (native domain:/geoip: matching)"
                else "Switching to Xray core for RU-domain blocklist"
            )
        }
        if (!isClientWarp && activeProxyCore == ProxyCore.Xray &&
            routingProfile?.needsGeoFiles() == true &&
            effectiveProfile.rawXrayConfig.isNullOrBlank() &&
            !effectiveProfile.requiresXray() &&
            effectiveProfile.rawOutbound.isNullOrBlank() &&
            ensureGeoAssetPath(routingProfile).isEmpty()
        ) {
            activeProxyCore = ProxyCore.SingBox
            log("Geo databases unavailable for Xray → using sing-box for routing")
        }
        if (secondProfile?.requiresXray() == true && activeProxyCore != ProxyCore.Xray) {
            activeProxyCore = ProxyCore.Xray
            log("Second (cascade) proxy uses xhttp → forcing Xray core")
        }
        }

        // Say out loud what the cascade ended up doing — "the 2nd proxy does nothing" is otherwise
        // indistinguishable from "the 2nd proxy was silently dropped". Mirrors the Android messages.
        // A tunnel-type 2nd hop (AmneziaWG/WireGuard/Hysteria2) is a CLIENT tunnel, not an Xray exit
        // outbound, so it cannot be chained over a verbatim Xray config at all.
        val secondChainableOnRaw = secondProfile?.type in setOf(
            ProxyProfile.TYPE_VLESS, ProxyProfile.TYPE_VMESS,
            ProxyProfile.TYPE_TROJAN, ProxyProfile.TYPE_SHADOWSOCKS,
        )
        when {
            secondProfile != null && !effectiveProfile.rawXrayConfig.isNullOrBlank() && !secondChainableOnRaw ->
                log("WARNING: the 2nd proxy is a '${secondProfile.type}' CLIENT TUNNEL, not an Xray exit outbound — it cannot cascade over a custom Xray config and is ignored. Use vless/vmess/trojan/ss for that.")
            secondProfile != null && !effectiveProfile.rawXrayConfig.isNullOrBlank() ->
                log("Cascade: exit via 2nd proxy '${secondProfile.displayName()}' over the custom Xray config")
            secondProfile != null ->
                log("Cascade: exit via 2nd proxy '${secondProfile.displayName()}' over main '${effectiveProfile.displayName()}'")
            config.proxy2 != null ->
                log("Cascade: a 2nd proxy IS set but its link is incomplete/unparsed — dropped, exit via the 1st proxy")
        }

        if (activeProxyCore == ProxyCore.Xray) {
            // xray-core has no TUN of its own, so on Windows this used to be handed to the external
            // tun2socks bridge — see [singBoxFrontPort] for why that never worked. Put xray on an
            // internal port and let a thin sing-box own the adapter instead.
            val frontXray = requestedTun
            val xrayPort = if (frontXray) singBoxFrontPort(listenPort) else listenPort
            val xrayHost = if (frontXray) "127.0.0.1" else listenHost
            val xrayProfile = if (isClientWarp) (resolvedClientWarpExit ?: profile) else effectiveProfile
            val rawXray = xrayProfile.rawXrayConfig
            var assetPath = ""
            val json = if (!rawXray.isNullOrBlank()) {
                // A full user Xray config (JSON subscription) runs VERBATIM and its OWN routing wins —
                // prepareRaw overlays the app's routing profile only into configs that ship none. To
                // actually honor geosite:/geoip: selectors xray needs the geo .dat, so download it when
                // the config references them (regardless of whether an app routing profile is active —
                // that was the desktop bug: with no profile the asset path stayed empty and the config
                // either failed to load or silently lost its geo rules). Stripping the selectors is the
                // last-resort fallback for when the db genuinely can't be fetched, so it still loads.
                val rawNeedsGeo = rawXray.contains("geosite:") || rawXray.contains("geoip:")
                assetPath = when {
                    rawNeedsGeo -> ensureRawConfigGeoAssetPath(routingProfile)
                    routingProfile != null -> ensureGeoAssetPath(routingProfile)
                    else -> ""
                }
                val stripGeo = rawNeedsGeo && assetPath.isEmpty()
                log(
                    "Starting Xray with custom config (embedded routing honored" +
                        (if (rawNeedsGeo && assetPath.isNotEmpty()) ", geo db loaded for its geosite:/geoip:" else "") +
                        (if (stripGeo) ", geo db unavailable -> geo selectors stripped" else "") +
                        (if (routingProfile != null) " + routing profile '${routingProfile.displayName()}'" else "") +
                        ")"
                )
                XrayConfig.prepareRaw(
                    rawConfigJson = rawXray,
                    listenPort = xrayPort,
                    listenHost = xrayHost,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    routingProfile = xrayRoutingProfile(routingProfile, assetPath),
                    fakeDnsEnabled = traffic.fakeDnsEnabled,
                    stripGeoSelectors = stripGeo,
                    // ipv4_only/prefer_ipv4 -> force the verbatim config's freedom outbounds + DNS to
                    // IPv4, or a DIRECT-routed site still dials real IPv6 past the tunnel.
                    forceIpv4 = traffic.domainStrategy.let { it == "ipv4_only" || it == "prefer_ipv4" },
                    // Cascade over a verbatim config: desktop LOGGED it but never passed it, so the 2nd
                    // proxy was silently dropped for every raw config.
                    secondProfile = secondProfile,
                    // WARP over the JSON config (client: its proxies dial through awgproxy; server: awgproxy is the exit).
                    warpChainPort = warpChainPort,
                    warpExitPort = if (warpRelay != null) awgLocalPort(listenPort) else null,
                    warpRelay = warpRelay,
                )
            } else {
                assetPath = ensureGeoAssetPath(routingProfile)
                XrayConfig.build(
                    profile = xrayProfile,
                    listenPort = xrayPort,
                    listenHost = xrayHost,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    olcrtcChainPort = if (chained) chainPort else warpChainPort,
                    olcrtcChainUser = if (chained) socksUsername else "",
                    olcrtcChainPass = if (chained) socksPassword else "",
                    traffic = traffic.let { t ->
                        config.advanced?.let {
                            t.copy(
                                muxEnabled = it.muxEnabled,
                                muxProtocol = it.muxProtocol,
                                muxMaxConnections = it.muxMaxStreams,
                                fragmentEnabled = it.tlsFragment,
                            )
                        } ?: t
                    },
                    chainViaDialerProxy = warpChainPort != null,
                    keepFlowOnChain = warpChainPort != null,
                    warpRelay = warpRelay,
                    routingProfile = xrayRoutingProfile(routingProfile, assetPath),
                    secondProfile = if (isClientWarp) configuredSecondProfile else secondProfile,
                    // The "Обход LAN" toggle. Android passes it; desktop did not, so on the Xray core
                    // LAN bypass silently ran on the default no matter what the user set.
                    bypassLan = routing.bypassLan,
                    // FakeDNS from the imported JSON config — honored on sing-box, dropped on Xray.
                    fakeDnsSpec = config.fakeDns,
                )
            }
            if (config.fakeDns != null && rawXray.isNullOrBlank()) {
                log("FakeDNS spec present -> enabling Xray fakedns (pool ${config.fakeDns!!.inet4Range}, ${config.fakeDns!!.blockRegex.size} block rules)")
            }
            log("Starting Xray engine=${config.engine}, server=${xrayProfile.server}:${xrayProfile.serverPort}")
            if (assetPath.isNotEmpty()) YpTunCore.xraySetAssetPath(assetPath)
            YpTunCore.xrayStart(json)
            if (frontXray) {
                startSingBoxFront(
                    xrayPort = xrayPort,
                    listenHost = listenHost,
                    listenPort = listenPort,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    routing = routing,
                    traffic = traffic,
                    // xray already blackholes UDP/443 for TCP-only transports; leave the policy there.
                    blockQuic = false,
                    // Avoid a single plain TCP:53 DNS socket stalling over WARP + xhttp.
                    remoteDnsOverHttps = isClientWarp,
                )
            }
        } else {
            if (isAwg) log("AmneziaWG outbound: QUIC allowed + sniff-override→IPv4")
            if (isHy2) log("Hysteria2 outbound: QUIC allowed + sniff-override→IPv4")
            if (isTuic) log("TUIC outbound: QUIC allowed + sniff-override→IPv4")
            if (hasOpenVpn) log("OpenVPN endpoint: native sing-box 1.14 (TCP/UDP allowed)")
            log("Starting sing-box engine=${config.engine} via ${effectiveProfile.server}:${effectiveProfile.serverPort}" +
                if (requestedTun) " (in-core TUN + per-process rules)" else "")
            startSingBoxTunWithRetry(tunRequested = requestedTun) { tunIpv6 ->
                SingBoxConfig.build(
                    profile = effectiveProfile,
                    listenPort = listenPort,
                    listenHost = listenHost,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    olcrtcChainPort = if (chained) chainPort else warpChainPort.takeUnless { isClientWarp },
                    olcrtcChainUser = if (chained) socksUsername else "",
                    olcrtcChainPass = if (chained) socksPassword else "",
                    warpRelay = warpRelay,
                    autoDetectInterface = true,
                    routing = routing,
                    matchAppsByProcess = true,
                    traffic = traffic,
                    advanced = config.advanced,
                    routingProfile = routingProfile,
                    singboxGeositeBase = profilesState.singboxGeositeBase,
                    singboxGeoipBase = profilesState.singboxGeoipBase,
                    blockQuic = !isLocalUdpTunnel,
                    sniffOverrideDestination = isLocalUdpTunnel,
                    secondProfile = secondProfile,
                    fakeDnsSpec = config.fakeDns,
                    tunMode = requestedTun,
                    tunIpv6 = tunIpv6,
                    dnsStrategyOverride = if (requestedTun && !tunIpv6) "ipv4_only" else null,
                    splitTunnelMode = tunRequest?.splitMode ?: SingBoxConfig.SPLIT_TUNNEL_ALL,
                    splitTunnelProcesses = tunRequest?.processes ?: emptyList(),
                    tunExcludeAddresses = (tunRequest?.excludeAddresses.orEmpty() + extraTunExcludeAddresses).distinct(),
                    // Desktop always fronts sing-box with a TUN (in-core or external tun2socks); the OS
                    // funnels all DNS into it, so sing-box must hijack & resolve DNS itself (see param doc).
                    hijackDns = true,
                    // Plain UDP remote DNS (like the working Android path): with packet_encoding=xudp the
                    // vless tunnel carries UDP, so DNS is fast stateless packets instead of one long-lived
                    // DoH/TCP connection that periodically froze for 5-6s and blocked all resolution.
                    remoteDnsOverHttps = false,
                    // Trust Tunnel's SOCKS listener doesn't carry UDP-ASSOCIATE DNS ("Failed to send UDP ...
                    // -> 8.8.8.8:53: handler returned -1" in its log → every lookup stalls → page loads crawl).
                    // Resolve over TCP (SOCKS CONNECT) like Android does for local UDP tunnels.
                    preferTcpRemoteDns = (isTrustTunnel || isSstp) && secondProfile == null,
                    // Let the exit server resolve destination domains instead of forcing a client-side
                    // re-resolve per connection (which made every web connection wait on the single, flaky
                    // DoH-over-proxy channel → 30s stalls). No routing profile here = no geoip rules need a
                    // local IP, so domains pass straight through the vless tunnel. The server (IPv4) picks
                    // the address, so there's no user IPv6 leak. Keep family enforcement only for the local
                    // UDP tunnels that genuinely carry every family themselves.
                    forceFamilyResolve = false,
                    // SOCKS+HTTP inbound so desktop proxy mode can point the Windows system HTTP-proxy at it.
                    mixedInbound = true,
                    logFilePath = singBoxLogPath(),
                    cacheFilePath = singBoxCachePath(),
                )
            }
            tunHandledInCore = requestedTun
        }

        if (!awaitSocksPortOpen(listenPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("Proxy SOCKS port $listenPort did not open")
        }
        log("Proxy core ready on $listenHost:$listenPort")
        // WARP over AmneziaWG/WireGuard on the SERVER side: the core (and its UDP relay) is up - now start awgproxy.
        if (warpRelay != null && warpAwgIni != null) startWarpAwg(warpAwgIni, listenPort)
    }

    /** Raises awgproxy for the WARP INI on [awgLocalPort] (the same engine as a standalone AmneziaWG). */
    private suspend fun startWarpAwg(ini: String, socksPort: Int) {
        log("WARP: starting the WireGuard/AmneziaWG engine on 127.0.0.1:${awgLocalPort(socksPort)}")
        prepareAmneziaWgProxy(ProxyProfile(tag = "WARP", type = ProxyProfile.TYPE_AMNEZIAWG, awgConfig = ini), socksPort)
    }

    /** Verifies the running awgproxy SOCKS5 can actually open TCP to the exit server (mirrors Android). */
    private suspend fun checkWarpSocks(profile: ProxyProfile, socksPort: Int): Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val target = if (profile.rawXrayConfig.isNullOrBlank() &&
                profile.server.isNotBlank() && profile.serverPort in 1..65535
            ) java.net.InetSocketAddress.createUnresolved(profile.server, profile.serverPort)
            else java.net.InetSocketAddress.createUnresolved("1.1.1.1", 443)
            val socks = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", socksPort))
            try {
                java.net.Socket(socks).use { it.connect(target, 8_000) }
                true
            } catch (e: java.io.IOException) {
                log("WARP: SOCKS CONNECT to ${target.hostString}:${target.port} failed: ${e.message}")
                false
            }
        }

    // ---------------------------------------------------------------------------------------
    // sing-box front for the Xray core (desktop TUN mode)

    /**
     * Internal loopback port an Xray core listens on while a sing-box front owns the TUN.
     *
     * Clear of every other offset in use: +1 olcRTC chain / Xray's cascade loopback, +2 AmneziaWG,
     * +5 Trust Tunnel. XrayConfig derives its own cascade loopback from the port we hand it, so this
     * reserves +6 AND +7.
     */
    private fun singBoxFrontPort(socksPort: Int) = socksPort + 6

    /**
     * Puts a thin sing-box in front of an already-started Xray core: sing-box owns the system TUN
     * (wintun, auto_route) and relays everything into Xray's loopback SOCKS.
     *
     * WHY: xray-core has no TUN of its own, so every location that forces it — xhttp/splithttp, a
     * routing profile, an xhttp cascade — used to fall back to the external xjasonlyu/tun2socks
     * bridge. That bridge carries the OS's DNS as a SOCKS5 UDP ASSOCIATE, which stalls; it is the
     * very reason sing-box was moved to an in-core TUN in the first place, and nothing was ever done
     * for the Xray path. The tunnel came up and the servers pinged, but nothing resolved and no
     * connection completed. This is the same shape AmneziaWG and Trust Tunnel already use (a local
     * SOCKS fronted by sing-box), so it needs no new machinery.
     *
     * The front is deliberately DUMB: routing profile, QUIC policy, DNS hosts, FakeDNS and the RU
     * blocklist all live in the Xray config and must not be applied twice. It does not resolve
     * sniffed domains either, so Xray receives the DOMAIN its `domain:`/`geosite:` rules (and the
     * REALITY SNI) depend on.
     */
    private suspend fun startSingBoxFront(
        xrayPort: Int,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        routing: org.olcbox.app.data.model.RoutingRules,
        traffic: org.olcbox.app.data.model.TrafficSettings,
        blockQuic: Boolean,
        remoteDnsOverHttps: Boolean = false,
        extraBypassProcesses: List<String> = emptyList(),
    ) {
        if (!awaitSocksPortOpen(xrayPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("Xray SOCKS port $xrayPort did not open")
        }
        val credentials = if (socksUsername.isNotBlank()) {
            ",\"username\":\"$socksUsername\",\"password\":\"$socksPassword\""
        } else {
            ""
        }
        val frontProfile = ProxyProfile(
            tag = "xray",
            type = "socks",
            server = "127.0.0.1",
            serverPort = xrayPort,
            rawOutbound = "{\"type\":\"socks\",\"server\":\"127.0.0.1\"," +
                "\"server_port\":$xrayPort,\"version\":\"5\"$credentials}",
        )
        log("Fronting Xray with sing-box: in-core TUN on $listenHost:$listenPort → 127.0.0.1:$xrayPort")
        startSingBoxTunWithRetry(tunRequested = true) { tunIpv6 ->
            SingBoxConfig.build(
                profile = frontProfile,
                listenPort = listenPort,
                listenHost = listenHost,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                autoDetectInterface = true,
                routing = routing,
                matchAppsByProcess = true,
                // Everything policy-shaped is Xray's job here — see the doc above.
                traffic = traffic.copy(fakeDnsEnabled = false, blockRuDomains = false),
                routingProfile = null,
                blockQuic = blockQuic,
                forceFamilyResolve = false,
                remoteDnsOverHttps = remoteDnsOverHttps,
                // DNS goes to Xray as a plain SOCKS5 CONNECT instead of a UDP ASSOCIATE — the associate
                // path is exactly what died on the tun2socks bridge.
                preferTcpRemoteDns = true,
                tunMode = true,
                tunIpv6 = tunIpv6,
                dnsStrategyOverride = if (!tunIpv6) "ipv4_only" else null,
                splitTunnelMode = tunRequest?.splitMode ?: SingBoxConfig.SPLIT_TUNNEL_ALL,
                splitTunnelProcesses = tunRequest?.processes ?: emptyList(),
                extraBypassProcesses = extraBypassProcesses,
                tunExcludeAddresses = (tunRequest?.excludeAddresses.orEmpty() + extraTunExcludeAddresses).distinct(),
                mixedInbound = true,
                logFilePath = singBoxLogPath(),
                cacheFilePath = singBoxCachePath(),
            )
        }
        tunHandledInCore = true
        singBoxFrontActive = true
    }

    /**
     * Starts sing-box and, when in-core TUN fails to assign an IPv6 address (`set ipv6 address:
     * Element not found` on Windows hosts with IPv6 disabled or unbound on Wintun), tears down the
     * half-started instance and immediately retries with an IPv4-only TUN interface.
     */
    private fun startSingBoxTunWithRetry(
        tunRequested: Boolean,
        buildConfig: (tunIpv6: Boolean) -> String,
    ) {
        val initialIpv6 = !tunRequested || isHostIpv6AvailableForTun()
        try {
            YpTunCore.sbStart(buildConfig(initialIpv6))
        } catch (e: Throwable) {
            val msg = e.message.orEmpty()
            val isIpv6TunError = tunRequested && initialIpv6 && (
                msg.contains("set ipv6 address", ignoreCase = true) ||
                    (msg.contains("configure tun interface", ignoreCase = true) && msg.contains("ipv6", ignoreCase = true))
                )
            if (!isIpv6TunError) throw e
            log("IPv6 TUN address unavailable ($msg); retrying sing-box TUN in IPv4-only mode")
            runCatching { YpTunCore.sbStop() }
            YpTunCore.sbStart(buildConfig(false))
        }
    }

    private fun isHostIpv6AvailableForTun(): Boolean {
        if (org.olcbox.app.desktop.DesktopPaths.os != org.olcbox.app.desktop.DesktopOs.Windows) return true
        // HKLM\...\Tcpip6\Parameters\DisabledComponents bit 0xFF (or bit 0x10/0x01) disables IPv6 on non-tunnel/all interfaces.
        val disabled = runCatching {
            com.sun.jna.platform.win32.Advapi32Util.registryGetIntValue(
                com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE,
                "SYSTEM\\CurrentControlSet\\Services\\Tcpip6\\Parameters",
                "DisabledComponents",
            )
        }.getOrNull()
        if (disabled != null && ((disabled and 0xFF) == 0xFF || (disabled and 0x11) != 0)) {
            return false
        }
        return runCatching {
            java.nio.channels.DatagramChannel.open(java.net.StandardProtocolFamily.INET6).use { }
            true
        }.getOrDefault(false)
    }

    private val zapretServer = ZapretSocksServer()

    private fun currentProcessNames(): List<String> {
        val cmd = ProcessHandle.current().info().command().orElse("")
        val exe = cmd.substringAfterLast('\\').substringAfterLast('/').trim()
        return buildList {
            if (exe.isNotEmpty()) {
                add(exe)
                add(exe.lowercase())
            }
            add("YPtun.exe")
            add("yptun.exe")
            add("java.exe")
            add("javaw.exe")
        }.distinct()
    }

    private suspend fun startZapret(
        config: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
    ) {
        zapretRoot.stop()
        val front = requestedTun
        val physIndex = if (front) PhysicalInterface.index() else 0
        val protectTcp: (Socket) -> Unit = if (front && physIndex > 0) {
            { sock -> org.olcbox.app.vpn.zapret.bindZapretSocketToInterface(sock, physIndex, sock.localAddress is java.net.Inet6Address) }
        } else {
            {}
        }
        val protectUdp: (java.net.DatagramSocket) -> Unit = if (front && physIndex > 0) {
            { ds -> org.olcbox.app.vpn.zapret.bindZapretDatagramToInterface(ds, physIndex, ds.localAddress is java.net.Inet6Address) }
        } else {
            {}
        }
        val zapret = (config.zapret ?: org.olcbox.app.data.model.ZapretConfig()).normalized()
        val rootActive = if (zapret.rootMode) {
            zapretRoot.start(zapret)
        } else {
            false
        }
        val effectiveZapret = if (rootActive && zapret.rootSplitSni) {
            // Keep ClientHello unsplit up to MTU in userspace so the WinDivert helper sees the full SNI
            // and injects Fake badsum/badseq + 1+midsld disorder cleanly in one pass; oversized Post-Quantum
            // ClientHellos (>1250B) are split into <=1150B TLS records in ZapretSocksServer so SNI is never pushed past MSS.
            zapret.copy(
                rootMode = true,
                rootSplitSni = true,
                tlsRecSplit = false,
                tcpSplit = false,
                oob = false,
                disorder = false,
                httpHostTricks = false,
            )
        } else if (rootActive) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ZapretSocksServer.resolveRuntimeConfig(
                    config = zapret.copy(rootMode = true),
                    protectSocket = protectTcp,
                    protectDatagram = protectUdp,
                    forceRefresh = false,
                    log = log,
                )
            }.copy(rootMode = true)
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ZapretSocksServer.resolveRuntimeConfig(
                    config = zapret.copy(rootMode = false),
                    protectSocket = protectTcp,
                    protectDatagram = protectUdp,
                    forceRefresh = false,
                    log = log,
                )
            }.copy(rootMode = false)
        }
        val port = if (front) singBoxFrontPort(listenPort) else listenPort
        val host = if (front) "127.0.0.1" else listenHost
        requirePortFree(port) { "Zapret port $port is still in use" }
        zapretServer.start(
            config = effectiveZapret,
            listenHost = host,
            listenPort = port,
            socksUsername = if (front) "" else socksUsername,
            socksPassword = if (front) "" else socksPassword,
            protectSocket = protectTcp,
            protectDatagram = protectUdp,
            log = log,
        )
        if (!awaitSocksPortOpen(port, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("Zapret SOCKS port $port did not open")
        }
        log("Zapret ready on $host:$port (${effectiveZapret.summary()})")
        if (front) {
            val baseTraffic = JvmVpnSettings.loadTraffic()
            val zapretDns = effectiveZapret.dnsServer.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: org.olcbox.app.data.model.ZapretConfig.DEFAULT_DNS_SERVER
            startSingBoxFront(
                xrayPort = port,
                listenHost = listenHost,
                listenPort = listenPort,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                routing = loadRoutingExpandingAsn(),
                traffic = baseTraffic.copy(remoteDns = zapretDns),
                blockQuic = effectiveZapret.blockQuic,
                remoteDnsOverHttps = true,
                extraBypassProcesses = currentProcessNames(),
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // OpenFlux (mirrors OlcboxVpnService.startOpenFluxCore)

    /**
     * OpenFlux runs as a subprocess serving a SOCKS5 with the session credentials. In TUN mode it moves to
     * an internal port and a sing-box front owns the adapter — the same front the Xray path uses, and for
     * the same reason: the external tun2socks bridge sends DNS as SOCKS UDP, which OpenFlux (TCP only)
     * cannot carry, while the front sends DNS as a TCP CONNECT the client resolves through the tunnel.
     */
    private suspend fun startOpenFlux(
        config: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
    ) {
        val of = config.openFlux
        check(of != null && of.isComplete()) { "OpenFlux not configured" }
        // Optional proxy over the tunnel (as for MasterDNS): OpenFlux on the internal chain port with no
        // auth (the core dials it without credentials); the proxy core then owns listenPort / the TUN.
        val proxy = of.proxyLink.takeIf { it.isNotBlank() }?.let { link ->
            (ShareLinkParser.parse(link) ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy ?: it.proxy2 })
                ?.takeIf { it.isComplete() }
        }
        if (of.hasProxy() && proxy == null) {
            log("OpenFlux: proxy link present but could not be parsed — exiting via the exit node directly (no proxy)")
        }
        openFluxProxyActive = proxy != null
        val front = requestedTun && proxy == null
        val port = when {
            proxy != null -> chainOlcrtcPort(listenPort)
            front -> singBoxFrontPort(listenPort)
            else -> listenPort
        }
        val host = if (proxy != null || front) "127.0.0.1" else listenHost
        requirePortFree(port) { "OpenFlux port $port is still in use" }
        openFlux.start(
            of, host, port,
            socksUsername = if (proxy != null) "" else socksUsername,
            socksPassword = if (proxy != null) "" else socksPassword,
        )
        if (!awaitSocksPortOpen(port, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("OpenFlux SOCKS port $port did not open (${openFlux.exitDescription()})")
        }
        log("OpenFlux ready on $host:$port")
        if (proxy != null) {
            startProxyOverTunnel("OpenFlux", config, proxy, port, listenHost, listenPort, socksUsername, socksPassword) { p, g ->
                of.resolvedProxyCore(p, g)
            }
        } else if (front) {
            startSingBoxFront(
                xrayPort = port,
                listenHost = listenHost,
                listenPort = listenPort,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                routing = loadRoutingExpandingAsn(),
                traffic = JvmVpnSettings.loadTraffic(),
                // TCP-only tunnel: QUIC would only time out before apps fall back to TCP.
                blockQuic = true,
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // snolc (the adapter takes the session login itself and relays UDP, so no front is needed)

    private suspend fun startSnolc(
        config: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
    ) {
        val sc = config.snolc
        check(sc != null && sc.isComplete()) { "snolc not configured" }
        // Optional proxy over the tunnel: snolc moves to the internal chain port without a login (the
        // proxy core dials it without credentials) and the proxy core owns listenPort.
        val proxy = sc.proxyLink.takeIf { it.isNotBlank() }?.let { link ->
            (ShareLinkParser.parse(link) ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy ?: it.proxy2 })
                ?.takeIf { it.isComplete() }
        }
        if (sc.hasProxy() && proxy == null) {
            log("snolc: proxy link present but could not be parsed — exiting via the exit node directly (no proxy)")
        }
        snolcProxyActive = proxy != null
        val port = if (proxy != null) chainOlcrtcPort(listenPort) else listenPort
        val host = if (proxy != null) "127.0.0.1" else listenHost
        requirePortFree(port) { "snolc port $port is still in use" }
        snolc.start(
            sc, host, port,
            socksUsername = if (proxy != null) "" else socksUsername,
            socksPassword = if (proxy != null) "" else socksPassword,
        )
        if (!awaitSocksPortOpen(port, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("snolc SOCKS port $port did not open (${snolc.exitDescription()})")
        }
        log("snolc ready on $host:$port")
        if (proxy != null) {
            startProxyOverTunnel("snolc", config, proxy, port, listenHost, listenPort, socksUsername, socksPassword) { p, g ->
                sc.resolvedProxyCore(p, g)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // MasterDNS (mirrors OlcboxVpnService.startMasterDnsCore)

    /**
     * MasterDNS (DNS tunnel): the client serves a real SOCKS5 on the local port whose traffic rides
     * inside DNS queries to the MasterDnsVPN server, which is the internet exit — so the TUN bridge
     * consumes that port directly, credentials and all (unlike the dnstt forwarder this replaced, the
     * listener does terminate a SOCKS auth handshake). With a proxy link, MasterDNS moves to the
     * internal chain port — no-auth there, matching the core's credential-less chain detour — and an
     * Xray/sing-box core fronts it on [listenPort].
     */
    private suspend fun startMasterDns(
        config: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
    ) {
        val masterDns = config.masterDns
        check(masterDns != null && masterDns.isComplete()) { "MasterDNS not configured" }

        val proxy = masterDns.proxyLink.takeIf { it.isNotBlank() }?.let { link ->
            (ShareLinkParser.parse(link)
                ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy ?: it.proxy2 })
                ?.takeIf { it.isComplete() }
        }
        if (masterDns.proxyLink.isNotBlank() && proxy == null) {
            log("MasterDNS: proxy link present but could not be parsed — exiting via the MasterDNS SOCKS directly (no proxy)")
        }
        val useProxy = proxy != null
        masterDnsProxyActive = useProxy
        val masterDnsPort = if (useProxy) chainOlcrtcPort(listenPort) else listenPort

        requirePortFree(listenPort) { "SOCKS port $listenPort is still in use" }
        if (useProxy) {
            requirePortFree(masterDnsPort) { "MasterDNS internal port $masterDnsPort is still in use" }
        }

        val masterDnsDir = DesktopPaths.appDataDir().resolve("masterdns").toFile().apply { mkdirs() }
        masterDnsDir.resolve("smart_pool.json").writeText(masterDns.smartPoolConfigJson())

        val masterDnsAddr = "$listenHost:$masterDnsPort"
        log(
            "Starting MasterDNS on $masterDnsAddr (domains=${masterDns.domains}, " +
                "resolvers=${masterDns.resolvers}, smartPool=${masterDns.usesSmartPool()}, " +
                "encryption=${MasterDnsConfig.ENCRYPTION_LABELS.getOrElse(masterDns.encryptionMethod) { "?" }})"
        )
        runCatching { YpTunCore.masterDnsStop() }
        YpTunCore.masterDnsStart(
            workDir = masterDnsDir.absolutePath,
            domains = masterDns.domains,
            encryptionKey = masterDns.encryptionKey,
            encryptionMethod = masterDns.encryptionMethod,
            resolvers = masterDns.resolvers,
            listenAddr = masterDnsAddr,
            // The chain detour dials the internal port with no credentials, so it must run no-auth;
            // the user-facing port keeps the session credentials the bridge already offers.
            socksUser = if (useProxy) "" else socksUsername,
            socksPass = if (useProxy) "" else socksPassword,
            balancingStrategy = masterDns.balancingStrategy,
            packetDuplication = masterDns.packetDuplication,
        )
        if (!awaitSocksPortOpen(masterDnsPort, MOBILE_READY_TIMEOUT_MS)) {
            val detail = YpTunCore.masterDnsLastError().trim()
            throw IllegalStateException(
                "MasterDNS SOCKS port $masterDnsPort did not open" +
                    if (detail.isNotBlank()) " ($detail)" else ""
            )
        }
        log("MasterDNS ready on $masterDnsAddr")
        if (!useProxy) return

        startProxyOverTunnel("MasterDNS", config, proxy, masterDnsPort, listenHost, listenPort, socksUsername, socksPassword) { p, g ->
            masterDns.resolvedProxyCore(p, g)
        }
    }

    /**
     * Fronts a tunnel's local SOCKS ([tunnelPort], no auth) with a proxy core on [listenPort]: apps →
     * core → [proxy] → tunnel SOCKS → tunnel exit → internet. Shared by proxy-over-MasterDNS and
     * proxy-over-OpenFlux (mirrors OlcboxVpnService.startProxyOverTunnel). Both tunnels are slow and
     * TCP-only, which is what the tuning below is about.
     */
    private suspend fun startProxyOverTunnel(
        label: String,
        config: LocationConfig,
        proxy: ProxyProfile,
        tunnelPort: Int,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        resolveCore: (ProxyProfile, ProxyCore) -> ProxyCore,
    ) {
        val traffic = JvmVpnSettings.loadTraffic()
        val routing = loadRoutingExpandingAsn()
        val profilesState = JvmVpnSettings.loadRoutingProfiles()
        val routingProfile = resolveProfileExpandingAsn(profilesState, config.routingProfileId)
        val globalCore = JvmVpnSettings.loadAppBehavior().globalProxyCore
        val profileWantsXray = routingProfile != null &&
            (routingProfile.needsGeoFiles() || routingProfile.dnsHosts.isNotEmpty()) &&
            proxy.type in XRAY_SUPPORTED_TYPES
        val useXray = resolveCore(proxy, globalCore) == ProxyCore.Xray || profileWantsXray
        log("$label chaining proxy ${proxy.displayName()} over the tunnel (${if (useXray) "Xray" else "sing-box"})")

        if (useXray) {
            // xray owns no TUN — a sing-box front does, so the external tun2socks bridge (and its
            // stalling SOCKS-UDP DNS) is skipped here too. See [startSingBoxFront].
            val frontXray = requestedTun
            val xrayPort = if (frontXray) singBoxFrontPort(listenPort) else listenPort
            val xrayHost = if (frontXray) "127.0.0.1" else listenHost
            val assetPath = ensureGeoAssetPath(routingProfile)
            val xrayJson = XrayConfig.build(
                profile = proxy,
                listenPort = xrayPort,
                listenHost = xrayHost,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                olcrtcChainPort = tunnelPort,
                traffic = traffic,
                routingProfile = xrayRoutingProfile(routingProfile, assetPath),
                blockQuic = true,
                // Resolving every destination over the DNS tunnel stalls all traffic; the family stays
                // pinned by the bridge's v6 drop.
                forceFamilyResolve = false,
                // Chain at the SOCKET level, or a vless reality/xtls-vision exit loses its transport
                // and the server resets it.
                chainViaDialerProxy = true,
                // Xray's default 4s handshake budget is far too short for SOCKS5→VPS→proxy→TLS over a
                // DNS tunnel, and it killed every connection mid-handshake.
                handshakeTimeoutSec = 30,
                // A `direct` rule must still exit via the MasterDNS-сервер, never the real network.
                directViaBase = true,
            )
            activeProxyCore = ProxyCore.Xray
            if (assetPath.isNotEmpty()) YpTunCore.xraySetAssetPath(assetPath)
            YpTunCore.xrayStart(xrayJson)
            if (frontXray) {
                startSingBoxFront(
                    xrayPort = xrayPort,
                    listenHost = listenHost,
                    listenPort = listenPort,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    routing = routing,
                    traffic = traffic,
                    blockQuic = false,
                )
            }
        } else {
            val json = SingBoxConfig.build(
                profile = proxy,
                listenPort = listenPort,
                listenHost = listenHost,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                olcrtcChainPort = tunnelPort,
                autoDetectInterface = true,
                routing = routing,
                matchAppsByProcess = true,
                traffic = traffic,
                routingProfile = routingProfile,
                singboxGeositeBase = profilesState.singboxGeositeBase,
                singboxGeoipBase = profilesState.singboxGeoipBase,
                blockQuic = true,
                // Both resolve opt-outs: a per-connection DNS round-trip through the proxy through the
                // DNS tunnel is fatal for throughput. See the Android path for the full reasoning.
                forceFamilyResolve = false,
                allowLocalResolve = false,
                directViaBase = true,
                mixedInbound = true,
                hijackDns = true,
                tunMode = requestedTun,
                splitTunnelMode = tunRequest?.splitMode ?: SingBoxConfig.SPLIT_TUNNEL_ALL,
                splitTunnelProcesses = tunRequest?.processes ?: emptyList(),
                tunExcludeAddresses = tunRequest?.excludeAddresses ?: emptyList(),
                logFilePath = singBoxLogPath(),
                cacheFilePath = singBoxCachePath(),
            )
            activeProxyCore = ProxyCore.SingBox
            YpTunCore.sbStart(json)
            tunHandledInCore = requestedTun
        }

        if (!awaitSocksPortOpen(listenPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("$label proxy SOCKS port $listenPort did not open")
        }
        log("$label proxy ready on $listenHost:$listenPort")
    }

    // ---------------------------------------------------------------------------------------
    // VK-TURN (mirrors OlcboxVpnService.startVkTurnCore)

    private suspend fun startVkTurn(
        config: LocationConfig,
        listenHost: String,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        val vk = config.vkturn
        check(vk?.usesTurnable() != true) {
            "Turnable пока поддерживается только Android-сборкой (клиент — отдельный Android-процесс)."
        }
        // Clamp the exit's WireGuard/AmneziaWG MTU to what the VK TURN + DTLS + RTP-obf path can carry
        // — a panel link's 1280/1420 does not fail loudly, it just silently drops full-size segments.
        var profile = VkTurnComposer.clampVkTurnMtu(config.proxy)
        val usesWdtt = vk?.usesWdtt() == true
        // qWDTT Raw serves its tunnel as a local SOCKS5 on the AmneziaWG exit's port, so it rides that
        // branch (chain proxy, routing, DNS) — same as OlcboxVpnService.
        val wdttRaw = usesWdtt && vk?.wdttPlus?.rawMode == true
        // csqtt serves its tunnel as a local SOCKS5 (the bridge) — the same AmneziaWG-shaped exit.
        val usesCsqtt = vk?.usesCsqtt() == true
        val outboundType = if (wdttRaw || usesCsqtt) VkTurnConfig.OUTBOUND_AMNEZIAWG
            else vk?.outbound?.ifBlank { VkTurnConfig.OUTBOUND_WIREGUARD } ?: VkTurnConfig.OUTBOUND_WIREGUARD
        val outboundConfigured = when {
            // WDTT fetches its WireGuard config FROM the server (GETCONF), so the user stores no WG
            // keys and there is nothing to validate up front — see LocationViewModel's matching gate.
            usesWdtt -> true
            usesCsqtt -> vk?.csqttPeer?.isNotBlank() == true // the server hands the tunnel address over
            outboundType == VkTurnConfig.OUTBOUND_AMNEZIAWG -> !profile?.awgConfig.isNullOrBlank()
            outboundType == VkTurnConfig.OUTBOUND_PROXY -> profile != null &&
                profile.server.isNotBlank() && profile.serverPort in 1..65535
            else -> !profile?.rawOutbound.isNullOrBlank()
        }
        val vkBehavior = JvmVpnSettings.loadAppBehavior()
        check(vk != null && vk.isComplete(vkBehavior.hasVkAccountSession()) && outboundConfigured) { "VK-TURN not configured" }

        requirePortFree(listenPort) { "SOCKS port $listenPort is still in use" }

        val listenAddr = "127.0.0.1:${vk.listenPort}"
        if (usesCsqtt) {
            // csqtt core: the Rust client behind the Go bridge, which serves the tunnel as a SOCKS5 on
            // the AmneziaWG exit's port. Awaited at the gate below, after the settings preparation.
            val (bridgeExe, clientExe) = DesktopNativeAssets.resolveCsqttBinaries()
            log(
                "Starting VK-TURN csqtt core (peer=${vk.csqttPeerAddr()}, " +
                    "workers=${vk.csqttWorkers.takeIf { it > 0 }?.toString() ?: "auto"}, " +
                    "turn-tcp=${vk.csqtt.turnTcp}, obfs=${if (vk.csqtt.obfsVideo) "video" else "audio"}, " +
                    "fp=${vk.csqtt.fingerprint})"
            )
            csqtt.launch(
                bridgeExe.toString(),
                vk.csqttCoreOptionsJson(
                    client = clientExe.toString(),
                    listen = "127.0.0.1:${awgLocalPort(listenPort)}",
                    deviceId = deviceId,
                ),
            )
        } else if (usesWdtt) {
            // WDTT core (wg-turn-client): dials the wdtt-server purely by IP[:port] over VK call links
            // and hands back the WireGuard config we build the outbound from.
            val peerAddr = vk.wdttDialAddr()
            val coreListen = if (wdttRaw) "127.0.0.1:${awgLocalPort(listenPort)}" else listenAddr
            log(
                "Starting VK-TURN qWDTT core on $coreListen (mode=${if (wdttRaw) "raw" else "wg"}, peer=$peerAddr, " +
                    "workers=${vk.wdttWorkers.takeIf { it > 0 }?.toString() ?: "auto"}, " +
                    "turn-tcp=${vk.wdttPlus.rtNetworkMode}, obfs=${if (vk.wdttPlus.obfsVideo) "video" else "audio"})"
            )
            YpTunCore.wdttStart(
                vk.wdttCoreOptionsJson(
                    listen = coreListen,
                    deviceId = deviceId,
                    vkCookies = vkBehavior.vkAccountCookies,
                    vkUserAgent = vkBehavior.vkAccountUserAgent,
                    teamsCacheFile = org.olcbox.app.desktop.DesktopPaths.appDataDir().resolve("wdtt-teams-cache.json").toString(),
                )
            )
        } else {
            // bond=1 в старых ссылках ядро 3.2.0 игнорирует — вырезать его больше не нужно.
            val freeturnUri = vk.uri
            log("Starting VK-TURN freeturn listener on $listenAddr")
            YpTunCore.ftSetAutoCaptcha(vk.autoCaptcha)
            YpTunCore.ftSetVkSession(vkBehavior.vkAccountCookies, vkBehavior.vkAccountUserAgent)
            YpTunCore.ftStart(freeturnUri, listenAddr, vk.vkLink, vk.streams)
        }

        // ---- The relay handshake (VK auth → DTLS → TURN allocation) is now IN FLIGHT ----
        // The settings/geo preparation below does not depend on it and is not free (ASN selectors are
        // resolved to CIDRs, which fetches on a cold cache), so run it HERE, overlapping the handshake,
        // instead of stacking its time on top of an already-slow connect.
        val routing = loadRoutingExpandingAsn()
        // WG / freeturn TCP is IPv4-only → force A-only DNS so dual-stack sites don't dead-end.
        val traffic = JvmVpnSettings.loadTraffic().copy(domainStrategy = "ipv4_only")
        val profilesState = JvmVpnSettings.loadRoutingProfiles()
        // The location's routing profile (was hard-coded null: the profile chosen in the UI was ignored
        // on every VK-TURN exit, so "direct" sites went through the tunnel).
        val routingProfile: RoutingProfile? = resolveProfileExpandingAsn(profilesState, config.routingProfileId)
        if (routingProfile == null) {
            log("Routing: NO profile applied — all traffic via the VK-TURN tunnel")
        } else {
            log("Routing: applying '${routingProfile.displayName()}'")
        }

        // ---- Relay-ready gate: bring the tunnel up only behind a live TURN stream ----
        if (usesCsqtt) {
            val up = csqtt.awaitReady(VKTURN_RELAY_READY_TIMEOUT_MS.toLong())
                ?: throw IllegalStateException(org.olcbox.app.vpn.csqtt.CsqttBridge.noTunnelMessage(csqtt.lastError()))
            profile = localSocksProfile("csqtt", awgLocalPort(listenPort))
            log("VK-TURN csqtt up (${up.ip}, DNS ${up.dns.joinToString(",")}, MTU ${up.mtu}); SOCKS on ${awgLocalPort(listenPort)}")
        } else if (usesWdtt) {
            // The config only arrives once the first worker has a VK TURN session up, so waiting on it
            // doubles as the relay-ready gate (same as the Android OnConfig path).
            val wgConf = YpTunCore.wdttWaitConfig(VKTURN_RELAY_READY_TIMEOUT_MS)
            when {
                wdttRaw && wgConf?.startsWith("RAWCONF:") == true -> {
                    profile = localSocksProfile("qWDTT Raw", awgLocalPort(listenPort))
                    log("VK-TURN WDTT Raw up (${wgConf.removePrefix("RAWCONF:")}); SOCKS on ${awgLocalPort(listenPort)}")
                }
                wdttRaw -> throw IllegalStateException(
                    "WDTT Raw: no address from the server — is -listen-raw on port " +
                        "${vk.wdttPlus.rawPortOrDefault()} enabled? (redeploy with auto-install)" +
                        YpTunCore.wdttLastError().takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                )
                wgConf != null -> {
                    profile = buildWdttWgProfile(wgConf, vk.listenPort)
                    log("VK-TURN WDTT relay up; WireGuard config from server applied")
                }
                !profile?.rawOutbound.isNullOrBlank() ->
                    log("VK-TURN WDTT: no GETCONF — falling back to the stored WireGuard config")
                else -> throw IllegalStateException(
                    "WDTT: no WireGuard config from server (GETCONF) and none stored" +
                        YpTunCore.wdttLastError().takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                )
            }
        } else if (awaitVkTurnRelayReady(VKTURN_RELAY_READY_TIMEOUT_MS)) {
            log("VK-TURN relay up (${YpTunCore.ftConnectedStreams()} stream(s)); starting WireGuard")
        } else {
            log("VK-TURN relay not ready yet; starting outbound anyway (will retry)")
        }

        activeProxyCore = ProxyCore.SingBox
        val exitProfile = requireNotNull(profile)

        // Chained exit proxy on top of the tunnel — WireGuard/WDTT AND AmneziaWG (the AWG exit is a
        // local SOCKS, so the chain rides it as a base detour, like MasterDNS does).
        val chainProxy = if (outboundType != VkTurnConfig.OUTBOUND_PROXY) {
            vk.chainProxyLink.takeIf { it.isNotBlank() }
                ?.let { ShareLinkParser.parse(it) }?.takeIf { it.isComplete() }
        } else null

        // AmneziaWG exit: raise its local SOCKS up front — BOTH cores route through it now.
        val awgSocks = if (outboundType == VkTurnConfig.OUTBOUND_AMNEZIAWG) {
            prepareAmneziaWgProxy(exitProfile, listenPort)
        } else null

        val proxyForCore = when (outboundType) {
            VkTurnConfig.OUTBOUND_PROXY -> exitProfile
            else -> chainProxy
        }
        // AmneziaWG no longer blocks Xray: it used to, which silently killed every second proxy only
        // Xray can serve (xhttp/splithttp, a raw Xray config, an explicit "Xray" core choice) — the
        // chain was force-built on sing-box, which cannot speak those transports.
        // A geo-based profile forces Xray (sing-box has no native geo selectors for it here) when the
        // exit/chain proxy is one Xray can serve; plain WireGuard/AWG without a proxy stays on sing-box.
        val profileWantsXray = routingProfile != null &&
            (routingProfile.needsGeoFiles() || routingProfile.dnsHosts.isNotEmpty()) &&
            proxyForCore != null && proxyForCore.type in XRAY_SUPPORTED_TYPES
        val useXray = proxyForCore != null &&
            (vk.resolvedProxyCore(proxyForCore) == ProxyCore.Xray || profileWantsXray)

        if (useXray) {
            val assetPath = ensureGeoAssetPath(routingProfile)
            val xrayProfile = xrayRoutingProfile(routingProfile, assetPath)
            // Same as the Standard/Chain path: xray owns no TUN, so a sing-box front does (and the
            // external tun2socks bridge — with its stalling SOCKS-UDP DNS — is skipped entirely).
            val frontXray = requestedTun
            val xrayPort = if (frontXray) singBoxFrontPort(listenPort) else listenPort
            val xrayHost = if (frontXray) "127.0.0.1" else listenHost
            val xrayJson = if (outboundType == VkTurnConfig.OUTBOUND_PROXY) {
                log("VK-TURN exit: proxy ${exitProfile.displayName()} over VK (tcp, Xray)")
                XrayConfig.build(
                    profile = exitProfile,
                    listenPort = xrayPort,
                    listenHost = xrayHost,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    logLevel = "debug",
                    traffic = traffic,
                    routingProfile = xrayProfile,
                    blockQuic = false,
                )
            } else if (outboundType == VkTurnConfig.OUTBOUND_AMNEZIAWG) {
                log("VK-TURN chaining proxy ${chainProxy!!.displayName()} over AmneziaWG (Xray)")
                XrayConfig.build(
                    profile = chainProxy,
                    // The AmneziaWG tunnel is a LOCAL SOCKS (awgproxy), so the chain rides it as a base
                    // detour — the same wiring MasterDNS uses for its own local SOCKS tunnel.
                    olcrtcChainPort = awgLocalPort(listenPort),
                    listenPort = xrayPort,
                    listenHost = xrayHost,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    logLevel = "debug",
                    traffic = traffic,
                    routingProfile = xrayProfile,
                    blockQuic = false,
                    // Socket-level chaining keeps a vless reality/xtls-vision exit's own transport intact;
                    // proxySettings would re-wrap it and the server resets the malformed handshake.
                    chainViaDialerProxy = true,
                    // `direct` traffic exits through the AWG-over-VK tunnel, never the real network.
                    directViaBase = true,
                )
            } else {
                log("VK-TURN chaining proxy ${chainProxy!!.displayName()} over WireGuard (Xray)")
                XrayConfig.build(
                    profile = chainProxy,
                    wireguardBase = exitProfile,
                    listenPort = xrayPort,
                    listenHost = xrayHost,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    logLevel = "debug",
                    traffic = traffic,
                    routingProfile = xrayProfile,
                    blockQuic = false,
                )
            }
            activeProxyCore = ProxyCore.Xray
            log("Starting Xray (VK-TURN, $outboundType) via $listenAddr")
            if (assetPath.isNotEmpty()) YpTunCore.xraySetAssetPath(assetPath)
            YpTunCore.xrayStart(xrayJson)
            if (frontXray) {
                startSingBoxFront(
                    xrayPort = xrayPort,
                    listenHost = listenHost,
                    listenPort = listenPort,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    routing = routing,
                    traffic = traffic,
                    // VK-TURN carries UDP natively — never blackhole QUIC on this engine.
                    blockQuic = false,
                )
            }
        } else {
            val json = when (outboundType) {
                VkTurnConfig.OUTBOUND_AMNEZIAWG -> {
                    if (chainProxy != null) {
                        log("VK-TURN chaining proxy ${chainProxy.displayName()} over AmneziaWG")
                    } else {
                        log("VK-TURN exit: AmneziaWG over VK")
                    }
                    SingBoxConfig.build(
                        // With a chain proxy the chain IS the exit and dials THROUGH the AWG SOCKS as a
                        // base detour ([olcrtcChainPort]) — not as a `secondProfile` cascade, which gave
                        // the tunnel no base tag, so `direct` traffic leaked straight past it.
                        profile = chainProxy ?: requireNotNull(awgSocks),
                        olcrtcChainPort = if (chainProxy != null) awgLocalPort(listenPort) else null,
                        listenPort = listenPort,
                        listenHost = listenHost,
                        socksUsername = socksUsername,
                        socksPassword = socksPassword,
                        autoDetectInterface = true,
                        routing = routing,
                        matchAppsByProcess = true,
                        traffic = traffic,
                        routingProfile = routingProfile,
                        singboxGeositeBase = profilesState.singboxGeositeBase,
                        singboxGeoipBase = profilesState.singboxGeoipBase,
                        logLevel = "debug",
                        dnsStrategyOverride = "ipv4_only",
                        blockQuic = false,
                        // Full UDP tunnel behind a local SOCKS: always sniff, so an app's own IPv6
                        // literal is replaced by its domain and re-resolved to IPv4 instead of dying on
                        // the strict `::/0` backstop.
                        sniffOverrideDestination = true,
                        // Without a chain proxy the tunnel's DNS would ride the flaky SOCKS UDP-ASSOCIATE
                        // path; resolve over TCP (CONNECT) instead. A chain proxy carries DNS itself.
                        preferTcpRemoteDns = chainProxy == null,
                        // `direct` traffic exits through the AWG-over-VK tunnel, never the real network.
                        directViaBase = chainProxy != null,
                        tunMode = requestedTun,
                        splitTunnelMode = tunRequest?.splitMode ?: SingBoxConfig.SPLIT_TUNNEL_ALL,
                        splitTunnelProcesses = tunRequest?.processes ?: emptyList(),
                        tunExcludeAddresses = (tunRequest?.excludeAddresses.orEmpty() + extraTunExcludeAddresses).distinct(),
                        // SOCKS+HTTP so desktop proxy mode can point the Windows system proxy here.
                        mixedInbound = true,
                        logFilePath = singBoxLogPath(),
                        cacheFilePath = singBoxCachePath(),
                    )
                }

                VkTurnConfig.OUTBOUND_PROXY -> {
                    log("VK-TURN exit: proxy ${exitProfile.displayName()} over VK (tcp)")
                    SingBoxConfig.build(
                        profile = exitProfile,
                        listenPort = listenPort,
                        listenHost = listenHost,
                        socksUsername = socksUsername,
                        socksPassword = socksPassword,
                        autoDetectInterface = true,
                        routing = routing,
                        matchAppsByProcess = true,
                        traffic = traffic,
                        routingProfile = routingProfile,
                        singboxGeositeBase = profilesState.singboxGeositeBase,
                        singboxGeoipBase = profilesState.singboxGeoipBase,
                        logLevel = "debug",
                        dnsStrategyOverride = "ipv4_only",
                        blockQuic = false,
                        tunMode = requestedTun,
                        splitTunnelMode = tunRequest?.splitMode ?: SingBoxConfig.SPLIT_TUNNEL_ALL,
                        splitTunnelProcesses = tunRequest?.processes ?: emptyList(),
                        tunExcludeAddresses = (tunRequest?.excludeAddresses.orEmpty() + extraTunExcludeAddresses).distinct(),
                        // SOCKS+HTTP so desktop proxy mode can point the Windows system proxy here.
                        mixedInbound = true,
                        logFilePath = singBoxLogPath(),
                        cacheFilePath = singBoxCachePath(),
                    )
                }

                else -> {
                    if (chainProxy != null) {
                        log("VK-TURN chaining proxy ${chainProxy.displayName()} over WireGuard")
                        SingBoxConfig.build(
                            profile = chainProxy,
                            wireguardBase = exitProfile,
                            listenPort = listenPort,
                            listenHost = listenHost,
                            socksUsername = socksUsername,
                            socksPassword = socksPassword,
                            autoDetectInterface = true,
                            routing = routing,
                            matchAppsByProcess = true,
                            traffic = traffic,
                            routingProfile = routingProfile,
                            singboxGeositeBase = profilesState.singboxGeositeBase,
                            singboxGeoipBase = profilesState.singboxGeoipBase,
                            logLevel = "debug",
                            dnsStrategyOverride = "ipv4_only",
                            blockQuic = false,
                            tunMode = requestedTun,
                            splitTunnelMode = tunRequest?.splitMode ?: SingBoxConfig.SPLIT_TUNNEL_ALL,
                            splitTunnelProcesses = tunRequest?.processes ?: emptyList(),
                            tunExcludeAddresses = (tunRequest?.excludeAddresses.orEmpty() + extraTunExcludeAddresses).distinct(),
                            // SOCKS+HTTP so desktop proxy mode can point the Windows system proxy here.
                            mixedInbound = true,
                            logFilePath = singBoxLogPath(),
                            cacheFilePath = singBoxCachePath(),
                        )
                    } else {
                        SingBoxConfig.build(
                            profile = exitProfile,
                            listenPort = listenPort,
                            listenHost = listenHost,
                            socksUsername = socksUsername,
                            socksPassword = socksPassword,
                            autoDetectInterface = true,
                            routing = routing,
                            matchAppsByProcess = true,
                            traffic = traffic,
                            routingProfile = routingProfile,
                            singboxGeositeBase = profilesState.singboxGeositeBase,
                            singboxGeoipBase = profilesState.singboxGeoipBase,
                            logLevel = "debug",
                            dnsStrategyOverride = "ipv4_only",
                            blockQuic = false,
                            tunMode = requestedTun,
                            splitTunnelMode = tunRequest?.splitMode ?: SingBoxConfig.SPLIT_TUNNEL_ALL,
                            splitTunnelProcesses = tunRequest?.processes ?: emptyList(),
                            tunExcludeAddresses = (tunRequest?.excludeAddresses.orEmpty() + extraTunExcludeAddresses).distinct(),
                            // SOCKS+HTTP so desktop proxy mode can point the Windows system proxy here.
                            mixedInbound = true,
                            logFilePath = singBoxLogPath(),
                            cacheFilePath = singBoxCachePath(),
                        )
                    }
                }
            }
            log("Starting sing-box (VK-TURN, $outboundType) via $listenAddr" +
                if (requestedTun) " (in-core TUN)" else "")
            YpTunCore.sbStart(json)
            // This was MISSING: the configs above are built with `tunMode = requestedTun`, so sing-box
            // raises the wintun adapter with auto_route — but the manager was never told, so it ALSO
            // started tun2socks on its own adapter with 0.0.0.0/1 + 128.0.0.0/1 at metric 1. Two TUNs
            // fought over the default route and VK-TURN carried nothing.
            tunHandledInCore = requestedTun
        }

        if (!awaitSocksPortOpen(listenPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("VK-TURN SOCKS port $listenPort did not open")
        }
        log("VK-TURN ready on $listenHost:$listenPort")
    }

    /**
     * WireGuard outbound over the local WDTT listener, built from the config the wdtt-server returns.
     * Mirrors OlcboxVpnService.buildWdttWgProfile, including the MTU clamp: the server advertises 1280,
     * but through VK TURN + DTLS + RTP-obf the real path MTU is well under that and 1280 black-holes
     * large packets (uploads / TLS handshakes stall).
     */
    private fun buildWdttWgProfile(wgConf: String, listenPort: Int): ProxyProfile {
        var priv = ""
        var pub = ""
        var addr = ""
        var mtu = 0
        for (raw in wgConf.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("[") || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val k = line.substring(0, eq).trim().lowercase()
            val v = line.substring(eq + 1).trim()
            when (k) {
                "privatekey" -> priv = v
                "publickey" -> pub = v
                "address" -> if (addr.isEmpty()) addr = v.substringBefore(',').trim()
                "mtu" -> mtu = v.toIntOrNull() ?: 0
            }
        }
        val localAddr = if (addr.isNotEmpty()) "\"$addr\"" else ""
        val effMtu = (if (mtu > 0) mtu else 1200).coerceAtMost(1200)
        val json = buildString {
            append("{")
            append("\"type\":\"wireguard\",")
            append("\"server\":\"127.0.0.1\",")
            append("\"server_port\":$listenPort,")
            append("\"local_address\":[$localAddr],")
            append("\"private_key\":\"$priv\",")
            append("\"peer_public_key\":\"$pub\",")
            append("\"mtu\":$effMtu")
            append("}")
        }
        return ProxyProfile(
            tag = "WDTT",
            type = "wireguard",
            server = "127.0.0.1",
            serverPort = listenPort,
            rawOutbound = json,
        )
    }

    /**
     * Waits for the first VK-TURN stream. A manual VK captcha stops the clock the way Android does:
     * the user needs far more than [timeoutMs] to solve one, and giving up mid-solve starts the
     * WireGuard outbound against a relay that is not there yet. The captcha page is served by
     * freeturn on localhost and opens in its OWN browser window ([DesktopUriLauncher.openBrowserWindow]
     * drives the user's browser in application mode — there is no embedded web engine in this build),
     * so it reads as a step of connecting instead of a lost tab.
     */
    private suspend fun awaitVkTurnRelayReady(timeoutMs: Int): Boolean {
        var deadline = System.currentTimeMillis() + timeoutMs
        var openedCaptcha = ""
        while (System.currentTimeMillis() < deadline) {
            if (YpTunCore.ftConnectedStreams() > 0) return true
            val captcha = YpTunCore.ftCaptchaUrl()
            if (captcha.isNotBlank() && captcha != openedCaptcha) {
                openedCaptcha = captcha
                log("VK просит капчу — открываю $captcha в отдельном окне браузера")
                // A separate browser window, NOT explorer.exe: handed an `http://localhost:<port>/…`
                // URL explorer can decide it is a network location and open a File Explorer window —
                // which is what users saw instead of the captcha page.
                if (!DesktopUriLauncher.openBrowserWindow(captcha)) {
                    log("Не удалось открыть браузер — решите капчу вручную по адресу $captcha")
                }
                DesktopToast.show(
                    org.olcbox.app.ui.i18n.stringsFor(org.olcbox.app.ui.i18n.LocalizationState.effective)
                        .vkCaptchaTitle
                )
            }
            // freeturn gives up on a manual captcha by itself (3 min), so this cannot wait forever.
            if (YpTunCore.ftCaptchaActive()) deadline = System.currentTimeMillis() + timeoutMs
            // Tight poll: this is time the user spends watching "Connecting", and the check is a single
            // atomic read in the core.
            delay(50)
        }
        return false
    }

    // ---------------------------------------------------------------------------------------
    // Local UDP tunnels (AmneziaWG / Hysteria2 → local SOCKS), mirrors prepare*Proxy on Android

    private suspend fun prepareAmneziaWgProxy(profile: ProxyProfile, socksPort: Int): ProxyProfile {
        if (profile.type != ProxyProfile.TYPE_AMNEZIAWG) return profile
        runCatching { YpTunCore.awgStop() }
        val port = awgLocalPort(socksPort)
        val listen = "127.0.0.1:$port"
        log("Starting AmneziaWG SOCKS on $listen")
        YpTunCore.awgStart(profile.awgConfig, listen)
        if (!awaitSocksPortOpen(port, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("AmneziaWG SOCKS port $port did not open")
        }
        return localSocksProfile(profile.tag.ifBlank { "AmneziaWG" }, port)
    }

    private suspend fun prepareSstpProxy(profile: ProxyProfile, socksPort: Int): ProxyProfile {
        if (profile.type != ProxyProfile.TYPE_SSTP) return profile
        runCatching { YpTunCore.sstpStop() }
        val port = sstpLocalPort(socksPort)
        val listen = "127.0.0.1:$port"
        val cfgJson = org.olcbox.app.vpn.SstpConfigJson.encode(profile)
        log("Starting SSTP SOCKS on $listen -> ${profile.server}:${profile.serverPort}")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            YpTunCore.sstpStart(cfgJson, listen)
        }
        if (!awaitSocksPortOpen(port, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("SSTP SOCKS port $port did not open")
        }
        return localSocksProfile(profile.tag.ifBlank { "SSTP" }, port)
    }

    /** A SOCKS5 outbound to a loopback listener one of our cores serves (AmneziaWG, qWDTT Raw). */
    private fun localSocksProfile(tag: String, port: Int): ProxyProfile = ProxyProfile(
        tag = tag,
        type = "socks",
        server = "127.0.0.1",
        serverPort = port,
        rawOutbound = "{\"type\":\"socks\",\"server\":\"127.0.0.1\",\"server_port\":$port,\"version\":\"5\"}",
    )

    /**
     * Starts the AdGuard Trust Tunnel client from the profile's `tt://` deep link and returns a SOCKS
     * proxy pointing at its local listener, so the proxy core routes through it exactly like it does
     * through AmneziaWG. Mirrors prepareTrustTunnelProxy on Android (which uses the in-process AAR).
     */
    private suspend fun prepareTrustTunnelProxy(profile: ProxyProfile, socksPort: Int): ProxyProfile {
        if (profile.type != ProxyProfile.TYPE_TRUSTTUNNEL) return profile
        val port = trustTunnelLocalPort(socksPort)
        trustTunnel.start(profile.ttConfig, port)
        if (!awaitSocksPortOpen(port, MOBILE_READY_TIMEOUT_MS)) {
            trustTunnel.stop()
            throw IllegalStateException("Trust Tunnel SOCKS port $port did not open")
        }
        if (!trustTunnel.awaitTunnelReady(port)) log("Trust Tunnel: endpoint session not confirmed, continuing")
        val raw = "{\"type\":\"socks\",\"server\":\"127.0.0.1\"," +
            "\"server_port\":$port,\"version\":\"5\"}"
        return ProxyProfile(
            tag = profile.tag.ifBlank { "Trust Tunnel" },
            type = "socks",
            server = "127.0.0.1",
            serverPort = port,
            rawOutbound = raw,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Geo assets / routing-profile degradation (mirrors Android helpers)

    /**
     * Geo .dat for a VERBATIM user config's own geosite:/geoip: selectors. Unlike [ensureGeoAssetPath]
     * this is NOT gated on an app routing profile — the config asked for geo matching itself, so the db
     * is fetched from the profile's sources or the global defaults. Empty string = download failed
     * (blocked network, nothing cached), and the caller then strips the selectors so the config loads.
     */
    private fun ensureRawConfigGeoAssetPath(profile: RoutingProfile?): String {
        val state = JvmVpnSettings.loadRoutingProfiles()
        val geoip = profile?.geoipUrl?.takeIf { it.isNotBlank() } ?: state.geoipUrl
        val geosite = profile?.geositeUrl?.takeIf { it.isNotBlank() } ?: state.geositeUrl
        val ok = runCatching { JvmGeoAssets.ensureAssets(geoip, geosite) }.getOrDefault(false)
        return if (ok) JvmGeoAssets.assetDir().absolutePath else ""
    }

    private fun ensureGeoAssetPath(profile: RoutingProfile?): String {
        if (profile == null || !profile.needsGeoFiles()) return ""
        val state = JvmVpnSettings.loadRoutingProfiles()
        val geoip = profile.geoipUrl.ifBlank { state.geoipUrl }
        val geosite = profile.geositeUrl.ifBlank { state.geositeUrl }
        val ok = JvmGeoAssets.ensureAssets(geoip, geosite)
        return if (ok) {
            log("Geo databases ready for routing profile '${profile.displayName()}'")
            JvmGeoAssets.assetDir().absolutePath
        } else {
            log("Geo databases unavailable; profile geo rules will be skipped on Xray")
            ""
        }
    }

    /**
     * The routing profile for [locationProfileId] with its `asn:N` selectors replaced by the
     * operator's CIDRs — the desktop twin of OlcboxVpnService.resolveProfileExpandingAsn.
     *
     * Both cores DROP selectors they can't parse, so without this every `asn:` rule silently did
     * nothing on desktop and the profile looked half-applied. Unresolvable ASNs are still dropped,
     * but the rest of the profile is unaffected.
     */
    private suspend fun resolveProfileExpandingAsn(
        state: org.olcbox.app.data.model.RoutingProfilesState,
        locationProfileId: String?,
    ): RoutingProfile? {
        val profile = state.resolve(locationProfileId) ?: return null
        val asns = profile.referencedAsns()
        if (asns.isEmpty()) return profile
        val cidrs = runCatching { JvmAsnResolver.ensure(asns) }.getOrDefault(emptyMap())
        log("Routing: expanded ${cidrs.size}/${asns.size} ASN selector(s) to CIDRs")
        return profile.expandAsn(cidrs)
    }

    /**
     * [JvmVpnSettings.loadRouting] with the manual rules' `asn:` selectors and app regexes expanded,
     * as on Android. The app list is EXE names here (matched with sing-box `process_name`), so the
     * regex is resolved against running processes instead of installed packages.
     */
    private suspend fun loadRoutingExpandingAsn(): org.olcbox.app.data.model.RoutingRules {
        val routing = JvmVpnSettings.loadRouting()
        val asns = org.olcbox.app.data.model.Asn.collect(routing.rules.flatMap { it.ip })
        var rules = routing.rules
        if (asns.isNotEmpty()) {
            val cidrs = runCatching { JvmAsnResolver.ensure(asns) }.getOrDefault(emptyMap())
            rules = org.olcbox.app.data.model.SingBoxRule.expandAsn(rules, cidrs)
        }
        if (rules.any { it.packageRegex.isNotEmpty() }) {
            rules = org.olcbox.app.data.model.SingBoxRule.expandPackageRegex(rules, runningProcessNames())
        }
        return if (rules === routing.rules) routing else routing.copy(rules = rules)
    }

    /** Distinct executable names of every process we can see — the desktop "installed apps" list. */
    private fun runningProcessNames(): List<String> = runCatching {
        ProcessHandle.allProcesses()
            .map { it.info().command().orElse("") }
            .filter { it.isNotBlank() }
            .map { it.substringAfterLast('\\').substringAfterLast('/') }
            .distinct()
            .toList()
    }.getOrDefault(emptyList())

    private fun xrayRoutingProfile(profile: RoutingProfile?, assetPath: String): RoutingProfile? {
        if (profile == null) return null
        if (profile.needsGeoFiles() && assetPath.isEmpty()) {
            log("Geo databases unavailable — applying '${profile.displayName()}' without geo selectors")
            return profile.withoutGeoSelectors()
        }
        return profile
    }

    // ---------------------------------------------------------------------------------------
    // Port helpers

    private fun isLocalSocksPortOpen(port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 250) }
    }.isSuccess

    /**
     * The previous session's core may still be tearing down (or the OS still holding its listener) for a
     * moment after stop. Switching servers is stop + start, and failing right there with "port is still
     * in use" left the portable unable to change the server until the app was restarted (iOS got the same
     * fix in a19402ee, Android waits in waitForSocksPortReleased). Only a port that STAYS busy is an error.
     */
    private suspend fun requirePortFree(port: Int, message: () -> String) {
        val deadline = System.currentTimeMillis() + PORT_RELEASE_TIMEOUT_MS
        while (isLocalSocksPortOpen(port)) {
            if (System.currentTimeMillis() >= deadline) throw IllegalArgumentException(message())
            delay(PORT_POLL_INTERVAL_MS * 5)
        }
    }

    private suspend fun awaitSocksPortOpen(port: Int, timeoutMs: Int): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isLocalSocksPortOpen(port)) return true
            // A core is usually listening within a few dozen ms; the old 200 ms grid added a quarter
            // of a second of dead time to every connect for nothing.
            delay(PORT_POLL_INTERVAL_MS)
        }
        return false
    }

    private companion object {
        const val MOBILE_READY_TIMEOUT_MS = 25_000
        const val VKTURN_RELAY_READY_TIMEOUT_MS = 20_000

        /** How often [awaitSocksPortOpen] probes the core's local port. */
        const val PORT_POLL_INTERVAL_MS = 30L

        /** How long a start waits for the previous session's local port to be released. */
        const val PORT_RELEASE_TIMEOUT_MS = 5_000L

        /** Size past which singbox.log is dropped at start instead of appended to (see singBoxLogPath). */
        const val MAX_SINGBOX_LOG_BYTES = 32L * 1024 * 1024

        // Proxy types xray-core can serve from typed fields (same as Android).
        val XRAY_SUPPORTED_TYPES = setOf(
            ProxyProfile.TYPE_VLESS,
            ProxyProfile.TYPE_VMESS,
            ProxyProfile.TYPE_TROJAN,
            ProxyProfile.TYPE_SHADOWSOCKS,
        )
    }
}
