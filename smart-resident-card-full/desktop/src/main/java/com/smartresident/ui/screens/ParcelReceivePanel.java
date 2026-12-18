package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.parcel.model.ApartmentOption;
import com.smartresident.parcel.model.ParcelInput;
import com.smartresident.parcel.model.ParcelRow;
import com.smartresident.parcel.model.ReceiveResult;
import com.smartresident.parcel.model.ResidentOption;
import com.smartresident.parcel.service.ParcelPhotoService;
import com.smartresident.parcel.service.ParcelService;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Khối "Tiếp nhận bưu phẩm" (FR-21, quyền PARCEL_CREATE): mã vận đơn, đơn vị giao, cư dân/căn hộ (tìm khi gõ), người nhận trên
 * nhãn, thời điểm nhận, ghi chú. Kết quả (kể cả cảnh báo và NEEDS_REVIEW) hiện ngay dưới nút lưu.
 */
final class ParcelReceivePanel extends JPanel {
    private static final String[] COURIERS = {"", "GHN", "GHTK", "J&T", "SPX", "Viettel Post", "VNPost", "Ninja Van", "Best Express", "Khác"};

    private final ParcelService svc;
    private final Consumer<ReceiveResult> onReceived;

    private final JTextField tracking = new JTextField();
    private final JComboBox<String> courier = new JComboBox<>(COURIERS);
    private final ParcelLookupCombo<ResidentOption> resident;
    private final ParcelLookupCombo<ApartmentOption> apartment;
    private final JTextField label = new JTextField();
    private final JTextField receivedAt = new JTextField();
    private final JTextField note = new JTextField();
    private final FormField trackingField, residentField, receivedField;
    private final JButton save = Buttons.primary("Lưu tiếp nhận", "box");
    private final JPanel feedback = new JPanel();
    private final ParcelPhotoService photoSvc = new ParcelPhotoService();
    private final ParcelPhotoView photoView = new ParcelPhotoView(232, 130);
    private final JButton photoChoose = Buttons.secondary("Chọn ảnh…", "upload");
    private final JButton photoClear = Buttons.text("Bỏ ảnh", "trash");
    private byte[] photoBytes;

    ParcelReceivePanel(ParcelService svc, Consumer<ReceiveResult> onReceived) {
        this.svc = svc;
        this.onReceived = onReceived;
        setOpaque(false);
        setLayout(new BorderLayout());

        tracking.putClientProperty("JTextField.placeholderText", "VN88213490");
        courier.setEditable(true);
        ((JTextField) courier.getEditor().getEditorComponent()).putClientProperty("JTextField.placeholderText", "GHN, SPX, J&T… (chọn hoặc nhập)");
        courier.setSelectedItem("");
        resident = ParcelDialogs.residentCombo(svc);
        apartment = ParcelDialogs.apartmentCombo(svc);
        resident.onChosen(r -> {
            if (r.apartmentId() != null && r.apartmentCode() != null) apartment.setSelected(new ApartmentOption(r.apartmentId(), r.apartmentCode(), null));
        });
        label.putClientProperty("JTextField.placeholderText", "Tên in trên bưu phẩm (nếu chưa biết cư dân)");
        receivedAt.putClientProperty("JTextField.placeholderText", "dd/MM/yyyy HH:mm");
        com.smartresident.ui.components.DatePicker.attach(receivedAt, true);
        note.putClientProperty("JTextField.placeholderText", "Hàng dễ vỡ…");

        trackingField = new FormField("Mã vận đơn", tracking).setRequired(true);
        residentField = new FormField("Cư dân nhận", resident).setHelper("Chưa rõ cư dân: để trống (bưu phẩm → NEEDS_REVIEW).");
        receivedField = new FormField("Thời điểm nhận", receivedAt);

        ParcelScrollPanel form = new ParcelScrollPanel();
        feedback.setOpaque(false);
        feedback.setLayout(new BoxLayout(feedback, BoxLayout.Y_AXIS));
        feedback.setAlignmentX(Component.LEFT_ALIGNMENT);
        form.add(feedback);
        addFields(form, trackingField, new FormField("Đơn vị giao", courier), residentField, new FormField("Căn hộ", apartment),
                new FormField("Người nhận trên nhãn", label), receivedField, new FormField("Ghi chú", note), new FormField("Ảnh bưu phẩm", photoBox()));
        form.add(Box.createVerticalStrut(4));
        save.setAlignmentX(Component.LEFT_ALIGNMENT);
        form.add(save);

        this.add(form.wrap(), BorderLayout.CENTER);

        resetForm();
        save.addActionListener(e -> submit());
        tracking.addActionListener(e -> submit());
    }

    private JComponent photoBox() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        photoView.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        btns.setOpaque(false);
        btns.setAlignmentX(Component.LEFT_ALIGNMENT);
        btns.add(photoChoose);
        btns.add(photoClear);
        photoClear.setVisible(false);
        p.add(photoView);
        p.add(Box.createVerticalStrut(8));
        p.add(btns);
        photoChoose.addActionListener(e -> {
            try {
                byte[] b = ParcelPhotoView.chooseFile(this);
                if (b == null) return;
                photoView.setImage(ParcelPhotoView.decode(b));   // kiểm tra đọc được ngay
                photoBytes = b;
                photoClear.setVisible(true);
                photoChoose.setText("Đổi ảnh…");
            } catch (AppException ex) {
                Dialogs.error(this, ex);
            }
        });
        photoClear.addActionListener(e -> clearPhoto());
        return p;
    }

    private void clearPhoto() {
        photoBytes = null;
        photoView.setImage(null);
        photoClear.setVisible(false);
        photoChoose.setText("Chọn ảnh…");
    }

    private static void addFields(JPanel form, FormField... fields) {
        for (FormField f : fields) {
            f.setAlignmentX(Component.LEFT_ALIGNMENT);
            form.add(f);
            form.add(Box.createVerticalStrut(10));
        }
    }

    /** Điền sẵn dữ liệu minh họa (dùng cho ảnh chụp/demo). */
    void fillDemo(String trackingCode, String courierName) {
        tracking.setText(trackingCode);
        courier.setSelectedItem(courierName);
    }

    /** Hiện kết quả mẫu (ảnh chụp/demo). */
    void showResult(ReceiveResult r) { showFeedback(r); }

    private void resetForm() {
        tracking.setText("");
        resident.clear();
        apartment.clear();
        label.setText("");
        note.setText("");
        clearPhoto();
        receivedAt.setText(ParcelScreen.fmtFull(LocalDateTime.now()));
        trackingField.clearError();
        receivedField.clearError();
    }

    private void submit() {
        if (!save.isEnabled()) return;
        trackingField.clearError();
        receivedField.clearError();
        String trk = tracking.getText().trim();
        if (trk.isEmpty()) { trackingField.setError("Nhập mã vận đơn"); tracking.requestFocusInWindow(); return; }
        if (trk.length() < 3 || trk.matches(".*\\s.*")) { trackingField.setError("3–60 ký tự chữ/số, không có khoảng trắng"); return; }
        LocalDateTime at = ParcelDialogs.parse(receivedAt.getText());
        if (at == null) { receivedField.setError("Sai định dạng (dd/MM/yyyy HH:mm)"); return; }
        if (at.isAfter(LocalDateTime.now().plusMinutes(5))) { receivedField.setError("Không được ở tương lai"); return; }
        Object c = courier.getEditor().getItem();
        String courierName = c == null ? null : c.toString().trim();
        ResidentOption r = resident.selected();
        ApartmentOption a = apartment.selected();
        // người dùng gõ chữ mà không chọn gợi ý -> không đoán, yêu cầu chọn để tránh gán sai cư dân
        if (r == null && !resident.text().isEmpty()) { residentField.setError("Chọn cư dân từ danh sách gợi ý (hoặc xóa chữ để để trống)"); return; }
        residentField.clearError();
        UUID rid = r == null ? null : r.residentId();
        UUID aid = a == null ? null : a.apartmentId();
        ParcelInput in = new ParcelInput(trk, courierName, rid, aid, label.getText().trim(), at, note.getText().trim());
        Buttons.busy(save, true, "Đang lưu…");
        final byte[] photo = photoBytes;
        Async.run(() -> {
            ReceiveResult rr = svc.receive(in);
            String photoErr = null;
            if (photo != null) {
                try { photoSvc.save(rr.parcel().parcelId(), photo); } catch (AppException e) { photoErr = e.getMessage(); }
            }
            return new Object[]{rr, photoErr};
        }, out -> {
            ReceiveResult res = (ReceiveResult) out[0];
            Buttons.busy(save, false, null);
            resetForm();
            showFeedback(res);
            if (out[1] != null) com.smartresident.ui.components.Toaster.warn(this, "Đã nhận bưu phẩm nhưng chưa lưu được ảnh: " + out[1]);
            onReceived.accept(res);
        }, (AppException e) -> {
            Buttons.busy(save, false, null);
            Dialogs.error(this, e);
        });
    }

    private void showFeedback(ReceiveResult res) {
        feedback.removeAll();
        ParcelRow p = res.parcel();
        boolean review = "NEEDS_REVIEW".equals(p.status());
        feedback.add(banner(review ? Theme.Tone.WARNING : Theme.Tone.SUCCESS,
                "Đã tiếp nhận " + p.parcelCode() + " (" + p.trackingCode() + ") • " + p.status()
                        + (review ? ". Chưa xác định cư dân: dùng nút “Xử lý” trong danh sách để gán cư dân." : ".")));
        for (String w : res.warnings()) {
            feedback.add(Box.createVerticalStrut(8));
            feedback.add(banner(Theme.Tone.WARNING, "Cảnh báo: " + w));
        }
        feedback.add(Box.createVerticalStrut(10));
        feedback.revalidate();
        feedback.repaint();
    }

    private static JComponent banner(Theme.Tone tone, String text) {
        Banner b = new Banner(tone, text, 215);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        return b;
    }
}
