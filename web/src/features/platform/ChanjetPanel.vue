<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { errorText } from '../../api/http'
import { chanjetText, getChanjet, saveChanjet, type Chanjet, type ChanjetForm, type ChanjetState } from '../../api/platform'
import { toast } from '../../ui/toast'
import '../../styles/settings.css'

// 公司详情里的“好生意连接”（多租户方案 7.1、9.2），与 GET/PUT /api/platform/tenants/{id}/chanjet 一一对应。
// 密钥类读不到原值：已填的写“已填，留空不改”，可以清除（保存时带空串）；没动的不带，后端就不改。
// 还缺什么以后端为准：顶部列出真实账套还缺的项，点了直达那一格；保存后换成这一次返回的缺项。
// 模拟好生意只用得到账套 ID（页头显示“账套 …”），其余格子选了真实账套才出现；token 取法用不到的格子也不出现。藏起来的格子值照留
const props = defineProps<{ tenantId: number; jump?: boolean }>()
const emit = defineEmits<{ state: [s: ChanjetState] }>()

type Secret = 'appSecret' | 'certificate' | 'openToken' | 'encryptKey'
type Plain = 'bookId' | 'appKey'
type Field =
  | { key: Plain; label: string; secret: false; realOnly: boolean }
  | { key: Secret; label: string; secret: true; tokenModes?: string[] }

/** 表单里的格子，按显示顺序。tokenModes：哪几种 token 取法用得到它，不写就是都用得到 */
const FIELDS: Field[] = [
  { key: 'bookId', label: '账套 ID', secret: false, realOnly: false },
  { key: 'appKey', label: 'appKey', secret: false, realOnly: true },
  { key: 'appSecret', label: 'appSecret', secret: true },
  { key: 'certificate', label: '软证书', secret: true, tokenModes: ['auto', 'ticket', 'certificate'] },
  { key: 'openToken', label: 'openToken', secret: true, tokenModes: ['auto', 'static'] },
  { key: 'encryptKey', label: '消息加解密密钥', secret: true, tokenModes: ['auto', 'ticket'] },
]
const SECRETS: Secret[] = ['appSecret', 'certificate', 'openToken', 'encryptKey']

const MODE_NAME: Record<string, string> = { fake: '模拟好生意', real: '真实账套' }
const TOKEN_DESC: Record<string, string> = {
  auto: '填了软证书和消息加解密密钥按 ticket，只填了软证书按 certificate，否则按 static',
  ticket: 'Token 安全级别“高”：开放平台推送 appTicket，连同软证书换 token',
  certificate: '用软证书换 token',
  static: '直接用 openToken，过期后换新值',
}

type Draft = { mode: string; tokenMode: string; appKey: string; bookId: string; typed: Record<Secret, string>; clear: Record<Secret, boolean> }

const view = ref<Chanjet>()
const draft = ref<Draft>()
const saved = ref<Draft>()
const loaded = ref(false)
const loadError = ref('')
const error = ref('')
const busy = ref(false)

const isDefaultTenant = computed(() => props.tenantId === 1)
const none = <T,>(v: T): Record<Secret, T> => ({ appSecret: v, certificate: v, openToken: v, encryptKey: v })

function fromView(v: Chanjet): Draft {
  // 别家没设 token 取法就是 auto，两者在表单上是同一个选项
  const tokenMode = !isDefaultTenant.value && v.tokenMode === 'auto' ? '' : (v.tokenMode ?? '')
  return { mode: v.mode ?? '', tokenMode, appKey: v.appKey ?? '', bookId: v.bookId ?? '', typed: none(''), clear: none(false) }
}

function apply(v: Chanjet) {
  view.value = v
  draft.value = fromView(v)
  saved.value = fromView(v)
  if (v.state) emit('state', v.state)
}

const filled = (k: Secret) =>
  ({ appSecret: view.value?.appSecretFilled, certificate: view.value?.certificateFilled, openToken: view.value?.openTokenFilled, encryptKey: view.value?.encryptKeyFilled })[k] ?? false

const mode = computed(() => draft.value?.mode || view.value?.defaultMode || 'fake')
const tokenMode = computed(() => draft.value?.tokenMode || view.value?.defaultTokenMode || 'auto')
const visible = computed(() =>
  FIELDS.filter((f) => (f.secret ? mode.value === 'real' && (!f.tokenModes || f.tokenModes.includes(tokenMode.value)) : mode.value === 'real' || !f.realOnly)),
)

const modeOptions = computed(() => [
  { value: '', label: `跟随部署（${MODE_NAME[view.value?.defaultMode ?? 'fake'] ?? ''}）` },
  { value: 'fake', label: MODE_NAME.fake },
  { value: 'real', label: MODE_NAME.real },
])
// 1 号公司没设时跟随 CHANJET_TOKEN_MODE，所以单列一个“自动”；别家没设就是自动
const tokenOptions = computed(() => [
  { value: '', label: isDefaultTenant.value ? `跟随部署（${view.value?.defaultTokenMode ?? 'auto'}）` : 'auto' },
  ...(isDefaultTenant.value ? ['auto'] : []).concat(['ticket', 'certificate', 'static']).map((v) => ({ value: v, label: v })),
])

/** 这一格现在有没有填进去的值（还没保存） */
function typedIn(k: string): boolean {
  const d = draft.value
  if (!d) return false
  if (k === 'appKey' || k === 'bookId') return !!d[k].trim()
  return !!d.typed[k as Secret]?.trim()
}

// 缺项按已保存的模式与 token 取法算；表单上换了这两项，列出的格子可能对不上，先不列，保存后再看后端怎么说
const showMissing = computed(() =>
  view.value?.state === 'MISSING' && draft.value?.mode === saved.value?.mode && draft.value?.tokenMode === saved.value?.tokenMode,
)
const missing = computed(() => (showMissing.value ? (view.value?.missing ?? []) : []))
const needs = (k: string) => missing.value.some((m) => m.field === k) && !typedIn(k)

const dirty = computed(() => {
  const d = draft.value
  const s = saved.value
  if (!d || !s) return false
  return d.mode !== s.mode || d.tokenMode !== s.tokenMode || d.appKey.trim() !== s.appKey || d.bookId.trim() !== s.bookId
    || SECRETS.some((k) => d.clear[k] || !!d.typed[k].trim())
})

function secretHint(k: Secret): string {
  if (draft.value?.clear[k]) return '保存后清除'
  return filled(k) ? '已填，留空不改' : ''
}

function clearSecret(k: Secret) {
  if (!draft.value) return
  draft.value.clear[k] = true
  draft.value.typed[k] = ''
}

function focusField(k?: string) {
  const el = document.getElementById('cj-' + k) as HTMLInputElement | null
  el?.scrollIntoView({ block: 'center' })
  el?.focus({ preventScroll: true })
}

async function load() {
  try {
    apply(await getChanjet(props.tenantId))
    loadError.value = ''
  } catch (e) {
    loadError.value = errorText(e)
  } finally {
    loaded.value = true
  }
}

onMounted(async () => {
  await load()
  if (!props.jump) return
  // 从列表上的“未填”点进来：直达第一个缺的格子；不缺就只把这一块滚出来
  await nextTick()
  if (missing.value.length) focusField(missing.value[0].field)
  else document.getElementById('chanjet')?.scrollIntoView()
})

function revert() {
  if (saved.value) draft.value = { ...saved.value, typed: none(''), clear: none(false) }
  error.value = ''
}

async function save() {
  const d = draft.value
  if (!d) return
  const form: ChanjetForm = { mode: d.mode, tokenMode: d.tokenMode, appKey: d.appKey.trim(), bookId: d.bookId.trim() }
  for (const k of SECRETS) {
    if (d.clear[k]) form[k] = ''
    else if (d.typed[k].trim()) form[k] = d.typed[k].trim()
  }
  busy.value = true
  error.value = ''
  try {
    const v = await saveChanjet(props.tenantId, form)
    apply(v)
    const n = v.missing?.length ?? 0
    toast(v.state === 'MISSING' ? `已保存，真实账套还缺 ${n} 项` : v.state === 'FILLED' ? '已保存，好生意连接已填齐' : '已保存')
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section id="chanjet" class="tnsec">
    <div class="tnsechd">
      <h2>好生意连接<span v-if="view?.state" class="tag cjtag" :class="{ miss: view.state === 'MISSING' }">{{ chanjetText[view.state] }}</span></h2>
    </div>

    <p v-if="loadError" class="inline-err" role="alert">{{ loadError }}<button class="btn sm" @click="load()">重试</button></p>

    <form v-if="draft && view" class="formgrid cjform" @submit.prevent>
      <p v-if="isDefaultTenant" class="note cjnote">没填的项用部署时的环境变量 CHANJET_*</p>

      <p v-if="missing.length" class="cjmiss">
        <span class="warnmark">真实账套还缺</span>
        <span class="cjlinks">
          <template v-for="(m, i) in missing" :key="m.field">
            <button type="button" class="link" :class="{ warn: needs(m.field ?? '') }" @click="focusField(m.field)">{{ m.label }}</button><template v-if="i < missing.length - 1">、</template>
          </template>
        </span>
      </p>

      <div class="field">
        <span>好生意</span>
        <div class="seg" role="group" aria-label="好生意">
          <button v-for="o in modeOptions" :key="o.value" type="button" :aria-pressed="draft.mode === o.value" @click="draft.mode = o.value">{{ o.label }}</button>
        </div>
        <p v-if="mode === 'fake'" class="note">档案与回传都是演示数据，不会写入真实账套</p>
      </div>

      <div v-if="mode === 'real'" class="field">
        <span>openToken 取法</span>
        <div class="seg" role="group" aria-label="openToken 取法">
          <button v-for="o in tokenOptions" :key="o.value" type="button" :aria-pressed="draft.tokenMode === o.value" @click="draft.tokenMode = o.value">{{ o.label }}</button>
        </div>
        <p class="note">{{ TOKEN_DESC[tokenMode] }}</p>
      </div>

      <div v-for="f in visible" :key="f.key" class="field">
        <span class="cjlab" :class="{ need: needs(f.key) }">
          <label :for="'cj-' + f.key">{{ f.label }}</label>
          <template v-if="f.secret && filled(f.key)">
            <button v-if="!draft.clear[f.key]" type="button" class="link" @click="clearSecret(f.key)">清除</button>
            <button v-else type="button" class="link" @click="draft.clear[f.key] = false">不清除</button>
          </template>
        </span>
        <input v-if="f.secret" :id="'cj-' + f.key" v-model="draft.typed[f.key]" class="in" :placeholder="secretHint(f.key)" :disabled="draft.clear[f.key]" autocomplete="off" autocapitalize="off" spellcheck="false" />
        <input v-else :id="'cj-' + f.key" v-model="draft[f.key]" class="in" autocomplete="off" autocapitalize="off" spellcheck="false" />
      </div>
    </form>

    <div v-if="draft && (dirty || error)" class="savebar cjbar">
      <p v-if="error" class="inline-err" role="alert">{{ error }}</p>
      <template v-if="dirty">
        <button class="btn" :disabled="busy" @click="revert">还原</button>
        <button v-if="busy" class="btn primary" disabled><span class="spin"></span> 正在保存</button>
        <button v-else class="btn primary" @click="save">保存</button>
      </template>
    </div>
  </section>
</template>

<style>
.cjform { max-width: 560px; }
.cjtag { margin-left: var(--sp-2); }
.cjtag.miss { color: var(--warn); }
.cjform .cjnote { margin: 0; }
/* 缺项：琥珀字说明状态，后面每一项是能点的链接，点了直达那一格；填进去了就回到普通字色 */
.cjmiss { display: flex; flex-wrap: wrap; align-items: baseline; gap: var(--sp-1) var(--sp-2); margin: 0; }
.cjmiss .cjlinks { overflow-wrap: anywhere; }
.cjlab { display: flex; align-items: baseline; justify-content: space-between; gap: var(--sp-3); }
.cjlab.need label { color: var(--warn); }
/* 保存条与表单同宽，按钮落在输入框右缘下面 */
.savebar.cjbar { max-width: 560px; }
.cjbar .inline-err { margin-right: auto; }
</style>
