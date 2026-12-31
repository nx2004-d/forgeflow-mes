import { defineConfig, loadEnv } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'

const weixinProjectPrivateConfig = {
  name: 'forgeflow-weixin-project-private-config',
  generateBundle() {
    if (process.env.UNI_PLATFORM !== 'mp-weixin') {
      return
    }

    this.emitFile({
      type: 'asset',
      fileName: 'project.private.config.json',
      source: `${JSON.stringify({
        projectname: 'FORGEFLOW MES',
        appid: process.env.FORGEFLOW_WECHAT_APP_ID || 'touristappid',
        libVersion: '3.15.3',
        setting: {
          urlCheck: false,
        },
      }, null, 2)}\n`,
    })
  },
}

// https://vitejs.dev/config/
export default defineConfig(({ mode }) => ({
  // Only the public API endpoint belongs in the client bundle.
  define: {
    __FORGEFLOW_API_BASE_URL__: JSON.stringify(
      loadEnv(mode, process.env.VITE_ROOT_DIR || process.cwd(), 'VITE_API_BASE_URL').VITE_API_BASE_URL || ''
    ),
  },
  plugins: [
    uni(),
    weixinProjectPrivateConfig,
  ],
  server: {
    host: '127.0.0.1',
    port: 5173,
  },
}))
