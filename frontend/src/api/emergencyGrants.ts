import { getData, postData } from './http'

export interface EmergencyGrant {
  grantId: number
  userId: number
  requesterName: string
  username: string
  roleName: string
  status: 'pending' | 'active' | 'rejected' | 'revoked' | 'expired'
  requesterId: number
  minutes: number
  reason: string
  expiresAt?: string
}

export interface GrantRegister {
  grants: EmergencyGrant[]
  users: Array<{ userId: number; username: string }>
  roles: Array<{ roleId: number; roleName: string; duty: 'system' | 'business' | 'audit' }>
  conflicts: Array<{ userId: number; username: string; roleNames: string | string[] }>
}

const url = '/users/emergency-grants'
export const fetchGrantRegister = () => getData<GrantRegister>(url)
export const requestEmergencyGrant = (payload: { userId: number; roleId: number; minutes: number; reason: string }) =>
  postData<GrantRegister>(url, payload, { freeTextFields: ['reason'] })
export const decideEmergencyGrant = (id: number, action: 'approve' | 'reject' | 'revoke') =>
  postData<GrantRegister>(`${url}/${id}/${action}`)
