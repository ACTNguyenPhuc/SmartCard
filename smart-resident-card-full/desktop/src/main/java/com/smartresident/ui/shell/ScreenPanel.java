package com.smartresident.ui.shell;

import javax.swing.*;
import java.awt.*;

/**
 * Lớp cơ sở của mọi màn hình nghiệp vụ (com.smartresident.ui.screens.*). Shell nạp bằng reflection (ctor không tham số).
 * {@link #onShow()} được gọi MỖI LẦN chuyển vào màn hình (nạp lại dữ liệu, dùng Async).
 */
public abstract class ScreenPanel extends JPanel {
    protected ScreenPanel() {
        super(new BorderLayout());
        setOpaque(false);
    }

    /** Tiêu đề hiển thị ở Topbar. */
    public abstract String title();

    /** Gọi mỗi lần vào màn hình. */
    public void onShow() {}
}
