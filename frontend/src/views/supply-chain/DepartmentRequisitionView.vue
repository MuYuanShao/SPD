<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { AlertTriangle, ArrowLeft, Eye, History, Info, Minus, Plus, RotateCcw, Search, ShoppingCart, UserPlus, X } from '@lucide/vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import BaseModal from '../../components/common/BaseModal.vue'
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


const removingSelectedDetail = ref(false)


interface RequisitionCatalogItem extends DepartmentRequisitionCatalogRow {
  factoryBarcode?: string
  factoryVersionId?: number
  factoryScan?: string
  selected: boolean
  quantity: number | string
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
// 目录和请购列表共用同一条响应式记录，翻页后仍能调整或移除已选商品。
const quantityDrafts = reactive(new Map<string, RequisitionCatalogItem>())
let smartRequestVersion = 0
let draftScope = ''
let catalogRequestVersion = 0
let warehouseRequestVersion = 0

function draftKey(row: DepartmentRequisitionCatalogRow) {
  return JSON.stringify([row.productCode, row.sourceWarehouseId, row.templateCode])
}

function clearQuantityDrafts() {
  catalogRequestVersion++
  quantityDrafts.clear()
  draftScope = ''
  smartRequestVersion++
  smartLoading.value = false
  smartOpen.value = false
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
const showMoreHistory = ref(false)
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
  if (!sourceWarehouses.value.length) return '暂无可用的本院区供货库或跨院区授权，请联系库房管理员'
  if (!filters.sourceWarehouseId) return '有多个可用供货库房，请选择本次从哪个库房发货'
  return ''
})
const selectedItems = computed(() => Array.from(quantityDrafts.values()).filter(item => item.selected))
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
    smartRequestVersion++
    smartLoading.value = false
    smartOpen.value = false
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
    // 只为离开当前页的已勾选或编辑过的行保留草稿。
    for (const item of products.value) {
      if (!item.selected && item.quantity === 1 && item.mode === item.defaultMode) quantityDrafts.delete(draftKey(item))
    }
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
      const item = { ...row, allowedModes, selected: draft?.selected ?? false, quantity: draft?.quantity ?? 1, mode,
        factoryBarcode: draft?.factoryBarcode, factoryVersionId: draft?.factoryVersionId, factoryScan: draft?.factoryScan }
      if (draft && draft.mode !== mode) normalizeQuantity(item)
      quantityDrafts.set(draftKey(row), item)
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
  if (submitting.value) return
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

async function searchCatalog() {
  if (submitting.value) return
  if (optionsLoading.value) {
    notify.warning('正在加载科室库房信息，请稍候')
    return
  }
  if (warehouseSetupMessage.value) {
    notify.warning(warehouseSetupMessage.value, { duration: 6000 })
    return
  }
  currentPage.value = 1
  const pending = loadCatalog()
  const request = catalogRequestVersion
  await pending
  if (request === catalogRequestVersion && !products.value.length && !error.value) {
    notify.warning('当前条件下暂无可申领商品，请调整筛选条件', { duration: 6000 })
  }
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
  if (item.mode === 'high_value') return '件'
  return item.mode === 'quota_package' ? '包' : item.baseUnit
}

function modeLabel(mode: RequisitionMode) {
  if (mode === 'quota_package') return '定数包'
  if (mode === 'high_value') return '高值耗材'
  return '散货'
}

function baseQtyByMode(item: RequisitionCatalogItem) {
  if (item.mode === 'quota_package') {
    return Number(item.packageQuantity || item.conversionRate || 1) * Number(item.quantity || 1)
  }
  return Number(item.quantity || 1)
}

function chooseFactory(item: RequisitionCatalogItem, barcode = '') {
  const level = item.factoryPackaging?.levels.find(l => l.barcodes.includes(barcode))
  if (barcode && !level) {
    notify.warning('条码与该商品的当前原厂包装不匹配，请重新扫码')
    return
  }
  item.factoryBarcode = barcode
  item.factoryVersionId = level ? item.factoryPackaging?.versionId : undefined
  item.factoryScan = ''
  item.quantity = level?.baseQty ?? 1
  syncDraft(item)
}

function changeMode(item: RequisitionCatalogItem) {
  if (item.factoryBarcode || item.factoryScan) chooseFactory(item)
  normalizeQuantity(item)
  syncDraft(item)
}

function stepQuantity(item: RequisitionCatalogItem, delta: number) {
  const level = item.factoryPackaging?.levels.find(l => l.barcodes.includes(item.factoryBarcode || ''))
  const minimum = !item.factoryPackaging?.allowPartial && level ? level.baseQty : 1
  item.quantity = Math.max(minimum, Number(item.quantity || minimum) + delta * minimum)
  normalizeQuantity(item)
  syncDraft(item)
}

function syncDraft(item: RequisitionCatalogItem) {
  const draft = quantityDrafts.get(draftKey(item))
  if (!draft) return
  Object.assign(draft, item)
}

function normalizeQuantity(item: RequisitionCatalogItem) {
  const quantity = item.quantity
  const invalidInteger = quantity !== '' && quantity !== null && quantity !== undefined && !Number.isInteger(Number(quantity))
  if (quantity === '' || quantity === null || quantity === undefined) {
    item.quantity = ''
    return
  }
  item.quantity = Number.isFinite(Number(quantity)) && Number(quantity) > 0 ? Number(quantity) : 1
  if (invalidInteger) error.value = "申领数量必须为整数，不支持小数"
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
  if (selectedItems.value.some(item => !item.quantity || !Number.isInteger(Number(item.quantity)) || Number(item.quantity) <= 0)) {
    notify.warning("申领数量必须为正整数，不支持小数")
    return
  }
  for (const item of selectedItems.value) {
    if (item.mode !== 'loose') continue
    if (item.factoryScan?.trim()) return notify.warning('请先按回车确认原厂条码或清空扫码框')
    if (!item.factoryBarcode) continue
    const level = item.factoryPackaging?.levels.find(l => l.barcodes.includes(item.factoryBarcode!))
    if (!level || item.factoryVersionId !== item.factoryPackaging?.versionId)
      return notify.warning(item.productName + ' 的原厂包装已变更，请重新选择包装')
    if (!item.factoryPackaging?.allowPartial && Number(item.quantity) % level.baseQty)
      return notify.warning(item.productName + ' 须按整' + level.unit + '申领，请输入 ' + level.baseQty + ' 的整数倍')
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
      } else if (item.mode === 'loose' && item.factoryBarcode) {
        payload.factoryVersionId = item.factoryVersionId
        payload.factoryBarcode = item.factoryBarcode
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
    if (result.warning) notify.warning(String(result.warning))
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

function setProductSelected(row: RequisitionCatalogItem, checked: boolean) {
  row.selected = checked
  const key = draftKey(row)
  const draft = quantityDrafts.get(key)
  if (draft) {
    Object.assign(draft, row, { selected: checked })
  } else {
    quantityDrafts.set(key, { ...row, selected: checked })
  }
}
function toggleAllProducts(event: Event) {
  const checked = (event.target as HTMLInputElement).checked
  products.value.forEach((item) => {
    setProductSelected(item, checked)
  })
}

async function openSmartReplenishment() {
  if (warehouseSetupMessage.value) {
    notify.warning(warehouseSetupMessage.value, { duration: 6000 })
    return
  }
  const deptCode = selectedDepartment.value?.deptCode
  if (!deptCode) {
    notify.warning('请先选择科室', { duration: 6000 })
    return
  }
  const request = ++smartRequestVersion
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
    if (request !== smartRequestVersion) return
    smartAnalysisId.value = result.analysisId
    smartRows.value = result.rows.map((row) => ({ ...row, selected: Number(row.recommendedQty || 0) > 0 }))
  } catch (err) {
    if (request !== smartRequestVersion) return
    notifyError(resolveErrorMessage(err, '智能补货分析失败'))
    smartOpen.value = false
  } finally {
    if (request === smartRequestVersion) smartLoading.value = false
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
    if (result.warnings?.length) notify.warning(result.warnings.join('；'))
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
    mode: ''
  })
  currentPage.value = 1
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
  { key: 'col0', label: '', width: 52, visible: true, weight: 1, minWidth: 52, maxWidth: 52 },
  { key: 'productCode', label: '商品编码', width: 150, visible: true, weight: 2, minWidth: 140, maxWidth: 240 },
  { key: 'productName', label: '商品名称', width: 240, visible: true, weight: 3, minWidth: 220, maxWidth: 360 },
  { key: 'specModel', label: '规格型号', width: 180, visible: true, weight: 2, minWidth: 160, maxWidth: 280 },
  { key: 'manufacturerName', label: '生产厂家', width: 200, visible: true, weight: 2, minWidth: 180, maxWidth: 300 },
  { key: 'supplierName', label: '供应商', width: 180, visible: true, weight: 2, minWidth: 160, maxWidth: 280 },
  { key: 'baseUnit', label: '基本单位', width: 110, visible: true, weight: 1, minWidth: 100, maxWidth: 160 },
  { key: 'purchaseUnit', label: '采购单位', width: 110, visible: true, weight: 1, minWidth: 100, maxWidth: 160 },
  { key: 'conversionRate', label: '换算比例', width: 120, visible: true, weight: 1, minWidth: 110, maxWidth: 180 },
  { key: 'unitPrice', label: '单价', width: 120, visible: true, weight: 1, minWidth: 110, maxWidth: 180 },
  { key: 'requisitionStatus', label: '目录状态', width: 120, visible: true, weight: 1, minWidth: 110, maxWidth: 180 },
  { key: 'chargeable', label: '是否收费', width: 110, visible: true, weight: 1, minWidth: 100, maxWidth: 160 },
  { key: 'centralized', label: '是否集采', width: 110, visible: true, weight: 1, minWidth: 100, maxWidth: 160 },
  { key: 'highValue', label: '高值耗材', width: 110, visible: true, weight: 1, minWidth: 100, maxWidth: 160 },
  { key: 'quotaManaged', label: '定数管理', width: 110, visible: true, weight: 1, minWidth: 100, maxWidth: 160 },
  { key: 'templateCode', label: '模板编码', width: 150, visible: true, weight: 2, minWidth: 140, maxWidth: 240 },
  { key: 'templateName', label: '模板名称', width: 180, visible: true, weight: 2, minWidth: 160, maxWidth: 280 },
  { key: 'packageQuantity', label: '每包数量', width: 120, visible: true, weight: 1, minWidth: 110, maxWidth: 180 },
  { key: 'packageUnit', label: '包单位', width: 110, visible: true, weight: 1, minWidth: 100, maxWidth: 160 },
  { key: 'looseAvailableQty', label: '散货可用', width: 120, visible: true, weight: 1, minWidth: 110, maxWidth: 180 },
  { key: 'packageAvailableQty', label: '定数包可用', width: 130, visible: true, weight: 1, minWidth: 120, maxWidth: 200 },
  { key: 'uniqueCodeAvailableQty', label: '唯一码可用', width: 130, visible: true, weight: 1, minWidth: 120, maxWidth: 200 },
  { key: 'defaultMode', label: '默认申领形式', width: 150, visible: true, weight: 2, minWidth: 140, maxWidth: 240 },
  { key: 'allowedModes', label: '可用申领形式', width: 170, visible: true, weight: 2, minWidth: 160, maxWidth: 260 },
  { key: 'available', label: '可用库存', width: 140, visible: true, weight: 2, minWidth: 130, maxWidth: 200 },
  { key: 'defaultRequisition', label: '申领形式', width: 150, visible: true, weight: 2, minWidth: 140, maxWidth: 220 },
  { key: 'requisitionQty', label: '申领数量', width: 190, visible: true, weight: 3, minWidth: 180, maxWidth: 260 }
]

const deptReqProductsCols = useListColumns({
  storageKey: 'spd-dept-req-products-cols-v5',
  defaults: DEPTREQPRODUCTS_COL_DEFAULTS,
  fitMode: 'fixed',
  reservedWidth: 4
})

const deptReqProductsTableRef = deptReqProductsCols.tableRef
const fillHeightDeptReqProducts = useFillHeightTable({ tableRef: deptReqProductsTableRef })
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
const isDeptReqDetailColVisible = (key: string) => deptReqDetailCols.isColumnVisible(key)
const deptReqDetailColBinding = (key: string) => deptReqDetailCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const deptReqDetailColSettingsAnchorRef = ref<HTMLElement | null>(null)
const deptReqDetailColSettingsPopRef = ref<HTMLElement | null>(null)
const deptReqDetailColSettingsPop = useColSettingsPopover({
  open: deptReqDetailCols.settingsOpen,
  anchorRef: deptReqDetailColSettingsAnchorRef,
  popRef: deptReqDetailColSettingsPopRef
})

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
        <SpdFilterBar role="search" aria-label="历史申领单查询" collapsible :expanded="showMoreHistory" @submit="submitHistoryFilters" @reset="resetHistoryFilters" @toggle="(v: boolean) => { showMoreHistory = v }">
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
            <el-select v-model="historyFilters.status" popper-class="spd-select-popper" placeholder="全部状态">
              <el-option label="全部状态" value="" />
              <el-option v-for="status in historyStatuses" :key="status" :label="formatStatusText(status)" :value="status" />
            </el-select>
          </label>
          <template v-if="showMoreHistory">
          <label><span>科室</span><input v-model.trim="historyFilters.deptName" class="md-input" type="search" placeholder="输入科室名称" /></label>
          <label><span>申领单号</span><input v-model.trim="historyFilters.requisitionNo" class="md-input" type="search" placeholder="输入申领单号" /></label>
          <label>
            <span>排序</span>
            <el-select v-model="historyFilters.sort" popper-class="spd-select-popper" placeholder="请选择排序" @change="applyHistoryFilters">
              <el-option label="申领时间从新到旧" value="timeDesc" />
              <el-option label="申领时间从旧到新" value="timeAsc" />
              <el-option label="科室名称升序" value="departmentAsc" />
              <el-option label="科室名称降序" value="departmentDesc" />
            </el-select>
          </label>
          </template>
        </SpdFilterBar>
        <StatusMessage :message="historyFilterError" tone="error" role="alert" />
      <MdDataTableCard>
        <template #toolbar>
        <SpdButton v-if="canCreateRequisition" tone="primary" @click="startRequisition"><template #icon><UserPlus :size="16" /></template>新增申领</SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="deptReqOrdersColSettingsAnchorRef" @click="deptReqOrdersCols.settingsOpen.value = !deptReqOrdersCols.settingsOpen.value">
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
            v-loading="loading"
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
                <SpdStatusChip dot :tone="row.status === 'pending_approval' || row.status === 'pending' ? 'warning' : row.status === 'picked' ? 'success' : row.status === 'partial_picked' ? 'info' : row.status === 'rejected' || row.status === 'cancelled' ? 'danger' : row.status === 'approved' ? 'success' : 'neutral'" :label="formatStatusText(row.status)" />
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
                <SpdButton tone="info" @click="openDetails(row.bizNo)"><template #icon><Eye :size="14" /></template>查看明细</SpdButton>
                <SpdButton v-if="canApproveRequisition && row.status === 'pending_approval'" tone="success" :disabled="!!approvingRequisitionNo" @click="approveRequisition(row)">{{ approvingRequisitionNo === row.bizNo ? '审批中…' : '审批通过' }}</SpdButton>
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

    <BaseModal
      :open="requisitionStarted"
      title="新增科室申领"
      width="calc(100vw - 48px)"
      body-flex
      body-max-height="none"
      :close-on-overlay="false"
      :show-close="!submitting"
      @close="leaveRequisition"
    >
      <template #status>
        <span class="dept-req-create-count"><ShoppingCart :size="14" />已选 {{ selectedItems.length }} 条</span>
      </template>
      <template #body>
      <!-- 筛选条：统一栅格，所有标签、控件与按钮共用同一基线和字段高度 -->
      <div class="dept-req-filterbar">
        <label class="dept-req-filterbar-item">
          <span>申领类型</span>
          <el-select v-model="requisitionType" aria-label="申领类型" :disabled="submitting || optionsLoading" popper-class="spd-select-popper" placeholder="请选择（选填）">
            <el-option label="请选择（选填）" value="" />
            <el-option v-for="option in options.requisitionTypes" :key="option.optionValue" :label="option.optionLabel" :value="option.optionValue" />
          </el-select>
        </label>
        <label class="dept-req-filterbar-item">
          <span>科室</span>
          <el-select v-model="filters.targetDeptCode" :disabled="submitting" popper-class="spd-select-popper" placeholder="请选择科室" @change="changeDepartment">
            <el-option label="请选择科室" value="" />
            <el-option v-for="dept in options.departments" :key="dept.deptCode" :label="dept.deptName" :value="dept.deptCode" />
          </el-select>
        </label>
        <label class="dept-req-filterbar-item">
          <span>收货库房</span>
          <el-select v-model="filters.warehouseId" aria-label="收货库房" :disabled="submitting" popper-class="spd-select-popper" placeholder="请选择收货库房" @change="selectDefaultSourceWarehouse(); changeWarehouse()">
            <el-option label="请选择收货库房" value="" />
            <el-option v-for="warehouse in linkedWarehouses" :key="warehouse.code" :label="warehouse.name" :value="warehouse.warehouseId" />
          </el-select>
        </label>
        <label class="dept-req-filterbar-item">
          <span>供货库房</span>
          <el-select v-model="filters.sourceWarehouseId" aria-label="供货库房" :disabled="submitting || !sourceWarehouses.length" popper-class="spd-select-popper" placeholder="请选择供货库房" @change="changeWarehouse">
            <el-option label="请选择供货库房" value="" />
            <el-option v-for="warehouse in sourceWarehouses" :key="warehouse.code" :label="`${warehouse.campus && warehouse.campus !== selectedWarehouse?.campus ? '跨院区授权 · ' + warehouse.campus + ' / ' : ''}${warehouse.code} · ${warehouse.name}`" :value="warehouse.warehouseId" />
          </el-select>
        </label>
        <label class="dept-req-filterbar-item">
          <span>申领形式</span>
          <el-select v-model="filters.mode" popper-class="spd-select-popper" placeholder="全部">
            <el-option label="全部" value="" />
            <el-option label="定数包优先" value="quota_package" />
            <el-option label="高值耗材" value="high_value" />
            <el-option label="散货申领" value="loose" />
          </el-select>
        </label>
        <label class="dept-req-filterbar-item">
          <span>商品编码</span>
          <input v-model.trim="filters.productCode" placeholder="商品编码" />
        </label>
        <label class="dept-req-filterbar-item">
          <span>商品名称</span>
          <input v-model.trim="filters.productName" placeholder="名称 / ID / HRP" />
        </label>
        <label class="dept-req-filterbar-item">
          <span>规格型号</span>
          <input v-model.trim="filters.specModel" placeholder="规格型号" />
        </label>
        <label class="dept-req-filterbar-item">
          <span>生产厂家</span>
          <input v-model.trim="filters.manufacturerName" placeholder="生产厂家" />
        </label>
        <div class="dept-req-filterbar-actions">
          <SpdButton label="查询" tone="primary" :loading="loading" :disabled="submitting" @click="searchCatalog">
          <template #icon><Search :size="14" /></template>
        </SpdButton>
          <SpdButton label="重置" tone="neutral" :disabled="loading || submitting" @click="resetFilters">
          <template #icon><RotateCcw :size="14" /></template>
        </SpdButton>
        </div>
      </div>

      <StatusMessage v-if="submittedCount" :message="`本次已成功提交 ${submittedCount} 条申领记录`" tone="success" />
      <StatusMessage v-else-if="warehouseSetupMessage" :message="warehouseSetupMessage" tone="warning" />

      <div v-if="selectedItems.length" class="dept-req-selected">
        <div class="dept-req-selected-head">
          <strong>请购列表（{{ selectedItems.length }}）</strong>
          <span>包含跨页勾选的商品，可调整申领形式、数量或移除</span>
        </div>
        <ul class="dept-req-selected-list">
          <li v-for="item in selectedItems" :key="draftKey(item)">
            <span class="selected-code">{{ item.productCode }}</span>
            <strong class="selected-name">{{ item.productName }}</strong>
            <small class="selected-spec">{{ item.specModel }}</small>
            <label>
              <span>默认申领</span>
              <el-select v-model="item.mode" popper-class="spd-select-popper" :disabled="submitting" @change="changeMode(item)">
                <el-option v-if="item.allowedModes.includes('loose')" value="loose" label="散货" />
                <el-option v-if="item.allowedModes.includes('quota_package')" value="quota_package" label="定数包" />
                <el-option v-if="item.allowedModes.includes('high_value')" value="high_value" label="高值耗材" />
              </el-select>
            </label>
            <div class="qty-stepper">
              <SpdButton variant="text" :icon-only="true" aria-label="减少申领数量" :disabled="submitting" @click="stepQuantity(item, -1)">
                <template #icon><Minus :size="12" /></template>
              </SpdButton>
              <input v-integer-quantity v-model.number="item.quantity" type="number" min="1" step="1" aria-label="申领数量" :disabled="submitting" @change="normalizeQuantity(item)" />
              <SpdButton variant="text" :icon-only="true" aria-label="增加申领数量" :disabled="submitting" @click="stepQuantity(item, 1)">
                <template #icon><Plus :size="12" /></template>
              </SpdButton>
            </div>
            <span class="selected-total">{{ baseQtyByMode(item) }} {{ item.baseUnit }}</span>
            <SpdButton label="移除" :disabled="submitting" tone="danger" variant="text" @click="item.selected = false">
              <template #icon><X :size="14" /></template>
            </SpdButton>
            <div v-if="item.mode === 'loose' && (item.factoryPackaging || item.factoryBarcode)" class="factory-order">
              <span>原厂包装</span>
              <el-select :model-value="item.factoryBarcode || ''" placeholder="最小单位" aria-label="原厂包装"
                :disabled="submitting" style="width:260px" @change="chooseFactory(item, $event)">
                <el-option value="" label="最小单位" />
                <template v-for="level in item.factoryPackaging?.levels" :key="level.unit">
                  <el-option v-for="bar in level.barcodes" :key="bar" :value="bar"
                    :label="level.unit + '（' + level.baseQty + item.baseUnit + '）' + bar" />
                </template>
              </el-select>
              <el-input v-if="item.factoryPackaging" v-model="item.factoryScan" clearable :disabled="submitting"
                style="width:210px" placeholder="扫描原厂条码" @keydown.enter.prevent="chooseFactory(item, item.factoryScan?.trim())" />
              <span v-if="item.factoryBarcode && item.factoryVersionId !== item.factoryPackaging?.versionId" role="alert">
                版本已变化，请重新选择
                <button type="button" :disabled="submitting" @click="chooseFactory(item)">清除</button>
              </span>
              <span v-else-if="item.factoryPackaging">V{{ item.factoryPackaging.versionNo }} · {{ item.factoryPackaging.allowPartial ? '允许拆零' : '按所选包装整包申领' }} · 数量按{{ item.baseUnit }}填写</span>
            </div>
          </li>
        </ul>
      </div>

      <!-- 目录区：工具条放智能补货入口（依赖弹窗内科室/库房选择）+ 目录表 -->
      <div class="dept-req-catalog">
        <div class="dept-req-catalog-toolbar">
          <SpdButton v-if="canSmartAnalyze" tone="primary" :disabled="submitting || !products.length" @click="openSmartReplenishment">
            <template #icon><AlertTriangle :size="16" /></template>智能补货
          </SpdButton>
        </div>

        <div class="dept-req-catalog-body">
          <div class="dept-req-catalog-scroll">
            <div class="ulc-table-wrap">
              <el-table
              ref="deptReqProductsTableRef"
              v-loading="loading"
              :data="filteredProducts"
              border
              class="ulc-table is-sticky spd-modal-el-table dept-req-catalog-table"
              max-height="360"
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
                  <span class="ulc-wrap-text"><el-checkbox v-model="row.selected" :disabled="submitting" @change="setProductSelected(row, row.selected)" /></span>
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
                  <div class="ulc-cell-stack dept-req-product-cell">
                    <strong>{{ row.productName }}</strong>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="specModel"
                v-if="isDeptReqProductsColVisible('specModel')"
                label="规格型号"
                v-bind="deptReqProductsColBinding('specModel')"
              >
                <template #header>
                  <span class="ulc-th-text">规格型号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.specModel || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="manufacturerName"
                v-if="isDeptReqProductsColVisible('manufacturerName')"
                label="生产厂家"
                v-bind="deptReqProductsColBinding('manufacturerName')"
              >
                <template #header>
                  <span class="ulc-th-text">生产厂家</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.manufacturerName || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="supplierName"
                v-if="isDeptReqProductsColVisible('supplierName')"
                label="供应商"
                v-bind="deptReqProductsColBinding('supplierName')"
              >
                <template #header>
                  <span class="ulc-th-text">供应商</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.supplierName || '-' }}</span>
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
                  <span class="ulc-wrap-text">{{ row.baseUnit || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="purchaseUnit"
                v-if="isDeptReqProductsColVisible('purchaseUnit')"
                label="采购单位"
                v-bind="deptReqProductsColBinding('purchaseUnit')"
              >
                <template #header>
                  <span class="ulc-th-text">采购单位</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.purchaseUnit || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="conversionRate"
                v-if="isDeptReqProductsColVisible('conversionRate')"
                label="换算比例"
                v-bind="deptReqProductsColBinding('conversionRate')"
              >
                <template #header>
                  <span class="ulc-th-text">换算比例</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.conversionRate ?? '-' }}</span>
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
                  <span class="ulc-wrap-text">{{ row.unitPrice == null ? '-' : Number(row.unitPrice).toFixed(6) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="requisitionStatus"
                v-if="isDeptReqProductsColVisible('requisitionStatus')"
                label="目录状态"
                v-bind="deptReqProductsColBinding('requisitionStatus')"
              >
                <template #header>
                  <span class="ulc-th-text">目录状态</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ formatStatusText(row.requisitionStatus) }}</span>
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
              <el-table-column
                column-key="highValue"
                v-if="isDeptReqProductsColVisible('highValue')"
                label="高值耗材"
                v-bind="deptReqProductsColBinding('highValue')"
              >
                <template #header>
                  <span class="ulc-th-text">高值耗材</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ Number(row.highValue) === 1 ? '是' : '否' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="quotaManaged"
                v-if="isDeptReqProductsColVisible('quotaManaged')"
                label="定数管理"
                v-bind="deptReqProductsColBinding('quotaManaged')"
              >
                <template #header>
                  <span class="ulc-th-text">定数管理</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ Number(row.quotaManaged) === 1 ? '是' : '否' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="templateCode"
                v-if="isDeptReqProductsColVisible('templateCode')"
                label="模板编码"
                v-bind="deptReqProductsColBinding('templateCode')"
              >
                <template #header>
                  <span class="ulc-th-text">模板编码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.templateCode || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="templateName"
                v-if="isDeptReqProductsColVisible('templateName')"
                label="模板名称"
                v-bind="deptReqProductsColBinding('templateName')"
              >
                <template #header>
                  <span class="ulc-th-text">模板名称</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.templateName || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageQuantity"
                v-if="isDeptReqProductsColVisible('packageQuantity')"
                label="每包数量"
                v-bind="deptReqProductsColBinding('packageQuantity')"
              >
                <template #header>
                  <span class="ulc-th-text">每包数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.packageQuantity ?? '-' }} {{ row.packageUnit || '' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageUnit"
                v-if="isDeptReqProductsColVisible('packageUnit')"
                label="包单位"
                v-bind="deptReqProductsColBinding('packageUnit')"
              >
                <template #header>
                  <span class="ulc-th-text">包单位</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.packageUnit || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="looseAvailableQty"
                v-if="isDeptReqProductsColVisible('looseAvailableQty')"
                label="散货可用"
                v-bind="deptReqProductsColBinding('looseAvailableQty')"
              >
                <template #header>
                  <span class="ulc-th-text">散货可用</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.looseAvailableQty ?? '-' }} {{ row.baseUnit || '' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageAvailableQty"
                v-if="isDeptReqProductsColVisible('packageAvailableQty')"
                label="定数包可用"
                v-bind="deptReqProductsColBinding('packageAvailableQty')"
              >
                <template #header>
                  <span class="ulc-th-text">定数包可用</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.packageAvailableQty ?? '-' }} 包</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="uniqueCodeAvailableQty"
                v-if="isDeptReqProductsColVisible('uniqueCodeAvailableQty')"
                label="唯一码可用"
                v-bind="deptReqProductsColBinding('uniqueCodeAvailableQty')"
              >
                <template #header>
                  <span class="ulc-th-text">唯一码可用</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.uniqueCodeAvailableQty ?? '-' }} 件</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="defaultMode"
                v-if="isDeptReqProductsColVisible('defaultMode')"
                label="默认申领形式"
                v-bind="deptReqProductsColBinding('defaultMode')"
              >
                <template #header>
                  <span class="ulc-th-text">默认申领形式</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ modeLabel(row.defaultMode) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="allowedModes"
                v-if="isDeptReqProductsColVisible('allowedModes')"
                label="可用申领形式"
                v-bind="deptReqProductsColBinding('allowedModes')"
              >
                <template #header>
                  <span class="ulc-th-text">可用申领形式</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.allowedModes?.map(modeLabel).join('、') || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="available"
                v-if="isDeptReqProductsColVisible('available')"
                label="可用库存"
                v-bind="deptReqProductsColBinding('available')"
              >
                <template #header>
                  <span class="ulc-th-text">可用库存</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-joined dept-req-available">{{ availableByMode(row) }} {{ unitByMode(row) }}</span>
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
                  <span class="ulc-wrap-text"><el-select v-model="row.mode" :disabled="submitting" popper-class="spd-select-popper" @change="changeMode(row)">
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
                    <input
                      v-integer-quantity
                      v-model.number="row.quantity"
                      type="number"
                      min="1"
                      step="1"
                      inputmode="numeric"
                      aria-label="申领数量"
                      :disabled="submitting"
                      @input="normalizeQuantity(row); syncDraft(row)"
                    />
                    <SpdButton variant="text" :icon-only="true" aria-label="增加申领数量" :disabled="submitting" @click="stepQuantity(row, 1)">
                      <template #icon><Plus :size="12" /></template>
                    </SpdButton>
                  </div>
                  <small class="qty-hint">{{ unitByMode(row) }}<template v-if="row.quantity > availableByMode(row)"> · 超可用库存</template></small>
                </template>
              </el-table-column>
              <template #empty>
                <!-- 表格空态固定显示：查询后无论是否有前置条件，都必须出现「无数据」字样。 -->
                <MdEmptyState
                  :show-notice="!loading"
                  :text="error || warehouseSetupMessage || '无数据'"
                  hint="可调整查询条件后重新检索"
                />
              </template>
              </el-table>
            </div>
          </div>
        </div>
        <div class="dept-req-catalog-pagination">
          <MdPagination
              :page="currentPage"
              :total-pages="Math.max(1, Math.ceil(totalItems / pageSize))"
              :total="totalItems"
              :size="pageSize"
              :loading="loading"
              @update:page="changePage"
              @update:size="changePageSize"
            />
          </div>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="submitting" @click="leaveRequisition" />
        <SpdButton tone="primary" :disabled="loading || submitting || selectedItems.length === 0" @click="submitSelectedRequisitions">
          <template #icon><ShoppingCart :size="16" /></template>提交申领{{ selectedItems.length ? `（${selectedItems.length}）` : '' }}
        </SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="detailOpen" :title="approvalMode ? '科室申领审批' : '科室请购明细'" :subtitle="activeRequisitionNo" width="1100px" :close-on-overlay="false" @close="closeDetails">
      <template #body>
        <StatusMessage :message="approvalError" tone="error" />
<div>
          <div class="ulc-table-wrap">
            <el-table
              ref="deptReqDetailTableRef"
              v-loading="detailLoading"
              :data="detailRows"
              border
              stripe
              class="ulc-table is-sticky spd-modal-el-table"
              max-height="460"
              style="width: 100%"
              :empty-text="'暂无申领明细'"
              @header-dragend="(width: number, oldWidth: number, column: any) => deptReqDetailCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="productCode"
                v-if="isDeptReqDetailColVisible('productCode')"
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
                v-if="isDeptReqDetailColVisible('productName')"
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
                v-if="isDeptReqDetailColVisible('requisitionMode')"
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
                v-if="isDeptReqDetailColVisible('template')"
                label="模板"
                v-bind="deptReqDetailColBinding('template')"
              >
                <template #header>
                  <span class="ulc-th-text">模板</span>
                </template>
                <template #default="{ row }">
                  <span v-if="row.factoryBarcode" class="ulc-wrap-text">原厂 V{{ row.factoryVersionNo }} · {{ row.factoryBarcode }}</span>
                  <span v-else class="ulc-wrap-text">{{ row.templateCode ? `${row.templateCode} v${row.templateVersion}` : '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="conversion"
                v-if="isDeptReqDetailColVisible('conversion')"
                label="换算"
                v-bind="deptReqDetailColBinding('conversion')"
              >
                <template #header>
                  <span class="ulc-th-text">换算</span>
                </template>
                <template #default="{ row }">
                  <span v-if="row.factoryBarcode" class="ulc-wrap-text">1 {{ row.factoryUnit }} = {{ row.factoryBaseQty }} {{ row.baseUnit || row.unit }}</span>
                  <span v-else class="ulc-joined">{{ row.packageCount ? `${row.packageCount} 包 × ${row.packageQuantity} ${row.packageUnit}` : '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="manufacturer"
                v-if="isDeptReqDetailColVisible('manufacturer')"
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
                v-if="isDeptReqDetailColVisible('unitPrice')"
                label="单价"
                v-bind="deptReqDetailColBinding('unitPrice')"
              >
                <template #header>
                  <span class="ulc-th-text">单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number">{{ row.unitPrice == null ? '-' : Number(row.unitPrice).toFixed(6) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="col7"
                v-if="isDeptReqDetailColVisible('col7')"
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
                v-if="isDeptReqDetailColVisible('approvedQty')"
                label="审批数量"
                v-bind="deptReqDetailColBinding('approvedQty')"
              >
                <template #header>
                  <span class="ulc-th-text">审批数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text"><template v-if="approvalFactor(row) > 0 && !Number(row.pickedQuantity)">
                      <input v-integer-quantity v-model.number="approvalQuantities[Number(row.itemId)]" class="dept-req-approval-quantity"
                        type="number" inputmode="numeric" min="1" step="1" :aria-label="`${row.productCode} 审批数量`"
                        :disabled="!!approvingRequisitionNo" />
                      <small>{{ row.itemType === 'quota_package' ? '包' : row.unit }}</small>
                    </template>
                    <span v-else>沿用申请数量</span></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="fulfillProgress"
                v-if="isDeptReqDetailColVisible('fulfillProgress')"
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
                v-if="isDeptReqDetailColVisible('uniqueCode')"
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
                v-if="isDeptReqDetailColVisible('applyAmount')"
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
                v-if="isDeptReqDetailColVisible('registrationNo')"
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
        </div>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" :disabled="!!approvingRequisitionNo" @click="closeDetails"></SpdButton>
        <SpdButton v-if="approvalMode" tone="primary" :disabled="detailLoading || !detailRows.length || !!approvingRequisitionNo" @click="confirmApproval">
          {{ approvingRequisitionNo ? '审批中…' : '确认通过' }}
        </SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="smartOpen" title="智能补货分析" width="1000px" :close-on-overlay="false" @close="smartOpen = false">
      <template #body>
      <div class="smart-toolbar">
        <label>
          <span>统计周期</span>
          <el-select v-model="smartPeriodDays" :disabled="smartLoading || smartGenerating" popper-class="spd-select-popper" placeholder="请选择统计周期" @change="openSmartReplenishment">
            <el-option label="近 5 天" :value="5" />
            <el-option label="近 7 天" :value="7" />
            <el-option label="近 15 天" :value="15" />
            <el-option label="近 30 天" :value="30" />
          </el-select>
        </label>

      </div>
            <div>
        <div class="ulc-table-wrap">
          <el-table
            ref="deptReqSmartTableRef"
            v-loading="smartLoading"
            :data="smartRows"
            border
            stripe
            class="ulc-table is-sticky spd-modal-el-table"
            max-height="420"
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
                <span class="ulc-wrap-text"><input v-model.number="row.recommendedQty" type="number" min="0" step="1" inputmode="numeric" :disabled="!row.selected" />
                <small>{{ row.itemMode === 'quota_package' ? '包' : row.baseUnit }}</small></span>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState :show-notice="!smartLoading" text="暂无智能补货建议" hint="可切换统计周期后重新分析" />
            </template>
          </el-table>
        </div>
            </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="smartGenerating" @click="smartOpen = false"></SpdButton>
        <SpdButton tone="primary" :disabled="smartLoading || smartGenerating || !smartRows.some(row => row.selected && Number(row.recommendedQty) > 0)" @click="generateSmartRequisitions">
          {{ smartGenerating ? '正在生成...' : '确认并生成申领单' }}
        </SpdButton>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
/* 新增申领弹窗：内容较多时优先占满可用高度，并让内容区自行滚动。 */
:global(.base-modal:has(.dept-req-filterbar)) {
  height: min(900px, calc(100vh - 32px));
  max-height: calc(100vh - 32px);
}
:global(.base-modal:has(.dept-req-filterbar) > .base-modal__body) {
  flex: 1 1 auto !important;
  min-height: 0 !important;
  max-height: none !important;
  height: auto !important;
  overflow-y: auto !important;
  display: flex !important;
  flex-direction: column !important;
  gap: 0 !important;
  padding: 10px 16px 12px !important;
}
.base-modal:has(.dept-req-filterbar) .dept-req-filterbar-item > span {
  margin-bottom: 3px;
}
.base-modal:has(.dept-req-filterbar) .dept-req-filterbar-item > .el-select,
.base-modal:has(.dept-req-filterbar) .dept-req-filterbar-item > input {
  height: var(--spd-p-field-height, 30px) !important;
}
.base-modal:has(.dept-req-filterbar) .dept-req-filterbar {
  flex: 0 0 auto;
  position: sticky;
  top: 0;
  z-index: 2;
  background: var(--spd-p-bg, #fff);
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 6px 12px;
  align-items: end;
}
.base-modal:has(.dept-req-filterbar) .dept-req-filterbar-actions {
  grid-column: 1 / -1;
  justify-content: flex-end;
}
.dept-req-create-count {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid var(--spd-p-border, #d5e0e5);
  border-radius: 999px;
  background: var(--spd-p-bg, #fff);
  color: var(--spd-p-text-secondary, #4a5a66);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
@media (max-width: 900px) {
  .base-modal:has(.dept-req-filterbar) .dept-req-filterbar { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 560px) {
  .base-modal:has(.dept-req-filterbar) .dept-req-filterbar { grid-template-columns: minmax(0, 1fr); }
}
.dept-req-history-card :deep(.el-table__row) { height:56px; }

.dept-req-selected {
  margin: 0;
  overflow: hidden;
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

.dept-req-selected-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 12px 16px;
  background: var(--md-bg-card, var(--spd-p-bg));
  border-bottom: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
}

.dept-req-selected-head strong {
  color: var(--md-text-heading, var(--spd-text-heading));
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.dept-req-selected-head span {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-xs);
}

.dept-req-selected-list {
  list-style: none;
  max-height: 260px;
  margin: 0;
  padding: 0;
  overflow: auto;
}

.dept-req-selected-list li {
  display: grid;
  grid-template-columns: 130px minmax(160px, 1fr) minmax(120px, 0.8fr) 170px 146px 100px auto;
  align-items: center;
  gap: 10px;
  padding: 8px 16px;
  border-bottom: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
}

.dept-req-selected-list label {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dept-req-selected-list label span {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
  white-space: nowrap;
}

.dept-req-selected-list .el-select {
  padding: 4px 6px;
  color: var(--md-text, var(--spd-text-primary));
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
  font: inherit;
  font-size: var(--spd-font-size-sm);
}

.selected-code {
  color: var(--md-primary, var(--primary));
  font-weight: 600;
  font-size: var(--spd-font-size-xs);
}

.selected-name {
  color: var(--md-text-heading, var(--spd-text-heading));
  font-size: var(--spd-font-size-base);
}

.selected-spec {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.selected-total {
  color: var(--md-text, var(--spd-text-primary));
  font-size: var(--spd-font-size-base);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.dept-req-modal-backdrop {
  position: fixed;
  inset: 0;
  z-index: var(--spd-modal-z-max, 100099);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 28px;
  background: color-mix(in srgb, var(--spd-p-text-strong) 36%, transparent);
}

.dept-req-modal {
  display: flex;
  flex-direction: column;
  width: 100%;
  max-width: min(1320px, 94vw);
  max-height: 82vh;
  overflow: hidden;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: 14px;
  box-shadow: var(--spd-p-shadow-dialog);
}

.dept-req-modal > header {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 18px;
  gap: 16px;
  background: var(--spd-p-info-bg);
  border-bottom: 1px solid var(--spd-p-text);
}

.dept-req-modal > header div {
  display: grid;
  gap: 4px;
  min-width: 0;
  overflow-wrap: anywhere;
}

.dept-req-modal > header span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.dept-req-modal > header strong {
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-lg);
}

.dept-req-modal .dept-req-table-wrap {
  min-height: 0;
  max-height: calc(82vh - 70px);
  border: 0;
  border-radius: 0;
  box-shadow: none;
}

.dept-req-approval-actions {
  display: flex;
  flex-shrink: 0;
  justify-content: flex-end;
  gap: 8px;
  padding: 12px 16px;
  border-top: 1px solid var(--spd-p-text);
  background: var(--spd-p-info-bg);
}
.dept-req-dialog :deep(.el-dialog) {
  margin: 12px auto !important;
  width: min(1320px, 98vw);
  min-height: 620px;
  max-height: calc(100vh - 24px);
  display: flex;
  flex-direction: column;
  border-radius: 12px;
  overflow: hidden;
}

.dept-req-dialog :deep(.el-dialog__header) {
  padding: 0;
  border-bottom: 1px solid var(--spd-p-bg-muted);
}

.dept-req-dialog :deep(.el-dialog__title) {
  display: none;
}

.dept-req-dialog :deep(.el-dialog__headerbtn) {
  top: 14px;
  right: 16px;
  z-index: 2;
}

.dept-req-dialog :deep(.el-dialog__body) {
  padding: 0 !important;
  flex: 1 1 auto;
  min-height: 540px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}
.dept-req-dialog-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 56px 14px 22px;
  gap: 16px;
}

.dept-req-dialog-title > span {
  font-size: var(--spd-font-size-2xl);
  font-weight: 600;
  line-height: var(--spd-lh-tight);
  /* 标题文字：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
  letter-spacing: 0.2px;
}

.dept-req-dialog-submit {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dept-req-dialog-submit .btn {
  height: 30px;
  padding: 0 12px;
  font-size: var(--spd-font-size-base);
  border-radius: 6px;
}
.dept-req-filterbar {
  flex: 0 0 auto;
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  align-items: end;
  gap: 12px 16px;
  padding: 0;
  background: var(--spd-p-bg);
  border-bottom: 0;
}

.dept-req-filterbar-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  width: 100%;
}

.dept-req-filterbar-item > span {
  min-height: 20px;
  display: flex;
  align-items: center;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-muted);
  font-weight: 600;
  letter-spacing: 0.3px;
}

.dept-req-filterbar-item > input,
.dept-req-filterbar-item > .el-select {
  width: 100%;
  height: var(--spd-p-field-height, 34px);
  min-width: 0;
  box-sizing: border-box;
  padding: 0 10px;
  font-size: var(--spd-font-size-base);
  /* 输入文字：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-field-border, var(--spd-p-border));
  border-radius: var(--spd-p-field-radius, 6px);
  transition: border-color 0.15s, background 0.15s;
}

.dept-req-filterbar-item > input:focus,
.dept-req-filterbar-item > .el-select:focus {
  border-color: var(--spd-p-info);
  background: var(--spd-p-bg);
  outline: none;
}

.dept-req-filterbar-actions {
  grid-column: 1 / -1;
  display: inline-flex;
  justify-content: flex-end;
  gap: 8px;
}

.dept-req-filterbar-actions .btn {
  height: var(--spd-p-control-height);
  padding: 0 12px;
  font-size: var(--spd-font-size-base);
  border-radius: var(--spd-p-control-radius);
}
.dept-req-selected {
  flex: 0 0 auto;
  margin: 10px 22px 0 22px;
  padding: 10px 14px;
  background: var(--spd-p-info-bg);
  border-radius: 8px;
  max-height: 200px;
  overflow: auto;
}

.dept-req-selected-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 8px;
}

.dept-req-selected-head strong {
  color: var(--spd-p-info-strong);
  font-size: var(--spd-font-size-sm);
}

.dept-req-selected-head span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
}

.dept-req-selected-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.dept-req-selected-list li {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 8px;
  background: var(--spd-p-bg);
  border-radius: 6px;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-tight);
}

.dept-req-selected-list li:has(.factory-order) { flex-wrap: wrap; }
.factory-order { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; flex-basis: 100%; grid-column: 1 / -1; }
.factory-order [role=alert] { color: var(--el-color-danger); }
.dept-req-selected-list .selected-code {
  font-family: var(--spd-font-family-mono);
  /* 浅底深字（此前是近黑底配蓝字，几乎不可见且偏蓝） */
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
  font-variant-numeric: tabular-nums;
  background: var(--spd-p-bg-muted);
  padding: 1px 6px;
  border-radius: 3px;
}

.dept-req-selected-list .selected-name {
  /* 商品名：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
  font-weight: 600;
  font-size: var(--spd-font-size-base);
  min-width: 140px;
}

.dept-req-selected-list .selected-spec {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  flex: 1 1 auto;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dept-req-selected-list label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-muted);
}

.dept-req-selected-list label .el-select {
  height: 26px;
  font-size: var(--spd-font-size-sm);
  border: 1px solid var(--spd-p-border);
  border-radius: 4px;
  background: var(--spd-p-bg);
  padding: 0 6px;
}

.dept-req-selected-list .qty-stepper {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--spd-p-border);
  border-radius: 4px;
  overflow: hidden;
}

.dept-req-selected-list .qty-stepper .spd-btn {
  width: 22px;
  min-width: 22px;
  height: 22px;
  min-height: 22px;
  background: transparent;
  border: none;
  color: var(--spd-p-text-secondary);
}

.dept-req-selected-list .qty-stepper input {
  width: 56px;
  height: 22px;
  border: none;
  border-left: 1px solid var(--spd-p-border);
  border-right: 1px solid var(--spd-p-border);
  text-align: center;
  font-size: var(--spd-font-size-base);
  font-variant-numeric: tabular-nums;
}

.dept-req-selected-list .selected-total {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  min-width: 80px;
}

.dept-req-selected-list .btn-text-danger {
  background: transparent;
  border: none;
  color: var(--spd-p-danger);
  font-size: var(--spd-font-size-sm);
  display: inline-flex;
  align-items: center;
  gap: 2px;
  cursor: pointer;
}

.dept-req-catalog-body table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: var(--spd-font-size-base);
}

.dept-req-catalog-body thead th {
  position: sticky;
  top: 0;
  z-index: 1;
  background: var(--spd-p-bg);
  font-weight: 700;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-table-head);
  line-height: var(--spd-lh-tight);
  letter-spacing: 0.2px;
  padding: 8px 10px;
  text-align: left;
  border-bottom: 1px solid var(--spd-p-border);
  white-space: nowrap;
}

.dept-req-catalog-body tbody td {
  padding: 7px 10px;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-tight);
  /* 表格正文：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
  border-bottom: 1px solid var(--spd-p-text-strong);
  vertical-align: middle;
}

.dept-req-catalog-body tbody tr:hover {
  background: var(--spd-p-bg-muted);
}

.dept-req-catalog-body tbody tr.selected {
  background: var(--spd-p-info-bg);
}

.dept-req-catalog-body tbody tr.low {
  background: var(--spd-p-danger-bg);
}

</style>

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
  background: var(--spd-p-bg, #fff) !important;
  background-image: none !important;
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
  background: transparent;
  border: 0;
  border-radius: 0;
  box-shadow: none;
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

.requisition-catalog-table .el-select {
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
  border-radius: 0;
  background: var(--spd-p-field-bg, var(--spd-p-bg, #fff));
  color: var(--spd-p-text, var(--spd-text-strong, #1f2d37));
  text-align: center;
  font: inherit;
  font-size: var(--spd-font-size-base);
  font-variant-numeric: tabular-nums;
  appearance: textfield;
}

.qty-stepper input::-webkit-inner-spin-button,
.qty-stepper input::-webkit-outer-spin-button {
  margin: 0;
  appearance: none;
}

.qty-stepper input:focus {
  outline: 2px solid var(--spd-p-primary, var(--primary, #1f6f6d));
  outline-offset: -2px;
}

/* ---------- 明细弹窗 ----------
   明细弹窗外壳是本页手写的 .dept-req-modal-backdrop / .dept-req-modal（见模板），
   这里只保留**写在模板里的元素**（带作用域标记，可以命中）的排版：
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

.smart-toolbar .el-select {
  min-height: 30px;
  padding: 0 10px;
  border: 1px solid var(--spd-p-border);
  border-radius: 5px;
  font: inherit;
  font-size: var(--spd-font-size-sm);
  background: var(--spd-p-bg);
  /* 输入文字：深色（此前误用边框浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
  /* 统计周期选择框加宽：让「近 30 天 / 近 90 天」等选项文字完整展示 */
  min-width: 168px;
  width: 168px;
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
   弹窗组件默认 append-to-body，弹窗根节点被 teleport 到 <body>，
   Vue 的 scoped 标记（data-v-xxx）**不会**加到子组件根节点上，
   因此 `.dept-req-standard-dialog[data-v-xxx]` 永远匹配不到弹窗本体。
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

/* 目录块：剩余高度不足时仍保留 300px，超出部分由弹窗主体统一滚动。 */
.base-modal:has(.dept-req-filterbar) :deep(.dept-req-catalog) {
  flex: 1 0 300px;
  min-height: 300px;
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
/* dept req standard tail */
.dept-req-page .dept-req-history-card > .spd-filter-bar { border: 1px solid var(--spd-p-border, #d5e0e5) !important; border-radius: 8px !important; background: var(--spd-p-bg, #fff) !important; box-shadow: none !important; }
.dept-req-page .spd-filter-bar .el-select { border: 0 !important; box-shadow: none !important; background: transparent !important; }
.dept-req-page .ulc-table-wrap { border: 0 !important; background: transparent !important; box-shadow: none !important; }
.dept-req-page .md-table-toolbar-main { justify-content: flex-start; }
.dept-req-page .el-input-number { width: 110px; }

/* ===== 新增申领弹窗筛选区：去外边框 + 去灰底（纯白单边框输入） ===== */
.dept-req-filterbar {
  background: var(--spd-p-bg, #fff) !important;
  border: 0 !important;
  border-bottom: 0 !important;
  box-shadow: none !important;
  padding: 4px 0 8px !important;
}
.dept-req-filterbar-item > input {
  background: var(--spd-p-bg, #fff) !important;
}
.dept-req-filterbar-item > .el-select {
  border: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}
.base-modal .dept-req-filterbar .el-select { border: 0 !important; box-shadow: none !important; background: transparent !important; }
.base-modal .dept-req-filterbar .el-select__wrapper { background: var(--spd-p-bg, #fff) !important; }
.base-modal .dept-req-selected { background: var(--spd-p-bg, #fff) !important; border: 0 !important; box-shadow: none !important; margin: 0 0 12px !important; padding: 0 !important; }
/* 工具条：按钮与目录区边框之间留出内边距，不贴边 */
.dept-req-catalog-toolbar { display: flex; align-items: center; justify-content: space-between; gap: 8px; min-height: 0; padding: 8px 12px 6px; }
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .el-table__cell) {
  padding-top: 4px !important;
  padding-bottom: 4px !important;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell) {
  line-height: 1.3;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .qty-hint) {
  display: block;
  color: var(--spd-text-muted, #6b7c88);
  font-size: var(--spd-font-size-xs, 12px);
  line-height: 1.2;
  white-space: nowrap;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .ulc-cell-stack small) {
  display: block;
  margin-top: 2px;
  color: var(--spd-text-muted, #6b7c88);
  font-size: var(--spd-font-size-xs, 12px);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .ulc-cell-stack strong) {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .dept-req-available) {
  color: var(--spd-text-secondary, #4a5a66);
  font-weight: 600;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .spd-btn) {
  max-width: 100%;
  box-sizing: border-box;
  white-space: nowrap;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .spd-btn__label) {
  overflow: hidden;
  text-overflow: ellipsis;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .qty-stepper) {
  grid-template-columns: 28px 100px 28px;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .qty-stepper input) {
  width: 100px;
}
:global(.base-modal:has(.dept-req-filterbar) .el-table.dept-req-catalog-table .cell .ulc-joined) {
  white-space: nowrap;
}
.dept-req-empty-notice {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin: 0 0 8px;
  padding: 8px 12px;
  border: 1px solid var(--spd-p-warning-border, var(--spd-p-border));
  border-radius: var(--spd-p-radius-md, 8px);
  background: var(--spd-p-warning-bg, var(--spd-p-bg-muted));
  color: var(--spd-p-text-secondary, var(--spd-p-text-muted));
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base, 1.5);
  text-align: center;
}
.dept-req-empty-notice span {
  flex: 0 0 auto;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--spd-p-warning, var(--spd-p-info));
  color: var(--spd-p-bg, #fff);
  font-weight: 600;
}
/* ===== 智能补货分析弹窗工具栏：去灰底、去外边框，el-select 只保留内层单边框 ===== */
.smart-toolbar {
  background: var(--spd-p-bg, #fff) !important;
  border-bottom: 0 !important;
  padding: 4px 0 12px !important;
}
.smart-toolbar .el-select {
  border: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
  padding: 0 !important;
  min-height: auto !important;
}
.smart-toolbar .el-select__wrapper {
  background: var(--spd-p-bg, #fff) !important;
}

</style>
