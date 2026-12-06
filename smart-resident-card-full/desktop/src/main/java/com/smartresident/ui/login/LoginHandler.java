package com.smartresident.ui.login;

import com.smartresident.security.Session;

/** Cầu nối đăng nhập: App nối tới AuthService (qua Backend). Ném AppException khi thất bại. Chạy ngoài EDT. */
@FunctionalInterface
public interface LoginHandler {
    Session login(String username, char[] password);
}
