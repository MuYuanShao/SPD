package com.hospital.spd.printing;

import static com.hospital.spd.common.SqlHelper.isBlank;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Owns print template configurations: field layout, custom fields, and paper settings.
 *
 * <p>同一 template_type 允许存在多行模板（按 template_code 区分），
 * 因此按类型读取单条模板时必须保持确定性：优先取启用中的模板，
 * 多个启用模板取最近更新（其次 template_id 最大）的那一条，
 * 保证标签打印始终命中同一份配置。</p>
 */
@Service
public class PrintTemplateService {

    /** 新建模板时允许的模板类型；当前业务只有定数包标签一种。 */
    private static final String DEFAULT_TEMPLATE_TYPE = "quota_label";

    /** 模板编码允许的字符集：字母、数字、下划线、短横线，最长 50 位。 */
    private static final String TEMPLATE_CODE_PATTERN = "[\\w-]{1,50}";

    private final JdbcTemplate jdbcTemplate;

    public PrintTemplateService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Map<String, Object>> list() {
        return jdbcTemplate.queryForList("""
                SELECT template_id AS id, template_code AS templateCode, template_name AS templateName,
                       template_type AS templateType, fields_json AS fieldsJson,
                       paper_width_mm AS paperWidthMm, paper_height_mm AS paperHeightMm,
                       DATE_FORMAT(create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       DATE_FORMAT(update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       status, remark
                  FROM print_template
                 WHERE deleted = 0
                 ORDER BY template_id
                """);
    }

    /**
     * 按模板类型取用于打印的默认模板。
     *
     * <p>同一类型现在可能有多条模板，排序规则必须稳定：
     * 先取启用中的，再按最近修改时间、template_id 倒序，保证多次调用命中同一行。</p>
     */
    public Map<String, Object> get(String templateType) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT template_id AS id, template_code AS templateCode, template_name AS templateName,
                       template_type AS templateType, fields_json AS fieldsJson,
                       paper_width_mm AS paperWidthMm, paper_height_mm AS paperHeightMm,
                       DATE_FORMAT(create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       DATE_FORMAT(update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       status, remark
                  FROM print_template
                 WHERE template_type = ? AND deleted = 0
                 ORDER BY status DESC, update_time DESC, template_id DESC
                 LIMIT 1
                """, templateType);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("打印模板不存在或已停用");
        }
        return rows.get(0);
    }

    @Transactional
    public Map<String, Object> upsert(String templateType, PrintTemplateUpsertRequest request) {
        validate(request.templateName(), request.paperWidthMm(), request.paperHeightMm());
        Integer existing = jdbcTemplate.queryForObject(
                "SELECT template_id FROM print_template WHERE template_type = ? AND deleted = 0 LIMIT 1",
                Integer.class, templateType);
        String fieldsJson = fieldsJson(request.fieldsJson());
        int status = status(request.status());
        if (existing == null) {
            jdbcTemplate.update("""
                    INSERT INTO print_template (
                      template_code, template_name, template_type, fields_json,
                      paper_width_mm, paper_height_mm, status, remark
                    ) VALUES (?, ?, ?, CAST(? AS JSON), ?, ?, ?, ?)
                    """, templateType, request.templateName().trim(), templateType, fieldsJson,
                    request.paperWidthMm(), request.paperHeightMm(), status, request.remark());
        } else {
            jdbcTemplate.update("""
                    UPDATE print_template
                       SET template_name = ?, fields_json = CAST(? AS JSON),
                           paper_width_mm = ?, paper_height_mm = ?, status = ?, remark = ?
                     WHERE template_type = ? AND deleted = 0
                    """, request.templateName().trim(), fieldsJson,
                    request.paperWidthMm(), request.paperHeightMm(), status, request.remark(), templateType);
        }
        return Map.of("templateType", templateType);
    }

    /**
     * 新建一条打印模板：按 (template_type, template_code) 唯一，不覆盖同类型的既有模板。
     *
     * @param request 新建请求；templateCode 必填且同类型下不可重复
     * @return 新建模板的模板类型与模板编码
     */
    @Transactional
    public Map<String, Object> create(PrintTemplateCreateRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("新建打印模板的请求体不能为空");
        }
        String templateCode = request.templateCode() == null ? "" : request.templateCode().trim();
        if (!templateCode.matches(TEMPLATE_CODE_PATTERN)) {
            throw new IllegalArgumentException("模板编码须为 1 至 50 位字母、数字、下划线或短横线");
        }
        String templateType = isBlank(request.templateType())
                ? DEFAULT_TEMPLATE_TYPE
                : request.templateType().trim();
        validate(request.templateName(), request.paperWidthMm(), request.paperHeightMm());
        try {
            jdbcTemplate.update("""
                    INSERT INTO print_template (
                      template_code, template_name, template_type, fields_json,
                      paper_width_mm, paper_height_mm, status, remark
                    ) VALUES (?, ?, ?, CAST(? AS JSON), ?, ?, ?, ?)
                    """, templateCode, request.templateName().trim(), templateType,
                    fieldsJson(request.fieldsJson()), request.paperWidthMm(), request.paperHeightMm(),
                    status(request.status()), request.remark());
        } catch (DuplicateKeyException error) {
            throw new IllegalArgumentException("模板编码「" + templateCode + "」已存在，请更换后重试");
        }
        return Map.of("templateType", templateType, "templateCode", templateCode);
    }

    private void validate(String templateName, BigDecimal paperWidthMm, BigDecimal paperHeightMm) {
        if (isBlank(templateName)) {
            throw new IllegalArgumentException("模板名称为必填项");
        }
        if (paperWidthMm == null || paperWidthMm.compareTo(BigDecimal.ZERO) <= 0
                || paperHeightMm == null || paperHeightMm.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("纸张宽度与高度必须大于 0");
        }
    }

    private String fieldsJson(String raw) {
        return isBlank(raw) ? "[]" : raw.trim();
    }

    private int status(Integer status) {
        return Integer.valueOf(0).equals(status) ? 0 : 1;
    }
}
