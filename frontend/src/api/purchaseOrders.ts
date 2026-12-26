import { getServerPage, getData, getPage, http, postData, putData, type PageResult } from './http'
import type { FieldOption } from './fieldOptions'

export function fetchPurchaseSourceOptions() {
  return getData<FieldOption[]>('/purchase-orders/purchase-source-options')
}


export interface PurchaseOrderRow {
  receivingWarehouseName?: string
  updateTime?: string
  orderId: number
  orderNo: string
  supplierName: string
  orderSource?: string
  purchaseType?: string
  deptId?: number
  deptName?: string
  orderStatus: string
  totalAmount: number
  expectedArrivalDate?: string
  createTime: string
  sendTime?: string
  closeTime?: string
  closeReason?: string
  itemCount: number
  orderQuantity: number
  receivedQuantity: number
  remainingQuantity: number
  blockingReceivingCount?: number
}

export interface PurchaseOrderDetailItem {
  itemId: number
  supplierName: string
  productCode: string
  productName: string
  specModel?: string
  registrationNo?: string
  manufacturerName?: string
  unit: string
  estimatedUnitPrice: number
  quantity: number
  amount: number
  middlePackageQuantity?: number
  purchasePackageQuantity?: number
  tenderSubCode?: string
  contractCode?: string
  udiCode?: string
  receivedQuantity?: number
  latestCatalogPrice?: number
  /** 后端返回是否调价的标记，不是价差金额。 */
  priceDiff?: 0 | 1
}

export interface PurchaseOrderAttachment {
  id: number
  fileName: string
  ext: string
  fileType: string
  size: number
  category: string
  description?: string
  createTime: string
}

export interface PurchaseOrderDetail {
  order: PurchaseOrderRow
  items: PurchaseOrderDetailItem[]
  tracking: Record<string, unknown>[]
}

export interface PurchaseDemandRow {
  supplierId?: number
  supplierName?: string
  convertedQty: number
  minPurchaseQty: number
  demandId: number
  demandNo: string
  demandSource: string
  demandStatus: string
  urgentLevel: string
  deptName?: string
  productCode: string
  productName: string
  specModel?: string
  quantity: number
  approvedQuantity: number
  suggestedPurchaseQty: number
  lineAmount?: number
  demandAmount?: number
  unitPrice?: number
  registrationNo?: string
  manufacturerName?: string
  createTime: string
}

export async function fetchPurchaseSelectableProducts(params: Record<string, string>) {
  return getPage<PurchaseProductOption>('/purchase-orders/product-selection', { params })
}

export interface PurchaseProductOption {
  minPurchaseQty?: number
  purchasePackageQty?: number
  productCode: string
  productName: string
  specModel: string
  manufacturerName?: string | null
  unit: string
  purchasePrice: number
}

export interface PurchaseSupplierOption {
  supplierName: string
}

export interface ConversionWarehouse { warehouseId: number; warehouseName: string; campusName?: string }
export function conversionWarehouses() {
  return getData<ConversionWarehouse[]>('/purchase-orders/conversion-warehouses')
}
export function convertDemands(lines: { demandId: number; warehouseId: number; supplierId: number; quantity: number; expectedConvertedQty: number }[]) {
  return postData<{ orderNos: string[] }>('/purchase-orders/demand-conversions', lines)
}

export interface PurchaseDepartmentOption {
  deptId: number
  deptCode: string
  deptName: string
  isCurrent?: number | boolean
}

export interface PurchaseSmartReplenishmentRow {
  warehouseCode: string
  warehouseName: string
  warehouseType: string
  productCode: string
  productName: string
  specModel?: string
  unit?: string
  purchasePrice?: number
  minPurchaseQty?: number
  supplierName?: string
  currentQty: number
  issue5: number
  issue15: number
  issue30: number
  issue45: number
  issue60: number
  selectedIssueQty: number
  formulaReplenishQty: number
  recommendedQty: number
  formulaText: string
}

export interface PurchaseSmartReplenishmentResult {
  analysisId: number
  analysisNo: string
  selectedPeriodDays: number
  periodDays: number[]
  totalFormulaQty: number
  totalRecommendedQty: number
  rows: PurchaseSmartReplenishmentRow[]
}

export interface PurchaseOrderItemPayload {
  productCode: string
  quantity: number
  unit: string
  estimatedUnitPrice: number
}

export interface PurchaseOrderPayload {
  supplierName: string
  orderSource: string
  purchaseType: string
  expectedArrivalDate: string
  deptId: number
  items: PurchaseOrderItemPayload[]
}

/**
 * 分页查询采购订单列表
 * @param params - 查询参数
 * @returns 采购订单列表及汇总信息
 */
export async function fetchPurchaseOrders(params: Record<string, string>) {
  return getServerPage<PageResult<PurchaseOrderRow>>('/purchase-orders', { params })
}

/**
 * 获取采购订单详情
 * @param orderNo - 订单编号
 * @returns 订单详情、明细及跟踪记录
 */
export async function fetchPurchaseOrderDetail(orderNo: string) {
  return getData<PurchaseOrderDetail>(`/purchase-orders/${orderNo}`)
}

export function addPurchaseOrderRemark(orderNo: string, remark: string) {
  return postData<{ orderNo: string; remark: string }>(`/purchase-orders/${orderNo}/remarks`, { remark })
}

export function fetchPurchaseOrderAttachments(orderNo: string) {
  return getData<PurchaseOrderAttachment[]>(`/purchase-orders/${orderNo}/attachments`)
}

export function uploadPurchaseOrderAttachment(orderNo: string, file: File, category = 'other') {
  const form = new FormData()
  form.append('file', file)
  form.append('category', category)
  return postData<{ attachmentId: number }>(`/purchase-orders/${orderNo}/attachments`, form, {
    headers: { 'Content-Type': 'multipart/form-data' }
  })
}

export async function fetchPurchaseOrderAttachmentBlob(attachmentId: number) {
  const response = await http.get(`/purchase-orders/attachments/${attachmentId}/file`, { responseType: 'blob' })
  return { blob: response.data as Blob, contentType: String(response.headers['content-type'] ?? '') }
}

/**
 * 创建采购订单
 * @param payload - 采购订单信息
 * @returns 创建的订单编号和总金额
 */
export async function createPurchaseOrder(payload: PurchaseOrderPayload) {
  return postData<{ orderNo: string; totalAmount: number; warnings?: string[] }>('/purchase-orders', payload)
}

/**
 * 执行采购订单操作（提交/审核/驳回等）
 * @param orderNo - 订单编号
 * @param action - 操作类型
 * @param opinion - 审批意见
 * @returns 操作后的订单状态
 */
export async function updatePurchaseOrderAction(orderNo: string, action: string, opinion = '') {
  return putData<{ orderNo: string; status: string }>(
    `/purchase-orders/${orderNo}/action`,
    { action, opinion }
  )
}

/**
 * 获取采购订单相关选项（供应商、商品）
 * @returns 供应商和商品选项
 */
export async function fetchPurchaseOptions() {
  return getData<{ suppliers: PurchaseSupplierOption[]; products: PurchaseProductOption[]; departments: PurchaseDepartmentOption[] }>('/purchase-orders/options')
}

export async function fetchPurchaseSmartReplenishmentAnalysis(periodDays = 30) {
  return getData<PurchaseSmartReplenishmentResult>('/purchase-orders/smart-replenishment-analysis', {
    params: { periodDays: String(periodDays) }
  })
}

/**
 * 分页查询采购需求列表
 * @param params - 查询参数
 * @returns 采购需求列表
 */
export async function fetchPurchaseDemands(params: Record<string, string>) {
  return getServerPage<PageResult<PurchaseDemandRow>>('/purchase-orders/demands', { params })
}

/**
 * 创建采购需求
 * @param payload - 需求信息
 * @returns 需求编号及建议采购量
 */
export async function createPurchaseDemand(payload: Record<string, unknown>) {
  return postData<{ demandNo: string; suggestedPurchaseQty: number; warnings?: string[] }>(
    '/purchase-orders/demands',
    payload
  )
}

/**
 * 执行采购需求操作（提交/审核/驳回等）
 * @param demandNo - 需求编号
 * @param action - 操作类型
 * @param opinion - 审批意见
 * @returns 操作后的需求状态
 */
export async function updatePurchaseDemandAction(demandNo: string, action: string, opinion = '') {
  return putData<{ demandNo: string; status: string; orderNos?: string[] }>(
    `/purchase-orders/demands/${demandNo}/action`,
    { action, opinion }
  )
}
