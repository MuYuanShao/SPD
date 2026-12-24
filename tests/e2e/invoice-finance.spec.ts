import { expect, test } from '@playwright/test'

test('付款登记校验余额，支付后不可申请反关账', async ({ page }) => {
  const user = { userId: 5, username: 'billing', status: 1, roles: ['ROLE_FINANCE'],
    permissionCodes: ['invoice-management', 'invoice-management:write'], menuCodes: ['invoice-management'], dataScope: 1 }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'finance-test')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  const calls: string[] = []
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const req = route.request()
    const url = new URL(req.url())
    const send = (data: unknown) => route.fulfill({ json: { code: 0, message: '', data } })
    if (url.pathname === '/api/auth/me') return send(user)
    if (url.pathname === '/api/invoices/options') return send([])
    if (!url.pathname.startsWith('/api/invoices/finance')) return send({ rows: [], total: 0 })
    if (req.method() === 'POST') {
      calls.push(url.pathname.split('/').pop()!)
      if (calls.at(-1) === 'pay') expect(req.postDataJSON()).toMatchObject({ invoiceNo: 'INV1', amount: 25, reference: 'P01' })
    }
    return send({
      period: url.searchParams.get('period') || req.postDataJSON().period, strategy: 'invoice',
      status: calls.includes('close') ? 'closed' : 'open', entries: [], canReview: false,
      invoices: [{ invoiceNo: 'INV1', supplierName: '测试供应商', amount: 50, paid: calls.includes('pay') ? 25 : 0 }],
      payments: calls.includes('pay') ? [{ invoiceNo: 'INV1', reference: 'P01', amount: 25, createTime: '2026-09-01' }] : []
    })
  })
  await page.goto('/features/invoice-management')
  const click = (name: string) => page.getByRole('button', { name, exact: true }).click()
  await click('记账与付款')
  await click('选择发票')
  await page.getByLabel('付款金额').fill('51')
  await page.getByLabel('付款凭证号').fill('P01')
  await click('登记付款')
  await expect(page.getByText(/付款金额须大于零/)).toBeVisible()
  await page.getByLabel('付款金额').fill('25')
  await click('登记付款')
  await click('确认执行')
  await expect(page.getByRole('cell', { name: 'P01' })).toBeVisible()
  await click('业务关账')
  await click('确认执行')
  await expect(page.getByRole('button', { name: '申请反关账' })).toBeDisabled()
  await expect(page.getByRole('button', { name: '财务关账' })).toHaveCount(0)
  expect(calls).toEqual(['pay', 'close'])
})
