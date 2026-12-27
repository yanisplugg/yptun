package org.olcbox.app.data.importer

import org.olcbox.app.core.composeShareLink
import org.olcbox.app.core.parseShareLink

internal actual object RustShareLink {
    actual fun parseJson(uri: String): String? = runCatching { parseShareLink(uri) }.getOrNull()
    actual fun composeJson(profileJson: String): String? = runCatching { composeShareLink(profileJson) }.getOrNull()
}
