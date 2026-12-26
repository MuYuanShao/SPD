import { expect, test, type Locator, type Page } from '@playwright/test'

const ok = (data: unknown) => ({ code: 0, message: 'ok', data, timestamp: new Date().toISOString() })

const dictionaryFields = [
  { key: 'insuranceClassCode', label: '15位医用耗材分类代码' },
  { key: 'insuranceCategory1', label: '一级医保分类' },
  { key: 'insuranceCategory2', label: '二级医保分类' },
  { key: 'insuranceCategory3', label: '三级医保分类' },
  { key: 'insuranceCategoryCode', label: '三级分类代码' },
  { key: 'insuranceGenericCode', label: '医保通用名代码' },
  { key: 'insuranceGenericName', label: '医保通用名' },
  { key: 'insuranceMaterialCode', label: '材质代码' },
  { key: 'insuranceMaterial', label: '耗材材质' },
  { key: 'insuranceSpecCode', label: '规格代码' },
  { key: 'insuranceSpec', label: '规格特征参数' }
] as const

type Prefix = 'A' | 'B' | 'TRIAL'

const prefixes: Record<Prefix, string> = {
  A: 'C01010100100001',
  B: 'C02020200200002',
  TRIAL: 'C04040400400004'
}

function dictionaryRow(prefix: string, tag: string) {
  return {
    insuranceClassCode: prefix,
    insuranceCategory1: `${tag}一级医保分类`,
    insuranceCategory2: `${tag}二级医保分类`,
    insuranceCategory3: `${tag}三级医保分类`,
    insuranceCategoryCode: prefix.slice(0, 7),
    insuranceGenericCode: `G${prefix.slice(1, 10)}`,
    insuranceGenericName: `${tag}医保通用名`,
    insuranceMaterialCode: prefix.slice(0, 12),
    insuranceMaterial: `${tag}耗材材质`,
    insuranceSpecCode: prefix,
    insuranceSpec: `${tag}规格特征参数`,
    enabled: 1,
    change_kind: '新增'
  } as const
}

const rowA = dictionaryRow(prefixes.A, '甲类')
const rowB = dictionaryRow(prefixes.B, '乙类')
const rowTrial = dictionaryRow(prefixes.TRIAL, '试选')

async function seedAuthenticatedSession(page: Page) {
  await page.addInitScript(() => {
    localStorage.setItem('spd.token', 'e2e-token')
    localStorage.setItem('spd.user', JSON.stringify({
      userId: 1,
      username: 'admin',
      status: 1,
      roles: ['ROLE_ADMIN'],
      permissionCodes: ['*'],
      menuCodes: ['*'],
      dataScope: 1
    }))
  })
}

async function classificationValues(dialog: Locator) {
  return dialog.locator('.insurance-control').evaluateAll((elements) =>
    Object.fromEntries(elements.map((element) => [
      (element.children[0]?.textContent ?? '').trim(),
      (element.children[1]?.textContent ?? '').trim()
    ]))
  )
}

function expectedClassification(row: Record<string, string | number>) {
  return Object.fromEntries(dictionaryFields.map(({ key, label }) => [label, String(row[key])]))
}

function clearedClassification() {
  return Object.fromEntries(dictionaryFields.map(({ label }) => [label, '—']))
}

test('新增待审批目录按前15位回填、换码清旧值、未匹配提示并保留完整医保编码', async ({ page }) => {
  const fullA = `${prefixes.A}EXTRA-A`
  const fullB = `${prefixes.B}EXTRA-B-LONG-SUFFIX`
  const fullUnknown = 'C03030300300003EXTRA-UNKNOWN'
  const lookupUrls: URL[] = []
  let submittedBody: Record<string, unknown> | null = null
  let releaseSecondLookup: (() => void) | null = null
  const secondLookupGate = new Promise<void>((resolve) => { releaseSecondLookup = resolve })
  let secondPrefixRequests = 0
  const pageErrors: string[] = []
  page.on('pageerror', (error) => pageErrors.push(error.message))

  await seedAuthenticatedSession(page)
  await page.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path.endsWith('/auth/login')) {
      return route.fulfill({ json: ok({ token: 'e2e-token', tokenType: 'Bearer', userId: 1, username: 'admin' }) })
    }
    if (path.endsWith('/auth/me')) {
      return route.fulfill({ json: ok({
        userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'], permissionCodes: ['*'],
        menuCodes: ['*'], dataScope: 1
      }) })
    }
    if (path.endsWith('/pending-product-applications') && request.method() === 'GET') {
      return route.fulfill({ json: ok({ rows: [], total: 0, page: 1, size: 25,
        typeCounts: [], summary: { typeCounts: [] } }) })
    }
    if (path.endsWith('/pending-product-applications/partner-options')) {
      return route.fulfill({ json: ok({
        manufacturers: [{ code: 'M001', name: '测试生产厂家', licenseNo: '生产许可001', status: 1 }],
        suppliers: [{ code: 'S001', name: '测试供应商', businessLicenseNo: '经营许可001', status: 1 }]
      }) })
    }
    if (path.endsWith('/pending-product-applications') && request.method() === 'POST') {
      submittedBody = request.postDataJSON() as Record<string, unknown>
      return route.fulfill({ json: ok({ applicationNo: 'SP20261217001', productCode: 'P001' }) })
    }
    if (path.endsWith('/system/field-options/insurance/options') && request.method() === 'GET') {
      lookupUrls.push(url)
      const prefix = url.searchParams.get('prefix') ?? ''
      if (prefix === prefixes.A) {
        return route.fulfill({ json: ok({ rows: [rowA], total: 1, batch: 7 }) })
      }
      if (prefix === prefixes.B) {
        secondPrefixRequests += 1
        if (secondPrefixRequests === 1) await secondLookupGate
        return route.fulfill({ json: ok({ rows: [rowB], total: 1, batch: 7 }) })
      }
      if (prefix === 'C03030300300003') {
        return route.fulfill({ json: ok({ rows: [], total: 0, batch: 7 }) })
      }
      return route.fulfill({ json: ok({ rows: [], total: 0, batch: 0 }) })
    }
    return route.fulfill({ json: ok({}) })
  })

  await page.goto('/features/pending-product-catalog')
  await expect(page.locator('body')).toContainText('待审批目录')
  await page.getByRole('button', { name: '新增', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('heading', { name: '医保分类与支付' })).toBeVisible()
  await dialog.getByLabel('商品编码', { exact: true }).fill('P001')
  await dialog.getByLabel(/商品名称/).fill('一次性使用无菌医用吻合器')
  await dialog.getByLabel('规格', { exact: true }).fill('10ml')
  await dialog.getByLabel('型号', { exact: true }).fill('标准型')
  await dialog.getByLabel('采购价', { exact: true }).fill('0.000004')
  await dialog.getByLabel('基本单位', { exact: true }).fill('把')
  for (const name of ['生产厂家', '供应商']) {
    await dialog.locator('.el-select__wrapper').filter({ has: page.getByRole('combobox', { name, exact: true }) }).click()
    await page.getByRole('option', { name: `测试${name}`, exact: true }).click()
  }
  await dialog.getByLabel('注册证号', { exact: true }).fill('国械注准202612340001')
  const expiry = dialog.getByLabel('注册证有效期', { exact: true })
  await expiry.fill('2030-12-31')
  await expiry.press('Enter')

  const input = dialog.getByLabel('商品医保编码', { exact: true })
  const status = dialog.locator('.insurance-picker [role="status"]')
  const caption = dialog.locator('.insurance-picker .insurance-caption')

  await input.fill(fullA)
  await expect(status).toHaveText('已按前 15 位回填全部分类字段')
  await expect(input).toHaveValue(fullA)
  await expect(caption).toContainText('批次 #7')
  expect(await classificationValues(dialog)).toEqual(expectedClassification(rowA))
  expect(lookupUrls).toHaveLength(1)
  expect(lookupUrls[0].searchParams.get('level')).toBe('15')
  expect(lookupUrls[0].searchParams.get('prefix')).toBe(prefixes.A)
  expect(lookupUrls[0].searchParams.get('prefix')).not.toBe(fullA)
  expect(lookupUrls[0].searchParams.get('keyword')).toBe('')

  await input.fill(fullUnknown)
  await expect(status).toHaveText('C03030300300003 未匹配到有效分类，请核对医保编码。')
  await expect(input).toHaveValue(fullUnknown)
  expect(await classificationValues(dialog)).toEqual(clearedClassification())
  await expect(caption).not.toContainText('批次 #')

  await input.fill(fullA)
  await expect(status).toHaveText('已按前 15 位回填全部分类字段')
  expect(await classificationValues(dialog)).toEqual(expectedClassification(rowA))

  await input.fill(fullB)
  await expect(status).toHaveText('正在匹配 C02020200200002')
  await expect(input).toHaveValue(fullB)
  expect(await classificationValues(dialog)).toEqual(clearedClassification())
  await expect(caption).not.toContainText('批次 #')
  await expect.poll(() => secondPrefixRequests).toBe(1)
  expect(lookupUrls.some((url) => url.searchParams.get('prefix') === fullB)).toBe(false)
  releaseSecondLookup?.()
  await expect(status).toHaveText('已按前 15 位回填全部分类字段')
  expect(await classificationValues(dialog)).toEqual(expectedClassification(rowB))
  await expect(input).toHaveValue(fullB)
  await expect(caption).toContainText('批次 #7')

  await dialog.getByRole('button', { name: '提交审批' }).click()
  await expect(dialog).toBeHidden()
  expect(pageErrors).toEqual([])
  expect(submittedBody).not.toBeNull()
  expect(submittedBody).toMatchObject({ specModel: '10ml【型号】标准型', purchasePrice: 0.000004 })
  const additional = (submittedBody as { additionalFields?: Record<string, string | null> }).additionalFields
  expect(additional).toEqual(expect.objectContaining({
    medicalInsuranceCode: fullB,
    insuranceBatch: '7',
    ...Object.fromEntries(dictionaryFields.map(({ key }) => [key, rowB[key]]))
  }))
  expect(lookupUrls).toHaveLength(4)
  expect(lookupUrls.every((url) => url.searchParams.get('level') === '15')).toBe(true)
  expect(lookupUrls.every((url) => (url.searchParams.get('prefix') ?? '').length === 15)).toBe(true)
  expect(lookupUrls.map((url) => url.searchParams.get('prefix'))).toEqual([
    prefixes.A,
    'C03030300300003',
    prefixes.A,
    prefixes.B
  ])
})

test('字段管理参考批次试填只调用试选接口，不写入审批单或切换批次', async ({ page }) => {
  const fullTrial = `${prefixes.TRIAL}REFERENCE-ONLY`
  const trialLookups: URL[] = []
  const writeRequests: string[] = []
  await seedAuthenticatedSession(page)
  await page.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path.endsWith('/auth/login')) {
      return route.fulfill({ json: ok({ token: 'e2e-token', tokenType: 'Bearer', userId: 1, username: 'admin' }) })
    }
    if (path.endsWith('/auth/me')) {
      return route.fulfill({ json: ok({
        userId: 1, username: 'admin', status: 1, roles: ['ROLE_ADMIN'], permissionCodes: ['*'],
        menuCodes: ['*'], dataScope: 1
      }) })
    }
    if (request.method() !== 'GET') {
      writeRequests.push(`${request.method()} ${path}`)
      return route.fulfill({ json: ok({}) })
    }
    if (path.endsWith('/system/field-options/fields')) {
      return route.fulfill({ json: ok([]) })
    }
    if (path.endsWith('/system/field-options/insurance/batches')) {
      return route.fulfill({ json: ok({
        active: 0,
        trialAllowed: true,
        rows: [{
          id: 42, source: '医保参考目录.xlsx', maintained: '2026-12-01', fileHash: 'trial-hash',
          baseId: 0, importer: 'admin', importedAt: '2026-12-01T08:00:00', duplicates: 0,
          conflicts: 0, referenceOnly: 1
        }]
      }) })
    }
    if (path.endsWith('/system/field-options/insurance/batches/42/trial')) {
      trialLookups.push(url)
      return route.fulfill({ json: ok({ rows: [rowTrial], total: 1, batch: 42 }) })
    }
    if (path.endsWith('/system/field-options/insurance/batches/42')) {
      return route.fulfill({ json: ok({
        rows: [rowTrial], total: 1, batch: 42, summary: [{ kind: '新增', amount: 1 }]
      }) })
    }
    if (path.endsWith('/system/field-options/insurance/batches')) {
      return route.fulfill({ json: ok({}) })
    }
    return route.fulfill({ json: ok({}) })
  })

  await page.goto('/features/field-option-management')
  await page.getByRole('button', { name: '医保耗材分类字典' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText('暂无生效批次')
  await expect(dialog.getByLabel('选择批次')).toHaveValue('42')
  await expect(dialog).toContainText('参考或冲突批次不可发布')
  await dialog.getByRole('button', { name: '测试本批次联动' }).click()
  await expect(dialog).toContainText('仅试选，不写入商品或切换生效批次')
  const input = dialog.getByLabel('商品医保编码', { exact: true })
  await input.fill(fullTrial)
  await expect(dialog.locator('.insurance-picker [role="status"]')).toHaveText('已按前 15 位回填全部分类字段')
  expect(await classificationValues(dialog)).toEqual(expectedClassification(rowTrial))
  await expect(input).toHaveValue(fullTrial)
  await expect(dialog.locator('.insurance-picker .insurance-caption')).toContainText('批次 #42')
  expect(trialLookups).toHaveLength(1)
  expect(trialLookups[0].pathname).toMatch(/\/batches\/42\/trial$/)
  expect(trialLookups[0].searchParams.get('prefix')).toBe(prefixes.TRIAL)
  expect(trialLookups[0].searchParams.get('prefix')).not.toBe(fullTrial)
  expect(writeRequests).toEqual([])
})
