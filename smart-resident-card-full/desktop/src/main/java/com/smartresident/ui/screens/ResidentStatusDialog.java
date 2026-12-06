package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.CardSummary;
import com.smartresident.resident.model.ResidentDetail;
import com.smartresident.resident.model.ResidentRow;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Đổi trạng thái cư dân (ACTIVE / INACTIVE / SUSPENDED) kèm lý do. Khi cư dân còn thẻ sống và chuyển sang
 * INACTIVE/SUSPENDED: cảnh báo ngay trong dialog + hỏi xác nhận (Dialogs.confirm) rồi gọi service với confirmCardImpact = true;
 * nếu service vẫn trả INVALID_STATE (dữ liệu thẻ đổi sau khi mở dialog) thì hỏi lại bằng thông báo của service.
 */
final class ResidentStatusDialog extends ResidentBaseDialog {
    private static final int BODY_W = 480;

    private final ResidentService service;
    private final ResidentDetail detail;
    private final List<CardSummary> liveCards = new ArrayList<>();
    private JComboBox<String> cStatus;
    private JTextArea tReason;
    private FormField fReason;
    private Banner warning;
    private boolean confirmed;
    private ResidentRow saved;

    ResidentStatusDialog(Component parent, ResidentService service, ResidentDetail detail) {
        super(parent, "Đổi trạng thái cư dân", "FR-03 • " + detail.resident().code() + " • " + detail.resident().fullName(), BODY_W);
        this.service = service;
        this.detail = detail;
        for (CardSummary c : detail.cards()) if (c.live()) liveCards.add(c);
        setOkText("Xác nhận");
    }

    ResidentRow saved() { return saved; }

    @Override protected JComponent createBody() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        JPanel cur = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        cur.setOpaque(false);
        cur.add(Theme.label("Trạng thái hiện tại:", Theme.FONT_LABEL, Theme.TEXT_SECONDARY));
        cur.add(StatusBadge.of(detail.resident().status()));
        cur.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(cur);
        p.add(Box.createVerticalStrut(12));

        List<String> options = new ArrayList<>();
        for (String s : new String[]{"ACTIVE", "INACTIVE", "SUSPENDED"}) if (!s.equals(detail.resident().status())) options.add(s);
        cStatus = new JComboBox<>(options.toArray(new String[0]));
        FormField fStatus = new FormField("Trạng thái mới", cStatus);
        fStatus.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fStatus);
        p.add(Box.createVerticalStrut(12));

        tReason = new JTextArea(3, 20);
        tReason.setLineWrap(true);
        tReason.setWrapStyleWord(true);
        tReason.putClientProperty("JTextField.placeholderText", "Ví dụ: cư dân chuyển đi, tạm ngưng theo yêu cầu…");
        JScrollPane sp = new JScrollPane(tReason);
        sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        fReason = new FormField("Lý do", sp);
        fReason.component().setMaximumSize(new Dimension(Integer.MAX_VALUE, 90));
        fReason.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fReason);

        warning = new Banner(Theme.Tone.WARNING, warningText(), BODY_W - 40 - 24);
        warning.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(Box.createVerticalStrut(12));
        p.add(warning);

        cStatus.addActionListener(e -> refresh());
        refresh();
        return p;
    }

    private String warningText() {
        StringBuilder sb = new StringBuilder("Cư dân còn thẻ đang sử dụng: ");
        for (int i = 0; i < liveCards.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(liveCards.get(i).cardNumber()).append(" (").append(liveCards.get(i).status()).append(')');
        }
        return sb.append(". Đổi trạng thái sẽ KHÔNG tự khóa thẻ; hãy khóa/thu hồi thẻ riêng nếu cần.").toString();
    }

    private boolean leaving() {
        String s = (String) cStatus.getSelectedItem();
        return "INACTIVE".equals(s) || "SUSPENDED".equals(s);
    }

    private void refresh() {
        boolean needReason = leaving();
        fReason.setRequired(needReason);
        fReason.clearError();
        warning.setVisible(needReason && !liveCards.isEmpty());
        repackLater();
    }

    @Override protected String validateForm() {
        fReason.clearError();
        String reason = tReason.getText().trim();
        if (leaving() && reason.isEmpty()) {
            fReason.setError("Vui lòng nhập lý do khi chuyển sang " + cStatus.getSelectedItem());
            repackLater();
            return "Vui lòng nhập lý do.";
        }
        if (reason.length() > 255) {
            fReason.setError("Lý do tối đa 255 ký tự");
            repackLater();
            return "Lý do quá dài.";
        }
        return null;
    }

    @Override protected boolean onOk() {
        if (leaving() && !liveCards.isEmpty() && !confirmed) {
            if (!Dialogs.confirm(this, "Cư dân còn thẻ đang sử dụng", warningText(), true, "Vẫn đổi trạng thái", "Quay lại")) return false;
            confirmed = true;
        }
        apply();
        return false;
    }

    private void apply() {
        final String ns = (String) cStatus.getSelectedItem();
        final String reason = tReason.getText().trim();
        final boolean confirm = confirmed;
        runAsync(() -> service.changeStatus(detail.resident().id(), ns, reason.isEmpty() ? null : reason, confirm), row -> saved = row);
    }

    @Override protected void afterAsyncError(AppException e) {
        if (e.code() == ErrorCode.INVALID_STATE && !confirmed && leaving()) {
            clearMessage();
            if (Dialogs.confirm(this, "Cư dân còn thẻ đang sử dụng", e.getMessage(), true, "Vẫn đổi trạng thái", "Quay lại")) {
                confirmed = true;
                apply();
                return;
            }
        }
        repackLater();
    }

    /** Chọn sẵn trạng thái mới (dùng cho ảnh minh họa / kiểm thử). */
    void preselect(String status, String reason) {
        cStatus.setSelectedItem(status);
        tReason.setText(reason);
        refresh();
        repackNow();
    }
}
