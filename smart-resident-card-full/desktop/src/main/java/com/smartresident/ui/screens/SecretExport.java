package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.Toaster;

import javax.swing.*;
import java.awt.*;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;

/**
 * Xuất bí mật MỘT lần ra file văn bản do nhân viên chọn (chữ rõ!). Chỉ dùng cho PUK và thông tin tài khoản cư dân (mật khẩu tạm):
 * PIN mặc định là hằng số công khai nên KHÔNG được ghi như một bí mật. Ghi xong xóa mọi mảng tạm. Người gọi tự ghi audit sự kiện xuất.
 */
final class SecretExport {
    private SecretExport() {}

    /**
     * @param labels nhãn từng dòng ("PUK", "Tài khoản", "Mật khẩu tạm"); {@code values[i]} có thể null (bỏ qua dòng)
     * @param notes  các dòng ghi chú cuối file
     * @return true nếu đã ghi file
     */
    static boolean export(Component parent, String dialogTitle, String suggestedName, String header, String[] labels, char[][] values,
                          String... notes) {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle(dialogTitle);
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Tệp văn bản (*.txt)", "txt"));
        fc.setSelectedFile(new File(suggestedName));
        if (fc.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) return false;
        File f = fc.getSelectedFile();
        if (!f.getName().toLowerCase().endsWith(".txt")) f = new File(f.getParentFile(), f.getName() + ".txt");
        if (f.exists() && !Dialogs.confirm(parent, "Ghi đè file", "File \"" + f.getName() + "\" đã tồn tại. Ghi đè?", true, "Ghi đè", "Hủy")) return false;
        String nl = System.lineSeparator();
        try (BufferedWriter w = Files.newBufferedWriter(f.toPath(), StandardCharsets.UTF_8)) {
            w.write('\uFEFF');   // BOM để Notepad đời cũ đọc đúng tiếng Việt
            w.write(header + nl);
            w.write("=".repeat(Math.max(10, header.length())) + nl);
            w.write("Thời điểm : " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")) + nl + nl);
            for (int i = 0; i < labels.length; i++) {
                if (values[i] == null) continue;
                w.write(String.format("%-13s: ", labels[i]));
                w.write(values[i]);
                w.write(nl);
            }
            w.write(nl);
            for (String n : notes) w.write(n + nl);
        } catch (IOException | RuntimeException e) {
            Dialogs.error(parent, new AppException(ErrorCode.INTERNAL_ERROR, "Không ghi được file: " + e.getMessage()));
            return false;
        } finally {
            for (char[] v : values) if (v != null) Arrays.fill(v, '\0');
        }
        Toaster.success(parent, "Đã xuất file " + f.getName());
        return true;
    }
}
