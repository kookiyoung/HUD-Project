package com.casper.s9hud

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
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
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {
    private lateinit var prefs: HudPrefs
    private lateinit var hudView: HudView
    private lateinit var artCache: AlbumArtCache
    private lateinit var controlBar: LinearLayout
    private lateinit var mirrorBtn: Button
    private lateinit var modeBtn: Button
    private lateinit var themeBtn: Button
    private lateinit var artBtn: Button
    private lateinit var brightnessBtn: Button
    private lateinit var statusText: TextView

    private var mediaServer: MediaTcpServer? = null
    private var usbLink: UsbAccessoryLink? = null
    private var chudTcpConnected = false
    private var chudTcpDetail = ""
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
        hudView.controlsOverlayOpen = true
        scheduleHideControls(5000L)

        startServices()
        usbLink?.handleIntent(intent)
        registerPowerEvents()
        if (intent?.getStringExtra(PowerConnectionReceiver.EXTRA_POWER_EVENT) == PowerConnectionReceiver.EVENT_CONNECTED) {
            handlePowerConnected()
        }
        mainHandler.postDelayed(statusRefreshRunnable, 1000L)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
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
        mediaServer?.stop()
        usbLink?.stop()
        thermalMonitor?.stop()
        ambientLightController?.stop()
        super.onDestroy()
    }

    private fun configureWindow() {
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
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
        if (mediaServer == null) {
            mediaServer = MediaTcpServer(
                port = prefs.tcpPort,
                artCache = artCache,
                onMedia = { media ->
                    hudView.updateMedia(media)
                    Log.i(
                        TAG,
                        "Media updated: track=${media.trackId} title='${media.title}' cached=${media.fromCache} hasArt=${media.artwork != null}"
                    )
                },
                onChudTelemetry = { data, stats ->
                    lastStats = stats
                    hudView.updateTelemetry(data, stats)
                },
                onChudCameraFrame = { camFrame ->
                    hudView.updateCameraFrame(camFrame)
                },
                onChudStreamState = { connected, detail ->
                    chudTcpConnected = connected
                    chudTcpDetail = detail
                    mainHandler.post {
                        hudView.localEndpointHint = formatLocalEndpoint()
                        updateStatusText()
                    }
                }
            ).also { it.start() }
        }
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
        mediaServer?.stop()
        mediaServer = null
        usbLink?.stop()
        usbLink = null
        chudTcpConnected = false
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
        startNetworkServices()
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
        val pct = (getEffectiveBrightness() * 100).toInt()
        brightnessBtn.text = if (prefs.autoBrightnessEnabled) "자동 $pct%" else "수동 $pct%"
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
        val linkBadge = when {
            usbState == UsbLinkState.CONNECTED -> "USB AOA 직결"
            chudTcpConnected -> "CHUD 직결(검증)"
            usbState == UsbLinkState.PERMISSION_REQUIRED -> "USB 권한대기"
            else -> "USB AOA 대기"
        }
        val line1 = "$linkBadge · ${"%.1f".format(stats?.hz ?: 0f)}Hz  seq:${stats?.lastSeq ?: -1}  drop:${stats?.droppedOutOfOrder ?: 0}"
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
            return "USB AOA 직결 · 데이터 대기 중"
        }
        if (chudTcpConnected) {
            return "CHUD 스트림 직결 · 데이터 대기 중"
        }
        if (usbState == UsbLinkState.PERMISSION_REQUIRED) {
            return "USB 액세서리 권한 허용 필요"
        }
        return "USB AOA 연결 대기 중"
    }

    private fun getLocalIpv4(): String? {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return try {
            @Suppress("DEPRECATION")
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt == 0) null
            else "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}.${ipInt shr 24 and 0xff}"
        } catch (_: Exception) {
            null
        }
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
