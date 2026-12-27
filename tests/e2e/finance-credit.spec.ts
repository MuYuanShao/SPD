import { test, expect, type Page } from '@playwright/test'

async function openSettlement(page: Page, dataScope = 1, write = true, creditInvoiceLinked = 0) {
  const menu = 'settlement-reconciliation'
  const user = { userId: 5, username: 'billing', status: 1, roles: ['ROLE_FINANCE'],
    permissionCodes: write ? [menu, menu + ':write'] : [menu], menuCodes: [menu], dataScope }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'finance-test')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  const writes: unknown[] = []
  const item = { settlementItemId: 31, settlementNo: 'JS-31', productName: '测试耗材',
    status: 'confirmed', settlementQuantity: 2, settlementAmount: 50, creditInvoiceLinked }
  const base = '/api/operational-closure/settlements/finance-credits'
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const req = route.request()
    const url = new URL(req.url())
    const send = (data: unknown) => route.fulfill({ json: { code: 0, message: '', data } })
    if (url.pathname === '/api/auth/me') return send(user)
    if (url.pathname.endsWith('/lists/settlement')) return send({ page: 1, size: 20, total: 2,
      rows: [item, { ...item, settlementNo: 'JS-32', settlementItemId: 32, status: 'pending_confirm',
        billingConflicts: 'quantity', conflictVersion: 3 }] })
    if (url.pathname.endsWith('/review-conflict')) {
      writes.push([req.method(), url.pathname, req.postDataJSON()])
      return send(true)
    }
    if (url.pathname === base && req.method() === 'GET') {
      const own = { ...item, id: 7, applicantId: 5, status: 'pending', quantity: 1, amount: 25, reason: '重复结算' }
      return send({ rows: [own, { ...own, id: 8, applicantId: 6, reason: '数量有误',
        status: writes.length > 1 ? 'approved' : 'pending' }], page: 1, size: 20, total: 2 })
    }
    if (url.pathname.startsWith(base)) {
      writes.push([req.method(), url.pathname.slice(base.length), req.postDataJSON()])
      return send(true)
    }
    return send({ rows: [], total: 0, departments: [], warehouses: [], products: [], balances: [] })
  })
  await page.goto('/features/' + menu)
  await expect(page.getByText('JS-31', { exact: true })).toBeVisible()
  return writes
}

test('结算对账仅允许已确认正行申请冲销，拦截超量和自审，异人可通过', async ({ page }) => {
  const writes = await openSettlement(page)
  const button = (name: string) => page.getByRole('button', { name, exact: true })
  await button('申请冲销').click()
  await page.getByLabel('冲销数量').fill('3')
  await button('提交申请').click()
  await expect(page.getByText(/冲销数量须为正整数/)).toBeVisible()
  await page.getByLabel('冲销数量').fill('1')
  await page.getByLabel('冲销原因').fill('重复结算')
  await button('提交申请').click()
  await expect(button('审批')).toHaveCount(1)
  await button('审批').click()
  await button('通过并生成负单').click()
  await expect(page.getByText('请填写审批意见')).toBeVisible()
  await page.getByLabel('审批意见').fill('核对无误')
  await button('通过并生成负单').click()
  await expect(page.getByText('已通过', { exact: true })).toBeVisible()
  expect(writes).toEqual([
    ['POST', '', { settlementItemId: 31, quantity: '1', reason: '重复结算' }],
    ['PUT', '/8/review', { approve: true, reason: '核对无误' }],
  ])
})

test('计费差异取消不写入，保留原流水仅复核指定行和版本', async ({page}) => {
  const writes = await openSettlement(page)
  const review = page.getByRole('button', {name:'复核差异'})
  await expect(review).toHaveCount(1)
  page.once('dialog', dialog => dialog.dismiss())
  await review.click()
  expect(writes).toEqual([])
  page.once('dialog', dialog => dialog.accept(' 核对原流水 '))
  await review.click()
  await expect.poll(() => writes).toEqual([
    ['PUT', '/api/operational-closure/settlements/items/32/review-conflict', {version:3,reason:'核对原流水'}],
  ])
})

test('已关联发票的结算单禁用独立冲销', async ({page}) => {
  await openSettlement(page, 1, true, 1)
  await expect(page.getByRole('button', {name: '申请冲销'})).toBeDisabled()
})

test('提交前已关联发票时保留申请内容，关闭不再提交', async ({page}) => {
  const writes = await openSettlement(page)
  await page.route('**/api/operational-closure/settlements/finance-credits', route =>
    route.fulfill({json:{code:400,message:'已关联发票或付款，不能独立冲销'}}))
  const button = (name: string) => page.getByRole('button', { name, exact: true })
  await button('申请冲销').click()
  await page.getByLabel('冲销数量').fill('1')
  await page.getByLabel('冲销原因').fill('数量有误')
  await button('提交申请').click()
  await expect(page.locator('p[role=alert]')).toContainText('不能独立冲销')
  await expect(page.getByLabel('冲销原因')).toHaveValue('数量有误')
  await button('关闭').last().click()
  await expect(button('提交申请')).toHaveCount(0)
  expect(writes).toEqual([])
})

test('审批返回列表不写入，驳回发送原申请和意见', async ({page}) => {
  const writes = await openSettlement(page)
  const button = (name: string) => page.getByRole('button', { name, exact: true })
  await button('财务冲销').click()
  await button('审批').click()
  await button('返回记录').click()
  await button('审批').click()
  await page.getByLabel('审批意见').fill('凭证不足')
  await button('驳回').click()
  await expect.poll(() => writes).toEqual([['PUT','/8/review',{approve:false,reason:'凭证不足'}]])
})

for (const [scope, write] of [[2, true], [1, false]] as const) {
  test('隐藏冲销入口 ' + (write ? '科室范围' : '只读用户'), async ({ page }) => {
    await openSettlement(page, scope, write)
    await expect(page.getByRole('button', { name: /申请冲销|财务冲销/ })).toHaveCount(0)
  })
}
