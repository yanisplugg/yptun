package org.olcbox.app.vpn.desktop

import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Tlhelp32
import com.sun.jna.platform.win32.WinNT
import org.olcbox.app.desktop.DesktopOs
import org.olcbox.app.desktop.DesktopPaths
import java.util.Locale

/**
 * Finds other VPN clients running on this machine.
 *
 * Two of them cannot share the machine: whoever raised a TUN adapter first owns the default route,
 * and a second client either fails to create its own adapter or comes up and carries nothing. In
 * proxy mode the same fight happens over the system proxy setting. Either way the user sees "YPtun
 * doesn't connect" with nothing wrong in YPtun — so name the culprit and offer to close it instead
 * of leaving them to guess.
 *
 * Detection is by process name only (no elevation needed to enumerate). Our OWN helper processes
 * (olcrtc, tun2socks, …) are descendants of this process and are excluded, so we never accuse
 * ourselves.
 */
internal object ConflictingVpnDetector {

    data class RunningVpnApp(val displayName: String, val processes: List<ProcessHandle>) {
        val pids: List<Long> get() = processes.map { it.pid() }
    }

    /** exe name (lowercase) → product shown to the user. */
    private val KNOWN: Map<String, String> = buildMap {
        fun add(product: String, vararg exe: String) = exe.forEach { put(it.lowercase(Locale.ROOT), product) }

        add("AmneziaVPN", "amneziavpn.exe", "amneziavpn-service.exe", "amneziavpn-gui.exe")
        add("Hiddify", "hiddify.exe", "hiddifycli.exe", "hiddifynext.exe")
        add("v2rayN", "v2rayn.exe", "v2rayn-core.exe")
        add("Nekoray", "nekoray.exe", "nekobox.exe", "nekobox_core.exe", "nekoray_core.exe")
        add("Clash", "clash-verge.exe", "clash-win64.exe", "clash for windows.exe", "clash.exe", "clash-meta.exe")
        add("Mihomo", "verge-mihomo.exe", "mihomo.exe")
        add("sing-box", "sing-box.exe")
        add("Xray", "xray.exe", "v2ray.exe", "wv2ray.exe")
        add("Happ", "happ.exe")
        add("Outline", "outline.exe", "outline-client.exe")
        add("ProtonVPN", "protonvpn.exe", "protonvpnservice.exe", "protonvpn.client.exe")
        add("NordVPN", "nordvpn.exe", "nordvpn-service.exe")
        add("ExpressVPN", "expressvpn.exe", "expressvpnd.exe")
        add("Surfshark", "surfshark.exe", "surfsharkservice.exe")
        add("Windscribe", "windscribe.exe", "windscribeservice.exe")
        add("WireGuard", "wireguard.exe", "wgnt.exe")
        add("OpenVPN", "openvpn.exe", "openvpn-gui.exe", "openvpnserv.exe", "openvpnconnect.exe")
        add("Cloudflare WARP", "cloudflare warp.exe", "warp-svc.exe", "warp-cli.exe")
        add("Tailscale", "tailscale-ipn.exe", "tailscaled.exe")
        add("ZeroTier", "zerotier one.exe", "zerotier_desktop_ui.exe")
        add("Psiphon", "psiphon3.exe", "psiphon-tunnel-core.exe")
        add("Netch", "netch.exe")
        add("Shadowsocks", "shadowsocks.exe", "ss-local.exe")
        add("Radmin VPN", "radminvpn.exe")
        add("Hola VPN", "hola.exe", "hola_svc.exe")
        add("Lantern", "lantern.exe")
        // Deliberately NOT here: tor.exe. Tor Browser is common, takes no adapter and conflicts with
        // nothing — flagging it would train the user to dismiss this prompt.
    }

    /**
     * Every other VPN client currently running, grouped by product. Empty when the machine is clear
     * (the normal case) — the whole scan is one pass over the process table.
     */
    fun detect(): List<RunningVpnApp> {
        val ours = ourOwnPids()
        val found = LinkedHashMap<String, MutableList<ProcessHandle>>()
        runningExecutables().forEach { (pid, exe) ->
            if (pid in ours) return@forEach
            // Linux/macOS binaries carry no ".exe": the same table covers them (happ, v2rayn, nekoray…).
            val product = KNOWN[exe] ?: KNOWN["$exe.exe"] ?: return@forEach
            val handle = ProcessHandle.of(pid).orElse(null) ?: return@forEach
            found.getOrPut(product) { mutableListOf() }.add(handle)
        }
        return found.map { (product, handles) -> RunningVpnApp(product, handles) }
    }

    /**
     * pid → lowercase exe name for everything on the machine.
     *
     * `tasklist` rather than `ProcessHandle.info().command()`: the JDK has to OPEN a process to read
     * its command line, which an unelevated YPtun cannot do for anything running as SYSTEM — and a
     * VPN client's *service* is exactly what runs as SYSTEM. tasklist reads the image names from the
     * kernel and lists them all. ProcessHandle stays the fallback (and is what terminates).
     */
    private fun runningExecutables(): List<Pair<Long, String>> {
        if (DesktopPaths.os == DesktopOs.Windows) {
            val fromSnapshot = runCatching { enumerateWindowsProcessesWin32() }.getOrDefault(emptyList())
            if (fromSnapshot.isNotEmpty()) return fromSnapshot
        }
        // Windows fallback (e.g. WSL interop or if snapshot returns empty).
        val fromTasklist = if (DesktopPaths.os != DesktopOs.Windows) emptyList() else runCatching {
            val process = ProcessBuilder("tasklist.exe", "/FO", "CSV", "/NH")
                .redirectErrorStream(true)
                .start()
            val rows = process.inputStream.bufferedReader().use { it.readLines() }
            process.waitFor()
            rows.mapNotNull { row ->
                // "image name","pid","session","session#","mem usage"
                val fields = row.split("\",\"")
                if (fields.size < 2) return@mapNotNull null
                val name = fields[0].removePrefix("\"").trim().lowercase(Locale.ROOT)
                val pid = fields[1].trim().toLongOrNull() ?: return@mapNotNull null
                pid to name
            }
        }.getOrDefault(emptyList())
        if (fromTasklist.isNotEmpty()) return fromTasklist

        return runCatching {
            ProcessHandle.allProcesses().toList().mapNotNull { handle ->
                val command = handle.info().command().orElse(null) ?: return@mapNotNull null
                handle.pid() to command.substringAfterLast('\\').substringAfterLast('/')
                    .lowercase(Locale.ROOT)
            }
        }.getOrDefault(emptyList())
    }

    /** Enumerates every process image name via kernel32 CreateToolhelp32Snapshot (~1 ms, no subprocess). */
    private fun enumerateWindowsProcessesWin32(): List<Pair<Long, String>> {
        val snap = Kernel32.INSTANCE.CreateToolhelp32Snapshot(Tlhelp32.TH32CS_SNAPPROCESS, com.sun.jna.platform.win32.WinDef.DWORD(0))
        if (snap == WinNT.INVALID_HANDLE_VALUE) return emptyList()
        return try {
            val out = ArrayList<Pair<Long, String>>(128)
            val entry = Tlhelp32.PROCESSENTRY32.ByReference()
            var ok = Kernel32.INSTANCE.Process32First(snap, entry)
            while (ok) {
                val exe = Native.toString(entry.szExeFile).trim().lowercase(Locale.ROOT)
                val pid = entry.th32ProcessID.toLong()
                if (exe.isNotEmpty() && pid > 0) {
                    out.add(pid to exe)
                }
                ok = Kernel32.INSTANCE.Process32Next(snap, entry)
            }
            out
        } finally {
            Kernel32.INSTANCE.CloseHandle(snap)
        }
    }

    /**
     * Asks each process to quit, then kills what is left. Returns the products that are genuinely
     * gone; anything still alive (a Windows *service* running as SYSTEM, which an unelevated YPtun
     * may not touch) is reported back so the user can be told the truth instead of "done".
     */
    fun terminate(apps: List<RunningVpnApp>): Pair<List<String>, List<String>> {
        val closed = mutableListOf<String>()
        val survived = mutableListOf<String>()
        apps.forEach { app ->
            app.processes.forEach { runCatching { it.destroy() } }
            // Give a GUI client a moment to exit on its own before pulling the plug.
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline && app.processes.any { it.isAlive }) {
                Thread.sleep(150)
            }
            app.processes.filter { it.isAlive }.forEach { runCatching { it.destroyForcibly() } }
            Thread.sleep(300)
            if (app.processes.any { it.isAlive }) survived += app.displayName else closed += app.displayName
        }
        return closed to survived
    }

    /** This process and everything it started (olcrtc, tun2socks, …) — never our own conflict. */
    private fun ourOwnPids(): Set<Long> {
        val self = ProcessHandle.current()
        return buildSet {
            add(self.pid())
            runCatching { self.descendants().forEach { add(it.pid()) } }
        }
    }
}
