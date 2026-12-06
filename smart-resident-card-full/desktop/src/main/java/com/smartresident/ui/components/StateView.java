package com.smartresident.ui.components;

import com.smartresident.error.AppException;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;

/**
 * Bốn trạng thái của màn danh sách (CardLayout): LOADING (thanh tiến trình vô định + chữ), EMPTY (icon + thông điệp + nút tùy chọn),
 * ERROR (thông báo + mã tham chiếu + nút Thử lại), CONTENT (thành phần thật).
 * <pre>StateView sv = new StateView(content); sv.showLoading(); ...; sv.showContent();</pre>
 */
public class StateView extends JPanel {
    public enum State { LOADING, EMPTY, ERROR, CONTENT }

    private final CardLayout cards = new CardLayout();
    private final JPanel loading = new JPanel(new GridBagLayout());
    private final JPanel empty = new JPanel(new GridBagLayout());
    private final JPanel error = new JPanel(new GridBagLayout());
    private final JLabel loadingText = Theme.label("Đang tải dữ liệu…", Theme.FONT_LABEL, Theme.TEXT_SECONDARY);
    private State state = State.CONTENT;

    public StateView(JComponent content) {
        super();
        setLayout(cards);
        setOpaque(false);
        for (JPanel p : new JPanel[]{loading, empty, error}) p.setOpaque(false);
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        bar.setPreferredSize(new Dimension(200, 4));
        JPanel box = new JPanel();
        box.setOpaque(false);
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        loadingText.setAlignmentX(Component.CENTER_ALIGNMENT);
        bar.setAlignmentX(Component.CENTER_ALIGNMENT);
        box.add(loadingText);
        box.add(Box.createVerticalStrut(12));
        box.add(bar);
        loading.add(box);
        add(loading, State.LOADING.name());
        add(empty, State.EMPTY.name());
        add(error, State.ERROR.name());
        add(content, State.CONTENT.name());
        showContent();
    }

    public State state() { return state; }

    public void showLoading() { showLoading("Đang tải dữ liệu…"); }

    public void showLoading(String text) {
        loadingText.setText(text);
        go(State.LOADING);
    }

    public void showContent() { go(State.CONTENT); }

    public void showEmpty(String message) { showEmpty("inbox", message, null, null); }

    /** @param icon tên icon FA (null = "inbox"); actionText/action tùy chọn (vd "Thêm cư dân"). */
    public void showEmpty(String icon, String message, String actionText, Runnable action) {
        empty.removeAll();
        JPanel box = column();
        box.add(centered(new JLabel(Icons.get(icon == null ? "inbox" : icon, 36, Theme.TEXT_DISABLED))));
        box.add(Box.createVerticalStrut(12));
        box.add(centered(Theme.label(message, Theme.FONT_LABEL, Theme.TEXT_SECONDARY)));
        if (actionText != null && action != null) {
            box.add(Box.createVerticalStrut(16));
            JButton b = Buttons.primary(actionText, "plus");
            b.addActionListener(e -> action.run());
            box.add(centered(b));
        }
        empty.add(box);
        go(State.EMPTY);
    }

    public void showError(AppException e, Runnable retry) { showError(e.getMessage(), e.correlationId(), retry); }

    public void showError(Throwable t, Runnable retry) { showError(Async.toAppException(t), retry); }

    public void showError(String message, String correlationId, Runnable retry) {
        error.removeAll();
        JPanel box = column();
        box.add(centered(new JLabel(Icons.get("circle-xmark", 36, Theme.DANGER))));
        box.add(Box.createVerticalStrut(12));
        JLabel m = new JLabel(Html.wrap(message, 300));
        m.setFont(Theme.FONT_LABEL);
        m.setForeground(Theme.TEXT);
        box.add(centered(m));
        if (correlationId != null) {
            box.add(Box.createVerticalStrut(4));
            box.add(centered(Theme.label("Mã tham chiếu: " + correlationId, Theme.FONT_SMALL, Theme.TEXT_SECONDARY)));
        }
        if (retry != null) {
            box.add(Box.createVerticalStrut(16));
            JButton b = Buttons.secondary("Thử lại", "rotate-right");
            b.addActionListener(e -> retry.run());
            box.add(centered(b));
        }
        error.add(box);
        go(State.ERROR);
    }

    private void go(State s) {
        this.state = s;
        cards.show(this, s.name());
        revalidate();
        repaint();
    }

    private static JPanel column() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }

    private static JComponent centered(JComponent c) {
        c.setAlignmentX(Component.CENTER_ALIGNMENT);
        return c;
    }
}
