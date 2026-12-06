# Smart Resident Card

Hệ thống quản lý cư dân chung cư dùng thẻ thông minh (Java Card): ứng dụng desktop **Java Swing + FlatLaf**, CSDL **PostgreSQL**, applet **Java Card** (ECDSA P-256 + PIN/PUK). Xây dựng theo `Dac_ta_chuc_nang_Smart_Resident_Card.md` (SRC-SRS-001) và thiết kế Figma (`FIGMA_DESIGN_BRIEF.md`, `docs/figma/`). Icon: Font Awesome Free (SVG, 145 file trong `desktop/src/main/resources/icons/fa/`, giấy phép CC BY 4.0 — xem `docs/ICONS.md`).
Command check card: certutil -scinfo
## Cấu trúc

| Thư mục | Nội dung |
|---|---|
| `desktop/` | Ứng dụng Maven (Java 17): `ui/` → service → JDBC → `card/` (APDU) |
| `database/` | `schema.sql` (28 bảng + view), `seed.sql`, `reset.sql`, README riêng |
| `applet/` | Java Card applet `SmartResidentApplet` (AID `F0 53 52 43 41 52 44 01`) |
| `tools/` | `demo.sh` (chạy thử/chụp ảnh), `build-applet.ps1`, `run-sim-test.ps1`, `fa-icon.ps1` |
| `docs/` | `ARCHITECTURE.md`, `APDU_SPEC.md`, `ICONS.md`, ảnh Figma + ảnh màn hình thực tế (`ui-preview/final`) |
| `dist/` | `smart-resident-desktop.jar` (jar đóng gói sẵn, chạy được độc lập) |

## Chạy thử nhanh (không cần cài PostgreSQL)

`tools/demo.sh` dùng PostgreSQL nhúng (zonky, v16.4), tự nạp schema + seed, reader là **Simulator** (thẻ ảo phần mềm).

```powershell
cd desktop; mvn -q dependency:build-classpath -Dmdep.outputFile=cp.txt; cd ..
sh tools/demo.sh --persist-dir .demo-data
```

Tài khoản: `admin / Admin@123`; `manager`, `reception`, `security`, `finance`, `facility` / `Demo@123` (`security03` đang bị khóa để thử mở khóa).

## Chạy với PostgreSQL thật

```powershell
createdb -U postgres -E UTF8 smartresident
psql -v ON_ERROR_STOP=1 -U postgres -d smartresident -f database/schema.sql
psql -v ON_ERROR_STOP=1 -1 -U postgres -d smartresident -f database/seed.sql
```

Tạo `db.properties` (cùng thư mục chạy, hoặc `~/.smartresident/db.properties`, hoặc `-Dsrc.db=<file>`):

```
db.url=jdbc:postgresql://localhost:5432/smartresident
db.user=postgres
db.password=...
```

Build và chạy:

```powershell
cd desktop
mvn -B package -DskipTests
java -jar target\smart-resident-desktop-1.0.0-shaded.jar
```

(hoặc dùng sẵn `java -jar dist\smart-resident-desktop.jar`). Admin có thể đổi cấu hình DB ngay trên màn hình đăng nhập.

## Applet và đầu đọc thẻ

- Build: `powershell -ExecutionPolicy Bypass -File tools\build-applet.ps1` (cần Java Card SDK ở `..\SDK`, api_classic 3.0.5) → `applet\out\cap\...\smartresident.cap` (~18 KB). Xem `applet/README.md`.
- Kiểm thử trên Java Card Simulator: `tools\run-sim-test.ps1` (73/73 kiểm tra APDU đạt).
- Nạp CAP lên thẻ thật bằng GlobalPlatformPro (`gp --install smartresident.cap`). Desktop dùng PC/SC (`javax.smartcardio`) khi có reader; không có reader thì chọn **Simulator** trong màn Thẻ thông minh.
- Giao thức byte-level: `docs/APDU_SPEC.md`.

## Kiểm thử

```powershell
cd desktop; mvn -B test
```

271 test (JUnit 5, PostgreSQL nhúng), 0 lỗi: RBAC, đăng nhập/khóa, cấp thẻ 10 bước, PIN/PUK, challenge–response (nonce một lần, replay, hết hạn), ví (idempotency, ledger bất biến, REVERSAL), booking sức chứa đồng thời, bưu phẩm, yêu cầu dịch vụ, audit, báo cáo.

### Đối chiếu nghiệm thu

| AT | Nội dung | Kiểm bằng |
|---|---|---|
| 01–02 | Đăng nhập / khóa sau sai nhiều lần | `AuthServiceTest` |
| 03 | Cấp phát thẻ | `CardIssueServiceTest` + demo wizard |
| 04–05 | PIN đúng/sai, retry, blocked | `SimulatedCardTest`, `CardManagerTest`, sim-test applet |
| 06 | PIN không lưu DB/log | thiết kế: PIN chỉ đi qua APDU, không có cột/log; rà soát code |
| 07–09 | Challenge hợp lệ / replay / sửa payload | `CardAuthServiceTest`, `CardAuthFlowTest`, `PublicKeysAndVerifierTest` |
| 10 | Khóa thẻ → từ chối xác thực | `CardLifecycleServiceTest` |
| 11 | Booking vượt sức chứa | `FacilityBookingTest` (đồng thời) |
| 12–14 | Thanh toán đủ/thiếu tiền/idempotency | `WalletPaymentTest` |
| 15 | Bàn giao bưu phẩm | `ParcelServiceTest` |
| 16 | Phân quyền ở service | `PermissionMatrixTest` + test từng service |
| 17 | Rút thẻ giữa lệnh | `CardManagerTest` (mô phỏng), **chưa thử trên reader thật** |
| 18 | DB lỗi giữa thanh toán | `WalletPaymentTest` (rollback) |

## Giới hạn đã biết

- Chưa kiểm thử với **thẻ vật lý / reader PC/SC thật**; applet chỉ chạy thử trên Java Card Simulator. Cần capability test (ECDSA, SHA-256, EEPROM) trên thẻ thật trước khi dùng.
- PIN đi dạng rõ qua APDU (không secure messaging) — phạm vi đồ án (spec 6.5).
- Xuất báo cáo: CSV (UTF-8 BOM) và HTML để in; **chưa có xuất PDF trực tiếp**.
- Figma: giới hạn rate-limit gói Starter nên không lấy được ảnh UI-12/14/15 và các frame States/Flow; các màn này làm theo mô tả + design brief, chưa so pixel.
- Dark theme mới ở mức cơ bản, chưa rà soát từng màn.
- Thẻ trong `seed.sql` là thẻ "giả" (private key đã hủy): chỉ để hiển thị; muốn thử luồng ký hãy cấp thẻ mới qua wizard.
