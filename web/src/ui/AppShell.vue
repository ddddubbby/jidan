<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import brandMark from '../assets/brand.png'
import { useRoute, useRouter } from 'vue-router'
import { useMeta } from '../stores/meta'
import { useSession } from '../stores/session'

// 与原型 NAV 一致：'-' 开头是分组标题
const NAV: [string, string][] = [
  ['-', '日常'], ['orders', '采购入库单'], ['prices', '每日基准价'],
  ['-', '配置'], ['rules', '定价规则'], ['basics', '规格与皮重'],
  ['-', '系统'], ['archive', '好生意档案'], ['accounts', '磅秤员账号'], ['settings', '系统设置'], ['options', '高级选项'],
]

const route = useRoute()
const router = useRouter()
const meta = useMeta()
const session = useSession()

// 详情页、新建页都算在“采购入库单”下
const current = computed(() => String(route.meta.nav ?? ''))

// 手机上导航是一条横向滚动的条：换页后把当前项滚到条的中间附近，免得它停在屏幕外。只动这条自己的横向滚动。
// 停的位置让左边第一项正好从内边距处开始（前一项整个滚出去，左缘不露半截字），在当前项整个露出的位置里挑离居中最近的；
// 一个也没有（当前项在最后）就照旧居中，滚到头为止。
// 红点、待审核数、琥珀点晚一步到，会把当前项往右挤，到了也再对一次
const navEl = ref<HTMLElement>()
function centerCurrent() {
  const bar = navEl.value
  const item = bar?.querySelector<HTMLElement>('[aria-current="page"]')
  if (!bar || !item || bar.scrollWidth <= bar.clientWidth) return
  const pad = parseFloat(getComputedStyle(bar).paddingLeft)
  const b = bar.getBoundingClientRect()
  const at = (x: number) => bar.scrollLeft + x - b.left - pad // 某处滚到内边距起点时的 scrollLeft
  const r = item.getBoundingClientRect()
  const center = bar.scrollLeft + r.left + r.width / 2 - (b.left + b.width / 2)
  const lo = at(r.right) + 2 * pad - b.width
  const hi = Math.min(at(r.left), bar.scrollWidth - bar.clientWidth)
  const starts = [...bar.querySelectorAll('button')].map((x) => at(x.getBoundingClientRect().left)).filter((s) => s >= lo - 0.5 && s <= hi + 0.5)
  bar.scrollLeft = starts.length ? starts.reduce((a, s) => (Math.abs(s - center) < Math.abs(a - center) ? s : a)) : center
}
onMounted(centerCurrent)
watch(() => [current.value, meta.pending, meta.hasFailed, meta.pricesMissing], centerCurrent, { flush: 'post' })

// 换页时重取导航提示，上一页改过的数据（如录完基准价）立刻反映到这里；失败了就保留旧值，不打扰
watch(() => route.fullPath, () => meta.refresh().catch(() => {}), { immediate: true })

function logout() {
  session.clear()
  router.replace('/login')
}
</script>

<template>
  <div class="shell">
    <nav class="side" aria-label="主导航">
      <div class="brand"><img class="mark" :src="brandMark" alt="" /><span><b>收蛋</b><small>管理端</small></span></div>
      <div ref="navEl" class="nav fade-x">
        <template v-for="[k, t] in NAV" :key="k === '-' ? t : k">
          <div v-if="k === '-'" class="grp">{{ t }}</div>
          <button v-else :aria-current="current === k ? 'page' : undefined" @click="router.push('/' + k)">
            <span>{{ t }}</span>
            <span v-if="k === 'orders' && (meta.hasFailed || meta.pending)" class="badges">
              <span v-if="meta.pending" class="cnt">{{ meta.pending }}</span>
              <span v-if="meta.hasFailed" class="reddot" title="有回传失败"></span>
            </span>
            <span v-else-if="k === 'prices' && meta.pricesMissing" class="ambdot" title="今日基准价未录齐"></span>
          </button>
        </template>
      </div>
      <div class="me">
        <b>{{ session.name }}</b><span class="book" :title="meta.book">{{ meta.book }}</span>
        <button @click="logout">退出登录</button>
      </div>
    </nav>
    <main class="main" id="main"><slot /></main>
  </div>
</template>

<style>
.shell { display: grid; grid-template-columns: var(--side) minmax(0, 1fr); min-height: 100vh; background: var(--bg); }
.side { position: sticky; top: 0; height: 100vh; overflow-y: auto; display: flex; flex-direction: column; padding: var(--sp-5) var(--sp-3) var(--sp-4); background: var(--surface); border-right: var(--hair); }
.brand { display: flex; align-items: center; gap: var(--sp-3); padding: 0 var(--sp-3) var(--sp-5); }
.brand .mark { flex: none; display: block; width: 32px; height: 32px; border-radius: var(--r-lg); }
.brand b { display: block; font-size: var(--fs-md); line-height: var(--lh-md); }
.brand small { display: block; color: var(--ink-2); }
.nav { display: grid; gap: 2px; }
.nav button { display: flex; align-items: center; justify-content: space-between; gap: var(--sp-2); min-height: var(--h-btn); padding: 0 var(--sp-3); border: 0; border-radius: var(--r-sm); background: none; text-align: left; color: var(--ink); transition: background-color var(--t-hover) var(--ease-out), color var(--t-hover) var(--ease-out); }
@media (hover: hover) { .nav button:hover { background: var(--sunken); } }
/* 当前页：强调色字、选中行的底 */
.nav button[aria-current="page"] { background: var(--accent-bg); color: var(--accent); font-weight: var(--fw-label); }
.nav .grp { margin: var(--sp-4) var(--sp-3) var(--sp-1); font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
.nav .grp:first-child { margin-top: 0; }
.nav .badges { display: inline-flex; align-items: center; gap: var(--sp-3); }
.side .me { margin-top: auto; padding: var(--sp-4) var(--sp-3) 0; border-top: var(--hair); font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
.side .me b { display: block; font-size: var(--fs-sm); line-height: var(--lh-sm); color: var(--ink); }
.side .me .book { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.side .me button { margin-top: var(--sp-2); padding: 0; border: 0; background: none; color: var(--ink-2); text-decoration: underline; text-decoration-color: var(--edge); text-underline-offset: 3px; }
@media (hover: hover) { .side .me button:hover { color: var(--ink); text-decoration-color: var(--ink); } }

.main { min-width: 0; padding: var(--sp-6) var(--sp-6) var(--sp-7); overflow-x: clip; }
@media (max-width: 1099px) {
  .main { padding: var(--sp-5) var(--sp-5) var(--sp-7); }
}
/* 手机：侧栏变成页顶的一条，导航横向滚动，分组标题省掉，账套名只留一行 */
@media (max-width: 639px) {
  .shell { grid-template-columns: minmax(0, 1fr); grid-template-rows: auto 1fr; }
  .side { position: static; height: auto; overflow: visible; display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: center; align-content: start; gap: var(--sp-2) var(--sp-3); padding: var(--sp-3) var(--sp-4) 0; border-right: 0; border-bottom: var(--hair); }
  .brand { padding: 0; }
  .brand .mark { width: 28px; height: 28px; }
  /* 横向滚动；右缘渐隐提示还能往右滚（.fade-x，功能性遮罩，准则 V4） */
  .nav { grid-column: 1 / -1; display: flex; gap: var(--sp-1); margin: 0 calc(-1 * var(--sp-4)); padding: 0 var(--sp-4) var(--sp-2); overflow-x: auto; scrollbar-width: none; }
  .nav .grp { display: none; }
  .nav button { flex: none; }
  .side .me { grid-row: 1; grid-column: 2; margin: 0; padding: 0; border: 0; text-align: right; }
  .side .me .book { -webkit-line-clamp: 1; max-width: 40vw; }
  .side .me button { margin-top: 0; }
  .main { padding: var(--sp-4) var(--sp-4) var(--sp-7); }
}
@media (prefers-reduced-motion: reduce) { .nav button { transition: none !important; } }
</style>
