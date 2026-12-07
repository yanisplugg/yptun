package org.olcbox.app.vpn

data class AndroidSplitTunnelSettings(
    val mode: AndroidSplitTunnelMode = AndroidSplitTunnelMode.AllApps,
    val proxyPackages: Set<String> = emptySet(),
    val bypassPackages: Set<String> = emptySet()
) {
    fun pruneUnavailable(installedPackages: Set<String>): AndroidSplitTunnelSettings {
        if (installedPackages.isEmpty()) return this
        val nextProxy = proxyPackages.filterTo(LinkedHashSet()) { it in installedPackages }
        val nextBypass = bypassPackages.filterTo(LinkedHashSet()) { it in installedPackages }
        return if (nextProxy.size == proxyPackages.size && nextBypass.size == bypassPackages.size) {
            this
        } else {
            copy(proxyPackages = nextProxy, bypassPackages = nextBypass)
        }
    }
}

enum class AndroidSplitTunnelMode(val value: String) {
    AllApps("all_apps"),
    ProxySelected("proxy_selected"),
    BypassSelected("bypass_selected");

    companion object {
        fun fromValue(value: String?): AndroidSplitTunnelMode {
            return entries.firstOrNull { it.value == value } ?: AllApps
        }
    }
}

enum class AndroidSplitTunnelList {
    Proxy,
    Bypass
}

data class AndroidInstalledApp(
    val packageName: String,
    val label: String,
    /** True for apps with no launcher icon (system/background packages that still hold INTERNET). */
    val isSystem: Boolean = false
)
