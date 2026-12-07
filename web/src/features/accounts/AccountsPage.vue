<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { listAccounts, resetPassword, setAccountEnabled, type Account, type WithPassword } from '../../api/accounts'
import { errorText } from '../../api/http'
import ConfirmDialog from '../../ui/ConfirmDialog.vue'
import { dot } from '../../ui/date'
import { fmtPhone } from '../../ui/phone'
import { toast } from '../../ui/toast'
import AccountDrawer from './AccountDrawer.vue'

// 原型 pageAccounts：磅秤员账号。初始密码与重置后的新密码由后端生成，只在这一次响应里出现，
// 这里用一个只有“完成”的提示框显示，可复制。
const accounts = ref<Account[]>([])
const loaded = ref(false)
const error = ref('')
const drawer = ref(false)

const resetting = ref<Account>()
const resetOpen = ref(false)
const shown = ref<{ title: string; name: string; phone: string; password: string }>()
const pwOpen = ref(false)
const copyState = ref<'' | 'ok' | 'fail'>('')

async function load() {
  try {
    accounts.value = await listAccounts()
    error.value = ''
  } catch (e) {
    error.value = errorText(e)
  } finally {
    loaded.value = true
  }
}
onMounted(load)

function showPassword(title: string, a: Account | undefined, r: WithPassword) {
  shown.value = { title, name: a?.name ?? '', phone: a?.phone ?? '', password: r.password ?? '' }
  copyState.value = ''
  pwOpen.value = true
}

async function onCreated(r: WithPassword) {
  await load()
  showPassword(`已新增${r.account?.name ?? ''}`, r.account, r)
}

function askReset(a: Account) {
  resetting.value = a
  resetOpen.value = true
}

async function doReset() {
  const a = resetting.value
  if (!a?.id) return
  try {
    const r = await resetPassword(a.id)
    showPassword(`已重置${a.name}的密码`, a, r)
  } catch (e) {
    toast(errorText(e))
  }
}

async function toggle(a: Account) {
  if (!a.id) return
  try {
    const next = await setAccountEnabled(a.id, !a.enabled)
    Object.assign(a, next)
    toast(next.enabled ? `已启用${a.name}` : `已停用${a.name}，其 APP 登录失效`)
  } catch (e) {
    toast(errorText(e))
  }
}

// 部署在 http 的内网地址时没有 navigator.clipboard，退回选中文字再复制
async function copy() {
  const text = shown.value?.password ?? ''
  try {
    await navigator.clipboard.writeText(text)
    copyState.value = 'ok'
  } catch {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.select()
    try {
      copyState.value = document.execCommand('copy') ? 'ok' : 'fail'
    } catch {
      copyState.value = 'fail'
    }
    ta.remove()
  }
}

const when = (t?: string) => (t ? dot(t.replace('T', ' ').slice(0, 16)) : '—')
</script>

<template>
  <div class="top narrow">
    <div><h1>磅秤员账号</h1></div>
    <div class="acts"><button class="btn dark" @click="drawer = true">新增磅秤员</button></div>
  </div>

  <div v-if="error" class="result err narrow" role="alert">{{ error }}</div>

  <table class="t narrow">
    <thead>
      <tr><th>姓名</th><th>手机号（登录名）</th><th class="narrowhide">最近登录</th><th>状态</th><th class="r"></th></tr>
    </thead>
    <tbody>
      <tr v-for="a in accounts" :key="a.id">
        <td class="acname"><b>{{ a.name }}</b></td>
        <td class="num nb">{{ fmtPhone(a.phone ?? '') }}</td>
        <td class="num muted nb narrowhide">{{ when(a.lastLoginAt) }}</td>
        <td><span v-if="a.enabled" class="stx">启用</span><span v-else class="pill off">已停用</span></td>
        <td class="r nb">
          <span class="acops">
            <button class="link" @click="askReset(a)">重置密码</button>
            <button class="link" @click="toggle(a)">{{ a.enabled ? '停用' : '启用' }}</button>
          </span>
        </td>
      </tr>
      <tr v-if="loaded && !accounts.length">
        <td colspan="5" class="empty">
          还没有磅秤员账号
          <div class="acts"><button class="btn primary" @click="drawer = true">新增磅秤员</button></div>
        </td>
      </tr>
    </tbody>
  </table>

  <AccountDrawer v-model:open="drawer" :accounts="accounts" @created="onCreated" />

  <ConfirmDialog v-model:open="resetOpen" :title="`重置${resetting?.name ?? ''}的密码？`" confirm-text="重置密码" tone="dark" @confirm="doReset">
    <p>{{ resetting?.name }}正在用的 APP 会退出登录，旧密码不能再用</p>
  </ConfirmDialog>

  <ConfirmDialog v-model:open="pwOpen" :title="shown?.title ?? ''" confirm-text="完成" hide-cancel>
    <p>{{ shown?.name }} · <span class="num">{{ fmtPhone(shown?.phone ?? '') }}</span></p>
    <div class="pwshow">
      <b data-testid="initial-password">{{ shown?.password }}</b>
      <button class="btn sm" @click="copy">{{ copyState === 'ok' ? '已复制' : copyState === 'fail' ? '复制失败，手动抄下' : '复制' }}</button>
    </div>
    <p class="note">只显示这一次</p>
  </ConfirmDialog>
</template>


<style>
/* 姓名可能很长：在格子里换行，但不窄到一行一个字；窄屏时最近登录先让位 */
.acname { min-width: 9em; overflow-wrap: anywhere; }
.acname b { font-weight: var(--fw-label); }
.acops { display: inline-flex; align-items: center; gap: var(--sp-4); }
/* 启用是常态，只是次级字；已停用是例外，装成不可用底的标签，一眼分开 */
.pill.off { border-color: transparent; background: var(--disabled-bg); }
@media (max-width: 639px) {
  /* 手机上两个操作上下叠放，姓名不再撑宽：整行放得进一屏，操作完整可见 */
  .acname { min-width: 0; }
  .acops { flex-direction: column; align-items: flex-end; gap: var(--sp-1); }
}
.pwshow { display: flex; align-items: center; gap: var(--sp-3); margin: var(--sp-4) 0 0; flex-wrap: wrap; }
.pwshow b { font-size: var(--fs-xl); line-height: var(--lh-xl); letter-spacing: 0.08em; font-variant-numeric: tabular-nums; }
</style>
