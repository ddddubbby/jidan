import { defineStore } from 'pinia'
import { computed, ref } from 'vue'

type Saved = { token?: string; name?: string }

// 登录信息存在浏览器本地；隐私窗口等读写不了时就只在本次页面里有效
function load(key: string): Saved {
  try {
    return JSON.parse(localStorage.getItem(key) ?? '{}')
  } catch {
    return {}
  }
}

function save(key: string, v: Saved | null) {
  try {
    if (v) localStorage.setItem(key, JSON.stringify(v))
    else localStorage.removeItem(key)
  } catch {
    // 存不了就算了
  }
}

// 登录人。退出登录只清本地，不调后端（开发规格 7.2）。
// 租户 Web 与平台后台各存各的（多租户方案 9.2）：键不同，一边退出或被拒不动另一边，同一个浏览器可以同时登录两边
function sessionStore(id: string, key: string) {
  return defineStore(id, () => {
    const saved = load(key)
    const token = ref(saved.token ?? '')
    const name = ref(saved.name ?? '')
    const loggedIn = computed(() => !!token.value)
    // 被服务器判为登录失效、退回登录页时，登录页要显示的原因（只在本次页面里有效）
    const notice = ref('')

    function set(r: Saved) {
      token.value = r.token ?? ''
      name.value = r.name ?? ''
      save(key, { token: token.value, name: name.value })
    }
    function clear() {
      token.value = ''
      name.value = ''
      save(key, null)
    }
    return { token, name, loggedIn, notice, set, clear }
  })
}

export const useSession = sessionStore('session', 'egg.session')
export const usePlatformSession = sessionStore('platformSession', 'egg.platform.session')
