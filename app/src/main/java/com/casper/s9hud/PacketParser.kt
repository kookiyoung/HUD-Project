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

            TelemetryData(
                seq = seq,
                speedKmh = speed,
                dir = dir,
                distM = distM,
                camLimit = camLimit,
                camDistM = camDistM,
                camSection = camSection,
                receivedAtMs = nowMs,
                lanes = lanes,
                nextDir = nextDir,
                nextDistM = nextDistM,
                thirdDir = thirdDir,
                thirdDistM = thirdDistM
            )
        } catch (_: Exception) {
            null
        }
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
            val rec = laneObj.optBoolean("rec", false)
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
