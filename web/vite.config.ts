import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 仅当 VITE_API_BASE 为空（请求走相对 /api）时，dev server 才用这里的地址转发；
// 后端开了 server.ssl，故 target 必须是 https，且证书 CN 不是 localhost，需 secure: false
const target = process.env.API_TARGET ?? 'https://localhost:8001'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    // 后端接口本身就带 /api 前缀，不能 rewrite 掉
    proxy: { '/api': { target, changeOrigin: true, secure: false } },
  },
})
