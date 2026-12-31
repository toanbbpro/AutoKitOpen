package com.toanbb.autokitopen.audio

import android.content.Context
import android.content.res.Configuration
import android.media.AudioManager
import android.media.MediaRecorder

internal fun resolveNightMode(mode: Int, systemNight: Boolean): Boolean = when (mode) {
    AudioSettings.NIGHT_ON -> true
    AudioSettings.NIGHT_SYSTEM -> systemNight
    else -> false
}

internal fun maxDrawerOffsetY(rootHeight: Int, drawerHeight: Int, marginPx: Float): Float =
    ((rootHeight - drawerHeight) / 2f - marginPx).coerceAtLeast(0f)

internal fun drawerFractionToTranslationY(
    fraction: Float,
    rootHeight: Int,
    drawerHeight: Int,
    marginPx: Float
): Float {
    val maxOffset = maxDrawerOffsetY(rootHeight, drawerHeight, marginPx)
    return (fraction.coerceIn(0f, 1f) - 0.5f) * 2f * maxOffset
}

internal fun drawerTranslationYToFraction(
    translationY: Float,
    rootHeight: Int,
    drawerHeight: Int,
    marginPx: Float
): Float {
    val maxOffset = maxDrawerOffsetY(rootHeight, drawerHeight, marginPx)
    if (maxOffset <= 0f) return 0.5f
    return (0.5f + translationY.coerceIn(-maxOffset, maxOffset) / (2f * maxOffset)).coerceIn(0f, 1f)
}

internal sealed class InitialWirelessAction {
    object WifiConnect : InitialWirelessAction()
    object WifiPair : InitialWirelessAction()
    object WaitForPairedList : InitialWirelessAction()
    data class ConnectMac(val mac: String) : InitialWirelessAction()
}

internal fun resolveInitialWirelessAction(
    mode: Int,
    preferredMac: String,
    pairedMacs: List<String>,
    pairedListReceived: Boolean
): InitialWirelessAction = when (mode) {
    AudioSettings.AUTO_CONNECT_OFF -> InitialWirelessAction.WifiPair
    AudioSettings.AUTO_CONNECT_PINNED -> {
        val pref = preferredMac.trim()
        if (pref.isEmpty()) {
            InitialWirelessAction.WifiConnect
        } else if (!pairedListReceived) {
            InitialWirelessAction.WaitForPairedList
        } else {
            val matched = pairedMacs.firstOrNull { it.equals(pref, ignoreCase = true) }
            if (matched != null) InitialWirelessAction.ConnectMac(matched)
            else InitialWirelessAction.WifiPair
        }
    }
    else -> InitialWirelessAction.WifiConnect
}

class AudioSettings(context: Context) {
    companion object {
        private const val PREFS_NAME = "autokit_open_settings"

        const val STREAM_MUSIC = 0
        const val STREAM_VOICE_CALL = 1

        const val MODE_NORMAL = 0
        const val MODE_IN_COMMUNICATION = 1

        const val MIC_CAR = 0
        const val MIC_BOX = 1

        const val WIFI_5G = 0
        const val WIFI_24G = 1

        const val RES_AUTO = 0
        const val RES_800X480 = 1
        const val RES_1024X600 = 2
        const val RES_1280X720 = 3
        const val RES_1600X900 = 4
        const val RES_1920X1080 = 5

        val DPI_OPTIONS = intArrayOf(120, 160, 190, 220, 240)

        const val VIDEO_FIT_STRETCH = 0
        const val VIDEO_FIT_ASPECT = 1

        const val DECODER_HARDWARE = 0
        const val DECODER_SOFTWARE = 1

        const val NIGHT_OFF = 0
        const val NIGHT_ON = 1
        const val NIGHT_SYSTEM = 2

        const val WALLPAPER_BLACK = 0
        const val WALLPAPER_CYBER_GRID = 1
        const val WALLPAPER_CIRCUIT_HUD = 2
        const val WALLPAPER_CARBON_TECH = 3
        const val WALLPAPER_AURORA_DARK = 4

        const val AUTO_CONNECT_LAST = 0
        const val AUTO_CONNECT_PINNED = 1
        const val AUTO_CONNECT_OFF = 2

        val MIC_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.MIC,                 // 1 (default)
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, // 7
            MediaRecorder.AudioSource.VOICE_RECOGNITION,   // 6
            MediaRecorder.AudioSource.CAMCORDER,           // 5
            MediaRecorder.AudioSource.DEFAULT              // 0
        )

        val MIC_SOURCE_LABELS = arrayOf(
            "MIC (1) - Mặc định",
            "VOICE_COMMUNICATION (7)",
            "VOICE_RECOGNITION (6)",
            "CAMCORDER (5)",
            "DEFAULT (0)"
        )

        fun micSourceName(src: Int): String = when (src) {
            MediaRecorder.AudioSource.MIC -> "MIC(1)"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION(7)"
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION(6)"
            MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER(5)"
            MediaRecorder.AudioSource.DEFAULT -> "DEFAULT(0)"
            else -> "SOURCE($src)"
        }
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var micSource: Int
        get() = prefs.getInt("micSource", MediaRecorder.AudioSource.MIC)
        set(v) = prefs.edit().putInt("micSource", v).apply()

    var callStream: Int
        get() = prefs.getInt("callStream", STREAM_MUSIC)
        set(v) = prefs.edit().putInt("callStream", v).apply()

    var audioMode: Int
        get() = prefs.getInt("audioMode", MODE_NORMAL)
        set(v) = prefs.edit().putInt("audioMode", v).apply()

    var aecNs: Boolean
        get() = prefs.getBoolean("aecNs", false)
        set(v) = prefs.edit().putBoolean("aecNs", v).apply()

    var micGain: Float
        get() = prefs.getFloat("micGain", 1.5f).coerceIn(1.0f, 6.0f)
        set(v) = prefs.edit().putFloat("micGain", v.coerceIn(1.0f, 6.0f)).apply()

    var keepMicWarm: Boolean
        get() = prefs.getBoolean("keepMicWarm", true)
        set(v) = prefs.edit().putBoolean("keepMicWarm", v).apply()

    var autoFallbackSource: Boolean
        get() = prefs.getBoolean("autoFallbackSource", true)
        set(v) = prefs.edit().putBoolean("autoFallbackSource", v).apply()

    var micFrameMs: Int
        get() = if (prefs.getInt("micFrameMs", 20) == 40) 40 else 20
        set(v) = prefs.edit().putInt("micFrameMs", if (v == 40) 40 else 20).apply()

    var stopDebounceMs: Int
        get() = prefs.getInt("stopDebounceMs", 1500).coerceIn(0, 10000)
        set(v) = prefs.edit().putInt("stopDebounceMs", v.coerceIn(0, 10000)).apply()

    var micType: Int
        get() = prefs.getInt("micType", MIC_CAR)
        set(v) = prefs.edit().putInt("micType", v).apply()

    var wifiBand: Int
        get() = prefs.getInt("wifiBand", WIFI_5G)
        set(v) = prefs.edit().putInt("wifiBand", v).apply()

    var resolution: Int
        get() = prefs.getInt("resolution", RES_AUTO)
        set(v) = prefs.edit().putInt("resolution", v).apply()

    var fps: Int
        get() = if (prefs.getInt("fps", 30) == 60) 60 else 30
        set(v) = prefs.edit().putInt("fps", if (v == 60) 60 else 30).apply()

    var mediaDelayMs: Int
        get() = prefs.getInt("mediaDelayMs", 300).coerceIn(100, 1000)
        set(v) = prefs.edit().putInt("mediaDelayMs", v.coerceIn(100, 1000)).apply()

    var mediaVolume: Int
        get() = prefs.getInt("mediaVolume", 100).coerceIn(0, 100)
        set(v) = prefs.edit().putInt("mediaVolume", v.coerceIn(0, 100)).apply()

    var voiceVolume: Int
        get() = prefs.getInt("voiceVolume", 100).coerceIn(0, 100)
        set(v) = prefs.edit().putInt("voiceVolume", v.coerceIn(0, 100)).apply()

    var showPerfOverlay: Boolean
        get() = prefs.getBoolean("showPerfOverlay", false)
        set(v) = prefs.edit().putBoolean("showPerfOverlay", v).apply()

    var raiseOnCall: Boolean
        get() = prefs.getBoolean("raiseOnCall", false)
        set(v) = prefs.edit().putBoolean("raiseOnCall", v).apply()

    var dpi: Int
        get() = prefs.getInt("dpi", 160)
        set(v) = prefs.edit().putInt("dpi", v).apply()

    var videoFit: Int
        get() = prefs.getInt("videoFit", VIDEO_FIT_STRETCH)
        set(v) = prefs.edit().putInt("videoFit", v).apply()

    var videoDecoder: Int
        get() = prefs.getInt("videoDecoder", DECODER_HARDWARE).coerceIn(DECODER_HARDWARE, DECODER_SOFTWARE)
        set(v) = prefs.edit().putInt("videoDecoder", v.coerceIn(DECODER_HARDWARE, DECODER_SOFTWARE)).apply()

    var nightMode: Int
        get() = prefs.getInt("nightMode", NIGHT_OFF)
        set(v) = prefs.edit().putInt("nightMode", v).apply()

    var wallpaper: Int
        get() = prefs.getInt("wallpaper", WALLPAPER_CYBER_GRID).coerceIn(WALLPAPER_BLACK, WALLPAPER_AURORA_DARK)
        set(v) = prefs.edit().putInt("wallpaper", v.coerceIn(WALLPAPER_BLACK, WALLPAPER_AURORA_DARK)).apply()

    var autoConnectMode: Int
        get() = prefs.getInt("autoConnectMode", AUTO_CONNECT_LAST).coerceIn(AUTO_CONNECT_LAST, AUTO_CONNECT_OFF)
        set(v) = prefs.edit().putInt("autoConnectMode", v.coerceIn(AUTO_CONNECT_LAST, AUTO_CONNECT_OFF)).apply()

    var preferredDeviceMac: String
        get() = prefs.getString("preferredDeviceMac", "") ?: ""
        set(v) = prefs.edit().putString("preferredDeviceMac", v.trim()).apply()

    var preferredDeviceName: String
        get() = prefs.getString("preferredDeviceName", "") ?: ""
        set(v) = prefs.edit().putString("preferredDeviceName", v.trim()).apply()

    var lastConnectedMac: String
        get() = prefs.getString("lastConnectedMac", "") ?: ""
        set(v) = prefs.edit().putString("lastConnectedMac", v.trim()).apply()

    var lastConnectedName: String
        get() = prefs.getString("lastConnectedName", "") ?: ""
        set(v) = prefs.edit().putString("lastConnectedName", v.trim()).apply()

    var settingsDrawerYFraction: Float
        get() = prefs.getFloat("settingsDrawerYFraction", 0.5f).coerceIn(0f, 1f)
        set(v) = prefs.edit().putFloat("settingsDrawerYFraction", v.coerceIn(0f, 1f)).apply()

    fun isNightActive(): Boolean {
        val sysNight = (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return resolveNightMode(nightMode, sysNight)
    }

    fun resolveAndroidCallStream(): Int =
        if (callStream == STREAM_VOICE_CALL) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC

    fun resolveSize(viewWidth: Int, viewHeight: Int): Pair<Int, Int> = when (resolution) {
        RES_800X480 -> 800 to 480
        RES_1024X600 -> 1024 to 600
        RES_1280X720 -> 1280 to 720
        RES_1600X900 -> 1600 to 900
        RES_1920X1080 -> 1920 to 1080
        else -> {
            val w = if (viewWidth > 0) viewWidth else 800
            val h = if (viewHeight > 0) viewHeight else 480
            // Keep even dimensions for H.264 encoders
            (w and 1.inv()) to (h and 1.inv())
        }
    }

    fun summary(): String =
        "micSource=${micSourceName(micSource)}, " +
            "callStream=${if (callStream == STREAM_VOICE_CALL) "VOICE_CALL" else "MUSIC"}, " +
            "audioMode=${if (audioMode == MODE_IN_COMMUNICATION) "IN_COMM" else "NORMAL"}, " +
            "aecNs=$aecNs, gain=${String.format(java.util.Locale.US, "%.2f", micGain)}, " +
            "keepWarm=$keepMicWarm, autoFallback=$autoFallbackSource, " +
            "frameMs=$micFrameMs, debounceMs=$stopDebounceMs, " +
            "micType=${if (micType == MIC_BOX) "box" else "car"}, " +
            "wifi=${if (wifiBand == WIFI_24G) "2.4G" else "5G"}, " +
            "res=$resolution, dpi=$dpi, fit=$videoFit, dec=$videoDecoder, night=$nightMode, fps=$fps, delay=$mediaDelayMs, vol=$mediaVolume/$voiceVolume, perf=$showPerfOverlay, raiseCall=$raiseOnCall, wp=$wallpaper, autoConn=$autoConnectMode"
}
