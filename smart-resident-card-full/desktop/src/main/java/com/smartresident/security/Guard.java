package com.smartresident.security;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

/** Kiểm tra authentication + authorization tại service layer (NFR-04). Gọi ở ĐẦU mọi phương thức service. */
public final class Guard {
    private Guard() {}

    /** @return phiên hiện tại; ném AUTH_REQUIRED nếu chưa đăng nhập. */
    public static Session session() {
        Session s = Session.current();
        if (s == null) throw new AppException(ErrorCode.AUTH_REQUIRED);
        return s;
    }

    /** Phiên đang dùng mật khẩu tạm thì không được làm gì khác ngoài đổi mật khẩu (AuthService.changePassword). */
    private static Session usable() {
        Session s = session();
        if (s.mustChangePassword()) throw new AppException(ErrorCode.PASSWORD_CHANGE_REQUIRED);
        return s;
    }

    /** Ném PERMISSION_DENIED nếu phiên hiện tại không có quyền (PASSWORD_CHANGE_REQUIRED nếu còn mật khẩu tạm). */
    public static Session require(Permission p) {
        Session s = usable();
        if (!s.has(p)) throw new AppException(ErrorCode.PERMISSION_DENIED, "Bạn không có quyền thực hiện thao tác này (" + p.code() + ").");
        return s;
    }

    /** Có ít nhất một trong các quyền. */
    public static Session requireAny(Permission... ps) {
        Session s = usable();
        for (Permission p : ps) if (s.has(p)) return s;
        throw new AppException(ErrorCode.PERMISSION_DENIED, "Bạn không có quyền thực hiện thao tác này.");
    }

    public static boolean can(Permission p) {
        Session s = Session.current();
        return s != null && !s.mustChangePassword() && s.has(p);
    }
}
