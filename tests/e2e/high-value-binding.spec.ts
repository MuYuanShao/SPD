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
    if (path.endsWith('/patient-bindings')) data = { uniqueCode: 'UNIT01', status: 'patient_bound' }
    if (path.includes('login-delivery')) data = null
    return route.fulfill({ json: { code: 0, data } })
  })
})

test('高值绑定先确认患者及暂不扣库提示，再提交单个UDI', async ({ page }) => {
  await page.goto('/features/high-value-consumables?tab=operations')
  await page.getByRole('button', { name: '绑定患者' }).click()
  await page.getByPlaceholder('门诊 / 住院号').fill('TEST01')
  await page.getByRole('dialog').locator('.el-select').click()
  await page.getByRole('option', { name: 'UDI码' }).click()
  await page.getByPlaceholder('每次扫描一个码').fill('UDI01')
  const bind = page.getByRole('dialog').getByRole('button', { name: '绑定患者' })
  let calls = 0
  page.on('request', req => { if (req.url().endsWith('/patient-bindings')) calls++ })
  page.once('dialog', dialog => dialog.dismiss())
  await bind.click()
  expect(calls).toBe(0)
  page.once('dialog', async dialog => {
    expect(dialog.message()).toContain('TEST01')
    expect(dialog.message()).toContain('绑定不扣库')
    await dialog.accept()
  })
  const request = page.waitForRequest('**/api/**/patient-bindings')
  await bind.click()
  expect((await request).postDataJSON()).toMatchObject({ patientNo: 'TEST01', udiCode: 'UDI01' })
  expect(calls).toBe(1)
})

test('绑定、计费每次打开清除患者、耗材码、类型和计费流水', async ({ page }) => {
  await page.goto('/features/high-value-consumables?tab=operations')
  const modal = page.getByRole('dialog')
  for (const name of ['绑定患者', '计费回传', '计费回传', '绑定患者']) {
    await page.locator('.hv-ops-panel').getByRole('button', { name }).click()
    for (const placeholder of ['门诊 / 住院号', '脱敏姓名', '每次扫描一个码', ...(name === '计费回传' ? ['计费流水号'] : [])]) {
      const input = modal.getByPlaceholder(placeholder)
      await expect(input).toHaveValue('')
      await input.fill('TEST')
    }
    const select = modal.locator('.el-select')
    await expect(select).toContainText('唯一码')
    await select.click()
    await page.getByRole('option', { name: 'UDI码' }).click()
    await modal.getByRole('button', { name: '取消' }).click()
    await expect(modal).toBeHidden()
  }
})

test('追溯详情失败时不展示上条或首条记录', async ({ page }) => {
  const rows = ['A', 'B'].map(uniqueCode => ({ uniqueCode, productName: '耗材' + uniqueCode, traceScope: 'high_value' }))
  await page.route('**/api/udi-traceability/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/B')) return route.fulfill({ json: { code: 500, message: '失败' } })
    const data = path.endsWith('/options') ? { statuses: [], traceScopes: [], eventTypes: [] }
      : path.endsWith('/A') ? { record: rows[0], timeline: [] } : { rows, total: 2, page: 1, size: 20 }
    return route.fulfill({ json: { code: 0, data } })
  })
  await page.goto('/features/udi-traceability')
  const buttons = page.getByRole('button', { name: '追溯', exact: true })
  const modal = page.getByRole('dialog')
  await buttons.first().click()
  await expect(modal).toContainText('耗材A')
  await page.keyboard.press('Escape')
  await buttons.nth(1).click()
  await expect(modal).toContainText('加载失败')
  await expect(modal).not.toContainText('耗材A')
})

test('扫码消耗连续回车只发一次请求', async ({ page }) => {
  await page.route('**/api/udi-traceability/options', route => route.fulfill({
    json: { code: 0, data: { statuses: [], traceScopes: [], eventTypes: [] } }
  }))
  let calls = 0
  await page.route('**/api/udi-traceability/quota-packages/consume', async route => {
    calls++
    await new Promise(resolve => setTimeout(resolve, 250))
    await route.fulfill({ json: { code: 0, data: { consumptionNo: 'T', amount: 1 } } })
  })
  await page.goto('/features/udi-traceability')
  await page.getByRole('button', { name: '定数包消耗' }).click()
  const input = page.getByPlaceholder('扫码或输入定数包码')
  await input.fill('OLD')
  await page.getByRole('dialog').getByText('签收入库', { exact: true }).click()
  await expect(input).toHaveValue('')
  await page.getByRole('dialog').getByText('扫码消耗', { exact: true }).click()
  await input.fill('PACK01')
  await input.evaluate(el => {
    for (let i = 0; i < 3; i++) el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', bubbles: true }))
  })
  await expect(input).toBeHidden()
  expect(calls).toBe(1)
})

test('只读发票用户可查待核验记录且无登记核验入口', async ({ page }) => {
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 0, data: {
    userId: 1, username: 'viewer', roles: [], permissionCodes: [], menuCodes: ['invoice-management'], status: 1
  } } }))
  await page.route('**/api/invoices?*', route => route.fulfill({ json: { code: 0, data: {
    rows: [{ invoiceNo: 'INV001', invoiceNumber: 'INV001', status: 'pending_verification' }], total: 1
  } } }))
  await page.route('**/api/invoices/options', route => route.fulfill({ json: { code: 0, data: [] } }))
  await page.goto('/features/invoice-management')
  await expect(page.locator('tbody')).toContainText('INV001')
  await expect(page.getByRole('button', { name: /登记发票|^核验$/ })).toHaveCount(0)
})
