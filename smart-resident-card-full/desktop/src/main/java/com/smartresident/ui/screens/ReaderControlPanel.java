package com.smartresident.ui.screens;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardState;
import com.smartresident.card.CardStateListener;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.ReaderChip;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.awt.event.HierarchyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Khối chọn đầu đọc dùng chung cho UI-05 và UI-06: nhãn "Đầu đọc (Reader)" + combobox + chip trạng thái CardState,
 * nút "Dò lại reader" ({@link #refreshButton()}) và hàng điều khiển thẻ ảo ({@link #simulatorRow()}), chỉ hiện khi đang chọn
 * reader ảo "Simulator (phần mềm)". Lắng nghe {@link CardManager} (callback ở thread nền -> invokeLater); tự đăng ký khi
 * hiển thị trên màn hình và gỡ khi rời ({@link #attach()}/{@link #detach()} cũng gọi tay được, idempotent).
 * Mọi lệnh chậm (chọn reader, dò, thao tác thẻ ảo) chạy trong {@link Async}.
 */
public class ReaderControlPanel extends JPanel {
    private final CardManager mgr = CardManager.get();
    private final JComboBox<String> combo = new JComboBox<>();
    private final ReaderChip chip = new ReaderChip();
    private final JButton refresh = Buttons.secondary("Dò lại reader", "arrows-rotate");
    private final JPanel simRow = new JPanel();
    private final JLabel simInfo = Theme.label("", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final List<JButton> simButtons = new ArrayList<>();
    private final List<Consumer<CardState>> observers = new ArrayList<>();
    private final AtomicBoolean attached = new AtomicBoolean();
    private final CardStateListener listener = (s, r) -> SwingUtilities.invokeLater(() -> onState(s));
    private boolean updating;

    private final boolean compact;

    public ReaderControlPanel() { this(false); }

    /** @param compact true: bố cục dọc cho cột hẹp (combo + chip + nút dò lại trên các dòng riêng, thẻ ảo dạng lưới 2x2). */
    public ReaderControlPanel(boolean compact) {
        super();
        this.compact = compact;
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        JLabel title = Theme.label("Đầu đọc (Reader)", Theme.FONT_LABEL, Theme.TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        title.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
        add(title);

        combo.setToolTipText("Chọn đầu đọc thẻ (luôn có reader ảo để thử nghiệm)");
        combo.addActionListener(e -> { if (!updating) selectFromCombo(); });
        refresh.addActionListener(e -> doRefresh());
        if (compact) {
            combo.setPreferredSize(new Dimension(100, Theme.CONTROL_HEIGHT));
            combo.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
            combo.setAlignmentX(Component.LEFT_ALIGNMENT);
            add(combo);
            add(Box.createVerticalStrut(8));
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            row.setOpaque(false);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            JPanel chipWrap = new JPanel(new GridBagLayout());
            chipWrap.setOpaque(false);
            chipWrap.setPreferredSize(new Dimension(160, Theme.CONTROL_HEIGHT));
            chipWrap.add(chip);
            row.add(chipWrap);
            row.add(refresh);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
            add(row);
        } else {
            combo.setPreferredSize(new Dimension(230, Theme.CONTROL_HEIGHT));
            combo.setMaximumSize(new Dimension(230, Theme.CONTROL_HEIGHT));
            JPanel row = new JPanel();
            row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
            row.setOpaque(false);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.add(combo);
            row.add(Box.createHorizontalStrut(12));
            JPanel chipWrap = new JPanel(new GridBagLayout());
            chipWrap.setOpaque(false);
            chipWrap.setPreferredSize(new Dimension(150, Theme.CONTROL_HEIGHT));
            chipWrap.setMaximumSize(new Dimension(150, Theme.CONTROL_HEIGHT));
            chipWrap.add(chip);
            row.add(chipWrap);
            row.add(Box.createHorizontalStrut(8));
            row.add(simInfo);
            add(row);
        }

        simRow.setOpaque(false);
        if (compact) {
            simRow.setLayout(new BoxLayout(simRow, BoxLayout.Y_AXIS));
            simRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel cap = Theme.label("Thẻ ảo (reader mô phỏng)", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
            cap.setAlignmentX(Component.LEFT_ALIGNMENT);
            cap.setBorder(BorderFactory.createEmptyBorder(12, 0, 6, 0));
            simRow.add(cap);
            JPanel grid = new JPanel(new GridLayout(2, 2, 8, 8));
            grid.setOpaque(false);
            grid.setAlignmentX(Component.LEFT_ALIGNMENT);
            grid.add(sim("Thẻ trắng", "sim-card", () -> mgr.simulator().insertBlankCard(), "Cắm một thẻ trống mới vào reader ảo"));
            grid.add(sim("Thẻ đã cấp", "id-card", () -> mgr.simulator().insertCard(), "Cắm lại thẻ ảo đã được cá thể hóa trước đó"));
            grid.add(sim("Rút thẻ", "arrow-right-from-bracket", () -> mgr.simulator().removeCard(), "Rút thẻ khỏi reader ảo"));
            grid.add(sim("Reset", "rotate", () -> mgr.simulator().reset(), "Reset thẻ (như tắt/bật nguồn): hủy phiên PIN"));
            simRow.add(grid);
            simInfo.setAlignmentX(Component.LEFT_ALIGNMENT);
            simInfo.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
            simRow.add(simInfo);
        } else {
            simRow.setLayout(new BoxLayout(simRow, BoxLayout.X_AXIS));
            simRow.add(Theme.label("Thẻ ảo:", Theme.FONT_LABEL, Theme.TEXT_SECONDARY));
            for (JButton b : new JButton[]{
                    sim("Thẻ trắng", "sim-card", () -> mgr.simulator().insertBlankCard(), "Đưa vào một thẻ trống mới (reader ảo)"),
                    sim("Thẻ đã cấp", "id-card", () -> mgr.simulator().insertCard(), "Đưa lại thẻ ảo đã được cá thể hóa trước đó"),
                    sim("Rút thẻ", "arrow-right-from-bracket", () -> mgr.simulator().removeCard(), "Rút thẻ khỏi reader ảo"),
                    sim("Reset", "rotate", () -> mgr.simulator().reset(), "Reset thẻ (như tắt/bật nguồn): hủy phiên PIN")}) {
                simRow.add(Box.createHorizontalStrut(8));
                simRow.add(b);
            }
        }

        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                if (isShowing()) attach(); else detach();
            }
        });
        reloadReaders();
        onState(mgr.state());
    }

    // ---------- thành phần để màn hình tự bố trí ----------
    public JButton refreshButton() { return refresh; }

    /** Hàng điều khiển thẻ ảo (tự ẩn khi không chọn reader ảo). */
    public JComponent simulatorRow() { return simRow; }

    public CardState state() { return mgr.state(); }

    /** Đăng ký hàm gọi (trên EDT) mỗi khi CardState đổi. */
    public void addStateObserver(Consumer<CardState> c) { observers.add(c); }

    public boolean isSimulatorSelected() { return SimulatedCardTransport.READER_NAME.equals(mgr.selectedReader()); }

    // ---------- vòng đời ----------
    public void attach() {
        if (attached.compareAndSet(false, true)) mgr.addListener(listener);
        reloadReaders();
        onState(mgr.state());
    }

    public void detach() {
        if (attached.compareAndSet(true, false)) mgr.removeListener(listener);
    }

    // ---------- nội bộ ----------
    private JButton sim(String text, String icon, Runnable action, String tip) {
        JButton b = Buttons.secondary(text, icon);
        b.setToolTipText(tip);
        b.addActionListener(e -> {
            setSimBusy(true);
            Async.runVoid(action, () -> { setSimBusy(false); onState(mgr.state()); }, err -> {
                setSimBusy(false);
                Dialogs.error(this, err);
            });
        });
        simButtons.add(b);
        return b;
    }

    private void setSimBusy(boolean busy) { for (JButton b : simButtons) b.setEnabled(!busy); }

    private void reloadReaders() {
        updating = true;
        try {
            List<String> readers = mgr.readers();
            String sel = mgr.selectedReader();
            combo.removeAllItems();
            for (String r : readers) combo.addItem(r);
            combo.setSelectedItem(sel);
        } finally {
            updating = false;
        }
    }

    private void selectFromCombo() {
        String name = (String) combo.getSelectedItem();
        if (name == null || name.equals(mgr.selectedReader())) return;
        combo.setEnabled(false);
        Async.runVoid(() -> mgr.select(name), () -> { combo.setEnabled(true); onState(mgr.state()); }, e -> {
            combo.setEnabled(true);
            reloadReaders();
            Dialogs.error(this, e);
        });
    }

    private void doRefresh() {
        refresh.setEnabled(false);
        Async.runVoid(mgr::refresh, () -> { refresh.setEnabled(true); reloadReaders(); onState(mgr.state()); }, e -> {
            refresh.setEnabled(true);
            reloadReaders();
            onState(mgr.state());
            Dialogs.error(this, e);
        });
    }

    private void onState(CardState s) {
        chip.setStatus(ReaderChip.toneOf(s), s == null ? "—" : s.name());
        chip.setToolTipText(s == null ? null : s.label());
        boolean simSel = isSimulatorSelected();
        simRow.setVisible(simSel);
        simInfo.setVisible(simSel);
        if (simSel) {
            SimulatedCardTransport sim = mgr.simulator();
            int st = sim.currentCardState();
            String pad = compact ? "" : "  ";
            simInfo.setText(!sim.isCardInserted() ? pad + "(chưa có thẻ trong reader)"
                    : pad + "(đã cắm thẻ " + (Apdu.isStateName(st) ? Apdu.stateName(st) : "?") + ")");
        }
        for (Consumer<CardState> o : new ArrayList<>(observers)) o.accept(s);
        revalidate();
        repaint();
    }
}
