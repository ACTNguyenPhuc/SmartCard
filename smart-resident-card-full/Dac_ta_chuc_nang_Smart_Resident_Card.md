**TÀI LIỆU ĐẶC TẢ YÊU CẦU PHẦN MỀM**

**HỆ THỐNG THẺ CƯ DÂN  
THÔNG MINH**

SMART RESIDENT CARD

Ứng dụng Desktop Java Swing + FlatLaf  
PostgreSQL Database + Java Card Applet

| **Thông tin tài liệu** | **Giá trị**                                                   |
|------------------------|---------------------------------------------------------------|
| **Mã tài liệu**        | SRC-SRS-001                                                   |
| **Phiên bản**          | 1.0 – Bản đặc tả đề xuất                                      |
| **Ngày lập**           | 06/12/2026                                                    |
| **Trạng thái**         | Dự thảo baseline để phân tích, thiết kế và triển khai         |
| **Nền tảng**           | Desktop Windows/Linux; Java 17; PostgreSQL; Java Card / PC/SC |

*Tài liệu phục vụ đồ án / dự án phát triển Smart Resident Card*

# QUẢN LÝ TÀI LIỆU

| **Phiên bản** | **Ngày**   | **Nội dung thay đổi**                                                  | **Người thực hiện** |
|---------------|------------|------------------------------------------------------------------------|---------------------|
| 1.0           | 06/12/2026 | Khởi tạo đặc tả chức năng, kiến trúc, giao tiếp thẻ và mô hình dữ liệu | Nhóm phát triển     |

*Căn cứ xây dựng: mô tả đề tài Smart Resident Card; sơ đồ tạo/thẩm định chữ ký số do người dùng cung cấp; tài liệu TECH_STACK_REQUIREMENTS.md. Các nghiệp vụ trong tài liệu là đặc tả đề xuất, không khẳng định toàn bộ chức năng đã có trong mã nguồn.*

# Mục lục

- 1\. Giới thiệu và phạm vi

- 2\. Tổng quan hệ thống và kiến trúc

- 3\. Tác nhân, vai trò và phân quyền

- 4\. Yêu cầu chức năng chi tiết

- 5\. Quy trình nghiệp vụ tổng thể

- 6\. Đặc tả bảo mật và chữ ký số

- 7\. Giao tiếp Desktop – Java Card qua APDU

- 8\. Đặc tả giao diện Desktop

- 9\. Mô hình dữ liệu PostgreSQL

- 10\. Yêu cầu phi chức năng

- 11\. Quy tắc kiểm tra và xử lý lỗi

- 12\. Kiểm thử và tiêu chí nghiệm thu

- 13\. Phạm vi triển khai theo giai đoạn

- 14\. Các quyết định cần chốt trước khi triển khai

- Phụ lục A. Danh mục yêu cầu

- Phụ lục B. Thuật ngữ

- Phụ lục C. Checklist triển khai kỹ thuật

*Ghi chú: số trang có thể thay đổi sau khi cập nhật nội dung trong Word. Các mã FR/NFR/BR được dùng thống nhất xuyên suốt tài liệu.*

# 1. GIỚI THIỆU VÀ PHẠM VI

## 1.1. Mục đích tài liệu

Tài liệu mô tả yêu cầu chức năng, quy tắc nghiệp vụ, luồng xử lý, giao diện, dữ liệu, giao tiếp APDU và yêu cầu bảo mật của hệ thống thẻ cư dân thông minh. Đây là baseline để nhóm phát triển phân tích, thiết kế cơ sở dữ liệu, xây dựng ứng dụng desktop, lập trình Java Card Applet và kiểm thử tích hợp.

## 1.2. Bối cảnh bài toán

Chung cư/khu đô thị cần một phương tiện định danh thống nhất để nhận diện cư dân, xác nhận quyền sử dụng tiện ích, quản lý giao dịch nội khu, tiếp nhận bưu phẩm và ghi nhận các dịch vụ cư dân. Thẻ thông minh chứa chip được dùng như một thông tin xác thực phần cứng; ứng dụng desktop quản lý dữ liệu nghiệp vụ và kết nối đầu đọc thẻ; PostgreSQL lưu hồ sơ và nhật ký tập trung.

## 1.3. Mục tiêu hệ thống

- Định danh cư dân và liên kết cư dân với căn hộ, thẻ, trạng thái cư trú.

- Cấp phát, cá thể hóa, kích hoạt, khóa, thu hồi và thay thế thẻ thông minh.

- Xác thực thẻ bằng PIN và chữ ký số theo hai vai trò bảo mật tách biệt.

- Đăng ký, đặt lịch, xác nhận và thống kê việc sử dụng tiện ích chung.

- Hỗ trợ ví nội khu / thanh toán mô phỏng, tra cứu và đối soát lịch sử giao dịch.

- Quản lý bưu phẩm, yêu cầu dịch vụ và các lần xác nhận của cư dân.

- Áp dụng phân quyền theo vai trò và lưu vết những thao tác quan trọng.

## 1.4. Phạm vi chức năng

| **Trong phạm vi phiên bản đồ án**                                       | **Ngoài phạm vi / chưa cam kết**                                                |
|-------------------------------------------------------------------------|---------------------------------------------------------------------------------|
| Quản lý người dùng desktop, vai trò, cư dân, căn hộ và thẻ.             | Tích hợp hệ thống quản lý cư dân/ERP bên ngoài.                                 |
| Applet Java Card: thông tin thẻ, PIN, số lần thử, khóa PIN, tạo chữ ký. | Phát hành chứng thư số theo hạ tầng PKI quốc gia hoặc CA thương mại.            |
| Xác thực challenge–response bằng chữ ký số; kiểm tra chữ ký giao dịch.  | Thanh toán ngân hàng, kết nối cổng thanh toán thật, quyết toán tài chính.       |
| Quản lý tiện ích, đặt lịch, check-in/check-out và nhật ký sử dụng.      | Điều khiển trực tiếp cổng/barrier/thang máy thật nếu chưa có thiết bị tích hợp. |
| Ví nội khu ở chế độ online, ghi sổ giao dịch tại PostgreSQL.            | Thanh toán offline khi desktop mất kết nối DB.                                  |
| Bưu phẩm, yêu cầu dịch vụ, báo cáo và audit log.                        | Ứng dụng mobile, NFC điện thoại, sinh trắc học.                                 |

## 1.5. Giả định và ràng buộc

- Mỗi thẻ đang hoạt động được liên kết với một cư dân tại một thời điểm; cư dân có thể được cấp thẻ mới khi thẻ cũ đã thu hồi.

- Máy desktop có đầu đọc thẻ tương thích PC/SC và middleware/driver phù hợp. Trên Linux cần dịch vụ pcscd; simulator cần driver PC/SC tương ứng.

- PostgreSQL là nguồn dữ liệu nghiệp vụ chính. Giao dịch ví, booking và lịch sử được lưu tại database, không phụ thuộc dữ liệu lưu trong chip.

- Thẻ lưu khóa riêng không xuất được, mã định danh tham chiếu và dữ liệu cần thiết để xác thực. Không lưu PIN dạng rõ trong database.

- Hệ thống chạy online khi xác nhận booking, ghi giao dịch hoặc tra cứu dữ liệu mới nhất; chế độ offline chưa nằm trong baseline.

- Thuật toán chữ ký số cuối cùng phụ thuộc khả năng API/crypto của JCDK, simulator và thẻ vật lý mục tiêu; phải qua kiểm thử tương thích trước khi khóa thiết kế.

# 2. TỔNG QUAN HỆ THỐNG VÀ KIẾN TRÚC

## 2.1. Các thành phần

| **Thành phần**              | **Công nghệ / trách nhiệm**                                                                           |
|-----------------------------|-------------------------------------------------------------------------------------------------------|
| Desktop Client              | Java Swing, FlatLaf; màn hình quản trị; điều phối use case; hiển thị kết quả và báo cáo.              |
| Application / Service Layer | Xử lý quy tắc nghiệp vụ, xác thực phiên, phân quyền, kiểm tra dữ liệu, điều phối database và thẻ.     |
| Card Reader Adapter         | Java Smart Card I/O (javax.smartcardio), PC/SC; dò reader, connect, transmit APDU, xử lý status word. |
| Java Card Applet            | Chạy trên chip/simulator; giữ PIN object và retry counter; quản lý key pair; xác thực và ký dữ liệu.  |
| PostgreSQL                  | Lưu người dùng, cư dân, căn hộ, thẻ/public key, tiện ích, ví, giao dịch, bưu phẩm, dịch vụ, audit.    |
| Development Environment     | Eclipse IDE + Java Card SDK/JCDK; Maven cho desktop; simulator tùy chọn để phát triển/demo.           |

![Hình 1. Kiến trúc triển khai logic đề xuất](smart_resident_md_media/media/image1.png)

Hình 1. Kiến trúc triển khai logic đề xuất.

## 2.2. Nguyên tắc phân lớp

- UI không chứa SQL trực tiếp và không tự đóng gói APDU. UI gọi service theo use case.

- Service điều phối giao dịch nghiệp vụ, kiểm tra quyền và gọi repository hoặc CardService.

- Repository chịu trách nhiệm truy cập PostgreSQL qua JDBC/DAO, sử dụng PreparedStatement và transaction.

- CardService đóng gói lệnh APDU, kiểm tra SW1/SW2 và trả kết quả đã chuẩn hóa cho service.

- Applet chỉ thực hiện thao tác bảo mật và dữ liệu thuộc phạm vi thẻ; không thay thế database quản lý nghiệp vụ.

## 2.3. Định danh và khóa thẻ

| **Thuộc tính**           | **Quy định đề xuất**                                                                |
|--------------------------|-------------------------------------------------------------------------------------|
| card_id                  | UUID nội bộ trong database; khóa chính của bản ghi thẻ.                             |
| card_number              | Mã thẻ hiển thị; duy nhất, không dùng làm bí mật xác thực.                          |
| resident_id              | Khóa ngoại liên kết chủ thẻ hiện tại.                                               |
| key_id                   | Định danh phiên bản khóa; cho phép thay mới khóa khi cấp lại thẻ.                   |
| AID / Applet             | Định danh applet được SELECT trước khi gửi lệnh nghiệp vụ.                          |
| Private key              | Sinh/lưu trong chip nếu applet và card hỗ trợ; tuyệt đối không ghi vào DB hoặc log. |
| Public key / certificate | Lưu trong DB để desktop/server xác minh chữ ký; quản lý trạng thái và thời hạn.     |

# 3. TÁC NHÂN, VAI TRÒ VÀ PHÂN QUYỀN

## 3.1. Tác nhân

| **Tác nhân**         | **Mô tả**                                                                 |
|----------------------|---------------------------------------------------------------------------|
| Quản trị hệ thống    | Quản lý tài khoản, vai trò, cấu hình, trạng thái thẻ và nhật ký hệ thống. |
| Ban quản lý          | Quản lý hồ sơ cư dân/căn hộ, thẻ, tiện ích và dịch vụ.                    |
| Lễ tân               | Tra cứu cư dân, ghi nhận bưu phẩm, xác nhận bàn giao.                     |
| Nhân viên an ninh    | Xác thực thẻ, kiểm tra trạng thái và xác nhận quyền sử dụng tiện ích.     |
| Thu ngân / tài chính | Nạp ví, ghi nhận thanh toán, tra cứu và đối soát giao dịch.               |
| Nhân viên tiện ích   | Quản lý lịch và xác nhận sử dụng tiện ích được phân công.                 |
| Cư dân / chủ thẻ     | Sử dụng thẻ và PIN để xác thực; ký xác nhận giao dịch hoặc nhận dịch vụ.  |

## 3.2. Ma trận quyền

| **Chức năng**       | **Admin** | **Manager**  | **Reception** | **Security** | **Finance**  | **Facility Staff** |
|---------------------|-----------|--------------|---------------|--------------|--------------|--------------------|
| Quản lý user / role | ✓         |              |               |              |              |                    |
| Cư dân / căn hộ     | ✓         | ✓            |               |              |              |                    |
| Cấp phát / khóa thẻ | ✓         | ✓            |               | ✓            |              |                    |
| Xác thực thẻ        | ✓         | ✓            | ✓             | ✓            | ✓            | ✓                  |
| Booking / tiện ích  | ✓         | ✓            |               | ✓            |              | ✓                  |
| Ví / giao dịch      | ✓         |              |               |              | ✓            |                    |
| Bưu phẩm            | ✓         | ✓            | ✓             |              |              |                    |
| Yêu cầu dịch vụ     | ✓         | ✓            | ✓             |              |              | ✓                  |
| Báo cáo             | ✓         | ✓            | Theo phạm vi  | Theo phạm vi | Theo phạm vi | Theo phạm vi       |
| Audit log           | ✓         | Theo phạm vi |               |              |              |                    |

*Quyền được kiểm tra tại service layer trước khi thực hiện thao tác. Việc ẩn/hiện nút trên UI chỉ là hỗ trợ trải nghiệm, không phải cơ chế bảo vệ duy nhất.*

## 3.3. Chính sách tài khoản

- Tài khoản desktop có trạng thái ACTIVE / DISABLED / LOCKED; chỉ ACTIVE được đăng nhập.

- Mật khẩu tài khoản desktop lưu bằng hàm băm mật khẩu chuyên dụng (Argon2id hoặc bcrypt cấu hình phù hợp), không lưu plaintext.

- Tài khoản bị khóa sau số lần đăng nhập sai cấu hình; thời gian khóa hoặc thao tác mở khóa do Admin thực hiện.

- Mỗi phiên làm việc ghi nhận user_id, thời điểm đăng nhập, thời điểm đăng xuất và máy trạm (nếu thu thập được).

# 4. YÊU CẦU CHỨC NĂNG CHI TIẾT

Quy ước ưu tiên: Must = bắt buộc để hoàn thành phiên bản; Should = nên có; Could = mở rộng. Mỗi yêu cầu có mã định danh để truy vết tới thiết kế và test case.

## 4.1. Đăng nhập và quản lý phiên

### FR-01 — Đăng nhập desktop

Cho phép nhân viên đăng nhập ứng dụng bằng tài khoản được cấp.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                                         |
|-------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Tài khoản tồn tại; trạng thái ACTIVE; kết nối DB hoạt động.                                                                                                                                                                                                                        |
| **Luồng chính**               | 1\) Người dùng nhập username/password. 2) UI kiểm tra dữ liệu bắt buộc. 3) AuthService truy vấn tài khoản bằng username. 4) Kiểm tra trạng thái và password hash. 5) Nạp role/permission. 6) Tạo session trong bộ nhớ và ghi audit LOGIN_SUCCESS. 7) Mở màn hình chính theo quyền. |
| **Luồng thay thế / ngoại lệ** | Sai mật khẩu: tăng failed_login_count; vượt ngưỡng thì LOCKED. Tài khoản DISABLED/LOCKED bị từ chối. DB lỗi: thông báo không thể đăng nhập.                                                                                                                                        |
| **Kết quả sau xử lý**         | Người dùng được xác thực hoặc bị từ chối; không hiển thị thông tin nhạy cảm trong thông báo.                                                                                                                                                                                       |
| **Quy tắc nghiệp vụ**         | Không lưu mật khẩu ở cấu hình hoặc log; session hết hiệu lực khi logout hoặc đóng ứng dụng.                                                                                                                                                                                        |

### FR-02 — Đăng xuất và khóa phiên

Kết thúc phiên desktop an toàn.

| **Thuộc tính**                | **Đặc tả**                                                                                                                |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng đang đăng nhập.                                                                                                |
| **Luồng chính**               | 1\) Chọn Đăng xuất. 2) Hủy session, xóa dữ liệu nhạy cảm trong memory/UI. 3) Ghi audit LOGOUT. 4) Quay về màn hình login. |
| **Luồng thay thế / ngoại lệ** | Nếu ghi audit thất bại vẫn phải hủy session; báo lỗi audit cho quản trị ở mức phù hợp.                                    |
| **Kết quả sau xử lý**         | Session không còn quyền thực hiện thao tác.                                                                               |
| **Quy tắc nghiệp vụ**         | Tự động khóa màn hình sau thời gian không hoạt động là cấu hình Should.                                                   |

## 4.2. Quản lý cư dân và căn hộ

### FR-03 — Quản lý hồ sơ cư dân

Tạo, xem, cập nhật, tìm kiếm và thay đổi trạng thái hồ sơ cư dân.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                                                              |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có quyền RESIDENT_VIEW/CREATE/UPDATE; căn hộ đã tồn tại nếu gán căn hộ.                                                                                                                                                                                                                      |
| **Luồng chính**               | 1\) Mở Danh sách cư dân. 2) Tìm theo mã cư dân, tên, điện thoại, căn hộ hoặc trạng thái. 3) Chọn Thêm/Sửa. 4) Nhập mã cư dân, họ tên, ngày sinh (nếu thu thập), giấy tờ định danh (tùy chính sách), điện thoại, email, trạng thái, căn hộ. 5) Service kiểm tra trùng mã và dữ liệu. 6) Lưu transaction. |
| **Luồng thay thế / ngoại lệ** | Mã cư dân trùng: từ chối. Căn hộ không tồn tại: yêu cầu chọn lại. Cư dân đã có thẻ active: cảnh báo trước thao tác chuyển trạng thái.                                                                                                                                                                   |
| **Kết quả sau xử lý**         | Hồ sơ được lưu và hiển thị lại; thao tác được audit.                                                                                                                                                                                                                                                    |
| **Quy tắc nghiệp vụ**         | Không đưa toàn bộ thông tin cá nhân lên chip; chỉ lưu định danh tham chiếu tối thiểu.                                                                                                                                                                                                                   |

### FR-04 — Quản lý căn hộ

Quản lý tòa nhà, tầng, mã căn hộ, trạng thái và danh sách cư dân liên quan.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                           |
|-------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có quyền APARTMENT_MANAGE.                                                                                                                                |
| **Luồng chính**               | 1\) Thêm/sửa căn hộ với mã căn, tòa, tầng, diện tích (nếu cần), trạng thái. 2) Kiểm tra mã căn duy nhất trong phạm vi tòa. 3) Lưu. 4) Hiển thị cư dân đang liên kết. |
| **Luồng thay thế / ngoại lệ** | Không cho xóa vật lý căn hộ đang có cư dân, thẻ, booking hoặc lịch sử; chỉ cho chuyển INACTIVE.                                                                      |
| **Kết quả sau xử lý**         | Thông tin căn hộ được cập nhật.                                                                                                                                      |
| **Quy tắc nghiệp vụ**         | Tách trạng thái căn hộ khỏi trạng thái cư dân và trạng thái thẻ.                                                                                                     |

## 4.3. Quản lý vòng đời thẻ và applet

### FR-05 — Kết nối đầu đọc và phát hiện thẻ

Nhận diện reader PC/SC, phát hiện thẻ được cắm/rút và kết nối applet.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                  |
|-------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Máy có PC/SC service và driver phù hợp; người dùng có quyền CARD_READ.                                                                                                                                      |
| **Luồng chính**               | 1\) CardService liệt kê TerminalFactory terminals. 2) UI hiển thị reader. 3) Người dùng chọn reader. 4) Khi có card, kết nối CardChannel. 5) Gửi SELECT AID. 6) Kiểm tra SW=9000 và hiển thị thông tin thẻ. |
| **Luồng thay thế / ngoại lệ** | Không có reader: hiển thị hướng dẫn. Không có card: chờ hoặc hủy. SELECT thất bại/AID không tồn tại: thông báo thẻ không tương thích.                                                                       |
| **Kết quả sau xử lý**         | Kết nối thẻ được xác lập hoặc lỗi được phân loại.                                                                                                                                                           |
| **Quy tắc nghiệp vụ**         | Không gửi lệnh nghiệp vụ khi chưa SELECT đúng AID.                                                                                                                                                          |

### FR-06 — Cấp phát và cá thể hóa thẻ

Liên kết thẻ mới với cư dân và khởi tạo applet/key.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                                                                                                                   |
|-------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Cư dân ACTIVE; thẻ mới chưa được phát hành; quy trình cá thể hóa được Admin/Manager cho phép.                                                                                                                                                                                                                                                                |
| **Luồng chính**               | 1\) Chọn cư dân. 2) Kết nối thẻ trống. 3) Xác nhận đúng applet/AID. 4) Khởi tạo card_id/card_number và dữ liệu tham chiếu. 5) Khởi tạo PIN ban đầu qua kênh cấp phát an toàn. 6) Sinh cặp khóa trên thẻ nếu card hỗ trợ. 7) Đọc public key. 8) Lưu public key/key_id, trạng thái PENDING. 9) Yêu cầu cư dân đổi PIN lần đầu. 10) Kích hoạt thẻ và ghi audit. |
| **Luồng thay thế / ngoại lệ** | Applet chưa cài: dừng, không ghi nhận thẻ active. Key generation lỗi: đánh dấu PERSONALIZATION_FAILED. DB lưu lỗi: không kích hoạt thẻ; cần quy trình đồng bộ/rollback có kiểm soát.                                                                                                                                                                         |
| **Kết quả sau xử lý**         | Thẻ ACTIVE liên kết đúng cư dân; public key được đăng ký.                                                                                                                                                                                                                                                                                                    |
| **Quy tắc nghiệp vụ**         | Private key không được xuất ra desktop. Không lưu PIN trong DB. Cấp phát lại phải thu hồi thẻ cũ trước hoặc trong cùng quy trình có kiểm soát.                                                                                                                                                                                                               |

### FR-07 — Xem thông tin và trạng thái thẻ

Tra cứu mã thẻ, cư dân liên kết, key_id, applet version, ngày phát hành, trạng thái.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                       |
|-------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có CARD_VIEW.                                                                                                                         |
| **Luồng chính**               | 1\) Tìm theo card_number/card_id/resident. 2) Mở chi tiết. 3) Có thể đọc thông tin trực tiếp từ chip để đối chiếu. 4) Hiển thị lịch sử vòng đời. |
| **Luồng thay thế / ngoại lệ** | Thẻ không hiện diện: vẫn xem dữ liệu DB, đánh dấu chưa đọc chip. Sai liên kết chip–DB: cảnh báo và khóa thao tác nhạy cảm.                       |
| **Kết quả sau xử lý**         | Thông tin thẻ và lịch sử được hiển thị.                                                                                                          |
| **Quy tắc nghiệp vụ**         | Không hiển thị private key hoặc PIN; public key chỉ cho phép xem ở dạng kỹ thuật.                                                                |

### FR-08 — Khóa, thu hồi và cấp lại thẻ

Ngăn thẻ bị mất/đánh cắp tiếp tục sử dụng.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                            |
|-------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có CARD_BLOCK/CARD_REVOKE; thẻ tồn tại.                                                                                                                                                                                                                    |
| **Luồng chính**               | 1\) Chọn thẻ. 2) Chọn lý do LOST/STOLEN/DAMAGED/EXPIRED/OTHER. 3) Xác nhận. 4) Cập nhật trạng thái DB BLOCKED/REVOKED. 5) Thu hồi key_id khỏi danh sách hợp lệ. 6) Ghi audit. 7) Khi thẻ được đưa vào reader, có thể gửi lệnh khóa applet nếu thẻ còn kiểm soát được. |
| **Luồng thay thế / ngoại lệ** | Nếu thẻ mất thì không thể gửi lệnh khóa trực tiếp; khóa tại server/database là bắt buộc. Cấp lại tạo card_id/key_id mới, không tái sử dụng private key cũ.                                                                                                            |
| **Kết quả sau xử lý**         | Thẻ không được chấp nhận trong các nghiệp vụ online.                                                                                                                                                                                                                  |
| **Quy tắc nghiệp vụ**         | Trạng thái server-side có hiệu lực ngay với mọi thao tác kiểm tra online.                                                                                                                                                                                             |

## 4.4. PIN và xác thực chữ ký số

### FR-09 — Xác thực PIN trên thẻ

Cư dân nhập PIN để mở quyền thực hiện thao tác nhạy cảm trên applet.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                                |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Thẻ đã SELECT; thẻ ACTIVE; applet hỗ trợ PIN; chưa bị block.                                                                                                                                                                                                              |
| **Luồng chính**               | 1\) UI yêu cầu nhập PIN và che ký tự. 2) CardService gửi VERIFY_PIN. 3) Applet gọi OwnerPIN.check() hoặc cơ chế tương đương. 4) Nếu đúng, applet đánh dấu trạng thái xác thực trong phiên thẻ. 5) Nếu sai, giảm số lần thử và trả số lần còn lại. 6) UI hiển thị kết quả. |
| **Luồng thay thế / ngoại lệ** | PIN sai: hiển thị số lần thử còn lại. Hết lượt: trả PIN_BLOCKED; các lệnh yêu cầu PIN bị từ chối. Thẻ rút giữa chừng: hủy trạng thái phiên.                                                                                                                               |
| **Kết quả sau xử lý**         | PIN được xác thực tại chip; database chỉ ghi kết quả và metadata cần thiết, không ghi PIN.                                                                                                                                                                                |
| **Quy tắc nghiệp vụ**         | PIN không được xác thực bằng chữ ký số. PIN là bí mật do applet kiểm tra; chữ ký số là cơ chế chứng minh sở hữu khóa riêng. Hết lượt thử phải cần quy trình unblock có thẩm quyền.                                                                                        |

### FR-10 — Đổi PIN

Cho phép chủ thẻ đổi PIN hiện tại sau khi xác thực PIN cũ.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                        |
|-------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Thẻ đã SELECT; trạng thái thẻ ACTIVE; PIN chưa bị block.                                                                                                                          |
| **Luồng chính**               | 1\) Nhập PIN hiện tại. 2) Verify PIN. 3) Nhập PIN mới và xác nhận lại. 4) Kiểm tra chính sách độ dài/định dạng. 5) Gửi CHANGE_PIN. 6) Applet cập nhật PIN và reset retry counter. |
| **Luồng thay thế / ngoại lệ** | PIN cũ sai: không đổi. PIN mới không khớp hoặc vi phạm chính sách: yêu cầu nhập lại.                                                                                              |
| **Kết quả sau xử lý**         | PIN mới có hiệu lực cho lần xác thực sau.                                                                                                                                         |
| **Quy tắc nghiệp vụ**         | Không gửi PIN qua log/analytics. Kênh vận chuyển PIN phải được bảo vệ; triển khai thực tế nên dùng secure messaging/secure PIN entry phù hợp.                                     |

### FR-11 — Mở khóa PIN

Khôi phục khả năng sử dụng khi PIN bị khóa theo quy trình có thẩm quyền.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                  |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | PIN đang block; có quy trình xác minh danh tính ngoài thẻ và quyền ADMIN/CARD_UNBLOCK.                                                                                                                                                      |
| **Luồng chính**               | 1\) Nhân viên xác minh yêu cầu mở khóa. 2) Khởi tạo quy trình admin authorization/PUK theo thiết kế applet. 3) Card xác minh quyền mở khóa. 4) Đặt PIN mới hoặc reset retry counter theo chính sách. 5) Ghi audit người thực hiện và lý do. |
| **Luồng thay thế / ngoại lệ** | Sai PUK/admin proof: từ chối; không tự động mở khóa. Nếu không hỗ trợ an toàn trên card thì thay thẻ mới.                                                                                                                                   |
| **Kết quả sau xử lý**         | PIN được mở khóa theo đúng quyền hoặc thẻ bị chuyển sang quy trình thay mới.                                                                                                                                                                |
| **Quy tắc nghiệp vụ**         | Không có nút backend đơn giản để xóa retry counter trong DB; retry counter nằm trên thẻ.                                                                                                                                                    |

### FR-12 — Xác thực thẻ bằng challenge–response chữ ký số

Xác minh thẻ đang hiện diện và nắm giữ private key tương ứng với public key đã đăng ký.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|-------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Thẻ ACTIVE, key_id hợp lệ, applet hỗ trợ ký; PIN đã verify đối với nghiệp vụ xác thực cư dân; challenge mới và chưa dùng.                                                                                                                                                                                                                                                                                                                                                                           |
| **Luồng chính**               | 1\) Desktop tạo nonce ngẫu nhiên đủ độ dài bằng SecureRandom. 2) Yêu cầu cư dân nhập PIN và gửi VERIFY_PIN. 3) Chỉ khi PIN đúng, Desktop mới gửi SIGN_CHALLENGE kèm challengeId, nonce và context. 4) Applet ký payload bằng private key trong chip. 5) Desktop gửi chữ ký và payload đến verifier. 6) Verifier lấy public key theo key_id. 7) Kiểm tra chữ ký, hạn challenge, trạng thái thẻ, key_id và replay. 8) Đánh dấu challenge đã dùng. 9) Cấp kết quả CARD_AUTHENTICATED có thời hạn ngắn. |
| **Luồng thay thế / ngoại lệ** | PIN sai/bị block: dừng, không yêu cầu ký. Chữ ký sai, nonce hết hạn/đã dùng, key bị thu hồi, thẻ BLOCKED, hoặc không tìm thấy public key: từ chối. Reader mất kết nối: hủy challenge.                                                                                                                                                                                                                                                                                                               |
| **Kết quả sau xử lý**         | Thẻ và người đang thao tác được xác thực theo hai bước PIN + chữ ký số cho một phiên/ngữ cảnh cụ thể; kết quả được audit.                                                                                                                                                                                                                                                                                                                                                                           |
| **Quy tắc nghiệp vụ**         | Với xác thực cư dân, VERIFY_PIN là điều kiện bắt buộc trước SIGN_CHALLENGE. Nếu chỉ kiểm tra thẻ có hiện diện thì phải đặt tên kết quả riêng là CARD_PRESENCE_CHECK, không khẳng định đã xác thực chủ thẻ. Challenge phải dùng một lần, có thời hạn và gắn với card_id/operation.                                                                                                                                                                                                                   |

### FR-13 — Ký xác nhận dữ liệu/giao dịch

Cho phép thẻ ký payload nghiệp vụ để xác nhận tính toàn vẹn và ý chí xác nhận của chủ thẻ.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                                                                                                                                                      |
|-------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Thẻ ACTIVE; PIN đã verify nếu nghiệp vụ yêu cầu; giao dịch ở trạng thái PENDING; người dùng có quyền thực hiện.                                                                                                                                                                                                                                                                                 |
| **Luồng chính**               | 1\) Service tạo payload chuẩn hóa gồm transaction_id, card_id, loại nghiệp vụ, đối tượng, số tiền nếu có, currency, nonce, timestamp. 2) Hiển thị nội dung cho cư dân/nhân viên xác nhận. 3) Applet ký payload/hash theo thuật toán đã thống nhất. 4) Desktop gửi chữ ký lên verifier. 5) Lưu signature, key_id, payload_hash và kết quả kiểm tra. 6) Chỉ hoàn tất nghiệp vụ khi chữ ký hợp lệ. |
| **Luồng thay thế / ngoại lệ** | Hủy xác nhận: transaction CANCELLED. Dữ liệu thay đổi sau khi ký: chữ ký không hợp lệ. Key bị thu hồi: từ chối.                                                                                                                                                                                                                                                                                 |
| **Kết quả sau xử lý**         | Giao dịch có bằng chứng toàn vẹn và nguồn ký; lưu trạng thái VERIFIED/REJECTED.                                                                                                                                                                                                                                                                                                                 |
| **Quy tắc nghiệp vụ**         | Ký đúng payload canonical; không được ký chuỗi hiển thị khác với dữ liệu ghi sổ.                                                                                                                                                                                                                                                                                                                |

## 4.5. Quản lý tiện ích

### FR-14 — Quản lý danh mục tiện ích

Tạo/sửa danh mục hồ bơi, gym, sân thể thao, phòng sinh hoạt hoặc tiện ích nội khu.

| **Thuộc tính**                | **Đặc tả**                                                                                                          |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có FACILITY_MANAGE.                                                                                      |
| **Luồng chính**               | 1\) Nhập mã, tên, loại, vị trí, sức chứa, khung giờ, giá/phí (nếu có), trạng thái. 2) Validate mã duy nhất. 3) Lưu. |
| **Luồng thay thế / ngoại lệ** | Không cho xóa nếu có lịch sử; chỉ chuyển INACTIVE.                                                                  |
| **Kết quả sau xử lý**         | Danh mục tiện ích được cập nhật và dùng cho booking.                                                                |
| **Quy tắc nghiệp vụ**         | Sức chứa phải là số nguyên dương; giờ kết thúc lớn hơn giờ bắt đầu.                                                 |

### FR-15 — Đăng ký và đặt lịch tiện ích

Ghi nhận yêu cầu sử dụng tiện ích theo khung giờ và hạn mức.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                   |
|-------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Cư dân ACTIVE; thẻ ACTIVE; tiện ích ACTIVE; còn chỗ; chính sách booking cho phép.                                                                                                                                                            |
| **Luồng chính**               | 1\) Tra cứu tiện ích/lịch trống. 2) Chọn cư dân, tiện ích, ngày/khung giờ, số người. 3) Xác thực thẻ/PIN nếu chính sách yêu cầu. 4) Kiểm tra trùng lịch và sức chứa. 5) Tạo booking PENDING/CONFIRMED theo cấu hình. 6) Hiển thị mã booking. |
| **Luồng thay thế / ngoại lệ** | Hết chỗ/trùng lịch/quá hạn mức: từ chối. Cư dân không hoạt động/thẻ bị khóa: từ chối. Hủy booking: cập nhật CANCELLED và giải phóng chỗ.                                                                                                     |
| **Kết quả sau xử lý**         | Booking được lưu; lịch và sức chứa được cập nhật trong transaction.                                                                                                                                                                          |
| **Quy tắc nghiệp vụ**         | Kiểm tra trùng lịch phải được bảo vệ bằng transaction/constraint để tránh đặt đồng thời vượt sức chứa.                                                                                                                                       |

### FR-16 — Xác nhận sử dụng tiện ích

Ghi nhận cư dân thực sự sử dụng tiện ích bằng thẻ.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                            |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Có booking hợp lệ hoặc tiện ích cho phép walk-in; reader hoạt động.                                                                                                                                                                   |
| **Luồng chính**               | 1\) Nhân viên chọn Check-in. 2) Đưa thẻ vào reader. 3) Xác thực trạng thái thẻ và chữ ký challenge. 4) Đối chiếu cư dân/booking/giờ sử dụng. 5) Ghi facility_usage và check-in time. 6) Khi kết thúc, ghi check-out time nếu áp dụng. |
| **Luồng thay thế / ngoại lệ** | Ngoài giờ/không có booking/đã check-in: từ chối hoặc yêu cầu quyền override.                                                                                                                                                          |
| **Kết quả sau xử lý**         | Lịch sử sử dụng được ghi nhận và có thể báo cáo.                                                                                                                                                                                      |
| **Quy tắc nghiệp vụ**         | Override phải có quyền riêng và audit lý do.                                                                                                                                                                                          |

## 4.6. Ví nội khu và giao dịch

### FR-17 — Tạo và quản lý ví cư dân

Tạo tài khoản ví nội khu gắn với cư dân.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                          |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Cư dân ACTIVE; có quyền WALLET_MANAGE.                                                                                                                              |
| **Luồng chính**               | 1\) Tạo wallet account với currency, trạng thái, số dư khởi tạo bằng 0. 2) Áp dụng ràng buộc một ví hoạt động/currency/cư dân theo chính sách. 3) Lưu và ghi audit. |
| **Luồng thay thế / ngoại lệ** | Cư dân đã có ví active: không tạo trùng; thực hiện tra cứu hoặc mở ví bổ sung theo quy định.                                                                        |
| **Kết quả sau xử lý**         | Ví được tạo và có thể nhận giao dịch.                                                                                                                               |
| **Quy tắc nghiệp vụ**         | Database là nguồn số dư có thẩm quyền; không lưu số dư làm nguồn tin cậy duy nhất trên chip.                                                                        |

### FR-18 — Nạp tiền ví

Ghi nhận nạp tiền theo hình thức mô phỏng/thu ngân nội khu.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                       |
|-------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có WALLET_TOPUP; ví ACTIVE.                                                                                                                                                           |
| **Luồng chính**               | 1\) Chọn cư dân/ví. 2) Nhập số tiền và phương thức. 3) Xác nhận thông tin. 4) Tạo wallet_transaction TOPUP. 5) Cập nhật số dư và ghi ledger trong cùng DB transaction. 6) In/hiển thị biên nhận. |
| **Luồng thay thế / ngoại lệ** | Số tiền \<=0 hoặc ví không active: từ chối. Lỗi giữa chừng: rollback cả ledger và số dư.                                                                                                         |
| **Kết quả sau xử lý**         | Giao dịch TOPUP thành công đúng một lần.                                                                                                                                                         |
| **Quy tắc nghiệp vụ**         | Dùng idempotency_key để tránh ghi trùng do double-click/retry.                                                                                                                                   |

### FR-19 — Thanh toán bằng thẻ

Thanh toán tại dịch vụ nội khu bằng thẻ đã xác thực.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                                                                           |
|-------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Ví ACTIVE và đủ số dư; thẻ ACTIVE; merchant/service hợp lệ; PIN/chữ ký theo mức rủi ro.                                                                                                                                                                                                              |
| **Luồng chính**               | 1\) Nhân viên tạo yêu cầu thanh toán. 2) Đưa thẻ vào reader và xác thực. 3) Hiển thị merchant, nội dung, số tiền. 4) Chủ thẻ xác nhận/PIN. 5) Ký transaction payload. 6) Verifier kiểm tra signature. 7) Service kiểm tra số dư và ghi DEBIT + cập nhật số dư bằng transaction. 8) Hiển thị kết quả. |
| **Luồng thay thế / ngoại lệ** | Không đủ số dư: DECLINED. Chữ ký không hợp lệ/key bị thu hồi/thẻ bị khóa: REJECTED. DB lỗi: rollback. Retry cùng idempotency_key: trả kết quả cũ, không trừ tiền lần hai.                                                                                                                            |
| **Kết quả sau xử lý**         | Giao dịch thanh toán được ghi nhận; lịch sử truy vấn được.                                                                                                                                                                                                                                           |
| **Quy tắc nghiệp vụ**         | Không coi đây là thanh toán ngân hàng thật. Không cho phép sửa số tiền sau khi ký.                                                                                                                                                                                                                   |

### FR-20 — Tra cứu lịch sử và đối soát giao dịch

Tra cứu giao dịch theo ví, cư dân, thời gian, loại và trạng thái.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                    |
|-------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có WALLET_VIEW hoặc FINANCE_REPORT.                                                                                                                                |
| **Luồng chính**               | 1\) Nhập tiêu chí lọc. 2) Repository truy vấn có phân trang. 3) Hiển thị thời gian, mã giao dịch, loại, số tiền, số dư sau giao dịch, trạng thái. 4) Xuất báo cáo theo quyền. |
| **Luồng thay thế / ngoại lệ** | Không có dữ liệu: hiển thị rỗng. Lọc quá rộng: yêu cầu thêm điều kiện.                                                                                                        |
| **Kết quả sau xử lý**         | Kết quả tra cứu đúng phạm vi quyền.                                                                                                                                           |
| **Quy tắc nghiệp vụ**         | Không cho sửa/xóa giao dịch đã ghi sổ; sai sót xử lý bằng giao dịch đảo (REVERSAL).                                                                                           |

## 4.7. Bưu phẩm và dịch vụ cư dân

### FR-21 — Tiếp nhận bưu phẩm

Ghi nhận bưu phẩm đến cho cư dân.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                            |
|-------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Lễ tân có PARCEL_CREATE; cư dân/căn hộ tồn tại.                                                                                                                       |
| **Luồng chính**               | 1\) Nhập mã vận đơn, đơn vị giao, người nhận, căn hộ, thời điểm nhận, ghi chú. 2) Tạo parcel RECEIVED. 3) Lưu người tiếp nhận. 4) Thông báo/đánh dấu chờ cư dân nhận. |
| **Luồng thay thế / ngoại lệ** | Mã vận đơn trùng theo chính sách: cảnh báo hoặc từ chối. Không tìm thấy cư dân: lưu trạng thái NEEDS_REVIEW nếu được phân quyền.                                      |
| **Kết quả sau xử lý**         | Bưu phẩm có mã quản lý và trạng thái theo dõi.                                                                                                                        |
| **Quy tắc nghiệp vụ**         | Không lưu dữ liệu thẻ/PIN vào bản ghi bưu phẩm.                                                                                                                       |

### FR-22 — Xác nhận bàn giao bưu phẩm

Xác nhận đúng cư dân/người được ủy quyền đã nhận bưu phẩm.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                                                                   |
|-------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Parcel RECEIVED; cư dân hợp lệ; nhân viên có PARCEL_HANDOVER.                                                                                                                                                                                |
| **Luồng chính**               | 1\) Tra cứu parcel. 2) Đọc thẻ và xác thực challenge. 3) Đối chiếu cư dân nhận. 4) Hiển thị thông tin bưu phẩm để xác nhận. 5) Chủ thẻ/PIN xác nhận; ký payload bàn giao nếu bật chữ ký. 6) Cập nhật DELIVERED, thời điểm và người bàn giao. |
| **Luồng thay thế / ngoại lệ** | Người nhận không khớp, thẻ bị khóa, chữ ký sai: từ chối và lưu attempt. Nếu người nhận ủy quyền: kiểm tra bản ghi ủy quyền.                                                                                                                  |
| **Kết quả sau xử lý**         | Có bằng chứng bàn giao và audit trail.                                                                                                                                                                                                       |
| **Quy tắc nghiệp vụ**         | Một parcel chỉ được bàn giao thành công một lần; hoàn tác cần quyền quản lý và lý do.                                                                                                                                                        |

### FR-23 — Đăng ký và xử lý yêu cầu dịch vụ

Tiếp nhận yêu cầu sửa chữa, vệ sinh, đăng ký dịch vụ hoặc hỗ trợ cư dân.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                               |
|-------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Cư dân tồn tại; người dùng có SERVICE_REQUEST_CREATE/UPDATE.                                                                                                                                             |
| **Luồng chính**               | 1\) Tạo yêu cầu với loại, nội dung, mức ưu tiên, căn hộ, ảnh/tệp nếu có. 2) Gán bộ phận phụ trách. 3) Cập nhật trạng thái NEW/ASSIGNED/IN_PROGRESS/RESOLVED/CLOSED. 4) Ghi người thực hiện và thời điểm. |
| **Luồng thay thế / ngoại lệ** | Thiếu thông tin bắt buộc: báo trường lỗi. Chuyển trạng thái không hợp lệ: từ chối.                                                                                                                       |
| **Kết quả sau xử lý**         | Yêu cầu được theo dõi vòng đời và lưu lịch sử.                                                                                                                                                           |
| **Quy tắc nghiệp vụ**         | Không cho xóa lịch sử xử lý; nội dung nhạy cảm chỉ nhân viên được phân quyền xem.                                                                                                                        |

## 4.8. Quản trị, báo cáo và nhật ký

### FR-24 — Quản lý tài khoản và quyền

Tạo tài khoản nhân viên, gán vai trò và bật/tắt quyền truy cập.

| **Thuộc tính**                | **Đặc tả**                                                                                                                            |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Admin đã đăng nhập.                                                                                                                   |
| **Luồng chính**               | 1\) Tạo user. 2) Gán role. 3) Kiểm tra quyền. 4) Lưu. 5) Người dùng phải đăng nhập lại/refresh session khi thay đổi quyền quan trọng. |
| **Luồng thay thế / ngoại lệ** | Không cho xóa tài khoản admin cuối cùng đang hoạt động. User đang có lịch sử không xóa vật lý, chỉ DISABLED.                          |
| **Kết quả sau xử lý**         | Role và permission được áp dụng ở service layer.                                                                                      |
| **Quy tắc nghiệp vụ**         | Nguyên tắc least privilege; mọi thay đổi role phải audit.                                                                             |

### FR-25 — Báo cáo và dashboard

Cung cấp tổng quan cư dân, thẻ, booking, tiện ích, ví, bưu phẩm và dịch vụ.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                          |
|-------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Người dùng có quyền báo cáo tương ứng; DB có dữ liệu.                                                                                                                               |
| **Luồng chính**               | 1\) Chọn báo cáo, khoảng thời gian và bộ lọc. 2) Service kiểm tra phạm vi quyền. 3) Truy vấn phân trang/tổng hợp. 4) Hiển thị bảng/biểu đồ. 5) Cho phép xuất CSV/PDF theo cấu hình. |
| **Luồng thay thế / ngoại lệ** | Khoảng thời gian quá lớn: giới hạn hoặc yêu cầu lọc; dữ liệu không nhất quán: hiển thị thời điểm truy vấn.                                                                          |
| **Kết quả sau xử lý**         | Báo cáo đúng phạm vi; có thời điểm sinh báo cáo.                                                                                                                                    |
| **Quy tắc nghiệp vụ**         | Báo cáo tài chính phải đối chiếu ledger, không lấy số liệu từ cache không đồng bộ.                                                                                                  |

### FR-26 — Audit log

Ghi lại các thao tác nhạy cảm và thay đổi trạng thái quan trọng.

| **Thuộc tính**                | **Đặc tả**                                                                                                                                                                                  |
|-------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Điều kiện trước**           | Mọi service nghiệp vụ có thao tác cần audit.                                                                                                                                                |
| **Luồng chính**               | 1\) Ghi actor, action, entity, entity_id, outcome, timestamp, correlation_id. 2) Ghi trước/sau ở mức phù hợp, không ghi bí mật. 3) Admin tra cứu theo thời gian, người dùng, loại thao tác. |
| **Luồng thay thế / ngoại lệ** | Nếu audit sink lỗi, các thao tác rủi ro cao có thể fail-closed theo chính sách; thao tác thông thường cần cảnh báo và xử lý.                                                                |
| **Kết quả sau xử lý**         | Có vết kiểm tra phục vụ truy vết.                                                                                                                                                           |
| **Quy tắc nghiệp vụ**         | Không log PIN, private key, raw challenge secret, password hoặc dữ liệu nhạy cảm không cần thiết.                                                                                           |

# 5. QUY TRÌNH NGHIỆP VỤ TỔNG THỂ

## 5.1. Phát hành thẻ mới

1.  Nhân viên tra cứu cư dân và xác nhận trạng thái cư trú ACTIVE.

2.  Tạo hồ sơ thẻ trong database ở trạng thái PREPARING; sinh card_number và card_id.

3.  Kết nối thẻ trống, SELECT applet, kiểm tra applet version và trạng thái ban đầu.

4.  Cá thể hóa dữ liệu tham chiếu tối thiểu; sinh key pair trên thẻ; đăng ký public key và key_id.

5.  Thiết lập PIN ban đầu qua quy trình an toàn; yêu cầu đổi PIN lần đầu.

6.  Thực hiện challenge–response để xác minh khóa riêng tương ứng public key.

7.  Chuyển thẻ sang ACTIVE, ghi thời điểm phát hành, nhân viên phát hành và audit log.

## 5.2. Xác thực cư dân bằng thẻ

![Hình 2. Luồng xác thực thẻ](smart_resident_md_media/media/image2.png)

Hình 2. Luồng xác thực PIN và challenge–response. PIN được kiểm tra bởi applet; chữ ký được thẩm định bằng public key.

## 5.3. Thanh toán nội khu

1\) Nhân viên chọn dịch vụ và nhập số tiền; hệ thống tạo transaction_id và idempotency_key.

2\) Cư dân đưa thẻ vào reader; hệ thống kiểm tra trạng thái thẻ, xác thực challenge và yêu cầu PIN theo chính sách.

3\) Desktop hiển thị đầy đủ merchant/dịch vụ/số tiền; payload ký phải chứa đúng các trường này.

4\) Applet ký payload; desktop/verifier xác minh chữ ký bằng public key hợp lệ.

5\) Trong một transaction PostgreSQL, khóa bản ghi wallet, kiểm tra số dư, ghi transaction DEBIT và cập nhật balance.

6\) Commit thành công mới trả kết quả APPROVED; nếu lỗi phải rollback để tránh cập nhật một phần.

## 5.4. Khóa thẻ bị mất

Khi báo mất, hệ thống phải khóa ở phía database trước. Không phụ thuộc khả năng gửi APDU đến chiếc thẻ đã mất. Mọi xác thực online sau thời điểm khóa phải bị từ chối theo card_id/key_id; cấp thẻ thay thế bằng key pair mới và đánh dấu khóa cũ REVOKED.

# 6. ĐẶC TẢ BẢO MẬT VÀ CHỮ KÝ SỐ

## 6.1. Phân biệt PIN và chữ ký số

| **Cơ chế**             | **Mục đích**                                                                  | **Nơi xử lý**                                                      | **Kết quả**                                                             |
|------------------------|-------------------------------------------------------------------------------|--------------------------------------------------------------------|-------------------------------------------------------------------------|
| PIN verification       | Xác nhận người đang thao tác biết bí mật PIN; mở khóa lệnh nhạy cảm trên thẻ. | Trong applet trên chip (ví dụ OwnerPIN).                           | Đúng/sai; số lần thử còn lại; trạng thái PIN được xác thực trong phiên. |
| Digital signature      | Chứng minh dữ liệu không bị thay đổi và được ký bởi khóa riêng tương ứng.     | Applet ký bằng private key; desktop/server verify bằng public key. | VALID/INVALID và danh tính khóa ký.                                     |
| RBAC                   | Xác định tài khoản nhân viên có quyền thực hiện chức năng nào.                | Service layer + database roles/permissions.                        | ALLOW/DENY theo role và permission.                                     |
| Card status validation | Đảm bảo thẻ chưa bị khóa/thu hồi và còn hiệu lực.                             | Database / verifier.                                               | ACTIVE/REJECTED.                                                        |

Lưu ý kỹ thuật quan trọng: không có thao tác “ký số PIN” theo nghĩa lấy PIN rồi dùng private key để xác thực PIN. PIN được so sánh/kiểm tra ngay trong thẻ. Sau khi PIN hợp lệ, applet mới cho phép thực hiện một số lệnh, ví dụ ký challenge hoặc ký giao dịch. Chữ ký số là bằng chứng cho payload, không phải phép so sánh PIN.

## 6.2. Cơ chế tạo và thẩm định chữ ký

![Hình 3. Cơ chế tạo và thẩm định chữ ký số](smart_resident_md_media/media/image3.png)

Hình 3. Sơ đồ chữ ký số do người dùng cung cấp: tạo chữ ký từ thông điệp và thẩm định bằng khóa công khai.

Diễn giải áp dụng vào hệ thống:

- Bên ký tạo payload nghiệp vụ ở dạng canonical (quy định rõ thứ tự trường, encoding UTF-8, format số tiền/ngày giờ).

- Hàm băm SHA-256 (hoặc thuật toán băm được profile thẻ hỗ trợ) tạo digest của payload.

- Applet dùng private key lưu trong chip để tạo chữ ký thông qua API Signature của Java Card.

- Desktop gửi payload và signature đến verifier; verifier dùng public key đã đăng ký để kiểm tra.

- Chữ ký hợp lệ chỉ chứng minh payload được ký bởi private key tương ứng và payload không bị sửa; các kiểm tra trạng thái thẻ, quyền và chống replay vẫn phải thực hiện riêng.

Không tự cài đặt thuật toán bằng cách “mã hóa hash” thủ công. Dùng API chữ ký chuẩn của Java Card và thư viện JCA tương ứng ở desktop; lựa chọn RSA/ECDSA, độ dài khóa, padding và định dạng chữ ký phải khớp tuyệt đối giữa hai phía.

## 6.3. Quản lý khóa

| **Đối tượng**     | **Quy định**                                                                                                                                           |
|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------|
| Private key       | Sinh trên thẻ nếu hỗ trợ; không export; không lưu DB; không log; thay mới khi cấp lại thẻ hoặc nghi ngờ lộ.                                            |
| Public key        | Đọc từ thẻ ở dạng chuẩn hóa (ví dụ X.509 SubjectPublicKeyInfo/DER nếu thư viện hỗ trợ); gắn với card_id, key_id, thuật toán và fingerprint.            |
| Key lifecycle     | GENERATED → REGISTERED → ACTIVE → REVOKED/EXPIRED. Mỗi lần thay khóa tạo key_id mới.                                                                   |
| Algorithm profile | Chưa khóa trong đặc tả này. Kiểm tra API, crypto service và giới hạn bộ nhớ/thời gian của JCDK/simulator/thẻ vật lý; sau đó chốt một profile duy nhất. |
| Certificate       | Phiên bản đồ án có thể dùng public key đăng ký nội bộ trong DB. Nếu cần PKI thực tế thì bổ sung CA, chứng thư, CRL/OCSP và quy trình cấp phát.         |

## 6.4. Chống replay và ràng buộc ngữ cảnh

- Nonce được sinh bằng SecureRandom, đủ entropy (khuyến nghị tối thiểu 128 bit); không dùng timestamp đơn lẻ làm challenge.

- Challenge có challenge_id, card_id, operation, created_at, expires_at, used_at và trạng thái.

- Payload ký phải gắn với challenge, card_id, key_id, operation và dữ liệu nghiệp vụ; challenge chỉ được dùng một lần.

- Verifier kiểm tra đồng thời chữ ký, trạng thái thẻ, trạng thái khóa, thời hạn challenge, used_at và transaction state.

- Thời hạn challenge đề xuất 30–60 giây cho demo; có thể cấu hình theo độ trễ thiết bị và yêu cầu nghiệp vụ.

## 6.5. PIN, retry counter và bảo vệ kênh

- PIN được lưu/kiểm tra bởi đối tượng PIN trong applet; không ghi vào PostgreSQL, log, file cấu hình hoặc báo cáo.

- Chính sách gợi ý: PIN số 6–8 ký tự, retry limit cấu hình (ví dụ 3 lần) và yêu cầu đổi PIN mặc định sau lần phát hành đầu.

- Khi sai, applet giảm retry counter; khi hết lượt, applet trả trạng thái blocked. Counter phải nằm trên thẻ, không phải chỉ ở database.

- Không được hiển thị PIN dạng rõ trên UI; xóa nội dung trường PIN sau khi gửi; không giữ bản sao lâu hơn mức cần thiết.

- APDU chứa PIN có thể bị lộ nếu đường truyền/reader/host bị giám sát. Triển khai thực tế cần secure messaging / secure channel hoặc secure PIN pad được nền tảng hỗ trợ. Bản demo phải ghi nhận rõ giới hạn này.

- Mở khóa PIN cần PUK/administrator proof hoặc quy trình cá thể hóa an toàn; nếu không có cơ chế applet tin cậy, thay thẻ thay vì reset counter từ desktop.

## 6.6. Ma trận kiểm soát bảo mật

| **Mối đe dọa**                    | **Kiểm soát bắt buộc**                                                                            |
|-----------------------------------|---------------------------------------------------------------------------------------------------|
| Thẻ giả / clone dữ liệu công khai | Challenge–response chữ ký số bằng private key không xuất được; kiểm tra key_id và trạng thái thẻ. |
| Replay chữ ký cũ                  | Nonce dùng một lần, expires_at, used_at và payload ràng buộc operation.                           |
| PIN brute-force                   | OwnerPIN retry counter trên chip, block sau ngưỡng, audit attempt.                                |
| Thẻ bị mất                        | Khóa server-side ngay, thu hồi key_id, không chờ gửi APDU khóa thẻ.                               |
| Sửa số tiền sau khi ký            | Ký canonical payload chứa amount, merchant, transaction_id và currency; không cho chỉnh sau ký.   |
| SQL injection                     | PreparedStatement/parameterized query; validate input; nguyên tắc quyền DB tối thiểu.             |
| Lạm quyền nhân viên               | RBAC ở service layer, kiểm tra mọi endpoint/action, audit thay đổi quyền.                         |
| Rò rỉ bí mật trong log            | Mask dữ liệu; tuyệt đối loại bỏ PIN/password/private key/secret nonce khỏi log.                   |

# 7. GIAO TIẾP DESKTOP – JAVA CARD QUA APDU

## 7.1. Nguyên tắc

Desktop giao tiếp applet qua PC/SC và javax.smartcardio. Mỗi lệnh nghiệp vụ là một APDU command; applet trả data (nếu có) và status word SW1/SW2. Desktop không được chỉ kiểm tra exception; phải kiểm tra cả status word.

## 7.2. Quy ước giao thức đề xuất

| **Trường** | **Giá trị / ý nghĩa**                                                         |
|------------|-------------------------------------------------------------------------------|
| AID        | F0 53 52 43 41 52 44 01 (baseline dự án hiện tại; phải khớp applet được cài). |
| CLA        | 0xB0 cho lệnh riêng của applet (baseline hiện tại).                           |
| INS        | Mã lệnh nghiệp vụ theo bảng 7.3.                                              |
| P1/P2      | Tham số phụ; mặc định 0x00 khi không sử dụng.                                 |
| Lc/Data    | Độ dài và dữ liệu theo TLV/định dạng byte được đặc tả cho từng lệnh.          |
| Le         | Độ dài phản hồi mong muốn nếu lệnh có dữ liệu trả về.                         |

*Phản hồi APDU có dạng \[Data\] + SW1 + SW2; 0x9000 biểu thị lệnh thành công.*

## 7.3. Danh mục lệnh APDU

| **INS** | **Tên lệnh**     | **Input chính**                         | **Output / kết quả**                     | **Điều kiện**                     |
|---------|------------------|-----------------------------------------|------------------------------------------|-----------------------------------|
| 10      | GET_CARD_INFO    | Không có                                | card_id/ref, applet version, state       | Applet đã SELECT                  |
| 11      | GET_CARD_STATE   | Không có                                | ACTIVE/BLOCKED/INITIALIZED               | Applet đã SELECT                  |
| 20      | VERIFY_PIN       | PIN length + PIN bytes                  | SW thành công hoặc số lần còn lại        | PIN chưa block                    |
| 21      | CHANGE_PIN       | PIN mới; PIN cũ đã verify trong session | SW + retry counter reset                 | PIN đã verify                     |
| 22      | UNBLOCK_PIN      | Admin/PUK proof + PIN mới               | SW                                       | Có quyền quản trị theo applet     |
| 30      | GET_PUBLIC_KEY   | key slot / key_id nếu cần               | Public key DER/raw theo profile          | Có key pair                       |
| 31      | GET_KEY_INFO     | Không có                                | key_id, algorithm, key size, fingerprint | Có key pair                       |
| 40      | SIGN_CHALLENGE   | challengeId + nonce + context           | signature bytes                          | PIN verified nếu policy yêu cầu   |
| 41      | SIGN_TRANSACTION | transaction payload hoặc payload hash   | signature bytes                          | PIN verified; transaction PENDING |
| 50      | RESET_SESSION    | Không có                                | SW; xóa trạng thái PIN/session tạm       | Applet đã SELECT                  |
| 60      | PERSONALIZE      | card reference + cấu hình khởi tạo      | SW                                       | Chỉ quy trình phát hành có quyền  |

Các lệnh 22 và 60 là lệnh đặc quyền. Cơ chế xác thực admin/PUK, định dạng dữ liệu và khóa quản trị phải được thiết kế riêng; không triển khai dưới dạng mã PIN mặc định hard-code.

## 7.4. Status word đề xuất

| **SW1SW2** | **Ý nghĩa**                                            | **Xử lý phía Desktop**                                        |
|------------|--------------------------------------------------------|---------------------------------------------------------------|
| 9000       | Thành công                                             | Tiếp tục xử lý response.                                      |
| 6700       | Sai độ dài APDU                                        | Kiểm tra Lc/Le và format input.                               |
| 6982       | Security status not satisfied                          | Yêu cầu PIN/xác thực trước; không retry mù.                   |
| 6983       | Authentication method blocked                          | Thông báo PIN đã block; chuyển quy trình unblock/thay thẻ.    |
| 6985       | Conditions not satisfied                               | Kiểm tra trạng thái thẻ, session hoặc trạng thái nghiệp vụ.   |
| 6A80       | Dữ liệu không hợp lệ                                   | Hiển thị lỗi input, không ghi nhận nghiệp vụ.                 |
| 6A82       | Không tìm thấy đối tượng                               | Kiểm tra key slot/record/AID.                                 |
| 6D00       | INS không hỗ trợ                                       | Sai phiên bản applet hoặc INS không được triển khai.          |
| 6E00       | CLA không hỗ trợ                                       | Sai CLA/protocol.                                             |
| 63Cx       | Tham số xác thực sai; X còn lượt (theo quy ước applet) | Hiển thị số lượt còn lại; tránh ghi PIN.                      |
| 6F00       | Lỗi thực thi không xác định                            | Ghi mã lỗi kỹ thuật không nhạy cảm, kết thúc session an toàn. |

## 7.5. Quy ước payload ký

Payload phải có encoding duy nhất, có version và không phụ thuộc cách trình bày trên giao diện. Đề xuất dùng TLV hoặc JSON canonical đã chuẩn hóa; với đồ án, TLV nhị phân phiên bản hóa giúp applet xử lý ổn định hơn. Không nối chuỗi tùy ý hoặc phụ thuộc locale (dấu phẩy/dấu chấm thập phân).

| **Trường**               | **Kiểu / độ dài đề xuất**                     | **Ghi chú**                                          |
|--------------------------|-----------------------------------------------|------------------------------------------------------|
| protocol_version         | 1 byte                                        | Phiên bản định dạng payload.                         |
| operation_code           | 2 bytes                                       | PAYMENT, PARCEL_HANDOVER, FACILITY_CHECKIN...        |
| card_id                  | 16 bytes UUID                                 | Không dùng card_number hiển thị làm khóa duy nhất.   |
| transaction_id           | 16 bytes UUID                                 | Có mặt với nghiệp vụ giao dịch.                      |
| amount_minor             | 8 bytes signed/unsigned theo chuẩn thống nhất | Đơn vị nhỏ nhất của currency; ví dụ VND đồng nguyên. |
| currency                 | 3 ký tự ASCII                                 | Ví dụ VND.                                           |
| merchant_or_service_id   | 16 bytes hoặc length-prefixed                 | Định danh bên nhận tiền/dịch vụ.                     |
| nonce                    | 16–32 bytes                                   | Challenge mới, dùng một lần.                         |
| timestamp                | 8 bytes epoch millis hoặc seconds             | Quy định timezone/đơn vị rõ ràng.                    |
| payload_version / key_id | Độ dài xác định                               | Ràng buộc phiên bản và khóa ký.                      |

## 7.6. Tương thích simulator và thẻ vật lý

- Simulator hữu ích cho phát triển và demo luồng APDU nhưng không đại diện hoàn toàn cho giới hạn bảo mật/phần cứng của thẻ vật lý.

- Cần kiểm tra dung lượng EEPROM/RAM, thuật toán chữ ký, độ dài khóa, hỗ trợ SHA-256, xử lý APDU extended length và khả năng lưu trữ khóa.

- Khi simulator bị tắt/reset, trạng thái persistent có thể không được giữ tùy cấu hình; cần kiểm tra file system/instance lưu dữ liệu của simulator.

- Không giả định một thuật toán có sẵn chỉ vì JCDK compile được; phải kiểm tra runtime trên simulator và thẻ mục tiêu.

# 8. ĐẶC TẢ GIAO DIỆN DESKTOP

## 8.1. Quy chuẩn UI

- Java Swing là nền tảng giao diện; FlatLaf 3.5.4 cung cấp Look-and-Feel thống nhất.

- Bố cục chính gồm sidebar điều hướng, top bar hiển thị người dùng/reader/trạng thái DB, vùng nội dung và status bar.

- Dùng JTable có phân trang/lọc cho danh sách; form có label rõ, validation cạnh trường; dialog xác nhận cho thao tác không thể đảo ngược.

- Màu trạng thái phải thống nhất: xanh = thành công/ACTIVE; vàng = chờ/cảnh báo; đỏ = lỗi/LOCKED/REVOKED; xám = INACTIVE.

- Không hiển thị thông tin bí mật; PIN dùng JPasswordField và xóa ngay sau khi submit.

## 8.2. Danh sách màn hình

| **Mã màn hình** | **Tên màn hình**        | **Thành phần chính / hành động**                                                                 |
|-----------------|-------------------------|--------------------------------------------------------------------------------------------------|
| UI-01           | Đăng nhập               | Username, password, Login, thông báo lỗi, cấu hình kết nối ở chế độ Admin.                       |
| UI-02           | Dashboard               | Số cư dân active, thẻ active/blocked, booking hôm nay, giao dịch, bưu phẩm chờ.                  |
| UI-03           | Cư dân                  | Bảng cư dân, tìm kiếm, lọc, thêm/sửa, chi tiết, liên kết căn hộ và thẻ.                          |
| UI-04           | Căn hộ                  | Bảng tòa/tầng/căn, trạng thái, cư dân liên quan.                                                 |
| UI-05           | Thẻ thông minh          | Reader selector, card status, card detail, issue, personalize, activate, block, revoke, replace. |
| UI-06           | Xác thực thẻ            | Reader status, card identity, PIN input, challenge result, public key/key_id, kết quả verify.    |
| UI-07           | Tiện ích                | Danh mục tiện ích, khung giờ, sức chứa, phí và trạng thái.                                       |
| UI-08           | Booking / Check-in      | Lịch, bộ lọc, booking detail, xác thực thẻ, check-in/check-out.                                  |
| UI-09           | Ví và thanh toán        | Ví cư dân, số dư, nạp tiền, tạo thanh toán, kết quả chữ ký, lịch sử.                             |
| UI-10           | Bưu phẩm                | Tiếp nhận, danh sách chờ, xác thực người nhận, xác nhận bàn giao.                                |
| UI-11           | Yêu cầu dịch vụ         | Tạo yêu cầu, phân công, cập nhật trạng thái, lịch sử xử lý.                                      |
| UI-12           | Người dùng & phân quyền | User, role, permission, bật/tắt, lịch sử thay đổi.                                               |
| UI-13           | Báo cáo                 | Bộ lọc thời gian, bảng tổng hợp, biểu đồ, export.                                                |
| UI-14           | Audit log               | Bộ lọc actor/action/entity/outcome/time; xem chi tiết thay đổi.                                  |
| UI-15           | Cấu hình                | DB connection, reader, timeout, applet AID, chính sách PIN/challenge, thuật toán profile.        |

## 8.3. Trạng thái giao diện khi làm việc với thẻ

| **Trạng thái**  | **Hiển thị**                              | **Cho phép thao tác**                                 |
|-----------------|-------------------------------------------|-------------------------------------------------------|
| NO_READER       | Không tìm thấy đầu đọc                    | Chỉ cấu hình/thử dò lại; không gửi APDU.              |
| NO_CARD         | Reader đã có nhưng chưa có thẻ            | Chờ cắm thẻ.                                          |
| CARD_DETECTED   | Thẻ được phát hiện                        | SELECT AID / đọc thông tin.                           |
| APPLET_SELECTED | Applet sẵn sàng                           | Đọc trạng thái, verify PIN, ký theo quyền.            |
| PIN_VERIFIED    | PIN đúng trong session                    | Lệnh cần PIN được phép đến khi reset/rút thẻ/timeout. |
| CARD_BLOCKED    | Thẻ/PIN bị block hoặc server-side blocked | Không cho nghiệp vụ; chỉ xem hướng dẫn xử lý.         |
| CARD_REVOKED    | Thẻ bị thu hồi                            | Từ chối mọi nghiệp vụ.                                |
| ERROR           | Có lỗi reader/APDU                        | Reset channel và hiển thị mã lỗi an toàn.             |

# 9. MÔ HÌNH DỮ LIỆU POSTGRESQL

## 9.1. Nguyên tắc dữ liệu

- Dùng UUID làm khóa nội bộ cho các thực thể cốt lõi; các mã hiển thị có unique constraint riêng.

- Các bảng nghiệp vụ có created_at, updated_at; bảng lịch sử/audit có actor_id, event_time và correlation_id khi phù hợp.

- Dùng NUMERIC(18,2) hoặc đơn vị minor integer theo một chuẩn nhất quán cho giá trị tiền; tuyệt đối không dùng FLOAT cho tiền.

- Không lưu PIN, PUK dạng rõ, private key, password rõ hoặc secret challenge.

- Dùng foreign key, unique constraint, check constraint và index cho điều kiện nghiệp vụ quan trọng.

- Mọi giao dịch ví phải cập nhật ledger và balance trong cùng một transaction, có khóa đồng thời phù hợp.

## 9.2. Danh sách bảng đề xuất

| **Nhóm** | **Bảng**           | **Mục đích**                                       |
|----------|--------------------|----------------------------------------------------|
| Security | app_user           | Tài khoản nhân viên desktop.                       |
| Security | app_role           | Danh mục vai trò.                                  |
| Security | permission         | Danh mục quyền.                                    |
| Security | user_role          | Quan hệ user–role.                                 |
| Security | role_permission    | Quan hệ role–permission.                           |
| Resident | building           | Tòa nhà/khu.                                       |
| Resident | apartment          | Căn hộ.                                            |
| Resident | resident           | Hồ sơ cư dân.                                      |
| Card     | resident_card      | Vòng đời thẻ, cư dân liên kết, trạng thái.         |
| Card     | card_key           | Public key, key_id, thuật toán, trạng thái.        |
| Card     | card_challenge     | Challenge đã phát hành, thời hạn, trạng thái dùng. |
| Facility | facility           | Danh mục tiện ích.                                 |
| Facility | facility_slot      | Khung giờ/công suất.                               |
| Facility | facility_booking   | Đặt lịch.                                          |
| Facility | facility_usage     | Check-in/check-out.                                |
| Wallet   | wallet_account     | Ví của cư dân.                                     |
| Wallet   | wallet_transaction | Ledger giao dịch nạp/trừ/đảo.                      |
| Parcel   | parcel             | Bưu phẩm.                                          |
| Parcel   | parcel_handover    | Lịch sử bàn giao.                                  |
| Service  | service_request    | Yêu cầu dịch vụ.                                   |
| Audit    | audit_log          | Nhật ký hành động.                                 |
| Security | signature_record   | Bằng chứng chữ ký và kết quả thẩm định.            |

## 9.3. Từ điển dữ liệu các bảng cốt lõi

| **Bảng**           | **Trường chính**                                                                                                                      | **Ràng buộc / ghi chú**                                                                             |
|--------------------|---------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------|
| resident           | resident_id UUID PK; resident_code UNIQUE; full_name; phone; email; status; created_at; updated_at                                    | Không lưu dữ liệu không cần thiết. Có thể bổ sung giấy tờ định danh theo chính sách bảo vệ dữ liệu. |
| building           | building_id UUID PK; building_code UNIQUE; name; status                                                                               | Mã tòa duy nhất.                                                                                    |
| apartment          | apartment_id UUID PK; building_id FK; apartment_code; floor_no; status                                                                | UNIQUE(building_id, apartment_code).                                                                |
| resident_card      | card_id UUID PK; card_number UNIQUE; resident_id FK; status; issued_at; activated_at; blocked_at; revoked_at; applet_version          | Một thẻ ACTIVE tối đa cho một chủ sở hữu tại thời điểm; quản lý lịch sử thay đổi.                   |
| card_key           | key_id UUID PK; card_id FK; public_key BYTEA; algorithm; key_size; fingerprint; status; valid_from; revoked_at                        | Chỉ lưu public key; private key ở chip. Index card_id/status.                                       |
| card_challenge     | challenge_id UUID PK; card_id FK; nonce_hash; operation; created_at; expires_at; used_at; result                                      | Không cần lưu nonce dạng rõ sau khi xác minh; challenge phải dùng một lần.                          |
| signature_record   | signature_id UUID PK; card_id FK; key_id FK; operation; payload_hash; signature BYTEA; verify_status; verified_at; transaction_id     | Không lưu bí mật; lưu payload canonical hoặc reference tới bản ghi nghiệp vụ để đối chiếu.          |
| wallet_account     | wallet_id UUID PK; resident_id FK; currency; balance NUMERIC(18,2); status; updated_at                                                | CHECK(balance \>= 0) nếu không cho thấu chi; balance phải đối soát ledger.                          |
| wallet_transaction | transaction_id UUID PK; wallet_id FK; type; amount NUMERIC(18,2); direction; status; idempotency_key UNIQUE; reference_id; created_at | Không UPDATE/DELETE giao dịch đã commit; sai sót bằng REVERSAL.                                     |
| facility_booking   | booking_id UUID PK; resident_id FK; facility_id FK; start_at; end_at; people_count; status; created_at                                | Kiểm tra overlap/capacity trong transaction.                                                        |
| facility_usage     | usage_id UUID PK; booking_id FK NULL; resident_id FK; facility_id FK; check_in_at; check_out_at; card_id FK                           | Một lượt check-in hợp lệ; hỗ trợ walk-in theo chính sách.                                           |
| parcel             | parcel_id UUID PK; tracking_code; resident_id FK; apartment_id FK; courier; status; received_at; received_by                          | Có index status + received_at để tra cứu parcel chờ.                                                |
| parcel_handover    | handover_id UUID PK; parcel_id FK; receiver_resident_id FK; card_id FK; signature_id FK NULL; handed_at; handed_by                    | Một bàn giao thành công cho một parcel.                                                             |
| service_request    | request_id UUID PK; resident_id FK; category; description; priority; status; assigned_to FK; created_at; closed_at                    | Giữ lịch sử trạng thái qua bảng history nếu cần audit chi tiết.                                     |
| audit_log          | audit_id BIGSERIAL PK; actor_id; action; entity_type; entity_id; outcome; event_time; correlation_id; details JSONB                   | Không ghi PIN/password/private key; hạn chế quyền UPDATE/DELETE.                                    |

## 9.4. Chỉ mục và toàn vẹn dữ liệu

- Index resident(resident_code), resident(phone), resident(full_name) tùy tần suất tìm kiếm.

- Index resident_card(card_number), resident_card(resident_id, status), card_key(card_id, status).

- Index card_challenge(card_id, expires_at, used_at), card_challenge(challenge_id).

- Index facility_booking(facility_id, start_at, end_at, status) và facility_usage(resident_id, check_in_at).

- Index wallet_transaction(wallet_id, created_at DESC), unique(idempotency_key).

- Index parcel(status, received_at), service_request(status, created_at), audit_log(event_time DESC, actor_id, action).

- Thiết lập FK với ON DELETE RESTRICT cho dữ liệu lịch sử; ưu tiên soft delete/status thay vì xóa vật lý.

## 9.5. Giao dịch đồng thời và đối soát số dư

Khi thanh toán: BEGIN → SELECT wallet_account FOR UPDATE → kiểm tra status và balance → INSERT wallet_transaction → UPDATE wallet_account.balance → INSERT audit/signature references → COMMIT. Nếu bất kỳ bước nào lỗi thì ROLLBACK. Không cho phép client tự gửi số dư mới để ghi đè. Một job/báo cáo đối soát nên so sánh balance hiện tại với tổng ledger theo wallet.

# 10. YÊU CẦU PHI CHỨC NĂNG

| **Mã** | **Nhóm**          | **Yêu cầu**                                                                                                   |
|--------|-------------------|---------------------------------------------------------------------------------------------------------------|
| NFR-01 | Hiệu năng         | Các truy vấn danh sách thông thường phản hồi mục tiêu dưới 2 giây với dataset demo; dùng phân trang và index. |
| NFR-02 | Hiệu năng         | Tác vụ APDU hiển thị tiến trình/trạng thái; timeout có cấu hình và không treo UI thread.                      |
| NFR-03 | Bảo mật           | Mật khẩu chỉ lưu dạng hash; PIN không lưu trên DB; private key không rời thẻ.                                 |
| NFR-04 | Bảo mật           | Mọi thao tác nghiệp vụ kiểm tra authentication + authorization tại service layer.                             |
| NFR-05 | Bảo mật           | Chữ ký kiểm tra theo public key active, trạng thái thẻ và anti-replay.                                        |
| NFR-06 | Toàn vẹn          | Giao dịch ví atomic; chống ghi trùng bằng idempotency key.                                                    |
| NFR-07 | Khả dụng          | Mất reader không làm crash ứng dụng; có thể kết nối lại.                                                      |
| NFR-08 | Khả dụng          | Mất DB phải rollback thao tác ghi và hiển thị thông báo có thể xử lý.                                         |
| NFR-09 | Tương thích       | Desktop build target Java 17; hệ điều hành Windows 10/11 hoặc Linux với PC/SC.                                |
| NFR-10 | Bảo trì           | Phân lớp UI/service/repository/card adapter; cấu hình ngoài source code.                                      |
| NFR-11 | Khả năng kiểm thử | Có mock CardService/Repository cho unit test; có test tích hợp với simulator.                                 |
| NFR-12 | Dữ liệu           | Backup PostgreSQL định kỳ; thử nghiệm restore; giữ audit theo chính sách.                                     |
| NFR-13 | UX                | Thông báo lỗi tiếng Việt rõ ràng; không hiển thị stack trace cho người dùng cuối.                             |
| NFR-14 | Đóng gói          | Maven package tạo shaded JAR; cấu hình DB ngoài JAR để không đóng cứng mật khẩu.                              |

## 10.1. Tech stack baseline

| **Thành phần**        | **Phiên bản / yêu cầu**              | **Ghi chú**                                                                        |
|-----------------------|--------------------------------------|------------------------------------------------------------------------------------|
| Java JDK              | 17 trở lên; target Java 17           | Maven compiler release=17.                                                         |
| FlatLaf               | 3.5.4                                | Swing Look-and-Feel; khóa phiên bản trong pom.xml.                                 |
| PostgreSQL JDBC       | 42.7.4                               | Driver; không đồng nghĩa phiên bản PostgreSQL Server.                              |
| Maven Compiler Plugin | 3.13.0                               | Build Java.                                                                        |
| Exec Maven Plugin     | 3.5.0                                | Chạy mvn compile exec:java.                                                        |
| Maven Shade Plugin    | 3.6.0                                | Đóng gói JAR kèm dependency.                                                       |
| Java Card SDK/JCDK    | 2.2.2 trở lên theo hướng dẫn hiện có | Cài riêng trong Eclipse/môi trường Java Card, không phải dependency Maven desktop. |
| Java Card Simulator   | JCDK 26 theo README                  | Tùy chọn phát triển/demo; không bắt buộc khi chạy thẻ vật lý.                      |
| Maven                 | 3.9.11 trong môi trường tham chiếu   | Repository chưa có Maven Wrapper.                                                  |
| PostgreSQL Server     | Chưa khóa phiên bản                  | Nhóm cần thống nhất phiên bản tối thiểu/chính thức.                                |
| PC/SC                 | Reader + middleware/driver           | Linux cần pcscd; simulator cần driver PC/SC tương ứng.                             |

*Lệnh build/chạy dự kiến trong thư mục desktop: mvn compile exec:java; mvn package; java -jar target/smart-resident-desktop-1.0.0-shaded.jar. File db.properties cần được cấu hình ngoài hoặc trong resources theo hướng dẫn dự án; không đưa mật khẩu thật vào repository.*

# 11. QUY TẮC KIỂM TRA VÀ XỬ LÝ LỖI

| **Tình huống**            | **Mã / nhóm lỗi**                   | **Hành vi hệ thống**                                                                                      |
|---------------------------|-------------------------------------|-----------------------------------------------------------------------------------------------------------|
| Không kết nối PostgreSQL  | DB_CONNECTION_ERROR                 | Không cho tạo giao dịch; hiển thị trạng thái DB offline; không dùng dữ liệu cache để xác nhận thanh toán. |
| Reader không tồn tại      | READER_NOT_FOUND                    | Cho phép chọn reader khác hoặc dò lại; không gửi APDU.                                                    |
| Không có thẻ              | CARD_NOT_PRESENT                    | Hủy thao tác đang chờ; giải phóng CardChannel.                                                            |
| Sai AID/applet            | APPLET_NOT_SUPPORTED                | Dừng nghiệp vụ; đề nghị kiểm tra applet/phiên bản.                                                        |
| PIN sai                   | PIN_INVALID                         | Hiển thị số lần còn lại nếu applet trả; không log PIN.                                                    |
| PIN bị block              | PIN_BLOCKED                         | Khóa thao tác cần PIN; chuyển quy trình unblock/thay thẻ.                                                 |
| Thẻ bị khóa/thu hồi       | CARD_BLOCKED / CARD_REVOKED         | Từ chối nghiệp vụ online và ghi audit attempt.                                                            |
| Chữ ký không hợp lệ       | SIGNATURE_INVALID                   | Không hoàn tất nghiệp vụ; lưu kết quả verify và correlation_id.                                           |
| Challenge hết hạn/đã dùng | CHALLENGE_EXPIRED / REPLAY_DETECTED | Từ chối; sinh challenge mới khi người dùng bắt đầu lại.                                                   |
| Không đủ số dư            | INSUFFICIENT_BALANCE                | Từ chối debit; không thay đổi balance.                                                                    |
| Trùng idempotency key     | DUPLICATE_REQUEST                   | Trả lại kết quả giao dịch đã xử lý; không ghi trùng.                                                      |
| Lỗi transaction DB        | TRANSACTION_FAILED                  | Rollback; không thông báo thành công nếu chưa commit.                                                     |

## 11.1. Quy tắc thông báo

- Thông báo người dùng cần nêu nguyên nhân ở mức nghiệp vụ và bước tiếp theo; không hiển thị SQL, stack trace, đường dẫn hoặc dữ liệu bí mật.

- Mỗi lỗi kỹ thuật cần correlation_id để tra cứu log; correlation_id không chứa thông tin cá nhân.

- Mọi thao tác bị từ chối do thẻ giả, thẻ khóa, PIN block hoặc chữ ký sai phải được ghi nhận ở mức audit phù hợp.

# 12. KIỂM THỬ VÀ TIÊU CHÍ NGHIỆM THU

## 12.1. Phạm vi kiểm thử

| **Loại kiểm thử** | **Nội dung**                                                                                                       |
|-------------------|--------------------------------------------------------------------------------------------------------------------|
| Unit test         | Validate dữ liệu, permission evaluator, canonical payload, service nghiệp vụ, logic tính số dư.                    |
| Repository test   | CRUD, FK/unique/check constraints, transaction rollback, phân trang.                                               |
| Applet test       | SELECT AID, GET_CARD_INFO, VERIFY_PIN đúng/sai, retry limit, blocked PIN, sign/verify.                             |
| Integration test  | Desktop ↔ PC/SC simulator ↔ applet; Desktop ↔ PostgreSQL; end-to-end phát hành thẻ và thanh toán.                  |
| Security test     | Replay challenge, signature tampering, revoked key, blocked card, sai role, SQL injection cơ bản, log secret scan. |
| UAT               | Nhân viên thực hiện các kịch bản cư dân, booking, ví, bưu phẩm, yêu cầu dịch vụ.                                   |

## 12.2. Kịch bản nghiệm thu chính

| **ID** | **Kịch bản**           | **Dữ liệu / thao tác**                   | **Kết quả mong đợi**                                               |
|--------|------------------------|------------------------------------------|--------------------------------------------------------------------|
| AT-01  | Đăng nhập hợp lệ       | Tài khoản active đúng password           | Đăng nhập thành công; role đúng; audit có LOGIN_SUCCESS.           |
| AT-02  | Đăng nhập sai          | Nhập sai password vượt ngưỡng            | Tài khoản bị LOCKED theo cấu hình; không lộ chi tiết bí mật.       |
| AT-03  | Cấp phát thẻ           | Cư dân active + thẻ trống                | Applet được cá thể hóa; public key đăng ký; thẻ active.            |
| AT-04  | Xác thực PIN đúng      | Thẻ active, nhập PIN đúng                | Applet trả success; số lần thử không giảm.                         |
| AT-05  | Xác thực PIN sai       | Nhập PIN sai lặp lại                     | Retry counter giảm trên thẻ; hết lượt thì blocked.                 |
| AT-06  | PIN không lưu DB       | Thực hiện verify PIN và kiểm tra DB/log  | Không tìm thấy PIN/PIN hash ngoài thẻ; log không có PIN.           |
| AT-07  | Challenge ký hợp lệ    | Nonce mới, key active                    | Chữ ký verify thành công; challenge được đánh dấu used.            |
| AT-08  | Replay challenge       | Gửi lại challenge đã dùng                | Verifier từ chối REPLAY_DETECTED.                                  |
| AT-09  | Sửa payload            | Thay amount sau khi ký                   | Chữ ký verify thất bại; không tạo debit.                           |
| AT-10  | Khóa thẻ mất           | Chuyển card state BLOCKED/REVOKED        | Mọi xác thực online tiếp theo bị từ chối.                          |
| AT-11  | Đặt lịch vượt sức chứa | Hai booking đồng thời vượt capacity      | Chỉ số booking được xác nhận không vượt sức chứa.                  |
| AT-12  | Thanh toán đủ tiền     | Ví active, đủ balance, signature valid   | Một debit được commit; balance và ledger khớp.                     |
| AT-13  | Thanh toán thiếu tiền  | Balance nhỏ hơn amount                   | DECLINED; balance không thay đổi.                                  |
| AT-14  | Retry thanh toán       | Gửi lại cùng idempotency_key             | Không trừ tiền hai lần; trả kết quả giao dịch gốc.                 |
| AT-15  | Bàn giao bưu phẩm      | Cư dân đúng, thẻ active, proof hợp lệ    | Parcel chuyển DELIVERED; lưu người bàn giao/chữ ký nếu bật.        |
| AT-16  | Phân quyền             | Nhân viên không có permission gọi action | Service từ chối dù UI cố gọi trực tiếp.                            |
| AT-17  | Mất reader giữa lệnh   | Rút thẻ trong khi chờ APDU               | Ứng dụng không crash; hủy session; không ghi nghiệp vụ thành công. |
| AT-18  | DB lỗi giữa thanh toán | Ngắt DB trước commit                     | Transaction rollback; không có debit một phần.                     |

## 12.3. Điều kiện hoàn thành phiên bản

- Tất cả test Must trong AT-01 đến AT-18 đạt hoặc có biên bản ngoại lệ được chấp thuận.

- Không có lỗi nghiêm trọng làm mất dữ liệu, ghi trùng giao dịch, bỏ qua xác thực hoặc rò rỉ PIN/private key.

- Các luồng phát hành thẻ, xác thực chữ ký, khóa thẻ, booking, thanh toán mô phỏng và bàn giao bưu phẩm chạy end-to-end trên simulator.

- Có hướng dẫn cài đặt, cấu hình DB, cài applet, kết nối reader, chạy desktop và khôi phục dữ liệu demo.

# 13. PHẠM VI TRIỂN KHAI THEO GIAI ĐOẠN

| **Giai đoạn**               | **Phạm vi**                                                                               | **Kết quả bàn giao**                                 |
|-----------------------------|-------------------------------------------------------------------------------------------|------------------------------------------------------|
| Phase 1 – Foundation        | Maven project, FlatLaf shell, DB connection, schema, login/RBAC, resident/apartment CRUD. | Desktop chạy được; DB schema; unit test nền tảng.    |
| Phase 2 – Smart Card        | Applet SELECT, card info, PIN verify/change/retry, generate key, get public key.          | Applet + APDU spec; simulator integration; test PIN. |
| Phase 3 – Digital Signature | Challenge–response, verify public key, chống replay, key lifecycle, card block/revoke.    | Luồng xác thực thẻ có bằng chứng chữ ký.             |
| Phase 4 – Facilities        | Facility, booking, check-in/out, usage history.                                           | Nghiệp vụ tiện ích end-to-end.                       |
| Phase 5 – Wallet            | Wallet, topup, payment signature, ledger, idempotency, reports.                           | Ví nội khu mô phỏng; đối soát.                       |
| Phase 6 – Resident Services | Parcel, handover, service request, audit/report refinements.                              | Hoàn thiện demo theo đề tài.                         |
| Phase 7 – Hardening         | Security testing, PC/SC hardware test, backup/restore, packaging, user guide.             | Bản phát hành demo và biên bản nghiệm thu.           |

# 14. CÁC QUYẾT ĐỊNH CẦN CHỐT TRƯỚC KHI TRIỂN KHAI

| **Chủ đề**          | **Đề xuất baseline**                                                         | **Điểm cần xác nhận**                                                             |
|---------------------|------------------------------------------------------------------------------|-----------------------------------------------------------------------------------|
| Thẻ mục tiêu        | Simulator JCDK26 cho phát triển; sau đó kiểm thử một dòng thẻ vật lý cụ thể. | Tên model/chip, dung lượng, thuật toán hỗ trợ, reader.                            |
| Thuật toán chữ ký   | Chọn một profile tương thích end-to-end từ Java Card API và Java SE JCA.     | RSA/ECDSA, key size, SHA-256, padding/encoding; không khóa trước capability test. |
| PIN policy          | PIN 6–8 chữ số, retry limit cấu hình (ví dụ 3), đổi PIN lần đầu.             | Độ dài, retry, PUK/admin unblock và kênh nhập PIN.                                |
| Secure messaging    | Sử dụng cơ chế secure channel của card/platform khi có hỗ trợ.               | SCP03 hoặc secure messaging tương đương; phạm vi demo nếu không hỗ trợ.           |
| PostgreSQL Server   | Chọn phiên bản server cố định cho môi trường demo/triển khai.                | Tech stack hiện tại chưa khóa version server.                                     |
| Ví nội khu          | Online ledger, PostgreSQL là nguồn số dư chuẩn.                              | Có cần nạp/chi qua cổng thanh toán thật hay chỉ mô phỏng?                         |
| Thông tin trên chip | Chỉ lưu định danh tham chiếu, căn hộ code nếu cần và key material.           | Chốt chính xác trường dữ liệu cá nhân nào thực sự phải lưu trên chip.             |
| Chứng thư số        | DB lưu public key nội bộ cho bản đồ án.                                      | Có yêu cầu CA/certificate/PKI hay không?                                          |
| Cấp quyền tiện ích  | Theo booking và role nhân viên; kiểm tra trạng thái thẻ online.              | Có tích hợp barrier/turnstile/gym access control không?                           |
| Dữ liệu cá nhân     | Thu thập tối thiểu và phân quyền xem.                                        | Thời hạn lưu, backup, quyền xem/export, quy định bảo vệ dữ liệu áp dụng.          |

*Các mục trong cột “Điểm cần xác nhận” là quyết định kiến trúc còn mở, không phải chức năng đã được khẳng định là có trong mã nguồn hiện tại.*

# PHỤ LỤC A. DANH MỤC YÊU CẦU

| **Mã** | **Tên yêu cầu**                      | **Ưu tiên** |
|--------|--------------------------------------|-------------|
| FR-01  | Đăng nhập desktop                    | Must        |
| FR-02  | Đăng xuất và khóa phiên              | Must        |
| FR-03  | Quản lý hồ sơ cư dân                 | Must        |
| FR-04  | Quản lý căn hộ                       | Must        |
| FR-05  | Kết nối đầu đọc và phát hiện thẻ     | Must        |
| FR-06  | Cấp phát và cá thể hóa thẻ           | Must        |
| FR-07  | Xem thông tin và trạng thái thẻ      | Must        |
| FR-08  | Khóa, thu hồi và cấp lại thẻ         | Must        |
| FR-09  | Xác thực PIN trên thẻ                | Must        |
| FR-10  | Đổi PIN                              | Must        |
| FR-11  | Mở khóa PIN                          | Should      |
| FR-12  | Xác thực thẻ bằng challenge–response | Must        |
| FR-13  | Ký xác nhận dữ liệu/giao dịch        | Should      |
| FR-14  | Quản lý danh mục tiện ích            | Must        |
| FR-15  | Đăng ký và đặt lịch tiện ích         | Must        |
| FR-16  | Xác nhận sử dụng tiện ích            | Must        |
| FR-17  | Tạo và quản lý ví cư dân             | Should      |
| FR-18  | Nạp tiền ví                          | Should      |
| FR-19  | Thanh toán bằng thẻ                  | Should      |
| FR-20  | Tra cứu và đối soát giao dịch        | Should      |
| FR-21  | Tiếp nhận bưu phẩm                   | Must        |
| FR-22  | Xác nhận bàn giao bưu phẩm           | Should      |
| FR-23  | Đăng ký và xử lý yêu cầu dịch vụ     | Should      |
| FR-24  | Quản lý tài khoản và quyền           | Must        |
| FR-25  | Báo cáo và dashboard                 | Should      |
| FR-26  | Audit log                            | Must        |

# PHỤ LỤC B. THUẬT NGỮ

| **Thuật ngữ**      | **Giải thích**                                                                                    |
|--------------------|---------------------------------------------------------------------------------------------------|
| AID                | Application Identifier – mã định danh ứng dụng trên thẻ.                                          |
| APDU               | Application Protocol Data Unit – đơn vị lệnh/phản hồi trao đổi với smart card.                    |
| Applet             | Ứng dụng chạy trong môi trường Java Card trên chip.                                               |
| PC/SC              | Chuẩn giao tiếp giữa máy tính, middleware và đầu đọc thẻ thông minh.                              |
| PIN                | Personal Identification Number – mã bí mật được applet kiểm tra và giới hạn số lần thử.           |
| PUK                | Personal Unblocking Key – bí mật/quyền dùng cho quy trình mở khóa PIN nếu applet thiết kế hỗ trợ. |
| Private key        | Khóa riêng dùng tạo chữ ký; phải được bảo vệ trong chip.                                          |
| Public key         | Khóa công khai dùng thẩm định chữ ký.                                                             |
| Digital signature  | Chữ ký số – cơ chế xác minh nguồn ký và tính toàn vẹn dữ liệu.                                    |
| Challenge–response | Cơ chế xác thực bằng thử thách ngẫu nhiên và phản hồi được ký.                                    |
| Nonce              | Giá trị ngẫu nhiên chỉ dùng một lần để chống replay.                                              |
| RBAC               | Role-Based Access Control – kiểm soát truy cập dựa trên vai trò.                                  |
| Ledger             | Sổ giao dịch bất biến theo nghiệp vụ; điều chỉnh bằng giao dịch đảo.                              |
| Idempotency key    | Khóa giúp một yêu cầu retry nhiều lần vẫn chỉ tạo một kết quả nghiệp vụ.                          |

# PHỤ LỤC C. CHECKLIST TRIỂN KHAI KỸ THUẬT

- [ ] Tạo schema và migration PostgreSQL; seed role/permission và dữ liệu demo.

- [ ] Cấu hình Java 17, Maven, FlatLaf và PostgreSQL JDBC theo version baseline.

- [ ] Cài Eclipse + Java Card SDK/JCDK; cấu hình simulator và PC/SC reader driver.

- [ ] Xác nhận AID, CLA, INS và status word thống nhất giữa desktop và applet.

- [ ] Kiểm tra khả năng tạo key pair, xuất public key, ký và verify trên đúng simulator/thẻ mục tiêu.

- [ ] Kiểm thử PIN retry counter tồn tại trên thẻ sau khi reset applet/session theo đúng kỳ vọng.

- [ ] Thử replay challenge, thay đổi payload, revoked key và card blocked.

- [ ] Thử ngắt reader/DB ở mọi bước nhạy cảm và xác nhận không ghi nhận nghiệp vụ một phần.

- [ ] Kiểm tra log để đảm bảo không có PIN, password hoặc private key.

- [ ] Đóng gói shaded JAR; cấu hình db.properties ngoài artifact; viết README triển khai và dữ liệu demo.
