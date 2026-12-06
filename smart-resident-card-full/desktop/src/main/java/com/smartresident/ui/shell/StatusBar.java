package com.smartresident.ui.shell;

import com.smartresident.card.CardState;
import com.smartresident.security.Session;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.net.InetAddress;
import java.time.format.DateTimeFormatter;

/** Status bar 28px: "Sẵn sàng" | "Phiên: HH:mm • Máy trạm: X" | "v1.0 • Card state: Y". */
public class StatusBar extends JPanel {
    public static final String VERSION = "v1.0";
    private final JLabel status = label("Sẵn sàng");
    private final JLabel session = label("");
    private final JLabel card = label("");

    public StatusBar() {
        super(new GridBagLayout());
        setBackground(Theme.SURFACE);
        setPreferredSize(new Dimension(100, Theme.STATUSBAR_HEIGHT));
        setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(0, 16, 0, 16)));
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridy = 0;
        gc.anchor = GridBagConstraints.WEST;
        gc.insets = new Insets(0, 0, 0, 24);
        add(status, gc);
        add(session, gc);
        gc.weightx = 1;
        add(card, gc);
        Session s = Session.current();
        String host = s != null && s.workstation() != null ? s.workstation() : hostName();
        session.setText("Phiên: " + (s == null ? "—" : s.loginAt().format(DateTimeFormatter.ofPattern("HH:mm"))) + " • Máy trạm: " + host);
        setCardState(ReaderStatusProvider.state());
    }

    private static JLabel label(String t) { return Theme.label(t, Theme.FONT_SMALL, Theme.TEXT_SECONDARY); }

    private static String hostName() {
        try { return InetAddress.getLocalHost().getHostName(); } catch (Exception e) { return "localhost"; }
    }

    public void setStatus(String text) { status.setText(text); }
    public void setCardState(CardState s) { card.setText(VERSION + " • Card state: " + (s == null ? "—" : s.name())); }
}
