package com.casper.s9hud

import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Unidirectional L2 framing codec for Gen5W -> Rooted Galaxy S9 HUD over USB CDC-ACM / Bulk stream.
 *
 * Frame layout (strictly unidirectional, zero ACK / retransmission):
 *   [0]        0xAA (SYNC_0)
 *   [1]        0x55 (SYNC_1)
 *   [2]        TYPE (1B):
 *                0x01 = HUD Telemetry JSON (UTF-8)
 *                0x02 = Media JSON (UTF-8)
 *   [3..4]     LENGTH (uint16 little-endian, 1..65535)
 *   [5..5+N-1] PAYLOAD (N bytes)
 *   [5+N..6+N] CRC16 (uint16 little-endian) — CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF)
 *              computed over [TYPE, LENGTH_LO, LENGTH_HI, PAYLOAD...]
 *
 * On CRC mismatch or invalid header, the reader silently discards the frame and immediately
 * rescans for the next 0xAA 0x55 starting right after the previous 0xAA byte.
 */
object UsbFrameCodec {
    const val L2_SYNC_0: Byte = 0xAA.toByte()
    const val L2_SYNC_1: Byte = 0x55.toByte()
    const val L2_HEADER_SIZE = 5
    const val L2_TRAILER_SIZE = 2
    const val L2_MAX_PAYLOAD = 65535
    const val MAX_HUD_JSON_PAYLOAD = 2048
    const val MAX_MEDIA_JSON_PAYLOAD = 32768

    const val TYPE_HUD_JSON: Byte = 0x01
    const val TYPE_MEDIA_JSON: Byte = 0x02

    // Camera format constants retained for HudView.kt (camera work on hold)
    const val CAM_FMT_JPEG = 1
    const val CAM_FMT_NV21 = 2
    const val CAM_FMT_RGB565 = 3

    data class Frame(
        val type: Byte,
        val payload: ByteArray
    )

    private val CRC16_TABLE: IntArray = IntArray(256) { idx ->
        var c = idx shl 8
        for (bit in 0 until 8) {
            c = if ((c and 0x8000) != 0) {
                ((c shl 1) xor 0x1021) and 0xFFFF
            } else {
                (c shl 1) and 0xFFFF
            }
        }
        c and 0xFFFF
    }

    /**
     * CRC-16/CCITT-FALSE: polynomial 0x1021, init 0xFFFF, MSB-first, no reflect, no final XOR.
     */
    fun crc16CcittFalse(data: ByteArray, offset: Int, length: Int): Int {
        var crc = 0xFFFF
        val end = offset + length
        for (i in offset until end) {
            crc = ((crc shl 8) xor CRC16_TABLE[((crc ushr 8) xor (data[i].toInt() and 0xFF)) and 0xFF]) and 0xFFFF
        }
        return crc and 0xFFFF
    }

    fun encodeL2Frame(type: Byte, payload: ByteArray): ByteArray {
        val len = payload.size
        require(len in 0..L2_MAX_PAYLOAD) { "Payload length out of range: $len" }
        val out = ByteArray(L2_HEADER_SIZE + len + L2_TRAILER_SIZE)
        out[0] = L2_SYNC_0
        out[1] = L2_SYNC_1
        out[2] = type
        out[3] = (len and 0xFF).toByte()
        out[4] = ((len ushr 8) and 0xFF).toByte()
        if (len > 0) {
            System.arraycopy(payload, 0, out, L2_HEADER_SIZE, len)
        }
        val crc = crc16CcittFalse(out, 2, 3 + len)
        out[L2_HEADER_SIZE + len] = (crc and 0xFF).toByte()
        out[L2_HEADER_SIZE + len + 1] = ((crc ushr 8) and 0xFF).toByte()
        return out
    }

    fun encodeL2Json(type: Byte, json: String): ByteArray {
        return encodeL2Frame(type, json.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * Streaming resynchronizing reader for unidirectional L2 frames.
     * On invalid header/length or CRC16 mismatch, increments [crcErrorCount] and immediately
     * resumes searching for 0xAA 0x55 from the byte right after the failed SYNC_0 (0xAA).
     */
    class L2FrameReader(private val input: InputStream) {
        private val readBuf = ByteArray(4096)
        private var accum = ByteArray(8192)
        private var accumPos = 0
        private var accumLen = 0

        @Volatile
        var crcErrorCount: Long = 0L
            private set

        @Volatile
        var validFrameCount: Long = 0L
            private set

        @Volatile
        var droppedGarbageBytes: Long = 0L
            private set

        @Volatile
        var rawBytesRead: Long = 0L
            private set

        @Volatile
        var syncMatchCount: Long = 0L
            private set

        private var syncCountedForCurrentHead = false

        fun nextFrame(): Frame? {
            while (true) {
                val parsed = tryParseFromAccum()
                if (parsed != null) {
                    validFrameCount++
                    return parsed
                }
                if (!fillMore()) {
                    return null
                }
            }
        }

        private fun tryParseFromAccum(): Frame? {
            while (accumLen - accumPos >= 2) {
                if (accum[accumPos] != L2_SYNC_0 || accum[accumPos + 1] != L2_SYNC_1) {
                    accumPos++
                    syncCountedForCurrentHead = false
                    droppedGarbageBytes++
                    continue
                }
                if (!syncCountedForCurrentHead) {
                    syncMatchCount++
                    syncCountedForCurrentHead = true
                }
                val available = accumLen - accumPos
                if (available < L2_HEADER_SIZE) {
                    compact()
                    return null
                }
                val type = accum[accumPos + 2]
                val len = (accum[accumPos + 3].toInt() and 0xFF) or
                    ((accum[accumPos + 4].toInt() and 0xFF) shl 8)

                // Reject implausible payload length (per-type cap prevents false-sync stalls) or unknown type
                val maxLen = when (type) {
                    TYPE_HUD_JSON -> MAX_HUD_JSON_PAYLOAD
                    TYPE_MEDIA_JSON -> MAX_MEDIA_JSON_PAYLOAD
                    else -> 0
                }
                if (maxLen == 0 || len <= 0 || len > maxLen) {
                    crcErrorCount++
                    accumPos += 1
                    syncCountedForCurrentHead = false
                    continue
                }

                val totalLen = L2_HEADER_SIZE + len + L2_TRAILER_SIZE
                if (available < totalLen) {
                    ensureCapacity(totalLen)
                    compact()
                    return null
                }

                val expectedCrc = crc16CcittFalse(accum, accumPos + 2, 3 + len)
                val rxCrc = (accum[accumPos + L2_HEADER_SIZE + len].toInt() and 0xFF) or
                    ((accum[accumPos + L2_HEADER_SIZE + len + 1].toInt() and 0xFF) shl 8)

                if (expectedCrc != rxCrc) {
                    // Drop corrupted frame silently (no ACK/retransmit) and rescan from byte after 0xAA
                    crcErrorCount++
                    accumPos += 1
                    syncCountedForCurrentHead = false
                    continue
                }

                val payload = ByteArray(len)
                System.arraycopy(accum, accumPos + L2_HEADER_SIZE, payload, 0, len)
                accumPos += totalLen
                syncCountedForCurrentHead = false
                if (accumPos == accumLen) {
                    accumPos = 0
                    accumLen = 0
                }
                return Frame(type, payload)
            }
            compact()
            return null
        }

        private fun fillMore(): Boolean {
            compact()
            val space = accum.size - accumLen
            if (space <= 0) {
                ensureCapacity(accum.size * 2)
            }
            val n = try {
                input.read(readBuf, 0, readBuf.size)
            } catch (_: IOException) {
                return false
            }
            if (n <= 0) return false
            rawBytesRead += n.toLong()
            ensureCapacity(accumLen + n)
            System.arraycopy(readBuf, 0, accum, accumLen, n)
            accumLen += n
            return true
        }

        private fun compact() {
            if (accumPos > 0) {
                val remain = accumLen - accumPos
                if (remain > 0) {
                    System.arraycopy(accum, accumPos, accum, 0, remain)
                }
                accumPos = 0
                accumLen = remain
            }
        }

        private fun ensureCapacity(needed: Int) {
            val remain = accumLen - accumPos
            val required = maxOf(needed, remain)
            if (required <= accum.size) return
            var newSize = accum.size
            while (newSize < required) {
                newSize *= 2
            }
            val next = ByteArray(minOf(newSize, L2_MAX_PAYLOAD + 64))
            if (remain > 0) {
                System.arraycopy(accum, accumPos, next, 0, remain)
            }
            accum = next
            accumPos = 0
            accumLen = remain
        }
    }
}
