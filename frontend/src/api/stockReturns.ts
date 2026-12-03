import { getServerPage, getData, postData, putData, type PageResult } from './http'

export interface ReturnWarehouse { id: number; name: string; type?: string; campus: string }
export interface ReturnCandidate {
  id: number; code: string; batchNo: string; productCode: string; productName: string
  availableQuantity: number; packageQuantity?: number
  specModel?: string | null; registrationNo?: string | null; manufacturerName?: string | null
  unit?: string | null; unitPrice?: number | null
  /** 来源库房（与筛选条件「来源库房」一一对应） */
  sourceWarehouse?: string | null
  /** 接收中心库（与筛选条件「接收中心库」一一对应；供应商退货时为空） */
  destinationWarehouse?: string | null
  /** 库存来源供应商（与筛选条件「退货供应商」一一对应） */
  supplierName?: string | null
  /** 库存类型：batch / trace / package（与筛选条件「库存类型」一一对应） */
  selectionType?: 'batch' | 'trace' | 'package'
}
export interface ReturnRecord {
  returnNo: string; kind: 'department' | 'supplier'; status: string; reason: string; quantity: number
  sourceWarehouse: string; destinationWarehouse?: string; supplierName?: string; createTime: string; confirmTime?: string
}
export type ReturnSelection = 'batch' | 'trace' | 'package'
export type ReturnRequest = {
  kind: 'department' | 'supplier'; sourceWarehouseId: number; destinationWarehouseId?: number
  supplierId?: number; selectionType: ReturnSelection; reason: string; items: Array<{ id: number; quantity: number }>
  requestKey: string
}

/**
 * 可退库存查询参数（与后端 /stock-returns/candidates 一一对应）。
 * ---------------------------------------------------------------------
 * 每个筛选条件都对应候选表的一列语义：
 *   kind                  —— 退货类型：department（二级库退回中心库）/ supplier（退回供应商）
 *   warehouseId           —— 来源库房：候选行所在库房
 *   destinationWarehouseId—— 接收中心库：department 时限定「商品可调拨到该中心库」
 *   supplierId            —— 退货供应商：supplier 时限定「库存确实来自该供应商」
 *   type                  —— 库存类型：batch / trace / package
 *   batchNo               —— 批号：系统批号或生产批号
 *   keyword               —— 关键词：商品编码 / 商品名称 / 库存码
 */
export interface ReturnCandidateQuery {
  kind: 'department' | 'supplier'
  warehouseId: number
  destinationWarehouseId?: number
  supplierId?: number
  type: ReturnSelection
  batchNo?: string
  keyword?: string
}

export const fetchStockReturnOptions = () => getData<{
  warehouses: ReturnWarehouse[]; centers: ReturnWarehouse[]; suppliers: Array<{ id: number; name: string }>
}>('/stock-returns/options')
export const fetchStockReturnCandidates = (params: ReturnCandidateQuery) =>
  getData<ReturnCandidate[]>('/stock-returns/candidates', {
    params: {
      kind: params.kind,
      warehouseId: params.warehouseId,
      type: params.type,
      destinationWarehouseId: params.destinationWarehouseId,
      supplierId: params.supplierId,
      batchNo: params.batchNo ?? '',
      keyword: params.keyword ?? ''
    }
  })
export const fetchStockReturns = () => getData<ReturnRecord[]>('/stock-returns')
export const fetchWarehouseReturnQueue = async (params: { page: number; size: number }) =>
  getServerPage<PageResult<ReturnRecord>>('/stock-returns/picking-queue/page', { params })
export const submitStockReturn = (request: ReturnRequest) =>
  postData<{ returnNo: string; status: string }>('/stock-returns', request, { freeTextFields: ['reason'] })
export const confirmWarehouseReturn = (no: string) =>
  putData<{ returnNo: string; status: string }>(`/stock-returns/${encodeURIComponent(no)}/warehouse-confirm`)
export const cancelWarehouseReturn = (no: string) =>
  putData<{ returnNo: string; status: string }>(`/stock-returns/${encodeURIComponent(no)}/cancel`)
