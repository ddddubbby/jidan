import type { Component } from 'vue'
import { createRouter, createWebHistory } from 'vue-router'
import { sideName, sides, type SideName } from '../api/auth'
import PlaceholderPage from '../ui/PlaceholderPage.vue'
import LoginPage from '../features/login/LoginPage.vue'
import ArchivePage from '../features/archive/ArchivePage.vue'
import AccountsPage from '../features/accounts/AccountsPage.vue'
import SettingsPage from '../features/settings/SettingsPage.vue'
import OptionsPage from '../features/options/OptionsPage.vue'
import PricesPage from '../features/prices/PricesPage.vue'
import BasicsPage from '../features/basics/BasicsPage.vue'
import RulesPage from '../features/rules/RulesPage.vue'
import OrdersPage from '../features/orders/OrdersPage.vue'
import OrderPage from '../features/orders/OrderPage.vue'
import NewOrderPage from '../features/orders/NewOrderPage.vue'
import TenantsPage from '../features/platform/TenantsPage.vue'
import TenantPage from '../features/platform/TenantPage.vue'

// meta.nav 是侧栏里高亮的那一项；各页由对应任务（P4、P5）替换掉空页面
const pages: [string, string][] = [
  ['orders', '采购入库单'],
  ['prices', '每日基准价'],
  ['basics', '规格与皮重'],
  ['archive', '好生意档案'],
  ['accounts', '磅秤员账号'],
  ['settings', '系统设置'],
  ['options', '高级选项'],
]

// 已经做出来的页面
const done: Record<string, Component> = {
  archive: ArchivePage,
  accounts: AccountsPage,
  settings: SettingsPage,
  options: OptionsPage,
  prices: PricesPage,
  basics: BasicsPage,
  orders: OrdersPage,
}

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/orders' },
    { path: '/login', component: LoginPage, meta: { public: true } },
    // 平台后台（多租户方案 9.2）：单独的登录页与登录，meta.side 标明（两边的登录页、首页见 api/auth.ts 的 sides）
    { path: '/platform/login', component: LoginPage, meta: { public: true, side: 'platform' } },
    { path: '/platform', redirect: '/platform/tenants', meta: { side: 'platform' } },
    { path: '/platform/tenants', component: TenantsPage, meta: { side: 'platform' } },
    { path: '/platform/tenants/:id(\\d+)', component: TenantPage, meta: { side: 'platform' } },
    // 平台下不存在的地址回公司列表，不落到租户那边的登录页
    { path: '/platform/:rest(.*)', redirect: '/platform', meta: { side: 'platform' } },
    // new 要排在 :id 前面
    { path: '/orders/new', component: NewOrderPage, meta: { nav: 'orders', title: '新建入库单' } },
    { path: '/orders/:id(\\d+)', component: OrderPage, meta: { nav: 'orders', title: '单据详情' } },
    { path: '/rules', component: RulesPage, meta: { nav: 'rules', title: '定价规则' } },
    ...pages.map(([k, title]) => ({ path: '/' + k, component: done[k] ?? PlaceholderPage, meta: { nav: k, title } })),
    // 公共组件的走查页，只在开发服务器里有（build 时整段剔除）
    ...(import.meta.env.DEV
      ? [{ path: '/_ui', component: () => import('../ui/Gallery.vue'), meta: { nav: '', title: '组件走查' } }]
      : []),
  ],
})

// 本次页面加载第一次进某一边受保护的页时，先问后端本地存的 token 还认不认（库里改过密码就不认），认了再画页面
const verified = new Set<SideName>()

// 未登录访问任何页都跳这一边的登录页，登录后回到原来要去的页
router.beforeEach(async (to) => {
  const name = sideName(to)
  const side = sides[name]
  const session = side.session()
  if (to.meta.public) return session.loggedIn ? side.home : true
  const login = { path: side.login, query: to.fullPath === side.home ? {} : { redirect: to.fullPath } }
  if (!session.loggedIn) return login
  if (!verified.has(name)) {
    try {
      await side.me()
      verified.add(name)
    } catch {
      // 401 时 http 已清掉登录并退回登录页，这里把要去的页补进 redirect；连不上等其他错误照常进页面，下次跳转再问
      if (!session.loggedIn) return { ...login, replace: true }
    }
  }
  return true
})
