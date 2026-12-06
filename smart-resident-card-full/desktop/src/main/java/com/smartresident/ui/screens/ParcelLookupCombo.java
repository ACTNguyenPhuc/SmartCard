package com.smartresident.ui.screens;

import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.Dimension;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Combobox tìm kiếm khi gõ (cư dân, căn hộ…): gõ chữ -> sau 250 ms gọi {@code loader} ở luồng nền (Async) rồi cập nhật danh sách
 * gợi ý. Giá trị chọn được lấy bằng {@link #selected()} (null nếu người dùng chỉ gõ chữ mà chưa chọn mục nào).
 * Dùng chung cho màn Bưu phẩm và Yêu cầu dịch vụ.
 */
public final class ParcelLookupCombo<T> extends JComboBox<T> {
    private final Class<T> type;
    private final Function<String, List<T>> loader;
    private final DefaultComboBoxModel<T> items = new DefaultComboBoxModel<>();
    private final JTextField editor;
    private final javax.swing.Timer debounce;
    private boolean adjusting;
    private int seq;
    private T chosen;
    private boolean loadedOnce;
    private Consumer<T> onChosen = t -> {};

    /** @param loader chạy ở luồng nền: từ khóa (có thể rỗng) -> danh sách gợi ý. */
    public ParcelLookupCombo(Class<T> type, String placeholder, Function<String, List<T>> loader) {
        this.type = type;
        this.loader = loader;
        setModel(items);
        setEditable(true);
        setMaximumRowCount(8);
        setPreferredSize(new Dimension(220, Theme.CONTROL_HEIGHT));
        editor = (JTextField) getEditor().getEditorComponent();
        editor.putClientProperty("JTextField.placeholderText", placeholder);
        putClientProperty("JTextField.placeholderText", placeholder);
        editor.setFont(Theme.FONT_BODY);
        debounce = new javax.swing.Timer(250, e -> load(editor.getText().trim()));
        debounce.setRepeats(false);
        editor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { changed(); }
            @Override public void removeUpdate(DocumentEvent e) { changed(); }
            @Override public void changedUpdate(DocumentEvent e) { /* thuộc tính, bỏ qua */ }
        });
        editor.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent e) { if (!loadedOnce) load(""); }
        });
        addActionListener(e -> {
            Object o = getSelectedItem();
            if (!adjusting && o != null && type.isInstance(o)) {
                chosen = type.cast(o);
                onChosen.accept(chosen);
            }
        });
    }

    /** Gọi khi người dùng chọn một mục trong danh sách gợi ý. */
    public ParcelLookupCombo<T> onChosen(Consumer<T> c) { this.onChosen = c == null ? t -> {} : c; return this; }

    /** Mục đang chọn; null nếu chưa chọn (kể cả khi đã gõ chữ). */
    public T selected() { return chosen; }

    /** Chữ người dùng đang gõ/hiển thị. */
    public String text() { return editor.getText().trim(); }

    /** Đặt giá trị chọn bằng code (không kích hoạt onChosen). */
    public void setSelected(T value) {
        adjusting = true;
        try {
            if (value == null) {
                chosen = null;
                editor.setText("");
            } else {
                if (items.getIndexOf(value) < 0) items.addElement(value);
                items.setSelectedItem(value);
                chosen = value;
                editor.setText(value.toString());
            }
        } finally { adjusting = false; }
    }

    public void clear() { setSelected(null); }

    private void changed() {
        if (adjusting) return;
        String t = editor.getText().trim();
        if (chosen != null && !chosen.toString().equals(t)) chosen = null;
        debounce.restart();
    }

    private void load(String q) {
        loadedOnce = true;
        final int my = ++seq;
        Async.run(() -> loader.apply(q), res -> {
            if (my != seq || res == null) return;
            String keep = editor.getText();
            int caret = editor.getCaretPosition();
            adjusting = true;
            try {
                items.removeAllElements();
                for (T t : res) items.addElement(t);
                editor.setText(keep);
                editor.setCaretPosition(Math.min(caret, keep.length()));
            } finally { adjusting = false; }
            if (!res.isEmpty() && editor.isFocusOwner() && isShowing()) showPopup(); else hidePopup();
        }, err -> { /* gợi ý không tải được: giữ danh sách cũ, người dùng vẫn gõ tiếp được */ });
    }
}
