package org.olcbox.app.data.importer

import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.VkTurnConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QwdttUriParserTest {

    // Exactly what wdtt-server/database_bot.go emits (name/pass url-escaped).
    private val link =
        "qwdtt://config?name=qWDTT+-+Main+%2851.15.1.2%29&peer=51.15.1.2&hashes=ab12%2Ccd34&workers=9&port=9000&pass=p%40ss+word"

    @Test
    fun parsesServerQuickLink() {
        val l = QwdttUriParser.parse(link)!!
        assertEquals("qWDTT - Main (51.15.1.2)", l.name)
        assertEquals("51.15.1.2", l.peer)
        // The server packs the hashes comma-separated; we store them ONE PER LINE, which is the
        // format the location settings edit (one «Ссылка на звонок VK» field per line). Keeping the
        // commas put every hash into the first field and painted it red.
        assertEquals("ab12\ncd34", l.hashes)     // VK hashes → stored as vkLink
        assertEquals("p@ss word", l.password)
        assertEquals(9000, l.listenPort)
        assertEquals(9, l.workers)
    }

    @Test
    fun rejectsWrongSchemeOrMissingFields() {
        assertNull(QwdttUriParser.parse("freeturn://vk?<mode=udp>@1.2.3.4:5"))
        assertNull(QwdttUriParser.parse("qwdtt://config?name=x&port=9000"))  // no peer/pass
    }

    @Test
    fun composeRoundTrips() {
        val l = QwdttUriParser.parse(link)!!
        val vk = VkTurnConfig(
            core = VkTurnConfig.CORE_WDTT,
            wdttPeer = l.peer,
            wdttPassword = l.password,
            wdttWorkers = l.workers,
            vkLink = l.hashes,
            listenPort = l.listenPort,
        )
        // A WDTT VK-TURN location built from the link is immediately connectable.
        val cfg = LocationConfig(name = l.name, engine = org.olcbox.app.data.model.EngineType.VkTurn, vkturn = vk)
        assertTrue(cfg.isStorable() && vk.isComplete())

        val again = QwdttUriParser.parse(QwdttUriParser.compose(l.name, vk))!!
        assertEquals(l, again)
    }

    @Test
    fun parsesBotConfJsonAndSubscriptionWrappers() {
        val botJson = """
            {
              "name": "qWDTT - Main (51.15.1.2)",
              "peer": "51.15.1.2",
              "vkHashes": "ab12,cd34",
              "workersPerHash": 9,
              "listenPort": 9000,
              "password": "p@ss word"
            }
        """.trimIndent()
        val single = QwdttUriParser.parseJsonEntries(botJson).single()
        assertEquals("qWDTT - Main (51.15.1.2)", single.name)
        assertEquals("51.15.1.2", single.peer)
        assertEquals("ab12\ncd34", single.hashes)
        assertEquals(9, single.workers)
        assertEquals(9000, single.listenPort)
        assertEquals("p@ss word", single.password)

        val wrapped = """
            ```json
            {
              "servers": [
                {
                  "name": "One",
                  "peer": "198.51.100.1",
                  "vk_hashes": ["h1", "h2"],
                  "workers_per_hash": 18,
                  "listen_port": 9001,
                  "pass": "pw1",
                  "turn_tcp": true,
                  "obfs": "video",
                  "raw": true
                },
                {
                  "label": "Two",
                  "peer": "198.51.100.2:56010",
                  "hashes": "h3;h4",
                  "password": "pw2"
                }
              ]
            }
            ```
        """.trimIndent()
        val entries = QwdttUriParser.parseJsonEntries(wrapped)
        assertEquals(2, entries.size)
        assertEquals("One", entries[0].name)
        assertEquals("h1\nh2", entries[0].hashes)
        assertEquals(18, entries[0].workers)
        assertEquals(9001, entries[0].listenPort)
        assertTrue(entries[0].wdttPlus.rtNetworkMode)
        assertTrue(entries[0].wdttPlus.obfsVideo)
        assertTrue(entries[0].wdttPlus.rawMode)
        assertEquals("Two", entries[1].name)
        assertEquals("h3\nh4", entries[1].hashes)
        assertEquals("198.51.100.2:56010", entries[1].peer)
    }

    @Test
    fun jsonParserIgnoresXraySingBoxAndYptunBundles() {
        assertTrue(QwdttUriParser.parseJsonEntries("""{"outbounds":[{"protocol":"vless"}]}""").isEmpty())
        assertTrue(QwdttUriParser.parseJsonEntries("""{"outbounds":[{"type":"vless","server":"1.2.3.4","server_port":443}]}""").isEmpty())
        assertTrue(
            QwdttUriParser.parseJsonEntries(
                """{"version":5,"locations":[{"storage_id":"a","location":{"name":"A","engine":"vkturn","vkturn":{"core":"wdtt","wdtt_peer":"1.2.3.4"}}}]}"""
            ).isEmpty()
        )
    }
}
