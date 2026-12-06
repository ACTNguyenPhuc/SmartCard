package com.smartresident.ui.shell;

import com.smartresident.card.CardState;
import com.smartresident.card.CardStateListener;

import java.lang.reflect.Method;

/**
 * Lớp mỏng tới com.smartresident.card.CardManager (agent "card") bằng reflection để UI biên dịch được khi chưa có lớp đó.
 * Dùng: {@code CardManager.get().state() / selectedReader() / addListener(CardStateListener)}.
 */
public final class ReaderStatusProvider {
    private ReaderStatusProvider() {}

    private static Object manager;
    private static boolean resolved;

    private static synchronized Object manager() {
        if (!resolved) {
            resolved = true;
            try {
                Class<?> c = Class.forName("com.smartresident.card.CardManager");
                manager = c.getMethod("get").invoke(null);
            } catch (Throwable t) {
                manager = null;
            }
        }
        return manager;
    }

    public static boolean available() { return manager() != null; }

    public static CardState state() {
        Object m = manager();
        if (m == null) return CardState.NO_READER;
        try {
            Object s = m.getClass().getMethod("state").invoke(m);
            return s instanceof CardState ? (CardState) s : CardState.NO_READER;
        } catch (Throwable t) {
            return CardState.ERROR;
        }
    }

    /** Tên reader đã chọn hoặc null. */
    public static String selectedReader() {
        Object m = manager();
        if (m == null) return null;
        try {
            return (String) m.getClass().getMethod("selectedReader").invoke(m);
        } catch (Throwable t) {
            return null;
        }
    }

    /** @return true nếu đăng ký được. Listener có thể được gọi từ thread nền. */
    public static boolean addListener(CardStateListener l) {
        Object m = manager();
        if (m == null) return false;
        try {
            Method am = m.getClass().getMethod("addListener", CardStateListener.class);
            am.invoke(m, l);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void removeListener(CardStateListener l) {
        Object m = manager();
        if (m == null) return;
        try {
            m.getClass().getMethod("removeListener", CardStateListener.class).invoke(m, l);
        } catch (Throwable ignored) { /* không quan trọng */ }
    }
}
