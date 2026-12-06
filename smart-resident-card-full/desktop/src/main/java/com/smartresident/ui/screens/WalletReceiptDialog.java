package com.smartresident.ui.screens;

import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.print.PrinterException;

/** Hiển thị biên nhận giao dịch (Receipt.toText()) với nút In và Sao chép. */
final class WalletReceiptDialog extends FormDialog {
    private final String text;
    private final Component owner;
    private JTextArea area;

    WalletReceiptDialog(Component parent, String title, String subtitle, String text) {
        super(parent, title, subtitle);
        this.owner = parent;
        this.text = text;
        setOkText("Đóng").setShowCancel(false).setBodyWidth(520);
        JButton copy = Buttons.secondary("Sao chép", "copy");
        copy.addActionListener(e -> {
            if (PaymentUi.copy(text)) Toaster.success(owner, "Đã sao chép biên nhận");
            else Toaster.error(owner, "Không truy cập được clipboard");
        });
        JButton print = Buttons.secondary("In", "print");
        print.addActionListener(e -> {
            try { area.print(); } catch (PrinterException ex) { Toaster.error(owner, "Không in được biên nhận: " + ex.getMessage()); }
        });
        addFooterButton(print);
        addFooterButton(copy);
    }

    @Override protected JComponent createBody() {
        area = new JTextArea(text);
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        area.setBackground(Theme.BG);
        area.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        area.setRows(Math.max(8, text.split("\n").length + 1));
        JScrollPane sp = new JScrollPane(area);
        sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        return sp;
    }
}
