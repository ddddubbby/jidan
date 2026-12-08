<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { errorText } from '../../api/http'
import { quote, type QuoteResult } from '../../api/orderCreate'
import { getRecords, saveHead, type OrderDetail } from '../../api/orders'
import { listRules, lossNum, lossText, m0Name, packItems, updateRule, type RuleView } from '../../api/rules'
import DotJoin from '../../ui/DotJoin.vue'
import Drawer from '../../ui/Drawer.vue'
import Num from '../../ui/Num.vue'
import { dot } from '../../ui/date'
import { toast } from '../../ui/toast'

// 单据里的定价规则抽屉（原型 drawerOrderRule，WEB-07）：调阅这张单用的规则、换成别的规则、改每斤尾差与每箱损耗。
// 规则不绑农户，换规则就是改这张单的表头（整单覆盖，商品、规格随规则换，附录 E R-1 行）。
// 收购价明细的每个数都取自后端：没改动时是单据的 pricing，改了系数或损耗时是试算结果（POST /orders/quote 的
// trialCoef、trialLossJin），这里不自己算价（2.3）。
const props = defineProps<{ order: OrderDetail }>()
const emit = defineEmits<{ changed: [] }>()
const open = defineModel<boolean>('open', { default: false })

const rules = ref<RuleView[]>([]) // 全部收购规则（含停用的，好认出本单当前那条）
const prices = ref<Record<number, number | null>>({}) // 换成某条规则后的本单收购价
const boxJin = ref<number[]>([])
const boxTares = ref<{ name: string; jin?: number }[]>([]) // 这张单各箱用过的包装箱（去重），只读时写在明细第一行
const loadErr = ref('')
const busy = ref(false)
const q = ref('')
const coef = ref<string | null>(null) // 正在改的系数，null 表示没动
const loss = ref<string | null>(null) // 正在改的每箱损耗，null 表示没动
const trial = ref<QuoteResult | null | undefined>(undefined) // 按改动试算的本单计价，undefined 表示还在算、null 表示没算出来
const trialErr = ref('') // 没算出来时请求自己带回的错误文字
let trialSeq = 0
let timer: ReturnType<typeof setTimeout> | undefined

const editable = computed(() => props.order.status === 'PENDING')
const p = computed(() => props.order.pricing)
const current = computed(() => rules.value.find((r) => r.id === p.value?.ruleId))
// 明细第一行的包装箱：能改时是规则里的包装箱，只读时是单据各箱记下的包装箱（Web 录的箱没有，就不写这一行）
const tares = computed(() => (editable.value ? (current.value?.tareName ? [{ name: current.value.tareName, jin: current.value.tareJin }] : []) : boxTares.value))
const others = computed(() => {
  const ts = q.value.trim().split(/\s+/).filter(Boolean)
  return rules.value.filter((r) => r.enabled && r.id !== p.value?.ruleId && ts.every((t) => r.name.includes(t) || packItems(r).join(' ').includes(t)))
})
const coefOk = computed(() => coef.value == null || /^\d{1,4}(\.\d{1,4})?$/.test(coef.value.trim()))
const lossOk = computed(() => loss.value == null || /^-?\d{1,3}(\.\d{1,2})?$/.test(loss.value.trim()))
const newCoef = computed(() => (coef.value == null || !coefOk.value ? undefined : Number(coef.value)))
const newLoss = computed(() => (loss.value == null || !lossOk.value ? undefined : Number(loss.value)))
const dirty = computed(
  () => current.value != null && coefOk.value && lossOk.value
    && ((newCoef.value != null && newCoef.value !== current.value.coef) || (newLoss.value != null && newLoss.value !== current.value.lossJin)),
)
const num = (n?: number | null) => (n == null ? '—' : String(Math.round(n * 10000) / 10000))

// 收购价明细（只用于显示）：改了系数或损耗、试算回来以后按试算结果写，否则按单据的 pricing
const ROUND: Record<string, string> = { HALF: '四舍五入', FLOOR: '抹零', CEIL: '进位' }
const x = computed(() => (dirty.value && trial.value ? trial.value : p.value))
const avgNote = computed(() => {
  const v = x.value
  if (v?.rawAvgJin == null) return []
  return [`原始 ${v.rawAvgJin.toFixed(2)}`, ...(v.lossJin ? [`每箱损耗 ${lossText(v.lossJin)}`] : []), ROUND[v.roundMode ?? ''] ?? '']
})
const failed = computed(() => dirty.value && trial.value === null)
const signed = (n: number) => `${n > 0 ? '+' : '−'}${num(Math.abs(n))}`

const req = (ruleId: number) => ({ ruleId, date: props.order.bizDate!, boxNetJin: boxJin.value })

async function load() {
  busy.value = true
  try {
    const [list, rec] = await Promise.all([listRules({ kind: 'BUY' }), getRecords(props.order.id!)])
    rules.value = list
    boxJin.value = (rec.boxes ?? []).map((b) => b.netJin!)
    boxTares.value = [...new Map((rec.boxes ?? []).filter((b) => b.tareName).map((b) => [`${b.tareName} ${b.tareJin}`, { name: b.tareName!, jin: b.tareJin }])).values()]
    loadErr.value = ''
    // 每条备选规则换上后本单的收购价
    const alt = list.filter((r) => r.enabled && r.id !== p.value?.ruleId)
    const got = await Promise.all(alt.map((r) => quote(req(r.id)).then((x) => x.unitPrice ?? null).catch(() => null)))
    prices.value = Object.fromEntries(alt.map((r, i) => [r.id, got[i]]))
  } catch (e) {
    loadErr.value = errorText(e)
  } finally {
    busy.value = false
  }
}

watch(open, (o) => {
  if (!o) return
  coef.value = null
  loss.value = null
  q.value = ''
  trial.value = undefined
  rules.value = []
  prices.value = {}
  boxTares.value = []
  loadErr.value = ''
  load()
})

// 改系数或损耗：停手 250 毫秒后向后端要这张单按改动后的收购价
watch([coef, loss], () => {
  clearTimeout(timer)
  trial.value = undefined
  trialErr.value = ''
  if (!editable.value || !dirty.value || !current.value) return
  const seq = ++trialSeq
  const body = { ...req(current.value.id), trialCoef: newCoef.value, trialLossJin: newLoss.value }
  timer = setTimeout(async () => {
    try {
      const r = await quote(body)
      if (seq === trialSeq) trial.value = r
    } catch (e) {
      if (seq === trialSeq) {
        trial.value = null
        trialErr.value = errorText(e)
      }
    }
  }, 250)
})

function stepCoef(d: number) {
  const cur = Number(coef.value ?? current.value?.coef)
  coef.value = String(Math.max(0, Math.round(((isNaN(cur) ? 0 : cur) + d) * 10000) / 10000))
}
function stepLoss(d: number) {
  const cur = Number(loss.value ?? current.value?.lossJin)
  loss.value = String(Math.round(((isNaN(cur) ? 0 : cur) + d) * 100) / 100)
}

async function run(fn: () => Promise<unknown>, done: string) {
  if (busy.value) return
  busy.value = true
  try {
    await fn()
    toast(done)
    coef.value = null
    loss.value = null
    emit('changed')
  } catch (e) {
    toast(errorText(e))
  } finally {
    busy.value = false
  }
  await load()
}
const choose = (r: RuleView) => run(() => saveHead(props.order, { ruleId: r.id }), `已换成「${r.name}」`)
const saveRule = () => run(() => updateRule(current.value!.id, { coef: newCoef.value, lossJin: newLoss.value }), '规则已保存')
</script>

<template>
  <Drawer
    v-model:open="open"
    :title="p?.ruleName ?? (editable ? '选择收购规则' : '定价规则')"
    :sub="editable && current && !current.enabled ? '已停用' : undefined"
  >
    <p v-if="editable && loadErr" class="inline-err" role="alert">加载失败：{{ loadErr }} <button class="btn sm" @click="load">重试</button></p>

    <div v-else class="rl-grid">
      <!-- 已审核、已回传、已作废：只读，审核时锁定的两项参数（规则名在标题上） -->
      <dl v-if="!editable" class="pd">
        <div><dt>每斤尾差</dt><dd class="pd-v"><Num :value="num(p?.coefficient)" unit="元" /></dd></div>
        <div><dt>每箱损耗</dt><dd class="pd-v"><Num :value="lossNum(p?.lossJin)" unit="斤" /></dd></div>
      </dl>

      <template v-else-if="current">
        <div class="rl-two">
          <div class="field">
            <span>每斤尾差（元）</span>
            <div class="stepper">
              <button aria-label="调低尾差" :disabled="busy" @click="stepCoef(-0.1)"><i class="ic ic-minus" aria-hidden="true"></i></button>
              <input
                :value="coef ?? current.coef"
                class="in num"
                :class="{ bad: !coefOk }"
                inputmode="decimal"
                autocomplete="off"
                aria-label="每斤尾差"
                @input="coef = ($event.target as HTMLInputElement).value"
              />
              <button aria-label="调高尾差" :disabled="busy" @click="stepCoef(0.1)"><i class="ic ic-plus" aria-hidden="true"></i></button>
            </div>
          </div>
          <div class="field">
            <span>每箱损耗（斤）</span>
            <div class="stepper">
              <button aria-label="减少损耗" :disabled="busy" @click="stepLoss(-0.5)"><i class="ic ic-minus" aria-hidden="true"></i></button>
              <input
                :value="loss ?? current.lossJin"
                class="in num"
                :class="{ bad: !lossOk }"
                inputmode="decimal"
                autocomplete="off"
                aria-label="每箱损耗"
                @input="loss = ($event.target as HTMLInputElement).value"
              />
              <button aria-label="增加损耗" :disabled="busy" @click="stepLoss(0.5)"><i class="ic ic-plus" aria-hidden="true"></i></button>
            </div>
          </div>
        </div>
      </template>

      <!-- 收购价明细：包装箱，再从标准净含量一行行推到收购价；改了系数或损耗时末行写“旧值 → 新值”；
           试算没算出来时中间几行是改动前的数，压成弱色，收购价写红色的“—” -->
      <div v-if="!editable || current">
        <dl class="pd" :class="{ stale: failed }" aria-label="收购价明细">
          <div v-if="tares.length">
            <dt>包装箱</dt>
            <dd class="pd-v"><DotJoin end><span v-for="t in tares" :key="t.name + t.jin">{{ t.name }} <Num :value="t.jin" unit="斤" /></span></DotJoin></dd>
          </div>
          <div><dt>标准净含量</dt><dd class="pd-v"><Num :value="num(x?.standardNetJin)" unit="斤" /></dd></div>
          <div>
            <dt>均重</dt>
            <dd class="pd-n"><DotJoin :items="avgNote" end /></dd>
            <dd class="pd-v"><Num :value="x?.avgJin" unit="斤" /></dd>
          </div>
          <div>
            <dt>尾差</dt>
            <template v-if="x?.tailJin">
              <dd class="pd-n"><span class="nb">{{ x.tailJin > 0 ? '多' : '少' }} {{ num(Math.abs(x.tailJin)) }} 斤</span> <span class="nb">× {{ num(x.coefficient) }} 元</span></dd>
              <dd class="pd-v"><Num :value="x.priceDiff != null ? signed(x.priceDiff) : null" unit="元/箱" /></dd>
            </template>
            <dd v-else class="pd-v">{{ x?.tailJin === 0 ? '正好标准' : '—' }}</dd>
          </div>
          <div>
            <!-- 当日没录基准价时缺的就是基准价，名称照此写 -->
            <dt>{{ x?.basePrice == null ? '基准' : m0Name(x?.basePriceSource) }}价</dt>
            <dd class="pd-n">{{ dot(order.bizDate ?? '') }}</dd>
            <dd class="pd-v"><Num v-if="x?.basePrice != null" :value="num(x.basePrice)" unit="元/箱" /><span v-else class="warnmark"><span class="ambdot" aria-hidden="true"></span>未录</span></dd>
          </div>
          <div class="pd-total">
            <dt>收购价</dt>
            <dd class="pd-v">
              <template v-if="dirty && trial === undefined">…</template>
              <template v-else-if="failed">—</template>
              <template v-else>
                <template v-if="dirty && p?.unitPrice != null && x?.unitPrice != null && x.unitPrice !== p.unitPrice"><s>{{ num(p.unitPrice) }}</s> → </template>
                <Num :value="x?.unitPrice != null ? num(x.unitPrice) : null" unit="元/箱" />
              </template>
            </dd>
          </div>
        </dl>
        <p v-if="failed && trialErr" class="inline-err rl-err" role="alert">{{ trialErr }}</p>
      </div>

      <div v-if="editable">
        <span class="lbl2">{{ current ? '换成别的规则' : '选择收购规则' }}</span>
        <input v-if="rules.length > 6" v-model="q" class="in" placeholder="规则、商品、规格或包装箱" autocomplete="off" aria-label="筛选规则" />
        <div v-if="others.length" class="rl-pick">
          <button v-for="r in others" :key="r.id" :disabled="busy" @click="choose(r)">
            <span><b>{{ r.name }}</b><DotJoin class="muted rl-sub" :items="packItems(r)" /></span>
            <b v-if="prices[r.id] != null" class="rl-price"><Num :value="num(prices[r.id])" unit="元/箱" /></b>
            <span v-else class="muted rl-price">—</span>
          </button>
        </div>
        <template v-else>
          <p class="muted rl-empty">{{ q.trim() ? '没有匹配的规则' : current ? '没有别的可用规则' : '还没有可用的收购规则' }}</p>
          <RouterLink v-if="!current && !q.trim()" class="btn todo rl-go" to="/rules" @click="open = false">去定价规则页新建</RouterLink>
        </template>
      </div>
    </div>

    <template v-if="editable && dirty" #foot>
      <button class="btn" :disabled="busy" @click="coef = null; loss = null">还原</button>
      <button class="btn primary" :disabled="busy" @click="saveRule">保存到规则</button>
    </template>
  </Drawer>
</template>

<style>
.rl-grid { display: grid; gap: var(--sp-5); }
.rl-grid > div > .in { margin-top: var(--sp-2); }
.rl-two { display: flex; flex-wrap: wrap; gap: var(--sp-4) var(--sp-5); }
/* 名称—值的一列：不装卡片，无底无边，行与行之间一条细线；名称靠左，数值等宽数字靠右，小字说明贴在数值左边 */
.pd { margin: 0; }
.pd > div { display: flex; align-items: baseline; gap: var(--sp-3); padding: var(--sp-2) 0; border-top: var(--hair); }
.pd > div:first-child { border-top: 0; padding-top: 0; }
.pd dt { flex: none; color: var(--ink-2); }
.pd dd { margin: 0; }
.pd .pd-n { flex: 1; min-width: 0; text-align: right; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); font-variant-numeric: tabular-nums; text-wrap: pretty; }
.pd .pd-v { margin-left: auto; text-align: right; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.pd .pd-n + .pd-v { margin-left: 0; }
.pd .pd-v s { color: var(--ink-2); font-weight: var(--fw-body); }
.pd-total dt, .pd-total .pd-v { color: var(--ink); font-weight: var(--fw-title); }
.pd.stale > div:not(:first-child):not(.pd-total) dd { color: var(--ink-2); }
.pd.stale .pd-total .pd-v { color: var(--err); }
.rl-err { margin-top: var(--sp-2); }
.rl-sub { display: block; font-size: var(--fs-xs); line-height: var(--lh-xs); }
.rl-pick { margin-top: var(--sp-2); border: var(--hair); border-radius: var(--r-lg); overflow: hidden; background: var(--surface); }
.rl-pick button { display: flex; justify-content: space-between; align-items: center; gap: var(--sp-3); width: 100%; min-height: 56px; padding: var(--sp-2) var(--sp-3); border: 0; border-bottom: var(--hair); background: var(--surface); text-align: left; transition: background-color var(--t-hover) var(--ease-out); }
.rl-pick button:last-child { border-bottom: 0; }
@media (hover: hover) { .rl-pick button:hover:not(:disabled) { background: var(--sunken); } }
.rl-pick b { font-weight: var(--fw-label); }
.rl-pick .rl-price { flex: none; }
.rl-empty { margin: var(--sp-2) 0 0; }
.rl-go { margin-top: var(--sp-3); }
.lbl2 { font-size: var(--fs-xs); line-height: var(--lh-xs); font-weight: var(--fw-label); color: var(--ink-2); }
@media (prefers-reduced-motion: reduce) { .rl-pick button { transition: none !important; } }
</style>
