import type { Account, WithPassword } from './accounts'
import { platformHttp } from './http'
import type { components } from './types.gen'

// 平台后台：公司、公司管理员与公司的好生意连接（多租户方案 9.1）。只带平台的 token
type S = components['schemas']
export type Tenant = S['TenantSummary']
export type CreatedTenant = S['CreatedTenant']
export type Chanjet = S['ChanjetView']
export type ChanjetForm = S['ChanjetForm']
export type ChanjetState = NonNullable<Chanjet['state']>

/** 好生意连接的状态：列表一格、详情标题旁都用这几个字（FAKE 用模拟好生意，什么都不缺） */
export const chanjetText: Record<ChanjetState, string> = { FAKE: '模拟', FILLED: '已填', MISSING: '未填' }

const T = '/platform/tenants'

export const listTenants = () => platformHttp.get<Tenant[]>(T)
export const createTenant = (name: string, admin: { name: string; phone: string; password: string }) =>
  platformHttp.post<CreatedTenant>(T, { name, admin })
export const renameTenant = (id: number, name: string) => platformHttp.put<Tenant>(`${T}/${id}`, { name })
export const setTenantEnabled = (id: number, enabled: boolean) => platformHttp.put<Tenant>(`${T}/${id}/enabled`, { enabled })

export const getChanjet = (id: number) => platformHttp.get<Chanjet>(`${T}/${id}/chanjet`)
/** 密钥类不带的不改、带空串的清掉 */
export const saveChanjet = (id: number, form: ChanjetForm) => platformHttp.put<Chanjet>(`${T}/${id}/chanjet`, form)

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
