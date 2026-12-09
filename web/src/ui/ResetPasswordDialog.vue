<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Dialog, DialogBackdrop, DialogClose, DialogContent, DialogDescription, DialogTitle } from '@ui-sdk/vue/dialog'
import type { Account, WithPassword } from '../api/accounts'
import { errorText } from '../api/http'
import PasswordField from './PasswordField.vue'
import { newPassword, passwordProblem } from './password'

// 重置一个账号的密码（多租户方案 9.2、9.3）：租户 Web 重置磅秤员、平台重置租户管理员共用。
// 和新增同一个密码框，预填生成的 6 位数字，可以改。
// 打开时全选预填值：回车就用它，直接输入就换成自己定的。外观沿用确认框（.dialog）。
// signedIn 是这个人在哪里登录着（APP、管理端），重置后那里退出登录
const props = defineProps<{ account?: Account; signedIn: string; save: (id: number, password: string) => Promise<WithPassword> }>()
const open = defineModel<boolean>('open', { default: false })
const emit = defineEmits<{ done: [r: WithPassword] }>()

const password = ref('')
const error = ref('')
const busy = ref(false)
const pwField = ref<InstanceType<typeof PasswordField>>()

watch(open, (o) => {
  if (o) {
    password.value = newPassword()
    error.value = ''
    pwField.value?.selectOnNextFocus()
  }
})

const problem = computed(() => passwordProblem(password.value))

async function save() {
  const id = props.account?.id
  if (!id || busy.value) return
  if (problem.value) {
    pwField.value?.focus()
    return
  }
  busy.value = true
  error.value = ''
  try {
    const r = await props.save(id, password.value)
    open.value = false
    emit('done', r)
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogBackdrop class="scrim dscrim" />
    <DialogContent class="dialog">
      <DialogTitle>重置{{ account?.name }}的密码</DialogTitle>
      <DialogDescription as="div" class="dbody">
        <p>{{ account?.name }}正在用的{{ signedIn }}会退出登录，旧密码不能再用</p>
      </DialogDescription>
      <form class="rpform" @submit.prevent="save">
        <PasswordField ref="pwField" v-model="password" label="新密码" select-first-focus />
        <p v-if="error" class="inline-err" role="alert">{{ error }}</p>
      </form>
      <div class="acts">
        <DialogClose class="btn">取消</DialogClose>
        <button v-if="busy" class="btn dark" disabled><span class="spin"></span> 正在重置</button>
        <button v-else-if="problem" class="btn todo" @click="pwField?.focus()">{{ problem }}</button>
        <button v-else class="btn dark" @click="save">重置密码</button>
      </div>
    </DialogContent>
  </Dialog>
</template>

<style>
.rpform { display: grid; gap: var(--sp-2); margin-top: var(--sp-4); }
</style>
