package org.olcbox.app.vpn.zapret

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import java.io.FileDescriptor
import java.lang.reflect.Field
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

private interface Ws2_32 : StdCallLibrary {
    fun setsockopt(s: Pointer, level: Int, optname: Int, optval: Pointer, optlen: Int): Int

    companion object {
        val INSTANCE: Ws2_32? by lazy {
            runCatching { Native.load("ws2_32", Ws2_32::class.java) }.getOrNull()
        }
    }
}

private interface LibcSocket : Library {
    fun setsockopt(sockfd: Int, level: Int, optname: Int, optval: Pointer, optlen: Int): Int

    companion object {
        val INSTANCE: LibcSocket? by lazy {
            runCatching { Native.load("c", LibcSocket::class.java) }.getOrNull()
        }
    }
}

private fun findField(clazz: Class<*>, name: String): Field? {
    var cur: Class<*>? = clazz
    while (cur != null) {
        val f = runCatching { cur.getDeclaredField(name) }.getOrNull()
        if (f != null) {
            f.isAccessible = true
            return f
        }
        cur = cur.superclass
    }
    return null
}

private fun extractFileDescriptor(target: Any): FileDescriptor? = runCatching {
    var obj: Any? = if (target is DatagramSocket) {
        target.channel ?: target
    } else {
        target
    }
    val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    // Check direct fd / channel fields (`fd`, `fd1`, `dc`, `impl`) BEFORE `delegate` because subclasses
    // of DatagramSocket (like DatagramSocketAdaptor) inherit a `NO_DELEGATE` `delegate` field.
    repeat(6) {
        val cur = obj ?: return@repeat
        if (!seen.add(cur)) return@repeat
        val fd = (findField(cur.javaClass, "fd")?.get(cur) as? FileDescriptor)?.takeIf { it.valid() }
            ?: (findField(cur.javaClass, "fd1")?.get(cur) as? FileDescriptor)?.takeIf { it.valid() }
        if (fd != null) return fd
        val next = listOf("dc", "chan", "ch", "impl", "delegate")
            .firstNotNullOfOrNull { name ->
                findField(cur.javaClass, name)?.get(cur)?.takeIf { it !== cur && !seen.contains(it) }
            }
            ?: return@repeat
        obj = next
    }
    obj?.let { cur ->
        (findField(cur.javaClass, "fd")?.get(cur) as? FileDescriptor)?.takeIf { it.valid() }
            ?: (findField(cur.javaClass, "fd1")?.get(cur) as? FileDescriptor)?.takeIf { it.valid() }
    }
}.getOrNull()

private fun setWindowsSocketIntOption(fd: FileDescriptor, level: Int, opt: Int, intBytesNetworkOrder: ByteArray): Boolean {
    val handle = (findField(FileDescriptor::class.java, "handle")?.get(fd) as? Number)?.toLong() ?: -1L
    val sockFd = if (handle != -1L && handle != 0L) {
        handle
    } else {
        val rawFd = (findField(FileDescriptor::class.java, "fd")?.get(fd) as? Number)?.toInt() ?: -1
        if (rawFd >= 0) rawFd.toLong() and 0xFFFF_FFFFL else -1L
    }
    if (sockFd == -1L || sockFd == 0L) return false
    val lib = Ws2_32.INSTANCE ?: return false
    val optBuf = Memory(4).apply { write(0, intBytesNetworkOrder, 0, 4) }
    return lib.setsockopt(Pointer.createConstant(sockFd), level, opt, optBuf, 4) == 0
}

/**
 * Sets `IP_TTL` / `IPV6_UNICAST_HOPS` on a connected JVM [Socket] for Disorder DPI bypass.
 *
 * Requires `--add-opens=java.base/java.io=ALL-UNNAMED`,
 * `--add-opens=java.base/java.net=ALL-UNNAMED`, and
 * `--add-opens=java.base/sun.nio.ch=ALL-UNNAMED` on JDK 17+ (configured in desktopApp/test
 * jvmArgs); returns false gracefully if unavailable or unsupported.
 */
internal actual fun setZapretSocketTtl(socket: Socket, ttl: Int): Boolean = runCatching {
    val boundedTtl = ttl.coerceIn(1, 255)
    val fd = extractFileDescriptor(socket) ?: return false
    if (!fd.valid()) return false
    val isIpv6 = socket.inetAddress is Inet6Address
    val optBuf = Memory(4).apply { setInt(0, boundedTtl) }

    when {
        Platform.isWindows() -> {
            // OpenJDK on Windows stores WinSock SOCKET handles in FileDescriptor.fd (handle == -1).
            val handle = (findField(FileDescriptor::class.java, "handle")?.get(fd) as? Number)?.toLong() ?: -1L
            val sockFd = if (handle != -1L && handle != 0L) {
                handle
            } else {
                val rawFd = (findField(FileDescriptor::class.java, "fd")?.get(fd) as? Number)?.toInt() ?: -1
                if (rawFd >= 0) rawFd.toLong() and 0xFFFF_FFFFL else -1L
            }
            if (sockFd == -1L || sockFd == 0L) return false
            val lib = Ws2_32.INSTANCE ?: return false
            val level = if (isIpv6) 41 else 0 // IPPROTO_IPV6 : IPPROTO_IP
            val opt = 4 // WinSock IP_TTL == 4, IPV6_UNICAST_HOPS == 4
            lib.setsockopt(Pointer.createConstant(sockFd), level, opt, optBuf, 4) == 0
        }
        Platform.isLinux() -> {
            val rawFd = (findField(FileDescriptor::class.java, "fd")?.get(fd) as? Number)?.toInt() ?: -1
            if (rawFd < 0) return false
            val lib = LibcSocket.INSTANCE ?: return false
            val level = if (isIpv6) 41 else 0 // IPPROTO_IPV6 : IPPROTO_IP
            val opt = if (isIpv6) 16 else 2 // Linux IPV6_UNICAST_HOPS : IP_TTL
            lib.setsockopt(rawFd, level, opt, optBuf, 4) == 0
        }
        Platform.isMac() -> {
            val rawFd = (findField(FileDescriptor::class.java, "fd")?.get(fd) as? Number)?.toInt() ?: -1
            if (rawFd < 0) return false
            val lib = LibcSocket.INSTANCE ?: return false
            val level = if (isIpv6) 41 else 0
            val opt = 4 // Darwin IP_TTL == 4, IPV6_UNICAST_HOPS == 4
            lib.setsockopt(rawFd, level, opt, optBuf, 4) == 0
        }
        else -> false
    }
}.getOrDefault(false)

internal actual fun bindZapretSocketToInterface(socket: Socket, interfaceIndex: Int, ipv6: Boolean): Boolean =
    bindAnySocketToInterface(socket, interfaceIndex, ipv6)

internal actual fun bindZapretDatagramToInterface(socket: DatagramSocket, interfaceIndex: Int, ipv6: Boolean): Boolean =
    bindAnySocketToInterface(socket, interfaceIndex, ipv6)

private fun bindAnySocketToInterface(target: Any, interfaceIndex: Int, ipv6: Boolean): Boolean {
    if (interfaceIndex <= 0) return false
    return runCatching {
        val fd = extractFileDescriptor(target) ?: return false
        if (!fd.valid()) return false
        when {
            Platform.isWindows() -> {
                val v4Ok = if (!ipv6) {
                    // WinSock IP_UNICAST_IF expects interface index in network byte order (big-endian).
                    val netOrder = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(interfaceIndex).array()
                    setWindowsSocketIntOption(fd, 0 /* IPPROTO_IP */, 31 /* IP_UNICAST_IF */, netOrder)
                } else {
                    false
                }
                val v6Ok = if (ipv6 || !v4Ok) {
                    // Dual-stack AF_INET6 sockets (e.g. JDK 21 DatagramSocket()) reject IPPROTO_IP/IP_UNICAST_IF
                    // and accept IPPROTO_IPV6/IPV6_UNICAST_IF (host byte order) instead.
                    val hostOrder = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(interfaceIndex).array()
                    setWindowsSocketIntOption(fd, 41 /* IPPROTO_IPV6 */, 31 /* IPV6_UNICAST_IF */, hostOrder)
                } else {
                    false
                }
                v4Ok || v6Ok
            }
            Platform.isLinux() -> {
                val rawFd = (findField(FileDescriptor::class.java, "fd")?.get(fd) as? Number)?.toInt() ?: -1
                if (rawFd < 0) return false
                val nicName = NetworkInterface.getByIndex(interfaceIndex)?.name?.takeIf { it.isNotBlank() } ?: return false
                val bytes = (nicName + "\u0000").toByteArray(Charsets.US_ASCII)
                val mem = Memory(bytes.size.toLong()).apply { write(0, bytes, 0, bytes.size) }
                val lib = LibcSocket.INSTANCE ?: return false
                lib.setsockopt(rawFd, 1 /* SOL_SOCKET */, 25 /* SO_BINDTODEVICE */, mem, bytes.size) == 0
            }
            else -> false
        }
    }.getOrDefault(false)
}
