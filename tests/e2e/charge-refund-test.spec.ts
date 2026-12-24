import { test, expect } from '@playwright/test'

for (const writable of [true, false]) {
  test('HIS 退费测试权限与确认 · ' + (writable ? '可写' : '只读'), async ({ page }) => {
    const user = { userId: 7, username: 'tester', roles: [], status: 1, dataScope: 1,
      permissionCodes: writable ? ['high-value-consumables:write'] : [], menuCodes: ['high-value-consumables'] }
    await page.addInitScript(user => {
      localStorage.setItem('spd.token', 'refund-fixture')
      localStorage.setItem('spd.user', JSON.stringify(user))
    }, user)
    const requests: unknown[] = []
    await page.route(url => url.pathname.startsWith('/api/'), route => {
      const req = route.request()
      const path = new URL(req.url()).pathname
      const send = (data: unknown) => route.fulfill({ json: { code: 0, message: '', data } })
      if (path === '/api/auth/me') return send(user)
      if (path === '/api/operational-closure/high-value/refund-test') {
        expect(req.method()).toBe('POST')
        requests.push(req.postDataJSON())
        return send({ status: 'refunded', idempotent: false })
      }
      if (path === '/api/operational-closure/lists/high-value') {
        const row = { bizNo: 'C001', productCode: 'ITEM', externalChargeNo: 'EXT1', sourceSystem: 'HIS',
          status: requests.length ? 'refunded' : 'charged', refundTestEnabled: true }
        return send({ rows: [row, { ...row, bizNo: 'C002', sourceSystem: 'SPD' },
          { ...row, bizNo: 'C003', status: 'refunded' }, { ...row, bizNo: 'C004', refundTestEnabled: false }],
          total: 4, page: 1, size: 20 })
      }
      return send({ rows: [], total: 0 })
    })
    await page.goto('/features/high-value-consumables')
    await expect(page.locator('.charge-table-panel tbody').first()).toContainText('C004')
    const button = page.getByRole('button', { name: '退费测试', exact: true })
    await expect(button).toHaveCount(writable ? 1 : 0)
    if (!writable) return
    await button.click()
    const dialog = page.getByRole('dialog', { name: '确认退费测试' })
    await expect(dialog).toContainText('真实恢复库存并调整相关结算数据')
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    expect(requests).toEqual([])
    await button.click()
    await dialog.getByRole('button', { name: '确认退费', exact: true }).click()
    await expect.poll(() => requests).toEqual([{ chargeNo: 'C001' }])
    await expect(page.locator('.charge-table-panel tbody').first()).toContainText('C004')
    await expect(button).toHaveCount(0)
  })
}
