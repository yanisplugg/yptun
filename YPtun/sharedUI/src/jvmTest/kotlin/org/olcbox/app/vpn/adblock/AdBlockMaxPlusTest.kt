package org.olcbox.app.vpn.adblock

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.olcbox.app.data.model.AdBlockLevel
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.model.RoutingRules
import org.olcbox.app.vpn.singbox.SingBoxConfig
import java.nio.file.Files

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
}
