package org.olcbox.app.vpn

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.olcbox.app.data.model.ProxyProfile

/** Helper utilities for serializing and sanitizing SSTP profiles for the Go `kazcores/sstp` engine. */
object SstpConfigJson {
    /**
     * Strips `https://` / `http://` / `sstp://`, path suffix, and optional port from a server string
     * so pasting e.g. `https://xxxxx.netcraze.link/` cleanly produces `xxxxx.netcraze.link`.
     */
    fun sanitizeServerHost(raw: String): String {
        var s = raw.trim()
        for (prefix in listOf("https://", "http://", "sstp://")) {
            if (s.startsWith(prefix, ignoreCase = true)) {
                s = s.substring(prefix.length)
                break
            }
        }
        val slash = s.indexOf('/')
        if (slash >= 0) s = s.substring(0, slash)
        val at = s.lastIndexOf('@')
        if (at >= 0) s = s.substring(at + 1)
        if (s.startsWith('[') && s.contains(']')) {
            s = s.substring(1, s.indexOf(']'))
        } else {
            val colon = s.indexOf(':')
            if (colon > 0 && s.indexOf(':', colon + 1) < 0) {
                s = s.substring(0, colon)
            }
        }
        return s.trim()
    }

    /** Encodes [profile] as the JSON payload expected by `sstp.Start` / `YpSstpStart` and `Probe`. */
    fun encode(profile: ProxyProfile): String = buildJsonObject {
        val host = sanitizeServerHost(profile.server)
        put("server", host)
        put("port", profile.serverPort.takeIf { it in 1..65535 } ?: 443)
        put("username", profile.username)
        put("password", profile.password)
        put("sni", sanitizeServerHost(profile.sni))
        put("allow_insecure", profile.allowInsecure)
    }.toString()
}
