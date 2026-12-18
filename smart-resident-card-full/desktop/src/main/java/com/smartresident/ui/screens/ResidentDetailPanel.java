package com.smartresident.ui.screens;

import com.smartresident.resident.model.Apartment;
import com.smartresident.resident.model.CardSummary;
import com.smartresident.resident.model.Resident;
import com.smartresident.resident.model.ResidentDetail;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.UUID;
import java.util.function.Consumer;

import static com.smartresident.ui.screens.ResidentUiKit.*;

/**
 * Panel chi tiết cư dân (bên phải bảng UI-03): hồ sơ, căn hộ, thẻ hiện tại, lịch sử thẻ; nút Sửa / Đổi trạng thái
 * (chỉ khi {@code canUpdate}). Dữ liệu nạp bằng Async; có Loading / Error (Thử lại).
 */
final class ResidentDetailPanel extends JPanel {
    static final int WIDTH = 340;

    private final ResidentService service;
    private final Consumer<ResidentDetail> onEdit, onStatus, onIssue;
    private final StateView state;
    private final VPanel content = new VPanel();
    private final JLabel nameLabel = Theme.label(" ", Theme.FONT_SECTION, Theme.TEXT);
    private final JLabel codeLabel = Theme.label(" ", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JPanel badgeHolder = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    private final JButton editBtn, statusBtn, issueBtn;
    private final ResidentPhotoPanel photoPanel;
    private final boolean canIssue, canUpdate;
    private final JPanel issueBanner;
    private ResidentDetail current;
    private int seq;

    ResidentDetailPanel(ResidentService service, boolean canUpdate, Consumer<ResidentDetail> onEdit,
                        Consumer<ResidentDetail> onStatus, Runnable onClose) {
        this(service, canUpdate, false, onEdit, onStatus, null, onClose);
    }

    /** {@code canIssue}: hiện nút "Cấp thẻ" cho cư dân ACTIVE chưa có thẻ sống. */
    ResidentDetailPanel(ResidentService service, boolean canUpdate, boolean canIssue, Consumer<ResidentDetail> onEdit,
                        Consumer<ResidentDetail> onStatus, Consumer<ResidentDetail> onIssue, Runnable onClose) {
        super(new BorderLayout());
        this.service = service;
        this.canUpdate = canUpdate;
        this.onEdit = onEdit;
        this.onStatus = onStatus;
        this.onIssue = onIssue;
        this.photoPanel = new ResidentPhotoPanel(canUpdate);
        setOpaque(false);
        setPreferredSize(new Dimension(WIDTH, 10));

        JPanel card = Panels.card(new BorderLayout(), 0);

        // header: tên + mã, badge trạng thái, nút đóng
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.setBorder(BorderFactory.createEmptyBorder(16, 16, 12, 8));
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        titles.add(nameLabel);
        titles.add(Box.createVerticalStrut(2));
        titles.add(codeLabel);
        header.add(titles, BorderLayout.CENTER);
        badgeHolder.setOpaque(false);
        JButton close = Buttons.icon("xmark", "Đóng chi tiết");
        close.addActionListener(e -> onClose.run());
        JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        east.setOpaque(false);
        east.add(badgeHolder);
        east.add(close);
        header.add(east, BorderLayout.EAST);
        JPanel headerWrap = new JPanel(new BorderLayout());
        headerWrap.setOpaque(false);
        headerWrap.add(header, BorderLayout.CENTER);
        headerWrap.add(divider(), BorderLayout.SOUTH);
        card.add(headerWrap, BorderLayout.NORTH);

        content.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        state = new StateView(scroll(content));
        card.add(state, BorderLayout.CENTER);

        // footer: nút thao tác (ẩn khi không đủ quyền)
        editBtn = Buttons.secondary("Sửa", "pen");
        statusBtn = Buttons.secondary("Đổi trạng thái", "rotate");
        editBtn.addActionListener(e -> { if (current != null) this.onEdit.accept(current); });
        statusBtn.addActionListener(e -> { if (current != null) this.onStatus.accept(current); });
        issueBtn = Buttons.primary("Cấp thẻ", "id-card");
        issueBtn.addActionListener(e -> { if (current != null && this.onIssue != null) this.onIssue.accept(current); });
        issueBtn.setVisible(false);
        issueBanner = buildIssueBanner();
        editBtn.setEnabled(false);
        statusBtn.setEnabled(false);
        this.canIssue = canIssue && onIssue != null;
        if (canUpdate) {
            JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            footer.setOpaque(false);
            footer.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));
            footer.add(editBtn);
            footer.add(statusBtn);
            JPanel footerWrap = new JPanel(new BorderLayout());
            footerWrap.setOpaque(false);
            footerWrap.add(divider(), BorderLayout.NORTH);
            footerWrap.add(footer, BorderLayout.CENTER);
            card.add(footerWrap, BorderLayout.SOUTH);
        }
        add(card, BorderLayout.CENTER);
    }

    /** Khung nhắc "chưa có thẻ" kèm nút Cấp thẻ rộng hết chiều ngang (chỉ hiện khi đủ điều kiện cấp). */
    private JPanel buildIssueBanner() {
        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setOpaque(true);
        p.setBackground(Theme.alpha(Theme.PRIMARY, 22));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.alpha(Theme.PRIMARY, 80)),
                BorderFactory.createEmptyBorder(12, 12, 12, 12)));
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        JLabel t = Theme.label("Cư dân chưa có thẻ", Theme.FONT_BODY, Theme.TEXT);
        t.setFont(t.getFont().deriveFont(Font.BOLD));
        text.add(t);
        text.add(Box.createVerticalStrut(2));
        text.add(Theme.label("Cấp thẻ thông minh cho cư dân này.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY));
        p.add(text, BorderLayout.NORTH);
        issueBtn.setVisible(true);
        p.add(issueBtn, BorderLayout.CENTER);
        p.setAlignmentX(LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 110));
        p.setVisible(false);
        return p;
    }

    /** Nạp (lại) chi tiết của một cư dân. */
    void load(UUID id) {
        final int my = ++seq;
        current = null;
        editBtn.setEnabled(false);
        statusBtn.setEnabled(false);
        issueBanner.setVisible(false);
        state.showLoading("Đang tải chi tiết…");
        Async.run(() -> service.get(id), d -> {
            if (my != seq) return;
            show(d);
        }, e -> {
            if (my != seq) return;
            state.showError(e, () -> load(id));
        });
    }

    /** Hiển thị dữ liệu đã có (không truy vấn). */
    void show(ResidentDetail d) {
        seq++;
        current = d;
        Resident r = d.resident();
        nameLabel.setText(r.fullName());
        codeLabel.setText(r.code());
        badgeHolder.removeAll();
        badgeHolder.add(StatusBadge.of(r.status()));
        badgeHolder.revalidate();
        badgeHolder.repaint();
        editBtn.setEnabled(true);
        statusBtn.setEnabled(true);
        // chưa có thẻ sống + cư dân ACTIVE -> cho cấp thẻ ngay
        issueBanner.setVisible(canIssue && d.currentCard() == null && "ACTIVE".equals(r.status()));
        rebuild(d);
        state.showContent();
    }

    private void rebuild(ResidentDetail d) {
        Resident r = d.resident();
        content.removeAll();

        content.add(issueBanner);   // ngay đầu chi tiết: dễ thấy, không bị cắt như ở chân panel
        content.add(Box.createVerticalStrut(issueBanner.isVisible() ? 16 : 0));
        content.add(photoPanel);
        photoPanel.load(r.id(), r.fullName());
        content.add(Box.createVerticalStrut(16));
        content.add(divider());
        content.add(Box.createVerticalStrut(16));
        content.add(section("Thông tin hồ sơ"));
        content.add(kv("Ngày sinh", date(r.dateOfBirth())));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Giấy tờ", maskId(r.idNumber())));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Điện thoại", r.phone()));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Email", r.email()));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Quan hệ", relationLabel(r.relation())));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Cập nhật", dateTime(r.updatedAt())));
        if (canUpdate && d.currentCard() != null) {
            // thông tin cư dân cũng được lưu (mã hóa AES) trên thẻ; nút này ghi/cập nhật khi hồ sơ đổi
            content.add(Box.createVerticalStrut(10));
            JButton infoBtn = Buttons.secondary("Ghi thông tin lên thẻ", "microchip");
            infoBtn.setToolTipText("Mã hóa AES-128 bằng khóa dẫn xuất từ PIN và lưu thông tin cư dân trên thẻ");
            infoBtn.addActionListener(e -> {
                infoBtn.setEnabled(false);
                InfoCardSync.run(this, r.id(), r.fullName(), () -> infoBtn.setEnabled(true));
            });
            content.add(left(infoBtn));
        }

        content.add(Box.createVerticalStrut(16));
        content.add(divider());
        content.add(Box.createVerticalStrut(16));
        content.add(section("Căn hộ"));
        Apartment a = d.apartment();
        if (a == null) {
            content.add(left(Theme.label("Chưa gán căn hộ", Theme.FONT_BODY, Theme.TEXT_SECONDARY)));
        } else {
            content.add(kv("Căn hộ", a.code()));
            content.add(Box.createVerticalStrut(4));
            content.add(kv("Tòa", a.buildingCode() + " — " + a.buildingName()));
            content.add(Box.createVerticalStrut(4));
            content.add(kv("Tầng", String.valueOf(a.floor())));
            if (a.areaM2() != null) {
                content.add(Box.createVerticalStrut(4));
                content.add(kv("Diện tích", a.areaM2().stripTrailingZeros().toPlainString() + " m²"));
            }
            if (!"ACTIVE".equals(a.status())) {
                content.add(Box.createVerticalStrut(4));
                content.add(kvBadge("Trạng thái", a.status()));
            }
        }

        content.add(Box.createVerticalStrut(16));
        content.add(divider());
        content.add(Box.createVerticalStrut(16));
        content.add(section("Thẻ hiện tại"));
        CardSummary c = d.currentCard();
        if (c == null) {
            content.add(left(Theme.label("Chưa có thẻ đang sử dụng", Theme.FONT_BODY, Theme.TEXT_SECONDARY)));
        } else {
            content.add(kv("Số thẻ", c.cardNumber()));
            content.add(Box.createVerticalStrut(4));
            content.add(kvBadge("Trạng thái", c.status()));
            content.add(Box.createVerticalStrut(4));
            content.add(kv("Khóa", c.keyLabel()));
            content.add(Box.createVerticalStrut(4));
            content.add(kv("Applet", c.appletVersion()));
            content.add(Box.createVerticalStrut(4));
            content.add(kv("Cấp lúc", dateTime(c.issuedAt())));
        }

        content.add(Box.createVerticalStrut(16));
        content.add(divider());
        content.add(Box.createVerticalStrut(16));
        content.add(section("Lịch sử thẻ (" + d.cards().size() + ")"));
        if (d.cards().isEmpty()) {
            content.add(left(Theme.label("Chưa từng được cấp thẻ", Theme.FONT_BODY, Theme.TEXT_SECONDARY)));
        } else {
            for (CardSummary h : d.cards()) {
                content.add(historyRow(h));
                content.add(Box.createVerticalStrut(8));
            }
        }
        content.add(Box.createVerticalGlue());
        content.revalidate();
        content.repaint();
    }

    private JComponent historyRow(CardSummary h) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        JPanel texts = new JPanel();
        texts.setOpaque(false);
        texts.setLayout(new BoxLayout(texts, BoxLayout.Y_AXIS));
        texts.add(Theme.label(h.cardNumber(), Theme.FONT_BODY, Theme.TEXT));
        texts.add(Theme.label(dateTime(h.issuedAt()), Theme.FONT_SMALL, Theme.TEXT_SECONDARY));
        row.add(texts, BorderLayout.CENTER);
        JPanel b = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        b.setOpaque(false);
        b.add(StatusBadge.of(h.status()));
        row.add(b, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return left(row);
    }
}
