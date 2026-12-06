package com.smartresident.ui.shell;

import com.smartresident.error.AppException;
import com.smartresident.security.Session;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Backend;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Cửa sổ chính 1366×768 (min 1100×680): Sidebar WEST | Topbar NORTH | CardLayout CENTER (trong JScrollPane) | StatusBar SOUTH.
 * Màn hình tạo lười qua {@link ScreenFactory}, cache; {@link ScreenPanel#onShow()} gọi mỗi lần vào.
 */
public class MainFrame extends JFrame {
    private final Sidebar sidebar;
    private final Topbar topbar;
    private final StatusBar statusBar;
    private final CardLayout cards = new VisibleCardLayout();
    private final ContentHost host = new ContentHost(cards);
    private final Map<NavItem, ScreenPanel> screens = new EnumMap<>(NavItem.class);
    private NavItem current;
    private Consumer<MainFrame> afterLogout = f -> {};

    public MainFrame() {
        super("Smart Resident Card");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        getContentPane().setBackground(Theme.BG);
        setLayout(new BorderLayout());

        sidebar = new Sidebar(this::showScreen, this::confirmLogout);
        statusBar = new StatusBar();
        topbar = new Topbar(statusBar::setCardState);
        // Theo Figma: sidebar chạy suốt chiều cao; topbar + nội dung nằm bên phải; status bar toàn chiều rộng ở đáy.
        add(sidebar, BorderLayout.WEST);
        add(statusBar, BorderLayout.SOUTH);
        JPanel right = new JPanel(new BorderLayout());
        right.setOpaque(false);
        right.add(topbar, BorderLayout.NORTH);

        host.setBorder(BorderFactory.createEmptyBorder(Theme.SP_XL, Theme.SP_XL, Theme.SP_XL, Theme.SP_XL));
        host.setOpaque(false);
        JScrollPane sp = new JScrollPane(host);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getViewport().setBackground(Theme.BG);
        sp.setBackground(Theme.BG);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        right.add(sp, BorderLayout.CENTER);
        add(right, BorderLayout.CENTER);

        setMinimumSize(new Dimension(1100, 680));
        Rectangle usable = GraphicsEnvironment.isHeadless() ? new Rectangle(0, 0, 1366, 768)
                : GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1366, usable.width), Math.min(768, usable.height));
        setLocationRelativeTo(null);

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { exit(); }
        });

        // màn mặc định: Dashboard nếu có quyền, ngược lại mục hiển thị đầu tiên
        NavItem first = null;
        for (NavItem it : NavItem.values()) if (sidebar.has(it)) { first = it; break; }
        if (sidebar.has(NavItem.DASHBOARD)) first = NavItem.DASHBOARD;
        if (first != null) showScreen(first);
    }

    public Sidebar sidebar() { return sidebar; }
    public Topbar topbar() { return topbar; }
    public StatusBar statusBar() { return statusBar; }
    public NavItem currentItem() { return current; }
    public ScreenPanel currentScreen() { return current == null ? null : screens.get(current); }

    /** Gọi sau khi đăng xuất xong (App dùng để mở LoginFrame). */
    public void setAfterLogout(Consumer<MainFrame> c) { this.afterLogout = c == null ? f -> {} : c; }

    /** Bật poll trạng thái DB (gọi sau khi hiển thị). */
    public void startBackgroundWork() { topbar.startPolling(); }

    public void showScreen(NavItem item) {
        if (!sidebar.has(item)) return;   // không đủ quyền: không hiện
        ScreenPanel sp = screens.get(item);
        if (sp == null) {
            sp = ScreenFactory.create(item);
            screens.put(item, sp);
            host.add(sp, item.name());
        }
        current = item;
        sidebar.select(item);
        cards.show(host, item.name());
        String t;
        try { t = sp.title(); } catch (Throwable ex) { t = item.label(); }
        topbar.setTitle(t == null || t.isEmpty() ? item.label() : t);
        statusBar.setStatus("Sẵn sàng");
        host.revalidate();
        host.repaint();
        try {
            sp.onShow();
        } catch (Throwable ex) {
            Dialogs.error(this, Async.toAppException(ex));
        }
    }

    private void confirmLogout() {
        if (!Dialogs.confirm(this, "Đăng xuất", "Bạn có chắc chắn muốn đăng xuất khỏi hệ thống?", false, "Đăng xuất", "Hủy")) return;
        Async.runVoid(Backend::logout, this::afterLogoutDone, (AppException e) -> afterLogoutDone());
    }

    private void afterLogoutDone() {
        topbar.dispose();
        dispose();
        afterLogout.accept(this);
    }

    private void exit() {
        if (!Dialogs.confirm(this, "Thoát ứng dụng", "Thoát Smart Resident Card? Phiên làm việc sẽ được đóng.", false, "Thoát", "Ở lại")) return;
        Async.runVoid(Backend::logout, () -> { topbar.dispose(); dispose(); System.exit(0); },
                e -> { dispose(); System.exit(0); });
    }

    // ---- khối nội dung: theo chiều rộng viewport, chỉ cuộn dọc khi nội dung cao hơn ----
    private static final class ContentHost extends JPanel implements Scrollable {
        ContentHost(LayoutManager lm) { super(lm); }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return o == SwingConstants.VERTICAL ? r.height - 32 : r.width; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() {
            Container p = getParent();
            return p instanceof JViewport && ((JViewport) p).getHeight() >= getPreferredSize().height;
        }
    }

    /** CardLayout chỉ tính kích thước theo thẻ đang hiển thị (không lấy max của mọi màn). */
    private static final class VisibleCardLayout extends CardLayout {
        @Override public Dimension preferredLayoutSize(Container parent) {
            synchronized (parent.getTreeLock()) {
                Insets in = parent.getInsets();
                for (Component c : parent.getComponents()) {
                    if (c.isVisible()) {
                        Dimension d = c.getPreferredSize();
                        return new Dimension(d.width + in.left + in.right, d.height + in.top + in.bottom);
                    }
                }
                return super.preferredLayoutSize(parent);
            }
        }

        @Override public Dimension minimumLayoutSize(Container parent) {
            synchronized (parent.getTreeLock()) {
                Insets in = parent.getInsets();
                for (Component c : parent.getComponents()) {
                    if (c.isVisible()) {
                        Dimension d = c.getMinimumSize();
                        return new Dimension(d.width + in.left + in.right, d.height + in.top + in.bottom);
                    }
                }
                return super.minimumLayoutSize(parent);
            }
        }
    }
}
