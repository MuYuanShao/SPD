import { ref, type Ref } from 'vue'
import {
  downloadPendingProductImportTemplate,
  exportPendingProductApplications,
  importPendingProductApplications
} from '../api/pendingProductApplications'
import { csvCell, downloadCsvContent } from '../utils/downloadCsv'
import { catalogAdditionalColumns, displayCatalogAdditionalField } from '../config/catalogAdditionalFields'
import { notifyError, notifySuccess } from './useNotify'

interface UsePendingProductImportExportOptions {
  exportParams: () => Parameters<typeof exportPendingProductApplications>[0] | null
  message: Ref<string>
  error: Ref<string>
  reload: () => Promise<void>
}

export function usePendingProductImportExport({
  exportParams,
  message,
  error,
  reload
}: UsePendingProductImportExportOptions) {
  const importInput = ref<HTMLInputElement | null>(null)

  async function downloadTemplate() {
    const blob = await downloadPendingProductImportTemplate()
    const href = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = href
    link.download = '待审批目录导入模板.xlsx'
    link.click()
    URL.revokeObjectURL(href)
  }

  async function handleImportFile(event: Event) {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    if (!file) return

    message.value = ''
    error.value = ''

    try {
      const result = await importPendingProductApplications(file)
      const duplicateText = result.duplicateRows ? `，${result.duplicateRows} 行目录已存在被跳过` : ''
      const otherSkipped = (result.skippedRows ?? 0) - (result.duplicateRows ?? 0)
      const skippedText = otherSkipped > 0 ? `，${otherSkipped} 行格式异常被跳过` : ''
      // 导入结果以 Element Plus message 提示，不在页面上内联渲染
      notifySuccess(result.message || `已导入 ${result.importedRows} 条待审批单${duplicateText}${skippedText}`)
      await reload()
    } catch (err) {
      // 失败同样以 message 抛出
      notifyError(err instanceof Error ? err.message : '导入失败')
    } finally {
      input.value = ''
    }
  }

  async function exportRows() {
    const params = exportParams()
    if (!params) return
    try {
      const rows = await exportPendingProductApplications(params)
      const header = [
        '审批单号', '申请类型', '商品名称', '商品通用名', '商品别名', '申请方', '申请人', '时间', '状态',
        ...catalogAdditionalColumns.map(({ label }) => label)
      ]
      const lines = rows.map((row) => [
        row.no, row.type, row.product, row.genericName, row.aliasName, row.supplier, row.applicant, row.time, row.status,
        ...catalogAdditionalColumns.map(({ key, type }) => displayCatalogAdditionalField(row.additionalFields, key, type, ''))
      ].map(csvCell).join(','))
      const content = [header.map(csvCell).join(','), ...lines].join('\n')
      downloadCsvContent('待审批目录.csv', content)
    } catch (err) {
      notifyError(err instanceof Error ? err.message : '导出失败')
    }
  }

  return {
    importInput,
    downloadTemplate,
    handleImportFile,
    exportRows
  }
}
