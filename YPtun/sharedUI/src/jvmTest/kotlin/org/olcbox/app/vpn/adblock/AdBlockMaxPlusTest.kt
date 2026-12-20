package org.olcbox.app.vpn.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.olcbox.app.data.model.AdBlockLevel
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.RoutingRules
import org.olcbox.app.vpn.singbox.SingBoxConfig
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

class AdBlockMaxPlusTest {

    @Test
    fun caStoreGeneratesRootCaAndLeafSslContext() {
        val dir = Files.createTempDirectory("yptun-ca-test").toFile()
        try {
            val store = AdBlockCaStore(dir)
            val ca = store.ensureCa()
            assertTrue("Root CA must have CA basicConstraints", ca.certificate.basicConstraints >= 0)
            assertTrue(store.caPemFile().exists())
            assertTrue(store.caDerFile().exists())
            val ctx = store.sslContextForHost("youtube.com")
            assertNotNull(ctx.socketFactory)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun mitmProxyStartsAndStopsCleanly() {
        val dir = Files.createTempDirectory("yptun-mitm-test").toFile()
        try {
            val store = AdBlockCaStore(dir)
            val proxy = AdMitmProxy(upstreamSocksPort = 10808, caStore = store)
            val port = proxy.start()
            assertTrue("Expected bound ephemeral port", port > 0)
            proxy.stop()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun singBoxConfigIncludesDnsRejectForMaxPlus() {
        val config = SingBoxConfig.build(
            profile = ProxyProfile(
                server = "1.2.3.4",
                serverPort = 443,
                uuid = "00000000-0000-0000-0000-000000000000",
            ),
            listenPort = 10808,
            routing = RoutingRules(
                blockAds = true,
                adBlockLevel = AdBlockLevel.MaxPlus,
            ),
        )
        assertTrue(config.contains("geosite-ads"))
        assertTrue(config.contains("adblock-ubo-full"))
        assertTrue(config.contains("\"action\":\"reject\"") || config.contains("\"action\": \"reject\""))
    }

    @Test
    fun mitmProxyEndToEndFiltersAdsAndInjectsCosmeticCss() {
        val dir = Files.createTempDirectory("yptun-e2e-test").toFile()
        val logs = mutableListOf<String>()
        val store = AdBlockCaStore(dir)
        val serverCtx = store.sslContextForHost("example.com")

        // 1. Dummy HTTPS origin server
        val originServer = serverCtx.serverSocketFactory.createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val originPort = originServer.localPort
        val originThread = thread(isDaemon = true) {
            while (!originServer.isClosed) {
                val s = runCatching { originServer.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use { sock ->
                        val inp = sock.getInputStream()
                        val out = sock.getOutputStream()
                        val buf = ByteArray(4096)
                        val n = inp.read(buf)
                        if (n > 0) {
                            val body = "<html><head><title>OK</title></head><body>Hi</body></html>"
                            val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                            out.write(resp.toByteArray(StandardCharsets.UTF_8))
                            out.flush()
                        }
                    }
                }
            }
        }

        // 2. Dummy upstream SOCKS5 server forwarding everything to originPort
        val socksServer = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val socksPort = socksServer.localPort
        val socksThread = thread(isDaemon = true) {
            while (!socksServer.isClosed) {
                val c = runCatching { socksServer.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        val cIn = c.getInputStream()
                        val cOut = c.getOutputStream()
                        cIn.read(); val nm = cIn.read(); val m = ByteArray(nm); readFully(cIn, m)
                        cOut.write(byteArrayOf(0x05, 0x00)); cOut.flush()
                        val head = ByteArray(4); readFully(cIn, head)
                        when (head[3].toInt() and 0xFF) {
                            1 -> readFully(cIn, ByteArray(4))
                            3 -> { val l = cIn.read(); readFully(cIn, ByteArray(l)) }
                            4 -> readFully(cIn, ByteArray(16))
                        }
                        readFully(cIn, ByteArray(2))
                        val up = Socket("127.0.0.1", originPort)
                        cOut.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0)); cOut.flush()
                        val t = thread(isDaemon = true) { runCatching { cIn.copyTo(up.getOutputStream()) }; runCatching { up.close() } }
                        runCatching { up.getInputStream().copyTo(cOut) }
                        runCatching { c.close() }
                        t.join(1000)
                    }
                }
            }
        }

        val caTrustKs = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("ca", store.ensureCa().certificate)
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(caTrustKs)
        }
        val clientCtx = SSLContext.getInstance("TLS").apply {
            init(null, tmf.trustManagers, null)
        }

        val proxy = AdMitmProxy(
            upstreamSocksPort = socksPort,
            caStore = store,
            upstreamSslFactory = clientCtx.socketFactory,
            log = { logs.add(it) },
        )
        try {
            val mitmPort = proxy.start()

            // Test HTTPS 443 MITM (SOCKS5 CONNECT example.com:443 -> TLS -> HTML cosmetic injection)
            Socket("127.0.0.1", mitmPort).use { raw ->
                val out = raw.getOutputStream(); val inp = raw.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00)); out.flush()
                readFully(inp, ByteArray(2))
                val host = "example.com".toByteArray()
                val req = ByteArrayOutputStream().apply {
                    write(byteArrayOf(0x05, 0x01, 0x00, 0x03, host.size.toByte()))
                    write(host)
                    write(byteArrayOf(0x01, 0xBB.toByte())) // 443
                }.toByteArray()
                out.write(req); out.flush()
                readFully(inp, ByteArray(10))

                val tls = clientCtx.socketFactory.createSocket(raw, "example.com", 443, true) as SSLSocket
                tls.startHandshake()
                tls.outputStream.write("GET / HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n".toByteArray())
                tls.outputStream.flush()
                val resp = String(tls.inputStream.readBytes(), StandardCharsets.UTF_8)
                assertTrue("HTTPS MITM response should contain injected CSS: $resp | logs=$logs", resp.contains("yptun-adblock-cosmetic"))
            }

            // Test HTTPS 443 URL ad-blocking (204 No Content)
            Socket("127.0.0.1", mitmPort).use { raw ->
                val out = raw.getOutputStream(); val inp = raw.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00)); out.flush()
                readFully(inp, ByteArray(2))
                val host = "example.com".toByteArray()
                val req = ByteArrayOutputStream().apply {
                    write(byteArrayOf(0x05, 0x01, 0x00, 0x03, host.size.toByte()))
                    write(host)
                    write(byteArrayOf(0x01, 0xBB.toByte()))
                }.toByteArray()
                out.write(req); out.flush()
                readFully(inp, ByteArray(10))

                val tls = clientCtx.socketFactory.createSocket(raw, "example.com", 443, true) as SSLSocket
                tls.startHandshake()
                tls.outputStream.write("GET /pagead/js/adsbygoogle.js HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n".toByteArray())
                tls.outputStream.flush()
                val resp = String(tls.inputStream.readBytes(), StandardCharsets.UTF_8)
                assertTrue("Ad URL should return 204: $resp", resp.contains("204 No Content"))
            }
            val httpOrigin = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
            val httpOriginPort = httpOrigin.localPort
            thread(isDaemon = true) {
                while (!httpOrigin.isClosed) {
                    val s = runCatching { httpOrigin.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) {
                        s.use { sock ->
                            val buf = ByteArray(4096)
                            if (sock.getInputStream().read(buf) > 0) {
                                val body = "<html><head></head><body>Hello</body></html>"
                                val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                                sock.getOutputStream().write(resp.toByteArray())
                                sock.getOutputStream().flush()
                            }
                        }
                    }
                }
            }
            // Point a second dummy SOCKS5 to httpOriginPort for port 80 test
            val socks80 = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
            thread(isDaemon = true) {
                while (!socks80.isClosed) {
                    val c = runCatching { socks80.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) {
                        runCatching {
                            val cIn = c.getInputStream(); val cOut = c.getOutputStream()
                            cIn.read(); val nm = cIn.read(); readFully(cIn, ByteArray(nm))
                            cOut.write(byteArrayOf(0x05, 0x00)); cOut.flush()
                            val head = ByteArray(4); readFully(cIn, head)
                            when (head[3].toInt() and 0xFF) {
                                1 -> readFully(cIn, ByteArray(4))
                                3 -> { val l = cIn.read(); readFully(cIn, ByteArray(l)) }
                                4 -> readFully(cIn, ByteArray(16))
                            }
                            readFully(cIn, ByteArray(2))
                            val up = Socket("127.0.0.1", httpOriginPort)
                            cOut.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0)); cOut.flush()
                            thread(isDaemon = true) { runCatching { cIn.copyTo(up.getOutputStream()) }; runCatching { up.close() } }
                            runCatching { up.getInputStream().copyTo(cOut) }
                            runCatching { c.close() }
                        }
                    }
                }
            }
            val proxy80 = AdMitmProxy(upstreamSocksPort = socks80.localPort, caStore = store, log = { logs.add(it) })
            val p80 = proxy80.start()
            Socket("127.0.0.1", p80).use { sock ->
                val out = sock.getOutputStream(); val inp = sock.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00)); out.flush()
                readFully(inp, ByteArray(2))
                val host = "example.com".toByteArray()
                val req = ByteArrayOutputStream().apply {
                    write(byteArrayOf(0x05, 0x01, 0x00, 0x03, host.size.toByte()))
                    write(host)
                    write(byteArrayOf(0x00, 80))
                }.toByteArray()
                out.write(req); out.flush()
                val rep = ByteArray(10); readFully(inp, rep)
                assertEquals(0, rep[1].toInt())
                out.write("GET / HTTP/1.1\r\nHost: example.com\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                val response = String(inp.readBytes(), StandardCharsets.UTF_8)
                assertTrue("Cosmetic CSS should be injected: $response", response.contains("yptun-adblock-cosmetic"))
            }
            proxy80.stop()
            socks80.close()
            httpOrigin.close()
            originServer.close()
            socksServer.close()
        } finally {
            proxy.stop()
            dir.deleteRecursively()
        }
    }

    private fun readFully(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n <= 0) throw EOFException()
            off += n
        }
    }
}
