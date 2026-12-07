<script setup lang="ts">
import { Popover, PopoverContent, PopoverTrigger } from '@ui-sdk/vue/popover'

// 就地编辑（v7 4.5-2）：可改的值常驻浅灰虚下划线，点开在值下方的浮层里改，不跳页。
// 默认插槽是显示的值；editor 插槽是浮层里的编辑控件，拿到 close 用来改完收起。
// locked 为真时（已锁定的单据）只显示值，没有下划线也点不开。
defineProps<{ label: string; locked?: boolean }>()
const open = defineModel<boolean>('open', { default: false })
</script>

<template>
  <span v-if="locked" class="ie locked"><slot /></span>
  <Popover v-else v-model:open="open">
    <PopoverTrigger class="ie" :aria-label="'修改' + label"><slot /></PopoverTrigger>
    <PopoverContent class="pop" side="bottom" align="start" :side-offset="4" :collision-padding="16" :aria-label="label">
      <slot name="editor" :close="() => (open = false)" />
    </PopoverContent>
  </Popover>
</template>

<style>
.ie { display: inline; padding: 0; border: 0; background: none; font: inherit; color: inherit; text-align: left; }
button.ie { cursor: pointer; text-decoration: underline dashed var(--edge); text-decoration-thickness: 1px; text-underline-offset: 5px; transition: text-decoration-color var(--t-hover) var(--ease-out); }
@media (hover: hover) { button.ie:hover { text-decoration-color: var(--ink); } }
.pop { width: max-content; max-width: min(440px, calc(100vw - 32px)); margin: 0; padding: var(--sp-3); background: var(--surface); color: var(--ink); border: var(--hair); border-radius: var(--r-lg); box-shadow: var(--shadow-float); text-align: left; font-weight: var(--fw-body); }
.pop .in { width: 300px; max-width: 100%; }
.pop .list { margin: var(--sp-2) calc(-1 * var(--sp-1)) 0; max-height: 260px; overflow-y: auto; }
.pop .list button { display: flex; justify-content: space-between; gap: var(--sp-3); width: 100%; min-height: var(--h-btn); padding: var(--sp-1) var(--sp-2); border: 0; border-radius: var(--r-sm); background: none; text-align: left; }
@media (hover: hover) { .pop .list button:hover { background: var(--sunken); } }
</style>
