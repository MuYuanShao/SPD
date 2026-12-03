package com.hospital.spd.common;

import java.util.Map;

/**
 * 通用分页请求参数——从查询参数中解析 page 和 size，自动计算 OFFSET。
 * 遵循开发规范 3.2 节：?page=1&size=20
 */
public record PageRequest(
    int page,
    int size,
    int offset
) {
    /** 默认每页大小 */
    public static final int DEFAULT_SIZE = 20;
    /** 最大每页大小 */
    public static final int MAX_SIZE = 200;

    /**
     * 从请求参数 Map 中构造分页对象。
     * @param params 请求参数 Map（来自 @RequestParam）
     * @return 分页请求对象
     */
    public static PageRequest from(Map<String, String> params) {
        int page = parseInt(params.get("page"), 1);
        int size = parseInt(params.get("size"), DEFAULT_SIZE);
        if (page < 1) page = 1;
        if (size < 1) size = DEFAULT_SIZE;
        if (size > MAX_SIZE) size = MAX_SIZE;
        int offset = (page - 1) * size;
        return new PageRequest(page, size, offset);
    }

    private static int parseInt(String value, int defaultValue) {
        if (value == null || value.trim().isEmpty()) return defaultValue;
        try { return Integer.parseInt(value.trim()); } catch (NumberFormatException e) { return defaultValue; }
    }

    /**
     * 构造一个「不分页」的请求对象，用于导出场景。
     *
     * 【背景 —— 为什么导出需要这个】
     *   主数据的列表查询方法（如 suppliers(params)）内部用 PageRequest
     *   计算 LIMIT / OFFSET，直接复用它做导出会只导出**当前页**的数据：
     *   用户在第 3 页点「导出」，导出的文件里只有第 3 页那 20 条。
     *   导出接口必须返回**当前筛选条件下的全部数据**。
     *
     * <p>实现方式：把 page 固定为 1、size 放大到 {@link #EXPORT_SIZE}，
     * offset 自然为 0，等价于「从第一页开始取足够多的行」。
     * 由于 WHERE 条件完全一致，导出的仍然是筛选后的完整集合。
     *
     * @return 不分页的请求对象
     */
    public static PageRequest forExport() {
        return new PageRequest(1, EXPORT_SIZE, 0);
    }

    /**
     * 导出行数上限。
     *
     * <p>取一个远大于任何常规每页条数（最大 200）的值，
     * 保证「筛选结果全量导出」这一语义；
     * 同时它也是一个上限，避免异常大的结果集把内存打满。
     */
    public static final int EXPORT_SIZE = 100_000;
}
