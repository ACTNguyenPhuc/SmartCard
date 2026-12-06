package com.smartresident.ui.screens;

import com.smartresident.card.CardManager;
import com.smartresident.card.CardState;
import com.smartresident.card.CardStateListener;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.ReaderChip;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;

/**
 * Trạng thái reader/thẻ (chip) + điều khiển thẻ ảo cho reader Simulator (đưa thẻ vào / rút thẻ) + làm mới.
 * Dùng chung cho Check-in, tạo booking có xác thực thẻ và thanh toán. Callback của {@link CardManager} (thread nền)
 * luôn được chuyển sang EDT; listener được gỡ khi panel bị tháo khỏi cửa sổ.
 */
final class PaymentReaderPanel extends JPanel {
    private final ReaderChip readerChip = new ReaderChip();
    private final ReaderChip stateChip = new ReaderChip();
    private final JButton insert = Buttons.secondary("Đưa thẻ ảo vào", "sim-card");
    private final JButton remove = Buttons.secondary("Rút thẻ", "arrow-right-from-bracket");
    private final JButton refresh = Buttons.icon("rotate", "Làm mới trạng thái reader");
    private final JLabel stateText = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final JPanel simRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    private Runnable onChange = () -> {};
    private final CardStateListener listener = (st, reader) -> SwingUtilities.invokeLater(this::update);

    PaymentReaderPanel() {
        super();
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        chips.setOpaque(false);
        chips.setAlignmentX(LEFT_ALIGNMENT);
        chips.add(readerChip);
        chips.add(stateChip);
        chips.add(refresh);
        add(chips);
        stateText.setAlignmentX(LEFT_ALIGNMENT);
        stateText.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        add(stateText);
        simRow.setOpaque(false);
        simRow.setAlignmentX(LEFT_ALIGNMENT);
        simRow.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        insert.setToolTipText("Reader ảo: cắm thẻ ảo đã cấp (Simulator)");
        simRow.add(insert);
        simRow.add(remove);
        add(simRow);

        insert.addActionListener(e -> simAction(true));
        remove.addActionListener(e -> simAction(false));
        refresh.addActionListener(e -> Async.run(() -> { CardManager.get().refresh(); return Boolean.TRUE; },
                ok -> update(), err -> Toaster.error(this, err.getMessage())));
        update();
    }

    /** Gọi (trên EDT) mỗi khi trạng thái thẻ/reader đổi. */
    void onChange(Runnable r) { this.onChange = r == null ? () -> {} : r; }

    CardState state() { return CardManager.get().state(); }

    /** Có thẻ trong reader (CARD_DETECTED trở lên) và không lỗi. */
    boolean cardReady() {
        CardState s = state();
        return s == CardState.CARD_DETECTED || s == CardState.APPLET_SELECTED || s == CardState.PIN_VERIFIED;
    }

    private boolean simSelected() { return CardManager.SIMULATOR_READER.equals(CardManager.get().selectedReader()); }

    private void simAction(boolean in) {
        insert.setEnabled(false);
        remove.setEnabled(false);
        Async.run(() -> {
            if (in) CardManager.get().simulator().insertCard(); else CardManager.get().simulator().removeCard();
            CardManager.get().refresh();
            return Boolean.TRUE;
        }, ok -> update(), err -> { update(); Toaster.error(this, err.getMessage()); });
    }

    void update() {
        CardManager m = CardManager.get();
        CardState st = m.state();
        readerChip.setCardState(st, m.selectedReader());
        stateChip.setStatus(ReaderChip.toneOf(st), st.name());
        stateText.setText(st.label());
        boolean sim = simSelected();
        simRow.setVisible(sim);
        boolean inserted = sim && m.simulator().isCardInserted();
        insert.setEnabled(sim && !inserted);
        remove.setEnabled(sim && inserted);
        revalidate();
        repaint();
        onChange.run();
    }

    @Override public void addNotify() {
        super.addNotify();
        CardManager.get().addListener(listener);
        update();
    }

    @Override public void removeNotify() {
        CardManager.get().removeListener(listener);
        super.removeNotify();
    }
}
