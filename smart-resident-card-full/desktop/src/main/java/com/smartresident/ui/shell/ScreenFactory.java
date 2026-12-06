package com.smartresident.ui.shell;

import com.smartresident.error.AppException;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;

/** Tạo màn hình theo NavItem bằng reflection; thiếu lớp -> PlaceholderScreen, lỗi khởi tạo -> Placeholder báo lỗi (không lộ stack). */
public final class ScreenFactory {
    private ScreenFactory() {}

    public static ScreenPanel create(NavItem item) {
        try {
            Class<?> c = Class.forName(item.fullClassName());
            Constructor<?> ctor = c.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object o = ctor.newInstance();
            if (o instanceof ScreenPanel) return (ScreenPanel) o;
            return new PlaceholderScreen(item.label(), "Lớp " + item.screenClassName() + " không phải ScreenPanel.");
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            return new PlaceholderScreen(item.label(), "Chức năng: " + item.label());
        } catch (InvocationTargetException e) {
            return failed(item, e.getCause() == null ? e : e.getCause());
        } catch (Throwable t) {
            return failed(item, t);
        }
    }

    private static ScreenPanel failed(NavItem item, Throwable t) {
        AppException ex = new AppException(com.smartresident.error.ErrorCode.INTERNAL_ERROR);
        System.err.println("[UI][" + ex.correlationId() + "] Không khởi tạo được " + item.screenClassName() + ": " + t);
        t.printStackTrace();
        return new PlaceholderScreen(item.label(), "Không mở được màn hình này. Mã tham chiếu: " + ex.correlationId());
    }
}
