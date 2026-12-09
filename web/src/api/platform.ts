import type { Account, WithPassword } from './accounts'
import { platformHttp } from './http'
import type { components } from './types.gen'

// 平台后台：公司与公司管理员（多租户方案 9.1）。只带平台的 token
type S = components['schemas']
export type Tenant = S['TenantSummary']
export type CreatedTenant = S['CreatedTenant']

const T = '/platform/tenants'

export const listTenants = () => platformHttp.get<Tenant[]>(T)
export const createTenant = (name: string, admin: { name: string; phone: string; password: string }) =>
  platformHttp.post<CreatedTenant>(T, { name, admin })
export const renameTenant = (id: number, name: string) => platformHttp.put<Tenant>(`${T}/${id}`, { name })
export const setTenantEnabled = (id: number, enabled: boolean) => platformHttp.put<Tenant>(`${T}/${id}/enabled`, { enabled })

/** 某家公司的管理员：与租户 Web 管磅秤员同一组操作（AccountsPanel） */
export const adminsOf = (id: number) => ({
  list: () => platformHttp.get<Account[]>(`${T}/${id}/admins`),
  create: (name: string, phone: string, password: string) =>
    platformHttp.post<WithPassword>(`${T}/${id}/admins`, { name, phone, password }),
  reset: (adminId: number, password: string) =>
    platformHttp.post<WithPassword>(`${T}/${id}/admins/${adminId}/reset-password`, { password }),
  setEnabled: (adminId: number, enabled: boolean) =>
    platformHttp.put<Account>(`${T}/${id}/admins/${adminId}/enabled`, { enabled }),
})
