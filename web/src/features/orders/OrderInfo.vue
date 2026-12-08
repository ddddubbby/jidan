<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { errorText } from '../../api/http'
import { listArchive, type HeadPatch, type OrderDetail } from '../../api/orders'
import DateField from '../../ui/DateField.vue'
import InlineEdit from '../../ui/InlineEdit.vue'
import Num from '../../ui/Num.vue'
import { dot } from '../../ui/date'
import { fmtPhone } from '../../ui/phone'

// 单据表头与商品行（WEB-07、WEB-08，原型 pageOrder 的 info 与商品行表格）。
// 待审核时农户、仓库、收购日期是就地编辑；商品、规格取自定价规则，在定价规则抽屉里换规则（v7 4.5-2）：点开在值下方的浮层里选，选中即保存；
// 保存由页面做（整单覆盖，见 api/orders.ts 的 saveHead），失败时页面给提示，这里的浮层保持打开。
// 审核后（含回传失败）整块锁定，没有下划线。
const props = defineProps<{ d: OrderDetail; editable: boolean; save: (p: HeadPatch) => Promise<boolean> }>()
const emit = defineEmits<{ bindRule: []; fixPrice: [] }>()

type Opt = { id: number; name: string; phones?: string[] }
const warehouses = ref<Opt[]>([])
const loadErr = ref('')

async function ensure() {
  loadErr.value = ''
  try {
    warehouses.value = (await listArchive('warehouses')) as Opt[]
  } catch (e) {
    loadErr.value = errorText(e)
  }
}

async function pick(patch: HeadPatch, close: () => void) {
  if (await props.save(patch)) close()
}

// 农户：输入姓名或手机尾号，停一下再查
const farmerQ = ref('')
const hits = ref<Opt[]>([])
let timer: ReturnType<typeof setTimeout> | undefined
let seq = 0
watch(farmerQ, (q) => {
  clearTimeout(timer)
  if (!q.trim()) {
    hits.value = []
    return
  }
  timer = setTimeout(async () => {
    const my = ++seq
    try {
      const r = (await listArchive('vendors', q.trim(), 20)) as Opt[]
      if (my === seq) hits.value = r
    } catch (e) {
      loadErr.value = errorText(e)
    }
  }, 200)
})
onBeforeUnmount(() => clearTimeout(timer))
function onFarmer(open: boolean) {
  if (!open) return
  farmerQ.value = ''
  hits.value = []
  loadErr.value = ''
}

// 日期：DateField 选中或手输生效后立刻保存
const draftDate = ref('')
function onDate(open: boolean) {
  if (open) draftDate.value = props.d.bizDate ?? ''
}
async function commitDate(iso: string, close: () => void) {
  if (iso === props.d.bizDate) return close()
  await pick({ bizDate: iso }, close)
}
</script>

<template>
  <div class="info">
    <div class="cell">
      <span class="k">农户（供应商）</span>
      <span class="v">
        <InlineEdit label="农户" :locked="!editable" @update:open="onFarmer">
          {{ d.vendor?.name }}
          <template #editor="{ close }">
            <input v-model="farmerQ" class="in" placeholder="农户姓名或手机尾号" autocomplete="off" aria-label="搜索农户" />
            <div v-if="hits.length" class="list">
              <button v-for="h in hits" :key="h.id" @click="pick({ vendorId: h.id }, close)">
                <span>{{ h.name }}</span><span class="muted num">{{ h.phones?.[0] ? fmtPhone(h.phones[0]) : '' }}</span>
              </button>
            </div>
            <div v-else-if="farmerQ.trim()" class="muted pnote">没有匹配的农户</div>
            <div v-if="loadErr" class="inline-err pnote">{{ loadErr }}</div>
          </template>
        </InlineEdit>
      </span>
    </div>
    <div class="cell"><span class="k">手机号</span><span class="v num">{{ d.vendor?.phones?.[0] ? fmtPhone(d.vendor.phones[0]) : '—' }}</span></div>
    <div class="cell">
      <span class="k">收购仓库</span>
      <span class="v">
        <InlineEdit label="收购仓库" :locked="!editable" @update:open="(o: boolean) => o && ensure()">
          {{ d.warehouse?.name }}
          <template #editor="{ close }">
            <div class="seg sm">
              <button v-for="w in warehouses" :key="w.id" :aria-pressed="w.id === d.warehouse?.id" @click="pick({ warehouseId: w.id }, close)">{{ w.name }}</button>
            </div>
            <div v-if="loadErr" class="inline-err pnote">{{ loadErr }}</div>
          </template>
        </InlineEdit>
      </span>
    </div>
    <div class="cell">
      <span class="k">收购日期</span>
      <span class="v num">
        <InlineEdit label="收购日期" :locked="!editable" @update:open="onDate">
          {{ dot(d.bizDate ?? '') }}
          <template #editor="{ close }">
            <DateField :model-value="draftDate" @update:model-value="(v: string) => { draftDate = v; commitDate(v, close) }" />
          </template>
        </InlineEdit>
      </span>
    </div>
    <div class="cell"><span class="k">好生意供应商编码</span><span class="v num">{{ d.vendor?.hsCode || '—' }}</span></div>
    <div class="cell wide"><span class="k">定价规则</span><span class="v">{{ d.pricing?.ruleName ?? '—' }}</span></div>
    <div class="cell"><span class="k">均重取整</span><span class="v">{{ ({ HALF: '四舍五入', FLOOR: '抹零', CEIL: '进位' } as Record<string, string>)[d.pricing?.roundMode ?? ''] ?? '—' }}</span></div>
    <div class="cell"><span class="k">磅秤员</span><span class="v">{{ d.operator?.name }}</span></div>
    <div class="cell"><span class="k">审核人</span><span class="v">{{ d.approver?.name || '—' }}</span></div>
    <div class="cell wide"><span class="k">好生意单据</span><span class="v num">{{ d.hsId || '—' }}</span></div>
  </div>

  <h2 class="sec-title">商品行</h2>
  <div class="twrap">
    <table class="t line">
      <thead>
        <tr><th>商品名称</th><th>规格</th><th>单位</th><th class="r">数量</th><th>均重单位</th><th class="r">均重</th><th class="r">收购价格</th><th class="r">金额</th></tr>
      </thead>
      <tbody>
        <tr>
          <!-- 商品、规格取自定价规则，换规则才换（附录 E R-1 行），这里只读 -->
          <td data-k="商品名称">{{ d.product?.name }}</td>
          <td data-k="规格"><span class="nb">{{ d.spec?.name }}</span></td>
          <td data-k="单位">箱</td>
          <td class="r" data-k="数量">{{ d.pricing?.boxCount }}</td>
          <td data-k="均重单位">斤</td>
          <td class="r" data-k="均重">
            {{ d.pricing?.avgJin }}
            <span v-if="d.pricing?.rawAvgJin != null" class="sub num">原始 {{ d.pricing.rawAvgJin.toFixed(2) }} · 共 {{ d.pricing.totalJin }} 斤</span>
          </td>
          <td class="r" data-k="收购价格">
            <template v-if="d.pricing?.unitPrice != null">{{ d.pricing.unitPrice }}</template>
            <!-- 缺项：直接给能补上的那个按钮，不写“请先…” -->
            <button v-else-if="d.pricing?.issues?.includes('NO_RULE') && !d.pricing?.issues?.includes('NO_BASE_PRICE')" class="link" @click="emit('bindRule')">选择规则</button>
            <button v-else-if="editable" class="link" @click="emit('fixPrice')">录入基准价</button>
            <span v-else class="tag">无基准价</span>
          </td>
          <td class="r" data-k="金额"><b>{{ d.pricing?.amount != null ? d.pricing.amount.toLocaleString('zh-CN', { maximumFractionDigits: 2 }) : '—' }}</b></td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style>
/* 单据表头：四列“标签在上、值在下”，不画格子线；下面一条细线接商品行 */
.info { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: var(--sp-1) 0; padding: var(--sp-4) var(--sp-3); }
.info > .cell { min-width: 0; padding: var(--sp-2) var(--sp-3); text-align: left; }
/* 定价规则名称、好生意单据号长，各占两格，不在中间折行；四列时三排正好排满 */
.info > .cell.wide { grid-column: span 2; }
.cell .k { display: block; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
/* 值一律中号；好生意单据号这类长编号整段显示，放不下就在格子里折行，不截断 */
.cell .v { display: block; margin-top: 2px; font-size: var(--fs-md); line-height: var(--lh-md); font-weight: var(--fw-label); overflow-wrap: anywhere; }
.sec-title { margin: 0; padding: var(--sp-4) var(--sp-5) var(--sp-3); border-top: var(--hair); font-size: var(--fs-md); line-height: var(--lh-md); }
.pop .pnote { margin-top: var(--sp-2); font-size: var(--fs-xs); line-height: var(--lh-xs); }
/* 商品行表格并进单据这张纸，不再单独描边 */
.sheet .twrap { border-radius: 0; }
.sheet .t { border: 0; border-radius: 0; }
.sheet table.t thead th { border-top: var(--hair); border-radius: 0; }
.sheet .t th:first-child, .sheet .t td:first-child { padding-left: var(--sp-5); }
.sheet .t th:last-child, .sheet .t td:last-child { padding-right: var(--sp-5); }
.sheet table.t tbody tr:last-child td { border-radius: 0; }
@media (max-width: 1099px) {
  /* 字段区、“商品行”标题、表格首列同一条左缘（16） */
  .info { padding-inline: var(--sp-1); }
  .sec-title { padding-inline: var(--sp-4); }
  .sheet .t th:first-child, .sheet .t td:first-child { padding-left: var(--sp-4); }
  .sheet .t th:last-child, .sheet .t td:last-child { padding-right: var(--sp-4); }
}
@media (max-width: 639px) {
  /* 手机上表头与商品行都排成一列收据式明细，与定价规则抽屉的收购价明细（.pd）同一套：名称靠左、值靠右，
     行与行之间一条细线，细线与文字同一条左右缘。可改的农户、仓库、日期照样带虚下划线、点开就改 */
  .info { display: block; padding: var(--sp-3) var(--sp-4); }
  .info > .cell { display: flex; align-items: baseline; gap: var(--sp-3); padding: var(--sp-2) 0; border-top: var(--hair); }
  .info > .cell:first-child { padding-top: 0; border-top: 0; }
  .info > .cell:last-child { padding-bottom: 0; }
  .info .cell .k { flex: none; font-size: var(--fs-sm); line-height: var(--lh-sm); }
  .info .cell .v { margin: 0 0 0 auto; min-width: 0; text-align: right; font-size: var(--fs-sm); line-height: var(--lh-sm); font-weight: var(--fw-body); }
  /* 商品行：名称取自格子的 data-k（与宽屏表头同字）；均重格的“原始 · 共”小字贴在数值左边，与 .pd 的小字说明一样 */
  .t.line, .t.line tbody { display: block; }
  .t.line thead { display: none; }
  .t.line tr { display: block; padding: 0 var(--sp-4) var(--sp-3); }
  .sheet .t.line td, .sheet .t.line td:first-child, .sheet .t.line td:last-child { display: flex; align-items: baseline; gap: var(--sp-3); height: auto; padding: var(--sp-2) 0; border: 0; border-top: var(--hair); text-align: right; white-space: normal; overflow-wrap: anywhere; }
  .sheet .t.line td:first-child { border-top: 0; }
  .t.line td::before { content: attr(data-k); order: -1; flex: none; margin-right: auto; color: var(--ink-2); }
  .t.line td .sub { order: -1; flex: 0 1 auto; min-width: 0; }
}
</style>
