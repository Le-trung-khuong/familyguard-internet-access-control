# FamilyGuard – JavaFX Phase 2 Patch

## Mục tiêu

- Hiển thị External Blacklist và số liệu thật đọc từ `GET_STATUS` của DNS Forwarder.
- Gửi `RELOAD_EXTERNAL_BLOCKLIST` và chờ phản hồi; không upload file từ Windows.
- Hiển thị trạng thái DNS filter, emergency pause, curfew và số lượng blacklist/whitelist/thiết bị bị khóa.
- Không tự động gửi `SYNC_RULES` khi app khởi động hoặc reconnect.
- Từ chối lệnh khi TCP chưa xác thực; không giữ lệnh offline để gửi muộn sau reconnect.
- Mặc định LOCAL/OFFLINE. Bản UI này chỉ cho phép TCP loopback `127.0.0.1` khi được bật rõ ràng; chặn endpoint AWS Production `10.0.0.1`.

## Áp dụng patch trên Windows

1. Đóng ứng dụng FamilyGuard và IntelliJ nếu đang giữ file nguồn.
2. Sao lưu thư mục dự án hoặc ít nhất các file có cùng đường dẫn trong ZIP.
3. Đặt ZIP tại `E:\FamilyGuardVer1`.
4. Mở PowerShell:

```powershell
cd E:\FamilyGuardVer1
Expand-Archive `
    -LiteralPath .\FamilyGuard_JavaFX_Phase2_Patch.zip `
    -DestinationPath . `
    -Force
```

ZIP chỉ chứa các file Java, test, `README.md`, `.env.example` và tài liệu này. ZIP không chứa `.env`, database, `.git`, khóa WireGuard, private key hoặc credential production.

## Kiểm tra môi trường Java

Docker không cần bật cho phần JavaFX.

```powershell
java -version
.\mvnw.cmd -version
```

Dự án cấu hình Java source/target 24. Hãy đảm bảo `java -version` và Maven Wrapper đang sử dụng JDK 24 trước khi test. Nếu cần, chỉnh `JAVA_HOME` theo thư mục JDK 24 thực tế trên máy bạn.

## Chạy test

```powershell
.\mvnw.cmd clean test
```

Hiện có 34 phương thức `@Test` trong source sau patch. Kết quả cần xác nhận trên Windows/JDK 24; việc parse cú pháp Java trong môi trường tạo patch không thay thế Maven compile hoặc JUnit test.

## Chạy giao diện local

```powershell
.\mvnw.cmd javafx:run
```

Mặc định `FAMILYGUARD_ENABLE_VPS_CONNECTION=false`, vì vậy app chạy LOCAL/OFFLINE. Trong bản patch này, ngay cả khi đặt biến này thành `true`, app chỉ cho kết nối nếu `FAMILYGUARD_VPS_HOST=127.0.0.1`. `10.0.0.1` bị chặn để tránh kết nối nhầm AWS Production.

## Hành vi cần biết

- Khi TCP AUTH thành công, app chỉ gửi `GET_STATUS` (read-only); không tự gửi `SYNC_RULES`.
- `RELOAD_EXTERNAL_BLOCKLIST` yêu cầu DNS server đọc lại file hosts đã cấu hình sẵn trên server. Nó không chuyển `artifacts/stevenblack-hosts.txt` từ Windows lên VPS.
- Các danh sách phụ huynh sửa khi offline vẫn được lưu trong SQLite local, nhưng chưa được áp dụng trên DNS server.
- Nếu mất xác thực, lệnh mới bị từ chối ngay và không được gửi muộn khi kết nối lại.
- Số lượng External Blacklist trên card chỉ được xem là số liệu server sau khi nhận `GET_STATUS`; không lấy số đếm từ file local để giả làm trạng thái server.

## Giới hạn kiểm thử của patch

- Chưa kiểm thử trên AWS Production và tuyệt đối không được dùng AWS Production làm môi trường test.
- Chưa có VPS Staging riêng. Không đặt `FAMILYGUARD_ENABLE_VPS_CONNECTION=true` để kết nối `10.0.0.1`.
- Chưa kiểm thử daemon thực tế trên port 53, điện thoại thật hoặc WireGuard client máy tính trong Phase 2 này.
