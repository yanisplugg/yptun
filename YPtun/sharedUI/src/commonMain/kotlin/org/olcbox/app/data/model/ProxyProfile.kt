package org.olcbox.app.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Engine that backs the local SOCKS5 listener consumed by the TUN bridge.
 *
 * - [Stealth] uses the olcRTC core (carrier/room/key), the original olcbox behaviour.
 * - [Standard] uses sing-box with a single proxy outbound (e.g. VLESS).
 * - [Chain] runs sing-box whose outbound dials through olcRTC's SOCKS, i.e. a
 *   normal proxy wrapped inside the WebRTC stealth tunnel.
 * - [VkTurn] runs the free-turn-proxy client (a local WireGuard entry listener
 *   tunnelling through VK TURN) and sing-box with a WireGuard outbound pointed
 *   at that local listener — the panel's VK-TURN inbound consumed on the client.
 * - [MasterDns] runs the MasterDnsVPN client (github.com/masterking32/MasterDnsVPN): a DNS
 *   tunnel with a custom ARQ transport, several resolvers at once and packet duplication.
 *   It serves a local SOCKS5 whose traffic rides inside ordinary DNS queries to the
 *   MasterDnsVPN server, and the TUN bridge consumes that port directly.
 */
@Serializable
enum class EngineType {
    @SerialName("stealth")
    Stealth,

    @SerialName("standard")
    Standard,

    @SerialName("chain")
    Chain,

    @SerialName("vkturn")
    VkTurn,

    @SerialName("masterdns")
    MasterDns,

    @SerialName("openflux")
    OpenFlux,

    @SerialName("snolc")
    Snolc,

    @SerialName("zapret")
    Zapret;

    companion object {
        fun fromValue(value: String?): EngineType = when (value?.trim()?.lowercase()) {
            "standard", "singbox", "sing-box", "vless" -> Standard
            "chain", "stealth_chain", "stealth+vless" -> Chain
            "vkturn", "vk-turn", "freeturn" -> VkTurn
            "masterdns", "master-dns", "masterdnsvpn", "dnstt", "dns-tt", "dnstunnel" -> MasterDns
            "openflux", "open-flux" -> OpenFlux
            "snolc" -> Snolc
            "zapret", "zapret-dpi", "byedpi" -> Zapret
            else -> Stealth
        }
    }
}

/**
 * Which proxy backend runs the [ProxyProfile] for Standard/Chain engines.
 * [Auto] picks Xray when the profile requires it ([ProxyProfile.requiresXray]), otherwise sing-box.
 */
@Serializable
enum class ProxyCore {
    @SerialName("auto")
    Auto,

    @SerialName("singbox")
    SingBox,

    @SerialName("xray")
    Xray;

    companion object {
        fun fromValue(value: String?): ProxyCore = when (value?.trim()?.lowercase()) {
            "singbox", "sing-box" -> SingBox
            "xray" -> Xray
            else -> Auto
        }
    }
}

/**
 * A single proxy server parsed from a share link / subscription.
 * Currently models VLESS (the protocol the user's subscription uses); the shape is
 * deliberately close to sing-box's vless outbound so [org.olcbox.app.vpn.singbox.SingBoxConfig]
 * can map it directly.
 */
@Serializable
data class ProxyProfile(
    val tag: String = "",
    val type: String = TYPE_VLESS,
    val server: String = "",
    @SerialName("server_port")
    val serverPort: Int = 0,
    /** VLESS/VMess user id. */
    val uuid: String = "",
    /** Trojan/Shadowsocks/Naive password. */
    val password: String = "",
    /** Naive (NaïveProxy) username; empty for the other protocols. */
    val username: String = "",
    /** Shadowsocks method (cipher), e.g. "aes-128-gcm", "2022-blake3-aes-128-gcm". */
    val method: String = "",
    /** VMess alterId (0 for AEAD). */
    val alterId: Int = 0,
    /** VMess cipher: auto, aes-128-gcm, chacha20-poly1305, none. */
    val cipher: String = "auto",
    /** xtls flow, e.g. "xtls-rprx-vision"; empty = none. */
    val flow: String = "",
    /** stream network: tcp, ws, grpc, http, httpupgrade. */
    val network: String = NETWORK_TCP,
    /** none, tls, reality. */
    val security: String = SECURITY_NONE,
    val sni: String = "",
    val alpn: List<String> = emptyList(),
    /** uTLS fingerprint, e.g. "chrome". */
    val fingerprint: String = "",
    val allowInsecure: Boolean = false,
    /** REALITY public key (pbk). */
    val realityPublicKey: String = "",
    /** REALITY short id (sid). */
    val realityShortId: String = "",
    /** ws/httpupgrade path or grpc serviceName. */
    val path: String = "",
    /** ws/http Host header. */
    val host: String = "",
    /**
     * Raw sing-box outbound JSON. When set, it is used verbatim (with tag/detour injected),
     * bypassing the typed fields — the catch-all for protocols without a dedicated parser
     * (Hysteria2, TUIC, WireGuard, ShadowTLS, …).
     */
    val rawOutbound: String? = null,
    /**
     * A full raw Xray-core JSON config (dns + routing + inbounds + outbounds). When set, the app
     * runs it verbatim through xray-core (only rewriting the SOCKS inbound to the bridge port),
     * so custom dns.hosts / routing.rules / fakedns from the user's config are honored as-is.
     * Implies the Xray core. [server]/[serverPort]/[tag] are kept only for display & dedup.
     */
    @SerialName("raw_xray_config")
    val rawXrayConfig: String? = null,
    /**
     * The `route` block of a full sing-box JSON subscription, normalized at import time: every rule's
     * outbound is already rewritten to this app's own tags ("proxy"/"direct", or an `action: reject`),
     * and `rule_set` definitions come along. When set, [SingBoxConfig] uses THESE rules instead of the
     * app's routing profile/toggles — a JSON subscription's own routing takes precedence, the same way
     * [rawXrayConfig] wins on the Xray core. Null = the config shipped no routing of its own.
     */
    @SerialName("raw_singbox_route")
    val rawSingBoxRoute: String? = null,
    /**
     * AmneziaWG wg-quick INI (with the Jc/Jmin/Jmax/S1/S2/H1..H4 obfuscation knobs) for
     * [TYPE_AMNEZIAWG]. The awgproxy module raises a local SOCKS5 from it that the proxy is
     * routed through — works as a standalone outbound and as a chain hop.
     */
    @SerialName("awg_config")
    val awgConfig: String = "",
    /**
     * Trust Tunnel ([TYPE_TRUSTTUNNEL]) `tt://` deep-link for the AdGuard TrustTunnel client. The
     * vendored trusttunnel AAR decodes it (DeepLink.decode) into a `[endpoint]` TOML at connect time;
     * the client raises a local SOCKS5 (VpnClient in SOCKS-only mode) that the proxy routes through,
     * mirroring [awgConfig]/AmneziaWG. [server]/[serverPort]/[tag] are kept for display & dedup only.
     */
    @SerialName("tt_config")
    val ttConfig: String = "",
    /**
     * Mieru ([TYPE_MIERU]) standard (`mieru://`) or simple (`mierus://`) share link. Android hands
     * this verbatim to the separately packaged GPL-3.0 mieru process, which imports it into an
     * isolated config and exposes the location as a loopback SOCKS5 listener.
     */
    @SerialName("mieru_config")
    val mieruConfig: String = "",
    /**
     * Hysteria2 ([TYPE_HYSTERIA2]) parameters. Auth uses [password]; server/[serverPort], [sni],
     * [alpn] and [allowInsecure] are reused. The hysteria2proxy module raises a local SOCKS5 from
     * these (like AmneziaWG). Obfs is Salamander when [hy2Obfs] == "salamander"; [hy2Ports] is an
     * optional port-hopping spec ("443,1000-2000"); up/down are bandwidth hints in Mbps (0 = auto).
     */
    @SerialName("hy2_obfs")
    val hy2Obfs: String = "",
    @SerialName("hy2_obfs_password")
    val hy2ObfsPassword: String = "",
    @SerialName("hy2_obfs_min_packet_size")
    val hy2ObfsMinPacketSize: Int = 0,
    @SerialName("hy2_obfs_max_packet_size")
    val hy2ObfsMaxPacketSize: Int = 0,
    @SerialName("hy2_up_mbps")
    val hy2UpMbps: Int = 0,
    @SerialName("hy2_down_mbps")
    val hy2DownMbps: Int = 0,
    @SerialName("hy2_ports")
    val hy2Ports: String = "",
    /**
     * Naive ([TYPE_NAIVE]) over QUIC instead of HTTPS/H2 — from a `naive+quic://` link. Auth uses
     * [username]/[password]; TLS is mandatory (sni from the link), served natively by sing-box's
     * cronet-based naive outbound (with_naive_outbound build).
     */
    @SerialName("naive_quic")
    val naiveQuic: Boolean = false,
    /**
     * TUIC v5 ([TYPE_TUIC]) parameters. Auth uses [uuid] and [password]; server/[serverPort],
     * [sni], [alpn] and [allowInsecure] are reused. Served natively by sing-box's tuic outbound.
     */
    @SerialName("tuic_congestion_control")
    val tuicCongestionControl: String = "",
    @SerialName("tuic_udp_relay_mode")
    val tuicUdpRelayMode: String = "",
    /*
     * Xray-only knobs that modern panel links carry (3x-ui: encryption/mode/extra/fm/pcs/vcn/ech/pqv/spx).
     * They used to be dropped at parse time, so a server that needs one was dead in YPtun while Happ
     * connected fine. sing-box has no equivalent, hence [requiresXray].
     */
    /** VLESS `encryption` (vlessenc / ML-KEM, e.g. "mlkem768x25519plus.native.0rtt.…"); blank = none. */
    @SerialName("vless_encryption")
    val vlessEncryption: String = "",
    /** xhttp `mode`: auto / packet-up / stream-up / stream-one; blank = auto. */
    @SerialName("xhttp_mode")
    val xhttpMode: String = "",
    /** xhttp `extra` JSON object (padding/obfs/session/xmux/downloadSettings…), verbatim. */
    @SerialName("xhttp_extra")
    val xhttpExtra: String = "",
    /** streamSettings `finalmask` JSON (`fm`), verbatim. */
    @SerialName("final_mask")
    val finalMask: String = "",
    /** TLS pinnedPeerCertSha256 (`pcs`), comma-separated hex — the self-signed-cert successor of allowInsecure. */
    @SerialName("pinned_cert_sha256")
    val pinnedCertSha256: String = "",
    /** TLS verifyPeerCertByName (`vcn`), comma-separated. */
    @SerialName("verify_cert_name")
    val verifyCertByName: String = "",
    /** TLS echConfigList (`ech`). */
    @SerialName("ech_config")
    val echConfigList: String = "",
    /** REALITY mldsa65Verify (`pqv`). */
    @SerialName("reality_pqv")
    val realityMldsa65Verify: String = "",
    /** REALITY spiderX (`spx`). */
    @SerialName("reality_spx")
    val realitySpiderX: String = "",
) {
    /** Only xray-core can serve this profile: sing-box can't speak xhttp nor any of the Xray-only knobs above. */
    fun requiresXray(): Boolean = network == NETWORK_XHTTP ||
        vlessEncryption.isNotBlank() || finalMask.isNotBlank() ||
        pinnedCertSha256.isNotBlank() || verifyCertByName.isNotBlank() || echConfigList.isNotBlank()

    fun isComplete(): Boolean {
        if (type == TYPE_HYSTERIA2) return server.isNotBlank() && serverPort in 1..65535
        if (type == TYPE_TUIC) return server.isNotBlank() && serverPort in 1..65535 && uuid.isNotBlank()
        if (type == TYPE_NAIVE) return server.isNotBlank() && serverPort in 1..65535
        if (type == TYPE_SSTP) return server.isNotBlank() && serverPort in 1..65535
        if (type == TYPE_AMNEZIAWG) return awgConfig.isNotBlank()
        if (type == TYPE_TRUSTTUNNEL) return ttConfig.isNotBlank()
        if (type == TYPE_MIERU) return mieruConfig.startsWith("mieru://", ignoreCase = true) ||
            mieruConfig.startsWith("mierus://", ignoreCase = true)
        if (!rawXrayConfig.isNullOrBlank()) return true
        if (!rawOutbound.isNullOrBlank()) return true
        if (server.isBlank() || serverPort !in 1..65535) return false
        return when (type) {
            TYPE_VLESS, TYPE_VMESS -> uuid.isNotBlank()
            TYPE_TROJAN -> password.isNotBlank()
            TYPE_SHADOWSOCKS -> password.isNotBlank() && method.isNotBlank()
            else -> false
        }
    }

    fun displayName(): String = tag.ifBlank { "$server:$serverPort" }

    /** True when this AmneziaWG/WireGuard profile contains any AmneziaWG obfuscation knobs. */
    fun hasAmneziaObfuscation(): Boolean = type == TYPE_AMNEZIAWG && awgConfig.lineSequence().any { raw ->
        val eq = raw.indexOf('=')
        eq > 0 && raw.substring(0, eq).trim().lowercase() in AWG_OBFUSCATION_KEYS
    }

    /** True for a standard WireGuard config (no AmneziaWG obfuscation keys). */
    fun isPlainWireGuard(): Boolean = type == TYPE_AMNEZIAWG && !hasAmneziaObfuscation()

    /** Human-readable protocol badge distinguishing plain WireGuard from AmneziaWG. */
    fun protocolDisplayName(): String = when (type) {
        TYPE_VLESS -> "VLESS"
        TYPE_VMESS -> "VMess"
        TYPE_TROJAN -> "Trojan"
        TYPE_SHADOWSOCKS -> "Shadowsocks"
        TYPE_MIERU -> "Mieru"
        TYPE_NAIVE -> "Naive"
        TYPE_HYSTERIA2 -> "Hysteria2"
        TYPE_TUIC -> "TUIC"
        TYPE_SSTP -> "SSTP"
        TYPE_OPENVPN -> "OpenVPN"
        TYPE_TRUSTTUNNEL -> "Trust Tunnel"
        TYPE_AMNEZIAWG -> if (isPlainWireGuard()) "WireGuard" else "AmneziaWG"
        "" -> "Proxy"
        else -> type.uppercase()
    }

    /**
     * Identity used for duplicate detection: blanks the display [tag] and canonicalises [awgConfig]
     * (drops `#` comment lines — where the AmneziaWG name is stored — and normalises line endings /
     * whitespace), so the same server saved under different labels compares equal. Without this, two
     * identical AmneziaWG configs that only differ by their `# Name` header were not seen as duplicates
     * (VLESS/etc. already worked because their name lives in [tag], not the structured fields).
     */
    fun dedupNormalized(): ProxyProfile = copy(
        tag = "",
        awgConfig = awgConfig
            .split('\n')
            .map { it.replace("\r", "").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .joinToString("\n")
    )

    /**
     * True when [other] points at the SAME node as this one — used to stop a user chaining their own
     * main proxy into the second/cascade slot (a proxy-into-itself, which loops/can't work). Matches on
     * any of: full dedup-equality (the same link pasted twice), an identical raw Xray/sing-box config,
     * or the same server:port (the same endpoint reached via a differently-formatted link).
     */
    fun isSameNodeAs(other: ProxyProfile): Boolean {
        if (dedupNormalized() == other.dedupNormalized()) return true
        if (!rawXrayConfig.isNullOrBlank() && rawXrayConfig == other.rawXrayConfig) return true
        if (!rawOutbound.isNullOrBlank() && rawOutbound == other.rawOutbound) return true
        if (server.isNotBlank() && serverPort in 1..65535 &&
            server.equals(other.server, ignoreCase = true) && serverPort == other.serverPort
        ) return true
        return false
    }

    companion object {
        const val TYPE_VLESS = "vless"
        const val TYPE_VMESS = "vmess"
        const val TYPE_TROJAN = "trojan"
        const val TYPE_SHADOWSOCKS = "shadowsocks"
        const val TYPE_AMNEZIAWG = "amneziawg"
        const val TYPE_TRUSTTUNNEL = "trusttunnel"
        const val TYPE_HYSTERIA2 = "hysteria2"
        const val TYPE_TUIC = "tuic"
        const val TYPE_NAIVE = "naive"
        const val TYPE_MIERU = "mieru"
        const val TYPE_SSTP = "sstp"
        /** sing-box 1.14 OpenVPN client endpoint (stored in [rawOutbound]). */
        const val TYPE_OPENVPN = "openvpn-client"

        const val NETWORK_TCP = "tcp"
        const val NETWORK_WS = "ws"
        const val NETWORK_GRPC = "grpc"
        const val NETWORK_HTTP = "http"
        const val NETWORK_HTTPUPGRADE = "httpupgrade"

        /** Xray-only transport (xhttp/splithttp). Not supported by the sing-box core. */
        const val NETWORK_XHTTP = "xhttp"

        const val SECURITY_NONE = "none"
        const val SECURITY_TLS = "tls"
        const val SECURITY_REALITY = "reality"

        private val AWG_OBFUSCATION_KEYS = setOf(
            "jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4",
            "i1", "i2", "i3", "i4", "i5", "j1", "j2", "j3", "itime",
            "headerprotectionkey", "contentpaddingaddition",
        )
    }
}
