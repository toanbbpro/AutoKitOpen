package com.toanbb.autokitopen.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.toanbb.autokitopen.R
import com.toanbb.autokitopen.audio.AudioSettings
import com.toanbb.autokitopen.audio.Resampler
import com.toanbb.autokitopen.log.FileLogger
import com.toanbb.autokitopen.service.AutoKitService
import com.toanbb.autokitopen.update.UpdateManager
import java.io.ByteArrayOutputStream
import java.util.Locale

class SettingsActivity : Activity() {
    private lateinit var settings: AudioSettings
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var spMicSource: Spinner
    private lateinit var spCallStream: Spinner
    private lateinit var spAudioMode: Spinner
    private lateinit var spMicType: Spinner
    private lateinit var spWifiBand: Spinner
    private lateinit var spFrameMs: Spinner
    private lateinit var spResolution: Spinner
    private lateinit var spDpi: Spinner
    private lateinit var spVideoFit: Spinner
    private lateinit var spVideoDecoder: Spinner
    private lateinit var spNightMode: Spinner
    private lateinit var spFps: Spinner
    private lateinit var tvMediaDelay: TextView
    private lateinit var sbMediaDelay: SeekBar
    private lateinit var tvMediaVol: TextView
    private lateinit var sbMediaVol: SeekBar
    private lateinit var tvVoiceVol: TextView
    private lateinit var sbVoiceVol: SeekBar
    private lateinit var cbPerfOverlay: CheckBox
    private lateinit var cbRaiseOnCall: CheckBox
    private lateinit var spWallpaper: Spinner
    private lateinit var spAutoConnect: Spinner
    private lateinit var spPreferredDevice: Spinner
    private val deviceChoices = mutableListOf<Pair<String, String>>() // mac to displayName
    private lateinit var cbAecNs: CheckBox
    private lateinit var cbKeepWarm: CheckBox
    private lateinit var cbAutoFallback: CheckBox
    private lateinit var sbGain: SeekBar
    private lateinit var tvGain: TextView
    private lateinit var sbDebounce: SeekBar
    private lateinit var tvDebounce: TextView
    private lateinit var vuMeter: ProgressBar
    private lateinit var tvVuDb: TextView
    private lateinit var tvLogPath: TextView
    private lateinit var cbAutoUpdate: CheckBox
    private lateinit var tvUpdateStatus: TextView
    private lateinit var btnCheckUpdate: Button
    private lateinit var btnLoopback: Button
    private lateinit var btnApply: Button
    private lateinit var btnClose: Button
    private lateinit var btnExit: Button

    private var service: AutoKitService? = null
    private var bound = false
    @Volatile
    private var loopbackRunning = false
    @Volatile
    private var loopbackLevel = 0
    @Volatile
    private var loopbackDb = -96.0f

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? AutoKitService.LocalBinder)?.getService()
            bound = true
            updateLoopbackEnabled()
            refreshPreferredDeviceSpinner()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            updateLoopbackEnabled()
        }
    }

    private val vuRunnable = object : Runnable {
        override fun run() {
            val svc = service
            if (loopbackRunning) {
                vuMeter.progress = loopbackLevel
                tvVuDb.text = getString(R.string.mic_loopback_level, loopbackDb)
            } else if (svc != null && svc.isMicCaptureActive()) {
                vuMeter.progress = svc.getMicLevelPercent()
                tvVuDb.text = getString(R.string.mic_session_level, svc.getMicLevelDb())
            } else {
                vuMeter.progress = 0
                tvVuDb.text = getString(R.string.mic_waiting)
            }
            updateLoopbackEnabled()
            handler.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        settings = AudioSettings(this)

        spMicSource = findViewById(R.id.spMicSource)
        spCallStream = findViewById(R.id.spCallStream)
        spAudioMode = findViewById(R.id.spAudioMode)
        spMicType = findViewById(R.id.spMicType)
        spWifiBand = findViewById(R.id.spWifiBand)
        spFrameMs = findViewById(R.id.spFrameMs)
        spResolution = findViewById(R.id.spResolution)
        spDpi = findViewById(R.id.spDpi)
        spVideoFit = findViewById(R.id.spVideoFit)
        spVideoDecoder = findViewById(R.id.spVideoDecoder)
        spNightMode = findViewById(R.id.spNightMode)
        spFps = findViewById(R.id.spFps)
        tvMediaDelay = findViewById(R.id.tvMediaDelay)
        sbMediaDelay = findViewById(R.id.sbMediaDelay)
        tvMediaVol = findViewById(R.id.tvMediaVol)
        sbMediaVol = findViewById(R.id.sbMediaVol)
        tvVoiceVol = findViewById(R.id.tvVoiceVol)
        sbVoiceVol = findViewById(R.id.sbVoiceVol)
        cbPerfOverlay = findViewById(R.id.cbPerfOverlay)
        cbRaiseOnCall = findViewById(R.id.cbRaiseOnCall)
        spWallpaper = findViewById(R.id.spWallpaper)
        spAutoConnect = findViewById(R.id.spAutoConnect)
        spPreferredDevice = findViewById(R.id.spPreferredDevice)
        cbAecNs = findViewById(R.id.cbAecNs)
        cbKeepWarm = findViewById(R.id.cbKeepWarm)
        cbAutoFallback = findViewById(R.id.cbAutoFallback)
        sbGain = findViewById(R.id.sbGain)
        tvGain = findViewById(R.id.tvGain)
        sbDebounce = findViewById(R.id.sbDebounce)
        tvDebounce = findViewById(R.id.tvDebounce)
        vuMeter = findViewById(R.id.vuMeter)
        tvVuDb = findViewById(R.id.tvVuDb)
        tvLogPath = findViewById(R.id.tvLogPath)
        cbAutoUpdate = findViewById(R.id.cbAutoUpdate)
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        btnLoopback = findViewById(R.id.btnLoopback)
        btnApply = findViewById(R.id.btnApply)
        btnClose = findViewById(R.id.btnClose)
        btnExit = findViewById(R.id.btnExit)

        setupSpinners()
        loadValues()

        sbGain.max = 50 // 1.0 .. 6.0 step 0.1
        sbGain.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val g = 1.0f + progress / 10.0f
                tvGain.text = getString(R.string.label_mic_gain, g)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sbDebounce.max = 50 // 0 .. 5000 ms step 100ms
        sbDebounce.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = progress * 100
                tvDebounce.text = getString(R.string.label_stop_debounce, ms)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sbMediaDelay.max = 9 // 100 .. 1000 ms step 100ms
        sbMediaDelay.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvMediaDelay.text = getString(R.string.label_media_delay, (progress + 1) * 100)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sbMediaVol.max = 20 // 0 .. 100% step 5%
        sbMediaVol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvMediaVol.text = getString(R.string.label_media_volume, progress * 5)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        sbVoiceVol.max = 20 // 0 .. 100% step 5%
        sbVoiceVol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvVoiceVol.text = getString(R.string.label_voice_volume, progress * 5)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        tvLogPath.text = getString(R.string.label_log_file, FileLogger.currentLogPath() ?: getString(R.string.log_not_initialized))
        refreshUpdateStatus()

        btnCheckUpdate.setOnClickListener {
            btnCheckUpdate.isEnabled = false
            tvUpdateStatus.text = getString(R.string.update_checking)
            UpdateManager.checkAsync(this, force = true) { result ->
                runOnUiThread {
                    btnCheckUpdate.isEnabled = true
                    when (result) {
                        is UpdateManager.Result.UpToDate -> {
                            tvUpdateStatus.text = getString(R.string.update_up_to_date, result.localVersion)
                        }
                        is UpdateManager.Result.Downloaded -> {
                            tvUpdateStatus.text = getString(R.string.update_downloaded, result.version)
                            AlertDialog.Builder(this)
                                .setTitle(R.string.update_dialog_title)
                                .setMessage(getString(R.string.update_dialog_msg_downloaded, result.version))
                                .setPositiveButton(R.string.btn_install) { _, _ ->
                                    launchSafeUpdateInstall(result.file)
                                }
                                .setNegativeButton(R.string.btn_later, null)
                                .show()
                        }
                        is UpdateManager.Result.Skipped -> {
                            tvUpdateStatus.text = getString(R.string.update_skipped, result.reason)
                        }
                        is UpdateManager.Result.Error -> {
                            tvUpdateStatus.text = getString(R.string.update_error, result.message)
                        }
                    }
                }
            }
        }

        btnLoopback.setOnClickListener { runLoopbackTest() }
        btnApply.setOnClickListener {
            saveValues()
            service?.applyAudioSettings()
            Toast.makeText(this, R.string.toast_settings_applied, Toast.LENGTH_SHORT).show()
        }
        btnClose.setOnClickListener { finish() }
        btnExit.setOnClickListener {
            stopService(Intent(this, AutoKitService::class.java))
            finishAffinity()
        }

        bindService(Intent(this, AutoKitService::class.java), connection, Context.BIND_AUTO_CREATE)
        handler.post(vuRunnable)
    }

    override fun onResume() {
        super.onResume()
        tvLogPath.text = getString(R.string.label_log_file, FileLogger.currentLogPath() ?: getString(R.string.log_not_initialized))
        refreshUpdateStatus()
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
            handler.postDelayed({ finishAndOpenInstaller() }, 250L)
        }
    }

    private fun refreshUpdateStatus() {
        val local = UpdateManager.localVersionName(this)
        val pending = UpdateManager.pendingUpdate(this)
        tvUpdateStatus.text = if (pending != null) {
            getString(R.string.update_current_pending, local, pending.first)
        } else {
            getString(R.string.update_current, local)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(vuRunnable)
        loopbackRunning = false
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    private fun setupSpinners() {
        fun bind(sp: Spinner, items: Array<String>) {
            val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, items)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            sp.adapter = adapter
        }
        bind(
            spMicSource,
            arrayOf(
                getString(R.string.mic_source_mic),
                getString(R.string.mic_source_voice_comm),
                getString(R.string.mic_source_voice_rec),
                getString(R.string.mic_source_camcorder),
                getString(R.string.mic_source_default)
            )
        )
        bind(spCallStream, arrayOf(getString(R.string.stream_music_rec), getString(R.string.stream_voice_call)))
        bind(spAudioMode, arrayOf(getString(R.string.mode_normal_rec), getString(R.string.mode_in_comm)))
        bind(spMicType, arrayOf(getString(R.string.mic_type_car), getString(R.string.mic_type_box)))
        bind(spWifiBand, arrayOf(getString(R.string.wifi_5g), getString(R.string.wifi_24g)))
        bind(spFrameMs, arrayOf(getString(R.string.frame_20ms), getString(R.string.frame_40ms)))
        bind(spResolution, arrayOf(getString(R.string.res_auto), "800x480", "1024x600", "1280x720", "1600x900", "1920x1080"))
        bind(
            spDpi,
            AudioSettings.DPI_OPTIONS.map { d ->
                if (d == 160) getString(R.string.dpi_default, d) else d.toString()
            }.toTypedArray()
        )
        bind(spVideoFit, arrayOf(getString(R.string.video_fit_stretch), getString(R.string.video_fit_aspect)))
        bind(spVideoDecoder, arrayOf(getString(R.string.decoder_hardware), getString(R.string.decoder_software)))
        bind(spNightMode, arrayOf(getString(R.string.night_off), getString(R.string.night_on), getString(R.string.night_system)))
        bind(spFps, arrayOf("30 fps", "60 fps"))
        bind(
            spWallpaper,
            arrayOf(
                getString(R.string.wallpaper_black),
                getString(R.string.wallpaper_cyber_grid),
                getString(R.string.wallpaper_circuit_hud),
                getString(R.string.wallpaper_carbon_tech),
                getString(R.string.wallpaper_aurora_dark)
            )
        )
        bind(
            spAutoConnect,
            arrayOf(
                getString(R.string.auto_connect_last),
                getString(R.string.auto_connect_pinned),
                getString(R.string.auto_connect_off)
            )
        )
        spAutoConnect.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                spPreferredDevice.isEnabled = (position == AudioSettings.AUTO_CONNECT_PINNED)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        refreshPreferredDeviceSpinner()
    }

    private fun refreshPreferredDeviceSpinner() {
        val currentSelectionMac = deviceChoices
            .getOrNull(spPreferredDevice.selectedItemPosition)?.first
            ?.ifBlank { settings.preferredDeviceMac }
            ?: settings.preferredDeviceMac

        val seen = LinkedHashMap<String, String>()
        service?.getPairedDevices()?.forEach { dev ->
            if (dev.mac.isNotBlank()) {
                seen[dev.mac.uppercase(Locale.US)] = "${dev.name} (${dev.mac})"
            }
        }
        val prefMac = settings.preferredDeviceMac
        if (prefMac.isNotBlank() && !seen.containsKey(prefMac.uppercase(Locale.US))) {
            val label = settings.preferredDeviceName.ifBlank { prefMac }
            seen[prefMac.uppercase(Locale.US)] = "$label ($prefMac)"
        }
        val lastMac = settings.lastConnectedMac
        if (lastMac.isNotBlank() && !seen.containsKey(lastMac.uppercase(Locale.US))) {
            val label = settings.lastConnectedName.ifBlank { lastMac }
            seen[lastMac.uppercase(Locale.US)] = "$label ($lastMac)"
        }

        deviceChoices.clear()
        deviceChoices.add("" to getString(R.string.preferred_device_none))
        for ((mac, label) in seen) {
            deviceChoices.add(mac to label)
        }

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            deviceChoices.map { it.second }.toTypedArray()
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spPreferredDevice.adapter = adapter

        val selIdx = if (currentSelectionMac.isNotBlank()) {
            deviceChoices.indexOfFirst { it.first.equals(currentSelectionMac, ignoreCase = true) }.coerceAtLeast(0)
        } else {
            0
        }
        spPreferredDevice.setSelection(selIdx)
        spPreferredDevice.isEnabled = (spAutoConnect.selectedItemPosition == AudioSettings.AUTO_CONNECT_PINNED)
    }

    private fun loadValues() {
        val srcIdx = AudioSettings.MIC_SOURCES.indexOf(settings.micSource).coerceAtLeast(0)
        spMicSource.setSelection(srcIdx)
        spCallStream.setSelection(settings.callStream)
        spAudioMode.setSelection(settings.audioMode)
        spMicType.setSelection(settings.micType)
        spWifiBand.setSelection(settings.wifiBand)
        spFrameMs.setSelection(if (settings.micFrameMs == 40) 1 else 0)
        spResolution.setSelection(settings.resolution.coerceIn(0, 5))
        spDpi.setSelection(AudioSettings.DPI_OPTIONS.indexOf(settings.dpi).coerceAtLeast(1))
        spVideoFit.setSelection(settings.videoFit.coerceIn(0, 1))
        spVideoDecoder.setSelection(settings.videoDecoder.coerceIn(0, 1))
        spNightMode.setSelection(settings.nightMode.coerceIn(0, 2))
        spFps.setSelection(if (settings.fps == 60) 1 else 0)
        val delayProg = ((settings.mediaDelayMs / 100) - 1).coerceIn(0, 9)
        sbMediaDelay.progress = delayProg
        tvMediaDelay.text = getString(R.string.label_media_delay, settings.mediaDelayMs)
        sbMediaVol.progress = (settings.mediaVolume / 5).coerceIn(0, 20)
        tvMediaVol.text = getString(R.string.label_media_volume, settings.mediaVolume)
        sbVoiceVol.progress = (settings.voiceVolume / 5).coerceIn(0, 20)
        tvVoiceVol.text = getString(R.string.label_voice_volume, settings.voiceVolume)
        cbAecNs.isChecked = settings.aecNs
        cbKeepWarm.isChecked = settings.keepMicWarm
        cbAutoFallback.isChecked = settings.autoFallbackSource
        cbPerfOverlay.isChecked = settings.showPerfOverlay
        cbRaiseOnCall.isChecked = settings.raiseOnCall
        spWallpaper.setSelection(settings.wallpaper.coerceIn(AudioSettings.WALLPAPER_BLACK, AudioSettings.WALLPAPER_AURORA_DARK))
        spAutoConnect.setSelection(settings.autoConnectMode.coerceIn(AudioSettings.AUTO_CONNECT_LAST, AudioSettings.AUTO_CONNECT_OFF))
        refreshPreferredDeviceSpinner()
        cbAutoUpdate.isChecked = UpdateManager.isAutoUpdateEnabled(this)

        val gainProg = ((settings.micGain - 1.0f) * 10.0f).toInt().coerceIn(0, 50)
        sbGain.progress = gainProg
        tvGain.text = getString(R.string.label_mic_gain, settings.micGain)

        val debProg = (settings.stopDebounceMs / 100).coerceIn(0, 50)
        sbDebounce.progress = debProg
        tvDebounce.text = getString(R.string.label_stop_debounce, settings.stopDebounceMs)
    }

    private fun saveValues() {
        settings.micSource = AudioSettings.MIC_SOURCES[spMicSource.selectedItemPosition]
        settings.callStream = spCallStream.selectedItemPosition
        settings.audioMode = spAudioMode.selectedItemPosition
        settings.micType = spMicType.selectedItemPosition
        settings.wifiBand = spWifiBand.selectedItemPosition
        settings.micFrameMs = if (spFrameMs.selectedItemPosition == 1) 40 else 20
        settings.resolution = spResolution.selectedItemPosition
        settings.dpi = AudioSettings.DPI_OPTIONS[spDpi.selectedItemPosition]
        settings.videoFit = spVideoFit.selectedItemPosition
        settings.videoDecoder = spVideoDecoder.selectedItemPosition
        settings.nightMode = spNightMode.selectedItemPosition
        settings.fps = if (spFps.selectedItemPosition == 1) 60 else 30
        settings.mediaDelayMs = (sbMediaDelay.progress + 1) * 100
        settings.mediaVolume = sbMediaVol.progress * 5
        settings.voiceVolume = sbVoiceVol.progress * 5
        settings.aecNs = cbAecNs.isChecked
        settings.keepMicWarm = cbKeepWarm.isChecked
        settings.autoFallbackSource = cbAutoFallback.isChecked
        settings.showPerfOverlay = cbPerfOverlay.isChecked
        settings.raiseOnCall = cbRaiseOnCall.isChecked
        settings.wallpaper = spWallpaper.selectedItemPosition
        settings.autoConnectMode = spAutoConnect.selectedItemPosition
        val chosen = deviceChoices.getOrNull(spPreferredDevice.selectedItemPosition)
        if (chosen != null && chosen.first.isNotBlank()) {
            settings.preferredDeviceMac = chosen.first
            val cleanName = chosen.second.substringBeforeLast(" (").trim()
            settings.preferredDeviceName = cleanName
        } else if (settings.autoConnectMode != AudioSettings.AUTO_CONNECT_PINNED) {
            // Keep existing preferred MAC unless user explicitly cleared it while in pinned mode
        } else {
            settings.preferredDeviceMac = ""
            settings.preferredDeviceName = ""
        }
        UpdateManager.setAutoUpdateEnabled(this, cbAutoUpdate.isChecked)
        settings.micGain = 1.0f + sbGain.progress / 10.0f
        settings.stopDebounceMs = sbDebounce.progress * 100
    }

    private fun updateLoopbackEnabled() {
        val micBusy = service?.isMicCaptureActive() == true
        btnLoopback.isEnabled = !micBusy && !loopbackRunning
        btnLoopback.text = when {
            loopbackRunning -> getString(R.string.btn_loopback_running)
            micBusy -> getString(R.string.btn_loopback_busy)
            else -> getString(R.string.btn_loopback)
        }
    }

    @SuppressLint("MissingPermission")
    private fun runLoopbackTest() {
        if (loopbackRunning || service?.isMicCaptureActive() == true) return
        saveValues()
        loopbackRunning = true
        updateLoopbackEnabled()

        val source = settings.micSource
        val gain = settings.micGain
        val useAecNs = settings.aecNs

        Thread({
            var rec: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var track: AudioTrack? = null
            try {
                val rate = 16000
                val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    .coerceAtLeast(3200)
                rec = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    runOnUiThread {
                        Toast.makeText(this, getString(R.string.toast_mic_open_failed, AudioSettings.micSourceName(source)), Toast.LENGTH_LONG).show()
                    }
                    FileLogger.w("Loopback", "AudioRecord init failed src=${AudioSettings.micSourceName(source)}")
                    return@Thread
                }
                if (useAecNs) {
                    if (AcousticEchoCanceler.isAvailable()) {
                        aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                    }
                }
                rec.startRecording()
                FileLogger.i("Loopback", "Recording 3s src=${AudioSettings.micSourceName(source)} gain=$gain")

                val baos = ByteArrayOutputStream()
                val buf = ShortArray(320)
                val dcBlocker = Resampler.DcBlocker()
                val endAt = System.currentTimeMillis() + 3000L
                while (loopbackRunning && System.currentTimeMillis() < endAt) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) {
                        dcBlocker.process(buf, n)
                        Resampler.applyGain(buf, gain, n)
                        val db = Resampler.rmsDbfs(buf, n)
                        loopbackDb = db
                        loopbackLevel = (((db + 60.0f) / 60.0f) * 100.0f).toInt().coerceIn(0, 100)
                        baos.write(Resampler.shortsToLittleEndianBytes(buf, 0, n))
                    }
                }
                rec.stop()

                val pcm = baos.toByteArray()
                if (pcm.isNotEmpty() && loopbackRunning) {
                    val outMin = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                        .coerceAtLeast(3200)
                    @Suppress("DEPRECATION")
                    track = AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        rate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(outMin * 2, pcm.size.coerceAtMost(64000)),
                        AudioTrack.MODE_STREAM
                    )
                    track.play()
                    var off = 0
                    while (off < pcm.size && loopbackRunning) {
                        val chunk = minOf(3200, pcm.size - off)
                        track.write(pcm, off, chunk)
                        off += chunk
                    }
                    Thread.sleep(250L)
                }
            } catch (t: Throwable) {
                FileLogger.e("Loopback", "Error", t)
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.toast_mic_test_error, t.message ?: ""), Toast.LENGTH_LONG).show()
                }
            } finally {
                try { aec?.release() } catch (_: Throwable) {}
                try { ns?.release() } catch (_: Throwable) {}
                try { rec?.stop() } catch (_: Throwable) {}
                try { rec?.release() } catch (_: Throwable) {}
                try { track?.stop() } catch (_: Throwable) {}
                try { track?.release() } catch (_: Throwable) {}
                loopbackRunning = false
                loopbackLevel = 0
                runOnUiThread { updateLoopbackEnabled() }
            }
        }, "MicLoopback").start()
    }
}
