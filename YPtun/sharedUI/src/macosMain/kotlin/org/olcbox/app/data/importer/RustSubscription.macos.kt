package org.olcbox.app.data.importer

internal actual object RustSubscription {
    actual fun toLinkText(body: String): String? = null
    actual fun toLinks(body: String): List<String>? = null
    actual fun maybeBase64Decode(value: String): Result<String?> = Result.failure(UnsupportedOperationException())
    actual fun decodeBase64Chunk(value: String): Result<String?> = Result.failure(UnsupportedOperationException())
    actual fun decryptLines(text: String): Pair<String, Boolean>? = null
    actual fun decryptLine(line: String): Result<String?> = Result.failure(UnsupportedOperationException())
}
