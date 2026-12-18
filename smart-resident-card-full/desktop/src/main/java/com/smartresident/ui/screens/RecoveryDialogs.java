package com.smartresident.ui.screens;

import com.smartresident.cards.model.CardRow;
import com.smartresident.cards.service.CardQueryService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.recovery.RecoveryKeyService;
import com.smartresident.recovery.RecoveryKeyService.RecoveryKeyInfo;
import com.smartresident.recovery.RecoveryKeyStore;
import com.smartresident.recovery.RecoveryRequest;
import com.smartresident.recovery.RecoveryRequestService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Các hộp thoại nhỏ của màn "Khôi phục thẻ" (UI không chứa SQL/APDU: mọi thao tác qua service, chạy bằng {@code runAsync}). */
final class RecoveryDialogs {
    private RecoveryDialogs() {}

    private static final Set<String> RECOVERABLE = Set.of("ACTIVE", "BLOCKED", "PENDING");

    private static JPasswordField pw(String placeholder) {
        JPasswordField f = new JPasswordField();
        f.putClientProperty("JPasswordField.showRevealButton", true);
        f.putClientProperty("JTextField.placeholderText", placeholder);
        f.setPreferredSize(new Dimension(320, Theme.CONTROL_HEIGHT));
        return f;
    }

    private static JPanel vbox() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }

    private static void addTo(JPanel p, JComponent c, int gap) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(c);
        p.add(Box.createVerticalStrut(gap));
    }

    // =========================================================================================== nhập văn bản / ghi chú

    /** Hộp nhập một đoạn văn bản (lý do / ghi chú); {@code required=false} cho phép để trống. Trả null nếu hủy. */
    static String prompt(Component parent, String title, String subtitle, String banner, Theme.Tone tone, String label,
                         String placeholder, boolean required, String okText, boolean danger) {
        PromptDialog d = new PromptDialog(parent, title, subtitle, banner, tone, label, placeholder, required);
        d.setOkText(okText).setOkDanger(danger).setBodyWidth(500);
        return d.showDialog() ? d.text : null;
    }

    private static final class PromptDialog extends FormDialog {
        private final String banner, label, placeholder;
        private final Theme.Tone tone;
        private final boolean required;
        private JTextArea area;
        private FormField field;
        String text;

        PromptDialog(Component parent, String title, String subtitle, String banner, Theme.Tone tone, String label, String placeholder, boolean required) {
            super(parent, title, subtitle);
            this.banner = banner;
            this.tone = tone == null ? Theme.Tone.INFO : tone;
            this.label = label;
            this.placeholder = placeholder;
            this.required = required;
        }

        @Override protected JComponent createBody() {
            JPanel p = vbox();
            if (banner != null) addTo(p, new Banner(tone, banner, 440), 12);
            area = new JTextArea(3, 20);
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
            if (placeholder != null) area.putClientProperty("JTextField.placeholderText", placeholder);
            JScrollPane sp = new JScrollPane(area);
            sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            field = new FormField(label, sp).setRequired(required);
            field.component().setPreferredSize(new Dimension(440, 80));
            addTo(p, field, 0);
            return p;
        }

        @Override protected String validateForm() {
            field.clearError();
            String t = area.getText().trim();
            if (required && t.isEmpty()) { field.setError("Vui lòng nhập " + label.toLowerCase()); return null; }
            if (t.length() > 255) { field.setError("Tối đa 255 ký tự"); return null; }
            return null;
        }

        @Override protected boolean onOk() {
            String t = area.getText().trim();
            if (required && t.isEmpty()) return false;
            if (t.length() > 255) return false;
            text = t;
            return true;
        }
    }

    // =========================================================================================== tạo yêu cầu

    /** Tạo yêu cầu khôi phục: chọn thẻ + lý do + xác minh danh tính. */
    static final class CreateRequestDialog extends FormDialog {
        private final RecoveryRequestService service;
        private final CardQueryService cards = new CardQueryService();
        private final Consumer<RecoveryRequest> onCreated;
        private JTextField search;
        private DefaultListModel<CardRow> model;
        private JList<CardRow> list;
        private JTextField reason;
        private JCheckBox verified;
        private JTextArea note;
        private FormField fCard, fReason, fNote;
        private javax.swing.Timer debounce;
        private long seq;
        private JLabel status;

        CreateRequestDialog(Component parent, RecoveryRequestService service, Consumer<RecoveryRequest> onCreated) {
            super(parent, "Tạo yêu cầu khôi phục thẻ", "RECOVERY_REQUEST • Mất thẻ / hỏng thẻ — cần ADMIN khác phê duyệt");
            this.service = service;
            this.onCreated = onCreated;
            setOkText("Gửi yêu cầu").setBodyWidth(560);
        }

        @Override protected JComponent createBody() {
            JPanel p = vbox();
            addTo(p, new Banner(Theme.Tone.INFO, "Chỉ thẻ đã có ký quỹ khóa Recovery (cấp từ phiên bản v2) mới khôi phục được. Hãy đối chiếu giấy tờ tùy thân "
                    + "của cư dân trước. Yêu cầu sẽ chờ một ADMIN KHÁC (không phải bạn) phê duyệt.", 500), 12);
            search = new JTextField();
            search.putClientProperty("JTextField.placeholderText", "Tìm theo số thẻ, mã hoặc tên cư dân…");
            search.putClientProperty("JTextField.leadingIcon", Icons.get("magnifying-glass", 14, Theme.TEXT_DISABLED));
            search.putClientProperty("JTextField.showClearButton", true);
            search.setPreferredSize(new Dimension(480, Theme.CONTROL_HEIGHT));
            model = new DefaultListModel<>();
            list = new JList<>(model);
            list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            list.setFixedCellHeight(32);
            list.setCellRenderer((l, v, i, sel, foc) -> {
                JLabel lb = new JLabel(v.cardNumber() + "  •  " + v.residentName() + " (" + v.residentCode() + ")  •  " + v.status());
                lb.setOpaque(true);
                lb.setFont(Theme.FONT_LABEL);
                lb.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                lb.setBackground(sel ? Theme.TABLE_SELECTION : Theme.SURFACE);
                lb.setForeground(Theme.TEXT);
                return lb;
            });
            JScrollPane sp = new JScrollPane(list);
            sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            sp.setPreferredSize(new Dimension(480, 130));
            JPanel pick = vbox();
            addTo(pick, search, 6);
            addTo(pick, sp, 4);
            status = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
            addTo(pick, status, 0);
            fCard = new FormField("Thẻ cần khôi phục", pick).setRequired(true);
            addTo(p, fCard, 8);
            reason = new JTextField();
            reason.putClientProperty("JTextField.placeholderText", "Ví dụ: Cư dân báo mất thẻ ngày …");
            reason.setPreferredSize(new Dimension(480, Theme.CONTROL_HEIGHT));
            fReason = new FormField("Lý do khôi phục", reason).setRequired(true);
            addTo(p, fReason, 8);
            verified = new JCheckBox("Đã xác minh danh tính cư dân (đối chiếu giấy tờ tùy thân)");
            verified.setOpaque(false);
            verified.setFont(Theme.FONT_LABEL);
            addTo(p, verified, 6);
            note = new JTextArea(3, 20);
            note.setLineWrap(true);
            note.setWrapStyleWord(true);
            note.putClientProperty("JTextField.placeholderText", "Loại giấy tờ, số hiệu (4 số cuối), người xác minh…");
            JScrollPane nsp = new JScrollPane(note);
            nsp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            nsp.setPreferredSize(new Dimension(480, 72));
            fNote = new FormField("Ghi chú xác minh danh tính", nsp).setRequired(true);
            addTo(p, fNote, 0);

            debounce = new javax.swing.Timer(300, e -> load());
            debounce.setRepeats(false);
            search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            });
            if (!Guard.can(Permission.CARD_VIEW)) {
                search.setEnabled(false);
                status.setText("Tài khoản của bạn không có quyền tra cứu thẻ (CARD_VIEW): nhờ Quản lý/Admin tạo yêu cầu thay.");
            } else {
                load();
            }
            return p;
        }

        private void load() {
            final long my = ++seq;
            final String q = search.getText().trim();
            status.setText("Đang tìm…");
            Async.run(() -> cards.search(q, null, 1, 40), page -> {
                if (my != seq) return;
                CardRow keep = list.getSelectedValue();
                model.clear();
                for (CardRow r : page.items()) if (RECOVERABLE.contains(r.status())) model.addElement(r);
                if (keep != null) for (int i = 0; i < model.size(); i++) if (model.get(i).cardId().equals(keep.cardId())) list.setSelectedIndex(i);
                status.setText(model.isEmpty() ? "Không có thẻ nào có thể khôi phục (ACTIVE/BLOCKED/PENDING)." : model.size() + " thẻ");
            }, e -> { if (my == seq) status.setText(e.getMessage()); });
        }

        @Override protected String validateForm() {
            fCard.clearError(); fReason.clearError(); fNote.clearError();
            boolean ok = true;
            if (list.getSelectedValue() == null) { fCard.setError("Chọn một thẻ trong danh sách"); ok = false; }
            if (reason.getText().trim().isEmpty()) { fReason.setError("Vui lòng nhập lý do"); ok = false; }
            if (!verified.isSelected()) { ok = false; return "Phải xác minh danh tính cư dân trước khi tạo yêu cầu."; }
            if (note.getText().trim().isEmpty()) { fNote.setError("Vui lòng ghi chú cách xác minh danh tính"); ok = false; }
            return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
        }

        @Override protected boolean onOk() {
            final CardRow card = list.getSelectedValue();
            final String why = reason.getText().trim(), idNote = note.getText().trim();
            runAsync(() -> service.create(card.cardId(), why, true, idNote), onCreated);
            return false;
        }

        @Override protected void afterAsyncError(AppException e) {
            if (e.code() == ErrorCode.VALIDATION_ERROR) fReason.setError(e.getMessage());
        }

        @Override protected void onClosed() { if (debounce != null) debounce.stop(); }
    }

    // =========================================================================================== khóa Recovery

    /** Tạo khóa Recovery đầu tiên (mật khẩu KeyStore nhập hai lần, tối thiểu 12 ký tự). */
    static final class FirstKeyDialog extends FormDialog {
        private final RecoveryKeyService service;
        private final Consumer<RecoveryKeyInfo> onDone;
        private final String storePath;
        private JPasswordField pass, confirm;
        private FormField fPass, fConfirm;

        FirstKeyDialog(Component parent, RecoveryKeyService service, String storePath, Consumer<RecoveryKeyInfo> onDone) {
            super(parent, "Tạo khóa Recovery đầu tiên", "RECOVERY_KEY_MANAGE • RSA-2048 • lưu trong KeyStore PKCS12");
            this.service = service;
            this.storePath = storePath;
            this.onDone = onDone;
            setOkText("Tạo khóa").setBodyWidth(540);
        }

        @Override protected JComponent createBody() {
            JPanel p = vbox();
            addTo(p, new Banner(Theme.Tone.WARNING, "Khóa riêng sẽ được ghi vào KeyStore mô phỏng HSM tại " + storePath + ", bảo vệ bằng mật khẩu bạn nhập "
                    + "dưới đây. MẤT MẬT KHẨU hoặc file này = KHÔNG khôi phục được thẻ nào đã ký quỹ. Hệ thống không lưu mật khẩu.", 480), 12);
            pass = pw("Tối thiểu " + RecoveryKeyStore.MIN_PASSPHRASE_LENGTH + " ký tự");
            confirm = pw("Nhập lại mật khẩu KeyStore");
            fPass = new FormField("Mật khẩu KeyStore", pass).setRequired(true)
                    .setHelper("Tối thiểu " + RecoveryKeyStore.MIN_PASSPHRASE_LENGTH + " ký tự; nên dùng cụm từ dài, khác mật khẩu đăng nhập.");
            fConfirm = new FormField("Nhập lại mật khẩu", confirm).setRequired(true);
            addTo(p, fPass, 10);
            addTo(p, fConfirm, 0);
            return p;
        }

        @Override protected String validateForm() {
            fPass.clearError(); fConfirm.clearError();
            char[] a = pass.getPassword(), b = confirm.getPassword();
            try {
                boolean ok = true;
                if (a.length < RecoveryKeyStore.MIN_PASSPHRASE_LENGTH) {
                    fPass.setError("Mật khẩu tối thiểu " + RecoveryKeyStore.MIN_PASSPHRASE_LENGTH + " ký tự (đang nhập " + a.length + ")");
                    ok = false;
                }
                if (ok && !RecoveryKeyStore.isAsciiPrintable(a)) {
                    fPass.setError(RecoveryKeyStore.ASCII_ONLY_MESSAGE);
                    ok = false;
                }
                if (!Arrays.equals(a, b)) { fConfirm.setError("Mật khẩu nhập lại không khớp"); ok = false; }
                return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
            } finally {
                Arrays.fill(a, '\0'); Arrays.fill(b, '\0');
            }
        }

        @Override protected boolean onOk() {
            final char[] a = pass.getPassword();
            pass.setText(""); confirm.setText("");
            runAsync(() -> {
                try { return service.generateFirstKey(a); } finally { Arrays.fill(a, '\0'); }
            }, onDone);
            return false;
        }

        @Override protected void afterAsyncError(AppException e) {
            if (e.code() == ErrorCode.VALIDATION_ERROR) fPass.setError(e.getMessage());
        }

        @Override protected void onClosed() { if (pass != null) { pass.setText(""); confirm.setText(""); } }
    }

    /** Xoay khóa: mật khẩu KeyStore + lý do. Mọi ký quỹ ACTIVE được mã hóa lại bằng khóa mới trong một transaction. */
    static final class RotateDialog extends FormDialog {
        private final RecoveryKeyService service;
        private final int escrows;
        private final Consumer<RecoveryKeyInfo> onDone;
        private JPasswordField pass;
        private JTextField reason;
        private FormField fPass, fReason;

        RotateDialog(Component parent, RecoveryKeyService service, int escrows, Consumer<RecoveryKeyInfo> onDone) {
            super(parent, "Xoay khóa Recovery", "RECOVERY_KEY_MANAGE • khóa cũ chuyển RETIRED");
            this.service = service;
            this.escrows = escrows;
            this.onDone = onDone;
            setOkText("Xoay khóa").setBodyWidth(540);
        }

        @Override protected JComponent createBody() {
            JPanel p = vbox();
            addTo(p, new Banner(Theme.Tone.INFO, "Hệ thống tạo khóa mới, dùng khóa cũ để giải rồi mã hóa lại " + escrows + " bản ký quỹ (W_recovery) "
                    + "bằng khóa mới — không cần cắm thẻ. Nếu thiếu khóa riêng trong KeyStore, toàn bộ thao tác bị hủy (không có trạng thái nửa vời).", 480), 12);
            pass = pw("Mật khẩu KeyStore hiện tại");
            reason = new JTextField();
            reason.putClientProperty("JTextField.placeholderText", "Ví dụ: Xoay định kỳ 12 tháng");
            reason.setPreferredSize(new Dimension(320, Theme.CONTROL_HEIGHT));
            fPass = new FormField("Mật khẩu KeyStore", pass).setRequired(true);
            fReason = new FormField("Lý do xoay khóa", reason).setRequired(true);
            addTo(p, fPass, 10);
            addTo(p, fReason, 0);
            return p;
        }

        @Override protected String validateForm() {
            fPass.clearError(); fReason.clearError();
            boolean ok = true;
            char[] a = pass.getPassword();
            if (a.length == 0) { fPass.setError("Vui lòng nhập mật khẩu KeyStore"); ok = false; }
            Arrays.fill(a, '\0');
            if (reason.getText().trim().isEmpty()) { fReason.setError("Vui lòng nhập lý do"); ok = false; }
            return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
        }

        @Override protected boolean onOk() {
            final char[] a = pass.getPassword();
            final String why = reason.getText().trim();
            pass.setText("");
            runAsync(() -> {
                try { return service.rotate(a, why); } finally { Arrays.fill(a, '\0'); }
            }, onDone);
            return false;
        }

        @Override protected void afterAsyncError(AppException e) {
            if (e.code() == ErrorCode.RECOVERY_KEYSTORE_ERROR) fPass.setError("Không mở được KeyStore: kiểm tra mật khẩu");
        }

        @Override protected void onClosed() { if (pass != null) pass.setText(""); }
    }

    /** Thu hồi khóa: lý do bắt buộc; còn ký quỹ thì phải xác nhận "force"; tùy chọn xóa luôn khóa riêng khỏi KeyStore. */
    static final class RevokeDialog extends FormDialog {
        private final RecoveryKeyService service;
        private final RecoveryKeyInfo key;
        private final Runnable onDone;
        private JTextField reason;
        private JCheckBox force, destroy;
        private JPasswordField pass;
        private FormField fReason, fPass;

        RevokeDialog(Component parent, RecoveryKeyService service, RecoveryKeyInfo key, Runnable onDone) {
            super(parent, "Thu hồi khóa Recovery", "RECOVERY_KEY_MANAGE • " + key.alias());
            this.service = service;
            this.key = key;
            this.onDone = onDone;
            setOkText("Thu hồi khóa").setOkDanger(true).setBodyWidth(560);
        }

        @Override protected JComponent createBody() {
            JPanel p = vbox();
            String msg = key.activeEscrows() > 0
                    ? "Còn " + key.activeEscrows() + " thẻ đang ký quỹ bằng khóa này. Nên XOAY khóa trước để chuyển ký quỹ sang khóa mới. Nếu vẫn thu hồi, "
                    + "các thẻ đó sẽ KHÔNG khôi phục được khi mất thẻ cho tới khi cấp lại thẻ."
                    : "Khóa đã thu hồi không còn dùng để khôi phục và không hoàn tác được.";
            addTo(p, new Banner(Theme.Tone.DANGER, msg, 500), 12);
            reason = new JTextField();
            reason.putClientProperty("JTextField.placeholderText", "Ví dụ: Nghi ngờ lộ mật khẩu KeyStore");
            reason.setPreferredSize(new Dimension(420, Theme.CONTROL_HEIGHT));
            fReason = new FormField("Lý do thu hồi", reason).setRequired(true);
            addTo(p, fReason, 8);
            if (key.activeEscrows() > 0) {
                force = new JCheckBox("Tôi hiểu " + key.activeEscrows() + " thẻ sẽ không khôi phục được và vẫn muốn thu hồi");
                force.setOpaque(false);
                force.setFont(Theme.FONT_LABEL);
                addTo(p, force, 6);
            }
            destroy = new JCheckBox("Xóa luôn khóa riêng khỏi KeyStore (không thể hoàn tác)");
            destroy.setOpaque(false);
            destroy.setFont(Theme.FONT_LABEL);
            addTo(p, destroy, 6);
            pass = pw("Mật khẩu KeyStore (chỉ cần khi xóa khóa riêng)");
            fPass = new FormField("Mật khẩu KeyStore", pass);
            fPass.setVisible(false);
            destroy.addActionListener(e -> { fPass.setVisible(destroy.isSelected()); SwingUtilities.invokeLater(this::pack); });
            addTo(p, fPass, 0);
            return p;
        }

        @Override protected String validateForm() {
            fReason.clearError(); fPass.clearError();
            boolean ok = true;
            if (reason.getText().trim().isEmpty()) { fReason.setError("Vui lòng nhập lý do thu hồi"); ok = false; }
            if (force != null && !force.isSelected()) return "Cần xác nhận rằng các thẻ đang ký quỹ sẽ không khôi phục được.";
            if (destroy.isSelected()) {
                char[] a = pass.getPassword();
                if (a.length == 0) { fPass.setError("Nhập mật khẩu KeyStore để xóa khóa riêng"); ok = false; }
                Arrays.fill(a, '\0');
            }
            return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
        }

        @Override protected boolean onOk() {
            final String why = reason.getText().trim();
            final boolean f = force != null && force.isSelected();
            final char[] a = destroy.isSelected() ? pass.getPassword() : null;
            pass.setText("");
            runAsync(() -> {
                try {
                    service.revoke(key.id(), why, f, a);
                    return Boolean.TRUE;
                } finally {
                    if (a != null) Arrays.fill(a, '\0');
                }
            }, ok -> { if (onDone != null) onDone.run(); });
            return false;
        }

        @Override protected void onClosed() { if (pass != null) pass.setText(""); }
    }

    // =========================================================================================== tiện ích hiển thị

    /** Chi tiết yêu cầu dạng văn bản ngắn cho dialog xác nhận. */
    static String summary(RecoveryRequest r) {
        return r.code() + " • thẻ " + r.cardNumber() + " • " + r.residentName() + " (" + r.residentCode() + ")";
    }

    static JLabel wrapped(String text, int width) {
        JLabel l = new JLabel(Html.wrap(text, width));
        l.setFont(Theme.FONT_SMALL);
        l.setForeground(Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    /** Tạo danh sách phụ trợ (dùng cho kiểm thử giao diện). */
    static List<String> statuses() {
        return new ArrayList<>(List.of("Tất cả", "REQUESTED", "APPROVED", "REJECTED", "EXECUTED", "CANCELLED"));
    }
}
