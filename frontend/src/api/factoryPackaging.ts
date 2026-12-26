import { getData, postData } from './http'

export interface FactoryLevel {
  unit: string
  factor: number
  barcodes: string[]
}
export interface FactoryPackaging {
  versionId: number
  versionNo: number
  allowPartial: boolean
  levels: Array<FactoryLevel & { baseQty: number }>
}
export interface FactoryVersion extends FactoryPackaging {
  deptCode: string
  deptName: string
  active: boolean
  createdAt: string
  reason: string
  unit: string
  unitPrice: number
}
export interface FactoryData {
  unit: string
  unitPrice: number
  departments: Array<{ deptCode: string; deptName: string }>
  versions: FactoryVersion[]
}
export interface FactoryConversion {
  quantity: number
  unit: string
  packageUnit: string
  baseQty: number
  amount: number
  unitPrice: number
  versionNo: number
  deptCode: string
}
function endpoint(code: string) {
  return '/master-data/hospital-products/' + encodeURIComponent(code) + '/packaging'
}
export const getFactoryData = (code: string) => getData<FactoryData>(endpoint(code))
export const publishFactoryData = (code: string, body: {
  deptCode: string; expectedVersion: number; reason: string; allowPartial: boolean; levels: FactoryLevel[]
}) => postData<unknown>(endpoint(code), body)
export const convertFactory = (code: string, params: {
  deptCode: string; barcode: string; quantity?: number; versionId?: number
}) => getData<FactoryConversion>(endpoint(code) + '/convert', { params })
