package com.smartresident.ui;

import com.smartresident.model.Apartment;

import javax.swing.JOptionPane;
import javax.swing.JTextField;
import java.awt.Component;

public final class ApartmentDialog {
    private ApartmentDialog() {
    }

    /** Hiển thị form thêm/sửa căn hộ. Trả về null nếu người dùng hủy. */
    public static Apartment show(Component parent, Apartment a) {
        JTextField building = new JTextField(a == null ? "" : a.building(), 16);
        JTextField floor = new JTextField(a == null ? "" : String.valueOf(a.floor()));
        JTextField unit = new JTextField(a == null ? "" : a.unitNo());
        JTextField area = new JTextField(a == null || a.areaM2() == null ? "" : String.valueOf(a.areaM2()));
        FormPanel form = new FormPanel();
        form.addRow("Tòa nhà (*):", building);
        form.addRow("Tầng (*):", floor);
        form.addRow("Số căn hộ (*):", unit);
        form.addRow("Diện tích m²:", area);

        while (true) {
            int r = JOptionPane.showConfirmDialog(parent, form, a == null ? "Thêm căn hộ" : "Sửa căn hộ",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (r != JOptionPane.OK_OPTION) {
                return null;
            }
            try {
                String b = building.getText().trim();
                String u = unit.getText().trim();
                if (b.isEmpty() || u.isEmpty()) {
                    throw new IllegalArgumentException("Tòa nhà và số căn hộ không được để trống.");
                }
                int f;
                try {
                    f = Integer.parseInt(floor.getText().trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Tầng phải là số nguyên.");
                }
                if (f < 0) {
                    throw new IllegalArgumentException("Tầng không được âm.");
                }
                Double ar = null;
                String as = area.getText().trim().replace(',', '.');
                if (!as.isEmpty()) {
                    try {
                        ar = Double.parseDouble(as);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("Diện tích phải là số.");
                    }
                    if (ar <= 0) {
                        throw new IllegalArgumentException("Diện tích phải lớn hơn 0.");
                    }
                }
                return new Apartment(a == null ? 0 : a.id(), b, f, u, ar);
            } catch (IllegalArgumentException ex) {
                UiUtil.error(parent, ex.getMessage());
            }
        }
    }
}
