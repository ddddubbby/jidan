<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Dialog, DialogBackdrop, DialogClose, DialogContent, DialogDescription, DialogTitle } from '@ui-sdk/vue/dialog'
import { resetPassword, type Account, type WithPassword } from '../../api/accounts'
import { errorText } from '../../api/http'
import PasswordField from '../../ui/PasswordField.vue'
import { newPassword, passwordProblem } from '../../ui/password'

// 重置磅秤员密码（多租户方案 9.3）：和新增同一个密码框，预填生成的 6 位数字，可以改。
// 打开时全选预填值：回车就用它，直接输入就换成自己定的。外观沿用确认框（.dialog）。
const props = defineProps<{ account?: Account }>()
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
    const r = await resetPassword(id, password.value)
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
  <Dialog v-model:open="open" @open-change-complete="(o: boolean) => o && pwField?.focusAll()">
    <DialogBackdrop class="scrim dscrim" />
    <DialogContent class="dialog">
      <DialogTitle>重置{{ account?.name }}的密码</DialogTitle>
      <DialogDescription as="div" class="dbody">
        <p>{{ account?.name }}正在用的 APP 会退出登录，旧密码不能再用</p>
      </DialogDescription>
      <form class="rpform" @submit.prevent="save">
        <PasswordField ref="pwField" v-model="password" label="新密码" />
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
