import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', '')
  return {
    base: '/admin/',
    plugins: [vue()],
    server: {
      port: 5174,
      strictPort: true,
      fs: { allow: ['.', '../packages/web-api', '../packages/web-ui'] },
      proxy: { '/api': env.API_PROXY_TARGET || 'http://127.0.0.1:8080' },
    },
  }
})
