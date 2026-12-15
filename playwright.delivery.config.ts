import { defineConfig } from '@playwright/test'

// No backend startup: Java owns a random-port server and disposable database.
const api = process.env.SPD_DELIVERY_API_URL
const apiPort = Number(api?.match(/^http:\/\/127\.0\.0\.1:(\d+)$/)?.[1])
const uiPort = Number(process.env.SPD_DELIVERY_UI_PORT ?? 1827)
const testPort = (port: number) => Number.isInteger(port) && port >= 1024 && port <= 65535 && ![1818, 1820].includes(port)
if (api && !testPort(apiPort)) {
  throw new Error('Delivery tests require a temporary loopback API, not the business service')
}
if (!testPort(uiPort) || uiPort === apiPort) {
  throw new Error('SPD_DELIVERY_UI_PORT must be a separate test port (1024-65535, excluding 1818 and 1820)')
}
const ui = `http://127.0.0.1:${uiPort}`

export default defineConfig({
  webServer: api ? {
    command: `npm --prefix frontend run dev -- --host 127.0.0.1 --port ${uiPort} --strictPort`,
    url: ui,
    env: { VITE_API_PROXY_TARGET: api },
    reuseExistingServer: false,
    timeout: 90_000,
  } : undefined,
  testDir: './tests/e2e',
  testMatch: 'delivery-real.spec.ts',
  workers: 1,
  maxFailures: 1,
  timeout: 30_000,
  outputDir: './output/playwright/delivery-results',
  reporter: [['list'], ['html', { outputFolder: './output/playwright/delivery-report', open: 'never' }]],
  use: {
    baseURL: ui,
    launchOptions: process.platform === 'win32'
      ? { executablePath: process.env.PLAYWRIGHT_CHROME_PATH || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe' }
      : undefined,
    screenshot: 'only-on-failure'
  }
})
