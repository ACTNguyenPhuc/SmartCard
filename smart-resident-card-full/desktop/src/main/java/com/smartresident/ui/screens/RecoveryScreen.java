package com.smartresident.ui.screens;

import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.shell.ScreenPanel;

import javax.swing.*;
import java.awt.*;

/**
 * "Khôi phục thẻ" (RECOVERY_REQUEST): quy trình mất thẻ có kiểm soát — nhân viên tạo yêu cầu kèm xác minh danh tính, ADMIN khác phê duyệt,
 * ADMIN thực hiện khôi phục Master Key sang thẻ mới bằng khóa Recovery. Tab "Khóa Recovery" (RECOVERY_KEY_MANAGE) quản lý vòng đời khóa.
 * Xem docs/KEY_MANAGEMENT.md mục 5-6.
 */
public class RecoveryScreen extends ScreenPanel {
    private final JTabbedPane tabs = new JTabbedPane();
    private final RecoveryRequestPanel requests = new RecoveryRequestPanel();
    private RecoveryKeyPanel keys;

    public RecoveryScreen() {
        setLayout(new BorderLayout());
        CardUi.styleTabs(tabs);
        tabs.addTab("Yêu cầu khôi phục", pad(requests));
        if (Guard.can(Permission.RECOVERY_KEY_MANAGE)) {
            keys = new RecoveryKeyPanel();
            tabs.addTab("Khóa Recovery", pad(keys));
        }
        tabs.addChangeListener(e -> { if (keys != null && tabs.getSelectedIndex() == 1) keys.reload(); });
        add(tabs, BorderLayout.CENTER);
    }

    @Override public String title() { return "Khôi phục thẻ"; }

    @Override public void onShow() {
        requests.reload();
        if (keys != null && tabs.getSelectedIndex() == 1) keys.reload();
    }

    private static JComponent pad(JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        p.add(c, BorderLayout.CENTER);
        return p;
    }
}
