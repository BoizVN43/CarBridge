# Đóng góp & Phản hồi / Contributing to CarBridge

[Tiếng Việt](#tieng-viet) · [English](#english)

---

<a id="tieng-viet"></a>

## Tiếng Việt

Cảm ơn bạn đã quan tâm và sử dụng **CarBridge**!

> **Lưu ý về bản quyền:** CarBridge là phần mềm **bản quyền riêng (Proprietary — All Rights Reserved)** theo [LICENSE](LICENSE). Mọi đóng góp, báo lỗi và đề xuất tính năng đều được hoan nghênh; tuy nhiên việc sao chép, phân phối lại mã nguồn hoặc APK phải tuân thủ điều khoản bản quyền của tác giả.

### 1. Báo lỗi (Bug Reports)

Khi tạo Issue mới trên [GitHub Issues](https://github.com/BoizVN43/CarBridge/issues), vui lòng cung cấp đầy đủ thông tin để tái hiện lỗi nhanh nhất:

- **Phiên bản CarBridge** trên Điện thoại và Android Box (ví dụ: `v1.6.4 - build 20`).
- **Thiết bị & Hệ điều hành:** dòng Điện thoại / Android Box, phiên bản Android (ví dụ: Android 13 / Android 15), có Root hay không.
- **Chế độ kết nối đang dùng:** `Tự động (LAN + BLE)`, `Chỉ Wi-Fi LAN`, hay `Chỉ BLE`.
- **Ứng dụng đích gặp lỗi:** Google Maps, Waze, Vietmap Live/S2, YouTube / YT Music, v.v.
- **Các bước tái hiện lỗi** và ảnh chụp màn hình / log lỗi (ẩn thông tin cá nhân, mã PIN trước khi đính kèm).

### 2. Đề xuất tính năng & Định dạng link mới

Bạn có thể mở Issue đề xuất:
- Hỗ trợ thêm định dạng link bản đồ hoặc ứng dụng media mới.
- Cải thiện tương thích với dòng Android Box ô tô cụ thể (Direct Boot, tự khởi động, split-screen).

### 3. Quy định về Pull Request

- Vui lòng mở Issue thảo luận trước khi gửi Pull Request lớn.
- Giữ phạm vi thay đổi gọn gàng, không tự ý sửa cấu hình ký/chính sách bản quyền, và kiểm tra build không lỗi trước khi gửi.
- Khi gửi Pull Request vào repository này, bạn xác nhận mã đóng góp là bản gốc của bạn và đồng ý để tác giả tích hợp vào CarBridge theo giấy phép của dự án ([LICENSE](LICENSE)).

---

<a id="english"></a>

## English

Thank you for using **CarBridge**!

> **Licensing Notice:** CarBridge is **Proprietary Software (All Rights Reserved)** governed by [LICENSE](LICENSE). Bug reports, compatibility feedback, and feature suggestions are welcome; redistribution of source code or binaries is not permitted without written authorization.

### 1. Reporting Bugs

When opening an issue on [GitHub Issues](https://github.com/BoizVN43/CarBridge/issues), please include:

- **CarBridge version** installed on both the Phone and Android Box (e.g. `v1.6.4 - b20`).
- **Device & OS details:** Phone model, Car Android Box model, Android version, and Root status (if enabled).
- **Connection mode:** `Auto (LAN + BLE)`, `Wi-Fi LAN Only`, or `BLE Only`.
- **Target app involved:** Google Maps, Waze, Vietmap Live/S2, YouTube / YT Music, etc.
- **Reproduction steps** and screenshots/logs (please redact any personal data or pairing PINs).

### 2. Feature & Compatibility Requests

Feel free to open an issue to request support for additional map/media URL formats or report head-unit / Android Box OEM auto-start quirks.

### 3. Pull Requests

- Please open an issue to discuss significant changes beforehand.
- Keep diffs focused, verify the project builds cleanly, and follow existing Kotlin/Compose conventions.
- By submitting a Pull Request, you confirm you have the right to contribute the patch and agree that it may be incorporated into CarBridge under the terms of [LICENSE](LICENSE).
