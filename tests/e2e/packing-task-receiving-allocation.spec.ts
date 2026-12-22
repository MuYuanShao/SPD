import { expect, test, type APIRequestContext } from '@playwright/test'

/**
 * 打包任务确认界面「按验收单分配散货」流程冒烟用例。
 *
 * 该用例会在真实 MySQL 中自建冒烟数据（收货单草稿 → 审核入库 → 新建打包任务预占 1 包），
 * 再驱动浏览器验证页面交互：查询验收单散货 → 部分分配 → 全部打包分配 → 分配明细与预占数量更新。
 * 数据可重复创建（每次使用新批号与自动编号），不依赖预置业务数据。
 */
const USERNAME = process.env.SPD_E2E_USERNAME
const PASSWORD = process.env.SPD_E2E_PASSWORD
const APPROVER_USERNAME = process.env.SPD_E2E_APPROVER_USERNAME
const APPROVER_PASSWORD = process.env.SPD_E2E_APPROVER_PASSWORD
const PRODUCT_CODE_OVERRIDE = process.env.SPD_E2E_PACK_PRODUCT
const TEMPLATE_CODE_OVERRIDE = process.env.SPD_E2E_PACK_TEMPLATE
const WAREHOUSE_NAME_OVERRIDE = process.env.SPD_E2E_PACK_WAREHOUSE

interface AllocationFixture {
  receivingNo: string
  taskNo: string
  productionBatchNo: string
  productCode: string
  templateCode: string
  warehouseName: string
  packageQuantity: number
}

async function apiLogin(request: APIRequestContext, username: string, password: string) {
  const response = await request.post('/api/auth/login', {
    data: { username, password }
  })
  const body = await response.json()
  if (!response.ok() || body.code !== 0 || !body.data?.token) {
    throw new Error(`测试账号登录失败，HTTP ${response.status()}`)
  }
  const token = body.data.token as string
  const me = await request.get('/api/auth/me', { headers: { Authorization: `Bearer ${token}` } })
  const { code, data } = await me.json()
  if (!me.ok() || code !== 0 || !data?.userId || !Array.isArray(data.roles) || !Array.isArray(data.permissionCodes)) {
    throw new Error('无法核实测试账号身份与权限')
  }
  return { token, userId: String(data.userId), roles: data.roles as string[], permissions: data.permissionCodes as string[] }
}

async function createFixture(request: APIRequestContext, token: string, approverToken: string): Promise<AllocationFixture> {
  const auth = { Authorization: `Bearer ${token}` }

  const templatesResponse = await request.get('/api/quota-packages/templates', {
    headers: auth,
    params: { page: 1, size: 200 }
  })
  const templatesBody = await templatesResponse.json()
  const templates = (templatesBody.data?.rows ?? []) as Array<Record<string, unknown>>
  const template = templates.find((item) => {
    const active = item.status === '启用'
    const matchesTemplate = !TEMPLATE_CODE_OVERRIDE || item.templateCode === TEMPLATE_CODE_OVERRIDE
    const matchesProduct = !PRODUCT_CODE_OVERRIDE || item.productCode === PRODUCT_CODE_OVERRIDE
    const quantity = Number(item.quantity ?? 0)
    return active && matchesTemplate && matchesProduct && quantity > 0 && quantity <= 10
  })
  if (!template) {
    throw new Error('没有可用的启用定数包模板，无法构建按验收单分配冒烟数据')
  }
  const templateCode = String(template.templateCode)
  const productCode = String(template.productCode)
  const packageQuantity = Number(template.quantity)
  const productResponse = await request.get(`/api/master-data/hospital-products/${encodeURIComponent(productCode)}`, { headers: auth })
  const productBody = await productResponse.json()
  const supplierName = productBody.data?.supplierName as string | undefined
  if (!supplierName) throw new Error(`商品 ${productCode} 未维护配送商`)

  const packingOptionsResponse = await request.get('/api/quota-packages/packing-options', { headers: auth })
  const packingOptionsBody = await packingOptionsResponse.json()
  const warehouses = (packingOptionsBody.data?.warehouses ?? []) as Array<Record<string, unknown>>
  const warehouse = WAREHOUSE_NAME_OVERRIDE
    ? warehouses.find((item) => item.warehouseName === WAREHOUSE_NAME_OVERRIDE)
    : warehouses.find((item) => item.warehouseName === 'SPD中心库') ?? warehouses[0]
  const warehouseName = String(warehouse?.warehouseName ?? '')
  if (!warehouseName) {
    throw new Error('没有可用库房，无法构建按验收单分配冒烟数据')
  }

  // 1. 创建收货单草稿：按模板每包数量准备 10 包的合格散货。
  const productionBatchNo = `SMOKE-${Date.now()}`
  const createResponse = await request.post('/api/receiving-orders', {
    headers: auth,
    data: {
      supplierName,
      warehouseName,
      receivingType: 'normal',
      isAgent: false,
      remark: 'Playwright冒烟：按验收单分配散货',
      items: [
        {
          productCode,
          productionBatchNo,
          productionDate: '2026-08-01',
          expireDate: '2028-12-31',
          quantity: packageQuantity * 10,
          qualifiedQuantity: packageQuantity * 10,
          unqualifiedQuantity: 0
        }
      ]
    }
  })
  const createBody = await createResponse.json()
  if (createBody.code !== 0 || !createBody.data?.receivingNo) {
    throw new Error(`创建收货单失败，HTTP ${createResponse.status()}，业务码 ${createBody.code}`)
  }
  const receivingNo = createBody.data.receivingNo as string

  // 2. 审核入库，生成系统批次和可用散货库存。
  const approveResponse = await request.put(`/api/receiving-orders/${encodeURIComponent(receivingNo)}/approve`, {
    headers: { Authorization: `Bearer ${approverToken}` },
    data: { opinion: '冒烟用例审核入库' }
  })
  const approveBody = await approveResponse.json()
  expect(approveResponse.status()).toBe(200)
  expect(approveBody.code).toBe(0)
  expect(approveBody.data?.receivingNo).toBe(receivingNo)
  expect(approveBody.data?.status).toBe('approved')

  // 3. 新建打包任务，按模板预占 1 包。
  const taskResponse = await request.post('/api/quota-packages/packing-tasks', {
    headers: auth,
    data: { templateCode, warehouseName, packageCount: 1 }
  })
  const taskBody = await taskResponse.json()
  if (taskBody.code !== 0 || !taskBody.data?.taskNo) {
    throw new Error(`创建打包任务失败，HTTP ${taskResponse.status()}，业务码 ${taskBody.code}`)
  }

  return {
    receivingNo,
    taskNo: taskBody.data.taskNo as string,
    productionBatchNo,
    productCode,
    templateCode,
    warehouseName,
    packageQuantity
  }
}

test('打包任务确认界面支持按验收单号分配散货（查询→部分分配→全部打包分配）', async ({ page, request }) => {
  if (!USERNAME || !PASSWORD || !APPROVER_USERNAME || !APPROVER_PASSWORD) {
    throw new Error('请通过隔离验收脚本提供制单人与独立审批员账号')
  }
  const maker = await apiLogin(request, USERNAME, PASSWORD)
  const approver = await apiLogin(request, APPROVER_USERNAME, APPROVER_PASSWORD)
  expect(maker.userId).not.toBe(approver.userId)
  expect(maker.permissions.some(code => code === '*' || code === 'receiving-order:create')).toBe(true)
  expect(approver.roles).toContain('ROLE_APPROVER')
  expect(approver.roles).not.toContain('ROLE_ADMIN')
  expect(approver.permissions).not.toContain('*')
  expect(approver.permissions).toContain('receiving-order:approve')
  await page.goto('/features/packing-task-confirmation')
  const username = page.getByRole('textbox', { name: '用户名' })
  await username.fill(USERNAME)
  await page.getByRole('textbox', { name: '密码' }).fill(PASSWORD)
  await page.getByRole('button', { name: /^登\s*录$/ }).click()
  await expect(username).toBeHidden()
  const fixture = await createFixture(request, maker.token, approver.token)
  test.info().annotations.push({ type: '冒烟单据', description: `${fixture.receivingNo} / ${fixture.taskNo}` })
  await page.reload()

  // 页面标题（h2）在紧凑数据工作台模式下被样式隐藏，改用分配页签与任务表断言页面就绪
  await expect(page.getByRole('tab', { name: '按验收单分配' })).toBeVisible()
  const taskRow = page.getByRole('row').filter({ hasText: fixture.taskNo })
  await expect(taskRow).toBeVisible()

  // 查询验收单当前可用散货（建单预占按效期 FIFO 可能落在其它批次，动态取实际可用量）
  const looseResponse = await request.get('/api/quota-packages/receiving-loose-stock', {
    headers: { Authorization: `Bearer ${maker.token}` },
    params: { receivingNo: fixture.receivingNo }
  })
  const looseBody = await looseResponse.json()
  const initialAvailable = Number(looseBody.data?.[0]?.availableQty ?? 0)
  const partialQty = fixture.packageQuantity * 3
  expect(initialAvailable).toBeGreaterThan(partialQty)
  expect(initialAvailable % fixture.packageQuantity).toBe(0)

  const allocatePanel = page.locator('.receiving-allocate-panel')
  await page.getByRole('tab', { name: '按验收单分配' }).click()
  const looseTable = allocatePanel.locator('.pt-sub-group').filter({ hasText: '可用散货' }).locator('.el-table__body')
  const allocationTable = allocatePanel.locator('.pt-sub-group').filter({ hasText: '已分配' }).locator('.el-table__body')

  // 选择任务并查询验收单散货
  const taskPicker = allocatePanel.locator('.el-select__wrapper')
  await taskPicker.click()
  await page.getByRole('option', { name: new RegExp(fixture.taskNo) }).click()
  await page.getByLabel('验收单号').fill(fixture.receivingNo)
  await page.getByRole('button', { name: '查询散货' }).click()
  await expect(looseTable).toBeVisible()
  await expect(looseTable.locator('tbody tr').first()).toContainText(fixture.productCode)
  await expect(looseTable.locator('tbody tr').first().locator('td').nth(3)).toContainText(String(initialAvailable))

  // 部分分配 3 包：剩余保持散货库存，生成验收单来源分配明细。
  const confirmAllocation = async (qty: number) => {
    await allocatePanel.getByRole('button', { name: '确认分配' }).click()
    const dialog = page.getByRole('dialog', { name: '确认分配' })
    await expect(dialog).toContainText(`散货 ${qty} 分配到任务 ${fixture.taskNo}`)
    await expect(dialog).toContainText('分配后剩余散货继续保留在库存中')
    await dialog.getByRole('button', { name: '确认分配', exact: true }).click()
    await expect(page.getByText(`${fixture.taskNo} 已按验收单 ${fixture.receivingNo} 分配 ${qty}`, { exact: true }).first()).toBeVisible()
  }
  await allocatePanel.getByRole('radio', { name: '指定包数' }).click()
  await allocatePanel.getByPlaceholder('输入包数').fill('3')
  await expect(allocatePanel.locator('.pt-alloc-qty-preview')).toContainText(`= ${partialQty}`)
  await confirmAllocation(partialQty)
  await expect(looseTable.locator('tbody tr').first().locator('td').nth(3)).toHaveText(String(initialAvailable - partialQty))

  await allocatePanel.getByRole('tab', { name: '已分配记录' }).click()
  const receivingRows = allocationTable.locator('tbody tr').filter({ hasText: fixture.receivingNo })
  await expect(receivingRows).toHaveCount(1)
  await expect(receivingRows.first().locator('td').nth(4)).toHaveText(String(partialQty))

  // 全部打包分配：剩余全部转入任务，验收单不再有散货
  await allocatePanel.getByRole('tab', { name: '散货批次' }).click()
  await allocatePanel.getByRole('radio', { name: `全部可分配（${initialAvailable - partialQty}）` }).click()
  await confirmAllocation(initialAvailable - partialQty)
  await expect(page.getByText('该验收单没有可分配的散货库存', { exact: true }).first()).toBeVisible()
  await expect(allocatePanel.locator('.pt-alloc-empty')).toHaveText('暂无可分配散货')
  await expect(looseTable).toHaveCount(0)
  await allocatePanel.getByRole('tab', { name: '已分配记录' }).click()
  await expect(receivingRows).toHaveCount(2)
  const allocatedQuantities = await receivingRows.locator('td:nth-child(5)').allTextContents()
  expect(allocatedQuantities.map(Number).sort((a, b) => a - b))
    .toEqual([partialQty, initialAvailable - partialQty].sort((a, b) => a - b))

  // 最终任务预占散货包含建单预占和两次分配。
  await taskPicker.click()
  const taskOption = page.getByRole('option', { name: new RegExp(fixture.taskNo) })
  await expect(taskOption).toContainText(`已预占 ${initialAvailable + fixture.packageQuantity}`)
  console.log(`验收单 ${fixture.receivingNo}，任务 ${fixture.taskNo}，散货 ${initialAvailable}，部分分配 ${partialQty}，全部分配 ${initialAvailable - partialQty}，最终预占 ${initialAvailable + fixture.packageQuantity}`)
})
