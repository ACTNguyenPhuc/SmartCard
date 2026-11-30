package com.smartresident.ui;

import com.smartresident.card.CardService;
import com.smartresident.card.CardStatus;
import com.smartresident.card.SmartCardException;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.util.List;

/** Thanh chọn đầu đọc và kết nối thẻ, dùng chung cho toàn ứng dụng. */
public class ReaderBar extends JPanel {
    private final CardService card;
    private final JComboBox<String> cbReaders = new JComboBox<>();
    private final JButton btnConnect = new JButton("Kết nối thẻ");
    private final JLabel lblStatus = new JLabel();

    public ReaderBar(CardService card) {
        super(new FlowLayout(FlowLayout.LEFT, 8, 6));
        this.card = card;
        setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, java.awt.Color.LIGHT_GRAY));
        cbReaders.setPrototypeDisplayValue("Đầu đọc thẻ thông minh số 1234567890");
        add(new JLabel("Đầu đọc:"));
        add(cbReaders);
        add(UiUtil.button("Làm mới", this::refresh));
        add(btnConnect);
        add(lblStatus);
        btnConnect.addActionListener(e -> toggle());
        refresh();
    }

    private void refresh() {
        cbReaders.removeAllItems();
        List<String> readers = CardService.listReaders();
        readers.forEach(cbReaders::addItem);
        if (readers.isEmpty()) {
            lblStatus.setText("Không thấy đầu đọc nào (kiểm tra đầu đọc/dịch vụ PC/SC).");
        } else if (!card.isConnected()) {
            lblStatus.setText("Chưa kết nối thẻ.");
        }
    }

    private void toggle() {
        if (card.isConnected()) {
            card.close();
            btnConnect.setText("Kết nối thẻ");
            lblStatus.setText("Đã ngắt kết nối.");
            return;
        }
        String reader = (String) cbReaders.getSelectedItem();
        if (reader == null) {
            UiUtil.error(this, "Chưa chọn đầu đọc.");
            return;
        }
        try {
            card.connect(reader);
            CardStatus st = card.getStatus();
            btnConnect.setText("Ngắt kết nối");
            lblStatus.setText("Đã kết nối - " + st);
        } catch (SmartCardException e) {
            lblStatus.setText("Chưa kết nối thẻ.");
            UiUtil.error(this, e.getMessage());
        }
    }
}
