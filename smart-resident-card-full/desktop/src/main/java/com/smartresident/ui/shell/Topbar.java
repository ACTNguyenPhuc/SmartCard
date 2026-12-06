package com.smartresident.ui.shell;

import com.smartresident.card.CardState;
import com.smartresident.card.CardStateListener;
import com.smartresident.security.Session;
import com.smartresident.ui.components.ReaderChip;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Backend;

import javax.swing.*;
import java.awt.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Topbar 56px: tiêu đề màn hình (20 đậm) | chip Reader, chip DB, "Role • Tên". */
public class Topbar extends JPanel {
    private final JLabel title = Theme.label("", Theme.FONT_TITLE, Theme.TEXT);
    private final ReaderChip readerChip = new ReaderChip();
    private final ReaderChip dbChip = new ReaderChip();
    private final JLabel userLabel = Theme.label("", Theme.font(13, Font.PLAIN), Theme.TEXT);
    private final CardStateListener cardListener;
    private ScheduledExecutorService poller;
    private final Consumer<CardState> onCardState;

    /** @param onCardState gọi (trên EDT) khi trạng thái thẻ đổi — để StatusBar cập nhật. */
    public Topbar(Consumer<CardState> onCardState) {
        super(new BorderLayout());
        this.onCardState = onCardState;
        setBackground(Theme.SURFACE);
        setPreferredSize(new Dimension(100, Theme.TOPBAR_HEIGHT));
        setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(0, 24, 0, 24)));
        add(title, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        right.setOpaque(false);
        JPanel wrap = new JPanel(new GridBagLayout());
        wrap.setOpaque(false);
        right.add(readerChip);
        right.add(dbChip);
        right.add(userLabel);
        wrap.add(right);
        add(wrap, BorderLayout.EAST);

        Session s = Session.current();
        userLabel.setText(s == null ? "" : Sidebar.displayRole(s.role()) + " • " + s.fullName());
        dbChip.setStatus(Theme.Tone.NEUTRAL, "DB: …");
        readerChip.setCardState(ReaderStatusProvider.state(), ReaderStatusProvider.selectedReader());

        cardListener = (state, reader) -> SwingUtilities.invokeLater(() -> {
            readerChip.setCardState(state, reader);
            if (this.onCardState != null) this.onCardState.accept(state);
        });
        ReaderStatusProvider.addListener(cardListener);
    }

    public void setTitle(String t) { title.setText(t); }

    public ReaderChip readerChip() { return readerChip; }
    public ReaderChip dbChip() { return dbChip; }

    /** Bắt đầu poll DB mỗi 5s (ngoài EDT). */
    public void startPolling() {
        if (poller != null) return;
        poller = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "ui-db-poll"); t.setDaemon(true); return t; });
        poller.scheduleWithFixedDelay(() -> {
            boolean ok = Backend.isDbOnline();
            SwingUtilities.invokeLater(() -> dbChip.setOnline(ok));
        }, 0, 5, TimeUnit.SECONDS);
    }

    public void dispose() {
        if (poller != null) { poller.shutdownNow(); poller = null; }
        ReaderStatusProvider.removeListener(cardListener);
    }
}
