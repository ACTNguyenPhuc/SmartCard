INSERT INTO apartments (building, floor_no, unit_no, area_m2) VALUES
 ('A', 1, '0101', 65.50), ('A', 1, '0102', 72.00),
 ('A', 2, '0201', 65.50), ('B', 3, '0301', 80.25)
ON CONFLICT DO NOTHING;

INSERT INTO residents (full_name, dob, gender, id_number, phone, email, apartment_id, relation) VALUES
 ('Nguyễn Văn An',  '1985-03-12', 'Nam', '001085000111', '0901234567', 'an@example.com',
    (SELECT id FROM apartments WHERE building='A' AND unit_no='0101'), 'Chủ hộ'),
 ('Trần Thị Bình',  '1988-07-25', 'Nữ',  '001088000222', '0912345678', NULL,
    (SELECT id FROM apartments WHERE building='A' AND unit_no='0101'), 'Thành viên'),
 ('Lê Hoàng Cường', '1992-11-02', 'Nam', '001092000333', '0987654321', 'cuong@example.com',
    (SELECT id FROM apartments WHERE building='B' AND unit_no='0301'), 'Người thuê')
ON CONFLICT DO NOTHING;
