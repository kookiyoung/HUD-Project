package com.casper.s9hud

import android.graphics.Bitmap

enum class HudScreenMode {
    FREE_DRIVE,
    NAVIGATION_TBT,
    PDW_PARKING,
    TRIP_SUMMARY,
    STANDBY
}

enum class GearState {
    P, R, N, D;

    companion object {
        fun parse(raw: String?): GearState {
            return when (raw?.trim()?.uppercase()) {
                "P", "PARK" -> P
                "R", "REVERSE" -> R
                "N", "NEUTRAL" -> N
                else -> D
            }
        }
    }
}

enum class AutoHoldState {
    OFF,
    STANDBY,
    ACTIVE;

    companion object {
        fun parse(raw: String?): AutoHoldState {
            return when (raw?.trim()?.uppercase()) {
                "ACTIVE", "ON", "HOLD", "1", "TRUE" -> ACTIVE
                "STANDBY", "READY", "WHITE", "2" -> STANDBY
                else -> OFF
            }
        }
    }
}

enum class TurnSignalState {
    OFF,
    LEFT,
    RIGHT,
    HAZARD;

    companion object {
        fun parse(raw: String?): TurnSignalState {
            return when (raw?.trim()?.uppercase()) {
                "LEFT", "L", "1" -> LEFT
                "RIGHT", "R", "2" -> RIGHT
                "HAZARD", "BOTH", "ALL", "3" -> HAZARD
                else -> OFF
            }
        }
    }
}

enum class PdwZoneLevel {
    NONE,
    SAFE_GREEN,
    CAUTION_AMBER,
    DANGER_RED;

    companion object {
        fun fromInt(v: Int): PdwZoneLevel {
            return when (v) {
                1 -> SAFE_GREEN
                2 -> CAUTION_AMBER
                3 -> DANGER_RED
                else -> NONE
            }
        }
    }
}

data class SpeedCameraInfo(
    val limitKmh: Int = 0,
    val distM: Int = 0,
    val isSection: Boolean = false,
    val sectionAvgKmh: Int = 0
)

data class AdasInfo(
    val sccActive: Boolean = false,
    val sccSetSpeedKmh: Int = 0,
    val lfaActive: Boolean = false
)

data class EvStatusInfo(
    val batteryPct: Int? = null,
    val rangeKm: Int? = null,
    val regenLevel: Int = 0,
    val isIPedal: Boolean = false,
    val autoHold: AutoHoldState = AutoHoldState.OFF
) {
    fun regenLabel(): String = if (isIPedal) "i-Pedal" else "Lv ${regenLevel.coerceIn(0, 3)}"
}

data class TbtNavInfo(
    val direction: TbtDirection = TbtDirection.NONE,
    val distanceM: Int = 0,
    val nextDir: TbtDirection = TbtDirection.NONE,
    val nextDistM: Int = 0,
    val thirdDir: TbtDirection = TbtDirection.NONE,
    val thirdDistM: Int = 0,
    val crossroadName: String = "",
    val lanes: List<LaneInfo> = emptyList(),
    val etaText: String = "",
    val totalRemainDistM: Int = 0,
    val tbtEv: Int = 0,
    val tbtSide: Int = 0,
    val roundaboutExit: Int = 0,
    val roundaboutAngle: Int = 0,
    val tbtCode: Int = 0,
    val guideColor: String = ""
) {
    val hasActiveGuidance: Boolean
        get() = direction != TbtDirection.NONE || ManeuverResolver.isGuidanceEvent(tbtEv)
}

data class BcwWarningState(
    val leftActive: Boolean = false,
    val rightActive: Boolean = false
) {
    val anyActive: Boolean
        get() = leftActive || rightActive
}

data class MediaPopupState(
    val visible: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val artwork: Bitmap? = null,
    val alpha: Float = 0f
)

data class IncomingCallState(
    val visible: Boolean = false,
    val callerName: String = "",
    val phoneNumber: String = "",
    val alpha: Float = 0f
)

/**
 * 6-zone ultrasonic PDW state:
 * [0]=Front-Left, [1]=Front-Center, [2]=Front-Right,
 * [3]=Rear-Left,  [4]=Rear-Center,  [5]=Rear-Right
 */
data class PdwSensorState(
    val active: Boolean = false,
    val frontLeft: PdwZoneLevel = PdwZoneLevel.NONE,
    val frontCenter: PdwZoneLevel = PdwZoneLevel.NONE,
    val frontRight: PdwZoneLevel = PdwZoneLevel.NONE,
    val rearLeft: PdwZoneLevel = PdwZoneLevel.NONE,
    val rearCenter: PdwZoneLevel = PdwZoneLevel.NONE,
    val rearRight: PdwZoneLevel = PdwZoneLevel.NONE,
    val minDistanceCm: Int = 0
) {
    fun zone(index: Int): PdwZoneLevel {
        return when (index) {
            0 -> frontLeft
            1 -> frontCenter
            2 -> frontRight
            3 -> rearLeft
            4 -> rearCenter
            5 -> rearRight
            else -> PdwZoneLevel.NONE
        }
    }

    companion object {
        fun fromZoneList(active: Boolean, zones: List<Int>, minCm: Int): PdwSensorState {
            return PdwSensorState(
                active = active,
                frontLeft = PdwZoneLevel.fromInt(zones.getOrElse(0) { 0 }),
                frontCenter = PdwZoneLevel.fromInt(zones.getOrElse(1) { 0 }),
                frontRight = PdwZoneLevel.fromInt(zones.getOrElse(2) { 0 }),
                rearLeft = PdwZoneLevel.fromInt(zones.getOrElse(3) { 0 }),
                rearCenter = PdwZoneLevel.fromInt(zones.getOrElse(4) { 0 }),
                rearRight = PdwZoneLevel.fromInt(zones.getOrElse(5) { 0 }),
                minDistanceCm = minCm.coerceAtLeast(0)
            )
        }
    }
}

data class TripSummaryState(
    val distanceKm: Float = 0f,
    val durationMin: Int = 0,
    val avgEfficiencyKmPerKwh: Float = 0f,
    val consumedBatteryPct: Int = 0,
    val remainingBatteryPct: Int = 0,
    val remainingRangeKm: Int = 0,
    val fadeAlpha: Float = 1f
)

/**
 * Single immutable UI state driving all 5 HUD scenes, overlays, and OLED display transforms.
 */
data class HudUiState(
    val mode: HudScreenMode = HudScreenMode.FREE_DRIVE,
    val gear: GearState = GearState.D,
    val speedKmh: Int = 0,
    val camera: SpeedCameraInfo = SpeedCameraInfo(),
    val roadName: String = "",
    val adminArea: String = "",
    val adas: AdasInfo = AdasInfo(),
    val ev: EvStatusInfo = EvStatusInfo(),
    val nav: TbtNavInfo = TbtNavInfo(),
    val freeDriveLanes: List<LaneInfo> = emptyList(),
    val bcw: BcwWarningState = BcwWarningState(),
    val turnSignal: TurnSignalState = TurnSignalState.OFF,
    val mediaPopup: MediaPopupState = MediaPopupState(),
    val incomingCall: IncomingCallState = IncomingCallState(),
    val pdw: PdwSensorState = PdwSensorState(),
    val tripSummary: TripSummaryState = TripSummaryState(),
    val isNightMode: Boolean = false,
    val nightBlend: Float = 0f,
    val nightBrightnessRatio: Float = HudColorPalette.DEFAULT_NIGHT_RATIO,
    val filmAttachMode: Boolean = false,
    val anamorphicRatio: Float = HudPrefs.RATIO_120,
    val designStyle: HudDesignStyle = HudDesignStyle.GENESIS_SCULPT,
    val tbtTtcSec: Int = 30,
    val mirrorHorizontal: Boolean = true,
    val mirrorVertical: Boolean = false,
    val pixelShiftX: Float = 0f,
    val pixelShiftY: Float = 0f,
    val isLiveDataStale: Boolean = false,
    val isDebugSimulation: Boolean = false
) {
    val isOverspeed: Boolean
        get() = camera.limitKmh > 0 && speedKmh > camera.limitKmh

    fun formattedRoadLocation(): String {
        val r = roadName.trim()
        val a = adminArea.trim()
        return when {
            r.isNotEmpty() && a.isNotEmpty() -> "$r · $a"
            r.isNotEmpty() -> r
            a.isNotEmpty() -> a
            else -> ""
        }
    }
}

// =========================================================================
// Phase 2 Reserved Extension Interfaces (No-op stubs only, zero external deps)
// =========================================================================

data class RoadLocationInfo(
    val roadName: String = "",
    val adminArea: String = ""
)

/**
 * Phase 2 extension hook for offline S9 OSM / administrative boundary SQLite + GPS matching
 * when Gen5W does not provide current road name / district during free drive.
 */
interface LocationInfoProvider {
    fun getCurrentRoadLocation(): RoadLocationInfo?
}

object NoOpLocationInfoProvider : LocationInfoProvider {
    override fun getCurrentRoadLocation(): RoadLocationInfo? = null
}

/**
 * Phase 2 extension hook for future camera/vision-based assistance (e.g., traffic light detection).
 * Structure only — intentionally not implemented in Phase 1.
 */
interface VisionAssistProvider {
    fun isReady(): Boolean = false
}

object NoOpVisionAssistProvider : VisionAssistProvider

// =========================================================================
// Gen5W Live Telemetry Adapter
// =========================================================================

/**
 * Converts existing Gen5W USB CDC-ACM TelemetryData / MediaData / ThermalPowerState into
 * a single immutable HudUiState with event-driven popup timers and P-gear 5s trip summary.
 */
class Gen5WTelemetryAdapter(
    private val locationProvider: LocationInfoProvider = NoOpLocationInfoProvider
) {
    private var lastGear: GearState = GearState.D
    private var tripSummaryStartMs: Long = -1L
    private var tripSummaryFinished: Boolean = false
    private var driveStartMs: Long = -1L
    private var driveStartBatteryPct: Int? = null
    private var integratedDistanceKm: Float = 0f
    private var lastSpeedSampleMs: Long = -1L
    private var lastTrackId: String = ""
    private var lastMediaPopupState: MediaPopupState = EMPTY_MEDIA_POPUP
    private var callPopupUntilMs: Long = -1L
    private var lastCallState: IncomingCallState = IncomingCallState()
    private val sectionSpeedTracker = SectionSpeedTracker()

    fun triggerIncomingCall(callerName: String, phoneNumber: String, nowMs: Long) {
        lastCallState = IncomingCallState(
            visible = true,
            callerName = callerName,
            phoneNumber = phoneNumber,
            alpha = 1f
        )
        callPopupUntilMs = nowMs + CALL_POPUP_DURATION_MS
    }

    fun onMediaUpdated(media: MediaData?, nowMs: Long) {
        if (media == null) return
        val hasContent = media.title.isNotBlank() || media.artist.isNotBlank() || media.artwork != null
        if (!hasContent) {
            lastTrackId = ""
            lastMediaPopupState = EMPTY_MEDIA_POPUP
            return
        }
        val sameTrack = media.trackId == lastTrackId
        lastTrackId = media.trackId
        lastMediaPopupState = MediaPopupState(
            visible = true,
            title = media.title,
            artist = media.artist,
            artwork = media.artwork ?: if (sameTrack) lastMediaPopupState.artwork else null,
            alpha = 1f
        )
    }

    fun adapt(
        telemetry: TelemetryData?,
        media: MediaData?,
        thermal: ThermalPowerState?,
        nowMs: Long,
        nightBlend: Float,
        mirrorHorizontal: Boolean,
        mirrorVertical: Boolean,
        pixelShiftX: Float,
        pixelShiftY: Float,
        staleTimeoutMs: Long = 3000L,
        nightBrightnessRatio: Float = HudColorPalette.DEFAULT_NIGHT_RATIO,
        filmAttachMode: Boolean = false,
        anamorphicRatio: Float = HudPrefs.RATIO_120,
        designStyle: HudDesignStyle = HudDesignStyle.GENESIS_SCULPT,
        tbtTtcSec: Int = 30
    ): HudUiState {
        val liveTel = if (telemetry != null && (nowMs - telemetry.receivedAtMs) <= staleTimeoutMs) telemetry else null
        val isStale = liveTel == null
        val gear = telemetry?.let { GearState.parse(it.gear) } ?: GearState.D
        val speed = liveTel?.speedKmh ?: 0

        // Track simple trip stats when driving in D/R/N
        if (liveTel != null) {
            if (gear != GearState.P) {
                if (driveStartMs < 0L) {
                    driveStartMs = nowMs
                    driveStartBatteryPct = liveTel.evBatteryPct
                    integratedDistanceKm = 0f
                }
                if (lastSpeedSampleMs > 0L) {
                    val dtHours = ((nowMs - lastSpeedSampleMs).coerceIn(0L, 2000L)) / 3_600_000f
                    integratedDistanceKm += speed * dtHours
                }
                lastSpeedSampleMs = nowMs
                tripSummaryStartMs = -1L
                tripSummaryFinished = false
            } else if (lastGear != GearState.P) {
                tripSummaryStartMs = nowMs
                tripSummaryFinished = false
                lastSpeedSampleMs = -1L
            }
            lastGear = gear
        }

        val pdwState = if (liveTel != null) {
            PdwSensorState.fromZoneList(
                active = liveTel.pdwActive,
                zones = liveTel.pdwZones,
                minCm = liveTel.pdwMinCm
            )
        } else {
            PdwSensorState()
        }

        val hasValidGuidance = liveTel != null &&
            (liveTel.dir != TbtDirection.NONE || ManeuverResolver.isGuidanceEvent(liveTel.tbtEv))
        val resolvedMode: HudScreenMode
        var summaryFadeAlpha = 1f
        if (gear == GearState.P && tripSummaryStartMs >= 0L && !tripSummaryFinished) {
            val elapsed = nowMs - tripSummaryStartMs
            if (elapsed >= TRIP_SUMMARY_DURATION_MS) {
                tripSummaryFinished = true
                resolvedMode = HudScreenMode.STANDBY
                summaryFadeAlpha = 0f
            } else {
                resolvedMode = HudScreenMode.TRIP_SUMMARY
                summaryFadeAlpha = computeFadeOutAlpha(elapsed, TRIP_SUMMARY_DURATION_MS, 700L)
            }
        } else if (gear == GearState.P && tripSummaryFinished) {
            resolvedMode = HudScreenMode.STANDBY
            summaryFadeAlpha = 0f
        } else if (gear == GearState.R || (speed <= 10 && pdwState.active)) {
            resolvedMode = HudScreenMode.PDW_PARKING
        } else if (hasValidGuidance) {
            resolvedMode = HudScreenMode.NAVIGATION_TBT
        } else {
            resolvedMode = HudScreenMode.FREE_DRIVE
        }

        val fallbackLoc = if (telemetry == null || (telemetry.roadName.isBlank() && telemetry.adminArea.isBlank())) {
            locationProvider.getCurrentRoadLocation()
        } else {
            null
        }
        val roadName = telemetry?.roadName?.takeIf { it.isNotBlank() } ?: fallbackLoc?.roadName.orEmpty()
        val adminArea = telemetry?.adminArea?.takeIf { it.isNotBlank() } ?: fallbackLoc?.adminArea.orEmpty()

        val mediaPopup = computeMediaPopup()
        val callPopup = computeIncomingCallPopup(nowMs)

        val curBatt = telemetry?.evBatteryPct
        val durationMin = if (driveStartMs > 0L) ((nowMs - driveStartMs) / 60_000L).toInt().coerceAtLeast(0) else 0
        val consumedPct = if (driveStartBatteryPct != null && curBatt != null) {
            (driveStartBatteryPct!! - curBatt).coerceAtLeast(0)
        } else {
            0
        }
        val avgEff = if (consumedPct > 0 && integratedDistanceKm > 0.1f) {
            // Casper Electric 49 kWh pack nominal approximation when Gen5W doesn't emit trip avg
            integratedDistanceKm / (consumedPct * 0.49f)
        } else {
            0f
        }

        val camIsSection = telemetry?.camSection ?: false
        val camLimit = telemetry?.camLimit ?: 0
        val camDistM = telemetry?.camDistM ?: 0
        val explicitSectionAvg = telemetry?.camSectionAvgKmh ?: 0
        val computedSectionAvg = if (liveTel != null) {
            sectionSpeedTracker.update(
                nowMs = nowMs,
                isSection = camIsSection,
                camLimit = camLimit,
                camDistM = camDistM,
                explicitAvgKmh = explicitSectionAvg,
                gpsSpeedKmh = liveTel.gpsSpeedKmh,
                calibratedSpeedKmh = speed,
                gear = gear
            )
        } else {
            sectionSpeedTracker.update(
                nowMs = nowMs,
                isSection = false,
                camLimit = camLimit,
                camDistM = camDistM,
                explicitAvgKmh = explicitSectionAvg,
                gpsSpeedKmh = null,
                calibratedSpeedKmh = 0,
                gear = gear
            )
        }

        return HudUiState(
            mode = resolvedMode,
            gear = gear,
            speedKmh = speed,
            camera = SpeedCameraInfo(
                limitKmh = camLimit,
                distM = camDistM,
                isSection = camIsSection,
                sectionAvgKmh = computedSectionAvg
            ),
            roadName = roadName,
            adminArea = adminArea,
            adas = AdasInfo(
                sccActive = telemetry?.sccActive ?: false,
                sccSetSpeedKmh = telemetry?.sccSetSpeed ?: 0,
                lfaActive = telemetry?.lfaActive ?: false
            ),
            ev = EvStatusInfo(
                batteryPct = curBatt,
                rangeKm = telemetry?.evRangeKm,
                regenLevel = telemetry?.regenLevel ?: 0,
                isIPedal = telemetry?.isIPedal ?: false,
                autoHold = telemetry?.let { AutoHoldState.parse(it.autoHold) } ?: AutoHoldState.OFF
            ),
            nav = if (resolvedMode == HudScreenMode.NAVIGATION_TBT && liveTel != null) {
                TbtNavInfo(
                    direction = liveTel.dir,
                    distanceM = liveTel.distM,
                    nextDir = liveTel.nextDir,
                    nextDistM = liveTel.nextDistM,
                    thirdDir = liveTel.thirdDir,
                    thirdDistM = liveTel.thirdDistM,
                    crossroadName = liveTel.tbtRoad.ifBlank { liveTel.crossroadName },
                    lanes = liveTel.lanes,
                    etaText = liveTel.etaText,
                    totalRemainDistM = liveTel.totalRemainDistM,
                    tbtEv = liveTel.tbtEv,
                    tbtSide = liveTel.tbtSide,
                    roundaboutExit = liveTel.tbtExit,
                    roundaboutAngle = liveTel.tbtAngle,
                    tbtCode = liveTel.tbtCode,
                    guideColor = liveTel.guideColor
                )
            } else {
                // Free drive / route ended / rerouting: clear TBT arrow & lanes immediately to prevent ghosting
                TbtNavInfo()
            },
            freeDriveLanes = emptyList(),
            bcw = BcwWarningState(
                leftActive = liveTel?.bcwLeft == true,
                rightActive = liveTel?.bcwRight == true
            ),
            turnSignal = if (liveTel == null) TurnSignalState.OFF else TurnSignalState.parse(liveTel.turnSignal),
            mediaPopup = mediaPopup,
            incomingCall = callPopup,
            pdw = pdwState,
            tripSummary = if (resolvedMode == HudScreenMode.TRIP_SUMMARY) {
                TripSummaryState(
                    distanceKm = integratedDistanceKm,
                    durationMin = durationMin,
                    avgEfficiencyKmPerKwh = avgEff,
                    consumedBatteryPct = consumedPct,
                    remainingBatteryPct = curBatt ?: (thermal?.batteryPct ?: 0),
                    remainingRangeKm = telemetry?.evRangeKm ?: 0,
                    fadeAlpha = summaryFadeAlpha
                )
            } else {
                EMPTY_TRIP_SUMMARY
            },
            isNightMode = nightBlend >= 0.5f,
            nightBlend = nightBlend,
            nightBrightnessRatio = nightBrightnessRatio,
            filmAttachMode = filmAttachMode,
            anamorphicRatio = HudPrefs.snapAnamorphicRatio(anamorphicRatio),
            designStyle = designStyle,
            tbtTtcSec = if (tbtTtcSec >= 45) 60 else 30,
            mirrorHorizontal = mirrorHorizontal,
            mirrorVertical = mirrorVertical,
            pixelShiftX = pixelShiftX,
            pixelShiftY = pixelShiftY,
            isLiveDataStale = isStale,
            isDebugSimulation = false
        )
    }

    private fun computeMediaPopup(): MediaPopupState {
        return if (!lastMediaPopupState.visible) EMPTY_MEDIA_POPUP else lastMediaPopupState
    }

    private fun computeIncomingCallPopup(nowMs: Long): IncomingCallState {
        if (!lastCallState.visible || callPopupUntilMs < 0L) return IncomingCallState()
        val remaining = callPopupUntilMs - nowMs
        if (remaining <= 0L) {
            lastCallState = IncomingCallState()
            callPopupUntilMs = -1L
            return lastCallState
        }
        val alpha = if (remaining < 500L) (remaining / 500f).coerceIn(0f, 1f) else 1f
        return lastCallState.copy(alpha = alpha)
    }

    companion object {
        private val EMPTY_MEDIA_POPUP = MediaPopupState()
        private val EMPTY_TRIP_SUMMARY = TripSummaryState()
        const val MEDIA_POPUP_DURATION_MS = 4000L
        const val CALL_POPUP_DURATION_MS = 3000L
        const val TRIP_SUMMARY_DURATION_MS = 5000L

        fun computeFadeOutAlpha(elapsedMs: Long, totalMs: Long, fadeWindowMs: Long): Float {
            val remaining = totalMs - elapsedMs
            if (remaining <= 0L) return 0f
            if (remaining >= fadeWindowMs) return 1f
            return (remaining.toFloat() / fadeWindowMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        }
    }
}

/**
 * GPS-first real-time section speed enforcement average speed tracker (pure Kotlin, JUnit-testable).
 * - Prioritizes fresh GNSS/GPS speed (gps_kmh) when available, falling back seamlessly to calibrated vehicle speed in tunnels.
 * - Integrates speed over time via trapezoidal rule: avg = totalDistKm / totalTimeHours.
 * - Preserves internal accumulator across brief (< 4s) signal dropouts while hiding UI immediately when !isSection.
 * - Resets cleanly on P-gear, speed-limit change, or gate pass jump (e.g. approaching start gate 40m -> full section 4200m).
 */
class SectionSpeedTracker {
    private var active = false
    private var lastSampleMs = -1L
    private var lastSpeedKmh = 0.0
    private var totalTimeSec = 0.0
    private var totalDistKm = 0.0
    private var lastCamDistM = 0
    private var lastCamLimit = 0
    private var inactiveSinceMs = -1L
    var usedGps: Boolean = false
        private set

    fun reset() {
        active = false
        lastSampleMs = -1L
        lastSpeedKmh = 0.0
        totalTimeSec = 0.0
        totalDistKm = 0.0
        lastCamDistM = 0
        lastCamLimit = 0
        inactiveSinceMs = -1L
        usedGps = false
    }

    fun update(
        nowMs: Long,
        isSection: Boolean,
        camLimit: Int,
        camDistM: Int,
        explicitAvgKmh: Int,
        gpsSpeedKmh: Float?,
        calibratedSpeedKmh: Int,
        gear: GearState
    ): Int {
        if (gear == GearState.P) {
            reset()
            return 0
        }
        if (explicitAvgKmh > 0) {
            return explicitAvgKmh
        }
        if (!isSection) {
            if (active) {
                if (inactiveSinceMs < 0L) {
                    inactiveSinceMs = nowMs
                } else if (nowMs - inactiveSinceMs >= EXIT_GRACE_MS) {
                    reset()
                }
            }
            return 0
        }

        inactiveSinceMs = -1L
        val validGps = gpsSpeedKmh != null && gpsSpeedKmh.isFinite() && gpsSpeedKmh in 0f..260f
        usedGps = validGps
        val curSpeed = if (validGps) {
            gpsSpeedKmh!!.toDouble()
        } else {
            calibratedSpeedKmh.coerceIn(0, 260).toDouble()
        }

        val limitChanged = lastCamLimit > 0 && camLimit > 0 && camLimit != lastCamLimit
        val gatePassed = lastCamDistM in 1..250 && camDistM > lastCamDistM + 300
        if (!active || limitChanged || gatePassed) {
            active = true
            lastSampleMs = nowMs
            lastSpeedKmh = curSpeed
            totalTimeSec = 0.0
            totalDistKm = 0.0
            lastCamDistM = camDistM
            lastCamLimit = camLimit
            return kotlin.math.round(curSpeed).toInt().coerceIn(0, 399)
        }

        val dtSec = ((nowMs - lastSampleMs).coerceIn(0L, MAX_SAMPLE_DT_MS)) / 1000.0
        if (dtSec > 0.0) {
            totalTimeSec += dtSec
            totalDistKm += ((lastSpeedKmh + curSpeed) * 0.5) * (dtSec / 3600.0)
        }
        lastSampleMs = nowMs
        lastSpeedKmh = curSpeed
        if (camDistM > 0) lastCamDistM = camDistM
        if (camLimit > 0) lastCamLimit = camLimit

        return if (totalTimeSec >= 0.5) {
            kotlin.math.round(totalDistKm / (totalTimeSec / 3600.0)).toInt().coerceIn(0, 399)
        } else {
            kotlin.math.round(curSpeed).toInt().coerceIn(0, 399)
        }
    }

    companion object {
        const val EXIT_GRACE_MS = 4000L
        private const val MAX_SAMPLE_DT_MS = 3000L
    }
}
