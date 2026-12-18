# Smart Resident Card — Kiến trúc & hợp đồng giữa các module

Đặc tả gốc: `../Dac_ta_chuc_nang_Smart_Resident_Card.md` (SRC-SRS-001). Thiết kế UI: Figma `CcpuD4ePEV0sAxHMvuLepe` — ảnh chụp từng màn ở `docs/figma/*.png`, tóm tắt design system/luồng ở `../FIGMA_DESIGN_BRIEF.md`. Giao thức thẻ: `docs/APDU_SPEC.md`.
Mã cũ tham khảo (KHÔNG sửa): `../../smart-resident-card/` (giao thức applet cũ khác spec; chỉ tham khảo cách dùng `javax.smartcardio`, FlatLaf…).

## 1. Cấu trúc thư mục

```
smart-resident-card-full/
├─ database/            schema.sql, seed.sql (PostgreSQL)
├─ applet/              Java Card applet (biên dịch kiểm tra với SDK/lib/api_classic-*.jar)
├─ desktop/             Maven (Java 17): src/main/java/com/smartresident/...
│   ├─ cp.txt           classpath đã resolve (gitignored) — dùng cho javac trực tiếp
│   └─ src/main/resources/{db.properties, icons/fa/*.svg}
├─ docs/                ARCHITECTURE.md, APDU_SPEC.md, figma/*.png
└─ tools/               script tiện ích (fa-icon, build…)
```

## 2. Phân lớp (NFR-10) và package

UI không chứa SQL/APDU → gọi **service**. Service: `Guard.require(...)` đầu hàm, validate, mở `Db.tx`, ghi `Audit`. Repository = JDBC `PreparedStatement` (không nối chuỗi SQL). Card adapter đóng gói APDU.

| Package `com.smartresident.` | Nội dung | Chủ sở hữu |
|---|---|---|
| `security`, `error`, `card.CardState*` | Role, Permission (ma trận quyền), Session, Guard, ErrorCode, AppException | **đã viết sẵn — không sửa chữ ký** |
| `db` | `Db`, `Page`, `Migrator`, `DbConfig` | core |
| `audit` | `Audit` | core |
| `auth` | `AuthService`, `PasswordHasher` | core |
| `admin` | `UserService` (FR-24), `ConfigService` (UI-15), `AuditQueryService` (FR-26) | core |
| `cardauth` | `CardAuthService` (challenge/verify/replay/signature_record, FR-12/13), `CardAuthFlow` | core |
| `crypto` | `CanonicalPayload`, `Operation`, `SignatureVerifier`, `PublicKeys` | card |
| `card` | `CardTransport`, `PcscTransport`, `SimulatedCardTransport`, `CardService`, `CardManager`, APDU consts | card |
| `resident` | model/repo/service: Building, Apartment, Resident | domain-1 |
| `cards` | model/repo/service: ResidentCard, CardKey, vòng đời (issue/block/revoke/reissue/unblock) | domain-1 |
| `facility` | Facility, FacilitySlot, Booking, Usage | domain-2 |
| `wallet` | WalletAccount, WalletTransaction, Payment | domain-2 |
| `parcel` | Parcel, Handover | domain-2 |
| `servicereq` | ServiceRequest (+ history) | domain-2 |
| `report` | `DashboardService`, `ReportService` (CSV/PDF) | domain-2 |
| `ui.theme`, `ui.components`, `ui.shell`, `ui.login`, `ui.util` | design system, shell, đăng nhập | ui-foundation |
| `ui.screens` | một lớp / màn hình (xem §5) | screens |
| `App` | main: FlatLaf, login → MainFrame | ui-foundation |

Mỗi feature package có con `model`, `repo`, `service` (vd `com.smartresident.resident.service.ResidentService`). Service: lớp thường, ctor không tham số, **không giữ state** (dùng `Db` tĩnh) để UI `new ResidentService()` được. Phân trang: `Page<T>(List<T> items, int total, int page, int pageSize)`.

## 3. Hợp đồng lõi (module `core` cài, các module khác dùng)

```java
// db
final class Db {
  static void configure(DbConfig cfg);              // nạp db.properties: file ngoài (cwd / ~/.smartresident / -Dsrc.db=...) ghi đè classpath
  static Connection open() throws AppException;     // lỗi -> DB_CONNECTION_ERROR
  static <T> T tx(TxWork<T> w);                     // BEGIN..COMMIT/ROLLBACK; SQLException -> AppException(TRANSACTION_FAILED), 23505 -> CONFLICT
  static void txVoid(TxVoid w);
  static boolean isOnline();                        // ping nhanh, cache ~3s (cho Topbar/Login chip)
  interface TxWork<T>{ T run(Connection c) throws SQLException; }  interface TxVoid{ void run(Connection c) throws SQLException; }
}
record Page<T>(List<T> items, int total, int page, int pageSize) {}

// audit  (FR-26) — details KHÔNG chứa PIN/password/private key/nonce
final class Audit {
  static void log(String action, String entityType, String entityId, String outcome /*SUCCESS|DENIED|FAILURE*/, Map<String,Object> details);
  static void log(Connection sameTx, String action, String entityType, String entityId, String outcome, Map<String,Object> details);
  static void logCritical(...);                     // fail-closed: lỗi ghi audit -> ném AppException
}

// auth  (FR-01/02)
class AuthService {
  Session login(String username, char[] password);  // ACTIVE mới được; sai -> failed_login_count++, vượt ngưỡng (app_setting auth.max_failed, mặc định 5) -> LOCKED; ghi audit LOGIN_SUCCESS/LOGIN_FAILED; Session.start(...)
  void logout();                                    // audit LOGOUT; luôn Session.end() kể cả khi audit lỗi; xóa char[]
}
// cardauth (FR-09,12,13)
class CardAuthService {
  Challenge issueChallenge(UUID cardId, Operation op);                       // nonce SecureRandom 16–32B, TTL cấu hình (30–60s); lưu nonce_hash
  CardAuthResult verifyChallenge(UUID challengeId, byte[] payload, byte[] signature); // kiểm: chữ ký, thẻ ACTIVE, key ACTIVE, hạn, used_at (REPLAY_DETECTED), payload khớp; ghi signature_record; trả CARD_AUTHENTICATED có hạn ngắn
  SignatureResult verifyTransactionSignature(UUID cardId, byte[] payload, byte[] signature, UUID transactionId); // FR-13: VERIFIED/REJECTED, lưu payload_hash
}
class CardAuthFlow {   // điều phối CardManager + CardAuthService cho UI/ nghiệp vụ (check-in, thanh toán, bàn giao)
  CardAuthResult authenticate(Operation op, char[] pin);   // đọc thẻ -> tìm card DB -> VERIFY_PIN -> issue -> SIGN_CHALLENGE -> verify; xóa pin sau dùng
  CardAuthResult presenceCheck();                          // CARD_PRESENCE_CHECK (không khẳng định đã xác thực chủ thẻ)
  SignedPayment signTransaction(Operation op, CanonicalPayload payload, char[] pin);   // SIGN_TRANSACTION + verify
}
```

Card layer (module `card`) cung cấp, **core dùng**:

```java
final class CardManager {                            // singleton, polling reader (không chặn EDT)
  static CardManager get();
  List<String> readers();  void refresh();  void select(String reader);  String selectedReader();
  CardState state();  void addListener(CardStateListener l);  void removeListener(CardStateListener l);
  CardService service();                             // thao tác APDU trên reader đã chọn (đồng bộ, gọi từ thread nền)
  SimulatedCardTransport simulator();                // reader ảo "Simulator (phần mềm)" luôn có: insertCard(), removeCard(), reset()
}
class CardService {                                  // đóng gói APDU, kiểm SW, ném AppException (PIN_INVALID kèm retriesLeft / PIN_BLOCKED / CARD_NOT_PRESENT / APPLET_NOT_SUPPORTED ...)
  CardInfo getCardInfo();  byte getCardState();  void verifyPin(char[] pin);  void changePin(char[] newPin);
  void unblockPin(byte[] puk, char[] newPin);  byte[] getPublicKey();  KeyInfo getKeyInfo();
  byte[] signChallenge(byte[] payload);  byte[] signTransaction(byte[] payload);  void resetSession();
  void personalize(UUID cardId, UUID keyId, char[] initialPin, byte[] puk);  void setCardState(int state, byte[] puk);
}
record CardInfo(UUID cardId, int verMajor, int verMinor, int state, int flags, int pinTriesLeft, int pukTriesLeft) {}
record KeyInfo(UUID keyId, int algorithm, int keySizeBits, byte[] fingerprint) {}
```

## 4. Quy ước chung (mọi agent)

- Ngôn ngữ UI & thông báo: **tiếng Việt có dấu**. Mã/ident: tiếng Anh. Mã trạng thái hiển thị nguyên văn (ACTIVE, BLOCKED…).
- Java 17, FlatLaf 3.5.4. File UTF-8. Không thêm thư viện ngoài pom nếu không thật cần (nếu cần: ghi vào báo cáo cuối).
- Bảo mật: không log/in PIN, password, private key, nonce thô; `char[]` cho PIN/mật khẩu và xóa (`Arrays.fill`) ngay sau dùng. SQL chỉ `PreparedStatement`. Tiền: `BigDecimal` / `NUMERIC(18,2)` (payload ký dùng `amount_minor` long = VND đồng), không float/double.
- Mọi service: `Guard.require(...)` trước tiên; lỗi nghiệp vụ ném `AppException(ErrorCode...)` với message tiếng Việt; **không** để SQLException/stack lọt lên UI.
- Thao tác chậm (DB, APDU) không chạy trên EDT: UI dùng `Async.run(...)` (`com.smartresident.ui.util.Async`).
- Không xóa vật lý dữ liệu có lịch sử: chuyển `INACTIVE`/`status`. FK `ON DELETE RESTRICT`.
- Test: JUnit 5. Repository/service test dùng **PostgreSQL nhúng** (zonky) qua `com.smartresident.testsupport.PgTestSupport` (test scope; do core cài): tạo DB tạm, chạy `database/schema.sql` + `seed.sql`.
- **Build song song không đè nhau:** KHÔNG chạy `mvn` mặc định. Mỗi agent biên dịch phần của mình bằng javac trực tiếp:
  ```
  cd desktop
  javac -encoding UTF-8 --release 17 -d <thư-mục-tạm-của-bạn> -cp "$(cat cp.txt)" -sourcepath src/main/java <các file .java của bạn>
  ```
  (javac chỉ kéo thêm file mà code của bạn tham chiếu; lỗi ở file của agent khác mà bạn không tham chiếu thì không ảnh hưởng.) Chạy test: `java -cp "<out>;$(cat cp.txt)" org.junit.platform.console...` hoặc `mvn -q -B -Dbuild.dir=target-<tên-bạn> -Dtest=<Lớp> test` (luôn đặt `-Dbuild.dir` riêng). Thư mục tạm đặt trong `desktop/out-<tên-bạn>/` (đã gitignore).
- Không đụng vào file thuộc chủ sở hữu khác (bảng §2). Cần thay đổi hợp đồng → ghi vào báo cáo cuối, đừng tự sửa.
- Báo cáo cuối của mỗi agent (ngắn): file đã tạo, API công khai quan trọng (chữ ký), điều chưa làm/giả định, cách chạy test.

## 5. UI (module ui-foundation + screens)

Bố cục (Figma / 8.1): cửa sổ 1366×768 (min 1100×680), **Sidebar 220px** (WEST) | **Topbar 56px** (NORTH: tên màn hình, chip Reader, chip DB, user • role) | nội dung `CardLayout` (CENTER, padding 24) | **StatusBar 28px** (SOUTH: "Sẵn sàng", phiên + máy trạm, v1.0 • Card state).

Design tokens (class `com.smartresident.ui.theme.Theme`): Primary `#2563EB`, Success `#16A34A` (nền chip `#DCFCE7`), Warning `#D97706` (`#FEF3C7`), Danger `#DC2626` (`#FEE2E2`), Neutral `#6B7280` (`#F3F4F6`); bg `#F8FAFC`, surface `#FFFFFF`, border `#E2E8F0`, text `#0F172A`, text-secondary `#64748B`, sidebar active nền `#E0E7FF`. Lưới 8px, spacing 4/8/12/16/24/32, bo góc 6, viền 1px. Font Segoe UI (fallback Inter/SansSerif): body 12, label 13, table header 13 bold, section 16 bold, title 20 bold. Không animation phức tạp.

**Icon: Font Awesome Free (SVG)** — tải theo nhu cầu từ `https://raw.githubusercontent.com/FortAwesome/Font-Awesome/6.x/svgs/{solid|regular|brands}/<tên>.svg` về `desktop/src/main/resources/icons/fa/<tên>.svg` bằng `tools/fa-icon.ps1 <tên> [style]` (ui-foundation tạo script). Nạp qua `Icons.get("user", 16)` (FlatSVGIcon + ColorFilter theo trạng thái). Giữ attribution (CC BY 4.0) ở `icons/fa/LICENSE.txt` + README.

Màn hình: mỗi màn là lớp `extends ScreenPanel` trong `com.smartresident.ui.screens`, **tên lớp cố định** (shell nạp bằng reflection; thiếu lớp → panel "Đang xây dựng"):

| Mã | Lớp | Mục sidebar | Quyền hiển thị |
|---|---|---|---|
| UI-02 | `DashboardScreen` | Dashboard | DASHBOARD_VIEW |
| UI-03 | `ResidentScreen` | Cư dân | RESIDENT_VIEW |
| UI-04 | `ApartmentScreen` | Căn hộ | APARTMENT_VIEW |
| UI-05 | `CardScreen` | Thẻ thông minh | CARD_VIEW |
| UI-06 | `CardVerifyScreen` | Xác thực thẻ | CARD_VERIFY |
| UI-07 | `FacilityScreen` | Tiện ích | FACILITY_VIEW |
| UI-08 | `BookingScreen` | Booking / Check-in | FACILITY_VIEW |
| UI-09 | `WalletScreen` | Ví & thanh toán | WALLET_VIEW |
| UI-10 | `ParcelScreen` | Bưu phẩm | PARCEL_VIEW |
| UI-11 | `ServiceRequestScreen` | Yêu cầu dịch vụ | SERVICE_REQUEST_VIEW |
| UI-12/12b | `UserScreen` (tab Người dùng / Ma trận phân quyền) | Người dùng & phân quyền | USER_MANAGE |
| UI-13 | `ReportScreen` | Báo cáo | REPORT_VIEW |
| UI-14 | `AuditScreen` | Audit log | AUDIT_VIEW |
| UI-15 | `SettingsScreen` | Cấu hình | CONFIG_MANAGE |

`ScreenPanel`: `abstract class ScreenPanel extends JPanel { abstract String title(); void onShow() {} }` — `onShow()` gọi mỗi lần chuyển vào màn (nạp lại dữ liệu). Mỗi màn danh sách phải có 4 trạng thái: Loading (spinner/JProgressBar), Empty (empty state), Error (thông báo + mã tham chiếu + Thử lại), Success (toast). Nút không đủ quyền: **ẩn** (`Guard.can(...)`), quyền thật ở service. Lỗi hiển thị bằng `Dialogs.error(parent, AppException)`.

Thành phần dùng chung (`ui.components`): `Buttons` (primary/secondary/danger/text, kèm icon), `StatusBadge`, `KpiCard`, `DataTable` + `PaginationBar`, `SearchBar`, `FormField`, `Toaster`, `Dialogs` (confirm/info/error/reason/PIN), `FormDialog`, `Stepper`, `ReaderChip`, `StateView` (loading/empty/error overlay), `Panels.card()`; tiện ích `ui.util.Async`.

## 6. Tài khoản demo (seed)

`admin / Admin@123`; `manager`, `reception`, `security`, `finance`, `facility` đều `Demo@123`; cư dân `resident01 / Demo@123` (liên kết CD-0001, role RESIDENT, chỉ thấy màn Thẻ của tôi). Reader ảo "Simulator (phần mềm)" chạy được mọi luồng thẻ không cần phần cứng.

## 7. Quyết định đã chốt (mục 14 của đặc tả)

**(v2, xem KEY_MANAGEMENT.md và APDU_SPEC.md)** RSA-2048 RSASSA-PSS/SHA-256 (PSS làm thủ công trên thẻ vì sign() PSS gốc làm sập simulator) cho xác thực thẻ và ký giao dịch (khóa riêng RSA bọc bằng MK thành W_AUTH, chỉ dùng được sau PIN: xác thực thẻ = PIN rồi RSA-PSS; không nằm trong escrow, khôi phục sinh khóa mới); AES-256-GCM cho ảnh và thông tin cư dân; MK/DEK sinh trên thẻ, KEK = PBKDF2-HMAC-SHA256(PIN hoặc PUK); W_recovery = RSA-OAEP(MK) lưu DB. PIN mặc định cấu hình (`card.default_pin`), bắt buộc đổi ở lần đầu; PIN 6–8 số, retry 3; PUK 8–16 số, retry 5. PostgreSQL ≥ 14 (dev/test: embedded 16.4). Ví online, DB là nguồn số dư; public key lưu nội bộ DB (không PKI). Thông tin trên chip: card_id/key reference, ảnh chân dung và thông tin cư dân (mã hóa AES, chỉ đọc được khi có PIN). Nạp tiền ví cần PIN + chữ ký thẻ (operation TOPUP) như thanh toán.
