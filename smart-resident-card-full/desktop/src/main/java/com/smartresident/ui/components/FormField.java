package com.smartresident.ui.components;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/**
 * Nhãn (13) + control + dòng lỗi đỏ nhỏ / dòng gợi ý bên dưới.
 * <pre>FormField f = new FormField("Mã cư dân", new JTextField()); f.setError("Mã đã tồn tại"); f.clearError();</pre>
 */
public class FormField extends JPanel {
    private final JLabel label;
    private final JComponent comp;
    private final JLabel error = Theme.label(" ", Theme.FONT_SMALL, Theme.DANGER);
    private final JLabel helper = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final String baseLabel;

    public FormField(String labelText, JComponent component) {
        this.baseLabel = labelText;
        this.comp = component;
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        label = Theme.label(labelText, Theme.FONT_LABEL, Theme.TEXT);
        label.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
        label.setAlignmentX(LEFT_ALIGNMENT);
        component.setAlignmentX(LEFT_ALIGNMENT);
        component.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.max(component.getPreferredSize().height, Theme.CONTROL_HEIGHT)));
        error.setAlignmentX(LEFT_ALIGNMENT);
        error.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        error.setVisible(false);
        helper.setAlignmentX(LEFT_ALIGNMENT);
        helper.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        helper.setVisible(false);
        add(label);
        add(component);
        add(error);
        add(helper);
    }

    public JComponent component() { return comp; }

    public FormField setRequired(boolean required) {
        label.setText(required ? baseLabel + " *" : baseLabel);
        return this;
    }

    /** Dòng gợi ý (xám, cỡ 11) dưới control. */
    public FormField setHelper(String text) {
        helper.setText(text);
        helper.setVisible(text != null && !text.isEmpty());
        revalidate();
        return this;
    }

    public void setError(String message) {
        error.setText(message);
        error.setVisible(message != null && !message.isEmpty());
        comp.putClientProperty("JComponent.outline", error.isVisible() ? "error" : null);
        comp.repaint();
        revalidate();
    }

    public void clearError() { setError(null); }

    public boolean hasError() { return error.isVisible(); }

    /** Tạo nhanh ô text. */
    public static FormField text(String label, String placeholder) {
        JTextField f = new JTextField();
        f.putClientProperty("JTextField.placeholderText", placeholder);
        return new FormField(label, f);
    }

    public String textValue() {
        if (comp instanceof javax.swing.text.JTextComponent) return ((javax.swing.text.JTextComponent) comp).getText().trim();
        if (comp instanceof JComboBox) { Object o = ((JComboBox<?>) comp).getSelectedItem(); return o == null ? "" : o.toString(); }
        return "";
    }
}
