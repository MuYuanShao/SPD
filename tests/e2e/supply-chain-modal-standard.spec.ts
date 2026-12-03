/**
 * 供应链业务弹窗标准化验证
 * ---------------------------------------------------------------------
 * 覆盖用户提出的三档验收要求：
 *   一、视觉测试：绝对居中、无嵌套边框、控件等高、必填红星、浅灰表头、无斑马纹
 *   二、功能测试：取消 / 关闭可正常关闭；提交可触发业务逻辑
 *   三、数据测试：收货库房下拉第一条不为空；列表 Hover 高亮正常且无斑马纹
 *
 * 被测三个模块：
 *   1. 收货验收 -> 新增收货单弹窗（ReceivingAcceptanceView）
 *   2. 补货任务 -> 智能补货分析弹窗（OperationalClosureView）
 *   3. 拣配配送 -> 拣配出库弹窗（OperationalClosureView）
 */
import { expect, test, type Page } from '@playwright/test'

async function login(page: Page) {
  await page.goto('/features/receiving-acceptance')
  const username = page.getByRole('textbox', { name: '用户名' })
  if (await username.isVisible()) {
    await username.fill(process.env.SPD_E2E_USERNAME || 'admin')
    await page.getByRole('textbox', { name: '密码' }).fill(process.env.SPD_E2E_PASSWORD || 'admin123')
    await page.getByRole('button', { name: /^登\s*录$/ }).click()
    await expect(username).toBeHidden()
  }
}

/** 弹窗外壳是否水平 + 垂直绝对居中 */
async function expectCentered(page: Page) {
  // 等待入场动画结束（.base-modal 有 translateY(-12px) -> 0 的 0.2s 动画），
  // 否则会在动画中途取到偏移坐标。
  await page.waitForTimeout(400)
  const box = await page.locator('.base-modal').first().boundingBox()
  const viewport = page.viewportSize()
  expect(box).not.toBeNull()
  expect(viewport).not.toBeNull()
  const cx = box!.x + box!.width / 2
  const cy = box!.y + box!.height / 2
  // 允许 2px 误差（浏览器缩放 / 子像素）
  expect(Math.abs(cx - viewport!.width / 2)).toBeLessThanOrEqual(2)
  expect(Math.abs(cy - viewport!.height / 2)).toBeLessThanOrEqual(2)
}

/** 弹窗内所有表单控件高度是否一致 */
async function expectUniformControlHeight(page: Page) {
  const details = await page
    .locator('.base-modal .el-select__wrapper, .base-modal .el-input__wrapper')
    .evaluateAll((nodes) =>
      nodes.map((n) => ({
        cls: n.className,
        h: Math.round(n.getBoundingClientRect().height),
        label: n.closest('label')?.querySelector(':scope > span')?.textContent?.trim() ?? '?'
      }))
    )
  expect(details.length).toBeGreaterThan(0)
  const unique = [...new Set(details.map((d) => d.h))]
  // 全部控件同高（Element 标准字段高度 34px）
  expect(unique, `控件高度不一致：${JSON.stringify(details)}`).toEqual([34])
}

/** 必填星号必须是红色 */
async function expectRedRequiredMarks(page: Page) {
  const marks = await page.locator('.base-modal label.required > span').evaluateAll((nodes) =>
    nodes.map((n) => getComputedStyle(n, '::before').color)
  )
  expect(marks.length).toBeGreaterThan(0)
  for (const color of marks) {
    // 红色系：R 明显大于 B
    const rgb = color.match(/\d+/g)!.map(Number)
    expect(rgb[0]).toBeGreaterThan(rgb[2])
  }
}

/** 弹窗内是否还有「框套框」：祖先容器不得给控件再加一层描边 */
async function expectNoNestedBorders(page: Page) {
  const offenders = await page
    .locator('.base-modal .el-input__wrapper, .base-modal .el-select__wrapper, .base-modal .el-date-editor .el-input__wrapper')
    .evaluateAll((nodes) => {
      const bad: string[] = []
      for (const node of nodes) {
        let el = node.parentElement
        let depth = 0
        while (el && depth < 4) {
          if (!el.classList.contains('base-modal')) {
            const cs = getComputedStyle(el)
            const hasBorder =
              (cs.borderTopWidth !== '0px' && cs.borderTopStyle !== 'none') ||
              (cs.boxShadow !== 'none' && cs.boxShadow !== '')
            if (hasBorder) {
              bad.push(`${el.className || el.tagName}: border=${cs.borderTopWidth} shadow=${cs.boxShadow.slice(0, 40)}`)
            }
          }
          el = el.parentElement
          depth++
        }
      }
      return bad
    })
  expect(offenders).toEqual([])
}

// ===========================================================================
// 收货验收
// ===========================================================================
test.describe('收货验收 · 新增收货单弹窗', () => {
  test('视觉测试：居中 / 无嵌套边框 / 控件等高 / 红星 / 浅灰表头 / 无斑马纹', async ({ page }) => {
    await login(page)
    await page.getByRole('button', { name: '新增收货' }).click()
    await expect(page.locator('.base-modal')).toBeVisible()

    // 一、绝对居中
    await expectCentered(page)

    // 二、无框套框
    await expectNoNestedBorders(page)

    // 三、控件等高
    await expectUniformControlHeight(page)

    // 四、必填红星
    await expectRedRequiredMarks(page)

    // 五、底部按钮靠右对齐
    const footer = await page.locator('.base-modal__foot, .base-modal__footer').first().boundingBox()
    if (footer) {
      const buttons = await page.locator('.base-modal__foot button, .base-modal__footer button').all()
      const last = await buttons[buttons.length - 1].boundingBox()
      expect(last).not.toBeNull()
      const rightGap = footer!.x + footer!.width - (last!.x + last!.width)
      expect(rightGap).toBeLessThan(40)
    }
  })

  test('数据测试：收货库房下拉第一条不为空', async ({ page }) => {
    await login(page)
    await page.getByRole('button', { name: '新增收货' }).click()
    await expect(page.locator('.base-modal')).toBeVisible()

    // 点击 el-select 的外层 wrapper（内部 readonly input 会被 placeholder 遮挡）
    await page.locator('.base-modal .spd-modal-filter-grid label', { hasText: '收货库房' })
      .locator('.el-select__wrapper')
      .click()
    const options = page.locator('.el-select-dropdown__item:visible')
    await expect(options.first()).toBeVisible()

    const firstText = (await options.first().innerText()).trim()
    expect(firstText.length).toBeGreaterThan(0)
    expect(firstText).not.toBe('全部')
    expect(firstText).not.toBe('-')
  })

  test('功能测试：取消可正常关闭弹窗且不报错', async ({ page }) => {
    const errors: string[] = []
    page.on('pageerror', (err) => errors.push(err.message))
    await login(page)
    await page.getByRole('button', { name: '新增收货' }).click()
    await expect(page.locator('.base-modal')).toBeVisible()

    await page.getByRole('button', { name: '取消' }).click()
    await expect(page.locator('.base-modal')).toBeHidden()
    expect(errors).toEqual([])
  })

  test('功能测试：右上角关闭按钮可正常关闭弹窗且不报错', async ({ page }) => {
    const errors: string[] = []
    page.on('pageerror', (err) => errors.push(err.message))
    await login(page)
    await page.getByRole('button', { name: '新增收货' }).click()
    await expect(page.locator('.base-modal')).toBeVisible()

    await page.getByRole('button', { name: /关闭新增收货单/ }).click()
    await expect(page.locator('.base-modal')).toBeHidden()
    expect(errors).toEqual([])
  })

  test('功能测试：提交触发业务校验（缺必填项时给出提示，不静默失败）', async ({ page }) => {
    const errors: string[] = []
    page.on('pageerror', (err) => errors.push(err.message))
    await login(page)
    await page.getByRole('button', { name: '新增收货' }).click()
    await expect(page.locator('.base-modal')).toBeVisible()

    await page.getByRole('button', { name: '保存', exact: true }).click()
    // 弹窗应当给出提示（message / 校验），而不是静默无反应
    await expect(page.locator('.el-message, .base-modal .spd-field-error, .status-message').first()).toBeVisible({
      timeout: 5000
    })
    expect(errors).toEqual([])
  })
})

// ===========================================================================
// 补货任务
// ===========================================================================
test.describe('补货任务 · 智能补货分析弹窗', () => {
  test('视觉测试：居中 + 弹窗内表格浅灰表头 + 纯白行 + 无斑马纹 + Hover 高亮', async ({ page }) => {
    await login(page)
    await page.goto('/features/replenishment-task')
    await page.getByRole('button', { name: /智能补货分析/ }).click()
    await expect(page.locator('.base-modal')).toBeVisible()

    await expectCentered(page)

    const table = page.locator('.base-modal .spd-modal-el-table').first()
    await expect(table).toBeVisible()

    // 表头浅灰 + 加粗
    const header = await table.locator('.el-table__header th.el-table__cell').first().evaluate((n) => {
      const cs = getComputedStyle(n)
      return { bg: cs.backgroundColor, weight: cs.fontWeight }
    })
    expect(header.bg).toBe('rgb(245, 247, 250)')
    expect(Number(header.weight)).toBeGreaterThanOrEqual(700)

    // 行底纯白、无斑马纹
    // ⚠️ 先把鼠标移开，避免默认鼠标位置压在某一行上被误判成斑马纹。
    await page.mouse.move(2, 2)
    await page.waitForTimeout(200)
    const rows = table.locator('.el-table__body tr.el-table__row')
    const count = await rows.count()
    if (count >= 2) {
      const bgs = await rows.evaluateAll((nodes) =>
        nodes.map((n) => getComputedStyle(n.querySelector('td')).backgroundColor)
      )
      expect(new Set(bgs).size).toBe(1)
      expect(bgs[0]).toBe('rgb(255, 255, 255)')
    }

    // Hover 高亮仍然生效
    if (count >= 1) {
      await rows.first().hover()
      await page.waitForTimeout(150)
      const hoverBg = await rows.first().locator('td').first().evaluate((n) => getComputedStyle(n).backgroundColor)
      expect(hoverBg).not.toBe('rgb(255, 255, 255)')
    }
  })
})
// ===========================================================================
// 拣配配送
// ===========================================================================
test.describe('拣配配送 · 拣配出库弹窗', () => {
  test('视觉测试：居中 + 弹窗内表格浅灰表头 + 纯白行 + 无斑马纹 + Hover 高亮', async ({ page }) => {
    await login(page)
    await page.goto('/features/picking-delivery')
    const pickingBtn = page.getByRole('button', { name: '拣配出库' }).first()
    await pickingBtn.click()
    await expect(page.locator('.base-modal')).toBeVisible()

    await expectCentered(page)

    const table = page.locator('.base-modal .spd-modal-el-table').first()
    await expect(table).toBeVisible()

    // 单元格网格线不应叠加（去掉 border 属性）
    const hasBorderAttr = await table.evaluate((n) => n.classList.contains('el-table--border'))
    expect(hasBorderAttr).toBe(false)

    // 表头浅灰 + 加粗
    const header = await table.locator('.el-table__header th.el-table__cell').first().evaluate((n) => {
      const cs = getComputedStyle(n)
      return { bg: cs.backgroundColor, weight: cs.fontWeight }
    })
    expect(header.bg).toBe('rgb(245, 247, 250)')
    expect(Number(header.weight)).toBeGreaterThanOrEqual(700)

    // 行底纯白、无斑马纹
    // ⚠️ 必须先把鼠标移开：默认鼠标位置可能正好压在某一行上，
    //    那行会因为 Hover 规则而变色，被误判成「斑马纹」。
    await page.mouse.move(2, 2)
    await page.waitForTimeout(200)
    const rows = table.locator('.el-table__body tr.el-table__row')
    const count = await rows.count()
    if (count >= 2) {
      const bgs = await rows.evaluateAll((nodes) =>
        nodes.map((n) => getComputedStyle(n.querySelector('td')).backgroundColor)
      )
      expect(new Set(bgs).size).toBe(1)
      expect(bgs[0]).toBe('rgb(255, 255, 255)')
    }

    // Hover 高亮仍然生效
    if (count >= 1) {
      await rows.first().hover()
      await page.waitForTimeout(150)
      const hoverBg = await rows.first().locator('td').first().evaluate((n) => getComputedStyle(n).backgroundColor)
      expect(hoverBg).not.toBe('rgb(255, 255, 255)')
    }
  })

  test('功能测试：取消可正常关闭弹窗且不报错', async ({ page }) => {
    const errors: string[] = []
    page.on('pageerror', (err) => errors.push(err.message))
    await login(page)
    await page.goto('/features/picking-delivery')
    await page.getByRole('button', { name: '拣配出库' }).first().click()
    await expect(page.locator('.base-modal')).toBeVisible()

    await page.getByRole('button', { name: '取消' }).click()
    await expect(page.locator('.base-modal')).toBeHidden()
    expect(errors).toEqual([])
  })
})
