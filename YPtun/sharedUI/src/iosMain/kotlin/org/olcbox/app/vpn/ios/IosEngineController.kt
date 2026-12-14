package org.olcbox.app.vpn.ios

import kotlinx.coroutines.delay
import org.olcbox.app.data.importer.ShareLinkParser
import org.olcbox.app.data.importer.VkTurnComposer
import org.olcbox.app.data.model.EngineType
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.MasterDnsConfig
import org.olcbox.app.data.model.OpenFluxConfig
import org.olcbox.app.data.model.ProxyCore
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.RoutingProfile
import org.olcbox.app.data.model.RoutingProfilesState
import org.olcbox.app.data.model.RoutingRules
import org.olcbox.app.data.model.TrafficSettings
import org.olcbox.app.data.model.VkTurnConfig
import org.olcbox.app.data.model.WarpMode
import org.olcbox.app.data.model.WarpProtocol
import org.olcbox.app.ios.IosCoreBridge
import org.olcbox.app.ios.orThrow
import org.olcbox.app.vpn.singbox.SingBoxConfig
import org.olcbox.app.vpn.warp.WarpConfigGenerator
import org.olcbox.app.vpn.warp.WarpConfigStore
import org.olcbox.app.vpn.warp.WarpHelper
import org.olcbox.app.vpn.warp.WarpRelay
import org.olcbox.app.vpn.xray.XrayConfig
import kotlin.time.TimeSource

/**
 * iOS engine orchestration, run inside the packet-tunnel extension: starts the core(s) for a location
 * and leaves a SOCKS5 endpoint on 127.0.0.1:[start]'s listenPort, which hev-socks5-tunnel then feeds
 * the whole TUN into — the same topology as Android (every engine → local SOCKS → hev bridge).
 *
 * Ported from DesktopEngineController (same in-process core API) with the mobile parameters of
 * OlcboxVpnService: no TUN inside the cores, no process matching, and no interface detection — the
 * extension's own sockets never enter its tunnel on iOS, which is what VpnService.protect() buys
 * Android and interface pinning buys the desktop.
 */
internal class IosEngineController(
    private val core: IosCoreBridge,
    private val log: (String) -> Unit,
) {
    var activeProxyCore: ProxyCore = ProxyCore.SingBox
        private set

    /**
     * Proxy mode only: the HTTP port the device's proxy settings are pointed at, 0 while the tunnel
     * must capture packets. Stays 0 for engines whose exit is a bare SOCKS listener with no core in
     * front of it (Stealth, MasterDNS without a proxy) — there is no HTTP to advertise, so the caller
     * falls back to TUN rather than raising a tunnel that carries nothing.
     */
    var httpProxyPort: Int = 0
        private set

    private var proxyMode = false

    private var masterDnsProxyActive = false
    private var openfluxProxyActive = false
    private var snolcProxyActive = false
    private var csqttProxyActive = false
    private var warpProxyActive = false

    /** olcRTC's local SOCKS port when chaining; the proxy core dials its outbound through it. */
    private fun chainOlcrtcPort(socksPort: Int) = socksPort + 1

    /** AmneziaWG's local SOCKS port (awgproxy). */
    private fun awgLocalPort(socksPort: Int) = socksPort + 2

    /** Where xray's SOCKS inbound moves in proxy mode, so HTTP can take the advertised port. */
    private fun httpLocalPort(socksPort: Int) = socksPort + 3

    /**
     * Starts the engine(s) for [location]; on return the SOCKS5 endpoint accepts connections.
     * Throws with a user-facing message on failure (the caller then runs [stopAll]).
     */
    suspend fun start(
        location: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        masterDnsProxyActive = false
        openfluxProxyActive = false
        snolcProxyActive = false
        csqttProxyActive = false
        warpProxyActive = false
        proxyMode = IosSharedStore.loadConnectionMode() == IosSharedStore.MODE_PROXY
        httpProxyPort = 0
        val config = location.normalized()
        when (config.engine) {
            EngineType.Stealth -> startStealth(config, listenPort, socksUsername, socksPassword, deviceId)
            EngineType.Standard,
            EngineType.Chain -> startSingBoxOrXray(config, listenPort, socksUsername, socksPassword, deviceId)
            EngineType.VkTurn -> startVkTurn(config, listenPort, socksUsername, socksPassword, deviceId)
            EngineType.MasterDns -> startMasterDns(config, listenPort, socksUsername, socksPassword)
            EngineType.OpenFlux -> startOpenFlux(config, listenPort, socksUsername, socksPassword)
            EngineType.Snolc -> startSnolc(config, listenPort, socksUsername, socksPassword)
        }
    }

    fun stopAll() {
        runCatching { core.sbStop() }
        runCatching { core.xrayStop() }
        runCatching { core.awgStop() }
        runCatching { core.ftStop() }
        runCatching { core.wdttStop() }
        runCatching { core.masterDnsStop() }
        runCatching { core.openfluxStop() }
        runCatching { core.rtcStop() }
        runCatching { core.rtcStopPool() }
        rtcPoolActive = false
        runCatching { core.snolcStop() }
        runCatching { core.csqttStop() }
        runCatching { core.csqttBridgeStop() }
        masterDnsProxyActive = false
        openfluxProxyActive = false
        snolcProxyActive = false
        csqttProxyActive = false
        warpProxyActive = false
    }

    fun coreRunning(engine: EngineType): Boolean = when (engine) {
        EngineType.Stealth -> rtcUp()
        EngineType.Standard -> proxyCoreRunning() && (!warpProxyActive || core.awgRunning())
        EngineType.Chain -> rtcUp() && proxyCoreRunning() && (!warpProxyActive || core.awgRunning())
        EngineType.VkTurn -> (core.ftRunning() || core.wdttRunning() || (core.csqttRunning() && core.csqttBridgeRunning())) && (!csqttProxyActive || proxyCoreRunning())
        EngineType.MasterDns -> core.masterDnsRunning() && (!masterDnsProxyActive || proxyCoreRunning())
        EngineType.OpenFlux -> core.openfluxRunning() && (!openfluxProxyActive || proxyCoreRunning())
        EngineType.Snolc -> core.snolcRunning() && (!snolcProxyActive || proxyCoreRunning())
    }

    /** olcRTC is up: the multi-room balancer when it runs, else the single runtime. */
    private fun rtcUp(): Boolean = if (rtcPoolActive) core.rtcPoolRunning() else core.rtcRunning()

    /** Set while the olcRTC multi-room pool (not the single runtime) serves the SOCKS port. */
    @kotlin.concurrent.Volatile
    private var rtcPoolActive = false

    private fun proxyCoreRunning(): Boolean =
        if (activeProxyCore == ProxyCore.Xray) core.xrayRunning() else core.sbRunning()

    /**
     * Every sing-box start on iOS goes through here so the core never has to reach the network to come
     * up: [IosRuleSets.localize] turns its remote geo rule-sets into local files and drops the ones not
     * downloaded yet. The extension has a deadline to report the tunnel up, and a rule-set fetch that
     * misses it — or fails, which aborts the whole core — is a tunnel that never connects.
     */
    private fun startSingBox(configJson: String, listenPort: Int) {
        var prepared = IosRuleSets.localize(configJson, log)
        if (proxyMode) prepared = IosProxyMode.singBoxMixedInbound(prepared, listenPort)
        core.sbStart(prepared).orThrow("sing-box start failed")
        // `mixed` serves HTTP on the very same port as SOCKS, so there is nothing extra to open.
        if (proxyMode) httpProxyPort = listenPort
    }

    /** The xray twin of [startSingBox]; see [IosProxyMode] for why HTTP needs its own inbound here. */
    private fun startXray(configJson: String, listenPort: Int) {
        val prepared = if (proxyMode) {
            IosProxyMode.xrayHttpInbound(configJson, LISTEN_HOST, listenPort, httpLocalPort(listenPort))
        } else {
            configJson
        }
        core.xrayStart(prepared).orThrow("xray start failed")
        // HTTP takes over the advertised port; xray's SOCKS moved one slot over (see IosProxyMode).
        if (proxyMode) httpProxyPort = listenPort
    }

    // ---------------------------------------------------------------------------------------
    // Stealth (olcRTC)

    private suspend fun startStealth(
        config: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        IosNet.awaitLocalPortClosed(listenPort, 3000)
        require(!IosNet.isLocalPortOpen(listenPort)) { "SOCKS port $listenPort is still in use" }
        startOlcRtc(config, listenPort, socksUsername, socksPassword, deviceId)
        log("olcRTC ready on 127.0.0.1:$listenPort")
    }

    private fun startOlcRtc(config: LocationConfig, port: Int, user: String, pass: String, deviceId: String) {
        applyTelemostCookies(config)
        core.rtcSetDns(RTC_DNS).takeIf { it.isNotEmpty() }?.let { log("olcRTC: set dns failed: $it") }
        core.rtcSetVp8Options(config.vp8Fps, config.vp8Batch)
            .takeIf { it.isNotEmpty() }?.let { log("olcRTC: set vp8 options failed: $it") }
        // seichannel / videochannel parameters from the link or subscription (docs/uri.md); set every time,
        // the runtime keeps the previous location's values otherwise.
        config.seiOptions().let {
            core.rtcSetSeiOptions(it.fps, it.batch, it.fragmentSize, it.ackTimeoutMs)
                .takeIf { e -> e.isNotEmpty() }?.let { e -> log("olcRTC: set SEI options failed: $e") }
        }
        if (config.transport == LocationConfig.TRANSPORT_VIDEOCHANNEL) {
            config.videoOptions().let {
                core.rtcSetVideoOptions(it.width, it.height, it.fps, it.qrSize, it.qrRecovery, it.codec, it.tileModule, it.tileRs)
                    .orThrow("olcRTC video options")
            }
        }
        if (config.usesMultiRoom()) {
            // Every room is its own WebRTC peer connection (buffers, SRTP, pion goroutines): the 5 rooms the
            // desktop allows do not fit the packet-tunnel extension's ~50 MB, so iOS runs at most two.
            val specs = config.multiRoomSpecs().take(IOS_MAX_ROOMS)
            val roomsJson = kotlinx.serialization.json.buildJsonArray {
                specs.forEach { r ->
                    add(kotlinx.serialization.json.buildJsonObject {
                        put("carrier", kotlinx.serialization.json.JsonPrimitive(r.provider.ifBlank { config.bypassProvider }))
                        put("transport", kotlinx.serialization.json.JsonPrimitive(r.transport.ifBlank { config.transport }))
                        put("room", kotlinx.serialization.json.JsonPrimitive(r.room))
                        put("key", kotlinx.serialization.json.JsonPrimitive(r.key))
                    })
                }
            }.toString()
            log("Starting olcRTC MULTI-ROOM: ${specs.size} room(s) + round-robin balancer on 127.0.0.1:$port")
            val err = core.rtcStartPool(roomsJson, deviceId, "127.0.0.1:$port", user, pass, MOBILE_READY_TIMEOUT_MS.toInt())
            if (err.isEmpty()) {
                rtcPoolActive = true
                return
            }
            // Don't leave the user offline: fall back to the main room alone.
            log("olcRTC multi-room failed ($err) - falling back to the main room")
            runCatching { core.rtcStopPool() }
        }
        log("Starting olcRTC provider=${config.bypassProvider}, transport=${config.transport}, room=${config.id}")
        core.rtcStart(
            carrier = config.bypassProvider,
            transport = config.transport,
            roomId = config.id,
            clientId = deviceId,
            keyHex = config.key,
            socksPort = port,
            socksUser = user,
            socksPass = pass,
        ).orThrow("olcRTC start failed")
        core.rtcWaitReady(MOBILE_READY_TIMEOUT_MS).orThrow("olcRTC not ready")
    }

    private fun applyTelemostCookies(config: LocationConfig) {
        val behavior = IosSharedStore.loadAppBehavior()
        val use = behavior.telemostCookiesEnabled &&
            behavior.telemostCookies.isNotBlank() &&
            LocationConfig.normalizeProvider(config.bypassProvider) == LocationConfig.PROVIDER_TELEMOST
        runCatching { core.rtcSetTelemostCookies(if (use) behavior.telemostCookies.trim() else "") }
        if (use) log("Applied Telemost cookies")
    }

    // ---------------------------------------------------------------------------------------
    // Standard / Chain (sing-box or xray, mirrors OlcboxVpnService.startSingBoxCore)

    private suspend fun startSingBoxOrXray(
        config: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        val profile = config.proxy
        check(profile != null && profile.isComplete()) { "No proxy configured" }

        val chained = config.engine == EngineType.Chain
        val chainPort = chainOlcrtcPort(listenPort)
        // Optional SECOND/cascade proxy, dialed THROUGH the main. A 2nd proxy on the SAME node as the
        // main is dropped — a cascade into itself cannot work.
        val configuredSecondProfile = config.proxy2?.takeIf { it.isComplete() }?.let { second ->
            if (profile.isSameNodeAs(second)) {
                log("2nd (cascade) proxy is the same node as the main — ignoring it (exit via the main)")
                null
            } else second
        }

        var warpAwgIni: String? = null
        var warpRelay: WarpRelay? = null
        var secondProfile = configuredSecondProfile

        if (config.warpEnabled) {
            val awg = config.warpProtocol == WarpProtocol.Awg
            log("WARP: enabled - server side (VLESS -> WARP), protocol ${if (awg) "AmneziaWG" else "WireGuard"}")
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
                var ini = WarpConfigStore.loadConfig()
                if (!ini.isNullOrBlank() && !ini.contains("PrivateKey", ignoreCase = true)) ini = null
                if (ini.isNullOrBlank()) {
                    log("WARP: generating Cloudflare WARP config...")
                    ini = runCatching { WarpConfigGenerator.generate(log) }
                        .onFailure { log("WARP: generation failed: ${it.message}") }.getOrNull()
                    if (ini != null) runCatching { WarpConfigStore.saveConfig(ini) }
                }
                if (ini == null) {
                    log("WARNING: failed to obtain a WARP config, proceeding WITHOUT WARP")
                } else {
                    val engineIni = WarpHelper.engineIni(ini, awg, initPackets = false)
                    val (rawHost, port) = WarpHelper.endpointOf(ini)
                    val relay = WarpRelay(listenPort = listenPort + 3, targetHost = WarpHelper.pinnedHost(rawHost), targetPort = port)
                    warpRelay = relay
                    warpAwgIni = WarpHelper.withEndpoint(engineIni, "127.0.0.1:${relay.listenPort}")
                    secondProfile = localSocksProfile("WARP", awgLocalPort(listenPort))
                }
            }
        }

        IosNet.awaitLocalPortClosed(listenPort, 3000)
        require(!IosNet.isLocalPortOpen(listenPort)) { "SOCKS port $listenPort is still in use" }

        if (chained) {
            startOlcRtc(config, chainPort, socksUsername, socksPassword, deviceId)
            log("olcRTC chain ready on 127.0.0.1:$chainPort")
        }

        // AmneziaWG raises a local SOCKS (awgproxy) that sing-box routes through; Hysteria2 and Naive
        // are native sing-box outbounds that carry UDP/QUIC themselves.
        val isAwg = profile.type == ProxyProfile.TYPE_AMNEZIAWG
        val isHy2 = profile.type == ProxyProfile.TYPE_HYSTERIA2
        val isNaive = profile.type == ProxyProfile.TYPE_NAIVE
        val isOpenVpn = profile.type == ProxyProfile.TYPE_OPENVPN
        val hasOpenVpn = isOpenVpn || secondProfile?.type == ProxyProfile.TYPE_OPENVPN
        if (profile.type == ProxyProfile.TYPE_TRUSTTUNNEL) {
            throw IllegalStateException("Trust Tunnel на iOS пока не поддерживается")
        }
        // The iOS cores are built without with_naive_outbound (no cronet for iOS in this tree).
        if (isNaive) throw IllegalStateException("NaïveProxy на iOS пока не поддерживается")
        val effectiveProfile = if (isAwg) prepareAmneziaWgProxy(profile, listenPort) else profile

        val traffic = IosSharedStore.loadTraffic()
        val routing = IosSharedStore.loadRouting()
        val profilesState = IosSharedStore.loadRoutingProfiles()
        val routingProfile = profilesState.resolve(config.routingProfileId)
        if (routingProfile == null) {
            log("Routing: NO profile applied — all traffic via proxy")
        } else {
            log("Routing: applying '${routingProfile.displayName()}'")
        }

        // The app-wide engine choice applies only when this server's own core is "Auto".
        val globalCore = IosSharedStore.loadAppBehavior().globalProxyCore
        activeProxyCore = if (isAwg || isHy2 || isNaive || hasOpenVpn) ProxyCore.SingBox else config.resolvedCore(globalCore)
        val profileWantsXray = routingProfile != null && routingProfile.dnsHosts.isNotEmpty()
        if (!effectiveProfile.rawXrayConfig.isNullOrBlank()) {
            if (activeProxyCore != ProxyCore.Xray) log("Raw Xray config present → forcing Xray core")
            activeProxyCore = ProxyCore.Xray
        }
        if (activeProxyCore == ProxyCore.SingBox &&
            effectiveProfile.rawSingBoxRoute == null &&
            effectiveProfile.type in XRAY_SUPPORTED_TYPES &&
            (profileWantsXray || traffic.blockRuDomains || traffic.fragmentEnabled || (config.core == ProxyCore.Auto && globalCore == ProxyCore.Auto))
        ) {
            activeProxyCore = ProxyCore.Xray
            log(
                when {
                    profileWantsXray -> "Switching to Xray core for routing profile (native domain:/geoip: matching)"
                    traffic.blockRuDomains -> "Switching to Xray core for RU-domain blocklist"
                    traffic.fragmentEnabled -> "Switching to Xray core for TLS fragmentation"
                    else -> "Using default Xray core for ${effectiveProfile.type}"
                }
            )
        }
        if (secondProfile?.network == ProxyProfile.NETWORK_XHTTP && activeProxyCore != ProxyCore.Xray) {
            activeProxyCore = ProxyCore.Xray
            log("Second (cascade) proxy uses xhttp → forcing Xray core")
        }

        val secondChainableOnRaw = secondProfile?.type in setOf(
            ProxyProfile.TYPE_VLESS, ProxyProfile.TYPE_VMESS,
            ProxyProfile.TYPE_TROJAN, ProxyProfile.TYPE_SHADOWSOCKS,
        )
        when {
            secondProfile != null && !effectiveProfile.rawXrayConfig.isNullOrBlank() && !secondChainableOnRaw ->
                log("WARNING: the 2nd proxy is a '${secondProfile.type}' CLIENT TUNNEL, not an Xray exit outbound — it cannot cascade over a custom Xray config and is ignored.")
            secondProfile != null && !effectiveProfile.rawXrayConfig.isNullOrBlank() ->
                log("Cascade: exit via 2nd proxy '${secondProfile.displayName()}' over the custom Xray config")
            secondProfile != null ->
                log("Cascade: exit via 2nd proxy '${secondProfile.displayName()}' over main '${effectiveProfile.displayName()}'")
            config.proxy2 != null ->
                log("Cascade: a 2nd proxy IS set but its link is incomplete/unparsed — dropped, exit via the 1st proxy")
        }

        if (activeProxyCore == ProxyCore.Xray) {
            val rawXray = effectiveProfile.rawXrayConfig
            var assetPath = ""
            val json = if (!rawXray.isNullOrBlank()) {
                // A full user Xray config (JSON subscription) runs VERBATIM and its OWN routing wins; its
                // geosite:/geoip: selectors need the geo .dat, stripped only if that can't be fetched.
                val rawNeedsGeo = rawXray.contains("geosite:") || rawXray.contains("geoip:")
                assetPath = when {
                    rawNeedsGeo -> ensureRawConfigGeoAssetPath(routingProfile, profilesState)
                    routingProfile != null -> ensureGeoAssetPath(routingProfile, profilesState)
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
                    listenPort = listenPort,
                    listenHost = LISTEN_HOST,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    routingProfile = xrayRoutingProfile(routingProfile, assetPath),
                    fakeDnsEnabled = traffic.fakeDnsEnabled,
                    stripGeoSelectors = stripGeo,
                    forceIpv4 = traffic.domainStrategy == "ipv4_only",
                    secondProfile = secondProfile,
                    // The extension's stdout goes nowhere, so a verbatim config that xray refuses to
                    // load used to fail with nothing in the log at all.
                    logFilePath = IosSharedStore.path(IosTunnelSession.LOG_FILE),
                )
            } else {
                assetPath = ensureGeoAssetPath(routingProfile, profilesState)
                if (assetPath.isEmpty() && (IosGeoAssets.hasGeosite() || IosGeoAssets.hasGeoip())) {
                    assetPath = IosGeoAssets.assetDir
                }
                XrayConfig.build(
                    profile = effectiveProfile,
                    listenPort = listenPort,
                    listenHost = LISTEN_HOST,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                    olcrtcChainPort = if (chained) chainPort else null,
                    olcrtcChainUser = if (chained) socksUsername else "",
                    olcrtcChainPass = if (chained) socksPassword else "",
                    routing = routing,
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
                    routingProfile = xrayRoutingProfile(routingProfile, assetPath),
                    hasGeoAssets = assetPath.isNotEmpty() && IosGeoAssets.hasGeosite(),
                    secondProfile = secondProfile,
                    warpRelay = warpRelay,
                    bypassLan = routing.bypassLan,
                    fakeDnsSpec = config.fakeDns,
                    logLevel = "warning",
                    logFilePath = IosSharedStore.path(IosTunnelSession.LOG_FILE),
                )
            }
            log("DNS: remote=${traffic.remoteDns}${if (traffic.remoteDns2.isNotBlank()) ", remote2=${traffic.remoteDns2}" else ""}, direct=${traffic.directDns}, strategy=${traffic.domainStrategy}")
            log("Starting Xray engine=${config.engine}, server=${effectiveProfile.server}:${effectiveProfile.serverPort}")
            if (assetPath.isNotEmpty()) {
                log("Xray asset path set to $assetPath")
                core.xraySetAssetPath(assetPath)
            }
            startXray(json, listenPort)
        } else {
            if (isAwg) log("AmneziaWG outbound: QUIC allowed + sniff-override→IPv4")
            if (isHy2) log("Hysteria2 outbound: native sing-box (QUIC allowed)")
            if (isNaive) log("Naive outbound: native sing-box")
            if (hasOpenVpn) log("OpenVPN endpoint: native sing-box 1.14 (TCP/UDP allowed)")
            val json = SingBoxConfig.build(
                profile = effectiveProfile,
                listenPort = listenPort,
                listenHost = LISTEN_HOST,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                olcrtcChainPort = if (chained) chainPort else null,
                olcrtcChainUser = if (chained) socksUsername else "",
                olcrtcChainPass = if (chained) socksPassword else "",
                routing = routing,
                traffic = traffic,
                advanced = config.advanced,
                routingProfile = routingProfile,
                singboxGeositeBase = profilesState.singboxGeositeBase,
                singboxGeoipBase = profilesState.singboxGeoipBase,
                blockQuic = !(isAwg || isHy2 || hasOpenVpn || (isNaive && effectiveProfile.naiveQuic)),
                sniffOverrideDestination = isAwg,
                secondProfile = secondProfile,
                warpRelay = warpRelay,
                fakeDnsSpec = if (isAwg) null else config.fakeDns,
                preferTcpRemoteDns = true,
                remoteDnsOverHttps = false,
                forceFamilyResolve = true,
                cacheFilePath = IosSharedStore.path(SINGBOX_CACHE_FILE),
                // Unlike every other platform, iOS points sing-box's log at a FILE in the App Group —
                // and the app re-reads that file to show the log sheet. At the shared default ('debug')
                // sing-box writes a line per connection event, so a single session grew the file without
                // bound inside the extension's container while the app kept re-reading it. Warnings and
                // errors are what a post-mortem needs anyway; the file is truncated on every connect.
                logLevel = "warn",
                logFilePath = IosSharedStore.path(IosTunnelSession.LOG_FILE),
            )
            log("DNS: remote=${traffic.remoteDns}${if (traffic.remoteDns2.isNotBlank()) ", remote2=${traffic.remoteDns2}" else ""}, direct=${traffic.directDns}, strategy=${traffic.domainStrategy}")
            log("Starting sing-box engine=${config.engine} via ${effectiveProfile.server}:${effectiveProfile.serverPort}")
            startSingBox(json, listenPort)
        }

        if (!IosNet.awaitLocalPortOpen(listenPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("Proxy SOCKS port $listenPort did not open")
        }
        log("Proxy core ready on $LISTEN_HOST:$listenPort")

        // WARP over AmneziaWG/WireGuard on the SERVER side: the core (and its UDP relay) is up - now start awgproxy.
        if (warpRelay != null && warpAwgIni != null) {
            log("WARP: starting WireGuard/AmneziaWG engine on 127.0.0.1:${awgLocalPort(listenPort)}")
            prepareAmneziaWgProxy(ProxyProfile(tag = "WARP", type = ProxyProfile.TYPE_AMNEZIAWG, awgConfig = warpAwgIni), listenPort)
            warpProxyActive = true
            log("WARP: WireGuard/AmneziaWG engine ready on 127.0.0.1:${awgLocalPort(listenPort)}")
        }
    }

    // ---------------------------------------------------------------------------------------
    // MasterDNS (+ optional proxy over it)

    private suspend fun startMasterDns(
        config: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
    ) {
        val masterDns = config.masterDns
        check(masterDns != null && masterDns.isComplete()) { "MasterDNS not configured" }

        val proxy = masterDns.proxyLink.takeIf { it.isNotBlank() }?.let { link ->
            (ShareLinkParser.parse(link)
                ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy ?: it.proxy2 }
                ?: ShareLinkParser.parseSubscription(link).firstOrNull())
                ?.enrichedFromRaw()
                ?.takeIf { it.isComplete() }
        }
        if (masterDns.proxyLink.isNotBlank() && proxy == null) {
            log("MasterDNS: proxy link present but could not be parsed — exiting via the MasterDNS SOCKS directly")
        }
        val useProxy = proxy != null
        masterDnsProxyActive = useProxy
        val masterDnsPort = if (useProxy) chainOlcrtcPort(listenPort) else listenPort

        IosNet.awaitLocalPortClosed(listenPort, 3000)
        require(!IosNet.isLocalPortOpen(listenPort)) { "SOCKS port $listenPort is still in use" }

        val masterDnsAddr = "$LISTEN_HOST:$masterDnsPort"
        log(
            "Starting MasterDNS on $masterDnsAddr (domains=${masterDns.domains}, " +
                "resolvers=${masterDns.resolverList().size}, " +
                "encryption=${MasterDnsConfig.ENCRYPTION_LABELS.getOrElse(masterDns.encryptionMethod) { "?" }})"
        )
        runCatching { core.masterDnsStop() }
        val workDir = IosSharedStore.path("masterdns")
        IosSharedStore.ensureDirectory(workDir)
        core.masterDnsStart(
            workDir = workDir,
            domains = masterDns.domains,
            key = masterDns.encryptionKey,
            encryptionMethod = masterDns.encryptionMethod,
            resolvers = masterDns.resolvers,
            listenAddr = masterDnsAddr,
            // The chain detour dials the internal port without credentials, so it must run no-auth.
            socksUser = if (useProxy) "" else socksUsername,
            socksPass = if (useProxy) "" else socksPassword,
            balancingStrategy = masterDns.balancingStrategy,
            packetDuplication = masterDns.packetDuplication,
            uploadCompression = 0,
            downloadCompression = 0,
        ).orThrow("MasterDNS start failed")
        if (!IosNet.awaitLocalPortOpen(masterDnsPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("MasterDNS SOCKS port $masterDnsPort did not open" +
                core.masterDnsLastError().takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty())
        }
        log("MasterDNS ready on $masterDnsAddr")
        if (proxy == null) return

        startProxyOverTunnel("MasterDNS", config, proxy, masterDnsPort, listenPort, socksUsername, socksPassword) { p, g ->
            masterDns.resolvedProxyCore(p, g)
        }
    }

    private suspend fun startOpenFlux(
        config: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
    ) {
        val openFlux = config.openFlux
        check(openFlux != null && openFlux.isComplete()) { "OpenFlux not configured" }

        val proxy = openFlux.proxyLink.takeIf { it.isNotBlank() }?.let { link ->
            (ShareLinkParser.parse(link)
                ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy ?: it.proxy2 }
                ?: ShareLinkParser.parseSubscription(link).firstOrNull())
                ?.enrichedFromRaw()
                ?.takeIf { it.isComplete() }
        }
        if (openFlux.proxyLink.isNotBlank() && proxy == null) {
            log("OpenFlux: proxy link present but could not be parsed - exiting via OpenFlux SOCKS directly")
        }
        val useProxy = proxy != null
        openfluxProxyActive = useProxy
        val openFluxPort = if (useProxy) chainOlcrtcPort(listenPort) else listenPort

        IosNet.awaitLocalPortClosed(listenPort, 3000)
        require(!IosNet.isLocalPortOpen(listenPort)) { "SOCKS port $listenPort is still in use" }
        if (useProxy) {
            IosNet.awaitLocalPortClosed(openFluxPort, 3000)
            require(!IosNet.isLocalPortOpen(openFluxPort)) { "OpenFlux internal port $openFluxPort is still in use" }
        }

        val openFluxAddr = "$LISTEN_HOST:$openFluxPort"
        log("Starting OpenFlux (${openFlux.summary()}) on $openFluxAddr")
        runCatching { core.openfluxStop() }
        core.openfluxStart(
            transport = openFlux.transport,
            url = openFlux.docUrl,
            secret = openFlux.secret,
            maxToken = openFlux.maxToken,
            maxUid = openFlux.maxUid,
            avitoCookies = openFlux.avitoCookies,
            sessionSpecsJson = openFluxSessionSpecs(openFlux),
            listenAddr = openFluxAddr,
            // The chain detour dials the internal port without credentials, so it must run no-auth.
            socksUser = if (useProxy) "" else socksUsername,
            socksPass = if (useProxy) "" else socksPassword,
            debug = openFlux.debug,
        ).orThrow("OpenFlux start failed")

        if (!IosNet.awaitLocalPortOpen(openFluxPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("OpenFlux SOCKS port $openFluxPort did not open" +
                core.openfluxLastError().takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty())
        }
        log("OpenFlux ready on $openFluxAddr")
        if (proxy == null) return

        startProxyOverTunnel("OpenFlux", config, proxy, openFluxPort, listenPort, socksUsername, socksPassword) { p, g ->
            openFlux.resolvedProxyCore(p, g)
        }
    }

    /**
     * The `--transports` session of [OpenFluxConfig.carriers] as openflux/mobile's specs JSON (empty for a
     * single carrier): one spec per carrier, named by type, a direct one dialling [OpenFluxCarrier.dial].
     */
    private fun openFluxSessionSpecs(cfg: OpenFluxConfig): String {
        if (!cfg.isSession()) return ""
        return kotlinx.serialization.json.buildJsonObject {
            if (cfg.context.isNotBlank()) put("context", kotlinx.serialization.json.JsonPrimitive(cfg.context))
            put("transports", kotlinx.serialization.json.buildJsonArray {
                cfg.carriers.forEach { c ->
                    add(kotlinx.serialization.json.buildJsonObject {
                        put("name", kotlinx.serialization.json.JsonPrimitive(c.type))
                        put("type", kotlinx.serialization.json.JsonPrimitive(c.type))
                        put("url", kotlinx.serialization.json.JsonPrimitive(c.url))
                        put("priority", kotlinx.serialization.json.JsonPrimitive(c.priority))
                        put("params", kotlinx.serialization.json.buildJsonObject {
                            if (c.dial.isNotBlank()) put("dial", kotlinx.serialization.json.JsonPrimitive(c.dial))
                        })
                    })
                }
            })
        }.toString()
    }

    private suspend fun startSnolc(
        config: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
    ) {
        val snolc = config.snolc
        check(snolc != null && snolc.isComplete()) { "snolc configuration is incomplete" }

        val proxy = snolc.proxyLink.takeIf { it.isNotBlank() }?.let { link ->
            (ShareLinkParser.parse(link)
                ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy ?: it.proxy2 }
                ?: ShareLinkParser.parseSubscription(link).firstOrNull())
                ?.enrichedFromRaw()
                ?.takeIf { it.isComplete() }
        }
        if (snolc.proxyLink.isNotBlank() && proxy == null) {
            log("snolc: proxy link present but could not be parsed - exiting via snolc SOCKS directly")
        }
        val useProxy = proxy != null
        snolcProxyActive = useProxy
        val snolcPort = if (useProxy) chainOlcrtcPort(listenPort) else listenPort

        IosNet.awaitLocalPortClosed(listenPort, 3000)
        require(!IosNet.isLocalPortOpen(listenPort)) { "SOCKS port $listenPort is still in use" }
        if (useProxy) {
            IosNet.awaitLocalPortClosed(snolcPort, 3000)
            require(!IosNet.isLocalPortOpen(snolcPort)) { "snolc internal port $snolcPort is still in use" }
        }

        val snolcDir = "${IosSharedStore.dir}/snolc"
        IosSharedStore.ensureDirectory(snolcDir)
        IosSharedStore.ensureDirectory("$snolcDir/state")
        IosSharedStore.ensureDirectory("$snolcDir/modules")

        val files = org.olcbox.app.vpn.snolc.SnolcFiles.client(
            listenHost = LISTEN_HOST,
            socksPort = snolcPort,
            host = snolc.host,
            port = snolc.port,
            debug = snolc.debug,
            username = if (useProxy) "" else socksUsername,
            password = if (useProxy) "" else socksPassword,
        )
        files.forEach { (name, body) ->
            IosSharedStore.writeTextToPath("$snolcDir/$name", body)
        }
        IosSharedStore.writeTextToPath("$snolcDir/pub.hex", snolc.publicKey)

        val tomlPath = "$snolcDir/snolc.toml"
        log("Starting snolc in-process (${snolc.summary()}) on $LISTEN_HOST:$snolcPort")
        runCatching { core.snolcStop() }
        core.snolcStart(tomlPath).orThrow("snolc start failed")

        if (!IosNet.awaitLocalPortOpen(snolcPort, MOBILE_READY_TIMEOUT_MS)) {
            core.snolcStop()
            throw IllegalStateException("snolc SOCKS port $snolcPort did not open")
        }
        log("snolc ready on $LISTEN_HOST:$snolcPort")
        if (proxy == null) return

        startProxyOverTunnel("snolc", config, proxy, snolcPort, listenPort, socksUsername, socksPassword) { p, g ->
            snolc.resolvedProxyCore(p, g)
        }
    }

    /**
     * Fronts a tunnel's local SOCKS ([tunnelPort], no auth) with a proxy core on [listenPort]: apps →
     * core → [proxy] → tunnel SOCKS → tunnel exit → internet. Both tunnels using it are slow and
     * TCP-only, which is what the tuning below is about (see the Android path).
     */
    private suspend fun startProxyOverTunnel(
        label: String,
        config: LocationConfig,
        proxy: ProxyProfile,
        tunnelPort: Int,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        resolveCore: (ProxyProfile, ProxyCore) -> ProxyCore,
    ) {
        val effectiveProxy = proxy.enrichedFromRaw()
        val traffic = IosSharedStore.loadTraffic()
        val routing = IosSharedStore.loadRouting()
        val profilesState = IosSharedStore.loadRoutingProfiles()
        val routingProfile = profilesState.resolve(config.routingProfileId)
        val globalCore = IosSharedStore.loadAppBehavior().globalProxyCore
        val profileWantsXray = routingProfile != null &&
            (routingProfile.needsGeoFiles() || routingProfile.dnsHosts.isNotEmpty()) &&
            effectiveProxy.type in XRAY_SUPPORTED_TYPES
        val useXray = resolveCore(effectiveProxy, globalCore) == ProxyCore.Xray || profileWantsXray
        log("$label chaining proxy ${effectiveProxy.displayName()} over the tunnel (${if (useXray) "Xray" else "sing-box"})")

        if (useXray) {
            val assetPath = ensureGeoAssetPath(routingProfile, profilesState)
            val xrayJson = XrayConfig.build(
                profile = effectiveProxy,
                listenPort = listenPort,
                listenHost = LISTEN_HOST,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                olcrtcChainPort = tunnelPort,
                routing = routing,
                traffic = traffic,
                routingProfile = xrayRoutingProfile(routingProfile, assetPath),
                hasGeoAssets = assetPath.isNotEmpty(),
                blockQuic = true,
                forceFamilyResolve = false,
                chainViaDialerProxy = true,
                handshakeTimeoutSec = 30,
                directViaBase = true,
            )
            activeProxyCore = ProxyCore.Xray
            if (assetPath.isNotEmpty()) core.xraySetAssetPath(assetPath)
            startXray(xrayJson, listenPort)
        } else {
            val json = SingBoxConfig.build(
                profile = effectiveProxy,
                listenPort = listenPort,
                listenHost = LISTEN_HOST,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                olcrtcChainPort = tunnelPort,
                routing = routing,
                traffic = traffic,
                routingProfile = routingProfile,
                singboxGeositeBase = profilesState.singboxGeositeBase,
                singboxGeoipBase = profilesState.singboxGeoipBase,
                blockQuic = true,
                forceFamilyResolve = false,
                allowLocalResolve = false,
                directViaBase = true,
                cacheFilePath = IosSharedStore.path(SINGBOX_CACHE_FILE),
            )
            activeProxyCore = ProxyCore.SingBox
            startSingBox(json, listenPort)
        }

        if (!IosNet.awaitLocalPortOpen(listenPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("$label proxy SOCKS port $listenPort did not open")
        }
        log("$label proxy ready on $LISTEN_HOST:$listenPort")
    }

    // ---------------------------------------------------------------------------------------
    // VK-TURN (mirrors OlcboxVpnService.startVkTurnCore)

    /** Set while a VK captcha waits for the user; the app polls it and shows the page. */
    var pendingCaptchaUrl: String = ""
        private set

    private suspend fun startCsqtt(
        config: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        val vk = config.vkturn
        check(vk != null && vk.isComplete()) { "csqtt VK-TURN not configured" }

        val chainProxy = vk.chainProxyLink.takeIf { it.isNotBlank() }?.let { link ->
            (ShareLinkParser.parse(link)
                ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy ?: it.proxy2 }
                ?: ShareLinkParser.parseSubscription(link).firstOrNull())
                ?.enrichedFromRaw()
                ?.takeIf { it.isComplete() }
        }
        // csqtt's bridge must always stay behind the normal proxy core. Besides keeping one stable
        // public SOCKS port, that front core is where routing profiles and the user's Rules are
        // evaluated. Serving csqtt directly on [listenPort] made every route silently ineffective.
        csqttProxyActive = true
        val csqttPort = chainOlcrtcPort(listenPort)

        IosNet.awaitLocalPortClosed(listenPort, 3000)
        require(!IosNet.isLocalPortOpen(listenPort)) { "SOCKS port $listenPort is still in use" }
        IosNet.awaitLocalPortClosed(csqttPort, 3000)
        require(!IosNet.isLocalPortOpen(csqttPort)) { "csqtt internal port $csqttPort is still in use" }

        runCatching { core.csqttStop() }
        runCatching { core.csqttBridgeStop() }

        val clientUdpPort = csqttPort + 4
        val clientUdpAddr = "127.0.0.1:$clientUdpPort"
        val bridgeSocksAddr = "$LISTEN_HOST:$csqttPort"

        log("Starting csqtt Go netstack bridge (SOCKS on $bridgeSocksAddr, client UDP on $clientUdpAddr)")
        core.csqttBridgeStart(bridgeSocksAddr, clientUdpAddr, 1300).orThrow("csqtt bridge start failed")

        val iosWorkers = if (vk.csqttWorkers <= 0) 9 else vk.csqttWorkers.coerceIn(9, 18)
        val optsJson = vk.copy(csqttWorkers = iosWorkers).csqttCoreOptionsJson(
            client = "in-process",
            listen = clientUdpAddr,
            deviceId = deviceId,
        )
        log("Starting csqtt in-process core (peer=${vk.csqttPeerAddr()}, workers=$iosWorkers)")
        core.csqttStart(optsJson).orThrow("csqtt start failed")

        if (!IosNet.awaitLocalPortOpen(csqttPort, MOBILE_READY_TIMEOUT_MS)) {
            core.csqttStop()
            core.csqttBridgeStop()
            throw IllegalStateException("csqtt SOCKS port $csqttPort did not open")
        }

        log("Waiting for csqtt tunnel handshake with peer=${vk.csqttPeerAddr()}...")
        if (!core.csqttBridgeWaitTunnel(VKTURN_RELAY_READY_TIMEOUT_MS)) {
            core.csqttStop()
            core.csqttBridgeStop()
            throw IllegalStateException(
                "csqtt tunnel handshake timed out (peer ${vk.csqttPeerAddr()} or VK TURN unreachable)"
            )
        }
        log("csqtt ready on $LISTEN_HOST:$csqttPort")

        if (chainProxy != null) {
            startProxyOverTunnel("csqtt", config, chainProxy, csqttPort, listenPort, socksUsername, socksPassword) { p, _ ->
                vk.resolvedProxyCore(p)
            }
            return
        }

        // No extra exit proxy: route the user's proxy/direct/block buckets around a loopback SOCKS
        // outbound backed by csqtt. `direct` remains the real network, while the final/proxy bucket
        // exits through csqtt. This is the same topology Rust's Step::VkTurn + Step::ProxyCore uses.
        val routing = IosSharedStore.loadRouting()
        val traffic = IosSharedStore.loadTraffic().copy(domainStrategy = "ipv4_only")
        val profilesState = IosSharedStore.loadRoutingProfiles()
        val routingProfile = profilesState.resolve(config.routingProfileId)
        val csqttExit = localSocksProfile("csqtt", csqttPort)
        val json = vkTurnSingBox(
            profile = csqttExit,
            listenPort = listenPort,
            socksUsername = socksUsername,
            socksPassword = socksPassword,
            routing = routing,
            traffic = traffic,
            profilesState = profilesState,
            routingProfile = routingProfile,
            sniffOverrideDestination = true,
            preferTcpRemoteDns = true,
        )
        activeProxyCore = ProxyCore.SingBox
        log("Starting sing-box routing front for csqtt on $LISTEN_HOST:$listenPort")
        startSingBox(json, listenPort)
        if (!IosNet.awaitLocalPortOpen(listenPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("csqtt routing SOCKS port $listenPort did not open")
        }
        log("csqtt routing front ready on $LISTEN_HOST:$listenPort")
    }

    private suspend fun startVkTurn(
        config: LocationConfig,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        deviceId: String,
    ) {
        val vk = config.vkturn
        if (vk?.usesCsqtt() == true) {
            startCsqtt(config, listenPort, socksUsername, socksPassword, deviceId)
            return
        }
        // Clamp the exit's WireGuard/AmneziaWG MTU to what VK TURN + DTLS + RTP-obf can carry.
        var profile = VkTurnComposer.clampVkTurnMtu(config.proxy)
        val usesWdtt = vk?.usesWdtt() == true
        // qWDTT Raw serves its tunnel as a local SOCKS5 on the AmneziaWG exit's port → that branch.
        val wdttRaw = usesWdtt && vk?.wdttPlus?.rawMode == true
        val outboundType = if (wdttRaw) VkTurnConfig.OUTBOUND_AMNEZIAWG
            else vk?.outbound?.ifBlank { VkTurnConfig.OUTBOUND_WIREGUARD } ?: VkTurnConfig.OUTBOUND_WIREGUARD
        val outboundConfigured = when {
            usesWdtt -> true // WDTT fetches its WireGuard config FROM the server (GETCONF)
            outboundType == VkTurnConfig.OUTBOUND_AMNEZIAWG -> !profile?.awgConfig.isNullOrBlank()
            outboundType == VkTurnConfig.OUTBOUND_PROXY -> profile != null &&
                profile.server.isNotBlank() && profile.serverPort in 1..65535
            else -> !profile?.rawOutbound.isNullOrBlank()
        }
        val behaviorForCheck = IosSharedStore.loadAppBehavior()
        val vkAuthReady = behaviorForCheck.vkAuthEnabled && behaviorForCheck.vkAuthToken.isNotBlank()
        check(vk != null && vk.isComplete(vkAuthReady) && outboundConfigured) { "VK-TURN not configured" }

        runCatching { core.ftStop() }
        runCatching { core.wdttStop() }
        IosNet.awaitLocalPortClosed(listenPort, 3000)
        require(!IosNet.isLocalPortOpen(listenPort)) { "SOCKS port $listenPort is still in use" }
        IosNet.awaitLocalPortClosed(vk.listenPort, 3000)

        val listenAddr = "127.0.0.1:${vk.listenPort}"
        if (usesWdtt) {
            val coreListen = if (wdttRaw) "127.0.0.1:${awgLocalPort(listenPort)}" else listenAddr
            // На iOS лимит памяти PacketTunnelProvider — 15 МБ (Jetsam).
            // 27 воркеров с DTLS и UDP-сокетами весят ~45 МБ и моментально выбиваются системой при открытии игр.
            // Ограничиваем до 1 группы (9 воркеров максимум).
            val iosWorkers = if (vk.wdttWorkers <= 0) 9 else vk.wdttWorkers.coerceIn(1, 9)
            val behavior = IosSharedStore.loadAppBehavior()
            val vkToken = if (behavior.vkAuthEnabled) behavior.vkAuthToken.trim() else ""
            log(
                "Starting VK-TURN qWDTT core on $coreListen (mode=${if (wdttRaw) "raw" else "wg"}, peer=${vk.wdttDialAddr()}, " +
                    "workers=$iosWorkers (capped for iOS Jetsam 15MB), " +
                    "auth=${vk.wdttPlus.effectiveAuthMode().ifBlank { "auto" }}, " +
                    "turn-tcp=${vk.wdttPlus.rtNetworkMode}, obfs=${vk.wdttPlus.effectiveObfsMode()})"
            )
            core.wdttStart(
                vk.wdttCoreOptionsJson(
                    listen = coreListen,
                    deviceId = deviceId,
                    workersOverride = iosWorkers,
                    vkAuthToken = vkToken,
                )
            ).orThrow("WDTT start failed")
        } else {
            val iosStreams = if (vk.streams <= 0) 2 else vk.streams.coerceIn(1, 3)
            log("Starting VK-TURN freeturn listener on $listenAddr (streams=$iosStreams)")
            core.ftStart(vk.uri, listenAddr, vk.vkLink, iosStreams).orThrow("VK-TURN start failed")
        }

        // Prepared while the relay handshake (VK auth → DTLS → TURN) is in flight.
        val routing = IosSharedStore.loadRouting()
        // WG / freeturn TCP is IPv4-only → force A-only DNS so dual-stack sites don't dead-end.
        val traffic = IosSharedStore.loadTraffic().copy(domainStrategy = "ipv4_only")
        val profilesState = IosSharedStore.loadRoutingProfiles()
        val routingProfile = profilesState.resolve(config.routingProfileId)

        if (usesWdtt) {
            // The config only arrives once the first worker has a TURN session, so waiting on it doubles
            // as the relay-ready gate.
            val wgConf = core.wdttWaitConfig(VKTURN_RELAY_READY_TIMEOUT_MS)
            when {
                wdttRaw && wgConf.startsWith("RAWCONF:") -> {
                    profile = localSocksProfile("qWDTT Raw", awgLocalPort(listenPort))
                    log("VK-TURN WDTT Raw up (${wgConf.removePrefix("RAWCONF:")}); SOCKS on ${awgLocalPort(listenPort)}")
                }
                wdttRaw -> throw IllegalStateException(
                    "WDTT Raw: no address from the server — is -listen-raw on port " +
                        "${vk.wdttPlus.rawPortOrDefault()} enabled? (redeploy with auto-install)" +
                        core.wdttLastError().takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                )
                wgConf.isNotEmpty() -> {
                    profile = buildWdttWgProfile(wgConf, vk.listenPort)
                    log("VK-TURN WDTT relay up; WireGuard config from server applied")
                }
                !profile?.rawOutbound.isNullOrBlank() ->
                    log("VK-TURN WDTT: no GETCONF — falling back to the stored WireGuard config")
                else -> throw IllegalStateException(
                    "WDTT: no WireGuard config from server (GETCONF) and none stored" +
                        core.wdttLastError().takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                )
            }
        } else if (awaitVkTurnRelayReady(VKTURN_RELAY_READY_TIMEOUT_MS)) {
            log("VK-TURN relay up (${core.ftConnectedStreams()} stream(s)); starting WireGuard")
        } else {
            val streams = core.ftConnectedStreams()
            if (streams == 0) {
                throw IllegalStateException("VK-TURN: не удалось установить соединение с реле (0 стримов). Попробуйте переподключиться через несколько секунд.")
            }
            log("VK-TURN relay not ready yet ($streams stream(s)); starting outbound anyway")
        }

        activeProxyCore = ProxyCore.SingBox
        val exitProfile = requireNotNull(profile)

        // Chained exit proxy on top of the tunnel (WireGuard/WDTT and AmneziaWG exits).
        val chainProxy = if (outboundType != VkTurnConfig.OUTBOUND_PROXY) {
            vk.chainProxyLink.takeIf { it.isNotBlank() }
                ?.let { link ->
                    (ShareLinkParser.parse(link)
                        ?: org.olcbox.app.data.share.YptunInboundCodec.parse(link)?.let { it.proxy2 ?: it.proxy })
                        ?.takeIf { it.isComplete() }
                }
        } else null

        val awgSocks = if (outboundType == VkTurnConfig.OUTBOUND_AMNEZIAWG) {
            prepareAmneziaWgProxy(exitProfile, listenPort)
        } else null

        val proxyForCore = if (outboundType == VkTurnConfig.OUTBOUND_PROXY) exitProfile else chainProxy
        val useXray = proxyForCore != null && vk.resolvedProxyCore(proxyForCore) == ProxyCore.Xray

        if (useXray) {
            val xrayJson = when (outboundType) {
                VkTurnConfig.OUTBOUND_PROXY -> {
                    log("VK-TURN exit: proxy ${exitProfile.displayName()} over VK (tcp, Xray)")
                    XrayConfig.build(
                        profile = exitProfile,
                        listenPort = listenPort,
                        listenHost = LISTEN_HOST,
                        socksUsername = socksUsername,
                        socksPassword = socksPassword,
                        routing = routing,
                        traffic = traffic,
                        routingProfile = routingProfile,
                        blockQuic = false,
                        forceFamilyResolve = false,
                    )
                }
                VkTurnConfig.OUTBOUND_AMNEZIAWG -> {
                    log("VK-TURN chaining proxy ${chainProxy!!.displayName()} over AmneziaWG (Xray)")
                    XrayConfig.build(
                        profile = chainProxy,
                        olcrtcChainPort = awgLocalPort(listenPort),
                        listenPort = listenPort,
                        listenHost = LISTEN_HOST,
                        socksUsername = socksUsername,
                        socksPassword = socksPassword,
                        routing = routing,
                        traffic = traffic,
                        routingProfile = routingProfile,
                        blockQuic = false,
                        forceFamilyResolve = false,
                        chainViaDialerProxy = true,
                        directViaBase = true,
                    )
                }
                else -> {
                    log("VK-TURN chaining proxy ${chainProxy!!.displayName()} over WireGuard (Xray)")
                    XrayConfig.build(
                        profile = chainProxy,
                        wireguardBase = exitProfile,
                        listenPort = listenPort,
                        listenHost = LISTEN_HOST,
                        socksUsername = socksUsername,
                        socksPassword = socksPassword,
                        routing = routing,
                        traffic = traffic,
                        routingProfile = routingProfile,
                        blockQuic = false,
                        forceFamilyResolve = false,
                    )
                }
            }
            activeProxyCore = ProxyCore.Xray
            log("Starting Xray (VK-TURN, $outboundType) via $listenAddr")
            startXray(xrayJson, listenPort)
        } else {
            val json = when (outboundType) {
                VkTurnConfig.OUTBOUND_AMNEZIAWG -> {
                    log(
                        if (chainProxy != null) "VK-TURN chaining proxy ${chainProxy.displayName()} over AmneziaWG"
                        else "VK-TURN exit: AmneziaWG over VK"
                    )
                    vkTurnSingBox(
                        // With a chain proxy the chain IS the exit and dials THROUGH the AWG SOCKS as a
                        // base detour — so `direct` traffic still exits through the tunnel.
                        profile = chainProxy ?: requireNotNull(awgSocks),
                        chainPort = if (chainProxy != null) awgLocalPort(listenPort) else null,
                        listenPort = listenPort, socksUsername = socksUsername, socksPassword = socksPassword,
                        routing = routing, traffic = traffic, profilesState = profilesState,
                        routingProfile = routingProfile,
                        sniffOverrideDestination = true,
                        preferTcpRemoteDns = chainProxy == null,
                        directViaBase = chainProxy != null,
                    )
                }
                VkTurnConfig.OUTBOUND_PROXY -> {
                    log("VK-TURN exit: proxy ${exitProfile.displayName()} over VK (tcp)")
                    vkTurnSingBox(
                        profile = exitProfile, listenPort = listenPort,
                        socksUsername = socksUsername, socksPassword = socksPassword,
                        routing = routing, traffic = traffic, profilesState = profilesState,
                        routingProfile = routingProfile,
                    )
                }
                else -> if (chainProxy != null) {
                    log("VK-TURN chaining proxy ${chainProxy.displayName()} over WireGuard")
                    vkTurnSingBox(
                        profile = chainProxy, wireguardBase = exitProfile, listenPort = listenPort,
                        socksUsername = socksUsername, socksPassword = socksPassword,
                        routing = routing, traffic = traffic, profilesState = profilesState,
                        routingProfile = routingProfile,
                        directViaBase = true,
                    )
                } else {
                    vkTurnSingBox(
                        profile = exitProfile, listenPort = listenPort,
                        socksUsername = socksUsername, socksPassword = socksPassword,
                        routing = routing, traffic = traffic, profilesState = profilesState,
                        routingProfile = routingProfile,
                    )
                }
            }
            log("Starting sing-box (VK-TURN, $outboundType) via $listenAddr")
            startSingBox(json, listenPort)
        }

        if (!IosNet.awaitLocalPortOpen(listenPort, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("VK-TURN SOCKS port $listenPort did not open")
        }
        log("VK-TURN ready on $LISTEN_HOST:$listenPort")
    }

    private fun vkTurnSingBox(
        profile: ProxyProfile,
        listenPort: Int,
        socksUsername: String,
        socksPassword: String,
        routing: RoutingRules,
        traffic: TrafficSettings,
        profilesState: RoutingProfilesState,
        routingProfile: RoutingProfile? = null,
        wireguardBase: ProxyProfile? = null,
        chainPort: Int? = null,
        sniffOverrideDestination: Boolean = true,
        preferTcpRemoteDns: Boolean = false,
        directViaBase: Boolean = false,
    ): String = SingBoxConfig.build(
        profile = profile,
        wireguardBase = wireguardBase,
        olcrtcChainPort = chainPort,
        listenPort = listenPort,
        listenHost = LISTEN_HOST,
        socksUsername = socksUsername,
        socksPassword = socksPassword,
        routing = routing,
        traffic = traffic,
        routingProfile = routingProfile,
        singboxGeositeBase = profilesState.singboxGeositeBase,
        singboxGeoipBase = profilesState.singboxGeoipBase,
        dnsStrategyOverride = "ipv4_only",
        // VK-TURN carries UDP natively — never blackhole QUIC on this engine.
        blockQuic = false,
        sniffOverrideDestination = sniffOverrideDestination,
        preferTcpRemoteDns = preferTcpRemoteDns,
        directViaBase = directViaBase,
        cacheFilePath = IosSharedStore.path(SINGBOX_CACHE_FILE),
        // See the note on the Standard/Chain path: this log goes to a file the app tails.
        logLevel = "warn",
        logFilePath = IosSharedStore.path(IosTunnelSession.LOG_FILE),
    )

    /**
     * WireGuard outbound over the local WDTT listener, from the config the server returns — MTU clamped
     * to 1200: through VK TURN + DTLS + RTP-obf the real path MTU is well under the advertised 1280.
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
            val v = line.substring(eq + 1).trim()
            when (line.substring(0, eq).trim().lowercase()) {
                "privatekey" -> priv = v
                "publickey" -> pub = v
                "address" -> if (addr.isEmpty()) addr = v.substringBefore(',').trim()
                "mtu" -> mtu = v.toIntOrNull() ?: 0
            }
        }
        val localAddr = if (addr.isNotEmpty()) "\"$addr\"" else ""
        val effMtu = (if (mtu > 0) mtu else 1200).coerceAtMost(1200)
        val json = "{\"type\":\"wireguard\",\"server\":\"127.0.0.1\",\"server_port\":$listenPort,\"persistent_keepalive\":15," +
            "\"local_address\":[$localAddr],\"private_key\":\"$priv\",\"peer_public_key\":\"$pub\",\"mtu\":$effMtu}"
        return ProxyProfile(tag = "WDTT", type = "wireguard", server = "127.0.0.1", serverPort = listenPort, rawOutbound = json)
    }

    /**
     * Waits for the first VK-TURN stream. A manual VK captcha stops the clock: the user needs far more
     * than [timeoutMs] to solve one. The page is served by freeturn on localhost inside this extension;
     * [pendingCaptchaUrl] tells the app to show it.
     */
    private suspend fun awaitVkTurnRelayReady(timeoutMs: Int): Boolean {
        var mark = TimeSource.Monotonic.markNow()
        try {
            while (mark.elapsedNow().inWholeMilliseconds < timeoutMs) {
                if (core.ftConnectedStreams() > 0) return true
                val captcha = core.ftCaptchaUrl()
                if (captcha.isNotBlank() && captcha != pendingCaptchaUrl) {
                    pendingCaptchaUrl = captcha
                    log("VK просит капчу — откройте приложение, чтобы её решить")
                }
                // freeturn gives up on a manual captcha by itself (3 min), so this cannot wait forever.
                if (core.ftCaptchaActive()) mark = TimeSource.Monotonic.markNow()
                delay(50)
            }
            return false
        } finally {
            pendingCaptchaUrl = ""
        }
    }

    // ---------------------------------------------------------------------------------------
    // AmneziaWG → local SOCKS

    private suspend fun prepareAmneziaWgProxy(profile: ProxyProfile, socksPort: Int): ProxyProfile {
        if (profile.type != ProxyProfile.TYPE_AMNEZIAWG) return profile
        runCatching { core.awgStop() }
        val port = awgLocalPort(socksPort)
        IosNet.awaitLocalPortClosed(port, 3000)
        val listen = "127.0.0.1:$port"
        log("Starting AmneziaWG SOCKS on $listen")
        val conf = ensureAllowedIpsFullRoute(profile.awgConfig)
        core.awgStart(conf, listen).orThrow("AmneziaWG start failed")
        if (!IosNet.awaitLocalPortOpen(port, MOBILE_READY_TIMEOUT_MS)) {
            throw IllegalStateException("AmneziaWG SOCKS port $port did not open")
        }
        return localSocksProfile(profile.tag.ifBlank { "AmneziaWG" }, port)
    }

    /** Ensures AllowedIPs = 0.0.0.0/0, ::/0 and fallback DNS in the WireGuard/AmneziaWG INI so cryptokey routing never drops internet traffic. */
    private fun ensureAllowedIpsFullRoute(ini: String): String {
        if (ini.isBlank()) return ini
        var hasAllowedIps = false
        var hasDns = false
        val lines = ini.lineSequence().map { line ->
            val trim = line.trim()
            if (trim.startsWith("allowedips", ignoreCase = true) && '=' in trim) {
                hasAllowedIps = true
                "AllowedIPs = 0.0.0.0/0, ::/0"
            } else {
                if (trim.startsWith("dns", ignoreCase = true) && '=' in trim) {
                    hasDns = true
                }
                line
            }
        }.toMutableList()
        if (!hasAllowedIps) {
            val peerIdx = lines.indexOfLast { it.trim().equals("[peer]", ignoreCase = true) }
            if (peerIdx >= 0) {
                lines.add(peerIdx + 1, "AllowedIPs = 0.0.0.0/0, ::/0")
            } else {
                lines.add("AllowedIPs = 0.0.0.0/0, ::/0")
            }
        }
        if (!hasDns) {
            val ifaceIdx = lines.indexOfFirst { it.trim().equals("[interface]", ignoreCase = true) }
            if (ifaceIdx >= 0) {
                lines.add(ifaceIdx + 1, "DNS = 1.1.1.1, 8.8.8.8")
            }
        }
        return lines.joinToString("\n")
    }

    /** A SOCKS5 outbound to a loopback listener one of our cores serves (AmneziaWG, qWDTT Raw). */
    private fun localSocksProfile(tag: String, port: Int): ProxyProfile = ProxyProfile(
        tag = tag,
        type = "socks",
        server = "127.0.0.1",
        serverPort = port,
        rawOutbound = "{\"type\":\"socks\",\"server\":\"127.0.0.1\",\"server_port\":$port,\"version\":\"5\"}",
    )

    // ---------------------------------------------------------------------------------------
    // Geo assets

    /** Geo .dat for a VERBATIM config's own geosite:/geoip: selectors — not gated on a profile. */
    private fun ensureRawConfigGeoAssetPath(profile: RoutingProfile?, state: RoutingProfilesState): String {
        val geoip = profile?.geoipUrl?.takeIf { it.isNotBlank() } ?: state.geoipUrl
        val geosite = profile?.geositeUrl?.takeIf { it.isNotBlank() } ?: state.geositeUrl
        return if (runCatching { IosGeoAssets.ensureAssets(geoip, geosite) }.getOrDefault(false)) {
            IosGeoAssets.assetDir
        } else ""
    }

    private fun ensureGeoAssetPath(profile: RoutingProfile?, state: RoutingProfilesState): String {
        if (IosGeoAssets.hasGeosite() || IosGeoAssets.hasGeoip()) return IosGeoAssets.assetDir
        if (profile == null || !profile.needsGeoFiles()) return ""
        val ok = runCatching {
            IosGeoAssets.ensureAssets(profile.geoipUrl.ifBlank { state.geoipUrl }, profile.geositeUrl.ifBlank { state.geositeUrl })
        }.getOrDefault(false)
        return if (ok) {
            log("Geo databases ready for routing profile '${profile.displayName()}'")
            IosGeoAssets.assetDir
        } else {
            log("Geo databases unavailable; profile geo rules will be skipped on Xray")
            ""
        }
    }

    private fun xrayRoutingProfile(profile: RoutingProfile?, assetPath: String): RoutingProfile? {
        if (profile == null) return null
        if (profile.needsGeoFiles() && assetPath.isEmpty()) {
            log("Geo databases unavailable — applying '${profile.displayName()}' without geo selectors")
            return profile.withoutGeoSelectors()
        }
        return profile
    }

    private companion object {
        const val LISTEN_HOST = "127.0.0.1"
        const val MOBILE_READY_TIMEOUT_MS = 25_000

        /** olcRTC multi-room on iOS: main room + one extra (see startOlcRtc). */
        const val IOS_MAX_ROOMS = 2
        const val VKTURN_RELAY_READY_TIMEOUT_MS = 20_000
        const val RTC_DNS = "1.1.1.1:53"
        const val SINGBOX_CACHE_FILE = "singbox-cache.db"

        // Proxy types xray-core can serve from typed fields (same as Android).
        val XRAY_SUPPORTED_TYPES = setOf(
            ProxyProfile.TYPE_VLESS,
            ProxyProfile.TYPE_VMESS,
            ProxyProfile.TYPE_TROJAN,
            ProxyProfile.TYPE_SHADOWSOCKS,
        )
    }
}
