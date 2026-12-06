# Smart Resident Card – Figma UI/UX Blueprint (Java Swing + FlatLaf)

Nguồn: `Dac_ta_chuc_nang_Smart_Resident_Card.md` (SRC-SRS-001, FR-01..FR-26, UI-01..UI-15). Không thêm nghiệp vụ ngoài tài liệu.

## 1. Vai trò & quyền (mục 3.2) → quyết định menu Sidebar
| Vai trò | Menu hiển thị |
|---|---|
| Admin | tất cả |
| Manager | Dashboard, Cư dân, Căn hộ, Thẻ, Xác thực thẻ, Tiện ích, Booking, Bưu phẩm, Yêu cầu DV, Báo cáo, Audit (theo phạm vi) |
| Reception | Dashboard, Xác thực thẻ, Bưu phẩm, Yêu cầu DV, Báo cáo (phạm vi) |
| Security | Dashboard, Thẻ (khóa), Xác thực thẻ, Tiện ích/Booking, Báo cáo (phạm vi) |
| Finance | Dashboard, Xác thực thẻ, Ví & thanh toán, Báo cáo (phạm vi) |
| Facility Staff | Dashboard, Xác thực thẻ, Tiện ích/Booking, Yêu cầu DV, Báo cáo (phạm vi) |

Nút không đủ quyền: ẩn (hỗ trợ UX; quyền thật kiểm ở service layer).

## 2. Màn hình (UI-01..UI-15) ↔ FR
| Mã | Màn hình | FR | Thành phần chính |
|---|---|---|---|
| UI-01 | Đăng nhập | 01,02 | username/password, lỗi, panel cấu hình DB (chỉ Admin), trạng thái LOCKED/DISABLED |
| UI-02 | Dashboard | 25 | KPI: cư dân active, thẻ active/blocked, booking hôm nay, giao dịch, bưu phẩm chờ |
| UI-03 | Cư dân | 03 | bảng + tìm/lọc, form thêm/sửa, chi tiết (căn hộ, thẻ), đổi trạng thái |
| UI-04 | Căn hộ | 04 | bảng tòa/tầng/căn, form, cư dân liên quan, chỉ INACTIVE (không xóa) |
| UI-05 | Thẻ thông minh | 05-08 | reader selector, card status, chi tiết + lịch sử vòng đời, wizard cấp phát, khóa/thu hồi/cấp lại |
| UI-06 | Xác thực thẻ | 09-13 | trạng thái reader, thông tin thẻ, PIN, kết quả challenge, key_id/public key (dạng kỹ thuật) |
| UI-07 | Tiện ích | 14 | bảng danh mục, form (mã, loại, vị trí, sức chứa, giờ, phí) |
| UI-08 | Booking / Check-in | 15,16 | lịch/bảng booking, tạo/hủy, check-in/out bằng thẻ, override có lý do |
| UI-09 | Ví & thanh toán | 17-20 | số dư, nạp tiền, tạo thanh toán + ký, lịch sử/đối soát |
| UI-10 | Bưu phẩm | 21,22 | tiếp nhận, danh sách chờ, xác thực người nhận, bàn giao |
| UI-11 | Yêu cầu dịch vụ | 23 | tạo, phân công, đổi trạng thái NEW→ASSIGNED→IN_PROGRESS→RESOLVED→CLOSED, lịch sử |
| UI-12 | Người dùng & phân quyền | 24 | bảng user, role/permission, bật/tắt, lịch sử |
| UI-13 | Báo cáo | 25 | bộ lọc thời gian, bảng/biểu đồ, xuất CSV/PDF |
| UI-14 | Audit log | 26 | lọc actor/action/entity/outcome/time, chi tiết |
| UI-15 | Cấu hình | – | DB, reader, timeout, AID, chính sách PIN/challenge, thuật toán |

## 3. Layout (mục 8.1)
Cửa sổ 1366×768 (min 1100×680). Sidebar 220px (JPanel + nút) | Topbar 56px (tên màn hình, user/role, reader status, DB status) | Content (JScrollPane) | Status bar 28px.
Swing: JFrame → BorderLayout; Sidebar WEST, Topbar NORTH, CardLayout CENTER, StatusBar SOUTH.

## 4. Design system (FlatLaf-friendly)
- Lưới 8px; spacing 4/8/12/16/24/32; bo góc 6 (FlatLaf `arc`), viền 1px.
- Font: Segoe UI (Windows) / Inter fallback; 12 body, 13 label, 14 table header, 16 section, 20 title.
- Màu: Primary #2563EB; Success #16A34A (ACTIVE); Warning #D97706 (PENDING); Danger #DC2626 (LOCKED/REVOKED/lỗi); Neutral #6B7280 (INACTIVE); nền Light #F8FAFC, surface #FFF, border #E2E8F0, text #0F172A. Dark: bg #0F172A, surface #1E293B.
- Badge trạng thái theo 8.1: xanh/vàng/đỏ/xám.
- Icon: 16/20px, bộ line (FlatLaf SVG icon).
- Không animation phức tạp; loading = spinner/JProgressBar.

## 5. Component dùng lại
Button (primary/secondary/danger/text, 4 trạng thái), TextField, PasswordField, ComboBox, DatePicker, Spinner, TextArea, Checkbox/Toggle, Table (header, hàng chọn, zebra, sort), Pagination, SearchBar+Filter, Tabs (JTabbedPane), Badge, Sidebar item, Topbar, StatusBar, KPI card, Dialog (info/confirm/form/PIN), Toast/inline message, Empty state, Loading, Stepper (wizard cấp thẻ), Reader status chip.

## 6. Dialog & luồng đặc thù
- PIN dialog: JPasswordField, số lần thử còn lại, xóa sau submit.
- Wizard cấp thẻ (FR-06, 10 bước): Chọn cư dân → Kết nối thẻ → Xác nhận AID → Khởi tạo → PIN ban đầu → Sinh khóa → Đăng ký public key → Đổi PIN → Challenge → Kích hoạt.
- Khóa/thu hồi thẻ: chọn lý do LOST/STOLEN/DAMAGED/EXPIRED/OTHER + xác nhận.
- Mở khóa PIN (FR-11): xác minh danh tính + admin/PUK + lý do.
- Xác nhận ký giao dịch (FR-13/19): hiển thị đúng merchant/nội dung/số tiền được ký (không sửa sau ký).
- Xác nhận xóa/đảo: REVERSAL ví, hoàn tác bàn giao (cần quyền + lý do).

## 7. Trạng thái (8.3, 11)
Card state chip: NO_READER, NO_CARD, CARD_DETECTED, APPLET_SELECTED, PIN_VERIFIED, CARD_BLOCKED, CARD_REVOKED, ERROR.
Thông báo lỗi nghiệp vụ (kèm correlation_id, không SQL/stack): DB_CONNECTION_ERROR, READER_NOT_FOUND, CARD_NOT_PRESENT, APPLET_NOT_SUPPORTED, PIN_INVALID, PIN_BLOCKED, CARD_BLOCKED/REVOKED, SIGNATURE_INVALID, CHALLENGE_EXPIRED/REPLAY_DETECTED, INSUFFICIENT_BALANCE, DUPLICATE_REQUEST, TRANSACTION_FAILED.
Mỗi màn danh sách có: Loading, Empty, Error, Success (toast).

## 8. Navigation flow
Login → (thành công) Main shell theo quyền → Sidebar chuyển màn.
Luồng chính: Cư dân → Cấp thẻ (wizard) → Xác thực thẻ → Booking/Check-in | Ví/Thanh toán | Bưu phẩm bàn giao.
Khóa thẻ mất: Thẻ → Khóa (DB trước) → cấp lại (key mới).
Logout → Login.

## 9. Cấu trúc file Figma đề xuất (Pages)
1. Cover & Analysis  2. Design System  3. Components  4. App Shell/Layout  5. Screens UI-01..15 (frame 1366×768)  6. Dialogs & Forms  7. States (loading/empty/error)  8. Navigation Flow
