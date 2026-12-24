import { getData, postData } from './http'

export interface WaveLine {
  itemId: number
  waveNo?: string
  taskNo?: string
  requisitionNo: string
  sourceWarehouseName: string
  sourceWarehouseId: number
  itemType: string
  templateId?: number
  templateVersion?: number
  packageQuantity?: number
  deptName: string
  productCode: string
  productName: string
  remainingQty: number
  claimant?: string
  mine?: number | boolean
}
export interface PickingWaves {
  lines: WaveLine[]
  tasks: Array<Pick<WaveLine, 'deptName' | 'productCode' | 'productName' | 'remainingQty'> & { taskNo: string; warehouseName: string }>
  sources: Array<{ id: number; name: string }>
}
const path = '/operational-closure/picking/waves'
export function getWaves() { return getData<PickingWaves>(path) }
export function bindTask(taskNo: string, sourceWarehouseId: number) {
  return postData<PickingWaves>(path + '/bind', { taskNo, sourceWarehouseId })
}
export function changeWave(action: 'create' | 'claim' | 'release', itemIds: number[]) {
  return postData<PickingWaves>(path + '/' + action, { itemIds })
}
