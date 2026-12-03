package com.hospital.spd.printing;

import java.math.BigDecimal;

/**
 * 新建打印模板的请求体。
 *
 * <p>与 {@link PrintTemplateUpsertRequest} 分开定义，避免把「新建模板必需的 templateCode」
 * 混进按模板类型更新的既有 PUT 契约里 —— PUT /print-templates/{templateType} 的入参保持不变。</p>
 *
 * @param templateCode     模板编码，同一模板类型下唯一
 * @param templateType     模板类型，默认 quota_label（定数包标签）
 * @param templateName     模板名称
 * @param fieldsJson       字段配置 JSON
 * @param paperWidthMm     纸张宽度(mm)
 * @param paperHeightMm    纸张高度(mm)
 * @param status           状态：1启用 0停用
 * @param remark           备注
 */
public record PrintTemplateCreateRequest(
        String templateCode,
        String templateType,
        String templateName,
        String fieldsJson,
        BigDecimal paperWidthMm,
        BigDecimal paperHeightMm,
        Integer status,
        String remark
) {
}
