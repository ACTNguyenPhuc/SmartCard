package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.Apartment;
import com.smartresident.resident.model.ApartmentFilter;
import com.smartresident.resident.model.ApartmentRow;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.model.Resident;
import com.smartresident.resident.model.ResidentDetail;
import com.smartresident.resident.model.ResidentInput;
import com.smartresident.resident.model.ResidentRow;
import com.smartresident.resident.service.ApartmentService;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.PhotoPicker;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.photo.ResidentPhoto;
import com.smartresident.photo.ResidentPhotoService;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Form thêm / sửa cư dân (FR-03). Validate cạnh trường trước khi gọi service; lỗi service hiện ngay trên dialog
 * (CONFLICT trùng mã -> đánh dấu ô Mã cư dân). Chọn Tòa -> nạp danh sách căn hộ ACTIVE của tòa (Async).
 */
final class ResidentFormDialog extends ResidentBaseDialog {
    private static final int BODY_W = 640;
    private static final String NONE_BUILDING = "— Chưa gán —";
    private static final String NONE_APT = "— Chọn căn hộ —";
    private static final String[] STATUSES = {"ACTIVE", "INACTIVE", "SUSPENDED"};
    private static final String[][] RELATIONS = {
            {"", "— Không chọn —"}, {"CHU_HO", "Chủ hộ"}, {"THANH_VIEN", "Thành viên"}, {"NGUOI_THUE", "Người thuê"}, {"KHAC", "Khác"}};
    private static final DateTimeFormatter DOB = DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{2,19}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final Pattern PHONE = Pattern.compile("[0-9+()\\-\\s.]{8,20}");

    private record AptOption(UUID id, String label) {}

    private final ResidentService residents;
    private final ApartmentService apartments;
    private final List<Building> buildings;
    private final ResidentDetail existing;
    private final ResidentPhotoService photos = new ResidentPhotoService();
    private PhotoPicker picker;
    private boolean photoChanged, photoAdded;
    private String photoNote;
    private ResidentRow saved;
    private boolean confirmCard;
    private ResidentInput lastInput;

    private JTextField tCode, tName, tDob, tId, tPhone, tEmail;
    private JComboBox<String> cBuilding, cApt, cRelation, cStatus;
    private FormField fCode, fName, fDob, fId, fPhone, fEmail, fApt;
    private List<AptOption> aptOptions = new ArrayList<>();
    private UUID wantedApt;
    private int aptSeq;

    /** @param existing null = thêm mới; khác null = sửa hồ sơ này. */
    ResidentFormDialog(Component parent, ResidentService residents, ApartmentService apartments, List<Building> buildings,
                       ResidentDetail existing) {
        super(parent, existing == null ? "Thêm cư dân" : "Sửa cư dân",
                existing == null ? "FR-03" : "FR-03 • " + existing.resident().code() + " • " + existing.resident().fullName(), BODY_W);
        this.residents = residents;
        this.apartments = apartments;
        this.buildings = buildings;
        this.existing = existing;
        setOkText("Lưu");
    }

    /** Hàng vừa lưu (null nếu chưa lưu / hủy). */
    ResidentRow saved() { return saved; }

    /** Ảnh chân dung vừa được thêm/đổi/xóa trong lần lưu này. */
    boolean photoChanged() { return photoChanged; }

    /** Ảnh vừa lưu là ảnh mới (thêm/đổi), không phải xóa. */
    boolean photoAdded() { return photoAdded; }

    /** Cảnh báo nếu hồ sơ đã lưu nhưng ảnh chưa lưu được (null = không có). */
    String photoNote() { return photoNote; }

    // ------------------------------------------------------------------ dựng form

    @Override protected JComponent createBody() {
        tCode = new JTextField();
        tCode.putClientProperty("JTextField.placeholderText", "Để trống = hệ thống tự sinh (CD-xxxx)");
        tName = new JTextField();
        tName.putClientProperty("JTextField.placeholderText", "Nguyễn Thị Lan");
        tDob = new JTextField();
        tDob.putClientProperty("JTextField.placeholderText", "dd/MM/yyyy");
        com.smartresident.ui.components.DatePicker.attach(tDob, false);
        tId = new JTextField();
        tId.putClientProperty("JTextField.placeholderText", "CCCD / hộ chiếu (không bắt buộc)");
        tPhone = new JTextField();
        tPhone.putClientProperty("JTextField.placeholderText", "0912 345 678");
        tEmail = new JTextField();
        tEmail.putClientProperty("JTextField.placeholderText", "lan@mail.com");

        cBuilding = new JComboBox<>();
        cBuilding.addItem(NONE_BUILDING);
        for (Building b : buildings) cBuilding.addItem(b.label());
        cApt = new JComboBox<>();
        cApt.addItem(NONE_APT);
        cApt.setEnabled(false);
        cRelation = new JComboBox<>();
        for (String[] r : RELATIONS) cRelation.addItem(r[1]);
        cStatus = new JComboBox<>(STATUSES);

        fCode = new FormField("Mã cư dân", tCode);
        fName = new FormField("Họ tên", tName).setRequired(true);
        fDob = new FormField("Ngày sinh", tDob);
        fId = new FormField("Giấy tờ định danh", tId);
        fPhone = new FormField("Điện thoại", tPhone);
        fEmail = new FormField("Email", tEmail);
        FormField fBuilding = new FormField("Tòa", cBuilding);
        fApt = new FormField("Căn hộ", cApt);
        FormField fRelation = new FormField("Quan hệ với căn hộ", cRelation);
        FormField fStatus = new FormField("Trạng thái", cStatus);

        if (existing != null) {
            Resident r = existing.resident();
            tCode.setText(r.code());
            tCode.setEnabled(false);
            fCode.setHelper("Không đổi được mã sau khi tạo");
            tName.setText(r.fullName());
            tDob.setText(r.dateOfBirth() == null ? "" : ResidentUiKit.DATE.format(r.dateOfBirth()));
            tId.setText(r.idNumber() == null ? "" : r.idNumber());
            tPhone.setText(r.phone() == null ? "" : r.phone());
            tEmail.setText(r.email() == null ? "" : r.email());
            cStatus.setSelectedItem(r.status());
            selectRelation(r.relation());
        }

        JPanel grid = ResidentUiKit.formGrid(BODY_W - 40);
        cell(grid, fCode, 0, 0);
        cell(grid, fName, 1, 0);
        cell(grid, fDob, 0, 1);
        cell(grid, fId, 1, 1);
        cell(grid, fPhone, 0, 2);
        cell(grid, fEmail, 1, 2);
        cell(grid, fBuilding, 0, 3);
        cell(grid, fApt, 1, 3);
        cell(grid, fRelation, 0, 4);
        cell(grid, fStatus, 1, 4);

        picker = new PhotoPicker(msg -> { if (msg == null) clearMessage(); else showError(msg); }, this::repackLater);
        picker.setBorder(BorderFactory.createEmptyBorder(0, 0, 14, 0));
        if (existing != null) loadExistingPhoto(existing.resident().id());

        cBuilding.addActionListener(e -> onBuildingChanged());
        if (existing != null && existing.apartment() != null) {
            Apartment a = existing.apartment();
            wantedApt = a.id();
            for (int i = 0; i < buildings.size(); i++) {
                if (buildings.get(i).id().equals(a.buildingId())) { cBuilding.setSelectedIndex(i + 1); break; }
            }
            if (cBuilding.getSelectedIndex() <= 0) {
                // tòa của căn hộ hiện tại không còn trong danh sách (INACTIVE): vẫn giữ căn hộ cũ làm lựa chọn duy nhất
                aptOptions = new ArrayList<>(List.of(new AptOption(a.id(), a.code() + " (" + a.status() + ")")));
                cApt.removeAllItems();
                cApt.addItem(NONE_APT);
                cApt.addItem(aptOptions.get(0).label());
                cApt.setEnabled(true);
                cApt.setSelectedIndex(1);
            }
        }
        JPanel body = new JPanel(new BorderLayout());
        body.setOpaque(false);
        body.add(picker, BorderLayout.NORTH);
        body.add(grid, BorderLayout.CENTER);
        return body;
    }

    /** Nạp ảnh đang có của cư dân (nền) vào khối chọn ảnh. */
    private void loadExistingPhoto(UUID residentId) {
        Async.run(() -> {
            ResidentPhoto p = photos.get(residentId);
            if (p == null) return null;
            return new Object[]{p, PhotoCodec.decode(p.fullData()), PhotoPicker.decodeQuiet(p.cardData())};
        }, res -> {
            if (res == null || picker.changed()) return;
            ResidentPhoto p = (ResidentPhoto) res[0];
            String info = p.width() + "×" + p.height() + " px • " + PhotoPicker.kb(p.byteSize()) + " • cập nhật " + ResidentUiKit.dateTime(p.updatedAt());
            String cardText = PhotoPicker.kb(p.cardData().length) + " • 64×64 xám";
            picker.setExisting((java.awt.image.BufferedImage) res[1], (java.awt.image.BufferedImage) res[2], info, cardText);
        }, e -> { /* không có quyền/không tải được ảnh: form vẫn dùng bình thường */ });
    }

    private static void cell(JPanel grid, FormField f, int col, int row) {
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = col;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.NORTHWEST;
        gc.insets = new Insets(0, col == 0 ? 0 : 8, 12, col == 0 ? 8 : 0);
        grid.add(f, gc);
    }

    private void selectRelation(String code) {
        if (code == null || code.isBlank()) { cRelation.setSelectedIndex(0); return; }
        for (int i = 0; i < RELATIONS.length; i++) {
            if (RELATIONS[i][0].equals(code)) { cRelation.setSelectedIndex(i); return; }
        }
        cRelation.addItem(code);   // mã quan hệ lạ trong dữ liệu cũ: giữ nguyên
        cRelation.setSelectedItem(code);
    }

    private String relationCode() {
        int i = cRelation.getSelectedIndex();
        if (i < 0) return null;
        if (i < RELATIONS.length) return RELATIONS[i][0].isEmpty() ? null : RELATIONS[i][0];
        return (String) cRelation.getSelectedItem();
    }

    // ------------------------------------------------------------------ chọn tòa -> căn hộ

    private void onBuildingChanged() {
        fApt.clearError();
        int bi = cBuilding.getSelectedIndex() - 1;
        if (bi < 0) {
            aptSeq++;
            aptOptions = new ArrayList<>();
            cApt.removeAllItems();
            cApt.addItem(NONE_APT);
            cApt.setEnabled(false);
            return;
        }
        loadApartments(buildings.get(bi).id());
    }

    private void loadApartments(UUID buildingId) {
        final int my = ++aptSeq;
        cApt.setEnabled(false);
        cApt.removeAllItems();
        cApt.addItem("Đang tải…");
        Async.run(() -> apartments.search(new ApartmentFilter(null, buildingId, null, "ACTIVE"), 1, 200).items(), list -> {
            if (my != aptSeq) return;
            List<AptOption> opts = new ArrayList<>();
            for (ApartmentRow r : list) opts.add(new AptOption(r.id(), r.code() + " • Tầng " + r.floor()));
            if (existing != null && existing.apartment() != null && existing.apartment().buildingId().equals(buildingId)
                    && opts.stream().noneMatch(o -> o.id().equals(existing.apartment().id()))) {
                Apartment a = existing.apartment();
                opts.add(0, new AptOption(a.id(), a.code() + " (" + a.status() + ")"));
            }
            aptOptions = opts;
            cApt.removeAllItems();
            cApt.addItem(NONE_APT);
            for (AptOption o : opts) cApt.addItem(o.label());
            cApt.setEnabled(true);
            if (wantedApt != null) {
                for (int i = 0; i < opts.size(); i++) if (opts.get(i).id().equals(wantedApt)) { cApt.setSelectedIndex(i + 1); break; }
                wantedApt = null;
            }
        }, e -> {
            if (my != aptSeq) return;
            aptOptions = new ArrayList<>();
            cApt.removeAllItems();
            cApt.addItem("Không tải được căn hộ");
            fApt.setError("Không tải được danh sách căn hộ. Hãy chọn lại tòa để thử lại.");
            repackLater();
        });
    }

    private UUID selectedApartmentId() {
        int i = cApt.getSelectedIndex() - 1;
        return i >= 0 && i < aptOptions.size() ? aptOptions.get(i).id() : null;
    }

    // ------------------------------------------------------------------ kiểm tra & lưu

    @Override protected String validateForm() {
        for (FormField f : new FormField[]{fCode, fName, fDob, fId, fPhone, fEmail, fApt}) f.clearError();
        boolean bad = false;
        String name = tName.getText().trim();
        if (name.isEmpty()) { fName.setError("Vui lòng nhập họ tên"); bad = true; }
        else if (name.length() > 150) { fName.setError("Họ tên tối đa 150 ký tự"); bad = true; }
        String code = tCode.getText().trim();
        if (existing == null && !code.isEmpty() && !CODE.matcher(code).matches()) {
            fCode.setError("Mã gồm chữ, số, '-' hoặc '_' (3–20 ký tự)");
            bad = true;
        }
        if (parseDob() == INVALID) { bad = true; }
        if (tId.getText().trim().length() > 30) { fId.setError("Tối đa 30 ký tự"); bad = true; }
        String phone = tPhone.getText().trim();
        if (!phone.isEmpty() && !PHONE.matcher(phone).matches()) { fPhone.setError("Số điện thoại không đúng định dạng"); bad = true; }
        String email = tEmail.getText().trim();
        if (!email.isEmpty() && (email.length() > 150 || !EMAIL.matcher(email).matches())) { fEmail.setError("Email không đúng định dạng"); bad = true; }
        if (cBuilding.getSelectedIndex() > 0 && selectedApartmentId() == null) { fApt.setError("Vui lòng chọn căn hộ"); bad = true; }
        if (bad) {
            repackLater();
            return "Vui lòng kiểm tra các trường được đánh dấu.";
        }
        return null;
    }

    private static final LocalDate INVALID = LocalDate.MIN;

    /** Ngày sinh: null = để trống, INVALID = sai (đã đặt lỗi cạnh trường). */
    private LocalDate parseDob() {
        String s = tDob.getText().trim();
        if (s.isEmpty()) return null;
        try {
            LocalDate d = LocalDate.parse(s, DOB);
            if (d.isAfter(LocalDate.now())) { fDob.setError("Ngày sinh không được ở tương lai"); return INVALID; }
            if (d.getYear() < 1900) { fDob.setError("Ngày sinh không hợp lệ"); return INVALID; }
            return d;
        } catch (java.time.format.DateTimeParseException ex) {
            fDob.setError("Nhập theo dạng dd/MM/yyyy");
            return INVALID;
        }
    }

    private static String nullIfBlank(String s) {
        String t = s == null ? "" : s.trim();
        return t.isEmpty() ? null : t;
    }

    @Override protected boolean onOk() {
        lastInput = new ResidentInput(nullIfBlank(tCode.getText()), tName.getText().trim(), parseDob(),
                nullIfBlank(tId.getText()), nullIfBlank(tPhone.getText()), nullIfBlank(tEmail.getText()),
                (String) cStatus.getSelectedItem(), selectedApartmentId(), relationCode());
        save();
        return false;   // đóng dialog do runAsync khi thành công
    }

    private void save() {
        final ResidentInput in = lastInput;
        final boolean confirm = confirmCard;
        final PhotoCodec.Processed newPhoto = picker.pending();
        final boolean removePhoto = picker.removeRequested();
        runAsync(() -> {
            ResidentRow row = existing == null ? residents.create(in) : residents.update(existing.resident().id(), in, confirm);
            // hồ sơ đã lưu: lỗi ảnh KHÔNG được làm form báo lỗi (nếu không người dùng bấm Lưu lại sẽ tạo trùng cư dân)
            try {
                if (newPhoto != null) { photos.save(row.id(), newPhoto); photoChanged = true; photoAdded = true; }
                else if (removePhoto) { photoChanged = photos.remove(row.id()); }
            } catch (AppException pe) {
                photoNote = "Đã lưu hồ sơ nhưng chưa lưu được ảnh: " + pe.getMessage();
            }
            return row;
        }, row -> saved = row);
    }

    @Override protected void afterAsyncError(AppException e) {
        if (e.code() == ErrorCode.CONFLICT) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.contains("Mã cư dân")) { fCode.setError("Mã cư dân đã tồn tại"); }
            else if (m.contains("Giấy tờ")) { fId.setError("Giấy tờ này đã được dùng cho cư dân khác"); }
        }
        if (e.code() == ErrorCode.INVALID_STATE && existing != null && !confirmCard) {
            // đổi trạng thái khi cư dân còn thẻ sống: hỏi xác nhận rồi gọi lại với confirmCardImpact = true
            clearMessage();
            if (Dialogs.confirm(this, "Cư dân còn thẻ đang sử dụng", e.getMessage(), true, "Vẫn đổi trạng thái", "Quay lại")) {
                confirmCard = true;
                save();
                return;
            }
        }
        repackLater();
    }

    // ------------------------------------------------------------------ hỗ trợ chụp ảnh / kiểm thử

    /** Điền sẵn dữ liệu minh họa cho ảnh "lỗi trùng mã" (gọi sau prepare()). */
    void demoDuplicate(String code, String name, String phone, String email, String message) {
        tCode.setText(code);
        tName.setText(name);
        tPhone.setText(phone);
        tEmail.setText(email);
        fCode.setError("Mã cư dân đã tồn tại");
        showError(message);
        repackNow();
    }
}
