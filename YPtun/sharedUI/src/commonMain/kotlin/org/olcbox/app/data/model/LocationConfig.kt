package org.olcbox.app.data.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/**
 * Positioning of the Cloudflare WARP tunnel when chained with a VLESS proxy:
 * - [Client]: Client -> WARP -> VLESS -> Internet (WARP runs on client side before reaching VLESS)
 * - [Server]: Client -> VLESS -> WARP -> Internet (WARP runs at the exit after VLESS)
 */
@Serializable
enum class WarpMode {
    @SerialName("client")
    Client,

    @SerialName("server")
    Server;

    companion object {
        fun fromValue(value: String?): WarpMode = when (value?.trim()?.lowercase()) {
            "server", "egress", "exit" -> Server
            else -> Client
        }
    }
}

/**
 * Which WARP tunnel protocol to use (independent of [WarpMode], i.e. valid on either side):
 * - [Wg]: plain WireGuard, registered the official way (api.cloudflareclient.com). Runs inside the
 *   proxy core (sing-box / xray), no obfuscation.
 * - [Awg]: AmneziaWG with the DPI-evasion packet. Runs in the awgproxy userspace engine (SOCKS5 on
 *   loopback); this is the one that gets through on networks that kill plain WireGuard.
 */
@Serializable
enum class WarpProtocol {
    @SerialName("wg")
    Wg,

    @SerialName("awg")
    Awg;

    companion object {
        fun fromValue(value: String?): WarpProtocol = when (value?.trim()?.lowercase()) {
            "wg", "wireguard" -> Wg
            else -> Awg
        }
    }
}

/**
 * VK-TURN (freeturn) transport parameters for [EngineType.VkTurn]. [uri] is the
 * full freeturn:// share link issued by the panel (carries transport/obf params,
 * the WG config is extracted out of it into ProxyProfile.rawOutbound); [vkLink]
 * is the per-client VK Calls join link the user pastes; [listenPort] is the local
 * port the freeturn client raises and the WG Endpoint dials.
 */
@Serializable
data class VkTurnConfig(
    val uri: String = "",
    @SerialName("vk_link")
    val vkLink: String = "",
    @SerialName("listen_port")
    val listenPort: Int = LocationConfig.DEFAULT_FREETURN_PORT,
    /** Parallel TURN relay streams (freeturn -n); 0 keeps the client default (10). */
    val streams: Int = 0,
    /** Let free-turn-proxy solve VK's proof-of-work captcha without opening a manual dialog. */
    @SerialName("auto_captcha")
    val autoCaptcha: Boolean = true,
    /**
     * Optional proxy share link (vless/vmess/trojan/ss) chained ON TOP of the WG-over-VK tunnel:
     * the proxy server is dialed THROUGH WireGuard (sing-box detour). Blank = plain WG only.
     */
    @SerialName("chain_proxy_link")
    val chainProxyLink: String = "",
    /**
     * What rides the VK tunnel and exits to the internet:
     * - [OUTBOUND_WIREGUARD] / [OUTBOUND_AMNEZIAWG]: a UDP WireGuard(-like) tunnel whose Endpoint is
     *   the local freeturn listener — requires the freeturn payload mode to be `udp` (udprelay).
     * - [OUTBOUND_PROXY]: a TCP proxy (vless/vmess/trojan/ss) whose server is dialled THROUGH the
     *   local freeturn TCP listener — requires the freeturn payload mode to be `tcp` (tcpfwd).
     * The concrete outbound lives in [LocationConfig.proxy] (WG/proxy → rawOutbound, AWG → awgConfig).
     */
    @SerialName("outbound")
    val outbound: String = OUTBOUND_WIREGUARD,
    /** Verbatim exit-proxy share link kept for editing when [outbound] == [OUTBOUND_PROXY]. */
    @SerialName("outbound_proxy_link")
    val outboundProxyLink: String = "",
    /**
     * Which core runs the exit/chain proxy (same choice as the Standard engine). [ProxyCore.Auto]
     * picks Xray for xhttp/splithttp (sing-box can't serve it over VK), otherwise sing-box.
     */
    @SerialName("proxy_core")
    val proxyCore: ProxyCore = ProxyCore.Auto,
    /**
     * Which VK-TURN transport CORE raises the local listener the WG outbound dials:
     * - [CORE_FREETURN]: the free-turn-proxy client (driven by [uri], the freeturn:// link).
     * - [CORE_WDTT]: the WDTT (wg-turn-client) core — chunk-affinity dispatch across VK call-links so a
     *   single WG flow actually aggregates. Driven by [wdttPeer]/[wdttPassword]/[vkLink] (call links =
     *   the VK hashes); the wg= keys still come from [LocationConfig.proxy] (or the server's GETCONF).
     * - [CORE_TURNABLE]: TheAirBlow/Turnable subprocess. [turnableConfig] carries its complete client
     *   URL/JSON (including the VK call id); WireGuard dials the subprocess's local UDP listener.
     */
    @SerialName("core")
    val core: String = CORE_FREETURN,
    /** Turnable client JSON or `turnable://` URL. Used only when [core] == [CORE_TURNABLE]. */
    @SerialName("turnable_config")
    val turnableConfig: String = "",
    /** WDTT server IP (or host) the core dials over VK TURN (the wdtt-server / Peer). Port = [wdttPort]. */
    @SerialName("wdtt_peer")
    val wdttPeer: String = "",
    /** WDTT server port; 0 → [DEFAULT_WDTT_PORT] (56000). Ignored if [wdttPeer] already carries ":port". */
    @SerialName("wdtt_port")
    val wdttPort: Int = 0,
    /** WDTT connection password — the WRAP key is HKDF-derived from it server-side and client-side. */
    @SerialName("wdtt_password")
    val wdttPassword: String = "",
    /** Unused since qWDTT (it always uses its Chrome fingerprint); kept so stored locations load. */
    @SerialName("wdtt_fingerprint")
    val wdttFingerprint: String = "",
    /** WDTT worker count; 0 → core default. Clamped to [9,108] and rounded to a multiple of 9 in-core. */
    @SerialName("wdtt_workers")
    val wdttWorkers: Int = 0,
    /** The qWDTT core's advanced knobs (TURN over TCP, camouflage, DNS for VK). */
    @SerialName("wdtt_plus")
    val wdttPlus: WdttPlusOptions = WdttPlusOptions(),
    /** csqtt server IP (or host) the core dials over VK TURN. Port = [csqttPort]. */
    @SerialName("csqtt_peer")
    val csqttPeer: String = "",
    /** csqtt server port; 0 → [DEFAULT_CSQTT_PORT] (46000). Ignored if [csqttPeer] already carries ":port". */
    @SerialName("csqtt_port")
    val csqttPort: Int = 0,
    /** csqtt connection password — the WRAP key is derived from it on both sides. */
    @SerialName("csqtt_password")
    val csqttPassword: String = "",
    /** csqtt worker count; 0 → 27 per VK hash (capped at 72). The core rounds to a multiple of 9, max 100 (csqtt 2.5.0; was 126). */
    @SerialName("csqtt_workers")
    val csqttWorkers: Int = 0,
    /** The csqtt core's advanced knobs (camouflage, TURN over TCP, fingerprint, VK app ids…). */
    @SerialName("csqtt_options")
    val csqtt: CsqttOptions = CsqttOptions(),
    /**
     * Master switch for multi-server freeturn. When off, only the primary [uri] is used (today's exact
     * single-server behaviour) even if [extraFreeturnUris] is non-empty. When on, the extra servers
     * run alongside the primary and traffic is load-balanced across them.
     */
    @SerialName("freeturn_multi_server")
    val freeturnMultiServer: Boolean = false,
    /**
     * Additional freeturn:// servers (beyond the primary [uri]) to run AT THE SAME TIME for
     * per-connection load-balancing — the servers' bandwidth aggregates. Each link is a full
     * freeturn:// (carries its own peer/obf/embedded wg=). The location's VK call links are PARTITIONED
     * across the servers (so each VPS handles a share, not all of them). Up to 5 extra (6 total). Only
     * honoured for the freeturn core with a WireGuard exit (not WDTT / AmneziaWG / proxy exits).
     */
    @SerialName("extra_freeturn_uris")
    val extraFreeturnUris: List<String> = emptyList(),
    /** Auto-create a VK call when the user is signed into VK and [vkLink] is blank (default true). */
    @SerialName("vk_auto_create_call")
    val vkAutoCreateCall: Boolean = true,
) {
    /**
     * All freeturn servers to front at once: the primary [uri] first, then the valid [extraFreeturnUris]
     * — but ONLY when [freeturnMultiServer] is on. Off ⇒ just the primary, so the single-server path
     * stays byte-identical.
     */
    fun allFreeturnUris(): List<String> {
        val primary = listOf(uri)
        val all = if (freeturnMultiServer) primary + extraFreeturnUris else primary
        return all.map { it.trim() }.filter { it.startsWith("freeturn://", ignoreCase = true) }
    }
    /** True when the WDTT transport core is selected (vs. the default freeturn core). */
    fun usesWdtt(): Boolean = core.equals(CORE_WDTT, ignoreCase = true)

    /** The wdtt-server "host:port": uses [wdttPeer] verbatim if it already has a port, else appends
     *  [wdttPort] (or [DEFAULT_WDTT_PORT]). */
    fun wdttPeerAddr(): String {
        val host = wdttPeer.trim()
        if (host.isEmpty()) return ""
        if (host.substringAfterLast(':', "").toIntOrNull() != null && host.contains(':')) return host
        val port = wdttPort.takeIf { it in 1..65535 } ?: DEFAULT_WDTT_PORT
        return "$host:$port"
    }

    /** Where the core dials: the raw port in Raw mode (same host, `-listen-raw`), else [wdttPeerAddr]. */
    fun wdttDialAddr(): String {
        if (!wdttPlus.rawMode) return wdttPeerAddr()
        val host = wdttPeerAddr().substringBeforeLast(':')
        return if (host.isEmpty()) "" else "$host:${wdttPlus.rawPortOrDefault()}"
    }

    /** True when the csqtt transport core is selected. */
    fun usesCsqtt(): Boolean = core.equals(CORE_CSQTT, ignoreCase = true)

    /** True when the standalone Turnable client subprocess is selected. */
    fun usesTurnable(): Boolean = core.equals(CORE_TURNABLE, ignoreCase = true)

    /** The csqtt server "host:port": [csqttPeer] verbatim if it already has a port, else + [csqttPort]. */
    fun csqttPeerAddr(): String {
        val host = csqttPeer.trim()
        if (host.isEmpty()) return ""
        // "[v6]:port" or "host:port" — an unbracketed IPv6 literal has several colons and no port.
        val hasPort = if (host.startsWith("[")) host.contains("]:")
        else host.count { it == ':' } == 1 && host.substringAfterLast(':').toIntOrNull() != null
        if (hasPort) return host
        val port = csqttPort.takeIf { it in 1..65535 } ?: DEFAULT_CSQTT_PORT
        val bare = host.removePrefix("[").removeSuffix("]")
        return if (bare.contains(':')) "[$bare]:$port" else "$bare:$port"
    }

    fun canAutoCreateVkCall(vkAuthorized: Boolean): Boolean =
        vkAuthorized &&
            vkAutoCreateCall &&
            !usesTurnable() &&
            !usesCsqtt() &&
            !uri.startsWith("freeturn://workspace", ignoreCase = true) &&
            (!usesWdtt() || wdttPlus.authMode.trim().lowercase() in setOf("", "account"))

    fun isComplete(vkAuthorized: Boolean = false): Boolean =
        isStorable() && (
            usesTurnable() ||
                (usesWdtt() && wdttPlus.authMode.trim().lowercase() == "teams") ||
                canAutoCreateVkCall(vkAuthorized) ||
                vkLink.isNotBlank()
            )

    /** UDP payload (WireGuard/AmneziaWG) needs udprelay; TCP proxy needs tcpfwd. */
    fun requiredMode(): String = if (outbound == OUTBOUND_PROXY) "tcp" else "udp"

    /**
     * Resolves [proxyCore]==Auto to a concrete backend for the given exit/chain [profile], honoring
     * the app-wide [globalCore] default. Precedence mirrors [LocationConfig.resolvedCore]: an explicit
     * per-location [proxyCore] wins, then a raw-Xray/xhttp transport forces Xray, then the global
     * default, then sing-box. [globalCore]==Auto keeps the original behaviour.
     */
    fun resolvedProxyCore(profile: ProxyProfile?, globalCore: ProxyCore = ProxyCore.Auto): ProxyCore = when {
        proxyCore != ProxyCore.Auto -> proxyCore
        !profile?.rawXrayConfig.isNullOrBlank() -> ProxyCore.Xray
        profile?.requiresXray() == true -> ProxyCore.Xray
        globalCore != ProxyCore.Auto -> globalCore
        else -> ProxyCore.SingBox
    }

    companion object {
        const val OUTBOUND_WIREGUARD = "wireguard"
        const val OUTBOUND_AMNEZIAWG = "amneziawg"
        const val OUTBOUND_PROXY = "proxy"

        const val CORE_FREETURN = "freeturn"
        const val CORE_WDTT = "wdtt"
        const val CORE_CSQTT = "csqtt"
        const val CORE_TURNABLE = "turnable"
        /** Worker cap of the csqtt client since 2.5.0 (`MAX_WORKERS` in rust-client/main.rs). */
        const val CSQTT_MAX_WORKERS = 100

        /** Default WDTT server port (matches the wdtt-server default). */
        const val DEFAULT_WDTT_PORT = 56000

        /** Default csqtt server port (the auto-install's CSQTT_PEER_PORT). */
        const val DEFAULT_CSQTT_PORT = 46000
    }

    /**
     * True when the transport core's required artefacts + WG transport are present. The per-client
     * [vkLink] is filled in by the user via the location settings after import, so a location is
     * storable (and shown in the list) before [isComplete] is satisfied. For the WDTT core there is no
     * freeturn:// link — the [wdttPeer] (wdtt-server addr) is the gating artefact instead.
     */
    fun isStorable(): Boolean = listenPort in 1..65535 && when {
        usesWdtt() -> wdttPeer.isNotBlank()
        usesCsqtt() -> csqttPeer.isNotBlank()
        usesTurnable() -> turnableConfig.trim().let {
            it.startsWith("turnable://", ignoreCase = true) || (it.startsWith("{") && it.endsWith("}"))
        }
        else -> uri.startsWith("freeturn://")
    }

    /**
     * The qWDTT core options (wdttmobile.Options JSON) for this location — ONE builder for both the
     * Android gomobile binding and the desktop/iOS core. [listen] is the local UDP address WireGuard dials
     * — or, in Raw mode, the local SOCKS5 (TCP) the core serves the tunnel on.
     */
    fun wdttCoreOptionsJson(
        listen: String,
        deviceId: String,
        vkCookies: String = "",
        vkUserAgent: String = "",
        teamsCacheFile: String = "",
    ): String {
        val p = wdttPlus
        return buildJsonObject {
            put("peer", wdttDialAddr())
            put("raw", p.rawMode)
            put("vk_hashes", vkLink)
            put("password", wdttPassword)
            put("listen", listen)
            put("workers", wdttWorkers)
            put("device_id", deviceId)
            put("captcha_mode", "auto")
            put("turn_host", p.turnHost.trim())
            put("turn_port", p.turnPort.trim())
            put("turn_tcp", p.rtNetworkMode)
            put("obfs", p.obfsMode.ifBlank { if (p.obfsVideo) "video" else "audio" })
            put("go_dns", p.goDns.trim())
            put("vk_anon_path", if (p.vkAnonLegacy) "legacy" else "vkcalls")
            val explicitAuth = p.authMode.trim().lowercase()
            val effectiveAuth = when (explicitAuth) {
                "teams", "anonymous", "account" -> explicitAuth
                else -> if (vkCookies.isNotBlank() && (vkAutoCreateCall || vkLink.isNotBlank())) "account" else "teams"
            }
            put("vk_auth_mode", effectiveAuth)
            if (effectiveAuth == "account" && vkCookies.isNotBlank()) {
                put("vk_cookies", vkCookies.trim())
                if (vkUserAgent.isNotBlank()) {
                    put("vk_user_agent", vkUserAgent.trim())
                }
            }
            if (teamsCacheFile.isNotBlank()) {
                put("teams_cache_file", teamsCacheFile.trim())
            }
        }.toString()
    }

    /**
     * Options for the csqtt bridge (csqtt/bridge, `csqtthost OPTS <json>`). [client] is the path of the
     * csqtt Rust client executable, [listen] the local SOCKS5 the bridge serves the tunnel on.
     */
    fun csqttCoreOptionsJson(client: String, listen: String, deviceId: String): String {
        val o = csqtt
        val hashes = vkLink.split('\n', '\r', '\t', ' ', ',', ';').filter { it.isNotBlank() }
        // 27 workers per hash, capped like the csqtt app's own default maximum.
        val workers = csqttWorkers.takeIf { it > 0 }?.coerceAtMost(CSQTT_MAX_WORKERS) ?: (hashes.size.coerceAtLeast(1) * 27).coerceAtMost(72)
        return buildJsonObject {
            put("client", client)
            put("listen", listen)
            put("peer", csqttPeerAddr())
            put("vk_hashes", hashes.joinToString(","))
            put("password", csqttPassword)
            put("workers", workers)
            put("device_id", deviceId)
            put("obfs", if (o.obfsVideo) "video" else "audio")
            put("turn_tcp", o.turnTcp)
            put("fingerprint", o.fingerprint.ifBlank { CsqttOptions.DEFAULT_FINGERPRINT })
            put("client_ids", o.clientIds.trim())
            put("vk_auth_mode", if (o.vkAuthLegacy) "legacy" else "vkcalls")
            put("captcha_mode", "auto")
            put("turn_host", o.turnHost.trim())
            put("turn_port", o.turnPort.trim())
            put("redistribute", o.redistribute)
        }.toString()
    }
}

/**
 * Advanced options of the csqtt VK-TURN core (github.com/amurcanov/csqtt). Defaults are the csqtt
 * Android app's own.
 */
@Serializable
data class CsqttOptions(
    /** RTP camouflage as a video stream (csqtt's default) instead of audio. */
    @SerialName("obfs_video")
    val obfsVideo: Boolean = true,
    /** TURN relay over TCP/TLS instead of UDP — for networks that throttle or cut UDP to VK. */
    @SerialName("turn_tcp")
    val turnTcp: Boolean = false,
    /** TLS fingerprint the VK HTTP client impersonates: chrome / firefox / safari / edge / opera. */
    @SerialName("fingerprint")
    val fingerprint: String = DEFAULT_FINGERPRINT,
    /** VK application ids used to fetch TURN credentials, comma separated. Blank = the core's own. */
    @SerialName("client_ids")
    val clientIds: String = "",
    /** The older anonymous-token path (`legacy`, with captcha) instead of VK Calls. */
    @SerialName("vk_auth_legacy")
    val vkAuthLegacy: Boolean = false,
    /** Allow more workers than 27 per VK hash (the hashes then share the extra load). */
    @SerialName("redistribute")
    val redistribute: Boolean = false,
    /** TURN server IP / port override (blank = the ones VK hands out). */
    @SerialName("turn_host")
    val turnHost: String = "",
    @SerialName("turn_port")
    val turnPort: String = "",
) {
    companion object {
        const val DEFAULT_FINGERPRINT = "firefox"
        val FINGERPRINTS = listOf("firefox", "chrome", "safari", "edge", "opera")
    }
}

/**
 * Advanced options of the qWDTT VK-TURN core (github.com/SpaceNeuroX/proxy-turn-vk-android). The name is
 * left over from the WDTT Plus core it replaced, so stored locations keep loading (its old fields are
 * simply ignored). Defaults reproduce qWDTT's own defaults.
 */
@Serializable
data class WdttPlusOptions(
    /**
     * TURN relay over TCP instead of UDP — for networks that throttle or cut UDP to VK (Rostelecom and
     * the like). Same stored key as WDTT Plus's «Сеть РТ», which served the same purpose.
     */
    @SerialName("rt_network_mode")
    val rtNetworkMode: Boolean = false,
    /** RTP camouflage as a video stream instead of audio. */
    @SerialName("obfs_video")
    val obfsVideo: Boolean = false,
    @SerialName("obfs_mode")
    val obfsMode: String = "",
    /** Auth mode for qWDTT: "" (auto: VK Teams unless logged into VK), "teams", "account", "anonymous". */
    @SerialName("auth_mode")
    val authMode: String = "",
    /** DNS the core resolves VK with: yandex/cloudflare/google, doh-*, custom:IP, doh:URL. Blank = yandex. */
    @SerialName("go_dns")
    val goDns: String = "",
    /** The older anonymous TURN credential path (`legacy`) instead of VK Calls. */
    @SerialName("vk_anon_legacy")
    val vkAnonLegacy: Boolean = false,
    /** TURN server IP / port override (blank = the ones VK hands out). */
    @SerialName("turn_host")
    val turnHost: String = "",
    @SerialName("turn_port")
    val turnPort: String = "",
    /**
     * qWDTT 1.4 «Raw»: raw IP packets without WireGuard — faster, but the server must run `-listen-raw`
     * (the auto-install enables it on [rawPort]). Off = the WireGuard mode, compatible with every server.
     */
    @SerialName("raw_mode")
    val rawMode: Boolean = false,
    /** The server's raw port; 0 → [DEFAULT_RAW_PORT] (qWDTT's own default). */
    @SerialName("raw_port")
    val rawPort: Int = 0,
) {
    fun rawPortOrDefault(): Int = rawPort.takeIf { it in 1..65535 } ?: DEFAULT_RAW_PORT

    companion object {
        const val DEFAULT_RAW_PORT = 56003
    }
}

/**
 * Advanced per-location options for the sing-box / Xray proxy core (shown in the editor only when a
 * specific core is chosen, not Auto). Mux multiplexes many streams over one connection; TCP Fast
 * Open, destination sniffing and TLS record fragmentation are anti-DPI / performance knobs.
 */
@Serializable
data class AdvancedCoreConfig(
    @SerialName("mux_enabled") val muxEnabled: Boolean = false,
    /** sing-box: smux | yamux | h2mux; Xray ignores the value (single mux). */
    @SerialName("mux_protocol") val muxProtocol: String = "h2mux",
    @SerialName("mux_max_streams") val muxMaxStreams: Int = 8,
    @SerialName("tcp_fast_open") val tcpFastOpen: Boolean = false,
    @SerialName("sniff") val sniff: Boolean = true,
    @SerialName("tls_fragment") val tlsFragment: Boolean = false,
)

/**
 * FakeDNS plumbing extracted from an imported Xray config so the sing-box core can reproduce it
 * natively (sing-box `dns.fakeip`). Handing out synthetic IPs from [inet4Range]/[inet6Range] means
 * apps never see the real address; the sniffed domain is resolved behind the proxy. [blockRegex]
 * carries the config's `dns.hosts` regex entries that mapped a domain to `0.0.0.0` (a blackhole),
 * reproduced as sing-box `domain_regex → reject` route rules.
 */
@Serializable
data class FakeDnsSpec(
    @SerialName("inet4_range") val inet4Range: String = "198.18.0.0/15",
    @SerialName("inet6_range") val inet6Range: String = "fc00::/18",
    @SerialName("block_regex") val blockRegex: List<String> = emptyList(),
)

/**
 * MasterDNS (DNS tunnel) transport parameters for [EngineType.MasterDns]. The client carries TCP
 * inside ordinary DNS queries to the MasterDnsVPN server and serves the result as a local SOCKS5,
 * which the TUN bridge consumes directly. Custom ARQ transport, multi-resolver with duplication and
 * per-resolver health checks — see github.com/masterking32/MasterDnsVPN.
 */
@Serializable
data class MasterDnsConfig(
    /**
     * Tunnel domain(s) delegated to the MasterDnsVPN server, e.g. `v.example.com`. Comma or newline
     * separated; every one of them must belong to the same server.
     */
    @SerialName("domains")
    val domains: String = "",
    /** Shared secret — the contents of the server's `encrypt_key.txt`. Must match exactly. */
    @SerialName("key")
    val encryptionKey: String = "",
    /**
     * Payload cipher, must match the server's DATA_ENCRYPTION_METHOD:
     * 0=none, 1=XOR, 2=ChaCha20, 3=AES-128-GCM, 4=AES-192-GCM, 5=AES-256-GCM.
     */
    @SerialName("encryption")
    val encryptionMethod: Int = DEFAULT_ENCRYPTION_METHOD,
    /**
     * DNS resolvers that reach the tunnel domain, comma or newline separated, each `ip` or `ip:port`
     * (53 when omitted). Several resolvers are the point: the client spreads traffic over all of them
     * and drops the ones that stop answering. In direct mode this is simply the VPS itself.
     */
    @SerialName("resolvers")
    val resolvers: String = "",
    /** How resolvers are picked (RESOLVER_BALANCING_STRATEGY 0..8); 0 = upstream default. */
    @SerialName("balancing")
    val balancingStrategy: Int = 0,
    /** Copies of each outgoing packet — more survives a lossy link at the cost of traffic; 0 = default. */
    @SerialName("duplication")
    val packetDuplication: Int = 0,
    /**
     * Optional proxy share link (vless/vmess/trojan/ss) chained ON TOP of the tunnel: the proxy server
     * is dialed THROUGH the local MasterDNS SOCKS, so the public exit is the proxy, not the
     * MasterDnsVPN server. Blank = exit straight through the server itself.
     */
    @SerialName("proxy_link")
    val proxyLink: String = "",
    /**
     * Which core runs the over-tunnel proxy (same choice as the Standard engine). [ProxyCore.Auto]
     * picks Xray for raw-Xray/xhttp transports, otherwise sing-box.
     */
    @SerialName("proxy_core")
    val proxyCore: ProxyCore = ProxyCore.Auto,
    /**
     * Enables Smart Pool (`hmrd_multi_resolver_dns` local proxy with pre-test, MasterDNS tunnel
     * probing, adaptive capacity-based load balancing, and persistent history). Automatically active
     * whenever [resolvers] contains `auto` or URL schemes (`dot://`, `https://`, `tcp://`).
     */
    @SerialName("smart_pool")
    val smartPool: Boolean = false,
    /**
     * Smart Pool load-balancing strategy: `"auto"` (recommended), `"lowest_latency"`, `"weighted"`,
     * or `"roundrobin"`.
     */
    @SerialName("smart_pool_lb")
    val smartPoolLoadBalance: String = SMART_POOL_LB_AUTO,
    /** Target number of working resolvers kept active inside Smart Pool. */
    @SerialName("smart_pool_want")
    val smartPoolWant: Int = DEFAULT_SMART_POOL_WANT,
    /** Optional ISO country code (e.g. `RU`) prioritized during `auto` discovery. */
    @SerialName("smart_pool_country")
    val smartPoolCountry: String = "",
    @SerialName("smart_pool_download_poll_window")
    val smartPoolDownloadPollWindow: Int = 0,
) {
    /** True when the tunnel has everything it needs to connect. */
    fun isComplete(): Boolean =
        domainList().isNotEmpty() && encryptionKey.isNotBlank() && resolverList().isNotEmpty()

    /** True when any resolver entry requests automatic built-in discovery (`auto`). */
    fun hasAutoResolver(): Boolean = resolverList().any { it.equals(AUTO_RESOLVER, ignoreCase = true) }

    /** True when any resolver entry uses a scheme (`dot://`, `https://`, `tcp://`, etc.). */
    fun hasPoolSchemeResolver(): Boolean = resolverList().any { it.contains("://") }

    /** True when Go's Smart Pool handles resolver probing and balancing. */
    fun usesSmartPool(): Boolean = smartPool || hasAutoResolver() || hasPoolSchemeResolver()

    /** True when a proxy is chained on top of the tunnel. */
    fun hasProxy(): Boolean = proxyLink.isNotBlank()

    /** [domains] split into individual entries. */
    fun domainList(): List<String> = splitEntries(domains)

    /** [resolvers] split into individual entries. */
    fun resolverList(): List<String> = splitEntries(resolvers)

    /** Resolver host parts only — what the desktop TUN must route around the tunnel. */
    fun resolverHosts(): List<String> = resolverList()
        .filterNot { it.equals(AUTO_RESOLVER, ignoreCase = true) }
        .map { entry ->
            val hostPart = if (entry.contains("://")) {
                entry.substringAfter("://").substringBefore('/')
            } else {
                entry
            }
            // "1.2.3.4", "1.2.3.4:5300", "[2001:db8::1]:53" — the bracketed IPv6 form is the only one
            // where a colon is not the port separator.
            when {
                hostPart.startsWith("[") -> hostPart.substringAfter('[').substringBefore(']')
                hostPart.count { it == ':' } == 1 -> hostPart.substringBefore(':')
                else -> hostPart
            }
        }
        .filter { it.isNotBlank() && !it.contains('/') }

    /** Resolves [proxyCore]==Auto to a concrete backend for the over-tunnel [profile]. Mirrors
     *  [VkTurnConfig.resolvedProxyCore], but defaults to Xray: chaining the exit over the tunnel's
     *  SOCKS needs socket-level dialerProxy chaining (Xray) to keep a vless reality/xtls-vision
     *  transport intact — other paths reset it. An explicit per-location or global core still wins. */
    fun resolvedProxyCore(profile: ProxyProfile?, globalCore: ProxyCore = ProxyCore.Auto): ProxyCore =
        overTunnelProxyCore(proxyCore, profile, globalCore)

    fun normalized(): MasterDnsConfig = MasterDnsConfig(
        domains = domainList().joinToString(","),
        encryptionKey = encryptionKey.trim(),
        encryptionMethod = encryptionMethod.coerceIn(0, 5),
        resolvers = resolverList().joinToString(","),
        balancingStrategy = balancingStrategy.coerceIn(0, 8),
        packetDuplication = packetDuplication.coerceIn(0, 10),
        proxyLink = proxyLink.trim(),
        proxyCore = proxyCore,
        smartPool = smartPool,
        smartPoolLoadBalance = normalizeSmartPoolLb(smartPoolLoadBalance),
        smartPoolWant = smartPoolWant.coerceIn(1, 50),
        smartPoolCountry = smartPoolCountry.trim().uppercase().take(8),
        smartPoolDownloadPollWindow = smartPoolDownloadPollWindow.coerceIn(0, 16),
    )

    /** Serializes Smart Pool settings for `<workDir>/smart_pool.json` consumed by `mdnsmobile`. */
    fun smartPoolConfigJson(): String {
        val active = usesSmartPool()
        val lb = normalizeSmartPoolLb(smartPoolLoadBalance)
        val want = smartPoolWant.coerceIn(1, 50)
        val country = escapeJson(smartPoolCountry.trim().uppercase().take(8))
        val dup = packetDuplication.coerceIn(0, 10)
        return buildString {
            append('{')
            append("\"enabled\":").append(active).append(',')
            append("\"load_balance\":\"").append(lb).append("\",")
            append("\"want\":").append(want).append(',')
            append("\"country\":\"").append(country).append('"')
            if (dup > 0) {
                append(",\"duplicate\":").append(dup)
            }
            if (smartPoolDownloadPollWindow > 0) {
                append(",\"download_poll_window\":").append(smartPoolDownloadPollWindow.coerceAtMost(16))
            }
            append('}')
        }
    }

    companion object {
        /** XOR — the upstream default: cheapest, and the auto-installed server is set to match. */
        const val DEFAULT_ENCRYPTION_METHOD = 1
        const val AUTO_RESOLVER = "auto"
        const val DEFAULT_SMART_POOL_WANT = 10
        const val SMART_POOL_LB_AUTO = "auto"
        const val SMART_POOL_LB_LOWEST_LATENCY = "lowest_latency"
        const val SMART_POOL_LB_WEIGHTED = "weighted"
        const val SMART_POOL_LB_ROUND_ROBIN = "roundrobin"

        fun defaultForNewLocation(): MasterDnsConfig = MasterDnsConfig(
            resolvers = AUTO_RESOLVER,
            smartPool = true,
        )

        /** Human labels for [encryptionMethod], indexed by value. */
        val ENCRYPTION_LABELS = listOf(
            "Без шифрования", "XOR", "ChaCha20", "AES-128-GCM", "AES-192-GCM", "AES-256-GCM"
        )

        fun normalizeSmartPoolLb(raw: String): String = when (raw.trim().lowercase()) {
            SMART_POOL_LB_LOWEST_LATENCY, "lowest-latency" -> SMART_POOL_LB_LOWEST_LATENCY
            SMART_POOL_LB_WEIGHTED -> SMART_POOL_LB_WEIGHTED
            SMART_POOL_LB_ROUND_ROBIN, "round_robin", "round-robin" -> SMART_POOL_LB_ROUND_ROBIN
            else -> SMART_POOL_LB_AUTO
        }

        private fun escapeJson(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"")

        private fun splitEntries(value: String): List<String> =
            value.split(SEPARATORS)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

        /** Comma, semicolon or any whitespace all read as "next entry" in the list fields. */
        private val SEPARATORS = Regex("[,;\\s]+")
    }
}

/**
 * Core for a proxy chained OVER a tunnel's local SOCKS (MasterDNS, OpenFlux). Like
 * [VkTurnConfig.resolvedProxyCore], but Auto means Xray: chaining through the tunnel's SOCKS needs
 * socket-level dialerProxy chaining to keep a vless reality/xtls-vision transport intact — other paths
 * reset it. An explicit per-location or global core still wins.
 */
internal fun overTunnelProxyCore(chosen: ProxyCore, profile: ProxyProfile?, globalCore: ProxyCore): ProxyCore = when {
    chosen != ProxyCore.Auto -> chosen
    !profile?.rawXrayConfig.isNullOrBlank() -> ProxyCore.Xray
    profile?.requiresXray() == true -> ProxyCore.Xray
    globalCore != ProxyCore.Auto -> globalCore
    else -> ProxyCore.Xray
}

/**
 * OpenFlux (github.com/p1neappleXpress/OpenFlux) transport for [EngineType.OpenFlux]: a TCP tunnel that
 * carries IP packets through a carrier service to the user's own exit node on a VPS. The client serves a
 * local SOCKS5 the TUN bridge consumes. Two carriers:
 * - [TRANSPORT_YANDEX]: cursor messages of a Yandex Docs document ([docUrl], the legacy editor), shared
 *   by the client and the exit node;
 * - [TRANSPORT_VYANDEX]: the same over the NEW Yandex Docs editor (Volga, volga.yandex.ru relay);
 * - [TRANSPORT_MAX]: a WebRTC DataChannel of a MAX call — the client logs in with [maxToken] and calls
 *   the exit node's account [maxUid] (the exit node runs with ITS OWN MAX token).
 */
@Serializable
data class OpenFluxConfig(
    @SerialName("transport")
    val transport: String = TRANSPORT_YANDEX,
    /** Yandex Docs document URL (legacy editor), the same one the exit node uses. */
    @SerialName("doc_url")
    val docUrl: String = "",
    /** The CLIENT's MAX web token ([TRANSPORT_MAX]). */
    @SerialName("max_token")
    val maxToken: String = "",
    /** MAX user id of the EXIT NODE's account — the client calls it ([TRANSPORT_MAX]). */
    @SerialName("max_uid")
    val maxUid: String = "",
    /**
     * DNS server reached THROUGH the tunnel for domain lookups (`ip:port`). The device DNS would leak
     * every name to the ISP and, for blocked sites, answer with spoofed addresses. Blank = device DNS.
     */
    @SerialName("dns")
    val dnsServer: String = DEFAULT_DNS,
    /** Verbose client log (upstream `--debug`): every SOCKS CONNECT and transport event. */
    @SerialName("debug")
    val debug: Boolean = false,
    /**
     * Optional proxy share link (vless/vmess/trojan/ss) chained ON TOP of the tunnel: dialled THROUGH the
     * OpenFlux SOCKS, so the public exit is the proxy — and the traffic is encrypted end to end, which
     * OpenFlux alone doesn't do. Blank = exit straight through the exit node.
     */
    @SerialName("proxy_link")
    val proxyLink: String = "",
    @SerialName("proxy_core")
    val proxyCore: ProxyCore = ProxyCore.Auto,
    /**
     * AES-256-GCM shared secret of the exit node (`--encryption-key-file`; the `secret` of an `openflux://`
     * link). Blank = unencrypted classic tunnel. With a key and no [negotiate] the core runs the
     * Classic-compatible mode (falls back to classic until the exit answers the handshake).
     */
    @SerialName("secret")
    val secret: String = "",
    /** Explicit KDF context (`--session-context`); blank = derived from the document URL, as on the exit. */
    @SerialName("context")
    val context: String = "",
    /** Session-only (`--negotiate`): encrypted, authenticated negotiation is required, no classic fallback. */
    @SerialName("negotiate")
    val negotiate: Boolean = false,
    /** Raw cookie string of code.avito.ru ([TRANSPORT_AVITO]); reaches the core through the environment. */
    @SerialName("avito_cookies")
    val avitoCookies: String = "",
    /**
     * Multi-transport session (core `--transports`): several carriers at once, traffic goes over the
     * highest-[OpenFluxCarrier.priority] one that reaches the exit and fails over to the others. Needs the
     * encryption [secret], and the exit node must run the same carriers (an `openflux://` link of such an
     * exit imports it whole). Empty = the single carrier ([transport] / [docUrl]).
     */
    @SerialName("carriers")
    val carriers: List<OpenFluxCarrier> = emptyList(),
) {
    fun usesMax(): Boolean = transport == TRANSPORT_MAX && !isSession()

    fun isSession(): Boolean = carriers.isNotEmpty()

    /** The carrier part of the core's command line (everything else is the same in both modes). */
    fun carrierArgs(): List<String> = if (isSession()) buildList {
        add("--transports")
        add(carriers.joinToString(",") { "${it.type}:${it.priority}" })
        carriers.forEach { c ->
            if (c.type == TRANSPORT_DIRECT) addAll(listOf("--direct-dial", c.dial)) else addAll(listOf("--${c.type}-url", c.url))
        }
    } else buildList {
        addAll(listOf("--transport", transport))
        if (usesMax()) addAll(listOf("--maxUid", maxUid)) else addAll(listOf("--url", docUrl))
    }

    /** Switches multi-transport on (the current carrier becomes the first member) or off (back to one carrier). */
    fun withSession(on: Boolean): OpenFluxConfig = when {
        on && !isSession() -> copy(
            carriers = listOf(
                OpenFluxCarrier(
                    type = transport.takeIf { it in SESSION_CARRIERS } ?: TRANSPORT_YANDEX,
                    url = docUrl, priority = 100,
                )
            )
        )
        !on && isSession() -> carriers.filter { it.type != TRANSPORT_DIRECT }.maxByOrNull { it.priority }
            ?.let { copy(transport = it.type, docUrl = it.url, carriers = emptyList()) }
            ?: copy(carriers = emptyList())
        else -> this
    }

    /** Whether any carrier in play is [type] (single mode or a session member). */
    fun usesCarrier(type: String): Boolean = if (isSession()) carriers.any { it.type == type } else transport == type

    /** Core flags for the encryption (the key itself goes through a file, [secret] never in argv). */
    fun encryptionArgs(keyFile: String): List<String> = if (secret.isBlank()) emptyList() else buildList {
        addAll(listOf("--encryption-key-file", keyFile))
        if (context.isNotBlank()) addAll(listOf("--session-context", context))
        if (negotiate) add("--negotiate")
    }

    fun hasProxy(): Boolean = proxyLink.isNotBlank()

    fun resolvedProxyCore(profile: ProxyProfile?, globalCore: ProxyCore = ProxyCore.Auto): ProxyCore =
        overTunnelProxyCore(proxyCore, profile, globalCore)

    fun isComplete(): Boolean {
        if (usesCarrier(TRANSPORT_AVITO) && avitoCookies.isBlank()) return false
        if (isSession()) return secret.isNotBlank() && carriers.all { it.isComplete() }
        return when (transport) {
            TRANSPORT_MAX -> maxToken.isNotBlank() && maxUid.trim().toLongOrNull() != null
            // Single or comma-separated multi-room links / room lists:
            else -> isValidCoordinate(transport, docUrl) // room lists & multi-room URLs
            // other transports also validated by isValidCoordinate above
        }
    }

    fun normalized(): OpenFluxConfig = copy(
        transport = transport.takeIf { it in TRANSPORTS } ?: TRANSPORT_YANDEX,
        docUrl = normalizeCoordinateList(docUrl),
        maxToken = maxToken.trim(),
        maxUid = maxUid.trim(),
        dnsServer = dnsServer.trim(),
        proxyLink = proxyLink.trim(),
        avitoCookies = avitoCookies.trim(),
        // Carriers are named by type in the core: one per type, known types only.
        carriers = carriers.map { it.normalized() }.filter { it.type in SESSION_CARRIERS }.distinctBy { it.type },
        secret = secret.trim(),
        context = context.trim(),
        negotiate = negotiate && secret.isNotBlank(),
    )

    /** One-line summary for the location list. */
    fun summary(): String = if (isSession()) {
        "Мультитранспорт · " + carriers.sortedByDescending { it.priority }.joinToString(" + ") { carrierLabel(it.type) }
    } else when (transport) {
        TRANSPORT_MAX -> "MAX · звонок $maxUid"
        TRANSPORT_VYANDEX -> "Яндекс Документы (новый редактор)"
        TRANSPORT_BOARDS -> "Яндекс Доски"
        TRANSPORT_MAILRU -> "Mail.ru Документы"
        TRANSPORT_CUPS -> "cups.online"
        TRANSPORT_AVITO -> "Avito Code"
        TRANSPORT_TELEMOST -> "Яндекс Телемост"
        else -> "Яндекс Документы"
    }

    companion object {
        const val TRANSPORT_YANDEX = "yandex"
        /** Upstream's "vyandex": Yandex Docs in the new Volga editor. */
        const val TRANSPORT_VYANDEX = "vyandex"
        /** Yandex Boards (core `boards` transport). */
        const val TRANSPORT_BOARDS = "boards"
        /** Upstream calls the MAX transport "oneme". */
        const val TRANSPORT_MAX = "oneme"
        /** Mail.ru Cloud documents (public link to a doc/sheet in cloud.mail.ru). */
        const val TRANSPORT_MAILRU = "mailru"
        /** cups.online live-coding interview room. */
        const val TRANSPORT_CUPS = "cupsonline"
        /** Yandex Telemost conference (core 0.5.0): video relayed by the SFU, striped over several participants. */
        const val TRANSPORT_TELEMOST = "telemost"
        /** Avito Code (code.avito.ru) rooms: needs the account's cookies on both ends (core 0.7.1). */
        const val TRANSPORT_AVITO = "avito"
        /** Plain TCP to the exit's own port — only inside a multi-transport session. */
        const val TRANSPORT_DIRECT = "direct"
        val TRANSPORTS = listOf(TRANSPORT_YANDEX, TRANSPORT_VYANDEX, TRANSPORT_BOARDS, TRANSPORT_MAILRU, TRANSPORT_CUPS, TRANSPORT_AVITO, TRANSPORT_TELEMOST, TRANSPORT_MAX)
        /** Carriers a multi-transport session can mix (each takes one coordinate: a URL, or `host:port` for direct). */
        val SESSION_CARRIERS = listOf(TRANSPORT_DIRECT, TRANSPORT_YANDEX, TRANSPORT_VYANDEX, TRANSPORT_BOARDS, TRANSPORT_MAILRU, TRANSPORT_CUPS, TRANSPORT_AVITO, TRANSPORT_TELEMOST)
        const val DEFAULT_DNS = "1.1.1.1:53"
        const val DEFAULT_PRIORITY = 50
        private val ROOM_LIST = Regex("[A-Za-z0-9_-]{4,}")
        private val COORD_SPLIT = Regex("[\\s|]+|,(?=https?://|[A-Za-z0-9_-]{16,}(?:,|\\s|$))")

        /** Splits multi-room/multi-link coordinates separated by newlines, spaces, `|`, or commas between entries. */
        fun splitCoordinates(raw: String): List<String> = raw.trim()
            .split(COORD_SPLIT)
            .map { it.trim().trimEnd(',') }
            .filter { it.isNotEmpty() }

        /** Normalizes one or several links/rooms into OpenFlux's comma-separated `--url` format. */
        fun normalizeCoordinateList(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val parts = splitCoordinates(trimmed)
            return if (parts.size > 1) parts.joinToString(",") else trimmed
        }

        /** Checks whether [raw] holds one or more valid coordinates for OpenFlux carrier [type]. */
        fun isValidCoordinate(type: String, raw: String): Boolean {
            val items = splitCoordinates(raw)
            if (items.isEmpty()) return false
            return when (type) {
                TRANSPORT_CUPS, TRANSPORT_AVITO, TRANSPORT_BOARDS -> items.all { it.startsWith("http", ignoreCase = true) || ROOM_LIST.matches(it) }
                else -> items.all { it.startsWith("http", ignoreCase = true) }
            }
        }

        fun carrierLabel(type: String): String = when (type) {
            TRANSPORT_DIRECT -> "Напрямую"
            TRANSPORT_VYANDEX -> "Яндекс (новый редактор)"
            TRANSPORT_BOARDS -> "Яндекс Доски"
            TRANSPORT_MAILRU -> "Mail.ru"
            TRANSPORT_CUPS -> "cups.online"
            TRANSPORT_AVITO -> "Avito Code"
            TRANSPORT_TELEMOST -> "Яндекс Телемост"
            TRANSPORT_MAX -> "MAX"
            else -> "Яндекс Документы"
        }
    }
}

/** One member of a multi-transport session ([OpenFluxConfig.carriers]). */
@Serializable
data class OpenFluxCarrier(
    @SerialName("type")
    val type: String = OpenFluxConfig.TRANSPORT_YANDEX,
    /** Document / room link (or the room list an exit printed); unused by [OpenFluxConfig.TRANSPORT_DIRECT]. */
    @SerialName("url")
    val url: String = "",
    /** Failover order: the highest one that reaches the exit carries the traffic; equal ones share it. */
    @SerialName("priority")
    val priority: Int = OpenFluxConfig.DEFAULT_PRIORITY,
    /** `host:port` of the exit's direct listener ([OpenFluxConfig.TRANSPORT_DIRECT] only). */
    @SerialName("dial")
    val dial: String = "",
) {
    fun isComplete(): Boolean = when (type) {
        OpenFluxConfig.TRANSPORT_DIRECT -> dial.substringAfterLast(':', "").toIntOrNull() in 1..65535 && dial.substringBeforeLast(':').isNotBlank()
        else -> OpenFluxConfig.isValidCoordinate(type, url)
        // handled by else above
    }

    fun normalized(): OpenFluxCarrier = copy(url = OpenFluxConfig.normalizeCoordinateList(url), dial = dial.trim(), priority = priority.coerceIn(1, 1000))
}

/**
 * snolc (github.com/owenewans/snolc) for [EngineType.Snolc]: a Rust userspace tunnel (Noise NK over a TCP
 * carrier) to the user's own exit node. The client runs the one static `snolc` executable (all modules
 * linked in) and serves a local no-auth SOCKS5 that a sing-box front then fences with the session login.
 * [publicKey] is the node's Noise static public key (64 hex chars) — the shared secret of the link.
 */
@Serializable
data class SnolcConfig(
    @SerialName("host")
    val host: String = "",
    @SerialName("port")
    val port: Int = DEFAULT_PORT,
    @SerialName("key")
    val publicKey: String = "",
    @SerialName("debug")
    val debug: Boolean = false,
    /** Optional proxy share link chained ON TOP of the tunnel (like [OpenFluxConfig.proxyLink]). */
    @SerialName("proxy_link")
    val proxyLink: String = "",
    @SerialName("proxy_core")
    val proxyCore: ProxyCore = ProxyCore.Auto,
) {
    fun hasProxy(): Boolean = proxyLink.isNotBlank()

    fun resolvedProxyCore(profile: ProxyProfile?, globalCore: ProxyCore = ProxyCore.Auto): ProxyCore =
        overTunnelProxyCore(proxyCore, profile, globalCore)

    fun isComplete(): Boolean =
        host.isNotBlank() && port in 1..65535 && HEX_KEY.matches(publicKey)

    fun normalized(): SnolcConfig = copy(host = host.trim(), publicKey = publicKey.trim().lowercase(), proxyLink = proxyLink.trim())

    fun summary(): String = "snolc · $host:$port"

    /** `snolc://host:port?key=<hex>#name` — the share link the installer prints and the client imports. */
    fun toUri(name: String = ""): String {
        val h = if (host.contains(':')) "[$host]" else host
        return "snolc://$h:$port?key=$publicKey" + if (name.isNotBlank()) "#" + name.replace(" ", "%20") else ""
    }

    companion object {
        const val DEFAULT_PORT = 443
        private val HEX_KEY = Regex("[0-9a-fA-F]{64}")

        fun parseUri(text: String): Pair<SnolcConfig, String>? {
            val t = text.trim()
            if (!t.startsWith("snolc://", ignoreCase = true)) return null
            val rest = t.substring(8)
            val name = org.olcbox.app.data.importer.UriCodec.percentDecode(rest.substringAfter('#', ""))
            val main = rest.substringBefore('#')
            val hostPort = main.substringBefore('?').trimEnd('/')
            val key = main.substringAfter('?', "").split('&').firstOrNull { it.startsWith("key=") }?.substring(4).orEmpty()
            val host: String
            val port: Int
            if (hostPort.startsWith("[")) {
                host = hostPort.substringAfter('[').substringBefore(']')
                port = hostPort.substringAfter("]:", "").toIntOrNull() ?: DEFAULT_PORT
            } else {
                host = hostPort.substringBeforeLast(':')
                port = hostPort.substringAfterLast(':', "").toIntOrNull() ?: DEFAULT_PORT
            }
            return SnolcConfig(host = host, port = port, publicKey = key).normalized().takeIf { it.isComplete() }?.let { it to name }
        }
    }
}

/**
 * Local userspace DPI-bypass engine ([EngineType.Zapret]): requires no remote server or root.
 * Serves a local SOCKS5 proxy supporting ALT preset profiles, automatic live strategy selection
 * ([STRATEGY_AUTO]), TLS Record multi-splitting, SNI-aware TCP segmentation, OOB urgent-byte
 * desync, HTTP `Host:` evasion, QUIC blocking/UDP dummy packets, and DoH resolution.
 */
@Serializable
data class ZapretConfig(
    /** Preset strategy: [STRATEGY_AUTO], `alt1`..`alt7`, or [STRATEGY_CUSTOM]. */
    val strategy: String = STRATEGY_AUTO,
    /** Fixed TCP chunk size (1..64 bytes) when [splitMode] is [SPLIT_MODE_FIXED]. */
    @SerialName("split_size")
    val splitSize: Int = DEFAULT_SPLIT_SIZE,
    /** Split TLS ClientHello into multiple valid TLS records (`0x16 0x03 ...`). */
    @SerialName("tls_rec_split")
    val tlsRecSplit: Boolean = true,
    /** Number of TLS records when [tlsRecSplit] is enabled (2 or 3). */
    @SerialName("tls_rec_count")
    val tlsRecCount: Int = DEFAULT_TLS_REC_COUNT,
    /** Split initial TLS/HTTP payload into separate TCP segments (`TCP_NODELAY`). */
    @SerialName("tcp_split")
    val tcpSplit: Boolean = true,
    /** Where to slice TCP segments: [SPLIT_MODE_ONE_PLUS_MIDSLD], [SPLIT_MODE_MIDSLD], [SPLIT_MODE_MULTI_SNI], or [SPLIT_MODE_FIXED]. */
    @SerialName("split_mode")
    val splitMode: String = SPLIT_MODE_ONE_PLUS_MIDSLD,
    /** Maximum initial TCP segments when [splitMode] is [SPLIT_MODE_FIXED]. */
    @SerialName("split_count")
    val splitCount: Int = DEFAULT_SPLIT_COUNT,
    /** Inter-segment delay in milliseconds (0..25 ms). */
    @SerialName("split_delay_ms")
    val splitDelayMs: Int = DEFAULT_SPLIT_DELAY_MS,
    /** Inject a TCP OOB urgent byte (`MSG_OOB`) between split segments inside SNI. */
    val oob: Boolean = false,
    /** Send the first split TCP segment with low IP TTL ([disorderTtl]) so it expires before DPI and retransmits out-of-order. */
    val disorder: Boolean = false,
    /** Hop limit / IP TTL used for the initial segment when [disorder] is enabled (1..8). */
    @SerialName("disorder_ttl")
    val disorderTtl: Int = DEFAULT_DISORDER_TTL,
    /** Apply mixed-case `Host:` header evasion for plain HTTP. */
    @SerialName("http_host_tricks")
    val httpHostTricks: Boolean = true,
    /** Drop UDP/443 (QUIC) so browsers/apps use TCP TLS-desynced HTTP/2 instead. */
    @SerialName("block_quic")
    val blockQuic: Boolean = true,
    /** Dummy UDP packets sent before a non-DNS UDP flow when QUIC is not blocked (0..6). */
    @SerialName("udp_fake_count")
    val udpFakeCount: Int = 0,
    /** Clean DoH or plain DNS resolver used by Zapret (`https://...` or IP[:port]). */
    @SerialName("dns_server")
    val dnsServer: String = DEFAULT_DNS_SERVER,
    /** Optional newline/comma-separated domain suffixes to bypass (blank = all TLS/HTTP traffic). */
    val targets: String = "",
    /** Probe domains used by [STRATEGY_AUTO] to pick the best working ALT config. */
    @SerialName("probe_targets")
    val probeTargets: String = DEFAULT_PROBE_TARGETS,
    /** Android Root mode (`su`): runs native NFQUEUE + SOCK_RAW fake-TTL/badsum injector alongside Zapret. */
    @SerialName("root_mode")
    val rootMode: Boolean = false,
    /** Low IP TTL used for decoy fake TLS ClientHello packets in root mode (1..16). */
    @SerialName("root_fake_ttl")
    val rootFakeTtl: Int = DEFAULT_ROOT_FAKE_TTL,
    /** Decoy whitelisted SNI placed inside fake ClientHello packets (e.g. `ozon.ru`, `ya.ru`). */
    @SerialName("root_decoy_sni")
    val rootDecoySni: String = DEFAULT_ROOT_DECOY_SNI,
    /** Number of decoy fake packets injected before each real ClientHello (1..5). */
    @SerialName("root_fake_count")
    val rootFakeCount: Int = DEFAULT_ROOT_FAKE_COUNT,
    /** Intentionally corrupt TCP checksum on fake packets so target servers ignore them while DPI parses them. */
    @SerialName("root_bad_sum")
    val rootBadSum: Boolean = true,
    /** Split intercepted real TLS ClientHello at midsld out-of-order inside the NFQUEUE daemon. */
    @SerialName("root_split_sni")
    val rootSplitSni: Boolean = true,
    /** Zapret2 tls_mod=pad: append randomized TLS ClientHello padding extension (0x0015). */
    @SerialName("tls_mod_padding")
    val tlsModPadding: Boolean = false,
    /** Zapret2 wssize: clamp upstream TCP receive window in KB (0 = off, 1..32 KB). */
    @SerialName("wssize_kb")
    val wssizeKb: Int = 0,
    /** Zapret2 fake:blob=quic_initial: send QUIC Initial-shaped dummy packets for UDP/443 when QUIC is enabled. */
    @SerialName("quic_fake_profile")
    val quicFakeProfile: Boolean = true,
) {
    fun normalized(): ZapretConfig {
        val rawStrategy = strategy.trim().lowercase()
        val mappedStrategy = when (rawStrategy) {
            STRATEGY_LEGACY_TLSREC -> STRATEGY_ALT1
            STRATEGY_LEGACY_SPLIT -> STRATEGY_ALT3
            in STRATEGIES -> rawStrategy
            else -> STRATEGY_AUTO
        }
        val cleanDns = dnsServer.trim().ifBlank { DEFAULT_DNS_SERVER }
        val cleanTargets = targets.trim()
        val cleanProbes = probeTargets.trim().ifBlank { DEFAULT_PROBE_TARGETS }
        val cleanSplitMode = splitMode.trim().lowercase().takeIf { it in SPLIT_MODES } ?: SPLIT_MODE_ONE_PLUS_MIDSLD
        return when (mappedStrategy) {
            STRATEGY_AUTO -> applyPresetFields(STRATEGY_AUTO, DEFAULT_SPLIT_SIZE, true, 2, true, SPLIT_MODE_ONE_PLUS_MIDSLD, 4, 4, false, false, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT1 -> applyPresetFields(STRATEGY_ALT1, 2, true, 2, true, SPLIT_MODE_ONE_PLUS_MIDSLD, 4, 4, false, false, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT2 -> applyPresetFields(STRATEGY_ALT2, 2, false, 2, true, SPLIT_MODE_MIDSLD, 4, 4, false, true, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT3 -> applyPresetFields(STRATEGY_ALT3, 2, false, 2, true, SPLIT_MODE_SNI_HOLE, 4, 4, false, true, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT4 -> applyPresetFields(STRATEGY_ALT4, 2, true, 3, true, SPLIT_MODE_SNI_HOLE, 4, 4, false, true, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT5 -> applyPresetFields(STRATEGY_ALT5, 2, false, 2, true, SPLIT_MODE_MIDSLD, 4, 3, true, true, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT6 -> applyPresetFields(STRATEGY_ALT6, 2, false, 2, true, SPLIT_MODE_ONE_PLUS_MIDSLD, 4, 3, true, false, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT7 -> applyPresetFields(STRATEGY_ALT7, 2, true, 2, true, SPLIT_MODE_MIDSLD, 4, 3, false, true, 1, true, false, 3, cleanDns, cleanTargets, cleanProbes, tlsModPadding = false, wssizeKb = 0)
            STRATEGY_ALT8 -> applyPresetFields(STRATEGY_ALT8, 2, true, 2, true, SPLIT_MODE_HOST_FAKE, 4, 3, false, true, 1, true, true, 0, cleanDns, cleanTargets, cleanProbes, tlsModPadding = true, wssizeKb = 0)
            STRATEGY_ALT9 -> applyPresetFields(STRATEGY_ALT9, 2, true, 3, true, SPLIT_MODE_SNI_HOLE, 4, 3, false, true, 1, true, false, 2, cleanDns, cleanTargets, cleanProbes, tlsModPadding = true, wssizeKb = 4)
            else -> applyPresetFields(
                STRATEGY_CUSTOM,
                splitSize.coerceIn(1, 64),
                tlsRecSplit,
                tlsRecCount.coerceIn(2, 3),
                tcpSplit,
                cleanSplitMode,
                splitCount.coerceIn(1, 16),
                splitDelayMs.coerceIn(0, 25),
                oob,
                disorder,
                disorderTtl.coerceIn(1, 8),
                httpHostTricks,
                blockQuic,
                udpFakeCount.coerceIn(0, 6),
                cleanDns,
                cleanTargets,
                cleanProbes,
                tlsModPadding = tlsModPadding,
                wssizeKb = wssizeKb.coerceIn(0, 32),
            )
        }
    }

    private fun applyPresetFields(
        strategy: String,
        splitSize: Int,
        tlsRecSplit: Boolean,
        tlsRecCount: Int,
        tcpSplit: Boolean,
        splitMode: String,
        splitCount: Int,
        splitDelayMs: Int,
        oob: Boolean,
        disorder: Boolean,
        disorderTtl: Int,
        httpHostTricks: Boolean,
        blockQuic: Boolean,
        udpFakeCount: Int,
        dns: String,
        targets: String,
        probes: String,
        tlsModPadding: Boolean,
        wssizeKb: Int,
    ) = copy(
        strategy = strategy,
        splitSize = splitSize,
        tlsRecSplit = tlsRecSplit,
        tlsRecCount = tlsRecCount,
        tcpSplit = tcpSplit,
        splitMode = splitMode,
        splitCount = splitCount,
        splitDelayMs = splitDelayMs,
        oob = oob,
        disorder = disorder,
        disorderTtl = disorderTtl,
        httpHostTricks = httpHostTricks,
        blockQuic = blockQuic,
        udpFakeCount = udpFakeCount,
        dnsServer = dns,
        targets = targets,
        probeTargets = probes,
        rootMode = rootMode,
        rootFakeTtl = rootFakeTtl.coerceIn(1, 16),
        rootDecoySni = rootDecoySni.trim().ifBlank { DEFAULT_ROOT_DECOY_SNI },
        rootFakeCount = rootFakeCount.coerceIn(1, 5),
        rootBadSum = rootBadSum,
        rootSplitSni = rootSplitSni,
        tlsModPadding = tlsModPadding,
        wssizeKb = wssizeKb.coerceIn(0, 32),
        quicFakeProfile = quicFakeProfile,
    )

    fun withPreset(preset: String): ZapretConfig = copy(strategy = preset).normalized()

    fun isComplete(): Boolean = true

    fun summary(): String {
        val n = normalized()
        val rootSuffix = if (n.rootMode) " + Root" else ""
        PRESETS.firstOrNull { it.key == n.strategy }?.let { return it.shortLabel + rootSuffix }
        return buildList {
            if (n.tlsRecSplit) add("TLSRec×${n.tlsRecCount}")
            if (n.tcpSplit) add(
                when (n.splitMode) {
                    SPLIT_MODE_ONE -> "Split(1)"
                    SPLIT_MODE_MIDSLD -> "Split(midsld)"
                    SPLIT_MODE_MULTI_SNI -> "Multisplit(SNI)"
                    SPLIT_MODE_SNI_HOLE -> "SNI-Hole"
                    SPLIT_MODE_FIXED -> "Split(${n.splitSize}B)"
                    else -> "Split(1+midsld)"
                }
            )
            if (n.disorder) add("Disorder(TTL=${n.disorderTtl})")
            if (n.oob) add("OOB")
            if (n.blockQuic) add("No-QUIC") else if (n.udpFakeCount > 0) add("UDP-Fake×${n.udpFakeCount}")
            if (n.rootMode) add("Root(TTL=${n.rootFakeTtl})")
        }.ifEmpty { listOf("Direct") }.joinToString(" + ")
    }

    fun targetSuffixes(): List<String> = parseDomainList(targets)

    fun probeHosts(): List<String> = parseDomainList(probeTargets).ifEmpty { listOf("www.youtube.com", "discord.com") }

    private fun parseDomainList(raw: String): List<String> = raw
        .split('\n', '\r', ',', ';', ' ')
        .map { it.trim().trimStart('.').lowercase() }
        .filter { it.isNotEmpty() }

    data class PresetInfo(
        val key: String,
        val label: String,
        val shortLabel: String,
        val description: String,
    )

    companion object {
        const val STRATEGY_AUTO = "auto"
        const val STRATEGY_ALT1 = "alt1"
        const val STRATEGY_ALT2 = "alt2"
        const val STRATEGY_ALT3 = "alt3"
        const val STRATEGY_ALT4 = "alt4"
        const val STRATEGY_ALT5 = "alt5"
        const val STRATEGY_ALT6 = "alt6"
        const val STRATEGY_ALT7 = "alt7"
        const val STRATEGY_ALT8 = "alt8"
        const val STRATEGY_ALT9 = "alt9"
        const val STRATEGY_CUSTOM = "custom"
        // Legacy keys from earlier Zapret builds, automatically migrated in normalized().
        const val STRATEGY_LEGACY_TLSREC = "tlsrec"
        const val STRATEGY_LEGACY_SPLIT = "split"

        const val SPLIT_MODE_ONE = "1"
        const val SPLIT_MODE_ONE_PLUS_MIDSLD = "1+midsld"
        const val SPLIT_MODE_MIDSLD = "midsld"
        const val SPLIT_MODE_MULTI_SNI = "multi_sni"
        const val SPLIT_MODE_SNI_HOLE = "sni_hole"
        const val SPLIT_MODE_HOST_FAKE = "hostfakesplit"
        const val SPLIT_MODE_FIXED = "fixed"
        val SPLIT_MODES = listOf(SPLIT_MODE_ONE, SPLIT_MODE_ONE_PLUS_MIDSLD, SPLIT_MODE_MIDSLD, SPLIT_MODE_MULTI_SNI, SPLIT_MODE_SNI_HOLE, SPLIT_MODE_HOST_FAKE, SPLIT_MODE_FIXED)

        val ALT_PRESETS: List<PresetInfo> = listOf(
            PresetInfo(STRATEGY_ALT1, "ALT 1 · TLSRec + Split SNI", "ALT 1 (TLSRec + Split)", "2 TLS-записи + резка в 1 и середине SNI, QUIC выкл."),
            PresetInfo(STRATEGY_ALT2, "ALT 2 · Disorder (TTL=1, SNI)", "ALT 2 (Disorder SNI)", "Out-of-order TCP: 1-й кусок до SNI с TTL=1, затем 2-й"),
            PresetInfo(STRATEGY_ALT3, "ALT 3 · SNI-Hole Disorder (TTL=1)", "ALT 3 (SNI-Hole)", "Домен целиком (SNI) отправляется с TTL=1 (исчезает для ТСПУ) и пересылается позже"),
            PresetInfo(STRATEGY_ALT4, "ALT 4 · TLSRec + SNI-Hole", "ALT 4 (TLSRec + Hole)", "3 TLS-записи + SNI-сегмент с TTL=1, QUIC выкл."),
            PresetInfo(STRATEGY_ALT5, "ALT 5 · Disorder + OOB", "ALT 5 (Disorder + OOB)", "Комбо: Disorder TTL=1 по SNI + Urgent OOB-байт"),
            PresetInfo(STRATEGY_ALT6, "ALT 6 · OOB (URG + Split)", "ALT 6 (OOB + Split)", "TCP-сегмент до SNI + Urgent OOB-байт (ByeDPI -o), QUIC выкл."),
            PresetInfo(STRATEGY_ALT7, "ALT 7 · TLSRec + Disorder + UDP", "ALT 7 (Disorder + UDP)", "TLS Record + Disorder TTL=1 с разрешённым QUIC и UDP-фейками"),
            PresetInfo(STRATEGY_ALT8, "ALT 8 · Zapret2 HostFakeSplit", "ALT 8 (HostFakeSplit)", "Zapret2: TLSMod Padding + резка вокруг SNI + фейковый SNI в Root/Admin"),
            PresetInfo(STRATEGY_ALT9, "ALT 9 · Zapret2 TLSMod + WSSize", "ALT 9 (TLSMod + WSSize)", "Zapret2: TLSMod Padding + WSSize=4KB + SNI-Hole + QUIC Initial"),
        )

        val PRESETS: List<PresetInfo> = listOf(
            PresetInfo(STRATEGY_AUTO, "Авто (автоподбор ALT)", "Авто (подбор ALT)", "При подключении сам проверяет ALT 1–9 и выбирает рабочий"),
        ) + ALT_PRESETS + listOf(
            PresetInfo(STRATEGY_CUSTOM, "Свой (ручной)", "Свой", "Ручная настройка TLSRec, Disorder TTL, Split, OOB, QUIC и пауз"),
        )

        val STRATEGIES = PRESETS.map { it.key }

        const val DEFAULT_SPLIT_SIZE = 2
        const val DEFAULT_TLS_REC_COUNT = 2
        const val DEFAULT_SPLIT_COUNT = 4
        const val DEFAULT_SPLIT_DELAY_MS = 4
        const val DEFAULT_DISORDER_TTL = 1
        const val DEFAULT_DNS_SERVER = "https://1.1.1.1/dns-query"
        const val DEFAULT_PROBE_TARGETS = "www.youtube.com, discord.com"
        const val DEFAULT_LOCATION_NAME = "Zapret (DPI)"
        const val DEFAULT_ROOT_FAKE_TTL = 5
        const val DEFAULT_ROOT_DECOY_SNI = "ozon.ru"
        const val DEFAULT_ROOT_FAKE_COUNT = 2
    }
}

/** One additional olcRTC room for the multi-room (aggregation) feature. */
@Serializable
data class ExtraRoom(
    @SerialName("provider") val provider: String = "",
    @SerialName("transport") val transport: String = "",
    @SerialName("room") val room: String = "",
    @SerialName("key") val key: String = "",
)

@Serializable
data class LocationConfig(
    val name: String = "",
    /**
     * Optional human-readable description shown under the location name. Populated from a subscription
     * when the source carries one (Happ-style configs put it in `meta.serverDescription`); blank when
     * the source has none. Display-only — does not affect routing.
     */
    val description: String = "",
    val id: String = "",
    val key: String = "",
    @SerialName("bypass_provider")
    val bypassProvider: String = DEFAULT_BYPASS_PROVIDER,
    val transport: String = DEFAULT_TRANSPORT,
    @SerialName("vp8_fps")
    val vp8Fps: Int = DEFAULT_VP8_FPS,
    @SerialName("vp8_batch")
    val vp8Batch: Int = DEFAULT_VP8_BATCH,
    /**
     * Transport parameters exactly as the olcRTC URI carries them in `<key=value&…>` (docs/uri.md):
     * seichannel `fps`/`batch`/`frag`/`ack-ms`, videochannel `video-w`/`video-h`/`video-fps`/
     * `video-codec`/`video-qr-size`/`video-qr-recovery`/`video-tile-module`/`video-tile-rs`. Kept raw so a
     * share link round-trips; the cores read them through [seiOptions] / [videoOptions].
     */
    @SerialName("transport_options")
    val transportOptions: Map<String, String> = emptyMap(),
    /** Which core serves the local SOCKS5: olcRTC (Stealth), sing-box (Standard) or both (Chain). */
    val engine: EngineType = EngineType.Stealth,
    /** Main proxy server for the sing-box engine (Standard/Chain) — the primary outbound, ALWAYS
     *  applied. Null for pure Stealth. For Chain it rides inside the olcRTC tunnel. */
    val proxy: ProxyProfile? = null,
    /**
     * Optional SECOND proxy chained ON TOP of [proxy] (a cascade): traffic exits via this proxy, which
     * dials through the main one — client → [olcRTC] → main → second → internet. Null = single hop
     * (main only). Toggled in the editor; cleared when the toggle is off.
     */
    @SerialName("proxy2")
    val proxy2: ProxyProfile? = null,
    /**
     * Cloudflare WARP chaining toggle for VLESS (Standard / Chain) connections.
     * When true, WARP is inserted either on the client side (before VLESS) or on the server side (after VLESS).
     */
    @SerialName("warp_enabled")
    val warpEnabled: Boolean = false,
    /**
     * Where WARP is positioned:
     * - [WarpMode.Client]: Client -> WARP -> VLESS -> Internet
     * - [WarpMode.Server]: Client -> VLESS -> WARP -> Internet
     */
    @SerialName("warp_mode")
    val warpMode: WarpMode = WarpMode.Client,
    /** WARP tunnel protocol (WireGuard or AmneziaWG); valid for both [warpMode] sides. */
    @SerialName("warp_protocol")
    val warpProtocol: WarpProtocol = WarpProtocol.Awg,
    /**
     * Deprecated/vestigial. Previously gated whether [proxy] was applied (off = direct). The main proxy
     * is now ALWAYS applied; the editor toggle controls [proxy2] instead. Kept only for back-compat
     * parsing of older saved locations.
     */
    @SerialName("proxy_enabled")
    val proxyEnabled: Boolean = true,
    /** Proxy backend for Standard/Chain: Auto, sing-box or Xray. */
    val core: ProxyCore = ProxyCore.Auto,
    /**
     * VK-TURN transport for the [EngineType.VkTurn] engine. Holds the freeturn://
     * share link and the per-client VK call link; the WireGuard outbound carried
     * inside the link lives in [proxy].rawOutbound. Null for other engines.
     */
    val vkturn: VkTurnConfig? = null,
    /** MasterDNS (DNS tunnel) transport for the [EngineType.MasterDns] engine. Null for other engines. */
    @SerialName("masterdns")
    val masterDns: MasterDnsConfig? = null,
    /** OpenFlux transport for the [EngineType.OpenFlux] engine. Null for other engines. */
    @SerialName("openflux")
    val openFlux: OpenFluxConfig? = null,
    /** snolc tunnel for the [EngineType.Snolc] engine. Null for other engines. */
    @SerialName("snolc")
    val snolc: SnolcConfig? = null,
    /** Zapret DPI-bypass settings for [EngineType.Zapret]. Null for other engines. */
    @SerialName("zapret")
    val zapret: ZapretConfig? = null,
    /** Per-location advanced core options, surfaced only when [core] is not Auto. Null = defaults. */
    val advanced: AdvancedCoreConfig? = null,
    /**
     * Routing profile applied to this location: a [RoutingProfile.id]; blank = use the global profile;
     * [RoutingProfile.NONE_ID] = explicitly no profile. Resolved by [RoutingProfilesState.resolve].
     */
    @SerialName("routing_profile_id")
    val routingProfileId: String = "",
    /**
     * FakeDNS spec translated from an imported Xray config (fakeip pool + dns.hosts blackholes). When
     * non-null, the sing-box core enables native fakeip with these ranges and reject rules, so FakeDNS
     * works on sing-box too — not only on xray-core. Null = no FakeDNS for this location.
     */
    @SerialName("fake_dns")
    val fakeDns: FakeDnsSpec? = null,
    /**
     * Multi-room (Stealth/Chain): when true and [extraRooms] is non-empty, the client raises the main
     * room PLUS each extra room as an independent olcRTC instance and round-robins connections across
     * them so bandwidth aggregates (up to [MAX_EXTRA_ROOMS]+1 rooms total).
     */
    @SerialName("multi_room")
    val multiRoomEnabled: Boolean = false,
    /** Additional olcRTC rooms raised alongside the main one when [multiRoomEnabled]. */
    @SerialName("extra_rooms")
    val extraRooms: List<ExtraRoom> = emptyList(),
    /**
     * Stage-2 bonding (Chain only): when true, the Chain→VLESS flow is BONDED across the rooms (one
     * stream striped over all room lanes and reassembled in order on the server) instead of round-robined
     * per-connection. This lets a SINGLE flow aggregate bandwidth ("many→single→vless"). Requires the
     * bond reassembler running on the olcRTC server at [bondPort]. Ignored for Stealth (per-connection
     * round-robin already aggregates parallel app flows there).
     */
    @SerialName("multi_room_bond")
    val multiRoomBond: Boolean = false,
    /** Server-side bond reassembler port the rooms' SOCKS dials (127.0.0.1:bondPort); 0 → [DEFAULT_BOND_PORT]. */
    @SerialName("bond_port")
    val bondPort: Int = 0,
) {
    /** Effective list of rooms to raise for multi-room: the main room + the [extraRooms] (capped). */
    fun multiRoomSpecs(): List<ExtraRoom> = buildList {
        add(ExtraRoom(provider = bypassProvider, transport = transport, room = id, key = key))
        extraRooms.forEach { add(it) }
    }.filter { it.room.isNotBlank() && it.key.isNotBlank() }.take(MAX_EXTRA_ROOMS + 1)

    /** True when multi-room is on AND there's at least one valid EXTRA room (so it's worth fanning out). */
    fun usesMultiRoom(): Boolean =
        multiRoomEnabled && extraRooms.any { it.room.isNotBlank() && it.key.isNotBlank() }

    /** True when the Chain flow should be BONDED across the rooms (Stage-2). Bond needs multiple rooms. */
    fun usesMultiRoomBond(): Boolean = multiRoomBond && usesMultiRoom()

    /** Effective server bond reassembler port. */
    fun effectiveBondPort(): Int = bondPort.takeIf { it in 1..65535 } ?: DEFAULT_BOND_PORT

    fun normalized(): LocationConfig {
        val provider = normalizeProvider(bypassProvider)
        val normalizedTransport = normalizeTransport(transport, provider)
        return copy(
            name = name.trim(),
            description = description.trim(),
            id = id.trim(),
            key = key.trim(),
            bypassProvider = provider,
            transport = normalizedTransport,
            vp8Fps = sanitizeVp8Fps(vp8Fps),
            vp8Batch = sanitizeVp8Batch(vp8Batch),
            transportOptions = normalizeTransportOptions(transportOptions),
            engine = engine,
            proxy = proxy,
            proxy2 = proxy2,
            warpEnabled = warpEnabled,
            warpMode = warpMode,
            warpProtocol = warpProtocol,
            core = core,
            vkturn = vkturn,
            masterDns = masterDns?.normalized(),
            openFlux = openFlux?.normalized(),
            snolc = snolc?.normalized(),
            zapret = if (engine == EngineType.Zapret) (zapret ?: ZapretConfig()).normalized() else zapret?.normalized(),
            routingProfileId = routingProfileId.trim(),
            fakeDns = fakeDns,
        )
    }

    /**
     * True when the imported config can ONLY be served by xray-core: an xhttp/splithttp transport
     * (sing-box can't serve it over VK). FakeDNS is NOT here — it now runs on either core (sing-box via
     * its native fakeip, see [fakeDns]). When true, [resolvedCore] forces Xray and the editor blocks
     * the sing-box choice.
     */
    fun requiresXray(): Boolean = listOfNotNull(proxy, proxy2).any { p ->
        p.requiresXray()
    }

    /**
     * Resolves [ProxyCore.Auto] to a concrete backend based on the proxy transport and the app-wide
     * [globalCore] default. Precedence (highest first): a raw Xray config (Xray-only) → the explicit
     * per-location [core] → a transport only Xray can serve (xhttp) → the global default → sing-box.
     * So a per-location choice always wins over the global one, which in turn wins over the sing-box
     * default. [globalCore]==Auto (the historical caller) keeps the original behaviour exactly.
     */
    fun resolvedCore(globalCore: ProxyCore = ProxyCore.Auto): ProxyCore = when {
        // OpenVPN is a sing-box 1.14 endpoint, not an Xray outbound. This is absolute: even a stale
        // stored Xray choice (or malformed legacy raw field) must not route it into Xray.
        listOfNotNull(proxy, proxy2).any { it.type == ProxyProfile.TYPE_OPENVPN || it.type == ProxyProfile.TYPE_SSTP } -> ProxyCore.SingBox
        // A full raw Xray config can only be run by xray-core, regardless of the stored choice.
        !proxy?.rawXrayConfig.isNullOrBlank() -> ProxyCore.Xray
        // Explicit per-location override beats the global default.
        core != ProxyCore.Auto -> core
        // xhttp/splithttp can only be served by xray-core.
        proxy?.requiresXray() == true -> ProxyCore.Xray
        // App-wide engine preference (ranks below the per-location setting).
        globalCore != ProxyCore.Auto -> globalCore
        else -> ProxyCore.SingBox
    }

    /**
     * The VK-TURN exit artifact required by the chosen [VkTurnConfig.outbound] is present. The exit
     * lives in [proxy] but in DIFFERENT fields per outbound, so a single `rawOutbound` check wrongly
     * rejected the proxy/AmneziaWG exits (rawOutbound is only set for plain WireGuard) — that made a
     * "Proxy (tcp) + bonding" VK-TURN location fail isStorable and VANISH on save.
     */
    /** A VK-TURN location that lacks nothing but the user's VK call link (the panel may leave it out): connecting asks for it. */
    fun needsVkLink(vkAuthorized: Boolean = false): Boolean = engine == EngineType.VkTurn &&
        vkturn?.let {
            it.isStorable() &&
                !it.usesTurnable() &&
                !it.canAutoCreateVkCall(vkAuthorized) &&
                it.vkLink.isBlank()
        } == true && vkTurnExitPresent()

    private fun vkTurnExitPresent(): Boolean = when {
        // WDTT connects purely by the wdtt-server IP[:port]; the WireGuard config is fetched FROM the
        // server at runtime (GETCONF/OnConfig), so no stored exit artifact is required here.
        vkturn?.usesWdtt() == true -> true
        vkturn?.usesCsqtt() == true -> true // same: the server hands over the tunnel address (TUNCONF)
        else -> vkTurnExitPresentFreeturn()
    }

    private fun vkTurnExitPresentFreeturn(): Boolean = when (vkturn?.outbound) {
        // TCP proxy exit (vless/vmess/trojan/ss) dialled through the freeturn tcp listener — a normal
        // ProxyProfile (server/uuid/…), NOT a rawOutbound blob.
        VkTurnConfig.OUTBOUND_PROXY -> proxy?.isComplete() == true
        // AmneziaWG exit keeps its wg-quick INI in awgConfig (not rawOutbound).
        VkTurnConfig.OUTBOUND_AMNEZIAWG -> !proxy?.awgConfig.isNullOrBlank()
        // Plain WireGuard exit: the sing-box outbound JSON in rawOutbound.
        else -> !proxy?.rawOutbound.isNullOrBlank()
    }

    /** True when this config has everything its [engine] needs to connect. */
    fun isComplete(vkAuthorized: Boolean = false): Boolean = when (engine) {
        // olcRTC needs a room id + key.
        EngineType.Stealth -> id.isNotBlank() && key.isNotBlank()
        // sing-box needs a valid main proxy server (always the primary outbound). [proxy2] is optional.
        EngineType.Standard -> proxy?.isComplete() == true
        // Chain needs the olcRTC stealth tunnel plus a valid main proxy. [proxy2] is optional.
        EngineType.Chain -> proxy?.isComplete() == true && id.isNotBlank() && key.isNotBlank()
        // VK-TURN needs the freeturn link, the per-client VK call link (unless auto-created) and the chosen exit artifact.
        EngineType.VkTurn -> vkturn?.isComplete(vkAuthorized) == true && vkTurnExitPresent()
        // MasterDNS needs the tunnel domain(s), the shared encryption key and at least one resolver.
        EngineType.MasterDns -> masterDns?.isComplete() == true
        // OpenFlux needs the carrier's coordinates: the Yandex Docs URL, or the MAX token + callee id.
        EngineType.OpenFlux -> openFlux?.isComplete() == true
        EngineType.Snolc -> snolc?.isComplete() == true
        EngineType.Zapret -> true
    }

    /**
     * True when this config has enough to persist in the location list. Matches
     * [isComplete] for every engine except VK-TURN, where the per-client VK call
     * link is filled in after import, so the location is kept (and shown) without it.
     */
    fun isStorable(): Boolean = when (engine) {
        EngineType.VkTurn -> vkturn?.isStorable() == true && vkTurnExitPresent()
        else -> isComplete()
    }

    /**
     * Identity used to detect duplicate locations: the connection-defining fields only. The display
     * [name] AND the proxy display [ProxyProfile.tag] are blanked, because the same server is commonly
     * saved under different names/remarks (e.g. imported twice with a different label) — those are
     * still duplicates. Suitable as a map/set key — all nested types are value (data) classes, so
     * structural equality holds.
     */
    fun dedupKey(): LocationConfig {
        val n = normalized()
        return n.copy(
            name = "",
            proxy = n.proxy?.dedupNormalized(),
            proxy2 = n.proxy2?.dedupNormalized()
        )
    }

    fun displayName(): String = name.ifBlank { id }

    fun providerName(): String = providerDisplayName(bypassProvider)

    fun transportName(): String = transportDisplayName(transport)

    private fun optionInt(key: String): Int? = transportOptions[key]?.trim()?.toIntOrNull()

    /** seichannel settings: the URI's payload over the olcRTC defaults (docs/settings.md). */
    fun seiOptions(): SeiOptions = SeiOptions(
        fps = (optionInt("fps") ?: SeiOptions.DEFAULT_FPS).coerceIn(1, 120),
        batch = (optionInt("batch") ?: SeiOptions.DEFAULT_BATCH).coerceAtLeast(1),
        fragmentSize = (optionInt("frag") ?: SeiOptions.DEFAULT_FRAGMENT).coerceAtLeast(1),
        ackTimeoutMs = (optionInt("ack-ms") ?: SeiOptions.DEFAULT_ACK_MS).coerceAtLeast(1),
    )

    /** videochannel settings: the URI's payload over the olcRTC defaults (docs/settings.md). */
    fun videoOptions(): VideoOptions {
        val codec = transportOptions["video-codec"]?.trim()?.lowercase()
            ?.takeIf { it == VideoOptions.CODEC_QRCODE || it == VideoOptions.CODEC_TILE }
            ?: VideoOptions.CODEC_QRCODE
        // The tile codec only runs at exactly 1080x1080 — the core rejects anything else.
        val tile = codec == VideoOptions.CODEC_TILE
        return VideoOptions(
            width = if (tile) 1080 else (optionInt("video-w") ?: VideoOptions.DEFAULT_WIDTH).coerceAtLeast(1),
            height = if (tile) 1080 else (optionInt("video-h") ?: VideoOptions.DEFAULT_HEIGHT).coerceAtLeast(1),
            fps = (optionInt("video-fps") ?: VideoOptions.DEFAULT_FPS).coerceIn(1, 120),
            qrSize = (optionInt("video-qr-size") ?: 0).coerceAtLeast(0),
            qrRecovery = transportOptions["video-qr-recovery"]?.trim()?.lowercase()
                ?.takeIf { it in VideoOptions.QR_RECOVERY_LEVELS } ?: "low",
            codec = codec,
            tileModule = (optionInt("video-tile-module") ?: 4).coerceIn(1, 270),
            tileRs = (optionInt("video-tile-rs") ?: 0).coerceIn(0, 200),
        )
    }

    companion object {
        /** SaluteJazz (Sber): имя провайдера в ядре — `salutejazz`; старое `jazz` из сохранённых локаций приводится к нему. */
        const val PROVIDER_JAZZ = "salutejazz"
        const val PROVIDER_TELEMOST = "telemost"
        /** WB Stream теперь требует токен аккаунта (гости комнаты не создают) — оставлен для старых локаций, по умолчанию не предлагается. */
        const val PROVIDER_WB_STREAM = "wbstream"
        const val PROVIDER_JITSI = "jitsi"
        const val PROVIDER_VK_CALLS = "vkcalls"
        const val PROVIDER_MTS_LINK = "mtslink"
        const val PROVIDER_DION = "dion"
        const val PROVIDER_KTALK = "ktalk"
        const val DEFAULT_BYPASS_PROVIDER = PROVIDER_MTS_LINK

        const val TRANSPORT_DATACHANNEL = "datachannel"
        const val TRANSPORT_VP8CHANNEL = "vp8channel"
        const val TRANSPORT_SEICHANNEL = "seichannel"
        const val TRANSPORT_VIDEOCHANNEL = "videochannel"
        const val DEFAULT_TRANSPORT = TRANSPORT_VP8CHANNEL

        const val DEFAULT_VP8_FPS = 60
        const val DEFAULT_VP8_BATCH = 64

        /** Local port the freeturn client raises; must match the Endpoint baked into the WG config. */
        const val DEFAULT_FREETURN_PORT = 9000
        /** Max ADDITIONAL multi-room rooms (so up to MAX_EXTRA_ROOMS+1 = 5 rooms run at once). */
        const val MAX_EXTRA_ROOMS = 4

        /** Default server-side bond reassembler port (must match the bond-server on the olcRTC host). */
        const val DEFAULT_BOND_PORT = 7700

        val supportedBypassProviders = listOf(
            PROVIDER_MTS_LINK,
            PROVIDER_DION,
            PROVIDER_KTALK,
            PROVIDER_VK_CALLS,
            PROVIDER_JAZZ,
            PROVIDER_TELEMOST,
            PROVIDER_WB_STREAM,
            PROVIDER_JITSI
        )

        val supportedTransports = listOf(
            TRANSPORT_DATACHANNEL,
            TRANSPORT_VP8CHANNEL,
            TRANSPORT_SEICHANNEL,
            TRANSPORT_VIDEOCHANNEL
        )

        /**
         * Транспорты ядро olcRTC регистрирует ГЛОБАЛЬНО, провайдер авторизации к ним отношения не
         * имеет — доступны все и каждому. Порядок здесь = «лучшее первым» по матрице
         * `docs/settings.md`, то есть ПОДСКАЗКА, а не запрет: панель (olcrtc-inbound) давно даёт
         * выбирать любую пару, и сервер спокойно ставится, например, в telemost+datachannel.
         * Раньше клиент вырезал такие пары из списка, и поднятый на VPS сервер было нечем открыть.
         */
        fun supportedTransportsForProvider(provider: String): List<String> {
            return when (normalizeProvider(provider)) {
                PROVIDER_TELEMOST ->
                    listOf(TRANSPORT_VP8CHANNEL, TRANSPORT_VIDEOCHANNEL, TRANSPORT_SEICHANNEL, TRANSPORT_DATACHANNEL)
                PROVIDER_WB_STREAM ->
                    listOf(TRANSPORT_VP8CHANNEL, TRANSPORT_SEICHANNEL, TRANSPORT_VIDEOCHANNEL, TRANSPORT_DATACHANNEL)
                PROVIDER_JITSI ->
                    listOf(TRANSPORT_DATACHANNEL, TRANSPORT_VP8CHANNEL, TRANSPORT_SEICHANNEL, TRANSPORT_VIDEOCHANNEL)
                // Эти сервисы пропускают не всё (docs/about.md ядра): у SaluteJazz и Kontur Talk только
                // data-каналы, у MTS Link, DION и VK Calls SFU не мостит произвольный data-канал — тоннель едет видеотреками.
                PROVIDER_JAZZ -> listOf(TRANSPORT_DATACHANNEL)
                PROVIDER_KTALK -> listOf(TRANSPORT_DATACHANNEL)
                PROVIDER_MTS_LINK -> listOf(TRANSPORT_VP8CHANNEL)
                PROVIDER_DION -> listOf(TRANSPORT_VP8CHANNEL)
                PROVIDER_VK_CALLS ->
                    listOf(TRANSPORT_VP8CHANNEL, TRANSPORT_SEICHANNEL, TRANSPORT_VIDEOCHANNEL)
                else -> supportedTransports
            }
        }

        fun normalizeProvider(value: String): String {
            return when (value.trim().lowercase()) {
                PROVIDER_JAZZ, "jazz", "sberjazz", "sber_jazz" -> PROVIDER_JAZZ
                PROVIDER_VK_CALLS, "vk", "vk_calls", "vk-calls" -> PROVIDER_VK_CALLS
                PROVIDER_MTS_LINK, "mts", "mts_link", "mts-link" -> PROVIDER_MTS_LINK
                PROVIDER_DION, "dion.vc" -> PROVIDER_DION
                PROVIDER_KTALK, "kontur", "kontur_talk", "kontur-talk", "konturtalk", "tolk" -> PROVIDER_KTALK
                PROVIDER_TELEMOST, "yandex", "yandex_telemost" -> PROVIDER_TELEMOST
                PROVIDER_WB_STREAM, "wbstream", "wb-stream", "wildberries" -> PROVIDER_WB_STREAM
                PROVIDER_JITSI, "jitsi-meet", "jitsi_meet", "meet" -> PROVIDER_JITSI
                else -> DEFAULT_BYPASS_PROVIDER
            }
        }

        /** The transport a name stands for, whatever the provider supports. */
        private fun canonicalTransport(value: String): String = when (value.trim().lowercase()) {
            TRANSPORT_DATACHANNEL, "data", "dc" -> TRANSPORT_DATACHANNEL
            TRANSPORT_VP8CHANNEL, "vp8", "video_vp8", "video-vp8" -> TRANSPORT_VP8CHANNEL
            TRANSPORT_SEICHANNEL, "sei", "sei_channel", "sei-channel", "h264_sei" -> TRANSPORT_SEICHANNEL
            TRANSPORT_VIDEOCHANNEL, "video", "video_channel", "video-channel" -> TRANSPORT_VIDEOCHANNEL
            else -> DEFAULT_TRANSPORT
        }

        fun normalizeTransport(value: String, provider: String = DEFAULT_BYPASS_PROVIDER): String {
            val normalized = canonicalTransport(value)
            val supported = supportedTransportsForProvider(provider)
            return normalized.takeIf { it in supported }
                ?: supported.firstOrNull()
                ?: DEFAULT_TRANSPORT
        }

        fun providerDisplayName(provider: String): String {
            return when (normalizeProvider(provider)) {
                PROVIDER_JAZZ -> "Jazz"
                PROVIDER_TELEMOST -> "Telemost"
                PROVIDER_WB_STREAM -> "WB Stream"
                PROVIDER_JITSI -> "Jitsi"
                PROVIDER_VK_CALLS -> "VK Calls"
                PROVIDER_MTS_LINK -> "MTS Link"
                PROVIDER_DION -> "DION"
                PROVIDER_KTALK -> "Kontur Talk"
                else -> "MTS Link"
            }
        }

        fun transportDisplayName(transport: String): String {
            // Not normalizeTransport(): without a provider it falls back to MTS Link, which only has VP8.
            return when (canonicalTransport(transport)) {
                TRANSPORT_DATACHANNEL -> "DataChannel"
                TRANSPORT_VP8CHANNEL -> "VP8"
                TRANSPORT_SEICHANNEL -> "SEI"
                TRANSPORT_VIDEOCHANNEL -> "Video"
                else -> "VP8"
            }
        }

        fun sanitizeVp8Fps(value: Int): Int = value.coerceIn(1, 120)

        fun sanitizeVp8Batch(value: Int): Int = value.coerceIn(1, 64)

        /** Lower-cased keys, trimmed values, no blanks — the payload of a `<key=value&…>` block. */
        fun normalizeTransportOptions(options: Map<String, String>): Map<String, String> =
            options.entries
                .map { (k, v) -> k.trim().lowercase() to v.trim() }
                .filter { (k, v) -> k.isNotEmpty() && v.isNotEmpty() }
                .toMap()
    }
}

/** seichannel parameters handed to the olcRTC core (`sei.*` in its YAML). */
data class SeiOptions(val fps: Int, val batch: Int, val fragmentSize: Int, val ackTimeoutMs: Int) {
    companion object {
        // 60 like this app's VP8 default (and what the desktop always sent); olcRTC's own default is 30.
        const val DEFAULT_FPS = 60
        const val DEFAULT_BATCH = 64
        const val DEFAULT_FRAGMENT = 900
        const val DEFAULT_ACK_MS = 2000
    }
}

/** videochannel parameters handed to the olcRTC core (`video.*` in its YAML). */
data class VideoOptions(
    val width: Int,
    val height: Int,
    val fps: Int,
    val qrSize: Int,
    val qrRecovery: String,
    val codec: String,
    val tileModule: Int,
    val tileRs: Int,
) {
    companion object {
        const val CODEC_QRCODE = "qrcode"
        const val CODEC_TILE = "tile"
        const val DEFAULT_WIDTH = 1920
        const val DEFAULT_HEIGHT = 1080
        const val DEFAULT_FPS = 30
        val QR_RECOVERY_LEVELS = setOf("low", "medium", "high", "highest")
    }
}

@Serializable
data class Vp8TransportConfig(
    val fps: Int = LocationConfig.DEFAULT_VP8_FPS,
    val batch: Int = LocationConfig.DEFAULT_VP8_BATCH
) {
    fun normalized(): Vp8TransportConfig {
        return copy(
            fps = LocationConfig.sanitizeVp8Fps(fps),
            batch = LocationConfig.sanitizeVp8Batch(batch)
        )
    }

    companion object {
        fun from(config: LocationConfig): Vp8TransportConfig {
            return Vp8TransportConfig(config.vp8Fps, config.vp8Batch).normalized()
        }
    }
}

@Serializable(with = LocationTransportConfigSerializer::class)
data class LocationTransportConfig(
    val type: String = LocationConfig.DEFAULT_TRANSPORT,
    val vp8: Vp8TransportConfig? = null,
    /** See [LocationConfig.transportOptions]. */
    val options: Map<String, String> = emptyMap()
) {
    fun normalized(provider: String): LocationTransportConfig {
        val normalizedType = LocationConfig.normalizeTransport(type, provider)
        return copy(
            type = normalizedType,
            vp8 = if (normalizedType == LocationConfig.TRANSPORT_VP8CHANNEL) {
                (vp8 ?: Vp8TransportConfig()).normalized()
            } else {
                null
            }
        )
    }

    companion object {
        fun from(config: LocationConfig): LocationTransportConfig {
            val normalized = config.normalized()
            return LocationTransportConfig(
                type = normalized.transport,
                vp8 = if (normalized.transport == LocationConfig.TRANSPORT_VP8CHANNEL) {
                    Vp8TransportConfig.from(normalized)
                } else {
                    null
                },
                options = normalized.transportOptions
            )
        }
    }
}

@Serializable
private data class LocationTransportConfigSurrogate(
    val type: String = LocationConfig.DEFAULT_TRANSPORT,
    val vp8: Vp8TransportConfig? = null,
    val options: Map<String, String> = emptyMap()
)

object LocationTransportConfigSerializer : KSerializer<LocationTransportConfig> {
    override val descriptor: SerialDescriptor = LocationTransportConfigSurrogate.serializer().descriptor

    override fun deserialize(decoder: Decoder): LocationTransportConfig {
        val jsonDecoder = decoder as? JsonDecoder ?: return LocationTransportConfig()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> LocationTransportConfig(type = element.contentOrNull.orEmpty())
            is JsonObject -> {
                val surrogate = jsonDecoder.json.decodeFromJsonElement(
                    LocationTransportConfigSurrogate.serializer(),
                    element
                )
                LocationTransportConfig(
                    type = surrogate.type,
                    vp8 = surrogate.vp8,
                    options = surrogate.options
                )
            }
            else -> LocationTransportConfig()
        }
    }

    override fun serialize(encoder: Encoder, value: LocationTransportConfig) {
        val jsonEncoder = encoder as? JsonEncoder
        val surrogate = LocationTransportConfigSurrogate(
            type = value.type,
            vp8 = value.vp8,
            options = value.options
        )
        if (jsonEncoder != null) {
            jsonEncoder.encodeJsonElement(
                jsonEncoder.json.encodeToJsonElement(
                    LocationTransportConfigSurrogate.serializer(),
                    surrogate
                )
            )
        } else {
            encoder.encodeSerializableValue(LocationTransportConfigSurrogate.serializer(), surrogate)
        }
    }
}

@Serializable
data class LocationEndpointConfig(
    @SerialName("room_id")
    val roomId: String = "",
    val key: String = "",
    @SerialName("client_id")
    val legacyClientId: String? = null
)

@Serializable
data class SubscriptionMetadata(
    val name: String? = null,
    val update: String? = null,
    val refresh: String? = null,
    val color: String? = null,
    val icon: String? = null,
    val used: String? = null,
    val available: String? = null,
    @SerialName("update_interval_hours")
    val updateIntervalHours: Int? = null,
    @SerialName("last_refresh_at_epoch_ms")
    val lastRefreshAtEpochMs: Long? = null,
    /**
     * Subscription expiry as wall-clock epoch-ms, parsed from the panel response (`user.expiresAt`
     * ISO date in the body, or the `expire=<unix>` field of the `subscription-userinfo` header).
     * Drives the "end date" / days-left shown on the subscription group. Null when the panel doesn't
     * report one (or it's unlimited).
     */
    @SerialName("expires_at_epoch_ms")
    val expiresAtEpochMs: Long? = null,
    /**
     * Wall-clock epoch-ms of the last refresh ATTEMPT (success or failure), distinct from
     * [lastRefreshAtEpochMs] (last SUCCESS, shown as "last updated"). The due-check schedules the next
     * attempt off this, so a failed fetch is retried only after the update interval elapses again —
     * "retry after the hours indicated" — instead of hammering a down panel every poll.
     */
    @SerialName("last_attempt_at_epoch_ms")
    val lastAttemptAtEpochMs: Long? = null,
    /**
     * Per-subscription auto-update switch. When false, the periodic/launch due-check skips this
     * subscription entirely (a manual refresh still works). Defaults to true so existing
     * subscriptions keep auto-updating.
     */
    @SerialName("auto_update_enabled")
    val autoUpdateEnabled: Boolean = true,
    /**
     * Support link the panel advertises (Remnawave `support-url` header). Shown as a "support"
     * action on the subscription so the user can reach the panel operator. Null when absent.
     */
    @SerialName("support_url")
    val supportUrl: String? = null,
    /**
     * The panel's subscription web page (Remnawave `profile-web-page-url` header) — the human page
     * where the user manages the subscription / sees plans. Opened in a browser. Null when absent.
     */
    @SerialName("web_page_url")
    val webPageUrl: String? = null,
    /**
     * Subscription icon: image URL the panel advertises in the `profile-icon` response header
     * (set via Remnawave custom response headers). Shown left of the subscription name. Null when absent.
     */
    @SerialName("icon_url")
    val iconUrl: String? = null,
    /**
     * Announcement / notice the panel broadcasts (Remnawave `announce` header, may be `base64:`).
     * Shown to the user on the subscription. Null when absent.
     */
    @SerialName("announce")
    val announce: String? = null,
    /**
     * Provider ID (Happ/Remnawave `providerid` response header) — a tracking identifier the panel
     * attaches to the subscription. Stored and reported daily to the Happ provider-check endpoint, the
     * same behaviour as Happ. Null when the panel doesn't set it.
     */
    @SerialName("provider_id")
    val providerId: String? = null,
    /**
     * Name the USER gave this subscription. Shown instead of the panel's [name] but kept apart from
     * it: [name] feeds the group key (folders, pinning) and is overwritten by every refresh, so
     * renaming it in place would both break grouping and be undone by the next update.
     */
    @SerialName("custom_name")
    val customName: String? = null,
    /**
     * Share link of a cascade (second proxy) the USER set for the whole subscription. It is written into
     * [LocationConfig.proxy2] of every server, and re-applied after each refresh — a refresh rebuilds the
     * servers from the panel, which knows nothing about it.
     */
    @SerialName("cascade_link")
    val cascadeLink: String? = null,
    @SerialName("manual_order")
    val manualOrder: Boolean = false
) {
    fun normalized(): SubscriptionMetadata {
        return copy(
            name = name.cleanMetadataValue(),
            update = update.cleanMetadataValue(),
            refresh = refresh.cleanMetadataValue(),
            color = color.cleanMetadataValue(),
            icon = icon.cleanMetadataValue(),
            used = used.cleanMetadataValue(),
            available = available.cleanMetadataValue(),
            updateIntervalHours = updateIntervalHours?.coerceIn(MIN_UPDATE_INTERVAL_HOURS, MAX_UPDATE_INTERVAL_HOURS),
            lastRefreshAtEpochMs = lastRefreshAtEpochMs?.takeIf { it > 0 },
            expiresAtEpochMs = expiresAtEpochMs?.takeIf { it > 0 },
            lastAttemptAtEpochMs = lastAttemptAtEpochMs?.takeIf { it > 0 },
            supportUrl = supportUrl.cleanMetadataValue(),
            webPageUrl = webPageUrl.cleanMetadataValue(),
            iconUrl = iconUrl.cleanMetadataValue(),
            announce = announce.cleanMetadataValue(),
            providerId = providerId.cleanMetadataValue(),
            customName = customName.cleanMetadataValue(),
            cascadeLink = cascadeLink.cleanMetadataValue()
        )
    }

    fun isEmpty(): Boolean {
        return name.isNullOrBlank() &&
                update.isNullOrBlank() &&
                refresh.isNullOrBlank() &&
                color.isNullOrBlank() &&
                icon.isNullOrBlank() &&
                used.isNullOrBlank() &&
                available.isNullOrBlank() &&
                updateIntervalHours == null &&
                lastRefreshAtEpochMs == null &&
                expiresAtEpochMs == null &&
                lastAttemptAtEpochMs == null &&
                autoUpdateEnabled &&
                supportUrl.isNullOrBlank() &&
                webPageUrl.isNullOrBlank() &&
                iconUrl.isNullOrBlank() &&
                announce.isNullOrBlank() &&
                providerId.isNullOrBlank() &&
                cascadeLink.isNullOrBlank() &&
                !manualOrder
    }

    companion object {
        const val DEFAULT_UPDATE_INTERVAL_HOURS = 24
        const val MIN_UPDATE_INTERVAL_HOURS = 1
        const val MAX_UPDATE_INTERVAL_HOURS = 720
    }
}

@Serializable
data class LockedVkSettingsOverride(
    @SerialName("vk_auto_create_call")
    val vkAutoCreateCall: Boolean? = null,
    @SerialName("wdtt_auth_mode")
    val wdttAuthMode: String? = null,
    @SerialName("wdtt_raw_mode")
    val wdttRawMode: Boolean? = null,
    @SerialName("wdtt_obfs_video")
    val wdttObfsVideo: Boolean? = null,
    @SerialName("wdtt_turn_tcp")
    val wdttTurnTcp: Boolean? = null,
    @SerialName("auto_captcha")
    val autoCaptcha: Boolean? = null,
    val streams: Int? = null,
) {
    fun applyTo(vk: VkTurnConfig): VkTurnConfig {
        val nextWdtt = vk.wdttPlus.let { p ->
            var updated = p
            wdttAuthMode?.let { updated = updated.copy(authMode = it) }
            wdttRawMode?.let { updated = updated.copy(rawMode = it) }
            wdttObfsVideo?.let {
                updated = updated.copy(
                    obfsVideo = it,
                    obfsMode = if (it) "video" else "audio"
                )
            }
            wdttTurnTcp?.let { updated = updated.copy(rtNetworkMode = it) }
            updated
        }
        return vk.copy(
            vkAutoCreateCall = vkAutoCreateCall ?: vk.vkAutoCreateCall,
            autoCaptcha = autoCaptcha ?: vk.autoCaptcha,
            streams = streams ?: vk.streams,
            wdttPlus = nextWdtt,
        )
    }
}

@Serializable
data class LocationMetadata(
    val name: String? = null,
    val color: String? = null,
    val icon: String? = null,
    val used: String? = null,
    val available: String? = null,
    val ip: String? = null,
    val comment: String? = null,
    val mimo: String? = null,
    val subscription: SubscriptionMetadata? = null,
    /** Pinned by the user: a pinned free server survives the next free-servers search (see saveSelectedFreeServers). */
    val pinned: Boolean = false,
    /** From an encrypted subscription: the app shows no address, token or key of this location and does not share or export it. */
    val locked: Boolean = false,
    /** VK call links the user typed for a locked VK-TURN location; kept over subscription refreshes. */
    @SerialName("vk_link_override")
    val vkLinkOverride: String? = null,
    /** Client-side VK-TURN toggles (auto-call, VK Teams mode, raw mode, etc.) for a locked location. */
    @SerialName("vk_settings_override")
    val vkSettingsOverride: LockedVkSettingsOverride? = null
) {
    fun normalized(): LocationMetadata {
        val normalizedSubscription = subscription
            ?.normalized()
            ?.takeUnless { it.isEmpty() }
        return copy(
            name = name.cleanMetadataValue(),
            color = color.cleanMetadataValue(),
            icon = icon.cleanMetadataValue(),
            used = used.cleanMetadataValue(),
            available = available.cleanMetadataValue(),
            ip = ip.cleanMetadataValue(),
            comment = comment.cleanMetadataValue(),
            mimo = mimo.cleanMetadataValue(),
            vkLinkOverride = vkLinkOverride.cleanMetadataValue(),
            subscription = normalizedSubscription
        )
    }

    fun isEmpty(): Boolean {
        return name.isNullOrBlank() &&
                color.isNullOrBlank() &&
                icon.isNullOrBlank() &&
                used.isNullOrBlank() &&
                available.isNullOrBlank() &&
                ip.isNullOrBlank() &&
                comment.isNullOrBlank() &&
                mimo.isNullOrBlank() &&
                !pinned &&
                !locked &&
                vkLinkOverride.isNullOrBlank() &&
                vkSettingsOverride == null &&
                (subscription == null || subscription.isEmpty())
    }
}

@Serializable
data class LocationEntry(
    @SerialName("storage_id")
    val storageId: String,
    val name: String = "",
    /** Display-only description (e.g. subscription `meta.serverDescription`). See [LocationConfig.description]. */
    val description: String = "",
    @SerialName("subscription_url")
    val subscriptionUrl: String? = null,
    val endpoint: LocationEndpointConfig? = null,
    val engine: EngineType? = null,
    val proxy: ProxyProfile? = null,
    /** Optional second proxy chained on top of [proxy] (cascade). See [LocationConfig.proxy2]. */
    @SerialName("proxy2")
    val proxy2: ProxyProfile? = null,
    @SerialName("warp_enabled")
    val warpEnabled: Boolean = false,
    @SerialName("warp_mode")
    val warpMode: WarpMode = WarpMode.Client,
    @SerialName("warp_protocol")
    val warpProtocol: WarpProtocol = WarpProtocol.Awg,
    /** Vestigial; the main proxy is always applied now. Kept for back-compat parsing. */
    @SerialName("proxy_enabled")
    val proxyEnabled: Boolean = true,
    val core: ProxyCore? = null,
    val vkturn: VkTurnConfig? = null,
    @SerialName("masterdns")
    val masterDns: MasterDnsConfig? = null,
    @SerialName("openflux")
    val openFlux: OpenFluxConfig? = null,
    @SerialName("snolc")
    val snolc: SnolcConfig? = null,
    /** Zapret DPI-bypass settings for [EngineType.Zapret]. Null for other engines. */
    @SerialName("zapret")
    val zapret: ZapretConfig? = null,
    val advanced: AdvancedCoreConfig? = null,
    @SerialName("fake_dns")
    val fakeDns: FakeDnsSpec? = null,
    @SerialName("routing_profile_id")
    val routingProfileId: String? = null,
    @SerialName("auth_provider")
    val authProvider: String? = null,
    @SerialName("carrier")
    val legacyCarrier: String? = null,
    val transport: LocationTransportConfig? = null,
    val metadata: LocationMetadata? = null,
    @SerialName("subscriptionUrl")
    val legacySubscriptionUrl: String? = null,
    @SerialName("id")
    val legacyId: String? = null,
    @SerialName("room_id")
    val legacyRoomId: String? = null,
    @SerialName("server")
    val legacyServer: String? = null,
    @SerialName("client_id")
    val legacyClientId: String? = null,
    @SerialName("clientId")
    val legacyClientIdCamel: String? = null,
    @SerialName("key")
    val legacyKey: String? = null,
    @SerialName("password")
    val legacyPassword: String? = null,
    @SerialName("bypass_provider")
    val legacyBypassProvider: String? = null,
    @SerialName("bypassProvider")
    val legacyBypassProviderCamel: String? = null,
    @SerialName("provider")
    val legacyProvider: String? = null,
    @SerialName("vp8_fps")
    val legacyVp8Fps: Int? = null,
    @SerialName("vp8Fps")
    val legacyVp8FpsCamel: Int? = null,
    @SerialName("vp8_batch")
    val legacyVp8Batch: Int? = null,
    @SerialName("vp8Batch")
    val legacyVp8BatchCamel: Int? = null,
    @SerialName("multi_room")
    val multiRoomEnabled: Boolean = false,
    @SerialName("extra_rooms")
    val extraRooms: List<ExtraRoom> = emptyList(),
    @SerialName("multi_room_bond")
    val multiRoomBond: Boolean = false,
    @SerialName("bond_port")
    val bondPort: Int = 0
) {
    val location: LocationConfig
        get() {
            val provider = firstNotBlank(
                authProvider,
                legacyCarrier,
                legacyBypassProvider,
                legacyBypassProviderCamel,
                legacyProvider
            )
            val transportConfig = transport ?: LocationTransportConfig()
            val vp8Options = transportConfig.vp8
            return LocationConfig(
                name = name,
                description = description,
                id = firstNotBlank(endpoint?.roomId, legacyId, legacyRoomId, legacyServer),
                key = firstNotBlank(endpoint?.key, legacyKey, legacyPassword),
                bypassProvider = provider,
                transport = transportConfig.type,
                vp8Fps = vp8Options?.fps
                    ?: legacyVp8Fps
                    ?: legacyVp8FpsCamel
                    ?: LocationConfig.DEFAULT_VP8_FPS,
                vp8Batch = vp8Options?.batch
                    ?: legacyVp8Batch
                    ?: legacyVp8BatchCamel
                    ?: LocationConfig.DEFAULT_VP8_BATCH,
                transportOptions = transportConfig.options,
                engine = engine ?: EngineType.Stealth,
                proxy = proxy,
                proxy2 = proxy2,
                warpEnabled = warpEnabled,
                warpMode = warpMode,
            warpProtocol = warpProtocol,
                proxyEnabled = proxyEnabled,
                core = core ?: ProxyCore.Auto,
                vkturn = vkturn,
                masterDns = masterDns,
                openFlux = openFlux,
                snolc = snolc,
                zapret = zapret,
                advanced = advanced,
                fakeDns = fakeDns,
                routingProfileId = routingProfileId.orEmpty(),
                multiRoomEnabled = multiRoomEnabled,
                extraRooms = extraRooms,
                multiRoomBond = multiRoomBond,
                bondPort = bondPort,
            ).normalized()
        }

    val bypassProvider: String
        get() = location.bypassProvider

    fun normalized(): LocationEntry {
        val config = location
        return LocationEntry(
            storageId = storageId.trim(),
            name = config.name,
            description = config.description,
            subscriptionUrl = firstNotBlank(subscriptionUrl, legacySubscriptionUrl).ifBlank { null },
            endpoint = LocationEndpointConfig(
                roomId = config.id,
                key = config.key
            ),
            engine = config.engine,
            proxy = config.proxy,
            proxy2 = config.proxy2,
            warpEnabled = config.warpEnabled,
            warpMode = config.warpMode,
            warpProtocol = config.warpProtocol,
            proxyEnabled = config.proxyEnabled,
            core = config.core,
            vkturn = config.vkturn,
            masterDns = config.masterDns,
            openFlux = config.openFlux,
            snolc = config.snolc,
            zapret = config.zapret,
            advanced = config.advanced,
            fakeDns = config.fakeDns,
            routingProfileId = config.routingProfileId.ifBlank { null },
            authProvider = config.bypassProvider,
            transport = LocationTransportConfig.from(config),
            multiRoomEnabled = config.multiRoomEnabled,
            extraRooms = config.extraRooms,
            multiRoomBond = config.multiRoomBond,
            bondPort = config.bondPort,
            metadata = metadata
                ?.normalized()
                ?.takeUnless { it.isEmpty() }
        )
    }

    companion object {
        fun from(
            storageId: String,
            location: LocationConfig,
            subscriptionUrl: String? = null,
            metadata: LocationMetadata? = null
        ): LocationEntry {
            val config = location.normalized()
            return LocationEntry(
                storageId = storageId,
                name = config.name,
                description = config.description,
                subscriptionUrl = subscriptionUrl,
                endpoint = LocationEndpointConfig(
                    roomId = config.id,
                    key = config.key
                ),
                engine = config.engine,
                proxy = config.proxy,
                proxy2 = config.proxy2,
                warpEnabled = config.warpEnabled,
                warpMode = config.warpMode,
            warpProtocol = config.warpProtocol,
                proxyEnabled = config.proxyEnabled,
                core = config.core,
                vkturn = config.vkturn,
                masterDns = config.masterDns,
                openFlux = config.openFlux,
                snolc = config.snolc,
            zapret = config.zapret,
                advanced = config.advanced,
                fakeDns = config.fakeDns,
                routingProfileId = config.routingProfileId.ifBlank { null },
                authProvider = config.bypassProvider,
                transport = LocationTransportConfig.from(config),
                multiRoomEnabled = config.multiRoomEnabled,
                extraRooms = config.extraRooms,
                multiRoomBond = config.multiRoomBond,
                bondPort = config.bondPort,
                metadata = metadata
            ).normalized()
        }

        private fun firstNotBlank(vararg values: String?): String {
            return values.firstOrNull { !it.isNullOrBlank() } ?: ""
        }
    }
}

private fun String?.cleanMetadataValue(): String? {
    return this?.trim()?.takeIf { it.isNotEmpty() }
}

@Serializable
data class LocationBundleV4(
    val version: Int = 5,
    @SerialName("active_location_id")
    val activeLocationId: String? = null,
    val locations: List<LocationEntry> = emptyList()
) {
    fun normalized(): LocationBundleV4 {
        val normalizedLocations = locations
            .map { it.normalized() }
            .filter { it.storageId.isNotBlank() && it.location.isStorable() }
            .distinctBy { it.storageId }

        val active = activeLocationId
            ?.takeIf { id -> normalizedLocations.any { it.storageId == id } }
            ?: normalizedLocations.firstOrNull()?.storageId

        return copy(
            version = CURRENT_VERSION,
            activeLocationId = active,
            locations = normalizedLocations
        )
    }

    companion object {
        const val CURRENT_VERSION = 5
    }
}
