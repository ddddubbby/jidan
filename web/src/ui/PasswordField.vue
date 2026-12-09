<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { newPassword } from './password'

// 给别人定密码的输入框（多租户方案 9.3）：新增、重置磅秤员与租户管理员共用。
// 调用方打开表单时预填 newPassword()；明文显示，管理员要念给对方或抄下来。
// 合不合格由调用方用 passwordProblem 判断，原因写在保存按钮上，点了调 focus() 回到这里。
const props = withDefaults(defineProps<{ label?: string; selectFirstFocus?: boolean }>(), { label: '密码' })
const password = defineModel<string>({ required: true })
const el = ref<HTMLInputElement>()
// selectFirstFocus：挂载后第一次获得焦点时全选（对话框打开时自己把焦点放进来，不用管它何时聚焦）
let selectNextFocus = false
onMounted(() => {
  selectNextFocus = props.selectFirstFocus
})

defineExpose({
  focus: () => el.value?.focus(),
  /** 对话框不卸载内容、再次打开时用：下一次获得焦点时全选预填值 */
  selectOnNextFocus: () => {
    selectNextFocus = true
  },
})

function onFocus() {
  if (!selectNextFocus) return
  selectNextFocus = false
  el.value?.select()
}
</script>

<template>
  <div class="pwfield">
    <label class="field">
      <span>{{ label }}</span>
      <input ref="el" v-model="password" class="in" autocomplete="off" autocapitalize="off" spellcheck="false" data-testid="password-input" @focus="onFocus" />
    </label>
    <button type="button" class="btn" @click="password = newPassword()">重新生成</button>
  </div>
</template>

<style>
.pwfield { display: flex; align-items: flex-end; gap: var(--sp-2); }
.pwfield .field { flex: 1; min-width: 0; }
.pwfield .in { letter-spacing: 0.04em; }
</style>
