import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('spd.token', 'price-precision-fixture'))
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const path = new URL(route.request().url()).pathname
    const order = { orderNo: 'CG001', supplierName: '测试供应商', orderStatus: 'sent', totalAmount: 12.35,
      itemCount: 3, orderQuantity: 3, receivedQuantity: 0, remainingQuantity: 3 }
    const product = { productCode: 'P1', productName: '测试耗材', unit: '支', quantity: 1, estimatedUnitPrice: 12.345678, amount: 12.35 }
    const list = (rows: unknown[]) => ({ rows, total: rows.length, page: 1, size: 20 })
    let data: unknown = list([])
    if (path === '/api/auth/me') data = { userId: 1, username: 'tester', roles: ['ROLE_ADMIN'], permissionCodes: ['*'], menuCodes: ['*'] }
    if (path === '/api/purchase-orders/options') data = { suppliers: [], products: [], departments: [] }
    if (path === '/api/purchase-orders/purchase-source-options') data = []
    if (path === '/api/purchase-orders') data = list([order])
    if (path === '/api/purchase-orders/CG001') data = { order, tracking: [], items: [
      { ...product, itemId: 1, latestCatalogPrice: 14.345679, priceDiff: 1 },
      { ...product, itemId: 2, estimatedUnitPrice: 0.000004, amount: 0, latestCatalogPrice: 0.000003, priceDiff: 1 },
      { ...product, itemId: 3, estimatedUnitPrice: 0, amount: 0 }
    ] }
    if (path === '/api/master-data/hospital-products') data = { ...list([{ code: 'P1', name: '测试耗材', unit: '支', price: 0.000004, status: '启用' }]),
      title: '医院目录', columns: ['商品编码', '商品名称', '单价', '单位', '状态'] }
    await route.fulfill({ json: { code: 0, data } })
  })
})

test('订单明细单价保留六位且金额保留两位', async ({ page }) => {
  await page.goto('/features/purchase-management')
  await page.getByRole('button', { name: '采购订单', exact: true }).click()
  await page.getByRole('button', { name: '查看', exact: true }).first().click()
  const cells = page.locator('.order-detail-table tbody tr').first().locator('td')
  await expect(cells.nth(7)).toHaveText('¥ 12.345678')
  await expect(cells.nth(8)).toHaveText('¥ 12.35')
})

test('跟踪展示目录价减订单价，不能将变化标记当作价差或把缺价显示为零', async ({ page }) => {
  await page.goto('/features/purchase-management')
  await page.getByRole('button', { name: '采购订单', exact: true }).click()
  await page.getByRole('button', { name: '跟踪', exact: true }).first().click()
  await expect(page.locator('.tracking-items-table tbody td:last-child')).toHaveText(['2.000001', '-0.000001', '—'])
})

test('医院目录保留低于一分的最小单位单价', async ({ page }) => {
  await page.goto('/features/hospital-product-catalog')
  await expect(page.getByText(/0\.000004\s*元\/支/).first()).toBeVisible()
})

test('批次调价允许六位小数', async ({ page }) => {
  await page.goto('/features/batch-price-adjustment')
  const price = page.getByLabel('新批次单价')
  await price.fill('0.000004')
  expect(await price.evaluate((input: HTMLInputElement) => input.validity.stepMismatch)).toBe(false)
})

test('批量调价需预览，编辑后原预览失效，保存只创建草稿', async ({page}) => {
  let saved = 0
  await page.route('**/api/inventory/batch-price-adjustments/*', route => {
    const lines = route.request().postDataJSON()
    if (route.request().url().endsWith('/preview')) {
      return route.fulfill({json:{code:0,data:lines.map((line:any)=>({...line, oldUnitPrice:'10.000000', affectedQty:5}))}})
    }
    expect(lines[0]).toMatchObject({systemBatchNo:'B01',newUnitPrice:'12.000001',oldUnitPrice:'10.000000',affectedQty:5})
    saved++
    return route.fulfill({json:{code:0,data:[{adjustmentNo:'T1'}]}})
  })
  await page.goto('/features/batch-price-adjustment')
  await page.getByRole('button',{name:'批量导入'}).click()
  const box=page.getByRole('dialog',{name:'批量调价预览'})
  const save=box.getByRole('button',{name:'确认生成草稿'})
  await box.getByLabel('导入调价文件').setInputFiles({name:'price.csv',mimeType:'text/csv',buffer:Buffer.from('B01,12.000001,调整')})
  await expect(save).toBeDisabled()
  await box.getByRole('button',{name:'预览',exact:true}).click()
  await expect(box.getByRole('cell',{name:'2.000001',exact:true})).toBeVisible()
  await box.getByLabel('批量调价明细').fill('B01,99999999999999.999999,精度')
  await box.getByRole('button',{name:'预览',exact:true}).click()
  await expect(box.getByRole('cell',{name:'99999999999989.999999',exact:true})).toBeVisible()
  await box.getByLabel('批量调价明细').fill('B01,12.000001,核对')
  await expect(save).toBeDisabled()
  await box.getByRole('button',{name:'预览',exact:true}).click()
  await save.click()
  await expect(box).toBeHidden()
  expect(saved).toBe(1)
})

for (const status of ['in_stock','consumed']) {
  test('高值 UDI 修正入口按库存状态控制 ' + status, async ({page}) => {
    const row={traceCodeId:71,uniqueCode:'UID71',udiCode:'UDI71',productName:'高值测试',currentStatus:status,riskLevel:'normal',traceScope:'high_value'}
    const requests: unknown[]=[]
    await page.route('**/api/udi-traceability/**', route=>{
      const path=new URL(route.request().url()).pathname
      if(path.endsWith('/units/71/corrections')) requests.push(route.request().postDataJSON())
      const match = new URL(route.request().url()).searchParams.get('keyword') === 'OLD-71'
      const data=path.endsWith('/records') ? {rows:match?[row]:[],total:match?1:0,page:1,size:20}
        : path.endsWith('/UID71') ? {record:row,events:[],relations:[]} : {statuses:[],traceScopes:[],eventTypes:[]}
      return route.fulfill({json:{code:0,data}})
    })
    await page.goto('/features/udi-traceability')
    const keyword=page.getByPlaceholder(/完整旧码/)
    await keyword.fill(' OLD-71 ')
    await keyword.press('Enter')
    await page.getByRole('button',{name:'追溯',exact:true}).first().click()
    const change=page.getByRole('button',{name:'申请修正高值 UDI'})
    await expect(page.getByText('UDI71',{exact:true}).last()).toBeVisible()
    if(status==='consumed') {
      await expect(change).toHaveCount(0)
      return
    }
    await change.click()
    const modal=page.getByRole('dialog',{name:'申请修正高值 UDI'})
    await modal.getByPlaceholder('修正后的单件码').fill('UDI72')
    await modal.getByPlaceholder('修正原因').fill('扫码错误')
    await modal.getByRole('button',{name:/提\s*交/}).click()
    await expect.poll(()=>requests).toEqual([{replacement:'UDI72',reason:'扫码错误'}])
  })
}

test('调价只读账号可查看草稿但不能导入、创建或审批', async ({page}) => {
  await page.route('**/api/auth/me', route => route.fulfill({json:{code:0,data:{
    userId:2, username:'reader', roles:['ROLE_USER'], permissionCodes:['batch-price-adjustment'], menuCodes:['batch-price-adjustment']
  }}}))
  await page.route('**/api/inventory/batch-price-adjustments?*',route => route.fulfill({json:{code:0,data:{
    rows:[{adjustmentNo:'TEST-READ-01',status:'draft',oldUnitPrice:1,newUnitPrice:2}],total:1,page:1,size:20
  }}}))
  await page.goto('/features/batch-price-adjustment')
  await expect(page.getByText('TEST-READ-01').first()).toBeVisible()
  for(const name of ['批量导入','保存','审批']) await expect(page.getByRole('button',{name,exact:true})).toHaveCount(0)
})
