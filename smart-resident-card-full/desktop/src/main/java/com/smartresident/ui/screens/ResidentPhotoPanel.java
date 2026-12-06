package com.smartresident.ui.screens;

import com.smartresident.photo.CardPhotoService;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.photo.ResidentPhoto;
import com.smartresident.photo.ResidentPhotoService;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.PhotoPicker;
import com.smartresident.ui.components.PortraitView;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.UUID;

/**
 * Khối "Ảnh chân dung" trong chi tiết cư dân: ảnh, thông tin, trạng thái đã/chưa ghi lên thẻ và nút "Ghi ảnh lên thẻ"
 * (khi có quyền cập nhật). Ảnh nạp nền; đổi cư dân giữa chừng thì bỏ kết quả cũ.
 */
final class ResidentPhotoPanel extends JPanel {
    private final ResidentPhotoService photos = new ResidentPhotoService();
    private final PortraitView portrait = new PortraitView(88);
    private final JLabel info = Theme.label("Đang tải…", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JLabel info2 = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final JLabel sync = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final JButton writeBtn = Buttons.secondary("Ghi ảnh lên thẻ", "microchip");
    private UUID residentId;
    private String residentName = "";
    private int seq;

    ResidentPhotoPanel(boolean canUpdate) {
        super(new BorderLayout(14, 0));
        setOpaque(false);
        setAlignmentX(LEFT_ALIGNMENT);
        add(portrait, BorderLayout.WEST);
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[]{info, info2, sync, writeBtn}) c.setAlignmentX(LEFT_ALIGNMENT);
        col.add(info);
        col.add(Box.createVerticalStrut(2));
        col.add(info2);
        col.add(Box.createVerticalStrut(2));
        col.add(sync);
        col.add(Box.createVerticalStrut(8));
        col.add(writeBtn);
        add(col, BorderLayout.CENTER);
        writeBtn.setVisible(false);
        writeBtn.setEnabled(canUpdate);
        writeBtn.addActionListener(e -> {
            if (residentId == null) return;
            writeBtn.setEnabled(false);
            PhotoCardSync.run(this, residentId, residentName, () -> { writeBtn.setEnabled(true); reload(); });
        });
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 96));
        if (!canUpdate) writeBtn.setToolTipText("Cần quyền cập nhật cư dân");
    }

    void load(UUID id, String name) {
        residentId = id;
        residentName = name == null ? "" : name;
        reload();
    }

    private void reload() {
        final UUID id = residentId;
        final int my = ++seq;
        portrait.setImage(null);
        info.setText("Đang tải ảnh…");
        info2.setText(" ");
        sync.setText(" ");
        writeBtn.setVisible(false);
        Async.run(() -> {
            ResidentPhoto p = photos.get(id);
            if (p == null) return null;
            BufferedImage img = PhotoCodec.decode(p.fullData());
            return new Object[]{p.meta(), downscale(img, 176)};
        }, res -> {
            if (my != seq) return;
            if (res == null) {
                info.setText("Chưa có ảnh chân dung");
                info2.setText("Thêm ảnh trong form Sửa cư dân.");
                return;
            }
            ResidentPhoto.Meta m = (ResidentPhoto.Meta) res[0];
            portrait.setImage((BufferedImage) res[1]);
            info.setText(m.width() + "×" + m.height() + " px • " + PhotoPicker.kb(m.byteSize()));
            info2.setText("Trên thẻ: 64×64 xám, " + PhotoPicker.kb(m.cardBytes()));
            if (m.syncedToCard()) {
                sync.setText("✓ Đã ghi lên thẻ lúc " + ResidentUiKit.dateTime(m.syncedAt()));
                sync.setForeground(Theme.SUCCESS);
            } else {
                sync.setText("Chưa ghi lên thẻ");
                sync.setForeground(Theme.WARNING);
            }
            writeBtn.setVisible(true);
            revalidate();
        }, e -> {
            if (my != seq) return;
            info.setText("Không tải được ảnh");
            info2.setText(e.getMessage());
        });
    }

    /** Thu nhỏ trước khi hiển thị để giữ bộ nhớ (ảnh gốc có thể rất lớn). */
    static BufferedImage downscale(BufferedImage src, int target) {
        int side = Math.min(src.getWidth(), src.getHeight());
        if (side <= target) return src;
        double k = (double) target / side;
        int w = Math.max(1, (int) Math.round(src.getWidth() * k)), h = Math.max(1, (int) Math.round(src.getHeight() * k));
        BufferedImage cur = src;
        int cw = src.getWidth(), ch = src.getHeight();
        while (cw / 2 >= w && ch / 2 >= h) {   // thu từng nửa để mịn
            cw /= 2; ch /= 2;
            cur = scaleOnce(cur, cw, ch);
        }
        return scaleOnce(cur, w, h);
    }

    private static BufferedImage scaleOnce(BufferedImage s, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(s, 0, 0, w, h, null);
        g.dispose();
        return out;
    }
}
