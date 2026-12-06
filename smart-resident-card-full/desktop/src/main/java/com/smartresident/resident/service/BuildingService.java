package com.smartresident.resident.service;

import com.smartresident.db.Db;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.repo.BuildingRepository;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.util.List;

/** Danh mục tòa nhà (đọc; quyền APARTMENT_VIEW). Không có xóa vật lý. */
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
}
