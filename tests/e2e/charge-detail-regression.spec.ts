import { expect, test, type Page, type Route } from '@playwright/test'

const user = { userId: 1, username: 'tester', roles: ['ROLE_ADMIN'], permissionCodes: ['*'], menuCodes: ['*'], status: 1, dataScope: 1 }
const envelope = (data: unknown) => ({ code: 0, message: '', data })
async function prepare(page: Page) {
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'test-token')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  await page.route('**/api/auth/me', route => route.fulfill({ json: envelope(user) }))
}
const result = (code: string, page = 1, size = 20) => {
  const rows = Array.from({ length: 45 }, (_, index) => ({ bizNo: `${code}-${index + 1}`, productCode: code,
    chargeQuantity: 0, unitPrice: 0, chargeAmount: 0 }))
  return envelope({ rows: rows.slice((page - 1) * size, page * size), total: 45, page, size })
}
const pageResult = (route: Route, code: string) => {
  const query = new URL(route.request().url()).searchParams
  return result(code, Number(query.get('page') || 1), Number(query.get('size') || 20))
}

const chargeBody = (page: Page) => page.locator('.charge-table-panel .el-table__body-wrapper tbody')
const chargeScroller = (page: Page) => page.locator('.charge-table-panel .el-table__body-wrapper .el-scrollbar__wrap')

test('收费查询入口独立、零值保留、横向滚动可用', async ({ page }) => {
  await prepare(page)
  await page.route('**/api/operational-closure/lists/high-value?**', route => route.fulfill({ json: pageResult(route, 'INITIAL') }))
  await page.goto('/features/high-value-consumables')
  const refresh = page.getByRole('button', { name: '刷新数据', exact: true })
  await expect(refresh).toBeVisible()
  await expect(refresh.locator('a')).toHaveCount(0)
  await expect(page.getByRole('tab', { name: '高值耗材计费操作' })).toBeVisible()
  await expect(chargeBody(page).locator('tr').first().getByRole('cell').nth(6)).toHaveText('0')
  await expect(chargeBody(page).locator('tr').first().getByRole('cell').nth(8)).toHaveText('¥0.00')
  await chargeScroller(page).hover()
  await page.mouse.wheel(500, 0)
  await expect.poll(() => chargeScroller(page).evaluate(el => el.scrollLeft)).toBeGreaterThan(0)
})

test('低值部分退费按来源查询，显示原单价、实际使用科室和扣减仓库', async ({ page }) => {
  await prepare(page)
  await page.route('**/api/operational-closure/lists/high-value?**', route => {
    const params = new URL(route.request().url()).searchParams
    const matches = params.get('chargeKind') === 'low' && params.get('sourceSystem') === 'SPD_INTERNAL'
      && params.get('chargeStatus') === 'partial_refund'
    const rows = matches ? [{ bizNo: 'LV-1', chargeKind: 'low', sourceSystem: 'SPD_INTERNAL', status: 'partial_refund',
      actualDept: '实际消耗科室', deductionWarehouse: '二级耗材库', chargeQuantity: 4, unitPrice: 12.000123, chargeAmount: 48 }] : []
    return route.fulfill({ json: envelope({ rows, total: rows.length, page: 1, size: 20 }) })
  })
  await page.goto('/features/high-value-consumables')
  await page.getByRole('button', { name: '更多', exact: true }).click()
  await page.getByLabel('耗材类别').selectOption('low')
  await page.getByLabel('计费来源').fill('SPD_INTERNAL')
  await page.getByLabel('收费状态').selectOption('partial_refund')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(chargeBody(page)).toContainText('部分退费')
  await expect(chargeBody(page)).toContainText('12.000123')
  await chargeBody(page).getByRole('button', { name: '详情' }).click()
  const detail = page.locator('.charge-detail-sections')
  await expect(detail).toContainText('实际消耗科室')
  await expect(detail).toContainText('二级耗材库')
  await expect(detail).toContainText('¥12.000123')
})

test('历史低值原价为零时区分金额反算与零金额，并保留原始记录', async ({ page }) => {
  await prepare(page)
  const rows = [
    { bizNo: 'LV-1', chargeKind: 'low', chargeQuantity: 4, chargeAmount: 13, unitPrice: 3.25, unitPriceSource: 'derived', recordedUnitPrice: 0 },
    { bizNo: 'LV-2', chargeKind: 'low', chargeQuantity: 4, chargeAmount: 0, unitPrice: 0, unitPriceSource: 'zero', recordedUnitPrice: 0 }
  ]
  await page.route('**/api/operational-closure/lists/high-value?**', route =>
    route.fulfill({ json: envelope({ rows, total: 2, page: 1, size: 20 }) }))
  await page.goto('/features/high-value-consumables')
  const first = chargeBody(page).locator('tr').first()
  await expect(first).toContainText('反算')
  await expect(chargeBody(page).locator('tr').nth(1)).not.toContainText('反算')
  await first.getByRole('button', { name: '详情' }).click()
  const detail = page.locator('.charge-detail-sections')
  await expect(detail).toContainText('按金额和数量反算')
  await expect(detail).toContainText('¥3.250000')
  await expect(detail).toContainText('¥0.000000')
})

test('最新查询胜出，翻页只使用已提交条件，失败不残留旧结果', async ({ page }) => {
  await prepare(page)
  let releaseSlow!: () => void
  const slowGate = new Promise<void>(resolve => { releaseSlow = resolve })
  let slowStarted!: () => void
  const started = new Promise<void>(resolve => { slowStarted = resolve })
  let slowFinished!: () => void
  const finished = new Promise<void>(resolve => { slowFinished = resolve })
  const queries: string[] = []
  await page.route('**/api/operational-closure/lists/high-value?**', async route => {
    const url = new URL(route.request().url())
    const code = url.searchParams.get('productCode') || 'INITIAL'
    queries.push(code)
    if (code === 'SLOW') { slowStarted(); await slowGate }
    if (code === 'FAIL') { await route.fulfill({ status: 500, json: { message: '测试请求失败' } }); return }
    await route.fulfill({ json: pageResult(route, code) }).catch(() => {})
    if (code === 'SLOW') slowFinished()
  })
  await page.goto('/features/high-value-consumables')
  await expect(chargeBody(page)).toContainText('INITIAL')
  const input = page.getByPlaceholder('医院目录编码')
  await input.fill('SLOW')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await started
  await input.fill('LATEST')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(chargeBody(page)).toContainText('LATEST')
  releaseSlow()
  await finished
  await expect(chargeBody(page)).toContainText('LATEST')
  expect(queries).toEqual(['INITIAL', 'SLOW', 'LATEST'])
  await input.fill('DRAFT')
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(chargeBody(page)).toContainText('LATEST')
  expect(queries.at(-1)).toBe('LATEST')
  await input.fill('FAIL')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByRole('alert')).toBeVisible()
  await expect(chargeBody(page)).not.toContainText('LATEST')
  await expect(chargeBody(page).getByRole('row')).toHaveCount(0)
  await expect(page.getByText(/显示 0-0 条，共 0 条/)).toBeVisible()
})

test('登录后用户接口失败必须留在登录页并说明原因', async ({ page }) => {
  await page.route('**/api/auth/login', route => route.fulfill({ json: envelope({ token: 'test-token' }) }))
  await page.route('**/api/auth/me', route => route.fulfill({ status: 503, json: { message: '用户信息暂时不可用' } }))
  await page.goto('/login')
  await page.getByRole('textbox', { name: '用户名' }).fill('tester')
  await page.getByRole('textbox', { name: '密码' }).fill('test-password')
  await page.getByRole('button', { name: /^登\s*录$/ }).click()
  await expect(page.locator('.login-error')).toBeVisible()
  await expect(page).toHaveURL(/login/)
})

test('刷新先验证服务端权限，不用缓存权限发起业务请求', async ({ page }) => {
  await prepare(page)
  let reads = 0
  await page.route('**/api/auth/me', route => route.fulfill({ json: envelope({ ...user, roles: [], permissionCodes: [], menuCodes: [] }) }))
  await page.route('**/api/operational-closure/lists/high-value?**', route => { reads++; return route.fulfill({ json: result('DENIED') }) })
  await page.goto('/features/high-value-consumables')
  await expect(page).toHaveURL(/forbidden/)
  expect(reads).toBe(0)
})


test('日期校验、回车查询、空结果和失败重试', async ({ page }) => {
  await page.route(url => url.pathname.startsWith('/api/'), route => route.fulfill({ json: envelope({ rows: [], total: 0 }) }))
  await prepare(page)
  let reads = 0
  let failed = true
  await page.route('**/api/operational-closure/lists/high-value?**', route => {
    reads++
    const code = new URL(route.request().url()).searchParams.get('productCode')
    if (code === 'RETRY' && failed) return route.fulfill({ status: 503, json: { message: '暂时不可用' } })
    if (code === 'EMPTY') return route.fulfill({ json: envelope({ rows: [], total: 0, page: 1, size: 20 }) })
    return route.fulfill({ json: pageResult(route, code || 'INITIAL') })
  })
  await page.goto('/features/high-value-consumables')
  await expect(page.locator('.charge-table-panel .el-table__body-wrapper tbody')).toContainText('INITIAL')
  const validReads = reads
  await page.getByPlaceholder('开始日期').fill('2026-09-12')
  await page.getByPlaceholder('结束日期').fill('2026-09-11')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByText('开始日期不能晚于结束日期')).toBeVisible()
  const beforeInvalidQuery = reads
  expect(beforeInvalidQuery).toBe(validReads)
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(page.getByRole('alert')).toHaveCount(0)
  const input = page.getByPlaceholder('医院目录编码')
  await input.fill('EMPTY')
  await input.press('Enter')
  await expect(page.getByText(/显示 0-0 条，共 0 条/)).toBeVisible()
  await expect(page.getByRole('button', { name: '查询', exact: true })).toBeEnabled()
  const failedResponse = page.waitForResponse(response => response.status() === 503 && response.url().includes('productCode=RETRY'))
  await input.fill('RETRY')
  await input.press('Enter')
  await failedResponse
  await expect(page.getByText(/显示 0-0 条，共 0 条/)).toBeVisible()
  failed = false
  await page.getByRole('button', { name: '刷新数据', exact: true }).click()
  await expect(page.locator('.charge-table-panel .el-table__body-wrapper tbody')).toContainText('RETRY')
  await expect(page.getByRole('alert')).toHaveCount(0)
})

test('认证初始化只请求一次，业务401清理缓存并保留返回路径', async ({ page }) => {
  await prepare(page)
  let meReads = 0
  let expired = false
  await page.route('**/api/auth/me', route => { meReads++; return route.fulfill({ json: envelope(user) }) })
  await page.route('**/api/operational-closure/lists/high-value?**', route => expired
    ? route.fulfill({ status: 401, json: { message: '登录已失效' } })
    : route.fulfill({ json: pageResult(route, 'INITIAL') }))
  await page.goto('/features/high-value-consumables')
  await expect(chargeBody(page)).toContainText('INITIAL')
  expect(meReads).toBe(1)
  expired = true
  await page.getByRole('button', { name: '刷新数据', exact: true }).click()
  await expect(page).toHaveURL(/login\?redirect=/)
  expect(await page.evaluate(() => [localStorage.getItem('spd.token'), localStorage.getItem('spd.user')])).toEqual([null, null])
})

test('窄屏和宽屏下滚动条末端对齐且只读用户不显示计费入口', async ({ page }) => {
  await prepare(page)
  await page.route('**/api/auth/me', route => route.fulfill({ json: envelope({ ...user, roles: [], permissionCodes: [], menuCodes: ['high-value-consumables'] }) }))
  await page.route('**/api/operational-closure/lists/high-value?**', route => route.fulfill({ json: pageResult(route, 'INITIAL') }))
  await page.goto('/features/high-value-consumables')
  await expect(chargeBody(page)).toContainText('INITIAL')
  await expect(page.getByRole('tab', { name: '高值耗材计费操作' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '计费采集与补采' })).toHaveCount(0)
  for (const width of [1366, 900, 1920]) {
    await page.setViewportSize({ width, height: 900 })
    const scroll = chargeScroller(page)
    await scroll.hover()
    await page.mouse.wheel(5000, 0)
    await expect.poll(() => scroll.evaluate(el => Math.abs(el.scrollWidth - el.clientWidth - el.scrollLeft))).toBeLessThan(2)
  }
  await expect(page.getByRole('heading', { name: '收费耗材明细查询' })).toBeVisible()
  await page.screenshot({ path: 'output/playwright/charge-detail-pilot.png', fullPage: true })
})
