<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { errorText } from '../../api/http'
import { getRecords, saveBoxes, type BoxRec, type OrderDetail, type OrderRecords } from '../../api/orders'
import DotJoin from '../../ui/DotJoin.vue'
import Drawer from '../../ui/Drawer.vue'
import Num from '../../ui/Num.vue'
import { dot } from '../../ui/date'
import { toast } from '../../ui/toast'

// 逐箱流水抽屉（原型 drawerBoxes，WEB-07）：同重归类、只看手录、改净重、删除（待审核单才能改）。
// 每箱一行：序号、称重时间、净重、包装箱、皮重（FB-13a）。称重时间是 APP 随单带来的，Web 录入的箱由后端记录入时间，这里只显示。
// 删箱不重排其余箱的序号：箱贴在收蛋时已打印，二维码是 批次号#序号（v7 5.4），重排会让已贴的箱贴与流水错位。
// 加箱取现有最大序号加 1。
// 每次改动都整单覆盖保存（PUT /orders/{id}，开发规格 5.2），保存后 emit changed 让页面重取单据。
// 手录与原读数由这里带上（附录 C 第 16 条）：第一次改一箱时把当时的净重记作秤原读数，已是手录的箱再改，原读数不变。
const props = defineProps<{ order: OrderDetail }>()
const emit = defineEmits<{ changed: [] }>()
const open = defineModel<boolean>('open', { default: false })

const rec = ref<OrderRecords>()
const loadErr = ref('')
const busy = ref(false)
const onlyManual = ref(false)
// 打开抽屉那一刻的箱数、均重、单价、金额：这次打开后改过流水，页脚才出现，变了的项前面带划掉的旧值
const base = ref<{ n?: number; avg?: number; price?: number; amount?: number }>({})
const touched = ref(false)

const editing = ref(-1) // 正在改的箱序号
const editVal = ref('')
const editBad = ref(false)
let editEl: HTMLInputElement | null = null
const setEdit = (el: unknown) => { if (el) editEl = el as HTMLInputElement }
const addEl = ref<HTMLInputElement | null>(null)
const add = ref('')
const addErr = ref('')

const editable = computed(() => props.order.status === 'PENDING')
// 按箱序号排序显示：删箱不重排，序号允许有空号
const boxes = computed(() => [...(rec.value?.boxes ?? [])].sort((a, b) => (a.seq ?? 0) - (b.seq ?? 0)))
// 下一箱的序号：现有最大序号加 1（不是箱数加 1，删过箱后两者不同）
const nextSeq = computed(() => boxes.value.reduce((m, b) => Math.max(m, b.seq ?? 0), 0) + 1)
const nMan = computed(() => boxes.value.filter((b) => b.manual).length)
const rows = computed(() => (onlyManual.value ? boxes.value.filter((b) => b.manual) : boxes.value))
const groups = computed(() => rec.value?.groups ?? [])
// 称重时间：Web 录的单、旧单整列都没有，就不占这一列
const hasTime = computed(() => boxes.value.some((b) => b.weighedAt))
const p = computed(() => props.order.pricing)

const jin = (n?: number | null) => String(Math.round((n ?? 0) * 100) / 100)
const money = (n?: number) => (n == null ? '—' : n.toLocaleString('zh-CN', { maximumFractionDigits: 2 }))
const validJin = (v: string) => /^\d{1,3}(\.\d{1,2})?$/.test(v.trim()) && parseFloat(v) > 0
const round2 = (v: string) => Math.round(parseFloat(v) * 100) / 100

// 称重时间：与收购日期同一天只显示时分秒，不是同一天在前面带上月.日；旧单没有时间显示 —
function when(t?: string | null) {
  if (!t) return '—'
  const hms = t.slice(11, 19)
  return t.slice(0, 10) === props.order.bizDate ? hms : `${dot(t.slice(5, 10))} ${hms}`
}

async function loadRec() {
  try {
    rec.value = await getRecords(props.order.id!)
    loadErr.value = ''
  } catch (e) {
    loadErr.value = errorText(e)
  }
  if (!nMan.value) onlyManual.value = false
}

watch(open, (o) => {
  if (!o) return
  const pr = props.order.pricing
  base.value = { n: pr?.boxCount, avg: pr?.avgJin, price: pr?.unitPrice, amount: pr?.amount }
  touched.value = false
  onlyManual.value = false
  editing.value = -1
  add.value = ''
  addErr.value = ''
  rec.value = undefined
  loadRec()
})

async function save(next: BoxRec[]) {
  if (busy.value) return false
  busy.value = true
  try {
    await saveBoxes(props.order, next)
    touched.value = true
    await loadRec()
    emit('changed')
    return true
  } catch (e) {
    toast(errorText(e))
    await loadRec()
    emit('changed') // 比如单据刚被审核：页面重取后抽屉变成只读
    return false
  } finally {
    busy.value = false
  }
}

function startEdit(b: BoxRec) {
  editing.value = b.seq!
  editVal.value = jin(b.netJin)
  editBad.value = false
  nextTick(() => {
    editEl?.focus()
    editEl?.select()
  })
}
async function saveEdit() {
  if (!validJin(editVal.value)) {
    editBad.value = true
    editEl?.focus()
    return
  }
  const seq = editing.value
  const v = round2(editVal.value)
  editing.value = -1
  const b = boxes.value.find((x) => x.seq === seq)
  if (!b || b.netJin === v) return
  await save(boxes.value.map((x) => (x.seq === seq ? { ...x, netJin: v, manual: true, rawJin: x.manual ? x.rawJin : x.netJin } : x)))
}
const cancelEdit = () => (editing.value = -1)

async function remove(seq: number) {
  editing.value = -1
  await save(boxes.value.filter((x) => x.seq !== seq))
}

// 加一箱：一箱一回车；粘进来的多个数一次加完。手工加的箱带手录记号，没有秤原读数
async function addBoxes() {
  const parts = add.value.split(/[\s,，、;；]+/).filter(Boolean)
  if (!parts.length) return
  const bad = parts.find((x) => !validJin(x))
  if (bad) {
    addErr.value = `“${bad}”不是有效的净重`
    return
  }
  const first = boxes.value[0]
  const n = nextSeq.value - 1
  const extra: BoxRec[] = parts.map((x, i) => ({
    seq: n + i + 1, netJin: round2(x), tareJin: first?.tareJin, tareName: first?.tareName, groupK: 1, manual: true, printed: false,
  }))
  if (await save([...boxes.value, ...extra])) {
    add.value = ''
    addErr.value = ''
    nextTick(() => addEl.value?.focus())
  }
}
</script>

<template>
  <Drawer v-model:open="open" title="逐箱流水" :sub="`${order.batchNo} · ${order.pricing?.boxCount ?? 0} 箱`">
    <p v-if="loadErr" class="inline-err" role="alert">加载失败：{{ loadErr }} <button class="btn sm" @click="loadRec">重试</button></p>
    <template v-else-if="rec">
      <!-- 只看手录放在表格上方：表头要留给称重时间、包装箱、皮重 -->
      <div class="boxbar">
        <div class="groups" aria-label="同重归类">
          <span v-for="g in groups.slice(0, 10)" :key="g.jin">{{ `${jin(g.jin)}\u00a0斤 ×\u00a0${g.boxes}\u00a0箱` }}</span>
          <span v-if="groups.length > 10">另 {{ groups.length - 10 }} 种</span>
        </div>
        <button v-if="nMan" class="mfilter" :aria-pressed="onlyManual" @click="onlyManual = !onlyManual">{{ onlyManual ? '看全部' : `只看手录 ${nMan} 箱` }}</button>
      </div>

      <table class="t boxes">
        <thead>
          <tr>
            <th class="seqc">箱序号</th><th v-if="hasTime" class="mhide">称重时间</th><th>净重</th><th>包装箱</th><th class="r">皮重</th><th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="b in rows" :key="b.seq">
            <td class="num seqc">第 {{ b.seq }} 箱</td>
            <td v-if="hasTime" class="num nb mhide">{{ when(b.weighedAt) }}</td>
            <td class="nb">
              <input
                v-if="editing === b.seq"
                :ref="setEdit"
                v-model="editVal"
                class="in edin"
                :class="{ bad: editBad }"
                inputmode="decimal"
                :aria-label="`第 ${b.seq} 箱净重`"
                @keydown.enter.prevent="saveEdit"
                @keydown.esc.stop.prevent="cancelEdit"
                @input="editBad = false"
              />
              <button v-else-if="editable" class="netbtn" :disabled="busy" :aria-label="`改第 ${b.seq} 箱净重`" @click="startEdit(b)"><Num :value="jin(b.netJin)" unit="斤" /></button>
              <b v-else class="num"><Num :value="jin(b.netJin)" unit="斤" /></b>
              <span v-if="b.manual" class="tag">手录</span>
              <span v-if="b.manual && b.rawJin != null" class="orig">秤读数 {{ jin(b.rawJin) }}斤</span>
              <span v-if="editing === b.seq" class="netbtn edsz" aria-hidden="true"><Num :value="jin(b.netJin)" unit="斤" /></span>
            </td>
            <!-- 没用包装箱（Web 录的净重、APP 没设皮重）两格都是 — -->
            <td class="nb">{{ b.tareName || '—' }}</td>
            <td class="r"><Num :value="b.tareName ? jin(b.tareJin) : null" unit="斤" /></td>
            <td class="r nb">
              <button
                v-if="editable && editing !== b.seq"
                class="btn sm ghost del"
                :disabled="busy || boxes.length <= 1"
                :title="boxes.length <= 1 ? '至少留一箱；整张单不要就作废' : undefined"
                :aria-label="`删除第 ${b.seq} 箱`"
                @click="remove(b.seq!)"
              >删除</button>
            </td>
          </tr>
          <tr v-if="editable && !onlyManual" class="addrow">
            <td class="num muted seqc">第 {{ nextSeq }} 箱</td>
            <td v-if="hasTime" class="mhide"></td>
            <td colspan="4">
              <span class="setrow tight">
                <input
                  ref="addEl"
                  v-model="add"
                  class="in"
                  :class="{ bad: !!addErr }"
                  inputmode="decimal"
                  placeholder="净重，回车添加"
                  autocomplete="off"
                  :disabled="busy"
                  :aria-label="`第 ${nextSeq} 箱净重`"
                  @keydown.enter.prevent="addBoxes"
                  @input="addErr = ''"
                />
                <span class="inline-err" role="alert">{{ addErr }}</span>
              </span>
            </td>
          </tr>
        </tbody>
      </table>
    </template>
    <p v-else class="muted">加载中…</p>

    <template v-if="editable && touched" #foot>
      <DotJoin class="bxsum" end>
        <span><template v-if="base.n !== p?.boxCount"><s>{{ base.n }}</s>{{ ' ' }}</template>{{ p?.boxCount }} 箱</span>
        <span>均重 <template v-if="base.avg !== p?.avgJin"><s>{{ base.avg }}</s>{{ ' ' }}</template>{{ p?.avgJin ?? '—' }} 斤</span>
        <span><template v-if="base.price != null && p?.unitPrice != null && base.price !== p.unitPrice"><s>{{ base.price }}</s>{{ ' ' }}</template>{{ p?.unitPrice ?? '—' }} 元/箱</span>
        <span><template v-if="base.amount != null && p?.amount != null && base.amount !== p.amount"><s>{{ money(base.amount) }}</s>{{ ' ' }}</template>{{ money(p?.amount) }} 元</span>
      </DotJoin>
    </template>
  </Drawer>
</template>

<style>
.boxes .orig { display: block; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
.boxbar { display: flex; align-items: flex-start; gap: var(--sp-3); margin: 0 0 var(--sp-4); }
.groups { flex: 1; display: flex; flex-wrap: wrap; gap: var(--sp-1) var(--sp-2); }
.groups span { white-space: nowrap; padding: 1px var(--sp-2); border: var(--hair); border-radius: var(--r-sm); background: var(--sunken); font-size: var(--fs-xs); line-height: var(--lh-xs); font-weight: var(--fw-label); font-variant-numeric: tabular-nums; }
.mfilter { display: inline-flex; align-items: center; gap: var(--sp-1); min-height: var(--h-btn-xs); padding: 0 var(--sp-3); border: var(--ctl); border-radius: var(--r-sm); background: var(--surface); color: var(--ink); font-size: var(--fs-xs); line-height: var(--lh-xs); font-weight: var(--fw-label); white-space: nowrap; transition: background-color var(--t-hover) var(--ease-out), border-color var(--t-hover) var(--ease-out); }
@media (hover: hover) { .mfilter:hover { border-color: var(--ink); } }
.mfilter[aria-pressed="true"] { border-color: var(--ink); background: var(--ink); color: var(--on-accent); }
.boxes td .tag { margin-left: var(--sp-2); }
/* 改过流水后的页脚：一行写完箱数、均重、单价、金额，放不下只在项与项之间折行，折行处不画点；旧值划掉、用次级字 */
.bxsum { text-align: right; font-weight: var(--fw-label); font-variant-numeric: tabular-nums; text-wrap: pretty; }
.bxsum s { color: var(--ink-2); font-weight: var(--fw-body); }
/* 手机上抽屉只有一屏宽：称重时间让位，格子收紧，表格留在页边距以内 */
@media (max-width: 639px) {
  .t.boxes .mhide { display: none; }
  .t.boxes .seqc { width: auto; }
  .t.boxes .del { padding-inline: var(--sp-2); }
  /* “手录”记号换到净重下面一行，不再把净重格撑宽到抽屉外 */
  .t.boxes td .tag { display: block; width: max-content; margin: 2px 0 0; }
}
</style>
