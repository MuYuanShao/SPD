import { expect, test, type Page } from '@playwright/test'

async function openUsers(page: Page, permissionCodes = ['user:update', 'user:assign-role'], menu = 'user-management') {
  const user = {
    userId: 1, username: 'operator', status: 1, roles: [],
    permissionCodes, menuCodes: [menu], dataScope: 1
  }
  await page.addInitScript(profile => {
    localStorage.setItem('spd.token', 'mock-user-test')
    localStorage.setItem('spd.user', JSON.stringify(profile))
  }, user)
  const writes: { path: string; body: unknown }[] = []
  await page.route('**/api/**', route => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    const ok = (data: unknown) => route.fulfill({ json: { code: 0, data } })
    if (req.method() !== 'GET') {
      writes.push({ path, body: req.postDataJSON() })
      return ok({ updated: 1, assigned: true })
    }
    if (path === '/api/auth/me') return ok(user)
    if (path.startsWith('/api/users')) {
      const allowed = menu === 'role-permission'
        ? ['/api/users/roles', '/api/users/permissions']
        : ['/api/users', '/api/users/departments/options']
      if (permissionCodes.includes('user:assign-role')) allowed.push('/api/users/assignment-options')
      expect(allowed).toContain(path)
    }
    if (path === '/api/users/assignment-options') return ok([{ roleId: 5, roleCode: 'R5', roleName: '库管员' }])
    if (path === '/api/users/roles') {
      return ok({ rows: [{ roleId: 5, roleCode: 'R5', roleName: '库管员' }], total: 1, page: 1, size: 20 })
    }
    if (path === '/api/users') {
      const current = Number(url.searchParams.get('page'))
      const size = Number(url.searchParams.get('size'))
      const users = Array.from({ length: 21 }, (_, i) => ({
        userId: i + 11, username: 'staff' + (i + 11), realName: '职员' + (i + 11), status: 1, roleIds: '5',
        createTime: new Date(Date.UTC(2026, 11, 21 - i)).toISOString()
      }))
      return ok({ rows: users.slice((current - 1) * size, current * size), page: current, size, total: users.length })
    }
    return ok([])
  })
  await page.goto('/features/' + menu)
  await expect(page.getByText(menu === 'user-management' ? 'staff11' : '库管员', { exact: true })).toBeVisible()
  return writes
}

test('切换行内与工具栏编辑只提交当前用户', async ({ page }) => {
  const writes = await openUsers(page)
  const dialog = page.getByRole('dialog')
  const row = (id: number) => page.getByRole('row').filter({ hasText: 'staff' + id })
  const toolbarEdit = page.getByRole('button', { name: '编辑', exact: true }).first()
  await row(12).getByRole('checkbox').check()
  await toolbarEdit.click()
  await expect(dialog).toHaveAccessibleName('编辑用户')
  await dialog.getByRole('button', { name: '取消' }).click()
  await row(11).getByRole('button', { name: '编辑' }).click()
  await dialog.getByRole('button', { name: '取消' }).click()
  await row(11).getByRole('checkbox').uncheck()
  await row(12).getByRole('checkbox').check()
  await toolbarEdit.click()
  await dialog.getByRole('button', { name: '保存' }).click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([{ path: '/api/users/12', body: expect.objectContaining({ username: 'staff12', roleIds: [5] }) }])
})

test('多选及翻页不会将角色写给先前用户', async ({ page }) => {
  const writes = await openUsers(page)
  const assign = page.getByRole('button', { name: '分配角色', exact: true })
  for (const id of [11, 12]) {
    await page.getByRole('row').filter({ hasText: 'staff' + id }).getByRole('checkbox').check()
  }
  await assign.click()
  await expect(page.getByText('请选择一个用户分配角色')).toBeVisible()
  await page.locator('.el-pagination .btn-next').click()
  const row = page.getByRole('row').filter({ hasText: 'staff31' })
  await expect(row).toBeVisible()
  await assign.click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await row.getByRole('checkbox').check()
  await assign.click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('checkbox', { name: /库管员/ })).toBeChecked()
  await dialog.getByRole('button', { name: '保存' }).click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([{ path: '/api/users/roles', body: { userId: 31, roleIds: [5] } }])
})

test('只读用户不可从工具栏或行内编辑', async ({ page }) => {
  const writes = await openUsers(page, [])
  await expect(page.getByRole('button', { name: '编辑', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '分配角色', exact: true })).toHaveCount(0)
  expect(writes).toHaveLength(0)
})

test('只有编辑权限时不显示角色也不提交角色字段', async ({ page }) => {
  const writes = await openUsers(page, ['user:update'])
  await expect(page.getByRole('button', { name: '分配角色' })).toHaveCount(0)
  await page.getByRole('row').filter({ hasText: 'staff11' }).getByRole('button', { name: '编辑' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText(/角色分配|数据权限范围/)).toHaveCount(0)
  await dialog.getByLabel('真实姓名').fill('编辑测试')
  await dialog.getByRole('button', { name: '保存' }).click()
  await expect(dialog).toBeHidden()
  expect(writes).toEqual([{ path: '/api/users/11', body: expect.objectContaining({ realName: '编辑测试' }) }])
  expect(writes[0].body).not.toHaveProperty('roleIds')
})

test('只有新增权限时新增用户不提交角色字段', async ({ page }) => {
  const writes = await openUsers(page, ['user:create'])
  await page.getByRole('button', { name: '新增用户' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByText(/角色分配|数据权限范围/)).toHaveCount(0)
  await dialog.getByLabel('用户名').fill('newstaff')
  await dialog.getByLabel('真实姓名').fill('新增测试')
  await dialog.getByLabel('初始密码').fill('mock-value')
  await dialog.getByRole('button', { name: '保存' }).click()
  await expect(dialog).toBeHidden()
  expect(writes.map(item => item.path)).toEqual(['/api/users'])
  expect(writes[0].body).not.toHaveProperty('roleIds')
})

test('角色管理无需用户列表权限', async ({ page }) => {
  const writes = await openUsers(page, [], 'role-permission')
  expect(writes).toHaveLength(0)
})
