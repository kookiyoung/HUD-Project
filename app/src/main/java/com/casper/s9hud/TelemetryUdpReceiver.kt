package com.casper.s9hud

import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

class TelemetryUdpReceiver(
    private val port: Int,
    private val onTelemetry: (TelemetryData, TelemetryStats) -> Unit
) {
    @Volatile
    private var running = false
    private var socket: DatagramSocket? = null
    private var worker: Thread? = null

    private val seqFilter = SeqFilter()

    fun start() {
        if (running) return
        running = true
        worker = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            runLoop()
        }, "hud-udp-$port").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        worker?.interrupt()
        worker = null
    }

    private fun runLoop() {
        val buffer = ByteArray(2048)
        val packet = DatagramPacket(buffer, buffer.size)

        var receivedCount = 0L
        var parseErrors = 0L
        var windowStartMs = SystemClock.elapsedRealtime()
        var windowCount = 0
        var currentHz = 0f

        while (running) {
            try {
                val bindPort = this.port
                val ds = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(bindPort))
                    receiveBufferSize = 65536
                    soTimeout = 1000
                }
                socket = ds
                Log.i(TAG, "UDP telemetry listening on :$bindPort")

                while (running && !ds.isClosed) {
                    try {
                        packet.length = buffer.size
                        ds.receive(packet)
                        val nowMs = SystemClock.elapsedRealtime()
                        val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)

                        val data = PacketParser.parseTelemetry(text, nowMs)
                        if (data == null) {
                            parseErrors++
                            continue
                        }

                        if (!seqFilter.shouldAccept(data.seq, nowMs)) {
                            continue
                        }

                        receivedCount++
                        windowCount++
                        val elapsed = nowMs - windowStartMs
                        if (elapsed >= 1000L) {
                            currentHz = windowCount * 1000f / elapsed
                            windowCount = 0
                            windowStartMs = nowMs
                        }

                        onTelemetry(
                            data,
                            TelemetryStats(
                                receivedCount = receivedCount,
                                droppedOutOfOrder = seqFilter.droppedCount,
                                parseErrors = parseErrors,
                                lastSeq = seqFilter.lastSeq,
                                hz = currentHz
                            )
                        )
                    } catch (_: SocketTimeoutException) {
                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs - windowStartMs >= 1500L && windowCount == 0) {
                            currentHz = 0f
                            windowStartMs = nowMs
                        }
                    }
                }
            } catch (e: Exception) {
                if (running) {
                    Log.w(TAG, "UDP socket error on :$port: ${e.message}")
                    try {
                        Thread.sleep(500L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                socket = null
            }
        }
        Log.i(TAG, "UDP telemetry receiver stopped")
    }

    companion object {
        private const val TAG = "CasperHUD"
    }
}
