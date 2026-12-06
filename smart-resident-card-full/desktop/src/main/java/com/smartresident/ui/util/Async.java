package com.smartresident.ui.util;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.ui.components.Dialogs;

import javax.swing.*;
import java.awt.Component;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Chạy việc chậm (DB, APDU) ngoài EDT; callback onOk/onErr luôn chạy trên EDT.
 * Mọi Throwable -> {@link AppException}: AppException giữ nguyên; lỗi khác thành INTERNAL_ERROR (không lộ stack ra UI,
 * chi tiết ghi stderr kèm correlationId).
 */
public final class Async {
    private Async() {}

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ui-async-" + SEQ.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    public static <T> void run(Callable<T> work, Consumer<T> onOk, Consumer<AppException> onErr) {
        POOL.execute(() -> {
            T result;
            try {
                result = work.call();
            } catch (Throwable t) {
                AppException ex = toAppException(t);
                SwingUtilities.invokeLater(() -> { if (onErr != null) onErr.accept(ex); else defaultError(null, ex); });
                return;
            }
            SwingUtilities.invokeLater(() -> { if (onOk != null) onOk.accept(result); });
        });
    }

    /** Lỗi tự hiện bằng Dialogs.error(owner, ...). */
    public static <T> void run(Component owner, Callable<T> work, Consumer<T> onOk) {
        run(work, onOk, e -> defaultError(owner, e));
    }

    public static void runVoid(Runnable work, Runnable onOk, Consumer<AppException> onErr) {
        run(() -> { work.run(); return Boolean.TRUE; }, ok -> { if (onOk != null) onOk.run(); }, onErr);
    }

    private static void defaultError(Component owner, AppException e) { Dialogs.error(owner, e); }

    /** Chuyển bất kỳ Throwable thành AppException an toàn để hiển thị. */
    public static AppException toAppException(Throwable t) {
        Throwable c = t;
        for (int i = 0; i < 8 && c != null; i++) {
            if (c instanceof AppException) return (AppException) c;
            if (c instanceof ExecutionException || c instanceof InvocationTargetException || c instanceof CompletionException) {
                c = c.getCause();
            } else break;
        }
        // AppException nằm sâu hơn trong chuỗi cause
        for (Throwable x = t; x != null; x = x.getCause()) if (x instanceof AppException) return (AppException) x;
        AppException ex = new AppException(ErrorCode.INTERNAL_ERROR);
        System.err.println("[UI][" + ex.correlationId() + "] Lỗi không mong đợi: " + t);
        t.printStackTrace();
        return ex;
    }
}
