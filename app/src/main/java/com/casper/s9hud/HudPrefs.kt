package com.casper.s9hud

import android.content.Context
import android.content.SharedPreferences

class HudPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var mirrorEnabled: Boolean
        get() = prefs.getBoolean(KEY_MIRROR, true) // Windshield reflection default ON
        set(value) = prefs.edit().putBoolean(KEY_MIRROR, value).apply()

    var brightness: Float
        get() = prefs.getFloat(KEY_BRIGHTNESS, 0.80f).coerceIn(0.10f, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_BRIGHTNESS, value.coerceIn(0.10f, 1.0f)).apply()

    var autoBrightnessEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BRIGHTNESS, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BRIGHTNESS, value).apply()

    var artDimMode: Int
        get() = prefs.getInt(KEY_ART_DIM_MODE, ART_MODE_DIM_DESAT).coerceIn(0, 2)
        set(value) = prefs.edit().putInt(KEY_ART_DIM_MODE, value.coerceIn(0, 2)).apply()

    var themeId: Int
        get() = prefs.getInt(KEY_THEME_ID, 0).coerceIn(0, 3)
        set(value) = prefs.edit().putInt(KEY_THEME_ID, value.coerceIn(0, 3)).apply()

    var cameraViewMode: Boolean
        get() = prefs.getBoolean(KEY_CAMERA_VIEW_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_CAMERA_VIEW_MODE, value).apply()

    var autoSleepOnUnplug: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SLEEP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SLEEP, value).apply()

    var unplugSleepDelaySec: Int
        get() = prefs.getInt(KEY_UNPLUG_DELAY_SEC, 15).coerceIn(5, 120)
        set(value) = prefs.edit().putInt(KEY_UNPLUG_DELAY_SEC, value.coerceIn(5, 120)).apply()

    var udpPort: Int
        get() = prefs.getInt(KEY_UDP_PORT, DEFAULT_UDP_PORT)
        set(value) = prefs.edit().putInt(KEY_UDP_PORT, value).apply()

    var tcpPort: Int
        get() = prefs.getInt(KEY_TCP_PORT, DEFAULT_TCP_PORT)
        set(value) = prefs.edit().putInt(KEY_TCP_PORT, value).apply()

    companion object {
        const val PREFS_NAME = "casper_s9_hud_prefs"
        const val KEY_MIRROR = "mirror_enabled"
        const val KEY_BRIGHTNESS = "brightness"
        const val KEY_AUTO_BRIGHTNESS = "auto_brightness_enabled"
        const val KEY_ART_DIM_MODE = "art_dim_mode"
        const val KEY_THEME_ID = "theme_id"
        const val KEY_CAMERA_VIEW_MODE = "camera_view_mode"
        const val KEY_AUTO_SLEEP = "auto_sleep_on_unplug"
        const val KEY_UNPLUG_DELAY_SEC = "unplug_sleep_delay_sec"
        const val KEY_UDP_PORT = "udp_port"
        const val KEY_TCP_PORT = "tcp_port"

        const val ART_MODE_DIM_DESAT = 0
        const val ART_MODE_FULL = 1
        const val ART_MODE_HIDDEN = 2

        const val DEFAULT_UDP_PORT = 50500
        const val DEFAULT_TCP_PORT = 50501
    }
}
