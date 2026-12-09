<script setup lang="ts">
import brandMark from '../assets/brand.png'
import { useRouter } from 'vue-router'
import { sides } from '../api/auth'

// 平台后台的外框（多租户方案 9.2）：只有公司这一处要管，不要侧栏导航；页顶一条，左边品牌，右边登录人与退出。
// 不取租户 Web 的导航提示（/meta），平台的 token 也调不了它
const router = useRouter()
const session = sides.platform.session()

function logout() {
  session.clear()
  router.replace(sides.platform.login)
}
</script>

<template>
  <div class="pshell">
    <header class="phead">
      <RouterLink class="brand" :to="sides.platform.home"><img class="mark" :src="brandMark" alt="" /><span><b>收蛋</b><small>平台后台</small></span></RouterLink>
      <div class="me">
        <b>{{ session.name }}</b>
        <button @click="logout">退出登录</button>
      </div>
    </header>
    <main class="main" id="main"><slot /></main>
  </div>
</template>

<style>
.pshell { min-height: 100vh; background: var(--bg); }
.phead { display: flex; align-items: center; justify-content: space-between; gap: var(--sp-3); padding: var(--sp-3) var(--sp-6); background: var(--surface); border-bottom: var(--hair); }
.phead .brand { padding: 0; color: inherit; text-decoration: none; }
.phead .me { display: flex; align-items: baseline; gap: var(--sp-3); min-width: 0; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
.phead .me b { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: var(--fs-sm); line-height: var(--lh-sm); color: var(--ink); }
.phead .me button { flex: none; padding: 0; border: 0; background: none; color: var(--ink-2); text-decoration: underline; text-decoration-color: var(--edge); text-underline-offset: 3px; }
@media (hover: hover) { .phead .me button:hover { color: var(--ink); text-decoration-color: var(--ink); } }
@media (max-width: 1099px) { .phead { padding-inline: var(--sp-5); } }
@media (max-width: 639px) {
  .phead { padding-inline: var(--sp-4); }
  .phead .brand .mark { width: 28px; height: 28px; }
}
</style>
