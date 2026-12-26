import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  const user = { userId: 1, username: 'tester', status: 1, roles: ['ROLE_ADMIN'],
    permissionCodes: ['*'], menuCodes: ['*'], dataScope: 1 }
  await page.addInitScript(u => {
    localStorage.setItem('spd.token', 'isolated-test')
    localStorage.setItem('spd.user', JSON.stringify(u))
  }, user)
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    let data: unknown = { rows: [], total: 0, page: 1, size: 20, summary: {} }
    if (path.endsWith('/auth/me')) data = user
    if (path.endsWith('/stock-returns/options')) data = { warehouses: [], centers: [], suppliers: [] }
    if (path.endsWith('/stock-returns')) data = [{ returnNo: 'TH01', status: 'pending_finance', kind: 'supplier',
      sourceWarehouse: '中心库', supplierName: '测试供应商', quantity: 1, reason: '验收' }]
    if (path.endsWith('/credit')) data = { settlementNo: 'JS01' }
    if (path.endsWith('/operational-closure/options') || path.endsWith('/inventory/stocktaking/options')) data = {
      departments: [], warehouses: [{ warehouseId: 42, warehouseName: '中心库' }], products: [], balances: [] }
    if (path.endsWith('/instances/loss')) data = { lossNo: 'PK01', settlements: ['JS02'] }
    if (path.includes('login-delivery')) data = null
    return route.fulfill({ json: { code: 0, data } })
  })
})

test('财务逐笔录入回执和期间', async ({ page }) => {
  await page.goto('/features/stock-return')
  await page.getByRole('tab', { name: '退货记录' }).click()
  const month = page.getByPlaceholder('红冲期间')
  await month.fill('2026-01')
  await month.press('Enter')
  await page.getByRole('button', { name: '审核红冲' }).first().click()
  await page.locator('.el-message-box input').fill('RC01')
  const sent = page.waitForRequest('**/api/stock-returns/TH01/credit')
  await page.locator('.el-message-box .el-button--primary').click()
  expect((await sent).postDataJSON()).toEqual({ period: '2026-01', receiptNo: 'RC01' })
})

test('实例盘亏使用所选库房主键和包标签', async ({ page }) => {
  await page.goto('/features/stocktaking-management')
  await page.getByRole('button', { name: '新增盘点表' }).click()
  await page.getByText('按下方盘点库房单独确认实例盘亏').click()
  await page.locator('.stocktaking-loss-panel .stocktaking-loss-type').click()
  await page.getByRole('option', { name: '定数包' }).click()
  await page.getByLabel('唯一码或包标签').fill('LBL01')
  await page.getByRole('combobox', { name: '责任方' }).selectOption('hospital')
  await page.getByLabel('盘亏原因').fill('复盘缺失')
  page.once('dialog', dialog => dialog.accept())
  const sent = page.waitForRequest('**/api/inventory/stocktaking/instances/loss')
  await page.getByRole('button', { name: '确认实例盘亏' }).click()
  expect((await sent).postDataJSON()).toEqual({ warehouseId: 42, code: 'LBL01', reason: '复盘缺失', quotaPackage: true, responsibility: 'hospital' })
})

test('盘点建单防重复提交，异常重试复用同一请求标识', async ({ page }) => {
  const keys: string[] = []
  let release!: () => void
  const held = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/inventory/stocktaking/sheets/preview', route => route.fulfill({
    json: { code: 0, data: { rows: [{ productCode: 'P1', productName: '测试商品', systemQty: 10, initialQty: 7 }] } }
  }))
  await page.route('**/api/inventory/stocktaking/sheets', async route => {
    keys.push(route.request().postDataJSON().requestKey)
    if (keys.length === 1) await held
    await route.fulfill({ json: { code: 500, message: '模拟超时' } })
  })
  await page.goto('/features/stocktaking-management')
  await page.getByRole('button', { name: '新增盘点表' }).click()
  await page.locator('.stocktaking-scope-option').filter({ hasText: '高值耗材' }).click()
  await expect(page.locator('.stocktaking-modal-table tbody td').last()).toHaveText('7')
  const submit = page.getByRole('button', { name: '确认生成盘点明细' })
  await submit.evaluate(button => {
    const form = (button as HTMLButtonElement).form!
    form.requestSubmit()
    form.requestSubmit()
  })
  await expect.poll(() => keys.length).toBe(1)
  await expect(submit).toBeDisabled()
  release()
  await expect(submit).toBeEnabled()
  await submit.click()
  await expect.poll(() => keys.length).toBe(2)
  expect(keys[0]).toMatch(/^[a-f0-9]{32}$/)
  expect(keys[1]).toBe(keys[0])
})
