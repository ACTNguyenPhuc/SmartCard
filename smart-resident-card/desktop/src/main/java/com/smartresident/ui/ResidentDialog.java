package com.smartresident.ui;

import com.smartresident.model.Apartment;
import com.smartresident.model.Resident;

import javax.swing.JComboBox;
import javax.swing.JOptionPane;
import javax.swing.JTextField;
import java.awt.Component;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

public final class ResidentDialog {
    private static final String NO_APARTMENT = "— Chưa gán —";
    private static final String[] STATUS_TEXT = {"Đang ở", "Đã chuyển đi"};

    private ResidentDialog() {
    }

    /** Form thêm/sửa cư dân. Trả về null nếu hủy. Giữ nguyên id và mã cư dân của bản ghi cũ. */
    public static Resident show(Component parent, Resident r, List<Apartment> apartments) {
        JTextField name = new JTextField(r == null ? "" : r.fullName(), 22);
        JTextField dob = new JTextField(r == null ? "" : UiUtil.fmt(r.dob()));
        JComboBox<String> gender = new JComboBox<>(Resident.GENDERS);
        JTextField idNumber = new JTextField(r == null ? "" : r.idNumber());
        JTextField phone = new JTextField(r == null || r.phone() == null ? "" : r.phone());
        JTextField email = new JTextField(r == null || r.email() == null ? "" : r.email());
        JComboBox<Object> apartment = new JComboBox<>();
        apartment.addItem(NO_APARTMENT);
        for (Apartment a : apartments) {
            apartment.addItem(a);
            if (r != null && r.apartmentId() != null && r.apartmentId() == a.id()) {
                apartment.setSelectedItem(a);
            }
        }
        JComboBox<String> relation = new JComboBox<>(Resident.RELATIONS);
        JComboBox<String> status = new JComboBox<>(STATUS_TEXT);
        if (r != null) {
            gender.setSelectedItem(r.gender());
            relation.setSelectedItem(r.relation());
            status.setSelectedIndex(Resident.ACTIVE.equals(r.status()) ? 0 : 1);
        }

        FormPanel form = new FormPanel();
        if (r != null) {
            form.addRow("Mã cư dân:", new javax.swing.JLabel(r.residentCode()));
        }
        form.addRow("Họ và tên (*):", name);
        form.addRow("Ngày sinh (*) dd/MM/yyyy:", dob);
        form.addRow("Giới tính:", gender);
        form.addRow("Số CCCD (*) 9 hoặc 12 số:", idNumber);
        form.addRow("Điện thoại:", phone);
        form.addRow("Email:", email);
        form.addRow("Căn hộ:", apartment);
        form.addRow("Quan hệ:", relation);
        form.addRow("Tình trạng:", status);

        while (true) {
            int res = JOptionPane.showConfirmDialog(parent, form, r == null ? "Thêm cư dân" : "Sửa cư dân",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (res != JOptionPane.OK_OPTION) {
                return null;
            }
            try {
                String n = name.getText().trim();
                if (n.isEmpty() || n.length() > 100) {
                    throw new IllegalArgumentException("Họ tên bắt buộc và tối đa 100 ký tự.");
                }
                LocalDate d;
                try {
                    d = LocalDate.parse(dob.getText().trim(), UiUtil.DATE);
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("Ngày sinh không hợp lệ (định dạng dd/MM/yyyy).");
                }
                if (d.isAfter(LocalDate.now()) || d.getYear() < 1900) {
                    throw new IllegalArgumentException("Ngày sinh nằm ngoài khoảng cho phép.");
                }
                String id = idNumber.getText().trim();
                if (!id.matches("\\d{9}|\\d{12}")) {
                    throw new IllegalArgumentException("Số CCCD/CMND phải gồm 9 hoặc 12 chữ số.");
                }
                String ph = phone.getText().trim();
                if (!ph.isEmpty() && !ph.matches("\\d{9,11}")) {
                    throw new IllegalArgumentException("Số điện thoại phải gồm 9-11 chữ số.");
                }
                String em = email.getText().trim();
                if (!em.isEmpty() && !em.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
                    throw new IllegalArgumentException("Email không hợp lệ.");
                }
                Object sel = apartment.getSelectedItem();
                Apartment apt = sel instanceof Apartment ? (Apartment) sel : null;
                return new Resident(r == null ? 0 : r.id(), r == null ? null : r.residentCode(), n, d,
                        (String) gender.getSelectedItem(), id, ph, em,
                        apt == null ? null : apt.id(), apt == null ? null : apt.label(),
                        (String) relation.getSelectedItem(),
                        status.getSelectedIndex() == 0 ? Resident.ACTIVE : Resident.MOVED_OUT,
                        r == null ? null : r.cardStatus());
            } catch (IllegalArgumentException ex) {
                UiUtil.error(parent, ex.getMessage());
            }
        }
    }
}
