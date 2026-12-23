package com.casper.s9hud

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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

    const val TYPE_HUD_JSON: Byte = 0x01
    const val TYPE_MEDIA_JSON: Byte = 0x02

    // Legacy CHUD/camera constants preserved untouched so unused MediaTcpServer compiles
    const val MAGIC_0: Byte = 0x43 // 'C'
    const val MAGIC_1: Byte = 0x48 // 'H'
    const val MAGIC_2: Byte = 0x55 // 'U'
    const val MAGIC_3: Byte = 0x44 // 'D'
    const val HEADER_SIZE = 9
    const val TYPE_TELEMETRY: Byte = 0x01
    const val TYPE_MEDIA: Byte = 0x02
    const val TYPE_MEDIA_ACK: Byte = 0x03
    const val TYPE_CAMERA: Byte = 0x04
    const val TYPE_CAMERA_ACK: Byte = 0x05
    const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024

    // Legacy camera constants & payload decoder kept intact so existing camera code compiles untouched
    const val CAM_FMT_JPEG = 1
    const val CAM_FMT_NV21 = 2
    const val CAM_FMT_RGB565 = 3
    const val CAM_HEADER_SIZE = 17

    data class Frame(
        val type: Byte,
        val payload: ByteArray
    )

    data class CameraPayload(
        val format: Int,
        val width: Int,
        val height: Int,
        val seq: Int,
        val sentElapsedMs: Long,
        val data: ByteArray,
        val dataOffset: Int,
        val dataLength: Int
    )

    /**
     * CRC-16/CCITT-FALSE: polynomial 0x1021, init 0xFFFF, MSB-first, no reflect, no final XOR.
     */
    fun crc16CcittFalse(data: ByteArray, offset: Int, length: Int): Int {
        var crc = 0xFFFF
        val end = offset + length
        for (i in offset until end) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            for (bit in 0 until 8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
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
                    droppedGarbageBytes++
                    continue
                }
                val available = accumLen - accumPos
                if (available < L2_HEADER_SIZE) {
                    compact()
                    return null
                }
                val type = accum[accumPos + 2]
                val len = (accum[accumPos + 3].toInt() and 0xFF) or
                    ((accum[accumPos + 4].toInt() and 0xFF) shl 8)

                // Reject implausible payload length or unknown type quickly and resync after 0xAA
                if (len <= 0 || len > L2_MAX_PAYLOAD || (type != TYPE_HUD_JSON && type != TYPE_MEDIA_JSON)) {
                    crcErrorCount++
                    accumPos += 1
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
                    continue
                }

                val payload = ByteArray(len)
                System.arraycopy(accum, accumPos + L2_HEADER_SIZE, payload, 0, len)
                accumPos += totalLen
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

    // Legacy camera payload decoder & CHUD helpers retained so existing unused files compile untouched
    fun encodeFrame(type: Byte, payload: ByteArray): ByteArray {
        val len = payload.size
        require(len in 0..MAX_PAYLOAD_BYTES) { "Payload length out of range: $len" }
        val out = ByteArray(HEADER_SIZE + len)
        out[0] = MAGIC_0
        out[1] = MAGIC_1
        out[2] = MAGIC_2
        out[3] = MAGIC_3
        out[4] = type
        out[5] = ((len ushr 24) and 0xFF).toByte()
        out[6] = ((len ushr 16) and 0xFF).toByte()
        out[7] = ((len ushr 8) and 0xFF).toByte()
        out[8] = (len and 0xFF).toByte()
        if (len > 0) System.arraycopy(payload, 0, out, HEADER_SIZE, len)
        return out
    }

    fun writeJsonFrame(out: OutputStream, type: Byte, json: String) {
        val frame = encodeFrame(type, json.toByteArray(StandardCharsets.UTF_8))
        out.write(frame)
        out.flush()
    }

    fun readNextFrame(input: InputStream): Frame? {
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) return null
            val byteVal = b.toByte()
            val expected = when (matched) {
                0 -> MAGIC_0
                1 -> MAGIC_1
                2 -> MAGIC_2
                else -> MAGIC_3
            }
            matched = when {
                byteVal == expected -> matched + 1
                byteVal == MAGIC_0 -> 1
                else -> 0
            }
        }
        val meta = ByteArray(5)
        if (!readFullyLegacy(input, meta, 0, 5)) return null
        val type = meta[0]
        val len = ((meta[1].toInt() and 0xFF) shl 24) or
            ((meta[2].toInt() and 0xFF) shl 16) or
            ((meta[3].toInt() and 0xFF) shl 8) or
            (meta[4].toInt() and 0xFF)
        if (len < 0 || len > MAX_PAYLOAD_BYTES) return null
        val payload = ByteArray(len)
        if (len > 0 && !readFullyLegacy(input, payload, 0, len)) return null
        return Frame(type, payload)
    }

    private fun readFullyLegacy(input: InputStream, buf: ByteArray, offset: Int, length: Int): Boolean {
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val read = try {
                input.read(buf, pos, end - pos)
            } catch (_: EOFException) {
                return false
            }
            if (read < 0) return false
            pos += read
        }
        return true
    }

    fun decodeCameraPayload(payload: ByteArray): CameraPayload? {
        if (payload.size < CAM_HEADER_SIZE) return null
        val format = payload[0].toInt() and 0xFF
        val width = ((payload[1].toInt() and 0xFF) shl 8) or (payload[2].toInt() and 0xFF)
        val height = ((payload[3].toInt() and 0xFF) shl 8) or (payload[4].toInt() and 0xFF)
        val seq = ((payload[5].toInt() and 0xFF) shl 24) or
            ((payload[6].toInt() and 0xFF) shl 16) or
            ((payload[7].toInt() and 0xFF) shl 8) or
            (payload[8].toInt() and 0xFF)
        var sentMs = 0L
        for (i in 0 until 8) {
            sentMs = (sentMs shl 8) or (payload[9 + i].toLong() and 0xFFL)
        }
        if (width <= 0 || height <= 0 || width > 1920 || height > 1080) return null
        return CameraPayload(
            format = format,
            width = width,
            height = height,
            seq = seq,
            sentElapsedMs = sentMs,
            data = payload,
            dataOffset = CAM_HEADER_SIZE,
            dataLength = payload.size - CAM_HEADER_SIZE
        )
    }
}
