package com.casper.s9hud

import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Isolated low-priority media & album-art server.
 * Supports BOTH:
 *  - Raw NDJSON over TCP (one JSON line per request, JSON line response)
 *  - HTTP POST /media (Content-Length body, HTTP/1.1 200 OK JSON response)
 * Completely decoupled from the UDP telemetry thread so large base64 images never stall speed/TBT.
 */
class MediaTcpServer(
    private val port: Int,
    private val artCache: AlbumArtCache,
    private val onMedia: (MediaData) -> Unit
) {
    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val workerPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hud-media-worker").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    fun start() {
        if (running) return
        running = true
        acceptThread = Thread({
            runAcceptLoop()
        }, "hud-tcp-$port").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        workerPool.shutdownNow()
    }

    private fun runAcceptLoop() {
        while (running) {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    soTimeout = 1000
                    bind(InetSocketAddress(port))
                }
                serverSocket = ss
                Log.i(TAG, "TCP/HTTP media server listening on :$port")

                while (running && !ss.isClosed) {
                    try {
                        val client = ss.accept()
                        workerPool.execute { handleClient(client) }
                    } catch (_: SocketTimeoutException) {
                        // Loop to check running flag
                    }
                }
            } catch (e: Exception) {
                if (running) {
                    Log.w(TAG, "Media server error on :$port: ${e.message}")
                    try {
                        Thread.sleep(500L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } finally {
                try {
                    serverSocket?.close()
                } catch (_: Exception) {
                }
                serverSocket = null
            }
        }
        Log.i(TAG, "TCP/HTTP media server stopped")
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = CLIENT_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream())
                val output = BufferedOutputStream(s.getOutputStream())

                val firstLine = readLineLimited(input, MAX_LINE_BYTES) ?: return
                if (firstLine.isBlank()) return

                if (firstLine.startsWith("POST ") || firstLine.startsWith("PUT ")) {
                    handleHttp(firstLine, input, output)
                } else {
                    handleNdjson(firstLine, output)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Media client error: ${e.message}")
            }
        }
    }

    private fun handleHttp(requestLine: String, input: BufferedInputStream, output: BufferedOutputStream) {
        var contentLength = -1
        while (true) {
            val header = readLineLimited(input, MAX_HEADER_LINE_BYTES) ?: break
            if (header.isEmpty()) break
            val colon = header.indexOf(':')
            if (colon > 0) {
                val name = header.substring(0, colon).trim().lowercase()
                val value = header.substring(colon + 1).trim()
                if (name == "content-length") {
                    contentLength = value.toIntOrNull() ?: -1
                }
            }
        }

        if (contentLength <= 0 || contentLength > MAX_PAYLOAD_BYTES) {
            writeHttpResponse(output, 400, """{"ok":false,"error":"invalid_content_length"}""")
            return
        }

        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read < 0) break
            offset += read
        }
        val body = String(bodyBytes, 0, offset, StandardCharsets.UTF_8)
        Log.d(TAG, "HTTP media request: $requestLine (${offset}B)")
        val responseJson = processMediaJson(body)
        writeHttpResponse(output, 200, responseJson)
    }

    private fun handleNdjson(line: String, output: BufferedOutputStream) {
        val responseJson = processMediaJson(line)
        val bytes = (responseJson + "\n").toByteArray(StandardCharsets.UTF_8)
        output.write(bytes)
        output.flush()
    }

    private fun processMediaJson(jsonText: String): String {
        val parsed = PacketParser.parseMedia(jsonText)
            ?: return """{"ok":false,"error":"invalid_media_json"}"""

        val artwork = if (parsed.artBase64 != null) {
            artCache.decodeAndPut(parsed.trackId, parsed.artBase64)
        } else {
            artCache.get(parsed.trackId)
        }
        val fromCache = parsed.artBase64 == null && artwork != null
        val artCached = artwork != null

        onMedia(
            MediaData(
                trackId = parsed.trackId,
                title = parsed.title,
                artist = parsed.artist,
                artwork = artwork,
                fromCache = fromCache,
                updatedAtMs = SystemClock.elapsedRealtime()
            )
        )

        return JSONObject()
            .put("ok", true)
            .put("track_id", parsed.trackId)
            .put("art_cached", artCached)
            .put("from_cache", fromCache)
            .put("need_art", !artCached)
            .toString()
    }

    private fun writeHttpResponse(output: BufferedOutputStream, statusCode: Int, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val reason = if (statusCode == 200) "OK" else "Bad Request"
        val headers = "HTTP/1.1 $statusCode $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    private fun readLineLimited(input: BufferedInputStream, maxBytes: Int): String? {
        val baos = ByteArrayOutputStream(256)
        var count = 0
        while (count < maxBytes) {
            val b = input.read()
            if (b < 0) {
                return if (baos.size() == 0) null else baos.toString(StandardCharsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val raw = baos.toByteArray()
                val end = if (raw.isNotEmpty() && raw[raw.size - 1] == '\r'.code.toByte()) raw.size - 1 else raw.size
                return String(raw, 0, end, StandardCharsets.UTF_8)
            }
            baos.write(b)
            count++
        }
        throw IllegalArgumentException("Line exceeded $maxBytes bytes")
    }

    companion object {
        private const val TAG = "CasperHUD"
        private const val CLIENT_TIMEOUT_MS = 5000
        private const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024
        private const val MAX_LINE_BYTES = 2 * 1024 * 1024
        private const val MAX_HEADER_LINE_BYTES = 8192
    }
}
