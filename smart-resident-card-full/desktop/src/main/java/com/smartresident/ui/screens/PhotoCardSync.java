package com.smartresident.ui.screens;

import com.smartresident.card.PhotoCardInfo;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.photo.CardPhotoService;
import com.smartresident.photo.ResidentPhoto;
import com.smartresident.photo.ResidentPhotoService;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.PhotoPicker;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.util.Async;

import java.awt.*;
import java.util.Arrays;
import java.util.UUID;

/**
 * Luồng UI "ghi ảnh cư dân lên thẻ": kiểm tra thẻ trong đầu đọc (đúng cư dân, còn hiệu lực, đủ bộ nhớ) -> xác nhận ->
 * nhập PIN chủ thẻ -> ghi nhiều APDU -> báo kết quả. Mọi lệnh thẻ/DB chạy ngoài EDT.
 */
final class PhotoCardSync {
    private PhotoCardSync() {}

    private static final String HINT = "Ảnh đã lưu vào CSDL. Đặt thẻ của cư dân vào đầu đọc rồi bấm \"Ghi ảnh lên thẻ\" ở chi tiết cư dân để ghi lên thẻ.";

    /** Sau khi lưu ảnh: nếu thẻ của cư dân đang ở đầu đọc thì mời ghi ngay, ngược lại chỉ nhắc (không coi là lỗi). */
    static void offerAfterSave(Component parent, UUID residentId, String residentName, Runnable onDone) {
        CardPhotoService svc = new CardPhotoService();
        Async.run(() -> svc.checkCard(residentId), chk -> confirmAndWrite(parent, svc, residentId, residentName, chk, onDone),
                e -> {
                    Toaster.info(parent, HINT);
                    if (onDone != null) onDone.run();
                });
    }

    /** Nút "Ghi ảnh lên thẻ": lỗi (không có thẻ, sai thẻ...) hiện rõ cho người dùng. */
    static void run(Component parent, UUID residentId, String residentName, Runnable onDone) {
        CardPhotoService svc = new CardPhotoService();
        Async.run(() -> svc.checkCard(residentId), chk -> confirmAndWrite(parent, svc, residentId, residentName, chk, onDone),
                e -> Dialogs.error(parent, e));
    }

    private static void confirmAndWrite(Component parent, CardPhotoService svc, UUID residentId, String residentName,
                                        CardPhotoService.CardCheck chk, Runnable onDone) {
        // cần kích thước ảnh để báo trước nếu thẻ không đủ chỗ
        Async.run(() -> {
            ResidentPhoto.Meta m = new ResidentPhotoService().meta(residentId);
            if (m == null) throw new AppException(ErrorCode.NOT_FOUND, "Cư dân chưa có ảnh trong hệ thống.");
            return m;
        }, meta -> {
            PhotoCardInfo pi = chk.photo();
            if (!pi.canStore(meta.cardBytes())) {
                Dialogs.error(parent, "Thẻ không đủ bộ nhớ", "Ảnh cần " + meta.cardBytes() + " byte (+" + com.smartresident.card.Apdu.PHOTO_RESERVE
                        + " dự phòng) nhưng thẻ " + chk.cardNumber() + " chỉ còn trống " + pi.freeMemory() + " byte (thiếu "
                        + pi.shortfall(meta.cardBytes()) + " byte). Hãy xóa dữ liệu khác hoặc dùng ảnh đơn giản hơn.");
                return;
            }
            boolean replace = pi.hasPhoto();
            String msg = "Thẻ " + chk.cardNumber() + " của " + residentName + " đang ở đầu đọc.\n"
                    + "Ghi ảnh 64×64 xám (" + PhotoPicker.kb(meta.cardBytes()) + ", chia " + ((meta.cardBytes() + com.smartresident.card.Apdu.PHOTO_CHUNK - 1)
                    / com.smartresident.card.Apdu.PHOTO_CHUNK) + " lệnh APDU) lên thẻ?"
                    + (replace ? " Ảnh hiện có trên thẻ sẽ được thay thế." : "")
                    + "\nBộ nhớ trống trên thẻ: " + (pi.freeMemory() >= 0x7FFF ? "≥ 32767" : String.valueOf(pi.freeMemory())) + " byte. Cần PIN của chủ thẻ.";
            if (!Dialogs.confirm(parent, "Ghi ảnh lên thẻ", msg, false, "Nhập PIN & ghi", "Để sau")) {
                if (onDone != null) onDone.run();
                return;
            }
            askPinAndWrite(parent, svc, residentId, chk.cardNumber(), chk.pinTriesLeft(), onDone);
        }, e -> Dialogs.error(parent, e));
    }

    private static void askPinAndWrite(Component parent, CardPhotoService svc, UUID residentId, String cardNumber, int triesLeft,
                                       Runnable onDone) {
        char[] pin = Dialogs.pin(parent, "Nhập PIN chủ thẻ", "Ghi ảnh lên thẻ " + cardNumber, triesLeft < 3 ? triesLeft : -1);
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
                    ? "Đã ghi ảnh lên thẻ " + r.cardNumber() + " (" + r.photoBytes() + " byte, " + r.chunks() + " lệnh APDU)"
                    : "Thẻ " + r.cardNumber() + " đã có đúng ảnh này — không cần ghi lại");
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
