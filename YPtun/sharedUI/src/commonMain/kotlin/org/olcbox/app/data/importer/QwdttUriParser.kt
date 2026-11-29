package org.olcbox.app.data.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.VkTurnConfig
import org.olcbox.app.data.model.WdttPlusOptions

/**
 * Parses the qWDTT quick link the wdtt-server's Telegram bot emits (see wdtt-server/database_bot.go):
 *
 * ```
 * qwdtt://config?name=<esc>&peer=<esc>&hashes=<esc>&workers=9&port=9000&pass=<esc>
 * ```
 *
 * `peer` is the wdtt-server host only (its DTLS port is the client default 56000, so the quick link
 * omits it); `port` is the LOCAL WireGuard listen port; `hashes` are the VK hashes the core dials with;
 * `pass` is the server password. Everything else — the WireGuard keys — the WDTT core fetches from the
 * server at runtime (GETCONF), so the link carries no WG config. Maps onto a VK-TURN location whose
 * core is [org.olcbox.app.data.model.VkTurnConfig.CORE_WDTT].
 *
 * Also parses JSON qWDTT configs & subscriptions emitted by the bot (`qwdtt_*.conf`) or panels:
 * single JSON object, JSON array of config objects, or wrapper objects (`servers`/`configs`/`qwdtt`/...).
 */
object QwdttUriParser {

    const val SCHEME = "qwdtt://"

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val PROXY_PROTOCOLS = setOf("vless", "vmess", "trojan", "shadowsocks", "socks", "http")
    private val WRAPPER_KEYS = listOf("qwdtt", "servers", "configs", "profiles", "items", "nodes", "locations", "list", "data")

    data class QwdttLink(
        val name: String,
        /** wdtt-server host (no port — the DTLS port defaults to 56000 on the client). */
        val peer: String,
        /**
         * VK hashes, ONE PER LINE — the storage format `VkTurnConfig.vkLink` uses everywhere else
         * (the location settings edit it as one field per line). The server link packs them
         * comma-separated; [parse] splits them so each hash lands in its own «Ссылка на звонок VK».
         */
        val hashes: String,
        val password: String,
        /** Local WireGuard listen port; 0 → the default. */
        val listenPort: Int,
        /** Workers per hash; 0 → the core default. */
        val workers: Int,
        /** Optional explicit wdtt-server DTLS port (0 → keep default 56000). */
        val wdttPort: Int = 0,
        /** Optional advanced qWDTT core knobs parsed from JSON exports. */
        val wdttPlus: WdttPlusOptions = WdttPlusOptions(),
    )

    fun parse(uri: String): QwdttLink? {
        val trimmed = uri.trim()
        if (!trimmed.startsWith(SCHEME, ignoreCase = true)) return null
        // qwdtt://config?<query> — tolerate a missing/other authority, we only need the query.
        val query = trimmed.substringAfter('?', "")
        if (query.isBlank()) return null
        val p = UriCodec.parseQuery(query)

        val peer = p["peer"]?.trim().orEmpty()
        val password = p["pass"]?.trim().orEmpty()
        if (peer.isBlank() || password.isBlank()) return null

        return QwdttLink(
            name = p["name"]?.trim().orEmpty(),
            peer = peer,
            hashes = splitHashes(p["hashes"].orEmpty()).joinToString("\n"),
            password = password,
            listenPort = p["port"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
            workers = p["workers"]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0,
        )
    }

    /** True when [text] parses as a qWDTT JSON config, array, or subscription wrapper. */
    fun looksLikeQwdttJson(text: String): Boolean = parseJsonEntries(text).isNotEmpty()

    /**
     * Parses qWDTT JSON config(s) from a single object (e.g. `qwdtt_*.conf` from `wdtt-server`),
     * a JSON array of objects, or a wrapper JSON object (`servers`/`configs`/`qwdtt`/...).
     */
    fun parseJsonEntries(text: String): List<QwdttLink> {
        val unwrapped = unwrapJsonFence(text)
        if (!unwrapped.startsWith("{") && !unwrapped.startsWith("[")) return emptyList()
        val root = runCatching { lenientJson.parseToJsonElement(unwrapped) }.getOrNull() ?: return emptyList()
        val candidates = collectCandidateObjects(root)
        return candidates.mapNotNull(::parseJsonObject)
    }

    /** Strips optional UTF-8 BOM and surrounding Markdown triple-backtick fences around JSON. */
    internal fun unwrapJsonFence(text: String): String {
        var trimmed = text.trim().removePrefix("\uFEFF").trim()
        if (trimmed.startsWith("```")) {
            val firstNewline = trimmed.indexOf('\n')
            val closing = trimmed.lastIndexOf("```")
            if (firstNewline > 0 && closing > firstNewline) {
                trimmed = trimmed.substring(firstNewline + 1, closing).trim()
            }
        }
        return trimmed
    }

    private fun collectCandidateObjects(root: JsonElement): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        when (root) {
            is JsonArray -> root.forEach { element ->
                (element as? JsonObject)?.let { out += it }
            }
            is JsonObject -> {
                // Never treat a YPtun backup/entry JSON or Xray/sing-box full config as raw qWDTT.
                if (isForeignConfigContainer(root)) return emptyList()
                out += root
                val nestedContainers = buildList {
                    add(root)
                    (root["data"] as? JsonObject)?.let { dataObj ->
                        add(dataObj)
                        out += dataObj
                    }
                }
                for (container in nestedContainers) {
                    for (key in WRAPPER_KEYS) {
                        val arr = container[key] as? JsonArray ?: continue
                        arr.forEach { elem ->
                            (elem as? JsonObject)?.let { out += it }
                        }
                    }
                }
            }
            else -> Unit
        }
        return out
    }

    private fun isForeignConfigContainer(obj: JsonObject): Boolean {
        if (obj["outbounds"] is JsonArray || obj["endpoints"] is JsonArray) return true
        if (obj["vkturn"] is JsonObject || obj["location"] is JsonObject) return true
        val locations = obj["locations"] as? JsonArray
        if (locations != null && obj["version"] != null) return true
        if (locations != null && locations.any { elem ->
                val item = elem as? JsonObject ?: return@any false
                item["location"] is JsonObject || item["storage_id"] != null || item["storageId"] != null
            }
        ) {
            return true
        }
        return false
    }

    private fun parseJsonObject(obj: JsonObject): QwdttLink? {
        if (obj["outbounds"] is JsonArray || obj["endpoints"] is JsonArray) return null
        if (obj["vkturn"] is JsonObject || obj["location"] is JsonObject) return null

        val protocol = obj.firstString("protocol", "type", "core", "engine")?.lowercase()
        val isExplicitQwdtt = protocol == "qwdtt" || protocol == "wdtt"
        if (protocol != null && (protocol in PROXY_PROTOCOLS || (!isExplicitQwdtt && obj["server_port"] != null))) {
            return null
        }

        val hasQwdttSignal = isExplicitQwdtt ||
            obj.hasAnyKey(
                "peer", "wdttPeer", "wdtt_peer",
                "vkHashes", "vk_hashes",
                "workersPerHash", "workers_per_hash", "wdttWorkers", "wdtt_workers"
            ) ||
            (obj.hasAnyKey("hashes", "vkLink", "vk_link", "vkLinks", "vk_links") &&
                obj.hasAnyKey("host", "server", "address"))
        if (!hasQwdttSignal) return null

        val peer = obj.firstString("peer", "wdttPeer", "wdtt_peer", "host", "server", "address").orEmpty().trim()
        if (peer.isBlank()) return null

        val hashes = extractHashes(obj)
        val password = obj.firstString("password", "pass", "wdttPassword", "wdtt_password", "secret", "key")
            .orEmpty().trim()
        if (password.isBlank() && hashes.isBlank() && !isExplicitQwdtt) return null

        val explicitListenPort = obj.firstPort("listenPort", "listen_port", "localPort", "local_port", "wgPort", "wg_port")
            ?: obj.firstString("listen", "listenAddr", "listen_addr")
                ?.substringAfterLast(':', "")
                ?.trim()
                ?.toIntOrNull()
                ?.takeIf { it in 1..65535 }
        val genericPort = obj.firstPort("port")
        val explicitServerPort = obj.firstPort("wdttPort", "wdtt_port", "peerPort", "peer_port", "serverPort", "server_port")

        val listenPort = explicitListenPort
            ?: genericPort?.takeUnless { it == VkTurnConfig.DEFAULT_WDTT_PORT && explicitServerPort == null }
            ?: 0
        val wdttPort = explicitServerPort
            ?: genericPort?.takeIf { it == VkTurnConfig.DEFAULT_WDTT_PORT && explicitListenPort == null }
            ?: 0

        val workers = obj.firstInt("workersPerHash", "workers_per_hash", "workers", "wdttWorkers", "wdtt_workers")
            ?.takeIf { it > 0 } ?: 0
        val name = obj.firstString("name", "label", "tag", "remarks", "remark", "title").orEmpty().trim()

        val wdttPlus = WdttPlusOptions(
            rtNetworkMode = obj.firstBool("turnTcp", "turn_tcp", "rtNetworkMode", "rt_network_mode") ?: false,
            obfsVideo = obj.firstBool("obfsVideo", "obfs_video")
                ?: (obj.firstString("obfs")?.equals("video", ignoreCase = true) == true),
            goDns = obj.firstString("goDns", "go_dns", "dns").orEmpty().trim(),
            vkAnonLegacy = obj.firstBool("vkAnonLegacy", "vk_anon_legacy")
                ?: (obj.firstString("vkAnonPath", "vk_anon_path")?.equals("legacy", ignoreCase = true) == true),
            turnHost = obj.firstString("turnHost", "turn_host").orEmpty().trim(),
            turnPort = obj.firstString("turnPort", "turn_port")?.takeIf { it.toIntOrNull() in 1..65535 }
                ?: obj.firstPort("turnPort", "turn_port")?.toString().orEmpty(),
            rawMode = obj.firstBool("rawMode", "raw_mode", "raw") ?: false,
            rawPort = obj.firstPort("rawPort", "raw_port") ?: 0,
        )

        return QwdttLink(
            name = name,
            peer = peer,
            hashes = hashes,
            password = password,
            listenPort = listenPort,
            workers = workers,
            wdttPort = wdttPort,
            wdttPlus = wdttPlus,
        )
    }

    private fun extractHashes(obj: JsonObject): String {
        val raw = mutableListOf<String>()
        for (key in listOf("vkHashes", "vk_hashes", "hashes", "vkLink", "vk_link", "vkLinks", "vk_links", "calls", "callLinks")) {
            when (val elem = obj[key]) {
                is JsonPrimitive -> elem.contentOrNull?.let { raw += splitHashes(it) }
                is JsonArray -> elem.forEach { item ->
                    (item as? JsonPrimitive)?.contentOrNull?.let { raw += splitHashes(it) }
                }
                else -> Unit
            }
        }
        return raw.distinct().joinToString("\n")
    }

    private fun JsonObject.hasAnyKey(vararg keys: String): Boolean = keys.any { containsKey(it) }

    private fun JsonObject.firstString(vararg keys: String): String? {
        for (key in keys) {
            val v = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun JsonObject.firstInt(vararg keys: String): Int? {
        for (key in keys) {
            val p = this[key] as? JsonPrimitive ?: continue
            val v = p.intOrNull ?: p.contentOrNull?.trim()?.toIntOrNull()
            if (v != null) return v
        }
        return null
    }

    private fun JsonObject.firstPort(vararg keys: String): Int? =
        firstInt(*keys)?.takeIf { it in 1..65535 }

    private fun JsonObject.firstBool(vararg keys: String): Boolean? {
        for (key in keys) {
            val p = this[key] as? JsonPrimitive ?: continue
            val v = p.booleanOrNull ?: when (p.contentOrNull?.trim()?.lowercase()) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
            if (v != null) return v
        }
        return null
    }

    /** Re-emits the quick link for a stored WDTT VK-TURN location (round-trips [parse]). */
    fun compose(name: String, vk: VkTurnConfig): String {
        val port = vk.listenPort.takeIf { it in 1..65535 } ?: LocationConfig.DEFAULT_FREETURN_PORT
        val params = buildList {
            if (name.isNotBlank()) add("name" to name)
            add("peer" to vk.wdttPeer.trim())
            splitHashes(vk.vkLink).takeIf { it.isNotEmpty() }?.let { add("hashes" to it.joinToString(",")) }
            if (vk.wdttWorkers > 0) add("workers" to vk.wdttWorkers.toString())
            add("port" to port.toString())
            add("pass" to vk.wdttPassword.trim())
        }
        return SCHEME + "config?" + params.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
    }

    /**
     * Splits a hash list the way the qWDTT core does (`wdtt/group.go` `ParseHashes`): commas,
     * semicolons or any whitespace, blanks dropped. Lets the server's comma-separated `hashes=` and
     * our newline-separated [VkTurnConfig.vkLink] round-trip through the same parser.
     */
    private fun splitHashes(raw: String): List<String> =
        raw.split(',', ';', '\n', '\r', '\t', ' ').map { it.trim() }.filter { it.isNotEmpty() }

    /** Minimal RFC 3986 percent-encoding for query values. */
    private fun encode(value: String): String = buildString {
        for (b in value.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-_.~") append(ch)
            else {
                append('%'); append("0123456789ABCDEF"[c shr 4]); append("0123456789ABCDEF"[c and 0x0F])
            }
        }
    }
}
