import { getServerPage, getData, postData, putData, type PageResult } from './http'

export interface InventoryBalanceRow {
  balanceId: number
  warehouseName: string
  deptName?: string
  productCode: string
  productName: string
  specModel: string
  registrationNo?: string
  unitPrice: number
  unit?: string
  qty: number
  amount?: number
  manufacturerName?: string
  supplierName?: string
  systemBatchNo: string
  productionBatchNo?: string
  expireDate?: string
  lockedQty?: number
  inTransitQty?: number
  isolatedQty?: number
  ownershipType?: string
  settlementMode?: string
  updateTime?: string
}
export interface LooseStockRow {
  locationCode?: string | null
  ownershipType?: string
  settlementMode?: string
  initialStock?: boolean | number
  balanceId: number
  warehouseName: string
  productCode: string
  productName: string
  specModel: string | null
  manufacturerName: string | null
  unit: string | null
  unitPrice: number | null
  systemBatchNo: string
  productionBatchNo: string | null
  expireDate: string | null
  availableQty: number
}

export async function fetchLooseStock(params: Record<string, string>) {
  return getServerPage<PageResult<LooseStockRow>>('/inventory/loose-stock', { params })
}

/**
 * 分页查询库存余额列表
 * @param params - 查询参数
 * @returns 库存余额列表及汇总信息
 */
export async function fetchInventoryBalances(params: Record<string, string>) {
  const readPage = params.sortBy ? getServerPage : getData
  return readPage<PageResult<InventoryBalanceRow>>(
    '/inventory/balances',
    { params }
  )
}

export interface QuotaPackageStockRow {
  warehouseId: number
  templateId: number
  productId: number
  warehouseName: string
  deptName: string
  packageCode: string
  packageName: string
  templateVersion: number | null
  productCode: string
  productName: string
  specModel: string | null
  registrationNo: string
  unitPrice: number
  unit: string | null
  packageCount: number
  packageQty: number
  looseQty: number
  amount: number
  manufacturerName: string
  supplierName: string
  packageUniqueCodes: string[]
}

/** 分页查询定数包库存及其唯一码。 */
export async function fetchQuotaPackageStock(params: Record<string, string>) {
  return getData<PageResult<QuotaPackageStockRow>>('/inventory/quota-package-stock', { params }, undefined,
    ['packageUniqueCodes', 'warehouseId', 'templateId', 'productId'])
}

/**
 * 唯一码库存查询
 */
export async function fetchUniqueCodeStock(params: Record<string, string>) {
  return getData<PageResult<Record<string, unknown>>>('/inventory/unique-code-stock', { params })
}

export interface InventoryEventSummary {
  inboundQty: number
  outboundQty: number
  netQty: number
  movementAmount: number
  valuationChange: number
}

export interface InventoryEventRow {
  initialStock?: boolean | number
  eventNo: string
  eventType: string
  transactionTypeCode: string
  transactionTypeName: string
  eventCategory: 'quantity' | 'valuation'
  deptName?: string
  warehouseCode?: string
  warehouseName: string
  productCode: string
  productName: string
  specModel?: string
  registrationNo?: string
  batchNo?: string
  productionBatchNo?: string
  unitPrice?: number
  unit?: string
  qtyChange: number
  amount?: number
  qtyAfter?: number
  oldUnitPrice?: number
  newUnitPrice?: number
  affectedQty?: number
  valueChange?: number
  manufacturerName?: string
  supplierName?: string
  traceCount: number
  sourceBizType?: string
  sourceBizId?: number
  sourceBizNo?: string
  snapshotOrigin: 'captured' | 'legacy_backfill'
  remark?: string
  eventTime: string
}

export interface InventoryEventTraceCode {
  traceCodeId: number
  traceType: string
  linkedQuantity: number
  traceScope?: string
  uniqueCode?: string
  udiCode?: string
  packageLabelNo?: string
  currentStatus?: string
}

export interface InventoryEventDetail extends InventoryEventRow {
  traceCodes: InventoryEventTraceCode[]
}

export interface InventoryTransactionTypeOption {
  code: string
  label: string
  category: 'quantity' | 'valuation'
}

export interface InventoryEventQuery {
  page: number
  size: number
  startTime?: string
  endTime?: string
  transactionTypeCode?: string
  warehouseName?: string
  productName?: string
  deptName?: string
  productCode?: string
  batchNo?: string
  productionBatchNo?: string
  manufacturerName?: string
  supplierName?: string
  sourceBizNo?: string
}
/**
 * 查询库存交易流水记录
 * @param params - 查询参数
 * @returns 库存交易流水列表
 */
export async function fetchInventoryEvents(params: InventoryEventQuery) {
  return getServerPage<PageResult<InventoryEventRow> & { summary?: InventoryEventSummary }>(
    '/inventory/events', { params }
  )
}

export async function fetchInventoryEventDetail(eventNo: string) {
  return getData<InventoryEventDetail>(`/inventory/events/${encodeURIComponent(eventNo)}`)
}

export async function fetchInventoryTransactionTypes() {
  return getData<{ rows: InventoryTransactionTypeOption[] }>('/inventory/events/options/transaction-types')
}

/**
 * 查询库存批次信息
 * @param params - 查询参数
 * @returns 库存批次列表
 */
export async function fetchInventoryBatches(params: Record<string, string>) {
  return getData<PageResult<Record<string, unknown>>>('/inventory/batches', { params })
}

/**
 * 创建盘点记录
 * @param payload - 盘点信息（库房、批次、实际数量、原因）
 * @returns 盘点编号及差异数量
 */
export async function createStocktaking(payload: { warehouseName: string; systemBatchNo: string; actualQty: number; reason: string }) {
  return postData<{ stocktakingNo: string; diffQty: number }>('/inventory/stocktaking', payload)
}

/**
 * 审批盘点记录
 * @param stocktakingNo - 盘点编号
 * @returns 审批后的盘点状态
 */
export async function approveStocktaking(stocktakingNo: string, round: number) {
  return putData<{ stocktakingNo: string; status: string }>(
    `/inventory/stocktaking/${stocktakingNo}/approve?round=${round}`
  )
}

/**
 * 获取盘点记录列表
 * @returns 盘点记录列表
 */
export async function fetchStocktakingList(params: Record<string, string> = {}) {
  return getData<PageResult<Record<string, unknown>>>('/inventory/stocktaking', { params })
}

export function rejectStocktaking(no: string, round: number, reason: string) {
  return putData<{ status: string }>(`/inventory/stocktaking/${no}/reject?round=${round}`, { reason })
}

export function cancelStocktaking(no: string, round: number) {
  return postData<{ status: string }>(`/inventory/stocktaking/${encodeURIComponent(no)}/cancel?round=${round}`)
}

export interface MissingInstance {
  itemId: number
  traceId: number
  code: string
  qty: number
}

export function fetchMissingInstances(no: string) {
  return getData<{rows: MissingInstance[]}>(`/inventory/stocktaking/${no}/missing`)
}

export function revokeStocktakingScan(no: string, scanId: number, round: number, reason: string) {
  return postData<{scanId: number}>(`/inventory/stocktaking/${no}/scans/${scanId}/revoke`, {round, reason})
}

export interface StocktakingScan {
  scanId: number
  operatorId?: number
  scannedAt?: string
  revokedBy?: number
  revokedAt?: string
  revokeReason?: string
  itemId: number
  code: string
  quantity: number
}

export function scanStocktaking(no: string, code: string, round: number) {
  return postData<StocktakingScan & { actualQty: number }>(`/inventory/stocktaking/${no}/scan`, { code, round })
}

export interface StocktakingSheetItem {
  lockMode?: 'dynamic'
  responsibility?: 'hospital' | 'department' | 'supplier' | null
  profitType?: 'unknown' | 'correction' | null
  varianceReason?: string | null
  blind?: boolean
  initialQty?: number
  warehouseId?: number
  priorActualQty?: number
  missingSnapshot?: boolean
  scanMode?: 'manual' | 'high' | 'quota'
  status?: string
  reviewRound?: number
  rejectionReason?: string
  itemId: number
  productCode: string
  productName: string
  specModel: string
  manufacturerName: string
  unit: string
  systemQty?: number
  actualQty: number | null
  diffQty: number | null
}

export interface StocktakingOptions {
  departments: Array<{ deptId: number; deptName: string; deptCode: string }>
  warehouses: Array<{
    warehouseId: number
    warehouseName: string
    warehouseCode: string
    departmentBound: number
    deptId?: number
  }>
}

export function fetchStocktakingOptions() {
  return getData<StocktakingOptions>('/inventory/stocktaking/options')
}

/**
 * 新增盘点表：按所选商品范围（高值/可收费/不可收费/定数包）生成盘点明细。
 */
export async function createStocktakingSheet(payload: {
  lockMode?: 'dynamic'
  blind?: boolean
  requestKey: string
  warehouseId: number
  deptId?: number
  scopes: string[]
  includeZeroStock: boolean
}) {
  return postData<{ stocktakingNo: string; rowCount: number }>('/inventory/stocktaking/sheets', payload)
}

export async function previewStocktakingSheet(payload: {
  blind?: boolean
  warehouseId: number
  deptId?: number
  scopes: string[]
  includeZeroStock: boolean
}) {
  return postData<{ rows: StocktakingSheetItem[] }>('/inventory/stocktaking/sheets/preview', payload)
}

/**
 * 盘点表明细（商品、库存数量、盘点数量；差异 = 盘点 - 库存）。
 */
export async function fetchStocktakingItems(stocktakingNo: string) {
  return getData<{ rows: StocktakingSheetItem[]; scans: StocktakingScan[] }>(`/inventory/stocktaking/${stocktakingNo}/items`)
}

/**
 * 保存盘点数量（写入实盘数量并计算差异）。
 */
export async function updateStocktakingItems(stocktakingNo: string, items: Array<Pick<StocktakingSheetItem, 'itemId' | 'actualQty' | 'responsibility' | 'varianceReason' | 'profitType'>>, action: 'items' | 'submit', round: number) {
  return putData<{ stocktakingNo: string; updatedRows: number }>(
    `/inventory/stocktaking/${stocktakingNo}/${action}`,
    { items, round }
  )
}

/**
 * 创建批量调价申请
 * @param payload - 调价信息（批次、新单价、原因）
 * @returns 调价编号及影响数量
 */
export async function createBatchPriceAdjustment(payload: { systemBatchNo: string; newUnitPrice: number; reason: string }) {
  return postData<{ adjustmentNo: string; affectedQty: number }>(
    '/inventory/batch-price-adjustments',
    payload
  )
}

/**
 * 审批批量调价申请
 * @param adjustmentNo - 调价编号
 * @returns 审批后的调价状态
 */
export async function approveBatchPriceAdjustment(adjustmentNo: string) {
  return putData<{ adjustmentNo: string; status: string }>(
    `/inventory/batch-price-adjustments/${adjustmentNo}/approve`
  )
}

/**
 * 获取批量调价记录列表
 * @returns 调价记录列表
 */
export async function fetchBatchPriceAdjustments(params: Record<string, string> = {}) {
  return getData<PageResult<Record<string, unknown>>>('/inventory/batch-price-adjustments', { params })
}

export type PriceImportLine = { systemBatchNo: string; newUnitPrice: string; reason: string }
export type PricePreviewLine = PriceImportLine & { oldUnitPrice: string; affectedQty: number }

export function previewPriceDrafts(lines: PriceImportLine[]) {
  return postData<PricePreviewLine[]>('/inventory/batch-price-adjustments/preview', lines)
}

export function importPriceDrafts(lines: PricePreviewLine[]) {
  return postData<{ adjustmentNo: string }[]>('/inventory/batch-price-adjustments/import', lines)
}
