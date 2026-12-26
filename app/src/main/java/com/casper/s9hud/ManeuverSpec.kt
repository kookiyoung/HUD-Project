package com.casper.s9hud

/**
 * Exhaustive Android Auto TurnEvent (0..19) / ManeuverType (0..50) semantic model
 * paired with Korean road-facility exception tagging (rail crossing, tollgate, underpass,
 * overpass, tunnel, rest area) using negative-context filtering.
 *
 * Pure Kotlin (zero Android dependencies) for 100% JUnit coverage.
 */
enum class HudManeuverKind {
    NONE,
    DEPART,
    STRAIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    TURN_LEFT,
    TURN_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    UTURN_LEFT,
    UTURN_RIGHT,
    ON_RAMP_LEFT,
    ON_RAMP_RIGHT,
    ON_RAMP_STRAIGHT,
    OFF_RAMP_LEFT,
    OFF_RAMP_RIGHT,
    OFF_RAMP_STRAIGHT,
    FORK_LEFT,
    FORK_RIGHT,
    MERGE_LEFT,
    MERGE_RIGHT,
    MERGE_CENTER,
    ROUNDABOUT_ENTER,
    ROUNDABOUT_EXIT,
    ROUNDABOUT_ENTER_AND_EXIT,
    FERRY_BOAT,
    FERRY_TRAIN,
    DEST_STRAIGHT,
    DEST_LEFT,
    DEST_RIGHT
}

enum class HudFacilityTag(
    val badgeLabel: String,
    val isCaution: Boolean
) {
    NONE("", false),
    RAIL_CROSSING("철길건널목", true),
    TOLLGATE("톨게이트", false),
    UNDERPASS("지하차도", false),
    OVERPASS("고가차도", false),
    TUNNEL("터널", false),
    REST_AREA("휴게소", false)
}

data class ResolvedManeuver(
    val kind: HudManeuverKind,
    val facility: HudFacilityTag,
    val isRoundaboutCw: Boolean,
    val roundaboutAngle: Int,
    val roundaboutExit: Int,
    val useFacilityAsPrimaryIcon: Boolean,
    val badgeText: String,
    val isCautionAccent: Boolean
)

object ManeuverResolver {
    private const val SIDE_LEFT = 1
    private const val SIDE_RIGHT = 2

    fun isGuidanceEvent(ev: Int): Boolean {
        return ev in 1..14 || ev == 16 || ev == 17 || ev == 19
    }

    private val NEGATIVE_CONTEXT_WORDS = arrayOf(
        "지나", "통과 후", "방면", "앞", "입구", "옆길", "측도",
        "아래", "밑", "하부", "금지", "하지 마", "사거리", "삼거리", "교차로"
    )

    private val RAIL_WORDS = arrayOf("철도건널목", "철길건널목", "철길", "건널목")
    private val TOLL_WORDS = arrayOf("톨게이트", "요금소")
    private val UNDERPASS_WORDS = arrayOf("지하차도", "지하도로")
    private val OVERPASS_WORDS = arrayOf("고가차도", "고가도로")
    private val TUNNEL_WORDS = arrayOf("터널")
    private val REST_WORDS = arrayOf("휴게소", "졸음쉼터")

    fun resolve(nav: TbtNavInfo): ResolvedManeuver {
        val kind = resolveKind(nav.tbtEv, nav.tbtSide, nav.direction)
        val facility = resolveFacility(nav.tbtCode, nav.crossroadName)
        val isRoundabout = kind == HudManeuverKind.ROUNDABOUT_ENTER ||
            kind == HudManeuverKind.ROUNDABOUT_EXIT ||
            kind == HudManeuverKind.ROUNDABOUT_ENTER_AND_EXIT
        val isRoundaboutCw = isRoundabout && nav.tbtSide == SIDE_RIGHT

        val isStraightish = kind == HudManeuverKind.STRAIGHT ||
            kind == HudManeuverKind.DEPART ||
            (kind == HudManeuverKind.NONE && facility != HudFacilityTag.NONE)

        val primaryFacilityEligible = facility == HudFacilityTag.RAIL_CROSSING ||
            facility == HudFacilityTag.TOLLGATE ||
            facility == HudFacilityTag.UNDERPASS ||
            facility == HudFacilityTag.OVERPASS ||
            facility == HudFacilityTag.TUNNEL

        val useFacilityAsPrimary = isStraightish && primaryFacilityEligible

        val badgeText = when {
            kind == HudManeuverKind.FERRY_BOAT -> "선박 페리"
            kind == HudManeuverKind.FERRY_TRAIN -> "열차 페리"
            facility != HudFacilityTag.NONE -> facility.badgeLabel
            else -> ""
        }

        val isCautionAccent = facility.isCaution

        return ResolvedManeuver(
            kind = kind,
            facility = facility,
            isRoundaboutCw = isRoundaboutCw,
            roundaboutAngle = nav.roundaboutAngle.coerceIn(0, 360),
            roundaboutExit = nav.roundaboutExit.coerceAtLeast(0),
            useFacilityAsPrimaryIcon = useFacilityAsPrimary,
            badgeText = badgeText,
            isCautionAccent = isCautionAccent
        )
    }

    fun resolveKind(ev: Int, side: Int, fallbackDir: TbtDirection): HudManeuverKind {
        return when (ev) {
            1 -> HudManeuverKind.DEPART
            2 -> when (side) {
                SIDE_LEFT -> HudManeuverKind.TURN_LEFT
                SIDE_RIGHT -> HudManeuverKind.TURN_RIGHT
                else -> HudManeuverKind.STRAIGHT
            }
            3 -> if (side == SIDE_LEFT) HudManeuverKind.SLIGHT_LEFT else HudManeuverKind.SLIGHT_RIGHT
            4 -> if (side == SIDE_LEFT) HudManeuverKind.TURN_LEFT else if (side == SIDE_RIGHT) HudManeuverKind.TURN_RIGHT else HudManeuverKind.STRAIGHT
            5 -> if (side == SIDE_LEFT) HudManeuverKind.SHARP_LEFT else HudManeuverKind.SHARP_RIGHT
            6 -> if (side == SIDE_RIGHT) HudManeuverKind.UTURN_RIGHT else HudManeuverKind.UTURN_LEFT
            7 -> when (side) {
                SIDE_LEFT -> HudManeuverKind.ON_RAMP_LEFT
                SIDE_RIGHT -> HudManeuverKind.ON_RAMP_RIGHT
                else -> HudManeuverKind.ON_RAMP_STRAIGHT
            }
            8 -> when (side) {
                SIDE_LEFT -> HudManeuverKind.OFF_RAMP_LEFT
                SIDE_RIGHT -> HudManeuverKind.OFF_RAMP_RIGHT
                else -> HudManeuverKind.OFF_RAMP_STRAIGHT
            }
            9 -> if (side == SIDE_LEFT) HudManeuverKind.FORK_LEFT else HudManeuverKind.FORK_RIGHT
            10 -> when (side) {
                SIDE_LEFT -> HudManeuverKind.MERGE_LEFT
                SIDE_RIGHT -> HudManeuverKind.MERGE_RIGHT
                else -> HudManeuverKind.MERGE_CENTER
            }
            11 -> HudManeuverKind.ROUNDABOUT_ENTER
            12 -> HudManeuverKind.ROUNDABOUT_EXIT
            13 -> HudManeuverKind.ROUNDABOUT_ENTER_AND_EXIT
            14 -> HudManeuverKind.STRAIGHT
            16 -> HudManeuverKind.FERRY_BOAT
            17 -> HudManeuverKind.FERRY_TRAIN
            19 -> when (side) {
                SIDE_LEFT -> HudManeuverKind.DEST_LEFT
                SIDE_RIGHT -> HudManeuverKind.DEST_RIGHT
                else -> HudManeuverKind.DEST_STRAIGHT
            }
            // ev=0, 15, 18, or unknown future enum (>=20): fall back cleanly to TbtDirection
            else -> mapFallbackDirection(fallbackDir, ev)
        }
    }

    private fun mapFallbackDirection(dir: TbtDirection, ev: Int): HudManeuverKind {
        return when (dir) {
            TbtDirection.STRAIGHT -> HudManeuverKind.STRAIGHT
            TbtDirection.LEFT -> HudManeuverKind.TURN_LEFT
            TbtDirection.RIGHT -> HudManeuverKind.TURN_RIGHT
            TbtDirection.SLIGHT_LEFT -> HudManeuverKind.SLIGHT_LEFT
            TbtDirection.SLIGHT_RIGHT -> HudManeuverKind.SLIGHT_RIGHT
            TbtDirection.SHARP_LEFT -> HudManeuverKind.SHARP_LEFT
            TbtDirection.SHARP_RIGHT -> HudManeuverKind.SHARP_RIGHT
            TbtDirection.UTURN_LEFT -> HudManeuverKind.UTURN_LEFT
            TbtDirection.UTURN_RIGHT -> HudManeuverKind.UTURN_RIGHT
            TbtDirection.ROUNDABOUT -> HudManeuverKind.ROUNDABOUT_ENTER_AND_EXIT
            TbtDirection.FERRY_BOAT -> HudManeuverKind.FERRY_BOAT
            TbtDirection.FERRY_TRAIN -> HudManeuverKind.FERRY_TRAIN
            TbtDirection.DEST -> HudManeuverKind.DEST_STRAIGHT
            TbtDirection.NONE -> if (ev > 0) HudManeuverKind.STRAIGHT else HudManeuverKind.NONE
        }
    }

    fun resolveFacility(tbtCode: Int, roadText: String): HudFacilityTag {
        when (tbtCode) {
            178 -> return HudFacilityTag.TOLLGATE
            46 -> return HudFacilityTag.UNDERPASS
            44 -> return HudFacilityTag.OVERPASS
        }
        val text = roadText.trim()
        if (text.isEmpty()) return HudFacilityTag.NONE
        // Reject contextual references like "철길건널목 지나 우회전" or "톨게이트 방면"
        for (neg in NEGATIVE_CONTEXT_WORDS) {
            if (text.contains(neg)) return HudFacilityTag.NONE
        }
        return when {
            containsAny(text, RAIL_WORDS) -> HudFacilityTag.RAIL_CROSSING
            containsAny(text, TOLL_WORDS) -> HudFacilityTag.TOLLGATE
            containsAny(text, UNDERPASS_WORDS) -> HudFacilityTag.UNDERPASS
            containsAny(text, OVERPASS_WORDS) -> HudFacilityTag.OVERPASS
            containsAny(text, TUNNEL_WORDS) -> HudFacilityTag.TUNNEL
            containsAny(text, REST_WORDS) -> HudFacilityTag.REST_AREA
            else -> HudFacilityTag.NONE
        }
    }

    private fun containsAny(text: String, keywords: Array<String>): Boolean {
        for (kw in keywords) {
            if (text.contains(kw)) return true
        }
        return false
    }
}
