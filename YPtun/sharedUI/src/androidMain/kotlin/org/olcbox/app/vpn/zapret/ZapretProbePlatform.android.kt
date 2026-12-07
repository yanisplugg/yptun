package org.olcbox.app.vpn.zapret

import org.olcbox.app.data.model.ZapretConfig
import java.net.DatagramSocket
import java.net.Socket

internal actual object ZapretProbePlatform {
    actual suspend fun <T> withProbeEnvironment(
        config: ZapretConfig,
        block: suspend (rootActive: Boolean) -> T,
    ): T = block(config.rootMode)

    actual fun protectTcp(socket: Socket) {}

    actual fun protectUdp(socket: DatagramSocket) {}

    actual fun needsAdminForRootProbe(config: ZapretConfig): Boolean = false

    actual fun requestAdminRelaunch(): Boolean = false

    actual fun log(message: String) {
        println("ZapretProbe: $message")
    }
}
