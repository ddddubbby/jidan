<script setup lang="ts">
import { ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import ConfirmDialog from './ConfirmDialog.vue'
import { fmtPhone } from './phone'

// 只显示一次的密码（v7 WEB-10；多租户方案 9.2、9.3）：新增、重置磅秤员与租户管理员，平台新建公司，都用这一个提示框。
// 只有点“完成”才关：点遮罩、Esc 都不关；显示着时浏览器后退等离开这一页的跳转不生效，留在原页、框还在。
// 空格显示成 ␣ 并注明，长密码在框里折行；复制的是原值。
// 用法：ref 拿到后调 show({ title, name, phone, password })
type Shown = { title: string; name: string; phone: string; password: string }
const shown = ref<Shown>({ title: '', name: '', phone: '', password: '' })
const open = ref(false)
const copyState = ref<'' | 'ok' | 'fail'>('')

onBeforeRouteLeave(() => !open.value)

defineExpose({
  show(s: Shown) {
    shown.value = s
    copyState.value = ''
    open.value = true
  },
})

// 部署在 http 的内网地址时没有 navigator.clipboard，退回选中文字再复制
async function copy() {
  const text = shown.value.password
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
</script>

<template>
  <ConfirmDialog v-model:open="open" :title="shown.title" confirm-text="完成" hide-cancel :dismissible="false">
    <p>{{ shown.name }} · <span class="num nb">{{ fmtPhone(shown.phone) }}</span></p>
    <div class="pwshow">
      <b data-testid="initial-password" :title="shown.password">{{ shown.password.replaceAll(' ', '␣') }}</b>
      <button class="btn sm" @click="copy">{{ copyState === 'ok' ? '已复制' : copyState === 'fail' ? '复制失败，手动抄下' : '复制' }}</button>
    </div>
    <p class="note">只显示这一次<template v-if="shown.password.includes(' ')">，␣ 是空格</template></p>
  </ConfirmDialog>
</template>

<style>
.pwshow { display: flex; align-items: center; gap: var(--sp-3); margin: var(--sp-4) 0 0; flex-wrap: wrap; }
.pwshow b { min-width: 0; overflow-wrap: anywhere; font-size: var(--fs-xl); line-height: var(--lh-xl); letter-spacing: 0.08em; font-variant-numeric: tabular-nums; }
</style>
