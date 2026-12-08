<script setup lang="ts">
import { Comment, Fragment, useSlots, type VNode } from 'vue'

// 几项并列的字（规则打包了什么、均重怎么来的）：项与项之间一个“·”，每一项整体不断开，放不下只在项与项之间折行。
// 项是 items 里的一串串字，或默认插槽里的一个个元素（带 Num 的项）。
// 折行处不画点（与 APP 一致）：每一项前面都带一个定宽的点，内层往行首多伸出一个点宽，伸出去的那一条裁掉，
// 落在行首的点（含第一项前面那个）就都看不见；右对齐的地方用 end，点画在项后面，裁行尾。
// 点是 CSS 画的，读屏只当一个空格，不读点。
const props = defineProps<{ items?: string[]; end?: boolean }>()
const slots = useSlots()
const flat = (ns: VNode[]): VNode[] => ns.flatMap((n) => (n.type === Fragment ? flat(n.children as VNode[]) : n.type === Comment ? [] : [n]))
const parts = () => props.items ?? flat(slots.default?.() ?? [])
</script>

<template>
  <span class="dj" :class="{ end }"><span><span v-for="(p, i) in parts()" :key="i" class="dj-i"><template v-if="typeof p === 'string'">{{ p }}</template><component :is="p" v-else /></span></span></span>
</template>

<style>
/* 点宽 0.86em = 原来“ · ”（空格、点、空格）的宽 */
.dj { --dj-w: 0.86em; display: block; overflow-x: clip; }
.dj > span { display: block; margin-inline-start: calc(-1 * var(--dj-w)); }
/* 每项是一个整体（inline-block）：放不下就整项换到下一行；只有一项比整行还宽时才在项内折行，不裁字，与 APP 的 DotLine 一致 */
.dj-i { display: inline-block; box-sizing: border-box; max-width: 100%; padding-inline-start: var(--dj-w); }
.dj-i::before { margin-inline-start: calc(-1 * var(--dj-w)); }
.dj.end .dj-i { padding-inline: 0 var(--dj-w); }
.dj.end .dj-i::after { margin-inline-end: calc(-1 * var(--dj-w)); }
.dj-i::before, .dj.end .dj-i::after { content: "·"; content: "·" / " "; display: inline-block; width: var(--dj-w); text-align: center; } /* slop-ok: 分隔点只是装饰，读屏当空格；画成伪元素，落到行首行尾的才裁得掉 */
.dj.end > span { margin-inline: 0 calc(-1 * var(--dj-w)); }
.dj.end .dj-i::before { content: none; }
</style>
