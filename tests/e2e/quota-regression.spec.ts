import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('spd.token', 'quota-ui-fixture'))
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const url = new URL(route.request().url())
    const path = url.pathname
    const rows = (items: unknown[]) => ({ rows: items, total: items.length, page: 1, size: 20 })
    let data: unknown = rows([])
    if (path === '/api/auth/me') data = { username: 'tester', roles: ['ROLE_ADMIN'], permissionCodes: ['*'], menuCodes: ['*'] }
    if (path === '/api/print-templates/label-print') data = { templates: [], defaultTemplateId: 0 }
    if (path.endsWith('/labels/warehouses')) data = [{ warehouseId: 6, warehouseName: '中心库', warehouseCode: 'WH6' }]
    if (path.endsWith('/labels')) data = rows([{ labelNo: 'D202612140001', productName: '手套', packageQuantity: 10,
      warehouseName: '中心库', status: 'pending_print', printCount: 0 }])
    if (path.endsWith('/print')) data = { labelNo: 'D202612140001', printCount: 1, status: 'available' }
    if (path.endsWith('/templates')) data = rows((url.searchParams.has('historyCode') ? [2, 1] : [2]).map(versionNo => ({
      templateCode: 'T001', templateName: '手套', productName: '手套', productCode: 'P001',
      currentVersion: versionNo === 2, templateId: versionNo, versionNo, status: '启用', quantity: 10, unit: '个'
    })))
    if (path.endsWith('/packable-loose-stock')) data = rows([url.searchParams.get('view') === 'summary'
      ? { warehouseId: 6, productId: 9, productName: '手套', warehouseName: '中心库', batchCount: 2, reservedQty: 10, packageQuantity: 10, availableQty: 16, packableCount: 1 }
      : { systemBatchNo: 'QP-BATCH-1', availableQty: 8 }, ...(url.searchParams.has('productId') ? [{ systemBatchNo: 'QP-BATCH-2', availableQty: 8 }] : [])])
    await route.fulfill({ json: { code: 0, data } })
  })
})

test('汇总按商品和库房下钻，查看模板历史版本', async ({ page }) => {
  await page.goto('/features/packable-loose-snapshot')
  const batches = page.waitForRequest(req => req.url().includes('warehouseId=6') && req.url().includes('productId=9'))
  await page.getByRole('button', { name: '2 个批次' }).click()
  await batches
  await expect(page.getByRole('dialog')).toContainText('QP-BATCH-2')
  await page.goto('/features/quota-template-maintenance')
  await page.getByRole('button', { name: /T001.*历史/ }).click()
  await expect(page.getByRole('dialog')).toContainText('历史版本')
  await expect(page.getByRole('dialog').locator('tbody tr')).toHaveCount(2)
})

test('取消出纸不登记，确认出纸携带原打印次数，库房按 ID 查询', async ({ page }) => {
  const callbacks: string[] = []
  page.on('request', req => { if (req.method() === 'PUT' && req.url().includes('/print?')) callbacks.push(req.url()) })
  await page.addInitScript(() => {
    Object.assign(window, { BrowserPrint: { getDefaultDevice() { throw new Error('默认打印不应调用 Zebra') } } })
    window.print = () => {}
    window.open = () => ({ document: document.implementation.createHTMLDocument(), focus() {}, print() {}, close() {} }) as Window
  })
  await page.goto('/features/quota-label-unpack')
  const print = page.getByRole('button', { name: '打印', exact: true }).first()
  page.once('dialog', dialog => dialog.dismiss())
  await print.click()
  await page.getByRole('dialog', { name: '打印标签' }).getByRole('button', { name: '确认打印' }).click()
  await expect(page.getByText(/未确认出纸/).first()).toBeVisible()
  expect(callbacks).toHaveLength(0)
  page.once('dialog', dialog => dialog.accept())
  await print.click()
  await page.getByRole('dialog', { name: '打印标签' }).getByRole('button', { name: '确认打印' }).click()
  await expect.poll(() => callbacks.length).toBe(1)
  expect(callbacks[0]).toContain('expectedPrintCount=0')
  await page.getByRole('combobox', { name: '标签库房' }).click()
  await page.getByRole('option', { name: /WH6/ }).click()
  const filtered = page.waitForRequest(req => req.url().includes('/labels?') && req.url().includes('warehouseId=6'))
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await filtered
})

test('未安装 Zebra 时显式选择本地打印不降级、不登记', async ({ page }) => {
  const registrations: string[] = []
  page.on('request', req => { if (req.method() === 'PUT' && req.url().includes('/print?')) registrations.push(req.url()) })
  await page.goto('/features/quota-label-unpack')
  await page.getByRole('button', { name: '打印', exact: true }).first().click()
  await page.getByText('Zebra 本地打印', { exact: true }).click()
  await page.getByRole('dialog', { name: '打印标签' }).getByRole('button', { name: '确认打印' }).click()
  await expect(page.getByText(/Zebra 本地打印服务不可用/).first()).toBeVisible()
  expect(registrations).toEqual([])
})

test('Zebra 发送失败不登记，恢复后确认补打只登记一次', async ({ page }) => {
  await page.route(url => url.pathname === '/api/quota-packages/labels', route => route.fulfill({
    json: { code: 0, data: { rows: [{ labelNo: 'D202612150001', status: 'available', printCount: 2,
      warehouseName: '中心库', productName: '手套', packageQuantity: 10 }], total: 1, page: 1, size: 20 } }
  }))
  const registrations: string[] = []
  await page.route(url => url.pathname.endsWith('/D202612150001/print'), async route => {
    registrations.push(new URL(route.request().url()).searchParams.get('expectedPrintCount') ?? '')
    await route.fulfill({ json: { code: 0, data: { labelNo: 'D202612150001', printCount: 3, status: 'available' } } })
  })
  await page.addInitScript(() => {
    let connected = false
    Object.assign(window, { BrowserPrint: {
      getDefaultDevice(_type: string, success: (printer: object) => void) {
        success({ name: '模拟 Zebra', send(zpl: string, done: () => void, fail: (error: string) => void) {
          if (!connected) {
            connected = true
            fail('打印机连接中断')
            return
          }
          if (!zpl.includes('^BC') || !zpl.includes('^FDD202612150001^FS')) return fail('缺少标签条码')
          done()
        } })
      }
    } })
  })
  await page.goto('/features/quota-label-unpack')
  const print = page.getByRole('button', { name: '重打', exact: true }).first()
  await print.click()
  await page.getByText('Zebra 本地打印', { exact: true }).click()
  await page.getByRole('dialog', { name: '打印标签' }).getByRole('button', { name: '确认打印' }).click()
  await expect(page.getByText(/打印机连接中断/).first()).toBeVisible()
  expect(registrations).toEqual([])
  page.once('dialog', dialog => dialog.accept())
  await print.click()
  await expect(page.getByRole('radio', { name: '浏览器打印' })).toBeChecked()
  await page.getByText('Zebra 本地打印', { exact: true }).click()
  await page.getByRole('dialog', { name: '打印标签' }).getByRole('button', { name: '确认打印' }).click()
  await expect.poll(() => registrations).toEqual(['2'])
})
