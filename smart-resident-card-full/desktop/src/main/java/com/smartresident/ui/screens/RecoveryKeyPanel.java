package com.smartresident.ui.screens;

import com.smartresident.recovery.RecoveryKeyService;
import com.smartresident.recovery.RecoveryKeyService.RecoveryKeyInfo;
import com.smartresident.recovery.RecoveryKeyStore;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Tab "Khóa Recovery" (RECOVERY_KEY_MANAGE): vòng đời khóa Recovery của tổ chức — tạo khóa đầu tiên, xoay khóa (mã hóa lại
 * mọi ký quỹ W_recovery), thu hồi. Banner nêu rõ KeyStore PKCS12 chỉ là GIẢ LẬP HSM và vị trí file trên đĩa.
 */
final class RecoveryKeyPanel extends JPanel {
    private final RecoveryKeyService service = new RecoveryKeyService();
    private final DataTable table = new DataTable("Alias", "Trạng thái", "Vân tay (SHA-256)", "Thuật toán", "Ngày tạo", "Thẻ ký quỹ", "Ngưng/Thu hồi");
    private final StateView state = new StateView(table);
    private final JButton btnFirst = Buttons.primary("Tạo khóa Recovery đầu tiên", "plus");
    private final JButton btnRotate = Buttons.secondary("Xoay khóa", "arrows-rotate");
    private final JButton btnRevoke = Buttons.danger("Thu hồi", "ban");
    private final JPanel bannerHolder = new JPanel(new BorderLayout());

    private List<RecoveryKeyInfo> keys = new ArrayList<>();
    private RecoveryKeyInfo selected;
    private String storePath = "(đang đọc…)";
    private boolean applying, busy;
    private long seq;

    RecoveryKeyPanel() {
        super(new BorderLayout(0, 16));
        setOpaque(false);
        bannerHolder.setOpaque(false);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        actions.add(btnFirst);
        actions.add(btnRotate);
        actions.add(btnRevoke);
        JPanel top = new JPanel(new BorderLayout(0, 12));
        top.setOpaque(false);
        top.add(bannerHolder, BorderLayout.NORTH);
        top.add(actions, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);

        table.columnWidths(190, 100, 260, 130, 130, 90, 130);
        table.statusColumns(1);
        table.setEmptyText("Chưa có khóa Recovery nào");
        table.onSelect(r -> {
            if (applying) return;
            int mi = table.selectedModelRow();
            selected = mi >= 0 && mi < keys.size() ? keys.get(mi) : null;
            updateButtons();
        });
        add(state, BorderLayout.CENTER);

        JPanel card = Panels.card(new BorderLayout(), 12);
        card.add(RecoveryDialogs.wrapped("Vòng đời: tạo (ACTIVE) → xoay (khóa cũ RETIRED, ký quỹ mã hóa lại bằng khóa mới) → thu hồi (REVOKED). "
                + "Thẻ cấp mới luôn dùng khóa ACTIVE. Mọi thao tác ghi audit_log (không chứa mật khẩu hay khóa riêng).", 900), BorderLayout.CENTER);
        add(card, BorderLayout.SOUTH);

        btnFirst.addActionListener(e -> new RecoveryDialogs.FirstKeyDialog(this, service, storePath, k -> {
            Toaster.success(this, "Đã tạo khóa Recovery " + k.alias() + ".");
            reload();
        }).showDialog());
        btnRotate.addActionListener(e -> {
            int n = 0;
            for (RecoveryKeyInfo k : keys) if ("ACTIVE".equals(k.status()) || "RETIRED".equals(k.status())) n += k.activeEscrows();
            new RecoveryDialogs.RotateDialog(this, service, n, k -> {
                Toaster.success(this, "Đã xoay khóa: khóa mới " + k.alias() + " đang hoạt động.");
                reload();
            }).showDialog();
        });
        btnRevoke.addActionListener(e -> {
            if (selected == null) return;
            new RecoveryDialogs.RevokeDialog(this, service, selected, () -> {
                Toaster.success(this, "Đã thu hồi khóa " + selected.alias() + ".");
                reload();
            }).showDialog();
        });
        renderBanner();
        updateButtons();
    }

    void reload() {
        final long my = ++seq;
        state.showLoading();
        Async.run(() -> {
            String path;
            try { path = RecoveryKeyStore.configuredPath().toString(); } catch (RuntimeException e) { path = RecoveryKeyStore.defaultPath().toString(); }
            return new Object[]{service.list(), path, new RecoveryKeyStore(java.nio.file.Path.of(path)).exists()};
        }, res -> {
            if (my != seq) return;
            @SuppressWarnings("unchecked") List<RecoveryKeyInfo> list = (List<RecoveryKeyInfo>) res[0];
            storePath = (String) res[1];
            boolean exists = (Boolean) res[2];
            keys = new ArrayList<>(list);
            String keepAlias = selected == null ? null : selected.alias();
            applying = true;
            try {
                List<Object[]> data = new ArrayList<>();
                for (RecoveryKeyInfo k : keys) {
                    data.add(new Object[]{k.alias(), k.status(), k.fingerprint(), k.algorithm(), CardUi.dateTime(k.createdAt()),
                            String.valueOf(k.activeEscrows()), k.revokedAt() != null ? CardUi.dateTime(k.revokedAt()) : CardUi.dateTime(k.retiredAt())});
                }
                table.setRows(data);
                selected = null;
                for (int i = 0; i < keys.size(); i++) {
                    if (keys.get(i).alias().equals(keepAlias)) { selected = keys.get(i); table.table().setRowSelectionInterval(i, i); }
                }
            } finally {
                applying = false;
            }
            renderBanner(exists);
            if (keys.isEmpty()) state.showEmpty("key", "Chưa có khóa Recovery. Hãy tạo khóa đầu tiên để cấp được thẻ mới.", null, null);
            else state.showContent();
            updateButtons();
        }, e -> { if (my == seq) state.showError(e, this::reload); });
    }

    private boolean hasActive() {
        for (RecoveryKeyInfo k : keys) if ("ACTIVE".equals(k.status())) return true;
        return false;
    }

    private void updateButtons() {
        btnFirst.setEnabled(!busy && !hasActive());
        btnFirst.setToolTipText(hasActive() ? "Đã có khóa ACTIVE: dùng Xoay khóa" : null);
        btnRotate.setEnabled(!busy && hasActive());
        btnRevoke.setEnabled(!busy && selected != null && !"REVOKED".equals(selected.status()));
    }

    private void renderBanner() { renderBanner(null); }

    private void renderBanner(Boolean exists) {
        bannerHolder.removeAll();
        String file = exists == null ? "" : exists ? " (file tồn tại)" : " (CHƯA có file — tạo khóa đầu tiên để sinh file)";
        Banner b = new Banner(Theme.Tone.WARNING, "KeyStore PKCS12 này chỉ là GIẢ LẬP HSM cho đồ án: khóa riêng Recovery nằm trên đĩa máy desktop tại "
                + storePath + file + ", bảo vệ bằng mật khẩu — không có ranh giới phần cứng, không có kiểm soát M-of-N. "
                + "Môi trường thật cần HSM/KMS. Sao lưu file và mật khẩu ở nơi tách biệt; mất một trong hai thì mọi thẻ đã ký quỹ không khôi phục được.", 900);
        bannerHolder.add(b, BorderLayout.CENTER);
        bannerHolder.revalidate();
        bannerHolder.repaint();
    }
}
