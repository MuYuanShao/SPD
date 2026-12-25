import { getServerPage, getData, postData, putData, type PageResult } from './http'

export interface ReceivingDocuments {
  deliveryNoteNo?: string
  originalNoteNo?: string
  originalNoteAmount?: string
  shipmentAmount?: string
}

export interface ReceivingOrderRow extends ReceivingDocuments {
  postedAmount?: number | null
  initialStock?: boolean | number
  updateTime?: string
  sourceSystem?: string
  externalSupplyNo?: string
  receivingOrderId: number
  receivingNo: string
  purchaseOrderNo?: string
  supplierName: string
  warehouseName: string
  receivingStatus: string
  receiveTime?: string
  createTime: string
  itemCount: number
  receiveQuantity: number
  receiveAmount: number
}

export interface ReceivingItemPayload {
  purchaseOrderItemId?: number
  productCode: string
  productionBatchNo: string
  udiCode: string
  productionDate: string
  expireDate: string
  quantity: number
  qualifiedQuantity: number
  unqualifiedQuantity: number
}

export interface ReceivingOrderPayload extends ReceivingDocuments {
  initialStock: boolean
  purchaseOrderNo?: string
  sourceType: 'purchase_order' | 'temporary'
  supplierId?: number
  supplierName?: string
  warehouseCode: string
  warehouseName: string
  receivingType?: string
  isAgent?: boolean
  remark?: string
  items: ReceivingItemPayload[]
}

export interface ReceivingOptionRow {
  orderNo?: string
  supplierName?: string
  supplierId?: number
  warehouseCode?: string
  warehouseName?: string
  productCode?: string
  productName?: string
  specModel?: string
  unit?: string
  purchasePrice?: number
}

export interface SupplierOption {
  supplierId: number
  supplierName: string
  supplierCode?: string
}

export interface ReceivingOrderDetail {
  order: ReceivingOrderRow
  items: Record<string, unknown>[]
  total: number
  page: number
  size: number
  itemsPage?: PageResult<Record<string, unknown>>
}

/**
 * 分页查询收货单列表
 * @param params - 查询参数
 * @returns 收货单列表及汇总信息
 */
export async function fetchReceivingOrders(params: Record<string, string>) {
  return getServerPage<PageResult<ReceivingOrderRow>>('/receiving-orders', { params })
}

/**
 * 获取收货单详情
 * @param receivingNo - 收货单编号
 * @returns 收货单信息及收货明细
 */
export async function fetchReceivingOrderDetail(receivingNo: string, params?: { page?: number; size?: number; keyword?: string }) {
  return getData<ReceivingOrderDetail>(
    `/receiving-orders/${receivingNo}`,
    { params }
  )
}

/**
 * 创建收货单
 * @param payload - 收货单信息（含明细）
 * @returns 创建的收货单编号
 */
export async function createReceivingOrder(payload: ReceivingOrderPayload) {
  return postData<{ receivingNo: string }>('/receiving-orders', payload)
}

export async function updateReceivingOrder(receivingNo: string, payload: ReceivingOrderPayload) {
  return putData<{ receivingNo: string; status: string }>(
    `/receiving-orders/${receivingNo}`,
    payload
  )
}

/**
 * 执行收货单操作（提交/审核/驳回等）
 * @param receivingNo - 收货单编号
 * @param action - 操作类型
 * @param opinion - 审批意见
 * @returns 操作后的收货单状态
 */
export async function updateReceivingAction(receivingNo: string, action: string, opinion = '') {
  return putData<{ receivingNo: string; status: string }>(
    `/receiving-orders/${receivingNo}/${action === 'post' ? 'approve' : action}`,
    { action, opinion }
  )
}

/**
 * 获取收货相关选项（采购订单、库房、商品）
 * @returns 收货选项
 */
export function fetchReceivingSupplierProducts(params: { supplierId: number; purchaseOrderNo?: string; keyword: string; page: number; size: number }) {
  return getServerPage<PageResult<ReceivingOptionRow & { productCode: string }>>('/receiving-orders/options/products', { params })
}

export function searchReceivingSuppliers(keyword: string) {
  return getServerPage<PageResult<SupplierOption>>('/receiving-orders/options/suppliers', { params: { keyword, page: 1, size: 50 } })
}

export interface ReceivingPurchaseOrder {
  orderNo: string
  supplierName: string
  supplierId: number
}

export function searchReceivingOrders(keyword: string) {
  return getServerPage<PageResult<ReceivingPurchaseOrder>>('/receiving-orders/options/purchase-orders', {
    params: { keyword: keyword.trim(), page: 1, size: 50 }
  })
}

export async function fetchReceivingOptions() {
  const [warehouses, products, suppliers] = await Promise.all([
    getData<PageResult<ReceivingOptionRow>>('/receiving-orders/options/warehouses', { params: { page: 1, size: 200 } }),
    getData<PageResult<ReceivingOptionRow>>('/receiving-orders/options/products', { params: { page: 1, size: 200 } }),
    getData<PageResult<SupplierOption>>('/receiving-orders/options/suppliers', { params: { page: 1, size: 200 } })
  ])
  return { warehouses: warehouses.rows, products: products.rows, suppliers: suppliers.rows }
}

export async function fetchReceivingOrderItems(receivingNo: string, params: { page: number; size: number; keyword?: string }) {
  return getData<PageResult<Record<string, unknown>>>(`/receiving-orders/${receivingNo}/items`, { params })
}

/**
 * 获取采购订单的可收货明细
 * @param orderNo - 采购订单编号
 * @returns 订单信息及可收货明细
 */
export async function fetchPurchaseOrderReceivingItems(orderNo: string) {
  return getData<{ order: Record<string, unknown>; items: Record<string, unknown>[] }>(
    `/receiving-orders/purchase-order/${encodeURIComponent(orderNo)}/items`
  )
}
