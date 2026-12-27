import { expect, test } from '@playwright/test'

test('真实 MySQL 补货任务可筛选、查看联动和重试分析', async ({ page }) => {
  const username = process.env.SPD_E2E_USERNAME
  const password = process.env.SPD_E2E_PASSWORD
  test.skip(process.env.SPD_E2E_REAL_REPLENISHMENT !== 'true' || !username || !password, '按需启用真实 MySQL 测试')
  const listPath = '/api/operational-closure/lists/shortage'
  const analysisPath = '/api/operational-closure/shortage/smart-analysis'
  const waitForPath = (path: string) => page.waitForResponse(response => new URL(response.url()).pathname === path)
  await page.goto('/features/replenishment-task')
  await page.getByRole('textbox', { name: '用户名' }).fill(username!)
  await page.getByRole('textbox', { name: '密码' }).fill(password!)
  const initialResponse = waitForPath(listPath)
  await page.getByRole('button', { name: /^登\s*录$/ }).click()
  const initial = await (await initialResponse).json()
  expect(initial.code).toBe(0)
  expect(initial.data.rows.length).toBeGreaterThan(0)
  const task = initial.data.rows[0]
  const filters = page.getByRole('search', { name: '补货任务查询' })
  const department = filters.getByRole('combobox', { name: '科室', exact: true })
  const period = filters.getByRole('combobox', { name: /补货周期/ })
  const choosePeriod = async (days: number) => {
    await period.press('Enter')
    await page.getByRole('option', { name: days + ' 天', exact: true }).click()
  }
  await department.press('Enter')
  await page.getByRole('option', { name: task.deptName, exact: true }).click()
  await choosePeriod(Number(task.periodDays) === 15 ? 7 : 15)
  const excludedResponse = waitForPath(listPath)
  await filters.getByRole('button', { name: '查询', exact: true }).click()
  const excluded = await (await excludedResponse).json()
  expect(excluded.code).toBe(0)
  expect(excluded.data.rows.some((row: typeof task) => row.bizNo === task.bizNo)).toBe(false)
  await choosePeriod(Number(task.periodDays))
  const filteredResponse = waitForPath(listPath)
  await filters.getByRole('button', { name: '查询', exact: true }).click()
  const response = await filteredResponse
  expect(new URL(response.url()).searchParams.get('deptName')).toBe(task.deptName)
  expect(new URL(response.url()).searchParams.get('periodDays')).toBe(String(task.periodDays))
  const filtered = await response.json()
  expect(filtered.code).toBe(0)
  expect(filtered.data.rows.some((row: typeof task) => row.bizNo === task.bizNo)).toBe(true)
  expect(filtered.data.rows.every((row: typeof task) => row.deptName === task.deptName && row.periodDays === task.periodDays)).toBe(true)
  await page.getByRole('row').filter({ hasText: task.bizNo }).getByRole('button', { name: '查看联动' }).click()
  const detail = page.getByRole('dialog', { name: '补货任务联动' })
  await expect(detail).toContainText(task.bizNo)
  await expect(detail).toContainText(task.productCode)
  await detail.getByRole('button', { name: '关闭', exact: true }).last().click()

  const analysisButton = page.getByRole('button', { name: '智能补货分析' })
  const dialog = page.getByRole('dialog', { name: '智能补货分析' })
  const validateAnalysis = async (pending: ReturnType<typeof waitForPath>) => {
    const result = await (await pending).json()
    expect(result.code, JSON.stringify(result)).toBe(0)
    expect(result.data.analysisId).toBeGreaterThan(0)
    expect(result.data.deptName).toBe(task.deptName)
    expect(result.data.selectedPeriodDays).toBe(task.periodDays)
    await expect(dialog).toContainText(`${result.data.rows.length} 条建议`)
    return result.data
  }
  const first = waitForPath(analysisPath)
  await analysisButton.click()
  const firstAnalysis = await validateAnalysis(first)
  await page.route(`**${analysisPath}`, route => route.abort('failed'), { times: 1 })
  await dialog.getByRole('button', { name: '重新分析' }).click()
  await expect(dialog.getByRole('alert')).toBeVisible()
  const retry = waitForPath(analysisPath)
  await dialog.getByRole('button', { name: '重试', exact: true }).click()
  const retried = await validateAnalysis(retry)
  await expect(dialog.getByRole('alert')).toHaveCount(0)
  expect(retried.analysisId).not.toBe(firstAnalysis.analysisId)
  await page.keyboard.press('Escape')
  const resetResponse = waitForPath(listPath)
  await filters.getByRole('button', { name: '重置' }).click()
  expect((await (await resetResponse).json()).data.total).toBe(initial.data.total)
  console.log(JSON.stringify({ task: task.bizNo, department: task.deptName, period: task.periodDays, matches: filtered.data.total, firstAnalysis, retried }, (key, value) => key === 'rows' ? value.length : value))
})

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
  await page.route('**/api/operational-closure/lists/shortage?*', route => {
    const matches = new URL(route.request().url()).searchParams.get('periodDays') !== '15'
    return route.fulfill({
      json: ok({ rows: matches ? [{
      bizNo: 'QH-TEST', deptName: '测试科室', productName: '医用敷料', productCode: 'TEST-001',
      quantity: 15, currentQty: 5, periodIssueQty: 14, formulaReplenishQty: 9, periodDays: 7,
      status: 'legacy', manualAdjusted: 1
      }] : [], total: matches ? 1 : 0, page: 1, size: 20 })
    })
  })
  let analysisCalls = 0
  await page.route('**/api/operational-closure/shortage/smart-analysis', route => {
    analysisCalls += 1
    return route.fulfill({ json: analysisCalls === 1
      ? { code: 500, message: '分析暂不可用', data: null }
      : ok({ selectedPeriodDays: 7, rows: [] }) })
  })

  await page.goto('/features/replenishment-task')
  await expect(page.getByText('显示 1-1 条，共 1 条', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '补货任务', exact: true })).toBeVisible()
  const list = page.locator('.shortage-list-panel')
  await expect(list.getByRole('columnheader', { name: '补货数量' })).toBeVisible()
  const filterBox = await page.getByRole('search', { name: '补货任务查询' }).boundingBox()
  const listBox = await list.boundingBox()
  const rowBox = await list.getByRole('row').filter({ hasText: 'QH-TEST' }).boundingBox()
  const paginationBox = await list.locator('.md-table-card .md-pagination').boundingBox()
  expect(listBox!.y - (filterBox!.y + filterBox!.height)).toBeLessThanOrEqual(24)
  // 分页固定在视口底部，短列表也应可见且不能遮住数据。
  expect(paginationBox!.y).toBeGreaterThanOrEqual(rowBox!.y + rowBox!.height)
  const bottomGap = page.viewportSize()!.height - paginationBox!.y - paginationBox!.height
  expect(bottomGap).toBeGreaterThanOrEqual(0)
  expect(bottomGap).toBeLessThanOrEqual(32)
  const filters = page.getByRole('search', { name: '补货任务查询' })
  const period = filters.getByRole('combobox', { name: /补货周期/ })
  await period.press('Enter')
  await page.getByRole('option', { name: '15 天', exact: true }).click()
  await expect(list.locator('.replenishment-query-scope')).toContainText('全院 · 全部周期')
  await filters.getByRole('button', { name: '查询' }).click()
  await expect(list.locator('.replenishment-query-scope')).toContainText('全院 · 周期 15 天')
  await expect(page.getByText('暂无符合条件的补货任务')).toBeVisible()
  await page.getByRole('button', { name: '清除筛选' }).click()
  await expect(period).toHaveAccessibleName('补货周期 7 天')
  await expect(list.locator('.replenishment-query-scope')).toContainText('全院 · 全部周期')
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
  await page.keyboard.press('Escape')
  await expect(analysis).toBeHidden()
})
