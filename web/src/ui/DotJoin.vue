<script setup lang="ts">
// 几项并列的小字（规则打包了什么、均重怎么来的）：项与项之间“ · ”，每一项整体不断开，放不下只在项与项之间折行
defineProps<{ items: string[] }>()
</script>

<template>
  <span><template v-for="(t, i) in items" :key="i"><template v-if="i"> · </template><span class="nb">{{ t }}</span></template></span>
</template>
