# Applet Smart Resident Card (v2)

Java Card applet cài đặt đúng `docs/APDU_SPEC.md` v2 và `docs/KEY_MANAGEMENT.md` (AID `F0 53 52 43 41 52 44 01`, CLA `0xB0`, `verMajor=2, verMinor=0`). **Không tương thích v1**: phải nạp lại CAP và cấp lại thẻ.

## Cấu trúc

```
applet/
├─ src/smartresident/SmartResidentApplet.java   toàn bộ applet (comment đầu file tóm tắt cây khóa)
├─ out/                                          sản phẩm build (gitignored): classes/, cap/…/smartresident.{cap,exp,jca}, simtest/
└─ README.md
tools/
├─ build-applet.ps1        javac -> converter (CAP + EXP + JCA)
├─ run-sim-test.ps1        build + bật jcsw.exe + nạp CAP + chạy bộ kiểm thử APDU (tham số -Api/-Target)
└─ sim-test/               module `apdutest` (ApduTest.java) dùng AMService + socket terminal của SDK
```

Package AID `F0 53 52 43 41 52 44`, applet AID `F0 53 52 43 41 52 44 01`, package `smartresident`, version 1.0.

## Build

```powershell
powershell -ExecutionPolicy Bypass -File tools\build-applet.ps1                            # api 3.0.5, converter -target 3.0.5 (mặc định)
powershell -ExecutionPolicy Bypass -File tools\build-applet.ps1 -Api 3.2.0 -Target 3.2.0   # cũng chạy được
```

- JDK 17–21 (`JAVA_HOME`, rồi `C:\Program Files\Java\jdk-21`), `javac --release 8`.
- API 3.0.5 **đủ** cho v2 (`AEADCipher.CIPHER_AES_GCM`, `HMACKey`, `Cipher.CIPHER_RSA` + `PAD_PKCS1_OAEP_SHA256`, `Cipher.getInstance(byte,byte,boolean)`); converter `-target 3.0.5` và `-target 3.2.0` đều 0 error / 0 warning và cả hai CAP đều qua toàn bộ kiểm thử.
- Kích thước CAP: **47 404 B** (target 3.0.5), 47 426 B (target 3.2.0). v1 ~22 KB.
- Đầu ra script: `@@CAP=…`, `@@PKG=F0535243415244`, `@@APPLET=F053524341524401`.

## Nạp và chạy

**Simulator — kiểm thử tự động:** `powershell -ExecutionPolicy Bypass -File tools\run-sim-test.ps1 [-Api 3.2.0 -Target 3.2.0]`
(bật `SDK\runtime\bin\jcsw.exe -p=9027` nếu cổng chưa mở, nạp CAP bằng AMService/GP2.2 với khóa SCP03 trong `SDK\samples\client.config.properties`, chạy bộ test, gỡ applet, tắt simulator; mã thoát 0 nếu đạt hết).

Các cách nạp khác (Eclipse Java Card View, ApduShell, GlobalPlatformPro) như v1: `gp --install smartresident.cap --default`. Thẻ thật phải hỗ trợ Java Card ≥ 3.0.5 (AES-GCM `AEADCipher`, `HMACKey`, RSA-OAEP-SHA256) — **chưa kiểm chứng trên thẻ thật**.

## Lệnh

Bảng lệnh byte-level, SW và quy tắc truy cập: **`docs/APDU_SPEC.md` §2–§3** (applet cài đặt đúng hợp đồng đó). Tóm tắt INS: 10 GET_CARD_INFO (24 B) · 11 GET_CARD_STATE · 20 VERIFY_PIN · 21 CHANGE_PIN · 22 UNBLOCK_PIN · 30 GET_PUBLIC_KEY · 31 GET_KEY_INFO (alg `03`) · 40 SIGN_CHALLENGE (cần phiên PIN `6982`, chỉ CARD_AUTH, ký được cả khi còn PIN_MUST_CHANGE) · 41 SIGN_TRANSACTION (PIN, op 3..7) · 50 RESET_SESSION · 60 PERSONALIZE · 61 SET_CARD_STATE · 62 STAGE_WRITE · 63 EXPORT_ESCROW · 64 RESTORE_BEGIN · 65 GET_TRANSPORT_KEY · 66 PERSONALIZE_RESTORE · 70–75 ảnh · 80–83, 85 thông tin cư dân · 90–93 OBJ_RAW_READ/BEGIN/WRITE/COMMIT.

Cây khóa và định dạng (đúng spec): `KEK = PBKDF2-HMAC-SHA256(PIN|PUK ASCII, salt16, kdfIter)`; verifier `V = SHA-256(0x56‖KEK)` đưa vào `OwnerPIN` (retry PIN 3, PUK 5); `W_PIN/W_PUK` = AES-256-GCM(KEK, MK, AAD `SRC.MK.PIN`/`SRC.MK.PUK`); `W_DEK` = AES-256-GCM(MK, DEK, AAD `SRC.DEK`); `W_recovery = RSA-OAEP-SHA256(RecoveryPub, MK)`; ảnh/thông tin mã hóa theo khối 192 B bằng DEK (IV = prefix8‖idx u32, AAD `SRC.OBJ‖type‖len‖idx‖tag8`); khóa RSA-2048 xác thực sinh trên thẻ, ký RSASSA-PSS (SHA-256, MGF1, salt 32), không bao giờ xuất ra và không nằm trong escrow.

**Khóa RSA xác thực gắn với PIN (`W_AUTH`):** sau khi sinh cặp khóa trong `PERSONALIZE`/`PERSONALIZE_RESTORE`, thẻ đọc 5 thành phần CRT (`P,Q,DP1,DQ1,PQ`, mỗi cái đệm trái 0 thành 128 B = 640 B), bọc bằng `MK`: `W_AUTH = iv[12] ‖ ct[640] ‖ tag[16]` (668 B, AES-256-GCM, AAD `SRC.AUTH`), lưu EEPROM rồi `clearKey()` private key persistent (chỉ còn public key). `VERIFY_PIN` đúng (PIN → KEK_PIN → MK) giải `W_AUTH` theo luồng từng thành phần 128 B vào khóa `RSAPrivateCrtKey` **transient** `TYPE_RSA_CRT_PRIVATE_TRANSIENT_DESELECT` (xóa RAM tạm ngay, `verifyTag` ở cuối; sai tag → `6F00` + xóa khóa); `UNBLOCK_PIN` đúng chỉ giải để kiểm tra (phiên kết thúc → khóa bị xóa). Khóa bị `clearKey()` ở `clearSession()` (RESET_SESSION, deselect, PIN sai/hết lượt, BLOCKED, UNBLOCK, PERSONALIZE) nên `SIGN_CHALLENGE`/`SIGN_TRANSACTION` ngoài phiên PIN → `6982`. `SET_CARD_STATE` ACTIVE và `CHANGE_PIN` giữ phiên (và khóa RSA). Không có APDU nào đọc `W_AUTH`/private key; escrow (`W_recovery`, `W_DEK`) không chứa khóa RSA.

**Transient CRT key trên simulator:** `KeyBuilder.buildKey(TYPE_RSA_CRT_PRIVATE_TRANSIENT_DESELECT, LENGTH_RSA_2048, false)` chạy tốt (JC 3.0.5 và 3.2.0): `setP/setQ/setDP1/setDQ1/setPQ`, `isInitialized()`, ký `Cipher.ALG_RSA_NOPAD` đúng, và AES-GCM `update`/`doFinal` theo luồng 4 × 128 B + 128 B trả đủ byte. Không cần dùng thiết kế dự phòng (khóa persistent `setP…` rồi `clearKey()` mọi lần hết phiên, đánh đổi: mỗi phiên ghi EEPROM 5 × 128 B gây mòn và private key bản rõ nằm trong EEPROM suốt phiên, lộ nếu mất điện giữa phiên). Thẻ thật có thể không hỗ trợ khóa CRT transient → **chưa kiểm chứng trên thẻ thật**.

## Kết quả kiểm thử (simulator Oracle Java Card v26.0, JC 3.2)

`tools\run-sim-test.ps1`: **416/416 kiểm tra đạt**, mã thoát 0, với cả `-Api 3.0.5 -Target 3.0.5` và `-Api 3.2.0 -Target 3.2.0`. Ba pha:

- **A (thẻ chính):** thẻ BLANK; STAGE_WRITE (offset lệch, tràn 608, Lc 201); PERSONALIZE (kdfIter=1000; lỗi độ dài/định dạng/modulus Recovery/thiếu stage); khóa RSA + fingerprint; EXPORT_ESCROW rồi **Java** giải `W_recovery` (RSA-OAEP-SHA256) → MK → giải `W_DEK` (AES-GCM, AAD `SRC.DEK`) → DEK và dùng DEK giải `OBJ_RAW_READ` ảnh/info để chứng minh đúng spec; chữ ký PSS xác minh bằng `java.security.Signature RSASSA-PSS` **và** bằng EMSA-PSS-VERIFY thủ công BigInteger (hai bên phải đồng ý); **trình tự cấp thẻ PERSONALIZE → VERIFY_PIN → SET_CARD_STATE ACTIVE (giữ phiên) → SIGN_CHALLENGE ngay**; **SIGN_CHALLENGE không PIN = `6982`** (sau RESET_SESSION, SELECT lại, PIN sai, PIN hết lượt, UNBLOCK, BLOCKED→ACTIVE; lỗi PIN báo trước lỗi Lc/payload), có PIN thì ký đúng và nạp lại `W_AUTH` nhiều lần cho cùng một public key; PIN sai khi phiên đang mở xóa khóa (`6982`); **quét INS 00..FF** (trong/ngoài phiên) không phản hồi nào chứa thừa số `p`/`q` của modulus, `EXPORT_ESCROW` P1=2 → `6A86`; chính sách op-code; `PIN_MUST_CHANGE` (ghi được, đọc/ký giao dịch `6985`, CARD_AUTH vẫn ký được sau VERIFY_PIN); CHANGE_PIN giữ dữ liệu (OBJ_RAW không đổi) và giữ khóa RSA dùng được; ảnh 1/191/192/193/1500/3072 B và info 1/191/192/193/300/384/480 B; tamper (`OBJ_RAW_COMMIT` với bit lật, tag cuối sai, đảo khối, cắt/khai `len` khác, `tag8` sai, prefix đổi → `6A80`, đối tượng bị bỏ); PIN sai/hết lượt/UNBLOCK bằng PUK (dữ liệu giải mã được, `W_DEK`/`W_recovery` không đổi); BLOCKED/ACTIVE; PUK hết lượt.
- **B (mất thẻ):** thẻ mới BLANK: `RESTORE_BEGIN`, `GET_TRANSPORT_KEY`, Java (đóng vai Recovery Service) giải `W_recovery` và tạo `mkT` bằng OAEP vào khóa vận chuyển, `PERSONALIZE_RESTORE` (lỗi: stage sai kích thước, `W_DEK` hỏng, `mkT` của MK khác, `mkT` rác → `6A80` và thẻ vẫn BLANK); thành công: RSA xác thực **mới** khác thẻ cũ (bọc `W_AUTH` mới bằng MK khôi phục: VERIFY_PIN → SET_CARD_STATE ACTIVE → SIGN_CHALLENGE verify bằng khóa mới, `6982` khi chưa PIN), chữ ký thẻ mới không xác minh bằng khóa cũ, `W_DEK` giữ nguyên, `W_recovery` mới vẫn giải ra cùng MK, khóa vận chuyển bị xóa; ghi lại bản mã sao lưu bằng `OBJ_RAW_BEGIN/WRITE/COMMIT` → `INFO_READ`/`PHOTO_READ` ra đúng bản rõ của thẻ cũ, kể cả sau đổi PIN, reset, UNBLOCK bằng PUK mới.
- **C (thời gian PBKDF2):** kdfIter 1000 / 50 000 / 65 535 (kiểm tra u16 không dấu); đo thêm `SIGN_CHALLENGE` sau VERIFY_PIN (≈ 4 ms).

Đo trên simulator (máy phát triển, dao động theo tải): ≈ **19–25 µs mỗi vòng PBKDF2**; `VERIFY_PIN` kdfIter=1000 ≈ 20 ms, 50 000 ≈ 1,0–1,3 s, 65 535 ≈ 1,3–1,6 s; `PERSONALIZE` (2 PBKDF2 + sinh RSA-2048 + bọc `W_AUTH`) ≈ 0,1–0,5 s ở 1000 vòng, ≈ 2–3 s ở 50 000 vòng; giải `W_AUTH` mỗi `VERIFY_PIN` chỉ thêm vài ms. Thẻ thật có thể chậm hơn hàng chục lần: phải hiệu chỉnh `kdfIter`.

## Đã kiểm chứng trên simulator / chưa kiểm chứng

Đã kiểm chứng (chạy thật): AES-256-GCM với **khóa transient** (`TYPE_AES_TRANSIENT_DESELECT`), IV 12 B, `verifyTag` sau giải mã; PBKDF2-HMAC-SHA256 (HMACKey + `ALG_HMAC_SHA_256`); RSA-OAEP-SHA256 **mã hóa bằng public key do host nạp** và **giải mã bằng private key sinh trên thẻ** (khóa vận chuyển); EMSA-PSS tự dựng + `ALG_RSA_NOPAD` (Java xác minh đúng); `OwnerPIN` 32 B với verifier; chunk GCM nhiều khối; RAM tạm tổng ≳ 2 KB (stage 608 + tmp 400 + 3 khóa AES-256 + HMACKey + khóa RSA CRT transient 640 B) chạy tốt trên RAM simulator; EEPROM thêm 668 B cho `W_AUTH` (ảnh 3072 B vẫn ghi được); transaction khi ghi `W_PIN`+salt+verifier.

Chưa kiểm chứng: thẻ vật lý (Java Card ≥ 3.0.5, thời gian thực của PBKDF2/RSA/OAEP, kích thước APDU buffer — các lệnh nhận trọn data trong một lần, lệnh 200 B cần buffer ≥ 205 B; thẻ chỉ có buffer 133 B cần đổi thành nhận nhiều chunk); đối chiếu byte-level KEK với Java (PBKDF2 trên thẻ không xuất KEK ra ngoài — đã đối chiếu với `PBKDF2WithHmacSHA256` ở `tools/capability-probe` bằng cùng thuật toán; ở đây chỉ kiểm tra gián tiếp qua verifier/bọc khóa đúng); `Signature.ALG_RSA_SHA_256_PKCS1_PSS` **không bao giờ gọi** vì làm sập `jcsw.exe`.

## Ghi chú quan trọng cho người tích hợp

- **HMACKey**: tham số `keyLength` của `KeyBuilder.buildKey(TYPE_HMAC…, keyLength)` là số **bit**. `LENGTH_HMAC_SHA_256_BLOCK_64 = 64` nghĩa là khóa tối đa **8 byte** (setKey 9..64 byte ném `ILLEGAL_VALUE`; đã đo từng độ dài 1..100 trên simulator). Applet dùng `buildKey(TYPE_HMAC_TRANSIENT_DESELECT, 128)` (16 byte) đủ cho PIN ≤ 8 và PUK ≤ 16; 512/1024 bit cũng được simulator chấp nhận.
- Mọi lỗi (kể cả `63Cx`) xóa APDU buffer, RAM tạm **và `stage`**: sau lỗi, chuỗi `STAGE_WRITE`/`INFO_WRITE` đang dở phải bắt đầu lại từ offset 0.
- `VERIFY_PIN`/`UNBLOCK_PIN`/`SET_CARD_STATE` sai vẫn tốn trọn một lần PBKDF2 (thẻ cần tính verifier để so); `kdfIter` càng cao càng chậm nhưng cũng làm dò PIN ngoại tuyến tốn kém hơn (xem `docs/KEY_MANAGEMENT.md` §3).
- Bố cục `PERSONALIZE`/`PERSONALIZE_RESTORE`: kiểm tra theo thứ tự trạng thái (`6985`) → độ dài `Lc` (`6700`) → định dạng (`6A80`: kdfIter < 1000, PIN/PUK không phải số hay sai độ dài, card_id/key_id toàn 0) → stage (`6985` nếu thiếu/ sai kích thước; `PERSONALIZE_RESTORE` đòi stage đúng 575 B) → modulus Recovery hợp lệ (bit cao = 1 và lẻ, nếu không `6A80`).
- `EXPORT_ESCROW` dùng được ở mọi trạng thái trừ BLANK; `OBJ_RAW_READ` không kiểm tra trạng thái (chỉ là bản mã). `OBJ_RAW_BEGIN` loại info đòi `tag8 = 00×8`.
- Offset đọc (`PHOTO_READ`/`INFO_READ`) không bội 192 hoặc ≥ len → `6A80`; ghi ảnh gói không phải cuối mà ≠ 192 B hoặc dài > 192 B → `6A80`.
- `SIGN_*`: state (`6985`) → phiên PIN (`6982`, kể cả `SIGN_CHALLENGE`) → `PIN_MUST_CHANGE` (`6985`, chỉ giao dịch) → Lc (`6700`) → payload/op (`6A80`).
- Khóa vận chuyển: đối tượng `KeyPair` (≈ 1,3 KB EEPROM) được cấp phát ở lần `RESTORE_BEGIN` đầu và giữ lại (private bị `clearKey()` sau khi dùng).
- APDU chứa PIN/PUK, `mkT`, `W_DEK` đi dạng rõ (không secure messaging), `SecureRandom` của simulator không phải nguồn entropy phần cứng — xem `docs/KEY_MANAGEMENT.md` §7.
