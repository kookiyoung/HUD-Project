package com.casper.s9hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudUiStateTest {

    @Test
    fun palette_matchesSpecDayNightHexTokens() {
        assertEquals(0xFF000000.toInt(), HudColorPalette.DAY.background)
        assertEquals(0xFFFFFFFF.toInt(), HudColorPalette.DAY.primary)
        assertEquals(0xFF76FF03.toInt(), HudColorPalette.DAY.accent)
        assertEquals(0xFFE8F0F5.toInt(), HudColorPalette.DAY.secondary)
        assertEquals(0xFFCFD8DC.toInt(), HudColorPalette.DAY.inactiveLane)
        assertEquals(0xFF00FF66.toInt(), HudColorPalette.DAY.activeGreen)
        assertEquals(0xFFFFBF00.toInt(), HudColorPalette.DAY.cautionAmber)
        assertEquals(0xFFFF2A2A.toInt(), HudColorPalette.DAY.dangerRed)
        assertEquals(0xFF37474F.toInt(), HudColorPalette.DAY.divider)

        val expectedNight = HudColorPalette.scaledTokens(HudColorPalette.NIGHT_BMW_ORANGE_BASE, 0.70f)
        assertEquals(0.70f, HudColorPalette.DEFAULT_NIGHT_RATIO, 0.001f)
        assertEquals(0xFF000000.toInt(), HudColorPalette.NIGHT.background)
        assertEquals(expectedNight.primary, HudColorPalette.NIGHT.primary)
        assertEquals(expectedNight.accent, HudColorPalette.NIGHT.accent)
        assertEquals(expectedNight.secondary, HudColorPalette.NIGHT.secondary)
        assertEquals(expectedNight.inactiveLane, HudColorPalette.NIGHT.inactiveLane)
        assertEquals(expectedNight.activeGreen, HudColorPalette.NIGHT.activeGreen)
        assertEquals(expectedNight.cautionAmber, HudColorPalette.NIGHT.cautionAmber)
        assertEquals(expectedNight.dangerRed, HudColorPalette.NIGHT.dangerRed)

        val resolved = ResolvedHudColors()
        resolved.applyBlend(0f, 0.70f)
        assertEquals(HudColorPalette.DAY.primary, resolved.primary)
        resolved.applyBlend(1f, 0.70f)
        assertEquals(HudColorPalette.NIGHT.primary, resolved.primary)
    }

    @Test
    fun hysteresisEngine_rejectsHeadlightSpikeAndHonorsThresholds() {
        val engine = DayNightHysteresisEngine(
            windowMs = 5000L,
            nightThresholdLux = 50f,
            dayThresholdLux = 200f,
            nightHoldMs = 5000L,
            dayHoldMs = 5000L
        )
        // Start in Day
        assertFalse(engine.addSample(400f, 0L))
        assertFalse(engine.isNight)

        // Single dark dip (bridge shadow) rejected by median & hold time
        assertFalse(engine.addSample(10f, 1000L))
        assertFalse(engine.addSample(350f, 2000L))
        assertFalse(engine.addSample(380f, 3000L))
        assertFalse(engine.isNight)

        // Sustained <= 50 lux enters Night after 5s hold
        engine.addSample(20f, 8000L)
        engine.addSample(25f, 9000L)
        engine.addSample(15f, 10000L)
        assertFalse(engine.addSample(20f, 12000L))
        assertFalse(engine.isNight)
        assertTrue(engine.addSample(18f, 14000L))
        assertTrue(engine.isNight)

        // Deadband (120 lux) stays Night
        assertFalse(engine.addSample(120f, 18000L))
        assertFalse(engine.addSample(120f, 25000L))
        assertTrue(engine.isNight)

        // Single headlight spike (800 lux) rejected by median
        assertFalse(engine.addSample(20f, 26000L))
        assertFalse(engine.addSample(20f, 27000L))
        assertFalse(engine.addSample(800f, 28000L))
        assertFalse(engine.addSample(25f, 29000L))
        assertTrue(engine.isNight)

        // Sustained >= 200 lux returns to Day after 5s hold
        engine.addSample(300f, 34000L)
        engine.addSample(320f, 35000L)
        engine.addSample(350f, 36000L)
        assertFalse(engine.addSample(310f, 38000L))
        assertTrue(engine.isNight)
        assertTrue(engine.addSample(340f, 40000L))
        assertFalse(engine.isNight)
    }

    @Test
    fun hysteresisEngine_tunnelFastModeEntersNightIn2500ms() {
        val engine = DayNightHysteresisEngine(nightHoldMs = 2500L)
        engine.addSample(500f, 0L)
        engine.addSample(10f, 6000L)
        assertFalse(engine.addSample(10f, 8400L))
        assertTrue(engine.addSample(10f, 8600L))
        assertTrue(engine.isNight)
    }

    @Test
    fun debugSimulator_generatesAll5ReferenceScenes() {
        fun build(scene: HudDemoScene, expired: Boolean = false) = HudDebugSimulator.buildSceneState(
            scene = scene,
            baseNightBlend = 0f,
            mirrorHorizontal = false,
            mirrorVertical = false,
            pixelShiftX = 0f,
            pixelShiftY = 0f,
            bcwOverride = false,
            turnSignalOverride = TurnSignalState.OFF,
            overspeedOverride = false,
            mediaPopupOverride = false,
            mediaPopupAlpha = 1f,
            callPopupOverride = false,
            callPopupAlpha = 1f,
            tripSummaryAlpha = 1f,
            tripExpiredToStandby = expired
        )

        val s1 = build(HudDemoScene.SCENE_1_FREE_DRIVE)
        assertEquals(HudScreenMode.FREE_DRIVE, s1.mode)
        assertEquals(76, s1.speedKmh)
        assertEquals(80, s1.camera.limitKmh)
        assertEquals(450, s1.camera.distM)
        assertEquals("47번 국도 · 과천 문원동", s1.formattedRoadLocation())
        assertEquals(AutoHoldState.ACTIVE, s1.ev.autoHold)

        val s2 = build(HudDemoScene.SCENE_2_TBT_NAV)
        assertEquals(HudScreenMode.NAVIGATION_TBT, s2.mode)
        assertEquals(58, s2.speedKmh)
        assertTrue(s2.camera.isSection)
        assertEquals(56, s2.camera.sectionAvgKmh)
        assertEquals("흑석사거리", s2.nav.crossroadName)
        assertEquals(4, s2.nav.lanes.size)

        val s3 = build(HudDemoScene.SCENE_3_NIGHT_ALERTS)
        assertTrue(s3.isNightMode)
        assertTrue(s3.isOverspeed)
        assertTrue(s3.bcw.leftActive)
        assertEquals(TurnSignalState.LEFT, s3.turnSignal)
        assertTrue(s3.mediaPopup.visible)

        val s4 = build(HudDemoScene.SCENE_4_PDW_REVERSE)
        assertEquals(HudScreenMode.PDW_PARKING, s4.mode)
        assertEquals(GearState.R, s4.gear)
        assertEquals(4, s4.speedKmh)
        assertEquals(35, s4.pdw.minDistanceCm)

        val s5 = build(HudDemoScene.SCENE_5_TRIP_SUMMARY)
        assertEquals(HudScreenMode.TRIP_SUMMARY, s5.mode)
        assertEquals(18.4f, s5.tripSummary.distanceKm, 0.01f)
        assertEquals(34, s5.tripSummary.durationMin)
        assertEquals(6.8f, s5.tripSummary.avgEfficiencyKmPerKwh, 0.01f)
        assertEquals(6, s5.tripSummary.consumedBatteryPct)

        val s5Standby = build(HudDemoScene.SCENE_5_TRIP_SUMMARY, expired = true)
        assertEquals(HudScreenMode.STANDBY, s5Standby.mode)
    }

    @Test
    fun packetParser_parsesExtendedFieldsGracefully() {
        val json = """
            {
              "type":"telemetry","seq":501,"speed_kmh":62,"dir":"LEFT","dist_m":300,
              "cam_limit":60,"cam_dist_m":400,"cam_section":true,"cam_avg_kmh":56,
              "road_name":"현충로","admin_area":"흑석동","crossroad":"흑석사거리",
              "scc_on":true,"scc_set":60,"lfa_on":true,
              "ev_batt_pct":78,"ev_range_km":245,"regen_lv":2,"hold":"ACTIVE",
              "eta":"14:25","remain_dist_m":12400,"gear":"D",
              "turn_signal":"LEFT","bcw_left":true,"bcw_right":false,
              "pdw_on":false,"pdw_zones":[0,1,0,3,3,2],"pdw_min_cm":35
            }
        """.trimIndent()
        val t = PacketParser.parseTelemetry(json, 1000L)
        assertNotNull(t)
        assertEquals("현충로", t!!.roadName)
        assertEquals("흑석사거리", t.crossroadName)
        assertEquals(56, t.camSectionAvgKmh)
        assertTrue(t.sccActive)
        assertEquals(60, t.sccSetSpeed)
        assertTrue(t.lfaActive)
        assertEquals(78, t.evBatteryPct)
        assertEquals(245, t.evRangeKm)
        assertEquals("ACTIVE", t.autoHold)
        assertEquals("LEFT", t.turnSignal)
        assertTrue(t.bcwLeft)
        assertEquals(listOf(0, 1, 0, 3, 3, 2), t.pdwZones)
    }

    @Test
    fun telemetryAdapter_switchesModesAndExpiresTripSummary() {
        val adapter = Gen5WTelemetryAdapter()
        val baseTel = TelemetryData(
            seq = 1L, speedKmh = 50, dir = TbtDirection.NONE, distM = 0,
            camLimit = 60, camDistM = 200, camSection = false, receivedAtMs = 1000L, gear = "D"
        )
        assertEquals(
            HudScreenMode.FREE_DRIVE,
            adapter.adapt(baseTel, null, null, 1100L, 0f, false, false, 0f, 0f).mode
        )
        assertEquals(
            HudScreenMode.NAVIGATION_TBT,
            adapter.adapt(baseTel.copy(seq = 2L, dir = TbtDirection.LEFT, distM = 300), null, null, 1200L, 0f, false, false, 0f, 0f).mode
        )
        assertEquals(
            HudScreenMode.PDW_PARKING,
            adapter.adapt(baseTel.copy(seq = 3L, gear = "R", speedKmh = 4), null, null, 1300L, 0f, false, false, 0f, 0f).mode
        )
        // P-gear starts 5s trip summary then fades to STANDBY
        val pTel = baseTel.copy(seq = 4L, gear = "P", speedKmh = 0, receivedAtMs = 2000L)
        val summaryStart = adapter.adapt(pTel, null, null, 2000L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.TRIP_SUMMARY, summaryStart.mode)
        assertEquals(1f, summaryStart.tripSummary.fadeAlpha, 0.01f)

        val standby = adapter.adapt(pTel.copy(receivedAtMs = 7100L), null, null, 7100L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.STANDBY, standby.mode)
    }

    @Test
    fun packetParser_parsesNestedRawTbtAndHiLanes() {
        val json = """
            {
              "type":"telemetry","seq":600,"speed_kmh":45,"dir":"ROUNDABOUT","dist_m":220,
              "tbt":{"ev":13,"side":1,"r_exit":2,"r_ang":270,"road":"과천청사 회전교차로","dist":215,"code":105},
              "lanes":[
                {"dirs":["LEFT"],"hi":true},
                {"dirs":["STRAIGHT"],"hi":false}
              ]
            }
        """.trimIndent()
        val t = PacketParser.parseTelemetry(json, 1000L)
        assertNotNull(t)
        assertEquals(13, t!!.tbtEv)
        assertEquals(1, t.tbtSide)
        assertEquals(2, t.tbtExit)
        assertEquals(270, t.tbtAngle)
        assertEquals("과천청사 회전교차로", t.tbtRoad)
        assertEquals(215, t.distM)
        assertEquals(105, t.tbtCode)
        assertEquals(2, t.lanes.size)
        assertTrue(t.lanes[0].recommended)
        assertFalse(t.lanes[1].recommended)
    }

    @Test
    fun renderers_distanceQuantizationTruncationAndRoundaboutFallback() {
        assertEquals("1.2" to "km", HudRenderers.formatQuantizedDistanceParts(1240))
        assertEquals("12" to "km", HudRenderers.formatQuantizedDistanceParts(12400))
        assertEquals("350" to "m", HudRenderers.formatQuantizedDistanceParts(354))
        assertEquals("40" to "m", HudRenderers.formatQuantizedDistanceParts(42))
        assertEquals("5" to "m", HudRenderers.formatQuantizedDistanceParts(2))
        assertEquals("0" to "m", HudRenderers.formatQuantizedDistanceParts(0))

        assertEquals("양재IC 방면", HudRenderers.truncateRoadLabel("양재IC 방면", 10))
        val trunc = HudRenderers.truncateRoadLabel("과천청사앞 회전교차로 방면", 10)
        assertTrue(trunc.length <= 10 && trunc.endsWith("…"))

        assertEquals(180, HudRenderers.roundaboutAngleFromCode(96))
        assertEquals(270, HudRenderers.roundaboutAngleFromCode(105))
        assertEquals(90, HudRenderers.roundaboutAngleFromCode(195))
        assertEquals(0, HudRenderers.roundaboutAngleFromCode(64))
    }

    @Test
    fun debugSimulator_roundaboutRampForkPresetsAndRouteEndClear() {
        fun build(scene: HudDemoScene) = HudDebugSimulator.buildSceneState(
            scene = scene,
            baseNightBlend = 0f,
            mirrorHorizontal = false,
            mirrorVertical = false,
            pixelShiftX = 0f,
            pixelShiftY = 0f,
            bcwOverride = false,
            turnSignalOverride = TurnSignalState.OFF,
            overspeedOverride = false,
            mediaPopupOverride = false,
            mediaPopupAlpha = 1f,
            callPopupOverride = false,
            callPopupAlpha = 1f,
            tripSummaryAlpha = 1f,
            tripExpiredToStandby = false
        )

        val rAng = build(HudDemoScene.ROUNDABOUT_ANGLE)
        assertEquals(13, rAng.nav.tbtEv)
        assertEquals(270, rAng.nav.roundaboutAngle)
        assertEquals(0, rAng.nav.roundaboutExit)

        val rExit = build(HudDemoScene.ROUNDABOUT_EXIT)
        assertEquals(13, rExit.nav.tbtEv)
        assertEquals(0, rExit.nav.roundaboutAngle)
        assertEquals(2, rExit.nav.roundaboutExit)
        assertEquals(80, rExit.nav.distanceM)

        val offRamp = build(HudDemoScene.OFF_RAMP)
        assertEquals(8, offRamp.nav.tbtEv)
        assertEquals(2, offRamp.nav.tbtSide)
        assertEquals(4, offRamp.nav.lanes.size)

        val fork = build(HudDemoScene.FORK)
        assertEquals(9, fork.nav.tbtEv)
        assertEquals(1, fork.nav.tbtSide)
        assertEquals(5, fork.nav.lanes.size)

        // Verify reroute / guidance end clears TBT & lanes immediately
        val adapter = Gen5WTelemetryAdapter()
        val activeTel = TelemetryData(
            seq = 10L, speedKmh = 50, dir = TbtDirection.LEFT, distM = 120,
            camLimit = 60, camDistM = 0, camSection = false, receivedAtMs = 1000L,
            lanes = listOf(LaneInfo(listOf("LEFT"), true)), tbtEv = 4
        )
        val sActive = adapter.adapt(activeTel, null, null, 1100L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.NAVIGATION_TBT, sActive.mode)
        assertEquals(1, sActive.nav.lanes.size)

        val clearedTel = activeTel.copy(seq = 11L, dir = TbtDirection.NONE, distM = 0, tbtEv = 0, lanes = emptyList())
        val sCleared = adapter.adapt(clearedTel, null, null, 1200L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.FREE_DRIVE, sCleared.mode)
        assertFalse(sCleared.nav.hasActiveGuidance)
        assertTrue(sCleared.nav.lanes.isEmpty())
    }

    @Test
    fun maneuverResolver_coversAllAaEventsAndFacilityExceptions() {
        assertEquals(HudManeuverKind.DEPART, ManeuverResolver.resolveKind(1, 3, TbtDirection.NONE))
        assertEquals(HudManeuverKind.STRAIGHT, ManeuverResolver.resolveKind(2, 3, TbtDirection.NONE))
        assertEquals(HudManeuverKind.SLIGHT_LEFT, ManeuverResolver.resolveKind(3, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.TURN_RIGHT, ManeuverResolver.resolveKind(4, 2, TbtDirection.NONE))
        assertEquals(HudManeuverKind.SHARP_LEFT, ManeuverResolver.resolveKind(5, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.SHARP_RIGHT, ManeuverResolver.resolveKind(5, 2, TbtDirection.NONE))
        assertEquals(HudManeuverKind.UTURN_LEFT, ManeuverResolver.resolveKind(6, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.UTURN_RIGHT, ManeuverResolver.resolveKind(6, 2, TbtDirection.NONE))
        assertEquals(HudManeuverKind.ON_RAMP_RIGHT, ManeuverResolver.resolveKind(7, 2, TbtDirection.NONE))
        assertEquals(HudManeuverKind.OFF_RAMP_LEFT, ManeuverResolver.resolveKind(8, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.FORK_RIGHT, ManeuverResolver.resolveKind(9, 2, TbtDirection.NONE))
        assertEquals(HudManeuverKind.MERGE_LEFT, ManeuverResolver.resolveKind(10, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.MERGE_CENTER, ManeuverResolver.resolveKind(10, 3, TbtDirection.NONE))
        assertEquals(HudManeuverKind.ROUNDABOUT_ENTER, ManeuverResolver.resolveKind(11, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.ROUNDABOUT_EXIT, ManeuverResolver.resolveKind(12, 2, TbtDirection.NONE))
        assertEquals(HudManeuverKind.ROUNDABOUT_ENTER_AND_EXIT, ManeuverResolver.resolveKind(13, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.STRAIGHT, ManeuverResolver.resolveKind(14, 3, TbtDirection.NONE))
        assertEquals(HudManeuverKind.FERRY_BOAT, ManeuverResolver.resolveKind(16, 3, TbtDirection.NONE))
        assertEquals(HudManeuverKind.FERRY_TRAIN, ManeuverResolver.resolveKind(17, 3, TbtDirection.NONE))
        assertEquals(HudManeuverKind.DEST_STRAIGHT, ManeuverResolver.resolveKind(19, 3, TbtDirection.NONE))
        assertEquals(HudManeuverKind.DEST_LEFT, ManeuverResolver.resolveKind(19, 1, TbtDirection.NONE))
        assertEquals(HudManeuverKind.DEST_RIGHT, ManeuverResolver.resolveKind(19, 2, TbtDirection.NONE))
        // Future unknown event falls back safely
        assertEquals(HudManeuverKind.TURN_LEFT, ManeuverResolver.resolveKind(99, 1, TbtDirection.LEFT))
        assertEquals(HudManeuverKind.FERRY_TRAIN, ManeuverResolver.resolveKind(0, 0, TbtDirection.parse("FERRY_TRAIN")))

        // Facility tags & negative-context rejection
        assertEquals(HudFacilityTag.RAIL_CROSSING, ManeuverResolver.resolveFacility(0, "경부선 철길건널목"))
        assertEquals(HudFacilityTag.TOLLGATE, ManeuverResolver.resolveFacility(178, ""))
        assertEquals(HudFacilityTag.TOLLGATE, ManeuverResolver.resolveFacility(0, "서울 요금소"))
        assertEquals(HudFacilityTag.UNDERPASS, ManeuverResolver.resolveFacility(46, "과천"))
        assertEquals(HudFacilityTag.OVERPASS, ManeuverResolver.resolveFacility(44, "성수"))
        assertEquals(HudFacilityTag.TUNNEL, ManeuverResolver.resolveFacility(0, "남산1호터널"))
        assertEquals(HudFacilityTag.REST_AREA, ManeuverResolver.resolveFacility(0, "만남의광장 휴게소"))
        assertEquals(HudFacilityTag.NONE, ManeuverResolver.resolveFacility(0, "철길건널목 지나 우회전"))
        assertEquals(HudFacilityTag.NONE, ManeuverResolver.resolveFacility(0, "톨게이트 방면"))

        // Primary icon promotion only when straight-ish; turn arrow preserved otherwise
        val railStraight = ManeuverResolver.resolve(TbtNavInfo(direction = TbtDirection.STRAIGHT, tbtEv = 14, crossroadName = "철길건널목"))
        assertTrue(railStraight.useFacilityAsPrimaryIcon)
        assertTrue(railStraight.isCautionAccent)
        assertEquals("철길건널목", railStraight.badgeText)

        val tunnelRight = ManeuverResolver.resolve(TbtNavInfo(direction = TbtDirection.RIGHT, tbtEv = 4, tbtSide = 2, crossroadName = "남산터널"))
        assertFalse(tunnelRight.useFacilityAsPrimaryIcon)
        assertEquals(HudManeuverKind.TURN_RIGHT, tunnelRight.kind)
        assertEquals("터널", tunnelRight.badgeText)

        val ferryTrain = ManeuverResolver.resolve(TbtNavInfo(direction = TbtDirection.FERRY_TRAIN, tbtEv = 17, crossroadName = "차량수송열차"))
        assertEquals("열차 페리", ferryTrain.badgeText)
        assertFalse(ferryTrain.useFacilityAsPrimaryIcon)
    }

    @Test
    fun packetParser_parsesRemoteHudConfigAndIgnoresMissingOrZeroVersion() {
        val withCfg = """{"type":"telemetry","seq":42,"speed_kmh":60,"dir":"NONE","dist_m":0,"cfg":{"v":3,"mh":0,"mv":1,"dn":2,"nb":70,"tf":0,"hbm":1,"cam":1,"film":1,"ttc":60}}"""
        val parsed = PacketParser.parseTelemetry(withCfg, 1000L)
        assertNotNull(parsed)
        val cfg = parsed!!.remoteConfig
        assertNotNull(cfg)
        assertEquals(3, cfg!!.version)
        assertEquals(false, cfg.mirrorH)
        assertEquals(true, cfg.mirrorV)
        assertEquals(2, cfg.dayNightMode)
        assertEquals(70, cfg.nightBrightnessPct)
        assertEquals(false, cfg.tunnelFast)
        assertEquals(true, cfg.dayHbm)
        assertEquals(true, cfg.cameraViewMode)
        assertEquals(true, cfg.filmAttachMode)
        assertEquals(60, cfg.tbtTtcSec)

        val lowNb = """{"type":"telemetry","seq":45,"speed_kmh":60,"dir":"NONE","dist_m":0,"cfg":{"v":4,"nb":15,"film":0,"ttc":30}}"""
        val pLowNb = PacketParser.parseTelemetry(lowNb, 1020L)
        assertNotNull(pLowNb?.remoteConfig)
        assertEquals(30, pLowNb!!.remoteConfig!!.nightBrightnessPct)
        assertEquals(false, pLowNb.remoteConfig!!.filmAttachMode)
        assertEquals(30, pLowNb.remoteConfig!!.tbtTtcSec)

        val withoutCfg = """{"type":"telemetry","seq":43,"speed_kmh":60,"dir":"NONE","dist_m":0}"""
        val pNoCfg = PacketParser.parseTelemetry(withoutCfg, 1050L)
        assertNotNull(pNoCfg)
        assertEquals(null, pNoCfg!!.remoteConfig)

        val zeroVer = """{"type":"telemetry","seq":44,"speed_kmh":60,"dir":"NONE","dist_m":0,"cfg":{"v":0,"mh":1}}"""
        val pZero = PacketParser.parseTelemetry(zeroVer, 1100L)
        assertNotNull(pZero)
        assertEquals(null, pZero!!.remoteConfig)
    }

    @Test
    fun telemetryAdapter_preservesFreeDriveLanesAndFilmAttachMode() {
        val adapter = Gen5WTelemetryAdapter()
        val aheadLanes = listOf(
            LaneInfo(listOf("STRAIGHT"), true),
            LaneInfo(listOf("RIGHT"), false)
        )
        val freeDriveTel = TelemetryData(
            seq = 100L, speedKmh = 48, dir = TbtDirection.NONE, distM = 0,
            camLimit = 50, camDistM = 0, camSection = false, receivedAtMs = 1000L,
            lanes = aheadLanes, tbtEv = 0
        )
        val state = adapter.adapt(
            freeDriveTel, null, null, 1100L, 0f, false, false, 0f, 0f,
            nightBrightnessRatio = 0.50f, filmAttachMode = true
        )
        assertEquals(HudScreenMode.FREE_DRIVE, state.mode)
        assertTrue(state.freeDriveLanes.isEmpty())
        assertTrue(state.nav.lanes.isEmpty())
        assertTrue(state.filmAttachMode)
        assertEquals(0.50f, state.nightBrightnessRatio, 0.001f)
    }

    @Test
    fun telemetryAdapter_ignoresInvalidTbtEventsDuringFreeDrive() {
        val adapter = Gen5WTelemetryAdapter()
        val strayTel = TelemetryData(
            seq = 10L, speedKmh = 42, dir = TbtDirection.NONE, distM = 0,
            camLimit = 50, camDistM = 0, camSection = false, receivedAtMs = 1000L,
            lanes = listOf(LaneInfo(listOf("STRAIGHT"), true)),
            tbtEv = 15 // Non-guidance AA enum
        )
        val st15 = adapter.adapt(strayTel, null, null, 1100L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.FREE_DRIVE, st15.mode)
        assertTrue(st15.nav.lanes.isEmpty())

        val st18 = adapter.adapt(strayTel.copy(seq = 11L, tbtEv = 18), null, null, 1200L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.FREE_DRIVE, st18.mode)
        assertFalse(st18.nav.hasActiveGuidance)
    }

    @Test
    fun lanePresetMatcher_matchesCarpetsRampsForksAndProximityStages() {
        // Regular 4-lane turn -> 2.5D perspective carpet
        val turnNav = TbtNavInfo(
            direction = TbtDirection.LEFT,
            distanceM = 300,
            lanes = listOf(
                LaneInfo(listOf("LEFT"), true),
                LaneInfo(listOf("LEFT"), true),
                LaneInfo(listOf("STRAIGHT"), false),
                LaneInfo(listOf("STRAIGHT"), false)
            ),
            tbtEv = 4,
            tbtSide = 1
        )
        val turnPlan = LanePresetMatcher.match(turnNav, ManeuverResolver.resolve(turnNav))
        assertEquals(LaneVisualPreset.PERSPECTIVE_CARPET, turnPlan.preset)
        assertEquals(listOf(0, 1), turnPlan.activeLaneIndices)
        assertEquals(1, turnPlan.exitStage)
        assertFalse(turnPlan.isImminentAmber)

        // OFF_RAMP_RIGHT + right recommended lane -> EXIT_RIGHT_CURVE
        val offRightNav = TbtNavInfo(
            direction = TbtDirection.SLIGHT_RIGHT,
            distanceM = 180,
            lanes = listOf(
                LaneInfo(listOf("STRAIGHT"), false),
                LaneInfo(listOf("STRAIGHT"), false),
                LaneInfo(listOf("STRAIGHT"), false),
                LaneInfo(listOf("SLIGHT_RIGHT"), true)
            ),
            tbtEv = 8,
            tbtSide = 2
        )
        val offRightPlan = LanePresetMatcher.match(offRightNav, ManeuverResolver.resolve(offRightNav))
        assertEquals(LaneVisualPreset.EXIT_RIGHT_CURVE, offRightPlan.preset)
        assertEquals(2, offRightPlan.exitStage)
        assertTrue(offRightPlan.isImminentAmber)

        // FORK_LEFT + left recommended lane -> EXIT_LEFT_CURVE at <=50m stage 3
        val forkLeftNav = TbtNavInfo(
            direction = TbtDirection.SLIGHT_LEFT,
            distanceM = 40,
            lanes = listOf(
                LaneInfo(listOf("SLIGHT_LEFT"), true),
                LaneInfo(listOf("STRAIGHT"), false),
                LaneInfo(listOf("STRAIGHT"), false)
            ),
            tbtEv = 9,
            tbtSide = 1
        )
        val forkLeftPlan = LanePresetMatcher.match(forkLeftNav, ManeuverResolver.resolve(forkLeftNav))
        assertEquals(LaneVisualPreset.EXIT_LEFT_CURVE, forkLeftPlan.preset)
        assertEquals(3, forkLeftPlan.exitStage)
        assertEquals(1.0f, forkLeftPlan.progressFraction, 0.001f)
        assertTrue(forkLeftPlan.isImminentAmber)

        // Proximity gating: hide lanes/branch presets far from intersection (>500m or 0m)
        assertFalse(LanePresetMatcher.shouldShow(turnNav.copy(distanceM = 0), ManeuverResolver.resolve(turnNav)))
        assertFalse(LanePresetMatcher.shouldShow(turnNav.copy(distanceM = 600), ManeuverResolver.resolve(turnNav)))
        assertTrue(LanePresetMatcher.shouldShow(turnNav.copy(distanceM = 450), ManeuverResolver.resolve(turnNav)))

        // Between 401..500m: show perspective carpet preview (no curved exit preset yet)
        val farOffRamp = offRightNav.copy(distanceM = 450)
        assertTrue(LanePresetMatcher.shouldShow(farOffRamp, ManeuverResolver.resolve(farOffRamp)))
        assertEquals(LaneVisualPreset.PERSPECTIVE_CARPET, LanePresetMatcher.match(farOffRamp, ManeuverResolver.resolve(farOffRamp)).preset)

        // OFF_RAMP without lane data: hidden at 450m, visible at 350m
        val noLaneOffRamp = offRightNav.copy(lanes = emptyList(), distanceM = 450)
        assertFalse(LanePresetMatcher.shouldShow(noLaneOffRamp, ManeuverResolver.resolve(noLaneOffRamp)))
        assertTrue(LanePresetMatcher.shouldShow(noLaneOffRamp.copy(distanceM = 350), ManeuverResolver.resolve(noLaneOffRamp.copy(distanceM = 350))))

        // Proximity progression monotonic: 500m < 300m < 150m < 40m
        val p500 = LanePresetMatcher.computeExitProximity(500)
        val p300 = LanePresetMatcher.computeExitProximity(300)
        val p150 = LanePresetMatcher.computeExitProximity(150)
        val p40 = LanePresetMatcher.computeExitProximity(40)
        assertTrue(p500.second < p300.second && p300.second < p150.second && p150.second < p40.second)
        assertFalse(p300.third)
        assertTrue(p150.third)
        assertTrue(p40.third)
    }

    @Test
    fun roadGuideColorResolver_andAutoFitTextSize_workAccurately() {
        // Explicit tokens take priority
        assertEquals(RoadGuideColor.PINK, RoadGuideColorResolver.resolve("PINK", "양재IC"))
        assertEquals(RoadGuideColor.SKY, RoadGuideColorResolver.resolve("cyan", ""))
        assertEquals(RoadGuideColor.GREEN, RoadGuideColorResolver.resolve("GREEN", ""))
        assertEquals(RoadGuideColor.ORANGE, RoadGuideColorResolver.resolve("orange", ""))
        assertEquals(RoadGuideColor.YELLOW, RoadGuideColorResolver.resolve("YELLOW", ""))

        // Korean text keywords
        assertEquals(RoadGuideColor.PINK, RoadGuideColorResolver.resolve("", "양재IC 방면 (분홍색 유도선)"))
        assertEquals(RoadGuideColor.SKY, RoadGuideColorResolver.resolve("", "과천대로 분기 하늘색 유도선"))
        assertEquals(RoadGuideColor.GREEN, RoadGuideColorResolver.resolve("", "연두색 주행선 진입"))
        assertEquals(RoadGuideColor.GREEN, RoadGuideColorResolver.resolve("", "녹색 유도선"))

        // Prevent false positives on regular place names
        assertEquals(RoadGuideColor.NONE, RoadGuideColorResolver.resolve("", "청계천로"))
        assertEquals(RoadGuideColor.NONE, RoadGuideColorResolver.resolve("", "청담대교 방면"))
        assertEquals(RoadGuideColor.NONE, RoadGuideColorResolver.resolve("", "녹번역 사거리"))
        assertEquals(RoadGuideColor.NONE, RoadGuideColorResolver.resolve("", "하늘공원 입구"))

        // LanePresetMatcher carries guideColor
        val pinkOffRamp = TbtNavInfo(
            direction = TbtDirection.SLIGHT_RIGHT,
            distanceM = 240,
            crossroadName = "양재IC 방면 (분홍색 유도선)",
            tbtEv = 8,
            tbtSide = 2
        )
        assertEquals(
            RoadGuideColor.PINK,
            LanePresetMatcher.match(pinkOffRamp, ManeuverResolver.resolve(pinkOffRamp)).guideColor
        )

        // Auto-fit text sizing without ellipsis
        assertEquals(27f, HudRenderers.computeAutoFitTextSize(150f, 200f, 27f, 13.5f), 0.01f)
        assertEquals(18f, HudRenderers.computeAutoFitTextSize(300f, 200f, 27f, 13.5f), 0.01f)
        assertEquals(13.5f, HudRenderers.computeAutoFitTextSize(900f, 200f, 27f, 13.5f), 0.01f)

        // Anamorphic ratio presets & even-px stroke snapping
        assertEquals(1.00f, HudPrefs.snapAnamorphicRatio(1.0f), 0.001f)
        assertEquals(1.20f, HudPrefs.snapAnamorphicRatio(1.18f), 0.001f)
        assertEquals(1.25f, HudPrefs.snapAnamorphicRatio(1.26f), 0.001f)
        assertEquals("1.20x (6:5)", HudPrefs.formatAnamorphicLabel(1.20f))
        assertEquals("1.25x (5:4)", HudPrefs.formatAnamorphicLabel(1.25f))
        assertEquals(2f, HudRenderers.snapStrokePx(1.1f, 2), 0.01f)
        assertEquals(4f, HudRenderers.snapStrokePx(4.3f, 2), 0.01f)
        assertEquals(6f, HudRenderers.snapStrokePx(5.5f, 4), 0.01f)
    }

    @Test
    fun telemetryAdapter_keepsMediaPopupVisibleWhileSameSongPlays() {
        val adapter = Gen5WTelemetryAdapter()
        val tel = TelemetryData(
            seq = 1L, speedKmh = 60, dir = TbtDirection.LEFT, distM = 200,
            camLimit = 60, camDistM = 0, camSection = false, receivedAtMs = 1000L
        )
        val media = MediaData(trackId = "t1", title = "Midnight Drive", artist = "Synthwave", artwork = null, fromCache = false, updatedAtMs = 1000L)
        adapter.onMediaUpdated(media, 1000L)
        val s1 = adapter.adapt(tel.copy(receivedAtMs = 1000L), media, null, 1000L, 0f, false, false, 0f, 0f)
        assertTrue(s1.mediaPopup.visible)
        assertEquals(1f, s1.mediaPopup.alpha, 0.01f)

        // Still visible after 30 seconds while song has not changed
        val sLater = adapter.adapt(tel.copy(seq = 2L, receivedAtMs = 31000L), media, null, 31000L, 0f, false, false, 0f, 0f)
        assertTrue(sLater.mediaPopup.visible)
        assertEquals("Midnight Drive", sLater.mediaPopup.title)
        assertEquals(1f, sLater.mediaPopup.alpha, 0.01f)
    }

    @Test
    fun renderers_tbtImminentHonorsSpeedBasedTtc30And60() {
        val (imm100At700, bar100At30) = HudRenderers.computeTbtImminent(100, 700, 30)
        assertTrue(imm100At700)
        assertTrue(bar100At30 >= 833)

        val (imm100At1200_30, _) = HudRenderers.computeTbtImminent(100, 1200, 30)
        assertFalse(imm100At1200_30)

        val (imm100At1200_60, bar100At60) = HudRenderers.computeTbtImminent(100, 1200, 60)
        assertTrue(imm100At1200_60)
        assertTrue(bar100At60 >= 1666)

        val (immStopAt80, barStop) = HudRenderers.computeTbtImminent(0, 80, 30)
        assertTrue(immStopAt80)
        assertEquals(300, barStop)
    }

    @Test
    fun designStyle_fromIdCycleRemoteParseAdapterAndBezierMath() {
        assertEquals(HudDesignStyle.CLASSIC, HudDesignStyle.fromId(0))
        assertEquals(HudDesignStyle.BMW_EDGE, HudDesignStyle.fromId(1))
        assertEquals(HudDesignStyle.GENESIS_SCULPT, HudDesignStyle.fromId(2))
        assertEquals(HudDesignStyle.MBUX_AR, HudDesignStyle.fromId(3))
        assertEquals(HudDesignStyle.CARPLAY_SOFT, HudDesignStyle.fromId(4))
        assertEquals(HudDesignStyle.GENESIS_SCULPT, HudDesignStyle.fromId(-1))
        assertEquals(HudDesignStyle.GENESIS_SCULPT, HudDesignStyle.fromId(99))
        for (st in HudDesignStyle.values()) {
            assertFalse(st.chipLabel.contains("시안"))
            assertFalse(st.displayName.contains("시안"))
            assertTrue(st.chipLabel.contains("모드"))
            assertTrue(st.displayName.contains("모드"))
        }

        // Full 5-step cycle: A(1) -> B(2) -> C(3) -> D(4) -> CLASSIC(0) -> A(1)
        assertEquals(HudDesignStyle.GENESIS_SCULPT, HudDesignStyle.BMW_EDGE.next())
        assertEquals(HudDesignStyle.MBUX_AR, HudDesignStyle.GENESIS_SCULPT.next())
        assertEquals(HudDesignStyle.CARPLAY_SOFT, HudDesignStyle.MBUX_AR.next())
        assertEquals(HudDesignStyle.CLASSIC, HudDesignStyle.CARPLAY_SOFT.next())
        assertEquals(HudDesignStyle.BMW_EDGE, HudDesignStyle.CLASSIC.next())

        // PacketParser remote design style parsing (ds)
        val ds3 = PacketParser.parseTelemetry(
            """{"type":"telemetry","seq":701,"speed_kmh":60,"dir":"NONE","dist_m":0,"cfg":{"v":5,"ds":3}}""",
            1000L
        )
        assertEquals(3, ds3?.remoteConfig?.designStyle)

        val dsClamp = PacketParser.parseTelemetry(
            """{"type":"telemetry","seq":702,"speed_kmh":60,"dir":"NONE","dist_m":0,"cfg":{"v":6,"ds":99}}""",
            1020L
        )
        assertEquals(4, dsClamp?.remoteConfig?.designStyle)

        val dsMissing = PacketParser.parseTelemetry(
            """{"type":"telemetry","seq":703,"speed_kmh":60,"dir":"NONE","dist_m":0,"cfg":{"v":7,"mh":1}}""",
            1040L
        )
        assertEquals(null, dsMissing?.remoteConfig?.designStyle)

        // Gen5WTelemetryAdapter propagates designStyle into HudUiState
        val adapter = Gen5WTelemetryAdapter()
        val tel = TelemetryData(
            seq = 1L, speedKmh = 40, dir = TbtDirection.NONE, distM = 0,
            camLimit = 50, camDistM = 0, camSection = false, receivedAtMs = 1000L
        )
        val state = adapter.adapt(
            tel, null, null, 1100L, 0f, false, false, 0f, 0f,
            designStyle = HudDesignStyle.MBUX_AR
        )
        assertEquals(HudDesignStyle.MBUX_AR, state.designStyle)

        // Pure Kotlin cubic Bezier helpers sanity checks
        assertEquals(10f, LaneGuidanceRenderer.evalCubic(10f, 20f, 50f, 100f, 0f), 0.001f)
        assertEquals(100f, LaneGuidanceRenderer.evalCubic(10f, 20f, 50f, 100f, 1f), 0.001f)
        // Straight upward curve: (0,100) -> (0,0) => tangent angle 0 deg
        assertEquals(0f, LaneGuidanceRenderer.evalCubicAngleDeg(0f, 100f, 0f, 66f, 0f, 33f, 0f, 0f, 0.5f), 0.01f)
        // Straight rightward curve: (0,0) -> (100,0) => tangent angle +90 deg
        assertEquals(90f, LaneGuidanceRenderer.evalCubicAngleDeg(0f, 0f, 33f, 0f, 66f, 0f, 100f, 0f, 0.5f), 0.01f)
        // Right-turning exit curve should have positive midpoint tangent angle
        val midAng = LaneGuidanceRenderer.evalCubicAngleDeg(0f, 100f, 5f, 55f, 30f, 30f, 80f, 25f, 0.5f)
        assertTrue(midAng in 15f..85f)
        assertTrue(LaneGuidanceRenderer.evalCubicDeriv(0f, 5f, 30f, 80f, 0.5f) > 0f)
    }

    @Test
    fun telemetryAdapter_constantSpeedCruiseKeepsUiStateEqualForDirtyCheck() {
        val adapter = Gen5WTelemetryAdapter()
        val t1 = TelemetryData(
            seq = 1L, speedKmh = 60, dir = TbtDirection.NONE, distM = 0,
            camLimit = 80, camDistM = 0, camSection = false, receivedAtMs = 1000L, gear = "D"
        )
        val s1 = adapter.adapt(t1, null, null, 1000L, 0f, false, false, 0f, 0f)
        val s2 = adapter.adapt(t1.copy(seq = 2L, receivedAtMs = 1200L), null, null, 1200L, 0f, false, false, 0f, 0f)
        val s3 = adapter.adapt(t1.copy(seq = 3L, receivedAtMs = 1400L), null, null, 1400L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.FREE_DRIVE, s1.mode)
        assertEquals(s1, s2)
        assertEquals(s2, s3)

        // Switching to P-gear exposes accumulated trip distance in TRIP_SUMMARY
        val pState = adapter.adapt(t1.copy(seq = 4L, gear = "P", speedKmh = 0, receivedAtMs = 1600L), null, null, 1600L, 0f, false, false, 0f, 0f)
        assertEquals(HudScreenMode.TRIP_SUMMARY, pState.mode)
        assertTrue(pState.tripSummary.distanceKm > 0f)
    }

    @Test
    fun luxuryDayPalettes_keepWhitePrimaryGreenMaxAndBlendToNight() {
        val resolved = ResolvedHudColors()
        val classic = HudColorPalette.dayTokensForStyle(HudDesignStyle.CLASSIC)
        assertEquals(HudColorPalette.DAY, classic)
        assertEquals(0xFFFF5E1A.toInt(), HudColorPalette.DAY_BMW_TIFFANY.cautionAmber)
        assertEquals(0xFFFF5E1A.toInt(), HudColorPalette.DAY_MBUX_BOTTEGA.cautionAmber)
        assertEquals(0xFFFF5E1A.toInt(), HudColorPalette.NIGHT_BMW_ORANGE_BASE.primary)

        for (style in HudDesignStyle.values()) {
            val tokens = HudColorPalette.dayTokensForStyle(style)
            assertEquals(0xFF000000.toInt(), tokens.background)
            assertEquals(0xFFFFFFFF.toInt(), tokens.primary)
            val greenChannel = (tokens.activeGreen ushr 8) and 0xFF
            assertEquals(0xFF, greenChannel)
            if (style != HudDesignStyle.CLASSIC) {
                assertTrue(tokens.accent != classic.accent)
                assertTrue(tokens.dangerRed != classic.dangerRed)
            }
            resolved.applyBlend(0f, 0.70f, style)
            assertEquals(tokens.accent, resolved.accent)
            assertEquals(tokens.dangerRed, resolved.dangerRed)
            resolved.applyBlend(1f, 0.70f, style)
            assertEquals(HudColorPalette.NIGHT.primary, resolved.primary)
            assertEquals(HudColorPalette.NIGHT.accent, resolved.accent)
        }
    }

    @Test
    fun packetParser_parsesOptionalGpsSpeedKmh() {
        val withGps = PacketParser.parseTelemetry(
            """{"type":"telemetry","seq":801,"speed_kmh":60,"gps_kmh":64.5,"dir":"NONE","dist_m":0}""",
            1000L
        )
        assertNotNull(withGps)
        assertEquals(64.5f, withGps!!.gpsSpeedKmh!!, 0.01f)

        val noGps = PacketParser.parseTelemetry(
            """{"type":"telemetry","seq":802,"speed_kmh":60,"dir":"NONE","dist_m":0}""",
            1200L
        )
        assertNotNull(noGps)
        assertEquals(null, noGps!!.gpsSpeedKmh)
    }

    @Test
    fun sectionSpeedTracker_prefersGpsFallsBackOnTunnelResetsAtGateAndKeepsDirtyCheck() {
        val tracker = SectionSpeedTracker()

        // 10s at GPS 80 km/h + 10s at GPS 100 km/h (vehicle reads lower 76/95 -> GPS must win)
        var t = 0L
        tracker.update(t, true, 90, 4000, 0, 80f, 76, GearState.D)
        assertTrue(tracker.usedGps)
        repeat(10) {
            t += 1000L
            tracker.update(t, true, 90, 4000 - (it + 1) * 20, 0, 80f, 76, GearState.D)
        }
        repeat(10) {
            t += 1000L
            val spd = if (it == 0) 100f else 100f
            tracker.update(t, true, 90, 3800 - (it + 1) * 25, 0, spd, 95, GearState.D)
        }
        val avgBeforeTunnel = tracker.update(t, true, 90, 3500, 0, 100f, 95, GearState.D)
        assertTrue("Expected ~90 km/h avg, got $avgBeforeTunnel", avgBeforeTunnel in 89..91)

        // Tunnel fallback when GPS disappears
        t += 1000L
        val avgInTunnel = tracker.update(t, true, 90, 3400, 0, null, 88, GearState.D)
        assertFalse(tracker.usedGps)
        assertTrue(avgInTunnel in 88..91)

        // Brief 1s dropout hides display (returns 0) but keeps accumulator alive
        assertEquals(0, tracker.update(t + 1000L, false, 90, 3300, 0, 90f, 88, GearState.D))
        val resumed = tracker.update(t + 2000L, true, 90, 3200, 0, 90f, 88, GearState.D)
        assertTrue(resumed in 88..91)

        // Passing start gate (dist jumps 40m -> 4200m) resets average cleanly
        tracker.update(t + 3000L, true, 90, 40, 0, 90f, 88, GearState.D)
        val afterGate = tracker.update(t + 4000L, true, 90, 4200, 0, 62f, 60, GearState.D)
        assertEquals(62, afterGate)

        // Long exit (>4s) resets completely
        assertEquals(0, tracker.update(t + 5000L, false, 0, 0, 0, 70f, 68, GearState.D))
        assertEquals(0, tracker.update(t + 10000L, false, 0, 0, 0, 70f, 68, GearState.D))
        assertEquals(70, tracker.update(t + 11000L, true, 80, 3000, 0, 70f, 68, GearState.D))

        // Gen5WTelemetryAdapter keeps HudUiState equal during constant-speed section cruise (Dirty Check)
        val adapter = Gen5WTelemetryAdapter()
        val tel = TelemetryData(
            seq = 1L, speedKmh = 76, gpsSpeedKmh = 80f, dir = TbtDirection.NONE, distM = 0,
            camLimit = 90, camDistM = 3000, camSection = true, receivedAtMs = 1000L, gear = "D"
        )
        val s1 = adapter.adapt(tel, null, null, 1000L, 0f, false, false, 0f, 0f)
        val s2 = adapter.adapt(tel.copy(seq = 2L, receivedAtMs = 1200L), null, null, 1200L, 0f, false, false, 0f, 0f)
        assertEquals(80, s1.camera.sectionAvgKmh)
        assertEquals(s1, s2)
    }
}
