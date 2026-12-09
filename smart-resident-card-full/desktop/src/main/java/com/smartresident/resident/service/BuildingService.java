package com.smartresident.resident.service;

import com.smartresident.db.Db;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.repo.BuildingRepository;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import com.smartresident.audit.Audit;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Danh mục tòa nhà (đọc: APARTMENT_VIEW; thêm: APARTMENT_MANAGE). Không có xóa vật lý. */
public class BuildingService {

    private final BuildingRepository buildings = new BuildingRepository();

    /** Mọi tòa nhà theo mã (cho combobox lọc "Tòa"). */
    public List<Building> listBuildings() {
        Guard.require(Permission.APARTMENT_VIEW);
        return Db.tx(c -> buildings.list(c, false));
    }

    /** Chỉ các tòa ACTIVE (cho form tạo/sửa căn hộ). */
    public List<Building> listActiveBuildings() {
        Guard.require(Permission.APARTMENT_VIEW);
        return Db.tx(c -> buildings.list(c, true));
    }

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,19}");

    /** Thêm tòa nhà mới (ACTIVE). Mã trùng (không phân biệt hoa thường) -> CONFLICT. */
    public Building create(String code, String name, String address) {
        Guard.require(Permission.APARTMENT_MANAGE);
        String c = code == null ? "" : code.trim().toUpperCase();
        String n = name == null ? "" : name.trim();
        String a = address == null || address.isBlank() ? null : address.trim();
        if (!CODE.matcher(c).matches()) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã tòa chỉ gồm chữ, số, '-', '.', '_' (tối đa 20 ký tự).");
        }
        if (n.isEmpty() || n.length() > 150) throw new AppException(ErrorCode.VALIDATION_ERROR, "Tên tòa bắt buộc, tối đa 150 ký tự.");
        if (a != null && a.length() > 255) throw new AppException(ErrorCode.VALIDATION_ERROR, "Địa chỉ tối đa 255 ký tự.");
        return Db.tx(conn -> {
            if (buildings.codeExists(conn, c)) {
                throw new AppException(ErrorCode.CONFLICT, "Mã tòa " + c + " đã tồn tại. Vui lòng nhập mã khác.");
            }
            java.util.UUID id = buildings.insert(conn, c, n, a);
            Audit.logCritical(conn, "BUILDING_CREATE", "BUILDING", c, Audit.SUCCESS, Map.of("name", n));
            return buildings.find(conn, id);
        });
    }
}
