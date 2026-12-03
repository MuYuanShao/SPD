import { h, type Ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import {
  cancelPackingTask,
  confirmPackingTask,
  createPackingTask,
  fetchPackingTaskReservations,
  printPackageLabel,
  recalculatePackingTask,
  terminatePackingTask,
  unpackPackageLabel,
  type PackageLabelRow,
  type PackingTemplateVersion,
  type PackingTaskRow
} from '../api/quotaPackages'
import { printQuotaLabel } from '../utils/zebraBrowserPrint'
import { useAuthStore } from '../stores/auth'

type PackingTaskForm = {
  templateCode: string
  warehouseName: string
  packageCount: number
  remark: string
}

/**
 * 二次确认请求。
 * ---------------------------------------------------------------------
 * 【为什么不用 ElMessageBox.confirm】
 *   本项目里 `ElMessageBox` 被 `styles/components/modal.css` 覆写后
 *   `.el-overlay-message-box` 退化成 `position: static; display: block`，
 *   弹窗被挤到视口左上角（实测 dCenterX = -160px / dCenterY = -329px），
 *   既不居中也不可用。
 *   因此所有实质操作（终止 / 确认 / 取消 …）统一改走调用方提供的
 *   `requestConfirm` —— 调用方用它打开全站标准弹窗 BaseConfirmModal，
 *   复用 BaseModal 的绝对居中外壳。
 */
export interface ConfirmRequest {
  title: string
  description: string
  confirmText?: string
  cancelText?: string
  tone?: 'danger' | 'warning' | 'primary' | 'info'
}

/**
 * 打开标准确认弹窗并等待用户选择。
 * 返回 true = 用户点了「确定」，false = 取消 / 关闭。
 */
export type RequestConfirm = (request: ConfirmRequest) => Promise<boolean>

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
  /**
   * 二次确认入口（必填）。
   * 调用方负责打开全站标准确认弹窗（BaseConfirmModal）。
   */
  requestConfirm: RequestConfirm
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
          if (!await options.requestConfirm({
            title: '打包模板已更新',
            description: `原模板\n${describeTemplate(template)}\n\n最新模板\n${describeTemplate(latest)}`,
            confirmText: '确认使用新版本',
            cancelText: '返回',
            tone: 'warning'
          })) return
          template = latest
          options.onTemplateConfirmed(latest)
          result = await createPackingTask({ ...draft, expectedTemplateId: template.templateId })
          continue
        }
        if (!result.requiresConfirmation) throw new Error('未创建打包任务，请重试')
        const packable = result.packablePackageCount ?? 0
        const accepted = await options.requestConfirm({
          title: '散货库存不足',
          description: `申请 ${result.requestedPackageCount} 包，当前仅可创建 ${packable} 包，缺口 ${result.shortagePackageCount ?? 0} 包（可用散货 ${result.availableLooseQty ?? 0}）。是否按当前库存创建？`,
          confirmText: '确认部分创建',
          cancelText: '返回',
          tone: 'warning'
        })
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

  /**
   * 确认打包任务。
   * ---------------------------------------------------------------------
   * 【防误触】确认是实质性写操作（生成待打印标签、锁定预占），
   * 必须先弹二次确认，用户点「确定」才真正调用后端。
   */
  async function approveTask(row: PackingTaskRow) {
    if (!await options.requestConfirm({
      title: '确认打包任务',
      description: `确认打包任务 ${row.taskNo}？\n确认后将生成待打印标签并锁定预占散货。`,
      confirmText: '确认打包',
      cancelText: '返回',
      tone: 'primary'
    })) return
    const result = await confirmPackingTask(row.taskNo)
    setResult(`${result.taskNo} 已确认，生成待打印标签 ${result.labels.join('、')}`)
    await options.showGeneratedLabels?.(result.labels)
    await options.reload()
  }

  async function cancelTask(row: PackingTaskRow) {
    if (!await options.requestConfirm({
      title: '取消打包任务',
      description: `确认取消打包任务 ${row.taskNo} 并释放预占散货？`,
      confirmText: '确认取消',
      cancelText: '返回',
      tone: 'danger'
    })) return
    const result = await cancelPackingTask(row.taskNo, '页面取消打包任务')
    setResult(`${result.taskNo} 已取消，预占散货已释放`)
    options.selectedTaskNo.value = ''
    options.taskReservations.value = []
    await options.reload()
  }

  /**
   * 终止打包任务。
   * ---------------------------------------------------------------------
   * 【防误触 + 居中】终止是终态操作（退回散货、不可继续流转），
   * 必须先弹二次确认。原实现走 `ElMessageBox.confirm`，
   * 而该弹窗在本项目里定位失效（被挤到视口左上角，不居中），
   * 现统一改走调用方的标准确认弹窗（BaseConfirmModal → BaseModal 外壳）。
   */
  async function terminateTask(row: PackingTaskRow) {
    if (!await options.requestConfirm({
      title: '终止打包任务',
      description: `确认终止打包任务 ${row.taskNo}？\n仅未进入配送、签收、消耗或结算的标签可回退，退回后散货将重新可打包。`,
      confirmText: '确认终止',
      cancelText: '返回',
      tone: 'danger'
    })) return
    const result = await terminatePackingTask(row.taskNo, '页面终止打包任务并退回散货库存')
    setResult(`${result.taskNo} 已终止，退回散货 ${result.restoredLooseQty}`)
    options.selectedTaskNo.value = ''
    options.taskReservations.value = []
    await options.reload()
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

  /**
   * 【T2】重算：只做「重算」这一件事，**不再顺带弹出预占明细弹窗**。
   *
   * 原因：
   *   * 原实现里 `recalculateTask` 末尾调用了 `viewTaskReservations(row)`，
   *     于是「重算」与「预占明细」两个按钮打开**同一个弹窗**，
   *     同一份数据有两个入口，属于重复入口。
   *   * 现在职责拆清：
   *     - 「重算」＝ 服务端重算预占（写操作），只刷新列表 + 就地提示结果；
   *     - 「预占明细」＝ 唯一的查看入口，打开**一个**弹窗直接展示预占明细。
   *   全站因此只剩一个预占明细弹窗，不存在弹窗套弹窗。
   */
  async function recalculateTask(row: PackingTaskRow) {
    try {
      const result = await recalculatePackingTask(row.taskNo)
      setResult(`${result.taskNo} 已重算，预占散货 ${result.reservedLooseQty}`)
    } catch (error: any) {
      setResult(error?.response?.data?.message || error?.message || '重算失败，请重试', 'error')
      return
    }
    await options.reload()
  }

  async function unpackLabel(row: PackageLabelRow) {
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

  async function printLabel(row: PackageLabelRow) {
    try {
      const operator = auth.currentUser?.realName?.trim() || auth.username
      const printerName = await printQuotaLabel(row, operator)
      const result = await printPackageLabel(row.labelNo)
      setResult(`${result.labelNo} 已发送至${printerName}，打印次数 ${result.printCount}`)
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
    printLabel
  }
}
