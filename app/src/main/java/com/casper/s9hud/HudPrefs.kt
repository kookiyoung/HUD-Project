package com.casper.s9hud

import android.content.Context
import android.content.SharedPreferences

class HudPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var _mirrorEnabled: Boolean

    @Volatile
    private var _mirrorVertical: Boolean

    @Volatile
    private var _dayNightMode: Int

    @Volatile
    private var _nightBrightness: Float

    @Volatile
    private var _tbtTtcSec: Int

    @Volatile
    private var _dayHbmMode: Boolean

    @Volatile
    private var _tunnelFastNight: Boolean

    @Volatile
    private var _autoBrightnessEnabled: Boolean

    @Volatile
    private var _themeId: Int

    @Volatile
    private var _cameraViewMode: Boolean

    @Volatile
    private var _autoSleepOnUnplug: Boolean

    @Volatile
    private var _unplugSleepDelaySec: Int

    @Volatile
    private var _lastRemoteCfgVer: Int

    @Volatile
    private var _anamorphicRatio: Float

    @Volatile
    private var _designStyle: Int

    init {
        _mirrorEnabled = prefs.getBoolean(KEY_MIRROR, true) // Windshield reflection default ON
        _mirrorVertical = prefs.getBoolean(KEY_MIRROR_VERTICAL, false)
        _dayNightMode = prefs.getInt(KEY_DAY_NIGHT_MODE, DAY_NIGHT_AUTO).coerceIn(0, 2)
        if (!prefs.getBoolean(KEY_NIGHT_ORANGE_V2, false)) {
            _nightBrightness = HudColorPalette.DEFAULT_NIGHT_RATIO
            prefs.edit()
                .putFloat(KEY_NIGHT_BRIGHTNESS, HudColorPalette.DEFAULT_NIGHT_RATIO)
                .putBoolean(KEY_NIGHT_ORANGE_V2, true)
                .apply()
        } else {
            val v = prefs.getFloat(KEY_NIGHT_BRIGHTNESS, HudColorPalette.DEFAULT_NIGHT_RATIO)
            _nightBrightness = if (v < 0.30f) HudColorPalette.DEFAULT_NIGHT_RATIO else v.coerceIn(0.30f, 0.90f)
        }
        _tbtTtcSec = if (prefs.getInt(KEY_TBT_TTC_SEC, 30) >= 45) 60 else 30
        _dayHbmMode = prefs.getBoolean(KEY_DAY_HBM_MODE, true)
        _tunnelFastNight = prefs.getBoolean(KEY_TUNNEL_FAST_NIGHT, true)
        _autoBrightnessEnabled = prefs.getBoolean(KEY_AUTO_BRIGHTNESS, true)
        _themeId = prefs.getInt(KEY_THEME_ID, 0).coerceIn(0, 3)
        _cameraViewMode = prefs.getBoolean(KEY_CAMERA_VIEW_MODE, false)
        _autoSleepOnUnplug = prefs.getBoolean(KEY_AUTO_SLEEP, true)
        _unplugSleepDelaySec = prefs.getInt(KEY_UNPLUG_DELAY_SEC, 15).coerceIn(5, 120)
        _lastRemoteCfgVer = prefs.getInt(KEY_LAST_REMOTE_CFG_VER, 0).coerceAtLeast(0)
        _anamorphicRatio = snapAnamorphicRatio(prefs.getFloat(KEY_ANAMORPHIC_RATIO, RATIO_120))
        _designStyle = prefs.getInt(KEY_DESIGN_STYLE, HudDesignStyle.DEFAULT_ID).coerceIn(0, 4)
    }

    var mirrorEnabled: Boolean
        get() = _mirrorEnabled
        set(value) {
            if (_mirrorEnabled == value) return
            _mirrorEnabled = value
            prefs.edit().putBoolean(KEY_MIRROR, value).apply()
        }

    var mirrorVertical: Boolean
        get() = _mirrorVertical
        set(value) {
            if (_mirrorVertical == value) return
            _mirrorVertical = value
            prefs.edit().putBoolean(KEY_MIRROR_VERTICAL, value).apply()
        }

    var dayNightMode: Int
        get() = _dayNightMode
        set(value) {
            val v = value.coerceIn(0, 2)
            if (_dayNightMode == v) return
            _dayNightMode = v
            prefs.edit().putInt(KEY_DAY_NIGHT_MODE, v).apply()
        }

    var nightBrightness: Float
        get() = _nightBrightness
        set(value) {
            val v = value.coerceIn(0.30f, 0.90f)
            if (_nightBrightness == v) return
            _nightBrightness = v
            prefs.edit()
                .putFloat(KEY_NIGHT_BRIGHTNESS, v)
                .putBoolean(KEY_NIGHT_ORANGE_V2, true)
                .apply()
        }

    var tbtTtcSec: Int
        get() = _tbtTtcSec
        set(value) {
            val v = if (value >= 45) 60 else 30
            if (_tbtTtcSec == v) return
            _tbtTtcSec = v
            prefs.edit().putInt(KEY_TBT_TTC_SEC, v).apply()
        }

    var dayHbmMode: Boolean
        get() = _dayHbmMode
        set(value) {
            if (_dayHbmMode == value) return
            _dayHbmMode = value
            prefs.edit().putBoolean(KEY_DAY_HBM_MODE, value).apply()
        }

    var tunnelFastNight: Boolean
        get() = _tunnelFastNight
        set(value) {
            if (_tunnelFastNight == value) return
            _tunnelFastNight = value
            prefs.edit().putBoolean(KEY_TUNNEL_FAST_NIGHT, value).apply()
        }

    var autoBrightnessEnabled: Boolean
        get() = _autoBrightnessEnabled
        set(value) {
            if (_autoBrightnessEnabled == value) return
            _autoBrightnessEnabled = value
            prefs.edit().putBoolean(KEY_AUTO_BRIGHTNESS, value).apply()
        }

    var themeId: Int
        get() = _themeId
        set(value) {
            val v = value.coerceIn(0, 3)
            if (_themeId == v) return
            _themeId = v
            prefs.edit().putInt(KEY_THEME_ID, v).apply()
        }

    var cameraViewMode: Boolean
        get() = _cameraViewMode
        set(value) {
            if (_cameraViewMode == value) return
            _cameraViewMode = value
            prefs.edit().putBoolean(KEY_CAMERA_VIEW_MODE, value).apply()
        }

    var autoSleepOnUnplug: Boolean
        get() = _autoSleepOnUnplug
        set(value) {
            if (_autoSleepOnUnplug == value) return
            _autoSleepOnUnplug = value
            prefs.edit().putBoolean(KEY_AUTO_SLEEP, value).apply()
        }

    var unplugSleepDelaySec: Int
        get() = _unplugSleepDelaySec
        set(value) {
            val v = value.coerceIn(5, 120)
            if (_unplugSleepDelaySec == v) return
            _unplugSleepDelaySec = v
            prefs.edit().putInt(KEY_UNPLUG_DELAY_SEC, v).apply()
        }

    var lastRemoteCfgVer: Int
        get() = _lastRemoteCfgVer
        set(value) {
            val v = value.coerceAtLeast(0)
            if (_lastRemoteCfgVer == v) return
            _lastRemoteCfgVer = v
            prefs.edit().putInt(KEY_LAST_REMOTE_CFG_VER, v).apply()
        }

    var anamorphicRatio: Float
        get() = _anamorphicRatio
        set(value) {
            val v = snapAnamorphicRatio(value)
            if (_anamorphicRatio == v) return
            _anamorphicRatio = v
            prefs.edit().putFloat(KEY_ANAMORPHIC_RATIO, v).apply()
        }

    var designStyle: Int
        get() = _designStyle
        set(value) {
            val v = value.coerceIn(0, 4)
            if (_designStyle == v) return
            _designStyle = v
            prefs.edit().putInt(KEY_DESIGN_STYLE, v).apply()
        }

    fun getDesignStyleEnum(): HudDesignStyle = HudDesignStyle.fromId(_designStyle)

    companion object {
        const val PREFS_NAME = "casper_s9_hud_prefs"
        const val KEY_MIRROR = "mirror_enabled"
        const val KEY_MIRROR_VERTICAL = "mirror_vertical"
        const val KEY_DAY_NIGHT_MODE = "day_night_mode"
        const val KEY_NIGHT_BRIGHTNESS = "night_brightness"
        const val KEY_NIGHT_ORANGE_V2 = "night_orange_v2_migrated"
        const val KEY_TBT_TTC_SEC = "tbt_ttc_sec"
        const val KEY_DAY_HBM_MODE = "day_hbm_mode"
        const val KEY_TUNNEL_FAST_NIGHT = "tunnel_fast_night"
        const val KEY_AUTO_BRIGHTNESS = "auto_brightness_enabled"
        const val KEY_THEME_ID = "theme_id"
        const val KEY_CAMERA_VIEW_MODE = "camera_view_mode"
        const val KEY_AUTO_SLEEP = "auto_sleep_on_unplug"
        const val KEY_UNPLUG_DELAY_SEC = "unplug_sleep_delay_sec"
        const val KEY_LAST_REMOTE_CFG_VER = "last_remote_cfg_ver"
        const val KEY_ANAMORPHIC_RATIO = "anamorphic_ratio"
        const val KEY_DESIGN_STYLE = "design_style"

        const val RATIO_100 = 1.00f
        const val RATIO_120 = 1.20f
        const val RATIO_125 = 1.25f

        const val DAY_NIGHT_AUTO = 0
        const val DAY_NIGHT_FORCE_DAY = 1
        const val DAY_NIGHT_FORCE_NIGHT = 2

        fun snapAnamorphicRatio(v: Float): Float {
            return when {
                !v.isFinite() || v < 1.10f -> RATIO_100
                v < 1.225f -> RATIO_120
                else -> RATIO_125
            }
        }

        fun formatAnamorphicLabel(v: Float): String {
            return when (snapAnamorphicRatio(v)) {
                RATIO_100 -> "1.00x"
                RATIO_125 -> "1.25x (5:4)"
                else -> "1.20x (6:5)"
            }
        }
    }
}
