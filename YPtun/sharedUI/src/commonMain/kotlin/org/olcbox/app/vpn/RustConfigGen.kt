package org.olcbox.app.vpn

/**
 * Thin KMP bridge from `commonMain` to the Rust `yptun-ffi` sing-box and Xray config builders.
 * Returns `null` on targets where the FFI isn't linked or on any error so callers fall back
 * transparently to pure Kotlin.
 */
internal expect object RustConfigGen {
    fun buildSingBoxConfig(profileJson: String, optionsJson: String): String?
    fun buildXrayConfig(profileJson: String, optionsJson: String): String?
    fun prepareRawXray(rawConfigJson: String, optionsJson: String): String?
}
