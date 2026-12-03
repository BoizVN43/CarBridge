# Chính sách bảo mật / Security Policy

[Tiếng Việt](#tieng-viet) · [English](#english)

---

<a id="tieng-viet"></a>

## Tiếng Việt

### Phiên bản được hỗ trợ (Supported Versions)

| Phiên bản | Trạng thái hỗ trợ |
| :--- | :--- |
| `v1.6.x` (mới nhất: `v1.6.4`) | :white_check_mark: Đang hỗ trợ & cập nhật bảo mật |
| `< v1.6.0` | :x: Ngừng hỗ trợ (vui lòng nâng cấp lên bản mới nhất) |

### Cơ chế bảo mật tích hợp

- **Ghép nối bằng mã PIN 6 chữ số ngẫu nhiên:** Sinh ngẫu nhiên lần đầu trên thiết bị và tích hợp cơ chế chống brute-force.
- **Giao tiếp cục bộ (LAN / BLE):** Dữ liệu điều hướng, clipboard và tệp được truyền trực tiếp giữa Điện thoại và Android Box qua mạng nội bộ hoặc BLE, không đi qua máy chủ trung gian.
- **Cập nhật OTA qua HTTPS:** Trình cập nhật trong app chỉ chấp nhận liên kết HTTPS từ GitHub Releases chính thức.

### Báo cáo lỗ hổng bảo mật

**Vui lòng KHÔNG công khai lỗ hổng bảo mật qua GitHub Issues.**

Nếu bạn phát hiện vấn đề liên quan đến bảo mật (vượt xác thực PIN, thực thi lệnh trái phép qua TCP/BLE, lỗ hổng truyền tệp/APK, v.v.), hãy gửi báo cáo riêng tư qua:
- **GitHub Security Advisories:** [Báo cáo lỗ hổng riêng tư tại đây](https://github.com/BoizVN43/CarBridge/security/advisories/new)

Vui lòng mô tả rõ phiên bản bị ảnh hưởng, điều kiện khai thác và các bước tái hiện để tác giả xử lý kịp thời.

---

<a id="english"></a>

## English

### Supported Versions

| Version | Supported |
| :--- | :--- |
| `v1.6.x` (latest: `v1.6.4`) | :white_check_mark: Supported |
| `< v1.6.0` | :x: Unsupported (please upgrade to the latest release) |

### Built-In Security Controls

- **Random 6-Digit Pairing PIN:** Generated randomly on first setup with brute-force protection.
- **Local-Only Transport (LAN / BLE):** Navigation intents, clipboard payloads, and files travel directly between Phone and Android Box over local Wi-Fi/Hotspot or BLE without third-party relay servers.
- **HTTPS-Only OTA Downloads:** The in-app updater enforces HTTPS URLs from official GitHub Releases.

### Reporting a Vulnerability

**Please do NOT disclose security vulnerabilities in public GitHub Issues.**

If you discover a security issue (PIN bypass, unauthorized TCP/BLE payload handling, file/APK transfer issue, etc.), report it privately via GitHub Security Advisories:
- **Private Report:** [Create a Security Advisory](https://github.com/BoizVN43/CarBridge/security/advisories/new)

Please include the affected version, impact summary, and reproduction steps so we can investigate and ship a fix promptly.
