package org.olcbox.app.data.importer

import org.olcbox.app.core.subDecodeBase64Chunk
import org.olcbox.app.core.subDecryptLine
import org.olcbox.app.core.subDecryptLines
import org.olcbox.app.core.subMaybeBase64Decode
import org.olcbox.app.core.subToLinkText
import org.olcbox.app.core.subToLinks

internal actual object RustSubscription {
    actual fun toLinkText(body: String): String? = runCatching { subToLinkText(body) }.getOrNull()
    actual fun toLinks(body: String): List<String>? = runCatching { subToLinks(body) }.getOrNull()
    actual fun maybeBase64Decode(value: String): Result<String?> = runCatching { subMaybeBase64Decode(value) }
    actual fun decodeBase64Chunk(value: String): Result<String?> = runCatching { subDecodeBase64Chunk(value) }
    actual fun decryptLines(text: String): Pair<String, Boolean>? =
        runCatching { subDecryptLines(text).let { it.text to it.encrypted } }.getOrNull()
    actual fun decryptLine(line: String): Result<String?> = runCatching { subDecryptLine(line) }
}
