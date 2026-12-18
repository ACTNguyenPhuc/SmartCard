-- =====================================================================
-- Smart Resident Card - dữ liệu mẫu (demo)
-- Chạy SAU schema.sql, trên DB trống / vừa reset:
--     psql -v ON_ERROR_STOP=1 -1 -d smartresident -f database/seed.sql
--
-- Tài khoản demo:  admin / Admin@123 ;  manager, reception, security,
--                  finance, facility (và security03 - đang LOCKED) / Demo@123 ;
--                  resident01 (RESIDENT, liên kết CD-0001) / Demo@123
--   password_hash là bcrypt thật (jBCrypt 0.4, cost 10), sinh bằng chương trình Java.
--
-- Quyền: bảng permission / role_permission được SINH TỪ
--   desktop/.../security/Permission.java (nguồn sự thật) - đừng sửa tay.
--
-- THỜI GIAN TƯƠNG ĐỐI: dữ liệu "hôm nay" dùng CURRENT_DATE +/- n ngày để
--   dashboard luôn có booking/giao dịch/bưu phẩm của ngày hiện tại.
--
-- LƯU Ý VỀ THẺ DEMO: public key trong card_key là cặp khóa RSA-2048 SINH THẬT
--   (SPKI DER + fingerprint đúng) nhưng PRIVATE KEY ĐÃ BỊ HỦY -> thẻ seed KHÔNG có
--   private key tương ứng trên chip/simulator và không thể ký challenge. Chữ ký trong
--   signature_record của seed cũng chỉ là placeholder. Thẻ thật để thử luồng
--   challenge/thanh toán: cấp bằng wizard "Phát hành thẻ" + reader Simulator.
-- =====================================================================

-- ---- hàm trợ giúp tạm (chỉ tồn tại trong phiên chạy seed) ----------
CREATE OR REPLACE FUNCTION pg_temp.ts(d int, t time) RETURNS timestamptz LANGUAGE sql STABLE AS
$$ SELECT ((CURRENT_DATE + d) + t)::timestamptz $$;
CREATE OR REPLACE FUNCTION pg_temp.uid(p_username text) RETURNS uuid LANGUAGE sql STABLE AS
$$ SELECT user_id FROM app_user WHERE username = p_username $$;
CREATE OR REPLACE FUNCTION pg_temp.rid(p_code text) RETURNS uuid LANGUAGE sql STABLE AS
$$ SELECT resident_id FROM resident WHERE resident_code = p_code $$;
CREATE OR REPLACE FUNCTION pg_temp.aid(p_code text) RETURNS uuid LANGUAGE sql STABLE AS
$$ SELECT apartment_id FROM apartment WHERE apartment_code = p_code $$;
CREATE OR REPLACE FUNCTION pg_temp.cid(p_number text) RETURNS uuid LANGUAGE sql STABLE AS
$$ SELECT card_id FROM resident_card WHERE card_number = p_number $$;
CREATE OR REPLACE FUNCTION pg_temp.fid(p_code text) RETURNS uuid LANGUAGE sql STABLE AS
$$ SELECT facility_id FROM facility WHERE facility_code = p_code $$;
CREATE OR REPLACE FUNCTION pg_temp.kid(p_number text, p_label text) RETURNS uuid LANGUAGE sql STABLE AS
$$ SELECT k.key_id FROM card_key k JOIN resident_card c USING (card_id)
    WHERE c.card_number = p_number AND k.key_label = p_label $$;

-- =====================================================================
-- 1. VAI TRÒ, QUYỀN
-- =====================================================================
INSERT INTO app_role (role_code, role_name, description) VALUES
  ('ADMIN',     'Quản trị hệ thống',     'Quản lý tài khoản, vai trò, cấu hình, trạng thái thẻ và nhật ký hệ thống.'),
  ('MANAGER',   'Ban quản lý',           'Quản lý hồ sơ cư dân/căn hộ, thẻ, tiện ích và dịch vụ.'),
  ('RECEPTION', 'Lễ tân',                'Tra cứu cư dân, ghi nhận bưu phẩm, xác nhận bàn giao.'),
  ('SECURITY',  'Nhân viên an ninh',     'Xác thực thẻ, kiểm tra trạng thái và xác nhận quyền sử dụng tiện ích.'),
  ('FINANCE',   'Thu ngân / tài chính',  'Nạp ví, ghi nhận thanh toán, tra cứu và đối soát giao dịch.'),
  ('FACILITY',  'Nhân viên tiện ích',    'Quản lý lịch và xác nhận sử dụng tiện ích được phân công.'),
  ('RESIDENT',  'Cư dân',                'Tài khoản cư dân: xem thông tin/trạng thái thẻ của mình và đổi PIN (CARD_SELF).');

-- >>> BẮT ĐẦU phần sinh từ Permission.java
INSERT INTO permission (permission_code, description) VALUES
  ('USER_MANAGE', 'Quản lý user / role'),
  ('CONFIG_MANAGE', 'Cấu hình hệ thống'),
  ('AUDIT_VIEW', 'Xem audit log (theo phạm vi)'),
  ('AUDIT_VIEW_ALL', 'Xem toàn bộ audit log'),
  ('RESIDENT_LOOKUP', 'Tra cứu cư dân (thông tin tối thiểu)'),
  ('RESIDENT_VIEW', 'Xem hồ sơ cư dân'),
  ('RESIDENT_CREATE', 'Tạo cư dân'),
  ('RESIDENT_UPDATE', 'Sửa cư dân / đổi trạng thái'),
  ('APARTMENT_VIEW', 'Xem căn hộ'),
  ('APARTMENT_MANAGE', 'Quản lý căn hộ'),
  ('CARD_READ', 'Kết nối reader / đọc thẻ'),
  ('CARD_VERIFY', 'Xác thực PIN / challenge'),
  ('CARD_VIEW', 'Xem danh sách / chi tiết thẻ'),
  ('CARD_ISSUE', 'Cấp phát / cá thể hóa thẻ'),
  ('CARD_BLOCK', 'Khóa thẻ'),
  ('CARD_REVOKE', 'Thu hồi thẻ'),
  ('CARD_UNBLOCK', 'Mở khóa PIN'),
  ('CARD_SELF', 'Cư dân tự xem thẻ của mình / đổi PIN'),
  ('RECOVERY_REQUEST', 'Tạo yêu cầu khôi phục thẻ (kèm xác minh danh tính)'),
  ('RECOVERY_APPROVE', 'Phê duyệt / từ chối yêu cầu khôi phục'),
  ('RECOVERY_EXECUTE', 'Thực hiện khôi phục Master Key sang thẻ mới'),
  ('RECOVERY_KEY_MANAGE', 'Quản lý vòng đời khóa Recovery'),
  ('FACILITY_VIEW', 'Xem tiện ích / booking'),
  ('FACILITY_MANAGE', 'Quản lý danh mục tiện ích'),
  ('BOOKING_MANAGE', 'Tạo / hủy booking'),
  ('FACILITY_CHECKIN', 'Check-in / check-out'),
  ('FACILITY_OVERRIDE', 'Override check-in (có lý do)'),
  ('WALLET_VIEW', 'Xem ví / giao dịch'),
  ('WALLET_MANAGE', 'Tạo / quản lý ví'),
  ('WALLET_TOPUP', 'Nạp tiền ví'),
  ('WALLET_PAY', 'Thanh toán bằng thẻ'),
  ('WALLET_REVERSE', 'Đảo giao dịch (REVERSAL)'),
  ('FINANCE_REPORT', 'Báo cáo / đối soát tài chính'),
  ('PARCEL_VIEW', 'Xem bưu phẩm'),
  ('PARCEL_CREATE', 'Tiếp nhận bưu phẩm'),
  ('PARCEL_HANDOVER', 'Bàn giao bưu phẩm'),
  ('PARCEL_UNDO', 'Hoàn tác bàn giao'),
  ('SERVICE_REQUEST_VIEW', 'Xem yêu cầu dịch vụ'),
  ('SERVICE_REQUEST_CREATE', 'Tạo yêu cầu dịch vụ'),
  ('SERVICE_REQUEST_UPDATE', 'Cập nhật / đổi trạng thái yêu cầu'),
  ('SERVICE_REQUEST_ASSIGN', 'Phân công yêu cầu'),
  ('DASHBOARD_VIEW', 'Xem dashboard'),
  ('REPORT_VIEW', 'Xem báo cáo (theo phạm vi vai trò)'),
  ('REPORT_ALL', 'Xem mọi báo cáo');

INSERT INTO role_permission (role_id, permission_id)
SELECT r.role_id, p.permission_id
  FROM app_role r JOIN permission p ON (r.role_code, p.permission_code) IN (VALUES
    ('ADMIN','USER_MANAGE'),
    ('ADMIN','CONFIG_MANAGE'),
    ('ADMIN','AUDIT_VIEW'),
    ('MANAGER','AUDIT_VIEW'),
    ('ADMIN','AUDIT_VIEW_ALL'),
    ('ADMIN','RESIDENT_LOOKUP'),
    ('MANAGER','RESIDENT_LOOKUP'),
    ('RECEPTION','RESIDENT_LOOKUP'),
    ('SECURITY','RESIDENT_LOOKUP'),
    ('FINANCE','RESIDENT_LOOKUP'),
    ('FACILITY','RESIDENT_LOOKUP'),
    ('ADMIN','RESIDENT_VIEW'),
    ('MANAGER','RESIDENT_VIEW'),
    ('ADMIN','RESIDENT_CREATE'),
    ('MANAGER','RESIDENT_CREATE'),
    ('ADMIN','RESIDENT_UPDATE'),
    ('MANAGER','RESIDENT_UPDATE'),
    ('ADMIN','APARTMENT_VIEW'),
    ('MANAGER','APARTMENT_VIEW'),
    ('ADMIN','APARTMENT_MANAGE'),
    ('MANAGER','APARTMENT_MANAGE'),
    ('ADMIN','CARD_READ'),
    ('MANAGER','CARD_READ'),
    ('RECEPTION','CARD_READ'),
    ('SECURITY','CARD_READ'),
    ('FINANCE','CARD_READ'),
    ('FACILITY','CARD_READ'),
    ('ADMIN','CARD_VERIFY'),
    ('MANAGER','CARD_VERIFY'),
    ('RECEPTION','CARD_VERIFY'),
    ('SECURITY','CARD_VERIFY'),
    ('FINANCE','CARD_VERIFY'),
    ('FACILITY','CARD_VERIFY'),
    ('ADMIN','CARD_VIEW'),
    ('MANAGER','CARD_VIEW'),
    ('SECURITY','CARD_VIEW'),
    ('ADMIN','CARD_ISSUE'),
    ('MANAGER','CARD_ISSUE'),
    ('ADMIN','CARD_BLOCK'),
    ('MANAGER','CARD_BLOCK'),
    ('SECURITY','CARD_BLOCK'),
    ('ADMIN','CARD_REVOKE'),
    ('MANAGER','CARD_REVOKE'),
    ('SECURITY','CARD_REVOKE'),
    ('ADMIN','CARD_UNBLOCK'),
    ('RESIDENT','CARD_SELF'),
    ('ADMIN','RECOVERY_REQUEST'),
    ('MANAGER','RECOVERY_REQUEST'),
    ('RECEPTION','RECOVERY_REQUEST'),
    ('ADMIN','RECOVERY_APPROVE'),
    ('ADMIN','RECOVERY_EXECUTE'),
    ('ADMIN','RECOVERY_KEY_MANAGE'),
    ('ADMIN','FACILITY_VIEW'),
    ('MANAGER','FACILITY_VIEW'),
    ('SECURITY','FACILITY_VIEW'),
    ('FACILITY','FACILITY_VIEW'),
    ('ADMIN','FACILITY_MANAGE'),
    ('MANAGER','FACILITY_MANAGE'),
    ('ADMIN','BOOKING_MANAGE'),
    ('MANAGER','BOOKING_MANAGE'),
    ('SECURITY','BOOKING_MANAGE'),
    ('FACILITY','BOOKING_MANAGE'),
    ('ADMIN','FACILITY_CHECKIN'),
    ('MANAGER','FACILITY_CHECKIN'),
    ('SECURITY','FACILITY_CHECKIN'),
    ('FACILITY','FACILITY_CHECKIN'),
    ('ADMIN','FACILITY_OVERRIDE'),
    ('MANAGER','FACILITY_OVERRIDE'),
    ('ADMIN','WALLET_VIEW'),
    ('FINANCE','WALLET_VIEW'),
    ('ADMIN','WALLET_MANAGE'),
    ('FINANCE','WALLET_MANAGE'),
    ('ADMIN','WALLET_TOPUP'),
    ('FINANCE','WALLET_TOPUP'),
    ('ADMIN','WALLET_PAY'),
    ('FINANCE','WALLET_PAY'),
    ('ADMIN','WALLET_REVERSE'),
    ('FINANCE','WALLET_REVERSE'),
    ('ADMIN','FINANCE_REPORT'),
    ('FINANCE','FINANCE_REPORT'),
    ('ADMIN','PARCEL_VIEW'),
    ('MANAGER','PARCEL_VIEW'),
    ('RECEPTION','PARCEL_VIEW'),
    ('ADMIN','PARCEL_CREATE'),
    ('MANAGER','PARCEL_CREATE'),
    ('RECEPTION','PARCEL_CREATE'),
    ('ADMIN','PARCEL_HANDOVER'),
    ('MANAGER','PARCEL_HANDOVER'),
    ('RECEPTION','PARCEL_HANDOVER'),
    ('ADMIN','PARCEL_UNDO'),
    ('MANAGER','PARCEL_UNDO'),
    ('ADMIN','SERVICE_REQUEST_VIEW'),
    ('MANAGER','SERVICE_REQUEST_VIEW'),
    ('RECEPTION','SERVICE_REQUEST_VIEW'),
    ('FACILITY','SERVICE_REQUEST_VIEW'),
    ('ADMIN','SERVICE_REQUEST_CREATE'),
    ('MANAGER','SERVICE_REQUEST_CREATE'),
    ('RECEPTION','SERVICE_REQUEST_CREATE'),
    ('FACILITY','SERVICE_REQUEST_CREATE'),
    ('ADMIN','SERVICE_REQUEST_UPDATE'),
    ('MANAGER','SERVICE_REQUEST_UPDATE'),
    ('RECEPTION','SERVICE_REQUEST_UPDATE'),
    ('FACILITY','SERVICE_REQUEST_UPDATE'),
    ('ADMIN','SERVICE_REQUEST_ASSIGN'),
    ('MANAGER','SERVICE_REQUEST_ASSIGN'),
    ('ADMIN','DASHBOARD_VIEW'),
    ('MANAGER','DASHBOARD_VIEW'),
    ('RECEPTION','DASHBOARD_VIEW'),
    ('SECURITY','DASHBOARD_VIEW'),
    ('FINANCE','DASHBOARD_VIEW'),
    ('FACILITY','DASHBOARD_VIEW'),
    ('ADMIN','REPORT_VIEW'),
    ('MANAGER','REPORT_VIEW'),
    ('RECEPTION','REPORT_VIEW'),
    ('SECURITY','REPORT_VIEW'),
    ('FINANCE','REPORT_VIEW'),
    ('FACILITY','REPORT_VIEW'),
    ('ADMIN','REPORT_ALL'),
    ('MANAGER','REPORT_ALL')
  );
-- <<< KẾT THÚC phần sinh từ Permission.java

-- =====================================================================
-- 2. NGƯỜI DÙNG DEMO (bcrypt cost 10)
-- =====================================================================
INSERT INTO app_user (username, password_hash, full_name, email, phone, status, failed_login_count, locked_at, last_login_at) VALUES
  ('admin',      '$2a$10$ED8MOW83q52D3ToV2F8A9.gC52Dzm9lU5Ydw2ozDakbtw2OBFWOXG',      'Nguyễn Văn A',   'admin@smartresident.local',      '0901 000 001', 'ACTIVE', 0, NULL, pg_temp.ts(0,  '08:30')),
  ('manager',    '$2a$10$XZbHUet9WPOJgWOdsLYCR.fxXSnrmcqwr1oTcnhZEBJ6w9yhtDhzW',    'Lê Hoàng Long',  'manager@smartresident.local',    '0901 000 002', 'ACTIVE', 0, NULL, pg_temp.ts(0,  '08:12')),
  ('reception',  '$2a$10$jIH7oSiCvCk0poajUIKO8eAR39IxaI1Aqh/v9Pw3NxrHdgYODE.2m',  'Phạm Thị Mai',   'reception@smartresident.local',  '0901 000 003', 'ACTIVE', 0, NULL, pg_temp.ts(-1, '17:40')),
  ('security',   '$2a$10$w/4PzHsOalrU9UonCc8Wa.ZQQ2flepsLatKXZy9dwwpNeH.NsOn1q',   'Đỗ Văn Sơn',     'security@smartresident.local',   '0901 000 004', 'ACTIVE', 0, NULL, pg_temp.ts(-2, '22:05')),
  ('finance',    '$2a$10$NDIg1kPlBooXQw5IS4a2XeKvd7.W1cKOw702W3fa14FqZrfbAShaW',    'Bùi Thu Trang',  'finance@smartresident.local',    '0901 000 005', 'ACTIVE', 0, NULL, pg_temp.ts(-5, '10:15')),
  ('facility',   '$2a$10$cQFa7GqGHVVZEpkE1i.CguHkajAdTU6jJ6urz2VyIMUnkIFKHSgNm',   'Trần Quốc Việt', 'facility@smartresident.local',   '0901 000 006', 'ACTIVE', 0, NULL, pg_temp.ts(-1, '13:20')),
  ('security03', '$2a$10$t0HsmL5cX1cZD19ViUO9uOwnaC44ibGnYEympm2qFblV9Q0F0Loc6', 'Hoàng Minh Đức', 'security03@smartresident.local', '0901 000 007', 'LOCKED', 5, pg_temp.ts(0, '08:21'), pg_temp.ts(-3, '21:50'));

-- 1 role chính / user (security03 -> SECURITY)
INSERT INTO user_role (user_id, role_id, assigned_at, assigned_by)
SELECT u.user_id, r.role_id, now() - interval '30 days', pg_temp.uid('admin')
  FROM app_user u
  JOIN app_role r ON r.role_code = CASE u.username WHEN 'security03' THEN 'SECURITY' ELSE upper(u.username) END;

INSERT INTO user_role_history (user_id, role_id, action, reason, actor_id, event_time)
SELECT ur.user_id, ur.role_id, 'GRANTED', 'Khởi tạo tài khoản demo', pg_temp.uid('admin'), ur.assigned_at
  FROM user_role ur;

-- =====================================================================
-- 3. CẤU HÌNH HỆ THỐNG (UI-15)
-- =====================================================================
INSERT INTO app_setting (setting_key, setting_value, category, description) VALUES
  ('auth.max_failed',               '5',                  'AUTH',    'Số lần đăng nhập sai tối đa trước khi khóa tài khoản'),
  ('auth.lock_minutes',             '15',                 'AUTH',    'Thời gian khóa tự động (phút); Admin có thể mở khóa thủ công'),
  ('auth.idle_lock_minutes',        '15',                 'AUTH',    'Tự khóa màn hình sau N phút không hoạt động (0 = tắt)'),
  ('card.aid',                      'F053524341524401',   'CARD',    'AID applet (hex) - khớp docs/APDU_SPEC.md'),
  ('card.algorithm_profile',        'RSA2048-PSS-SHA256', 'CARD',    'Profile thuật toán xác thực thẻ (RSA-2048 RSASSA-PSS, SHA-256, salt 32 B)'),
  ('card.default_pin',              '123456',             'CARD',    'PIN mặc định CÔNG KHAI khi cấp thẻ; applet chặn đọc dữ liệu/ký giao dịch tới khi cư dân đổi PIN (PIN_MUST_CHANGE)'),
  ('card.kdf_iterations',           '50000',              'CARD',    'Số vòng PBKDF2-HMAC-SHA256 trên thẻ (KEK_PIN/KEK_PUK); tham chiếu, cần hiệu chỉnh trên thẻ thật'),
  ('card.kdf_iterations_min',       '20000',              'CARD',    'Ngưỡng tối thiểu: từ chối cấp thẻ production nếu card.kdf_iterations thấp hơn'),
  ('card.puk_min_len',              '8',                  'CARD',    'Độ dài PUK tối thiểu (chữ số)'),
  ('card.puk_max_len',              '16',                 'CARD',    'Độ dài PUK tối đa (chữ số)'),
  ('card.recovery.store_path',      '',                   'CARD',    'Đường dẫn kho khóa Recovery PKCS12; để trống = ~/.smartresident/recovery.p12 (hoặc -Dsrc.recovery.store)'),
  ('recovery.request_ttl_days',     '7',                  'RECOVERY','Hiệu lực yêu cầu khôi phục thẻ (ngày): quá hạn thì không duyệt/thực hiện được'),
  ('card.apdu_timeout_ms',          '5000',               'CARD',    'Timeout mỗi lệnh APDU (ms)'),
  ('card.challenge_ttl_seconds',    '60',                 'CARD',    'Thời hạn challenge (giây); mỗi challenge chỉ dùng một lần'),
  ('card.pin_min_len',              '6',                  'CARD',    'Độ dài PIN tối thiểu'),
  ('card.pin_max_len',              '8',                  'CARD',    'Độ dài PIN tối đa'),
  ('card.pin_retry_limit',          '3',                  'CARD',    'Số lần nhập PIN sai tối đa (retry counter nằm trên thẻ)'),
  ('card.puk_retry_limit',          '5',                  'CARD',    'Số lần nhập PUK sai tối đa'),
  ('card.authenticated_ttl_seconds','120',                'CARD',    'Hiệu lực kết quả CARD_AUTHENTICATED (giây)'),
  ('booking.requires_pin',          'false',              'BOOKING', 'Yêu cầu xác thực thẻ/PIN khi tạo booking'),
  ('booking.default_status',        'PENDING',            'BOOKING', 'Trạng thái booking khi tạo mới: PENDING hoặc CONFIRMED'),
  ('booking.checkin_early_minutes', '15',                 'BOOKING', 'Cho phép check-in sớm tối đa N phút so với giờ bắt đầu'),
  ('wallet.currency',               'VND',                'WALLET',  'Tiền tệ mặc định của ví'),
  ('wallet.max_topup_amount',       '50000000',           'WALLET',  'Hạn mức nạp tối đa mỗi giao dịch'),
  ('wallet.payment_requires_signature','true',            'WALLET',  'Thanh toán bắt buộc chữ ký số của thẻ'),
  ('parcel.duplicate_tracking_policy','WARN',             'PARCEL',  'Mã vận đơn trùng: WARN (cảnh báo) hoặc REJECT (từ chối)'),
  ('parcel.handover_requires_signature','true',           'PARCEL',  'Bàn giao bưu phẩm yêu cầu chữ ký số'),
  ('report.max_range_days',         '366',                'GENERAL', 'Khoảng thời gian tối đa của một báo cáo (ngày)');

-- =====================================================================
-- 4. TÒA NHÀ, CĂN HỘ, CƯ DÂN
-- =====================================================================
INSERT INTO building (building_code, name, address, status) VALUES
  ('A', 'Tòa A - Sunrise Tower',   '12 Nguyễn Văn Linh, Quận 7, TP. Hồ Chí Minh', 'ACTIVE'),
  ('B', 'Tòa B - Riverside Tower', '12 Nguyễn Văn Linh, Quận 7, TP. Hồ Chí Minh', 'ACTIVE'),
  ('C', 'Tòa C - Skyline Tower',   '12 Nguyễn Văn Linh, Quận 7, TP. Hồ Chí Minh', 'ACTIVE');

INSERT INTO apartment (building_id, apartment_code, floor_no, area_m2, status)
SELECT b.building_id, v.code, v.fl, v.area, v.st
  FROM (VALUES
    ('A','A-1205',12,78.50,'ACTIVE'), ('A','A-0803', 8,65.00,'ACTIVE'), ('A','A-0501', 5,58.00,'ACTIVE'),
    ('A','A-1502',15,85.00,'ACTIVE'), ('A','A-0302', 3,54.00,'ACTIVE'),
    ('B','B-2210',22,92.00,'ACTIVE'), ('B','B-0402', 4,54.00,'ACTIVE'), ('B','B-1008',10,72.00,'ACTIVE'),
    ('B','B-1503',15,68.00,'ACTIVE'), ('B','B-0705', 7,60.00,'ACTIVE'),
    ('C','C-1507',15,70.00,'INACTIVE'), ('C','C-0901', 9,60.50,'ACTIVE'), ('C','C-1201',12,75.00,'ACTIVE'),
    ('C','C-0604', 6,55.50,'ACTIVE'), ('C','C-1802',18,88.00,'ACTIVE'), ('C','C-0203', 2,48.00,'INACTIVE')
  ) AS v(bcode, code, fl, area, st)
  JOIN building b ON b.building_code = v.bcode;

INSERT INTO resident (resident_code, full_name, date_of_birth, id_number, phone, email, status, apartment_id, relation) VALUES
  ('CD-0001', 'Trần Minh Anh',         '1985-03-14', '079085001234', '0912 345 678', 'anh.tm@mail.com',    'ACTIVE',    pg_temp.aid('A-1205'), 'CHU_HO'),
  ('CD-0002', 'Lê Thu Hà',             '1990-07-22', NULL,           '0903 221 556', 'ha.lt@mail.com',     'ACTIVE',    pg_temp.aid('A-0803'), 'CHU_HO'),
  ('CD-0003', 'Phạm Quốc Bảo',         '1982-11-05', '079082005678', '0987 654 321', 'bao.pq@mail.com',    'ACTIVE',    pg_temp.aid('B-2210'), 'CHU_HO'),
  ('CD-0004', 'Võ Thanh Tâm',          '1978-01-30', NULL,           '0933 112 009', 'tam.vt@mail.com',    'ACTIVE',    pg_temp.aid('B-0402'), 'CHU_HO'),
  ('CD-0005', 'Đặng Hoài Nam',         '1975-09-18', NULL,           '0977 888 120', 'nam.dh@mail.com',    'INACTIVE',  pg_temp.aid('C-1507'), 'CHU_HO'),
  ('CD-0006', 'Ngô Bảo Châu',          '1992-05-02', NULL,           '0966 330 441', 'chau.nb@mail.com',   'ACTIVE',    pg_temp.aid('C-0901'), 'CHU_HO'),
  ('CD-0007', 'Nguyễn Thị Lan',        '1987-12-09', '079087009911', '0918 700 701', 'lan.nt@mail.com',    'ACTIVE',    pg_temp.aid('A-1205'), 'THANH_VIEN'),
  ('CD-0008', 'Trần Gia Bảo',          '2014-08-21', NULL,           NULL,           NULL,                 'ACTIVE',    pg_temp.aid('A-1205'), 'THANH_VIEN'),
  ('CD-0009', 'Hoàng Gia Huy',         '1995-02-14', NULL,           '0905 112 233', 'huy.hg@mail.com',    'ACTIVE',    pg_temp.aid('B-2210'), 'THANH_VIEN'),
  ('CD-0010', 'Lý Thanh Mai',          '1989-06-26', NULL,           '0932 445 566', 'mai.lt@mail.com',    'ACTIVE',    pg_temp.aid('A-0501'), 'CHU_HO'),
  ('CD-0011', 'Phan Đức Thịnh',        '1980-04-11', NULL,           '0908 556 677', 'thinh.pd@mail.com',  'ACTIVE',    pg_temp.aid('A-1502'), 'CHU_HO'),
  ('CD-0012', 'Trịnh Bích Ngọc',       '1993-10-03', NULL,           '0944 778 899', 'ngoc.tb@mail.com',   'ACTIVE',    pg_temp.aid('B-1008'), 'CHU_HO'),
  ('CD-0013', 'Bùi Quang Vinh',        '1984-09-27', NULL,           '0913 221 100', 'vinh.bq@mail.com',   'ACTIVE',    pg_temp.aid('B-1503'), 'CHU_HO'),
  ('CD-0014', 'Đỗ Hải Yến',            '1991-03-08', NULL,           '0975 332 211', 'yen.dh@mail.com',    'ACTIVE',    pg_temp.aid('B-0705'), 'CHU_HO'),
  ('CD-0015', 'Vũ Minh Khôi',          '1986-12-24', NULL,           '0902 667 788', 'khoi.vm@mail.com',   'ACTIVE',    pg_temp.aid('C-1201'), 'CHU_HO'),
  ('CD-0016', 'Nguyễn Thị Hồng Nhung', '1994-07-15', NULL,           '0936 889 900', 'nhung.nth@mail.com', 'ACTIVE',    pg_temp.aid('C-0604'), 'CHU_HO'),
  ('CD-0017', 'Cao Văn Thắng',         '1979-02-19', NULL,           '0989 001 122', 'thang.cv@mail.com',  'SUSPENDED', pg_temp.aid('C-1802'), 'CHU_HO'),
  ('CD-0018', 'Lương Thị Thu Hiền',    '1988-05-30', NULL,           '0919 233 455', 'hien.ltt@mail.com',  'ACTIVE',    pg_temp.aid('A-0302'), 'CHU_HO'),
  ('CD-0019', 'Mai Anh Tuấn',          '1988-11-12', NULL,           '0928 344 566', 'tuan.ma@mail.com',   'ACTIVE',    pg_temp.aid('A-0302'), 'THANH_VIEN'),
  ('CD-0020', 'Tạ Thị Phương Thảo',    '1996-01-07', NULL,           '0947 455 677', 'thao.ttp@mail.com',  'ACTIVE',    pg_temp.aid('C-0901'), 'THANH_VIEN'),
  ('CD-0021', 'Dương Quốc Hưng',       '1990-08-16', NULL,           '0961 566 788', 'hung.dq@mail.com',   'ACTIVE',    pg_temp.aid('B-1008'), 'THANH_VIEN'),
  ('CD-0022', 'Kiều Ngọc Diệp',        '1997-04-04', NULL,           '0972 677 899', 'diep.kn@mail.com',   'ACTIVE',    pg_temp.aid('A-0803'), 'THANH_VIEN');

-- Tài khoản cư dân demo (RESIDENT) liên kết cư dân CD-0001 (đang có thẻ SRC-000101): resident01 / Demo@123
-- (không bắt đổi mật khẩu để demo nhanh; tài khoản do hệ thống tạo khi cấp thẻ luôn có must_change_password = true)
INSERT INTO app_user (username, password_hash, full_name, email, phone, status, failed_login_count, resident_id, must_change_password)
SELECT 'resident01', '$2a$10$jIH7oSiCvCk0poajUIKO8eAR39IxaI1Aqh/v9Pw3NxrHdgYODE.2m', r.full_name, r.email, r.phone, 'ACTIVE', 0, r.resident_id, false
  FROM resident r WHERE r.resident_code = 'CD-0001';
INSERT INTO user_role (user_id, role_id, assigned_at, assigned_by)
SELECT pg_temp.uid('resident01'), role_id, now() - interval '30 days', pg_temp.uid('admin') FROM app_role WHERE role_code = 'RESIDENT';
INSERT INTO user_role_history (user_id, role_id, action, reason, actor_id, event_time)
SELECT ur.user_id, ur.role_id, 'GRANTED', 'Khởi tạo tài khoản cư dân demo', pg_temp.uid('admin'), ur.assigned_at
  FROM user_role ur WHERE ur.user_id = pg_temp.uid('resident01');

-- =====================================================================
-- 5. THẺ, KHÓA CÔNG KHAI, LỊCH SỬ VÒNG ĐỜI
-- =====================================================================
INSERT INTO resident_card (card_number, resident_id, status, block_reason, block_note, failure_reason, applet_version,
                           issued_at, activated_at, blocked_at, revoked_at, issued_by, created_at) VALUES
  ('SRC-000064', pg_temp.rid('CD-0004'), 'REVOKED', 'LOST', 'Cư dân báo mất thẻ; đã cấp lại SRC-000103', NULL, 'v1.1',
        pg_temp.ts(-381,'09:30'), pg_temp.ts(-381,'09:50'), NULL, pg_temp.ts(-299,'08:50'), pg_temp.uid('manager'), pg_temp.ts(-381,'09:15')),
  ('SRC-000087', pg_temp.rid('CD-0003'), 'BLOCKED', 'LOST', 'Cư dân báo mất thẻ tại quầy lễ tân', NULL, 'v1.1',
        pg_temp.ts(-338,'10:05'), pg_temp.ts(-338,'10:25'), pg_temp.ts(0, '08:55'), NULL, pg_temp.uid('manager'), pg_temp.ts(-338,'09:50')),
  ('SRC-000101', pg_temp.rid('CD-0001'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-269,'09:15'), pg_temp.ts(-269,'09:40'), NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-269,'09:00')),
  ('SRC-000102', pg_temp.rid('CD-0002'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-266,'14:30'), pg_temp.ts(-266,'14:55'), NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-266,'14:15')),
  ('SRC-000103', pg_temp.rid('CD-0004'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-299,'09:05'), pg_temp.ts(-299,'09:30'), NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-299,'08:55')),
  ('SRC-000104', pg_temp.rid('CD-0007'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-261,'10:40'), pg_temp.ts(-261,'11:00'), NULL, NULL, pg_temp.uid('admin'),   pg_temp.ts(-261,'10:25')),
  ('SRC-000105', pg_temp.rid('CD-0009'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-248,'08:55'), pg_temp.ts(-248,'09:15'), NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-248,'08:40')),
  ('SRC-000106', pg_temp.rid('CD-0010'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-235,'15:10'), pg_temp.ts(-235,'15:30'), NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-235,'14:55')),
  ('SRC-000107', pg_temp.rid('CD-0011'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-215,'11:00'), pg_temp.ts(-215,'11:20'), NULL, NULL, pg_temp.uid('admin'),   pg_temp.ts(-215,'10:45')),
  ('SRC-000108', pg_temp.rid('CD-0013'), 'ACTIVE', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-171,'09:45'), pg_temp.ts(-171,'10:05'), NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-171,'09:30')),
  ('SRC-000150', pg_temp.rid('CD-0006'), 'PENDING', NULL, NULL, NULL, 'v1.2',
        pg_temp.ts(-222,'13:20'), NULL, NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-222,'13:05')),
  ('SRC-000151', pg_temp.rid('CD-0012'), 'PERSONALIZATION_FAILED', NULL, NULL,
        'Sinh cặp khóa trên thẻ thất bại (thẻ không hỗ trợ RSA-2048)', 'v1.2',
        NULL, NULL, NULL, NULL, pg_temp.uid('manager'), pg_temp.ts(-3, '10:20'));

-- Khóa công khai (SPKI DER, RSA-2048) - xem ghi chú đầu file về private key đã hủy
INSERT INTO card_key (card_id, key_label, public_key, fingerprint, status, valid_from, valid_to, revoked_at) VALUES
  (pg_temp.cid('SRC-000064'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100c608b43f5fbcd7506d810c17c1946329587310f77ca158edace560a2d79c762b67d25d669088163c103a79ac4475197625aae96ef21bdd34985ee7c8f16eb8f7807142f52f3356fa5b4ac0cc17138bb8ac98033aa3120ddea861876c99f064354b80fe4a580374390a31b2e3c1d8ca6b827744718ee32f09c563c2a7a649a7c51476abf682b3d912bfafdd5abfbb2a635466e5c9f51a925bab969ec5a13420ee94f44f19c92b9bb0dbec95660a3a2f687090eaaa88b3d576490888b53814646c8354ee09676c318d6aa3f78f33efbc064377e3762744b80b90925679fff0b80989dc193045c0102a6869be934e9e4d5042c92bad816e3ab05c5bde7c6699acbd0203010001','hex'),  'a9a7a82374bf3e3f5cdefa9ed3aa87ff86cf99715f77ba4defee525d7ef6f24d',  'REVOKED',    pg_temp.ts(-381,'09:50'), NULL, pg_temp.ts(-299,'08:50')),
  (pg_temp.cid('SRC-000087'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a028201010088986a83b1569ac3f59ca460b1c9a7ceed142b40df85a3cabd02240fc93a281032542e83a7ff6d064a4373978069d1ec17991431d0b4db8e458e451b863bc3450cd6a0224c31d4c04bba9ee68e78b7f14fd476ab508b816d72bc934a120284b209b8d1989a1d73a581065d4e4220debdd0e2e0e7f85ad25909897605b7d762fd01542b5ad957a42abc783be4a501e5fc3cbbd3b991c97b867cf6b30f23db1fd98157842d777cc608b4c78992afd98512d9bdeb981b7c6f4ea4242311955125e08291532a9f784256d99930a88c6f07e8d5e807842b36d03cd3c0b688010b05933cc0090e101d2296ebb0910254b61ef0cf7bebdf5cbc0c013f01e04d4c94b7f90203010001','hex'),  '0d6037ef6f55bbf0f3b490a9db0eb51f3bfd7d6583a04e465b5a5e5508072867',  'REVOKED',    pg_temp.ts(-338,'10:25'), NULL, pg_temp.ts(-200,'09:00')),
  (pg_temp.cid('SRC-000087'), 'K-02', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100b4e2431939e71695ac9dd49e8ffb1ac08183831bc776ae3ef4732bfd44e7a715bb0712965371d1f12d191053685e87521988eecb194acdf461ddb55988832f02f0d67eaaa225a2efeab4606442a04e2df0c870e918e53abdcff82623670522b1a9d80e45c9521752fa3a1fed9512f4d9d7004689a95ef4e504acd30509268e3f13de9c47dc092474020b4da2a012288ffadd1449a30dc2754aeb4c74784170c9706dcf3f033f398b333f552245e942b9757073ecb49eb7c9979fb6c1efd67fce89fb45432851428c15ab5cbd8abe2a2b4dfc34dcf28f2347079d2f96df6164659f1364a2c6b0d48564e3ced6c980652b93f4060f39dba2727e887c237b99c09d0203010001','hex'),  'bccb448bbc01ac5c2e0f54529b18bfea7bde38dcf08f7bcaff9f55593e55b7ad',  'REVOKED',    pg_temp.ts(-200,'09:00'), NULL, pg_temp.ts(0, '08:55')),
  (pg_temp.cid('SRC-000101'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100a67db932b7c8d0efd3df4afa4920e10e1ef401858af50ac43ef19fd5d55703fb9bd3784331f44b28079a04264216585c57d6e0c5f9b187ae10d71f27bffb28f18ead2d7c03422825ebbd83d5bff9094d3d3e5c890a120b2973e69032efd468f55a4780f555c44de74a3e10fed8ae9af085437ee27ba06b8ed1f87cc3bccd4b6a87381099a7a943433d1412df9acf8529af860f22945945ab28c2212b08ffac571c29d67c957a0b1e27d5bd422da1a7d162b26c539194d0c3892b4ed3a3328681bf6e5da7d24a66db1804b2f08c7032caf93d37455753c6b83b2132e541d6dd8c799223cad6afc371188383463b4f94842d71776b57ac69ed04481d3fa51ac3010203010001','hex'),  '254853e3577a388683f80227239d022dd5b6bc73a5af9a10e3c7e05b03c5030b',  'REVOKED',    pg_temp.ts(-269,'09:40'), NULL, pg_temp.ts(-188,'10:00')),
  (pg_temp.cid('SRC-000101'), 'K-02', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100a57f0d987412d4da3a1ce322f59f238907a05a3d13ce94f6fbb633c1cba976840e1d77e0904586e64d8165c36bfc35ca79112dae2f10dbad4e321ad0326374e4f4e4043c30d6f6406902a4e1897c10a02d19c593a7f8bcc37f513fd7f2467d0187842a829f4d2aaa4099aca8d0051304a4a51a905781afc9bc4ec8a330e56bd68d8f8a1e2cc183aef49018da803bc9047b23426fcd3ae3ccdd6af3843daf5ae2d9c5f69484a40b91b8f10217829be9db7664396761ff709365beea56a3bf37424d1b6b460dd52069aed7a9c37f0574ead3b98719b76658c739bba6b991c946c73100d7b0c344ece29b9bff0fd403818a992d80d1cc3d84b4bc6e64c7679ef2a10203010001','hex'),  '6428ffdecc3441d3aabec87c71b5b41b96a0f850062f21d1d946c41ff367ad9a',  'REVOKED',    pg_temp.ts(-188,'10:00'), NULL, pg_temp.ts(-52,'14:30')),
  (pg_temp.cid('SRC-000101'), 'K-03', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100be6069fc2f5cd86d382211557994dcceb6367a13fdafeefbcc59ee15b053250875f354221ee249b6b3b3f5131ea6e65e71a6ba3e1985e54697d628915000dfbce9487d647c974bd28b852977f5895a1d3bc95aac8e264a060cec2def135bb7b8fbd78973b9a0a4656c02b7f215e2e82c848966b5f65406547d992e9a8aa6892f79a87adaf200190b5b0e72e70210ca0751dcfb81f37eb743c4f27a44b53e93a936461e447f3a0bb57732272505d1c017de71b561c53d8c0e459858c668ea63dac8bd173ca072ad5b6e0a1437bdac1538c89d45635197c30eb7c09571c7895411a7ca05bc1ff6b783340c17539f57a904c6a62a776c45f79a734c3e4de2e73f370203010001','hex'),  '147938234fd9103c75109fe3122691b80bd160ec43b1c93aa4c931c94140622b',  'ACTIVE',     pg_temp.ts(-52,'14:30'), NULL, NULL),
  (pg_temp.cid('SRC-000102'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100c8e09a60203179bd2201a98ff4ee1a4c5696cb399b1be2353e0c8ec5b0bb49eb4280b021796ca06e0fa6eebae1b8e7740029565b37b9c1d4a14621931849a97bc0ced69caf142a3f54408fad941ba479c0ea11280ade7cdef3dd2e99777e71c308589d3733afcc575dfbccce540273f9b804549932fc35a9155485b373a199b4ec07153a756ceb5a0edeea237f0854e7a83c56f5688a2185466da19328c608b4f52f84907e45190634700c646f57785efe32c59d52a851328947e2e6ff420eef97c2e8d8f5977c7ee2dcfa60cf3fe77c41df76c708374aa31f767751870acc7b541b459ca56feff21b08af0b67e0edd866a8a60ac64404b9b322f2eaeb383a1b0203010001','hex'),  '4742588fce56d853d31355793a471339ddb4a65965acf3d2a90f44e4bf9fb99a',  'ACTIVE',     pg_temp.ts(-266,'14:55'), NULL, NULL),
  (pg_temp.cid('SRC-000103'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100dc6034366a858799d684d2a88f663d7f9295361a24de7ff2fa6eed16f3cbd8e813a28a3e1bbb702393e6f8ff899fa7f94dfccc459572ce9350818effce6987a387c9d8de07cdf076d3844395cddd3a83569c3db8c860d7a4fed32213cf968d4d4b057b3b3bfb047820991b4407f8432a6804d6e7eafecd25aa503fbed640a16cbce933d0347b0aa2ea6171d703d969dacc0f58fdc8185f86ef84917722ba35dc5a6d61aae761f56d3f9cbe24ec5b42327cdb40ff06496170509dd792a60521cd5ad04554da3a75ad954d846cb94cda161587efbe2964ad4721acc7c886f983f2200662aa74fba4601fd347cc230fec94d14a160a64b8f027cc99df6c36b24a7f0203010001','hex'),  'cc3baf4b4fc79d56611825944d9bd26115f9d769bef6380726bbd904153e8897',  'ACTIVE',     pg_temp.ts(-299,'09:30'), NULL, NULL),
  (pg_temp.cid('SRC-000104'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100a664211e42c23f843e3c054073d803676a479e9f014288382be51f809151b8550ec43789485da39adf21e4104622220e2ac893b1864eab9fb037f3b1e900f97fdb716a6e7e92022924f280067a919a31f8f27ea3b3f020704ca1e0684ab54409172468af5dbaa5ae37abd4f2faeb09f8bc2d0d6f42af518f890db0a7abf0ba8a0c8603cc828241f203108477c728013a6a72930c99e58e69b3d76d335760f0d5948e377f721529c917c7c408930a9070944577e22f55ebe7de7e1b2e33141567eca524f7ba131575a07ead7bb9a313e95acfd9f4e66611b66d18b1b18f2f122e5f61d9a67fb23143764f502b519808b9c8816970949222464e633981b05ea7010203010001','hex'),  'f60b2005c8475596751a7d98f538715abd943d428c99398b8d12347a453991d9',  'ACTIVE',     pg_temp.ts(-261,'11:00'), NULL, NULL),
  (pg_temp.cid('SRC-000105'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100e0fb90ce4c37feeb28fecbe1ec72e4020ad9f0698516a57aa6f22906b520462db79b6d4368551a504e29b8212c1cc4dac9773f2df34dd883f885b659741913babbe0ee86ace42fb279354e1b5c99cb12dc0fd84b52007ff96025d22c252b962a7d781b509ddfcf57ef8382bdb2ce9230746d8d8def84bf75ec10a74d433b8ee942827ecc702459ad8ad0b19d6a50065d52625ee700584818f1a297a90ced2679a1a07802cad56a6303cc6e594e6c22b159bb8b1f7699496280b15bf06611c272cb1934b1affb00d74570718953695ff0c0dae6ff8b59d2d003dea4f2cb261f65631f8e9ea61ccd15bc1c4b18f79323f9c41a60e1400932a265993700f940ec750203010001','hex'),  'e3c078ac3423142d8dc1acca8867a41acb5879ff62f263f421dcc4580490397a',  'ACTIVE',     pg_temp.ts(-248,'09:15'), NULL, NULL),
  (pg_temp.cid('SRC-000106'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100b60289ea7194a4989b6a14835fc0696f8c08be1e775ebe531aece47bbc2d781ae66c760d9888f2c73caf5268fdf0e28dd944219e11c234f827f9a4722f6522bda015946f9ebf5a808dab5a25feba17e6de34da6725b900df3f70c567110ff672296e664c274034779e3037770fc9298904367f23a14932b6c5e5a7c9bdce14f6c6c11ad98524a542d86eefd90ac9df253a482a1aa626fcd984d7e49742766d57f017366d91ec690eb46862ac8198108d707563b59ab415e40e1fe5c06f28f34171108d8b7556023b6e7218671ed1746a39df73272b35c9d46bb081cef606a2f9fcc222229a27259a95b21a97c5b6a3db64100d10ec88ccb95eae1b1bea5bcea30203010001','hex'), '6b7815106f1135f80ccffabdf9bdd683ef230d6a2e9b0dcd87bc67021cd2b334', 'ACTIVE',     pg_temp.ts(-235,'15:30'), NULL, NULL),
  (pg_temp.cid('SRC-000107'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100cca8e9513e39d45864405d358194c0e9a84414f9469cafe11128d49449360ad422410359f9befaec5191e0a466e06f8829ec5dfeba32d9e3617477e377da48c6e4cebf57bab236e97b84f43491bc5d68a018d6389fb47c0dc9f05b467fce2a6fab9c7f6e45d04cf4c17bc77cd52985ccd5547b52cd25cae2153cf1a2f8c446af14c46b809845d581bc28240a3d55988b922ae9e4c5ec133dafcecdddf71658cdfc28a122ad3441f3fe31ec7ba0e909f19eea649c5027b6eedc28b5fb60c98c4811e63f52eb9915e8b690a6b5f95ed022cc4b64fc5e9f6f44337206af2af95e9191f149f6d0e380165f95e9e480f59851bd4f7980c13c70053438d24c05a1dc550203010001','hex'), '79838fff2703cfa9ee28e073201aeff004df99b5988d6144eaa6317bc1bebd0e', 'ACTIVE',     pg_temp.ts(-215,'11:20'), NULL, NULL),
  (pg_temp.cid('SRC-000108'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100ef5867de6a9e88b4c659be1afcd8848660a6486e450f7d0946696dac9885cd44e0c9f786b7434ddb88d0cb8f38b2424e20c74e4f2397e91c4e788ed5849f0504b960be9e05b843b5ba967966a4fa1d653bf3a93ddc41374364e639ddfa96ca0e8ed52973745fec9272d5d82002eaf1ea14d2fe5182deddc94d57b2a8ea5757a2dabce34f8648771525c41fe051e1723ced1e848462eb76ba2c0994cf9b89f2598ad8c1b358480208db0492cf777de78ce58e624b11bd61bcb7b89e20bc7513afeeffd10bb0c665a058a56f0a1ae01c660fee27f27a23ac326a6103ce4fb6a4cbd1558ed1273c6f66fe51fd265f70837472d8497ae2bbbdd3ab70f1cc3201db3d0203010001','hex'), '2f0f0c3f0459a489dd6843a9c5da04a999f9af4d610700f0434e6f72f90374ce', 'ACTIVE',     pg_temp.ts(-171,'10:05'), NULL, NULL),
  (pg_temp.cid('SRC-000150'), 'K-01', decode('30820122300d06092a864886f70d01010105000382010f003082010a0282010100c38c892ff1e757beb026cc3d070367f8661898e50f481f42aca3d5ce7459b3a7550d3cccef8559db5454926816a7d96cdcda4e41a1753b44cf75087fb6b15fe4ff753d718497ca2360ba8a2efd349c90f20269f5cff49664c6521f16f429bfab1d2652782a3de57545e8cb08cf9384d846b49f744188ba1cdb4863d5c58675e7e09dc51d9cc08a8f4793a3158289719dbad9f4562d0daf105829cc2c8ac6e99d4876a8dcbf136eb8b23fe253cfcdf887689e5b1970b28b556b17bfa4335d155b948f386a2cd42d3cabf5eeadd808b7facefbd0161b7abfc38ed29f44596a5568e1c933f1c7b9a98576cac7b471c8ae84a5134f2dcfbe05781bb609b96e51d76f0203010001','hex'), '0fb9d59b7ca836b4b704808532c071d3345d5f14939e552bf87bd50edc7ed404', 'REGISTERED', pg_temp.ts(-222,'13:20'), NULL, NULL);

-- Lịch sử vòng đời thẻ (bất biến), suy ra từ dữ liệu thẻ ở trên
INSERT INTO card_status_history (card_id, from_status, to_status, reason, actor_id, event_time)
SELECT card_id, NULL, 'PREPARING', 'Tạo hồ sơ thẻ', issued_by, created_at FROM resident_card;
INSERT INTO card_status_history (card_id, from_status, to_status, reason, actor_id, event_time)
SELECT card_id, 'PREPARING', 'PENDING', 'Đăng ký public key', issued_by, issued_at
  FROM resident_card WHERE status IN ('PENDING','ACTIVE','BLOCKED','REVOKED');
INSERT INTO card_status_history (card_id, from_status, to_status, reason, actor_id, event_time)
SELECT card_id, 'PENDING', 'ACTIVE', 'Đổi PIN lần đầu và kích hoạt thẻ', issued_by, activated_at
  FROM resident_card WHERE status IN ('ACTIVE','BLOCKED','REVOKED');
INSERT INTO card_status_history (card_id, from_status, to_status, reason, actor_id, event_time)
SELECT card_id, 'ACTIVE', 'BLOCKED', block_reason, pg_temp.uid('admin'), blocked_at
  FROM resident_card WHERE status = 'BLOCKED';
INSERT INTO card_status_history (card_id, from_status, to_status, reason, actor_id, event_time)
SELECT card_id, 'ACTIVE', 'REVOKED', block_reason, pg_temp.uid('manager'), revoked_at
  FROM resident_card WHERE status = 'REVOKED';
INSERT INTO card_status_history (card_id, from_status, to_status, reason, actor_id, event_time)
SELECT card_id, 'PREPARING', 'PERSONALIZATION_FAILED', failure_reason, issued_by, created_at + interval '12 minutes'
  FROM resident_card WHERE status = 'PERSONALIZATION_FAILED';

-- =====================================================================
-- 6. TIỆN ÍCH, KHUNG GIỜ, BOOKING, SỬ DỤNG
-- =====================================================================
INSERT INTO facility (facility_code, name, type, location, capacity, open_time, close_time, fee, fee_unit, allow_walk_in, description, status) VALUES
  ('TI-01', 'Hồ bơi',          'Thể thao',  'Tầng 3 Tòa A',    40, '06:00', '21:00',      0, 'PER_USE',  FALSE, 'Hồ bơi người lớn và trẻ em, miễn phí cho cư dân.', 'ACTIVE'),
  ('TI-02', 'Phòng gym',       'Thể thao',  'Tầng 2 Tòa A',    25, '05:30', '22:00',      0, 'PER_USE',  TRUE,  'Phòng tập thiết bị, cho phép khách vãng lai (walk-in).', 'ACTIVE'),
  ('TI-03', 'Sân tennis',      'Thể thao',  'Khu ngoài trời',   4, '06:00', '20:00',  80000, 'PER_HOUR', FALSE, 'Sân tennis ngoài trời, tối đa 4 người.', 'ACTIVE'),
  ('TI-04', 'Phòng sinh hoạt', 'Cộng đồng', 'Tầng 1 Tòa B',    60, '08:00', '22:00', 200000, 'PER_HOUR', FALSE, 'Phòng sinh hoạt cộng đồng - đang bảo trì hệ thống điều hòa.', 'MAINTENANCE'),
  ('TI-05', 'BBQ sân thượng',  'Cộng đồng', 'Tầng 25 Tòa C',   20, '16:00', '22:00', 150000, 'PER_USE',  FALSE, 'Khu BBQ sân thượng - tạm ngưng phục vụ.', 'INACTIVE'),
  ('TI-06', 'Sân cầu lông',    'Thể thao',  'Tầng 1 Tòa C',     8, '06:00', '22:00',  60000, 'PER_HOUR', FALSE, 'Sân cầu lông trong nhà.', 'ACTIVE');

-- Khung giờ 1 tiếng, mọi ngày, cho các tiện ích đang ACTIVE
INSERT INTO facility_slot (facility_id, day_of_week, start_time, end_time, capacity, status)
SELECT f.facility_id, NULL, f.open_time + (n * interval '1 hour'), f.open_time + ((n + 1) * interval '1 hour'), NULL, 'ACTIVE'
  FROM facility f
  CROSS JOIN LATERAL generate_series(0, (floor(extract(epoch FROM (f.close_time - f.open_time)) / 3600)::int) - 1) AS n
 WHERE f.status = 'ACTIVE';

INSERT INTO facility_booking (booking_code, resident_id, facility_id, start_at, end_at, people_count, status,
                              cancel_reason, cancelled_at, cancelled_by, note, created_by, created_at) VALUES
  -- quá khứ
  ('BK-0405', pg_temp.rid('CD-0001'), pg_temp.fid('TI-01'), pg_temp.ts(-1,'09:00'), pg_temp.ts(-1,'10:00'), 2, 'COMPLETED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(-3,'10:00')),
  ('BK-0406', pg_temp.rid('CD-0007'), pg_temp.fid('TI-02'), pg_temp.ts(-1,'18:00'), pg_temp.ts(-1,'19:00'), 1, 'COMPLETED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(-2,'09:30')),
  ('BK-0407', pg_temp.rid('CD-0010'), pg_temp.fid('TI-03'), pg_temp.ts(-2,'16:00'), pg_temp.ts(-2,'17:00'), 2, 'NO_SHOW',   NULL, NULL, NULL, 'Cư dân không đến, không báo trước', pg_temp.uid('facility'), pg_temp.ts(-4,'11:00')),
  ('BK-0408', pg_temp.rid('CD-0004'), pg_temp.fid('TI-02'), pg_temp.ts(-3,'07:00'), pg_temp.ts(-3,'08:00'), 1, 'COMPLETED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(-5,'16:00')),
  ('BK-0409', pg_temp.rid('CD-0011'), pg_temp.fid('TI-01'), pg_temp.ts(-7,'18:00'), pg_temp.ts(-7,'19:00'), 3, 'CANCELLED', 'Cư dân đổi lịch', pg_temp.ts(-8,'09:00'), pg_temp.uid('security'), NULL, pg_temp.uid('security'), pg_temp.ts(-9,'15:00')),
  -- hôm nay (khớp Figma UI-08)
  ('BK-0412', pg_temp.rid('CD-0001'), pg_temp.fid('TI-01'), pg_temp.ts(0,'09:00'),  pg_temp.ts(0,'10:00'),  2,  'CONFIRMED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(-1,'14:00')),
  ('BK-0413', pg_temp.rid('CD-0002'), pg_temp.fid('TI-02'), pg_temp.ts(0,'10:00'),  pg_temp.ts(0,'11:00'),  1,  'PENDING',   NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(0,'07:30')),
  ('BK-0414', pg_temp.rid('CD-0003'), pg_temp.fid('TI-03'), pg_temp.ts(0,'15:00'),  pg_temp.ts(0,'16:30'),  4,  'CONFIRMED', NULL, NULL, NULL, 'Đặt trước khi thẻ SRC-000087 bị khóa: check-in sẽ bị từ chối, cần override', pg_temp.uid('security'), pg_temp.ts(-2,'09:00')),
  ('BK-0415', pg_temp.rid('CD-0004'), pg_temp.fid('TI-04'), pg_temp.ts(0,'18:00'),  pg_temp.ts(0,'20:00'),  12, 'CANCELLED', 'Phòng sinh hoạt đang bảo trì', pg_temp.ts(0,'07:50'), pg_temp.uid('manager'), NULL, pg_temp.uid('facility'), pg_temp.ts(-3,'10:30')),
  ('BK-0416', pg_temp.rid('CD-0007'), pg_temp.fid('TI-02'), pg_temp.ts(0,'17:30'),  pg_temp.ts(0,'18:30'),  1,  'CONFIRMED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(-1,'20:10')),
  ('BK-0417', pg_temp.rid('CD-0009'), pg_temp.fid('TI-06'), pg_temp.ts(0,'19:00'),  pg_temp.ts(0,'20:00'),  4,  'PENDING',   NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(0,'08:15')),
  -- sắp tới
  ('BK-0418', pg_temp.rid('CD-0010'), pg_temp.fid('TI-01'), pg_temp.ts(1,'07:00'),  pg_temp.ts(1,'08:00'),  3,  'CONFIRMED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(0,'08:00')),
  ('BK-0419', pg_temp.rid('CD-0011'), pg_temp.fid('TI-03'), pg_temp.ts(1,'06:00'),  pg_temp.ts(1,'07:30'),  2,  'PENDING',   NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(0,'08:20')),
  ('BK-0420', pg_temp.rid('CD-0013'), pg_temp.fid('TI-06'), pg_temp.ts(1,'18:00'),  pg_temp.ts(1,'19:30'),  4,  'CONFIRMED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(0,'08:40')),
  ('BK-0421', pg_temp.rid('CD-0001'), pg_temp.fid('TI-02'), pg_temp.ts(2,'06:00'),  pg_temp.ts(2,'07:00'),  1,  'CONFIRMED', NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(0,'09:00')),
  ('BK-0422', pg_temp.rid('CD-0002'), pg_temp.fid('TI-01'), pg_temp.ts(2,'18:00'),  pg_temp.ts(2,'19:00'),  2,  'PENDING',   NULL, NULL, NULL, NULL, pg_temp.uid('facility'), pg_temp.ts(0,'09:05'));

INSERT INTO facility_usage (booking_id, resident_id, facility_id, card_id, check_in_at, check_out_at,
                            is_override, override_reason, checked_by, checked_out_by) VALUES
  ((SELECT booking_id FROM facility_booking WHERE booking_code='BK-0405'), pg_temp.rid('CD-0001'), pg_temp.fid('TI-01'), pg_temp.cid('SRC-000101'),
        pg_temp.ts(-1,'09:02'), pg_temp.ts(-1,'09:58'), FALSE, NULL, pg_temp.uid('facility'), pg_temp.uid('facility')),
  ((SELECT booking_id FROM facility_booking WHERE booking_code='BK-0406'), pg_temp.rid('CD-0007'), pg_temp.fid('TI-02'), pg_temp.cid('SRC-000104'),
        pg_temp.ts(-1,'18:05'), pg_temp.ts(-1,'18:55'), FALSE, NULL, pg_temp.uid('security'), pg_temp.uid('security')),
  ((SELECT booking_id FROM facility_booking WHERE booking_code='BK-0408'), pg_temp.rid('CD-0004'), pg_temp.fid('TI-02'), pg_temp.cid('SRC-000103'),
        pg_temp.ts(-3,'07:03'), pg_temp.ts(-3,'07:50'), FALSE, NULL, pg_temp.uid('facility'), pg_temp.uid('facility')),
  -- walk-in đang sử dụng (gym cho phép walk-in), chưa check-out
  (NULL, pg_temp.rid('CD-0010'), pg_temp.fid('TI-02'), pg_temp.cid('SRC-000106'),
        now() - interval '25 minutes', NULL, FALSE, NULL, pg_temp.uid('security'), NULL),
  -- override: quên thẻ, xác minh bằng giấy tờ (cần FACILITY_OVERRIDE + lý do)
  (NULL, pg_temp.rid('CD-0013'), pg_temp.fid('TI-03'), NULL,
        pg_temp.ts(-5,'17:00'), pg_temp.ts(-5,'18:00'), TRUE, 'Cư dân quên mang thẻ, đã đối chiếu CCCD với hồ sơ cư dân', pg_temp.uid('manager'), pg_temp.uid('manager'));

-- =====================================================================
-- 7. VÍ + SỔ CÁI (số dư = tổng ledger, tính bằng SQL để khớp tuyệt đối)
-- =====================================================================
INSERT INTO wallet_account (wallet_code, resident_id, currency, balance, status, created_at) VALUES
  ('W-000101', pg_temp.rid('CD-0001'), 'VND', 0, 'ACTIVE', pg_temp.ts(-269,'10:00')),
  ('W-000102', pg_temp.rid('CD-0002'), 'VND', 0, 'ACTIVE', pg_temp.ts(-266,'15:00')),
  ('W-000103', pg_temp.rid('CD-0004'), 'VND', 0, 'ACTIVE', pg_temp.ts(-299,'10:00')),
  ('W-000104', pg_temp.rid('CD-0007'), 'VND', 0, 'ACTIVE', pg_temp.ts(-261,'11:30')),
  ('W-000105', pg_temp.rid('CD-0009'), 'VND', 0, 'ACTIVE', pg_temp.ts(-248,'09:30')),
  ('W-000106', pg_temp.rid('CD-0010'), 'VND', 0, 'ACTIVE', pg_temp.ts(-235,'16:00')),
  ('W-000107', pg_temp.rid('CD-0011'), 'VND', 0, 'ACTIVE', pg_temp.ts(-215,'12:00')),
  ('W-000108', pg_temp.rid('CD-0013'), 'VND', 0, 'ACTIVE', pg_temp.ts(-171,'10:30')),
  ('W-000109', pg_temp.rid('CD-0003'), 'VND', 0, 'ACTIVE', pg_temp.ts(-338,'11:00'));

CREATE TEMP TABLE seed_tx (
    seq      serial,
    tid      uuid DEFAULT gen_random_uuid(),
    sig_id   uuid DEFAULT gen_random_uuid(),
    wcode    text, txcode text, type text, amount numeric(18,2), status text, ts timestamptz,
    card     text, method text, merchant text, note text, reverses text, by_user text
);
INSERT INTO seed_tx (wcode, txcode, type, amount, status, ts, card, method, merchant, note, reverses, by_user) VALUES
  -- W-000101 Trần Minh Anh: số dư cuối 2,350,000
  ('W-000101','TX-20801','TOPUP',   2000000,'APPROVED', pg_temp.ts(-20,'10:00'), NULL,         'Tiền mặt tại quầy', NULL, 'Nạp tiền ban đầu', NULL, 'finance'),
  ('W-000101','TX-20850','PAYMENT',   30000,'APPROVED', pg_temp.ts(-10,'12:30'), 'SRC-000101', NULL, 'Nhà hàng Sảnh A', NULL, NULL, 'finance'),
  ('W-000101','TX-20931','TOPUP',    500000,'APPROVED', pg_temp.ts(0,'08:42'),   NULL,         'Tiền mặt tại quầy', NULL, NULL, NULL, 'finance'),
  ('W-000101','TX-20932','PAYMENT',  120000,'APPROVED', pg_temp.ts(0,'08:55'),   'SRC-000101', NULL, 'Quán cà phê tầng 1', NULL, NULL, 'finance'),
  ('W-000101','TX-20934','PAYMENT',   30000,'APPROVED', pg_temp.ts(0,'09:21'),   'SRC-000101', NULL, 'Căng tin Tòa A', NULL, NULL, 'finance'),
  ('W-000101','TX-20935','REVERSAL',  30000,'REVERSED', pg_temp.ts(0,'09:30'),   NULL,         NULL, 'Căng tin Tòa A', 'Đảo giao dịch TX-20934: thu ngân nhập nhầm dịch vụ', 'TX-20934', 'finance'),
  -- W-000102 Lê Thu Hà
  ('W-000102','TX-20802','TOPUP',   1500000,'APPROVED', pg_temp.ts(-14,'09:30'), NULL,         'Tiền mặt tại quầy', NULL, NULL, NULL, 'finance'),
  ('W-000102','TX-20851','PAYMENT',  250000,'APPROVED', pg_temp.ts(-6,'19:10'),  'SRC-000102', NULL, 'Nhà hàng Sảnh A', NULL, NULL, 'finance'),
  ('W-000102','TX-20880','PAYMENT',   80000,'APPROVED', pg_temp.ts(-1,'08:20'),  'SRC-000102', NULL, 'Quán cà phê tầng 1', NULL, NULL, 'finance'),
  ('W-000102','TX-20936','TOPUP',   1000000,'APPROVED', pg_temp.ts(0,'09:40'),   NULL,         'Chuyển khoản', NULL, NULL, NULL, 'finance'),
  -- W-000103 Võ Thanh Tâm (có giao dịch bị DECLINED / REJECTED, không đổi số dư)
  ('W-000103','TX-20803','TOPUP',    500000,'APPROVED', pg_temp.ts(-30,'14:00'), NULL,         'Tiền mặt tại quầy', NULL, NULL, NULL, 'finance'),
  ('W-000103','TX-20852','PAYMENT',  150000,'APPROVED', pg_temp.ts(-3,'12:15'),  'SRC-000103', NULL, 'Nhà hàng Sảnh A', NULL, NULL, 'finance'),
  ('W-000103','TX-20933','PAYMENT',  860000,'DECLINED', pg_temp.ts(0,'09:10'),   'SRC-000103', NULL, 'Nhà hàng Sảnh A', 'Không đủ số dư (INSUFFICIENT_BALANCE)', NULL, 'finance'),
  ('W-000103','TX-20937','PAYMENT',  200000,'REJECTED', pg_temp.ts(0,'09:50'),   'SRC-000103', NULL, 'Căng tin Tòa A', 'Chữ ký số không hợp lệ (SIGNATURE_INVALID)', NULL, 'finance'),
  -- W-000104 Nguyễn Thị Lan
  ('W-000104','TX-20804','TOPUP',   3000000,'APPROVED', pg_temp.ts(-20,'10:30'), NULL,         'Chuyển khoản', NULL, NULL, NULL, 'finance'),
  ('W-000104','TX-20853','PAYMENT',  450000,'APPROVED', pg_temp.ts(-8,'18:45'),  'SRC-000104', NULL, 'Nhà hàng Sảnh A', NULL, NULL, 'finance'),
  ('W-000104','TX-20881','TOPUP',    500000,'APPROVED', pg_temp.ts(-2,'11:00'),  NULL,         'Tiền mặt tại quầy', NULL, NULL, NULL, 'finance'),
  -- W-000105 Hoàng Gia Huy
  ('W-000105','TX-20805','TOPUP',    800000,'APPROVED', pg_temp.ts(-15,'16:00'), NULL,         'Tiền mặt tại quầy', NULL, NULL, NULL, 'finance'),
  ('W-000105','TX-20854','PAYMENT',  120000,'APPROVED', pg_temp.ts(-4,'20:00'),  'SRC-000105', NULL, 'Quán cà phê tầng 1', NULL, NULL, 'finance'),
  -- W-000106 Lý Thanh Mai
  ('W-000106','TX-20806','TOPUP',    200000,'APPROVED', pg_temp.ts(-5,'09:00'),  NULL,         'Tiền mặt tại quầy', NULL, NULL, NULL, 'finance'),
  -- W-000107 Phan Đức Thịnh
  ('W-000107','TX-20807','TOPUP',   5000000,'APPROVED', pg_temp.ts(-40,'10:00'), NULL,         'Chuyển khoản', NULL, NULL, NULL, 'finance'),
  ('W-000107','TX-20855','PAYMENT', 1250000,'APPROVED', pg_temp.ts(-12,'19:30'), 'SRC-000107', NULL, 'Nhà hàng Sảnh A', NULL, NULL, 'finance'),
  ('W-000107','TX-20882','PAYMENT',   75000,'APPROVED', pg_temp.ts(-1,'07:40'),  'SRC-000107', NULL, 'Quán cà phê tầng 1', NULL, NULL, 'finance'),
  -- W-000109 Phạm Quốc Bảo
  ('W-000109','TX-20808','TOPUP',    600000,'APPROVED', pg_temp.ts(-25,'15:00'), NULL,         'Tiền mặt tại quầy', NULL, NULL, NULL, 'finance');

-- Chữ ký PLACEHOLDER cho các thanh toán có thẻ (không phải chữ ký RSA thật)
INSERT INTO signature_record (signature_id, card_id, key_id, operation, payload, payload_hash, signature,
                              verify_status, reject_reason, verified_at, transaction_id, verified_by, created_at)
SELECT s.sig_id, c.card_id, k.key_id, 'PAYMENT',
       convert_to('SEED-PAYLOAD|' || s.txcode, 'UTF8'),
       sha256(convert_to('SEED-PAYLOAD|' || s.txcode, 'UTF8')),
       sha256(convert_to('SEED-SIGNATURE-PLACEHOLDER|' || s.txcode, 'UTF8')),
       CASE s.status WHEN 'REJECTED' THEN 'REJECTED' ELSE 'VERIFIED' END,
       CASE s.status WHEN 'REJECTED' THEN 'SIGNATURE_INVALID' END,
       s.ts + interval '5 seconds', s.tid, pg_temp.uid(s.by_user), s.ts
  FROM seed_tx s
  JOIN resident_card c ON c.card_number = s.card
  JOIN card_key k ON k.card_id = c.card_id AND k.status = 'ACTIVE'
 WHERE s.type = 'PAYMENT';

-- balance_after = số dư chạy (cộng dồn) theo ledger_delta của từng ví
CREATE TEMP TABLE seed_tx_calc AS
SELECT s.*,
       SUM(CASE WHEN s.status IN ('APPROVED','REVERSED')
                THEN CASE WHEN s.type = 'PAYMENT' THEN -s.amount ELSE s.amount END ELSE 0 END)
         OVER (PARTITION BY s.wcode ORDER BY s.ts, s.seq) AS bal
  FROM seed_tx s;

INSERT INTO wallet_transaction (transaction_id, tx_code, wallet_id, type, amount, direction, status, idempotency_key,
                                balance_after, reference_id, signature_id, card_id, merchant_ref, method, note,
                                reverses_transaction_id, created_by, created_at)
SELECT c.tid, c.txcode, w.wallet_id, c.type, c.amount, 'CREDIT'::text, c.status, 'seed-' || c.txcode,
       c.bal, NULL, NULL, rc.card_id, c.merchant, c.method, c.note, NULL, pg_temp.uid(c.by_user), c.ts
  FROM seed_tx_calc c
  JOIN wallet_account w ON w.wallet_code = c.wcode
  LEFT JOIN resident_card rc ON rc.card_number = c.card
 WHERE c.type = 'TOPUP';

INSERT INTO wallet_transaction (transaction_id, tx_code, wallet_id, type, amount, direction, status, idempotency_key,
                                balance_after, reference_id, signature_id, card_id, merchant_ref, method, note,
                                reverses_transaction_id, created_by, created_at)
SELECT c.tid, c.txcode, w.wallet_id, c.type, c.amount, 'DEBIT'::text, c.status, 'seed-' || c.txcode,
       c.bal, NULL, c.sig_id, rc.card_id, c.merchant, c.method, c.note, NULL, pg_temp.uid(c.by_user), c.ts
  FROM seed_tx_calc c
  JOIN wallet_account w ON w.wallet_code = c.wcode
  LEFT JOIN resident_card rc ON rc.card_number = c.card
 WHERE c.type = 'PAYMENT';

INSERT INTO wallet_transaction (transaction_id, tx_code, wallet_id, type, amount, direction, status, idempotency_key,
                                balance_after, reference_id, signature_id, card_id, merchant_ref, method, note,
                                reverses_transaction_id, created_by, created_at)
SELECT c.tid, c.txcode, w.wallet_id, c.type, c.amount, 'CREDIT'::text, c.status, 'seed-' || c.txcode,
       c.bal, c.reverses, NULL, rc.card_id, c.merchant, c.method, c.note, o.tid, pg_temp.uid(c.by_user), c.ts
  FROM seed_tx_calc c
  JOIN wallet_account w ON w.wallet_code = c.wcode
  LEFT JOIN resident_card rc ON rc.card_number = c.card
  JOIN seed_tx o ON o.txcode = c.reverses
 WHERE c.type = 'REVERSAL';

UPDATE wallet_account w
   SET balance = COALESCE((SELECT SUM(t.ledger_delta) FROM wallet_transaction t WHERE t.wallet_id = w.wallet_id), 0);

DROP TABLE seed_tx_calc;
DROP TABLE seed_tx;

-- =====================================================================
-- 8. BƯU PHẨM
-- =====================================================================
INSERT INTO parcel_authorization (resident_id, authorized_resident_id, authorized_name, authorized_phone,
                                  parcel_id, valid_from, valid_to, status, note, created_by) VALUES
  (pg_temp.rid('CD-0002'), pg_temp.rid('CD-0022'), NULL, NULL, NULL,
        pg_temp.ts(-2,'09:00'), pg_temp.ts(5,'23:59'), 'ACTIVE', 'Ủy quyền nhận bưu phẩm khi vắng nhà', pg_temp.uid('reception')),
  (pg_temp.rid('CD-0001'), NULL, 'Nguyễn Văn Hậu', '0988 123 456', NULL,
        pg_temp.ts(-30,'09:00'), pg_temp.ts(-20,'23:59'), 'EXPIRED', 'Người thân nhận hộ - đã hết hạn', pg_temp.uid('reception'));

INSERT INTO parcel (parcel_code, tracking_code, courier, resident_id, apartment_id, recipient_name, status,
                    received_at, received_by, delivered_at, note) VALUES
  ('BP-0208', 'VN88098877',   'GHN', pg_temp.rid('CD-0011'), pg_temp.aid('A-1502'), 'Phan Đức Thịnh', 'RETURNED',     pg_temp.ts(-9,'10:00'), pg_temp.uid('reception'), NULL, 'Cư dân vắng nhiều ngày, hoàn về đơn vị vận chuyển'),
  ('BP-0209', 'VN88100245',   'GHN', pg_temp.rid('CD-0003'), pg_temp.aid('B-2210'), 'Phạm Quốc Bảo', 'DELIVERED',    pg_temp.ts(-1,'16:20'), pg_temp.uid('reception'), pg_temp.ts(-1,'17:05'), NULL),
  ('BP-0210', 'SPX55090012',  'SPX', pg_temp.rid('CD-0002'), pg_temp.aid('A-0803'), 'Lê Thu Hà',      'DELIVERED',    pg_temp.ts(-1,'10:30'), pg_temp.uid('reception'), pg_temp.ts(-1,'18:10'), 'Người được ủy quyền nhận hộ'),
  ('BP-0211', 'VN88213490',   'GHN', pg_temp.rid('CD-0001'), pg_temp.aid('A-1205'), 'Trần Minh Anh', 'RECEIVED',     pg_temp.ts(0,'08:10'),  pg_temp.uid('reception'), NULL, 'Hàng dễ vỡ'),
  ('BP-0212', 'SPX55120031',  'SPX', pg_temp.rid('CD-0002'), pg_temp.aid('A-0803'), 'Lê Thu Hà',      'RECEIVED',     pg_temp.ts(0,'08:40'),  pg_temp.uid('reception'), NULL, NULL),
  ('BP-0213', 'JT90011234',   'J&T', NULL, NULL,                                    'Không xác định', 'NEEDS_REVIEW', pg_temp.ts(0,'09:05'),  pg_temp.uid('reception'), NULL, 'Nhãn mờ, không đọc được tên người nhận'),
  ('BP-0214', 'GHTK77120045', 'GHTK', pg_temp.rid('CD-0009'), pg_temp.aid('B-2210'), 'Hoàng Gia Huy', 'RECEIVED',     pg_temp.ts(-1,'14:00'), pg_temp.uid('reception'), NULL, NULL),
  ('BP-0215', 'LEX30044521',  'Lazada Express', pg_temp.rid('CD-0013'), pg_temp.aid('B-1503'), 'Bùi Quang Vinh', 'RECEIVED', pg_temp.ts(-2,'11:15'), pg_temp.uid('reception'), NULL, 'Kiện cồng kềnh');

INSERT INTO signature_record (card_id, key_id, operation, payload, payload_hash, signature, verify_status,
                              verified_at, transaction_id, verified_by, created_at)
SELECT pg_temp.cid('SRC-000087'), pg_temp.kid('SRC-000087','K-01'), 'PARCEL_HANDOVER',
       convert_to('SEED-PAYLOAD|BP-0209', 'UTF8'), sha256(convert_to('SEED-PAYLOAD|BP-0209', 'UTF8')),
       sha256(convert_to('SEED-SIGNATURE-PLACEHOLDER|BP-0209', 'UTF8')), 'VERIFIED',
       pg_temp.ts(-1,'17:05'), p.parcel_id, pg_temp.uid('reception'), pg_temp.ts(-1,'17:05')
  FROM parcel p WHERE p.parcel_code = 'BP-0209';

INSERT INTO parcel_handover (parcel_id, receiver_resident_id, authorization_id, card_id, signature_id, result,
                             reject_reason, handed_at, handed_by, note)
VALUES
  ((SELECT parcel_id FROM parcel WHERE parcel_code='BP-0209'), pg_temp.rid('CD-0003'), NULL, pg_temp.cid('SRC-000087'),
        (SELECT signature_id FROM signature_record WHERE operation='PARCEL_HANDOVER' LIMIT 1),
        'SUCCESS', NULL, pg_temp.ts(-1,'17:05'), pg_temp.uid('reception'), 'Bàn giao bằng thẻ + PIN + chữ ký số (thẻ còn ACTIVE thời điểm đó)'),
  ((SELECT parcel_id FROM parcel WHERE parcel_code='BP-0210'), pg_temp.rid('CD-0022'),
        (SELECT authorization_id FROM parcel_authorization WHERE status='ACTIVE' LIMIT 1), NULL, NULL,
        'SUCCESS', NULL, pg_temp.ts(-1,'18:10'), pg_temp.uid('reception'), 'Người được ủy quyền nhận hộ, đã kiểm tra bản ghi ủy quyền'),
  -- một lần bàn giao bị từ chối (được lưu làm attempt)
  ((SELECT parcel_id FROM parcel WHERE parcel_code='BP-0211'), pg_temp.rid('CD-0003'), NULL, pg_temp.cid('SRC-000087'), NULL,
        'REJECTED', 'Thẻ không khớp cư dân nhận bưu phẩm và đã bị khóa', pg_temp.ts(0,'08:50'), pg_temp.uid('reception'), NULL);

-- =====================================================================
-- 9. YÊU CẦU DỊCH VỤ + LỊCH SỬ XỬ LÝ
-- =====================================================================
INSERT INTO service_request (request_code, resident_id, apartment_id, category, title, description, priority, status,
                             assigned_to, assigned_dept, created_by, created_at, resolved_at, closed_at) VALUES
  ('SR-0281', pg_temp.rid('CD-0004'), pg_temp.aid('B-0402'), 'CLEANING', 'Diệt côn trùng', 'Phát hiện kiến và gián ở khu bếp, đề nghị xử lý định kỳ.',
        'LOW', 'CLOSED', pg_temp.uid('facility'), 'Vệ sinh', pg_temp.uid('reception'), pg_temp.ts(-14,'09:00'), pg_temp.ts(-11,'16:00'), pg_temp.ts(-10,'09:00')),
  ('SR-0290', pg_temp.rid('CD-0006'), pg_temp.aid('C-0901'), 'REPAIR', 'Hỏng đèn hành lang', 'Đèn hành lang tầng 9 Tòa C chập chờn rồi tắt hẳn.',
        'NORMAL', 'RESOLVED', pg_temp.uid('facility'), 'Kỹ thuật', pg_temp.uid('reception'), pg_temp.ts(-5,'10:00'), pg_temp.ts(-3,'14:00'), NULL),
  ('SR-0295', pg_temp.rid('CD-0013'), pg_temp.aid('B-1503'), 'SUPPORT', 'Đăng ký chỗ đỗ xe tạm cho khách', 'Khách ở lại 3 ngày, cần chỗ đỗ ô tô.',
        'NORMAL', 'CLOSED', pg_temp.uid('reception'), 'Lễ tân', pg_temp.uid('reception'), pg_temp.ts(-8,'09:10'), pg_temp.ts(-7,'10:00'), pg_temp.ts(-6,'09:00')),
  ('SR-0298', pg_temp.rid('CD-0002'), pg_temp.aid('A-0803'), 'SUPPORT', 'Mất thẻ từ', 'Cư dân báo mất thẻ ra vào, cần khóa và cấp lại.',
        'HIGH', 'IN_PROGRESS', pg_temp.uid('reception'), 'Lễ tân', pg_temp.uid('reception'), pg_temp.ts(-1,'15:00'), NULL, NULL),
  ('SR-0301', pg_temp.rid('CD-0001'), pg_temp.aid('A-1205'), 'REPAIR', 'Rò nước nhà tắm', 'Nước rỉ từ đường ống dưới bồn rửa, thấm ra sàn.',
        'HIGH', 'ASSIGNED', pg_temp.uid('facility'), 'Kỹ thuật', pg_temp.uid('reception'), pg_temp.ts(0,'08:05'), NULL, NULL),
  ('SR-0302', pg_temp.rid('CD-0003'), pg_temp.aid('B-2210'), 'CLEANING', 'Dọn hành lang', 'Hành lang trước căn hộ có rác sau sự kiện cuối tuần.',
        'LOW', 'NEW', NULL, NULL, pg_temp.uid('reception'), pg_temp.ts(0,'09:00'), NULL, NULL),
  ('SR-0303', pg_temp.rid('CD-0011'), pg_temp.aid('A-1502'), 'REPAIR', 'Mất điện khu bếp', 'Aptomat khu bếp nhảy liên tục, mất điện toàn bộ ổ cắm bếp.',
        'URGENT', 'IN_PROGRESS', pg_temp.uid('facility'), 'Kỹ thuật', pg_temp.uid('reception'), pg_temp.ts(0,'07:30'), NULL, NULL);

INSERT INTO service_request_history (request_id, from_status, to_status, note, changed_by, changed_at)
SELECT r.request_id, v.fs, v.ts_, v.note, pg_temp.uid(v.usr), v.evt
  FROM (VALUES
    ('SR-0281', NULL,          'NEW',         'Lễ tân tạo yêu cầu',               'reception', pg_temp.ts(-14,'09:00')),
    ('SR-0281', 'NEW',         'ASSIGNED',    'Phân công bộ phận Vệ sinh',        'manager',   pg_temp.ts(-14,'09:30')),
    ('SR-0281', 'ASSIGNED',    'IN_PROGRESS', 'Đã hẹn lịch phun xịt',             'facility',  pg_temp.ts(-12,'08:30')),
    ('SR-0281', 'IN_PROGRESS', 'RESOLVED',    'Đã phun xịt xong',                 'facility',  pg_temp.ts(-11,'16:00')),
    ('SR-0281', 'RESOLVED',    'CLOSED',      'Cư dân xác nhận hoàn tất',         'reception', pg_temp.ts(-10,'09:00')),
    ('SR-0290', NULL,          'NEW',         'Lễ tân tạo yêu cầu',               'reception', pg_temp.ts(-5,'10:00')),
    ('SR-0290', 'NEW',         'ASSIGNED',    'Phân công Kỹ thuật',               'manager',   pg_temp.ts(-5,'10:30')),
    ('SR-0290', 'ASSIGNED',    'IN_PROGRESS', 'Kỹ thuật đang xử lý',              'facility',  pg_temp.ts(-4,'09:00')),
    ('SR-0290', 'IN_PROGRESS', 'RESOLVED',    'Đã thay bóng đèn',                 'facility',  pg_temp.ts(-3,'14:00')),
    ('SR-0295', NULL,          'NEW',         'Lễ tân tạo yêu cầu',               'reception', pg_temp.ts(-8,'09:10')),
    ('SR-0295', 'NEW',         'ASSIGNED',    'Lễ tân tự xử lý',                  'reception', pg_temp.ts(-8,'09:15')),
    ('SR-0295', 'ASSIGNED',    'RESOLVED',    'Đã cấp chỗ đỗ B1-27',              'reception', pg_temp.ts(-7,'10:00')),
    ('SR-0295', 'RESOLVED',    'CLOSED',      'Khách đã rời đi',                  'reception', pg_temp.ts(-6,'09:00')),
    ('SR-0298', NULL,          'NEW',         'Lễ tân tạo yêu cầu',               'reception', pg_temp.ts(-1,'15:00')),
    ('SR-0298', 'NEW',         'ASSIGNED',    'Phân công Lễ tân xử lý',           'manager',   pg_temp.ts(-1,'15:10')),
    ('SR-0298', 'ASSIGNED',    'IN_PROGRESS', 'Đã khóa thẻ cũ, chờ cư dân làm thủ tục cấp lại', 'reception', pg_temp.ts(-1,'16:00')),
    ('SR-0301', NULL,          'NEW',         'Lễ tân tạo',                       'reception', pg_temp.ts(0,'08:05')),
    ('SR-0301', 'NEW',         'ASSIGNED',    'Phân công Kỹ thuật',               'manager',   pg_temp.ts(0,'08:20')),
    ('SR-0302', NULL,          'NEW',         'Lễ tân tạo',                       'reception', pg_temp.ts(0,'09:00')),
    ('SR-0303', NULL,          'NEW',         'Lễ tân tạo (khẩn cấp)',            'reception', pg_temp.ts(0,'07:30')),
    ('SR-0303', 'NEW',         'ASSIGNED',    'Phân công Kỹ thuật',               'manager',   pg_temp.ts(0,'07:35')),
    ('SR-0303', 'ASSIGNED',    'IN_PROGRESS', 'Kỹ thuật đã đến kiểm tra tủ điện', 'facility',  pg_temp.ts(0,'08:00'))
  ) AS v(code, fs, ts_, note, usr, evt)
  JOIN service_request r ON r.request_code = v.code;

-- =====================================================================
-- 10. CHALLENGE, PHIÊN LÀM VIỆC, AUDIT LOG
-- =====================================================================
INSERT INTO card_challenge (challenge_id, card_id, key_id, nonce_hash, operation, created_at, expires_at, used_at, result, requested_by) VALUES
  ('00000000-0000-4000-8000-0000000c0001', pg_temp.cid('SRC-000101'), pg_temp.kid('SRC-000101','K-03'), sha256(convert_to('seed-nonce-1','UTF8')),
        'CARD_AUTH',     pg_temp.ts(0,'09:12'), pg_temp.ts(0,'09:12') + interval '60 seconds', pg_temp.ts(0,'09:12') + interval '20 seconds', 'CARD_AUTHENTICATED', pg_temp.uid('reception')),
  ('00000000-0000-4000-8000-0000000c0002', pg_temp.cid('SRC-000102'), pg_temp.kid('SRC-000102','K-01'), sha256(convert_to('seed-nonce-2','UTF8')),
        'CARD_PRESENCE', pg_temp.ts(0,'08:00'), pg_temp.ts(0,'08:00') + interval '60 seconds', pg_temp.ts(0,'08:00') + interval '8 seconds',  'CARD_PRESENCE_CHECK', pg_temp.uid('security')),
  ('00000000-0000-4000-8000-0000000c0003', pg_temp.cid('SRC-000087'), pg_temp.kid('SRC-000087','K-02'), sha256(convert_to('seed-nonce-3','UTF8')),
        'CARD_AUTH',     pg_temp.ts(0,'09:40'), pg_temp.ts(0,'09:40') + interval '60 seconds', pg_temp.ts(0,'09:40') + interval '15 seconds', 'CARD_BLOCKED', pg_temp.uid('security')),
  ('00000000-0000-4000-8000-0000000c0004', pg_temp.cid('SRC-000104'), pg_temp.kid('SRC-000104','K-01'), sha256(convert_to('seed-nonce-4','UTF8')),
        'FACILITY_CHECKIN', pg_temp.ts(-1,'18:00'), pg_temp.ts(-1,'18:00') + interval '60 seconds', NULL, 'EXPIRED', pg_temp.uid('security'));

INSERT INTO signature_record (card_id, key_id, challenge_id, operation, payload, payload_hash, signature, verify_status,
                              reject_reason, verified_at, verified_by, created_at) VALUES
  (pg_temp.cid('SRC-000101'), pg_temp.kid('SRC-000101','K-03'), '00000000-0000-4000-8000-0000000c0001', 'CARD_AUTH',
        convert_to('SEED-PAYLOAD|CH-1','UTF8'), sha256(convert_to('SEED-PAYLOAD|CH-1','UTF8')), sha256(convert_to('SEED-SIGNATURE-PLACEHOLDER|CH-1','UTF8')),
        'VERIFIED', NULL, pg_temp.ts(0,'09:12') + interval '20 seconds', pg_temp.uid('reception'), pg_temp.ts(0,'09:12') + interval '20 seconds'),
  (pg_temp.cid('SRC-000087'), pg_temp.kid('SRC-000087','K-02'), '00000000-0000-4000-8000-0000000c0003', 'CARD_AUTH',
        convert_to('SEED-PAYLOAD|CH-3','UTF8'), sha256(convert_to('SEED-PAYLOAD|CH-3','UTF8')), sha256(convert_to('SEED-SIGNATURE-PLACEHOLDER|CH-3','UTF8')),
        'REJECTED', 'CARD_BLOCKED', pg_temp.ts(0,'09:40') + interval '15 seconds', pg_temp.uid('security'), pg_temp.ts(0,'09:40') + interval '15 seconds');

INSERT INTO user_session (user_id, login_at, logout_at, workstation) VALUES
  (pg_temp.uid('admin'),     pg_temp.ts(0,'08:30'),  NULL,                    'QL-01'),
  (pg_temp.uid('manager'),   pg_temp.ts(0,'08:12'),  NULL,                    'QL-02'),
  (pg_temp.uid('reception'), pg_temp.ts(-1,'17:40'), pg_temp.ts(-1,'18:30'),  'LT-01'),
  (pg_temp.uid('security'),  pg_temp.ts(-2,'22:05'), pg_temp.ts(-1,'06:00'),  'AN-01'),
  (pg_temp.uid('finance'),   pg_temp.ts(-5,'10:15'), pg_temp.ts(-5,'17:30'),  'TC-01'),
  (pg_temp.uid('facility'),  pg_temp.ts(-1,'13:20'), pg_temp.ts(-1,'19:10'),  'TI-01');

INSERT INTO audit_log (actor_id, actor_username, action, entity_type, entity_id, outcome, event_time, correlation_id, workstation, details)
SELECT pg_temp.uid(v.actor), v.actor, v.action, v.etype, v.eid, v.outcome, v.evt, v.corr, v.ws, v.details::jsonb
  FROM (VALUES
    ('manager',    'CARD_ISSUE',         'CARD',    'SRC-000101', 'SUCCESS', pg_temp.ts(-269,'09:40')::timestamptz, 'c-0a11c3d2', 'QL-02', '{"resident":"CD-0001","key":"K-01","applet":"v1.2"}'),
    ('manager',    'LOGIN_SUCCESS',      'USER',    'manager',    'SUCCESS', pg_temp.ts(0,'08:12'),  'c-3b52e8a1', 'QL-02', NULL),
    ('security03', 'LOGIN_FAILED',       'USER',    'security03', 'FAILURE', pg_temp.ts(0,'08:21'),  'c-91d04f77', 'AN-02', '{"failed_login_count":5,"locked":true}'),
    ('admin',      'LOGIN_SUCCESS',      'USER',    'admin',      'SUCCESS', pg_temp.ts(0,'08:30'),  'c-12ab9c30', 'QL-01', NULL),
    ('finance',    'WALLET_TOPUP',       'WALLET',  'W-000101',   'SUCCESS', pg_temp.ts(0,'08:42'),  'c-4d7e0b55', 'TC-01', '{"tx":"TX-20931","amount":500000,"currency":"VND"}'),
    ('manager',    'BOOKING_CANCEL',     'BOOKING', 'BK-0415',    'SUCCESS', pg_temp.ts(0,'07:50'),  'c-77f2a6c9', 'QL-02', '{"reason":"Phòng sinh hoạt đang bảo trì"}'),
    ('manager',    'SERVICE_REQUEST_ASSIGN','SERVICE_REQUEST','SR-0301','SUCCESS', pg_temp.ts(0,'08:20'), 'c-2e6b1d84', 'QL-02', '{"before":"NEW","after":"ASSIGNED","dept":"Kỹ thuật"}'),
    ('reception',  'PARCEL_HANDOVER',    'PARCEL',  'BP-0211',    'DENIED',  pg_temp.ts(0,'08:50'),  'c-b8830e12', 'LT-01', '{"reason":"CARD_BLOCKED","card":"SRC-000087"}'),
    ('admin',      'CARD_BLOCK',         'CARD',    'SRC-000087', 'SUCCESS', pg_temp.ts(0,'08:55'),  'c-5e91a07f', 'QL-01', '{"before":"ACTIVE","after":"BLOCKED","reason":"LOST"}'),
    ('finance',    'PAYMENT_DEBIT',      'WALLET',  'W-000101',   'SUCCESS', pg_temp.ts(0,'08:55'),  'c-6c05f9e7', 'TC-01', '{"tx":"TX-20932","amount":120000,"currency":"VND"}'),
    ('finance',    'PAYMENT_DEBIT',      'WALLET',  'W-000103',   'FAILURE', pg_temp.ts(0,'09:10'),  'c-0f3a77b6', 'TC-01', '{"tx":"TX-20933","amount":860000,"status":"DECLINED","reason":"INSUFFICIENT_BALANCE"}'),
    ('reception',  'CARD_AUTH',          'CARD',    'SRC-000101', 'SUCCESS', pg_temp.ts(0,'09:12'),  'c-7a3f1b02', 'LT-01', '{"operation":"CARD_AUTH","result":"CARD_AUTHENTICATED"}'),
    ('finance',    'PAYMENT_DEBIT',      'WALLET',  'W-000101',   'SUCCESS', pg_temp.ts(0,'09:21'),  'c-8d1e4a90', 'TC-01', '{"tx":"TX-20934","amount":30000,"currency":"VND"}'),
    ('finance',    'WALLET_REVERSAL',    'WALLET',  'W-000101',   'SUCCESS', pg_temp.ts(0,'09:30'),  'c-a2c91f35', 'TC-01', '{"tx":"TX-20935","reverses":"TX-20934","amount":30000}'),
    ('security',   'CARD_AUTH',          'CARD',    'SRC-000087', 'DENIED',  pg_temp.ts(0,'09:40'),  'c-d46b2e18', 'AN-01', '{"result":"CARD_BLOCKED"}'),
    ('finance',    'PAYMENT_DEBIT',      'WALLET',  'W-000103',   'FAILURE', pg_temp.ts(0,'09:50'),  'c-e90c3d27', 'TC-01', '{"tx":"TX-20937","status":"REJECTED","reason":"SIGNATURE_INVALID"}'),
    ('reception',  'WALLET_TOPUP',       'WALLET',  'W-000102',   'DENIED',  pg_temp.ts(-1,'17:50'), 'c-f5a1b0c3', 'LT-01', '{"permission":"WALLET_TOPUP","reason":"ACCESS_DENIED"}'),
    ('reception',  'PARCEL_HANDOVER',    'PARCEL',  'BP-0209',    'SUCCESS', pg_temp.ts(-1,'17:05'), 'c-19c7d8e4', 'LT-01', '{"receiver":"CD-0003","card":"SRC-000087"}')
  ) AS v(actor, action, etype, eid, outcome, evt, corr, ws, details);

-- =====================================================================
-- 11. ĐỒNG BỘ SEQUENCE MÃ HIỂN THỊ (để mã mới tiếp nối dữ liệu seed)
-- =====================================================================
SELECT setval('resident_code_seq', (SELECT max(substring(resident_code FROM '[0-9]+$')::bigint) FROM resident));
SELECT setval('card_number_seq',   (SELECT max(substring(card_number   FROM '[0-9]+$')::bigint) FROM resident_card));
SELECT setval('wallet_code_seq',   (SELECT max(substring(wallet_code   FROM '[0-9]+$')::bigint) FROM wallet_account));
SELECT setval('tx_code_seq',       (SELECT max(substring(tx_code       FROM '[0-9]+$')::bigint) FROM wallet_transaction));
SELECT setval('booking_code_seq',  (SELECT max(substring(booking_code  FROM '[0-9]+$')::bigint) FROM facility_booking));
SELECT setval('parcel_code_seq',   (SELECT max(substring(parcel_code   FROM '[0-9]+$')::bigint) FROM parcel));
SELECT setval('request_code_seq',  (SELECT max(substring(request_code  FROM '[0-9]+$')::bigint) FROM service_request));

-- Dọn hàm trợ giúp tạm (an toàn nếu phiên được dùng lại)
DROP FUNCTION pg_temp.ts(int, time);
DROP FUNCTION pg_temp.uid(text);
DROP FUNCTION pg_temp.rid(text);
DROP FUNCTION pg_temp.aid(text);
DROP FUNCTION pg_temp.cid(text);
DROP FUNCTION pg_temp.fid(text);
DROP FUNCTION pg_temp.kid(text, text);
