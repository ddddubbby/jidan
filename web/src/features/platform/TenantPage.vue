<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { errorText } from '../../api/http'
import { adminsOf, listTenants, renameTenant, type Tenant } from '../../api/platform'
import AccountsPanel from '../../ui/AccountsPanel.vue'
import CellEdit from '../basics/CellEdit.vue'
import ChanjetPanel from './ChanjetPanel.vue'

// 平台后台的公司详情（多租户方案 9.2）：名称就地改；这家的管理员（新增、重置密码、停用与启用，与租户 Web 管磅秤员同一套）；
// 这家的好生意连接（ChanjetPanel）
const route = useRoute()
const router = useRouter()
const id = Number(route.params.id)
const admins = adminsOf(id)

const tenant = ref<Tenant>()
const loaded = ref(false)
const error = ref('')

// 没有单取一家的接口，列表只有几十家，从列表里找
async function load() {
  try {
    tenant.value = (await listTenants()).find((t) => t.id === id)
    error.value = tenant.value ? '' : '公司不存在'
  } catch (e) {
    error.value = errorText(e)
  } finally {
    loaded.value = true
  }
}

onMounted(load)

async function rename(name: string) {
  tenant.value = await renameTenant(id, name)
}
</script>

<template>
  <button class="crumb" @click="router.push('/platform/tenants')"><i class="ic ic-back" aria-hidden="true"></i>公司</button>

  <p v-if="error" class="inline-err" role="alert">{{ error }}<button v-if="error !== '公司不存在'" class="btn sm" @click="load()">重试</button></p>

  <template v-if="tenant">
    <div class="top">
      <div>
        <h1 class="tnhead"><CellEdit label="公司名称" :raw="tenant.name ?? ''" kind="text" :save="rename">{{ tenant.name }}</CellEdit><span v-if="!tenant.enabled" class="tag">已停用</span></h1>
      </div>
    </div>

    <section class="tnsec">
      <AccountsPanel noun="管理员" signed-in="管理端" :api="admins" confirm-stop>
        <template #head="{ add }">
          <div class="tnsechd"><h2>管理员</h2><button class="btn" @click="add">新增管理员</button></div>
        </template>
      </AccountsPanel>
    </section>

    <!-- 从列表上的“好生意未填”点进来时直达第一个缺的格子 -->
    <ChanjetPanel :tenant-id="id" :jump="route.hash === '#chanjet'" @state="(s) => tenant && (tenant.chanjet = s)" />
  </template>
</template>

<style>
.tnhead { overflow-wrap: anywhere; }
.tnhead .tag { margin-left: var(--sp-2); }
/* 改名的浮层长在标题里，字号回到正文 */
.tnhead .pop { font-size: var(--fs-sm); line-height: var(--lh-sm); }
.tnsec + .tnsec { margin-top: var(--sp-6); }
.tnsec > p { margin: 0; }
.tnsechd { display: flex; align-items: center; justify-content: space-between; gap: var(--sp-3); min-height: var(--h-btn); margin-bottom: var(--sp-3); }
.tnsechd h2 { font-size: var(--fs-md); line-height: var(--lh-md); }
</style>
