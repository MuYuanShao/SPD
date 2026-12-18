import { expect, test } from '@playwright/test'

test('采购收货按订单行限制实收并允许按基础单位验收', async ({ page }) => {
  const user = { userId: 1, username: 'tester', status: 1, roles: ['ROLE_ADMIN'],
    permissionCodes: ['*'], menuCodes: ['*'], dataScope: 1 }
  await page.addInitScript(u => {
    localStorage.setItem('spd.token', 'receiving-test')
    localStorage.setItem('spd.user', JSON.stringify(u))
  }, user)
  const order = { orderNo: 'CG001', supplierName: '测试配送商', supplierId: 9 }
  const items = [11, 12].map(purchaseOrderItemId => ({
    productCode: 'P1', productName: '测试耗材', pendingQuantity: 10, minPurchaseQty: 10, purchaseOrderItemId
  }))
  let received: unknown
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    let data: unknown = { rows: [], total: 0, page: 1, size: 20, summary: {} }
    if (path.endsWith('/auth/me')) data = user
    if (path.endsWith('/options/purchase-orders')) data = { rows: [order], total: 1 }
    if (path.endsWith('/options/warehouses')) data = { rows: [{ warehouseName: '中心库', warehouseCode: 'A' }] }
    if (path.endsWith('/purchase-order/CG001/items')) data = { order, items }
    if (path.endsWith('/receiving-orders') && route.request().method() === 'POST') {
      received = route.request().postDataJSON()
      data = { receivingNo: 'RK001' }
    }
    return route.fulfill({ json: { code: 0, data } })
  })
  await page.goto('/features/receiving-acceptance')
  await page.getByRole('button', { name: '新增收货', exact: true }).click()
  const fields = page.locator('.receiving-entry-fields')
  await fields.locator('label').filter({ hasText: '收货库房' }).locator('.el-select').click()
  await page.getByRole('option', { name: '中心库' }).click()
  await fields.locator('label').filter({ hasText: '采购订单' }).locator('.el-select').click()
  await page.getByRole('option', { name: /CG001/ }).click()
  const save = page.getByRole('button', { name: '保存', exact: true })
  const qty = page.getByLabel('收货数量 1', { exact: true })
  await qty.fill('11')
  await expect(save).toBeDisabled()
  await qty.fill('10')
  await page.getByLabel('不合格数量 1', { exact: true }).fill('2')
  await expect(page.getByLabel('合格数量 1', { exact: true })).toHaveValue('8')
  await save.click()
  await expect.poll(() => received).toMatchObject({ purchaseOrderNo: 'CG001', supplierId: 9,
    items: [{ purchaseOrderItemId: 11, qualifiedQuantity: 8 }, { purchaseOrderItemId: 12, quantity: 10 }] })
})
