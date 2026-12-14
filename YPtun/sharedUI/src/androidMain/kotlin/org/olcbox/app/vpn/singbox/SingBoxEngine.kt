package org.olcbox.app.vpn.singbox

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import libbox.BridgeOptions
import libbox.BridgeSession
import libbox.CommandServer
import libbox.CommandServerHandler
import libbox.ConnectionOwner
import libbox.InterfaceUpdateListener
import libbox.Libbox
import libbox.LocalDNSTransport
import libbox.NetworkInterface as LibboxNetworkInterface
import libbox.NeighborUpdateListener
import libbox.NetworkInterfaceIterator
import libbox.Notification
import libbox.OverrideOptions
import libbox.PlatformInterface
import libbox.PlatformUser
import libbox.ShellSession
import libbox.SetupOptions
import libbox.StringIterator
import libbox.SystemProxyStatus
import libbox.TunOptions
import libbox.WIFIState
import java.io.File
import java.net.NetworkInterface as JavaNetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wrapper around sing-box's gomobile `libbox` binding (pinned to v1.13.18).
 *
 * sing-box runs as a userspace proxy: the config exposes a SOCKS5 inbound (consumed by the
 * TUN bridge) and the proxy outbound. `route.auto_detect_interface = true`, so sing-box binds
 * and protects each outbound socket via [PlatformInterface.autoDetectInterfaceControl] →
 * [protect] (VpnService.protect), keeping its traffic off the TUN (no routing loop). The TUN
 * device itself stays owned by OlcboxVpnService (hev-socks5-tunnel), so [openTun] is never used.
 *
 * Since 1.13 libbox exposes the service through a [CommandServer] (`startOrReloadService` /
 * `closeService`) instead of the old `newService`/`BoxService`. We never call `server.start()`,
 * so no command socket / gRPC listener is opened — the CommandServer is used purely as the
 * service lifecycle holder. Core log lines arrive via [CommandServerHandler.writeDebugMessage]
 * (the old PlatformInterface.writeLog is gone).
 *
 * @param protect protects a socket fd from the VPN (VpnService.protect).
 * @param log forwards sing-box log lines into the app log.
 * @param underlyingNetwork returns the current upstream (non-VPN) network used to resolve the
 *        default interface for sing-box.
 */
class SingBoxEngine(
    private val context: Context,
    private val workDir: File,
    private val tempDir: File,
    private val protect: (Int) -> Boolean,
    private val log: (String) -> Unit,
    private val underlyingNetwork: () -> Network?,
) {
    private val running = AtomicBoolean(false)
    private var server: CommandServer? = null
    @Volatile
    private var defaultInterfaceListener: InterfaceUpdateListener? = null
    private val connectivity =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    val isRunning: Boolean get() = running.get()

    /**
     * Re-pushes the current upstream interface to sing-box when the underlying network or link
     * properties change (e.g. mobile <-> Wi-Fi handover), so sing-box updates its auto-detect
     * outbound socket binding immediately without deadlocking on the old interface.
     */
    fun notifyDefaultInterface() {
        val listener = defaultInterfaceListener ?: return
        pushDefaultInterface(listener)
    }

    @Synchronized
    fun start(configJson: String) {
        if (running.get()) stop()
        ensureSetup()
        val commandServer = Libbox.newCommandServer(CommandBridge(), PlatformBridge())
        try {
            commandServer.startOrReloadService(configJson, OverrideOptions())
        } catch (e: Exception) {
            runCatching { commandServer.close() }
            throw e
        }
        server = commandServer
        running.set(true)
        Log.i(TAG, "sing-box service started")
    }

    @Synchronized
    fun stop() {
        defaultInterfaceListener = null
        val commandServer = server ?: run { running.set(false); return }
        runCatching { commandServer.closeService() }
            .onFailure { Log.w(TAG, "sing-box service close failed", it) }
        runCatching { commandServer.close() }
            .onFailure { Log.w(TAG, "sing-box command server close failed", it) }
        server = null
        running.set(false)
        Log.i(TAG, "sing-box service stopped")
    }

    private fun ensureSetup() {
        if (setupDone) return
        synchronized(SingBoxEngine::class.java) {
            if (setupDone) return
            workDir.mkdirs()
            tempDir.mkdirs()
            val options = SetupOptions().apply {
                basePath = workDir.absolutePath
                workingPath = workDir.absolutePath
                tempPath = tempDir.absolutePath
                fixAndroidStack = true
            }
            Libbox.setup(options)
            setupDone = true
        }
    }

    /** Lifecycle callbacks from the daemon; we have no command clients, so most are no-ops. */
    private inner class CommandBridge : CommandServerHandler {

        override fun serviceStop() {
            // Stop is always initiated from the Kotlin side (OlcboxVpnService); nothing to do.
        }

        override fun serviceReload() {
            // Config reloads always come from the Kotlin side via startOrReloadService.
        }

        override fun getSystemProxyStatus(): SystemProxyStatus =
            SystemProxyStatus().apply {
                available = false
                enabled = false
            }

        override fun setSystemProxyEnabled(enabled: Boolean) {
            // System proxy management is not used; the TUN bridge owns routing.
        }

        override fun writeDebugMessage(message: String) {
            log("sb: ${message.trimEnd()}")
            Log.v("sing-box", message)
        }

        // sing-box 1.14 additions — both belong to its own desktop/SSH tooling, which this app
        // does not run.
        override fun connectSSHAgent(): Int =
            throw UnsupportedOperationException("no SSH agent on Android")

        override fun triggerNativeCrash() {
            throw UnsupportedOperationException("crash reporting is not wired up")
        }
    }

    private inner class PlatformBridge : PlatformInterface {

        override fun localDNSTransport(): LocalDNSTransport? = null

        override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

        override fun autoDetectInterfaceControl(fd: Int) {
            runCatching { protect(fd) }
        }

        override fun openTun(options: TunOptions): Int {
            throw UnsupportedOperationException("sing-box TUN is not used; hev-socks5-tunnel owns the TUN")
        }

        override fun findConnectionOwner(
            ipProtocol: Int,
            sourceAddress: String,
            sourcePort: Int,
            destinationAddress: String,
            destinationPort: Int,
        ): ConnectionOwner = throw UnsupportedOperationException("connection owner lookup not supported")

        override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
            defaultInterfaceListener = listener
            pushDefaultInterface(listener)
        }

        override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
            if (defaultInterfaceListener == listener) {
                defaultInterfaceListener = null
            }
        }

        override fun getInterfaces(): NetworkInterfaceIterator =
            InterfaceArrayIterator(enumerateInterfaces())

        override fun underNetworkExtension(): Boolean = false

        override fun underAppStore(): Boolean = false

        override fun includeAllNetworks(): Boolean = false

        override fun readWIFIState(): WIFIState? = null

        override fun clearDNSCache() {}

        override fun sendNotification(notification: Notification?) {}

        // --- sing-box 1.14 additions -------------------------------------------------------
        // 1.14 grew the platform interface for its own desktop client (SSH/SFTP shell, Tailscale,
        // L3 bridge, neighbour discovery) and dropped systemCertificates(). None of it applies to a
        // VpnService that only wants a SOCKS listener, so everything here declines: `false` where
        // sing-box asks whether to use a platform implementation (it then uses its own or skips the
        // feature), and a throw where it would only call after such a `false`.

        override fun cancelNotification(identifier: String?, typeID: Int) {}

        override fun registerMyInterface(name: String?) {}

        override fun usePlatformShell(): Boolean = false

        override fun checkPlatformShell() {
            throw UnsupportedOperationException("platform shell is not supported")
        }

        override fun openShellSession(
            user: PlatformUser?,
            command: String?,
            environ: StringIterator?,
            term: String?,
            rows: Int,
            cols: Int,
        ): ShellSession = throw UnsupportedOperationException("platform shell is not supported")

        override fun lookupUser(username: String?): PlatformUser =
            throw UnsupportedOperationException("platform shell is not supported")

        override fun lookupSFTPServer(): String =
            throw UnsupportedOperationException("no SFTP server on Android")

        override fun readSystemSSHHostKey(): String =
            throw UnsupportedOperationException("no system SSH host key on Android")

        override fun tailscaleHostname(): String = ""

        // Neighbour (ARP/NDP) discovery backs the 1.14 mDNS/neighbor resolver; we never enable it.
        override fun startNeighborMonitor(listener: NeighborUpdateListener?) {
            throw UnsupportedOperationException("neighbor monitor is not supported")
        }

        override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}

        // L3 bridge outbound: needs a raw interface, which a VpnService cannot hand out.
        override fun usePlatformBridge(): Boolean = false

        override fun createBridge(options: BridgeOptions?): BridgeSession =
            throw UnsupportedOperationException("bridge outbound is not supported")
    }

    /** Reports the current upstream interface so sing-box has a default to bind sockets to. */
    private fun pushDefaultInterface(listener: InterfaceUpdateListener) {
        val net = underlyingNetwork() ?: connectivity.activeNetwork
        val linkProps = net?.let { connectivity.getLinkProperties(it) }
        val name = linkProps?.interfaceName
        if (name == null) {
            log("sb: no default interface found")
            return
        }
        val index = runCatching { JavaNetworkInterface.getByName(name)?.index ?: 0 }.getOrDefault(0)
        val hasIpv4 = linkProps.linkAddresses.any { it.address is java.net.Inet4Address }
        val hasIpv6 = linkProps.linkAddresses.any { it.address is java.net.Inet6Address }
        log("sb: default interface $name (#$index, v4=$hasIpv4, v6=$hasIpv6)")
        runCatching { listener.updateDefaultInterface(name, index, hasIpv4, hasIpv6) }
            .onFailure { log("sb: updateDefaultInterface failed: ${it.message}") }
    }

    /** Enumerates usable network interfaces (excluding loopback, down, and the VPN tun). */
    private fun enumerateInterfaces(): List<LibboxNetworkInterface> {
        val result = mutableListOf<LibboxNetworkInterface>()
        val ifaces = runCatching { JavaNetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return result
        for (iface in ifaces) {
            val name = iface.name ?: continue
            if (name.startsWith("tun")) continue
            val isUp = runCatching { iface.isUp }.getOrDefault(false)
            if (!isUp) continue
            if (runCatching { iface.isLoopback }.getOrDefault(true)) continue

            var flags = 0
            flags = flags or FLAG_UP or FLAG_RUNNING
            if (runCatching { iface.isPointToPoint }.getOrDefault(false)) flags = flags or FLAG_POINTOPOINT
            if (runCatching { iface.supportsMulticast() }.getOrDefault(false)) flags = flags or FLAG_MULTICAST

            val ni = LibboxNetworkInterface().apply {
                setIndex(iface.index)
                setMTU(runCatching { iface.mtu }.getOrDefault(1500))
                setName(name)
                // Addresses left empty on purpose: sing-box parses them with MustParsePrefix and
                // only needs index/name for auto-detect binding. Empty avoids parse panics.
                setAddresses(StringArrayIterator(emptyList()))
                setFlags(flags)
                setType(INTERFACE_TYPE_OTHER)
                setDNSServer(StringArrayIterator(emptyList()))
                setMetered(false)
            }
            result.add(ni)
        }
        return result
    }

    private class StringArrayIterator(private val items: List<String>) : StringIterator {
        private var i = 0
        override fun len(): Int = items.size
        override fun hasNext(): Boolean = i < items.size
        override fun next(): String = items[i++]
    }

    private class InterfaceArrayIterator(
        private val items: List<LibboxNetworkInterface>
    ) : NetworkInterfaceIterator {
        private var i = 0
        override fun hasNext(): Boolean = i < items.size
        override fun next(): LibboxNetworkInterface = items[i++]
    }

    companion object {
        private const val TAG = "SingBoxEngine"

        // net.Flags bit values expected by sing-box.
        private const val FLAG_UP = 1
        private const val FLAG_POINTOPOINT = 8
        private const val FLAG_MULTICAST = 16
        private const val FLAG_RUNNING = 32
        private const val INTERFACE_TYPE_OTHER = 3

        @Volatile
        private var setupDone = false
    }
}
