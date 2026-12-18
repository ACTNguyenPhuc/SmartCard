package com.smartresident.ui.screens;

import com.smartresident.cards.service.CardRestoreService;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.recovery.RecoveryRequest;
import com.smartresident.recovery.RecoveryRequestService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.SearchBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Tab "Yêu cầu khôi phục": danh sách (lọc trạng thái + từ khóa, phân trang), chi tiết bên phải và các nút theo quyền/trạng thái:
 * Tạo yêu cầu (RECOVERY_REQUEST) • Phê duyệt / Từ chối (RECOVERY_APPROVE — service buộc người duyệt khác người tạo) • Hủy •
 * Thực hiện khôi phục (RECOVERY_EXECUTE, chỉ khi APPROVED). Nút không đủ quyền bị ẩn; quyền thật luôn ở service.
 */
final class RecoveryRequestPanel extends JPanel {
    private static final int PAGE_SIZE = 8;

    private final RecoveryRequestService service = new RecoveryRequestService();
    private final CardRestoreService restore = new CardRestoreService();

    private final SearchBar search = new SearchBar("Tìm kiếm", "Mã yêu cầu, số thẻ, cư dân…");
    private final DataTable table = new DataTable("Mã yêu cầu", "Số thẻ", "Cư dân", "Lý do", "Trạng thái", "Người yêu cầu", "Thời điểm");
    private final StateView state = new StateView(table);
    private final PaginationBar pager = new PaginationBar().unit("yêu cầu");
    private final JPanel detail = CardUi.column();

    private final JButton btnCreate = Buttons.primary("Tạo yêu cầu", "plus");
    private final JButton btnApprove = Buttons.primary("Phê duyệt", "check");
    private final JButton btnReject = Buttons.secondary("Từ chối", "xmark");
    private final JButton btnCancel = Buttons.secondary("Hủy yêu cầu", "ban");
    private final JButton btnExecute = Buttons.danger("Thực hiện khôi phục", "rotate-left");

    private JComboBox<String> statusFilter;
    private List<RecoveryRequest> rows = new ArrayList<>();
    private RecoveryRequest selected;
    private int page = 1;
    private boolean applying, busy;
    private long seq;

    RecoveryRequestPanel() {
        super(new BorderLayout(0, 16));
        setOpaque(false);
        statusFilter = search.addFilter("Trạng thái", RecoveryDialogs.statuses().toArray(new String[0]));
        search.onSearch(s -> { page = 1; load(null); });
        search.onFilterChange(() -> { page = 1; load(null); });

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        if (Guard.can(Permission.RECOVERY_REQUEST)) actions.add(btnCreate);
        if (Guard.can(Permission.RECOVERY_APPROVE)) { actions.add(btnApprove); actions.add(btnReject); }
        actions.add(btnCancel);
        if (Guard.can(Permission.RECOVERY_EXECUTE)) actions.add(btnExecute);
        JPanel top = new JPanel(new BorderLayout(0, 12));
        top.setOpaque(false);
        top.add(search, BorderLayout.NORTH);
        top.add(actions, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);

        table.columnWidths(110, 100, 150, 200, 110, 110, 130);
        table.statusColumns(4);
        table.setEmptyText("Chưa có yêu cầu khôi phục nào");
        table.onSelect(r -> {
            if (applying) return;
            int mi = table.selectedModelRow();
            select(mi >= 0 && mi < rows.size() ? rows.get(mi) : null);
        });
        JPanel left = new JPanel(new BorderLayout(0, 12));
        left.setOpaque(false);
        left.add(state, BorderLayout.CENTER);
        pager.onPage(p -> { page = p; load(null); });
        left.add(pager, BorderLayout.SOUTH);

        JPanel side = Panels.card(new BorderLayout(), 16);
        side.setPreferredSize(new Dimension(340, 100));
        JScrollPane sp = new JScrollPane(detail, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        side.add(sp, BorderLayout.CENTER);

        JPanel center = new JPanel(new BorderLayout(16, 0));
        center.setOpaque(false);
        center.add(left, BorderLayout.CENTER);
        center.add(side, BorderLayout.EAST);
        add(center, BorderLayout.CENTER);

        btnCreate.addActionListener(e -> doCreate());
        btnApprove.addActionListener(e -> doApprove());
        btnReject.addActionListener(e -> doReject());
        btnCancel.addActionListener(e -> doCancel());
        btnExecute.addActionListener(e -> doExecute());
        renderDetail();
        updateButtons();
    }

    void reload() { load(selected == null ? null : selected.id().toString()); }

    // ------------------------------------------------------------------ nạp dữ liệu
    private void load(String keepId) {
        final long my = ++seq;
        state.showLoading();
        final String kw = search.text();
        final String st = statusFilter.getSelectedIndex() <= 0 ? null : (String) statusFilter.getSelectedItem();
        final int pg = page;
        Async.run(() -> service.list(st, kw, pg, PAGE_SIZE), (Page<RecoveryRequest> p) -> {
            if (my != seq) return;
            rows = new ArrayList<>(p.items());
            applying = true;
            try {
                List<Object[]> data = new ArrayList<>();
                for (RecoveryRequest r : rows) {
                    data.add(new Object[]{r.code(), r.cardNumber(), r.residentName() + " (" + r.residentCode() + ")", r.reason(),
                            r.expired() ? "EXPIRED" : r.status(), nz(r.requestedByName()), CardUi.dateTime(r.requestedAt())});
                }
                table.setRows(data);
                RecoveryRequest keep = null;
                if (keepId != null) {
                    for (int i = 0; i < rows.size(); i++) {
                        if (rows.get(i).id().toString().equals(keepId)) {
                            keep = rows.get(i);
                            table.table().setRowSelectionInterval(i, i);
                        }
                    }
                }
                selected = keep;
            } finally {
                applying = false;
            }
            pager.update(p.page(), p.pageSize(), p.total());
            if (rows.isEmpty()) state.showEmpty("inbox", "Chưa có yêu cầu khôi phục nào", null, null);
            else state.showContent();
            renderDetail();
            updateButtons();
        }, e -> { if (my == seq) state.showError(e, () -> load(keepId)); });
    }

    private static String nz(String s) { return s == null || s.isBlank() ? "—" : s; }

    private void select(RecoveryRequest r) {
        selected = r;
        renderDetail();
        updateButtons();
    }

    // ------------------------------------------------------------------ nút
    private void updateButtons() {
        RecoveryRequest r = selected;
        boolean has = r != null && !busy;
        boolean live = has && !r.expired();
        btnCreate.setEnabled(!busy);
        btnApprove.setEnabled(live && "REQUESTED".equals(r.status()));
        btnReject.setEnabled(live && "REQUESTED".equals(r.status()));
        btnCancel.setEnabled(has && r.isOpen());
        btnExecute.setEnabled(live && "APPROVED".equals(r.status()));
        btnApprove.setToolTipText(r != null && isMine(r) ? "Bạn là người tạo yêu cầu này: hệ thống sẽ từ chối (phân tách trách nhiệm)" : null);
        btnCancel.setVisible(Guard.can(Permission.RECOVERY_REQUEST) || Guard.can(Permission.RECOVERY_APPROVE));
    }

    private static boolean isMine(RecoveryRequest r) {
        Session s = Session.current();
        return s != null && s.userId().equals(r.requestedBy());
    }

    private void doCreate() {
        new RecoveryDialogs.CreateRequestDialog(this, service, created -> {
            Toaster.success(this, "Đã tạo yêu cầu " + created.code() + " — chờ ADMIN khác phê duyệt.");
            page = 1;
            search.reset();
            load(created.id().toString());
        }).showDialog();
    }

    private void doApprove() {
        RecoveryRequest r = selected;
        if (r == null) return;
        String note = RecoveryDialogs.prompt(this, "Phê duyệt yêu cầu khôi phục", RecoveryDialogs.summary(r),
                "Phê duyệt cho phép ADMIN thực hiện khôi phục Master Key sang thẻ mới. Người phê duyệt phải KHÁC người tạo yêu cầu "
                        + "(" + nz(r.requestedByName()) + ").", Theme.Tone.INFO, "Ghi chú phê duyệt (tùy chọn)", "Đã đối chiếu CCCD với hồ sơ…", false, "Phê duyệt", false);
        if (note == null) return;
        run("Đang phê duyệt…", () -> service.approve(r.id(), note), upd -> Toaster.success(this, "Đã phê duyệt yêu cầu " + upd.code() + "."));
    }

    private void doReject() {
        RecoveryRequest r = selected;
        if (r == null) return;
        String why = RecoveryDialogs.prompt(this, "Từ chối yêu cầu khôi phục", RecoveryDialogs.summary(r), null, null,
                "Lý do từ chối", "Không xác minh được danh tính…", true, "Từ chối", true);
        if (why == null) return;
        run("Đang từ chối…", () -> service.reject(r.id(), why), upd -> Toaster.success(this, "Đã từ chối yêu cầu " + upd.code() + "."));
    }

    private void doCancel() {
        RecoveryRequest r = selected;
        if (r == null) return;
        String why = RecoveryDialogs.prompt(this, "Hủy yêu cầu khôi phục", RecoveryDialogs.summary(r), null, null,
                "Lý do hủy", "Cư dân tìm thấy thẻ…", true, "Hủy yêu cầu", true);
        if (why == null) return;
        run("Đang hủy…", () -> service.cancel(r.id(), why), upd -> Toaster.success(this, "Đã hủy yêu cầu " + upd.code() + "."));
    }

    private void doExecute() {
        RecoveryRequest r = selected;
        if (r == null) return;
        RecoveryRestoreDialog d = new RecoveryRestoreDialog(this, restore, r, res -> { });
        d.showDialog();
        if (d.isSucceeded()) Toaster.success(this, "Đã khôi phục thẻ " + r.cardNumber() + " sang thẻ mới.");
        load(r.id().toString());
    }

    private void run(String busyText, java.util.concurrent.Callable<RecoveryRequest> work, java.util.function.Consumer<RecoveryRequest> ok) {
        busy = true;
        updateButtons();
        Async.run(work, upd -> {
            busy = false;
            ok.accept(upd);
            load(upd.id().toString());
        }, e -> {
            busy = false;
            updateButtons();
            if (e.code() == ErrorCode.SEPARATION_OF_DUTIES) {
                Dialogs.error(this, "Không được tự phê duyệt", e.getMessage()
                        + " Hãy nhờ một quản trị viên khác (không phải người tạo yêu cầu) thực hiện.");
            } else {
                Dialogs.error(this, e);
            }
            load(selected == null ? null : selected.id().toString());
        });
    }

    // ------------------------------------------------------------------ chi tiết
    private void renderDetail() {
        detail.removeAll();
        RecoveryRequest r = selected;
        JComponent title = Panels.section("Chi tiết yêu cầu");
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        detail.add(title);
        if (r == null) {
            detail.add(Box.createVerticalStrut(8));
            JLabel l = new JLabel(Html.wrap("Chọn một yêu cầu để xem chi tiết.", 280));
            l.setFont(Theme.FONT_BODY);
            l.setForeground(Theme.TEXT_SECONDARY);
            l.setAlignmentX(Component.LEFT_ALIGNMENT);
            detail.add(l);
        } else {
            kv("Mã yêu cầu", r.code());
            kv("Trạng thái", r.expired() ? r.status() + " — ĐÃ HẾT HẠN" : r.status());
            kv("Thẻ", r.cardNumber());
            kv("Cư dân", r.residentName() + " (" + r.residentCode() + ")");
            kv("Lý do", r.reason());
            kv("Xác minh danh tính", (r.identityVerified() ? "Đã xác minh • " : "Chưa • ") + nz(r.identityNote()));
            kv("Người yêu cầu", nz(r.requestedByName()) + " • " + CardUi.dateTime(r.requestedAt()));
            kv("Hết hạn", CardUi.dateTime(r.expiresAt()));
            if (r.approvedBy() != null) kv("Phê duyệt", nz(r.approvedByName()) + " • " + CardUi.dateTime(r.approvedAt()) + (r.approveNote() == null ? "" : "\n" + r.approveNote()));
            if (r.rejectReason() != null) kv("Lý do từ chối", r.rejectReason());
            if (r.cancelReason() != null) kv("Lý do hủy", r.cancelReason());
            if (r.executedBy() != null) kv("Thực hiện", CardUi.dateTime(r.executedAt()));
            if (isMine(r) && "REQUESTED".equals(r.status()) && Guard.can(Permission.RECOVERY_APPROVE)) {
                detail.add(Box.createVerticalStrut(12));
                Banner b = new Banner(Theme.Tone.WARNING, "Bạn là người tạo yêu cầu này nên không thể tự phê duyệt hay từ chối.", 270);
                b.setAlignmentX(Component.LEFT_ALIGNMENT);
                detail.add(b);
            }
        }
        detail.revalidate();
        detail.repaint();
    }

    private void kv(String k, String v) {
        detail.add(CardUi.fieldLabel(k));
        detail.add(CardUi.fieldValue(v, 280));
    }

}
