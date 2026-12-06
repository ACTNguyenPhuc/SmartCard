package com.smartresident.ui.screens;

import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardState;
import com.smartresident.card.CardStateListener;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.parcel.model.HandoverResult;
import com.smartresident.parcel.model.ParcelRow;
import com.smartresident.parcel.service.ParcelService;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.ReaderChip;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;

/**
 * Dialog "Xác nhận bàn giao bưu phẩm" (FR-22): hiển thị bưu phẩm để đối chiếu, trạng thái thẻ/reader (kèm điều khiển thẻ ảo
 * khi dùng reader mô phỏng), ô nhập PIN. Bấm xác nhận -> {@link ParcelService#handoverWithCard} chạy ở luồng nền.
 * Lỗi (PIN sai, thẻ khóa, người nhận không khớp, chữ ký sai...) hiện ngay trong dialog và dialog KHÔNG đóng;
 * chỉ thành công mới đóng. PIN không được log, mảng char[] bị xóa sau dùng (service cũng xóa).
 */
public final class ParcelHandoverDialog extends FormDialog {
    private final ParcelService svc;
    private final ParcelRow parcel;
    private final Runnable onAttempt;
    private Boolean signatureRequired;

    private JPasswordField pin;
    private FormField pinField;
    private ReaderChip stateChip;
    private JLabel readerLabel, triesLabel, sigNote;
    private JButton insertBtn, removeBtn;
    private final CardStateListener listener = (s, reader) -> SwingUtilities.invokeLater(() -> refreshCard(s, reader));
    private HandoverResult result;
    private boolean locked;

    /**
     * @param onAttempt gọi (trên EDT) sau MỖI lần bấm xác nhận kết thúc, thành công hay thất bại — để màn hình nạp lại lịch sử
     *                  (lần bị từ chối cũng được ghi lại).
     * @param signatureRequired null = tự hỏi service (nền).
     */
    public ParcelHandoverDialog(Component parent, ParcelService svc, ParcelRow parcel, Boolean signatureRequired, Runnable onAttempt) {
        super(parent, "Xác nhận bàn giao bưu phẩm", "FR-22 • " + parcel.parcelCode());
        this.svc = svc;
        this.parcel = parcel;
        this.signatureRequired = signatureRequired;
        this.onAttempt = onAttempt == null ? () -> {} : onAttempt;
        setOkText("Xác nhận bàn giao").setBodyWidth(540);
    }

    public HandoverResult result() { return result; }

    @Override protected JComponent createBody() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        // --- thông tin đối chiếu ---
        JPanel info = new JPanel(new GridLayout(0, 2, 16, 10));
        info.setBackground(Theme.BG);
        info.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.BORDER),
                BorderFactory.createEmptyBorder(12, 14, 12, 14)));
        info.add(kv("Mã vận đơn", parcel.trackingCode() + (parcel.courier() == null ? "" : " • " + parcel.courier())));
        info.add(kv("Căn hộ", parcel.apartmentCode() == null ? "—" : parcel.apartmentCode()));
        String who = parcel.residentName() != null ? parcel.residentName() : parcel.recipientName();
        info.add(kv("Cư dân nhận", (who == null ? "—" : who) + (parcel.residentCode() == null ? "" : " (" + parcel.residentCode() + ")")));
        info.add(kv("Nhận lúc", ParcelScreen.fmt(parcel.receivedAt())));
        info.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(info);
        p.add(Box.createVerticalStrut(14));

        // --- thẻ / reader ---
        JLabel head = Theme.label("Thẻ của người nhận", Theme.FONT_LABEL, Theme.TEXT);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
        p.add(head);
        JPanel cardRow = new JPanel(new BorderLayout(8, 0));
        cardRow.setOpaque(false);
        stateChip = new ReaderChip();
        readerLabel = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);
        left.add(stateChip);
        left.add(readerLabel);
        cardRow.add(left, BorderLayout.WEST);
        JPanel sim = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        sim.setOpaque(false);
        insertBtn = Buttons.secondary("Đưa thẻ vào", "right-to-bracket");
        removeBtn = Buttons.secondary("Rút thẻ", "arrow-right-from-bracket");
        insertBtn.setToolTipText("Reader mô phỏng: đưa thẻ ảo vào đầu đọc");
        removeBtn.setToolTipText("Reader mô phỏng: rút thẻ ảo khỏi đầu đọc");
        insertBtn.addActionListener(e -> Async.runVoid(() -> CardManager.get().simulator().insertCard(), null, ex -> showError(ex.userMessage())));
        removeBtn.addActionListener(e -> Async.runVoid(() -> CardManager.get().simulator().removeCard(), null, ex -> showError(ex.userMessage())));
        sim.add(insertBtn);
        sim.add(removeBtn);
        cardRow.add(sim, BorderLayout.EAST);
        cardRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(cardRow);
        p.add(Box.createVerticalStrut(14));

        // --- PIN ---
        pin = new JPasswordField();
        pin.putClientProperty("JTextField.placeholderText", "6–8 chữ số");
        pin.putClientProperty("JPasswordField.showRevealButton", false);
        pin.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
        pinField = new FormField("PIN của chủ thẻ", pin).setRequired(true);
        pinField.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(pinField);
        triesLabel = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        triesLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        triesLabel.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        p.add(triesLabel);

        sigNote = new JLabel();
        sigNote.setFont(Theme.FONT_SMALL);
        sigNote.setForeground(Theme.TEXT_SECONDARY);
        sigNote.setAlignmentX(Component.LEFT_ALIGNMENT);
        sigNote.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
        p.add(sigNote);
        updateSigNote();
        if (signatureRequired == null) {
            Async.run(svc::signatureRequired, v -> { signatureRequired = v; updateSigNote(); }, e -> { /* chỉ là ghi chú */ });
        }

        CardManager cm = CardManager.get();
        cm.addListener(listener);
        refreshCard(cm.state(), cm.selectedReader());
        SwingUtilities.invokeLater(() -> refreshCard(cm.state(), cm.selectedReader()));   // nút OK chỉ tồn tại sau khi dựng xong
        return p;
    }

    private void updateSigNote() {
        String s = "Mỗi bưu phẩm chỉ bàn giao thành công một lần; người nhận phải là cư dân nhận hoặc người được ủy quyền còn hiệu lực."
                + (Boolean.TRUE.equals(signatureRequired)
                ? " PIN được dùng để xác thực chủ thẻ và ký xác nhận bàn giao trên thẻ." : "")
                + " Ô PIN được xóa ngay sau khi gửi.";
        sigNote.setText(Html.wrap(s, 480));
    }

    private static JComponent kv(String label, String value) {
        JPanel c = new JPanel();
        c.setOpaque(false);
        c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
        JLabel l = Theme.label(label, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        JLabel v = Theme.label(value, Theme.font(13, Font.BOLD), Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        v.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.add(l);
        c.add(Box.createVerticalStrut(2));
        c.add(v);
        return c;
    }

    // ------------------------------------------------------------------ trạng thái thẻ

    private void refreshCard(CardState s, String reader) {
        if (stateChip == null) return;
        CardManager cm = CardManager.get();
        stateChip.setStatus(ReaderChip.toneOf(s), "Thẻ: " + s.label());
        readerLabel.setText(reader == null || reader.isBlank() ? "Chưa chọn đầu đọc" : reader);
        boolean simulator = CardManager.SIMULATOR_READER.equals(cm.selectedReader());
        insertBtn.setVisible(simulator);
        removeBtn.setVisible(simulator);
        if (simulator) {
            boolean present = s != CardState.NO_CARD && s != CardState.NO_READER;
            insertBtn.setEnabled(!present && !locked);
            removeBtn.setEnabled(present && !locked);
        }
        CardInfo ci = cm.cardInfo();
        if (ci != null && s != CardState.NO_CARD && s != CardState.NO_READER && s != CardState.ERROR) {
            triesLabel.setText("Còn " + ci.pinTriesLeft() + " lần thử PIN trước khi PIN bị khóa.");
            triesLabel.setForeground(ci.pinTriesLeft() <= 1 ? Theme.DANGER : ci.pinTriesLeft() < 3 ? Theme.WARNING : Theme.TEXT_SECONDARY);
        } else {
            triesLabel.setText(s == CardState.NO_CARD ? "Hãy đưa thẻ của người nhận vào đầu đọc." : " ");
            triesLabel.setForeground(Theme.TEXT_SECONDARY);
        }
        if (!locked) setOkEnabled(s != CardState.NO_CARD && s != CardState.NO_READER);
    }

    // ------------------------------------------------------------------ xác nhận

    @Override protected String validateForm() {
        char[] c = pin.getPassword();
        try {
            if (c.length < 6 || c.length > 8 || !digits(c)) {
                pinField.setError("PIN gồm 6–8 chữ số");
                return "Vui lòng nhập PIN gồm 6–8 chữ số.";
            }
            pinField.clearError();
            return null;
        } finally { Arrays.fill(c, '\0'); }
    }

    private static boolean digits(char[] c) {
        for (char ch : c) if (ch < '0' || ch > '9') return false;
        return true;
    }

    @Override protected boolean onOk() {
        char[] p = pin.getPassword();
        pin.setText("");                       // xóa ô nhập ngay; p được service xóa sau khi dùng
        runAsync(() -> svc.handoverWithCard(parcel.parcelId(), p), r -> {
            result = r;
            onAttempt.run();
        });
        return false;                          // chỉ đóng khi thành công (do runAsync)
    }

    @Override protected void afterAsyncError(AppException e) {
        CardManager cm = CardManager.get();
        boolean fatal = e.code() == ErrorCode.PIN_BLOCKED || e.code() == ErrorCode.CARD_BLOCKED || e.code() == ErrorCode.CARD_REVOKED;
        if (fatal) locked = true;
        refreshCard(cm.state(), cm.selectedReader());
        if (e.code() == ErrorCode.PIN_INVALID && e.retriesLeft() >= 0) {
            triesLabel.setText("PIN sai. Còn " + e.retriesLeft() + " lần thử trước khi PIN bị khóa.");
            triesLabel.setForeground(e.retriesLeft() <= 1 ? Theme.DANGER : Theme.WARNING);
        }
        if (fatal) setOkEnabled(false);
        pin.requestFocusInWindow();
        onAttempt.run();                       // lần thử bị từ chối đã được ghi vào lịch sử bàn giao
    }

    @Override protected void onClosed() {
        CardManager.get().removeListener(listener);
        if (pin != null) pin.setText("");
    }
}
