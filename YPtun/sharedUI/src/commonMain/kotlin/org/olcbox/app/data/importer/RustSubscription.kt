package org.olcbox.app.data.importer

/**
 * Thin KMP bridge from `commonMain` to the Rust `yptun-ffi` subscription decoder &
 * `yptun-enc://` ChaCha20 decryptor. Returns `null` on targets where the FFI isn't linked
 * (so callers fall back transparently to pure Kotlin).
 */
internal expect object RustSubscription {
    fun toLinkText(body: String): String?
    fun toLinks(body: String): List<String>?
    fun maybeBase64Decode(value: String): Result<String?>
    fun decodeBase64Chunk(value: String): Result<String?>
    fun decryptLines(text: String): Pair<String, Boolean>?
    fun decryptLine(line: String): Result<String?>
}
