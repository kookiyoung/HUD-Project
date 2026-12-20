package com.casper.s9hud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log

class PowerConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(TAG, "Power/Boot event: $action")
        when (action) {
            Intent.ACTION_POWER_CONNECTED, Intent.ACTION_BOOT_COMPLETED -> {
                acquireBriefWakeLock(context)
                val launch = Intent(context, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(EXTRA_POWER_EVENT, EVENT_CONNECTED)
                }
                try {
                    context.startActivity(launch)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not launch MainActivity on $action: ${e.message}")
                }
                notifyRunningActivity(context, EVENT_CONNECTED)
            }

            Intent.ACTION_POWER_DISCONNECTED -> {
                // ACC batt_slate_mode=1 drops usb/online to 0 while car 5V VBUS stays ON.
                if (ThermalPowerMonitor.isExternalVbusPresent() == true) {
                    Log.i(TAG, "Ignoring ACTION_POWER_DISCONNECTED: external 5V VBUS still present (ACC idle)")
                    return
                }
                notifyRunningActivity(context, EVENT_DISCONNECTED)
            }
        }
    }

    private fun acquireBriefWakeLock(context: Context) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "CasperHUD:PowerWake"
            )
            wl.setReferenceCounted(false)
            wl.acquire(WAKE_LOCK_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock acquire failed: ${e.message}")
        }
    }

    private fun notifyRunningActivity(context: Context, event: String) {
        val local = Intent(ACTION_POWER_STATE).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_POWER_EVENT, event)
        }
        context.sendBroadcast(local)
    }

    companion object {
        private const val TAG = "CasperHUD"
        private const val WAKE_LOCK_TIMEOUT_MS = 5000L
        const val ACTION_POWER_STATE = "com.casper.s9hud.ACTION_POWER_STATE"
        const val EXTRA_POWER_EVENT = "power_event"
        const val EVENT_CONNECTED = "CONNECTED"
        const val EVENT_DISCONNECTED = "DISCONNECTED"
    }
}
