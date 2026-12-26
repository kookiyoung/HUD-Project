package com.casper.s9hud

import org.json.JSONObject

data class ParsedMediaMessage(
    val trackId: String,
    val title: String,
    val artist: String,
    val artBase64: String?
)

class SeqFilter(
    private val staleResetMs: Long = 5000L,
    private val restartGapMs: Long = 2000L,
    private val restartDeltaThreshold: Long = 1000L
) {
    var lastSeq: Long = -1L
        private set

    var lastAcceptedMs: Long = 0L
        private set

    var droppedCount: Long = 0L
        private set

    fun shouldAccept(seq: Long, nowMs: Long): Boolean {
        if (seq < 0L) {
            droppedCount++
            return false
        }
        if (lastSeq < 0L) {
            accept(seq, nowMs)
            return true
        }
        if (seq > lastSeq) {
            accept(seq, nowMs)
            return true
        }
        // Sender stopped and restarted after silence
        if (nowMs - lastAcceptedMs > staleResetMs) {
            accept(seq, nowMs)
            return true
        }
        // Sender restarted seq counter near 0 after a gap
        if (seq <= 5L && (lastSeq - seq) > restartDeltaThreshold && (nowMs - lastAcceptedMs) > restartGapMs) {
            accept(seq, nowMs)
            return true
        }
        droppedCount++
        return false
    }

    private fun accept(seq: Long, nowMs: Long) {
        lastSeq = seq
        lastAcceptedMs = nowMs
    }

    fun reset() {
        lastSeq = -1L
        lastAcceptedMs = 0L
        droppedCount = 0L
    }
}

object PacketParser {
    fun parseTelemetry(jsonText: String, nowMs: Long): TelemetryData? {
        return try {
            val obj = JSONObject(jsonText)
            val type = obj.optString("type", "")
            if (type != "telemetry") return null
            if (!obj.has("seq")) return null

            val seq = obj.getLong("seq")
            val speed = obj.optInt("speed_kmh", 0).coerceIn(0, 399)
            val dir = TbtDirection.parse(obj.optString("dir", "NONE"))
            val distM = obj.optInt("dist_m", 0).coerceAtLeast(0)
            val nextDir = TbtDirection.parse(obj.optString("next_dir", "NONE"))
            val nextDistM = if (nextDir != TbtDirection.NONE) obj.optInt("next_dist_m", 0).coerceAtLeast(0) else 0
            val thirdDir = TbtDirection.parse(obj.optString("third_dir", "NONE"))
            val thirdDistM = if (thirdDir != TbtDirection.NONE) obj.optInt("third_dist_m", 0).coerceAtLeast(0) else 0
            val camLimit = obj.optInt("cam_limit", 0).coerceAtLeast(0)
            val camDistM = obj.optInt("cam_dist_m", 0).coerceAtLeast(0)
            val camSection = obj.optBoolean("cam_section", false)
            val lanes = parseLanes(obj.optJSONArray("lanes"))
            val pdwZones = parseIntList(obj.optJSONArray("pdw_zones"), 6)
            val evBatt = if (obj.has("ev_batt_pct") && !obj.isNull("ev_batt_pct")) {
                obj.optInt("ev_batt_pct", 0).coerceIn(0, 100)
            } else null
            val evRange = if (obj.has("ev_range_km") && !obj.isNull("ev_range_km")) {
                obj.optInt("ev_range_km", 0).coerceAtLeast(0)
            } else null

            // Optional nested raw AA "tbt" object: {ev, side, r_exit, r_ang, road, dist, code}
            val tbtObj = obj.optJSONObject("tbt")
            val tbtEv = tbtObj?.optInt("ev", 0)?.coerceAtLeast(0) ?: 0
            val tbtSide = tbtObj?.optInt("side", 0)?.coerceAtLeast(0) ?: 0
            val tbtExit = tbtObj?.optInt("r_exit", 0)?.coerceAtLeast(0) ?: 0
            val tbtAngle = tbtObj?.optInt("r_ang", 0)?.coerceIn(0, 360) ?: 0
            val tbtRoad = tbtObj?.optString("road", "")?.trim().orEmpty()
            val tbtCode = tbtObj?.optInt("code", 0)?.coerceAtLeast(0) ?: 0
            val tbtColor = tbtObj?.optString("color", "")?.trim().orEmpty()
                .ifEmpty { obj.optString("guide_color", "").trim() }
            val tbtDist = tbtObj?.optInt("dist", -1) ?: -1
            val finalDistM = if (tbtDist >= 0) tbtDist else distM
            val gpsSpeedKmh = if (obj.has("gps_kmh") && !obj.isNull("gps_kmh")) {
                val rawGps = obj.optDouble("gps_kmh", -1.0)
                if (rawGps.isFinite() && rawGps in 0.0..399.0) rawGps.toFloat() else null
            } else null

            TelemetryData(
                seq = seq,
                speedKmh = speed,
                dir = dir,
                distM = finalDistM,
                camLimit = camLimit,
                camDistM = camDistM,
                camSection = camSection,
                receivedAtMs = nowMs,
                lanes = lanes,
                nextDir = nextDir,
                nextDistM = nextDistM,
                thirdDir = thirdDir,
                thirdDistM = thirdDistM,
                roadName = obj.optString("road_name", "").trim(),
                adminArea = obj.optString("admin_area", "").trim(),
                crossroadName = obj.optString("crossroad", "").trim(),
                camSectionAvgKmh = obj.optInt("cam_avg_kmh", 0).coerceAtLeast(0),
                sccActive = obj.optBoolean("scc_on", false),
                sccSetSpeed = obj.optInt("scc_set", 0).coerceAtLeast(0),
                lfaActive = obj.optBoolean("lfa_on", false),
                evBatteryPct = evBatt,
                evRangeKm = evRange,
                regenLevel = obj.optInt("regen_lv", 0).coerceIn(0, 3),
                isIPedal = obj.optBoolean("i_pedal", false),
                autoHold = obj.optString("hold", "").trim(),
                etaText = obj.optString("eta", "").trim(),
                totalRemainDistM = obj.optInt("remain_dist_m", 0).coerceAtLeast(0),
                gear = obj.optString("gear", "D").trim(),
                turnSignal = obj.optString("turn_signal", "").trim(),
                bcwLeft = obj.optBoolean("bcw_left", false),
                bcwRight = obj.optBoolean("bcw_right", false),
                pdwActive = obj.optBoolean("pdw_on", false),
                pdwZones = pdwZones,
                pdwMinCm = obj.optInt("pdw_min_cm", 0).coerceAtLeast(0),
                tbtEv = tbtEv,
                tbtSide = tbtSide,
                tbtExit = tbtExit,
                tbtAngle = tbtAngle,
                tbtRoad = tbtRoad,
                tbtCode = tbtCode,
                guideColor = tbtColor,
                gpsSpeedKmh = gpsSpeedKmh,
                remoteConfig = parseRemoteConfig(obj.optJSONObject("cfg"))
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseRemoteConfig(cfgObj: JSONObject?): RemoteHudConfig? {
        if (cfgObj == null) return null
        val version = cfgObj.optInt("v", 0)
        if (version <= 0) return null
        return RemoteHudConfig(
            version = version,
            mirrorH = optFlag(cfgObj, "mh"),
            mirrorV = optFlag(cfgObj, "mv"),
            dayNightMode = if (cfgObj.has("dn") && !cfgObj.isNull("dn")) {
                cfgObj.optInt("dn", 0).coerceIn(0, 2)
            } else null,
            nightBrightnessPct = if (cfgObj.has("nb") && !cfgObj.isNull("nb")) {
                cfgObj.optInt("nb", 70).coerceIn(30, 90)
            } else null,
            tunnelFast = optFlag(cfgObj, "tf"),
            dayHbm = optFlag(cfgObj, "hbm"),
            cameraViewMode = optFlag(cfgObj, "cam"),
            filmAttachMode = optFlag(cfgObj, "film"),
            tbtTtcSec = if (cfgObj.has("ttc") && !cfgObj.isNull("ttc")) {
                if (cfgObj.optInt("ttc", 30) >= 45) 60 else 30
            } else null,
            designStyle = if (cfgObj.has("ds") && !cfgObj.isNull("ds")) {
                cfgObj.optInt("ds", HudDesignStyle.DEFAULT_ID).coerceIn(0, 4)
            } else null
        )
    }

    private fun optFlag(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key)
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> raw.equals("1") || raw.equals("true", ignoreCase = true) || raw.equals("on", ignoreCase = true)
            else -> null
        }
    }

    private fun parseIntList(arr: org.json.JSONArray?, maxLen: Int): List<Int> {
        if (arr == null || arr.length() == 0) return emptyList()
        val n = minOf(arr.length(), maxLen)
        val out = ArrayList<Int>(n)
        for (i in 0 until n) {
            out.add(arr.optInt(i, 0).coerceIn(0, 3))
        }
        return out
    }

    private fun parseLanes(arr: org.json.JSONArray?): List<LaneInfo> {
        if (arr == null || arr.length() == 0) return emptyList()
        val maxLanes = minOf(arr.length(), 8)
        val out = ArrayList<LaneInfo>(maxLanes)
        for (i in 0 until maxLanes) {
            val laneObj = arr.optJSONObject(i) ?: continue
            val dirsArr = laneObj.optJSONArray("dirs") ?: continue
            val dirs = ArrayList<String>(minOf(dirsArr.length(), 4))
            for (j in 0 until minOf(dirsArr.length(), 4)) {
                val d = dirsArr.optString(j, "").trim().uppercase()
                if (d.isNotEmpty()) dirs.add(d)
            }
            if (dirs.isEmpty()) continue
            val rec = if (laneObj.has("rec")) laneObj.optBoolean("rec", false) else laneObj.optBoolean("hi", false)
            out.add(LaneInfo(dirs = dirs, recommended = rec))
        }
        return out
    }

    fun parseMedia(jsonText: String): ParsedMediaMessage? {
        return try {
            val obj = JSONObject(jsonText)
            val type = obj.optString("type", "")
            if (type != "media") return null

            val trackId = obj.optString("track_id", "").trim()
            if (trackId.isEmpty()) return null

            val title = obj.optString("title", "").trim()
            val artist = obj.optString("artist", "").trim()
            val artRaw = if (obj.isNull("art_b64")) null else obj.optString("art_b64", "")
            val artBase64 = artRaw?.trim()?.takeIf { it.isNotEmpty() }

            ParsedMediaMessage(
                trackId = trackId,
                title = title,
                artist = artist,
                artBase64 = artBase64
            )
        } catch (_: Exception) {
            null
        }
    }
}
