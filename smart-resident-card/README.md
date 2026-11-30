# Smart Resident Card — Giai đoạn 1–2

Thẻ cư dân thông minh: **Java Card Applet** + **ứng dụng Java Swing (FlatLaf)** + **PostgreSQL**.

```
smart-resident-card/
├── applet/src/smartresident/SmartResidentApplet.java   Java Card Applet (Eclipse)
├── database/schema.sql, seed.sql                       CSDL PostgreSQL
└── desktop/                                            Ứng dụng Maven (Java 17)
    └── src/main/java/com/smartresident/{model,db,card,ui}
```

## 1. Cơ sở dữ liệu

```bash
createdb -U postgres smart_resident
psql -U postgres -d smart_resident -f database/schema.sql
psql -U postgres -d smart_resident -f database/seed.sql      # dữ liệu mẫu (tùy chọn)
```
Sửa `desktop/src/main/resources/db.properties` (hoặc đặt file `db.properties` cạnh nơi chạy) cho đúng URL, user, mật khẩu.

Bảng: `apartments`, `residents` (mã `CD000001`… tự sinh), `cards` (trạng thái ACTIVE/LOCKED/REVOKED,
mỗi cư dân chỉ có 1 thẻ ACTIVE/LOCKED nhờ unique index), `card_logs` (lịch sử thẻ).

## 2. Applet trên Eclipse

1. Tạo **Java Card Project** (Java Card Tools/JCDK 2.2.2 trở lên), thêm package `smartresident`, chép file applet vào.
2. Package AID: `F0 53 52 43 41 52 44`; **Applet AID: `F0 53 52 43 41 52 44 01`** (phải khớp `CardService.AID`).
3. Build ra file `.cap` rồi nạp lên thẻ (ví dụ GlobalPlatformPro: `gp --install SmartResidentApplet.cap`).

Giao thức APDU (CLA `B0`) — chi tiết ở phần chú thích đầu file applet:

| INS | Lệnh | Điều kiện |
|---|---|---|
| 01 | INIT: ghi mã cư dân, PIN (4–8 số), PUK (8 số) | thẻ trống |
| 02 / 03 | VERIFY_PIN / CHANGE_PIN | đã khởi tạo |
| 04 | UNBLOCK_PIN (PUK + PIN mới) | đã khởi tạo |
| 05 | RESET_CARD (PUK) — xóa thẻ để cấp lại | đã khởi tạo |
| 06 / 07 / 08 | GET_STATUS / GET_CODE (công khai) / LOGOUT | — |
| 10 / 11 / 12 | WRITE_INFO / READ_INFO / GET_INFO_LEN (tối đa 480 byte) | PIN đã xác thực |

PIN sai tối đa 3 lần (SW `63Cx` = còn x lần, `6983` = khóa); PUK tối đa 5 lần.

### 2b. Chạy trên Java Card Simulator (JCDK 26)

Ứng dụng desktop dùng PC/SC nên **không cần sửa mã** để chạy với simulator: JCDK cung cấp driver biến simulator
thành một đầu đọc PC/SC (mặc định simulator lắng nghe `localhost:9025`).

1. **Nạp applet bằng Eclipse:** mở *Java Card View* → chuột phải `Java_Card_Simulator_1` → **Start** → trong Console
   bấm **Connect** → chọn **Load CAP** rồi **Install** (Applet AID `F0 53 52 43 41 52 44 01`, lớp `smartresident.SmartResidentApplet`).
2. **Cài driver PC/SC:**
   - *Windows 10/11 x64* (cần quyền Administrator): mở Command Prompt, `cd <thư mục simulator>\drivers\PCSC`, chạy
     `jcdkPCSCCtrl.exe install` rồi `jcdkPCSCCtrl.exe add 0`. Trong Device Manager sẽ thấy "Oracle Java Card PCSC Reader"
     (chỉ thêm được 1 đầu đọc).
   - *Linux:* cài `pcscd`, tạo `/etc/reader.conf.d/jcsdk_config` với `FRIENDLYNAME "Oracle JCSDK PCSC Reader Demo 1"`,
     `DEVICENAME 127.0.0.1:9025`, `LIBPATH <simulator>/drivers/IFDHandler/libjcsdkifdh.so`, rồi `sudo systemctl restart pcscd`.
3. Mở ứng dụng, chọn đầu đọc "Oracle Java Card PCSC Reader" → **Kết nối thẻ**.

Lưu ý: (a) trên Linux, `pcscd` chiếm cổng của simulator nên Eclipse Console và ứng dụng có thể không dùng chung một cổng
cùng lúc — hãy nạp/cài applet trước; (b) khi tắt simulator, Windows có thể vẫn báo còn thẻ (lỗi đã biết của driver),
khi đó khởi động lại simulator rồi bấm Làm mới → Kết nối lại.

## 3. Ứng dụng desktop

```bash
cd desktop
mvn compile exec:java            # chạy trực tiếp
mvn package                      # tạo target/smart-resident-desktop-1.0.0-shaded.jar
java -jar target/smart-resident-desktop-1.0.0-shaded.jar
```
Cần JDK 17+, đầu đọc thẻ PC/SC (Linux: cài `pcscd`). Chọn đầu đọc ở thanh trên cùng → **Kết nối thẻ**.

## 4. Kịch bản demo

**Giai đoạn 1 — tab "Công cụ thẻ":** khởi tạo thẻ (mã, PIN, PUK) → xác thực PIN → ghi/đọc thông tin cư dân →
nhập sai PIN 3 lần (thẻ khóa) → mở khóa bằng PUK → đổi PIN. Khung bên phải hiển thị nhật ký APDU.

**Giai đoạn 2:** tab "Căn hộ" và "Cư dân" (thêm/sửa/xóa/tìm kiếm) → tab "Thẻ cư dân": **Cấp thẻ mới**
(chọn cư dân, cắm thẻ, ứng dụng khởi tạo thẻ + ghi thông tin + lưu CSDL), **Khóa/Mở khóa/Thu hồi**,
**Đặt lại PIN (PUK)**, **Lịch sử**. Tab "Công cụ thẻ" → "Đọc mã thẻ và tra cứu CSDL" kiểm tra thẻ với CSDL.

## 5. Ghi chú thiết kế

- Khóa/mở khóa/thu hồi là **trạng thái trong CSDL**; các giai đoạn sau (tiện ích, dịch vụ, thanh toán) sẽ từ chối thẻ không ACTIVE.
- PUK đang lưu rõ trong cột `cards.puk` để quản trị viên đặt lại PIN → **Giai đoạn 6 sẽ mã hóa bằng AES**.
  PIN hiện truyền APDU dạng rõ → Giai đoạn 6 bổ sung kênh bảo mật/RSA.
- Thông tin cư dân trên thẻ là văn bản UTF-8 `v1|họ tên|ngày sinh|giới tính|CCCD|căn hộ|điện thoại`; mã cư dân đọc được không cần PIN.
- Các thao tác thẻ và CSDL chạy đồng bộ trên luồng giao diện (đủ nhanh với CSDL cục bộ).
