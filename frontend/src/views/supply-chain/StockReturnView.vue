<script setup lang="ts">
import { getData, putData } from '../../api/http'
import PeerStockDialog from '../../components/master-data/PeerStockDialog.vue'
import { ElMessageBox } from 'element-plus'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import EmptyState from '../../components/common/EmptyState.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import { fetchReturnHandoff, submitReturnHandoff, type ReturnHandoffLine } from '../../api/stockReturns'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import { useSpdConfirm } from '../../composables/useSpdConfirm'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'

import {
  Ban,
  Columns3,
  Package,
  Undo2 as StockReturnIcon,
  RefreshCw,
  Search,
  Undo2
} from '@lucide/vue'
import { useFillHeightTable } from '../../composables/useFillHeightTable'
import {
  approveReturnCredit, setFinancePeriod, cancelWarehouseReturn, fetchStockReturnCandidates, fetchStockReturnOptions, fetchStockReturns, submitStockReturn,
  type ReturnCandidate, type ReturnRecord, type ReturnSelection
} from '../../api/stockReturns'

const auth = useAuthStore()
const notify = useNotify()
const { ask, ConfirmHost: SpdConfirmHost } = useSpdConfirm()
const kind = ref<'department' | 'supplier'>('department')
const returnTab = ref<'register' | 'records'>(auth.canWrite('stock-return') ? 'register' : 'records')
const selectionType = ref<ReturnSelection>('batch')
const sourceId = ref<number | ''>('')
const centerId = ref<number | ''>('')
const supplierId = ref<number | ''>('')
const batchNo = ref('')
const keyword = ref('')
const reason = ref('')
const nearExpiry = ref(false)
const options = ref<Awaited<ReturnType<typeof fetchStockReturnOptions>>>({ warehouses: [], centers: [], suppliers: [] })
const candidates = ref<ReturnCandidate[]>([])
const records = ref<ReturnRecord[]>([])
const selected = ref<Record<number, number>>({})
const loading = ref(false)
const searching = ref(false)
const queried = ref(false)
const submitting = ref(false)
const confirmationOpen = ref(false)
const recordError = ref('')
const searchError = ref('')
const reasonInput = ref<HTMLInputElement>()
const reasonInvalid = ref(false)
let searchVersion = 0
let retryRequest: { fingerprint: string; key: string } | undefined

const warehouses = computed(() => options.value.warehouses.filter(item => {
  const type = item.type || ''
  return kind.value === 'department' ? type.includes('二级') : /一级|中心|二级/.test(type)
}))
const centers = computed(() => {
  const campus = warehouses.value.find(item => item.id === sourceId.value)?.campus
  return options.value.centers.filter(item => campus && campus === item.campus)
})
const choiceReady = computed(() => Boolean(sourceId.value && (kind.value === 'supplier' ? supplierId.value : centerId.value)))
const selectedItems = computed(() => candidates.value.filter(row => row.id in selected.value))
const canWrite = computed(() => auth.canWrite('stock-return'))
interface Collaboration {
  status: string
  stage: string
  rejectionReason?: string
  shortageReason?: string
  carrier?: string
  trackingNo?: string
  handoffProof?: string
  items: { sourceLineId: string; quantity: number; signedQuantity: number }[]
}
const stageNames: Record<string, string> = {
  pending_approval: '待院方审批', pending_decision: '待供应商决定', accepted: '已同意，待扫码交接',
  rejected: '供应商已驳回', confirmed: '待登记交运', shipped: '待供应商签收',
  partially_signed: '部分签收', signed: '已签收', cancelled: '已取消',
}
function stageLabel(row: Pick<Collaboration, 'status' | 'stage'>) {
  if (row.status === 'pending_finance' && row.stage === 'accepted') return '已同意，待财务审核红冲'
  return stageNames[row.stage] || '待核对'
}

function canReviewCredit(row: ReturnRecord) {
  return row.status === 'pending_finance' && (!row.stage || row.stage === 'accepted')
    && auth.canWrite('settlement-reconciliation')
}

const collaboration = ref<Collaboration>()
const collaborationNo = ref('')
const shipment = ref({ carrier: '', trackingNo: '', handoffProof: '' })
async function showCollaboration(no: string) {
  if (submitting.value) return
  submitting.value = true
  try {
    collaboration.value = await getData<Collaboration>('/stock-returns/' + encodeURIComponent(no) + '/collaboration')
    if (collaborationNo.value !== no) shipment.value = { carrier: '', trackingNo: '', handoffProof: '' }
    collaborationNo.value = no
  } catch {
    notify.error('无法读取退货进度，请核对权限后重试')
  } finally {
    submitting.value = false
  }
}
async function updateCollaboration(approval: boolean) {
  if (submitting.value || !canWrite.value) return
  const no = collaborationNo.value
  const { carrier, trackingNo, handoffProof } = shipment.value
  if (!approval && !handoffProof.trim() && !(carrier.trim() && trackingNo.trim())) {
    notify.error('请填写承运商和运单号，或提供实际线下交接凭证')
    return
  }
  submitting.value = true
  try {
    await putData('/stock-returns/' + encodeURIComponent(no) + (approval ? '/mcp-approve' : '/shipment'),
      approval ? undefined : shipment.value, { freeTextFields: ['carrier', 'handoffProof'] })
    notify.success(approval ? '审批已通过，请等待供应商回复' : '交运已登记，请等待供应商签收')
    collaborationNo.value = ''
    await refresh()
  } catch {
    notify.error('操作未完成，请核对当前审批人、退货状态及凭证后重试')
  } finally {
    submitting.value = false
  }
}
const handoffEnabled = computed(() => auth.supports('supplier-return-handoff'))
const handoff = ref({ no: '', lines: [] as ReturnHandoffLine[], scans: [] as {code: string; quantity: number}[], code: '', quantity: 1 })
const batchHandoff = computed(() => handoff.value.lines.some(line => line.type === 'batch'))
const scanKinds = { batch: '系统批号', trace: '院内唯一码', package: '定数包标签号' }
async function openHandoff(no: string) {
  if (!handoffEnabled.value || !canWrite.value || submitting.value) return
  submitting.value = true
  try {
    const { rows } = await fetchReturnHandoff(no)
    if (!rows.length) throw new Error('未找到待交接明细，请刷新退货记录')
    handoff.value = { no, lines: rows, scans: [], code: '', quantity: 1 }
  } catch (e) { notify.error(e instanceof Error ? e.message : '交接明细读取失败') }
  finally { submitting.value = false }
}
function addScan() {
  const { code, quantity, scans } = handoff.value
  if (submitting.value || !code.trim()) return
  if (scans.some(s => s.code === code.trim())) return notify.error('该码已录入，请核对或移除后重扫')
  if (!Number.isSafeInteger(quantity) || quantity < 1) return notify.error('请填写实际交接数量')
  scans.push({ code: code.trim(), quantity: batchHandoff.value ? quantity : 1 })
  handoff.value.code = ''
  handoff.value.quantity = 1
}
async function finishHandoff() {
  const { no, scans, code } = handoff.value
  if (!canWrite.value || !handoffEnabled.value || !no || !scans.length || submitting.value) return
  if (code.trim()) return notify.error('请先录入当前扫描内容')
  submitting.value = true
  try {
    const linked = records.value.some(row => row.returnNo === no && row.stage === 'accepted')
    const message = linked
      ? '确认扫码数量与本单实物一致？确认后扣减库存，请登记交运信息并等待供应商签收。'
      : '请确认已将整单实物交给供应商。确认后将扣减库存并通知供应商协同平台，无需供应商再次确认。'
    await ElMessageBox.confirm(message, no)
    const result = await submitReturnHandoff(no, scans)
    handoff.value.no = ''
    if (linked) notify.success('已出库，请在退货进度中登记交运信息')
    else notify.success(result.noticeStatus === 'queued' ? '已出库，退货通知待协同平台读取' : '退货交接已完成')
    await refresh()
  } catch (e) { if (e !== 'cancel' && e !== 'close') notify.error(e instanceof Error ? e.message : '交接失败，请核对整单实物') }
  finally { submitting.value = false }
}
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

watch(kind, () => {
  nearExpiry.value = false
  sourceId.value = ''
  supplierId.value = ''
})
watch(centers, values => {
  if (!values.some(item => item.id === centerId.value)) centerId.value = values.length === 1 ? values[0].id : ''
})
watch([kind, sourceId, centerId, supplierId, selectionType, batchNo, keyword], () => {
  searchVersion++
  searching.value = false
  queried.value = false
  searchError.value = ''
  reasonInvalid.value = false
  candidates.value = []
  selected.value = {}
})

async function refresh() {
  loading.value = true
  recordError.value = ''

  try {
    const [filterOptions, rows] = await Promise.all([fetchStockReturnOptions(), fetchStockReturns()])
    options.value = filterOptions
    records.value = rows
  } catch (cause) {
    recordError.value = cause instanceof Error ? cause.message : '退货记录加载失败'
  } finally {
    loading.value = false
  }
}

function resetReturnSearch() {
  searchVersion++
  searching.value = false
  queried.value = false
  searchError.value = ''
  reasonInvalid.value = false
  sourceId.value = centerId.value = supplierId.value = ''
  selectionType.value = 'batch'
  batchNo.value = keyword.value = ''
  candidates.value = []
  selected.value = {}

}

async function search() {
  if (searching.value || submitting.value) return
  if (!sourceId.value) {
    notify.warning('请先选择来源库房')
    return
  }
  if (kind.value === 'department' && !centerId.value) {
    notify.warning(centers.value.length ? '请选择接收中心库' : '该来源库房所属院区暂无接收中心库，请更换来源库房')
    return
  }
  if (kind.value === 'supplier' && !supplierId.value) {
    notify.warning('请选择退货供应商')
    return
  }
  if (!choiceReady.value) return
  queried.value = false
  searchError.value = ''
  reasonInvalid.value = false
  const version = ++searchVersion
  searching.value = true
  candidates.value = []
  selected.value = {}

  try {
    const result = await fetchStockReturnCandidates({
      warehouseId: sourceId.value, type: selectionType.value, batchNo: batchNo.value,
      keyword: keyword.value, supplierId: kind.value === 'supplier' ? supplierId.value || undefined : undefined
    })
    if (version === searchVersion) {
      candidates.value = result
      queried.value = true
    }
  } catch (cause) {
    if (version === searchVersion) searchError.value = cause instanceof Error ? cause.message : '可退库存查询失败'
  } finally {
    if (version === searchVersion) searching.value = false
  }
}

function toggle(row: ReturnCandidate, checked: boolean) {
  if (checked) selected.value[row.id] = 1
  else delete selected.value[row.id]
}

function selectAll() {
  selected.value = Object.fromEntries(candidates.value.map(row => [
    row.id, selectionType.value === 'batch' ? Number(row.availableQuantity) : 1
  ]))
}

/**
 * 「提交退库预占 / 确认供应商退货」单按钮入口：
 * 退货原因不再常驻页面底部，统一在确认弹窗内填写并随提交一起校验。
 */
async function openSubmit() {
  if (!sourceId.value || !choiceReady.value || !canWrite.value || submitting.value || !selectedItems.value.length) return
  const items = selectedItems.value.map(row => ({ id: row.id, quantity: Number(selected.value[row.id]) }))
  if (items.some(item => !Number.isInteger(item.quantity) || item.quantity < 1
    || item.quantity > Number(candidates.value.find(row => row.id === item.id)?.availableQuantity ?? 0))) {
    notify.warning('退货数量须为正整数且不超过可退数量')
    return
  }
  reasonInvalid.value = false
  confirmationOpen.value = true
  await nextTick()
  reasonInput.value?.focus()
}

async function submit() {
  if (!sourceId.value || !choiceReady.value || !canWrite.value || submitting.value || !selectedItems.value.length) return
  const items = selectedItems.value.map(row => ({ id: row.id, quantity: Number(selected.value[row.id]) }))
  if (!reason.value.trim()) {
    reasonInvalid.value = true
    reasonInput.value?.focus()
    return
  }
  if (items.some(item => !Number.isInteger(item.quantity) || item.quantity < 1
    || item.quantity > Number(candidates.value.find(row => row.id === item.id)?.availableQuantity ?? 0))) {
    notify.warning('退货数量须为正整数且不超过可退数量')
    return
  }
  const department = kind.value === 'department'
  submitting.value = true
  confirmationOpen.value = false
  try {
    const request = {
      kind: kind.value, sourceWarehouseId: sourceId.value, destinationWarehouseId: centerId.value || undefined,
      supplierId: supplierId.value || undefined, selectionType: selectionType.value, reason: reason.value.trim(), items,
      nearExpiry: department ? undefined : nearExpiry.value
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
    nearExpiry.value = false
    await refresh()
    returnTab.value = 'records'
    notify.success(result.status === 'pending_handoff' ? '库存已预占，请在退货记录查看办理进度 ' + result.returnNo :
      result.status === 'pending_finance' ? '库存已预占，涉及财务红冲，请在退货记录查看办理进度 ' + result.returnNo : department ? `已预占库存，退库单 ${result.returnNo} 待确认` : `供应商退货已出库：${result.returnNo}`)
  } catch (cause) {
    notify.error(cause instanceof Error ? cause.message : '退货操作失败')
  } finally {
    submitting.value = false
  }
}

const financePeriod = ref('')
async function financeAction(open: boolean, no?: string) {
  if (submitting.value || !financePeriod.value) return
  submitting.value = true
  const period = financePeriod.value
  try {
    if (no) {
      const record = records.value.find(row => row.returnNo === no)
      if (!record || !canReviewCredit(record)) return notify.warning('请刷新退货记录，核对供应商决定和财务权限')
      const { value } = await ElMessageBox.prompt((handoffEnabled.value ? '审核后仍需扫码交接。审核期间 ' : '确认退货出库并冲减 ') + period + '，请录入财务回执号', no,
        { inputPattern: /\S/, inputErrorMessage: '请填写回执号' })
      const result = await approveReturnCredit(no, period, value.trim())
      const bill = result.settlementNo ? '已生成红冲单 ' + result.settlementNo : '审核通过'
      notify.success(result.status === 'pending_handoff' ? bill + '，待医院扫码交接' : bill)
      await refresh()
    } else {
      await ElMessageBox.confirm('确认' + (open ? '开放' : '关闭') + period + ' 退货红冲？', '财务期间')
      await setFinancePeriod(period, open)
      notify.success(period + (open ? ' 已开放' : ' 已关闭'))
    }
  } catch (error) {
    if (error instanceof Error) notify.error(error.message)
  } finally {
    submitting.value = false
  }
}

async function cancel(record: ReturnRecord) {
  if (submitting.value) return
  submitting.value = true
  try {
    const ok = await ask({
      title: '取消退库',
      description: `确认取消退库单 ${record.returnNo} 并释放预占库存？`,
      tone: 'warning',
      confirmText: '确认取消'
    })
    if (!ok) return
    await cancelWarehouseReturn(record.returnNo)
    await refresh()
    notify.success('预占库存已释放')
  } catch (cause) {
    notify.error(cause instanceof Error ? cause.message : '取消退库失败')
  } finally {
    submitting.value = false
  }
}

onMounted(refresh)

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const STOCKRETURNCANDIDATES_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '选择', width: 70, visible: true, weight: 1, minWidth: 56, maxWidth: 90 },
  { key: 'product', label: '商品', width: 220, visible: true, flexible: true, idealWidth: 300, weight: 8, minWidth: 130, maxWidth: 460 },
  { key: 'batchNo', label: '批号', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 230 },
  { key: 'stockCode', label: '库存码', width: 170, visible: true, weight: 5, minWidth: 130, maxWidth: 280 },
  { key: 'returnableQty', label: '可退数量', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 230 },
  { key: 'returnQty', label: '本次退货', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190, fill: true }
]

const stockReturnCandidatesCols = useListColumns({
  storageKey: 'spd-stock-return-candidates-cols-v1',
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

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const STOCKRETURNLIST_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'returnNo', label: '退货单号', width: 180, visible: true, weight: 4, minWidth: 140, maxWidth: 280 },
  { key: 'type', label: '类型', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'sourceWarehouse', label: '来源库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'receiver', label: '接收方', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'baseQty', label: '基本数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'status', label: '状态', width: 110, visible: true, weight: 3, minWidth: 90, maxWidth: 160 },
  { key: 'recordTime', label: '登记时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 170, visible: true, fill: true, minWidth: 140, maxWidth: 300 }
]

const stockReturnListCols = useListColumns({
  storageKey: 'spd-stock-return-list-cols-v1',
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

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const STOCKRETURNITEMS_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'product', label: '商品信息', width: 220, visible: true, flexible: true, idealWidth: 300, weight: 8, minWidth: 140, maxWidth: 460 },
  { key: 'batchStock', label: '批号 / 库存码', width: 170, visible: true, weight: 5, minWidth: 130, maxWidth: 280 },
  { key: 'registrationNo', label: '注册证', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'manufacturer', label: '厂家', width: 160, visible: true, weight: 5, minWidth: 110, maxWidth: 280 },
  { key: 'unit', label: '单位', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'returnQty', label: '退货数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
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

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const stockReturnItemsColSettingsAnchorRef = ref<HTMLElement | null>(null)
const stockReturnItemsColSettingsPopRef = ref<HTMLElement | null>(null)
const stockReturnItemsColSettingsPop = useColSettingsPopover({
  open: stockReturnItemsCols.settingsOpen,
  anchorRef: stockReturnItemsColSettingsAnchorRef,
  popRef: stockReturnItemsColSettingsPopRef
})

</script>

<template><section class="return-page spd-unified-list">
    <MdPageHeader crumb="供应链业务" title="退货管理" :loading="loading" @refresh="refresh" />
    <div class="subnav-tabs return-page-tabs" role="tablist" aria-label="退货管理业务">
      <button v-if="canWrite" type="button" role="tab" :aria-selected="returnTab === 'register'"
        :class="{ active: returnTab === 'register' }" @click="returnTab = 'register'">登记退货</button>
      <button type="button" role="tab" :aria-selected="returnTab === 'records'"
        :class="{ active: returnTab === 'records' }" @click="returnTab = 'records'">退货记录</button>
    </div>
    <section v-if="canWrite && returnTab === 'register'" class="return-workflow-panel return-register-panel" aria-label="登记退货">
<SpdFilterBar class="return-filter-bar" role="search" :loading="searching" @submit="search" @reset="resetReturnSearch">
        <label><span>退货类型</span><el-select v-model="kind" class="md-select" popper-class="md-select-popper" :disabled="submitting">
          <el-option label="科室退库至中心库" value="department" /><el-option label="退货给供应商" value="supplier" />
        </el-select></label>
        <label><span>来源库房</span><el-select v-model="sourceId" class="md-select" popper-class="md-select-popper" placeholder="请选择" :disabled="submitting">
          <el-option v-for="item in warehouses" :key="item.id" :label="item.name" :value="item.id" />
        </el-select></label>
        <label v-if="kind === 'department'"><span>接收中心库</span><el-select v-model="centerId" class="md-select" popper-class="md-select-popper" placeholder="请选择同院区中心库" :disabled="submitting">
          <el-option v-for="item in centers" :key="item.id" :label="item.name" :value="item.id" />
        </el-select></label>
        <label v-else><span>退货供应商</span><el-select v-model="supplierId" class="md-select" popper-class="md-select-popper" placeholder="请选择" :disabled="submitting">
          <el-option v-for="item in options.suppliers" :key="item.id" :label="item.name" :value="item.id" />
        </el-select></label>
        <label><span>库存类型</span><el-select v-model="selectionType" class="md-select" popper-class="md-select-popper" :disabled="submitting">
          <el-option label="散货批次" value="batch" /><el-option label="高值唯一码" value="trace" />
          <el-option label="定数包码" value="package" />
        </el-select></label>
        <label><span>批号</span><input v-model.trim="batchNo" class="md-input" placeholder="系统批号或生产批号" :disabled="submitting" /></label>
        <label><span>关键词</span><input v-model.trim="keyword" class="md-input" placeholder="商品或追溯码" :disabled="submitting" /></label>
        <template #actions>
          <PeerStockDialog v-if="auth.canWrite('stock-return')" exchange />
          <SpdButton label="重置" tone="neutral" :disabled="submitting" @click="resetReturnSearch">
            <template #icon><RefreshCw :size="16" /></template>
          </SpdButton>
          <SpdButton label="查询可退库存" tone="primary" :loading="searching" :disabled="searching || submitting" @click="search">
            <template #icon><Search :size="16" /></template>
          </SpdButton>
        </template>
      </SpdFilterBar>
      <MdDataTableCard>
        <template #toolbar>
        <div class="return-list-toolbar">
          <SpdButton tone="primary" :disabled="submitting || !selectedItems.length" @click="openSubmit">
            <template #icon><StockReturnIcon :size="16" /></template>{{ kind === 'department' ? '登记退货并预占库存' : '登记供应商退货' }}
          </SpdButton>
          <SpdButton label="批量选择查询结果" variant="ghost" tone="neutral" :disabled="!candidates.length || submitting" @click="selectAll"></SpdButton>
        </div>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="stockReturnCandidatesColSettingsAnchorRef"
           
           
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
        <div v-if="searchError" class="return-workflow-empty">
          <StatusMessage :message="searchError" tone="error" role="alert" />
          <SpdButton label="重试查询" tone="neutral" type="button" :disabled="!choiceReady || submitting" @click="search" />
        </div>
        <div v-else-if="!candidates.length" class="return-workflow-empty" role="status">
          <Package :size="34" aria-hidden="true" />
          <strong>{{ searching ? '正在查询可退库存…' : queried ? '暂无符合条件的可退库存' : '查询可退库存' }}</strong>
          <small v-if="!searching">{{ queried ? '可调整批号或关键词后重新查询。' : '选择来源库房、接收方和库存类型，再查询库存。勾选商品后点击提交填写退货原因。' }}</small>
        </div>
        <div v-show="candidates.length" class="ulc-table-wrap">
          <el-table
            ref="stockReturnCandidatesTableRef"
            v-loading="searching"
            :data="candidates"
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
                <span class="ulc-th-text">选择</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text"><input type="checkbox" :aria-label="`选择 ${row.code}`" :checked="row.id in selected"
                :disabled="submitting" @change="toggle(row, ($event.target as HTMLInputElement).checked)" /></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="product"
              v-if="isStockReturnCandidatesColVisible('product')"
              label="商品"
              v-bind="stockReturnCandidatesColBinding('product')"
            >
              <template #header>
                <span class="ulc-th-text">商品</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-joined">
                  <span class="ulc-joined-part">{{ row.productCode }}</span>
                  <span class="ulc-joined-part">{{ row.productName }}</span>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="batchNo"
              v-if="isStockReturnCandidatesColVisible('batchNo')"
              label="批号"
              v-bind="stockReturnCandidatesColBinding('batchNo')"
            >
              <template #header>
                <span class="ulc-th-text">批号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.batchNo }}<span v-if="row.locationCode" class="return-confirm-detail">货位 {{ row.locationCode }}</span></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="stockCode"
              v-if="isStockReturnCandidatesColVisible('stockCode')"
              label="库存码"
              v-bind="stockReturnCandidatesColBinding('stockCode')"
            >
              <template #header>
                <span class="ulc-th-text">库存码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.code }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="returnableQty"
              v-if="isStockReturnCandidatesColVisible('returnableQty')"
              label="可退数量"
              v-bind="stockReturnCandidatesColBinding('returnableQty')"
            >
              <template #header>
                <span class="ulc-th-text">可退数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-joined">
                  <span class="ulc-joined-part ulc-number">{{ row.availableQuantity }}</span>
                  <span class="ulc-joined-part">{{ row.packageQuantity ? `包（每包 ${row.packageQuantity} ${row.unit || ''}）` : row.unit || '基本单位' }}</span>
                </span>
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
                <span v-else>{{ selected[row.id] ?? '—' }}</span>
                <small v-if="row.id in selected"> {{ row.packageQuantity ? '包' : row.unit || '基本单位' }}</small></span>
              </template>
            </el-table-column>
          </el-table>
        </div>
            </MdDataTableCard>
    </section>
    <section v-if="returnTab === 'records'" class="return-workflow-panel return-records-panel" aria-label="退货记录">
      <MdDataTableCard>
        <template #toolbar>
          <div v-if="auth.canWrite('settlement-reconciliation')" class="return-finance">
            <el-date-picker v-model="financePeriod" type="month" value-format="YYYY-MM"
              aria-label="红冲期间" placeholder="红冲期间" :disabled="submitting" popper-class="spd-select-popper" />
            <SpdButton v-for="open in [true, false]" :key="String(open)" :label="open ? '开放期间' : '关闭期间'"
              :tone="open ? 'primary' : 'neutral'" variant="ghost" :disabled="!financePeriod || submitting"
              @click="financeAction(open)" />
          </div>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="stockReturnListColSettingsAnchorRef"
           
           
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
        <div v-if="recordError" class="return-workflow-empty">
          <StatusMessage :message="recordError" tone="error" role="alert" />
          <SpdButton label="重试加载退货记录" tone="neutral" type="button" @click="refresh" />
        </div>
        <div v-else-if="!records.length" class="return-workflow-empty" role="status">
          <Undo2 :size="34" aria-hidden="true" />
          <strong>{{ loading ? '正在加载退货记录…' : '暂无退货记录' }}</strong>
          <small v-if="!loading">提交后生成退货单，可在这里查看类型、来源库房、接收方和状态。</small>
        </div>
        <div v-show="records.length" class="ulc-table-wrap">
          <el-table
            ref="stockReturnListTableRef"
            v-loading="loading"
            :data="records"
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
                <span class="ulc-wrap-text">{{ row.kind === 'department' ? '科室退库' : '供应商退货' }}</span>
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
                <span class="ulc-wrap-text">{{ row.destinationWarehouse || row.supplierName }}</span>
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
              column-key="status"
              v-if="isStockReturnListColVisible('status')"
              label="状态"
              v-bind="stockReturnListColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip v-if="row.stage" dot tone="neutral" :label="stageLabel(row)" />
                <SpdStatusChip v-else-if="row.status === 'pending_handoff'" dot tone="warning" label="待扫码交接" />
                <SpdStatusChip v-else dot :tone="row.status === 'pending_finance' ? 'warning' : row.status === 'pending_confirm' ? 'warning' : row.status === 'confirmed' ? 'success' : 'neutral'" :label="row.status === 'pending_finance' ? '待财务审核' : row.status === 'pending_confirm' ? '待拣配配送确认' : row.status === 'confirmed' ? '已完成' : '已取消'" />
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
                <SpdButton v-if="row.stage" label="退货进度" tone="neutral" :disabled="submitting" @click="showCollaboration(row.returnNo)" />
                <SpdButton v-if="handoffEnabled && canWrite && (!row.stage || row.stage === 'accepted') && row.status === 'pending_handoff'" label="扫码交接" tone="primary" :disabled="submitting" @click="openHandoff(row.returnNo)" />
                <SpdButton v-if="canWrite && (['pending_finance', 'pending_confirm'].includes(row.status) || (row.status === 'pending_handoff' && !row.credited))"
                  tone="danger" label="取消退库" :disabled="submitting" @click="cancel(row)" />
                <SpdButton v-if="canReviewCredit(row)"
                  tone="primary" label="审核红冲" :disabled="submitting || !financePeriod" @click="financeAction(true, row.returnNo)" />
              </div>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </MdDataTableCard>
    </section>
    <BaseModal :open="!!collaborationNo" title="供应商退货进度" :subtitle="collaborationNo" width="680px"
      :close-on-overlay="false" @close="!submitting && (collaborationNo = '')">
      <template #body>
        <template v-if="collaboration">
          <p>{{ stageLabel(collaboration) }}</p>
          <p v-if="collaboration.shortageReason">短收待补：{{ collaboration.shortageReason }}</p>
          <p v-if="collaboration.rejectionReason">驳回原因：{{ collaboration.rejectionReason }}</p>
          <p v-if="collaboration.trackingNo">{{ collaboration.carrier }} · {{ collaboration.trackingNo }}</p>
          <p v-if="collaboration.handoffProof">交接凭证：{{ collaboration.handoffProof }}</p>
          <el-table :data="collaboration.items" max-height="260">
            <el-table-column prop="sourceLineId" label="退货行" />
            <el-table-column prop="quantity" label="退货数量" />
            <el-table-column prop="signedQuantity" label="已签数量" />
          </el-table>
          <el-form v-if="canWrite && collaboration.stage === 'confirmed'" label-width="110px" :disabled="submitting">
            <el-form-item label="承运商"><el-input v-model.trim="shipment.carrier" /></el-form-item>
            <el-form-item label="运单号"><el-input v-model.trim="shipment.trackingNo" /></el-form-item>
            <el-form-item label="线下交接凭证"><el-input v-model.trim="shipment.handoffProof" placeholder="线下交接时填写实际交接凭证" /></el-form-item>
          </el-form>
        </template>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" :disabled="submitting" @click="collaborationNo = ''" />
        <SpdButton label="刷新进度" tone="neutral" :disabled="submitting" @click="showCollaboration(collaborationNo)" />
        <SpdButton v-if="canWrite && collaboration?.stage === 'pending_approval'" label="审批通过并发送" tone="primary" :disabled="submitting" @click="updateCollaboration(true)" />
        <SpdButton v-if="canWrite && collaboration?.stage === 'confirmed'" label="登记交运" tone="primary" :disabled="submitting" @click="updateCollaboration(false)" />
      </template>
    </BaseModal>
    <BaseModal :open="!!handoff.no" title="供应商退货扫码交接" :subtitle="handoff.no" width="720px" :close-on-overlay="false" @close="!submitting && (handoff.no = '')">
      <template #body>
        <el-table :data="handoff.lines" max-height="200">
          <el-table-column prop="productCode" label="耗材编码" /><el-table-column prop="productName" label="耗材名称" />
          <el-table-column label="扫码类型"><template #default="{ row }">{{ scanKinds[(row as ReturnHandoffLine).type] }}</template></el-table-column>
          <el-table-column v-if="handoff.lines.some(line => line.locations)" prop="locations" label="货位及数量" />
          <el-table-column prop="quantity" label="退货数量" />
        </el-table>
        <p>整单核验后扣账。散货按系统批号录入总数，唯一码、定数包每码录入 1 件或 1 包。</p>
        <el-space wrap>
          <el-input v-model="handoff.code" :disabled="submitting" placeholder="扫描实物标识" @keydown.enter.prevent="addScan" />
          <el-input-number v-if="batchHandoff" v-model="handoff.quantity" :min="1" step-strictly :disabled="submitting" />
          <el-button :disabled="submitting || !handoff.code.trim()" @click="addScan">录入</el-button>
        </el-space>
        <el-table :data="handoff.scans" max-height="220" empty-text="等待扫码">
          <el-table-column prop="code" label="实物标识" /><el-table-column prop="quantity" label="数量" width="100" />
          <el-table-column label="操作" width="80"><template #default="{ $index }"><el-button link :disabled="submitting" @click="handoff.scans.splice($index, 1)">移除</el-button></template></el-table-column>
        </el-table>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" :disabled="submitting" @click="handoff.no = ''" />
        <SpdButton label="核验并交接出库" tone="primary" :disabled="submitting || !handoff.scans.length" @click="finishHandoff" />
      </template>
    </BaseModal>
    <BaseModal :open="confirmationOpen" title="确认退货" width="900px" :close-on-overlay="false" @close="confirmationOpen = false">
      <template #body>
        <div class="ulc-col-settings">
        <SpdButton label="列设置" tone="neutral" variant="ghost" ref="stockReturnItemsColSettingsAnchorRef"
          @click="stockReturnItemsCols.settingsOpen.value = !stockReturnItemsCols.settingsOpen.value">
        <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
        <SpdColumnSettings
          v-if="stockReturnItemsCols.settingsOpen.value"
          ref="stockReturnItemsColSettingsPopRef"
          :class="{ 'is-align-right': stockReturnItemsColSettingsPop.align.value === 'right', 'is-align-up': stockReturnItemsColSettingsPop.vertical.value === 'up' }"
          :style="stockReturnItemsColSettingsPop.popStyle.value"
          :columns="stockReturnItemsCols.columns.value"
          :visible-column-count="stockReturnItemsCols.visibleColumnCount.value"
          @toggle="stockReturnItemsCols.setColumnVisible"
          @move="stockReturnItemsCols.moveColumn"
          @reset="stockReturnItemsCols.resetColumns()"
          @confirm="stockReturnItemsCols.settingsOpen.value = false"
          />
        </div>
      <div class="ulc-table-wrap return-confirm-table-wrap">
          <el-table
            ref="stockReturnItemsTableRef"
            :data="confirmationRows"
            border
            class="ulc-table is-sticky spd-modal-el-table"
            max-height="420"
            style="width: 100%"
            :empty-text="'暂无退货明细'"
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
                <span class="ulc-wrap-text">{{ row.batchNo || '—' }}<span v-if="row.locationCode" class="return-confirm-detail">货位 {{ row.locationCode }}</span><span v-if="row.code !== row.batchNo" class="return-confirm-detail">{{ row.code }}</span></span>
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
              column-key="unit"
              v-if="isStockReturnItemsColVisible('unit')"
              label="单位"
              v-bind="stockReturnItemsColBinding('unit')"
            >
              <template #header>
                <span class="ulc-th-text">单位</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.unit || '—' }}</span>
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
                <span class="ulc-wrap-text">{{ row.baseQuantity }}<span v-if="row.packageQuantity" class="return-confirm-detail">{{ row.quantity }} 包</span></span>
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
      <label v-if="kind === 'supplier'">
        <input v-model="nearExpiry" type="checkbox" /> 近效期退货（按实物效期倒推合同约定月数）
      </label>
      <div class="return-reason-field">
        <span>退货原因</span>
        <input id="stock-return-reason" ref="reasonInput" v-model.trim="reason" class="md-input"
          placeholder="填写退货原因（必填）" maxlength="500" :disabled="submitting"
          :aria-invalid="reasonInvalid" :aria-describedby="reasonInvalid ? 'stock-return-reason-error' : undefined"
          @input="reasonInvalid = false" @keydown.enter="submit" />
        <small v-if="reasonInvalid" id="stock-return-reason-error" class="return-reason-error" role="alert">请填写退货原因</small>
      </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="submitting" @click="confirmationOpen = false"></SpdButton>
        <SpdButton tone="primary" :disabled="submitting || !confirmationRows.length" @click="submit">
          {{ kind === 'department' || handoffEnabled ? '确认提交预占' : '确认供应商退货' }}
        </SpdButton>
      </template>
    </BaseModal>
    <SpdConfirmHost />
  </section>
</template>

<style scoped>
.return-page-heading,
.return-page-counts {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.return-page-heading { justify-content: space-between; row-gap: 10px; }
.return-page-heading h2 {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  font-size: var(--spd-font-size-lg);
  font-weight: 700;
}
.return-page-heading svg { color: var(--spd-p-primary); }
.return-page-counts span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 26px;
  padding-inline: 10px;
  border: 1px solid var(--spd-p-border);
  border-radius: 999px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}
.return-page-counts strong { color: var(--spd-p-text); font-variant-numeric: tabular-nums; }
.return-workflow-panel { min-width: 0; }
.return-workflow-panel :deep(.md-table-toolbar-main) { flex: 1; justify-content: flex-start; }
.return-workflow-empty {
  min-height: 180px;
  display: grid;
  place-content: center;
  justify-items: center;
  gap: 8px;
  padding: 20px;
  text-align: center;
  color: var(--spd-p-text-secondary);
}
.return-workflow-empty strong { color: var(--spd-p-text); }
.return-workflow-empty svg { color: var(--spd-p-primary); }

.return-list-toolbar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.return-register-panel .md-table-toolbar .md-table-toolbar-main { justify-content: flex-start; }
.return-reason-error { color: var(--spd-p-danger-strong); }
.return-page .return-actions label { flex:1 1 200px; max-width:460px; }

.hospital-catalog-panel { padding: 12px 16px; }
.return-finance { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.return-finance :deep(.el-date-editor) { width: 150px; }
.return-actions label { display: grid; gap: 4px; min-width: 0; }
.return-actions { display: flex; flex-wrap: wrap; align-items: end; gap: 10px; margin-top: 12px; }
.return-confirm-table { max-height: min(44vh, 420px); overflow: auto; }
.return-confirm-table table { min-width: 780px; }
.return-confirm-table th { position: sticky; top: 0; z-index: 1; background: var(--el-fill-color-light); }

</style>

<style scoped>
/* ============================================================
 * 【退货管理】页面壳 · 标准页结构
 * ------------------------------------------------------------
 * 与「待审批目录」「医院目录」「证照管理」保持同构：
 *   .spd-unified-list 页面壳
 *     └─ 页签条
 *         └─ 面板（筛选栏在顶部 → 列表卡片 → 底部动作条）
 * ============================================================ */
.return-page { display: grid; gap: 16px; padding: 16px 20px 24px; background: var(--spd-p-bg, #fff) !important; background-image: none !important; }
/* 页签条：登记退货 / 退货记录 同级切换，同一时间只展示一张列表 */
.return-page-tabs { display: flex; gap: 4px; border-bottom: 1px solid var(--spd-p-border-subtle); padding-bottom: 0; }
.return-page-tabs button { position: relative; min-height: 38px; padding-inline: 16px; border: 0; background: transparent; color: var(--spd-p-text-secondary); font: inherit; cursor: pointer; }
.return-page-tabs button.active { color: var(--spd-p-primary); font-weight: 600; }
.return-page-tabs button.active::after { content: ''; position: absolute; inset: auto 12px -1px; height: 2px; background: currentColor; }
/* 筛选框单边框：筛选栏独立于列表卡片，只保留自身一圈；el-select 根节点不描边 */
.return-register-panel, .return-records-panel { display: flex; flex-direction: column; gap: 14px; min-width: 0; }
.return-page .spd-filter-bar { border: 1px solid var(--spd-p-border, #d5e0e5) !important; border-radius: 8px !important; background: var(--spd-p-bg, #fff) !important; box-shadow: none !important; }
.return-page .spd-filter-bar .el-select { border: 0 !important; box-shadow: none !important; background: transparent !important; }
.return-page .ulc-table-wrap { border: 0 !important; background: transparent !important; box-shadow: none !important; }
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
