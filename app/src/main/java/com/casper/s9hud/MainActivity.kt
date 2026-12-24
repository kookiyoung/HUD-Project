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
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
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
    private lateinit var mirrorBtn: Button
    private lateinit var modeBtn: Button
    private lateinit var themeBtn: Button
    private lateinit var artBtn: Button
    private lateinit var gadgetBtn: Button
    private lateinit var usbRxBtn: Button
    private lateinit var brightnessBtn: Button
    private lateinit var statusText: TextView

    private val gadgetExecutor = Executors.newSingleThreadExecutor()
    @Volatile
    private var currentGadget: UsbAccessoryLink.GadgetIdentity =
        UsbAccessoryLink.GadgetIdentity("조회중", "", "", "...", "", "", "", "", "", "")
    private var gadgetSwitchBusy = false
    private var lastPureAcmAttemptFailed = false
    private var skipAutoAcm = false
    private var userRestoredStockInSession = false
    private var statusTickCount = 0

    private var usbLink: UsbAccessoryLink? = null
    private var thermalMonitor: ThermalPowerMonitor? = null
    private var ambientLightController: AmbientLightController? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastStats: TelemetryStats? = null
    private var lastThermal: ThermalPowerState? = null
    private var usbState: UsbLinkState = UsbLinkState.DISCONNECTED
    private var usbDetail: String = "대기 중"
    private var unplugRemainingSec = 0
    private var powerReceiverRegistered = false

    private val hideControlsRunnable = Runnable {
        controlBar.visibility = View.GONE
        hudView.controlsOverlayOpen = false
    }

    private val statusRefreshRunnable = object : Runnable {
        override fun run() {
            statusTickCount++
            if (statusTickCount % 5 == 0) {
                refreshGadgetIdentityAsync()
            }
            updateStatusText()
            hudView.localEndpointHint = formatLocalEndpoint()
            hudView.postInvalidateOnAnimation()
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
        artCache = AlbumArtCache(this)

        configureWindow()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        hudView = HudView(this).apply {
            applyLaunchOverrides(intent)
            mirrorEnabled = prefs.mirrorEnabled
            cameraViewMode = prefs.cameraViewMode
            artDimMode = prefs.artDimMode
            theme = HudTheme.fromId(prefs.themeId)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f)
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#B8111318"))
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
            setMargins(dp(16), dp(8), dp(16), dp(14))
        }
        root.addView(controlBar, barLp)

        setContentView(root)
        applyBrightness()
        hideSystemBars()
        updateButtonLabels()
        updateStatusText()
        refreshGadgetIdentityAsync()
        hudView.controlsOverlayOpen = true
        scheduleHideControls(5000L)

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
            hudView.cameraViewMode = prefs.cameraViewMode
            hudView.theme = HudTheme.fromId(prefs.themeId)
            if (prefs.autoBrightnessEnabled && !hudView.blankedForSleep) {
                ambientLightController?.start()
            } else {
                ambientLightController?.stop()
            }
            applyBrightness()
            updateButtonLabels()
            updateStatusText()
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
        if (intent.hasExtra("auto_brightness")) {
            prefs.autoBrightnessEnabled = intent.getBooleanExtra("auto_brightness", prefs.autoBrightnessEnabled)
            changed = true
        }
        if (intent.hasExtra("cam_mode")) {
            prefs.cameraViewMode = intent.getBooleanExtra("cam_mode", prefs.cameraViewMode)
            changed = true
        }
        return changed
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
            }
        }.also { it.start() }

        ambientLightController = AmbientLightController(this) { _, _ ->
            applyBrightness()
            updateButtonLabels()
            updateStatusText()
        }.also {
            if (prefs.autoBrightnessEnabled && !hudView.blankedForSleep) {
                it.start()
            }
        }
    }

    private fun startNetworkServices() {
        // Network sockets (TCP/UDP/RNDIS) intentionally disabled: pure unidirectional USB L2 only.
        if (usbLink == null) {
            usbLink = UsbAccessoryLink(
                context = this,
                artCache = artCache,
                onTelemetry = { data, stats ->
                    lastStats = stats
                    hudView.updateTelemetry(data, stats)
                },
                onMedia = { media ->
                    hudView.updateMedia(media)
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
        gadgetBanner.visibility = View.VISIBLE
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
        Log.i(TAG, "Wake restored ($reason)")
    }

    private fun enterLowPowerSleep() {
        hudView.unplugCountdownSec = 0
        hudView.blankedForSleep = true
        gadgetBanner.visibility = View.GONE
        ambientLightController?.stop()
        mainHandler.removeCallbacks(statusRefreshRunnable)
        thermalMonitor?.setLowPowerMode(true)
        stopNetworkServices()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = 0.01f
        window.attributes = lp
        Log.i(TAG, "Unplug countdown expired: screen blanked, sockets & polling paused")
    }

    private fun buildControlBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6111318"))
                setStroke(dp(1), 0x26FFFFFF)
                cornerRadius = dp(10).toFloat()
            }
        }

        mirrorBtn = makeChipButton("") {
            prefs.mirrorEnabled = !prefs.mirrorEnabled
            hudView.mirrorEnabled = prefs.mirrorEnabled
            updateButtonLabels()
            scheduleHideControls(6000L)
        }
        bar.addView(mirrorBtn, chipLp())

        modeBtn = makeChipButton("") {
            prefs.cameraViewMode = !prefs.cameraViewMode
            hudView.cameraViewMode = prefs.cameraViewMode
            updateButtonLabels()
            scheduleHideControls(6000L)
        }
        bar.addView(modeBtn, chipLp())

        themeBtn = makeChipButton("") {
            val nextId = (prefs.themeId + 1) % HudTheme.values().size
            prefs.themeId = nextId
            hudView.theme = HudTheme.fromId(nextId)
            updateButtonLabels()
            scheduleHideControls(6000L)
        }
        bar.addView(themeBtn, chipLp())

        artBtn = makeChipButton("") {
            val next = (prefs.artDimMode + 1) % 3
            prefs.artDimMode = next
            hudView.artDimMode = next
            updateButtonLabels()
            scheduleHideControls(5000L)
        }
        bar.addView(artBtn, chipLp())

        gadgetBtn = makeChipButton("") {
            if (gadgetSwitchBusy) return@makeChipButton
            val toPureAcm = !currentGadget.isPureAcmHud()
            userRestoredStockInSession = !toPureAcm
            gadgetSwitchBusy = true
            updateButtonLabels()
            scheduleHideControls(8000L)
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
                            if (ok) "1d6b:0104 적용 성공 (idVendor=${id.rawIdVendor}, idProduct=${id.rawIdProduct}, fn=$fnStr, cfgfs=$cfgfsStr) · 무선 ADB $ipHint"
                            else "1d6b:0104 적용 실패 (idVendor=${id.rawIdVendor}, idProduct=${id.rawIdProduct}, fn=$fnStr, cfgfs=$cfgfsStr)"
                        } else {
                            if (ok) "순정 USB(04e8:6860) 복원 완료 · DR-daemon 재기동"
                            else "순정 복원 확인 필요 (idVendor=${id.rawIdVendor}, idProduct=${id.rawIdProduct}, fn=$fnStr, cfgfs=$cfgfsStr)"
                        }
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                        mainHandler.postDelayed({ refreshGadgetIdentityAsync() }, 1200L)
                    }
                }
            }
        }
        bar.addView(gadgetBtn, chipLp())

        usbRxBtn = makeChipButton("") {
            val cur = usbLink?.isManualEnabled() == true
            usbLink?.setManualEnabled(!cur)
            updateButtonLabels()
            updateStatusText()
            scheduleHideControls(6000L)
        }
        bar.addView(usbRxBtn, chipLp())

        val dimDown = makeChipButton("밝기 -") {
            if (prefs.autoBrightnessEnabled) {
                val base = getEffectiveBrightness()
                prefs.autoBrightnessEnabled = false
                ambientLightController?.stop()
                prefs.brightness = base - 0.15f
            } else {
                prefs.brightness = prefs.brightness - 0.15f
            }
            applyBrightness()
            updateButtonLabels()
            updateStatusText()
            scheduleHideControls(5000L)
        }
        bar.addView(dimDown, chipLp())

        brightnessBtn = makeChipButton("") {
            val enableAuto = !prefs.autoBrightnessEnabled
            if (enableAuto) {
                prefs.autoBrightnessEnabled = true
                ambientLightController?.start()
            } else {
                prefs.brightness = getEffectiveBrightness()
                prefs.autoBrightnessEnabled = false
                ambientLightController?.stop()
            }
            applyBrightness()
            updateButtonLabels()
            updateStatusText()
            scheduleHideControls(5000L)
        }
        bar.addView(brightnessBtn, chipLp())

        val dimUp = makeChipButton("밝기 +") {
            if (prefs.autoBrightnessEnabled) {
                val base = getEffectiveBrightness()
                prefs.autoBrightnessEnabled = false
                ambientLightController?.stop()
                prefs.brightness = base + 0.15f
            } else {
                prefs.brightness = prefs.brightness + 0.15f
            }
            applyBrightness()
            updateButtonLabels()
            updateStatusText()
            scheduleHideControls(5000L)
        }
        bar.addView(dimUp, chipLp())

        statusText = TextView(this).apply {
            setTextColor(Color.rgb(200, 200, 200))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
            setPadding(dp(6), 0, dp(2), 0)
            maxLines = 3
        }
        bar.addView(
            statusText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        return bar
    }

    private fun makeChipButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.2f)
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(30)
            minimumHeight = dp(30)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                setColor(Color.rgb(40, 40, 40))
                setStroke(dp(1), Color.rgb(90, 90, 90))
                cornerRadius = dp(6).toFloat()
            }
            setOnClickListener { onClick() }
        }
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
            updateButtonLabels()
            updateStatusText()
            controlBar.visibility = View.VISIBLE
            hudView.controlsOverlayOpen = true
            scheduleHideControls(6000L)
        }
    }

    private fun scheduleHideControls(delayMs: Long) {
        mainHandler.removeCallbacks(hideControlsRunnable)
        mainHandler.postDelayed(hideControlsRunnable, delayMs)
    }

    private fun updateButtonLabels() {
        mirrorBtn.text = if (prefs.mirrorEnabled) "미러: ON" else "정방향"
        modeBtn.text = if (prefs.cameraViewMode) "모드: CAM" else "모드: HUD"
        themeBtn.text = "테마: ${HudTheme.fromId(prefs.themeId).shortLabel}"
        artBtn.text = when (prefs.artDimMode) {
            HudPrefs.ART_MODE_DIM_DESAT -> "아트: 억제"
            HudPrefs.ART_MODE_FULL -> "아트: 원본"
            else -> "아트: 숨김"
        }
        usbRxBtn.text = if (usbLink?.isManualEnabled() == true) "USB: ttyGS0" else "USB: OFF"
        gadgetBtn.text = when {
            gadgetSwitchBusy -> "가젯 전환중..."
            currentGadget.isPureAcmHud() -> "가젯: ACM(1d6b)"
            else -> "가젯: 순정(04e8)"
        }
        val pct = (getEffectiveBrightness() * 100).toInt()
        brightnessBtn.text = if (prefs.autoBrightnessEnabled) "자동 $pct%" else "수동 $pct%"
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
    }

    private fun applyBrightness() {
        if (hudView.blankedForSleep) return
        val lp = window.attributes
        lp.screenBrightness = getEffectiveBrightness()
        window.attributes = lp
    }

    private fun getEffectiveBrightness(): Float {
        val base = if (prefs.autoBrightnessEnabled && (ambientLightController?.hasReading == true)) {
            ambientLightController!!.currentBrightness
        } else {
            prefs.brightness
        }
        val cap = when (lastThermal?.thermalLevel ?: ThermalLevel.NORMAL) {
            ThermalLevel.CRITICAL -> 0.25f
            ThermalLevel.CAUTION -> 0.45f
            ThermalLevel.NORMAL -> 1.0f
        }
        return base.coerceIn(0.10f, cap)
    }

    private fun updateStatusText() {
        val stats = lastStats
        val th = lastThermal
        val luxStr = ambientLightController?.let {
            if (it.hasReading) "${it.lastLux.toInt()}lx"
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
        val line1 = "$linkBadge · ${"%.1f".format(hz)}Hz  Raw:${rawBytes}B  Sync:$syncMatches  CRCerr:$crcErr  RX:$rx  seq:${stats?.lastSeq ?: -1}"
        val warnSuffix = if (th?.chargeLimitWarning == true) " · ⚠ 충전 제한 미적용 (루팅 필요)" else ""
        val line2 = if (th != null) {
            "${th.batteryPct}% · ${"%.1f".format(th.tempC)}°C (${th.thermalLevel.name}) · $luxStr · ${th.accStatusSummary}$warnSuffix"
        } else {
            "배터리 대기 · $luxStr"
        }
        statusText.setTextColor(
            if (th?.chargeLimitWarning == true) 0xFFFFB74D.toInt() else Color.rgb(200, 200, 200)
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
