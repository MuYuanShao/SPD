import assert from 'node:assert/strict'
import { chromium, request } from 'playwright'
import { expect } from '@playwright/test'
import { mkdir, writeFile } from 'node:fs/promises'

const api = process.env.SPD_HOME_API
assert.match(api || '', /^http:\/\/127\.0\.0\.1:\d+$/)
assert.ok(process.env.SPD_HOME_PASSWORD && process.env.SPD_HOME_PRODUCT, 'Run through the isolated MySQL test')
const client = await request.newContext({ baseURL: api })
const login = await client.post('/api/auth/login', { data: { username: 'admin', password: process.env.SPD_HOME_PASSWORD } })
const loginBody = await login.json()
assert.equal(loginBody.code, 0)
const token = loginBody.data.token
const headers = { Authorization: 'Bearer ' + token }
const user = (await (await client.get('/api/auth/me', { headers })).json()).data
const expected = (await (await client.get('/api/dashboard', { headers })).json()).data
const browser = await chromium.launch(process.platform === 'win32'
  ? { executablePath: process.env.PLAYWRIGHT_CHROME_PATH || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe' } : {})
await mkdir('output/playwright', { recursive: true })
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  await page.addInitScript(({ token, user }) => {
    localStorage.setItem('spd.token', token)
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, { token, user })
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const response = await route.fetch({ url: api + url.pathname + url.search })
    await route.fulfill({ response })
  })
  const summary = (await (await client.get('/api/dashboard/workbench', { headers })).json()).data
  const refresh = page.locator('.wb').getByRole('button', { name: '刷新数据' })
  const metrics = page.locator('.wb-metrics')
  await page.goto('http://127.0.0.1:1820/')
  await expect(metrics.locator('.wb-metric')).toHaveCount(5)
  const purchase = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY', maximumFractionDigits: 2 }).format(Number(expected.metrics.monthlyPurchaseAmount))
  for (const [name, value] of [
    ['在库品种', expected.metrics.productCount.toLocaleString('zh-CN') + '个'],
    ['今日订单', expected.metrics.todayOrders.toLocaleString('zh-CN') + '单'],
    ['低库存预警', summary.alerts.lowStock.toLocaleString('zh-CN') + '项'],
    ['待处理待办', summary.todos.total.toLocaleString('zh-CN') + '项'],
    ['本月采购额', purchase + '元']
  ]) {
    const card = metrics.locator('article').filter({ has: page.getByText(name, { exact: true }) })
    await expect(card.locator('.wb-metric-value')).toHaveText(value)
  }
  const priorMetrics = await metrics.innerText()
  await expect(page.locator('.wb')).not.toContainText('演示数据')
  await expect(page.locator('.wb-notice-title')).toHaveText(summary.notices[0]?.title ?? '暂无公告')
  await expect(page.locator('.fli-products')).toHaveCount(0)
  const fail = route => route.fulfill({ status: 503, json: { code: 503, message: '验收模拟服务不可用', data: null } })
  await page.route('**/api/dashboard', fail)
  await refresh.click()
  await expect(page.locator('.wb-banner-error')).toBeVisible()
  assert.equal(await metrics.innerText(), priorMetrics)
  await page.unroute('**/api/dashboard', fail)
  const recovered = page.waitForResponse(response => response.url().endsWith('/api/dashboard') && response.ok())
  await refresh.click()
  await recovered
  await expect(page.locator('.wb-banner-error')).toHaveCount(0)
  assert.equal(await metrics.innerText(), priorMetrics)
  await page.screenshot({ path: 'output/playwright/home-workbench-real.png', animations: 'disabled', fullPage: true })
  await writeFile('output/playwright/home-workbench-snapshot.txt', await page.locator('.wb').ariaSnapshot(), 'utf8')
  console.log('PASS: real summary, five actual routed dashboard metrics, no mock fallback, inventory list removed, failure/retry')
} finally {
  await browser.close()
  await client.dispose()
}
