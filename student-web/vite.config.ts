import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', '')
  return {
    plugins: [vue()],
    server: {
      port: 5173,
      strictPort: true,
      fs: { allow: ['.', '../packages/web-api', '../packages/web-ui'] },
      proxy: { '/api': env.API_PROXY_TARGET || 'http://127.0.0.1:8080' },
    },
  }
})
