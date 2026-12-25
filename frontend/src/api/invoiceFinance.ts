import { getData, postData } from './http'

export type PostingStrategy = 'consumption' | 'estimate' | 'invoice'
export type FinanceAction = 'due-date' | 'configure' | 'post' | 'pay' | 'close' | 'request-reopen' | 'approve-reopen' | 'reject-reopen' | 'finance-close'
export interface FinanceCommand {
  period: string
  strategy?: PostingStrategy
  invoiceNo?: string
  amount?: number
  reference?: string
  reason?: string
}
export interface InvoiceFinance {
  period: string
  strategy: PostingStrategy
  status: 'open' | 'closed' | 'pending_reopen' | 'finance_closed'
  reason?: string
  requesterId?: number
  canReview: boolean
  dueInvoices: Array<{ invoiceNo: string; supplierName: string; period: string; dueDate: string; unpaid: number }>
  invoices: Array<{ dueDate?: string; invoiceNo: string; supplierName: string; amount: number; paid: number }>
  entries: Array<{ kind: PostingStrategy | 'offset'; sourceNo: string; amount: number; createTime: string }>
  payments: Array<{ invoiceNo: string; reference: string; amount: number; createTime: string }>
}

export function fetchInvoiceFinance(period: string) {
  return getData<InvoiceFinance>('/invoices/finance', { params: { period } })
}

export function applyInvoiceFinance(action: FinanceAction, payload: FinanceCommand) {
  return postData<InvoiceFinance>(`/invoices/finance/${action}`, payload, { freeTextFields: ['reason', 'reference'] })
}
