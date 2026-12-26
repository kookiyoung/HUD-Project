package com.casper.s9hud

import android.animation.ValueAnimator
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10

/**
 * Pure testable time-window median + dual-threshold hysteresis engine for Day/Night HUD switching.
 * - Filters out transient headlight/streetlight spikes using the median of the last 5s samples.
 * - Enters Night when median <= 50 lux persists for nightHoldMs (default 5000ms, tunnel-fast 2500ms).
 * - Returns to Day when median >= 200 lux persists for dayHoldMs (default 5000ms).
 */
class DayNightHysteresisEngine(
    private val windowMs: Long = 5000L,
    private val nightThresholdLux: Float = 50f,
    private val dayThresholdLux: Float = 200f,
    private var nightHoldMs: Long = 5000L,
    private val dayHoldMs: Long = 5000L
) {
    private val samples = ArrayDeque<Pair<Long, Float>>()

    var isNight: Boolean = false
        private set

    var medianLux: Float = -1f
        private set

    private var candidateSinceMs: Long = -1L
    private var candidateNight: Boolean = false

    fun setNightHoldMs(holdMs: Long) {
        nightHoldMs = holdMs.coerceIn(1000L, 10000L)
    }

    fun reset(initialNight: Boolean = false) {
        samples.clear()
        isNight = initialNight
        medianLux = -1f
        candidateSinceMs = -1L
        candidateNight = initialNight
    }

    /**
     * Feeds a raw lux reading at monotonic timestamp `nowMs`.
     * @return true if Day/Night state toggled on this sample.
     */
    fun addSample(lux: Float, nowMs: Long): Boolean {
        val cleanLux = if (lux.isFinite()) lux.coerceAtLeast(0f) else 0f
        samples.addLast(nowMs to cleanLux)
        val cutoff = nowMs - windowMs
        while (samples.isNotEmpty() && samples.first().first < cutoff) {
            samples.removeFirst()
        }
        medianLux = computeMedian()
        return evaluateState(nowMs)
    }

    /**
     * Evaluates elapsed hold duration even when an on-change light sensor stays silent.
     */
    fun evaluateAt(nowMs: Long): Boolean {
        if (samples.isEmpty()) return false
        return evaluateState(nowMs)
    }

    private fun evaluateState(nowMs: Long): Boolean {
        val med = medianLux
        if (med < 0f) return false

        val desired = when {
            !isNight && med <= nightThresholdLux -> true
            isNight && med >= dayThresholdLux -> false
            else -> isNight
        }

        if (desired == isNight) {
            candidateSinceMs = -1L
            candidateNight = isNight
            return false
        }

        if (candidateSinceMs < 0L || candidateNight != desired) {
            candidateSinceMs = nowMs
            candidateNight = desired
            return false
        }

        val requiredHold = if (desired) nightHoldMs else dayHoldMs
        if (nowMs - candidateSinceMs >= requiredHold) {
            isNight = desired
            candidateSinceMs = -1L
            return true
        }
        return false
    }

    private fun computeMedian(): Float {
        val n = samples.size
        if (n == 0) return -1f
        val sorted = FloatArray(n)
        var i = 0
        for (s in samples) {
            sorted[i++] = s.second
        }
        sorted.sort()
        return if (n % 2 == 1) {
            sorted[n / 2]
        } else {
            (sorted[n / 2 - 1] + sorted[n / 2]) * 0.5f
        }
    }
}

/**
 * Ambient light sensor controller tuned for Galaxy S9 (TMD4906 lux Sensor) behind a tinted windshield.
 * - Uses 5s median filtering + dual-threshold hysteresis (<=50 lux Night / >=200 lux Day).
 * - Animates brightness and nightBlend smoothly via ValueAnimator over 1.2s (Spec Section 4).
 * - Supports Day 1.0f (or HBM BRIGHTNESS_OVERRIDE_NONE) and configurable Night 0.15f..0.25f.
 */
class AmbientLightController(
    context: Context,
    private val onBrightnessChanged: (lux: Float, brightness: Float) -> Unit,
    private val onDayNightTransition: ((isNight: Boolean, nightBlend: Float, brightness: Float) -> Unit)? = null
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val lightSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val handler = Handler(Looper.getMainLooper())

    private val hysteresis = DayNightHysteresisEngine()
    private var transitionAnimator: ValueAnimator? = null

    private var registered = false
    private var evalScheduled = false
    private var forceMode: Int = HudPrefs.DAY_NIGHT_AUTO

    // In this architecture, hardware screenBrightness stays 100% (1.0f / HBM),
    // and nightBrightness scales the BMW orange Night palette RGB values (default 0.70f = 70%).
    var nightBrightness: Float = HudColorPalette.DEFAULT_NIGHT_RATIO
        set(value) {
            field = value.coerceIn(0.30f, 0.90f)
            if (isNightMode) {
                onBrightnessChanged(lastLux.coerceAtLeast(0f), MAX_BRIGHTNESS)
                onDayNightTransition?.invoke(true, nightBlend, MAX_BRIGHTNESS)
            }
        }

    var dayHbmEnabled: Boolean = false
        set(value) {
            field = value
            if (!isNightMode) {
                onBrightnessChanged(lastLux.coerceAtLeast(0f), currentBrightness)
                onDayNightTransition?.invoke(false, nightBlend, currentBrightness)
            }
        }

    var tunnelFastNight: Boolean = true
        set(value) {
            field = value
            hysteresis.setNightHoldMs(if (value) TUNNEL_NIGHT_HOLD_MS else DEFAULT_HOLD_MS)
        }

    val isAvailable: Boolean
        get() = lightSensor != null

    @Volatile
    var hasReading: Boolean = false
        private set

    @Volatile
    var lastLux: Float = -1f
        private set

    @Volatile
    var medianLux: Float = -1f
        private set

    @Volatile
    var isNightMode: Boolean = false
        private set

    @Volatile
    var nightBlend: Float = 0f
        private set

    @Volatile
    var currentBrightness: Float = MAX_BRIGHTNESS
        private set

    @Volatile
    var targetBrightness: Float = MAX_BRIGHTNESS
        private set

    private val evalRunnable = object : Runnable {
        override fun run() {
            evalScheduled = false
            if (!registered) return
            if (forceMode == HudPrefs.DAY_NIGHT_AUTO && hasReading) {
                val toggled = hysteresis.evaluateAt(SystemClock.elapsedRealtime())
                medianLux = hysteresis.medianLux
                if (toggled) {
                    applyDayNightTarget(hysteresis.isNight, animate = true)
                }
            }
            if (registered) {
                evalScheduled = true
                handler.postDelayed(this, EVAL_INTERVAL_MS)
            }
        }
    }

    fun setDayNightMode(mode: Int, animate: Boolean = true) {
        forceMode = mode.coerceIn(0, 2)
        when (forceMode) {
            HudPrefs.DAY_NIGHT_FORCE_DAY -> applyDayNightTarget(false, animate)
            HudPrefs.DAY_NIGHT_FORCE_NIGHT -> applyDayNightTarget(true, animate)
            else -> applyDayNightTarget(hysteresis.isNight, animate)
        }
    }

    fun getTargetWindowBrightness(): Float {
        return if (!isNightMode && dayHbmEnabled) {
            -1.0f // WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE (auto HBM)
        } else {
            MAX_BRIGHTNESS // Always keep hardware brightness at 100%; Night dims RGB values only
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
            hysteresis.setNightHoldMs(if (tunnelFastNight) TUNNEL_NIGHT_HOLD_MS else DEFAULT_HOLD_MS)
            scheduleEvalTick()
            Log.i(TAG, "Light sensor registered: ${sensor.name} (5s median + hysteresis)")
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
        cancelEvalTick()
        cancelAnimator()
        Log.i(TAG, "Light sensor unregistered")
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor?.type != Sensor.TYPE_LIGHT) return
        if (event.values.isEmpty()) return

        val lux = event.values[0].coerceAtLeast(0f)
        val nowMs = SystemClock.elapsedRealtime()
        lastLux = lux
        val toggled = hysteresis.addSample(lux, nowMs)
        medianLux = hysteresis.medianLux

        if (!hasReading) {
            hasReading = true
            if (forceMode == HudPrefs.DAY_NIGHT_AUTO) {
                val initNight = lux <= 50f
                hysteresis.reset(initNight)
                hysteresis.addSample(lux, nowMs)
                applyDayNightTarget(initNight, animate = false)
            }
            Log.i(TAG, "Initial ambient light: ${"%.1f".format(lux)} lux -> night=$isNightMode")
            return
        }

        if (forceMode == HudPrefs.DAY_NIGHT_AUTO && toggled) {
            applyDayNightTarget(hysteresis.isNight, animate = true)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No action required
    }

    private fun applyDayNightTarget(targetNight: Boolean, animate: Boolean) {
        isNightMode = targetNight
        val targetBlend = if (targetNight) 1.0f else 0.0f
        val targetBright = MAX_BRIGHTNESS // Hardware backlight stays 100%; RGB palette carries Night 50% ratio
        targetBrightness = targetBright

        cancelAnimator()

        if (!animate || abs(nightBlend - targetBlend) < 0.005f) {
            nightBlend = targetBlend
            currentBrightness = MAX_BRIGHTNESS
            onBrightnessChanged(lastLux.coerceAtLeast(0f), MAX_BRIGHTNESS)
            onDayNightTransition?.invoke(isNightMode, nightBlend, MAX_BRIGHTNESS)
            return
        }

        val startBlend = nightBlend
        var lastEmitMs = 0L
        transitionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TRANSITION_DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val nowMs = SystemClock.elapsedRealtime()
                if (f < 0.999f && lastEmitMs > 0L && (nowMs - lastEmitMs) < 180L) {
                    return@addUpdateListener
                }
                lastEmitMs = nowMs
                nightBlend = startBlend + (targetBlend - startBlend) * f
                currentBrightness = MAX_BRIGHTNESS
                onBrightnessChanged(lastLux.coerceAtLeast(0f), MAX_BRIGHTNESS)
                onDayNightTransition?.invoke(isNightMode, nightBlend, MAX_BRIGHTNESS)
            }
            start()
        }
        Log.i(TAG, "Day/Night RGB transition started -> night=$targetNight (rgbRatio=${(nightBrightness * 100).toInt()}%, hwBright=100%)")
    }

    private fun scheduleEvalTick() {
        if (evalScheduled || !registered) return
        evalScheduled = true
        handler.postDelayed(evalRunnable, EVAL_INTERVAL_MS)
    }

    private fun cancelEvalTick() {
        if (evalScheduled) {
            handler.removeCallbacks(evalRunnable)
            evalScheduled = false
        }
    }

    private fun cancelAnimator() {
        transitionAnimator?.cancel()
        transitionAnimator = null
    }

    companion object {
        private const val TAG = "CasperHUD"
        private const val SAMPLING_PERIOD_US = 200_000 // 5Hz matching S9 TMD4906
        private const val EVAL_INTERVAL_MS = 500L
        const val DEFAULT_HOLD_MS = 5000L
        const val TUNNEL_NIGHT_HOLD_MS = 2500L
        const val TRANSITION_DURATION_MS = 1200L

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
