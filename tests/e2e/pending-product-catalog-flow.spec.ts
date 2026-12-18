import { expect, test } from '@playwright/test'

const ok = (data: unknown) => ({ code: 0, message: 'ok', data, timestamp: new Date().toISOString() })

test('新增目录附件失败重试不重复创建申请', async ({ page }) => {
  let createCount = 0
  let uploadCount = 0
  const pageErrors: string[] = []
  const consoleErrors: string[] = []
  page.on('pageerror', (error) => pageErrors.push(error.message))
  page.on('console', (message) => { if (message.type() === 'error') consoleErrors.push(message.text()) })

  await page.addInitScript(() => {
    localStorage.setItem('spd.token', 'e2e-token')
    localStorage.setItem('spd.user', JSON.stringify({
      userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'],
      permissionCodes: ['*'], menuCodes: ['*'], dataScope: 1
    }))
  })

  await page.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path.endsWith('/auth/login')) {
      return route.fulfill({ json: ok({ token: 'e2e-token', tokenType: 'Bearer', userId: 1, username: 'admin' }) })
    }
    if (path.endsWith('/auth/me')) {
      return route.fulfill({ json: ok({
        userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'], permissionCodes: ['*'],
        menuCodes: ['*'], dataScope: 1
      }) })
    }
    if (path.endsWith('/pending-product-applications') && request.method() === 'GET') {
      return route.fulfill({ json: ok({ rows: [], total: 0, page: 1, size: 25,
        typeCounts: [], summary: { typeCounts: [] } }) })
    }
    if (path.endsWith('/pending-product-applications/partner-options')) {
      return route.fulfill({ json: ok({ manufacturers: [], suppliers: [] }) })
    }
    if (path.endsWith('/pending-product-applications') && request.method() === 'POST') {
      createCount += 1
      return route.fulfill({ json: ok({ applicationNo: 'SP20260831001', productCode: 'P001' }) })
    }
    if (path.endsWith('/pending-product-applications/SP20260831001/attachments')) {
      uploadCount += 1
      if (uploadCount === 1) return route.fulfill({ status: 500, json: { message: 'upload failed' } })
      return route.fulfill({ json: ok({ attachmentId: 10 }) })
    }
    return route.fulfill({ json: ok({}) })
  })

  await page.goto('/features/pending-product-catalog')
  await page.waitForTimeout(500)
  expect(pageErrors).toEqual([])
  expect(consoleErrors).toEqual([])
  await expect(page).toHaveURL(/pending-product-catalog/)
  await expect(page.locator('body')).toContainText('待审批目录')
  await page.getByRole('button', { name: '新增', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText(/^(申请信息|申请类型|申请原因)$/)).toHaveCount(0)
  await dialog.getByLabel("商品编码", { exact: true }).fill("P001")
  await dialog.getByLabel(/商品名称/).fill("医用外科缝合线 3-0 尼龙线")
  await dialog.getByLabel(/规格型号/).fill("500ml 棕色瓶装 院内配送")
  await dialog.getByLabel("基本单位", { exact: true }).fill("支")
  await dialog.getByLabel('注册证号', { exact: true }).fill('测试注册证-001')
  await dialog.getByLabel('注册证有效期', { exact: true }).fill('2099-12-31')
  await dialog.getByLabel('审批备注', { exact: true }).fill("用于门诊")

  await dialog.locator('input[type="file"]').setInputFiles({
    name: 'qualification (1).pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4 test')
  })
  await expect(page.getByText(/请重命名后重新选择/)).toBeVisible()
  expect(uploadCount).toBe(0)
  await dialog.locator('input[type="file"]').setInputFiles({
    name: 'qualification.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4 test')
  })
  await dialog.getByRole('button', { name: '提交审批' }).click()
  await expect(page.getByText(/已创建，1 个附件上传失败/)).toBeVisible()
  expect(createCount).toBe(1)

  await dialog.getByRole('button', { name: '提交审批' }).click()
  await expect(dialog).toBeHidden()
  expect(createCount).toBe(1)
  expect(uploadCount).toBe(2)
})

test('新增目录提交备注并保留商品名称和规格原文', async ({ page }) => {
  let submittedBody: Record<string, unknown> | null = null
  const pageErrors: string[] = []
  page.on('pageerror', (error) => pageErrors.push(error.message))

  await page.addInitScript(() => {
    localStorage.setItem('spd.token', 'e2e-token')
    localStorage.setItem('spd.user', JSON.stringify({
      userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'],
      permissionCodes: ['*'], menuCodes: ['*'], dataScope: 1
    }))
  })

  await page.route('**/*', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path.endsWith('/auth/login')) {
      return route.fulfill({ json: ok({ token: 'e2e-token', tokenType: 'Bearer', userId: 1, username: 'admin' }) })
    }
    if (path.endsWith('/auth/me')) {
      return route.fulfill({ json: ok({
        userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'], permissionCodes: ['*'],
        menuCodes: ['*'], dataScope: 1
      }) })
    }
    if (path.endsWith('/pending-product-applications') && request.method() === 'GET') {
      return route.fulfill({ json: ok({ rows: [], total: 0, page: 1, size: 25,
        typeCounts: [], summary: { typeCounts: [] } }) })
    }
    if (path.endsWith('/pending-product-applications/partner-options')) {
      return route.fulfill({ json: ok({ manufacturers: [], suppliers: [] }) })
    }
    if (path.endsWith('/pending-product-applications') && request.method() === 'POST') {
      submittedBody = request.postDataJSON() as Record<string, unknown>
      return route.fulfill({ json: ok({ applicationNo: 'SP20260831002', productCode: 'P002' }) })
    }
    return route.fulfill({ json: ok({}) })
  })

  await page.goto('/features/pending-product-catalog')
  await page.waitForTimeout(500)
  await page.getByRole('button', { name: '新增', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText(/^(申请信息|申请类型|申请原因)$/)).toHaveCount(0)
  await dialog.getByLabel("商品编码", { exact: true }).fill("P001")
  await dialog.getByLabel(/商品名称/).fill("医用外科缝合线 3-0 尼龙线")
  await dialog.getByLabel(/规格型号/).fill("500ml 棕色瓶装 院内配送")
  await dialog.getByLabel("基本单位", { exact: true }).fill("支")
  await dialog.getByLabel('注册证号', { exact: true }).fill('测试注册证-001')
  await dialog.getByLabel('注册证有效期', { exact: true }).fill('2099-12-31')
  await expect(dialog.locator('.catalog-detail-record h2')).toHaveText([
    '基础信息', '采购与价格', '医保分类与支付', '物资与财务分类', '商品属性与外部编码',
    '管理属性', '资质与注册', '资质附件与审批备注'
  ])
  await expect(dialog.getByRole('heading', { name: '商品速览' })).toBeVisible()
  await dialog.getByLabel('审批备注', { exact: true }).fill("用于门诊")

  await dialog.getByRole('button', { name: '提交审批' }).click()
  await expect(dialog).toBeHidden()
  expect(pageErrors).toEqual([])
  expect(submittedBody).not.toBeNull()

  expect(submittedBody).toHaveProperty('specModel', '500ml 棕色瓶装 院内配送')
  expect(submittedBody).toHaveProperty('productName', '医用外科缝合线 3-0 尼龙线')
  expect(submittedBody).toHaveProperty('applicationType', '新品准入')
  expect(submittedBody).toHaveProperty('changeReason', '用于门诊')
  expect(submittedBody).not.toHaveProperty('status')
})
