import { test, expect, type Page } from '@playwright/test'

async function openPage(page: Page, menu: string) {
  const user = { userId: 7, username: 'tester', status: 1, roles: ['ROLE_ADMIN'], dataScope: 1,
    permissionCodes: [menu, menu + ':write'], menuCodes: [menu] }
  await page.addInitScript(user => {
    localStorage.setItem('spd.token', 'filters-test')
    localStorage.setItem('spd.user', JSON.stringify(user))
  }, user)
  const calls: URL[] = []
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const url = new URL(route.request().url())
    calls.push(url)
    const ok = (data: unknown) => route.fulfill({json:{code:0,data}})
    switch (url.pathname.slice(4)) {
      case '/auth/me': return ok(user)
      case '/system-notices/login-delivery': return ok(null)
      case '/system/field-options/fields': return ok(['alpha','beta'].map(fieldKey => ({fieldKey,fieldLabel:fieldKey})))
      case '/system/field-options': return ok([])
      case '/stock-returns/options': return ok({warehouses:[],centers:[],suppliers:[]})
      case '/config-hit-explanation/options': return ok([{configKey:'test.rule',configName:'规则'}])
      case '/config-hit-explanation': return ok({matchReason:url.searchParams.get('businessPage'),priorityRules:[],candidates:[]})
      case '/operational-closure/options': return ok({departments:[],warehouses:[],balances:[],products:[
        {productCode:'P1',productName:'医用耗材'}, {productCode:'P2',productName:'新耗材'}
      ]})
      default: return ok({rows:[],total:0,page:1,size:20})
    }
  })
  await page.goto('/features/' + menu)
  return calls
}

for (const [tab, path] of [['库存汇总查询','balances'],['定数包库存查询','quota-package-stock'],
  ['唯一码查询','unique-code-stock'],['可用散货查询','loose-stock']]) {
  test(tab + '条件重置清空商品并回查第一页', async ({page}) => {
    const calls = await openPage(page,'inventory-management')
    await page.getByRole('tab',{name:tab}).click()
    const bar = page.getByRole('search').filter({hasText:'商品名称'})
    const input = bar.getByLabel('商品名称')
    const requests = () => calls.filter(url => url.pathname === '/api/inventory/' + path)
    await input.fill('试剂')
    await bar.getByRole('button',{name:'查询',exact:true}).click()
    await expect.poll(() => requests().at(-1)?.searchParams.get('productName')).toBe('试剂')
    const before = requests().length
    await bar.getByRole('button',{name:'重置'}).click()
    await expect(input).toHaveValue('')
    await expect.poll(() => requests().length).toBeGreaterThan(before)
    const params = requests().at(-1)!.searchParams
    expect(params.get('productName') || '').toBe('')
    expect(params.get('page')).toBe('1')
  })
}

test('退货重置清空批号及关键词',async ({page}) => {
  await openPage(page,'stock-return')
  const batch=page.getByPlaceholder('系统批号或生产批号')
  const keyword=page.getByPlaceholder('商品或追溯码')
  await batch.fill('B-07')
  await keyword.fill('试剂')
  await page.getByRole('button',{name:'重置',exact:true}).click()
  await expect(batch).toHaveValue('')
  await expect(keyword).toHaveValue('')
})

test('字段选项按键筛选后重置恢复列表', async ({page}) => {
  await openPage(page,'field-option-management')
  const filter=page.getByPlaceholder('搜索字段名称 / 字段键')
  const beta=page.getByText('beta',{exact:true}).first()
  await expect(beta).toBeVisible()
  await filter.fill('alpha')
  await expect(beta).toBeHidden()
  await page.getByRole('button',{name:'重置',exact:true}).click()
  await expect(filter).toHaveValue('')
  await expect(beta).toBeVisible()
})

test('召回库存按已选商品查询',async ({page}) => {
  const calls = await openPage(page,'recall-isolation')
  const bar=page.getByRole('search',{name:'可召回库存查询'})
  const select = bar.locator('.el-select').filter({has: page.getByRole('combobox',{name:/商品/})})
  const product = (await select.innerText()).includes('P2') ? 'P1' : 'P2'
  await select.click()
  await page.getByRole('option',{name:new RegExp(product + ' /')}).click()
  const matches = () => calls.filter(u=>u.pathname.endsWith('/recalls/inventory') && u.searchParams.get('productCode')===product)
  await expect.poll(()=>matches().length).toBeGreaterThan(0)
  const before=matches().length
  await bar.getByRole('button',{name:'查询',exact:true}).click()
  await expect.poll(()=>matches().length).toBeGreaterThan(before)
  expect(matches().at(-1)?.searchParams.get('scope')).toBe('all')
})

test('命中解释查询携带选项与业务页面',async ({page}) => {
  const calls=await openPage(page,'config-hit-explanation')
  await page.getByLabel('业务页面').fill('验收页面')
  await page.getByRole('button',{name:'查询',exact:true}).click()
  await expect(page.locator('.config-hit-summary')).toContainText('验收页面')
  expect(calls.some(u=>u.pathname.endsWith('/config-hit-explanation') && u.searchParams.get('configKey')==='test.rule' &&
    u.searchParams.get('businessPage')==='验收页面')).toBeTruthy()
})
