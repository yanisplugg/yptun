package org.olcbox.app.vpn

import org.olcbox.app.core.TcpPingTarget
import org.olcbox.app.core.pingIsIpLiteral
import org.olcbox.app.core.pingTcp
import org.olcbox.app.core.pingTcpBatch

internal actual object RustPing {
    actual fun tcpPing(host: String, port: Int, timeoutMs: Int, attempts: Int): Long? =
        pingTcp(host, port.toUShort(), timeoutMs.toUInt(), attempts.toUInt())

    actual fun tcpPingBatch(
        targets: List<Pair<String, Int>>,
        timeoutMs: Int,
        attempts: Int,
        maxParallelism: Int,
    ): List<Long?> = pingTcpBatch(
        targets.map { (h, p) -> TcpPingTarget(h, p.toUShort()) },
        timeoutMs.toUInt(),
        attempts.toUInt(),
        maxParallelism.toUInt(),
    )

    actual fun isIpLiteral(host: String): Boolean = pingIsIpLiteral(host)
}
