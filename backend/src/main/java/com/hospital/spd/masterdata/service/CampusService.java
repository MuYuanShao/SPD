package com.hospital.spd.masterdata.service;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.masterdata.CampusCodesRequest;
import com.hospital.spd.masterdata.CampusUpsertRequest;
import com.hospital.spd.masterdata.MasterDataPage;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.hospital.spd.common.SqlHelper.appendLike;
import static com.hospital.spd.common.SqlHelper.isBlank;
import static com.hospital.spd.common.SqlHelper.nullIfBlank;

@Service
public class CampusService {

    private static final int MAX_CODE_ATTEMPTS = 5;
    private final JdbcTemplate jdbcTemplate;
    private final MasterDataReferenceGuard referenceGuard;

    public CampusService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.referenceGuard = new MasterDataReferenceGuard(jdbcTemplate);
    }

    public MasterDataPage campuses(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE deleted = 0");
        appendLike(where, args, "campus_name", params.get("campusName"));
        appendLike(where, args, "campus_code", params.get("campusCode"));
        appendStatus(where, args, params.get("status"));

        Long total = args.isEmpty()
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM campus" + where, Long.class)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM campus" + where, Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT campus_code AS code,
                       campus_name AS name,
                       COALESCE(address, '-') AS address,
                       COALESCE(manager_name, '-') AS manager,
                       COALESCE(phone, '-') AS phone,
                       sort_order AS sortOrder,
                       CASE status WHEN 1 THEN '启用' ELSE '停用' END AS status,
                       DATE_FORMAT(create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       DATE_FORMAT(update_time, '%Y-%m-%d %H:%i') AS updateTime
                  FROM campus
                """ + where + " ORDER BY sort_order, campus_id DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());

        return new MasterDataPage(
                "院区管理",
                "维护院区主数据，科室管理和库房 / 货位管理中的所属院区从这里统一选择。",
                List.of("院区编码", "院区名称", "院区地址", "负责人", "联系电话", "排序", "状态", "修改时间"),
                rows,
                total == null ? 0 : total,
                pageReq.page(),
                pageReq.size()
        );
    }

    public List<Map<String, Object>> campusOptions() {
        return jdbcTemplate.queryForList("""
                SELECT campus_code AS code, campus_name AS name
                  FROM campus
                 WHERE deleted = 0 AND status = 1
                 ORDER BY sort_order, campus_id
                """);
    }

    public Map<String, Object> createCampus(CampusUpsertRequest request) {
        validate(request);
        boolean autoCode = isBlank(request.campusCode());
        for (int attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
            String campusCode = autoCode ? nextCampusCode() : request.campusCode().trim();
            try {
                insertCampus(request, campusCode);
                return Map.of("campusCode", campusCode);
            } catch (DuplicateKeyException ex) {
                String key = String.valueOf(ex.getMostSpecificCause().getMessage());
                if (key.endsWith(".uk_campus_name'") || key.endsWith("'uk_campus_name'")) {
                    throw new IllegalArgumentException("院区名称已存在");
                }
                if (!autoCode || !(key.endsWith(".uk_campus_code'") || key.endsWith("'uk_campus_code'"))) {
                    throw new IllegalArgumentException("院区编码或院区名称已存在");
                }
            }
        }
        throw new IllegalArgumentException("院区编码分配冲突，请重试");
    }

    private void insertCampus(CampusUpsertRequest request, String campusCode) {
        jdbcTemplate.update("""
                INSERT INTO campus (
                  campus_code, campus_name, address, manager_name, phone, sort_order, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                campusCode,
                request.campusName().trim(),
                nullIfBlank(request.address()),
                nullIfBlank(request.managerName()),
                nullIfBlank(request.phone()),
                request.sortOrder() == null ? 0 : request.sortOrder(),
                request.status() == null ? 1 : request.status()
        );
    }

    /** 院区编码自动生成：XQ + 三位序号（按现有编码最大值递增） */
    private String nextCampusCode() {
        Long maxSeq = jdbcTemplate.queryForObject("""
                SELECT COALESCE(MAX(CAST(SUBSTRING(campus_code, 3) AS UNSIGNED)), 0)
                  FROM campus
                 WHERE campus_code REGEXP '^XQ[0-9]+$'
                """, Long.class);
        return "XQ" + String.format("%03d", (maxSeq == null ? 0 : maxSeq) + 1);
    }

    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> updateCampus(String campusCode, CampusUpsertRequest request) {
        validate(request);
        String code = campusCode.trim();
        List<String> previousNames = jdbcTemplate.queryForList(
                "SELECT campus_name FROM campus WHERE campus_code = ? AND deleted = 0", String.class, code);
        if (previousNames.isEmpty()) {
            throw new IllegalArgumentException("院区不存在或已删除");
        }
        String previousName = previousNames.get(0);
        String nextName = request.campusName().trim();
        if (previousName != null && !previousName.equals(nextName)) {
            jdbcTemplate.update("UPDATE sys_dept SET campus_name = ? WHERE campus_name = ? AND deleted = 0", nextName, previousName);
            jdbcTemplate.update("UPDATE warehouse SET campus_name = ? WHERE campus_name = ? AND deleted = 0", nextName, previousName);
        }
        int updatedRows = jdbcTemplate.update("""
                UPDATE campus
                   SET campus_name = ?, address = ?, manager_name = ?, phone = ?, sort_order = ?, status = ?
                 WHERE campus_code = ? AND deleted = 0
                """,
                nextName,
                nullIfBlank(request.address()),
                nullIfBlank(request.managerName()),
                nullIfBlank(request.phone()),
                request.sortOrder() == null ? 0 : request.sortOrder(),
                request.status() == null ? 1 : request.status(),
                code
        );
        return Map.of("updatedRows", updatedRows, "campusCode", code);
    }

    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> deleteCampuses(CampusCodesRequest request) {
        if (request.campusCodes() == null || request.campusCodes().isEmpty()) {
            throw new IllegalArgumentException("请选择需要删除的院区");
        }
        List<String> normalizedCodes = request.campusCodes().stream().map(String::trim).distinct().toList();
        referenceGuard.requireCampusesDeletable(normalizedCodes);
        String placeholders = String.join(",", request.campusCodes().stream().map(code -> "?").toList());
        int deletedRows = jdbcTemplate.update("""
                UPDATE campus
                   SET deleted = 1
                 WHERE campus_code IN (%s)
                """.formatted(placeholders), request.campusCodes().stream().map(String::trim).toArray());
        return Map.of("deletedRows", deletedRows);
    }

    private static void validate(CampusUpsertRequest request) {
        if (isBlank(request.campusName())) {
            throw new IllegalArgumentException("院区名称为必填项");
        }
    }

    private static void appendStatus(StringBuilder sql, List<Object> args, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        sql.append(" AND status = ?");
        args.add("启用".equals(value.trim()) ? 1 : 0);
    }
}
