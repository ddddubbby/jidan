<script setup lang="ts">
import { onMounted, ref } from 'vue'
import type { Account, WithPassword } from '../api/accounts'
import { errorText } from '../api/http'
import AccountDrawer, { type NewAccountForm } from './AccountDrawer.vue'
import ConfirmDialog from './ConfirmDialog.vue'
import { dotTime } from './date'
import PasswordOnce from './PasswordOnce.vue'
import { fmtPhone } from './phone'
import ResetPasswordDialog from './ResetPasswordDialog.vue'
import { toast } from './toast'

// 一级管下一级的账号（原型 pageAccounts；多租户方案 2.1、9.2、9.3）：租户 Web 管本公司的磅秤员，平台管某家公司的管理员。
// 列表、新增、重置密码、停用与启用；初始密码与重置后的新密码由上一级在密码框里定（预填生成的 6 位数字），
// 保存后用一个只有“完成”的提示框再显示一次，可复制。
// noun 是这一级的叫法（磅秤员、管理员），signedIn 是他们在哪里登录（APP、管理端）。head 插槽放标题，拿到 add 打开新增。
// confirmStop：停用前先确认（平台停用管理员）；不传时一点即停用（磅秤员，随时可以再启用）
export type AccountsApi = {
  list: () => Promise<Account[]>
  create: (name: string, phone: string, password: string) => Promise<WithPassword>
  reset: (id: number, password: string) => Promise<WithPassword>
  setEnabled: (id: number, enabled: boolean) => Promise<Account>
}
const props = defineProps<{ noun: string; signedIn: string; api: AccountsApi; confirmStop?: boolean }>()
// 夹在中文里的英文词两边留空格：“其 APP 登录失效”“其管理端登录失效”
const where = /^[A-Za-z]/.test(props.signedIn) ? ` ${props.signedIn} ` : props.signedIn

const accounts = ref<Account[]>([])
const loaded = ref(false)
const error = ref('')
const drawer = ref(false)

const resetting = ref<Account>()
const resetOpen = ref(false)
const stopping = ref<Account>()
const stopOpen = ref(false)
const once = ref<InstanceType<typeof PasswordOnce>>()

async function load() {
  try {
    accounts.value = await props.api.list()
    error.value = ''
  } catch (e) {
    error.value = errorText(e)
  } finally {
    loaded.value = true
  }
}
onMounted(load)

function showPassword(title: string, r: WithPassword) {
  once.value?.show({ title, name: r.account?.name ?? '', phone: r.account?.phone ?? '', password: r.password ?? '' })
}

const create = (f: NewAccountForm) => props.api.create(f.name, f.phone, f.password)

async function onCreated(r: WithPassword) {
  await load()
  showPassword(`已新增${r.account?.name ?? ''}`, r)
}

function askReset(a: Account) {
  resetting.value = a
  resetOpen.value = true
}

function onReset(r: WithPassword) {
  showPassword(`已重置${r.account?.name ?? ''}的密码`, r)
}

function askToggle(a: Account) {
  if (!a.enabled || !props.confirmStop) return toggle(a)
  stopping.value = a
  stopOpen.value = true
}

async function toggle(a: Account) {
  if (!a.id) return
  try {
    const next = await props.api.setEnabled(a.id, !a.enabled)
    Object.assign(a, next)
    toast(next.enabled ? `已启用${a.name}` : `已停用${a.name}，其${where}登录失效`)
  } catch (e) {
    toast(errorText(e))
  }
}
</script>

<template>
  <slot name="head" :add="() => (drawer = true)" />

  <div v-if="error" class="result err" role="alert">{{ error }}</div>

  <table class="t">
    <thead>
      <tr><th>姓名</th><th>手机号（登录名）</th><th class="narrowhide">最近登录</th><th>状态</th><th class="r"></th></tr>
    </thead>
    <tbody>
      <tr v-for="a in accounts" :key="a.id">
        <td class="acname"><b>{{ a.name }}</b></td>
        <td class="num nb">{{ fmtPhone(a.phone ?? '') }}</td>
        <td class="num muted nb narrowhide">{{ dotTime(a.lastLoginAt) }}</td>
        <td><span :class="a.enabled ? 'nb' : 'stx'">{{ a.enabled ? '启用' : '已停用' }}</span></td>
        <td class="r nb">
          <span class="acops">
            <button class="link" @click="askReset(a)">重置密码</button>
            <button class="link" @click="askToggle(a)">{{ a.enabled ? '停用' : '启用' }}</button>
          </span>
        </td>
      </tr>
      <tr v-if="loaded && !accounts.length">
        <td colspan="5" class="empty">
          还没有{{ noun }}账号
          <div class="acts"><button class="btn primary" @click="drawer = true">新增{{ noun }}</button></div>
        </td>
      </tr>
    </tbody>
  </table>

  <AccountDrawer v-model:open="drawer" :title="`新增${noun}`" :taken="accounts.map((a) => a.phone ?? '')" :save="create" @created="onCreated" />

  <ResetPasswordDialog v-model:open="resetOpen" :account="resetting" :signed-in="where" :save="api.reset" @done="onReset" />

  <ConfirmDialog v-if="confirmStop" v-model:open="stopOpen" :title="`停用${stopping?.name ?? ''}？`" confirm-text="停用" tone="dark" focus-cancel @confirm="stopping && toggle(stopping)">
    <p>{{ stopping?.name }}将立即无法登录{{ where }}</p>
  </ConfirmDialog>

  <PasswordOnce ref="once" />
</template>

<style>
/* 姓名可能很长：在格子里换行，但不窄到一行一个字；窄屏时最近登录先让位 */
.acname { min-width: 9em; overflow-wrap: anywhere; }
.acname b { font-weight: var(--fw-label); }
.acops { display: inline-flex; align-items: center; gap: var(--sp-4); }
@media (max-width: 639px) {
  /* 手机上两个操作上下叠放，姓名不再撑宽：整行放得进一屏，操作完整可见；上下拉开，手指不会点错 */
  .acname { min-width: 0; }
  .acops { flex-direction: column; align-items: flex-end; gap: var(--sp-3); }
}
</style>
