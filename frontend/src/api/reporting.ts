import { getData, http, postData } from './http'

type Choice = { id: number; name: string }
export interface Performance {
  id: number
  supplierName: string
  period: string
  score: number
  explanation: string
  audience: 'internal' | 'supplier'
  recipient?: string
  state: 'pending' | 'published' | 'rejected'
  appealEnabled: boolean
  appealText?: string
  canReview: boolean
}
export type PerformanceList = {
  rows: Performance[]; suppliers: Choice[]; recipients: Choice[]; staff: boolean; write: boolean
}
export function performances() {
  return getData<PerformanceList>('/supplier-performance')
}
export function changePerformance(action: 'draft' | 'review' | 'appeal', body: object) {
  return postData<boolean>('/supplier-performance/' + action, body)
}
const path = (code: string) => '/report-center/' + code + '/subscriptions'
export type Subscription = { enabled: boolean; ready: boolean; generatedOn?: string }
export function subscription(code: string) {
  return getData<Subscription>(path(code))
}
export function subscribe(code: string, enabled: boolean) {
  return postData<boolean>(path(code), { enabled })
}
export function generate(code: string) {
  return postData<boolean>(path(code) + '/generate', {}, { timeout: 120000 })
}
export async function download(code: string) {
  const response = await http.get<Blob>(path(code) + '/download', { responseType: 'blob' })
  if (response.data.type.includes('json')) throw new Error('无可下载文件或权限已变更，请重新生成')
  return response.data
}
