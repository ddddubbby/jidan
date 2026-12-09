<script setup lang="ts">
import { ref } from 'vue'
import { newPassword } from './password'

// 给别人定密码的输入框（多租户方案 9.3）：新增、重置磅秤员与租户管理员共用。
// 调用方打开表单时预填 newPassword()；明文显示，管理员要念给对方或抄下来。
// 合不合格由调用方用 passwordProblem 判断，原因写在保存按钮上，点了调 focus() 回到这里。
withDefaults(defineProps<{ label?: string }>(), { label: '密码' })
const password = defineModel<string>({ required: true })
const el = ref<HTMLInputElement>()

defineExpose({
  focus: () => el.value?.focus(),
  /** 打开时用：全选预填值，直接输入就是替换，回车就是用它 */
  focusAll: () => {
    el.value?.focus()
    el.value?.select()
  },
})
</script>

<template>
  <div class="pwfield">
    <label class="field">
      <span>{{ label }}</span>
      <input ref="el" v-model="password" class="in" autocomplete="off" autocapitalize="off" spellcheck="false" data-testid="password-input" />
    </label>
    <button type="button" class="btn" @click="password = newPassword()">重新生成</button>
  </div>
</template>

<style>
.pwfield { display: flex; align-items: flex-end; gap: var(--sp-2); }
.pwfield .field { flex: 1; min-width: 0; }
.pwfield .in { letter-spacing: 0.04em; }
</style>
