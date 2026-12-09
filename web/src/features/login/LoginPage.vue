<script setup lang="ts">
import { computed, ref } from 'vue'
import brandMark from '../../assets/brand.png'
import { useRoute, useRouter } from 'vue-router'
import { sideName, sides } from '../../api/auth'
import { errorText } from '../../api/http'

// 登录按钮始终写“登录”【变更 C-2】；还没填完时点它，直达还缺的那一格，并在框下提示还缺什么。
// 账号只校验不为空（去掉 11 位数字的格式校验），账号对不对由后端判断。
// 租户 Web（/login）与平台后台（/platform/login）共用这一页，登录进各自的那份（多租户方案 9.2）
const route = useRoute()
const router = useRouter()
const name = sideName(route)
const side = sides[name]
const session = side.session()

const phone = ref('')
const password = ref('')
const error = ref(session.notice)
session.notice = ''
const busy = ref(false)
// 哪一格标红：空着没填的那一格；登录被拒时两格都标
const bad = ref<'' | 'phone' | 'pw' | 'both'>(error.value ? 'both' : '')
const phoneEl = ref<HTMLInputElement>()
const pwEl = ref<HTMLInputElement>()

const step = computed(() => (busy.value ? 'busy' : !phone.value.trim() ? 'phone' : !password.value ? 'pw' : 'go'))

function clearError() {
  error.value = ''
  bad.value = ''
}

async function submit() {
  busy.value = true
  clearError()
  try {
    session.set(await side.signIn(phone.value.trim(), password.value))
    // 没拿到 token 时跳转会被路由守卫原样退回登录页，看起来就是“点了没反应”
    if (!session.loggedIn) throw new Error('服务器没返回 token，把这次登录接口的响应发给开发方')
    // 只回到本站、本边的页面：不接受 //、http:// 这类跳去别处的写法，也不从平台登录页跳进租户的页（反过来也一样）
    const to = String(route.query.redirect ?? '')
    const back = to.startsWith('/') && !to.startsWith('//') ? router.resolve(to) : undefined
    await router.replace(back?.matched.length && sideName(back) === name ? back.fullPath : side.home)
  } catch (e) {
    error.value = errorText(e)
    bad.value = 'both'
    password.value = ''
    pwEl.value?.focus()
  } finally {
    busy.value = false
  }
}

function next() {
  if (step.value === 'phone') {
    error.value = '填写手机号'
    bad.value = 'phone'
    phoneEl.value?.focus()
  } else if (step.value === 'pw') {
    error.value = '填写密码'
    bad.value = 'pw'
    pwEl.value?.focus()
  } else if (step.value === 'go') submit()
}
</script>

<template>
  <div class="login">
    <form class="card" @submit.prevent="next">
      <div class="brand"><img class="mark" :src="brandMark" alt="" /><span><b>收蛋</b><small>{{ side.label }}</small></span></div>
      <div class="formgrid">
        <label class="field">
          <span>手机号</span>
          <input ref="phoneEl" v-model="phone" class="in num" :class="{ bad: bad === 'phone' || bad === 'both' }" autocomplete="username" autofocus @input="clearError" />
        </label>
        <label class="field">
          <span>密码</span>
          <input ref="pwEl" v-model="password" class="in" :class="{ bad: bad === 'pw' || bad === 'both' }" type="password" autocomplete="current-password" @input="clearError" />
        </label>
        <p class="inline-err" role="alert">{{ error }}</p>
        <button v-if="step === 'busy'" type="button" class="btn primary lg" disabled><span class="spin"></span> 登录中</button>
        <!-- 两格都填了才是炭黑主按钮；没填完是“还差”那种弱化样式，点了照旧直达还缺的那一格 -->
        <button v-else type="submit" class="btn lg" :class="step === 'go' ? 'primary' : 'todo'">登录</button>
      </div>
    </form>
  </div>
</template>


<style>
.login { min-height: 100vh; display: grid; place-items: center; padding: var(--sp-5); }
.login .card { width: min(380px, 100%); padding: var(--sp-6); }
.login .brand { padding: 0 0 var(--sp-6); }
.login .brand .mark { width: 40px; height: 40px; }
.login .inline-err { min-height: var(--lh-sm); margin-top: calc(-1 * var(--sp-2)); }
.formgrid .btn.lg { width: 100%; }
/* 浏览器自动填好的账号密码在用户碰页面前读不到值，按“都填了”显示 */
.login .card:has(input:autofill) .btn.todo { background: var(--ink); border-color: var(--ink); color: var(--on-accent); font-weight: var(--fw-label); }
</style>
