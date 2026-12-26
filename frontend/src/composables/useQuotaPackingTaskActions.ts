import { h, type Ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import {
  cancelPackingTask,
  confirmPackingTask,
  createPackingTask,
  fetchPackageLabels,
  fetchPackingTaskReservations,
  printPackageLabel,
  recalculatePackingTask,
  repackPackageLabel,
  reworkPackageLabel,
  terminatePackingTask,
  unpackPackageLabel,
  type PackageLabelRow,
  type PackingTemplateVersion,
  type PackingTaskRow
} from '../api/quotaPackages'
import { printQuotaLabel, type QuotaPrintMode } from '../utils/zebraBrowserPrint'
import type { PrintTemplateRow } from '../api/printTemplates'
import { useAuthStore } from '../stores/auth'

type PackingTaskForm = {
  templateCode: string
  warehouseName: string
  packageCount: number
  remark: string
}

type AskConfirmFn = (options: { title?: string; description?: string | string[]; details?: string | string[]; tone?: 'danger' | 'warning' | 'primary' | 'success' | 'info'; confirmText?: string; cancelText?: string }) => Promise<boolean>

async function confirmAction(message: string, title: string, confirmButtonText: string, askConfirm?: AskConfirmFn, cancelText = '取消') {
  if (askConfirm) {
    try {
      const tone = /取消|终止/.test(confirmButtonText) ? 'warning' : 'primary'
      return await askConfirm({ title, description: message.split('\n'), tone, confirmText: confirmButtonText, cancelText })
    } catch { return false }
  }
  try {
    await ElMessageBox.confirm(h('div', { style: { whiteSpace: 'pre-line' } }, message), title, {
      confirmButtonText,
      cancelButtonText: '返回',
      type: 'warning'
    })
    return true
  } catch {
    return false
  }
}

function describeTemplate(template: PackingTemplateVersion) {
  return `版本 ${template.versionNo} · ${template.templateName || template.templateCode}\n`
    + `商品：${template.productCode} · ${template.productName} · ${template.specModel || '-'}\n`
    + `厂家：${template.manufacturerName || '-'} · 每包：${template.quantity} ${template.unit}`
}

export function useQuotaPackingTaskActions(options: {
  packingForm: PackingTaskForm
  onTemplateConfirmed: (template: PackingTemplateVersion) => void
  /** 操作结果：tone=success 就地显示，tone=error 用 ElMessage 弹出 */
  message: Ref<{ text: string; tone: 'success' | 'error' | 'warning' }>
  taskLoading: Ref<boolean>
  selectedTaskNo: Ref<string>
  taskReservations: Ref<Record<string, unknown>[]>
  reload: () => Promise<void>
  showGeneratedLabels?: (labelNos: string[]) => Promise<void> | void
  askConfirm?: AskConfirmFn
}) {
  const auth = useAuthStore()
  function setResult(text: string, tone: 'success' | 'error' | 'warning' = 'success') {
    options.message.value = { text, tone }
  }
  async function submitPackingTask(template: PackingTemplateVersion) {
    if (options.taskLoading.value) return
    if (!options.packingForm.templateCode) {
      setResult('请先选择打包模板')
      return
    }
    options.taskLoading.value = true
    options.message.value = { text: '', tone: 'success' }
    try {
      const draft = { ...options.packingForm }
      let result = await createPackingTask({ ...draft, expectedTemplateId: template.templateId })
      while (!result.created) {
        if (result.latestTemplate) {
          const latest = result.latestTemplate
          if (!await confirmAction(
            `原模板\n${describeTemplate(template)}\n\n最新模板\n${describeTemplate(latest)}`,
            '打包模板已更新',
            '确认使用新版本', options.askConfirm, '返回'
          )) return
          template = latest
          options.onTemplateConfirmed(latest)
          result = await createPackingTask({ ...draft, expectedTemplateId: template.templateId })
          continue
        }
        if (!result.requiresConfirmation) throw new Error('未创建打包任务，请重试')
        const packable = result.packablePackageCount ?? 0
        const accepted = await confirmAction(
          `申请 ${result.requestedPackageCount} 包，当前仅可创建 ${packable} 包，缺口 ${result.shortagePackageCount ?? 0} 包（可用散货 ${result.availableLooseQty ?? 0}）。是否按当前库存创建？`,
          '散货库存不足',
          '确认部分创建', options.askConfirm, '返回'
        )
        if (!accepted) return
        result = await createPackingTask({
          ...draft,
          expectedTemplateId: template.templateId,
          allowPartial: true,
          expectedPackableCount: packable
        })
        if (!result.created && !result.latestTemplate) {
          setResult('库存已发生变化，请根据最新可打包数量再次确认', 'warning')
          return
        }
      }
      const reservedLooseQty = result.reservedLooseQty ?? result.plannedLooseQty
      const requestedCount = result.requestedPackageCount ?? draft.packageCount
      const actualCount = result.packageCount ?? requestedCount
      setResult(
        actualCount < requestedCount
          ? `已按当前库存部分创建 ${actualCount}/${requestedCount} 包，任务号 ${result.taskNo}，已锁定散货 ${reservedLooseQty}`
          : `打包任务创建成功：${result.taskNo}，已锁定散货 ${reservedLooseQty}`
      )
      await options.reload()
      return true
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '创建打包任务失败，请重试', 'error')
    } finally {
      options.taskLoading.value = false
    }
  }

  async function approveTask(row: PackingTaskRow) {
    try {
      const result = await confirmPackingTask(row.taskNo)
      setResult(`${result.taskNo} 已确认，生成待打印标签 ${result.labels.join('、')}`)
      await options.showGeneratedLabels?.(result.labels)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '打包任务确认失败，请重试', 'error')
    }
  }

  async function cancelTask(row: PackingTaskRow) {
    if (!await confirmAction(`确认取消打包任务 ${row.taskNo} 并释放预占散货？`, '取消打包任务', '确认取消', options.askConfirm)) return
    try {
      const result = await cancelPackingTask(row.taskNo, '页面取消打包任务')
      setResult(`${result.taskNo} 已取消，预占散货已释放`)
      options.selectedTaskNo.value = ''
      options.taskReservations.value = []
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '打包任务取消失败，请重试', 'error')
    }
  }

  async function terminateTask(row: PackingTaskRow) {
    if (!await confirmAction(`确认终止打包任务 ${row.taskNo}？仅未进入配送、签收、消耗或结算的标签可回退。`, '终止打包任务', '确认终止', options.askConfirm)) return
    try {
      const result = await terminatePackingTask(row.taskNo, '页面终止打包任务并退回散货库存')
      setResult(`${result.taskNo} 已终止，退回散货 ${result.restoredLooseQty}`)
      options.selectedTaskNo.value = ''
      options.taskReservations.value = []
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '打包任务终止失败，请重试', 'error')
    }
  }

  async function viewTaskReservations(row: PackingTaskRow) {
    options.selectedTaskNo.value = row.taskNo
    options.taskReservations.value = []
    try {
      options.taskReservations.value = await fetchPackingTaskReservations(row.taskNo)
    } catch (error) {
      options.selectedTaskNo.value = ''
      setResult(error instanceof Error ? error.message : '预占明细加载失败', 'error')
    }
  }

  async function recalculateTask(row: PackingTaskRow) {
    try {
      const result = await recalculatePackingTask(row.taskNo)
      setResult(`${result.taskNo} 已重算，预占散货 ${result.reservedLooseQty}`)
      await viewTaskReservations(row)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '打包任务重算失败，请重试', 'error')
    }
  }

  async function unpackLabel(row: PackageLabelRow) {
    if (Number(row.mixedLot) === 1) return setResult('混批包须核对实物后使用“混批拆包”', 'warning')
    let remark: string
    try {
      const { value } = await ElMessageBox.prompt(
        `确认将定数包标签 ${row.labelNo} 解包成散货？解包后原标签不可继续使用。`,
        '定数包解包',
        {
          confirmButtonText: '确认解包',
          cancelButtonText: '返回',
          inputType: 'textarea',
          inputPlaceholder: '填写备注（选填）',
          inputValidator: (text) => [...(text ?? '').trim()].length <= 500 || '备注不能超过 500 字'
        }
      )
      remark = (value ?? '').trim()
    } catch {
      return
    }
    try {
      const result = await unpackPackageLabel(row.labelNo, remark)
      setResult(`${result.labelNo} 已解包，恢复散货 ${result.restoredLooseQty}`)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '定数包解包失败，请重试', 'error')
    }
  }

  async function reworkLabel(row: PackageLabelRow) {
    if (options.taskLoading.value || Number(row.mixedLot) !== 1 || row.reworkState ||
        !['pending_print', 'available'].includes(row.status) || !auth.hasPermission('quota-label-unpack:write')) return
    const { value } = await ElMessageBox.prompt(
      h('div', { style: { whiteSpace: 'pre-line', overflowWrap: 'anywhere' } },
        `${row.warehouseName} · ${row.productName} · ${row.labelNo}\n生产批号及数量：${row.sourceLots || '请核对原始入库记录'}\n请核实实物与批号。确认后将按原批次恢复散货 ${row.packageQuantity}，旧码作废，仅供追溯。重组需另行创建任务。`),
      '混批拆包',
      {
        confirmButtonText: '已核对实物，确认拆包',
        cancelButtonText: '返回',
        inputType: 'textarea',
        inputPlaceholder: '填写实物核验说明（必填，最多 500 字）',
        inputValidator: text => !text?.trim() ? '请填写实物核验说明' : text.trim().length <= 500 || '说明不能超过 500 字'
      }
    ).catch(() => ({ value: '' }))
    if (!value?.trim() || options.taskLoading.value) return
    options.taskLoading.value = true
    try {
      const result = await reworkPackageLabel(row.labelNo, value.trim())
      setResult(`${row.labelNo} 已作废，按原批次恢复散货 ${result.restoredLooseQty}。请在混批包列表创建重组任务。`)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '混批拆包失败，请刷新核对', 'error')
    } finally {
      options.taskLoading.value = false
    }
  }

  async function repackLabel(row: PackageLabelRow) {
    if (options.taskLoading.value || row.reworkState !== 'awaiting_repack' ||
        !auth.hasPermission('quota-packing-task:create')) return
    if (!await confirmAction(
      `原包码 ${row.labelNo} · ${row.productName}\n按单一生产批号预占散货，数量 ${row.packageQuantity}。请核对预占明细，在“打包任务确认”中确认打包后生成新码。`,
      '创建重组任务', '确认创建', options.askConfirm
    )) return
    options.taskLoading.value = true
    try {
      const result = await repackPackageLabel(row.labelNo)
      setResult(`已创建重组任务 ${result.taskNo}，请前往“打包任务确认”核对并确认打包。`)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '创建重组任务失败，请刷新核对', 'error')
    } finally {
      options.taskLoading.value = false
    }
  }

  async function printLabel(row: PackageLabelRow, template: PrintTemplateRow | undefined, mode: QuotaPrintMode) {
    try {
      // 实际出纸先于服务器记账，不能沿用打开弹窗时的标签状态。
      const latest = await fetchPackageLabels({ labelNo: row.labelNo, page: '1', size: '20' })
      const current = latest.rows.find(item => item.labelNo === row.labelNo)
      if (!current || Number(current.mixedLot) === 1 || current.reworkState ||
          !['pending_print', 'available'].includes(current.status) ||
          current.status !== row.status || current.printCount !== row.printCount) {
        setResult('标签混批或状态已变化，已拦截打印，请核对最新记录', 'warning')
        await options.reload()
        return
      }
      const operator = auth.currentUser?.realName?.trim() || auth.username
      const expected = row.printCount
      const printer = await printQuotaLabel(current, operator, template, mode)
      if (!window.confirm(`${printer.name} · ${row.labelNo}\n请核实标签已实际出纸且内容清晰。取消打印、未出纸或打印失败请点“取消”。确认登记本次${expected ? '补打' : '打印'}？`)) {
        setResult('未确认出纸，未登记打印次数或更改标签状态', 'warning')
        return
      }
      const result = await printPackageLabel(row.labelNo, expected)
      setResult(`${result.labelNo} 已确认出纸，打印次数 ${result.printCount}`)
      await options.reload()
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '定数包标签打印失败，请重试', 'error')
    }
  }

  return {
    submitPackingTask,
    approveTask,
    cancelTask,
    terminateTask,
    recalculateTask,
    viewTaskReservations,
    unpackLabel,
    reworkLabel,
    repackLabel,
    printLabel
  }
}
