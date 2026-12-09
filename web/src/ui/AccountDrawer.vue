<script setup lang="ts" generic="R">
import { computed, ref, watch } from 'vue'
import { errorText } from '../api/http'
import Drawer from './Drawer.vue'
import PasswordField from './PasswordField.vue'
import { newPassword, passwordProblem } from './password'

// 新增一个账号：姓名、手机号、密码（原型 drawerAccount；多租户方案 9.2、9.3）。
// 租户 Web 新增磅秤员、平台新增租户管理员、平台新建公司（company：最上面多一格公司名称，下面是首个管理员）共用。
// 密码预填生成的 6 位数字，可以改。保存按钮依次写明还缺什么，点了直达那一格；后端拒绝时显示它的原话。
// 公司重名、手机号被占用这两句原话挂到那一格上（标红、按钮写“换公司名称”“换手机号”），与当场查出的重号一样；改了那一格就恢复
export type NewAccountForm = { company: string; name: string; phone: string; password: string }

const DUP_COMPANY = '已有同名的公司'
const DUP_PHONE = '这个手机号已有账号'

const props = defineProps<{
  /** 抽屉标题，也是填完后保存按钮上的字 */
  title: string
  company?: boolean
  /** 已知被占用的手机号，当场就说；别处占用的由后端回同一句原话 */
  taken?: string[]
  save: (f: NewAccountForm) => Promise<R>
}>()
const open = defineModel<boolean>('open', { default: false })
const emit = defineEmits<{ created: [r: R] }>()

const companyName = ref('')
const name = ref('')
const phone = ref('')
const password = ref('')
const error = ref('')
const busy = ref(false)
const companyEl = ref<HTMLInputElement>()
const nameEl = ref<HTMLInputElement>()
const phoneEl = ref<HTMLInputElement>()
const pwField = ref<InstanceType<typeof PasswordField>>()
/** 后端说已被占用的公司名称与手机号 */
const takenCompanies = ref<string[]>([])
const takenPhones = ref<string[]>([])

watch(open, (o) => {
  if (o) {
    companyName.value = ''
    name.value = ''
    phone.value = ''
    password.value = newPassword()
    error.value = ''
  }
})

const pwProblem = computed(() => passwordProblem(password.value))
const step = computed(() => {
  if (busy.value) return 'busy'
  if (props.company && !companyName.value.trim()) return 'company'
  if (props.company && takenCompanies.value.includes(companyName.value.trim())) return 'dupCompany'
  if (!name.value.trim()) return 'name'
  if (!/^1\d{10}$/.test(phone.value)) return 'phone'
  if (props.taken?.includes(phone.value) || takenPhones.value.includes(phone.value)) return 'dup'
  if (pwProblem.value) return 'pw'
  return 'go'
})

function onPhone() {
  phone.value = phone.value.replace(/\D/g, '').slice(0, 11)
  error.value = ''
}

function next() {
  if (step.value === 'go') save()
  else if (step.value === 'company' || step.value === 'dupCompany') companyEl.value?.focus()
  else if (step.value === 'name') nameEl.value?.focus()
  else if (step.value === 'pw') pwField.value?.focus()
  else phoneEl.value?.focus()
}

async function save() {
  busy.value = true
  error.value = ''
  const f = { company: companyName.value.trim(), name: name.value.trim(), phone: phone.value, password: password.value }
  try {
    const r = await props.save(f)
    open.value = false
    emit('created', r)
  } catch (e) {
    const text = errorText(e)
    if (text === DUP_COMPANY) takenCompanies.value.push(f.company)
    else if (text === DUP_PHONE) takenPhones.value.push(f.phone)
    else error.value = text
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Drawer v-model:open="open" :title="title">
    <form class="formgrid" @submit.prevent="next">
      <template v-if="company">
        <label class="field">
          <span>公司名称</span>
          <input ref="companyEl" v-model="companyName" class="in" :class="{ bad: step === 'dupCompany' }" autocomplete="off" autofocus @input="error = ''" />
        </label>
        <p v-if="step === 'dupCompany'" class="inline-err" role="alert">{{ DUP_COMPANY }}</p>
        <h3 class="acsub">首个管理员</h3>
      </template>
      <label class="field">
        <span>姓名</span>
        <input ref="nameEl" v-model="name" class="in" autocomplete="off" :autofocus="!company" @input="error = ''" />
      </label>
      <label class="field">
        <span>手机号（登录名）</span>
        <input ref="phoneEl" v-model="phone" class="in num" :class="{ bad: step === 'dup' }" inputmode="numeric" autocomplete="off" @input="onPhone" />
      </label>
      <p v-if="step === 'dup'" class="inline-err" role="alert">{{ DUP_PHONE }}</p>
      <PasswordField ref="pwField" v-model="password" @update:model-value="error = ''" />
      <p v-if="error" class="inline-err" role="alert">{{ error }}</p>
    </form>
    <template #foot>
      <button v-if="step === 'busy'" class="btn primary" disabled><span class="spin"></span> 正在{{ title }}</button>
      <button v-else-if="step === 'company'" class="btn todo" @click="companyEl?.focus()">填写公司名称</button>
      <button v-else-if="step === 'dupCompany'" class="btn fix" @click="companyEl?.focus()">换公司名称</button>
      <button v-else-if="step === 'name'" class="btn todo" @click="nameEl?.focus()">{{ company ? '填写管理员姓名' : '填写姓名' }}</button>
      <button v-else-if="step === 'phone'" class="btn todo" @click="phoneEl?.focus()">填写 11 位手机号</button>
      <button v-else-if="step === 'dup'" class="btn fix" @click="phoneEl?.focus()">换手机号</button>
      <button v-else-if="step === 'pw'" class="btn todo" @click="pwField?.focus()">{{ pwProblem }}</button>
      <button v-else class="btn primary" @click="save">{{ title }}</button>
    </template>
  </Drawer>
</template>

<style>
.acsub { margin-top: var(--sp-2); font-size: var(--fs-md); line-height: var(--lh-md); }
</style>
