import { defineConfig } from '@playwright/test'
import base from './playwright.config'

if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(process.env.VITE_API_PROXY_TARGET || '') || !process.env.SPD_E2E_PASSWORD) {
  throw new Error('请从隔离 MySQL 验收脚本启动，禁止复用业务服务')
}

export default defineConfig({
  ...base,
  testMatch: ['business-pages.smoke.spec.ts', 'packing-task-receiving-allocation.spec.ts', 'quota-regression.spec.ts', 'p2-isolated.spec.ts'],
  outputDir: './output/playwright/quota-isolated',
  reporter: [['list']],
  workers: 1,
  use: { ...base.use, baseURL: 'http://127.0.0.1:1826', trace: 'off' },
  webServer: {
    command: 'npm.cmd --prefix frontend run dev -- --host 127.0.0.1 --port 1826 --strictPort',
    url: 'http://127.0.0.1:1826',
    reuseExistingServer: false,
    timeout: 90000,
  },
})
