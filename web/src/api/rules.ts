import { ApiError, http } from './http'
import type { components } from './types.gen'

// 定价规则相关接口（开发规格 5.2；P1-5 的细节见附录 E）
type S = components['schemas']
export type Kind = 'BUY' | 'SELL'
// 生成类型的字段全是可选的，这里收紧成后端实际一定会给的样子。
// 规则不绑农户或客户，建单时按名称选；一条规则打包了商品、规格、包装箱（皮重）与每箱损耗调整（附录 E R-1 行）。
export interface RuleView {
  id: number; name: string; kind: Kind; productId: number; productName: string; specId: number; specName: string
  stdNetJin: number; tareBoxId: number | null; tareName: string | null; tareJin: number | null
  /** 每箱损耗调整（斤），正数加、负数减 */
  lossJin: number
  coef: number; enabled: boolean
  /** 今日这个规格的基准价，没录为 null */
  basePrice: number | null
  /** 今日单独改过的行情价，没改过为 null（跟随基准价） */
  ownPrice: number | null
  /** 今日为各规格单独改过的行情价（规格 id → 价），含现在这个规格；规则抽屉换规格时按它显示 */
  ownPriceBySpec: Record<number, number>
}
export interface Spec { id: number; name: string; enabled: boolean }
export interface ArchiveRow { id: number; hsCode?: string; name: string; phones?: string[] }
export type RuleCreate = S['RuleCreate']
export type RulePatch = S['RulePatch']

export interface RuleQuery { kind?: Kind; productId?: number; specId?: number; enabled?: boolean; q?: string }

/** RULE_CONFLICT 响应里的冲突项：与要保存的规则重名的那一条 */
export interface Conflict { ruleId: number; ruleName: string }

export const listRules = (query: RuleQuery = {}) => http.get<RuleView[]>('/rules', { ...query })
export const createRule = (body: RuleCreate) => http.post<RuleView>('/rules', body)
export const updateRule = (id: number, body: RulePatch) => http.put<RuleView>('/rules/' + id, body)
/** 单独改规则今日的行情价；null 改回跟随基准价 */
export const setRulePrice = (id: number, price: number | null) =>
  http.put<S['RuleDayPrice']>('/rules/' + id + '/price', { price })
export const listSpecs = () => http.get<Spec[]>('/specs')
/** 商品、农户（vendors）、客户（customers）的档案检索；农户的 q 也匹配手机号 */
export const searchArchive = (type: 'products' | 'vendors' | 'customers', q = '', pageSize = 100) =>
  http.get<{ items?: ArchiveRow[] }>('/archive/' + type, { q, pageSize }).then((r) => r.items ?? [])

/** 从 409 响应里取冲突项；不是 RULE_CONFLICT 返回 null */
export function conflictsOf(e: unknown): Conflict[] | null {
  if (!(e instanceof ApiError) || e.code !== 'RULE_CONFLICT') return null
  const list = (e.body as { conflicts?: Conflict[] } | undefined)?.conflicts
  return Array.isArray(list) ? list : []
}

export const kindText = (k: string) => (k === 'BUY' ? '收购' : '发货')
/** 规则今日的行情价：单独改过的优先，没改过跟随基准价；都没有为 null */
export const marketPrice = (r: RuleView) => r.ownPrice ?? r.basePrice
type M0Source = S['Result']['basePriceSource'] | null
/**
 * 计价结果里的 M0（basePrice）叫什么：跟随基准价是“基准”，规则单独改过是“规则行情”；
 * 审核后的单只冻结了数、没记来源，写“行情”
 */
export const m0Name = (source?: M0Source) => (source === 'RULE' ? '规则行情' : source === 'BASE' ? '基准' : '行情')
/** 算式里的 M0 一项：基准 180、规则行情 190；unit 写在数后 */
export const m0Text = (price: string, source?: M0Source, unit = '') => `${m0Name(source)} ${price}${unit}`
export const fmtPhone = (p: string) => (/^\d{11}$/.test(p) ? `${p.slice(0, 3)} ${p.slice(3, 7)} ${p.slice(7)}` : p)
/** 每箱损耗调整的数（只用于显示）：+0.5、−1、0 */
export const lossNum = (v: number | null | undefined) => (!v ? '0' : `${v > 0 ? '+' : '−'}${Math.abs(v)}`)
/** 每箱损耗调整的写法：+0.5 斤、−1 斤、0 写 0 斤 */
export const lossText = (v: number | null | undefined) => `${lossNum(v)} 斤`
/** 一句话写清规则打包了什么：粉蛋 360枚/箱，2号包装箱 4 斤，每箱损耗 −1 斤 */
export const packText = (r: RuleView) =>
  `${r.productName} ${r.specName}${r.tareName ? `，${r.tareName} ${r.tareJin} 斤` : ''}${r.lossJin ? `，每箱损耗 ${lossText(r.lossJin)}` : ''}`
