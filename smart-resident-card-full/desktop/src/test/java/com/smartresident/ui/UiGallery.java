package com.smartresident.ui;

import com.smartresident.card.CardState;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Role;
import com.smartresident.security.Session;
import com.smartresident.ui.components.*;
import com.smartresident.ui.login.DbConfigDialog;
import com.smartresident.ui.shell.MainFrame;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.ScreenshotUtil;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Trưng bày mọi component. Chạy:
 * <pre>
 *   tools/ui-shot.sh com.smartresident.ui.UiGallery            # mở cửa sổ gallery
 *   tools/ui-shot.sh com.smartresident.ui.UiGallery --png docs/ui-preview   # render PNG rồi thoát
 * </pre>
 */
public final class UiGallery {
    private UiGallery() {}

    public static void main(String[] args) throws Exception {
        String png = null;
        boolean dark = false;
        for (int i = 0; i < args.length; i++) {
            if ("--png".equals(args[i]) && i + 1 < args.length) png = args[++i];
            if ("--dark".equals(args[i])) dark = true;
        }
        final String dir = png;
        final boolean useDark = dark;
        SwingUtilities.invokeAndWait(() -> {
            if (useDark) Theme.setDark(true);
            Theme.applyLookAndFeel();
            Session.start(UUID.randomUUID(), "admin", "Nguyễn Văn A", Role.ADMIN, "QL-01");
            try {
                if (dir != null) { renderAll(new File(dir), useDark ? "dark-" : ""); System.exit(0); }
                else openWindow();
            } catch (Exception e) { e.printStackTrace(); System.exit(1); }
        });
    }

    private static void openWindow() {
        JFrame f = new JFrame("UiGallery");
        f.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        JPanel all = new JPanel();
        all.setLayout(new BoxLayout(all, BoxLayout.Y_AXIS));
        all.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
        all.add(basics());
        all.add(Box.createVerticalStrut(24));
        all.add(forms());
        all.add(Box.createVerticalStrut(24));
        all.add(residents());
        all.add(Box.createVerticalStrut(24));
        all.add(cards());
        JButton dlg = Buttons.primary("Mở các dialog…");
        dlg.addActionListener(e -> {
            Dialogs.pin(f, "Nhập PIN", "Thẻ SRC-000101 • Trần Minh Anh", 2);
            Dialogs.changePin(f);
            Dialogs.reason(f, "Khóa / thu hồi thẻ", "FR-08 • SRC-000087", "Khóa tại cơ sở dữ liệu có hiệu lực ngay.", "Xác nhận khóa", true);
            Dialogs.confirm(f, "Xác nhận hủy booking", "Hủy booking BK-0415 (Phòng sinh hoạt 18:00–20:00)?", true, "Hủy booking", "Giữ lại");
            Dialogs.error(f, new AppException(ErrorCode.DB_CONNECTION_ERROR));
            Toaster.success(f, "Đã lưu cư dân CD-0001");
            new DbConfigDialog(f).showDialog();
        });
        all.add(Box.createVerticalStrut(16));
        all.add(dlg);
        JScrollPane sp = new JScrollPane(all);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        f.setContentPane(sp);
        f.setSize(1200, 800);
        f.setLocationRelativeTo(null);
        f.setVisible(true);
    }

    // ================= render PNG =================
    private static void renderAll(File dir, String prefix) throws Exception {
        ScreenshotUtil.render(basics(), 1100, 0, new File(dir, prefix + "gallery-basics.png"));
        ScreenshotUtil.render(forms(), 1100, 0, new File(dir, prefix + "gallery-forms-states.png"));
        ScreenshotUtil.render(withPadding(residents()), 1146, 0, new File(dir, prefix + "gallery-residents.png"));
        ScreenshotUtil.render(withPadding(cards()), 1146, 0, new File(dir, prefix + "gallery-cards.png"));

        Frame owner = null;
        snap(Dialogs.pinDialog(owner, "Nhập PIN", "Thẻ SRC-000101 • Trần Minh Anh", 2), dir, prefix + "dialog-pin.png");
        snap(Dialogs.changePinDialog(owner), dir, prefix + "dialog-change-pin.png");
        snap(Dialogs.reasonDialog(owner, "Khóa / thu hồi thẻ", "FR-08 • SRC-000087 • Phạm Quốc Bảo",
                "Khóa tại cơ sở dữ liệu có hiệu lực ngay với mọi xác thực online. Key K-02 sẽ bị thu hồi.", "Xác nhận khóa", true), dir, prefix + "dialog-reason.png");
        snap(Dialogs.confirmDialog(owner, "Xác nhận hủy booking", "Hủy booking BK-0415 (Phòng sinh hoạt 18:00–20:00)? Chỗ sẽ được giải phóng ngay. Thao tác được ghi audit.", true, "Hủy booking", "Giữ lại"), dir, prefix + "dialog-confirm.png");
        snap(Dialogs.errorDialog(owner, new AppException(ErrorCode.DB_CONNECTION_ERROR)), dir, prefix + "dialog-error.png");
        snap(Dialogs.infoDialog(owner, "Thông báo", "Đã phát hành thẻ SRC-000101 cho cư dân Trần Minh Anh."), dir, prefix + "dialog-info.png");
        snap(new DbConfigDialog(owner), dir, prefix + "dialog-dbconfig.png");
        snap(residentForm(owner), dir, prefix + "dialog-resident-form.png");
        snap(wizard(owner), dir, prefix + "dialog-wizard.png");

        // shell có dữ liệu & toast
        MainFrame mf = new MainFrame();
        mf.topbar().dbChip().setOnline(true);
        mf.topbar().readerChip().setCardState(CardState.APPLET_SELECTED, "ACS ACR122U");
        Toaster.success(mf, "Đã lưu cư dân CD-0001");
        Toaster.error(mf, "Không kết nối được cơ sở dữ liệu. (Mã tham chiếu: 7F3A91C2)");
        ScreenshotUtil.renderWindow(mf, new File(dir, prefix + "shell-toasts.png"));
        mf.topbar().dispose();
        mf.dispose();
        System.out.println("Đã lưu ảnh vào " + dir.getAbsolutePath());
    }

    private static void snap(FormDialog d, File dir, String name) throws Exception {
        d.prepare();
        ScreenshotUtil.renderWindow(d, new File(dir, name));
        d.dispose();
    }

    private static JComponent withPadding(JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
        p.add(c);
        return p;
    }

    // ================= sections =================
    private static JComponent section(String title, JComponent... parts) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.add(left(Theme.label(title, Theme.FONT_SECTION, Theme.TEXT)));
        p.add(Box.createVerticalStrut(8));
        for (JComponent c : parts) { p.add(left(c)); p.add(Box.createVerticalStrut(12)); }
        return p;
    }

    private static JComponent left(JComponent c) { c.setAlignmentX(Component.LEFT_ALIGNMENT); return c; }

    private static JPanel row(JComponent... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        p.setOpaque(false);
        for (JComponent c : cs) p.add(c);
        return p;
    }

    private static JComponent basics() {
        JPanel root = new JPanel();
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));

        String[] green = {"ACTIVE", "CONFIRMED", "APPROVED", "DELIVERED", "VERIFIED", "RESOLVED", "CLOSED", "COMPLETED", "SUCCESS"};
        String[] yellow = {"PENDING", "NEW", "PREPARING", "RECEIVED", "IN_PROGRESS", "ASSIGNED", "NEEDS_REVIEW"};
        String[] red = {"BLOCKED", "REVOKED", "LOCKED", "DECLINED", "REJECTED", "CANCELLED", "FAILURE", "DENIED", "ERROR"};
        String[] gray = {"INACTIVE", "DISABLED", "UNKNOWN"};
        root.add(section("StatusBadge",
                badges(green), badges(yellow), badges(red), badges(gray)));

        JButton dis1 = Buttons.primary("Vô hiệu"); dis1.setEnabled(false);
        JButton dis2 = Buttons.secondary("Vô hiệu"); dis2.setEnabled(false);
        JButton dis3 = Buttons.danger("Vô hiệu"); dis3.setEnabled(false);
        root.add(section("Buttons",
                row(Buttons.primary("Thêm cư dân", "plus"), Buttons.primary("Đăng nhập"), Buttons.secondary("Dò lại reader", "rotate"),
                        Buttons.secondary("Khóa thẻ", "lock"), Buttons.danger("Thu hồi", "ban"), Buttons.text("Xem"), Buttons.text("Sửa", "pen"),
                        Buttons.icon("trash", "Xóa"), Buttons.icon("download", "Tải xuống")),
                row(dis1, dis2, dis3)));

        JPanel kpis = new JPanel(new GridLayout(1, 5, 16, 0));
        kpis.setOpaque(false);
        kpis.add(new KpiCard("Cư dân đang hoạt động", "1,248"));
        kpis.add(new KpiCard("Thẻ hoạt động / bị khóa", "1,196 / 12"));
        kpis.add(new KpiCard("Booking hôm nay", "37"));
        kpis.add(new KpiCard("Giao dịch hôm nay", "214"));
        kpis.add(new KpiCard("Bưu phẩm chờ nhận", "18"));
        root.add(section("KpiCard", kpis));

        ReaderChip r1 = new ReaderChip(), r2 = new ReaderChip(), r3 = new ReaderChip(), r4 = new ReaderChip(), r5 = new ReaderChip();
        r1.setCardState(CardState.APPLET_SELECTED, "ACS ACR122U");
        r2.setCardState(CardState.NO_CARD, "ACS ACR122U");
        r3.setCardState(CardState.NO_READER, null);
        r4.setOnline(true);
        r5.setOnline(false);
        root.add(section("ReaderChip", row(r1, r2, r3, r4, r5)));

        Banner b1 = new Banner(Theme.Tone.WARNING, "PIN sai. Còn 2 lần thử trước khi bị khóa PIN.", 420);
        Banner b2 = new Banner(Theme.Tone.DANGER, "Mã cư dân CD-0001 đã tồn tại. Vui lòng nhập mã khác.", 420);
        Banner b3 = new Banner(Theme.Tone.INFO, "Đang sinh khóa trong chip… Private key không bao giờ rời khỏi thẻ.", 420);
        root.add(section("Banner", row(b1), row(b2), row(b3)));
        return root;
    }

    private static JComponent badges(String[] names) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        p.setOpaque(false);
        for (String n : names) p.add(StatusBadge.of(n));
        return p;
    }

    private static JComponent forms() {
        JPanel root = new JPanel();
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));

        JPanel fields = new JPanel(new GridLayout(1, 4, 16, 0));
        fields.setOpaque(false);
        FormField f1 = FormField.text("Mã cư dân", "CD-0001");
        ((JTextField) f1.component()).setText("CD-0001");
        f1.setError("Mã cư dân đã tồn tại");
        FormField f2 = FormField.text("Họ tên", "Nguyễn Thị Lan");
        FormField f3 = new FormField("Trạng thái", new JComboBox<>(new String[]{"ACTIVE", "INACTIVE"}));
        f3.setHelper("Chỉ INACTIVE, không xóa cư dân.");
        FormField f4 = new FormField("Mật khẩu", new JPasswordField("12345678"));
        fields.add(f1); fields.add(f2); fields.add(f3); fields.add(f4);
        root.add(section("FormField (lỗi / helper)", fields));

        Stepper horiz = new Stepper(false, "Chọn cư dân", "Kết nối thẻ", "Khởi tạo", "PIN", "Kích hoạt");
        horiz.setCurrent(2);
        root.add(section("Stepper (dọc & ngang)", row(stepper(true)), horiz));

        StateView loading = new StateView(new JLabel("nội dung"));
        loading.showLoading("Đang tải danh sách cư dân…");
        StateView empty = new StateView(new JLabel("nội dung"));
        empty.showEmpty("users", "Chưa có cư dân nào. Hãy thêm cư dân đầu tiên.", "Thêm cư dân", () -> {});
        StateView err = new StateView(new JLabel("nội dung"));
        err.showError(new AppException(ErrorCode.DB_CONNECTION_ERROR), () -> {});
        JPanel states = new JPanel(new GridLayout(1, 3, 16, 0));
        states.setOpaque(false);
        for (StateView sv : new StateView[]{loading, empty, err}) {
            JPanel card = Panels.card();
            card.setPreferredSize(new Dimension(300, 190));
            card.add(sv);
            states.add(card);
        }
        root.add(section("StateView: LOADING / EMPTY / ERROR", states));

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Người dùng", new JPanel());
        tabs.addTab("Vai trò & quyền", new JPanel());
        tabs.addTab("Lịch sử thay đổi", new JPanel());
        tabs.setSelectedIndex(1);
        tabs.setPreferredSize(new Dimension(500, 70));
        JSpinner sp = new JSpinner(new SpinnerNumberModel(5, 0, 100, 1));
        JCheckBox ck = new JCheckBox("Bật thông báo", true);
        JProgressBar pb = new JProgressBar(); pb.setIndeterminate(true); pb.setPreferredSize(new Dimension(200, 6));
        root.add(section("TabbedPane / Spinner / CheckBox / ProgressBar", tabs, row(sp, ck, pb)));
        return root;
    }

    private static Stepper stepper(boolean vertical) {
        Stepper s = new Stepper(vertical, "1. Chọn cư dân", "2. Kết nối thẻ trống", "3. Xác nhận applet/AID", "4. Khởi tạo card_id",
                "5. PIN ban đầu", "6. Sinh cặp khóa", "7. Đăng ký public key");
        s.setCurrent(vertical ? 5 : 2);
        return s;
    }

    private static List<Object[]> residentRows() {
        List<Object[]> r = new ArrayList<>();
        r.add(new Object[]{"CD-0001", "Trần Minh Anh", "0912 345 678", "anh.tm@mail.com", "A-1205", "ACTIVE", "ACTIVE", null});
        r.add(new Object[]{"CD-0002", "Lê Thu Hà", "0903 221 556", "ha.lt@mail.com", "A-0803", "PENDING", "ACTIVE", null});
        r.add(new Object[]{"CD-0003", "Phạm Quốc Bảo", "0987 654 321", "bao.pq@mail.com", "B-2210", "BLOCKED", "ACTIVE", null});
        r.add(new Object[]{"CD-0004", "Võ Thanh Tâm", "0933 112 009", "tam.vt@mail.com", "B-0402", "ACTIVE", "ACTIVE", null});
        r.add(new Object[]{"CD-0005", "Đặng Hoài Nam", "0977 888 120", "nam.dh@mail.com", "C-1507", null, "INACTIVE", null});
        r.add(new Object[]{"CD-0006", "Ngô Bảo Châu", "0966 330 441", "chau.nb@mail.com", "C-0901", "ACTIVE", "ACTIVE", null});
        return r;
    }

    /** Mô phỏng UI-03 Cư dân. */
    private static JComponent residents() {
        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setOpaque(false);
        SearchBar sb = new SearchBar("Tìm kiếm", "Mã, tên, điện thoại, căn hộ…");
        sb.addFilter("Trạng thái", "Tất cả", "ACTIVE", "INACTIVE");
        sb.addFilter("Căn hộ", "Tất cả", "A-1205", "B-2210");
        sb.addTrailing(Buttons.primary("+ Thêm cư dân"));
        root.add(sb, BorderLayout.NORTH);
        DataTable t = new DataTable("Mã cư dân", "Họ tên", "Điện thoại", "Email", "Căn hộ", "Thẻ", "Trạng thái", "Thao tác")
                .statusColumns(5, 6).columnWidths(90, 140, 120, 150, 80, 100, 100, 100)
                .actionColumn(7, new String[]{"Xem", "Sửa"}, (row, act) -> {});
        t.setRows(residentRows());
        t.table().setRowSelectionInterval(1, 1);
        t.setPreferredSize(new Dimension(800, 40 + 6 * 41 + 2));
        JPanel south = new JPanel(new BorderLayout(0, 16));
        south.setOpaque(false);
        south.add(t, BorderLayout.NORTH);
        PaginationBar pb = new PaginationBar().unit("cư dân");
        pb.update(1, 6, 1248);
        south.add(pb, BorderLayout.SOUTH);
        root.add(south, BorderLayout.CENTER);
        return root;
    }

    /** Mô phỏng UI-05 Thẻ thông minh. */
    private static JComponent cards() {
        JPanel root = new JPanel(new BorderLayout(16, 16));
        root.setOpaque(false);
        JPanel bar = Panels.card(new BorderLayout(16, 0));
        JPanel l = new JPanel();
        l.setOpaque(false);
        l.setLayout(new BoxLayout(l, BoxLayout.Y_AXIS));
        l.add(Theme.label("Đầu đọc (Reader)", Theme.FONT_LABEL, Theme.TEXT));
        l.add(Box.createVerticalStrut(6));
        JComboBox<String> readers = new JComboBox<>(new String[]{"ACS ACR122U 0"});
        readers.setPreferredSize(new Dimension(260, 36));
        JPanel lr = row(readers, StatusBadge.of("APPLET_SELECTED"));
        ((FlowLayout) lr.getLayout()).setHgap(12);
        lr.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.add(lr);
        bar.add(l, BorderLayout.WEST);
        JPanel btn = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        btn.setOpaque(false);
        btn.add(Buttons.secondary("Dò lại reader"));
        btn.add(Buttons.primary("Phát hành thẻ"));
        btn.add(Buttons.secondary("Khóa thẻ"));
        btn.add(Buttons.danger("Thu hồi"));
        btn.add(Buttons.secondary("Cấp lại"));
        JPanel bw = new JPanel(new BorderLayout());
        bw.setOpaque(false);
        bw.add(btn, BorderLayout.SOUTH);
        bar.add(bw, BorderLayout.EAST);
        root.add(bar, BorderLayout.NORTH);

        JPanel left = new JPanel(new BorderLayout(0, 16));
        left.setOpaque(false);
        SearchBar sb = new SearchBar("Tìm kiếm", "Số thẻ, key_id, cư dân…");
        sb.addFilter("Trạng thái", "Tất cả", "ACTIVE", "BLOCKED");
        left.add(sb, BorderLayout.NORTH);
        DataTable t = new DataTable("Số thẻ", "Cư dân", "key_id", "Applet", "Phát hành", "Trạng thái").statusColumns(5);
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{"SRC-000101", "Trần Minh Anh", "K-03", "v1.2", "12/03/2026", "ACTIVE"});
        rows.add(new Object[]{"SRC-000102", "Lê Thu Hà", "K-01", "v1.2", "15/03/2026", "ACTIVE"});
        rows.add(new Object[]{"SRC-000087", "Phạm Quốc Bảo", "K-02", "v1.1", "02/01/2026", "BLOCKED"});
        rows.add(new Object[]{"SRC-000064", "Võ Thanh Tâm", "K-01", "v1.1", "20/11/2025", "REVOKED"});
        rows.add(new Object[]{"SRC-000150", "Ngô Bảo Châu", "K-01", "v1.2", "28/04/2026", "PENDING"});
        t.setRows(rows);
        t.setPreferredSize(new Dimension(700, 40 + 5 * 41 + 2));
        JPanel mid = new JPanel(new BorderLayout(0, 16));
        mid.setOpaque(false);
        mid.add(t, BorderLayout.NORTH);
        PaginationBar pb = new PaginationBar().unit("thẻ");
        pb.update(1, 5, 1208);
        mid.add(pb, BorderLayout.SOUTH);
        left.add(mid, BorderLayout.CENTER);
        root.add(left, BorderLayout.CENTER);

        JPanel detail = Panels.card(new BorderLayout());
        detail.setPreferredSize(new Dimension(320, 500));
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.add(left(Theme.label("Chi tiết thẻ SRC-000101", Theme.FONT_SECTION, Theme.TEXT)));
        String[][] kv = {{"Cư dân", "Trần Minh Anh (CD-0001)"}, {"Căn hộ", "A-1205"}, {"key_id", "K-03"}, {"Applet version", "v1.2"},
                {"Ngày phát hành", "12/03/2026"}, {"Public key", "04 A3 9F … (dạng kỹ thuật)"}, {"Đối chiếu chip–DB", "Khớp"}};
        for (String[] e : kv) {
            col.add(Box.createVerticalStrut(10));
            col.add(left(Theme.label(e[0], Theme.FONT_SMALL, Theme.TEXT_SECONDARY)));
            col.add(left(Theme.label(e[1], Theme.FONT_LABEL, Theme.TEXT)));
        }
        col.add(Box.createVerticalStrut(14));
        col.add(left(Theme.label("Lịch sử vòng đời", Theme.font(14, Font.BOLD), Theme.TEXT)));
        for (String h : new String[]{"12/03/2026 PREPARING → ACTIVE", "12/03/2026 Đổi PIN lần đầu", "12/03/2026 Đăng ký public key"}) {
            col.add(Box.createVerticalStrut(8));
            col.add(left(Theme.label(h, Theme.FONT_SMALL, Theme.TEXT_SECONDARY)));
        }
        detail.add(col, BorderLayout.NORTH);
        root.add(detail, BorderLayout.EAST);
        return root;
    }

    private static FormDialog residentForm(Frame owner) {
        FormDialog d = new FormDialog(owner, "Thêm cư dân", "FR-03") {
            @Override protected JComponent createBody() {
                JPanel g = new JPanel(new GridLayout(3, 2, 16, 12));
                g.setOpaque(false);
                FormField id = FormField.text("Mã cư dân", "CD-0001");
                ((JTextField) id.component()).setText("CD-0001");
                id.setError("Mã cư dân đã tồn tại");
                g.add(id);
                g.add(FormField.text("Họ tên", "Nguyễn Thị Lan"));
                g.add(FormField.text("Điện thoại", "0912 345 678"));
                g.add(FormField.text("Email", "lan@mail.com"));
                g.add(FormField.text("Căn hộ", "A-1205"));
                g.add(new FormField("Trạng thái", new JComboBox<>(new String[]{"ACTIVE", "INACTIVE"})));
                JPanel p = new JPanel(new BorderLayout(0, 12));
                p.setOpaque(false);
                p.add(g, BorderLayout.CENTER);
                return p;
            }
        };
        d.setBodyWidth(640);
        d.prepare();
        d.showMessage(Theme.Tone.DANGER, "Mã cư dân CD-0001 đã tồn tại. Vui lòng nhập mã khác.");
        return d;
    }

    private static FormDialog wizard(Frame owner) {
        FormDialog d = new FormDialog(owner, "Cấp phát & cá thể hóa thẻ", "FR-06 • Cư dân: Trần Minh Anh (CD-0001)") {
            @Override protected JComponent createBody() {
                JPanel p = new JPanel(new BorderLayout(24, 0));
                p.setOpaque(false);
                Stepper s = new Stepper(true, "1. Chọn cư dân", "2. Kết nối thẻ trống", "3. Xác nhận applet/AID", "4. Khởi tạo card_id / card_number",
                        "5. PIN ban đầu", "6. Sinh cặp khóa trên thẻ", "7. Đăng ký public key", "8. Đổi PIN lần đầu", "9. Challenge xác minh", "10. Kích hoạt thẻ");
                s.setCurrent(5);
                p.add(s, BorderLayout.WEST);
                JPanel r = new JPanel();
                r.setOpaque(false);
                r.setLayout(new BoxLayout(r, BoxLayout.Y_AXIS));
                JLabel h = Theme.label("Bước 6: Sinh cặp khóa trên thẻ", Theme.FONT_LABEL_BOLD, Theme.TEXT);
                h.setAlignmentX(Component.LEFT_ALIGNMENT);
                r.add(h);
                r.add(Box.createVerticalStrut(10));
                Banner b = new Banner(Theme.Tone.INFO, "Đang sinh khóa trong chip… Private key không bao giờ rời khỏi thẻ.", 330);
                b.setAlignmentX(Component.LEFT_ALIGNMENT);
                r.add(b);
                r.add(Box.createVerticalStrut(10));
                JTextField num = new JTextField("SRC-000101"); num.setEnabled(false);
                FormField f1 = new FormField("Số thẻ", num); f1.setAlignmentX(Component.LEFT_ALIGNMENT);
                r.add(f1);
                r.add(Box.createVerticalStrut(10));
                JTextField kid = new JTextField("K-03 (chờ đăng ký)"); kid.setEnabled(false);
                FormField f2 = new FormField("key_id", kid); f2.setAlignmentX(Component.LEFT_ALIGNMENT);
                r.add(f2);
                r.add(Box.createVerticalStrut(10));
                Banner w = new Banner(Theme.Tone.WARNING, "Nếu lỗi sinh khóa, thẻ được đánh dấu PERSONALIZATION_FAILED và không được kích hoạt.", 330);
                w.setAlignmentX(Component.LEFT_ALIGNMENT);
                r.add(w);
                p.add(r, BorderLayout.CENTER);
                return p;
            }
        };
        d.setOkText("Tiếp tục").setCancelText("Hủy quy trình").setBodyWidth(760);
        return d;
    }
}
