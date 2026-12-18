# APDU Spec v2 — Desktop ↔ Applet (hợp đồng giữa applet, lớp thẻ desktop và simulator phần mềm)

Tài liệu này là **nguồn chuẩn duy nhất** cho applet (`applet/`), `com.smartresident.card` (`Apdu`, `CardService`, `SimulatedCardTransport`) và test (`tools/sim-test`, `SimulatedCardTest`). Thiết kế khóa, mô hình đe dọa và quy trình Recovery: `docs/KEY_MANAGEMENT.md`. Mọi mục dưới đây đã được kiểm chứng khả thi trên Oracle Java Card Simulator v26.0 (Java Card 3.2) ở `tools/capability-probe/`, trừ những chỗ ghi **[cần kiểm chứng khi cài]**.

- AID `F0 53 52 43 41 52 44 01` · CLA `0xB0` · P1/P2 mặc định `00` · short APDU (Lc ≤ 255) · phản hồi `[Data] SW1 SW2`.
- Phiên bản applet: `verMajor=2, verMinor=0`. **Không tương thích v1**: phải nạp lại CAP và cấp lại thẻ.
- **Khóa RSA xác thực gắn với PIN (quyết định thiết kế của chủ dự án):** private key RSA-2048 trên thẻ được bọc bằng `MK` (`W_AUTH`) và chỉ được giải ra RAM sau khi `PIN → KEK_PIN → MK` thành công; vì vậy thứ tự dùng là **PIN trước, ký RSA sau** và `SIGN_CHALLENGE` cũng cần phiên PIN. Wire format của mọi INS giữ nguyên; chỉ thêm quy tắc `6982` cho `SIGN_CHALLENGE` và `W_AUTH` nội bộ (không có APDU nào đọc/ghi `W_AUTH`).
- UUID (card_id, key_id) = 16 byte big-endian. `u16` = 2 byte big-endian, so sánh không dấu.
- Trạng thái thẻ: `00` BLANK · `01` INITIALIZED · `02` ACTIVE · `03` BLOCKED. Cờ (flags): bit0 `PIN_MUST_CHANGE`, bit1 `ESCROW_PRESENT` (đã có `W_recovery`).

## 1. Thuật toán (đã chốt)

| Việc | Thuật toán | Ghi chú |
|---|---|---|
| Xác thực thẻ | **RSA-2048 CRT, RSASSA-PSS** (SHA-256, MGF1-SHA-256, salt 32 B, emBits 2047), chữ ký 256 B | Sinh khóa trên thẻ, không xuất private key; private key lưu dạng `W_AUTH` (bọc bằng `MK`), chỉ dùng được trong phiên PIN (nạp vào khóa RSA CRT **transient**). Mã thuật toán trong `GET_KEY_INFO` = `0x03`. Java Card `ALG_RSA_SHA_256_PKCS1_PSS` làm sập simulator ở `sign()` nên thẻ **tự dựng EMSA-PSS** rồi ký bằng `Cipher.ALG_RSA_NOPAD`; Java `RSASSA-PSS` xác minh đúng. |
| Mã hóa dữ liệu, bọc khóa (kể cả `W_AUTH`) | **AES-256-GCM** (`AEADCipher.CIPHER_AES_GCM`), IV 12 B, tag 16 B | Khóa `KeyBuilder.LENGTH_AES_256`. Hằng cũ `ALG_AES_BLOCK_256_*` không chạy trên simulator (NO_SUCH_ALGORITHM): chỉ dùng `Cipher.getInstance(CIPHER_*, PAD_*)`. |
| Dẫn xuất KEK từ PIN/PUK | **PBKDF2-HMAC-SHA256 chạy trên thẻ**, dkLen 32 (đúng 1 block), salt 16 B, số vòng `kdfIter` (u16 lưu trên thẻ) | Argon2id không khả thi trên Java Card (xem KEY_MANAGEMENT.md §3). `HMACKey` + `Signature.ALG_HMAC_SHA_256`; khớp `PBKDF2WithHmacSHA256` của Java. |
| Bọc MK cho Recovery | **RSA-OAEP SHA-256, MGF1-SHA-256**, nhãn rỗng | `Cipher.getInstance(CIPHER_RSA, PAD_PKCS1_OAEP_SHA256)`. Java: `OAEPParameterSpec("SHA-256","MGF1",MGF1ParameterSpec.SHA256,PSpecified.DEFAULT)`. |
| Băm | SHA-256 | |

**Dẫn xuất:** `T = PBKDF2-HMAC-SHA256(password = bytes ASCII của PIN hoặc PUK, salt, kdfIter, 32 B)`. `KEK = T`. Verifier đưa vào `OwnerPIN` (để thẻ đếm số lần sai) `V = SHA-256(0x56 ‖ T)` (32 B); `V` không suy ngược ra `KEK`.

**Bọc khóa (wrap, 60 B):** `W = iv[12] ‖ ciphertext[32] ‖ tag[16]`, AES-256-GCM với IV ngẫu nhiên, plaintext 32 B, AAD là chuỗi ASCII nhãn:
`W_PIN` = bọc `MK` bằng `KEK_PIN` (AAD `SRC.MK.PIN`) · `W_PUK` = bọc `MK` bằng `KEK_PUK` (AAD `SRC.MK.PUK`) · `W_DEK` = bọc `DEK` bằng `MK` (AAD `SRC.DEK`).
Giải bọc luôn giải mã vào RAM tạm rồi mới `verifyTag`; sai tag → không nạp khóa.

**Bọc private key RSA xác thực (`W_AUTH`, 668 B):** `W_AUTH = iv[12] ‖ ciphertext[640] ‖ tag[16]`, AES-256-GCM dưới `MK` (key = MK 32 B), IV ngẫu nhiên mới mỗi lần sinh khóa, AAD = chuỗi ASCII `SRC.AUTH` (8 B, không có `card_id`, cùng kiểu các AAD khác). Plaintext 640 B = `P ‖ Q ‖ DP1 ‖ DQ1 ‖ PQ`, mỗi thành phần CRT của RSA-2048 là số nguyên big-endian **đệm trái số 0 thành đúng 128 B**. `W_AUTH` nằm trên thẻ (EEPROM), **không** thuộc escrow và **không** có lệnh export; sinh trong `PERSONALIZE`/`PERSONALIZE_RESTORE` ngay sau khi sinh cặp khóa, rồi khóa private persistent bị `clearKey()` (chỉ còn public key + `W_AUTH`).
Giải `W_AUTH` (trong `VERIFY_PIN` đúng, và kiểm tra trong `UNBLOCK_PIN` đúng): thẻ giải mã theo luồng từng thành phần 128 B vào RAM tạm, nạp vào khóa `RSAPrivateCrtKey` **transient** (`TYPE_RSA_CRT_PRIVATE_TRANSIENT_DESELECT`), xóa RAM tạm ngay, rồi mới `verifyTag` toàn bộ; sai tag (khi verifier PIN đã khớp, tức EEPROM hỏng) → khóa bị xóa và trả `6F00` giống `W_DEK`.

**Đối tượng dữ liệu (ảnh = type `02`, thông tin cư dân = type `01`) được mã hóa theo khối 192 B**, mỗi khối có tag GCM riêng:
- Vùng lưu: `prefix[8] ‖ (ct_0 ‖ tag_0) ‖ (ct_1 ‖ tag_1) …`; khối i bắt đầu ở `8 + 208·i`; khối cuối ngắn hơn (len mod 192). Kích thước = `8 + len + 16·⌈len/192⌉`.
- `IV_i = prefix[8] ‖ i (u32)`; `prefix` ngẫu nhiên mới mỗi lần ghi/commit.
- `AAD_i = "SRC.OBJ" ‖ type[1] ‖ len[2] ‖ i[2] ‖ tag8[8]` (`tag8` = 8 byte đầu SHA-256 của bản rõ; với thông tin cư dân luôn `00×8`).
- Không đưa `card_id` vào AAD để dữ liệu mã hóa chuyển được sang thẻ mới (khôi phục) khi `DEK` giữ nguyên.
- Đọc từng khối: thẻ giải mã khối vào RAM, `verifyTag` đạt mới trả bản rõ (sửa EEPROM, đảo/cắt khối đều bị phát hiện).

**Ngân sách bộ nhớ liên quan `W_AUTH`:** EEPROM thêm **668 B** (`W_AUTH`); đối tượng `KeyPair` RSA-2048 CRT vẫn được cấp phát (private bị xóa giá trị, public giữ lại). RAM tạm (CLEAR_ON_DESELECT) thêm một khóa RSA CRT transient (5 × 128 B = 640 B dữ liệu; kích thước nội bộ tùy bản cài) → RAM tạm thực tế ≳ 2 KB (stage 608 + tmp 400 + 3 khóa AES-256 + HMAC + khóa RSA). Các bản bọc trên thẻ: `W_PIN`/`W_PUK`/`W_DEK` 60 B, `W_recovery` 256 B, `W_AUTH` 668 B.

## 2. Quy tắc truy cập

| Lớp quyền | Điều kiện |
|---|---|
| **Đọc dữ liệu** (`PHOTO_READ`, `INFO_READ`) | state INITIALIZED/ACTIVE **và** đã `VERIFY_PIN` **và** `PIN_MUST_CHANGE = 0` (nếu không: `6985`) |
| **Ghi dữ liệu** (`PHOTO_*` ghi, `INFO_*` ghi/xóa, `OBJ_RAW_*` ghi) | state INITIALIZED/ACTIVE **và** đã `VERIFY_PIN`; **cho phép khi còn `PIN_MUST_CHANGE`** (nhân viên ghi dữ liệu lúc cấp thẻ bằng PIN mặc định; chỉ ghi, không đọc được) |
| `SIGN_TRANSACTION` | state ACTIVE, đã `VERIFY_PIN`, `PIN_MUST_CHANGE = 0`, `operation ∈ 0003..0007` |
| `SIGN_CHALLENGE` (xác thực thẻ) | state ACTIVE **và** đã `VERIFY_PIN` (phiên PIN đang mở, nếu không `6982`); **cho phép khi còn `PIN_MUST_CHANGE`** (để xác thực thẻ ở lần đăng nhập đầu sau khi nhập PIN mặc định); `operation = 0001` (CARD_AUTH). Chứng minh *thẻ thật* (giữ private key) **và** *người cầm thẻ biết PIN* (khóa chỉ mở được bằng PIN). |
| `CHANGE_PIN` | đã `VERIFY_PIN` (cho phép khi còn `PIN_MUST_CHANGE`) |
| `SET_CARD_STATE`, `UNBLOCK_PIN` | cần PUK đúng |

PIN: chữ số ASCII `0x30–0x39`, **6–8** ký tự, retry 3. PUK: chữ số ASCII **8–16** ký tự, retry 5. PIN/PUK không bao giờ được ghi log. `deselect()`/`RESET_SESSION` xóa `MK`, `DEK`, `KEK`, **khóa RSA xác thực đã giải** và phiên PIN khỏi RAM. Phiên PIN (và khóa RSA) cũng bị hủy khi: `VERIFY_PIN` sai (kể cả khi đang có phiên mở), PIN hết lượt, `SET_CARD_STATE` → BLOCKED, `UNBLOCK_PIN` (thành công hoặc PUK sai), `PERSONALIZE*`, và mọi lỗi giải bọc `W_PIN`/`W_DEK`/`W_AUTH` (`6F00`). `SET_CARD_STATE` → ACTIVE và PUK sai ở `SET_CARD_STATE` **không** hủy phiên PIN đang mở.

## 3. Danh mục lệnh

| INS | Tên | Data vào | Data ra | Điều kiện / SW lỗi |
|---|---|---|---|---|
| 10 | GET_CARD_INFO | – | `card_id[16] ‖ verMajor ‖ verMinor ‖ state ‖ flags ‖ pinTries ‖ pukTries ‖ kdfIter[2]` (24 B) | Luôn. Thẻ BLANK: card_id toàn `00`, kdfIter=0. |
| 11 | GET_CARD_STATE | – | `state[1]` | – |
| 20 | VERIFY_PIN | `pinLen ‖ pin` | – | state INITIALIZED/ACTIVE (`6985`). Độ dài 6–8, Lc khớp (`6700`). Sai: `63Cx`; hết lượt `6983`. Đúng: thẻ dẫn xuất `KEK_PIN`, giải `W_PIN` → `MK`, giải `W_DEK` → `DEK`, giải `W_AUTH` → khóa RSA xác thực (transient, RAM); mọi lỗi giải bọc (tag sai khi verifier khớp) → `6F00` và xóa hết khóa. Mất vài giây theo `kdfIter`. PIN sai hoặc hết lượt xóa cả phiên đang mở (khóa RSA không còn ký được, `6982`). |
| 21 | CHANGE_PIN | `newLen ‖ newPin` | – | Cần PIN đã verify (`6982`). PIN mới sai định dạng `6A80`. Thẻ sinh salt mới, dẫn xuất `KEK` mới, ghi lại `W_PIN`+verifier trong một transaction, xóa `PIN_MUST_CHANGE`, giữ phiên. `MK`/`DEK`/`W_AUTH`/dữ liệu không đổi; khóa RSA đã nạp trong phiên được giữ. |
| 22 | UNBLOCK_PIN | `pukLen ‖ puk ‖ newLen ‖ newPin` | – | PUK sai `63Cx`/`6983`. Đúng: `KEK_PUK` giải `W_PUK` → `MK`; salt PIN mới; `W_PIN` mới; thẻ giải `W_AUTH` bằng `MK` vừa khôi phục để kiểm tra (sai tag → `6F00`); reset retry PIN; xóa `PIN_MUST_CHANGE`; kết thúc phiên (pinVerified=false, **khóa RSA bị xóa khỏi RAM**: muốn ký phải `VERIFY_PIN` bằng PIN mới). Dữ liệu và `W_AUTH` không đổi. Kiểm định dạng PIN mới **trước** khi trừ lượt PUK. |
| 30 | GET_PUBLIC_KEY | P1=0 modulus / P1=1 exponent | `modulus[256]` / `exponent[3]` | Chưa có key `6A82`, P1 lạ `6A86`. |
| 31 | GET_KEY_INFO | – | `key_id[16] ‖ algorithm[1]=03 ‖ keySizeBits[2]=0800 ‖ fingerprint[32]` (51 B; fingerprint = SHA-256(modulus‖exponent 259 B)) | Chưa có key `6A82`. |
| 40 | SIGN_CHALLENGE | payload 5–240 B | chữ ký PSS 256 B | Xem §2. State ≠ ACTIVE `6985`; **chưa `VERIFY_PIN` (hoặc phiên đã hủy) `6982`**; `operation ≠ 0001` → `6A80`; độ dài `6700`. Payload phải bắt đầu `01 01 02 op[2]`. Còn `PIN_MUST_CHANGE` vẫn ký được. |
| 41 | SIGN_TRANSACTION | payload 5–240 B | chữ ký PSS 256 B | Xem §2. Chưa PIN `6982`; còn PIN_MUST_CHANGE `6985`; `operation ∉ 0003..0007` `6A80`. |
| 50 | RESET_SESSION | – | – | Xóa phiên PIN/MK/DEK. Luôn `9000`. |
| 60 | PERSONALIZE | `card_id[16] ‖ key_id[16] ‖ kdfIter[2] ‖ pinLen ‖ pin ‖ pukLen ‖ puk` | – | Chỉ BLANK (`6985`). **Phải đã `STAGE_WRITE` public key Recovery 259 B vào stage[0..259)** (thiếu: `6985`). `kdfIter` ∈ [1000, 65535] (`6A80`). Thẻ: sinh `MK`, `DEK` ngẫu nhiên; salt PIN/PUK; `W_PIN`, `W_PUK`, `W_DEK`; `W_recovery = OAEP(RecoveryPub, MK)`; sinh cặp khóa RSA xác thực, bọc private key bằng `MK` thành `W_AUTH` (668 B, AAD `SRC.AUTH`) rồi xóa private key persistent; ghi trong một transaction; state=INITIALIZED, flags=`PIN_MUST_CHANGE|ESCROW_PRESENT`. Xóa stage. |
| 61 | SET_CARD_STATE | P1 = `02`/`03`; data `pukLen ‖ puk` | – | Như v1 (ACTIVE chỉ từ INITIALIZED/BLOCKED; BLOCKED hủy phiên PIN và khóa RSA). **ACTIVE giữ nguyên phiên PIN đang mở** (MK/DEK/khóa RSA vẫn trong RAM) nên có thể `SIGN_CHALLENGE` ngay sau khi cấp thẻ; PUK sai cũng không hủy phiên PIN. |
| 62 | STAGE_WRITE | P1P2 = offset; data 1..200 B | – | Đệm RAM `stage[608]`, ghi nối tiếp (offset 0 = bắt đầu lại; lệch `6A80`; tràn `6A80`). Dùng cho PERSONALIZE/RESTORE/INFO. Xóa khi deselect. |
| 63 | EXPORT_ESCROW | P1=0 / P1=1 | `W_recovery[256]` / `W_DEK[60]` | Không cần PIN (chỉ là bản mã). BLANK: `6985`. Backend lưu để khôi phục. P1 ≥ 2 → `6A86`: **`W_AUTH` không được export** (khóa RSA không thuộc escrow; mất thẻ = cấp khóa RSA mới). |
| 64 | RESTORE_BEGIN | – | – | Chỉ BLANK. Thẻ sinh cặp RSA-2048 **khóa vận chuyển** (private không xuất). Lấy public bằng `GET_TRANSPORT_KEY`. |
| 65 | GET_TRANSPORT_KEY | P1=0 modulus / P1=1 exponent | `modulus[256]` / `exponent[3]` | Chỉ sau RESTORE_BEGIN, trước PERSONALIZE_RESTORE. Khác `6985`. |
| 66 | PERSONALIZE_RESTORE | như PERSONALIZE | – | Chỉ BLANK sau RESTORE_BEGIN. stage = `RecoveryPub[259] ‖ mkT[256] ‖ W_DEK[60]` (`mkT = OAEP(TransportPub, MK)` do Recovery Service tạo). Thẻ giải `mkT` → `MK`, giải `W_DEK` → `DEK` (sai tag → `6A80`, thẻ vẫn BLANK), **sinh cặp RSA xác thực MỚI** (private key không bao giờ chuyển từ thẻ cũ; không thuộc escrow) và bọc bằng `MK` khôi phục thành `W_AUTH` mới (cùng quy tắc như `PERSONALIZE`), salt/`W_PIN`/`W_PUK` mới, `W_recovery` mới, `W_DEK` giữ nguyên; xóa khóa vận chuyển. Kết quả: state INITIALIZED, `PIN_MUST_CHANGE`. |
| 70 | GET_PHOTO_INFO | – | `flags[1] ‖ len[2] ‖ tag[8] ‖ capacity[2] ‖ freeMem[2] ‖ maxPhoto[2]` (17 B) | Không cần PIN. flags bit0 = có ảnh, bit1 = ghi dở. `capacity` = số byte bản rõ chứa được trong vùng đang giữ. |
| 71 | PHOTO_BEGIN | `len[2] ‖ tag[8]` | – | Ghi dữ liệu. `len` 1..3072 (`6A80`). Thiếu bộ nhớ bền `6A84`. |
| 72 | PHOTO_WRITE | P1P2 = offset (**bội 192**); data = 192 B, riêng gói cuối = phần còn lại | – | Ghi dữ liệu; offset nối tiếp. Thẻ băm bản rõ và mã hóa ngay khối vào EEPROM. Sai `6A80`. |
| 73 | PHOTO_COMMIT | – | – | Ghi dữ liệu. Đủ `len`; SHA-256 bản rõ[0..8) == `tag` (sai `6A80`, ảnh bỏ). |
| 74 | PHOTO_READ | P1P2 = offset (**bội 192**); Le | ≤ 192 B bản rõ | Đọc dữ liệu (§2). Chưa có ảnh `6A82`. Tag khối sai → `6A80`. |
| 75 | PHOTO_DELETE | – | – | Ghi dữ liệu. Ghi đè 0 rồi giải phóng. |
| 80 | INFO_WRITE | P1P2 = offset; data 1..200 B | – | Ghi dữ liệu. Offset tuần tự (0 = bắt đầu lại); tổng ≤ 480 (`6A80`). Giữ trong RAM `stage` tới `INFO_COMMIT`. |
| 81 | INFO_COMMIT | `len[2]` | – | Ghi dữ liệu. `len` = số byte đã nhận (sai `6985`). Mã hóa theo khối, `tag8 = 00×8`. |
| 82 | INFO_READ | P1P2 = offset (**bội 192**); Le | ≤ 192 B bản rõ | Đọc dữ liệu. Chưa có `6A82`. |
| 83 | INFO_STATUS | – | `flags[1] ‖ len[2] ‖ capacity[2]` (5 B) | Không cần PIN. |
| 85 | INFO_DELETE | – | – | Ghi dữ liệu. |
| 90 | OBJ_RAW_READ | P1 = type (`01` info, `02` ảnh); data `offset[2]`; Le | ≤ 240 B vùng lưu nguyên văn | **Không cần PIN** (chỉ bản mã). Dùng để minh họa bản mã và sao lưu cho backend. Chưa có `6A82`. |
| 91 | OBJ_RAW_BEGIN | P1 = type; data `len[2] ‖ tag[8]` | – | Ghi dữ liệu. Chuẩn bị nhập bản mã sao lưu (khôi phục sang thẻ mới). |
| 92 | OBJ_RAW_WRITE | P1 = type; data `offset[2] ‖ bytes[≤190]` | – | Ghi dữ liệu; nối tiếp. |
| 93 | OBJ_RAW_COMMIT | P1 = type | – | Ghi dữ liệu. Thẻ giải mã **toàn bộ** các khối bằng `DEK` hiện có và kiểm tag GCM (ảnh: kiểm cả SHA-256 với `tag8`); sai `6A80`, đối tượng bị bỏ. |

CLA sai `6E00`; INS lạ `6D00`; lỗi khác `6F00`. Mọi lỗi hủy transaction dở và xóa APDU buffer/RAM tạm. Thêm SW: `6A84` không đủ bộ nhớ bền.

## 4. Luồng chuẩn

- **Cấp thẻ:** `STAGE_WRITE(RecoveryPub)` → `PERSONALIZE(PIN mặc định, PUK)` → đọc `GET_PUBLIC_KEY`/`GET_KEY_INFO` + `EXPORT_ESCROW` (lưu DB) → `VERIFY_PIN(mặc định)` → `SET_CARD_STATE(ACTIVE, PUK)` (**giữ phiên PIN**) → `SIGN_CHALLENGE` (CARD_AUTH) xác minh thẻ sở hữu khóa → ghi info/ảnh + `OBJ_RAW_READ` sao lưu bản mã → cư dân đổi PIN ở lần đăng nhập đầu (`PIN_MUST_CHANGE` cho tới lúc đó chặn đọc và ký giao dịch, nhưng vẫn cho `SIGN_CHALLENGE`). `VERIFY_PIN` cũng có thể đặt sau `SET_CARD_STATE`; `SIGN_CHALLENGE` chỉ chạy khi state ACTIVE **và** phiên PIN đang mở.
- **Đăng nhập / xác thực thẻ:** `VERIFY_PIN` (thẻ giải `MK`, `DEK`, `W_AUTH`) → `SIGN_CHALLENGE` (CARD_AUTH, payload do backend dựng) → backend xác minh chữ ký bằng public key đã đăng ký → (lần đầu còn `PIN_MUST_CHANGE`) `CHANGE_PIN`; khóa RSA vẫn dùng được trong phiên sau `CHANGE_PIN`. Ký giao dịch: `VERIFY_PIN` → `SIGN_TRANSACTION`. Hết phiên (`RESET_SESSION`/SELECT lại/PIN sai/BLOCKED/UNBLOCK) thì khóa RSA biến mất khỏi RAM.
- **Quên PIN:** `UNBLOCK_PIN(PUK, PIN mới)`; `MK`/`DEK`/dữ liệu giữ nguyên, không ghi lại dữ liệu.
- **Mất thẻ (thẻ mới BLANK):** `RESTORE_BEGIN` → `GET_TRANSPORT_KEY` → Recovery Service giải `W_recovery` bằng khóa Recovery, tạo `mkT = OAEP(TransportPub, MK)` → `STAGE_WRITE(RecoveryPub ‖ mkT ‖ W_DEK)` → `PERSONALIZE_RESTORE` (thẻ mới sinh khóa RSA **mới**, bọc bằng MK đã khôi phục thành `W_AUTH` mới; private key cũ không chuyển sang) → `EXPORT_ESCROW` + `GET_PUBLIC_KEY` lưu DB → `VERIFY_PIN(mặc định)` → `SET_CARD_STATE(ACTIVE, PUK)` → (tuỳ chọn) `SIGN_CHALLENGE` xác minh khóa mới → `OBJ_RAW_BEGIN/WRITE/COMMIT` ghi lại bản mã sao lưu. Chi tiết: KEY_MANAGEMENT.md §6.

## 5. Payload ký (TLV nhị phân, version hóa) — không đổi so với v1

Desktop dựng payload canonical, applet ký nguyên văn (chỉ kiểm 5 byte đầu để phân loại `operation`).

```
payload = version[1]=0x01 ‖ TLV*      TLV = tag[1] ‖ len[1] ‖ value[len]      Tag đầu tiên luôn là 01 (operation_code, 2 byte)
```

| Tag | Trường | Giá trị |
|---|---|---|
| 01 | operation_code | `0001` CARD_AUTH, `0002` CARD_PRESENCE (không ký), `0003` PAYMENT, `0004` PARCEL_HANDOVER, `0005` FACILITY_CHECKIN, `0006` FACILITY_CHECKOUT, `0007` TOPUP |
| 02 | card_id | 16 B |
| 03 | key_id | 16 B |
| 04 | challenge_id | 16 B |
| 05 | nonce | 16–32 B (SecureRandom ở backend, dùng một lần, TTL) |
| 06 | timestamp | 8 B epoch ms |
| 07 | transaction_id | 16 B |
| 08 | amount_minor | 8 B signed |
| 09 | currency | 3 B ASCII |
| 0A | merchant_or_service_id | 16 B UUID hoặc UTF-8 ≤ 32 B |
| 0B | reference | UTF-8 ≤ 48 B |

Thứ tự tag tăng dần, mỗi tag tối đa một lần. `CanonicalPayload` (desktop) là bộ dựng/phân tích duy nhất.

## 6. Status word

`9000` OK · `6A84` thiếu bộ nhớ · `6700` sai độ dài · `6982` chưa PIN / chưa có phiên PIN (kể cả `SIGN_CHALLENGE`) · `6983` bị khóa · `6985` điều kiện không thỏa (kể cả còn `PIN_MUST_CHANGE`) · `6A80` dữ liệu sai (kể cả GCM/OAEP/PSS lỗi) · `6A82` không có đối tượng · `6A86` P1P2 sai · `6D00` INS lạ · `6E00` CLA lạ · `63Cx` sai còn x lần · `6F00` lỗi không xác định.

## 6b. Quy tắc cài đặt đã chốt khi chạy trên simulator (applet và `SimulatedCardTransport` phải khớp)

1. `PERSONALIZE` kiểm theo thứ tự: state (`6985`) → Lc (`6700`) → định dạng (`6A80`: kdfIter < 1000, PIN/PUK sai, ID toàn 0, modulus Recovery không lẻ/bit cao = 0) → stage (`6985`). `PERSONALIZE` cần stage ≥ 259 B; `PERSONALIZE_RESTORE` cần stage **đúng 575 B**.
2. `SIGN_*` kiểm theo thứ tự: state (`6985`) → phiên PIN (`6982`, **áp dụng cả `SIGN_CHALLENGE`**: lỗi PIN được báo trước cả lỗi Lc/payload) → `PIN_MUST_CHANGE` (`6985`, chỉ giao dịch) → Lc 5–240 (`6700`) → tiền tố payload `01 01 02` và op (`6A80`).
3. Mọi lỗi xóa stage, RAM tạm và APDU buffer: `STAGE_WRITE`/`INFO_WRITE` dở dang phải ghi lại từ offset 0 sau bất kỳ lỗi nào, kể cả lỗi không liên quan (ví dụ `63Cx`).
4. Offset đọc không phải bội 192 hoặc ≥ len → `6A80`. `PHOTO_WRITE` dài hơn 192 B, hoặc khác 192 B mà không phải gói cuối → `6A80`. `PHOTO_COMMIT` chưa ghi đủ → `6985`.
5. `OBJ_RAW_*`: P1 ∉ {1,2} → `6A86`; type info yêu cầu `tag8 = 00×8` (`6A80`); `OBJ_RAW_WRITE` với Lc > 192 → `6700`; `OBJ_RAW_READ`/`EXPORT_ESCROW` không kiểm state (escrow từ chối BLANK).
6. PIN/PUK sai tốn một lần PBKDF2 đầy đủ (thẻ phải tính verifier trước khi so). Verifier khớp mà tag GCM sai (EEPROM hỏng) → `6F00`.
7. Khóa RSA xác thực (`W_AUTH`) trên simulator: `KeyBuilder.TYPE_RSA_CRT_PRIVATE_TRANSIENT_DESELECT` (`LENGTH_RSA_2048`) **chạy** (JC 3.0.5 và 3.2.0): `setP/Q/DP1/DQ1/PQ` từng thành phần, `isInitialized()`, `Cipher.ALG_RSA_NOPAD` ký đúng; GCM theo luồng (`update` 4 × 128 B + `doFinal` 128 B, `update` trả đủ 128 B, `retrieveTag`/`verifyTag` sau cùng) chạy đúng cả mã hóa lẫn giải mã. Thiết kế dự phòng nếu thẻ không hỗ trợ khóa CRT transient: dùng khóa persistent `setP…` rồi `clearKey()` ở mọi điểm kết thúc phiên — đánh đổi: mỗi phiên PIN ghi EEPROM 5 × 128 B (mòn bộ nhớ) và private key nằm bản rõ trong EEPROM suốt phiên (lộ nếu mất điện giữa phiên cho tới lần `clearKey` kế tiếp). Bản applet này **không** dùng dự phòng.
   Giải `W_AUTH` mỗi phiên PIN tốn thêm vài ms (simulator: `VERIFY_PIN` đúng ≈ `kdfIter × 15 µs` + ~vài ms); `SIGN_CHALLENGE` ≈ 4 ms. Lệnh `UNBLOCK_PIN` giải `W_AUTH` chỉ để kiểm tra rồi xóa khóa khi kết thúc phiên.
8. `HMACKey` trên simulator: tham số `keyLength` của `buildKey` tính theo **bit**; applet dựng khóa HMAC 128 bit (đủ cho PIN ≤ 8 B, PUK ≤ 16 B). Đo trên simulator: ~19–25 µs/vòng PBKDF2; `VERIFY_PIN` 50 000 vòng ≈ 1,0–1,3 s; `PERSONALIZE` 50 000 vòng ≈ 2,7–3 s.

## 7. Giới hạn đã biết

- APDU chứa PIN/PUK và `mkT`/`W_DEK` đi dạng rõ qua PC/SC (không secure messaging); `mkT` chỉ giải được bằng khóa vận chuyển trên thẻ, PIN thì lộ cho kẻ nghe lén reader.
- `kdfIter` phải hiệu chỉnh theo tốc độ thẻ thật (capability test); simulator ≈ 22 µs/vòng.
- RAM tạm thực tế ≳ 2 KB (stage 608 B + tmp 400 B + 3 khóa AES + HMAC + khóa RSA CRT transient 640 B) **[cần kiểm chứng khi cài]**; GCM với khóa transient **[cần kiểm chứng khi cài]**; giải OAEP bằng private key thẻ **[cần kiểm chứng khi cài]**; `KeyBuilder.TYPE_RSA_CRT_PRIVATE_TRANSIENT_DESELECT` và GCM `update` theo luồng trên thẻ thật **[cần kiểm chứng khi cài]** (đã chạy trên simulator).
- Khóa RSA xác thực nằm bản rõ trong RAM của thẻ trong suốt phiên PIN; nếu thẻ dùng khóa CRT persistent làm dự phòng thì còn mòn EEPROM (xem §6b.7). Không APDU nào đọc được `W_AUTH` hay private key; ai có dump EEPROM vẫn phải dò PIN (PBKDF2) để mở `W_AUTH`, giống `W_PIN`/`W_DEK`.
