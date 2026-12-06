# APDU Spec — Desktop ↔ Applet (baseline cho đồ án)

Nguồn: Đặc tả SRC-SRS-001 mục 7. Tài liệu này chốt chi tiết dữ liệu từng lệnh để **applet** (`applet/`) và **desktop** (`com.smartresident.card`) cài đặt khớp tuyệt đối.

- AID: `F0 53 52 43 41 52 44 01` · CLA: `0xB0` · P1/P2 mặc định `00`. Dùng **short APDU** (Lc ≤ 255).
- Phản hồi: `[Data] SW1 SW2`. Desktop luôn kiểm tra SW (không chỉ exception).
- **Algorithm profile (chốt cho bản đồ án, phải qua capability test trên simulator/thẻ thật):**
  ECDSA, đường cong secp256r1 (P-256), băm SHA-256 → Java Card `Signature.ALG_ECDSA_SHA_256`, desktop `SHA256withECDSA`.
  Chữ ký: DER (ASN.1) như `Signature.sign` trả về. Public key: điểm không nén 65 byte `04||X||Y`; desktop bọc thành X.509 SubjectPublicKeyInfo (DER) khi lưu DB.
  Mã thuật toán trong `GET_KEY_INFO`: `0x01` = ECDSA-P256-SHA256.
- PIN: chữ số ASCII `0x30–0x39`, 6–8 ký tự (retry 3). PUK: 8 byte ASCII chữ số (retry 5). PIN/PUK **không bao giờ** được ghi log.
- Trạng thái thẻ (1 byte): `00` BLANK (chưa cá thể hóa) · `01` INITIALIZED · `02` ACTIVE · `03` BLOCKED.
- Cờ (flags, 1 byte): bit0 = `PIN_MUST_CHANGE` (đặt khi PERSONALIZE, xóa khi CHANGE_PIN/UNBLOCK_PIN thành công).
- UUID (card_id, key_id) = 16 byte big-endian (như `UUID.getMostSigBits/LeastSigBits`).

## Danh mục lệnh

| INS | Tên | Data vào (Lc) | Data ra | Điều kiện / SW lỗi |
|---|---|---|---|---|
| 10 | GET_CARD_INFO | – | `card_id[16] ‖ verMajor[1] ‖ verMinor[1] ‖ state[1] ‖ flags[1] ‖ pinTriesLeft[1] ‖ pukTriesLeft[1]` (22 byte) | Applet đã SELECT. Thẻ BLANK trả card_id toàn `00`. |
| 11 | GET_CARD_STATE | – | `state[1]` | – |
| 20 | VERIFY_PIN | `pinLen[1] ‖ pin` | – | Sai: `63Cx` (x = số lần còn lại). Hết lượt: `6983`. Thẻ chưa INITIALIZED/ACTIVE: `6985`. Sai độ dài: `6700`. Đúng → pinVerified=true. |
| 21 | CHANGE_PIN | `newLen[1] ‖ newPin` | – | Yêu cầu pinVerified, nếu không `6982`. PIN mới sai định dạng: `6A80`. Thành công: reset retry, xóa flag PIN_MUST_CHANGE. |
| 22 | UNBLOCK_PIN | `pukLen[1] ‖ puk ‖ newLen[1] ‖ newPin` | – | PUK sai: `63Cx` (x = lượt PUK còn lại); PUK hết lượt: `6983`. Đúng: đặt PIN mới, reset retry PIN, pinVerified=false. |
| 30 | GET_PUBLIC_KEY | – (P1=00) | 65 byte `04‖X‖Y` | Chưa có key: `6A82`. |
| 31 | GET_KEY_INFO | – | `key_id[16] ‖ algorithm[1] ‖ keySizeBits[2] ‖ fingerprint[32]` (51 byte; fingerprint = SHA-256 của 65 byte public key) | Chưa có key: `6A82`. |
| 40 | SIGN_CHALLENGE | `payload` (1–240 byte, TLV canonical, xem dưới) | chữ ký DER (≤ 72 byte) | Yêu cầu state ACTIVE (`6985` nếu không) và pinVerified (`6982`). Applet ký SHA-256(payload). Thẻ BLOCKED: `6985`. |
| 41 | SIGN_TRANSACTION | `payload` (1–240 byte) | chữ ký DER | Như 40. |
| 50 | RESET_SESSION | – | – | Xóa pinVerified. Luôn `9000`. |
| 60 | PERSONALIZE | `card_id[16] ‖ key_id[16] ‖ pinLen[1] ‖ pin ‖ puk[8]` | – | Chỉ khi state=BLANK (`6985` nếu đã cá thể hóa). Ghi card_id/key_id, đặt PIN+PUK, **sinh cặp khóa trên thẻ**, state=INITIALIZED, flags.PIN_MUST_CHANGE=1. |
| 61 | SET_CARD_STATE | P1 = state mới (`02` ACTIVE hoặc `03` BLOCKED); data `pukLen[1] ‖ puk` | – | Cần PUK (admin proof) đúng, không hard-code. ACTIVE chỉ từ INITIALIZED/BLOCKED; PUK sai `63Cx`. |
| 70 | GET_PHOTO_INFO | – | `flags[1] ‖ len[2] ‖ tag[8] ‖ capacity[2] ‖ freeMem[2] ‖ maxPhoto[2]` (17 byte). flags: bit0 = đã có ảnh, bit1 = đang ghi dở. `tag` = 8 byte đầu SHA-256(ảnh); `freeMem` = `JCSystem.getAvailableMemory(PERSISTENT)` (tối đa 32767) | Không cần PIN. |
| 71 | PHOTO_BEGIN | `len[2] ‖ tag[8]` | – | Cần PIN (`6982`). `len` 1..3072 (`6A80`). Ảnh cũ bị xóa; vùng nhớ cũ đủ lớn thì dùng lại, không thì cấp phát mới. Thiếu bộ nhớ bền: `6A84` (không đổi gì). |
| 72 | PHOTO_WRITE | P1P2 = offset; data 1..200 byte | – | Cần PIN và đã BEGIN. Offset phải nối tiếp đúng vị trí đã ghi, không vượt `len` (`6A80`). Chia nhiều APDU, mỗi lệnh ≤ 200 byte. |
| 73 | PHOTO_COMMIT | – | – | Cần PIN. Phải đã ghi đủ `len`; thẻ tự tính SHA-256 và so với `tag` (sai → `6A80`, ảnh bị bỏ). |
| 74 | PHOTO_READ | P1P2 = offset; Le | ≤ 240 byte ảnh | Không cần PIN. Chưa có ảnh: `6A82`. |
| 75 | PHOTO_DELETE | – | – | Cần PIN. Ghi đè 0 rồi bỏ vùng nhớ để giải phóng bộ nhớ bền. |

CLA sai → `6E00`; INS lạ → `6D00`; lỗi khác → `6F00`.

### Ảnh chân dung trên thẻ (INS 70–75)

- Nội dung: JPEG **64×64 px, thang xám**, thường ~1–1,5 KB, tối đa **3072 byte**. Bản đầy đủ nằm ở PostgreSQL (`resident_photo`), thẻ chỉ giữ bản tối giản.
- Quy trình ghi (desktop `CardService.writePhoto`): `GET_PHOTO_INFO` → máy **kiểm tra bộ nhớ trống trước** (đủ nếu `len ≤ capacity` — dùng lại vùng cũ — hoặc `freeMem ≥ len + 256` byte dự phòng; thiếu thì báo lỗi, không gửi gì) → `VERIFY_PIN` → `PHOTO_BEGIN` → `PHOTO_WRITE` × ⌈len/200⌉ → `PHOTO_COMMIT` → `GET_PHOTO_INFO` đối chiếu `len` và `tag`.
- Ghi dở (rút thẻ giữa chừng) không để lại ảnh hỏng: ảnh cũ đã bị xóa ở BEGIN, ảnh mới chỉ có hiệu lực sau COMMIT với hash đúng; `flags.bit1` báo trạng thái ghi dở và ghi lại từ BEGIN.
- Ảnh giống hệt ảnh trên thẻ (cùng `tag`) thì desktop **không ghi lại** để tiết kiệm số lần ghi EEPROM.
- Thêm SW: `6A84` không đủ bộ nhớ bền.

## Status word (mục 7.4)

`9000` OK · `6A84` không đủ bộ nhớ (ghi ảnh) · `6700` sai độ dài · `6982` chưa thỏa bảo mật (chưa PIN) · `6983` phương thức xác thực bị khóa · `6985` điều kiện không thỏa · `6A80` dữ liệu sai · `6A82` không có đối tượng · `6D00` INS lạ · `6E00` CLA lạ · `63Cx` sai, còn x lần · `6F00` lỗi không xác định.

## Payload ký (TLV nhị phân, version hóa) — mục 7.5

Desktop dựng payload canonical, applet ký nguyên văn. **Cùng một byte-array** được lưu `signature_record.payload` / băm `payload_hash` (SHA-256) và verify ở desktop.

```
payload = version[1]=0x01 ‖ TLV*
TLV     = tag[1] ‖ len[1] ‖ value[len]
```

| Tag | Trường | Giá trị |
|---|---|---|
| 01 | operation_code | 2 byte: `0001` CARD_AUTH, `0002` CARD_PRESENCE, `0003` PAYMENT, `0004` PARCEL_HANDOVER, `0005` FACILITY_CHECKIN, `0006` FACILITY_CHECKOUT |
| 02 | card_id | 16 byte |
| 03 | key_id | 16 byte |
| 04 | challenge_id | 16 byte (UUID) |
| 05 | nonce | 16–32 byte (SecureRandom) |
| 06 | timestamp | 8 byte epoch millis (big-endian) |
| 07 | transaction_id | 16 byte (UUID) — nghiệp vụ giao dịch |
| 08 | amount_minor | 8 byte signed big-endian (VND = đồng) |
| 09 | currency | 3 byte ASCII |
| 0A | merchant_or_service_id | 16 byte UUID hoặc UTF-8 ≤ 32 byte |
| 0B | reference | UTF-8 ≤ 48 byte (mã booking / mã bưu phẩm …) |

Thứ tự tag luôn **tăng dần**; mỗi tag tối đa 1 lần. Không dùng chuỗi hiển thị/locale. `CanonicalPayload` (desktop, `com.smartresident.crypto`) là bộ dựng/phân tích duy nhất; applet không phân tích nội dung (chỉ giới hạn độ dài) — việc ràng buộc ngữ cảnh do verifier kiểm tra.

## Giới hạn demo (ghi rõ theo 6.5)

APDU chứa PIN đi dạng rõ qua PC/SC; thực tế cần secure messaging / PIN-pad. Applet là **tham chiếu đồ án**: phải qua capability test (ECDSA, SHA-256, EEPROM) trên simulator JCDK và thẻ vật lý trước khi chốt.
