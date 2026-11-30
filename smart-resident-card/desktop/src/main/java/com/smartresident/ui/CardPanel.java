package com.smartresident.ui;

import com.smartresident.card.CardService;
import com.smartresident.card.CardStatus;
import com.smartresident.card.ResidentInfo;
import com.smartresident.card.SmartCardException;
import com.smartresident.db.CardDao;
import com.smartresident.db.ResidentDao;
import com.smartresident.model.CardLog;
import com.smartresident.model.CardRecord;
import com.smartresident.model.Resident;

import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.sql.SQLException;
import java.util.List;

/** Quản lý thẻ: cấp thẻ, khóa/mở khóa, thu hồi, đặt lại PIN bằng PUK, xem lịch sử. */
public class CardPanel extends JPanel {
    private final CardService card;
    private final CardDao cardDao = new CardDao();
    private final ResidentDao residentDao = new ResidentDao();
    private final DefaultTableModel model = UiUtil.model("Mã thẻ", "Cư dân", "Trạng thái", "Ngày cấp");
    private final JTable table = UiUtil.table(model);
    private final JTextField txtSearch = new JTextField(20);
    private List<CardRecord> data = List.of();

    public CardPanel(CardService card) {
        super(new BorderLayout(0, 8));
        this.card = card;
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        bar.add(new JLabel("Tìm kiếm:"));
        bar.add(txtSearch);
        bar.add(UiUtil.button("Tìm", this::reload));
        bar.add(UiUtil.button("Cấp thẻ mới", this::issueCard));
        bar.add(UiUtil.button("Khóa thẻ", () -> changeStatus(CardRecord.ACTIVE, CardRecord.LOCKED, "khóa thẻ")));
        bar.add(UiUtil.button("Mở khóa thẻ", () -> changeStatus(CardRecord.LOCKED, CardRecord.ACTIVE, "mở khóa thẻ")));
        bar.add(UiUtil.button("Thu hồi thẻ", this::revoke));
        bar.add(UiUtil.button("Đặt lại PIN (PUK)", this::resetPin));
        bar.add(UiUtil.button("Lịch sử", this::showHistory));
        add(bar, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(new JLabel("<html>Khóa/mở khóa/thu hồi là trạng thái ở CSDL: các điểm sử dụng tiện ích, dịch vụ, "
                + "thanh toán sẽ từ chối thẻ không ở trạng thái \"Đang hoạt động\".</html>"), BorderLayout.SOUTH);
        txtSearch.addActionListener(e -> reload());
    }

    public void reload() {
        try {
            data = cardDao.search(txtSearch.getText());
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
            return;
        }
        model.setRowCount(0);
        for (CardRecord c : data) {
            model.addRow(new Object[]{c.residentCode(), c.residentName(), UiUtil.cardStatusText(c.status()),
                    UiUtil.DATETIME.format(c.issuedAt())});
        }
    }

    private CardRecord selected() {
        int row = table.getSelectedRow();
        if (row < 0) {
            UiUtil.info(this, "Hãy chọn một thẻ trong bảng.");
            return null;
        }
        return data.get(table.convertRowIndexToModel(row));
    }

    private boolean requireConnected() {
        if (!card.isConnected()) {
            UiUtil.error(this, "Chưa kết nối thẻ. Hãy chọn đầu đọc và bấm \"Kết nối thẻ\" ở thanh phía trên.");
            return false;
        }
        return true;
    }

    // ---------------------------------------------------------------- cấp thẻ

    private void issueCard() {
        if (!requireConnected()) {
            return;
        }
        List<Resident> eligible;
        try {
            eligible = residentDao.findEligibleForCard();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
            return;
        }
        if (eligible.isEmpty()) {
            UiUtil.info(this, "Không có cư dân nào đủ điều kiện (đang ở và chưa có thẻ hoạt động/đang khóa).");
            return;
        }
        JComboBox<Resident> cbResident = new JComboBox<>(eligible.toArray(new Resident[0]));
        JTextField txtPin = new JTextField(UiUtil.randomDigits(6));
        JLabel lblPuk = new JLabel(UiUtil.randomDigits(8));
        FormPanel form = new FormPanel();
        form.addRow("Cư dân:", cbResident);
        form.addRow("PIN ban đầu (4-8 số):", txtPin);
        form.addRow("PUK (tự sinh):", lblPuk);
        form.setPreferredSize(new Dimension(420, form.getPreferredSize().height));

        Resident r;
        String pin;
        while (true) {
            int res = JOptionPane.showConfirmDialog(this, form, "Cấp thẻ mới", JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE);
            if (res != JOptionPane.OK_OPTION) {
                return;
            }
            pin = txtPin.getText().trim();
            try {
                CardService.checkPin(pin);
                r = (Resident) cbResident.getSelectedItem();
                break;
            } catch (SmartCardException e) {
                UiUtil.error(this, e.getMessage());
            }
        }
        String puk = lblPuk.getText();

        try {
            CardStatus st = card.getStatus();
            if (st.initialized()) {
                String oldPuk = UiUtil.promptSecret(this, "Thẻ này đã được khởi tạo trước đó.\n"
                        + "Nhập PUK hiện tại của thẻ để xóa dữ liệu cũ rồi cấp mới (hoặc Hủy):");
                if (oldPuk == null) {
                    return;
                }
                card.resetCard(oldPuk);
            }
            card.initCard(r.residentCode(), pin, puk);
            card.writeInfo(new ResidentInfo(r.fullName(), r.dob(), r.gender(), r.idNumber(),
                    r.apartmentLabel(), r.phone()));
            try {
                card.logout();
            } catch (SmartCardException ignored) {
                // không quan trọng
            }
        } catch (SmartCardException e) {
            UiUtil.error(this, "Cấp thẻ thất bại: " + e.getMessage());
            return;
        }

        try {
            cardDao.issue(r.id(), puk);
        } catch (SQLException e) {
            UiUtil.error(this, "Đã ghi dữ liệu lên thẻ nhưng không lưu được vào CSDL: "
                    + com.smartresident.db.Database.friendlyMessage(e)
                    + "\nPUK của thẻ vừa ghi: " + puk + " - hãy dùng PUK này để xóa thẻ và cấp lại.");
            return;
        }
        reload();
        UiUtil.info(this, "Cấp thẻ thành công cho " + r.fullName() + ".\n\n"
                + "Mã thẻ: " + r.residentCode() + "\nPIN ban đầu: " + pin + "\nPUK: " + puk + "\n\n"
                + "Giao PIN cho cư dân và yêu cầu đổi PIN ngay. PUK do ban quản lý giữ.");
    }

    // ---------------------------------------------------- khóa / mở khóa / thu hồi

    private void changeStatus(String from, String to, String label) {
        CardRecord c = selected();
        if (c == null) {
            return;
        }
        if (!from.equals(c.status())) {
            UiUtil.error(this, "Chỉ có thể " + label + " với thẻ ở trạng thái \""
                    + UiUtil.cardStatusText(from) + "\".");
            return;
        }
        applyStatus(c, to, label);
    }

    private void revoke() {
        CardRecord c = selected();
        if (c == null) {
            return;
        }
        if (CardRecord.REVOKED.equals(c.status())) {
            UiUtil.error(this, "Thẻ này đã được thu hồi.");
            return;
        }
        if (UiUtil.confirm(this, "Thu hồi thẻ của " + c.residentName() + "? Thao tác này không thể hoàn tác.")) {
            applyStatus(c, CardRecord.REVOKED, "thu hồi thẻ");
        }
    }

    private void applyStatus(CardRecord c, String to, String label) {
        String reason = JOptionPane.showInputDialog(this, "Lý do " + label + ":", label,
                JOptionPane.QUESTION_MESSAGE);
        if (reason == null) {
            return;
        }
        try {
            cardDao.changeStatus(c.id(), to, reason.isBlank() ? label : reason.trim());
            reload();
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }

    // --------------------------------------------------------- PUK / lịch sử

    private void resetPin() {
        CardRecord c = selected();
        if (c == null || !requireConnected()) {
            return;
        }
        if (CardRecord.REVOKED.equals(c.status())) {
            UiUtil.error(this, "Thẻ đã thu hồi, không thể đặt lại PIN.");
            return;
        }
        String newPin = JOptionPane.showInputDialog(this,
                "Đặt PIN mới cho " + c.residentName() + " (4-8 chữ số):", UiUtil.randomDigits(6));
        if (newPin == null) {
            return;
        }
        try {
            String onCard = card.readCode();
            if (!onCard.equals(c.residentCode())) {
                UiUtil.error(this, "Thẻ đang cắm thuộc mã " + onCard + ", không phải thẻ của "
                        + c.residentCode() + ".");
                return;
            }
            card.unblockPin(c.puk(), newPin.trim());
            cardDao.log(c.id(), "PIN_RESET", "Đặt lại PIN bằng PUK");
            UiUtil.info(this, "Đã đặt lại PIN. PIN mới: " + newPin.trim());
        } catch (SmartCardException e) {
            UiUtil.error(this, e.getMessage());
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }

    private void showHistory() {
        CardRecord c = selected();
        if (c == null) {
            return;
        }
        try {
            DefaultTableModel m = UiUtil.model("Thời gian", "Hành động", "Chi tiết");
            for (CardLog l : cardDao.logs(c.id())) {
                m.addRow(new Object[]{UiUtil.DATETIME.format(l.time()), l.action(), l.detail()});
            }
            JScrollPane sp = new JScrollPane(UiUtil.table(m));
            sp.setPreferredSize(new Dimension(560, 260));
            JOptionPane.showMessageDialog(this, sp, "Lịch sử thẻ " + c.residentCode(),
                    JOptionPane.PLAIN_MESSAGE);
        } catch (SQLException e) {
            UiUtil.dbError(this, e);
        }
    }
}
