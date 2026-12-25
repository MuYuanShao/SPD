import { getData, http, type ApiResponse, type PageResult } from './http'

export interface StaffProfile {
  staffId?: number
  staffNo: string
  staffName: string
  deptId?: number
  deptName?: string
  jobTitle: string
  username?: string
  version: number
}

export function fetchStaffProfiles(keyword: string, page: number, size: number) {
  return getData<PageResult<StaffProfile>>('/users/staff', { params: { keyword, page, size } })
}

export async function saveStaffProfile(profile: StaffProfile) {
  const { staffId, staffNo, staffName, deptId, jobTitle, username, version } = profile
  const input = { staffNo, staffName, deptId, jobTitle, username, version }
  if (staffId) return http.put<ApiResponse<number>>(`/users/staff/${staffId}`, input)
  return http.post<ApiResponse<number>>('/users/staff', input)
}
