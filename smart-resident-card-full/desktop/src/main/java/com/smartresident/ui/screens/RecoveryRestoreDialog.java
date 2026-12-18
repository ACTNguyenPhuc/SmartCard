package com.smartresident.ui.screens;

import com.smartresident.cards.model.IssueProgress;
import com.smartresident.cards.model.RestoreResult;
import com.smartresident.cards.service.CardRestoreService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.recovery.RecoveryRequest;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * "Thực hiện khôi phục" (RECOVERY_EXECUTE): nhập mật khẩu KeyStore + đặt thẻ TRỐNG vào đầu đọc -> {@link CardRestoreService#execute}
 * (Recovery Service giải {@code W_recovery}, chuyển Master Key sang thẻ mới, ghi lại bản mã, thu hồi thẻ cũ) -> hiển thị MỘT lần
 * PUK mới rồi xóa. Giai đoạn: INPUT -> RUNNING (danh sách tiến độ từ {@link IssueProgress}) -> DONE (hộp bí mật) / lỗi quay lại INPUT.
 *
 * <p>Đang chạy hoặc chưa xác nhận đã ghi lại PUK thì không đóng được (X/Esc/Hủy bị chặn) để không mất bí mật hiển thị một lần.
 * Mật khẩu KeyStore là char[] được xóa ngay sau khi gửi (service cũng xóa).
 */
final class RecoveryRestoreDialog extends FormDialog {
    private enum Phase { INPUT, RUNNING, DONE }

    private final CardRestoreService service;
    private final RecoveryRequest request;
    private final Consumer<RestoreResult> onDone;

    private Phase phase = Phase.INPUT;
    private boolean allowClose;
    private JPanel holder;
    private JPasswordField pass;
    private FormField fPass;
    private JCheckBox blankInserted;
    private ReaderControlPanel reader;
    private JPanel stepList;
    private JProgressBar bar;
    private RestoreResult result;
    private IssueSecretBox secretBox;
    private final List<String> steps = new ArrayList<>();
    private boolean succeeded;

    RecoveryRestoreDialog(Component parent, CardRestoreService service, RecoveryRequest request, Consumer<RestoreResult> onDone) {
        super(parent, "Thực hiện khôi phục thẻ", "RECOVERY_EXECUTE • " + request.code() + " • thẻ " + request.cardNumber());
        this.service = service;
        this.request = request;
        this.onDone = onDone;
        setOkText("Bắt đầu khôi phục").setCancelText("Hủy").setBodyWidth(600);
    }

    boolean isSucceeded() { return succeeded; }

    // ------------------------------------------------------------------ dựng giao diện
    @Override protected JComponent createBody() {
        holder = new JPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.add(inputPanel(), BorderLayout.CENTER);
        return holder;
    }

    private JComponent inputPanel() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        Banner b = new Banner(Theme.Tone.WARNING, "Các bước: (1) cắm thẻ TRỐNG mới, (2) nhập mật khẩu KeyStore của khóa Recovery, (3) hệ thống chuyển Master Key "
                + "sang thẻ mới, ghi lại dữ liệu đã mã hóa, đăng ký khóa RSA mới (thẻ mới tự sinh, mã hóa bằng Master Key, chỉ dùng được sau khi nhập PIN) và THU HỒI thẻ cũ. Master Key chỉ nằm trong RAM của Recovery Service "
                + "trong lúc thực hiện rồi bị xóa.", 540);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);
        p.add(Box.createVerticalStrut(12));
        JLabel who = new JLabel(Html.wrap("Cư dân: " + request.residentName() + " (" + request.residentCode() + ")  •  Lý do: " + request.reason(), 540));
        who.setFont(Theme.FONT_LABEL);
        who.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(who);
        p.add(Box.createVerticalStrut(12));
        reader = new ReaderControlPanel(true);
        reader.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(reader);
        JComponent sim = reader.simulatorRow();
        sim.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(sim);
        p.add(Box.createVerticalStrut(10));
        blankInserted = new JCheckBox("Tôi đã đặt một thẻ TRỐNG (BLANK) vào đầu đọc");
        blankInserted.setOpaque(false);
        blankInserted.setFont(Theme.FONT_LABEL);
        blankInserted.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(blankInserted);
        p.add(Box.createVerticalStrut(10));
        pass = new JPasswordField();
        pass.putClientProperty("JPasswordField.showRevealButton", true);
        pass.putClientProperty("JTextField.placeholderText", "Mật khẩu KeyStore khóa Recovery");
        pass.setPreferredSize(new Dimension(360, Theme.CONTROL_HEIGHT));
        fPass = new FormField("Mật khẩu KeyStore Recovery", pass).setRequired(true)
                .setHelper("Do quản trị viên giữ riêng; hệ thống không lưu và không ghi log.");
        fPass.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fPass);
        return p;
    }

    private JComponent progressPanel() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JLabel t = Theme.label("Đang khôi phục — vui lòng KHÔNG rút thẻ", Theme.font(14, Font.BOLD), Theme.TEXT);
        t.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(t);
        p.add(Box.createVerticalStrut(10));
        stepList = new JPanel();
        stepList.setOpaque(false);
        stepList.setLayout(new BoxLayout(stepList, BoxLayout.Y_AXIS));
        stepList.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(stepList);
        p.add(Box.createVerticalStrut(10));
        bar = new JProgressBar();
        bar.setIndeterminate(true);
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 4));
        p.add(bar);
        return p;
    }

    private JComponent donePanel(RestoreResult r) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.add(new JLabel(com.smartresident.ui.theme.Icons.get("circle-check", 30, Theme.SUCCESS)));
        head.add(Theme.label("Khôi phục thành công — thẻ mới " + r.cardNumber(), Theme.font(14, Font.BOLD), Theme.TEXT));
        p.add(head);
        p.add(Box.createVerticalStrut(10));
        Banner warn = new Banner(Theme.Tone.WARNING, "PUK MỚI chỉ hiển thị MỘT lần bên dưới và không được lưu. Ghi lại ngay rồi giao cho ban quản lý. "
                + "Thẻ mới đang dùng PIN mặc định: cư dân phải đổi PIN ở lần đăng nhập đầu. PIN và PUK của thẻ cũ không còn dùng được.", 540);
        warn.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(warn);
        p.add(Box.createVerticalStrut(10));
        secretBox = new IssueSecretBox(new String[]{"PUK mới (mã mở khóa)"}, new char[][]{r.secrets().puk()}, null);
        secretBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(secretBox);
        p.add(Box.createVerticalStrut(10));
        JButton export = Buttons.secondary("Xuất file PUK (.txt)", "file-export");
        export.addActionListener(e -> exportPuk(r));
        JPanel ex = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        ex.setOpaque(false);
        ex.setAlignmentX(Component.LEFT_ALIGNMENT);
        ex.add(export);
        p.add(ex);
        p.add(Box.createVerticalStrut(6));
        p.add(RecoveryDialogs.wrapped("File xuất ra chứa PUK dạng chữ rõ: chỉ giao cho người có thẩm quyền, cất nơi an toàn và xóa sau khi dùng. "
                + "File không chứa PIN (PIN mặc định là hằng số công khai).", 540));
        for (String w : r.warnings()) {
            p.add(Box.createVerticalStrut(8));
            Banner wb = new Banner(Theme.Tone.INFO, w, 540);
            wb.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(wb);
        }
        return p;
    }

    private void exportPuk(RestoreResult r) {
        if (secretBox == null || secretBox.isWiped()) return;
        char[] puk = secretBox.copyOf(0);
        if (puk == null) return;
        SecretExport.export(this, "Xuất PUK ra file", "PUK_" + r.cardNumber() + ".txt",
                "SMART RESIDENT CARD - PUK THẺ KHÔI PHỤC",
                new String[]{"Số thẻ", "Cư dân", "PUK"},
                new char[][]{r.cardNumber().toCharArray(), (request.residentName() + " (" + request.residentCode() + ")").toCharArray(), puk},
                "LƯU Ý: PUK dùng để mở khóa PIN - giao cho Ban quản lý giữ. File chứa thông tin mật dạng chữ rõ:",
                "cất nơi an toàn và xóa file ngay sau khi đã lưu vào nơi bảo mật.");
    }

    // ------------------------------------------------------------------ luồng
    @Override protected String validateForm() {
        if (phase == Phase.DONE) return null;
        if (phase != Phase.INPUT) return "Đang xử lý, vui lòng chờ.";
        fPass.clearError();
        if (!blankInserted.isSelected()) return "Hãy đặt thẻ TRỐNG vào đầu đọc và đánh dấu xác nhận.";
        char[] a = pass.getPassword();
        try {
            if (a.length == 0) { fPass.setError("Vui lòng nhập mật khẩu KeyStore"); return "Vui lòng kiểm tra lại các trường được đánh dấu."; }
            return null;
        } finally {
            Arrays.fill(a, '\0');
        }
    }

    @Override protected boolean onOk() {
        if (phase == Phase.DONE) {
            allowClose = true;
            return true;
        }
        final char[] a = pass.getPassword();
        pass.setText("");
        phase = Phase.RUNNING;
        steps.clear();
        setOkEnabled(false);
        if (reader != null) reader.detach();
        swap(progressPanel());
        final IssueProgress progress = (code, message) -> SwingUtilities.invokeLater(() -> addStep(message));
        Async.run(() -> {
            try {
                return service.execute(request.id(), a, progress);
            } finally {
                Arrays.fill(a, '\0');
            }
        }, r -> {
            result = r;
            succeeded = true;
            phase = Phase.DONE;
            swap(donePanel(r));
            setOkText("Đã ghi lại PUK — Đóng");
            setOkEnabled(true);
            if (onDone != null) onDone.accept(r);
        }, e -> {
            phase = Phase.INPUT;
            swap(inputPanel());
            setOkEnabled(true);
            showError(failMessage(e));
        });
        return false;
    }

    private static String failMessage(AppException e) {
        if (e.code() == ErrorCode.RECOVERY_KEYSTORE_ERROR) {
            return e.getMessage() + " Thẻ cũ chưa bị thu hồi; kiểm tra lại mật khẩu rồi thử lại.";
        }
        if (e.code() == ErrorCode.PERMISSION_DENIED || e.code() == ErrorCode.INVALID_STATE || e.code() == ErrorCode.RECOVERY_EXPIRED
                || e.code() == ErrorCode.SEPARATION_OF_DUTIES) {
            return e.userMessage();
        }
        return e.userMessage() + " Nếu thẻ trống đã bị ghi một phần, hãy thay một thẻ trống khác trước khi thử lại.";
    }

    private void addStep(String message) {
        if (stepList == null) return;
        steps.add(message);
        stepList.removeAll();
        for (int i = 0; i < steps.size(); i++) {
            boolean last = i == steps.size() - 1 && phase == Phase.RUNNING;
            JLabel l = new JLabel((last ? "…  " : "✓  ") + steps.get(i));
            l.setFont(last ? Theme.font(13, Font.BOLD) : Theme.FONT_LABEL);
            l.setForeground(last ? Theme.TEXT : Theme.SUCCESS);
            l.setAlignmentX(Component.LEFT_ALIGNMENT);
            l.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
            stepList.add(l);
        }
        stepList.revalidate();
        stepList.repaint();
        pack();
    }

    private void swap(JComponent c) {
        holder.removeAll();
        holder.add(c, BorderLayout.CENTER);
        holder.revalidate();
        holder.repaint();
        pack();
    }

    /** Chặn đóng khi đang chạy hoặc chưa xác nhận đã ghi lại PUK. Thành công/hủy ở giai đoạn nhập thì đóng bình thường. */
    @Override public void dispose() {
        if (phase == Phase.RUNNING) return;
        if (phase == Phase.DONE && !allowClose) return;
        if (secretBox != null) secretBox.wipe();
        if (result != null) result.wipe();
        if (pass != null) pass.setText("");
        if (reader != null) reader.detach();
        super.dispose();
    }

    /** Biến thể chụp ảnh: dựng sẵn màn hình kết quả với giá trị mẫu (không phải bí mật thật). */
    void previewDone(RestoreResult r) {
        phase = Phase.DONE;
        swap(donePanel(r));
        setOkText("Đã ghi lại PUK — Đóng");
    }
}
