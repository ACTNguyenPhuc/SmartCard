package com.smartresident.ui.screens;

import com.smartresident.resident.model.ApartmentRow;
import com.smartresident.resident.model.ResidentRow;
import com.smartresident.resident.service.ApartmentService;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.smartresident.ui.screens.ResidentUiKit.*;

/**
 * Panel chi tiết căn hộ (bên phải bảng UI-04): thông tin căn + danh sách cư dân đang liên kết ({@code ApartmentService.residentsOf}).
 * Nút Sửa / Chuyển INACTIVE|ACTIVE chỉ hiện khi {@code canManage}. Không có nút Xóa (FR-04).
 */
final class ApartmentDetailPanel extends JPanel {
    static final int WIDTH = 340;

    /** Dữ liệu panel: hàng căn hộ + cư dân liên kết. */
    record Data(ApartmentRow row, List<ResidentRow> residents) {}

    private final ApartmentService service;
    private final Consumer<ApartmentRow> onEdit, onToggle;
    private final StateView state;
    private final VPanel content = new VPanel();
    private final JLabel codeLabel = Theme.label(" ", Theme.FONT_SECTION, Theme.TEXT);
    private final JLabel subLabel = Theme.label(" ", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JPanel badgeHolder = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
    private final JButton editBtn, toggleBtn;
    private ApartmentRow current;
    private int seq;

    ApartmentDetailPanel(ApartmentService service, boolean canManage, Consumer<ApartmentRow> onEdit,
                         Consumer<ApartmentRow> onToggle, Runnable onClose) {
        super(new BorderLayout());
        this.service = service;
        this.onEdit = onEdit;
        this.onToggle = onToggle;
        setOpaque(false);
        setPreferredSize(new Dimension(WIDTH, 10));

        JPanel card = Panels.card(new BorderLayout(), 0);

        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.setBorder(BorderFactory.createEmptyBorder(16, 16, 12, 8));
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        titles.add(codeLabel);
        titles.add(Box.createVerticalStrut(2));
        titles.add(subLabel);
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

        editBtn = Buttons.secondary("Sửa", "pen");
        toggleBtn = Buttons.secondary("Chuyển INACTIVE", "ban");
        editBtn.addActionListener(e -> { if (current != null) this.onEdit.accept(current); });
        toggleBtn.addActionListener(e -> { if (current != null) this.onToggle.accept(current); });
        editBtn.setEnabled(false);
        toggleBtn.setEnabled(false);
        if (canManage) {
            JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            footer.setOpaque(false);
            footer.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));
            footer.add(editBtn);
            footer.add(toggleBtn);
            JPanel footerWrap = new JPanel(new BorderLayout());
            footerWrap.setOpaque(false);
            footerWrap.add(divider(), BorderLayout.NORTH);
            footerWrap.add(footer, BorderLayout.CENTER);
            card.add(footerWrap, BorderLayout.SOUTH);
        }
        add(card, BorderLayout.CENTER);
    }

    void load(UUID id) {
        final int my = ++seq;
        current = null;
        editBtn.setEnabled(false);
        toggleBtn.setEnabled(false);
        state.showLoading("Đang tải chi tiết…");
        Async.run(() -> new Data(service.get(id), service.residentsOf(id)), d -> {
            if (my != seq) return;
            show(d);
        }, e -> {
            if (my != seq) return;
            state.showError(e, () -> load(id));
        });
    }

    void show(Data d) {
        seq++;
        ApartmentRow r = d.row();
        current = r;
        codeLabel.setText(r.code());
        subLabel.setText("Tòa " + r.buildingCode() + " • Tầng " + r.floor());
        badgeHolder.removeAll();
        badgeHolder.add(StatusBadge.of(r.status()));
        badgeHolder.revalidate();
        badgeHolder.repaint();
        editBtn.setEnabled(true);
        toggleBtn.setEnabled(true);
        boolean active = "ACTIVE".equals(r.status());
        toggleBtn.setText(active ? "Chuyển INACTIVE" : "Kích hoạt lại");
        toggleBtn.setIcon(com.smartresident.ui.theme.Icons.get(active ? "ban" : "circle-check", 14, Theme.TEXT));
        rebuild(d);
        state.showContent();
    }

    private void rebuild(Data d) {
        ApartmentRow r = d.row();
        content.removeAll();
        content.add(section("Thông tin căn hộ"));
        content.add(kv("Tòa", r.buildingCode() + " — " + r.buildingName()));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Tầng", String.valueOf(r.floor())));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Mã căn", r.code()));
        content.add(Box.createVerticalStrut(4));
        content.add(kv("Diện tích", r.areaM2() == null ? null : r.areaM2().stripTrailingZeros().toPlainString() + " m²"));
        content.add(Box.createVerticalStrut(4));
        content.add(kvBadge("Trạng thái", r.status()));

        content.add(Box.createVerticalStrut(16));
        content.add(divider());
        content.add(Box.createVerticalStrut(16));
        content.add(section("Cư dân liên kết (" + d.residents().size() + ")"));
        if (d.residents().isEmpty()) {
            content.add(left(Theme.label("Chưa có cư dân nào liên kết", Theme.FONT_BODY, Theme.TEXT_SECONDARY)));
        } else {
            for (ResidentRow x : d.residents()) {
                content.add(residentRow(x));
                content.add(Box.createVerticalStrut(8));
            }
        }
        if (!"ACTIVE".equals(r.status())) {
            content.add(Box.createVerticalStrut(8));
            content.add(left(Theme.label("Căn hộ INACTIVE: không thể gán thêm cư dân mới.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY)));
        }
        content.add(Box.createVerticalGlue());
        content.revalidate();
        content.repaint();
    }

    private JComponent residentRow(ResidentRow x) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        JPanel texts = new JPanel();
        texts.setOpaque(false);
        texts.setLayout(new BoxLayout(texts, BoxLayout.Y_AXIS));
        texts.add(Theme.label(x.fullName(), Theme.FONT_LABEL, Theme.TEXT));
        texts.add(Theme.label(x.code() + " • " + relationLabel(x.relation()), Theme.FONT_SMALL, Theme.TEXT_SECONDARY));
        row.add(texts, BorderLayout.CENTER);
        JPanel badges = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        badges.setOpaque(false);
        if (x.cardStatus() != null) badges.add(StatusBadge.of(x.cardStatus()));
        if (!"ACTIVE".equals(x.status())) badges.add(StatusBadge.of(x.status()));
        row.add(badges, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return left(row);
    }
}
