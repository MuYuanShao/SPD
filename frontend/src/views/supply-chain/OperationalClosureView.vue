<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { notifyError as notifyErrorShared, notifyWarning } from '../../composables/useNotify'
import BaseModal from '../../components/common/BaseModal.vue'
import { ElDialog } from 'element-plus/es/components/dialog/index.mjs'
import 'element-plus/theme-chalk/el-dialog.css'
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
import { useRoute } from 'vue-router'
import {
  AlertTriangle,
  Building2,
  CheckCircle2,
  FileCheck2,
  FileText,
  History,
  PackageCheck,
  RefreshCw,
  RotateCcw,
  Save,
  ScanLine,
  Search,
  Smartphone,
  Truck,
  X
} from '@lucide/vue'
import EmptyState from '../../components/common/EmptyState.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import SpdConfirmDialog from '../../components/common/ConfirmDialog.vue'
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
  createRecall,
  fetchPendingRecallReceipts,
  receiveRecall,
  type PendingRecallReceipt,
  createRequisition,
  fetchClosureList,
  fetchClosureOptions,
  fetchClosureOverview,
  fetchRedFlushOptions,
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
  smartReplenishmentAnalysis,
  uploadPdaOffline,
  type ClosureOptions,
  type PackageLabelDetail
} from '../../api/operationalClosure'
import { fetchDepartmentWarehouses, type DepartmentWarehouseRelation } from '../../api/masterData'
import { consumeQuotaPackageByCode } from '../../api/udiTraceability'
import { formatApiErrorText, formatBusinessText, formatStatusText } from '../../utils/chineseDisplay'
import { usePagedFilters } from '../../composables/usePagedFilters'
import { formatDateTime } from '../../utils/dateTime'
import type { PageResult } from '../../api/http'
import { useAuthStore } from '../../stores/auth'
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
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const route = useRoute()
const loading = ref(false)
const actionError = ref('')
const recallDialogError = ref('')
const deliverySubmitting = ref(false)
const confirmingWarehouseReturn = ref('')
const reversingConsumption = ref(false)
const auth = useAuthStore()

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
const selectedPickingLabels = ref<string[]>([])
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

const linkedWarehouses = ref<DepartmentWarehouseRelation[]>([])
const summary = ref<Record<string, number>>({})
const analysisDialogOpen = ref(false)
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

/* =====================================================================
 * 【拣配配送】拣配出库弹窗
 * ---------------------------------------------------------------------
 * 改造前：待拣配申领单与「散货拣配 / 可用定数包 / 可用唯一码」三张明细表
 *         **同屏并排**堆叠，页面被拉得很长，且用户无法聚焦「当前在拣哪一单」。
 * 改造后：页面上**只有一张列表**（待拣配申领单）；
 *         点击某一行 → 打开标准弹窗 → 在弹窗内完成拣配出库
 *         （明细表 + 分页 + 确认拣配出库都在弹窗内）。
 *
 * 弹窗使用 el-dialog 的标准形态（align-center 居中、浅色标准头 + 3px 主色竖条、
 * 纯白主体 + 标准底部按钮条），与全站其它标准弹窗一致。
 * ===================================================================== */
const pickingDialogOpen = ref(false)
const pickingDialogRow = ref<Record<string, unknown> | null>(null)

/**
 * 【拣配出库弹窗】货源明细表的固定高度上限（px）。
 *
 * 【根因：为什么不能用 useFillHeightTable 的页面级 maxHeight】
 *   useFillHeightTable 测的是「表格宿主的 clientHeight」，而宿主的可用高度
 *   来自**页面**的 flex 分配（.ulc-table-wrap 由页面内容区撑满）。
 *   拣配出库的明细表在 **BaseModal 内部**：弹窗内容区是
 *   `max-height: 78vh; overflow-y: auto` 的独立滚动容器，
 *   页面那套「宿主撑满 → 表格 max-height = 宿主高度」的分配**根本不存在**。
 *   于是测量结果要么是「上一次页面布局时的陈旧值」，要么是 0，
 *   最终表现为**列表被截断**（表体比弹窗内容区矮一截，看不全）。
 *
 * 【修法】
 *   弹窗内改用**与弹窗 body-max-height 协调的固定上限**：
 *   78vh 减去标题栏 / 小节标题 / 分页条 / 底部按钮条的固定占用，
 *   剩下的高度留给表体；表体超高时由 el-table 自己滚动，
 *   分页条始终留在可视区内。
 */
const PICKING_DIALOG_TABLE_MAX_HEIGHT = 320

/** 弹窗标题：申领单号 + 科室，便于用户确认自己在拣哪一单 */
const pickingDialogTitle = computed(() => {
  const row = pickingDialogRow.value
  if (!row) return '拣配出库'
  const no = String(row.requisitionNo || '')
  const dept = String(row.deptName || '')
  return no ? `拣配出库 · ${no}${dept ? ` · ${dept}` : ''}` : '拣配出库'
})

/**
 * 打开拣配弹窗：选中该申领明细并加载货源（散货 / 定数包 / 唯一码）。
 * 明细表与「确认拣配出库」都在弹窗内完成，页面只保留一张列表。
 */
async function openPickingDialog(row: Record<string, unknown>) {
  pickingDialogRow.value = row
  pickingDialogOpen.value = true
  await selectPickingRequisition(row)
}

/** 关闭弹窗：清空选中态，避免残留上一单的货源与勾选。 */
function closePickingDialog() {
  pickingDialogOpen.value = false
  pickingDialogRow.value = null
  selectedPickingRequisitionNo.value = ''
  selectedPickingItemId.value = ''
  selectedPickingItemType.value = ''
  selectedPickingLabels.value = []
  selectedPickingUniqueCodes.value = []
  pickingPackageRows.value = []
  pickingUniqueCodeRows.value = []
  pickingLooseRows.value = []
  pickingLooseError.value = ''
}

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
  patientNo: 'MZ-0001',
  patientNameMasked: '',
  uniqueCodes: '',
  externalChargeNo: ''
})

const consumptionQueryCode = ref('')
const consumptionResolved = ref<Record<string, unknown> | null>(null)
const consumptionResolving = ref(false)
/**
 * 科室消耗 · 登记前的库存口径。
 *
 * 【口径来源】
 *   后端 /operational-closure/consumptions/resolve 返回：
 *     consumedQty  = 该商品在该库房已确认、尚未反消耗的消耗数量之和
 *     availableQty = 该商品在该库房的库存可用量（inventory_balance.available_qty 之和）
 *   两者都是**真实账本数字**，不是前端根据列表行推算的。
 */
const consumptionConsumedQty = computed(() => formatConsumptionQty(consumptionResolved.value?.consumedQty))
const consumptionAvailableQty = computed(() => formatConsumptionQty(consumptionResolved.value?.availableQty))

/** 把后端返回的数量（数字或字符串）格式化为展示文本；缺省显示 0。 */
function formatConsumptionQty(value: unknown) {
  const num = Number(value)
  if (!Number.isFinite(num)) return '0'
  return String(Number(num.toFixed(4)))
}

/* =====================================================================
 * 【消耗登记确认弹窗】
 * ---------------------------------------------------------------------
 * 用户诉求：「登记消耗的时候要有弹窗让用户看到消耗多少数据，
 *   还能消耗多少」。
 *
 * 【数据来源 —— 全部是后端真实账本，不是前端推算】
 *   商品 / 规格 / 单位  ← resolve 接口返回的 productName / productCode /
 *                          specModel / unit
 *   当前库存（可消耗）  ← resolve 接口返回的 availableQty
 *                          （inventory_balance.available_qty 之和）
 *   已消耗数量          ← resolve 接口返回的 consumedQty
 *   本次登记消耗数量    ← 筛选栏里的「数量」字段（form.quantity）
 *   登记后剩余          ← availableQty - 本次消耗数量（前端做减法）
 *
 * 【为什么要弹窗】
 *   登记消耗会直接扣减库存，扣完就回不去了。
 *   原来点「登记消耗」直接调接口，用户看不到「这次要扣多少、扣完还剩多少」，
 *   只能等扣减失败（库存不足）才知道数字不对。
 * ===================================================================== */
const consumptionConfirmOpen = ref(false)
const consumptionSubmitting = ref(false)

/** 本次登记消耗数量（正整数，由后端校验，这里只做展示）。 */
const consumptionRequestQty = computed(() => {
  const num = Number(form.quantity)
  return Number.isFinite(num) && num > 0 ? num : 0
})

/** 当前库存（可消耗数量）—— 后端 resolve 返回的真实账本数字。 */
const consumptionStockQty = computed(() => {
  const num = Number(consumptionResolved.value?.availableQty)
  return Number.isFinite(num) ? num : 0
})

/** 登记后剩余（可消耗）= 当前库存 - 本次消耗数量。 */
const consumptionRemainingQty = computed(() => consumptionStockQty.value - consumptionRequestQty.value)

/** 弹窗里的商品摘要。 */
const consumptionConfirmProduct = computed(() => {
  const resolved = consumptionResolved.value
  return {
    name: String(resolved?.productName || '-'),
    code: String(resolved?.productCode || form.productCode || '-'),
    spec: String(resolved?.specModel || '-'),
    unit: String(resolved?.unit || '-'),
    warehouse: String(resolved?.warehouseName || form.warehouseName || '-'),
    sourceLabel: resolved?.sourceType === 'package' ? '定数包码' : 'UDI / 唯一码'
  }
})

/* =====================================================================
 * 【登记消耗确认弹窗】的选择区
 * ---------------------------------------------------------------------
 * 用户原话：「科室消耗的登记消耗有问题，应该点击出现弹窗要用户去做选择，
 *   再去消耗，点一下报错的流程有问题」。
 *
 * 【根因 —— 原实现的流程是错的】
 *   原 openConsumptionConfirm() 在**没识别到商品**时直接抛错误提示并 return：
 *     '请先扫码或输入定数包码、UDI、唯一码并点击「查询」识别商品，再登记消耗'
 *   也就是说：用户点「登记消耗」→ 弹窗**根本不会出现**，
 *   用户只看到一条红色报错 —— 这正是用户说的「点一下报错的流程有问题」。
 *   用户期望的是：**点一下 → 弹出弹窗 → 在弹窗里做选择 → 确认后才消耗**。
 *
 * 【修法】
 *   1) openConsumptionConfirm() **无条件打开弹窗**，不再用报错拦人；
 *   2) 弹窗里给用户**两块选择手段**：
 *      · 扫码 / 输码 + 「查询」→ 走既有的 resolve 接口精确识别
 *        （定数包码 / UDI / 唯一码），并带出真实库存口径；
 *      · 「可选商品」列表 —— 来自 options.balances（当前库房有可用库存的
 *        商品 + 批次），用户直接点行选中即可，不必扫码；
 *   3) 弹窗内数量可编辑，确认前实时算出「登记后剩余」；
 *   4) 未选定商品时，确认按钮禁用并给出说明，而不是抛异常。
 * ===================================================================== */

/** 弹窗内的扫码 / 输码输入（与页面筛选栏的扫码框相互独立）。 */
const consumptionDialogCode = ref('')

/** 弹窗内「查询」按钮的 loading 状态。 */
const consumptionDialogResolving = ref(false)

/** 弹窗内选中的商品行（来自可选商品列表）。 */
const consumptionDialogSelectedBalance = ref<Record<string, unknown> | null>(null)

/** 弹窗内本次登记消耗数量（独立于页面筛选栏的 form.quantity）。 */
const consumptionDialogQty = ref<number>(1)

/**
 * 弹窗内的「可选商品」列表。
 *
 * 数据来源：options.balances —— 后端 /operational-closure/options 返回的
 * 「当前有可用库存的商品 + 批次」明细（availableQty > 0，LIMIT 120）。
 * 这里按**当前科室库房**过滤，避免选到别的库房的货。
 */
const consumptionDialogBalances = computed(() => {
  const warehouseName = String(form.warehouseName || '').trim()
  const deptName = String(form.deptName || '').trim()
  const list = Array.isArray(options.value.balances) ? options.value.balances : []
  const scoped = list.filter(row => {
    if (warehouseName && String(row.warehouseName || '') !== warehouseName) return false
    if (deptName && !String(row.warehouseName || '').includes(deptName)) return false
    return true
  })
  // 过滤后为空时退回全量，避免用户因为库房名没对上而看不到任何可选项。
  return (scoped.length ? scoped : list).slice(0, 100)
})

/** 弹窗内当前是否已经选定了商品（扫码识别 或 列表点选 都算）。 */
const consumptionDialogHasProduct = computed(() => Boolean(consumptionResolved.value || consumptionDialogSelectedBalance.value))

/**
 * 弹窗内生效的商品摘要：
 *   扫码识别结果优先（它的库存口径最准），其次是列表点选的行。
 */
const consumptionDialogProduct = computed(() => {
  const resolved = consumptionResolved.value
  if (resolved) {
    return {
      name: String(resolved.productName || '-'),
      code: String(resolved.productCode || '-'),
      spec: String(resolved.specModel || '-'),
      unit: String(resolved.unit || '-'),
      warehouse: String(resolved.warehouseName || form.warehouseName || '-'),
      sourceLabel: resolved.sourceType === 'package' ? '定数包码' : 'UDI / 唯一码'
    }
  }
  const picked = consumptionDialogSelectedBalance.value
  if (picked) {
    return {
      name: String(picked.productName || '-'),
      code: String(picked.productCode || '-'),
      spec: '-',
      unit: '-',
      warehouse: String(picked.warehouseName || form.warehouseName || '-'),
      sourceLabel: '库存选择'
    }
  }
  return { name: '-', code: '-', spec: '-', unit: '-', warehouse: form.warehouseName || '-', sourceLabel: '-' }
})

/**
 * 弹窗内的库存口径。
 *   · 扫码识别 → resolve 接口返回的真实账本（availableQty / consumedQty）；
 *   · 列表点选 → 该行的 availableQty（同样是后端账本数字）。
 */
const consumptionDialogStockQty = computed(() => {
  const resolved = consumptionResolved.value
  if (resolved) {
    const num = Number(resolved.availableQty)
    return Number.isFinite(num) ? num : 0
  }
  const picked = consumptionDialogSelectedBalance.value
  if (picked) {
    const num = Number(picked.availableQty)
    return Number.isFinite(num) ? num : 0
  }
  return 0
})

/** 弹窗内「已消耗数量」（只有扫码识别口径才有）。 */
const consumptionDialogConsumedQty = computed(() => {
  const resolved = consumptionResolved.value
  if (!resolved) return '-'
  return formatConsumptionQty(resolved.consumedQty)
})

/** 弹窗内本次登记消耗数量（正整数）。 */
const consumptionDialogRequestQty = computed(() => {
  const num = Number(consumptionDialogQty.value)
  return Number.isFinite(num) && num > 0 ? num : 0
})

/** 弹窗内「登记后剩余（可消耗）」= 当前库存 - 本次消耗数量。 */
const consumptionDialogRemainingQty = computed(() => consumptionDialogStockQty.value - consumptionDialogRequestQty.value)

/**
 * 打开登记消耗确认弹窗。
 *
 * 【修法要点】**不再因为「还没识别商品」就报错拦人**：
 *   用户点「登记消耗」→ 弹窗一定出现 → 用户在弹窗里选商品 / 填数量 →
 *   确认后才真正扣减库存。
 *   没选商品时确认按钮禁用，并给出「请先选择商品」的说明文案。
 */
function openConsumptionConfirm() {
  consumptionDialogCode.value = consumptionQueryCode.value.trim()
  consumptionDialogQty.value = Number(form.quantity) > 0 ? Number(form.quantity) : 1
  consumptionDialogSelectedBalance.value = null
  // 页面侧已经识别出商品时，直接沿用它的口径（数量 / 库存都已经有了）。
  consumptionConfirmOpen.value = true
}

/**
 * 弹窗内「查询」：按定数包码 / UDI / 唯一码精确识别商品。
 * 识别成功后清掉「列表点选」的选择，两种来源互斥，避免口径打架。
 */
async function resolveConsumptionInDialog() {
  const code = consumptionDialogCode.value.trim()
  if (!code) {
    notifyError('请输入定数包码、UDI 或唯一码', 'warning')
    return
  }
  consumptionDialogResolving.value = true
  try {
    const result = await resolveConsumptionProduct(code)
    consumptionResolved.value = result
    consumptionDialogSelectedBalance.value = null
    form.productCode = String(result.productCode || '')
    if (result.sourceType === 'package') {
      consumptionDialogQty.value = Number(result.packageQuantity || 0) || 1
    } else if (Number(result.highValue) === 1) {
      consumptionDialogQty.value = 1
    }
    if (result.warehouseName) {
      const warehouse = warehouseChoices.value.find(item => result.warehouseId
        ? item.warehouseId === Number(result.warehouseId) : item.warehouseName === result.warehouseName)
      if (warehouse) {
        form.warehouseName = warehouse.warehouseName
        if (warehouse.warehouseId) form.warehouseId = warehouse.warehouseId
      }
    }
    notifySuccess(`已定位商品：${result.productCode} / ${result.productName}`)
  } catch (error) {
    notifyError(apiErrorText(error, '查询码解析失败'))
  } finally {
    consumptionDialogResolving.value = false
  }
}

/**
 * 弹窗内从「可选商品」列表点选一行。
 * 选中后清掉扫码识别结果（两者互斥），并按该行库存回填数量。
 */
function selectConsumptionDialogBalance(row: Record<string, unknown>) {
  consumptionDialogSelectedBalance.value = row
  consumptionResolved.value = null
  form.productCode = String(row.productCode || '')
  const available = Number(row.availableQty)
  consumptionDialogQty.value = Number.isFinite(available) && available > 0 ? Math.min(available, Math.floor(available)) : 1
  if (row.warehouseName) form.warehouseName = String(row.warehouseName)
}

/**
 * 确认登记消耗：弹窗主按钮 → 真正调用后端。
 * 成功后由 performAction 清空扫码框与识别结果，弹窗随后关闭。
 */
async function submitConsumptionConfirm() {
  if (consumptionSubmitting.value) return
  if (!consumptionDialogHasProduct.value) {
    notifyError('请先选择商品：扫码输入定数包码 / UDI / 唯一码，或在下方可选商品列表中点选一行', 'warning')
    return
  }
  if (consumptionDialogRequestQty.value <= 0) {
    notifyError('消耗数量必须为正整数，不支持小数', 'warning')
    return
  }
  if (!form.deptName || !form.warehouseName) {
    notifyError('请先在筛选栏选择科室与库房', 'warning')
    return
  }
  // 弹窗内的数量优先于页面筛选栏的数量。
  form.quantity = consumptionDialogRequestQty.value
  // 定数包走包级扣减，其余走普通库存扣减 —— 与 performAction 内部分支一致。
  if (consumptionResolved.value?.sourceType === 'package') {
    consumptionQueryCode.value = consumptionDialogCode.value.trim()
  }
  consumptionSubmitting.value = true
  try {
    const ok = await runAction('consumption')
    if (ok) {
      consumptionConfirmOpen.value = false
      consumptionDialogSelectedBalance.value = null
      consumptionDialogCode.value = ''
    }
  } finally {
    consumptionSubmitting.value = false
  }
}

const recallBatches = ref<Array<Record<string, unknown>>>([])
const recallBatchesLoading = ref(false)
const recallBatchId = ref<number | null>(null)
const recallDialogOpen = ref(false)
const recallSubmitting = ref(false)
const recallBusinessType = ref<'recall' | 'isolate'>('recall')
const recallScope = ref<'all' | 'primary' | 'secondary' | 'tertiary'>('all')
const defaultRecallHistoryFilters = { dateFrom: '', dateTo: '', productName: '', productCode: '', deptName: '' }
const recallHistoryFilters = reactive({ ...defaultRecallHistoryFilters })
const appliedRecallHistoryFilters = ref({ ...defaultRecallHistoryFilters })
/**
 * PDA 离线记录的筛选条件。
 * ---------------------------------------------------------------------
 * 离线记录的业务字段（科室 / 库房 / 商品 / 数量 / 设备号）保存在 JSON payload 里，
 * 由后端 OperationalClosureReadModel#pdaRecords 用 JSON_EXTRACT 投影成列并参与筛选。
 * 这里单独维护一份「编辑中」和一份「已应用」的筛选条件，
 * 与「召回与隔离记录」保持同一套交互：点「查询」才生效，点「重置」清空。
 */
const defaultPdaFilters = {
  deptName: '',
  warehouseName: '',
  productCode: '',
  quantity: '',
  deviceNo: ''
}
const pdaFilters = reactive({ ...defaultPdaFilters })
const appliedPdaFilters = ref({ ...defaultPdaFilters })
const recallHistoryError = ref('')
const receivingRecallNo = ref('')
const recallBatchNo = ref('')
const recallInventoryRows = ref<Array<Record<string, unknown>>>([])
/* 【T7】召回范围库存是非分页接口（一次返回全部行），
   但标准页要求「每个列表都要有自己的分页器」。这里在前端分页，
   让列表底部始终有可见的分页条，与其它标准页交互一致。 */
const recallInventoryPage = ref(1)
const recallInventorySize = ref(10)
const recallInventoryTotal = computed(() => recallInventoryRows.value.length)
const recallInventoryTotalPages = computed(() => Math.max(1, Math.ceil(recallInventoryTotal.value / Math.max(recallInventorySize.value, 1))))
const pagedRecallInventoryRows = computed(() => {
  const start = (recallInventoryPage.value - 1) * recallInventorySize.value
  return recallInventoryRows.value.slice(start, start + recallInventorySize.value)
})
function changeRecallInventoryPage(next: number) {
  recallInventoryPage.value = Math.min(Math.max(next, 1), recallInventoryTotalPages.value)
}
function changeRecallInventorySize(next: number) {
  recallInventorySize.value = next
  recallInventoryPage.value = 1
}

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

/**
 * 【T7】统一筛选栏的无障碍名称。
 * SpdFilterBar 渲染的是 <div> 而不是 <form>，因此 E2E / 单测无法再用
 * getByRole('form', { name }) 定位；这里按页面类型给出稳定的 aria-label，
 * 供自动化脚本按语义锚定筛选栏。
 */
const filterBarLabel = computed(() => {
  if (type.value === 'delivery') return '待拣配申领日期查询'
  if (type.value === 'consumption') return '科室消耗查询'
  if (type.value === 'requisition') return '科室申领查询'
  if (type.value === 'shortage') return '补货任务查询'
  if (type.value === 'risk') return '冷链异常查询'
  return '业务单据查询'
})
const titleMap: Record<string, string> = {
  shortage: '缺货补货闭环',
  delivery: '拣配配送',
  requisition: '科室申领',
  consumption: '科室消耗',
  settlement: '结算对账',
  pda: 'PDA 基础作业与离线补传',
  risk: '冷链异常 / 召回隔离',
  'high-value': '高值使用计费基础'
}
const title = computed(() => pageCode.value === 'red-flush-management' ? '红冲管理' : titleMap[type.value])

const replenishmentDayOptions = [5, 7, 15, 30]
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
const redFlushOptions = ref<Awaited<ReturnType<typeof fetchRedFlushOptions>>>({ departments: [], warehouses: [] })
const redFlushFilters = reactive({ deptCode: '', warehouseId: '' })
const appliedRedFlushFilters = ref({ ...redFlushFilters })
const redFlushError = ref('')
const redFlushWarehouses = computed(() =>
  redFlushOptions.value.warehouses.filter(item => item.deptCode === redFlushFilters.deptCode))
const {
  filters: settlementFilters, filterError: settlementFilterError, apply: applySettlementFilters,
  reset: resetSettlementFilters, load: loadSettlement, beginRequest: beginClosureRequest
} = usePagedFilters({
  defaults: { dateFrom: '', dateTo: '', traceCode: '', deptName: '', productKeyword: '', goodsType: '', sort: 'timeDesc' },
  page: currentPage,
  size: pageSize,
  loading,
  loadError: settlementLoadError,
  errorMessage: '结算明细加载失败',
  isActive: () => type.value === 'settlement',
  fetchPage: params => fetchServerPagedClosureList('settlement', params),
  onPage: (result) => {
    rows.value = result.rows
    totalItems.value = result.total
    settlementSummary.value = result.summary ?? {}
  },
  onError: () => {
    rows.value = []
    totalItems.value = 0
    settlementSummary.value = {}
  }
})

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

async function loadLinkedWarehouses(isCurrent = () => true) {
  const requestedType = type.value
  const deptCode = selectedDepartment.value?.deptCode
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
    if (type.value === 'consumption') {
      const selected = linkedWarehouses.value.find(item => item.warehouseId === form.warehouseId) || linkedWarehouses.value[0]
      form.warehouseId = selected?.warehouseId ?? ''
      form.warehouseName = selected?.name || ''
      return
    }
    if (!linkedWarehouses.value.some(item => item.name === form.warehouseName)) {
      form.warehouseName = preferred
    }
  } catch (error) {
    if (!isCurrentDepartment()) return
    linkedWarehouses.value = []
    if (type.value !== 'delivery') form.warehouseName = ''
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
    applyRouteSmartDefaults()
    const [overview, optionData, listData] = await Promise.all([
      fetchClosureOverview(),
      fetchClosureOptions(),
      recallPage ? fetchServerPagedClosureList('recall', {
        ...appliedRecallHistoryFilters.value, page: String(currentPage.value), size: String(pageSize.value)
      }) : requestedType === 'delivery' ? null
        : fetchClosureList(requestedType, { page: String(currentPage.value), size: String(pageSize.value) })
    ])
    if (!isCurrent()) return
    summary.value = overview.summary
    options.value = optionData
    rows.value = listData?.rows ?? []
    totalItems.value = listData?.total ?? 0
    if (!form.deptName && optionData.departments[0]) form.deptName = optionData.departments[0].deptName
    if (type.value === 'consumption' && !form.deptCode) {
      const department = optionData.departments.find(item => item.deptName === form.deptName) || optionData.departments[0]
      form.deptCode = department?.deptCode || ''
      form.deptName = department?.deptName || ''
    }
    applyRouteSmartDefaults()
    if (['shortage', 'requisition', 'consumption'].includes(type.value)) {
      await loadLinkedWarehouses(isCurrent)
      if (!isCurrent()) return
    } else if (!form.warehouseName && optionData.warehouses[0]) {
      form.warehouseName = optionData.warehouses[0].warehouseName
    }
    if (!form.productCode && optionData.products[0]) form.productCode = optionData.products[0].productCode
    if (type.value === 'delivery') {
      // 拣配配送只允许选择一级库（中心库），展示一级库库存
      if (!primaryWarehouses.value.some(item => item.warehouseName === form.warehouseName)) {
        form.warehouseName = primaryWarehouses.value[0]?.warehouseName || ''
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
  { key: 'returns', label: '科室退货确认' },
  { key: 'recalls', label: '召回确认' }
] as const
type DeliveryTab = typeof deliveryTabs[number]['key']
const deliveryTab = ref<DeliveryTab>('picking')
const visibleDeliveryTabs = computed(() => auth.canWrite('picking-delivery') ? deliveryTabs : deliveryTabs.slice(0, 1))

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

const returnQueue = useDeliveryQueue(fetchWarehouseReturnQueue, '待确认退库单加载失败')
const recallQueue = useDeliveryQueue(fetchPendingRecallReceipts, '召回待签收列表加载失败')

function refreshDeliveryTab() {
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
  if (confirmingWarehouseReturn.value || !auth.canWrite('picking-delivery')) return
  confirmingWarehouseReturn.value = row.returnNo
  try {
    try {
      await ElMessageBox.confirm(
        `确认退库单「${row.returnNo}」的实物已到达 ${row.destinationWarehouse || '中心库'}？`,
        '确认科室退库', { type: 'warning', confirmButtonText: '确认退库', cancelButtonText: '取消' }
      )
    } catch {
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
    // 拣配配送：科室 + 审批日期区间已在同一筛选栏内，一次提交即可。
    void applyPickingFilters()
    return
  }
  if (isRecallPage.value) {
    applyRecallHistoryFilters()
    return
  }
  if (type.value === 'pda') {
    applyPdaFilters()
    return
  }
  // 【T5】科室消耗：筛选栏右侧的「查询」是本页**唯一**的查询动作。
  // 扫码框里若有内容，先按码识别耗材，再重新拉取列表。
  if (type.value === 'consumption' && consumptionQueryCode.value) {
    void resolveConsumption()
    return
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
    resetRecallHistoryFilters()
    return
  }
  if (type.value === 'pda') {
    resetPdaFilters()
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

/**
 * PDA 离线记录：应用筛选条件。
 * 与其它列表一致 —— 点「查询」才把编辑中的条件提交给服务端。
 */
function applyPdaFilters() {
  appliedPdaFilters.value = { ...pdaFilters }
  currentPage.value = 1
  void loadData()
}

/** PDA 离线记录：重置筛选条件并重新查询。 */
function resetPdaFilters() {
  Object.assign(pdaFilters, defaultPdaFilters)
  applyPdaFilters()
}

async function confirmRecallReceipt(row: PendingRecallReceipt) {
  const { recallNo, destinationWarehouse } = row
  if (receivingRecallNo.value || !auth.canWrite('picking-delivery')) return
  receivingRecallNo.value = recallNo
  try {
    try {
      await ElMessageBox.confirm(
        `确认召回单「${recallNo}」的实物已到达 ${destinationWarehouse}？`,
        '确认签收入库', { type: 'warning', confirmButtonText: '签收入库', cancelButtonText: '取消' }
      )
    } catch {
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
  const request = ++pickingRequestVersion
  const result = await fetchPickingRequisitions(Object.fromEntries(
    Object.entries(appliedPickingFilters.value).filter(([, value]) => value)
  ))
  if (!isCurrent() || request !== pickingRequestVersion) return
  pickingRequisitionRows.value = result.rows || []
  pickingTotal.value = pickingRequisitionRows.value.length
  const selectedStillPending = pickingRequisitionRows.value.some(row => String(row.itemId || '') === selectedPickingItemId.value)
  if ((!selectedPickingItemId.value || !selectedStillPending) && pickingRequisitionRows.value[0]) {
    await selectPickingRequisition(pickingRequisitionRows.value[0])
  } else if (!selectedStillPending) {
    selectedPickingRequisitionNo.value = ''
    selectedPickingItemId.value = ''
    selectedPickingItemType.value = ''
    selectedPickingLabels.value = []
    pickingPackageRows.value = []
    pickingUniqueCodeRows.value = []
    pickingLooseRows.value = []
    if (appliedPickingFilters.value.deptCode) form.warehouseName = ''
  } else if (selectedPickingItemId.value) {
    await loadPickingSources()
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

/* ===== 【T1】中文日期选择器的联动约束 =====
   ---------------------------------------------------------------------
   原生 <input type="date"> 用 :max / :min 做区间约束，
   换成 el-date-picker 后这两个属性不生效，
   改用 disabled-date 回调保持同样的「开始 ≤ 结束」体验。
   --------------------------------------------------------------------- */

/** 把 'YYYY-MM-DD' 字符串解析成当天 00:00 的时间戳（按本地时区）。 */
function scDateStart(value: string): number {
  if (!value) return 0
  const parts = String(value).split('-').map((item) => Number(item))
  if (parts.length !== 3 || parts.some((item) => !Number.isFinite(item))) return 0
  return new Date(parts[0], parts[1] - 1, parts[2]).getTime()
}

/** 开始日期：禁用晚于结束日期的日期 */
function pickingDisableAfterEnd(date: Date) {
  const end = scDateStart(pickingFilters.dateTo)
  if (!end) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  return target > end
}

/** 结束日期：禁用早于开始日期的日期 */
function pickingDisableBeforeStart(date: Date) {
  const start = scDateStart(pickingFilters.dateFrom)
  if (!start) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  return target < start
}

/** 结算对账：开始日期禁用晚于结束日期的日期 */
function settlementDisableAfterEnd(date: Date) {
  const end = scDateStart(settlementFilters.dateFrom ? settlementFilters.dateTo : '')
  if (!end) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  return target > end
}

/** 结算对账：结束日期禁用早于开始日期的日期 */
function settlementDisableBeforeStart(date: Date) {
  const start = scDateStart(settlementFilters.dateFrom)
  if (!start) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  return target < start
}

/** 召回与隔离记录：开始日期禁用晚于结束日期的日期 */
function recallDisableAfterEnd(date: Date) {
  const end = scDateStart(recallHistoryFilters.dateTo)
  if (!end) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  return target > end
}

/** 召回与隔离记录：结束日期禁用早于开始日期的日期 */
function recallDisableBeforeStart(date: Date) {
  const start = scDateStart(recallHistoryFilters.dateFrom)
  if (!start) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  return target < start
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

async function selectPickingRequisition(row: Record<string, unknown>) {
  selectedPickingRequisitionNo.value = String(row.requisitionNo || '')
  selectedPickingItemId.value = String(row.itemId || '')
  selectedPickingItemType.value = row.itemType === 'high_value' ? 'unique_code' : String(row.itemType || 'loose')
  form.requisitionNo = selectedPickingRequisitionNo.value
  form.deptName = String(row.deptName || form.deptName)
  if (row.sourceWarehouseName) form.warehouseName = String(row.sourceWarehouseName)
  form.productCode = String(row.productCode || form.productCode)
  form.quantity = Number(row.remainingQty || row.requisitionQty || 1)
  selectedPickingLabels.value = []
  selectedPickingUniqueCodes.value = []
  await loadPickingSources()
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
const selectedPickingTotal = computed(() => {
  const labels = selectedPickingLabels.value.reduce((sum, labelNo) => {
    const row = pickingPackageRows.value.find(item => String(item.labelNo) === labelNo)
    return sum + Number(row?.packageQuantity || 0)
  }, 0)
  const codes = selectedPickingUniqueCodes.value.length
  const loose = pickingLooseRows.value.reduce((sum, row) => sum + Number(row.pickQty || 0), 0)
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
    notifySuccess(`拣配出库完成：${result.deliveryNo}，唯一码 ${selectedPickingUniqueCodes.value.length} 个`)
    selectedPickingUniqueCodes.value = []
    /* 拣配完成 → 关闭弹窗并回到列表（列表由 loadData 刷新）。 */
    closePickingDialog()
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
  notifySuccess(`拣配出库完成：${done.join('、')}`)
  selectedPickingLabels.value = []
  pickingLooseRows.value = pickingLooseRows.value.map((row) => ({ ...row, pickQty: 0 }))
  /* 拣配完成 → 关闭弹窗并回到列表（列表由 loadData 刷新）。 */
  closePickingDialog()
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
    // 【T5】识别成功后同步刷新消耗列表，
    // 让「查询」这一个动作既完成识别也完成列表刷新。
    currentPage.value = 1
    void loadData()
  } catch (error) {
    notifyError(apiErrorText(error, '查询码解析失败'))
  } finally {
    consumptionResolving.value = false
  }
}

/** 召回隔离：选择商品后加载该商品在该库房的可用批次 */
async function loadRecallBatches() {
  recallBatches.value = []
  recallBatchId.value = null
  if (!form.productCode || !form.warehouseName) return
  recallBatchesLoading.value = true
  try {
    const result = await fetchRecallBatches(form.productCode, form.warehouseName)
    recallBatches.value = result.rows || []
    recallBatchId.value = recallBatches.value[0] ? Number(recallBatches.value[0].batchId) : null
  } catch (error) {
    recallBatches.value = []
    notifyError(apiErrorText(error, '召回批次加载失败'))
  } finally {
    recallBatchesLoading.value = false
  }
}

async function loadRecallInventory() {
  recallInventoryRows.value = []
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
    recallInventoryRows.value = result.rows || []
  } catch (error) {
    notifyError(apiErrorText(error, '召回范围库存加载失败'))
  } finally {
    recallBatchesLoading.value = false
  }
}

async function applyRecallScope() {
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
  await loadLinkedWarehouses()
  const typePattern = recallScope.value === 'secondary' ? /二级/ : recallScope.value === 'tertiary' ? /三级/ : /一级|中心/
  const matched = linkedWarehouses.value.find(item => typePattern.test(String(item.type || '')))
  form.warehouseName = matched?.name || ''
  await loadRecallInventory()
}

async function openRecallDialog() {
  recallDialogError.value = ''
  recallScope.value = 'secondary'
  recallBusinessType.value = 'recall'
  form.reason = ''
  recallDialogOpen.value = true
  await applyRecallScope()
}

async function submitRecallDialog() {
  if (recallSubmitting.value) return
  recallSubmitting.value = true
  try {
    // runAction 内部已统一兜底错误提示；失败时保留弹窗与已填内容
    if (await runAction('recall')) {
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

/**
 * 【反消耗确认】使用全站标准确认弹窗（SpdConfirmDialog）。
 *
 * 之前的实现走 ElMessageBox.confirm：Element Plus 的 MessageBox 默认是
 * 「top 偏移」定位，弹窗落在视口偏上位置，和标准页的居中确认框不一致
 * （用户报「反消耗确认弹窗没有居中」）。
 * 现在改用 components/common/ConfirmDialog.vue —— 遮罩是 grid + place-items:center，
 * 弹窗严格落在视口正中，标题 / 正文 / 底部按钮位置与标准页完全一致。
 */
const reverseConsumptionConfirmOpen = ref(false)
const reverseConsumptionTarget = ref<Record<string, unknown> | null>(null)

function confirmConsumptionReversal(row: Record<string, unknown>) {
  const sourceNo = String(row.bizNo || '').trim()
  if (!sourceNo || row.status !== 'confirmed' || reversingConsumption.value
    || !auth.hasPermission('reverse-consumption:write')) return
  reverseConsumptionTarget.value = row
  reverseConsumptionConfirmOpen.value = true
}

async function submitConsumptionReversal() {
  const row = reverseConsumptionTarget.value
  if (!row || reversingConsumption.value) return
  reversingConsumption.value = true
  try {
    reverseConsumptionConfirmOpen.value = false
    await runAction('reverse', row)
  } finally {
    reversingConsumption.value = false
    reverseConsumptionTarget.value = null
  }
}

/* =====================================================================
 * 【红冲管理的消耗】红冲入口
 * ---------------------------------------------------------------------
 * 业务含义：对一条**已确认的科室消耗单**执行红冲（反消耗），
 *           恢复原批次库存并撤销该单待确认的结算明细。
 *
 * 为什么放在「红冲管理」页而不是「科室消耗」页：
 *   红冲管理是财务/结算侧的动作入口 —— 财务在这里发现某笔消耗不该计费，
 *   需要就地发起冲销，而不是先切到科室消耗页去找那一行。
 *   历史上「红冲」入口曾以「反消耗/红冲」按钮的形式存在于科室消耗页的
 *   业务动作面板（git 81f5dc3 / ac6f44c 的模板），标准化时随面板一起下线，
 *   只在科室消耗列表的操作列保留了行内「反消耗」按钮；
 *   红冲管理页因此缺少发起入口，这里补齐。
 *
 * 实现：复用既有后端接口 PUT /operational-closure/consumptions/{no}/reverse
 *      （frontend/src/api/operationalClosure.ts → reverseConsumption），
 *      与「科室消耗」行内「反消耗」按钮走同一条 runAction('reverse') 通道，
 *      因此库存恢复、结算撤销、审计留痕的行为完全一致。
 *
 * 权限：沿用后端 RBAC 的 reverse-consumption:write，
 *      与科室消耗页行内「反消耗」按钮同一权限口径。
 * ===================================================================== */
const redFlushConsumeOpen = ref(false)
const redFlushConsumeNo = ref('')
const redFlushConsumeSubmitting = ref(false)
const redFlushConsumeError = ref('')

/** 打开红冲消耗弹窗（清空上一次的输入与错误提示） */
function openRedFlushConsumeDialog() {
  if (reversingConsumption.value || !auth.hasPermission('reverse-consumption:write')) return
  redFlushConsumeNo.value = ''
  redFlushConsumeError.value = ''
  redFlushConsumeOpen.value = true
}

/**
 * 提交红冲消耗。
 * 复用 runAction('reverse')，因此失败文案、库存恢复与结算撤销
 * 与「科室消耗」页的行内「反消耗」完全同构。
 */
async function submitRedFlushConsume() {
  const sourceNo = redFlushConsumeNo.value.trim()
  if (!sourceNo) {
    redFlushConsumeError.value = '请填写要红冲的消耗单号'
    return
  }
  if (reversingConsumption.value) return
  reversingConsumption.value = true
  redFlushConsumeSubmitting.value = true
  redFlushConsumeError.value = ''
  try {
    const ok = await runAction('reverse', { bizNo: sourceNo })
    if (ok) {
      redFlushConsumeOpen.value = false
      redFlushConsumeNo.value = ''
      // 红冲记录列表需要刷新，新生成的冲销单才会出现在列表顶部
      await loadData()
    }
  } finally {
    reversingConsumption.value = false
    redFlushConsumeSubmitting.value = false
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
    if (!Number.isInteger(Number(form.quantity)) || Number(form.quantity) <= 0) throw new Error('消耗数量必须为正整数，不支持小数')
    /* 【登记消耗】两种来源互斥：
         · 扫码识别（consumptionResolved 非空）→ 定数包走包级扣减，
           其余走普通库存扣减（高值耗材必须带唯一码）；
         · 弹窗内列表点选（consumptionResolved 为空）→ 走普通库存扣减，
           商品编码取自用户点选的那一行（form.productCode）。
       这里不再用「有码但没识别结果」抛错拦人 —— 弹窗已经把选择过程
       完整走完，参数不齐时由下面的 requireText 给出后端中文提示。 */
    if (consumptionResolved.value?.sourceType === 'package') {
      result = await consumeQuotaPackageByCode({
        code: (consumptionQueryCode.value.trim() || consumptionDialogCode.value.trim()),
        deptName: form.deptName || undefined
      })
    } else {
      result = await createConsumption({
        ...form,
        uniqueCode: Number(consumptionResolved.value?.highValue) === 1 ? consumptionResolved.value?.uniqueCode : undefined
      })
    }
    const settlementNos = Array.isArray(result.settlementNos) ? result.settlementNos : []
    notifySuccess(`科室消耗已登记：${result.consumptionNo}${settlementNos.length ? `，结算单：${settlementNos.join('、')}` : ''}`)
    consumptionQueryCode.value = ''
    consumptionResolved.value = null
    consumptionDialogCode.value = ''
    consumptionDialogSelectedBalance.value = null
  }
  if (action === 'reverse') {
    const sourceNo = String(row?.bizNo || '').trim()
    if (!sourceNo) throw new Error('请选择要反消耗的原消耗单')
    result = await reverseConsumption(sourceNo)
    notifySuccess(`反消耗红冲已生成：${result.flushNo}`)
  }
  if (action === 'pda') {
    result = await uploadPdaOffline(form)
    notifySuccess(`PDA 离线记录已补传：${result.recordNo}`)
  }
  if (action === 'cold') {
    result = await createColdChainException(form)
    notifySuccess(`冷链异常已登记：${result.eventNo}`)
  }
  if (action === 'recall') {
    result = await createRecall({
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
    notifySuccess(`高值耗材已按唯一码计费扣减：${result.chargeNo}`)
  }
  await loadData()
}

async function openSmartAnalysis() {
  // 支持全院分析：未选择科室时按全院科室库房出库核算
  analysisError.value = ''
  await loadLinkedWarehouses()
  const linkedWarehouseName = linkedWarehouses.value.some(item => item.name === form.warehouseName)
    ? form.warehouseName
    : linkedWarehouses.value[0]?.name || ''
  form.warehouseName = linkedWarehouseName
  analysisRows.value = []
  analysisMeta.value = null
  analysisLoading.value = true
  analysisDialogOpen.value = true
  try {
    const result = await smartReplenishmentAnalysis({
      deptName: form.deptName,
      warehouseName: linkedWarehouseName || undefined,
      selectedPeriodDays: effectiveReplenishmentDays.value
    })
    analysisMeta.value = result
    analysisRows.value = Array.isArray(result.rows) ? result.rows as Record<string, unknown>[] : []
    form.warehouseName = String(result.warehouseName || form.warehouseName || '')
  } catch (error) {
    analysisRows.value = []
    analysisMeta.value = null
    analysisError.value = apiErrorText(error, '智能补货分析失败')
    notifyError(analysisError.value)
  } finally {
    analysisLoading.value = false
  }
}

function updateAnalysisQty(row: Record<string, unknown>, event: Event) {
  const input = event.target as HTMLInputElement
  const value = Number(input.value)
  row.recommendedQty = Number.isFinite(value) && value >= 0 ? value : 0
}

async function createTaskFromAnalysis(row: Record<string, unknown>) {
  form.deptName = String(row.deptName || form.deptName || '')
  form.warehouseName = String(row.warehouseName || form.warehouseName || '')
  form.productCode = String(row.productCode || '')
  form.currentQty = Number(row.currentQty || 0)
  form.replenishQty = Number(row.recommendedQty || 0)
  form.replenishmentDays = Number(analysisMeta.value?.selectedPeriodDays || 7)
  // runAction 内部已统一兜底错误提示；失败时保留分析弹窗
  if (await runAction('shortage')) analysisDialogOpen.value = false
}

onMounted(loadData)
watch([type, isRecallPage], () => {
  deliveryTab.value = 'picking'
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
  { key: 'remark', label: '备注', width: 220, visible: true, weight: 6, minWidth: 140, maxWidth: 380, fill: true }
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
const ocSettlementColBinding = (key: string) => ocSettlementCols.columnBinding(key)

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

const ocPickingLooseTableRef = ocPickingLooseCols.tableRef
const fillHeightOcPickingLoose = useFillHeightTable({ tableRef: ocPickingLooseTableRef })
const isOcPickingLooseColVisible = (key: string) => ocPickingLooseCols.isColumnVisible(key)
const ocPickingLooseColBinding = (key: string) => ocPickingLooseCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocPickingLooseColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocPickingLooseColSettingsPopRef = ref<HTMLElement | null>(null)
const ocPickingLooseColSettingsPop = useColSettingsPopover({
  open: ocPickingLooseCols.settingsOpen,
  anchorRef: ocPickingLooseColSettingsAnchorRef,
  popRef: ocPickingLooseColSettingsPopRef
})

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

const ocPickingQuotaPackageTableRef = ocPickingQuotaPackageCols.tableRef
const fillHeightOcPickingQuotaPackage = useFillHeightTable({ tableRef: ocPickingQuotaPackageTableRef })
const isOcPickingQuotaPackageColVisible = (key: string) => ocPickingQuotaPackageCols.isColumnVisible(key)
const ocPickingQuotaPackageColBinding = (key: string) => ocPickingQuotaPackageCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocPickingQuotaPackageColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocPickingQuotaPackageColSettingsPopRef = ref<HTMLElement | null>(null)
const ocPickingQuotaPackageColSettingsPop = useColSettingsPopover({
  open: ocPickingQuotaPackageCols.settingsOpen,
  anchorRef: ocPickingQuotaPackageColSettingsAnchorRef,
  popRef: ocPickingQuotaPackageColSettingsPopRef
})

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

const ocPickingUniqueCodeTableRef = ocPickingUniqueCodeCols.tableRef
const fillHeightOcPickingUniqueCode = useFillHeightTable({ tableRef: ocPickingUniqueCodeTableRef })
const isOcPickingUniqueCodeColVisible = (key: string) => ocPickingUniqueCodeCols.isColumnVisible(key)
const ocPickingUniqueCodeColBinding = (key: string) => ocPickingUniqueCodeCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ocPickingUniqueCodeColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ocPickingUniqueCodeColSettingsPopRef = ref<HTMLElement | null>(null)
const ocPickingUniqueCodeColSettingsPop = useColSettingsPopover({
  open: ocPickingUniqueCodeCols.settingsOpen,
  anchorRef: ocPickingUniqueCodeColSettingsAnchorRef,
  popRef: ocPickingUniqueCodeColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重铺满内容区，表格 100% 铺满；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。

   【拣配配送改造】新增「状态」独立列（requisitionStatus），
   状态条从「申领单号」列里拆出来，因此 storageKey 的版本后缀
   从 v1 升到 v2，让历史用户本地缓存的列宽 / 列显隐失效并按新默认值重建。 */
const OCPICKINGREQUISITION_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'requisitionNo', label: '申领单号', width: 180, visible: true, weight: 4, minWidth: 130, maxWidth: 250 },
  { key: 'requisitionStatus', label: '状态', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'requisitionCreateTime', label: '申领单创建时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'requisitionType', label: '申领类型', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'partialPickingTime', label: '部分拣配完成时间', width: 170, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'deptName', label: '科室', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'product', label: '商品', width: 190, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'applyType', label: '申请类型', width: 150, visible: true, weight: 3, minWidth: 110, maxWidth: 240 },
  { key: 'requisitionQty', label: '申领数量', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'pickedQty', label: '已拣配', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'pendingQty', label: '待拣配', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'actions', label: '操作', width: 140, visible: true, fill: true, minWidth: 120, maxWidth: 220 }
]

const ocPickingRequisitionCols = useListColumns({
  storageKey: 'spd-oc-picking-requisition-cols-v2',
  defaults: OCPICKINGREQUISITION_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocPickingRequisitionTableRef = ocPickingRequisitionCols.tableRef
const fillHeightOcPickingRequisition = useFillHeightTable({ tableRef: ocPickingRequisitionTableRef })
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

/**
 * 【消耗记录】记录类型 → 展示文案与色调。
 *
 * 后端 consumptionRecords 查询把「登记 / 反消耗 / 红冲」三类结果 UNION 成一张列表，
 * 用 recordType 区分：consumption=登记、reverse=反消耗、red_flush=红冲。
 * 这里的映射只负责展示，不参与业务判断。
 */
function consumptionRecordType(row: Record<string, unknown>) {
  const raw = String(row?.recordType ?? '').toLowerCase()
  if (raw === 'reverse' || raw === 'reverse_consumption') return { label: '反消耗', tone: 'warning' }
  if (raw === 'red_flush' || raw === 'redflush') return { label: '红冲', tone: 'danger' }
  return { label: '登记', tone: 'success' }
}

/* ===== 统一列表：业务单据（消耗 / 申领 / 缺货通用表头） ===== */
const OCCLOSUREDOC_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'bizNo', label: '单据号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 250 },
  /* 【消耗记录】记录类型列：区分「登记 / 反消耗 / 红冲」三种结果。
     放在单据号之后，保证用户一眼看到本行是哪一类记录。 */
  { key: 'recordType', label: '记录类型', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 140 },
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
  defaults: OCCLOSUREDOC_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ocClosureDocTableRef = ocClosureDocCols.tableRef
const fillHeightOcClosureDoc = useFillHeightTable({ tableRef: ocClosureDocTableRef })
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
    <!-- 补货任务 / 拣配配送：页头复用 MdPageHeader，与采购/库存等页面完全一致 -->
    <MdPageHeader
      v-if="type === 'shortage'"
      crumb="供应链业务"
      :title="title"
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
      <!-- 【标准化】页头只保留标题与刷新：
           「离线补传」/「召回隔离」这两个业务动作已移入各自列表的
           动作条（筛选栏与表格之间），与「列设置」同一行，
           不再单独漂在页头右上角。 -->
      <MdPageHeader
        crumb="供应链业务"
        :title="title"
        :loading="loading"
        @refresh="loadData"
      />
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

    <!-- 召回 / 隔离登记弹窗
         【标准化】与全站标准弹窗同构：
           · align-center —— 垂直居中（不再顶部对齐）；
           · 表单控件统一走标准 el-select / 单层边框原生输入框，
             不再使用浏览器原生 select 的双层边框外观；
           · 底部操作区右对齐（取消 → 确认登记）。 -->
    <BaseModal
      :open="recallDialogOpen"
      title="登记召回 / 隔离"
      subtitle="库存隔离"
      size="lg"
      body-max-height="72vh"
      cancel-text="取消"
      confirm-text="确认登记"
      :loading="recallSubmitting"
      :close-on-overlay="!recallSubmitting"
      @close="recallDialogOpen = false"
      @confirm="submitRecallDialog"
    >
      <template #body>
      <form @submit.prevent="submitRecallDialog">
        <div class="supplier-form-grid oc-dialog-form-grid">
          <label>
            <span>业务类型</span>
            <el-select v-model="recallBusinessType" popper-class="spd-select-popper" aria-label="业务类型">
              <el-option label="召回退库（待中心库签收）" value="recall" />
              <el-option label="隔离（原库房隔离）" value="isolate" />
            </el-select>
          </label>
          <label>
            <span>库存范围</span>
            <el-select v-model="recallScope" popper-class="spd-select-popper" aria-label="库存范围" @change="applyRecallScope">
              <el-option :label="recallBusinessType === 'recall' ? '全部非中心库' : '全部库房'" value="all" />
              <el-option v-if="recallBusinessType === 'isolate'" label="一级库" value="primary" />
              <el-option label="二级库" value="secondary" />
              <el-option label="三级库" value="tertiary" />
            </el-select>
          </label>
          <label>
            <span>科室</span>
            <el-select
              v-model="form.deptName"
              popper-class="spd-select-popper"
              placeholder="请选择科室"
              aria-label="科室"
              :disabled="!['secondary', 'tertiary'].includes(recallScope)"
            >
              <el-option v-for="item in options.departments" :key="item.deptCode" :label="item.deptName" :value="item.deptName" />
            </el-select>
          </label>
          <label>
            <span>库房</span>
            <el-select
              v-model="form.warehouseName"
              popper-class="spd-select-popper"
              placeholder="请选择库房"
              aria-label="库房"
              :disabled="recallScope === 'all'"
            >
              <el-option v-for="item in warehouseChoices" :key="item.warehouseName" :label="item.warehouseName" :value="item.warehouseName" />
            </el-select>
          </label>
          <label class="wide">
            <span>商品</span>
            <el-select v-model="form.productCode" popper-class="spd-select-popper" placeholder="请选择商品" aria-label="商品">
              <el-option
                v-for="item in options.products"
                :key="item.productCode"
                :label="`${item.productName}（${item.productCode}）`"
                :value="item.productCode"
              />
            </el-select>
          </label>
          <label><span>批号</span><input v-model.trim="recallBatchNo" class="md-input" required placeholder="系统批号或生产批号" /></label>
          <label><span>原因</span><input v-model.trim="form.reason" class="md-input" required placeholder="填写召回或隔离原因" /></label>
        </div>
        <StatusMessage :message="recallDialogError" tone="error" role="alert" />
      </form>
      </template>

      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="recallSubmitting" @click="recallDialogOpen = false"></SpdButton>
        <SpdButton tone="primary" :disabled="recallSubmitting" :loading="recallSubmitting" @click="submitRecallDialog">
          {{ recallSubmitting ? '正在提交...' : '确认登记' }}
        </SpdButton>
      </template>
    </BaseModal>

    <!-- 登记消耗确认弹窗
         【标准化】与全站标准弹窗同构：
           · BaseModal 外壳（align-center —— 垂直居中）；
           · 标准头部（浅色渐变底 + 深色字 + 3px 主色竖条）；
           · 纯白主体 + 标准底部按钮条（1px 上边框 + 按钮右对齐）。
         【交互 —— 用户原话：「应该点击出现弹窗要用户去做选择，再去消耗」
           点「登记消耗」→ **弹窗一定出现** → 在弹窗里
             · 扫码 / 输码 + 「查询」精确识别（定数包码 / UDI / 唯一码），或
             · 在「可选商品」列表里点选一行（不必扫码）
           → 填本次消耗数量 → 看「当前库存 / 登记后剩余」
           → 点「确认登记消耗」才真正扣减库存。 -->
    <BaseModal
      :open="consumptionConfirmOpen"
      title="登记消耗"
      subtitle="科室消耗"
      size="lg"
      body-max-height="76vh"
      cancel-text="取消"
      confirm-text="确认登记消耗"
      :loading="consumptionSubmitting"
      :close-on-overlay="!consumptionSubmitting"
      @close="consumptionConfirmOpen = false"
      @confirm="submitConsumptionConfirm"
    >
      <template #body>
      <!-- 【两段式】上：选择区（扫码/选商品 + 数量）；下：确认摘要 -->
      <div class="spd-modal-split oc-consumption-dialog">
        <!-- ================= 选择区 ================= -->
        <div class="spd-modal-split__form">
          <div class="spd-modal-form oc-consumption-dialog__form">
            <div class="spd-modal-section-title">选择消耗商品</div>

            <!-- 扫码 / 输码：精确识别（定数包码 / UDI / 唯一码） -->
            <label class="oc-consumption-dialog__code">
              <span>定数包码 / UDI / 唯一码</span>
              <div class="oc-consumption-dialog__code-row">
                <input
                  v-model.trim="consumptionDialogCode"
                  placeholder="扫码或输入定数包码、UDI、唯一码"
                  @keyup.enter="resolveConsumptionInDialog"
                />
                <SpdButton
                  label="查询"
                  tone="neutral"
                  :loading="consumptionDialogResolving"
                  @click="resolveConsumptionInDialog"
                ></SpdButton>
              </div>
            </label>

            <!-- 本次消耗数量 -->
            <label>
              <span>本次登记消耗数量</span>
              <input
                v-integer-quantity
                v-model.number="consumptionDialogQty"
                type="number"
                min="1"
                placeholder="请输入消耗数量"
              />
            </label>

            <!-- 可选商品：点选一行即完成选择（不必扫码） -->
            <div class="spd-modal-section-title oc-consumption-dialog__list-title">
              可选商品
              <span class="muted-hint">当前库房有可用库存的商品，点一行即选中</span>
            </div>
            <div class="oc-consumption-dialog__list">
              <table class="spd-modal-table">
                <thead>
                  <tr>
                    <th>商品</th>
                    <th>系统批次</th>
                    <th class="is-num">可用库存</th>
                    <th class="col-action">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="row in consumptionDialogBalances"
                    :key="`${row.productCode}-${row.systemBatchNo}`"
                    :class="{ 'is-selected': consumptionDialogSelectedBalance?.systemBatchNo === row.systemBatchNo && consumptionDialogSelectedBalance?.productCode === row.productCode }"
                    @click="selectConsumptionDialogBalance(row)"
                  >
                    <td>
                      <div class="cell-stack">
                        <span class="cell-stack__main">{{ row.productName }}</span>
                        <span class="cell-stack__sub">{{ row.productCode }}</span>
                      </div>
                    </td>
                    <td>{{ row.systemBatchNo || '-' }}</td>
                    <td class="is-num">{{ row.availableQty }}</td>
                    <td class="col-action">
                      <SpdButton
                        label="选择"
                        tone="primary"
                        variant="ghost"
                        @click.stop="selectConsumptionDialogBalance(row)"
                      ></SpdButton>
                    </td>
                  </tr>
                  <tr v-if="!consumptionDialogBalances.length">
                    <td colspan="4" class="is-empty">当前库房没有可用库存的商品，请先扫码识别</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>

        <!-- ================= 确认摘要 ================= -->
        <div class="spd-modal-split__table">
          <div class="oc-consumption-summary">
            <dl>
              <div class="oc-consumption-summary__row">
                <dt>商品</dt>
                <dd>
                  <strong>{{ consumptionDialogProduct.name }}</strong>
                  <span class="oc-consumption-summary__meta">
                    编码 {{ consumptionDialogProduct.code }} · 规格 {{ consumptionDialogProduct.spec }} · 来源：{{ consumptionDialogProduct.sourceLabel }}
                  </span>
                </dd>
              </div>
              <div class="oc-consumption-summary__row">
                <dt>库房</dt>
                <dd>{{ consumptionDialogProduct.warehouse }}</dd>
              </div>
              <div class="oc-consumption-summary__row">
                <dt>本次登记消耗数量</dt>
                <dd class="oc-consumption-summary__value">{{ consumptionDialogRequestQty }} {{ consumptionDialogProduct.unit }}</dd>
              </div>
              <!-- 【用户诉求】登记消耗时必须让用户看清「已经消耗掉多少、还能消耗多少」。
                   两个数字都直接取自后端账本（resolve 接口 / 库存余额列表），
                   不是前端根据列表行推算的。 -->
              <div class="oc-consumption-summary__row">
                <dt>已消耗数量</dt>
                <dd class="oc-consumption-summary__value">{{ consumptionDialogConsumedQty }} {{ consumptionDialogProduct.unit }}</dd>
              </div>
              <div class="oc-consumption-summary__row">
                <dt>当前库存</dt>
                <dd class="oc-consumption-summary__value">{{ consumptionDialogStockQty }} {{ consumptionDialogProduct.unit }}</dd>
              </div>
              <div class="oc-consumption-summary__row">
                <dt>登记后剩余（可消耗）</dt>
                <dd class="oc-consumption-summary__value" :class="{ 'is-danger': consumptionDialogRemainingQty < 0 }">
                  {{ consumptionDialogRemainingQty }} {{ consumptionDialogProduct.unit }}
                </dd>
              </div>
            </dl>
            <p v-if="!consumptionDialogHasProduct" class="oc-consumption-summary__warn">
              还没有选定商品：请在上方扫码输入定数包码 / UDI / 唯一码并点「查询」，或在「可选商品」列表中点选一行。
            </p>
            <p v-else-if="consumptionDialogRemainingQty < 0" class="oc-consumption-summary__warn">
              剩余数量为负，本次登记数量已超过当前库存，无法登记消耗。
            </p>
            <p v-else class="oc-consumption-summary__hint">
              数量来自当前库房的真实库存账本；登记后库存立即扣减，确认无误再提交。
            </p>
          </div>
        </div>
      </div>
      </template>

      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="consumptionSubmitting" @click="consumptionConfirmOpen = false"></SpdButton>
        <SpdButton
          tone="primary"
          :loading="consumptionSubmitting"
          :disabled="!consumptionDialogHasProduct || consumptionDialogRemainingQty < 0"
          @click="submitConsumptionConfirm"
        >
          {{ consumptionSubmitting ? '正在登记...' : '确认登记消耗' }}
        </SpdButton>
      </template>
    </BaseModal>

    <!-- 【红冲管理的消耗】红冲（反消耗）弹窗
         【标准化】与全站标准弹窗同构：BaseModal 外壳 +
         单层输入框 + 底部按钮右对齐（取消 → 确认红冲）。
         提交走既有 runAction('reverse') 通道，
         与「科室消耗」页行内「反消耗」按钮完全同一条后端链路。 -->
    <BaseModal
      :open="redFlushConsumeOpen"
      title="红冲消耗"
      subtitle="红冲管理"
      size="sm"
      cancel-text="取消"
      confirm-text="确认红冲"
      :loading="redFlushConsumeSubmitting"
      :close-on-overlay="!redFlushConsumeSubmitting"
      @close="redFlushConsumeOpen = false"
      @confirm="submitRedFlushConsume"
    >
      <template #body>
      <form class="oc-red-flush-consume-form" @submit.prevent="submitRedFlushConsume">
        <label>
          <span>消耗单号</span>
          <input
            v-model.trim="redFlushConsumeNo"
            class="md-input"
            type="text"
            placeholder="填写要红冲的科室消耗单号"
            autocomplete="off"
          />
        </label>
        <p class="oc-red-flush-consume-hint">
          红冲后将恢复原批次库存，并撤销该单待确认的结算明细。
        </p>
        <StatusMessage :message="redFlushConsumeError" tone="error" role="alert" />
      </form>
      </template>

      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="redFlushConsumeSubmitting" @click="redFlushConsumeOpen = false"></SpdButton>
        <SpdButton tone="primary" :loading="redFlushConsumeSubmitting" @click="submitRedFlushConsume">
          <template #icon><RotateCcw :size="16" /></template>
          {{ redFlushConsumeSubmitting ? '红冲中...' : '确认红冲' }}
        </SpdButton>
      </template>
    </BaseModal>

    <section v-if="type !== 'settlement' && type !== 'red-flush' && type !== 'high-value' && !isRecallPage"
      class="hospital-catalog-panel"
      :class="{
        'consumption-entry-card': type === 'consumption',
        'delivery-workspace-card': type === 'delivery',
        'shortage-filter-panel': type === 'shortage'
      }">
      <div v-if="type === 'delivery'" class="subnav-tabs delivery-tabs" role="tablist" aria-label="拣配配送业务">
        <button v-for="tab in visibleDeliveryTabs"
          :id="'delivery-tab-' + tab.key" :key="tab.key" type="button" role="tab"
          :aria-selected="deliveryTab === tab.key" :aria-controls="'delivery-panel-' + tab.key"
          :class="{ active: deliveryTab === tab.key }" @click="changeDeliveryTab(tab.key)">
          {{ tab.label }}
        </button>
      </div>
      <template v-if="type !== 'delivery' || deliveryTab === 'picking'">
      <!-- 【标准化 T1】原「业务动作」面板已整体删除。
           它的按钮（智能补货分析 / 提交申领 / 确认拣配出库 / 登记消耗 / 冷链异常）
           已分别移入对应列表的 MdDataTableCard #toolbar，与该列表的「列设置」同一行；
           面板本身在筛选栏与列表之间留下的空白带一并删除。 -->
      <SpdFilterBar
        :class="{ 'consumption-form-grid': type === 'consumption' }"
        :aria-label="filterBarLabel"
        @submit="applyFilterBarFilters"
        @reset="resetFilterBarFilters"
      >
        <label v-if="isRecallPage">
          <span>召回范围</span>
          <!-- 【标准化】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
          <el-select
            v-model="recallScope"
            popper-class="spd-select-popper"
            placeholder="全部"
            aria-label="召回范围"
            @change="applyRecallScope"
          >
            <el-option label="全部" value="all" />
            <el-option label="一级库" value="primary" />
            <el-option label="二级库" value="secondary" />
            <el-option label="三级库" value="tertiary" />
          </el-select>
        </label>
        <label v-if="!isRecallPage || ['secondary', 'tertiary'].includes(recallScope)">
          <span>科室</span>
          <!-- 【G2】拣配配送的科室下拉统一走标准 el-select（单边框，无「框中框」）。 -->
          <el-select
            v-if="type === 'delivery'"
            v-model="pickingFilters.deptCode"
            popper-class="spd-select-popper"
            placeholder="全部授权科室"
            aria-label="科室"
            @change="applyPickingFilters"
          >
            <el-option label="全部授权科室" value="" />
            <el-option
              v-for="item in options.departments"
              :key="item.deptCode"
              :label="item.deptName"
              :value="item.deptCode"
            />
          </el-select>
          <!-- 【G2】科室消耗的下拉统一走标准 el-select（单边框，无「框中框」）。 -->
          <el-select
            v-else-if="type === 'consumption'"
            v-model="form.deptCode"
            popper-class="spd-select-popper"
            placeholder="请选择科室"
          >
            <el-option
              v-for="item in options.departments"
              :key="item.deptCode"
              :label="`${item.deptName}（${item.deptCode}）`"
              :value="item.deptCode"
            />
          </el-select>
          <!-- 【G2】补货任务的科室下拉统一走标准 el-select（单边框）。 -->
          <el-select
            v-else-if="type === 'shortage'"
            v-model="form.deptName"
            popper-class="spd-select-popper"
            placeholder="全院"
            aria-label="科室"
          >
            <el-option label="全院" value="" />
            <el-option
              v-for="item in options.departments"
              :key="item.deptName"
              :label="item.deptName"
              :value="item.deptName"
            />
          </el-select>
          <!-- 【标准化】其余类型（科室申领 / 召回隔离 / PDA 离线）的科室下拉
               统一走标准 el-select（单边框，无「框中框」）。 -->
          <el-select
            v-else
            v-model="form.deptName"
            popper-class="spd-select-popper"
            placeholder="全部科室"
            aria-label="科室"
          >
            <el-option
              v-for="item in options.departments"
              :key="item.deptName"
              :label="item.deptName"
              :value="item.deptName"
            />
          </el-select>
        </label>
        <label v-if="!isRecallPage || recallScope !== 'all'">
          <span>库房</span>
          <!-- 【G2】科室消耗的下拉统一走标准 el-select（单边框，无「框中框」）。 -->
          <el-select
            v-if="type === 'consumption'"
            v-model="form.warehouseId"
            popper-class="spd-select-popper"
            placeholder="请选择库房"
          >
            <el-option
              v-for="item in warehouseChoices"
              :key="item.warehouseId"
              :label="item.warehouseName"
              :value="item.warehouseId"
            />
          </el-select>
          <!-- 【G2】拣配配送 / 补货任务的库房下拉统一走标准 el-select（单边框）。 -->
          <el-select
            v-else-if="type === 'delivery' || type === 'shortage'"
            v-model="form.warehouseName"
            popper-class="spd-select-popper"
            placeholder="请选择库房"
            aria-label="库房"
          >
            <el-option
              v-for="item in warehouseChoices"
              :key="item.warehouseName"
              :label="item.warehouseName"
              :value="item.warehouseName"
            />
          </el-select>
          <!-- 【标准化】其余类型（科室申领 / 召回隔离 / PDA 离线）的库房下拉
               统一走标准 el-select（单边框，无「框中框」）。 -->
          <el-select
            v-else
            v-model="form.warehouseName"
            popper-class="spd-select-popper"
            placeholder="全部库房"
            aria-label="库房"
          >
            <el-option
              v-for="item in warehouseChoices"
              :key="item.warehouseName"
              :label="item.warehouseName"
              :value="item.warehouseName"
            />
          </el-select>
        </label>
        <!-- 【T1 / T2.2】拣配配送的审批日期区间并入本页唯一的筛选栏，
             与科室 / 库房同处一行；重置 → 查询 由 SpdFilterBar 统一提供。 -->
        <template v-if="type === 'delivery'">
          <label>
            <span>审批开始日期</span>
            <el-date-picker
              v-model="pickingFilters.dateFrom"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="开始日期"
              clearable
              popper-class="spd-select-popper"
              class="oc-date-picker"
              :disabled-date="pickingDisableAfterEnd"
            />
          </label>
          <label>
            <span>审批结束日期</span>
            <el-date-picker
              v-model="pickingFilters.dateTo"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="结束日期"
              clearable
              popper-class="spd-select-popper"
              class="oc-date-picker"
              :disabled-date="pickingDisableBeforeStart"
            />
          </label>
        </template>
        <label v-if="!['shortage', 'delivery', 'consumption'].includes(type)">
          <span>商品</span>
          <!-- 【标准化】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
          <el-select
            v-model="form.productCode"
            popper-class="spd-select-popper"
            filterable
            placeholder="全部商品"
            aria-label="商品"
          >
            <el-option
              v-for="item in options.products"
              :key="item.productCode"
              :label="`${item.productCode} / ${item.productName}`"
              :value="item.productCode"
            />
          </el-select>
        </label>
        <template v-if="type === 'consumption'">
          <label class="wide-field">
            <span>扫码识别耗材</span>
            <div class="consumption-code-search">
              <input
                v-model.trim="consumptionQueryCode"
                @input="consumptionResolved = null"
                placeholder="扫码或输入定数包码、UDI、唯一码，回车或点击「查询」识别商品"
                @keyup.enter="resolveConsumption"
              />
              <!-- 【T5】原「定位」按钮已删除：
                   本页只保留**一个**查询动作 —— 筛选栏右侧的标准「查询」按钮。
                   它既提交筛选条件（科室 / 库房），也会在扫码框有内容时
                   顺带按码识别耗材；扫码框内回车同样触发识别。
                   这样页面上不再出现两个语义相近的按钮。 -->
            </div>
          </label>
          <label v-if="consumptionResolved" class="wide-field">
            <span>已识别耗材</span>
            <div class="consumption-resolved">
              <strong>{{ consumptionResolved.productCode }} / {{ consumptionResolved.productName }}</strong>
              <small>{{ consumptionResolved.specModel || '-' }} · {{ consumptionResolved.unit || '-' }} · 来源：{{ consumptionResolved.sourceType === 'package' ? '定数包码' : 'UDI/唯一码' }}<template v-if="consumptionResolved.warehouseName"> · 库房 {{ consumptionResolved.warehouseName }}</template></small>
              <!-- 【消耗登记】登记前必须先看清「已经用掉多少、还能用多少」，
                   两个数字都取自后端真实账本（resolve 接口返回），
                   不是前端根据已登记数据自行推算。 -->
              <span class="consumption-resolved-qty">
                <em>已消耗数量：{{ consumptionConsumedQty }}</em>
                <em>还可消耗数量：{{ consumptionAvailableQty }}</em>
              </span>
            </div>
          </label>
        </template>
        <label v-if="!['shortage', 'delivery'].includes(type) && !isRecallPage"><span>数量</span><input v-integer-quantity v-model.number="form.quantity" type="number" min="1" :readonly="type === 'consumption' && (consumptionResolved?.sourceType === 'package' || Number(consumptionResolved?.highValue) === 1)" /></label>
        <label v-if="type === 'pda'"><span>设备号</span><input v-model="form.deviceNo" /></label>
        <template v-if="type === 'risk'">
          <label v-if="!isRecallPage"><span>温度（冷链）</span><input v-model="form.temperature" type="number" placeholder="冷链异常温度" /></label>
          <label v-if="!isRecallPage">
            <span>召回批号</span>
            <!-- 【标准化】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
            <el-select
              v-model="recallBatchId"
              popper-class="spd-select-popper"
              placeholder="请先选择商品"
              aria-label="召回批号"
              :disabled="recallBatchesLoading || !recallBatches.length"
            >
              <el-option
                v-for="batch in recallBatches"
                :key="String(batch.batchId)"
                :label="`${batch.systemBatchNo}（可用 ${batch.availableQty}）`"
                :value="Number(batch.batchId)"
              />
            </el-select>
          </label>
          <label v-else>
            <span>召回批号</span>
            <input v-model.trim="recallBatchNo" placeholder="填写系统批号或生产批号" />
          </label>
          <label class="wide-field">
            <span>召回原因</span>
            <input v-model.trim="form.reason" placeholder="填写召回原因" />
          </label>
        </template>
        <label v-if="['requisition', 'consumption'].includes(type)" class="wide-field">
          <span>高值唯一码</span>
          <input v-model.trim="form.uniqueCodes" placeholder="扫描或输入唯一码；多码用逗号分隔" />
        </label>
        <template v-if="type === 'shortage'">
          <label>
            <span>补货周期</span>
            <!-- 【G2】补货周期统一走标准 el-select（单边框）。 -->
            <el-select
              v-model="form.replenishmentDays"
              popper-class="spd-select-popper"
              placeholder="请选择补货周期"
              aria-label="补货周期"
            >
              <el-option
                v-for="days in replenishmentDayOptions"
                :key="days"
                :label="`${days} 天`"
                :value="days"
              />
            </el-select>
          </label>
        </template>
      </SpdFilterBar>

            <MdDataTableCard v-if="isRecallPage">
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocRecallInventoryColSettingsAnchorRef"
           
           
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
              :data="pagedRecallInventoryRows"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightOcRecallInventory.maxHeight"
            style="width: 100%"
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
                <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.unitPrice || 0).toFixed(2) }}</span>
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
        <!-- 【T7】每个列表都要有自己的分页器 -->
        <template #pagination>
          <MdPagination
            :page="recallInventoryPage"
            :total-pages="recallInventoryTotalPages"
            :total="recallInventoryTotal"
            :size="recallInventorySize"
            :loading="recallBatchesLoading"
            @update:page="changeRecallInventoryPage"
            @update:size="changeRecallInventorySize"
          />
        </template>
      </MdDataTableCard>

      <div v-if="type === 'delivery'" id="delivery-panel-picking" class="picking-workbench"
        role="tabpanel" aria-labelledby="delivery-tab-picking">
        <section class="picking-panel picking-panel--requisition">
          <!-- 【拣配配送改造】页面上**只有这一张列表**（待拣配申领单）。
               原先同屏并排的「散货拣配 / 可用定数包 / 可用唯一码」三张明细表
               已移入标准弹窗：点击某一行 → 打开「拣配出库」弹窗 →
               在弹窗内完成拣配（明细表 + 分页 + 确认拣配出库）。

               【单边框 / 扁平化】用户报「拣配配送的拣配管理不要拣配出库副标题，
               并且列表去掉外层边框」：
                 · 副标题「拣配出库」与弹窗标题同名，页面上重复；
                   这里改成能说明列表内容的标题「待拣配申领单」。
                 · 外层 .picking-panel--requisition 原本自带 1px 边框 + 24px 内边距，
                   里面的 .md-table-card 又带 1px 边框 → 「框中框」；
                   现在外壳拍平（边框 / 圆角 / 阴影 / 内边距全清），
                   只保留 .md-table-card 这一圈标准边框，
                   与标准页「待审批目录」的结构完全一致。 -->
          <div class="section-title compact">
            <h3>待拣配申领单</h3>
          </div>
                    <MdDataTableCard>
            <template #toolbar>
            <!-- 「列设置」放在工具条最左（与其它标准页一致）。 -->
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocPickingRequisitionColSettingsAnchorRef"
               
               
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
                :data="paginatedPickingRequisitions"
                border
                stripe
                class="ulc-table is-sticky"
                :max-height="fillHeightOcPickingRequisition.maxHeight"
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
                    <span class="ulc-wrap-text">{{ row.requisitionNo }}</span>
                  </template>
                </el-table-column>
                <!-- 【拣配配送改造】状态条独立成一列，
                     不再与「申领单号」挤在同一列里（避免单号被状态条挤断行）。 -->
                <el-table-column
                  column-key="requisitionStatus"
                  v-if="isOcPickingRequisitionColVisible('requisitionStatus')"
                  label="状态"
                  v-bind="ocPickingRequisitionColBinding('requisitionStatus')"
                >
                  <template #header>
                    <span class="ulc-th-text">状态</span>
                  </template>
                  <template #default="{ row }">
                    <SpdStatusChip
                      :tone="String(row.status || '') === 'partial_picked' ? 'warning' : 'neutral'"
                      :label="formatStatusText(row.status)"
                    />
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
                    <span class="ulc-wrap-text">{{ formatDateTime(row.requisitionCreatedAt) }}</span>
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
                    <span class="ulc-wrap-text">{{ formatDateTime(row.partialPickingCompletedAt) }}</span>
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
                    <span class="ulc-wrap-text">{{ row.deptName }}</span>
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
                      <strong>{{ row.productName }}</strong>
                      <span class="muted-cell">{{ row.productCode }}</span>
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
                      <SpdStatusChip tone="neutral" :label="itemTypeLabel(row.itemType)" />
                      <span v-if="row.itemType === 'quota_package'" class="muted-cell">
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
                >
                  <template #header>
                    <span class="ulc-th-text">待拣配</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.remainingQty }}</span>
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
                    <button @click="openPickingDialog(row)" class="ulc-action" type="button">拣配出库</button>
                  </div>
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

        <!-- ===================================================================
             【拣配配送改造】拣配出库弹窗
             -------------------------------------------------------------------
             页面上只保留「待拣配申领单」一张列表；
             以下三张货源明细表（唯一码 / 定数包 / 散货）连同分页与
             「确认拣配出库」一起移入弹窗，避免多张列表同屏堆叠。
             =================================================================== -->
        <BaseModal
          :open="pickingDialogOpen"
          :title="pickingDialogTitle"
          subtitle="拣配出库"
          size="xl"
          body-max-height="78vh"
          cancel-text="取消"
          confirm-text="确认拣配出库"
          :loading="deliverySubmitting"
          :close-on-overlay="!deliverySubmitting"
          @close="closePickingDialog"
          @confirm="runAction('delivery')"
        >
          <template #body>
          <div class="picking-dialog__body">
        <!-- 唯一码/UDI 类型：展示申请单绑定的唯一码 -->
        <section v-if="selectedPickingItemType === 'unique_code'" class="picking-panel">
          <div class="section-title compact">
            <h3>可用唯一码 / UDI</h3>
            <span class="muted-hint">已选 {{ selectedPickingUniqueCodes.length }} / 待拣配 {{ selectedPendingQty }}</span>
          </div>
                    <MdDataTableCard class="picking-dialog__card">
            <template #toolbar>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocPickingUniqueCodeColSettingsAnchorRef"
               
               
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
                class="ulc-table is-sticky spd-modal-el-table"
                :max-height="PICKING_DIALOG_TABLE_MAX_HEIGHT"
                style="width: 100%"
                border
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
            <template #pagination>
              <MdPagination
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

        <template v-else>
        <section v-if="selectedPickingItemType === 'quota_package'" class="picking-panel">
          <div class="section-title compact">
            <h3>可用定数包</h3>
            <span class="muted-hint">按申领模板版本和包装规格选择标签</span>
          </div>
          <div class="consumption-code-search picking-package-scan">
            <input v-model.trim="pickingPackageScanCode" placeholder="扫描或输入定数包码" @keyup.enter="scanPickingPackage" />
            <SpdButton label="扫码拣选" tone="primary" @click="scanPickingPackage">
          <template #icon><Search :size="15" /></template>
        </SpdButton>
          </div>
                    <MdDataTableCard class="picking-dialog__card">
            <template #toolbar>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocPickingQuotaPackageColSettingsAnchorRef"
               
               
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
                class="ulc-table is-sticky spd-modal-el-table"
                :max-height="PICKING_DIALOG_TABLE_MAX_HEIGHT"
                style="width: 100%"
                border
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
                    <span class="ulc-wrap-text"><SpdButton variant="link" tone="primary" @click="openPackageDetail(row.labelNo)">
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
                  <MdEmptyState text="请选择申领单和库房后查看可用定数包" />
                </template>
              </el-table>
            </div>
            <template #pagination>
              <MdPagination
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

        <section v-if="selectedPickingItemType === 'loose'" class="picking-panel picking-panel--loose">
          <div class="section-title compact">
            <h3>散货拣配</h3>
            <span class="muted-hint">已选合计 {{ selectedPickingTotal }} / 待拣配 {{ selectedPendingQty }}（基础单位）</span>
          </div>
                    <MdDataTableCard class="picking-dialog__card">
            <template #toolbar>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocPickingLooseColSettingsAnchorRef"
               
               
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
                class="ulc-table is-sticky spd-modal-el-table"
                :max-height="PICKING_DIALOG_TABLE_MAX_HEIGHT"
                style="width: 100%"
                border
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
                  label="拣配数量"
                  v-bind="ocPickingLooseColBinding('pickedQty')"
                >
                  <template #header>
                    <span class="ulc-th-text">拣配数量</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text"><input v-integer-quantity
                      v-model.number="row.pickQty"
                      class="stocktaking-qty-input"
                      type="number"
                      min="0"
                      :max="Number(row.availableQty)" step="1"
                      placeholder="0"
                    /></span>
                  </template>
                </el-table-column>
                <template #empty>
                  <!-- 空态文案与散货查询状态保持一致：
                       加载中 / 查询失败 / 无可用散货 三种情况都给出明确提示，
                       而不是统一显示「暂无可拣配散货」。 -->
                  <MdEmptyState :text="pickingLooseStatus || '暂无可拣配散货'" />
                </template>
              </el-table>
            </div>
            <template #pagination>
              <MdPagination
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
        </template>
          </div>

          </template>

          <template #foot-hint>
            <span class="delivery-action-hint">
              已选 {{ selectedPickingLabels.length }} 个定数包 / {{ selectedPickingUniqueCodes.length }} 个唯一码 / 散货 {{ selectedPickingTotal }}，待拣配 {{ selectedPendingQty }}
            </span>
          </template>

          <template #footer>
            <SpdButton label="取消" tone="neutral" :disabled="deliverySubmitting" @click="closePickingDialog"></SpdButton>
            <SpdButton
              label="确认拣配出库"
              tone="primary"
              :loading="deliverySubmitting"
              :disabled="deliverySubmitting || loading || !selectedPickingItemId || Boolean(pickingLooseStatus)"
              @click="runAction('delivery')"
            >
              <template #icon><Truck :size="18" /></template>
            </SpdButton>
          </template>
        </BaseModal>
      </div>
      </template>

    <section v-else-if="deliveryTab === 'returns' && auth.canWrite('picking-delivery')"
      id="delivery-panel-returns" class="delivery-confirmation-panel" role="tabpanel" aria-labelledby="delivery-tab-returns">
      <StatusMessage :message="returnQueue.error" tone="error" role="alert" />
            <MdDataTableCard>
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocReturnQueueColSettingsAnchorRef"
           
           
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
                <button :disabled="returnQueue.loading || Boolean(confirmingWarehouseReturn)"
                @click="confirmDepartmentReturn(row)" class="ulc-action md-btn md-btn-primary" type="button">确认退库</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无待确认科室退库" />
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
            label="列设置"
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
                @click="confirmRecallReceipt(row)" class="ulc-action md-btn md-btn-primary" type="button">确认签收</button>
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

    <section v-if="type !== 'high-value' && type !== 'delivery'" class="hospital-catalog-panel" :class="{ 'consumption-history-card': type === 'consumption', 'finance-detail-card': type === 'settlement', 'shortage-list-panel': type === 'shortage' }">
      <!-- 【标准化 · 区块标题整块删除】
           用户诉求：科室消耗 / 召回与隔离 / PDA 离线记录 / 结算对账 /
           红冲管理 / 批次调价 各页去掉区块标题，
           页面直接进入「筛选 → 列表 → 分页」（与标准页「待审批目录 /
           医院目录」一致）。
           原先这里渲染的是「消耗记录 / 召回与隔离记录 / 业务单据 /
           结算明细」标题块，现在整块标题（含图标）删除。
           ⚠️ 「业务单据」标题原本被多个类型共用，
              这里按类型精确排除：科室消耗（consumption）、
              召回与隔离（recall-isolation）、PDA 离线记录（pda）、
              结算对账（settlement）、红冲管理（red-flush）都不再显示；
              其余类型（科室申领 / 补货任务等）保留原标题。 -->
      <div v-if="!['consumption', 'pda', 'settlement', 'red-flush'].includes(type) && !isRecallPage" class="section-title">
        <History :size="20" />
        <h3>业务单据</h3>
      </div>
      <div v-if="type === 'settlement'" class="settlement-query">
        <!-- 【T7】结算明细筛选统一改用 SpdFilterBar：
             字段栅格 + 右侧独立操作区，按钮顺序「重置 → 查询」由组件保证。 -->
        <SpdFilterBar class="settlement-filters" aria-label="结算明细查询" @submit="applySettlementFiltersWithGuard" @reset="resetSettlementFilters">
          <label><span>申领开始日期</span>
            <el-date-picker
              v-model="settlementFilters.dateFrom"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="开始日期"
              clearable
              popper-class="spd-select-popper"
              class="oc-date-picker"
              :disabled-date="settlementDisableAfterEnd"
            />
          </label>
          <label><span>申领结束日期</span>
            <el-date-picker
              v-model="settlementFilters.dateTo"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="结束日期"
              clearable
              popper-class="spd-select-popper"
              class="oc-date-picker"
              :disabled-date="settlementDisableBeforeStart"
            />
          </label>
          <label><span>追溯码</span><input v-model.trim="settlementFilters.traceCode" class="md-input" type="search" placeholder="UDI、唯一码或定数包码" /></label>
          <label><span>科室</span><input v-model.trim="settlementFilters.deptName" class="md-input" type="search" placeholder="输入结算科室名称" /></label>
          <label><span>商品信息</span><input v-model.trim="settlementFilters.productKeyword" class="md-input" type="search" placeholder="编码、名称、规格、厂家或注册证" /></label>
          <label>
            <span>结算货型</span>
            <!-- 【标准化】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
            <el-select
              v-model="settlementFilters.goodsType"
              popper-class="spd-select-popper"
              placeholder="全部货型"
              aria-label="结算货型"
              @change="applySettlementFiltersWithGuard"
            >
              <el-option label="全部货型" value="" />
              <el-option label="高值耗材" value="high_value" />
              <el-option label="定数包" value="quota_package" />
              <el-option label="散货" value="loose" />
              <el-option label="待核对货型" value="unknown" />
            </el-select>
          </label>
          <label>
            <span>排序</span>
            <!-- 【标准化】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
            <el-select
              v-model="settlementFilters.sort"
              popper-class="spd-select-popper"
              placeholder="申领时间从新到旧"
              aria-label="排序"
              @change="applySettlementFiltersWithGuard"
            >
              <el-option label="申领时间从新到旧" value="timeDesc" />
              <el-option label="申领时间从旧到新" value="timeAsc" />
              <el-option label="科室名称升序" value="departmentAsc" />
              <el-option label="科室名称降序" value="departmentDesc" />
            </el-select>
          </label>
        </SpdFilterBar>
        <StatusMessage :message="settlementFilterError" tone="error" role="alert" />
      </div>
            <MdDataTableCard v-if="type === 'settlement'">
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocSettlementColSettingsAnchorRef"
           
           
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
        <div class="ulc-table-wrap">
          <el-table
            ref="ocSettlementTableRef"
            :data="rows"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightOcSettlement.maxHeight"
            style="width: 100%"
            :empty-text="'暂无结算明细'"
            @header-dragend="(width: number, oldWidth: number, column: any) => ocSettlementCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="settlementNo"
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
                <span class="ulc-wrap-text">{{ settlementGoodsLabel(row.goodsType) }}</span>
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
        <!-- 【T7】每个列表都要有自己的分页器（与「业务单据」列表共用同一套分页状态） -->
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
          <!-- 【T7】红冲筛选统一改用标准筛选栏 SpdFilterBar：
               按钮顺序「重置 → 查询」由组件保证，与其它标准页一致。 -->
          <SpdFilterBar class="settlement-filters" aria-label="红冲记录查询" @submit="applyRedFlushFilters" @reset="resetRedFlushFilters">
            <label><span>科室</span>
              <!-- 【标准化】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
              <el-select
                v-model="redFlushFilters.deptCode"
                popper-class="spd-select-popper"
                placeholder="全部授权科室"
                aria-label="科室"
                @change="redFlushFilters.warehouseId = ''"
              >
                <el-option label="全部授权科室" value="" />
                <el-option
                  v-for="dept in redFlushOptions.departments"
                  :key="dept.deptCode"
                  :label="dept.deptName"
                  :value="dept.deptCode"
                />
              </el-select>
            </label>
            <label><span>库房</span>
              <!-- 【标准化】下拉统一走标准 el-select（单边框，无「框中框」）。 -->
              <el-select
                v-model="redFlushFilters.warehouseId"
                popper-class="spd-select-popper"
                :placeholder="!redFlushFilters.deptCode ? '请先选择科室' : redFlushWarehouses.length ? '该科室全部库房' : '该科室暂无关联库房'"
                aria-label="库房"
                :disabled="!redFlushFilters.deptCode || !redFlushWarehouses.length"
              >
                <el-option
                  v-for="warehouse in redFlushWarehouses"
                  :key="warehouse.warehouseId"
                  :label="warehouse.warehouseName"
                  :value="String(warehouse.warehouseId)"
                />
              </el-select>
            </label>
          </SpdFilterBar>
          <StatusMessage :message="redFlushError" tone="error" role="alert" />
        </div>
              <MdDataTableCard>
        <template #toolbar>
        <!-- 【红冲管理的消耗】发起红冲（反消耗）的入口。
             动作按钮与「列设置」同一行，且位于「列设置」之前。
             权限按后端 RBAC 映射：/operational-closure/consumptions/{no}/reverse
             → reverse-consumption:write。 -->
        <SpdButton
          label="红冲消耗"
          tone="primary"
          v-if="auth.hasPermission('reverse-consumption:write')"
          @click="openRedFlushConsumeDialog"
        >
          <template #icon><RotateCcw :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocRedFlushColSettingsAnchorRef"
           
           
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
                <span class="ulc-wrap-text">{{ row.flushType === 'reverse_consumption' ? '反消耗' : formatBusinessText(row.flushType) }}</span>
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
            <template #empty>
              <MdEmptyState text="暂无红冲记录" />
            </template>
          </el-table>
        </div>
        <!-- 【T7】每个列表都要有自己的分页器（与「业务单据」列表共用同一套分页状态） -->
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
          <!-- 【T7】召回与隔离记录筛选统一改用 SpdFilterBar：
               字段栅格 + 右侧独立操作区，按钮顺序「重置 → 查询」由组件保证。 -->
          <SpdFilterBar class="settlement-filters" aria-label="召回与隔离记录查询" @submit="applyRecallHistoryFilters" @reset="resetRecallHistoryFilters">
            <label><span>开始日期</span>
              <el-date-picker
                v-model="recallHistoryFilters.dateFrom"
                type="date"
                format="YYYY-MM-DD"
                value-format="YYYY-MM-DD"
                placeholder="开始日期"
                clearable
                popper-class="spd-select-popper"
                class="oc-date-picker"
                :disabled-date="recallDisableAfterEnd"
              />
            </label>
            <label><span>结束日期</span>
              <el-date-picker
                v-model="recallHistoryFilters.dateTo"
                type="date"
                format="YYYY-MM-DD"
                value-format="YYYY-MM-DD"
                placeholder="结束日期"
                clearable
                popper-class="spd-select-popper"
                class="oc-date-picker"
                :disabled-date="recallDisableBeforeStart"
              />
            </label>
            <label><span>商品名称</span><input v-model.trim="recallHistoryFilters.productName" type="search" class="md-input" /></label>
            <label><span>商品编码</span><input v-model.trim="recallHistoryFilters.productCode" type="search" class="md-input" /></label>
            <label><span>来源科室</span><input v-model.trim="recallHistoryFilters.deptName" type="search" class="md-input" /></label>
          </SpdFilterBar>
          <StatusMessage :message="recallHistoryError" tone="error" role="alert" />
        </div>
                <MdDataTableCard>
          <template #toolbar>
          <!-- 【标准化】召回隔离业务动作已移入本列表工具条，
               与「列设置」同一行（列设置保持工具条最后一项）。
               权限按后端 RBAC 映射：/operational-closure/recalls → recall-isolation:write。 -->
          <SpdButton label="召回隔离" tone="primary" v-if="auth.canWrite('recall-isolation')" @click="openRecallDialog">
            <template #icon><RotateCcw :size="16" /></template>
          </SpdButton>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocRecallHistoryColSettingsAnchorRef"
             
             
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
              :empty-text="'暂无召回与隔离记录'"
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
                  <span class="ulc-wrap-text">{{ row.businessType === 'isolate' ? '库存隔离' : '产品召回' }}</span>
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
                  <span class="ulc-wrap-text">{{ row.sourceDepartments || '-' }}</span>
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
                  <span class="ulc-wrap-text">{{ row.warehouseName || '-' }}</span>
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
                  <span class="ulc-wrap-text">{{ formatStatusText(row.status) }}</span>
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
                  <span class="ulc-wrap-text">{{ formatDateTime(row.receivedTime) }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无召回与隔离记录" />
              </template>
            </el-table>
          </div>
          <!-- 【T7】每个列表都要有自己的分页器（与「业务单据」列表共用同一套分页状态） -->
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
            <!-- 【标准化 T1】原「业务动作」面板的按钮已移入本列表工具条，
                 与「列设置」同一行。 -->
            <SpdButton label="智能补货分析" tone="primary" v-if="type === 'shortage'" @click="openSmartAnalysis">
              <template #icon><AlertTriangle :size="18" /></template>
            </SpdButton>
            <SpdButton label="提交申领" tone="primary" v-if="type === 'requisition'" @click="runAction('requisition')">
              <template #icon><Save :size="18" /></template>
            </SpdButton>
            <SpdButton label="登记消耗" tone="primary" v-if="type === 'consumption'" @click="openConsumptionConfirm">
              <template #icon><PackageCheck :size="18" /></template>
            </SpdButton>
            <SpdButton label="冷链异常" tone="primary" v-if="type === 'risk' && !isRecallPage" @click="runAction('cold')">
              <template #icon><AlertTriangle :size="18" /></template>
            </SpdButton>
            <!-- 【标准化】PDA 离线补传业务动作已移入本列表工具条，
                 与「列设置」同一行（列设置保持工具条最后一项）。
                 权限按后端 RBAC 映射：/operational-closure/pda/offline-upload → pda-offline-record:write。 -->
            <SpdButton label="离线补传" tone="primary" v-if="type === 'pda' && auth.canWrite('pda-offline-record')" @click="runAction('pda')">
              <template #icon><Smartphone :size="16" /></template>
            </SpdButton>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocClosureDocColSettingsAnchorRef"
               
               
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
              :data="rows"
              row-key="bizNo"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightOcClosureDoc.maxHeight"
              style="width: 100%"
              :empty-text="'暂无业务单据'"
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
                  <span class="ulc-wrap-text">{{ row.bizNo }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="recordType"
                v-if="type === 'consumption' && isOcClosureDocColVisible('recordType')"
                label="记录类型"
                v-bind="ocClosureDocColBinding('recordType')"
                align="center"
              >
                <template #header>
                  <span class="ulc-th-text">记录类型</span>
                </template>
                <template #default="{ row }">
                  <!-- 【消耗记录】登记 / 反消耗 / 红冲 三类结果各自成行、各自可辨识。
                       【文字居中】用户报「记录类型的状态条的文字要居中」：
                       这里改用全站唯一的状态条组件 SpdStatusChip，
                       它自带 justify-content:center + text-align:center，
                       文字在状态条内居中、在单元格里也居中。 -->
                  <SpdStatusChip
                    :tone="consumptionRecordType(row).tone"
                    :label="consumptionRecordType(row).label"
                    size="sm"
                    class="oc-consumption-record-type"
                  />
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
                :label="type === 'consumption' ? '科室 / 库房' : '来源/科室'"
                v-bind="ocClosureDocColBinding('deptWarehouse')"
              >
                <template #header>
                  <span class="ulc-th-text">{{ type === 'consumption' ? '科室 / 库房' : '来源/科室' }}</span>
                </template>
                <template #default="{ row }">
                  <template v-if="type === 'consumption'">
                    <span class="ulc-cell-stack">
                      <strong>{{ row.deptName || '-' }}</strong>
                      <span class="muted-cell"><Building2 :size="13" />{{ row.warehouseName || '-' }}</span>
                    </span>
                  </template>
                  <template v-else>{{ row.deptName || row.sourceNo || row.supplierName || row.deviceNo || formatBusinessText(row.eventType) }}</template>
                </template>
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
                :label="type === 'consumption' ? '数量 / 成本金额' : '数量/金额'"
                v-bind="ocClosureDocColBinding('quantity')"
              >
                <template #header>
                  <span class="ulc-th-text">{{ type === 'consumption' ? '数量 / 成本金额' : '数量/金额' }}</span>
                </template>
                <template #default="{ row }">
                  <template v-if="type === 'shortage'">
                    <span class="ulc-cell-stack">
                      <strong>{{ row.quantity || '-' }}</strong>
                      <span class="muted-cell">周期 {{ row.periodDays || '-' }} 天 / 建议 {{ row.formulaReplenishQty ?? '-' }}</span>
                      <span v-if="Number(row.manualAdjusted || 0) === 1" class="muted-cell">人工调整</span>
                    </span>
                  </template>
                  <template v-else-if="type === 'consumption'">
                    <span class="ulc-cell-stack">
                      <strong>{{ row.quantity ?? '-' }}</strong>
                      <span class="muted-cell">成本金额：{{ row.amount ?? '-' }}</span>
                    </span>
                  </template>
                  <template v-else>{{ row.quantity || row.amount || '-' }}</template>
                </template>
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
                      : 'warning'"
                    :label="formatStatusText(row.status)"
                  />
                </template>
              </el-table-column>
              <el-table-column
                column-key="createTime"
                v-if="isOcClosureDocColVisible('createTime')"
                label="时间"
                v-bind="ocClosureDocColBinding('createTime')"
              >
                <template #header>
                  <span class="ulc-th-text">时间</span>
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
                    <button v-if="type === 'consumption' && row.status === 'confirmed' && auth.hasPermission('reverse-consumption:write')"
                      class="ulc-action" type="button" :disabled="reversingConsumption" @click="confirmConsumptionReversal(row)">
                      <RotateCcw :size="15" />
                      反消耗
                    </button>
                    <button v-if="type === 'requisition' && row.status === 'pending_approval'" class="ulc-action" type="button" @click="runAction('approveRequisition', row)">
                      <CheckCircle2 :size="15" />审批
                    </button>
                    <button v-if="type === 'requisition' && row.status === 'pending_approval'" class="ulc-action" type="button" @click="runAction('rejectRequisition', row)">
                      驳回
                    </button>
                    <span v-if="type !== 'consumption'">已联动</span>
                  </div>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无业务单据" />
              </template>
            </el-table>
          </div>
        <!-- 【T7】分页器放进列表卡片的 #pagination 插槽，
             与标准页结构一致（卡片底部自带分页条），
             不再在卡片外单挂一条分页。 -->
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
    </section>

    <HighValueOperationsPanel v-if="type === 'high-value'" />

    <BaseModal
      :open="analysisDialogOpen"
      title="智能补货分析"
      :subtitle="`${analysisMeta?.deptName || form.deptName} / ${analysisMeta?.warehouseName || form.warehouseName}`"
      size="xl"
      body-max-height="78vh"
      cancel-text="取消"
      confirm-text="生成补货任务"
      :loading="analysisLoading"
      @close="analysisDialogOpen = false"
    >
      <template #body>

        <div class="analysis-summary">
          <span>分析周期：{{ analysisMeta?.selectedPeriodDays || effectiveReplenishmentDays }} 天</span>
          <span>公式：周期内科室出库数量 - 当前库房库存</span>
          <span>结果：{{ analysisRows.length }} 条建议</span>
        </div>
        <StatusMessage :message="analysisError" tone="error" />

                <MdDataTableCard>
          <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="warning" variant="ghost" ref="ocReplenishmentAnalysisColSettingsAnchorRef"
             
             
              @click="ocReplenishmentAnalysisCols.settingsOpen.value = !ocReplenishmentAnalysisCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="ocReplenishmentAnalysisCols.settingsOpen.value"
ref="ocReplenishmentAnalysisColSettingsPopRef"
:class="{ 'is-align-right': ocReplenishmentAnalysisColSettingsPop.align.value === 'right', 'is-align-up': ocReplenishmentAnalysisColSettingsPop.vertical.value === 'up' }"
:style="ocReplenishmentAnalysisColSettingsPop.popStyle.value"
:columns="ocReplenishmentAnalysisCols.columns.value"
:visible-column-count="ocReplenishmentAnalysisCols.visibleColumnCount.value"
@toggle="ocReplenishmentAnalysisCols.setColumnVisible"
@move="ocReplenishmentAnalysisCols.moveColumn"
@reset="ocReplenishmentAnalysisCols.resetColumns()"
@confirm="ocReplenishmentAnalysisCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="ocReplenishmentAnalysisTableRef"
              :data="analysisRows"
              stripe
              class="ulc-table is-sticky spd-modal-el-table"
              :max-height="fillHeightOcReplenishmentAnalysis.maxHeight"
              style="width: 100%"
              :empty-text="'暂无补货分析数据'"
              @header-dragend="(width: number, oldWidth: number, column: any) => ocReplenishmentAnalysisCols.handleHeaderDragEnd(width, oldWidth, column)"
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
                  <span class="ulc-wrap-text"><input
                    class="analysis-qty-input"
                    type="number"
                    min="0"
                    :value="row.recommendedQty ?? 0"
                    @input="updateAnalysisQty(row, $event)"
                  />
                  <span class="muted-cell">{{ row.formulaText }}</span></span>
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
                <div class="ulc-actions">
                  <button @click="createTaskFromAnalysis(row)" class="ulc-action btn-primary" type="button"><Save :size="15" />
                    生成任务</button>
                </div>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无补货分析数据" />
              </template>
            </el-table>
          </div>
        </MdDataTableCard>
      </template>

      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="analysisDialogOpen = false"></SpdButton>
      </template>
    </BaseModal>

    <BaseModal
      :open="packageDetailOpen"
      title="定数包明细"
      :subtitle="packageDetail?.labelNo || '加载中...'"
      size="lg"
      body-max-height="76vh"
      cancel-text="关闭"
      @close="closePackageDetail"
    >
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
            <!-- 【标准化】弹窗内列表用 .spd-modal-table（浅灰表头 + 加粗 +
                 纯白行底 + 无斑马纹 + 保留 Hover 高亮），
                 不再复用页面级的 .master-table（那是页面列表规格）。 -->
            <table class="spd-modal-table">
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
                <tr v-if="!packageDetail.sources.length">
                  <td colspan="5" class="approval-empty">暂无来源批次数据</td>
                </tr>
                <tr v-for="source in packageDetail.sources" :key="`${source.batchId}`">
                  <td>{{ source.systemBatchNo || '-' }}</td>
                  <td>{{ source.productionBatchNo || '-' }}</td>
                  <td>{{ source.expireDate || '-' }}</td>
                  <td>{{ source.sourceQty }}</td>
                  <td>¥ {{ Number(source.unitPrice).toFixed(2) }}</td>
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
        <SpdButton label="关闭" tone="neutral" @click="closePackageDetail"></SpdButton>
      </template>
    </BaseModal>

    <!-- 【G5】反消耗确认弹窗：使用全站标准确认组件（视口居中），
         与主数据页的停用/删除确认框完全同构。 -->
    <SpdConfirmDialog
      v-model:open="reverseConsumptionConfirmOpen"
      title="确认反消耗"
      tone="warning"
      confirm-text="确认冲销"
      cancel-text="取消"
      :loading="reversingConsumption"
      :description="`确认冲销消耗单「${reverseConsumptionTarget?.bizNo || ''}」？冲销后将恢复原批次库存，并撤销该单待确认的结算明细。`"
      @confirm="submitConsumptionReversal"
    />
  </section>
</template>

<style scoped>
.settlement-query {
  padding: 12px 16px;
}
/* 结算 / 拣配 / 红冲 / 召回 各筛选区统一样式 */
/* 【T7】结算筛选已迁移到 SpdFilterBar：字段栅格与右侧操作区
   （重置 → 查询）统一由共享样式表 styles/components/spd-filter-bar.css 接管，
   这里不再重复定义栅格，避免两套规则互相覆盖。 */
.settlement-filters {
  min-width: 0;
}
.settlement-query-actions {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}
.settlement-filters span { color: var(--md-text-secondary, var(--spd-p-text-secondary)); font-size: var(--spd-font-size-sm); }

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
  margin-bottom: 0;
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
.delivery-acceptance-page .picking-workbench {
  display: flex;
  flex-direction: column;
  grid-template-columns: none;
  gap: 12px;
  /* 唯一的列表吃掉页面剩余高度，表格体成为独立滚动区。 */
  flex: 1 1 auto;
  min-height: 0;
  overflow: hidden;
}

/* ---- 主列表（待拣配申领单）：占满 ---- */
.delivery-acceptance-page .picking-panel--requisition {
  flex: 1 1 100%;
  min-height: 220px;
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

/* ---------- 【拣配配送改造】拣配出库弹窗 ----------
   标准弹窗形态：
     - align-center 居中于视口；
     - 浅色标准头（3px 主色竖条由 global-standards.override.css 统一提供）；
     - 纯白主体 + 标准底部按钮条（1px 上边框）。
   弹窗内只放**一张**货源明细表 + 它的分页 + 底部「确认拣配出库」。
   ------------------------------------------------------------------- */

.picking-dialog__body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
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
  flex-direction: column;
  flex: 0 0 auto;
  min-height: 0;
}

.base-modal .picking-dialog__card :deep(.md-table-wrap) {
  flex: 0 0 auto;
  min-height: 0;
}

.base-modal .picking-dialog__card :deep(.ulc-table-wrap) {
  flex: 0 0 auto;
  min-height: 0;
  max-height: none;
}

/* 表体超出上限时由 el-table 自己滚动（表头保持可见） */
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
  background: linear-gradient(115deg, var(--spd-p-bg) 0%, var(--spd-p-bg) 72%, var(--spd-p-info-bg) 100%);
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
.consumption-saas-page .consumption-form-grid select {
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
.consumption-saas-page .consumption-form-grid select:focus {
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
  background: linear-gradient(180deg, color-mix(in srgb, var(--spd-p-primary-strong) 4%, transparent) 0%, color-mix(in srgb, var(--spd-p-primary-strong) 0%, transparent) 100%);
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
  gap: 14px !important;
  padding: 16px 20px 24px;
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
  background: linear-gradient(180deg, var(--spd-p-bg-subtle) 0%, var(--spd-p-success-bg) 100%) !important;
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
</style>
