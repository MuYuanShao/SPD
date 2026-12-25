import { expect, test } from '@playwright/test'

const no = process.env.SPD_TEST_SHEET
const password = process.env.SPD_E2E_PASSWORD!
const base = '/api/inventory/stocktaking'
test.skip(!no, '仅由 scripts/test-stocktaking-isolated.ps1 启动')

test('历史值保留及科室隔离', async ({ request }) => {
  for (const username of ['counterA', 'counterB']) {
    const auth = await request.post('/api/auth/login', { data: { username, password } })
    const headers = { Authorization: 'Bearer ' + (await auth.json()).data.token }
    const list = await request.get(base, { headers })
    expect(list.ok()).toBeTruthy()
    const own = username === 'counterA'
    expect((await list.json()).data.rows.some((row: { stocktakingNo: string }) => row.stocktakingNo === no)).toBe(own)
    const detail = await request.get(base + '/' + no + '/items', { headers })
    if (own) {
      expect(detail.ok()).toBeTruthy()
      for (const id of ['OLD-DRAFT', 'OLD-DONE']) {
        const result = await request.get(base + '/' + id + '/items', { headers })
        const item = (await result.json()).data.rows[0]
        if (id === 'OLD-DRAFT') {
          expect(item.priorActualQty).toBe(9)
          expect(item.actualQty ?? null).toBeNull()
        } else expect(item.actualQty).toBe(9)
      }
    } else {
      expect(detail.status()).toBe(403)
      for (const path of ['scan', 'scans/1/revoke']) {
        const response = await request.post(base + '/' + no + '/' + path, {
          headers, data: { code: 'HIGH1', round: 1, reason: 'test' }
        })
        expect(response.status()).toBe(403)
      }
      expect((await request.put(base + '/' + no + '/approve?round=1', { headers })).status()).toBe(403)
    }
  }
})

test('科室盘点员盲盘预览、列表和明细保密，禁止通过漏扫清单获取账面实例', async ({ request }) => {
  const auth = await request.post('/api/auth/login', { data: { username: 'counterA', password } })
  const headers = { Authorization: 'Bearer ' + (await auth.json()).data.token }
  const data = { warehouseId: Number(process.env.SPD_TEST_WAREHOUSE), deptId: Number(process.env.SPD_TEST_DEPT),
    scopes: ['highValue'], includeZeroStock: false, blind: true, requestKey: 'counter-blind' }
  const check = (row: Record<string, unknown>) => {
    expect(row.blind).toBe(true)
    for (const key of ['systemQty', 'initialQty', 'diffQty', 'priorActualQty']) expect(row).not.toHaveProperty(key)
  }
  const preview = await request.post(base + '/sheets/preview', { headers, data })
  const previewRows = (await preview.json()).data.rows
  expect(previewRows.length).toBeGreaterThan(0)
  previewRows.forEach(check)
  const sheet = await request.post(base + '/sheets', { headers, data })
  const id = (await sheet.json()).data.stocktakingNo
  const list = await request.get(base, { headers })
  check((await list.json()).data.rows.find((row: { stocktakingNo: string }) => row.stocktakingNo === id))
  const detail = await request.get(base + '/' + id + '/items', { headers })
  const rows = (await detail.json()).data.rows
  expect(rows.length).toBeGreaterThan(0)
  rows.forEach(check)
  const missing = await request.get(base + '/' + id + '/missing', { headers })
  expect(await missing.text()).toContain('盲盘不提供未扫描实例清单')
})

test('禁止自审时同科室其他复核人可通过', async ({ request }) => {
  async function login(username: string) {
    const response = await request.post('/api/auth/login', { data: { username, password } })
    return { Authorization: 'Bearer ' + (await response.json()).data.token }
  }
  const headers = await login('counterA')
  const sheet = await request.post(base + '/sheets', { headers, data: {
    requestKey: 'self-review', warehouseId: Number(process.env.SPD_TEST_WAREHOUSE), deptId: Number(process.env.SPD_TEST_DEPT),
    scopes: ['highValue'], includeZeroStock: false,
  } })
  const url = base + '/' + (await sheet.json()).data.stocktakingNo
  const scanned = await request.post(url + '/scan', { headers, data: { code: 'HIGH1', round: 1 } })
  const { itemId, actualQty, scanId } = (await scanned.json()).data
  const peerHeaders = await login('reviewerA')
  const revoke = await request.post(url + '/scans/' + scanId + '/revoke', {
    headers: peerHeaders, data: { round: 1, reason: '非本人撤销' },
  })
  expect(await revoke.text()).toContain('仅可撤销本人')
  const remaining = await request.get(url + '/missing', { headers })
  expect((await remaining.json()).data.rows).toEqual([])
  const submit = await request.put(url + '/submit', { headers, data: { round: 1, items: [{ itemId, actualQty }] } })
  expect((await submit.json()).data.status).toBe('pending')
  const own = await request.put(url + '/approve?round=1', { headers })
  expect(await own.text()).toContain('无权审批')
  const peer = await request.put(url + '/approve?round=1', { headers: peerHeaders })
  expect((await peer.json()).data.status).toBe('approved')
})

test('现场扫码、撤销、重扫、审核盘亏', async ({ page }) => {
  await page.goto('/features/stocktaking-management')
  await page.getByRole('textbox', { name: '用户名' }).fill('admin')
  await page.getByRole('textbox', { name: '密码' }).fill(password)
  await page.getByRole('button', { name: /^登\s*录$/ }).click()
  const row = page.locator('tr').filter({ hasText: no })
  await row.getByText('编辑').first().click()
  const dialog = page.getByRole('dialog').filter({ hasText: '盘点明细' })
  const input = dialog.getByLabel('扫码盘点')
  const scan = async (value: string) => {
    await input.fill(value)
    await input.press('Enter')
  }
  await dialog.getByText('未扫描实例').click()
  await expect(dialog).toContainText('HIGH1')
  await scan('HIGH1')
  await scan('PACK1')
  await expect(dialog).toContainText('扫码记录（2）')
  await scan('UDI1')
  await expect(dialog.locator('.scan-errors')).toContainText('重复')
  await dialog.locator('summary').click()
  page.once('dialog', d => d.accept('误扫重核'))
  await dialog.locator('.scan-log div').filter({ hasText: 'HIGH1' }).getByText('撤销扫码').click()
  await expect(dialog).toContainText('已撤销')
  await page.context().setOffline(true)
  await scan('HIGH1')
  await expect(dialog.locator('.scan-errors')).toContainText('HIGH1')
  await page.context().setOffline(false)
  await dialog.getByText('联网核对记录').click()
  await expect(dialog).toContainText('已按服务器记录核对')
  await scan('HIGH1')
  await expect(dialog).toContainText('扫码记录（3）')
  await dialog.locator('.stocktaking-qty-input').fill('8')
  await dialog.getByLabel('盘亏责任', { exact: true }).selectOption('hospital')
  await dialog.getByLabel('处理原因', { exact: true }).fill('现场复核确认散货盘亏')
  await dialog.getByText('提交复核', { exact: true }).click()
  await expect(dialog).toBeHidden()
  // Admin submitted the count. Only the configured reviewer may approve it.
  await page.evaluate(() => { localStorage.clear(); sessionStorage.clear() })
  await page.goto('/features/stocktaking-management')
  await page.getByRole('textbox', { name: '用户名' }).fill('reviewerA')
  await page.getByRole('textbox', { name: '密码' }).fill(password)
  await page.getByRole('button', { name: /^登\s*录$/ }).click()
  await row.getByText('复核', { exact: true }).first().click()
  page.once('dialog', d => d.accept())
  await dialog.getByText('复核通过', { exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(row.getByText('明细', { exact: true }).first()).toBeVisible()
})
