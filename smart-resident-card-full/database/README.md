# Smart Resident Card — Cơ sở dữ liệu PostgreSQL

Gồm: `schema.sql` (cấu trúc), `seed.sql` (dữ liệu demo), `reset.sql` (xóa sạch để làm lại).
Yêu cầu PostgreSQL ≥ 14 (đã kiểm chứng trên 16.4 nhúng của zonky). Không cần extension (dùng `gen_random_uuid()` có sẵn từ PG13, `sha256()` từ PG11).

## 1. Tạo DB và nạp dữ liệu

```bash
createdb -U postgres -E UTF8 smartresident
psql -v ON_ERROR_STOP=1 -U postgres -d smartresident -f database/schema.sql
psql -v ON_ERROR_STOP=1 -1 -U postgres -d smartresident -f database/seed.sql     # -1: một transaction
```

- `schema.sql` **idempotent** (`IF NOT EXISTS`, `CREATE OR REPLACE`, `DROP TRIGGER IF EXISTS`): chạy lại nhiều lần không lỗi. Nhưng nó **không ALTER** bảng đã tồn tại — khi đổi cấu trúc hãy reset (mục 5).
- `seed.sql` chỉ chạy **một lần trên DB trống** (vừa chạy `schema.sql`). Chạy lần hai sẽ báo vi phạm unique.
- File dùng thân hàm `$$ … $$` và `DO $$ … $$` → khi nạp bằng JDBC (Migrator/`PgTestSupport`) hãy gửi **nguyên nội dung file** bằng `Statement.execute(String)` (pgjdbc tự hiểu dollar-quoting), đừng tách thủ công theo `;`.
- Cấu hình ứng dụng: `desktop/src/main/resources/db.properties` (host/port/db/user/password) — không commit mật khẩu thật.

## 2. Tài khoản demo (seed)

| Username | Mật khẩu | Role | Ghi chú |
|---|---|---|---|
| `admin` | `Admin@123` | ADMIN | Nguyễn Văn A |
| `manager` | `Demo@123` | MANAGER | Lê Hoàng Long |
| `reception` | `Demo@123` | RECEPTION | Phạm Thị Mai |
| `security` | `Demo@123` | SECURITY | Đỗ Văn Sơn |
| `finance` | `Demo@123` | FINANCE | Bùi Thu Trang |
| `facility` | `Demo@123` | FACILITY | Trần Quốc Việt |
| `security03` | `Demo@123` | SECURITY | trạng thái **LOCKED** (để demo "Mở khóa" ở UI-12) |
| `resident01` | `Demo@123` | RESIDENT | liên kết cư dân `CD-0001` (thẻ `SRC-000101`); `must_change_password = false` để demo nhanh. Tài khoản cư dân do hệ thống tạo khi cấp thẻ có mật khẩu tạm và `must_change_password = true` |

Hash là bcrypt thật (jBCrypt 0.4, cost 10, `$2a$10$…`). Role/permission/`role_permission` được **sinh từ `Permission.java`** (44 quyền, 119 cặp role–permission, 7 role gồm `RESIDENT`; `PermissionMatrixTest` + `UserServiceTest.permissionMatrixFromDbMatchesEnum` đối chiếu 0 sai lệch). Quyền v2: `CARD_SELF` (chỉ RESIDENT), `RECOVERY_REQUEST` (ADMIN/MANAGER/RECEPTION), `RECOVERY_APPROVE`/`RECOVERY_EXECUTE`/`RECOVERY_KEY_MANAGE` (chỉ ADMIN).

Dữ liệu demo (tiếng Việt, thời gian tương đối theo `CURRENT_DATE` nên dashboard luôn có "hôm nay"): 3 tòa, 16 căn hộ, 22 cư dân, 12 thẻ (8 ACTIVE, 1 BLOCKED `SRC-000087`, 1 REVOKED `SRC-000064`, 1 PENDING `SRC-000150`, 1 PERSONALIZATION_FAILED), 14 khóa công khai, 6 tiện ích + 61 khung giờ, 16 booking (BK-0405…BK-0422, gồm BK-0412…0415 như Figma), 9 ví + 24 giao dịch (ví `W-000101` = 2,350,000 ₫ với TX-20931 +500,000, TX-20932 −120,000, TX-20934 −30,000, TX-20935 REVERSAL +30,000…), 8 bưu phẩm (BP-0208…0215), 7 yêu cầu dịch vụ (SR-0281…0303) + lịch sử, 18 dòng audit, 21 dòng `app_setting`.

> **Thẻ seed là thẻ "giả"**: public key là cặp RSA-2048 sinh thật (SPKI DER + fingerprint đúng) nhưng **private key đã bị hủy** → thẻ seed không ký được challenge; chữ ký trong `signature_record` của seed chỉ là placeholder. Để thử luồng thẻ thật hãy cấp thẻ mới bằng wizard "Phát hành thẻ" + reader Simulator.
> Mỗi cư dân chỉ có tối đa một thẻ "đang sống" (PREPARING/PENDING/ACTIVE/BLOCKED) — muốn cấp thẻ mới cho người đã có thẻ ACTIVE phải thu hồi thẻ cũ (REVOKED) trước.

## 3. Danh sách bảng (33 bảng + 1 view)

| Nhóm | Bảng | Ghi chú chính |
|---|---|---|
| Security | `app_user`, `app_role`, `permission`, `user_role`, `role_permission` | `user_role` n-n (UI dùng 1 role chính) |
| Security | `user_role_history`, `user_session`, `app_setting`, `signature_record` | lịch sử gán role (bất biến), phiên đăng nhập, cấu hình UI-15, bằng chứng chữ ký |
| Resident | `building`, `apartment`, `resident`, `resident_photo` | `resident_photo`: ảnh đầy đủ (BYTEA ≤ 5 MB) + bản 64×64 xám JPEG ghi lên thẻ (`card_data` ≤ 3072 B) + dấu đã ghi lên thẻ nào/khi nào; PK = `resident_id`. Nâng cấp DB cũ: `psql -f database/resident_photo.sql` (ứng dụng cũng tự tạo bảng khi lưu ảnh đầu tiên) |
| Card | `resident_card`, `card_key`, `card_challenge`, `card_status_history` | lịch sử vòng đời thẻ (bất biến); `resident_card.pin_changed_at` NULL = chưa đổi PIN mặc định |
| Recovery (v2) | `recovery_key`, `card_key_escrow`, `card_data_backup`, `recovery_request` | khóa Recovery (chỉ public key, private ở kho PKCS12), ký quỹ `w_recovery`(256 B)/`w_dek`(60 B) theo thẻ, bản sao bản mã dữ liệu thẻ, yêu cầu khôi phục maker-checker (mã `RR-0001`). Xem `docs/KEY_MANAGEMENT.md` |
| Facility | `facility`, `facility_slot`, `facility_booking`, `facility_usage` | |
| Wallet | `wallet_account`, `wallet_transaction` | ledger bất biến |
| Parcel | `parcel`, `parcel_authorization`, `parcel_handover` | |
| Service | `service_request`, `service_request_history` | lịch sử bất biến |
| Audit | `audit_log` | bất biến |
| View | `v_wallet_reconciliation` | `wallet_id, balance, ledger_sum, diff` (+ `wallet_code, resident_id, currency, status`); đối soát: **diff phải = 0** |

Quy ước chung: PK UUID `DEFAULT gen_random_uuid()` (trừ `audit_log.audit_id` và các bảng history là BIGSERIAL); `created_at/updated_at` (`updated_at` tự cập nhật bằng trigger); tiền `NUMERIC(18,2)`; mọi FK `ON DELETE RESTRICT`; thời gian `timestamptz`.

### Mã hiển thị (UNIQUE) và cách sinh

| Cột | Dạng | Sinh bởi |
|---|---|---|
| `resident.resident_code` | `CD-0001` | DEFAULT `next_resident_code()` |
| `resident_card.card_number` | `SRC-000101` | DEFAULT `next_card_number()` |
| `card_key.key_label` | `K-01`, `K-02`… (theo từng thẻ) | trigger `trg_card_key_label` nếu INSERT không truyền |
| `wallet_account.wallet_code` | `W-000101` | DEFAULT `next_wallet_code()` |
| `wallet_transaction.tx_code` | `TX-20931` | DEFAULT `next_tx_code()` |
| `facility_booking.booking_code` | `BK-0412` | DEFAULT `next_booking_code()` |
| `parcel.parcel_code` | `BP-0211` | DEFAULT `next_parcel_code()` |
| `service_request.request_code` | `SR-0301` | DEFAULT `next_request_code()` |
| `facility.facility_code` | `TI-01` | nhập tay (UNIQUE) |

Sequence được `setval` theo dữ liệu seed nên mã mới tiếp nối (CD-0023, SRC-000152, BK-0423, TX-20938…). Lưu ý: UI Figma ghi `YC-xxxx` cho yêu cầu dịch vụ, còn DB theo yêu cầu dùng `SR-xxxx`.

## 4. Enum trạng thái (CHECK constraint)

| Bảng.cột | Giá trị |
|---|---|
| `app_user.status` | ACTIVE, DISABLED, LOCKED |
| `app_role.role_code` | ADMIN, MANAGER, RECEPTION, SECURITY, FINANCE, FACILITY, RESIDENT (khớp enum `Role`) |
| `building.status`, `apartment.status` | ACTIVE, INACTIVE |
| `resident.status` | ACTIVE, INACTIVE, SUSPENDED |
| `resident.relation` | text tự do (gợi ý CHU_HO, THANH_VIEN, NGUOI_THUE, KHAC) |
| `resident_card.status` | PREPARING, PENDING, ACTIVE, BLOCKED, REVOKED, PERSONALIZATION_FAILED |
| `resident_card.block_reason` | LOST, STOLEN, DAMAGED, EXPIRED, OTHER |
| `card_key.status` | GENERATED, REGISTERED, ACTIVE, REVOKED, EXPIRED |
| `card_key.algorithm` | mặc định `RSA2048-PSS-SHA256` (RSASSA-PSS, SHA-256, salt 32 B; khớp `card.algorithm_profile`) |
| `recovery_key.status` | ACTIVE (tối đa 1), RETIRED, REVOKED |
| `card_key_escrow.status` | ACTIVE (tối đa 1/thẻ), SUPERSEDED, CONSUMED |
| `card_data_backup.obj_type` | 1 = thông tin cư dân, 2 = ảnh |
| `recovery_request.status` | REQUESTED, APPROVED, REJECTED, EXECUTED, CANCELLED (hết hạn = CANCELLED do hệ thống, `cancelled_by` NULL) |
| `card_challenge.operation`, `signature_record.operation` | chuỗi `[A-Z_]+`; dùng CARD_AUTH, CARD_PRESENCE, PAYMENT, PARCEL_HANDOVER, FACILITY_CHECKIN, FACILITY_CHECKOUT, TOPUP |
| `card_challenge.result` | text tự do (CARD_AUTHENTICATED, CARD_PRESENCE_CHECK, SIGNATURE_INVALID, EXPIRED, REPLAY_DETECTED, CARD_BLOCKED, CANCELLED…) |
| `signature_record.verify_status` | VERIFIED, REJECTED, ERROR |
| `user_role_history.action` | GRANTED, REVOKED |
| `facility.status` | ACTIVE, INACTIVE, MAINTENANCE (Figma có "BẢO TRÌ") |
| `facility.fee_unit` | PER_USE, PER_HOUR |
| `facility_slot.status` | ACTIVE, INACTIVE |
| `facility_booking.status` | PENDING, CONFIRMED, CANCELLED, COMPLETED, NO_SHOW |
| `wallet_account.status` | ACTIVE, SUSPENDED, CLOSED |
| `wallet_transaction.type` | TOPUP, PAYMENT, REVERSAL |
| `wallet_transaction.direction` | CREDIT, DEBIT (TOPUP⇒CREDIT, PAYMENT⇒DEBIT, REVERSAL tùy) |
| `wallet_transaction.status` | PENDING, APPROVED, DECLINED, REJECTED, REVERSED, CANCELLED |
| `parcel.status` | RECEIVED, DELIVERED, NEEDS_REVIEW, RETURNED |
| `parcel_authorization.status` | ACTIVE, REVOKED, EXPIRED |
| `parcel_handover.result` | SUCCESS, REJECTED (lưu attempt), UNDONE (hoàn tác) |
| `service_request.priority` | LOW, NORMAL, HIGH, URGENT |
| `service_request.status` (+ history) | NEW, ASSIGNED, IN_PROGRESS, RESOLVED, CLOSED |
| `service_request.category` | text tự do (gợi ý REPAIR, CLEANING, SUPPORT, SECURITY, OTHER) |
| `audit_log.outcome` | SUCCESS, DENIED, FAILURE |

## 5. Ràng buộc / quy tắc quan trọng cho code nghiệp vụ

- **Ledger bất biến**: trigger chặn `UPDATE/DELETE` trên `wallet_transaction`, `audit_log`, `service_request_history`, `card_status_history`, `user_role_history` (lỗi SQLSTATE `23001`). Sai sót ví xử lý bằng giao dịch `REVERSAL` (bắt buộc `reverses_transaction_id`, mỗi giao dịch chỉ đảo một lần). → Phải INSERT giao dịch ở **trạng thái cuối** (APPROVED/DECLINED/REJECTED…), không INSERT PENDING rồi UPDATE. `TRUNCATE` không bị chặn (thao tác quản trị); trong test có thể dọn bằng `DROP SCHEMA` hoặc `SET session_replication_role = replica` (superuser).
- **Số dư ví**: `wallet_account.balance` (CHECK ≥ 0) là nguồn số dư. Trong cùng một DB transaction: `SELECT … FROM wallet_account WHERE wallet_id=? FOR UPDATE` → kiểm tra → INSERT `wallet_transaction` (+ `balance_after`) → UPDATE `balance`. `wallet_transaction.ledger_delta` là cột sinh: `+amount` (CREDIT) / `−amount` (DEBIT) chỉ khi status ∈ {APPROVED, REVERSED}, ngược lại 0 (DECLINED/REJECTED/PENDING/CANCELLED không đổi số dư). Dòng REVERSAL (CREDIT hoặc DEBIT đối ứng) nên có status `REVERSED` (khớp Figma) hoặc `APPROVED` — cả hai đều được tính vào sổ. `v_wallet_reconciliation.diff` phải bằng 0.
- **Idempotency**: `wallet_transaction.idempotency_key` UNIQUE; trùng ⇒ SQLSTATE 23505 ⇒ trả kết quả cũ.
- **Chữ ký ↔ giao dịch**: `signature_record.transaction_id` là UUID nghiệp vụ **không có FK** (sinh trước khi có bản ghi); `wallet_transaction.signature_id` / `facility_usage.signature_id` / `parcel_handover.signature_id` là FK tới `signature_record`. Thứ tự: INSERT signature_record → INSERT bản ghi nghiệp vụ.
- **Thẻ**: partial unique `uq_resident_card_one_live` (1 thẻ sống/cư dân) và `uq_card_key_one_active` (1 key ACTIVE/thẻ). `card_key.public_key` = X.509 SPKI DER; `fingerprint` = hex thường (64 ký tự) của SHA-256 trên 259 byte thô `modulus‖exponent` (UNIQUE — không tái sử dụng khóa); `card_challenge.nonce_hash` = BYTEA SHA-256(nonce). Khi khóa/thu hồi thẻ nên ghi `card_status_history` và đặt `card_key.status='REVOKED'`.
- **Phí tiện ích khi check-in**: `facility_usage.fee_charged NUMERIC(18,2) NOT NULL DEFAULT 0` (CHECK ≥ 0; 0 = miễn phí) và `facility_usage.wallet_transaction_id` (FK `wallet_transaction`, NULL nếu miễn phí) thêm bằng `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` sau bảng ví trong `schema.sql` (idempotent, nâng cấp DB cũ). Bút toán là `wallet_transaction` type `PAYMENT`/`DEBIT`/`APPROVED`, `merchant_ref` = mã tiện ích, `reference_id` = `USAGE-<usage_id>`, `idempotency_key` = `FACFEE-<signature_id>`, `note` = `Phí sử dụng tiện ích <tên>`. Unique `uq_usage_signature` (một chữ ký chỉ cho một lượt) và `uq_usage_wallet_tx` chống trừ phí hai lần. `usage_id` = `transaction_id` trong payload đã ký. Trong cùng DB transaction: khóa ví → kiểm số dư → INSERT ledger → UPDATE balance → INSERT `facility_usage`; thiếu số dư thì không ghi gì (không có dòng DECLINED, không nợ).
- **Booking**: không có ràng buộc DB cho sức chứa (cần tổng theo khoảng thời gian). Trong transaction đặt lịch: `SELECT … FROM facility WHERE facility_id=? FOR UPDATE` rồi dùng hàm `facility_booked_people(facility_id, start, end)` (đếm PENDING/CONFIRMED chồng lấn) để chống đặt vượt sức chứa. `facility_usage`: 1 lượt/booking, và mỗi cư dân chỉ một lượt đang mở (chưa check-out) mỗi tiện ích; override cần `override_reason`.
- **Bưu phẩm**: `parcel_handover` có partial unique `result='SUCCESS'` ⇒ mỗi parcel một bàn giao thành công; hoàn tác = đổi `result='UNDONE'` (kèm `undone_at`, `undo_reason`), sau đó mới bàn giao lại được. Lần thử bị từ chối lưu `result='REJECTED'`.
- **Tài khoản RESIDENT**: `app_user.resident_id` (FK `resident`, UNIQUE khi không NULL) + `must_change_password`. `Guard.require` từ chối mọi thao tác (`PASSWORD_CHANGE_REQUIRED`) tới khi `AuthService.changePassword`. Vai trò RESIDENT chỉ cấp qua `ResidentAccountService.ensureResidentAccount` (khi cấp thẻ), không qua màn quản lý user.
- **Khôi phục khóa**: `uq_recovery_key_one_active` (1 khóa Recovery ACTIVE), `uq_escrow_one_active` (1 ký quỹ ACTIVE/thẻ), `uq_recovery_request_open` (1 yêu cầu mở/thẻ); `CHECK approved_by <> requested_by` (maker-checker ở mức DB). Backend không lưu PIN/PUK/MK/DEK/private key — chỉ bản mã và public key.
- **Không xóa vật lý** dữ liệu có lịch sử (FK RESTRICT) — chuyển `INACTIVE`/`DISABLED`.
- Không lưu PIN/PUK/private key/password rõ/nonce rõ; `audit_log.details` (JSONB) không được chứa chúng.

## 6. Reset / làm lại

```bash
psql -v ON_ERROR_STOP=1 -U postgres -d smartresident -f database/reset.sql      # DROP SCHEMA public CASCADE; CREATE SCHEMA public
psql -v ON_ERROR_STOP=1 -U postgres -d smartresident -f database/schema.sql
psql -v ON_ERROR_STOP=1 -1 -U postgres -d smartresident -f database/seed.sql
```
Hoặc `dropdb smartresident && createdb -E UTF8 smartresident` rồi nạp lại hai file. **Cẩn thận: reset xóa toàn bộ dữ liệu.**

## 7. Kiểm chứng đã chạy (PostgreSQL nhúng 16.4)

`schema.sql` (có các lệnh `ALTER TABLE … ADD COLUMN IF NOT EXISTS` nâng cấp DB tạo trước v2) chạy 2 lần liên tiếp không lỗi (và chạy lại sau khi có seed); `seed.sql` chạy sạch (cả khi bọc trong một transaction); chu trình reset → schema → seed lặp 2 lần OK; `v_wallet_reconciliation`: 9 ví, diff = 0 hết; ma trận role–permission trong DB trùng `Permission.java`; bcrypt xác thực đúng mật khẩu demo; UPDATE/DELETE trên ledger/audit/history bị chặn; các vi phạm unique/check/FK (trùng username/resident_code/idempotency_key/fingerprint, 2 thẻ sống, 2 key ACTIVE, số dư âm, sức chứa ≤ 0, giờ đóng ≤ giờ mở, booking end ≤ start, bàn giao thành công lần hai, đảo giao dịch hai lần, xóa cư dân đang có thẻ…) đều bị từ chối đúng.
