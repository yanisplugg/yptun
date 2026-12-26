package org.olcbox.app.data.importer

internal actual object RustRouting {
    actual fun isRoutingLink(link: String): Boolean? = null
    actual fun looksLikeRoutingProfile(text: String): Boolean? = null
    actual fun parseProfileJson(text: String): String? = null
    actual fun happLink(profileJson: String): String? = null
    actual fun referencedAsns(profileJson: String): List<String>? = null
}
