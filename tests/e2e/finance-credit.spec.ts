import { test, expect, type Page } from '@playwright/test'

async function openSettlement(page: Page, dataScope = 1, write = true) {
  const menu = 'settlement-reconciliation'
  const user = { userId: 5, username: 'billing', status: 1, roles: ['ROLE_FINANCE'],
    permissionCodes: write ? [menu, menu + ':write'] : [menu], menuCodes: [menu], dataScope }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'finance-test')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  const writes: unknown[] = []
  const item = { settlementItemId: 31, settlementNo: 'JS-31', productName: '测试耗材',
    status: 'confirmed', settlementQuantity: 2, settlementAmount: 50 }
  const base = '/api/operational-closure/settlements/finance-credits'
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const req = route.request()
    const url = new URL(req.url())
    const send = (data: unknown) => route.fulfill({ json: { code: 0, message: '', data } })
    if (url.pathname === '/api/auth/me') return send(user)
    if (url.pathname.endsWith('/lists/settlement')) return send({ page: 1, size: 20, total: 2,
      rows: [item, { ...item, settlementNo: 'JS-32', settlementItemId: 32, status: 'pending_confirm' }] })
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

for (const [scope, write] of [[2, true], [1, false]] as const) {
  test('隐藏冲销入口 ' + (write ? '科室范围' : '只读用户'), async ({ page }) => {
    await openSettlement(page, scope, write)
    await expect(page.getByRole('button', { name: /申请冲销|财务冲销/ })).toHaveCount(0)
  })
}
