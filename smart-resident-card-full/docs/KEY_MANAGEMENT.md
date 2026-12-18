# Thiết kế khóa, xác thực và khôi phục — Smart Resident Card v2

Hợp đồng byte-level: `docs/APDU_SPEC.md`. Bằng chứng khả thi: `tools/capability-probe/` (chạy trên Oracle Java Card Simulator v26.0, converter `-target 3.2.0`).

## 1. Kiến trúc phân cấp khóa

```
PIN ──PBKDF2(salt_pin, kdfIter)──► KEK_PIN ─┐ GCM            ┌─► W_PIN  (trên thẻ)
PUK ──PBKDF2(salt_puk, kdfIter)──► KEK_PUK ─┤ bọc MK ────────┼─► W_PUK  (trên thẻ)
RecoveryPub ── RSA-OAEP ───────────────────┘                └─► W_recovery (thẻ + backend)
MK (AES-256, sinh trên thẻ) ──GCM bọc──► W_DEK (thẻ + backend)
DEK (AES-256, sinh trên thẻ) ──AES-256-GCM theo khối 192 B──► ảnh + thông tin cư dân (thẻ + bản sao bản mã ở backend)
MK ──GCM bọc (AAD "SRC.AUTH")──► W_AUTH = khóa riêng RSA-2048 xác thực (chỉ trên thẻ, KHÔNG vào escrow/W_recovery, KHÔNG xuất)

Nhập PIN ► VERIFY_PIN: KEK_PIN mở W_PIN → MK; MK mở W_DEK → DEK và mở W_AUTH → khóa riêng RSA nạp vào đối tượng transient (RAM)
        ► SIGN_CHALLENGE / SIGN_TRANSACTION: RSASSA-PSS ký bằng khóa transient; hết phiên PIN (reset, rút thẻ, PIN sai, khóa) thì xóa khóa khỏi RAM
```

Khóa RSA xác thực **không còn độc lập với PIN**: trên thẻ nó chỉ tồn tại dạng đã bọc bằng `MK` (`W_AUTH` = `iv[12] ‖ AES-256-GCM(MK, P‖Q‖DP1‖DQ1‖PQ: 5 × 128 B) ‖ tag[16]` = 668 B, AAD ASCII `SRC.AUTH`; khóa rõ bị xóa sau `PERSONALIZE`), và chỉ dùng được sau khi nhập đúng PIN. Thứ tự xác thực thẻ là **PIN rồi RSA-PSS**.

| Khóa | Sinh ở | Lưu ở | Bảo vệ bởi |
|---|---|---|---|
| RSA xác thực (private) | thẻ (khi `PERSONALIZE`/`PERSONALIZE_RESTORE`) | thẻ (EEPROM) dạng `W_AUTH` (bọc bằng MK); bản rõ chỉ ở RAM transient trong phiên PIN | MK (tức PIN/PUK) + phần cứng thẻ; mọi lệnh ký (`SIGN_CHALLENGE`, `SIGN_TRANSACTION`) cần PIN đã xác thực (chưa: SW 6982). Không có lệnh xuất; **không** nằm trong escrow/`W_recovery`, nên mất thẻ = thu hồi khóa, **khôi phục sinh khóa RSA MỚI** trên thẻ mới (bọc bằng MK khôi phục) |
| MK | thẻ (`SecureRandom`) | `W_PIN`, `W_PUK`, `W_recovery` | PIN, PUK, khóa Recovery; MK lại bọc `DEK` và khóa riêng RSA |
| DEK | thẻ | `W_DEK` (thẻ + backend) | MK |
| Khóa Recovery (RSA-2048) | backend | private: PKCS12 KeyStore riêng + mật khẩu riêng; public: DB + nạp vào thẻ lúc cấp | giả lập HSM (xem §7) |
| Khóa vận chuyển (RSA-2048) | thẻ **mới** lúc khôi phục | thẻ, xóa sau khi nhập | dùng một lần, chỉ để chuyển MK |

Quy tắc: đổi PIN / mở khóa bằng PUK chỉ ghi lại `W_PIN` (+ salt mới); `MK`, `DEK`, `W_AUTH` (khóa RSA), dữ liệu mã hóa **không đổi** và không phải mã hóa lại. `UNBLOCK_PIN` còn giải `W_AUTH` một lần để kiểm toàn vẹn (tag GCM sai: 6F00) rồi kết thúc phiên; phải `VERIFY_PIN` bằng PIN mới trước khi ký.

## 2. Bốn nhóm cơ chế (xác thực thẻ nay phụ thuộc PIN)

| Nhóm | Cơ chế | Chứng minh điều gì |
|---|---|---|
| Xác thực **thẻ** | **PIN rồi** RSA-PSS challenge–response, nonce một lần do backend cấp (`card_challenge`, TTL, `used_at`); PIN mở khóa riêng RSA (`W_AUTH`), `SIGN_CHALLENGE` vẫn dùng được khi còn `PIN_MUST_CHANGE` | thẻ vật lý đúng là thẻ đã đăng ký (khóa riêng nằm trên thẻ) và người cầm biết PIN |
| Xác thực **chủ thẻ** | PIN (retry 3) | người cầm thẻ biết PIN; mở `MK`/`DEK`/khóa RSA; `SIGN_TRANSACTION` (giao dịch) cần PIN và đã đổi PIN mặc định |
| Mã hóa dữ liệu | AES-256-GCM theo khối, khóa `DEK` | dữ liệu trên thẻ bí mật + toàn vẹn |
| Khôi phục khóa | PUK (quên PIN) / Recovery Key (mất thẻ) | không mất khả năng giải mã dữ liệu cũ |

Chống replay: nonce 32 B từ backend, chỉ lưu hash, gắn `challenge_id` + `card_id` + `key_id` vào payload ký, dùng một lần (`SELECT … FOR UPDATE`), hết hạn theo TTL; RSA-PSS có salt ngẫu nhiên nên cùng payload cho chữ ký khác nhau.

## 3. Đánh giá khả năng trên Java Card 3.2 / Simulator v26.0 (đã chạy thử)

| Thuật toán | Kết quả | Quyết định |
|---|---|---|
| AES-256-GCM (`AEADCipher`), kiểm tag, phát hiện sửa bản mã/tag | **chạy**, khớp Java `AES/GCM/NoPadding` | dùng |
| AES-256 ECB/CBC kiểu cũ `ALG_AES_BLOCK_256_*` | **không có** (`NO_SUCH_ALGORITHM`); kiểu mới `getInstance(CIPHER_AES_*, PAD_NOPAD)` chạy | không dùng ECB/CBC |
| RSA-PSS gốc `ALG_RSA_SHA_256_PKCS1_PSS` | `init` được nhưng `sign()` **làm sập jcsw** (3 cách gọi) | tự dựng EMSA-PSS + `ALG_RSA_NOPAD`; Java `RSASSA-PSS` xác minh đúng (salt 32) |
| RSA-OAEP SHA-1 / SHA-256 mã hóa bằng public key do host nạp | **chạy**, Java giải mã khớp | dùng SHA-256 |
| HMAC-SHA256 + PBKDF2 trên thẻ | **chạy**, khớp `PBKDF2WithHmacSHA256` (100/1000/4000 vòng) | dùng cho KEK |
| Argon2id | **không khả thi**: thuật toán cần ≥ 19 MiB RAM làm việc (OWASP tối thiểu); Java Card không có API Argon2; simulator chỉ có ~5,4 KB RAM tạm và 32 KB EEPROM báo cáo; dùng EEPROM làm bộ nhớ làm việc vừa quá nhỏ vừa mòn bộ nhớ | không dùng trên thẻ |
| Argon2id tính ở desktop rồi gửi khóa xuống | khả thi (BouncyCastle ~0,11 s với m=64 MiB, t=3, p=1) | **đã được cân nhắc, không chọn**: bạn chọn PBKDF2 trên thẻ để PIN chỉ rời máy tính dưới dạng APDU như hiện nay và thẻ tự dẫn xuất |

### Phân tích dò PIN ngoại tuyến (offline)

- **Tấn công trực tuyến** qua APDU: bị chặn bởi bộ đếm `OwnerPIN` (3 lần) và PUK (5 lần); không có đường ký nào không qua PIN (kể cả `SIGN_CHALLENGE`).
- **Tấn công ngoại tuyến**: ai đó đọc được EEPROM (salt, `W_PIN`, verifier) thử mọi PIN. Chi phí mỗi lần đoán = một lần PBKDF2 `kdfIter` vòng.
- PBKDF2 **không tốn RAM** nên GPU tăng tốc rất mạnh. Ước lượng bậc độ lớn: một GPU hiện đại tính ~10⁹–3·10⁹ vòng HMAC-SHA256 mỗi giây. Với `kdfIter = 50 000`: ~2·10⁴–6·10⁴ đoán/s ⇒ PIN 6 chữ số (10⁶) hết ~20–60 giây, 8 chữ số (10⁸) ~0,5–1,5 giờ; PUK 8 chữ số tương tự PIN 8 chữ số, PUK 12 chữ số ≈ 10⁴ lần lâu hơn. (Ước lượng, chưa đo trên GPU.)
- **Hệ quả của việc bọc khóa RSA bằng MK**: dò PIN ngoại tuyến nay bảo vệ luôn cả khóa riêng RSA xác thực, không chỉ dữ liệu. Kẻ dump được EEPROM và đoán ra PIN mở được `MK` → `W_AUTH` → khóa riêng và có thể giả mạo thẻ (ký challenge/giao dịch) ở bất kỳ đầu đọc nào. Mức bảo vệ của khóa RSA vì vậy bằng mức bảo vệ của PIN (khóa vẫn không thể đọc ra qua APDU, nhưng không còn là bí mật độc lập với PIN). Khắc phục: phát hiện thẻ bị lộ → thu hồi khóa trong DB (`card_key` REVOKED) và cấp lại.
- Kết luận: KDF chỉ làm chậm; **PIN số ngắn không bao giờ an toàn trước kẻ dump được EEPROM**. Bảo vệ thật nằm ở (1) phần cứng thẻ chống đọc EEPROM, (2) bộ đếm PIN, (3) PIN dài hơn, (4) PUK dài (ở đây 8–16 chữ số, cấp 12 chữ số). Không hạ `kdfIter` để chạy demo: `kdfIter` mặc định (`card.kdf_iterations`, 50 000) là giá trị tham chiếu; **test tự động** truyền `kdfIter` nhỏ (1 000) qua tham số `PERSONALIZE` cho nhanh — đó là tham số có chủ đích, applet chấp nhận 1 000–65 535, desktop từ chối cấp thẻ production nếu cấu hình thấp hơn `card.kdf_iterations_min`.
- Khuyến nghị tăng cường (chưa bắt buộc): nâng độ dài PIN tối thiểu lên 8 (`card.pin_min_len`), calibrate `kdfIter` trên thẻ thật (mục tiêu 0,5–2 s mỗi lần nhập PIN).
- PIN mặc định là **hằng số công khai** (`card.default_pin`): thẻ vừa cấp có `MK` bọc bằng KEK từ PIN công khai, nên ai có thẻ + dump EEPROM đọc được dữ liệu trước khi cư dân đổi PIN. Giảm thiểu: applet chặn đọc dữ liệu và ký giao dịch qua APDU khi `PIN_MUST_CHANGE`; cư dân phải đổi PIN ngay lần đăng nhập đầu.

## 4. Dữ liệu ở backend (PostgreSQL)

Backend = tầng dịch vụ của ứng dụng desktop + PostgreSQL (không có server riêng).

| Bảng | Nội dung |
|---|---|
| `card_key` (đã có) | `card_id`, `public_key` (SPKI), `algorithm` = `RSA2048-PSS-SHA256`, fingerprint |
| `recovery_key` | `recovery_key_id`, `alias`, `public_key` (SPKI), `fingerprint`, `status` (`ACTIVE`/`RETIRED`/`REVOKED`), `created_at`, `retired_at`, `created_by` |
| `card_key_escrow` | `card_id`, `recovery_key_id`, `w_recovery` (256 B), `w_dek` (60 B), `status` (`ACTIVE`/`SUPERSEDED`/`CONSUMED`), `created_at` |
| `card_data_backup` | `card_id`, `obj_type` (1 info/2 ảnh), `len`, `tag8`, `raw` (bản mã nguyên văn từ `OBJ_RAW_READ`), `updated_at` |
| `recovery_request` | `request_id`, `card_id`, `resident_id`, `reason`, `status` (`REQUESTED`/`APPROVED`/`REJECTED`/`EXECUTED`/`CANCELLED`), `identity_verified` + `identity_note`, `requested_by`, `approved_by`, `approved_at`, `executed_by`, `executed_at`, `new_card_id`, `reject_reason` |
| `app_user.resident_id` | liên kết tài khoản RESIDENT với cư dân; `must_change_password` |
| `resident_card.pin_changed_at` | `NULL` = chưa đổi PIN mặc định |

Backend **không bao giờ** lưu PIN, PUK, `MK`, `DEK`, private key RSA xác thực. Cột plaintext hiện có của `resident`/`resident_photo` giữ nguyên để quản trị; `card_data_backup` chỉ giữ bản mã. Lưu ý thiết kế: vì DB vẫn có plaintext nên khôi phục `MK` không phải đường duy nhất lấy lại dữ liệu; nó bảo đảm **tính liên tục của khóa** và khôi phục chính xác bản mã đã cấp.

## 5. Mất thẻ — phê duyệt, nhật ký, phân quyền

Quyền mới (đặt trong `Permission`): `CARD_SELF` (RESIDENT: xem thẻ của mình, đổi PIN), `RECOVERY_REQUEST` (RECEPTION, MANAGER, ADMIN), `RECOVERY_APPROVE` (chỉ ADMIN), `RECOVERY_EXECUTE` (chỉ ADMIN), `RECOVERY_KEY_MANAGE` (chỉ ADMIN).
Luồng: nhân viên tạo yêu cầu kèm xác minh danh tính (`identity_verified`, ghi chú) → ADMIN **khác người yêu cầu** phê duyệt/từ chối → ADMIN thực hiện: nhập mật khẩu KeyStore, cắm thẻ mới BLANK, Recovery Service giải `W_recovery`, chuyển MK (OAEP vào khóa vận chuyển của thẻ mới), ghi lại bản mã dữ liệu, đăng ký khóa RSA mới, thu hồi thẻ cũ. Mọi bước ghi `audit_log` (không chứa PIN/PUK/MK/DEK/mật khẩu). `MK` chỉ tồn tại trong RAM của Recovery Service lúc thực hiện và được xóa (`Arrays.fill`) ngay sau đó.

## 6. Vòng đời khóa Recovery

`generate` (tạo cặp, lưu private vào KeyStore PKCS12, public vào `recovery_key`) → `ACTIVE`; mỗi thẻ cấp mới dùng khóa ACTIVE. `rotate`: tạo khóa mới; Recovery Service (cần mật khẩu KeyStore cũ) giải từng `w_recovery` bằng khóa cũ và mã hóa lại bằng khóa mới (không cần thẻ); khóa cũ → `RETIRED`. `revoke`: khóa `REVOKED` không còn dùng để khôi phục; các thẻ còn dùng nó cần rotate.

## 7. Giới hạn bảo mật của bản đồ án (phải ghi rõ khi báo cáo)

- KeyStore PKCS12 giả lập HSM: khóa Recovery nằm trên đĩa máy desktop, bảo vệ bằng mật khẩu — **không** có ranh giới phần cứng, không có dual-control trong KeyStore; sản xuất cần HSM/KMS có M-of-N.
- APDU không secure messaging: PIN/PUK lộ cho kẻ nghe lén reader.
- `SimulatedCardTransport` lưu trong `~/.smartresident/sim-card.bin` chỉ `W_AUTH` (khóa RSA đã bọc bằng MK, như thẻ thật) cùng salt/verifier/`W_*`/bản mã dữ liệu; tệp không chứa khóa RSA ở dạng rõ nhưng vẫn không phải kho khóa an toàn (PIN số ngắn dò ngoại tuyến được; khóa vận chuyển tạm của restore còn ở dạng rõ trong tệp tới khi `PERSONALIZE_RESTORE`).
- `kdfIter` mặc định chưa hiệu chỉnh cho thẻ thật; Java Card thật có thể chậm hơn simulator hàng chục lần.
- Khóa vận chuyển và `mkT` chỉ bảo vệ MK trên đường truyền, không bảo vệ khỏi host độc hại đã chiếm Recovery Service.
