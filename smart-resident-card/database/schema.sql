-- Smart Resident Card - Giai đoạn 2: lược đồ PostgreSQL
-- Cách chạy:
--   createdb -U postgres smart_resident
--   psql -U postgres -d smart_resident -f database/schema.sql
--   psql -U postgres -d smart_resident -f database/seed.sql   (dữ liệu mẫu, tùy chọn)

CREATE SEQUENCE IF NOT EXISTS resident_code_seq START 1;

CREATE TABLE IF NOT EXISTS apartments (
    id        SERIAL PRIMARY KEY,
    building  VARCHAR(20)  NOT NULL,
    floor_no  INT          NOT NULL CHECK (floor_no >= 0),
    unit_no   VARCHAR(20)  NOT NULL,
    area_m2   NUMERIC(6,2) CHECK (area_m2 > 0),
    UNIQUE (building, unit_no)
);

CREATE TABLE IF NOT EXISTS residents (
    id             SERIAL PRIMARY KEY,
    resident_code  VARCHAR(16)  NOT NULL UNIQUE
                   DEFAULT ('CD' || lpad(nextval('resident_code_seq')::text, 6, '0')),
    full_name      VARCHAR(100) NOT NULL,
    dob            DATE         NOT NULL,
    gender         VARCHAR(10)  NOT NULL CHECK (gender IN ('Nam', 'Nữ', 'Khác')),
    id_number      VARCHAR(12)  NOT NULL UNIQUE,
    phone          VARCHAR(15),
    email          VARCHAR(100),
    apartment_id   INT REFERENCES apartments(id) ON DELETE SET NULL,
    relation       VARCHAR(20)  NOT NULL DEFAULT 'Thành viên'
                   CHECK (relation IN ('Chủ hộ', 'Thành viên', 'Người thuê')),
    status         VARCHAR(12)  NOT NULL DEFAULT 'ACTIVE'
                   CHECK (status IN ('ACTIVE', 'MOVED_OUT')),
    created_at     TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS cards (
    id           SERIAL PRIMARY KEY,
    resident_id  INT         NOT NULL REFERENCES residents(id) ON DELETE RESTRICT,
    -- LƯU Ý: PUK đang lưu dạng rõ để quản trị viên mở khóa PIN.
    -- Giai đoạn 6 (bảo mật) sẽ mã hóa cột này bằng AES.
    puk          VARCHAR(16) NOT NULL,
    status       VARCHAR(10) NOT NULL DEFAULT 'ACTIVE'
                 CHECK (status IN ('ACTIVE', 'LOCKED', 'REVOKED')),
    issued_at    TIMESTAMP   NOT NULL DEFAULT now(),
    updated_at   TIMESTAMP   NOT NULL DEFAULT now()
);

-- Mỗi cư dân chỉ có tối đa 1 thẻ đang hoạt động hoặc đang bị khóa.
CREATE UNIQUE INDEX IF NOT EXISTS uq_one_live_card_per_resident
    ON cards(resident_id) WHERE status IN ('ACTIVE', 'LOCKED');

CREATE TABLE IF NOT EXISTS card_logs (
    id        SERIAL PRIMARY KEY,
    card_id   INT          NOT NULL REFERENCES cards(id) ON DELETE CASCADE,
    action    VARCHAR(20)  NOT NULL,
    detail    VARCHAR(255),
    logged_at TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_residents_apartment ON residents(apartment_id);
CREATE INDEX IF NOT EXISTS idx_cards_resident ON cards(resident_id);
