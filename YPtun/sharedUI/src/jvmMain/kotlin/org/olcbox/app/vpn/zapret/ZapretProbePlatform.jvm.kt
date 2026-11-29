package org.olcbox.app.vpn.zapret

import org.olcbox.app.data.model.ZapretConfig
import org.olcbox.app.desktop.DesktopElevation
import org.olcbox.app.desktop.DesktopFileLog
import org.olcbox.app.vpn.desktop.DesktopZapretRoot
import org.olcbox.app.vpn.desktop.PhysicalInterface
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.Socket

internal actual object ZapretProbePlatform {
    @Volatile
    private var cachedPhysIndex: Int = 0

    actual suspend fun <T> withProbeEnvironment(
        config: ZapretConfig,
        block: suspend (rootActive: Boolean) -> T,
    ): T {
        cachedPhysIndex = PhysicalInterface.index()
        var tempRoot: DesktopZapretRoot? = null
        val rootActive = if (config.rootMode) {
            if (DesktopZapretRoot.isAnyRunning()) {
                true
            } else {
                DesktopZapretRoot(::log).also { tempRoot = it }.start(config)
            }
        } else {
            false
        }
        return try {
            block(rootActive)
        } finally {
            tempRoot?.stop()
        }
    }

    actual fun protectTcp(socket: Socket) {
        val idx = cachedPhysIndex.takeIf { it > 0 } ?: PhysicalInterface.index()
        if (idx > 0) {
            bindZapretSocketToInterface(socket, idx, socket.localAddress is Inet6Address)
        }
    }

    actual fun protectUdp(socket: DatagramSocket) {
        val idx = cachedPhysIndex.takeIf { it > 0 } ?: PhysicalInterface.index()
        if (idx > 0) {
            bindZapretDatagramToInterface(socket, idx, socket.localAddress is Inet6Address)
        }
    }

    actual fun needsAdminForRootProbe(config: ZapretConfig): Boolean =
        config.rootMode && DesktopElevation.needsAdministratorForZapret()

    actual fun requestAdminRelaunch(): Boolean {
        if (!DesktopElevation.isPackagedWindows()) return false
        if (!DesktopElevation.relaunchElevatedNow(autoConnect = false)) return false
        DesktopElevation.onRelaunchExit?.invoke()
        return true
    }

    actual fun log(message: String) {
        DesktopFileLog.append(message)
    }
}
