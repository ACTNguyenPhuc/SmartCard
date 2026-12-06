package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.parcel.service.ParcelService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.servicereq.model.RequestCategory;
import com.smartresident.servicereq.model.RequestDetail;
import com.smartresident.servicereq.model.RequestFilter;
import com.smartresident.servicereq.model.RequestHistoryEntry;
import com.smartresident.servicereq.model.RequestPriority;
import com.smartresident.servicereq.model.RequestRow;
import com.smartresident.servicereq.model.RequestStatus;
import com.smartresident.servicereq.model.StaffOption;
import com.smartresident.servicereq.service.ServiceRequestService;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.SearchBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Stepper;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * UI-11 Yêu cầu dịch vụ (FR-23). Trái: lọc (từ khóa, trạng thái, ưu tiên, loại, người phụ trách) + bảng + phân trang.
 * Phải: chi tiết, tiến trình NEW → ASSIGNED → IN_PROGRESS → RESOLVED → CLOSED, nút hành động chỉ hiện khi chuyển hợp lệ và đủ quyền
 * (Phân công: SERVICE_REQUEST_ASSIGN; đổi trạng thái: SERVICE_REQUEST_UPDATE), lịch sử xử lý bất biến.
 */
public class ServiceRequestScreen extends ScreenPanel {
    static final int PAGE_SIZE = 10;
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final String ALL = "Tất cả";
    private static final String[] STATUSES = {"NEW", "ASSIGNED", "IN_PROGRESS", "RESOLVED", "CLOSED"};
    private static final String[] STEP_LABELS = {"Mới", "Giao việc", "Xử lý", "Đã xử lý", "Đóng"};

    private final ServiceRequestService svc = new ServiceRequestService();
    private final ParcelService lookup = new ParcelService();

    private final SearchBar search = new SearchBar("Tìm kiếm", "Mã yêu cầu, căn hộ, tiêu đề…");
    private final JComboBox<String> statusBox, priorityBox, categoryBox;
    private JComboBox<String> assigneeBox;
    private final DataTable table = new DataTable("Mã", "Cư dân", "Loại", "Tiêu đề", "Ưu tiên", "Trạng thái", "Phụ trách", "Tạo lúc");
    private final StateView state = new StateView(table);
    private final PaginationBar pager = new PaginationBar().unit("yêu cầu");
    private final ParcelScrollPanel detailBody = new ParcelScrollPanel();
    private final StateView detailState;

    private final Map<String, RequestRow> byCode = new HashMap<>();
    private List<RequestRow> rows = List.of();
    private List<StaffOption> staff = List.of();
    private int page = 1, loadSeq, detailSeq;
    private boolean suppressSelect, adjustingFilters;
    private UUID selectedId;

    public ServiceRequestScreen() {
        setLayout(new BorderLayout(0, Theme.SP_L));

        search.field().setPreferredSize(new Dimension(210, Theme.CONTROL_HEIGHT));
        statusBox = filter("Trạng thái", 140, ALL, STATUSES);
        String[] pr = new String[RequestPriority.values().length];
        for (RequestPriority p : RequestPriority.values()) pr[p.ordinal()] = p.label();
        priorityBox = filter("Ưu tiên", 130, ALL, pr);
        List<String> cats = new ArrayList<>();
        for (String c : RequestCategory.suggestions()) cats.add(RequestCategory.label(c));
        categoryBox = filter("Loại", 120, ALL, cats.toArray(new String[0]));
        if (Guard.can(Permission.SERVICE_REQUEST_ASSIGN)) assigneeBox = filter("Phụ trách", 150, ALL);
        search.onSearch(q -> { page = 1; reload(); });
        search.onFilterChange(() -> { if (!adjustingFilters) { page = 1; reload(); } });
        if (Guard.can(Permission.SERVICE_REQUEST_CREATE)) {
            JButton create = Buttons.primary("+ Tạo yêu cầu");
            create.addActionListener(e -> openCreate());
            search.addTrailing(create);
        }
        add(search, BorderLayout.NORTH);

        table.statusColumns(5).columnWidths(76, 96, 70, 100, 112, 122, 84, 90);
        ParcelScreen.minWidths(table, 74, 70, 56, 70, 112, 120, 70, 84);
        table.setEmptyText("Không có yêu cầu dịch vụ");
        table.onSelect(this::onRowSelected);
        JPanel left = new JPanel(new BorderLayout(0, Theme.SP_L));
        left.setOpaque(false);
        left.add(state, BorderLayout.CENTER);
        pager.onPage(p -> { page = p; reload(); });
        left.add(pager, BorderLayout.SOUTH);
        add(left, BorderLayout.CENTER);

        JPanel right = Panels.card(new BorderLayout(), Theme.SP_L);
        right.setPreferredSize(new Dimension(340, 10));
        detailState = new StateView(detailBody.wrap());
        right.add(detailState, BorderLayout.CENTER);
        add(right, BorderLayout.EAST);
        detailState.showEmpty("headset", "Chọn một yêu cầu để xem chi tiết và xử lý.", null, null);
        state.showLoading();
    }

    private JComboBox<String> filter(String label, int width, String first, String... more) {
        String[] items = new String[more.length + 1];
        items[0] = first;
        System.arraycopy(more, 0, items, 1, more.length);
        JComboBox<String> cb = search.addFilter(label, items);
        cb.setPreferredSize(new Dimension(width, Theme.CONTROL_HEIGHT));
        return cb;
    }

    @Override public String title() { return "Yêu cầu dịch vụ"; }

    @Override public void onShow() {
        reload();
        if (assigneeBox != null) loadStaffFilter();
    }

    static String fmt(LocalDateTime t) { return t == null ? "—" : SHORT.format(t); }

    static String fmtFull(LocalDateTime t) { return t == null ? "—" : FULL.format(t); }

    // ================================================================== danh sách

    private void loadStaffFilter() {
        Async.run(svc::staffForAssignment, list -> {
            if (list.equals(staff)) return;
            staff = list;
            Object keep = assigneeBox.getSelectedItem();
            adjustingFilters = true;
            try {
                assigneeBox.removeAllItems();
                assigneeBox.addItem(ALL);
                for (StaffOption s : staff) assigneeBox.addItem(s.fullName());
                assigneeBox.setSelectedItem(keep);
                if (assigneeBox.getSelectedIndex() < 0) assigneeBox.setSelectedIndex(0);
            } finally { adjustingFilters = false; }
        }, e -> { /* bộ lọc người phụ trách chỉ là phụ trợ */ });
    }

    private RequestFilter currentFilter() {
        String st = statusBox.getSelectedIndex() <= 0 ? null : STATUSES[statusBox.getSelectedIndex() - 1];
        String pr = priorityBox.getSelectedIndex() <= 0 ? null : RequestPriority.values()[priorityBox.getSelectedIndex() - 1].name();
        String cat = categoryBox.getSelectedIndex() <= 0 ? null : RequestCategory.suggestions().get(categoryBox.getSelectedIndex() - 1);
        UUID who = null;
        if (assigneeBox != null && assigneeBox.getSelectedIndex() > 0 && assigneeBox.getSelectedIndex() - 1 < staff.size()) {
            who = staff.get(assigneeBox.getSelectedIndex() - 1).userId();
        }
        String kw = search.text();
        return new RequestFilter(st, pr, cat, who, kw.isEmpty() ? null : kw);
    }

    private void reload() {
        final int my = ++loadSeq;
        state.showLoading("Đang tải danh sách yêu cầu…");
        final RequestFilter f = currentFilter();
        final int pg = page;
        final boolean unfiltered = f.status() == null && f.priority() == null && f.category() == null && f.assigneeId() == null && f.keyword() == null;
        Async.run(() -> svc.search(f, pg, PAGE_SIZE),
                p -> { if (my == loadSeq) showPage(p, unfiltered); },
                e -> { if (my == loadSeq) state.showError(e, this::reload); });
    }

    private void showPage(Page<RequestRow> p, boolean unfiltered) {
        rows = p.items();
        byCode.clear();
        for (RequestRow r : rows) byCode.put(r.requestCode(), r);
        if (p.total() == 0) {
            pager.update(1, PAGE_SIZE, 0);
            if (unfiltered && Guard.can(Permission.SERVICE_REQUEST_CREATE)) {
                state.showEmpty("headset", "Chưa có yêu cầu dịch vụ nào.", "Tạo yêu cầu", this::openCreate);
            } else {
                state.showEmpty("headset", unfiltered ? "Chưa có yêu cầu dịch vụ nào." : "Không tìm thấy yêu cầu phù hợp với bộ lọc.", null, null);
            }
            return;
        }
        suppressSelect = true;
        try {
            List<Object[]> data = new ArrayList<>();
            for (RequestRow r : rows) {
                data.add(new Object[]{r.requestCode(), r.residentName(),
                        RequestCategory.label(r.category()), r.title(), priorityLabel(r.priority()), r.status(),
                        r.assignedToName() != null && !r.assignedToName().isBlank() ? r.assignedToName() : r.assignedDept(), fmt(r.createdAt())});
            }
            table.setRows(data);
            table.table().getColumnModel().getColumn(4).setCellRenderer(new PriorityRenderer());
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).requestId().equals(selectedId)) {
                    int v = table.table().convertRowIndexToView(i);
                    table.table().setRowSelectionInterval(v, v);
                }
            }
        } finally { suppressSelect = false; }
        pager.update(p.page(), p.pageSize(), p.total());
        state.showContent();
        if (selectedId != null) loadDetail(selectedId, false);
    }

    private static String priorityLabel(String code) {
        try { return RequestPriority.parse(code).label(); } catch (RuntimeException e) { return code; }
    }

    private static Theme.Tone priorityTone(String label) {
        for (RequestPriority p : RequestPriority.values()) {
            if (p.label().equals(label)) {
                switch (p) {
                    case URGENT: return Theme.Tone.DANGER;
                    case HIGH: return Theme.Tone.WARNING;
                    case NORMAL: return Theme.Tone.INFO;
                    default: return Theme.Tone.NEUTRAL;
                }
            }
        }
        return Theme.Tone.NEUTRAL;
    }

    /** Cột "Ưu tiên": badge theo mức (DataTable chỉ hỗ trợ badge theo mã trạng thái nên vẽ riêng). */
    private static final class PriorityRenderer implements TableCellRenderer {
        private final JPanel panel = new JPanel(new GridBagLayout());

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            panel.removeAll();
            panel.setOpaque(true);
            panel.setBackground(sel ? Theme.TABLE_SELECTION : row % 2 == 1 ? Theme.TABLE_ZEBRA : Theme.SURFACE);
            panel.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            GridBagConstraints gc = new GridBagConstraints();
            gc.anchor = GridBagConstraints.WEST;
            gc.weightx = 1;
            String s = v == null ? "" : v.toString();
            panel.add(s.isEmpty() ? Theme.label("—", Theme.FONT_BODY, Theme.TEXT_SECONDARY) : new StatusBadge(s, priorityTone(s)), gc);
            return panel;
        }
    }

    private void onRowSelected(Object[] row) {
        if (suppressSelect) return;
        if (row == null) {
            selectedId = null;
            detailState.showEmpty("headset", "Chọn một yêu cầu để xem chi tiết và xử lý.", null, null);
            return;
        }
        RequestRow r = byCode.get(String.valueOf(row[0]));
        if (r == null) return;
        selectedId = r.requestId();
        loadDetail(r.requestId(), true);
    }

    // ================================================================== chi tiết

    private void loadDetail(UUID id, boolean spinner) {
        final int my = ++detailSeq;
        if (spinner) detailState.showLoading("Đang tải chi tiết…");
        Async.run(() -> svc.detail(id), d -> { if (my == detailSeq) renderDetail(d); },
                e -> { if (my == detailSeq) detailState.showError(e, () -> loadDetail(id, true)); });
    }

    private void renderDetail(RequestDetail d) {
        RequestRow r = d.request();
        RequestStatus st = RequestStatus.parse(r.status());
        detailBody.removeAll();

        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        head.add(Theme.label(r.requestCode(), Theme.FONT_SECTION, Theme.TEXT), BorderLayout.WEST);
        JPanel bw = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bw.setOpaque(false);
        bw.add(StatusBadge.of(r.status()));
        head.add(bw, BorderLayout.EAST);
        put(head, 0);
        JLabel title = new JLabel(Html.wrap(r.title(), 280));
        title.setFont(Theme.font(14, Font.BOLD));
        title.setForeground(Theme.TEXT);
        put(title, 6);

        put(kv("Cư dân", (r.residentName() == null ? "—" : r.residentName()) + (r.residentCode() == null ? "" : " (" + r.residentCode() + ")")), 12);
        put(kv("Căn hộ", r.apartmentCode() == null ? "—" : r.apartmentCode()), 8);
        JPanel two = new JPanel(new GridLayout(1, 2, 12, 0));
        two.setOpaque(false);
        two.add(kv("Loại", RequestCategory.label(r.category())));
        JPanel pb = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        pb.setOpaque(false);
        pb.add(new StatusBadge(priorityLabel(r.priority()), priorityTone(priorityLabel(r.priority()))));
        two.add(kvComp("Ưu tiên", pb));
        put(two, 8);
        put(kv("Người phụ trách", r.assigneeLabel()), 8);
        put(kv("Tạo lúc", fmtFull(r.createdAt()) + (d.createdByName() == null ? "" : " • " + d.createdByName())), 8);
        if (d.description() != null && !d.description().isBlank()) put(kv("Mô tả", d.description()), 8);

        // tiến trình trạng thái
        put(sectionTitle("Tiến trình xử lý"), 14);
        Stepper stepper = new Stepper(false, STEP_LABELS);
        stepper.setCurrent(st == RequestStatus.CLOSED ? STATUSES.length : st.ordinal());
        stepper.setPreferredSize(new Dimension(290, 58));
        stepper.setMaximumSize(new Dimension(290, 58));
        put(stepper, 8);
        put(Theme.label("Hiện tại: " + st.name() + " — " + st.label(), Theme.FONT_BODY, Theme.TEXT_SECONDARY), 2);

        // nút hành động: chỉ khi chuyển hợp lệ + đủ quyền
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        boolean canUpdate = Guard.can(Permission.SERVICE_REQUEST_UPDATE), canAssign = Guard.can(Permission.SERVICE_REQUEST_ASSIGN);
        if (st == RequestStatus.NEW && canAssign) actions.add(action(Buttons.primary("Phân công", "user-plus"), () -> openAssign(r)));
        if (st == RequestStatus.ASSIGNED && canUpdate) actions.add(action(Buttons.primary("Bắt đầu xử lý", "wrench"), () -> openStatus(r, RequestStatus.IN_PROGRESS)));
        if (st == RequestStatus.IN_PROGRESS && canUpdate) actions.add(action(Buttons.primary("Hoàn tất", "circle-check"), () -> openStatus(r, RequestStatus.RESOLVED)));
        if (st == RequestStatus.RESOLVED && canUpdate) {
            actions.add(action(Buttons.primary("Đóng yêu cầu", "check"), () -> openStatus(r, RequestStatus.CLOSED)));
            actions.add(action(Buttons.secondary("Mở lại", "rotate-left"), () -> openStatus(r, RequestStatus.IN_PROGRESS)));
        }
        if ((st == RequestStatus.ASSIGNED || st == RequestStatus.IN_PROGRESS) && canAssign) {
            actions.add(action(Buttons.secondary("Đổi phụ trách", "user-gear"), () -> openAssign(r)));
        }
        if (actions.getComponentCount() > 0) {
            put(actions, 12);
        } else {
            String why = st == RequestStatus.CLOSED ? "Yêu cầu đã đóng, không còn thao tác."
                    : st == RequestStatus.NEW ? "Chờ người có quyền phân công xử lý." : "Bạn không có quyền cập nhật yêu cầu này.";
            put(Theme.label(why, Theme.FONT_BODY, Theme.TEXT_SECONDARY), 10);
        }

        // lịch sử
        put(sectionTitle("Lịch sử xử lý (" + d.history().size() + ")"), 16);
        for (RequestHistoryEntry h : d.history()) put(historyEntry(h), 8);
        put(Theme.label("Lịch sử xử lý không thể sửa hoặc xóa.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY), 10);

        detailBody.add(Box.createVerticalGlue());
        detailBody.revalidate();
        detailBody.repaint();
        detailState.showContent();
    }

    private static JButton action(JButton b, Runnable r) {
        b.addActionListener(e -> r.run());
        return b;
    }

    private void put(JComponent c, int gapBefore) {
        if (gapBefore > 0 && detailBody.getComponentCount() > 0) detailBody.add(Box.createVerticalStrut(gapBefore));
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        detailBody.add(c);
    }

    private static JComponent sectionTitle(String t) {
        JLabel l = Theme.label(t, Theme.font(13, Font.BOLD), Theme.TEXT);
        l.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(10, 0, 0, 0)));
        return l;
    }

    private static JComponent kv(String label, String value) {
        JLabel v = new JLabel(Html.wrap(value, 280));
        v.setFont(Theme.FONT_LABEL);
        v.setForeground(Theme.TEXT);
        return kvComp(label, v);
    }

    private static JComponent kvComp(String label, JComponent value) {
        JPanel c = new JPanel();
        c.setOpaque(false);
        c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
        JLabel l = Theme.label(label, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        value.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.add(l);
        c.add(Box.createVerticalStrut(2));
        c.add(value);
        return c;
    }

    private static JComponent historyEntry(RequestHistoryEntry h) {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(Theme.BG);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.BORDER),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        JPanel line = new JPanel(new BorderLayout(8, 0));
        line.setOpaque(false);
        JPanel badges = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        badges.setOpaque(false);
        if (h.fromStatus() != null && !h.fromStatus().equals(h.toStatus())) {
            badges.add(StatusBadge.of(h.fromStatus()));
            badges.add(Theme.label("→", Theme.FONT_BODY, Theme.TEXT_SECONDARY));
        }
        badges.add(StatusBadge.of(h.toStatus()));
        line.add(badges, BorderLayout.WEST);
        line.add(Theme.label(fmt(h.changedAt()), Theme.FONT_SMALL, Theme.TEXT_SECONDARY), BorderLayout.EAST);
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(line);
        String text = (h.note() == null || h.note().isBlank() ? "" : h.note() + "\n")
                + (h.changedByName() == null ? "" : "Bởi " + h.changedByName());
        if (!text.isBlank()) {
            box.add(Box.createVerticalStrut(6));
            JLabel t = new JLabel(Html.wrap(text, 250));
            t.setFont(Theme.FONT_BODY);
            t.setForeground(Theme.TEXT);
            t.setAlignmentX(Component.LEFT_ALIGNMENT);
            box.add(t);
        }
        return box;
    }

    // ================================================================== thao tác

    private void openCreate() {
        ServiceRequestDialogs.CreateDialog d = new ServiceRequestDialogs.CreateDialog(this, svc, lookup);
        if (d.showDialog()) {
            RequestRow r = d.result();
            Toaster.success(this, "Đã tạo yêu cầu " + (r == null ? "" : r.requestCode()) + ".");
            if (r != null) selectedId = r.requestId();
            page = 1;
            reload();
        }
    }

    private void openAssign(RequestRow r) {
        Async.run(this, svc::staffForAssignment, list -> {
            staff = list;
            ServiceRequestDialogs.AssignDialog d = new ServiceRequestDialogs.AssignDialog(this, svc, r, list);
            if (d.showDialog()) {
                Toaster.success(this, "Đã phân công " + r.requestCode() + ".");
                selectedId = r.requestId();
                reload();
            }
        });
    }

    private void openStatus(RequestRow r, RequestStatus to) {
        ServiceRequestDialogs.StatusDialog d = new ServiceRequestDialogs.StatusDialog(this, svc, r, to);
        if (d.showDialog()) {
            Toaster.success(this, r.requestCode() + " → " + to.name() + ".");
            selectedId = r.requestId();
            reload();
        }
    }

    // ================================================================== ảnh chụp / demo (DemoMain: tên#biến-thể)

    /**
     * tools/demo.sh --screens "ServiceRequest#biến-thể": detail (yêu cầu NEW) | detail-progress | detail-resolved | create |
     * assign | reopen. Trả dialog đã prepare() hoặc null.
     */
    public Object shotVariant(String variant) {
        switch (variant) {
            case "detail": selectFirst("NEW"); return null;
            case "detail-progress": selectFirst("IN_PROGRESS"); return null;
            case "detail-resolved": selectFirst("RESOLVED"); return null;
            case "create": return new ServiceRequestDialogs.CreateDialog(this, svc, lookup).prepare();
            case "assign": {
                RequestRow r = firstWith("NEW");
                return r == null ? null : new ServiceRequestDialogs.AssignDialog(this, svc, r, svc.staffForAssignment()).prepare();
            }
            case "reopen": {
                RequestRow r = firstWith("RESOLVED");
                return r == null ? null : new ServiceRequestDialogs.StatusDialog(this, svc, r, RequestStatus.IN_PROGRESS).prepare();
            }
            default: return null;
        }
    }

    private RequestRow firstWith(String status) {
        for (RequestRow r : rows) if (status.equals(r.status())) return r;
        return null;
    }

    private void selectFirst(String status) {
        for (int i = 0; i < rows.size(); i++) {
            if (status.equals(rows.get(i).status())) {
                int v = table.table().convertRowIndexToView(i);
                table.table().setRowSelectionInterval(v, v);
                return;
            }
        }
    }
}
