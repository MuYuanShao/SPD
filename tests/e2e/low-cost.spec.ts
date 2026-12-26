import { test, expect, type Page } from '@playwright/test'

async function openCost(page: Page, scope = 1, write = true) {
  const menu = 'system-config'
  const user = { userId: 9, username: 'config', status: 1, roles: [], capabilities: ['charge-cost'],
    permissionCodes: write ? [menu, menu + ':write'] : [menu], menuCodes: [menu], dataScope: scope }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'cost-test')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  const writes: unknown[] = []
  const base = '/api/system-config/charge-cost'
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const req = route.request()
    const path = new URL(req.url()).pathname
    const send = (data: unknown) => route.fulfill({ json: { code: 0, message: '', data } })
    if (path === '/api/auth/me') return send(user)
    if (path === base) return send([{ scenario: 'low_value', basis: 'ordering' }])
    if (path === base + '/pending') return send(writes.length ? [] :
      [{ id: 22, chargeNo: 'LV-22', productName: '纱布', actualDept: '骨科', basis: 'ordering' }])
    if (path === base + '/complete') {
      writes.push([req.method(), req.postDataJSON()])
      return send(true)
    }
    return send({ rows: [], total: 0, departments: [], warehouses: [], products: [], balances: [] })
  })
  await page.goto('/features/' + menu)
  await page.getByRole('button', { name: '计费成本归属' }).click()
  await expect(page.getByRole('dialog').getByText('低值计费', { exact: true })).toBeVisible()
  await expect(page.getByRole('dialog').getByText('开单科室', { exact: true })).toBeVisible()
  return writes
}

test('低值缺科室需要有效编码及二次确认，补录后刷新', async ({ page }) => {
  const writes = await openCost(page)
  await page.getByRole('button', { name: /查询低值待补/ }).click()
  const row = page.getByRole('row').filter({ hasText: 'LV-22' })
  const button = row.getByRole('button')
  await row.getByRole('textbox').fill('   ')
  await expect(button).toBeDisabled()
  await row.getByRole('textbox').fill(' D01 ')
  await button.click()
  expect(writes).toEqual([])
  await page.locator('.el-popconfirm .el-button--primary').click()
  await expect(row).toHaveCount(0)
  expect(writes).toEqual([['POST', { id: 22, deptCode: 'D01' }]])
})

for (const scope of [1, 2]) {
  test('低值待补入口限制 ' + (scope === 1 ? '全院只读' : '科室可写'), async ({ page }) => {
    await openCost(page, scope, scope !== 1)
    await expect(page.getByRole('dialog').getByRole('button', { name: /保\s*存/ })).toHaveCount(0)
    await expect(page.getByRole('button', { name: /查询低值待补/ })).toHaveCount(0)
  })
}
