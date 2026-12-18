-- =====================================================================
-- Smart Resident Card - PostgreSQL schema (>= 14; kiểm thử trên 16.4 nhúng)
-- Đặc tả SRC-SRS-001 mục 9 (mô hình dữ liệu) + docs/ARCHITECTURE.md.
--
-- * Idempotent-friendly: chạy lại nhiều lần trên cùng DB không lỗi
--   (CREATE ... IF NOT EXISTS / CREATE OR REPLACE / DROP TRIGGER IF EXISTS).
--   Lưu ý: IF NOT EXISTS không ALTER bảng đã có; khi đổi cấu trúc hãy
--   dùng reset.sql (DROP SCHEMA ... CASCADE) rồi chạy lại schema.sql + seed.sql.
-- * Không cần extension: gen_random_uuid() có sẵn từ PostgreSQL 13.
-- * File dùng thân hàm $$ ... $$ - Migrator/JDBC phải gửi nguyên file
--   (hoặc tách câu lệnh có hiểu dollar-quoting), không tách bằng ';' đơn giản.
-- * UUID PK (DEFAULT gen_random_uuid()); mã hiển thị (CD-0001, SRC-000101,
--   BK-0412, TX-20931, W-000101, BP-0211, SR-0301, TI-01) có UNIQUE riêng.
-- * Tiền = NUMERIC(18,2); thời gian = timestamptz; FK ON DELETE RESTRICT.
-- * Không lưu PIN/PUK/private key/password rõ/nonce rõ.
-- * v2 (Smart Resident Card): role RESIDENT, app_user.resident_id/must_change_password,
--   resident_card.pin_changed_at, bảng recovery_key / card_key_escrow / card_data_backup /
--   recovery_request (mục 3c). Các cột mới có thêm ALTER ... ADD COLUMN IF NOT EXISTS để
--   nâng cấp DB cũ; backend chỉ lưu BẢN MÃ và public key (docs/KEY_MANAGEMENT.md mục 4).
-- =====================================================================

-- ---------------------------------------------------------------------
-- 0. Hàm tiện ích + SEQUENCE sinh mã hiển thị
-- ---------------------------------------------------------------------

-- prefix || số có đệm 0 tới width (không cắt khi số dài hơn width)
CREATE OR REPLACE FUNCTION src_code(prefix text, n bigint, width int)
RETURNS text LANGUAGE sql IMMUTABLE AS $$
    SELECT prefix || CASE WHEN length(n::text) >= width THEN n::text
                          ELSE lpad(n::text, width, '0') END
$$;

CREATE SEQUENCE IF NOT EXISTS resident_code_seq   START 1;
CREATE SEQUENCE IF NOT EXISTS card_number_seq     START 1;
CREATE SEQUENCE IF NOT EXISTS wallet_code_seq     START 1;
CREATE SEQUENCE IF NOT EXISTS tx_code_seq         START 1;
CREATE SEQUENCE IF NOT EXISTS booking_code_seq    START 1;
CREATE SEQUENCE IF NOT EXISTS parcel_code_seq     START 1;
CREATE SEQUENCE IF NOT EXISTS request_code_seq    START 1;
CREATE SEQUENCE IF NOT EXISTS recovery_code_seq   START 1;

CREATE OR REPLACE FUNCTION next_resident_code() RETURNS text LANGUAGE sql AS
$$ SELECT src_code('CD-',  nextval('resident_code_seq'),  4) $$;
CREATE OR REPLACE FUNCTION next_card_number()   RETURNS text LANGUAGE sql AS
$$ SELECT src_code('SRC-', nextval('card_number_seq'),    6) $$;
CREATE OR REPLACE FUNCTION next_wallet_code()   RETURNS text LANGUAGE sql AS
$$ SELECT src_code('W-',   nextval('wallet_code_seq'),    6) $$;
CREATE OR REPLACE FUNCTION next_tx_code()       RETURNS text LANGUAGE sql AS
$$ SELECT src_code('TX-',  nextval('tx_code_seq'),        5) $$;
CREATE OR REPLACE FUNCTION next_booking_code()  RETURNS text LANGUAGE sql AS
$$ SELECT src_code('BK-',  nextval('booking_code_seq'),   4) $$;
CREATE OR REPLACE FUNCTION next_parcel_code()   RETURNS text LANGUAGE sql AS
$$ SELECT src_code('BP-',  nextval('parcel_code_seq'),    4) $$;
CREATE OR REPLACE FUNCTION next_request_code()  RETURNS text LANGUAGE sql AS
$$ SELECT src_code('SR-',  nextval('request_code_seq'),   4) $$;
CREATE OR REPLACE FUNCTION next_recovery_code() RETURNS text LANGUAGE sql AS
$$ SELECT src_code('RR-',  nextval('recovery_code_seq'),  4) $$;

-- Tự cập nhật updated_at
CREATE OR REPLACE FUNCTION src_set_updated_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

-- Chặn UPDATE/DELETE (bảng bất biến: ledger, audit, lịch sử)
CREATE OR REPLACE FUNCTION src_block_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Bảng % là bất biến: không cho phép % (chỉ INSERT; sửa sai bằng bản ghi mới, ví dùng REVERSAL)',
        TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$;

-- Gán nhãn khóa K-01, K-02... theo thứ tự trên từng thẻ nếu INSERT không truyền key_label
CREATE OR REPLACE FUNCTION src_card_key_label() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.key_label IS NULL THEN
        NEW.key_label := src_code('K-',
            (SELECT COALESCE(MAX(NULLIF(regexp_replace(key_label, '\D', '', 'g'), '')::int), 0) + 1
               FROM card_key WHERE card_id = NEW.card_id), 2);
    END IF;
    RETURN NEW;
END;
$$;

-- ---------------------------------------------------------------------
-- 1. SECURITY: app_user, app_role, permission, user_role, role_permission
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS app_user (
    user_id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    username           VARCHAR(50)  NOT NULL,
    password_hash      VARCHAR(100) NOT NULL,            -- bcrypt ($2a$10$...), KHÔNG plaintext
    full_name          VARCHAR(150) NOT NULL,
    email              VARCHAR(150),
    phone              VARCHAR(20),
    status             VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    failed_login_count INTEGER      NOT NULL DEFAULT 0,
    locked_at          TIMESTAMPTZ,
    last_login_at      TIMESTAMPTZ,
    resident_id        UUID,                              -- tài khoản RESIDENT liên kết hồ sơ cư dân (FK thêm sau bảng resident)
    must_change_password BOOLEAN    NOT NULL DEFAULT false,-- true: đang dùng mật khẩu tạm, bắt buộc đổi ở lần đăng nhập đầu
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_app_user_username UNIQUE (username),
    CONSTRAINT ck_app_user_status   CHECK (status IN ('ACTIVE','DISABLED','LOCKED')),
    CONSTRAINT ck_app_user_failed   CHECK (failed_login_count >= 0),
    CONSTRAINT ck_app_user_username CHECK (length(btrim(username)) > 0)
);
CREATE INDEX IF NOT EXISTS ix_app_user_status ON app_user (status);

CREATE TABLE IF NOT EXISTS app_role (
    role_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    role_code   VARCHAR(20)  NOT NULL,                   -- khớp enum Role.java
    role_name   VARCHAR(100) NOT NULL,
    description TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_app_role_code UNIQUE (role_code),
    CONSTRAINT ck_app_role_code CHECK (role_code IN
        ('ADMIN','MANAGER','RECEPTION','SECURITY','FINANCE','FACILITY','RESIDENT'))
);

CREATE TABLE IF NOT EXISTS permission (
    permission_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    permission_code VARCHAR(50)  NOT NULL,               -- khớp enum Permission.java
    description     VARCHAR(255),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_permission_code UNIQUE (permission_code)
);

-- Quan hệ n-n theo đặc tả (UI hiện chỉ gán 1 role chính cho mỗi user)
CREATE TABLE IF NOT EXISTS user_role (
    user_id     UUID        NOT NULL REFERENCES app_user (user_id) ON DELETE RESTRICT,
    role_id     UUID        NOT NULL REFERENCES app_role (role_id) ON DELETE RESTRICT,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    assigned_by UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
    PRIMARY KEY (user_id, role_id)
);
CREATE INDEX IF NOT EXISTS ix_user_role_role ON user_role (role_id);

CREATE TABLE IF NOT EXISTS role_permission (
    role_id       UUID        NOT NULL REFERENCES app_role   (role_id)       ON DELETE RESTRICT,
    permission_id UUID        NOT NULL REFERENCES permission (permission_id) ON DELETE RESTRICT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (role_id, permission_id)
);
CREATE INDEX IF NOT EXISTS ix_role_permission_perm ON role_permission (permission_id);

-- Lịch sử gán/thu hồi role (tab "Lịch sử thay đổi" UI-12); bất biến
CREATE TABLE IF NOT EXISTS user_role_history (
    history_id  BIGSERIAL   PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES app_user (user_id) ON DELETE RESTRICT,
    role_id     UUID        NOT NULL REFERENCES app_role (role_id) ON DELETE RESTRICT,
    action      VARCHAR(10) NOT NULL,
    reason      TEXT,
    actor_id    UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
    event_time  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_user_role_history_action CHECK (action IN ('GRANTED','REVOKED'))
);
CREATE INDEX IF NOT EXISTS ix_user_role_history_user ON user_role_history (user_id, event_time DESC);

-- Lịch sử chỉnh sửa / khôi phục mặc định ma trận phân quyền (bất biến)
CREATE TABLE IF NOT EXISTS role_permission_history (
    history_id    BIGSERIAL   PRIMARY KEY,
    role_id       UUID        NOT NULL REFERENCES app_role   (role_id)       ON DELETE RESTRICT,
    permission_id UUID        NOT NULL REFERENCES permission (permission_id) ON DELETE RESTRICT,
    action        VARCHAR(15) NOT NULL,
    reason        TEXT,
    actor_id      UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
    event_time    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_role_permission_history_action CHECK (action IN ('GRANTED','REVOKED','RESET_GRANTED','RESET_REVOKED'))
);
CREATE INDEX IF NOT EXISTS ix_role_permission_history_time ON role_permission_history (event_time DESC);

-- FR-01 / 3.3: phiên làm việc (đăng nhập, đăng xuất, máy trạm)
CREATE TABLE IF NOT EXISTS user_session (
    session_id  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID         NOT NULL REFERENCES app_user (user_id) ON DELETE RESTRICT,
    login_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    logout_at   TIMESTAMPTZ,
    workstation VARCHAR(100),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_user_session_time CHECK (logout_at IS NULL OR logout_at >= login_at)
);
CREATE INDEX IF NOT EXISTS ix_user_session_user ON user_session (user_id, login_at DESC);

-- UI-15: cấu hình hệ thống (key/value)
CREATE TABLE IF NOT EXISTS app_setting (
    setting_key   VARCHAR(100) PRIMARY KEY,
    setting_value TEXT         NOT NULL,
    category      VARCHAR(30)  NOT NULL DEFAULT 'GENERAL',  -- AUTH | CARD | BOOKING | WALLET | PARCEL | GENERAL
    description   VARCHAR(255),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by    UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT
);

-- ---------------------------------------------------------------------
-- 2. RESIDENT: building, apartment, resident
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS building (
    building_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    building_code VARCHAR(20)  NOT NULL,
    name          VARCHAR(150) NOT NULL,
    address       VARCHAR(255),
    status        VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_building_code   UNIQUE (building_code),
    CONSTRAINT ck_building_status CHECK (status IN ('ACTIVE','INACTIVE'))
);

CREATE TABLE IF NOT EXISTS apartment (
    apartment_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    building_id    UUID          NOT NULL REFERENCES building (building_id) ON DELETE RESTRICT,
    apartment_code VARCHAR(20)   NOT NULL,                -- vd 'A-1205'
    floor_no       INTEGER       NOT NULL,
    area_m2        NUMERIC(8,2),
    status         VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE',
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_apartment_code   UNIQUE (building_id, apartment_code),
    CONSTRAINT ck_apartment_status CHECK (status IN ('ACTIVE','INACTIVE')),
    CONSTRAINT ck_apartment_area   CHECK (area_m2 IS NULL OR area_m2 > 0),
    CONSTRAINT ck_apartment_floor  CHECK (floor_no >= -5 AND floor_no <= 200)
);
CREATE INDEX IF NOT EXISTS ix_apartment_building_floor ON apartment (building_id, floor_no);
CREATE INDEX IF NOT EXISTS ix_apartment_status ON apartment (status);

CREATE TABLE IF NOT EXISTS resident (
    resident_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    resident_code VARCHAR(20)  NOT NULL DEFAULT next_resident_code(),   -- CD-0001
    full_name     VARCHAR(150) NOT NULL,
    date_of_birth DATE,
    id_number     VARCHAR(30),                            -- giấy tờ định danh (tùy chính sách bảo vệ dữ liệu)
    phone         VARCHAR(20),
    email         VARCHAR(150),
    status        VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    apartment_id  UUID         REFERENCES apartment (apartment_id) ON DELETE RESTRICT,
    relation      VARCHAR(30),                            -- gợi ý: CHU_HO, THANH_VIEN, NGUOI_THUE, KHAC
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_resident_code   UNIQUE (resident_code),
    CONSTRAINT ck_resident_status CHECK (status IN ('ACTIVE','INACTIVE','SUSPENDED')),
    CONSTRAINT ck_resident_name   CHECK (length(btrim(full_name)) > 0)
);
CREATE INDEX IF NOT EXISTS ix_resident_phone      ON resident (phone);
CREATE INDEX IF NOT EXISTS ix_resident_full_name  ON resident (full_name);
CREATE INDEX IF NOT EXISTS ix_resident_name_lower ON resident (lower(full_name));
CREATE INDEX IF NOT EXISTS ix_resident_apartment  ON resident (apartment_id);
CREATE INDEX IF NOT EXISTS ix_resident_status     ON resident (status);
CREATE UNIQUE INDEX IF NOT EXISTS uq_resident_id_number ON resident (id_number) WHERE id_number IS NOT NULL;

-- Liên kết tài khoản RESIDENT <-> cư dân (app_user tạo trước resident nên FK/UNIQUE thêm ở đây).
-- Các lệnh ALTER ... IF NOT EXISTS giúp nâng cấp DB cũ (tạo trước v2) mà không cần reset.
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS resident_id UUID;
ALTER TABLE app_user ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT false;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_app_user_resident') THEN
        ALTER TABLE app_user ADD CONSTRAINT fk_app_user_resident
            FOREIGN KEY (resident_id) REFERENCES resident (resident_id) ON DELETE RESTRICT;
    END IF;
    -- DB cũ: mở rộng CHECK vai trò để có RESIDENT
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_app_role_code'
                  AND pg_get_constraintdef(oid) NOT LIKE '%RESIDENT%') THEN
        ALTER TABLE app_role DROP CONSTRAINT ck_app_role_code;
        ALTER TABLE app_role ADD CONSTRAINT ck_app_role_code CHECK (role_code IN
            ('ADMIN','MANAGER','RECEPTION','SECURITY','FINANCE','FACILITY','RESIDENT'));
    END IF;
END
$$;
-- Mỗi cư dân tối đa một tài khoản RESIDENT
CREATE UNIQUE INDEX IF NOT EXISTS uq_app_user_resident ON app_user (resident_id) WHERE resident_id IS NOT NULL;

-- ---------------------------------------------------------------------
-- 3. CARD: resident_card, card_key, card_challenge, signature_record, card_status_history
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS resident_card (
    card_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),     -- = card_id ghi trên chip (APDU)
    card_number    VARCHAR(20)  NOT NULL DEFAULT next_card_number(),-- SRC-000101
    resident_id    UUID         NOT NULL REFERENCES resident (resident_id) ON DELETE RESTRICT,
    status         VARCHAR(25)  NOT NULL DEFAULT 'PREPARING',
    block_reason   VARCHAR(10),
    block_note     TEXT,
    failure_reason TEXT,                                           -- khi PERSONALIZATION_FAILED
    applet_version VARCHAR(10),                                    -- vd 'v1.2'
    issued_at      TIMESTAMPTZ,
    activated_at   TIMESTAMPTZ,
    blocked_at     TIMESTAMPTZ,
    revoked_at     TIMESTAMPTZ,
    expires_at     TIMESTAMPTZ,
    issued_by      UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    pin_changed_at TIMESTAMPTZ,                                    -- NULL = cư dân chưa đổi PIN mặc định (PIN_MUST_CHANGE)
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_resident_card_number UNIQUE (card_number),
    CONSTRAINT ck_resident_card_status CHECK (status IN
        ('PREPARING','PENDING','ACTIVE','BLOCKED','REVOKED','PERSONALIZATION_FAILED')),
    CONSTRAINT ck_resident_card_reason CHECK (block_reason IS NULL OR block_reason IN
        ('LOST','STOLEN','DAMAGED','EXPIRED','OTHER'))
);
CREATE INDEX IF NOT EXISTS ix_resident_card_resident_status ON resident_card (resident_id, status);
CREATE INDEX IF NOT EXISTS ix_resident_card_status          ON resident_card (status);
-- Mỗi cư dân chỉ có tối đa 1 thẻ "đang sống"
CREATE UNIQUE INDEX IF NOT EXISTS uq_resident_card_one_live
    ON resident_card (resident_id) WHERE status IN ('PREPARING','PENDING','ACTIVE','BLOCKED');

CREATE TABLE IF NOT EXISTS card_key (
    key_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),        -- = key_id ghi trên chip
    card_id     UUID         NOT NULL REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    key_label   VARCHAR(10)  NOT NULL,                             -- nhãn hiển thị 'K-03'; NULL khi INSERT -> trigger tự gán theo thứ tự khóa của thẻ
    public_key  BYTEA        NOT NULL,                             -- X.509 SubjectPublicKeyInfo DER
    algorithm   VARCHAR(30)  NOT NULL DEFAULT 'RSA2048-PSS-SHA256',
    key_size    INTEGER      NOT NULL DEFAULT 2048,
    fingerprint VARCHAR(64)  NOT NULL,                             -- hex thường SHA-256 của modulus(256 B)||exponent(3 B)
    status      VARCHAR(12)  NOT NULL DEFAULT 'GENERATED',
    valid_from  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    valid_to    TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_card_key_fingerprint UNIQUE (fingerprint),
    CONSTRAINT uq_card_key_label       UNIQUE (card_id, key_label),
    CONSTRAINT ck_card_key_status CHECK (status IN ('GENERATED','REGISTERED','ACTIVE','REVOKED','EXPIRED')),
    CONSTRAINT ck_card_key_size   CHECK (key_size > 0),
    CONSTRAINT ck_card_key_valid  CHECK (valid_to IS NULL OR valid_to > valid_from)
);
CREATE INDEX IF NOT EXISTS ix_card_key_card_status ON card_key (card_id, status);
-- Tối đa 1 key ACTIVE cho mỗi thẻ
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_key_one_active ON card_key (card_id) WHERE status = 'ACTIVE';
ALTER TABLE resident_card ADD COLUMN IF NOT EXISTS pin_changed_at TIMESTAMPTZ;   -- nâng cấp DB cũ
-- DB tạo từ bản EC cũ có DEFAULT key_size = 256: sửa mặc định và nhãn kích thước của khóa RSA (RSA-2048 = 2048 bit)
ALTER TABLE card_key ALTER COLUMN key_size SET DEFAULT 2048;
UPDATE card_key SET key_size = 2048 WHERE algorithm LIKE 'RSA%' AND key_size <> 2048;

CREATE TABLE IF NOT EXISTS card_challenge (
    challenge_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    card_id      UUID         NOT NULL REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    key_id       UUID         REFERENCES card_key (key_id) ON DELETE RESTRICT,
    nonce_hash   BYTEA        NOT NULL,                            -- SHA-256(nonce); không lưu nonce rõ
    operation    VARCHAR(30)  NOT NULL,                            -- CARD_AUTH, CARD_PRESENCE, PAYMENT, PARCEL_HANDOVER, FACILITY_CHECKIN, FACILITY_CHECKOUT, TOPUP
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at   TIMESTAMPTZ  NOT NULL,
    used_at      TIMESTAMPTZ,
    result       VARCHAR(30),                                      -- CARD_AUTHENTICATED, SIGNATURE_INVALID, EXPIRED, REPLAY_DETECTED, CANCELLED...
    requested_by UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    CONSTRAINT ck_card_challenge_op   CHECK (operation ~ '^[A-Z_]+$'),
    CONSTRAINT ck_card_challenge_time CHECK (expires_at > created_at)
);
CREATE INDEX IF NOT EXISTS ix_card_challenge_card ON card_challenge (card_id, expires_at, used_at);

CREATE TABLE IF NOT EXISTS signature_record (
    signature_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    card_id        UUID         NOT NULL REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    key_id         UUID         REFERENCES card_key (key_id) ON DELETE RESTRICT,   -- NULL nếu không tìm thấy key
    challenge_id   UUID         REFERENCES card_challenge (challenge_id) ON DELETE RESTRICT,
    operation      VARCHAR(30)  NOT NULL,
    payload        BYTEA,                                          -- payload canonical đã ký (TLV)
    payload_hash   BYTEA        NOT NULL,                          -- SHA-256(payload)
    signature      BYTEA,                                          -- DER; có thể NULL nếu thẻ không trả chữ ký
    verify_status  VARCHAR(10)  NOT NULL,
    reject_reason  VARCHAR(40),                                    -- SIGNATURE_INVALID, KEY_REVOKED, CARD_BLOCKED, REPLAY_DETECTED...
    verified_at    TIMESTAMPTZ,
    transaction_id UUID,                                           -- id nghiệp vụ (ví/bưu phẩm/...); KHÔNG FK (sinh trước khi có bản ghi)
    verified_by    UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    correlation_id VARCHAR(40),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_signature_status CHECK (verify_status IN ('VERIFIED','REJECTED','ERROR')),
    CONSTRAINT ck_signature_op     CHECK (operation ~ '^[A-Z_]+$')
);
CREATE INDEX IF NOT EXISTS ix_signature_card        ON signature_record (card_id, created_at DESC);
CREATE INDEX IF NOT EXISTS ix_signature_transaction ON signature_record (transaction_id);
CREATE INDEX IF NOT EXISTS ix_signature_challenge   ON signature_record (challenge_id);

-- Lịch sử vòng đời thẻ ("Lịch sử vòng đời" UI-05); bất biến
CREATE TABLE IF NOT EXISTS card_status_history (
    history_id  BIGSERIAL   PRIMARY KEY,
    card_id     UUID        NOT NULL REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    from_status VARCHAR(25),
    to_status   VARCHAR(25) NOT NULL,
    reason      VARCHAR(255),                                      -- LOST / 'Đổi PIN lần đầu' / 'Đăng ký public key'...
    actor_id    UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
    event_time  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_card_history_to   CHECK (to_status IN
        ('PREPARING','PENDING','ACTIVE','BLOCKED','REVOKED','PERSONALIZATION_FAILED')),
    CONSTRAINT ck_card_history_from CHECK (from_status IS NULL OR from_status IN
        ('PREPARING','PENDING','ACTIVE','BLOCKED','REVOKED','PERSONALIZATION_FAILED'))
);
CREATE INDEX IF NOT EXISTS ix_card_status_history_card ON card_status_history (card_id, event_time);

-- 3b. Ảnh chân dung cư dân: ảnh đầy đủ (DB) + bản 64x64 xám JPEG ghi lên thẻ
CREATE TABLE IF NOT EXISTS resident_photo (
    resident_id    UUID PRIMARY KEY REFERENCES resident (resident_id) ON DELETE RESTRICT,
    photo_data     BYTEA        NOT NULL,                       -- ảnh đầy đủ (JPEG/PNG gốc, tối đa 5 MB)
    mime_type      VARCHAR(30)  NOT NULL,
    width_px       INTEGER      NOT NULL,
    height_px      INTEGER      NOT NULL,
    byte_size      INTEGER      NOT NULL,
    sha256         CHAR(64)     NOT NULL,                       -- SHA-256 (hex) của photo_data
    card_data      BYTEA        NOT NULL,                       -- bản tối giản ghi lên thẻ: 64x64, thang xám, JPEG
    card_sha256    CHAR(64)     NOT NULL,                       -- SHA-256 (hex) của card_data (8 byte đầu đối chiếu với thẻ)
    card_synced_card UUID       REFERENCES resident_card (card_id) ON DELETE RESTRICT,   -- thẻ đã được ghi ảnh này
    card_synced_at   TIMESTAMPTZ,
    updated_by     UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_resident_photo_size CHECK (byte_size BETWEEN 1 AND 5242880),
    CONSTRAINT ck_resident_photo_card CHECK (length(card_data) BETWEEN 1 AND 3072),
    CONSTRAINT ck_resident_photo_dim  CHECK (width_px > 0 AND height_px > 0)
);

-- ---------------------------------------------------------------------
-- 3c. RECOVERY (v2): khóa Recovery, ký quỹ khóa theo thẻ, sao lưu bản mã, yêu cầu khôi phục
--     docs/KEY_MANAGEMENT.md mục 4-6. Backend KHÔNG lưu PIN/PUK/MK/DEK/private key xác thực;
--     chỉ lưu bản MÃ (w_recovery, w_dek, raw) và public key.
-- ---------------------------------------------------------------------

-- Khóa Recovery (RSA-2048). Private key nằm ở kho khóa PKCS12 riêng (giả lập HSM), KHÔNG ở DB.
CREATE TABLE IF NOT EXISTS recovery_key (
    recovery_key_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    alias           VARCHAR(80)  NOT NULL,                    -- alias của entry trong kho khóa PKCS12
    public_key      BYTEA        NOT NULL,                    -- X.509 SubjectPublicKeyInfo DER (RSA-2048)
    fingerprint     VARCHAR(64)  NOT NULL,                    -- hex thường SHA-256(modulus 256 B || exponent 3 B)
    algorithm       VARCHAR(30)  NOT NULL DEFAULT 'RSA2048-OAEP-SHA256',
    status          VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    retired_at      TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ,
    revoke_reason   TEXT,
    created_by      UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_recovery_key_alias       UNIQUE (alias),
    CONSTRAINT uq_recovery_key_fingerprint UNIQUE (fingerprint),
    CONSTRAINT ck_recovery_key_status      CHECK (status IN ('ACTIVE','RETIRED','REVOKED')),
    CONSTRAINT ck_recovery_key_alias       CHECK (length(btrim(alias)) > 0)
);
-- Tại một thời điểm chỉ có tối đa 1 khóa Recovery ACTIVE (dùng cho thẻ cấp mới)
CREATE UNIQUE INDEX IF NOT EXISTS uq_recovery_key_one_active ON recovery_key ((true)) WHERE status = 'ACTIVE';

-- Ký quỹ khóa của từng thẻ: W_recovery = OAEP(RecoveryPub, MK) và W_DEK = GCM(MK, DEK), cả hai chỉ là bản mã
CREATE TABLE IF NOT EXISTS card_key_escrow (
    escrow_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    card_id         UUID         NOT NULL REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    recovery_key_id UUID         NOT NULL REFERENCES recovery_key (recovery_key_id) ON DELETE RESTRICT,
    w_recovery      BYTEA        NOT NULL,                    -- 256 B
    w_dek           BYTEA        NOT NULL,                    -- 60 B (iv 12 + ct 32 + tag 16)
    status          VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    created_by      UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    consumed_at     TIMESTAMPTZ,                              -- khi đã dùng để khôi phục sang thẻ mới
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_escrow_status CHECK (status IN ('ACTIVE','SUPERSEDED','CONSUMED')),
    CONSTRAINT ck_escrow_wrec   CHECK (length(w_recovery) = 256),
    CONSTRAINT ck_escrow_wdek   CHECK (length(w_dek) = 60)
);
-- Mỗi thẻ tối đa 1 bản ký quỹ ACTIVE (bản cũ -> SUPERSEDED)
CREATE UNIQUE INDEX IF NOT EXISTS uq_escrow_one_active ON card_key_escrow (card_id) WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS ix_escrow_card         ON card_key_escrow (card_id, created_at DESC);
CREATE INDEX IF NOT EXISTS ix_escrow_key_status   ON card_key_escrow (recovery_key_id, status);

-- Bản sao BẢN MÃ nguyên văn của dữ liệu trên thẻ (OBJ_RAW_READ) để ghi lại lên thẻ mới khi mất thẻ
CREATE TABLE IF NOT EXISTS card_data_backup (
    card_id    UUID        NOT NULL REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    obj_type   SMALLINT    NOT NULL,                          -- 1 = thông tin cư dân, 2 = ảnh
    len        INTEGER     NOT NULL,                          -- độ dài bản RÕ (byte) khai báo trên thẻ
    tag8       BYTEA       NOT NULL,                          -- 8 byte tag (ảnh: SHA-256[0..8); thông tin: 00 x 8)
    raw        BYTEA       NOT NULL,                          -- vùng lưu nguyên văn (bản mã AES-256-GCM theo khối)
    updated_by UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (card_id, obj_type),
    CONSTRAINT ck_card_backup_type CHECK (obj_type IN (1, 2)),
    CONSTRAINT ck_card_backup_len  CHECK (len BETWEEN 1 AND 4096),
    CONSTRAINT ck_card_backup_tag  CHECK (length(tag8) = 8),
    CONSTRAINT ck_card_backup_raw  CHECK (length(raw) BETWEEN 1 AND 8192)
);

-- Yêu cầu khôi phục (mất thẻ): maker-checker (người yêu cầu != người phê duyệt) + TTL
CREATE TABLE IF NOT EXISTS recovery_request (
    request_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    request_code      VARCHAR(20)  NOT NULL DEFAULT next_recovery_code(),   -- RR-0001
    card_id           UUID         NOT NULL REFERENCES resident_card (card_id) ON DELETE RESTRICT,   -- thẻ cũ (mất)
    resident_id       UUID         NOT NULL REFERENCES resident (resident_id) ON DELETE RESTRICT,
    reason            VARCHAR(255) NOT NULL,
    status            VARCHAR(10)  NOT NULL DEFAULT 'REQUESTED',
    identity_verified BOOLEAN      NOT NULL,                                 -- nhân viên đã đối chiếu giấy tờ
    identity_note     TEXT         NOT NULL,                                 -- ghi chú xác minh (loại giấy tờ, người kiểm tra...)
    requested_by      UUID         NOT NULL REFERENCES app_user (user_id) ON DELETE RESTRICT,
    requested_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at        TIMESTAMPTZ  NOT NULL,                                 -- quá hạn thì không duyệt/thực hiện được nữa
    approved_by       UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    approved_at       TIMESTAMPTZ,
    approve_note      TEXT,
    rejected_by       UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    rejected_at       TIMESTAMPTZ,
    reject_reason     TEXT,
    cancelled_by      UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,   -- NULL + cancelled_at: hệ thống hủy do hết hạn
    cancelled_at      TIMESTAMPTZ,
    cancel_reason     TEXT,
    executed_by       UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    executed_at       TIMESTAMPTZ,
    new_card_id       UUID         REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_recovery_request_code UNIQUE (request_code),
    CONSTRAINT ck_recovery_request_status CHECK (status IN ('REQUESTED','APPROVED','REJECTED','EXECUTED','CANCELLED')),
    CONSTRAINT ck_recovery_request_identity CHECK (identity_verified AND length(btrim(identity_note)) > 0),
    CONSTRAINT ck_recovery_request_ttl CHECK (expires_at > requested_at),
    -- maker-checker ở mức DB: người phê duyệt / từ chối không được là người yêu cầu
    CONSTRAINT ck_recovery_request_approver CHECK (approved_by IS NULL OR approved_by <> requested_by),
    CONSTRAINT ck_recovery_request_rejecter CHECK (rejected_by IS NULL OR rejected_by <> requested_by),
    CONSTRAINT ck_recovery_request_approved CHECK (status NOT IN ('APPROVED','EXECUTED') OR (approved_by IS NOT NULL AND approved_at IS NOT NULL)),
    CONSTRAINT ck_recovery_request_rejected CHECK (status <> 'REJECTED' OR (rejected_by IS NOT NULL AND rejected_at IS NOT NULL)),
    CONSTRAINT ck_recovery_request_executed CHECK (status <> 'EXECUTED'
        OR (executed_by IS NOT NULL AND executed_at IS NOT NULL AND new_card_id IS NOT NULL AND new_card_id <> card_id))
);
CREATE INDEX IF NOT EXISTS ix_recovery_request_status ON recovery_request (status, requested_at DESC);
CREATE INDEX IF NOT EXISTS ix_recovery_request_card   ON recovery_request (card_id);
-- Một thẻ chỉ có tối đa 1 yêu cầu đang mở
CREATE UNIQUE INDEX IF NOT EXISTS uq_recovery_request_open ON recovery_request (card_id) WHERE status IN ('REQUESTED','APPROVED');

-- ---------------------------------------------------------------------
-- 4. FACILITY: facility, facility_slot, facility_booking, facility_usage
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS facility (
    facility_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    facility_code VARCHAR(20)   NOT NULL,                          -- TI-01
    name          VARCHAR(150)  NOT NULL,
    type          VARCHAR(30)   NOT NULL,                          -- vd 'Thể thao', 'Cộng đồng'
    location      VARCHAR(150),
    capacity      INTEGER       NOT NULL,
    open_time     TIME          NOT NULL,
    close_time    TIME          NOT NULL,
    fee           NUMERIC(18,2) NOT NULL DEFAULT 0,
    fee_unit      VARCHAR(10)   NOT NULL DEFAULT 'PER_USE',        -- PER_USE | PER_HOUR
    allow_walk_in BOOLEAN       NOT NULL DEFAULT FALSE,
    description   TEXT,
    status        VARCHAR(12)   NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_facility_code     UNIQUE (facility_code),
    CONSTRAINT ck_facility_capacity CHECK (capacity > 0),
    CONSTRAINT ck_facility_hours    CHECK (close_time > open_time),
    CONSTRAINT ck_facility_fee      CHECK (fee >= 0),
    CONSTRAINT ck_facility_fee_unit CHECK (fee_unit IN ('PER_USE','PER_HOUR')),
    CONSTRAINT ck_facility_status   CHECK (status IN ('ACTIVE','INACTIVE','MAINTENANCE'))
);
CREATE INDEX IF NOT EXISTS ix_facility_status ON facility (status);

CREATE TABLE IF NOT EXISTS facility_slot (
    slot_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    facility_id  UUID        NOT NULL REFERENCES facility (facility_id) ON DELETE RESTRICT,
    day_of_week  SMALLINT,                                         -- 1=Thứ hai .. 7=Chủ nhật; NULL = mọi ngày
    start_time   TIME        NOT NULL,
    end_time     TIME        NOT NULL,
    capacity     INTEGER,                                          -- NULL = dùng sức chứa của facility
    status       VARCHAR(10) NOT NULL DEFAULT 'ACTIVE',
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_facility_slot_dow    CHECK (day_of_week IS NULL OR day_of_week BETWEEN 1 AND 7),
    CONSTRAINT ck_facility_slot_time   CHECK (end_time > start_time),
    CONSTRAINT ck_facility_slot_cap    CHECK (capacity IS NULL OR capacity > 0),
    CONSTRAINT ck_facility_slot_status CHECK (status IN ('ACTIVE','INACTIVE'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_facility_slot
    ON facility_slot (facility_id, COALESCE(day_of_week, 0), start_time);

CREATE TABLE IF NOT EXISTS facility_booking (
    booking_id    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_code  VARCHAR(20)  NOT NULL DEFAULT next_booking_code(), -- BK-0412
    resident_id   UUID         NOT NULL REFERENCES resident (resident_id) ON DELETE RESTRICT,
    facility_id   UUID         NOT NULL REFERENCES facility (facility_id) ON DELETE RESTRICT,
    slot_id       UUID         REFERENCES facility_slot (slot_id) ON DELETE RESTRICT,
    start_at      TIMESTAMPTZ  NOT NULL,
    end_at        TIMESTAMPTZ  NOT NULL,
    people_count  INTEGER      NOT NULL DEFAULT 1,
    status        VARCHAR(12)  NOT NULL DEFAULT 'PENDING',
    cancel_reason TEXT,
    cancelled_at  TIMESTAMPTZ,
    cancelled_by  UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    note          TEXT,
    created_by    UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_facility_booking_code UNIQUE (booking_code),
    CONSTRAINT ck_booking_time   CHECK (end_at > start_at),
    CONSTRAINT ck_booking_people CHECK (people_count > 0),
    CONSTRAINT ck_booking_status CHECK (status IN ('PENDING','CONFIRMED','CANCELLED','COMPLETED','NO_SHOW'))
);
CREATE INDEX IF NOT EXISTS ix_booking_facility_time ON facility_booking (facility_id, start_at, end_at, status);
CREATE INDEX IF NOT EXISTS ix_booking_resident      ON facility_booking (resident_id, start_at DESC);
CREATE INDEX IF NOT EXISTS ix_booking_start         ON facility_booking (start_at, status);

CREATE TABLE IF NOT EXISTS facility_usage (
    usage_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id      UUID         REFERENCES facility_booking (booking_id) ON DELETE RESTRICT, -- NULL = walk-in
    resident_id     UUID         NOT NULL REFERENCES resident (resident_id) ON DELETE RESTRICT,
    facility_id     UUID         NOT NULL REFERENCES facility (facility_id) ON DELETE RESTRICT,
    card_id         UUID         REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    signature_id    UUID         REFERENCES signature_record (signature_id) ON DELETE RESTRICT,
    check_in_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    check_out_at    TIMESTAMPTZ,
    is_override     BOOLEAN      NOT NULL DEFAULT FALSE,
    override_reason TEXT,
    checked_by      UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    checked_out_by  UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_usage_time     CHECK (check_out_at IS NULL OR check_out_at >= check_in_at),
    CONSTRAINT ck_usage_override CHECK (NOT is_override OR length(btrim(coalesce(override_reason, ''))) > 0)
);
CREATE INDEX IF NOT EXISTS ix_usage_resident ON facility_usage (resident_id, check_in_at DESC);
CREATE INDEX IF NOT EXISTS ix_usage_facility ON facility_usage (facility_id, check_in_at DESC);
-- Một booking chỉ có một lượt sử dụng; mỗi cư dân chỉ có một lượt đang mở tại một tiện ích
CREATE UNIQUE INDEX IF NOT EXISTS uq_usage_booking ON facility_usage (booking_id) WHERE booking_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_usage_open
    ON facility_usage (resident_id, facility_id) WHERE check_out_at IS NULL;

-- Số người đã đặt (PENDING/CONFIRMED) chồng lấn một khoảng thời gian: dùng trong transaction
-- đặt lịch sau khi SELECT ... FROM facility WHERE facility_id = ? FOR UPDATE (chống đặt vượt sức chứa)
CREATE OR REPLACE FUNCTION facility_booked_people(p_facility uuid, p_start timestamptz, p_end timestamptz)
RETURNS integer LANGUAGE sql STABLE AS $$
    SELECT COALESCE(SUM(people_count), 0)::integer
      FROM facility_booking
     WHERE facility_id = p_facility
       AND status IN ('PENDING','CONFIRMED')
       AND start_at < p_end AND end_at > p_start
$$;

-- ---------------------------------------------------------------------
-- 5. WALLET: wallet_account, wallet_transaction (ledger bất biến)
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS wallet_account (
    wallet_id   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    wallet_code VARCHAR(20)   NOT NULL DEFAULT next_wallet_code(),  -- W-000101
    resident_id UUID          NOT NULL REFERENCES resident (resident_id) ON DELETE RESTRICT,
    currency    CHAR(3)       NOT NULL DEFAULT 'VND',
    balance     NUMERIC(18,2) NOT NULL DEFAULT 0,
    status      VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_wallet_code     UNIQUE (wallet_code),
    CONSTRAINT ck_wallet_balance  CHECK (balance >= 0),
    CONSTRAINT ck_wallet_status   CHECK (status IN ('ACTIVE','SUSPENDED','CLOSED'))
);
CREATE INDEX IF NOT EXISTS ix_wallet_resident ON wallet_account (resident_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_wallet_active_per_currency
    ON wallet_account (resident_id, currency) WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS wallet_transaction (
    transaction_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tx_code                 VARCHAR(20)   NOT NULL DEFAULT next_tx_code(),    -- TX-20931
    wallet_id               UUID          NOT NULL REFERENCES wallet_account (wallet_id) ON DELETE RESTRICT,
    type                    VARCHAR(10)   NOT NULL,
    amount                  NUMERIC(18,2) NOT NULL,                           -- luôn > 0; dấu theo direction
    direction               VARCHAR(6)    NOT NULL,
    status                  VARCHAR(10)   NOT NULL,
    idempotency_key         VARCHAR(100)  NOT NULL,
    balance_after           NUMERIC(18,2) NOT NULL,                           -- số dư sau giao dịch (DECLINED/REJECTED: số dư hiện tại, không đổi)
    reference_id            VARCHAR(100),                                     -- mã booking / dịch vụ / ghi chú tham chiếu
    signature_id            UUID          REFERENCES signature_record (signature_id) ON DELETE RESTRICT,
    card_id                 UUID          REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    merchant_ref            VARCHAR(100),
    method                  VARCHAR(30),                                      -- phương thức nạp (vd 'Tiền mặt tại quầy')
    note                    TEXT,
    reverses_transaction_id UUID          REFERENCES wallet_transaction (transaction_id) ON DELETE RESTRICT,
    created_by              UUID          REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- delta ghi sổ: chỉ giao dịch APPROVED/REVERSED làm đổi số dư; CREDIT = +amount, DEBIT = -amount
    ledger_delta            NUMERIC(18,2) GENERATED ALWAYS AS (
        CASE WHEN status IN ('APPROVED','REVERSED')
             THEN CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END
             ELSE 0 END) STORED,
    CONSTRAINT uq_wallet_tx_code        UNIQUE (tx_code),
    CONSTRAINT uq_wallet_tx_idempotency UNIQUE (idempotency_key),
    CONSTRAINT ck_wallet_tx_type      CHECK (type IN ('TOPUP','PAYMENT','REVERSAL')),
    CONSTRAINT ck_wallet_tx_direction CHECK (direction IN ('CREDIT','DEBIT')),
    CONSTRAINT ck_wallet_tx_status    CHECK (status IN
        ('PENDING','APPROVED','DECLINED','REJECTED','REVERSED','CANCELLED')),
    CONSTRAINT ck_wallet_tx_amount    CHECK (amount > 0),
    CONSTRAINT ck_wallet_tx_balance   CHECK (balance_after >= 0),
    CONSTRAINT ck_wallet_tx_dir_type  CHECK (
        (type = 'TOPUP'   AND direction = 'CREDIT') OR
        (type = 'PAYMENT' AND direction = 'DEBIT')  OR
        (type = 'REVERSAL')),
    CONSTRAINT ck_wallet_tx_reversal  CHECK (type <> 'REVERSAL' OR reverses_transaction_id IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS ix_wallet_tx_wallet_time ON wallet_transaction (wallet_id, created_at DESC);
CREATE INDEX IF NOT EXISTS ix_wallet_tx_created     ON wallet_transaction (created_at DESC);
CREATE INDEX IF NOT EXISTS ix_wallet_tx_type_status ON wallet_transaction (type, status);
CREATE INDEX IF NOT EXISTS ix_wallet_tx_card        ON wallet_transaction (card_id);
-- Một giao dịch chỉ được đảo một lần (bỏ qua các lần đảo bị từ chối)
CREATE UNIQUE INDEX IF NOT EXISTS uq_wallet_tx_reversed_once
    ON wallet_transaction (reverses_transaction_id)
    WHERE reverses_transaction_id IS NOT NULL AND status IN ('PENDING','APPROVED','REVERSED');

-- Phí tiện ích thu khi check-in (facility_usage tạo trước wallet_transaction nên ALTER nằm ở đây).
-- fee_charged = số tiền đã trừ ví (0 = tiện ích miễn phí); wallet_transaction_id = bút toán PAYMENT/DEBIT tương ứng.
ALTER TABLE facility_usage
    ADD COLUMN IF NOT EXISTS fee_charged NUMERIC(18,2) NOT NULL DEFAULT 0 CONSTRAINT ck_usage_fee CHECK (fee_charged >= 0);
ALTER TABLE facility_usage
    ADD COLUMN IF NOT EXISTS wallet_transaction_id UUID REFERENCES wallet_transaction (transaction_id) ON DELETE RESTRICT;
-- Một bằng chứng chữ ký chỉ dùng cho một lượt check-in; một bút toán ví chỉ gắn với một lượt (chống trừ phí hai lần)
CREATE UNIQUE INDEX IF NOT EXISTS uq_usage_signature
    ON facility_usage (signature_id) WHERE signature_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_usage_wallet_tx
    ON facility_usage (wallet_transaction_id) WHERE wallet_transaction_id IS NOT NULL;

-- View đối soát 9.5: balance phải = tổng ledger
CREATE OR REPLACE VIEW v_wallet_reconciliation AS
SELECT w.wallet_id,
       w.balance,
       COALESCE(SUM(t.ledger_delta), 0)::numeric(18,2)              AS ledger_sum,
       (w.balance - COALESCE(SUM(t.ledger_delta), 0))::numeric(18,2) AS diff,
       w.wallet_code,
       w.resident_id,
       w.currency,
       w.status
  FROM wallet_account w
  LEFT JOIN wallet_transaction t ON t.wallet_id = w.wallet_id
 GROUP BY w.wallet_id;

-- ---------------------------------------------------------------------
-- 6. PARCEL: parcel, parcel_authorization, parcel_handover
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS parcel (
    parcel_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    parcel_code    VARCHAR(20)  NOT NULL DEFAULT next_parcel_code(),  -- BP-0211
    tracking_code  VARCHAR(60)  NOT NULL,                             -- mã vận đơn (có thể trùng theo chính sách)
    courier        VARCHAR(50),
    resident_id    UUID         REFERENCES resident (resident_id) ON DELETE RESTRICT,    -- NULL khi NEEDS_REVIEW
    apartment_id   UUID         REFERENCES apartment (apartment_id) ON DELETE RESTRICT,
    recipient_name VARCHAR(150),                                      -- tên in trên bưu phẩm (khi chưa khớp cư dân)
    status         VARCHAR(15)  NOT NULL DEFAULT 'RECEIVED',
    received_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    received_by    UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    delivered_at   TIMESTAMPTZ,
    note           TEXT,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_parcel_code   UNIQUE (parcel_code),
    CONSTRAINT ck_parcel_status CHECK (status IN ('RECEIVED','DELIVERED','NEEDS_REVIEW','RETURNED'))
);

-- Ảnh chụp bưu phẩm (một ảnh / bưu phẩm; app tự tạo bảng nếu DB cũ chưa có)
CREATE TABLE IF NOT EXISTS parcel_photo (
    parcel_id  UUID PRIMARY KEY REFERENCES parcel (parcel_id) ON DELETE RESTRICT,
    photo_data BYTEA       NOT NULL,
    mime_type  VARCHAR(30) NOT NULL DEFAULT 'image/jpeg',
    width_px   INTEGER     NOT NULL,
    height_px  INTEGER     NOT NULL,
    byte_size  INTEGER     NOT NULL,
    updated_by UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_parcel_photo_size CHECK (byte_size BETWEEN 1 AND 10485760)
);
CREATE INDEX IF NOT EXISTS ix_parcel_status_received ON parcel (status, received_at);
CREATE INDEX IF NOT EXISTS ix_parcel_tracking        ON parcel (tracking_code);
CREATE INDEX IF NOT EXISTS ix_parcel_resident        ON parcel (resident_id);
CREATE INDEX IF NOT EXISTS ix_parcel_apartment       ON parcel (apartment_id);

-- Ủy quyền nhận bưu phẩm (tối thiểu)
CREATE TABLE IF NOT EXISTS parcel_authorization (
    authorization_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    resident_id            UUID         NOT NULL REFERENCES resident (resident_id) ON DELETE RESTRICT, -- người ủy quyền (chủ bưu phẩm)
    authorized_resident_id UUID         REFERENCES resident (resident_id) ON DELETE RESTRICT,          -- người được ủy quyền (nếu là cư dân)
    authorized_name        VARCHAR(150),                                                               -- hoặc người ngoài
    authorized_phone       VARCHAR(20),
    authorized_id_number   VARCHAR(30),
    parcel_id              UUID         REFERENCES parcel (parcel_id) ON DELETE RESTRICT,              -- NULL = ủy quyền chung
    valid_from             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    valid_to               TIMESTAMPTZ,
    status                 VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    note                   TEXT,
    created_by             UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_parcel_auth_status CHECK (status IN ('ACTIVE','REVOKED','EXPIRED')),
    CONSTRAINT ck_parcel_auth_time   CHECK (valid_to IS NULL OR valid_to >= valid_from),
    CONSTRAINT ck_parcel_auth_who    CHECK (authorized_resident_id IS NOT NULL
                                         OR length(btrim(coalesce(authorized_name, ''))) > 0)
);
CREATE INDEX IF NOT EXISTS ix_parcel_auth_resident ON parcel_authorization (resident_id, status);

CREATE TABLE IF NOT EXISTS parcel_handover (
    handover_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    parcel_id            UUID         NOT NULL REFERENCES parcel (parcel_id) ON DELETE RESTRICT,
    receiver_resident_id UUID         REFERENCES resident (resident_id) ON DELETE RESTRICT,
    authorization_id     UUID         REFERENCES parcel_authorization (authorization_id) ON DELETE RESTRICT,
    card_id              UUID         REFERENCES resident_card (card_id) ON DELETE RESTRICT,
    signature_id         UUID         REFERENCES signature_record (signature_id) ON DELETE RESTRICT,
    result               VARCHAR(10)  NOT NULL DEFAULT 'SUCCESS',   -- SUCCESS | REJECTED (lưu attempt) | UNDONE (hoàn tác)
    reject_reason        TEXT,
    handed_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    handed_by            UUID         NOT NULL REFERENCES app_user (user_id) ON DELETE RESTRICT,
    undone_at            TIMESTAMPTZ,
    undone_by            UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    undo_reason          TEXT,
    note                 TEXT,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_parcel_handover_result CHECK (result IN ('SUCCESS','REJECTED','UNDONE')),
    CONSTRAINT ck_parcel_handover_undo   CHECK (result <> 'UNDONE'
                                             OR (undone_at IS NOT NULL AND length(btrim(coalesce(undo_reason,''))) > 0))
);
CREATE INDEX IF NOT EXISTS ix_parcel_handover_parcel ON parcel_handover (parcel_id, handed_at DESC);
-- Một parcel chỉ có một bàn giao thành công tại một thời điểm
CREATE UNIQUE INDEX IF NOT EXISTS uq_parcel_handover_success
    ON parcel_handover (parcel_id) WHERE result = 'SUCCESS';

-- ---------------------------------------------------------------------
-- 7. SERVICE REQUEST: service_request + service_request_history
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS service_request (
    request_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    request_code    VARCHAR(20)  NOT NULL DEFAULT next_request_code(),  -- SR-0301
    resident_id     UUID         NOT NULL REFERENCES resident (resident_id) ON DELETE RESTRICT,
    apartment_id    UUID         REFERENCES apartment (apartment_id) ON DELETE RESTRICT,
    category        VARCHAR(30)  NOT NULL,                              -- gợi ý: REPAIR, CLEANING, SUPPORT, SECURITY, OTHER
    title           VARCHAR(200) NOT NULL,
    description     TEXT,
    priority        VARCHAR(10)  NOT NULL DEFAULT 'NORMAL',
    status          VARCHAR(12)  NOT NULL DEFAULT 'NEW',
    assigned_to     UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    assigned_dept   VARCHAR(60),                                        -- bộ phận phụ trách (vd 'Kỹ thuật')
    attachment_path VARCHAR(255),
    created_by      UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_at     TIMESTAMPTZ,
    closed_at       TIMESTAMPTZ,
    CONSTRAINT uq_service_request_code UNIQUE (request_code),
    CONSTRAINT ck_service_request_priority CHECK (priority IN ('LOW','NORMAL','HIGH','URGENT')),
    CONSTRAINT ck_service_request_status   CHECK (status IN ('NEW','ASSIGNED','IN_PROGRESS','RESOLVED','CLOSED'))
);
CREATE INDEX IF NOT EXISTS ix_service_request_status_created ON service_request (status, created_at);
CREATE INDEX IF NOT EXISTS ix_service_request_resident       ON service_request (resident_id);
CREATE INDEX IF NOT EXISTS ix_service_request_assigned       ON service_request (assigned_to);
CREATE INDEX IF NOT EXISTS ix_service_request_apartment      ON service_request (apartment_id);

-- Lịch sử xử lý; bất biến ("Không xóa lịch sử xử lý")
CREATE TABLE IF NOT EXISTS service_request_history (
    history_id  BIGSERIAL   PRIMARY KEY,
    request_id  UUID        NOT NULL REFERENCES service_request (request_id) ON DELETE RESTRICT,
    from_status VARCHAR(12),
    to_status   VARCHAR(12) NOT NULL,
    note        TEXT,
    changed_by  UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
    changed_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_sr_history_to   CHECK (to_status IN ('NEW','ASSIGNED','IN_PROGRESS','RESOLVED','CLOSED')),
    CONSTRAINT ck_sr_history_from CHECK (from_status IS NULL OR from_status IN
        ('NEW','ASSIGNED','IN_PROGRESS','RESOLVED','CLOSED'))
);
CREATE INDEX IF NOT EXISTS ix_sr_history_request ON service_request_history (request_id, changed_at);

-- ---------------------------------------------------------------------
-- 8. AUDIT: audit_log (bất biến)
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS audit_log (
    audit_id       BIGSERIAL    PRIMARY KEY,
    actor_id       UUID         REFERENCES app_user (user_id) ON DELETE RESTRICT,  -- NULL: hệ thống / user không tồn tại
    actor_username VARCHAR(50),                                                     -- bản sao để hiển thị / login thất bại
    action         VARCHAR(60)  NOT NULL,
    entity_type    VARCHAR(40),
    entity_id      VARCHAR(100),                                                    -- mã hiển thị: SRC-000101, W-000101, admin...
    outcome        VARCHAR(10)  NOT NULL DEFAULT 'SUCCESS',
    event_time     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    correlation_id VARCHAR(40),
    workstation    VARCHAR(100),
    details        JSONB,                                                           -- KHÔNG chứa PIN/password/private key/nonce
    CONSTRAINT ck_audit_outcome CHECK (outcome IN ('SUCCESS','DENIED','FAILURE'))
);
CREATE INDEX IF NOT EXISTS ix_audit_time_actor_action ON audit_log (event_time DESC, actor_id, action);
CREATE INDEX IF NOT EXISTS ix_audit_actor_time        ON audit_log (actor_id, event_time DESC);
CREATE INDEX IF NOT EXISTS ix_audit_action_time       ON audit_log (action, event_time DESC);
CREATE INDEX IF NOT EXISTS ix_audit_entity            ON audit_log (entity_type, entity_id);
CREATE INDEX IF NOT EXISTS ix_audit_correlation       ON audit_log (correlation_id);

-- ---------------------------------------------------------------------
-- 9. TRIGGER: updated_at + bất biến
-- ---------------------------------------------------------------------

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY[
        'app_user','app_role','permission','app_setting','building','apartment','resident',
        'resident_card','card_key','recovery_key','card_key_escrow','card_data_backup','recovery_request','facility','facility_slot','facility_booking','facility_usage',
        'wallet_account','parcel','parcel_authorization','parcel_handover','service_request']
    LOOP
        EXECUTE format('DROP TRIGGER IF EXISTS trg_%1$s_updated_at ON %1$I', t);
        EXECUTE format('CREATE TRIGGER trg_%1$s_updated_at BEFORE UPDATE ON %1$I '
                       'FOR EACH ROW EXECUTE FUNCTION src_set_updated_at()', t);
    END LOOP;

    DROP TRIGGER IF EXISTS trg_card_key_label ON card_key;
    CREATE TRIGGER trg_card_key_label BEFORE INSERT ON card_key
        FOR EACH ROW EXECUTE FUNCTION src_card_key_label();

    FOREACH t IN ARRAY ARRAY[
        'wallet_transaction','audit_log','service_request_history','card_status_history','user_role_history','role_permission_history']
    LOOP
        EXECUTE format('DROP TRIGGER IF EXISTS trg_%1$s_immutable ON %1$I', t);
        EXECUTE format('CREATE TRIGGER trg_%1$s_immutable BEFORE UPDATE OR DELETE ON %1$I '
                       'FOR EACH ROW EXECUTE FUNCTION src_block_mutation()', t);
    END LOOP;
END
$$;

-- ---------------------------------------------------------------------
-- 10. Ghi chú cột quan trọng
-- ---------------------------------------------------------------------
COMMENT ON TABLE  wallet_transaction IS 'Ledger bất biến (trigger chặn UPDATE/DELETE). Sửa sai bằng REVERSAL. Số dư authoritative = wallet_account.balance, đối soát qua v_wallet_reconciliation.';
COMMENT ON COLUMN wallet_transaction.ledger_delta IS 'Cột sinh: +amount (CREDIT) / -amount (DEBIT) nếu status APPROVED hoặc REVERSED, ngược lại 0.';
COMMENT ON TABLE  audit_log IS 'Nhật ký bất biến (trigger chặn UPDATE/DELETE). Không ghi PIN/password/private key/nonce vào details.';
COMMENT ON COLUMN card_key.public_key  IS 'X.509 SubjectPublicKeyInfo DER của khóa RSA-2048 (private key chỉ ở chip).';
COMMENT ON COLUMN card_key.fingerprint IS 'Hex thường (64 ký tự) của SHA-256 trên khóa công khai RSA dạng thô modulus(256 B)||exponent(3 B).';
COMMENT ON COLUMN card_challenge.nonce_hash IS 'SHA-256(nonce) dạng BYTEA; nonce rõ không bao giờ lưu.';
COMMENT ON COLUMN app_user.password_hash IS 'bcrypt (jBCrypt, cost 10) - không plaintext.';
COMMENT ON COLUMN app_user.resident_id IS 'Tài khoản RESIDENT: cư dân sở hữu; NULL với nhân viên. UNIQUE khi không NULL.';
COMMENT ON COLUMN app_user.must_change_password IS 'true: mật khẩu tạm do hệ thống cấp, Guard chặn mọi thao tác tới khi đổi mật khẩu.';
COMMENT ON COLUMN resident_card.pin_changed_at IS 'NULL = cư dân chưa đổi PIN mặc định (thẻ còn cờ PIN_MUST_CHANGE).';
COMMENT ON TABLE  recovery_key IS 'Khóa Recovery RSA-2048: chỉ lưu public key; private key ở kho khóa PKCS12 riêng (giả lập HSM, xem docs/KEY_MANAGEMENT.md mục 7).';
COMMENT ON TABLE  card_key_escrow IS 'Bản mã MK (W_recovery, OAEP bằng Recovery public key) và W_DEK của từng thẻ. Không chứa MK/DEK rõ.';
COMMENT ON TABLE  card_data_backup IS 'Bản MÃ nguyên văn (AES-256-GCM theo khối) của thông tin/ảnh trên thẻ; chỉ giải mã được bằng DEK của thẻ.';
COMMENT ON TABLE  recovery_request IS 'Yêu cầu khôi phục khi mất thẻ: maker-checker (CHECK approved_by <> requested_by), có TTL; mọi bước có audit_log.';
