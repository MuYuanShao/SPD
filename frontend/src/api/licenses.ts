import { isAxiosError } from 'axios'
import { getServerPage, getData, getPage, postData, putData, deleteData, http, type PageResult } from './http'

export type LicenseType = 'product' | 'supplier' | 'manufacturer' | 'contract'

export interface LicenseRow {
  createTime?: string
  updateTime?: string
  sourceSystem?: string
  id: number
  licenseType: LicenseType
  licenseName: string
  licenseNo?: string
  ownerType?: string
  ownerId?: number | null
  revisionNo?: number
  effectiveStatus?: string
  ownerCode?: string
  ownerName?: string
  partyA?: string
  partyB?: string
  contractAmount?: number
  issueDate?: string
  expireDate?: string
  status: number
  remark?: string
  attachmentCount?: number
}

export interface LicensePayload {
  revisionNo?: number
  licenseType: LicenseType
  licenseName: string
  licenseNo?: string
  ownerType?: string
  ownerId?: number | null
  ownerCode?: string
  ownerName?: string
  partyA?: string
  partyB?: string
  contractAmount?: number | null
  issueDate?: string
  expireDate?: string
  status?: number
  remark?: string
}

export interface LicenseAttachment {
  id: number
  fileName: string
  ext: string
  fileType: string
  size: number
  category: string
  description?: string
  createTime: string
}

export async function fetchLicenses(type: LicenseType | '', keyword = '', page = 1, size = 20) {
  return getServerPage<PageResult<LicenseRow>>('/licenses', { params: { type, keyword, page, size } })
}

export function fetchLicenseDetail(licenseId: number) {
  return getData<LicenseRow & { attachments: LicenseAttachment[] }>(`/licenses/${licenseId}`)
}

// 前后端写入校验均不允许字符串中存在空格及换行符（前端 http.ts / 后端 WriteFieldWhitespace）。
// 文本字段在提交前去除全部空白字符；文件名中的空白替换为下划线后重新构造 File。
// 仅在前端处理，不修改后端代码，也不改变接口路径与字段。
const WRITE_WHITESPACE = /[\s\u0085\uFEFF]+/gu
// 仅用于检测：不能复用带 g 标志的正则做 test()（lastIndex 会残留导致漏检）
const WRITE_WHITESPACE_TEST = /[\s\u0085\uFEFF]/u

function sanitizeWriteText(value: unknown): unknown {
  if (typeof value === 'string') return value.replace(WRITE_WHITESPACE, '')
  if (Array.isArray(value)) return value.map(sanitizeWriteText)
  if (value && typeof value === 'object') {
    return Object.fromEntries(
      Object.entries(value as Record<string, unknown>).map(([key, entry]) => [key, sanitizeWriteText(entry)]),
    )
  }
  return value
}

function sanitizeLicensePayload(payload: LicensePayload): LicensePayload {
  return sanitizeWriteText(payload) as LicensePayload
}

function sanitizeUploadFilename(name: string): string {
  const sanitized = name.replace(WRITE_WHITESPACE, '_')
  return sanitized.trim() || 'attachment'
}

export function createLicense(payload: LicensePayload) {
  return postData<{ id: number }>('/licenses', sanitizeLicensePayload(payload))
}

export function updateLicense(licenseId: number, payload: LicensePayload) {
  return putData<{ id: number }>(`/licenses/${licenseId}`, sanitizeLicensePayload(payload))
}

export function removeLicense(licenseId: number) {
  return deleteData<{ id: number }>(`/licenses/${licenseId}`)
}

export function fetchLicenseAttachments(licenseId: number) {
  return getData<LicenseAttachment[]>(`/licenses/${licenseId}/attachments`)
}

export function uploadLicenseAttachment(licenseId: number, file: File, category = 'other') {
  const form = new FormData()
  const safeFile = WRITE_WHITESPACE_TEST.test(file.name)
    ? new File([file], sanitizeUploadFilename(file.name), { type: file.type, lastModified: file.lastModified })
    : file
  form.append('file', safeFile)
  form.append('category', category)
  return postData<{ attachmentId: number }>(`/licenses/${licenseId}/attachments`, form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    multipart: true,
    uploadTimeout: 60000
  })
}

/** 以 blob 形式获取证照附件（携带认证头），返回可预览/下载的对象 URL。 */
export async function fetchLicenseAttachmentBlob(attachmentId: number, history?: { licenseId: number; revision: number }) {
  try {
    const path = history ? `/licenses/${history.licenseId}/history/${history.revision}/attachments/${attachmentId}/file` : `/licenses/attachments/${attachmentId}/file`
    const response = await http.get(path, { responseType: 'blob' })
    const contentType = String(response.headers['content-type'] ?? '')
    if (contentType.includes('json')) {
      const result = JSON.parse(await (response.data as Blob).text())
      if (result.code !== 0) throw new Error(result.message || '附件读取失败')
    }
    return { blob: response.data as Blob, contentType }
  } catch (error) {
    if (isAxiosError(error) && error.response?.data instanceof Blob) {
      let message = ''
      try { message = JSON.parse(await error.response.data.text()).message || '' } catch { /* Non-JSON transport error. */ }
      if (message) throw new Error(message)
    }
    throw error
  }
}

export interface LicenseOwnerOption { id: number; code: string; name: string }
export interface LicenseRevision { revisionNo: number; operationType: string; snapshotJson: string; operatorName: string; createTime: string }
export function fetchLicenseOwnerOptions(type: string, keyword: string, page = 1) {
  return getPage<LicenseOwnerOption>('/licenses/owner-options', { params: { type, keyword, page, size: 10 } })
}
export function fetchLicenseHistory(id: number) { return getData<{ history: LicenseRevision[] }>(`/licenses/${id}/history`) }
export function renewLicense(id: number, payload: LicensePayload) { return postData<{ id: number }>(`/licenses/${id}/renew`, sanitizeLicensePayload(payload)) }
