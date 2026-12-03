import type { ComputedRef, Ref } from 'vue'
import {
  disableQuotaTemplate,
  enableQuotaTemplate,
  saveQuotaTemplate,
  type QuotaTemplateRow
} from '../api/quotaPackages'
import { downloadCsvContent } from '../utils/downloadCsv'
import type { ConfirmRequest, RequestConfirm } from './useQuotaPackingTaskActions'

/** 统一操作结果：tone=success 就地显示，tone=error/warning 弹出提示 */
export type QuotaActionResult = { text: string; tone: 'success' | 'error' | 'warning' }

type TemplateForm = {
  templateCode: string
  deptName?: string
  productCode: string
  quantity: number
  unit: string
}

type PackingForm = {
  templateCode: string
}

type ProductInfo = {
  productName: string
  specModel: string
  brand: string
  manufacturerName: string
  unit: string
  purchasePrice: string
  middlePackageQty?: string
}

export function useQuotaTemplateActions(options: {
  templates: Ref<QuotaTemplateRow[]>
  selectedTemplates: ComputedRef<QuotaTemplateRow[]>
  selectedTemplateCodes: Ref<string[]>
  templateForm: TemplateForm
  packingForm: PackingForm
  selectedProductInfo: Ref<ProductInfo | null>
  templateDialogOpen: Ref<boolean>
  templateDialogMode: Ref<'create' | 'edit'>
  templateError: Ref<string>
  importInput: Ref<HTMLInputElement | null>
  message: Ref<QuotaActionResult>
  reload: () => Promise<void>
  /**
   * 二次确认入口（必填）：由调用方打开全站标准确认弹窗
   * （BaseConfirmModal → BaseModal 绝对居中外壳）。
   */
  requestConfirm: RequestConfirm
}) {
  /**
   * 统一确认弹窗：简单的是-否确认一律走**全站标准弹窗** BaseConfirmModal。
   *
   * 【为什么不再用 ElMessageBox.confirm】
   *   本项目里 `ElMessageBox` 被 styles/components/modal.css 覆写后，
   *   `.el-overlay-message-box` 退化成 position: static / display: block，
   *   弹窗被挤到视口左上角（实测 dCenterX=-160px、dCenterY=-329px），
   *   既不居中也不可用。改用 BaseModal 系列后恢复绝对居中。
   */
  async function confirmAction(
    question: string,
    optionsConfirm: {
      title?: string
      details?: string | string[]
      tone?: 'danger' | 'warning' | 'primary' | 'success' | 'info'
      confirmText?: string
    } = {}
  ): Promise<boolean> {
    const details = Array.isArray(optionsConfirm.details)
      ? optionsConfirm.details.filter((line) => !!line)
      : optionsConfirm.details
        ? [optionsConfirm.details]
        : []
    const body = [question, ...details].join('\n')
    /* success 在标准确认弹窗里没有独立语义色，映射到 primary（主操作）。 */
    const tone = optionsConfirm.tone === 'success' ? 'primary' : optionsConfirm.tone
    const request: ConfirmRequest = {
      title: optionsConfirm.title || '请确认',
      description: body,
      confirmText: optionsConfirm.confirmText || '确认',
      cancelText: '返回',
      tone
    }
    return options.requestConfirm(request)
  }
  /** 写入操作结果，视图据此决定「就地提示」还是「弹出提示」 */
  function setResult(text: string, tone: QuotaActionResult['tone'] = 'success') {
    options.message.value = { text, tone }
  }
  function fillTemplate(row: QuotaTemplateRow) {
    options.templateForm.templateCode = row.templateCode
    options.templateForm.productCode = row.productCode
    options.templateForm.quantity = Number(row.quantity)
    options.templateForm.unit = row.unit
    options.selectedProductInfo.value = {
      productName: row.productName,
      specModel: row.specModel,
      brand: row.brand || '',
      manufacturerName: row.manufacturerName === '-' ? '' : row.manufacturerName,
      unit: row.baseUnit || row.unit,
      purchasePrice: row.baseUnitPrice == null ? '' : String(row.baseUnitPrice),
      middlePackageQty: row.middlePackageQty == null ? '' : String(row.middlePackageQty)
    }
    options.packingForm.templateCode = row.templateCode
  }

  function resetTemplateForm() {
    options.templateForm.templateCode = ''
    options.templateForm.productCode = ''
    options.templateForm.quantity = 1
    options.templateForm.unit = ''
    options.selectedProductInfo.value = null
    options.templateError.value = ''
  }

  function openCreateTemplate() {
    options.templateDialogMode.value = 'create'
    resetTemplateForm()
    options.templateDialogOpen.value = true
  }

  function openEditTemplate(row?: QuotaTemplateRow) {
    const target = row || options.selectedTemplates.value[0]
    if (!target) {
      setResult('请先选择一条定数包模板记录', 'warning')
      return
    }
    options.templateDialogMode.value = 'edit'
    fillTemplate(target)
    options.templateError.value = ''
    options.templateDialogOpen.value = true
  }

  function hasDuplicateTemplate() {
    return options.templates.value.some((item) => {
      const sameRecord = item.templateCode === options.templateForm.templateCode
      const sameProduct = item.productCode.trim() === options.templateForm.productCode.trim()
      return !sameRecord && sameProduct
    })
  }

  async function submitTemplate() {
    options.templateError.value = ''
    if (hasDuplicateTemplate()) {
      options.templateError.value = '已有记录存在：相同商品的定数包模板已存在'
      return
    }
    try {
      const result = await saveQuotaTemplate(options.templateForm)
      setResult(`定数包模板已保存：${result.templateCode}`)
      options.templateDialogOpen.value = false
      await options.reload()
    } catch (error: any) {
      options.templateError.value = error?.response?.data?.message || '保存失败，请检查定数包模板信息'
    }
  }

  async function disableSelectedTemplates(row?: QuotaTemplateRow) {
    const rows = row ? [row] : options.selectedTemplates.value
    if (!rows.length) {
      setResult('请先选择需要停用的定数包模板', 'warning')
      return
    }
    const sample = rows[0]
    /** 字段有值才输出标签行；空值/null/undefined 直接跳过 */
    const lineFor = (label: string, value: unknown) => {
      const text = value == null ? '' : String(value).trim()
      return text ? `${label}：${text}` : ''
    }
    const sampleDesc = rows.length === 1
      ? `确认停用定数包模板「${(sample.templateName || sample.templateCode || '').trim()}（${sample.templateCode}）」？停用后该模板不可用于新建打包任务，已有任务不受影响。`
      : `确认停用 ${rows.length} 条定数包模板？停用后这些模板不可用于新建打包任务，已有任务不受影响。`
    const confirmed = await confirmAction(sampleDesc, {
      title: '停用定数包模板',
      details: [
        ...(rows.length === 1
          ? [lineFor('模板名称', sample.templateName), lineFor('模板编码', sample.templateCode), lineFor('商品', sample.productName)].filter(Boolean)
          : [`共 ${rows.length} 条模板`])
      ],
      tone: 'warning',
      confirmText: '确认停用'
    })
    if (!confirmed) {
      return
    }
    try {
      for (const item of rows) {
        await disableQuotaTemplate(item.templateCode)
      }
      options.selectedTemplateCodes.value = []
      setResult(`已停用 ${rows.length} 条定数包模板`)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '停用失败，请重试', 'error')
    }
  }

  async function enableSelectedTemplates(row?: QuotaTemplateRow) {
    const rows = row ? [row] : options.selectedTemplates.value.filter((item) => item.status === '禁用')
    if (!rows.length) {
      setResult('请先选择需要启用的定数包模板', 'warning')
      return
    }
    const sample = rows[0]
    const lineFor = (label: string, value: unknown) => {
      const text = value == null ? '' : String(value).trim()
      return text ? `${label}：${text}` : ''
    }
    const sampleDesc = rows.length === 1
      ? `确认启用定数包模板「${(sample.templateName || sample.templateCode || '').trim()}（${sample.templateCode}）」？`
      : `确认启用 ${rows.length} 条定数包模板？`
    const confirmed = await confirmAction(sampleDesc, {
      title: '启用定数包模板',
      details: [
        ...(rows.length === 1
          ? [lineFor('模板名称', sample.templateName), lineFor('模板编码', sample.templateCode), lineFor('商品', sample.productName)].filter(Boolean)
          : [`共 ${rows.length} 条模板`])
      ],
      tone: 'primary',
      confirmText: '确认启用'
    })
    if (!confirmed) {
      return
    }
    try {
      for (const item of rows) {
        await enableQuotaTemplate(item.templateCode)
      }
      options.selectedTemplateCodes.value = []
      setResult(`已启用 ${rows.length} 条定数包模板`)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '启用失败，请重试', 'error')
    }
  }

  function exportTemplates() {
    const header = ['模板编码', '模板名称', '商品编码', '商品名称', '数量', '单位', '状态']
    const lines = options.templates.value.map((item) =>
      [item.templateCode, item.templateName, item.productCode, item.productName, item.quantity, item.unit, item.status]
        .map((value) => `"${String(value ?? '').replace(/"/g, '""')}"`)
        .join(',')
    )
    downloadCsvContent('quota-template-export.csv', [header.join(','), ...lines].join('\n'))
  }

  function downloadTemplateImportFile() {
    downloadCsvContent('quota-template-import-template.csv', '模板编码,商品编码,数量,单位\n,P0001,10,支')
  }

  function triggerTemplateImport() {
    options.importInput.value?.click()
  }

  async function handleTemplateImport(event: Event) {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    if (!file) return
    try {
      const text = await file.text()
      const rows = text.split(/\r?\n/).slice(1).filter(Boolean)
      let successCount = 0
      for (const line of rows) {
        const [templateCode, productCode, quantity, unit] = line
          .split(',')
          .map((item) => item.replace(/^"|"$/g, '').trim())
        if (!productCode) continue
        await saveQuotaTemplate({
          templateCode,
          productCode,
          quantity: Number(quantity || 1),
          unit
        })
        successCount += 1
      }
      setResult(`已按模板导入 ${successCount} 条定数包模板`)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || '导入失败，请检查模板内容', 'error')
    } finally {
      input.value = ''
    }
  }

  return {
    fillTemplate,
    resetTemplateForm,
    openCreateTemplate,
    openEditTemplate,
    submitTemplate,
    disableSelectedTemplates,
    enableSelectedTemplates,
    exportTemplates,
    downloadTemplateImportFile,
    triggerTemplateImport,
    handleTemplateImport
  }
}
