<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { AlertTriangle, ArrowLeft, Eye, Info, Minus, Plus, ShoppingCart, UserPlus, X } from '@lucide/vue'
import BaseModal from '../../components/common/BaseModal.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import EmptyState from '../../components/common/EmptyState.vue'
import {
  analyzeDepartmentRequisition,
  createRequisition,
  fetchServerPagedClosureList,
  fetchDepartmentRequisitionOptions,
  fetchDepartmentRequisitionWarehouses,
  fetchRequisitionItems,
  generateRequisitionsFromAnalysis,
  processRequisition,
  type DepartmentSmartSuggestion,
  type RequisitionMode,
  type ClosureOptions
} from '../../api/operationalClosure'
import type { RequisitionWarehouseOption } from '../../api/operationalClosure'
import {
  fetchDepartmentRequisitionCatalog,
  type DepartmentRequisitionCatalogRow
} from '../../api/quotaPackages'
import { formatStatusText } from '../../utils/chineseDisplay'
import { useAuthStore } from '../../stores/auth'
import { usePagedFilters } from '../../composables/usePagedFilters'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'

import {
  Columns3,
  ChevronDown
} from '@lucide/vue'
import { useNotify, notifyError, resolveErrorMessage } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()


interface RequisitionCatalogItem extends DepartmentRequisitionCatalogRow {
  selected: boolean
  quantity: number
  mode: RequisitionMode
}

const filters = reactive({
  productCode: '',
  productName: '',
  specModel: '',
  manufacturerName: '',
  targetDeptCode: '',
  warehouseId: '' as number | '',
  sourceWarehouseId: '' as number | '',
  mode: ''
})

const loading = ref(false)
const optionsLoading = ref(false)
const submitting = ref(false)
const error = ref('')
const message = ref('')
const submittedCount = ref(0)
const products = ref<RequisitionCatalogItem[]>([])
const quantityDrafts = new Map<string, Pick<RequisitionCatalogItem, 'quantity' | 'mode' | 'selected'>>()
let draftScope = ''
let catalogRequestVersion = 0
let warehouseRequestVersion = 0

function draftKey(row: DepartmentRequisitionCatalogRow) {
  return JSON.stringify([row.productCode, row.sourceWarehouseId, row.templateCode])
}

function rememberQuantities() {
  products.value.forEach(({ quantity, mode, selected, ...row }) => {
    quantityDrafts.set(draftKey(row), { quantity, mode, selected })
  })
}

function clearQuantityDrafts() {
  catalogRequestVersion++
  quantityDrafts.clear()
  draftScope = ''
  products.value = []
}

const requisitionOrders = ref<Record<string, unknown>[]>([])
const approvingRequisitionNo = ref('')
const approvalMode = ref(false)
const approvalError = ref('')
const approvalQuantities = ref<Record<number, number | string>>({})
const detailRows = ref<Record<string, unknown>[]>([])
const detailOpen = ref(false)
let detailRequestVersion = 0
const detailLoading = ref(false)
const activeRequisitionNo = ref('')
const requisitionStarted = ref(false)
const requisitionType = ref('')
const currentPage = ref(1)
const pageSize = ref(20)
const totalItems = ref(0)
const historyPage = ref(1)
const historySize = ref(20)
const historyTotal = ref(0)
/** 历史申领单加载失败：统一用通用消息接口抛出，不渲染内联错误面板 */
const historyLoadError = ref('')
const {
  filters: historyFilters, filterError: historyFilterError, apply: applyHistoryFilters,
  reset: resetHistoryFilters, load: loadRequisitionOrders, beginRequest: beginHistoryRequest
} = usePagedFilters({
  defaults: { dateFrom: '', dateTo: '', status: '', deptName: '', requisitionNo: '', sort: 'timeDesc' },
  page: historyPage,
  size: historySize,
  loading,
  loadError: historyLoadError,
  errorMessage: '科室申领记录加载失败',
  isActive: () => !requisitionStarted.value,
  fetchPage: params => fetchServerPagedClosureList('requisition', params),
  onPage: (result) => {
    requisitionOrders.value = result.rows
    historyTotal.value = result.total
  }
})
const historyStatuses = ['draft', 'pending_approval', 'approved', 'rejected', 'partial_picked', 'picked', 'signed', 'completed', 'cancelled']

/* ---------------------------------------------------------------------
 * 历史申领单日期区间约束：开始日期不能晚于结束日期
 * ---------------------------------------------------------------------
 * 两层保障：
 *   1) disabled-date —— 日历面板里把非法日期置灰；
 *   2) 提交前的显式校验 —— 即便绕过置灰，也要拦下来并提示，绝不发请求。
 * 绑定值是 value-format="YYYY-MM-DD" 的纯字符串，可直接按字典序比较。
 * ------------------------------------------------------------------- */
function historyToDayStart(value: string) {
  if (!value) return null
  const parsed = new Date(`${value}T00:00:00`)
  return Number.isNaN(parsed.getTime()) ? null : parsed
}

/** 开始日期：禁用晚于结束日期的日期 */
function historyDisableAfterEnd(date: Date) {
  const end = historyToDayStart(historyFilters.dateTo)
  if (!end) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  return target.getTime() > end.getTime()
}

/** 结束日期：禁用早于开始日期的日期 */
function historyDisableBeforeStart(date: Date) {
  const start = historyToDayStart(historyFilters.dateFrom)
  if (!start) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  return target.getTime() < start.getTime()
}

/**
 * 提交历史申领单筛选。
 * 开始日期晚于结束日期时，用通用消息接口（ElMessage）提示并终止，
 * 不触发任何请求。
 */
function submitHistoryFilters() {
  if (historyFilters.dateFrom && historyFilters.dateTo && historyFilters.dateFrom > historyFilters.dateTo) {
    notifyError('开始日期不能晚于结束日期')
    return
  }
  applyHistoryFilters()
}
const options = ref<ClosureOptions>({ departments: [], warehouses: [], products: [], balances: [] })
const linkedWarehouses = ref<RequisitionWarehouseOption[]>([])
const smartOpen = ref(false)
const smartLoading = ref(false)
const smartGenerating = ref(false)
const smartPeriodDays = ref(7)
const smartAnalysisId = ref(0)
const smartRows = ref<Array<DepartmentSmartSuggestion & { selected: boolean }>>([])
const authStore = useAuthStore()

const filteredProducts = computed(() => products.value)
const selectedDepartment = computed(() => options.value.departments.find((item) => item.deptCode === filters.targetDeptCode))
const selectedWarehouse = computed(() => linkedWarehouses.value.find(warehouse => warehouse.warehouseId === filters.warehouseId))
const selectedWarehouseLabel = computed(() => selectedWarehouse.value?.name || '请选择收货库房')
const sourceWarehouses = computed(() => selectedWarehouse.value?.sourceWarehouses ?? [])
const warehouseSetupMessage = computed(() => {
  if (!filters.targetDeptCode) return '请先选择科室'
  if (!linkedWarehouses.value.length) return '当前科室暂无启用的收货库房，请先在科室管理中关联库房'
  if (!selectedWarehouse.value) return '请选择收货库房'
  if (!sourceWarehouses.value.length) return '收货库房所在院区暂无启用的一级库或中心库，请先维护供货库房'
  if (!filters.sourceWarehouseId) return '当前院区有多个供货库房，请选择本次从哪个库房发货'
  return ''
})
const selectedItems = computed(() => products.value.filter((item) => item.selected))
const canCreateRequisition = computed(() => authStore.hasPermission('department-requisition:create'))
const canApproveRequisition = computed(() => authStore.hasPermission('department-requisition:approve'))
const canSmartAnalyze = computed(() => authStore.hasPermission('department-requisition:smart-analysis'))

function money(value: unknown) {
  const amount = Number(value || 0)
  return Number.isFinite(amount) ? amount.toFixed(2) : '0.00'
}

async function approveRequisition(order: Record<string, unknown>) {
  const no = String(order.bizNo || '')
  if (!no || approvingRequisitionNo.value || !canApproveRequisition.value || order.status !== 'pending_approval') return
  await openDetails(no, true)
}

function approvalFactor(item: Record<string, unknown>) {
  return item.itemType === 'quota_package' ? Number(item.packageQuantity || 0) : 1
}

async function confirmApproval() {
  const no = activeRequisitionNo.value
  if (!approvalMode.value || !no || detailLoading.value || approvingRequisitionNo.value || !detailRows.value.length) return
  const edits = detailRows.value.map(item => {
    const itemId = Number(item.itemId)
    const originalQuantity = Number(item.applyQuantity)
    const quantity = Number(approvalQuantities.value[itemId])
    const changed = approvalFactor(item) > 0 && !Number(item.pickedQuantity)
      && quantity !== originalQuantity / approvalFactor(item)
    return { itemId, originalQuantity, quantity: changed ? quantity : undefined }
  })
  if (edits.some(edit => edit.quantity !== undefined && (!Number.isSafeInteger(edit.quantity) || edit.quantity <= 0))) {
    approvalError.value = '审批数量和包数必须为正整数'
    return
  }
  approvingRequisitionNo.value = no
  approvalError.value = ''
  try {
    const result = await processRequisition(no, 'approve', edits)
    notify.success(result.status === 'approved' ? '审批通过，已进入待拣配' : '本级审批已记录，等待后续审批')
    approvingRequisitionNo.value = ''
    closeDetails()
    await loadRequisitionOrders()
  } catch (err) {
    approvalError.value = err instanceof Error ? err.message : '科室申领审批失败'
  } finally {
    approvingRequisitionNo.value = ''
  }
}

async function loadOptions() {
  optionsLoading.value = true
  try {
    options.value = await fetchDepartmentRequisitionOptions()
    if (!filters.targetDeptCode && options.value.departments[0]) {
      filters.targetDeptCode = options.value.departments[0].deptCode
    }
    await loadLinkedWarehouses()
  } catch (err) {
    notifyError(resolveErrorMessage(err, '科室选项加载失败'))
  } finally {
    optionsLoading.value = false
  }
}

async function loadLinkedWarehouses() {
  const request = ++warehouseRequestVersion
  clearQuantityDrafts()
  loading.value = false
  totalItems.value = 0
  error.value = ''
  linkedWarehouses.value = []
  filters.warehouseId = ''
  filters.sourceWarehouseId = ''
  const deptCode = selectedDepartment.value?.deptCode
  if (!deptCode) {
    optionsLoading.value = false
    return
  }
  optionsLoading.value = true
  try {
    const warehouses = await fetchDepartmentRequisitionWarehouses(deptCode)
    if (request !== warehouseRequestVersion) return
    linkedWarehouses.value = warehouses.filter((item) => Number(item.selected ?? 0) === 1)
    filters.warehouseId = linkedWarehouses.value[0]?.warehouseId ?? ''
    selectDefaultSourceWarehouse()
  } catch (err) {
    if (request === warehouseRequestVersion) notifyError(resolveErrorMessage(err, '收货库房加载失败'))
  } finally {
    if (request === warehouseRequestVersion) optionsLoading.value = false
  }
}

function selectDefaultSourceWarehouse() {
  filters.sourceWarehouseId = sourceWarehouses.value.length === 1 ? sourceWarehouses.value[0].warehouseId : ''
}

async function loadCatalog() {
  if (!requisitionStarted.value || optionsLoading.value) return
  const requestVersion = ++catalogRequestVersion
  const scope = JSON.stringify([filters.targetDeptCode, filters.warehouseId, filters.sourceWarehouseId])
  if (scope !== draftScope) {
    quantityDrafts.clear()
    products.value = []
    totalItems.value = 0
    draftScope = scope
  }
  if (warehouseSetupMessage.value) {
    loading.value = false
    return
  }
  loading.value = true
  error.value = ''
  try {
    const result = await fetchDepartmentRequisitionCatalog({
      deptCode: selectedDepartment.value?.deptCode || '',
      deptName: selectedDepartment.value?.deptName || '',
      warehouseName: selectedWarehouse.value?.name || '',
      destinationWarehouseId: String(filters.warehouseId),
      sourceWarehouseId: String(filters.sourceWarehouseId),
      productCode: filters.productCode,
      productName: filters.productName,
      specModel: filters.specModel,
      manufacturerName: filters.manufacturerName,
      mode: filters.mode,
      page: String(currentPage.value),
      size: String(pageSize.value)
    })
    if (requestVersion !== catalogRequestVersion || !requisitionStarted.value) return
    rememberQuantities()
    totalItems.value = result.total
    products.value = result.rows.map((row) => {
      const allowedModes = row.allowedModes?.length
        ? row.allowedModes
        : row.defaultMode === 'high_value'
          ? ['high_value' as RequisitionMode]
          : row.defaultMode === 'quota_package'
            ? ['loose' as RequisitionMode, 'quota_package' as RequisitionMode]
            : ['loose' as RequisitionMode]
      const draft = quantityDrafts.get(draftKey(row))
      const mode = draft && allowedModes.includes(draft.mode)
        ? draft.mode : allowedModes.includes(row.defaultMode) ? row.defaultMode : allowedModes[0]
      const item = { ...row, allowedModes, selected: draft?.selected ?? false, quantity: draft?.quantity ?? 1, mode }
      if (draft && draft.mode !== mode) normalizeQuantity(item)
      return item
    })
  } catch (err) {
    if (requestVersion !== catalogRequestVersion || !requisitionStarted.value) return
    notifyError(resolveErrorMessage(err, '科室申领目录加载失败'))
  } finally {
    if (requestVersion === catalogRequestVersion) loading.value = false
  }
}

async function startRequisition() {
  if (optionsLoading.value) return
  requisitionType.value = ''
  clearQuantityDrafts()
  notify.success('')
  error.value = ''
  await loadOptions()
  beginHistoryRequest()
  requisitionStarted.value = true
  currentPage.value = 1
  await loadCatalog()
}

function leaveRequisition() {
  warehouseRequestVersion++
  optionsLoading.value = false
  clearQuantityDrafts()
  requisitionStarted.value = false
  products.value = []
  totalItems.value = 0
  currentPage.value = 1
  error.value = ''
  notify.success('')
  submittedCount.value = 0
  void loadRequisitionOrders()
}

async function changePage(page: number) {
  const totalPages = Math.max(Math.ceil(totalItems.value / Math.max(pageSize.value, 1)), 1)
  const nextPage = Math.min(Math.max(page, 1), totalPages)
  if (nextPage === currentPage.value) return
  currentPage.value = nextPage
  await loadCatalog()
}

async function changePageSize(size: number) {
  if (size === pageSize.value) return
  pageSize.value = size
  currentPage.value = 1
  await loadCatalog()
}

async function changeHistoryPage(page: number) {
  const totalPages = Math.max(Math.ceil(historyTotal.value / Math.max(historySize.value, 1)), 1)
  const nextPage = Math.min(Math.max(page, 1), totalPages)
  if (nextPage === historyPage.value) return
  historyPage.value = nextPage
  await loadRequisitionOrders()
}

async function changeHistorySize(size: number) {
  if (size === historySize.value) return
  historySize.value = size
  historyPage.value = 1
  await loadRequisitionOrders()
}

async function openDetails(requisitionNo: unknown, approving = false) {
  const no = String(requisitionNo || '')
  if (!no) return
  const request = ++detailRequestVersion
  activeRequisitionNo.value = no
  approvalMode.value = approving
  approvalError.value = ''
  approvalQuantities.value = {}
  detailOpen.value = true
  detailLoading.value = true
  detailRows.value = []
  try {
    const result = await fetchRequisitionItems(no)
    if (request !== detailRequestVersion) return
    detailRows.value = result.rows
    if (approving) {
      approvalQuantities.value = Object.fromEntries(result.rows.map(item => [
        Number(item.itemId), Number(item.applyQuantity) / approvalFactor(item)
      ]))
    }
  } catch (err) {
    if (request === detailRequestVersion) {
      approvalError.value = err instanceof Error ? err.message : '科室申领明细加载失败'
    }
  } finally {
    if (request === detailRequestVersion) detailLoading.value = false
  }
}

function closeDetails() {
  if (approvingRequisitionNo.value) return
  detailRequestVersion++
  detailOpen.value = false
  activeRequisitionNo.value = ''
  detailRows.value = []
}

function searchCatalog() {
  currentPage.value = 1
  void loadCatalog()
}

/** 页头刷新：按当前视图刷新历史订单或申领目录 */
function refreshCurrentView() {
  if (!requisitionStarted.value) {
    void loadRequisitionOrders()
    return
  }
  void loadCatalog()
}

function availableByMode(item: RequisitionCatalogItem) {
  if (item.mode === 'high_value') return Number(item.uniqueCodeAvailableQty || 0)
  return item.mode === 'quota_package' ? Number(item.packageAvailableQty || 0) : Number(item.looseAvailableQty || 0)
}

function unitByMode(item: RequisitionCatalogItem) {
  if (item.mode === 'high_value') return '件（拣配时选码）'
  return item.mode === 'quota_package' ? '包' : item.baseUnit
}

function baseQtyByMode(item: RequisitionCatalogItem) {
  if (item.mode === 'quota_package') {
    return Number(item.packageQuantity || item.conversionRate || 1) * item.quantity
  }
  return item.quantity
}

function stepQuantity(item: RequisitionCatalogItem, delta: number) {
  const minimum = 1
  item.quantity = Math.max(minimum, Number(item.quantity || minimum) + delta)
  normalizeQuantity(item)
}

function normalizeQuantity(item: RequisitionCatalogItem) {
  const quantity = Number(item.quantity)
  item.quantity = Number.isFinite(quantity) && quantity > 0 ? quantity : 1
  if (!Number.isInteger(quantity)) error.value = "申领数量必须为整数，不支持小数"
  else if (error.value === "申领数量必须为整数，不支持小数") error.value = ''
}

async function submitSelectedRequisitions() {
  if (submitting.value || loading.value) return
  if (!filters.targetDeptCode) {
    notify.warning('请先选择科室')
    return
  }
  if (selectedItems.value.length === 0) {
    notify.warning('请先勾选需要申领的商品')
    return
  }
  if (selectedItems.value.some(item => !Number.isInteger(Number(item.quantity)) || Number(item.quantity) <= 0)) {
    notify.warning("申领数量必须为正整数，不支持小数")
    return
  }
  submitting.value = true
  notify.success('')
  error.value = ''
  try {
    const submittedItems = [...selectedItems.value]
    const items: Array<Record<string, unknown>> = []
    for (const item of submittedItems) {
      const payload: Record<string, unknown> = {
        productCode: item.productCode,
        quantity: baseQtyByMode(item),
        requisitionMode: item.mode
      }
      if (item.mode === 'quota_package') {
        payload.templateCode = item.templateCode
        payload.packageCount = item.quantity
      }
      items.push(payload)
    }
    const result = await createRequisition({
      deptCode: selectedDepartment.value?.deptCode,
      deptName: selectedDepartment.value?.deptName,
      warehouseName: selectedWarehouse.value?.name,
      destinationWarehouseId: filters.warehouseId,
      sourceWarehouseId: filters.sourceWarehouseId,
      requisitionType: requisitionType.value || undefined,
      items
    })
    submittedCount.value += submittedItems.length
    requisitionType.value = ''
    const requisitionNo = (result as { requisitionNo?: string }).requisitionNo
    notify.success(requisitionNo
      ? `已提交 ${submittedItems.length} 条科室申领明细，申请单号：${requisitionNo}`
      : `已提交 ${submittedItems.length} 条科室申领明细`)
    clearQuantityDrafts()
    await loadCatalog()
    await loadRequisitionOrders()
  } catch (err) {
    notifyError(resolveErrorMessage(err, '科室申领提交失败'))
  } finally {
    submitting.value = false
  }
}

function toggleAllProducts(event: Event) {
  const checked = (event.target as HTMLInputElement).checked
  products.value.forEach((item) => {
    item.selected = checked
  })
}

/** 从请购列表移除已选商品（取消勾选） */
function removeFromSelection(item: RequisitionCatalogItem) {
  item.selected = false
}

async function openSmartReplenishment() {
  if (warehouseSetupMessage.value) {
    notify.warning(warehouseSetupMessage.value)
    return
  }
  const deptCode = selectedDepartment.value?.deptCode
  if (!deptCode) return
  smartOpen.value = true
  smartLoading.value = true
  smartRows.value = []
  error.value = ''
  try {
    const result = await analyzeDepartmentRequisition({
      deptCode,
      deptName: selectedDepartment.value?.deptName,
      destinationWarehouseId: selectedWarehouse.value?.warehouseId,
      destinationWarehouseName: selectedWarehouse.value?.name,
      sourceWarehouseId: Number(filters.sourceWarehouseId),
      selectedPeriodDays: smartPeriodDays.value
    })
    smartAnalysisId.value = result.analysisId
    smartRows.value = result.rows.map((row) => ({ ...row, selected: Number(row.recommendedQty || 0) > 0 }))
  } catch (err) {
    notifyError(resolveErrorMessage(err, '智能补货分析失败'))
    smartOpen.value = false
  } finally {
    smartLoading.value = false
  }
}

async function generateSmartRequisitions() {
  const rows = smartRows.value.filter((row) => row.selected && Number(row.recommendedQty) > 0)
  if (!rows.length) {
    error.value = '请至少选择一条建议并填写大于零的申领数量'
    return
  }
  smartGenerating.value = true
  error.value = ''
  try {
    const result = await generateRequisitionsFromAnalysis({
      analysisId: smartAnalysisId.value,
      requisitionType: requisitionType.value || undefined,
      items: smartRows.value.map((row) => ({
        analysisItemId: Number(row.analysisItemId),
        quantity: Math.max(0, Number(row.recommendedQty || 0)),
        selected: row.selected
      }))
    })
    notify.success(`智能补货已生成 ${result.createdCount} 张申领单：${result.requisitionNos.join('、')}`)
    smartOpen.value = false
    await loadRequisitionOrders()
  } catch (err) {
    notifyError(resolveErrorMessage(err, '智能补货生成申领单失败'))
  } finally {
    smartGenerating.value = false
  }
}

async function resetFilters() {
  Object.assign(filters, {
    productCode: '',
    productName: '',
    specModel: '',
    manufacturerName: '',
    targetDeptCode: options.value.departments[0]?.deptCode || '',
    mode: ''
  })
  currentPage.value = 1
  await loadLinkedWarehouses()
  await loadCatalog()
}

onMounted(async () => {
  await loadRequisitionOrders()
})

async function changeDepartment() {
  await loadLinkedWarehouses()
  currentPage.value = 1
  await loadCatalog()
}

async function changeWarehouse() {
  error.value = ''
  currentPage.value = 1
  await loadCatalog()
}

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const DEPTREQORDERS_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'documentNo', label: '单据号', width: 180, visible: true, weight: 4, minWidth: 130, maxWidth: 250 },
  { key: 'deptName', label: '科室', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'applicant', label: '请购人', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'requisitionTime', label: '申领时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'totalQty', label: '商品总数量', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'totalAmount', label: '总金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'status', label: '状态', width: 130, visible: true, weight: 2, minWidth: 90, maxWidth: 170 },
  { key: 'actions', label: '操作', width: 160, visible: true, fill: true, minWidth: 130, maxWidth: 240 }
]

const deptReqOrdersCols = useListColumns({
  storageKey: 'spd-dept-req-orders-cols-v1',
  defaults: DEPTREQORDERS_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const deptReqOrdersTableRef = deptReqOrdersCols.tableRef
const fillHeightDeptReqOrders = useFillHeightTable({ tableRef: deptReqOrdersTableRef })
const isDeptReqOrdersColVisible = (key: string) => deptReqOrdersCols.isColumnVisible(key)
const deptReqOrdersColBinding = (key: string) => deptReqOrdersCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const deptReqOrdersActionFix = useActionColumnFix()
const deptReqOrdersActionFixed = computed(() => deptReqOrdersActionFix.actionFixedBinding.value)

/**
 * 历史申领单加载失败 → 通用消息接口抛出（Element Plus 消息弹层），
 * 不再在页面上方渲染一条内联错误条。
 */
watch(historyLoadError, (message) => {
  if (!message) return
  notifyError(message)
})

watch(
  [deptReqOrdersTableRef],
  () => {
    deptReqOrdersActionFix.observe(deptReqOrdersTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const deptReqOrdersColSettingsAnchorRef = ref<HTMLElement | null>(null)
const deptReqOrdersColSettingsPopRef = ref<HTMLElement | null>(null)
const deptReqOrdersColSettingsPop = useColSettingsPopover({
  open: deptReqOrdersCols.settingsOpen,
  anchorRef: deptReqOrdersColSettingsAnchorRef,
  popRef: deptReqOrdersColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const DEPTREQPRODUCTS_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'col0', label: '', width: 60, visible: true, weight: 1, minWidth: 48, maxWidth: 80 },
  { key: 'productCode', label: '商品编码', width: 160, visible: true, weight: 3, minWidth: 120, maxWidth: 210 },
  { key: 'productName', label: '商品名称', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'spec', label: '规格型号', width: 170, visible: true, weight: 4, minWidth: 120, maxWidth: 260 },
  { key: 'col4', label: '生产厂家', width: 170, visible: true, weight: 5, minWidth: 120, maxWidth: 280 },
  { key: 'baseUnit', label: '基本单位', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'looseAvailable', label: '散货可用', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'packageAvailable', label: '定数包可用', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'defaultRequisition', label: '默认申领', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'requisitionQty', label: '申领数量', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'convertedQty', label: '本次折算', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'template', label: '模板', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'unitPrice', label: '单价', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'chargeable', label: '是否收费', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'centralized', label: '是否集采', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 150, fill: true }
]

const deptReqProductsCols = useListColumns({
  storageKey: 'spd-dept-req-products-cols-v1',
  defaults: DEPTREQPRODUCTS_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const deptReqProductsTableRef = deptReqProductsCols.tableRef
/**
 * 【弹窗内的目录表】useFillHeightTable 的默认下限是 260px，
 * 而这张表只出现在「新增申领」弹窗里 —— 弹窗可用高度有限，
 * 260px 的硬下限会让表格比它的宿主（.ulc-table-wrap）高，
 * 于是被 .dept-req-catalog 的 overflow:hidden 裁掉（只剩表头 + 半行）。
 * 这里把下限降到 120px：表格高度 = 宿主可视高度，永远装得下，
 * 行多了由表体自身滚动（Element Plus 的 max-height 行为）。
 */
const fillHeightDeptReqProducts = useFillHeightTable({ tableRef: deptReqProductsTableRef, minHeight: 120 })
const isDeptReqProductsColVisible = (key: string) => deptReqProductsCols.isColumnVisible(key)
const deptReqProductsColBinding = (key: string) => deptReqProductsCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const deptReqProductsColSettingsAnchorRef = ref<HTMLElement | null>(null)
const deptReqProductsColSettingsPopRef = ref<HTMLElement | null>(null)
const deptReqProductsColSettingsPop = useColSettingsPopover({
  open: deptReqProductsCols.settingsOpen,
  anchorRef: deptReqProductsColSettingsAnchorRef,
  popRef: deptReqProductsColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const DEPTREQDETAIL_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'productCode', label: '商品编码', width: 160, visible: true, weight: 3, minWidth: 120, maxWidth: 210 },
  { key: 'productName', label: '商品名称', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'requisitionMode', label: '申领模式', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'template', label: '模板', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'conversion', label: '换算', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'manufacturer', label: '厂家', width: 170, visible: true, weight: 5, minWidth: 120, maxWidth: 280 },
  { key: 'unitPrice', label: '单价', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'col7', label: '申请数量', width: 130, visible: true, weight: 2, minWidth: 90, maxWidth: 170 },
  { key: 'approvedQty', label: '审批数量', width: 130, visible: true, weight: 2, minWidth: 90, maxWidth: 170 },
  { key: 'fulfillProgress', label: '履约进度', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'uniqueCode', label: '唯一码', width: 170, visible: true, weight: 4, minWidth: 120, maxWidth: 260 },
  { key: 'applyAmount', label: '申请金额', width: 130, visible: true, weight: 2, minWidth: 90, maxWidth: 170 },
  { key: 'registrationNo', label: '注册证', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240, fill: true }
]

const deptReqDetailCols = useListColumns({
  storageKey: 'spd-dept-req-detail-cols-v1',
  defaults: DEPTREQDETAIL_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const deptReqDetailTableRef = deptReqDetailCols.tableRef
const fillHeightDeptReqDetail = useFillHeightTable({ tableRef: deptReqDetailTableRef })
const deptReqDetailColBinding = (key: string) => deptReqDetailCols.columnBinding(key)

/* 【标准化】明细弹窗内**不再提供「列设置」**（弹窗内不放列显隐面板），
   因此这里不再有列设置浮层的锚点与定位逻辑。
   明细表的列固定全部渲染，列宽仍沿用 useListColumns 的持久化与自适应分配。
   注：可见性判断 isDeptReqDetailColVisible 已随「列设置」一并移除。 */

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const DEPTREQSMART_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '选择', width: 80, visible: true, weight: 1, minWidth: 60, maxWidth: 110 },
  { key: 'deptTarget', label: '科室 / 目标库', width: 170, visible: true, weight: 5, minWidth: 120, maxWidth: 260 },
  { key: 'product', label: '商品', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'mode', label: '模式', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'periodicDemand', label: '周期需求', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'targetStock', label: '目标库库存', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'sourceAvailable', label: '来源库可用', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'suggestedRequisition', label: '建议申领', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 200, fill: true }
]

const deptReqSmartCols = useListColumns({
  storageKey: 'spd-dept-req-smart-cols-v1',
  defaults: DEPTREQSMART_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const deptReqSmartTableRef = deptReqSmartCols.tableRef
const fillHeightDeptReqSmart = useFillHeightTable({ tableRef: deptReqSmartTableRef })
const isDeptReqSmartColVisible = (key: string) => deptReqSmartCols.isColumnVisible(key)
const deptReqSmartColBinding = (key: string) => deptReqSmartCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const deptReqSmartColSettingsAnchorRef = ref<HTMLElement | null>(null)
const deptReqSmartColSettingsPopRef = ref<HTMLElement | null>(null)
const deptReqSmartColSettingsPop = useColSettingsPopover({
  open: deptReqSmartCols.settingsOpen,
  anchorRef: deptReqSmartColSettingsAnchorRef,
  popRef: deptReqSmartColSettingsPopRef
})

</script>

<template><section class="dept-req-page spd-unified-list">
    <MdPageHeader
      crumb="供应链业务"
      title="科室申领"
      :loading="loading"
      @refresh="refreshCurrentView"
    />

    <StatusMessage :message="error" tone="error" />
      <StatusMessage :message="message" tone="success" />

      <section class="dept-req-table-wrap dept-req-history-card">
        <!-- 【T4】区块标题只保留语义（不再承载按钮）：
             「新增申领」已移入下方列表的工具条，与「列设置」同一行
             （标准页顺序：主操作在左、「列设置」在最右）。
             【标准化】标题行本身已移除，页面首屏直接进入筛选 + 列表。 -->
        <SpdFilterBar aria-label="历史申领单查询" @submit="submitHistoryFilters" @reset="resetHistoryFilters">
          <label><span>开始日期</span>
            <el-date-picker
              v-model="historyFilters.dateFrom"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="开始日期"
              clearable
              class="dept-req-date-picker"
              :disabled-date="historyDisableAfterEnd"
            />
          </label>
          <label><span>结束日期</span>
            <el-date-picker
              v-model="historyFilters.dateTo"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="结束日期"
              clearable
              class="dept-req-date-picker"
              :disabled-date="historyDisableBeforeStart"
            />
          </label>
          <label>
            <span>状态</span>
            <!-- 【G2】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
            <el-select v-model="historyFilters.status" popper-class="spd-select-popper" placeholder="全部状态" aria-label="状态">
              <el-option v-for="status in historyStatuses" :key="status" :value="status" :label="formatStatusText(status)" />
            </el-select>
          </label>
          <label><span>科室</span><input v-model.trim="historyFilters.deptName" type="search" placeholder="输入科室名称" /></label>
          <label><span>申领单号</span><input v-model.trim="historyFilters.requisitionNo" type="search" placeholder="输入申领单号" /></label>
          <label>
            <span>排序</span>
            <!-- 【G2】排序下拉统一走标准 el-select（单边框）。 -->
            <el-select v-model="historyFilters.sort" popper-class="spd-select-popper" aria-label="排序" @change="applyHistoryFilters">
              <el-option label="申领时间从新到旧" value="timeDesc" />
              <el-option label="申领时间从旧到新" value="timeAsc" />
              <el-option label="科室名称升序" value="departmentAsc" />
              <el-option label="科室名称降序" value="departmentDesc" />
            </el-select>
          </label>
        </SpdFilterBar>
        <StatusMessage :message="historyFilterError" tone="error" role="alert" />
              <MdDataTableCard>
        <template #toolbar>
        <!-- 【T4】主操作「新增申领」与「列设置」同一行、全部靠左；
             顺序遵循标准页实测顺序：主操作在前，「列设置」在最右。 -->
        <SpdButton label="新增申领" tone="primary" class="dept-req-create-btn" v-if="canCreateRequisition" @click="startRequisition">
          <template #icon><UserPlus :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="deptReqOrdersColSettingsAnchorRef"
           
           
            @click="deptReqOrdersCols.settingsOpen.value = !deptReqOrdersCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="deptReqOrdersCols.settingsOpen.value"
ref="deptReqOrdersColSettingsPopRef"
:class="{ 'is-align-right': deptReqOrdersColSettingsPop.align.value === 'right', 'is-align-up': deptReqOrdersColSettingsPop.vertical.value === 'up' }"
:style="deptReqOrdersColSettingsPop.popStyle.value"
:columns="deptReqOrdersCols.columns.value"
:visible-column-count="deptReqOrdersCols.visibleColumnCount.value"
@toggle="deptReqOrdersCols.setColumnVisible"
@move="deptReqOrdersCols.moveColumn"
@reset="deptReqOrdersCols.resetColumns()"
@confirm="deptReqOrdersCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="deptReqOrdersTableRef"
            :data="requisitionOrders"
            row-key="requisitionNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightDeptReqOrders.maxHeight"
            style="width: 100%"
            :empty-text="'暂无申领单'"
            @header-dragend="(width: number, oldWidth: number, column: any) => deptReqOrdersCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="documentNo"
              v-if="isDeptReqOrdersColVisible('documentNo')"
              label="单据号"
              v-bind="deptReqOrdersColBinding('documentNo')"
            >
              <template #header>
                <span class="ulc-th-text">单据号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.bizNo || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="deptName"
              v-if="isDeptReqOrdersColVisible('deptName')"
              label="科室"
              v-bind="deptReqOrdersColBinding('deptName')"
            >
              <template #header>
                <span class="ulc-th-text">科室</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.deptName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="warehouseName"
              v-if="isDeptReqOrdersColVisible('warehouseName')"
              label="库房"
              v-bind="deptReqOrdersColBinding('warehouseName')"
            >
              <template #header>
                <span class="ulc-th-text">库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.warehouseName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="applicant"
              v-if="isDeptReqOrdersColVisible('applicant')"
              label="请购人"
              v-bind="deptReqOrdersColBinding('applicant')"
            >
              <template #header>
                <span class="ulc-th-text">请购人</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.applicantName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="requisitionTime"
              v-if="isDeptReqOrdersColVisible('requisitionTime')"
              label="申领时间"
              v-bind="deptReqOrdersColBinding('requisitionTime')"
            >
              <template #header>
                <span class="ulc-th-text">申领时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="totalQty"
              v-if="isDeptReqOrdersColVisible('totalQty')"
              label="商品总数量"
              v-bind="deptReqOrdersColBinding('totalQty')"
            >
              <template #header>
                <span class="ulc-th-text">商品总数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number">{{ row.totalQuantity || 0 }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="totalAmount"
              v-if="isDeptReqOrdersColVisible('totalAmount')"
              label="总金额"
              v-bind="deptReqOrdersColBinding('totalAmount')"
            >
              <template #header>
                <span class="ulc-th-text">总金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number">{{ money(row.totalAmount) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isDeptReqOrdersColVisible('status')"
              label="状态"
              v-bind="deptReqOrdersColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatStatusText(row.status) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isDeptReqOrdersColVisible('actions')"
              label="操作"
              v-bind="deptReqOrdersColBinding('actions')"
              :fixed="deptReqOrdersActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button @click="openDetails(row.bizNo)" class="ulc-action btn-sm" type="button"><Eye :size="15" />
                    查看明细</button>
                <button v-if="canApproveRequisition && row.status === 'pending_approval'" :disabled="!!approvingRequisitionNo"
                    @click="approveRequisition(row)" class="ulc-action btn-sm btn-primary" type="button">{{ approvingRequisitionNo === row.bizNo ? '审批中…' : '审批通过' }}</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无申领单" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="historyPage"
            :total-pages="Math.max(1, Math.ceil(historyTotal / historySize))"
            :total="historyTotal"
            :size="historySize"
            :loading="loading"
            @update:page="changeHistoryPage"
            @update:size="changeHistorySize"
          />
        </template>
      </MdDataTableCard>
      </section>

    <!-- ============ 新增科室申领（标准弹窗） ============
         【标准化·重构】原来这里是「自绘头部 + 头部内塞主操作」的自定义弹窗：
           - 头部把「智能补货 / 提交申领」两个主操作塞在标题右侧，
             与标准页「头只讲标题、动作一律在底部操作条」的口径相反；
           - 筛选区是一条自造的 .dept-req-filterbar（不是标准表单栅格），
             字段挤在一行、标签与控件高度与全站字段令牌不一致；
           - 「请购列表」用自造的浅蓝列表面板，不是标准表格卡片；
           - 弹窗没有 align-center（靠 margin: 12px auto 顶到视口上方）。
         现在改为标准 <el-dialog>：
           - align-center 居中（垂直 + 水平）；
           - 标准头部：浅色渐变底 + 深色字 + 3px 主色竖条 + 右上角关闭按钮；
           - 主体：申领条件走标准表单栅格（标签 + 控件，等高 34px 字段令牌），
             商品检索走标准筛选条，「请购列表」改用标准表格卡片；
           - 底部：标准操作条（白底 + 1px 上边框 + 按钮右对齐）。 -->
    <BaseModal
      :open="requisitionStarted"
      title="新增科室申领"
      subtitle="科室申领"
      size="xl"
      body-max-height="80vh"
      cancel-text="取消"
      confirm-text="提交申领"
      :loading="submitting"
      :close-on-overlay="false"
      @close="leaveRequisition"
      @confirm="submitSelectedRequisitions"
    >
      <template #body>

      <div class="dept-req-dialog-body">
        <!-- 申领条件：标准表单栅格（标签 + 控件，字段令牌统一 34px） -->
        <div class="dept-req-form-grid">
          <label>
            <span>申领类型</span>
            <!-- 【G2】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
            <el-select v-model="requisitionType" popper-class="spd-select-popper" placeholder="请选择（选填）" :disabled="submitting || optionsLoading">
              <el-option v-for="option in options.requisitionTypes" :key="option.optionValue" :value="option.optionValue" :label="option.optionLabel" />
            </el-select>
          </label>
          <label>
            <span>科室</span>
            <el-select v-model="filters.targetDeptCode" popper-class="spd-select-popper" placeholder="请选择科室" :disabled="submitting" @change="changeDepartment">
              <el-option v-for="dept in options.departments" :key="dept.deptCode" :value="dept.deptCode" :label="dept.deptName" />
            </el-select>
          </label>
          <label>
            <span>收货库房</span>
            <el-select v-model="filters.warehouseId" popper-class="spd-select-popper" placeholder="请选择收货库房" aria-label="收货库房" :disabled="submitting" @change="selectDefaultSourceWarehouse(); changeWarehouse()">
              <el-option v-for="warehouse in linkedWarehouses" :key="warehouse.code" :value="warehouse.warehouseId" :label="warehouse.name" />
            </el-select>
          </label>
          <label>
            <span>供货库房</span>
            <el-select v-model="filters.sourceWarehouseId" popper-class="spd-select-popper" placeholder="请选择供货库房" aria-label="供货库房" :disabled="submitting || !sourceWarehouses.length" @change="changeWarehouse">
              <el-option v-for="warehouse in sourceWarehouses" :key="warehouse.code" :value="warehouse.warehouseId" :label="`${warehouse.code} · ${warehouse.name}`" />
            </el-select>
          </label>
          <label>
            <span>申领形式</span>
            <el-select v-model="filters.mode" popper-class="spd-select-popper" placeholder="全部" aria-label="申领形式">
              <el-option label="全部" value="" />
              <el-option label="定数包优先" value="quota_package" />
              <el-option label="高值耗材" value="high_value" />
              <el-option label="散货申领" value="loose" />
            </el-select>
          </label>
        </div>

        <!-- 已选条：始终显示一行小标签，便于确认 -->
        <div v-if="selectedItems.length || submittedCount" class="dept-req-summary">
          <span v-if="submittedCount" class="dept-req-summary-ok">
            <Info :size="14" />本次已成功提交 {{ submittedCount }} 条申领记录
          </span>
          <span v-else class="dept-req-summary-hint">
            <Info :size="14" />当前库房：{{ selectedWarehouseLabel }} · 目录来自当前科室有效库房绑定 · 同一申领单支持高值耗材、定数包和散货
          </span>
        </div>

        <!-- 商品检索：标准筛选条（栅格列数 / 换行 / 控件高度统一由 spd-filter-bar.css 提供） -->
        <SpdFilterBar class="dept-req-dialog-filter" aria-label="申领目录商品检索"
          @submit="searchCatalog" @reset="resetFilters">
          <label><span>商品编码</span>
            <input v-model.trim="filters.productCode" type="search" placeholder="商品编码" />
          </label>
          <label><span>商品名称</span>
            <input v-model.trim="filters.productName" type="search" placeholder="名称 / ID / HRP" />
          </label>
          <label><span>规格型号</span>
            <input v-model.trim="filters.specModel" type="search" placeholder="规格型号" />
          </label>
          <label><span>生产厂家</span>
            <input v-model.trim="filters.manufacturerName" type="search" placeholder="生产厂家" />
          </label>
        </SpdFilterBar>

        <!-- 已选清单：标准表格卡片（不再是自造的浅蓝列表面板） -->
        <div v-if="selectedItems.length" class="dept-req-selected-card">
          <div class="dept-req-selected-card-head">
            <strong>请购列表（{{ selectedItems.length }}）</strong>
            <span>可调整默认申领类型与数量，不需要的商品可直接移除</span>
          </div>
          <div class="ulc-table-wrap">
            <el-table
              :data="selectedItems"
              row-key="productCode"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="190"
              :empty-text="'暂无已选商品'"
            >
              <el-table-column prop="productCode" label="商品编码" min-width="150">
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productCode }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="productName" label="商品名称" min-width="180">
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <strong>{{ row.productName }}</strong>
                    <small>{{ row.specModel }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="默认申领" width="150">
                <template #default="{ row }">
                  <!-- 【G2】行内下拉统一走标准 el-select（单边框）。 -->
                  <el-select v-model="row.mode" popper-class="spd-select-popper" :disabled="submitting" @change="normalizeQuantity(row)">
                    <el-option v-if="row.allowedModes.includes('loose')" label="散货" value="loose" />
                    <el-option v-if="row.allowedModes.includes('quota_package')" label="定数包" value="quota_package" />
                    <el-option v-if="row.allowedModes.includes('high_value')" label="高值耗材" value="high_value" />
                  </el-select>
                </template>
              </el-table-column>
              <el-table-column label="申领数量" width="180">
                <template #default="{ row }">
                  <div class="qty-stepper">
                    <SpdButton variant="text" :icon-only="true" aria-label="减少申领数量" :disabled="submitting" @click="stepQuantity(row, -1)">
                      <template #icon><Minus :size="12" /></template>
                    </SpdButton>
                    <input v-integer-quantity v-model.number="row.quantity" type="number" min="1" step="1" aria-label="申领数量" :disabled="submitting" @change="normalizeQuantity(row)" />
                    <SpdButton variant="text" :icon-only="true" aria-label="增加申领数量" :disabled="submitting" @click="stepQuantity(row, 1)">
                      <template #icon><Plus :size="12" /></template>
                    </SpdButton>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="本次折算" width="140">
                <template #default="{ row }">
                  <span class="ulc-joined">{{ baseQtyByMode(row) }} {{ row.baseUnit }}</span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="110" align="center">
                <template #default="{ row }">
                  <div class="ulc-actions">
                    <SpdButton label="移除" :disabled="submitting" @click="removeFromSelection(row)">
                      <template #icon><X :size="14" /></template>
                    </SpdButton>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>

        <!-- 目录表：占大头 -->
        <div class="dept-req-catalog">
          <div class="dept-req-catalog-head">
            <h3><ShoppingCart :size="16" />科室申领目录</h3>
            <span class="dept-req-catalog-meta">共 {{ totalItems }} 条 · 第 {{ currentPage }} / {{ Math.max(1, Math.ceil(totalItems / pageSize)) }} 页</span>
          </div>
          <div class="dept-req-catalog-body">
                  <MdDataTableCard>
          <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="warning" variant="ghost" ref="deptReqProductsColSettingsAnchorRef"
             
             
              @click="deptReqProductsCols.settingsOpen.value = !deptReqProductsCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="deptReqProductsCols.settingsOpen.value"
ref="deptReqProductsColSettingsPopRef"
:class="{ 'is-align-right': deptReqProductsColSettingsPop.align.value === 'right', 'is-align-up': deptReqProductsColSettingsPop.vertical.value === 'up' }"
:style="deptReqProductsColSettingsPop.popStyle.value"
:columns="deptReqProductsCols.columns.value"
:visible-column-count="deptReqProductsCols.visibleColumnCount.value"
@toggle="deptReqProductsCols.setColumnVisible"
@move="deptReqProductsCols.moveColumn"
@reset="deptReqProductsCols.resetColumns()"
@confirm="deptReqProductsCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="deptReqProductsTableRef"
              :data="filteredProducts"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightDeptReqProducts.maxHeight"
              style="width: 100%"
              :empty-text="'暂无可申领商品'"
              @header-dragend="(width: number, oldWidth: number, column: any) => deptReqProductsCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="col0"
                v-if="isDeptReqProductsColVisible('col0')"
                label=""
                v-bind="deptReqProductsColBinding('col0')"
              >
                <template #header>
                  <span class="ulc-th-text"></span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text"><input v-model="row.selected" :disabled="submitting" type="checkbox" /></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="productCode"
                v-if="isDeptReqProductsColVisible('productCode')"
                label="商品编码"
                v-bind="deptReqProductsColBinding('productCode')"
              >
                <template #header>
                  <span class="ulc-th-text">商品编码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productCode }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="productName"
                v-if="isDeptReqProductsColVisible('productName')"
                label="商品名称"
                v-bind="deptReqProductsColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <strong>{{ row.productName }}</strong>
                    <small>{{ row.supplierName }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="spec"
                v-if="isDeptReqProductsColVisible('spec')"
                label="规格型号"
                v-bind="deptReqProductsColBinding('spec')"
              >
                <template #header>
                  <span class="ulc-th-text">规格型号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.specModel }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="col4"
                v-if="isDeptReqProductsColVisible('col4')"
                label="生产厂家"
                v-bind="deptReqProductsColBinding('col4')"
              >
                <template #header>
                  <span class="ulc-th-text">生产厂家</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.manufacturerName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="baseUnit"
                v-if="isDeptReqProductsColVisible('baseUnit')"
                label="基本单位"
                v-bind="deptReqProductsColBinding('baseUnit')"
              >
                <template #header>
                  <span class="ulc-th-text">基本单位</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.baseUnit }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="looseAvailable"
                v-if="isDeptReqProductsColVisible('looseAvailable')"
                label="散货可用"
                v-bind="deptReqProductsColBinding('looseAvailable')"
              >
                <template #header>
                  <span class="ulc-th-text">散货可用</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-joined">{{ row.looseAvailableQty }} {{ row.baseUnit }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageAvailable"
                v-if="isDeptReqProductsColVisible('packageAvailable')"
                label="定数包可用"
                v-bind="deptReqProductsColBinding('packageAvailable')"
              >
                <template #header>
                  <span class="ulc-th-text">定数包可用</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <strong>{{ row.packageAvailableQty }} 包</strong>
                    <small v-if="row.packageQuantity">1 包 = {{ row.packageQuantity }} {{ row.packageUnit }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="defaultRequisition"
                v-if="isDeptReqProductsColVisible('defaultRequisition')"
                label="默认申领"
                v-bind="deptReqProductsColBinding('defaultRequisition')"
              >
                <template #header>
                  <span class="ulc-th-text">默认申领</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text"><el-select v-model="row.mode" popper-class="spd-select-popper" :disabled="submitting" @change="normalizeQuantity(row)">
                      <el-option v-if="row.allowedModes.includes('loose')" label="散货" value="loose" />
                      <el-option v-if="row.allowedModes.includes('quota_package')" label="定数包" value="quota_package" />
                      <el-option v-if="row.allowedModes.includes('high_value')" label="高值耗材" value="high_value" />
                    </el-select></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="requisitionQty"
                v-if="isDeptReqProductsColVisible('requisitionQty')"
                label="申领数量"
                v-bind="deptReqProductsColBinding('requisitionQty')"
              >
                <template #header>
                  <span class="ulc-th-text">申领数量</span>
                </template>
                <template #default="{ row }">
                  <div class="qty-stepper">
                    <SpdButton variant="text" :icon-only="true" aria-label="减少申领数量" :disabled="submitting" @click="stepQuantity(row, -1)">
                      <template #icon><Minus :size="12" /></template>
                    </SpdButton>
                    <input v-integer-quantity v-model.number="row.quantity" type="number" min="1" step="1" aria-label="申领数量" :disabled="submitting" @change="normalizeQuantity(row)" />
                    <SpdButton variant="text" :icon-only="true" aria-label="增加申领数量" :disabled="submitting" @click="stepQuantity(row, 1)">
                      <template #icon><Plus :size="12" /></template>
                    </SpdButton>
                  </div>
                    <small>{{ unitByMode(row) }}</small>
                    <small v-if="row.quantity > availableByMode(row)" class="shortage">超过当前可用库存，按实际需求申领</small>
                </template>
              </el-table-column>
              <el-table-column
                column-key="convertedQty"
                v-if="isDeptReqProductsColVisible('convertedQty')"
                label="本次折算"
                v-bind="deptReqProductsColBinding('convertedQty')"
              >
                <template #header>
                  <span class="ulc-th-text">本次折算</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-joined">{{ baseQtyByMode(row) }} {{ row.baseUnit }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="template"
                v-if="isDeptReqProductsColVisible('template')"
                label="模板"
                v-bind="deptReqProductsColBinding('template')"
              >
                <template #header>
                  <span class="ulc-th-text">模板</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <strong>{{ row.templateCode }}</strong>
                    <small>{{ row.templateName }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="status"
                v-if="isDeptReqProductsColVisible('status')"
                label="状态"
                v-bind="deptReqProductsColBinding('status')"
              >
                <template #header>
                  <span class="ulc-th-text">状态</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ formatStatusText(row.requisitionStatus) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="unitPrice"
                v-if="isDeptReqProductsColVisible('unitPrice')"
                label="单价"
                v-bind="deptReqProductsColBinding('unitPrice')"
              >
                <template #header>
                  <span class="ulc-th-text">单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number">{{ row.unitPrice }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="chargeable"
                v-if="isDeptReqProductsColVisible('chargeable')"
                label="是否收费"
                v-bind="deptReqProductsColBinding('chargeable')"
              >
                <template #header>
                  <span class="ulc-th-text">是否收费</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ Number(row.chargeable) === 1 ? '是' : '否' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="centralized"
                v-if="isDeptReqProductsColVisible('centralized')"
                label="是否集采"
                v-bind="deptReqProductsColBinding('centralized')"
              >
                <template #header>
                  <span class="ulc-th-text">是否集采</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ Number(row.centralized) === 1 ? '是' : '否' }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <!-- 空态优先显示前置条件提示：
                     未选科室 / 未关联收货库房 / 未选供货库房时，
                     说明具体原因，而不是笼统显示「暂无可申领商品」。 -->
                <MdEmptyState :text="error || warehouseSetupMessage || '暂无可申领商品'" />
              </template>
            </el-table>
          </div>
        <template #pagination>
          <MdPagination
            :page="currentPage"
            :total-pages="Math.max(1, Math.ceil(totalItems / pageSize))"
            :total="totalItems"
            :size="pageSize"
            :loading="loading"
            @update:page="changePage"
            @update:size="changePageSize"
          />
        </template>
        </MdDataTableCard>
        </div>
      </div>
      </div>
        </template>

      <!-- 底部标准操作条：取消在左、主动作在右 -->
      <template #footer>
        <div class="dept-req-dialog-footer">
          <span class="dept-req-selected-count">
            <ShoppingCart :size="14" />
            已选 <strong>{{ selectedItems.length }}</strong> 条
          </span>
          <div class="dept-req-dialog-footer__actions">
            <SpdButton label="取消" tone="neutral" :disabled="submitting" @click="requisitionStarted = false">
              <template #icon><X :size="16" /></template>
            </SpdButton>
            <SpdButton label="智能补货" tone="primary" :disabled="loading || optionsLoading || submitting || !!warehouseSetupMessage" @click="openSmartReplenishment">
              <template #icon><AlertTriangle :size="14" /></template>
            </SpdButton>
            <SpdButton label="提交申领" tone="primary" :disabled="loading || submitting || selectedItems.length === 0" @click="submitSelectedRequisitions">
              <template #icon><ShoppingCart :size="14" /></template>
            </SpdButton>
          </div>
        </div>
      </template>
    </BaseModal>

    <!-- ============ 科室申领明细 / 科室申领审批（标准弹窗） ============
         【标准化·重构】原来这里是**自绘**弹窗（.dept-req-modal-backdrop + .dept-req-modal）：
           - 外壳是手写的遮罩 + 卡片，宽度/高度/居中都由本页自己定，
             与全站标准弹窗（Element Plus el-dialog）不是同一套规格；
           - 头部是「标题 + 单号」两行自绘排版，没有左侧 3px 主色竖条，
             也没有标准头部的浅底渐变 + 下边框；
           - 底部操作条只在审批态出现，且用的是自造的 .dept-req-approval-actions
             （蓝色底 + 上边框），与标准底栏（白底 + 1px 上边框 + 按钮右对齐）不一致；
           - 明细表上方还塞了一个「列设置」按钮 —— 弹窗内不放列设置，
             明细表的列在这里是固定的，不需要列显隐面板。
         现在改为标准 <el-dialog>：
           - align-center 居中（垂直 + 水平）；
           - 标准头部：浅色渐变底 + 深色字 + 左侧 3px 主色竖条 + 右上角关闭按钮；
           - 主体：纯白，明细表铺满剩余高度（表体是唯一滚动区）；
           - 底部：标准操作条（白底 + 1px 上边框 + 按钮右对齐）。
         弹窗本体的样式必须放在**全局样式表**
         frontend/src/styles/supply-chain/department-requisition.css，
         因为 el-dialog 默认 append-to-body，scoped 的 data-v 标记命中不到弹窗根节点。 -->
    <BaseModal
      :open="detailOpen"
      :title="approvalMode ? '科室申领审批' : '科室请购明细'"
      subtitle="科室申领"
      size="xl"
      body-max-height="78vh"
      :close-on-overlay="!approvingRequisitionNo"
      @close="closeDetails"
    >
      <template #body>

      <div class="dept-req-detail-body">
        <div class="dept-req-detail-meta">
          <article>
            <span>申领单号</span>
            <strong>{{ activeRequisitionNo || '-' }}</strong>
          </article>
          <article>
            <span>明细条数</span>
            <strong>{{ detailRows.length }} 条</strong>
          </article>
          <article>
            <span>当前状态</span>
            <strong>{{ approvalMode ? '待审批' : '查看明细' }}</strong>
          </article>
        </div>
        <StatusMessage :message="approvalError" tone="error" />
        <MdDataTableCard>
          <div class="ulc-table-wrap">
            <el-table
              ref="deptReqDetailTableRef"
              :data="detailRows"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightDeptReqDetail.maxHeight"
              style="width: 100%"
              :empty-text="'暂无申领明细'"
              @header-dragend="(width: number, oldWidth: number, column: any) => deptReqDetailCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="productCode"
                label="商品编码"
                v-bind="deptReqDetailColBinding('productCode')"
              >
                <template #header>
                  <span class="ulc-th-text">商品编码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productCode || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="productName"
                label="商品名称"
                v-bind="deptReqDetailColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <span>{{ row.productName || '-' }}</span>
                    <small v-if="row.specModel">{{ row.specModel }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="requisitionMode"
                label="申领模式"
                v-bind="deptReqDetailColBinding('requisitionMode')"
              >
                <template #header>
                  <span class="ulc-th-text">申领模式</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.itemType === 'quota_package' ? '定数包' : row.itemType === 'high_value' ? '高值耗材' : '散货' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="template"
                label="模板"
                v-bind="deptReqDetailColBinding('template')"
              >
                <template #header>
                  <span class="ulc-th-text">模板</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.templateCode ? `${row.templateCode} v${row.templateVersion}` : '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="conversion"
                label="换算"
                v-bind="deptReqDetailColBinding('conversion')"
              >
                <template #header>
                  <span class="ulc-th-text">换算</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-joined">{{ row.packageCount ? `${row.packageCount} 包 × ${row.packageQuantity} ${row.packageUnit}` : '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="manufacturer"
                label="厂家"
                v-bind="deptReqDetailColBinding('manufacturer')"
              >
                <template #header>
                  <span class="ulc-th-text">厂家</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.manufacturerName || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="unitPrice"
                label="单价"
                v-bind="deptReqDetailColBinding('unitPrice')"
              >
                <template #header>
                  <span class="ulc-th-text">单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number">{{ money(row.unitPrice) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="col7"
                label="申请数量"
                v-bind="deptReqDetailColBinding('col7')"
              >
                <template #header>
                  <span class="ulc-th-text">申请数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number">{{ row.applyQuantity || 0 }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="approvedQty"
                label="审批数量"
                v-bind="deptReqDetailColBinding('approvedQty')"
              >
                <template #header>
                  <span class="ulc-th-text">审批数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text"><template v-if="approvalFactor(row) > 0 && !Number(row.pickedQuantity)">
                      <input v-model.number="approvalQuantities[Number(row.itemId)]" class="dept-req-approval-quantity"
                        type="number" inputmode="numeric" min="1" step="1" :aria-label="`${row.productCode} 审批数量`"
                        :disabled="!!approvingRequisitionNo" />
                      <small>{{ row.itemType === 'quota_package' ? '包' : row.unit }}</small>
                    </template>
                    <span v-else>沿用申请数量</span></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="fulfillProgress"
                label="履约进度"
                v-bind="deptReqDetailColBinding('fulfillProgress')"
              >
                <template #header>
                  <span class="ulc-th-text">履约进度</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-joined">{{ row.pickedQuantity || 0 }} / {{ row.applyQuantity || 0 }}，剩余 {{ row.remainingQuantity || 0 }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="uniqueCode"
                label="唯一码"
                v-bind="deptReqDetailColBinding('uniqueCode')"
              >
                <template #header>
                  <span class="ulc-th-text">唯一码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.uniqueCodes || (row.itemType === 'high_value' ? '待拣配绑定' : '-') }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="applyAmount"
                label="申请金额"
                v-bind="deptReqDetailColBinding('applyAmount')"
              >
                <template #header>
                  <span class="ulc-th-text">申请金额</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number">{{ money(row.applyAmount) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="registrationNo"
                label="注册证"
                v-bind="deptReqDetailColBinding('registrationNo')"
              >
                <template #header>
                  <span class="ulc-th-text">注册证</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.registrationNo || '-' }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无申领明细" />
              </template>
            </el-table>
          </div>
        </MdDataTableCard>
      </div>
        </template>

      <!-- 底部标准操作条：查看态只放「关闭」，审批态放「取消 / 确认通过」 -->
      <template #footer>
        <div class="dept-req-detail-footer">
          <span v-if="approvalMode" class="dept-req-detail-footer__hint">
            <Info :size="14" />
            审批数量可按需修改；留空或与申请数量一致时沿用申请数量
          </span>
          <div class="dept-req-detail-footer__actions">
            <SpdButton label="关闭" tone="neutral" :disabled="!!approvingRequisitionNo" @click="closeDetails">
              <template #icon><X :size="16" /></template>
            </SpdButton>
            <SpdButton v-if="approvalMode" tone="primary" :disabled="detailLoading || !detailRows.length || !!approvingRequisitionNo"
              @click="confirmApproval">
              {{ approvingRequisitionNo ? '审批中…' : '确认通过' }}
            </SpdButton>
          </div>
        </div>
      </template>
    </BaseModal>

    <BaseModal
      :open="smartOpen"
      title="智能补货分析"
      subtitle="科室申领"
      size="xl"
      body-max-height="78vh"
      cancel-text="取消"
      confirm-text="确认并生成申领单"
      :close-on-overlay="false"
      @close="smartOpen = false"
      @confirm="generateSmartRequisitions"
    >
      <template #body>
      <div class="smart-toolbar">
        <label>
          <span>统计周期</span>
          <!-- 【G2】下拉统一走标准 el-select（单边框）。 -->
          <el-select v-model.number="smartPeriodDays" popper-class="spd-select-popper" :disabled="smartLoading || smartGenerating" @change="openSmartReplenishment">
            <el-option :value="5" label="近 5 天" />
            <el-option :value="7" label="近 7 天" />
            <el-option :value="15" label="近 15 天" />
            <el-option :value="30" label="近 30 天" />
          </el-select>
        </label>
        <span>建议量可调整；来源中心库不足不会截断真实需求。</span>
      </div>
            <MdDataTableCard>
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="deptReqSmartColSettingsAnchorRef"
           
           
            @click="deptReqSmartCols.settingsOpen.value = !deptReqSmartCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="deptReqSmartCols.settingsOpen.value"
ref="deptReqSmartColSettingsPopRef"
:class="{ 'is-align-right': deptReqSmartColSettingsPop.align.value === 'right', 'is-align-up': deptReqSmartColSettingsPop.vertical.value === 'up' }"
:style="deptReqSmartColSettingsPop.popStyle.value"
:columns="deptReqSmartCols.columns.value"
:visible-column-count="deptReqSmartCols.visibleColumnCount.value"
@toggle="deptReqSmartCols.setColumnVisible"
@move="deptReqSmartCols.moveColumn"
@reset="deptReqSmartCols.resetColumns()"
@confirm="deptReqSmartCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="deptReqSmartTableRef"
            :data="smartRows"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightDeptReqSmart.maxHeight"
            style="width: 100%"
            :empty-text="'暂无智能补货建议'"
            @header-dragend="(width: number, oldWidth: number, column: any) => deptReqSmartCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="selection"
              v-if="isDeptReqSmartColVisible('selection')"
              label="选择"
              v-bind="deptReqSmartColBinding('selection')"
            >
              <template #header>
                <span class="ulc-th-text">选择</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text"><input v-model="row.selected" type="checkbox" /></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="deptTarget"
              v-if="isDeptReqSmartColVisible('deptTarget')"
              label="科室 / 目标库"
              v-bind="deptReqSmartColBinding('deptTarget')"
            >
              <template #header>
                <span class="ulc-th-text">科室 / 目标库</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack">
                  <strong>{{ row.deptName }}</strong>
                  <small>{{ row.warehouseName }}</small>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="product"
              v-if="isDeptReqSmartColVisible('product')"
              label="商品"
              v-bind="deptReqSmartColBinding('product')"
            >
              <template #header>
                <span class="ulc-th-text">商品</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack">
                  <strong>{{ row.productName }}</strong>
                  <small>{{ row.productCode }}</small>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="mode"
              v-if="isDeptReqSmartColVisible('mode')"
              label="模式"
              v-bind="deptReqSmartColBinding('mode')"
            >
              <template #header>
                <span class="ulc-th-text">模式</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.itemMode === 'quota_package' ? '定数包' : row.itemMode === 'high_value' ? '高值耗材' : '散货' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="periodicDemand"
              v-if="isDeptReqSmartColVisible('periodicDemand')"
              label="周期需求"
              v-bind="deptReqSmartColBinding('periodicDemand')"
            >
              <template #header>
                <span class="ulc-th-text">周期需求</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-joined">{{ row.periodDemand }} {{ row.baseUnit }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="targetStock"
              v-if="isDeptReqSmartColVisible('targetStock')"
              label="目标库库存"
              v-bind="deptReqSmartColBinding('targetStock')"
            >
              <template #header>
                <span class="ulc-th-text">目标库库存</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-joined">{{ row.currentQty }} {{ row.baseUnit }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="sourceAvailable"
              v-if="isDeptReqSmartColVisible('sourceAvailable')"
              label="来源库可用"
              v-bind="deptReqSmartColBinding('sourceAvailable')"
            >
              <template #header>
                <span class="ulc-th-text">来源库可用</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-joined">{{ row.sourceAvailableQty }} {{ row.baseUnit }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="suggestedRequisition"
              v-if="isDeptReqSmartColVisible('suggestedRequisition')"
              label="建议申领"
              v-bind="deptReqSmartColBinding('suggestedRequisition')"
            >
              <template #header>
                <span class="ulc-th-text">建议申领</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text"><input v-integer-quantity v-model.number="row.recommendedQty" type="number" min="0" step="1" :disabled="!row.selected" />
                <small>{{ row.itemMode === 'quota_package' ? '包' : row.baseUnit }}</small></span>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无智能补货建议" />
            </template>
          </el-table>
        </div>
      </MdDataTableCard>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="smartGenerating" @click="smartOpen = false"></SpdButton>
        <SpdButton tone="primary" :disabled="smartLoading || smartGenerating" @click="generateSmartRequisitions">
          {{ smartGenerating ? '正在生成...' : '确认并生成申领单' }}
        </SpdButton>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
/* =====================================================================
   科室申领 dept-req-page
   ---------------------------------------------------------------------
   视觉沿用采购管理 / 收货验收 / 库存管理的 md-* 设计语言：
     1. 页头改用 MdPageHeader（渐变底 + 白色标题 + 内建刷新）
     2. 查询区由无标签输入条改为「标签 + 控件」网格
     3. 历史单 / 申领目录统一为单卡片 + 段标题 + md 密度表格
     4. 提示条由彩色块改为可扫读的单行提示
   ===================================================================== */
.dept-req-page {
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  min-width: 0;
  max-width: none;
  margin: 0 !important;
  padding: 16px 20px 24px;
  border: 0 !important;
  background: transparent;
  overflow: visible;
}

.dept-req-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

.dept-req-actions {
  display: flex;
  gap: 8px;
}

/* ---------- 历史申领单查询区：Element Plus 中文日期选择器 ----------
   el-date-picker 外壳是 .el-input__wrapper，共享样式表
   styles/components/spd-input.css 已把高度 / 圆角 / 边框 / 字号
   统一到字段令牌（34px / --spd-p-field-radius / 1px 内阴影环 / 基础字号）。
   这里只补两件事：
     1) 选择器撑满栅格列宽（EP 默认是 inline-block，不会跟着 label 走）；
     2) 兜住共享样式表里「原生 input 统一规格」那条通用规则，
        避免内层 input 被画成第二层小框（框中框）。
   三套配色方案都走同一批令牌，无需额外适配。 */
.dept-req-date-picker {
  width: 100%;
}

.dept-req-date-picker .el-input__wrapper {
  width: 100%;
}

.dept-req-actions .btn {
  min-height: 32px;
  padding: 0 14px;
  font-size: var(--spd-font-size-base);
  border-radius: var(--spd-radius-sm, 6px);
}

/* ---------- 提示条 ---------- */
.dept-req-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0;
  padding: 10px 14px;
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius-md, 10px);
  color: var(--md-text-secondary, var(--spd-text-secondary));
}

.dept-req-tags > svg {
  flex-shrink: 0;
  color: var(--md-primary, var(--primary));
}

.dept-req-tags span {
  display: inline-flex;
  align-items: center;
  min-height: 22px;
  padding: 0 8px;
  border-radius: 4px;
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.dept-req-tags .blue {
  background: color-mix(in srgb, var(--md-primary, var(--primary)) 8%, var(--spd-p-bg));
  color: var(--md-primary-deep, var(--spd-p-info-strong));
}

.dept-req-tags .yellow {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning);
}

.dept-req-tags .orange {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-danger-text);
}

/* ---------- 查询区 ---------- */
/* 历史申领单查询区已迁移为统一筛选栏组件 <SpdFilterBar>：
   栅格列数 / 换行规则 / 控件高度 / 标签排版 / 操作区位置
   统一由 styles/components/spd-filter-bar.css 的「标准规则」提供，
   本页不再覆写（原先写死 32px，与标准 --spd-p-field-height 34px 不一致）。 */

.dept-req-submit-btn {
  margin-left: auto;
  border-color: var(--md-primary, var(--primary)) !important;
  background: var(--md-primary, var(--primary)) !important;
  color: var(--spd-p-bg) !important;
}

.dept-req-submit-btn:disabled {
  opacity: 0.55;
}

/* ---------- 列表卡片 ---------- */
.dept-req-table-wrap {
  min-width: 0;
  overflow: auto;
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

/* ---------------------------------------------------------------------
 * 【标准化 · 筛选栏与列表卡片之间留出呼吸间距】
 *
 * 【根因】科室申领的筛选栏（.spd-filter-bar，自带 1px 边框 + 圆角）
 *   与下方列表卡片（.md-table-card，自带 1px 边框 + 圆角）是**紧挨着**的
 *   两个兄弟节点：实测两者的边框间距为 0px，
 *   于是页面上出现「两条贴在一起的横线」，中间没有一点留白，
 *   看起来像「框套框」而不是两个独立区块。
 *
 * 【修法】与全站筛选栏的相邻间距口径一致 —— 用间距令牌 --spd-space-3(12px)：
 *   styles/components/spd-filter-bar.css 里
 *     .spd-filter-bar + .spd-action-bar { margin-top: var(--spd-space-3); }
 *   就是筛选栏与下一个区块之间唯一的间距来源。
 *   筛选栏与列表各自保留自己的边框，两者之间不再「边框贴边框」。
 * ------------------------------------------------------------------- */
.dept-req-history-card > .spd-filter-bar {
  margin-bottom: var(--spd-space-3);
}

.dept-req-section-title {
  position: sticky;
  top: 0;
  z-index: 3;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 14px 16px 12px;
  background: var(--md-bg-card, var(--spd-p-bg));
  border-bottom: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
  color: var(--md-primary, var(--primary));
}

.dept-req-section-title h3 {
  margin: 0;
  color: var(--md-text-heading, var(--spd-text-heading));
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
}

.dept-req-section-title > span {
  margin-left: auto;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-xs);
  font-variant-numeric: tabular-nums;
}

/* 段标题右侧的主操作：新增申领 / 智能补货 */
/* 「新增申领 / 智能生成」按钮：完全服从 SpdButton 统一几何，
   仅保留靠右布局，不再覆盖高度 / 内边距 / 字号 / 圆角。
   ⚠️ 【T4】「新增申领」已移入列表工具条的第一位（与「列设置」同一行、靠左），
      这里必须去掉 margin-left:auto，否则它会被推到工具条最右、
      跑到「列设置」后面，与标准页顺序相反。 */
.dept-req-create-btn,
.dept-req-smart-btn {
  margin-left: auto;
}

/* 工具条里的「新增申领」：靠左，与其它主操作按钮一致 */
.md-table-toolbar-main > .dept-req-create-btn {
  margin-left: 0;
}

/* ---------- 表格：md 密度 ---------- */
.dept-req-table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: var(--spd-font-size-base);
}

.dept-req-table th,
.dept-req-table td {
  padding: 9px 12px;
  max-width: 210px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: middle;
  border-bottom: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
}

.dept-req-table th {
  position: sticky;
  top: 46px;
  z-index: 2;
  background: var(--md-bg-subtle, var(--spd-p-bg-subtle));
  color: var(--md-text-secondary, var(--spd-text-secondary));
  font-size: var(--spd-font-size-table-head);
  font-weight: 700;
  line-height: var(--spd-lh-tight);
}

.dept-req-table td {
  color: var(--md-text, var(--spd-text-primary));
  background: var(--md-bg-card, var(--spd-p-bg));
}

.dept-req-table tbody tr:nth-child(even) td {
  background: color-mix(in srgb, var(--md-bg-subtle, var(--spd-p-bg-subtle)) 46%, var(--spd-p-bg));
}

.dept-req-table tbody tr:hover td {
  background: color-mix(in srgb, var(--md-primary, var(--primary)) 6%, var(--spd-p-bg));
}

.dept-req-table tr.selected td {
  background: color-mix(in srgb, var(--md-primary, var(--primary)) 9%, var(--spd-p-bg)) !important;
}

.dept-req-table tr.low:not(.selected) td {
  background: var(--spd-p-warning-bg) !important;
}

.requisition-order-table {
  min-width: 1180px;
}

.requisition-catalog-table {
  min-width: 1540px;
}

.requisition-catalog-table strong,
.requisition-catalog-table small {
  display: block;
}

.requisition-catalog-table small {
  margin-top: 2px;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
}

.requisition-catalog-table select {
  min-height: 30px;
  padding: 0 8px;
  color: var(--md-text, var(--spd-text-primary));
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
  font-size: var(--spd-font-size-sm);
}

.requisition-catalog-table .shortage {
  color: var(--spd-p-warning-strong);
}

:deep(.hospital-pagination) {
  margin: 0;
  padding: 12px 16px;
  border-top: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
}

/* ---------- 已选清单 ----------
   「请购列表」已改用标准表格卡片（.dept-req-selected-card），
   旧的 .dept-req-selected / .dept-req-selected-list / .selected-* 规则已移除，
   避免两套规格并存。 */

/* ---------- 数量步进器 ---------- */
.qty-stepper {
  display: inline-grid;
  grid-template-columns: 28px 88px 28px;
  align-items: center;
  overflow: hidden;
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
}

.qty-stepper button {
  display: grid;
  place-items: center;
  width: 100%;
  min-width: 0;
  min-height: 30px;
  height: 30px;
  border: 0;
  background: var(--md-bg-subtle, var(--spd-p-bg-subtle));
  cursor: pointer;
}

.qty-stepper button:hover {
  background: color-mix(in srgb, var(--md-primary, var(--primary)) 10%, var(--spd-p-bg));
}

.qty-stepper input {
  box-sizing: border-box;
  width: 88px;
  min-width: 0;
  height: 30px;
  padding: 0 6px;
  border: 0;
  border-inline: 1px solid var(--md-border, var(--spd-border-subtle));
  text-align: center;
  font-size: var(--spd-font-size-base);
  font-variant-numeric: tabular-nums;
}

/* ---------- 明细弹窗（标准 el-dialog） ----------
   【标准化·重构】原来的 .dept-req-modal-backdrop / .dept-req-modal
   （手写遮罩 + 手写卡片）已全部移除，弹窗改用标准 <el-dialog>：
     - 外壳（宽度 / 居中 / 头 / 身 / 底）由**全局样式表**提供，
       因为 el-dialog 默认 append-to-body，scoped 的 data-v 标记命中不到弹窗根节点；
     - 这里只保留**写在模板里的元素**（带作用域标记，可以命中）的排版：
       .dept-req-detail-body / .dept-req-detail-meta / .dept-req-detail-footer
       与审批数量输入框。 */
.dept-req-detail-body {
  display: flex;
  flex-direction: column;
  gap: var(--spd-space-3);
  min-height: 0;
  flex: 1 1 auto;
  width: 100%;
}

/* 弹窗顶部的单据摘要条：申领单号 / 明细条数 / 当前状态 */
.dept-req-detail-meta {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 0;
  padding: 10px 14px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg-subtle);
}

.dept-req-detail-meta article {
  display: grid;
  gap: 3px;
  min-width: 0;
  padding-right: 16px;
}

.dept-req-detail-meta span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.dept-req-detail-meta strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 审批数量输入：与全站字段令牌同高、单边框 */
.dept-req-approval-quantity {
  box-sizing: border-box;
  width: 3.25rem;
  height: var(--spd-p-field-height, 34px);
  min-height: var(--spd-p-field-height, 34px);
  margin-inline-end: 4px;
  padding: 3px 8px;
  border: 1px solid var(--spd-p-field-border, var(--spd-p-info-border));
  border-radius: var(--spd-p-field-radius, 6px);
  background: var(--spd-p-field-bg, var(--spd-p-bg));
  color: var(--spd-p-text);
  font: inherit;
  font-size: var(--spd-font-size-base);
  text-align: center;
  appearance: textfield;
}

.dept-req-approval-quantity::-webkit-inner-spin-button,
.dept-req-approval-quantity::-webkit-outer-spin-button {
  appearance: none;
  margin: 0;
}

.dept-req-approval-quantity:focus-visible {
  outline: 2px solid var(--spd-p-primary);
  outline-offset: 2px;
}

/* 底部标准操作条：提示在左、按钮在右 */
.dept-req-detail-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spd-space-3);
  width: 100%;
}

.dept-req-detail-footer__hint {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.dept-req-detail-footer__actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.requisition-detail-table {
  min-width: 820px;
}

.requisition-detail-table th,
.requisition-detail-table td {
  padding-inline: 8px;
  white-space: normal;
  overflow-wrap: anywhere;
  text-overflow: clip;
}

.requisition-detail-table td small {
  color: var(--spd-p-text-secondary);
}

.requisition-detail-table th {
  top: 0;
}

/* ---------- 智能补货弹窗 ---------- */
/* 智能补货弹窗：放宽、按钮间距加大、表格撑满 */
.dept-req-smart-dialog :deep(.el-dialog) {
  margin: 12px auto !important;
  width: min(1280px, 98vw) !important;
  min-height: 560px;
  max-height: calc(100vh - 24px);
  border-radius: 12px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.dept-req-smart-dialog :deep(.el-dialog__body) {
  padding: 0 !important;
  flex: 1 1 auto;
  min-height: 480px;
  display: flex;
  flex-direction: column;
  background: var(--spd-p-bg);
}

.dept-req-smart-dialog :deep(.el-dialog__header) {
  padding: 14px 22px;
  border-bottom: 1px solid var(--spd-p-bg-muted);
  flex: 0 0 auto;
}

/* 弹窗标题：与标准页一致（22px / 700 / 深色）。
   此前这里写的是 --spd-font-size-xl / 600 / --spd-p-text，
   与标准页（待审批目录、医院目录）的 22px/700 不一致，
   统一改为 --spd-font-size-2xl / 700 / --spd-p-text-strong。 */
.dept-req-smart-dialog :deep(.el-dialog__title) {
  font-size: var(--spd-font-size-2xl);
  font-weight: 700;
  /* 标题文字：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text-strong);
}

.dept-req-smart-dialog :deep(.el-dialog__footer) {
  padding: 12px 22px;
  border-top: 1px solid var(--spd-p-bg-muted);
  flex: 0 0 auto;
}

.dept-req-smart-footer {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 16px;
}

.dept-req-smart-footer .btn {
  min-width: 96px;
  height: 34px;
  padding: 0 18px;
  font-size: var(--spd-font-size-base);
  border-radius: 6px;
}

.smart-toolbar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 10px 22px;
  margin: 0;
  background: var(--spd-p-bg-muted);
  border-bottom: 1px solid var(--spd-p-bg-muted);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.smart-toolbar label {
  display: flex;
  align-items: center;
  gap: 8px;
}

.smart-toolbar select {
  min-height: 30px;
  padding: 0 10px;
  border: 1px solid var(--spd-p-border);
  border-radius: 5px;
  font: inherit;
  font-size: var(--spd-font-size-sm);
  background: var(--spd-p-bg);
  /* 输入文字：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
}

.smart-toolbar span {
  color: var(--spd-p-text-secondary);
}

.smart-table-wrap {
  flex: 1 1 auto;
  min-height: 420px;
  overflow: auto;
  margin: 0;
  border: none;
  border-radius: 0;
  background: var(--spd-p-bg);
}

.smart-table {
  min-width: 980px;
}

.smart-table td strong,
.smart-table td small {
  display: block;
}

.smart-table td input[type='number'] {
  width: 90px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.smart-table .shortage {
  color: var(--spd-p-warning-text);
  font-weight: 600;
}

/* ---------- 响应式 ---------- */
@media (max-width: 760px) {
  .dept-req-page {
    padding: 12px 12px 20px;
  }

  .dept-req-submit-btn {
    margin-left: 0;
  }
}

/* =====================================================================
   新增申领弹窗（标准弹窗）
   ---------------------------------------------------------------------
   【为什么这里只剩「插槽内容」样式，弹窗本体样式在全局样式表】
   <el-dialog> 默认 append-to-body，弹窗根节点被 teleport 到 <body>，
   Vue 的 scoped 标记（data-v-xxx）**不会**加到子组件根节点上，
   因此 `.dept-req-standard-dialog.el-dialog[data-v-xxx]` 永远匹配不到弹窗本体。
   弹窗本体（宽度 / 居中 / 头 / 身 / 底）统一放在全局样式表
   frontend/src/styles/supply-chain/department-requisition.css
   （由 styles/main.css 引入），按本页专有类名 .dept-req-standard-dialog 限定作用域。

   这里只保留**写在模板里的元素**（带作用域标记，可以命中）的排版：
     - .dept-req-dialog-head：标准头内容（标题 + 副标题 + 关闭按钮）
     - .dept-req-dialog-body：弹窗主体的纵向布局
     - .dept-req-form-grid：申领条件表单栅格
     - .dept-req-selected-card：已选清单的标准表格卡片
     - .dept-req-dialog-footer：底部标准操作条
   ===================================================================== */

/* 头部内容：左侧标题组 + 右侧关闭按钮
   浅底 / 深色字 / 3px 主色竖条由全局样式表提供（同标准页 .receiving-dialog-head）。 */
.dept-req-dialog-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  width: 100%;
}

.dept-req-dialog-head p {
  margin: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
}

.dept-req-dialog-head h3 {
  margin: 2px 0 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-2xl);
  font-weight: 700;
}

/* 弹窗主体：表单 → 摘要 → 筛选 → 已选清单 → 目录表，纵向分配高度 */
.dept-req-dialog-body {
  display: flex;
  flex-direction: column;
  gap: var(--spd-space-3);
  min-height: 0;
  flex: 1 1 auto;
}

/* ---------------------------------------------------------------------
 * 【标准化 · 弹窗主体的 flex 高度链】
 * ---------------------------------------------------------------------
 * 【根因】弹窗的滚动区是 .el-dialog__body，它被共享样式表写成
 *   .dept-req-standard-dialog .el-dialog__body { flex: 1 1 auto; overflow-y: auto }
 * 但**没有写 display: flex** —— 它是 block 容器。
 * 于是：
 *   · .dept-req-dialog-body 的 `flex: 1 1 auto` 在 block 父级里**完全无效**
 *     （block 父级不参与 flex 布局，子元素的 flex 属性不参与高度分配）；
 *   · .dept-req-dialog-body 的高度 = 内容的自然高度（申领条件 + 摘要 + 筛选
 *     + 已选清单 + 目录表全部加起来），而不是「弹窗可用高度」；
 *   · 结果：.el-dialog__body 的 scrollHeight > clientHeight，
 *     弹窗主体自己出现滚动条，目录表被挤到视口下方、需要滚动才看得见，
 *     用户报的「弹窗内容被截断看不全」就是这个现象。
 *
 * 【修法】把 .el-dialog__body 变成纵向 flex 列：
 *   · .dept-req-dialog-body 因此真正拿到「弹窗可用高度」；
 *   · 目录块（flex: 1 1 auto; min-height: 0）吃掉剩余高度；
 *   · 目录表体（.ulc-table-wrap）成为弹窗内唯一的滚动区；
 *   · 弹窗主体本身不再出现滚动条（内容放不下时由目录表体滚动承担）。
 *
 * 【为什么用 :global()】el-dialog 用了 append-to-body，弹窗根节点与
 * .el-dialog__body 都不在本组件模板里，scoped 的 data-v 标记命中不到。
 * 特异度必须高于共享样式表的 `.dept-req-standard-dialog .el-dialog__body`
 * （0,2,0），这里用 `.el-dialog.dept-req-standard-dialog .el-dialog__body`
 * （0,3,0）稳定压过它，不依赖源码顺序。
 * --------------------------------------------------------------------- */
:global(.el-dialog.dept-req-standard-dialog .el-dialog__body) {
  display: flex !important;
  flex-direction: column !important;
}

/* =============================================================================
   弹窗本体的高度
   ---------------------------------------------------------------------
   【为什么要写死高度】
     弹窗内容是「申领条件 + 摘要 + 商品检索 + 请购列表 + 目录表」五段，
     每一段的高度都随数据变化。若弹窗高度由内容决定（height: auto），
     目录表这一段就没有可分配的空间 —— 高度链（flex-basis: 0）会整体塌缩，
     目录表只剩 2px，用户看到的是「弹窗里什么都没有」。

   【口径与全站标准大弹窗一致】
     styles/supply-chain/receiving-acceptance.css 里的
       .receiving-approve-dialog.el-dialog {
         height: min(88vh, 1000px) !important;
         max-height: min(calc(100vh - 96px), 1000px) !important;
       }
     本弹窗沿用同一口径：固定 88vh（上限 1000px），
     目录表吃掉剩余空间，表体成为弹窗内唯一的滚动区。

   【为什么用 :global()】
     el-dialog 默认 append-to-body，弹窗根节点被 teleport 到 <body>，
     Vue 的 scoped 标记不会加到子组件根节点上，
     写在 scoped 块里的 `.dept-req-standard-dialog.el-dialog[data-v-x]`
     永远匹配不到弹窗本体。
   --------------------------------------------------------------------- */
:global(.el-dialog.dept-req-standard-dialog.el-dialog) {
  height: min(88vh, 1000px) !important;
  max-height: min(calc(100vh - 96px), 1000px) !important;
}

/* 申领条件：标准表单栅格（标签在控件上方，与筛选栏同一套标签排版） */
.dept-req-form-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: var(--spd-space-3) var(--spd-space-4);
  flex: 0 0 auto;
}

.dept-req-form-grid > label {
  display: grid;
  gap: 5px;
  min-width: 0;
  align-content: start;
}

.dept-req-form-grid > label > span {
  color: var(--spd-p-field-label, var(--spd-p-text-secondary));
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  line-height: var(--spd-lh-base);
}

/* 表单内的下拉 / 输入框：与全站字段令牌等高同形（34px / 单边框） */
.dept-req-form-grid .el-select {
  width: 100%;
}

.dept-req-form-grid .el-select__wrapper,
.dept-req-form-grid .el-input__wrapper {
  box-sizing: border-box;
  width: 100%;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  border-radius: var(--spd-p-field-radius);
  font-size: var(--spd-font-size-base);
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset;
}

/* 已选清单：标准表格卡片（外框 + 工具条标题） */
.dept-req-selected-card {
  flex: 0 0 auto;
  /* 【标准化】请购列表内部滚动：
     el-table 用 :max-height="190" 让**表体**滚动、表头固定，
     卡片本身不再需要 max-height / 内部滚动容器，
     这样「已选清单」再多也不会把弹窗主体撑出滚动条。 */
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-p-radius-md, 10px);
  background: var(--spd-p-bg);
  overflow: hidden;
}

.dept-req-selected-card-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 8px 14px;
  border-bottom: 1px solid var(--spd-p-border-subtle, var(--spd-p-border));
  background: var(--spd-p-bg-muted);
}

.dept-req-selected-card-head strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.dept-req-selected-card-head span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
}

/* 已选清单里的数量步进器 */
.dept-req-selected-card .qty-stepper {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--spd-p-border);
  border-radius: 4px;
  overflow: hidden;
}

.dept-req-selected-card .qty-stepper .spd-btn {
  width: 22px;
  min-width: 22px;
  height: 22px;
  min-height: 22px;
  background: transparent;
  border: none;
  color: var(--spd-p-text-secondary);
}

.dept-req-selected-card .qty-stepper input {
  width: 56px;
  height: 22px;
  border: none;
  border-left: 1px solid var(--spd-p-border);
  border-right: 1px solid var(--spd-p-border);
  text-align: center;
  font-size: var(--spd-font-size-base);
  font-variant-numeric: tabular-nums;
}

/* 底部标准操作条：左「已选计数」+ 右「取消 / 智能补货 / 提交申领」 */
.dept-req-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--spd-space-3);
  width: 100%;
}

.dept-req-dialog-footer__actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.dept-req-selected-count {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0 10px;
  height: 28px;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-info-strong);
  background: var(--spd-p-info-bg);
  border-radius: 14px;
}

.dept-req-selected-count strong {
  color: var(--spd-p-info-strong);
  font-weight: 700;
}

/* 摘要条：单行小字，浅色背景 */
.dept-req-summary {
  flex: 0 0 auto;
  padding: 8px 12px;
  background: var(--spd-p-bg-muted);
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-secondary);
  display: flex;
  align-items: center;
  gap: 6px;
  border-radius: 6px;
}

.dept-req-summary-ok {
  color: var(--spd-p-success-strong);
  background: var(--spd-p-primary-bg);
  padding: 4px 10px;
  border-radius: 4px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.dept-req-summary-hint {
  color: var(--spd-p-text-secondary);
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 已选清单的旧浅蓝面板样式（.dept-req-selected / .dept-req-selected-list）
   已随「请购列表」改用标准表格卡片（.dept-req-selected-card）一并移除，
   避免两套规格并存。 */

/* 目录：占大头 */
.dept-req-catalog {
  /* flex-basis: 0 —— 高度完全由弹窗主体的剩余空间决定（详见下方高度链注释）。 */
  flex: 1 1 0;
  /* 【标准化】目录块**可伸缩**（min-height: 0），高度完全交给 flex 分配。
     为什么不能写成 min-height: 320px：
       弹窗里「申领条件 + 摘要 + 筛选 + 请购列表」都是可增高的内容，
       目录块若写死 320px，弹窗主体（.el-dialog__body）就会被撑出滚动条，
       底部操作条被推到视口外。
       目录表是否被裁切，由**表格宿主自身**兜底：
       useFillHeightTable 已把本表的 minHeight 降到 120px，
       表格高度 = 宿主可视高度，永远装得下；行多了由表体自身滚动。 */
  min-height: 0;
  display: flex;
  flex-direction: column;
  margin: 0;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-p-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
  overflow: hidden;
}

/* 弹窗内目录的最小高度：用 :deep() 提高特异度，
   压过 styles/supply-chain/department-requisition.css 里
   `.dept-req-standard-dialog .dept-req-catalog { min-height: 260px }`。
   （那条规则与本页 scoped 规则特异度相同（都是 0,2,0），
     靠源码顺序决胜在构建产物里并不可靠。）

   【为什么是 0】
     目录块可伸缩，高度交给 flex 分配，弹窗内容多时由弹窗主体兜底滚动，
     不会把底部操作条顶出视口。
     目录表本身不会被裁切：本页已把该表的 useFillHeightTable.minHeight
     降到 120px，表格高度 = 宿主可视高度，永远装得下。 */
.dept-req-standard-dialog :deep(.dept-req-catalog) {
  min-height: 0;
}

.dept-req-catalog-head {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 16px;
  background: var(--spd-p-bg-muted);
  border-bottom: 1px solid var(--spd-p-bg-muted);
}

.dept-req-catalog-head h3 {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
  /* 标题文字：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
}

.dept-req-catalog-head h3 svg {
  color: var(--spd-p-info);
}

.dept-req-catalog-meta {
  font-size: var(--spd-font-size-xs);
  color: var(--spd-p-text-muted);
  font-variant-numeric: tabular-nums;
}

/* ---------------------------------------------------------------------
 * 【标准化 · 弹窗内目录卡片的高度链】
 * ---------------------------------------------------------------------
 * 【真实 DOM 层级】弹窗里目录这一段的层级是：
 *   .dept-req-catalog
 *     └─ .dept-req-catalog-body
 *          └─ .md-table-card
 *               ├─ .md-table-toolbar
 *               ├─ .md-table-wrap        ← flex: 1 1 auto
 *               │    └─ .ulc-table-wrap   ← 真正的表格宿主
 *               └─ .md-pagination
 * .md-table-wrap / .ulc-table-wrap 是子组件内部的节点（要 :deep 穿透），
 * .md-table-card 本身来自 MdDataTableCard 子组件（也要 :deep）。
 *
 * 【为什么要接这条链】
 *   全局样式 global-standards.override.css 写了
 *     .spd-unified-list .md-table-card { min-height: 320px !important }
 *   弹窗根节点挂着 .spd-unified-list，于是弹窗内的目录卡片被强制
 *   「至少 320px 高」。叠加「申领条件 + 摘要 + 筛选 + 已选清单」之后，
 *   弹窗主体内容超出可用高度 → 主体出现滚动条、目录表被挤到下面看不全。
 *   这里在弹窗内解除这个下限（min-height: 0），
 *   高度完全交给 flex 分配，目录表体成为弹窗内唯一的滚动区。
 *
 * 【为什么写 !important】
 *   上面那条全局规则带 !important，普通声明压不住它；
 *   而这里必须解除下限，否则高度链断在第一环。
 * --------------------------------------------------------------------- */
/* =============================================================================
   【标准化 · 弹窗内目录卡片的高度链】
   ---------------------------------------------------------------------
   【真实 DOM 层级】弹窗里目录这一段的层级是：
     .dept-req-catalog
       └─ .dept-req-catalog-body
            └─ .md-table-card
               ├─ .md-table-toolbar
               ├─ .md-table-wrap        ← flex: 1 1 0
               │    └─ .ulc-table-wrap   ← 真正的表格宿主
               └─ .md-pagination
   .md-table-wrap / .ulc-table-wrap 是子组件内部的节点（要 :deep 穿透），
   .md-table-card 本身来自 MdDataTableCard 子组件（也要 :deep）。

   【为什么整条链都用 flex-basis: 0（而不是 auto）】
     目录表（el-table）的 max-height 由 useFillHeightTable 给出，
     它的取值是「表格宿主的可视高度」—— 即宿主高，表格就高。
     如果宿主的 flex-basis 是 auto（= 内容高度），就出现了**循环依赖**：
       宿主高度 ← 表格内容高度 ← 表格 max-height ← 宿主高度
     结果整条链收敛到最小值（表里看到 120px），
     目录表被压成「表头 + 一行半」，后面的商品根本点不到。

     把这条链上的每一环都改成 flex-basis: 0（配合 flex-grow: 1），
     高度就完全由**父级的剩余空间**决定，与表格内容无关：
       弹窗主体剩余空间 → 目录块 → 目录卡片 → md-table-wrap → ulc-table-wrap
     此时宿主高度是「空间驱动」的确定值，useFillHeightTable 量到的就是
     真正可用的高度，表格高度 = 宿主高度，**恒不越界**。
     行数超过时由 el-table 的表体自身滚动。

   【为什么写 !important】
     全局样式表 index.css / global-standards.override.css 里写了
       .spd-unified-list .md-table-card { min-height: 320px !important }
       .spd-unified-list .md-table-wrap { min-height: 0 !important }
       .spd-unified-list .md-table-card > .ulc-table-wrap { min-height: 0 !important }
     弹窗根节点挂着 .spd-unified-list，不带 !important 压不住它们。
   --------------------------------------------------------------------- */
.dept-req-catalog :deep(.dept-req-catalog-body) {
  flex: 1 1 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.dept-req-catalog :deep(.md-table-card) {
  flex: 1 1 0;
  /* !important：压过全局 global-standards.override.css 的
     `.spd-unified-list .md-table-card { min-height: 320px !important }`。
     解除后高度交给 flex 分配，避免目录卡片在弹窗里被撑成固定高度、
     把弹窗主体顶出滚动条。 */
  min-height: 0 !important;
  display: flex;
  flex-direction: column;
}

.dept-req-catalog :deep(.md-table-wrap) {
  flex: 1 1 0;
  /* 目录表的下限已经由 useFillHeightTable 的 minHeight(120) 接管，
     这里保持同一口径，避免两层下限互相打架。
     带 !important：全局样式表 index.css 里写了
       .spd-unified-list .md-table-wrap { min-height: 0 !important } */
  min-height: 120px !important;
  display: flex;
  flex-direction: column;
}

.dept-req-catalog :deep(.ulc-table-wrap) {
  flex: 1 1 0;
  /* 表格宿主：flex-basis: 0 表示高度完全由父级剩余空间决定，
     不再受表格自身内容高度影响 —— 这是解开「宿主 ↔ 表格」循环依赖的关键。
     120px 下限与 useFillHeightTable 的 minHeight(120) 同一口径，
     保证目录表至少露出几行。
     带 !important：全局样式表 index.css 里写了
       .spd-unified-list .md-table-card > .ulc-table-wrap { min-height: 0 !important } */
  min-height: 120px !important;
}

/* 目录块：flex-basis: 0，高度完全由弹窗主体的剩余空间决定。 */
.dept-req-standard-dialog :deep(.dept-req-catalog) {
  flex: 1 1 0;
  min-height: 0 !important;
}

.dept-req-catalog-body {
  flex: 1 1 0;
  min-height: 0;
  /* 【标准化】目录表体是弹窗内唯一的滚动区。
     这里不再画任何原生 <table> 样式 —— 目录表已统一为 Element Plus
     的 <el-table class="ulc-table">，表头底色 / 字重 / 换行规则
     全部由 styles/list/unified-list.css 统一提供（主色实底 + 加粗白字）。
     旧的 .dept-req-catalog-body thead th { background: var(--spd-p-bg) }
     是一套「原生表格」写法，若继续保留会与 Element Plus 渲染出来的
     thead th 叠加，出现「主色表头被刷成白底」的回归风险。 */
  overflow: hidden;
  padding: 0;
}

/* ---------- 数字列：居中 + 等宽数字 ----------
   与统一列表标准一致：金额 / 数量类单元格与普通列一样**居中**，
   数字使用等宽字体，便于纵向比对。
   具体样式统一由 styles/list/unified-list.css 的 .ulc-number 提供，
   这里不再重复定义，避免各页面出现不同的对齐口径。 */
</style>

