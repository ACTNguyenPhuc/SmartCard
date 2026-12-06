package com.smartresident.ui.screens;

import com.smartresident.ui.components.FormDialog;

import javax.swing.*;
import java.awt.*;

/**
 * Nền chung cho các hộp thoại quản trị (người dùng, cấu hình). Khắc phục việc {@link FormDialog} "đóng băng" kích thước ưu tiên
 * của khung gốc ngay lần dựng đầu: khi lỗi cạnh trường / banner xuất hiện sau đó, nội dung bị cắt. Ở đây bỏ kích thước cố định
 * lúc tạo peer và thay bằng chiều rộng tối thiểu của thân ({@link #sized}), nên {@code pack()} luôn co giãn theo nội dung.
 */
abstract class UserDialogBase extends FormDialog {
    private final int width;

    UserDialogBase(Component parent, String title, String subtitle, int width) {
        super(parent, title, subtitle);
        this.width = width;
        setBodyWidth(width);
    }

    @Override public void addNotify() {
        super.addNotify();
        Container c = getContentPane();
        if (c instanceof JComponent j) j.setPreferredSize(null);
    }

    /** Bọc thân dialog để chiều rộng ưu tiên không nhỏ hơn bodyWidth - lề. */
    protected JPanel sized(LayoutManager lm) {
        int min = width - 42;
        JPanel p = new JPanel(lm) {
            @Override public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                return new Dimension(Math.max(d.width, min), d.height);
            }
        };
        p.setOpaque(false);
        return p;
    }
}
