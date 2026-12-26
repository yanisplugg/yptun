package org.olcbox.app.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * A named routing profile, Happ-compatible. The wire shape mirrors the JSON carried by
 * `happ://routing/add/<base64url-json>` links so such links deserialize straight into this class
 * (and our profiles re-export to the same format). It is applied to the generated sing-box / xray
 * config — either globally or pinned to a single location.
 *
 * Lists accept Xray/sing-box selectors: `geoip:ru`, `geosite:category-ads-all`, `domain:vk.com`,
 * CIDRs (`10.0.0.0/8`) and bare domains. `geoip:`/`geosite:` entries require the corresponding
 * `geoip.dat` / `geosite.dat` to be present (downloaded from [geoipUrl] / [geositeUrl]).
 */
@Serializable
data class RoutingProfile(
    @SerialName("name") val name: String = "",

    // Routing buckets (evaluated in [routeOrder]).
    @SerialName("blockip") val blockIp: List<String> = emptyList(),
    @SerialName("blocksites") val blockSites: List<String> = emptyList(),
    @SerialName("directip") val directIp: List<String> = emptyList(),
    @SerialName("directsites") val directSites: List<String> = emptyList(),
    @SerialName("proxyip") val proxyIp: List<String> = emptyList(),
    @SerialName("proxysites") val proxySites: List<String> = emptyList(),

    // DNS.
    @SerialName("dnshosts") val dnsHosts: Map<String, String> = emptyMap(),
    @SerialName("remotednsdomain") val remoteDnsDomain: String = "",
    @SerialName("remotednsip") val remoteDnsIp: String = "",
    @SerialName("remotednstype") val remoteDnsType: String = "",
    @SerialName("domesticdnsdomain") val domesticDnsDomain: String = "",
    @SerialName("domesticdnsip") val domesticDnsIp: String = "",
    @SerialName("domesticdnstype") val domesticDnsType: String = "",
    @SerialName("fakedns") val fakeDns: Boolean = false,

    @SerialName("domainstrategy") val domainStrategy: String = "IPIfNonMatch",
    /** Order the buckets are applied, dash-separated, e.g. "block-direct-proxy". */
    @SerialName("routeorder") val routeOrder: String = "block-direct-proxy",
    /** When true, everything not matched by a direct/block rule goes through the proxy. */
    @SerialName("globalproxy") val globalProxy: Boolean = true,

    // Geo database sources (each a URL to a v2ray-format .dat).
    @SerialName("geoipurl") val geoipUrl: String = "",
    @SerialName("geositeurl") val geositeUrl: String = "",

    // --- Expert (per-core) overrides. Local extension to the Happ format; ignored by other clients. ---
    /** When on, the per-core fields below override the generic settings for fine-grained control. */
    @SerialName("expert") val expertEnabled: Boolean = false,
    /** Xray `routing.domainStrategy` override (blank → derive from [domainStrategy]). */
    @SerialName("xraydomainstrategy") val xrayDomainStrategy: String = "",
    /** Xray inbound domain sniffing (needed for `domain:` rules to match TLS/HTTP by SNI/Host). */
    @SerialName("xraysniffing") val xraySniffing: Boolean = true,
    /** Xray `sniffing.routeOnly`: sniff for ROUTING only, keep dialing the original destination. */
    @SerialName("xrayrouteonly") val xrayRouteOnly: Boolean = false,
    /** sing-box DNS/route `strategy` override (blank → inherit the global traffic strategy). */
    @SerialName("singboxdomainstrategy") val singboxDomainStrategy: String = "",
    /** sing-box `sniff` action (recover the domain so domain rules match). */
    @SerialName("singboxsniff") val singboxSniff: Boolean = true,
    /** sing-box `resolve` action: resolve the sniffed domain to an IP so geoip/ip_cidr rules match. */
    @SerialName("singboxresolve") val singboxResolve: Boolean = false,

    /** Local-only id for our storage; not part of the Happ wire format. */
    @SerialName("_id") val id: String = "",
) {
    /**
     * True if any bucket carries an IP-based matcher (a CIDR or a `geoip:` selector). sing-box must
     * `resolve` sniffed domains before such rules can match a domain connection.
     */
    fun usesIpRules(): Boolean =
        (blockIp + directIp + proxyIp).any { it.trim().isNotEmpty() }

    /** The ASN numbers referenced by any IP bucket's `asn:` selectors (need network resolution to CIDRs). */
    fun referencedAsns(): Set<String> {
        val encoded = runCatching { exportJson.encodeToString(serializer(), this) }.getOrNull()
        encoded?.let { org.olcbox.app.data.importer.RustRouting.referencedAsns(it) }
            ?.let { return it.toSet() }
        return Asn.collect(blockIp + directIp + proxyIp)
    }

    /**
     * A copy with every `asn:N` selector replaced by that ASN's CIDR list (from [cidrsByAsn]). Applied
     * at config-build time so both cores see ordinary CIDRs. Unresolved ASNs contribute nothing.
     */
    fun expandAsn(cidrsByAsn: Map<String, List<String>>): RoutingProfile {
        if (referencedAsns().isEmpty()) return this
        return copy(
            blockIp = Asn.expand(blockIp, cidrsByAsn),
            directIp = Asn.expand(directIp, cidrsByAsn),
            proxyIp = Asn.expand(proxyIp, cidrsByAsn),
        )
    }

    /** True if any bucket references a `geoip:`/`geosite:` selector (needs the .dat files). */
    fun needsGeoFiles(): Boolean =
        (blockSites + directSites + proxySites).any { it.startsWith("geosite:", ignoreCase = true) } ||
            (blockIp + directIp + proxyIp).any { it.startsWith("geoip:", ignoreCase = true) }

    /**
     * A copy with every `geoip:`/`geosite:` selector removed (plain domains and CIDRs kept). Used as
     * a fallback on the Xray core when the geo `.dat` files aren't available, so the non-geo rules
     * (e.g. `domain:ru → direct`) still take effect instead of the whole profile being ignored.
     */
    fun withoutGeoSelectors(): RoutingProfile {
        fun strip(list: List<String>) = list.filterNot {
            val v = it.trim()
            v.startsWith("geoip:", ignoreCase = true) || v.startsWith("geosite:", ignoreCase = true)
        }
        return copy(
            blockIp = strip(blockIp), blockSites = strip(blockSites),
            directIp = strip(directIp), directSites = strip(directSites),
            proxyIp = strip(proxyIp), proxySites = strip(proxySites),
        )
    }

    /**
     * The through-the-proxy resolver this profile asks for, as an address the config builders take
     * (`1.1.1.1`, `https://…/dns-query`, `tls://…`), or null to keep the app's own setting. Happ puts a
     * DoH resolver in the `*dnsdomain` field and a plain one in `*dnsip`; both are understood.
     */
    fun remoteDnsAddress(): String? = dnsAddress(remoteDnsType, remoteDnsDomain, remoteDnsIp)

    /** The resolver for direct (not proxied) lookups this profile asks for, or null to keep the app's setting. */
    fun domesticDnsAddress(): String? = dnsAddress(domesticDnsType, domesticDnsDomain, domesticDnsIp)

    /** A copy whose remote resolver is [address] (blank = defer to the app). An unchanged value is left as stored. */
    fun withRemoteDns(address: String): RoutingProfile {
        val a = address.trim()
        if (a == remoteDnsAddress().orEmpty()) return this
        return if (a.startsWith("https://", ignoreCase = true)) copy(remoteDnsType = "DoH", remoteDnsDomain = a, remoteDnsIp = "")
        else copy(remoteDnsType = "", remoteDnsDomain = "", remoteDnsIp = a)
    }

    /** A copy whose direct resolver is [address] (blank = defer to the app). An unchanged value is left as stored. */
    fun withDomesticDns(address: String): RoutingProfile {
        val a = address.trim()
        if (a == domesticDnsAddress().orEmpty()) return this
        return if (a.startsWith("https://", ignoreCase = true)) copy(domesticDnsType = "DoH", domesticDnsDomain = a, domesticDnsIp = "")
        else copy(domesticDnsType = "", domesticDnsDomain = "", domesticDnsIp = a)
    }

    fun displayName(): String = name.ifBlank { "Routing profile" }

    /** Total number of selectors across every bucket (for a one-line summary in the UI). */
    fun ruleCount(): Int =
        blockIp.size + blockSites.size + directIp.size + directSites.size + proxyIp.size + proxySites.size

    /** Re-encodes this profile to a `happ://routing/add/<base64url-json>` link for sharing/export. */
    @OptIn(ExperimentalEncodingApi::class)
    fun toHappLink(): String {
        // Drop the local-only id before export so the link is portable.
        val json = exportJson.encodeToString(serializer(), copy(id = ""))
        org.olcbox.app.data.importer.RustRouting.happLink(json)?.let { return it }
        val payload = Base64.UrlSafe.encode(json.encodeToByteArray()).trimEnd('=')
        return "happ://routing/add/$payload"
    }

    companion object {
        /** Buckets in the order named by [routeOrder] (unknown tokens ignored). */
        val DEFAULT_ORDER = listOf("block", "direct", "proxy")

        /** Sentinel id meaning "explicitly no routing profile" (overrides the global default). */
        const val NONE_ID = "__none__"

        /** Stable id of the built-in convenience profile, seeded on first run. */
        const val DEFAULT_RU_DIRECT_ID = "default-ru-direct"

        /**
         * Built-in convenience profile: Russian sites (`.ru`) and Russian IPs go direct (no VPN),
         * everything else through the proxy. Uses `geoip:ru` (reliable country data in any geoip.dat)
         * and `domain:ru` (no geo file needed); add `geosite:ru` manually if your geosite.dat has it.
         */
        private fun dnsAddress(type: String, domain: String, ip: String): String? {
            val d = domain.trim()
            val i = ip.trim()
            return when {
                type.equals("DoH", ignoreCase = true) && d.isNotEmpty() ->
                    if ("://" in d) d else "https://$d/dns-query"
                i.isNotEmpty() -> i
                d.isNotEmpty() -> d
                else -> null
            }
        }

        fun russiaDirect(name: String = "Россия напрямую"): RoutingProfile = RoutingProfile(
            name = name,
            directSites = listOf(
                "domain:ru", "domain:su", "domain:xn--p1ai",
                "domain:vk.com", "domain:vk.ru", "domain:vkvideo.ru", "domain:ok.ru",
                "domain:yandex.ru", "domain:ya.ru", "domain:yandex.net", "domain:mail.ru",
                "domain:gosuslugi.ru", "domain:mos.ru", "domain:nalog.gov.ru", "domain:cbr.ru",
                "domain:sberbank.ru", "domain:sber.ru", "domain:tinkoff.ru", "domain:t-bank.ru",
                "domain:tbank.ru", "domain:vtb.ru", "domain:alfabank.ru",
                "domain:avito.ru", "domain:ozon.ru", "domain:wildberries.ru", "domain:wb.ru",
                "domain:rutube.ru", "domain:dzen.ru", "domain:kinopoisk.ru", "domain:2gis.ru",
            ),
            directIp = listOf(
                "geoip:ru",
                "77.88.8.8/32", "77.88.8.1/32",
            ),
            globalProxy = true,
            routeOrder = "block-direct-proxy",
            id = DEFAULT_RU_DIRECT_ID,
        )

        /** Stable id of the "China direct" preset, so adding it twice replaces rather than duplicates it. */
        const val PRESET_CN_DIRECT_ID = "preset-cn-direct"

        /** Stable id of the "Iran direct" preset, so adding it twice replaces rather than duplicates it. */
        const val PRESET_IR_DIRECT_ID = "preset-ir-direct"

        /**
         * Preset: Chinese sites and IPs go direct, everything else through the proxy.
         *
         * Only categories present in the default runetfreedom `geosite.dat` (and in SagerNet's sing-box
         * rule-sets) are used: `cn`, `geolocation-cn`, `geoip:cn` — an unknown category would make Xray
         * refuse the whole config / sing-box fail its rule-set fetch. `IPIfNonMatch` resolves a domain
         * no list knows and sends it direct when it lands on a Chinese IP. The plain `domain:` / CIDR
         * entries are the fallback that still works when the geo files could not be downloaded
         * ([withoutGeoSelectors] keeps them): the biggest Chinese services and domestic DNS resolvers.
         */
        fun chinaDirect(name: String = "China direct"): RoutingProfile = RoutingProfile(
            name = name,
            directSites = listOf(
                "geosite:cn", "geosite:geolocation-cn", "domain:cn",
                "domain:qq.com", "domain:wechat.com", "domain:baidu.com", "domain:bdstatic.com",
                "domain:taobao.com", "domain:tmall.com", "domain:alipay.com", "domain:alicdn.com",
                "domain:aliyun.com", "domain:aliyuncs.com", "domain:jd.com", "domain:bilibili.com",
                "domain:hdslb.com", "domain:douyin.com", "domain:bytedance.com", "domain:zhihu.com",
                "domain:weibo.com", "domain:163.com", "domain:126.net", "domain:xiaohongshu.com",
                "domain:meituan.com", "domain:pinduoduo.com", "domain:huawei.com", "domain:xiaomi.com",
                "domain:mi.com", "domain:iqiyi.com", "domain:youku.com", "domain:sohu.com",
            ),
            directIp = listOf(
                "geoip:cn",
                "223.5.5.5/32", "223.6.6.6/32", "119.29.29.29/32", "114.114.114.114/32",
            ),
            // Names resolved for proxied traffic go out through the VPN to Cloudflare; everything direct
            // (and the proxy server's own hostname) uses AliDNS, which answers Chinese names correctly
            // and is not poisoned. Read by [TrafficSettings.withProfileDns]; other profiles leave these blank.
            remoteDnsType = "DoU",
            remoteDnsIp = "1.1.1.1",
            domesticDnsType = "DoU",
            domesticDnsIp = "223.5.5.5",
            domainStrategy = "IPIfNonMatch",
            globalProxy = true,
            routeOrder = "block-direct-proxy",
            geoipUrl = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
            geositeUrl = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
            id = PRESET_CN_DIRECT_ID,
        )

        /**
         * Preset: Iranian sites and IPs go direct, everything else through the proxy.
         */
        fun iranDirect(name: String = "Iran direct"): RoutingProfile = RoutingProfile(
            name = name,
            directSites = listOf(
                "geosite:ir", "domain:ir", "domain:xn--mgba3a4f16a",
                "domain:aparat.com", "domain:digikala.com", "domain:shaparak.ir", "domain:divar.ir",
                "domain:torob.com", "domain:snapp.ir", "domain:tci.ir", "domain:bale.ai",
                "domain:rubika.ir", "domain:eitaa.com", "domain:telewebion.com", "domain:varzesh3.com",
                "domain:bmi.ir", "domain:banksepah.ir", "domain:tejaratbank.ir", "domain:bsi.ir",
                "domain:mellatbank.ir",
            ),
            directIp = listOf(
                "geoip:ir",
                "178.22.122.100/32", "185.51.200.2/32", "10.202.10.202/32", "10.202.10.10/32",
            ),
            remoteDnsType = "DoU",
            remoteDnsIp = "1.1.1.1",
            domesticDnsType = "DoU",
            domesticDnsIp = "178.22.122.100",
            domainStrategy = "IPIfNonMatch",
            globalProxy = true,
            routeOrder = "block-direct-proxy",
            geoipUrl = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
            geositeUrl = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
            id = PRESET_IR_DIRECT_ID,
        )

        /**
         * Default geo `.dat` sources (v2ray format) for xray-core. The runetfreedom releases track the
         * Russian blocklists the user routes around; both are overridable in [RoutingProfilesState].
         */
        const val DEFAULT_GEOIP_URL =
            "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geoip.dat"
        const val DEFAULT_GEOSITE_URL =
            "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geosite.dat"

        /** Accepted dash-separated bucket orderings offered in the editor. */
        val ROUTE_ORDERS = listOf(
            "block-direct-proxy",
            "block-proxy-direct",
            "direct-block-proxy",
            "proxy-block-direct",
        )

        /** Domain-resolution strategies accepted by both cores (mapped per-core at build time). */
        val DOMAIN_STRATEGIES = listOf("IPIfNonMatch", "IPOnDemand", "AsIs")

        /** Expert: native Xray `routing.domainStrategy` values. */
        val XRAY_DOMAIN_STRATEGIES = listOf("AsIs", "IPIfNonMatch", "IPOnDemand")

        /** Expert: native sing-box DNS/route strategy values ("" = inherit the global setting). */
        val SINGBOX_DOMAIN_STRATEGIES = listOf("", "prefer_ipv4", "prefer_ipv6", "ipv4_only", "ipv6_only")

        private val exportJson = Json { encodeDefaults = false }
    }
}
