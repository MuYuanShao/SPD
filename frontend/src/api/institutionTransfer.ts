import { getData, postData, putData } from './http'

const path = '/master-data/warehouses/institution-transfers'
type Site = { id: number; name: string; org: string; campus?: string }
export interface TransferData {
  userId: number
  admin: boolean
  campuses?: Site[]
  warehouses?: Site[]
  rows: Record<string, unknown>[]
}
export const transferData = () => getData<TransferData>(path)
export const bindInstitution = (id: number, code: string) => putData<boolean>(path + '/campuses/' + id, { code })
export const authorizeTransfer = (body: object) => postData<number>(path, body)
export const transferDecision = (id: number, action: string) => putData<boolean>(path + '/' + id + '/' + action, {})
