package com.vimix.common.web;

import java.util.List;

/** 页码分页结果；列表与计数使用相同条件。 */
public record PageResult<T>(List<T> list, long total, int page, int pageSize) {

    public static final int MAX_PAGE_SIZE = 100;

    public static int clampSize(int pageSize) {
        return Math.max(1, Math.min(pageSize, MAX_PAGE_SIZE));
    }

    public static int offset(int page, int pageSize) {
        return (Math.max(page, 1) - 1) * clampSize(pageSize);
    }
}
