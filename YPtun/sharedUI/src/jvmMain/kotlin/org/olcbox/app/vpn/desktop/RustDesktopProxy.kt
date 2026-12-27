package org.olcbox.app.vpn.desktop

import org.olcbox.app.core.WinProxyState
import org.olcbox.app.core.WinRegistryEditKind
import org.olcbox.app.core.winProxyBypass
import org.olcbox.app.core.winProxyEnableHttpEdits
import org.olcbox.app.core.winProxyLooksLikeOurs
import org.olcbox.app.core.winProxyRegistryKey
import org.olcbox.app.core.winProxyRestoreEdits

/**
 * Thin JVM bridge to Rust `yptun-ffi` Windows system-proxy registry logic.
 * Returns `null` on any FFI failure so `WindowsProxyController` falls back safely to Kotlin.
 */
internal object RustDesktopProxy {
    fun registryKey(): String? = runCatching { winProxyRegistryKey() }.getOrNull()
    fun bypass(): String? = runCatching { winProxyBypass() }.getOrNull()

    fun enableHttpEdits(hostPort: String): List<RegistryEdit>? =
        runCatching { winProxyEnableHttpEdits(hostPort).map(::toEdit) }.getOrNull()

    fun restoreEdits(state: WindowsProxyState): List<RegistryEdit>? =
        runCatching { winProxyRestoreEdits(state.toFfi()).map(::toEdit) }.getOrNull()

    fun looksLikeOurs(state: WindowsProxyState): Boolean? =
        runCatching { winProxyLooksLikeOurs(state.toFfi()) }.getOrNull()

    private fun WindowsProxyState.toFfi() = WinProxyState(
        proxyEnable = proxyEnable,
        proxyServer = proxyServer,
        proxyOverride = proxyOverride,
        autoConfigUrl = autoConfigUrl,
    )

    private fun toEdit(e: org.olcbox.app.core.WinRegistryEdit): RegistryEdit = when (e.kind) {
        WinRegistryEditKind.SET_STRING -> RegistryEdit.SetString(e.name, e.stringValue.orEmpty())
        WinRegistryEditKind.SET_DWORD -> RegistryEdit.SetDword(e.name, e.dwordValue ?: 0)
        WinRegistryEditKind.DELETE -> RegistryEdit.Delete(e.name)
    }
}
