<script setup lang="ts">
import { useRoute } from 'vue-router'
import AppShell from './ui/AppShell.vue'
import PlatformShell from './ui/PlatformShell.vue'
import ToastHost from './ui/ToastHost.vue'

const route = useRoute()
</script>

<template>
  <!-- 第一次跳转还没定下来时 matched 为空，先什么都不画，免得没登录就带着外框发请求。
       两个登录页是同一个组件：按路径重建，免得从一边的登录页跳到另一边时还登录进原来那边 -->
  <RouterView v-if="route.meta.public" :key="route.path" />
  <PlatformShell v-else-if="route.meta.side === 'platform'"><RouterView /></PlatformShell>
  <AppShell v-else-if="route.matched.length"><RouterView /></AppShell>
  <ToastHost />
</template>
