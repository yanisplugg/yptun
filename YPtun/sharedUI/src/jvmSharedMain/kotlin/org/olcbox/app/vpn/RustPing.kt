package org.olcbox.app.vpn

/**
 * Thin KMP bridge from `jvmSharedMain` to the Rust `yptun-ffi` TCP & batch latency prober
 * (`yptun_ffi.kt` lives separately in `androidMain` and `jvmMain`).
 */
internal expect object RustPing {
    fun tcpPing(host: String, port: Int, timeoutMs: Int, attempts: Int): Long?
    fun tcpPingBatch(targets: List<Pair<String, Int>>, timeoutMs: Int, attempts: Int, maxParallelism: Int): List<Long?>
    fun isIpLiteral(host: String): Boolean
}
