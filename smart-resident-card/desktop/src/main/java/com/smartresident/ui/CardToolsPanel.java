package com.smartresident.ui;

import com.smartresident.card.CardService;
import com.smartresident.card.CardStatus;
import com.smartresident.card.ResidentInfo;
import com.smartresident.card.SmartCardException;
import com.smartresident.db.CardDao;
import com.smartresident.model.CardRecord;
import com.smartresident.model.Resident;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.FlowLayout;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/** Công cụ làm việc trực tiếp với thẻ (Giai đoạn 1): khởi tạo, PIN, đọc/ghi thông tin, nhật ký APDU. */
public class CardToolsPanel extends JPanel {
    private interface CardAction {
        void run() throws SmartCardException;
    }

    private final CardService card;
    private final JLabel lblStatus = new JLabel("Chưa kết nối thẻ.");
    private final JTextArea log = new JTextArea();

    private final JTextField txtCode = new JTextField(14);
    private final JPasswordField txtPin = new JPasswordField(10);
    private final JPasswordField txtNewPin = new JPasswordField(10);
    private final JPasswordField txtPuk = new JPasswordField(10);

    private final JTextField txtName = new JTextField(20);
    private final JTextField txtDob = new JTextField(10);
    private final JComboBox<String> cbGender = new JComboBox<>(Resident.GENDERS);
    private final JTextField txtIdNumber = new JTextField(14);
    private final JTextField txtApartment = new JTextField(10);
    private final JTextField txtPhone = new JTextField(12);

    public CardToolsPanel(CardService card) {
        super(new BorderLayout());
        this.card = card;
        card.setLogger(s -> SwingUtilities.invokeLater(() -> log.append(s + "\n")));

        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        content.add(statusSection());
        content.add(Box.createVerticalStrut(8));
        content.add(initSection());
        content.add(Box.createVerticalStrut(8));
        content.add(pinSection());
        content.add(Box.createVerticalStrut(8));
        content.add(infoSection());

        log.setEditable(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JPanel logPanel = new JPanel(new BorderLayout());
        logPanel.setBorder(BorderFactory.createTitledBorder("Nhật ký APDU (PIN/PUK được ẩn)"));
        logPanel.add(new JScrollPane(log), BorderLayout.CENTER);
        JPanel logBar = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        logBar.add(UiUtil.button("Xóa nhật ký", () -> log.setText("")));
        logPanel.add(logBar, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(content), logPanel);
        split.setResizeWeight(0.62);
        add(split, BorderLayout.CENTER);
    }

    // ------------------------------------------------------------------ các nhóm

    private JPanel statusSection() {
        JPanel p = titled("Trạng thái thẻ");
        p.setLayout(new BorderLayout(8, 4));
        p.add(lblStatus, BorderLayout.CENTER);
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        btns.add(UiUtil.button("Làm mới trạng thái", this::refreshStatus));
        btns.add(UiUtil.button("Đọc mã thẻ và tra cứu CSDL", this::lookupInDatabase));
        p.add(btns, BorderLayout.SOUTH);
        return p;
    }

    private JPanel initSection() {
        JPanel p = titled("Khởi tạo / xóa thẻ");
        p.setLayout(new FlowLayout(FlowLayout.LEFT, 6, 4));
        p.add(new JLabel("Mã cư dân:"));
        p.add(txtCode);
        p.add(UiUtil.button("Khởi tạo thẻ", () -> run(() ->
                card.initCard(txtCode.getText().trim(), pin(txtPin), pin(txtPuk)))));
        p.add(UiUtil.button("Xóa thẻ (cần PUK)", () -> run(() -> card.resetCard(pin(txtPuk)))));
        p.add(new JLabel("<html><i>Khởi tạo dùng ô PIN và PUK bên dưới. PUK gồm 8 chữ số.</i></html>"));
        return p;
    }

    private JPanel pinSection() {
        JPanel p = titled("PIN / PUK");
        p.setLayout(new FlowLayout(FlowLayout.LEFT, 6, 4));
        p.add(new JLabel("PIN:"));
        p.add(txtPin);
        p.add(new JLabel("PIN mới:"));
        p.add(txtNewPin);
        p.add(new JLabel("PUK:"));
        p.add(txtPuk);
        p.add(UiUtil.button("Xác thực PIN", () -> run(() -> card.verifyPin(pin(txtPin)))));
        p.add(UiUtil.button("Đổi PIN", () -> run(() -> card.changePin(pin(txtPin), pin(txtNewPin)))));
        p.add(UiUtil.button("Mở khóa PIN (PUK)", () -> run(() -> card.unblockPin(pin(txtPuk), pin(txtNewPin)))));
        p.add(UiUtil.button("Đăng xuất PIN", () -> run(card::logout)));
        return p;
    }

    private JPanel infoSection() {
        JPanel p = titled("Thông tin cư dân trên thẻ (cần xác thực PIN)");
        p.setLayout(new BorderLayout());
        FormPanel f = new FormPanel();
        f.addRow("Họ tên:", txtName);
        f.addRow("Ngày sinh (dd/MM/yyyy):", txtDob);
        f.addRow("Giới tính:", cbGender);
        f.addRow("Số CCCD:", txtIdNumber);
        f.addRow("Căn hộ:", txtApartment);
        f.addRow("Điện thoại:", txtPhone);
        p.add(f, BorderLayout.CENTER);
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        btns.add(UiUtil.button("Ghi vào thẻ", this::writeInfo));
        btns.add(UiUtil.button("Đọc từ thẻ", this::readInfo));
        p.add(btns, BorderLayout.SOUTH);
        return p;
    }

    private static JPanel titled(String title) {
        JPanel p = new JPanel();
        p.setBorder(BorderFactory.createTitledBorder(title));
        p.setAlignmentX(LEFT_ALIGNMENT);
        return p;
    }

    // ------------------------------------------------------------------ hành động

    private static String pin(JPasswordField f) {
        return new String(f.getPassword()).trim();
    }

    /** Chạy một thao tác thẻ, báo lỗi nếu có và luôn cập nhật lại trạng thái (để thấy số lần thử còn lại). */
    private void run(CardAction action) {
        try {
            action.run();
        } catch (SmartCardException e) {
            UiUtil.error(this, e.getMessage());
        }
        updateStatusLabel();
    }

    private void refreshStatus() {
        updateStatusLabel();
    }

    private void updateStatusLabel() {
        if (!card.isConnected()) {
            lblStatus.setText("Chưa kết nối thẻ.");
            return;
        }
        try {
            CardStatus st = card.getStatus();
            lblStatus.setText("<html>" + st + "</html>");
        } catch (SmartCardException e) {
            lblStatus.setText("Không đọc được trạng thái: " + e.getMessage());
        }
    }

    private void writeInfo() {
        run(() -> {
            LocalDate dob;
            try {
                dob = LocalDate.parse(txtDob.getText().trim(), UiUtil.DATE);
            } catch (DateTimeParseException e) {
                throw new SmartCardException("Ngày sinh không hợp lệ (dd/MM/yyyy).");
            }
            card.writeInfo(new ResidentInfo(txtName.getText().trim(), dob, (String) cbGender.getSelectedItem(),
                    txtIdNumber.getText().trim(), txtApartment.getText().trim(), txtPhone.getText().trim()));
            UiUtil.info(this, "Đã ghi thông tin cư dân vào thẻ.");
        });
    }

    private void readInfo() {
        run(() -> {
            ResidentInfo i = card.readInfo();
            txtName.setText(i.fullName());
            txtDob.setText(UiUtil.fmt(i.dob()));
            cbGender.setSelectedItem(i.gender());
            txtIdNumber.setText(i.idNumber());
            txtApartment.setText(i.apartment());
            txtPhone.setText(i.phone());
        });
    }

    private void lookupInDatabase() {
        run(() -> {
            String code = card.readCode();
            Optional<CardRecord> rec;
            try {
                rec = new CardDao().findLatestByCode(code);
            } catch (SQLException e) {
                UiUtil.dbError(this, e);
                return;
            }
            if (rec.isEmpty()) {
                UiUtil.info(this, "Mã thẻ: " + code + "\nThẻ này CHƯA có trong CSDL.");
            } else {
                CardRecord c = rec.get();
                UiUtil.info(this, "Mã thẻ: " + code + "\nCư dân: " + c.residentName()
                        + "\nTrạng thái trong CSDL: " + UiUtil.cardStatusText(c.status())
                        + "\nNgày cấp: " + UiUtil.DATETIME.format(c.issuedAt()));
            }
        });
    }
}
