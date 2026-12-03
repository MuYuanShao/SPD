<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import BaseModal from '../../components/common/BaseModal.vue'
import BaseConfirmModal from '../../components/common/BaseConfirmModal.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import SpdConfirmDialog from '../../components/common/ConfirmDialog.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'

import { Columns3 } from '@lucide/vue'
import { useFillHeightTable } from '../../composables/useFillHeightTable'
import {
  cancelWarehouseReturn, fetchStockReturnCandidates, fetchStockReturnOptions, fetchStockReturns, submitStockReturn,
  type ReturnCandidate, type ReturnRecord, type ReturnSelection
} from '../../api/stockReturns'

const auth = useAuthStore()
const notify = useNotify()

/* ============================================================
 * 【退货管理】登记退货 / 退货记录 分页签
 * ------------------------------------------------------------
 * 两个业务动作分属不同列表，**不再同屏堆叠**：
 *   - 登记退货：筛选 + 可退库存表 + 底部动作条（提交退库预占）
 *   - 退货记录：筛选 + 只读列表（退货单号 / 类型 / 来源 / 接收方 / 数量 / 状态 / 时间 / 操作）
 * 页签采用标准页签条（.md-tabs + .md-tab），位于页面左上角。
 *
 * 【标准页结构】（对齐「待审批目录 / 医院目录 / 证照管理」）
 *   页面壳 .spd-unified-list
 *     └─ 页签条（.md-tabs）
 *         └─ 面板（role="tabpanel"）
 *             ├─ SpdFilterBar   ← 筛选栏在**顶部**，紧贴它所过滤的表格
 *             ├─ MdDataTableCard（#toolbar 功能按钮 + 列设置 / 表格 / #pagination）
 *             └─ .spd-action-bar（登记退货的业务动作）
 * ============================================================ */
type ReturnTabKey = 'register' | 'records'
const activeReturnTab = ref<ReturnTabKey>('register')

/** 只读用户没有「登记退货」权限时，分页签里不出现该页签。 */
const returnTabs = computed(() => {
  const tabs: Array<{ key: ReturnTabKey; label: string }> = []
  if (canWrite.value) tabs.push({ key: 'register', label: '登记退货' })
  tabs.push({ key: 'records', label: '退货记录' })
  return tabs
})

/** 切换分页签时保证选中项始终合法（只读用户直接落到「退货记录」）。 */
watch(activeReturnTab, (value) => {
  if (!returnTabs.value.some((tab) => tab.key === value)) {
    activeReturnTab.value = returnTabs.value[0]?.key ?? 'records'
  }
})

const kind = ref<'department' | 'supplier'>('department')
const selectionType = ref<ReturnSelection>('batch')
const sourceId = ref<number | ''>('')
const centerId = ref<number | ''>('')
const supplierId = ref<number | ''>('')
const batchNo = ref('')
const keyword = ref('')
/**
 * 【规格型号】候选表里对应列「规格型号」（specModel）。
 * ------------------------------------------------------------
 * 后端 /stock-returns/candidates 的 keyword 参数只匹配
 * 商品编码 / 商品名称 / 批号 / 唯一码 / 包码，**不匹配规格型号**；
 * 而 specModel 本身是候选行回传字段，因此这里做**前端二次过滤**：
 * 先用后端条件缩小范围，再在前端按规格型号继续收敛。
 */
const specModel = ref('')
/**
 * 【可退数量下限】候选表里对应列「可退数量」（availableQuantity）。
 * ------------------------------------------------------------
 * 后端 candidates 接口不支持数量区间查询，
 * 而 availableQuantity 是候选行回传字段，
 * 因此这里做**前端二次过滤**：只保留可退数量 ≥ 下限的行。
 */
const minQuantity = ref<number | ''>('')
/**
 * 【单价上限】候选表里对应列「单价」（unitPrice）。
 * ------------------------------------------------------------
 * 同上：后端不支持价格区间，
 * unitPrice 是候选行回传字段 → 前端二次过滤（单价 ≤ 上限）。
 */
const maxUnitPrice = ref<number | ''>('')
const reason = ref('')
const options = ref<Awaited<ReturnType<typeof fetchStockReturnOptions>>>({ warehouses: [], centers: [], suppliers: [] })
const candidates = ref<ReturnCandidate[]>([])
/* ============================================================
 * 【登记退货页签：筛选条件 ↔ 候选表列 一一对应】
 * ------------------------------------------------------------
 * 后端真实支持的查询参数（StockReturnController.candidates）：
 *   kind / warehouseId / type / destinationWarehouseId /
 *   supplierId / batchNo / keyword
 *
 * ★ 本表的**每一个筛选字段都能在表头找到同名列**，反之亦然
 *   （除了纯操作列「选择」「本次退货」与纯展示列「单位」）。
 *
 *   筛选字段            → 表头列                     取数来源
 *   ─────────────────────────────────────────────────────────────
 *   退货类型            → 列「退货类型」             kind
 *   来源库房            → 列「来源库房」             sourceWarehouse
 *   接收中心库          → 列「接收中心库」           destinationWarehouse
 *   退货供应商          → 列「退货供应商」           supplierName
 *   库存类型            → 列「库存类型」             selectionType
 *   商品编码 / 名称     → 列「商品编码」+「商品名称」 productCode / productName
 *   规格型号            → 列「规格型号」             specModel
 *   批号                → 列「批号 / 库存码」        batchNo
 *   可退数量            → 列「可退数量」             availableQuantity
 *   单价                → 列「单价」                 unitPrice
 *
 * 后端参数 → 表格列（逐字核对 StockReturnService.candidates 的 SQL）：
 *   kind                  → 列「退货类型」    （前端渲染，后端按所有权语义过滤）
 *   warehouseId           → 列「来源库房」    sourceWarehouse
 *   destinationWarehouseId→ 列「接收中心库」  destinationWarehouse
 *   supplierId            → 列「退货供应商」  supplierName
 *   type                  → 列「库存类型」    selectionType
 *   batchNo               → 列「批号 / 库存码」batchNo
 *   keyword               → 列「商品编码」/「商品名称」/「批号 / 库存码」
 *   （前端二次过滤）      → 列「规格型号」/「可退数量」/「单价」
 * ============================================================ */
/* 【T3】可退库存查询结果是非分页接口（一次返回全部候选行），
   但标准页要求「每个列表都要有自己的分页器」。这里在前端分页，
   让列表底部始终有可见的分页条，与其它标准页交互一致。 */
const candidatePage = ref(1)
const candidateSize = ref(10)
/**
 * 前端二次过滤后的候选行。
 * ------------------------------------------------------------
 * 后端 keyword 不匹配规格型号、也不支持数量 / 价格区间，
 * 而 specModel / availableQuantity / unitPrice 都是候选行回传字段，
 * 因此这三项在前端继续收敛，保证「筛选项 ↔ 表头列」严格对应。
 */
const specMatchedCandidates = computed(() => {
  const keywordText = specModel.value.trim().toLowerCase()
  const minQty = minQuantity.value === '' || minQuantity.value == null ? null : Number(minQuantity.value)
  const maxPrice = maxUnitPrice.value === '' || maxUnitPrice.value == null ? null : Number(maxUnitPrice.value)
  return candidates.value.filter(row => {
    if (keywordText && !String(row.specModel ?? '').toLowerCase().includes(keywordText)) return false
    if (minQty != null && Number(row.availableQuantity ?? 0) < minQty) return false
    if (maxPrice != null) {
      const price = row.unitPrice == null ? null : Number(row.unitPrice)
      // 单价未维护（null）的行不参与上限过滤，避免把「未知价格」误判为超限
      if (price != null && price > maxPrice) return false
    }
    return true
  })
})
const candidateTotal = computed(() => specMatchedCandidates.value.length)
const candidateTotalPages = computed(() => Math.max(1, Math.ceil(candidateTotal.value / Math.max(candidateSize.value, 1))))
const pagedCandidates = computed(() => {
  const start = (candidatePage.value - 1) * candidateSize.value
  return specMatchedCandidates.value.slice(start, start + candidateSize.value)
})
function changeCandidatePage(next: number) {
  candidatePage.value = Math.min(Math.max(next, 1), candidateTotalPages.value)
}
function changeCandidateSize(next: number) {
  candidateSize.value = next
  candidatePage.value = 1
}
const records = ref<ReturnRecord[]>([])
/* ============================================================
 * 【退货记录页签：筛选条件 ↔ 退货记录表列 一一对应】
 * ------------------------------------------------------------
 * 后端 /stock-returns 是**非分页、无查询参数**的只读接口
 * （StockReturnController.records() 不接受任何筛选参数），
 * 因此这些条件**全部在前端本地过滤**。
 *
 * ★ 本表的**每一个筛选字段都能在表头找到同名列**，
 *   唯一没有筛选条件的列是「操作」（纯操作列，无筛选语义）。
 *
 *   筛选字段   → 表头列          取数来源
 *   ────────────────────────────────────────────────
 *   退货单号   → 列「退货单号」   returnNo
 *   类型       → 列「类型」       kind（科室退库 / 供应商退货）
 *   来源库房   → 列「来源库房」   sourceWarehouse
 *   接收方     → 列「接收方」     destinationWarehouse || supplierName
 *   基本数量   → 列「基本数量」   quantity
 *   状态       → 列「状态」       status
 *   登记时间   → 列「登记时间」   createTime
 * ============================================================ */
const recordFilters = ref({
  returnNo: '',
  kind: '' as '' | 'department' | 'supplier',
  sourceWarehouse: '',
  receiver: '',
  minQuantity: '' as '' | number,
  reason: '',
  status: '',
  dateRange: [] as string[]
})
/* 【T3】退货记录列表是**非分页**接口（/stock-returns 返回全量数组），
   但标准页要求「每个列表都要有自己的分页器」。这里在前端做分页，
   保证列表底部有可见的分页器，且与其它标准页的交互一致。 */
const recordPage = ref(1)
const recordSize = ref(20)
/** 本地过滤后的记录（筛选条件 → 表格列，一一对应） */
const filteredRecords = computed(() => {
  const filters = recordFilters.value
  const keyword = filters.returnNo.trim().toLowerCase()
  const receiver = filters.receiver.trim().toLowerCase()
  const source = filters.sourceWarehouse.trim().toLowerCase()
  const reasonText = filters.reason.trim().toLowerCase()
  const minQty = filters.minQuantity === '' || filters.minQuantity == null ? null : Number(filters.minQuantity)
  const [startDate, endDate] = filters.dateRange ?? []
  return records.value.filter(row => {
    if (keyword && !String(row.returnNo ?? '').toLowerCase().includes(keyword)) return false
    if (filters.kind && row.kind !== filters.kind) return false
    if (source && !String(row.sourceWarehouse ?? '').toLowerCase().includes(source)) return false
    if (reasonText && !String(row.reason ?? '').toLowerCase().includes(reasonText)) return false
    if (receiver) {
      const text = `${row.destinationWarehouse ?? ''} ${row.supplierName ?? ''}`.toLowerCase()
      if (!text.includes(receiver)) return false
    }
    if (minQty != null && Number(row.quantity ?? 0) < minQty) return false
    if (filters.status && row.status !== filters.status) return false
    if (startDate || endDate) {
      const day = String(row.createTime ?? '').slice(0, 10)
      if (!day) return false
      if (startDate && day < startDate) return false
      if (endDate && day > endDate) return false
    }
    return true
  })
})
const recordTotal = computed(() => filteredRecords.value.length)
const recordTotalPages = computed(() => Math.max(1, Math.ceil(recordTotal.value / Math.max(recordSize.value, 1))))
const pagedRecords = computed(() => {
  const start = (recordPage.value - 1) * recordSize.value
  return filteredRecords.value.slice(start, start + recordSize.value)
})
function changeRecordPage(next: number) {
  recordPage.value = Math.min(Math.max(next, 1), recordTotalPages.value)
}
function changeRecordSize(next: number) {
  recordSize.value = next
  recordPage.value = 1
}
/** 退货记录筛选：重置后回到第一页。 */
function searchRecords() {
  recordPage.value = 1
}
/** 退货记录筛选：清空全部条件（条件变化后回到第一页）。 */
function resetRecordFilters() {
  recordFilters.value = { returnNo: '', kind: '', sourceWarehouse: '', receiver: '', minQuantity: '', reason: '', status: '', dateRange: [] }
  recordPage.value = 1
}
watch(
  () => recordFilters.value,
  () => { recordPage.value = 1 },
  { deep: true }
)
const selected = ref<Record<number, number>>({})
const loading = ref(false)
const searching = ref(false)
const submitting = ref(false)
const confirmationOpen = ref(false)
const error = ref('')
let searchVersion = 0
let retryRequest: { fingerprint: string; key: string } | undefined

/* ============================================================
 * 【二次确认弹窗 · 全站标准 BaseConfirmModal】
 * ------------------------------------------------------------
 * 供应商退货的「确认提交」原先走 Element Plus 的 ElMessageBox.confirm。
 * 该弹窗在本项目里被 styles/components/modal.css 覆写后
 * `.el-overlay-message-box` 退化成 position: static / display: block，
 * 弹窗被挤到视口左上角（实测 dCenterX=-160px、dCenterY=-329px），
 * 既不居中也不可用。
 * 现统一改走 BaseConfirmModal（复用 BaseModal 的绝对居中外壳）。
 * ============================================================ */
const supplierConfirmOpen = ref(false)
const supplierConfirmLoading = ref(false)
const supplierConfirmRows = ref<ReturnCandidate[]>([])

/** 打开供应商退货二次确认弹窗 */
function askSupplierConfirm(items: ReturnCandidate[]) {
  supplierConfirmRows.value = items
  supplierConfirmOpen.value = true
}

/**
 * 来源库房候选：科室退库只允许二级库；供应商退货可从一级 / 中心 / 二级库发起。
 */
const warehouses = computed(() => options.value.warehouses.filter(item => {
  const type = item.type || ''
  return kind.value === 'department' ? type.includes('二级') : /一级|中心|二级/.test(type)
}))
/** 接收中心库候选：只列出与来源库房同院区的中心库。 */
const centers = computed(() => {
  const campus = warehouses.value.find(item => item.id === sourceId.value)?.campus
  return options.value.centers.filter(item => campus && campus === item.campus)
})
/**
 * 查询前置条件是否齐备：
 *   - 科室退库：必须选定来源二级库 + 接收中心库
 *   - 供应商退货：必须选定来源库房 + 退货供应商
 */
const choiceReady = computed(() => Boolean(sourceId.value && (kind.value === 'supplier' ? supplierId.value : centerId.value)))
/** 已勾选的候选行（从服务端候选集合里取，避免选到已被规格型号过滤掉的行）。 */
const selectedItems = computed(() => candidates.value.filter(row => row.id in selected.value))
const canWrite = computed(() => auth.canWrite('stock-return'))
const money = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' })
const confirmationRows = computed(() => selectedItems.value.map(row => {
  const quantity = Number(selected.value[row.id])
  // 批次价格保留四位小数，按明细金额四舍五入到分后再汇总。
  const priceInTenThousandths = row.unitPrice == null ? null : Math.round(Number(row.unitPrice) * 10000)
  const amount = priceInTenThousandths == null ? null : Math.round(priceInTenThousandths * quantity / 100)
  return { ...row, quantity, baseQuantity: quantity * (row.packageQuantity ?? 1), amount }
}))
const quantitySummary = computed(() => {
  const totals = new Map<string, number>()
  for (const row of confirmationRows.value) {
    const unit = row.unit || '（单位未维护）'
    totals.set(unit, (totals.get(unit) ?? 0) + row.baseQuantity)
  }
  return Array.from(totals, ([unit, quantity]) => `${quantity} ${unit}`).join('、')
})
const amountSummary = computed(() => confirmationRows.value.some(row => row.amount == null)
  ? '金额待核实'
  : money.format(confirmationRows.value.reduce((total, row) => total + (row.amount ?? 0), 0) / 100))

/* ============================================================
 * 状态条（统一走全站通用 SpdStatusChip）
 *   已完成        → success
 *   已取消        → neutral（已作废的中性语义，不用危险红）
 *   待拣配配送确认 → warning（待处理）
 * ============================================================ */
const RETURN_STATUS_TEXT: Record<string, string> = {
  pending_confirm: '待拣配配送确认',
  confirmed: '已完成',
  cancelled: '已取消'
}
function returnStatusText(status: string): string {
  return RETURN_STATUS_TEXT[status] ?? status
}
function returnStatusTone(status: string): SpdStatusChipTone {
  if (status === 'confirmed') return 'success'
  if (status === 'cancelled') return 'neutral'
  return 'warning'
}
/** 退货类型文案 */
function returnKindText(kindValue: string): string {
  return kindValue === 'department' ? '科室退库' : '供应商退货'
}

/**
 * 库存类型文案（与筛选条件「库存类型」的下拉项一一对应）。
 * 后端在候选行里回传 selectionType，这里只是把它渲染成中文。
 */
const CANDIDATE_TYPE_TEXT: Record<string, string> = {
  batch: '散货批次',
  trace: '高值唯一码',
  package: '定数包码'
}
function candidateTypeText(typeValue?: string): string {
  return (typeValue && CANDIDATE_TYPE_TEXT[typeValue]) || '—'
}

watch(kind, () => {
  sourceId.value = ''
  supplierId.value = ''
  centerId.value = ''
})
watch(centers, values => {
  if (!values.some(item => item.id === centerId.value)) centerId.value = values.length === 1 ? values[0].id : ''
})
watch([kind, sourceId, supplierId, centerId, selectionType], () => {
  searchVersion++
  searching.value = false
  candidates.value = []
  selected.value = {}
  candidatePage.value = 1
})
/**
 * 【前端二次过滤条件】规格型号 / 可退数量 / 单价。
 * ------------------------------------------------------------
 * 这三项只在前端收敛候选行（后端接口不支持），
 * 条件变化后必须回到第一页，否则用户可能停在已被过滤掉的空页上。
 */
watch([specModel, minQuantity, maxUnitPrice], () => {
  candidatePage.value = 1
})

async function refresh() {
  loading.value = true
  error.value = ''
  try {
    const [filterOptions, rows] = await Promise.all([fetchStockReturnOptions(), fetchStockReturns()])
    options.value = filterOptions
    records.value = rows
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '退货记录加载失败'
  } finally {
    loading.value = false
  }
}

/**
 * 查询可退库存。
 * ---------------------------------------------------------------------
 * 筛选条件与候选表列的对应关系（与后端 /stock-returns/candidates 一致）：
 *   退货类型 kind        → 后端按所有权语义过滤（科室退库=二级库退回中心库；
 *                          供应商退货=库存来源供应商 = 所选供应商）
 *   来源库房 sourceId     → 候选行所在库房（列「来源库房」）
 *   接收中心库 centerId   → 科室退库时限定「商品可调拨到该中心库」（列「接收中心库」）
 *   退货供应商 supplierId → 供应商退货时限定「库存确实来自该供应商」（列「退货供应商」）
 *   库存类型 selectionType→ batch（散货）/ trace（唯一码）/ package（定数包）（列「库存类型」）
 *   批号 batchNo         → 系统批号 / 生产批号（列「批号 / 库存码」）
 *   关键字 keyword       → 商品编码 / 商品名称 / 库存码（列「商品编码 / 商品名称」）
 *   规格型号 specModel   → 前端二次过滤（列「规格型号」）
 */
async function search() {
  if (!choiceReady.value || !sourceId.value) {
    notify.warning(kind.value === 'supplier' ? '请选择来源库房与退货供应商' : '请选择来源库房与接收中心库')
    return
  }
  const version = ++searchVersion
  searching.value = true
  candidates.value = []
  selected.value = {}
  candidatePage.value = 1
  error.value = ''
  try {
    const result = await fetchStockReturnCandidates({
      kind: kind.value,
      warehouseId: sourceId.value,
      destinationWarehouseId: kind.value === 'department' ? (centerId.value || undefined) : undefined,
      supplierId: kind.value === 'supplier' ? (supplierId.value || undefined) : undefined,
      type: selectionType.value,
      batchNo: batchNo.value.trim(),
      keyword: keyword.value.trim()
    })
    if (version === searchVersion) candidates.value = result
  } catch (cause) {
    if (version === searchVersion) error.value = cause instanceof Error ? cause.message : '可退库存查询失败'
  } finally {
    if (version === searchVersion) searching.value = false
  }
}

/**
 * 【T3】筛选栏「重置」：清空筛选条件并按默认条件重新查询。
 *
 * 与标准页一致：重置 = 清空条件 + 立即按默认条件刷新列表，
 * 而不是只清空输入框（那样列表还是旧数据，用户会以为没生效）。
 */
function resetFilters() {
  kind.value = 'department'
  selectionType.value = 'batch'
  sourceId.value = ''
  centerId.value = ''
  supplierId.value = ''
  batchNo.value = ''
  keyword.value = ''
  specModel.value = ''
  minQuantity.value = ''
  maxUnitPrice.value = ''
  candidates.value = []
  selected.value = {}
  candidatePage.value = 1
  void search()
}

function toggle(row: ReturnCandidate, checked: boolean) {
  if (checked) selected.value[row.id] = 1
  else delete selected.value[row.id]
}

/**
 * 全选状态：当前筛选结果里的行是否**全部**被选中。
 * 用 specMatchedCandidates（规格型号 / 可退数量 / 单价二次过滤后的集合），
 * 保证「全选」覆盖的正是用户在表格里看到的那批行。
 */
const allCandidatesSelected = computed(() =>
  specMatchedCandidates.value.length > 0 &&
  specMatchedCandidates.value.every(row => row.id in selected.value)
)

/** 半选状态：只勾了一部分（用于表头复选框的 indeterminate）。 */
const someCandidatesSelected = computed(() =>
  !allCandidatesSelected.value &&
  specMatchedCandidates.value.some(row => row.id in selected.value)
)

/**
 * 表头全选切换：选中 / 取消**当前筛选结果**中的全部行。
 * 取消时只清掉当前筛选结果内的行，跨页已选的其它行不受影响。
 */
function toggleSelectAllCandidates(checked: boolean) {
  if (!checked) {
    for (const row of specMatchedCandidates.value) delete selected.value[row.id]
    return
  }
  for (const row of specMatchedCandidates.value) {
    // 散货批次默认带出全部可退数量；唯一码 / 定数包固定为 1。
    if (!(row.id in selected.value)) {
      selected.value[row.id] = selectionType.value === 'batch' ? Number(row.availableQuantity) : 1
    }
  }
}

async function submit(confirmed = false) {
  if (!sourceId.value || !choiceReady.value || !canWrite.value || submitting.value || !selectedItems.value.length) return
  const items = selectedItems.value.map(row => ({ id: row.id, quantity: Number(selected.value[row.id]) }))
  if (items.some(item => !Number.isInteger(item.quantity) || item.quantity < 1
    || item.quantity > Number(candidates.value.find(row => row.id === item.id)?.availableQuantity ?? 0))) {
    notify.warning('退货数量须为正整数且不超过可退数量')
    return
  }
  const department = kind.value === 'department'
  /* 【退货原因现在填在确认弹窗里】
     第一次点击（confirmed=false）只是**打开确认弹窗**，
     不再在打开之前就要求填原因 —— 原因输入框就在弹窗里，
     用户看到明细后再填写、再点「确认提交」。
     确认提交（confirmed=true）时才校验原因非空。 */
  if (!department && !confirmed) {
    askSupplierConfirm(selectedItems.value)
    return
  }
  if (department && !confirmed) {
    confirmationOpen.value = true
    return
  }
  if (!reason.value.trim()) {
    notify.warning('请填写退货原因')
    return
  }
  submitting.value = true
  confirmationOpen.value = false
  supplierConfirmOpen.value = false
  try {
    const request = {
      kind: kind.value, sourceWarehouseId: sourceId.value, destinationWarehouseId: centerId.value || undefined,
      supplierId: supplierId.value || undefined, selectionType: selectionType.value, reason: reason.value.trim(), items
    }
    const fingerprint = JSON.stringify(request)
    if (retryRequest?.fingerprint !== fingerprint) {
      const key = Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
      retryRequest = { fingerprint, key }
    }
    const result = await submitStockReturn({ ...request, requestKey: retryRequest.key })
    retryRequest = undefined
    candidates.value = []
    selected.value = {}
    reason.value = ''
    await refresh()
    notify.success(department ? `已预占库存，退库单 ${result.returnNo} 待确认` : `供应商退货已出库：${result.returnNo}`)
  } catch (cause) {
    notify.error(cause instanceof Error ? cause.message : '退货操作失败')
  } finally {
    submitting.value = false
  }
}

/** 供应商退货二次确认弹窗点「确定」→ 真正提交 */
function confirmSupplierReturn() {
  void submit(true)
}

/**
 * 取消退货（取消退库预占）。
 * ---------------------------------------------------------------------
 * 确认弹窗使用全站通用 SpdConfirmDialog：居中、无双边框 / 框中框。
 */
const cancelOpen = ref(false)
const cancelTarget = ref<ReturnRecord | null>(null)

function askCancel(record: ReturnRecord) {
  if (submitting.value) return
  cancelTarget.value = record
  cancelOpen.value = true
}

async function confirmCancel() {
  const record = cancelTarget.value
  if (!record || submitting.value) return
  submitting.value = true
  try {
    await cancelWarehouseReturn(record.returnNo)
    cancelOpen.value = false
    cancelTarget.value = null
    await refresh()
    notify.success('预占库存已释放')
  } catch (cause) {
    notify.error(cause instanceof Error ? cause.message : '取消退货失败')
  } finally {
    submitting.value = false
  }
}

onMounted(refresh)

/* ===== 统一列表：可退库存候选表列配置 =====
   ---------------------------------------------------------------------
   【筛选条件 ↔ 表格列一一对应】（本次修复的核心）
   后端 /stock-returns/candidates 实际回传的列别名（已逐字核对
   backend StockReturnService.candidates 的三段 SQL）：
     id / batchNo / code / productCode / productName / specModel /
     registrationNo / unit / manufacturerName / unitPrice /
     sourceWarehouse / destinationWarehouse / supplierName /
     selectionType / availableQuantity / packageQuantity
   筛选栏的每个字段都能在表里看到自己过滤掉的结果列：
     退货类型   → 列「退货类型」     （前端按 kind 渲染，后端已按所有权语义过滤）
     来源库房   → sourceWarehouse（列「来源库房」）
     接收中心库 → destinationWarehouse（列「接收中心库」）
     退货供应商 → supplierName（列「退货供应商」）
     库存类型   → selectionType（列「库存类型」）
     批号       → batchNo（列「批号 / 库存码」）
     关键词     → productCode / productName / code（列「商品编码」+「商品名称」+「批号 / 库存码」）
     规格型号   → specModel（列「规格型号」，前端二次过滤）
     可退数量   → availableQuantity（列「可退数量」，前端二次过滤）
     单价       → unitPrice（列「单价」，前端二次过滤）
   没有筛选条件的列只有三个，且都有明确理由：
     · 「选择」  —— 纯操作列（勾选框），无筛选语义
     · 「单位」  —— 与「可退数量」同属一行展示的派生量，单独筛选无业务意义
     · 「本次退货」—— 输入列（用户填写的本次退货数量），不是查询条件
   ===================================================================== */
const STOCKRETURNCANDIDATES_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '选择', width: 70, visible: true, weight: 1, minWidth: 56, maxWidth: 90 },
  { key: 'returnKind', label: '退货类型', width: 110, visible: true, weight: 3, minWidth: 100, maxWidth: 170 },
  { key: 'productCode', label: '商品编码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 240 },
  { key: 'productName', label: '商品名称', width: 200, visible: true, flexible: true, idealWidth: 280, weight: 7, minWidth: 140, maxWidth: 400 },
  { key: 'specModel', label: '规格型号', width: 140, visible: true, flexible: true, idealWidth: 180, weight: 4, minWidth: 100, maxWidth: 260 },
  { key: 'batchStock', label: '批号 / 库存码', width: 180, visible: true, weight: 5, minWidth: 130, maxWidth: 300 },
  { key: 'availableQty', label: '可退数量', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'unit', label: '单位', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'unitPrice', label: '单价', width: 110, visible: true, weight: 3, minWidth: 90, maxWidth: 170 },
  { key: 'sourceWarehouse', label: '来源库房', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'destinationWarehouse', label: '接收中心库', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'selectionType', label: '库存类型', width: 110, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'supplierName', label: '退货供应商', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'returnQty', label: '本次退货', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190, fill: true }
]

const stockReturnCandidatesCols = useListColumns({
  /* 【v4】列 key 集合整体重排（旧版是 product / batchNo / stockCode / returnableQty），
     与新的表格列一一对应。升到新 key 是必须的：
     useListColumns.normalize 会丢弃「代码里已删除的列」，
     旧 key 留存会让列设置里出现看不见的幽灵列。
     v4 相比 v3 新增「退货类型」列（returnKind），让筛选栏里的
     「退货类型」有同名列可对应。 */
  storageKey: 'spd-stock-return-candidates-cols-v4',
  defaults: STOCKRETURNCANDIDATES_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const stockReturnCandidatesTableRef = stockReturnCandidatesCols.tableRef
const fillHeightStockReturnCandidates = useFillHeightTable({ tableRef: stockReturnCandidatesTableRef })
const isStockReturnCandidatesColVisible = (key: string) => stockReturnCandidatesCols.isColumnVisible(key)
const stockReturnCandidatesColBinding = (key: string) => stockReturnCandidatesCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const stockReturnCandidatesColSettingsAnchorRef = ref<HTMLElement | null>(null)
const stockReturnCandidatesColSettingsPopRef = ref<HTMLElement | null>(null)
const stockReturnCandidatesColSettingsPop = useColSettingsPopover({
  open: stockReturnCandidatesCols.settingsOpen,
  anchorRef: stockReturnCandidatesColSettingsAnchorRef,
  popRef: stockReturnCandidatesColSettingsPopRef
})

/* ===== 统一列表：退货记录列表列配置 =====
   操作列宽度按「取消退货」4 字按钮 + 内边距留足，保证按钮单行不折行。
   【根因】此前 minWidth 只有 160px，而「取消退货」是 .ulc-action 行内按钮
   （约 4 字 ≈ 72px + 单元格左右内边距 24px ≈ 96px），
   在「大」字号档位（18px）下按钮实际宽度会涨到 ~100px 以上，
   加上 .ulc-actions 的 6px 间距后仍有余量，但 minWidth 160px 在
   单元格内边距收紧时会把按钮挤到换行。现在把下限放宽到 200px，
   上限提到 320px，保证任何字号档位都单行显示。
   ===================================================================== */
const STOCKRETURNLIST_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'returnNo', label: '退货单号', width: 180, visible: true, weight: 4, minWidth: 140, maxWidth: 280 },
  { key: 'type', label: '类型', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'sourceWarehouse', label: '来源库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'receiver', label: '接收方', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'baseQty', label: '基本数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  /* 【退货原因】后端 queryReturns 早就返回 r.reason，此前前端一直没展示，
     导致用户在「退货记录」里看不到任何一条退货的原因。
     现在补上这一列 —— 登记时填的原因在这里有对应落点。 */
  { key: 'reason', label: '退货原因', width: 200, visible: true, weight: 5, minWidth: 120, maxWidth: 320 },
  { key: 'status', label: '状态', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 190 },
  { key: 'recordTime', label: '登记时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 200, visible: true, fill: true, minWidth: 200, maxWidth: 320 }
]

const stockReturnListCols = useListColumns({
  /* v3：新增「退货原因」列（reason）。列 key 集合变化必须升 storageKey，
     否则 useListColumns.normalize 会按旧集合丢弃新列。 */
  storageKey: 'spd-stock-return-list-cols-v3',
  defaults: STOCKRETURNLIST_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const stockReturnListTableRef = stockReturnListCols.tableRef
const fillHeightStockReturnList = useFillHeightTable({ tableRef: stockReturnListTableRef })
const isStockReturnListColVisible = (key: string) => stockReturnListCols.isColumnVisible(key)
const stockReturnListColBinding = (key: string) => stockReturnListCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const stockReturnListActionFix = useActionColumnFix()
const stockReturnListActionFixed = computed(() => stockReturnListActionFix.actionFixedBinding.value)

watch(
  [stockReturnListTableRef],
  () => {
    stockReturnListActionFix.observe(stockReturnListTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const stockReturnListColSettingsAnchorRef = ref<HTMLElement | null>(null)
const stockReturnListColSettingsPopRef = ref<HTMLElement | null>(null)
const stockReturnListColSettingsPop = useColSettingsPopover({
  open: stockReturnListCols.settingsOpen,
  anchorRef: stockReturnListColSettingsAnchorRef,
  popRef: stockReturnListColSettingsPopRef
})

/* ===== 统一列表：确认弹窗内的退货明细表列配置 =====
   弹窗内是标准对话框内容，**不再套 MdDataTableCard**（避免框中框 / 双边框）。
   ⚠️ 弹窗内列表上限 6 列：单位已并入「退货数量」格（上下两行展示），
   因此这里只有 6 个列键，不再单列「单位」。
   ===================================================================== */
const STOCKRETURNITEMS_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'product', label: '商品信息', width: 220, visible: true, flexible: true, idealWidth: 300, weight: 8, minWidth: 140, maxWidth: 460 },
  { key: 'batchStock', label: '批号 / 库存码', width: 170, visible: true, weight: 5, minWidth: 130, maxWidth: 280 },
  { key: 'registrationNo', label: '注册证', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'manufacturer', label: '厂家', width: 160, visible: true, weight: 5, minWidth: 110, maxWidth: 280 },
  { key: 'returnQty', label: '退货数量', width: 130, visible: true, weight: 2, minWidth: 100, maxWidth: 180 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190, fill: true }
]

const stockReturnItemsCols = useListColumns({
  storageKey: 'spd-stock-return-items-cols-v1',
  defaults: STOCKRETURNITEMS_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const stockReturnItemsTableRef = stockReturnItemsCols.tableRef
const fillHeightStockReturnItems = useFillHeightTable({ tableRef: stockReturnItemsTableRef })
const isStockReturnItemsColVisible = (key: string) => stockReturnItemsCols.isColumnVisible(key)
const stockReturnItemsColBinding = (key: string) => stockReturnItemsCols.columnBinding(key)

</script>

<template><section class="return-page spd-unified-list">
    <MdPageHeader crumb="供应链业务" title="退货管理" :loading="loading" @refresh="refresh" />
    <StatusMessage :message="error" tone="error" role="alert" />
    <!-- 【退货管理】标准页签条：登记退货 / 退货记录 二选一显示，同屏只有一张列表。
         无障碍：nav 承担 role="tablist"，每个页签按钮 role="tab" + aria-selected，
         面板 role="tabpanel" + aria-labelledby 指向对应页签，
         页签与面板通过 aria-controls 双向关联（屏幕阅读器可正确播报）。 -->
    <nav class="md-tabs return-tabs" role="tablist" aria-label="退货管理业务">
      <button
        v-for="tab in returnTabs"
        :id="`return-tab-${tab.key}`"
        :key="tab.key"
        type="button"
        role="tab"
        :class="['md-tab', { active: activeReturnTab === tab.key }]"
        :aria-selected="activeReturnTab === tab.key"
        :aria-controls="`return-panel-${tab.key}`"
        :tabindex="activeReturnTab === tab.key ? 0 : -1"
        @click="activeReturnTab = tab.key"
      >
        {{ tab.label }}
      </button>
    </nav>
    <section
      v-if="activeReturnTab === 'register' && canWrite"
      id="return-panel-register"
      class="return-panel"
      role="tabpanel"
      aria-labelledby="return-tab-register"
    >
      <!-- 【可退库存筛选栏】统一使用 SpdFilterBar，位置在**表格正上方**：
           字段栅格 + 右侧独立操作区，按钮顺序「重置 → 查询」由组件保证，
           与标准页（待审批目录 / 医院目录）完全一致，不再自绘查询按钮。
           主动作按钮文案固定为「查询」（组件默认值 submitLabel="查询"）。

           【筛选条件 ↔ 候选表列 一一对应】（本次重构的核心）
             退货类型        → 列「退货类型」                              kind
             来源库房        → 列「来源库房」                              sourceWarehouse
             接收中心库      → 列「接收中心库」                            destinationWarehouse
             退货供应商        → 列「退货供应商」                            supplierName
             库存类型        → 列「库存类型」                              selectionType
             商品编码 / 名称 → 列「商品编码」+ 列「商品名称」               productCode / productName
             规格型号        → 列「规格型号」                              specModel
             批号            → 列「批号 / 库存码」                         batchNo
             可退数量        → 列「可退数量」                              availableQuantity
             单价            → 列「单价」                                  unitPrice
           每个筛选项都能在下方表格里直接看到自己过滤掉的结果行；
           表格里也没有「重要列缺筛选」的情况（详见列配置处的注释）。 -->
      <SpdFilterBar class="return-filter-bar" aria-label="可退库存查询" :loading="searching" @submit="search" @reset="resetFilters">
        <label>
          <span>退货类型</span>
          <el-select v-model="kind" class="return-select" popper-class="spd-select-popper" :disabled="submitting" aria-label="退货类型">
            <el-option label="科室退库至中心库" value="department" />
            <el-option label="退货给供应商" value="supplier" />
          </el-select>
        </label>
        <label>
          <span>来源库房</span>
          <el-select v-model="sourceId" class="return-select" popper-class="spd-select-popper" :disabled="submitting" placeholder="请选择" aria-label="来源库房">
            <el-option v-for="item in warehouses" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </label>
        <label v-if="kind === 'department'">
          <span>接收中心库</span>
          <el-select v-model="centerId" class="return-select" popper-class="spd-select-popper" :disabled="submitting" placeholder="请选择同院区中心库" aria-label="接收中心库">
            <el-option v-for="item in centers" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </label>
        <label v-else>
          <!-- 【筛选条件 ↔ 表头列 同名】筛选标签与表头列统一叫「退货供应商」，
               两者字面完全一致（此前筛选叫「退货供应商」而列叫「库存供应商」，
               正是用户报的「筛选条件和表头对不上」）。
               语义说明：这里选的是「库存来自哪个供应商、这次就退给谁」，
               候选行的该列即库存来源供应商 supplierName。 -->
          <span>退货供应商</span>
          <el-select v-model="supplierId" class="return-select" popper-class="spd-select-popper" :disabled="submitting" placeholder="请选择" aria-label="退货供应商">
            <el-option v-for="item in options.suppliers" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
        </label>
        <label>
          <span>库存类型</span>
          <el-select v-model="selectionType" class="return-select" popper-class="spd-select-popper" :disabled="submitting" aria-label="库存类型">
            <el-option label="散货批次" value="batch" />
            <el-option label="高值唯一码" value="trace" />
            <el-option label="定数包码" value="package" />
          </el-select>
        </label>
        <label>
          <span>商品编码 / 名称</span>
          <el-input v-model.trim="keyword" placeholder="商品编码、商品名称或库存码" :disabled="submitting" aria-label="商品编码或商品名称" />
        </label>
        <label>
          <span>规格型号</span>
          <el-input v-model.trim="specModel" placeholder="按规格型号过滤" :disabled="submitting" aria-label="规格型号" />
        </label>
        <label>
          <span>批号</span>
          <el-input v-model.trim="batchNo" placeholder="系统批号或生产批号" :disabled="submitting" aria-label="批号" />
        </label>
        <!-- 「可退数量」「单价」：后端接口不支持区间查询，
             这里做前端二次过滤，对应表头列「可退数量」「单价」。 -->
        <label>
          <span>可退数量</span>
          <el-input v-model.number="minQuantity" type="number" min="0" step="1" placeholder="不少于" :disabled="submitting" aria-label="可退数量下限" />
        </label>
        <label>
          <span>单价</span>
          <el-input v-model.number="maxUnitPrice" type="number" min="0" step="0.01" placeholder="不高于" :disabled="submitting" aria-label="单价上限" />
        </label>
      </SpdFilterBar>

      <!-- 【退货登记操作区】独立区块，位于**筛选栏正下方**、列表卡片上方。
           内容：
             · 「提交退库预占 / 确认供应商退货」——本页唯一的主动作；
             · 行内提示——说明按钮为何不可用 / 下一步该做什么。

           【为什么单独成块，而不是塞进列表卡片工具条】
             工具条是「列设置」这类**表格辅助操作**的位置；
             而「提交退库预占」是**登记退货**的主动作，它作用的是上方筛选条件
             选出来的库存，必须紧贴筛选栏、位于表格之前，
             用户才能建立「填条件 → 看明细 → 勾选 → 提交」的连续动线。
             放在页面最底部则完全断开（用户滚到底也找不到按钮在哪）。 -->
      <div class="return-register-actions">
        <div class="return-register-actions__main">
          <SpdButton tone="primary" :disabled="submitting || !selectedItems.length"
            :title="selectedItems.length ? `将提交 ${selectedItems.length} 项退货明细` : '请先在表格中勾选需要退货的库存明细'"
            @click="submit()">
            {{ kind === 'department' ? '提交退库预占' : '确认供应商退货' }}
          </SpdButton>
          <span class="return-register-actions__hint" role="status">
            <template v-if="!specMatchedCandidates.length">请先选择来源库房与接收方并「查询」可退库存</template>
            <template v-else-if="!selectedItems.length">请在表格中勾选需要退货的库存明细</template>
            <template v-else>已选 {{ selectedItems.length }} 项，提交时填写退货原因</template>
          </span>
        </div>
        <!-- 【退货类型说明】把两种退货的业务差异讲清楚，
             避免用户看到「提交退库预占」却不知道这一步到底做了什么。 -->
        <p class="return-register-actions__note">
          <template v-if="kind === 'department'">
            提交后：<strong>预占</strong>所选二级库库存，生成退库单待拣配配送确认，确认后转入接收中心库。
          </template>
          <template v-else>
            提交后：<strong>直接扣减</strong>所选库存并生成供应商退货记录。
          </template>
        </p>
      </div>

      <MdDataTableCard>
        <!-- 【标准工具条】只保留「列设置」，靠左排列
             （与「待审批目录」「医院目录」「证照管理」完全一致）。
             「批量选择查询结果」按钮已删除 —— 全选改由表格**表头复选框**完成
             （见下方「选择」列的 #header 插槽）。
             「提交退库预占 / 确认供应商退货」不在这里，
             它是**登记退货**的主动作，已上移到筛选栏下方的独立操作区。 -->
        <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="warning" variant="ghost" ref="stockReturnCandidatesColSettingsAnchorRef"
              @click="stockReturnCandidatesCols.settingsOpen.value = !stockReturnCandidatesCols.settingsOpen.value">
              <template #icon><Columns3 :size="16" /></template>
            </SpdButton>
            <SpdColumnSettings
              v-if="stockReturnCandidatesCols.settingsOpen.value"
              ref="stockReturnCandidatesColSettingsPopRef"
              :class="{ 'is-align-right': stockReturnCandidatesColSettingsPop.align.value === 'right', 'is-align-up': stockReturnCandidatesColSettingsPop.vertical.value === 'up' }"
              :style="stockReturnCandidatesColSettingsPop.popStyle.value"
              :columns="stockReturnCandidatesCols.columns.value"
              :visible-column-count="stockReturnCandidatesCols.visibleColumnCount.value"
              @toggle="stockReturnCandidatesCols.setColumnVisible"
              @move="stockReturnCandidatesCols.moveColumn"
              @reset="stockReturnCandidatesCols.resetColumns()"
              @confirm="stockReturnCandidatesCols.settingsOpen.value = false"
            />
          </div>
        </template>
        <template #meta-extra>
          <span class="md-chip primary">共 {{ candidateTotal.toLocaleString('zh-CN') }} 条</span>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="stockReturnCandidatesTableRef"
            :data="pagedCandidates"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightStockReturnCandidates.maxHeight"
            style="width: 100%"
            @header-dragend="(width: number, oldWidth: number, column: any) => stockReturnCandidatesCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="selection"
              v-if="isStockReturnCandidatesColVisible('selection')"
              label="选择"
              v-bind="stockReturnCandidatesColBinding('selection')"
            >
              <template #header>
                <!-- 【全选】表头复选框一键选中 / 取消选中**当前筛选结果**的全部行。
                     半选态（indeterminate）表示只勾了一部分。
                     此前只有一个页面底部的「批量选择查询结果」按钮，
                     位置远离表格、语义也不直观；现在全选就放在表格里。 -->
                <el-checkbox
                  :model-value="allCandidatesSelected"
                  :indeterminate="someCandidatesSelected"
                  :disabled="submitting || !specMatchedCandidates.length"
                  aria-label="全选当前筛选结果的可退库存"
                  @change="(checked: boolean | string | number) => toggleSelectAllCandidates(Boolean(checked))"
                />
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text"><input type="checkbox" :aria-label="`选择 ${row.code}`" :checked="row.id in selected"
                  :disabled="submitting" @change="toggle(row, ($event.target as HTMLInputElement).checked)" /></span>
              </template>
            </el-table-column>
            <!-- 【退货类型列】让筛选栏的「退货类型」有同名列可对应。
                 后端 candidates 已按 kind（所有权语义）过滤，
                 这里把当前筛选的 kind 渲染成文案，
                 用户能在表里直接看到这一行属于「科室退库」还是「供应商退货」。 -->
            <el-table-column
              column-key="returnKind"
              v-if="isStockReturnCandidatesColVisible('returnKind')"
              label="退货类型"
              v-bind="stockReturnCandidatesColBinding('returnKind')"
            >
              <template #header>
                <span class="ulc-th-text">退货类型</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ returnKindText(kind) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="productCode"
              v-if="isStockReturnCandidatesColVisible('productCode')"
              label="商品编码"
              v-bind="stockReturnCandidatesColBinding('productCode')"
            >
              <template #header>
                <span class="ulc-th-text">商品编码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text">{{ row.productCode }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="productName"
              v-if="isStockReturnCandidatesColVisible('productName')"
              label="商品名称"
              v-bind="stockReturnCandidatesColBinding('productName')"
            >
              <template #header>
                <span class="ulc-th-text">商品名称</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ row.productName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="specModel"
              v-if="isStockReturnCandidatesColVisible('specModel')"
              label="规格型号"
              v-bind="stockReturnCandidatesColBinding('specModel')"
            >
              <template #header>
                <span class="ulc-th-text">规格型号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.specModel || '—' }}</span>
              </template>
            </el-table-column>
            <!-- 【批号 / 库存码 合列】后端三种库存类型回传的口径不同：
                 batch  → code = system_batch_no（与 batchNo 相同）
                 trace  → code = unique_code（唯一码）
                 package→ code = label_no（定数包码），batchNo 为来源批号拼接
                 因此合并成一列并分行展示，避免出现两个含义重叠的列。 -->
            <el-table-column
              column-key="batchStock"
              v-if="isStockReturnCandidatesColVisible('batchStock')"
              label="批号 / 库存码"
              v-bind="stockReturnCandidatesColBinding('batchStock')"
            >
              <template #header>
                <span class="ulc-th-text">批号 / 库存码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">
                  {{ row.batchNo || '—' }}
                  <span v-if="row.code && row.code !== row.batchNo" class="return-cell-sub">{{ row.code }}</span>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="availableQty"
              v-if="isStockReturnCandidatesColVisible('availableQty')"
              label="可退数量"
              v-bind="stockReturnCandidatesColBinding('availableQty')"
            >
              <template #header>
                <span class="ulc-th-text">可退数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-joined">
                  <span class="ulc-joined-part ulc-number">{{ row.availableQuantity }}</span>
                  <span class="ulc-joined-part" v-if="row.packageQuantity">包（每包 {{ row.packageQuantity }}）</span>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="unit"
              v-if="isStockReturnCandidatesColVisible('unit')"
              label="单位"
              v-bind="stockReturnCandidatesColBinding('unit')"
            >
              <template #header>
                <span class="ulc-th-text">单位</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.unit || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="unitPrice"
              v-if="isStockReturnCandidatesColVisible('unitPrice')"
              label="单价"
              v-bind="stockReturnCandidatesColBinding('unitPrice')"
            >
              <template #header>
                <span class="ulc-th-text">单价</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.unitPrice == null ? '—' : money.format(Number(row.unitPrice)) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="sourceWarehouse"
              v-if="isStockReturnCandidatesColVisible('sourceWarehouse')"
              label="来源库房"
              v-bind="stockReturnCandidatesColBinding('sourceWarehouse')"
            >
              <template #header>
                <span class="ulc-th-text">来源库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.sourceWarehouse || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="destinationWarehouse"
              v-if="isStockReturnCandidatesColVisible('destinationWarehouse')"
              label="接收中心库"
              v-bind="stockReturnCandidatesColBinding('destinationWarehouse')"
            >
              <template #header>
                <span class="ulc-th-text">接收中心库</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.destinationWarehouse || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="selectionType"
              v-if="isStockReturnCandidatesColVisible('selectionType')"
              label="库存类型"
              v-bind="stockReturnCandidatesColBinding('selectionType')"
            >
              <template #header>
                <span class="ulc-th-text">库存类型</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ candidateTypeText(row.selectionType) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="supplierName"
              v-if="isStockReturnCandidatesColVisible('supplierName')"
              label="退货供应商"
              v-bind="stockReturnCandidatesColBinding('supplierName')"
            >
              <template #header>
                <span class="ulc-th-text">退货供应商</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.supplierName || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="returnQty"
              v-if="isStockReturnCandidatesColVisible('returnQty')"
              label="本次退货"
              v-bind="stockReturnCandidatesColBinding('returnQty')"
            >
              <template #header>
                <span class="ulc-th-text">本次退货</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text"><input v-if="selectionType === 'batch' && row.id in selected" v-model.number="selected[row.id]"
                class="md-input return-quantity" type="number" min="1" :max="row.availableQuantity" :disabled="submitting" :aria-label="`${row.code} 退货数量`" />
                <span v-else>{{ selected[row.id] ?? '—' }}</span></span>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无可退库存" hint="调整筛选条件后重新查询" />
            </template>
          </el-table>
        </div>
        <!-- 【T3】每个列表都要有自己的分页器（标准页要求） -->
        <template #pagination>
          <MdPagination
            :page="candidatePage"
            :total-pages="candidateTotalPages"
            :total="candidateTotal"
            :size="candidateSize"
            :loading="searching"
            @update:page="changeCandidatePage"
            @update:size="changeCandidateSize"
          />
        </template>
      </MdDataTableCard>
      <!-- 【底部动作条已删除】
           此前「提交退库预占 / 确认供应商退货」按钮与行内提示都放在页面**最底部**，
           用户必须滚到底才看得到按钮，也看不到「下一步该做什么」的提示。
           现在整组动作上移到**筛选栏正下方的独立操作区**
           （见上方 .return-register-actions），紧贴筛选栏与列表。 -->
    </section>
    <section
      v-else
      id="return-panel-records"
      class="return-panel"
      role="tabpanel"
      aria-labelledby="return-tab-records"
    >
      <!-- 【退货记录筛选栏】位置在**表格正上方**（不在页面最底），
           字段与下方退货记录表的列**一一对应**：
             退货单号   → 列「退货单号」   returnNo
             类型       → 列「类型」       kind（科室退库 / 供应商退货）
             来源库房   → 列「来源库房」   sourceWarehouse
             接收方     → 列「接收方」     destinationWarehouse || supplierName
             基本数量   → 列「基本数量」   quantity
             状态       → 列「状态」       status
             登记时间   → 列「登记时间」   createTime
           后端 /stock-returns 是无参数的只读接口，因此这些条件在前端本地过滤。
           表格里唯一没有筛选条件的列是「操作」——纯操作列（取消退货按钮），无筛选语义。 -->
      <SpdFilterBar class="return-filter-bar" aria-label="退货记录查询" @submit="searchRecords" @reset="resetRecordFilters">
        <label>
          <span>退货单号</span>
          <el-input v-model.trim="recordFilters.returnNo" placeholder="输入退货单号" :disabled="loading" aria-label="退货单号" />
        </label>
        <label>
          <span>类型</span>
          <el-select v-model="recordFilters.kind" class="return-select" popper-class="spd-select-popper" clearable placeholder="全部类型" :disabled="loading" aria-label="类型">
            <el-option label="科室退库" value="department" />
            <el-option label="供应商退货" value="supplier" />
          </el-select>
        </label>
        <label>
          <span>来源库房</span>
          <el-input v-model.trim="recordFilters.sourceWarehouse" placeholder="输入来源库房名称" :disabled="loading" aria-label="来源库房" />
        </label>
        <label>
          <span>接收方</span>
          <el-input v-model.trim="recordFilters.receiver" placeholder="中心库或供应商名称" :disabled="loading" aria-label="接收方" />
        </label>
        <!-- 「基本数量」：后端 /stock-returns 无查询参数，这里做前端本地过滤，
             对应表头列「基本数量」。 -->
        <label>
          <span>基本数量</span>
          <el-input v-model.number="recordFilters.minQuantity" type="number" min="0" step="1" placeholder="不少于" :disabled="loading" aria-label="基本数量下限" />
        </label>
        <!-- 「退货原因」：对应表头列「退货原因」（后端已返回 reason，这里本地过滤）。 -->
        <label>
          <span>退货原因</span>
          <el-input v-model.trim="recordFilters.reason" placeholder="输入退货原因关键词" :disabled="loading" aria-label="退货原因" />
        </label>
        <label>
          <span>状态</span>
          <el-select v-model="recordFilters.status" class="return-select" popper-class="spd-select-popper" clearable placeholder="全部状态" :disabled="loading" aria-label="状态">
            <el-option label="待拣配配送确认" value="pending_confirm" />
            <el-option label="已完成" value="confirmed" />
            <el-option label="已取消" value="cancelled" />
          </el-select>
        </label>
        <label>
          <span>登记时间</span>
          <el-date-picker
            v-model="recordFilters.dateRange"
            type="daterange"
            value-format="YYYY-MM-DD"
            format="YYYY-MM-DD"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            :disabled="loading"
            unlink-panels
            popper-class="spd-select-popper"
            class="return-date-range"
            aria-label="登记时间范围"
          />
        </label>
      </SpdFilterBar>
      <MdDataTableCard>
        <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="warning" variant="ghost" ref="stockReturnListColSettingsAnchorRef"
              @click="stockReturnListCols.settingsOpen.value = !stockReturnListCols.settingsOpen.value">
              <template #icon><Columns3 :size="16" /></template>
            </SpdButton>
            <SpdColumnSettings
              v-if="stockReturnListCols.settingsOpen.value"
              ref="stockReturnListColSettingsPopRef"
              :class="{ 'is-align-right': stockReturnListColSettingsPop.align.value === 'right', 'is-align-up': stockReturnListColSettingsPop.vertical.value === 'up' }"
              :style="stockReturnListColSettingsPop.popStyle.value"
              :columns="stockReturnListCols.columns.value"
              :visible-column-count="stockReturnListCols.visibleColumnCount.value"
              @toggle="stockReturnListCols.setColumnVisible"
              @move="stockReturnListCols.moveColumn"
              @reset="stockReturnListCols.resetColumns()"
              @confirm="stockReturnListCols.settingsOpen.value = false"
            />
          </div>
        </template>
        <template #meta-extra>
          <span class="md-chip primary">共 {{ recordTotal.toLocaleString('zh-CN') }} 条</span>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="stockReturnListTableRef"
            :data="pagedRecords"
            row-key="returnNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightStockReturnList.maxHeight"
            style="width: 100%"
            @header-dragend="(width: number, oldWidth: number, column: any) => stockReturnListCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="returnNo"
              v-if="isStockReturnListColVisible('returnNo')"
              label="退货单号"
              v-bind="stockReturnListColBinding('returnNo')"
            >
              <template #header>
                <span class="ulc-th-text">退货单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.returnNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="type"
              v-if="isStockReturnListColVisible('type')"
              label="类型"
              v-bind="stockReturnListColBinding('type')"
            >
              <template #header>
                <span class="ulc-th-text">类型</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ returnKindText(row.kind) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="sourceWarehouse"
              v-if="isStockReturnListColVisible('sourceWarehouse')"
              label="来源库房"
              v-bind="stockReturnListColBinding('sourceWarehouse')"
            >
              <template #header>
                <span class="ulc-th-text">来源库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.sourceWarehouse }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="receiver"
              v-if="isStockReturnListColVisible('receiver')"
              label="接收方"
              v-bind="stockReturnListColBinding('receiver')"
            >
              <template #header>
                <span class="ulc-th-text">接收方</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.destinationWarehouse || row.supplierName || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="baseQty"
              v-if="isStockReturnListColVisible('baseQty')"
              label="基本数量"
              v-bind="stockReturnListColBinding('baseQty')"
            >
              <template #header>
                <span class="ulc-th-text">基本数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.quantity }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="reason"
              v-if="isStockReturnListColVisible('reason')"
              label="退货原因"
              v-bind="stockReturnListColBinding('reason')"
            >
              <template #header>
                <span class="ulc-th-text">退货原因</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.reason || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isStockReturnListColVisible('status')"
              label="状态"
              v-bind="stockReturnListColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="returnStatusTone(row.status)" :label="returnStatusText(row.status)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="recordTime"
              v-if="isStockReturnListColVisible('recordTime')"
              label="登记时间"
              v-bind="stockReturnListColBinding('recordTime')"
            >
              <template #header>
                <span class="ulc-th-text">登记时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-time">{{ row.createTime }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isStockReturnListColVisible('actions')"
              label="操作"
              v-bind="stockReturnListColBinding('actions')"
              :fixed="stockReturnListActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-actions">
                  <!-- 操作列配色：取消退货 = 危险语义（红）。
                       行内按钮统一走 .ulc-action + 语义变体，
                       不再叠加 .md-btn（那会把按钮拉回普通按钮外观）。 -->
                  <button v-if="canWrite && row.status === 'pending_confirm'"
                    :disabled="submitting" @click="askCancel(row)" class="ulc-action is-danger" type="button">取消退货</button>
                  <span v-else class="ulc-sub">—</span>
                </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无退货单" hint="调整筛选条件后重新查询" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <!-- 【T3】每个列表都要有自己的分页器（标准页要求） -->
          <MdPagination
            :page="recordPage"
            :total-pages="recordTotalPages"
            :total="recordTotal"
            :size="recordSize"
            :loading="loading"
            @update:page="changeRecordPage"
            @update:size="changeRecordSize"
          />
        </template>
      </MdDataTableCard>
    </section>

    <!-- 【确认退货弹窗】标准对话框：居中、无框中框 / 双边框；
         内部明细表直接用表格，不套 MdDataTableCard（避免嵌套卡片边框）。 -->
    <BaseModal
      :open="confirmationOpen"
      title="确认退货"
      subtitle="库存退货"
      size="lg"
      body-max-height="72vh"
      cancel-text="取消"
      confirm-text="确认提交"
      @close="confirmationOpen = false"
      @confirm="submit(true)"
    >
      <template #body>
      <p class="return-confirm-note">提交后将预占二级库库存，待拣配配送确认后转入中心库。</p>
      <div class="ulc-table-wrap return-confirm-table-wrap">
        <el-table
          ref="stockReturnItemsTableRef"
          :data="confirmationRows"
          border
          stripe
          class="ulc-table is-sticky"
          :max-height="fillHeightStockReturnItems.maxHeight"
          style="width: 100%"
          @header-dragend="(width: number, oldWidth: number, column: any) => stockReturnItemsCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
          <el-table-column
            column-key="product"
            v-if="isStockReturnItemsColVisible('product')"
            label="商品信息"
            v-bind="stockReturnItemsColBinding('product')"
          >
            <template #header>
              <span class="ulc-th-text">商品信息</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.productName }}<span class="return-confirm-detail">{{ row.productCode }}<template v-if="row.specModel"> · {{ row.specModel }}</template></span></span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="batchStock"
            v-if="isStockReturnItemsColVisible('batchStock')"
            label="批号 / 库存码"
            v-bind="stockReturnItemsColBinding('batchStock')"
          >
            <template #header>
              <span class="ulc-th-text">批号 / 库存码</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.batchNo || '—' }}<span v-if="row.code !== row.batchNo" class="return-confirm-detail">{{ row.code }}</span></span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="registrationNo"
            v-if="isStockReturnItemsColVisible('registrationNo')"
            label="注册证"
            v-bind="stockReturnItemsColBinding('registrationNo')"
          >
            <template #header>
              <span class="ulc-th-text">注册证</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.registrationNo || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="manufacturer"
            v-if="isStockReturnItemsColVisible('manufacturer')"
            label="厂家"
            v-bind="stockReturnItemsColBinding('manufacturer')"
          >
            <template #header>
              <span class="ulc-th-text">厂家</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.manufacturerName || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="returnQty"
            v-if="isStockReturnItemsColVisible('returnQty')"
            label="退货数量"
            v-bind="stockReturnItemsColBinding('returnQty')"
          >
            <template #header>
              <span class="ulc-th-text">退货数量</span>
            </template>
            <template #default="{ row }">
              <!-- 【列表精简到 6 列】单位并入退货数量格（上下两行） -->
              <span class="ulc-wrap-text cell-stack">
                <span class="cell-stack__main">{{ row.baseQuantity }}</span>
                <span class="cell-stack__sub">
                  {{ row.unit || '—' }}<template v-if="row.packageQuantity"> · {{ row.quantity }} 包</template>
                </span>
              </span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="amount"
            v-if="isStockReturnItemsColVisible('amount')"
            label="金额"
            v-bind="stockReturnItemsColBinding('amount')"
          >
            <template #header>
              <span class="ulc-th-text">金额</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text ulc-number">{{ row.amount == null ? '待核实' : money.format(row.amount / 100) }}</span>
            </template>
          </el-table-column>
          <template #empty>
            <MdEmptyState text="暂无退货明细" />
          </template>
        </el-table>
      </div>
      <dl class="return-confirm-totals">
        <div><dt>数量汇总</dt><dd>{{ quantitySummary }}</dd></div>
        <div><dt>金额汇总</dt><dd>{{ amountSummary }}</dd></div>
      </dl>
      <!-- 【退货原因】放在提交确认弹窗里。
           它是退货单的必填字段（后端 submit() 会校验，空白直接拒绝），
           页面上不再单列一行只有标签、没有表头的孤立输入框；
           在弹窗里与「明细 → 原因 → 确认提交」构成一次完整的提交动作。 -->
      <label class="return-reason-field">
        <span>退货原因 <b class="required-mark" aria-hidden="true">*</b></span>
        <el-input
          v-model.trim="reason"
          type="textarea"
          :rows="2"
          maxlength="500"
          show-word-limit
          :disabled="submitting"
          placeholder="请输入退货原因，例如：近效期、包装破损、科室退回"
          aria-label="退货原因"
        />
      </label>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="confirmationOpen = false"></SpdButton>
        <SpdButton label="确认提交" tone="primary" :disabled="submitting || !confirmationRows.length || !reason.trim()" @click="submit(true)"></SpdButton>
      </template>
    </BaseModal>

    <!-- 【取消退货确认弹窗】全站通用确认弹窗：居中、无双边框 -->
    <SpdConfirmDialog
      :open="cancelOpen"
      title="取消退货"
      :description="`确认取消退货单 ${cancelTarget?.returnNo ?? ''} 并释放预占库存？`"
      confirm-text="确认取消"
      cancel-text="取消"
      tone="danger"
      :loading="submitting"
      @confirm="confirmCancel"
      @cancel="cancelOpen = false"
    />

    <!-- 【供应商退货二次确认弹窗】全站标准 BaseConfirmModal（复用 BaseModal 绝对居中外壳）。
         原先走 Element Plus ElMessageBox.confirm，弹窗定位失效（挤在视口左上角）。
         「退货原因」通过 BaseConfirmModal 新增的 #body 扩展插槽填入。 -->
    <BaseConfirmModal
      :open="supplierConfirmOpen"
      title="确认供应商退货"
      subtitle="库存退货"
      :description="`确认后将扣减选中库存并生成供应商退货记录。${supplierConfirmRows.length ? `\n共 ${supplierConfirmRows.length} 项明细。` : ''}`"
      tone="danger"
      confirm-text="确认提交"
      cancel-text="取消"
      :loading="submitting"
      @update:open="(value) => { if (!value) supplierConfirmOpen = false }"
      @cancel="supplierConfirmOpen = false"
      @confirm="confirmSupplierReturn"
    >
      <template #body>
        <label class="return-reason-field">
          <span>退货原因 <b class="required-mark" aria-hidden="true">*</b></span>
          <el-input
            v-model.trim="reason"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            :disabled="submitting"
            placeholder="请输入退货原因，例如：近效期、包装破损、供应商要求退回"
            aria-label="退货原因"
          />
        </label>
      </template>
    </BaseConfirmModal>
  </section>
</template>

<style scoped>
/* ============================================================
 * 【退货管理】页面壳 · 标准页结构
 * ------------------------------------------------------------
 * 与「待审批目录」「医院目录」「证照管理」保持同构：
 *   .spd-unified-list 页面壳
 *     └─ 页签条
 *         └─ 面板（筛选栏在顶部 → 列表卡片 → 底部动作条）
 * ============================================================ */
.return-page { display: grid; gap: 16px; padding: 16px; }
/* 面板容器：只承载当前页签的一张列表（不再有「上面登记 + 下面记录」两块） */
.return-panel { display: flex; flex-direction: column; gap: 12px; min-width: 0; min-height: 0; }
/* 可退库存 / 退货记录两个页签的筛选栏都迁移到 SpdFilterBar：
   字段栅格 / 换行规则 / 控件高度 / 标签排版 / 操作区位置
   全部由 styles/components/spd-filter-bar.css 的「标准规则」统一控制，
   本页不再自绘栅格与按钮。这里只保留一个类名钩子（用于间距微调）。
   ⚠️ 筛选栏必须紧贴它所过滤的表格（位于面板顶部），
      不允许再放到页面最底部。 */
.return-filter-bar {
  margin-bottom: 0;
  /* 筛选区背景必须是纯白（去掉外层冗余边框卡片） */
  background: var(--spd-p-bg);
  /* 【根因】筛选栏自身带 1px 边框（spd-filter-bar.css 第 1 节），
     而页面过去又把它放在一个带边框的卡片里，形成「框套框」。
     这里保留 SpdFilterBar 自身的单层描边（它是全站标准），
     但去掉外层任何额外描边，保证只有一层边框。 */
  border-color: var(--spd-p-border);
}
/* 【标准页签条】与筛选栏 / 表格卡片同级，靠上排列 */
.return-tabs {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  justify-content: flex-start;
  /* 页签条靠页面左上角，不留 master-data 主题里的 24px 左右外边距 */
  padding: 4px;
}
/* el-select 标准单边框：根节点不加边框，只由 .el-select__wrapper 承担描边 */
.return-select {
  width: 100%;
}
/* 日期区间选择器（退货记录「登记时间」）：撑满筛选字段宽度，
   单边框规格由 styles/supply-chain/supply-chain.standard.css 第 1 节统一提供。 */
.return-date-range {
  display: block;
  width: 100%;
  min-width: 0;
}

/* ===== 退货登记操作区（筛选栏正下方） =====
   「提交退库预占 / 确认供应商退货」+ 行内提示 + 业务说明，
   作为**独立区块**放在筛选栏下方、列表卡片上方。

   【为什么不塞进列表卡片工具条】
     工具条是「列设置」这类**表格辅助操作**的位置；
     而「提交退库预占」是**登记退货**的主动作，作用的是上方筛选条件选出来的库存，
     必须紧贴筛选栏、位于表格之前，用户才能建立
     「填条件 → 看明细 → 勾选 → 提交」的连续动线。
     放在页面最底部则完全断开（用户滚到底也找不到按钮在哪）。

   规格：
     · 外层：白底 + 单层描边 + 圆角，与筛选栏 / 列表卡片同一套卡片外观；
     · 主行：flex 单行、不换行；
     · 按钮：flex-shrink 0，空间不足时不压扁；
     · 提示文字：flex 1 1 auto 自动吃掉剩余空白，过长省略。 */
.return-register-actions {
  display: flex;
  flex-direction: column;
  gap: var(--spd-space-2);
  padding: 12px 16px;
  border: 1px solid var(--spd-p-border);
  border-radius: 12px;
  background: var(--spd-p-bg);
  min-width: 0;
}
/* 主行：按钮 + 行内提示，强制单行 */
.return-register-actions__main {
  display: flex;
  align-items: center;
  gap: var(--spd-space-2);
  flex-wrap: nowrap;
  min-width: 0;
}
/* 主动作按钮：不参与压缩（空间不足时宁可让提示文字省略） */
.return-register-actions__main .spd-btn {
  flex: 0 0 auto;
  white-space: nowrap;
}
/* 行内提示：紧跟按钮，自动吃掉剩余空白，
   把「按钮为什么是灰的 / 下一步该做什么」讲清楚。 */
.return-register-actions__hint {
  flex: 1 1 auto;
  min-width: 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 业务说明：讲清「提交后会发生什么」，
   避免用户看到「提交退库预占」却不知道这一步到底做了什么。 */
.return-register-actions__note {
  margin: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
}
.return-register-actions__note strong {
  color: var(--spd-p-text-strong);
  font-weight: 600;
}
/* 窄屏（≤760px）：提示文字让位给按钮，避免把按钮挤到看不见。 */
@media (max-width: 760px) {
  .return-register-actions__hint {
    display: none;
  }
}
/* ===== 「退货原因」字段（提交确认弹窗内） =====
   它是提交退货单的**必填业务字段**，不是筛选条件。
   放在确认弹窗里，与「明细 → 原因 → 确认提交」构成一次完整的提交动作；
   页面上不再出现「只有标签、没有表头」的孤立输入行。 */
.return-reason-field {
  display: grid;
  gap: 5px;
  margin-top: var(--spd-space-3);
  min-width: 0;
}
.return-reason-field > span {
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  line-height: var(--spd-lh-base);
}
/* 兼容旧结构（保留兜底，避免别处复用 .return-reason 时丢样式） */
.return-reason {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.return-reason > span {
  flex: 0 0 auto;
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  line-height: var(--spd-lh-base);
}
.return-reason :deep(.el-input) {
  flex: 1 1 auto;
  min-width: 0;
}
.return-quantity { width: 100px; }

/* 单元格内第二行副信息（批号 / 库存码分行展示时用） */
.return-cell-sub {
  display: block;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

/* ---------- 数字列：居中 + 等宽数字 ----------
   与统一列表标准一致：金额 / 数量类单元格与普通列一样**居中**，
   数字使用等宽字体便于纵向比对。
   具体样式统一由 styles/list/unified-list.css 的 .ulc-number 提供，
   这里不再重复定义，避免各页面出现不同的对齐口径。 */
:global(.stock-return-confirm-overlay .el-overlay-dialog) {
  display: grid;
  place-items: center;
  padding: 16px;
}
:global(.el-dialog.stock-return-confirm-dialog) {
  max-width: calc(100vw - 32px) !important;
  max-height: calc(100dvh - 32px) !important;
  margin: 0 auto !important;
}
/* 弹窗内明细表：高度自适应，但不超过视口，保证明细完整可见 */
.return-confirm-table-wrap {
  max-height: min(52vh, 460px);
  overflow: hidden;
}
.return-confirm-note { margin: 0 0 12px; color: var(--spd-p-text-secondary); }
.return-confirm-detail { display: block; color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); }
.return-confirm-number { text-align: right; font-variant-numeric: tabular-nums; }
.return-confirm-totals { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px 24px; margin: 12px 0 0; }
.return-confirm-totals > div { display: flex; align-items: baseline; gap: 8px; }
.return-confirm-totals dd { margin: 0; font-weight: 600; font-variant-numeric: tabular-nums; }

/* ===== 空态居中 =====
   el-table 的空态块默认左对齐显示，这里强制水平 + 垂直居中，
   并且不保留灰底虚线框（灰色块会与表格斑马纹撞色）。
   【根因】空态块 .el-table__empty-block 的默认 min-height 只有 60px，
   且 .el-table__empty-text 是 inline-block，
   于是「暂无可退库存」被挤在左上角、看起来是块错位的灰底。
   这里把空态块拉成 flex 居中 + 撑满表格可视区高度，
   空态文字块（.el-table__empty-text）也撑满宽度并居中。 */
:global(.spd-unified-list .ulc-table .el-table__empty-block) {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  min-height: 220px;
  background: var(--spd-p-bg);
}
:global(.spd-unified-list .ulc-table .el-table__empty-text) {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}
:global(.spd-unified-list .ulc-table .el-table__empty-text .md-empty) {
  width: 100%;
  max-width: 100%;
  padding: 32px 16px;
  background: transparent;
  border: 0;
}

/* ===== 表格密度 / 斑马纹 =====
   【实测】本页的表格密度已经与标准页（待审批目录 / 医院目录）完全一致：
     单元格内边距 12px 0（= --spd-table-cell-padding-y，随字号档位缩放）
     表头底色    rgb(31, 111, 109)（主色实底 + 白字）
     斑马纹      rgb(245, 248, 249)
   这些值来自全局统一规则（styles/spd-override.css 的 .el-table td.el-table__cell
   带 !important，以及 styles/list/unified-list.css 的斑马纹规则），
   本页不再重复声明 —— 重复声明只会让后续调令牌时出现两处口径。 */
</style>
