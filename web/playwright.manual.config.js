// 复用已启动的预览服务跑全量 e2e，避免 Playwright 自己做构建与目录清理。
export default {
  testDir: './tests/e2e',
  timeout: 60000,
  expect: { timeout: 10000 },
  fullyParallel: false,
  workers: 1,
  reporter: [['list']],
  use: {
    baseURL: `http://127.0.0.1:${process.env.FORGEFLOW_E2E_PORT || 4241}`,
    channel: process.env.FORGEFLOW_PLAYWRIGHT_CHANNEL || 'chrome',
    trace: 'off',
    screenshot: 'only-on-failure',
  },
}
