-- =====================================================================
-- RESET: xóa TOÀN BỘ dữ liệu + cấu trúc trong schema public (chỉ dùng cho dev/demo!)
-- Sau đó chạy lại: schema.sql rồi seed.sql
-- LƯU Ý (v2): reset chỉ xóa DB; kho khóa Recovery (PKCS12, mặc định ~/.smartresident/recovery.p12) nằm NGOÀI DB và KHÔNG bị xóa.
--   Sau reset các bản ký quỹ (card_key_escrow) và khóa Recovery trong DB đã mất: xóa/đổi tên file PKCS12 cũ rồi tạo khóa Recovery mới.
--   psql -v ON_ERROR_STOP=1 -d smartresident -f database/reset.sql
--   psql -v ON_ERROR_STOP=1 -d smartresident -f database/schema.sql
--   psql -v ON_ERROR_STOP=1 -1 -d smartresident -f database/seed.sql
-- =====================================================================
DROP SCHEMA IF EXISTS public CASCADE;
CREATE SCHEMA public;
