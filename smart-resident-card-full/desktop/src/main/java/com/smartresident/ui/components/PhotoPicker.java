package com.smartresident.ui.components;

import com.smartresident.error.AppException;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Khối chọn / xem trước / đổi / xóa ảnh chân dung trong form cư dân. Bên trái ảnh đầy đủ, bên cạnh bản "ghi lên thẻ"
 * (64×64 thang xám JPEG, phóng to nearest-neighbor để thấy đúng chất lượng trên thẻ) kèm dung lượng.
 * Chọn tệp -> xử lý nền ({@link PhotoCodec#process}) -> xem trước; chỉ khi bấm Lưu của form mới ghi vào DB
 * ({@link #pending()} / {@link #removeRequested()}).
 */
public class PhotoPicker extends JPanel {

    private final PortraitView full = new PortraitView(104);
    private final PortraitView card = new PortraitView(64).setPixelated(true);
    private final JLabel line1 = Theme.label(" ", Theme.FONT_LABEL_BOLD, Theme.TEXT);
    private final JLabel line2 = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final JLabel cardInfo = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final JButton choose = Buttons.secondary("Chọn ảnh…", "upload");
    private final JButton remove = Buttons.text("Xóa ảnh", "trash");
    private final Consumer<String> onError;
    private final Runnable onChange;
    private File lastDir;

    private PhotoCodec.Processed pending;     // ảnh mới đã chọn, chưa lưu
    private boolean removeRequested;
    private boolean hasExisting;
    private String existingInfo = "";

    /** @param onError nhận thông báo lỗi (hiện trên form); @param onChange gọi sau mỗi thay đổi (để form tính lại kích thước). */
    public PhotoPicker(Consumer<String> onError, Runnable onChange) {
        super(new BorderLayout(16, 0));
        this.onError = onError == null ? s -> { } : onError;
        this.onChange = onChange == null ? () -> { } : onChange;
        setOpaque(false);

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.setOpaque(false);
        left.add(full);
        add(left, BorderLayout.WEST);

        JPanel mid = new JPanel();
        mid.setOpaque(false);
        mid.setLayout(new BoxLayout(mid, BoxLayout.Y_AXIS));
        line1.setAlignmentX(LEFT_ALIGNMENT);
        line2.setAlignmentX(LEFT_ALIGNMENT);
        JPanel btns = new JPanel();
        btns.setOpaque(false);
        btns.setLayout(new BoxLayout(btns, BoxLayout.X_AXIS));
        btns.setAlignmentX(LEFT_ALIGNMENT);
        btns.add(choose);
        btns.add(Box.createHorizontalStrut(8));
        btns.add(remove);
        mid.add(line1);
        mid.add(Box.createVerticalStrut(2));
        mid.add(line2);
        mid.add(Box.createVerticalStrut(10));
        mid.add(btns);
        add(mid, BorderLayout.CENTER);

        JPanel right = new JPanel();
        right.setOpaque(false);
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        JLabel cap = Theme.label("Bản ghi lên thẻ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        cap.setAlignmentX(CENTER_ALIGNMENT);
        card.setAlignmentX(CENTER_ALIGNMENT);
        cardInfo.setAlignmentX(CENTER_ALIGNMENT);
        right.add(cap);
        right.add(Box.createVerticalStrut(4));
        right.add(card);
        right.add(Box.createVerticalStrut(4));
        right.add(cardInfo);
        add(right, BorderLayout.EAST);

        choose.addActionListener(e -> chooseFile());
        remove.addActionListener(e -> {
            pending = null;
            removeRequested = hasExisting;
            if (!hasExisting) full.setImage(null);
            refresh();
        });
        refresh();
    }

    // ------------------------------------------------------------------ API

    /** Nạp ảnh hiện có (đã lưu trong DB): ảnh đầy đủ + bản thẻ + mô tả. Gọi trên EDT. */
    public void setExisting(BufferedImage fullImg, BufferedImage cardImg, String info, String cardText) {
        hasExisting = fullImg != null;
        existingInfo = info == null ? "" : info;
        pending = null;
        removeRequested = false;
        full.setImage(fullImg);
        card.setImage(cardImg);
        cardInfo.setText(cardText == null ? " " : cardText);
        refresh();
    }

    /** Ảnh mới chọn (chưa lưu) hoặc null. */
    public PhotoCodec.Processed pending() { return pending; }

    /** Người dùng bấm "Xóa ảnh" cho ảnh đang có. */
    public boolean removeRequested() { return removeRequested; }

    /** Có thay đổi cần ghi (ảnh mới hoặc xóa)? */
    public boolean changed() { return pending != null || removeRequested; }

    public void setEditable(boolean e) {
        choose.setEnabled(e);
        remove.setEnabled(e);
    }

    // ------------------------------------------------------------------ nội bộ

    private void chooseFile() {
        JFileChooser fc = new JFileChooser(lastDir);
        fc.setDialogTitle("Chọn ảnh chân dung");
        fc.setAcceptAllFileFilterUsed(false);
        fc.setFileFilter(new FileNameExtensionFilter("Ảnh (JPG, PNG, GIF, BMP)", "jpg", "jpeg", "png", "gif", "bmp"));
        if (fc.showOpenDialog(SwingUtilities.getWindowAncestor(this)) != JFileChooser.APPROVE_OPTION) return;
        File f = fc.getSelectedFile();
        lastDir = f.getParentFile();
        load(f);
    }

    /** Đọc + xử lý tệp (nền), rồi hiện xem trước. Công khai để test/kéo-thả có thể gọi. */
    public void load(File f) {
        onError.accept(null);
        choose.setEnabled(false);
        line2.setText("Đang xử lý ảnh…");
        Async.run(() -> {
            long len = f.length();
            if (len > PhotoCodec.MAX_FILE_BYTES) {
                throw new AppException(com.smartresident.error.ErrorCode.VALIDATION_ERROR,
                        "Ảnh quá lớn (" + (len / 1024 / 1024) + " MB). Tối đa " + (PhotoCodec.MAX_FILE_BYTES / 1024 / 1024) + " MB.");
            }
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(f.toPath());
            } catch (IOException e) {
                throw new AppException(com.smartresident.error.ErrorCode.VALIDATION_ERROR, "Không đọc được tệp ảnh.", e);
            }
            PhotoCodec.Processed p = PhotoCodec.process(bytes);
            return new Object[]{p, PhotoCodec.decode(p.fullData()), decodeQuiet(p.cardData())};
        }, res -> {
            choose.setEnabled(true);
            pending = (PhotoCodec.Processed) res[0];
            removeRequested = false;
            full.setImage((BufferedImage) res[1]);
            card.setImage((BufferedImage) res[2]);
            cardInfo.setText(kb(pending.cardData().length) + " • 64×64 xám");
            refresh();
        }, e -> {
            choose.setEnabled(true);
            refresh();
            onError.accept(e.getMessage());
        });
    }

    private void refresh() {
        remove.setVisible(pending != null || (hasExisting && !removeRequested));
        if (pending != null) {
            line1.setText("Ảnh mới: " + pending.width() + "×" + pending.height() + " px • " + kb(pending.fullData().length));
            line2.setText("Sẽ lưu vào CSDL khi bấm Lưu; bản 64×64 xám để ghi lên thẻ.");
        } else if (removeRequested) {
            line1.setText("Sẽ xóa ảnh khi bấm Lưu");
            line2.setText("Ảnh trên thẻ (nếu đã ghi) không tự xóa.");
            full.setImage(null);
            card.setImage(null);
            cardInfo.setText(" ");
        } else if (hasExisting) {
            line1.setText("Ảnh chân dung");
            line2.setText(existingInfo);
        } else {
            line1.setText("Chưa có ảnh chân dung");
            line2.setText("JPG, PNG, GIF hoặc BMP, tối đa 5 MB. Ảnh được cắt vuông ở giữa.");
        }
        choose.setText(hasExisting || pending != null ? "Đổi ảnh…" : "Chọn ảnh…");
        revalidate();
        repaint();
        onChange.run();
    }

    public static String kb(int bytes) {
        return bytes < 1024 ? bytes + " B" : String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    }

    /** Giải mã ảnh JPEG nhỏ (bản thẻ); lỗi -> null. */
    public static BufferedImage decodeQuiet(byte[] data) {
        try {
            return data == null ? null : ImageIO.read(new ByteArrayInputStream(data));
        } catch (IOException e) {
            return null;
        }
    }
}
