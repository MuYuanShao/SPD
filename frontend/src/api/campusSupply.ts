import { getData, postData, putData } from './http'

const path = '/master-data/warehouses/supply-grants'
export type SupplyScope = 'campus' | 'department' | 'warehouse'

interface Option { id: number; name: string }
export interface SupplyOptions {
  sources: (Option & { code: string; campusId: number; campus: string })[]
  campuses: Option[]
  departments: (Option & { code: string; campusId: number })[]
  warehouses: (Option & { code: string; deptId: number })[]
}

export interface SupplyGrant {
  id: number
  sourceCampus: string
  sourceCode: string
  sourceName: string
  targetCampus: string
  scope: SupplyScope
  department: string | null
  warehouse: string | null
  validFrom: string
  validUntil: string
  approvalRef: string
  state: string
}

export const supplyOptions = () => getData<SupplyOptions>(path + '/options')
export const supplyGrants = (page: number, size: number) =>
  getData<{ rows: SupplyGrant[]; total: number }>(path, { params: { page, size } })
export const authorizeSupply = (payload: {
  sourceWarehouseId: number
  sourceCampusId: number
  targetCampusId: number
  scope: SupplyScope
  targetDeptId: number | null
  targetWarehouseId: number | null
  validFrom: string
  validUntil: string
  approvalRef: string
}) => postData<{ grantId: number }>(path, payload)
export const revokeSupply = (id: number) => putData(path + '/' + id + '/revoke')
