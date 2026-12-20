package com.casper.s9hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudProtocolTest {

    @Test
    fun parseTelemetry_fullValidPacket() {
        val json = """
            {"type":"telemetry","seq":123,"speed_kmh":72,"dir":"RIGHT","dist_m":150,"cam_limit":50,"cam_dist_m":300,"cam_section":true}
        """.trimIndent()
        val data = PacketParser.parseTelemetry(json, 1000L)
        assertNotNull(data)
        assertEquals(123L, data!!.seq)
        assertEquals(72, data.speedKmh)
        assertEquals(TbtDirection.RIGHT, data.dir)
        assertEquals(150, data.distM)
        assertEquals(50, data.camLimit)
        assertEquals(300, data.camDistM)
        assertTrue(data.camSection)
        assertEquals(1000L, data.receivedAtMs)
    }

    @Test
    fun parseTelemetry_rejectsWrongTypeOrMissingSeq() {
        assertNull(PacketParser.parseTelemetry("""{"type":"media","seq":1}""", 100L))
        assertNull(PacketParser.parseTelemetry("""{"type":"telemetry","speed_kmh":60}""", 100L))
        assertNull(PacketParser.parseTelemetry("{bad json", 100L))
    }

    @Test
    fun seqFilter_dropsOutOfOrderAndDuplicates() {
        val filter = SeqFilter()
        assertTrue(filter.shouldAccept(10L, 1000L))
        assertTrue(filter.shouldAccept(11L, 1050L))
        assertFalse(filter.shouldAccept(11L, 1100L)) // duplicate
        assertFalse(filter.shouldAccept(9L, 1150L))  // stale out-of-order
        assertFalse(filter.shouldAccept(10L, 1200L)) // stale out-of-order
        assertEquals(3L, filter.droppedCount)
        assertEquals(11L, filter.lastSeq)
        assertTrue(filter.shouldAccept(12L, 1250L))
        assertEquals(12L, filter.lastSeq)
    }

    @Test
    fun seqFilter_recoversAfterStaleSilenceOrRestart() {
        val filter = SeqFilter(staleResetMs = 5000L, restartGapMs = 2000L, restartDeltaThreshold = 1000L)
        assertTrue(filter.shouldAccept(1500L, 1000L))
        // After >5s silence, sender restarted at seq=1
        assertTrue(filter.shouldAccept(1L, 7000L))
        assertEquals(1L, filter.lastSeq)

        // Rapid counter restart with gap > 2s and delta > 1000
        assertTrue(filter.shouldAccept(2000L, 8000L))
        assertTrue(filter.shouldAccept(0L, 10500L))
        assertEquals(0L, filter.lastSeq)
    }

    @Test
    fun parseMedia_withAndWithoutArtwork() {
        val withArt = """
            {"type":"media","track_id":"sha1_abc","title":"Night Drive","artist":"Casper","art_b64":"iVBORw0KGgo="}
        """.trimIndent()
        val m1 = PacketParser.parseMedia(withArt)
        assertNotNull(m1)
        assertEquals("sha1_abc", m1!!.trackId)
        assertEquals("Night Drive", m1.title)
        assertEquals("Casper", m1.artist)
        assertEquals("iVBORw0KGgo=", m1.artBase64)

        val cacheOnly = """{"type":"media","track_id":"sha1_abc","title":"Night Drive","artist":"Casper"}"""
        val m2 = PacketParser.parseMedia(cacheOnly)
        assertNotNull(m2)
        assertNull(m2!!.artBase64)
    }

    @Test
    fun thermalLevel_hysteresisTransitions() {
        assertEquals(ThermalLevel.NORMAL, ThermalPowerMonitor.evaluateThermalLevel(39.9f, ThermalLevel.NORMAL))
        assertEquals(ThermalLevel.CAUTION, ThermalPowerMonitor.evaluateThermalLevel(40.0f, ThermalLevel.NORMAL))
        assertEquals(ThermalLevel.CAUTION, ThermalPowerMonitor.evaluateThermalLevel(39.0f, ThermalLevel.CAUTION))
        assertEquals(ThermalLevel.NORMAL, ThermalPowerMonitor.evaluateThermalLevel(38.4f, ThermalLevel.CAUTION))
        assertEquals(ThermalLevel.CRITICAL, ThermalPowerMonitor.evaluateThermalLevel(45.0f, ThermalLevel.CAUTION))
        assertEquals(ThermalLevel.CRITICAL, ThermalPowerMonitor.evaluateThermalLevel(44.0f, ThermalLevel.CRITICAL))
        assertEquals(ThermalLevel.CAUTION, ThermalPowerMonitor.evaluateThermalLevel(43.4f, ThermalLevel.CRITICAL))
    }

    @Test
    fun tbtDirection_parsesAliases() {
        assertEquals(TbtDirection.UTURN_LEFT, TbtDirection.parse("u_turn"))
        assertEquals(TbtDirection.SLIGHT_RIGHT, TbtDirection.parse("keep-right"))
        assertEquals(TbtDirection.DEST, TbtDirection.parse("destination"))
        assertEquals(TbtDirection.LEFT, TbtDirection.parse("TURN_LEFT"))
        assertEquals(TbtDirection.NONE, TbtDirection.parse("invalid_dir"))
    }

    @Test
    fun albumArtCache_safeDeterministicFileName() {
        val a = AlbumArtCache.safeCacheFileName("../../evil/track:1")
        val b = AlbumArtCache.safeCacheFileName("../../evil/track:1")
        assertEquals(a, b)
        assertTrue(a.endsWith(".png"))
        assertFalse(a.contains("/"))
        assertFalse(a.contains(".."))
    }

    @Test
    fun parseTelemetry_optionalLanesGuidance() {
        val withLanes = """
            {
              "type":"telemetry","seq":200,"speed_kmh":55,"dir":"LEFT","dist_m":120,
              "cam_limit":50,"cam_dist_m":200,"cam_section":false,
              "lanes":[
                {"dirs":["LEFT"],"rec":true},
                {"dirs":["LEFT","STRAIGHT"],"rec":true},
                {"dirs":["STRAIGHT"],"rec":false},
                {"dirs":["RIGHT"],"rec":false}
              ]
            }
        """.trimIndent()
        val t1 = PacketParser.parseTelemetry(withLanes, 2000L)
        assertNotNull(t1)
        assertEquals(4, t1!!.lanes.size)
        assertEquals(listOf("LEFT"), t1.lanes[0].dirs)
        assertTrue(t1.lanes[0].recommended)
        assertEquals(listOf("LEFT", "STRAIGHT"), t1.lanes[1].dirs)
        assertTrue(t1.lanes[1].recommended)
        assertFalse(t1.lanes[2].recommended)
        assertEquals(listOf("RIGHT"), t1.lanes[3].dirs)

        val noLanes = """{"type":"telemetry","seq":201,"speed_kmh":60,"dir":"STRAIGHT","dist_m":400}"""
        val t2 = PacketParser.parseTelemetry(noLanes, 2100L)
        assertNotNull(t2)
        assertTrue(t2!!.lanes.isEmpty())
    }

    @Test
    fun hudTheme_andKoreanLabels() {
        assertEquals(HudTheme.LUXURY, HudTheme.fromId(0))
        assertEquals(HudTheme.DYNAMIC, HudTheme.fromId(1))
        assertEquals(HudTheme.CONTINENTAL, HudTheme.fromId(2))
        assertEquals(HudTheme.MINIMAL, HudTheme.fromId(3))
        assertEquals(HudTheme.LUXURY, HudTheme.fromId(99))
        assertTrue(HudTheme.DYNAMIC.showArcGauge)
        assertTrue(HudTheme.CONTINENTAL.showMediaBorder)
        assertEquals("우회전 방면", TbtDirection.RIGHT.koreanLabel())
        assertEquals("좌회전 방면", TbtDirection.LEFT.koreanLabel())
        assertEquals("직진 방면", TbtDirection.STRAIGHT.koreanLabel())
    }
}
