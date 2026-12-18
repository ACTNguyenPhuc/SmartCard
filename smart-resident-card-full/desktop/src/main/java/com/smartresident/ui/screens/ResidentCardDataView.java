package com.smartresident.ui.screens;

import com.smartresident.cards.model.ResidentCardInfo;
import com.smartresident.error.AppException;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.PortraitView;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;

/** Hộp thoại chỉ đọc: dữ liệu cư dân + ảnh vừa được thẻ giải mã (sau khi nhập đúng PIN). Dữ liệu chỉ nằm trên màn hình. */
final class ResidentCardDataView {
    private ResidentCardDataView() {}

    static void show(Component parent, ResidentCardInfo info) {
        build(parent, info).showDialog();
    }

    static FormDialog build(Component parent, ResidentCardInfo info) {
        FormDialog d = new FormDialog(parent, "Dữ liệu trên thẻ của tôi", "Giải mã AES-256-GCM trong chip • chỉ hiển thị, không lưu");
        d.setOkText("Đóng").setShowCancel(false).setBodyWidth(560);
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        Banner b = new Banner(Theme.Tone.SUCCESS, "PIN đúng — thẻ đã giải mã dữ liệu. Không chia sẻ màn hình này cho người khác.", 500);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);
        if (info.data() != null) {
            for (String[] kv : info.data().rows()) {
                p.add(CardUi.fieldLabel(kv[0]));
                p.add(CardUi.fieldValue(kv[1], 500));
            }
        } else {
            p.add(CardUi.fieldLabel("Thông tin cư dân"));
            p.add(CardUi.fieldValue("Thẻ chưa có thông tin cư dân.", 500));
        }
        p.add(CardUi.fieldLabel("Ảnh chân dung"));
        if (info.hasPhoto()) {
            BufferedImage img = null;
            String note = null;
            try {
                img = PhotoCodec.decode(info.photoJpeg());
            } catch (RuntimeException e) {
                note = "Không giải mã được ảnh trên thẻ.";
            }
            if (img != null) {
                PortraitView view = new PortraitView(128).setPixelated(true);
                view.setImage(img);
                JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 4));
                line.setOpaque(false);
                line.setAlignmentX(Component.LEFT_ALIGNMENT);
                line.add(view);
                p.add(line);
            } else {
                p.add(CardUi.fieldValue(note, 500));
            }
        } else {
            p.add(CardUi.fieldValue("Thẻ chưa có ảnh chân dung.", 500));
        }
        JScrollPane sp = new JScrollPane(p, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.setPreferredSize(new Dimension(540, 420));
        d.setBody(sp);
        return d;
    }
}
