package com.casper.s9hud

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Binary length-prefixed framing codec over USB AOA / Bulk stream.
 *
 * Frame layout:
 *   [0..3]  Magic ASCII "CHUD" (0x43, 0x48, 0x55, 0x44)
 *   [4]     Frame type (1 byte):
 *             0x01 = Telemetry JSON (UTF-8, reuses existing {"type":"telemetry",...})
 *             0x02 = Media JSON (UTF-8, reuses existing {"type":"media",...})
 *             0x03 = Media ACK JSON (S9 -> Gen5W)
 *             0x04 = Camera frame binary (1B fmt + 2B w + 2B h + 4B seq + 8B sentMs + payload)
 *             0x05 = Camera / Ping ACK JSON (S9 -> Gen5W)
 *   [5..8]  Payload length (unsigned big-endian 32-bit int, 0..MAX_PAYLOAD_BYTES)
 *   [9..]   Payload bytes
 */
object UsbFrameCodec {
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

    const val CAM_FMT_JPEG = 1
    const val CAM_FMT_NV21 = 2
    const val CAM_FMT_RGB565 = 3
    const val CAM_HEADER_SIZE = 17

    const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024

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
        if (len > 0) {
            System.arraycopy(payload, 0, out, HEADER_SIZE, len)
        }
        return out
    }

    fun writeJsonFrame(out: OutputStream, type: Byte, json: String) {
        val frame = encodeFrame(type, json.toByteArray(StandardCharsets.UTF_8))
        out.write(frame)
        out.flush()
    }

    /**
     * Reads the next valid CHUD frame from [input], resynchronizing across any leading garbage bytes.
     * Returns null on clean EOF.
     */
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
        if (!readFully(input, meta, 0, 5)) return null
        val type = meta[0]
        val len = ((meta[1].toInt() and 0xFF) shl 24) or
            ((meta[2].toInt() and 0xFF) shl 16) or
            ((meta[3].toInt() and 0xFF) shl 8) or
            (meta[4].toInt() and 0xFF)
        if (len < 0 || len > MAX_PAYLOAD_BYTES) {
            return null
        }

        val payload = ByteArray(len)
        if (len > 0 && !readFully(input, payload, 0, len)) {
            return null
        }
        return Frame(type, payload)
    }

    fun encodeCameraPayload(
        format: Int,
        width: Int,
        height: Int,
        seq: Int,
        sentElapsedMs: Long,
        pixelBytes: ByteArray
    ): ByteArray {
        val out = ByteArray(CAM_HEADER_SIZE + pixelBytes.size)
        out[0] = (format and 0xFF).toByte()
        out[1] = ((width ushr 8) and 0xFF).toByte()
        out[2] = (width and 0xFF).toByte()
        out[3] = ((height ushr 8) and 0xFF).toByte()
        out[4] = (height and 0xFF).toByte()
        out[5] = ((seq ushr 24) and 0xFF).toByte()
        out[6] = ((seq ushr 16) and 0xFF).toByte()
        out[7] = ((seq ushr 8) and 0xFF).toByte()
        out[8] = (seq and 0xFF).toByte()
        for (i in 0 until 8) {
            out[9 + i] = ((sentElapsedMs ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        if (pixelBytes.isNotEmpty()) {
            System.arraycopy(pixelBytes, 0, out, CAM_HEADER_SIZE, pixelBytes.size)
        }
        return out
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

    private fun readFully(input: InputStream, buf: ByteArray, offset: Int, length: Int): Boolean {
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
}
