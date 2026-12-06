# Applet Smart Resident Card

Java Card applet cài đặt đúng `docs/APDU_SPEC.md` (AID `F0 53 52 43 41 52 44 01`, CLA `0xB0`).

## Cấu trúc

```
applet/
├─ src/smartresident/SmartResidentApplet.java   toàn bộ applet (comment đầu file tóm tắt giao thức)
├─ out/                                          sản phẩm build (gitignored): classes/, cap/…/smartresident.{cap,exp,jca}, simtest/
└─ README.md
tools/
├─ build-applet.ps1        javac -> converter (CAP + EXP + JCA)
├─ run-sim-test.ps1        build + bật jcsw.exe + nạp CAP + chạy bộ kiểm thử APDU
└─ sim-test/               module `apdutest` (ApduTest.java) dùng AMService + socket terminal của SDK
```

Package AID `F0 53 52 43 41 52 44`, applet AID `F0 53 52 43 41 52 44 01`, package `smartresident`, version 1.0.

## Build

```powershell
powershell -ExecutionPolicy Bypass -File tools\build-applet.ps1            # api 3.0.5, converter -target 3.0.5
powershell -ExecutionPolicy Bypass -File tools\build-applet.ps1 -Api 3.2.0 -Target 3.2.0   # tùy chọn
```

- JDK 17–21 (mặc định `JAVA_HOME`, rồi `C:\Program Files\Java\jdk-21`). `javac --release 8` (converter Java Card 3.0.x chỉ đọc class file ≤ Java 8/10).
- SDK lấy từ `..\SDK` (`lib\api_classic-<ver>.jar`, `bin\converter.bat`). API 3.0.5 đủ: `KeyPair.ALG_EC_FP`, `Signature.ALG_ECDSA_SHA_256`, `MessageDigest.ALG_SHA_256`, `OwnerPIN`, `ECKey.setFieldFP/setA/setB/setG/setR/setK`.
- Kết quả: `applet\out\cap\smartresident\javacard\smartresident.cap` (~22 KB), `.exp`, `.jca`.
- Chỉ kiểm tra biên dịch (không convert): `javac -encoding UTF-8 --release 8 -cp ..\SDK\lib\api_classic-3.0.5.jar -d applet\out\classes applet\src\smartresident\SmartResidentApplet.java`.

## Nạp và chạy

**Simulator (JCDK) — kiểm thử tự động:** `powershell -ExecutionPolicy Bypass -File tools\run-sim-test.ps1`
(bật `SDK\runtime\bin\jcsw.exe -p=9027`, nạp CAP bằng AMService/GP2.2 với khóa SCP03 trong `SDK\samples\client.config.properties`, chạy ~70 kiểm tra, gỡ applet, tắt simulator; mã thoát 0 nếu đạt hết).

**Simulator qua Eclipse:** Java Card View → Start `Java_Card_Simulator_1` → Connect → Load `smartresident.cap` → Install (applet AID `F0535243415244 01`, lớp `smartresident.SmartResidentApplet`); sau đó cài driver PC/SC của JCDK để desktop thấy reader — xem `../../smart-resident-card/README.md` mục 2b.

**Qua `Tools\lab.ps1`/ApduShell (gõ APDU tay):** `java -p <amservice.jar;socketprovider.jar;ApduShell> -m apdushell/apdushell.ApduShell <cap> SDK\samples\client.config.properties F0535243415244 F053524341524401`.

**Thẻ vật lý (GlobalPlatformPro):**
```
gp --install smartresident.cap --default            # hoặc: gp --load smartresident.cap --create F053524341524401 --applet F053524341524401 --package F0535243415244
gp --list
```
Khóa ISD tùy thẻ (`--key` / `--key-enc/--key-mac/--key-dek`). Nếu thẻ chỉ hỗ trợ Java Card 2.2.x thì applet này **không** nạp được (cần ≥ 3.0.1 vì `ALG_ECDSA_SHA_256`).

## Bảng lệnh (xem chi tiết `docs/APDU_SPEC.md`)

| INS | Lệnh | Data vào | Data ra | SW chính |
|---|---|---|---|---|
| 10 | GET_CARD_INFO | – | `card_id[16] ver(2) state flags pinTries pukTries` (22 B) | 9000 |
| 11 | GET_CARD_STATE | – | `state` | 9000 |
| 20 | VERIFY_PIN | `len pin` | – | 63Cx, 6983, 6985, 6700 |
| 21 | CHANGE_PIN | `len newPin` | – | 6982, 6A80, 6700 |
| 22 | UNBLOCK_PIN | `pukLen puk newLen newPin` | – | 63Cx, 6983, 6A80, 6700 |
| 30 | GET_PUBLIC_KEY | – | `04‖X‖Y` (65 B) | 6A82 |
| 31 | GET_KEY_INFO | – | `key_id‖01‖0100‖SHA-256(pub)` (51 B) | 6A82 |
| 40/41 | SIGN_CHALLENGE / SIGN_TRANSACTION | payload 1–240 B | chữ ký DER ≤ 72 B | 6985 (≠ ACTIVE), 6982 (chưa PIN), 6700 |
| 50 | RESET_SESSION | – | – | 9000 |
| 60 | PERSONALIZE | `card_id key_id pinLen pin puk[8]` | – | 6985 (≠ BLANK), 6A80, 6700 |
| 61 | SET_CARD_STATE | P1=02/03, `pukLen puk` | – | 63Cx, 6983, 6985, 6A80 |
| 70 | GET_PHOTO_INFO | – | `flags len[2] tag[8] capacity[2] freeMem[2] maxPhoto[2]` (17 B) | 9000 |
| 71 | PHOTO_BEGIN | `len[2] tag[8]` | – | 6982 (chưa PIN), 6A80, **6A84 (thiếu bộ nhớ)** |
| 72 | PHOTO_WRITE | P1P2=offset, data ≤ 200 B | – | 6982, 6A80 (offset lệch) |
| 73 | PHOTO_COMMIT | – | – | 6982, 6A80 (SHA-256 không khớp tag) |
| 74 | PHOTO_READ | P1P2=offset, Le | ≤ 240 B ảnh | 6A82 (chưa có ảnh) |
| 75 | PHOTO_DELETE | – | – | 6982 |

Ảnh chân dung: JPEG 64×64 xám ≤ 3072 B, vùng nhớ bền cấp phát theo nhu cầu (CAP không tốn bộ nhớ ảnh khi chưa có ảnh); ghi lại ảnh dùng lại vùng cũ nếu đủ chỗ. **Thẻ đã nạp applet bản cũ phải nạp lại CAP mới** thì mới có INS 70–75 (bản cũ trả `6D00`).
Trạng thái: 00 BLANK → (PERSONALIZE) 01 INITIALIZED → (SET_CARD_STATE 02) 02 ACTIVE ⇄ 03 BLOCKED (cũng từ INITIALIZED). Cờ bit0 `PIN_MUST_CHANGE`.

## Quyết định cài đặt / độ lệch nhỏ so với spec (chỗ spec chưa nói rõ)

- Hết lượt: lần sai làm bộ đếm về 0 trả luôn `6983` (không phải `63C0`); các lần sau cũng `6983`. Áp dụng cho PIN và PUK.
- VERIFY_PIN: `pinLen` ngoài 6–8 hoặc `Lc != 1+pinLen` → `6700` (không trừ lượt). PIN có ký tự không phải số vẫn được so sánh bình thường (trừ lượt).
- CHANGE_PIN/UNBLOCK_PIN/PERSONALIZE: `Lc` không khớp độ dài khai báo → `6700`; PIN mới sai độ dài (≠6–8) hoặc không phải số, PUK không phải 8 chữ số, card_id/key_id toàn 0 → `6A80`. UNBLOCK kiểm định dạng PIN mới **trước** khi so PUK (không tốn lượt PUK).
- CHANGE_PIN thành công giữ phiên PIN (pinVerified vẫn true, bằng PIN mới). UNBLOCK_PIN thành công đặt pinVerified=false.
- UNBLOCK_PIN, VERIFY_PIN, CHANGE_PIN chỉ khi INITIALIZED/ACTIVE (`6985` với BLANK/BLOCKED).
- SET_CARD_STATE: P1 ∉ {02,03} → `6A80`; chuyển trạng thái không hợp lệ (vd ACTIVE→ACTIVE, BLANK→bất kỳ) → `6985`; ACTIVE chỉ từ INITIALIZED/BLOCKED, BLOCKED chỉ từ INITIALIZED/ACTIVE. Kiểm tra chuyển trạng thái trước khi so PUK. Chuyển sang BLOCKED hủy phiên PIN.
- GET_CARD_INFO ở thẻ BLANK: card_id toàn `00`, pinTries/pukTries = giới hạn (3/5), chưa phải giá trị thật vì PIN/PUK chưa đặt.
- Applet không chặn ký khi còn cờ PIN_MUST_CHANGE (desktop tự ép đổi PIN lần đầu).
- Ký: không phân tích payload (chỉ giới hạn 1–240 B); nhận nhiều chunk (`receiveBytes`) nên chạy được cả khi APDU buffer nhỏ.
- `deselect()` (Java Card API không có `onDeselect`) reset phiên PIN/PUK. Khi có lỗi, APDU buffer bị xóa trắng và giao dịch dở dang bị hủy.

## Bảo mật & giới hạn

- Private key sinh trong PERSONALIZE (`KeyPair.genKeyPair()`), không có lệnh xuất. PERSONALIZE chỉ chạy khi BLANK; không có PIN/PUK mặc định trong mã. Khóa chỉ "công bố" (`hasKey=true`) trong cùng `JCSystem.beginTransaction` với card_id/key_id/PIN/PUK/state.
- PIN/PUK dùng `OwnerPIN` (retry 3 / 5, bộ đếm lưu trên thẻ); bộ đệm APDU xóa sau khi dùng (`Util.arrayFillNonAtomic`).
- **APDU chứa PIN/PUK ở dạng rõ** (không secure messaging / PIN-pad) — chỉ chấp nhận cho đồ án (spec 6.5).
- Không có xác thực quản trị riêng: PUK đóng vai "admin proof" cho UNBLOCK_PIN và SET_CARD_STATE; PERSONALIZE không cần xác thực nào (ai SELECT thẻ BLANK đều cá thể hóa được) — thẻ thật cần GP secure channel / khóa phát hành.
- Chỉ short APDU (Lc ≤ 255); các lệnh có PIN/PUK/PERSONALIZE (≤ 49 B) cần APDU buffer ≥ 5+Lc nhận trọn trong một lần (mọi thẻ/simulator thông dụng đều đáp ứng).
- EEPROM: 2 khóa EC-256 + 2 UUID + 2 OwnerPIN, vài chục byte biến; CAP ≈ 22 KB (kèm ảnh chân dung).

## Cần capability test trên thẻ thật

1. Hỗ trợ `KeyPair.ALG_EC_FP` 256-bit **với tham số đường cong do applet đặt** (một số thẻ chỉ cho curve cố định / yêu cầu đặt tham số trước khi `genKeyPair`; thẻ không cho `setFieldFP`… sẽ làm `install` thất bại).
2. `Signature.ALG_ECDSA_SHA_256` (Java Card ≥ 3.0.1) và `MessageDigest.ALG_SHA_256` (≥ 2.2.2); định dạng chữ ký là DER.
3. `getW` trả điểm không nén 65 byte (không nén/nén phụ thuộc thẻ).
4. Thời gian `genKeyPair` + ký (timeout PC/SC), và `JCSystem.makeTransientByteArray` 80 B RAM.
5. Hành vi `OwnerPIN.update` khi bộ đếm = 0 và khi gọi trong transaction; `OwnerPIN` với `maxPINSize` = 8.
6. Kích thước APDU buffer và có hỗ trợ `receiveBytes` nhiều chunk.

## Kết quả kiểm thử (JCDK simulator, SDK ở `..\SDK`)

`api_classic-3.0.5` biên dịch sạch (cũng sạch với 3.2.0); converter `-target 3.0.5` 0 error/0 warning; trên `jcsw.exe` 73/73 kiểm tra đạt (BLANK → PERSONALIZE → PIN sai/khóa/UNBLOCK/CHANGE → ACTIVE → ký 1–240 B, chữ ký ECDSA P-256 verify đúng bằng BigInteger độc lập → RESET/SELECT lại xóa phiên → BLOCKED → PUK hết lượt).
Lưu ý khi chạy client test: dưới module path của AMService, provider `SunEC` của JDK không nạp được nên `ApduTest` tự verify ECDSA bằng `BigInteger`.
