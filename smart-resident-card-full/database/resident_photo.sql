-- ---------------------------------------------------------------------
-- Ảnh chân dung cư dân (idempotent; cùng nội dung với mục "3b" trong schema.sql).
-- Dùng để nâng cấp DB đã có sẵn: psql -f database/resident_photo.sql
-- (ứng dụng cũng tự chạy script này một lần khi lưu ảnh đầu tiên nếu bảng chưa có).
-- ---------------------------------------------------------------------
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
