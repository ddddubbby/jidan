<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getPrices, savePrice } from '../../api/basics'
import { errorText } from '../../api/http'
import { pendingBySpec } from '../../api/orders'
import { useMeta } from '../../stores/meta'
import { dot, shiftDay, today } from '../../ui/date'
import Num from '../../ui/Num.vue'
import { toast } from '../../ui/toast'

// 每日基准价（WEB-04，原型 pagePrices）：回车或离开输入框即保存该行，回车后跳到下一个空格。
// 从单据、新建单跳来时带 back（回去的站内路径）与 backLabel，顶上给一个“回到…”；带 spec 时直接停在那一格。
// 基准价是同规格所有规则当天的行情价：保存后在这一行写明刷新到几条规则，单独改过的规则同时复位（0.2.2-1.2）。
interface Row {
  specId: number
  name: string
  stdNetJin: number
  prev: number | null // 前一天的价
  price: number | null // 已保存的价
  draft: string
  saved: boolean // 本次打开页面后保存过
  refreshed: string // 保存后写在状态列：有几条规则的单独行情价改回跟随基准价
  err: string
  sending: string // 正在保存的那个值，防止回车与离开输入框各存一次
}

const route = useRoute()
const router = useRouter()
const meta = useMeta()

const date = computed(() => (/^\d{4}-\d{2}-\d{2}$/.test(String(route.query.date)) ? String(route.query.date) : today()))
const isToday = computed(() => date.value >= today())
const rows = ref<Row[]>([])
const loading = ref(true)
const loadErr = ref('')
const waiting = ref<Record<string, number>>({}) // 规格名 → 这一天收购、等着这个价的待审核单张数
const inputs = ref<Record<number, HTMLInputElement | null>>({})

// 只认站内路径，免得被带到别的网站
const back = computed(() => {
  const b = String(route.query.back ?? '')
  return b.startsWith('/') && !b.startsWith('//') ? { path: b, label: String(route.query.backLabel ?? '上一页') } : null
})

const missing = computed(() => rows.value.filter((r) => r.price == null))
// 状态后面那句补充（只用于显示）：录了价写保存后复位了几条规则，没录写有几张待审核在等
const noteOf = (r: Row) => (r.price != null ? r.refreshed : waiting.value[r.name] ? `${waiting.value[r.name]} 张待审核在等` : '')
const canCopy = computed(() => missing.value.some((r) => r.prev != null))

async function load() {
  loading.value = true
  loadErr.value = ''
  try {
    const day = await getPrices(date.value)
    rows.value = (day.items ?? []).map((i) => ({
      specId: i.specId!,
      name: i.specName ?? '',
      stdNetJin: i.stdNetJin ?? 0,
      prev: i.prevPrice ?? null,
      price: i.price ?? null,
      draft: i.price == null ? '' : String(i.price),
      saved: false,
      refreshed: '',
      err: '',
      sending: '',
    }))
  } catch (e) {
    loadErr.value = errorText(e)
  } finally {
    loading.value = false
  }
  // 取不到只是少一句提示，不影响录价
  pendingBySpec(date.value).then((w) => (waiting.value = w), () => (waiting.value = {}))
  await nextTick()
  const sid = Number(route.query.spec)
  focusAt(rows.value.find((r) => r.specId === sid) ?? missing.value[0])
}
watch(date, load, { immediate: true })

function focusAt(r?: Row) {
  if (!r) return
  const el = inputs.value[r.specId]
  el?.focus()
  el?.select()
}

function go(delta: number) {
  router.replace({ query: { ...route.query, date: shiftDay(date.value, delta), spec: undefined } })
}

const valid = (v: string) => /^\d{1,6}(\.\d{1,2})?$/.test(v) && Number(v) > 0

/** 存一行；空的什么都不做，没改的不重复存。返回是否合法（不合法时行里标红） */
async function save(r: Row): Promise<boolean> {
  const v = r.draft.trim()
  if (v === '') {
    r.err = ''
    return true
  }
  if (!valid(v)) {
    r.err = '要大于 0，最多两位小数'
    return false
  }
  r.err = ''
  if (r.price === Number(v) || r.sending === v) return true
  r.sending = v
  try {
    const item = await savePrice(date.value, r.specId, Number(v))
    r.price = item.price ?? Number(v)
    r.draft = String(r.price)
    r.saved = true
    r.refreshed = item.resetCount ? `${item.resetCount} 条规则改回跟随基准价` : ''
    if (date.value === today()) meta.refresh().catch(() => {}) // 导航上的琥珀点立刻跟上
  } catch (e) {
    r.err = errorText(e)
    toast(r.err)
  } finally {
    r.sending = ''
  }
  return true
}

/** 回车：存当前行，焦点去下一个空格（先往后找，到底了回头找），没有空格了就收起焦点 */
async function enter(r: Row) {
  const i = rows.value.indexOf(r)
  const next = [...rows.value.slice(i + 1), ...rows.value.slice(0, i)].find((x) => x.draft.trim() === '')
  const ok = await save(r)
  if (!ok) return
  if (next) focusAt(next)
  else inputs.value[r.specId]?.blur()
}

async function copyPrev() {
  const todo = missing.value.filter((r) => r.prev != null)
  for (const r of todo) {
    r.draft = String(r.prev)
    await save(r)
  }
  const failed = todo.filter((r) => r.err).length
  if (failed === 0) toast(`已沿用前一天：${todo.length} 个规格`)
  else toast(`已沿用 ${todo.length - failed} 个规格，${failed} 个没存上，见各行提示`)
}

function backTo() {
  if (back.value) router.push(back.value.path)
}
</script>

<template>
  <button v-if="back" class="crumb" @click="backTo"><i class="ic ic-back" aria-hidden="true"></i>回到{{ back.label }}</button>
  <div class="top">
    <div><h1>每日基准价</h1></div>
    <div class="acts">
      <button class="btn ghost" @click="go(-1)"><i class="ic ic-back" aria-hidden="true"></i>前一天</button>
      <span class="num pdate">{{ dot(date) }}{{ date === today() ? ' · 今天' : '' }}</span>
      <button class="btn ghost" :disabled="isToday" @click="go(1)">后一天<i class="ic ic-next" aria-hidden="true"></i></button>
    </div>
  </div>

  <div v-if="loadErr" class="result err">
    <b>加载失败</b>{{ loadErr }} <button class="btn sm" @click="load">重试</button>
  </div>
  <template v-else-if="!loading">
    <div v-if="missing.length" class="strip">
      <div class="sitem">
        <span class="ambdot" aria-hidden="true"></span>
        <span>{{ missing.length }} 个规格未录</span>
        <button v-if="canCopy" class="link" @click="copyPrev">全部沿用前一天</button>
      </div>
    </div>

    <div class="twrap">
    <table class="t prices">
      <thead>
        <tr><th>规格</th><th class="r">标准净含量</th><th class="r mhide">前一天</th><th class="pcol">基准价（元/箱）</th><th>状态</th></tr>
      </thead>
      <tbody>
        <template v-for="r in rows" :key="r.specId">
        <tr :class="{ errfirst: !!r.err }">
          <td class="spname"><b>{{ r.name }}</b><small v-if="r.prev != null" class="prevsm">前一天 <Num :value="r.prev" /></small></td>
          <td class="r"><Num :value="r.stdNetJin" unit="斤" /></td>
          <td class="r mhide"><Num :value="r.prev" /></td>
          <td>
            <input
              :ref="(el) => (inputs[r.specId] = el as HTMLInputElement | null)"
              v-model="r.draft"
              class="in numin"
              :class="{ bad: r.err }"
              inputmode="decimal"
              autocomplete="off"
              :aria-label="r.name + ' 基准价'"
              @keydown.enter.prevent="enter(r)"
              @blur="save(r)"
            />
          </td>
          <td class="nb">
            <span v-if="r.err" class="inline-err">没存上</span>
            <span v-else-if="r.price != null" class="muted okmark">{{ r.saved ? '已保存' : '已录' }}</span>
            <span v-else class="warnmark"><span class="ambdot" aria-hidden="true"></span>未录</span>
            <span v-if="!r.err && noteOf(r)" class="muted waitnote">{{ noteOf(r) }}</span>
          </td>
        </tr>
        <!-- 手机上状态格窄：那句补充另起一行、跨整行显示，不拆开“待审核” -->
        <tr v-if="!r.err && noteOf(r)" class="noterow"><td colspan="5"><span class="muted">{{ noteOf(r) }}</span></td></tr>
        <!-- 报错可能很长：单独占一行显示全文，不挤在窄格子里 -->
        <tr v-if="r.err" class="errrow"><td colspan="5"><span class="inline-err" role="alert">{{ r.err }}</span></td></tr>
        </template>
        <tr v-if="!rows.length"><td colspan="5" class="empty">没有启用的规格 <button class="btn sm" @click="router.push('/basics')">去新增规格</button></td></tr>
      </tbody>
    </table>
    </div>
  </template>
</template>


<style>
.pdate { min-width: 112px; font-weight: var(--fw-title); text-align: center; }
.okmark { font-weight: var(--fw-label); }
.pcol { width: 180px; }
.t tr.errfirst td { border-bottom: 0; }
.t tr.errrow td { height: auto; padding-top: 0; background: var(--err-bg); }
.spname { min-width: 9em; overflow-wrap: anywhere; }
.t.prices .prevsm { display: none; }
.waitnote { margin-left: var(--sp-2); font-size: var(--fs-xs); line-height: var(--lh-xs); }
.t.prices .noterow { display: none; }
/* 宽屏上补充行不显示，但它占着“最后一行”：真正的最后一行照样去掉底线、圆好两个角 */
.t.prices tbody tr:has(+ .noterow:last-child) td { border-bottom: 0; }
.t.prices tbody tr:has(+ .noterow:last-child) td:first-child { border-bottom-left-radius: calc(var(--r-lg) - 1px); }
.t.prices tbody tr:has(+ .noterow:last-child) td:last-child { border-bottom-right-radius: calc(var(--r-lg) - 1px); }
.top .btn.ghost:disabled { background: none; border-color: transparent; }
/* “后一天”的箭头对齐页面内容的右缘（与别的页右上角主按钮的右缘同一条线）：按钮右侧留白伸到页边外 */
.top .acts > .btn.ghost:last-child { margin-right: calc(-1 * var(--sp-4)); }
@media (max-width: 639px) {
  /* 手机上前一天列让位，输入框收窄，输入框和状态都留在屏内 */
  .t.prices .mhide { display: none; }
  .t.prices .pcol { width: auto; }
  .t.prices .in { width: 96px; }
  .t.prices .spname { min-width: 0; white-space: nowrap; }
  /* 前一天那一列让位了，前一天的价写在规格名下面 */
  .t.prices .prevsm { display: block; color: var(--ink-2); }
  /* 状态格只放“已录 / 未录”；补充的那句挪到下面自己那一行，从规格名的左缘起，一行写完 */
  .t.prices .waitnote { display: none; }
  .t.prices .noterow { display: table-row; }
  .t.prices tbody tr:has(+ .noterow:last-child) td:first-child, .t.prices tbody tr:has(+ .noterow:last-child) td:last-child { border-radius: 0; }
  .t.prices tr:has(+ .noterow) td { border-bottom: 0; }
  .t.prices .noterow td { height: auto; padding-top: 0; font-size: var(--fs-xs); line-height: var(--lh-xs); }
  /* 日期切换折到标题下面时，改为“前一天”的箭头对齐标题左缘 */
  .top .acts > .btn.ghost:last-child { margin-right: 0; }
  .top .acts > .btn.ghost:first-child { margin-left: calc(-1 * var(--sp-4)); }
}
</style>
