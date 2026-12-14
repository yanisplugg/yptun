# YPtun for iOS — Architecture & Build Overview

> The iOS client is actively developed on the `feat/testflight-deploy` branch and distributed via **[Apple TestFlight](https://testflight.apple.com/join/XqRGaz8p)**.

---

## 1. Architecture
YPtun on iOS shares business logic and UI with Android/Desktop via **Kotlin Multiplatform (Compose Multiplatform `SharedUI`)**, paired with a native Swift/Apple runtime:

| Layer | Location / Artifact | Responsibility |
|---|---|---|
| **Shared UI & Models** | `YPtun/sharedUI/src/commonMain` & `iosMain` | Compose Multiplatform UI, location/subscription storage, routing profiles, `IosVpnManager`, `IosSharedStore` (App Group sync). |
| **Native iOS Host** | `YPtun/apple/Sources/iOSApp/` | SwiftUI/UIKit entry (`OlcboxIosApp.swift`), `SwiftCoreBridge.swift`, `SFSafariViewController` helper, Live Activities & Shortcuts. |
| **Network Extension** | `YPtun/apple/Sources/PacketTunnel/NativeTunnelRuntime.swift` | Native `NEPacketTunnelProvider` executing the tunnel plan, `NWPathMonitor` network-change handling, sleep/wake recovery, and IPC messages (`status`, `tcpping`, `xrayping`). |
| **Rust Core (FFI)** | `core/yptun-core`, `core/yptun-ffi/src/apple.rs` | Builds deterministic `AppleTunnelRuntimePlan` JSON from persisted settings/locations (`YPtunRustBridge`). |
| **Go Cores (XCFramework)** | `cores/coreapi/` → `Coreapi.xcframework` | Unified `gomobile`-bound runtime bundling Xray-core, sing-box, AmneziaWG, qWDTT, FreeTurn, Turnable, Mieru, and MasterDNS. |

---

## 2. iOS Jetsam (50 MiB) Memory Engineering
Apple enforces a strict **50 MiB** memory ceiling on `NEPacketTunnelProvider` extensions:
- **Extension-scoped Go memory limit:** `cores/coreapi/coreapi.go` detects `.appex` processes and sets a tight `GOMEMLIMIT` + low `GOGC` inside `PacketTunnelProvider`, while lifting the cap in the main `iOSApp` process (so batch free-server verification runs at full speed without Jetsam throttling).
- **Active memory trimming:** Periodic `FreeOSMemory()` trimmer keeps long-running XHTTP / VLESS sessions stable under sustained traffic.
- **Bounded auxiliary concurrency:** qWDTT workers (capped at 9, 64 KiB buffers), FreeTurn streams (`smux` 512 KiB / 128 KiB), and MasterDNS Smart Pool (`want = 4` resolvers) are bounded on iOS to stay safely below the 50 MiB ceiling.
- **Fast reload & network transitions:** `NWPathMonitor(prohibitedInterfaceTypes: [.other])` plus a 25 s wall-clock sleep-wake detector handle Wi-Fi ↔ LTE interface switches and deep-sleep resumes without stale sockets.
- **APNs & system traffic (allow-list networks):** Optional routing toggle sets `includeAllNetworks` and `excludeAPNs = false` (while keeping `excludeCellularServices = true`) on `NETunnelProviderProtocol` so Apple Push Notifications work in allow-list networks.

---

## 3. Supported Engines on iOS
- **Xray-core:** VLESS, Reality, XHTTP, VMess, Trojan, Shadowsocks (with `geosite:`/`geoip:` selector sanitization).
- **sing-box 1.14.4:** OpenVPN, Hysteria2, WireGuard, AmneziaWG (including 1.5/2.0 `.conf` import).
- **TURN / Relay engines:** qWDTT 1.5.1 (WireGuard & Raw SOCKS5 bridge, `VK Teams / VK Calls` provider selector, `Voice + video (unified)` RTP camouflage), FreeTurn 5.1.0 (VK Workspace guest mode), Turnable 0.9.0, plus optional local session auth via system `SFSafariViewController` or manual token/cookie input.
- **Other engines:** Mieru, TrustTunnel, MasterDNS (Smart Pool), olcRTC v0.17.0 (including DION and Kontur Talk).
- *(Note: Kernel/raw-socket DPI tools such as Zapret 2 are Android/Desktop-only due to iOS `NetworkExtension` sandbox restrictions.)*

---

## 4. CI / TestFlight Pipeline
Automated builds run on GitHub Actions macOS runners (`.github/workflows/ios.yml` → `.github/workflows/apple-release.yml`):
1. Cross-compile Rust `yptun-ffi` universal Apple archives (`core/scripts/build-apple.sh`).
2. Build Go `Coreapi.xcframework`, `SnolcCore.xcframework`, and `CsqttCore.xcframework` (`core/scripts/build-go-apple.sh`).
3. Pre-build Compose Multiplatform `SharedUI` framework via Gradle.
4. Generate Xcode project with XcodeGen (`YPtun/apple/project.yml`), archive, sign with Apple Distribution certificate, and upload `.ipa` to TestFlight.