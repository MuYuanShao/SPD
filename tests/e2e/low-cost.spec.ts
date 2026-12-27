import { test, expect, type Page } from '@playwright/test'

async function openCost(page: Page, scope = 1, write = true, count = 1) {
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
    if (path === base + '/pending') {
      const params = new URL(req.url()).searchParams
      const current = Number(params.get('page'))
      const size = Number(params.get('size'))
      const total = count - writes.length
      const rows = Array.from({ length: total }, (_, index) => ({
        id: index + 22, chargeNo: 'LV-' + (index + 22), productName: '纱布', actualDept: '骨科', basis: 'ordering'
      })).slice((current - 1) * size, current * size)
      return send({rows, page: current, size, total})
    }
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
  await expect(page.getByText('暂无低值待补归属')).toBeVisible()
  expect(writes).toEqual([['POST', { id: 22, deptCode: 'D01' }]])
})

test('低值待补可翻到第101条，补录末页唯一记录后返回上一页', async ({page}) => {
  const writes = await openCost(page, 1, true, 101)
  await page.getByRole('button', { name: /查询低值待补/ }).click()
  const dialog = page.getByRole('dialog')
  await dialog.locator('.el-pager').getByText('6', {exact:true}).click()
  const row = dialog.getByRole('row').filter({hasText:'LV-122'})
  await row.getByRole('textbox').fill('D02')
  await row.getByRole('button').click()
  await page.locator('.el-popconfirm .el-button--primary').click()
  await expect(dialog.locator('.el-pager .is-active')).toHaveText('5')
  await expect(dialog.getByText('LV-121', {exact:true})).toBeVisible()
  expect(writes).toEqual([['POST', {id:122,deptCode:'D02'}]])
})

for (const scope of [1, 2]) {
  test('低值待补入口限制 ' + (scope === 1 ? '全院只读' : '科室可写'), async ({ page }) => {
    await openCost(page, scope, scope !== 1)
    await expect(page.getByRole('dialog').getByRole('button', { name: /保\s*存/ })).toHaveCount(0)
    await expect(page.getByRole('button', { name: /查询低值待补/ })).toHaveCount(0)
  })
}
