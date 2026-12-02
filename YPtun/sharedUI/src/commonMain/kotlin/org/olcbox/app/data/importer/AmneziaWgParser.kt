package org.olcbox.app.data.importer

import org.olcbox.app.data.model.ProxyProfile

/**
 * Recognises an AmneziaWG configuration: a wg-quick INI whose `[Interface]` carries the Amnezia
 * obfuscation knobs (Jc/Jmin/Jmax/S1/S2/H1..H4). The whole INI is preserved in
 * [ProxyProfile.awgConfig] (the awgproxy module re-parses it); server/port come from the peer
 * Endpoint for display/dedup.
 */
object AmneziaWgParser {

    private val AWG_KEYS = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5")

    /**
     * True when [text] looks like an AmneziaWG or standard WireGuard wg-quick config:
     * has `[Interface]` + either an AWG obfuscation knob or `[Peer]` with `PrivateKey` + `PublicKey`.
     */
    fun looksLikeAmneziaWg(text: String): Boolean {
        if (!text.contains("[Interface]", ignoreCase = true)) return false
        var hasAwgKnob = false
        var hasPrivateKey = false
        var hasPublicKey = false
        for (line in text.lineSequence()) {
            val key = line.substringBefore('=', "").trim().lowercase()
            if (key in AWG_KEYS) hasAwgKnob = true
            if (key == "privatekey") hasPrivateKey = true
            if (key == "publickey") hasPublicKey = true
        }
        return hasAwgKnob || (text.contains("[Peer]", ignoreCase = true) && hasPrivateKey && hasPublicKey)
    }

    fun parse(text: String): ProxyProfile? {
        if (!looksLikeAmneziaWg(text)) return null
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
            ?: ("amneziawg" to 0)

        return ProxyProfile(
            tag = name.ifBlank { if (host.isNotBlank()) "AmneziaWG $host" else "AmneziaWG" },
            type = ProxyProfile.TYPE_AMNEZIAWG,
            server = host,
            serverPort = port,
            awgConfig = text.trim(),
        )
    }
}
