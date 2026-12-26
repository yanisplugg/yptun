package org.olcbox.app.vpn

import org.olcbox.app.core.buildSingboxConfigJson
import org.olcbox.app.core.buildXrayConfigJson
import org.olcbox.app.core.prepareRawXrayJson

internal actual object RustConfigGen {
    actual fun buildSingBoxConfig(profileJson: String, optionsJson: String): String? =
        runCatching { buildSingboxConfigJson(profileJson, optionsJson) }.getOrNull()

    actual fun buildXrayConfig(profileJson: String, optionsJson: String): String? =
        runCatching { buildXrayConfigJson(profileJson, optionsJson) }.getOrNull()

    actual fun prepareRawXray(rawConfigJson: String, optionsJson: String): String? =
        runCatching { prepareRawXrayJson(rawConfigJson, optionsJson) }.getOrNull()
}
