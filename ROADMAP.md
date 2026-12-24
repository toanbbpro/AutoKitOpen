# Roadmap — AutoKit Open

Các tính năng dự kiến nghiên cứu và triển khai sau bản `v2.0.0` (những mục cần kiểm chứng log payload thực tế trên dongle hoặc phần cứng xe trước khi code):

## 1. Multi-touch (`MSG_MULTI_TOUCH = 0x17`)
- **Mục tiêu:** Hỗ trợ chạm 2 ngón (pinch-to-zoom) trên Google Maps / Apple Maps.
- **Lý do hoãn:** Định dạng payload chính xác của `0x17` có thể khác nhẹ tùy phiên bản firmware Carlinkit CPC200-CCPA, và không phải màn hình ô tô Android 6 nào cũng báo cảm ứng đa điểm ổn định.
- **Điều kiện tiên quyết:** Ghi log payload thực tế từ firmware dongle đang dùng (đối chiếu với `node-carplay`) và kiểm tra màn hình xe có hỗ trợ `MotionEvent` đa điểm.

## 2. Metadata bài hát (`MSG_MEDIA_DATA = 0x2A`)
- **Mục tiêu:** Đọc tên bài hát / ca sĩ / ảnh bìa từ dongle để hiển thị trên thông báo hoặc gửi broadcast cho launcher xe.
- **Lý do hoãn:** Hiện tại [AutoKitService.kt](app/src/main/java/com/toanbb/autokitopen/service/AutoKitService.kt) chỉ log độ dài gói `0x2A`, chưa biết cấu trúc dữ liệu thực tế từ firmware dongle.
- **Điều kiện tiên quyết:** Thu dump payload `MSG_MEDIA_DATA` thực tế trong file log khi phát nhạc trên Android Auto và Apple CarPlay.

## 3. Nút "Khởi động lại kết nối" (Reconnect Session)
- **Mục tiêu:** Cho phép gửi lại `CMD_WIFI_CONNECT` hoặc đóng/mở lại phiên USB với dongle trực tiếp trong app khi phiên bị treo mà không cần rút cáp USB.
- **Lý do hoãn:** Cần kiểm thử thực tế xem firmware dongle phản hồi ổn định với chuỗi đóng/mở lại phiên hay không (tránh kẹt trạng thái Bluetooth/Wi-Fi trên dongle).
- **Điều kiện tiên quyết:** Thử nghiệm hành vi `MSG_CLOSE_DONGLE` / `CMD_WIFI_CONNECT` trên xe thật.

## 4. Bật R8 minify (`isMinifyEnabled = true`)
- **Mục tiêu:** Thu gọn kích thước APK và tối ưu bytecode bản release (đáp ứng cảnh báo bảo mật obfuscation trên Sonar).
- **Lý do hoãn:** Ứng dụng mã nguồn mở (không chứa bí mật trong APK) và ưu tiên độ ổn định runtime trên màn hình Android 6. Cảnh báo Sonar liên quan hiện tạm chấp nhận (Accept).
- **Điều kiện tiên quyết:** Kiểm thử kỹ bản release đã bật R8 và rà soát `proguard-rules.pro` trực tiếp trên thiết bị Android 6 trước khi áp dụng cho phát hành chính thức.
