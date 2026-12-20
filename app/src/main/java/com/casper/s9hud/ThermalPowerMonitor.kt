package com.casper.s9hud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ThermalPowerMonitor(
    private val context: Context,
    private val onState: (ThermalPowerState) -> Unit
) {
    private var registered = false
    private var lastLevel: ThermalLevel = ThermalLevel.NORMAL
    private val accProbe: Pair<Boolean, String> = probeAccHook()

    @Volatile
    private var latestTempC: Float = 0f

    @Volatile
    private var latestBatteryPct: Int = -1

    @Volatile
    private var latestPlugged: Boolean = false

    @Volatile
    private var latestAndroidStatus: Int = BatteryManager.BATTERY_STATUS_UNKNOWN

    @Volatile
    private var hasBatteryBaseline: Boolean = false

    @Volatile
    private var lastAccPollMs: Long = 0L

    @Volatile
    private var lowPowerMode: Boolean = false

    @Volatile
    private var suDenied: Boolean = false

    @Volatile
    private var accResumeCap: Int? = null

    @Volatile
    private var accPauseCap: Int? = null

    @Volatile
    private var accChargeState: String? = null

    private var accExecutor: ScheduledExecutorService? = null
    private var accPollFuture: ScheduledFuture<*>? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            val tempC = tempTenths / 10f
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val pct = if (level >= 0) (level * 100 / scale) else -1
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)

            val prevPct = latestBatteryPct
            val prevPlugged = latestPlugged
            val prevStatus = latestAndroidStatus
            val hadBaseline = hasBatteryBaseline

            latestTempC = tempC
            latestBatteryPct = pct
            latestPlugged = plugged
            latestAndroidStatus = status
            hasBatteryBaseline = true
            lastLevel = evaluateThermalLevel(tempC, lastLevel)

            emitState()

            // Trigger an event-driven ACC refresh only on meaningful battery state changes (throttled >=10s)
            // so Magisk superuser toasts/notifications are not spammed.
            if (hadBaseline && (pct != prevPct || plugged != prevPlugged || status != prevStatus)) {
                triggerAccPollIfDue()
            }
        }
    }

    fun start() {
        if (!registered) {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val sticky = if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            registered = true
            if (sticky != null) {
                receiver.onReceive(context, sticky)
            }
        }
        Log.i(TAG, "Thermal/Power monitor started: accDetected=${accProbe.first} (${accProbe.second})")
        scheduleAccPollingIfEligible()
    }

    fun stop() {
        if (registered) {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
            registered = false
        }
        cancelAccPolling()
        accExecutor?.shutdownNow()
        accExecutor = null
    }

    fun setLowPowerMode(enabled: Boolean) {
        if (lowPowerMode == enabled) return
        lowPowerMode = enabled
        if (enabled) {
            cancelAccPolling()
        } else if (registered) {
            scheduleAccPollingIfEligible()
        }
    }

    private fun scheduleAccPollingIfEligible() {
        if (!accProbe.first || lowPowerMode || suDenied) {
            cancelAccPolling()
            return
        }
        if (accPollFuture != null && accPollFuture?.isCancelled == false && accPollFuture?.isDone == false) {
            return
        }
        val exec = accExecutor ?: Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "hud-acc-poll").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
            }
        }.also { accExecutor = it }

        accPollFuture = exec.scheduleWithFixedDelay(
            {
                val nowMs = SystemClock.elapsedRealtime()
                if (lastAccPollMs == 0L || (nowMs - lastAccPollMs) >= ACC_EVENT_THROTTLE_MS) {
                    pollAccStatusOnce()
                }
            },
            0L,
            ACC_FALLBACK_POLL_INTERVAL_SEC,
            TimeUnit.SECONDS
        )
    }

    private fun triggerAccPollIfDue() {
        if (!accProbe.first || lowPowerMode || suDenied) return
        val nowMs = SystemClock.elapsedRealtime()
        if (lastAccPollMs > 0L && (nowMs - lastAccPollMs) < ACC_EVENT_THROTTLE_MS) return
        val exec = accExecutor ?: return
        try {
            exec.execute {
                val innerNow = SystemClock.elapsedRealtime()
                if (lastAccPollMs == 0L || (innerNow - lastAccPollMs) >= ACC_EVENT_THROTTLE_MS) {
                    pollAccStatusOnce()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun cancelAccPolling() {
        try {
            accPollFuture?.cancel(true)
        } catch (_: Exception) {
        }
        accPollFuture = null
    }

    private fun pollAccStatusOnce() {
        if (!accProbe.first || lowPowerMode || suDenied) return
        lastAccPollMs = SystemClock.elapsedRealtime()
        var process: Process? = null
        try {
            val cmd = "grep -E '^(capacity|resume_capacity|pause_capacity)=' /data/adb/vr25/acc-data/config.txt 2>/dev/null; /sbin/acc -i 2>/dev/null | grep -E '^[[:space:]]*STATUS=' | head -n 1"
            process = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()

            val outputRef = AtomicReference("")
            val readerThread = Thread({
                try {
                    val text = process.inputStream.bufferedReader().use { it.readText() }
                    outputRef.set(text)
                } catch (_: Exception) {
                }
            }, "hud-acc-read").apply {
                isDaemon = true
                start()
            }

            val finished = process.waitFor(SU_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                Log.w(TAG, "ACC status poll timed out after ${SU_TIMEOUT_MS}ms")
                return
            }
            readerThread.join(300L)

            val exitCode = process.exitValue()
            if (exitCode != 0) {
                suDenied = true
                cancelAccPolling()
                Log.w(TAG, "ACC su query returned exit=$exitCode; disabling periodic polling to avoid popups")
                emitState()
                return
            }

            val output = outputRef.get()
            val range = parseAccCapacityRange(output)
            val chargeState = parseAccChargeStatus(output)
            if (range != null) {
                accResumeCap = range.first
                accPauseCap = range.second
            }
            if (chargeState != null) {
                accChargeState = chargeState
            }
            Log.d(TAG, "ACC poll: range=$range state=$chargeState")
            emitState()
        } catch (e: Exception) {
            suDenied = true
            cancelAccPolling()
            Log.w(TAG, "ACC su query unavailable (${e.message}); falling back to non-root status")
            emitState()
        } finally {
            try {
                process?.destroy()
            } catch (_: Exception) {
            }
        }
    }

    private fun emitState() {
        val fallbackStatus = mapAndroidStatus(latestAndroidStatus)
        val summary = if (accProbe.first && suDenied && accResumeCap == null && accPauseCap == null) {
            "ACC 감지됨 (권한 필요)"
        } else {
            formatAccSummary(
                accDetected = accProbe.first,
                resumeCap = accResumeCap,
                pauseCap = accPauseCap,
                chargeState = accChargeState,
                fallbackStatus = fallbackStatus
            )
        }
        val warning = shouldWarnUnprotectedCharge(
            accDetected = accProbe.first,
            batteryPct = latestBatteryPct,
            isPlugged = latestPlugged
        )
        onState(
            ThermalPowerState(
                tempC = latestTempC,
                batteryPct = latestBatteryPct,
                isPlugged = latestPlugged,
                thermalLevel = lastLevel,
                accDetected = accProbe.first,
                accStatusSummary = summary,
                accResumeCap = accResumeCap,
                accPauseCap = accPauseCap,
                accChargeState = accChargeState,
                chargeLimitWarning = warning
            )
        )
    }

    private fun mapAndroidStatus(status: Int): String {
        return when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "CHG"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "DISCHG"
            BatteryManager.BATTERY_STATUS_FULL -> "FULL"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "IDLE"
            else -> "WAIT"
        }
    }

    /**
     * Read-only non-root check for Magisk + ACC installation.
     * Never invokes `su` during startup.
     */
    private fun probeAccHook(): Pair<Boolean, String> {
        val candidates = listOf(
            "/dev/.vr25/acc",
            "/sbin/acc",
            "/dev/.vr25/acc/acc",
            "/dev/.vr25/acc/acc.sh",
            "/data/adb/vr25/acc/acc.sh",
            "/data/adb/modules/acc"
        )
        val found = candidates.firstOrNull { path ->
            try {
                Files.exists(Paths.get(path), LinkOption.NOFOLLOW_LINKS)
            } catch (_: Exception) {
                try {
                    File(path).exists()
                } catch (_: Exception) {
                    false
                }
            }
        }
        return if (found != null) {
            true to found
        } else {
            false to "non-root"
        }
    }

    companion object {
        private const val TAG = "CasperHUD"
        private const val ACC_FALLBACK_POLL_INTERVAL_SEC = 300L
        private const val ACC_EVENT_THROTTLE_MS = 10_000L
        private const val SU_TIMEOUT_MS = 2500L
        private const val VBUS_PATH = "/sys/class/sec/switch/vbus_value"

        const val CAUTION_TEMP_C = 40.0f
        const val CAUTION_RELEASE_C = 38.5f
        const val CRITICAL_TEMP_C = 45.0f
        const val CRITICAL_RELEASE_C = 43.5f
        const val HIGH_CHARGE_WARN_PCT = 80

        fun evaluateThermalLevel(tempC: Float, previous: ThermalLevel): ThermalLevel {
            return when {
                tempC >= CRITICAL_TEMP_C -> ThermalLevel.CRITICAL
                tempC >= CAUTION_TEMP_C -> {
                    if (previous == ThermalLevel.CRITICAL && tempC >= CRITICAL_RELEASE_C) {
                        ThermalLevel.CRITICAL
                    } else {
                        ThermalLevel.CAUTION
                    }
                }
                else -> when (previous) {
                    ThermalLevel.CRITICAL -> if (tempC >= CRITICAL_RELEASE_C) ThermalLevel.CRITICAL else ThermalLevel.CAUTION
                    ThermalLevel.CAUTION -> if (tempC >= CAUTION_RELEASE_C) ThermalLevel.CAUTION else ThermalLevel.NORMAL
                    ThermalLevel.NORMAL -> ThermalLevel.NORMAL
                }
            }
        }

        fun parseAccCapacityRange(configText: String): Pair<Int, Int>? {
            // vr25 ACC format: capacity=(shutdown cooldown resume pause sync mask)
            val tupleMatch = Regex("""(?m)^capacity=\(\s*\d+\s+\d+\s+(\d+)\s+(\d+)\b""").find(configText)
            if (tupleMatch != null) {
                val resume = tupleMatch.groupValues[1].toIntOrNull()
                val pause = tupleMatch.groupValues[2].toIntOrNull()
                if (resume != null && pause != null && resume in 0..100 && pause in 0..100) {
                    return resume to pause
                }
            }
            val resumeKv = Regex("""(?m)^resume_capacity=(\d+)""").find(configText)?.groupValues?.get(1)?.toIntOrNull()
            val pauseKv = Regex("""(?m)^pause_capacity=(\d+)""").find(configText)?.groupValues?.get(1)?.toIntOrNull()
            if (resumeKv != null && pauseKv != null && resumeKv in 0..100 && pauseKv in 0..100) {
                return resumeKv to pauseKv
            }
            return null
        }

        fun parseAccChargeStatus(accInfoOutput: String): String? {
            val match = Regex("""(?m)^\s*STATUS=([^\r\n]+)""").find(accInfoOutput) ?: return null
            return when (match.groupValues[1].trim().lowercase()) {
                "idle", "not charging" -> "IDLE"
                "charging" -> "CHG"
                "discharging" -> "DISCHG"
                "full" -> "FULL"
                else -> null
            }
        }

        fun formatAccSummary(
            accDetected: Boolean,
            resumeCap: Int?,
            pauseCap: Int?,
            chargeState: String?,
            fallbackStatus: String
        ): String {
            if (!accDetected) {
                return "비루팅 (ACC 대기)"
            }
            val state = chargeState ?: fallbackStatus
            return if (resumeCap != null && pauseCap != null) {
                "ACC $resumeCap-$pauseCap% ($state)"
            } else {
                "ACC 감지됨 ($state)"
            }
        }

        fun shouldWarnUnprotectedCharge(accDetected: Boolean, batteryPct: Int, isPlugged: Boolean): Boolean {
            return !accDetected && isPlugged && batteryPct >= HIGH_CHARGE_WARN_PCT
        }

        /**
         * Reads Samsung S9 VBUS voltage indicator (/sys/class/sec/switch/vbus_value).
         * Returns true if external 5V+ is present (even when ACC batt_slate_mode drops usb/online to 0),
         * false if clearly absent (0..3), or null if unreadable/unsupported.
         */
        fun isExternalVbusPresent(): Boolean? {
            return try {
                val file = File(VBUS_PATH)
                if (!file.exists() || !file.canRead()) return null
                val raw = file.readText().trim()
                val v = raw.toIntOrNull() ?: return null
                v >= 4
            } catch (_: Exception) {
                null
            }
        }
    }
}
