import { expect, test } from '@playwright/test'

const cases: [string, string, string[]][] = [
  ['warehouse-location-management', '同级科室调拨与借调', []],
  ['stock-return', '等量免费换货', []],
  ['stocktaking-management', '过期报损', ['过期散货', '报损与调查']],
  ['system-config', '任务监控', ['健康监控', '任务运行', '通知记录']],
  ['cold-chain-monitoring', '试剂管理', ['试剂瓶与成本', '试剂规则']],
  ['purchase-management', '采购预警与紧急配送', ['审批与发货', '库存规则', '预警记录']],
  ['high-value-consumables', '新增准入', []],
  ['supplier-performance', '提报绩效', []],
  ['receiving-acceptance', '配送单识别', []],
  ['audit-log', '详情', []],
  ['recall-isolation', '冻结类别', []],
]

for (const [path, name, tabs] of cases) {
  test('隔离目录弹窗 ' + name, async ({page, baseURL}) => {
    test.skip(process.env.SPD_DIALOG_FIXTURE !== 'true' || !process.env.SPD_E2E_PASSWORD ||
      !/^http:\/\/127\.0\.0\.1:\d+$/.test(baseURL || ''), '需要隔离目录账号')
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.name))
    await page.goto('/features/' + path)
    await page.getByRole('textbox', {name:'用户名'}).fill(process.env.SPD_E2E_USERNAME!)
    await page.getByRole('textbox', {name:'密码'}).fill(process.env.SPD_E2E_PASSWORD!)
    await page.getByRole('button', {name:/登\s*录/}).click()
    if (name === '新增准入') await page.getByRole('tab', {name:'手术跟台'}).click()
    if (name === '冻结类别') {
      await page.getByRole('button', {name:'登记召回 / 隔离'}).click()
      const type = page.getByRole('combobox', {name:/业务类型/}).first()
      await type.press('Enter')
      await page.getByRole('option', {name:/隔离（原库房隔离）/}).click()
      const kind = page.getByRole('combobox', {name:/冻结类别/})
      await kind.press('Enter')
      await expect(page.getByRole('option', {name:'质量安全冻结'})).toBeVisible()
      await page.getByRole('option', {name:'管理冻结'}).click()
      await expect(page.getByRole('dialog').getByText('管理冻结', {exact:true})).toBeVisible()
      expect(errors).toEqual([])
      return
    }
    if (name === '配送单识别') {
      await page.locator('.receiving-list-card .md-table-toolbar').getByRole('button', {name:'新增收货'}).click()
    }
    await page.getByRole('button', {name, exact:true}).first().click()
    const dialog = name === '配送单识别'
      ? page.getByRole('dialog', { name:'配送单识别与核对' })
      : page.getByRole('dialog').last()
    await expect(dialog).toBeVisible()
    if (name === '配送单识别') {
      await expect(dialog.locator('input[type=file]')).toHaveCount(2)
      await expect(dialog.locator('input[capture]')).toHaveAttribute('capture','environment')
    }
    if (name === '详情') await expect(dialog).toContainText('系统操作记录详情')
    for (const label of tabs) {
      const tab = dialog.getByRole('tab', {name:label, exact:true})
      await tab.click()
      await expect(tab).toHaveAttribute('aria-selected','true')
    }
    if (name === '同级科室调拨与借调') {
      await dialog.getByText('借调', {exact:true}).click()
      await expect(dialog.getByRole('radio', {name:'借调'})).toBeChecked()
    }
    if (name === '新增准入') {
      const toggle = dialog.locator('.el-switch').first()
      const input = toggle.getByRole('switch')
      const before = await input.isChecked()
      await toggle.locator('.el-switch__core').click()
      await expect(input).toBeChecked({checked: !before})
    }
    await expect(dialog.locator('el-form,el-switch,el-tabs,el-radio-group')).toHaveCount(0)
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    expect(errors).toEqual([])
  })
}
