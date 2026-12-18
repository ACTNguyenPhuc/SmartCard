package com.smartresident.ui.screens;

import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardResidentData;
import com.smartresident.card.CardService;
import com.smartresident.card.InfoCardStatus;
import com.smartresident.card.KeyInfo;
import com.smartresident.card.PhotoCardInfo;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.carddata.CardResidentDataService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.PhotoPicker;
import com.smartresident.ui.components.PortraitView;
import com.smartresident.ui.components.Toaster;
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
 * hay khóa riêng). Ảnh và thông tin cư dân trên thẻ được MÃ HÓA AES: hộp thoại chỉ hiện bản mã; muốn xem nội dung phải bấm
 * "Giải mã bằng PIN" và nhập PIN chủ thẻ (thẻ tự giải mã trong chip).
 */
final class CardDataDialog {
    private CardDataDialog() {}

    /** Dữ liệu đọc từ chip (đọc trong luồng nền). */
    record Data(CardInfo info, KeyInfo key, byte[] pub, PhotoCardInfo photo, String photoNote, InfoCardStatus infoStatus,
                byte[] infoCipher) {}

    /** Kết quả giải mã bằng PIN. */
    record Decrypted(CardResidentData resident, String residentNote, BufferedImage photo, String photoNote) {}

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
        InfoCardStatus infoSt = null;
        byte[] cipher = null;
        if (!info.isBlank()) {
            try {
                photo = svc.getPhotoInfo();   // chỉ siêu dữ liệu: ảnh được mã hóa, cần PIN mới đọc được nội dung
            } catch (AppException e) {
                note = "Applet trên thẻ không hỗ trợ ảnh hoặc đọc ảnh lỗi: " + e.userMessage();
            }
            try {
                infoSt = svc.getInfoStatus();
                if (infoSt.present()) cipher = svc.readInfoRaw();
            } catch (AppException ignored) { /* applet cũ không có thông tin cư dân */ }
        }
        return new Data(info, key, pub, photo, note, infoSt, cipher);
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
            row(p, "Khóa riêng", "Nằm trong chip, mã hóa bằng Master Key (chỉ mở được sau khi nhập PIN), không thể đọc ra", false);

            section(p, "Khóa số");
            if (d.key() == null) {
                row(p, "Khóa", "Thẻ chưa có khóa", false);
            } else {
                row(p, "key_id", maskUuid(d.key().keyId()), true);
                row(p, "Thuật toán", "RSA-2048 / RSASSA-PSS SHA-256 • " + d.key().keySizeBits() + " bit", false);
                row(p, "Public key", maskHex(d.pub(), 3, 2) + "   (259 byte: n‖e)", true);
                row(p, "Fingerprint", maskHex(d.key().fingerprint(), 4, 4) + "   (SHA-256)", true);
            }

            section(p, "Ảnh chân dung (mã hóa AES)");
            photoSection(p, d);

            section(p, "Thông tin cư dân (mã hóa AES)");
            infoSection(p, d);

            section(p, "Giải mã bằng PIN");
            decryptSection(p, d);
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
        byte[] pub = new byte[259];
        for (int i = 0; i < 259; i++) pub[i] = (byte) (i * 37);
        byte[] cipher = new byte[176];
        for (int i = 0; i < cipher.length; i++) cipher[i] = (byte) (i * 53 + 7);
        byte[] fp = new byte[32];
        for (int i = 0; i < 32; i++) fp[i] = (byte) (i * 11 + 5);
        return new Data(new CardInfo(UUID.fromString("0a0b0c0d-1111-2222-3333-444455556666"), 1, 0, Apdu.STATE_ACTIVE, 0, 3, 5),
                new KeyInfo(UUID.fromString("99999999-8888-7777-6666-555544443333"), 2, 2048, fp), pub,
                new PhotoCardInfo(true, false, 1187, new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, 1187, 32767, 3072), null,
                new InfoCardStatus(true, 150, 480), cipher);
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
        row(p, "Ảnh", "JPEG 64×64 xám, AES-128-CBC • " + PhotoPicker.kb(pi.length()) + " (" + pi.length() + " byte gồm IV)", false);
        row(p, "Mã nhận dạng ảnh", PublicKeys.format(Arrays.copyOf(pi.tag(), 4)) + " …   (8 byte đầu SHA-256, đã che)", true);
    }

    private static void infoSection(JPanel p, Data d) {
        InfoCardStatus is = d.infoStatus();
        if (is == null) {
            row(p, "Thông tin", "Applet trên thẻ không hỗ trợ lưu thông tin cư dân", false);
            return;
        }
        if (!is.present()) {
            row(p, "Thông tin", "Thẻ chưa có thông tin cư dân (ghi ở chi tiết cư dân: \"Ghi thông tin lên thẻ\")", false);
            return;
        }
        row(p, "Dung lượng", is.length() + " byte bản rõ (tối đa " + is.capacity() + ")  •  AES-128-CBC", false);
        row(p, "Bản mã trên thẻ", d.infoCipher() == null ? "—" : maskHex(d.infoCipher(), 12, 4) + "   (" + d.infoCipher().length + " byte: IV‖bản mã)", true);
        row(p, "Khóa", "Khóa dữ liệu ngẫu nhiên, được bọc bằng khóa dẫn xuất từ PIN — không PIN thì không đọc được", false);
    }

    /** Nút giải mã: nhập PIN → chip giải mã → hiện thông tin cư dân và ảnh (chỉ trong bộ nhớ hộp thoại, đóng là mất). */
    private static void decryptSection(JPanel p, Data d) {
        boolean has = (d.infoStatus() != null && d.infoStatus().present()) || (d.photo() != null && d.photo().hasPhoto() && !d.photo().incomplete());
        if (!has) {
            row(p, "Giải mã", "Thẻ chưa có dữ liệu mã hóa để giải mã.", false);
            return;
        }
        JPanel out = CardUi.column();
        out.setAlignmentX(Component.LEFT_ALIGNMENT);
        JButton btn = Buttons.secondary("Giải mã bằng PIN", "lock");
        JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        line.setOpaque(false);
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        line.add(btn);
        p.add(Theme.label("Nhập PIN chủ thẻ; thẻ tự giải mã và trả dữ liệu. PIN không được lưu.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY));
        p.add(Box.createVerticalStrut(6));
        p.add(line);
        p.add(out);
        btn.addActionListener(e -> decrypt(btn, out, d, d.info().pinTriesLeft()));
    }

    private static void decrypt(JButton btn, JPanel out, Data d, int triesLeft) {
        char[] pin = Dialogs.pin(btn, "Nhập PIN chủ thẻ", "Giải mã dữ liệu trên thẻ: PIN mở khóa dữ liệu và khóa riêng RSA, rồi thẻ ký challenge để chứng minh thẻ thật", triesLeft < 3 ? triesLeft : -1);
        if (pin == null) return;
        btn.setEnabled(false);
        Async.run(() -> {
            try {
                CardService svc = CardManager.get().service();
                CardAuthFlow.verifyPinThenCardAuth(svc, pin);
                CardResidentData res = null;
                String rn = null;
                if (d.infoStatus() != null && d.infoStatus().present()) {
                    try {
                        res = new CardResidentDataService().readFromCard(null);
                    } catch (AppException ex) {
                        if (ex.code() == ErrorCode.PIN_INVALID) throw ex;
                        rn = ex.userMessage();
                    }
                }
                BufferedImage img = null;
                String pn = null;
                if (d.photo() != null && d.photo().hasPhoto() && !d.photo().incomplete()) {
                    try {
                        img = PhotoCodec.decode(svc.readPhoto());
                    } catch (AppException ex) {
                        pn = ex.userMessage();
                    }
                }
                return new Decrypted(res, rn, img, pn);
            } finally {
                Arrays.fill(pin, '\0');
            }
        }, r -> {
            btn.setEnabled(true);
            showDecrypted(btn, out, r);
        }, (AppException ex) -> {
            btn.setEnabled(true);
            if (ex.code() == ErrorCode.PIN_INVALID) {
                Toaster.error(btn, ex.getMessage());
                decrypt(btn, out, d, ex.retriesLeft());
            } else {
                { if (ex.code() == ErrorCode.PIN_CHANGE_REQUIRED) Dialogs.error(btn, "Cư dân chưa đổi PIN mặc định", CardUi.friendly(ex)); else Dialogs.error(btn, ex); }
            }
        });
    }

    private static void showDecrypted(JButton btn, JPanel out, Decrypted r) {
        out.removeAll();
        out.add(Box.createVerticalStrut(10));
        out.add(Theme.label("✓ Đã giải mã (PIN đúng)", Theme.FONT_BODY, Theme.SUCCESS));
        if (r.resident() != null) {
            for (String[] kv : r.resident().rows()) {
                out.add(CardUi.fieldLabel(kv[0]));
                out.add(CardUi.fieldValue(kv[1], 460));
            }
        } else if (r.residentNote() != null) {
            out.add(CardUi.fieldLabel("Thông tin cư dân"));
            out.add(CardUi.fieldValue(r.residentNote(), 460));
        }
        if (r.photo() != null) {
            out.add(CardUi.fieldLabel("Ảnh chân dung"));
            PortraitView view = new PortraitView(128).setPixelated(true);
            view.setImage(r.photo());
            JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 4));
            line.setOpaque(false);
            line.setAlignmentX(Component.LEFT_ALIGNMENT);
            line.add(view);
            out.add(line);
        } else if (r.photoNote() != null) {
            out.add(CardUi.fieldLabel("Ảnh chân dung"));
            out.add(CardUi.fieldValue(r.photoNote(), 460));
        }
        out.revalidate();
        out.repaint();
        Container c = btn.getParent();
        while (c != null && !(c instanceof JScrollPane)) c = c.getParent();
        if (c != null) { c.revalidate(); c.repaint(); }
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
