package org.olcbox.app.data.importer

import org.olcbox.app.core.isRoutingLink as ffiIsRoutingLink
import org.olcbox.app.core.looksLikeRoutingProfile as ffiLooksLikeRoutingProfile
import org.olcbox.app.core.parseRoutingProfile as ffiParseRoutingProfile
import org.olcbox.app.core.routingProfileAsns as ffiRoutingProfileAsns
import org.olcbox.app.core.routingProfileHappLink as ffiRoutingProfileHappLink

internal actual object RustRouting {
    actual fun isRoutingLink(link: String): Boolean? = runCatching { ffiIsRoutingLink(link) }.getOrNull()
    actual fun looksLikeRoutingProfile(text: String): Boolean? =
        runCatching { ffiLooksLikeRoutingProfile(text) }.getOrNull()
    actual fun parseProfileJson(text: String): String? = runCatching { ffiParseRoutingProfile(text) }.getOrNull()
    actual fun happLink(profileJson: String): String? = runCatching { ffiRoutingProfileHappLink(profileJson) }.getOrNull()
    actual fun referencedAsns(profileJson: String): List<String>? =
        runCatching { ffiRoutingProfileAsns(profileJson) }.getOrNull()
}
