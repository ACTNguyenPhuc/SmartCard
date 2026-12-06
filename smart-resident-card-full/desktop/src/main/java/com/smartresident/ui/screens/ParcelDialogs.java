package com.smartresident.ui.screens;

import com.smartresident.parcel.model.ApartmentOption;
import com.smartresident.parcel.model.AuthorizationInput;
import com.smartresident.parcel.model.ParcelAuthorization;
import com.smartresident.parcel.model.ParcelRow;
import com.smartresident.parcel.model.ResidentOption;
import com.smartresident.parcel.service.ParcelService;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/** Các dialog nhỏ của màn Bưu phẩm: xử lý NEEDS_REVIEW (gán cư dân) và thêm ủy quyền nhận. */
final class ParcelDialogs {
    private ParcelDialogs() {}

    static ParcelLookupCombo<ResidentOption> residentCombo(ParcelService svc) {
        return new ParcelLookupCombo<>(ResidentOption.class, "Gõ tên, mã cư dân hoặc căn hộ…", q -> svc.lookupResidents(q, 20));
    }

    static ParcelLookupCombo<ApartmentOption> apartmentCombo(ParcelService svc) {
        return new ParcelLookupCombo<>(ApartmentOption.class, "Gõ mã căn hộ…", q -> svc.lookupApartments(q, 20));
    }

    static JComponent column(JComponent... items) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        boolean first = true;
        for (JComponent c : items) {
            if (!first) p.add(Box.createVerticalStrut(10));
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(c);
            first = false;
        }
        return p;
    }

    // ================================================================== xử lý NEEDS_REVIEW

    /** Gán cư dân (và căn hộ) cho bưu phẩm NEEDS_REVIEW rồi đưa về RECEIVED. */
    static final class ResolveDialog extends FormDialog {
        private final ParcelService svc;
        private final ParcelRow parcel;
        private ParcelLookupCombo<ResidentOption> resident;
        private ParcelLookupCombo<ApartmentOption> apartment;
        private FormField residentField;
        private ParcelRow result;

        ResolveDialog(Component parent, ParcelService svc, ParcelRow parcel) {
            super(parent, "Xử lý bưu phẩm cần xác nhận", "FR-21 • " + parcel.parcelCode() + " • NEEDS_REVIEW");
            this.svc = svc;
            this.parcel = parcel;
            setOkText("Gán cư dân").setBodyWidth(500);
        }

        ParcelRow result() { return result; }

        @Override protected JComponent createBody() {
            String label = parcel.recipientName() == null || parcel.recipientName().isBlank() ? "(không có)" : parcel.recipientName();
            Banner note = new Banner(Theme.Tone.WARNING, "Mã vận đơn " + parcel.trackingCode()
                    + " chưa xác định được cư dân. Tên in trên nhãn: " + label + ". Chọn cư dân đúng để đưa bưu phẩm về RECEIVED.", 440);
            resident = residentCombo(svc);
            apartment = apartmentCombo(svc);
            resident.onChosen(r -> { if (r.apartmentId() != null && apartment.selected() == null) apartment.setSelected(
                    new ApartmentOption(r.apartmentId(), r.apartmentCode(), null)); });
            residentField = new FormField("Cư dân nhận", resident).setRequired(true);
            FormField apt = new FormField("Căn hộ", apartment).setHelper("Để trống = căn hộ của cư dân.");
            return column(note, residentField, apt);
        }

        @Override protected String validateForm() {
            if (resident.selected() == null) {
                residentField.setError("Chọn một cư dân trong danh sách gợi ý");
                return "Vui lòng chọn cư dân từ danh sách gợi ý.";
            }
            residentField.clearError();
            return null;
        }

        @Override protected boolean onOk() {
            UUID rid = resident.selected().residentId();
            UUID aid = apartment.selected() == null ? null : apartment.selected().apartmentId();
            runAsync(() -> svc.resolveReview(parcel.parcelId(), rid, aid), r -> result = r);
            return false;
        }
    }

    // ================================================================== ủy quyền nhận

    /** Thêm ủy quyền nhận bưu phẩm (cư dân khác trong hệ thống, hoặc người ngoài chỉ để ghi nhận). */
    static final class AuthorizationDialog extends FormDialog {
        private final ParcelService svc;
        private final ParcelRow parcel;
        private ParcelAuthorization result;

        private JRadioButton rbResident, rbOutsider;
        private ParcelLookupCombo<ResidentOption> delegate;
        private JTextField name, phone, idNo, until, note;
        private JCheckBox onlyThis;
        private FormField delegateField, nameField, untilField;
        private JPanel residentBox, outsiderBox;

        AuthorizationDialog(Component parent, ParcelService svc, ParcelRow parcel) {
            super(parent, "Ủy quyền nhận bưu phẩm", "FR-22 • " + parcel.parcelCode());
            this.svc = svc;
            this.parcel = parcel;
            setOkText("Lưu ủy quyền").setBodyWidth(520);
        }

        ParcelAuthorization result() { return result; }

        @Override protected JComponent createBody() {
            String owner = (parcel.residentName() == null ? "—" : parcel.residentName())
                    + (parcel.residentCode() == null ? "" : " (" + parcel.residentCode() + ")");
            JLabel who = Theme.label("Người ủy quyền (chủ bưu phẩm): " + owner, Theme.FONT_LABEL, Theme.TEXT);

            rbResident = new JRadioButton("Cư dân trong hệ thống (nhận được bằng thẻ)", true);
            rbOutsider = new JRadioButton("Người ngoài (chỉ ghi nhận, chưa bàn giao bằng thẻ)");
            ButtonGroup g = new ButtonGroup();
            g.add(rbResident);
            g.add(rbOutsider);
            for (JRadioButton r : new JRadioButton[]{rbResident, rbOutsider}) { r.setOpaque(false); r.setFont(Theme.FONT_LABEL); }
            rbResident.addActionListener(e -> switchMode());
            rbOutsider.addActionListener(e -> switchMode());

            delegate = residentCombo(svc);
            delegateField = new FormField("Người được ủy quyền", delegate).setRequired(true);
            residentBox = new JPanel(new BorderLayout());
            residentBox.setOpaque(false);
            residentBox.add(delegateField);

            name = new JTextField();
            name.putClientProperty("JTextField.placeholderText", "Họ tên người nhận thay");
            nameField = new FormField("Họ tên", name).setRequired(true);
            phone = new JTextField();
            phone.putClientProperty("JTextField.placeholderText", "Số điện thoại");
            idNo = new JTextField();
            idNo.putClientProperty("JTextField.placeholderText", "CCCD / giấy tờ");
            JPanel two = new JPanel(new GridLayout(1, 2, 12, 0));
            two.setOpaque(false);
            two.add(new FormField("Điện thoại", phone));
            two.add(new FormField("Giấy tờ", idNo));
            outsiderBox = new JPanel();
            outsiderBox.setOpaque(false);
            outsiderBox.setLayout(new BoxLayout(outsiderBox, BoxLayout.Y_AXIS));
            nameField.setAlignmentX(Component.LEFT_ALIGNMENT);
            two.setAlignmentX(Component.LEFT_ALIGNMENT);
            outsiderBox.add(nameField);
            outsiderBox.add(Box.createVerticalStrut(8));
            outsiderBox.add(two);
            outsiderBox.setVisible(false);

            until = new JTextField(ParcelScreen.fmtFull(LocalDateTime.now().plusDays(7).withHour(23).withMinute(59).withSecond(0).withNano(0)));
            until.putClientProperty("JTextField.placeholderText", "dd/MM/yyyy HH:mm");
            com.smartresident.ui.components.DatePicker.attach(until, true);
            untilField = new FormField("Hiệu lực đến", until).setRequired(true).setHelper("Định dạng dd/MM/yyyy HH:mm, phải ở tương lai.");
            onlyThis = new JCheckBox("Chỉ áp dụng cho bưu phẩm " + parcel.parcelCode(), true);
            onlyThis.setOpaque(false);
            onlyThis.setFont(Theme.FONT_LABEL);
            note = new JTextField();
            note.putClientProperty("JTextField.placeholderText", "Ghi chú (tùy chọn)");

            JComponent body = column(who, rbResident, rbOutsider, residentBox, outsiderBox, untilField, onlyThis, new FormField("Ghi chú", note));
            return body;
        }

        private void switchMode() {
            residentBox.setVisible(rbResident.isSelected());
            outsiderBox.setVisible(rbOutsider.isSelected());
            Window w = SwingUtilities.getWindowAncestor(residentBox);
            if (w != null) w.pack();
        }

        @Override protected String validateForm() {
            String err = null;
            delegateField.clearError();
            nameField.clearError();
            untilField.clearError();
            if (rbResident.isSelected() && delegate.selected() == null) {
                delegateField.setError("Chọn cư dân trong danh sách gợi ý");
                err = "Vui lòng chọn cư dân được ủy quyền.";
            }
            if (rbOutsider.isSelected() && name.getText().trim().isEmpty()) {
                nameField.setError("Nhập họ tên người được ủy quyền");
                err = "Vui lòng nhập họ tên người được ủy quyền.";
            }
            LocalDateTime t = parse(until.getText());
            if (t == null) {
                untilField.setError("Sai định dạng (dd/MM/yyyy HH:mm)");
                err = "Thời hạn ủy quyền sai định dạng.";
            } else if (!t.isAfter(LocalDateTime.now())) {
                untilField.setError("Phải ở tương lai");
                err = "Thời hạn ủy quyền phải ở tương lai.";
            }
            return err;
        }

        @Override protected boolean onOk() {
            boolean res = rbResident.isSelected();
            AuthorizationInput in = new AuthorizationInput(parcel.residentId(), onlyThis.isSelected() ? parcel.parcelId() : null,
                    res ? delegate.selected().residentId() : null, res ? null : name.getText().trim(),
                    res ? null : phone.getText().trim(), res ? null : idNo.getText().trim(), parse(until.getText()), note.getText().trim());
            runAsync(() -> svc.addAuthorization(in), r -> result = r);
            return false;
        }
    }

    static LocalDateTime parse(String s) {
        try { return ParcelScreen.parseDateTime(s); } catch (DateTimeParseException e) { return null; }
    }
}
