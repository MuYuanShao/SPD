import { expect, test } from '@playwright/test'

type Scenario = { requisitionNo: string; sourceName: string; mode: string; labels: string[]; width: number; height: number }
const api = process.env.SPD_DELIVERY_API_URL
const scenarios: Scenario[] = JSON.parse(process.env.SPD_DELIVERY_UI_CASES || '[]')
test.skip(!api || !process.env.SPD_DELIVERY_UI_PASSWORD, 'Only run through the isolated MySQL acceptance class')

test.beforeEach(async ({ page, request }) => {
  const login = await request.post(api + '/api/auth/login', {
    data: { username: 'admin', password: process.env.SPD_DELIVERY_UI_PASSWORD }
  })
  expect(login.ok()).toBeTruthy()
  const { data } = await login.json()
  expect(data?.token).toBeTruthy()
  const profile = await request.get(api + '/api/auth/me', { headers: { Authorization: 'Bearer ' + data.token } })
  expect(profile.ok()).toBeTruthy()
  const user = (await profile.json()).data
  expect(user.permissionCodes).toContain('*')
  await page.addInitScript(({ token, user }) => {
    localStorage.setItem('spd.token', token)
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, { token: data.token, user })
})

for (const scenario of scenarios) {
  test(scenario.mode + ' 拣配→签收 ' + scenario.width, async ({ page }) => {
    await page.setViewportSize({ width: scenario.width, height: scenario.height })
    await page.goto('/features/picking-delivery')
    const pending = page.locator('.picking-panel--requisition')
    const row = pending.getByRole('row').filter({ hasText: scenario.requisitionNo })
    const choice = row.getByRole('button', { name: /^(已)?选择$/ })
    await expect(choice).toBeVisible()
    if (await choice.getAttribute('aria-pressed') !== 'true') await choice.click()
    await expect(choice).toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByRole('search', { name: '待拣配申领查询' })).toContainText(scenario.sourceName)
    await expect(page.getByRole('dialog', { name: '拣配明细' })).toBeVisible()
    if (scenario.mode === 'loose') {
      await expect(page.getByRole('heading', { name: '可用定数包', exact: true })).toHaveCount(0)
      const stock = page.locator('.picking-panel--loose')
      await expect(stock.getByRole('spinbutton')).toHaveCount(1)
      await stock.getByRole('spinbutton').fill('4')
    } else {
      await expect(page.getByRole('heading', { name: '可用散货', exact: true })).toHaveCount(0)
      await expect(row).toContainText('版本 1')
      await page.getByRole('button', { name: scenario.labels[0], exact: true }).click()
      const detail = page.getByRole('dialog', { name: /^定数包明细/ })
      await expect(detail.getByRole('heading', { name: '来源批次明细', exact: true })).toBeVisible()
      await page.screenshot({ path: 'output/playwright/delivery-detail-' + scenario.width + '.png', animations: 'disabled' })
      await detail.getByRole('button', { name: '关闭', exact: true }).focus()
      await page.keyboard.press('Escape')
      await expect(detail).toHaveCount(0)
      for (const label of scenario.labels) {
        await page.getByRole('row').filter({ hasText: label }).getByRole('checkbox').check()
      }
    }
    await page.screenshot({ path: 'output/playwright/delivery-' + scenario.mode + '-' + scenario.width + '-picking.png', animations: 'disabled' })
    const endpoint = scenario.mode === 'loose' ? '/picking/confirm-loose' : '/picking/confirm'
    let submissions = 0
    let release!: () => void
    const submitted = new Promise<void>(resolve => { release = resolve })
    await page.route('**/api/operational-closure' + endpoint, async route => {
      submissions++
      await submitted
      // Keep the browser origin; the isolated Vite proxy owns the real API target.
      await route.continue()
    })
    const response = page.waitForResponse(r => r.url().includes(endpoint) && r.request().method() === 'POST')
    const submit = page.getByRole('button', { name: '确认拣配出库', exact: true })
    await submit.click()
    try {
      await expect(submit).toBeDisabled()
      await submit.dispatchEvent('click')
    } finally { release() }
    const result = await (await response).json()
    expect(result.code, result.message).toBe(0)
    expect(submissions).toBe(1)
    const deliveryNo = result.data.deliveryNo
    await page.goto('/features/picking-records')
    const deliveryRow = page.getByRole('row').filter({ hasText: deliveryNo })
    await deliveryRow.getByRole('button', { name: '确认签收', exact: true }).click()
    await page.getByRole('dialog', { name: '确认签收' }).getByRole('button', { name: '确认签收', exact: true }).click()
    await expect(deliveryRow).toContainText('已签收')
    await expect(deliveryRow.getByRole('button', { name: '确认签收', exact: true })).toHaveCount(0)
    await deliveryRow.scrollIntoViewIfNeeded()
    await page.screenshot({ path: 'output/playwright/delivery-' + scenario.mode + '-' + scenario.width + '-signed.png', animations: 'disabled' })
  })
}

test('无效目标库拒绝签收并展示原因、保留原单', async ({ page }) => {
  await page.goto('/features/picking-records')
  const row = page.getByRole('row').filter({ hasText: process.env.SPD_DELIVERY_BLOCKED_NO! })
  await row.getByRole('button', { name: '确认签收', exact: true }).click()
  await page.getByRole('dialog', { name: '确认签收' }).getByRole('button', { name: '确认签收', exact: true }).click()
  await expect(page.getByText(/科室与收货库须同属启用院区/)).toBeVisible()
  await page.getByRole('dialog', { name: '确认签收' }).getByRole('button', { name: '取消' }).click()
  await expect(row.getByRole('button', { name: '确认签收', exact: true })).toBeVisible()
  await page.screenshot({ path: 'output/playwright/delivery-error.png', animations: 'disabled' })
})

test('HIS 退费测试按钮回补原库房库存', async ({ page }) => {
  const product = process.env.SPD_REFUND_PRODUCT
  if (!product) throw new Error('缺少隔离库退费样本')
  await page.goto('/features/high-value-consumables')
  const filter = page.getByPlaceholder('医院目录编码')
  await filter.fill(product)
  const query = page.getByRole('button', { name: '查询', exact: true })
  await expect(query).toBeEnabled()
  await query.click()
  const button = page.getByRole('button', { name: '退费测试', exact: true })
  await expect(button).toHaveCount(1)
  await page.getByRole('button', { name: '低值退费测试', exact: true }).click()
  const low = page.getByRole('dialog', { name: '低值散货退费测试' })
  await expect(low.getByRole('button', { name: '核对原单' })).toBeDisabled()
  await expect(low.getByRole('button', { name: '确认退费并恢复库存' })).toHaveCount(0)
  await low.getByRole('button', { name: '关闭', exact: true }).last().click()
  await expect(low).toBeHidden()
  const batch = page.getByRole('button', { name: /^批量退费测试/ })
  const checkbox = page.getByRole('checkbox', { name: /^选择退费 / })
  await expect(batch).toBeDisabled()
  const chargeNo = await checkbox.inputValue()
  await checkbox.check()
  await batch.click()
  const batchDialog = page.getByRole('dialog', { name: '确认批量退费测试' })
  await expect(batchDialog).toContainText('共 1 笔')
  await expect(batchDialog).toContainText(chargeNo)
  await batchDialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(batchDialog).toBeHidden()
  await query.click()
  await expect(checkbox).not.toBeChecked()
  await expect(batch).toBeDisabled()
  await button.click()
  const result = page.waitForResponse(r => r.url().endsWith('/high-value/refund-test') && r.request().method() === 'POST')
  await page.getByRole('button', { name: '确认退费', exact: true }).click()
  expect((await (await result).json()).data.status).toBe('refunded')
  await expect(button).toHaveCount(0)
})
