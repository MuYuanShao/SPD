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
  packageUnit?: string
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
export function allocatePicking(lines: WaveLine[], codes: string[], quantity?: number) {
  const { sourceWarehouseId, productCode, itemType } = lines[0]
  return postData<{ quantity: number; allocations: Array<{itemId:number; requisitionNo:string; deliveryNo:string; quantity:number}> }>(
    path + '/allocate', { sourceWarehouseId, productCode, itemType, codes, quantity,
      lines: lines.map(({ itemId, remainingQty, waveNo }) => ({ itemId, remainingQty, waveNo })) })
}
export function getWaves() { return getData<PickingWaves>(path) }
export function bindTask(taskNo: string, sourceWarehouseId: number) {
  return postData<PickingWaves>(path + '/bind', { taskNo, sourceWarehouseId })
}
export function changeWave(action: 'create' | 'claim' | 'release', itemIds: number[]) {
  return postData<PickingWaves>(path + '/' + action, { itemIds })
}
