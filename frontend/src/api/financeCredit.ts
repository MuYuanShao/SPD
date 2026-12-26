import { getData, postData, putData, type PageResult } from './http'

export interface FinanceCredit {
  id: number
  settlementItemId: number
  settlementNo: string
  productName: string
  supplierName: string
  quantity: number
  unitPrice: number
  amount: number
  reason: string
  applicantId: number
  applicantName: string
  createdAt: string
  status: 'pending' | 'approved' | 'rejected'
  creditNo?: string
  reviewerName?: string
  reviewReason?: string
}

const path = '/operational-closure/settlements/finance-credits'
export function fetchCredits(page: number, size: number) {
  return getData<PageResult<FinanceCredit>>(path, { params: { page, size } })
}
export function requestCredit(settlementItemId: number, quantity: string, reason: string) {
  return postData<boolean>(path, { settlementItemId, quantity, reason }, { freeTextFields: ['reason'] })
}
export function reviewCredit(id: number, approve: boolean, reason: string) {
  return putData<boolean>(path + '/' + id + '/review', { approve, reason }, { freeTextFields: ['reason'] })
}
