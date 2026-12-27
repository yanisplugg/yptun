package org.olcbox.app.vpn.adblock

/**
 * Thin KMP bridge from `jvmSharedMain` to the Rust `yptun-ffi` ad-blocking helpers
 * (`yptun_ffi.kt` lives separately in `androidMain` and `jvmMain`).
 */
internal expect object RustAdblock {
    fun isExemptHost(host: String): Boolean
    fun shouldBlockUrl(host: String, pathAndQuery: String): Boolean
    fun isIpLiteral(host: String): Boolean
    fun parseTlsSni(record: ByteArray): String?
    fun injectCosmeticHtml(body: ByteArray, contentEncoding: String): ByteArray?
}
