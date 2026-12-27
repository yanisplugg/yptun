package org.olcbox.app.data.importer

/**
 * Thin KMP bridge from `commonMain` to the Rust `yptun-ffi` share-link parser & composer.
 * Returns `null` on targets where the FFI isn't linked or on any error so callers fall back
 * transparently to pure Kotlin.
 */
internal expect object RustShareLink {
    fun parseJson(uri: String): String?
    fun composeJson(profileJson: String): String?
}
