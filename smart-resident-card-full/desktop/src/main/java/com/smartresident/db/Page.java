package com.smartresident.db;

import java.util.List;
import java.util.function.Function;

/** Kết quả phân trang. page bắt đầu từ 1 (0 cũng được hiểu là trang đầu). */
public record Page<T>(List<T> items, int total, int page, int pageSize) {

    public Page {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static <T> Page<T> empty(int page, int pageSize) { return new Page<>(List.of(), 0, page, pageSize); }

    public int totalPages() { return pageSize <= 0 ? 1 : Math.max(1, (total + pageSize - 1) / pageSize); }

    public boolean isEmpty() { return items.isEmpty(); }

    public <R> Page<R> map(Function<? super T, ? extends R> f) {
        return new Page<>(items.stream().<R>map(f).toList(), total, page, pageSize);
    }

    /** Offset SQL cho (page, pageSize) với page tính từ 1. */
    public static int offset(int page, int pageSize) { return Math.max(0, Math.max(1, page) - 1) * Math.max(1, pageSize); }

    /** Chuẩn hóa pageSize vào [1, 200]. */
    public static int clampSize(int pageSize) { return pageSize <= 0 ? 20 : Math.min(pageSize, 200); }
}
