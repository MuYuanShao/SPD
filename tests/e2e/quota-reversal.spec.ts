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
    if (path.endsWith('/red-flush/options')) data = { departments: [], warehouses: [] }
    if (path.endsWith('/lists/red-flush')) data = {
      rows: [{ bizNo: 'FXH-1', sourceNo: 'XH-1' }, { bizNo: 'FXH-2', sourceNo: 'XH-2' }], total: 2, page: 1, size: 20
    }
    if (path.includes('/red-flush/FXH-')) data = {
      record: { flushNo: path.split('/').pop(), sourceNo: 'XH', settlementDetailsCaptured: true },
      items: [], settlements: [{ settlementNo: 'JS-1', removedAmount: 18.0001 }],
      settlementLines: path.endsWith('FXH-1') ? [{
        settlementNo: 'JS-1', itemId: 12, supplierName: '乙供应商', labelNo: 'QP01', batchNo: 'B001',
        quantity: 6, unitPrice: 3, amount: 18.0001, rounding: 0.0001
      }] : undefined
    }
    if (path.includes('login-delivery')) data = null
    return route.fulfill({ json: { code: 0, data } })
  })
})

test('红冲保留原结算价、批次和尾差', async ({ page }) => {
  await page.goto('/features/red-flush-management')
  await page.getByRole('row').filter({ hasText: 'FXH-1' }).getByText('查看明细').click()
  const line = page.getByRole('row').filter({ hasText: '乙供应商' })
  for (const text of ['B001', 'QP01', '3.000000', '0.0001', '18.0001']) await expect(line).toContainText(text)
})

test('旧红冲单仅展示真实汇总', async ({ page }) => {
  await page.goto('/features/red-flush-management')
  await page.getByRole('row').filter({ hasText: 'FXH-2' }).getByText('查看明细').click()
  await expect(page.getByText('历史红冲仅保存了结算单汇总。')).toBeVisible()
  await expect(page.getByText('18.0001')).toBeVisible()
})
