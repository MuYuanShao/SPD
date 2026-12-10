import { expect, test } from '@playwright/test'

test('真实 MySQL 拣配配送可查询、选择并减配出库', async ({ page, request }) => {
  const username = process.env.SPD_E2E_USERNAME
  const password = process.env.SPD_E2E_PASSWORD
  test.skip(process.env.SPD_E2E_REAL_PICKING !== 'true' || !username || !password, '按需启用真实库存测试')
  const root = '/api/operational-closure'
  const login = await request.post('/api/auth/login', { data: { username, password } })
  const session = await login.json()
  expect(session.code).toBe(0)
  const headers = { Authorization: `Bearer ${session.data.token}` }
  const read = async (path: string, params?: Record<string, string>) => {
    const body = await (await request.get(path, { headers, params })).json()
    expect(body.code, JSON.stringify(body).slice(0, 400)).toBe(0)
    return body.data
  }
  const options = await read(root + '/options')
  const department = options.departments.find((row: { deptCode: string }) => row.deptCode === 'DEPT-ORTH')
  const catalog = await read('/api/master-data/department-warehouse-catalogs', {
    deptName: department.deptName, productCode: 'HC0012454', page: '1', size: '20'
  })
  const product = catalog.rows.find((row: { productCode: string; deptName: string }) =>
    row.productCode === 'HC0012454' && row.deptName === department.deptName)
  expect(product, '测试科室库房须配置本次使用的散货商品').toBeTruthy()
  const routes = await read(`${root}/requisitions/departments/${department.deptCode}/warehouses`)
  const destination = routes.find((row: { name: string }) => row.name === product.warehouseName)
  const source = destination?.sourceWarehouses.find((row: { name: string }) => row.name === 'SPD中心库')
  expect(source, '目的库房须关联同院区 SPD 中心库').toBeTruthy()

  await page.setViewportSize({ width: 1600, height: 1000 })
  await page.goto('/features/picking-delivery')
  await page.getByRole('textbox', { name: '用户名' }).fill(username!)
  await page.getByRole('textbox', { name: '密码' }).fill(password!)
  await page.getByRole('button', { name: /^登\s*录$/ }).click()
  const filter = page.getByRole('search', { name: '待拣配申领查询' })
  await expect(filter).toBeVisible()
  const list = page.locator('.picking-panel--requisition')
  const filterActions = filter.getByRole('button')
  await expect(filterActions).toHaveText(['重置', '查询'])
  await expect(list.getByRole('columnheader', { name: '部分拣配完成时间' })).toBeVisible()
  const filterBox = await filter.boundingBox()
  const listBox = await list.boundingBox()
  expect(listBox!.y - filterBox!.y - filterBox!.height).toBeLessThanOrEqual(24)
  await expect(list.locator('.md-table-card .md-pagination')).toBeVisible()

  const existingFixture = process.env.SPD_E2E_PICKING_FIXTURE
  const created = existingFixture ? { code: 0, data: { requisitionNo: existingFixture } } : await (await request.post(root + '/requisitions', {
    headers,
    data: {
      deptCode: department.deptCode, destinationWarehouseId: destination.warehouseId,
      sourceWarehouseId: source.warehouseId, productCode: product.productCode, quantity: 2, requisitionMode: 'loose'
    }
  })).json()
  expect(created.code, JSON.stringify(created)).toBe(0)
  const requisitionNo = created.data.requisitionNo
  test.info().annotations.push({ type: '测试申领单', description: requisitionNo })
  if (!existingFixture) {
    const approved = await (await request.put(`${root}/requisitions/${requisitionNo}/action`, {
      headers, data: { action: 'approve', opinion: '拣配配送冒烟' }
    })).json()
    expect(approved.code, JSON.stringify(approved)).toBe(0)
  }
  const queue = await read(root + '/picking/requisitions')
  const approvalDate = queue.rows.find((row: { requisitionNo: string }) => row.requisitionNo === requisitionNo)?.requisitionCreatedAt?.slice(0, 10)
  expect(approvalDate).toMatch(/^\d{4}-\d{2}-\d{2}$/)

  const waitFor = (suffix: string) => page.waitForResponse(r => new URL(r.url()).pathname === root + suffix)
  await filter.getByRole('combobox', { name: '科室', exact: true }).selectOption(department.deptCode)
  await filter.getByLabel('审批开始日期').fill(approvalDate)
  await filter.getByLabel('审批结束日期').fill(approvalDate)
  const pending = waitFor('/picking/requisitions')
  await filter.getByRole('button', { name: '查询', exact: true }).click()
  const pendingResponse = await pending
  expect(new URL(pendingResponse.url()).searchParams.get('deptCode')).toBe(department.deptCode)
  expect(Object.fromEntries(new URL(pendingResponse.url()).searchParams)).toMatchObject({ dateFrom: approvalDate, dateTo: approvalDate })
  const selected = (await pendingResponse.json()).data.rows.find((row: { requisitionNo: string }) => row.requisitionNo === requisitionNo)
  expect(selected.remainingQty).toBe(2)
  const taskRow = list.getByRole('row').filter({ hasText: requisitionNo })
  const stock = waitFor('/picking/loose-stock')
  await taskRow.getByRole('button', { name: /^(已)?选择$/ }).click()
  const stockResult = await (await stock).json()
  expect(stockResult.code, JSON.stringify(stockResult).slice(0, 400)).toBe(0)
  await expect(taskRow.getByRole('button', { name: '已选择' })).toHaveAttribute('aria-pressed', 'true')
  const available = (rows: { availableQty: number }[]) => rows.reduce((total, row) => total + Number(row.availableQty), 0)
  const before = available(stockResult.data.rows)
  expect(before).toBeGreaterThanOrEqual(1)
  const detail = page.locator('.picking-panel--loose')
  await expect(detail.getByRole('columnheader', { name: '本次拣配数量' })).toBeVisible()
  await detail.getByRole('spinbutton', { name: /本次拣配数量/ }).first().fill('1')
  await page.screenshot({ path: 'output/playwright/picking-delivery-real.png', fullPage: true })
  const confirm = waitFor('/picking/confirm-loose')
  await page.getByRole('button', { name: '确认拣配出库', exact: true }).click()
  const confirmed = await (await confirm).json()
  expect(confirmed.code, JSON.stringify(confirmed)).toBe(0)
  expect(confirmed.data.quantity).toBe(1)
  await expect(page.getByText(new RegExp(`拣配出库完成.*${confirmed.data.deliveryNo}`))).toBeVisible()
  const refreshed = await read(root + '/picking/requisitions', { deptCode: department.deptCode })
  const residual = refreshed.rows.find((row: { requisitionNo: string }) => row.requisitionNo === requisitionNo)
  expect(residual).toMatchObject({ pickedQty: 1, remainingQty: 1, status: 'partial_picked' })
  const after = await read(root + '/picking/loose-stock', { itemId: String(selected.itemId), warehouseName: source.name })
  expect(available(after.rows)).toBe(before - 1)
  console.log(JSON.stringify({ requisitionNo, deliveryNo: confirmed.data.deliveryNo, before, after: available(after.rows), remaining: residual.remainingQty }))
})
