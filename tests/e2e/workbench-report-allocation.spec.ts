import { expect, test, type Route } from '@playwright/test'

const reply = (route: Route, data: unknown) => route.fulfill({ json: { code: 0, data } })
const result = (rows: unknown[] = []) => ({ rows, page: 1, size: 20, total: rows.length })
const user = { username: 'tester', roles: [], permissionCodes: ['*'], menuCodes: ['*'] }

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('spd.token', 'mock-session'))
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/auth/me') return reply(route, user)
    if (path.endsWith('/options')) return reply(route, { suppliers: [], departments: [] })
    if (path.endsWith('/packing-options')) return reply(route, { warehouses: [], candidates: [] })
    return reply(route, path.includes('system-notices') ? null : result())
  })
})

test('任务分配隔离旧任务响应，失败可重试且不误报空记录', async ({ page }) => {
  const tasks = ['A', 'B'].map(taskNo => ({
    taskNo, productName: '测试耗材', productCode: 'P1', status: 'pending_confirm',
    packageQuantity: 5, reservedLooseQty: 10
  }))
  await page.route('**/api/quota-packages/packing-tasks?*', route => reply(route, result(tasks)))
  let release!: () => void
  const gate = new Promise<void>(resolve => { release = resolve })
  let retry = false
  await page.route('**/packing-tasks/A/allocations', async route => {
    await gate
    await reply(route, [{ receivingNo: 'OLD-A' }])
  })
  await page.route('**/packing-tasks/B/allocations', route => {
    if (retry) return reply(route, [{ receivingNo: 'CURRENT-B' }])
    retry = true
    return route.fulfill({ status: 503, json: { message: '加载失败' } })
  })
  await page.goto('/features/packing-task-confirmation')
  await page.getByRole('tab', { name: '按验收单分配' }).click()
  const selectTask = async (task: string) => {
    await page.locator('.receiving-allocate-panel .el-select__wrapper').click()
    await page.getByRole('option', { name: new RegExp('^' + task) }).click()
  }
  const started = page.waitForRequest('**/packing-tasks/A/allocations')
  await selectTask('A')
  await started
  await selectTask('B')
  await page.getByRole('tab', { name: '已分配记录' }).click()
  await expect(page.getByText('已分配记录加载失败，请重试')).toBeVisible()
  await expect(page.getByText('暂无已分配记录')).toHaveCount(0)
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.getByText('CURRENT-B')).toBeVisible()
  const stale = page.waitForResponse('**/packing-tasks/A/allocations')
  release()
  await (await stale).finished()
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
  await expect(page.getByText('CURRENT-B')).toBeVisible()
  await expect(page.getByText('OLD-A')).toHaveCount(0)
})

test('驾驶舱后返回的旧月份不能覆盖新月份', async ({ page }) => {
  let release!: () => void
  const gate = new Promise<void>(resolve => { release = resolve })
  const target = (new Date().getFullYear() - 1) + '-01'
  await page.route('**/api/operation-cockpit?*', async route => {
    const month = new URL(route.request().url()).searchParams.get('month')
    if (month !== target) await gate
    await reply(route, { month, statisticsDate: month + '-01', summary: {}, categories: [],
      trend: [], departments: [], focusedProducts: [], alerts: [] })
  })
  const first = page.waitForRequest('**/api/operation-cockpit?*')
  await page.goto('/features/operation-cockpit')
  const previous = await first
  const picker = page.getByPlaceholder('请选择月份')
  await picker.fill(target)
  await picker.press('Enter')
  const date = page.locator('.cockpit-data-date')
  await expect(date).toContainText(target + '-01')
  const stale = page.waitForResponse(r => r.request() === previous)
  release()
  await (await stale).finished()
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
  await expect(date).toContainText(target + '-01')
})

test('收费核对翻页与导出沿用已查询科室', async ({ page }) => {
  const endpoint = '/api/report-center/spd-his-reconciliation'
  const rows = Array.from({ length: 25 }, (_, index) => ({ productCode: 'TEST-' + index, productName: '测试耗材' }))
  await page.route('**' + endpoint + '?*', route => {
    const params = new URL(route.request().url()).searchParams
    const pageNumber = Number(params.get('page') || 1)
    const size = Number(params.get('size') || 20)
    return reply(route, { page: pageNumber, size, total: rows.length, summary: {},
      rows: rows.slice((pageNumber - 1) * size, pageNumber * size) })
  })
  await page.route('**' + endpoint + '/export.xlsx?*', route => route.fulfill({ body: 'test' }))
  await page.goto('/features/spd-his-reconciliation-report')
  const department = page.getByPlaceholder('全部科室')
  await department.fill('已应用科室')
  const applied = page.waitForResponse(r => new URL(r.url()).searchParams.get('department') === '已应用科室')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await applied
  await expect(page.locator('.md-pagination .btn-next')).toBeEnabled()
  await department.fill('尚未提交')
  const next = page.waitForRequest(r => new URL(r.url()).searchParams.get('page') === '2')
  await page.locator('.md-pagination .btn-next').click()
  expect(new URL((await next).url()).searchParams.get('department')).toBe('已应用科室')
  const download = page.waitForRequest('**' + endpoint + '/export.xlsx?*')
  await page.getByRole('button', { name: '导出 Excel' }).click()
  const params = new URL((await download).url()).searchParams
  expect(params.get('department')).toBe('已应用科室')
  expect(params.has('page')).toBeFalsy()
  expect(params.has('size')).toBeFalsy()
})

for (const [code, summary, value] of [
  ['supplier-delivery-ledger', { supplyAmount: 1234.5 }, '供货金额 ¥1,234.50'],
  ['centralized-procurement-progress', { completionRate: 89.5 }, '综合完成率 89.5%'],
  ['inventory-movement-summary', { closingAmount: 9876.54 }, '期末金额 ¥9,876.54']
] as const) {
  test(code + ' 显示查询结果汇总', async ({ page }) => {
    await page.route('**/report-center/' + code + '?*', route => reply(route, { ...result(), summary }))
    await page.goto('/features/' + code + '-report')
    await expect(page.getByRole('group', { name: '筛选结果汇总' })).toContainText(value)
  })
}

test('首页仅显示有权的业务入口，点击刷新重取两组数据', async ({ page }) => {
  await page.route('**/api/auth/me', route => reply(route, { ...user, permissionCodes: [], menuCodes: ['dashboard'] }))
  await page.route('**/api/dashboard', route => reply(route, {
    metrics: { productCount: 1, todayOrders: 1, lowStockCount: 0, monthlyPurchaseAmount: 100 },
    trend: [], departments: [{ deptName: '测试科室', amount: 100 }], exceptions: [], notices: []
  }))
  const day = { salesAmount: 0, salesQuantity: 0, inboundQuantity: 0, outboundQuantity: 0,
    inboundAmount: 0, outboundAmount: 0, purchaseAmount: 0 }
  await page.route('**/api/dashboard/workbench', route => reply(route, {
    metrics: day, todos: { rows: [], total: 0 }, notices: [], alerts: {},
    trend: Array.from({ length: 30 }, (_, i) => ({ ...day, date: '2026-01-' + String(i + 1).padStart(2, '0') }))
  }))
  await page.goto('/')
  const refresh = page.getByRole('main').getByRole('button', { name: '刷新数据' })
  await expect(refresh).toBeEnabled()
  await expect(page.locator('.wb-rail-foot a, .wb-rail-foot button')).toHaveCount(0)
  await expect(page.getByText(/查看科室消耗|全部科室|查看库存流水/)).toHaveCount(0)
  await Promise.all([
    page.waitForResponse('**/api/dashboard'),
    page.waitForResponse('**/api/dashboard/workbench'),
    refresh.click()
  ])
  await expect(page.locator('.wb-banner-error')).toHaveCount(0)
})

test('只有补货分析权限时可以查看建议但不能生成任务', async ({ page }) => {
  await page.route('**/api/auth/me', route => reply(route, {
    ...user, permissionCodes: ['replenishment-task:write'], menuCodes: ['replenishment-task']
  }))
  await page.route('**/api/operational-closure/options', route => reply(route, {
    departments: [], warehouses: [], products: [], balances: []
  }))
  await page.route('**/api/operational-closure/shortage/smart-analysis', route => reply(route, {
    selectedPeriodDays: 7, rows: [{ productName: '模拟补货商品', productCode: 'T01', recommendedQty: 2 }]
  }))
  await page.goto('/features/replenishment-task')
  await page.getByRole('button', { name: '智能补货分析' }).click()
  await expect(page.getByRole('dialog')).toContainText('模拟补货商品')
  const quantity = page.locator('.replenishment-qty-input input')
  await quantity.fill('8')
  await quantity.blur()
  await expect(quantity).toHaveValue('8')
  await expect(page.getByRole('button', { name: '生成任务' })).toHaveCount(0)
})

test('PDA 离线补传未开放时禁用操作', async ({ page }) => {
  await page.goto('/features/pda-offline-record')
  await expect(page.getByRole('button', { name: '离线补传' })).toBeDisabled()
})

test('返仓核验提交实际录入件数', async ({ page }) => {
  await page.route('**/api/operational-closure/lists/delivery?*', route => reply(route, result([
    { bizNo: 'DL01', returnPending: 1, quantity: 10 }
  ])))
  await page.goto('/features/picking-records')
  await page.getByRole('button', { name: '返仓核验' }).click()
  const modal = page.getByRole('dialog')
  await modal.locator('input').first().fill('TEST01')
  await modal.getByRole('spinbutton').fill('7')
  const request = page.waitForRequest('**/deliveries/DL01/verify-return')
  await modal.getByRole('button', { name: '核验并恢复可用' }).click()
  expect((await request).postDataJSON()).toEqual({ code: 'TEST01', quantity: 7 })
})
