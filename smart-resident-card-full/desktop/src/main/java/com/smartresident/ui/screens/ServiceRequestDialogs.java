package com.smartresident.ui.screens;

import com.smartresident.parcel.model.ApartmentOption;
import com.smartresident.parcel.model.ResidentOption;
import com.smartresident.parcel.service.ParcelService;
import com.smartresident.servicereq.model.RequestCategory;
import com.smartresident.servicereq.model.RequestInput;
import com.smartresident.servicereq.model.RequestPriority;
import com.smartresident.servicereq.model.RequestRow;
import com.smartresident.servicereq.model.RequestStatus;
import com.smartresident.servicereq.model.StaffOption;
import com.smartresident.servicereq.service.ServiceRequestService;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Dialog của màn Yêu cầu dịch vụ: tạo yêu cầu, phân công, ghi chú khi đổi trạng thái. */
final class ServiceRequestDialogs {
    private ServiceRequestDialogs() {}

    static final String[] DEPARTMENTS = {"Kỹ thuật", "Vệ sinh", "An ninh", "Lễ tân", "Quản lý tòa nhà"};

    /** Mục combobox loại yêu cầu: mã + nhãn tiếng Việt. */
    record Cat(String code) {
        @Override public String toString() { return RequestCategory.label(code) + " (" + code + ")"; }
    }

    /** Mục combobox ưu tiên. */
    record Prio(RequestPriority p) {
        @Override public String toString() { return p.label(); }
    }

    // ================================================================== tạo yêu cầu

    static final class CreateDialog extends FormDialog {
        private final ServiceRequestService svc;
        private final ParcelService lookup;
        private ParcelLookupCombo<ResidentOption> resident;
        private ParcelLookupCombo<ApartmentOption> apartment;
        private JComboBox<Object> category;
        private JTextField title;
        private JTextArea desc;
        private JComboBox<Prio> priority;
        private FormField residentField, categoryField, titleField;
        private RequestRow result;

        CreateDialog(Component parent, ServiceRequestService svc, ParcelService lookup) {
            super(parent, "Tạo yêu cầu dịch vụ", "FR-23 • Yêu cầu mới ở trạng thái NEW");
            this.svc = svc;
            this.lookup = lookup;
            setOkText("Tạo yêu cầu").setBodyWidth(540);
        }

        RequestRow result() { return result; }

        @Override protected JComponent createBody() {
            resident = ParcelDialogs.residentCombo(lookup);
            apartment = ParcelDialogs.apartmentCombo(lookup);
            resident.onChosen(r -> {
                if (r.apartmentId() != null && r.apartmentCode() != null) apartment.setSelected(new ApartmentOption(r.apartmentId(), r.apartmentCode(), null));
            });
            residentField = new FormField("Cư dân", resident).setRequired(true);
            FormField apt = new FormField("Căn hộ", apartment).setHelper("Để trống = căn hộ của cư dân.");

            category = new JComboBox<>();
            for (String c : RequestCategory.suggestions()) category.addItem(new Cat(c));
            category.setEditable(true);
            category.setSelectedIndex(0);
            categoryField = new FormField("Loại yêu cầu", category).setRequired(true)
                    .setHelper("Chọn gợi ý hoặc nhập mã mới (chữ không dấu / gạch dưới, 2–30 ký tự).");

            title = new JTextField();
            title.putClientProperty("JTextField.placeholderText", "Ví dụ: Rò nước nhà tắm");
            titleField = new FormField("Tiêu đề", title).setRequired(true);

            desc = new JTextArea(4, 20);
            desc.setLineWrap(true);
            desc.setWrapStyleWord(true);
            desc.putClientProperty("JTextField.placeholderText", "Mô tả chi tiết sự cố / yêu cầu…");
            JScrollPane sp = new JScrollPane(desc);
            sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            FormField descField = new FormField("Mô tả", sp);
            descField.component().setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));

            priority = new JComboBox<>();
            for (RequestPriority p : RequestPriority.values()) priority.addItem(new Prio(p));
            priority.setSelectedIndex(RequestPriority.NORMAL.ordinal());
            JPanel row = new JPanel(new GridLayout(1, 2, 12, 0));
            row.setOpaque(false);
            row.add(categoryField);
            row.add(new FormField("Mức ưu tiên", priority));
            return ParcelDialogs.column(residentField, apt, row, titleField, descField);
        }

        private String categoryCode() {
            Object o = category.getEditor().getItem();
            if (o instanceof Cat) return ((Cat) o).code();
            String t = o == null ? "" : o.toString().trim();
            for (int i = 0; i < category.getItemCount(); i++) {
                Object it = category.getItemAt(i);
                if (it.toString().equalsIgnoreCase(t)) return ((Cat) it).code();
            }
            return t.toUpperCase(Locale.ROOT);
        }

        @Override protected String validateForm() {
            String err = null;
            residentField.clearError();
            categoryField.clearError();
            titleField.clearError();
            if (resident.selected() == null) {
                residentField.setError("Chọn một cư dân trong danh sách gợi ý");
                err = "Vui lòng chọn cư dân.";
            }
            if (!categoryCode().matches("[A-Za-z_]{2,30}")) {
                categoryField.setError("Mã loại: chữ không dấu hoặc _, 2–30 ký tự");
                err = "Loại yêu cầu không hợp lệ.";
            }
            if (title.getText().trim().isEmpty()) {
                titleField.setError("Nhập tiêu đề");
                err = "Vui lòng nhập tiêu đề yêu cầu.";
            }
            return err;
        }

        @Override protected boolean onOk() {
            UUID rid = resident.selected().residentId();
            UUID aid = apartment.selected() == null ? null : apartment.selected().apartmentId();
            RequestInput in = new RequestInput(rid, aid, categoryCode(), title.getText().trim(), desc.getText().trim(),
                    ((Prio) priority.getSelectedItem()).p().name());
            runAsync(() -> svc.create(in), r -> result = r);
            return false;
        }
    }

    // ================================================================== phân công

    static final class AssignDialog extends FormDialog {
        private static final Object NONE = "— Không chọn nhân viên —";
        private final ServiceRequestService svc;
        private final RequestRow request;
        private final List<StaffOption> staff;
        private JComboBox<Object> staffBox;
        private JComboBox<String> dept;
        private JTextField note;
        private RequestRow result;

        AssignDialog(Component parent, ServiceRequestService svc, RequestRow request, List<StaffOption> staff) {
            super(parent, request.assignedToId() == null && request.assignedDept() == null ? "Phân công yêu cầu" : "Đổi người phụ trách",
                    "FR-23 • " + request.requestCode() + " • " + request.status());
            this.svc = svc;
            this.request = request;
            this.staff = staff;
            setOkText("Phân công").setBodyWidth(500);
        }

        RequestRow result() { return result; }

        @Override protected JComponent createBody() {
            Banner info = new Banner(Theme.Tone.INFO, "Chọn nhân viên và/hoặc bộ phận phụ trách (ít nhất một).", 440);
            staffBox = new JComboBox<>();
            staffBox.addItem(NONE);
            for (StaffOption s : staff) {
                staffBox.addItem(s);
                if (s.userId().equals(request.assignedToId())) staffBox.setSelectedItem(s);
            }
            dept = new JComboBox<>(DEPARTMENTS);
            dept.setEditable(true);
            dept.setSelectedItem(request.assignedDept() == null ? "" : request.assignedDept());
            ((JTextField) dept.getEditor().getEditorComponent()).putClientProperty("JTextField.placeholderText", "Chọn hoặc nhập bộ phận");
            note = new JTextField();
            note.putClientProperty("JTextField.placeholderText", "Ghi chú phân công (tùy chọn)");
            return ParcelDialogs.column(info, new FormField("Nhân viên phụ trách", staffBox), new FormField("Bộ phận phụ trách", dept),
                    new FormField("Ghi chú", note));
        }

        private String deptText() {
            Object o = dept.getEditor().getItem();
            return o == null ? "" : o.toString().trim();
        }

        @Override protected String validateForm() {
            return staffBox.getSelectedItem() == NONE && deptText().isEmpty() ? "Phải chọn nhân viên hoặc bộ phận phụ trách." : null;
        }

        @Override protected boolean onOk() {
            Object s = staffBox.getSelectedItem();
            UUID uid = s instanceof StaffOption ? ((StaffOption) s).userId() : null;
            String d = deptText().isEmpty() ? null : deptText();
            String n = note.getText().trim().isEmpty() ? null : note.getText().trim();
            runAsync(() -> svc.assign(request.requestId(), uid, d, n), r -> result = r);
            return false;
        }
    }

    // ================================================================== đổi trạng thái (kèm ghi chú)

    static final class StatusDialog extends FormDialog {
        private final ServiceRequestService svc;
        private final RequestRow request;
        private final RequestStatus target;
        private JTextArea note;
        private FormField noteField;
        private RequestRow result;

        StatusDialog(Component parent, ServiceRequestService svc, RequestRow request, RequestStatus target) {
            super(parent, titleFor(request, target), "FR-23 • " + request.requestCode() + " • " + request.status() + " → " + target.name());
            this.svc = svc;
            this.request = request;
            this.target = target;
            setOkText(okFor(request, target)).setBodyWidth(500);
            if (isReopen(request, target)) setOkDanger(false);
        }

        RequestRow result() { return result; }

        static boolean isReopen(RequestRow r, RequestStatus to) {
            return "RESOLVED".equals(r.status()) && to == RequestStatus.IN_PROGRESS;
        }

        static String titleFor(RequestRow r, RequestStatus to) {
            if (isReopen(r, to)) return "Mở lại yêu cầu";
            switch (to) {
                case IN_PROGRESS: return "Bắt đầu xử lý";
                case RESOLVED: return "Hoàn tất xử lý";
                case CLOSED: return "Đóng yêu cầu";
                default: return "Đổi trạng thái";
            }
        }

        static String okFor(RequestRow r, RequestStatus to) {
            if (isReopen(r, to)) return "Mở lại";
            switch (to) {
                case IN_PROGRESS: return "Bắt đầu";
                case RESOLVED: return "Hoàn tất";
                case CLOSED: return "Đóng yêu cầu";
                default: return "Cập nhật";
            }
        }

        @Override protected JComponent createBody() {
            String msg = isReopen(request, target)
                    ? "Yêu cầu đã xử lý sẽ quay lại IN_PROGRESS. Bắt buộc ghi chú lý do mở lại."
                    : target == RequestStatus.CLOSED
                    ? "Yêu cầu đóng là trạng thái cuối, không thể mở lại."
                    : "Ghi chú sẽ được lưu vào lịch sử xử lý (không thể sửa hoặc xóa).";
            Banner info = new Banner(isReopen(request, target) ? Theme.Tone.WARNING : Theme.Tone.INFO, msg, 440);
            note = new JTextArea(4, 20);
            note.setLineWrap(true);
            note.setWrapStyleWord(true);
            note.putClientProperty("JTextField.placeholderText", isReopen(request, target) ? "Lý do mở lại (bắt buộc)" : "Ghi chú xử lý (tùy chọn)");
            JScrollPane sp = new JScrollPane(note);
            sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            noteField = new FormField("Ghi chú", sp);
            noteField.component().setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));
            noteField.setRequired(isReopen(request, target));
            return ParcelDialogs.column(info, noteField);
        }

        @Override protected String validateForm() {
            if (isReopen(request, target) && note.getText().trim().isEmpty()) {
                noteField.setError("Nhập lý do mở lại");
                return "Phải ghi chú lý do khi mở lại yêu cầu.";
            }
            noteField.clearError();
            return null;
        }

        @Override protected boolean onOk() {
            String n = note.getText().trim().isEmpty() ? null : note.getText().trim();
            runAsync(() -> svc.changeStatus(request.requestId(), target, n), r -> result = r);
            return false;
        }
    }
}
