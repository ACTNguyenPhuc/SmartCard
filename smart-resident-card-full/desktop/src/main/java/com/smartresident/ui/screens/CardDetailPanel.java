package com.smartresident.ui.screens;

import com.smartresident.cards.model.CardDetail;
import com.smartresident.cards.model.ChipMatch;
import com.smartresident.cards.model.LifecycleEvent;
import com.smartresident.error.AppException;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * Panel "Chi tiết thẻ SRC-xxxxxx" bên phải UI-05: cư dân, căn hộ, key_id, applet, ngày phát hành, public key (dạng kỹ thuật,
 * xem đầy đủ/sao chép), đối chiếu chip–DB (+ "Đọc chip") và lịch sử vòng đời. KHÔNG hiển thị PIN/PUK/private key.
 */
public class CardDetailPanel extends JPanel {
    private static final int WRAP = 210;

    private final JPanel body = CardUi.column();
    private final StateView state;
    private Runnable onReadChip = () -> {};
    private CardDetail detail;
    private ChipMatch match;
    private boolean matchLoading;

    public CardDetailPanel() {
        super(new BorderLayout());
        setOpaque(false);
        setPreferredSize(new Dimension(320, 100));
        JScrollPane sp = new JScrollPane(body, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getVerticalScrollBar().setUnitIncrement(16);
        state = new StateView(sp);
        JPanel card = Panels.card(new BorderLayout(), 16);
        card.add(state, BorderLayout.CENTER);
        add(card, BorderLayout.CENTER);
        showEmpty();
    }

    /** Hàm gọi khi bấm "Đọc chip". */
    public void onReadChip(Runnable r) { this.onReadChip = r == null ? () -> {} : r; }

    public CardDetail detail() { return detail; }

    public ChipMatch match() { return match; }

    public void showEmpty() {
        detail = null;
        match = null;
        state.showEmpty("id-card", "Chọn một thẻ trong danh sách để xem chi tiết.", null, null);
    }

    public void showLoading() { state.showLoading("Đang tải chi tiết thẻ…"); }

    public void showError(AppException e, Runnable retry) { state.showError(e, retry); }

    public void showDetail(CardDetail d) {
        boolean same = detail != null && d != null && detail.cardId().equals(d.cardId());
        detail = d;
        if (!same) { match = null; matchLoading = false; }
        rebuild();
        state.showContent();
    }

    /** Đang đọc chip để đối chiếu. */
    public void setMatchLoading() { matchLoading = true; if (detail != null) rebuild(); }

    public void setMatch(ChipMatch m) {
        matchLoading = false;
        match = m;
        if (detail != null) rebuild();
    }

    // ------------------------------------------------------------------ dựng nội dung
    private void rebuild() {
        CardDetail d = detail;
        body.removeAll();
        if (d == null) return;

        body.add(Theme.label("Chi tiết thẻ " + d.cardNumber(), Theme.font(17, Font.BOLD), Theme.TEXT));
        body.add(Box.createVerticalStrut(8));
        JPanel badgeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        badgeRow.setOpaque(false);
        badgeRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        badgeRow.add(StatusBadge.of(d.status()));
        body.add(badgeRow);

        addField("Cư dân", d.residentName() == null ? null : d.residentName() + (d.residentCode() == null ? "" : " (" + d.residentCode() + ")"));
        addField("Căn hộ", d.apartmentCode());
        addField("key_id", d.keyLabel() == null ? null : d.keyLabel() + (d.keyStatus() == null ? "" : "  •  " + d.keyStatus()));
        addField("Applet version", d.appletVersion());
        addField("Ngày phát hành", CardUi.date(d.issuedAt()));
        if (d.activatedAt() != null) addField("Ngày kích hoạt", CardUi.date(d.activatedAt()));
        if (d.blockedAt() != null) addField("Bị khóa lúc", CardUi.dateTime(d.blockedAt()));
        if (d.revokedAt() != null) addField("Thu hồi lúc", CardUi.dateTime(d.revokedAt()));
        if (d.blockReason() != null) {
            addField("Lý do khóa/thu hồi", d.blockReason() + (d.blockNote() == null || d.blockNote().isBlank() ? "" : " — " + d.blockNote()));
        }
        if (d.failureReason() != null) addField("Lý do lỗi cá thể hóa", d.failureReason());

        // Public key
        body.add(CardUi.fieldLabel("Public key"));
        if (d.publicKeyShort() == null) {
            body.add(CardUi.fieldValue("Chưa đăng ký", 0));
        } else {
            JPanel pk = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            pk.setOpaque(false);
            pk.setAlignmentX(Component.LEFT_ALIGNMENT);
            pk.add(CardUi.mono(d.publicKeyShort(), 0));
            pk.add(Theme.label("  (dạng kỹ thuật)", Theme.font(13, Font.PLAIN), Theme.TEXT));
            body.add(pk);
            JPanel links = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            links.setOpaque(false);
            links.setAlignmentX(Component.LEFT_ALIGNMENT);
            JButton view = Buttons.text("Xem đầy đủ", "eye");
            view.addActionListener(e -> showFullKey());
            JButton copy = Buttons.text("Sao chép hex", "copy");
            copy.addActionListener(e -> {
                if (CardUi.copy(d.publicKeyHex())) Toaster.success(this, "Đã sao chép public key (hex).");
                else Toaster.warn(this, "Không truy cập được clipboard.");
            });
            tighten(view);
            tighten(copy);
            links.add(view);
            links.add(copy);
            links.setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0));
            body.add(links);
        }

        // Đối chiếu chip - DB
        body.add(CardUi.fieldLabel("Đối chiếu chip–DB"));
        JPanel cmp = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        cmp.setOpaque(false);
        cmp.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel res;
        if (matchLoading) res = Theme.label("Đang đọc chip…", Theme.font(13, Font.PLAIN), Theme.TEXT_SECONDARY);
        else if (match == null) res = Theme.label("Chưa đọc chip", Theme.font(13, Font.PLAIN), Theme.TEXT_SECONDARY);
        else {
            Color c = match.status() == ChipMatch.Status.MATCH ? Theme.SUCCESS
                    : match.status() == ChipMatch.Status.MISMATCH ? Theme.DANGER : Theme.TEXT_SECONDARY;
            res = Theme.label(match.label(), Theme.font(13, Font.BOLD), c);
            if (match.message() != null) res.setToolTipText(match.message());
        }
        cmp.add(res);
        JButton read = Buttons.text("Đọc chip", "microchip");
        read.setEnabled(!matchLoading);
        read.addActionListener(e -> onReadChip.run());
        tighten(read);
        cmp.add(read);
        body.add(cmp);
        if (match != null && match.status() == ChipMatch.Status.MISMATCH) {
            StringBuilder sb = new StringBuilder(match.message() == null ? "" : match.message());
            for (String s : match.details()) sb.append("\n• ").append(s);
            JLabel warn = new JLabel(Html.wrap(sb.toString().trim(), WRAP));
            warn.setFont(Theme.FONT_SMALL);
            warn.setForeground(Theme.DANGER);
            warn.setAlignmentX(Component.LEFT_ALIGNMENT);
            warn.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
            body.add(warn);
        } else if (match != null && match.status() == ChipMatch.Status.NOT_READ && match.message() != null) {
            JLabel note = new JLabel(Html.wrap(match.message(), WRAP));
            note.setFont(Theme.FONT_SMALL);
            note.setForeground(Theme.TEXT_SECONDARY);
            note.setAlignmentX(Component.LEFT_ALIGNMENT);
            note.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
            body.add(note);
        }

        // Lịch sử vòng đời
        body.add(Box.createVerticalStrut(18));
        body.add(Theme.label("Lịch sử vòng đời", Theme.font(14, Font.BOLD), Theme.TEXT));
        body.add(Box.createVerticalStrut(6));
        List<LifecycleEvent> hist = d.history();
        if (hist.isEmpty()) {
            body.add(CardUi.fieldValue("Chưa có sự kiện", 0));
        } else {
            int shown = 0;
            for (LifecycleEvent ev : hist) {
                if (shown++ >= 8) break;
                JLabel l = new JLabel(Html.wrap(CardUi.date(ev.time()) + " " + ev.describe(), WRAP));
                l.setFont(Theme.FONT_SMALL);
                l.setForeground(Theme.TEXT_SECONDARY);
                l.setAlignmentX(Component.LEFT_ALIGNMENT);
                l.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
                body.add(l);
            }
            if (hist.size() > 8) body.add(Theme.label("… và " + (hist.size() - 8) + " sự kiện cũ hơn", Theme.FONT_SMALL, Theme.TEXT_DISABLED));
        }
        body.add(Box.createVerticalGlue());
        body.revalidate();
        body.repaint();
    }

    /** Nút chữ gọn (không lề trái lớn, cao 28) để thẳng hàng với các trường. */
    private static void tighten(JButton b) {
        b.setMargin(new Insets(4, 0, 4, 10));
        b.setPreferredSize(new Dimension(b.getPreferredSize().width, 28));
    }

    private void addField(String label, String value) {
        body.add(CardUi.fieldLabel(label));
        body.add(CardUi.fieldValue(value, WRAP));
    }

    private void showFullKey() {
        CardDetail d = detail;
        if (d == null || d.publicKeyHex() == null) return;
        CardUi.showKey(this, "Public key thẻ " + d.cardNumber(),
                (d.algorithm() == null ? "RSA-2048-SHA256" : d.algorithm()) + (d.keySizeBits() == null ? "" : " • " + d.keySizeBits() + " bit")
                        + " • modulus‖exponent", d.publicKeyHex(), d.fingerprint());
    }
}
