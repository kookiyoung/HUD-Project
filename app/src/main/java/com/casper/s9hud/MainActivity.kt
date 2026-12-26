package com.casper.s9hud

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var prefs: HudPrefs
    private lateinit var hudView: HudView
    private lateinit var artCache: AlbumArtCache
    private lateinit var gadgetBanner: TextView
    private lateinit var controlBar: LinearLayout
    private lateinit var alignmentBar: LinearLayout
    private lateinit var statusText: TextView

    // Single control row buttons (Display, Ambient Light, Ratio/Align, USB/Gadget, CAM)
    private lateinit var mirrorHBtn: Button
    private lateinit var mirrorVBtn: Button
    private lateinit var ratioBtn: Button
    private lateinit var styleBtn: Button
    private lateinit var alignBtn: Button
    private lateinit var dayNightBtn: Button
    private lateinit var nightBrightBtn: Button
    private lateinit var ttcBtn: Button
    private lateinit var tunnelBtn: Button
    private lateinit var hbmBtn: Button
    private lateinit var gadgetBtn: Button
    private lateinit var usbRxBtn: Button
    private lateinit var modeBtn: Button

    // Alignment mode ratio preset buttons
    private lateinit var preset100Btn: Button
    private lateinit var preset120Btn: Button
    private lateinit var preset125Btn: Button

    private val telemetryAdapter = Gen5WTelemetryAdapter(NoOpLocationInfoProvider)
    private val adapterLock = Any()
    private val gadgetExecutor = Executors.newSingleThreadExecutor()
    @Volatile
    private var currentGadget: UsbAccessoryLink.GadgetIdentity =
        UsbAccessoryLink.GadgetIdentity("조회중", "", "", "...", "", "", "", "", "", "")
    private var gadgetSwitchBusy = false
    private var lastPureAcmAttemptFailed = false
    private var skipAutoAcm = false
    private var userRestoredStockInSession = false
    private var statusTickCount = 0

    // Debug simulator state
    @Volatile
    private var activeDemoScene: HudDemoScene = HudDemoScene.LIVE
    private var simBcwOverride = false
    private var simTurnOverride = TurnSignalState.OFF
    private var simOverspeedOverride = false
    private var simMediaOverride = false
    private var simMediaUntilMs = -1L
    private var simCallOverride = false
    private var simCallUntilMs = -1L
    private var simTripStartMs = -1L
    private var simTripExpired = false

    private var usbLink: UsbAccessoryLink? = null
    private var thermalMonitor: ThermalPowerMonitor? = null
    private var ambientLightController: AmbientLightController? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastStats: TelemetryStats? = null
    @Volatile
    private var lastThermal: ThermalPowerState? = null
    private var usbState: UsbLinkState = UsbLinkState.DISCONNECTED
    private var usbDetail: String = "대기 중"
    private var unplugRemainingSec = 0
    private var powerReceiverRegistered = false
    @Volatile
    private var currentNightBlend = 0f
    @Volatile
    private var filmAttachMode = false
    @Volatile
    private var lastAppliedRemoteCfgVer: Int = 0

    private val hideControlsRunnable = Runnable {
        controlBar.visibility = View.GONE
        hudView.controlsOverlayOpen = false
        updateGadgetBannerVisibility()
    }

    private val popupTickRunnable = object : Runnable {
        override fun run() {
            val nowMs = SystemClock.elapsedRealtime()
            val needTick = (simMediaOverride && simMediaUntilMs > 0L) ||
                (simCallOverride && simCallUntilMs > 0L) ||
                (activeDemoScene == HudDemoScene.SCENE_5_TRIP_SUMMARY && !simTripExpired)
            pushCurrentUiState(nowMs)
            if (needTick && !hudView.blankedForSleep) {
                mainHandler.postDelayed(this, 80L)
            }
        }
    }

    private val statusRefreshRunnable = object : Runnable {
        override fun run() {
            statusTickCount++
            val barOpen = controlBar.visibility == View.VISIBLE
            val hasGadgetErr = currentGadget.isGoogleAoaFallback() || lastPureAcmAttemptFailed
            if ((barOpen && statusTickCount % 5 == 0) || (hasGadgetErr && statusTickCount % 10 == 0)) {
                refreshGadgetIdentityAsync()
            }
            val nowMs = SystemClock.elapsedRealtime()
            val lastT = hudView.getLastTelemetry()
            val needUiPush = activeDemoScene != HudDemoScene.LIVE ||
                lastT == null ||
                (nowMs - lastT.receivedAtMs) > 2000L ||
                GearState.parse(lastT.gear) == GearState.P
            if (needUiPush) {
                pushCurrentUiState(nowMs)
            }
            if (barOpen) {
                updateStatusText()
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val unplugCountdownRunnable = object : Runnable {
        override fun run() {
            if (unplugRemainingSec <= 0) {
                enterLowPowerSleep()
                return
            }
            hudView.unplugCountdownSec = unplugRemainingSec
            unplugRemainingSec--
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val powerEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != PowerConnectionReceiver.ACTION_POWER_STATE) return
            when (intent.getStringExtra(PowerConnectionReceiver.EXTRA_POWER_EVENT)) {
                PowerConnectionReceiver.EVENT_CONNECTED -> handlePowerConnected()
                PowerConnectionReceiver.EVENT_DISCONNECTED -> handlePowerDisconnected()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prefs = HudPrefs(this)
        lastAppliedRemoteCfgVer = prefs.lastRemoteCfgVer
        artCache = AlbumArtCache(this)

        configureWindow()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        hudView = HudView(this).apply {
            applyLaunchOverrides(intent)
            mirrorEnabled = prefs.mirrorEnabled
            mirrorVertical = prefs.mirrorVertical
            cameraViewMode = prefs.cameraViewMode
            localEndpointHint = formatLocalEndpoint()
            setOnClickListener {
                if (unplugRemainingSec > 0 || blankedForSleep) {
                    cancelSleepAndWake("User touch cancel")
                } else {
                    toggleControlBar()
                }
            }
        }
        root.addView(
            hudView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        gadgetBanner = TextView(this).apply {
            setTextColor(Color.rgb(251, 191, 36))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D9111318"))
                setStroke(dp(1), 0x33FFFFFF)
                cornerRadius = dp(8).toFloat()
            }
            text = "USB ID: 조회 중..."
        }
        val bannerLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(6)
        }
        root.addView(gadgetBanner, bannerLp)

        controlBar = buildControlBar()
        val barLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            setMargins(dp(10), dp(4), dp(10), dp(8))
        }
        root.addView(controlBar, barLp)

        alignmentBar = buildAlignmentPresetBar()
        val alignLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(18)
        }
        root.addView(alignmentBar, alignLp)

        setContentView(root)
        applyInitialDayNightState()
        applyBrightness()
        hideSystemBars()
        updateButtonLabels()
        updateStatusText()
        refreshGadgetIdentityAsync()
        updateGadgetBannerVisibility()
        updateAlignmentBarVisibility()
        hudView.controlsOverlayOpen = true
        scheduleHideControls(8000L)

        skipAutoAcm = intent?.getBooleanExtra("skip_auto_acm", false) == true
        startServices()
        usbLink?.handleIntent(intent)
        registerPowerEvents()
        if (intent?.getStringExtra(PowerConnectionReceiver.EXTRA_POWER_EVENT) == PowerConnectionReceiver.EVENT_CONNECTED) {
            handlePowerConnected()
        }
        if (!skipAutoAcm) {
            ensureDefaultAcmAndRxOnStart()
        }
        pushCurrentUiState(SystemClock.elapsedRealtime())
        mainHandler.postDelayed(statusRefreshRunnable, 1000L)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.hasExtra("skip_auto_acm") == true) {
            skipAutoAcm = intent.getBooleanExtra("skip_auto_acm", false)
        }
        val event = intent?.getStringExtra(PowerConnectionReceiver.EXTRA_POWER_EVENT)
        if (event == PowerConnectionReceiver.EVENT_CONNECTED) {
            handlePowerConnected()
        }
        usbLink?.handleIntent(intent)
        if (applyLaunchOverrides(intent)) {
            hudView.mirrorEnabled = prefs.mirrorEnabled
            hudView.mirrorVertical = prefs.mirrorVertical
            hudView.cameraViewMode = prefs.cameraViewMode
            ambientLightController?.setDayNightMode(prefs.dayNightMode, animate = false)
            applyBrightness()
            updateButtonLabels()
            updateStatusText()
            pushCurrentUiState(SystemClock.elapsedRealtime())
        }
    }

    private fun applyLaunchOverrides(intent: Intent?): Boolean {
        if (intent == null) return false
        var changed = false
        if (intent.hasExtra("theme")) {
            prefs.themeId = intent.getIntExtra("theme", prefs.themeId)
            changed = true
        }
        if (intent.hasExtra("mirror")) {
            prefs.mirrorEnabled = intent.getBooleanExtra("mirror", prefs.mirrorEnabled)
            changed = true
        }
        if (intent.hasExtra("mirror_v")) {
            prefs.mirrorVertical = intent.getBooleanExtra("mirror_v", prefs.mirrorVertical)
            changed = true
        }
        if (intent.hasExtra("force_night")) {
            val night = intent.getBooleanExtra("force_night", false)
            prefs.dayNightMode = if (night) HudPrefs.DAY_NIGHT_FORCE_NIGHT else HudPrefs.DAY_NIGHT_FORCE_DAY
            currentNightBlend = if (night) 1f else 0f
            changed = true
        }
        if (intent.hasExtra("auto_brightness")) {
            prefs.autoBrightnessEnabled = intent.getBooleanExtra("auto_brightness", prefs.autoBrightnessEnabled)
            changed = true
        }
        if (intent.hasExtra("cam_mode")) {
            prefs.cameraViewMode = intent.getBooleanExtra("cam_mode", prefs.cameraViewMode)
            changed = true
        }
        if (intent.hasExtra("show_media")) {
            simMediaOverride = intent.getBooleanExtra("show_media", false)
            simMediaUntilMs = -1L
            changed = true
        }
        if (intent.hasExtra("ratio")) {
            prefs.anamorphicRatio = intent.getFloatExtra("ratio", prefs.anamorphicRatio)
            changed = true
        }
        if (intent.hasExtra("design_style")) {
            prefs.designStyle = intent.getIntExtra("design_style", prefs.designStyle)
            changed = true
        }
        if (intent.hasExtra("film_mode")) {
            filmAttachMode = intent.getBooleanExtra("film_mode", false)
            changed = true
        }
        if (intent.hasExtra("demo_scene")) {
            val raw = intent.getIntExtra("demo_scene", 0).coerceIn(0, HudDemoScene.values().lastIndex)
            selectDemoScene(HudDemoScene.values()[raw])
            changed = true
        }
        return changed
    }

    private fun applyInitialDayNightState() {
        currentNightBlend = when (prefs.dayNightMode) {
            HudPrefs.DAY_NIGHT_FORCE_NIGHT -> 1.0f
            HudPrefs.DAY_NIGHT_FORCE_DAY -> 0.0f
            else -> ambientLightController?.nightBlend ?: 0.0f
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        if (!hudView.blankedForSleep) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        usbLink?.scanExistingAccessories()
        if (prefs.autoBrightnessEnabled && !hudView.blankedForSleep) {
            ambientLightController?.start()
        }
    }

    override fun onPause() {
        ambientLightController?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        unregisterPowerEvents()
        usbLink?.stop()
        thermalMonitor?.stop()
        ambientLightController?.stop()
        gadgetExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun configureWindow() {
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.decorView.setBackgroundColor(Color.BLACK)
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    private fun startServices() {
        startNetworkServices()

        thermalMonitor = ThermalPowerMonitor(this) { state ->
            lastThermal = state
            hudView.updateThermal(state)
            mainHandler.post {
                applyBrightness()
                updateButtonLabels()
                updateStatusText()
                pushCurrentUiState(SystemClock.elapsedRealtime())
            }
        }.also { it.start() }

        ambientLightController = AmbientLightController(
            context = this,
            onBrightnessChanged = { _, _ ->
                applyBrightness()
                updateButtonLabels()
                updateStatusText()
            },
            onDayNightTransition = { _, blend, _ ->
                currentNightBlend = blend
                pushCurrentUiState(SystemClock.elapsedRealtime())
                applyBrightness()
            }
        ).also {
            it.nightBrightness = prefs.nightBrightness
            it.dayHbmEnabled = prefs.dayHbmMode
            it.tunnelFastNight = prefs.tunnelFastNight
            it.setDayNightMode(prefs.dayNightMode, animate = false)
            if (prefs.autoBrightnessEnabled && !hudView.blankedForSleep) {
                it.start()
            }
        }
    }

    private fun startNetworkServices() {
        // Pure unidirectional USB L2 only (no TCP/UDP/RNDIS sockets).
        if (usbLink == null) {
            usbLink = UsbAccessoryLink(
                context = this,
                artCache = artCache,
                onTelemetry = { data, stats ->
                    lastStats = stats
                    hudView.updateTelemetry(data, stats)
                    val remoteCfg = data.remoteConfig
                    if (remoteCfg != null && remoteCfg.version > 0 && remoteCfg.version != lastAppliedRemoteCfgVer) {
                        lastAppliedRemoteCfgVer = remoteCfg.version
                        mainHandler.post { applyRemoteHudConfig(remoteCfg) }
                    }
                    if (activeDemoScene == HudDemoScene.LIVE) {
                        pushLiveUiStateDirect(data, hudView.getLastMedia(), SystemClock.elapsedRealtime())
                    }
                },
                onMedia = { media ->
                    hudView.updateMedia(media)
                    val nowMs = SystemClock.elapsedRealtime()
                    synchronized(adapterLock) {
                        telemetryAdapter.onMediaUpdated(media, nowMs)
                    }
                    if (activeDemoScene == HudDemoScene.LIVE) {
                        pushLiveUiStateDirect(hudView.getLastTelemetry(), media, nowMs)
                    }
                },
                onCameraFrame = { camFrame ->
                    hudView.updateCameraFrame(camFrame)
                },
                onStateChanged = { state, detail ->
                    usbState = state
                    usbDetail = detail
                    mainHandler.post {
                        hudView.localEndpointHint = formatLocalEndpoint()
                        updateStatusText()
                    }
                }
            ).also { it.start() }
        }
    }

    private fun stopNetworkServices() {
        usbLink?.stop()
        usbLink = null
        hudView.updateCameraFrame(null)
    }

    private fun selectDemoScene(scene: HudDemoScene) {
        activeDemoScene = scene
        simTripExpired = false
        if (scene == HudDemoScene.SCENE_5_TRIP_SUMMARY) {
            simTripStartMs = SystemClock.elapsedRealtime()
            schedulePopupTick()
        } else {
            simTripStartMs = -1L
        }
        if (scene == HudDemoScene.SCENE_3_NIGHT_ALERTS) {
            simMediaOverride = false
            simMediaUntilMs = -1L
        }
        if (this::hudView.isInitialized) {
            pushCurrentUiState(SystemClock.elapsedRealtime())
        }
        if (this::mirrorHBtn.isInitialized) {
            updateButtonLabels()
        }
    }

    private fun applyRemoteHudConfig(cfg: RemoteHudConfig) {
        if (isFinishing || isDestroyed) return
        prefs.lastRemoteCfgVer = cfg.version
        cfg.mirrorH?.let {
            prefs.mirrorEnabled = it
            hudView.mirrorEnabled = it
        }
        cfg.mirrorV?.let {
            prefs.mirrorVertical = it
            hudView.mirrorVertical = it
        }
        cfg.nightBrightnessPct?.let {
            val f = (it.coerceIn(30, 90) / 100f)
            prefs.nightBrightness = f
            ambientLightController?.nightBrightness = f
        }
        cfg.tbtTtcSec?.let {
            prefs.tbtTtcSec = if (it >= 45) 60 else 30
        }
        cfg.designStyle?.let {
            prefs.designStyle = it.coerceIn(0, 4)
        }
        cfg.tunnelFast?.let {
            prefs.tunnelFastNight = it
            ambientLightController?.tunnelFastNight = it
        }
        cfg.dayHbm?.let {
            prefs.dayHbmMode = it
            ambientLightController?.dayHbmEnabled = it
        }
        cfg.dayNightMode?.let {
            val m = it.coerceIn(0, 2)
            prefs.dayNightMode = m
            ambientLightController?.setDayNightMode(m, animate = true)
            if (ambientLightController == null) {
                currentNightBlend = if (m == HudPrefs.DAY_NIGHT_FORCE_NIGHT) 1f else 0f
            }
        }
        cfg.cameraViewMode?.let {
            prefs.cameraViewMode = it
            hudView.cameraViewMode = it
        }
        cfg.filmAttachMode?.let {
            filmAttachMode = it
            updateAlignmentBarVisibility()
        }
        applyBrightness()
        updateButtonLabels()
        updateStatusText()
        pushCurrentUiState(SystemClock.elapsedRealtime(), forceImmediate = true)
        Log.i(TAG, "Applied Gen5W remote HUD config v${cfg.version}")
    }

    private fun schedulePopupTick() {
        mainHandler.removeCallbacks(popupTickRunnable)
        mainHandler.postDelayed(popupTickRunnable, 80L)
    }

    private fun pushLiveUiStateDirect(
        telemetry: TelemetryData?,
        media: MediaData?,
        nowMs: Long,
        forceImmediate: Boolean = false
    ) {
        if (!this::hudView.isInitialized) return
        val state = synchronized(adapterLock) {
            telemetryAdapter.adapt(
                telemetry = telemetry,
                media = media,
                thermal = lastThermal,
                nowMs = nowMs,
                nightBlend = currentNightBlend,
                mirrorHorizontal = prefs.mirrorEnabled,
                mirrorVertical = prefs.mirrorVertical,
                pixelShiftX = hudView.getPixelShiftX(),
                pixelShiftY = hudView.getPixelShiftY(),
                nightBrightnessRatio = prefs.nightBrightness,
                filmAttachMode = filmAttachMode,
                anamorphicRatio = prefs.anamorphicRatio,
                designStyle = prefs.getDesignStyleEnum(),
                tbtTtcSec = prefs.tbtTtcSec
            )
        }
        hudView.updateUiState(state, forceImmediate = forceImmediate)
    }

    private fun pushCurrentUiState(nowMs: Long, forceImmediate: Boolean = false) {
        if (!this::hudView.isInitialized) return
        if (activeDemoScene == HudDemoScene.LIVE) {
            pushLiveUiStateDirect(hudView.getLastTelemetry(), hudView.getLastMedia(), nowMs, forceImmediate)
            return
        }
        val shiftX = hudView.getPixelShiftX()
        val shiftY = hudView.getPixelShiftY()
        val state = run {
            var mediaAlpha = 1f
            if (simMediaOverride && simMediaUntilMs > 0L) {
                val rem = simMediaUntilMs - nowMs
                if (rem <= 0L) {
                    simMediaOverride = false
                    simMediaUntilMs = -1L
                } else if (rem < 600L) {
                    mediaAlpha = (rem / 600f).coerceIn(0f, 1f)
                }
            }
            var callAlpha = 1f
            if (simCallOverride && simCallUntilMs > 0L) {
                val rem = simCallUntilMs - nowMs
                if (rem <= 0L) {
                    simCallOverride = false
                    simCallUntilMs = -1L
                } else if (rem < 500L) {
                    callAlpha = (rem / 500f).coerceIn(0f, 1f)
                }
            }
            var tripAlpha = 1f
            if (activeDemoScene == HudDemoScene.SCENE_5_TRIP_SUMMARY && simTripStartMs > 0L) {
                val elapsed = nowMs - simTripStartMs
                if (elapsed >= Gen5WTelemetryAdapter.TRIP_SUMMARY_DURATION_MS) {
                    simTripExpired = true
                    tripAlpha = 0f
                } else {
                    tripAlpha = Gen5WTelemetryAdapter.computeFadeOutAlpha(
                        elapsed, Gen5WTelemetryAdapter.TRIP_SUMMARY_DURATION_MS, 700L
                    )
                }
            }
            HudDebugSimulator.buildSceneState(
                scene = activeDemoScene,
                baseNightBlend = currentNightBlend,
                mirrorHorizontal = prefs.mirrorEnabled,
                mirrorVertical = prefs.mirrorVertical,
                pixelShiftX = shiftX,
                pixelShiftY = shiftY,
                bcwOverride = simBcwOverride,
                turnSignalOverride = simTurnOverride,
                overspeedOverride = simOverspeedOverride,
                mediaPopupOverride = simMediaOverride,
                mediaPopupAlpha = mediaAlpha,
                callPopupOverride = simCallOverride,
                callPopupAlpha = callAlpha,
                tripSummaryAlpha = tripAlpha,
                tripExpiredToStandby = simTripExpired
            ).copy(
                nightBrightnessRatio = prefs.nightBrightness,
                filmAttachMode = filmAttachMode,
                anamorphicRatio = prefs.anamorphicRatio,
                designStyle = prefs.getDesignStyleEnum(),
                tbtTtcSec = prefs.tbtTtcSec
            )
        }
        hudView.updateUiState(state, forceImmediate = forceImmediate)
    }

    private fun registerPowerEvents() {
        if (powerReceiverRegistered) return
        val filter = IntentFilter(PowerConnectionReceiver.ACTION_POWER_STATE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(powerEventReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(powerEventReceiver, filter)
        }
        powerReceiverRegistered = true
    }

    private fun unregisterPowerEvents() {
        if (!powerReceiverRegistered) return
        try {
            unregisterReceiver(powerEventReceiver)
        } catch (_: Exception) {
        }
        powerReceiverRegistered = false
    }

    private fun handlePowerConnected() {
        cancelSleepAndWake("USB power connected")
    }

    private fun handlePowerDisconnected() {
        if (!prefs.autoSleepOnUnplug) return
        if (ThermalPowerMonitor.isExternalVbusPresent() == true) {
            Log.i(TAG, "USB disconnect ignored in Activity: external 5V VBUS still present (ACC idle)")
            return
        }
        mainHandler.removeCallbacks(unplugCountdownRunnable)
        unplugRemainingSec = prefs.unplugSleepDelaySec
        Log.i(TAG, "USB disconnected: sleep countdown started (${unplugRemainingSec}s)")
        mainHandler.post(unplugCountdownRunnable)
    }

    private fun cancelSleepAndWake(reason: String) {
        mainHandler.removeCallbacks(unplugCountdownRunnable)
        unplugRemainingSec = 0
        hudView.unplugCountdownSec = 0
        hudView.blankedForSleep = false

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && !pm.isInteractive) {
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "CasperHUD:ActivityWake"
                )
                wl.setReferenceCounted(false)
                wl.acquire(3000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Activity WakeLock failed: ${e.message}")
        }

        try {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && km != null && km.isKeyguardLocked) {
                km.requestDismissKeyguard(this, null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "requestDismissKeyguard failed: ${e.message}")
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateGadgetBannerVisibility()
        startNetworkServices()
        if (reason == "USB power connected") {
            if (!skipAutoAcm && !userRestoredStockInSession && !currentGadget.isPureAcmHud()) {
                ensureDefaultAcmAndRxOnStart()
            } else {
                usbLink?.reopenIfManualEnabled()
            }
        }
        thermalMonitor?.setLowPowerMode(false)
        if (prefs.autoBrightnessEnabled) {
            ambientLightController?.start()
        }
        mainHandler.removeCallbacks(statusRefreshRunnable)
        mainHandler.postDelayed(statusRefreshRunnable, 1000L)
        applyBrightness()
        updateButtonLabels()
        updateStatusText()
        pushCurrentUiState(SystemClock.elapsedRealtime())
        Log.i(TAG, "Wake restored ($reason)")
    }

    private fun enterLowPowerSleep() {
        hudView.unplugCountdownSec = 0
        hudView.blankedForSleep = true
        gadgetBanner.visibility = View.GONE
        ambientLightController?.stop()
        mainHandler.removeCallbacks(statusRefreshRunnable)
        mainHandler.removeCallbacks(popupTickRunnable)
        thermalMonitor?.setLowPowerMode(true)
        stopNetworkServices()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = 0.01f
        window.attributes = lp
        Log.i(TAG, "Unplug countdown expired: screen blanked, polling paused")
    }

    // =========================================================================
    // Compact Single-Row Scrollable Control Bar (Real Options Only)
    // =========================================================================

    private fun buildControlBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60D1218"))
                setStroke(dp(1), 0xFF263238.toInt())
                cornerRadius = dp(10).toFloat()
            }
        }

        // Single row: Display / Mirror / Ambient Light / USB / Gadget / CAM
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        mirrorHBtn = makeChipButton("") {
            prefs.mirrorEnabled = !prefs.mirrorEnabled
            hudView.mirrorEnabled = prefs.mirrorEnabled
            pushCurrentUiState(SystemClock.elapsedRealtime())
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(mirrorHBtn, chipLp())

        mirrorVBtn = makeChipButton("") {
            prefs.mirrorVertical = !prefs.mirrorVertical
            hudView.mirrorVertical = prefs.mirrorVertical
            pushCurrentUiState(SystemClock.elapsedRealtime(), forceImmediate = true)
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(mirrorVBtn, chipLp())

        ratioBtn = makeChipButton("") {
            val next = when {
                prefs.anamorphicRatio < 1.10f -> HudPrefs.RATIO_120
                prefs.anamorphicRatio < 1.225f -> HudPrefs.RATIO_125
                else -> HudPrefs.RATIO_100
            }
            selectAnamorphicRatio(next)
            scheduleHideControls(8000L)
        }
        row2.addView(ratioBtn, chipLp())

        styleBtn = makeChipButton("") {
            val nextStyle = prefs.getDesignStyleEnum().next()
            prefs.designStyle = nextStyle.id
            updateButtonLabels()
            updateStatusText()
            pushCurrentUiState(SystemClock.elapsedRealtime(), forceImmediate = true)
            scheduleHideControls(8000L)
        }
        row2.addView(styleBtn, chipLp())

        alignBtn = makeChipButton("") {
            filmAttachMode = !filmAttachMode
            if (filmAttachMode) {
                mainHandler.removeCallbacks(hideControlsRunnable)
                controlBar.visibility = View.GONE
                hudView.controlsOverlayOpen = false
            }
            updateAlignmentBarVisibility()
            updateButtonLabels()
            pushCurrentUiState(SystemClock.elapsedRealtime(), forceImmediate = true)
        }
        row2.addView(alignBtn, chipLp())

        dayNightBtn = makeChipButton("") {
            val next = (prefs.dayNightMode + 1) % 3
            prefs.dayNightMode = next
            ambientLightController?.setDayNightMode(next, animate = true)
            if (ambientLightController == null) {
                currentNightBlend = if (next == HudPrefs.DAY_NIGHT_FORCE_NIGHT) 1f else 0f
                pushCurrentUiState(SystemClock.elapsedRealtime())
            }
            applyBrightness()
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(dayNightBtn, chipLp())

        nightBrightBtn = makeChipButton("") {
            val cur = prefs.nightBrightness
            val next = when {
                cur < 0.60f -> 0.70f
                cur < 0.78f -> 0.85f
                else -> 0.50f
            }
            prefs.nightBrightness = next
            ambientLightController?.nightBrightness = next
            pushCurrentUiState(SystemClock.elapsedRealtime())
            applyBrightness()
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(nightBrightBtn, chipLp())

        ttcBtn = makeChipButton("") {
            prefs.tbtTtcSec = if (prefs.tbtTtcSec >= 45) 30 else 60
            pushCurrentUiState(SystemClock.elapsedRealtime())
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(ttcBtn, chipLp())

        tunnelBtn = makeChipButton("") {
            prefs.tunnelFastNight = !prefs.tunnelFastNight
            ambientLightController?.tunnelFastNight = prefs.tunnelFastNight
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(tunnelBtn, chipLp())

        hbmBtn = makeChipButton("") {
            prefs.dayHbmMode = !prefs.dayHbmMode
            ambientLightController?.dayHbmEnabled = prefs.dayHbmMode
            applyBrightness()
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(hbmBtn, chipLp())

        gadgetBtn = makeChipButton("") {
            handleGadgetToggleClick()
        }
        row2.addView(gadgetBtn, chipLp())

        usbRxBtn = makeChipButton("") {
            val cur = usbLink?.isManualEnabled() == true
            usbLink?.setManualEnabled(!cur)
            updateButtonLabels()
            updateStatusText()
            scheduleHideControls(8000L)
        }
        row2.addView(usbRxBtn, chipLp())

        modeBtn = makeChipButton("") {
            prefs.cameraViewMode = !prefs.cameraViewMode
            hudView.cameraViewMode = prefs.cameraViewMode
            updateButtonLabels()
            scheduleHideControls(8000L)
        }
        row2.addView(modeBtn, chipLp())

        bar.addView(wrapHorizontalScroll(row2))

        statusText = TextView(this).apply {
            setTextColor(Color.rgb(176, 190, 197))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.6f)
            setPadding(dp(4), dp(3), dp(4), 0)
            maxLines = 2
        }
        bar.addView(
            statusText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        return bar
    }

    private fun buildAlignmentPresetBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60D1218"))
                setStroke(dp(1), 0xFF00FF66.toInt())
                cornerRadius = dp(10).toFloat()
            }
        }
        preset100Btn = makeChipButton("1.00x (원본)") { selectAnamorphicRatio(HudPrefs.RATIO_100) }
        preset120Btn = makeChipButton("1.20x (6:5)") { selectAnamorphicRatio(HudPrefs.RATIO_120) }
        preset125Btn = makeChipButton("1.25x (5:4)") { selectAnamorphicRatio(HudPrefs.RATIO_125) }
        val closeBtn = makeChipButton("정렬 닫기") {
            filmAttachMode = false
            updateAlignmentBarVisibility()
            updateButtonLabels()
            pushCurrentUiState(SystemClock.elapsedRealtime(), forceImmediate = true)
        }
        bar.addView(preset100Btn, chipLp())
        bar.addView(preset120Btn, chipLp())
        bar.addView(preset125Btn, chipLp())
        bar.addView(closeBtn)
        return bar
    }

    private fun selectAnamorphicRatio(ratio: Float) {
        prefs.anamorphicRatio = ratio
        updateButtonLabels()
        updateStatusText()
        pushCurrentUiState(SystemClock.elapsedRealtime(), forceImmediate = true)
    }

    private fun updateAlignmentBarVisibility() {
        if (!this::alignmentBar.isInitialized) return
        alignmentBar.visibility = if (filmAttachMode && !hudView.blankedForSleep) View.VISIBLE else View.GONE
        updateGadgetBannerVisibility()
    }

    private fun wrapHorizontalScroll(content: LinearLayout): HorizontalScrollView {
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(
                content,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun handleGadgetToggleClick() {
        if (gadgetSwitchBusy) return
        val toPureAcm = !currentGadget.isPureAcmHud()
        userRestoredStockInSession = !toPureAcm
        gadgetSwitchBusy = true
        updateButtonLabels()
        scheduleHideControls(10000L)
        gadgetExecutor.execute {
            var ok = false
            var id = currentGadget
            var errMsg: String? = null
            try {
                val res = if (toPureAcm) {
                    UsbAccessoryLink.switchToPureAcmGadgetViaRoot()
                } else {
                    UsbAccessoryLink.restoreStockGadgetViaRoot()
                }
                ok = res.first
                id = res.second
                currentGadget = id
            } catch (t: Throwable) {
                errMsg = t.message ?: t.javaClass.simpleName
            } finally {
                mainHandler.post {
                    gadgetSwitchBusy = false
                    lastPureAcmAttemptFailed = toPureAcm && (!ok || errMsg != null)
                    if (toPureAcm && ok && usbLink?.isManualEnabled() != true) {
                        usbLink?.setManualEnabled(true)
                    }
                    updateGadgetBanner()
                    updateButtonLabels()
                    updateStatusText()
                    val fnStr = id.functions.ifEmpty { "-" }
                    val cfgfsStr = id.sysUsbConfigfs.ifEmpty { "-" }
                    val msg = if (errMsg != null) {
                        "가젯 전환 오류: $errMsg"
                    } else if (toPureAcm) {
                        val ipHint = if (id.wlanIp.isNotEmpty()) "${id.wlanIp}:5555" else "172.19.110.168:5555"
                        if (ok) "1d6b:0104 적용 성공 (fn=$fnStr, cfgfs=$cfgfsStr) · 무선 ADB $ipHint"
                        else "1d6b:0104 적용 실패 (${id.vidPid}, fn=$fnStr, cfgfs=$cfgfsStr)"
                    } else {
                        if (ok) "순정 USB(04e8:6860) 복원 완료 · DR-daemon 재기동"
                        else "순정 복원 확인 필요 (${id.vidPid}, fn=$fnStr, cfgfs=$cfgfsStr)"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    mainHandler.postDelayed({ refreshGadgetIdentityAsync() }, 1200L)
                }
            }
        }
    }

    private fun makeChipButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f)
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(28)
            minimumHeight = dp(28)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener { onClick() }
            styleChip(this, active = false)
        }
    }

    private fun styleChip(btn: Button, active: Boolean) {
        btn.background = GradientDrawable().apply {
            setColor(if (active) Color.parseColor("#2A00E5FF") else Color.rgb(34, 40, 48))
            setStroke(dp(1), if (active) Color.parseColor("#FF00E5FF") else Color.rgb(72, 86, 98))
            cornerRadius = dp(6).toFloat()
        }
        btn.setTextColor(if (active) Color.parseColor("#FF00E5FF") else Color.WHITE)
    }

    private fun chipLp(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = dp(5)
        }
    }

    private fun toggleControlBar() {
        if (controlBar.visibility == View.VISIBLE) {
            mainHandler.removeCallbacks(hideControlsRunnable)
            controlBar.visibility = View.GONE
            hudView.controlsOverlayOpen = false
        } else {
            refreshGadgetIdentityAsync()
            updateButtonLabels()
            updateStatusText()
            controlBar.visibility = View.VISIBLE
            hudView.controlsOverlayOpen = true
            scheduleHideControls(10000L)
        }
        updateGadgetBannerVisibility()
    }

    private fun scheduleHideControls(delayMs: Long) {
        mainHandler.removeCallbacks(hideControlsRunnable)
        mainHandler.postDelayed(hideControlsRunnable, delayMs)
    }

    private fun updateButtonLabels() {
        mirrorHBtn.text = if (prefs.mirrorEnabled) "좌우반전:ON" else "좌우반전:OFF"
        styleChip(mirrorHBtn, active = prefs.mirrorEnabled)
        mirrorVBtn.text = if (prefs.mirrorVertical) "상하반전:ON" else "상하반전:OFF"
        styleChip(mirrorVBtn, active = prefs.mirrorVertical)

        val curRatio = HudPrefs.snapAnamorphicRatio(prefs.anamorphicRatio)
        ratioBtn.text = "비율:${"%.2f".format(curRatio)}x"
        styleChip(ratioBtn, active = curRatio > 1.05f)
        val curStyle = prefs.getDesignStyleEnum()
        styleBtn.text = curStyle.chipLabel
        styleChip(styleBtn, active = curStyle != HudDesignStyle.CLASSIC)
        alignBtn.text = if (filmAttachMode) "정렬:ON" else "정렬격자"
        styleChip(alignBtn, active = filmAttachMode)

        if (this::preset100Btn.isInitialized) {
            styleChip(preset100Btn, active = curRatio < 1.10f)
            styleChip(preset120Btn, active = curRatio in 1.10f..1.225f)
            styleChip(preset125Btn, active = curRatio > 1.225f)
        }

        dayNightBtn.text = when (prefs.dayNightMode) {
            HudPrefs.DAY_NIGHT_FORCE_DAY -> "모드:주간"
            HudPrefs.DAY_NIGHT_FORCE_NIGHT -> "모드:야간"
            else -> if (ambientLightController?.isNightMode == true) "자동(야간)" else "자동(주간)"
        }
        styleChip(dayNightBtn, active = prefs.dayNightMode != HudPrefs.DAY_NIGHT_AUTO)

        nightBrightBtn.text = "야간 ${(prefs.nightBrightness * 100).toInt()}%"
        ttcBtn.text = if (prefs.tbtTtcSec >= 45) "임박:1분" else "임박:30초"
        styleChip(ttcBtn, active = prefs.tbtTtcSec >= 45)
        tunnelBtn.text = if (prefs.tunnelFastNight) "터널:2.5s" else "터널:5s"
        styleChip(tunnelBtn, active = prefs.tunnelFastNight)
        hbmBtn.text = if (prefs.dayHbmMode) "HBM:ON" else "HBM:OFF"
        styleChip(hbmBtn, active = prefs.dayHbmMode)

        usbRxBtn.text = if (usbLink?.isManualEnabled() == true) "USB:ttyGS0" else "USB:OFF"
        styleChip(usbRxBtn, active = usbLink?.isManualEnabled() == true)
        gadgetBtn.text = when {
            gadgetSwitchBusy -> "가젯전환중..."
            currentGadget.isPureAcmHud() -> "가젯:ACM"
            else -> "가젯:순정"
        }
        styleChip(gadgetBtn, active = currentGadget.isPureAcmHud())
        modeBtn.text = if (prefs.cameraViewMode) "CAM:ON" else "CAM모드"
        styleChip(modeBtn, active = prefs.cameraViewMode)
    }

    private fun ensureDefaultAcmAndRxOnStart() {
        if (gadgetSwitchBusy || gadgetExecutor.isShutdown || userRestoredStockInSession) return
        gadgetExecutor.execute {
            val initial = UsbAccessoryLink.readGadgetIdentityViaRoot()
            currentGadget = initial
            if (initial.isPureAcmHud()) {
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        if (usbLink?.isManualEnabled() != true) {
                            usbLink?.setManualEnabled(true)
                        }
                        updateGadgetBanner()
                        updateButtonLabels()
                        updateStatusText()
                    }
                }
                return@execute
            }
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    gadgetSwitchBusy = true
                    updateButtonLabels()
                }
            }
            var ok = false
            var id = initial
            var errMsg: String? = null
            try {
                val res = UsbAccessoryLink.switchToPureAcmGadgetViaRoot()
                ok = res.first
                id = res.second
                currentGadget = id
            } catch (t: Throwable) {
                errMsg = t.message ?: t.javaClass.simpleName
            } finally {
                mainHandler.post {
                    gadgetSwitchBusy = false
                    if (!isFinishing && !isDestroyed) {
                        lastPureAcmAttemptFailed = !ok || errMsg != null
                        if (usbLink?.isManualEnabled() != true) {
                            usbLink?.setManualEnabled(true)
                        }
                        updateGadgetBanner()
                        updateButtonLabels()
                        updateStatusText()
                        val msg = if (errMsg != null) {
                            "자동 ACM 전환 오류: $errMsg"
                        } else if (ok) {
                            "기본 ACM 자동 전환 완료 (1d6b:0104 · ttyGS0 수신 ON)"
                        } else {
                            "기본 ACM 자동 전환 확인 필요 (${id.vidPid} · ${id.functions})"
                        }
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                        mainHandler.postDelayed({ refreshGadgetIdentityAsync() }, 1200L)
                    }
                }
            }
        }
    }

    private fun refreshGadgetIdentityAsync() {
        if (gadgetSwitchBusy || gadgetExecutor.isShutdown) return
        gadgetExecutor.execute {
            val id = UsbAccessoryLink.readGadgetIdentityViaRoot()
            currentGadget = id
            mainHandler.post {
                if (!isFinishing && !isDestroyed) {
                    updateGadgetBanner()
                    updateButtonLabels()
                }
            }
        }
    }

    private fun updateGadgetBanner() {
        val g = currentGadget
        val fnLabel = if (g.functions.isNotEmpty()) g.functions else "-"
        val cfgfsLabel = if (g.sysUsbConfigfs.isNotEmpty()) "cfgfs=${g.sysUsbConfigfs}" else "cfgfs=-"
        val adbLabel = if (g.wlanIp.isNotEmpty() && g.adbTcpPort.isNotEmpty()) {
            "${g.wlanIp}:${g.adbTcpPort}"
        } else if (g.wlanIp.isNotEmpty()) {
            g.wlanIp
        } else {
            "Wi-Fi 미연결"
        }
        val (statusTag, color) = when {
            g.isPureAcmHud() -> {
                lastPureAcmAttemptFailed = false
                "1d6b:0104 적용 성공" to Color.rgb(74, 222, 128)
            }
            g.isGoogleAoaFallback() -> "1d6b:0104 실패(AOA/18d1 튕김)" to Color.rgb(248, 113, 113)
            lastPureAcmAttemptFailed -> "1d6b:0104 적용 실패" to Color.rgb(248, 113, 113)
            else -> "순정" to Color.rgb(251, 191, 36)
        }
        gadgetBanner.text = "USB ID: ${g.vidPid} · ${g.product} [$fnLabel | $cfgfsLabel] · $statusTag  |  무선ADB: $adbLabel"
        gadgetBanner.setTextColor(color)
        updateGadgetBannerVisibility()
    }

    private fun updateGadgetBannerVisibility() {
        if (hudView.blankedForSleep || filmAttachMode) {
            gadgetBanner.visibility = View.GONE
            return
        }
        val hasError = currentGadget.isGoogleAoaFallback() || lastPureAcmAttemptFailed
        gadgetBanner.visibility = if (hudView.controlsOverlayOpen || hasError) View.VISIBLE else View.GONE
    }

    private fun applyBrightness() {
        if (hudView.blankedForSleep) return
        val lp = window.attributes
        // Keep hardware brightness at 100% by default (Day AND Night; Night dims RGB values to 50%).
        // Remove the old 40C CAUTION -> 0.45f cliff that darkened dashboard daytime visibility.
        val thermalCap = when (lastThermal?.thermalLevel ?: ThermalLevel.NORMAL) {
            ThermalLevel.CRITICAL -> 0.75f
            ThermalLevel.CAUTION -> 1.0f
            ThermalLevel.NORMAL -> 1.0f
        }
        val useHbm = prefs.dayHbmMode &&
            currentNightBlend < 0.5f &&
            thermalCap >= 0.99f &&
            isSystemAutoBrightnessEnabled()
        lp.screenBrightness = if (useHbm) {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        } else {
            thermalCap
        }
        window.attributes = lp
    }

    private fun isSystemAutoBrightnessEnabled(): Boolean {
        return try {
            Settings.System.getInt(
                contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } catch (_: Exception) {
            false
        }
    }

    private fun updateStatusText() {
        val stats = lastStats
        val th = lastThermal
        val luxStr = ambientLightController?.let {
            if (it.hasReading) "${it.lastLux.toInt()}lx(med ${it.medianLux.toInt()})"
            else if (it.isAvailable) "조도대기"
            else "센서없음"
        } ?: ""
        val rx = usbLink?.rxCount ?: 0L
        val rawBytes = usbLink?.liveRawBytes ?: 0L
        val syncMatches = usbLink?.liveSyncMatches ?: 0L
        val crcErr = usbLink?.liveCrcErrors ?: 0L
        val hz = usbLink?.currentHz ?: stats?.hz ?: 0f
        val linkBadge = when {
            usbState == UsbLinkState.CONNECTED -> "USB ttyGS0"
            usbLink?.isManualEnabled() == true -> "ttyGS0 대기"
            else -> "USB OFF"
        }
        val scenePrefix = if (activeDemoScene != HudDemoScene.LIVE) "화면:${activeDemoScene.label} · " else ""
        val resW = hudView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val resH = hudView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val ratioLabel = "${"%.2f".format(HudPrefs.snapAnamorphicRatio(prefs.anamorphicRatio))}x"
        val styleLabel = prefs.getDesignStyleEnum().chipLabel
        val drawFps = hudView.getActualRenderFps()
        val drawStr = if (drawFps <= 0.05f) "Idle" else "${"%.1f".format(drawFps)}fps"
        val skips = hudView.dirtySkipCount
        val line1 = "$scenePrefix$resW×$resH ($ratioLabel·$styleLabel) · Draw:$drawStr(skip:$skips) · RX:${"%.1f".format(hz)}Hz · $linkBadge (Raw:${rawBytes}B Sync:$syncMatches CRC:$crcErr RX:$rx)"
        val warnSuffix = if (th?.chargeLimitWarning == true) " · ⚠ 충전 제한 미적용" else ""
        val line2 = if (th != null) {
            "${th.batteryPct}% · ${"%.1f".format(th.tempC)}°C (${th.thermalLevel.name}) · $luxStr · ${th.accStatusSummary}$warnSuffix"
        } else {
            "배터리 대기 · $luxStr"
        }
        statusText.setTextColor(
            if (th?.chargeLimitWarning == true) 0xFFFFB74D.toInt() else Color.rgb(176, 190, 197)
        )
        statusText.text = "$line1\n$line2"
    }

    private fun formatLocalEndpoint(): String {
        if (usbState == UsbLinkState.CONNECTED) {
            return "USB CDC-ACM 단방향 수신 (/dev/ttyGS0)"
        }
        if (usbLink?.isManualEnabled() == true) {
            return "USB /dev/ttyGS0 연결 대기 중"
        }
        return "USB 수동 수신 OFF (하단 USB 버튼 ON)"
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val TAG = "CasperHUD"
    }
}
