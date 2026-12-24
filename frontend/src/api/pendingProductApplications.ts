import { isAxiosError } from 'axios'
import { deleteData, getData, getServerPage, http, postData, putData } from './http'
import type { PartnerOption } from './masterData'

export interface PendingProductPartnerOptions {
  manufacturers: PartnerOption[]
  suppliers: PartnerOption[]
}

export interface PendingProductAttachment {
  attachmentId: number
  fileName: string
  contentType: string
  fileSize: number
  category: string
  createTime: string
  source?: 'application' | 'license'
  licenseName?: string
  licenseNo?: string
  ownerName?: string
  licenseType?: string
  expireDate?: string
  licenseStatus?: string
}

export interface PendingProductTypeCount {
  key: string
  label: string
  count: number
}

export interface PendingProductApplicationRow {
  additionalFields?: Record<string, string | null>
  createTime: string
  updateTime: string
  no: string
  type: string
  product: string
  genericName?: string | null
  aliasName?: string | null
  supplier: string
  applicant: string
  time: string
  status: string
  statusTone: string
  warning: boolean
  productCode?: string
  specModel?: string
  changeSummary?: string
  manufacturerName?: string
  registrationNo?: string
  contractCode?: string
  firstCategory?: string
  secondCategory?: string
  thirdCategory?: string
  volumeBased?: boolean
  centralizedProcurement?: boolean
  domestic?: boolean
  chargeable?: boolean
  purchasePrice?: number
  purchaseUnit?: string
  udiCode?: string
  quotaManaged?: boolean
  keyMonitored?: boolean
}

export interface PendingProductApplicationPage {
  typeCounts: PendingProductTypeCount[]
  summary?: { typeCounts?: PendingProductTypeCount[]; statusOptions?: string[] }
  rows: PendingProductApplicationRow[]
  total: number
  page: number
  size: number
}

export interface ApprovalTimelineNode {
  title: string
  operator: string
  opinion?: string | null
  time: string
  status: string
}

export interface PendingProductChangeItem {
  fieldName: string
  beforeValue: string
  afterValue: string
}

export interface PendingProductApplicationDetail {
  additionalFields?: Record<string, string | null>
  createTime: string
  updateTime: string
  applicationNo: string
  applicationType: string
  approvalStatus: string
  statusLabel: string
  productName: string
  genericName?: string | null
  aliasName?: string | null
  productCode: string
  specModel: string
  brand: string
  manufacturerName: string
  supplierName: string
  unit: string
  purchasePrice: number
  retailPrice: number | null
  minPurchaseQty: number
  purchaseUnit: string
  conversionRate: number
  purchasePackageQty: number | null
  udiCode: string
  registrationNo: string
  registrationExpireDate: string
  productionLicenseNo: string
  businessLicenseNo: string
  volumeBased: boolean
  centralizedProcurement: boolean
  domestic: boolean
  contractCode: string
  firstCategory: string
  secondCategory: string
  thirdCategory: string
  chargeable: boolean
  tenderSubCode: string
  qualificationAttachmentCount: number
  highValue: boolean
  coldChain: boolean
  quotaManaged: boolean
  keyMonitored: boolean
  storageCondition: string
  applicant: string
  submitTime: string
  approveOpinion?: string
  initialReviewOpinion?: string
  finalReviewOpinion?: string
  returnReason?: string
  rejectReason?: string
  comparisonUnavailable: boolean
  currentCatalogComparison: boolean
  changeItems: PendingProductChangeItem[]
  timeline: ApprovalTimelineNode[]
  canApprove: boolean
  canResubmit: boolean
  enableOnly?: boolean
}

export interface PendingProductApplicationPayload {
  additionalFields?: Record<string, string | null>
  applicationType: string
  productCode: string
  productName: string
  genericName?: string | null
  aliasName?: string | null
  specModel: string
  brand?: string
  manufacturerName?: string
  supplierName?: string
  unit: string
  purchasePrice: number
  retailPrice?: number | null
  minPurchaseQty: number
  purchaseUnit?: string
  conversionRate: number
  purchasePackageQty?: number | null
  udiCode?: string
  registrationNo?: string
  registrationExpireDate?: string
  productionLicenseNo?: string
  businessLicenseNo?: string
  volumeBased?: boolean
  centralizedProcurement?: boolean
  domestic?: boolean
  contractCode?: string
  firstCategory?: string
  secondCategory?: string
  thirdCategory?: string
  chargeable?: boolean
  tenderSubCode?: string
  qualificationAttachmentCount: number
  highValue: boolean
  coldChain: boolean
  quotaManaged: boolean
  keyMonitored: boolean
  storageCondition?: string
  changeReason?: string
}

export interface PendingProductSourceRow {
  productCode: string
  productName: string
  genericName?: string | null
  aliasName?: string | null
  specModel: string
  unit: string
  purchasePrice: number
  status: number
  manufacturerName: string
  supplierName: string
}

export interface PendingProductSourcePage {
  rows: PendingProductSourceRow[]
  total: number
  page: number
  size: number
}

export interface PendingProductQuery {
  type: string
  scope: string
  keyword: string
  mineStatus: string
  approvalStep: string
  applicationTypeFilter: string
  sortBy?: string
  sortDirection?: 'asc' | 'desc'
}

export async function fetchPendingProductApplications(params: PendingProductQuery & { page: number; size: number }) {
  return getServerPage<PendingProductApplicationPage>('/pending-product-applications', { params })
}

export async function fetchPendingProductApplicationDetail(applicationNo: string) {
  return getData<PendingProductApplicationDetail>(
    `/pending-product-applications/${applicationNo}`
  )
}

export async function fetchPendingProductAttachments(applicationNo: string) {
  return getData<PendingProductAttachment[]>(`/pending-product-applications/${applicationNo}/attachments`)
}

export function fetchPendingProductQualificationAttachments(applicationNo: string) {
  return getData<PendingProductAttachment[]>(`/pending-product-applications/${encodeURIComponent(applicationNo)}/qualification-attachments`)
}

export async function fetchPendingProductQualificationBlob(applicationNo: string, attachmentId: number) {
  try {
    const response = await http.get<Blob>(
      `/pending-product-applications/${encodeURIComponent(applicationNo)}/qualification-attachments/${attachmentId}/file`,
      { responseType: 'blob' }
    )
    if (response.data.type.includes('json')) {
      const result = JSON.parse(await response.data.text())
      throw new Error(result.message || '附件读取失败')
    }
    return response.data
  } catch (error) {
    if (isAxiosError(error) && error.response?.data instanceof Blob) {
      let message = ''
      try { message = JSON.parse(await error.response.data.text()).message || '' } catch { /* Binary transport error. */ }
      if (message) throw new Error(message)
    }
    throw error
  }
}

export async function fetchPendingProductAttachmentBlob(attachmentId: number) {
  const response = await http.get<Blob>(
    `/pending-product-applications/attachments/${attachmentId}/file`,
    { responseType: 'blob' }
  )
  return response.data
}

const PENDING_PRODUCT_FREE_TEXT_FIELDS = ['productName', 'genericName', 'aliasName', 'specModel', 'brand', 'manufacturerName', 'supplierName', 'storageCondition', 'changeReason'] as const

/**
 * 待审批目录的中文名称 / 规格 / 备注等字段允许空格与换行：
 * 后端已对这些字段放行，前端请求层须保留原文，不能按默认清洗规则去掉空格。
 */
const PENDING_PRODUCT_FREE_TEXT_OPTIONS = { freeTextFields: PENDING_PRODUCT_FREE_TEXT_FIELDS } as const


/** 仅提交申请字段，排除来源目录的状态等只读信息。 */
export const PENDING_PRODUCT_PAYLOAD_FIELDS = [
  'applicationType',
  'productCode',
  'productName',
  'genericName',
  'aliasName',
  'specModel',
  'brand',
  'manufacturerName',
  'supplierName',
  'unit',
  'purchasePrice',
  'retailPrice',
  'minPurchaseQty',
  'purchaseUnit',
  'conversionRate',
  'purchasePackageQty',
  'udiCode',
  'registrationNo',
  'registrationExpireDate',
  'productionLicenseNo',
  'businessLicenseNo',
  'volumeBased',
  'centralizedProcurement',
  'domestic',
  'contractCode',
  'firstCategory',
  'secondCategory',
  'thirdCategory',
  'chargeable',
  'tenderSubCode',
  'qualificationAttachmentCount',
  'highValue',
  'coldChain',
  'quotaManaged',
  'keyMonitored',
  'storageCondition',
  'changeReason',
  'additionalFields'
] as const

/**
 * 按白名单裁剪申请单载荷，丢弃后端未接收的只读快照字段。
 */
export function toPendingProductPayload(
  source: Partial<PendingProductApplicationPayload>
): PendingProductApplicationPayload {
  const payload: Record<string, unknown> = {}
  for (const field of PENDING_PRODUCT_PAYLOAD_FIELDS) {
    const value = (source as Record<string, unknown>)[field]
    if (value !== undefined) payload[field] = value
  }
  return payload as unknown as PendingProductApplicationPayload
}

export async function createPendingProductApplication(payload: PendingProductApplicationPayload) {
  return postData<{ applicationNo: string; productCode?: string }>(
    '/pending-product-applications',
    toPendingProductPayload(payload),
    PENDING_PRODUCT_FREE_TEXT_OPTIONS
  )
}

export async function uploadPendingProductAttachment(applicationNo: string, file: File) {
  const form = new FormData()
  form.append('file', file)
  return postData<{ attachmentId: number }>(
    `/pending-product-applications/${applicationNo}/attachments`,
    form,
    // 附件上传使用较长超时（大附件 10s 会中断）
    { multipart: true, uploadTimeout: 60000 }
  )
}

export async function deletePendingProductAttachment(applicationNo: string, attachmentId: number) {
  return deleteData<{ attachmentId: number }>(
    `/pending-product-applications/${applicationNo}/attachments/${attachmentId}`
  )
}

export async function fetchPendingProductPartnerOptions() {
  return getData<PendingProductPartnerOptions>('/pending-product-applications/partner-options')
}

export async function fetchPendingProductSourceProducts(keyword = '', page = 1, size = 10) {
  return getData<PendingProductSourcePage>('/pending-product-applications/source-products', {
    params: { keyword, page, size }
  })
}

export async function fetchPendingProductSourceDetail(productCode: string) {
  return getData<PendingProductApplicationPayload & { status: number }>(
    `/pending-product-applications/source-products/${encodeURIComponent(productCode)}`
  )
}

export async function approvePendingProductApplication(applicationNo: string, action: string, opinion: string) {
  return putData<{ applicationNo: string; status: string }>(
    `/pending-product-applications/${applicationNo}/action`,
    { action, opinion }
  )
}

/** Submits independently committed approvals and returns success counts and failed application numbers. */
export async function batchApprovePendingProductApplications(applicationNos: string[], action: string, opinion: string) {
  return putData<{ successCount: number; failCount: number; failedNos?: string[] }>(
    '/pending-product-applications/batch-action',
    { applicationNos, action, opinion },
    { timeout: 120000 }
  )
}

export async function updatePendingProductApplication(applicationNo: string, payload: PendingProductApplicationPayload) {
  return putData<{ applicationNo: string }>(
    `/pending-product-applications/${applicationNo}/update`,
    toPendingProductPayload(payload),
    PENDING_PRODUCT_FREE_TEXT_OPTIONS
  )
}

export async function resubmitPendingProductApplication(
  applicationNo: string,
  payload: PendingProductApplicationPayload | Pick<PendingProductApplicationPayload, 'changeReason'>
) {
  return putData<{ applicationNo: string; status: string }>(
    `/pending-product-applications/${applicationNo}/resubmit`,
    toPendingProductPayload(payload),
    PENDING_PRODUCT_FREE_TEXT_OPTIONS
  )
}

export async function exportPendingProductApplications(params: PendingProductQuery) {
  return getServerPage<PendingProductApplicationRow[]>('/pending-product-applications/export', {
    params
  })
}

export async function downloadPendingProductImportTemplate() {
  const response = await http.get<Blob>('/pending-product-applications/import-template.xlsx', {
    responseType: 'blob'
  })
  return response.data
}

export async function importPendingProductApplications(file: File) {
  const formData = new FormData()
  formData.append('file', file)
  return postData<{ importedRows: number; skippedRows?: number; duplicateRows?: number; message?: string }>(
    '/pending-product-applications/import',
    formData,
    // 导入使用较长超时
    { multipart: true, uploadTimeout: 60000 }
  )
}
