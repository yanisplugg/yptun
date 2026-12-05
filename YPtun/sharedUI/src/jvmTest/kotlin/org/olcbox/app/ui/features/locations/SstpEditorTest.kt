package org.olcbox.app.ui.features.locations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.olcbox.app.data.datasource.LocationsDataSource
import org.olcbox.app.data.datasource.LocationsRepositoryImpl
import org.olcbox.app.data.importer.ShareLinkParser
import org.olcbox.app.data.model.EngineType
import org.olcbox.app.data.model.LocationBundleV4
import org.olcbox.app.data.model.ProxyProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The manual SSTP and Naïve forms build usable main proxies field by field. */
@OptIn(ExperimentalCoroutinesApi::class)
class SstpEditorTest {
    private class Source : LocationsDataSource {
        override suspend fun loadLocationBundle(): LocationBundleV4? = null
        override suspend fun saveLocationBundle(bundle: LocationBundleV4) {}
        override suspend fun loadLegacyLocations(): List<Pair<String, String>> = emptyList()
        override suspend fun loadLegacyActiveLocationId(): String? = null
    }

    @Test
    fun fieldsBuildACompleteSstpProfile() {
        Dispatchers.setMain(StandardTestDispatcher())
        try {
            val vm = LocationViewModel(LocationsRepositoryImpl(Source()))
            vm.startEditing(null)
            vm.onSstpEngineSelected()
            assertTrue(vm.isSstpEngine)
            assertEquals(EngineType.Standard, vm.editingConfig.engine)

            vm.editSstp { it.copy(server = "sstp.example.com", serverPort = 443) }
            val p1 = vm.editingConfig.proxy
            assertNotNull(p1)
            assertTrue(p1.isComplete())
            assertEquals(ProxyProfile.TYPE_SSTP, p1.type)

            vm.editSstp {
                it.copy(
                    username = "vpnuser",
                    password = "vpnpassword",
                    allowInsecure = true,
                    sni = "sstp-sni.example.com"
                )
            }
            val p2 = vm.editingConfig.proxy
            assertNotNull(p2)
            assertTrue(p2.isComplete())
            assertEquals("vpnuser", p2.username)
            assertEquals("vpnpassword", p2.password)
            assertTrue(p2.allowInsecure)
            assertEquals("sstp-sni.example.com", p2.sni)

            val link = vm.editingProxyLink
            assertTrue(link.startsWith("sstp://vpnuser:vpnpassword@sstp.example.com"))
            assertTrue(link.contains("insecure=1"))
            assertTrue(link.contains("sni=sstp-sni.example.com"))

            val parsed = ShareLinkParser.parse(link)
            assertNotNull(parsed)
            assertEquals(ProxyProfile.TYPE_SSTP, parsed.type)
            assertEquals("sstp.example.com", parsed.server)
            assertEquals(443, parsed.serverPort)
            assertEquals("vpnuser", parsed.username)
            assertEquals("vpnpassword", parsed.password)
            assertTrue(parsed.allowInsecure)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun httpsNetcrazeUrlAcceptedInSstpModeAndJsonEncoded() {
        assertEquals("xxxxx.netcraze.link", org.olcbox.app.vpn.SstpConfigJson.sanitizeServerHost("https://xxxxx.netcraze.link/"))
        Dispatchers.setMain(StandardTestDispatcher())
        try {
            val vm = LocationViewModel(LocationsRepositoryImpl(Source()))
            vm.startEditing(null)
            vm.onSstpEngineSelected()
            vm.onProxyLinkChanged("https://xxxxx.netcraze.link/")
            val p = vm.editingConfig.proxy
            assertNotNull(p)
            assertEquals(ProxyProfile.TYPE_SSTP, p.type)
            assertEquals("xxxxx.netcraze.link", p.server)
            assertEquals(443, p.serverPort)
            val json = org.olcbox.app.vpn.SstpConfigJson.encode(p.copy(username = "Sam", password = "pw"))
            assertTrue(json.contains("\"server\":\"xxxxx.netcraze.link\""))
            assertTrue(json.contains("\"username\":\"Sam\""))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun plainWireGuardDistinguishedFromAmneziaWg() {
        val wg = ProxyProfile(
            type = ProxyProfile.TYPE_AMNEZIAWG,
            awgConfig = "[Interface]\nPrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=\nEndpoint = 1.2.3.4:51820\n"
        )
        assertTrue(wg.isPlainWireGuard())
        assertFalse(wg.hasAmneziaObfuscation())
        assertEquals("WireGuard", wg.protocolDisplayName())

        val awg = wg.copy(awgConfig = wg.awgConfig.replace("[Peer]", "Jc = 4\nS1 = 10\n[Peer]"))
        assertFalse(awg.isPlainWireGuard())
        assertTrue(awg.hasAmneziaObfuscation())
        assertEquals("AmneziaWG", awg.protocolDisplayName())
    }

    @Test
    fun sstpEngineSelectionSwitchesCleanly() {
        Dispatchers.setMain(StandardTestDispatcher())
        try {
            val vm = LocationViewModel(LocationsRepositoryImpl(Source()))
            vm.startEditing(null)
            assertFalse(vm.isSstpEngine)
            assertFalse(vm.isVlessEngine)

            vm.onSstpEngineSelected()
            assertTrue(vm.isSstpEngine)
            assertFalse(vm.isVlessEngine)
            assertEquals(EngineType.Standard, vm.editingConfig.engine)

            vm.onVlessEngineSelected()
            assertFalse(vm.isSstpEngine)
            assertTrue(vm.isVlessEngine)

            vm.onSstpEngineSelected()
            assertTrue(vm.isSstpEngine)
            assertFalse(vm.isVlessEngine)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun fieldsBuildACompleteNaiveProfile() {
        Dispatchers.setMain(StandardTestDispatcher())
        try {
            val vm = LocationViewModel(LocationsRepositoryImpl(Source()))
            vm.startEditing(null)
            vm.onNaiveEngineSelected()
            assertTrue(vm.isNaiveEngine)
            assertEquals(EngineType.Standard, vm.editingConfig.engine)

            vm.editNaive {
                it.copy(
                    server = "naive.example.com",
                    serverPort = 8443,
                    username = "user1",
                    password = "pass1",
                    naiveQuic = true
                )
            }
            val p = vm.editingConfig.proxy
            assertNotNull(p)
            assertTrue(p.isComplete())
            assertEquals(ProxyProfile.TYPE_NAIVE, p.type)
            assertTrue(p.naiveQuic)

            val link = vm.editingProxyLink
            assertTrue(link.startsWith("naive+quic://user1:pass1@naive.example.com:8443"))

            val parsed = ShareLinkParser.parse(link)
            assertNotNull(parsed)
            assertEquals(ProxyProfile.TYPE_NAIVE, parsed.type)
            assertEquals("naive.example.com", parsed.server)
            assertEquals(8443, parsed.serverPort)
            assertEquals("user1", parsed.username)
            assertEquals("pass1", parsed.password)
            assertTrue(parsed.naiveQuic)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun fieldsBuildACompleteHysteria2Profile() {
        Dispatchers.setMain(StandardTestDispatcher())
        try {
            val vm = LocationViewModel(LocationsRepositoryImpl(Source()))
            vm.startEditing(null)
            vm.onHysteria2EngineSelected()
            assertTrue(vm.isHysteria2Engine)
            assertEquals(EngineType.Standard, vm.editingConfig.engine)

            vm.editHysteria2 {
                it.copy(
                    server = "hy2.example.com",
                    serverPort = 443,
                    password = "mypassword",
                    sni = "sni.example.com",
                    alpn = listOf("h3"),
                    hy2Obfs = "salamander",
                    hy2ObfsPassword = "obfspassword",
                    hy2UpMbps = 100,
                    hy2DownMbps = 200,
                    hy2Ports = "443,5000-6000",
                    allowInsecure = true
                )
            }
            val p = vm.editingConfig.proxy
            assertNotNull(p)
            assertTrue(p.isComplete())
            assertEquals(ProxyProfile.TYPE_HYSTERIA2, p.type)
            assertEquals("hy2.example.com", p.server)
            assertEquals(443, p.serverPort)
            assertEquals("mypassword", p.password)
            assertEquals("sni.example.com", p.sni)
            assertEquals(listOf("h3"), p.alpn)
            assertEquals("salamander", p.hy2Obfs)
            assertEquals("obfspassword", p.hy2ObfsPassword)
            assertEquals(100, p.hy2UpMbps)
            assertEquals(200, p.hy2DownMbps)
            assertEquals("443,5000-6000", p.hy2Ports)
            assertTrue(p.allowInsecure)

            val link = vm.editingProxyLink
            assertTrue(link.startsWith("hysteria2://mypassword@hy2.example.com:443"))
            assertTrue(link.contains("sni=sni.example.com"))
            assertTrue(link.contains("alpn=h3"))
            assertTrue(link.contains("obfs=salamander"))
            assertTrue(link.contains("obfs-password=obfspassword"))
            assertTrue(link.contains("insecure=1"))

            val parsed = ShareLinkParser.parse(link)
            assertNotNull(parsed)
            assertEquals(ProxyProfile.TYPE_HYSTERIA2, parsed.type)
            assertEquals("hy2.example.com", parsed.server)
            assertEquals(443, parsed.serverPort)
            assertEquals("mypassword", parsed.password)
            assertEquals("sni.example.com", parsed.sni)
            assertEquals(listOf("h3"), parsed.alpn)
            assertEquals("salamander", parsed.hy2Obfs)
            assertEquals("obfspassword", parsed.hy2ObfsPassword)
            assertEquals(100, parsed.hy2UpMbps)
            assertEquals(200, parsed.hy2DownMbps)
            assertEquals("443,5000-6000", parsed.hy2Ports)
            assertTrue(parsed.allowInsecure)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
