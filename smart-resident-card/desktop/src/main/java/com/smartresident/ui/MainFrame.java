package com.smartresident.ui;

import com.smartresident.card.CardService;
import com.smartresident.db.Database;

import javax.swing.JFrame;
import javax.swing.JTabbedPane;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.sql.Connection;
import java.sql.SQLException;

public class MainFrame extends JFrame {
    private final CardService card = new CardService();

    public MainFrame() {
        super("Smart Resident Card - Quản lý cư dân và thẻ");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(980, 600));
        setSize(1180, 700);
        setLocationRelativeTo(null);

        ResidentPanel residents = new ResidentPanel();
        ApartmentPanel apartments = new ApartmentPanel();
        CardPanel cards = new CardPanel(card);
        CardToolsPanel tools = new CardToolsPanel(card);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Cư dân", residents);
        tabs.addTab("Căn hộ", apartments);
        tabs.addTab("Thẻ cư dân", cards);
        tabs.addTab("Công cụ thẻ", tools);
        tabs.addChangeListener(e -> {
            switch (tabs.getSelectedIndex()) {
                case 0 -> residents.reload();
                case 1 -> apartments.reload();
                case 2 -> cards.reload();
                default -> { }
            }
        });

        setLayout(new BorderLayout());
        add(new ReaderBar(card), BorderLayout.NORTH);
        add(tabs, BorderLayout.CENTER);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                card.close();
            }
        });
        if (checkDatabase()) {
            residents.reload();
            apartments.reload();
            cards.reload();
        }
    }

    private boolean checkDatabase() {
        try (Connection c = Database.get()) {
            setTitle(getTitle() + "  [CSDL: " + c.getCatalog() + "]");
            return true;
        } catch (SQLException e) {
            UiUtil.error(this, "Không kết nối được CSDL PostgreSQL:\n" + Database.friendlyMessage(e)
                    + "\n\nKiểm tra file db.properties và đã chạy database/schema.sql chưa.");
            return false;
        }
    }
}
