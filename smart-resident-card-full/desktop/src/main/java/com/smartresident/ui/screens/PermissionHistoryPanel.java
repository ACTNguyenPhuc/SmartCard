package com.smartresident.ui.screens;

import com.smartresident.admin.PermissionHistoryEntry;
import com.smartresident.admin.PermissionService;
import com.smartresident.db.Page;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Tab "Lịch sử phân quyền": mọi lần cấp / thu hồi / khôi phục mặc định quyền của vai trò (bất biến), mới nhất trước. */
final class PermissionHistoryPanel extends JPanel {
    private static final int PAGE_SIZE = 15;
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    private final PermissionService svc = new PermissionService();
    private final DataTable table = new DataTable("Thời gian", "Người thực hiện", "Vai trò", "Quyền", "Thay đổi", "Lý do");
    private final PaginationBar pager = new PaginationBar().unit("thay đổi");
    private final JPanel body = new JPanel(new BorderLayout(0, 12));
    private final StateView state = new StateView(body);
    private int seq, page = 1;

    PermissionHistoryPanel() {
        super(new BorderLayout());
        setOpaque(false);
        body.setOpaque(false);
        table.statusColumns(4);
        table.columnWidths(140, 110, 100, 200, 130, 220);
        table.table().setPreferredScrollableViewportSize(new Dimension(700, 10 * (Theme.ROW_HEIGHT + 1)));
        pager.onPage(this::load);
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(table, BorderLayout.NORTH);
        body.add(top, BorderLayout.CENTER);
        body.add(pager, BorderLayout.SOUTH);
        add(state, BorderLayout.CENTER);
    }

    void reload() { load(page); }

    private void load(int pg) {
        int my = ++seq;
        state.showLoading();
        Async.run(() -> svc.history(pg, PAGE_SIZE), (Page<PermissionHistoryEntry> p) -> {
            if (my != seq) return;
            page = p.page();
            if (p.items().isEmpty() && p.total() == 0) {
                state.showEmpty("clock-rotate-left", "Chưa có chỉnh sửa phân quyền nào. Mặc định đang được áp dụng.", null, null);
                return;
            }
            List<Object[]> rows = new ArrayList<>();
            for (PermissionHistoryEntry e : p.items()) {
                rows.add(new Object[]{e.eventTime() == null ? "—" : FMT.format(e.eventTime()), e.actorUsername() == null ? "—" : e.actorUsername(),
                        e.roleCode(), e.permissionCode(), label(e), e.reason() == null ? "—" : e.reason()});
            }
            table.setRows(rows);
            pager.update(page, PAGE_SIZE, p.total());
            state.showContent();
        }, e -> { if (my == seq) state.showError(e, () -> load(pg)); });
    }

    private static String label(PermissionHistoryEntry e) {
        if (e.isReset()) return e.isGrant() ? "RESET +CẤP" : "RESET -THU HỒI";
        return e.isGrant() ? "CẤP" : "THU HỒI";
    }
}
