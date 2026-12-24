import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  addPurchaseOrderRemark,
  createPurchaseDemand,
  createPurchaseOrder,
  fetchPurchaseDemands,
  fetchPurchaseOrderAttachmentBlob,
  fetchPurchaseOrderAttachments,
  fetchPurchaseOrderDetail,
  fetchPurchaseOptions,
  fetchPurchaseOrders,
  fetchPurchaseSmartReplenishmentAnalysis,
  uploadPurchaseOrderAttachment,
  updatePurchaseDemandAction,
  updatePurchaseOrderAction,
  type PurchaseDemandRow,
  type PurchaseOrderRow,
  type PurchaseOrderAttachment,
  type PurchaseOrderDetail,
  type PurchaseProductOption,
  type PurchaseSmartReplenishmentRow,
  type PurchaseSupplierOption,
  type PurchaseDepartmentOption
} from '../api/purchaseOrders'
import { useNotify } from './useNotify'
import { formatStatusText } from '../utils/chineseDisplay'
import type { SpdStatusChipTone } from '../components/common/SpdStatusChip.vue'

export type PurchaseTab = 'smart' | 'demands' | 'orders' | 'tracking'

interface DemandGroup {
  demandNo: string
  demandSource: string
  demandStatus: string
  urgentLevel: string
  deptName?: string
  createTime: string
  items: PurchaseDemandRow[]
  totalQuantity: number
  totalSuggestedQty: number
  totalAmount: number
  itemCount: number
}

export function usePurchaseManagement() {
  const notify = useNotify()
  const activeTab = ref<PurchaseTab>('demands')
  const rows = ref<PurchaseOrderRow[]>([])
  const demands = ref<PurchaseDemandRow[]>([])
  const appliedDemandStatus = ref('')
  const products = ref<PurchaseProductOption[]>([])
  const suppliers = ref<PurchaseSupplierOption[]>([])
  const departments = ref<PurchaseDepartmentOption[]>([])
  const smartRows = ref<PurchaseSmartReplenishmentRow[]>([])
  const smartPeriods = ref<number[]>([5, 15, 30, 45, 60])
  const smartSelectedPeriod = ref(30)
  const smartAnalysisId = ref<number | null>(null)
  const smartAnalysisNo = ref('')
  const smartDeptCode = ref('')
  const smartTotalFormulaQty = ref(0)
  const smartTotalRecommendedQty = ref(0)
  const showSmartAnalysisDialog = ref(false)
  const smartAnalysisLoading = ref(false)
  const smartAnalysisError = ref('')
  const summary = ref<Record<string, number>>({})
  const loading = ref(false)
  const purchasePagination = reactive({
    demands: { page: 1, size: 20, total: 0 },
    orders: { page: 1, size: 20, total: 0 }
  })
  const showCreateModal = ref(false)
  const showDemandModal = ref(false)
  const demandSubmitting = ref(false)
  const orderSubmitting = ref(false)
  const orderActionPending = ref(false)
  const closeTarget = ref<PurchaseOrderRow | null>(null)
  const closeReason = ref('')
  const detail = ref<PurchaseOrderDetail | null>(null)
  const selectedOrder = ref<PurchaseOrderRow | null>(null)
  const showOrderDetailDialog = ref(false)
  const orderOperationMode = ref<'void' | 'remark' | null>(null)
  const orderOperationText = ref('')
  const showOrderAttachmentDialog = ref(false)
  const orderAttachments = ref<PurchaseOrderAttachment[]>([])
  const orderAttachmentsLoading = ref(false)
  const orderAttachmentPreviewUrl = ref('')
  const orderAttachmentPreviewType = ref('')
  const orderAttachmentPreviewName = ref('')

  const query = reactive({
    orderNo: '',
    supplierName: '',
    status: '',
    keyword: '',
    demandNo: '',
    deptCode: ''
  })
  const tabQueries = reactive<Record<'demands' | 'orders', typeof query>>({
    demands: { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', deptCode: '' },
    orders: { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', deptCode: '' }
  })

  const form = reactive({
    supplierName: '',
    orderSource: 'manual',
    purchaseType: 'regular',
    expectedArrivalDate: '',
    deptId: null as number | null,
    remark: '',
    items: [{ productCode: '', quantity: 1, unit: '', estimatedUnitPrice: 0 }]
  })

  const productSearchQuery = ref('')
  const demandProductSearchQuery = ref('')

  const demandForm = reactive<{
    deptCode: string
    deptName: string
    demandSource: string
    urgentLevel: string
    remark: string
    items: Array<{ productCode: string; quantity: number }>
  }>({
    deptCode: '',
    deptName: '',
    demandSource: '',
    urgentLevel: 'normal',
    remark: '',
    items: []
  })

  const demandGroups = computed<DemandGroup[]>(() => {
    const groups = new Map<string, DemandGroup>()
    for (const row of demands.value) {
      let group = groups.get(row.demandNo)
      if (!group) {
        group = {
          demandNo: row.demandNo,
          demandSource: row.demandSource,
          demandStatus: row.demandStatus,
          urgentLevel: row.urgentLevel,
          deptName: row.deptName,
          createTime: row.createTime,
          items: [],
          totalQuantity: 0,
          totalSuggestedQty: 0,
          totalAmount: Number(row.demandAmount ?? 0),
          itemCount: 0
        }
        groups.set(row.demandNo, group)
      }
      group.items.push(row)
      group.totalQuantity += Number(row.quantity)
      group.totalSuggestedQty += Number(row.suggestedPurchaseQty)
      group.itemCount++
    }
    return Array.from(groups.values())
  })

  const showDemandDetailDialog = ref(false)
  const selectedDemandGroup = ref<DemandGroup | null>(null)

  const tabs: Array<{ key: PurchaseTab; label: string }> = [
    { key: 'smart', label: '智能补货' },
    { key: 'demands', label: '采购需求池' },
    { key: 'orders', label: '采购订单' },
    { key: 'tracking', label: '订单跟踪' }
  ]

  const statusOptions = [
    { value: '', label: '全部' },
    { value: 'draft', label: '草稿' },
    { value: 'pending_review', label: '待审核' },
    { value: 'pending_approval', label: '待审批' },
    { value: 'approved', label: '已审核' },
    { value: 'planned', label: '已转计划' },
    { value: 'ordered', label: '已转订单' },
    { value: 'sent', label: '已发送' },
    { value: 'closed', label: '已关闭' },
    { value: 'voided', label: '已作废' },
    { value: 'rejected', label: '已驳回' }
  ]

  const demandStatusText: Record<string, string> = {
    draft: '草稿',
    pending_review: '待审核',
    approved: '已审核',
    planned: '历史已转计划',
    ordered: '已转订单',
    rejected: '已驳回'
  }

  const orderStatusText: Record<string, string> = {
    draft: '草稿',
    pending_approval: '待审批',
    approved: '已审批',
    sent: '已发送',
    closed: '已关闭',
    voided: '已作废',
    rejected: '已驳回'
  }

  const stats = computed(() => [
    { label: '智能建议', value: smartRows.value.filter((row) => Number(row.recommendedQty) > 0).length },
    { label: '采购需求', value: demandGroups.value.length },
    { label: '采购订单', value: summary.value.totalOrders ?? rows.value.length },
    { label: '订单金额', value: `¥ ${Number(summary.value.totalAmount ?? 0).toFixed(2)}` }
  ])

  const actionQueryLabel = computed(() => {
    if (activeTab.value === 'smart') return '智能分析'
    if (activeTab.value === 'orders') return '订单查询'
    if (activeTab.value === 'tracking') return '刷新跟踪'
    return '查询'
  })

  const demandFilteredProducts = computed(() => filterProducts(products.value, demandProductSearchQuery.value))
  const demandValidItemCount = computed(() => demandForm.items.filter((item) => item.productCode).length)
  const demandEstimatedAmount = computed(() =>
    demandForm.items.reduce((total, item) => {
      const product = productByCode(item.productCode)
      return total + Number(item.quantity || 0) * Number(product?.purchasePrice || 0)
    }, 0)
  )

  function openDemandDetail(group: DemandGroup) {
    selectedDemandGroup.value = group
    showDemandDetailDialog.value = true
  }

  function statusLabel(status: string) {
    return orderStatusText[status] ?? demandStatusText[status] ?? formatStatusText(status)
  }

  /** 状态条语义色调（全站统一状态条组件 SpdStatusChip 的 tone）
   *  已完成 / 已发送 / 已通过 / 已执行 / 已计划 → success
   *  已驳回 / 已作废 → danger
   *  其余（待提交 / 待审批 / 处理中…） → warning */
  function statusTone(status: string): SpdStatusChipTone {
    if (['closed', 'sent', 'approved', 'ordered', 'planned'].includes(status)) return 'success'
    if (['rejected', 'voided'].includes(status)) return 'danger'
    return 'warning'
  }

  function remainingQty(row: PurchaseOrderRow) {
    return Number(row.remainingQuantity ?? Number(row.orderQuantity || 0) - Number(row.receivedQuantity || 0))
  }

  function canCloseOrder(row: PurchaseOrderRow) {
    return ['approved', 'sent'].includes(row.orderStatus) && remainingQty(row) <= 0
  }

  function orderVoidBlockedReason(row: PurchaseOrderRow | null) {
    if (!row) return ''
    if (!['draft', 'pending_approval', 'approved'].includes(row.orderStatus)) {
      return '当前状态不允许作废采购订单'
    }
    if (Number(row.receivedQuantity || 0) > 0) {
      return '已产生收货的采购订单不能作废'
    }
    if (Number(row.blockingReceivingCount || 0) > 0) {
      return '存在待处理收货单，请先处理收货单后再作废'
    }
    return ''
  }

  function canVoidOrder(row: PurchaseOrderRow | null) {
    return !!row && !orderVoidBlockedReason(row)
  }

  function productByCode(code: string) {
    return products.value.find((item) => item.productCode === code)
  }

  function fillProduct(index: number) {
    const product = productByCode(form.items[index].productCode)
    if (!product) return
    form.items[index].unit = product.unit
    form.items[index].estimatedUnitPrice = Number(product.purchasePrice)
  }

  function addItem() {
    form.items.push({ productCode: '', quantity: 1, unit: '', estimatedUnitPrice: 0 })
  }

  function removeItem(index: number) {
    form.items.splice(index, 1)
  }

  function resetOrderForm() {
    const currentDepartment = departments.value.find((department) => Boolean(department.isCurrent))
    form.supplierName = ''
    form.orderSource = 'manual'
    form.purchaseType = 'regular'
    form.expectedArrivalDate = ''
    form.deptId = currentDepartment?.deptId ?? null
    form.remark = ''
    form.items = []
    productSearchQuery.value = ''
  }

  function resetDemandForm() {
    const currentDepartment = departments.value.find((department) => Boolean(department.isCurrent))
    demandForm.deptCode = currentDepartment?.deptCode ?? ''
    demandForm.deptName = currentDepartment?.deptName ?? ''
    demandForm.urgentLevel = 'normal'
    demandForm.remark = ''
    demandForm.items = []
    demandProductSearchQuery.value = ''
  }

  async function loadData() {
    loading.value = true
    try {
      if (products.value.length === 0 || suppliers.value.length === 0) {
        const options = await fetchPurchaseOptions()
        suppliers.value = options.suppliers
        products.value = options.products
        departments.value = options.departments ?? []
        if (showCreateModal.value && form.deptId == null) {
          const currentDepartment = departments.value.find((department) => Boolean(department.isCurrent))
          if (currentDepartment) form.deptId = currentDepartment.deptId
        }
        if (!demandForm.deptCode) {
          const currentDepartment = departments.value.find((department) => Boolean(department.isCurrent))
          if (currentDepartment) {
            demandForm.deptCode = currentDepartment.deptCode
            demandForm.deptName = currentDepartment.deptName
          }
        }
      }
      if (activeTab.value === 'orders') {
        const result = await fetchPurchaseOrders({
          orderNo: query.orderNo,
          demandNo: query.demandNo,
          supplierName: query.supplierName,
          status: query.status,
          keyword: query.keyword,
          page: String(purchasePagination.orders.page),
          size: String(purchasePagination.orders.size)
        })
        rows.value = result.rows
        if (selectedOrder.value) {
          selectedOrder.value = rows.value.find((row) => row.orderNo === selectedOrder.value?.orderNo) ?? null
        }
        purchasePagination.orders.total = result.total
        summary.value = result.summary ?? {}
      } else if (activeTab.value === 'demands') {
        const status = query.status
        const result = await fetchPurchaseDemands({
          demandNo: query.demandNo,
          deptCode: query.deptCode,
          keyword: query.keyword,
          status,
          page: String(purchasePagination.demands.page),
          size: String(purchasePagination.demands.size)
        })
        demands.value = result.rows
        appliedDemandStatus.value = status
        purchasePagination.demands.total = result.total
      }
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      loading.value = false
    }
  }

  async function changePurchasePage(tab: 'demands' | 'orders', page: number) {
    const state = purchasePagination[tab]
    const totalPages = Math.max(Math.ceil(state.total / Math.max(state.size, 1)), 1)
    const nextPage = Math.min(Math.max(page, 1), totalPages)
    if (nextPage === state.page) return
    state.page = nextPage
    await loadData()
  }

  async function selectTab(tab: PurchaseTab) {
    if (activeTab.value === tab) return
    if (activeTab.value === 'demands' || activeTab.value === 'orders') {
      Object.assign(tabQueries[activeTab.value], query)
    }
    activeTab.value = tab
    if (tab === 'demands' || tab === 'orders') {
      Object.assign(query, tabQueries[tab])
    } else {
      Object.assign(query, { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', deptCode: '' })
    }
    await loadData()
  }

  async function changePurchasePageSize(tab: 'demands' | 'orders', size: number) {
    const state = purchasePagination[tab]
    if (state.size === size) return
    state.size = size
    state.page = 1
    await loadData()
  }

  function resetQuery() {
    Object.assign(query, { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', deptCode: '' })
    if (activeTab.value === 'demands' || activeTab.value === 'orders') {
      Object.assign(tabQueries[activeTab.value], query)
    }
  }

  async function submitCreate() {
    if (orderSubmitting.value) return
    orderSubmitting.value = true
    try {
      const items = form.items.filter(item => item.productCode)
      if (!form.supplierName || items.length === 0) {
        notify.warning(!form.supplierName ? '请选择供应商' : '请至少添加一项商品')
        return
      }
      const deptId = form.deptId
      if (!deptId) {
        notify.warning('请选择订单归属部门')
        return
      }
      const result = await createPurchaseOrder({ ...form, deptId, items })
      notify.success([`采购订单已创建：${result.orderNo}`, ...(result.warnings || [])].join('；'))
      showCreateModal.value = false
      activeTab.value = 'orders'
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      orderSubmitting.value = false
    }
  }

  async function submitDemand(continueAfterSave = false) {
    if (demandSubmitting.value) return
    demandSubmitting.value = true
    try {
      if (!demandForm.deptCode) {
        notify.warning('请选择发起科室')
        return
      }
      if (!demandForm.demandSource.trim()) {
        notify.warning('请选择采购来源')
        return
      }
      const validItems = demandForm.items.filter((item) => item.productCode)
      if (validItems.length === 0) {
        notify.warning('请至少添加一条商品明细')
        return
      }
      if (validItems.some((item) => Number(item.quantity) <= 0)) {
        notify.warning('商品采购数量必须大于 0')
        return
      }
      const mergedMap = new Map<string, number>()
      for (const item of validItems) {
        mergedMap.set(item.productCode, (mergedMap.get(item.productCode) || 0) + item.quantity)
      }
      const mergedItems = Array.from(mergedMap.entries()).map(([productCode, quantity]) => ({ productCode, quantity }))
      const result = await createPurchaseDemand({
        deptCode: demandForm.deptCode,
        deptName: demandForm.deptName,
        demandSource: demandForm.demandSource,
        urgentLevel: demandForm.urgentLevel,
        remark: demandForm.remark,
        items: mergedItems
      })
      notify.success([`采购申请已保存，需求编号：${result.demandNo}`, ...(result.warnings || [])].join('；'))
      if (continueAfterSave) {
        resetDemandForm()
      } else {
        showDemandModal.value = false
      }
      activeTab.value = 'demands'
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      demandSubmitting.value = false
    }
  }

  function removeDemandItem(index: number) {
    demandForm.items.splice(index, 1)
  }


  async function runSmartAnalysis() {
    if (smartAnalysisLoading.value || demandSubmitting.value) return
    if (!departments.value.some(department => department.deptCode === smartDeptCode.value)) {
      smartDeptCode.value = departments.value.find(department => Boolean(department.isCurrent))?.deptCode ?? ''
    }
    smartAnalysisLoading.value = true
    smartAnalysisError.value = ''
    showSmartAnalysisDialog.value = true
    smartRows.value = []
    smartAnalysisId.value = null
    smartAnalysisNo.value = ''
    smartTotalFormulaQty.value = 0
    smartTotalRecommendedQty.value = 0
    try {
      const result = await fetchPurchaseSmartReplenishmentAnalysis(smartSelectedPeriod.value)
      smartRows.value = result.rows
      smartPeriods.value = result.periodDays
      smartSelectedPeriod.value = result.selectedPeriodDays
      smartAnalysisId.value = result.analysisId
      smartAnalysisNo.value = result.analysisNo
      smartTotalFormulaQty.value = Number(result.totalFormulaQty || 0)
      smartTotalRecommendedQty.value = Number(result.totalRecommendedQty || 0)
      notify.success(`已完成近${result.selectedPeriodDays}天一级库智能补货分析，分析编号：${result.analysisNo}，建议补货 ${smartTotalRecommendedQty.value}`)
    } catch (error) {
      smartAnalysisError.value = errorMessage(error)
      notify.error(smartAnalysisError.value)
    } finally {
      smartAnalysisLoading.value = false
    }
  }

  function updateSmartRecommendedQty(row: PurchaseSmartReplenishmentRow, event: Event) {
    const input = event.target as HTMLInputElement
    const value = Number(input.value)
    row.recommendedQty = Number.isFinite(value) && value >= 0 ? value : 0
    smartTotalRecommendedQty.value = smartRows.value
      .map((item) => Number(item.recommendedQty || 0))
      .reduce((total, qty) => total + qty, 0)
  }

  async function createDemandFromSmartAnalysis() {
    if (demandSubmitting.value || smartAnalysisLoading.value) return
    const department = departments.value.find(item => item.deptCode === smartDeptCode.value)
    if (!department) {
      notify.warning('请选择授权范围内的发起科室')
      return
    }
    const mergedItems = new Map<string, number>()
    for (const row of smartRows.value) {
      const qty = Number(row.recommendedQty)
      if (qty > 0) {
        mergedItems.set(row.productCode, (mergedItems.get(row.productCode) || 0) + qty)
      }
    }
    const items = Array.from(mergedItems.entries()).map(([productCode, quantity]) => ({
      productCode,
      quantity
    }))
    if (items.length === 0) {
      notify.warning('暂无可生成采购需求的补货建议')
      return
    }
    demandSubmitting.value = true
    try {
      if (smartAnalysisId.value == null) {
        notify.error('智能补货分析编号缺失，请重新分析')
        return
      }
      const result = await createPurchaseDemand({
        analysisId: smartAnalysisId.value,
        deptCode: department.deptCode,
        demandSource: '智能补货分析',
        urgentLevel: 'normal',
        remark: `近${smartSelectedPeriod.value}天一级库实际拣配出库智能分析生成`,
        items,
        analysisAdjustments: smartRows.value.map((row) => ({
          warehouseCode: row.warehouseCode,
          productCode: row.productCode,
          quantity: Number(row.recommendedQty || 0)
        }))
      })
      notify.success([`已根据智能补货分析生成采购需求：${result.demandNo}`, ...(result.warnings || [])].join('；'))
      showSmartAnalysisDialog.value = false
      activeTab.value = 'demands'
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      demandSubmitting.value = false
    }
  }

  async function runOrderAction(row: PurchaseOrderRow, action: string) {
    if (orderActionPending.value) return
    orderActionPending.value = true
    try {
      const result = await updatePurchaseOrderAction(row.orderNo, action, `${statusLabel(row.orderStatus)}→${action}`)
      notify.success(`${row.orderNo} 已更新为 ${statusLabel(result.status)}`)
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      orderActionPending.value = false
    }
  }

  function requestClose(row: PurchaseOrderRow) {
    if (!canCloseOrder(row)) {
      const remaining = remainingQty(row)
      notify.warning(`${row.orderNo} 尚未完成数量履约，剩余 ${remaining} 未收货。请先在"收货验收"完成入库后再关闭。`)
      void openDetail(row)
      return
    }
    closeTarget.value = row
    closeReason.value = '数量履约完成，采购订单关闭'
  }

  async function submitClose() {
    if (!closeTarget.value) return
    try {
      const result = await updatePurchaseOrderAction(closeTarget.value.orderNo, 'close', closeReason.value)
      notify.success(`${closeTarget.value.orderNo} 已更新为 ${statusLabel(result.status)}`)
      closeTarget.value = null
      closeReason.value = ''
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  const pendingDemandActions = reactive(new Set<string>())

  async function showOrdersForDemand(demandNo: string) {
    Object.assign(tabQueries.orders, { demandNo, orderNo: '', supplierName: '', keyword: '', status: '' })
    purchasePagination.orders.page = 1
    if (activeTab.value === 'orders') {
      Object.assign(query, tabQueries.orders)
      await loadData()
    } else {
      await selectTab('orders')
    }
  }

  async function runDemandAction(row: { demandNo: string; demandStatus: string }, action: string) {
    if (pendingDemandActions.has(row.demandNo)) return
    pendingDemandActions.add(row.demandNo)
    try {
      const result = await updatePurchaseDemandAction(row.demandNo, action, `${demandStatusText[row.demandStatus]}→${action}`)
      if (result.orderNos?.length) {
        notify.success(`已生成 ${result.orderNos.length} 张采购订单：${result.orderNos.join('、')}`)
        if (activeTab.value === 'demands') await showOrdersForDemand(row.demandNo)
      } else {
        if (result.status !== row.demandStatus) {
          notify.success(`${row.demandNo} 已更新为 ${demandStatusText[result.status] ?? statusLabel(result.status)}`)
        } else if (action === 'approve') {
          notify.success('本级审批通过，等待下一审批节点')
        }
        await loadData()
      }
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      pendingDemandActions.delete(row.demandNo)
    }
  }

  function selectOrder(row: PurchaseOrderRow) {
    selectedOrder.value = row
  }

  async function openDetail(row: PurchaseOrderRow) {
    try {
      selectOrder(row)
      detail.value = await fetchPurchaseOrderDetail(row.orderNo)
      showOrderDetailDialog.value = true
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  async function openTracking(row: PurchaseOrderRow) {
    try {
      selectOrder(row)
      detail.value = await fetchPurchaseOrderDetail(row.orderNo)
      activeTab.value = 'tracking'
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  async function runSelectedOrderAction(action: 'submit' | 'approve') {
    if (!selectedOrder.value) {
      notify.warning('请先选择一条采购订单')
      return
    }
    await runOrderAction(selectedOrder.value, action)
  }

  function openOrderOperation(mode: 'void' | 'remark') {
    if (!selectedOrder.value) {
      notify.warning('请先选择一条采购订单')
      return
    }
    if (mode === 'void') {
      const blockedReason = orderVoidBlockedReason(selectedOrder.value)
      if (blockedReason) {
        notify.warning(blockedReason)
        return
      }
    }
    orderOperationMode.value = mode
    orderOperationText.value = ''
  }

  async function submitOrderOperation() {
    if (!selectedOrder.value || !orderOperationMode.value) return
    if (!orderOperationText.value.trim()) {
      notify.warning(orderOperationMode.value === 'void' ? '请填写作废原因' : '请填写订单备注')
      return
    }
    try {
      if (orderOperationMode.value === 'void') {
        const result = await updatePurchaseOrderAction(selectedOrder.value.orderNo, 'void', orderOperationText.value.trim())
        notify.success(`${selectedOrder.value.orderNo} 已更新为 ${statusLabel(result.status)}`)
      } else {
        await addPurchaseOrderRemark(selectedOrder.value.orderNo, orderOperationText.value.trim())
        notify.success(`${selectedOrder.value.orderNo} 已添加备注`)
      }
      orderOperationMode.value = null
      orderOperationText.value = ''
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  async function copySelectedOrder() {
    if (!selectedOrder.value) {
      notify.warning('请先选择一条采购订单')
      return
    }
    try {
      const source = await fetchPurchaseOrderDetail(selectedOrder.value.orderNo)
      resetOrderForm()
      form.supplierName = source.order.supplierName
      form.orderSource = source.order.orderSource || '复制订单'
      form.expectedArrivalDate = source.order.expectedArrivalDate || ''
      if (source.order.deptId != null
          && departments.value.some((department) => department.deptId === source.order.deptId)) {
        form.deptId = source.order.deptId
      }
      form.items = source.items.map((item) => ({
        productCode: item.productCode,
        quantity: Number(item.quantity),
        unit: item.unit,
        estimatedUnitPrice: Number(item.estimatedUnitPrice)
      }))
      if (form.items.length === 0) addItem()
      showCreateModal.value = true
      notify.success(`已复制 ${source.order.orderNo}，保存后生成新订单`)
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  async function loadOrderAttachments() {
    if (!selectedOrder.value) return
    orderAttachmentsLoading.value = true
    try {
      orderAttachments.value = await fetchPurchaseOrderAttachments(selectedOrder.value.orderNo)
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      orderAttachmentsLoading.value = false
    }
  }

  async function openOrderAttachments() {
    if (!selectedOrder.value) {
      notify.warning('请先选择一条采购订单')
      return
    }
    closeOrderAttachmentPreview()
    showOrderAttachmentDialog.value = true
    await loadOrderAttachments()
  }

  async function uploadSelectedOrderAttachment(file: File) {
    if (!selectedOrder.value) {
      notify.warning('请先选择一条采购订单')
      return
    }
    try {
      await uploadPurchaseOrderAttachment(selectedOrder.value.orderNo, file)
      notify.success(`${selectedOrder.value.orderNo} 附件上传成功`)
      if (showOrderAttachmentDialog.value) await loadOrderAttachments()
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  async function previewOrderAttachment(attachment: PurchaseOrderAttachment) {
    try {
      const { blob, contentType } = await fetchPurchaseOrderAttachmentBlob(attachment.id)
      closeOrderAttachmentPreview()
      orderAttachmentPreviewUrl.value = URL.createObjectURL(blob)
      orderAttachmentPreviewType.value = contentType
      orderAttachmentPreviewName.value = attachment.fileName
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  function closeOrderAttachmentPreview() {
    if (orderAttachmentPreviewUrl.value) URL.revokeObjectURL(orderAttachmentPreviewUrl.value)
    orderAttachmentPreviewUrl.value = ''
    orderAttachmentPreviewType.value = ''
    orderAttachmentPreviewName.value = ''
  }

  function closeOrderAttachmentDialog() {
    closeOrderAttachmentPreview()
    showOrderAttachmentDialog.value = false
  }

  function handleEscape(event: KeyboardEvent) {
    if (event.key !== 'Escape') return
    if (showDemandModal.value) {
      showDemandModal.value = false
      return
    }
    if (showCreateModal.value) showCreateModal.value = false
  }

  onMounted(() => {
    window.addEventListener('keydown', handleEscape)
    void loadData()
  })
  onBeforeUnmount(() => window.removeEventListener('keydown', handleEscape))

  return {
    activeTab,
    rows,
    demands,
    smartRows,
    smartPeriods,
    smartSelectedPeriod,
    smartAnalysisId,
    smartAnalysisNo,
    smartDeptCode,
    smartTotalFormulaQty,
    smartTotalRecommendedQty,
    showSmartAnalysisDialog,
    smartAnalysisLoading,
    smartAnalysisError,
    products,
    suppliers,
    departments,
    summary,
    loading,
    /** 兼容性占位：消息已统一走 ElMessage 弹层。保留字段避免破坏外部解构。 */
    message: ref(''),
    purchasePagination,
    showCreateModal,
    showDemandModal,
    demandSubmitting,
    orderSubmitting,
    orderActionPending,
    closeTarget,
    closeReason,
    detail,
    selectedOrder,
    showOrderDetailDialog,
    orderOperationMode,
    orderOperationText,
    showOrderAttachmentDialog,
    orderAttachments,
    orderAttachmentsLoading,
    orderAttachmentPreviewUrl,
    orderAttachmentPreviewType,
    orderAttachmentPreviewName,
    query,
    form,
    productSearchQuery,
    demandProductSearchQuery,
    demandForm,
    demandGroups,
    appliedDemandStatus,
    showDemandDetailDialog,
    selectedDemandGroup,
    tabs,
    statusOptions,
    stats,
    actionQueryLabel,
    demandFilteredProducts,
    demandValidItemCount,
    demandEstimatedAmount,
    productByCode,
    openDemandDetail,
    statusLabel,
    statusTone,
    remainingQty,
    canCloseOrder,
    orderVoidBlockedReason,
    canVoidOrder,
    fillProduct,
    removeItem,
    resetOrderForm,
    resetDemandForm,
    loadData,
    selectTab,
    changePurchasePage,
    changePurchasePageSize,
    resetQuery,
    submitCreate,
    submitDemand,
    removeDemandItem,
    runSmartAnalysis,
    updateSmartRecommendedQty,
    createDemandFromSmartAnalysis,
    runOrderAction,
    requestClose,
    submitClose,
    runDemandAction,
    pendingDemandActions,
    showOrdersForDemand,
    openDetail,
    openTracking,
    selectOrder,
    runSelectedOrderAction,
    openOrderOperation,
    submitOrderOperation,
    copySelectedOrder,
    openOrderAttachments,
    uploadSelectedOrderAttachment,
    previewOrderAttachment,
    closeOrderAttachmentDialog,
    notify
  }
}

function filterProducts(products: PurchaseProductOption[], query: string) {
  const normalized = query.trim().toLowerCase()
  if (!normalized) return products
  return products.filter(
    (product) =>
      product.productCode.toLowerCase().includes(normalized) ||
      product.productName.toLowerCase().includes(normalized) ||
      (product.specModel && product.specModel.toLowerCase().includes(normalized))
  )
}

function errorMessage(error: unknown) {
  const data = (error as { response?: { data?: { message?: string } } }).response?.data
  return data?.message || (error instanceof Error ? error.message : '操作失败')
}
