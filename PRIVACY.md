# Privacy Policy for YPtun

**Last Updated:** December 8, 2026

YPtun ("the Application") is an open-source, client-side multi-protocol network utility distributed under GNU GPL-3.0. All source code is publicly auditable in this repository.

---

### 1. Zero Telemetry and Zero Traffic Logging
- **No Account Required:** YPtun does not require user registration, email addresses, phone numbers, or personal profiles.
- **No Traffic Logging:** YPtun does not inspect, collect, or transmit your browsing history, DNS queries, destination hosts, or tunnel payloads to the developers.
- **No Analytics or Advertising SDKs:** The application includes zero third-party analytics, crash-reporting trackers, or advertising frameworks (no Firebase, Google Analytics, Adjust, etc.).

### 2. Local Storage by Platform
All server profiles, subscriptions, routing profiles, and application preferences are stored strictly locally on your device:
- **Android:** Stored inside the application's private sandbox (`DataStore` / app-private storage).
- **Windows & Linux:** Stored in the local user application data directory.
- **iOS / macOS:** Stored inside the application sandbox and shared locally via Apple's **App Group** container solely so the main UI process (`iOSApp`) can pass the active tunnel configuration and read logs/status from the `NEPacketTunnelProvider` extension (`PacketTunnel`).

### 3. Network Requests Initiated by the App
Because YPtun is a network client, it makes network connections only when triggered by your configuration or actions:
- **Tunnel Traffic:** Routed directly to the proxy/VPN servers and endpoints you configure. The developers do not operate intermediate logging relays.
- **Subscriptions:** When you add a subscription URL, YPtun fetches that URL directly (or via the active tunnel when connected). In **Settings → Privacy**, you can control the subscription `User-Agent` and whether optional device/HWID headers (`sendDeviceInfoToSubscriptions`) are included.
- **Update Checks & Geo Assets:** Update checks query GitHub Releases without sending your HWID. GeoIP/GeoSite rule files are downloaded from public open-source repositories only when enabled/requested.
- **Optional Local Session Credentials:** If you optionally provide local session cookies or tokens (e.g., for Telemost or TURN relay authentication), they are saved exclusively on your device and used only when connecting to the corresponding transport you selected.

### 4. Apple App Store Privacy Summary
In accordance with Apple App Store Privacy Nutrition Labels:
- **Data Linked to You:** None.
- **Data Not Linked to You:** None.
- **Data Used to Track You:** None.

### 5. Contact
For privacy questions or security reports, please open an issue in this repository or review `SECURITY.md`:
- GitHub: https://github.com/yanisplugg/yptun/issues