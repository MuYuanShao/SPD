import { expect, test, type Page } from '@playwright/test'

const pdf = { name: 'certificate.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.7 license test') }
const png = { name: 'scan.png', mimeType: 'image/png', buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRlsAAAAASUVORK5CYII=', 'base64') }
const ok = (data: unknown) => JSON.stringify({ code: 0, message: 'success', data })

// Stub the authenticated session and feature API while exercising the running Vue page.
async function setup(page: Page, failPdfOnce = false) {
  const state = { creates: 0, updates: 0, uploads: [] as string[], revision: 0, row: null as Record<string, unknown> | null, files: [] as Record<string, unknown>[] }
  await page.route(url => url.pathname === '/api/licenses' || url.pathname.startsWith('/api/licenses/'), async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname
    const reply = (data: unknown) => route.fulfill({ contentType: 'application/json', body: ok(data) })
    if (path === '/api/licenses/owner-options') return reply({ rows: [{ id: 501, code: 'TEST-OWNER', name: '测试主体' }], total: 1, page: 1, size: 10 })
    if (path === '/api/licenses' && request.method() === 'GET') return reply({ rows: state.row ? [{ ...state.row, attachmentCount: state.files.length }] : [], total: state.row ? 1 : 0, page: 1, size: 20 })
    if (path === '/api/licenses' && request.method() === 'POST') {
      state.creates++
      state.revision = 1
      state.row = { ...request.postDataJSON(), id: 7001 }
      return reply({ id: 7001 })
    }
    if (path === '/api/licenses/7001' && request.method() === 'PUT') {
      expect(request.postDataJSON().revisionNo).toBe(state.revision)
      state.updates++
      state.revision++
      state.row = { ...state.row, ...request.postDataJSON() }
      return reply({ id: 7001 })
    }
    if (path === '/api/licenses/7001/attachments' && request.method() === 'POST') {
      expect(request.headers()['content-type']).toContain('multipart/form-data; boundary=')
      const body = request.postDataBuffer()!.toString()
      const name = body.includes('scan.png') ? 'scan.png' : 'certificate.pdf'
      expect(body).toContain('name="category"')
      expect(body).toContain('license')
      state.uploads.push(name)
      if (name === 'certificate.pdf' && failPdfOnce) {
        failPdfOnce = false
        return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ code: 400, message: '测试上传失败', data: null }) })
      }
      state.revision++
      const id = 9000 + state.files.length
      state.files.push({ id, fileName: name, fileType: name.endsWith('.png') ? 'image/png' : 'application/pdf', size: 100, createTime: '2026-09-30 10:00' })
      return reply({ attachmentId: id })
    }
    if (path === '/api/licenses/7001/history') return reply({ history: [] })
    if (path === '/api/licenses/7001/attachments') return reply(state.files)
    if (/^\/api\/licenses\/attachments\/\d+\/file$/.test(path)) {
      const file = state.files.find(f => String(f.id) === path.split('/')[4])!
      return route.fulfill({ contentType: String(file.fileType), body: file.fileName === 'scan.png' ? png.buffer : pdf.buffer })
    }
    throw new Error(`Unexpected license request: ${request.method()} ${path}`)
  })
  const admin = {
    userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'],
    permissionCodes: ['*'], menuCodes: ['*'], dataScope: 1
  }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'e2e-token')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, admin)
  await page.route('**/api/auth/me', route => route.fulfill({ contentType: 'application/json', body: ok(admin) }))
  await page.route('**/api/system-notices/login-delivery?*', route => route.fulfill({ contentType: 'application/json', body: ok(null) }))
  await page.goto('/features/license-management')
  await expect(page.getByRole('heading', { name: '证照管理', exact: true })).toBeVisible()
  return state
}

async function fillForm(page: Page, label: string) {
  await page.getByRole('button', { name: label, exact: true }).click()
  await page.getByRole('button', { name: `新增${label}`, exact: true }).click()
  const dialog = page.getByRole('dialog', { name: `新增${label}` })
  await dialog.getByLabel('证照名称', { exact: false }).fill('新增附件测试证照')
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(dialog.getByText('未关联有效主体，请选择后保存')).toBeVisible()
  await dialog.getByRole('textbox', { name: /所属主体/ }).press('Enter')
  await dialog.getByRole('button', { name: '测试主体（TEST-OWNER）', exact: true }).click()
  return dialog
}

for (const label of ['商品证照', '供应商证照', '厂家证照', '合同管理']) {
  test(`${label}新增可多选附件、移除并保存后阅览`, async ({ page }) => {
    const state = await setup(page)
    const dialog = await fillForm(page, label)
    await dialog.getByLabel('选择证照附件').setInputFiles([png, pdf])
    await expect(dialog.locator('.lf-file-list li')).toHaveCount(2)
    await dialog.locator('.lf-file-list li').filter({ hasText: 'certificate.pdf' }).getByRole('button', { name: '移除', exact: true }).click()
    await expect(dialog.locator('.lf-file-list li')).toHaveCount(1)
    await dialog.getByLabel('选择证照附件').setInputFiles(pdf)
    await expect(dialog.locator('.lf-file-list li')).toHaveCount(2)
    if (label === '商品证照') await page.screenshot({ path: 'output/license-create-attachments.png', fullPage: true })
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    await expect(dialog).toBeHidden()
    expect(state.creates).toBe(1)
    expect(state.uploads).toEqual(['scan.png', 'certificate.pdf'])
    await expect(page.getByText('证照已新增，附件上传成功', { exact: true })).toBeVisible()
    const row = page.getByRole('row').filter({ hasText: '新增附件测试证照' })
    if (label === '商品证照') {
      await row.getByRole('button', { name: '历史', exact: true }).click()
      await expect(page.getByText('暂无历史版本', { exact: true })).toBeVisible()
      await page.getByRole('dialog', { name: /证照历史/ }).getByRole('button', { name: /^关闭证照历史/ }).click()
    }
    await row.getByRole('button', { name: '附件', exact: true }).click()
    await expect(page.locator('.la-attachment-items li')).toHaveCount(2)
    const thumbnail = page.getByRole('button', { name: '放大 scan.png' })
    await expect(thumbnail.getByRole('img')).toHaveAttribute('src', /^blob:/)
    await thumbnail.click()
    const viewer = page.getByRole('dialog', { name: 'scan.png' })
    await expect(viewer.getByRole('img', { name: 'scan.png' })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(viewer).toBeHidden()
    await page.locator('.la-attachment-items li').filter({ hasText: 'certificate.pdf' }).getByRole('button', { name: '预览', exact: true }).click()
    await expect(page.locator('.la-current-preview iframe')).toHaveAttribute('src', /^blob:/)
  })
}

test('部分上传失败后仅重试剩余文件，复用证照且保持版本一致', async ({ page }) => {
  const state = await setup(page, true)
  const dialog = await fillForm(page, '商品证照')
  await dialog.getByLabel('选择证照附件').setInputFiles([png, pdf])
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.locator('.spd-top-notify')).toContainText('当前还有 1 个附件未上传')
  await expect(dialog.locator('.lf-file-list li')).toHaveCount(1)
  await expect(dialog.locator('.lf-file-list')).toContainText('certificate.pdf')
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(dialog).toBeHidden()
  expect(state.creates).toBe(1)
  expect(state.updates).toBe(1)
  expect(state.uploads).toEqual(['scan.png', 'certificate.pdf', 'certificate.pdf'])
  expect(state.files).toHaveLength(2)
})

test('取消新增清空附件且不产生写请求，无附件仍可正常保存', async ({ page }) => {
  const state = await setup(page)
  const dialog = await fillForm(page, '商品证照')
  await dialog.getByLabel('选择证照附件').setInputFiles(png)
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  expect(state.creates).toBe(0)
  expect(state.uploads).toHaveLength(0)
  await fillForm(page, '商品证照')
  await expect(dialog.locator('.lf-file-list li')).toHaveCount(0)
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(dialog).toBeHidden()
  expect(state.creates).toBe(1)
  expect(state.uploads).toHaveLength(0)
})
