package com.smartresident.ui;

import com.smartresident.db.ApartmentDao;
import com.smartresident.model.Apartment;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.sql.SQLException;
import java.util.List;

public class ApartmentPanel extends JPanel {
    private final ApartmentDao dao = new ApartmentDao();
    private final DefaultTableModel model = UiUtil.model("Tòa nhà", "Tầng", "Số căn hộ", "Diện tích (m²)");
    private final JTable table = UiUtil.table(model);
    private List<Apartment> data = List.of();

    public ApartmentPanel() {
        super(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        bar.add(UiUtil.button("Thêm", this::add));
        bar.add(UiUtil.button("Sửa", this::edit));
        bar.add(UiUtil.button("Xóa", this::delete));
        bar.add(UiUtil.button("Làm mới", this::reload));
        add(bar, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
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
            data = dao.findAll();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
            return;
        }
        model.setRowCount(0);
        for (Apartment a : data) {
            model.addRow(new Object[]{a.building(), a.floor(), a.unitNo(), a.areaM2() == null ? "" : a.areaM2()});
        }
    }

    private Apartment selected() {
        int row = table.getSelectedRow();
        if (row < 0) {
            UiUtil.info(this, "Hãy chọn một căn hộ trong bảng.");
            return null;
        }
        return data.get(table.convertRowIndexToModel(row));
    }

    private void add() {
        Apartment a = ApartmentDialog.show(this, null);
        if (a == null) {
            return;
        }
        try {
            dao.insert(a);
            reload();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }

    private void edit() {
        Apartment cur = selected();
        if (cur == null) {
            return;
        }
        Apartment a = ApartmentDialog.show(this, cur);
        if (a == null) {
            return;
        }
        try {
            dao.update(a);
            reload();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }

    private void delete() {
        Apartment cur = selected();
        if (cur == null || !UiUtil.confirm(this, "Xóa căn hộ " + cur.label() + "?\n"
                + "Các cư dân thuộc căn hộ này sẽ chuyển sang trạng thái chưa gán căn hộ.")) {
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
