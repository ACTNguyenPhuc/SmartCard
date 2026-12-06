-- =====================================================================
-- RESET: xóa TOÀN BỘ dữ liệu + cấu trúc trong schema public (chỉ dùng cho dev/demo!)
-- Sau đó chạy lại: schema.sql rồi seed.sql
--   psql -v ON_ERROR_STOP=1 -d smartresident -f database/reset.sql
--   psql -v ON_ERROR_STOP=1 -d smartresident -f database/schema.sql
--   psql -v ON_ERROR_STOP=1 -1 -d smartresident -f database/seed.sql
-- =====================================================================
DROP SCHEMA IF EXISTS public CASCADE;
CREATE SCHEMA public;
