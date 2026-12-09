<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { createAccount, type Account, type WithPassword } from '../../api/accounts'
import { errorText } from '../../api/http'
import Drawer from '../../ui/Drawer.vue'
import PasswordField from '../../ui/PasswordField.vue'
import { newPassword, passwordProblem } from '../../ui/password'

// 原型 drawerAccount：新增磅秤员。密码预填生成的 6 位数字，可以改（多租户方案 9.3）。
// 保存按钮依次写明还缺什么，点了直达那一格。
const props = defineProps<{ accounts: Account[] }>()
const open = defineModel<boolean>('open', { default: false })
const emit = defineEmits<{ created: [r: WithPassword] }>()

const name = ref('')
const phone = ref('')
const password = ref('')
const error = ref('')
const busy = ref(false)
const nameEl = ref<HTMLInputElement>()
const phoneEl = ref<HTMLInputElement>()
const pwField = ref<InstanceType<typeof PasswordField>>()

watch(open, (o) => {
  if (o) {
    name.value = ''
    phone.value = ''
    password.value = newPassword()
    error.value = ''
  }
})

const pwProblem = computed(() => passwordProblem(password.value))
const step = computed(() => {
  if (busy.value) return 'busy'
  if (!name.value.trim()) return 'name'
  if (!/^1\d{10}$/.test(phone.value)) return 'phone'
  if (props.accounts.some((a) => a.phone === phone.value)) return 'dup'
  if (pwProblem.value) return 'pw'
  return 'go'
})

function onPhone() {
  phone.value = phone.value.replace(/\D/g, '').slice(0, 11)
  error.value = ''
}

function next() {
  if (step.value === 'go') save()
  else if (step.value === 'name') nameEl.value?.focus()
  else if (step.value === 'pw') pwField.value?.focus()
  else phoneEl.value?.focus()
}

async function save() {
  busy.value = true
  error.value = ''
  try {
    const r = await createAccount(name.value.trim(), phone.value, password.value)
    open.value = false
    emit('created', r)
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Drawer v-model:open="open" title="新增磅秤员">
    <form class="formgrid" @submit.prevent="next">
      <label class="field">
        <span>姓名</span>
        <input ref="nameEl" v-model="name" class="in" autocomplete="off" autofocus @input="error = ''" />
      </label>
      <label class="field">
        <span>手机号（登录名）</span>
        <input ref="phoneEl" v-model="phone" class="in num" :class="{ bad: step === 'dup' }" inputmode="numeric" autocomplete="off" @input="onPhone" />
      </label>
      <p v-if="step === 'dup'" class="inline-err" role="alert">这个手机号已有账号</p>
      <PasswordField ref="pwField" v-model="password" />
      <p v-if="error" class="inline-err" role="alert">{{ error }}</p>
    </form>
    <template #foot>
      <button v-if="step === 'busy'" class="btn primary" disabled><span class="spin"></span> 正在新增</button>
      <button v-else-if="step === 'name'" class="btn todo" @click="nameEl?.focus()">填写姓名</button>
      <button v-else-if="step === 'phone'" class="btn todo" @click="phoneEl?.focus()">填写 11 位手机号</button>
      <button v-else-if="step === 'dup'" class="btn fix" @click="phoneEl?.focus()">换手机号</button>
      <button v-else-if="step === 'pw'" class="btn todo" @click="pwField?.focus()">{{ pwProblem }}</button>
      <button v-else class="btn primary" @click="save">新增磅秤员</button>
    </template>
  </Drawer>
</template>
