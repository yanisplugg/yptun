package org.olcbox.app.data.importer

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.olcbox.app.data.model.CsqttOptions
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.ProxyCore
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.VkTurnConfig
import org.olcbox.app.data.model.WdttPlusOptions

/**
 * Editable representation of a VK-TURN (freeturn) location. The connection path consumes two
 * derived artefacts — the freeturn:// [VkTurnConfig.uri] (handed verbatim to the Go freeturn
 * client) and the sing-box WireGuard outbound stored in [ProxyProfile.rawOutbound] — so this
 * draft is the single source of truth the settings UI edits, and [VkTurnComposer] keeps both
 * artefacts in sync via [VkTurnComposer.compose] / [VkTurnComposer.decompose].
 *
 * Numeric fields are kept as strings so the text fields can hold partial/blank input while editing.
 */
data class VkTurnDraft(
    // freeturn transport (the freeturn:// link)
    val provider: String = "vk",
    val transport: String = "tcp",
    val mode: String = "udp",
    val obfProfile: String = "rtpopus",
    val peerHost: String = "",
    val peerPort: String = "",
    val obfKey: String = "",
    val obfTimingMs: String = "",
    val streamsPerCred: String = "",
    val clientId: String = "",
    val manualCaptcha: Boolean = false,
    val autoCaptcha: Boolean = true,
    val comment: String = "",
    // per-client VK call link
    val vkLink: String = "",
    // WireGuard [Interface]
    val wgPrivateKey: String = "",
    val wgAddress: String = "10.7.1.2/32",
    val wgDns: String = "1.1.1.1",
    // 1200 default: through TURN+DTLS+RTP-obf the path MTU is well under 1500; 1280 can
    // black-hole large packets (speed-test/upload sites fail) while small exchanges work.
    val wgMtu: String = "1200",
    // WireGuard [Peer]
    val wgPeerPublicKey: String = "",
    val wgAllowedIps: String = "0.0.0.0/0",
    val wgKeepalive: String = "25",
    /** Local freeturn entry listener port = the WireGuard Endpoint port (127.0.0.1:listenPort). */
    val listenPort: String = LocationConfig.DEFAULT_FREETURN_PORT.toString(),
    /** Parallel TURN relay streams (freeturn -n); blank/0 keeps the default (10). More = faster. */
    val streams: String = "10",
    /** Optional proxy link (vless/vmess/trojan/ss) chained over the WG tunnel; blank = WG only. */
    val chainProxyLink: String = "",
    /** Tunnel exit: "wireguard" | "amneziawg" | "proxy" (see [VkTurnConfig.outbound]). */
    val outbound: String = VkTurnConfig.OUTBOUND_WIREGUARD,
    // AmneziaWG obfuscation knobs (used only when outbound == amneziawg); shipped in the [Interface].
    val awgJc: String = "4",
    val awgJmin: String = "40",
    val awgJmax: String = "70",
    val awgS1: String = "0",
    val awgS2: String = "0",
    val awgH1: String = "1",
    val awgH2: String = "2",
    val awgH3: String = "3",
    val awgH4: String = "4",
    /** Proxy share link (vless/vmess/trojan/ss) used as the exit when outbound == proxy. */
    val outboundProxyLink: String = "",
    val proxyCore: ProxyCore = ProxyCore.Auto,
    // VK-TURN transport core: freeturn (default) | wdtt | csqtt | turnable.
    val core: String = VkTurnConfig.CORE_FREETURN,
    /** Complete Turnable client JSON or `turnable://` URL (core==turnable). */
    val turnableConfig: String = "",
    /** WDTT server IP/host dialled over VK TURN (the wdtt-server / Peer). Port = [wdttPort]. */
    val wdttPeer: String = "",
    /** WDTT server port; blank/0 → 56000. */
    val wdttPort: String = "",
    /** WDTT connection password (the WRAP key is HKDF-derived from it). */
    val wdttPassword: String = "",
    /** WDTT TLS fingerprint for the VK auth flow (chrome/safari/ios/android/firefox). */
    val wdttFingerprint: String = "chrome",
    /** WDTT worker count; blank/0 → core default. */
    val wdttWorkers: String = "",
    /** qWDTT advanced knobs, edited in place. */
    val wdttPlus: WdttPlusOptions = WdttPlusOptions(),
    /** csqtt server IP/host dialled over VK TURN. Port = [csqttPort]. Used only when core==csqtt. */
    val csqttPeer: String = "",
    /** csqtt server port; blank/0 → 46000. */
    val csqttPort: String = "",
    val csqttPassword: String = "",
    /** csqtt worker count; blank/0 → 27 per VK hash. */
    val csqttWorkers: String = "",
    /** csqtt advanced knobs, edited in place. */
    val csqtt: CsqttOptions = CsqttOptions(),
    /** Master switch for multi-server freeturn (the [extraFreeturnUris] are only used when on). */
    val freeturnMultiServer: Boolean = false,
    /**
     * Extra freeturn:// servers (one per line) run alongside the primary peer for per-connection
     * load-balancing (more servers = more total speed). Blank = single server. freeturn core only.
     */
    val extraFreeturnUris: String = "",
    val vkAutoCreateCall: Boolean = true,
)

/**
 * Builds and parses the two derived VK-TURN artefacts (freeturn:// URI + sing-box WireGuard
 * outbound) from a [VkTurnDraft]. The URI layout mirrors the Go panel/client codec
 * (`free-turn-proxy/internal/uri`): `freeturn://<provider>?<transport><k=v&…&wg=b64>@<peer>#<obfKey>$<comment>`.
 */
object VkTurnComposer {

    /** Builds the freeturn:// URI + the chosen exit outbound for [draft]. [name] becomes the tag. */
    fun compose(draft: VkTurnDraft, name: String): Pair<VkTurnConfig, ProxyProfile> {
        val listenPort = draft.listenPort.trim().toIntOrNull()
            ?.takeIf { it in 1..65535 }
            ?: LocationConfig.DEFAULT_FREETURN_PORT
        val peerPort = draft.peerPort.trim().toIntOrNull() ?: 0
        val mtu = draft.wgMtu.trim().toIntOrNull() ?: 0
        val selectedCore = draft.core.ifBlank { VkTurnConfig.CORE_FREETURN }
        // Turnable exposes a local TCP/UDP route endpoint; the supported YPtun integration is
        // WireGuard-over-Turnable, exactly like the upstream Android guide.
        val outbound = if (selectedCore.equals(VkTurnConfig.CORE_TURNABLE, ignoreCase = true)) {
            VkTurnConfig.OUTBOUND_WIREGUARD
        } else {
            draft.outbound.ifBlank { VkTurnConfig.OUTBOUND_WIREGUARD }
        }

        // The freeturn payload mode is dictated by the outbound transport: WireGuard/AmneziaWG are
        // UDP (udprelay → udp local listener), a proxy exit is TCP (tcpfwd → tcp local listener).
        val mode = if (outbound == VkTurnConfig.OUTBOUND_PROXY) "tcp" else "udp"

        // The wg= INI is only meaningful for the WG/AWG (UDP) paths; for a proxy exit it is omitted.
        val wgB64 = when (outbound) {
            VkTurnConfig.OUTBOUND_WIREGUARD -> encodeBase64Url(buildWgConf(draft, listenPort, awg = false))
            VkTurnConfig.OUTBOUND_AMNEZIAWG -> encodeBase64Url(buildWgConf(draft, listenPort, awg = true))
            else -> ""
        }

        val uri = if (selectedCore.equals(VkTurnConfig.CORE_TURNABLE, ignoreCase = true)) ""
        else buildUri(draft, peerPort, wgB64, mode)

        val proxy = when (outbound) {
            VkTurnConfig.OUTBOUND_AMNEZIAWG -> ProxyProfile(
                tag = name.ifBlank { "VK-TURN" },
                type = ProxyProfile.TYPE_AMNEZIAWG,
                server = draft.peerHost.trim(),
                serverPort = peerPort,
                // awgproxy re-parses this INI; its Endpoint is the local freeturn UDP listener.
                awgConfig = buildWgConf(draft, listenPort, awg = true),
            )

            VkTurnConfig.OUTBOUND_PROXY -> {
                // Parse the exit proxy and rewrite its dial target to the local freeturn TCP
                // listener; TLS SNI / params stay pointed at the real server.
                val parsed = ShareLinkParser.parse(draft.outboundProxyLink.trim())
                val base = parsed ?: ProxyProfile()
                // BUGFIX: SingBoxConfig sets `server_name = sni.ifBlank { server }`. Since we are
                // about to overwrite `server` with 127.0.0.1 (the local freeturn listener), a link
                // WITHOUT an explicit sni= would end up presenting "127.0.0.1" as the TLS SNI and the
                // handshake to the real relayed server is reset → the proxy "never connects". Pin the
                // SNI to the original host first so TLS still validates against the real server.
                base.copy(
                    tag = name.ifBlank { base.tag.ifBlank { "VK-TURN" } },
                    sni = base.sni.ifBlank { base.server },
                    server = "127.0.0.1",
                    serverPort = listenPort,
                )
            }

            else -> { // WireGuard
                val rawOutbound = buildJsonObject {
                    put("type", "wireguard")
                    put("server", "127.0.0.1")
                    put("server_port", listenPort)
                    putJsonArray("local_address") {
                        draft.wgAddress.trim().takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                    put("private_key", draft.wgPrivateKey.trim())
                    put("peer_public_key", draft.wgPeerPublicKey.trim())
                    if (mtu > 0) put("mtu", mtu)
                }.toString()
                ProxyProfile(
                    tag = name.ifBlank { "VK-TURN" },
                    type = "wireguard",
                    server = draft.peerHost.trim(),
                    serverPort = peerPort,
                    rawOutbound = rawOutbound,
                )
            }
        }

        val vkturn = VkTurnConfig(
            uri = uri,
            vkLink = draft.vkLink.trim(),
            listenPort = listenPort,
            streams = draft.streams.trim().toIntOrNull()?.takeIf { it > 0 } ?: 0,
            autoCaptcha = draft.autoCaptcha,
            chainProxyLink = draft.chainProxyLink.trim(),
            outbound = outbound,
            outboundProxyLink = if (outbound == VkTurnConfig.OUTBOUND_PROXY) draft.outboundProxyLink.trim() else "",
            proxyCore = draft.proxyCore,
            core = selectedCore,
            turnableConfig = draft.turnableConfig.trim(),
            wdttPeer = draft.wdttPeer.trim(),
            wdttPort = draft.wdttPort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
            wdttPassword = draft.wdttPassword.trim(),
            wdttFingerprint = draft.wdttFingerprint.trim(),
            wdttWorkers = draft.wdttWorkers.trim().toIntOrNull()?.takeIf { it > 0 } ?: 0,
            wdttPlus = draft.wdttPlus,
            csqttPeer = draft.csqttPeer.trim(),
            csqttPort = draft.csqttPort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
            csqttPassword = draft.csqttPassword.trim(),
            csqttWorkers = draft.csqttWorkers.trim().toIntOrNull()?.takeIf { it > 0 } ?: 0,
            csqtt = draft.csqtt,
            freeturnMultiServer = draft.freeturnMultiServer,
            extraFreeturnUris = draft.extraFreeturnUris
                .split('\n')
                .map { it.trim() }
                .filter { it.startsWith("freeturn://", ignoreCase = true) },
            vkAutoCreateCall = draft.vkAutoCreateCall,
        )
        return vkturn to proxy
    }

    /**
     * Derives the sing-box-format WireGuard [ProxyProfile] for an EXTRA freeturn:// server, dialing a
     * given local listener [localPort]. The server's WG keys come from the link's embedded `wg=`; the
     * Endpoint is rewritten to 127.0.0.1:[localPort] (the per-server freeturn listener). Used by the
     * multi-server load-balancer to build one Xray WireGuard outbound per server. Returns null if the
     * link carries no usable WireGuard config.
     */
    fun freeturnUriToWgProfile(uri: String, localPort: Int, name: String): ProxyProfile? {
        if (!uri.trim().startsWith(FreeturnUriParser.SCHEME, ignoreCase = true)) return null
        val draft = decompose(VkTurnConfig(uri = uri.trim(), outbound = VkTurnConfig.OUTBOUND_WIREGUARD), null)
            .copy(listenPort = localPort.toString(), outbound = VkTurnConfig.OUTBOUND_WIREGUARD)
        if (draft.wgPrivateKey.isBlank() || draft.wgPeerPublicKey.isBlank()) return null
        return compose(draft, name).second
    }

    /**
     * Largest WireGuard/AmneziaWG MTU that survives the VK TURN path.
     *
     * The tunnel's packets ride inside DTLS + the RTP/Opus obfuscation on top of the carrier's own
     * UDP, so the real path MTU is far below the 1500 a WireGuard config normally assumes. A larger
     * value does NOT fail loudly — small exchanges (a page's HTML, an API call) fit and look fine,
     * while anything that fills a segment (uploads, media, big TLS records) is silently dropped. That
     * is exactly the "сайты открываются, а в приложениях нет соединения / плохая скорость" shape.
     * The WDTT branch already hard-caps at this value; freeturn links take whatever MTU the panel
     * baked into their `wg=` (commonly 1280, sometimes 1420), so they need the same clamp.
     */
    const val VKTURN_MAX_WG_MTU = 1200

    /**
     * Returns [profile] with its WireGuard/AmneziaWG MTU clamped to at most [maxMtu]
     * ([VKTURN_MAX_WG_MTU] by default) — a smaller value the server picked is honoured, a missing one
     * is filled in. Covers both shapes a VK-TURN exit can take: the sing-box WireGuard outbound JSON
     * in [ProxyProfile.rawOutbound] and the wg-quick INI in [ProxyProfile.awgConfig]. Anything else
     * (a proxy exit, an empty profile) is returned untouched.
     */
    fun clampVkTurnMtu(profile: ProxyProfile?, maxMtu: Int = VKTURN_MAX_WG_MTU): ProxyProfile? {
        if (profile == null || maxMtu <= 0) return profile
        // Explicit type: a captured `var` gets no smart cast inside the lambdas below.
        var result: ProxyProfile = profile
        profile.rawOutbound?.takeIf { it.isNotBlank() }?.let { raw ->
            val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (obj != null && obj["type"]?.jsonPrimitive?.contentOrNull == "wireguard") {
                val current = obj["mtu"]?.jsonPrimitive?.intOrNull ?: 0
                val clamped = (if (current > 0) current else maxMtu).coerceAtMost(maxMtu)
                if (clamped != current) {
                    val patched = buildJsonObject {
                        obj.forEach { (k, v) -> if (k != "mtu") put(k, v) }
                        put("mtu", clamped)
                    }
                    result = result.copy(rawOutbound = patched.toString())
                }
            }
        }
        if (profile.awgConfig.isNotBlank()) {
            clampWgConfMtu(profile.awgConfig, maxMtu)?.let { result = result.copy(awgConfig = it) }
        }
        return result
    }

    /**
     * Rewrites the `MTU = …` of a wg-quick INI to at most [maxMtu], adding the line to `[Interface]`
     * when the config carries none (awgproxy would otherwise default to 1280 — over the cap). Returns
     * null when nothing needed changing, so callers can keep the original string.
     */
    internal fun clampWgConfMtu(conf: String, maxMtu: Int): String? {
        val lines = conf.split("\n")
        var seen = false
        var changed = false
        val out = lines.map { rawLine ->
            val line = rawLine.trim().removeSuffix("\r")
            val eq = line.indexOf('=')
            if (eq <= 0 || !line.substring(0, eq).trim().equals("MTU", ignoreCase = true)) return@map rawLine
            seen = true
            val current = line.substring(eq + 1).trim().toIntOrNull() ?: 0
            val clamped = (if (current > 0) current else maxMtu).coerceAtMost(maxMtu)
            if (clamped == current) rawLine else { changed = true; "MTU = $clamped" }
        }.toMutableList()
        if (!seen) {
            // No MTU at all → awgproxy's own 1280 default would apply. Pin ours right after
            // [Interface] so the section it belongs to is unambiguous.
            val at = out.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
            if (at < 0) return null
            out.add(at + 1, "MTU = $maxMtu")
            changed = true
        }
        return if (changed) out.joinToString("\n") else null
    }

    /** Reconstructs an editable [VkTurnDraft] from a stored [vkturn] config + WG [proxy]. */
    fun decompose(vkturn: VkTurnConfig?, proxy: ProxyProfile?): VkTurnDraft {
        var draft = VkTurnDraft()

        // 1. freeturn:// URI → transport/obf/peer/comment + the embedded wg= INI (for DNS/keepalive).
        val uri = vkturn?.uri.orEmpty()
        if (uri.startsWith(FreeturnUriParser.SCHEME, ignoreCase = true)) {
            draft = applyUri(draft, uri)
        }
        if (vkturn != null) {
            draft = draft.copy(
                vkLink = vkturn.vkLink,
                listenPort = vkturn.listenPort.toString(),
                streams = vkturn.streams.takeIf { it > 0 }?.toString() ?: "",
                autoCaptcha = vkturn.autoCaptcha,
                chainProxyLink = vkturn.chainProxyLink,
                outbound = vkturn.outbound.ifBlank { VkTurnConfig.OUTBOUND_WIREGUARD },
                outboundProxyLink = vkturn.outboundProxyLink,
                proxyCore = vkturn.proxyCore,
                core = vkturn.core.ifBlank { VkTurnConfig.CORE_FREETURN },
                turnableConfig = vkturn.turnableConfig,
                wdttPeer = vkturn.wdttPeer,
                wdttPort = vkturn.wdttPort.takeIf { it > 0 }?.toString() ?: "",
                wdttPassword = vkturn.wdttPassword,
                wdttFingerprint = vkturn.wdttFingerprint.ifBlank { "chrome" },
                wdttWorkers = vkturn.wdttWorkers.takeIf { it > 0 }?.toString() ?: "",
                wdttPlus = vkturn.wdttPlus,
                csqttPeer = vkturn.csqttPeer,
                csqttPort = vkturn.csqttPort.takeIf { it > 0 }?.toString() ?: "",
                csqttPassword = vkturn.csqttPassword,
                csqttWorkers = vkturn.csqttWorkers.takeIf { it > 0 }?.toString() ?: "",
                csqtt = vkturn.csqtt,
                freeturnMultiServer = vkturn.freeturnMultiServer,
                extraFreeturnUris = vkturn.extraFreeturnUris.joinToString("\n"),
                vkAutoCreateCall = vkturn.vkAutoCreateCall,
            )
        }

        // 2. The stored outbound is authoritative for the keys/address/mtu actually dialled.
        when (vkturn?.outbound) {
            VkTurnConfig.OUTBOUND_AMNEZIAWG -> proxy?.awgConfig?.let { ini ->
                draft = applyWgConf(draft, ini)
                draft = applyAwgKnobs(draft, ini)
            }
            VkTurnConfig.OUTBOUND_PROXY -> { /* peerHost/port come from the URI; link kept above. */ }
            else -> proxy?.rawOutbound?.let { raw ->
                runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()?.let { obj ->
                    obj["private_key"]?.jsonPrimitive?.contentOrNull?.let { draft = draft.copy(wgPrivateKey = it) }
                    obj["peer_public_key"]?.jsonPrimitive?.contentOrNull?.let { draft = draft.copy(wgPeerPublicKey = it) }
                    obj["local_address"]?.let { addr ->
                        runCatching { addr.jsonArray.firstOrNull()?.jsonPrimitive?.contentOrNull }
                            .getOrNull()?.let { draft = draft.copy(wgAddress = it) }
                    }
                    obj["mtu"]?.jsonPrimitive?.intOrNull?.let { draft = draft.copy(wgMtu = it.toString()) }
                }
            }
        }
        // peerHost/port: for WG/AWG the proxy carries the VPS peer; for a proxy exit the proxy.server
        // was rewritten to 127.0.0.1, so keep the peer parsed from the URI instead.
        if (proxy != null && proxy.server.isNotBlank() && vkturn?.outbound != VkTurnConfig.OUTBOUND_PROXY) {
            draft = draft.copy(peerHost = proxy.server, peerPort = proxy.serverPort.toString())
        }
        return draft
    }

    /** Mirrors free-turn-proxy v4 `uri.Config.String()`: base64url(JSON), not the retired text form. */
    private fun buildUri(draft: VkTurnDraft, peerPort: Int, wgB64: String, mode: String): String {
        val host = draft.peerHost.trim()
        val peer = when {
            host.isBlank() -> ""
            peerPort <= 0 -> host
            ':' in host && !host.startsWith('[') -> "[$host]:$peerPort"
            else -> "$host:$peerPort"
        }
        val wire = buildJsonObject {
            put("v", 1)
            put("provider", draft.provider.trim().ifBlank { "vk" })
            put("peer", peer)
            draft.transport.trim().takeIf { it.isNotBlank() }?.let { put("transport", it) }
            mode.trim().takeIf { it.isNotBlank() }?.let { put("mode", it) }
            draft.obfProfile.trim().takeIf { it.isNotBlank() && it != "none" }?.let {
                put("obf", it)
                put("key", draft.obfKey.trim())
                draft.obfTimingMs.trim().toIntOrNull()?.takeIf { n -> n > 0 }?.let { n -> put("timing", n) }
            }
            draft.streams.trim().toIntOrNull()?.takeIf { it > 0 }?.let { put("n", it) }
            draft.streamsPerCred.trim().toIntOrNull()?.takeIf { it > 0 }?.let { put("spc", it) }
            draft.clientId.trim().takeIf { it.isNotBlank() }?.let { put("cid", it) }
            if (draft.manualCaptcha) put("mcap", true)
            draft.comment.trim().takeIf { it.isNotBlank() }?.let { put("name", it) }
            draft.vkLink.trim().takeIf { it.isNotBlank() }?.let { put("vk", it) }
            wgB64.takeIf { it.isNotBlank() }?.let { encoded ->
                SubscriptionDecoder.decodeBase64Chunk(encoded)?.let { put("wg", it) }
            }
        }
        return FreeturnUriParser.SCHEME + encodeBase64Url(wire.toString())
    }

    /** Parses transport/obf/peer/comment + the embedded wg= INI back into [draft]. */
    private fun applyUri(draft: VkTurnDraft, uri: String): VkTurnDraft {
        var s = uri.trim().substring(FreeturnUriParser.SCHEME.length)
        var result = draft

        runCatching {
            Json.parseToJsonElement(SubscriptionDecoder.decodeBase64Chunk(s) ?: error("not wire")).jsonObject
        }.getOrNull()?.let { obj ->
            fun str(key: String) = obj[key]?.jsonPrimitive?.contentOrNull.orEmpty()
            val peer = str("peer")
            result = result.copy(
                provider = str("provider").ifBlank { "vk" },
                transport = str("transport").ifBlank { result.transport },
                mode = str("mode").ifBlank { result.mode },
                obfProfile = str("obf").ifBlank { "none" },
                obfKey = str("key"),
                obfTimingMs = str("timing"),
                streams = str("n").ifBlank { result.streams },
                streamsPerCred = str("spc"),
                clientId = str("cid"),
                manualCaptcha = str("mcap").toBooleanStrictOrNull() ?: false,
                comment = str("name"),
                vkLink = str("vk").ifBlank { result.vkLink },
            )
            UriCodec.splitHostPort(peer)?.let { (host, port) ->
                result = result.copy(peerHost = host, peerPort = port.toString())
            }
            str("wg").takeIf { it.isNotBlank() }?.let { wg ->
                result = applyWgConf(result, if ('[' in wg) wg else SubscriptionDecoder.decodeBase64Chunk(wg).orEmpty())
            }
            return result
        }

        s.indexOf('$').takeIf { it >= 0 }?.let { idx ->
            result = result.copy(comment = s.substring(idx + 1))
            s = s.substring(0, idx)
        }
        s.indexOf('#').takeIf { it >= 0 }?.let { idx ->
            result = result.copy(obfKey = s.substring(idx + 1))
            s = s.substring(0, idx)
        }
        s.lastIndexOf('@').takeIf { it >= 0 }?.let { idx ->
            val peer = s.substring(idx + 1)
            s = s.substring(0, idx)
            UriCodec.splitHostPort(peer)?.let { (host, port) ->
                result = result.copy(peerHost = host, peerPort = port.toString())
            } ?: run { result = result.copy(peerHost = peer) }
        }

        val parts = s.split("?", limit = 2)
        result = result.copy(provider = parts[0].ifBlank { "vk" })
        if (parts.size == 2) {
            val transportPart = parts[1]
            val open = transportPart.indexOf('<')
            val close = transportPart.lastIndexOf('>')
            if (open >= 0 && close > open) {
                result = result.copy(transport = transportPart.substring(0, open))
                val params = UriCodec.parseQuery(transportPart.substring(open + 1, close))
                params["mode"]?.let { result = result.copy(mode = it) }
                params["obf-profile"]?.let { result = result.copy(obfProfile = it) }
                params["wg"]?.let { wg ->
                    SubscriptionDecoder.decodeBase64Chunk(wg)?.let { result = applyWgConf(result, it) }
                }
            } else {
                result = result.copy(transport = transportPart)
            }
        }
        return result
    }

    /** Pulls WG keys/address/mtu + AmneziaWG obfuscation knobs out of an AmneziaWG INI. */
    private fun applyAwgKnobs(draft: VkTurnDraft, conf: String): VkTurnDraft {
        var result = draft
        for (rawLine in conf.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("[") || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            when (key) {
                "privatekey" -> result = result.copy(wgPrivateKey = value)
                "publickey" -> result = result.copy(wgPeerPublicKey = value)
                "address" -> result = result.copy(wgAddress = value.substringBefore(',').trim())
                "mtu" -> result = result.copy(wgMtu = value)
                "jc" -> result = result.copy(awgJc = value)
                "jmin" -> result = result.copy(awgJmin = value)
                "jmax" -> result = result.copy(awgJmax = value)
                "s1" -> result = result.copy(awgS1 = value)
                "s2" -> result = result.copy(awgS2 = value)
                "h1" -> result = result.copy(awgH1 = value)
                "h2" -> result = result.copy(awgH2 = value)
                "h3" -> result = result.copy(awgH3 = value)
                "h4" -> result = result.copy(awgH4 = value)
            }
        }
        return result
    }

    /**
     * Pulls DNS/keepalive/AllowedIPs AND the WireGuard keys/address/mtu out of a wg-quick INI block.
     * The keys matter when the INI is the only source (e.g. an EXTRA freeturn:// server parsed via
     * [freeturnUriToWgProfile], which has no stored proxy to read them from). For the normal WG/AWG
     * decompose paths the stored proxy.rawOutbound is read AFTER this and stays authoritative, so
     * extracting the same keys here is harmless.
     */
    private fun applyWgConf(draft: VkTurnDraft, conf: String): VkTurnDraft {
        var result = draft
        for (rawLine in conf.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("[") || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            when (key) {
                "dns" -> result = result.copy(wgDns = value)
                "persistentkeepalive" -> result = result.copy(wgKeepalive = value)
                "allowedips" -> result = result.copy(wgAllowedIps = value)
                // [Interface] PrivateKey, [Peer] PublicKey (the peer's), [Interface] Address/MTU.
                "privatekey" -> result = result.copy(wgPrivateKey = value)
                "publickey" -> result = result.copy(wgPeerPublicKey = value)
                "address" -> result = result.copy(wgAddress = value.substringBefore(',').trim())
                "mtu" -> result = result.copy(wgMtu = value)
            }
        }
        return result
    }

    /**
     * Builds the wg-quick INI carried (base64url) as `wg=` so the shared link re-imports cleanly.
     * When [awg] is true the AmneziaWG obfuscation knobs (Jc/Jmin/Jmax/S1/S2/H1..H4) are emitted in
     * the [Interface] so the awgproxy module recognises it as AmneziaWG.
     */
    private fun buildWgConf(draft: VkTurnDraft, listenPort: Int, awg: Boolean): String = buildString {
        appendLine("[Interface]")
        appendLine("PrivateKey = ${draft.wgPrivateKey.trim()}")
        appendLine("Address = ${draft.wgAddress.trim()}")
        draft.wgDns.trim().takeIf { it.isNotBlank() }?.let { appendLine("DNS = $it") }
        draft.wgMtu.trim().takeIf { it.isNotBlank() }?.let { appendLine("MTU = $it") }
        if (awg) {
            appendLine("Jc = ${draft.awgJc.trim().ifBlank { "4" }}")
            appendLine("Jmin = ${draft.awgJmin.trim().ifBlank { "40" }}")
            appendLine("Jmax = ${draft.awgJmax.trim().ifBlank { "70" }}")
            appendLine("S1 = ${draft.awgS1.trim().ifBlank { "0" }}")
            appendLine("S2 = ${draft.awgS2.trim().ifBlank { "0" }}")
            appendLine("H1 = ${draft.awgH1.trim().ifBlank { "1" }}")
            appendLine("H2 = ${draft.awgH2.trim().ifBlank { "2" }}")
            appendLine("H3 = ${draft.awgH3.trim().ifBlank { "3" }}")
            appendLine("H4 = ${draft.awgH4.trim().ifBlank { "4" }}")
        }
        appendLine()
        appendLine("[Peer]")
        appendLine("PublicKey = ${draft.wgPeerPublicKey.trim()}")
        appendLine("Endpoint = 127.0.0.1:$listenPort")
        appendLine("AllowedIPs = ${draft.wgAllowedIps.trim().ifBlank { "0.0.0.0/0" }}")
        draft.wgKeepalive.trim().takeIf { it.isNotBlank() }?.let { appendLine("PersistentKeepalive = $it") }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun encodeBase64Url(value: String): String =
        Base64.UrlSafe.encode(value.encodeToByteArray()).trimEnd('=')
}
