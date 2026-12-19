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
  await page.getByPlaceholder('门诊 / 住院号').fill('TEST01')
  await page.locator('.hv-ops-form select').selectOption('udiCode')
  await page.getByPlaceholder('每次扫描一个码').fill('UDI01')
  const bind = page.getByRole('button', { name: '绑定患者' })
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
