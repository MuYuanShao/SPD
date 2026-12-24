import { test, expect } from '@playwright/test'

test('岗位冲突清单和紧急授权限制业务角色并禁止自审', async ({ page }) => {
  const user = { userId: 1, username: 'manager', status: 1, roles: ['ROLE_ADMIN'],
    permissionCodes: ['*'], menuCodes: ['*'], dataScope: 1 }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'grant-test')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const req = route.request()
    const path = new URL(req.url()).pathname
    const reply = (data: unknown) => route.fulfill({ json: { code: 0, data, message: '' } })
    if (path === '/api/auth/me') return reply(user)
    if (path.endsWith('/options')) return reply([])
    if (path !== '/api/users/emergency-grants') return reply({ rows: [], total: 0 })
    const posted = req.method() === 'POST'
    if (posted) expect(req.postDataJSON()).toEqual({ userId: 2, roleId: 3, minutes: 15, reason: '科室 临时支援' })
    return reply({
      users: [{ userId: 2, username: 'operator' }],
      roles: [{ roleId: 3, roleName: '仓管', duty: 'business' }, { roleId: 5, roleName: '审计员', duty: 'audit' }],
      conflicts: [{ userId: 4, username: 'old', roleNames: '审计员,仓管' }],
      grants: posted ? [{ grantId: 8, username: 'operator', userId: 2, roleName: '仓管', requesterId: 1,
        status: 'pending', minutes: 15, reason: '科室 临时支援' }] : []
    })
  })
  await page.goto('/features/user-management')
  await page.getByRole('button', { name: '岗位冲突与紧急授权' }).click()
  const modal = page.getByRole('dialog', { name: '岗位冲突与紧急授权' })
  await expect(modal.getByText('审计员,仓管')).toBeVisible()
  await expect(modal.locator('option').filter({ hasText: '审计员' })).toHaveCount(0)
  await modal.getByLabel('受益人').selectOption('2')
  await modal.getByLabel('业务角色').selectOption('3')
  await modal.getByLabel('时长（分钟）').fill('15')
  await modal.getByLabel('申请原因').fill('科室 临时支援')
  await modal.getByRole('button', { name: '提交申请' }).click()
  await expect(modal.getByText('待审批')).toBeVisible()
  await expect(modal.getByRole('button', { name: /批准|驳回/ })).toHaveCount(0)
})
