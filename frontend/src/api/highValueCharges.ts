import { getData, getServerPage, postData, type PageResult } from './http'

/** Fields projected by the charge-detail read model; amounts are never recomputed in the UI. */
export interface HighValueChargeDetail {
  chargeKind?: string
  bizNo: string
  sourceSystem?: string
  status?: string
  refundTestEnabled?: boolean
  externalChargeNo?: string | null
  deptName?: string | null
  patientDept?: string
  orderingDept?: string
  executingDept?: string
  actualDept?: string
  costDept?: string
  costPending?: boolean
  deductionWarehouse?: string
  patientNo?: string | null
  patientName?: string | null
  productCode?: string | null
  productName?: string | null
  specModel?: string | null
  unit?: string | null
  supplierName?: string | null
  manufacturerName?: string | null
  registrationNo?: string | null
  registrationExpireDate?: string | null
  uniqueCode?: string | null
  udiCode?: string | null
  chargeQuantity: number | null
  unitPrice: number | null
  recordedUnitPrice?: number | null
  unitPriceSource?: 'recorded' | 'zero' | 'derived' | 'unavailable'
  chargeAmount: number | null
  chargeTime?: string | null
  createTime?: string | null
}

export function chargeLoose(consumptionNo: string, patientNo: string) {
  return postData<{chargeNo: string; amount: number}>('/operational-closure/high-value/low-value-internal', { consumptionNo, patientNo })
}

export interface ChargeDetailFilters {
  sourceSystem?: string
  chargeStatus?: string
  chargeKind?: string
  patientNo: string
  patientName: string
  productCode: string
  productName: string
  dateFrom: string
  dateTo: string
  uid: string
  udi: string
  supplierName: string
  manufacturerName: string
  registrationNo: string
}

export function fetchHighValueCharges(params: ChargeDetailFilters & { page: number; size: number }, signal?: AbortSignal) {
  return getServerPage<PageResult<HighValueChargeDetail>>('/operational-closure/lists/high-value', { params, signal })
}

export function refundTestCharge(chargeNo: string) {
  return postData<{ status: 'refunded'; idempotent: boolean }>('/operational-closure/high-value/refund-test', { chargeNo })
}

export function refundTestCharges(chargeNos: string[]) {
  return postData<{ total: number; restored: number; replayed: number }>(
    '/operational-closure/high-value/refund-test/batch', { chargeNos }
  )
}

export function lowValueRefund(action: 'check' | 'bind' | 'refund', externalChargeNo: string, consumptionNo: string, refund?: {refundNo:string; items:{itemId:number;quantity:number}[]}) {
  return postData<{status: 'unbound'|'bound'|'refunded'; warehouseName:string; batchNo:string; productName:string; quantity:number; remainingQuantity:number; items?:{itemId:number;batchNo:string;remainingQuantity:number}[]}>(
    '/operational-closure/high-value/low-value-refunds/' + action, {externalChargeNo, consumptionNo,...refund})
}

export interface Capture {
  requestKey:string
  version:number
  patientNo:string
  patientHint?:string
  uniqueCode:string
  udiCode:string
  state?:string
}
const capturePath='/operational-closure/high-value/captures'
export const pendingCaptures=()=>getData<Capture[]>(capturePath)
export const internalEnabled=()=>getData<boolean>(capturePath+'/internal')
export const saveCapture=(input:Capture,submit:boolean,internal=false)=>postData<{state:string;chargeNo?:string;amount?:number}>(internal?capturePath+'/internal':capturePath,{
  requestKey:input.requestKey,version:input.version,patientNo:input.patientNo,uniqueCode:input.uniqueCode,udiCode:input.udiCode,submit
})
