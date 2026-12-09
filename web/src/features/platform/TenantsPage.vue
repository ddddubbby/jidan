<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { errorText } from '../../api/http'
import { chanjetText, createTenant, listTenants, setTenantEnabled, type CreatedTenant, type Tenant } from '../../api/platform'
import AccountDrawer, { type NewAccountForm } from '../../ui/AccountDrawer.vue'
import ConfirmDialog from '../../ui/ConfirmDialog.vue'
import { dotTime } from '../../ui/date'
import DotJoin from '../../ui/DotJoin.vue'
import PasswordOnce from '../../ui/PasswordOnce.vue'
import { toast } from '../../ui/toast'

// 平台后台的公司列表（多租户方案 9.2）：一行一家，点行进详情。停用的整行变灰、标“已停用”。
// 停用先确认，写明会有几个账号立即登录不了；恢复不用确认。新建公司在抽屉里连同首个管理员一起建，建好后显示一次密码
const router = useRouter()
const tenants = ref<Tenant[]>([])
const loaded = ref(false)
const error = ref('')
const drawer = ref(false)
const stopping = ref<Tenant>()
const stopOpen = ref(false)
const once = ref<InstanceType<typeof PasswordOnce>>()

async function load() {
  try {
    tenants.value = await listTenants()
    error.value = ''
  } catch (e) {
    error.value = errorText(e)
  } finally {
    loaded.value = true
  }
}
onMounted(load)

const open = (t: Tenant) => router.push(`/platform/tenants/${t.id}`)
/** 停用后立即登录不了的人数：启用着的管理员与磅秤员（接口只数启用的） */
const people = (t?: Tenant) => (t?.adminCount ?? 0) + (t?.scaleCount ?? 0)

const create = (f: NewAccountForm) => createTenant(f.company, { name: f.name, phone: f.phone, password: f.password })

async function onCreated(r: CreatedTenant) {
  await load()
  once.value?.show({ title: `已新建${r.tenant?.name ?? ''}`, name: r.account?.name ?? '', phone: r.account?.phone ?? '', password: r.password ?? '' })
}

function askStop(t: Tenant) {
  stopping.value = t
  stopOpen.value = true
}

async function setEnabled(t: Tenant, enabled: boolean) {
  if (t.id == null) return
  try {
    Object.assign(t, await setTenantEnabled(t.id, enabled))
    toast(enabled ? `已恢复${t.name}` : `已停用${t.name}`)
  } catch (e) {
    toast(errorText(e))
  }
}
</script>

<template>
  <div class="top">
    <div><h1>公司</h1></div>
    <div class="acts"><button class="btn dark" @click="drawer = true">新建公司</button></div>
  </div>

  <p v-if="error" class="inline-err" role="alert">{{ error }}<button class="btn sm" @click="load()">重试</button></p>

  <table v-if="tenants.length" class="t tnt">
    <thead>
      <tr><th>公司</th><th class="r wide">管理员</th><th class="r wide">磅秤员</th><th class="wide">最近登录</th><th class="wide">好生意连接</th><th class="r"></th></tr>
    </thead>
    <tbody>
      <tr v-for="t in tenants" :key="t.id" class="go" :class="{ off: !t.enabled }" tabindex="0" @click="open(t)" @keydown.enter="open(t)">
        <td class="tname"><b>{{ t.name }}</b><span v-if="!t.enabled" class="tag">已停用</span></td>
        <td class="r wide">{{ t.adminCount }}</td>
        <td class="r wide">{{ t.scaleCount }}</td>
        <td class="num nb wide">{{ dotTime(t.lastLoginAt) }}</td>
        <td class="nb wide">
          <RouterLink v-if="t.chanjet === 'MISSING'" class="link warn" :to="`/platform/tenants/${t.id}#chanjet`" @click.stop @keydown.enter.stop>未填</RouterLink>
          <span v-else-if="t.chanjet">{{ chanjetText[t.chanjet] }}</span>
        </td>
        <!-- 手机上的第二行：人数、最近登录、好生意 -->
        <td class="tmeta">
          <DotJoin>
            <span>管理员 {{ t.adminCount }}</span>
            <span>磅秤员 {{ t.scaleCount }}</span>
            <span>最近登录 {{ dotTime(t.lastLoginAt) }}</span>
            <RouterLink v-if="t.chanjet === 'MISSING'" class="link warn" :to="`/platform/tenants/${t.id}#chanjet`" @click.stop @keydown.enter.stop>好生意 未填</RouterLink>
            <span v-else-if="t.chanjet">好生意 {{ chanjetText[t.chanjet] }}</span>
          </DotJoin>
        </td>
        <td class="r nb tops">
          <button v-if="t.enabled" class="link" @click.stop="askStop(t)" @keydown.enter.stop>停用</button>
          <button v-else class="link" @click.stop="setEnabled(t, true)" @keydown.enter.stop>恢复</button>
        </td>
      </tr>
    </tbody>
  </table>
  <div v-else-if="loaded && !error" class="card empty">
    还没有公司
    <div class="acts"><button class="btn primary" @click="drawer = true">新建公司</button></div>
  </div>

  <AccountDrawer v-model:open="drawer" title="新建公司" company :save="create" @created="onCreated" />

  <ConfirmDialog v-model:open="stopOpen" :title="`停用${stopping?.name ?? ''}？`" confirm-text="停用" tone="dark" focus-cancel @confirm="stopping && setEnabled(stopping, false)">
    <p>这家公司的 {{ people(stopping) }} 个账号将立即无法登录，数据保留</p>
  </ConfirmDialog>

  <PasswordOnce ref="once" />
</template>

<style>
/* 公司名不截断，放不下就折行；“已停用”跟在名字后面 */
.t.tnt .tname { min-width: 10em; overflow-wrap: anywhere; }
.t.tnt .tname b { font-weight: var(--fw-label); }
.t.tnt .tname .tag { margin-left: var(--sp-2); }
/* 停用的整行变灰：浅底、次级字色（准则 V1：整行浅底，不用一侧色条） */
.t.tnt tr.off td { background: var(--sunken); color: var(--ink-2); }
.t.tnt tr.off .tname b { color: var(--ink-2); }
.t.tnt .tmeta { display: none; }
@media (max-width: 639px) {
  /* 手机上每家排成两行（与定价规则同一种排法）：上行公司名、停用或恢复；下行人数、最近登录、好生意 */
  .t.tnt, .t.tnt tbody { display: block; }
  .t.tnt { overflow: hidden; }
  .t.tnt thead, .t.tnt .wide { display: none; }
  .t.tnt tr { display: grid; grid-template-columns: minmax(0, 1fr) auto; grid-template-areas: "name ops" "meta meta"; align-items: baseline; gap: var(--sp-1) var(--sp-3); padding: var(--sp-3); border-bottom: var(--hair); }
  .t.tnt tbody tr:last-child { border-bottom: 0; }
  .t.tnt tr.off { background: var(--sunken); }
  .t.tnt tr:focus-visible { outline-offset: calc(-1 * var(--focus-gap) - 2px); }
  .t.tnt td { height: auto; padding: 0; border: 0; background: none; }
  .t.tnt tr.off td { background: none; }
  .t.tnt td.tname { grid-area: name; min-width: 0; }
  .t.tnt td.tops { grid-area: ops; }
  .t.tnt td.tmeta { grid-area: meta; display: block; min-width: 0; font-size: var(--fs-xs); line-height: var(--lh-xs); color: var(--ink-2); }
  @media (hover: hover) {
    .t.tnt tbody tr.go:hover { background: var(--sunken); }
    .t.tnt tbody tr.go:hover td { background: none; }
  }
}
</style>
