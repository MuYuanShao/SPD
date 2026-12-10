import { expect, test } from '@playwright/test'

test('补货任务可查看联动并在弹窗内重试分析', async ({ page }) => {
  const ok = (data: unknown) => ({ code: 0, data })
  const admin = {
    userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'],
    permissionCodes: ['*'], menuCodes: ['*'], dataScope: 1
  }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'e2e-token')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, admin)
  await page.route('**/api/auth/me', route => route.fulfill({ json: ok(admin) }))
  await page.route('**/api/system-notices/login-delivery?*', route => route.fulfill({ json: ok(null) }))
  await page.route('**/api/operational-closure/overview', route => route.fulfill({ json: ok({ summary: {}, events: [] }) }))
  await page.route('**/api/operational-closure/options', route => route.fulfill({
    json: ok({ departments: [], warehouses: [], products: [], balances: [] })
  }))
  await page.route('**/api/operational-closure/lists/shortage?*', route => route.fulfill({
    json: ok({ rows: [{
      bizNo: 'QH-TEST', deptName: '测试科室', productName: '医用敷料', productCode: 'TEST-001',
      quantity: 15, currentQty: 5, periodIssueQty: 14, formulaReplenishQty: 9, periodDays: 7,
      status: 'legacy', manualAdjusted: 1
    }], total: 1, page: 1, size: 20 })
  }))
  let analysisCalls = 0
  await page.route('**/api/operational-closure/shortage/smart-analysis', route => {
    analysisCalls += 1
    return route.fulfill({ json: analysisCalls === 1
      ? { code: 500, message: '分析暂不可用', data: null }
      : ok({ selectedPeriodDays: 7, rows: [] }) })
  })

  await page.goto('/features/replenishment-task')
  await expect(page.getByText('共 1 条', { exact: true }).first()).toBeVisible()
  await page.getByRole('button', { name: '查看联动' }).click()
  const detail = page.getByRole('dialog', { name: '补货任务联动' })
  await expect(detail).toContainText('QH-TEST')
  await expect(detail).toContainText('周期出库量')
  await detail.getByRole('button', { name: '关闭', exact: true }).last().click()

  await page.getByRole('button', { name: '智能补货分析' }).click()
  const analysis = page.getByRole('dialog', { name: '智能补货分析' })
  await expect(analysis.getByRole('alert')).toContainText('分析暂不可用')
  await expect(page.getByText('分析暂不可用', { exact: true })).toHaveCount(1)
  await analysis.getByRole('button', { name: '重试', exact: true }).click()
  await expect(analysis.getByText('暂无补货建议')).toBeVisible()
  await analysis.getByRole('button', { name: '重新分析', exact: true }).click()
  await expect.poll(() => analysisCalls).toBe(3)
})
