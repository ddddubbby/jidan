<script setup lang="ts">
import { Dialog, DialogBackdrop, DialogClose, DialogContent, DialogDescription, DialogTitle } from '@ui-sdk/vue/dialog'

// 右侧抽屉（原型 drawer）。焦点、Esc、点遮罩关闭取自 ui-sdk 的 Dialog，外观是原型的。
// 用法：<Drawer v-model:open="x" title="…" sub="…">正文<template #foot>按钮</template></Drawer>
defineProps<{ title: string; sub?: string; footClass?: string }>()
const open = defineModel<boolean>('open', { default: false })
</script>

<template>
  <Dialog v-model:open="open">
    <DialogBackdrop class="scrim" />
    <DialogContent class="drawer">
      <div class="hd">
        <div>
          <DialogTitle>{{ title }}</DialogTitle>
          <DialogDescription v-if="sub">{{ sub }}</DialogDescription>
        </div>
        <DialogClose class="btn ghost">关闭</DialogClose>
      </div>
      <div class="bd"><slot /></div>
      <div v-if="$slots.foot" class="ft" :class="footClass"><slot name="foot" /></div>
    </DialogContent>
  </Dialog>
</template>

<style>
.scrim { position: fixed; inset: 0; background: var(--scrim); opacity: 1; transition: opacity var(--t-overlay) var(--ease-out); }
.scrim[data-starting-style], .scrim[data-ending-style] { opacity: 0; }
.scrim[data-ending-style] { transition-duration: var(--t-state); }

/* <dialog> 默认的居中、边框、内边距全部去掉，贴右边铺满高度 */
.drawer { position: fixed; inset: 0 0 0 auto; width: min(560px, 100vw); max-width: none; height: 100vh; max-height: none; margin: 0; padding: 0; border: 0; display: flex; flex-direction: column; background: var(--surface); color: var(--ink); box-shadow: var(--shadow-float); transform: none; transition: transform var(--t-overlay) var(--ease-drawer); }
.drawer[data-starting-style], .drawer[data-ending-style] { transform: translateX(100%); }
.drawer[data-ending-style] { transition-duration: var(--t-state); }
.drawer::backdrop { background: none; }
.drawer .hd { flex: none; display: flex; align-items: flex-start; justify-content: space-between; gap: var(--sp-3); padding: var(--sp-5) var(--sp-5) var(--sp-4); border-bottom: var(--hair); }
.drawer .hd h2 { font-size: var(--fs-lg); line-height: var(--lh-lg); overflow-wrap: anywhere; }
.drawer .hd p { margin: var(--sp-1) 0 0; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
.drawer .hd .btn { margin: calc(-1 * var(--sp-1)) calc(-1 * var(--sp-3)) 0 0; }
.drawer .bd { flex: 1; overflow-y: auto; padding: var(--sp-5); overscroll-behavior: contain; }
.drawer .bd .t th { top: calc(-1 * var(--sp-5)); }
.drawer .ft { flex: none; display: flex; gap: var(--sp-2); justify-content: flex-end; align-items: center; padding: var(--sp-3) var(--sp-5); border-top: var(--hair); background: var(--surface); }
.drawer .ft.stats { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: var(--sp-3); padding-block: var(--sp-4); background: var(--sunken); }
.ft.stats .k { display: block; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
.ft.stats .v { font-size: var(--fs-md); line-height: var(--lh-md); font-weight: var(--fw-title); font-variant-numeric: tabular-nums; }
.ft.stats .v s { margin-right: var(--sp-1); color: var(--ink-2); font-weight: var(--fw-body); }
@media (max-width: 639px) {
  .drawer .hd, .drawer .bd { padding-inline: var(--sp-4); }
  .drawer .ft { padding-inline: var(--sp-4); }
  .drawer .ft.stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (prefers-reduced-motion: reduce) { .scrim, .drawer { transition: none !important; } }
</style>
