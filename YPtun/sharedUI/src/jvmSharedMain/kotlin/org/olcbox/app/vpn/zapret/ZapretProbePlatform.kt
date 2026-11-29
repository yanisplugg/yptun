package org.olcbox.app.vpn.zapret

import org.olcbox.app.data.model.ZapretConfig
import java.net.DatagramSocket
import java.net.Socket

internal expect object ZapretProbePlatform {
    suspend fun <T> withProbeEnvironment(config: ZapretConfig, block: suspend (rootActive: Boolean) -> T): T
    fun protectTcp(socket: Socket)
    fun protectUdp(socket: DatagramSocket)
    fun needsAdminForRootProbe(config: ZapretConfig): Boolean
    fun requestAdminRelaunch(): Boolean
    fun log(message: String)
}
