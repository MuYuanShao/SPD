import { expect, test } from '@playwright/test'

test('盘点员选择盲盘并提交实盘数量，页面不访问库存、差异或导出', async ({ page }) => {
  const user = { userId: 7, username: 'counter', status: 1, roles: ['ROLE_COUNTER'],
    permissionCodes: ['stocktaking-management:read', 'stocktaking-management:write'],
    menuCodes: ['stocktaking-management'], dataScope: 2 }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'counter-fixture')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  const base = '/api/inventory/stocktaking'
  const no = 'PD-BLIND'
  const row = { itemId: 11, blind: true, productCode: 'P01', productName: '测试耗材', unit: '支',
    scanMode: 'manual', reviewRound: 1, status: 'draft', actualQty: null }
  const unexpected: string[] = []
  let created = false
  let submission: unknown
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const reply = (data: unknown) => route.fulfill({ json: { code: 0, message: '', data } })
    if (path === '/api/auth/me') return reply(user)
    if (path === base) return reply({ rows: created ? [{ stocktakingNo: no, blind: true, status: 'draft' }] : [], total: Number(created) })
    if (path === base + '/options') return reply({ warehouses: [{ warehouseId: 1, warehouseName: '科室库', warehouseCode: 'W', departmentBound: 0 }], departments: [] })
    if (path === base + '/sheets/preview' || path === base + '/sheets') {
      expect(request.postDataJSON()).toMatchObject({ warehouseId: 1, blind: true, scopes: ['nonChargeable'] })
      if (path.endsWith('/preview')) return reply({ rows: [row] })
      created = true
      return reply({ stocktakingNo: no, rowCount: 1 })
    }
    if (path === base + '/' + no + '/items') return reply({ rows: [row], scans: [] })
    if (path === base + '/' + no + '/submit') {
      submission = request.postDataJSON()
      return reply({ stocktakingNo: no, status: 'pending' })
    }
    if (path.startsWith('/api/inventory/') || path.includes('export')) unexpected.push(path)
    return reply({ rows: [], total: 0 })
  })
  await page.goto('/features/stocktaking-management')
  await page.getByRole('button', { name: '新增盘点表' }).click()
  await page.getByText('盲盘', { exact: true }).click()
  await page.locator('.stocktaking-scope-option').filter({ hasText: '不可收费耗材' }).click()
  await expect(page.getByText('测试耗材')).toBeVisible()
  await expect(page.locator('.stocktaking-detail-table th').filter({ hasText: /当前库存|其中期初/ })).toHaveCount(0)
  await page.getByRole('button', { name: '确认生成盘点明细' }).click()
  const detail = page.getByRole('dialog', { name: '盘点明细' })
  await expect(detail.getByText('测试耗材')).toBeVisible()
  await expect(detail.locator('th').filter({ hasText: /库存数量|其中期初|差异数量/ })).toHaveCount(0)
  await expect(page.getByRole('button', { name: /导出|未扫描实例/ })).toHaveCount(0)
  await detail.locator('.stocktaking-qty-input').fill('8')
  await detail.getByRole('button', { name: '提交复核' }).click()
  await expect.poll(() => submission).toEqual({ round: 1, items: [{ itemId: 11, actualQty: 8 }] })
  expect(unexpected).toEqual([])
})
