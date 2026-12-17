import { getServerPage, postData, putData } from './http'

import { insuranceFields } from '../config/insuranceFields'
export { insuranceFields, dictionaryKeys } from '../config/insuranceFields'
export type InsuranceValues = Record<string, string | null>
export type InsuranceRow = Record<typeof insuranceFields[number]['key'], string> & {
  enabled: number
  change_kind: string
}
export interface DictionaryPage {
  rows: InsuranceRow[]
  total: number
  batch: number
  before?: InsuranceRow[]
  summary?: Array<{ kind: string; amount: number }>
}
export interface DictionaryBatch {
  id: number
  source: string
  maintained: string
  fileHash: string
  baseId: number
  importer: string
  importedAt: string
  duplicates: number
  conflicts: number
  referenceOnly: number
  publishedAt?: string
  publisher?: string
}

const base = '/system/field-options/insurance'

export function lookupInsurance(level: number, prefix: string, keyword = '', page = 1, version?: number, trial?: number) {
  return getServerPage<DictionaryPage>(trial ? base + '/batches/' + trial + '/trial' : base + '/options', { params: { level, prefix, keyword, page, version } })
}
export function insuranceBatches() {
  return getServerPage<{ active: number; trialAllowed: boolean; rows: DictionaryBatch[] }>(base + '/batches')
}
export function previewInsurance(id: number, kind: string, keyword: string, page: number) {
  return getServerPage<DictionaryPage>(base + '/batches/' + id, { params: { kind, keyword, page } })
}
export function stageInsurance(data: FormData) {
  return postData<{ id: number; existing: boolean }>(base + '/batches', data, { multipart: true, uploadTimeout: 120000 })
}
export function activateInsurance(id: number, expected: number, rollback: boolean, review: string) {
  return putData(base + '/batches/' + id + '/activate', { expected, rollback, review }, { freeTextFields: ['review'] })
}

export interface SyncSettings {
  enabled: boolean
  folder: string
  frequency: string
  runTime: string
  notifyAdmin: boolean
}
export interface SyncResult { outcome: string; detail: string; batchId?: number }
interface SyncLog extends SyncResult {
  id: number
  executedAt: string
  triggerType: string
  operatorName: string
  fileName: string
}
export function getInsuranceSync(page = 1) {
  return getServerPage<{ config: SyncSettings; root: string; total: number; rows: SyncLog[] }>(
    base + '/sync', { params: { page } })
}
export function saveInsuranceSync(settings: SyncSettings) {
  return putData(base + '/sync', settings)
}
export function runInsuranceSync() {
  return postData<SyncResult>(base + '/sync/run', {}, { timeout: 120000 })
}
