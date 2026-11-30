package com.smartresident.ui;

import com.smartresident.db.Database;
import com.smartresident.model.CardRecord;
import com.smartresident.model.Resident;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;

/** Các hàm tiện ích dùng chung cho giao diện. */
public final class UiUtil {
    public static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT);
    public static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final SecureRandom RANDOM = new SecureRandom();

    private UiUtil() {
    }

    public static void error(Component parent, String message) {
        JOptionPane.showMessageDialog(parent, message, "Lỗi", JOptionPane.ERROR_MESSAGE);
    }

    public static void info(Component parent, String message) {
        JOptionPane.showMessageDialog(parent, message, "Thông báo", JOptionPane.INFORMATION_MESSAGE);
    }

    public static void dbError(Component parent, SQLException e) {
        error(parent, Database.friendlyMessage(e));
    }

    public static boolean confirm(Component parent, String message) {
        return JOptionPane.showConfirmDialog(parent, message, "Xác nhận", JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE) == JOptionPane.YES_OPTION;
    }

    public static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    public static JTable table(DefaultTableModel model) {
        JTable t = new JTable(model);
        t.setRowHeight(26);
        t.setAutoCreateRowSorter(true);
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        t.getTableHeader().setReorderingAllowed(false);
        t.setFillsViewportHeight(true);
        return t;
    }

    public static JButton button(String text, Runnable action) {
        JButton b = new JButton(text);
        b.addActionListener(e -> action.run());
        return b;
    }

    public static String randomDigits(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(RANDOM.nextInt(10));
        }
        return sb.toString();
    }

    /** Hỏi một chuỗi bí mật (PUK...). Trả về null nếu người dùng hủy. */
    public static String promptSecret(Component parent, String message) {
        JPasswordField field = new JPasswordField(14);
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.add(new JLabel("<html>" + message.replace("\n", "<br>") + "</html>"), BorderLayout.NORTH);
        p.add(field, BorderLayout.CENTER);
        int r = JOptionPane.showConfirmDialog(parent, p, "Nhập mã", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE);
        return r == JOptionPane.OK_OPTION ? new String(field.getPassword()) : null;
    }

    public static String fmt(LocalDate d) {
        return d == null ? "" : DATE.format(d);
    }

    public static String residentStatusText(String s) {
        return Resident.ACTIVE.equals(s) ? "Đang ở" : "Đã chuyển đi";
    }

    public static String cardStatusText(String s) {
        if (s == null) {
            return "Chưa có thẻ";
        }
        return switch (s) {
            case CardRecord.ACTIVE -> "Đang hoạt động";
            case CardRecord.LOCKED -> "Đã khóa";
            case CardRecord.REVOKED -> "Đã thu hồi";
            default -> s;
        };
    }
}
