import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  addPurchaseOrderRemark,
  createPurchaseDemand,
  createPurchaseOrder,
  createPurchasePlansFromDemands,
  fetchPurchaseDemands,
  fetchPurchaseOrderAttachmentBlob,
  fetchPurchaseOrderAttachments,
  fetchPurchaseOrderDetail,
  fetchPurchaseOptions,
  fetchPurchaseOrders,
  fetchPurchasePlans,
  fetchPurchaseSmartReplenishmentAnalysis,
  uploadPurchaseOrderAttachment,
  updatePurchaseDemandAction,
  updatePurchaseOrderAction,
  updatePurchasePlanAction,
  type PurchaseDemandRow,
  type PurchaseOrderRow,
  type PurchaseOrderAttachment,
  type PurchaseOrderDetail,
  type PurchasePlanRow,
  type PurchaseProductOption,
  type PurchaseSmartReplenishmentRow,
  type PurchaseSupplierOption,
  type PurchaseDepartmentOption
} from '../api/purchaseOrders'
import { useNotify } from './useNotify'
import { formatStatusText } from '../utils/chineseDisplay'
import type { SpdStatusChipTone } from '../components/common/SpdStatusChip.vue'

export type PurchaseTab = 'smart' | 'demands' | 'plans' | 'orders' | 'tracking'

/**
 * 「跟踪订单」下拉的候选拉取页大小。
 * 订单跟踪页不展示订单列表，只用它给下拉提供候选，
 * 因此一次性取较大页，避免用户在下拉里找不到实际存在的订单。
 */
const TRACKING_CANDIDATE_PAGE_SIZE = '200'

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
  const plans = ref<PurchasePlanRow[]>([])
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
    plans: { page: 1, size: 20, total: 0 },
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
  /**
   * 【采购订单多选】用户诉求：「采购管理中的采购订单，全选功能加上」。
   *
   * 之前只有 `selectedOrder`（单选当前操作对象），
   * 表格里的勾选框是互斥的，无法「全选 + 批量发送」。
   * 现在改成多选集合：
   *   - `selectedOrder` 仍然保留：它是「当前操作对象」，
   *     被「发送 / 更多」等工具条按钮使用，也用于打开订单跟踪；
   *   - `selectedOrderNos` 是**多选集合**，表头复选框据此判断全选 / 半选。
   *
   * 勾选任意一行时同步把 `selectedOrder` 指向该行，
   * 保证工具条按钮始终有明确的操作对象。
   */
  const selectedOrderNos = ref<string[]>([])
  const showOrderDetailDialog = ref(false)
  const orderOperationMode = ref<'void' | 'remark' | null>(null)
  const orderOperationText = ref('')
  const showOrderAttachmentDialog = ref(false)
  const orderAttachments = ref<PurchaseOrderAttachment[]>([])
  const orderAttachmentsLoading = ref(false)
  const orderAttachmentPreviewUrl = ref('')
  const orderAttachmentPreviewType = ref('')
  const orderAttachmentPreviewName = ref('')
  /** 「新增采购」弹窗内的业务场景选择：医院目录 / 科室目录 / 自由录入。 */
  const demandEntryMode = ref<'hospital' | 'department' | 'manual'>('hospital')
  /** 采购计划行操作（审核 / 驳回 / 转订单）的确认弹窗。 */
  const planActionTarget = ref<PurchasePlanRow | null>(null)
  const planActionName = ref<'approve' | 'reject' | 'execute'>('approve')
  const planActionText = ref('')
  const planActionPending = ref(false)

  const query = reactive({
    orderNo: '',
    supplierName: '',
    status: '',
    keyword: '',
    demandNo: '',
    planNo: '',
    deptCode: ''
  })
  const tabQueries = reactive<Record<'demands' | 'plans' | 'orders', typeof query>>({
    demands: { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', planNo: '', deptCode: '' },
    plans: { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', planNo: '', deptCode: '' },
    orders: { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', planNo: '', deptCode: '' }
  })

  const form = reactive({
    supplierName: '',
    orderSource: 'manual',
    purchaseType: 'regular',
    expectedArrivalDate: '',
    remark: '',
    items: [{ productCode: '', quantity: 1, unit: '', estimatedUnitPrice: 0 }]
  })

  const productSearchQuery = ref('')
  const demandProductSearchQuery = ref('')

  const demandForm = reactive({
    deptCode: '',
    deptName: '',
    demandSource: '临时采购',
    urgentLevel: 'normal',
    remark: '',
    items: [{ productCode: '', quantity: 1 }]
  })

  const planForm = reactive({
    supplierName: '',
    remark: '由已审核采购需求生成'
  })
  const selectedDemandNos = ref<string[]>([])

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
    { key: 'plans', label: '采购计划' },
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
    { value: 'executed', label: '已转订单' },
    { value: 'sent', label: '已发送' },
    { value: 'closed', label: '已关闭' },
    { value: 'voided', label: '已作废' },
    { value: 'rejected', label: '已驳回' }
  ]

  const demandStatusText: Record<string, string> = {
    draft: '草稿',
    pending_review: '待审核',
    approved: '已审核',
    planned: '已转计划',
    rejected: '已驳回'
  }

  const planStatusText: Record<string, string> = {
    draft: '草稿',
    approved: '已审核',
    executed: '已转订单',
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
    { label: '采购计划', value: plans.value.length },
    { label: '采购订单', value: summary.value.totalOrders ?? rows.value.length },
    { label: '订单金额', value: `¥ ${Number(summary.value.totalAmount ?? 0).toFixed(2)}` }
  ])

  const actionQueryLabel = computed(() => {
    if (activeTab.value === 'smart') return '智能分析'
    if (activeTab.value === 'plans') return '计划查询'
    if (activeTab.value === 'orders') return '订单查询'
    return '查询'
  })

  const filteredProducts = computed(() => filterProducts(products.value, productSearchQuery.value))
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
    return orderStatusText[status] ?? demandStatusText[status] ?? planStatusText[status] ?? formatStatusText(status)
  }

  /** 状态条语义色调（全站统一状态条组件 SpdStatusChip 的 tone）
   *  已完成 / 已发送 / 已通过 / 已执行 / 已计划 → success
   *  已驳回 / 已作废 → danger
   *  其余（待提交 / 待审批 / 处理中…） → warning */
  function statusTone(status: string): SpdStatusChipTone {
    if (['closed', 'sent', 'approved', 'executed', 'planned'].includes(status)) return 'success'
    if (['rejected', 'voided'].includes(status)) return 'danger'
    return 'warning'
  }

  function remainingQty(row: PurchaseOrderRow) {
    return Number(row.remainingQuantity ?? Number(row.orderQuantity || 0) - Number(row.receivedQuantity || 0))
  }

  function canCloseOrder(row: PurchaseOrderRow) {
    return ['approved', 'sent'].includes(row.orderStatus) && remainingQty(row) <= 0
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
    if (form.items.length > 1) form.items.splice(index, 1)
  }

  function resetOrderForm() {
    form.supplierName = ''
    form.orderSource = 'manual'
    form.purchaseType = 'regular'
    form.expectedArrivalDate = ''
    form.remark = ''
    form.items = [{ productCode: '', quantity: 1, unit: '', estimatedUnitPrice: 0 }]
    productSearchQuery.value = ''
  }

  function resetDemandForm() {
    const currentDepartment = departments.value.find((department) => Boolean(department.isCurrent))
    demandForm.deptCode = currentDepartment?.deptCode ?? ''
    demandForm.deptName = currentDepartment?.deptName ?? ''
    demandForm.demandSource = '临时采购'
    demandForm.urgentLevel = 'normal'
    demandForm.remark = ''
    demandForm.items = [{ productCode: '', quantity: 1 }]
    demandProductSearchQuery.value = ''
    demandEntryMode.value = 'hospital'
  }

  async function loadData() {
    loading.value = true
    try {
      if (products.value.length === 0 || suppliers.value.length === 0) {
        const options = await fetchPurchaseOptions()
        suppliers.value = options.suppliers
        products.value = options.products
        departments.value = options.departments ?? []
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
        // 列表刷新后，已勾选但已不在结果里的订单要剔除，
        // 否则「发送」会对查不到的订单发请求。
        if (selectedOrderNos.value.length) {
          const visible = new Set(rows.value.map((row) => row.orderNo))
          selectedOrderNos.value = selectedOrderNos.value.filter((no) => visible.has(no))
        }
        purchasePagination.orders.total = result.total
        summary.value = result.summary ?? {}
      } else if (activeTab.value === 'demands') {
        const result = await fetchPurchaseDemands({
          demandNo: query.demandNo,
          deptCode: query.deptCode,
          keyword: query.keyword,
          status: query.status,
          page: String(purchasePagination.demands.page),
          size: String(purchasePagination.demands.size)
        })
        demands.value = result.rows
        purchasePagination.demands.total = result.total
        selectedDemandNos.value = selectedDemandNos.value.filter((no) =>
          demandGroups.value.some((group) => group.demandNo === no && group.demandStatus === 'approved')
        )
      } else if (activeTab.value === 'plans') {
        const result = await fetchPurchasePlans({
          planNo: query.planNo,
          supplierName: query.supplierName,
          keyword: query.keyword,
          status: query.status,
          page: String(purchasePagination.plans.page),
          size: String(purchasePagination.plans.size)
        })
        plans.value = result.rows
        purchasePagination.plans.total = result.total
      } else if (activeTab.value === 'tracking') {
        /* 【订单跟踪页签】候选订单列表
         * -------------------------------------------------------------------
         * 「跟踪订单」下拉的候选项来自 rows（见 trackingOrderOptions），
         * 而 rows 此前只在「采购订单」页签加载 —— 直接切到「订单跟踪」页签时
         * rows 为空，下拉会一个选项都没有，页面等于不可用。
         * 这里按当前状态筛选拉一次订单，作为下拉候选。 */
        await loadTrackingCandidates()
      }
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      loading.value = false
    }
  }

  async function changePurchasePage(tab: 'demands' | 'plans' | 'orders', page: number) {
    const state = purchasePagination[tab]
    const totalPages = Math.max(Math.ceil(state.total / Math.max(state.size, 1)), 1)
    const nextPage = Math.min(Math.max(page, 1), totalPages)
    if (nextPage === state.page) return
    state.page = nextPage
    await loadData()
  }

  async function selectTab(tab: PurchaseTab) {
    if (activeTab.value === tab) return
    if (activeTab.value === 'demands' || activeTab.value === 'plans' || activeTab.value === 'orders') {
      Object.assign(tabQueries[activeTab.value], query)
    }
    activeTab.value = tab
    if (tab === 'demands' || tab === 'plans' || tab === 'orders') {
      Object.assign(query, tabQueries[tab])
    } else {
      Object.assign(query, { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', planNo: '', deptCode: '' })
    }
    await loadData()
  }

  async function changePurchasePageSize(tab: 'demands' | 'plans' | 'orders', size: number) {
    const state = purchasePagination[tab]
    if (state.size === size) return
    state.size = size
    state.page = 1
    await loadData()
  }

  function resetQuery() {
    Object.assign(query, { orderNo: '', supplierName: '', status: '', keyword: '', demandNo: '', planNo: '', deptCode: '' })
    if (activeTab.value === 'demands' || activeTab.value === 'plans' || activeTab.value === 'orders') {
      Object.assign(tabQueries[activeTab.value], query)
    }
  }

  async function submitCreate() {
    if (orderSubmitting.value) return
    orderSubmitting.value = true
    try {
      const result = await createPurchaseOrder(form)
      notify.success(`采购订单已创建：${result.orderNo}`)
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
        notify.warning('请填写采购来源')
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
      notify.success(`采购申请已保存，需求编号：${result.demandNo}`)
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

  function addDemandItem() {
    const lastItem = demandForm.items[demandForm.items.length - 1]
    if (lastItem.productCode) {
      const existing = demandForm.items.find(
        (item, index) => index !== demandForm.items.length - 1 && item.productCode === lastItem.productCode
      )
      if (existing) {
        existing.quantity += lastItem.quantity
        demandForm.items.pop()
      }
    }
    demandForm.items.push({ productCode: '', quantity: 1 })
  }

  function removeDemandItem(index: number) {
    demandForm.items.splice(index, 1)
  }

  async function generatePlans() {
    try {
      if (selectedDemandNos.value.length === 0) {
        notify.warning('请选择需要转计划的已审核需求')
        return
      }
      const result = await createPurchasePlansFromDemands({
        demandNos: selectedDemandNos.value,
        remark: planForm.remark
      })
      notify.success(`已根据审核通过需求生成 ${result.createdPlans} 条采购计划`)
      selectedDemandNos.value = []
      activeTab.value = 'plans'
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    }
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

  /**
   * 更新某行的「建议采购」数量。
   *
   * 控件已标准化为 Element Plus 的 el-input-number，
   * 因此这里接收的是组件的数值载荷（number | undefined），
   * 不再解析原生 input 的 Event。
   */
  function updateSmartRecommendedQty(row: PurchaseSmartReplenishmentRow, value: number | undefined) {
    const qty = Number(value)
    row.recommendedQty = Number.isFinite(qty) && qty > 0 ? Math.floor(qty) : 0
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
      notify.success(`已根据智能补货分析生成采购需求：${result.demandNo}`)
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

  async function runDemandAction(row: { demandNo: string; demandStatus: string }, action: string) {
    try {
      const result = await updatePurchaseDemandAction(row.demandNo, action, `${statusLabel(row.demandStatus)}→${action}`)
      notify.success(`${row.demandNo} 已更新为 ${statusLabel(result.status)}`)
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  async function runPlanAction(row: PurchasePlanRow, action: string) {
    try {
      const result = await updatePurchasePlanAction(row.planNo, action, `${statusLabel(row.planStatus)}→${action}`)
      notify.success(
        result.orderNos?.length
          ? `${row.planNo} 已生成 ${result.orderNos.length} 张采购订单：${result.orderNos.join('、')}`
          : `${row.planNo} 已更新为 ${statusLabel(result.status)}`
      )
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  /** 打开「计划审核 / 驳回 / 转订单」确认弹窗（计划行操作统一走标准弹窗）。 */
  function openPlanAction(row: PurchasePlanRow, action: 'approve' | 'reject' | 'execute') {
    planActionTarget.value = row
    planActionName.value = action
    planActionText.value = action === 'execute' ? '确认按明细配送商生成采购订单' : ''
  }

  function closePlanAction() {
    planActionTarget.value = null
    planActionText.value = ''
  }

  async function submitPlanAction() {
    const row = planActionTarget.value
    if (!row || planActionPending.value) return
    planActionPending.value = true
    try {
      const result = await updatePurchasePlanAction(row.planNo, planActionName.value, planActionText.value.trim())
      notify.success(
        result.orderNos?.length
          ? `${row.planNo} 已生成 ${result.orderNos.length} 张采购订单：${result.orderNos.join('、')}`
          : `${row.planNo} 已更新为 ${statusLabel(result.status)}`
      )
      closePlanAction()
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      planActionPending.value = false
    }
  }

  function selectOrder(row: PurchaseOrderRow) {
    selectedOrder.value = row
  }

  /* ============================================================
   * 采购订单多选
   * ------------------------------------------------------------
   * 用户诉求：「采购管理中的采购订单，全选功能加上」。
   * 行内复选框可独立勾选，表头复选框一键全选 / 取消全选。
   * ============================================================ */

  /** 勾选 / 取消勾选某一行；勾上时同时把它设为「当前操作对象」。 */
  function toggleOrderSelection(row: PurchaseOrderRow, checked: boolean) {
    const index = selectedOrderNos.value.indexOf(row.orderNo)
    if (checked && index === -1) selectedOrderNos.value = [...selectedOrderNos.value, row.orderNo]
    if (!checked && index !== -1) {
      selectedOrderNos.value = selectedOrderNos.value.filter((no) => no !== row.orderNo)
      // 取消的正好是当前操作对象 → 把当前对象让给仍被勾选的其它订单
      if (selectedOrder.value?.orderNo === row.orderNo) {
        const remain = rows.value.find((item) => selectedOrderNos.value.includes(item.orderNo))
        selectedOrder.value = remain ?? null
      }
    }
    if (checked) selectedOrder.value = row
  }

  /** 表头复选框：全选 / 取消全选当前页的全部订单。 */
  function toggleSelectAllOrders(checked: boolean) {
    if (checked) {
      const all = rows.value.map((row) => row.orderNo).filter(Boolean)
      selectedOrderNos.value = Array.from(new Set([...selectedOrderNos.value, ...all]))
      // 当前操作对象：优先取本勾选的订单
      const first = rows.value.find((row) => selectedOrderNos.value.includes(row.orderNo))
      if (first) selectedOrder.value = first
    } else {
      // 只清掉当前页的勾选，保留跨页选中的其它订单
      const pageNos = new Set(rows.value.map((row) => row.orderNo))
      selectedOrderNos.value = selectedOrderNos.value.filter((no) => !pageNos.has(no))
      if (selectedOrder.value && pageNos.has(selectedOrder.value.orderNo)) {
        selectedOrder.value =
          rows.value.find((item) => selectedOrderNos.value.includes(item.orderNo)) ?? null
      }
    }
  }

  /** 表头复选框状态：当前页是否全选 / 半选。 */
  const orderPageSelectableNos = computed(() => rows.value.map((row) => row.orderNo).filter(Boolean))
  const allOrdersSelected = computed(
    () =>
      orderPageSelectableNos.value.length > 0 &&
      orderPageSelectableNos.value.every((no) => selectedOrderNos.value.includes(no))
  )
  const someOrdersSelected = computed(
    () =>
      !allOrdersSelected.value &&
      orderPageSelectableNos.value.some((no) => selectedOrderNos.value.includes(no))
  )
  /** 已勾选但不在当前页的订单（跨页多选，发送时一并处理）。 */
  const selectedOrderCount = computed(() => selectedOrderNos.value.length)

  /**
   * 「发送」= 批量发送所有勾选的订单。
   * 只对「已审批」订单有意义；不可发送的订单会被跳过并提示。
   */
  async function sendSelectedOrders() {
    const targets = rows.value.filter((row) => selectedOrderNos.value.includes(row.orderNo))
    if (!targets.length) {
      notify.warning('请先勾选要发送的采购订单')
      return
    }
    const sendable = targets.filter((row) => row.orderStatus === 'approved')
    if (!sendable.length) {
      notify.warning('勾选的订单中没有「已审批」状态的订单，无法发送')
      return
    }
    orderActionPending.value = true
    try {
      let done = 0
      for (const row of sendable) {
        await updatePurchaseOrderAction(row.orderNo, 'send', `${statusLabel(row.orderStatus)}→send`)
        done += 1
      }
      const skipped = targets.length - sendable.length
      notify.success(
        skipped
          ? `已发送 ${done} 张订单，${skipped} 张因状态不可发送已跳过`
          : `已发送 ${done} 张订单`
      )
      await loadData()
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      orderActionPending.value = false
    }
  }

  /**
   * 「查看」= 直接进入订单跟踪页（不再弹旧明细弹窗）。
   * 订单跟踪是采购订单的唯一详情入口，弹窗与跟踪页内容重复。
   */
  async function openDetail(row: PurchaseOrderRow) {
    await openTracking(row)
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

  /** 订单跟踪页顶部下拉：切换到另一张订单的跟踪视图。 */
  async function switchTrackingOrder(orderNo: string) {
    const row = rows.value.find((item) => item.orderNo === orderNo)
    if (!row) {
      notify.warning('未找到该订单，请刷新后重试')
      return
    }
    await openTracking(row)
  }

  /**
   * 「刷新跟踪」= 重新拉取当前跟踪订单的明细与履约轨迹。
   * 之前跟踪页没有这个按钮，只能靠切页签重进，运维看不到最新履约进度。
   */
  const trackingLoading = ref(false)

  async function reloadTracking() {
    const orderNo = selectedOrder.value?.orderNo
    if (!orderNo) {
      notify.warning('请先选择要跟踪的采购订单')
      return
    }
    trackingLoading.value = true
    try {
      detail.value = await fetchPurchaseOrderDetail(orderNo)
      notify.success('订单跟踪已刷新')
    } catch (error) {
      notify.error(errorMessage(error))
    } finally {
      trackingLoading.value = false
    }
  }

  /**
   * 拉取「跟踪订单」下拉的候选订单。
   *
   * 【与「采购订单」列表的差别】
   *   订单跟踪页的候选来自**全部**订单（受状态筛选约束），
   *   不是当前页的 20 条，因此这里固定取较大的页大小并翻页拉全量，
   *   避免用户在下拉里翻不到实际存在的订单。
   */
  async function loadTrackingCandidates() {
    const result = await fetchPurchaseOrders({
      status: query.status,
      page: '1',
      size: TRACKING_CANDIDATE_PAGE_SIZE
    })
    rows.value = result.rows
  }

  /**
   * 订单跟踪页的「查询」= 按当前状态筛选重新拉候选订单，并刷新已选订单的明细。
   *
   * 【与「刷新跟踪」的区别】
   *   刷新跟踪：只重新拉当前订单的明细与轨迹（订单没变）；
   *   查询：状态筛选变了 → 候选订单集合变了 → 必须重拉候选，
   *         并且当前跟踪的订单可能已不在候选里，这时要清掉明细，
   *         否则筛选栏与下方列表显示的是两套内容。
   */
  async function submitTrackingQuery() {
    const currentOrderNo = selectedOrder.value?.orderNo
    try {
      await loadTrackingCandidates()
    } catch (error) {
      notify.error(errorMessage(error))
      return
    }
    if (!currentOrderNo) return
    const stillVisible = rows.value.some((row) => row.orderNo === currentOrderNo)
    if (!stillVisible) {
      detail.value = null
      selectedOrder.value = null
      notify.warning('当前跟踪的订单不在筛选结果中，已清空明细')
      return
    }
    await reloadTracking()
  }

  /**
   * 订单跟踪页的「重置」= 清空状态筛选，并清掉当前跟踪对象。
   *
   * 【为什么不能直接用通用的 resetQuery】
   *   通用 resetQuery 只清筛选字段，不会清掉已打开的订单详情，
   *   于是「重置」后筛选栏空空如也、下方却还挂着上一张订单的明细，
   *   两边状态对不上。订单跟踪页必须把「选中订单 + 明细」一起清掉。
   */
  function resetTrackingQuery() {
    query.status = ''
    detail.value = null
    selectedOrder.value = null
  }

  /**
   * 订单跟踪页的「状态」筛选下拉：只保留具体状态（去掉「全部」）。
   * 状态筛选直接约束「跟踪订单」下拉的候选，
   * 所以这里不重复提供「全部」——空值由「重置」按钮恢复。
   */
  const trackingStatusOptions = computed(() =>
    statusOptions.filter((item) => item.value !== '')
  )

  /** 跟踪订单下拉的可选项：受状态筛选约束。 */
  const trackingOrderOptions = computed(() =>
    rows.value
      .filter((row) => row.orderNo)
      .filter((row) => !query.status || row.orderStatus === query.status)
      .map((row) => ({ orderNo: row.orderNo, label: `${row.orderNo} · ${row.supplierName || '-'}` }))
  )

  /** 「明细」= 打开采购订单明细弹窗（与「查看」→ 订单跟踪页互补）。 */
  async function openOrderDetail(row: PurchaseOrderRow) {
    try {
      selectOrder(row)
      detail.value = await fetchPurchaseOrderDetail(row.orderNo)
      showOrderDetailDialog.value = true
    } catch (error) {
      notify.error(errorMessage(error))
    }
  }

  async function runSelectedOrderAction(action: 'submit' | 'approve' | 'send') {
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
    plans,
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
    selectedOrderNos,
    allOrdersSelected,
    someOrdersSelected,
    selectedOrderCount,
    toggleOrderSelection,
    toggleSelectAllOrders,
    sendSelectedOrders,
    showOrderDetailDialog,
    orderOperationMode,
    orderOperationText,
    showOrderAttachmentDialog,
    orderAttachments,
    orderAttachmentsLoading,
    orderAttachmentPreviewUrl,
    orderAttachmentPreviewType,
    orderAttachmentPreviewName,
    demandEntryMode,
    trackingOrderOptions,
    trackingStatusOptions,
    trackingLoading,
    reloadTracking,
    resetTrackingQuery,
    submitTrackingQuery,
    planActionTarget,
    planActionName,
    planActionText,
    planActionPending,
    query,
    form,
    productSearchQuery,
    demandProductSearchQuery,
    demandForm,
    planForm,
    selectedDemandNos,
    demandGroups,
    showDemandDetailDialog,
    selectedDemandGroup,
    tabs,
    statusOptions,
    stats,
    actionQueryLabel,
    filteredProducts,
    demandFilteredProducts,
    demandValidItemCount,
    demandEstimatedAmount,
    productByCode,
    openDemandDetail,
    statusLabel,
    statusTone,
    remainingQty,
    canCloseOrder,
    fillProduct,
    addItem,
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
    addDemandItem,
    removeDemandItem,
    generatePlans,
    runSmartAnalysis,
    updateSmartRecommendedQty,
    createDemandFromSmartAnalysis,
    runOrderAction,
    requestClose,
    submitClose,
    runDemandAction,
    runPlanAction,
    openPlanAction,
    closePlanAction,
    submitPlanAction,
    openDetail,
    openTracking,
    switchTrackingOrder,
    openOrderDetail,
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
