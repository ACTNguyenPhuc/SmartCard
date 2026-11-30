package com.smartresident;

import com.formdev.flatlaf.FlatLightLaf;
import com.smartresident.ui.MainFrame;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

public final class App {
    private App() {
    }

    public static void main(String[] args) {
        FlatLightLaf.setup();
        UIManager.put("Button.arc", 10);
        UIManager.put("Component.arc", 10);
        UIManager.put("TextComponent.arc", 10);
        SwingUtilities.invokeLater(() -> new MainFrame().setVisible(true));
    }
}
