package com.smartresident.ui.screens;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.KeyInfo;
import com.smartresident.card.PhotoCardInfo;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.error.AppException;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.PhotoPicker;
import com.smartresident.ui.components.PortraitView;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;

/**
 * "Xem thông tin thẻ": dữ liệu đang lưu TRÊN chip của thẻ trong đầu đọc, đọc trực tiếp bằng APDU (không cần PIN).
 * Dữ liệu nhạy cảm được che: mã định danh/khóa chỉ hiện đầu–cuối, PIN/PUK chỉ báo số lần thử còn lại (chip không bao giờ trả PIN/PUK
 * hay khóa riêng), ảnh chân dung mặc định ẩn và chỉ hiện khi người dùng bấm "Hiện ảnh".
 */
final class CardDataDialog {
    private CardDataDialog() {}

    /** Dữ liệu đọc từ chip (đọc trong luồng nền). */
    record Data(CardInfo info, KeyInfo key, byte[] pub, PhotoCardInfo photo, String photoNote, BufferedImage photoImage) {}

    static void open(Component parent) {
        Async.run(CardDataDialog::read, d -> show(parent, d), (AppException e) -> Dialogs.error(parent, e));
    }

    static Data read() {
        CardService svc = CardManager.get().service();
        CardInfo info = svc.getCardInfo();
        KeyInfo key = null;
        byte[] pub = null;
        if (!info.isBlank()) {
            try {
                key = svc.getKeyInfo();
                pub = svc.getPublicKey();
            } catch (AppException ignored) { /* thẻ chưa có khóa */ }
        }
        PhotoCardInfo photo = null;
        String note = null;
        BufferedImage img = null;
        if (!info.isBlank()) {
            try {
                photo = svc.getPhotoInfo();
                if (photo.hasPhoto() && !photo.incomplete()) img = PhotoCodec.decode(svc.readPhoto());
            } catch (AppException e) {
                note = "Applet trên thẻ không hỗ trợ ảnh hoặc đọc ảnh lỗi: " + e.userMessage();
            }
        }
        return new Data(info, key, pub, photo, note, img);
    }

    // ------------------------------------------------------------------ che dữ liệu

    /** 0a0b0c0d-••••-••••-••••-••••••••5666: chỉ giữ 8 ký tự đầu và 4 ký tự cuối. */
    static String maskUuid(UUID id) {
        if (id == null) return "—";
        String s = id.toString().toUpperCase();
        return s.substring(0, 8) + "-••••-••••-••••-••••••••" + s.substring(32);
    }

    /** Hex kỹ thuật: giữ {@code head} byte đầu và {@code tail} byte cuối, giữa là "…". */
    static String maskHex(byte[] b, int head, int tail) {
        if (b == null) return "—";
        if (b.length <= head + tail) return PublicKeys.format(b);
        return PublicKeys.format(Arrays.copyOf(b, head)) + " … " + PublicKeys.format(Arrays.copyOfRange(b, b.length - tail, b.length));
    }

    private static String flags(CardInfo ci) {
        return ci.pinMustChange() ? "PIN_MUST_CHANGE (phải đổi PIN lần đầu)" : "không có cờ nào";
    }

    // ------------------------------------------------------------------ giao diện

    private static void show(Component parent, Data d) { build(parent, d).showDialog(); }

    /** Dựng dialog (chưa hiển thị) — dùng cả cho chụp ảnh giao diện. */
    static FormDialog build(Component parent, Data d) {
        FormDialog dlg = new FormDialog(parent, "Thông tin lưu trên thẻ", "Đọc trực tiếp từ chip • dữ liệu nhạy cảm đã được che");
        dlg.setOkText("Đóng").setShowCancel(false).setBodyWidth(560);
        JPanel p = CardUi.column();

        Banner b = new Banner(Theme.Tone.INFO,
                "PIN, PUK và khóa riêng được sinh/giữ bên trong chip và không thể đọc ra qua APDU; chỉ hiển thị trạng thái. "
                        + "Mã định danh và khóa công khai chỉ hiện phần đầu–cuối.", 460);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);

        CardInfo ci = d.info();
        section(p, "Định danh & trạng thái");
        row(p, "Applet", "AID " + PublicKeys.format(Apdu.AID) + "  •  phiên bản v" + ci.appletVersion(), true);
        row(p, "Trạng thái chip", ci.stateName(), false);
        if (ci.isBlank()) {
            row(p, "Dữ liệu", "Thẻ trống — chưa cá thể hóa, chưa có mã thẻ, khóa hay PIN.", false);
        } else {
            row(p, "card_id", maskUuid(ci.cardId()), true);
            row(p, "Cờ", flags(ci), false);

            section(p, "Bảo mật (không đọc được giá trị)");
            row(p, "PIN", "••••••  (còn " + ci.pinTriesLeft() + " lần thử)", true);
            row(p, "PUK", "••••••••  (còn " + ci.pukTriesLeft() + " lần thử)", true);
            row(p, "Khóa riêng", "Nằm trong chip, không thể đọc", false);

            section(p, "Khóa số");
            if (d.key() == null) {
                row(p, "Khóa", "Thẻ chưa có khóa", false);
            } else {
                row(p, "key_id", maskUuid(d.key().keyId()), true);
                row(p, "Thuật toán", "ECDSA P-256 / SHA-256 • " + d.key().keySizeBits() + " bit", false);
                row(p, "Public key", maskHex(d.pub(), 3, 2) + "   (65 byte)", true);
                row(p, "Fingerprint", maskHex(d.key().fingerprint(), 4, 4) + "   (SHA-256)", true);
            }

            section(p, "Ảnh chân dung");
            photoSection(p, d);
        }
        // nội dung dài: cuộn trong khung cao tối đa 500 px để hộp thoại luôn vừa màn hình
        JScrollPane sp = new JScrollPane(p, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setPreferredSize(new Dimension(540, 500));
        dlg.setBody(sp);
        return dlg;
    }

    /** Dữ liệu mẫu cho ảnh minh họa giao diện (không đụng thẻ). */
    static Data sample() {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = img.createGraphics();
        g.setPaint(new GradientPaint(0, 0, Color.DARK_GRAY, 64, 64, Color.LIGHT_GRAY));
        g.fillRect(0, 0, 64, 64);
        g.dispose();
        byte[] pub = new byte[65];
        pub[0] = 4;
        for (int i = 1; i < 65; i++) pub[i] = (byte) (i * 37);
        byte[] fp = new byte[32];
        for (int i = 0; i < 32; i++) fp[i] = (byte) (i * 11 + 5);
        return new Data(new CardInfo(UUID.fromString("0a0b0c0d-1111-2222-3333-444455556666"), 1, 0, Apdu.STATE_ACTIVE, 0, 3, 5),
                new KeyInfo(UUID.fromString("99999999-8888-7777-6666-555544443333"), 1, 256, fp), pub,
                new PhotoCardInfo(true, false, 1187, new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, 1187, 32767, 3072), null, img);
    }

    private static void photoSection(JPanel p, Data d) {
        PhotoCardInfo pi = d.photo();
        if (pi == null) {
            row(p, "Ảnh", d.photoNote() == null ? "—" : d.photoNote(), false);
            return;
        }
        row(p, "Bộ nhớ", "ảnh tối đa " + pi.maxPhoto() + " byte  •  đã cấp " + pi.capacity() + " byte  •  trống "
                + (pi.freeMemory() >= 0x7FFF ? "≥ 32767" : String.valueOf(pi.freeMemory())) + " byte", false);
        if (!pi.hasPhoto()) {
            row(p, "Ảnh", pi.incomplete() ? "Đang ghi dở — chưa dùng được (ghi lại ảnh)" : "Thẻ chưa có ảnh", false);
            return;
        }
        row(p, "Ảnh", "JPEG 64×64 xám • " + PhotoPicker.kb(pi.length()) + " (" + pi.length() + " byte)", false);
        row(p, "Mã nhận dạng ảnh", PublicKeys.format(Arrays.copyOf(pi.tag(), 4)) + " …   (8 byte đầu SHA-256, đã che)", true);
        if (d.photoImage() == null) return;

        PortraitView view = new PortraitView(128).setPixelated(true);
        JButton toggle = Buttons.secondary("Hiện ảnh", "eye");
        final boolean[] shown = {false};
        toggle.addActionListener(e -> {
            shown[0] = !shown[0];
            view.setImage(shown[0] ? d.photoImage() : null);
            toggle.setText(shown[0] ? "Ẩn ảnh" : "Hiện ảnh");
        });
        JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        line.setOpaque(false);
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        line.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
        line.add(view);
        JPanel side = new JPanel(new BorderLayout(0, 6));
        side.setOpaque(false);
        side.add(Theme.label("Ảnh là dữ liệu cá nhân nên mặc định ẩn.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY), BorderLayout.NORTH);
        JPanel btn = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        btn.setOpaque(false);
        btn.add(toggle);
        side.add(btn, BorderLayout.CENTER);
        line.add(side);
        p.add(line);
    }

    private static void section(JPanel p, String title) {
        p.add(Box.createVerticalStrut(14));
        JComponent s = Panels.section(title);
        s.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(s);
    }

    private static void row(JPanel p, String label, String value, boolean mono) {
        p.add(CardUi.fieldLabel(label));
        p.add(mono ? CardUi.mono(value, 460) : CardUi.fieldValue(value, 460));
    }
}
