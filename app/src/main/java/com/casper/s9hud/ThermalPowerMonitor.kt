package com.casper.s9hud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import java.io.File

class ThermalPowerMonitor(
    private val context: Context,
    private val onState: (ThermalPowerState) -> Unit
) {
    private var registered = false
    private var lastLevel: ThermalLevel = ThermalLevel.NORMAL
    private val accInfo: Pair<Boolean, String> = probeAccHook()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            val tempC = tempTenths / 10f
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val pct = if (level >= 0) (level * 100 / scale) else -1
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0

            val thermalLevel = evaluateThermalLevel(tempC, lastLevel)
            lastLevel = thermalLevel

            onState(
                ThermalPowerState(
                    tempC = tempC,
                    batteryPct = pct,
                    isPlugged = plugged,
                    thermalLevel = thermalLevel,
                    accDetected = accInfo.first,
                    accStatusSummary = accInfo.second
                )
            )
        }
    }

    fun start() {
        if (registered) return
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

    fun stop() {
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        registered = false
    }

    /**
     * Read-only non-root check for optional future Magisk + ACC installation.
     * Never invokes `su` so startup stays instant and non-root friendly.
     */
    private fun probeAccHook(): Pair<Boolean, String> {
        val candidates = listOf(
            "/dev/.vr25/acc/acc.sh",
            "/data/adb/vr25/acc/acc.sh",
            "/sbin/acc"
        )
        val found = candidates.firstOrNull {
            try {
                File(it).exists()
            } catch (_: Exception) {
                false
            }
        }
        return if (found != null) {
            true to "ACC 감지됨 ($found)"
        } else {
            false to "비루팅 (ACC 훅 대기)"
        }
    }

    companion object {
        const val CAUTION_TEMP_C = 40.0f
        const val CAUTION_RELEASE_C = 38.5f
        const val CRITICAL_TEMP_C = 45.0f
        const val CRITICAL_RELEASE_C = 43.5f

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
    }
}
