package org.olcbox.app.data.importer

/**
 * Thin KMP bridge from `commonMain` to the already-linked Rust `yptun-ffi` routing profile helpers.
 * Returns `null` on targets where FFI isn't linked or on any error so callers fall back to Kotlin.
 */
internal expect object RustRouting {
    fun isRoutingLink(link: String): Boolean?
    fun looksLikeRoutingProfile(text: String): Boolean?
    fun parseProfileJson(text: String): String?
    fun happLink(profileJson: String): String?
    fun referencedAsns(profileJson: String): List<String>?
}
