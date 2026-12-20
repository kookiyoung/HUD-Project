package com.casper.s9hud

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10

/**
 * Ambient light sensor controller tuned for Galaxy S9 (TMD4906 lux Sensor) behind a tinted windshield.
 * - Maps <= 5 lux (dark/night/tunnel) to 30% (0.30f) and >= 6000 lux (daylight) to 100% (1.00f).
 * - Uses logarithmic interpolation and asymmetric exponential smoothing (fast up, gentle down).
 * - Runs a self-stopping 200ms main-handler smoothing loop because TMD4906 is an on-change sensor.
 */
class AmbientLightController(
    context: Context,
    private val onBrightnessChanged: (lux: Float, brightness: Float) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val lightSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val handler = Handler(Looper.getMainLooper())

    private var registered = false
    private var lastTickMs = 0L
    private var lastNotifiedBrightness = -1f
    private var tickScheduled = false

    val isAvailable: Boolean
        get() = lightSensor != null

    @Volatile
    var hasReading: Boolean = false
        private set

    @Volatile
    var lastLux: Float = -1f
        private set

    @Volatile
    var currentBrightness: Float = MAX_BRIGHTNESS
        private set

    @Volatile
    var targetBrightness: Float = MAX_BRIGHTNESS
        private set

    private val smoothingRunnable = object : Runnable {
        override fun run() {
            tickScheduled = false
            if (!registered || !hasReading) return

            val nowMs = SystemClock.elapsedRealtime()
            val dtSec = if (lastTickMs > 0L) (nowMs - lastTickMs) / 1000f else STEP_INTERVAL_MS / 1000f
            lastTickMs = nowMs

            val target = targetBrightness
            val next = stepSmoothBrightness(currentBrightness, target, dtSec)
            currentBrightness = next

            val settled = abs(target - next) <= SETTLE_EPSILON
            val delta = abs(next - lastNotifiedBrightness)
            if (delta >= NOTIFY_DEADBAND || (settled && delta > 0.0001f)) {
                lastNotifiedBrightness = next
                onBrightnessChanged(lastLux, next)
            }

            if (!settled) {
                tickScheduled = true
                handler.postDelayed(this, STEP_INTERVAL_MS)
            } else {
                lastTickMs = 0L
            }
        }
    }

    fun start() {
        if (registered) return
        val sensor = lightSensor
        if (sensorManager == null || sensor == null) {
            Log.w(TAG, "Ambient light sensor (Sensor.TYPE_LIGHT) unavailable")
            return
        }
        val ok = sensorManager.registerListener(this, sensor, SAMPLING_PERIOD_US, handler)
        if (ok) {
            registered = true
            Log.i(TAG, "Light sensor registered: ${sensor.name} (sampling=${SAMPLING_PERIOD_US}us)")
            if (hasReading && abs(targetBrightness - currentBrightness) > SETTLE_EPSILON) {
                scheduleSmoothingTick()
            }
        } else {
            Log.w(TAG, "Failed to register light sensor listener: ${sensor.name}")
        }
    }

    fun stop() {
        if (!registered) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Exception) {
        }
        registered = false
        cancelSmoothingTick()
        Log.i(TAG, "Light sensor unregistered")
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor?.type != Sensor.TYPE_LIGHT) return
        if (event.values.isEmpty()) return

        val lux = event.values[0].coerceAtLeast(0f)
        val target = luxToBrightness(lux)
        lastLux = lux
        targetBrightness = target

        if (!hasReading) {
            currentBrightness = target
            lastNotifiedBrightness = target
            hasReading = true
            Log.i(
                TAG,
                "Initial ambient light: ${"%.1f".format(lux)} lux -> ${(target * 100).toInt()}%"
            )
            onBrightnessChanged(lux, currentBrightness)
            return
        }

        if (abs(target - currentBrightness) > SETTLE_EPSILON) {
            scheduleSmoothingTick()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No action required for light sensor accuracy changes
    }

    private fun scheduleSmoothingTick() {
        if (tickScheduled || !registered) return
        lastTickMs = SystemClock.elapsedRealtime()
        tickScheduled = true
        handler.postDelayed(smoothingRunnable, STEP_INTERVAL_MS)
    }

    private fun cancelSmoothingTick() {
        if (tickScheduled) {
            handler.removeCallbacks(smoothingRunnable)
            tickScheduled = false
        }
        lastTickMs = 0L
    }

    companion object {
        private const val TAG = "CasperHUD"
        private const val SAMPLING_PERIOD_US = 200_000 // 5Hz matching S9 TMD4906

        const val MIN_BRIGHTNESS = 0.30f
        const val MAX_BRIGHTNESS = 1.00f
        const val MIN_LUX = 5.0f
        const val MAX_LUX = 6000.0f
        const val TAU_UP_SEC = 0.8f
        const val TAU_DOWN_SEC = 2.5f
        const val STEP_INTERVAL_MS = 200L
        const val SETTLE_EPSILON = 0.005f
        const val NOTIFY_DEADBAND = 0.015f

        fun luxToBrightness(lux: Float): Float {
            if (!lux.isFinite() || lux <= MIN_LUX) return MIN_BRIGHTNESS
            if (lux >= MAX_LUX) return MAX_BRIGHTNESS
            val minLog = log10(MIN_LUX + 1f)
            val maxLog = log10(MAX_LUX + 1f)
            val t = ((log10(lux + 1f) - minLog) / (maxLog - minLog)).coerceIn(0f, 1f)
            return (MIN_BRIGHTNESS + t * (MAX_BRIGHTNESS - MIN_BRIGHTNESS))
                .coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        }

        fun stepSmoothBrightness(current: Float, target: Float, dtSec: Float): Float {
            val diff = target - current
            if (abs(diff) <= SETTLE_EPSILON) return target
            val tau = if (diff > 0f) TAU_UP_SEC else TAU_DOWN_SEC
            val alpha = (1f - exp(-dtSec.coerceIn(0.05f, 2.0f) / tau)).coerceIn(0.05f, 1f)
            val next = current + diff * alpha
            return if (abs(target - next) <= SETTLE_EPSILON) {
                target
            } else {
                next.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
            }
        }
    }
}
