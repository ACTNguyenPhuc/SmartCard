# Smart Resident Card

Hệ thống quản lý cư dân chung cư dùng thẻ thông minh (Java Card): ứng dụng desktop **Java Swing + FlatLaf**, CSDL **PostgreSQL**, applet **Java Card** (RSA-2048 RSA-PSS/SHA-256 xác thực thẻ và ký giao dịch, AES-256-GCM mã hóa ảnh và thông tin cư dân trên thẻ với phân cấp khóa MK/DEK/KEK, PIN/PUK qua PBKDF2-HMAC-SHA256, khôi phục thẻ mất bằng Recovery Key của tổ chức). Xây dựng theo `Dac_ta_chuc_nang_Smart_Resident_Card.md` (SRC-SRS-001) và thiết kế Figma (`FIGMA_DESIGN_BRIEF.md`, `docs/figma/`). Icon: Font Awesome Free (SVG, 145 file trong `desktop/src/main/resources/icons/fa/`, giấy phép CC BY 4.0 — xem `docs/ICONS.md`).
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

- Build: `powershell -ExecutionPolicy Bypass -File tools\build-applet.ps1` (cần Java Card SDK ở `..\SDK`, api_classic 3.0.5) → `applet\out\cap\...\smartresident.cap` (~44 KB). Xem `applet/README.md`.
- Kiểm thử trên Java Card Simulator: `tools\run-sim-test.ps1` (416/416 kiểm tra APDU đạt trên simulator: khởi tạo, PIN/PUK, AES-GCM, RSA-PSS, escrow, khôi phục sang thẻ mới).
- Nạp CAP lên thẻ thật bằng GlobalPlatformPro (`gp --install smartresident.cap`). Desktop dùng PC/SC (`javax.smartcardio`) khi có reader; không có reader thì chọn **Simulator** trong màn Thẻ thông minh.
- Giao thức byte-level: `docs/APDU_SPEC.md` (v2).
- Thiết kế khóa (khóa riêng RSA bọc bằng MK, xác thực thẻ = PIN rồi RSA), bốn nhóm cơ chế (xác thực thẻ / xác thực chủ thẻ / mã hóa dữ liệu / khôi phục), phân tích dò PIN offline: `docs/KEY_MANAGEMENT.md`. Sơ đồ PIN, PUK, RSA, Recovery: mở `docs/KEY_FLOWS.html`.
- Bằng chứng khả thi API Java Card trên Oracle Java Card Simulator v26.0: `tools/capability-probe/`.

## Thẻ v2: PIN mặc định, Recovery Key, tài khoản cư dân

- Thẻ được cấp với **PIN mặc định** (setting `card.default_pin`, không ngẫu nhiên); thẻ đặt cờ `PIN_MUST_CHANGE` nên cư dân phải đổi PIN ở lần đăng nhập đầu mới đọc được dữ liệu hoặc ký giao dịch. PUK ngẫu nhiên 12 số (tự chọn 8–16 số).
- **Khóa riêng RSA xác thực được mã hóa bằng MK trên thẻ** (`W_AUTH`, AES-256-GCM, AAD `SRC.AUTH`) và chỉ dùng được sau khi nhập PIN: mọi lần ký (kể cả xác thực thẻ `SIGN_CHALLENGE`) đều là **PIN rồi RSA-PSS** (chưa PIN: SW 6982); `SIGN_CHALLENGE` vẫn chạy khi còn `PIN_MUST_CHANGE`. Khóa không nằm trong escrow/`W_recovery`; khôi phục thẻ mất sinh khóa RSA MỚI. Thẻ ảo `sim-card.bin` cũng chỉ lưu khóa dạng bọc (FILE_VERSION 5).
- Khi cấp thẻ, hệ thống tự tạo tài khoản **RESIDENT** (nếu chưa có) và hiển thị mật khẩu tạm một lần; cư dân đăng nhập bằng tài khoản + PIN thẻ, màn **Thẻ của tôi** gồm tab Xác thực thẻ (RSA, không cần PIN; đổi PIN) và Thông tin thẻ. Demo: `resident01 / Demo@123`.
- **Phí tiện ích trừ vào ví khi check-in**: tiện ích có `fee > 0` thu phí lúc check-in (PER_USE = phí một lần; PER_HOUR = phí x số giờ đặt trước, làm tròn lên, không có booking = 1 giờ). Màn Check-in hiện "Phí: X (n giờ) • Số dư ví: Y" trước khi nhập PIN; thẻ ký giao dịch `FACILITY_CHECKIN` mang `amount_minor`/`currency`/tiện ích (PIN rồi RSA), ví bị khóa hàng, ghi DEBIT sổ cái + lượt sử dụng (`fee_charged`, `wallet_transaction_id`) trong MỘT transaction. Không đủ số dư thì chặn hẳn (báo số tiền thiếu, không ghi nợ, không override tiền); gửi lại cùng chữ ký không trừ hai lần. Hoàn phí khi hủy booking/check-out chưa hỗ trợ.
- Cần tạo **Recovery Key** (màn Khôi phục thẻ → Khóa Recovery) trước khi cấp thẻ. Khóa riêng nằm trong file PKCS12 mô phỏng HSM; DB chỉ giữ `W_recovery` (MK mã hóa bằng khóa công khai Recovery) và bản sao ciphertext dữ liệu thẻ. Mất thẻ: nhân viên tạo yêu cầu → người khác duyệt (tách nhiệm vụ) → thực hiện sang thẻ trắng mới; MK/DEK và dữ liệu cũ được giữ.

## Kiểm thử

```powershell
cd desktop; mvn -B test
```

423 test (JUnit 5, PostgreSQL nhúng), 0 lỗi (kèm 416 kiểm tra applet trên Java Card Simulator): RBAC, đăng nhập/khóa, cấp thẻ với PIN mặc định, khôi phục thẻ mất sang thẻ mới (maker-checker), Recovery Key, tài khoản RESIDENT và đổi PIN lần đầu, PIN/PUK, challenge–response (nonce một lần, replay, hết hạn), ví (idempotency, ledger bất biến, REVERSAL), booking sức chứa đồng thời, bưu phẩm, yêu cầu dịch vụ, audit, báo cáo.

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
| — | Nạp tiền cần PIN + chữ ký thẻ | `TopupSigningTest`, `WalletPaymentTest` |
| — | Thông tin cư dân trên thẻ mã hóa AES | `ResidentInfoCardTest`, `ResidentPhotoCardTest`, sim-test applet |
| 15 | Bàn giao bưu phẩm | `ParcelServiceTest` |
| 16 | Phân quyền ở service | `PermissionMatrixTest` + test từng service |
| 17 | Rút thẻ giữa lệnh | `CardManagerTest` (mô phỏng), **chưa thử trên reader thật** |
| 18 | DB lỗi giữa thanh toán | `WalletPaymentTest` (rollback) |

## Giới hạn đã biết

- Chưa kiểm thử với **thẻ vật lý / reader PC/SC thật**; applet chỉ chạy thử trên Java Card Simulator. Cần capability test (RSA-2048 CRT, AES, SHA-256, EEPROM, RAM tạm) trên thẻ thật trước khi dùng; sinh khóa RSA-2048 trên thẻ thật có thể mất nhiều giây.
- **Đổi thuật toán khóa (EC → RSA) và định dạng thẻ:** thẻ/applet cũ phải nạp lại CAP và cấp lại thẻ; CSDL đã tạo từ trước cần dựng lại bằng `database/schema.sql` + `database/seed.sql` (mặc định thuật toán `RSA2048-PSS-SHA256`; schema.sql có khối ALTER idempotent nâng cấp DB cũ).
- **KDF là PBKDF2-HMAC-SHA256 chạy trên thẻ** (Argon2id không khả thi trên Java Card: cần ≥ 19 MiB RAM, không có API). PBKDF2 không chống GPU: nếu kẻ tấn công đọc được `W_PIN`/`W_DEK` từ EEPROM thì PIN 6 số dò được rất nhanh, 8 số tốn khoảng giờ ở 50.000 vòng (ước lượng, chưa đo). Xem `docs/KEY_MANAGEMENT.md` mục dò PIN offline. `card.kdf_iterations` chưa được hiệu chỉnh trên thẻ thật (simulator: ~1 s mỗi lần VERIFY_PIN ở 50.000 vòng).
- Vì khóa riêng RSA bọc bằng MK, **dò PIN offline trên EEPROM bị dump cũng làm lộ khóa RSA** (giả mạo thẻ), không chỉ dữ liệu: PIN số ngắn không phải là rào cản thật; khóa vẫn không đọc được qua APDU.
- PIN mặc định là công khai; an toàn dựa vào việc thẻ chặn đọc dữ liệu và ký giao dịch cho tới khi đổi PIN. Trong khoảng đó, ai cầm thẻ vẫn có thể ghi dữ liệu hoặc đổi PIN.
- "HSM" Recovery là file PKCS12 của JDK (không phải HSM thật, PBKDF2 10.000 vòng mặc định bảo vệ khóa); chưa có secure messaging giữa desktop và thẻ.
- DB vẫn lưu dữ liệu cư dân dạng rõ (phục vụ nghiệp vụ), nên khôi phục MK không phải con đường duy nhất lấy lại dữ liệu.
- RECEPTION có quyền tạo yêu cầu khôi phục nhưng không có `CARD_VIEW` nên không tự tra cứu thẻ trong hộp thoại; nhờ Quản lý/Admin tạo yêu cầu hoặc cấp thêm quyền.
- PIN đi dạng rõ qua APDU (không secure messaging) — phạm vi đồ án (spec 6.5).
- Xuất báo cáo: CSV (UTF-8 BOM) và HTML để in; **chưa có xuất PDF trực tiếp**.
- Figma: giới hạn rate-limit gói Starter nên không lấy được ảnh UI-12/14/15 và các frame States/Flow; các màn này làm theo mô tả + design brief, chưa so pixel.
- Dark theme mới ở mức cơ bản, chưa rà soát từng màn.
- Thẻ trong `seed.sql` là thẻ "giả" (private key đã hủy): chỉ để hiển thị; muốn thử luồng ký hãy cấp thẻ mới qua wizard.
