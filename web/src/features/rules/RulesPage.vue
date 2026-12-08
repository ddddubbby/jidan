<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { errorText } from '../../api/http'
import { kindText, listRules, lossNum, listSpecs, marketPrice, packItems, searchArchive, type ArchiveRow, type Kind, type RuleView, type Spec } from '../../api/rules'
import DotJoin from '../../ui/DotJoin.vue'
import Num from '../../ui/Num.vue'
import RuleEditDrawer from './RuleEditDrawer.vue'

// 定价规则列表（原型 pageRules，WEB-05）：按属性、商品、规格、关键词筛选，点一行打开编辑抽屉。
// 规则不绑农户或客户，每行写清它打包的商品规格、包装箱与每箱损耗（附录 E R-1 行）。
// 今日行情价默认跟随同规格的基准价，单独改过的标出来；基准价一保存就复位（0.2.2-1.2）。
const kind = ref<'all' | Kind>('all')
const productId = ref<'all' | number>('all')
const specId = ref<'all' | number>('all')
const q = ref('')

const rules = ref<RuleView[]>([])
const products = ref<ArchiveRow[]>([])
const specs = ref<Spec[]>([])
const loaded = ref(false)
const error = ref('')

const drawer = ref(false)
const editing = ref<RuleView | null>(null)

let seq = 0
async function load() {
  const my = ++seq
  try {
    const list = await listRules({
      kind: kind.value === 'all' ? undefined : kind.value,
      productId: productId.value === 'all' ? undefined : productId.value,
      specId: specId.value === 'all' ? undefined : specId.value,
      q: q.value.trim() || undefined,
    })
    if (my !== seq) return
    rules.value = list
    error.value = ''
  } catch (e) {
    if (my === seq) error.value = errorText(e)
  } finally {
    if (my === seq) loaded.value = true
  }
}

// 关键词输入停一下再查；其余筛选立即查
let timer: ReturnType<typeof setTimeout> | undefined
watch(q, () => { clearTimeout(timer); timer = setTimeout(load, 250) })
watch([kind, productId, specId], load)

onMounted(async () => {
  load()
  // 商品、规格取不到不影响看列表（筛选条只是少几个按钮）
  searchArchive('products').then((r) => (products.value = r)).catch(() => {})
  listSpecs().then((r) => (specs.value = r)).catch(() => {})
})

const statusText = (r: RuleView) => (r.enabled ? '启用' : '已停用')

function edit(r: RuleView | null) {
  editing.value = r
  drawer.value = true
}
</script>

<template>
  <div class="top"><div><h1>定价规则</h1></div><div class="acts"><button class="btn dark" @click="edit(null)">新建规则</button></div></div>

  <div class="bar rfilter">
    <div class="chips">
      <div class="seg fade-x">
        <button :aria-pressed="kind === 'all'" @click="kind = 'all'">全部</button>
        <button :aria-pressed="kind === 'BUY'" @click="kind = 'BUY'">收购</button>
        <button :aria-pressed="kind === 'SELL'" @click="kind = 'SELL'">发货</button>
      </div>
      <div class="seg fade-x">
        <button :aria-pressed="productId === 'all'" @click="productId = 'all'">全部商品</button>
        <button v-for="p in products" :key="p.id" :aria-pressed="productId === p.id" @click="productId = p.id">{{ p.name }}</button>
      </div>
      <div class="seg fade-x">
        <button :aria-pressed="specId === 'all'" @click="specId = 'all'">全部规格</button>
        <button v-for="s in specs" :key="s.id" :aria-pressed="specId === s.id" @click="specId = s.id">{{ s.name }}</button>
      </div>
    </div>
    <input v-model="q" class="search short" placeholder="规则、商品、规格或包装箱" aria-label="搜索规则" />
  </div>

  <p v-if="error" class="inline-err" role="alert">{{ error }}<button class="btn sm" @click="load()">重试</button></p>

  <div v-if="rules.length" class="twrap">
    <table class="t rulest">
      <thead><tr><th>规则名称</th><th>属性</th><th>商品规格</th><th>包装箱</th><th class="r">每斤尾差</th><th class="r">每箱损耗</th><th class="r">今日行情价</th><th class="stcol">状态</th></tr></thead>
      <tbody>
        <tr v-for="r in rules" :key="r.id" class="go" tabindex="0" @click="edit(r)" @keydown.enter="edit(r)">
          <td class="name" :title="r.name"><span class="nm">{{ r.name }}</span></td>
          <td class="stx wide">{{ kindText(r.kind) }}</td>
          <td class="nb wide">{{ r.productName }} {{ r.specName }}</td>
          <td class="nb wide"><template v-if="r.tareName">{{ r.tareName }} <span class="muted"><Num :value="r.tareJin" unit="斤" /></span></template><span v-else class="muted">—</span></td>
          <td class="r nb wide"><Num :value="r.coef" unit="元" /></td>
          <td class="r nb wide"><Num :value="lossNum(r.lossJin)" unit="斤" /></td>
          <!-- 手机上的第二行：规则打包的各项（写法同单据里换规则的候选行）、状态；发货规则是少数，才在最前面写“发货” -->
          <td class="pk"><DotJoin :items="[...(r.kind === 'SELL' ? [kindText(r.kind)] : []), ...packItems(r), statusText(r)]" /></td>
          <td class="r nb mp">
            <template v-if="marketPrice(r) != null"><span v-if="r.ownPrice != null" class="tag">单独改过</span> <Num :value="marketPrice(r)" unit="元" /><span class="nu perbox">/箱</span></template>
            <RouterLink v-else class="link" :to="{ path: '/prices', query: { spec: String(r.specId), back: '/rules', backLabel: '定价规则' } }" @click.stop @keydown.enter.stop>录入基准价</RouterLink>
          </td>
          <td class="nb stcol wide"><span :class="{ stx: !r.enabled }">{{ statusText(r) }}</span></td>
        </tr>
      </tbody>
    </table>
  </div>
  <div v-else-if="loaded && !error" class="card empty">没有匹配的规则</div>

  <RuleEditDrawer v-model:open="drawer" :rule="editing" :products="products" :specs="specs" @changed="load()" />
</template>

<style>
/* 三组筛选（属性、商品、规格）：按钮与搜索框同高；组内间距 8、组与组 24，看得出是三组；离搜索框 16，换行时也是 16。
   手机上每组单独起一行、不折行，放不下就这一行横向滚动（与顶部导航同一种写法）：滚动区伸到屏幕两边，
   内边距等于页边距，所以不滚时左缘与标题对齐、滚到头时右边留出页边距；还有内容的那一边渐隐（.fade-x）。
   上下各留 4 给焦点框，滚动区会裁掉它 */
.bar.rfilter { row-gap: var(--sp-4); } /* 两个类：base.css 的 .bar 后加载，单个类会被它的 gap 盖掉 */
.chips { display: flex; flex-wrap: wrap; gap: var(--sp-2) var(--sp-5); }
/* 规则名不截断：放不下就折行；状态列只有“启用 / 已停用”几个字，收到最窄。手机上才用的那一格、价后面的“/箱”宽屏不显示（列头已写明是今日行情价） */
.t.rulest .name { max-width: none; min-width: 14em; }
.t.rulest .name .nm { white-space: normal; overflow-wrap: anywhere; text-wrap: balance; }
.rulest .stcol { width: 1%; }
.t.rulest .pk, .t.rulest .perbox { display: none; }
@media (max-width: 639px) {
  .chips { display: grid; flex: none; width: 100%; gap: var(--sp-2); }
  .chips .seg { display: flex; flex-wrap: nowrap; overflow-x: auto; scrollbar-width: none; margin: calc(-1 * var(--sp-1)) calc(-1 * var(--sp-4)); padding: var(--sp-1) var(--sp-4); scroll-padding-inline: var(--sp-4); }
  .chips .seg button { flex: none; }
  /* 手机上每条规则排成两行，不横向滚动（与采购入库单列表同一种排法）：上行规则名、今日行情价（缺价时是“录入基准价”）；
     下行占满一行：打包的各项、状态，放不下只在项与项之间折行 */
  .t.rulest, .t.rulest tbody { display: block; }
  .t.rulest { overflow: hidden; }
  .t.rulest thead, .t.rulest .wide { display: none; }
  .t.rulest tr { display: grid; grid-template-columns: minmax(0, 1fr) auto; grid-template-areas: "name mp" "pk pk"; align-items: baseline; gap: var(--sp-1) var(--sp-3); padding: var(--sp-3); border-bottom: var(--hair); }
  .t.rulest tbody tr:last-child { border-bottom: 0; }
  .t.rulest tr:focus-visible { outline-offset: calc(-1 * var(--focus-gap) - 2px); }
  .t.rulest td { height: auto; padding: 0; border: 0; }
  .t.rulest td.name { grid-area: name; min-width: 0; }
  .t.rulest td.mp { grid-area: mp; }
  /* 卡片上没有列头“今日行情价”：价的单位写全“元/箱” */
  .t.rulest td.mp .perbox { display: inline; }
  .t.rulest td.pk { grid-area: pk; display: block; min-width: 0; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); text-wrap: balance; }
  /* 就地补的链接点按范围上下各补 3，凑够 24 高，不改行高 */
  .t.rulest td.mp .link { display: inline-block; padding: 3px 0; margin: -3px 0; }
  @media (hover: hover) {
    .t.rulest tbody tr.go:hover { background: var(--sunken); }
    .t.rulest tbody tr.go:hover td { background: none; }
  }
}
</style>
