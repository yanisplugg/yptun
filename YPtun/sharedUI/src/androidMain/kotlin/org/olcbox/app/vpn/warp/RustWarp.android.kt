package org.olcbox.app.vpn.warp

import org.olcbox.app.core.warpParseIni

internal actual object RustWarp {
    actual fun parseIniJson(ini: String, tag: String): String? =
        runCatching { warpParseIni(ini, tag) }.getOrNull()
}
