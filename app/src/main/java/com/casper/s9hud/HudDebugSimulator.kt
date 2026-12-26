package com.casper.s9hud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader

enum class HudDemoScene(val label: String) {
    LIVE("LIVE"),
    SCENE_1_FREE_DRIVE("1.자유주행"),
    SCENE_2_TBT_NAV("2.길안내"),
    SCENE_3_NIGHT_ALERTS("3.야간경고"),
    SCENE_4_PDW_REVERSE("4.PDW후진"),
    SCENE_5_TRIP_SUMMARY("5.P단요약"),
    ROUNDABOUT_ANGLE("회전:각도"),
    ROUNDABOUT_EXIT("회전:출구"),
    OFF_RAMP("진출로"),
    OFF_RAMP_50M("진출:50m"),
    FORK("분기점"),
    SHARP_TURN("급회전"),
    MERGE("합류"),
    FERRY_TRAIN("열차페리"),
    FERRY_BOAT("선박페리"),
    RAIL_CROSSING("철길"),
    TOLLGATE("톨게이트"),
    UNDERPASS("지하차도"),
    DEST_RIGHT("도착:우")
}

/**
 * Generates deterministic mock HudUiState presets matching the 5 uploaded reference mockups
 * verbatim, plus on-the-fly overlay toggles (BCW, Turn Signal, Overspeed, Media, Incoming Call).
 */
object HudDebugSimulator {

    private var cachedSampleArtwork: Bitmap? = null

    fun buildSceneState(
        scene: HudDemoScene,
        baseNightBlend: Float,
        mirrorHorizontal: Boolean,
        mirrorVertical: Boolean,
        pixelShiftX: Float,
        pixelShiftY: Float,
        bcwOverride: Boolean,
        turnSignalOverride: TurnSignalState,
        overspeedOverride: Boolean,
        mediaPopupOverride: Boolean,
        mediaPopupAlpha: Float,
        callPopupOverride: Boolean,
        callPopupAlpha: Float,
        tripSummaryAlpha: Float,
        tripExpiredToStandby: Boolean
    ): HudUiState {
        val sampleArt = getOrCreateSampleArtwork()
        val effectiveNight = if (scene == HudDemoScene.SCENE_3_NIGHT_ALERTS) 1.0f else baseNightBlend

        val base = when (scene) {
            HudDemoScene.LIVE,
            HudDemoScene.SCENE_1_FREE_DRIVE -> HudUiState(
                mode = HudScreenMode.FREE_DRIVE,
                gear = GearState.D,
                speedKmh = 76,
                camera = SpeedCameraInfo(limitKmh = 80, distM = 450, isSection = false),
                roadName = "47번 국도",
                adminArea = "과천 문원동",
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 80, lfaActive = true),
                ev = EvStatusInfo(
                    batteryPct = 78,
                    rangeKm = 245,
                    regenLevel = 2,
                    isIPedal = false,
                    autoHold = AutoHoldState.ACTIVE
                ),
                isDebugSimulation = true
            )

            HudDemoScene.SCENE_2_TBT_NAV -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 58,
                camera = SpeedCameraInfo(limitKmh = 60, distM = 480, isSection = true, sectionAvgKmh = 56),
                roadName = "현충로",
                adminArea = "동작구 흑석동",
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 60, lfaActive = true),
                ev = EvStatusInfo(
                    batteryPct = 78,
                    rangeKm = 245,
                    regenLevel = 2,
                    isIPedal = false,
                    autoHold = AutoHoldState.STANDBY
                ),
                nav = TbtNavInfo(
                    direction = TbtDirection.LEFT,
                    distanceM = 300,
                    nextDir = TbtDirection.RIGHT,
                    nextDistM = 520,
                    crossroadName = "흑석사거리",
                    lanes = listOf(
                        LaneInfo(listOf("LEFT"), true),
                        LaneInfo(listOf("LEFT"), true),
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("STRAIGHT"), false)
                    ),
                    etaText = "14:25",
                    totalRemainDistM = 12400
                ),
                isDebugSimulation = true
            )

            HudDemoScene.SCENE_3_NIGHT_ALERTS -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 72,
                camera = SpeedCameraInfo(limitKmh = 60, distM = 120, isSection = false),
                roadName = "현충로",
                adminArea = "동작구 흑석동",
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 70, lfaActive = true),
                ev = EvStatusInfo(
                    batteryPct = 74,
                    rangeKm = 232,
                    regenLevel = 2,
                    isIPedal = false,
                    autoHold = AutoHoldState.STANDBY
                ),
                nav = TbtNavInfo(
                    direction = TbtDirection.LEFT,
                    distanceM = 150,
                    crossroadName = "흑석사거리",
                    lanes = emptyList(),
                    etaText = "14:25",
                    totalRemainDistM = 12200
                ),
                bcw = BcwWarningState(leftActive = true, rightActive = false),
                turnSignal = TurnSignalState.LEFT,
                mediaPopup = MediaPopupState(
                    visible = true,
                    title = "Midnight Drive",
                    artist = "Synthwave Mix",
                    artwork = sampleArt,
                    alpha = mediaPopupAlpha.coerceIn(0f, 1f)
                ),
                isDebugSimulation = true
            )

            HudDemoScene.SCENE_4_PDW_REVERSE -> HudUiState(
                mode = HudScreenMode.PDW_PARKING,
                gear = GearState.R,
                speedKmh = 4,
                camera = SpeedCameraInfo(),
                ev = EvStatusInfo(
                    batteryPct = 78,
                    rangeKm = 245,
                    regenLevel = 2,
                    isIPedal = false,
                    autoHold = AutoHoldState.STANDBY
                ),
                pdw = PdwSensorState(
                    active = true,
                    frontLeft = PdwZoneLevel.NONE,
                    frontCenter = PdwZoneLevel.SAFE_GREEN,
                    frontRight = PdwZoneLevel.NONE,
                    rearLeft = PdwZoneLevel.DANGER_RED,
                    rearCenter = PdwZoneLevel.DANGER_RED,
                    rearRight = PdwZoneLevel.CAUTION_AMBER,
                    minDistanceCm = 35
                ),
                isDebugSimulation = true
            )

            HudDemoScene.SCENE_5_TRIP_SUMMARY -> HudUiState(
                mode = if (tripExpiredToStandby) HudScreenMode.STANDBY else HudScreenMode.TRIP_SUMMARY,
                gear = GearState.P,
                speedKmh = 0,
                ev = EvStatusInfo(batteryPct = 72, rangeKm = 226),
                tripSummary = TripSummaryState(
                    distanceKm = 18.4f,
                    durationMin = 34,
                    avgEfficiencyKmPerKwh = 6.8f,
                    consumedBatteryPct = 6,
                    remainingBatteryPct = 72,
                    remainingRangeKm = 226,
                    fadeAlpha = if (tripExpiredToStandby) 0f else tripSummaryAlpha.coerceIn(0f, 1f)
                ),
                isDebugSimulation = true
            )

            HudDemoScene.ROUNDABOUT_ANGLE -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 36,
                camera = SpeedCameraInfo(limitKmh = 50, distM = 280),
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 50, lfaActive = true),
                ev = EvStatusInfo(batteryPct = 78, rangeKm = 245, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.ROUNDABOUT,
                    distanceM = 220,
                    crossroadName = "과천청사 회전교차로",
                    tbtEv = 13,
                    tbtSide = 1,
                    roundaboutAngle = 270,
                    roundaboutExit = 0,
                    etaText = "14:32",
                    totalRemainDistM = 6400
                ),
                isDebugSimulation = true
            )

            HudDemoScene.ROUNDABOUT_EXIT -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 28,
                camera = SpeedCameraInfo(limitKmh = 30, distM = 140),
                adas = AdasInfo(sccActive = false, sccSetSpeedKmh = 0, lfaActive = true),
                ev = EvStatusInfo(batteryPct = 77, rangeKm = 242, regenLevel = 3),
                nav = TbtNavInfo(
                    direction = TbtDirection.ROUNDABOUT,
                    distanceM = 80,
                    crossroadName = "시청앞 회전교차로",
                    tbtEv = 13,
                    tbtSide = 1,
                    roundaboutAngle = 0,
                    roundaboutExit = 2,
                    etaText = "14:35",
                    totalRemainDistM = 3100
                ),
                isDebugSimulation = true
            )

            HudDemoScene.OFF_RAMP -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 82,
                camera = SpeedCameraInfo(limitKmh = 100, distM = 450),
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 90, lfaActive = true),
                ev = EvStatusInfo(batteryPct = 75, rangeKm = 236, regenLevel = 1),
                nav = TbtNavInfo(
                    direction = TbtDirection.SLIGHT_RIGHT,
                    distanceM = 260,
                    nextDir = TbtDirection.RIGHT,
                    nextDistM = 480,
                    crossroadName = "양재IC 방면 (분홍색 유도선)",
                    tbtEv = 8,
                    tbtSide = 2,
                    guideColor = "PINK",
                    lanes = listOf(
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("SLIGHT_RIGHT"), true)
                    ),
                    etaText = "14:40",
                    totalRemainDistM = 14200
                ),
                isDebugSimulation = true
            )

            HudDemoScene.OFF_RAMP_50M -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 68,
                camera = SpeedCameraInfo(limitKmh = 80, distM = 190),
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 70, lfaActive = true),
                ev = EvStatusInfo(batteryPct = 75, rangeKm = 236, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.SLIGHT_RIGHT,
                    distanceM = 40,
                    nextDir = TbtDirection.STRAIGHT,
                    nextDistM = 600,
                    crossroadName = "양재IC 진출 (녹색 유도선)",
                    tbtEv = 8,
                    tbtSide = 2,
                    guideColor = "GREEN",
                    lanes = listOf(
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("SLIGHT_RIGHT"), true)
                    ),
                    etaText = "14:40",
                    totalRemainDistM = 13900
                ),
                isDebugSimulation = true
            )

            HudDemoScene.FORK -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 64,
                camera = SpeedCameraInfo(limitKmh = 80, distM = 320),
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 70, lfaActive = true),
                ev = EvStatusInfo(batteryPct = 74, rangeKm = 233, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.SLIGHT_LEFT,
                    distanceM = 90,
                    nextDir = TbtDirection.SLIGHT_RIGHT,
                    nextDistM = 750,
                    crossroadName = "과천대로 분기 (하늘색 유도선)",
                    tbtEv = 9,
                    tbtSide = 1,
                    guideColor = "SKY",
                    lanes = listOf(
                        LaneInfo(listOf("SLIGHT_LEFT"), true),
                        LaneInfo(listOf("SLIGHT_LEFT"), true),
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("STRAIGHT"), false),
                        LaneInfo(listOf("RIGHT"), false)
                    ),
                    etaText = "14:43",
                    totalRemainDistM = 9800
                ),
                isDebugSimulation = true
            )

            HudDemoScene.SHARP_TURN -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 38,
                camera = SpeedCameraInfo(limitKmh = 40, distM = 180),
                ev = EvStatusInfo(batteryPct = 73, rangeKm = 229, regenLevel = 3),
                nav = TbtNavInfo(
                    direction = TbtDirection.SHARP_LEFT,
                    distanceM = 140,
                    crossroadName = "남산순환로",
                    tbtEv = 5,
                    tbtSide = 1,
                    etaText = "14:45",
                    totalRemainDistM = 4200
                ),
                isDebugSimulation = true
            )

            HudDemoScene.MERGE -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 66,
                camera = SpeedCameraInfo(limitKmh = 80, distM = 350),
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 80, lfaActive = true),
                ev = EvStatusInfo(batteryPct = 73, rangeKm = 228, regenLevel = 1),
                nav = TbtNavInfo(
                    direction = TbtDirection.SLIGHT_LEFT,
                    distanceM = 180,
                    crossroadName = "강변북로 합류",
                    tbtEv = 10,
                    tbtSide = 1,
                    etaText = "14:47",
                    totalRemainDistM = 11200
                ),
                isDebugSimulation = true
            )

            HudDemoScene.FERRY_TRAIN -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 25,
                ev = EvStatusInfo(batteryPct = 72, rangeKm = 226, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.FERRY_TRAIN,
                    distanceM = 400,
                    crossroadName = "차량 수송 열차",
                    tbtEv = 17,
                    tbtSide = 3,
                    etaText = "15:10",
                    totalRemainDistM = 35000
                ),
                isDebugSimulation = true
            )

            HudDemoScene.FERRY_BOAT -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 20,
                ev = EvStatusInfo(batteryPct = 72, rangeKm = 225, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.FERRY_BOAT,
                    distanceM = 350,
                    crossroadName = "인천항 카페리",
                    tbtEv = 16,
                    tbtSide = 3,
                    etaText = "15:40",
                    totalRemainDistM = 18500
                ),
                isDebugSimulation = true
            )

            HudDemoScene.RAIL_CROSSING -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 30,
                camera = SpeedCameraInfo(limitKmh = 30, distM = 120),
                ev = EvStatusInfo(batteryPct = 71, rangeKm = 222, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.STRAIGHT,
                    distanceM = 120,
                    crossroadName = "경부선 철길건널목",
                    tbtEv = 14,
                    tbtSide = 3,
                    etaText = "14:52",
                    totalRemainDistM = 5800
                ),
                isDebugSimulation = true
            )

            HudDemoScene.TOLLGATE -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 68,
                camera = SpeedCameraInfo(limitKmh = 80, distM = 300),
                adas = AdasInfo(sccActive = true, sccSetSpeedKmh = 80, lfaActive = true),
                ev = EvStatusInfo(batteryPct = 70, rangeKm = 219, regenLevel = 1),
                nav = TbtNavInfo(
                    direction = TbtDirection.STRAIGHT,
                    distanceM = 300,
                    crossroadName = "서울 톨게이트",
                    tbtEv = 14,
                    tbtSide = 3,
                    tbtCode = 178,
                    etaText = "14:55",
                    totalRemainDistM = 21000
                ),
                isDebugSimulation = true
            )

            HudDemoScene.UNDERPASS -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 60,
                camera = SpeedCameraInfo(limitKmh = 60, distM = 200),
                ev = EvStatusInfo(batteryPct = 69, rangeKm = 217, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.STRAIGHT,
                    distanceM = 200,
                    crossroadName = "과천 지하차도",
                    tbtEv = 14,
                    tbtSide = 3,
                    tbtCode = 46,
                    etaText = "14:58",
                    totalRemainDistM = 8400
                ),
                isDebugSimulation = true
            )

            HudDemoScene.DEST_RIGHT -> HudUiState(
                mode = HudScreenMode.NAVIGATION_TBT,
                gear = GearState.D,
                speedKmh = 18,
                ev = EvStatusInfo(batteryPct = 68, rangeKm = 214, regenLevel = 2),
                nav = TbtNavInfo(
                    direction = TbtDirection.DEST,
                    distanceM = 30,
                    crossroadName = "목적지 우측",
                    tbtEv = 19,
                    tbtSide = 2,
                    etaText = "15:00",
                    totalRemainDistM = 30
                ),
                isDebugSimulation = true
            )
        }

        val speedFinal = if (overspeedOverride && base.mode != HudScreenMode.TRIP_SUMMARY && base.mode != HudScreenMode.STANDBY) {
            val lim = if (base.camera.limitKmh > 0) base.camera.limitKmh else 60
            lim + 12
        } else {
            base.speedKmh
        }
        val camFinal = if (overspeedOverride && base.camera.limitKmh <= 0) {
            base.camera.copy(limitKmh = 60, distM = 120)
        } else {
            base.camera
        }

        val bcwFinal = if (bcwOverride) {
            BcwWarningState(leftActive = true, rightActive = scene != HudDemoScene.SCENE_3_NIGHT_ALERTS)
        } else {
            base.bcw
        }

        val turnFinal = if (turnSignalOverride != TurnSignalState.OFF) {
            turnSignalOverride
        } else {
            base.turnSignal
        }

        val mediaFinal = if (mediaPopupOverride) {
            MediaPopupState(
                visible = true,
                title = "Midnight Drive",
                artist = "Synthwave Mix",
                artwork = sampleArt,
                alpha = mediaPopupAlpha.coerceIn(0f, 1f)
            )
        } else {
            base.mediaPopup
        }

        val callFinal = if (callPopupOverride) {
            IncomingCallState(
                visible = true,
                callerName = "홍길동",
                phoneNumber = "010-1234-5678",
                alpha = callPopupAlpha.coerceIn(0f, 1f)
            )
        } else {
            IncomingCallState()
        }

        return base.copy(
            speedKmh = speedFinal,
            camera = camFinal,
            bcw = bcwFinal,
            turnSignal = turnFinal,
            mediaPopup = mediaFinal,
            incomingCall = callFinal,
            isNightMode = effectiveNight >= 0.5f,
            nightBlend = effectiveNight,
            mirrorHorizontal = mirrorHorizontal,
            mirrorVertical = mirrorVertical,
            pixelShiftX = pixelShiftX,
            pixelShiftY = pixelShiftY,
            isLiveDataStale = false,
            isDebugSimulation = true
        )
    }

    private fun getOrCreateSampleArtwork(): Bitmap? {
        cachedSampleArtwork?.let { if (!it.isRecycled) return it }
        return try {
            val size = 128
            val s = size.toFloat()
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, s, s,
                    intArrayOf(Color.rgb(13, 28, 42), Color.rgb(34, 88, 112), Color.rgb(18, 34, 52)),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            c.drawRect(0f, 0f, s, s, bgPaint)

            // Smooth wave ribbons matching the Midnight Drive mockup thumbnail
            val wave1 = Path().apply {
                moveTo(0f, s * 0.62f)
                cubicTo(s * 0.30f, s * 0.35f, s * 0.65f, s * 0.85f, s, s * 0.42f)
                lineTo(s, s)
                lineTo(0f, s)
                close()
            }
            val wavePaint1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, s * 0.35f, s, s,
                    intArrayOf(0x9964D8CB.toInt(), 0x88154860.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            c.drawPath(wave1, wavePaint1)

            val wave2 = Path().apply {
                moveTo(0f, s * 0.46f)
                cubicTo(s * 0.35f, s * 0.72f, s * 0.65f, s * 0.25f, s, s * 0.58f)
            }
            val waveStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3.5f
                color = 0xAA80DEEA.toInt()
            }
            c.drawPath(wave2, waveStroke)

            cachedSampleArtwork = bmp
            bmp
        } catch (_: Throwable) {
            null
        }
    }
}
