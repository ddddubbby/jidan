<script setup lang="ts">
import { nextTick, ref } from 'vue'
import Num from '../../ui/Num.vue'

// 逐箱净重录入表（WEB-06，原型 boxTable / addBoxes）：一箱一回车；也可粘贴一整列（Excel 复制来的多行）。
// 箱序号按录入顺序自动编号，删一箱后后面的往前排。净重单位是斤，最多两位小数。
const boxes = defineModel<number[]>({ required: true })

const addEl = ref<HTMLInputElement | null>(null)
// 正在改的那一行的输入框（v-for 里的 ref 是数组，用函数形式只记最新一个）
let editEl: HTMLInputElement | null = null
const setEdit = (el: unknown) => { if (el) editEl = el as HTMLInputElement }
const pasteEl = ref<HTMLTextAreaElement | null>(null)
const add = ref('')
const addErr = ref('')
const editing = ref(-1)
const editVal = ref('')
const editBad = ref(false)
const paste = ref(false)
const pasteText = ref('')

const validJin = (v: string) => /^\d{1,3}(\.\d{1,2})?$/.test(v.trim()) && parseFloat(v) > 0
const jin = (n: number) => String(Math.round(n * 100) / 100)

/** 一次可以给多箱：按换行、空格、逗号拆开；有一个不合法就一箱都不加，并指出是哪个 */
function addBoxes(text: string): boolean {
  const parts = text.split(/[\s,，、;；]+/).filter(Boolean)
  if (!parts.length) return false
  const bad = parts.find((p) => !validJin(p))
  if (bad) {
    addErr.value = `“${bad}”不是有效的净重`
    return false
  }
  boxes.value = [...boxes.value, ...parts.map((p) => Math.round(parseFloat(p) * 100) / 100)]
  addErr.value = ''
  return true
}

function onAddEnter() {
  if (addBoxes(add.value)) add.value = ''
  addEl.value?.scrollIntoView({ block: 'nearest' })
}

// 粘贴：输入框里粘进多个数时一次加完；单个数照常粘进输入框，回车再加
function onAddPaste(e: ClipboardEvent) {
  const txt = e.clipboardData?.getData('text') ?? ''
  if (!/[\s,，]/.test(txt.trim())) return
  e.preventDefault()
  addBoxes(txt)
  add.value = ''
}

function togglePaste() {
  paste.value = !paste.value
  if (paste.value) nextTick(() => pasteEl.value?.focus())
}
function onPasteBox(e: ClipboardEvent) {
  e.preventDefault()
  const txt = e.clipboardData?.getData('text') ?? ''
  commitPaste(txt)
}
function commitPaste(text: string) {
  if (addBoxes(text)) {
    pasteText.value = ''
    paste.value = false
    nextTick(() => addEl.value?.focus())
  } else if (addErr.value) {
    pasteText.value = text
  }
}

function startEdit(i: number) {
  editing.value = i
  editVal.value = jin(boxes.value[i])
  editBad.value = false
  nextTick(() => {
    editEl?.focus()
    editEl?.select()
  })
}
function saveEdit() {
  if (!validJin(editVal.value)) {
    editBad.value = true
    editEl?.focus()
    return
  }
  const next = boxes.value.slice()
  next[editing.value] = Math.round(parseFloat(editVal.value) * 100) / 100
  boxes.value = next
  editing.value = -1
  addEl.value?.focus()
}
const cancelEdit = () => (editing.value = -1)

function remove(i: number) {
  boxes.value = boxes.value.filter((_, j) => j !== i)
  if (editing.value >= 0) editing.value = -1
}

defineExpose({ focus: () => addEl.value?.focus() })
</script>

<template>
  <table class="t boxes">
    <thead>
      <tr><th class="seqc">箱序号</th><th>净重</th><th class="r"></th></tr>
    </thead>
    <tbody>
      <tr v-for="(n, i) in boxes" :key="i">
        <td class="num seqc">第 {{ i + 1 }} 箱</td>
        <td>
          <input
            v-if="editing === i"
            :ref="setEdit"
            v-model="editVal"
            class="in edin"
            :class="{ bad: editBad }"
            inputmode="decimal"
            :aria-label="`第 ${i + 1} 箱净重`"
            @keydown.enter.prevent="saveEdit"
            @keydown.esc.prevent="cancelEdit"
            @input="editBad = false"
          />
          <button v-else class="netbtn" :aria-label="`改第 ${i + 1} 箱净重`" @click="startEdit(i)"><Num :value="jin(n)" unit="斤" /></button>
          <span v-if="editing === i" class="netbtn edsz" aria-hidden="true"><Num :value="jin(n)" unit="斤" /></span>
        </td>
        <td class="r nb">
          <button v-if="editing !== i" class="btn sm ghost del" :aria-label="`删除第 ${i + 1} 箱`" @click="remove(i)">删除</button>
        </td>
      </tr>
      <tr class="addrow">
        <td class="num muted seqc">第 {{ boxes.length + 1 }} 箱</td>
        <td colspan="2">
          <span class="setrow tight">
            <input
              ref="addEl"
              v-model="add"
              class="in"
              :class="{ bad: !!addErr }"
              inputmode="decimal"
              placeholder="净重，回车添加"
              autocomplete="off"
              :aria-label="`第 ${boxes.length + 1} 箱净重`"
              @keydown.enter.prevent="onAddEnter"
              @paste="onAddPaste"
              @input="addErr = ''"
            />
            <button class="btn sm ghost" :aria-expanded="paste" @click="togglePaste">粘贴一列</button>
            <span class="inline-err" role="alert">{{ addErr }}</span>
          </span>
          <template v-if="paste">
            <textarea
              ref="pasteEl"
              v-model="pasteText"
              class="pastebox"
              aria-label="粘贴一列净重"
              placeholder="46.5&#10;45.8&#10;46"
              @paste="onPasteBox"
            ></textarea>
            <button class="btn sm pastego" :disabled="!pasteText.trim()" @click="commitPaste(pasteText)">加入这些箱</button>
          </template>
        </td>
      </tr>
    </tbody>
  </table>
</template>

<style>
.t.boxes td { height: var(--h-row); padding: var(--sp-1) var(--sp-3); }
@media (max-width: 639px) {
  .t.boxes td { padding-inline: var(--sp-2); }
  /* 手机上“粘贴一列”放在录入框下面，字与录入框的左缘对齐（按钮的透明边 1、内边距 12，录入框探出 8） */
  .boxes .addrow .setrow.tight { flex-direction: column; align-items: flex-start; gap: var(--sp-1); }
  .boxes .addrow .setrow.tight > .btn.ghost { margin-left: calc(-1 * (1px + var(--sp-3) + var(--sp-2))); }
}
.boxes .seqc { width: 96px; white-space: nowrap; color: var(--ink-2); }
/* 可点改的净重：数字加单位一条连续的虚下划线。下划线画在 .nv 的下边框上，不用 text-decoration：
   数字（Inter）和单位（中文字体）是两段字，text-decoration 各画各的，虚线在交界处断开 */
.netbtn { padding: var(--sp-1) var(--sp-2); margin-left: calc(-1 * var(--sp-2)); border: 0; border-radius: var(--r-sm); background: none; font-weight: var(--fw-title); font-variant-numeric: tabular-nums; transition: background-color var(--t-hover) var(--ease-out); }
.netbtn > .nv { padding-bottom: 2px; border-bottom: 1px dashed var(--edge); transition: border-color var(--t-hover) var(--ease-out); }
@media (hover: hover) { .netbtn:hover { background: var(--sunken); } .netbtn:hover > .nv { border-bottom-color: var(--ink); } }
/* 净重一列文字对齐：表头、各箱净重、正在改的数、录入框的占位与输入，都从同一条竖线起；
   输入框、粘贴框、“加入这些箱”的边框往左探出 8，框里的字正好落在这条线上（净重按钮悬停时的底色也是这样探出去的） */
.boxes .edin, .boxes .addrow input.in, .boxes .pastebox, .boxes .pastego { margin-left: calc(-1 * var(--sp-2)); }
.boxes .edin, .boxes .addrow input.in, .boxes .pastebox { padding-left: calc(var(--sp-2) - 1px); }
.boxes .pastebox { width: calc(100% + var(--sp-2)); }
.boxes .edin { height: var(--h-btn-sm); width: 110px; }
/* 手机上改净重的输入框不撑列宽（自身宽 0），最小宽度取这一格的宽再加左边探出去的 8：列宽由各箱的数定，改与不改各列不跳 */
@media (max-width: 639px) { .boxes .edin { width: 0; min-width: calc(100% + var(--sp-2)); } }
/* 正在改的那箱的数留一个看不见、不占高的影子（放在格子最后），这一格撑出的列宽和不改时一样 */
.boxes .edsz { display: block; height: 0; padding-block: 0; overflow: hidden; visibility: hidden; }
.boxes .del { opacity: 0; color: var(--ink-2); transition: opacity var(--t-hover) var(--ease-out); }
.boxes tr:focus-within .del { opacity: 1; }
@media (hover: hover) { .boxes tr:hover .del { opacity: 1; } }
@media (hover: none) { .boxes .del { opacity: 1; } }
.addrow td { background: var(--sunken); }
/* 录入行展开粘贴框后变高：“第 N 箱”贴顶，与输入框同一行 */
.boxes .addrow td { vertical-align: top; }
.boxes .addrow td.seqc { padding-top: calc(var(--sp-1) + (var(--h-btn-sm) - var(--lh-sm)) / 2); }
.boxes .addrow input.in { width: 200px; height: var(--h-btn-sm); }
.setrow.tight { gap: var(--sp-2); }
/* 粘贴框是普通输入框：1px 实线控件描边，聚焦时只多一圈焦点环；示例占位字用不可用字色，不像已填的值 */
.pastebox { display: block; width: 100%; min-height: 96px; margin-top: var(--sp-2); padding: var(--sp-2) var(--sp-3); border: var(--ctl); border-radius: var(--r-sm); background: var(--surface); resize: vertical; font-variant-numeric: tabular-nums; transition: border-color var(--t-hover) var(--ease-out); }
@media (hover: hover) { .pastebox:hover { border-color: var(--ink-2); } }
.pastebox:focus-visible { border-color: var(--ink); }
.pastebox::placeholder { color: var(--disabled-ink); }
.pastego { margin-top: var(--sp-2); }
@media (prefers-reduced-motion: reduce) { .netbtn, .netbtn > .nv, .boxes .del, .pastebox { transition: none !important; } }
</style>
