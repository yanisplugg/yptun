package org.olcbox.app.vpn.adblock

import org.olcbox.app.core.adblockInjectCosmeticHtml
import org.olcbox.app.core.adblockIsExemptHost
import org.olcbox.app.core.adblockIsIpLiteral
import org.olcbox.app.core.adblockParseTlsSni
import org.olcbox.app.core.adblockShouldBlockUrl

internal actual object RustAdblock {
    actual fun isExemptHost(host: String): Boolean = adblockIsExemptHost(host)
    actual fun shouldBlockUrl(host: String, pathAndQuery: String): Boolean = adblockShouldBlockUrl(host, pathAndQuery)
    actual fun isIpLiteral(host: String): Boolean = adblockIsIpLiteral(host)
    actual fun parseTlsSni(record: ByteArray): String? = adblockParseTlsSni(record)
    actual fun injectCosmeticHtml(body: ByteArray, contentEncoding: String): ByteArray? =
        adblockInjectCosmeticHtml(body, contentEncoding)?.body
}
