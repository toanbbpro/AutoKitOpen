<p align="center">
  <img src="app/src/main/res/drawable-nodpi/app_logo.png" alt="AutoKit Open" width="96" />
</p>

# AutoKit Open

[English](README.md) | **Tiếng Việt**

Ứng dụng mã nguồn mở thay thế AutoKit gốc cho **USB dongle Carlinkit (CPC200-CCPA / AutoKit)** trên màn hình ô tô Android 6.0 (API 21+), tập trung khắc phục lỗi micro và nghe gọi chập chờn khi dùng **Android Auto** và **Apple CarPlay**.

- **Package**: `com.toanbb.autokitopen`
- **Kiến trúc**: Kotlin/JVM thuần (không thư viện native `.so`, không AndroidX) — chạy universal trên `armeabi-v7a`, `arm64-v8a` và `x86`.
- **Giao thức**: Tham chiếu giao thức Carlinkit CPC200-CCPA từ [node-carplay](https://github.com/rhysmorgan134/node-carplay).
- **Ngôn ngữ**: Tiếng Anh (mặc định) và Tiếng Việt (`values-vi`).

## Tính năng chính
- Tự động nhận diện USB dongle Carlinkit (`VID 0x1314`, `PID 0x1520` / `0x1521`), chia gói `bulkTransfer` 16 KB tương thích Android 6.0, tách luồng đọc (`THREAD_PRIORITY_URGENT_AUDIO`) / ghi USB và ép âm thanh đi qua USB (`CMD_AUDIO_TRANSFER_OFF`).
- `MicGate` có debounce tránh ngắt mic giữa câu; `MicCapture` hỗ trợ `keepMicWarm`, tự chuyển `16k -> 48k -> 44.1k` + resample, phát hiện `MIC SILENT` và tự fallback `AudioSource`.
- `AudioPlayer` giữ `AudioTrack` sống suốt session, mặc định phát thoại qua `STREAM_MUSIC` và giữ `AudioManager.MODE_NORMAL`.
- Quản lý thiết bị đã từng kết nối: hiển thị danh sách máy đã ghép đôi trên dongle (`0x12`), chạm để kết nối ngay (`0x11`) hoặc xóa khỏi dongle (`0x22`).
- Bảng **Âm thanh & Chẩn đoán Mic** (`⚙` góc dưới bên phải): VU Meter 10 Hz, test mic loopback 3 giây và chỉnh trực tiếp các thông số.
- **Hiển thị, Âm thanh & Điều khiển (v2.0.0)**: Chỉnh DPI (`120–240`, thấp hơn hiển thị nhiều nội dung hơn), chế độ khung hình video (kéo giãn / giữ đúng tỷ lệ), Night mode (tắt / bật / theo hệ thống), FPS (`30`/`60`) & độ trễ đồng bộ media, tự giảm/tắt nhạc khi mất audio focus, âm lượng riêng kênh media và kênh gọi/voice, overlay thông số hiệu năng tùy chọn, tự mở màn hình khi có cuộc gọi, phím trợ lý giọng nói (`CMD_SIRI`) và nút **Thoát hẳn ứng dụng** (xóa notification).
- Tự động cập nhật từ [GitHub Releases](https://github.com/toanbbpro/AutoKitOpen/releases/latest) khi có Wi-Fi (kiểm tra mỗi 6 giờ, khi mở app hoặc khi Wi-Fi vừa kết nối; chỉ nhắc cài khi không đang chạy Android Auto/CarPlay).

## Cài đặt & Sử dụng
1. Tải bản mới nhất `AutoKitOpen-x.y.z.apk` tại [GitHub Releases](https://github.com/toanbbpro/AutoKitOpen/releases/latest) và cài lên màn hình Android.
2. **Quan trọng**: Không đặt app AutoKit gốc (`cn.manstep.phonemirrorBox`) làm mặc định cho USB (hoặc gỡ/tắt tạm app gốc) để tránh tranh chấp thiết bị.
3. Mở **AutoKit Open**, cấp quyền **Micro** và **Bộ nhớ**.
4. Cắm USB dongle Carlinkit và chọn **AutoKit Open**.

## Vị trí file log
Log được ghi tại `/storage/emulated/0/Download/AutoKitOpen/autokit_yyyyMMdd_HHmmss.log` (giữ tối đa 10 file mới nhất). Nếu chưa có quyền ghi bộ nhớ ngoài, log tạm nằm ở `Android/data/com.toanbb.autokitopen/files/logs`.

## Build cục bộ
Yêu cầu JDK 17 và Android SDK (API 34):

```powershell
$env:JAVA_HOME = "C:\Users\ToanBB\Android\jdk17"
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug --no-daemon
```

## Quy trình phát hành bản mới (GitHub Actions tự động)
Release APK được build và ký tự động trên **GitHub Actions** bằng release keystore lưu trong **GitHub Secrets** (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) để mọi bản cập nhật luôn cùng chữ ký.

Để phát hành bản mới `vX.Y.Z`:
```powershell
git tag v2.0.0
git push origin v2.0.0
```
GitHub Actions (`.github/workflows/release.yml`) sẽ tự động tính `versionName`/`versionCode` từ tag, chạy unit test + lint, build `assembleRelease`, ký APK và tạo GitHub Release kèm file `AutoKitOpen-X.Y.Z.apk`. App trên xe sẽ tự nhận bản mới qua Wi-Fi.
