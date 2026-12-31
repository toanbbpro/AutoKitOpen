package com.toanbb.autokitopen.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.toanbb.autokitopen.R
import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.audio.drawerFractionToTranslationY
import com.toanbb.autokitopen.audio.drawerTranslationYToFraction
import com.toanbb.autokitopen.audio.maxDrawerOffsetY
import com.toanbb.autokitopen.log.FileLogger
import com.toanbb.autokitopen.service.AutoKitService
import com.toanbb.autokitopen.update.UpdateManager
import com.toanbb.autokitopen.usb.Protocol
import com.toanbb.autokitopen.video.fitSize
import kotlin.math.abs

class MainActivity : Activity(), SurfaceHolder.Callback, AutoKitService.UiCallback {
    companion object {
        private const val REQ_PERMISSIONS = 100
        private const val DRAWER_AUTO_COLLAPSE_MS = 4000L
        private const val DRAWER_EDGE_MARGIN_DP = 8f
        const val EXTRA_PROMPT_UPDATE = "com.toanbb.autokitopen.PROMPT_UPDATE"
    }

    private lateinit var rootFrame: View
    private lateinit var surfaceView: SurfaceView
    private lateinit var wallpaperView: TechWallpaperView
    private var videoW = 0
    private var videoH = 0
    private lateinit var statusContainer: View
    private lateinit var statusText: TextView
    private lateinit var btInfoText: TextView
    private lateinit var pairedSection: View
    private lateinit var pairedListContainer: LinearLayout
    private lateinit var perfOverlay: TextView
    private lateinit var settingsDrawer: View
    private lateinit var settingsHandle: View
    private lateinit var settingsHandleIcon: View
    private lateinit var settingsPanel: View
    private lateinit var btnSettings: View
    private var settingsPanelWidth = 0f
    private var settingsDrawerOpen = false
    private val drawerHandler = Handler(Looper.getMainLooper())
    private val autoCollapseRunnable = Runnable { setSettingsDrawerOpen(false, animate = true) }
    private var cachedPairedDevices: List<Protocol.PairedDevice> = emptyList()
    private var cachedBtName: String? = null

    private val perfHandler = Handler(Looper.getMainLooper())
    private var perfEnabled = false
    private val perfRunnable = object : Runnable {
        override fun run() {
            val svc = service
            if (perfEnabled && svc != null && svc.currentState() == AutoKitService.State.STREAMING) {
                perfOverlay.text = svc.perfSummary()
                perfOverlay.visibility = View.VISIBLE
            } else {
                perfOverlay.visibility = View.GONE
            }
            if (perfEnabled) {
                perfHandler.postDelayed(this, 1000L)
            }
        }
    }

    private var service: AutoKitService? = null
    private var bound = false
    private var shownForVersion: String? = null
    private var updateDialog: AlertDialog? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? AutoKitService.LocalBinder)?.getService() ?: return
            service = svc
            bound = true
            svc.setUiCallback(this@MainActivity)
            if (rootFrame.width > 0 && rootFrame.height > 0) {
                svc.setViewSize(rootFrame.width, rootFrame.height)
            }
            val holder = surfaceView.holder
            if (holder.surface != null && holder.surface.isValid) {
                svc.setSurface(holder.surface)
            }
            svc.triggerScan()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        applyImmersiveMode()

        rootFrame = findViewById(R.id.rootFrame)
        surfaceView = findViewById(R.id.videoSurface)
        wallpaperView = findViewById(R.id.wallpaperView)
        wallpaperView.setMode(AudioSettings(this).wallpaper)
        rootFrame.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val nw = right - left
            val nh = bottom - top
            if (nw != oldRight - oldLeft || nh != oldBottom - oldTop) {
                service?.setViewSize(nw, nh)
                v.post {
                    applyVideoFit()
                    applySettingsDrawerY()
                }
            }
        }
        statusContainer = findViewById(R.id.statusContainer)
        statusText = findViewById(R.id.statusText)
        btInfoText = findViewById(R.id.btInfoText)
        pairedSection = findViewById(R.id.pairedSection)
        pairedListContainer = findViewById(R.id.pairedListContainer)
        perfOverlay = findViewById(R.id.perfOverlay)
        settingsDrawer = findViewById(R.id.settingsDrawer)
        settingsHandle = findViewById(R.id.settingsHandle)
        settingsHandleIcon = findViewById(R.id.settingsHandleIcon)
        settingsPanel = findViewById(R.id.settingsPanel)
        btnSettings = findViewById(R.id.btnSettings)

        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { v, event ->
            handleSurfaceTouch(v, event)
        }

        setupSettingsDrawer()
        btnSettings.setOnClickListener {
            setSettingsDrawerOpen(false, animate = false)
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        requestNeededPermissions()
        startAndBindService()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val promptUpdate = consumePromptUpdateExtra(intent)
        service?.triggerScan()
        if (promptUpdate) {
            maybeShowUpdateDialog(service?.currentState() ?: AutoKitService.State.SEARCHING, force = true)
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        applyVideoFit()
        val curSettings = AudioSettings(this)
        wallpaperView.setMode(curSettings.wallpaper)
        if (cachedPairedDevices.isNotEmpty()) {
            renderPairedDevices(cachedPairedDevices, cachedBtName)
        }
        perfEnabled = curSettings.showPerfOverlay
        perfHandler.removeCallbacks(perfRunnable)
        perfHandler.post(perfRunnable)
        if (settingsPanelWidth > 0f) {
            setSettingsDrawerOpen(false, animate = false)
        }
        applySettingsDrawerY()
        FileLogger.tryUpgradeToPublic(applicationContext)
        service?.triggerScan()
        service?.reclaimAudioFocus()
        val promptUpdate = consumePromptUpdateExtra(intent)
        maybeShowUpdateDialog(service?.currentState() ?: AutoKitService.State.SEARCHING, force = promptUpdate)
    }

    private fun consumePromptUpdateExtra(i: Intent?): Boolean {
        if (i?.getBooleanExtra(EXTRA_PROMPT_UPDATE, false) != true) return false
        i.removeExtra(EXTRA_PROMPT_UPDATE)
        return true
    }

    override fun onPause() {
        perfHandler.removeCallbacks(perfRunnable)
        drawerHandler.removeCallbacks(autoCollapseRunnable)
        super.onPause()
    }

    override fun onStop() {
        service?.setSurface(null)
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        val writeIdx = permissions.indexOf(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (writeIdx >= 0) {
            if (grantResults.getOrNull(writeIdx) == PackageManager.PERMISSION_GRANTED) {
                FileLogger.tryUpgradeToPublic(applicationContext)
            } else {
                Toast.makeText(this, getString(R.string.toast_need_storage_permission), Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val svc = service
        if (svc != null) {
            if (svc.handleMappedKeyEvent(event, source = "dispatchKeyEvent")) {
                return true
            }
        } else {
            val codeName = KeyEvent.keyCodeToString(event.keyCode)
            FileLogger.i("Keys", "[dispatchKeyEvent:noSvc] key=$codeName(${event.keyCode}) scan=${event.scanCode} action=${event.action}")
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        drawerHandler.removeCallbacks(autoCollapseRunnable)
        updateDialog?.dismiss()
        updateDialog = null
        if (bound) {
            service?.setUiCallback(null)
            service?.setSurface(null)
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    private fun startAndBindService() {
        val intent = Intent(this, AutoKitService::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun requestNeededPermissions() {
        if (Build.VERSION.SDK_INT < 23) return
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT <= 28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    private fun handleSurfaceTouch(v: View, event: MotionEvent): Boolean {
        if (settingsDrawerOpen && event.actionMasked == MotionEvent.ACTION_DOWN) {
            setSettingsDrawerOpen(false, animate = true)
        }
        val w = v.width
        val h = v.height
        if (w <= 0 || h <= 0) return false
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> Protocol.TOUCH_DOWN
            MotionEvent.ACTION_MOVE -> Protocol.TOUCH_MOVE
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Protocol.TOUCH_UP
            else -> return true
        }
        val xNorm = ((event.x / w) * 10000.0f).toInt().coerceIn(0, 10000)
        val yNorm = ((event.y / h) * 10000.0f).toInt().coerceIn(0, 10000)
        service?.sendTouch(action, xNorm, yNorm)
        return true
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        service?.setSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        service?.setSurface(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        service?.setSurface(null)
    }

    override fun onStateChanged(state: AutoKitService.State, detail: String) {
        runOnUiThread {
            if (state == AutoKitService.State.STREAMING) {
                wallpaperView.visibility = View.GONE
                statusContainer.visibility = View.GONE
            } else {
                wallpaperView.visibility = View.VISIBLE
                statusContainer.visibility = View.VISIBLE
                statusText.text = detail
            }
            if (state == AutoKitService.State.SEARCHING || state == AutoKitService.State.DONGLE_CONNECTED) {
                maybeShowUpdateDialog(state)
            }
        }
    }

    override fun onVideoSizeChanged(width: Int, height: Int) {
        videoW = width
        videoH = height
        applyVideoFit()
    }

    private fun applyVideoFit() {
        val rw = rootFrame.width
        val rh = rootFrame.height
        if (rw <= 0 || rh <= 0) return
        val keepAspect = AudioSettings(this).videoFit == AudioSettings.VIDEO_FIT_ASPECT
        val (targetW, targetH) = if (keepAspect && videoW > 0 && videoH > 0) {
            fitSize(rw, rh, videoW, videoH)
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT to ViewGroup.LayoutParams.MATCH_PARENT
        }
        val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
        if (lp.width != targetW || lp.height != targetH || lp.gravity != Gravity.CENTER) {
            lp.width = targetW
            lp.height = targetH
            lp.gravity = Gravity.CENTER
            surfaceView.layoutParams = lp
        }
    }

    override fun onPairedDevicesChanged(devices: List<Protocol.PairedDevice>, btName: String?) {
        runOnUiThread {
            cachedPairedDevices = devices
            cachedBtName = btName
            renderPairedDevices(devices, btName)
        }
    }

    private fun renderPairedDevices(devices: List<Protocol.PairedDevice>, btName: String?) {
        if (!btName.isNullOrBlank()) {
            btInfoText.text = getString(R.string.bt_dongle_label, btName)
            btInfoText.visibility = View.VISIBLE
        } else {
            btInfoText.visibility = View.GONE
        }

        pairedListContainer.removeAllViews()
        if (devices.isEmpty()) {
            pairedSection.visibility = View.GONE
            return
        }
        pairedSection.visibility = View.VISIBLE
        val settings = AudioSettings(this)
        val pinnedMac = if (settings.autoConnectMode == AudioSettings.AUTO_CONNECT_PINNED) {
            settings.preferredDeviceMac
        } else {
            ""
        }
        val density = resources.displayMetrics.density
        val padH = (14 * density).toInt()
        val padV = (10 * density).toInt()
        val gap = (8 * density).toInt()
        val iconBtnSize = (48 * density).toInt()

        for (dev in devices) {
            val isPinned = pinnedMac.isNotEmpty() && pinnedMac.equals(dev.mac, ignoreCase = true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_device_item)
                setPadding(padH, padV, padH / 2, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    service?.connectToDevice(dev.mac, dev.name)
                }
            }
            val tvName = TextView(this).apply {
                text = if (isPinned) "${dev.name}  •  ${getString(R.string.device_pinned_badge)}" else dev.name
                setTextColor(if (isPinned) 0xFFFFE082.toInt() else 0xFFFFFFFF.toInt())
                textSize = 16f
            }
            val tvMac = TextView(this).apply {
                text = dev.mac
                setTextColor(0xFF9AA4AE.toInt())
                textSize = 12f
            }
            infoCol.addView(tvName)
            infoCol.addView(tvMac)

            val btnPin = TextView(this).apply {
                text = if (isPinned) "★" else "☆"
                setTextColor(if (isPinned) 0xFFFFD54F.toInt() else 0xFF9AA4AE.toInt())
                textSize = 22f
                gravity = Gravity.CENTER
                contentDescription = getString(R.string.pin_device_desc)
                layoutParams = LinearLayout.LayoutParams(iconBtnSize, iconBtnSize)
                setOnClickListener {
                    if (isPinned) {
                        settings.preferredDeviceMac = ""
                        settings.preferredDeviceName = ""
                        settings.autoConnectMode = AudioSettings.AUTO_CONNECT_LAST
                        Toast.makeText(this@MainActivity, R.string.toast_device_unpinned, Toast.LENGTH_SHORT).show()
                    } else {
                        settings.preferredDeviceMac = dev.mac
                        settings.preferredDeviceName = dev.name
                        settings.autoConnectMode = AudioSettings.AUTO_CONNECT_PINNED
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.toast_device_pinned, dev.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    renderPairedDevices(cachedPairedDevices, cachedBtName)
                }
            }

            val btnForget = TextView(this).apply {
                text = "✕"
                setTextColor(0xFFFF8A80.toInt())
                textSize = 18f
                gravity = Gravity.CENTER
                contentDescription = getString(R.string.forget_device_desc)
                layoutParams = LinearLayout.LayoutParams(iconBtnSize, iconBtnSize)
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(R.string.forget_device_title)
                        .setMessage(getString(R.string.forget_device_message, dev.name))
                        .setPositiveButton(R.string.btn_delete) { _, _ ->
                            service?.forgetDevice(dev.mac)
                        }
                        .setNegativeButton(R.string.btn_cancel, null)
                        .show()
                }
            }

            row.addView(infoCol)
            row.addView(btnPin)
            row.addView(btnForget)
            pairedListContainer.addView(row)
        }
    }

    private fun maybeShowUpdateDialog(state: AutoKitService.State, force: Boolean = false) {
        if (!force && (state == AutoKitService.State.PHONE_PLUGGED || state == AutoKitService.State.STREAMING)) return
        val pending = UpdateManager.pendingUpdate(this) ?: return
        val (ver, file) = pending
        if ((!force && shownForVersion == ver) || updateDialog?.isShowing == true) return
        if (isFinishing || isDestroyed) return
        shownForVersion = ver
        updateDialog = AlertDialog.Builder(this)
            .setTitle(R.string.update_dialog_title)
            .setMessage(getString(R.string.update_dialog_msg, ver))
            .setPositiveButton(R.string.btn_install) { _, _ ->
                launchSafeUpdateInstall(file)
            }
            .setNegativeButton(R.string.btn_later, null)
            .show()
    }

    private fun launchSafeUpdateInstall(file: java.io.File) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            try {
                startActivity(UpdateManager.installIntent(this, file))
            } catch (t: Throwable) {
                Toast.makeText(this, getString(R.string.toast_install_failed, t.message ?: ""), Toast.LENGTH_LONG).show()
            }
            return
        }
        val finishAndOpenInstaller = {
            if (bound) {
                service?.setUiCallback(null)
                service?.setSurface(null)
                try {
                    unbindService(connection)
                } catch (_: Throwable) {
                }
                bound = false
                service = null
            }
            stopService(Intent(this, AutoKitService::class.java))
            try {
                startActivity(UpdateManager.installIntent(this, file))
                if (Build.VERSION.SDK_INT < 24) {
                    finishAffinity()
                }
            } catch (t: Throwable) {
                Toast.makeText(this, getString(R.string.toast_install_failed, t.message ?: ""), Toast.LENGTH_LONG).show()
            }
        }
        val svc = service
        if (svc != null) {
            svc.prepareForUpdate { finishAndOpenInstaller() }
        } else {
            stopService(Intent(this, AutoKitService::class.java))
            drawerHandler.postDelayed({ finishAndOpenInstaller() }, 250L)
        }
    }

    private fun applySettingsDrawerY() {
        val rh = rootFrame.height
        val dh = settingsDrawer.height
        if (rh <= 0 || dh <= 0) return
        val marginPx = DRAWER_EDGE_MARGIN_DP * resources.displayMetrics.density
        val fraction = AudioSettings(this).settingsDrawerYFraction
        settingsDrawer.translationY = drawerFractionToTranslationY(fraction, rh, dh, marginPx)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSettingsDrawer() {
        settingsPanel.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = (right - left).toFloat()
            if (w > 0f) {
                settingsPanelWidth = w
                if (settingsDrawer.visibility != View.VISIBLE) {
                    settingsDrawer.translationX = w
                    settingsHandleIcon.rotation = 0f
                    applySettingsDrawerY()
                    settingsDrawer.visibility = View.VISIBLE
                } else if (!settingsDrawerOpen) {
                    settingsDrawer.translationX = w
                }
            }
        }
        settingsDrawer.post {
            val w = settingsPanel.width.toFloat()
            if (w > 0f) {
                settingsPanelWidth = w
                if (!settingsDrawerOpen) {
                    settingsDrawer.translationX = w
                    settingsHandleIcon.rotation = 0f
                }
                applySettingsDrawerY()
                settingsDrawer.visibility = View.VISIBLE
            }
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val marginPx = DRAWER_EDGE_MARGIN_DP * resources.displayMetrics.density
        var downRawX = 0f
        var downRawY = 0f
        var startTransX = 0f
        var startTransY = 0f
        // 0 = none, 1 = horizontal, 2 = vertical
        var dragAxis = 0

        settingsHandle.setOnTouchListener { v, event ->
            if (settingsPanelWidth <= 0f) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drawerHandler.removeCallbacks(autoCollapseRunnable)
                    settingsDrawer.animate().cancel()
                    settingsHandleIcon.animate().cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTransX = settingsDrawer.translationX
                    startTransY = settingsDrawer.translationY
                    dragAxis = 0
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (dragAxis == 0 && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragAxis = if (abs(dy) > abs(dx) * 1.2f) 2 else 1
                    }
                    when (dragAxis) {
                        1 -> {
                            val newTrans = (startTransX + dx).coerceIn(0f, settingsPanelWidth)
                            settingsDrawer.translationX = newTrans
                            val progress = 1f - (newTrans / settingsPanelWidth)
                            settingsHandleIcon.rotation = progress * 180f
                        }
                        2 -> {
                            val maxOffset = maxDrawerOffsetY(rootFrame.height, settingsDrawer.height, marginPx)
                            settingsDrawer.translationY = (startTransY + dy).coerceIn(-maxOffset, maxOffset)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    when (dragAxis) {
                        0 -> {
                            v.performClick()
                            setSettingsDrawerOpen(!settingsDrawerOpen, animate = true)
                        }
                        1 -> {
                            val shouldOpen = settingsDrawer.translationX < settingsPanelWidth * 0.65f
                            setSettingsDrawerOpen(shouldOpen, animate = true)
                        }
                        2 -> {
                            val fraction = drawerTranslationYToFraction(
                                settingsDrawer.translationY,
                                rootFrame.height,
                                settingsDrawer.height,
                                marginPx
                            )
                            AudioSettings(this).settingsDrawerYFraction = fraction
                            if (settingsDrawerOpen) {
                                drawerHandler.postDelayed(autoCollapseRunnable, DRAWER_AUTO_COLLAPSE_MS)
                            }
                        }
                    }
                    dragAxis = 0
                    true
                }
                else -> false
            }
        }
    }

    private fun setSettingsDrawerOpen(open: Boolean, animate: Boolean) {
        drawerHandler.removeCallbacks(autoCollapseRunnable)
        settingsDrawerOpen = open
        val targetX = if (open) 0f else settingsPanelWidth
        val targetRot = if (open) 180f else 0f
        val animationsEnabled = try {
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        } catch (_: Throwable) {
            true
        }
        settingsDrawer.animate().cancel()
        settingsHandleIcon.animate().cancel()
        if (animate && animationsEnabled) {
            settingsDrawer.animate()
                .translationX(targetX)
                .setDuration(if (open) 180L else 150L)
                .setInterpolator(DecelerateInterpolator())
                .start()
            settingsHandleIcon.animate()
                .rotation(targetRot)
                .setDuration(160L)
                .start()
        } else {
            settingsDrawer.translationX = targetX
            settingsHandleIcon.rotation = targetRot
        }
        if (open) {
            drawerHandler.postDelayed(autoCollapseRunnable, DRAWER_AUTO_COLLAPSE_MS)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveMode() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }
}
