import { defineConfig } from '@playwright/test'
const port=Number(process.env.FORGEFLOW_E2E_PORT||4173)
if(!Number.isInteger(port)||port<1024||port>65535)throw new Error('FORGEFLOW_E2E_PORT 必须为 1024 至 65535 的端口号')
const report=process.env.FORGEFLOW_E2E_REPORT
const existingBuild=process.env.FORGEFLOW_E2E_PREBUILT==='true'
export default defineConfig({
  metadata:process.env.FORGEFLOW_PROOF_ID?{forgeflow:{
    id:process.env.FORGEFLOW_PROOF_ID,sha:process.env.FORGEFLOW_PROOF_SHA,
    files:process.env.FORGEFLOW_PROOF_FILES,profile:process.env.FORGEFLOW_E2E_PROFILE
  }}:{},
  testDir:'tests/e2e', fullyParallel:false, workers:1,
  reporter:report?[['list'],['json',{outputFile:report}]]:[['list'],['html',{open:'never'}]], timeout:30000,
  use:{baseURL:`http://127.0.0.1:${port}`,browserName:'chromium',channel:process.env.FORGEFLOW_PLAYWRIGHT_CHANNEL || undefined,trace:'retain-on-failure',screenshot:'only-on-failure'},
  webServer:{
    command:existingBuild?'node e2e-matrix.mjs preview':`npm run build:prod -- --outDir .cache/e2e-${port} && npm run preview -- --outDir .cache/e2e-${port} --host 127.0.0.1 --strictPort --port ${port}`,
    env:{VITE_ENABLE_PROGRESS_IMAGES:process.env.VITE_ENABLE_PROGRESS_IMAGES??'true',
      VITE_ENABLE_BATCH_PROGRESS:process.env.VITE_ENABLE_BATCH_PROGRESS??'true',VITE_API_BASE_URL:'/prod-api'},
    url:`http://127.0.0.1:${port}`,timeout:120000
  }
})
