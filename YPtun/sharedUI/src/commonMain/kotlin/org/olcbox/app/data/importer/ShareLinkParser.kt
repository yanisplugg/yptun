package org.olcbox.app.data.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.olcbox.app.data.model.ProxyProfile

/**
 * Multi-protocol share-link parser. Recognises vless/vmess/trojan/ss share links and turns
 * them into [ProxyProfile]s; everything else is skipped (use a raw sing-box outbound for those).
 */
object ShareLinkParser {

    private val rustJson = Json { ignoreUnknownKeys = true }

    fun parse(uri: String): ProxyProfile? {
        val trimmed = uri.trim()
        if (trimmed.isEmpty()) return null
        // Mieru protobuf/simple links are decoded only in Kotlin (separate GPL-3.0 mieru binary).
        if (!trimmed.startsWith("mieru://", true) && !trimmed.startsWith("mierus://", true)) {
            RustShareLink.parseJson(trimmed)?.let { json ->
                runCatching { rustJson.decodeFromString(ProxyProfile.serializer(), json) }
                    .getOrNull()
                    ?.let { return it }
            }
        }
        return when {
            trimmed.startsWith("vless://", true) -> VlessUriParser.parse(trimmed)
            trimmed.startsWith("vmess://", true) -> parseVmess(trimmed)
            trimmed.startsWith("trojan://", true) -> parseTrojan(trimmed)
            trimmed.startsWith("ss://", true) -> parseShadowsocks(trimmed)
            trimmed.startsWith("hysteria2://", true) || trimmed.startsWith("hy2://", true) -> parseHysteria2(trimmed)
            trimmed.startsWith("tuic://", true) -> parseTuic(trimmed)
            trimmed.startsWith("naive+", true) || trimmed.startsWith("naive://", true) -> parseNaive(trimmed)
            trimmed.startsWith("sstp://", true) -> parseSstp(trimmed)
            trimmed.startsWith("mieru://", true) || trimmed.startsWith("mierus://", true) -> parseMieru(trimmed)
            // amneziawg://<base64url(wg-quick INI)> or wireguard://<base64url(wg-quick INI)>
            trimmed.startsWith("amneziawg://", true) || trimmed.startsWith("wireguard://", true) -> {
                val rest = trimmed.substringAfter("://")
                // `#name` after the payload (the panel puts the host name there) wins over the conf's own comment.
                val name = UriCodec.percentDecode(rest.substringAfter('#', "")).trim()
                SubscriptionDecoder.decodeBase64Chunk(rest.substringBefore('#'))?.let { AmneziaWgParser.parse(it) }
                    ?.let { if (name.isEmpty()) it else it.copy(tag = name) }
            }
            AmneziaWgParser.looksLikeWgOrAmnezia(trimmed) -> AmneziaWgParser.parse(trimmed)
            // tt://<base64> — AdGuard Trust Tunnel deep-link (decoded natively at connect time).
            TrustTunnelParser.looksLikeTrustTunnel(trimmed) -> TrustTunnelParser.parse(trimmed)
            else -> null
        }
    }

    // --- mieru://<full-config-protobuf> / mierus://user:pass@host?... ---
    // The standard link decodes protobuf ClientConfig to extract active profileName, host, and port,
    // preserving emojis and full location names. The simple form is decoded for display/dedup.
    private fun parseMieru(uri: String): ProxyProfile? {
        if (uri.startsWith("mieru://", ignoreCase = true)) {
            return MieruConfigParser.parse(uri)
        }

        val body = uri.substring("mierus://".length)
        val remark = UriCodec.percentDecode(body.substringAfter('#', ""))
        val beforeFragment = body.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        val authority = beforeFragment.substringBefore('?')
        val at = authority.lastIndexOf('@')
        if (at <= 0) return null
        val credentials = authority.substring(0, at)
        val colon = credentials.indexOf(':')
        if (colon <= 0) return null
        val user = UriCodec.percentDecode(credentials.substring(0, colon))
        val password = UriCodec.percentDecode(credentials.substring(colon + 1))
        val server = UriCodec.percentDecode(authority.substring(at + 1)).trim().removePrefix("[").removeSuffix("]")
        if (user.isBlank() || password.isBlank() || server.isBlank()) return null
        val pairs = query.split('&').mapNotNull { part ->
            if (part.isBlank()) null else UriCodec.percentDecode(part.substringBefore('=')) to
                UriCodec.percentDecode(part.substringAfter('=', ""))
        }
        val port = pairs.firstOrNull { it.first.equals("port", ignoreCase = true) }
            ?.second?.substringBefore('-')?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 1
        val profileName = pairs.firstOrNull { it.first.equals("profile", ignoreCase = true) }?.second.orEmpty()
        return ProxyProfile(
            tag = remark.ifBlank { profileName.ifBlank { "Mieru" } },
            type = ProxyProfile.TYPE_MIERU,
            server = server,
            serverPort = port,
            username = user,
            password = password,
            mieruConfig = uri,
        )
    }

    /** Parse a subscription body across all supported protocols. */
    fun parseSubscription(body: String): List<ProxyProfile> {
        return SubscriptionDecoder.toLinks(body)
            .mapNotNull { parse(it) }
            .filter { it.isComplete() }
    }

    // --- vmess://<base64 json> (v2rayN format) ---
    private fun parseVmess(uri: String): ProxyProfile? {
        val payload = uri.substring("vmess://".length).substringBefore('#')
        val jsonText = SubscriptionDecoder.decodeBase64Chunk(payload) ?: return null
        val obj = runCatching { Json.parseToJsonElement(jsonText) as? JsonObject }.getOrNull() ?: return null

        fun str(vararg keys: String): String {
            for (k in keys) obj[k]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotBlank()) return it }
            return ""
        }

        val server = str("add")
        val port = str("port").toIntOrNull() ?: return null
        val uuid = str("id")
        if (server.isBlank() || uuid.isBlank()) return null

        val network = when (str("net").lowercase()) {
            "ws" -> ProxyProfile.NETWORK_WS
            "grpc" -> ProxyProfile.NETWORK_GRPC
            "h2", "http" -> ProxyProfile.NETWORK_HTTP
            "httpupgrade" -> ProxyProfile.NETWORK_HTTPUPGRADE
            "xhttp", "splithttp" -> ProxyProfile.NETWORK_XHTTP
            else -> ProxyProfile.NETWORK_TCP
        }
        val security = if (str("tls").equals("tls", true) || str("security").equals("tls", true)) {
            ProxyProfile.SECURITY_TLS
        } else {
            ProxyProfile.SECURITY_NONE
        }
        val pathOrService = if (network == ProxyProfile.NETWORK_GRPC) str("path", "serviceName") else str("path")

        return ProxyProfile(
            tag = str("ps").ifBlank { uri.substringAfter('#', "").let(UriCodec::percentDecode) },
            type = ProxyProfile.TYPE_VMESS,
            server = server,
            serverPort = port,
            uuid = uuid,
            alterId = str("aid").toIntOrNull() ?: 0,
            cipher = str("scy").ifBlank { "auto" },
            network = network,
            security = security,
            sni = str("sni", "peer"),
            alpn = str("alpn").split(',').map { it.trim() }.filter { it.isNotEmpty() },
            fingerprint = str("fp"),
            path = pathOrService,
            host = str("host"),
            // v2rayN-style vmess JSON: free lists mark self-signed / mismatched certs this way.
            allowInsecure = str("allowInsecure", "skip-cert-verify", "insecure").let { it == "1" || it.equals("true", true) },
        ).withXrayParams(listOf("mode", "fm", "pcs", "vcn", "ech").associateWith { str(it) })
    }

    // --- trojan://password@host:port?params#name ---
    private fun parseTrojan(uri: String): ProxyProfile? {
        val withoutScheme = uri.substring("trojan://".length)
        val remark = withoutScheme.substringAfter('#', "").let(UriCodec::percentDecode)
        val beforeFragment = withoutScheme.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        val authority = beforeFragment.substringBefore('?')

        val atIndex = authority.lastIndexOf('@')
        if (atIndex <= 0) return null
        val password = UriCodec.percentDecode(authority.substring(0, atIndex))
        val (host, port) = UriCodec.splitHostPort(authority.substring(atIndex + 1)) ?: return null
        if (password.isBlank()) return null

        val params = UriCodec.parseQuery(query)
        val network = when (params["type"]?.lowercase()) {
            "ws" -> ProxyProfile.NETWORK_WS
            "grpc" -> ProxyProfile.NETWORK_GRPC
            "http", "h2" -> ProxyProfile.NETWORK_HTTP
            "httpupgrade" -> ProxyProfile.NETWORK_HTTPUPGRADE
            "xhttp", "splithttp" -> ProxyProfile.NETWORK_XHTTP
            else -> ProxyProfile.NETWORK_TCP
        }
        // Trojan implies TLS unless explicitly "none".
        val security = if (params["security"]?.equals("none", true) == true) {
            ProxyProfile.SECURITY_NONE
        } else if (params["security"]?.equals("reality", true) == true) {
            ProxyProfile.SECURITY_REALITY
        } else {
            ProxyProfile.SECURITY_TLS
        }
        val path = if (network == ProxyProfile.NETWORK_GRPC) params["serviceName"].orEmpty() else params["path"].orEmpty()

        return ProxyProfile(
            tag = remark,
            type = ProxyProfile.TYPE_TROJAN,
            server = host,
            serverPort = port,
            password = password,
            network = network,
            security = security,
            sni = (params["sni"] ?: params["peer"]).orEmpty(),
            alpn = params["alpn"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
            fingerprint = params["fp"].orEmpty(),
            allowInsecure = params["allowInsecure"] == "1" || params["allowInsecure"] == "true",
            realityPublicKey = params["pbk"].orEmpty(),
            realityShortId = params["sid"].orEmpty(),
            path = path,
            host = params["host"].orEmpty(),
        ).withXrayParams(params)
    }

    // --- hysteria2://auth@host:port/?sni=&insecure=&obfs=salamander&obfs-password=&mport=&up=&down=#name ---
    private fun parseHysteria2(uri: String): ProxyProfile? {
        val scheme = if (uri.startsWith("hy2://", true)) "hy2://" else "hysteria2://"
        val withoutScheme = uri.substring(scheme.length)
        val remark = withoutScheme.substringAfter('#', "").let(UriCodec::percentDecode)
        val beforeFragment = withoutScheme.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        var authority = beforeFragment.substringBefore('?').trimEnd('/')

        var auth = ""
        val atIndex = authority.lastIndexOf('@')
        if (atIndex >= 0) {
            auth = UriCodec.percentDecode(authority.substring(0, atIndex))
            authority = authority.substring(atIndex + 1)
        }
        // Official hy2 form carries port hopping in the authority: host:443,5000-6000 / host:20000-30000.
        // splitHostPort only takes a plain int, so peel the port list off first (otherwise the whole
        // "host:443,5000-6000" becomes the hostname and the dial fails).
        var portSpec = ""
        val portSep = authority.lastIndexOf(':')
        if (portSep > authority.lastIndexOf(']')) {
            val tail = authority.substring(portSep + 1)
            if (tail.isNotEmpty() && tail.all { it.isDigit() || it == ',' || it == '-' } && tail.toIntOrNull() == null) {
                portSpec = tail
                authority = authority.substring(0, portSep)
            }
        }
        val hostPort = UriCodec.splitHostPort(authority)
        val host = hostPort?.first ?: authority.trim('[', ']')
        val port = hostPort?.second
            ?: portSpec.split(',').firstNotNullOfOrNull { it.substringBefore('-').toIntOrNull() }
            ?: 443 // hysteria2 default
        if (host.isBlank()) return null

        val params = UriCodec.parseQuery(query)
        // up/down may be "100" or "100 mbps" — take the leading integer.
        fun mbps(v: String?): Int = v.orEmpty().trim().takeWhile { it.isDigit() }.toIntOrNull() ?: 0

        return ProxyProfile(
            tag = remark,
            type = ProxyProfile.TYPE_HYSTERIA2,
            server = host,
            serverPort = port,
            password = auth,
            security = ProxyProfile.SECURITY_TLS, // hysteria2 always runs over QUIC+TLS
            sni = (params["sni"] ?: params["peer"]).orEmpty(),
            alpn = params["alpn"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
            // pinSHA256 pins the CERTIFICATE hash (self-signed servers); sing-box can only pin the
            // public-key hash, so a pinned link can't be verified here — fall back to insecure like
            // other sing-box clients do, otherwise it fails with "unknown authority".
            allowInsecure = params["pinSHA256"].orEmpty().isNotBlank() ||
                listOf("insecure", "allowInsecure", "skip-cert-verify")
                    .any { params[it] == "1" || params[it].equals("true", true) },
            hy2Obfs = params["obfs"].orEmpty().lowercase(),
            hy2ObfsPassword = params["obfs-password"].orEmpty(),
            hy2ObfsMinPacketSize = (params["minPacketSize"] ?: params["min_packet_size"])?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            hy2ObfsMaxPacketSize = (params["maxPacketSize"] ?: params["max_packet_size"])?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            hy2UpMbps = mbps(params["up"]),
            hy2DownMbps = mbps(params["down"]),
            hy2Ports = (params["mport"] ?: params["ports"] ?: portSpec.takeIf { it.isNotEmpty() }).orEmpty(),
        )
    }

    // --- tuic://uuid:password@host:port?congestion_control=bbr&alpn=h3%2Cspdy%2F3.1&sni=&udp_relay_mode=native&allow_insecure=0#name ---
    private fun parseTuic(uri: String): ProxyProfile? {
        val withoutScheme = uri.substring("tuic://".length)
        val remark = withoutScheme.substringAfter('#', "").let(UriCodec::percentDecode)
        val beforeFragment = withoutScheme.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        var authority = beforeFragment.substringBefore('?').trimEnd('/')

        val atIndex = authority.lastIndexOf('@')
        if (atIndex <= 0) return null
        val userInfo = authority.substring(0, atIndex)
        val uuid = UriCodec.percentDecode(userInfo.substringBefore(':')).trim()
        val password = UriCodec.percentDecode(userInfo.substringAfter(':', ""))
        authority = authority.substring(atIndex + 1)
        if (uuid.isBlank()) return null

        val hostPort = UriCodec.splitHostPort(authority)
        val host = hostPort?.first ?: authority.trim('[', ']')
        val port = hostPort?.second ?: 443
        if (host.isBlank() || port !in 1..65535) return null

        val params = UriCodec.parseQuery(query)
        val allowInsecure = listOf("allow_insecure", "allowInsecure", "insecure", "skip-cert-verify")
            .any { key ->
                val v = params[key]
                v == "1" || v.equals("true", true) || v.equals("yes", true)
            }
        return ProxyProfile(
            tag = remark,
            type = ProxyProfile.TYPE_TUIC,
            server = host,
            serverPort = port,
            uuid = uuid,
            password = password,
            security = ProxyProfile.SECURITY_TLS, // TUIC v5 always runs over QUIC+TLS
            sni = (params["sni"] ?: params["peer"]).orEmpty(),
            alpn = params["alpn"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
            allowInsecure = allowInsecure,
            tuicCongestionControl = params["congestion_control"].orEmpty().trim().lowercase(),
            tuicUdpRelayMode = params["udp_relay_mode"].orEmpty().trim().lowercase(),
        )
    }

    // --- naive+https://user:pass@host:port?sni=#name (NaïveProxy; naive+quic:// for QUIC) ---
    private fun parseNaive(uri: String): ProxyProfile? {
        val scheme = listOf("naive+https://", "naive+quic://", "naive://")
            .firstOrNull { uri.startsWith(it, true) } ?: return null
        val quic = scheme.equals("naive+quic://", true)
        val withoutScheme = uri.substring(scheme.length)
        val remark = withoutScheme.substringAfter('#', "").let(UriCodec::percentDecode)
        val beforeFragment = withoutScheme.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        var authority = beforeFragment.substringBefore('?').trimEnd('/')

        var user = ""
        var pass = ""
        val atIndex = authority.lastIndexOf('@')
        if (atIndex >= 0) {
            val userInfo = authority.substring(0, atIndex)
            user = UriCodec.percentDecode(userInfo.substringBefore(':'))
            pass = UriCodec.percentDecode(userInfo.substringAfter(':', ""))
            authority = authority.substring(atIndex + 1)
        }
        val hostPort = UriCodec.splitHostPort(authority)
        val host = hostPort?.first ?: authority.trim('[', ']')
        val port = hostPort?.second ?: 443 // naive default (HTTPS)
        if (host.isBlank()) return null

        val params = UriCodec.parseQuery(query)
        return ProxyProfile(
            tag = remark,
            type = ProxyProfile.TYPE_NAIVE,
            server = host,
            serverPort = port,
            username = user,
            password = pass,
            // Naive IS HTTPS (or QUIC): TLS mandatory; the cronet outbound rejects insecure/alpn/utls,
            // so only sni is carried over.
            security = ProxyProfile.SECURITY_TLS,
            sni = (params["sni"] ?: params["peer"]).orEmpty(),
            naiveQuic = quic || params["network"]?.equals("quic", true) == true,
        )
    }

    // --- sstp://user:pass@host:port?sni=...#name (SSTP; Secure Socket Tunneling Protocol) ---
    private fun parseSstp(uri: String): ProxyProfile? {
        val withoutScheme = uri.substring("sstp://".length)
        val remark = withoutScheme.substringAfter('#', "").let(UriCodec::percentDecode)
        val beforeFragment = withoutScheme.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        var authority = beforeFragment.substringBefore('?').trimEnd('/')

        var user = ""
        var pass = ""
        val atIndex = authority.lastIndexOf('@')
        if (atIndex >= 0) {
            val userInfo = authority.substring(0, atIndex)
            user = UriCodec.percentDecode(userInfo.substringBefore(':'))
            pass = UriCodec.percentDecode(userInfo.substringAfter(':', ""))
            authority = authority.substring(atIndex + 1)
        }
        val hostPort = UriCodec.splitHostPort(authority)
        val host = hostPort?.first ?: authority.trim('[', ']')
        val port = hostPort?.second ?: 443 // SSTP default is 443
        if (host.isBlank()) return null

        val params = UriCodec.parseQuery(query)
        val username = user.ifBlank { params["user"] ?: params["username"].orEmpty() }
        val password = pass.ifBlank { params["pass"] ?: params["password"].orEmpty() }
        val allowInsecure = params["allowInsecure"] == "1" || params["insecure"] == "1" ||
            params["insecure"]?.equals("true", true) == true

        return ProxyProfile(
            tag = remark.ifBlank { "SSTP $host" },
            type = ProxyProfile.TYPE_SSTP,
            server = host,
            serverPort = port,
            username = username,
            password = password,
            security = ProxyProfile.SECURITY_TLS,
            sni = (params["sni"] ?: params["peer"] ?: host).trim(),
            allowInsecure = allowInsecure,
        )
    }

    // --- ss://  (SIP002: base64(method:password)@host:port ; or legacy base64(all)) ---
    private fun parseShadowsocks(uri: String): ProxyProfile? {
        val withoutScheme = uri.substring("ss://".length)
        val remark = withoutScheme.substringAfter('#', "").let(UriCodec::percentDecode)
        val body = withoutScheme.substringBefore('#').substringBefore('?')

        val atIndex = body.lastIndexOf('@')
        val method: String
        val password: String
        val host: String
        val port: Int
        if (atIndex > 0) {
            // SIP002: userinfo may be base64(method:password) or plain method:password
            val userInfoRaw = body.substring(0, atIndex)
            val userInfo = if (userInfoRaw.contains(':')) {
                userInfoRaw
            } else {
                SubscriptionDecoder.decodeBase64Chunk(userInfoRaw) ?: return null
            }
            val colon = userInfo.indexOf(':')
            if (colon <= 0) return null
            method = userInfo.substring(0, colon)
            password = userInfo.substring(colon + 1)
            val (h, p) = UriCodec.splitHostPort(body.substring(atIndex + 1)) ?: return null
            host = h; port = p
        } else {
            // Legacy: whole body is base64(method:password@host:port)
            val decoded = SubscriptionDecoder.decodeBase64Chunk(body) ?: return null
            val at = decoded.lastIndexOf('@')
            if (at <= 0) return null
            val userInfo = decoded.substring(0, at)
            val colon = userInfo.indexOf(':')
            if (colon <= 0) return null
            method = userInfo.substring(0, colon)
            password = userInfo.substring(colon + 1)
            val (h, p) = UriCodec.splitHostPort(decoded.substring(at + 1)) ?: return null
            host = h; port = p
        }
        if (method.isBlank() || password.isBlank() || host.isBlank()) return null

        return ProxyProfile(
            tag = remark,
            type = ProxyProfile.TYPE_SHADOWSOCKS,
            server = host,
            serverPort = port,
            method = method,
            password = password,
        )
    }
}
