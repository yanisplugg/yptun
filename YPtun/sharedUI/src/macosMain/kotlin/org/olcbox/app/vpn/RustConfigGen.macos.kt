package org.olcbox.app.vpn

internal actual object RustConfigGen {
    actual fun buildSingBoxConfig(profileJson: String, optionsJson: String): String? = null
    actual fun buildXrayConfig(profileJson: String, optionsJson: String): String? = null
    actual fun prepareRawXray(rawConfigJson: String, optionsJson: String): String? = null
}
