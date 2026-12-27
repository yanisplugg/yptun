package org.olcbox.app.vpn.warp

/**
 * Thin KMP bridge from `commonMain` to Rust `yptun-ffi` WARP helpers (`yptun_core::warp`).
 * Returns `null` on targets where FFI isn't linked or on any error so callers fall back to Kotlin.
 */
internal expect object RustWarp {
    fun parseIniJson(ini: String, tag: String): String?
}
