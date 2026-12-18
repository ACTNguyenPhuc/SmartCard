package com.smartresident.ui.screens;

import com.smartresident.card.CardState;
import com.smartresident.cards.model.BlockReason;
import com.smartresident.cards.model.CardDetail;
import com.smartresident.cards.model.CardRow;
import com.smartresident.cards.model.ChipMatch;
import com.smartresident.cards.model.ChipOptions;
import com.smartresident.cards.model.LifecycleResult;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.CardLifecycleService;
import com.smartresident.cards.service.CardQueryService;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.SearchBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * UI-05 Thẻ thông minh (FR-05..08): thanh Reader + điều khiển thẻ ảo, danh sách thẻ (tìm/lọc/phân trang), chi tiết thẻ + đối chiếu
 * chip–DB + lịch sử vòng đời, wizard cấp thẻ 10 bước, khóa / thu hồi / cấp lại, mở khóa PIN. Nút ẩn theo quyền
 * ({@link Guard#can}), bật/tắt theo thẻ đang chọn và trạng thái. Mọi lệnh DB/thẻ chạy trong {@link Async}.
 */
public class CardScreen extends ScreenPanel {
    private static final int PAGE_SIZE = 6;
    private static final String[] STATUS_FILTER = {"Tất cả", "ACTIVE", "PENDING", "PREPARING", "BLOCKED", "REVOKED", "PERSONALIZATION_FAILED"};

    private final CardQueryService query = new CardQueryService();
    private final CardIssueService issueService = new CardIssueService();
    private final CardLifecycleService lifecycle = new CardLifecycleService();

    private final ReaderControlPanel reader = new ReaderControlPanel();
    private final SearchBar search = new SearchBar("Tìm kiếm", "Số thẻ, key_id, cư dân…");
    private final DataTable table = new DataTable("Số thẻ", "Cư dân", "key_id", "Applet", "Phát hành", "Trạng thái");
    private final StateView stateView = new StateView(table);
    private final PaginationBar pager = new PaginationBar().unit("thẻ");
    private final CardDetailPanel detail = new CardDetailPanel();

    private final JButton btnIssue = Buttons.primary("Phát hành thẻ", "plus");
    private final JButton btnBlock = Buttons.secondary("Khóa thẻ", "lock");
    private final JButton btnUnblockCard = Buttons.secondary("Mở khóa thẻ", "lock-open");
    private final JButton btnRevoke = Buttons.danger("Thu hồi", "ban");
    private final JButton btnReissue = Buttons.secondary("Cấp lại", "rotate");
    private final JButton btnUnblockPin = Buttons.secondary("Mở khóa PIN", "unlock-keyhole");

    private List<CardRow> rows = new ArrayList<>();
    private CardRow selected;
    private ChipMatch lastMatch;
    private int page = 1;
    private boolean applying, busy;
    private long loadSeq, detailSeq, matchSeq;
    private CardState lastState;

    public CardScreen() {
        setLayout(new BorderLayout(0, 16));

        // --- thanh Reader + hành động
        JPanel top = Panels.card(new BorderLayout(), 16);
        JPanel row = new JPanel(new BorderLayout(16, 0));
        row.setOpaque(false);
        row.add(reader, BorderLayout.WEST);
        JPanel refreshWrap = new JPanel(new BorderLayout());
        refreshWrap.setOpaque(false);
        refreshWrap.add(reader.refreshButton(), BorderLayout.SOUTH);
        row.add(refreshWrap, BorderLayout.EAST);
        top.add(row, BorderLayout.NORTH);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        actions.add(btnIssue);
        actions.add(btnBlock);
        actions.add(btnUnblockCard);
        actions.add(btnRevoke);
        actions.add(btnReissue);
        actions.add(btnUnblockPin);
        JPanel below = new JPanel();
        below.setOpaque(false);
        below.setLayout(new BoxLayout(below, BoxLayout.Y_AXIS));
        reader.simulatorRow().setAlignmentX(Component.LEFT_ALIGNMENT);
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);
        below.add(Box.createVerticalStrut(10));
        below.add(reader.simulatorRow());
        below.add(Box.createVerticalStrut(10));
        below.add(actions);
        top.add(below, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);

        // --- danh sách + chi tiết
        JPanel left = new JPanel(new BorderLayout(0, 16));
        left.setOpaque(false);
        search.addFilter("Trạng thái", STATUS_FILTER);
        search.onSearch(s -> { page = 1; load(); });
        search.onFilterChange(() -> { page = 1; load(); });
        left.add(search, BorderLayout.NORTH);
        table.columnWidths(100, 150, 60, 60, 90, 190);
        table.statusColumns(5);
        table.setEmptyText("Không có thẻ nào");
        table.onSelect(r -> {
            if (applying) return;
            int mi = table.selectedModelRow();
            selectRow(mi >= 0 && mi < rows.size() ? rows.get(mi) : null);
        });
        left.add(stateView, BorderLayout.CENTER);
        pager.onPage(p -> { page = p; load(); });
        left.add(pager, BorderLayout.SOUTH);

        JPanel center = new JPanel(new BorderLayout(16, 0));
        center.setOpaque(false);
        center.add(left, BorderLayout.CENTER);
        center.add(detail, BorderLayout.EAST);
        add(center, BorderLayout.CENTER);

        detail.onReadChip(this::readChip);
        btnIssue.addActionListener(e -> doIssue());
        btnBlock.addActionListener(e -> doLock(false));
        btnUnblockCard.addActionListener(e -> doUnblockCard());
        btnRevoke.addActionListener(e -> doLock(true));
        btnReissue.addActionListener(e -> doReissue());
        btnUnblockPin.addActionListener(e -> doUnblockPin());
        reader.addStateObserver(s -> {
            boolean changed = s != lastState;
            lastState = s;
            updateButtons();
            if (changed && detail.detail() != null) readChip();
        });
        applyPermissions();
        updateButtons();
    }

    @Override public String title() { return "Thẻ thông minh"; }

    @Override public void onShow() {
        reader.attach();
        applyPermissions();
        load();
    }

    private void applyPermissions() {
        btnIssue.setVisible(Guard.can(Permission.CARD_ISSUE));
        btnBlock.setVisible(Guard.can(Permission.CARD_BLOCK));
        btnUnblockCard.setVisible(Guard.can(Permission.CARD_BLOCK));
        btnRevoke.setVisible(Guard.can(Permission.CARD_REVOKE));
        btnReissue.setVisible(Guard.can(Permission.CARD_ISSUE) && Guard.can(Permission.CARD_REVOKE));
        btnUnblockPin.setVisible(Guard.can(Permission.CARD_UNBLOCK));
    }

    // ------------------------------------------------------------------ nạp dữ liệu
    private void load() {
        stateView.showLoading("Đang tải danh sách thẻ…");
        final int pg = page;
        final String kw = search.text(), st = search.filterValue(0);
        final long seq = ++loadSeq;
        Async.run(() -> query.search(kw, st, pg, PAGE_SIZE), p -> {
            if (seq == loadSeq) apply(p);
        }, e -> {
            if (seq == loadSeq) stateView.showError(e, this::load);
        });
    }

    private void apply(Page<CardRow> p) {
        UUID keep = selected == null ? null : selected.cardId();
        rows = new ArrayList<>(p.items());
        List<Object[]> data = new ArrayList<>();
        for (CardRow r : rows) {
            data.add(new Object[]{r.cardNumber(), r.residentName(), CardUi.orDash(r.keyLabel()), CardUi.orDash(r.appletVersion()),
                    CardUi.date(r.issuedAt()), r.status()});
        }
        applying = true;
        table.setRows(data);
        ResidentTableStyle.apply(table.table(), ResidentTableStyle.Kind.CODE, ResidentTableStyle.Kind.NAME,
                ResidentTableStyle.Kind.CHIP, ResidentTableStyle.Kind.CHIP);
        applying = false;
        pager.update(p.page(), p.pageSize(), p.total());
        if (rows.isEmpty()) {
            boolean filtered = !search.text().isEmpty() || search.filterValue(0) != null;
            stateView.showEmpty("id-card", filtered ? "Không có thẻ nào khớp bộ lọc." : "Chưa có thẻ nào được phát hành.", null, null);
            selected = null;
            detail.showEmpty();
            updateButtons();
            return;
        }
        stateView.showContent();
        int idx = 0;
        if (keep != null) for (int i = 0; i < rows.size(); i++) if (rows.get(i).cardId().equals(keep)) idx = i;
        int view = table.table().convertRowIndexToView(idx);
        table.table().setRowSelectionInterval(view, view);   // kích hoạt selectRow qua onSelect
    }

    private void selectRow(CardRow r) {
        selected = r;
        lastMatch = null;
        updateButtons();
        final long seq = ++detailSeq;
        if (r == null) { detail.showEmpty(); return; }
        detail.showLoading();
        final UUID id = r.cardId();
        Async.run(() -> query.detail(id), d -> {
            if (seq != detailSeq) return;
            detail.showDetail(d);
            readChip();
        }, e -> {
            if (seq == detailSeq) detail.showError(e, () -> selectRow(r));
        });
    }

    /** Đọc chip trong reader và đối chiếu với hồ sơ DB của thẻ đang chọn. */
    private void readChip() {
        CardDetail d = detail.detail();
        if (d == null) return;
        final UUID id = d.cardId();
        final long seq = ++matchSeq;
        detail.setMatchLoading();
        Async.run(() -> query.compareWithChip(id), m -> {
            if (seq != matchSeq || selected == null || !selected.cardId().equals(id)) return;
            lastMatch = m;
            detail.setMatch(m);
            updateButtons();
        }, e -> {
            if (seq != matchSeq) return;
            lastMatch = null;
            detail.setMatch(new ChipMatch(ChipMatch.Status.NOT_READ, e.getMessage(), List.of(), null));
        });
    }

    // ------------------------------------------------------------------ nút
    private void updateButtons() {
        String st = selected == null ? null : selected.status();
        boolean has = st != null;
        btnIssue.setEnabled(!busy);
        btnBlock.setEnabled(!busy && has && ("ACTIVE".equals(st) || "PENDING".equals(st)));
        btnUnblockCard.setEnabled(!busy && has && "BLOCKED".equals(st));
        btnUnblockCard.setToolTipText(has ? "Mở khóa thẻ đang BLOCKED (thẻ REVOKED không mở lại được)" : "Chọn một thẻ BLOCKED trong danh sách");
        btnRevoke.setEnabled(!busy && has && Arrays.asList("PREPARING", "PENDING", "ACTIVE", "BLOCKED").contains(st));
        btnReissue.setEnabled(!busy && has);
        btnUnblockPin.setEnabled(!busy && has && "ACTIVE".equals(st));
        btnBlock.setToolTipText(has ? null : "Chọn một thẻ ACTIVE/PENDING trong danh sách");
        btnRevoke.setToolTipText(has ? null : "Chọn một thẻ trong danh sách");
        btnReissue.setToolTipText(has ? "Thu hồi thẻ cũ rồi cấp thẻ mới (card_id/key_id mới)" : "Chọn một thẻ trong danh sách");
        btnUnblockPin.setToolTipText(has ? "Mở khóa PIN bằng PUK (thẻ phải đang trong reader)" : "Chọn một thẻ ACTIVE trong danh sách");
    }

    private void setBusy(boolean b) { busy = b; updateButtons(); }

    private String label(CardRow r) { return r.cardNumber() + (r.residentName() == null ? "" : " • " + r.residentName()); }

    // ------------------------------------------------------------------ wizard cấp thẻ
    private void doIssue() {
        new CardIssueWizardDialog(this, issueService)
                .onSuccess(r -> Toaster.success(this, "Đã cấp thẻ " + r.cardNumber() + " cho " + r.residentName() + "."))
                .showWizard();
        load();
    }

    // ------------------------------------------------------------------ khóa / thu hồi
    private void doLock(boolean revoke) {
        final CardRow r = selected;
        if (r == null) return;
        String warn = revoke
                ? "Thu hồi không thể hoàn tác: thẻ và mọi khóa số của thẻ bị vô hiệu ngay với mọi xác thực online. Cần thẻ mới thì dùng Cấp lại."
                : "Khóa tại cơ sở dữ liệu có hiệu lực ngay với mọi xác thực online" + (r.keyLabel() == null ? "." : ". Key " + r.keyLabel() + " sẽ bị chặn cho tới khi thẻ được mở khóa.");
        Dialogs.Reason rs = Dialogs.reason(this, revoke ? "Thu hồi thẻ" : "Khóa / thu hồi thẻ", "FR-08 • " + label(r), warn,
                revoke ? "Xác nhận thu hồi" : "Xác nhận khóa", true);
        if (rs == null) return;
        if (revoke && !Dialogs.confirm(this, "Xác nhận thu hồi thẻ", "Thu hồi thẻ " + r.cardNumber() + " không thể hoàn tác. Tiếp tục?",
                true, "Thu hồi", "Giữ lại")) return;
        final BlockReason br = BlockReason.parse(rs.reason());
        final ChipOptions chip = askPukIfChipMatches(r);
        final String verb = revoke ? "thu hồi" : "khóa";
        setBusy(true);
        Async.run(() -> revoke ? lifecycle.revoke(r.cardId(), br, rs.note(), chip) : lifecycle.block(r.cardId(), br, rs.note(), chip),
                (LifecycleResult res) -> {
                    setBusy(false);
                    Toaster.success(this, "Đã " + verb + " thẻ " + res.cardNumber() + (res.chipSynced() ? " (đã khóa cả chip)." : "."));
                    if (!res.warnings().isEmpty()) Dialogs.info(this, "Lưu ý khi " + verb + " thẻ", String.join("\n", res.warnings()));
                    load();
                }, (AppException e) -> {
                    setBusy(false);
                    Dialogs.error(this, e);
                });
    }

    /** Nếu thẻ đang chọn nằm trong reader và khớp hồ sơ: hỏi PUK (tùy chọn) để khóa luôn chip. */
    private ChipOptions askPukIfChipMatches(CardRow r) {
        if (lastMatch == null || lastMatch.status() != ChipMatch.Status.MATCH) return ChipOptions.NONE;
        byte[] puk = CardPukDialog.ask(this, "Khóa cả thẻ trên chip?", "Thẻ " + r.cardNumber() + " đang trong đầu đọc và khớp hồ sơ",
                "Nhập PUK để khóa luôn thẻ trên chip. Bỏ qua nếu chỉ khóa trong cơ sở dữ liệu (xác thực online vẫn bị từ chối).");
        return puk == null ? ChipOptions.NONE : ChipOptions.withPuk(puk);
    }

    // ------------------------------------------------------------------ mở khóa thẻ (BLOCKED -> ACTIVE)
    private void doUnblockCard() {
        final CardRow r = selected;
        if (r == null) return;
        Dialogs.Reason rs = Dialogs.reason(this, "Mở khóa thẻ", "FR-08 • " + label(r),
                "Thẻ trở lại ACTIVE trong hệ thống ngay. Chỉ mở khóa sau khi đã xác minh danh tính chủ thẻ. Thẻ đã THU HỒI thì không mở lại được (hãy cấp lại thẻ).",
                "Xác nhận mở khóa", false, "Tìm lại được thẻ", "Khóa nhầm", "Đã xác minh danh tính chủ thẻ", "Khác");
        if (rs == null) return;
        final String why = rs.reason() + (rs.note() == null || rs.note().isBlank() ? "" : " — " + rs.note().trim());
        ChipOptions chip = ChipOptions.NONE;
        if (lastMatch != null && lastMatch.status() == ChipMatch.Status.MATCH) {
            byte[] puk = CardPukDialog.ask(this, "Mở khóa cả thẻ trên chip?", "Thẻ " + r.cardNumber() + " đang trong đầu đọc và khớp hồ sơ",
                    "Nhập PUK để mở khóa luôn chip. Bỏ qua nếu chỉ mở khóa trong cơ sở dữ liệu (chip vẫn bị khóa cho tới khi nhập PUK).",
                    "Mở khóa cả chip");
            if (puk != null) chip = ChipOptions.withPuk(puk);
        }
        final ChipOptions fchip = chip;
        setBusy(true);
        Async.run(() -> lifecycle.unblockCard(r.cardId(), why, fchip), (LifecycleResult res) -> {
            setBusy(false);
            Toaster.success(this, "Đã mở khóa thẻ " + res.cardNumber() + (res.chipSynced() ? " (đã mở khóa cả chip)." : "."));
            if (!res.warnings().isEmpty()) Dialogs.info(this, "Lưu ý khi mở khóa thẻ", String.join("\n", res.warnings()));
            load();
        }, (AppException e) -> {
            setBusy(false);
            Dialogs.error(this, e);
        });
    }

    // ------------------------------------------------------------------ cấp lại
    private void doReissue() {
        final CardRow r = selected;
        if (r == null) return;
        Dialogs.Reason rs = Dialogs.reason(this, "Cấp lại thẻ", "FR-08 • " + label(r),
                "Thẻ cũ sẽ bị THU HỒI ngay (không hoàn tác) rồi mở wizard cấp thẻ mới với card_id/key_id mới. Hãy chuẩn bị một thẻ trống.",
                "Thu hồi & cấp lại", true);
        if (rs == null) return;
        final BlockReason br = BlockReason.parse(rs.reason());
        final ChipOptions chip = askPukIfChipMatches(r);
        setBusy(true);
        Async.run(() -> issueService.reissue(r.cardId(), br, rs.note(), chip), (IssueSession s) -> {
            setBusy(false);
            Toaster.info(this, "Đã thu hồi thẻ " + r.cardNumber() + ". Tiếp tục cấp thẻ mới.");
            new CardIssueWizardDialog(this, issueService, s, r.residentName() + (r.residentCode() == null ? "" : " (" + r.residentCode() + ")"))
                    .onSuccess(res -> Toaster.success(this, "Đã cấp lại thẻ " + res.cardNumber() + " cho " + res.residentName() + "."))
                    .showWizard();
            load();
        }, (AppException e) -> {
            setBusy(false);
            Dialogs.error(this, e);
            load();
        });
    }

    // ------------------------------------------------------------------ mở khóa PIN
    private void doUnblockPin() {
        final CardRow r = selected;
        if (r == null) return;
        CardUnblockPinDialog d = new CardUnblockPinDialog(this, lifecycle, r.cardId(), r.cardNumber(), r.residentName());
        if (d.showDialog() && d.isDone()) {
            Toaster.success(this, "Đã mở khóa PIN và đặt PIN mới cho thẻ " + r.cardNumber() + ".");
            readChip();
        }
    }

    // ------------------------------------------------------------------ chụp ảnh / kiểm giao diện (DemoMain)
    /**
     * Biến thể cho {@code tools/demo.sh --screens "Card#<biến-thể>"}: {@code wizard-1..wizard-10}, {@code wizard-done},
     * {@code reason}, {@code revoke}, {@code puk}, {@code unblock-pin}. Trả dialog đã {@code prepare()} (dữ liệu mẫu, không đụng thẻ).
     */
    public Object shotVariant(String v) {
        String num = selected == null ? "SRC-000101" : selected.cardNumber();
        String who = selected == null ? "Trần Minh Anh" : selected.residentName();
        if (v.startsWith("wizard-")) {
            String n = v.substring(7);
            return CardIssueWizardDialog.preview(this, "done".equals(n) ? 10 : Integer.parseInt(n) - 1);
        }
        switch (v) {
            case "reason":
                return Dialogs.reasonDialog(this, "Khóa / thu hồi thẻ", "FR-08 • " + num + " • " + who,
                        "Khóa tại cơ sở dữ liệu có hiệu lực ngay với mọi xác thực online. Key sẽ bị chặn cho tới khi thẻ được mở khóa.",
                        "Xác nhận khóa", true).prepare();
            case "revoke":
                return Dialogs.reasonDialog(this, "Thu hồi thẻ", "FR-08 • " + num + " • " + who,
                        "Thu hồi không thể hoàn tác: thẻ và mọi khóa số của thẻ bị vô hiệu ngay với mọi xác thực online.",
                        "Xác nhận thu hồi", true).prepare();
            case "puk":
                return CardPukDialog.create(this, "Khóa cả thẻ trên chip?", "Thẻ " + num + " đang trong đầu đọc và khớp hồ sơ",
                        "Nhập PUK để khóa luôn thẻ trên chip. Bỏ qua nếu chỉ khóa trong cơ sở dữ liệu.").prepare();
            case "unblock-pin":
                return new CardUnblockPinDialog(this, lifecycle, UUID.randomUUID(), num, who).prepare();
            default:
                return null;
        }
    }
}
