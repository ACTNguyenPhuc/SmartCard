package com.smartresident.cards.model;

/** Báo tiến độ của một quy trình dài (vd khôi phục thẻ): {@code code} ổn định để UI ánh xạ bước, {@code message} tiếng Việt để hiển thị. */
@FunctionalInterface
public interface IssueProgress {
    void step(String code, String message);

    /** Bỏ qua mọi thông báo. */
    IssueProgress NONE = (code, message) -> { };
}
