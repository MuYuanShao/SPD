import { getData, postData } from './http'

const path = (exchange: boolean) => exchange ? '/stock-returns/free-exchanges' : '/master-data/warehouses/peer-transfers'
export interface PeerStockData {
  sites: Array<{id: number; name: string; campus: string; tier: number; org: string; dept: number | null}>
  rows: Record<string, unknown>[]
}
export const peerOptions = (exchange: boolean) => getData<PeerStockData>(path(exchange))
export const postPeerStock = (exchange: boolean, payload: object) => postData<number>(path(exchange), payload)
