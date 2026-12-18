package com.smartresident.ui.screens;

import com.smartresident.carddata.CardResidentDataService;
import com.smartresident.error.ErrorCode;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.util.Async;

import java.awt.*;
import java.util.Arrays;
import java.util.UUID;

/**
 * Luồng UI "ghi thông tin cư dân lên thẻ" (cũng là cách "thay đổi thông tin cá nhân" trên thẻ): kiểm tra thẻ trong đầu đọc
 * (đúng cư dân, còn hiệu lực) -> xác nhận -> nhập PIN chủ thẻ -> thẻ mã hóa AES và lưu -> báo kết quả. Mọi lệnh thẻ/DB chạy ngoài EDT.
 */
final class InfoCardSync {
    private InfoCardSync() {}

    private static final String HINT = "Thông tin đã lưu vào CSDL. Nếu cư dân có thẻ, đặt thẻ vào đầu đọc rồi bấm \"Ghi thông tin lên thẻ\" "
            + "ở chi tiết cư dân để cập nhật thông tin (mã hóa AES) trên thẻ.";

    /** Sau khi sửa hồ sơ: nếu thẻ của cư dân đang ở đầu đọc thì mời cập nhật ngay, ngược lại chỉ nhắc. */
    static void offerAfterSave(Component parent, UUID residentId, String residentName, Runnable onDone) {
        CardResidentDataService svc = new CardResidentDataService();
        Async.run(() -> svc.checkCard(residentId), chk -> confirmAndWrite(parent, svc, residentId, residentName, chk, onDone),
                e -> {
                    Toaster.info(parent, HINT);
                    if (onDone != null) onDone.run();
                });
    }

    /** Nút "Ghi thông tin lên thẻ": lỗi (không có thẻ, sai thẻ...) hiện rõ cho người dùng. */
    static void run(Component parent, UUID residentId, String residentName, Runnable onDone) {
        CardResidentDataService svc = new CardResidentDataService();
        Async.run(() -> svc.checkCard(residentId), chk -> confirmAndWrite(parent, svc, residentId, residentName, chk, onDone),
                e -> {
                    Dialogs.error(parent, e);
                    if (onDone != null) onDone.run();
                });
    }

    private static void confirmAndWrite(Component parent, CardResidentDataService svc, UUID residentId, String residentName,
                                        CardResidentDataService.CardCheck chk, Runnable onDone) {
        String msg = "Thẻ " + chk.cardNumber() + " của " + residentName + " đang ở đầu đọc.\n"
                + "Ghi thông tin cư dân (họ tên, ngày sinh, số giấy tờ, điện thoại, email, căn hộ…) lên thẻ?\n"
                + "Thẻ sẽ MÃ HÓA bằng AES-128; khóa dữ liệu chỉ mở được bằng PIN của chủ thẻ."
                + (chk.info().present() ? "\nThông tin hiện có trên thẻ sẽ được thay thế." : "");
        if (!Dialogs.confirm(parent, "Ghi thông tin lên thẻ", msg, false, "Nhập PIN & ghi", "Để sau")) {
            if (onDone != null) onDone.run();
            return;
        }
        askPinAndWrite(parent, svc, residentId, chk.cardNumber(), chk.pinTriesLeft(), onDone);
    }

    private static void askPinAndWrite(Component parent, CardResidentDataService svc, UUID residentId, String cardNumber,
                                       int triesLeft, Runnable onDone) {
        char[] pin = Dialogs.pin(parent, "Nhập PIN chủ thẻ", "Ghi thông tin lên thẻ " + cardNumber, triesLeft < 3 ? triesLeft : -1);
        if (pin == null) {
            if (onDone != null) onDone.run();
            return;
        }
        Async.run(() -> {
            try {
                return svc.syncToCard(residentId, pin);
            } finally {
                Arrays.fill(pin, '\0');
            }
        }, r -> {
            Toaster.success(parent, r.written()
                    ? "Đã ghi thông tin lên thẻ " + r.cardNumber() + " (" + r.bytes() + " byte → bản mã " + r.cipherBytes() + " byte, AES-128-CBC)"
                    : "Thẻ " + r.cardNumber() + " đã có đúng thông tin này — không cần ghi lại");
            if (onDone != null) onDone.run();
        }, e -> {
            if (e.code() == ErrorCode.PIN_INVALID) {
                Toaster.error(parent, e.getMessage());
                askPinAndWrite(parent, svc, residentId, cardNumber, e.retriesLeft(), onDone);
                return;
            }
            Dialogs.error(parent, e);
            if (onDone != null) onDone.run();
        });
    }

}
