# Icon Font Awesome Free trong Smart Resident Card

Ứng dụng dùng icon **Font Awesome Free 6.x (SVG)**, lưu ở `desktop/src/main/resources/icons/fa/<tên>.svg`
và nạp bằng `com.smartresident.ui.theme.Icons` (FlatSVGIcon của flatlaf-extras, đổi màu bằng ColorFilter).

## Attribution / giấy phép
Icon thuộc Font Awesome Free, giấy phép **CC BY 4.0** — https://fontawesome.com/license/free
(Copyright Fonticons, Inc.). Bản sao thông báo nằm ở `desktop/src/main/resources/icons/fa/LICENSE.txt`;
mỗi file SVG giữ nguyên dòng chú thích bản quyền gốc. Khi phát hành (README/About) cần nêu:
"Icons: Font Awesome Free by Fonticons, Inc. (CC BY 4.0)".

## Dùng trong code
```java
Icon i = Icons.get("user", 16);                       // màu xám phụ mặc định (Theme.TEXT_SECONDARY)
Icon w = Icons.get("check", 14, Color.WHITE);         // chỉ định màu
Icon r = Icons.get("regular-circle", 12, Theme.TEXT); // style regular: tiền tố "regular-"; brands: "brands-"
JButton b = Buttons.primary("Thêm cư dân", "plus");   // nút kèm icon (tên icon, không có .svg)
```
Icon được cache theo (tên, cỡ, màu). Thiếu file -> icon rỗng cùng kích thước + một dòng cảnh báo trên stderr
(`[Icons] Thiếu icon 'xxx'`), **không** ném lỗi.

## Thêm icon mới
Tìm tên tại https://fontawesome.com/search?o=r&m=free (chọn Free), rồi (PowerShell, từ gốc dự án):
```powershell
.\tools\fa-icon.ps1 user                       # solid (mặc định) -> icons/fa/user.svg
.\tools\fa-icon.ps1 user,house,gear            # nhiều icon một lần
.\tools\fa-icon.ps1 circle -Style regular      # -> icons/fa/regular-circle.svg
.\tools\fa-icon.ps1 github -Style brands       # -> icons/fa/brands-github.svg
.\tools\fa-icon.ps1 user -Force                # tải lại, ghi đè
```
Script tải từ `https://raw.githubusercontent.com/FortAwesome/Font-Awesome/6.x/svgs/<style>/<tên>.svg`;
báo lỗi rõ (HTTP 404 + URL) nếu tên không tồn tại trong style đó và thoát mã 1. Nhớ commit file SVG mới.

## Icon đã có (solid, trừ khi ghi chú)
Sidebar: gauge, users, building, id-card, shield-halved, spa, calendar-check, wallet, box, headset, user-gear, chart-column, scroll, gear
(thay thế/bổ sung: house, house-user, dumbbell, person-swimming, futbol, utensils, screwdriver-wrench, users-gear, chart-line, chart-pie, clipboard-list, clipboard-check, file-lines, warehouse, boxes-stacked, box-open, truck, ticket, receipt, hand-holding-dollar, coins, money-bill-wave, money-bill-transfer, calendar, calendar-days, handshake, building-user, address-card, id-badge).
Topbar/chip: plug, database, server, user, user-shield, user-lock, user-check, user-xmark, user-plus, microchip, sim-card, wifi, tower-broadcast, link, link-slash, bell, moon, sun.
Nút/hành động: plus, circle-plus, minus, pen, pen-to-square, pen-nib, trash, ban, lock, lock-open, unlock-keyhole, key, fingerprint, rotate, rotate-left, rotate-right, arrows-rotate, magnifying-glass, filter, arrow-right-from-bracket, right-to-bracket, door-open, check, xmark, download, upload, file-export, print, copy, floppy-disk, eye, eye-slash, signature, file-signature, qrcode, credit-card, clock, clock-rotate-left, hourglass-half, location-dot, phone, envelope, cube, layer-group, list, table-list, table-cells-large, inbox, ellipsis, ellipsis-vertical.
Trạng thái/điều hướng: circle-info, circle-check, circle-xmark, circle-exclamation, circle-question, triangle-exclamation, spinner, circle, circle-dot, chevron-left, chevron-right, angle-left, angle-right, angle-up, angle-down, angles-left, angles-right, caret-down, arrow-left, arrow-right, arrow-up, arrow-down, sort, sort-up, sort-down, shield, wrench, broom, bolt, file-csv, file-pdf.
Regular: regular-circle, regular-calendar, regular-clock.

## Kiểm tra giao diện
`tools/ui-shot.sh com.smartresident.ui.UiGallery --png docs/ui-preview` render toàn bộ component ra PNG (xem `docs/ui-preview/`).
