<p align="center">
  <img src="app/src/main/res/drawable-nodpi/app_logo.png" alt="AutoKit Open" width="96" />
</p>

# AutoKit Open

**English** | [Tiếng Việt](README.vi.md)

An open-source replacement for the closed/Jiagu-packed Carlinkit AutoKit app for **Carlinkit USB dongles (CPC200-CCPA / AutoKit)** on **Android 6.0+ (API 21+)** car head units — built to fix unstable calls and intermittent microphone issues on **Android Auto** and **Apple CarPlay**.

- **Package**: `com.toanbb.autokitopen`
- **Architecture**: Pure Kotlin/JVM (no native `.so` libraries, no AndroidX) — universal APK for `armeabi-v7a`, `arm64-v8a`, and `x86`.
- **Protocol**: Clean-room implementation of the Carlinkit CPC200-CCPA USB protocol, referencing [node-carplay](https://github.com/rhysmorgan134/node-carplay).
- **Localization**: English (default) & Vietnamese (`values-vi`).

## Features
- **Android 6.0–safe USB I/O**: Auto-detects Carlinkit dongles (`VID 0x1314`, `PID 0x1520` / `0x1521`), chunks `bulkTransfer` to 16 KB (API < 28 limit), separates read (`THREAD_PRIORITY_URGENT_AUDIO`) and write threads, and forces audio over USB (`CMD_AUDIO_TRANSFER_OFF`).
- **Stable Call & Microphone Engine**:
  - `MicGate` with configurable stop debounce (`1500 ms` default) to prevent cutting off speech.
  - `MicCapture` with `keepMicWarm`, automatic `16k -> 48k -> 44.1k` sample rate fallback + resampling, automatic unmute, `MIC SILENT` detection, and automatic `AudioSource` fallback.
  - `AudioPlayer` keeps `AudioTrack` alive throughout the session (no missing first seconds of calls), defaults to `STREAM_MUSIC` and `AudioManager.MODE_NORMAL` to avoid car MCU conflicts.
- **Fast Resume on Android 6.0**: Safely releases `MediaCodec` when backgrounded and caches SPS/PPS + latest IDR keyframe for quick video recovery without OMX `setOutputSurface` crashes.
- **Paired Device Picker**: Lists previously paired phones from the dongle (`0x12`), tap to switch/connect (`0x11`) or forget (`0x22`).
- **In-App Audio & Mic Diagnostics (`⚙` bottom-right)**: Live 10 Hz VU meter, 3-second mic loopback test, live tuning of `AudioSource`, `Call Stream`, `AudioMode`, `Mic Gain`, `AEC/NS`, and log file path display.
- **Display, Audio & Controls (v2.0.0)**: Configurable DPI (`120–240`, lower shows more content), Video Fit mode (stretch or keep aspect ratio), Night mode (off / on / follow system), FPS (`30`/`60`) & media sync delay, audio-focus duck/mute for media, separate media and call/voice channel volume, optional live performance overlay, bring app to front on phone calls, voice-assistant key (`CMD_SIRI`), and **Exit app completely** button (clears foreground notification).
- **Over-the-Air Wi-Fi Auto-Update**: Checks [GitHub Releases](https://github.com/toanbbpro/AutoKitOpen/releases/latest) every 6 hours, on app launch, or when Wi-Fi connects; downloads in the background and only prompts to install when not actively running Android Auto/CarPlay.

## Installation
1. Download the latest `AutoKitOpen-x.y.z.apk` from [GitHub Releases](https://github.com/toanbbpro/AutoKitOpen/releases/latest) and install it on your Android head unit.
2. **Important**: Do **not** set the stock AutoKit app (`cn.manstep.phonemirrorBox`) as the default USB handler (or uninstall/disable it) to avoid USB conflicts.
3. Open **AutoKit Open** and grant **Microphone** and **Storage** permissions.
4. Plug in your Carlinkit USB dongle and choose **AutoKit Open**.

## Log Location
Logs are written to `/storage/emulated/0/Download/AutoKitOpen/autokit_yyyyMMdd_HHmmss.log` (up to 10 most recent files). If storage permission is denied, logs fall back to `Android/data/com.toanbb.autokitopen/files/logs`.

## Building Locally
Requires JDK 17 and Android SDK (API 34):

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug --no-daemon
```

## Automated Releases (GitHub Actions)
Signed release APKs are built and published automatically by [`.github/workflows/release.yml`](.github/workflows/release.yml) using the release keystore stored in GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).

To publish a new version `vX.Y.Z`:
```bash
git tag v2.0.0
git push origin v2.0.0
```
GitHub Actions derives `versionName`/`versionCode` from the tag, runs unit tests + lint, builds & signs `assembleRelease`, and creates a GitHub Release with `AutoKitOpen-X.Y.Z.apk` attached.
