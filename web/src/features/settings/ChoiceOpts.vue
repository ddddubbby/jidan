<script setup lang="ts">
import type { OptionView } from '../../api/options'

// 系统设置页里的一组单选：与同页“单据类型 / 开票”一样是分段按钮，可选值取自注册表；
// desc（可不给）是各项下面的一行小字，只写当前选中的那一项，放在按钮下面
defineProps<{ def: OptionView; desc?: Record<string, string>; label?: string }>()
const model = defineModel<string>({ required: true })
</script>

<template>
  <div class="seg" role="group" :aria-label="label ?? def.name">
    <button v-for="c in def.choices" :key="c.value" type="button" :aria-pressed="model === c.value" @click="model = c.value ?? ''">{{ c.label }}</button>
  </div>
  <p v-if="desc?.[model]" class="note optnote">{{ desc[model] }}</p>
</template>
