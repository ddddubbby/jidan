import { router } from '../router'
import { sides, type SideName } from './auth'

// 后端统一错误格式（开发规格 5.2）：{ code, message }；conflicts 只有 RULE_CONFLICT 带
export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
    public body?: Record<string, unknown>,
  ) {
    super(message)
  }
}

type Query = Record<string, string | number | boolean | undefined | null>

// 后端来源（不带 /api）：空 = 同源相对路径；auto = 跟随页面主机 + 8001；
// 其它值 = 完整 origin（协议+主机+端口）。用 auto 时本机打开就是 localhost，别人用 IP/域名打开就是对应主机
export const API_BASE = (() => {
  const configured = ((import.meta.env.VITE_API_BASE as string | undefined) ?? '').replace(/\/+$/, '')
  return configured === 'auto' ? `${location.protocol}//${location.hostname}:8001` : configured
})()

// 请求属于哪一边（多租户方案 9.2）：带哪份 token，被判登录失效时清哪份、回哪个登录页；租户 Web 与平台后台互不影响。
// sides 在请求时才取：这里与 auth、router 互相引用，模块加载时谁都不能用对方的值
async function request<T>(name: SideName, method: string, path: string, body?: unknown, query?: Query): Promise<T> {
  const side = sides[name]
  const session = side.session()
  const qs = new URLSearchParams()
  for (const [k, v] of Object.entries(query ?? {})) if (v != null && v !== '') qs.set(k, String(v))
  const url = API_BASE + '/api' + path + (qs.size ? '?' + qs : '')

  const token = session.token
  const headers: Record<string, string> = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (token) headers.Authorization = 'Bearer ' + token

  let res: Response
  try {
    res = await fetch(url, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  } catch {
    throw new ApiError(0, 'NETWORK', '连不上服务器，检查网络后重试')
  }

  const text = await res.text()
  const data = text ? safeJson(text) : undefined
  if (res.ok) return data as T

  const err = (data ?? {}) as { code?: string; message?: string }
  const code = err.code ?? 'INTERNAL'
  // 登录失效：清掉本地登录并回登录页（登录接口自己的 401 是 BAD_CREDENTIALS，不会走到这里）。
  // 只认带着当前这份登录发出的请求：退回登录页后原页面还在发的请求（没带 token 或带着已清掉的 token）也回 401，
  // 由它们改原话会盖掉登录页上那一句，而且留到重新登录再退出时才显示出来
  if (res.status === 401 && code === 'UNAUTHENTICATED' && token && token === session.token) {
    session.clear()
    // 退回登录页时说明是哪个请求被拒，否则看起来像“点登录没反应”
    session.notice = `${err.message ?? '登录已失效'}（${method} /api${path} 返回 401）`
    const here = router.currentRoute.value
    if (here.path !== side.login) await router.replace({ path: side.login, query: { redirect: here.fullPath } })
  }
  throw new ApiError(res.status, code, err.message ?? '系统出错，稍后重试', data as Record<string, unknown>)
}

function safeJson(text: string): unknown {
  try {
    return JSON.parse(text)
  } catch {
    return undefined
  }
}

function client(name: SideName) {
  return {
    get: <T>(path: string, query?: Query) => request<T>(name, 'GET', path, undefined, query),
    post: <T>(path: string, body?: unknown) => request<T>(name, 'POST', path, body ?? {}),
    put: <T>(path: string, body?: unknown) => request<T>(name, 'PUT', path, body ?? {}),
  }
}

export const http = client('tenant')
/** 平台后台的请求：带平台的 token，路径照写 /platform/… */
export const platformHttp = client('platform')

/**
 * 给人看的错误文字：ApiError 的 message 本来就是中文。
 * 登录失效（401 UNAUTHENTICATED）时已退回登录页并在那里显示原话，这里给空串，原页面不再报一遍（toast 收到空串不显示）
 */
export const errorText = (e: unknown) =>
  e instanceof ApiError && e.status === 401 && e.code === 'UNAUTHENTICATED' ? '' : e instanceof Error ? e.message : '系统出错，稍后重试'
