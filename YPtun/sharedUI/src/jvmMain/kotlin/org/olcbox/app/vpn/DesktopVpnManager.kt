package org.olcbox.app.vpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.olcbox.app.data.model.EngineType
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.OpenFluxConfig
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.repository.LocationsRepository
import org.olcbox.app.data.repository.SubscriptionFetchProxy
import org.olcbox.app.desktop.DesktopOs
import org.olcbox.app.desktop.DesktopPaths
import org.olcbox.app.ui.features.locations.components.SpeedSample
import org.olcbox.app.vpn.desktop.ConflictingVpnDetector
import org.olcbox.app.vpn.desktop.DesktopEngineController
import org.olcbox.app.vpn.desktop.DesktopHttpProxyBridge
import org.olcbox.app.vpn.desktop.DesktopNativeAssets
import org.olcbox.app.vpn.desktop.DesktopProxyController
import org.olcbox.app.vpn.desktop.DesktopTrafficStats
import org.olcbox.app.vpn.desktop.JvmAsnResolver
import org.olcbox.app.vpn.desktop.LinuxPrivilege
import org.olcbox.app.vpn.desktop.LinuxTunController
import org.olcbox.app.vpn.desktop.OlcRtcCommand
import org.olcbox.app.vpn.desktop.PacServer
import org.olcbox.app.vpn.desktop.WindowsTunController
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class DesktopVpnManager private constructor(
    private val locationsRepository: LocationsRepository,
    private val proxyController: DesktopProxyController = DesktopProxyController.current(),
    private val pacServer: PacServer = PacServer()
) : VpnManager {

    constructor(locationsRepository: LocationsRepository) : this(
        locationsRepository = locationsRepository,
        proxyController = DesktopProxyController.current(),
        pacServer = PacServer()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    init {
        // If a previous run crashed while system-proxy mode was active, the OS proxy may still point
        // at our now-dead local port (no internet). Clear that leftover on launch.
        scope.launch { runCatching { proxyController.clearStaleProxy() } }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val state = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadRoutingProfiles()
                if (org.olcbox.app.vpn.desktop.JvmGeoAssets.ensureAssets(state.geoipUrl, state.geositeUrl) && state.geoLastUpdated == 0L) {
                    org.olcbox.app.vpn.desktop.JvmVpnSettings.saveRoutingProfiles(state.copy(geoLastUpdated = System.currentTimeMillis()))
                }
            }
        }
    }

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()

    /** Ring buffer behind [logs]; see [addLog]. Guarded by itself. */
    private val logBuffer = ArrayDeque<String>(MAX_LOG_ENTRIES)
    private val logFlushPending = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _status = MutableStateFlow<VpnStatus>(VpnStatus.Disconnected)
    override val status: StateFlow<VpnStatus> = _status.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _connectedSinceEpochMs = MutableStateFlow(0L)
    override val connectedSinceEpochMs: StateFlow<Long> = _connectedSinceEpochMs.asStateFlow()

    private val _socksProxySettings = MutableStateFlow(DesktopSocksProxySettings())
    val socksProxySettings: StateFlow<DesktopSocksProxySettings> = _socksProxySettings.asStateFlow()

    /**
     * Live down/up throughput of the active tunnel, mirroring Android's `OlcboxVpnState.speed`. Drives
     * the optional Home-screen speed line; zero when not connected or when the toggle is off.
     */
    private val _speed = MutableStateFlow(SpeedSample(0L, 0L))
    val speed: StateFlow<SpeedSample> = _speed.asStateFlow()

    /**
     * Set by the UI layer: true while the "show speed on home" setting is on. Sampling is gated on it
     * exactly like Android gates its speed loop, so the default-off setting costs no periodic wake-up.
     */
    var speedSamplingProvider: () -> Boolean = { false }

    private var operationJob: Job? = null
    private var logJob: Job? = null
    private var tunLogJob: Job? = null
    private var watchdogJob: Job? = null
    private var speedJob: Job? = null
    private var process: Process? = null
    private var tunProcess: Process? = null
    private var olcRtcConfigPath: Path? = null
    private var generation = 0L

    /**
     * True while a reconnect started by the watchdog (not by the user) is in flight: a failed attempt
     * then retries with backoff instead of ending in Error, so a server that is briefly down (reboot,
     * network blip) is picked up again without a manual restart. A user start/stop clears it.
     */
    @Volatile private var autoReconnect = false
    private var autoReconnectAttempt = 0
    private val linuxTunController = LinuxTunController(::addLog)
    private val windowsTunController = WindowsTunController(::addLog)

    // In-process engines (sing-box / xray / AmneziaWG / Hysteria2 / VK-TURN / chained olcRTC),
    // the desktop port of the Android engine orchestration. Stealth keeps the olcrtc subprocess.
    private val engineController = DesktopEngineController(::addLog)
    private var engineLocation: LocationConfig? = null

    /**
     * The user's connection mode (TUN vs system proxy), supplied by the UI layer
     * (DesktopSettingsController). Defaults to TUN, the historical desktop behavior.
     */
    var connectionModeProvider: () -> AndroidConnectionMode = { AndroidConnectionMode.Tun }

    /** Proxy mode: whether to also set the OS system proxy. Defaults to yes, the historical behavior. */
    var setSystemProxyProvider: () -> Boolean = { true }

    /** The mode actually used by the current/last connection — drives the matching cleanup. */
    private var activeDesktopMode: DesktopMode? = null

    /**
     * The local SOCKS the running session really listens on: proxy mode drops the credentials and TUN
     * mode may have moved off a port another program holds (see [withFreeTunPort]).
     */
    @Volatile private var sessionSocks: DesktopSocksProxySettings? = null

    private fun liveSocks(): DesktopSocksProxySettings = sessionSocks ?: _socksProxySettings.value.normalized()

    /** Proxy mode only: the HTTP front the OS system proxy points at (see [startSystemProxy]). */
    private var httpProxyBridge: DesktopHttpProxyBridge? = null
    private var adMitmProxy: org.olcbox.app.vpn.adblock.AdMitmProxy? = null

    /** Returns `(host, port, auth?)` for an active VPN HTTP proxy so app downloads can route through it. */
    internal fun activeHttpProxyForAppRequests(): Triple<String, Int, Pair<String, String>?>? {
        if (!isConnected.value) return null
        val socks = liveSocks()
        val host = if (socks.host == "0.0.0.0" || socks.host == "::") "127.0.0.1" else socks.host
        if (httpProxyBridge != null) {
            return Triple(host, DesktopHttpProxyBridge.httpPortFor(socks.port), null)
        }
        val auth = if (socks.username.isNotBlank()) socks.username to socks.password else null
        return Triple(host, socks.port, auth)
    }

    /**
     * Set while a connect is waiting for the user to decide what to do about another VPN client that
     * is already running (see [resolveConflictingVpnClients]). The UI shows it and answers.
     */
    private val _vpnConflict = MutableStateFlow<VpnConflictPrompt?>(null)
    val vpnConflict: StateFlow<VpnConflictPrompt?> = _vpnConflict.asStateFlow()

    /** Products the user chose to keep this session — never asked about again until they change. */
    private val ignoredVpnConflicts = mutableSetOf<String>()

    /**
     * "Another VPN client is running" — the names, and the two answers the UI can give.
     * [close] terminates them and continues the connect; [ignore] connects anyway.
     */
    class VpnConflictPrompt internal constructor(
        val names: List<String>,
        private val decision: CompletableDeferred<Boolean>,
    ) {
        fun close() { decision.complete(true) }
        fun ignore() { decision.complete(false) }
    }

    override fun needsPermission(): Boolean = false

    /** Warms up the native engine library off the UI thread after window creation. */
    fun warmUpNativeCoreAsync() {
        scope.launch { runCatching { engineController.isSupported } }
    }

    override fun startVpn() = beginStart(auto = false)

    private fun beginStart(auto: Boolean) {
        autoReconnect = auto
        if (!auto) autoReconnectAttempt = 0
        val requestGeneration = ++generation
        operationJob = scope.launch {
            mutex.withLock {
                if (requestGeneration != generation) return@withLock

                val shouldRestart = _status.value is VpnStatus.Connected ||
                        _status.value is VpnStatus.Connecting ||
                        _status.value is VpnStatus.Reconnecting ||
                        process != null ||
                        tunProcess != null

                if (shouldRestart) {
                    setStatus(VpnStatus.Reconnecting)
                    addLog("Restarting desktop VPN for selected location")
                    stopDesktopMode(finalStatus = false)

                    if (requestGeneration != generation) return@withLock
                }

                startDesktopMode(requestGeneration, isRestart = shouldRestart)
            }
        }
    }

    override fun stopVpn() {
        autoReconnect = false
        generation++
        // Show it NOW: the stop itself waits for [mutex], which a start in flight may hold for a while,
        // and until then the UI would keep spinning on the old Connecting/Reconnecting state.
        if (_status.value !is VpnStatus.Disconnected) setStatus(VpnStatus.Stopping)
        operationJob = scope.launch {
            mutex.withLock {
                stopDesktopMode(finalStatus = true)
            }
        }
    }

    override val pingTimeoutMs: Long
        get() = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadAppBehavior().effectivePingTimeoutMs().toLong()
    override val pingRounds: Int
        get() = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadAppBehavior().effectivePingPrecision()
    override val freeServersFromPages: Boolean
        get() = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadAppBehavior().freeServersFromPages
    override val vkAccountAuthorized: Boolean
        get() = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadAppBehavior().hasVkAccountSession()

    override suspend fun ping(locationConfig: LocationConfig): Long? = pingInternal(locationConfig)

    override suspend fun ping(locationConfig: LocationConfig, isActive: Boolean): Long? = pingInternal(locationConfig, isActive)

    override suspend fun pingVerified(locationConfig: LocationConfig): Long? {
        val ms = pingInternal(locationConfig) ?: return null
        val behavior = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadAppBehavior()
        val mode = behavior.pingMode
        if (mode == org.olcbox.app.data.model.AppBehaviorSettings.PING_PROXY_GET ||
            mode == org.olcbox.app.data.model.AppBehaviorSettings.PING_PROXY_HEAD
        ) return ms
        proxyUrlTest(locationConfig.normalized(), behavior.effectivePingUrl(), "HEAD") ?: return null
        return ms
    }

    /**
     * Desktop port of AndroidVpnManager.pingInternal: the user-selected ping method (Settings →
     * «Пинг») overrides the per-engine default probe. TCP/ICMP probe the location's own server;
     * the URL is used only by the via-proxy GET/HEAD probes (throwaway xray/awg instances inside
     * yptuncore — works while disconnected, like v2rayNG/Happ).
     */
    /**
     * Settings «Точность пинга»: measures [pingRounds] times and keeps the lowest time. A location
     * that does not answer the first time is reported as unreachable right away.
     */
    private suspend fun pingInternal(locationConfig: LocationConfig, isActive: Boolean = true): Long? {
        var best: Long? = null
        repeat(pingRounds) {
            val ms = pingOnce(locationConfig, isActive)
            if (ms == null) return best
            if (best == null || ms < best!!) best = ms
        }
        return best
    }

    private suspend fun pingOnce(locationConfig: LocationConfig, isActive: Boolean = true): Long? {
        val config = locationConfig.normalized()
        val behavior = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadAppBehavior()
        val profile = config.proxy
        val hasProxy = profile != null
        // Trust Tunnel's profile carries a placeholder server/port; the real endpoint lives inside the tt:// blob.
        val ttEndpoint = profile?.takeIf { it.type == ProxyProfile.TYPE_TRUSTTUNNEL }
            ?.let { org.olcbox.app.data.importer.TrustTunnelParser.endpoints(it.ttConfig).firstOrNull() }
        val rawServer = ttEndpoint?.first ?: profile?.server
        val rawServerPort = ttEndpoint?.second ?: profile?.serverPort
        val isMieru = profile?.type == ProxyProfile.TYPE_MIERU
        val mieruEndpoint = if (isMieru && (rawServer.isNullOrBlank() || rawServer == "mieru-config")) {
            profile?.mieruConfig?.takeIf { it.isNotBlank() }?.let {
                org.olcbox.app.data.importer.MieruConfigParser.parse(it)
            }
        } else null
        val server = mieruEndpoint?.server ?: rawServer
        val serverPort = mieruEndpoint?.serverPort ?: rawServerPort
        val proxyType = profile?.type
        when (behavior.pingMode) {
            org.olcbox.app.data.model.AppBehaviorSettings.PING_TCP ->
                if (hasProxy) {
                    return when (proxyType) {
                        ProxyProfile.TYPE_AMNEZIAWG ->
                            if (isActive && isConnected.value) tunnelPing()
                            else awgProbePing(profile?.awgConfig.orEmpty())
                        ProxyProfile.TYPE_HYSTERIA2, ProxyProfile.TYPE_TUIC ->
                            if (isActive && isConnected.value) tunnelPing()
                            else icmpPing(profile?.server.orEmpty())
                        else -> tcpPing(server, serverPort)
                    }
                }
            org.olcbox.app.data.model.AppBehaviorSettings.PING_ICMP ->
                if (hasProxy) return icmpPing(server)
            org.olcbox.app.data.model.AppBehaviorSettings.PING_PROXY_GET ->
                if (hasProxy) return proxyUrlTest(config, behavior.effectivePingUrl(), "GET", isActive)
            org.olcbox.app.data.model.AppBehaviorSettings.PING_PROXY_HEAD ->
                if (hasProxy) return proxyUrlTest(config, behavior.effectivePingUrl(), "HEAD", isActive)
            else -> { /* PING_AUTO → engine-specific default below */ }
        }
        return when {
            // Obfuscated transports whose real endpoint is blocked/hidden: probe through the live
            // tunnel when connected; otherwise the best standalone probe available.
            config.engine == EngineType.VkTurn -> tunnelPing()
            config.engine == EngineType.Zapret ->
                if (isActive && isConnected.value) tunnelPing() else null
            proxyType == ProxyProfile.TYPE_MIERU ->
                if (isActive && isConnected.value) tunnelPing() else (tcpPing(server, serverPort) ?: icmpPing(server))
            proxyType == ProxyProfile.TYPE_AMNEZIAWG ->
                if (isActive && isConnected.value) tunnelPing()
                else awgProbePing(profile?.awgConfig.orEmpty())
            proxyType == ProxyProfile.TYPE_HYSTERIA2 || proxyType == ProxyProfile.TYPE_TUIC ->
                if (isActive && isConnected.value) tunnelPing()
                else icmpPing(profile?.server.orEmpty())
            // Trust Tunnel: through the live tunnel when up, else TCP to the endpoint decoded from the tt:// link.
            proxyType == ProxyProfile.TYPE_TRUSTTUNNEL ->
                if (isActive && isConnected.value) tunnelPing() else tcpPing(server, serverPort)
            proxyType == ProxyProfile.TYPE_OPENVPN ->
                if (isActive && isConnected.value) tunnelPing() else icmpPing(profile?.server.orEmpty())
            proxyType == ProxyProfile.TYPE_SSTP ->
                if (isActive && isConnected.value) tunnelPing() else sstpProbePing(profile)
            proxyType == ProxyProfile.TYPE_NAIVE ->
                if (isActive && isConnected.value) tunnelPing() else naiveReachabilityPing(profile)
            config.engine == EngineType.Standard || config.engine == EngineType.Chain ->
                tcpPing(profile?.server, profile?.serverPort)
            else -> OlcRtcConnectionChecker.ping(
                locationConfig = locationConfig,
                deviceId = locationsRepository.getDeviceIdentity()
            )
        }
    }

    /** TCP-connect latency to host:port in ms (IPv4-first across resolved addrs), or null if unreachable. */
    private suspend fun tcpPing(host: String?, port: Int?): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        PingProbeHelpers.tcpPing(host, port, pingTimeoutMs.toInt(), TCP_PING_ATTEMPTS)
    }

    private suspend fun naiveReachabilityPing(profile: ProxyProfile?): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (profile == null || profile.server.isBlank() || profile.serverPort !in 1..65535) return@withContext null
        if (profile.naiveQuic) {
            PingProbeHelpers.tcpPing(profile.server, profile.serverPort, pingTimeoutMs.toInt(), TCP_PING_ATTEMPTS)
                ?: icmpPing(profile.server)
        } else {
            PingProbeHelpers.tlsPing(
                host = profile.server,
                port = profile.serverPort,
                sni = profile.sni,
                allowInsecure = profile.allowInsecure,
                timeoutMs = pingTimeoutMs.toInt(),
                attempts = TCP_PING_ATTEMPTS,
            ) ?: PingProbeHelpers.tcpPing(profile.server, profile.serverPort, pingTimeoutMs.toInt(), TCP_PING_ATTEMPTS)
        }
    }

    /**
     * ICMP latency to [host]. Java's isReachable needs raw-socket privileges on Windows, so when it
     * fails we shell out to the system `ping` and parse the reported time.
     */
    private suspend fun icmpPing(host: String?): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (host.isNullOrBlank()) return@withContext null
        var best: Long? = null
        repeat(TCP_PING_ATTEMPTS) {
            val ms = runCatching {
                val addr = java.net.InetAddress.getByName(host)
                val start = System.nanoTime()
                if (addr.isReachable(pingTimeoutMs.toInt())) (System.nanoTime() - start) / 1_000_000L else null
            }.getOrNull() ?: systemPing(host)
            if (ms != null && (best == null || ms < best!!)) best = ms
        }
        best
    }

    /** One `ping` invocation via the OS binary; returns the echoed time in ms or null. */
    private fun systemPing(host: String): Long? = runCatching {
        val timeoutMs = pingTimeoutMs.toInt()
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        val command = if (isWindows) {
            listOf("ping", "-n", "1", "-w", timeoutMs.toString(), host)
        } else {
            listOf("ping", "-c", "1", "-W", (timeoutMs / 1000).coerceAtLeast(1).toString(), host)
        }
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(timeoutMs + 2_000L, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return@runCatching null
        }
        if (process.exitValue() != 0) return@runCatching null
        // "time=23ms" / "время=23мс" / "time<1ms" — grab the first number before ms/мс.
        Regex("[=<]\\s*(\\d+)\\s*(?:ms|мс)", RegexOption.IGNORE_CASE)
            .find(output)?.groupValues?.get(1)?.toLongOrNull()
    }.getOrNull()

    /** Pre-connection AmneziaWG latency: a throwaway WG handshake probe inside yptuncore. */
    private suspend fun awgProbePing(awgConfig: String): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (awgConfig.isBlank()) return@withContext null
        val ms = runCatching { org.olcbox.app.vpn.desktop.YpTunCore.awgProbe(awgConfig) }.getOrDefault(-1L)
        if (ms >= 0) ms else null
    }

    private suspend fun sstpProbePing(profile: ProxyProfile?): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (profile == null || profile.server.isBlank()) return@withContext null
        val ms = runCatching {
            org.olcbox.app.vpn.desktop.YpTunCore.sstpProbe(SstpConfigJson.encode(profile))
        }.getOrDefault(-1L)
        if (ms >= 0) ms else null
    }

    /**
     * End-to-end latency through the live tunnel: a SOCKS5 CONNECT to 1.1.1.1:443 via the running
     * core's local SOCKS. Returns null when no core is up.
     */
    private suspend fun tunnelPing(): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (!isConnected.value) return@withContext null
        val socks = liveSocks()
        var best: Long? = null
        repeat(TCP_PING_ATTEMPTS) {
            val ms = runCatching {
                socks5ConnectRtt(
                    socks.host, socks.port, socks.username, socks.password,
                    TUNNEL_PROBE_HOST, TUNNEL_PROBE_PORT, pingTimeoutMs.toInt()
                )
            }.getOrNull()
            if (ms != null && (best == null || ms < best!!)) best = ms
        }
        best
    }

    /** Hand-rolled SOCKS5 CONNECT to an IPv4 target through proxyHost:proxyPort; returns RTT ms. */
    private fun socks5ConnectRtt(
        proxyHost: String, proxyPort: Int, username: String, password: String,
        targetHost: String, targetPort: Int, timeoutMs: Int
    ): Long? {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
            socket.soTimeout = timeoutMs
            val out = socket.getOutputStream()
            val inp = socket.getInputStream()
            val start = System.nanoTime()

            val useAuth = username.isNotBlank()
            out.write(if (useAuth) byteArrayOf(0x05, 0x02, 0x00, 0x02) else byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val sel = readExactly(inp, 2)
            if (sel[0].toInt() and 0xFF != 0x05) return null
            when (sel[1].toInt() and 0xFF) {
                0x00 -> {}
                0x02 -> {
                    val u = username.encodeToByteArray(); val p = password.encodeToByteArray()
                    val a = ByteArray(3 + u.size + p.size)
                    a[0] = 0x01; a[1] = u.size.toByte(); u.copyInto(a, 2)
                    a[2 + u.size] = p.size.toByte(); p.copyInto(a, 3 + u.size)
                    out.write(a); out.flush()
                    if (readExactly(inp, 2)[1].toInt() and 0xFF != 0x00) return null
                }
                else -> return null
            }

            val ip = targetHost.split('.').map { it.toInt() }
            val req = byteArrayOf(
                0x05, 0x01, 0x00, 0x01,
                ip[0].toByte(), ip[1].toByte(), ip[2].toByte(), ip[3].toByte(),
                ((targetPort shr 8) and 0xFF).toByte(), (targetPort and 0xFF).toByte()
            )
            out.write(req); out.flush()

            val head = readExactly(inp, 4)
            if (head[1].toInt() and 0xFF != 0x00) return null
            val addrLen = when (head[3].toInt() and 0xFF) {
                0x01 -> 4; 0x04 -> 16; 0x03 -> readExactly(inp, 1)[0].toInt() and 0xFF
                else -> return null
            }
            readExactly(inp, addrLen + 2)
            return (System.nanoTime() - start) / 1_000_000L
        }
    }

    private fun readExactly(inp: java.io.InputStream, n: Int): ByteArray {
        val buf = ByteArray(n); var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) throw java.io.EOFException("short read")
            off += r
        }
        return buf
    }

    /**
     * Per-server proxy URL test (à la v2rayNG / Happ): a throwaway xray instance inside yptuncore
     * fetches [url] through the location's proxy. AmneziaWG goes through a throwaway awg tunnel;
     * Hysteria2 isn't xray-serviceable (use Auto/ICMP). Works while disconnected.
     */
    private suspend fun proxyUrlTest(
        location: LocationConfig,
        url: String,
        method: String,
        isActive: Boolean = false,
    ): Long? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val profile = location.proxy ?: run {
            addLog("Proxy $method ping: location has no proxy")
            return@withContext null
        }
            if (profile.type == ProxyProfile.TYPE_AMNEZIAWG) {
                if (isActive && isConnected.value) {
                    val socks = liveSocks()
                    val configJson = PingProbeHelpers.buildLiveSocksPingConfig(
                        tag = "awg-live-ping",
                        host = socks.host,
                        port = socks.port,
                        username = socks.username,
                        password = socks.password,
                    )
                    val ms = runCatching {
                        org.olcbox.app.vpn.desktop.YpTunCore.xrayMeasureDelay(configJson, url, method, pingTimeoutMs.toInt())
                    }.getOrDefault(-1L)
                    if (ms >= 0) return@withContext ms
                    val fallbackRtt = tunnelPing()
                    if (fallbackRtt != null && fallbackRtt >= 0) return@withContext fallbackRtt
                }
                val awgConfig = profile.awgConfig.orEmpty()
                if (awgConfig.isBlank()) return@withContext null
                val ms = runCatching {
                    org.olcbox.app.vpn.desktop.YpTunCore.awgMeasureDelay(awgConfig, url, method, pingTimeoutMs.toInt())
                }.getOrDefault(-1L)
                if (ms >= 0) return@withContext ms
                val handshakeMs = runCatching {
                    org.olcbox.app.vpn.desktop.YpTunCore.awgProbe(awgConfig)
                }.getOrDefault(-1L)
                return@withContext if (handshakeMs >= 0) handshakeMs else null
            }
            // Trust Tunnel isn't xray-serviceable either: raise a throwaway SOCKS-only client and fetch through it.
            if (profile.type == ProxyProfile.TYPE_TRUSTTUNNEL) {
                return@withContext trustTunnelUrlTest(profile, url, method)
            }
            if (profile.type == ProxyProfile.TYPE_MIERU) {
                if (isConnected.value && location == engineLocation) {
                    val socks = liveSocks()
                    val configJson = org.olcbox.app.vpn.xray.XrayConfig.build(
                        profile = ProxyProfile(
                            tag = "mieru-live-ping",
                            type = "socks",
                            server = socks.host,
                            serverPort = socks.port,
                            username = socks.username,
                            password = socks.password,
                        ),
                        listenPort = (20_000..60_000).random(),
                        listenHost = "127.0.0.1",
                        logLevel = "none",
                        blockQuic = false,
                    )
                    val ms = runCatching {
                        org.olcbox.app.vpn.desktop.YpTunCore.xrayMeasureDelay(configJson, url, method, pingTimeoutMs.toInt())
                    }.getOrDefault(-1L)
                    if (ms >= 0) return@withContext ms
                }
                val link = profile.mieruConfig.trim()
                if (link.isBlank()) return@withContext null
                val port = runCatching { java.net.ServerSocket(0).use { it.localPort } }.getOrNull() ?: return@withContext null
                val proc = org.olcbox.app.vpn.desktop.DesktopMieru(::addLog)
                try {
                    proc.start(shareLink = link, listenPort = port)
                    val configJson = org.olcbox.app.vpn.xray.XrayConfig.build(
                        profile = ProxyProfile(
                            tag = "mieru-probe",
                            type = "socks",
                            server = "127.0.0.1",
                            serverPort = port,
                        ),
                        listenPort = (20_000..60_000).random(),
                        listenHost = "127.0.0.1",
                        logLevel = "none",
                        blockQuic = false,
                    )
                    val ms = runCatching {
                        org.olcbox.app.vpn.desktop.YpTunCore.xrayMeasureDelay(configJson, url, method, pingTimeoutMs.toInt())
                    }.getOrDefault(-1L)
                    return@withContext if (ms >= 0) ms else null
                } catch (e: Exception) {
                    addLog("Proxy $method ping (Mieru) failed: ${e.message}")
                    return@withContext null
                } finally {
                    proc.stop()
                }
            }
            if (profile.type == ProxyProfile.TYPE_NAIVE) {
                if (isActive && isConnected.value) {
                    val socks = liveSocks()
                    val configJson = PingProbeHelpers.buildLiveSocksPingConfig(
                        tag = "naive-live-ping",
                        host = socks.host,
                        port = socks.port,
                        username = socks.username,
                        password = socks.password,
                    )
                    val ms = runCatching {
                        org.olcbox.app.vpn.desktop.YpTunCore.xrayMeasureDelay(configJson, url, method, pingTimeoutMs.toInt())
                    }.getOrDefault(-1L)
                    if (ms >= 0) return@withContext ms
                    val fallbackRtt = tunnelPing()
                    if (fallbackRtt != null && fallbackRtt >= 0) return@withContext fallbackRtt
                }
                return@withContext naiveReachabilityPing(profile)
            }
            if (profile.type == ProxyProfile.TYPE_HYSTERIA2 || profile.type == ProxyProfile.TYPE_TUIC || profile.type == ProxyProfile.TYPE_OPENVPN || profile.type == ProxyProfile.TYPE_SSTP) {
                addLog("Proxy $method ping: ${profile.type} is not supported by the Xray probe (use Auto/ICMP)")
                return@withContext null
            }
            if (profile.server.isBlank()) return@withContext null
            val listenPort = (20_000..60_000).random()
            // A verbatim raw config (xhttp/splithttp/reality) can't be rebuilt from type/server/port —
            // its transport lives only in rawXrayConfig. Probe THROUGH that verbatim proxy outbound, or
            // the test dials a plain vless and falsely reports the server unreachable. Mirrors Android.
            val rawXray = profile.rawXrayConfig
            val configJson = if (!rawXray.isNullOrBlank()) {
                org.olcbox.app.vpn.xray.XrayConfig.buildRawProxyPingConfig(
                    rawConfigJson = rawXray,
                    listenPort = listenPort,
                    listenHost = "127.0.0.1",
                ) ?: run {
                    addLog("Proxy $method ping: no proxy outbound in verbatim config for ${profile.server}")
                    return@withContext null
                }
            } else runCatching {
                org.olcbox.app.vpn.xray.XrayConfig.build(
                    profile = profile,
                    listenPort = listenPort,
                    listenHost = "127.0.0.1",
                    logLevel = "none",
                    blockQuic = false,
                )
            }.getOrElse {
                addLog("Proxy $method ping: failed to build test config: ${it.message}")
                return@withContext null
            }
            val ms = runCatching {
                org.olcbox.app.vpn.desktop.YpTunCore.xrayMeasureDelay(configJson, url, method, pingTimeoutMs.toInt())
            }.getOrElse {
                addLog("Proxy $method ping error for ${profile.server}: ${it.message}")
                -1L
            }
            if (ms >= 0) ms else null
        }

    private suspend fun trustTunnelUrlTest(profile: ProxyProfile, url: String, method: String): Long? {
        val port = (20_000..60_000).random()
        val dirName = "trusttunnel-ping-$port"
        val client = org.olcbox.app.vpn.desktop.DesktopTrustTunnel { }
        try {
            client.start(profile.ttConfig, port, dirName)
            val deadline = System.currentTimeMillis() + pingTimeoutMs + 5_000
            while (System.currentTimeMillis() < deadline && client.isRunning() &&
                runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) } }.isFailure
            ) {
                kotlinx.coroutines.delay(100)
            }
            if (!client.isRunning()) {
                addLog("Proxy $method ping: Trust Tunnel client exited")
                return null
            }
            val configJson = org.olcbox.app.vpn.xray.XrayConfig.build(
                profile = ProxyProfile(tag = "trusttunnel", type = "socks", server = "127.0.0.1", serverPort = port),
                listenPort = (20_000..60_000).random(),
                listenHost = "127.0.0.1",
                logLevel = "none",
                blockQuic = false,
            )
            val ms = runCatching {
                org.olcbox.app.vpn.desktop.YpTunCore.xrayMeasureDelay(configJson, url, method, pingTimeoutMs.toInt())
            }.getOrElse {
                addLog("Proxy $method ping (Trust Tunnel) error: ${it.message}")
                -1L
            }
            if (ms < 0) addLog("Proxy $method ping: no response via Trust Tunnel for $url")
            return if (ms >= 0) ms else null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("Proxy $method ping (Trust Tunnel) failed: ${e.message}")
            return null
        } finally {
            client.stop()
            org.olcbox.app.vpn.desktop.DesktopTrustTunnel.deleteWorkDir(dirName)
        }
    }

    /**
     * IPv4 addresses of the engines' upstream servers for [location] — routed around the Windows
     * TUN so the engines' own traffic doesn't loop through the tunnel they provide.
     */
    private suspend fun resolveBypassServerIps(location: LocationConfig): List<String> {
        val config = location.normalized()
        val hosts = buildList {
            config.proxy?.let { profile ->
                if (profile.type == ProxyProfile.TYPE_TRUSTTUNNEL) {
                    // The real endpoints live inside the tt:// blob (profile.server is a placeholder),
                    // so they come from the decoded [endpoint] table. The client dials them from its
                    // own subprocess, which has no VpnService.protect() equivalent here.
                    addAll(org.olcbox.app.vpn.desktop.DesktopTrustTunnel.endpointHosts(profile.ttConfig))
                } else {
                    if (!profile.rawXrayConfig.isNullOrBlank()) {
                        // A raw JSON subscription with balancers (e.g. leastLoad across multiple nodes)
                        // dials every outbound's upstream server, while profile.server holds only the first.
                        addAll(org.olcbox.app.vpn.xray.XrayConfig.extractRawOutboundHosts(profile.rawXrayConfig!!))
                    }
                    if (profile.server.isNotBlank() && profile.server != "127.0.0.1") {
                        add(profile.server)
                    }
                }
                awgEndpointHost(profile)?.let { add(it) }
            }
            // snolc runs as its own subprocess (no protect() here): its carrier dials the exit node directly,
            // so that host stays outside the TUN or the tunnel would carry its own transport.
            config.snolc?.host?.takeIf { it.isNotBlank() }?.let { add(it) }
            // WARP on the client side: awgproxy dials Cloudflare from this process (no VpnService.protect on a PC),
            // so that endpoint must stay outside the TUN or the tunnel would carry its own handshake.
            if (config.warpEnabled && config.warpMode == org.olcbox.app.data.model.WarpMode.Client) {
                add(org.olcbox.app.vpn.warp.WarpHelper.pinnedHost("engage.cloudflareclient.com"))
            }
            // NOTE: config.proxy2 (the cascade exit) deliberately gets NO bypass route. Nothing on this
            // machine ever dials it — it is reached by the MAIN proxy, from the exit server — so a host
            // route only pins its address outside the tunnel, which is the opposite of what a cascade
            // wants. Only hops we open a local socket to belong here.
            config.vkturn?.let { vk ->
                runCatching { java.net.URI(vk.uri).host }.getOrNull()?.takeIf { it.isNotBlank() }?.let { add(it) }
                // WDTT dials the wdtt-server directly by address instead of through a freeturn URI.
                if (vk.usesWdtt()) {
                    vk.wdttPeer.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                // csqtt too: the Rust client dials its server directly.
                if (vk.usesCsqtt()) {
                    vk.csqttPeerAddr().substringBeforeLast(':').removePrefix("[").removeSuffix("]")
                        .takeIf { it.isNotBlank() }?.let { add(it) }
                }
                // The freeturn/WDTT core keeps talking to VK's control plane for the anonymous call
                // token it re-authenticates with; carve those out too or the relay dies mid-session.
                addAll(VK_TURN_CONTROL_HOSTS)
            }
            // MasterDNS speaks plain UDP DNS to its resolvers; looping those into the TUN deadlocks the
            // tunnel they are carrying (Android protects the sockets instead). It balances across ALL of
            // them and reactivates ones it had dropped, so every resolver has to be carved out, not just
            // the one in use.
            config.masterDns?.resolverHosts()?.forEach { add(it) }
            // OpenFlux runs as its own subprocess (no protect() here either): its carrier endpoints go
            // around the TUN, or the tunnel would carry itself. The dynamic ones come as prefixes below.
            config.openFlux?.let { of ->
                if (of.usesMax()) {
                    addAll(OPENFLUX_MAX_HOSTS)
                } else {
                    val urls = if (of.isSession()) of.carriers.map { it.url } else listOf(of.docUrl)
                    urls.forEach { u ->
                        runCatching { java.net.URI(u).host }.getOrNull()?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                    // Every carrier in play (a session may mix several), not just the single one.
                    val types = if (of.isSession()) of.carriers.map { it.type } else listOf(of.transport)
                    if (OpenFluxConfig.TRANSPORT_DIRECT in types) {
                        of.carriers.firstOrNull { it.type == OpenFluxConfig.TRANSPORT_DIRECT }
                            ?.dial?.substringBeforeLast(':')?.trim('[', ']')?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                    types.filter { it != OpenFluxConfig.TRANSPORT_DIRECT }.forEach { type ->
                        when (type) {
                            OpenFluxConfig.TRANSPORT_MAILRU -> addAll(listOf("cloud.mail.ru", "docs.datacloudmail.ru"))
                            OpenFluxConfig.TRANSPORT_CUPS -> add("interview.cups.online")
                            OpenFluxConfig.TRANSPORT_AVITO -> add("code.avito.ru")
                            OpenFluxConfig.TRANSPORT_TELEMOST -> add("telemost.yandex.ru")
                            // The new editor's relay, push channel and the Disk redirect it authorizes through.
                            OpenFluxConfig.TRANSPORT_VYANDEX -> addAll(listOf("docs.yandex.ru", "volga.yandex.ru", "push.yandex.ru", "disk.yandex.ru"))
                            else -> add("docs.yandex.ru")
                        }
                    }
                }
            }
            // The Telegram-over-WARP proxy is a SECOND tunnel living in this same process. Android
            // keeps its UDP off the VPN with VpnService.protect(); desktop has no protect, so route
            // WARP around the TUN instead — otherwise enabling the main VPN kills the Telegram proxy.
            // The endpoint is only known after the proxy's sweep picks one (and it rotates), so carve
            // out every candidate rather than just the live one.
            if (org.olcbox.app.vpn.desktop.JvmVpnSettings.loadAppBehavior().telegramProxyEnabled) {
                addAll(org.olcbox.app.vpn.telegram.DesktopTelegramProxy.candidateEndpointHosts())
            }
        }
        // "Обход LAN" on Windows. Android carves the private ranges out of the VpnService routes;
        // here the TUN grabs 0.0.0.0/1 + 128.0.0.0/1 at metric 1, so ONLY the adapter's own subnet
        // stayed reachable (by its more specific on-link route) and every OTHER private range — a
        // 10.x NAS while the laptop sits on 192.168.x, a second VLAN, a docker bridge — was
        // swallowed by the tunnel no matter what the toggle said. Sending them via the physical
        // gateway alongside the engines' own bypass routes is the same mechanism, applied to LAN.
        //
        // Deliberately NOT here: 127/8 and 169.254/16. Windows serves both from its own more
        // specific on-link routes, and pinning them to a gateway at metric 1 would break loopback
        // and APIPA instead of fixing anything.
        val lanPrefixes = if (org.olcbox.app.vpn.desktop.JvmVpnSettings.loadRouting().bypassLan) {
            listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
        } else {
            emptyList()
        }
        val resolved = hosts.distinct().flatMap { host ->
            runCatching {
                java.net.InetAddress.getAllByName(host)
                    .filterIsInstance<java.net.Inet4Address>()
                    .map { it.hostAddress }
            }.getOrElse {
                addLog("Could not resolve $host for TUN bypass route: ${it.message}")
                emptyList()
            }
        }
        return (resolved + vkTurnMediaPrefixes(config) + openFluxCarrierPrefixes(config) + lanPrefixes)
            .distinct().filter { it != "127.0.0.1" }
    }

    /**
     * VK/OK network prefixes to keep OUT of the tunnel while a VK-TURN location is up.
     *
     * VK-TURN relays through VK's own TURN servers, and the provider picks those endpoints at runtime
     * — there is no address to carve out up front. On Android that doesn't matter, because the whole
     * process is bound to the upstream network; on Windows the TUN's 0.0.0.0/1 + 128.0.0.0/1 capture
     * swallows the relay's own sockets, so the transport ends up carried by the tunnel it is carrying.
     * That is why VK-TURN "connects" (the relay comes up before the TUN) and then moves no traffic.
     *
     * Since single addresses can't be enumerated, the whole VK/Mail.ru media plane leaves the tunnel.
     * That is not a leak of anything the user wanted tunnelled: VK-TURN's entire premise is that this
     * traffic rides VK. Unresolvable ASNs are simply dropped.
     */
    private suspend fun vkTurnMediaPrefixes(config: LocationConfig): List<String> {
        if (config.vkturn == null) return emptyList()
        val cidrs = runCatching { JvmAsnResolver.ensure(VK_TURN_ASNS) }.getOrDefault(emptyMap())
        val prefixes = cidrs.values.flatten()
            .filter { it.contains('.') } // IPv4 only: the TUN capture we escape is IPv4
            .distinct()
            .take(MAX_VK_TURN_BYPASS_PREFIXES)
        if (prefixes.isEmpty()) {
            addLog("VK-TURN: could not resolve VK/OK prefixes — the relay may be captured by the TUN")
        } else {
            addLog("VK-TURN: routing ${prefixes.size} VK/OK prefix(es) around the TUN so the relay keeps its own path")
        }
        return prefixes
    }

    /**
     * The carrier networks an OpenFlux location rides, kept OUT of the TUN for the same reason as
     * [vkTurnMediaPrefixes]: the Yandex Docs balancer host and the MAX call's TURN relays are only known
     * at runtime. Yandex Docs → Yandex's AS13238; MAX → VK's networks (MAX is VK's messenger).
     */
    private suspend fun openFluxCarrierPrefixes(config: LocationConfig): List<String> {
        val of = config.openFlux ?: return emptyList()
        val asns = if (of.usesMax()) VK_TURN_ASNS else OPENFLUX_YANDEX_ASNS
        val prefixes = runCatching { JvmAsnResolver.ensure(asns) }.getOrDefault(emptyMap())
            .values.flatten()
            .filter { it.contains('.') }
            .distinct()
            .take(MAX_VK_TURN_BYPASS_PREFIXES)
        addLog("OpenFlux: routing ${prefixes.size} ${if (of.usesMax()) "VK/MAX" else "Yandex"} prefix(es) around the TUN")
        return prefixes
    }

    /** The `Endpoint = host:port` of an AmneziaWG INI config, if any. */
    private fun awgEndpointHost(profile: ProxyProfile): String? {
        if (profile.awgConfig.isBlank()) return null
        val line = profile.awgConfig.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("Endpoint", ignoreCase = true) && "=" in it }
            ?: return null
        val value = line.substringAfter("=").trim()
        return value.substringBeforeLast(":").trim('[', ']').takeIf { it.isNotBlank() }
    }

    override suspend fun checkConnection(locationConfig: LocationConfig): Long? {
        return OlcRtcConnectionChecker.check(
            locationConfig = locationConfig,
            deviceId = locationsRepository.getDeviceIdentity()
        )
    }

    override fun subscriptionFetchProxy(): SubscriptionFetchProxy? {
        val currentStatus = status.value
        if (currentStatus !is VpnStatus.Connected &&
            currentStatus !is VpnStatus.Reconnecting
        ) {
            return null
        }

        val socks = liveSocks()
        return SubscriptionFetchProxy(
            host = socks.host,
            port = socks.port,
            username = socks.username,
            password = socks.password
        )
    }

    fun updateSocksProxySettings(settings: DesktopSocksProxySettings) {
        val normalized = settings.normalized()
        _socksProxySettings.value = normalized
        pacServer.updateSocksTarget(
            socksHost = normalized.host,
            socksPort = normalized.port,
            socksUsername = normalized.username,
            socksPassword = normalized.password
        )
    }

    fun close() {
        runBlocking {
            autoReconnect = false
            generation++
            operationJob?.cancel()

            val stopped = withTimeoutOrNull(4_000L) {
                mutex.withLock {
                    stopDesktopMode(finalStatus = true)
                }
            } != null

            if (!stopped) {
                // Best-effort teardown when a stalled start still holds [mutex], so closing the app
                // can never freeze the UI indefinitely on Windows.
                runCatching { httpProxyBridge?.stop() }
                httpProxyBridge = null
                runCatching { adMitmProxy?.stop() }
                adMitmProxy = null
                runCatching { pacServer.stop() }
                withTimeoutOrNull(2_000L) { runCatching { proxyController.restore() } }
            }

            withTimeoutOrNull(2_000L) { runCatching { engineController.close() } }
            scope.cancel()
        }
    }

    private suspend fun startDesktopMode(requestGeneration: Long, isRestart: Boolean) {
        setStatus(if (isRestart) VpnStatus.Reconnecting else VpnStatus.Connecting)

        val active = locationsRepository.getActiveLocation()
        val location = active?.location?.normalized()

        if (location == null || !location.isComplete(vkAccountAuthorized)) {
            setStatus(VpnStatus.Error("No active location"))
            addLog("Add a valid location before starting desktop proxy")
            return
        }

        // Another VPN client owning the adapter (or the system proxy) is the one failure mode that
        // looks exactly like a broken YPtun. Ask about it BEFORE anything is started.
        resolveConflictingVpnClients()

        try {
            val ready = CompletableDeferred<Unit>()
            val startupFailure = CompletableDeferred<String>()
            val desktopMode = if (connectionModeProvider() == AndroidConnectionMode.Proxy ||
                (DesktopMode.current() == DesktopMode.LinuxTun && location.engine == EngineType.Zapret)
            ) {
                if (DesktopMode.current() == DesktopMode.LinuxTun && location.engine == EngineType.Zapret &&
                    connectionModeProvider() != AndroidConnectionMode.Proxy
                ) {
                    addLog("Zapret on Linux uses System Proxy mode to prevent TUN routing loops")
                }
                DesktopMode.SystemProxy
            } else {
                DesktopMode.current()
            }
            activeDesktopMode = desktopMode
            // Proxy mode is a SERVER the OS and other apps point at, and neither WinINET's system
            // proxy nor a browser can answer a SOCKS auth challenge — configured credentials there
            // mean every request is refused at the CONNECT stage ("connects, carries nothing").
            // Android forces no-auth in Proxy mode for exactly this reason; TUN keeps its private
            // credentials (that listener is internal to the tun2socks/front bridge).
            val socksSettings = _socksProxySettings.value.normalized().let {
                if (desktopMode == DesktopMode.SystemProxy) it.copy(username = "", password = "") else withFreeTunPort(it)
            }
            sessionSocks = socksSettings
            if (desktopMode == DesktopMode.SystemProxy &&
                _socksProxySettings.value.normalized().username.isNotBlank()
            ) {
                addLog("Proxy mode: local SOCKS runs without authentication (browsers and the Windows system proxy cannot authenticate)")
            }

            if (desktopMode == DesktopMode.WindowsTun) {
                windowsTunController.ensureAdministratorOrRequestRestart()
            }
            if (desktopMode == DesktopMode.LinuxTun) {
                // BEFORE the interface probe and the cores: a leftover TUN would capture both.
                linuxTunController.clearStale(DesktopNativeAssets.resolveHevSocks5TunnelBinary())
            }
            if (desktopMode != DesktopMode.SystemProxy) {
                // Pin Xray's sockets to the physical adapter BEFORE anything is started — desktop
                // has no VpnService.protect(), and a `direct`-routed dial that follows the routing
                // table lands back in our own TUN and loops (see PhysicalInterface). On Linux the
                // cores run as the user, so the TUN's root-only bypass rule doesn't cover them either.
                // sing-box needs none of this: it has auto_detect_interface.
                val physIndex = org.olcbox.app.vpn.desktop.PhysicalInterface.index()
                // VK-TURN's Xray exit reaches its WireGuard hop over UDP on 127.0.0.1, and Xray
                // hands the controller the bind address for UDP, so a pinned UDP socket would cut it.
                val pinUdp = location.engine != EngineType.VkTurn
                if (physIndex > 0) {
                    org.olcbox.app.vpn.desktop.YpTunCore.bindOutboundInterface(physIndex, pinUdp)
                    addLog("Pinning Xray sockets to network interface #$physIndex (keeps direct traffic out of the TUN)")
                } else {
                    org.olcbox.app.vpn.desktop.YpTunCore.bindOutboundInterface(0, pinUdp)
                    addLog("Could not identify the physical network interface; direct-routed traffic may loop through the TUN")
                }
            } else {
                org.olcbox.app.vpn.desktop.YpTunCore.bindOutboundInterface(0, true)
            }

            // Non-Stealth engines (sing-box/xray/AmneziaWG/Hysteria2/VK-TURN/Chain) run in-process
            // via the yptuncore library — the desktop port of the Android engine stack. Stealth
            // keeps the proven olcrtc subprocess (incl. the privileged Linux TUN path), except multi-room.
            // Multi-room Stealth also goes in-process: the room balancer lives in the yptuncore path.
            val useEngineController =
                (location.engine != EngineType.Stealth || location.usesMultiRoom()) && engineController.isSupported

            // Resolved ONCE per connect: this does DNS lookups and, for VK-TURN, an ASN→CIDR fetch.
            // It used to be computed twice on the Windows-TUN + external-bridge path (in-core TUN
            // exclusions, then again for the bypass routes), paying the whole cost twice.
            val bypassServerIps =
                if (useEngineController && desktopMode != DesktopMode.SystemProxy) {
                    resolveBypassServerIps(location)
                } else {
                    emptyList()
                }

            if (useEngineController) {
                engineLocation = location
                // Windows: let sing-box own the wintun adapter itself (auto_route + auto_detect_interface
                // + native hijack-dns), the Hiddify/sing-box-official architecture — instead of the
                // external xjasonlyu/tun2socks bridge, whose SOCKS-UDP path stalled DNS through this
                // server. sing-box reads wintun directly and excludes its own upstream from the tunnel,
                // so there's no proxy-UDP dependency and no manual bypass route. Per-process split
                // tunneling rides the same in-core TUN for free (only the TUN owner can attribute apps).
                val split = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadSplitTunnel()
                val wantsInCoreTun = desktopMode == DesktopMode.WindowsTun
                // Carve the engines' own upstreams out of the in-core TUN. auto_detect_interface only
                // covers sing-box's OWN dials, so a sibling core in the same process — awgproxy's
                // WireGuard endpoint above all — otherwise sends its UDP straight back into the tunnel
                // it is supposed to provide, and AmneziaWG never comes up in TUN mode.
                val tunExcludeAddresses = if (wantsInCoreTun) bypassServerIps else emptyList()
                if (tunExcludeAddresses.isNotEmpty()) {
                    addLog("Excluding ${tunExcludeAddresses.size} upstream address(es) from the in-core TUN")
                }
                engineController.start(
                    location = location,
                    listenHost = socksSettings.host,
                    listenPort = socksSettings.port,
                    socksUsername = socksSettings.username,
                    socksPassword = socksSettings.password,
                    deviceId = locationsRepository.getDeviceIdentity(),
                    tunViaSingBox = wantsInCoreTun,
                    splitTunnelMode = split.mode,
                    splitTunnelProcesses = when (split.mode) {
                        "proxy_selected" -> split.proxyProcesses.toList()
                        "bypass_selected" -> split.bypassProcesses.toList()
                        else -> emptyList()
                    },
                    tunExcludeAddresses = tunExcludeAddresses,
                )
            } else {
                process = startOlcRtcProcessWithFallback(
                    location = location,
                    socksSettings = socksSettings,
                    ready = ready,
                    startupFailure = startupFailure,
                    logOutput = true,
                    privileged = desktopMode == DesktopMode.LinuxTun
                )

                waitForOlcRtcReady(
                    process = process ?: error("olcRTC process is missing"),
                    ready = ready,
                    startupFailure = startupFailure,
                    socksPort = socksSettings.port,
                    requestGeneration = requestGeneration
                )
            }

            if (requestGeneration != generation) {
                throw CancellationException("Desktop start superseded")
            }

            val activeRouting = org.olcbox.app.vpn.desktop.JvmVpnSettings.loadRouting()
            val bridgeSettings = if (
                activeRouting.blockAds &&
                activeRouting.adBlockLevel == org.olcbox.app.data.model.AdBlockLevel.MaxPlus &&
                !(desktopMode == DesktopMode.WindowsTun && engineController.tunHandledInCore)
            ) {
                adMitmProxy?.stop()
                val proxy = org.olcbox.app.vpn.adblock.AdMitmProxy(
                    upstreamSocksPort = socksSettings.port,
                    caStore = org.olcbox.app.vpn.adblock.AdBlockCaStore(
                        org.olcbox.app.desktop.DesktopPaths.appDataDir().resolve("adblock_ca").toFile()
                    ),
                    upstreamUsername = socksSettings.username,
                    upstreamPassword = socksSettings.password,
                    log = { msg -> addLog(msg) },
                )
                val mitmPort = proxy.start()
                adMitmProxy = proxy
                socksSettings.copy(port = mitmPort, username = "", password = "")
            } else {
                adMitmProxy?.stop()
                adMitmProxy = null
                socksSettings
            }

            when (desktopMode) {
                DesktopMode.LinuxTun -> startLinuxTun(
                    socksPort = bridgeSettings.port,
                    requestGeneration = requestGeneration,
                    bypassServerIps = bypassServerIps,
                    socksUsername = bridgeSettings.username,
                    socksPassword = bridgeSettings.password,
                    // Same split as Android's hev config: these SOCKS servers have no UDP ASSOCIATE.
                    udpOverTcp = location.engine == EngineType.MasterDns || location.engine == EngineType.OpenFlux
                )
                DesktopMode.WindowsTun -> if (engineController.tunHandledInCore) {
                    // sing-box raised the wintun adapter itself (per-process split tunneling);
                    // no external tun2socks needed.
                    addLog("Windows TUN owned by sing-box (per-process split tunneling active)")
                } else {
                    startWindowsTun(
                        socksPort = bridgeSettings.port,
                        requestGeneration = requestGeneration,
                        bypassServerIps = bypassServerIps,
                        socksUsername = bridgeSettings.username,
                        socksPassword = bridgeSettings.password
                    )
                }
                DesktopMode.SystemProxy -> startSystemProxy(bridgeSettings, requestGeneration)
            }

            setStatus(VpnStatus.Connected)
            autoReconnect = false
            autoReconnectAttempt = 0
            startWatchdog(requestGeneration)
            addLog(
                when (desktopMode) {
                    DesktopMode.LinuxTun -> "Desktop Linux TUN connected"
                    DesktopMode.WindowsTun -> "Desktop Windows TUN connected"
                    DesktopMode.SystemProxy -> "Desktop proxy connected"
                }
            )
        } catch (e: Exception) {
            if (e is CancellationException) {
                addLog("Desktop start cancelled")
            } else {
                addLog("Desktop start failed: ${e.message}")
            }

            when (activeDesktopMode ?: DesktopMode.current()) {
                // The standalone bridge's root wrapper tears itself down (release); whatever is left —
                // olcRTC's hev and routes — is cleaned in ONE pkexec call by stopProcess below.
                DesktopMode.LinuxTun -> {
                    tunProcess?.let { linuxTunController.release(it) }
                    tunProcess = null
                }
                DesktopMode.WindowsTun -> {
                    runCatching {
                        windowsTunController.stop(tunProcess)
                    }.onFailure {
                        addLog("Windows TUN cleanup failed: ${it.message}")
                    }
                    tunProcess = null
                }
                DesktopMode.SystemProxy -> {
                    runBounded("Proxy restore") { proxyController.restore() }
                    httpProxyBridge?.stop()
                    httpProxyBridge = null
                }
            }

            pacServer.stop()
        adMitmProxy?.stop()
        adMitmProxy = null
            runBounded("Engine stop") { engineController.stopAll() }
            runCatching { org.olcbox.app.vpn.desktop.YpTunCore.bindOutboundInterface(0) }
            engineLocation = null
            stopProcess(process, privileged = (activeDesktopMode ?: DesktopMode.current()) == DesktopMode.LinuxTun)
            process = null
            deleteOlcRtcConfig()

            if (e !is CancellationException && requestGeneration == generation) {
                if (autoReconnect) {
                    scheduleAutoReconnect(requestGeneration, e.message)
                } else {
                    setStatus(VpnStatus.Error(e.message ?: "Desktop start failed"))
                }
            }
        }
    }

    /** Retry a failed watchdog reconnect after 2s, 4s, 8s… capped at 30s, until it works or the user stops. */
    private fun scheduleAutoReconnect(gen: Long, reason: String?) {
        val delayMs = (AUTO_RECONNECT_BASE_MS shl autoReconnectAttempt.coerceAtMost(4))
            .coerceAtMost(AUTO_RECONNECT_MAX_MS)
        autoReconnectAttempt++
        setStatus(VpnStatus.Reconnecting)
        addLog("Reconnect failed (${reason ?: "unknown"}); retrying in ${delayMs / 1_000}s")
        scope.launch {
            delay(delayMs)
            // A manual stop/start bumps [generation] and wins.
            if (gen == generation && autoReconnect) beginStart(auto = true)
        }
    }

    /**
     * TUN mode's SOCKS listener is internal to the TUN bridge, so a port another program holds (v2rayN
     * and Happ both default to 10808, our Linux default) must not fail the connect with "port is still
     * in use": move the whole block the cores derive their helper ports from. Proxy mode keeps the
     * configured port — the user points apps at it by hand.
     */
    private suspend fun withFreeTunPort(settings: DesktopSocksProxySettings): DesktopSocksProxySettings =
        withContext(Dispatchers.IO) {
            fun blockFree(base: Int) = base + PORT_BLOCK <= DesktopSocksProxySettings.MAX_PORT &&
                (0 until PORT_BLOCK).none { canConnectToSocks(base + it) }
            if (blockFree(settings.port)) return@withContext settings
            val base = generateSequence(TUN_FALLBACK_PORT) { it + PORT_BLOCK }.take(64).firstOrNull(::blockFree)
                ?: return@withContext settings
            addLog("Local port ${settings.port} is taken by another program — this session uses $base")
            settings.copy(port = base)
        }

    /**
     * Offers to close another VPN client before we start. Returns once the user has answered (or
     * after [CONFLICT_DECISION_TIMEOUT_MS], which just carries on — a prompt must never be able to
     * wedge the connect).
     *
     * Whatever the user leaves running is remembered for the session, so this asks once, not on
     * every reconnect.
     */
    private suspend fun resolveConflictingVpnClients() {
        val running = withContext(Dispatchers.IO) {
            runCatching { ConflictingVpnDetector.detect() }.getOrDefault(emptyList())
        }.filter { it.displayName !in ignoredVpnConflicts }
        if (running.isEmpty()) return

        val names = running.map { it.displayName }
        addLog("Another VPN client is running: ${names.joinToString()}")
        val decision = CompletableDeferred<Boolean>()
        val prompt = VpnConflictPrompt(names, decision)
        _vpnConflict.value = prompt
        val close = try {
            kotlinx.coroutines.withTimeoutOrNull(CONFLICT_DECISION_TIMEOUT_MS) { decision.await() } ?: false
        } finally {
            if (_vpnConflict.value === prompt) _vpnConflict.value = null
        }

        if (!close) {
            ignoredVpnConflicts += names
            addLog("Continuing with ${names.joinToString()} still running")
            return
        }
        val (closed, survived) = withContext(Dispatchers.IO) {
            runCatching { ConflictingVpnDetector.terminate(running) }
                .getOrDefault(emptyList<String>() to names)
        }
        if (closed.isNotEmpty()) addLog("Closed ${closed.joinToString()}")
        if (survived.isNotEmpty()) {
            // Almost always a Windows service running as SYSTEM: an unelevated YPtun cannot end it.
            ignoredVpnConflicts += survived
            addLog("Could not close ${survived.joinToString()} — stop it manually if this connection fails")
        }
    }

    /**
     * For olcRTC (subprocess), hev was already launched inside the SAME combined pkexec call that
     * started olcRTC (see startOlcRtcProcess/writeLinuxTunLaunchScript), so we only await readiness.
     * For non-olcRTC engines (sing-box, xray, amneziawg, etc.), the core runs in-process via yptuncore,
     * so hev-socks5-tunnel must be started here as a standalone privileged process. Either way the
     * stop is ONE privileged call in stopProcess — a second one here would mean a second password.
     */
    private suspend fun startLinuxTun(
        socksPort: Int,
        requestGeneration: Long,
        bypassServerIps: List<String>,
        socksUsername: String,
        socksPassword: String,
        udpOverTcp: Boolean
    ) {
        if (process == null) {
            val started = linuxTunController.start(
                hevBinary = DesktopNativeAssets.resolveHevSocks5TunnelBinary(),
                socksPort = socksPort,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                bypassPrefixes = bypassServerIps,
                udpOverTcp = udpOverTcp
            )
            tunProcess = started
            // hev logs to stderr; left unread, the pipe fills and hev blocks mid-session.
            startTunLogReader(started)
        } else {
            // olcRTC subprocess: hev was already started by the combined wrapper script
            linuxTunController.awaitReady()
        }

        if (requestGeneration != generation) {
            throw CancellationException("Desktop start superseded")
        }
    }

    private suspend fun startWindowsTun(
        socksPort: Int,
        requestGeneration: Long,
        bypassServerIps: List<String> = emptyList(),
        socksUsername: String = "",
        socksPassword: String = ""
    ) {
        val tun2SocksBinary = DesktopNativeAssets.resolveWindowsTun2SocksBinary()
        tunProcess = windowsTunController.start(
            tun2SocksBinary, socksPort, bypassServerIps, socksUsername, socksPassword
        )

        if (requestGeneration != generation) {
            throw CancellationException("Desktop start superseded")
        }

        startTunLogReader(tunProcess ?: error("tun2socks process is missing"))
    }

    private suspend fun startSystemProxy(
        socksSettings: DesktopSocksProxySettings,
        requestGeneration: Long
    ) {
        // The system HTTP proxy must NOT be pointed at the core's local port: only sing-box answers
        // HTTP there (its "mixed" inbound). xray-core — which every routing profile, raw
        // subscription config and xhttp cascade forces — plus olcRTC and MasterDNS all publish a
        // SOCKS-only listener, so WinINET's absolute-form GET was never understood and the browser
        // silently went direct. Our own HTTP bridge in front of the SOCKS gives one stable HTTP port
        // that behaves identically on every engine.
        val bridgePort = DesktopHttpProxyBridge.httpPortFor(socksSettings.port)
        val bridge = DesktopHttpProxyBridge(
            listenHost = socksSettings.host,
            listenPort = bridgePort,
            socksHost = socksSettings.host,
            socksPort = socksSettings.port,
            socksUsername = socksSettings.username,
            socksPassword = socksSettings.password,
            log = ::addLog,
        )
        httpProxyBridge?.stop()
        httpProxyBridge = bridge
        val bridgeUp = bridge.start()
        if (!bridgeUp) {
            httpProxyBridge = null
            throw IllegalStateException("HTTP proxy port $bridgePort is already in use")
        }
        addLog("Proxy mode: SOCKS5 ${socksSettings.host}:${socksSettings.port} · HTTP ${socksSettings.host}:$bridgePort")

        // PAC is only used by macOS; Windows gets the fixed HTTP proxy, which WinINET honours
        // reliably (PAC + SOCKS5 is flaky there). Started ONLY there: it binds the fixed port 10809 —
        // v2rayN's/Happ's HTTP port — so elsewhere it did nothing but fail the whole connect with
        // "Address already in use: bind" whenever one of those was running.
        if (!setSystemProxyProvider()) {
            // «Не перехватывать системный прокси»: listeners only, OS settings stay untouched.
            addLog("Proxy mode: system proxy left untouched — point apps at the addresses above by hand")
        } else {
            if (DesktopPaths.os == DesktopOs.MacOS) {
                pacServer.start(
                    socksHost = socksSettings.host,
                    socksPort = socksSettings.port,
                    socksUsername = socksSettings.username,
                    socksPassword = socksSettings.password
                )
            }
            proxyController.enable(
                httpProxyHostPort = "${socksSettings.host}:$bridgePort",
                pacUrl = pacServer.url
            )
        }

        if (requestGeneration != generation) {
            throw CancellationException("Desktop start superseded")
        }

        // Say out loud whether traffic actually leaves through the proxy. Proxy mode has no tunnel
        // to watch, so without this the only evidence was the user's browser — which is how the
        // SOCKS-only listener above went unnoticed for so long.
        scope.launch { reportProxyExitIp(socksSettings, bridgePort) }
    }

    /** One real request through the HTTP bridge; logs the exit IP, or why it failed. */
    private suspend fun reportProxyExitIp(socksSettings: DesktopSocksProxySettings, bridgePort: Int) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(socksSettings.host, bridgePort), 5_000)
                    socket.soTimeout = 15_000
                    socket.getOutputStream().write(
                        ("GET http://api.ipify.org/ HTTP/1.1\r\nHost: api.ipify.org\r\n" +
                            "User-Agent: YPtun\r\nConnection: close\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII)
                    )
                    socket.getOutputStream().flush()
                    val response = socket.getInputStream().readBytes().toString(StandardCharsets.US_ASCII)
                    response.substringAfter("\r\n\r\n", "").trim()
                }
            }
        }
        val ip = result.getOrNull()
        if (!ip.isNullOrBlank() && ip.length <= 45) {
            addLog("Proxy self-check: traffic OK — exit IP $ip")
        } else {
            addLog("Proxy self-check: NO traffic through the HTTP proxy (${result.exceptionOrNull()?.message ?: "empty response"})")
        }
    }

    private enum class DesktopMode {
        LinuxTun,
        WindowsTun,
        SystemProxy;

        companion object {
            fun current(): DesktopMode {
                return when (DesktopPaths.os) {
                    DesktopOs.Linux -> LinuxTun
                    DesktopOs.Windows -> WindowsTun
                    DesktopOs.MacOS,
                    DesktopOs.Other -> SystemProxy
                }
            }
        }
    }

    private fun startOlcRtcProcessWithFallback(
        location: LocationConfig,
        socksSettings: DesktopSocksProxySettings,
        ready: CompletableDeferred<Unit>,
        startupFailure: CompletableDeferred<String>,
        logOutput: Boolean,
        privileged: Boolean
    ): Process {
        val binaries = DesktopNativeAssets.resolveOlcRtcBinaryCandidates()
        var lastException: Exception? = null

        for (binary in binaries) {
            try {
                return startOlcRtcProcess(
                    binary = binary,
                    location = location,
                    socksSettings = socksSettings,
                    ready = ready,
                    startupFailure = startupFailure,
                    logOutput = logOutput,
                    privileged = privileged
                )
            } catch (e: Exception) {
                lastException = e

                if (binary == binaries.last()) break

                addLog("olcRTC start failed for ${binary.fileName}: ${e.message}. Retrying with fallback binary.")
            }
        }

        throw lastException ?: error("olcRTC binary failed to start")
    }

    /**
     * Runs a blocking teardown step off the caller with a deadline. Stopping a native core or
     * restoring the WinINET proxy can hang (a core draining connections, a window not answering the
     * settings broadcast); the caller holds [mutex], so one hung step used to freeze every later
     * connect/disconnect — the UI sat in "Stopping" and server picks did nothing. The step keeps
     * running in the background if it never returns; we just stop waiting for it.
     */
    private suspend fun runBounded(label: String, block: suspend () -> Unit) {
        val step = scope.async {
            runCatching { block() }.onFailure { addLog("$label failed: ${it.message}") }
        }
        if (withTimeoutOrNull(STOP_STEP_TIMEOUT_MS) { step.await() } == null) {
            addLog("$label did not finish in ${STOP_STEP_TIMEOUT_MS / 1_000}s — continuing without it")
        }
    }

    private suspend fun stopDesktopMode(finalStatus: Boolean) {
        if (_status.value is VpnStatus.Disconnected && process == null && tunProcess == null && httpProxyBridge == null && adMitmProxy == null && engineLocation == null) {
            return
        }

        setStatus(VpnStatus.Stopping)

        val stoppingDesktopMode = activeDesktopMode ?: DesktopMode.current()
        when (stoppingDesktopMode) {
            // See the failure path in startDesktopMode: release first, stopProcess cleans the rest.
            DesktopMode.LinuxTun -> {
                tunProcess?.let { linuxTunController.release(it) }
                tunProcess = null
            }
            DesktopMode.WindowsTun -> {
                runCatching {
                    windowsTunController.stop(tunProcess)
                }.onFailure {
                    addLog("Windows TUN stop failed: ${it.message}")
                }
                tunProcess = null
            }
            DesktopMode.SystemProxy -> {
                runBounded("Proxy restore") { proxyController.restore() }
                httpProxyBridge?.stop()
                httpProxyBridge = null
            }
        }

        pacServer.stop()
        adMitmProxy?.stop()
        adMitmProxy = null

        // Stop the in-process engines (no-op when the olcrtc subprocess path was used).
        runBounded("Engine stop") { engineController.stopAll() }
        // Release the interface pin so the next session (or a ping probe) re-resolves it — the
        // adapter index changes with the network the machine is on.
        runCatching { org.olcbox.app.vpn.desktop.YpTunCore.bindOutboundInterface(0) }
        engineLocation = null
        sessionSocks = null

        stopProcess(process, privileged = stoppingDesktopMode == DesktopMode.LinuxTun)
        process = null
        deleteOlcRtcConfig()

        logJob?.cancel()
        logJob = null

        tunLogJob?.cancel()
        tunLogJob = null

        watchdogJob?.cancel()
        watchdogJob = null

        if (finalStatus) {
            setStatus(VpnStatus.Disconnected)
            addLog(
                when (DesktopPaths.os) {
                    DesktopOs.Linux -> "Desktop Linux TUN stopped"
                    DesktopOs.Windows -> "Desktop Windows TUN stopped"
                    DesktopOs.MacOS,
                    DesktopOs.Other -> "Desktop proxy stopped"
                }
            )
        }
    }

    private fun startOlcRtcProcess(
        binary: Path,
        location: LocationConfig,
        socksSettings: DesktopSocksProxySettings,
        ready: CompletableDeferred<Unit>,
        startupFailure: CompletableDeferred<String>,
        logOutput: Boolean,
        privileged: Boolean
    ): Process {
        val config = location.normalized()
        val provider = OlcRtcCommand.desktopProviderArg(config.bypassProvider)
        val dataDir = DesktopNativeAssets.resolveOlcRtcDataDir()
        val olcRtcCommand = OlcRtcCommand(
            binary = binary,
            location = config,
            socksHost = socksSettings.host,
            socksPort = socksSettings.port,
            socksUser = socksSettings.username,
            socksPass = socksSettings.password,
            dataDir = dataDir
        )
        val configPath = writeOlcRtcClientConfig(olcRtcCommand)
        val olcRtcCommandArgs = olcRtcCommand.args(configPath)

        addLog("Starting olcRTC provider=$provider, transport=${config.transport}, room=${config.id}, port=${socksSettings.port}")

        // Linux TUN mode needs hev-socks5-tunnel running as root too (to bypass its own TUN route) —
        // launched together under this SAME pkexec authorization instead of its own separate one (see
        // writeLinuxTunLaunchScript). hev's own output rides the same pipe, tagged, and gets split back
        // out in the reader loop below — there's no separate Process handle for it to read from, since
        // the wrapper script (not this JVM) is what actually spawns it.
        val command = if (privileged) {
            addLog("Linux TUN mode starts olcRTC and hev-socks5-tunnel together under one elevated authorization")
            val hevCommand = linuxTunController.prepareHevLaunch(
                hevBinary = DesktopNativeAssets.resolveHevSocks5TunnelBinary(),
                socksPort = socksSettings.port,
                socksUsername = socksSettings.username,
                socksPassword = socksSettings.password
            )
            LinuxPrivilege.command(listOf("sh", writeLinuxTunLaunchScript(hevCommand, olcRtcCommandArgs).toString()))
        } else {
            olcRtcCommandArgs
        }

        val processBuilder = ProcessBuilder(command).redirectErrorStream(true)

        processBuilder.environment()["NO_PROXY"] = "127.0.0.1,localhost"
        processBuilder.environment()["no_proxy"] = "127.0.0.1,localhost"

        val startedProcess = try {
            processBuilder.start()
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(configPath) }
            if (olcRtcConfigPath == configPath) {
                olcRtcConfigPath = null
            }
            throw e
        }

        val readerJob = scope.launch {
            try {
                startedProcess.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (!isActive) return@forEach

                        // hev-socks5-tunnel's tagged lines (see writeLinuxTunLaunchScript) — a
                        // different process, so none of olcRTC's own readiness/fatal-line checks
                        // below apply to them.
                        if (line.startsWith(HEV_LOG_PREFIX)) {
                            if (logOutput) addLog("tun: ${line.removePrefix(HEV_LOG_PREFIX)}")
                            return@forEach
                        }

                        if (logOutput) {
                            addLog("rtc: $line")
                        }

                        if (line.contains("SOCKS5 server listening", ignoreCase = true)) {
                            ready.complete(Unit)
                        }

                        if (isFatalOlcRtcStartupLine(line)) {
                            startupFailure.complete(line)
                        }
                    }
                }
            } catch (e: IOException) {
                // stopProcess()'s target.destroy()/destroyForcibly() closes this stream to unblock a
                // readLine() parked waiting for more output — a plain synchronous blocking call, the
                // only way to interrupt it. Expected on every normal disconnect, not a failure — but
                // matched on the exact message so any OTHER IOException (a genuine read failure) still
                // surfaces instead of being silently swallowed here too.
                if (e.message != "Stream closed") throw e
            }
        }

        if (logOutput) {
            logJob?.cancel()
            logJob = readerJob
        }

        return startedProcess
    }

    /**
     * Backgrounds hev, tags its output, then execs into olcRTC — same pid throughout (pkexec itself
     * already execs rather than forking; this just adds one more hop), so every existing PID-based
     * lifecycle assumption downstream (isAlive/waitFor/pid() in stopProcess) keeps working unchanged.
     * hev double-forks and detaches on its own regardless of what happens to this wrapper afterward,
     * so it survives the exec with no `disown`/`nohup` needed.
     */
    private fun writeLinuxTunLaunchScript(hevCommand: List<String>, olcRtcCommand: List<String>): Path {
        val runtimeDir = DesktopPaths.appDataDir().resolve("runtime")
        Files.createDirectories(runtimeDir)
        val script = runtimeDir.resolve("linux-tun-launch.sh")
        Files.writeString(
            script,
            buildString {
                appendLine("#!/bin/sh")
                append(shellQuotedCommand(hevCommand))
                appendLine(" 2>&1 | sed -u 's/^/$HEV_LOG_PREFIX/' &")
                append("exec ")
                appendLine(shellQuotedCommand(olcRtcCommand))
            }
        )
        script.toFile().setExecutable(true, true)
        return script
    }

    /** POSIX single-quoted: the only escape inside is closing the quote, inserting a literal ', reopening. */
    private fun shellQuotedCommand(command: List<String>): String =
        command.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }

    private fun writeOlcRtcClientConfig(command: OlcRtcCommand): Path {
        val runtimeDir = DesktopPaths.appDataDir().resolve("runtime")
        Files.createDirectories(runtimeDir)
        val path = Files.createTempFile(runtimeDir, "olcrtc-client-", ".yaml")
        Files.writeString(path, command.yaml(), StandardCharsets.UTF_8)
        deleteOlcRtcConfig()
        olcRtcConfigPath = path
        return path
    }

    private fun deleteOlcRtcConfig() {
        olcRtcConfigPath?.let { path ->
            runCatching { Files.deleteIfExists(path) }
        }
        olcRtcConfigPath = null
    }

    private fun startTunLogReader(target: Process) {
        tunLogJob?.cancel()

        tunLogJob = scope.launch {
            target.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (!isActive) return@forEach

                    addLog("tun: $line")
                }
            }
        }
    }

    private suspend fun waitForOlcRtcReady(
        process: Process,
        ready: CompletableDeferred<Unit>,
        startupFailure: CompletableDeferred<String>,
        socksPort: Int,
        requestGeneration: Long? = null
    ) {
        val deadline = System.currentTimeMillis() + OLC_READY_TIMEOUT_MS

        while (System.currentTimeMillis() < deadline) {
            if (requestGeneration != null && requestGeneration != generation) {
                throw CancellationException("Desktop start superseded")
            }

            if (startupFailure.isCompleted) {
                error("olcRTC failed before desktop proxy was enabled: ${startupFailure.await()}")
            }

            if (ready.isCompleted || canConnectToSocks(socksPort)) {
                waitForOlcRtcStartupStability(process, startupFailure, requestGeneration)
                return
            }

            if (!process.isAlive) {
                error("olcRTC exited before SOCKS5 was ready")
            }

            delay(READY_POLL_INTERVAL_MS)
        }

        error("olcRTC start timed out")
    }

    private suspend fun waitForOlcRtcStartupStability(
        process: Process,
        startupFailure: CompletableDeferred<String>,
        requestGeneration: Long?
    ) {
        val deadline = System.currentTimeMillis() + OLC_STARTUP_STABILITY_MS
        while (System.currentTimeMillis() < deadline) {
            if (requestGeneration != null && requestGeneration != generation) {
                throw CancellationException("Desktop start superseded")
            }

            if (startupFailure.isCompleted) {
                error("olcRTC failed before desktop proxy was enabled: ${startupFailure.await()}")
            }

            if (!process.isAlive) {
                error("olcRTC exited before desktop proxy was enabled")
            }

            delay(READY_POLL_INTERVAL_MS)
        }
    }

    private fun canConnectToSocks(port: Int): Boolean {
        return runCatching {
            Socket().use { socket ->
                socket.connect(
                    InetSocketAddress(PacServer.LOCAL_SOCKS_HOST, port),
                    TCP_CONNECT_TIMEOUT_MS.toInt()
                )
            }
        }.isSuccess
    }

    private suspend fun stopProcess(target: Process?, privileged: Boolean = false) {
        if (target != null && target.isAlive) {
            target.toHandle().descendants().forEach {
                it.destroy()
            }

            target.destroy()

            if (!target.waitFor(PROCESS_STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                target.toHandle().descendants().forEach {
                    it.destroyForcibly()
                }

                target.destroyForcibly()
                target.waitFor(PROCESS_KILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }

        // A pkexec-elevated olcRTC now runs as root, and this JVM does not: destroy()/destroyForcibly()
        // above call kill() as our own uid, which cannot signal a process owned by a different, more
        // privileged one - even one we originally spawned. Confirmed live (2026-08-29): a plain `kill`
        // on such a pid fails with EPERM, and the process survives every disconnect untouched, then goes
        // on to fool the NEXT connect's canConnectToSocks() readiness check into firing early. Escalate.
        //
        // hev-socks5-tunnel needs the exact same treatment (see LinuxTunController.privilegedCleanupCommands)
        // — it double-forks at its own startup, so by now there is no Process handle for it here either,
        // privileged or not. Both are ALWAYS true on a Linux TUN disconnect, not rare fallbacks, so this
        // whole block bundles olcRTC's kill AND hev/route cleanup into ONE pkexec-authorized script
        // instead of prompting for authorization once per process.
        if (privileged) {
            withContext(Dispatchers.IO) {
                val pid = target?.takeIf { it.isAlive }?.pid()
                val script = buildString {
                    if (pid != null) appendLine(killWithEscalationScript(pid))
                    linuxTunController.privilegedCleanupCommands().forEach { appendLine(it) }
                }
                // Nothing ever ran as root (e.g. the password prompt was dismissed): don't ask again.
                if (script.isBlank()) return@withContext
                val runtimeDir = DesktopPaths.appDataDir().resolve("runtime")
                Files.createDirectories(runtimeDir)
                val scriptFile = Files.createTempFile(runtimeDir, "linux-tun-stop-", ".sh")
                runCatching {
                    Files.writeString(scriptFile, script)
                    ProcessBuilder(LinuxPrivilege.command(listOf("sh", scriptFile.toString())))
                        .redirectErrorStream(true)
                        .start()
                        .waitFor(PROCESS_STOP_TIMEOUT_MS * 2, TimeUnit.MILLISECONDS)
                    if (pid != null && target.isAlive) {
                        addLog("Failed to stop the elevated olcRTC process (pid $pid)")
                    }
                }.onFailure {
                    addLog("Failed to stop the elevated Linux TUN processes: ${it.message}")
                }
                runCatching { Files.deleteIfExists(scriptFile) }
            }
            linuxTunController.onStopped()
        }
    }

    /**
     * Waits up to [PROCESS_STOP_TIMEOUT_MS] (polling — `kill -0` checks whether the pid still exists
     * without signaling it, the standard portable way) for a SIGTERM to take effect, escalating to
     * SIGKILL if it doesn't. Runs entirely inside the privileged script so ONE pkexec call covers the
     * whole escalation, instead of a second authorization prompt only for the SIGKILL step.
     */
    private fun killWithEscalationScript(pid: Long): String {
        val pollIterations = PROCESS_STOP_TIMEOUT_MS / 100
        return """
            kill -TERM $pid 2>/dev/null || true
            i=0
            while kill -0 $pid 2>/dev/null; do
                i=${'$'}((i + 1))
                if [ ${'$'}i -ge $pollIterations ]; then kill -KILL $pid 2>/dev/null || true; break; fi
                sleep 0.1
            done
        """.trimIndent()
    }

    /**
     * The current public IPv4 as the internet sees this PC, asked directly from plain-text IP echo
     * services (no scraping a web page). Works connected (the request rides the tunnel — TUN
     * captures it, proxy mode dials the local SOCKS) and disconnected (the real ISP IP). The first
     * service that answers with a public IPv4 wins. Returns null when none do.
     */
    suspend fun checkExitIp(): String? = withContext(Dispatchers.IO) {
        // Only proxy mode needs an explicit SOCKS dial; TUN/disconnected use the default route.
        val proxy = if (isConnected.value && connectionModeProvider() == AndroidConnectionMode.Proxy) {
            val s = liveSocks()
            java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress(s.host, s.port))
        } else null

        fun fetch(spec: String): String? = runCatching {
            val url = java.net.URL(spec)
            val conn = if (proxy != null) url.openConnection(proxy) else url.openConnection()
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (YPtun)")
            conn.getInputStream().bufferedReader().use { it.readText() }
        }.getOrNull()

        IP_ECHO_URLS.firstNotNullOfOrNull { spec -> fetch(spec)?.trim()?.takeIf { isPublicIpv4(it) } }
    }

    private val IP_ECHO_URLS = listOf(
        "https://api.ipify.org",
        "https://ipv4.icanhazip.com",
        "https://ifconfig.me/ip",
        "https://ipinfo.io/ip",
    )

    private fun isPublicIpv4(ip: String): Boolean {
        val o = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (o.size != 4 || o.any { it !in 0..255 }) return false
        return when {
            o[0] == 10 -> false
            o[0] == 127 -> false
            o[0] == 0 -> false
            o[0] == 169 && o[1] == 254 -> false
            o[0] == 172 && o[1] in 16..31 -> false
            o[0] == 192 && o[1] == 168 -> false
            o[0] == 100 && o[1] in 64..127 -> false
            else -> true
        }
    }

    /**
     * Samples the tunnel adapter's byte counters and publishes a down/up rate, the desktop twin of
     * OlcboxVpnService.startSpeedUpdater(). Only runs while connected AND the user asked for the Home
     * speed line; re-reads [speedSamplingProvider] every tick so toggling it mid-session takes effect.
     * Proxy mode has no TUN, so [DesktopTrafficStats] returns null there and the rate stays zero.
     */
    private fun startSpeedUpdater() {
        speedJob?.cancel()
        speedJob = scope.launch {
            var previous: DesktopTrafficStats.Counters? = null
            while (isActive && _isConnected.value) {
                if (!speedSamplingProvider()) {
                    previous = null
                    if (_speed.value != ZERO_SPEED) _speed.value = ZERO_SPEED
                    delay(SPEED_INTERVAL_MS)
                    continue
                }
                val current = DesktopTrafficStats.readTunnelCounters()
                val last = previous
                if (current != null && last != null) {
                    val seconds = SPEED_INTERVAL_MS / 1000.0
                    // Counters reset when the adapter is recreated across a reconnect; a negative delta
                    // is that, not a rate, so floor it at zero rather than reporting garbage.
                    val down = ((current.rxBytes - last.rxBytes).coerceAtLeast(0L) / seconds).toLong()
                    val up = ((current.txBytes - last.txBytes).coerceAtLeast(0L) / seconds).toLong()
                    _speed.value = SpeedSample(downBytesPerSec = down, upBytesPerSec = up)
                }
                previous = current
                delay(SPEED_INTERVAL_MS)
            }
            _speed.value = ZERO_SPEED
        }
    }

    private fun setStatus(status: VpnStatus) {
        _status.value = status
        val connected = status is VpnStatus.Connected
        _isConnected.value = connected
        org.olcbox.app.vpn.desktop.JvmGeoAssets.activeProxy = if (connected) activeHttpProxyForAppRequests() else null
        if (connected) {
            if (speedJob?.isActive != true) startSpeedUpdater()
        } else {
            speedJob?.cancel()
            speedJob = null
            _speed.value = ZERO_SPEED
        }
        // Drive the home-screen uptime timer: stamp the real connection start once, clear on any
        // non-connected state. Keep an existing stamp across redundant Connected updates so the timer
        // doesn't reset mid-session.
        _connectedSinceEpochMs.value = when {
            connected && _connectedSinceEpochMs.value == 0L -> System.currentTimeMillis()
            connected -> _connectedSinceEpochMs.value
            else -> 0L
        }
    }

    /**
     * Auto-reconnect watchdog: while connected, polls that the active engine is still alive and, if it
     * died unexpectedly (server dropped, core crashed), restarts the connection. A manual stop bumps
     * [generation] and cancels this job, so it never fights an intentional disconnect.
     */
    private fun startWatchdog(generationAtConnect: Long) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            delay(WATCHDOG_GRACE_MS)
            var netBase = org.olcbox.app.vpn.desktop.PhysicalInterface.fingerprint()
            var netDown = false
            var netPending: String? = null
            var tick = 0
            var probeFails = 0
            while (isActive && generationAtConnect == generation) {
                delay(WATCHDOG_INTERVAL_MS)
                if (generationAtConnect != generation) break
                if (_status.value !is VpnStatus.Connected) continue
                val alive = runCatching { isActiveEngineAlive() }.getOrDefault(true)
                if (!alive) {
                    addLog("Watchdog: tunnel stopped unexpectedly — reconnecting…")
                    beginStart(auto = true) // bumps generation → ends this watchdog; reconnect starts a fresh one
                    break
                }
                // Network switch (Wi-Fi ↔ Ethernet, new IP): the cores' sockets and the pinned
                // interface belong to the old uplink. Offline is only noted; the reconnect fires once
                // the (new or returned) network has been the same for two polls.
                val net = org.olcbox.app.vpn.desktop.PhysicalInterface.fingerprint()
                when {
                    net.isEmpty() -> { netDown = true; netPending = null }
                    net == netBase && !netDown -> netPending = null
                    net != netPending -> netPending = net
                    else -> {
                        addLog("Watchdog: network changed — reconnecting…")
                        netBase = net
                        beginStart(auto = true)
                        break
                    }
                }
                // Server down or rebooting while the core process stays alive (WireGuard, VK-TURN
                // relay, VLESS…): the engine never exits, so nothing above notices. Every other poll,
                // open a real connection through the tunnel and reconnect after several misses in a
                // row. Offline is skipped — the network check above owns that case.
                if (net.isEmpty()) { probeFails = 0; continue }
                if (++tick % 2 == 0) {
                    if (tunnelAlive()) {
                        probeFails = 0
                    } else if (++probeFails >= TUNNEL_PROBE_FAIL_LIMIT) {
                        if (generationAtConnect != generation) break // stopped while probing
                        addLog("Watchdog: no traffic through the tunnel — reconnecting…")
                        beginStart(auto = true)
                        break
                    }
                }
            }
        }
    }

    /** True if a TCP connect to any public probe host succeeds THROUGH the running core's SOCKS. */
    private suspend fun tunnelAlive(): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val socks = liveSocks()
        TUNNEL_HEALTH_HOSTS.any { host ->
            runCatching {
                socks5ConnectRtt(
                    socks.host, socks.port, socks.username, socks.password,
                    host, TUNNEL_PROBE_PORT, TUNNEL_HEALTH_TIMEOUT_MS
                )
            }.getOrNull() != null
        }
    }

    private fun isActiveEngineAlive(): Boolean {
        val loc = engineLocation
        return if (loc != null) engineController.coreRunning(loc.engine)
        else process?.isAlive == true
    }

    /**
     * Appends one line to the in-app journal.
     *
     * This is a HOT path: the chatty cores (vkturn/freeturn, awg, olcrtc, tgwarp) push through
     * YpTunCore's log bus at hundreds of lines per second. The old body was
     * `_logs.update { (it + message).takeLast(MAX_LOG_ENTRIES) }`, which allocated a fresh
     * 5000-element list AND performed a Compose snapshot write PER LINE — the app's dominant source
     * of garbage (heap grew until the JVM's default max, ~1/4 of RAM) and of UI stalls.
     *
     * Now the line lands in a bounded deque in O(1), and the immutable snapshot the UI observes is
     * published at most once per [LOG_FLUSH_INTERVAL_MS]. Same visible content, ~1/1000th the churn.
     */
    private fun addLog(raw: String) {
        // The Go cores' log writers hand over whole lines WITH their "\n" — a blank line after each.
        val message = raw.trimEnd()
        synchronized(logBuffer) {
            if (logBuffer.size >= MAX_LOG_ENTRIES) logBuffer.removeFirst()
            logBuffer.addLast(message)
        }
        appendToLogFile(message)
        scheduleLogFlush()
    }

    /**
     * Mirrors every journal line to `%APPDATA%\YPtun\yptun.log`.
     *
     * The in-app journal is memory-only, so the moment a session ends — a reconnect, a crash, the
     * user quitting before saving — everything the CORES said is gone. That is the whole reason a
     * failing xhttp cascade could only be diagnosed from sing-box's own file: Xray writes into this
     * journal and nowhere else, so its side of the story was never recoverable after the fact.
     * `singbox.log` sits next to this and is rotated the same way.
     */
    private fun appendToLogFile(message: String) = org.olcbox.app.desktop.DesktopFileLog.append(message)

    /** Publishes the buffer to [_logs] on a timer; coalesces a burst of lines into one emission. */
    private fun scheduleLogFlush() {
        if (!logFlushPending.compareAndSet(false, true)) return
        scope.launch {
            delay(LOG_FLUSH_INTERVAL_MS)
            // Cleared BEFORE the snapshot: a line arriving during the copy schedules the next flush
            // instead of being stranded until the following one.
            logFlushPending.set(false)
            _logs.value = synchronized(logBuffer) { logBuffer.toList() }
        }
    }

    /**
     * Lets an independent component (the Telegram-over-WARP proxy, which runs outside the VPN
     * lifecycle) write into the same in-app journal the user exports with "Save logs".
     */
    fun appendLog(message: String) = addLog(message)

    private companion object {
        const val MAX_LOG_ENTRIES = 5_000

        /** How long a connect waits for an answer to the "another VPN is running" prompt. */
        const val CONFLICT_DECISION_TIMEOUT_MS = 60_000L

        /**
         * How long a burst of log lines is coalesced before the UI sees them. Long enough to turn a
         * per-line snapshot write into ~4/s, short enough that the log view still reads as live.
         */
        const val LOG_FLUSH_INTERVAL_MS = 250L

        /** Sampling cadence of the Home speed line (matches Android's SPEED_INTERVAL_MS). */
        const val SPEED_INTERVAL_MS = 2_000L
        val ZERO_SPEED = SpeedSample(0L, 0L)
        const val WATCHDOG_GRACE_MS = 8_000L
        const val WATCHDOG_INTERVAL_MS = 5_000L
        val TUNNEL_HEALTH_HOSTS = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")
        const val TUNNEL_HEALTH_TIMEOUT_MS = 5_000
        const val TUNNEL_PROBE_FAIL_LIMIT = 3
        const val AUTO_RECONNECT_BASE_MS = 2_000L
        const val AUTO_RECONNECT_MAX_MS = 30_000L
        const val OLC_READY_TIMEOUT_MS = 25_000L
        const val OLC_STARTUP_STABILITY_MS = 1_500L
        const val READY_POLL_INTERVAL_MS = 200L
        const val TCP_CONNECT_TIMEOUT_MS = 250L
        const val STOP_STEP_TIMEOUT_MS = 10_000L

        /** The cores derive helper ports up to +6 from the SOCKS port (DesktopEngineController). */
        const val PORT_BLOCK = 8
        const val TUN_FALLBACK_PORT = 27960
        const val PROCESS_STOP_TIMEOUT_MS = 3_000L
        const val PROCESS_KILL_TIMEOUT_MS = 1_000L

        /** Tags hev-socks5-tunnel's lines on the combined Linux TUN pipe — see startOlcRtcProcess. */
        const val HEV_LOG_PREFIX = "[hev] "
        const val DEFAULT_LOCATION_PING_PARALLELISM = 4

        /**
         * VK / Mail.ru autonomous systems, whose prefixes carry the TURN relays VK-TURN rides.
         * AS47541 is VKontakte, AS47764 is Mail.ru / OK (calls.okcdn.ru). See [vkTurnMediaPrefixes].
         */
        val VK_TURN_ASNS = setOf("47541", "47764")

        /** VK/OK control plane the freeturn provider keeps using for anonymous call tokens. */
        val VK_TURN_CONTROL_HOSTS = listOf(
            "login.vk.ru", "api.vk.ru", "id.vk.ru", "vk.ru", "calls.okcdn.ru", "ok.ru",
        )

        /** Yandex (Docs balancers live there) — the OpenFlux Yandex Docs carrier. */
        val OPENFLUX_YANDEX_ASNS = setOf("13238")

        /** MAX control plane the OpenFlux MAX carrier talks to (TURN relays come via [VK_TURN_ASNS]). */
        val OPENFLUX_MAX_HOSTS = listOf("web.max.ru", "ws-api.oneme.ru", "api.oneme.ru")

        /** Ceiling on the VK/OK carve-out so a surprising ASN answer can't install thousands of routes. */
        const val MAX_VK_TURN_BYPASS_PREFIXES = 400

        // Ping probes (same values as AndroidVpnManager).
        // One probe per measurement: the repeats are the «Точность пинга» setting (pingInternal).
        const val TCP_PING_ATTEMPTS = 1
        const val TUNNEL_PROBE_HOST = "1.1.1.1"
        const val TUNNEL_PROBE_PORT = 443
        const val TUNNEL_PING_TIMEOUT_MS = 6_000

        internal fun isFatalOlcRtcStartupLine(line: String): Boolean {
            val text = line.lowercase()
            return "failed to connect link" in text ||
                    "join room failed" in text ||
                    "get room token" in text && "failed" in text ||
                    "transport connect" in text && "failed" in text
        }
    }
}
