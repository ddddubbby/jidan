import type { RouteLocationNormalizedGeneric } from 'vue-router'
import { usePlatformSession, useSession } from '../stores/session'
import { http, platformHttp } from './http'
import type { LoginResult } from './types'
import type { components } from './types.gen'

type PlatformLoginResult = components['schemas']['PlatformLoginResult']

// 两边各自的登录（多租户方案 9.2）：哪份登录、登录页、首页、进门先问的 me、登录页上的副标题。
// 路由 meta.side 为 'platform' 的页属于平台后台，其余属于租户 Web。
// 这里与 http、router 互相引用：http、platformHttp 只在函数里用，模块加载时不碰
export const sides = {
  tenant: {
    session: useSession,
    login: '/login',
    home: '/',
    label: '管理端',
    signIn: (phone: string, password: string): Promise<LoginResult> =>
      http.post<LoginResult>('/auth/login', { phone, password, client: 'WEB' }),
    me: () => http.get('/auth/me'),
  },
  platform: {
    session: usePlatformSession,
    login: '/platform/login',
    home: '/platform',
    label: '平台后台',
    signIn: (phone: string, password: string): Promise<PlatformLoginResult> =>
      platformHttp.post<PlatformLoginResult>('/platform/auth/login', { phone, password }),
    me: () => platformHttp.get('/platform/auth/me'),
  },
}

export type SideName = keyof typeof sides
export const sideName = (route: Pick<RouteLocationNormalizedGeneric, 'meta'>): SideName =>
  route.meta.side === 'platform' ? 'platform' : 'tenant'
export const sideOf = (route: Pick<RouteLocationNormalizedGeneric, 'meta'>) => sides[sideName(route)]
