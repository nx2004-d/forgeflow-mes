import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  return {
    plugins: [vue()],
    cacheDir: '.cache/vite',
    server: { proxy: {
      '/dev-api': { target: env.FORGEFLOW_DEV_API_TARGET || 'http://127.0.0.1:48080', changeOrigin: true, rewrite: p => p.replace(/^\/dev-api/, '') },
      '/api/coloring': { target: env.FORGEFLOW_DEV_API_TARGET || 'http://127.0.0.1:48080', changeOrigin: true }
    } },
    test: { include: ['tests/unit/**/*.test.js'] },
    build: { target: 'es2022' }
  }
})
