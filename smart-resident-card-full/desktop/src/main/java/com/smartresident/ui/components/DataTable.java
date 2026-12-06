package com.smartresident.ui.components;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import javax.swing.event.ListSelectionEvent;
import javax.swing.table.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.*;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Bảng dữ liệu theo Figma: header nền #F8FAFC chữ đậm, hàng cao 40, zebra nhẹ, chọn hàng nền nhạt,
 * cột trạng thái dùng {@link StatusBadge}, cột số căn phải, sắp xếp client-side (bấm header).
 * <pre>
 * DataTable t = new DataTable("Mã", "Họ tên", "Trạng thái").statusColumns(2);
 * t.setRows(List.of(new Object[]{"CD-1","A","ACTIVE"}));
 * t.onSelect(row -> ...);   // row = Object[] dữ liệu hàng (null khi bỏ chọn)
 * </pre>
 */
public class DataTable extends JPanel {
    private final JTable table = new JTable();
    private final JScrollPane scroll;
    private DefaultTableModel model;
    private TableRowSorter<TableModel> sorter;
    private final Set<Integer> statusCols = new HashSet<>();
    private final Set<Integer> rightCols = new HashSet<>();
    private int actionCol = -1;
    private Function<Object[], String[]> actionLabels;
    private BiConsumer<Object[], String> actionHandler;
    private Consumer<Object[]> selectListener;
    private Consumer<Object[]> doubleClickListener;
    private String emptyText = "Không có dữ liệu";

    public DataTable(String... columns) {
        super(new BorderLayout());
        setOpaque(false);
        table.setFillsViewportHeight(true);
        table.setRowHeight(Theme.ROW_HEIGHT);
        table.setShowVerticalLines(false);
        table.setShowHorizontalLines(true);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.setGridColor(Theme.BORDER);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFont(Theme.FONT_BODY);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
        table.setFocusable(true);
        table.putClientProperty("JTable.showFocusedCell", false);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setPreferredSize(new Dimension(10, Theme.ROW_HEIGHT));
        table.getTableHeader().setDefaultRenderer(new HeaderRenderer());
        table.setDefaultRenderer(Object.class, new CellRenderer());
        table.setDefaultRenderer(Number.class, new CellRenderer());
        table.getSelectionModel().addListSelectionListener(this::selectionChanged);
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { clicked(e); }
        });
        table.addMouseMotionListener(new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) { hover(e); }
        });
        scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(Theme.SURFACE);
        add(scroll, BorderLayout.CENTER);
        setColumns(columns);
    }

    // ---------- API ----------
    public JTable table() { return table; }

    /** Bảng nằm trong khung cuộn của màn khác (vd Dashboard): không nuốt con lăn chuột, để khung ngoài cuộn. */
    public DataTable wheelToParent() {
        scroll.setWheelScrollingEnabled(false);
        for (java.awt.event.MouseWheelListener l : scroll.getMouseWheelListeners()) scroll.removeMouseWheelListener(l);
        scroll.addMouseWheelListener(e -> {   // chuyển nguyên sự kiện lên cha (FlatLaf vẫn tự gắn listener nuốt con lăn)
            Container p = scroll.getParent();
            if (p != null) p.dispatchEvent(SwingUtilities.convertMouseEvent(scroll, e, p));
        });
        return this;
    }

    /** Định nghĩa lại cột (xóa dữ liệu). */
    public DataTable setColumns(String... columns) {
        setModel(new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
            @Override public Class<?> getColumnClass(int c) {
                for (int r = 0; r < getRowCount(); r++) {
                    Object v = getValueAt(r, c);
                    if (v != null) return v instanceof Number ? Number.class : (v instanceof Comparable ? v.getClass() : Object.class);
                }
                return Object.class;
            }
        });
        return this;
    }

    /** Dùng TableModel tùy ý (sorter được tạo lại). */
    public void setModel(TableModel m) {
        model = m instanceof DefaultTableModel ? (DefaultTableModel) m : null;
        table.setModel(m);
        sorter = new TableRowSorter<>(m);
        table.setRowSorter(sorter);
        applyColumnRenderers();
    }

    public void setRows(List<Object[]> rows) {
        if (model == null) throw new IllegalStateException("setRows chỉ dùng với DefaultTableModel");
        table.clearSelection();
        // Tháo sorter khi cập nhật hàng loạt để không còn chỉ số hàng cũ (tránh cảnh báo "row index is bigger...").
        javax.swing.RowSorter<? extends TableModel> rs = table.getRowSorter();
        List<? extends javax.swing.RowSorter.SortKey> keys = rs == null ? null : rs.getSortKeys();
        if (rs != null) table.setRowSorter(null);
        model.setRowCount(0);
        if (rows != null) for (Object[] r : rows) model.addRow(r);
        if (rs != null) {
            table.setRowSorter(rs);
            try { rs.setSortKeys(keys); } catch (RuntimeException ignored) { }
        }
        applyColumnRenderers();
        revalidate();
        repaint();
    }

    public int rowCount() { return table.getModel().getRowCount(); }

    /** Cột (0-based) hiển thị bằng StatusBadge. */
    public DataTable statusColumns(int... cols) { for (int c : cols) statusCols.add(c); applyColumnRenderers(); return this; }

    /** Cột căn phải (cột Number tự căn phải). */
    public DataTable rightAlignColumns(int... cols) { for (int c : cols) rightCols.add(c); applyColumnRenderers(); return this; }

    /** Chiều rộng ưu tiên theo cột (px); 0 hoặc thiếu = tự chia. */
    public DataTable columnWidths(int... widths) {
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++)
            if (widths[i] > 0) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        return this;
    }

    /** Cột thao tác dạng link ("Xem  Sửa"): nhãn theo từng hàng, click -> handler(row, nhãn). */
    public DataTable actionColumn(int col, Function<Object[], String[]> labelsFor, BiConsumer<Object[], String> handler) {
        this.actionCol = col;
        this.actionLabels = labelsFor;
        this.actionHandler = handler;
        applyColumnRenderers();
        return this;
    }

    public DataTable actionColumn(int col, String[] labels, BiConsumer<Object[], String> handler) {
        return actionColumn(col, r -> labels, handler);
    }

    public void onSelect(Consumer<Object[]> l) { this.selectListener = l; }
    public void onDoubleClick(Consumer<Object[]> l) { this.doubleClickListener = l; }

    /** Dữ liệu hàng đang chọn (theo model) hoặc null. */
    public Object[] selectedRow() {
        int r = selectedModelRow();
        return r < 0 ? null : rowAt(r);
    }

    /** Chỉ số hàng trong model (không phải view) hoặc -1. */
    public int selectedModelRow() {
        int v = table.getSelectedRow();
        return v < 0 ? -1 : table.convertRowIndexToModel(v);
    }

    public Object[] rowAt(int modelRow) {
        TableModel m = table.getModel();
        Object[] o = new Object[m.getColumnCount()];
        for (int c = 0; c < o.length; c++) o[c] = m.getValueAt(modelRow, c);
        return o;
    }

    public void clearSelection() { table.clearSelection(); }

    public void setEmptyText(String t) { this.emptyText = t; }

    // ---------- nội bộ ----------
    private void applyColumnRenderers() {
        TableColumnModel cm = table.getColumnModel();
        for (int i = 0; i < cm.getColumnCount(); i++) {
            TableColumn tc = cm.getColumn(i);
            int mi = tc.getModelIndex();
            if (statusCols.contains(mi)) tc.setCellRenderer(new BadgeRenderer());
            else if (mi == actionCol) tc.setCellRenderer(new LinkRenderer());
            else tc.setCellRenderer(new CellRenderer());
        }
    }

    private void selectionChanged(ListSelectionEvent e) {
        if (e.getValueIsAdjusting()) return;
        if (selectListener != null) selectListener.accept(selectedRow());
    }

    private void clicked(MouseEvent e) {
        int vr = table.rowAtPoint(e.getPoint());
        int vc = table.columnAtPoint(e.getPoint());
        if (vr < 0 || vc < 0) return;
        int mc = table.convertColumnIndexToModel(vc);
        int mr = table.convertRowIndexToModel(vr);
        if (mc == actionCol && actionHandler != null && SwingUtilities.isLeftMouseButton(e)) {
            Object[] row = rowAt(mr);
            String[] labels = actionLabels.apply(row);
            Rectangle cell = table.getCellRect(vr, vc, false);
            String hit = hitLink(labels, e.getX() - cell.x - 12);
            if (hit != null) { actionHandler.accept(row, hit); return; }
        }
        if (e.getClickCount() == 2 && doubleClickListener != null) doubleClickListener.accept(rowAt(mr));
    }

    private void hover(MouseEvent e) {
        int vr = table.rowAtPoint(e.getPoint());
        int vc = table.columnAtPoint(e.getPoint());
        boolean link = false;
        if (vr >= 0 && vc >= 0 && table.convertColumnIndexToModel(vc) == actionCol && actionLabels != null) {
            Object[] row = rowAt(table.convertRowIndexToModel(vr));
            Rectangle cell = table.getCellRect(vr, vc, false);
            link = hitLink(actionLabels.apply(row), e.getX() - cell.x - 12) != null;
        }
        table.setCursor(Cursor.getPredefinedCursor(link ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
    }

    private String hitLink(String[] labels, int x) {
        if (labels == null) return null;
        FontMetrics fm = table.getFontMetrics(Theme.FONT_BODY);
        int pos = 0;
        for (String l : labels) {
            int w = fm.stringWidth(l);
            if (x >= pos && x <= pos + w) return l;
            pos += w + LINK_GAP;
        }
        return null;
    }

    private static final int LINK_GAP = 12;

    @Override protected void paintChildren(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        RoundRectangle2D.Float rr = new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), Theme.ARC * 2, Theme.ARC * 2);
        // Tô nền bo tròn rồi cắt nội dung theo hình bo
        g2.setColor(Theme.SURFACE);
        g2.fill(rr);
        Graphics2D gc = (Graphics2D) g.create();
        gc.clip(rr);
        super.paintChildren(gc);
        gc.dispose();
        g2.setStroke(new BasicStroke(1f));
        g2.setColor(Theme.BORDER);
        g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, Theme.ARC * 2, Theme.ARC * 2));
        if (table.getRowCount() == 0) {
            g2.setColor(Theme.TEXT_SECONDARY);
            g2.setFont(Theme.FONT_BODY);
            FontMetrics fm = g2.getFontMetrics();
            int y = Theme.ROW_HEIGHT + (getHeight() - Theme.ROW_HEIGHT) / 2;
            g2.drawString(emptyText, (getWidth() - fm.stringWidth(emptyText)) / 2, Math.min(y, Theme.ROW_HEIGHT + 40));
        }
        g2.dispose();
    }

    // ---------- renderers ----------
    private static void rowColors(JTable t, JComponent c, int row, boolean selected) {
        c.setOpaque(true);
        if (selected) c.setBackground(Theme.TABLE_SELECTION);
        else c.setBackground(row % 2 == 1 ? Theme.TABLE_ZEBRA : Theme.SURFACE);
        c.setForeground(Theme.TEXT);
    }

    private final class CellRenderer extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            JLabel l = (JLabel) super.getTableCellRendererComponent(t, v == null ? "—" : v, false, false, row, col);
            rowColors(t, l, row, sel);
            l.setFont(Theme.FONT_BODY);
            l.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            int mc = t.convertColumnIndexToModel(col);
            boolean right = v instanceof Number || rightCols.contains(mc);
            l.setHorizontalAlignment(right ? SwingConstants.RIGHT : SwingConstants.LEFT);
            if (v == null) l.setForeground(Theme.TEXT_SECONDARY);
            return l;
        }
    }

    private final class BadgeRenderer implements TableCellRenderer {
        private final JPanel panel = new JPanel(new GridBagLayout());
        private final JLabel dash = Theme.label("—", Theme.FONT_BODY, Theme.TEXT_SECONDARY);

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            panel.removeAll();
            rowColors(t, panel, row, sel);
            panel.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            GridBagConstraints gc = new GridBagConstraints();
            gc.anchor = GridBagConstraints.WEST;
            gc.weightx = 1;
            if (v == null || v.toString().isBlank() || v.toString().equals("—")) panel.add(dash, gc);
            else panel.add(StatusBadge.of(v.toString()), gc);
            return panel;
        }
    }

    private final class LinkRenderer implements TableCellRenderer {
        private String[] labels = new String[0];
        private final JComponent comp = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setColor(getBackground());
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setFont(Theme.FONT_BODY);
                g2.setColor(Theme.PRIMARY);
                FontMetrics fm = g2.getFontMetrics();
                int x = 12, y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                for (String l : labels) { g2.drawString(l, x, y); x += fm.stringWidth(l) + LINK_GAP; }
                g2.dispose();
            }
        };

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            rowColors(t, comp, row, sel);
            String[] l = actionLabels == null ? null : actionLabels.apply(rowAt(t.convertRowIndexToModel(row)));
            labels = l == null ? new String[0] : l;
            return comp;
        }
    }

    private final class HeaderRenderer extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            JLabel l = (JLabel) super.getTableCellRendererComponent(t, v, false, false, row, col);
            l.setOpaque(true);
            l.setBackground(Theme.TABLE_HEADER_BG);
            l.setForeground(Theme.TEXT_SECONDARY);
            l.setFont(Theme.FONT_TABLE_HEADER);
            l.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER), BorderFactory.createEmptyBorder(0, 12, 0, 12)));
            RowSorter<?> rs = t.getRowSorter();
            Icon ic = null;
            if (rs != null) {
                for (RowSorter.SortKey k : rs.getSortKeys()) {
                    if (k.getColumn() == t.convertColumnIndexToModel(col) && k.getSortOrder() != SortOrder.UNSORTED) {
                        ic = com.smartresident.ui.theme.Icons.get(k.getSortOrder() == SortOrder.ASCENDING ? "sort-up" : "sort-down", 10, Theme.TEXT_SECONDARY);
                    }
                }
            }
            l.setIcon(ic);
            l.setHorizontalTextPosition(SwingConstants.LEFT);
            l.setIconTextGap(6);
            Object mv = null;
            int mc = t.convertColumnIndexToModel(col);
            if (t.getModel().getRowCount() > 0) mv = t.getModel().getValueAt(0, mc);
            l.setHorizontalAlignment(mv instanceof Number || rightCols.contains(mc)
                    ? SwingConstants.RIGHT : SwingConstants.LEFT);
            return l;
        }
    }
}
