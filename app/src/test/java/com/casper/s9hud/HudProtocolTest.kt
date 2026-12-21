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

    @Test
    fun ambientLight_luxToBrightnessMapping() {
        assertEquals(0.30f, AmbientLightController.luxToBrightness(0f), 0.0001f)
        assertEquals(0.30f, AmbientLightController.luxToBrightness(5f), 0.0001f)
        assertEquals(0.30f, AmbientLightController.luxToBrightness(-10f), 0.0001f)
        assertEquals(0.30f, AmbientLightController.luxToBrightness(Float.NaN), 0.0001f)
        assertEquals(1.00f, AmbientLightController.luxToBrightness(6000f), 0.0001f)
        assertEquals(1.00f, AmbientLightController.luxToBrightness(50000f), 0.0001f)

        val samples = listOf(5f, 15f, 50f, 160f, 500f, 1500f, 6000f)
            .map { AmbientLightController.luxToBrightness(it) }
        for (i in 0 until samples.size - 1) {
            assertTrue("Expected ${samples[i]} < ${samples[i + 1]}", samples[i] < samples[i + 1])
        }

        val indoor = AmbientLightController.luxToBrightness(160f)
        assertTrue("Expected indoor 160 lux in 0.55..0.70, got $indoor", indoor in 0.55f..0.70f)
    }

    @Test
    fun ambientLight_asymmetricSmoothing() {
        val upNext = AmbientLightController.stepSmoothBrightness(0.30f, 1.00f, 0.5f)
        val downNext = AmbientLightController.stepSmoothBrightness(1.00f, 0.30f, 0.5f)
        val upDelta = upNext - 0.30f
        val downDelta = 1.00f - downNext
        assertTrue("Expected brightening delta ($upDelta) > dimming delta ($downDelta)", upDelta > downDelta)

        var b = 0.30f
        repeat(40) {
            b = AmbientLightController.stepSmoothBrightness(b, 1.00f, 0.2f)
        }
        assertEquals(1.00f, b, 0.0001f)

        repeat(100) {
            b = AmbientLightController.stepSmoothBrightness(b, 0.30f, 0.2f)
        }
        assertEquals(0.30f, b, 0.0001f)
    }

    @Test
    fun thermalMonitor_parseAccCapacityAndStatus() {
        val tupleConfig = """
            capacity=(10 50 45 55 false false)
            temperature=(38 42 37 55)
        """.trimIndent()
        assertEquals(45 to 55, ThermalPowerMonitor.parseAccCapacityRange(tupleConfig))

        val kvConfig = """
            resume_capacity=45
            pause_capacity=60
        """.trimIndent()
        assertEquals(45 to 60, ThermalPowerMonitor.parseAccCapacityRange(kvConfig))
        assertNull(ThermalPowerMonitor.parseAccCapacityRange("idleThreshold=40"))

        assertEquals("IDLE", ThermalPowerMonitor.parseAccChargeStatus("  STATUS=Idle\n"))
        assertEquals("IDLE", ThermalPowerMonitor.parseAccChargeStatus("STATUS=Not charging"))
        assertEquals("CHG", ThermalPowerMonitor.parseAccChargeStatus("STATUS=Charging"))
        assertEquals("DISCHG", ThermalPowerMonitor.parseAccChargeStatus("STATUS=Discharging"))
        assertEquals("FULL", ThermalPowerMonitor.parseAccChargeStatus("STATUS=Full"))
        assertNull(ThermalPowerMonitor.parseAccChargeStatus("CAPACITY=55"))

        assertEquals(
            "ACC 45-55% (IDLE)",
            ThermalPowerMonitor.formatAccSummary(true, 45, 55, "IDLE", "CHG")
        )
        assertEquals(
            "ACC 감지됨 (CHG)",
            ThermalPowerMonitor.formatAccSummary(true, null, null, null, "CHG")
        )
        assertEquals(
            "비루팅 (ACC 대기)",
            ThermalPowerMonitor.formatAccSummary(false, null, null, null, "CHG")
        )
    }

    @Test
    fun thermalMonitor_unprotectedHighChargeWarning() {
        assertTrue(ThermalPowerMonitor.shouldWarnUnprotectedCharge(false, 80, true))
        assertTrue(ThermalPowerMonitor.shouldWarnUnprotectedCharge(false, 100, true))
        assertFalse(ThermalPowerMonitor.shouldWarnUnprotectedCharge(false, 79, true))
        assertFalse(ThermalPowerMonitor.shouldWarnUnprotectedCharge(false, 95, false))
        assertFalse(ThermalPowerMonitor.shouldWarnUnprotectedCharge(true, 95, true))
    }

    @Test
    fun hudThemes_enforceFullWhitePrimaryLuminance() {
        val pureWhite = 0xFFFFFFFF.toInt()
        for (theme in HudTheme.values()) {
            assertEquals("${theme.name} tbtColor", pureWhite, theme.tbtColor)
            assertEquals("${theme.name} distColor", pureWhite, theme.distColor)
            assertEquals("${theme.name} speedColor", pureWhite, theme.speedColor)
            assertEquals("${theme.name} unitColor", pureWhite, theme.unitColor)
            assertEquals("${theme.name} subTextColor", pureWhite, theme.subTextColor)
            assertEquals("${theme.name} recLaneColor", pureWhite, theme.recLaneColor)
            assertTrue("${theme.name} auraColor should have alpha", (theme.auraColor ushr 24) > 0)
        }
    }

    @Test
    fun usbFrameCodec_roundTripAndResync() {
        val telemetryJson = """{"type":"telemetry","seq":77,"speed_kmh":88,"dir":"LEFT","dist_m":240}"""
        val f1 = UsbFrameCodec.encodeFrame(
            UsbFrameCodec.TYPE_TELEMETRY,
            telemetryJson.toByteArray(Charsets.UTF_8)
        )
        val camBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val camPayload = UsbFrameCodec.encodeCameraPayload(
            format = UsbFrameCodec.CAM_FMT_JPEG,
            width = 320,
            height = 240,
            seq = 42,
            sentElapsedMs = 987654321L,
            pixelBytes = camBytes
        )
        val f2 = UsbFrameCodec.encodeFrame(UsbFrameCodec.TYPE_CAMERA, camPayload)

        // Prepend random noise bytes to verify magic resynchronization
        val streamBytes = byteArrayOf(0x00, 0x43, 0x99.toByte(), 0x43, 0x48) + f1 + f2
        val input = java.io.ByteArrayInputStream(streamBytes)

        val decoded1 = UsbFrameCodec.readNextFrame(input)
        assertNotNull(decoded1)
        assertEquals(UsbFrameCodec.TYPE_TELEMETRY, decoded1!!.type)
        val parsedTel = PacketParser.parseTelemetry(String(decoded1.payload, Charsets.UTF_8), 5000L)
        assertNotNull(parsedTel)
        assertEquals(77L, parsedTel!!.seq)
        assertEquals(88, parsedTel.speedKmh)

        val decoded2 = UsbFrameCodec.readNextFrame(input)
        assertNotNull(decoded2)
        assertEquals(UsbFrameCodec.TYPE_CAMERA, decoded2!!.type)
        val parsedCam = UsbFrameCodec.decodeCameraPayload(decoded2.payload)
        assertNotNull(parsedCam)
        assertEquals(UsbFrameCodec.CAM_FMT_JPEG, parsedCam!!.format)
        assertEquals(320, parsedCam.width)
        assertEquals(240, parsedCam.height)
        assertEquals(42, parsedCam.seq)
        assertEquals(987654321L, parsedCam.sentElapsedMs)
        assertEquals(8, parsedCam.dataLength)
        assertNull(UsbFrameCodec.readNextFrame(input))
    }
}
