package org.olcbox.app.vpn

/**
 * Versions of the cores that run as subprocesses / prebuilt blobs and so can't report their own
 * version at runtime (unlike libbox/xraybridge/awg). Bump together with a re-vendor.
 */
object CoreVersions {
    /** openflux/YPTUN.md — upstream tag + vendored commit. */
    const val OPENFLUX = "0.17.1 (f492a1a)"
    /** snolc/Cargo.toml. */
    const val SNOLC = "0.0.4"
    /** csqtt/rust-client/Cargo.toml + the upstream commit it was vendored at (csqtt/UPSTREAM.txt). */
    const val CSQTT = "2.5.0 (fd936ef)"
    /** Android: trusttunnel/prebuilt/trusttunnel-client-android-arm64. */
    const val TRUSTTUNNEL_ANDROID = "1.3.0"
    /** Desktop: `trustTunnelVersion` in desktopApp/build.gradle.kts. */
    const val TRUSTTUNNEL_DESKTOP = "1.3.0"
    /** mieru/UPSTREAM_COMMIT; upstream release containing this revision. */
    const val MIERU = "3.41.0 (adc9a97)"
    /** free-turn-proxy/UPSTREAM.txt — https://github.com/hackdiaz-dev/free-turn-proxy */
    const val FREETURN = "5.1.0"
    /** turnable (https://github.com/theairblow/turnable — v0.10.10, commit 374710f). */
    const val TURNABLE = "v0.10.10 (374710f)"
    /** In-process DPI bypass + Root NFQUEUE/WinDivert engine aligned with bol-van/zapret2. */
    const val ZAPRET = "2.0 (zapret2 1.0.8)"
}
