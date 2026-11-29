/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 后端来源地址（协议+主机+端口，不带 /api）；为空时请求走同源 /api */
  readonly VITE_API_BASE?: string
}
