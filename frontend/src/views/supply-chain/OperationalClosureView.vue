<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { notifyError as notifyErrorShared, notifyWarning } from '../../composables/useNotify'
import 'element-plus/theme-chalk/el-message.css'
import { useRoute, useRouter } from 'vue-router'
import {
  AlertTriangle,
  Ban,
  Building2,
  CheckCircle2,
  ClipboardCheck,
  FileCheck2,
  FileText,
  Download,
  Eye,
  History,
  PackageCheck,
  RefreshCw,
  RotateCcw,
  Save,
  ScanLine,
  Sparkles,
  Search,
  ShieldCheck,
  Smartphone,
  Truck
} from '@lucide/vue'
import EmptyState from '../../components/common/EmptyState.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import PageHeader from '../../components/common/PageHeader.vue'
import HighValueOperationsPanel from '../../components/supply-chain/HighValueOperationsPanel.vue'
import {
  bindHighValuePatient,
  confirmHighValuePicking,
  confirmLoosePicking,
  confirmPicking,
  createColdChainException,
  createConsumption,
  createRecall, releaseFreeze, reviewBillingConflict,
  fetchPendingRecallReceipts,
  receiveRecall,
  type PendingRecallReceipt,
  createRequisition,
  fetchClosureList,
  fetchClosureOptions,
  fetchClosureOverview,
  fetchConsumptionDestinations,
  type ConsumptionDestination,
  fetchRedFlushOptions,
  fetchRedFlushDetail,
  fetchServerPagedClosureList,
  fetchPickingLooseStock,
  fetchPickingPackageLabelDetail,
  fetchPickingPackageLabels,
  fetchPickingRequisitions,
  fetchPickingUniqueCodes,
  fetchRecallBatches,
  fetchRecallInventory,
  processRequisition,
  generateShortage,
  receiveHighValueBillingCallback,
  resolveConsumptionProduct,
  reverseConsumption,
  returnTertiaryLoose,
  smartReplenishmentAnalysis,
  type ClosureOptions,
  type PackageLabelDetail
} from '../../api/operationalClosure'
import { fetchDepartmentWarehouses, type DepartmentWarehouseRelation } from '../../api/masterData'
import { consumeQuotaPackageByCode } from '../../api/udiTraceability'
import { formatApiErrorText, formatBusinessText, formatStatusText } from '../../utils/chineseDisplay'
import { usePagedFilters } from '../../composables/usePagedFilters'
import { formatDateTime } from '../../utils/dateTime'
import { csvCell, downloadCsvContent } from '../../utils/downloadCsv'
import type { PageResult } from '../../api/http'
import { postData as postReplenish } from '../../api/http'
import { useAuthStore } from '../../stores/auth'
import FinanceCreditDialog from '../../components/supply-chain/FinanceCreditDialog.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'

import {
  Columns3,
  ChevronDown
} from '@lucide/vue'
import { confirmWarehouseReturn, fetchWarehouseReturnQueue, type ReturnRecord } from '../../api/stockReturns'
import PickingWavesPanel from '../../components/supply-chain/PickingWaves.vue'
import { useFillHeightTable } from '../../composables/useFillHeightTable'
import { useSpdConfirm } from '../../composables/useSpdConfirm'

const route = useRoute()
const router = useRouter()
const { ask, ConfirmHost: SpdConfirmHost } = useSpdConfirm()
const loading = ref(false)
const actionError = ref('')
const recallDialogError = ref('')
const deliverySubmitting = ref(false)
const confirmingWarehouseReturn = ref('')
const reversingConsumption = ref(false)
const auth = useAuthStore()
const financeCredit = ref<InstanceType<typeof FinanceCreditDialog>>()
const canCredit = computed(() => auth.currentUser?.dataScope === 1 && auth.canWrite('settlement-reconciliation'))

/** 各业务动作的兜底失败文案，避免一律显示"操作失败" */
const ACTION_FAILURE_TEXT: Record<string, string> = {
  shortage: '补货任务生成失败，请重试',
  requisition: '科室申领提交失败，请重试',
  approveRequisition: '申领审批失败，请重试',
  rejectRequisition: '申领驳回失败，请重试',
  delivery: '拣配出库失败，请重试',
  consumption: '消耗登记失败，请检查科室库存后重试',
  reverse: '反消耗红冲失败，请重试',
  pda: 'PDA 离线补传失败，请重试',
  cold: '冷链异常登记失败，请重试',
  recall: '召回隔离失败，请重试',
  bindPatient: '患者绑定失败，请重试',
  billingCallback: '计费回传失败，请重试'
}
const rows = ref<Record<string, unknown>[]>([])
const analysisRows = ref<Record<string, unknown>[]>([])
const pickingRequisitionRows = ref<Record<string, unknown>[]>([])
const pickingFilters = reactive({ deptCode: '', dateFrom: '', dateTo: '' })
const appliedPickingFilters = ref({ ...pickingFilters })
let pickingRequestVersion = 0
const pickingPackageRows = ref<Record<string, unknown>[]>([])
const selectedPickingRequisitionNo = ref('')
const selectedPickingItemId = ref('')
const selectedPickingItemType = ref('loose')
const selectedPickingRequisition = ref<Record<string, unknown> | null>(null)
const selectedPickingLabels = ref<string[]>([])
const pickingDialogOpen = ref(false)
const completedPickingItemIds = ref<Set<string>>(new Set())
const PICKING_DIALOG_TABLE_MAX_HEIGHT = 360
const pickingPackageScanCode = ref('')
const pickingUniqueCodeRows = ref<Array<Record<string, unknown>>>([])
const selectedPickingUniqueCodes = ref<string[]>([])
const pickingLooseRows = ref<Array<Record<string, unknown> & { pickQty?: number }>>([])
const pickingLooseLoading = ref(false)
const pickingLooseError = ref('')
const pickingLooseStatus = computed(() => {
  if (selectedPickingItemType.value !== 'loose') return ''
  if (pickingLooseLoading.value) return '正在查询散货…'
  if (pickingLooseError.value) return pickingLooseError.value
  if (!pickingLooseRows.value.length) return '当前库房没有该商品的可用散货'
  return ''
})
let pickingSourceRequest = 0
const maxPickingDetailSize = 50
const pickingDetailSize = ref(10)
const pickingDetailPage = ref(1)
const pickingDetailTotal = computed(() => {
  switch (selectedPickingItemType.value) {
    case 'unique_code': return pickingUniqueCodeRows.value.length
    case 'quota_package': return pickingPackageRows.value.length
    case 'loose': return pickingLooseRows.value.length
    default: return 0
  }
})
const pickingDetailLastPage = computed(() => Math.max(1, Math.ceil(pickingDetailTotal.value / pickingDetailSize.value)))

function pagePickingDetails<T>(rows: T[]) {
  const start = (pickingDetailPage.value - 1) * pickingDetailSize.value
  return rows.slice(start, start + pickingDetailSize.value)
}

function changePickingDetailSize(size: number) {
  pickingDetailSize.value = Math.min(size, maxPickingDetailSize)
  pickingDetailPage.value = 1
}

const linkedWarehouses = ref<Pick<DepartmentWarehouseRelation, 'warehouseId' | 'name' | 'type'>[]>([])
const consumptionDestinations = ref<ConsumptionDestination[]>([])
const canRegisterConsumption = computed(() => auth.canWrite('department-consumption'))
const summary = ref<Record<string, number>>({})
const analysisDialogOpen = ref(false)
const replenishmentDetail = ref<Record<string, unknown> | null>(null)
const appliedReplenishmentFilters = ref<Record<string, string>>({})
const canAnalyzeShortage = computed(() => auth.canWrite('replenishment-task'))
const canGenerateShortage = computed(() => auth.canWrite('shortage-reminder'))
const generatingTask = ref(false)
const analysisLoading = ref(false)
const analysisError = ref('')
const analysisMeta = ref<Record<string, unknown> | null>(null)
const autoSmartAnalysisHandled = ref(false)
const currentPage = ref(1)
const pageSize = ref(20)
const totalItems = ref(0)

// 待拣配申领单前端分页
const pickingPage = ref(1)
const pickingSize = ref(20)
const pickingTotal = ref(0)
const options = ref<ClosureOptions>({ departments: [], warehouses: [], products: [], balances: [] })
const packageDetail = ref<PackageLabelDetail | null>(null)
const packageDetailOpen = ref(false)
const packageDetailLoading = ref(false)

/** 拣配配送只展示一级库（中心库）库房，出库来源为一级库库存 */
const primaryWarehouses = computed(() =>
  options.value.warehouses.filter((item) =>
    /一级|中心/.test(String(item.warehouseType ?? ''))
  )
)

/** 待拣配申领单前端分页展示 */
const paginatedPickingRequisitions = computed(() => {
  const start = (pickingPage.value - 1) * pickingSize.value
  return pickingRequisitionRows.value.slice(start, start + pickingSize.value)
})

/** 拣配配送底部表格：history type */

const form = reactive({
  deptName: '',
  deptCode: '',
  warehouseId: '' as number | '',
  warehouseName: '',
  productCode: '',
  quantity: 1,
  minQty: 1,
  currentQty: 0,
  replenishQty: '' as number | '',
  replenishmentDays: 7 as number | 'custom',
  customReplenishmentDays: '' as number | '',
  requisitionNo: '',
  period: '2026-05',
  deviceNo: 'PDA-001',
  operationType: 'delivery_sign',
  temperature: 9,
  severity: 'high',
  reason: '召回隔离',
  patientNo: '',
  patientNameMasked: '',
  uniqueCodes: '',
  externalChargeNo: ''
})

let pendingConsumption: { key: string; operationId: string } | undefined
const tertiaryTarget = ref<number>()
const tertiaryChoices = computed(() => {
  const current = linkedWarehouses.value.find(item => item.warehouseId === form.warehouseId)
  if (!current || /三级|tertiary/i.test(current.type)) return []
  return linkedWarehouses.value.filter(item => item.warehouseId && /三级|tertiary/i.test(item.type))
})
watch([() => form.warehouseId, () => form.deptCode], () => { tertiaryTarget.value = undefined })

function consumptionOperationId(payload: object) {
  const key = JSON.stringify(payload)
  if (pendingConsumption?.key !== key) {
    const operationId = Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, '0')).join('')
    pendingConsumption = { key, operationId }
  }
  return pendingConsumption.operationId
}

const consumptionQueryCode = ref('')
const consumptionResolved = ref<Record<string, unknown> | null>(null)
const consumptionResolving = ref(false)
const consumptionSubmitting = ref(false)
const consumptionScanInputRef = ref<HTMLInputElement | null>(null)
const consumptionQtyInputRef = ref<HTMLInputElement | null>(null)
const recallBatches = ref<Array<Record<string, unknown>>>([])
const recallBatchesLoading = ref(false)
let recallRequest = 0
let recallScopeRequest = 0
const recallBatchId = ref<number | null>(null)
const recallDialogOpen = ref(false)
const recallSubmitting = ref(false)
const conflictNames: Record<string, string> = {
  patientNo: '患者编号', sourceSystem: '来源系统', externalChargeNo: '原收费流水号',
  quantity: '数量', amount: '金额', uniqueCode: '唯一码', udiCode: 'UDI',
  productCode: '耗材编码', deptName: '科室', operationNo: '手术编号',
  patientDept: '患者科室', orderingDept: '开单科室', executingDept: '执行科室',
  actualDept: '实际科室', legacy: '历史未分类'
}
function conflictText(kinds: string) {
  return kinds.split(',').map(kind => conflictNames[kind] ?? kind).join('、')
}
async function reviewConflict(item: number, version: number, kinds: string) {
  const reason = window.prompt(`请核对原计费流水的${conflictText(kinds)}差异，填写保留原计费记录的依据（最多300字）。本次复核针对同一收费流水，不会自动确认结算。`)
  if (!reason?.trim()) return
  if (reason.trim().length > 300) return notifyError('复核依据不能超过300字')
  try {
    await reviewBillingConflict(item, version, reason.trim())
    notifySuccess('计费差异已复核')
    await loadData()
  } catch (e) { notifyError(apiErrorText(e, '复核失败')) }
}
const qualityType = ref('')
const qualityLevel = ref('')
const freezeQty = ref('')
const freezeCode = ref('')
const freezeKind = ref('quality')
async function reviewFreeze(no: string, approve: boolean) {
  const title = approve ? '批准解除管理冻结' : '申请解除管理冻结'
  if (!await ask({ title, description: no, confirmText: title, cancelText: '取消', tone: 'warning' })) return
  try {
    await releaseFreeze(no, approve ? 'approve' : 'request')
    await loadData()
  } catch (e) { notifyError(apiErrorText(e, '解除失败')) }
}
const recallBusinessType = ref<'recall' | 'isolate'>('recall')
const recallScope = ref<'all' | 'primary' | 'secondary' | 'tertiary'>('all')
const defaultRecallHistoryFilters = { dateFrom: '', dateTo: '', productName: '', productCode: '', deptName: '' }
const recallHistoryFilters = reactive({ ...defaultRecallHistoryFilters })
const appliedRecallHistoryFilters = ref({ ...defaultRecallHistoryFilters })
const recallHistoryError = ref('')
const recallDetailOpen = ref(false)
const recallDetailRow = ref<Record<string, unknown> | null>(null)
const showRecallMoreFilters = ref(false)
const showPdaMoreFilters = ref(false)
const showSettlementMoreFilters = ref(false)
const recallTabs = [
  { key: 'inventory', label: '可召回库存' },
  { key: 'history', label: '召回与隔离记录' }
] as const
type RecallTab = typeof recallTabs[number]['key']
const recallTab = ref<RecallTab>('inventory')
function changeRecallTab(tab: RecallTab) {
  if (recallTab.value === tab) return
  recallTab.value = tab
  if (tab === 'history') { currentPage.value = 1; void loadData() }
  else void loadRecallInventory()
}
function openRecallDetail(row: Record<string, unknown>) { recallDetailRow.value = row; recallDetailOpen.value = true }
const recallPageSummary = computed(() => [
  { label: '记录总数', value: totalItems.value },
  { label: '本页召回', value: rows.value.filter((r) => String(r.businessType || '') === 'recall').length },
  { label: '本页隔离', value: rows.value.filter((r) => String(r.businessType || '') === 'isolate').length }
])
const receivingRecallNo = ref('')
const recallBatchNo = ref('')
const recallInventoryRows = ref<Array<Record<string, unknown>>>([])
const frozenBatches = ref<Array<Record<string, unknown>>>([])

const pageCode = computed(() => String(route.meta.operationalType || route.params.code))
const type = computed(() => {
  if (['shortage-reminder', 'replenishment-task'].includes(pageCode.value)) return 'shortage'
  if (['picking-distribution', 'picking-delivery'].includes(pageCode.value)) return 'delivery'
  if (['department-requisition'].includes(pageCode.value)) return 'requisition'
  if (['department-consumption', 'reverse-consumption'].includes(pageCode.value)) return 'consumption'
  if (pageCode.value === 'red-flush-management') return 'red-flush'
  if (['settlement-reconciliation', 'supplier-detail-caliber'].includes(pageCode.value)) return 'settlement'
  if (['pda-offline-record'].includes(pageCode.value)) return 'pda'
  if (['cold-chain-monitoring', 'recall-isolation'].includes(pageCode.value)) return 'risk'
  if (['high-value-consumables'].includes(pageCode.value)) return 'high-value'
  return 'shortage'
})
const isRecallPage = computed(() => pageCode.value === 'recall-isolation')
const titleMap: Record<string, string> = {
  shortage: '缺货补货闭环',
  delivery: '拣配配送',
  requisition: '科室申领',
  consumption: '科室消耗',
  settlement: '结算对账',
  pda: 'PDA 离线记录',
  risk: '冷链异常 / 召回隔离',
  'high-value': '高值使用计费基础'
}
const title = computed(() => {
  if (pageCode.value === 'red-flush-management') return '红冲管理'
  if (isRecallPage.value) return '召回与隔离'
  if (pageCode.value === 'cold-chain-monitoring') return '冷链监控'
  return titleMap[type.value]
})

/**
 * 动作条右侧是否有可显示的按钮。
 *
 * 「动作区」原本是一个始终渲染的 .hospital-action-row 容器，
 * 在红冲 / 结算对账 / PDA 离线补传 / 召回隔离等分支下**没有任何子节点**，
 * 于是在筛选栏下方留下一条「空的有边框白条」（用户诉求：把这个空白边框删掉）。
 *
 * 现在右侧动作区由这个计算属性把关：
 *   - 有按钮 → 渲染 .spd-action-bar__aside；
 *   - 无按钮 → 整块不渲染，页面上不会出现空边框容器。
 */
const hasActionButtons = computed(() => {
  if (type.value === 'shortage') return true
  if (type.value === 'requisition') return true
  if (type.value === 'delivery') return true
  if (type.value === 'consumption') return canRegisterConsumption.value
  if (type.value === 'risk' && !isRecallPage.value) return true
  return false
})

const replenishmentDayOptions = [5, 7, 15, 30]
// 科室消耗「登记消耗」可用条件：已扫码定位商品、已选科室/库房、数量为正整数
const consumptionReady = computed(() => {
  if (!canRegisterConsumption.value) return false
  if (type.value !== 'consumption') return false
  if (!consumptionResolved.value) return false
  if (!form.deptCode && !form.deptName) return false
  if (!form.warehouseId && !form.warehouseName) return false
  const qty = Number(form.quantity)
  return Number.isInteger(qty) && qty > 0
})
function focusConsumptionScan() {
  nextTick(() => consumptionScanInputRef.value?.focus())
}
function clearConsumptionEntry() {
  consumptionQueryCode.value = ''
  consumptionResolved.value = null
  form.quantity = 1
  form.uniqueCodes = ''
  focusConsumptionScan()
}
async function submitConsumption() {
  if (consumptionSubmitting.value) return
  if (!form.deptCode && !form.deptName) { notifyError('请先选择科室', 'warning'); return }
  if (!form.warehouseId && !form.warehouseName) { notifyError('请先选择库房', 'warning'); return }
  if (!consumptionResolved.value) { notifyError('请先扫码定位商品，再登记消耗', 'warning'); focusConsumptionScan(); return }
  const qty = Number(form.quantity)
  if (!Number.isInteger(qty) || qty <= 0) { notifyError('消耗数量必须为正整数', 'warning'); return }
  consumptionSubmitting.value = true
  try {
    await runAction('consumption')
  } finally {
    consumptionSubmitting.value = false
  }
}
const selectedDepartment = computed(() => options.value.departments.find(item =>
  type.value === 'consumption' && form.deptCode ? item.deptCode === form.deptCode : item.deptName === form.deptName))
const warehouseChoices = computed(() => {
  if (type.value === 'delivery') return primaryWarehouses.value
  if (isRecallPage.value) {
    const pattern = recallScope.value === 'primary' ? /一级|中心/ : recallScope.value === 'secondary' ? /二级/ : /三级/
    return options.value.warehouses.filter(item => pattern.test(String(item.warehouseType || '')))
  }
  if (['shortage', 'requisition', 'consumption'].includes(type.value)) {
    return linkedWarehouses.value.map(item => ({ warehouseName: item.name, warehouseId: item.warehouseId }))
  }
  return options.value.warehouses
})
const effectiveReplenishmentDays = computed(() => {
  const raw = form.replenishmentDays === 'custom' ? form.customReplenishmentDays : form.replenishmentDays
  const days = Number(raw)
  return Number.isFinite(days) && days > 0 ? days : 7
})

const settlementLoadError = ref('')
const settlementSummary = ref<Record<string, number>>({})
const appliedSettlementFilters = ref<Readonly<Record<string, string>>>({})
const settlementExporting = ref(false)
const settlementSortOrders = ['ascending', 'descending', null]
const settlementSort = computed(() => {
  const { sort, order } = route.query
  if (typeof sort !== 'string' || !OCSETTLEMENT_COL_DEFAULTS.some(column => column.key === sort)
      || (order !== 'asc' && order !== 'desc')) return undefined
  return { prop: sort, order: order === 'asc' ? 'ascending' as const : 'descending' as const }
})
const settlementSortLabel = computed(() => OCSETTLEMENT_COL_DEFAULTS.find(column => column.key === settlementSort.value?.prop)?.label)
const settlementAnnouncement = ref('')
const settlementDatePreset = ref('')
const redFlushOptions = ref<Awaited<ReturnType<typeof fetchRedFlushOptions>>>({ departments: [], warehouses: [] })
const redFlushFilters = reactive({ deptCode: '', warehouseId: '' })
const appliedRedFlushFilters = ref({ ...redFlushFilters })
const redFlushError = ref('')
const redFlushDetailOpen = ref(false)
const redFlushDetailLoading = ref(false)
const redFlushDetailError = ref('')
const redFlushDetail = ref<Awaited<ReturnType<typeof fetchRedFlushDetail>>>()
let redFlushDetailVersion = 0

async function openRedFlushDetail(row: Record<string, unknown>) {
  const version = ++redFlushDetailVersion
  redFlushDetailOpen.value = true
  redFlushDetail.value = undefined
  redFlushDetailError.value = ''
  redFlushDetailLoading.value = true
  try {
    const detail = await fetchRedFlushDetail(String(row.bizNo))
    if (version === redFlushDetailVersion) redFlushDetail.value = detail
  } catch (error) {
    if (version === redFlushDetailVersion) redFlushDetailError.value = apiErrorText(error, '红冲明细加载失败')
  } finally {
    if (version === redFlushDetailVersion) redFlushDetailLoading.value = false
  }
}
const redFlushWarehouses = computed(() =>
  redFlushOptions.value.warehouses.filter(item => item.deptCode === redFlushFilters.deptCode))
const {
  filters: settlementFilters, filterError: settlementFilterError, apply: applySettlementFilters,
  reset: resetSettlementFilters, load: loadSettlement, beginRequest: beginClosureRequest
} = usePagedFilters({
  defaults: { dateFrom: '', dateTo: '', traceCode: '', deptName: '', productKeyword: '', goodsType: '' },
  page: currentPage,
  size: pageSize,
  loading,
  loadError: settlementLoadError,
  errorMessage: '结算明细加载失败',
  isActive: () => type.value === 'settlement',
  fetchPage: params => fetchServerPagedClosureList('settlement', settlementRequest(params)),
  onPage: (result, filters) => {
    rows.value = result.rows
    totalItems.value = result.total
    settlementSummary.value = result.summary ?? {}
    appliedSettlementFilters.value = filters
    settlementAnnouncement.value = `已按${settlementSortLabel.value || '申领时间'}${settlementSort.value?.order === 'ascending' ? '升序' : '降序'}排列，共 ${result.total} 条`
  },
  onError: () => {
    rows.value = []
    totalItems.value = 0
    settlementSummary.value = {}
  }
})

function settlementRequest(params: Readonly<Record<string, string>>) {
  const sort = settlementSort.value
  return sort ? { ...params, sortBy: sort.prop, sortDirection: sort.order === 'ascending' ? 'asc' : 'desc' } : { ...params }
}

function setSettlementSort({ prop, order }: { prop?: string; order: string | null }) {
  if (syncingSettlementSort || type.value !== 'settlement') return
  const query = { ...route.query }
  delete query.sort
  delete query.order
  if (prop && order) {
    query.sort = prop
    query.order = order === 'ascending' ? 'asc' : 'desc'
  }
  void router.push({ path: route.path, query })
}

function localDateInput(date: Date) {
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${date.getFullYear()}-${month}-${day}`
}

function applySettlementDatePreset(preset: 'today' | 'week' | 'month' | '') {
  settlementDatePreset.value = preset
  const end = new Date()
  const start = new Date(end)
  if (preset === 'week') start.setDate(start.getDate() - 6)
  if (preset === 'month') start.setDate(1)
  settlementFilters.dateFrom = preset ? localDateInput(start) : ''
  settlementFilters.dateTo = preset ? localDateInput(end) : ''
  applySettlementFiltersWithGuard()
}

function resetSettlementQuery() {
  settlementDatePreset.value = ''
  resetSettlementFilters()
}

async function exportSettlementDetails() {
  if (settlementExporting.value) return
  settlementExporting.value = true
  const params = settlementRequest(appliedSettlementFilters.value)
  try {
    const detailRows: Record<string, unknown>[] = []
    for (let page = 1; ; page++) {
      const result = await fetchServerPagedClosureList('settlement', { ...params, page: String(page), size: '100' })
      detailRows.push(...result.rows)
      if (!result.rows.length || detailRows.length >= result.total) break
    }
    const lines = [
      OCSETTLEMENT_COL_DEFAULTS.map(column => csvCell(column.label)).join(','),
      ...detailRows.map(row => [
        row.settlementNo, [row.settlementDept, row.settlementWarehouse].join(' / '), row.requisitionTypeLabel,
        [row.productName, row.productCode].join(' / '), [row.specModel, row.unit].join(' / '),
        [row.manufacturerName, row.registrationNo].join(' / '), row.settlementCampus, row.settlementSupplier, settlementGoodsLabel(row.goodsType),
        row.unitPrice, row.settlementQuantity, row.packageCount, row.looseQuantity, row.highValueQuantity, row.settlementAmount,
        [row.volumeBased, row.medicalInsurancePayment].join(' / '), [row.uid, row.uniqueCode, row.quotaPackageCode].join(' / '),
        [row.patientName, row.financeDepartment].join(' / '),
        [row.settlementOperator, row.requisitionTime, row.settlementTime, row.createTime].join(' / '), formatStatusText(row.status)
      ].map(csvCell).join(','))
    ]
    downloadCsvContent('结算对账.csv', lines.join('\n'))
  } catch (error) {
    notifyErrorShared(apiErrorText(error, '结算明细导出失败'))
  } finally {
    settlementExporting.value = false
  }
}

/**
 * 结算明细筛选的「查询」。
 *
 * 日期区间规则（产品硬约束）：**开始时间不得晚于结束时间**。
 * usePagedFilters 内部也会拦截，但只写页面内联错误条；这里在请求发出前
 * 统一用 notifyError 给出明确提示，并且不触发任何网络请求。
 */
function applySettlementFiltersWithGuard() {
  const { dateFrom, dateTo } = settlementFilters
  if (dateFrom && dateTo && dateFrom > dateTo) {
    notifyWarning('开始日期不能晚于结束日期')
    return
  }
  applySettlementFilters()
}

function settlementGoodsLabel(value: unknown) {
  return ({ high_value: '高值耗材', quota_package: '定数包', loose: '散货', unknown: '待核对货型' } as Record<string, string>)[String(value)] || '-'
}

function shortagePayload() {
  return {
    ...form,
    replenishmentDays: effectiveReplenishmentDays.value,
    replenishQty: form.replenishQty === '' ? undefined : form.replenishQty
  }
}

async function confirmReplenishment(taskNo: string) {
  try {
    await postReplenish('/operational-closure/shortage/confirm', { taskNo })
    notifySuccess('已确认补货')
    await loadData()
  } catch (e) { notifyError(apiErrorText(e, '确认补货失败')) }
}

async function loadLinkedWarehouses(isCurrent = () => true, propagateError = false) {
  const requestedType = type.value
  const deptCode = selectedDepartment.value?.deptCode
  if (requestedType === 'consumption') {
    linkedWarehouses.value = consumptionDestinations.value
      .filter(item => item.deptCode === deptCode)
      .map(item => ({ warehouseId: item.warehouseId, name: item.warehouseName, type: item.warehouseType }))
    const selected = linkedWarehouses.value.find(item => item.warehouseId === form.warehouseId) || linkedWarehouses.value[0]
    form.warehouseId = selected?.warehouseId ?? ''
    form.warehouseName = selected?.name || ''
    return
  }
  if (!deptCode) {
    linkedWarehouses.value = []
    if (type.value !== 'delivery') form.warehouseName = ''
    return
  }
  const isCurrentDepartment = () =>
    isCurrent() && type.value === requestedType && selectedDepartment.value?.deptCode === deptCode
  try {
    const warehouses = await fetchDepartmentWarehouses(deptCode)
    if (!isCurrentDepartment()) return
    linkedWarehouses.value = warehouses.filter(item => Number(item.selected ?? 0) === 1)
    // 选择科室时默认带出科室所关联的库房
    const preferred = linkedWarehouses.value[0]?.name || ''
    if (!linkedWarehouses.value.some(item => item.name === form.warehouseName)) {
      form.warehouseName = preferred
    }
  } catch (error) {
    if (!isCurrentDepartment()) return
    linkedWarehouses.value = []
    if (type.value !== 'delivery') form.warehouseName = ''
    if (propagateError) throw error
    notifyError(apiErrorText(error, '关联库房加载失败'))
  }
}

function applyRouteSmartDefaults() {
  const deptName = String(route.query.deptName || '').trim()
  const warehouseName = String(route.query.warehouseName || '').trim()
  if (deptName) form.deptName = deptName
  if (warehouseName) form.warehouseName = warehouseName
}

async function maybeOpenRouteSmartAnalysis() {
  if (autoSmartAnalysisHandled.value || route.query.autoSmart !== '1' || type.value !== 'shortage') return
  autoSmartAnalysisHandled.value = true
  applyRouteSmartDefaults()
  await openSmartAnalysis()
}

async function loadData() {
  const requestedType = type.value
  const recallPage = isRecallPage.value
  if (requestedType === 'settlement') return loadSettlement()
  const isLatest = beginClosureRequest()
  if (requestedType === 'delivery' && !canPick.value) {
    loading.value = false
    if (deliveryTab.value === 'returns') await returnQueue.load()
    if (deliveryTab.value === 'recalls') await recallQueue.load()
    return
  }
  const isCurrent = () => isLatest() && type.value === requestedType && isRecallPage.value === recallPage
  loading.value = true
  if (requestedType === 'red-flush') {
    redFlushError.value = ''
    try {
      const [filterOptions, result] = await Promise.all([
        fetchRedFlushOptions(),
        fetchServerPagedClosureList('red-flush', {
          ...appliedRedFlushFilters.value, page: String(currentPage.value), size: String(pageSize.value)
        })
      ])
      if (!isCurrent()) return
      redFlushOptions.value = filterOptions
      rows.value = result.rows
      totalItems.value = result.total
      pageSize.value = result.size
    } catch (cause) {
      if (!isCurrent()) return
      rows.value = []
      totalItems.value = 0
      redFlushError.value = apiErrorText(cause, '红冲记录加载失败')
    } finally {
      if (isCurrent()) loading.value = false
    }
    return
  }
  try {
    if (recallPage) recallHistoryError.value = ''
    if (requestedType === 'consumption') {
      const [history, destinations] = await Promise.all([
        fetchClosureList('consumption', { page: String(currentPage.value), size: String(pageSize.value) }),
        canRegisterConsumption.value ? fetchConsumptionDestinations() : []
      ])
      if (!isCurrent()) return
      rows.value = history.rows
      totalItems.value = history.total
      consumptionDestinations.value = destinations
      const departments = [...new Map(destinations.map(item => [item.deptCode, item])).values()]
      options.value = { departments, warehouses: [], products: [], balances: [] }
      const department = departments.find(item => item.deptCode === form.deptCode) || departments[0]
      form.deptCode = department?.deptCode || ''
      form.deptName = department?.deptName || ''
      await loadLinkedWarehouses(isCurrent)
      return
    }
    applyRouteSmartDefaults()
    const [overview, optionData, listData] = await Promise.all([
      fetchClosureOverview(),
      fetchClosureOptions(),
      recallPage ? fetchServerPagedClosureList('recall', {
        ...appliedRecallHistoryFilters.value, page: String(currentPage.value), size: String(pageSize.value)
      }) : requestedType === 'delivery' ? null
        : fetchClosureList(requestedType, {
            ...(requestedType === 'shortage' ? appliedReplenishmentFilters.value : {}),
            page: String(currentPage.value), size: String(pageSize.value)
          })
    ])
    if (!isCurrent()) return
    summary.value = overview.summary
    options.value = optionData
    rows.value = listData?.rows ?? []
    totalItems.value = listData?.total ?? 0
    if (requestedType !== 'shortage' && !form.deptName && optionData.departments[0]) form.deptName = optionData.departments[0].deptName
    applyRouteSmartDefaults()
    if (['shortage', 'requisition'].includes(type.value)) {
      await loadLinkedWarehouses(isCurrent)
      if (!isCurrent()) return
    } else if (!form.warehouseName && optionData.warehouses[0]) {
      form.warehouseName = optionData.warehouses[0].warehouseName
    }
    if (!form.productCode && optionData.products[0]) form.productCode = optionData.products[0].productCode
    if (type.value === 'delivery') {
      // 拣配配送只允许选择一级库（中心库），展示一级库库存
      if (!primaryWarehouses.value.some(item => item.warehouseName === form.warehouseName)) {
        form.warehouseName = primaryWarehouses.value.find(item => item.warehouseName === 'SPD中心库')?.warehouseName
          || primaryWarehouses.value[0]?.warehouseName || ''
      }
      await loadPickingRequisitions(isCurrent)
    }
    await maybeOpenRouteSmartAnalysis()
  } catch (cause) {
    if (!isCurrent()) return
    if (!recallPage) throw cause
    rows.value = []
    totalItems.value = 0
    recallHistoryError.value = apiErrorText(cause, '召回与隔离记录加载失败')
  } finally {
    if (isCurrent()) loading.value = false
  }
}

const deliveryTabs = [
  { key: 'picking', label: '拣配管理' },
  { key: 'waves', label: '补货与波次协同' },
  { key: 'returns', label: '科室退货确认' },
  { key: 'recalls', label: '召回确认' }
] as const
type DeliveryTab = typeof deliveryTabs[number]['key']
/** 拣配配送只保留待拣配申领单一张列表；拣配明细统一在选择后的弹窗中展示 */
const canPick = computed(() => auth.hasPermission('department-requisition:pick'))
const canManageWaves = computed(() => canPick.value && auth.supports('picking-wave'))
const wavesPanel = ref<InstanceType<typeof PickingWavesPanel>>()
function requiresClaim(row: Record<string, unknown>) {
  return Boolean(row.waveNo) && Number(row.mine) !== 1
}
const visibleDeliveryTabs = computed(() => deliveryTabs.filter(tab =>
  tab.key === 'waves' ? canManageWaves.value : tab.key === 'picking' ? canPick.value : auth.canWrite('picking-delivery')
))
const deliveryTab = ref<DeliveryTab>(visibleDeliveryTabs.value[0]?.key ?? 'picking')
function isPickingCompleted(row: Record<string, unknown>) {
  return completedPickingItemIds.value.has(String(row.itemId || ''))
}

function useDeliveryQueue<T>(fetchPage: (params: { page: number; size: number }) => Promise<PageResult<T>>, errorMessage: string) {
  const result = ref<PageResult<T>>({ rows: [], total: 0, page: 1, size: 20 })
  const loading = ref(false)
  const error = ref('')
  let version = 0

  async function load(page = result.value.page, size = result.value.size) {
    if (type.value !== 'delivery' || !auth.canWrite('picking-delivery')) return
    const request = ++version
    loading.value = true
    error.value = ''
    try {
      let data = await fetchPage({ page, size })
      if (request !== version) return
      while (data.page > Math.max(1, Math.ceil(data.total / data.size))) {
        data = await fetchPage({ page: Math.max(1, Math.ceil(data.total / data.size)), size: data.size })
        if (request !== version) return
      }
      result.value = data
    } catch (cause) {
      if (request !== version) return
      result.value = { ...result.value, rows: [] }
      error.value = apiErrorText(cause, errorMessage)
    } finally {
      if (request === version) loading.value = false
    }
  }

  return reactive({ result, loading, error, load })
}

const departmentReturnStatuses = {
  pending_confirm: { label: '待确认', tone: 'pending' },
  confirmed: { label: '已确认', tone: 'enabled' },
  cancelled: { label: '已取消', tone: '' }
}
const departmentReturnStatus = ref('all')
const returnQueue = useDeliveryQueue(
  params => fetchWarehouseReturnQueue({ ...params, status: departmentReturnStatus.value }),
  '科室退库单加载失败'
)
const recallQueue = useDeliveryQueue(fetchPendingRecallReceipts, '召回待签收列表加载失败')

function departmentReturnBadge(status: string) {
  return departmentReturnStatuses[status as keyof typeof departmentReturnStatuses] ?? { label: '未知状态', tone: '' }
}

function refreshDeliveryTab() {
  if (deliveryTab.value === 'waves') return wavesPanel.value?.load()
  if (deliveryTab.value === 'returns') return returnQueue.load()
  if (deliveryTab.value === 'recalls') return recallQueue.load()
  return loadData()
}

function changeDeliveryTab(tab: DeliveryTab) {
  if (deliveryTab.value === tab) return
  deliveryTab.value = tab
  void refreshDeliveryTab()
}

async function confirmDepartmentReturn(row: ReturnRecord) {
  if (row.status !== 'pending_confirm' || confirmingWarehouseReturn.value || !auth.canWrite('picking-delivery')) return
  confirmingWarehouseReturn.value = row.returnNo
  try {
    const confirmed = await ask({
      title: '确认科室退库',
      description: `确认退库单「${row.returnNo}」的实物已到达 ${row.destinationWarehouse || '中心库'}？`,
      confirmText: '确认退库',
      cancelText: '取消',
      tone: 'warning'
    })
    if (!confirmed) {
      return
    }
    await confirmWarehouseReturn(row.returnNo)
    await returnQueue.load()
    notifySuccess(`科室退库已确认：${row.returnNo}`)
  } catch (cause) {
    notifyError(apiErrorText(cause, '科室退库确认失败'))
  } finally {
    confirmingWarehouseReturn.value = ''
  }
}

/**
 * 统一筛选栏（SpdFilterBar 默认操作区）的「查询」处理。
 *
 * 根因修复（补货任务点击「查询」无任何网络请求）：
 *   SpdFilterBar 的默认操作区会渲染 `type="submit"` 的「查询」按钮，
 *   并在点击时 emit('submit')。本页面原先只写了筛选栏组件而没有监听
 *   @submit / @reset，页面上也不存在 form 元素，因此按钮点击后既不提交表单
 *   也不触发任何处理函数 —— 表现为「点查询没反应、不发请求」。
 *   现在显式监听这两个事件，按当前页面类型分发到对应的查询逻辑。
 */
function applyFilterBarFilters() {
  if (type.value === 'delivery') {
    // 拣配配送的日期筛选在独立的 picking 筛选表单里
    void applyPickingFilters()
    return
  }
  if (isRecallPage.value) {
    // 顶部筛选栏只查询「可召回库存」范围，与下方历史记录筛选相互独立，避免误刷新历史列表
    void loadRecallInventory()
    return
  }
  if (type.value === 'shortage') {
    if (loading.value) return
    appliedReplenishmentFilters.value = {
      deptName: form.deptName,
      warehouseName: form.warehouseName,
      periodDays: String(effectiveReplenishmentDays.value)
    }
  }
  // 补货任务 / 科室申领 / 科室消耗 / 冷链 / PDA 等页面：列表范围由服务端按
  // 当前登录人权限限定，查询动作即重新拉取当前列表与选项数据。
  currentPage.value = 1
  void loadData()
}

/** 统一筛选栏的「重置」处理：清空本页筛选条件后重新查询。 */
function resetFilterBarFilters() {
  if (type.value === 'delivery') {
    resetPickingFilters()
    return
  }
  if (isRecallPage.value) {
    recallScope.value = 'all'
    form.deptName = ''
    form.warehouseName = ''
    form.productCode = ''
    recallInventoryRows.value = []
    return
  }
  form.deptName = ''
  form.warehouseName = ''
  form.productCode = ''
  form.quantity = 1
  // 复位到与 form 初始声明一致的默认值：
  // replenishmentDays 是 number | 'custom'，temperature 是 number，
  // 二者都不能赋空串（否则筛选永远带着非法值去查询）。
  form.replenishmentDays = 7
  if (type.value === 'shortage') appliedReplenishmentFilters.value = {}
  form.deviceNo = ''
  form.temperature = 9
  // recallBatchNo 是独立的 ref，不在 form 里
  recallBatchNo.value = ''
  form.reason = ''
  form.uniqueCodes = ''
  form.deptCode = ''
  currentPage.value = 1
  void loadData()
}

function applyRecallHistoryFilters() {
  const { dateFrom, dateTo } = recallHistoryFilters
  if (dateFrom && dateTo && dateFrom > dateTo) {
    notifyWarning('开始日期不能晚于结束日期')
    return
  }
  appliedRecallHistoryFilters.value = { ...recallHistoryFilters }
  currentPage.value = 1
  void loadData()
}

function resetRecallHistoryFilters() {
  Object.assign(recallHistoryFilters, defaultRecallHistoryFilters)
  applyRecallHistoryFilters()
}

async function confirmRecallReceipt(row: PendingRecallReceipt) {
  const { recallNo, destinationWarehouse } = row
  if (receivingRecallNo.value || !auth.canWrite('picking-delivery')) return
  receivingRecallNo.value = recallNo
  try {
    const confirmed = await ask({
      title: '确认签收入库',
      description: `确认召回单「${recallNo}」的实物已到达 ${destinationWarehouse}？`,
      confirmText: '签收入库',
      cancelText: '取消',
      tone: 'warning'
    })
    if (!confirmed) {
      return
    }
    await receiveRecall(recallNo)
    await recallQueue.load()
    notifySuccess(`召回单已签收入库：${recallNo}`)
  } catch (cause) {
    notifyError(apiErrorText(cause, '召回退库签收失败'))
  } finally {
    receivingRecallNo.value = ''
  }
}

function applyRedFlushFilters() {
  appliedRedFlushFilters.value = { ...redFlushFilters }
  currentPage.value = 1
  void loadData()
}

function resetRedFlushFilters() {
  Object.assign(redFlushFilters, { deptCode: '', warehouseId: '' })
  applyRedFlushFilters()
}

async function loadPickingRequisitions(isCurrent = () => type.value === 'delivery') {
  if (!canPick.value) return
  const request = ++pickingRequestVersion
  const result = await fetchPickingRequisitions(Object.fromEntries(
    Object.entries(appliedPickingFilters.value).filter(([, value]) => value)
  ))
  if (!isCurrent() || request !== pickingRequestVersion) return
  pickingRequisitionRows.value = result.rows || []
  pickingTotal.value = pickingRequisitionRows.value.length
  const selectedStillPending = !isPickingCompleted({ itemId: selectedPickingItemId.value })
    && pickingRequisitionRows.value.some(row => String(row.itemId || '') === selectedPickingItemId.value)
  if (!selectedPickingItemId.value) {
    selectedPickingRequisitionNo.value = ''
    selectedPickingItemId.value = ''
    selectedPickingRequisition.value = null
    selectedPickingLabels.value = []
    pickingPackageRows.value = []
    pickingUniqueCodeRows.value = []
    pickingLooseRows.value = []
  } else if (selectedStillPending) {
    await loadPickingSources()
  } else {
    selectedPickingRequisitionNo.value = ''
    selectedPickingItemId.value = ''
    selectedPickingRequisition.value = null
    selectedPickingLabels.value = []
    pickingPackageRows.value = []
    pickingUniqueCodeRows.value = []
    pickingLooseRows.value = []
  }
}

async function applyPickingFilters() {
  if (pickingFilters.dateFrom && pickingFilters.dateTo && pickingFilters.dateFrom > pickingFilters.dateTo) {
    notifyWarning('开始日期不能晚于结束日期')
    return
  }
  appliedPickingFilters.value = { ...pickingFilters }
  pickingPage.value = 1
  selectedPickingItemId.value = ''
  selectedPickingRequisition.value = null
  pickingDialogOpen.value = false
  try {
    await loadPickingRequisitions()
  } catch (cause) {
    notifyError(apiErrorText(cause, '待拣配申领单查询失败'))
  }
}

function resetPickingFilters() {
  Object.assign(pickingFilters, { deptCode: '', dateFrom: '', dateTo: '' })
  void applyPickingFilters()
}

/** 申请明细类型展示：唯一码/定数包/散货，与申请单申请的商品明细类型配对 */
function itemTypeLabel(itemType: unknown) {
  switch (String(itemType || '')) {
    case 'high_value':
    case 'unique_code':
      return '唯一码'
    case 'quota_package':
      return '定数包'
    case 'loose':
      return '散货'
    default:
      return '散货'
  }
}

async function pickWaveItem(itemId: number) {
  if (!canManageWaves.value) return
  deliveryTab.value = 'picking'
  Object.assign(pickingFilters, { deptCode: '', dateFrom: '', dateTo: '' })
  appliedPickingFilters.value = { ...pickingFilters }
  selectedPickingItemId.value = ''
  try {
    await loadPickingRequisitions()
    if (deliveryTab.value !== 'picking' || type.value !== 'delivery') return
    const index = pickingRequisitionRows.value.findIndex(row => Number(row.itemId) === Number(itemId))
    const row = pickingRequisitionRows.value[index]
    if (!row || requiresClaim(row) || isPickingCompleted(row)) {
      notifyWarning('待拣数量或认领状态已变更，请刷新波次明细')
      return
    }
    pickingPage.value = Math.floor(index / pickingSize.value) + 1
    await selectPickingRequisition(row)
  } catch (cause) {
    notifyError(apiErrorText(cause, '加载待拣明细失败'))
  }
}

async function selectPickingRequisition(row: Record<string, unknown>) {
  if (!canPick.value || isPickingCompleted(row) || requiresClaim(row)) return
  selectedPickingRequisitionNo.value = String(row.requisitionNo || '')
  selectedPickingItemId.value = String(row.itemId || '')
  selectedPickingRequisition.value = row
  selectedPickingItemType.value = row.itemType === 'high_value' ? 'unique_code' : String(row.itemType || 'loose')
  form.requisitionNo = selectedPickingRequisitionNo.value
  form.deptName = String(row.deptName || form.deptName)
  if (row.sourceWarehouseName) form.warehouseName = String(row.sourceWarehouseName)
  form.productCode = String(row.productCode || form.productCode)
  form.quantity = Number(row.remainingQty || row.requisitionQty || 1)
  pickingDialogOpen.value = true
  pickingDetailPage.value = 1
  selectedPickingLabels.value = []
  selectedPickingUniqueCodes.value = []
  await loadPickingSources()
}

function openSelectedPickingDialog() {
  if (!canPick.value || !selectedPickingItemId.value || isPickingCompleted({ itemId: selectedPickingItemId.value })) return
  pickingDialogOpen.value = true
  pickingDetailPage.value = 1
}

function closePickingDialog() {
  if (deliverySubmitting.value) return
  pickingDialogOpen.value = false
}

async function loadPickingSources() {
  const request = ++pickingSourceRequest
  pickingLooseLoading.value = false
  pickingLooseError.value = ''
  if (!selectedPickingRequisitionNo.value || !selectedPickingItemId.value) {
    pickingPackageRows.value = []
    pickingUniqueCodeRows.value = []
    pickingLooseRows.value = []
    return
  }
  const itemType = selectedPickingItemType.value
  const baseParams = {
    requisitionNo: selectedPickingRequisitionNo.value,
    itemId: selectedPickingItemId.value,
    warehouseName: form.warehouseName
  }
  const isCurrent = () => request === pickingSourceRequest && type.value === 'delivery'
    && selectedPickingItemId.value === baseParams.itemId && form.warehouseName === baseParams.warehouseName
  if (itemType === 'unique_code') {
    const result = await fetchPickingUniqueCodes(baseParams)
    if (!isCurrent()) return
    pickingUniqueCodeRows.value = result.rows || []
    pickingPackageRows.value = []
    pickingLooseRows.value = []
    return
  }
  if (itemType === 'quota_package') {
    const labelsResult = await fetchPickingPackageLabels(baseParams)
    if (!isCurrent()) return
    pickingPackageRows.value = labelsResult.rows || []
    pickingLooseRows.value = []
  } else {
    pickingLooseRows.value = []
    pickingPackageRows.value = []
    pickingUniqueCodeRows.value = []
    pickingLooseLoading.value = true
    try {
      const looseResult = await fetchPickingLooseStock(baseParams)
      if (!isCurrent()) return
      pickingLooseRows.value = (looseResult.rows || []).map(row => ({ ...row, pickQty: 0 }))
    } catch (cause) {
      if (isCurrent()) pickingLooseError.value = apiErrorText(cause, '可用散货查询失败')
    } finally {
      if (isCurrent()) pickingLooseLoading.value = false
    }
  }
  pickingUniqueCodeRows.value = []
}

async function loadPickingLabels() {
  await loadPickingSources()
}

function togglePickingLabel(labelNo: string, checked: boolean) {
  const next = new Set(selectedPickingLabels.value)
  if (checked) {
    next.add(labelNo)
  } else {
    next.delete(labelNo)
  }
  selectedPickingLabels.value = [...next]
}

function scanPickingPackage() {
  const code = pickingPackageScanCode.value.trim()
  if (!code) return
  const matched = pickingPackageRows.value.find(row => String(row.labelNo || '').toLowerCase() === code.toLowerCase())
  if (!matched) {
    notifyError(`定数包码 ${code} 不属于当前申请商品或不在所选一级库`, 'warning')
    return
  }
  if (!selectedPickingLabels.value.includes(String(matched.labelNo))) {
    selectedPickingLabels.value = [...selectedPickingLabels.value, String(matched.labelNo)]
  }
  pickingPackageScanCode.value = ''
  notifySuccess(`已扫码选中定数包：${matched.labelNo}`)
}

function togglePickingUniqueCode(code: string, checked: boolean) {
  const next = new Set(selectedPickingUniqueCodes.value)
  if (checked) {
    next.add(code)
  } else {
    next.delete(code)
  }
  selectedPickingUniqueCodes.value = [...next]
}

/** 当前已选拣配总量（定数包按包内基础数量、唯一码按个数、散货按数量） */
const selectedLoosePickingTotal = computed(() => pickingLooseRows.value.reduce((sum, row) => sum + Number(row.pickQty || 0), 0))
const selectedPickingTotal = computed(() => {
  const labels = selectedPickingLabels.value.reduce((sum, labelNo) => {
    const row = pickingPackageRows.value.find(item => String(item.labelNo) === labelNo)
    return sum + Number(row?.packageQuantity || 0)
  }, 0)
  const codes = selectedPickingUniqueCodes.value.length
  const loose = selectedLoosePickingTotal.value
  return labels + codes + loose
})

/** 当前选中申领明细的待拣配数量，取自申领行本身，不复用 form.quantity */
const selectedPendingQty = computed(() => {
  const row = pickingRequisitionRows.value.find(
    (item) => String(item.itemId) === selectedPickingItemId.value
  )
  if (!row) return 0
  if (row.itemType === 'quota_package') {
    return Number(row.remainingPackageCount ?? row.remainingQty ?? 0)
  }
  return Number(row.remainingQty ?? 0)
})

async function confirmSelectedPicking() {
  if (!selectedPickingRequisitionNo.value || !selectedPickingItemId.value) {
    notifyError('请先选择科室申领明细', 'warning')
    return
  }
  if (!form.warehouseName) {
    notifyError('请先选择中心库', 'warning')
    return
  }
  const itemType = selectedPickingItemType.value
  const basePayload = {
    requisitionNo: selectedPickingRequisitionNo.value,
    itemId: selectedPickingItemId.value,
    warehouseName: form.warehouseName
  }

  // 唯一码类型：按唯一码/UDI 拣配（配对申请单的唯一码）
  if (itemType === 'unique_code') {
    if (!selectedPickingUniqueCodes.value.length) {
      notifyError('请先勾选唯一码/UDI', 'warning')
      return
    }
    const traceCodeIds = selectedPickingUniqueCodes.value.map(code =>
      Number(pickingUniqueCodeRows.value.find(row => String(row.uniqueCode) === code)?.traceCodeId)
    )
    if (traceCodeIds.some(id => !Number.isSafeInteger(id) || id <= 0)) {
      notifyError('所选唯一码已失效，请刷新货源后重试', 'warning')
      return
    }
    const result = await confirmHighValuePicking({
      itemId: Number(selectedPickingItemId.value),
      traceCodeIds
    })
  const completedItemId = selectedPickingItemId.value
  selectedPickingRequisition.value = null
  notifySuccess(`拣配出库完成：${result.deliveryNo}，唯一码 ${selectedPickingUniqueCodes.value.length} 个`)
  selectedPickingUniqueCodes.value = []
  completedPickingItemIds.value = new Set([...completedPickingItemIds.value, completedItemId])
  pickingDialogOpen.value = false
  await loadData()
  return
  }

  // 履约模式必须与已审批申领快照一致。
  const looseQty = pickingLooseRows.value.reduce((sum, row) => sum + Number(row.pickQty || 0), 0)
  if (!selectedPickingLabels.value.length && looseQty <= 0) {
    notifyError(itemType === 'quota_package' ? '请勾选匹配申领快照的定数包标签' : '请填写散货拣配数量', 'warning')
    return
  }
  const done: string[] = []
  if (selectedPickingLabels.value.length) {
    const labelResult = await confirmPicking({
      ...basePayload,
      labelNos: selectedPickingLabels.value
    })
    done.push(`定数包 ${labelResult.labelCount} 个（${labelResult.deliveryNo}）`)
  }
  if (looseQty > 0) {
    const looseResult = await confirmLoosePicking({ ...basePayload, quantity: looseQty })
    done.push(`散货 ${looseQty}（${looseResult.deliveryNo}）`)
  }
  const completedItemId = selectedPickingItemId.value
  selectedPickingRequisition.value = null
  notifySuccess(`拣配出库完成：${done.join('、')}`)
  selectedPickingLabels.value = []
  pickingLooseRows.value = pickingLooseRows.value.map((row) => ({ ...row, pickQty: 0 }))
  completedPickingItemIds.value = new Set([...completedPickingItemIds.value, completedItemId])
  pickingDialogOpen.value = false
  await loadData()
}

async function openPackageDetail(labelNo: unknown) {
  const no = String(labelNo || '').trim()
  if (!no) return
  packageDetailOpen.value = true
  packageDetailLoading.value = true
  packageDetail.value = null
  try {
    packageDetail.value = await fetchPickingPackageLabelDetail(no)
  } catch (error) {
    notifyError(apiErrorText(error, '定数包明细加载失败'))
  } finally {
    packageDetailLoading.value = false
  }
}

function closePackageDetail() {
  packageDetailOpen.value = false
  packageDetail.value = null
}

async function changePage(page: number) {
  const totalPages = Math.max(Math.ceil(totalItems.value / Math.max(pageSize.value, 1)), 1)
  const nextPage = Math.min(Math.max(page, 1), totalPages)
  if (nextPage === currentPage.value) return
  currentPage.value = nextPage
  await loadData()
}

async function changePageSize(size: number) {
  if (size === pageSize.value) return
  pageSize.value = size
  currentPage.value = 1
  await loadData()
}

function changePickingPage(page: number) {
  const totalPages = Math.max(Math.ceil(pickingTotal.value / Math.max(pickingSize.value, 1)), 1)
  pickingPage.value = Math.min(Math.max(page, 1), totalPages)
}

function changePickingSize(size: number) {
  pickingSize.value = size
  pickingPage.value = 1
}

/** 科室消耗：按定数包码 / UDI / 唯一码定位商品后再登记消耗 */
async function resolveConsumption() {
  const code = consumptionQueryCode.value.trim()
  if (!code) {
    notifyError('请输入定数包码、UDI 或唯一码', 'warning')
    return
  }
  consumptionResolving.value = true
  consumptionResolved.value = null
  try {
    const result = await resolveConsumptionProduct(code)
    if (code !== consumptionQueryCode.value.trim()) return
    consumptionResolved.value = result
    form.productCode = String(result.productCode || '')
    if (result.sourceType === 'package') {
      form.quantity = Number(result.packageQuantity || 0)
    } else if (Number(result.highValue) === 1) {
      form.quantity = 1
    }
    if (result.warehouseName) {
      const warehouse = warehouseChoices.value.find(item => result.warehouseId
        ? item.warehouseId === Number(result.warehouseId) : item.warehouseName === result.warehouseName)
      if (warehouse) {
        form.warehouseName = warehouse.warehouseName
        if (warehouse.warehouseId) form.warehouseId = warehouse.warehouseId
      }
    }
    notifySuccess(`已定位商品：${result.productCode} / ${result.productName}（${result.sourceType === 'package' ? '定数包码' : 'UDI/唯一码'}）`)
    // 定位成功后把焦点移至数量（散货可改量）；定数包/高值数量只读则聚焦登记按钮区，避免焦点丢失
    if (result.sourceType !== 'package' && Number(result.highValue) !== 1) {
      nextTick(() => consumptionQtyInputRef.value?.focus())
    }
  } catch (error) {
    notifyError(apiErrorText(error, '查询码解析失败'))
  } finally {
    consumptionResolving.value = false
  }
}

/** 召回隔离：选择商品后加载该商品在该库房的可用批次 */
async function loadRecallBatches() {
  const request = ++recallRequest
  recallBatchesLoading.value = false
  recallBatches.value = []
  recallBatchId.value = null
  if (!form.productCode || !form.warehouseName) return
  recallBatchesLoading.value = true
  try {
    const result = await fetchRecallBatches(form.productCode, form.warehouseName)
    if (request !== recallRequest) return
    recallBatches.value = result.rows || []
    recallBatchId.value = recallBatches.value[0] ? Number(recallBatches.value[0].batchId) : null
  } catch (error) {
    if (request !== recallRequest) return
    recallBatches.value = []
    notifyError(apiErrorText(error, '召回批次加载失败'))
  } finally {
    if (request === recallRequest) recallBatchesLoading.value = false
  }
}

async function loadRecallInventory() {
  const request = ++recallRequest
  recallBatchesLoading.value = false
  recallInventoryRows.value = []
  frozenBatches.value = []
  if (!isRecallPage.value || !form.productCode) return
  if (recallScope.value !== 'all' && !form.warehouseName) return
  recallBatchesLoading.value = true
  try {
    const result = await fetchRecallInventory({
      productCode: form.productCode,
      scope: recallScope.value,
      businessType: recallBusinessType.value,
      warehouseName: recallScope.value === 'all' ? '' : form.warehouseName
    })
    if (request !== recallRequest) return
    recallInventoryRows.value = result.rows || []
    frozenBatches.value = result.frozen || []
  } catch (error) {
    if (request !== recallRequest) return
    notifyError(apiErrorText(error, '召回范围库存加载失败'))
  } finally {
    if (request === recallRequest) recallBatchesLoading.value = false
  }
}

async function applyRecallScope() {
  const scopeRequest = ++recallScopeRequest
  recallRequest++
  recallInventoryRows.value = []
  frozenBatches.value = []
  recallBatchesLoading.value = false
  recallBatchNo.value = ''
  if (recallScope.value === 'all') {
    form.warehouseName = ''
    await loadRecallInventory()
    return
  }
  if (recallScope.value === 'primary') {
    form.warehouseName = primaryWarehouses.value[0]?.warehouseName || ''
    await loadRecallInventory()
    return
  }
  form.warehouseName = ''
  await loadLinkedWarehouses(() => scopeRequest === recallScopeRequest)
  if (scopeRequest !== recallScopeRequest) return
  const typePattern = recallScope.value === 'secondary' ? /二级/ : recallScope.value === 'tertiary' ? /三级/ : /一级|中心/
  const matched = linkedWarehouses.value.find(item => typePattern.test(String(item.type || '')))
  form.warehouseName = matched?.name || ''
  await loadRecallInventory()
}

async function openRecallDialog() {
  recallDialogError.value = ''
  recallScope.value = 'secondary'
  qualityType.value = qualityLevel.value = freezeQty.value = freezeCode.value = ''
  freezeKind.value = 'quality'
  recallBusinessType.value = 'recall'
  form.reason = ''
  recallDialogOpen.value = true
  await applyRecallScope()
}

async function submitRecallDialog() {
  if (recallSubmitting.value) return
  // 原生 required 约束迁移：el-select 没有 HTML 约束校验，这里保留原有必填语义
  if (['secondary', 'tertiary'].includes(recallScope.value) && !form.deptName) {
    recallDialogError.value = '请选择科室'
    return
  }
  if (recallScope.value !== 'all' && !form.warehouseName) {
    recallDialogError.value = '请选择库房'
    return
  }
  if (!form.productCode) {
    recallDialogError.value = '请选择商品'
    return
  }
  if (!recallBatchNo.value.trim()) {
    recallDialogError.value = '请填写批号'
    return
  }
  if (!form.reason.trim()) {
    recallDialogError.value = '请填写原因'
    return
  }
  recallSubmitting.value = true
  try {
    // runAction 内部已统一兜底错误提示；失败时保留弹窗与已填内容
    if (await runAction('recall')) {
      recallTab.value = 'history'
      recallDialogOpen.value = false
    } else {
      recallDialogError.value = '召回隔离登记失败，请重试'
    }
  } finally {
    recallSubmitting.value = false
  }
}

/** 从接口异常中提取后端返回的业务文案（兼容 axios 与裸 Error） */
function apiErrorText(error: unknown, fallback: string) {
  const data = (error as { response?: { data?: { message?: string } } }).response?.data
  return formatApiErrorText(data?.message || (error instanceof Error ? error.message : ''), fallback)
}

/* =====================================================================
   统一反馈出口
   ---------------------------------------------------------------------
   失败 / 警告用通用消息接口（Element Plus ElMessage）弹出，
   不占用页面版面、不挤压表格可视区域；
   成功也统一弹出，保证操作后列表已刷新，用户不需要再找页面内横幅。
   与 QuotaPackageView 的反馈策略保持一致。
   ===================================================================== */
function notifyError(text: string, tone: 'error' | 'warning' = 'error') {
  actionError.value = ''
  if (tone === 'warning') {
    notifyWarning(text, { duration: 4000, showClose: true })
    return
  }
  notifyErrorShared(text, { duration: 4000, showClose: true })
}

function notifySuccess(text: string) {
  actionError.value = ''
  ElMessage({ message: text, type: 'success', duration: 3000, showClose: true })
}

/**
 * 所有业务动作的统一入口，返回是否成功。
 * 任何后端校验失败（如库存不足）都用 ElMessage 提示，
 * 不能变成 unhandled rejection 让用户点了按钮"没反应"。
 */
async function runAction(action: string, row?: Record<string, unknown>): Promise<boolean> {
  if (action === 'delivery' && !canPick.value) return false
  if (action === 'consumption' && !canRegisterConsumption.value) return false
  const fallback = ACTION_FAILURE_TEXT[action] || '操作失败，请重试'
  actionError.value = ''
  if (type.value !== 'delivery') {
    try {
      await performAction(action, row)
      return true
    } catch (error) {
      notifyError(apiErrorText(error, fallback))
      return false
    }
  }
  if (deliverySubmitting.value) return false
  deliverySubmitting.value = true
  try {
    await performAction(action, row)
    return true
  } catch (error) {
    notifyError(apiErrorText(error, fallback))
    return false
  } finally {
    deliverySubmitting.value = false
  }
}

const looseReturn = ref<Record<string, unknown> | null>(null)
const looseReturnQty = ref<number | undefined>()
const looseReturnError = ref('')
let looseReturnRetry: { fingerprint: string; key: string } | undefined

function canReturnLoose(row: Record<string, unknown>) {
  return type.value === 'consumption' && auth.hasPermission('reverse-consumption:write') &&
    row.status === 'confirmed' && !!row.bizNo && !!row.originLabelNo &&
    Number.isSafeInteger(Number(row.consumptionItemId)) && Number(row.consumptionItemId) > 0 &&
    Number(row.tertiaryReturnable) >= 1
}

function openLooseReturn(row: Record<string, unknown>) {
  if (!canReturnLoose(row) || reversingConsumption.value || loading.value) return
  looseReturnQty.value = undefined
  looseReturnError.value = ''
  looseReturn.value = row
}

watch([type, rows], () => { looseReturn.value = null })

async function confirmLooseReturn() {
  const row = looseReturn.value
  if (!row || reversingConsumption.value || loading.value || !canReturnLoose(row) || !rows.value.includes(row)) return
  const quantity = Number(looseReturnQty.value)
  if (!Number.isSafeInteger(quantity) || quantity < 1 || quantity > Number(row.tertiaryReturnable)) {
    looseReturnError.value = '请输入不超过可退数量的正整数'
    return
  }
  reversingConsumption.value = true
  looseReturnError.value = ''
  try {
    const itemId = Number(row.consumptionItemId)
    const sourceNo = String(row.bizNo)
    const fingerprint = JSON.stringify([sourceNo, itemId, quantity, row.returnedLooseQty])
    if (looseReturnRetry?.fingerprint !== fingerprint) {
      const key = Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
      looseReturnRetry = { fingerprint, key }
    }
    await returnTertiaryLoose(sourceNo, { itemId, quantity, requestKey: looseReturnRetry.key })
    looseReturnRetry = undefined
    looseReturn.value = null
    notifySuccess(`消耗单 ${sourceNo} 已退回二级库，数量 ${quantity}，原结算保留`)
    await loadData()
  } catch (error) {
    looseReturnError.value = apiErrorText(error, '退库失败，请核对原消耗单和可退数量')
  } finally {
    reversingConsumption.value = false
  }
}

async function confirmConsumptionReversal(row: Record<string, unknown>) {
  const sourceNo = String(row.bizNo || '').trim()
  if (!sourceNo || row.tertiaryReturnable != null || row.status !== 'confirmed' || row.reverseBlockedReason || reversingConsumption.value
    || !auth.hasPermission('reverse-consumption:write')) return
  reversingConsumption.value = true
  try {
    const confirmed = await ask({
      title: '确认反消耗',
      description: `确认冲销消耗单「${sourceNo}」？冲销后将恢复原批次库存，并撤销该单待确认的结算明细。`,
      confirmText: '确认冲销',
      cancelText: '取消',
      tone: 'warning'
    })
    if (!confirmed) {
      return
    }
    await runAction('reverse', row)
  } finally {
    reversingConsumption.value = false
  }
}

async function performAction(action: string, row?: Record<string, unknown>) {
  let result: Record<string, unknown> = {}
  if (action === 'shortage') {
    result = await generateShortage(shortagePayload())
    notifySuccess(`补货任务已生成：${result.taskNo}，周期 ${result.periodDays} 天，建议 ${result.formulaReplenishQty}，实际 ${result.replenishQty}`)
  }
  if (action === 'requisition') {
    result = await createRequisition(form)
    form.requisitionNo = String(result.requisitionNo || '')
    notifySuccess(`科室申领已提交待审批：${result.requisitionNo}`)
  }
  if (action === 'approveRequisition' || action === 'rejectRequisition') {
    result = await processRequisition(String(row?.bizNo || ''), action === 'approveRequisition' ? 'approve' : 'reject')
    notifySuccess(action === 'approveRequisition' ? `申领已审批：${result.requisitionNo}` : `申领已驳回：${result.requisitionNo}`)
  }
  if (action === 'delivery') {
    await confirmSelectedPicking()
    return
  }
  if (action === 'consumption') {
    if (!consumptionResolved.value) {
      throw new Error('请先通过扫码或唯一码定位商品，再登记消耗')
    }
    if (!String(form.productCode || '').trim()) {
      throw new Error('请先通过扫码或唯一码定位商品，再登记消耗')
    }
    if (!Number.isInteger(Number(form.quantity)) || Number(form.quantity) <= 0) throw new Error('消耗数量必须为正整数，不支持小数')
    if (consumptionQueryCode.value.trim() && !consumptionResolved.value) throw new Error('请先查询扫码结果，再登记消耗')
    if (consumptionResolved.value?.sourceType === 'package') {
      const payload = { code: consumptionQueryCode.value.trim(), tertiaryWarehouseId: tertiaryTarget.value }
      result = await consumeQuotaPackageByCode({ ...payload, operationId: consumptionOperationId(payload) })
      pendingConsumption = undefined
    } else {
      const payload = {
        deptName: form.deptName, deptCode: form.deptCode, warehouseName: form.warehouseName,
        tertiaryWarehouseId: tertiaryTarget.value, warehouseId: form.warehouseId || undefined, productCode: form.productCode, quantity: form.quantity,
        uniqueCode: Number(consumptionResolved.value?.highValue) === 1 ? consumptionResolved.value?.uniqueCode : undefined
      }
      result = await createConsumption({ ...payload, operationId: consumptionOperationId(payload) })
      pendingConsumption = undefined
    }
    const settlementNos = Array.isArray(result.settlementNos) ? result.settlementNos : []
    notifySuccess(`科室消耗已登记：${result.consumptionNo}${settlementNos.length ? `，结算单：${settlementNos.join('、')}` : ''}`)
    consumptionQueryCode.value = ''
    consumptionResolved.value = null
    form.quantity = 1
    form.uniqueCodes = ''
    focusConsumptionScan()
  }
  if (action === 'reverse') {
    const sourceNo = String(row?.bizNo || '').trim()
    if (!sourceNo) throw new Error('请选择要反消耗的原消耗单')
    result = await reverseConsumption(sourceNo)
    notifySuccess(`反消耗红冲已生成：${result.flushNo}`)
  }
  if (action === 'pda') {
    throw new Error('PDA 离线补传暂未开放，请联网后直接办理业务')
  }
  if (action === 'cold') {
    result = await createColdChainException(form)
    notifySuccess(`冷链异常已登记：${result.eventNo}`)
  }
  if (action === 'recall') {
    result = await createRecall({
      freezeKind: freezeKind.value,
      qualityType: qualityType.value, qualityLevel: qualityLevel.value,
      freezeQty: freezeQty.value, uniqueCode: freezeCode.value,
      businessType: recallBusinessType.value,
      scope: recallScope.value,
      deptName: recallScope.value === 'all' ? undefined : form.deptName,
      warehouseName: recallScope.value === 'all' ? undefined : form.warehouseName,
      productCode: form.productCode,
      batchNo: recallBatchNo.value,
      reason: form.reason
    })
    notifySuccess(recallBusinessType.value === 'isolate'
      ? `隔离完成：${result.recallNo}，${result.affectedQty} 件已在原库房隔离`
      : `召回退库已出库：${result.recallNo}，${result.affectedQty} 件待 ${result.primaryWarehouseName} 签收入库`)
  }
  if (action === 'bindPatient') {
    const uniqueCode = form.uniqueCodes.split(/[,，\s]+/).find(Boolean) || ''
    result = await bindHighValuePatient({ ...form, uniqueCode })
    notifySuccess(`唯一码 ${result.uniqueCode} 已绑定患者 ${result.patientNo}`)
  }
  if (action === 'billingCallback') {
    const uniqueCode = form.uniqueCodes.split(/[,，\s]+/).find(Boolean) || ''
    result = await receiveHighValueBillingCallback({
      ...form,
      uniqueCode,
      quantity: 1,
      externalChargeNo: form.externalChargeNo
    })
    notifySuccess(`已登记高值计费回执：${result.chargeNo}`)
  }
  await loadData()
}

async function openSmartAnalysis() {
  if (!canAnalyzeShortage.value || analysisLoading.value || generatingTask.value) return
  analysisError.value = ''
  analysisRows.value = []
  analysisMeta.value = null
  analysisLoading.value = true
  analysisDialogOpen.value = true
  try {
    await loadLinkedWarehouses(undefined, true)
    const linkedWarehouseName = linkedWarehouses.value.some(item => item.name === form.warehouseName)
      ? form.warehouseName
      : linkedWarehouses.value[0]?.name || ''
    form.warehouseName = linkedWarehouseName
    const result = await smartReplenishmentAnalysis({
      deptName: form.deptName,
      warehouseName: linkedWarehouseName || undefined,
      selectedPeriodDays: effectiveReplenishmentDays.value
    })
    analysisMeta.value = result
    analysisRows.value = Array.isArray(result.rows) ? result.rows as Record<string, unknown>[] : []
    form.warehouseName = String(result.warehouseName || form.warehouseName || '')
  } catch (error) {
    analysisError.value = apiErrorText(error, '智能补货分析失败')
  } finally {
    analysisLoading.value = false
  }
}

function updateAnalysisQty(row: Record<string, unknown>, value: number | undefined) {
  const qty = Number(value ?? 0)
  row.recommendedQty = Number.isFinite(qty) && qty >= 0 ? qty : 0
}

async function createTaskFromAnalysis(row: Record<string, unknown>) {
  if (!canGenerateShortage.value || analysisLoading.value || generatingTask.value) return
  form.deptName = String(row.deptName || form.deptName || '')
  form.warehouseName = String(row.warehouseName || form.warehouseName || '')
  form.productCode = String(row.productCode || '')
  form.currentQty = Number(row.currentQty || 0)
  form.replenishQty = Number(row.recommendedQty || 0)
  form.replenishmentDays = Number(analysisMeta.value?.selectedPeriodDays || 7)
  // runAction 内部已统一兜底错误提示；失败时保留分析弹窗
  generatingTask.value = true
  try {
    if (await runAction('shortage')) analysisDialogOpen.value = false
  } finally {
    generatingTask.value = false
  }
}

onMounted(loadData)
watch([type, isRecallPage], () => {
  recallScopeRequest++
  recallRequest++
  recallBatchesLoading.value = false
  deliveryTab.value = visibleDeliveryTabs.value[0]?.key ?? 'picking'
  pickingDialogOpen.value = false
  recallTab.value = 'inventory'
  currentPage.value = 1
  autoSmartAnalysisHandled.value = false
  loadData()
})
/**
 * 结算明细加载失败 → 通用消息接口抛出（Element Plus 消息弹层），
 * 不再在筛选栏下方渲染一条内联错误条。
 */
watch(settlementLoadError, (message) => {
  if (!message) return
  notifyErrorShared(message)
})
watch(() => form.deptName, () => {
  if (['shortage', 'requisition', 'consumption'].includes(type.value)) {
    loadLinkedWarehouses()
  }
  if (type.value === 'risk') {
    if (isRecallPage.value) void applyRecallScope()
    else loadRecallBatches()
  }
})
watch(() => form.deptCode, () => {
  if (type.value !== 'consumption') return
  form.deptName = options.value.departments.find(item => item.deptCode === form.deptCode)?.deptName || ''
  loadLinkedWarehouses()
})
watch(() => form.warehouseId, () => {
  if (type.value === 'consumption') form.warehouseName = linkedWarehouses.value.find(item => item.warehouseId === form.warehouseId)?.name || ''
})
watch([selectedPickingItemId, () => form.warehouseName], () => { pickingDetailPage.value = 1 })
watch(pickingDetailLastPage, lastPage => {
  pickingDetailPage.value = Math.min(pickingDetailPage.value, lastPage)
})
watch(() => form.warehouseName, () => {
  if (type.value === 'delivery') {
    selectedPickingLabels.value = []
    loadPickingLabels()
  }
  if (type.value === 'risk') {
    if (isRecallPage.value) loadRecallInventory()
    else loadRecallBatches()
  }
})
watch(() => form.productCode, () => {
  if (type.value === 'risk') {
    if (isRecallPage.value) loadRecallInventory()
    else loadRecallBatches()
  }
})
watch(recallBusinessType, () => {
  if (!isRecallPage.value) return
  if (recallBusinessType.value === 'recall' && recallScope.value === 'primary') {
    recallScope.value = 'secondary'
    void applyRecallScope()
  } else {
    void loadRecallInventory()
  }
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCREPLENISHMENTANALYSIS_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'product', label: '商品', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'deptWarehouse', label: '科室 / 库房', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 300 },
  { key: 'out5', label: '5 天出库', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'out7', label: '7 天出库', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'out15', label: '15 天出库', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'out30', label: '30 天出库', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'currentStock', label: '当前库存', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'suggestedReplenishment', label: '建议补货', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'actions', label: '操作', width: 140, visible: true, fill: true, minWidth: 120, maxWidth: 220 }
]

const ocReplenishmentAnalysisCols = useListColumns({
  storageKey: 'spd-oc-replenishment-analysis-cols-v1',
  defaults: OCREPLENISHMENTANALYSIS_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocReplenishmentAnalysisTableRef = ocReplenishmentAnalysisCols.tableRef
const fillHeightOcReplenishmentAnalysis = useFillHeightTable({ tableRef: ocReplenishmentAnalysisTableRef })
const isOcReplenishmentAnalysisColVisible = (key: string) => ocReplenishmentAnalysisCols.isColumnVisible(key)
const ocReplenishmentAnalysisColBinding = (key: string) => ocReplenishmentAnalysisCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const ocReplenishmentAnalysisActionFix = useActionColumnFix()
const ocReplenishmentAnalysisActionFixed = computed(() => ocReplenishmentAnalysisActionFix.actionFixedBinding.value)

watch(
  [ocReplenishmentAnalysisTableRef],
  () => {
    ocReplenishmentAnalysisActionFix.observe(ocReplenishmentAnalysisTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocReplenishmentAnalysisColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocReplenishmentAnalysisColSettingsPopRef = ref<HTMLElement | null>(null)
const ocReplenishmentAnalysisColSettingsPop = useColSettingsPopover({
  open: ocReplenishmentAnalysisCols.settingsOpen,
  anchorRef: ocReplenishmentAnalysisColSettingsAnchorRef,
  popRef: ocReplenishmentAnalysisColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCRECALLHISTORY_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'bizNo', label: '单据号', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 230 },
  { key: 'businessType', label: '类型', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'productCode', label: '商品编码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'productName', label: '商品名称', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'sourceDept', label: '来源科室', width: 160, visible: true, weight: 4, minWidth: 110, maxWidth: 260 },
  { key: 'recordWarehouse', label: '记录库房', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 240 },
  { key: 'quantity', label: '数量', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 2, minWidth: 80, maxWidth: 160 },
  { key: 'createTime', label: '登记时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'receivedTime', label: '签收时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210, fill: true }
]

const ocRecallHistoryCols = useListColumns({
  storageKey: 'spd-oc-recall-history-cols-v1',
  defaults: OCRECALLHISTORY_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocRecallHistoryTableRef = ocRecallHistoryCols.tableRef
const fillHeightOcRecallHistory = useFillHeightTable({ tableRef: ocRecallHistoryTableRef })
const isOcRecallHistoryColVisible = (key: string) => ocRecallHistoryCols.isColumnVisible(key)
const ocRecallHistoryColBinding = (key: string) => ocRecallHistoryCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocRecallHistoryColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocRecallHistoryColSettingsPopRef = ref<HTMLElement | null>(null)
const ocRecallHistoryColSettingsPop = useColSettingsPopover({
  open: ocRecallHistoryCols.settingsOpen,
  anchorRef: ocRecallHistoryColSettingsAnchorRef,
  popRef: ocRecallHistoryColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCREDFLUSH_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'bizNo', label: '红冲单号', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 230 },
  { key: 'sourceNo', label: '原消耗单号', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 230 },
  { key: 'deptName', label: '科室', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 230 },
  { key: 'flushType', label: '红冲类型', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 2, minWidth: 80, maxWidth: 160 },
  { key: 'createTime', label: '红冲时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'remark', label: '备注', width: 220, visible: true, weight: 6, minWidth: 140, maxWidth: 380, fill: true },
  { key: 'actions', label: '操作', width: 120, visible: true, minWidth: 100, maxWidth: 180 }
]

const ocRedFlushCols = useListColumns({
  storageKey: 'spd-oc-red-flush-cols-v1',
  defaults: OCREDFLUSH_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocRedFlushTableRef = ocRedFlushCols.tableRef
const fillHeightOcRedFlush = useFillHeightTable({ tableRef: ocRedFlushTableRef })
const isOcRedFlushColVisible = (key: string) => ocRedFlushCols.isColumnVisible(key)
const ocRedFlushColBinding = (key: string) => ocRedFlushCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocRedFlushColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocRedFlushColSettingsPopRef = ref<HTMLElement | null>(null)
const ocRedFlushColSettingsPop = useColSettingsPopover({
  open: ocRedFlushCols.settingsOpen,
  anchorRef: ocRedFlushColSettingsAnchorRef,
  popRef: ocRedFlushColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCSETTLEMENT_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'settlementNo', label: '结算单', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'settlementOwner', label: '结算归属', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'requisitionType', label: '申领类型', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'productInfo', label: '商品信息', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'specUnit', label: '规格 / 单位', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'manufacturer', label: '厂家 / 注册证', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 300 },
  { key: 'settlementCampus', label: '结算归属院区', width: 140, visible: true, weight: 3, minWidth: 115, maxWidth: 240 },
  { key: 'supplierName', label: '结算供应商', width: 170, visible: true, weight: 4, minWidth: 120, maxWidth: 260 },
  { key: 'goodsType', label: '货型', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'basePrice', label: '基本单价', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'baseQty', label: '基本数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'packageCount', label: '包数（去重）', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'looseQty', label: '散货数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'highValueQty', label: '高值数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'medicalInsurance', label: '带量 / 医保', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'traceCode', label: '追溯码', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 300 },
  { key: 'patientDept', label: '患者 / 财务科室', width: 170, visible: true, weight: 4, minWidth: 120, maxWidth: 260 },
  { key: 'settlementInfo', label: '结算信息', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 300 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 2, minWidth: 80, maxWidth: 160, fill: true }
]

const ocSettlementCols = useListColumns({
  storageKey: 'spd-oc-settlement-cols-v1',
  defaults: OCSETTLEMENT_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocSettlementTableRef = ocSettlementCols.tableRef
const fillHeightOcSettlement = useFillHeightTable({ tableRef: ocSettlementTableRef })
const isOcSettlementColVisible = (key: string) => ocSettlementCols.isColumnVisible(key)
const ocSettlementColBinding = (key: string) => ({
  ...ocSettlementCols.columnBinding(key),
  prop: key,
  sortable: 'custom' as const,
  sortOrders: settlementSortOrders
})
let syncingSettlementSort = false
watch([settlementSort, ocSettlementTableRef], ([sort, table]) => {
  if (!table) return
  syncingSettlementSort = true
  try {
    if (sort) table.sort(sort.prop, sort.order)
    else table.clearSort()
  } finally {
    syncingSettlementSort = false
  }
}, { flush: 'post' })
watch([() => settlementSort.value?.prop, () => settlementSort.value?.order], () => {
  if (type.value !== 'settlement') return
  currentPage.value = 1
  void loadSettlement()
})

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocSettlementColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocSettlementColSettingsPopRef = ref<HTMLElement | null>(null)
const ocSettlementColSettingsPop = useColSettingsPopover({
  open: ocSettlementCols.settingsOpen,
  anchorRef: ocSettlementColSettingsAnchorRef,
  popRef: ocSettlementColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCRECALLQUEUE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'recallNo', label: '召回单号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 250 },
  { key: 'sourceWarehouse', label: '来源二级库', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 250 },
  { key: 'destinationWarehouse', label: '接收中心库', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 250 },
  { key: 'quantity', label: '待收数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'createTime', label: '登记时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'actions', label: '操作', width: 140, visible: true, fill: true, minWidth: 120, maxWidth: 220 }
]

const ocRecallQueueCols = useListColumns({
  storageKey: 'spd-oc-recall-queue-cols-v1',
  defaults: OCRECALLQUEUE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocRecallQueueTableRef = ocRecallQueueCols.tableRef
const fillHeightOcRecallQueue = useFillHeightTable({ tableRef: ocRecallQueueTableRef })
const isOcRecallQueueColVisible = (key: string) => ocRecallQueueCols.isColumnVisible(key)
const ocRecallQueueColBinding = (key: string) => ocRecallQueueCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const ocRecallQueueActionFix = useActionColumnFix()
const ocRecallQueueActionFixed = computed(() => ocRecallQueueActionFix.actionFixedBinding.value)

watch(
  [ocRecallQueueTableRef],
  () => {
    ocRecallQueueActionFix.observe(ocRecallQueueTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocRecallQueueColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocRecallQueueColSettingsPopRef = ref<HTMLElement | null>(null)
const ocRecallQueueColSettingsPop = useColSettingsPopover({
  open: ocRecallQueueCols.settingsOpen,
  anchorRef: ocRecallQueueColSettingsAnchorRef,
  popRef: ocRecallQueueColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCRETURNQUEUE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'returnNo', label: '退库单号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 250 },
  { key: 'sourceWarehouse', label: '二级库', width: 150, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'destinationWarehouse', label: '接收中心库', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 250 },
  { key: 'quantity', label: '基本数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'createTime', label: '登记时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'status', label: '状态', width: 110, visible: true, minWidth: 90, maxWidth: 150 },
  { key: 'confirmTime', label: '确认时间', width: 170, visible: true, minWidth: 130, maxWidth: 210 },
  { key: 'actions', label: '操作', width: 140, visible: true, fill: true, minWidth: 120, maxWidth: 220 }
]

const ocReturnQueueCols = useListColumns({
  storageKey: 'spd-oc-return-queue-cols-v1',
  defaults: OCRETURNQUEUE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocReturnQueueTableRef = ocReturnQueueCols.tableRef
const fillHeightOcReturnQueue = useFillHeightTable({ tableRef: ocReturnQueueTableRef })
const isOcReturnQueueColVisible = (key: string) => ocReturnQueueCols.isColumnVisible(key)
const ocReturnQueueColBinding = (key: string) => ocReturnQueueCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const ocReturnQueueActionFix = useActionColumnFix()
const ocReturnQueueActionFixed = computed(() => ocReturnQueueActionFix.actionFixedBinding.value)

watch(
  [ocReturnQueueTableRef],
  () => {
    ocReturnQueueActionFix.observe(ocReturnQueueTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocReturnQueueColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocReturnQueueColSettingsPopRef = ref<HTMLElement | null>(null)
const ocReturnQueueColSettingsPop = useColSettingsPopover({
  open: ocReturnQueueCols.settingsOpen,
  anchorRef: ocReturnQueueColSettingsAnchorRef,
  popRef: ocReturnQueueColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCPICKINGLOOSE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'productName', label: '商品名称', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'systemBatch', label: '系统批次', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'availableQty', label: '可用数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'pickedQty', label: '拣配数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160, fill: true }
]

const ocPickingLooseCols = useListColumns({
  storageKey: 'spd-oc-picking-loose-cols-v1',
  defaults: OCPICKINGLOOSE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocPickingLooseColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocPickingLooseColSettingsPopRef = ref<HTMLElement | null>(null)
const ocPickingLooseColSettingsPop = useColSettingsPopover({
  open: ocPickingLooseCols.settingsOpen,
  anchorRef: ocPickingLooseColSettingsAnchorRef,
  popRef: ocPickingLooseColSettingsPopRef
})
const ocPickingLooseTableRef = ocPickingLooseCols.tableRef
const isOcPickingLooseColVisible = (key: string) => ocPickingLooseCols.isColumnVisible(key)
const ocPickingLooseColBinding = (key: string) => ocPickingLooseCols.columnBinding(key)
/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCPICKINGQUOTAPACKAGE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '', width: 60, visible: true, weight: 1, minWidth: 48, maxWidth: 80 },
  { key: 'labelNo', label: '定数包码', width: 180, visible: true, weight: 5, minWidth: 130, maxWidth: 280 },
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'product', label: '商品', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'packageQuantity', label: '包内数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'createTime', label: '生成时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'updateTime', label: '修改时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210, fill: true }
]

const ocPickingQuotaPackageCols = useListColumns({
  storageKey: 'spd-oc-picking-quota-package-cols-v1',
  defaults: OCPICKINGQUOTAPACKAGE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocPickingQuotaPackageColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocPickingQuotaPackageColSettingsPopRef = ref<HTMLElement | null>(null)
const ocPickingQuotaPackageColSettingsPop = useColSettingsPopover({
  open: ocPickingQuotaPackageCols.settingsOpen,
  anchorRef: ocPickingQuotaPackageColSettingsAnchorRef,
  popRef: ocPickingQuotaPackageColSettingsPopRef
})
const ocPickingQuotaPackageTableRef = ocPickingQuotaPackageCols.tableRef
const isOcPickingQuotaPackageColVisible = (key: string) => ocPickingQuotaPackageCols.isColumnVisible(key)
const ocPickingQuotaPackageColBinding = (key: string) => ocPickingQuotaPackageCols.columnBinding(key)
/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCPICKINGUNIQUECODE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '', width: 60, visible: true, weight: 1, minWidth: 48, maxWidth: 80 },
  { key: 'uniqueCode', label: '唯一码', width: 200, visible: true, weight: 6, minWidth: 140, maxWidth: 320 },
  { key: 'udiCode', label: 'UDI', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 300 },
  { key: 'batchNo', label: '系统批次', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'expireDate', label: '有效期', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200, fill: true }
]

const ocPickingUniqueCodeCols = useListColumns({
  storageKey: 'spd-oc-picking-unique-code-cols-v1',
  defaults: OCPICKINGUNIQUECODE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocPickingUniqueCodeColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocPickingUniqueCodeColSettingsPopRef = ref<HTMLElement | null>(null)
const ocPickingUniqueCodeColSettingsPop = useColSettingsPopover({
  open: ocPickingUniqueCodeCols.settingsOpen,
  anchorRef: ocPickingUniqueCodeColSettingsAnchorRef,
  popRef: ocPickingUniqueCodeColSettingsPopRef
})
const ocPickingUniqueCodeTableRef = ocPickingUniqueCodeCols.tableRef
const isOcPickingUniqueCodeColVisible = (key: string) => ocPickingUniqueCodeCols.isColumnVisible(key)
const ocPickingUniqueCodeColBinding = (key: string) => ocPickingUniqueCodeCols.columnBinding(key)
/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCPICKINGREQUISITION_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'requisitionNo', label: '申领单号', width: 170, visible: true, weight: 4, minWidth:  160, maxWidth: 250 },
  { key: 'requisitionCreateTime', label: '申领单创建时间', width: 170, visible: true, weight: 3, minWidth:  160, maxWidth: 210 },
  { key: 'requisitionType', label: '申领类型', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'partialPickingTime', label: '部分拣配完成时间', width: 170, visible: true, weight: 3, minWidth:  160, maxWidth: 210 },
  { key: 'deptName', label: '科室', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'product', label: '商品', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'applyType', label: '申请类型', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 240 },
  { key: 'requisitionQty', label: '申领数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'pickedQty', label: '已拣配', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'pendingQty', label: '待拣配', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'actions', label: '操作', width: 140, visible: true, fill: true, minWidth: 120, maxWidth: 220 }
]

const ocPickingRequisitionCols = useListColumns({
  storageKey: 'spd-oc-picking-requisition-cols-v1',
  defaults: OCPICKINGREQUISITION_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocPickingRequisitionTableRef = ocPickingRequisitionCols.tableRef
const isOcPickingRequisitionColVisible = (key: string) => ocPickingRequisitionCols.isColumnVisible(key)
const ocPickingRequisitionColBinding = (key: string) => ocPickingRequisitionCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const ocPickingRequisitionActionFix = useActionColumnFix()
const ocPickingRequisitionActionFixed = computed(() => ocPickingRequisitionActionFix.actionFixedBinding.value)

watch(
  [ocPickingRequisitionTableRef],
  () => {
    ocPickingRequisitionActionFix.observe(ocPickingRequisitionTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocPickingRequisitionColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocPickingRequisitionColSettingsPopRef = ref<HTMLElement | null>(null)
const ocPickingRequisitionColSettingsPop = useColSettingsPopover({
  open: ocPickingRequisitionCols.settingsOpen,
  anchorRef: ocPickingRequisitionColSettingsAnchorRef,
  popRef: ocPickingRequisitionColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const OCRECALLINVENTORY_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'warehouseType', label: '库房级别', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'productName', label: '商品', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'spec', label: '规格', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'manufacturer', label: '厂家', width: 170, visible: true, weight: 5, minWidth: 120, maxWidth: 280 },
  { key: 'unit', label: '单位', width: 90, visible: true, weight: 1, minWidth: 70, maxWidth: 120 },
  { key: 'unitPrice', label: '单价', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'systemBatch', label: '系统批号', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'productionBatch', label: '生产批号', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 230 },
  { key: 'looseQty', label: '散货', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'packageQty', label: '定数包折散', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'totalQty', label: '合计', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160, fill: true }
]

const ocRecallInventoryCols = useListColumns({
  storageKey: 'spd-oc-recall-inventory-cols-v1',
  defaults: OCRECALLINVENTORY_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocRecallInventoryTableRef = ocRecallInventoryCols.tableRef
const fillHeightOcRecallInventory = useFillHeightTable({ tableRef: ocRecallInventoryTableRef })
const isOcRecallInventoryColVisible = (key: string) => ocRecallInventoryCols.isColumnVisible(key)
const ocRecallInventoryColBinding = (key: string) => ocRecallInventoryCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocRecallInventoryColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocRecallInventoryColSettingsPopRef = ref<HTMLElement | null>(null)
const ocRecallInventoryColSettingsPop = useColSettingsPopover({
  open: ocRecallInventoryCols.settingsOpen,
  anchorRef: ocRecallInventoryColSettingsAnchorRef,
  popRef: ocRecallInventoryColSettingsPopRef
})

/* ===== 统一列表：业务单据（消耗 / 申领 / 缺货通用表头） ===== */
const OCCLOSUREDOC_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'bizNo', label: '单据号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 250 },
  { key: 'requisitionType', label: '申领类型', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'deptWarehouse', label: '科室 / 库房', width: 180, visible: true, weight: 5, minWidth: 130, maxWidth: 280 },
  { key: 'productCode', label: '商品编码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'productName', label: '商品名称', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'quantity', label: '数量 / 金额', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 2, minWidth: 80, maxWidth: 160 },
  { key: 'createTime', label: '时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'actions', label: '操作', width: 140, visible: true, fill: true, minWidth: 120, maxWidth: 220 }
]

const ocClosureDocCols = useListColumns({
  storageKey: 'spd-oc-closure-doc-cols-v2',
  defaults: OCCLOSUREDOC_COL_DEFAULTS.map((column) => column.key === 'actions' ? { ...column, fixed: (type.value === 'consumption' ? 'right' : false) as 'right' | false } : column),
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocClosureDocTableRef = ocClosureDocCols.tableRef
const fillHeightOcClosureDoc = useFillHeightTable({ tableRef: ocClosureDocTableRef, paginationReserve: 76 })
const isOcClosureDocColVisible = (key: string) => ocClosureDocCols.isColumnVisible(key)
const ocClosureDocColBinding = (key: string) => ocClosureDocCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const ocClosureDocActionFix = useActionColumnFix()
const ocClosureDocActionFixed = computed(() => ocClosureDocActionFix.actionFixedBinding.value)

watch(
  [ocClosureDocTableRef],
  () => {
    ocClosureDocActionFix.observe(ocClosureDocTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocClosureDocColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocClosureDocColSettingsPopRef = ref<HTMLElement | null>(null)
const ocClosureDocColSettingsPop = useColSettingsPopover({
  open: ocClosureDocCols.settingsOpen,
  anchorRef: ocClosureDocColSettingsAnchorRef,
  popRef: ocClosureDocColSettingsPopRef
})

</script>

<template><section class="purchase-page closure-page spd-unified-list" :class="{ 'consumption-saas-page': type === 'consumption', 'delivery-acceptance-page': type === 'delivery', 'shortage-task-page': type === 'shortage', 'pda-offline-page': type === 'pda', 'recall-isolation-page': isRecallPage, 'finance-settlement-page': type === 'settlement' || type === 'red-flush', 'high-value-operation-page': type === 'high-value' }">
    <MdPageHeader
      v-if="type === 'shortage'"
      crumb="供应链业务"
      :title="pageCode === 'replenishment-task' ? '补货任务' : title"
      :loading="loading"
      @refresh="loadData"
    />

    <MdPageHeader
      v-else-if="type === 'delivery'"
      crumb="供应链业务"
      :title="title"
      :loading="deliveryTab === 'returns' ? returnQueue.loading : deliveryTab === 'recalls' ? recallQueue.loading : loading"
      @refresh="refreshDeliveryTab"
    />

    <MdPageHeader
      v-else-if="type === 'consumption'"
      crumb="供应链业务"
      :title="title"
      :loading="loading"
      @refresh="loadData"
    />

    <template v-else-if="type === 'pda' || isRecallPage">
      <MdPageHeader
        crumb="供应链业务"
        :title="title"
        :loading="isRecallPage && recallTab === 'inventory' ? recallBatchesLoading : loading"
        @refresh="isRecallPage && recallTab === 'inventory' ? loadRecallInventory() : loadData()"
      >
        <template v-if="type === 'pda'" #actions>
          <span class="md-chip primary">共 {{ totalItems }} 条</span>
          <span class="md-chip warning">离线补传暂未开放，请联网后直接办理业务</span>
        </template>
      </MdPageHeader>
    </template>

    <MdPageHeader
      v-else-if="type === 'high-value'"
      crumb="供应链业务"
      :title="title"
      :loading="loading"
      @refresh="loadData"
    />

    <MdPageHeader
      v-else-if="type === 'settlement'"
      crumb="结算与财务"
      :title="title"
      :loading="loading"
      @refresh="loadData"
    />

    <MdPageHeader
      v-else-if="type === 'red-flush'"
      crumb="结算与财务"
      :title="title"
      :loading="loading"
      @refresh="loadData"
    />

    <!-- 顶部统计卡与重复操作按钮已移除，操作入口统一收敛到页头动作位；
         结算对账 / 红冲管理属于结算与财务类页面，无关业务统计卡也不展示；
         高值耗材计费操作同样不展示通用运营 KPI。 -->

    <BaseModal :open="redFlushDetailOpen" title="红冲明细" subtitle="库存回补与撤销结算记录" width="880px" @close="redFlushDetailOpen = false">
      <template #body>
      <StatusMessage :message="redFlushDetailError" tone="error" role="alert" />
      <EmptyState v-if="redFlushDetailLoading" message="正在加载红冲明细…" />
      <template v-else-if="redFlushDetail">
        <div class="spd-modal-summary red-flush-detail-summary">
          <div><span>红冲单号</span><strong>{{ redFlushDetail.record.flushNo || '—' }}</strong></div>
          <div><span>原消耗单号</span><strong>{{ redFlushDetail.record.sourceNo || '—' }}</strong></div>
          <div><span>科室</span><strong>{{ redFlushDetail.record.deptName || '—' }}</strong></div>
          <div><span>库房</span><strong>{{ redFlushDetail.record.warehouseName || '—' }}</strong></div>
        </div>
        <h4 class="spd-modal-section-title">库存回补明细</h4>
        <div v-if="redFlushDetail.items.length" class="table-scroll">
          <table class="spd-modal-table">
            <thead><tr><th>商品编码</th><th>商品名称</th><th>系统批号</th><th class="is-num">回补数量</th><th>单位</th></tr></thead>
            <tbody>
              <tr v-for="item in redFlushDetail.items" :key="item.eventId">
                <td>{{ item.productCode || '—' }}</td><td>{{ item.productName || '—' }}</td>
                <td>{{ item.batchNo || '—' }}</td><td class="is-num">{{ item.quantity }}</td><td>{{ item.unit || '—' }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <EmptyState v-else message="暂无关联库存回补记录" />
        <h4 class="spd-modal-section-title">撤销的待确认结算明细</h4>
        <div v-if="redFlushDetail.settlementLines?.length" class="table-scroll">
          <table class="spd-modal-table">
            <thead><tr><th>原结算单号</th><th>原行号</th><th>供应商</th><th>包标签</th><th>来源批次</th>
              <th>数量</th><th>原结算单价</th><th>尾差</th><th>撤销金额（元）</th></tr></thead>
            <tbody>
              <tr v-for="line in redFlushDetail.settlementLines" :key="line.itemId">
                <td>{{ line.settlementNo }}</td><td>{{ line.itemId }}</td>
                <td>{{ line.supplierName || line.supplierId }}</td><td>{{ line.labelNo || '—' }}</td>
                <td>{{ line.batchNo || line.batchId }}</td><td>{{ line.quantity }}</td>
                <td>{{ Number(line.unitPrice).toFixed(6) }}</td><td>{{ Number(line.rounding).toFixed(4) }}</td>
                <td>{{ Number(line.amount).toFixed(4) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else-if="redFlushDetail.settlements.length">历史红冲仅保存了结算单汇总。</p>
        <h4 v-if="redFlushDetail.settlements.length">按结算单汇总</h4>
        <div v-if="redFlushDetail.settlements.length" class="table-scroll">
          <table class="spd-modal-table">
            <thead><tr><th>原结算单号</th><th class="is-num">撤销金额（元）</th></tr></thead>
            <tbody>
              <tr v-for="bill in redFlushDetail.settlements" :key="bill.settlementNo">
                <td>{{ bill.settlementNo }}</td><td class="is-num">{{ Number(bill.removedAmount).toFixed(4).replace(/(\.\d{2})00$/, '$1') }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <EmptyState v-else :message="redFlushDetail.record.settlementDetailsCaptured ? '本次红冲未撤销结算明细' : '历史红冲未保存结算影响明细'" />
      </template>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="redFlushDetailOpen = false"></SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="recallDialogOpen" title="登记召回 / 隔离" width="860px" :close-on-overlay="!recallSubmitting" @close="recallDialogOpen = false">
      <template #body>
      <form @submit.prevent="submitRecallDialog">
        <div class="supplier-form-grid recall-register-form">
          <label v-if="recallBusinessType === 'isolate'"><span>冻结类别</span><el-select v-model="freezeKind"><el-option label="质量安全冻结" value="quality"/><el-option label="管理冻结" value="management"/></el-select></label>
          <label><span>业务类型</span><el-select v-model="recallBusinessType" popper-class="spd-select-popper" placeholder="请选择业务类型"><el-option label="召回退库（待中心库签收）" value="recall" /><el-option label="隔离（原库房隔离）" value="isolate" /></el-select></label>
          <label><span>库存范围</span><el-select v-model="recallScope" popper-class="spd-select-popper" placeholder="请选择库存范围" @change="applyRecallScope"><el-option :label="recallBusinessType === 'recall' ? '全部非中心库' : '全部库房'" value="all" /><el-option v-if="recallBusinessType === 'isolate'" label="一级库" value="primary" /><el-option label="二级库" value="secondary" /><el-option label="三级库" value="tertiary" /></el-select></label>
          <label><span>科室<b v-if="['secondary', 'tertiary'].includes(recallScope)" class="req-mark">*</b></span><el-select v-model="form.deptName" popper-class="spd-select-popper" placeholder="请选择科室" :disabled="!['secondary', 'tertiary'].includes(recallScope)"><el-option label="请选择科室" value="" /><el-option v-for="item in options.departments" :key="item.deptCode" :label="item.deptName" :value="item.deptName" /></el-select></label>
          <label><span>库房<b v-if="recallScope !== 'all'" class="req-mark">*</b></span><el-select v-model="form.warehouseName" aria-label="库房" popper-class="spd-select-popper" placeholder="请选择库房" :disabled="recallScope === 'all'"><el-option label="请选择库房" value="" /><el-option v-for="item in warehouseChoices" :key="item.warehouseName" :label="item.warehouseName" :value="item.warehouseName" /></el-select></label>
          <label class="wide"><span>商品<b class="req-mark">*</b></span><el-select v-model="form.productCode" popper-class="spd-select-popper" placeholder="请选择商品"><el-option label="请选择商品" value="" /><el-option v-for="item in options.products" :key="item.productCode" :label="`${item.productName}（${item.productCode}）`" :value="item.productCode" /></el-select></label>
          <label><span>批号<b class="req-mark">*</b></span><input v-model.trim="recallBatchNo" required placeholder="系统批号或生产批号" /></label>
          <template v-if="recallBusinessType === 'isolate' && freezeKind === 'quality'">
            <label><span>异常类型</span><input v-model.trim="qualityType" placeholder="按质量冻结规则填写" /></label>
            <label><span>异常等级</span><input v-model.trim="qualityLevel" placeholder="按质量冻结规则填写" /></label>
            <label><span>冻结数量</span><input v-model.trim="freezeQty" placeholder="仅散货数量规则填写" /></label>
            <label><span>冻结唯一码</span><input v-model.trim="freezeCode" placeholder="仅高值单件规则填写" /></label>
          </template>
          <label v-if="recallBusinessType === 'isolate' && frozenBatches.length">
            <span>已冻结批次</span>
            <el-select placeholder="选择叠加冻结，不重复扣减" filterable :model-value="undefined"
                       @change="(value: string) => recallBatchNo = value">
              <el-option v-for="b in frozenBatches" :key="String(b.eventId)" :value="String(b.systemBatchNo)"
                         :label="[b.warehouseName,b.systemBatchNo,b.productionBatchNo,'已冻结 ' + b.totalQty].filter(Boolean).join(' / ')" />
            </el-select>
          </label>
          <label><span>原因<b class="req-mark">*</b></span><input v-model.trim="form.reason" required placeholder="填写召回或隔离原因" /></label>
        </div>
        <p v-if="recallDialogError" class="recall-inline-error" role="alert">{{ recallDialogError }}</p>
      </form>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="recallSubmitting" @click="recallDialogOpen = false"></SpdButton>
        <SpdButton label="确认登记" tone="primary" :loading="recallSubmitting" :disabled="recallSubmitting" @click="submitRecallDialog">
          <template #icon><ShieldCheck :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <div v-if="isRecallPage" class="subnav-tabs delivery-tabs recall-tabs" role="tablist" aria-label="召回与隔离业务">
      <button v-for="tab in recallTabs" :id="'recall-tab-' + tab.key" :key="tab.key" type="button" role="tab"
        :aria-selected="recallTab === tab.key" :aria-controls="'recall-panel-' + tab.key"
        :class="{ active: recallTab === tab.key }" @click="changeRecallTab(tab.key)">{{ tab.label }}</button>
    </div>

    <section v-if="type !== 'settlement' && type !== 'red-flush' && type !== 'high-value' && (type !== 'consumption' || canRegisterConsumption) && (!isRecallPage || recallTab === 'inventory')"
      :id="isRecallPage ? 'recall-panel-inventory' : undefined" :role="isRecallPage ? 'tabpanel' : undefined" :aria-labelledby="isRecallPage ? 'recall-tab-inventory' : undefined"
      class="hospital-catalog-panel" :class="{ 'consumption-entry-card': type === 'consumption', 'delivery-workspace-card': type === 'delivery', 'shortage-filter-panel': type === 'shortage' }">
      <p v-if="type === 'delivery' && !visibleDeliveryTabs.length" role="status">当前账号没有拣配或退货、召回确认权限</p>
      <div v-if="type === 'delivery' && visibleDeliveryTabs.length" class="subnav-tabs delivery-tabs" role="tablist" aria-label="拣配配送业务">
        <button v-for="tab in visibleDeliveryTabs"
          :id="'delivery-tab-' + tab.key" :key="tab.key" type="button" role="tab"
          :aria-selected="deliveryTab === tab.key" :aria-controls="'delivery-panel-' + tab.key"
          :class="{ active: deliveryTab === tab.key }" @click="changeDeliveryTab(tab.key)">
          {{ tab.label }}
        </button>
      </div>
      <template v-if="type !== 'delivery' || (deliveryTab === 'picking' && canPick)">
      <!-- 动作条：左侧「业务动作 / 消耗登记 / 拣配出库」分区标题，
           右侧本区的动作按钮（智能补货分析 / 提交申领 / 确认拣配出库 / 登记消耗 / 冷链异常）。
           两者同一行，flex space-between 左右分列（用户诉求：不要单独一行）。 -->
      <div v-if="type !== 'shortage' && type !== 'consumption' && type !== 'delivery' && !isRecallPage && type !== 'pda'" class="spd-action-bar">
        <div class="spd-action-bar__main">
          <div class="section-title">
            <ClipboardCheck :size="20" />
            <h3>业务动作</h3>
          </div>
        </div>
        <!-- 右侧动作区：仅在确有按钮时渲染，避免出现空的有边框容器 -->
        <div v-if="hasActionButtons" class="spd-action-bar__aside">
          <SpdButton label="提交申领" tone="primary" v-if="type === 'requisition'" @click="runAction('requisition')">
            <template #icon><Save :size="18" /></template>
          </SpdButton>
          <SpdButton label="冷链异常" tone="primary" v-if="type === 'risk' && !isRecallPage" @click="runAction('cold')">
            <template #icon><AlertTriangle :size="18" /></template>
          </SpdButton>
        </div>
      </div>
      <SpdFilterBar :role="(isRecallPage || type === 'delivery' || type === 'shortage' || type === 'pda') ? 'search' : undefined" :aria-label="isRecallPage ? '可召回库存查询' : type === 'delivery' ? '待拣配申领查询' : type === 'shortage' ? '补货任务查询' : type === 'pda' ? 'PDA 离线记录查询' : undefined" :fields-per-row="type === 'pda' ? (showPdaMoreFilters ? 5 : 3) : undefined" :collapsible="type === 'pda'" :expanded="showPdaMoreFilters" :class="{ 'consumption-form-grid': type === 'consumption', 'oc-four-fields': type === 'delivery' || type === 'consumption', 'oc-three-fields': type === 'shortage' }" @submit="applyFilterBarFilters" @reset="resetFilterBarFilters" @toggle="(v: boolean) => { showPdaMoreFilters = v }">
        <label v-if="isRecallPage">
          <span>召回范围</span>
          <el-select v-model="recallScope" popper-class="spd-select-popper" placeholder="请选择召回范围" @change="applyRecallScope">
            <el-option label="全部" value="all" /><el-option label="一级库" value="primary" />
            <el-option label="二级库" value="secondary" /><el-option label="三级库" value="tertiary" />
          </el-select>
        </label>
        <label v-if="!isRecallPage || ['secondary', 'tertiary'].includes(recallScope)">
          <span>科室</span>
          <el-select v-if="type === 'delivery'" v-model="pickingFilters.deptCode" aria-label="科室" popper-class="spd-select-popper" placeholder="全部授权科室">
            <el-option label="全部授权科室" value="" />
            <el-option v-for="item in options.departments" :key="item.deptCode" :label="item.deptName" :value="item.deptCode" />
          </el-select>
          <el-select v-else-if="type === 'consumption'" v-model="form.deptCode" popper-class="spd-select-popper" placeholder="请选择科室">
            <el-option v-for="item in options.departments" :key="item.deptCode" :label="`${item.deptName}（${item.deptCode}）`" :value="item.deptCode" />
          </el-select>
          <el-select v-else v-model="form.deptName" aria-label="科室" popper-class="spd-select-popper" :placeholder="type === 'shortage' ? '全部科室' : '请选择科室'" @change="type === 'shortage' && (form.warehouseName = '')">
            <el-option v-if="type === 'shortage'" label="全院" value="" />
            <el-option v-for="item in options.departments" :key="item.deptName" :label="item.deptName" :value="item.deptName" />
          </el-select>
        </label>
        <label v-if="!isRecallPage || recallScope !== 'all'">
          <span>{{ type === 'shortage' ? '分析库房' : '库房' }}</span>
          <el-select v-if="type === 'consumption'" v-model="form.warehouseId" aria-label="库房" popper-class="spd-select-popper" placeholder="请选择库房">
            <el-option v-for="item in warehouseChoices" :key="item.warehouseId" :label="item.warehouseName" :value="item.warehouseId" />
          </el-select>
          <el-select v-else v-model="form.warehouseName" aria-label="库房" popper-class="spd-select-popper" placeholder="请选择库房">
            <el-option v-if="type === 'shortage'" :label="warehouseChoices.length ? '全部库房' : form.deptName ? '未关联库房' : '全部库房'" value="" />
            <el-option v-for="item in warehouseChoices" :key="item.warehouseName" :label="item.warehouseName" :value="item.warehouseName" />
          </el-select>
        </label>
        <label v-show="!['shortage', 'delivery', 'consumption'].includes(type)">
          <span>商品</span>
          <el-select v-model="form.productCode" popper-class="spd-select-popper" placeholder="请选择商品">
            <el-option v-for="item in options.products" :key="item.productCode" :label="`${item.productCode} / ${item.productName}`" :value="item.productCode" />
          </el-select>
        </label>
        <template v-if="type === 'consumption'">
          <label v-if="tertiaryChoices.length > 1">
            <span>转入三级库</span>
            <select v-model="tertiaryTarget">
              <option :value="undefined">请选择转入库房</option>
              <option v-for="warehouse in tertiaryChoices" :key="warehouse.warehouseId" :value="warehouse.warehouseId">
                {{ warehouse.name }}
              </option>
            </select>
          </label>
          <label class="consumption-scan-field">
            <span>扫码识别耗材</span>
            <div class="consumption-code-search">
              <input
                ref="consumptionScanInputRef"
                v-model.trim="consumptionQueryCode"
                @input="consumptionResolved = null"
                placeholder="扫码或输入定数包码、UDI、唯一码"
                @keyup.enter="resolveConsumption"
              />
              <!-- 这里刻意不叫「查询」：本按钮只做「按码定位耗材」，
                   与筛选栏右侧的标准「查询」（提交筛选表单）是两个不同动作。
                   同名会让科室消耗页出现两个「查询」按钮，用户无从分辨。 -->
              <SpdButton tone="primary" :disabled="consumptionResolving" @click="resolveConsumption">
                <template #icon><ScanLine :size="15" /></template>
                {{ consumptionResolving ? '定位中...' : '定位' }}
              </SpdButton>
            </div>
          </label>
          <label v-if="consumptionResolved" class="wide-field consumption-resolved-field">
            <span>已识别耗材</span>
            <div class="consumption-resolved">
              <div>
                <strong>{{ consumptionResolved.productCode }} / {{ consumptionResolved.productName }}</strong>
                <small>{{ consumptionResolved.specModel || '-' }} · {{ consumptionResolved.unit || '-' }} · 来源：{{ consumptionResolved.sourceType === 'package' ? '定数包码' : 'UDI/唯一码' }}<template v-if="consumptionResolved.warehouseName"> · 库房 {{ consumptionResolved.warehouseName }}</template></small>
              </div>
              <SpdButton variant="text" size="small" label="清除重扫" tone="neutral" @click="clearConsumptionEntry" />
            </div>
          </label>
        </template>
        <label v-show="!['shortage', 'delivery'].includes(type) && !isRecallPage" :class="{ 'pda-extra-filter': type === 'pda' }"><span>{{ type === 'consumption' ? '消耗数量' : '数量' }}</span><input ref="consumptionQtyInputRef" v-integer-quantity v-model.number="form.quantity" type="number" min="1" :readonly="type === 'consumption' && (consumptionResolved?.sourceType === 'package' || Number(consumptionResolved?.highValue) === 1)" /></label>
        <label v-if="type === 'pda'" class="pda-extra-filter"><span>设备号</span><input v-model.trim="form.deviceNo" class="md-input" placeholder="输入设备号" /></label>
        <template v-if="type === 'risk' && !isRecallPage">
          <label><span>温度（冷链）</span><input v-model="form.temperature" type="number" placeholder="冷链异常温度" /></label>
          <label>
            <span>召回批号</span>
            <el-select v-model="recallBatchId" popper-class="spd-select-popper" placeholder="请先选择商品" :disabled="recallBatchesLoading || !recallBatches.length">
              <el-option :label="'请先选择商品'" :value="null" disabled />
              <el-option v-for="batch in recallBatches" :key="String(batch.batchId)" :label="`${batch.systemBatchNo}（可用 ${batch.availableQty}）`" :value="Number(batch.batchId)" />
            </el-select>
          </label>
          <label class="wide-field">
            <span>召回原因</span>
            <input v-model.trim="form.reason" placeholder="填写召回原因" />
          </label>
        </template>
        <label v-if="type === 'requisition'" class="wide-field">
          <span>高值唯一码</span>
          <input v-model.trim="form.uniqueCodes" placeholder="扫描或输入唯一码；多码用逗号分隔" />
        </label>
        <template v-if="type === 'delivery'">
          <label><span>审批开始日期</span><el-date-picker v-model="pickingFilters.dateFrom" class="md-input" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择开始日期" clearable :disabled-date="(d: Date) => pickingFilters.dateTo ? localDateInput(d) > pickingFilters.dateTo : false" popper-class="spd-select-popper" /></label>
            <label><span>审批结束日期</span><el-date-picker v-model="pickingFilters.dateTo" class="md-input" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择结束日期" clearable :disabled-date="(d: Date) => pickingFilters.dateFrom ? localDateInput(d) < pickingFilters.dateFrom : false" popper-class="spd-select-popper" /></label>
        </template>
        <template v-if="type === 'shortage'">
          <label>
            <span>补货周期</span>
            <el-select v-model="form.replenishmentDays" popper-class="spd-select-popper" placeholder="请选择补货周期">
              <el-option v-for="days in replenishmentDayOptions" :key="days" :label="`${days} 天`" :value="days" />
            </el-select>
          </label>
        </template>
        <template v-if="type === 'shortage' || type === 'delivery' || type === 'consumption'" #actions>
          <template v-if="type === 'consumption'">
            <SpdButton label="清空登记" type="button" tone="neutral" :disabled="consumptionSubmitting || consumptionResolving" @click="clearConsumptionEntry" />
            <SpdButton label="登记消耗" type="button" tone="primary" :loading="consumptionSubmitting" :disabled="!consumptionReady || consumptionSubmitting" @click="submitConsumption">
              <template #icon><PackageCheck :size="16" aria-hidden="true" /></template>
            </SpdButton>
          </template>
          <template v-else>
            <SpdButton label="重置" type="button" tone="neutral" @click="resetFilterBarFilters" />
            <SpdButton label="查询" tone="primary" type="button" :loading="type === 'shortage' && loading" @click="applyFilterBarFilters" />
          </template>
        </template>
      </SpdFilterBar>

            <MdDataTableCard v-if="isRecallPage">
        <template #toolbar>
        <SpdButton v-if="auth.hasPermission('recall-isolation:write')" label="登记召回 / 隔离" tone="primary" @click="openRecallDialog">
          <template #icon><RotateCcw :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="ocRecallInventoryColSettingsAnchorRef"
            @click="ocRecallInventoryCols.settingsOpen.value = !ocRecallInventoryCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="ocRecallInventoryCols.settingsOpen.value"
ref="ocRecallInventoryColSettingsPopRef"
:class="{ 'is-align-right': ocRecallInventoryColSettingsPop.align.value === 'right', 'is-align-up': ocRecallInventoryColSettingsPop.vertical.value === 'up' }"
:style="ocRecallInventoryColSettingsPop.popStyle.value"
:columns="ocRecallInventoryCols.columns.value"
:visible-column-count="ocRecallInventoryCols.visibleColumnCount.value"
@toggle="ocRecallInventoryCols.setColumnVisible"
@move="ocRecallInventoryCols.moveColumn"
@reset="ocRecallInventoryCols.resetColumns()"
@confirm="ocRecallInventoryCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="ocRecallInventoryTableRef"
            :data="recallInventoryRows"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightOcRecallInventory.maxHeight"
            style="width: 100%"
            v-loading="recallBatchesLoading"
            :empty-text="'当前范围暂无可召回库存'"
            @header-dragend="(width: number, oldWidth: number, column: any) => ocRecallInventoryCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="warehouseType"
              v-if="isOcRecallInventoryColVisible('warehouseType')"
              label="库房级别"
              v-bind="ocRecallInventoryColBinding('warehouseType')"
            >
              <template #header>
                <span class="ulc-th-text">库房级别</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.warehouseType }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="warehouseName"
              v-if="isOcRecallInventoryColVisible('warehouseName')"
              label="库房"
              v-bind="ocRecallInventoryColBinding('warehouseName')"
            >
              <template #header>
                <span class="ulc-th-text">库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="productName"
              v-if="isOcRecallInventoryColVisible('productName')"
              label="商品"
              v-bind="ocRecallInventoryColBinding('productName')"
            >
              <template #header>
                <span class="ulc-th-text">商品</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.productName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="spec"
              v-if="isOcRecallInventoryColVisible('spec')"
              label="规格"
              v-bind="ocRecallInventoryColBinding('spec')"
            >
              <template #header>
                <span class="ulc-th-text">规格</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.specModel || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="manufacturer"
              v-if="isOcRecallInventoryColVisible('manufacturer')"
              label="厂家"
              v-bind="ocRecallInventoryColBinding('manufacturer')"
            >
              <template #header>
                <span class="ulc-th-text">厂家</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.manufacturerName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="unit"
              v-if="isOcRecallInventoryColVisible('unit')"
              label="单位"
              v-bind="ocRecallInventoryColBinding('unit')"
            >
              <template #header>
                <span class="ulc-th-text">单位</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.unit }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="unitPrice"
              v-if="isOcRecallInventoryColVisible('unitPrice')"
              label="单价"
              v-bind="ocRecallInventoryColBinding('unitPrice')"
            >
              <template #header>
                <span class="ulc-th-text">单价</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.unitPrice || 0).toFixed(6) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="systemBatch"
              v-if="isOcRecallInventoryColVisible('systemBatch')"
              label="系统批号"
              v-bind="ocRecallInventoryColBinding('systemBatch')"
            >
              <template #header>
                <span class="ulc-th-text">系统批号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.systemBatchNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="productionBatch"
              v-if="isOcRecallInventoryColVisible('productionBatch')"
              label="生产批号"
              v-bind="ocRecallInventoryColBinding('productionBatch')"
            >
              <template #header>
                <span class="ulc-th-text">生产批号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.productionBatchNo || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="looseQty"
              v-if="isOcRecallInventoryColVisible('looseQty')"
              label="散货"
              v-bind="ocRecallInventoryColBinding('looseQty')"
            >
              <template #header>
                <span class="ulc-th-text">散货</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.looseQty }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="packageQty"
              v-if="isOcRecallInventoryColVisible('packageQty')"
              label="定数包折散"
              v-bind="ocRecallInventoryColBinding('packageQty')"
            >
              <template #header>
                <span class="ulc-th-text">定数包折散</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.packageQty }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="totalQty"
              v-if="isOcRecallInventoryColVisible('totalQty')"
              label="合计"
              v-bind="ocRecallInventoryColBinding('totalQty')"
            >
              <template #header>
                <span class="ulc-th-text">合计</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number"><strong>{{ row.totalQty }}</strong></span>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="当前范围暂无可召回库存" />
            </template>
          </el-table>
        </div>
      </MdDataTableCard>

      <div v-if="type === 'delivery'" id="delivery-panel-picking" class="picking-workbench">
        <section class="picking-panel picking-panel--requisition">

                    <MdDataTableCard>
            <template #toolbar>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="neutral" variant="ghost" ref="ocPickingRequisitionColSettingsAnchorRef"
                @click="ocPickingRequisitionCols.settingsOpen.value = !ocPickingRequisitionCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
              <SpdColumnSettings
v-if="ocPickingRequisitionCols.settingsOpen.value"
ref="ocPickingRequisitionColSettingsPopRef"
:class="{ 'is-align-right': ocPickingRequisitionColSettingsPop.align.value === 'right', 'is-align-up': ocPickingRequisitionColSettingsPop.vertical.value === 'up' }"
:style="ocPickingRequisitionColSettingsPop.popStyle.value"
:columns="ocPickingRequisitionCols.columns.value"
:visible-column-count="ocPickingRequisitionCols.visibleColumnCount.value"
@toggle="ocPickingRequisitionCols.setColumnVisible"
@move="ocPickingRequisitionCols.moveColumn"
@reset="ocPickingRequisitionCols.resetColumns()"
@confirm="ocPickingRequisitionCols.settingsOpen.value = false"
          />
            </div>
            </template>
            <div class="ulc-table-wrap">
              <el-table
                ref="ocPickingRequisitionTableRef"
                v-loading="loading"
                :data="paginatedPickingRequisitions"
                border
                stripe
                class="ulc-table is-sticky"
                :max-height="420"
                style="width: 100%"
                :empty-text="'暂无待拣配申领单'"
                @header-dragend="(width: number, oldWidth: number, column: any) => ocPickingRequisitionCols.handleHeaderDragEnd(width, oldWidth, column)"
              >
                <el-table-column
                  column-key="requisitionNo"
                  v-if="isOcPickingRequisitionColVisible('requisitionNo')"
                  label="申领单号"
                  v-bind="ocPickingRequisitionColBinding('requisitionNo')"
                >
                  <template #header>
                    <span class="ulc-th-text">申领单号</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-cell-stack">
                      <strong class="picking-single-line" :title="String(row.requisitionNo || '')">{{ row.requisitionNo }}</strong>
                      <small v-if="row.taskNo">补货 {{ row.taskNo }}</small>
                      <small v-if="row.waveNo">{{ row.waveNo }} · {{ row.claimant || '待认领' }}</small>
                      <SpdStatusChip
                        v-if="String(row.status || '') === 'partial_picked'"
                        tone="warning"
                        :label="formatStatusText(row.status)"
                      />
                    </span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="requisitionCreateTime"
                  v-if="isOcPickingRequisitionColVisible('requisitionCreateTime')"
                  label="申领单创建时间"
                  v-bind="ocPickingRequisitionColBinding('requisitionCreateTime')"
                >
                  <template #header>
                    <span class="ulc-th-text">申领单创建时间</span>
                  </template>
                  <template #default="{ row }">
                    <span class="picking-single-line picking-time" :title="formatDateTime(row.requisitionCreatedAt)">{{ formatDateTime(row.requisitionCreatedAt) }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="requisitionType"
                  v-if="isOcPickingRequisitionColVisible('requisitionType')"
                  label="申领类型"
                  v-bind="ocPickingRequisitionColBinding('requisitionType')"
                >
                  <template #header>
                    <span class="ulc-th-text">申领类型</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.requisitionTypeLabel || row.requisitionType || '—' }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="partialPickingTime"
                  v-if="isOcPickingRequisitionColVisible('partialPickingTime')"
                  label="部分拣配完成时间"
                  v-bind="ocPickingRequisitionColBinding('partialPickingTime')"
                >
                  <template #header>
                    <span class="ulc-th-text">部分拣配完成时间</span>
                  </template>
                  <template #default="{ row }">
                    <span class="picking-single-line picking-time" :title="formatDateTime(row.partialPickingCompletedAt)">{{ formatDateTime(row.partialPickingCompletedAt) }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="deptName"
                  v-if="isOcPickingRequisitionColVisible('deptName')"
                  label="科室"
                  v-bind="ocPickingRequisitionColBinding('deptName')"
                >
                  <template #header>
                    <span class="ulc-th-text">科室</span>
                  </template>
                  <template #default="{ row }">
                    <span class="picking-single-line" :title="row.deptName">{{ row.deptName }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="product"
                  v-if="isOcPickingRequisitionColVisible('product')"
                  label="商品"
                  v-bind="ocPickingRequisitionColBinding('product')"
                >
                  <template #header>
                    <span class="ulc-th-text">商品</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-cell-stack">
                      <strong class="picking-single-line" :title="row.productName">{{ row.productName }}</strong>
                      <span class="muted-cell picking-single-line" :title="row.productCode">{{ row.productCode }}</span>
                    </span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="applyType"
                  v-if="isOcPickingRequisitionColVisible('applyType')"
                  label="申请类型"
                  v-bind="ocPickingRequisitionColBinding('applyType')"
                >
                  <template #header>
                    <span class="ulc-th-text">申请类型</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-cell-stack">
                      <SpdStatusChip :tone="row.itemType === 'quota_package' ? 'primary' : 'info'" :label="itemTypeLabel(row.itemType)" />
                      <span v-if="row.itemType === 'quota_package'" class="muted-cell picking-single-line"
                        :title="`版本 ${row.templateVersion ?? '历史快照缺失'} · ${row.packageQuantity ?? '-'} / ${row.packageUnit ?? '-'} · 待拣 ${row.remainingPackageCount ?? '-'} 包`">
                        版本 {{ row.templateVersion ?? '历史快照缺失' }} ·
                        {{ row.packageQuantity ?? '-' }} / {{ row.packageUnit ?? '-' }}
                        · 待拣 {{ row.remainingPackageCount ?? '-' }} 包
                      </span>
                    </span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="requisitionQty"
                  v-if="isOcPickingRequisitionColVisible('requisitionQty')"
                  label="申领数量"
                  v-bind="ocPickingRequisitionColBinding('requisitionQty')"
                  align="right"
                >
                  <template #header>
                    <span class="ulc-th-text">申领数量</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.requisitionQty }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="pickedQty"
                  v-if="isOcPickingRequisitionColVisible('pickedQty')"
                  label="已拣配"
                  v-bind="ocPickingRequisitionColBinding('pickedQty')"
                  align="right"
                >
                  <template #header>
                    <span class="ulc-th-text">已拣配</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.pickedQty }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="pendingQty"
                  v-if="isOcPickingRequisitionColVisible('pendingQty')"
                  label="待拣配"
                  v-bind="ocPickingRequisitionColBinding('pendingQty')"
                  align="right"
                >
                  <template #header>
                    <span class="ulc-th-text">待拣配</span>
                  </template>
                  <template #default="{ row }">
                    <strong class="oc-picking-pending">{{ row.remainingQty }}</strong>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="actions"
                  v-if="isOcPickingRequisitionColVisible('actions')"
                  label="操作"
                  v-bind="ocPickingRequisitionColBinding('actions')"
                  :fixed="ocPickingRequisitionActionFixed"
                  align="center"
                >
                  <template #header>
                    <span class="ulc-th-text">操作</span>
                  </template>
                  <template #default="{ row }">
          <div class="ulc-actions">
            <button v-if="canPick" :disabled="isPickingCompleted(row) || requiresClaim(row)"
              :aria-pressed="selectedPickingItemId === String(row.itemId) && !isPickingCompleted(row)"
              @click="selectPickingRequisition(row)" class="ulc-action picking-select" type="button">
              <CheckCircle2 v-if="isPickingCompleted(row)" :size="14" aria-hidden="true" />
              <PackageCheck v-else :size="14" aria-hidden="true" />
              {{ isPickingCompleted(row) ? '已完成' : requiresClaim(row) ? (row.claimant ? '他人认领' : '待认领') : '选择' }}</button>
            <button v-if="canPick && !requiresClaim(row) && selectedPickingItemId === String(row.itemId) && !isPickingCompleted(row)"
              @click="openSelectedPickingDialog" class="ulc-action picking-select" type="button">
              <PackageCheck :size="14" aria-hidden="true" />拣配明细</button>
          </div>
                  <!-- 已选中的散货明细行旁显示查询状态：
                       加载中 / 查询失败 / 无可用散货，让用户知道为什么不能提交出库。 -->
                  <span
                    v-if="selectedPickingItemId === String(row.itemId) && !isPickingCompleted(row) && pickingLooseStatus"
                    class="muted-cell"
                    :role="pickingLooseError ? 'alert' : 'status'">{{ pickingLooseStatus }}</span>
                  </template>
                </el-table-column>
                <template #empty>
                  <MdEmptyState text="暂无待拣配申领单" />
                </template>
              </el-table>
            </div>
            <template #pagination>
              <MdPagination
                :page="pickingPage"
                :total-pages="Math.max(1, Math.ceil(pickingTotal / pickingSize))"
                :total="pickingTotal"
                :size="pickingSize"
                :loading="loading"
                @update:page="changePickingPage"
                @update:size="changePickingSize"
              />
            </template>
          </MdDataTableCard>
        </section>

        <BaseModal v-if="pickingDialogOpen" :open="pickingDialogOpen" title="拣配明细" subtitle="选择货源并完成拣配出库" width="min(1600px, calc(100vw - 40px))" body-max-height="calc(100vh - 180px)" body-flex :close-on-overlay="!deliverySubmitting" @close="closePickingDialog">
          <template #body>
            <div class="picking-dialog__body">
              <div v-if="selectedPickingRequisition" class="picking-dialog__meta">
                <label><span>申领单号</span><strong>{{ selectedPickingRequisition.requisitionNo }}</strong></label>
                <label><span>科室</span><strong>{{ selectedPickingRequisition.deptName }}</strong></label>
                <label><span>商品</span><strong>{{ selectedPickingRequisition.productName || selectedPickingRequisition.productCode }}</strong></label>
                <label><span>商品编码</span><strong>{{ selectedPickingRequisition.productCode }}</strong></label>
                <label><span>明细类型</span><strong>{{ itemTypeLabel(selectedPickingRequisition.itemType) }}</strong></label>
                <label><span>中心库</span><strong>{{ form.warehouseName || selectedPickingRequisition.sourceWarehouseName }}</strong></label>
                <label><span>待拣配数量</span><strong>{{ selectedPickingRequisition.remainingPackageCount ?? selectedPickingRequisition.remainingQty }}</strong></label>
                <label><span>已选数量</span><strong>{{ selectedPickingTotal }}</strong></label>
              </div>

              <section v-if="selectedPickingItemType === 'unique_code'" class="picking-dialog__card picking-panel">
                    <MdDataTableCard>
              <template #toolbar>
                <div class="ulc-col-settings">
                <SpdButton label="列设置" tone="neutral" variant="ghost" ref="ocPickingUniqueCodeColSettingsAnchorRef"
                  @click="ocPickingUniqueCodeCols.settingsOpen.value = !ocPickingUniqueCodeCols.settingsOpen.value">
                <template #icon><Columns3 :size="16" /></template>
                </SpdButton>
                <SpdColumnSettings
                  v-if="ocPickingUniqueCodeCols.settingsOpen.value"
                  ref="ocPickingUniqueCodeColSettingsPopRef"
                  :class="{ 'is-align-right': ocPickingUniqueCodeColSettingsPop.align.value === 'right', 'is-align-up': ocPickingUniqueCodeColSettingsPop.vertical.value === 'up' }"
                  :style="ocPickingUniqueCodeColSettingsPop.popStyle.value"
                  :columns="ocPickingUniqueCodeCols.columns.value"
                  :visible-column-count="ocPickingUniqueCodeCols.visibleColumnCount.value"
                  @toggle="ocPickingUniqueCodeCols.setColumnVisible"
                  @move="ocPickingUniqueCodeCols.moveColumn"
                  @reset="ocPickingUniqueCodeCols.resetColumns()"
                  @confirm="ocPickingUniqueCodeCols.settingsOpen.value = false"
                  />
                </div>
              </template>
            <div class="ulc-table-wrap">
              <el-table
                ref="ocPickingUniqueCodeTableRef"
                :data="pagePickingDetails(pickingUniqueCodeRows)"
                border
                class="ulc-table is-sticky spd-modal-el-table"
                :max-height="PICKING_DIALOG_TABLE_MAX_HEIGHT"
                style="width: 100%"
                :empty-text="'该申请明细没有可拣配的唯一码/UDI'"
                @header-dragend="(width: number, oldWidth: number, column: any) => ocPickingUniqueCodeCols.handleHeaderDragEnd(width, oldWidth, column)"
              >
                <el-table-column
                  column-key="selection"
                  v-if="isOcPickingUniqueCodeColVisible('selection')"
                  label=""
                  v-bind="ocPickingUniqueCodeColBinding('selection')"
                >
                  <template #header>
                    <span class="ulc-th-text"></span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text"><input
                      type="checkbox"
                      :checked="selectedPickingUniqueCodes.includes(String(row.uniqueCode))"
                      @change="togglePickingUniqueCode(String(row.uniqueCode), ($event.target as HTMLInputElement).checked)"
                    /></span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="uniqueCode"
                  v-if="isOcPickingUniqueCodeColVisible('uniqueCode')"
                  label="唯一码"
                  v-bind="ocPickingUniqueCodeColBinding('uniqueCode')"
                >
                  <template #header>
                    <span class="ulc-th-text">唯一码</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text"><strong>{{ row.uniqueCode }}</strong></span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="udiCode"
                  v-if="isOcPickingUniqueCodeColVisible('udiCode')"
                  label="UDI"
                  v-bind="ocPickingUniqueCodeColBinding('udiCode')"
                >
                  <template #header>
                    <span class="ulc-th-text">UDI</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.udiCode }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="batchNo"
                  v-if="isOcPickingUniqueCodeColVisible('batchNo')"
                  label="系统批次"
                  v-bind="ocPickingUniqueCodeColBinding('batchNo')"
                >
                  <template #header>
                    <span class="ulc-th-text">系统批次</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.batchNo || '-' }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="expireDate"
                  v-if="isOcPickingUniqueCodeColVisible('expireDate')"
                  label="有效期"
                  v-bind="ocPickingUniqueCodeColBinding('expireDate')"
                >
                  <template #header>
                    <span class="ulc-th-text">有效期</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.expireDate || '-' }}</span>
                  </template>
                </el-table-column>
                <template #empty>
                  <MdEmptyState text="该申请明细没有可拣配的唯一码/UDI" />
                </template>
              </el-table>
            </div>
          </MdDataTableCard>
              </section>

              <section v-if="selectedPickingItemType === 'quota_package'" class="picking-dialog__card picking-panel">
          <div class="consumption-code-search picking-package-scan">
            <input v-model.trim="pickingPackageScanCode" placeholder="扫描或输入定数包码" @keyup.enter="scanPickingPackage" />
            <SpdButton label="扫码拣选" tone="primary" @click="scanPickingPackage">
          <template #icon><Search :size="15" /></template>
        </SpdButton>
          </div>
                    <MdDataTableCard>
              <template #toolbar>
                <div class="ulc-col-settings">
                <SpdButton label="列设置" tone="neutral" variant="ghost" ref="ocPickingQuotaPackageColSettingsAnchorRef"
                  @click="ocPickingQuotaPackageCols.settingsOpen.value = !ocPickingQuotaPackageCols.settingsOpen.value">
                <template #icon><Columns3 :size="16" /></template>
                </SpdButton>
                <SpdColumnSettings
                  v-if="ocPickingQuotaPackageCols.settingsOpen.value"
                  ref="ocPickingQuotaPackageColSettingsPopRef"
                  :class="{ 'is-align-right': ocPickingQuotaPackageColSettingsPop.align.value === 'right', 'is-align-up': ocPickingQuotaPackageColSettingsPop.vertical.value === 'up' }"
                  :style="ocPickingQuotaPackageColSettingsPop.popStyle.value"
                  :columns="ocPickingQuotaPackageCols.columns.value"
                  :visible-column-count="ocPickingQuotaPackageCols.visibleColumnCount.value"
                  @toggle="ocPickingQuotaPackageCols.setColumnVisible"
                  @move="ocPickingQuotaPackageCols.moveColumn"
                  @reset="ocPickingQuotaPackageCols.resetColumns()"
                  @confirm="ocPickingQuotaPackageCols.settingsOpen.value = false"
                  />
                </div>
              </template>
            <div class="ulc-table-wrap">
              <el-table
                ref="ocPickingQuotaPackageTableRef"
                :data="pagePickingDetails(pickingPackageRows)"
                border
                class="ulc-table is-sticky spd-modal-el-table"
                :max-height="PICKING_DIALOG_TABLE_MAX_HEIGHT"
                style="width: 100%"
                :empty-text="'请选择申领单和库房后查看可用定数包'"
                @header-dragend="(width: number, oldWidth: number, column: any) => ocPickingQuotaPackageCols.handleHeaderDragEnd(width, oldWidth, column)"
              >
                <el-table-column
                  column-key="selection"
                  v-if="isOcPickingQuotaPackageColVisible('selection')"
                  label=""
                  v-bind="ocPickingQuotaPackageColBinding('selection')"
                >
                  <template #header>
                    <span class="ulc-th-text"></span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text"><input
                      type="checkbox"
                      :checked="selectedPickingLabels.includes(String(row.labelNo))"
                      @change="togglePickingLabel(String(row.labelNo), ($event.target as HTMLInputElement).checked)"
                    /></span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="labelNo"
                  v-if="isOcPickingQuotaPackageColVisible('labelNo')"
                  label="定数包码"
                  v-bind="ocPickingQuotaPackageColBinding('labelNo')"
                >
                  <template #header>
                    <span class="ulc-th-text">定数包码</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text"><SpdButton class="package-detail-link" variant="link" tone="primary" @click="openPackageDetail(row.labelNo)">
                      {{ row.labelNo }}
                    </SpdButton></span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="warehouseName"
                  v-if="isOcPickingQuotaPackageColVisible('warehouseName')"
                  label="库房"
                  v-bind="ocPickingQuotaPackageColBinding('warehouseName')"
                >
                  <template #header>
                    <span class="ulc-th-text">库房</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="product"
                  v-if="isOcPickingQuotaPackageColVisible('product')"
                  label="商品"
                  v-bind="ocPickingQuotaPackageColBinding('product')"
                >
                  <template #header>
                    <span class="ulc-th-text">商品</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-cell-stack">
                      <strong>{{ row.productName }}</strong>
                      <span class="muted-cell">{{ row.productCode }}</span>
                    </span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="packageQuantity"
                  v-if="isOcPickingQuotaPackageColVisible('packageQuantity')"
                  label="包内数量"
                  v-bind="ocPickingQuotaPackageColBinding('packageQuantity')"
                >
                  <template #header>
                    <span class="ulc-th-text">包内数量</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.packageQuantity }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="createTime"
                  v-if="isOcPickingQuotaPackageColVisible('createTime')"
                  label="生成时间"
                  v-bind="ocPickingQuotaPackageColBinding('createTime')"
                >
                  <template #header>
                    <span class="ulc-th-text">生成时间</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.createTime }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="updateTime"
                  v-if="isOcPickingQuotaPackageColVisible('updateTime')"
                  label="修改时间"
                  v-bind="ocPickingQuotaPackageColBinding('updateTime')"
                >
                  <template #header>
                    <span class="ulc-th-text">修改时间</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.updateTime || '-' }}</span>
                  </template>
                </el-table-column>
                <template #empty>
                  <MdEmptyState v-if="!selectedPickingItemId" show-notice text="请选择申领单和库房后查看可用定数包" />
                </template>
              </el-table>
            </div>
            <template #pagination>
              <MdPagination
                aria-label="拣配库存明细分页"
                :page="pickingDetailPage"
                :total-pages="pickingDetailLastPage"
                :total="pickingDetailTotal"
                :size="pickingDetailSize"
                :loading="loading || pickingLooseLoading"
                @update:page="pickingDetailPage = $event"
                @update:size="changePickingDetailSize"
              />
            </template>
          </MdDataTableCard>
              </section>

              <section v-if="selectedPickingItemType === 'loose'" class="picking-dialog__card picking-panel picking-panel--loose">
                    <MdDataTableCard>
              <template #toolbar>
                <div class="ulc-col-settings">
                <SpdButton label="列设置" tone="neutral" variant="ghost" ref="ocPickingLooseColSettingsAnchorRef"
                  @click="ocPickingLooseCols.settingsOpen.value = !ocPickingLooseCols.settingsOpen.value">
                <template #icon><Columns3 :size="16" /></template>
                </SpdButton>
                <SpdColumnSettings
                  v-if="ocPickingLooseCols.settingsOpen.value"
                  ref="ocPickingLooseColSettingsPopRef"
                  :class="{ 'is-align-right': ocPickingLooseColSettingsPop.align.value === 'right', 'is-align-up': ocPickingLooseColSettingsPop.vertical.value === 'up' }"
                  :style="ocPickingLooseColSettingsPop.popStyle.value"
                  :columns="ocPickingLooseCols.columns.value"
                  :visible-column-count="ocPickingLooseCols.visibleColumnCount.value"
                  @toggle="ocPickingLooseCols.setColumnVisible"
                  @move="ocPickingLooseCols.moveColumn"
                  @reset="ocPickingLooseCols.resetColumns()"
                  @confirm="ocPickingLooseCols.settingsOpen.value = false"
                  />
                </div>
              </template>
            <div class="ulc-table-wrap">
              <el-table
                ref="ocPickingLooseTableRef"
                :data="pagePickingDetails(pickingLooseRows)"
                border
                class="ulc-table is-sticky spd-modal-el-table"
                :max-height="PICKING_DIALOG_TABLE_MAX_HEIGHT"
                style="width: 100%"
                :empty-text="'暂无可拣配散货'"
                @header-dragend="(width: number, oldWidth: number, column: any) => ocPickingLooseCols.handleHeaderDragEnd(width, oldWidth, column)"
              >
                <el-table-column
                  column-key="productName"
                  v-if="isOcPickingLooseColVisible('productName')"
                  label="商品名称"
                  v-bind="ocPickingLooseColBinding('productName')"
                >
                  <template #header>
                    <span class="ulc-th-text">商品名称</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-cell-stack">
                      <strong>{{ row.productName }}</strong>
                      <span class="muted-cell">{{ row.productCode }}</span>
                    </span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="systemBatch"
                  v-if="isOcPickingLooseColVisible('systemBatch')"
                  label="系统批次"
                  v-bind="ocPickingLooseColBinding('systemBatch')"
                >
                  <template #header>
                    <span class="ulc-th-text">系统批次</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.systemBatchNo }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="availableQty"
                  v-if="isOcPickingLooseColVisible('availableQty')"
                  label="可用数量"
                  v-bind="ocPickingLooseColBinding('availableQty')"
                >
                  <template #header>
                    <span class="ulc-th-text">可用数量</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.availableQty }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="pickedQty"
                  v-if="isOcPickingLooseColVisible('pickedQty')"
                  label="本次拣配数量"
                  v-bind="ocPickingLooseColBinding('pickedQty')"
                >
                  <template #header>
                    <span class="ulc-th-text">本次拣配数量</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text"><input v-integer-quantity
                      v-model.number="row.pickQty"
                      class="stocktaking-qty-input"
                      type="number"
                      min="0"
                      :max="Number(row.availableQty)" step="1" :aria-label="`${row.batchNo || row.productCode} 本次拣配数量`"
                      placeholder="0"
                    /></span>
                  </template>
                </el-table-column>
                <template #empty>
                  <!-- 空态文案与散货查询状态保持一致：
                       加载中 / 查询失败 / 无可用散货 三种情况都给出明确提示，
                       而不是统一显示「暂无可拣配散货」。 -->
                  <MdEmptyState :loading="pickingLooseLoading" :show-notice="Boolean(pickingLooseError)" :text="pickingLooseError" />
                </template>
              </el-table>
            </div>
            <template v-if="pickingDetailTotal > pickingDetailSize" #pagination>
              <MdPagination
                aria-label="拣配库存明细分页"
                :page="pickingDetailPage"
                :total-pages="pickingDetailLastPage"
                :total="pickingDetailTotal"
                :size="pickingDetailSize"
                :loading="loading || pickingLooseLoading"
                @update:page="pickingDetailPage = $event"
                @update:size="changePickingDetailSize"
              />
            </template>
          </MdDataTableCard>
              </section>
            </div>
          </template>
          <template #footer>
            <SpdButton label="关闭" tone="neutral" :disabled="deliverySubmitting" @click="closePickingDialog" />
            <SpdButton v-if="canPick" label="确认拣配出库" tone="primary" :loading="deliverySubmitting" :disabled="deliverySubmitting || loading || !selectedPickingItemId || Boolean(pickingLooseStatus)" @click="runAction('delivery')">
              <template #icon><Truck :size="16" /></template>
            </SpdButton>
          </template>
        </BaseModal>
      </div>
      </template>

    <PickingWavesPanel v-else-if="deliveryTab === 'waves' && canManageWaves" ref="wavesPanel" @pick="pickWaveItem" />
    <section v-else-if="deliveryTab === 'returns' && auth.canWrite('picking-delivery')"
      id="delivery-panel-returns" class="delivery-confirmation-panel" role="tabpanel" aria-labelledby="delivery-tab-returns">
      <div class="department-return-filter">
        <SpdFilterBar @submit="returnQueue.load(1)" @reset="departmentReturnStatus = 'all'; returnQueue.load(1)">
          <label>
            <span>退库状态</span>
            <el-select v-model="departmentReturnStatus" aria-label="退库状态" popper-class="spd-select-popper" @change="returnQueue.load(1)">
              <el-option value="all" label="全部状态" />
              <el-option v-for="(status, key) in departmentReturnStatuses" :key="key" :value="key" :label="status.label" />
            </el-select>
          </label>
        </SpdFilterBar>
      </div>
      <StatusMessage :message="returnQueue.error" tone="error" role="alert" />
            <MdDataTableCard>
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="ocReturnQueueColSettingsAnchorRef"
            @click="ocReturnQueueCols.settingsOpen.value = !ocReturnQueueCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="ocReturnQueueCols.settingsOpen.value"
ref="ocReturnQueueColSettingsPopRef"
:class="{ 'is-align-right': ocReturnQueueColSettingsPop.align.value === 'right', 'is-align-up': ocReturnQueueColSettingsPop.vertical.value === 'up' }"
:style="ocReturnQueueColSettingsPop.popStyle.value"
:columns="ocReturnQueueCols.columns.value"
:visible-column-count="ocReturnQueueCols.visibleColumnCount.value"
@toggle="ocReturnQueueCols.setColumnVisible"
@move="ocReturnQueueCols.moveColumn"
@reset="ocReturnQueueCols.resetColumns()"
@confirm="ocReturnQueueCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="ocReturnQueueTableRef"
            v-loading="returnQueue.loading"
            :data="returnQueue.result.rows"
            row-key="returnNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightOcReturnQueue.maxHeight"
            style="width: 100%"
            :empty-text="'暂无待确认科室退库'"
            @header-dragend="(width: number, oldWidth: number, column: any) => ocReturnQueueCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="returnNo"
              v-if="isOcReturnQueueColVisible('returnNo')"
              label="退库单号"
              v-bind="ocReturnQueueColBinding('returnNo')"
            >
              <template #header>
                <span class="ulc-th-text">退库单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.returnNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="sourceWarehouse"
              v-if="isOcReturnQueueColVisible('sourceWarehouse')"
              label="二级库"
              v-bind="ocReturnQueueColBinding('sourceWarehouse')"
            >
              <template #header>
                <span class="ulc-th-text">二级库</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.sourceWarehouse }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="destinationWarehouse"
              v-if="isOcReturnQueueColVisible('destinationWarehouse')"
              label="接收中心库"
              v-bind="ocReturnQueueColBinding('destinationWarehouse')"
            >
              <template #header>
                <span class="ulc-th-text">接收中心库</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.destinationWarehouse }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="quantity"
              v-if="isOcReturnQueueColVisible('quantity')"
              label="基本数量"
              v-bind="ocReturnQueueColBinding('quantity')"
            >
              <template #header>
                <span class="ulc-th-text">基本数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.quantity }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isOcReturnQueueColVisible('createTime')"
              label="登记时间"
              v-bind="ocReturnQueueColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">登记时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.createTime }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="isOcReturnQueueColVisible('status')" column-key="status" label="状态"
              v-bind="ocReturnQueueColBinding('status')">
              <template #default="{ row }">
                <SpdStatusChip dot :tone="row.status === 'confirmed' ? 'success' : row.status === 'cancelled' ? 'neutral' : 'warning'" :label="departmentReturnBadge(row.status).label" />
              </template>
            </el-table-column>
            <el-table-column v-if="isOcReturnQueueColVisible('confirmTime')" column-key="confirmTime" label="确认时间"
              v-bind="ocReturnQueueColBinding('confirmTime')">
              <template #default="{ row }">{{ row.confirmTime || '—' }}</template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isOcReturnQueueColVisible('actions')"
              label="操作"
              v-bind="ocReturnQueueColBinding('actions')"
              :fixed="ocReturnQueueActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button v-if="row.status === 'pending_confirm'" :disabled="returnQueue.loading || Boolean(confirmingWarehouseReturn)"
                @click="confirmDepartmentReturn(row)" class="ulc-action is-success" type="button">
                  <CheckCircle2 :size="14" />确认退库
                </button>
                <span v-else>—</span>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无符合条件的科室退库单" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="returnQueue.result.page"
            :total-pages="Math.max(1, Math.ceil(returnQueue.result.total / Math.max(returnQueue.result.size, 1)))"
            :total="returnQueue.result.total"
            :size="returnQueue.result.size"
            :loading="returnQueue.loading"
            @update:page="returnQueue.load($event)"
            @update:size="returnQueue.load(1, $event)"
          />
        </template>
      </MdDataTableCard>
    </section>

    <section v-else-if="deliveryTab === 'recalls' && auth.canWrite('picking-delivery')"
      id="delivery-panel-recalls" class="delivery-confirmation-panel" role="tabpanel" aria-labelledby="delivery-tab-recalls">
      <StatusMessage :message="recallQueue.error" tone="error" role="alert" />
            <MdDataTableCard>
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton
            ref="ocRecallQueueColSettingsAnchorRef"
            label="列设置" tone="neutral" variant="ghost"
            @click="ocRecallQueueCols.settingsOpen.value = !ocRecallQueueCols.settingsOpen.value">
            <template #icon><Columns3 :size="16" /></template>
          </SpdButton>
          <SpdColumnSettings
v-if="ocRecallQueueCols.settingsOpen.value"
ref="ocRecallQueueColSettingsPopRef"
:class="{ 'is-align-right': ocRecallQueueColSettingsPop.align.value === 'right', 'is-align-up': ocRecallQueueColSettingsPop.vertical.value === 'up' }"
:style="ocRecallQueueColSettingsPop.popStyle.value"
:columns="ocRecallQueueCols.columns.value"
:visible-column-count="ocRecallQueueCols.visibleColumnCount.value"
@toggle="ocRecallQueueCols.setColumnVisible"
@move="ocRecallQueueCols.moveColumn"
@reset="ocRecallQueueCols.resetColumns()"
@confirm="ocRecallQueueCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="ocRecallQueueTableRef"
            v-loading="recallQueue.loading"
            :data="recallQueue.result.rows"
            row-key="recallNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightOcRecallQueue.maxHeight"
            style="width: 100%"
            :empty-text="'暂无待签收召回单'"
            @header-dragend="(width: number, oldWidth: number, column: any) => ocRecallQueueCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="recallNo"
              v-if="isOcRecallQueueColVisible('recallNo')"
              label="召回单号"
              v-bind="ocRecallQueueColBinding('recallNo')"
            >
              <template #header>
                <span class="ulc-th-text">召回单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.recallNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="sourceWarehouse"
              v-if="isOcRecallQueueColVisible('sourceWarehouse')"
              label="来源二级库"
              v-bind="ocRecallQueueColBinding('sourceWarehouse')"
            >
              <template #header>
                <span class="ulc-th-text">来源二级库</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.sourceWarehouses || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="destinationWarehouse"
              v-if="isOcRecallQueueColVisible('destinationWarehouse')"
              label="接收中心库"
              v-bind="ocRecallQueueColBinding('destinationWarehouse')"
            >
              <template #header>
                <span class="ulc-th-text">接收中心库</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.destinationWarehouse }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="quantity"
              v-if="isOcRecallQueueColVisible('quantity')"
              label="待收数量"
              v-bind="ocRecallQueueColBinding('quantity')"
            >
              <template #header>
                <span class="ulc-th-text">待收数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.quantity }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isOcRecallQueueColVisible('createTime')"
              label="登记时间"
              v-bind="ocRecallQueueColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">登记时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatDateTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isOcRecallQueueColVisible('actions')"
              label="操作"
              v-bind="ocRecallQueueColBinding('actions')"
              :fixed="ocRecallQueueActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button :disabled="recallQueue.loading || Boolean(receivingRecallNo)"
                @click="confirmRecallReceipt(row)" class="ulc-action is-success" type="button">
                  <CheckCircle2 :size="14" />确认签收
                </button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无待签收召回单" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="recallQueue.result.page"
            :total-pages="Math.max(1, Math.ceil(recallQueue.result.total / Math.max(recallQueue.result.size, 1)))"
            :total="recallQueue.result.total"
            :size="recallQueue.result.size"
            :loading="recallQueue.loading"
            @update:page="recallQueue.load($event)"
            @update:size="recallQueue.load(1, $event)"
          />
        </template>
      </MdDataTableCard>
    </section>

    </section>

    <section v-if="type !== 'high-value' && type !== 'delivery' && (!isRecallPage || recallTab === 'history')"
      :id="isRecallPage ? 'recall-panel-history' : undefined" :role="isRecallPage ? 'tabpanel' : undefined" :aria-labelledby="isRecallPage ? 'recall-tab-history' : undefined"
      class="hospital-catalog-panel" :class="{ 'consumption-history-card': type === 'consumption', 'finance-detail-card': type === 'settlement', 'shortage-list-panel': type === 'shortage' }">
      <div v-if="type !== 'settlement' && type !== 'red-flush' && type !== 'shortage' && type !== 'consumption' && type !== 'pda' && !isRecallPage" class="section-title">
          <History :size="20" />
          <h3>业务单据</h3>
      </div>
      <div v-if="type === 'settlement'" class="settlement-query">
        <SpdFilterBar
          class="settlement-filter-form"
          role="search"
          aria-label="结算对账查询"
          :fields-per-row="showSettlementMoreFilters ? 7 : 4"
          collapsible
          :expanded="showSettlementMoreFilters"
          :loading="loading"
          @submit="applySettlementFiltersWithGuard"
          @reset="resetSettlementQuery"
          @toggle="(v: boolean) => { showSettlementMoreFilters = v }"
        >
          <label><span>快捷日期</span>
            <el-select v-model="settlementDatePreset" placeholder="请选择快捷日期" clearable @change="applySettlementDatePreset((settlementDatePreset || '') as 'today' | 'week' | 'month' | '')">
              <el-option label="今日" value="today" />
              <el-option label="近 7 天" value="week" />
              <el-option label="本月" value="month" />
            </el-select>
          </label>
          <label><span>申领开始日期</span><el-date-picker v-model="settlementFilters.dateFrom" class="md-input" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择开始日期" clearable :disabled-date="(d: Date) => settlementFilters.dateTo ? localDateInput(d) > settlementFilters.dateTo : false" popper-class="spd-select-popper" @update:model-value="settlementDatePreset = ''" /></label>
          <label><span>申领结束日期</span><el-date-picker v-model="settlementFilters.dateTo" class="md-input" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择结束日期" clearable :disabled-date="(d: Date) => settlementFilters.dateFrom ? localDateInput(d) < settlementFilters.dateFrom : false" popper-class="spd-select-popper" @update:model-value="settlementDatePreset = ''" /></label>
          <label><span>结算货型</span>
            <el-select v-model="settlementFilters.goodsType" popper-class="spd-select-popper" placeholder="全部货型">
              <el-option label="全部货型" value="" />
              <el-option label="高值耗材" value="high_value" />
              <el-option label="定数包" value="quota_package" />
              <el-option label="散货" value="loose" />
              <el-option label="待核对货型" value="unknown" />
            </el-select>
          </label>
          <template v-if="showSettlementMoreFilters">
            <label><span>追溯码</span><input v-model.trim="settlementFilters.traceCode" class="md-input" type="search" placeholder="UDI、唯一码或定数包码" /></label>
            <label><span>科室</span><input v-model.trim="settlementFilters.deptName" class="md-input" type="search" placeholder="输入结算科室名称" /></label>
            <label><span>商品信息</span><input v-model.trim="settlementFilters.productKeyword" class="md-input" type="search" placeholder="编码、名称、规格、厂家或注册证" /></label>
          </template>
          <template #actions>
            <SpdButton :label="showSettlementMoreFilters ? '收起' : '更多'" tone="neutral" @click="showSettlementMoreFilters = !showSettlementMoreFilters">
              <template #icon><ChevronDown :size="16" :class="{ rotated: showSettlementMoreFilters }" /></template>
            </SpdButton>
            <SpdButton label="重置" tone="neutral" @click="resetSettlementQuery">
              <template #icon><RefreshCw :size="16" /></template>
            </SpdButton>
            <SpdButton label="查询" tone="primary" type="submit" :loading="loading" @click="applySettlementFiltersWithGuard">
              <template #icon><Search :size="16" /></template>
            </SpdButton>
          </template>
        </SpdFilterBar>
        <StatusMessage :message="settlementFilterError" tone="error" role="alert" />
      </div>
            <MdDataTableCard v-if="type === 'settlement'" :meta-count="`共 ${totalItems} 条`">
        <template #toolbar>
        <SpdButton label="导出" tone="info" :loading="settlementExporting" :disabled="loading || !totalItems" @click="exportSettlementDetails">
          <template #icon><Download :size="16" /></template>
        </SpdButton>
        <FinanceCreditDialog v-if="canCredit" ref="financeCredit" @changed="loadSettlement()" />
        <div class="ulc-col-settings">
          <SpdButton label="列设置" variant="ghost" ref="ocSettlementColSettingsAnchorRef"
            @click="ocSettlementCols.settingsOpen.value = !ocSettlementCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="ocSettlementCols.settingsOpen.value"
ref="ocSettlementColSettingsPopRef"
:class="{ 'is-align-right': ocSettlementColSettingsPop.align.value === 'right', 'is-align-up': ocSettlementColSettingsPop.vertical.value === 'up' }"
:style="ocSettlementColSettingsPop.popStyle.value"
:columns="ocSettlementCols.columns.value"
:visible-column-count="ocSettlementCols.visibleColumnCount.value"
@toggle="ocSettlementCols.setColumnVisible"
@move="ocSettlementCols.moveColumn"
@reset="ocSettlementCols.resetColumns()"
@confirm="ocSettlementCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <template #meta-extra>
          <div class="settlement-table-summary">
            <span class="md-chip">金额合计 <strong>¥ {{ Number(settlementSummary.totalAmount ?? 0).toFixed(2) }}</strong></span>
            <span v-if="settlementSort" class="md-chip primary">
              排序：{{ settlementSortLabel }} {{ settlementSort.order === 'ascending' ? '升序' : '降序' }}
              <button type="button" aria-label="清除结算排序" @click="setSettlementSort({ order: null })" @keydown.esc.stop.prevent="setSettlementSort({ order: null })">×</button>
            </span>
            <span class="settlement-sort-announcement" aria-live="polite">{{ settlementAnnouncement }}</span>
          </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="ocSettlementTableRef"
            :data="rows"
            :default-sort="settlementSort"
            v-loading="loading"
            border
            stripe
            class="ulc-table is-sticky settlement-sortable-table"
            :max-height="fillHeightOcSettlement.maxHeight"
            style="width: 100%"
            :empty-text="'暂无结算明细'"
            @sort-change="setSettlementSort"
            @header-dragend="(width: number, oldWidth: number, column: any) => ocSettlementCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="settlementNo"
              fixed="left"
              v-if="isOcSettlementColVisible('settlementNo')"
              label="结算单"
              v-bind="ocSettlementColBinding('settlementNo')"
            >
              <template #header>
                <span class="ulc-th-text">结算单</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack" :title="String(row.settlementNo || '-')">
                  <strong>{{ row.settlementNo || '-' }}</strong>
                  <button v-if="canCredit && row.status === 'confirmed' && row.settlementItemId && row.settlementQuantity > 0 && row.settlementAmount > 0"
                    class="ulc-action" type="button" :disabled="!!Number(row.creditInvoiceLinked)"
                    :title="Number(row.creditInvoiceLinked) ? '原结算单已关联发票，不能独立冲销' : undefined"
                    @click.stop="financeCredit?.apply(row)">申请冲销</button>
                  <small v-if="row.billingConflicts" :title="conflictText(row.billingConflicts)">计费差异 {{ conflictText(row.billingConflicts) }}</small>
                  <button v-if="row.billingConflicts && row.status === 'pending_confirm' && auth.canWrite('settlement-reconciliation')" class="ulc-action" type="button" @click.stop="reviewConflict(Number(row.settlementItemId),Number(row.conflictVersion),row.billingConflicts)">复核差异</button>
                  <span class="settlement-cell-meta">ID：{{ row.settlementId || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="settlementOwner"
              v-if="isOcSettlementColVisible('settlementOwner')"
              label="结算归属"
              v-bind="ocSettlementColBinding('settlementOwner')"
            >
              <template #header>
                <span class="ulc-th-text">结算归属</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack">
                  <strong :title="String(row.settlementDept || '-')">{{ row.settlementDept || '-' }}</strong>
                  <span class="settlement-cell-meta" :title="String(row.settlementWarehouse || '-')">库房：{{ row.settlementWarehouse || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="requisitionType"
              v-if="isOcSettlementColVisible('requisitionType')"
              label="申领类型"
              v-bind="ocSettlementColBinding('requisitionType')"
            >
              <template #header>
                <span class="ulc-th-text">申领类型</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.requisitionTypeLabel || row.requisitionType || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="productInfo"
              v-if="isOcSettlementColVisible('productInfo')"
              label="商品信息"
              v-bind="ocSettlementColBinding('productInfo')"
            >
              <template #header>
                <span class="ulc-th-text">商品信息</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack">
                  <strong :title="String(row.productName || '-')">{{ row.productName || '-' }}</strong>
                  <span class="settlement-cell-meta" :title="String(row.productCode || '-')">编码：{{ row.productCode || '-' }}</span>
                  <span class="settlement-cell-meta" :title="String(row.genericName || '-')">通用名：{{ row.genericName || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="specUnit"
              v-if="isOcSettlementColVisible('specUnit')"
              label="规格 / 单位"
              v-bind="ocSettlementColBinding('specUnit')"
            >
              <template #header>
                <span class="ulc-th-text">规格 / 单位</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack">
                  <span :title="String(row.specModel || '-')">{{ row.specModel || '-' }}</span>
                  <span class="settlement-cell-meta">单位：{{ row.unit || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="manufacturer"
              v-if="isOcSettlementColVisible('manufacturer')"
              label="厂家 / 注册证"
              v-bind="ocSettlementColBinding('manufacturer')"
            >
              <template #header>
                <span class="ulc-th-text">厂家 / 注册证</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack">
                  <strong :title="String(row.manufacturerName || '-')">{{ row.manufacturerName || '-' }}</strong>
                  <span class="settlement-cell-meta" :title="String(row.registrationNo || '-')">注册证：{{ row.registrationNo || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="settlementCampus" label="结算归属院区"
              v-if="isOcSettlementColVisible('settlementCampus')" v-bind="ocSettlementColBinding('settlementCampus')"
            >
              <template #default="{ row }">{{ row.settlementCampus || '未归属' }}</template>
            </el-table-column>
            <el-table-column
              column-key="supplierName"
              v-if="isOcSettlementColVisible('supplierName')"
              label="结算供应商"
              v-bind="ocSettlementColBinding('supplierName')"
            >
              <template #header>
                <span class="ulc-th-text">结算供应商</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.settlementSupplier || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="goodsType"
              v-if="isOcSettlementColVisible('goodsType')"
              label="货型"
              v-bind="ocSettlementColBinding('goodsType')"
            >
              <template #header>
                <span class="ulc-th-text">货型</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :label="settlementGoodsLabel(row.goodsType)"
                  :tone="row.goodsType === 'high_value' ? 'warning' : row.goodsType === 'quota_package' ? 'info' : row.goodsType === 'loose' ? 'neutral' : 'danger'" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="basePrice"
              v-if="isOcSettlementColVisible('basePrice')"
              label="基本单价"
              v-bind="ocSettlementColBinding('basePrice')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">基本单价</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.unitPrice ?? '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="baseQty"
              v-if="isOcSettlementColVisible('baseQty')"
              label="基本数量"
              v-bind="ocSettlementColBinding('baseQty')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">基本数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.settlementQuantity ?? '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="packageCount"
              v-if="isOcSettlementColVisible('packageCount')"
              label="包数（去重）"
              v-bind="ocSettlementColBinding('packageCount')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">包数（去重）</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number"><div v-if="row.goodsType === 'quota_package'" class="ulc-cell-stack settlement-cell-stack">
                  <strong>{{ row.packageCount ?? 0 }} 包</strong>
                  <span class="settlement-cell-meta" :title="`本行包内基本数量 ${row.packageBaseQuantity}，每包 ${row.packageQuantity} ${row.unit}`">{{ row.packageBaseQuantity }} / {{ row.packageQuantity }} {{ row.unit }}</span>
                </div>
                <span v-else>0</span></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="looseQty"
              v-if="isOcSettlementColVisible('looseQty')"
              label="散货数量"
              v-bind="ocSettlementColBinding('looseQty')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">散货数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.looseQuantity ?? 0 }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="highValueQty"
              v-if="isOcSettlementColVisible('highValueQty')"
              label="高值数量"
              v-bind="ocSettlementColBinding('highValueQty')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">高值数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.highValueQuantity ?? 0 }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="amount"
              v-if="isOcSettlementColVisible('amount')"
              label="金额"
              v-bind="ocSettlementColBinding('amount')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number"><div class="ulc-cell-stack settlement-cell-stack">
                  <strong :title="String(row.settlementAmount ?? '-')">{{ row.settlementAmount ?? '-' }}</strong>
                  <span v-if="row.goodsType === 'quota_package'" class="settlement-cell-meta" :title="`整包金额：${row.packageAmount ?? '-'}`">整包金额：{{ row.packageAmount ?? '-' }}</span>
                </div></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="medicalInsurance"
              v-if="isOcSettlementColVisible('medicalInsurance')"
              label="带量 / 医保"
              v-bind="ocSettlementColBinding('medicalInsurance')"
            >
              <template #header>
                <span class="ulc-th-text">带量 / 医保</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack settlement-policy-list">
                  <span><b>带量</b>{{ row.volumeBased || '-' }}<small>{{ row.volumeBasedType || '-' }}</small></span>
                  <span><b>医保</b>{{ row.medicalInsurancePayment || '-' }}<small>{{ row.medicalInsurancePaymentType || '-' }}</small></span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="traceCode"
              v-if="isOcSettlementColVisible('traceCode')"
              label="追溯码"
              v-bind="ocSettlementColBinding('traceCode')"
            >
              <template #header>
                <span class="ulc-th-text">追溯码</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack settlement-code-list">
                  <span :title="String(row.uid || '-')"><b>UID</b>{{ row.uid || '-' }}</span>
                  <span :title="String(row.uniqueCode || '-')"><b>唯一码</b>{{ row.uniqueCode || '-' }}</span>
                  <span :title="String(row.quotaPackageCode || '-')"><b>定数包</b>{{ row.quotaPackageCode || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="patientDept"
              v-if="isOcSettlementColVisible('patientDept')"
              label="患者 / 财务科室"
              v-bind="ocSettlementColBinding('patientDept')"
            >
              <template #header>
                <span class="ulc-th-text">患者 / 财务科室</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack">
                  <strong :title="String(row.patientName || '-')">患者：{{ row.patientName || '-' }}</strong>
                  <span class="settlement-cell-meta" :title="String(row.financeDepartment || '-')">财务科室：{{ row.financeDepartment || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="settlementInfo"
              v-if="isOcSettlementColVisible('settlementInfo')"
              label="结算信息"
              v-bind="ocSettlementColBinding('settlementInfo')"
            >
              <template #header>
                <span class="ulc-th-text">结算信息</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack settlement-cell-stack">
                  <strong>{{ row.settlementOperator || '-' }}</strong>
                  <span class="settlement-cell-meta">申领：{{ formatDateTime(row.requisitionTime) }}</span>
                  <span class="settlement-cell-meta">结算：{{ row.settlementTime || '-' }}</span>
                  <span class="settlement-cell-meta">创建：{{ row.createTime || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isOcSettlementColVisible('status')"
              label="状态"
              v-bind="ocSettlementColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip
                  :tone="row.status === 'pending_confirm' ? 'warning' : 'success'"
                  :label="formatStatusText(row.status)"
                />
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无结算明细" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="currentPage"
            :total-pages="Math.max(1, Math.ceil(totalItems / Math.max(pageSize, 1)))"
            :total="totalItems"
            :size="pageSize"
            :loading="loading"
            @update:page="changePage"
            @update:size="changePageSize"
          />
        </template>
      </MdDataTableCard>
      <div v-else-if="type === 'red-flush'" class="table-scroll">
        <div class="settlement-query">
          <SpdFilterBar class="settlement-filter-form red-flush-filter-form" role="search" aria-label="红冲记录查询" :fields-per-row="2" @submit="applyRedFlushFilters" @reset="resetRedFlushFilters">
            <label><span>科室</span>
              <el-select v-model="redFlushFilters.deptCode" aria-label="科室" popper-class="spd-select-popper" placeholder="全部授权科室" @change="redFlushFilters.warehouseId = ''">
                <el-option label="全部授权科室" value="" />
                <el-option v-for="dept in redFlushOptions.departments" :key="dept.deptCode" :label="dept.deptName" :value="dept.deptCode" />
              </el-select>
            </label>
            <label><span>库房</span>
              <el-select v-model="redFlushFilters.warehouseId" aria-label="库房" popper-class="spd-select-popper" :disabled="!redFlushFilters.deptCode || !redFlushWarehouses.length" :placeholder="!redFlushFilters.deptCode ? '请先选择科室' : redFlushWarehouses.length ? '该科室全部库房' : '该科室暂无关联库房'">
                <el-option :label="!redFlushFilters.deptCode ? '请先选择科室' : redFlushWarehouses.length ? '该科室全部库房' : '该科室暂无关联库房'" value="" />
                <el-option v-for="warehouse in redFlushWarehouses" :key="warehouse.warehouseId" :label="warehouse.warehouseName" :value="String(warehouse.warehouseId)" />
              </el-select>
            </label>
          </SpdFilterBar>
          <StatusMessage :message="redFlushError" tone="error" role="alert" />
        </div>
              <MdDataTableCard :meta-count="`共 ${totalItems} 条`">
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" variant="ghost" ref="ocRedFlushColSettingsAnchorRef"
            @click="ocRedFlushCols.settingsOpen.value = !ocRedFlushCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="ocRedFlushCols.settingsOpen.value"
ref="ocRedFlushColSettingsPopRef"
:class="{ 'is-align-right': ocRedFlushColSettingsPop.align.value === 'right', 'is-align-up': ocRedFlushColSettingsPop.vertical.value === 'up' }"
:style="ocRedFlushColSettingsPop.popStyle.value"
:columns="ocRedFlushCols.columns.value"
:visible-column-count="ocRedFlushCols.visibleColumnCount.value"
@toggle="ocRedFlushCols.setColumnVisible"
@move="ocRedFlushCols.moveColumn"
@reset="ocRedFlushCols.resetColumns()"
@confirm="ocRedFlushCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="ocRedFlushTableRef"
            :data="rows"
            row-key="bizNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightOcRedFlush.maxHeight"
            style="width: 100%"
            :empty-text="'暂无红冲记录'"
            @header-dragend="(width: number, oldWidth: number, column: any) => ocRedFlushCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="bizNo"
              v-if="isOcRedFlushColVisible('bizNo')"
              label="红冲单号"
              v-bind="ocRedFlushColBinding('bizNo')"
            >
              <template #header>
                <span class="ulc-th-text">红冲单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.bizNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="sourceNo"
              v-if="isOcRedFlushColVisible('sourceNo')"
              label="原消耗单号"
              v-bind="ocRedFlushColBinding('sourceNo')"
            >
              <template #header>
                <span class="ulc-th-text">原消耗单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.sourceNo || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="deptName"
              v-if="isOcRedFlushColVisible('deptName')"
              label="科室"
              v-bind="ocRedFlushColBinding('deptName')"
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
              v-if="isOcRedFlushColVisible('warehouseName')"
              label="库房"
              v-bind="ocRedFlushColBinding('warehouseName')"
            >
              <template #header>
                <span class="ulc-th-text">库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.warehouseName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="flushType"
              v-if="isOcRedFlushColVisible('flushType')"
              label="红冲类型"
              v-bind="ocRedFlushColBinding('flushType')"
            >
              <template #header>
                <span class="ulc-th-text">红冲类型</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.flushType === 'tertiary_loose_return' ? '三级库退回散货' : row.flushType === 'reverse_consumption' ? '反消耗' : formatBusinessText(row.flushType) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isOcRedFlushColVisible('status')"
              label="状态"
              v-bind="ocRedFlushColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.flushType === 'reverse_consumption' && row.status === 'approved' ? '已冲销' : formatStatusText(row.status) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isOcRedFlushColVisible('createTime')"
              label="红冲时间"
              v-bind="ocRedFlushColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">红冲时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatDateTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="remark"
              v-if="isOcRedFlushColVisible('remark')"
              label="备注"
              v-bind="ocRedFlushColBinding('remark')"
            >
              <template #header>
                <span class="ulc-th-text">备注</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.remark === 'reverse consumption red flush' ? '反消耗红冲' : row.remark || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="isOcRedFlushColVisible('actions')" column-key="actions" label="操作"
              v-bind="ocRedFlushColBinding('actions')">
              <template #default="{ row }">
                <button class="ulc-action is-info" type="button" @click="openRedFlushDetail(row)">
                  <Eye :size="14" />查看明细
                </button>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无红冲记录" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="currentPage"
            :total-pages="Math.max(1, Math.ceil(totalItems / Math.max(pageSize, 1)))"
            :total="totalItems"
            :size="pageSize"
            :loading="loading"
            @update:page="changePage"
            @update:size="changePageSize"
          />
        </template>
      </MdDataTableCard>
      </div>
      <template v-else-if="isRecallPage">
        <div class="settlement-query">
          <SpdFilterBar class="settlement-filter-form recall-history-filter" role="search" aria-label="召回与隔离记录查询" :fields-per-row="showRecallMoreFilters ? 5 : 3" collapsible :expanded="showRecallMoreFilters" :loading="loading" @submit="applyRecallHistoryFilters" @reset="resetRecallHistoryFilters" @toggle="(v: boolean) => { showRecallMoreFilters = v }">
            <label><span>开始日期</span><el-date-picker v-model="recallHistoryFilters.dateFrom" type="date" class="md-input" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择开始日期" clearable :disabled-date="(d: Date) => recallHistoryFilters.dateTo ? localDateInput(d) > recallHistoryFilters.dateTo : false" popper-class="spd-select-popper" /></label>
            <label><span>结束日期</span><el-date-picker v-model="recallHistoryFilters.dateTo" type="date" class="md-input" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择结束日期" clearable :disabled-date="(d: Date) => recallHistoryFilters.dateFrom ? localDateInput(d) < recallHistoryFilters.dateFrom : false" popper-class="spd-select-popper" /></label>
            <label><span>商品名称</span><input v-model.trim="recallHistoryFilters.productName" type="search" class="md-input" placeholder="耗材名称" /></label>
            <template v-if="showRecallMoreFilters">
            <label><span>商品编码</span><input v-model.trim="recallHistoryFilters.productCode" type="search" class="md-input" placeholder="医院目录编码" /></label>
            <label><span>来源科室</span><input v-model.trim="recallHistoryFilters.deptName" type="search" class="md-input" placeholder="来源科室名称" /></label>
            </template>
          </SpdFilterBar>
          <p v-if="recallHistoryError" class="recall-inline-error" role="alert">{{ recallHistoryError }}</p>
        </div>
                <MdDataTableCard>
          <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" variant="ghost" ref="ocRecallHistoryColSettingsAnchorRef"
              @click="ocRecallHistoryCols.settingsOpen.value = !ocRecallHistoryCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="ocRecallHistoryCols.settingsOpen.value"
ref="ocRecallHistoryColSettingsPopRef"
:class="{ 'is-align-right': ocRecallHistoryColSettingsPop.align.value === 'right', 'is-align-up': ocRecallHistoryColSettingsPop.vertical.value === 'up' }"
:style="ocRecallHistoryColSettingsPop.popStyle.value"
:columns="ocRecallHistoryCols.columns.value"
:visible-column-count="ocRecallHistoryCols.visibleColumnCount.value"
@toggle="ocRecallHistoryCols.setColumnVisible"
@move="ocRecallHistoryCols.moveColumn"
@reset="ocRecallHistoryCols.resetColumns()"
@confirm="ocRecallHistoryCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <template #meta-extra>
            <span v-for="item in recallPageSummary" :key="item.label" class="md-chip">{{ item.label }} <strong>{{ item.value }}</strong></span>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="ocRecallHistoryTableRef"
              :data="rows"
              row-key="bizNo"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightOcRecallHistory.maxHeight"
              style="width: 100%"
              v-loading="loading"
              :empty-text="'暂无召回与隔离记录'"
              @row-click="(row: Record<string, unknown>) => openRecallDetail(row)"
              @header-dragend="(width: number, oldWidth: number, column: any) => ocRecallHistoryCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="bizNo"
                v-if="isOcRecallHistoryColVisible('bizNo')"
                label="单据号"
                v-bind="ocRecallHistoryColBinding('bizNo')"
              >
                <template #header>
                  <span class="ulc-th-text">单据号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.bizNo }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="businessType"
                v-if="isOcRecallHistoryColVisible('businessType')"
                label="类型"
                v-bind="ocRecallHistoryColBinding('businessType')"
              >
                <template #header>
                  <span class="ulc-th-text">类型</span>
                </template>
                <template #default="{ row }">
                  <SpdStatusChip size="sm" :tone="row.businessType === 'isolate' ? 'warning' : 'danger'" :label="row.businessType === 'isolate' ? (row.freezeKind === 'management' ? '管理冻结' : '质量冻结') : '产品召回'" />
                </template>
              </el-table-column>
              <el-table-column
                column-key="productCode"
                v-if="isOcRecallHistoryColVisible('productCode')"
                label="商品编码"
                v-bind="ocRecallHistoryColBinding('productCode')"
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
                v-if="isOcRecallHistoryColVisible('productName')"
                label="商品名称"
                v-bind="ocRecallHistoryColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="sourceDept"
                v-if="isOcRecallHistoryColVisible('sourceDept')"
                label="来源科室"
                v-bind="ocRecallHistoryColBinding('sourceDept')"
              >
                <template #header>
                  <span class="ulc-th-text">来源科室</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.sourceDepartments || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="recordWarehouse"
                v-if="isOcRecallHistoryColVisible('recordWarehouse')"
                label="记录库房"
                v-bind="ocRecallHistoryColBinding('recordWarehouse')"
              >
                <template #header>
                  <span class="ulc-th-text">记录库房</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.warehouseName || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="quantity"
                v-if="isOcRecallHistoryColVisible('quantity')"
                label="数量"
                v-bind="ocRecallHistoryColBinding('quantity')"
              >
                <template #header>
                  <span class="ulc-th-text">数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.quantity }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="status"
                v-if="isOcRecallHistoryColVisible('status')"
                label="状态"
                v-bind="ocRecallHistoryColBinding('status')"
              >
                <template #header>
                  <span class="ulc-th-text">状态</span>
                </template>
                <template #default="{ row }">
                  <SpdStatusChip size="sm" dot :tone="row.status === 'isolated' ? 'warning' : 'neutral'" :label="formatStatusText(row.status)" />
                </template>
              </el-table-column>
              <el-table-column
                column-key="createTime"
                v-if="isOcRecallHistoryColVisible('createTime')"
                label="登记时间"
                v-bind="ocRecallHistoryColBinding('createTime')"
              >
                <template #header>
                  <span class="ulc-th-text">登记时间</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ formatDateTime(row.createTime) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="receivedTime"
                v-if="isOcRecallHistoryColVisible('receivedTime')"
                label="签收时间"
                v-bind="ocRecallHistoryColBinding('receivedTime')"
              >
                <template #header>
                  <span class="ulc-th-text">签收时间</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.receivedTime ? formatDateTime(row.receivedTime) : '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column column-key="actions" label="操作" width="160">
                <template #default="{ row }">
                  <button v-if="row.freezeKind === 'management' && row.status === 'isolated' && auth.canWrite('recall-isolation')" class="ulc-action" type="button" @click.stop="reviewFreeze(row.bizNo, !!row.releaseApplicant)">{{ row.releaseApplicant ? '审批解除' : '申请解除' }}</button>
                  <button class="ulc-action is-info" type="button" @click.stop="openRecallDetail(row)">
                    <Eye :size="14" />详情
                  </button>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无召回与隔离记录" />
              </template>
            </el-table>
          </div>
          <template #pagination>
            <MdPagination
              :page="currentPage"
              :total-pages="Math.max(1, Math.ceil(totalItems / Math.max(pageSize, 1)))"
              :total="totalItems"
              :size="pageSize"
              :loading="loading"
              @update:page="changePage"
              @update:size="changePageSize"
            />
          </template>
        </MdDataTableCard>
      </template>
      <div v-else>
        <MdDataTableCard>
          <template #toolbar>
            <SpdButton v-if="type === 'pda'" label="离线补传" tone="primary" disabled title="离线补传暂未开放">
              <template #icon><Smartphone :size="16" /></template>
            </SpdButton>
            <div v-if="type === 'shortage'" class="replenishment-list-meta">
              <span class="replenishment-query-scope">
                {{ [appliedReplenishmentFilters.deptName, appliedReplenishmentFilters.warehouseName].filter(Boolean).join(' · ') || '全院' }}
                · {{ appliedReplenishmentFilters.periodDays ? `周期 ${appliedReplenishmentFilters.periodDays} 天` : '全部周期' }}
              </span>
              <SpdButton v-if="canAnalyzeShortage" label="智能补货分析" tone="primary"
                :disabled="analysisLoading || loading" @click="openSmartAnalysis">
                <template #icon><Sparkles :size="16" /></template>
              </SpdButton>
            </div>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" variant="ghost" ref="ocClosureDocColSettingsAnchorRef"
                @click="ocClosureDocCols.settingsOpen.value = !ocClosureDocCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
              <SpdColumnSettings
v-if="ocClosureDocCols.settingsOpen.value"
ref="ocClosureDocColSettingsPopRef"
:class="{ 'is-align-right': ocClosureDocColSettingsPop.align.value === 'right', 'is-align-up': ocClosureDocColSettingsPop.vertical.value === 'up' }"
:style="ocClosureDocColSettingsPop.popStyle.value"
:columns="ocClosureDocCols.columns.value"
:visible-column-count="ocClosureDocCols.visibleColumnCount.value"
@toggle="ocClosureDocCols.setColumnVisible"
@move="ocClosureDocCols.moveColumn"
@reset="ocClosureDocCols.resetColumns()"
@confirm="ocClosureDocCols.settingsOpen.value = false"
          />
            </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="ocClosureDocTableRef"
              v-loading="loading"
              :data="rows"
              :row-key="(row: Record<string, unknown>) => row.consumptionItemId == null ? String(row.bizNo) : String(row.consumptionItemId)"
              border
              stripe
              class="ulc-table is-sticky"
              :height="type === 'consumption' ? fillHeightOcClosureDoc.maxHeight : undefined"
              :max-height="type === 'consumption' ? undefined : fillHeightOcClosureDoc.maxHeight"
              style="width: 100%"
              :empty-text="type === 'consumption' ? '暂无消耗记录' : '暂无业务单据'"
              @header-dragend="(width: number, oldWidth: number, column: any) => ocClosureDocCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="bizNo"
                v-if="isOcClosureDocColVisible('bizNo')"
                :label="type === 'consumption' ? '消耗单号' : '单据号'"
                v-bind="ocClosureDocColBinding('bizNo')"
              >
                <template #header>
                  <span class="ulc-th-text">{{ type === 'consumption' ? '消耗单号' : '单据号' }}</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text" :class="{ 'replenishment-document-no': type === 'shortage' }">{{ row.bizNo }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="requisitionType"
                v-if="type === 'consumption' && isOcClosureDocColVisible('requisitionType')"
                label="申领类型"
                v-bind="ocClosureDocColBinding('requisitionType')"
              >
                <template #header>
                  <span class="ulc-th-text">申领类型</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.requisitionTypeLabel || row.requisitionType || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="deptWarehouse"
                v-if="isOcClosureDocColVisible('deptWarehouse')"
                :label="type === 'consumption' || type === 'shortage' ? '科室' : '来源/科室'"
                v-bind="ocClosureDocColBinding('deptWarehouse')"
              >
                <template #header>
                  <span class="ulc-th-text">{{ type === 'consumption' || type === 'shortage' ? '科室' : '来源/科室' }}</span>
                </template>
                <template #default="{ row }">
                  <template v-if="type === 'consumption'">{{ row.deptName || '—' }}</template>
                  <template v-else>{{ row.deptName || row.sourceNo || row.supplierName || row.deviceNo || formatBusinessText(row.eventType) }}</template>
                </template>
              </el-table-column>
              <el-table-column v-if="type === 'consumption'" column-key="warehouseName" label="库房" min-width="105">
                <template #default="{ row }">{{ row.warehouseName || '—' }}</template>
              </el-table-column>
              <el-table-column
                column-key="productCode"
                v-if="isOcClosureDocColVisible('productCode')"
                label="商品编码"
                v-bind="ocClosureDocColBinding('productCode')"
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
                v-if="isOcClosureDocColVisible('productName')"
                label="商品名称"
                v-bind="ocClosureDocColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <template v-if="type === 'consumption'"><strong>{{ row.productName || '-' }}</strong></template>
                  <template v-else>{{ row.productName || row.period || formatBusinessText(row.operationType) }}</template>
                </template>
              </el-table-column>
              <el-table-column
                column-key="quantity"
                v-if="isOcClosureDocColVisible('quantity')"
                :label="type === 'shortage' ? '补货数量' : type === 'consumption' ? '数量' : '数量/金额'"
                v-bind="ocClosureDocColBinding('quantity')"
                :align="type === 'consumption' ? 'right' : undefined"
              >
                <template #header>
                  <span class="ulc-th-text">{{ type === 'shortage' ? '补货数量' : type === 'consumption' ? '数量' : '数量/金额' }}</span>
                </template>
                <template #default="{ row }">
                  <template v-if="type === 'shortage'">
                    <span class="ulc-cell-stack replenishment-quantity">
                      <strong>{{ row.quantity ?? '—' }}</strong>
                      <span class="replenishment-quantity-note"
                        :title="`周期 ${row.periodDays ?? '—'} 天 · 建议 ${row.formulaReplenishQty ?? '—'}${Number(row.manualAdjusted) === 1 ? ' · 人工调整' : ''}`"
                      >周期 {{ row.periodDays ?? '—' }} 天 · 建议 {{ row.formulaReplenishQty ?? '—' }}{{ Number(row.manualAdjusted) === 1 ? ' · 人工调整' : '' }}</span>
                    </span>
                  </template>
                  <template v-else-if="type === 'consumption'"><span class="oc-numeric">{{ row.quantity ?? '—' }}</span></template>
                  <template v-else>{{ row.quantity || row.amount || '-' }}</template>
                </template>
              </el-table-column>
              <el-table-column v-if="type === 'consumption'" column-key="costAmount" label="成本金额" min-width="110" align="right">
                <template #default="{ row }"><span class="oc-numeric">{{ row.amount == null ? '—' : '¥ ' + Number(row.amount).toFixed(2) }}</span></template>
              </el-table-column>
              <el-table-column
                column-key="status"
                v-if="isOcClosureDocColVisible('status')"
                label="状态"
                v-bind="ocClosureDocColBinding('status')"
              >
                <template #header>
                  <span class="ulc-th-text">状态</span>
                </template>
                <template #default="{ row }">
                  <SpdStatusChip
                    :tone="type === 'consumption'
                      ? (row.status === 'confirmed'
                          ? 'success'
                          : ['reversed', 'red_flushed'].includes(String(row.status)) ? 'neutral' : 'warning')
                      : type === 'shortage'
                        ? (['completed', 'done', 'finished', 'replenished'].includes(String(row.status)) ? 'success' : ['cancelled', 'canceled', 'closed'].includes(String(row.status)) ? 'neutral' : 'warning')
                        : 'warning'"
                    :label="formatStatusText(row.status)" :dot="type === 'consumption' || type === 'shortage'"
                    :title="type === 'shortage' && formatStatusText(row.status) === '未知状态' ? (row.status ? `原始状态：${row.status}` : '单据未返回状态') : undefined"
                  />
                </template>
              </el-table-column>
              <el-table-column
                column-key="createTime"
                v-if="isOcClosureDocColVisible('createTime')"
                :label="type === 'shortage' ? '创建时间' : '时间'"
                v-bind="ocClosureDocColBinding('createTime')"
              >
                <template #header>
                  <span class="ulc-th-text">{{ type === 'shortage' ? '创建时间' : '时间' }}</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="actions"
                v-if="isOcClosureDocColVisible('actions')"
                label="操作"
                v-bind="ocClosureDocColBinding('actions')"
                :fixed="ocClosureDocActionFixed"
                align="center"
              >
                <template #header>
                  <span class="ulc-th-text">操作</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-actions">
                    <template v-if="type === 'consumption' && row.tertiaryReturnable != null && auth.hasPermission('reverse-consumption:write')">
                      <button class="ulc-action is-warning" type="button" @click="openLooseReturn(row)"
                        :disabled="loading || reversingConsumption || !canReturnLoose(row)">退回二级库</button>
                      <span>已退 {{ row.returnedLooseQty ?? 0 }} · 可退 {{ row.tertiaryReturnable }}</span>
                    </template>
                    <span v-else-if="type === 'consumption' && row.reverseBlockedReason && auth.hasPermission('reverse-consumption:write')">{{ row.reverseBlockedReason }}</span>
                    <button v-else-if="type === 'consumption' && row.status === 'confirmed' && auth.hasPermission('reverse-consumption:write')"
                      class="ulc-action is-danger" type="button" :disabled="reversingConsumption" @click="confirmConsumptionReversal(row)">
                      <RotateCcw :size="15" />
                      反消耗
                    </button>
                    <button v-if="type === 'requisition' && row.status === 'pending_approval'" class="ulc-action is-success" type="button" @click="runAction('approveRequisition', row)">
                      <CheckCircle2 :size="15" />审批
                    </button>
                    <button v-if="type === 'requisition' && row.status === 'pending_approval'" class="ulc-action is-danger" type="button" @click="runAction('rejectRequisition', row)">
                      <Ban :size="15" />驳回
                    </button>
                    <button v-if="type === 'shortage' && row.status === 'pending_confirm' && canGenerateShortage" class="ulc-action is-info" type="button" @click="confirmReplenishment(String(row.bizNo))">确认补货</button>
                    <button v-if="type === 'shortage'" class="ulc-action is-info" type="button" @click="replenishmentDetail = row"><Eye :size="14" />查看联动</button>
                    <span v-else-if="type !== 'consumption'">已联动</span>
                  </div>
                </template>
              </el-table-column>
              <template #empty>
                <div v-if="type === 'pda' && !loading" class="oc-pda-empty">
                  <Smartphone :size="34" aria-hidden="true" />
                  <strong>离线补传暂未开放</strong>
                  <small>当前版本不会重放 PDA 离线请求，请在网络可用时直接办理业务。</small>
                </div>
                <div v-else-if="type === 'shortage'" class="replenishment-task-empty">
                  <span>{{ loading ? '正在查询补货任务…' : '暂无符合条件的补货任务' }}</span>
                  <SpdButton v-if="!loading && (appliedReplenishmentFilters.deptName || appliedReplenishmentFilters.warehouseName || appliedReplenishmentFilters.periodDays)"
                    label="清除筛选" tone="neutral" @click="resetFilterBarFilters" />
                </div>
                <MdEmptyState v-else text="暂无业务单据" />
              </template>
            </el-table>
          </div>
          <template v-if="type === 'shortage' || type === 'consumption' || type === 'pda'" #pagination>
            <MdPagination
              :page="currentPage"
              :total-pages="Math.max(1, Math.ceil(totalItems / Math.max(pageSize, 1)))"
              :total="totalItems"
              :size="pageSize"
              :loading="loading"
              @update:page="changePage"
              @update:size="changePageSize"
            />
          </template>
        </MdDataTableCard>
      </div>
      <div v-if="(type !== 'shortage' && type !== 'consumption' && type !== 'pda' && type !== 'settlement' && type !== 'red-flush') && !isRecallPage" class="oc-closure-pagination">
        <MdPagination
          :page="currentPage"
          :total-pages="Math.max(1, Math.ceil(totalItems / Math.max(pageSize, 1)))"
          :total="totalItems"
          :size="pageSize"
          :loading="loading"
          @update:page="changePage"
          @update:size="changePageSize"
        />
      </div>
    </section>

    <BaseModal :open="!!looseReturn" title="退回二级库" width="500px" :loading="reversingConsumption"
      :close-on-overlay="false" @close="!reversingConsumption && (looseReturn = null)">
      <template #body>
        <div v-if="looseReturn" class="loose-return-form">
          <div>原消耗单 {{ looseReturn.bizNo }} · {{ looseReturn.productName || looseReturn.productCode }}</div>
          <div>原定数包码 {{ looseReturn.originLabelNo }}</div>
          <div>按散货退回，原包码仅用于追溯。冲减对应科室消耗，保留原结算。</div>
          <div>已退 {{ looseReturn.returnedLooseQty ?? 0 }} · 可退 {{ looseReturn.tertiaryReturnable }}</div>
          <label>退回数量
            <input type="number" class="md-input" v-model.number="looseReturnQty" aria-label="退回数量"
              min="1" step="1" :max="Number(looseReturn.tertiaryReturnable)"
              :disabled="reversingConsumption" placeholder="请输入正整数" @input="looseReturnError = ''" />
          </label>
          <StatusMessage v-if="looseReturnError" :message="looseReturnError" tone="error" role="alert" />
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="reversingConsumption" @click="looseReturn = null" />
        <SpdButton label="确认退回" tone="primary" :loading="reversingConsumption" :disabled="loading" @click="confirmLooseReturn" />
      </template>
    </BaseModal>

    <BaseModal :open="recallDetailOpen" title="召回与隔离明细" width="860px" @close="recallDetailOpen = false">
      <template #body>
        <div v-if="recallDetailRow" class="recall-detail-sections">
          <section class="recall-detail-section">
            <h4 class="recall-detail-section-title">单据信息</h4>
            <dl class="recall-detail-grid recall-detail-cards">
              <div><dt>单据号</dt><dd class="recall-mono">{{ recallDetailRow.bizNo || '—' }}</dd></div>
              <div><dt>类型</dt><dd><SpdStatusChip size="sm" :tone="recallDetailRow.businessType === 'isolate' ? 'warning' : 'danger'" :label="recallDetailRow.businessType === 'isolate' ? '库存隔离' : '产品召回'" /></dd></div>
              <div><dt>状态</dt><dd><SpdStatusChip size="sm" dot :tone="recallDetailRow.status === 'isolated' ? 'warning' : 'neutral'" :label="formatStatusText(recallDetailRow.status)" /></dd></div>
              <div><dt>登记时间</dt><dd>{{ recallDetailRow.createTime ? formatDateTime(recallDetailRow.createTime) : '—' }}</dd></div>
              <div><dt>签收时间</dt><dd>{{ recallDetailRow.receivedTime ? formatDateTime(recallDetailRow.receivedTime) : '—' }}</dd></div>
            </dl>
          </section>
          <section class="recall-detail-section">
            <h4 class="recall-detail-section-title">商品与来源</h4>
            <dl class="recall-detail-grid recall-detail-cards">
              <div><dt>商品</dt><dd>{{ recallDetailRow.productName || '—' }}<small>{{ recallDetailRow.productCode || '—' }}</small></dd></div>
              <div><dt>数量</dt><dd class="recall-strong">{{ recallDetailRow.quantity ?? '—' }}</dd></div>
              <div><dt>来源科室</dt><dd>{{ recallDetailRow.sourceDepartments || '—' }}</dd></div>
              <div><dt>记录库房</dt><dd>{{ recallDetailRow.warehouseName || '—' }}</dd></div>
              <div class="recall-detail-wide"><dt>原因</dt><dd>{{ recallDetailRow.reason || '—' }}</dd></div>
            </dl>
          </section>
        </div>
        <MdEmptyState v-else text="暂无明细" />
      </template>
      <template #footer><SpdButton label="关闭" tone="primary" @click="recallDetailOpen = false" /></template>
    </BaseModal>
    <HighValueOperationsPanel v-if="type === 'high-value'" />

    <BaseModal :open="Boolean(replenishmentDetail)" title="补货任务联动" width="620px" @close="replenishmentDetail = null">
      <template #body>
      <dl v-if="replenishmentDetail" class="recall-detail-grid replenishment-detail-grid">
        <div><dt>任务单号</dt><dd>{{ replenishmentDetail.bizNo || '—' }}</dd></div>
        <div><dt>科室</dt><dd>{{ replenishmentDetail.deptName || '—' }}</dd></div>
        <div><dt>库房</dt><dd>{{ replenishmentDetail.warehouseName || '—' }}</dd></div>
        <div class="replenishment-detail-wide"><dt>商品</dt><dd>{{ replenishmentDetail.productName || '—' }}（{{ replenishmentDetail.productCode || '—' }}）</dd></div>
        <div><dt>补货周期</dt><dd>{{ replenishmentDetail.periodDays == null ? '—' : `${replenishmentDetail.periodDays} 天` }}</dd></div>
        <div><dt>状态</dt><dd><SpdStatusChip tone="warning" dot :label="formatStatusText(replenishmentDetail.status)" /></dd></div>
        <div><dt>周期出库量</dt><dd>{{ replenishmentDetail.periodIssueQty ?? '—' }}</dd></div>
        <div><dt>分析时库存</dt><dd>{{ replenishmentDetail.currentQty ?? '—' }}</dd></div>
        <div><dt>建议补货</dt><dd>{{ replenishmentDetail.formulaReplenishQty ?? '—' }}</dd></div>
        <div class="replenishment-detail-quantity"><dt>任务数量</dt><dd>{{ replenishmentDetail.quantity ?? '—' }}</dd></div>
        <div><dt>创建时间</dt><dd>{{ replenishmentDetail.createTime || '—' }}</dd></div>
        <div class="replenishment-detail-wide"><dt>计算方式</dt><dd>{{ replenishmentDetail.formulaText || '—' }}</dd></div>
      </dl>
      </template>
      <template #footer><SpdButton label="关闭" tone="neutral" @click="replenishmentDetail = null" /></template>
    </BaseModal>

    <BaseModal :open="analysisDialogOpen" title="智能补货分析" width="1180px" body-flex @close="analysisDialogOpen = false">
      <template #body>
        <dl class="analysis-summary replenishment-analysis-meta">
          <div><dt>分析周期</dt><dd>{{ analysisMeta?.selectedPeriodDays || effectiveReplenishmentDays }} 天</dd></div>
          <div><dt>计算公式</dt><dd>周期内科室出库数量 − 当前库房库存</dd></div>
          <div><dt>结果</dt><dd>{{ analysisLoading ? '分析中' : analysisError ? '分析失败' : `${analysisRows.length} 条建议` }}</dd></div>
        </dl>
        <div v-if="analysisError" class="replenishment-analysis-error" role="alert">
          <AlertTriangle :size="18" aria-hidden="true" />
          <span>{{ analysisError }}</span>
          <SpdButton label="重试" tone="neutral" :disabled="analysisLoading" @click="openSmartAnalysis">
            <template #icon><RefreshCw :size="15" aria-hidden="true" /></template>
          </SpdButton>
        </div>

          <div class="ulc-table-wrap replenishment-analysis-table-wrap">
            <el-table
              ref="ocReplenishmentAnalysisTableRef"
              v-loading="analysisLoading"
              :data="analysisRows"
              border
              class="ulc-table is-sticky spd-modal-el-table"
              max-height="420"
              style="width: 100%"
              :empty-text="'暂无补货分析数据'"
            >
              <el-table-column
                column-key="product"
                v-if="isOcReplenishmentAnalysisColVisible('product')"
                label="商品"
                v-bind="ocReplenishmentAnalysisColBinding('product')"
              >
                <template #header>
                  <span class="ulc-th-text">商品</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-cell-stack">
                    <strong>{{ row.productName || '-' }}</strong>
                    <span class="muted-cell">{{ row.productCode || '-' }}</span>
                  </span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="deptWarehouse"
                v-if="isOcReplenishmentAnalysisColVisible('deptWarehouse')"
                label="科室 / 库房"
                v-bind="ocReplenishmentAnalysisColBinding('deptWarehouse')"
              >
                <template #header>
                  <span class="ulc-th-text">科室 / 库房</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-cell-stack">
                    <strong>{{ row.deptName || '-' }}</strong>
                    <span class="muted-cell">{{ row.warehouseName || '-' }}</span>
                  </span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="out5"
                v-if="isOcReplenishmentAnalysisColVisible('out5')"
                label="5 天出库"
                v-bind="ocReplenishmentAnalysisColBinding('out5')"
              >
                <template #header>
                  <span class="ulc-th-text">5 天出库</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.issue5 ?? 0 }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="out7"
                v-if="isOcReplenishmentAnalysisColVisible('out7')"
                label="7 天出库"
                v-bind="ocReplenishmentAnalysisColBinding('out7')"
              >
                <template #header>
                  <span class="ulc-th-text">7 天出库</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.issue7 ?? 0 }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="out15"
                v-if="isOcReplenishmentAnalysisColVisible('out15')"
                label="15 天出库"
                v-bind="ocReplenishmentAnalysisColBinding('out15')"
              >
                <template #header>
                  <span class="ulc-th-text">15 天出库</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.issue15 ?? 0 }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="out30"
                v-if="isOcReplenishmentAnalysisColVisible('out30')"
                label="30 天出库"
                v-bind="ocReplenishmentAnalysisColBinding('out30')"
              >
                <template #header>
                  <span class="ulc-th-text">30 天出库</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.issue30 ?? 0 }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="currentStock"
                v-if="isOcReplenishmentAnalysisColVisible('currentStock')"
                label="当前库存"
                v-bind="ocReplenishmentAnalysisColBinding('currentStock')"
              >
                <template #header>
                  <span class="ulc-th-text">当前库存</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.currentQty ?? 0 }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="suggestedReplenishment"
                v-if="isOcReplenishmentAnalysisColVisible('suggestedReplenishment')"
                label="建议补货"
                v-bind="ocReplenishmentAnalysisColBinding('suggestedReplenishment')"
              >
                <template #header>
                  <span class="ulc-th-text">建议补货</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-cell-stack replenishment-analysis-qty">
                    <el-input-number
                      class="replenishment-qty-input"
                      :model-value="Number(row.recommendedQty ?? 0)"
                      :min="0"
                      :step="1"
                      :controls="false"
                      :aria-label="`调整 ${row.productName || '商品'} 的建议补货数量`"
                      @update:model-value="(value: number | undefined) => updateAnalysisQty(row, value)"
                    />
                    <span class="muted-cell">{{ row.formulaText }}</span>
                  </span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="actions"
                v-if="isOcReplenishmentAnalysisColVisible('actions')"
                label="操作"
                v-bind="ocReplenishmentAnalysisColBinding('actions')"
                :fixed="ocReplenishmentAnalysisActionFixed"
                align="center"
              >
                <template #header>
                  <span class="ulc-th-text">操作</span>
                </template>
                <template #default="{ row }">
                  <SpdButton v-if="canGenerateShortage" :disabled="generatingTask || analysisLoading" label="生成任务" tone="success" @click="createTaskFromAnalysis(row)">
                    <template #icon><Save :size="15" /></template>
                  </SpdButton>
                </template>
              </el-table-column>
              <template #empty>
                <div class="replenishment-analysis-empty" role="status">
                  <ClipboardCheck :size="24" aria-hidden="true" />
                  <strong>{{ analysisLoading ? '正在分析补货需求…' : '暂无补货建议' }}</strong>
                  <small v-if="!analysisLoading">{{ analysisError ? '分析结果未能加载，可重新分析。' : '当前范围内没有周期出库量大于库存的商品。' }}</small>
                </div>
              </template>
            </el-table>
          </div>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="analysisDialogOpen = false" />
        <SpdButton label="重新分析" tone="primary" :loading="analysisLoading" @click="openSmartAnalysis">
          <template #icon><RefreshCw :size="16" aria-hidden="true" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="packageDetailOpen" :title="`定数包明细 ${packageDetail?.labelNo ?? ''}`" width="960px" @close="closePackageDetail">
      <template #body>
      <section class="package-detail-content">
        <EmptyState v-if="packageDetailLoading" message="正在加载定数包明细..." />
        <template v-else-if="packageDetail">
          <div class="package-detail-info">
            <label><span>定数包编码</span><strong>{{ packageDetail.labelNo }}</strong></label>
            <label><span>模板</span><strong>{{ packageDetail.templateCode }} / {{ packageDetail.templateName }}</strong></label>
            <label><span>商品</span><strong>{{ packageDetail.productCode }} / {{ packageDetail.productName }}（{{ packageDetail.specModel }}）</strong></label>
            <label><span>包内数量</span><strong>{{ packageDetail.packageQuantity }} {{ packageDetail.unit }}</strong></label>
            <label><span>库房</span><strong>{{ packageDetail.warehouseName }}（{{ packageDetail.warehouseType }}）</strong></label>
            <label><span>状态</span><strong>{{ formatStatusText(packageDetail.status) }} · 打印 {{ packageDetail.printCount }} 次</strong></label>
            <label><span>生成时间</span><strong>{{ packageDetail.createTime }}</strong></label>
            <label><span>修改时间</span><strong>{{ packageDetail.updateTime || '-' }}</strong></label>
          </div>

          <div class="section-title compact">
            <h3>来源批次明细</h3>
          </div>
          <div class="table-scroll">
            <table class="master-table purchase-table">
              <thead>
                <tr>
                  <th>系统批次</th>
                  <th>生产批号</th>
                  <th>有效期</th>
                  <th>来源数量</th>
                  <th>批次单价</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="source in packageDetail.sources" :key="`${source.batchId}`">
                  <td>{{ source.systemBatchNo || '-' }}</td>
                  <td>{{ source.productionBatchNo || '-' }}</td>
                  <td>{{ source.expireDate || '-' }}</td>
                  <td>{{ source.sourceQty }}</td>
                  <td>¥ {{ Number(source.unitPrice).toFixed(6) }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div v-if="packageDetail.bindings.length" class="section-title compact">
            <h3>绑定去向</h3>
          </div>
          <div v-if="packageDetail.bindings.length" class="table-scroll">
            <table class="master-table purchase-table">
              <thead>
                <tr>
                  <th>配送单号</th>
                  <th>申领单号</th>
                  <th>包内数量</th>
                  <th>绑定时间</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="binding in packageDetail.bindings" :key="binding.deliveryNo">
                  <td>{{ binding.deliveryNo }}</td>
                  <td>{{ binding.requisitionNo || '-' }}</td>
                  <td>{{ binding.packageQuantity }}</td>
                  <td>{{ binding.createTime }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div v-if="packageDetail.events.length" class="section-title compact">
            <h3>事件流水</h3>
          </div>
          <div v-if="packageDetail.events.length" class="table-scroll">
            <table class="master-table purchase-table">
              <thead>
                <tr>
                  <th>事件编号</th>
                  <th>事件类型</th>
                  <th>状态变化</th>
                  <th>数量变化</th>
                  <th>备注</th>
                  <th>时间</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="event in packageDetail.events" :key="event.eventNo">
                  <td>{{ event.eventNo }}</td>
                  <td>{{ formatBusinessText(event.eventType) }}</td>
                  <td>{{ formatStatusText(event.statusBefore) }} → {{ formatStatusText(event.statusAfter) }}</td>
                  <td>{{ event.qtyChange }}</td>
                  <td>{{ event.remark || '-' }}</td>
                  <td>{{ event.createTime }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>
      </section>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="closePackageDetail" />
      </template>
    </BaseModal>
    <SpdConfirmHost />
  </section>
</template>

<style scoped>
.loose-return-form { display: grid; gap: 12px; overflow-wrap: anywhere; }
.loose-return-form label { display: grid; gap: 6px; }
.operation-counts { display:flex; flex-wrap:wrap; align-items:center; gap:6px; }
.oc-picking-pending { color:var(--spd-p-warning-text); font-variant-numeric:tabular-nums; }
.oc-numeric { font-variant-numeric:tabular-nums; }
.closure-page .oc-four-fields :deep(.spd-filter-bar__fields) { grid-template-columns:repeat(4,minmax(0,1fr)); }
.closure-page .oc-three-fields :deep(.spd-filter-bar__fields) { grid-template-columns:repeat(3,minmax(0,1fr)); }
.pda-offline-page .spd-filter-bar { flex-wrap: nowrap !important; }
.pda-offline-page .spd-filter-bar__fields { flex: 1 1 auto; min-width: 0; }
.pda-offline-page .spd-filter-bar__actions { flex: 0 0 auto; white-space: nowrap; }
.pda-offline-page .spd-filter-bar:not(.is-expanded) .pda-extra-filter { display: none; }
.oc-unique-code { grid-column:span 2; }
.oc-pda-empty { display:grid; justify-items:center; gap:8px; padding:24px; }
.recall-register-form .req-mark { color: var(--spd-p-danger-strong, #d03050) !important; font-weight: 700; margin-left: 2px; }
.recall-history-filter.spd-filter-bar {
  display: flex !important;
  flex-direction: row !important;
  flex-wrap: nowrap !important;
  align-items: flex-end !important;
  gap: 12px !important;
  padding: 16px 18px !important;
  border: 1px solid var(--spd-p-border) !important;
  border-radius: 12px !important;
  background: var(--spd-p-bg) !important;
  box-shadow: none !important;
}
.recall-history-filter :deep(.spd-filter-bar__fields) {
  display: flex !important;
  flex: 1 1 auto !important;
  min-width: 0 !important;
  flex-wrap: nowrap !important;
  align-items: flex-end !important;
  gap: 12px !important;
  grid-template-columns: none !important;
}
.recall-history-filter :deep(.spd-filter-bar__fields > label) {
  flex: 1 1 0 !important;
  min-width: 120px !important;
}
.recall-history-filter :deep(.spd-filter-bar__actions) {
  display: flex !important;
  flex: 0 0 auto !important;
  width: auto !important;
  flex-wrap: nowrap !important;
  align-items: flex-end !important;
  justify-content: flex-end !important;
  margin-left: auto !important;
  padding-top: 0 !important;
  border-top: 0 !important;
  gap: 8px !important;
  align-self: end !important;
}
.recall-history-filter :deep(.spd-filter-bar__actions .spd-button) {
  flex: 0 0 auto !important;
  margin: 0 !important;
}
.recall-detail-grid { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:12px; margin:0; }
.recall-detail-grid dt { color:var(--spd-p-text-muted); }
.recall-detail-grid dd { margin:4px 0 0; overflow-wrap:anywhere; }
@media(max-width:760px) {
  .closure-page .oc-four-fields :deep(.spd-filter-bar__fields),
  .closure-page .oc-three-fields :deep(.spd-filter-bar__fields) { grid-template-columns:repeat(2,minmax(0,1fr)); }
}

.settlement-filter-form {
  padding: 16px 18px !important;
}
.red-flush-filter-form :deep(.spd-filter-bar__fields) {
  grid-template-columns: repeat(2, minmax(0, 1fr)) !important;
}
.settlement-filter-form :deep(.spd-filter-bar__actions) {
  flex-wrap: nowrap !important;
}
.settlement-filter-form :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset !important;
}
.settlement-filter-form :deep(.el-select__wrapper:hover) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border-hover) inset !important;
}
.settlement-filter-form :deep(.el-select__wrapper.is-focused) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-focus-border) inset,
    0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring) !important;
}
.settlement-table-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.settlement-table-summary small {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}
.settlement-table-summary button {
  padding: 0 4px;
  border: 0;
  background: transparent;
}
.settlement-sortable-table :deep(th.is-sortable:hover) { box-shadow: inset 0 0 0 100vmax rgb(255 255 255 / 7%); }
.settlement-sortable-table :deep(th.is-sortable:is([aria-sort='ascending'], [aria-sort='descending'])) {
  box-shadow: inset 0 0 0 100vmax rgb(255 255 255 / 12%);
}
.settlement-sortable-table :deep(th.is-sortable:is([aria-sort='ascending'], [aria-sort='descending'])::after) {
  position: absolute; inset: auto 6px 0; height: 3px; background: currentColor; opacity: .9; pointer-events: none; content: '';
}
.settlement-sortable-table :deep(.caret-wrapper) {
  position: absolute; top: 50%; right: 9px; width: 8px; height: 16px; padding: 0; color: inherit; transform: translateY(-50%);
}
.settlement-sortable-table :deep(.caret-wrapper:focus-visible) { outline: 2px solid currentColor; outline-offset: 1px; }
.settlement-sortable-table :deep(.sort-caret) { left: 0; border-width: 5px 4px; opacity: .5; pointer-events: none; }
.settlement-sortable-table :deep(.sort-caret.ascending) { top: -4px; border-bottom-color: currentColor; }
.settlement-sortable-table :deep(.sort-caret.descending) { bottom: -4px; border-top-color: currentColor; }
.settlement-sortable-table :deep(th:hover .sort-caret) { opacity: .82; }
.settlement-sortable-table :deep(th:is([aria-sort='ascending'], [aria-sort='descending']) .sort-caret) { opacity: .2; }
.settlement-sortable-table :deep(td.is-right > .cell) { justify-content: flex-end; text-align: right; }
.settlement-sortable-table :deep(th[aria-sort='ascending'] .sort-caret.ascending),
.settlement-sortable-table :deep(th[aria-sort='descending'] .sort-caret.descending) { opacity: 1; }
.settlement-sort-announcement { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
@media (max-width: 1100px) {
  .settlement-filter-form :deep(.spd-filter-bar__fields) { grid-template-columns: repeat(2, minmax(0, 1fr)) !important; }
}
@media (max-width: 760px) {
  .settlement-filter-form :deep(.spd-filter-bar__fields) { grid-template-columns: minmax(0, 1fr) !important; }
}
.settlement-filters label {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.delivery-acceptance-page .picking-panel .muted-hint {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-xs);
  font-variant-numeric: tabular-nums;
}

.delivery-acceptance-page :is(.picking-panel--requisition, .picking-panel--loose) :is(th, td):last-child {
  position: sticky;
  right: 0;
  z-index: 1;
  background: var(--md-bg-card, var(--spd-p-bg)) !important;
  box-shadow: -1px 0 0 var(--md-border-subtle, var(--spd-border-subtle));
}

.delivery-acceptance-page :is(.picking-panel--requisition, .picking-panel--loose) thead th:last-child {
  z-index: 3;
  background: var(--md-bg-subtle, var(--spd-p-bg-subtle)) !important;
}

.consumption-section-title {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--consumption-border);
}

.consumption-section-title > div {
  min-width: 0;
}

.consumption-section-title h3 {
  margin: 0;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
}

.consumption-section-description {
  display: block !important;
  margin: 4px 0 0;
  color: var(--consumption-muted);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
}

.consumption-section-icon.is-history {
  color: var(--consumption-green);
  background: var(--spd-p-success-bg);
}
.consumption-saas-page .consumption-form-grid > label {
  min-width: 0;
}

.consumption-saas-page .consumption-form-grid > label > span {
  margin-bottom: 0;
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}
.shortage-task-page .spd-action-bar {
  margin-bottom: 12px;
}

.shortage-task-page .spd-action-bar .section-title {
  margin-bottom: 0;
  padding-bottom: 0;
  border-bottom: 0;
}

.shortage-task-page .spd-action-bar__aside {
  gap: 10px;
}

.shortage-task-page .spd-action-bar__aside .consumption-action-hint,
.shortage-task-page .spd-action-bar__aside .delivery-action-hint {
  max-width: 640px;
}


.picking-panel .package-detail-link.spd-btn,
button.package-detail-link.spd-btn {
  max-width: 100%;
  min-width: 0;
  height: auto;
  white-space: normal;
  overflow-wrap: anywhere;
  word-break: break-all;
}
</style>

<style scoped>
.settlement-query {
  padding: 12px 16px;
}
/* 结算 / 拣配 / 红冲 / 召回 各筛选区统一样式 */
/* 【T7】结算筛选已迁移到 SpdFilterBar：字段栅格与右侧操作区
   （重置 → 查询）统一由共享样式表 styles/components/spd-filter-bar.css 接管，
   这里不再重复定义栅格，避免两套规则互相覆盖。 */

/* 【T1】Element Plus 日期选择器：撑满筛选字段宽度，
   高度由 styles/components/spd-input.css 的共享规则锁死（34px）。 */
.oc-date-picker {
  width: 100%;
  min-width: 0;
}
/* =====================================================================
   拣配配送 delivery-acceptance-page
   ---------------------------------------------------------------------
   目标：对齐采购管理 / 收货验收 / 库存管理的 md-* 视觉语言。
     1. 页头改用 MdPageHeader（渐变底 + 白色标题）
     2. 操作卡片单卡片承载：查询区 + 拣配工作台，避免多层边框割裂
     3. 表格 md 密度：表头 12px、表体 13px、sticky 表头
     4. 首列 / 末列（操作列）sticky，横向滚动时保持可见

   注意：.master-table 的 padding / font-size / color 由
   spd-override.css 以 !important 统一设定；本页规则统一加
   .delivery-acceptance-page 前缀提高特指度，确保覆盖生效。
   ===================================================================== */

.delivery-acceptance-page {
  background: var(--spd-p-bg, #fff) !important;
  background-image: none !important;
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  max-width: none;
  gap: 14px !important;
  padding: 16px 20px 24px;
}

.delivery-acceptance-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

/* ---------- 操作卡片：查询 + 拣配工作台合并为一块 ----------
   【单边框 / 扁平化】用户报「拣配配送……列表去掉外层边框」。

   【根因】这一层 .hospital-catalog-panel.delivery-workspace-card 自带
   1px 边框 + 圆角 + 白底 + 浅阴影 + 16px/18px 内边距，
   里面又同时装着：
     · <SpdFilterBar>  —— 自带 1px 边框 + 圆角
     · .picking-panel--requisition → .md-table-card —— 再自带 1px 边框
   → 用户看到的是「框里还有框」（实测三层描边）。

   【修法】与标准页「待审批目录」（.approval-list-card 同样拍平）同构：
     · 外壳拍平（border / 圆角 / 阴影 / 底色 / 内边距全清）；
     · 只保留 .spd-filter-bar 与 .md-table-card 各自那一圈标准边框；
     · 两者作为**并列的兄弟节点**坐在页面底色上，中间留 14px 呼吸间距。

   ⚠️ 全局 .hospital-catalog-panel 的边框 / 底色 / 阴影都带 !important，
      这里同样带 !important，靠
      「.delivery-acceptance-page > .delivery-workspace-card」(0,2,0)
      > 全局的 (0,1,0) 稳压。 */
.delivery-acceptance-page > .delivery-workspace-card {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 0 !important;
  background: transparent !important;
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  /* 【T2】卡片吃掉页面剩余高度，拣配工作台再按比例分给列表，
     页面因此不会被撑出滚动条，列表也不会留下死区。 */
  flex: 1 1 auto;
  min-height: 0;
}

/* 筛选栏与下方列表卡片之间保留可见间距（不贴边）。 */
.delivery-acceptance-page > .delivery-workspace-card > .spd-filter-bar {
  margin-bottom: 0 !important;
}

/* 页签条不再自带分隔线 —— 它上方的筛选栏、下方的列表卡片
   各自有一圈标准边框，再画一条横线会形成三条紧挨着的横线。 */
.delivery-acceptance-page > .delivery-workspace-card > .delivery-tabs {
  border-bottom: 0;
  padding-bottom: 0;
}

.delivery-acceptance-page .delivery-section-title {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 0;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
  color: var(--md-primary, var(--primary));
}

.delivery-acceptance-page .delivery-section-title h3 {
  margin: 0;
  color: var(--md-text-heading, var(--spd-text-heading));
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
}

.delivery-acceptance-page .delivery-section-description {
  margin: 2px 0 0;
  color: var(--md-text-secondary, var(--spd-text-secondary));
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
}

/* ---------- 查询区 ----------
   筛选/表单区已统一改用 SpdFilterBar 组件，
   栅格列数 / 换行规则 / 控件高度 / 操作区位置全部由
   styles/components/spd-filter-bar.css 的「标准规则」统一控制，
   本页不再覆写列数、间距与标签排版（避免各页各写一套）。 */

/* ---------- 动作行 ---------- */
.delivery-acceptance-page .delivery-action-row {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0;
  padding-top: 12px;
  border-top: 1px dashed var(--md-border-subtle, var(--spd-border-subtle));
}

.delivery-acceptance-page .delivery-action-hint {
  margin-right: auto;
  color: var(--md-text-secondary, var(--spd-text-secondary));
  font-size: var(--spd-font-size-sm);
  font-variant-numeric: tabular-nums;
}

.delivery-acceptance-page .delivery-action-row .btn {
  min-height: 32px;
  padding: 0 14px;
  font-size: var(--spd-font-size-base);
  border-radius: var(--spd-radius-sm, 6px);
}

/* ---------- 拣配工作台：单列表 + 弹窗 ----------
   【拣配配送改造】
   页面只保留一张列表（待拣配申领单），占满页面剩余高度；
   货源明细（散货 / 定数包 / 唯一码）连同分页与「确认拣配出库」
   全部移入标准弹窗，不再同屏堆叠三张列表。 */
/* 科室退货确认 / 召回确认：筛选区拍平，只留 SpdFilterBar 与列表卡片各自一圈边框 */
.delivery-acceptance-page .delivery-confirmation-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-height: 0;
}
.delivery-acceptance-page .delivery-confirmation-panel .department-return-filter {
  padding: 0 !important;
  border: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}
.delivery-acceptance-page .delivery-confirmation-panel .md-table-card {
  flex: 0 0 auto !important;
}
.delivery-acceptance-page .delivery-confirmation-panel .ulc-table-wrap {
  border: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}

.delivery-acceptance-page .picking-workbench {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 0;
  /* 唯一的列表吃掉页面剩余高度，表格体成为独立滚动区。 */
  flex: 0 0 auto !important;
  min-height: 0;
  overflow: visible;
}

/* ---- 主列表（待拣配申领单）：占满 ---- */
.delivery-acceptance-page .picking-panel--requisition {
  flex: 0 0 auto;
  min-height: 0;
}

/* ---- 弹窗内的货源明细面板（散货 / 定数包 / 唯一码） ---- */
.delivery-acceptance-page .picking-panel:not(.picking-panel--requisition) {
  flex: 1 1 100%;
  min-height: 200px;
}

/* 列表卡片在面板里必须把剩余高度全部让给表格宿主，
   否则 useFillHeightTable 量到的宿主高度是「内容高度」，
   表格就停在内容高度、面板下方留下大片死区。 */
.delivery-acceptance-page .picking-panel > .md-table-card {
  flex: 1 1 auto;
  min-height: 0;
}

.delivery-acceptance-page :is(.picking-panel--requisition, .picking-panel--loose) > :deep(.md-table-card) {
  flex: 0 0 auto !important;
  min-height: 0 !important;
}

.delivery-acceptance-page .picking-panel--loose {
  flex: 0 0 auto;
  min-height: 0;
}

.delivery-acceptance-page .picking-panel {
  display: flex;
  flex-direction: column;
  gap: 0;
  min-width: 0;
  /* flex 子项默认 min-height:auto（= 内容高度），
     不置 0 的话面板不会被压缩，表格仍停在内容高度、页面被撑出滚动条。 */
  min-height: 0;
  overflow: hidden;
}

/* ---------------------------------------------------------------------
 * 【单边框 / 扁平化】拣配管理列表：只保留 .md-table-card 这一圈边框
 * ---------------------------------------------------------------------
 * 用户诉求：「拣配配送的拣配管理……列表去掉外层边框」。
 *
 * 【根因】三处叠加：
 *   1) styles/medical-saas.css 把 .picking-panel 统一成
 *      「24px 内边距 + 1px 边框 + 12px 圆角 + 阴影」的面板外观，
 *      而且这几条都带 !important；
 *   2) 面板内的 .md-table-card 自带 1px 边框 + 圆角；
 *   3) 表格外壳 .ulc-table-wrap 又带 1px 边框 + 圆角 + 阴影。
 *   → 用户看到的是「框里还有框」两层（实际三层）描边。
 *
 * 【修法】与标准页「待审批目录」同构：
 *   · 外壳 .picking-panel 拍平（边框 / 圆角 / 阴影 / 底色 / 内边距全清）；
 *   · 表格外壳 .ulc-table-wrap 的描边一并去掉（网格线保留）；
 *   · 只保留 .md-table-card 这一圈标准边框。
 *
 * ⚠️ 这里的 !important 是必须的：全局 medical-saas.css 的那几条
 *    也带 !important，只能靠「更高特指度 + !important」压过去。
 *    特异度：.delivery-acceptance-page .picking-panel[data-v-*] = (0,3,0)
 *    > 全局的 .picking-panel = (0,1,0)。 */
.delivery-acceptance-page .picking-panel {
  padding: 0 !important;
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}

/* 表格外壳不再画第二圈框，只保留卡片那一圈。 */
.delivery-acceptance-page .picking-panel .ulc-table-wrap {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}

/* 列表标题：保留有意义的标题「待拣配申领单」，
   但去掉标题下方的分隔线 —— 下方 .md-table-card 自带一圈边框，
   标题再画一条横线会形成「两条紧挨着的横线」（观感上又是双线）。 */
.delivery-acceptance-page .picking-panel .section-title.compact {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
  padding-bottom: 0;
  border-bottom: 0;
}

.delivery-acceptance-page .picking-panel .section-title.compact h3 {
  margin: 0;
  color: var(--md-text-heading, var(--spd-text-heading));
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
}

/* ---------------------------------------------------------------------
 * 【拣配配送】提示语只允许出现在**弹窗内**的货源明细面板
 *
 * 【根因】用户报「点击申领单行进入拣配出库的提示语不需要」——
 *   页面级「拣配出库」列表（.picking-panel--requisition）曾带一句
 *   「共 N 条，请选择需要拣配的申领单」的引导语，点开弹窗后又要再读一遍，
 *   属于重复提示。
 *
 * 【现状】页面级列表的引导语已在【拣配配送改造】里随标题一起去掉；
 *   页面级列表现在只剩标题「待拣配申领单」（原「拣配出库」副标题
 *   与弹窗标题同名、用户报「不要拣配出库副标题」，已改成能说明
 *   列表内容的标题）。
 *
 * 【修法】把这条 .muted-hint 样式**收窄**到弹窗内的三个货源面板
 *   （唯一码 / 定数包 / 散货，它们展示「已选 / 待拣配」的进度），
 *   页面级列表即使再写 .muted-hint 也不会被这条规则兜住，
 *   避免提示语重新长回页面上。
 * ------------------------------------------------------------------- */
.delivery-acceptance-page .picking-panel:not(.picking-panel--requisition) .muted-hint {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-xs);
  font-variant-numeric: tabular-nums;
}

/* 结算对账 / 拣配管理列表表头的圆角已统一收口在
   styles/catalog/catalog-detail-unified.css：

   此前这里给 thead th 加 border-radius，但
   1) 本段是 scoped 样式，Element Plus 渲染的 th 上没有 data-v 标记，
      选择器根本匹配不到；
   2) 即使匹配到也看不出效果 —— 表头整行与 wrapper 都是同一主色，
      只给 th 切角，露出的仍是同样的颜色。
   因此改为在全局样式里给 .el-table__header-wrapper 加圆角并裁切。 */

/* ---------- 【拣配配送改造】拣配出库弹窗 ----------
   标准弹窗形态：
     - align-center 居中于视口；
     - 浅色标准头（3px 主色竖条由 global-standards.override.css 统一提供）；
     - 纯白主体 + 标准底部按钮条（1px 上边框）。
   弹窗内只放**一张**货源明细表 + 它的分页 + 底部「确认拣配出库」。
   ------------------------------------------------------------------- */

.picking-dialog__body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 8px;
  min-height: 0;
}

.base-modal .picking-dialog__body {
  padding: 0;
}

.base-modal:has(.picking-dialog__body) {
  width: min(1600px, calc(100vw - 40px)) !important;
  max-height: calc(100vh - 48px);
}

.base-modal:has(.picking-dialog__body) .base-modal__body {
  padding: 16px 22px 12px;
  overflow: hidden;
}

.base-modal:has(.picking-dialog__body) .base-modal__head {
  padding: 12px 22px;
}

.base-modal:has(.picking-dialog__body) .base-modal__foot {
  padding: 10px 22px;
}

.base-modal:has(.picking-dialog__body) .base-modal__kicker {
  margin: 0 0 2px;
  padding-left: 13px;
  color: var(--spd-p-text-tertiary);
  font-size: var(--spd-font-size-xs);
  font-weight: 500;
  line-height: 1.35;
  letter-spacing: 0;
}

.base-modal:has(.picking-dialog__body) .base-modal__title {
  padding-left: 0;
  margin: 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-lg);
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: 0;
}

.base-modal:has(.picking-dialog__body) .base-modal__head-text {
  gap: 0;
}

/* 拣配弹窗统一沿用标准弹窗表头：浅灰底 + 深色文字。
   原「最后一列绿色高亮」只适用于页面上的操作列，弹窗内的数据列
   不应该看起来像操作按钮，否则和标准弹窗表格的视觉语言不一致。 */
.base-modal:has(.picking-dialog__body) .picking-panel--requisition :deep(.el-table__header th.el-table__cell:last-child),
.base-modal:has(.picking-dialog__body) .picking-panel--loose :deep(.el-table__header th.el-table__cell:last-child) {
  background: var(--spd-p-bg-subtle, var(--spd-p-bg)) !important;
  color: var(--spd-p-text-strong) !important;
}

.picking-dialog__meta {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 1px;
  flex: 0 0 auto;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 6px;
  background: var(--spd-p-border-subtle);
  overflow: hidden;
}
.picking-dialog__meta label {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 8px;
  min-width: 0;
  min-height: 34px;
  padding: 6px 12px;
  background: var(--spd-p-bg);
}
.picking-dialog__meta span {
  flex: 0 0 auto;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}
.picking-dialog__meta strong {
  flex: 1 1 auto;
  overflow: hidden;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ---------------------------------------------------------------------
 * 【拣配出库弹窗】消除「双层边框」
 * ---------------------------------------------------------------------
 * 【根因】
 *   弹窗内的货源明细表用的是页面级列表组件 MdDataTableCard，它自带两层框：
 *     · .md-table-card    → border: 1px + border-radius + box-shadow
 *                            （styles/master-data/master-data.theme.css）
 *     · .ulc-table-wrap   → border: 1px + border-radius + box-shadow
 *                            （styles/list/unified-list.css）
 *   BaseModal 的内容区本身是纯白的 → 两者叠在白底上，
 *   用户看到的就是**框里还有框**（用户原话「不要使用两个边框，
 *   你列表外层的边框去掉」）。
 *
 * 【修法 —— 与标准弹窗内容层同构】
 *   弹窗内只保留**表格自身**的分隔线：
 *     · .md-table-card  拍平（border / radius / shadow / 底色全清）
 *     · .ulc-table-wrap 拍平（border / radius / shadow 全清）
 *     · 表格的表头下边框 / 行分隔线由 .spd-modal-el-table 保留
 *
 * ⚠️ 这里的 !important 是必须的：上面两条全局规则本身没有 !important，
 *    但 .md-table-card / .ulc-table-wrap 的选择器特指度与本文件里的
 *    scoped 规则相当，必须靠「.base-modal .picking-dialog__card」这一层
 *    额外限定（特异度 0,3,0 > 0,1,0）压过去；
 *    底色/圆角同理，用 !important 兜底。
 *
 * ⚠️ 另一个必须用 :deep() 的原因：scoped 样式只给**选择器最后一段**
 *    打上 data-v-* 标记，而 .md-table-wrap / .ulc-table-wrap /
 *    .md-table-toolbar / .el-table__body 都是子组件内部节点，
 *    不带本组件的 data-v-* → 必须用 :deep() 才能命中。
 * ------------------------------------------------------------------- */
.base-modal .picking-dialog__card {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
  overflow: visible;
}

/* 表格外壳同样拍平：只留表格自身的分隔线，不再画第二圈框 */
.base-modal .picking-dialog__card :deep(.md-table-wrap),
.base-modal .picking-dialog__card :deep(.ulc-table-wrap) {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
  overflow: visible;
}

/* 卡片工具条不再画下边框 —— 表格表头已有自己的分隔线，
   工具条再画一条会形成「两条紧挨着的横线」（观感上又是双线）。 */
.base-modal .picking-dialog__card :deep(.md-table-toolbar) {
  border-bottom: 0 !important;
  padding: 0 0 8px;
  background: transparent !important;
}

/* 弹窗内的列表不做斑马纹：el-table 的 stripe 属性已在模板里去掉，
   这里再兜底一次，确保历史 localStorage / 其它路径带来的 striped 行
   也保持纯白（标准：纯白行 + 保留 Hover 高亮）。 */
.base-modal .picking-dialog__card :deep(.el-table__body tr.el-table__row td.el-table__cell),
.base-modal .picking-dialog__card :deep(.el-table__body tr.el-table__row--striped td.el-table__cell) {
  background-color: var(--spd-p-bg) !important;
}

/* ---------------------------------------------------------------------
 * 【拣配出库弹窗】列表不被截断
 * ---------------------------------------------------------------------
 * 【根因】
 *   弹窗内容区是 `max-height: 78vh; overflow-y: auto` 的独立滚动容器，
 *   页面那套「.ulc-table-wrap 由页面 flex 撑满 → 表格 max-height = 宿主高度」
 *   的分配在弹窗内**根本不存在**；.md-table-card 又是 `overflow: hidden`，
 *   于是表格高度算错 → 表体被裁掉一截（用户原话「列表被截断了」）。
 *
 * 【修法】
 *   1) 模板里改用固定上限 PICKING_DIALOG_TABLE_MAX_HEIGHT（见脚本区注释）；
 *   2) 这里让 .md-table-card / .md-table-wrap / .ulc-table-wrap 在弹窗内
 *      **不参与高度分配**（flex 初始值 + min-height:0 + overflow:visible），
 *      表格按自己的 max-height 撑开，超出部分由 el-table 内部滚动，
 *      分页条跟在表格下方正常显示；
 *   3) 分页条不吸顶、不裁切。
 * ------------------------------------------------------------------- */
.base-modal .picking-dialog__card {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
}

.base-modal .picking-dialog__card :deep(.md-table-wrap) {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
}

.base-modal .picking-dialog__card :deep(.ulc-table-wrap) {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
  max-height: none;
}

/* 明细数量可控时完整展开；超过可视区时只让表体内部滚动，
   弹窗外壳、标题、摘要和底部按钮都保持固定。 */
.base-modal .picking-dialog__card :deep(.el-table) {
  flex: 1 1 auto;
  min-height: 0;
}

.base-modal .picking-dialog__card :deep(.spd-modal-el-table.el-table .el-table__header th.el-table__cell),
.base-modal:has(.picking-dialog__body) .picking-panel--requisition :deep(.el-table__header th.el-table__cell:last-child),
.base-modal:has(.picking-dialog__body) .picking-panel--loose :deep(.el-table__header th.el-table__cell:last-child) {
  background: var(--spd-p-table-head-bg, #f5f7fa) !important;
  color: var(--spd-p-text-strong) !important;
}

.base-modal .picking-dialog__card :deep(.el-table__body-wrapper) {
  overflow-y: auto;
}

/* 分页条完整显示、不被裁切 */
.base-modal .picking-dialog__card :deep(.md-pagination) {
  flex: none;
  margin-top: 8px;
}

/* ---------------------------------------------------------------------
 * 【拣配出库弹窗】货源明细面板外壳也拍平
 * ---------------------------------------------------------------------
 * 【根因】
 *   .picking-panel 的「拍平」规则都带 .delivery-acceptance-page 前缀，
 *   而 BaseModal 通过 Teleport 渲染到 <body>，**不在页面壳内**，
 *   于是弹窗里的 .picking-panel 落回全局样式
 *   （styles/main.css + styles/medical-saas.css）：
 *   24px 内边距 + 1px 边框 + 12px 圆角 + 浅阴影
 *   → 弹窗里又出现一圈「框中框」。
 *
 * 【修法】
 *   在 .base-modal 作用域内把 .picking-panel 拍平：
 *   边框 / 圆角 / 阴影 / 底色 / 内边距全清，只保留小节标题与表格。
 * ------------------------------------------------------------------- */
.base-modal .picking-dialog__body .picking-panel {
  padding: 0 !important;
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  overflow: visible;
  min-height: 0;
}

/* 小节标题：保留标题文字，但去掉标题下方的分隔线
   （下方表格表头已有自己的分隔线，两条线紧挨着会形成「双线」）。 */
.base-modal .picking-dialog__body .picking-panel :deep(.section-title.compact) {
  padding: 0 0 8px;
  border-bottom: 0;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.base-modal .picking-dialog__body .picking-panel :deep(.section-title.compact h3) {
  margin: 0;
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
  color: var(--md-text-heading, var(--spd-text-heading));
}

/* 扫码条：弹窗内不留多余下边距 */
.base-modal .picking-dialog__body .picking-package-scan {
  margin-bottom: 10px;
}

/* =====================================================================
 * 【登记消耗确认弹窗】选择 + 确认两段式
 * ---------------------------------------------------------------------
 * 用户原话：「应该点击出现弹窗要用户去做选择，再去消耗，
 *   点一下报错的流程有问题」。
 *
 * 【本段的作用】
 *   1) 弹窗内容分两段：上「选择商品 / 填数量」，下「消耗摘要」，
 *      结构与标准弹窗模板 .spd-modal-split 一致；
 *   2) 弹窗内的表单控件走 .spd-modal-form 的单层边框 + 34px 高度，
 *      不再出现「框中框」；
 *   3) 弹窗内的可选商品列表走 .spd-modal-table
 *      （浅灰表头 + 纯白行 + Hover 高亮 + 无斑马纹），
 *      列数 4 列，在 6 列上限之内；
 *   4) 摘要块沿用既有 .oc-consumption-summary 规格
 *      （全局 supply-chain.standard.css 里那组规则以
 *      .oc-consumption-dialog 为前缀，这里补上该类名即可复用）。
 *
 * ⚠️ scoped 注意事项：弹窗内容通过 Teleport 渲染到 <body>，
 *    但 scoped 只看**属性标记**不看 DOM 位置，
 *    所以本组件模板里的节点仍然带 data-v-*，规则照常命中；
 *    子组件内部节点（.spd-modal-form 的 label / .spd-modal-table 的 th）
 *    则必须用 :deep()。
 * ===================================================================== */
.oc-consumption-dialog {
  gap: 14px;
}

/* 选择区：两列栅格，扫码行占满整行 */
.oc-consumption-dialog .spd-modal-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
}

.oc-consumption-dialog .oc-consumption-dialog__code {
  grid-column: 1 / -1;
}

.oc-consumption-dialog .oc-consumption-dialog__list-title {
  grid-column: 1 / -1;
}

/* 小节标题：左标题 + 右提示，整体压紧 */
.oc-consumption-dialog .oc-consumption-dialog__list-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 0;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  color: var(--spd-p-text);
}

.oc-consumption-dialog .oc-consumption-dialog__list-title .muted-hint {
  color: var(--spd-p-text-muted, var(--spd-p-text-secondary));
  font-size: var(--spd-font-size-xs);
  font-weight: 400;
}

/* 扫码 / 输码行：输入框 + 查询按钮并排，按钮与输入框同高 */
.oc-consumption-dialog .oc-consumption-dialog__code-row {
  display: flex;
  align-items: stretch;
  gap: 8px;
}

.oc-consumption-dialog .oc-consumption-dialog__code-row > input {
  flex: 1 1 auto;
  min-width: 0;
}

.oc-consumption-dialog .oc-consumption-dialog__code-row .spd-btn {
  flex: 0 0 auto;
  height: var(--spd-p-field-height, 34px);
}

/* 可选商品列表：外层不画框（列表自身有表头下边框） */
.oc-consumption-dialog .oc-consumption-dialog__list {
  grid-column: 1 / -1;
  border: 0;
  border-radius: 0;
  background: transparent;
  max-height: 260px;
  overflow: auto;
}

/* 选中的行：加浅主色底 + 左侧主色竖条，提示「当前选中哪一行」 */
.oc-consumption-dialog .oc-consumption-dialog__list tbody tr.is-selected td {
  background: var(--spd-p-primary-bg, #eef4f3) !important;
  box-shadow: inset 3px 0 0 var(--spd-p-primary, #1f6f6d);
  font-weight: 600;
}

/* 摘要块：沿用全局 .oc-consumption-summary 规格（该组规则需要
   .oc-consumption-dialog 这个祖先类名，模板里已挂上）。 */
.oc-consumption-dialog .oc-consumption-summary {
  min-width: 0;
}




/* 扫码条：定数包类型 */
.delivery-acceptance-page .picking-package-scan {
  display: flex;
  gap: 8px;
  margin-bottom: 10px;
}

.delivery-acceptance-page .picking-package-scan input {
  flex: 1;
  min-width: 0;
  min-height: 32px;
  height: 32px;
  padding: 0 11px;
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
  font-size: var(--spd-font-size-base);
}

.delivery-acceptance-page .picking-package-scan .btn {
  min-height: 32px;
  padding: 0 14px;
  font-size: var(--spd-font-size-base);
  white-space: nowrap;
  border-radius: var(--spd-radius-sm, 6px);
}

/* ---------- 表格：md 密度 + sticky ---------- */
.delivery-acceptance-page .picking-panel .table-scroll {
  max-height: max(280px, calc(100dvh - 460px));
  overflow: auto;
  border: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
}

.delivery-acceptance-page .picking-panel .purchase-detail-table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  min-width: 920px;
}

.delivery-acceptance-page .picking-panel .purchase-detail-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  height: 36px;
  padding: 9px 12px !important;
  background: var(--md-bg-subtle, var(--spd-p-bg-subtle)) !important;
  color: var(--md-text-secondary, var(--spd-text-secondary)) !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  white-space: nowrap;
  border-bottom: 1px solid var(--md-border, var(--spd-border-subtle)) !important;
}

.delivery-acceptance-page .picking-panel .purchase-detail-table tbody td {
  height: 40px;
  padding: 9px 12px !important;
  color: var(--md-text, var(--spd-text-primary)) !important;
  font-size: var(--spd-font-size-base) !important;
  vertical-align: middle;
  background: var(--md-bg-card, var(--spd-p-bg)) !important;
  border-bottom: 1px solid var(--md-border-subtle, var(--spd-border-subtle)) !important;
}

.delivery-acceptance-page .picking-panel .purchase-detail-table tbody tr:nth-child(even) td {
  background: color-mix(in srgb, var(--md-bg-subtle, var(--spd-p-bg-subtle)) 46%, var(--spd-p-bg)) !important;
}

.delivery-acceptance-page .picking-panel .purchase-detail-table tbody tr:hover td {
  background: color-mix(in srgb, var(--md-primary, var(--primary)) 6%, var(--spd-p-bg)) !important;
}

/* 首列（单号）与末列（操作）冻结，横向滚动时保持可见 */
.delivery-acceptance-page .picking-panel--requisition .table-scroll {
  border: none;
  border-radius: 0;
}

/* 【T2 · 修复「最后一列没有表头」】
   ---------------------------------------------------------------------
   下面这组规则原本是给**旧版原生表格**（.purchase-detail-table）写的：
   末列冻结 + 末列表头用浅色底。
   拣配配送改用 el-table 之后，这些选择器仍然命中了 el-table 的
   th / td —— 于是「末列表头」被强制刷成浅色底，
   而表头文字是白色（标准表头规则），结果就是
   **白字压浅底：最后一列看起来根本没有表头**。

   现在统一列表的表头配色统一由 styles/list/unified-list.css 的
   `.spd-unified-list .ulc-table .el-table__header th.el-table__cell`
   负责（主色实底 + 白字），
   固定列由 useActionColumnFix（fixed="right"）负责，
   这里不再重复设置底色与 sticky 定位，避免两套规则互相覆盖。 */
/* 末列表头配色统一交给统一列表样式表
   （styles/list/unified-list.css），这里不再重复覆盖。 */

.delivery-acceptance-page .picking-panel--requisition tbody tr.selected td {
  background: color-mix(in srgb, var(--md-primary, var(--primary)) 8%, var(--spd-p-bg)) !important;
}

.delivery-acceptance-page .picking-panel--requisition tbody tr.selected :is(td:first-child, td:last-child) {
  box-shadow: inset 3px 0 0 var(--md-primary, var(--primary));
}

/* 数量列右对齐 + 等宽数字，便于纵向比对 */
.delivery-acceptance-page .picking-panel .purchase-detail-table td:nth-child(n+5):nth-child(-n+7) {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.delivery-acceptance-page .picking-panel .purchase-detail-table .stocktaking-qty-input {
  width: 92px;
  height: 28px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.delivery-acceptance-page .picking-panel .purchase-detail-table .approval-empty {
  height: 120px !important;
  color: var(--md-text-muted, var(--spd-text-tertiary)) !important;
  text-align: center !important;
}

.delivery-acceptance-page .picking-panel .muted-cell {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
}

/* ---------- 定数包明细弹窗 ---------- */
.package-detail-content { min-width: 0; max-height: 72vh; overflow: auto; }
.package-detail-content header { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.package-detail-content header h3 { overflow-wrap: anywhere; }
.package-detail-content .package-detail-info { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 240px), 1fr)); gap: 12px; margin-block: 16px; }
.package-detail-content .package-detail-info strong { overflow-wrap: anywhere; }
.package-detail-content .table-scroll { overflow: auto; max-height: 260px; margin-block: 12px; }
.package-detail-content .master-table { min-width: 640px; }
.consumption-saas-page {
  --consumption-blue: var(--spd-p-info);
  --consumption-blue-deep: var(--spd-p-info-strong);
  --consumption-green: var(--spd-p-success-text);
  --consumption-text: var(--spd-p-text);
  --consumption-muted: var(--spd-p-text-secondary);
  --consumption-border: var(--spd-p-border);
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  max-width: none;
  gap: 14px !important;
  padding: 16px 20px 24px;
  color: var(--consumption-text);
  background: transparent;
  font-family: var(--spd-font-family);
}

.consumption-saas-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

.consumption-saas-page .breadcrumb-line {
  margin: 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.consumption-saas-page .breadcrumb-line strong {
  color: var(--spd-p-text-secondary);
  font-weight: 500;
}

.consumption-saas-page .detail-heading {
  box-sizing: border-box;
  min-height: 112px;
  margin: 0;
  padding: 20px 24px;
  border: 1px solid var(--consumption-border);
  border-radius: 12px;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-1);
}

.consumption-saas-page .detail-heading h2 {
  margin: 6px 0 5px;
  color: var(--spd-p-info-bg);
  font-size: var(--spd-font-size-3xl);
  font-weight: 600;
  letter-spacing: -0.02em;
}

.consumption-saas-page .detail-heading small {
  color: var(--consumption-muted);
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-loose);
}

/* 消耗登记页的筛选/表单控件已统一改用 SpdFilterBar，
   控件高度由 --spd-p-field-height 统一控制，此处不再另写一套高度。 */
.consumption-saas-page .btn {
  box-sizing: border-box;
  min-height: 40px;
  height: 40px;
  border-radius: 8px;
  font-family: inherit;
}

.consumption-saas-page .btn {
  padding: 0 16px;
  border-color: var(--spd-p-border);
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg);
  font-weight: 600;
}

.consumption-saas-page .btn:hover {
  border-color: var(--spd-p-info-border);
  color: var(--consumption-blue);
  background: var(--spd-p-info-bg);
}

.consumption-saas-page .btn-primary {
  border-color: var(--consumption-blue);
  color: var(--spd-p-bg);
  background: var(--consumption-blue);
  box-shadow: var(--spd-p-shadow-1);
}

.consumption-saas-page .btn-primary:hover {
  border-color: var(--consumption-blue-deep);
  color: var(--spd-p-bg);
  background: var(--consumption-blue-deep);
}

.consumption-saas-page .closure-stat-grid {
  display: grid;
  grid-template-columns: repeat(12, minmax(0, 1fr));
  gap: 12px;
}

.consumption-saas-page .closure-stat-grid article {
  grid-column: span 3;
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
  padding: 14px 16px;
  border: 1px solid var(--consumption-border);
  border-radius: 10px;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-1);
}

.consumption-saas-page .closure-stat-grid article > div {
  display: grid;
  min-width: 0;
  gap: 4px;
}

.consumption-saas-page .closure-stat-grid article span {
  color: var(--consumption-muted);
  font-size: var(--spd-font-size-sm);
}

.consumption-saas-page .closure-stat-grid article strong {
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-2xl);
  font-weight: 600;
  line-height: var(--spd-lh-tight);
  font-variant-numeric: tabular-nums;
}

.consumption-stat-icon,
.consumption-section-icon {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border-radius: 10px;
  color: var(--consumption-blue);
  background: var(--spd-p-info-bg);
  font-style: normal;
}

.consumption-stat-icon.is-confirmed,
.consumption-stat-icon.is-quantity {
  color: var(--consumption-green);
  background: var(--spd-p-success-bg);
}

.consumption-stat-icon.is-reversed {
  color: var(--spd-p-text-muted);
  background: var(--spd-p-bg-muted);
}

.consumption-saas-page .hospital-catalog-panel {
  box-sizing: border-box;
  min-width: 0;
  margin: 0;
  padding: 16px 18px 18px;
  border: 1px solid var(--consumption-border);
  border-radius: 10px;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-1);
}

/* 【已删除 · 科室消耗的区块标题样式】
   .consumption-section-title / .consumption-section-title > div /
   .consumption-section-title h3 / .consumption-section-description /
   .consumption-section-icon.is-history

   【根因】科室消耗页的标题块（「消耗记录」+ 说明文字）已按用户诉求删除
   （模板里改成 v-if="type !== 'consumption'"，页面直接进入
   「筛选 → 列表 → 分页」，与标准页一致），
   这些选择器在全站都找不到对应元素，属于死规则。
   `.consumption-section-icon` 的基础样式仍与 .consumption-stat-icon 共用，
   故只删掉 .is-history 这个变体（历史列表标题图标已不存在）。 */

.consumption-live-badge {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  margin-left: auto;
  padding: 5px 10px;
  border: 1px solid var(--spd-p-success-border);
  border-radius: 999px;
  color: var(--spd-p-success-text);
  background: var(--spd-p-primary-bg);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.consumption-live-badge > span {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--spd-p-success-text);
  box-shadow: var(--spd-p-shadow-1);
}

/* 【筛选栏根元素：不再套用 12 栏栅格】
   历史上这里给 <SpdFilterBar> 根元素写了
     display: grid; grid-template-columns: repeat(12, minmax(0, 1fr));
   这会把组件自身的 display: flex 布局整个替换掉：
   组件的 .spd-filter-bar__fields（auto-fit 栅格）被压成 12 条 106px 的窄轨道，
   字段只能落在唯一一条 1fr 轨道上 → 每个字段仅 106px 宽（低于 160px 下限），
   5 个字段全部竖着叠在一列里（用户报「筛选部分全部叠在一起了」）。

   现在字段排布完全交给 SpdFilterBar 自己的 .spd-filter-bar__fields
   （repeat(auto-fit, minmax(160px, 1fr))）按容器宽度自动换行。

   ---------------------------------------------------------------------
   【根因 · 筛选栏内边距被手写覆盖】
   `padding-top: 0` 这条是本页**手写覆盖**标准筛选栏内边距的元凶：
   .consumption-form-grid 这个类是通过 :class 直接挂在 <SpdFilterBar>
   **根元素**上的（不是挂在里面的字段栅格上），
   于是 `padding-top: 0` 把 styles/components/spd-filter-bar.css 里
   标准筛选栏的 `padding: 16px 18px` 的上内边距清成了 0
   → 筛选栏第一行标签紧贴上边框（实测 padding 变成 "0px 18px 16px"），
     整个筛选区看上去「上边被切掉一块」。

   【修法】把上内边距恢复成标准值（16px），
   不再手写覆盖组件的内边距 —— 内边距统一由
   styles/components/spd-filter-bar.css 提供。
   （外层 .consumption-entry-card 已经去边框，不再需要靠顶部分隔线
     来区分层次，因此这里也不需要 border-top。）
   ------------------------------------------------------------------- */
.consumption-saas-page .consumption-form-grid {
  /* 恢复标准筛选栏内边距（16px 18px）；不再手写覆盖组件内边距。 */
  padding: 16px 18px;
}

/* ---------------------------------------------------------------------
 * 【G4 / 筛选区不要两个边框】
 *
 * 现状：科室消耗的登记区被包在 .hospital-catalog-panel.consumption-entry-card 里，
 *       而 .hospital-catalog-panel 自身带 1px 边框 + 圆角 + 阴影，
 *       里面的 <SpdFilterBar> 又带 1px 边框 + 圆角
 *       → 用户看到的是「框里还有框」两层边框。
 *
 * 现在：登记区外层不再画边框 / 圆角 / 阴影 / 背景，
 *       只保留内边距与栅格间距；
 *       视觉边界完全交给筛选栏自己与下方表格卡片（两者是并列的兄弟节点，
 *       与标准页 PendingProductCatalogView 的结构一致）。
 * ------------------------------------------------------------------- */
.consumption-saas-page .consumption-entry-card {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
  padding: 0 !important;
  gap: 14px;
}

/* 登记区内的表格卡片与筛选栏之间保留外边距（标准页同样有这段留白）。 */
.consumption-saas-page .consumption-entry-card > .spd-filter-bar {
  margin-bottom: 16px;
}

/* ---------------------------------------------------------------------
 * 【标准化 · 消耗记录列表：单边框 + 与筛选栏的呼吸间距】
 *
 * 科室消耗去掉区块标题后，这一层外壳里只剩一张 .md-table-card，
 * 而 .hospital-catalog-panel 自身带 1px 边框 + 圆角 + 白底 + 浅阴影，
 * .md-table-card 又带 1px 边框，.ulc-table-wrap 再带 1px 边框
 * → 实测是**三层描边**（用户报「框套框」）。
 *
 * 现在与标准页「待审批目录」完全同构：
 *   · 外壳拍平（border/圆角/阴影/背景/内边距全清）
 *   · 只保留 .md-table-card 这一圈标准边框
 *   · 表格外壳 .ulc-table-wrap 的描边一并去掉（网格线保留）
 *   · 筛选栏与列表卡片之间留 16px 呼吸间距（同标准页）
 * ------------------------------------------------------------------- */
.consumption-saas-page .consumption-history-card {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
  gap: 0;
}

/* 表格外壳（.ulc-table-wrap）不再画第二圈框，只保留卡片那一圈。 */
.consumption-saas-page .consumption-history-card .ulc-table-wrap {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}

/* ---------------------------------------------------------------------
 * 【标准化 · 科室消耗：筛选栏标签与控件的间距（10px）】
 *
 * ⚠️ 这里**必须**用 :deep() 才能命中：
 *   .spd-filter-bar__fields 是 <SpdFilterBar> 组件**内部**的元素，
 *   它不会带父组件的 data-v-xxxx 属性；
 *   而 scoped CSS 编译后会把属性选择器加到**最后一个**复合选择器上，
 *   写成 `.consumption-form-grid .spd-filter-bar__fields > label[data-v-x]`
 *   时属性落在 label 上（label 是插槽内容，属父作用域，确实带属性），
 *   但中间的 .spd-filter-bar__fields 仍需匹配 —— 这条其实成立。
 *   真正空转的历史原因有二：
 *     ① 曾写成 `.consumption-form-grid > label`（直接子选择），
 *        而 label 实际在 .spd-filter-bar__fields 里 → 匹配不到；
 *     ② .spd-filter-bar__fields 上没有 data-v 属性，
 *        改用 :deep() 包裹后代部分即可稳定命中。
 *
 * 目标：标准筛选栏字段栅格是 `display: grid; gap: 5px`，
 *      标签文字与控件之间只有 5px，实测文字几乎贴着控件上边框
 *      （用户报「文字离边框的距离要加大」）。
 *      这里把本页的标签→控件间距放大到 10px：
 *        · 只加「标签与控件之间」的间距，栅格的行间距 / 列间距不变；
 *        · 标签字号、行高仍走标准令牌，不另立一套排版。
 *      ⚠️ 写在 label 上而不是 .spd-filter-bar__fields 上：
 *         后者是**栅格容器**，那里的 gap 是「行间距 + 列间距」，
 *         在那里加大会把整个字段栅格拉散，不是用户要的效果。
 * ------------------------------------------------------------------- */
.consumption-saas-page .consumption-form-grid :deep(.spd-filter-bar__fields > label) {
  min-width: 0;
  gap: 10px;
}

.consumption-saas-page .consumption-form-grid :deep(.spd-filter-bar__fields > label > span) {
  margin-bottom: 0;
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

/* 【筛选栏字段宽度】—— 由统一筛选栏组件 SpdFilterBar 的
   .spd-filter-bar__fields 栅格（auto-fit + minmax(160px, 1fr)）接管。
   历史上这里写的是 12 栏模型的 `grid-column: span N`：
   科室 span 3 / 库房 span 3 / 扫码识别耗材 span 6 / 数量 span 2 /
   高值唯一码 span 4。但统一筛选栏的字段栅格**没有 12 栏轨道**，
   span 只能落在唯一那一条 1fr 列上，于是 span 3 → 32px、span 4 → 48px，
   字段被压扁后标签换行、控件互相叠在一起（用户报「叠在一起了」）。
   现在统一交给 auto-fit 栅格按 160px 下限自动换行，
   全部字段宽度一致，不再出现 32px / 48px 的窄条。 */
.consumption-saas-page .consumption-form-grid input,
.consumption-saas-page .consumption-form-grid .el-select {
  width: 100%;
  border-color: var(--spd-p-field-border);
  /* 文字必须是**深色**令牌：此前写的是 --spd-p-field-disabled-border
     （浅色 #d5e0e5 一族），浅底 + 浅字根本看不清 —— 与用户报的
     「浅色背景搭配浅色文字看不清」是同一类问题。 */
  color: var(--spd-p-field-text);
  background-color: var(--spd-p-field-bg);
  transition: border-color 0.18s ease, box-shadow 0.18s ease;
}

.consumption-saas-page .consumption-form-grid input:focus,
.consumption-saas-page .consumption-form-grid .el-select:focus {
  border-color: var(--spd-p-field-focus-border);
  outline: 0;
  box-shadow: 0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring);
}

/* 【已移除】旧的 12 栏 span 声明
   （.consumption-grid-dept / -warehouse / -code / -resolved / -quantity / -unique）
   统一筛选栏 SpdFilterBar 的字段栅格是 auto-fit 模型（没有 12 栏轨道），
   继续写 `grid-column: span N !important` 会把字段压成 32px / 48px 窄条，
   导致筛选区叠在一起。现改为不写 span，由 auto-fit 按 160px 下限自动换行。 */

.consumption-saas-page .consumption-code-search {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
}

.consumption-saas-page .consumption-resolved {
  box-sizing: border-box;
  min-height: 40px;
  padding: 8px 12px;
  border: 1px solid var(--spd-p-success-border);
  border-left: 3px solid var(--consumption-green);
  border-radius: 8px;
  color: var(--spd-p-success-strong);
  background: var(--spd-p-primary-bg);
}

.consumption-saas-page .consumption-resolved small {
  color: var(--spd-p-success);
}

/* 【消耗登记】已消耗数量 / 还可消耗数量
   —— 两个数字来自后端账本，标签与数值用不同字重区分，
   数值使用等宽数字，避免跳动。 */
.consumption-saas-page .consumption-resolved-qty {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 20px;
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed var(--spd-p-success-border);
}

.consumption-saas-page .consumption-resolved-qty em {
  font-style: normal;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-strong);
  font-variant-numeric: tabular-nums;
}

/* 【消耗记录】登记 / 反消耗 / 红冲 三类结果的标签
   ---------------------------------------------------------------------
   用户报「记录类型的状态条的文字要居中」。
   现在这一列改用全站唯一的状态条组件 SpdStatusChip，
   它的几何 / 配色全部来自 styles/components/spd-status-chip.css，
   本身已经带 justify-content:center + text-align:center；
   这里只做两件事：
     1. 把状态条在单元格里水平居中（列已设 align="center"，
        再兜一层 margin 保险，避免 el-table 的 align 只作用于表头）；
     2. 不再自带底色 / 文字色 —— 配色交给状态条组件，
        避免本页另立一套「状态条配色」造成全站不一致。 */
.oc-consumption-record-type {
  margin: 0 auto;
  justify-content: center;
  text-align: center;
}

/* 【G5】反消耗确认弹窗使用全站标准组件 SpdConfirmDialog（视口居中），
   这里不需要额外的页面级覆盖。 */

.consumption-action-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--spd-p-bg-muted);
}

.consumption-action-hint {
  margin-right: auto;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.consumption-history-card .table-scroll {
  overflow: auto;
  border: 1px solid var(--spd-p-text);
  border-radius: var(--spd-radius-sm, 6px);
}

.consumption-history-table {
  min-width: 1050px;
}

.consumption-history-table thead th {
  height: 36px;
  padding: 9px 12px !important;
  border-bottom-color: var(--spd-p-border) !important;
  color: var(--spd-p-text-secondary) !important;
  background: var(--spd-p-bg-subtle) !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  white-space: nowrap;
}

.consumption-history-table tbody td {
  height: 40px;
  padding: 9px 12px !important;
  border-bottom-color: var(--spd-p-bg-muted) !important;
  color: var(--spd-p-text-secondary) !important;
  background: var(--spd-p-bg);
  font-size: var(--spd-font-size-base) !important;
  vertical-align: middle;
}

.consumption-history-table tbody tr:nth-child(even) td {
  background: var(--spd-p-row-stripe) !important;
}

.consumption-history-table tbody tr:hover td {
  background: var(--spd-p-info-bg) !important;
}

.consumption-history-table .muted-cell {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
  color: var(--spd-p-text-muted);
}

.consumption-history-table .row-actions button {
  color: var(--consumption-blue-deep);
}

.consumption-saas-page :deep(.pagination-controls) {
  margin-top: 12px;
}

@media (max-width: 1200px) {
  .consumption-saas-page .closure-stat-grid article {
    grid-column: span 6;
  }

  /* 筛选栏字段宽度在窄屏下同样交给统一筛选栏的 auto-fit 栅格，
     不再写 12 栏 span（见上文「已移除」的说明）。 */
}

@media (max-width: 760px) {
  .consumption-saas-page {
    gap: 12px;
    padding: 12px 12px 20px;
  }

  .consumption-saas-page .hospital-catalog-panel {
    padding: 14px;
  }

  .consumption-saas-page .closure-stat-grid article {
    grid-column: span 12;
  }

  .consumption-live-badge,
  .consumption-action-hint {
    display: none;
  }

  .consumption-action-row {
    align-items: stretch;
    flex-direction: column;
  }
}

/* =====================================================================
   结算对账 / 红冲管理 finance-settlement-page
   ---------------------------------------------------------------------
   统一使用 md-header 渐变页头（与 UDI / 高值耗材页面一致）。
   页面外壳 padding / gap 与 PDA / 召回 / 拣配配送对齐。
   顶部关闭业务统计卡（运营 KPI 与结算/财务场景不相关），查询/动作行
   也已隐藏——页面只剩 detail 列表。
   ===================================================================== */
.finance-settlement-page {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  max-width: none;
  gap: 14px !important;
  padding: 16px 20px 24px;
  background: var(--spd-p-bg) !important;
  background-image: none !important;
}

.finance-settlement-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

/* ---------- 结算 KPI 摘要卡：参考 UDI udi-summary 卡片化 ---------- */
.finance-settlement-page .settlement-kpi-card {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 0;
  padding: 4px 0;
  border: 1px solid var(--md-border-soft, var(--spd-p-border-subtle));
  border-radius: var(--spd-radius-md, 10px);
  background: var(--md-bg-card, var(--spd-p-bg));
  box-shadow: var(--spd-p-shadow-1);
  overflow: hidden;
}

.finance-settlement-page .settlement-kpi-item {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px 18px;
  border-right: 1px solid var(--md-border-soft, var(--spd-p-border-subtle));
}

.finance-settlement-page .settlement-kpi-item:last-child {
  border-right: 0;
}

.finance-settlement-page .settlement-kpi-item.is-amount {
  background: color-mix(in srgb, var(--spd-p-primary-strong) 4%, transparent);
}

.finance-settlement-page .settlement-kpi-item.is-amount .settlement-kpi-value {
  color: var(--spd-primary, var(--spd-p-primary-strong));
}

.finance-settlement-page .settlement-kpi-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: 8px;
  background: var(--md-bg-soft, var(--spd-p-bg-subtle));
  color: var(--spd-text-secondary, var(--spd-p-info));
  flex-shrink: 0;
}

.finance-settlement-page .settlement-kpi-icon.is-doc {
  background: var(--spd-p-info-bg);
  color: var(--spd-p-info);
}

.finance-settlement-page .settlement-kpi-icon.is-supplier {
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-info);
}

.finance-settlement-page .settlement-kpi-icon.is-qty {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-text);
}

.finance-settlement-page .settlement-kpi-icon.is-amount {
  background: color-mix(in srgb, var(--spd-p-primary-strong) 10%, transparent);
  color: var(--spd-primary, var(--spd-p-primary-strong));
}

.finance-settlement-page .settlement-kpi-item > div {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.finance-settlement-page .settlement-kpi-label {
  color: var(--md-text-secondary, var(--spd-text-secondary));
  /* 统计标签：--spd-font-size-sm（13/15/17px） */
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.finance-settlement-page .settlement-kpi-value {
  color: var(--spd-text-heading, var(--spd-p-text));
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
  line-height: var(--spd-lh-tight);
  font-variant-numeric: tabular-nums;
}

.finance-settlement-page .settlement-kpi-value small {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  /* 统计单位：--spd-font-size-xs（11/13/15px） */
  font-size: var(--spd-font-size-xs);
  font-weight: 400;
  margin-left: 2px;
}

.finance-settlement-page .settlement-kpi-hint {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  /* 口径说明：--spd-font-size-xs（11/13/15px） */
  font-size: var(--spd-font-size-xs);
  font-weight: 400;
  line-height: var(--spd-lh-base);
}

/* 表格卡片：与 KPI 卡一致的圆角/阴影 */
.finance-settlement-page > .finance-detail-card,
.finance-settlement-page > .hospital-catalog-panel {
  border-radius: var(--spd-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

/* ---------- 表格密度重写：紧凑单元格 + 紧凑堆叠 ---------- */
.finance-settlement-page .settlement-detail-table th,
.finance-settlement-page .settlement-detail-table td {
  padding: 7px 9px !important;
  /* T-02 结算明细表数据：--spd-font-size-base（14/16/18px） */
  font-size: var(--spd-font-size-base) !important;
  line-height: var(--spd-lh-tight) !important;
  border-color: var(--md-border-soft, var(--spd-p-border-subtle)) !important;
}

.finance-settlement-page .settlement-detail-table thead th {
  padding-block: 8px !important;
  background: var(--md-bg-soft, var(--spd-p-bg-subtle)) !important;
  box-shadow: var(--spd-p-shadow-1);
  color: var(--spd-text-secondary, var(--spd-p-info)) !important;
  /* L-03 / T-09 结算明细表头：--spd-font-size-table-head（14/16/18px） */
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  line-height: var(--spd-lh-tight) !important;
  letter-spacing: 0.1px;
  text-align: left !important;
  white-space: nowrap;
}

.finance-settlement-page .settlement-detail-table thead .settlement-col-document {
  background: var(--md-bg-soft, var(--spd-p-bg-subtle)) !important;
}

.finance-settlement-page .settlement-detail-table tbody tr:nth-child(even) {
  background: var(--spd-p-bg);
}

.finance-settlement-page .settlement-detail-table tbody tr:hover {
  /* 浅色悬停（此前误用近黑底，行悬停时文字几乎不可见） */
  background: var(--spd-p-primary-bg);
}

.finance-settlement-page .settlement-detail-table tbody tr:hover .settlement-col-document {
  background: var(--spd-p-primary-bg);
}

/* ---------- 数字列：居中 + 等宽数字 ----------
   与统一列表标准一致：金额 / 数量类单元格与普通列一样**居中**，
   数字使用等宽字体便于纵向比对。
   具体样式统一由 styles/list/unified-list.css 的 .ulc-number 提供，
   这里不再重复定义，避免各页面出现不同的对齐口径。 */

/* 单元格内堆叠：间距收敛
   长文本超宽自动换行，不做省略号截断（列表页统一标准 1.4）。 */
.finance-settlement-page .settlement-cell-stack {
  gap: 2px !important;
  line-height: var(--spd-lh-tight) !important;
}

.finance-settlement-page .settlement-cell-stack > strong {
  font-weight: 600 !important;
  color: var(--spd-text-primary, var(--spd-p-text)) !important;
  /* L-04 结算明细主字段：--spd-font-size-base（14/16/18px） */
  font-size: var(--spd-font-size-base) !important;
  line-height: var(--spd-lh-tight) !important;
  white-space: normal;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.finance-settlement-page .settlement-cell-meta {
  color: var(--md-text-muted, var(--spd-p-neutral)) !important;
  /* L-05 结算明细元信息：--spd-font-size-xs（11/13/15px） */
  font-size: var(--spd-font-size-xs) !important;
  font-weight: 400;
  white-space: normal;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.finance-settlement-page .settlement-policy-list > span,
.finance-settlement-page .settlement-code-list > span {
  /* L-09 结算策略说明：--spd-font-size-xs（11/13/15px） */
  font-size: var(--spd-font-size-xs) !important;
  line-height: var(--spd-lh-tight) !important;
}

.finance-settlement-page .settlement-policy-list b,
.finance-settlement-page .settlement-code-list b {
  color: var(--md-text-muted, var(--spd-p-neutral)) !important;
  /* L-08 结算策略标记：--spd-font-size-xs（11/13/15px）
     原为 10.5px，低于全站 11px 下限，现已统一到 --spd-font-size-xs */
  font-size: var(--spd-font-size-xs) !important;
  font-weight: 600 !important;
  line-height: var(--spd-lh-tight) !important;
}

.finance-settlement-page .settlement-policy-list small {
  color: var(--md-text-muted, var(--spd-p-neutral)) !important;
  /* L-09 结算策略说明：--spd-font-size-xs（11/13/15px）
     原为 10.5px，低于全站 11px 下限，现已统一到 --spd-font-size-xs */
  font-size: var(--spd-font-size-xs) !important;
}

.finance-settlement-page .settlement-code-list {
  font-family: var(--spd-font-family-mono);
  /* L-07 结算编码列表（等宽）：--spd-font-size-xs（11/13/15px） */
  font-size: var(--spd-font-size-xs) !important;
  font-variant-numeric: tabular-nums;
}

/* 金额列突出 */
.finance-settlement-page .amount-cell {
  color: var(--spd-primary, var(--spd-p-primary-strong)) !important;
  font-weight: 700 !important;
  /* L-06 结算金额：--spd-font-size-base（14/16/18px） */
  font-size: var(--spd-font-size-base) !important;
  font-variant-numeric: tabular-nums;
}

.finance-settlement-page .numeric-cell {
  /* L-12 结算数值单元格：--spd-font-size-base（14/16/18px） */
  font-size: var(--spd-font-size-base) !important;
  font-variant-numeric: tabular-nums;
}

/* 列宽微调：粘性首列更紧凑 */
.finance-settlement-page .settlement-detail-table .settlement-col-document {
  width: 170px !important;
  min-width: 170px !important;
  max-width: 170px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-location {
  width: 200px !important;
  min-width: 200px !important;
  max-width: 200px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-product {
  width: 240px !important;
  min-width: 240px !important;
  max-width: 240px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-spec {
  width: 170px !important;
  min-width: 170px !important;
  max-width: 170px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-manufacturer {
  width: 220px !important;
  min-width: 220px !important;
  max-width: 220px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-supplier {
  width: 200px !important;
  min-width: 200px !important;
  max-width: 200px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-policy {
  width: 200px !important;
  min-width: 200px !important;
  max-width: 200px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-trace {
  width: 280px !important;
  min-width: 280px !important;
  max-width: 280px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-finance {
  width: 200px !important;
  min-width: 200px !important;
  max-width: 200px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-time {
  width: 220px !important;
  min-width: 220px !important;
  max-width: 220px !important;
}

.finance-settlement-page .settlement-detail-table .settlement-col-status {
  width: 96px !important;
  min-width: 96px !important;
  max-width: 96px !important;
}

.finance-settlement-page .settlement-detail-table .numeric-cell {
  width: 96px !important;
  min-width: 96px !important;
  max-width: 96px !important;
}

.finance-settlement-page .settlement-detail-table .numeric-cell.settlement-col-package {
  width: 170px !important;
  min-width: 170px !important;
  max-width: 170px !important;
}

/* 滚动容器上限，避免超长明细把整页拉得很高 */
.finance-settlement-page .settlement-detail-scroll {
  max-height: min(72vh, 820px);
  overflow: auto;
  border: 1px solid var(--md-border-soft, var(--spd-p-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
}

/* =====================================================================
   高值耗材计费操作 high-value-operation-page
   ---------------------------------------------------------------------
   作为收费耗材明细查询（HighValueChargeDetailView）的子页面，
   页头沿用 md-header 渐变设计语言（与父页面 HighValueChargeDetailView
   完全一致），但页面外壳 padding / gap 收紧到与其他业务页面对齐。
   通用运营 KPI 卡关闭（缺货任务 / 待签收 / 消耗 / 风险 与高值计费
   操作场景不相关），右侧"绑定患者 / 计费回传"动作入口通过
   hospital-action-row 保留。
   ===================================================================== */
.high-value-operation-page {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  max-width: none;
  gap: 14px !important;
  padding: 16px 20px 24px;
}

.high-value-operation-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

.high-value-operation-page > .hospital-catalog-panel {
  border-radius: var(--spd-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

/* =====================================================================
   PDA 离线补传 pda-offline-page / 召回隔离 recall-isolation-page
   ---------------------------------------------------------------------
   这两页此前没有页面级 modifier class，导致外壳退回 .purchase-page 的
   padding: 0，内容直接贴住内容区左上边框。补上与其他页面一致的
   16px 20px 24px 页面边距 + 14px 间距。
   ===================================================================== */
.pda-offline-page,
.recall-isolation-page {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  max-width: none;
  gap: 14px !important;
  padding: 16px 20px 24px;
}

/* 与 shortage / delivery 一致：md 页头补圆角 */
.pda-offline-page > .md-header,
.recall-isolation-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

/* =====================================================================
   召回与隔离 / PDA 离线记录 / 结算对账 / 红冲管理
   ---------------------------------------------------------------------
   【标准化 · 筛选区与列表之间不要「嵌套边框」】
   这四页的筛选区（SpdFilterBar）与列表卡片（MdDataTableCard）
   都被包在同一个 .hospital-catalog-panel 外壳里，而外壳自带
   1px 边框 + 圆角 + 白底 + 浅阴影（全局 styles/main.css、
   styles/spd-override.css、styles/theme.css 均带 !important），
   内层的筛选栏与列表卡片又各自带一圈边框
   → 实测是「框里还有框」的多层描边（用户报「框套框」）。

   【修法】与标准页「待审批目录」（.approval-list-card 拍平）
   及本页「科室消耗」（.consumption-history-card 拍平）完全同构：
     · 外壳拍平：border / 圆角 / 阴影 / 底色 / 内边距全清，
       视觉边界完全交给内层的筛选栏与列表卡片；
     · 只保留 .md-table-card 与 .spd-filter-bar 各自那一圈标准边框；
     · 表格外壳 .ulc-table-wrap 不再画第二圈框（表格网格线保留）；
     · 筛选栏与列表卡片之间留 16px 呼吸间距（同标准页）。

   ⚠️ 特异度说明：全局 .hospital-catalog-panel 的边框 / 底色 / 阴影
      都带 !important，本页这条覆盖同样带 !important，
      靠「.recall-isolation-page > .hospital-catalog-panel」(0,2,0)
      > 全局的 (0,1,0) 稳压。
   ===================================================================== */
.recall-isolation-page > .hospital-catalog-panel,
.pda-offline-page > .hospital-catalog-panel,
.finance-settlement-page > .hospital-catalog-panel {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
  gap: 0;
}

/* 表格外壳不再画第二圈框，只保留列表卡片那一圈。 */
.recall-isolation-page > .hospital-catalog-panel .ulc-table-wrap,
.pda-offline-page > .hospital-catalog-panel .ulc-table-wrap,
.finance-settlement-page > .hospital-catalog-panel .ulc-table-wrap {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}

/* 筛选栏与列表卡片之间的呼吸间距（标准页口径 16px）。 */
.recall-isolation-page > .hospital-catalog-panel .spd-filter-bar,
.pda-offline-page > .hospital-catalog-panel .spd-filter-bar,
.finance-settlement-page > .hospital-catalog-panel .spd-filter-bar {
  margin-bottom: 16px;
}

/* ---------------------------------------------------------------------
 * 【标准化 · 结算 / 红冲的筛选区外壳】
 *
 * 结算对账与红冲管理的筛选区被包在 .settlement-query 里，
 * 而 .settlement-query 之前带 12px/16px 内边距 —— 筛选栏因此
 * 被「内缩」在面板里，与标准页（筛选栏直接坐在页面底色上）不一致。
 * 现在把这一层也拍平：内边距清零，只保留筛选栏自己那一圈，
 * 间距交给上面那条 margin-bottom: 16px。
 * ------------------------------------------------------------------- */
.finance-settlement-page .settlement-query {
  padding: 0 !important;
  background: transparent !important;
}

/* 红冲管理的列表面板沿用列表卡片自身圆角边框，不再叠加通用面板外框。 */
.finance-settlement-page > .hospital-catalog-panel:has(> .md-table-card) {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
  gap: 0;
}

.red-flush-detail-summary {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
  margin-bottom: 16px;
  padding: 14px 16px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg-subtle, var(--spd-p-bg));
}
.red-flush-detail-summary > div {
  display: grid;
  gap: 4px;
  min-width: 0;
}
.red-flush-detail-summary span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}
.red-flush-detail-summary strong {
  overflow-wrap: anywhere;
}

/* ---------------------------------------------------------------------
 * 【红冲消耗弹窗】表单排版
 *
 * 弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）由
 * frontend/src/components/common/BaseModal.vue 统一提供，
 * 这里只描述**内容**的排版规则。
 * ------------------------------------------------------------------- */
.oc-red-flush-consume-form {
  display: grid;
  gap: 12px;
}

.oc-red-flush-consume-form label {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.oc-red-flush-consume-form label > span {
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  line-height: var(--spd-lh-base);
}

.oc-red-flush-consume-hint {
  margin: 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
}

/* =====================================================================
   补货任务 shortage-task-page
   ---------------------------------------------------------------------
   范围：仅 type === 'shortage'（补货任务 / 缺货提醒共用同一 type）。
   拣配配送、科室请领、科室消耗、红冲、结算对账、召回等页面沿用原样。

   与采购管理 / 收货验收 / 库存管理 / 库存流水 统一到 md 设计语言：
   1. 页面级 gap / padding 收紧
   2. 业务动作卡片与列表卡片统一 md 卡片外观
   3. 查询区紧凑化（控件 30px、标签 12px）
   4. 表格 md 密度：表头 12px / 9px 12px，表体 13px / 8px 12px
   5. 列表滚动区加上限并 sticky 表头

   优先级：.master-table 的 padding / font-size / color 由
   spd-override.css 以 !important 统一设定，覆盖时加
   .shortage-task-page 前缀提高特指度。
   ===================================================================== */

/* ---------- 页面外壳 ---------- */
.shortage-task-page {
  gap: 16px !important;
  padding: 16px 20px 24px;
  background: var(--spd-p-bg, #fff) !important;
  background-image: none !important;
  justify-content: flex-start;
  align-content: start;
}

.shortage-task-page > .replenishment-page-title {
  display: block;
  flex: none;
  margin: 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-2xl);
  line-height: 1.3;
}

.shortage-task-page > .hospital-catalog-panel.shortage-filter-panel {
  flex: 0 0 auto !important;
  min-height: 0 !important;
}

/* 列表卡片吃掉筛选区以下的剩余高度，分页条因此始终贴在卡片/视口右下角，
   不需要滚动到页面底部才能看到；表格自身通过 :max-height 在卡片内滚动。 */
.shortage-task-page > .hospital-catalog-panel.shortage-list-panel {
  flex: 1 1 0% !important;
  min-height: 0 !important;
  display: flex;
  flex-direction: column;
}

.shortage-list-panel :deep(.md-table-card) {
  flex: 1 1 0% !important;
  min-height: 0 !important;
  display: flex;
  flex-direction: column;
}

.shortage-list-panel :deep(.md-table-wrap) {
  flex: 1 1 0% !important;
  min-height: 0 !important;
  display: flex;
  flex-direction: column;
}

.shortage-list-panel :deep(.md-table-wrap > .ulc-table-wrap) {
  flex: 1 1 0% !important;
  min-height: 0 !important;
  display: flex;
  flex-direction: column;
}

.shortage-list-panel :deep(.md-table-toolbar) {
  flex: 0 0 auto !important;
  padding: 10px 16px;
}

.shortage-list-panel :deep(.md-pagination) {
  flex: 0 0 auto !important;
  position: fixed;
  right: 21px;
  bottom: 25px;
  z-index: 20;
  width: 1538px;
  max-width: calc(100vw - 42px);
  border: 1px solid var(--spd-p-border);
  border-radius: 0 0 var(--spd-p-radius-md, 10px) var(--spd-p-radius-md, 10px);
  background: var(--md-bg-card, var(--spd-p-bg));
  box-shadow: 0 -4px 12px rgba(15, 44, 56, 0.06);
  padding: 8px 16px;
}

/* 面包屑在 md 体系里由 MdPageHeader 承担，这里隐藏（仅兜底） */
.shortage-task-page > .breadcrumb-line {
  display: none;
}

/* 顶部条直接用 MdPageHeader 组件渲染，与采购管理 / 收货验收 /
   库存管理 / 库存交易流水完全一致：
   渐变底 + 白色标题 + 白色副标题 + 主色描边，无需在此覆盖样式。
   这里仅做圆角对齐，保证页面 rhythm 与其他页面相同。 */
.shortage-task-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

/* ---------- 统计卡：保留现状，仅对齐 md 圆角/边框 ---------- */
.shortage-task-page > .closure-stat-grid {
  gap: 12px !important;
}

.shortage-task-page > .closure-stat-grid article {
  padding: 14px 16px;
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

.shortage-task-page > .closure-stat-grid article span {
  color: var(--md-text-secondary, var(--spd-text-secondary));
  font-size: var(--spd-font-size-sm);
}

.shortage-task-page > .closure-stat-grid article strong {
  color: var(--md-text-heading, var(--spd-text-heading));
  font-size: var(--spd-font-size-2xl);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

/* ---------- 卡片通用 ---------- */
.shortage-task-page > .hospital-catalog-panel,
.shortage-task-page > .hospital-action-row {
  gap: 12px;
  padding: 14px 16px 16px;
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

/* ---------- 筛选区：不要「框套框」 ----------
   【根因】补货任务的筛选栏被包在 .hospital-catalog-panel 里，
   而 .hospital-catalog-panel 在全局样式里自带
   1px 边框 + 圆角 + 白底 + 浅阴影 + 18px/20px 内边距
   （styles/main.css、styles/master-data/master-data-all.override.css、
   styles/master-data/master-data-list.override.css、styles/theme.css），
   里面的 <SpdFilterBar> 又自带 1px 边框 + 圆角
   → 用户看到的是「框里还有框」两层描边（用户报「框套框」）。

   【修法】把筛选区这一层外壳拍平：
     · border: 0        → 去掉外圈描边，只剩筛选栏自己那一圈
     · box-shadow: none → 去掉外壳阴影
     · background       → 透明，不再出现「卡片里的卡片」底色差
     · padding: 0       → 内边距交给 .spd-filter-bar 自己
   筛选栏因此**直接坐在页面底色上**，与标准页「待审批目录」
   （.approval-list-card 同样拍平）的结构完全一致。

   ⚠️ 特异度说明：全局 .hospital-catalog-panel 的边框/底色/阴影都带
   !important，本页这条覆盖同样带 !important，靠
   「.shortage-task-page > .hospital-catalog-panel.shortage-filter-panel」
   这一层的更高特指度稳压（(0,3,0) > 全局的 (0,1,0)）。

   ⚠️ 只拍平**筛选区**这一层外壳；下方「业务单据」列表面板保持
   卡片外观不变（它需要与上方筛选栏明确区分）。 */
.shortage-task-page > .hospital-catalog-panel.shortage-filter-panel {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
  gap: 0;
}

/* ---------- 列表面板：单边框（只保留 .md-table-card 那一圈） ----------
   用户报「补货任务……不要双层边框」。
   与筛选区同理，下方「业务单据」列表面板原本也是
   「外壳 1px 边框 + .md-table-card 1px 边框 + .ulc-table-wrap 1px 边框」
   三层描边；现在外壳与表格外壳一并拍平，
   只留 .md-table-card 这一圈标准边框（与标准页「待审批目录」一致）。 */
.shortage-task-page > .hospital-catalog-panel.shortage-list-panel {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
  gap: 0;
}

.shortage-task-page > .hospital-catalog-panel.shortage-list-panel .ulc-table-wrap {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}

.shortage-task-page .section-title h3 {
  color: var(--md-text-heading, var(--spd-text-heading));
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
}

.shortage-task-page .section-title svg {
  color: var(--md-primary, var(--spd-primary));
}

/* ---------- 动作条 ----------
   【标准化 T1】原「业务动作」面板（.spd-action-bar）已整体删除：
   它的按钮已移入各列表的 MdDataTableCard #toolbar，与「列设置」同一行。
   这里只保留「拣配提示文案」的样式：它现在位于列表工具条内，
   靠左排布并允许换行，避免把「列设置」挤出可视区。 */
.delivery-acceptance-page .md-table-toolbar .delivery-action-hint {
  max-width: 640px;
  margin-right: auto;
  color: var(--md-text-secondary, var(--spd-text-secondary));
  font-size: var(--spd-font-size-sm);
  font-variant-numeric: tabular-nums;
}

/* ---------- 表单区 ----------
   已统一改用 SpdFilterBar 组件，控件高度走 --spd-p-field-height，
   列数 / 换行规则 / 标签排版全部由
   styles/components/spd-filter-bar.css 的「标准规则」统一控制。 */

/* ---------- 动作按钮行 ----------
   master-data-all.override.css 的 .hospital-action-row 带 !important
   （min-height 48px + --spd-bg-page 背景），这里统一到 md 规格。 */
.shortage-task-page .hospital-action-row {
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-height: 0 !important;
  background: var(--md-bg-muted, var(--spd-p-row-stripe)) !important;
  border: 1px solid var(--md-border-soft, var(--spd-border-subtle)) !important;
  border-radius: var(--md-radius, 6px) !important;
  padding: 10px 12px !important;
}

.shortage-task-page .hospital-action-row .btn {
  min-height: 30px;
  padding: 0 12px;
  font-size: var(--spd-font-size-base);
}

.shortage-task-page .hospital-action-row .btn svg {
  width: 15px;
  height: 15px;
  flex-shrink: 0;
}

/* ---------- 列表表格 ---------- */
/* 全局 `.table-scroll, ...` 设 border-radius:10px，需同特指度覆盖。 */
.shortage-task-page > .hospital-catalog-panel .table-scroll,
.shortage-task-page .table-scroll {
  max-height: max(300px, calc(100dvh - 420px));
  overflow: auto;
  border: 1px solid var(--md-border-soft, var(--spd-border-subtle)) !important;
  border-radius: var(--md-radius, 6px) !important;
  background: var(--md-bg-card, var(--spd-p-bg));
  scrollbar-width: thin;
  scrollbar-color: var(--md-border, var(--spd-border-default)) transparent;
}

.shortage-task-page .table-scroll::-webkit-scrollbar {
  width: 8px;
  height: 8px;
}

.shortage-task-page .table-scroll::-webkit-scrollbar-thumb {
  background: var(--md-border, var(--spd-border-default));
  border-radius: 4px;
}

.shortage-task-page .purchase-table,
.shortage-task-page .purchase-detail-table {
  min-width: 100%;
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: var(--spd-font-size-base) !important;
}

.shortage-task-page .purchase-table thead th,
.shortage-task-page .purchase-detail-table thead th {
  position: sticky;
  top: 0;
  z-index: 3;
  padding: 9px 12px !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  letter-spacing: 0.2px;
  white-space: nowrap;
  color: var(--md-text-heading) !important;
  background: var(--spd-p-bg-subtle) !important;
  border-bottom: 1px solid var(--md-border, var(--spd-border-default)) !important;
}

.shortage-task-page .purchase-table tbody td,
.shortage-task-page .purchase-detail-table tbody td {
  padding: 8px 12px !important;
  font-size: var(--spd-font-size-base) !important;
  color: var(--md-text) !important;
  border-bottom: 1px solid var(--md-border-soft, var(--spd-border-subtle)) !important;
  vertical-align: middle;
}

.shortage-task-page .purchase-table tbody tr:nth-child(even) td,
.shortage-task-page .purchase-detail-table tbody tr:nth-child(even) td {
  background: var(--md-bg-muted, var(--spd-p-row-stripe)) !important;
}

.shortage-task-page .purchase-table tbody tr:hover td,
.shortage-task-page .purchase-detail-table tbody tr:hover td {
  background: var(--md-primary-soft, var(--spd-p-primary-bg)) !important;
}

/* 单据号等宽、数量金额右对齐 */
.shortage-task-page .purchase-table tbody td:first-child,
.shortage-task-page .purchase-detail-table tbody td:first-child {
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-xs) !important;
  color: var(--md-text-heading) !important;
  white-space: nowrap;
}

/* ---------- 状态徽标 ----------
   列表状态条已统一迁移到通用组件 <SpdStatusChip>
   （styles/components/spd-status-chip.css）：几何（高度 / 内边距 / 圆角）
   与浅色底 + 深色字配色全部由令牌统一提供，本页不再写局部覆盖。 */

.shortage-task-page .muted-cell {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 2px;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  /* 辅助层说明：--spd-font-size-xs（11/13/15px） */
  font-size: var(--spd-font-size-xs);
  line-height: var(--spd-lh-tight);
}

/* ---------- 加载 / 空状态 ---------- */
.shortage-task-page .approval-empty {
  padding: 48px 16px !important;
  text-align: center;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-base);
}

/* ---------- 提示条 ---------- */
.shortage-task-page .inline-message {
  margin: 0;
  padding: 10px 14px;
  border: 1px solid var(--spd-primary-border);
  border-radius: var(--md-radius, 6px);
  color: var(--spd-primary-text);
  background: var(--spd-primary-bg);
  font-size: var(--spd-font-size-sm);
}

/* ---------- 响应式 ---------- */
@media (max-width: 760px) {
  .shortage-task-page {
    padding: 12px 12px 20px;
  }

  .shortage-task-page > .hospital-catalog-panel .table-scroll {
    max-height: max(240px, calc(100dvh - 380px));
  }
}

/* ---------- 拣配配送：响应式 ---------- */
@media (max-width: 760px) {
  .delivery-acceptance-page {
    padding: 12px 12px 20px;
  }

  .delivery-acceptance-page .delivery-workspace-card {
    padding: 0;
  }

  .delivery-acceptance-page .delivery-action-row {
    align-items: stretch;
    flex-direction: column;
  }

  .delivery-acceptance-page .delivery-action-hint {
    margin-right: 0;
  }

  .delivery-acceptance-page .delivery-action-row .btn {
    width: 100%;
  }

  .delivery-acceptance-page .picking-panel .table-scroll {
    max-height: max(240px, calc(100dvh - 420px));
  }
}
.delivery-tabs {
  padding-bottom: 8px;
  border-bottom: 1px solid var(--spd-border-subtle);
}

.delivery-tabs button {
  position: relative;
  min-height: 38px;
  padding-inline: 16px;
  border: 0;
  background: transparent;
}

.delivery-tabs button.active {
  background: var(--subnav-btn-active-bg);
  color: var(--tech-blue);
}

.delivery-tabs button.active::after {
  position: absolute;
  inset: auto 12px -5px;
  height: 2px;
  background: currentColor;
  content: '';
}

.delivery-confirmation-panel .master-table thead th {
  padding: 9px 12px !important;
  background: var(--inventory-table-heading-bg) !important;
}

.delivery-confirmation-panel .master-table tbody td {
  padding: 8px 12px !important;
}

.delivery-confirmation-panel .master-table tbody tr:nth-child(even) td {
  background: var(--md-bg-muted) !important;
}

/* 补货任务工具条：智能补货分析与列设置同靠左侧并排（用户要求列设置也放左边） */
.replenishment-list-meta {
  display: flex;
  align-items: center;
  gap: 8px;
}
.shortage-task-page .ulc-col-settings,
.replenishment-analysis-error {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.shortage-list-panel :deep(.md-table-toolbar-main) { flex: 1; }
.replenishment-analysis-table-wrap {
  border: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}
.replenishment-analysis-qty { gap: 4px; }
.replenishment-qty-input { width: 110px; }
.replenishment-qty-input :deep(.el-input__wrapper) { border-radius: 6px; }
.replenishment-document-no { font-weight: 700; font-variant-numeric: tabular-nums; }
.replenishment-task-empty {
  display: grid;
  justify-items: center;
  gap: 8px;
  padding: 20px;
  color: var(--spd-p-text-secondary);
}
.replenishment-detail-grid > div {
  min-width: 0;
  padding: 8px 12px;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 6px;
}
.replenishment-detail-wide { grid-column: 1 / -1; }
.replenishment-detail-quantity {
  background: var(--spd-p-primary-bg);
  font-weight: 700;
}
.replenishment-quantity { gap: 3px; line-height: 1.35; }
.replenishment-quantity strong { font-variant-numeric: tabular-nums; }
.replenishment-quantity-note {
  display: block;
  max-width: 100%;
  white-space: normal;
  overflow-wrap: anywhere;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
}
.shortage-task-page .shortage-list-panel :deep(.el-table__body td.el-table__cell) {
  padding-block: 8px !important;
}
.replenishment-analysis-heading p,
.replenishment-analysis-heading h3 { margin: 0; }
.replenishment-analysis-heading p {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  margin-bottom: 4px;
}
.replenishment-analysis-heading h3 {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-xl);
}
.replenishment-analysis-meta {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0;
  margin: 0 0 12px;
  padding: 0;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
}
.replenishment-analysis-meta div { padding: 8px 12px; }
.replenishment-analysis-meta div + div { border-inline-start: 1px solid var(--spd-p-border-subtle); }
.replenishment-analysis-meta dt { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); }
.replenishment-analysis-meta dd { margin: 4px 0 0; font-weight: 600; }
.replenishment-analysis-error {
  margin: 0 0 12px;
  min-height: 44px;
  padding: 6px 10px;
  border: 1px solid var(--spd-p-danger-border);
  border-radius: 8px;
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
}
.replenishment-analysis-error span { flex: 1; }
.replenishment-analysis-empty {
  display: grid;
  justify-items: center;
  gap: 8px;
  padding: 36px 12px;
  color: var(--spd-p-text-secondary);
}
.replenishment-analysis-empty strong { color: var(--spd-p-text); }
@media (max-width: 600px) {
  .replenishment-analysis-meta { grid-template-columns: 1fr; }
  .replenishment-analysis-meta div + div { border-inline-start: 0; border-top: 1px solid var(--spd-p-border-subtle); }
}


.picking-card-heading { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.picking-card-heading h3 { margin: 0; font-size: var(--spd-font-size-base); }
.picking-card-heading small { color: var(--spd-p-text-secondary); }
.picking-panel--requisition :deep(.md-table-toolbar-main),
.picking-panel--loose :deep(.md-table-toolbar-main) { flex: 1; justify-content: space-between; }
.picking-counts { display: flex; flex-wrap: wrap; gap: 6px; }
.picking-counts .md-chip { min-height: 26px; background: var(--spd-p-bg); }
.delivery-acceptance-page .delivery-section-title { padding-block: 0; border-bottom: 0; }
.picking-panel--requisition :deep(.el-table__header th.el-table__cell),
.picking-panel--loose :deep(.el-table__header th.el-table__cell) { padding-block: 7px !important; }
.picking-panel--requisition :deep(.el-table__header th.el-table__cell:last-child),
.picking-panel--loose :deep(.el-table__header th.el-table__cell:last-child) {
  background: var(--ulc-primary, var(--spd-p-primary)) !important;
  color: var(--spd-c-text-on-primary) !important;
}
.picking-panel--requisition :deep(.el-table__header th.el-table__cell:last-child .cell),
.picking-panel--loose :deep(.el-table__header th.el-table__cell:last-child .cell) {
  color: inherit !important;
}
.picking-panel--requisition :deep(.el-table__body td.el-table__cell),
.picking-panel--loose :deep(.el-table__body td.el-table__cell) { padding-block: 8px !important; }
.picking-panel--requisition .ulc-cell-stack,
.picking-panel--loose .ulc-cell-stack { gap: 3px; line-height: 1.35; }
.picking-panel--requisition :deep(.el-table__body td .cell .picking-single-line) {
  display: block;
  min-width: 0;
  max-width: 100%;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  font-variant-numeric: tabular-nums;
}
.picking-panel--requisition .picking-time, .picking-panel--requisition strong.picking-single-line { font-size: var(--spd-font-size-sm); }
.picking-panel--requisition :deep(.el-table__body td .cell .ulc-cell-stack) { gap: 2px; }
.picking-panel--requisition :deep(.el-table__body td .cell .muted-cell) { font-size: var(--spd-font-size-sm); }
.picking-panel--loose .stocktaking-qty-input { text-align: right; font-variant-numeric: tabular-nums; }
.picking-select { display: inline-flex; align-items: center; gap: 4px; min-height: 26px; padding: 2px 8px; border: 1px solid var(--spd-p-primary-border); border-radius: 4px; }
.picking-select:disabled {
  opacity: 0.55;
  border-color: var(--spd-p-border);
  background: var(--spd-p-bg-muted);
  color: var(--spd-p-text-secondary);
  cursor: not-allowed;
}

.consumption-saas-page { justify-content: flex-start; }
.consumption-page-heading,
.consumption-card-heading {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.consumption-page-heading h2,
.consumption-card-heading h3 {
  margin: 0;
  color: var(--spd-p-text-strong);
}
.consumption-page-heading h2 { font-size: var(--spd-font-size-xl); }
.consumption-card-heading h3 { font-size: var(--spd-font-size-base); }
.consumption-card-heading small { color: var(--spd-p-text-secondary); }

/* 科室消耗：登记区保持内容高度；消耗记录列表吃掉剩余高度，
   让列表一直铺到内容区底部（不再停在内容高度、下方留白）。 */
.consumption-saas-page {
  display: flex !important;
  flex-direction: column !important;
  min-height: 0;
}
.consumption-saas-page > .hospital-catalog-panel.consumption-entry-card {
  flex: 0 0 auto !important;
}
.consumption-saas-page > .hospital-catalog-panel.consumption-history-card,
.consumption-history-card :deep(.md-table-card),
.consumption-history-card :deep(.md-table-wrap),
.consumption-history-card :deep(.ulc-table-wrap) {
  flex: 1 1 0 !important;
  min-height: 0 !important;
}
.consumption-saas-page > .hospital-catalog-panel.consumption-entry-card {
  gap: 0;
  border: 1px solid var(--spd-p-border) !important;
  border-radius: 8px !important;
  background: var(--spd-p-bg) !important;
}
.consumption-entry-card > .consumption-card-heading {
  padding: 12px 16px;
  border-bottom: 1px solid var(--spd-p-border);
}
.consumption-saas-page .consumption-entry-card > .consumption-form-grid {
  margin: 0;
  border: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}
.consumption-form-grid :deep(.spd-filter-bar__fields) { gap: 12px 16px; }
.consumption-form-grid :deep(.spd-filter-bar__actions) { display: none !important; }
.consumption-form-grid .consumption-code-search { gap: 6px; }
.consumption-scan-field { grid-column: span 1; }
.consumption-resolved-field { order: 1; grid-column: 1 / -1; }
.consumption-filter-actions {
  grid-column: span 2;
  align-self: end;
  display: flex;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}
.consumption-history-card :deep(.md-table-toolbar-main) { flex: 1; justify-content: space-between; }
.consumption-history-card :deep(.md-pagination) { border-top: 1px solid var(--spd-p-border); }
.consumption-history-card :deep(.el-table__body td.el-table__cell) {
  height: 52px !important;
  padding-block: 4px !important;
}
/* 科室消耗：列表占满剩余高度，操作列保持与行一致的底色（不出现灰色块）。
   斑马纹由 el-table 的 stripe 写在 --el-fill-color-lighter 上，
   固定列又会 background: inherit 继承这份灰底，因此这里把操作列
   与斑马纹行统一回白底，只保留边框和 hover 高亮。 */
.consumption-history-card :deep(.el-table__body tr.el-table__row--striped td.el-table__cell) {
  background: var(--spd-p-bg) !important;
}
.consumption-history-card :deep(.el-table__body td.el-table-fixed-column--right) {
  background: var(--spd-p-bg) !important;
}
/* 操作列左缘的灰色来自 Element Plus 固定列的 10px 内阴影
   （td.is-first-column::before 的 inset box-shadow），
   不是单元格底色。这里去掉阴影，只保留列边框。 */
.consumption-history-card :deep(.el-table td.el-table-fixed-column--right.is-first-column::before),
.consumption-history-card :deep(.el-table th.el-table-fixed-column--right.is-first-column::before) {
  box-shadow: none !important;
}
.consumption-history-card :deep(.el-table__body tr:hover > td.el-table__cell),
.consumption-history-card :deep(.el-table__body tr:hover > td.el-table-fixed-column--right) {
  background: var(--ulc-row-hover, var(--spd-p-primary-bg)) !important;
}
@media (max-width: 520px) {
  .consumption-saas-page .consumption-form-grid :deep(.spd-filter-bar__fields) {
    grid-template-columns: minmax(0, 1fr);
  }
  .consumption-form-grid :is(.oc-unique-code, .consumption-filter-actions) { grid-column: 1 / -1; }
}


/* ===== 科室消耗标准化（追加覆盖）：白底单边框、登记区与记录区拆清 ===== */
.consumption-saas-page .consumption-form-grid {
  background: var(--spd-p-bg, #fff) !important;
  border: 0 !important;
  box-shadow: none !important;
  padding: 12px 16px !important;
}
.consumption-saas-page .consumption-form-grid :deep(.spd-filter-bar__actions) { display: flex !important; }
.consumption-saas-page .consumption-form-grid .el-select {
  border: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
  padding: 0 !important;
}
.consumption-saas-page .consumption-form-grid .el-select__wrapper {
  background: var(--spd-p-bg, #fff) !important;
}
.consumption-saas-page .consumption-form-grid input {
  background: var(--spd-p-bg, #fff) !important;
}
.consumption-saas-page .consumption-resolved {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  background: var(--spd-p-bg, #fff) !important;
}
.consumption-saas-page .consumption-entry-card > .consumption-card-heading {
  border-bottom: 0 !important;
  padding: 12px 16px 0 !important;
}
.consumption-filter-actions { display: none !important; }

/* ===== 召回与隔离标准化（仅召回页/弹窗） ===== */
.recall-isolation-page .settlement-query { padding: 0 !important; background: transparent !important; }
.recall-isolation-page :deep(.el-table__body tr) { cursor: pointer; }
.recall-inline-error { margin: 12px 0 0; padding: 10px 12px; border: 1px solid var(--spd-p-danger-border); border-radius: 6px; background: var(--spd-p-danger-bg); color: var(--spd-p-danger-strong); font-size: var(--spd-font-size-sm); }
.recall-detail-sections { display: grid; }
.recall-detail-section { padding: 16px 18px; background: var(--spd-p-bg-subtle, #f5f7fa); }
.recall-detail-section + .recall-detail-section { border-top: 1px solid var(--spd-p-border, #dcdfe6); }
.recall-detail-section-title { margin: 0 0 12px; font-size: var(--spd-font-size-base); font-weight: 700; color: var(--spd-p-text-heading); }
.recall-detail-cards { gap: 12px 16px; }
.recall-detail-cards > div { display: grid; gap: 4px; padding: 10px 12px; border: 1px solid var(--spd-p-border-subtle); border-radius: 6px; background: var(--spd-p-bg, #fff); }
.recall-detail-cards dt { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); font-weight: 600; }
.recall-detail-cards dd { margin: 0; overflow-wrap: anywhere; }
.recall-detail-cards dd small { display: block; color: var(--spd-p-text-muted); font-size: var(--spd-font-size-sm); margin-top: 2px; }
.recall-detail-wide { grid-column: 1 / -1; }
.recall-mono { font-family: var(--spd-font-family-mono); }
.recall-strong { font-weight: 700; font-variant-numeric: tabular-nums; }
@media (max-width: 700px) { .recall-detail-cards { grid-template-columns: 1fr; } }
</style>
