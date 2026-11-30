package com.smartresident.ui;

import com.smartresident.db.ApartmentDao;
import com.smartresident.db.ResidentDao;
import com.smartresident.model.Apartment;
import com.smartresident.model.Resident;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.sql.SQLException;
import java.util.List;

public class ResidentPanel extends JPanel {
    private final ResidentDao dao = new ResidentDao();
    private final ApartmentDao apartmentDao = new ApartmentDao();
    private final DefaultTableModel model = UiUtil.model("Mã cư dân", "Họ tên", "Ngày sinh", "Giới tính",
            "CCCD", "Điện thoại", "Căn hộ", "Quan hệ", "Tình trạng", "Thẻ");
    private final JTable table = UiUtil.table(model);
    private final JTextField txtSearch = new JTextField(22);
    private List<Resident> data = List.of();

    public ResidentPanel() {
        super(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        bar.add(new JLabel("Tìm kiếm:"));
        bar.add(txtSearch);
        bar.add(UiUtil.button("Tìm", this::reload));
        bar.add(UiUtil.button("Thêm", this::add));
        bar.add(UiUtil.button("Sửa", this::edit));
        bar.add(UiUtil.button("Xóa", this::delete));
        add(bar, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(new JLabel("Tìm theo họ tên, mã cư dân, CCCD, số điện thoại hoặc căn hộ (ví dụ A-0101). "
                + "Nhấp đúp một dòng để sửa."), BorderLayout.SOUTH);
        txtSearch.addActionListener(e -> reload());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    edit();
                }
            }
        });
    }

    public void reload() {
        try {
            data = dao.search(txtSearch.getText());
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
            return;
        }
        model.setRowCount(0);
        for (Resident r : data) {
            model.addRow(new Object[]{r.residentCode(), r.fullName(), UiUtil.fmt(r.dob()), r.gender(),
                    r.idNumber(), r.phone() == null ? "" : r.phone(),
                    r.apartmentLabel() == null ? "" : r.apartmentLabel(), r.relation(),
                    UiUtil.residentStatusText(r.status()), UiUtil.cardStatusText(r.cardStatus())});
        }
    }

    private Resident selected() {
        int row = table.getSelectedRow();
        if (row < 0) {
            UiUtil.info(this, "Hãy chọn một cư dân trong bảng.");
            return null;
        }
        return data.get(table.convertRowIndexToModel(row));
    }

    private List<Apartment> apartments() {
        try {
            return apartmentDao.findAll();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
            return null;
        }
    }

    private void add() {
        List<Apartment> apts = apartments();
        if (apts == null) {
            return;
        }
        Resident r = ResidentDialog.show(this, null, apts);
        if (r == null) {
            return;
        }
        try {
            String code = dao.insert(r);
            reload();
            UiUtil.info(this, "Đã thêm cư dân. Mã cư dân: " + code);
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }

    private void edit() {
        Resident cur = selected();
        List<Apartment> apts = cur == null ? null : apartments();
        if (cur == null || apts == null) {
            return;
        }
        Resident r = ResidentDialog.show(this, cur, apts);
        if (r == null) {
            return;
        }
        try {
            dao.update(r);
            reload();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }

    private void delete() {
        Resident cur = selected();
        if (cur == null || !UiUtil.confirm(this, "Xóa cư dân " + cur.fullName() + "?\n"
                + "Cư dân đã từng được cấp thẻ không thể xóa (hãy đổi tình trạng thành \"Đã chuyển đi\").")) {
            return;
        }
        try {
            dao.delete(cur.id());
            reload();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }
}
