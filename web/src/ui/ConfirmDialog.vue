<script setup lang="ts">
import {
  AlertDialog, AlertDialogBackdrop, AlertDialogClose, AlertDialogContent, AlertDialogDescription, AlertDialogTitle,
} from '@ui-sdk/vue/alert-dialog'

// 确认框（原型 dialogHtml）。只给不可撤销的操作用：审核回传、重置密码（v7 4.5-4）。
// 点确认按钮才触发 confirm；取消、Esc 只关闭。点遮罩不关，免得误关掉只显示一次的内容。
// tone="danger" 给作废这类做了就收不回的确认（白底红字红边）。
// 正文放默认插槽；标题里要控制折行的（如账套名整段不拆）用 title 插槽，不给就显示 title；hideCancel 用于只有“完成”一个按钮的提示（如初始密码）。
// 打开时焦点默认在确认按钮上，回车即确认；停用、作废这类危险操作传 focusCancel，焦点放在“取消”。
// :dismissible="false" 时 Esc 也不关，只能点按钮（只显示一次的密码）
withDefaults(
  defineProps<{ title: string; confirmText: string; tone?: 'primary' | 'dark' | 'danger'; hideCancel?: boolean; focusCancel?: boolean; dismissible?: boolean }>(),
  { tone: 'primary', dismissible: true },
)
const open = defineModel<boolean>('open', { default: false })
const emit = defineEmits<{ confirm: [] }>()

function onChange(next: boolean, details: { returnValue?: string }) {
  if (!next && details.returnValue === 'confirm') emit('confirm')
}
</script>

<template>
  <AlertDialog v-model:open="open" :dismissible="dismissible" @open-change="onChange">
    <AlertDialogBackdrop class="scrim dscrim" />
    <AlertDialogContent class="dialog" :initial-focus="focusCancel ? '[data-cancel]' : '[data-confirm]'">
      <AlertDialogTitle><slot name="title">{{ title }}</slot></AlertDialogTitle>
      <AlertDialogDescription as="div" class="dbody"><slot /></AlertDialogDescription>
      <div class="acts">
        <AlertDialogClose v-if="!hideCancel" class="btn" data-cancel>取消</AlertDialogClose>
        <AlertDialogClose class="btn" :class="tone" value="confirm" data-confirm>{{ confirmText }}</AlertDialogClose>
      </div>
    </AlertDialogContent>
  </AlertDialog>
</template>

<style>
.dscrim { z-index: auto; }
.dialog { position: fixed; left: 50%; top: 50%; width: min(440px, calc(100vw - 32px)); max-width: none; margin: 0; padding: var(--sp-5); border: 0; border-radius: var(--r-lg); background: var(--surface); color: var(--ink); box-shadow: var(--shadow-float); transform: translate(-50%, -50%); opacity: 1; transition: transform var(--t-overlay) var(--ease-out), opacity var(--t-overlay) var(--ease-out); }
.dialog[data-starting-style], .dialog[data-ending-style] { transform: translate(-50%, -50%) scale(0.97); opacity: 0; }
.dialog[data-ending-style] { transition-duration: var(--t-state); }
.dialog::backdrop { background: none; }
/* 名称可能很长且没有空格（如英文公司名）：标题与正文都允许在任意处折行，不被截掉；手机号等不拆的用 .nb */
.dialog h2 { font-size: var(--fs-lg); line-height: var(--lh-lg); overflow-wrap: anywhere; }
.dialog .dbody { margin: 0; }
.dialog .dbody > p { margin: var(--sp-2) 0 0; color: var(--ink-2); text-wrap: pretty; overflow-wrap: anywhere; }
.dialog .amt { margin: var(--sp-4) 0 var(--sp-1); font-size: var(--fs-xl); line-height: var(--lh-xl); font-weight: var(--fw-title); color: var(--accent); font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.dialog .acts { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: var(--sp-2); margin-top: var(--sp-5); }
@media (prefers-reduced-motion: reduce) { .dialog { transition: none !important; } }
</style>
