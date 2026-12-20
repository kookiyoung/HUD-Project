package com.casper.s9hud

import android.graphics.Bitmap

enum class TbtDirection {
    NONE,
    STRAIGHT,
    LEFT,
    RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    UTURN_LEFT,
    UTURN_RIGHT,
    ROUNDABOUT,
    DEST;

    fun koreanLabel(): String {
        return when (this) {
            NONE -> ""
            STRAIGHT -> "직진 방면"
            LEFT -> "좌회전 방면"
            RIGHT -> "우회전 방면"
            SLIGHT_LEFT -> "좌측 방면"
            SLIGHT_RIGHT -> "우측 방면"
            SHARP_LEFT -> "급좌회전"
            SHARP_RIGHT -> "급우회전"
            UTURN_LEFT, UTURN_RIGHT -> "유턴 방면"
            ROUNDABOUT -> "회전교차로"
            DEST -> "목적지 방면"
        }
    }

    companion object {
        fun parse(raw: String?): TbtDirection {
            val key = raw?.trim()?.uppercase()?.replace('-', '_') ?: return NONE
            return when (key) {
                "", "NONE", "UNKNOWN" -> NONE
                "STRAIGHT", "FORWARD", "GO_STRAIGHT", "CONTINUE" -> STRAIGHT
                "LEFT", "TURN_LEFT" -> LEFT
                "RIGHT", "TURN_RIGHT" -> RIGHT
                "SLIGHT_LEFT", "KEEP_LEFT", "FORK_LEFT", "BEAR_LEFT" -> SLIGHT_LEFT
                "SLIGHT_RIGHT", "KEEP_RIGHT", "FORK_RIGHT", "BEAR_RIGHT" -> SLIGHT_RIGHT
                "SHARP_LEFT", "HARD_LEFT" -> SHARP_LEFT
                "SHARP_RIGHT", "HARD_RIGHT" -> SHARP_RIGHT
                "UTURN", "U_TURN", "UTURN_LEFT", "U_TURN_LEFT" -> UTURN_LEFT
                "UTURN_RIGHT", "U_TURN_RIGHT" -> UTURN_RIGHT
                "ROUNDABOUT", "ROTARY" -> ROUNDABOUT
                "DEST", "DESTINATION", "ARRIVE", "FINISH" -> DEST
                else -> NONE
            }
        }
    }
}

enum class HudTheme(
    val id: Int,
    val shortLabel: String,
    val displayName: String,
    val tbtHighlightColor: Int,
    val tbtColor: Int,
    val tbtGlowColor: Int,
    val distColor: Int,
    val speedColor: Int,
    val unitColor: Int,
    val subTextColor: Int,
    val recLaneColor: Int,
    val recBracketColor: Int,
    val dimLaneColor: Int,
    val dividerColor: Int,
    val hDividerColor: Int,
    val showArcGauge: Boolean,
    val arcAccentColor: Int,
    val italicSpeed: Boolean,
    val showMediaBorder: Boolean,
    val mediaBorderColor: Int,
    val showArtGlow: Boolean
) {
    LUXURY(
        id = 0,
        shortLabel = "1.럭셔리",
        displayName = "LUXURY ELEGANCE",
        tbtHighlightColor = 0xFFF7E4B8.toInt(),
        tbtColor = 0xFFE6C88A.toInt(),
        tbtGlowColor = 0x33E6C88A,
        distColor = 0xFFE6C88A.toInt(),
        speedColor = 0xFFF5F5F7.toInt(),
        unitColor = 0xFFA8A49B.toInt(),
        subTextColor = 0xFFA8A49B.toInt(),
        recLaneColor = 0xFFE6C88A.toInt(),
        recBracketColor = 0xFFE6C88A.toInt(),
        dimLaneColor = 0xFF3E424A.toInt(),
        dividerColor = 0x88E6C88A.toInt(),
        hDividerColor = 0x33E6C88A,
        showArcGauge = false,
        arcAccentColor = 0xFFE6C88A.toInt(),
        italicSpeed = false,
        showMediaBorder = false,
        mediaBorderColor = 0x26FFFFFF,
        showArtGlow = false
    ),
    DYNAMIC(
        id = 1,
        shortLabel = "2.다이나믹",
        displayName = "HIGH-TECH DYNAMIC",
        tbtHighlightColor = 0xFFA8F7FF.toInt(),
        tbtColor = 0xFF00E5FF.toInt(),
        tbtGlowColor = 0x3800E5FF,
        distColor = 0xFF70F3FF.toInt(),
        speedColor = 0xFF70F3FF.toInt(),
        unitColor = 0xFF7FA8BA.toInt(),
        subTextColor = 0xFF8AB4C8.toInt(),
        recLaneColor = 0xFF00E5FF.toInt(),
        recBracketColor = 0xFFFF7043.toInt(),
        dimLaneColor = 0xFF3E424A.toInt(),
        dividerColor = 0x9900E5FF.toInt(),
        hDividerColor = 0x3800E5FF,
        showArcGauge = true,
        arcAccentColor = 0xFFFF7043.toInt(),
        italicSpeed = true,
        showMediaBorder = false,
        mediaBorderColor = 0x26FFFFFF,
        showArtGlow = true
    ),
    CONTINENTAL(
        id = 2,
        shortLabel = "3.컨티넨탈",
        displayName = "CONTINENTAL PREMIUM",
        tbtHighlightColor = 0xFFE2F5FF.toInt(),
        tbtColor = 0xFFAEE2FF.toInt(),
        tbtGlowColor = 0x33AEE2FF,
        distColor = 0xFFAEE2FF.toInt(),
        speedColor = 0xFFAEE2FF.toInt(),
        unitColor = 0xFF8BA2B5.toInt(),
        subTextColor = 0xFF94A8BA.toInt(),
        recLaneColor = 0xFFE5C890.toInt(),
        recBracketColor = 0xFFE5C890.toInt(),
        dimLaneColor = 0xFF3E424A.toInt(),
        dividerColor = 0x66AEE2FF,
        hDividerColor = 0x2DAEE2FF,
        showArcGauge = false,
        arcAccentColor = 0xFFE5C890.toInt(),
        italicSpeed = false,
        showMediaBorder = true,
        mediaBorderColor = 0x26FFFFFF,
        showArtGlow = false
    ),
    MINIMAL(
        id = 3,
        shortLabel = "4.미니멀",
        displayName = "NEO-MINIMALIST",
        tbtHighlightColor = 0xFFFFDB9E.toInt(),
        tbtColor = 0xFFFFB74D.toInt(),
        tbtGlowColor = 0x33FFB74D,
        distColor = 0xFFFFFFFF.toInt(),
        speedColor = 0xFFFFFFFF.toInt(),
        unitColor = 0xFFA0A0A8.toInt(),
        subTextColor = 0xFF9C9CA4.toInt(),
        recLaneColor = 0xFFFFB74D.toInt(),
        recBracketColor = 0xFFFFB74D.toInt(),
        dimLaneColor = 0xFF3E424A.toInt(),
        dividerColor = 0x44FFFFFF,
        hDividerColor = 0x26FFFFFF,
        showArcGauge = false,
        arcAccentColor = 0xFFFFB74D.toInt(),
        italicSpeed = false,
        showMediaBorder = false,
        mediaBorderColor = 0x26FFFFFF,
        showArtGlow = false
    );

    companion object {
        fun fromId(id: Int): HudTheme {
            return values().firstOrNull { it.id == id } ?: LUXURY
        }
    }
}

data class LaneInfo(
    val dirs: List<String>,
    val recommended: Boolean
)

data class TelemetryData(
    val seq: Long,
    val speedKmh: Int,
    val dir: TbtDirection,
    val distM: Int,
    val camLimit: Int,
    val camDistM: Int,
    val camSection: Boolean,
    val receivedAtMs: Long,
    val lanes: List<LaneInfo> = emptyList()
)

data class MediaData(
    val trackId: String,
    val title: String,
    val artist: String,
    val artwork: Bitmap?,
    val fromCache: Boolean,
    val updatedAtMs: Long
)

enum class ThermalLevel {
    NORMAL,
    CAUTION,
    CRITICAL
}

data class ThermalPowerState(
    val tempC: Float,
    val batteryPct: Int,
    val isPlugged: Boolean,
    val thermalLevel: ThermalLevel,
    val accDetected: Boolean,
    val accStatusSummary: String,
    val accResumeCap: Int? = null,
    val accPauseCap: Int? = null,
    val accChargeState: String? = null,
    val chargeLimitWarning: Boolean = false
)

data class TelemetryStats(
    val receivedCount: Long,
    val droppedOutOfOrder: Long,
    val parseErrors: Long,
    val lastSeq: Long,
    val hz: Float
)
