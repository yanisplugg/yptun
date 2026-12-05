package org.olcbox.app.data.importer

import org.olcbox.app.data.model.ProxyProfile

/**
 * Recognises an AmneziaWG or plain WireGuard configuration: a wg-quick INI whose `[Interface]`
 * carries either Amnezia obfuscation knobs (Jc/Jmin/Jmax/S1..S4/H1..H4/I1..I5) or standard
 * WireGuard `[Interface]` + `[Peer]` fields. The whole INI is preserved in [ProxyProfile.awgConfig]
 * (the awgproxy module re-parses it); server/port come from the peer Endpoint for display/dedup.
 */
object AmneziaWgParser {

    private val AWG_KEYS = setOf(
        "jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4",
        "i1", "i2", "i3", "i4", "i5", "j1", "j2", "j3", "itime",
        "headerprotectionkey", "contentpaddingaddition",
    )

    /** True when [text] sets at least one AmneziaWG obfuscation parameter. */
    fun hasAmneziaObfuscation(text: String): Boolean {
        if (!text.contains("[Interface]", ignoreCase = true)) return false
        return text.lineSequence().any { line ->
            val eq = line.indexOf('=')
            eq > 0 && line.substring(0, eq).trim().lowercase() in AWG_KEYS
        }
    }

    /** True when [text] looks like an AmneziaWG wg-quick config (has [Interface] + an awg knob). */
    fun looksLikeAmneziaWg(text: String): Boolean = hasAmneziaObfuscation(text)

    /** True when [text] looks like a plain WireGuard wg-quick config (no AmneziaWG knobs). */
    fun looksLikeWireGuard(text: String): Boolean {
        if (!text.contains("[Interface]", ignoreCase = true)) return false
        if (!text.contains("[Peer]", ignoreCase = true)) return false
        if (hasAmneziaObfuscation(text)) return false
        var hasPrivateKey = false
        var hasPeerKeyOrEndpoint = false
        for (line in text.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            when (key) {
                "privatekey" -> hasPrivateKey = true
                "publickey", "endpoint" -> hasPeerKeyOrEndpoint = true
            }
        }
        return hasPrivateKey && hasPeerKeyOrEndpoint
    }

    /** True for either AmneziaWG or plain WireGuard wg-quick config. */
    fun looksLikeWgOrAmnezia(text: String): Boolean = looksLikeAmneziaWg(text) || looksLikeWireGuard(text)

    fun parse(text: String): ProxyProfile? {
        if (!looksLikeWgOrAmnezia(text)) return null
        val isAmnezia = hasAmneziaObfuscation(text)
        val protocolName = if (isAmnezia) "AmneziaWG" else "WireGuard"
        var endpoint = ""
        var name = ""
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#")) {
                name = line.removePrefix("#").trim().ifBlank { name }
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            if (key == "endpoint") endpoint = value
        }
        val (host, port) = endpoint.takeIf { it.isNotBlank() }
            ?.let { UriCodec.splitHostPort(it) }
            ?: (protocolName.lowercase() to 0)

        return ProxyProfile(
            tag = name.ifBlank { if (host.isNotBlank()) "$protocolName $host" else protocolName },
            type = ProxyProfile.TYPE_AMNEZIAWG,
            server = host,
            serverPort = port,
            awgConfig = text.trim(),
        )
    }
}
