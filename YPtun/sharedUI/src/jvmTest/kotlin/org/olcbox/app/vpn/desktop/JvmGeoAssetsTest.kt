package org.olcbox.app.vpn.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JvmGeoAssetsTest {
    @Test
    fun downloadsWithRedirectAndPreservesExistingOnFailure() = runBlocking {
        val payload = ByteArray(64 * 1024) { 0x41 }
        var sawUserAgent = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/redir") { ex ->
            ex.responseHeaders.add("Location", "/data")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/data") { ex ->
            sawUserAgent = ex.requestHeaders.getFirst("User-Agent") == "olcbox-vpn"
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.createContext("/fail") { ex ->
            ex.sendResponseHeaders(500, -1)
            ex.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val ok = JvmGeoAssets.download("$base/redir", "$base/data")
            assertTrue(ok.success, "expected download success, got ${ok.error}")
            assertTrue(sawUserAgent, "expected olcbox-vpn User-Agent")
            assertEquals(payload.size.toLong() * 2, ok.bytes)

            val dir = JvmGeoAssets.assetDir()
            val ipLenBefore = File(dir, "geoip.dat").length()
            assertTrue(ipLenBefore >= payload.size)

            val bad = JvmGeoAssets.download("$base/fail", "$base/data")
            assertFalse(bad.success)
            assertTrue(File(dir, "geoip.dat").length() == ipLenBefore, "existing geoip.dat must not be deleted on failure")
        } finally {
            server.stop(0)
        }
    }
}
