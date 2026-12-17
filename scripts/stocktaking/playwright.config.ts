import { defineConfig } from '@playwright/test'
import defaults from '../../playwright.config'

export default defineConfig({
  testDir: '../../tests/e2e',
  use: { ...defaults.use, baseURL: 'http://127.0.0.1:11820', trace: 'off' },
  webServer: {
    command: 'npm --prefix frontend run dev -- --host 127.0.0.1 --port 11820 --strictPort',
    cwd: process.cwd(),
    url: 'http://127.0.0.1:11820',
    env: { VITE_API_PROXY_TARGET: 'http://127.0.0.1:11818' },
  },
})
