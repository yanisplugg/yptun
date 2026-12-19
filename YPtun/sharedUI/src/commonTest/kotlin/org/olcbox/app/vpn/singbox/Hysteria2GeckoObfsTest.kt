package org.olcbox.app.vpn.singbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.olcbox.app.data.importer.ShareLinkParser
import org.olcbox.app.data.model.ProxyProfile
import org.olcbox.app.data.share.ShareLinkComposer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Hysteria2GeckoObfsTest {

    @Test
    fun parsesAndBuildsGeckoObfsWithPacketSizes() {
        val uri = "hysteria2://PASSWORD@example.com:443/?sni=example.com&obfs=gecko&obfs-password=OBFS_PASSWORD&minPacketSize=512&maxPacketSize=1200#Gecko"
        val profile = ShareLinkParser.parse(uri)
        assertNotNull(profile)
        assertEquals(ProxyProfile.TYPE_HYSTERIA2, profile.type)
        assertEquals("gecko", profile.hy2Obfs)
        assertEquals("OBFS_PASSWORD", profile.hy2ObfsPassword)
        assertEquals(512, profile.hy2ObfsMinPacketSize)
        assertEquals(1200, profile.hy2ObfsMaxPacketSize)

        val composed = ShareLinkComposer.compose(profile)
        assertNotNull(composed)
        assertTrue(composed.contains("obfs=gecko"))
        assertTrue(composed.contains("obfs-password=OBFS_PASSWORD"))
        assertTrue(composed.contains("minPacketSize=512"))
        assertTrue(composed.contains("maxPacketSize=1200"))

        val json = SingBoxConfig.build(
            profile = profile,
            listenPort = 10808,
            listenHost = "127.0.0.1",
            socksUsername = "",
            socksPassword = "",
        )
        val root = Json.parseToJsonElement(json).jsonObject
        val proxy = root["outbounds"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["type"]?.jsonPrimitive?.content == "hysteria2" }
        val obfs = proxy["obfs"]?.jsonObject
        assertNotNull(obfs)
        assertEquals("gecko", obfs["type"]?.jsonPrimitive?.content)
        assertEquals("OBFS_PASSWORD", obfs["password"]?.jsonPrimitive?.content)
        assertEquals(512, obfs["min_packet_size"]?.jsonPrimitive?.int)
        assertEquals(1200, obfs["max_packet_size"]?.jsonPrimitive?.int)
    }

    @Test
    fun geckoObfsWithoutPasswordStillEmitsTypeAndPacketSizes() {
        val profile = ProxyProfile(
            type = ProxyProfile.TYPE_HYSTERIA2,
            server = "example.com",
            serverPort = 443,
            password = "PASSWORD",
            hy2Obfs = "Gecko",
            hy2ObfsMinPacketSize = 256,
            hy2ObfsMaxPacketSize = 1024,
        )
        val json = SingBoxConfig.build(
            profile = profile,
            listenPort = 10808,
            listenHost = "127.0.0.1",
            socksUsername = "",
            socksPassword = "",
        )
        val root = Json.parseToJsonElement(json).jsonObject
        val proxy = root["outbounds"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["type"]?.jsonPrimitive?.content == "hysteria2" }
        val obfs = proxy["obfs"]?.jsonObject
        assertNotNull(obfs)
        assertEquals("gecko", obfs["type"]?.jsonPrimitive?.content)
        assertNull(obfs["password"])
        assertEquals(256, obfs["min_packet_size"]?.jsonPrimitive?.int)
        assertEquals(1024, obfs["max_packet_size"]?.jsonPrimitive?.int)
    }
}
