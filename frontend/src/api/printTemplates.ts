import { getData, postData, putData } from './http'

export interface PrintTemplateField {
  code: string
  label: string
  enabled: boolean
  value?: string
}

export interface PrintTemplateRow {
  createTime?: string
  updateTime?: string
  id: number
  templateCode: string
  templateName: string
  templateType: string
  fieldsJson: string
  paperWidthMm: number
  paperHeightMm: number
  status: number
  remark?: string
}

export interface PrintTemplatePayload {
  templateName: string
  fieldsJson: string
  paperWidthMm: number
  paperHeightMm: number
  status: number
  remark?: string
}

/** 新建模板时的载荷：在常规字段之外必须带 templateCode（同一模板类型下唯一）。 */
export interface PrintTemplateCreatePayload extends PrintTemplatePayload {
  templateCode: string
  templateType?: string
}

export function fetchPrintTemplates() {
  return getData<PrintTemplateRow[]>('/print-templates')
}

export function fetchPrintTemplate(templateType: string) {
  return getData<PrintTemplateRow>(`/print-templates/${templateType}`)
}

export function updatePrintTemplate(templateType: string, payload: PrintTemplatePayload) {
  return putData<{ templateType: string }>(`/print-templates/${templateType}`, payload)
}

/** 新建一条打印模板；服务端按 (templateType, templateCode) 唯一，不会覆盖既有模板。 */
export function createPrintTemplate(payload: PrintTemplateCreatePayload) {
  return postData<{ templateType: string; templateCode: string }>('/print-templates', payload)
}

/** 解析模板字段 JSON，返回可编辑的字段数组。 */
export function parseTemplateFields(fieldsJson: string | undefined | null): PrintTemplateField[] {
  if (!fieldsJson) return []
  try {
    const parsed = JSON.parse(fieldsJson)
    if (Array.isArray(parsed)) {
      return parsed
        .filter((item) => item && typeof item === 'object' && typeof item.code === 'string')
        .map((item) => ({
          code: String(item.code),
          label: String(item.label ?? item.code),
          enabled: item.enabled !== false,
          value: item.value == null ? undefined : String(item.value)
        }))
    }
  } catch {
    // 忽略非法配置，按空模板处理
  }
  return []
}
