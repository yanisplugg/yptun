package org.olcbox.app.vpn.xray

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.olcbox.app.data.model.FakeDnsSpec
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.TrafficSettings
import org.olcbox.app.vpn.RustConfigGen
import org.olcbox.app.vpn.warp.WarpRelay

/**
 * Builds an Xray-core JSON configuration from a [ProxyProfile]. Mirrors [org.olcbox.app.vpn.singbox.SingBoxConfig]
 * but in Xray's schema, and additionally supports the xhttp transport (which sing-box lacks).
 *
 * Produces a SOCKS inbound on [listenPort] (consumed by the TUN bridge) and a proxy outbound.
 * When [olcrtcChainPort] is set, the proxy outbound is chained through olcRTC's local SOCKS.
 */
object XrayConfig {

    private const val PROXY_TAG = "proxy"
    // Main (first-hop) proxy when a second/cascade proxy is present: the second exits as PROXY_TAG and
    // dials THROUGH this. With no second proxy the main itself is PROXY_TAG (the exit).
    private const val PROXY_BASE_TAG = "proxy-base"
    // Cascade exit added on top of a VERBATIM config: dials through the config's own main proxy tag
    // (which may itself be "proxy"), so it must be a distinct tag.
    private const val CASCADE_EXIT_TAG = "cascade-exit"
    // Loopback-SOCKS relay used to chain a 2nd proxy over an xhttp/splithttp MAIN (which can't be a
    // sub-dialer): the exit dials its server through CASCADE_LOOP_OUT_TAG (a local socks outbound),
    // whose CASCADE_LOOP_IN_TAG inbound is routed to the real xhttp main (now a normal outbound).
    private const val CASCADE_LOOP_IN_TAG = "cascade-loop-in"
    private const val CASCADE_LOOP_OUT_TAG = "cascade-loop-out"
    private const val OLCRTC_TAG = "olcrtc-out"
    private const val WG_BASE_TAG = "wireguard-base"
    private const val WARP_RELAY_IN_TAG = "warp-relay-in"
    private const val WARP_OUT_TAG = "warp-out"

    // FakeDNS synthetic-IP pool (matches the v2rayNG/Happ default).
    private const val FAKEDNS_SERVER = "fakedns"
    private const val FAKEDNS_POOL = "198.18.0.0/15"

    /**
     * The IPv6 fake pool. Our own [fakeDnsPool] is IPv4-only, but a user's verbatim config (or a
     * subscription's) can define one, and it is the same range sing-box uses — so the "never route a
     * synthetic address direct" rule covers both.
     */
    private const val FAKEDNS_POOL6 = "fc00::/18"
    private const val FAKEDNS_POOL_SIZE = 65535

    private val json = Json { prettyPrint = true }

    /**
     * `domainStrategy` for the `direct` (freedom) outbound. CRITICAL on Android: with the default
     * `AsIs`, freedom hands the bare hostname to Go's system resolver, which can't resolve on Android
     * (no usable /etc/resolv.conf, and the process is unbound from any network once connected) — so
     * `domain:ru → direct` "did nothing" on xray (RU sites never resolved) while sing-box worked.
     * Forcing `UseIP*` makes xray resolve direct destinations through its own `dns` block (queried over
     * protected sockets) before dialing, mirroring sing-box's direct outbound. Family-matched so it
     * stays consistent with the ipv4_only/ipv6_only enforcement.
     */
    private fun directDomainStrategy(traffic: TrafficSettings): String = when (traffic.domainStrategy) {
        // Force* (not Use*): also REFUSES a raw IP-literal of the wrong family. UseIPv4 only resolved
        // DOMAINS to IPv4 — a direct site reached by an IPv6 LITERAL (e.g. an app's own-DoH AAAA, or a
        // geoip:ru match on a v6 address) was still dialed over real IPv6, the leak the user reported on
        // `domain:ru/geosite:ru/geoip:ru → direct` under prefer_ipv4. ForceIPv4 drops that v6 entirely.
        "ipv6_only" -> "ForceIPv6"
        // ipv4_only AND the hybrid prefer_* strategies all force the DIRECT (freedom) outbound to IPv4.
        // Hybrid would otherwise resolve direct/bypass destinations dual-stack (UseIP) and dial the
        // user's REAL IPv6 for domain:ru → direct, leaking it. Pinning direct to IPv4 keeps bypass
        // traffic off real IPv6; proxied traffic is unaffected (it exits via the proxy's own IP).
        else -> "ForceIPv4"
    }

    /**
     * Major DNS providers that serve DNS-over-HTTPS on their well-known IP with a cert that carries the
     * IP as a SAN — so `https://<ip>/dns-query` needs NO bootstrap resolution and can't be MITM'd.
     */
    private val DOH_IP_PROVIDERS = setOf(
        "8.8.8.8", "8.8.4.4",                 // Google
        "1.1.1.1", "1.0.0.1",                 // Cloudflare
        "9.9.9.9", "149.112.112.112",         // Quad9
        "223.5.5.5", "223.6.6.6",             // AliDNS
    )

    /**
     * Xray has no DNS-over-TLS client (only udp/tcp/https/quic), so a `tls://host[:port]` resolver
     * the user typed is sent as DoH on the same host (`https://host/dns-query`) — every common DoT
     * provider (Cloudflare, Google, Quad9, AdGuard…) serves DoH there too. Anything else is as typed.
     */
    private fun xrayDns(server: String): String {
        val s = server.trim()
        if (!s.startsWith("tls://", ignoreCase = true)) return pinKnownDohHost(s)
        val host = s.substring(6).substringBefore("/").let {
            if (it.startsWith("[")) it.substringBefore("]") + "]" else it.substringBefore(":")
        }
        return pinKnownDohHost("https://$host/dns-query")
    }

    /** Well-known DoH hostnames → the IP whose certificate carries it as a SAN (see [DOH_IP_PROVIDERS]). */
    private val DOH_HOST_IPS = mapOf(
        "cloudflare-dns.com" to "1.1.1.1",
        "one.one.one.one" to "1.1.1.1",
        "dns.google" to "8.8.8.8",
        "dns.quad9.net" to "9.9.9.9",
        "dns.alidns.com" to "223.5.5.5",
    )

    /**
     * `https://cloudflare-dns.com/dns-query` → `https://1.1.1.1/dns-query` (same for Google/Quad9/AliDNS).
     * A hostname DoH makes Xray resolve that host first through the very DNS it is configuring; behind a
     * proxy that lookup stalls until the 4s deadline and every uncached domain pays it. The IP form needs
     * no bootstrap and is pinned to the proxy by [remoteDnsEndpoints]. Other hosts/paths are left as typed.
     */
    private fun pinKnownDohHost(s: String): String {
        if (!s.startsWith("https://", ignoreCase = true)) return s
        val rest = s.substring(8)
        val host = rest.substringBefore('/').lowercase()
        val path = rest.substringAfter('/', "")
        val ip = DOH_HOST_IPS[host] ?: return s
        return if (path.isEmpty() || path == "dns-query") "https://$ip/dns-query" else s
    }

    /**
     * Rewrites an UPSTREAM (proxied) DNS resolver so it survives an exit that blocks plain DNS. The
     * remote resolvers ride the proxy/cascade, and a splithttp/cascade exit that drops UDP:53 *and*
     * TCP:53 to 8.8.8.8/1.1.1.1 made every lookup wait out a 4s serial timeout → "record not found" →
     * ERR_CONNECTION_ABORTED. So:
     *  - a known major provider IP → DNS-over-HTTPS on its own IP (`https://<ip>/dns-query`): rides
     *    443 like normal traffic, no bootstrap (IP-SAN cert), can't be port-53-blocked.
     *  - any other bare IP → DNS-over-TCP (`tcp://<ip>`): reliable stream, still better than UDP.
     *  - a server that already carries a scheme (udp/tcp/https/quic), a hostname, or `fakedns` is left
     *    EXACTLY as the user set it (a hostname DoH would need its own bootstrap; don't touch it).
     * Direct DNS is deliberately NOT routed through this — it's queried for direct/RU domains where
     * plain UDP is fine.
     */
    private fun proxiedDns(server: String): String {
        val s = xrayDns(server)
        if (s.isEmpty() || s.contains("://") || s == FAKEDNS_SERVER) return s
        if (s in DOH_IP_PROVIDERS) return "https://$s/dns-query"
        val isIpv4 = s.all { it.isDigit() || it == '.' } && s.count { it == '.' } == 3
        val isIpv6 = s.contains(':') && s.all { it.isDigit() || (it in 'a'..'f') || (it in 'A'..'F') || it == ':' }
        return if (isIpv4 || isIpv6) "tcp://$s" else s
    }

    /**
     * Xray's own DNS client has no `detour`: the connection it opens to a REMOTE resolver (a DoH server,
     * a TCP resolver…) is routed like any other, so a routing profile's `direct` bucket could send it out
     * of the tunnel — onto a network that intercepts DoH and answers with a block page ("failed to handle
     * DOH response … segment prefix is reserved"). Returns the hosts of the user's REMOTE resolvers as
     * (domain, ip) so the routing can pin them to the proxy, as «Удалённый DNS (через прокси)» promises.
     * The direct resolver, `+local` servers, fakedns/localhost and private addresses are left alone.
     */
    internal fun remoteDnsEndpoints(traffic: TrafficSettings): Pair<List<String>, List<String>> {
        val domains = linkedSetOf<String>()
        val ips = linkedSetOf<String>()
        for (raw in listOf(traffic.remoteDns, traffic.remoteDns2)) {
            val s = proxiedDns(raw).trim()
            if (s.isEmpty() || s == FAKEDNS_SERVER || s.equals("localhost", ignoreCase = true)) continue
            val scheme = s.substringBefore("://", "")
            if (scheme.contains("+local")) continue
            val authority = s.substringAfter("://").substringBefore('/')
            val host = if (authority.startsWith("[")) authority.substringAfter('[').substringBefore(']')
            else if (authority.count { it == ':' } == 1) authority.substringBefore(':') else authority
            if (host.isBlank()) continue
            val isIp = host.contains(':') || host.all { it.isDigit() || it == '.' }
            when {
                !isIp -> domains += "full:${host.lowercase()}"
                !isPrivateDnsHost(host) -> ips += host
            }
        }
        return domains.toList() to ips.toList()
    }

    private fun isPrivateDnsHost(ip: String): Boolean {
        if (ip.contains(':')) return ip == "::1" || ip.startsWith("fe80", ignoreCase = true) || ip.startsWith("fc") || ip.startsWith("fd")
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 169 && p[1] == 254)
    }

    // --- FakeDNS building blocks (shared by build() and prepareRaw()) ---

    /**
     * Routing rules that hijack DNS (port 53 both networks, TCP/853 DoT) to the `dns-out` outbound.
     *
     * Scoped to the app's own SOCKS inbound: xray's DNS client dials its upstreams from NO inbound, and
     * [proxiedDns] hands it `tcp://<ip>` servers — an unscoped tcp/53 rule would hijack those back into
     * `dns-out` and loop. TCP/53 has to be covered because desktop fronts xray with a sing-box TUN that
     * forwards the hijacked system DNS as a SOCKS5 CONNECT to port 53 (`preferTcpRemoteDns`), never as
     * UDP — so with UDP-only hijacking the config's FakeDNS was simply never consulted on PC.
     */
    private fun dnsHijackRules(): List<JsonObject> = listOf(
        buildJsonObject {
            put("type", "field"); putJsonArray("inboundTag") { add("socks-in") }
            put("port", 53); put("outboundTag", "dns-out")
        },
        buildJsonObject {
            put("type", "field"); putJsonArray("inboundTag") { add("socks-in") }
            put("network", "tcp"); put("port", 853); put("outboundTag", "dns-out")
        },
    )

    /** The `dns` protocol outbound that answers hijacked queries (tag `dns-out`). */
    private fun dnsOutOutbound(): JsonObject = buildJsonObject {
        put("tag", "dns-out")
        put("protocol", "dns")
        putJsonObject("settings") { put("nonIPQuery", "skip") }
    }

    /** A single synthetic-IP pool entry for the top-level `fakedns` array. */
    private fun fakeDnsPool(ipPool: String? = null): JsonObject = buildJsonObject {
        put("ipPool", ipPool?.takeIf { it.isNotBlank() } ?: FAKEDNS_POOL)
        put("poolSize", FAKEDNS_POOL_SIZE)
    }

    /** Returns [sniffing] with `fakedns` ensured in destOverride (building a default block if null). */
    private fun sniffingWithFakeDns(sniffing: JsonObject?): JsonObject = buildJsonObject {
        val existing = (sniffing?.get("destOverride") as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: listOf("http", "tls", "quic")
        sniffing?.forEach { (k, v) -> if (k != "destOverride" && k != "enabled") put(k, v) }
        put("enabled", true)
        putJsonArray("destOverride") {
            existing.forEach { add(it) }
            if ("fakedns" !in existing) add("fakedns")
        }
    }

    fun build(
        profile: ProxyProfile,
        listenPort: Int,
        listenHost: String = "127.0.0.1",
        socksUsername: String = "",
        socksPassword: String = "",
        olcrtcChainPort: Int? = null,
        olcrtcChainUser: String = "",
        olcrtcChainPass: String = "",
        logLevel: String = "debug",
        traffic: TrafficSettings = TrafficSettings(),
        // VK-TURN chain: when set, [profile] dials its server THROUGH this WireGuard outbound (the
        // WG-over-VK base). Mirrors SingBoxConfig.wireguardBase. The ProxyProfile carries the
        // sing-box-format WG outbound in [ProxyProfile.rawOutbound]; we convert it to Xray schema.
        wireguardBase: ProxyProfile? = null,
        // When set, the `routing` block is generated from this profile (direct/block/proxy buckets
        // with geosite:/geoip:/domain: selectors) and its dns.hosts are merged. The referenced
        // geoip.dat/geosite.dat must be present in XRAY_LOCATION_ASSET.
        routingProfile: org.olcbox.app.data.model.RoutingProfile? = null,
        // Block QUIC (UDP/443) so clients fall back to TCP. MUST be false for UDP-capable tunnels
        // (VK-TURN / WireGuard) which carry QUIC natively — blocking it there breaks those engines.
        blockQuic: Boolean = true,
        blockClientQuic: Boolean = false,
        // Family enforcement (the opposite-family blackhole + IPIfNonMatch routing-resolve that ipv4_only/
        // prefer_ipv4/ipv6_only turn on). IPIfNonMatch makes Xray resolve EVERY domain for routing, and
        // those DNS lookups egress via the proxy — i.e. through the tunnel. On a very slow tunnel (MasterDNS:
        // payload inside DNS queries) that adds a tunnel round-trip to every connection and stalls all traffic. Pass false
        // there: the bridge already drops client IPv6 for ipv4 modes, so the family stays pinned without
        // forcing per-connection resolution over the tunnel.
        forceFamilyResolve: Boolean = true,
        // Chain the main proxy through its detour with sockopt.dialerProxy (socket-level) instead of
        // proxySettings (proxy-level). proxySettings re-wraps the outbound and DROPS its own transport —
        // a vless+reality / xtls-vision exit then sends a malformed handshake and the server resets the
        // connection ("vless → connection reset" over MasterDNS). dialerProxy keeps the full vless/TLS/flow
        // intact and only routes the underlying socket through the detour. Set for the MasterDNS chain.
        chainViaDialerProxy: Boolean = false,
        // For VK-TURN / MasterDNS: the base tunnel (WireGuard / MasterDNS SOCKS) is the MANDATORY transport, so a
        // routing rule's `direct` bucket must NOT leak to the real network — it should still exit through
        // the base tunnel (at the VK / MasterDNS-сервер). When true, the `direct` outbound dials through the
        // base detour instead of dialing the destination on the real interface. So routing only chooses
        // base-tunnel-exit (direct) vs second-proxy-exit (proxy); nothing ever bypasses the tunnel.
        directViaBase: Boolean = false,
        // Send LAN/private ranges straight out (not through the proxy) so local-network devices stay
        // reachable — the global "Обход LAN" toggle. Only applied when the `direct` outbound is the
        // REAL network ([directViaBase] == false); for VK-TURN/MasterDNS base-detour exits LAN must keep
        // tunnelling, so this is ignored there (the toggle still governs the sing-box path the same way).
        bypassLan: Boolean = true,
        // Optional SECOND proxy chained ON TOP of [profile] (the main). When present, traffic exits via
        // this proxy (tag [PROXY_TAG], emitted first so it's Xray's default outbound) which dials THROUGH
        // the main (tag [PROXY_BASE_TAG]); the main dials through olcRTC/WG. So: client → [olcRTC/WG] →
        // main → second → internet. Null = the main proxy is the single exit (PROXY_TAG), as before.
        secondProfile: ProxyProfile? = null,
        // AmneziaWG-on-the-server WARP: [secondProfile] is the local awgproxy SOCKS (the exit, NO detour)
        // and this loopback UDP listener forwards AWG's wire packets to the WARP endpoint THROUGH the main
        // proxy, so the AWG tunnel rides inside the main hop. See [WarpRelay].
        warpRelay: WarpRelay? = null,
        // WARP client mode: the main proxy dials through a WARP tunnel (WG base / AWG SOCKS) at SOCKET level, so
        // its XTLS Vision `flow` still works over that stream. The generic chain detours drop the flow (needed
        // for olcRTC/MasterDNS), which makes a Vision server reject the client — keep it for WARP.
        keepFlowOnChain: Boolean = false,
        // FakeDNS translated from an imported JSON config (fakeip pool + dns.hosts blackholes) — the
        // PER-LOCATION spec the sing-box path already honors via SingBoxConfig.fakeDnsSpec. Without it
        // this path saw only the (removed, always-false) global [TrafficSettings.fakeDnsEnabled], so a
        // subscription's FakeDNS silently vanished whenever the location ran on Xray instead of
        // sing-box (explicit core choice, the app-wide default, blockRuDomains or a dnsHosts profile).
        fakeDnsSpec: FakeDnsSpec? = null,
        // Outbound handshake budget (seconds). Xray's default is only 4s — far too short when the proxy
        // is chained over an ultra-slow tunnel (MasterDNS: SOCKS5 greeting+CONNECT to the VPS, then the VPS's
        // dial to the proxy server, then the vless/TLS handshake, all round-tripping over DNS). Xray
        // then aborts mid-handshake → "connection reset" for EVERY transport. null = leave Xray's default.
        handshakeTimeoutSec: Int? = null,
    ): String {
        // Fast path via Rust yptun-core/yptun-ffi. Skip when Kotlin-only blockClientQuic is active.
        if (!blockClientQuic) {
            val rustResult = runCatching {
                val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
                val profileJson = codec.encodeToString(ProxyProfile.serializer(), profile)
                val optionsObj = buildJsonObject {
                    put("listen_port", listenPort)
                    put("listen_host", listenHost)
                    put("socks_username", socksUsername)
                    put("socks_password", socksPassword)
                    olcrtcChainPort?.let { put("olcrtc_chain_port", it) }
                    put("olcrtc_chain_user", olcrtcChainUser)
                    put("olcrtc_chain_pass", olcrtcChainPass)
                    put("log_level", logLevel)
                    put("traffic", codec.encodeToJsonElement(TrafficSettings.serializer(), traffic))
                    wireguardBase?.let { put("wireguard_base", codec.encodeToJsonElement(ProxyProfile.serializer(), it)) }
                    routingProfile?.let {
                        put("routing_profile", codec.encodeToJsonElement(org.olcbox.app.data.model.RoutingProfile.serializer(), it))
                    }
                    put("block_quic", blockQuic)
                    put("force_family_resolve", forceFamilyResolve)
                    put("chain_via_dialer_proxy", chainViaDialerProxy)
                    put("direct_via_base", directViaBase)
                    put("bypass_lan", bypassLan)
                    secondProfile?.let { put("second_profile", codec.encodeToJsonElement(ProxyProfile.serializer(), it)) }
                    warpRelay?.let { wr ->
                        putJsonObject("warp_relay") {
                            put("listen_port", wr.listenPort)
                            put("target_host", wr.targetHost)
                            put("target_port", wr.targetPort)
                        }
                    }
                    put("keep_flow_on_chain", keepFlowOnChain)
                    fakeDnsSpec?.let { put("fake_dns_spec", codec.encodeToJsonElement(FakeDnsSpec.serializer(), it)) }
                    handshakeTimeoutSec?.let { put("handshake_timeout_sec", it) }
                }
                RustConfigGen.buildXrayConfig(profileJson, optionsObj.toString())
            }.getOrNull()
            if (rustResult != null) return rustResult
        }
        // The routing profile may carry its own DNS (e.g. the China preset); see withProfileDns.
        val traffic = traffic.withProfileDns(routingProfile)
        // Cascade over an xhttp/splithttp MAIN: Xray's splithttp transport can be NEITHER a
        // sockopt.dialerProxy sub-dialer NOR a proxySettings target, so the 2nd-proxy exit can't reach
        // its server "through" the main (→ "failed to find an available destination > EOF" = the user's
        // "xhttp + 2nd tcp proxy = нет соединения"). Route the exit through a local SOCKS loopback
        // instead; the main ([PROXY_BASE_TAG]) then runs as an ORDINARY outbound that just proxies the
        // TCP to the 2nd server. Same fix as prepareRaw(). Non-xhttp mains keep the direct dialerProxy.
        // Either the (legacy) global toggle or a per-location spec turns the FakeDNS plumbing on.
        val fakeEnabled = traffic.fakeDnsEnabled || fakeDnsSpec != null
        // The spec's dns.hosts blackholes (domain -> 0.0.0.0), reproduced as Xray `regexp:` hosts.
        val fakeBlockRegex = fakeDnsSpec?.blockRegex.orEmpty().filter { it.isNotBlank() }
        val cascadeMainIsXhttp = profile.network == ProxyProfile.NETWORK_XHTTP
        // A WARP exit (WireGuard outbound / AWG SOCKS) never uses the SOCKS loopback relay: the WireGuard exit
        // dials the main directly (sockopt.dialerProxy works for xhttp mains too) and the AWG exit is local.
        val secondIsWarp = secondProfile?.type == "wireguard" || warpRelay != null
        val cascadeLoopActive = secondProfile?.isComplete() == true && cascadeMainIsXhttp && !secondIsWarp
        // Internal loopback SOCKS port: one above the app's listen port (127.0.0.1 only, not exposed).
        val cascadeLoopPort = listenPort + 1
        val config = buildJsonObject {
            putJsonObject("log") { put("loglevel", logLevel) }

            // Stretch the handshake (and idle) budget for slow chained tunnels so Xray doesn't kill a
            // still-completing handshake. Only emitted when a caller asks for it (e.g. MasterDNS).
            if (handshakeTimeoutSec != null) {
                putJsonObject("policy") {
                    putJsonObject("levels") {
                        putJsonObject("0") {
                            put("handshake", handshakeTimeoutSec)
                            put("connIdle", 600)
                            // Generous half-close drain (defaults are 2s/5s) so a peer that finished one
                            // direction isn't cut while the other still trickles over the slow tunnel.
                            put("uplinkOnly", 30)
                            put("downlinkOnly", 30)
                        }
                    }
                }
            }

            putJsonObject("dns") {
                val profileHosts = routingProfile?.dnsHosts ?: emptyMap()
                if (traffic.blockRuDomains || profileHosts.isNotEmpty() || fakeBlockRegex.isNotEmpty()) {
                    putJsonObject("hosts") {
                        if (traffic.blockRuDomains) RuBlocklist.hostRegexps.forEach { put(it, "0.0.0.0") }
                        // The imported config's own blackholes, back in Xray's own schema.
                        fakeBlockRegex.forEach { put("regexp:$it", "0.0.0.0") }
                        profileHosts.forEach { (k, v) -> put(k, v) }
                    }
                }
                putJsonArray("servers") {
                    // FakeDNS first so sniffed domains get a synthetic IP before the real resolvers.
                    if (fakeEnabled) add(FAKEDNS_SERVER)
                    // Remote resolvers ride the proxy/cascade → DoH-over-443 (major IPs) or DNS-over-TCP
                    // so they aren't dropped by an exit that blocks port 53 (the 4s-serial-timeout →
                    // ERR_CONNECTION_ABORTED bug).
                    add(proxiedDns(traffic.remoteDns))
                    if (traffic.remoteDns2.isNotBlank()) add(proxiedDns(traffic.remoteDns2))
                    add(xrayDns(traffic.directDns))
                }
                put("queryStrategy", traffic.xrayQueryStrategy())
            }

            // Synthetic-IP pool for FakeDNS (apps see 198.18.x.x; the domain is recovered via the
            // socks inbound's `fakedns` sniffing and resolved behind the proxy).
            if (fakeEnabled) {
                putJsonArray("fakedns") { add(fakeDnsPool(fakeDnsSpec?.inet4Range)) }
            }

            putJsonArray("inbounds") {
                addJsonObject {
                    put("tag", "socks-in")
                    put("listen", listenHost)
                    put("port", listenPort)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("udp", true)
                        if (socksUsername.isNotBlank()) {
                            put("auth", "password")
                            putJsonArray("accounts") {
                                addJsonObject {
                                    put("user", socksUsername)
                                    put("pass", socksPassword)
                                }
                            }
                        } else {
                            put("auth", "noauth")
                        }
                    }
                    putJsonObject("sniffing") {
                        // Expert mode can disable sniffing or switch it to route-only (sniff for routing
                        // but keep dialing the original destination). Sniffing ON is required for
                        // `domain:` rules to match by SNI/Host — the usual reason domain:ru "does nothing".
                        val expert = routingProfile?.expertEnabled == true
                        put("enabled", if (expert) routingProfile!!.xraySniffing else true)
                        putJsonArray("destOverride") {
                            add("http"); add("tls"); add("quic")
                            // Recover the real domain from a FakeDNS synthetic-IP connection.
                            if (fakeEnabled) add("fakedns")
                        }
                        if (expert && routingProfile!!.xrayRouteOnly) put("routeOnly", true)
                    }
                }
                // AWG WARP relay (Server mode): UDP in on loopback → forwarded to the WARP endpoint (dokodemo),
                // routed to the main proxy by the rule below.
                if (warpRelay != null) addJsonObject {
                    put("tag", WARP_RELAY_IN_TAG)
                    put("listen", "127.0.0.1")
                    put("port", warpRelay.listenPort)
                    put("protocol", "dokodemo-door")
                    putJsonObject("settings") {
                        put("address", warpRelay.targetHost)
                        put("port", warpRelay.targetPort)
                        put("network", "udp")
                    }
                }
                // Loopback SOCKS relay for the xhttp-main cascade (127.0.0.1 only, not exposed). Its
                // traffic is routed straight to the xhttp main ([PROXY_BASE_TAG]) by the rule below.
                if (cascadeLoopActive) addJsonObject {
                    put("tag", CASCADE_LOOP_IN_TAG)
                    put("listen", "127.0.0.1")
                    put("port", cascadeLoopPort)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("udp", true)
                        if (socksUsername.isNotBlank()) {
                            put("auth", "password")
                            putJsonArray("accounts") {
                                addJsonObject {
                                    put("user", socksUsername)
                                    put("pass", socksPassword)
                                }
                            }
                        } else {
                            put("auth", "noauth")
                        }
                    }
                }
            }

            val wgBaseOutbound = wireguardBase?.let { buildWireguardBaseOutbound(it) }
            // The main proxy dials through the WG base (VK-TURN) when present, else olcRTC (Chain).
            val baseDetour = if (wgBaseOutbound != null) WG_BASE_TAG else null
            // The base tunnel's exit tag (WG for VK-TURN, MasterDNS SOCKS for MasterDNS). Used to keep `direct`
            // traffic on the tunnel when [directViaBase].
            val baseExitTag = when {
                wgBaseOutbound != null -> WG_BASE_TAG
                olcrtcChainPort != null -> OLCRTC_TAG
                else -> null
            }
            val directDialsBase = directViaBase && baseExitTag != null
            val second = secondProfile?.takeIf { it.isComplete() }
            val secondIsWireguard = second?.type == "wireguard"
            putJsonArray("outbounds") {
                if (second != null) {
                    if (warpRelay != null) {
                        // AWG WARP exit (Server mode): awgproxy's local SOCKS is the exit (PROXY_TAG, bare — it is
                        // loopback); its UDP rides the main (PROXY_BASE_TAG, added below) via the relay.
                        add(buildProxyOutbound(second, chained = false, traffic = traffic, tag = PROXY_TAG))
                    } else if (secondIsWireguard) {
                        // WARP (WireGuard) as SECOND proxy (Server mode): traffic exits via WireGuard outbound (tag PROXY_TAG)
                        // which dials through the main proxy (PROXY_BASE_TAG via sockopt.dialerProxy).
                        val wgExit = buildWireguardBaseOutbound(second, tag = PROXY_TAG, detourTag = PROXY_BASE_TAG)
                        if (wgExit != null) add(wgExit)
                    } else {
                        // Cascade: traffic exits via the SECOND proxy (tag PROXY_TAG, emitted FIRST so it is
                        // Xray's default outbound), which dials THROUGH the main (PROXY_BASE_TAG); the main
                        // dials through olcRTC/WG. Keeping the second as PROXY_TAG means the default route and
                        // routing rules transparently use the real exit.
                        add(
                            buildProxyOutbound(
                                second,
                                chained = false,
                                traffic = traffic,
                                // xhttp main can't sub-dial → the exit dials through the SOCKS loopback
                                // (which routes to the main). Otherwise it dials directly through the main.
                                detourTagOverride = if (cascadeLoopActive) CASCADE_LOOP_OUT_TAG else PROXY_BASE_TAG,
                                tag = PROXY_TAG,
                                // Force dialerProxy over the loopback so the exit's OWN transport is preserved.
                                chainViaDialerProxy = cascadeLoopActive,
                                // The exit server still expects Vision when the base is a SOCKS tunnel.
                                preserveFlow = cascadeLoopActive || profile.type == "socks",
                            )
                        )
                    }
                    add(
                        buildProxyOutbound(
                            profile,
                            chained = olcrtcChainPort != null,
                            traffic = traffic,
                            detourTagOverride = baseDetour,
                            tag = PROXY_BASE_TAG,
                            // Pack the loopback's many per-flow connections onto few main H2 tunnels.
                            //
                            // Mux.Cool is deliberately NOT forced on here any more. It killed the whole
                            // cascade outright: reproduced against the user's own two servers with a
                            // standalone xray-core running this exact config —
                            //   proxy/vless/outbound: tunneling request to tcp:v1.mux.cool:9527 via <main>
                            //   common/mux: failed to read metadata > io: read/write on closed pipe
                            //   transport/internet/splithttp: failed to POST https://<main>/… > EOF
                            // and every request after it EOF'd instantly. Drop the mux block and the inner
                            // hop establishes ("tunneling request to tcp:<2nd server>:443 via <main>").
                            // xhttp already multiplexes at the transport layer, so xmux above is enough.
                            xhttpHighConcurrency = cascadeLoopActive,
                            // …and keep the global "Mux" traffic toggle off this hop for the same reason.
                            suppressMux = cascadeLoopActive,
                        )
                    )
                    // The relay's socks outbound (loops back to the xhttp main, which dials the 2nd server).
                    if (cascadeLoopActive) addJsonObject {
                        put("tag", CASCADE_LOOP_OUT_TAG)
                        put("protocol", "socks")
                        putJsonObject("settings") {
                            putJsonArray("servers") {
                                addJsonObject {
                                    put("address", "127.0.0.1")
                                    put("port", cascadeLoopPort)
                                    if (socksUsername.isNotBlank()) {
                                        putJsonArray("users") {
                                            addJsonObject {
                                                put("user", socksUsername)
                                                put("pass", socksPassword)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Single hop: the main proxy IS the exit (tag PROXY_TAG), dialing through olcRTC/WG.
                    add(
                        buildProxyOutbound(
                            profile,
                            chained = olcrtcChainPort != null,
                            traffic = traffic,
                            detourTagOverride = baseDetour,
                            tag = PROXY_TAG,
                            chainViaDialerProxy = chainViaDialerProxy,
                            // WARP client mode keeps the Vision flow (see [keepFlowOnChain]).
                            preserveFlow = keepFlowOnChain,
                        )
                    )
                }
                if (wgBaseOutbound != null) add(wgBaseOutbound)
                addJsonObject {
                    put("tag", "direct")
                    put("protocol", "freedom")
                    putJsonObject("settings") {
                        // Resolve direct destinations via xray's own DNS, not Go's (broken on Android).
                        put("domainStrategy", directDomainStrategy(traffic))
                    }
                    // VK-TURN / MasterDNS: send `direct` traffic THROUGH the base tunnel (the MasterDNS-сервер /
                    // VK exit) instead of the real interface, so routing never bypasses the tunnel.
                    if (directDialsBase) {
                        putJsonObject("streamSettings") {
                            putJsonObject("sockopt") { put("dialerProxy", baseExitTag) }
                        }
                    }
                }
                // Always present: needed by the RU blocklist, profile block buckets AND the QUIC
                // blackhole rule below.
                addJsonObject {
                    put("tag", "block")
                    put("protocol", "blackhole")
                }
                // FakeDNS: DNS queries (port 53/853) are hijacked to this dns outbound so the core
                // answers them from the fake pool / upstream instead of leaking them out.
                if (fakeEnabled) add(dnsOutOutbound())
                // TLS fragmentation outbound (DPI evasion); proxy dials through it via dialerProxy.
                if (traffic.fragmentEnabled && olcrtcChainPort == null) {
                    addJsonObject {
                        put("tag", "fragment")
                        put("protocol", "freedom")
                        putJsonObject("settings") {
                            putJsonObject("fragment") {
                                put("packets", traffic.fragmentPackets)
                                put("length", traffic.fragmentLength)
                                put("interval", traffic.fragmentInterval)
                            }
                        }
                    }
                }
                // olcRTC chain detour: the main proxy (PROXY_TAG or PROXY_BASE_TAG) dials through this.
                if (olcrtcChainPort != null) {
                    add(olcrtcSocksOutbound(OLCRTC_TAG, olcrtcChainPort, olcrtcChainUser, olcrtcChainPass))
                }
            }

            // QUIC (HTTP/3) over a TCP-only transport (xhttp/reality/ws) can't pass → ERR_QUIC_PROTOCOL
            // on Telemost/Wildberries/Google. Blackhole UDP/443 so clients fall back to TCP/HTTP2.
            val quicBlockRule = buildJsonObject {
                put("type", "field")
                put("network", "udp")
                put("port", 443)
                put("outboundTag", "block")
            }
            // FakeDNS: route DNS queries to the dns outbound so they're answered from the fake pool.
            val dnsOutRules = if (fakeEnabled) dnsHijackRules() else emptyList()
            // Blocked hosts resolve to 0.0.0.0 (dns.hosts above); blackhole anything aimed there.
            val blockZero = traffic.blockRuDomains || fakeBlockRegex.isNotEmpty()
            val blockZeroRule = buildJsonObject {
                put("type", "field")
                putJsonArray("ip") { add("0.0.0.0") }
                put("outboundTag", "block")
            }
            // Domain-strategy enforcement: blackhole the opposite IP family so ipv4_only / ipv6_only
            // forces ALL traffic onto the chosen family (even DoH apps that resolve the other one).
            // prefer_ipv4 is folded into the ipv4_only path here: on an IPv4-only ISP the user wants NO
            // tunnel IPv6, and without this the EXIT proxy's dual-stack server picks AAAA for proxied
            // domains → 2ip shows the tunnel's IPv6 even though the bridge already drops client-side v6.
            // This is the SAME recipe as ipv4_only (which works), so it adds no new failure mode.
            val familyBlockRule = when {
                !forceFamilyResolve -> null
                traffic.domainStrategy == "ipv4_only" || traffic.domainStrategy == "prefer_ipv4" -> buildJsonObject {
                    put("type", "field"); putJsonArray("ip") { add("::/0") }; put("outboundTag", "block")
                }
                traffic.domainStrategy == "ipv6_only" -> buildJsonObject {
                    put("type", "field"); putJsonArray("ip") { add("0.0.0.0/0") }; put("outboundTag", "block")
                }
                else -> null
            }
            // When forcing a family (ipv4_only/ipv6_only) we must resolve domains for routing so the
            // opposite-family blackhole below actually matches domain destinations (with AsIs it only
            // catches raw IP literals, and the remote proxy is then free to pick AAAA → IPv6 leak on
            // 2ip.io). IPIfNonMatch + queryStrategy=UseIPv4 makes Xray resolve to the chosen family.
            val forceFamily = familyBlockRule != null
            // LAN/private → real direct (only when `direct` is the real network, never on a base-detour
            // tunnel exit). Matched before the proxy buckets so local addresses never enter the tunnel.
            // Loopback chaining: the relay inbound the exit dials through MUST exit via the real xhttp
            // main ([PROXY_BASE_TAG]) — never direct/geo/quic-block/family-block (which would drop it).
            // Emitted FIRST so it wins over every other rule.
            val cascadeLoopRule = if (cascadeLoopActive) buildJsonObject {
                put("type", "field")
                putJsonArray("inboundTag") { add(CASCADE_LOOP_IN_TAG) }
                put("outboundTag", PROXY_BASE_TAG)
            } else null
            // A FakeDNS address is SYNTHETIC - it stands for the domain we handed the app and can
            // never be dialled for real, so it must reach the proxy whatever comes after. It goes
            // ahead of the LAN bypass AND of the profile's own rules, because a Happ routing profile
            // routinely carries `geoip:private -> direct`, and geoip's private list contains both fake
            // pools (198.18.0.0/15 is reserved-benchmark, fc00::/18 sits inside unique-local fc00::/7).
            // Matching there sent the connection DIRECT, out of the tunnel, and the user saw the ISP's
            // interception of the real destination as "недоверенный SSL-сертификат". Normally the
            // sniffed SNI replaces the fake address first; when sniffing cannot see it (ECH, or
            // anything that is not TLS/HTTP) the fake address is all the router has to go on.
            val fakeDnsProxyRule = if (fakeEnabled) buildJsonObject {
                put("type", "field")
                putJsonArray("ip") {
                    add(fakeDnsSpec?.inet4Range?.takeIf { it.isNotBlank() } ?: FAKEDNS_POOL)
                    add(fakeDnsSpec?.inet6Range?.takeIf { it.isNotBlank() } ?: FAKEDNS_POOL6)
                }
                put("outboundTag", if (directViaBase) PROXY_BASE_TAG else PROXY_TAG)
            } else null
            // The remote resolvers' own connections ride the proxy whatever the profile says (see
            // [remoteDnsEndpoints]); after the DNS hijack, before everything else.
            val remoteDnsProxyRules = remoteDnsEndpoints(traffic).let { (domains, ips) ->
                buildList {
                    val tag = if (directViaBase) PROXY_BASE_TAG else PROXY_TAG
                    if (domains.isNotEmpty()) add(buildJsonObject {
                        put("type", "field"); putJsonArray("domain") { domains.forEach { add(it) } }; put("outboundTag", tag)
                    })
                    if (ips.isNotEmpty()) add(buildJsonObject {
                        put("type", "field"); putJsonArray("ip") { ips.forEach { add(it) } }; put("outboundTag", tag)
                    })
                }
            }
            val warpRelayRule = if (warpRelay != null) buildJsonObject {
                put("type", "field")
                putJsonArray("inboundTag") { add(WARP_RELAY_IN_TAG) }
                put("outboundTag", PROXY_BASE_TAG)
            } else null
            val lanBypassRule = if (bypassLan && !directViaBase) buildJsonObject {
                put("type", "field")
                putJsonArray("ip") {
                    add("10.0.0.0/8"); add("172.16.0.0/12"); add("192.168.0.0/16")
                    add("127.0.0.0/8"); add("169.254.0.0/16")
                }
                put("outboundTag", "direct")
            } else null
            putJsonObject("routing") {
                if (routingProfile != null) {
                    // Profile routing (direct/block/proxy buckets) COMBINED with QUIC block + RU
                    // blocklist (item 5): the toggles run alongside the profile, not instead of it.
                    val base = XrayRouting.routingObject(routingProfile)
                    val baseStrategy = base["domainStrategy"] ?: JsonPrimitive("AsIs")
                    put("domainStrategy", if (forceFamily) JsonPrimitive("IPIfNonMatch") else baseStrategy)
                    putJsonArray("rules") {
                        // Loopback relay → xhttp main, before anything that could drop/redirect it.
                        cascadeLoopRule?.let { add(it) }
                        warpRelayRule?.let { add(it) }
                        // DNS hijack first so port-53/853 queries reach dns-out before any other rule.
                        dnsOutRules.forEach { add(it) }
                        if (blockClientQuic) add(quicBlockRule)
                        remoteDnsProxyRules.forEach { add(it) }
                        fakeDnsProxyRule?.let { add(it) }
                        lanBypassRule?.let { add(it) }
                        if (blockQuic && !blockClientQuic) add(quicBlockRule)
                        familyBlockRule?.let { add(it) }
                        if (blockZero) add(blockZeroRule)
                        (base["rules"] as? JsonArray)?.forEach { add(it) }
                    }
                } else {
                    put("domainStrategy", if (forceFamily) "IPIfNonMatch" else "AsIs")
                    putJsonArray("rules") {
                        cascadeLoopRule?.let { add(it) }
                        warpRelayRule?.let { add(it) }
                        dnsOutRules.forEach { add(it) }
                        if (blockClientQuic) add(quicBlockRule)
                        remoteDnsProxyRules.forEach { add(it) }
                        fakeDnsProxyRule?.let { add(it) }
                        lanBypassRule?.let { add(it) }
                        if (blockQuic && !blockClientQuic) add(quicBlockRule)
                        familyBlockRule?.let { add(it) }
                        if (blockZero) add(blockZeroRule)
                    }
                }
            }
        }
        return json.encodeToString(config)
    }

    /**
     * Prepares a user-supplied full Xray JSON config to run verbatim through xray-core: the only
     * thing we rewrite is the SOCKS inbound, so it listens on the bridge's [listenHost]:[listenPort]
     * with the expected auth. Everything else (dns.hosts, routing.rules, fakedns, outbounds…) is
     * preserved exactly as the user authored it. Returns the original text unchanged if it can't be
     * parsed (xray-core will then surface the error on start).
     */
    fun prepareRaw(
        rawConfigJson: String,
        listenPort: Int,
        listenHost: String = "127.0.0.1",
        socksUsername: String = "",
        socksPassword: String = "",
        // When set, the profile's routing buckets (e.g. domain:ru → direct) are MERGED into the user's
        // verbatim config. Without this the routing profile was silently ignored for full custom Xray
        // configs (common with server-side cascade setups), so domain:ru never went direct on vless.
        routingProfile: org.olcbox.app.data.model.RoutingProfile? = null,
        // Global FakeDNS toggle. When on AND the raw config doesn't already define `fakedns`, we inject
        // the fakedns plumbing (pool + dns server + sniffing + dns-out). A config that ALREADY carries
        // its own `fakedns` (e.g. a Remnawave/Happ subscription) is honored verbatim — never overwritten.
        fakeDnsEnabled: Boolean = false,
        // Strip geosite:/geoip: selectors from the config's OWN routing rules & dns servers. xray-core
        // FAILS TO LOAD ("open .../geosite.dat: no such file", or "failed to parse domain rule:
        // geosite:<cat>") when the matching geoip.dat/geosite.dat isn't present (blocked network can't
        // download it) or lacks a category the config used. Stripping keeps every regexp/domain/CIDR
        // rule (which do the real RU routing) so the config ALWAYS loads; only the geo-DB-dependent
        // selectors (geosite:private, geosite:telegram, geoip:private…) are dropped.
        stripGeoSelectors: Boolean = false,
        // Enforce IPv4 on a verbatim config under ipv4_only/prefer_ipv4: force every `freedom` outbound
        // to ForceIPv4 (so a DIRECT site — e.g. 2ip.ru — never dials real IPv6, even via a raw v6
        // literal; the embedded `direct` is plain freedom=AsIs and leaked) and override dns.queryStrategy
        // to UseIPv4 (A-only resolution, so dual-stack sites never learn an AAAA to attempt). The hev
        // bridge's IPv6 drop only gates tun→bridge, NOT the core's own outbound sockets — hence this.
        forceIpv4: Boolean = false,
        // Optional SECOND/cascade proxy chained on top of a verbatim config: traffic exits via this
        // proxy, which dials THROUGH the config's main proxy outbound (client → main-server →
        // second-server → internet). Only standard Xray protocols (vless/vmess/trojan/ss) can be chained
        // here — AmneziaWG/WireGuard/Hysteria2 aren't Xray exit outbounds and are ignored (logged by the
        // caller). Null = single hop.
        secondProfile: ProxyProfile? = null,
        // Cloudflare WARP over this verbatim config, through awgproxy's local SOCKS:
        //  client side — [warpChainPort]: every proxy outbound of the config dials its server through it;
        //  server side — [warpExitPort] + [warpRelay]: that SOCKS becomes the exit, and its WireGuard UDP rides
        //  the config's main proxy through the relay inbound (see [WarpRelay]).
        warpChainPort: Int? = null,
        warpExitPort: Int? = null,
        warpRelay: WarpRelay? = null,
        blockClientQuic: Boolean = false,
    ): String {
        val root = runCatching { Json.parseToJsonElement(rawConfigJson).jsonObject }.getOrNull()
            ?: return rawConfigJson
        // hosts entries that only exist to steer routing become domain rules (see liftHostsIntoRouting).
        val (configDns, configRouting) = liftHostsIntoRouting(root["dns"] as? JsonObject, root["routing"] as? JsonObject)

        // Only inject when the user's config doesn't already opt into FakeDNS (honor wins).
        val injectFake = fakeDnsEnabled && root["fakedns"] == null

        // Reuse the user's existing socks inbound (to keep its sniffing/fakedns) when present.
        val existingInbounds = (root["inbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        val templateSocks = existingInbounds.firstOrNull {
            it["protocol"]?.jsonPrimitive?.contentOrNull == "socks"
        }
        val nonSocks = existingInbounds.filter {
            val proto = it["protocol"]?.jsonPrimitive?.contentOrNull?.lowercase()
            if (proto == "socks") return@filter false
            // When authenticated SOCKS is required (e.g. TUN mode), do not expose unauthenticated HTTP/SOCKS inbounds
            if (socksUsername.isNotBlank() && proto == "http") {
                val accounts = (it["settings"] as? JsonObject)?.get("accounts") as? JsonArray
                if (accounts.isNullOrEmpty()) return@filter false
            }
            true
        }

        val socksInbound = buildJsonObject {
            put("tag", "socks-in")
            put("listen", listenHost)
            put("port", listenPort)
            put("protocol", "socks")
            putJsonObject("settings") {
                put("udp", true)
                if (socksUsername.isNotBlank()) {
                    put("auth", "password")
                    putJsonArray("accounts") {
                        addJsonObject {
                            put("user", socksUsername)
                            put("pass", socksPassword)
                        }
                    }
                } else {
                    put("auth", "noauth")
                }
            }
            // Preserve the user's sniffing block (carries fakedns/destOverride needed for hosts blocking).
            val sniffing = templateSocks?.get("sniffing") as? JsonObject
            when {
                // Injecting FakeDNS: ensure the sniffer recovers the domain from a synthetic IP.
                injectFake -> put("sniffing", sniffingWithFakeDns(sniffing))
                sniffing != null -> put("sniffing", sniffing)
                else -> putJsonObject("sniffing") {
                    put("enabled", true)
                    putJsonArray("destOverride") { add("http"); add("tls"); add("quic") }
                }
            }
        }

        // Merge profile routing (direct/block buckets) into the user's config, if requested.
        val userOutbounds = (root["outbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        val userOutboundTagList = userOutbounds.mapNotNull { it["tag"]?.jsonPrimitive?.contentOrNull }
        val userOutboundTags = userOutboundTagList.toSet()
        val userRouting = configRouting

        // CASCADE: a standard second proxy chained on top of the verbatim config. Its exit outbound
        // reaches its server THROUGH the config's main proxy outbound and becomes the default exit, so
        // traffic flows client → main-server → second-server → internet.
        val cascadeTypes = setOf(
            ProxyProfile.TYPE_VLESS, ProxyProfile.TYPE_VMESS,
            ProxyProfile.TYPE_TROJAN, ProxyProfile.TYPE_SHADOWSOCKS
        )
        val cascadeSecond = secondProfile?.takeIf { it.isComplete() && it.type in cascadeTypes }
        // The config's main proxy outbound (the protocol outbound it exits through today).
        val mainProxyOutbound = userOutbounds.firstOrNull {
            it["protocol"]?.jsonPrimitive?.contentOrNull?.lowercase() in cascadeTypes
        }
        val mainProxyTag = mainProxyOutbound?.get("tag")?.jsonPrimitive?.contentOrNull
        // Full JSON subscriptions commonly route a group of proxy outbounds through `balancerTag`
        // instead of naming one `outboundTag`. Keep that topology visible to the WARP rewrite: the
        // client side must not let an injected helper outbound join a broad selector, while the server
        // side must send app traffic to WARP but send WARP's own UDP through the original balancer.
        // Match selectors against EVERY original tagged outbound. Panel configs often balance helper
        // `freedom`/chain outbounds which in turn point at VLESS nodes; looking only at typed proxy
        // protocols makes those real, routing-referenced balancers invisible.
        val proxyBalancerPlan = rawProxyBalancerPlan(userRouting, userOutboundTagList)
        // An xhttp/splithttp MAIN can't serve as an intermediate hop: Xray's splithttp transport can be
        // NEITHER a proxySettings target NOR a sockopt.dialerProxy sub-dialer, so a 2nd proxy chained
        // "through" it (either mechanism) gets NO connection — the long-standing "xhttp + 2nd tcp proxy
        // doesn't connect". Fix: chain via a local SOCKS loopback (CASCADE_LOOP_*) so the xhttp main runs
        // as an ORDINARY outbound that just proxies the TCP to the 2nd server. Non-xhttp mains keep the
        // direct chain (proxySettings for tcp/reality, dialerProxy only when the EXIT itself is xhttp).
        val mainNetwork = (mainProxyOutbound?.get("streamSettings") as? JsonObject)
            ?.get("network")?.jsonPrimitive?.contentOrNull?.lowercase()
        val mainIsXhttp = mainNetwork == "xhttp" || mainNetwork == "splithttp"
        // Internal loopback SOCKS port: one above the app's listen port (127.0.0.1 only, not exposed).
        val cascadeLoopPort = listenPort + 1
        val warpClientActive = warpChainPort != null && mainProxyTag != null
        val warpServerActive = !warpClientActive && warpExitPort != null && warpRelay != null && mainProxyTag != null
        val cascadeOutbound = if (warpServerActive) {
            // WARP exit: bare SOCKS to the local awgproxy (loopback, so no detour), first outbound = default exit.
            olcrtcSocksOutbound(CASCADE_EXIT_TAG, warpExitPort!!, "", "")
        } else if (cascadeSecond != null && mainProxyTag != null) {
            if (mainIsXhttp) {
                buildProxyOutbound(
                    cascadeSecond,
                    chained = false,
                    // Dial the exit's socket through the loopback SOCKS (which routes to the xhttp main).
                    // Force dialerProxy so the exit's OWN transport (tcp/reality/ws/xhttp) is preserved.
                    detourTagOverride = CASCADE_LOOP_OUT_TAG,
                    tag = CASCADE_EXIT_TAG,
                    chainViaDialerProxy = true,
                    // Keep XTLS Vision flow over the clean loopback — the 2nd server requires it.
                    preserveFlow = true,
                )
            } else {
                buildProxyOutbound(
                    cascadeSecond,
                    chained = false,
                    detourTagOverride = mainProxyTag,
                    tag = CASCADE_EXIT_TAG,
                    // Non-xhttp base: proxy-level (proxySettings) is the standard multi-hop. dialerProxy
                    // is only needed to preserve the EXIT's OWN transport when the EXIT itself is xhttp.
                    chainViaDialerProxy = cascadeSecond.network == ProxyProfile.NETWORK_XHTTP,
                )
            }
        } else null
        val cascadeLoopActive = !warpServerActive && cascadeOutbound != null && mainProxyTag != null && mainIsXhttp
        // The local SOCKS outbound the exit dials through (→ the loopback inbound below).
        val cascadeLoopOutbound = if (cascadeLoopActive) buildJsonObject {
            put("tag", CASCADE_LOOP_OUT_TAG)
            put("protocol", "socks")
            putJsonObject("settings") {
                putJsonArray("servers") {
                    addJsonObject {
                        put("address", "127.0.0.1")
                        put("port", cascadeLoopPort)
                        if (socksUsername.isNotBlank()) {
                            putJsonArray("users") {
                                addJsonObject {
                                    put("user", socksUsername)
                                    put("pass", socksPassword)
                                }
                            }
                        }
                    }
                }
            }
        } else null
        // The loopback SOCKS inbound; its traffic is routed straight to the xhttp main (rule added below).
        val cascadeLoopInbound = if (cascadeLoopActive) buildJsonObject {
            put("tag", CASCADE_LOOP_IN_TAG)
            put("listen", "127.0.0.1")
            put("port", cascadeLoopPort)
            put("protocol", "socks")
            putJsonObject("settings") {
                put("udp", true)
                if (socksUsername.isNotBlank()) {
                    put("auth", "password")
                    putJsonArray("accounts") {
                        addJsonObject {
                            put("user", socksUsername)
                            put("pass", socksPassword)
                        }
                    }
                } else {
                    put("auth", "noauth")
                }
            }
        } else null
        // HONOR THE CONFIG'S OWN ROUTING: when the raw config already ships routing rules, the embedded
        // routing takes precedence and the app's routing profile is NOT overlaid. Overlaying it injected
        // extra selectors (e.g. geosite:category-ads) that need a geosite.dat the config never asked for,
        // failing the whole config ("open .../geosite.dat: no such file"). The profile is still merged
        // into configs that carry NO routing of their own (bare/cascade custom configs), keeping that path.
        val userHasRouting = (userRouting?.get("rules") as? JsonArray)?.isNotEmpty() == true
        val mergedRouting: JsonObject? = if (userHasRouting) null else routingProfile?.let { rp ->
            buildJsonObject {
                // Keep the user's domainStrategy if they set one; else the profile's.
                val ds = userRouting?.get("domainStrategy")?.jsonPrimitive?.contentOrNull
                    ?: XrayRouting.domainStrategy(rp)
                put("domainStrategy", ds)
                putJsonArray("rules") {
                    // Profile buckets FIRST so domain:ru → direct wins over the user's catch-all proxy.
                    XrayRouting.bucketRules(rp).forEach { add(it) }
                    // Then the user's own rules (their proxy default / custom splits).
                    (userRouting?.get("rules") as? JsonArray)?.forEach { add(it) }
                    // Selective-proxy fall-through (only when not a global-proxy profile).
                    XrayRouting.catchAllDirectRule(rp)?.let { add(it) }
                }
            }
        }

        // FakeDNS injection (only when the raw config doesn't already define it): augment `dns` with a
        // `fakedns` server, add the synthetic-IP pool, and hijack DNS ports to a `dns-out` outbound.
        val rawDns = configDns
        val augmentedDns = if (injectFake) buildJsonObject {
            rawDns?.forEach { (k, v) -> if (k != "servers") put(k, v) }
            putJsonArray("servers") {
                add("fakedns")
                val servers = rawDns?.get("servers") as? JsonArray
                if (servers != null) servers.forEach { add(it) } else add("1.1.1.1")
            }
            if (rawDns?.get("queryStrategy") == null) put("queryStrategy", "UseIP")
        } else null

        // Build the final routing object, prepending the DNS-hijack rules when injecting FakeDNS.
        val baseRouting = mergedRouting ?: userRouting
        val finalRouting: JsonObject? = when {
            injectFake -> buildJsonObject {
                baseRouting?.forEach { (k, v) -> if (k != "rules") put(k, v) }
                if (baseRouting?.get("domainStrategy") == null) put("domainStrategy", "AsIs")
                putJsonArray("rules") {
                    dnsHijackRules().forEach { add(it) }
                    (baseRouting?.get("rules") as? JsonArray)?.forEach { add(it) }
                }
            }
            mergedRouting != null -> mergedRouting
            userRouting != null -> userRouting
            else -> null
        }

        // The dns to write: injected-fakedns version if any, else the config's own — geo-stripped when
        // requested so unresolvable geosite: DNS categories can't fail the load.
        val baseDns = augmentedDns ?: configDns
        val strippedDns = if (stripGeoSelectors) stripGeoFromDns(baseDns) else baseDns
        // Force A-only resolution under ipv4_only/prefer_ipv4 so dual-stack sites never learn an AAAA.
        val outDns = if (forceIpv4 && strippedDns != null) buildJsonObject {
            strippedDns.forEach { (k, v) -> if (k != "queryStrategy") put(k, v) }
            put("queryStrategy", "UseIPv4")
        } else strippedDns
        // The routing to write: strip geo ONLY from the config's OWN embedded routing (userHasRouting) —
        // a merged routing PROFILE keeps its geo selectors (handled separately by the caller's asset path).
        val geoStrippedRouting =
            if (stripGeoSelectors && userHasRouting) stripGeoFromRouting(finalRouting) else finalRouting
        // Cascade: send everything that exited via the main proxy through the cascade exit instead, so
        // the exit (which dials through the main) becomes the real exit. Default fall-through is also
        // covered by emitting CASCADE_EXIT_TAG as the FIRST outbound below.
        val routingAfterCascade = if (cascadeOutbound != null && mainProxyTag != null) {
            if (warpServerActive) {
                rewriteRawExitRoutes(
                    routing = geoStrippedRouting,
                    fromOutbound = mainProxyTag,
                    fromBalancers = proxyBalancerPlan.routedTags,
                    to = CASCADE_EXIT_TAG,
                )
            } else {
                rewriteOutboundTag(geoStrippedRouting, mainProxyTag, CASCADE_EXIT_TAG)
            }
        } else geoStrippedRouting
        // Loopback chaining: the relay inbound the exit dials through MUST exit via the real xhttp main —
        // NOT direct/geo, and NOT the rewritten cascade-exit (that would loop forever). Prepend a
        // high-priority inboundTag rule so it wins over every other rule. mainProxyTag is non-null here.
        val routingToWrite = if (cascadeLoopActive) {
            val loopRule = buildJsonObject {
                put("type", "field")
                putJsonArray("inboundTag") { add(CASCADE_LOOP_IN_TAG) }
                put("outboundTag", mainProxyTag)
            }
            val existingRules = (routingAfterCascade?.get("rules") as? JsonArray)?.toList() ?: emptyList()
            buildJsonObject {
                routingAfterCascade?.forEach { (k, v) -> if (k != "rules") put(k, v) }
                putJsonArray("rules") { add(loopRule); existingRules.forEach { add(it) } }
            }
        } else routingAfterCascade
        val routingFinal = if (warpServerActive) {
            // WARP relay → the config's real main proxy. Written AFTER the main→exit rewrite above, so it is not
            // itself redirected into the exit (that would loop the WireGuard packets into their own tunnel).
            val relayRule = buildJsonObject {
                put("type", "field")
                putJsonArray("inboundTag") { add(WARP_RELAY_IN_TAG) }
                val relayOutboundTag = proxyBalancerPlan.primaryTag
                    ?.let(proxyBalancerPlan.selections::get)
                    ?.firstOrNull()
                    ?: mainProxyTag
                put("outboundTag", relayOutboundTag)
            }
            val existingRules = (routingToWrite?.get("rules") as? JsonArray)?.toList() ?: emptyList()
            buildJsonObject {
                routingToWrite?.forEach { (k, v) -> if (k != "rules") put(k, v) }
                putJsonArray("rules") { add(relayRule); existingRules.forEach { add(it) } }
            }
        } else routingToWrite
        val routingWithSafeBalancers = if (
            (warpClientActive || warpServerActive) && proxyBalancerPlan.selections.isNotEmpty()
        ) {
            freezeRawProxyBalancerSelectors(
                routing = routingFinal,
                plan = proxyBalancerPlan,
                hasObservatory = root["observatory"] != null || root["burstObservatory"] != null,
            )
        } else routingFinal

        val quicBlockTag = if (warpClientActive && blockClientQuic) {
            generateSequence("warp-quic-block") { "$it-" }.first { it !in userOutboundTags }
        } else null
        val routingWithQuicBlock = if (quicBlockTag == null) routingWithSafeBalancers else buildJsonObject {
            routingWithSafeBalancers?.forEach { (key, value) -> if (key != "rules") put(key, value) }
            putJsonArray("rules") {
                addJsonObject {
                    put("type", "field")
                    putJsonArray("inboundTag") { add("socks-in") }
                    put("network", "udp")
                    put("port", 443)
                    put("outboundTag", quicBlockTag)
                }
                (routingWithSafeBalancers?.get("rules") as? JsonArray)?.forEach { add(it) }
            }
        }

        val newRoot = buildJsonObject {
            root.forEach { (key, value) ->
                if (key != "inbounds" && key != "outbounds" && key != "routing" && key != "dns" &&
                    !(injectFake && key == "fakedns")
                ) {
                    put(key, value)
                }
            }
            if (outDns != null) put("dns", outDns)
            if (injectFake) putJsonArray("fakedns") { add(fakeDnsPool()) }
            putJsonArray("inbounds") {
                add(socksInbound)
                // Loopback SOCKS relay (only present for the xhttp-main cascade), 127.0.0.1 only.
                cascadeLoopInbound?.let { add(it) }
                if (warpServerActive) addJsonObject {
                    put("tag", WARP_RELAY_IN_TAG)
                    put("listen", "127.0.0.1")
                    put("port", warpRelay!!.listenPort)
                    put("protocol", "dokodemo-door")
                    putJsonObject("settings") {
                        put("address", warpRelay.targetHost)
                        put("port", warpRelay.targetPort)
                        put("network", "udp")
                    }
                }
                nonSocks.forEach { add(it) }
            }
            putJsonArray("outbounds") {
                // Cascade exit FIRST so it's xray's default outbound (fall-through traffic exits via it).
                cascadeOutbound?.let { add(it) }
                // The relay's socks outbound (loops back to the xhttp main, which dials the 2nd server).
                cascadeLoopOutbound?.let { add(it) }
                userOutbounds.forEach { rawOb ->
                    val ob = if (warpClientActive) withDialerProxy(rawOb, WARP_OUT_TAG) else rawOb
                    val lifted = liftXhttpExtraHostPath(ob)
                    // Cascade base: pack the loopback's per-flow connections onto few main H2 tunnels
                    // (only the xhttp main, only when it has no xmux of its own — honor the user's).
                    val tuned = if (cascadeLoopActive &&
                        ob["tag"]?.jsonPrimitive?.contentOrNull == mainProxyTag
                    ) withXhttpHighConcurrency(lifted) else lifted
                    add(if (forceIpv4) forceIpv4Freedom(tuned) else tuned)
                }
                // Client-side WARP: the SOCKS the proxy outbounds dial through. LAST on purpose: Xray sends traffic no
                // rule matches to the FIRST outbound, and that must stay the config's own (the proxy), never the WARP
                // SOCKS — as the first entry it made unmatched traffic exit through WARP, skipping the VLESS server.
                if (warpClientActive) add(olcrtcSocksOutbound(WARP_OUT_TAG, warpChainPort!!, "", ""))
                if (quicBlockTag != null) addJsonObject { put("tag", quicBlockTag); put("protocol", "blackhole") }
                // The profile rules reference direct/block tags — make sure they exist.
                if (mergedRouting != null && "direct" !in userOutboundTags) {
                    addJsonObject {
                        put("tag", "direct")
                        put("protocol", "freedom")
                        // Resolve via xray's DNS (Go's resolver can't on Android) so direct rules work.
                        // ForceIPv4 (not UseIPv4) so the merged profile's domain:ru → direct never dials the
                        // user's real IPv6 — including refusing a raw IPv6 literal — matching the typed-config
                        // direct outbound above.
                        putJsonObject("settings") { put("domainStrategy", "ForceIPv4") }
                    }
                }
                if (mergedRouting != null && "block" !in userOutboundTags) {
                    addJsonObject { put("tag", "block"); put("protocol", "blackhole") }
                }
                // FakeDNS dns outbound for the hijacked queries.
                if (injectFake && "dns-out" !in userOutboundTags) add(dnsOutOutbound())
            }
            if (routingWithQuicBlock != null) put("routing", routingWithQuicBlock)
        }
        return json.encodeToString(newRoot)
    }

    /**
     * Builds a THROWAWAY Xray config for the per-server URL-test ("ping") of a VERBATIM raw config —
     * an xhttp/splithttp/reality node a bare [ProxyProfile] can't represent, so the connect path runs
     * it from [ProxyProfile.rawXrayConfig]. The ping path used to ignore that and rebuild a plain
     * vless from type/server/port (no streamSettings) — which can NEVER reach an xhttp/reality server,
     * so every such location falsely showed "недоступен" even while it connected fine.
     *
     * This instead lifts the config's REAL proxy outbound (transport verbatim) and routes ALL traffic
     * through it — no `routing`/`dns` block, so the probe measures the actual transport à la Happ
     * instead of accidentally hitting a `direct`/`block` rule, and needs no geosite.dat. Returns null
     * when the config has no recognizable proxy outbound.
     */
    fun buildRawProxyPingConfig(
        rawConfigJson: String,
        listenPort: Int,
        listenHost: String = "127.0.0.1",
    ): String? {
        val root = runCatching { Json.parseToJsonElement(rawConfigJson).jsonObject }.getOrNull() ?: return null
        val outbounds = (root["outbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return null
        val proxyProtocols = setOf("vless", "vmess", "trojan", "shadowsocks")
        val proxyOutbound = outbounds.firstOrNull {
            it["protocol"]?.jsonPrimitive?.contentOrNull?.lowercase() in proxyProtocols
        } ?: return null
        // Apply the SAME xhttp domain-fronting fix the real connection uses (see [liftXhttpExtraHostPath]):
        // a fronted config carries the real host only in xhttpSettings.extra.host (top-level host=""),
        // which xray overrides to empty → the probe sent an empty Host → the fronted backend answered
        // HTTP 400 → the server showed a false "недоступен" in proxy GET/HEAD mode even though it works.
        // The main build lifts extra.host/path up; the probe MUST too, or it dials a different (broken) path.
        val liftedProxy = liftXhttpExtraHostPath(proxyOutbound)
        // Re-tag to "proxy" so it's unambiguously the sole exit; everything else is kept verbatim
        // (streamSettings carry the xhttp/splithttp/reality fronting the probe must reproduce).
        val pingOutbound = buildJsonObject {
            var taggedProxy = false
            liftedProxy.forEach { (k, v) ->
                if (k == "tag") { put("tag", PROXY_TAG); taggedProxy = true } else put(k, v)
            }
            if (!taggedProxy) put("tag", PROXY_TAG)
        }
        val socksInbound = buildJsonObject {
            put("tag", "socks-in")
            put("listen", listenHost)
            put("port", listenPort)
            put("protocol", "socks")
            putJsonObject("settings") {
                put("udp", true)
                put("auth", "noauth")
            }
        }
        val newRoot = buildJsonObject {
            putJsonArray("inbounds") { add(socksInbound) }
            putJsonArray("outbounds") { add(pingOutbound) }
            // No routing/dns: a single outbound means every dialed destination exits via the proxy,
            // and the server address resolves through the system resolver (no chicken-and-egg DNS).
        }
        return json.encodeToString(newRoot)
    }

    /**
     * Extracts every upstream server host from a verbatim Xray config's `outbounds` (`vnext[].address`,
     * `servers[].address`, `endpoints[].address`). Balanced configs (e.g. `leastLoad` over `es-ru`,
     * `es-ru-2`, ...) route across multiple nodes while [ProxyProfile.server] only records the first
     * one; desktop TUN bypass routes (`LinuxTunController` `ip rule` / Windows `tunExcludeAddresses`)
     * need every node so balanced traffic never loops back into the tunnel.
     */
    fun extractRawOutboundHosts(rawConfigJson: String): List<String> {
        val root = runCatching { Json.parseToJsonElement(rawConfigJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val outbounds = (root["outbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            ?: return emptyList()
        val skippedProtocols = setOf("freedom", "blackhole", "dns", "loopback")
        val hosts = linkedSetOf<String>()
        for (ob in outbounds) {
            val proto = ob["protocol"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: continue
            if (proto in skippedProtocols) continue
            val settings = ob["settings"] as? JsonObject ?: continue
            for (arrayKey in listOf("vnext", "servers", "endpoints")) {
                val arr = settings[arrayKey] as? JsonArray ?: continue
                for (el in arr) {
                    val rawAddr = (el as? JsonObject)?.get("address")?.jsonPrimitive?.contentOrNull?.trim()
                        ?: continue
                    val host = if (arrayKey == "endpoints") {
                        when {
                            rawAddr.startsWith("[") -> rawAddr.substringAfter('[').substringBefore(']')
                            rawAddr.count { it == ':' } == 1 -> rawAddr.substringBefore(':')
                            else -> rawAddr
                        }
                    } else {
                        rawAddr.removePrefix("[").removeSuffix("]")
                    }.trim()
                    if (host.isNotBlank() &&
                        host != "127.0.0.1" &&
                        host != "::1" &&
                        host != "0.0.0.0" &&
                        !host.equals("localhost", ignoreCase = true)
                    ) {
                        hosts += host
                    }
                }
            }
        }
        return hosts.toList()
    }

    /** Rewrites every routing rule whose `outboundTag` is [from] to [to] (used to redirect the main
     *  proxy's traffic to the cascade exit). Leaves other rules untouched. */
    private fun rewriteOutboundTag(routing: JsonObject?, from: String, to: String): JsonObject? {
        if (routing == null) return null
        val rules = routing["rules"] as? JsonArray ?: return routing
        val rewritten = rules.map { el ->
            val rule = el as? JsonObject ?: return@map el
            if (rule["outboundTag"]?.jsonPrimitive?.contentOrNull != from) return@map el
            buildJsonObject {
                rule.forEach { (k, v) -> if (k == "outboundTag") put(k, to) else put(k, v) }
            }
        }
        return buildJsonObject {
            routing.forEach { (k, v) -> if (k != "rules") put(k, v) }
            put("rules", JsonArray(rewritten))
        }
    }

    /** Original members selected by each raw-config balancer, plus balancers referenced by routing. */
    private data class RawProxyBalancerPlan(
        val selections: Map<String, List<String>>,
        val routedTags: Set<String>,
        val primaryTag: String?,
    )

    private fun rawProxyBalancerPlan(
        routing: JsonObject?,
        originalOutboundTags: List<String>,
    ): RawProxyBalancerPlan {
        if (routing == null) return RawProxyBalancerPlan(emptyMap(), emptySet(), null)
        val selections = linkedMapOf<String, List<String>>()
        (routing["balancers"] as? JsonArray)?.forEach { element ->
            val balancer = element as? JsonObject ?: return@forEach
            val tag = balancer["tag"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val selectors = (balancer["selector"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            val selected = originalOutboundTags.filter { outboundTag ->
                selectors.any { selector -> outboundTag.startsWith(selector) }
            }
            // Keep the definition even when its current selector resolves to no members. Whether this
            // is the tunnel path is established by routing references, not by an outbound protocol.
            selections[tag] = selected
        }
        val routed = (routing["rules"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.get("balancerTag")?.jsonPrimitive?.contentOrNull }
            ?.filter { it in selections }
            .orEmpty()
        return RawProxyBalancerPlan(
            selections = selections,
            routedTags = routed.toSet(),
            // Routing order, not balancer declaration order, identifies the effective catch-all path.
            primaryTag = routed.lastOrNull(),
        )
    }

    /**
     * Server-side WARP replaces routes to either the old main outbound OR one of its proxy balancers
     * with the local WARP SOCKS exit. Direct/block/DNS rules stay untouched. A balancer rule must lose
     * `balancerTag` when `outboundTag` is inserted: Xray rejects/ambiguously handles a rule carrying both.
     */
    private fun rewriteRawExitRoutes(
        routing: JsonObject?,
        fromOutbound: String,
        fromBalancers: Set<String>,
        to: String,
    ): JsonObject? {
        if (routing == null) return null
        val rules = routing["rules"] as? JsonArray ?: return routing
        val rewritten = rules.map { element ->
            val rule = element as? JsonObject ?: return@map element
            val outboundMatch = rule["outboundTag"]?.jsonPrimitive?.contentOrNull == fromOutbound
            val balancerMatch = rule["balancerTag"]?.jsonPrimitive?.contentOrNull in fromBalancers
            if (!outboundMatch && !balancerMatch) return@map element
            buildJsonObject {
                rule.forEach { (key, value) ->
                    if (key != "outboundTag" && key != "balancerTag") put(key, value)
                }
                put("outboundTag", to)
            }
        }
        return buildJsonObject {
            routing.forEach { (key, value) -> if (key != "rules") put(key, value) }
            put("rules", JsonArray(rewritten))
        }
    }

    /**
     * Freeze broad prefix selectors to the ORIGINAL proxy tags before helper outbounds (`warp-out`,
     * `cascade-exit`) are inserted. A selector such as `""` otherwise starts selecting the helper too:
     * client mode may bypass every real node, and server mode can route WARP's UDP back into itself.
     */
    private fun freezeRawProxyBalancerSelectors(
        routing: JsonObject?,
        plan: RawProxyBalancerPlan,
        hasObservatory: Boolean,
    ): JsonObject? {
        if (routing == null || plan.selections.isEmpty()) return routing
        val balancers = routing["balancers"] as? JsonArray ?: return routing
        return buildJsonObject {
            routing.forEach { (key, value) -> if (key != "balancers") put(key, value) }
            putJsonArray("balancers") {
                balancers.forEach { element ->
                    val balancer = element as? JsonObject
                    val selected = balancer?.get("tag")?.jsonPrimitive?.contentOrNull
                        ?.let(plan.selections::get)
                    if (balancer == null || selected == null) {
                        add(element)
                    } else {
                        addJsonObject {
                            val strategy = (balancer["strategy"] as? JsonObject)
                                ?.get("type")?.jsonPrimitive?.contentOrNull?.lowercase()
                                ?: "random"
                            // Xray's random/roundRobin implementation treats a non-empty fallbackTag
                            // as a request for an Observatory feature. With no observatory block the
                            // otherwise valid config aborts at startup: "not all dependencies resolved".
                            val dropFallback = !hasObservatory && strategy in setOf("random", "roundrobin")
                            balancer.forEach { (key, value) ->
                                if (key != "selector" && !(dropFallback && key == "fallbackTag")) put(key, value)
                            }
                            putJsonArray("selector") { selected.forEach { add(it) } }
                        }
                    }
                }
            }
        }
    }

    /**
     * Lifts `xhttpSettings.extra.host`/`.path` to the TOP-LEVEL `xhttpSettings.host`/`.path` when the
     * top level is empty. xray-core merges `extra` then OVERRIDES extra.Host/Path with the top-level
     * values (infra/conf transport_internet: `extra.Host = c.Host`), so a domain-fronted config that
     * only carries the real host in `extra.host` (top-level host="") sends an EMPTY host → xray falls
     * back to the reality SNI as the Host header → the fronted backend returns HTTP 400. Copying the
     * value up makes the override a no-op and the correct Host header is sent. No-op for configs that
     * already put host at the top level (the working ones) or have no xhttp `extra`.
     *
     * Also runs [sanitizeXhttpExtra] over the block so a wrong-typed field from a panel (a float where
     * xray wants an integer, …) can't abort the whole build; a config xray already accepts is returned
     * byte-for-byte unchanged.
     */
    private fun liftXhttpExtraHostPath(outbound: JsonObject): JsonObject {
        val stream = outbound["streamSettings"] as? JsonObject ?: return outbound
        val xhttp = stream["xhttpSettings"] as? JsonObject ?: return outbound
        // Sanitize the WHOLE block, not just `extra`: a raw config states the same fields at the top
        // level of `xhttpSettings`, where a wrong-typed value kills the build just as dead.
        val safeXhttp = sanitizeXhttpExtra(xhttp)
        val safeExtra = safeXhttp["extra"] as? JsonObject
        val topHost = (safeXhttp["host"] as? JsonPrimitive)?.contentOrNull
        val topPath = (safeXhttp["path"] as? JsonPrimitive)?.contentOrNull
        val extraHost = (safeExtra?.get("host") as? JsonPrimitive)?.contentOrNull
        val extraPath = (safeExtra?.get("path") as? JsonPrimitive)?.contentOrNull
        val newHost = if (topHost.isNullOrBlank() && !extraHost.isNullOrBlank()) extraHost else topHost
        val newPath = if (topPath.isNullOrBlank() && !extraPath.isNullOrBlank()) extraPath else topPath
        if (newHost == topHost && newPath == topPath && safeXhttp == xhttp) return outbound
        val newXhttp = buildJsonObject {
            safeXhttp.forEach { (k, v) -> if (k != "host" && k != "path") put(k, v) }
            if (!newHost.isNullOrBlank()) put("host", newHost)
            if (!newPath.isNullOrBlank()) put("path", newPath)
        }
        val newStream = buildJsonObject {
            stream.forEach { (k, v) -> if (k != "xhttpSettings") put(k, v) }
            put("xhttpSettings", newXhttp)
        }
        return buildJsonObject {
            outbound.forEach { (k, v) -> if (k != "streamSettings") put(k, v) }
            put("streamSettings", newStream)
        }
    }

    /**
     * Gives a verbatim xhttp outbound a high-concurrency `xmux` so the cascade SOCKS loopback's many
     * per-app-flow connections collapse onto a couple of HTTP/2 tunnels (else the main spawned a fresh
     * H2 connection per flow → 18+ → server dropped them = stalls). No-op if the outbound isn't xhttp or
     * already defines its own `xmux` (honor the user's tuning).
     */
    private fun withXhttpHighConcurrency(outbound: JsonObject): JsonObject {
        val stream = outbound["streamSettings"] as? JsonObject ?: return outbound
        val xhttp = stream["xhttpSettings"] as? JsonObject ?: return outbound
        if (xhttp["xmux"] != null) return outbound
        val newXhttp = buildJsonObject {
            xhttp.forEach { (k, v) -> put(k, v) }
            putJsonObject("xmux") {
                put("maxConnections", "4-8")
                put("cMaxReuseTimes", "64-128")
                put("cMaxLifetimeMs", 0)
            }
        }
        val newStream = buildJsonObject {
            stream.forEach { (k, v) -> if (k != "xhttpSettings") put(k, v) }
            put("xhttpSettings", newXhttp)
        }
        return buildJsonObject {
            outbound.forEach { (k, v) -> if (k != "streamSettings" && k != "mux") put(k, v) }
            put("streamSettings", newStream)
            // Also multiplex the loopback's tunnel streams into a few vless sessions (honor an existing
            // mux if the user set one). Keeps the main server's logical-stream count tiny under load.
            put("mux", (outbound["mux"] as? JsonObject) ?: buildJsonObject {
                put("enabled", true)
                put("concurrency", 8)
            })
        }
    }

    /** Forces a `freedom` outbound to ForceIPv4 (so it never dials IPv6, incl. raw v6 literals). */
    /**
     * Moves `dns.hosts` entries whose address is routed by a plain IP rule of the config into DOMAIN rules
     * with the same outbound, placed right before that rule, and drops them from `hosts`.
     *
     * Panels (Remnawave/Happ-style JSON subscriptions) steer sites through the resolver: RU domains map to
     * 198.18.0.x in `hosts`, and `ip: 198.18.0.0/15 → direct` sends them direct. That relies on the
     * `direct` freedom resolving the domain by the SYSTEM resolver (AsIs). With any freedom
     * domainStrategy — and under ipv4_only we force ForceIPv4 — xray resolves through its own DNS, where
     * `hosts` applies first, so every such site was dialled at 198.18.0.x: a dead address. As domain rules
     * they route identically without the synthetic hop, and the direct dial gets the real address.
     * Only entries mapped to one IPv4 caught by a rule matching on `ip` alone are moved; the rest stay.
     */
    internal fun liftHostsIntoRouting(dns: JsonObject?, routing: JsonObject?): Pair<JsonObject?, JsonObject?> {
        val hosts = dns?.get("hosts") as? JsonObject ?: return dns to routing
        val rules = (routing?.get("rules") as? JsonArray)?.map { it as? JsonObject } ?: return dns to routing
        fun ruleFor(ip: String): Int = rules.indexOfFirst { rule ->
            rule != null && rule["outboundTag"] != null &&
                (rule.keys - setOf("type", "ip", "outboundTag", "ruleTag")).isEmpty() &&
                (rule["ip"] as? JsonArray)?.any { cidr -> ipv4InCidr(ip, (cidr as? JsonPrimitive)?.contentOrNull) } == true
        }
        val lifted = mutableMapOf<Int, MutableList<String>>()
        val keptHosts = buildJsonObject {
            hosts.forEach { (key, value) ->
                val ip = ((value as? JsonArray)?.singleOrNull() ?: value).let { (it as? JsonPrimitive)?.contentOrNull }
                val at = ip?.let(::ruleFor) ?: -1
                if (at < 0) {
                    put(key, value)
                } else {
                    // hosts reads an unprefixed key as a FULL match; in routing it would be a substring.
                    val domain = if (key.substringBefore(':', "").isEmpty()) "full:$key" else key
                    lifted.getOrPut(at) { mutableListOf() }.add(domain)
                }
            }
        }
        if (lifted.isEmpty()) return dns to routing
        val newDns = buildJsonObject {
            dns.forEach { (k, v) -> if (k == "hosts") { if (keptHosts.isNotEmpty()) put(k, keptHosts) } else put(k, v) }
        }
        val newRouting = buildJsonObject {
            routing.forEach { (k, v) -> if (k != "rules") put(k, v) }
            putJsonArray("rules") {
                rules.forEachIndexed { i, rule ->
                    lifted[i]?.let { domains ->
                        addJsonObject {
                            put("type", "field")
                            putJsonArray("domain") { domains.forEach { add(it) } }
                            put("outboundTag", rule!!["outboundTag"]!!)
                        }
                    }
                    add(rule ?: JsonObject(emptyMap()))
                }
            }
        }
        return newDns to newRouting
    }

    /** True when [ip] (dotted IPv4) lies in [cidr] ("a.b.c.d" or "a.b.c.d/n"); geoip:/IPv6 entries → false. */
    private fun ipv4InCidr(ip: String, cidr: String?): Boolean {
        if (cidr == null) return false
        fun toLong(v: String): Long? {
            val parts = v.split('.')
            if (parts.size != 4) return null
            return parts.fold(0L) { acc, p -> (acc shl 8) or (p.toIntOrNull()?.takeIf { it in 0..255 } ?: return null).toLong() }
        }
        val addr = toLong(ip) ?: return false
        val base = toLong(cidr.substringBefore('/')) ?: return false
        val bits = if ('/' in cidr) cidr.substringAfter('/').toIntOrNull()?.takeIf { it in 0..32 } ?: return false else 32
        val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
        return (addr and mask) == (base and mask)
    }

    private fun forceIpv4Freedom(outbound: JsonObject): JsonObject {
        if (outbound["protocol"]?.jsonPrimitive?.contentOrNull != "freedom") return outbound
        val settings = outbound["settings"] as? JsonObject
        return buildJsonObject {
            outbound.forEach { (k, v) -> if (k != "settings") put(k, v) }
            putJsonObject("settings") {
                settings?.forEach { (k, v) -> if (k != "domainStrategy") put(k, v) }
                put("domainStrategy", "ForceIPv4")
            }
        }
    }

    /** Removes geosite:/geoip: entries from a string array (keeps regexp:/domain:/CIDR/plain entries). */
    private fun stripGeoArray(arr: JsonArray?): JsonArray = JsonArray(
        (arr ?: JsonArray(emptyList())).filter {
            val s = (it as? JsonPrimitive)?.contentOrNull?.lowercase()
            s == null || !(s.startsWith("geosite:") || s.startsWith("geoip:"))
        }
    )

    /**
     * Strips geosite:/geoip: from a routing object's rules: cleans each rule's `domain`/`ip` arrays and
     * DROPS a rule whose only matchers were geo selectors (now empty) so it can't accidentally match-all.
     * Rules matched by other fields (network/port/protocol/inboundTag) are preserved untouched.
     */
    private fun stripGeoFromRouting(routing: JsonObject?): JsonObject? {
        if (routing == null) return null
        val rules = routing["rules"] as? JsonArray ?: return routing
        val cleaned = rules.mapNotNull { el ->
            val rule = el as? JsonObject ?: return@mapNotNull el
            val hadDomain = rule["domain"] is JsonArray
            val hadIp = rule["ip"] is JsonArray
            val newDomain = if (hadDomain) stripGeoArray(rule["domain"] as? JsonArray) else null
            val newIp = if (hadIp) stripGeoArray(rule["ip"] as? JsonArray) else null
            val domainEmptied = hadDomain && newDomain!!.isEmpty()
            val ipEmptied = hadIp && newIp!!.isEmpty()
            // Drop only when EVERY matcher this rule had became empty (purely-geo rule).
            when {
                hadDomain && hadIp && domainEmptied && ipEmptied -> return@mapNotNull null
                hadDomain && !hadIp && domainEmptied -> return@mapNotNull null
                hadIp && !hadDomain && ipEmptied -> return@mapNotNull null
            }
            buildJsonObject {
                rule.forEach { (k, v) ->
                    when (k) {
                        "domain" -> if (!newDomain!!.isEmpty()) put(k, newDomain)
                        "ip" -> if (!newIp!!.isEmpty()) put(k, newIp)
                        else -> put(k, v)
                    }
                }
            }
        }
        return buildJsonObject {
            routing.forEach { (k, v) -> if (k != "rules") put(k, v) }
            put("rules", JsonArray(cleaned))
        }
    }

    /** Strips geosite: entries from each dns server's `domains`; drops a server left with no domains. */
    private fun stripGeoFromDns(dns: JsonObject?): JsonObject? {
        if (dns == null) return null
        val servers = dns["servers"] as? JsonArray ?: return dns
        val cleaned = servers.mapNotNull { el ->
            val server = el as? JsonObject ?: return@mapNotNull el // plain "1.1.1.1" string server
            val domains = server["domains"] as? JsonArray ?: return@mapNotNull el
            val newDomains = stripGeoArray(domains)
            if (newDomains.isEmpty()) return@mapNotNull null // server only routed geo categories
            buildJsonObject {
                server.forEach { (k, v) -> if (k == "domains") put(k, newDomains) else put(k, v) }
            }
        }
        return buildJsonObject {
            dns.forEach { (k, v) -> if (k != "servers") put(k, v) }
            put("servers", JsonArray(cleaned))
        }
    }

    private const val WG_BAL_PREFIX = "wg-bal-"
    private const val WG_BALANCER_TAG = "vk-bal"

    /**
     * Builds an Xray config whose exit is a LOAD-BALANCED set of WireGuard outbounds — one per VK-TURN
     * freeturn server, each dialing its own local freeturn listener ([wgProfiles]; rawOutbound carries
     * server=127.0.0.1:localPort + keys). Xray's `balancers` spreads connections across them (strategy
     * `random` → per-connection, so several servers' bandwidth aggregates). There is NO proxy hop here:
     * the WireGuard tunnels ARE the exits, so this is a separate builder from [build] (which is
     * proxy-centric) and leaves the Standard cascade path completely untouched. The WG tunnels are
     * IPv4-only, so traffic resolves A-only and QUIC is carried natively (never blocked).
     */
    fun buildWireguardBalancer(
        wgProfiles: List<ProxyProfile>,
        listenPort: Int,
        listenHost: String = "127.0.0.1",
        socksUsername: String = "",
        socksPassword: String = "",
        logLevel: String = "debug",
        traffic: TrafficSettings = TrafficSettings(),
        bypassLan: Boolean = true,
    ): String {
        val bases = wgProfiles.mapIndexedNotNull { i, p -> buildWireguardBaseOutbound(p, "$WG_BAL_PREFIX$i") }
        val config = buildJsonObject {
            putJsonObject("log") { put("loglevel", logLevel) }
            putJsonObject("dns") {
                putJsonArray("servers") {
                    if (traffic.fakeDnsEnabled) add(FAKEDNS_SERVER)
                    add(xrayDns(traffic.remoteDns))
                    if (traffic.remoteDns2.isNotBlank()) add(xrayDns(traffic.remoteDns2))
                    add(xrayDns(traffic.directDns))
                }
                put("queryStrategy", traffic.xrayQueryStrategy())
            }
            if (traffic.fakeDnsEnabled) putJsonArray("fakedns") { add(fakeDnsPool()) }
            putJsonArray("inbounds") {
                addJsonObject {
                    put("tag", "socks-in")
                    put("listen", listenHost)
                    put("port", listenPort)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("udp", true)
                        if (socksUsername.isNotBlank()) {
                            put("auth", "password")
                            putJsonArray("accounts") {
                                addJsonObject { put("user", socksUsername); put("pass", socksPassword) }
                            }
                        } else {
                            put("auth", "noauth")
                        }
                    }
                    putJsonObject("sniffing") {
                        put("enabled", true)
                        putJsonArray("destOverride") {
                            add("http"); add("tls"); add("quic")
                            if (traffic.fakeDnsEnabled) add("fakedns")
                        }
                    }
                }
            }
            putJsonArray("outbounds") {
                bases.forEach { add(it) }
                addJsonObject {
                    put("tag", "direct")
                    put("protocol", "freedom")
                    putJsonObject("settings") { put("domainStrategy", directDomainStrategy(traffic)) }
                }
                addJsonObject { put("tag", "block"); put("protocol", "blackhole") }
                if (traffic.fakeDnsEnabled) add(dnsOutOutbound())
            }
            putJsonObject("routing") {
                put("domainStrategy", "AsIs")
                putJsonArray("balancers") {
                    addJsonObject {
                        put("tag", WG_BALANCER_TAG)
                        putJsonArray("selector") { add(WG_BAL_PREFIX) }
                        // Do not gate balancing on HTTP health probes. A probe host can be blocked or DNS
                        // can fail while every WG-over-VK exit is healthy; leastLoad then returned no
                        // candidates and fallbackTag pinned ALL traffic to wg-bal-0 forever. Round-robin
                        // is deterministic, needs no observatory, and actually aggregates multi-stream
                        // traffic across every configured server.
                        putJsonObject("strategy") { put("type", "roundRobin") }
                    }
                }
                putJsonArray("rules") {
                    if (traffic.fakeDnsEnabled) dnsHijackRules().forEach { add(it) }
                    // Bypass LAN/private ranges straight out (not into the VK tunnel) so local-network
                    // devices stay reachable while connected. Explicit RFC1918 + loopback + link-local
                    // CIDRs (no geoip.dat dependency). Honors the global "Обход LAN" toggle.
                    if (bypassLan) {
                        addJsonObject {
                            put("type", "field")
                            putJsonArray("ip") {
                                add("10.0.0.0/8"); add("172.16.0.0/12"); add("192.168.0.0/16")
                                add("127.0.0.0/8"); add("169.254.0.0/16")
                            }
                            put("outboundTag", "direct")
                        }
                    }
                    // Hard IPv4-only: blackhole any IPv6 destination so the VK tunnel never carries v6
                    // (no tunnel-IPv6 leak on RU/direct sites). The WG tunnel is v4-only anyway.
                    addJsonObject {
                        put("type", "field")
                        putJsonArray("ip") { add("::/0") }
                        put("outboundTag", "block")
                    }
                    // Everything else exits via the balanced WireGuard set.
                    addJsonObject {
                        put("type", "field")
                        put("network", "tcp,udp")
                        put("balancerTag", WG_BALANCER_TAG)
                    }
                }
            }
        }
        return json.encodeToString(config)
    }

    /**
     * Converts the sing-box WireGuard outbound stored in [profile].rawOutbound into an Xray
     * `wireguard` outbound (tag [WG_BASE_TAG]) so a chained proxy can dial through the VK tunnel.
     */
    /**
     * A SOCKS outbound pointing at olcRTC's local listener on [port], in Xray schema. Used as the
     * chain detour ([OLCRTC_TAG]) and, when the proxy is disabled, as the default exit ([PROXY_TAG])
     * so Chain traffic keeps riding the stealth tunnel instead of leaking out directly.
     */
    /**
     * [ob] with `streamSettings.sockopt.dialerProxy = [tag]` so its server is dialled through that outbound at SOCKET
     * level (XTLS Vision keeps working over it). Only the protocol outbounds; one that already has a dialerProxy or
     * a proxySettings chain is left alone.
     */
    private fun withDialerProxy(ob: JsonObject, tag: String): JsonObject {
        if (ob["protocol"]?.jsonPrimitive?.contentOrNull?.lowercase() !in
            setOf("vless", "vmess", "trojan", "shadowsocks")
        ) return ob
        if (ob["proxySettings"] != null) return ob
        val stream = ob["streamSettings"] as? JsonObject ?: JsonObject(emptyMap())
        val sockopt = stream["sockopt"] as? JsonObject ?: JsonObject(emptyMap())
        if (sockopt["dialerProxy"] != null) return ob
        val newStream = JsonObject(stream + ("sockopt" to JsonObject(sockopt + ("dialerProxy" to JsonPrimitive(tag)))))
        return JsonObject(ob + ("streamSettings" to newStream))
    }

    private fun olcrtcSocksOutbound(tag: String, port: Int, user: String, pass: String): JsonObject =
        buildJsonObject {
            put("tag", tag)
            put("protocol", "socks")
            putJsonObject("settings") {
                putJsonArray("servers") {
                    addJsonObject {
                        put("address", "127.0.0.1")
                        put("port", port)
                        if (user.isNotBlank()) {
                            putJsonArray("users") {
                                addJsonObject {
                                    put("user", user)
                                    put("pass", pass)
                                }
                            }
                        }
                    }
                }
            }
        }

    private fun buildWireguardBaseOutbound(
        profile: ProxyProfile,
        tag: String = WG_BASE_TAG,
        detourTag: String? = null,
    ): JsonObject? {
        val raw = profile.rawOutbound?.takeIf { it.isNotBlank() } ?: return null
        val o = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val secret = o["private_key"]?.jsonPrimitive?.contentOrNull ?: return null
        val peerPub = o["peer_public_key"]?.jsonPrimitive?.contentOrNull ?: return null
        val server = o["server"]?.jsonPrimitive?.contentOrNull ?: "127.0.0.1"
        val port = o["server_port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return null
        val addresses = (o["local_address"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        val mtu = o["mtu"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        val keepalive = o["persistent_keepalive_interval"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: o["persistent_keepalive"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: 25
        return buildJsonObject {
            put("tag", tag)
            put("protocol", "wireguard")
            if (detourTag != null) {
                putJsonObject("streamSettings") {
                    putJsonObject("sockopt") { put("dialerProxy", detourTag) }
                }
            }
            putJsonObject("settings") {
                put("secretKey", secret)
                putJsonArray("address") { addresses.forEach { add(it) } }
                // The WG-over-VK tunnel is IPv4-only; resolve the chained proxy's server to IPv4 so it
                // doesn't dial an AAAA address with no route through the tunnel (→ connection reset).
                put("domainStrategy", "ForceIPv4")
                putJsonArray("peers") {
                    addJsonObject {
                        put("publicKey", peerPub)
                        put("endpoint", "$server:$port")
                        // IPv4 ONLY: the WG-over-VK tunnel is v4-only (client address is v4, the VPS
                        // NATs v4 only). Advertising ::/0 here let Xray route IPv6 INTO the tunnel, so a
                        // RU/"direct" site reached through VK-TURN egressed via the VPS's IPv6 — the
                        // "tunnel IPv6 leaks on RU sites under prefer_ipv4" report. Drop ::/0 so v6 is
                        // never carried; ForceIPv4 above already resolves destinations to A.
                        putJsonArray("allowedIPs") { add("0.0.0.0/0") }
                        // Keep the tunnel alive through the TURN relay / NAT (matches wg-quick clients).
                        put("keepAlive", keepalive)
                    }
                }
                if (mtu != null) put("mtu", mtu)
            }
        }
    }

    private fun buildProxyOutbound(
        profile: ProxyProfile,
        chained: Boolean,
        traffic: TrafficSettings = TrafficSettings(),
        // When set, the proxy dials through this outbound tag (e.g. the VK-TURN WireGuard base, or the
        // main proxy when this is the cascade exit); takes precedence over the olcRTC chain detour.
        detourTagOverride: String? = null,
        // Outbound tag to emit. [PROXY_TAG] for the exit (default), [PROXY_BASE_TAG] for the main hop
        // when a second/cascade proxy exits in front of it.
        tag: String = PROXY_TAG,
        // Force socket-level (dialerProxy) chaining over the detour even for non-xhttp transports — keeps
        // a vless reality/vision exit intact over the MasterDNS chain (see [build]'s chainViaDialerProxy).
        chainViaDialerProxy: Boolean = false,
        // Keep XTLS Vision `flow` even though this is a chained hop. Set for the cascade SOCKS loopback,
        // which hands the exit a CLEAN transparent TCP stream Vision can traverse — and the 2nd server's
        // vless inbound REQUIRES the flow it was configured with (drop it → "EOF"/reset). The generic
        // olcRTC/WG/MasterDNS detours still drop flow (they can't carry Vision's raw-TLS splice reliably).
        preserveFlow: Boolean = false,
        // Cascade base (xhttp main): give its xhttp transport a high-concurrency xmux so the loopback's
        // per-app-flow connections collapse onto a couple of H2 tunnels (see buildStreamSettings).
        xhttpHighConcurrency: Boolean = false,
        // Cascade base (xhttp main): never wrap this hop in Mux.Cool, whatever the global traffic
        // toggle says. Verified against the user's own servers with a standalone xray-core: with mux
        // the chain dies at the first request ("common/mux: failed to read metadata > io: read/write
        // on closed pipe", then the main's xhttp POST EOFs and every later request EOFs instantly);
        // without it the inner hop establishes. xhttp multiplexes at the transport layer anyway.
        suppressMux: Boolean = false,
    ) = buildJsonObject {
        val detourTag = detourTagOverride ?: if (chained) OLCRTC_TAG else null
        put("tag", tag)
        put("protocol", profile.type)

        putJsonObject("settings") {
            when (profile.type) {
                ProxyProfile.TYPE_VLESS, ProxyProfile.TYPE_VMESS -> {
                    putJsonArray("vnext") {
                        addJsonObject {
                            put("address", profile.server)
                            put("port", profile.serverPort)
                            putJsonArray("users") {
                                addJsonObject {
                                    put("id", profile.uuid)
                                    if (profile.type == ProxyProfile.TYPE_VLESS) {
                                        put("encryption", profile.vlessEncryption.ifBlank { "none" })
                                        // XTLS Vision (xtls-rprx-vision) splices the RAW TLS connection to
                                        // ITS OWN server — it can't ride a chain. When this vless dials
                                        // through a detour (cascade exit over the main, an olcRTC/VK-TURN/
                                        // MasterDNS base hop), keeping the flow makes the exit hang = "no
                                        // connection" (e.g. a tcp vless-reality 2nd proxy over an xhttp
                                        // main). Drop it on chained hops; plain vless tunnels fine. The
                                        // direct (un-chained) hop keeps its flow so Vision still works there.
                                        // The cascade SOCKS loopback also keeps it (preserveFlow): the
                                        // 2nd server's vless inbound requires the Vision flow it expects.
                                        if (profile.flow.isNotBlank() && (detourTag == null || preserveFlow)) put("flow", profile.flow)
                                    } else {
                                        put("alterId", profile.alterId)
                                        put("security", profile.cipher.ifBlank { "auto" })
                                    }
                                }
                            }
                        }
                    }
                }

                ProxyProfile.TYPE_TROJAN -> {
                    putJsonArray("servers") {
                        addJsonObject {
                            put("address", profile.server)
                            put("port", profile.serverPort)
                            put("password", profile.password)
                        }
                    }
                }

                ProxyProfile.TYPE_SHADOWSOCKS -> {
                    putJsonArray("servers") {
                        addJsonObject {
                            put("address", profile.server)
                            put("port", profile.serverPort)
                            put("method", profile.method)
                            put("password", profile.password)
                        }
                    }
                }

                // Local SOCKS5 hop — currently the AmneziaWG outbound (prepareAmneziaWgProxy raises an
                // awgproxy SOCKS on 127.0.0.1 and hands it over as a type="socks" profile). Without this
                // branch the outbound had an empty `settings` (no server) on Xray, so a cascade whose
                // second proxy is xhttp (which forces the Xray core) had a dead AmneziaWG base hop.
                "socks" -> {
                    putJsonArray("servers") {
                        addJsonObject {
                            put("address", profile.server)
                            put("port", profile.serverPort)
                            if (profile.username.isNotBlank() || profile.password.isNotBlank()) {
                                putJsonArray("users") {
                                    addJsonObject { put("user", profile.username); put("pass", profile.password) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // A local SOCKS hop (AmneziaWG base) is plaintext loopback: it must NOT get TLS/stream
        // settings, TLS-fragment dialing or mux — those are for real remote proxy servers and would
        // corrupt the loopback SOCKS handshake (e.g. fragment splits the SOCKS bytes → connection
        // reset). Emit it bare, like olcrtcSocksOutbound. Only the detour (proxySettings) still applies.
        val isLocalSocks = profile.type == "socks"
        // Cascade exit chaining: the second/exit proxy reaches its server THROUGH the base proxy
        // ([PROXY_BASE_TAG]). Use transport-level chaining (sockopt.dialerProxy) instead of
        // proxy-level chaining (proxySettings). proxySettings drops the exit's OWN transport, so an
        // xhttp exit was sending raw VLESS to the server, which replied with its HTTP web-fallback
        // ("unexpected response version. Expecting 0 but actually 72" = 'H'). dialerProxy keeps the
        // exit's xhttp/ws/TLS intact and only routes its underlying socket through the base.
        //
        // The same proxySettings/xhttp breakage hits ANY detour, not just the cascade exit: a VK-TURN
        // WireGuard chain proxy ([WG_BASE_TAG]) or an olcRTC Chain proxy ([OLCRTC_TAG]) that is xhttp
        // also lost its transport under proxySettings ("vkturn cascade xhttp doesn't work"). So use
        // dialerProxy whenever the profile carries an xhttp transport over a detour, in addition to the
        // cascade-exit case. Non-xhttp profiles over WG/olcRTC keep proxySettings (unchanged, works).
        val needsDialerProxy = detourTag != null &&
            (detourTag == PROXY_BASE_TAG || profile.network == ProxyProfile.NETWORK_XHTTP || chainViaDialerProxy)
        val dialerProxyTag = if (needsDialerProxy) detourTag else null
        if (!isLocalSocks) {
            put("streamSettings", buildStreamSettings(
                profile,
                fragmentDialer = traffic.fragmentEnabled && detourTag == null,
                dialerProxyTag = dialerProxyTag,
                xhttpHighConcurrency = xhttpHighConcurrency,
            ))
        }

        if (detourTag != null && dialerProxyTag == null) {
            putJsonObject("proxySettings") { put("tag", detourTag) }
        }

        if (traffic.muxEnabled && !isLocalSocks && !suppressMux) {
            putJsonObject("mux") {
                put("enabled", true)
                put("concurrency", traffic.muxMaxConnections)
            }
        }
    }

    /** A link-supplied JSON blob (xhttp `extra`, `fm`) as an object; blank/garbage → null, never a config error. */
    private fun jsonObjectOrNull(text: String): JsonObject? =
        text.takeIf { it.isNotBlank() }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    // xhttp `extra` fields typed `Int32Range` in xray-core (infra/conf SplitHTTPConfig + XmuxConfig):
    // each accepts a plain integer, an "a-b" range string, or "" — anything else aborts the WHOLE
    // outbound build ("Failed to unmarshal extra > Invalid integer range").
    private val XHTTP_INT32_RANGE_KEYS = setOf(
        "xPaddingBytes", "sessionIDLength", "uplinkChunkSize",
        "scMaxEachPostBytes", "scMinPostsIntervalMs", "scStreamUpServerSecs",
        "maxConcurrency", "maxConnections", "cMaxReuseTimes", "hMaxRequestTimes", "hMaxReusableSecs",
    )
    private val INT32_RANGE_REGEX = Regex("""^-?\d+--?\d+$""")

    // PLAIN integer fields (`int64`/`int32`, NOT Int32Range): xray takes a JSON integer and nothing
    // else — a float from a panel kills the whole config with `json: cannot unmarshal number 20000.0
    // into Go struct field SplitHTTPConfig.xmux.hKeepAlivePeriod of type int64`.
    private val XHTTP_INT_KEYS = setOf("scMaxBufferedPosts", "serverMaxHeaderBytes", "hKeepAlivePeriod")

    // `bool` fields — a "true"/1 (panels that round-trip the blob through a form) is not a JSON bool
    // and fails the same unmarshal.
    private val XHTTP_BOOL_KEYS = setOf("xPaddingObfsMode", "noGRPCHeader", "noSSEHeader")

    // `string` fields — a bare number/bool (e.g. `"seqKey": 1`) fails the unmarshal just as hard.
    private val XHTTP_STRING_KEYS = setOf(
        "host", "path", "mode", "xPaddingKey", "xPaddingHeader", "xPaddingPlacement", "xPaddingMethod",
        "uplinkHTTPMethod", "sessionIDPlacement", "sessionIDKey", "sessionIDTable", "seqPlacement",
        "seqKey", "uplinkDataPlacement", "uplinkDataKey",
        "sessionPlacement", "sessionKey", // pre-26.7.28 aliases, still read by our infra/conf patch
    )

    /**
     * Normalizes an xhttp settings blob (`extra`, or a raw config's whole `xhttpSettings`) so a value
     * xray-core can't unmarshal never aborts the outbound build. Some panels emit a field with the
     * wrong JSON type — a range as a float, an integer as `20000.0`, a bool as `"true"`, a string as a
     * number; Happ drops such fields, we passed them through verbatim and xray rejected the ENTIRE
     * config ("Failed to unmarshal extra"). A VALID value — matching the type xray declares — is kept
     * byte-for-byte, so working configs are untouched; only a value xray would reject is coerced
     * (float → integer, `"true"` → true, number → string) or dropped (xray then uses its default).
     * Recurses so nested `xmux`, `extra` and `downloadSettings.xhttpSettings` are covered too.
     */
    private fun sanitizeXhttpExtra(obj: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in obj) {
            when {
                // Each `let` drops the field when the value can't be salvaged.
                k in XHTTP_INT32_RANGE_KEYS -> normalizeInt32Range(v)?.let { put(k, it) }
                k in XHTTP_INT_KEYS -> normalizeInt(v)?.let { put(k, it) }
                k in XHTTP_BOOL_KEYS -> normalizeBool(v)?.let { put(k, it) }
                k in XHTTP_STRING_KEYS -> normalizeString(v)?.let { put(k, it) }
                // `headers` is map[string]string — its KEYS are arbitrary, so never treat them as fields.
                k == "headers" -> (v as? JsonObject)?.let { put(k, sanitizeHeaders(it)) }
                k == "downloadSettings" -> (v as? JsonObject)?.let { put(k, sanitizeDownloadSettings(it)) }
                v is JsonObject -> put(k, sanitizeXhttpExtra(v)) // `xmux`, a nested `extra`
                else -> put(k, v)
            }
        }
    }

    /** `downloadSettings` is a whole StreamConfig, not a SplitHTTPConfig — only its xhttp part is ours. */
    private fun sanitizeDownloadSettings(obj: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in obj) {
            if (k == "xhttpSettings" && v is JsonObject) put(k, sanitizeXhttpExtra(v)) else put(k, v)
        }
    }

    /** `headers` is map[string]string: a non-string value aborts the build, so coerce it or drop it. */
    private fun sanitizeHeaders(obj: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in obj) normalizeString(v)?.let { put(k, it) }
    }

    /** A value valid for xray's Int32Range → returned unchanged; a float → its integer; else null (drop). */
    private fun normalizeInt32Range(v: JsonElement): JsonElement? {
        val prim = v as? JsonPrimitive ?: return null // an object/array is never a valid range
        if (prim.isString) {
            val s = prim.content
            if (s.isEmpty() || s.toIntOrNull() != null || INT32_RANGE_REGEX.matches(s)) return prim
            return s.toDoubleOrNull()?.let { JsonPrimitive(it.toLong()) } // "1000.0" → 1000, else drop
        }
        val c = prim.content // a JSON number / bool / null literal
        if (c.toIntOrNull() != null) return prim                       // plain integer — keep verbatim
        return c.toDoubleOrNull()?.let { JsonPrimitive(it.toLong()) }  // float → integer; bool/null → drop
    }

    /** A JSON integer → kept verbatim; a float or its string form → the integer; else null (drop). */
    private fun normalizeInt(v: JsonElement): JsonElement? {
        val prim = v as? JsonPrimitive ?: return null
        val c = prim.content
        if (!prim.isString && c.toLongOrNull() != null) return prim // already a JSON integer
        c.toLongOrNull()?.let { return JsonPrimitive(it) }          // "20000" → 20000
        val d = c.toDoubleOrNull() ?: return null                   // bool/null/garbage → drop
        return if (d.isFinite()) JsonPrimitive(d.toLong()) else null // 20000.0 → 20000
    }

    /** A JSON bool → kept verbatim; `"true"`/1 and friends → the bool; else null (drop). */
    private fun normalizeBool(v: JsonElement): JsonElement? {
        val prim = v as? JsonPrimitive ?: return null
        if (!prim.isString && (prim.content == "true" || prim.content == "false")) return prim
        return when (prim.content.lowercase()) {
            "true", "1", "1.0" -> JsonPrimitive(true)
            "false", "0", "0.0" -> JsonPrimitive(false)
            else -> null
        }
    }

    /** A JSON string → kept verbatim; a number/bool literal → its text; an object/array/null → drop. */
    private fun normalizeString(v: JsonElement): JsonElement? {
        val prim = v as? JsonPrimitive ?: return null
        if (prim.isString) return prim
        if (prim is JsonNull) return null
        return JsonPrimitive(prim.content)
    }

    private fun buildStreamSettings(
        profile: ProxyProfile,
        fragmentDialer: Boolean = false,
        // When set, the transport's underlying socket is dialed through this outbound tag
        // (transport-level chaining that preserves THIS profile's transport, e.g. xhttp). Mutually
        // exclusive with [fragmentDialer] in practice (fragment only runs when there is no detour).
        dialerProxyTag: String? = null,
        // Cascade base over xhttp: pack MANY tunnel streams onto FEW HTTP/2 connections. The SOCKS
        // loopback opens a fresh connection to this xhttp main per app-flow; without a high xmux
        // concurrency the main spawned a new H2 connection EACH time (xmuxClients 1→18) and the server
        // dropped them past ~14 (broken pipe / stalls). An xhttp 2nd proxy never hit this because its own
        // mux collapsed everything to ~1-2 connections — this makes a non-muxable (Vision) 2nd match that.
        xhttpHighConcurrency: Boolean = false,
    ) = buildJsonObject {
        if (dialerProxyTag != null) {
            putJsonObject("sockopt") { put("dialerProxy", dialerProxyTag) }
        } else if (fragmentDialer) {
            putJsonObject("sockopt") { put("dialerProxy", "fragment") }
        }
        val network = when (profile.network) {
            ProxyProfile.NETWORK_WS -> "ws"
            ProxyProfile.NETWORK_GRPC -> "grpc"
            ProxyProfile.NETWORK_HTTP -> "http"
            ProxyProfile.NETWORK_HTTPUPGRADE -> "httpupgrade"
            ProxyProfile.NETWORK_XHTTP -> "xhttp"
            else -> "tcp"
        }
        put("network", network)

        when (profile.security) {
            ProxyProfile.SECURITY_TLS -> {
                put("security", "tls")
                putJsonObject("tlsSettings") {
                    // Blank SNI: take the HTTP Host (what v2rayN/Happ do), not the address — a CDN-fronted
                    // ws/http server is picked by SNI, and the bare IP/address got every such link dropped.
                    put("serverName", profile.sni.ifBlank {
                        profile.host.substringBefore(',').trim().takeIf {
                            it.isNotEmpty() && network != "tcp" && network != "grpc"
                        } ?: profile.server
                    })
                    put("allowInsecure", profile.allowInsecure)
                    if (profile.fingerprint.isNotBlank()) put("fingerprint", profile.fingerprint)
                    if (profile.alpn.isNotEmpty()) {
                        putJsonArray("alpn") { profile.alpn.forEach { add(it) } }
                    }
                    if (profile.pinnedCertSha256.isNotBlank()) put("pinnedPeerCertSha256", profile.pinnedCertSha256)
                    if (profile.verifyCertByName.isNotBlank()) put("verifyPeerCertByName", profile.verifyCertByName)
                    if (profile.echConfigList.isNotBlank()) put("echConfigList", profile.echConfigList)
                }
            }

            ProxyProfile.SECURITY_REALITY -> {
                put("security", "reality")
                putJsonObject("realitySettings") {
                    put("serverName", profile.sni.ifBlank { profile.server })
                    if (profile.fingerprint.isNotBlank()) put("fingerprint", profile.fingerprint)
                    put("publicKey", profile.realityPublicKey)
                    put("shortId", profile.realityShortId)
                    if (profile.realityMldsa65Verify.isNotBlank()) put("mldsa65Verify", profile.realityMldsa65Verify)
                    if (profile.realitySpiderX.isNotBlank()) put("spiderX", profile.realitySpiderX)
                }
            }

            else -> put("security", "none")
        }
        jsonObjectOrNull(profile.finalMask)?.let { put("finalmask", it) }

        when (network) {
            "ws" -> putJsonObject("wsSettings") {
                if (profile.path.isNotBlank()) put("path", profile.path)
                if (profile.host.isNotBlank()) putJsonObject("headers") { put("Host", profile.host) }
            }

            "grpc" -> putJsonObject("grpcSettings") {
                if (profile.path.isNotBlank()) put("serviceName", profile.path)
            }

            "xhttp" -> putJsonObject("xhttpSettings") {
                if (profile.path.isNotBlank()) put("path", profile.path)
                if (profile.host.isNotBlank()) put("host", profile.host)
                // The server may pin a mode (e.g. packet-up) and then refuses the one "auto" picks.
                put("mode", profile.xhttpMode.ifBlank { "auto" })
                // Cascade base: spread the loopback's per-app-flow tunnels across a SMALL POOL of reused
                // H2 connections (4-8). Funnelling everything onto 1 connection (high maxConcurrency)
                // chokes on H2 head-of-line blocking; opening one-per-flow (no xmux) overran the server
                // past ~14 (the 18-connection broken-pipe). A 4-8 pool is under that cap yet parallel.
                val xmux = if (xhttpHighConcurrency) buildJsonObject {
                    put("maxConnections", "4-8")
                    put("cMaxReuseTimes", "64-128")
                    // Xray only applies its own xmux defaults when the WHOLE block is absent, so an
                    // override silently zeroed these two and every H2 connection was then reused
                    // forever (`cMaxLifetimeMs`, which used to sit here, is not even a field of
                    // XmuxConfig — it was dropped on parse). Restate Xray's defaults explicitly.
                    put("hMaxRequestTimes", "600-900")
                    put("hMaxReusableSecs", "1800-3000")
                } else null
                // The link's `extra` (padding/obfs/session…) must match the server. Xray REPLACES the
                // settings with `extra` (keeping only host/path/mode), so our xmux has to go inside it.
                val extra = jsonObjectOrNull(profile.xhttpExtra)?.let { sanitizeXhttpExtra(it) }
                if (extra != null) {
                    put("extra", if (xmux != null && "xmux" !in extra) JsonObject(extra + ("xmux" to xmux)) else extra)
                } else if (xmux != null) {
                    put("xmux", xmux)
                }
            }

            "httpupgrade" -> putJsonObject("httpupgradeSettings") {
                if (profile.path.isNotBlank()) put("path", profile.path)
                if (profile.host.isNotBlank()) put("host", profile.host)
            }

            "http" -> putJsonObject("httpSettings") {
                if (profile.path.isNotBlank()) put("path", profile.path)
                if (profile.host.isNotBlank()) putJsonArray("host") { add(profile.host) }
            }
        }
    }
}
