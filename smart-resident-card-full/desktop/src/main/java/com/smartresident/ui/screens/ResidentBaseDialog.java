package com.smartresident.ui.screens;

import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/**
 * Nền chung cho dialog form của màn Cư dân / Căn hộ. Khắc phục hai điểm của FormDialog nền tảng:
 * (1) chiều cao dialog bị cố định lúc dựng nên banner / lỗi cạnh trường hiện sau đó bị cắt -> tính lại kích thước sau khi đổi nội dung;
 * (2) banner dùng HTML width:Npx (Swing quy đổi px lớn hơn ~1.3 lần) nên câu dài bị cắt mép phải -> tự ngắt dòng trước khi đưa vào banner.
 */
abstract class ResidentBaseDialog extends FormDialog {
    private final int bodyWidth;

    ResidentBaseDialog(Component parent, String title, String subtitle, int bodyWidth) {
        super(parent, title, subtitle);
        this.bodyWidth = bodyWidth;
        setBodyWidth(bodyWidth);
    }

    /** Tính lại kích thước ngay (dialog đã được pack). */
    protected final void repackNow() {
        ResidentUiKit.repack(this, bodyWidth);
    }

    /** Tính lại kích thước sau khi sự kiện hiện tại xử lý xong (dùng trong validate/hook). */
    protected final void repackLater() {
        SwingUtilities.invokeLater(this::repackNow);
    }

    @Override public void showMessage(Theme.Tone tone, String text) {
        FontMetrics fm = getFontMetrics(Theme.FONT_BODY);
        super.showMessage(tone, ResidentUiKit.softWrap(text, fm, bodyWidth - 40 - 24 - 40));
        repackNow();
    }

    @Override public void clearMessage() {
        super.clearMessage();
        repackNow();
    }
}
