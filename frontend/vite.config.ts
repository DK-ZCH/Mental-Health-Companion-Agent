import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

// 后端上下文路径：/xinlijiankangxitong（与 application.yml 一致）
// 前端统一以 /api 前缀调用，dev 由 Vite 代理去掉 /api 前缀后转发
// E2E 可通过 VITE_API_PROXY_TARGET 指向独立测试后端，默认仍为本地开发后端（向后兼容）
const apiProxyTarget =
  process.env.VITE_API_PROXY_TARGET || 'http://localhost:8080/xinlijiankangxitong'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) }
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: apiProxyTarget,
        changeOrigin: true,
        rewrite: (p) => p.replace(/^\/api/, '')
      }
    }
  }
})
