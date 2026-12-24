# AutoKit Open

Ứng dụng mã nguồn mở thay thế AutoKit gốc cho **USB dongle Carlinkit (CPC200-CCPA / AutoKit)** trên màn hình ô tô Android 6.0 (API 21+), tập trung khắc phục lỗi micro và nghe gọi chập chờn khi dùng **Android Auto** và **Apple CarPlay**.

- **Package**: `com.toanbb.autokitopen`
- **Kiến trúc**: Kotlin/JVM thuần (không thư viện native `.so`, không AndroidX) — chạy universal trên `armeabi-v7a`, `arm64-v8a` và `x86`.
- **Giao thức**: Tham chiếu giao thức Carlinkit CPC200-CCPA từ [node-carplay](https://github.com/rhysmorgan134/node-carplay).

## Tính năng chính
- Tự động nhận diện USB dongle Carlinkit (`VID 0x1314`, `PID 0x1520` / `0x1521`) và chia gói `bulkTransfer` 16 KB tương thích Android 6.0.
- Tách riêng luồng đọc (`THREAD_PRIORITY_URGENT_AUDIO`) / ghi USB và ép âm thanh đi qua USB (`CMD_AUDIO_TRANSFER_OFF`).
- `MicGate` có debounce tránh ngắt mic giữa câu; `MicCapture` hỗ trợ `keepMicWarm`, tự chuyển `16k -> 48k -> 44.1k` + resample, phát hiện `MIC SILENT` và tự fallback `AudioSource`.
- `AudioPlayer` giữ `AudioTrack` sống suốt session, mặc định phát thoại qua `STREAM_MUSIC` và giữ `AudioManager.MODE_NORMAL`.
- Bảng **Âm thanh & Chẩn đoán Mic** (`⚙` góc trên bên trái): VU Meter 10 Hz, test mic loopback 3 giây và chỉnh trực tiếp các thông số.

## Build
Yêu cầu JDK 17 và Android SDK (platform 34):

```powershell
$env:JAVA_HOME = "C:\Users\ToanBB\Android\jdk17"
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug --no-daemon
```

APK debug sẽ được xuất tại `app/build/outputs/apk/debug/app-debug.apk`.

## Cài đặt & Sử dụng
1. Copy APK qua USB và cài lên màn hình Android.
2. **Không đặt app AutoKit gốc (`cn.manstep.phonemirrorBox`) làm mặc định cho USB** (hoặc gỡ/tắt tạm app gốc) để tránh tranh chấp thiết bị.
3. Mở **AutoKit Open**, cấp quyền **Micro** và **Bộ nhớ**.
4. Cắm USB dongle Carlinkit và chọn **AutoKit Open**.

## Vị trí file log
Log được ghi tại `/storage/emulated/0/Download/AutoKitOpen/autokit_yyyyMMdd_HHmmss.log` (giữ tối đa 10 file mới nhất). Nếu chưa có quyền ghi bộ nhớ ngoài, log tạm nằm ở `Android/data/com.toanbb.autokitopen/files/logs`.

## Tự động cập nhật
- Từ bản **v1.2.0**, ứng dụng tự kiểm tra bản mới trên [GitHub Releases](https://github.com/toanbbpro/AutoKitOpen/releases/latest) mỗi **6 giờ**, khi mở app, hoặc khi Wi-Fi vừa kết nối.
- Chỉ tự tải ngầm khi có **Wi-Fi**; hộp thoại mời cài đặt chỉ hiện khi không đang chạy Android Auto/CarPlay.
- Hỗ trợ cài từ **Android 6.0+** (lần đầu Android 6 có thể yêu cầu bật "Nguồn không xác định").
- Có thể bật/tắt hoặc bấm **Kiểm tra cập nhật ngay** trong nút `⚙`. Log cập nhật mang tag `Update`.

## Quy trình phát hành bản mới
> **Lưu ý chữ ký**: Mọi bản APK phát hành phải ký bằng cùng debug keystore (`%USERPROFILE%\.android\debug.keystore`) thì Android mới cho phép cài đè cập nhật.

1. Tăng `versionCode` và `versionName` trong `app/build.gradle.kts`.
2. Build & test:
   ```powershell
   $env:JAVA_HOME = "C:\Users\ToanBB\Android\jdk17"
   .\gradlew.bat testDebugUnitTest assembleDebug lintDebug --no-daemon
   Copy-Item app\build\outputs\apk\debug\app-debug.apk dist\AutoKitOpen-x.y.z.apk -Force
   ```
3. Commit, tạo tag `vx.y.z` và push lên `main`.
4. Tạo GitHub Release cho tag `vx.y.z` và đính kèm `AutoKitOpen-x.y.z.apk`.
