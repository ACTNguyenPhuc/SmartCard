package com.smartresident.photo;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Ảnh chân dung cư dân trong PostgreSQL (bảng resident_photo, khóa theo resident_id). Xem ảnh: RESIDENT_VIEW;
 * thêm/thay/xóa: RESIDENT_UPDATE. Mọi thay đổi ghi audit (RESIDENT_PHOTO_SET / RESIDENT_PHOTO_REMOVE) trong cùng transaction,
 * chỉ lưu kích thước + mã băm, không lưu dữ liệu ảnh vào audit. Ghi ảnh lên thẻ: xem {@link CardPhotoService}.
 */
public class ResidentPhotoService {

    private final PhotoRepository repo = new PhotoRepository();

    /** Ảnh đầy đủ + bản thẻ; null nếu cư dân chưa có ảnh. */
    public ResidentPhoto get(UUID residentId) {
        Guard.require(Permission.RESIDENT_VIEW);
        return Db.tx(c -> repo.find(c, residentId));
    }

    /** Thông tin ảnh (không kèm dữ liệu); null nếu chưa có ảnh. */
    public ResidentPhoto.Meta meta(UUID residentId) {
        Guard.require(Permission.RESIDENT_VIEW);
        return Db.tx(c -> repo.findMeta(c, residentId));
    }

    /** Xử lý tệp ảnh (không lưu): dùng cho xem trước. Không cần quyền ghi. */
    public PhotoCodec.Processed preview(byte[] file) {
        Guard.require(Permission.RESIDENT_VIEW);
        return PhotoCodec.process(file);
    }

    /**
     * Thêm/thay ảnh từ tệp (JPEG/PNG/GIF/BMP ≤ 5 MB): lưu ảnh đầy đủ + bản 64×64 xám JPEG cho thẻ. Dấu "đã ghi lên thẻ" bị xóa.
     * @return thông tin ảnh vừa lưu
     */
    public ResidentPhoto.Meta save(UUID residentId, byte[] file) {
        return save(residentId, PhotoCodec.process(file));
    }

    /** Như {@link #save(UUID, byte[])} với ảnh đã xử lý (xem trước). */
    public ResidentPhoto.Meta save(UUID residentId, PhotoCodec.Processed p) {
        Guard.require(Permission.RESIDENT_UPDATE);
        if (residentId == null || p == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu cư dân hoặc ảnh.");
        UUID actor = Session.current() == null ? null : Session.current().userId();
        return Db.tx(c -> {
            String[] label = repo.residentLabel(c, residentId);
            if (label == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
            boolean replaced = repo.findMeta(c, residentId) != null;
            repo.upsert(c, residentId, p, actor);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("replaced", replaced);
            d.put("bytes", p.fullData().length);
            d.put("size", p.width() + "x" + p.height());
            d.put("cardBytes", p.cardData().length);
            d.put("sha256", p.fullSha256().substring(0, 16));
            Audit.logCritical(c, "RESIDENT_PHOTO_SET", "RESIDENT", label[0], Audit.SUCCESS, d);
            return repo.findMeta(c, residentId);
        });
    }

    /** Xóa ảnh trong DB (ảnh đã ghi trên thẻ không bị xóa; dùng {@link CardPhotoService#clearCardPhoto}). */
    public boolean remove(UUID residentId) {
        Guard.require(Permission.RESIDENT_UPDATE);
        return Db.tx(c -> {
            String[] label = repo.residentLabel(c, residentId);
            if (label == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
            boolean had = repo.delete(c, residentId);
            if (had) Audit.logCritical(c, "RESIDENT_PHOTO_REMOVE", "RESIDENT", label[0], Audit.SUCCESS, Map.of());
            return had;
        });
    }
}
