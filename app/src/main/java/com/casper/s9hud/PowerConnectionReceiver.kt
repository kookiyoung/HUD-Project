package com.casper.s9hud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class PowerConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(TAG, "Power/Boot event: $action")
        when (action) {
            Intent.ACTION_POWER_CONNECTED, Intent.ACTION_BOOT_COMPLETED -> {
                val launch = Intent(context, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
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
                notifyRunningActivity(context, EVENT_DISCONNECTED)
            }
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
        const val ACTION_POWER_STATE = "com.casper.s9hud.ACTION_POWER_STATE"
        const val EXTRA_POWER_EVENT = "power_event"
        const val EVENT_CONNECTED = "CONNECTED"
        const val EVENT_DISCONNECTED = "DISCONNECTED"
    }
}
