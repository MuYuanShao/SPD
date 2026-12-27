<script setup lang="ts">
import JobWatchDialog from '../system/JobWatchDialog.vue'
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useAuthStore } from '../../stores/auth'
import { Eye, Plus, CheckCircle2, Save } from '@lucide/vue'
import InventoryEventLedger from '../../components/inventory/InventoryEventLedger.vue'
import PriceImportDialog from '../../components/inventory/PriceImportDialog.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import type { SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import {
  approveBatchPriceAdjustment,
  approveStocktaking,
  cancelStocktaking,
  scanStocktaking, fetchMissingInstances, revokeStocktakingScan, type MissingInstance,
  type StocktakingScan,
  rejectStocktaking,
  createBatchPriceAdjustment,
  createStocktakingSheet,
  fetchBatchPriceAdjustments,
  fetchInventoryBalances,
  fetchLooseStock,
  type LooseStockRow,
  fetchQuotaPackageStock,
  type QuotaPackageStockRow,
  previewStocktakingSheet,
  fetchStocktakingItems,
  fetchStocktakingList,
  fetchUniqueCodeStock,
  updateStocktakingItems,
  type InventoryBalanceRow,
  type StocktakingSheetItem
} from '../../api/inventory'
import { fetchStocktakingOptions, type StocktakingOptions } from '../../api/inventory'
import { useNotify } from '../../composables/useNotify'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'

import {
  Columns3
} from '@lucide/vue'
import { batchOwnershipLabel, formatRemarkText, formatStatusText, settlementPointLabel } from '../../utils/chineseDisplay'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()

const route = useRoute()
const balances = ref<InventoryBalanceRow[]>([])
const stocktakingRows = ref<Record<string, unknown>[]>([])
const stocktakingScopeOptions = [
  { key: 'highValue', label: '高值耗材' },
  { key: 'chargeable', label: '可收费耗材' },
  { key: 'nonChargeable', label: '不可收费耗材' },
  { key: 'quotaPackage', label: '定数包' }
] as const
import { postData as postInstanceData } from '../../api/http'
const loss = reactive({ responsibility: '', code: '', reason: '', quotaPackage: false, busy: false })
async function confirmLoss() {
  const warehouseId = stocktakingSheetForm.warehouseId
  if (!warehouseId || !loss.responsibility || !loss.code.trim() || !loss.reason.trim()) return notify.warning('请确认库房、责任方、实例编码及盘亏原因')
  if (loss.busy || !window.confirm('确认盘亏 ' + loss.code + (loss.responsibility === 'supplier' ? '？供应商责任不补结算。' : '？未结算部分将补结算。'))) return
  loss.busy = true
  try {
    const result = await postInstanceData<{ lossNo: string; settlements: string[] }>('/inventory/stocktaking/instances/loss',
      { warehouseId, code: loss.code.trim(), reason: loss.reason.trim(), quotaPackage: loss.quotaPackage, responsibility: loss.responsibility })
    notify.success('盘亏单 ' + result.lossNo + '，新增结算单 ' + result.settlements.length + ' 张')
    loss.code = loss.reason = loss.responsibility = ''
    await loadStocktakingPreview()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '盘亏失败')
  } finally {
    loss.busy = false
  }
}
const stocktakingSheetOpen = ref(false)
const auth = useAuthStore()
const stocktakeControl = computed(() => auth.supports('stocktake-control'))
const responsibilityLabels: Record<string, string> = { hospital: '医院', department: '科室', supplier: '供应商' }
const profitLabels: Record<string, string> = { unknown: '来源不明', correction: '账务更正' }
const stocktakingSheetForm = reactive({
  warehouseId: 0,
  deptId: undefined as number | undefined,
  blind: false,
  includeZeroStock: false,
  scopes: [] as string[]
})
const stocktakingOptions = ref<StocktakingOptions>({ departments: [], warehouses: [] })
const selectedWarehouse = computed(() => stocktakingOptions.value.warehouses.find(
  w => w.warehouseId === stocktakingSheetForm.warehouseId
))
const departmentBound = computed(() => Boolean(selectedWarehouse.value?.departmentBound))
const departmentUnavailable = computed(() => departmentBound.value && !stocktakingOptions.value.departments.some(
  d => d.deptId === selectedWarehouse.value?.deptId
))
const departmentChoices = computed(() => {
  const departments = stocktakingOptions.value.departments
  const counts = new Map<string, number>()
  for (const d of departments) counts.set(d.deptName, (counts.get(d.deptName) || 0) + 1)
  return departments.map(d => ({
    id: d.deptId,
    label: counts.get(d.deptName) === 1 ? d.deptName : d.deptName + '（' + d.deptCode + '）'
  }))
})

function changeStocktakingWarehouse() {
  stocktakingSheetForm.deptId = departmentBound.value && !departmentUnavailable.value
    ? selectedWarehouse.value?.deptId : undefined
  void loadStocktakingPreview()
}
const stocktakingDetailOpen = ref(false)
const stocktakingDetailNo = ref('')
const stocktakingDetailRows = ref<StocktakingSheetItem[]>([])
const stocktakingDetailLoading = ref(false)
const stocktakingDetailSaving = ref(false)
const stocktakingPreviewRows = ref<StocktakingSheetItem[]>([])
const stocktakingPreviewLoading = ref(false)

/** 盘点明细差异数量 = 实盘数量 - 账面数量 */
function stocktakingRowDiff(row: StocktakingSheetItem) {
  if (row.actualQty == null || String(row.actualQty) === '') return null
  if (row.blind || row.systemQty == null) return null
  return Number(row.actualQty) - Number(row.systemQty)
}

function toggleSheetScope(key: string) {
  const scopes = new Set(stocktakingSheetForm.scopes)
  if (scopes.has(key)) {
    scopes.delete(key)
  } else {
    scopes.add(key)
  }
  stocktakingSheetForm.scopes = [...scopes]
  void loadStocktakingPreview()
}

let previewVersion = 0
async function loadStocktakingPreview() {
  const version = ++previewVersion
  stocktakingPreviewLoading.value = false
  stocktakingPreviewRows.value = []
  if (!stocktakingSheetForm.warehouseId || departmentUnavailable.value || !stocktakingSheetForm.scopes.length) return
  stocktakingPreviewLoading.value = true
  try {
    const result = await previewStocktakingSheet({
      warehouseId: stocktakingSheetForm.warehouseId,
      deptId: stocktakingSheetForm.deptId || undefined,
      blind: stocktakingSheetForm.blind,
      includeZeroStock: stocktakingSheetForm.includeZeroStock,
      scopes: stocktakingSheetForm.scopes
    })
    if (version === previewVersion) stocktakingPreviewRows.value = result.rows
  } catch (err) {
    if (version !== previewVersion) return
    notify.error(err instanceof Error ? err.message : '当前库存明细加载失败')
  } finally {
    if (version === previewVersion) stocktakingPreviewLoading.value = false
  }
}

const selectedScopeLabels = computed(() =>
  stocktakingSheetForm.scopes
    .map((key) => stocktakingScopeOptions.find((item) => item.key === key)?.label ?? key)
)

async function openStocktakingSheet() {
  try {
    stocktakingOptions.value = await fetchStocktakingOptions()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '盘点库房及科室加载失败')
    return
  }
  stocktakingSheetForm.warehouseId = stocktakingOptions.value.warehouses[0]?.warehouseId || 0
  stocktakingSheetForm.blind = false
  stocktakingSheetForm.includeZeroStock = false
  stocktakingSheetForm.scopes = []
  changeStocktakingWarehouse()
  stocktakingSheetOpen.value = true
}

const creatingSheet = ref(false)
let sheetRetry: { fingerprint: string; key: string } | undefined

async function submitStocktakingSheet() {
  if (creatingSheet.value) return
  if (!stocktakingSheetForm.warehouseId || departmentUnavailable.value) {
    notify.warning('请选择盘点库房')
    return
  }
  if (!stocktakingSheetForm.scopes.length) {
    notify.warning('请至少选择一个盘点商品范围')
    return
  }
  creatingSheet.value = true
  try {
    const payload = {
      ...(stocktakeControl.value ? { lockMode: 'dynamic' as const } : {}),
      warehouseId: stocktakingSheetForm.warehouseId,
      deptId: stocktakingSheetForm.deptId || undefined,
      blind: stocktakingSheetForm.blind,
      includeZeroStock: stocktakingSheetForm.includeZeroStock,
      scopes: [...stocktakingSheetForm.scopes].sort()
    }
    const fingerprint = JSON.stringify(payload)
    if (sheetRetry?.fingerprint !== fingerprint) {
      const key = Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
      sheetRetry = { fingerprint, key }
    }
    const result = await createStocktakingSheet({ ...payload, requestKey: sheetRetry.key })
    sheetRetry = undefined
    stocktakingSheetOpen.value = false
    notify.success(`盘点表已生成：${result.stocktakingNo}，共 ${result.rowCount} 条盘点明细`)
    await loadData()
    await openStocktakingDetail(result.stocktakingNo)
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '盘点表生成失败')
  } finally {
    creatingSheet.value = false
  }
}

let detailVersion = 0
async function openStocktakingDetail(stocktakingNo: string) {
  const version = ++detailVersion
  stocktakingDetailOpen.value = true
  stocktakingDetailNo.value = stocktakingNo
  stocktakingDetailLoading.value = true
  stocktakingDetailRows.value = []
  missing.value = null
  lastItem.value = undefined
  manualDirty.value = false
  scanHistory.value = []
  scanText.value = ''
  scanFeedback.value = ''
  scanErrors.value = []
  try {
    const result = await fetchStocktakingItems(stocktakingNo)
    if (version !== detailVersion) return
    stocktakingDetailRows.value = result.rows
    scanHistory.value = result.scans || []
    await nextTick()
    scanInput.value?.focus()
  } catch (err) {
    if (version !== detailVersion) return
    stocktakingDetailOpen.value = false
    notify.error(err instanceof Error ? err.message : '盘点明细加载失败')
  } finally {
    if (version === detailVersion) stocktakingDetailLoading.value = false
  }
}

const sheet = computed(() => stocktakingDetailRows.value[0])
const sheetStatus = computed(() => sheet.value?.status)
const scanText = ref('')
const scanInput = ref<{ focus: () => void }>()
const countRowClass = ({ row }: { row: StocktakingSheetItem }) => lastItem.value === row.itemId ? 'last-counted' : ''
const scanFeedback = ref('')
const scanErrors = ref<string[]>([])
const scanHistory = ref<StocktakingScan[]>([])
const scanQueue = ref<string[]>([])
const scanning = ref(false)
const detailBusy = computed(() => scanning.value || stocktakingDetailSaving.value)
const requiresScan = (row: StocktakingSheetItem) => row.scanMode === 'high' || row.scanMode === 'quota'
const hasScanItems = computed(() => stocktakingDetailRows.value.some(requiresScan))
const scanRows = computed(() => new Map(stocktakingDetailRows.value.map(r => [r.itemId, r])))

const manualDirty = ref(false)
function closeDetail() {
  if (detailBusy.value || (manualDirty.value && !window.confirm('手录数量尚未暂存，确认放弃修改？'))) return
  stocktakingDetailOpen.value = false
  detailVersion++
}
const lastItem = ref<number>()
const missing = ref<MissingInstance[] | null>(null)
const hasLegacyCounts = computed(() => stocktakingDetailRows.value.some(r => r.priorActualQty != null))
const needsNewSheet = computed(() => stocktakingDetailRows.value.some(r => r.missingSnapshot))

async function reconcileScans(scan?: StocktakingScan) {
  if (detailBusy.value || !sheet.value) return
  const no = stocktakingDetailNo.value
  const round = sheet.value.reviewRound!
  const reason = scan && window.prompt('撤销本人扫码，请填写原因（最多500字）')?.trim()
  if (scan && !reason) return
  stocktakingDetailSaving.value = true
  try {
    if (scan && reason) await revokeStocktakingScan(no, scan.scanId, round, reason)
    const result = await fetchStocktakingItems(no)
    if (result.rows[0]?.reviewRound !== round || result.rows[0]?.status !== sheetStatus.value)
      throw new Error('单据状态已变更，请关闭后重新打开')
    for (const row of result.rows) {
      const current = scanRows.value.get(row.itemId)
      if (current && requiresScan(row)) current.actualQty = row.actualQty ?? null
    }
    scanHistory.value = result.scans || []
    missing.value = null
    scanFeedback.value = '已按服务器记录核对，请确认异常条码是否需要重扫'
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '请联网后重新核对记录')
  } finally {
    stocktakingDetailSaving.value = false
    await nextTick()
    scanInput.value?.focus()
  }
}

async function showMissing() {
  if (detailBusy.value) return
  stocktakingDetailSaving.value = true
  try {
    missing.value = (await fetchMissingInstances(stocktakingDetailNo.value)).rows
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '未扫描实例查询失败')
  } finally {
    stocktakingDetailSaving.value = false
  }
}

async function prepareRecount(instance?: MissingInstance) {
  const warehouse = sheet.value?.warehouseId
  if (!warehouse || detailBusy.value || !window.confirm('将离开当前单据，未暂存的手录数量会丢失。确认继续？')) return
  const quota = instance && scanRows.value.get(instance.itemId)?.scanMode === 'quota'
  await openStocktakingSheet()
  if (!stocktakingSheetOpen.value) return
  stocktakingSheetForm.warehouseId = warehouse
  changeStocktakingWarehouse()
  loss.responsibility = ''
  loss.code = instance?.code || ''
  loss.quotaPackage = Boolean(quota)
  loss.reason = ''
  stocktakingDetailOpen.value = false
  await nextTick()
  if (lossPanel.value) lossPanel.value.open = Boolean(instance)
}
const lossPanel = ref<HTMLDetailsElement>()

async function enqueueScan() {
  const code = scanText.value.trim()
  if (!code || sheetStatus.value !== 'draft' || stocktakingDetailSaving.value) return
  scanText.value = ''
  scanQueue.value.push(code)
  scanInput.value?.focus()
  if (scanning.value) return
  scanning.value = true
  try {
    while (scanQueue.value.length) {
      const next = scanQueue.value.shift()!
      try {
        const result = await scanStocktaking(stocktakingDetailNo.value, next, sheet.value!.reviewRound!)
        const row = scanRows.value.get(result.itemId)
        if (!row) throw new Error('明细已变化，请重新打开盘点单')
        row.actualQty = result.actualQty
        scanHistory.value.unshift(result)
        missing.value = null
        lastItem.value = row.itemId
        await nextTick()
        document.getElementById('count-item-' + row.itemId)?.scrollIntoView({ block: 'nearest' })
        scanFeedback.value = row.productName + ' +' + result.quantity + row.unit + '，累计 ' + result.actualQty + row.unit
      } catch (err) {
        scanErrors.value.unshift(next + ' · ' + (err instanceof Error ? err.message : '扫码失败，请核对记录'))
        scanFeedback.value = ''
      }
    }
  } finally {
    scanning.value = false
  }
}

const sheetLabel = (status: unknown) => status === 'cancelled' ? '已作废' : status === 'draft' ? '草稿' : status === 'pending' ? '待复核' : status === 'approved' ? '已完成' : formatStatusText(String(status))
const consumedScans = computed(() => scanHistory.value.filter(scan => scan.revokedAt && scan.revokeReason?.startsWith('盘中消耗')))
async function cancelDraft() {
  if (!stocktakeControl.value || detailBusy.value || sheet.value?.status !== 'draft') return
  const no = stocktakingDetailNo.value
  if (!window.confirm('确认作废盘点草稿 ' + no + '？未暂存的录入将丢失，作废后不能继续盘点。')) return
  stocktakingDetailSaving.value = true
  try {
    await cancelStocktaking(no, sheet.value.reviewRound!)
    stocktakingDetailOpen.value = false
    notify.success('盘点草稿已作废')
    await loadData()
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '作废失败，请重新核对单据状态')
  } finally { stocktakingDetailSaving.value = false }
}
const differenceSummary = computed(() => {
  if (sheet.value?.blind) return '盲盘 · 不显示账面数量及差异'
  const profit = new Map<string, number>()
  const loss = new Map<string, number>()
  const summarize = (label: string, totals: Map<string, number>, rows: number) =>
    label + ' ' + rows + ' 项' + (rows ? ' / ' + Array.from(totals, ([unit, qty]) => qty + unit).join('、') : '')
  let gains = 0
  let losses = 0
  let blank = 0
  let same = 0
  for (const row of stocktakingDetailRows.value) {
    const diff = stocktakingRowDiff(row)
    if (diff == null) blank++
    else if (!diff) same++
    else {
      const totals = diff > 0 ? profit : loss
      if (diff > 0) gains++
      else losses++
      const unit = row.unit || ''
      totals.set(unit, (totals.get(unit) || 0) + Math.abs(diff))
    }
  }
  return [summarize('盘盈', profit, gains), summarize('盘亏', loss, losses),
    '无差异 ' + same + ' 项', '未盘 ' + blank + ' 项'].join(' · ')
})

async function processSheet(action: 'items' | 'submit' | 'approve' | 'reject') {
  if (!sheet.value || detailBusy.value) return
  if (scanText.value.trim()) return notify.warning('请先回车核对输入框中的条码')
  const no = stocktakingDetailNo.value
  const round = sheet.value.reviewRound!
  const items = stocktakingDetailRows.value.map(row => ({
    ...(stocktakeControl.value && !requiresScan(row) ? {
      responsibility: row.responsibility || null,
      profitType: row.profitType || null,
      varianceReason: row.varianceReason?.trim() || null
    } : {}),
    itemId: row.itemId, actualQty: row.actualQty == null || String(row.actualQty) === '' ? null : Number(row.actualQty)
  }))
  if (items.some(i => i.actualQty != null && (!Number.isSafeInteger(i.actualQty) || i.actualQty < 0)))
    return notify.warning('盘点数量必须为非负整数')
  if (action === 'submit' && stocktakingDetailRows.value.some(row => !row.blind && requiresScan(row) && stocktakingRowDiff(row) !== 0))
    return notify.warning('扫码数量与账面不一致，请核对全部实例后再提交')
  if (action === 'submit' && items.some(i => i.actualQty == null))
    return notify.warning('请完成全部明细，扫码项请逐件或逐包扫码，手录项为零请填 0')
  if (action === 'submit' && stocktakeControl.value) {
    for (const row of stocktakingDetailRows.value) {
      if (requiresScan(row)) continue
      const diff = stocktakingRowDiff(row)
      if (!row.blind && diff === 0) continue
      if (!row.varianceReason?.trim() || row.varianceReason.length > 200 ||
          ((row.blind || Number(diff) < 0) && !row.responsibility) ||
          ((row.blind || Number(diff) > 0) && !row.profitType))
        return notify.warning(row.productCode + (row.blind ? ' 请填写全部手录行的责任、分类及原因' : ' 请填写原因及对应的盘亏责任或盘盈分类'))
    }
  }
  if (action === 'approve' && !window.confirm(no + '  ' + differenceSummary.value + '\n最终复核通过将按差异调整库存，确认通过？')) return
  const reason = action === 'reject' ? window.prompt('请输入驳回原因，单据将退回草稿（最多500字）') : ''
  if (reason == null) return
  if (action === 'reject' && (!reason.trim() || reason.length > 500)) return notify.warning('请填写驳回原因，最多500字')
  stocktakingDetailSaving.value = true
  try {
    let message: string
    if (action === 'approve') {
      const result = await approveStocktaking(no, round)
      message = result.status === 'approved' ? '已完成复核，库存已按差异处理' : '已记录本次复核，等待后续审批，库存未变'
    } else if (action === 'reject') {
      await rejectStocktaking(no, round, reason.trim())
      message = '已驳回至草稿，库存未变'
    } else {
      await updateStocktakingItems(no, items, action, round)
      message = action === 'submit' ? '已提交复核，库存未变' : '草稿已暂存，可继续编辑'
    }
    stocktakingDetailOpen.value = false
    notify.success(no + ' ' + message)
    await loadData()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '盘点操作失败')
  } finally {
    stocktakingDetailSaving.value = false
  }
}
const priceRows = ref<Record<string, unknown>[]>([])
const loading = ref(false)
const inventoryPagination = reactive({
  balances: { page: 1, size: 20, total: 0 },
  looseStock: { page: 1, size: 20, total: 0 },
  quotaStock: { page: 1, size: 20, total: 0 },
  codeStock: { page: 1, size: 20, total: 0 },
  stocktaking: { page: 1, size: 20, total: 0 },
  price: { page: 1, size: 20, total: 0 }
})
const inventoryTabs = [
  { key: 'summary', label: '库存汇总查询' },
  { key: 'quota', label: '定数包库存查询' },
  { key: 'unique', label: '唯一码查询' },
  { key: 'loose', label: '可用散货查询' }
] as const
type InventoryTab = typeof inventoryTabs[number]['key']
const inventoryTab = ref<InventoryTab>('summary')
const looseStockRows = ref<LooseStockRow[]>([])
const looseStockError = ref('')
const looseStockLoading = ref(false)
const looseQuery = reactive({ warehouseName: '', productCode: '', productName: '', systemBatchNo: '' })
const appliedLooseQuery = ref({ ...looseQuery })
let looseRequestVersion = 0
const quotaStockRows = ref<QuotaPackageStockRow[]>([])
const quotaCodesOpen = ref(false)
const selectedQuotaCodes = ref<string[]>([])

function openQuotaCodes(codes: string[]) {
  selectedQuotaCodes.value = codes
  quotaCodesOpen.value = true
}
const codeStockRows = ref<Record<string, unknown>[]>([])
const quotaQuery = reactive({
  warehouseName: '',
  deptName: '',
  packageName: '',
  productName: ''
})
const codeQuery = reactive({
  deptName: '',
  warehouseName: '',
  productCode: '',
  productName: '',
  batchNo: '',
  uniqueCode: '',
  udiCode: ''
})
const query = reactive({
  deptName: '',
  warehouseName: '',
  productCode: '',
  productName: '',
  batchNo: '',
  productionBatchNo: '',
  manufacturerName: '',
  supplierName: '',
  startTime: '',
  endTime: '',
  systemBatchNo: '',
  transactionType: ''
})
const priceForm = reactive({
  systemBatchNo: '',
  newUnitPrice: 0,
  reason: ''
})

const pageCode = computed(() => String(route.params.code))
const isInventoryManagement = computed(() => pageCode.value === 'inventory-management')
const isInventoryTransactionLedger = computed(() => pageCode.value === 'inventory-events')
const mode = computed(() => {
  if (isInventoryTransactionLedger.value) return 'events'
  if (pageCode.value === 'stocktaking-management') return 'stocktaking'
  if (pageCode.value === 'batch-price-adjustment') return 'price'
  return 'inventory'
})
const title = computed(() => {
  if (mode.value === 'events') return '库存交易流水'
  if (mode.value === 'stocktaking') return '盘点管理'
  if (mode.value === 'price') return '价格调整'
  return '库存管理'
})

/**
 * 盘点单状态 → 全站通用状态条色调（SpdStatusChip 的 tone）。
 * 仅最终通过的盘点单显示完成。
 */
function stocktakingTone(status: unknown): SpdStatusChipTone {
  if (status !== 'approved') return 'warning'
  return 'success'
}
async function loadLooseStock() {
  const state = inventoryPagination.looseStock
  const version = ++looseRequestVersion
  looseStockError.value = ''
  looseStockLoading.value = true
  try {
    const data = await fetchLooseStock({
      ...appliedLooseQuery.value, page: String(state.page), size: String(state.size)
    })
    if (version !== looseRequestVersion) return
    const lastPage = Math.max(1, Math.ceil(data.total / data.size))
    if (data.page > lastPage) {
      state.page = lastPage
      return await loadLooseStock()
    }
    looseStockRows.value = data.rows
    Object.assign(state, { page: data.page, size: data.size, total: data.total })
  } catch (cause) {
    if (version !== looseRequestVersion) return
    looseStockRows.value = []
    state.total = 0
    looseStockError.value = cause instanceof Error ? cause.message : '可用散货加载失败'
  } finally {
    if (version === looseRequestVersion) looseStockLoading.value = false
  }
}

function searchInventory(reset = false) {
  const tab = inventoryTab.value
  if (reset) {
    const filters: Record<string, string> = { summary: query, quota: quotaQuery, unique: codeQuery, loose: looseQuery }[tab]
    for (const key of Object.keys(filters)) filters[key] = ''
  }
  if (tab === 'loose') return searchLooseStock()
  const state = tab === 'quota' ? inventoryPagination.quotaStock
    : tab === 'unique' ? inventoryPagination.codeStock : inventoryPagination.balances
  state.page = 1
  return loadData()
}

function searchLooseStock() {
  appliedLooseQuery.value = { ...looseQuery }
  inventoryPagination.looseStock.page = 1
  void loadData()
}

const balanceSort = ref<{ prop: string, order: 'ascending' | 'descending' }>()
let balanceRequest = 0

function changeBalanceSort({ prop, order }: { prop: string; order: 'ascending' | 'descending' | null }) {
  balanceSort.value = prop && order ? { prop, order } : undefined
  inventoryPagination.balances.page = 1
  return loadData()
}

async function loadData() {
  if (mode.value === 'inventory' && inventoryTab.value === 'loose') return loadLooseStock()
  loading.value = true
  try {
    if (mode.value === 'events') return

    if (mode.value === 'inventory') {
      if (inventoryTab.value === 'quota') {
        const data = await fetchQuotaPackageStock({
          ...quotaQuery,
          page: String(inventoryPagination.quotaStock.page),
          size: String(inventoryPagination.quotaStock.size)
        })
        quotaStockRows.value = data.rows
        inventoryPagination.quotaStock.total = data.total
        return
      }
      if (inventoryTab.value === 'unique') {
        const data = await fetchUniqueCodeStock({
          ...codeQuery,
          page: String(inventoryPagination.codeStock.page),
          size: String(inventoryPagination.codeStock.size)
        })
        codeStockRows.value = data.rows
        inventoryPagination.codeStock.total = data.total
        return
      }
    }

    if (mode.value === 'stocktaking') {
      const stocktakingData = await fetchStocktakingList({
        page: String(inventoryPagination.stocktaking.page),
        size: String(inventoryPagination.stocktaking.size)
      })
      stocktakingRows.value = stocktakingData.rows
      inventoryPagination.stocktaking.total = stocktakingData.total
      return
    }

    const request = ++balanceRequest
    const sort = mode.value === 'inventory' ? balanceSort.value : undefined
    const balanceData = await fetchInventoryBalances({
      deptName: query.deptName,
      warehouseName: query.warehouseName,
      productCode: query.productCode,
      productName: query.productName,
      systemBatchNo: query.systemBatchNo,
      manufacturerName: query.manufacturerName,
      supplierName: query.supplierName,
      ...(sort && { sortBy: sort.prop, sortDirection: sort.order === 'ascending' ? 'asc' : 'desc' }),
      page: String(inventoryPagination.balances.page),
      size: String(inventoryPagination.balances.size)
    })
    if (request !== balanceRequest) return
    balances.value = balanceData.rows
    inventoryPagination.balances.total = balanceData.total

    if (mode.value === 'price') {
      const priceData = await fetchBatchPriceAdjustments({
        page: String(inventoryPagination.price.page),
        size: String(inventoryPagination.price.size)
      })
      priceRows.value = priceData.rows
      inventoryPagination.price.total = priceData.total
    }
  } finally {
    loading.value = false
  }
}

async function changeInventoryPage(key: keyof typeof inventoryPagination, page: number) {
  const state = inventoryPagination[key]
  const totalPages = Math.max(Math.ceil(state.total / Math.max(state.size, 1)), 1)
  const nextPage = Math.min(Math.max(page, 1), totalPages)
  if (nextPage === state.page) return
  state.page = nextPage
  await loadData()
}

async function changeInventoryPageSize(key: keyof typeof inventoryPagination, size: number) {
  const state = inventoryPagination[key]
  if (size === state.size) return
  state.size = size
  state.page = 1
  await loadData()
}

function changeInventoryTab(tab: InventoryTab) {
  if (tab === inventoryTab.value) return
  inventoryTab.value = tab
  inventoryPagination.balances.page = 1
  inventoryPagination.quotaStock.page = 1
  inventoryPagination.codeStock.page = 1
  void loadData()
}

async function submitPriceAdjustment() {
  const result = await createBatchPriceAdjustment(priceForm)
  notify.success(`批次调价单已创建：${result.adjustmentNo}，影响库存 ${result.affectedQty}`)
  await loadData()
}

async function approvePriceRow(no: string) {
  const result = await approveBatchPriceAdjustment(no)
  notify.success(result.status === 'approved' ? `${result.adjustmentNo} 已审批通过` : `${result.adjustmentNo} 已记录审批，等待后续节点`)
  await loadData()
}

function applyProductLink() {
  const code = route.query.productCode
  if (!isInventoryManagement.value || typeof code !== 'string' || !code.trim()) return false
  inventoryTab.value = 'summary'
  query.productCode = code.trim()
  inventoryPagination.balances.page = 1
  return true
}

onMounted(() => {
  applyProductLink()
  if (!isInventoryTransactionLedger.value) void loadData()
})
watch(() => route.query.productCode, () => {
  if (applyProductLink()) void loadData()
})
watch(mode, () => {
  inventoryPagination.balances.page = 1
  inventoryPagination.stocktaking.page = 1
  inventoryPagination.price.page = 1
  if (!isInventoryTransactionLedger.value) void loadData()
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const INVPRICEADJUST_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'adjustmentNo', label: '调价单号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'systemBatch', label: '系统批次', width: 150, visible: true, weight: 3, minWidth: 120, maxWidth: 220 },
  { key: 'oldUnitPrice', label: '原价', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'newUnitPrice', label: '新价', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'affectedQty', label: '影响数量', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'reason', label: '原因', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 320 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 150, visible: true, fill: true, minWidth: 110, maxWidth: 260 }
]

const invPriceAdjustCols = useListColumns({
  storageKey: 'spd-inv-price-adjust-cols-v1',
  defaults: INVPRICEADJUST_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const invPriceAdjustTableRef = invPriceAdjustCols.tableRef
const fillHeightInvPriceAdjust = useFillHeightTable({ tableRef: invPriceAdjustTableRef })
const isInvPriceAdjustColVisible = (key: string) => invPriceAdjustCols.isColumnVisible(key)
const invPriceAdjustColBinding = (key: string) => invPriceAdjustCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const invPriceAdjustActionFix = useActionColumnFix()
const invPriceAdjustActionFixed = computed(() => invPriceAdjustActionFix.actionFixedBinding.value)

watch(
  [invPriceAdjustTableRef],
  () => {
    invPriceAdjustActionFix.observe(invPriceAdjustTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const invPriceAdjustColSettingsAnchorRef = ref<HTMLElement | null>(null)
const invPriceAdjustColSettingsPopRef = ref<HTMLElement | null>(null)
const invPriceAdjustColSettingsPop = useColSettingsPopover({
  open: invPriceAdjustCols.settingsOpen,
  anchorRef: invPriceAdjustColSettingsAnchorRef,
  popRef: invPriceAdjustColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const INVSTOCKTAKING_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'stocktakingNo', label: '盘点单号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'deptName', label: '科室', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'stocktakingType', label: '类型', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'diffQty', label: '差异', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'reason', label: '原因', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 320 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 170, visible: true, fill: true, minWidth: 140, maxWidth: 300 }
]

const invStocktakingCols = useListColumns({
  storageKey: 'spd-inv-stocktaking-cols-v1',
  defaults: INVSTOCKTAKING_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const invStocktakingTableRef = invStocktakingCols.tableRef
const fillHeightInvStocktaking = useFillHeightTable({ tableRef: invStocktakingTableRef })
const isInvStocktakingColVisible = (key: string) => invStocktakingCols.isColumnVisible(key)
const invStocktakingColBinding = (key: string) => invStocktakingCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const invStocktakingActionFix = useActionColumnFix()
const invStocktakingActionFixed = computed(() => invStocktakingActionFix.actionFixedBinding.value)

watch(
  [invStocktakingTableRef],
  () => {
    invStocktakingActionFix.observe(invStocktakingTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const invStocktakingColSettingsAnchorRef = ref<HTMLElement | null>(null)
const invStocktakingColSettingsPopRef = ref<HTMLElement | null>(null)
const invStocktakingColSettingsPop = useColSettingsPopover({
  open: invStocktakingCols.settingsOpen,
  anchorRef: invStocktakingColSettingsAnchorRef,
  popRef: invStocktakingColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const INVLOOSESTOCK_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'locationCode', label: '货位', width: 120, visible: true, weight: 3, minWidth: 90, maxWidth: 200 },
  { key: 'productCode', label: '商品编码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'productName', label: '商品名称', width: 200, visible: true, flexible: true, idealWidth: 280, weight: 8, minWidth: 130, maxWidth: 460 },
  { key: 'spec', label: '规格型号', width: 160, visible: true, flexible: true, idealWidth: 190, weight: 5, minWidth: 104, maxWidth: 280 },
  { key: 'manufacturer', label: '厂家', width: 170, visible: true, flexible: true, idealWidth: 260, weight: 6, minWidth: 104, maxWidth: 400 },
  { key: 'unit', label: '单位', width: 80, visible: true, weight: 2, minWidth: 56, maxWidth: 110 },
  { key: 'unitPrice', label: '单价', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'systemBatch', label: '系统批次', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'ownershipType', label: '批次货权来源', width: 132, visible: true, weight: 2, minWidth: 116, maxWidth: 180 },
  { key: 'settlementMode', label: '结算节点', width: 132, visible: true, weight: 2, minWidth: 116, maxWidth: 180 },
  { key: 'productionBatch', label: '生产批号', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'expireDate', label: '有效期', width: 130, visible: true, weight: 2, minWidth: 110, maxWidth: 190 },
  { key: 'availableQty', label: '可用数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160, fill: true }
]

const invLooseStockCols = useListColumns({
  storageKey: 'spd-inv-loose-stock-cols-v1',
  defaults: INVLOOSESTOCK_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const invLooseStockTableRef = invLooseStockCols.tableRef
const fillHeightInvLooseStock = useFillHeightTable({ tableRef: invLooseStockTableRef })
const isInvLooseStockColVisible = (key: string) => invLooseStockCols.isColumnVisible(key)
const invLooseStockColBinding = (key: string) => invLooseStockCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const invLooseStockColSettingsAnchorRef = ref<HTMLElement | null>(null)
const invLooseStockColSettingsPopRef = ref<HTMLElement | null>(null)
const invLooseStockColSettingsPop = useColSettingsPopover({
  open: invLooseStockCols.settingsOpen,
  anchorRef: invLooseStockColSettingsAnchorRef,
  popRef: invLooseStockColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const INVCODESTOCK_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'deptName', label: '科室', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'productCode', label: '商品编码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'productName', label: '商品名称', width: 190, visible: true, flexible: true, idealWidth: 280, weight: 8, minWidth: 130, maxWidth: 460 },
  { key: 'spec', label: '规格型号', width: 150, visible: true, flexible: true, idealWidth: 190, weight: 5, minWidth: 104, maxWidth: 280 },
  { key: 'registrationNo', label: '注册证号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'batchNo', label: '批号', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 210 },
  { key: 'systemBatch', label: '批次', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'ownershipType', label: '批次货权来源', width: 132, visible: true, weight: 2, minWidth: 116, maxWidth: 180 },
  { key: 'settlementMode', label: '结算节点', width: 132, visible: true, weight: 2, minWidth: 116, maxWidth: 180 },
  { key: 'unitPrice', label: '单价', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'unit', label: '单位', width: 80, visible: true, weight: 2, minWidth: 56, maxWidth: 110 },
  { key: 'quantity', label: '数量', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'manufacturer', label: '厂家', width: 160, visible: true, flexible: true, idealWidth: 260, weight: 6, minWidth: 104, maxWidth: 400 },
  { key: 'supplierName', label: '供应商', width: 160, visible: true, weight: 5, minWidth: 110, maxWidth: 280 },
  { key: 'uniqueCode', label: '唯一码', width: 190, visible: true, weight: 5, minWidth: 140, maxWidth: 300 },
  { key: 'uidCode', label: 'UID码', width: 180, visible: true, weight: 5, minWidth: 140, maxWidth: 300, fill: true }
]

const invCodeStockCols = useListColumns({
  storageKey: 'spd-inv-code-stock-cols-v1',
  defaults: INVCODESTOCK_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const invCodeStockTableRef = invCodeStockCols.tableRef
const fillHeightInvCodeStock = useFillHeightTable({ tableRef: invCodeStockTableRef })
const isInvCodeStockColVisible = (key: string) => invCodeStockCols.isColumnVisible(key)
const invCodeStockColBinding = (key: string) => invCodeStockCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const invCodeStockColSettingsAnchorRef = ref<HTMLElement | null>(null)
const invCodeStockColSettingsPopRef = ref<HTMLElement | null>(null)
const invCodeStockColSettingsPop = useColSettingsPopover({
  open: invCodeStockCols.settingsOpen,
  anchorRef: invCodeStockColSettingsAnchorRef,
  popRef: invCodeStockColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const INVQUOTASTOCK_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'warehouseName', label: '库房', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 230 },
  { key: 'deptName', label: '科室', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'packageCode', label: '定数包编码', width: 150, visible: true, weight: 4, minWidth: 120, maxWidth: 230 },
  { key: 'packageUniqueCode', label: '定数包唯一码', width: 200, visible: true, weight: 5, minWidth: 140, maxWidth: 320 },
  { key: 'packageName', label: '定数包名称', width: 190, visible: true, flexible: true, idealWidth: 260, weight: 7, minWidth: 130, maxWidth: 420 },
  { key: 'templateVersion', label: '模板版本', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'productCode', label: '商品编码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 220 },
  { key: 'productName', label: '商品名称', width: 180, visible: true, flexible: true, idealWidth: 260, weight: 7, minWidth: 130, maxWidth: 420 },
  { key: 'spec', label: '规格型号', width: 150, visible: true, flexible: true, idealWidth: 190, weight: 5, minWidth: 104, maxWidth: 280 },
  { key: 'registrationNo', label: '注册证号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'baseUnitPrice', label: '基本单位单价', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'baseUnit', label: '基本单位', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'packageQty', label: '定数包数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'packageQtyTotal', label: '包内数量合计', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'looseQty', label: '散货数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'manufacturer', label: '厂家', width: 160, visible: true, flexible: true, idealWidth: 260, weight: 6, minWidth: 104, maxWidth: 400 },
  { key: 'supplierName', label: '供应商', width: 160, visible: true, weight: 5, minWidth: 110, maxWidth: 280, fill: true }
]

const invQuotaStockCols = useListColumns({
  storageKey: 'spd-inv-quota-stock-cols-v1',
  defaults: INVQUOTASTOCK_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const invQuotaStockTableRef = invQuotaStockCols.tableRef
const fillHeightInvQuotaStock = useFillHeightTable({ tableRef: invQuotaStockTableRef })
const isInvQuotaStockColVisible = (key: string) => invQuotaStockCols.isColumnVisible(key)
const invQuotaStockColBinding = (key: string) => invQuotaStockCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const invQuotaStockColSettingsAnchorRef = ref<HTMLElement | null>(null)
const invQuotaStockColSettingsPopRef = ref<HTMLElement | null>(null)
const invQuotaStockColSettingsPop = useColSettingsPopover({
  open: invQuotaStockCols.settingsOpen,
  anchorRef: invQuotaStockColSettingsAnchorRef,
  popRef: invQuotaStockColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const INVBALANCE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'warehouseName', label: '库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'deptName', label: '科室', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'productCode', label: '商品编码', width: 150, visible: true, weight: 3, minWidth: 120, maxWidth: 230 },
  { key: 'productName', label: '商品名称', width: 200, visible: true, flexible: true, idealWidth: 280, weight: 8, minWidth: 130, maxWidth: 460 },
  { key: 'spec', label: '规格型号', width: 160, visible: true, flexible: true, idealWidth: 190, weight: 5, minWidth: 104, maxWidth: 280 },
  { key: 'registrationNo', label: '注册证号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'unitPrice', label: '单价', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'unit', label: '单位', width: 90, visible: true, weight: 2, minWidth: 56, maxWidth: 130 },
  { key: 'quantity', label: '数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'manufacturer', label: '厂家', width: 170, visible: true, flexible: true, idealWidth: 260, weight: 6, minWidth: 104, maxWidth: 400 },
  { key: 'supplierName', label: '供应商', width: 170, visible: true, weight: 5, minWidth: 110, maxWidth: 280 },
  { key: 'updateTime', label: '更新时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200, fill: true }
]

const invBalanceCols = useListColumns({
  storageKey: 'spd-inv-balance-cols-v1',
  defaults: INVBALANCE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const invBalanceTableRef = invBalanceCols.tableRef
const fillHeightInvBalance = useFillHeightTable({ tableRef: invBalanceTableRef })
const isInvBalanceColVisible = (key: string) => invBalanceCols.isColumnVisible(key)
const balanceSortFields: Record<string, string> = { spec: 'specModel', quantity: 'qty', manufacturer: 'manufacturerName' }
const invBalanceColBinding = (key: string) => ({
  ...invBalanceCols.columnBinding(key),
  prop: balanceSortFields[key] ?? key,
  sortable: 'custom' as const,
  sortOrders: ['ascending', 'descending'] as ('ascending' | 'descending')[]
})

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const invBalanceColSettingsAnchorRef = ref<HTMLElement | null>(null)
const invBalanceColSettingsPopRef = ref<HTMLElement | null>(null)
const invBalanceColSettingsPop = useColSettingsPopover({
  open: invBalanceCols.settingsOpen,
  anchorRef: invBalanceColSettingsAnchorRef,
  popRef: invBalanceColSettingsPopRef
})

</script>

<template><section class="purchase-page inventory-page spd-unified-list" :class="{ 'price-adjust-page': mode === 'price' }">
    <InventoryEventLedger v-if="isInventoryTransactionLedger" />

    <MdPageHeader
      v-else-if="mode === 'price'"
      crumb="结算与财务"
      :title="title"
      :loading="loading"
      @refresh="loadData"
    />

    <MdPageHeader
      v-else
      crumb="供应链业务"
      :title="title"
      :loading="isInventoryManagement && inventoryTab === 'loose' ? looseStockLoading : loading"
      @refresh="loadData"
    />

    <section v-if="isInventoryManagement" class="inventory-workspace">
      <div class="subnav-tabs inventory-query-tabs" role="tablist" aria-label="库存查询类型">
        <button
          v-for="tab in inventoryTabs"
          :key="tab.key"
          type="button"
          role="tab"
          :aria-selected="inventoryTab === tab.key"
          :class="{ active: inventoryTab === tab.key }"
          @click="changeInventoryTab(tab.key)"
        >
          {{ tab.label }}
        </button>
      </div>

      <!-- 库存汇总查询 -->
      <template v-if="inventoryTab === 'summary'">
        <SpdFilterBar role="search" @submit="searchInventory()" @reset="searchInventory(true)">
          <label><span>库房</span><input v-model.trim="query.warehouseName" class="md-input" placeholder="模糊查询库房" /></label>
          <label><span>科室</span><input v-model.trim="query.deptName" class="md-input" placeholder="科室名称" /></label>
          <label><span>商品编码</span><input v-model.trim="query.productCode" class="md-input" placeholder="商品编码" /></label>
          <label><span>商品名称</span><input v-model.trim="query.productName" class="md-input" placeholder="商品名称" /></label>
          <label><span>厂家</span><input v-model.trim="query.manufacturerName" class="md-input" placeholder="厂家名称" /></label>
          <label><span>供应商</span><input v-model.trim="query.supplierName" class="md-input" placeholder="供应商名称" /></label>
        </SpdFilterBar>

                <MdDataTableCard>
          <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" ref="invBalanceColSettingsAnchorRef"
             
             
              @click="invBalanceCols.settingsOpen.value = !invBalanceCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="invBalanceCols.settingsOpen.value"
ref="invBalanceColSettingsPopRef"
:class="{ 'is-align-right': invBalanceColSettingsPop.align.value === 'right', 'is-align-up': invBalanceColSettingsPop.vertical.value === 'up' }"
:style="invBalanceColSettingsPop.popStyle.value"
:columns="invBalanceCols.columns.value"
:visible-column-count="invBalanceCols.visibleColumnCount.value"
@toggle="invBalanceCols.setColumnVisible"
@move="invBalanceCols.moveColumn"
@reset="invBalanceCols.resetColumns()"
@confirm="invBalanceCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="invBalanceTableRef"
              :data="balances"
              :default-sort="balanceSort"
              @sort-change="changeBalanceSort"
              border
              stripe
              class="ulc-table is-sticky inventory-balance-sort-table"
              :max-height="fillHeightInvBalance.maxHeight"
              style="width: 100%"
              :empty-text="'暂无库存汇总数据'"
              @header-dragend="(width: number, oldWidth: number, column: any) => invBalanceCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="warehouseName"
                v-if="isInvBalanceColVisible('warehouseName')"
                label="库房"
                v-bind="invBalanceColBinding('warehouseName')"
              >
                <template #header>
                  <span class="ulc-th-text">库房</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="deptName"
                v-if="isInvBalanceColVisible('deptName')"
                label="科室"
                v-bind="invBalanceColBinding('deptName')"
              >
                <template #header>
                  <span class="ulc-th-text">科室</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.deptName || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="productCode"
                v-if="isInvBalanceColVisible('productCode')"
                label="商品编码"
                v-bind="invBalanceColBinding('productCode')"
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
                v-if="isInvBalanceColVisible('productName')"
                label="商品名称"
                v-bind="invBalanceColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="spec"
                v-if="isInvBalanceColVisible('spec')"
                label="规格型号"
                v-bind="invBalanceColBinding('spec')"
              >
                <template #header>
                  <span class="ulc-th-text">规格型号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.specModel || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="registrationNo"
                v-if="isInvBalanceColVisible('registrationNo')"
                label="注册证号"
                v-bind="invBalanceColBinding('registrationNo')"
              >
                <template #header>
                  <span class="ulc-th-text">注册证号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.registrationNo || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="unitPrice"
                v-if="isInvBalanceColVisible('unitPrice')"
                label="单价"
                v-bind="invBalanceColBinding('unitPrice')"
              >
                <template #header>
                  <span class="ulc-th-text">单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.unitPrice).toFixed(6) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="unit"
                v-if="isInvBalanceColVisible('unit')"
                label="单位"
                v-bind="invBalanceColBinding('unit')"
              >
                <template #header>
                  <span class="ulc-th-text">单位</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.unit || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="quantity"
                v-if="isInvBalanceColVisible('quantity')"
                label="数量"
                v-bind="invBalanceColBinding('quantity')"
              >
                <template #header>
                  <span class="ulc-th-text">数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">{{ row.qty }}<small v-if="Number(row.initialQty) > 0">（期初 {{ row.initialQty }}）</small></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="amount"
                v-if="isInvBalanceColVisible('amount')"
                label="金额"
                v-bind="invBalanceColBinding('amount')"
              >
                <template #header>
                  <span class="ulc-th-text">金额</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.amount).toFixed(2) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="manufacturer"
                v-if="isInvBalanceColVisible('manufacturer')"
                label="厂家"
                v-bind="invBalanceColBinding('manufacturer')"
              >
                <template #header>
                  <span class="ulc-th-text">厂家</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.manufacturerName || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="supplierName"
                v-if="isInvBalanceColVisible('supplierName')"
                label="供应商"
                v-bind="invBalanceColBinding('supplierName')"
              >
                <template #header>
                  <span class="ulc-th-text">供应商</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.supplierName || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="updateTime"
                v-if="isInvBalanceColVisible('updateTime')"
                label="更新时间"
                v-bind="invBalanceColBinding('updateTime')"
              >
                <template #header>
                  <span class="ulc-th-text">更新时间</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.updateTime || '-' }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无库存汇总数据" />
              </template>
            </el-table>
          </div>
        <template #pagination>
          <MdPagination
            :page="inventoryPagination.balances.page"
            :total-pages="Math.max(1, Math.ceil(inventoryPagination.balances.total / Math.max(inventoryPagination.balances.size, 1)))"
            :total="inventoryPagination.balances.total"
            :size="inventoryPagination.balances.size"
            :loading="loading"
            @update:page="changeInventoryPage('balances', $event)"
            @update:size="changeInventoryPageSize('balances', $event)"
          />
        </template>
      </MdDataTableCard>
      </template>

      <!-- 定数包库存查询 -->
      <template v-else-if="inventoryTab === 'quota'">
        <SpdFilterBar role="search" @submit="searchInventory()" @reset="searchInventory(true)">
          <label><span>库房</span><input v-model.trim="quotaQuery.warehouseName" class="md-input" placeholder="模糊查询库房" /></label>
          <label><span>科室</span><input v-model.trim="quotaQuery.deptName" class="md-input" placeholder="科室名称" /></label>
          <label><span>定数包名称</span><input v-model.trim="quotaQuery.packageName" class="md-input" placeholder="定数包名称" /></label>
          <label><span>商品名称</span><input v-model.trim="quotaQuery.productName" class="md-input" placeholder="商品名称" /></label>
        </SpdFilterBar>

                <MdDataTableCard>
          <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" ref="invQuotaStockColSettingsAnchorRef"
             
             
              @click="invQuotaStockCols.settingsOpen.value = !invQuotaStockCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="invQuotaStockCols.settingsOpen.value"
ref="invQuotaStockColSettingsPopRef"
:class="{ 'is-align-right': invQuotaStockColSettingsPop.align.value === 'right', 'is-align-up': invQuotaStockColSettingsPop.vertical.value === 'up' }"
:style="invQuotaStockColSettingsPop.popStyle.value"
:columns="invQuotaStockCols.columns.value"
:visible-column-count="invQuotaStockCols.visibleColumnCount.value"
@toggle="invQuotaStockCols.setColumnVisible"
@move="invQuotaStockCols.moveColumn"
@reset="invQuotaStockCols.resetColumns()"
@confirm="invQuotaStockCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="invQuotaStockTableRef"
              :data="quotaStockRows"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightInvQuotaStock.maxHeight"
              style="width: 100%"
              :empty-text="'暂无定数包库存'"
              @header-dragend="(width: number, oldWidth: number, column: any) => invQuotaStockCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="warehouseName"
                v-if="isInvQuotaStockColVisible('warehouseName')"
                label="库房"
                v-bind="invQuotaStockColBinding('warehouseName')"
              >
                <template #header>
                  <span class="ulc-th-text">库房</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="deptName"
                v-if="isInvQuotaStockColVisible('deptName')"
                label="科室"
                v-bind="invQuotaStockColBinding('deptName')"
              >
                <template #header>
                  <span class="ulc-th-text">科室</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.deptName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageCode"
                v-if="isInvQuotaStockColVisible('packageCode')"
                label="定数包编码"
                v-bind="invQuotaStockColBinding('packageCode')"
              >
                <template #header>
                  <span class="ulc-th-text">定数包编码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.packageCode }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageUniqueCode"
                v-if="isInvQuotaStockColVisible('packageUniqueCode')"
                label="定数包唯一码"
                v-bind="invQuotaStockColBinding('packageUniqueCode')"
              >
                <template #header>
                  <span class="ulc-th-text">定数包唯一码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text"><SpdButton tone="primary" size="small" v-if="row.packageUniqueCodes && row.packageUniqueCodes.length > 1"
                    @click="openQuotaCodes(row.packageUniqueCodes)">
          查看 {{ row.packageUniqueCodes.length }} 个唯一码
        </SpdButton>
                  <span v-else>{{ row.packageUniqueCodes?.[0] || '—' }}</span></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageName"
                v-if="isInvQuotaStockColVisible('packageName')"
                label="定数包名称"
                v-bind="invQuotaStockColBinding('packageName')"
              >
                <template #header>
                  <span class="ulc-th-text">定数包名称</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.packageName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="templateVersion"
                v-if="isInvQuotaStockColVisible('templateVersion')"
                label="模板版本"
                v-bind="invQuotaStockColBinding('templateVersion')"
              >
                <template #header>
                  <span class="ulc-th-text">模板版本</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.templateVersion ?? '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="productCode"
                v-if="isInvQuotaStockColVisible('productCode')"
                label="商品编码"
                v-bind="invQuotaStockColBinding('productCode')"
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
                v-if="isInvQuotaStockColVisible('productName')"
                label="商品名称"
                v-bind="invQuotaStockColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productName || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="spec"
                v-if="isInvQuotaStockColVisible('spec')"
                label="规格型号"
                v-bind="invQuotaStockColBinding('spec')"
              >
                <template #header>
                  <span class="ulc-th-text">规格型号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.specModel || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="registrationNo"
                v-if="isInvQuotaStockColVisible('registrationNo')"
                label="注册证号"
                v-bind="invQuotaStockColBinding('registrationNo')"
              >
                <template #header>
                  <span class="ulc-th-text">注册证号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.registrationNo || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="baseUnitPrice"
                v-if="isInvQuotaStockColVisible('baseUnitPrice')"
                label="基本单位单价"
                v-bind="invQuotaStockColBinding('baseUnitPrice')"
              >
                <template #header>
                  <span class="ulc-th-text">基本单位单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.unitPrice).toFixed(6) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="baseUnit"
                v-if="isInvQuotaStockColVisible('baseUnit')"
                label="基本单位"
                v-bind="invQuotaStockColBinding('baseUnit')"
              >
                <template #header>
                  <span class="ulc-th-text">基本单位</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.unit || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageQty"
                v-if="isInvQuotaStockColVisible('packageQty')"
                label="定数包数量"
                v-bind="invQuotaStockColBinding('packageQty')"
              >
                <template #header>
                  <span class="ulc-th-text">定数包数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">{{ row.packageCount }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="packageQtyTotal"
                v-if="isInvQuotaStockColVisible('packageQtyTotal')"
                label="包内数量合计"
                v-bind="invQuotaStockColBinding('packageQtyTotal')"
              >
                <template #header>
                  <span class="ulc-th-text">包内数量合计</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.packageQty ?? '-' }}<small v-if="Number(row.initialQty) > 0">（期初 {{ row.initialQty }}）</small></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="looseQty"
                v-if="isInvQuotaStockColVisible('looseQty')"
                label="散货数量"
                v-bind="invQuotaStockColBinding('looseQty')"
              >
                <template #header>
                  <span class="ulc-th-text">散货数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">{{ row.looseQty }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="amount"
                v-if="isInvQuotaStockColVisible('amount')"
                label="金额"
                v-bind="invQuotaStockColBinding('amount')"
              >
                <template #header>
                  <span class="ulc-th-text">金额</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.amount).toFixed(2) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="manufacturer"
                v-if="isInvQuotaStockColVisible('manufacturer')"
                label="厂家"
                v-bind="invQuotaStockColBinding('manufacturer')"
              >
                <template #header>
                  <span class="ulc-th-text">厂家</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.manufacturerName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="supplierName"
                v-if="isInvQuotaStockColVisible('supplierName')"
                label="供应商"
                v-bind="invQuotaStockColBinding('supplierName')"
              >
                <template #header>
                  <span class="ulc-th-text">供应商</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.supplierName }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无定数包库存" />
              </template>
            </el-table>
          </div>
        <template #pagination>
          <MdPagination
            :page="inventoryPagination.quotaStock.page"
            :total-pages="Math.max(1, Math.ceil(inventoryPagination.quotaStock.total / Math.max(inventoryPagination.quotaStock.size, 1)))"
            :total="inventoryPagination.quotaStock.total"
            :size="inventoryPagination.quotaStock.size"
            :loading="loading"
            @update:page="changeInventoryPage('quotaStock', $event)"
            @update:size="changeInventoryPageSize('quotaStock', $event)"
          />
        </template>
      </MdDataTableCard>
      </template>

      <!-- 唯一码查询 -->
      <template v-else-if="inventoryTab === 'unique'">
        <SpdFilterBar role="search" @submit="searchInventory()" @reset="searchInventory(true)">
          <label><span>科室</span><input v-model.trim="codeQuery.deptName" class="md-input" placeholder="科室名称" /></label>
          <label><span>库房</span><input v-model.trim="codeQuery.warehouseName" class="md-input" placeholder="库房名称" /></label>
          <label><span>商品编码</span><input v-model.trim="codeQuery.productCode" class="md-input" placeholder="商品编码" /></label>
          <label><span>商品名称</span><input v-model.trim="codeQuery.productName" class="md-input" placeholder="商品名称" /></label>
          <label><span>批号</span><input v-model.trim="codeQuery.batchNo" class="md-input" placeholder="系统批号" /></label>
          <label><span>唯一码</span><input v-model.trim="codeQuery.uniqueCode" class="md-input" placeholder="唯一码" /></label>
          <label><span>UID码</span><input v-model.trim="codeQuery.udiCode" class="md-input" placeholder="UID码" /></label>
        </SpdFilterBar>

                <MdDataTableCard>
          <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" ref="invCodeStockColSettingsAnchorRef"
             
             
              @click="invCodeStockCols.settingsOpen.value = !invCodeStockCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="invCodeStockCols.settingsOpen.value"
ref="invCodeStockColSettingsPopRef"
:class="{ 'is-align-right': invCodeStockColSettingsPop.align.value === 'right', 'is-align-up': invCodeStockColSettingsPop.vertical.value === 'up' }"
:style="invCodeStockColSettingsPop.popStyle.value"
:columns="invCodeStockCols.columns.value"
:visible-column-count="invCodeStockCols.visibleColumnCount.value"
@toggle="invCodeStockCols.setColumnVisible"
@move="invCodeStockCols.moveColumn"
@reset="invCodeStockCols.resetColumns()"
@confirm="invCodeStockCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="invCodeStockTableRef"
              :data="codeStockRows"
              border
              stripe
              scrollbar-always-on
              class="ulc-table is-sticky"
              :max-height="fillHeightInvCodeStock.maxHeight"
              style="width: 100%"
              :empty-text="'暂无唯一码库存'"
              @header-dragend="(width: number, oldWidth: number, column: any) => invCodeStockCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="deptName"
                v-if="isInvCodeStockColVisible('deptName')"
                label="科室"
                v-bind="invCodeStockColBinding('deptName')"
              >
                <template #header>
                  <span class="ulc-th-text">科室</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.deptName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="warehouseName"
                v-if="isInvCodeStockColVisible('warehouseName')"
                label="库房"
                v-bind="invCodeStockColBinding('warehouseName')"
              >
                <template #header>
                  <span class="ulc-th-text">库房</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="productCode"
                v-if="isInvCodeStockColVisible('productCode')"
                label="商品编码"
                v-bind="invCodeStockColBinding('productCode')"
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
                v-if="isInvCodeStockColVisible('productName')"
                label="商品名称"
                v-bind="invCodeStockColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="spec"
                v-if="isInvCodeStockColVisible('spec')"
                label="规格型号"
                v-bind="invCodeStockColBinding('spec')"
              >
                <template #header>
                  <span class="ulc-th-text">规格型号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.specModel || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="registrationNo"
                v-if="isInvCodeStockColVisible('registrationNo')"
                label="注册证号"
                v-bind="invCodeStockColBinding('registrationNo')"
              >
                <template #header>
                  <span class="ulc-th-text">注册证号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.registrationNo || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="batchNo"
                v-if="isInvCodeStockColVisible('batchNo')"
                label="批号"
                v-bind="invCodeStockColBinding('batchNo')"
              >
                <template #header>
                  <span class="ulc-th-text">批号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.batchNo }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="systemBatch"
                v-if="isInvCodeStockColVisible('systemBatch')"
                label="批次"
                v-bind="invCodeStockColBinding('systemBatch')"
              >
                <template #header>
                  <span class="ulc-th-text">批次</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productionBatchNo }}<small v-if="Number(row.initialStock) === 1"> · 期初</small></span>
                </template>
              </el-table-column>
              <el-table-column v-if="isInvCodeStockColVisible('ownershipType')" column-key="ownershipType" label="批次货权来源" v-bind="invCodeStockColBinding('ownershipType')">
                <template #default="{ row }">{{ batchOwnershipLabel(row.ownershipType) }}</template>
              </el-table-column>
              <el-table-column v-if="isInvCodeStockColVisible('settlementMode')" column-key="settlementMode" label="结算节点" v-bind="invCodeStockColBinding('settlementMode')">
                <template #default="{ row }">{{ settlementPointLabel(row.settlementMode) }}</template>
              </el-table-column>
              <el-table-column
                column-key="unitPrice"
                v-if="isInvCodeStockColVisible('unitPrice')"
                label="单价"
                v-bind="invCodeStockColBinding('unitPrice')"
              >
                <template #header>
                  <span class="ulc-th-text">单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.unitPrice).toFixed(6) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="unit"
                v-if="isInvCodeStockColVisible('unit')"
                label="单位"
                v-bind="invCodeStockColBinding('unit')"
              >
                <template #header>
                  <span class="ulc-th-text">单位</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.unit || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="quantity"
                v-if="isInvCodeStockColVisible('quantity')"
                label="数量"
                v-bind="invCodeStockColBinding('quantity')"
              >
                <template #header>
                  <span class="ulc-th-text">数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">{{ row.qty }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="amount"
                v-if="isInvCodeStockColVisible('amount')"
                label="金额"
                v-bind="invCodeStockColBinding('amount')"
              >
                <template #header>
                  <span class="ulc-th-text">金额</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.amount).toFixed(2) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="manufacturer"
                v-if="isInvCodeStockColVisible('manufacturer')"
                label="厂家"
                v-bind="invCodeStockColBinding('manufacturer')"
              >
                <template #header>
                  <span class="ulc-th-text">厂家</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.manufacturerName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="supplierName"
                v-if="isInvCodeStockColVisible('supplierName')"
                label="供应商"
                v-bind="invCodeStockColBinding('supplierName')"
              >
                <template #header>
                  <span class="ulc-th-text">供应商</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.supplierName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="uniqueCode"
                v-if="isInvCodeStockColVisible('uniqueCode')"
                label="唯一码"
                v-bind="invCodeStockColBinding('uniqueCode')"
              >
                <template #header>
                  <span class="ulc-th-text">唯一码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.uniqueCode }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="uidCode"
                v-if="isInvCodeStockColVisible('uidCode')"
                label="UID码"
                v-bind="invCodeStockColBinding('uidCode')"
              >
                <template #header>
                  <span class="ulc-th-text">UID码</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.udiCode }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无唯一码库存" />
              </template>
            </el-table>
          </div>
        <template #pagination>
          <MdPagination
            :page="inventoryPagination.codeStock.page"
            :total-pages="Math.max(1, Math.ceil(inventoryPagination.codeStock.total / Math.max(inventoryPagination.codeStock.size, 1)))"
            :total="inventoryPagination.codeStock.total"
            :size="inventoryPagination.codeStock.size"
            :loading="loading"
            @update:page="changeInventoryPage('codeStock', $event)"
            @update:size="changeInventoryPageSize('codeStock', $event)"
          />
        </template>
      </MdDataTableCard>
      </template>
      <template v-else-if="inventoryTab === 'loose'">
        <SpdFilterBar role="search" aria-label="可用散货查询" @submit="searchInventory()" @reset="searchInventory(true)">
          <label><span>库房</span><input v-model.trim="looseQuery.warehouseName" placeholder="中心库或一级库" /></label>
          <label><span>商品编码</span><input v-model.trim="looseQuery.productCode" /></label>
          <label><span>商品名称</span><input v-model.trim="looseQuery.productName" /></label>
          <label><span>系统批次</span><input v-model.trim="looseQuery.systemBatchNo" /></label>
        </SpdFilterBar>
                <MdDataTableCard>
          <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" ref="invLooseStockColSettingsAnchorRef"
             
             
              @click="invLooseStockCols.settingsOpen.value = !invLooseStockCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="invLooseStockCols.settingsOpen.value"
ref="invLooseStockColSettingsPopRef"
:class="{ 'is-align-right': invLooseStockColSettingsPop.align.value === 'right', 'is-align-up': invLooseStockColSettingsPop.vertical.value === 'up' }"
:style="invLooseStockColSettingsPop.popStyle.value"
:columns="invLooseStockCols.columns.value"
:visible-column-count="invLooseStockCols.visibleColumnCount.value"
@toggle="invLooseStockCols.setColumnVisible"
@move="invLooseStockCols.moveColumn"
@reset="invLooseStockCols.resetColumns()"
@confirm="invLooseStockCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="invLooseStockTableRef"
              :data="looseStockRows"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightInvLooseStock.maxHeight"
              style="width: 100%"
              :empty-text="'暂无散货库存'"
              @header-dragend="(width: number, oldWidth: number, column: any) => invLooseStockCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="warehouseName"
                v-if="isInvLooseStockColVisible('warehouseName')"
                label="库房"
                v-bind="invLooseStockColBinding('warehouseName')"
              >
                <template #header>
                  <span class="ulc-th-text">库房</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="locationCode"
                v-if="isInvLooseStockColVisible('locationCode')"
                label="货位"
                v-bind="invLooseStockColBinding('locationCode')"
              >
                <template #default="{ row }">{{ row.locationCode || '未指定' }}</template>
              </el-table-column>
              <el-table-column
                column-key="productCode"
                v-if="isInvLooseStockColVisible('productCode')"
                label="商品编码"
                v-bind="invLooseStockColBinding('productCode')"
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
                v-if="isInvLooseStockColVisible('productName')"
                label="商品名称"
                v-bind="invLooseStockColBinding('productName')"
              >
                <template #header>
                  <span class="ulc-th-text">商品名称</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productName }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="spec"
                v-if="isInvLooseStockColVisible('spec')"
                label="规格型号"
                v-bind="invLooseStockColBinding('spec')"
              >
                <template #header>
                  <span class="ulc-th-text">规格型号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.specModel || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="manufacturer"
                v-if="isInvLooseStockColVisible('manufacturer')"
                label="厂家"
                v-bind="invLooseStockColBinding('manufacturer')"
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
                v-if="isInvLooseStockColVisible('unit')"
                label="单位"
                v-bind="invLooseStockColBinding('unit')"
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
                v-if="isInvLooseStockColVisible('unitPrice')"
                label="单价"
                v-bind="invLooseStockColBinding('unitPrice')"
              >
                <template #header>
                  <span class="ulc-th-text">单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">{{ row.unitPrice == null ? '—' : Number(row.unitPrice).toFixed(6) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="systemBatch"
                v-if="isInvLooseStockColVisible('systemBatch')"
                label="系统批次"
                v-bind="invLooseStockColBinding('systemBatch')"
              >
                <template #header>
                  <span class="ulc-th-text">系统批次</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.systemBatchNo }}<small v-if="Number(row.initialStock) === 1"> · 期初</small></span>
                </template>
              </el-table-column>
              <el-table-column v-if="isInvLooseStockColVisible('ownershipType')" column-key="ownershipType" label="批次货权来源" v-bind="invLooseStockColBinding('ownershipType')">
                <template #default="{ row }">{{ batchOwnershipLabel(row.ownershipType) }}</template>
              </el-table-column>
              <el-table-column v-if="isInvLooseStockColVisible('settlementMode')" column-key="settlementMode" label="结算节点" v-bind="invLooseStockColBinding('settlementMode')">
                <template #default="{ row }">{{ settlementPointLabel(row.settlementMode) }}</template>
              </el-table-column>
              <el-table-column
                column-key="productionBatch"
                v-if="isInvLooseStockColVisible('productionBatch')"
                label="生产批号"
                v-bind="invLooseStockColBinding('productionBatch')"
              >
                <template #header>
                  <span class="ulc-th-text">生产批号</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.productionBatchNo || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="expireDate"
                v-if="isInvLooseStockColVisible('expireDate')"
                label="有效期"
                v-bind="invLooseStockColBinding('expireDate')"
              >
                <template #header>
                  <span class="ulc-th-text">有效期</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.expireDate || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="availableQty"
                v-if="isInvLooseStockColVisible('availableQty')"
                label="可用数量"
                v-bind="invLooseStockColBinding('availableQty')"
              >
                <template #header>
                  <span class="ulc-th-text">可用数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">{{ row.availableQty }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无散货库存" />
              </template>
            </el-table>
          </div>
        <template #pagination>
          <MdPagination
            :page="inventoryPagination.looseStock.page"
            :total-pages="Math.max(1, Math.ceil(inventoryPagination.looseStock.total / Math.max(inventoryPagination.looseStock.size, 1)))"
            :total="inventoryPagination.looseStock.total"
            :size="inventoryPagination.looseStock.size"
            :loading="looseStockLoading"
            @update:page="changeInventoryPage('looseStock', $event)"
            @update:size="changeInventoryPageSize('looseStock', $event)"
          />
        </template>
      </MdDataTableCard>
      </template>
    </section>

    <section v-if="mode === 'stocktaking'" class="hospital-catalog-panel stocktaking-workspace stocktaking-workspace-flat">
      <MdDataTableCard>
        <template #toolbar>
          <JobWatchDialog loss />
          <SpdButton label="新增盘点表" tone="primary" class="stocktaking-create-btn" @click="openStocktakingSheet">
            <template #icon><Plus :size="16" /></template>
          </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" ref="invStocktakingColSettingsAnchorRef"
           
           
            @click="invStocktakingCols.settingsOpen.value = !invStocktakingCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="invStocktakingCols.settingsOpen.value"
ref="invStocktakingColSettingsPopRef"
:class="{ 'is-align-right': invStocktakingColSettingsPop.align.value === 'right', 'is-align-up': invStocktakingColSettingsPop.vertical.value === 'up' }"
:style="invStocktakingColSettingsPop.popStyle.value"
:columns="invStocktakingCols.columns.value"
:visible-column-count="invStocktakingCols.visibleColumnCount.value"
@toggle="invStocktakingCols.setColumnVisible"
@move="invStocktakingCols.moveColumn"
@reset="invStocktakingCols.resetColumns()"
@confirm="invStocktakingCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="invStocktakingTableRef"
            :data="stocktakingRows"
            row-key="stocktakingNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightInvStocktaking.maxHeight"
            style="width: 100%"
            :empty-text="'暂无盘点表'"
            @header-dragend="(width: number, oldWidth: number, column: any) => invStocktakingCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="stocktakingNo"
              v-if="isInvStocktakingColVisible('stocktakingNo')"
              label="盘点单号"
              v-bind="invStocktakingColBinding('stocktakingNo')"
            >
              <template #header>
                <span class="ulc-th-text">盘点单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.stocktakingNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="warehouseName"
              v-if="isInvStocktakingColVisible('warehouseName')"
              label="库房"
              v-bind="invStocktakingColBinding('warehouseName')"
            >
              <template #header>
                <span class="ulc-th-text">库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="deptName"
              v-if="isInvStocktakingColVisible('deptName')"
              label="科室"
              v-bind="invStocktakingColBinding('deptName')"
            >
              <template #header>
                <span class="ulc-th-text">科室</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.deptName || '—' }}{{ row.deptCode ? '（' + row.deptCode + '）' : '' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="stocktakingType"
              v-if="isInvStocktakingColVisible('stocktakingType')"
              label="类型"
              v-bind="invStocktakingColBinding('stocktakingType')"
            >
              <template #header>
                <span class="ulc-th-text">类型</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip tone="neutral" size="sm" :label="row.blind ? '盲盘' : row.stocktakingType || '—'" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="diffQty"
              v-if="isInvStocktakingColVisible('diffQty')"
              label="差异"
              v-bind="invStocktakingColBinding('diffQty')"
            >
              <template #header>
                <span class="ulc-th-text">差异</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip size="sm" :tone="Number(row.diffQty) < 0 ? 'danger' : Number(row.diffQty) > 0 ? 'success' : 'neutral'"
                  :label="row.diffQty == null ? '—' : Number(row.diffQty) > 0 ? '+' + row.diffQty : String(row.diffQty)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isInvStocktakingColVisible('status')"
              label="状态"
              v-bind="invStocktakingColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="stocktakingTone(row.status)" dot size="sm" :label="sheetLabel(row.status)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="reason"
              v-if="isInvStocktakingColVisible('reason')"
              label="原因"
              v-bind="invStocktakingColBinding('reason')"
            >
              <template #header>
                <span class="ulc-th-text">原因</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.reason || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isInvStocktakingColVisible('createTime')"
              label="创建时间"
              v-bind="invStocktakingColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">创建时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isInvStocktakingColVisible('actions')"
              label="操作"
              v-bind="invStocktakingColBinding('actions')"
              :fixed="invStocktakingActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button @click="openStocktakingDetail(String(row.stocktakingNo))" class="ulc-action" type="button">
                  <Eye :size="15" /> {{ row.status === 'pending' ? '复核' : row.status === 'draft' ? '编辑' : '明细' }}
                </button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无盘点表" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="inventoryPagination.stocktaking.page"
            :total-pages="Math.max(1, Math.ceil(inventoryPagination.stocktaking.total / Math.max(inventoryPagination.stocktaking.size, 1)))"
            :total="inventoryPagination.stocktaking.total"
            :size="inventoryPagination.stocktaking.size"
            :loading="loading"
            @update:page="changeInventoryPage('stocktaking', $event)"
            @update:size="changeInventoryPageSize('stocktaking', $event)"
          />
        </template>
      </MdDataTableCard>
    </section>

    <section v-if="mode === 'price'" class="hospital-catalog-panel price-adjust-panel">
      <SpdFilterBar>
        <label><span>系统批次</span><input v-model="priceForm.systemBatchNo" /></label>
        <label><span>新批次单价</span><input v-model.number="priceForm.newUnitPrice" type="number" min="0.000001" step="0.000001" /></label>
        <label class="wide-field"><span>调价原因</span><input v-model="priceForm.reason" /></label>
        <template #actions>
          <PriceImportDialog v-if="auth.canWrite('batch-price-adjustment')" @saved="loadData()" />
          <SpdButton v-if="auth.canWrite('batch-price-adjustment')" label="保存" tone="success" @click="submitPriceAdjustment">
            <template #icon><Save :size="18" /></template>
          </SpdButton>
        </template>
      </SpdFilterBar>
      
              <MdDataTableCard>
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" ref="invPriceAdjustColSettingsAnchorRef"
           
           
            @click="invPriceAdjustCols.settingsOpen.value = !invPriceAdjustCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="invPriceAdjustCols.settingsOpen.value"
ref="invPriceAdjustColSettingsPopRef"
:class="{ 'is-align-right': invPriceAdjustColSettingsPop.align.value === 'right', 'is-align-up': invPriceAdjustColSettingsPop.vertical.value === 'up' }"
:style="invPriceAdjustColSettingsPop.popStyle.value"
:columns="invPriceAdjustCols.columns.value"
:visible-column-count="invPriceAdjustCols.visibleColumnCount.value"
@toggle="invPriceAdjustCols.setColumnVisible"
@move="invPriceAdjustCols.moveColumn"
@reset="invPriceAdjustCols.resetColumns()"
@confirm="invPriceAdjustCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="invPriceAdjustTableRef"
            :data="priceRows"
            row-key="adjustmentNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightInvPriceAdjust.maxHeight"
            style="width: 100%"
            :empty-text="'暂无调价单'"
            @header-dragend="(width: number, oldWidth: number, column: any) => invPriceAdjustCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="adjustmentNo"
              v-if="isInvPriceAdjustColVisible('adjustmentNo')"
              label="调价单号"
              v-bind="invPriceAdjustColBinding('adjustmentNo')"
            >
              <template #header>
                <span class="ulc-th-text">调价单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.adjustmentNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="systemBatch"
              v-if="isInvPriceAdjustColVisible('systemBatch')"
              label="系统批次"
              v-bind="invPriceAdjustColBinding('systemBatch')"
            >
              <template #header>
                <span class="ulc-th-text">系统批次</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.systemBatchNo }}<small v-if="Number(row.initialStock) === 1"> · 期初</small></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="oldUnitPrice"
              v-if="isInvPriceAdjustColVisible('oldUnitPrice')"
              label="原价"
              v-bind="invPriceAdjustColBinding('oldUnitPrice')"
            >
              <template #header>
                <span class="ulc-th-text">原价</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.oldUnitPrice).toFixed(6) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="newUnitPrice"
              v-if="isInvPriceAdjustColVisible('newUnitPrice')"
              label="新价"
              v-bind="invPriceAdjustColBinding('newUnitPrice')"
            >
              <template #header>
                <span class="ulc-th-text">新价</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.newUnitPrice).toFixed(6) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="affectedQty"
              v-if="isInvPriceAdjustColVisible('affectedQty')"
              label="影响数量"
              v-bind="invPriceAdjustColBinding('affectedQty')"
            >
              <template #header>
                <span class="ulc-th-text">影响数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.affectedQty }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isInvPriceAdjustColVisible('status')"
              label="状态"
              v-bind="invPriceAdjustColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatStatusText(row.status) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="reason"
              v-if="isInvPriceAdjustColVisible('reason')"
              label="原因"
              v-bind="invPriceAdjustColBinding('reason')"
            >
              <template #header>
                <span class="ulc-th-text">原因</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.reason || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isInvPriceAdjustColVisible('createTime')"
              label="创建时间"
              v-bind="invPriceAdjustColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">创建时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isInvPriceAdjustColVisible('actions')"
              label="操作"
              v-bind="invPriceAdjustColBinding('actions')"
              :fixed="invPriceAdjustActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button v-if="row.status === 'draft' && auth.canWrite('batch-price-adjustment')" @click="approvePriceRow(String(row.adjustmentNo))" class="ulc-action is-success" type="button"><CheckCircle2 :size="14" /> 审批</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无调价单" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="inventoryPagination.price.page"
            :total-pages="Math.max(1, Math.ceil(inventoryPagination.price.total / Math.max(inventoryPagination.price.size, 1)))"
            :total="inventoryPagination.price.total"
            :size="inventoryPagination.price.size"
            :loading="loading"
            @update:page="changeInventoryPage('price', $event)"
            @update:size="changeInventoryPageSize('price', $event)"
          />
        </template>
      </MdDataTableCard>
    </section>

    <BaseModal :open="stocktakingSheetOpen" title="新增盘点表" width="1380px" body-flex
      :loading="creatingSheet" :close-on-overlay="!creatingSheet" @close="!creatingSheet && (stocktakingSheetOpen = false)">
      <template #body>
        <details ref="lossPanel" class="stocktaking-loss-panel">
          <summary>按下方盘点库房单独确认实例盘亏</summary>
          <form class="spd-modal-form-grid" @submit.prevent="confirmLoss">
            <label>
              <span>实例类型</span>
              <el-select v-model="loss.quotaPackage" class="stocktaking-loss-type" popper-class="spd-select-popper">
                <el-option label="高值" :value="false" />
                <el-option label="定数包" :value="true" />
              </el-select>
            </label>
            <label><span>唯一码或包标签</span><el-input v-model="loss.code" required /></label>
            <label>责任方<select v-model="loss.responsibility" required><option disabled value="">请选择</option><option value="hospital">医院</option><option value="department">科室</option><option value="supplier">供应商</option></select></label>
            <label><span>盘亏原因</span><el-input v-model="loss.reason" required maxlength="500" /></label>
            <SpdButton label="确认实例盘亏" tone="primary" type="submit" :disabled="loss.busy" />
          </form>
        </details>
        <form id="stocktaking-sheet-form" class="stocktaking-sheet-form" :inert="creatingSheet" @submit.prevent="submitStocktakingSheet">
          <div class="spd-modal-form-grid spd-modal-form-grid--2">
            <label>
              <span>盘点库房</span>
              <el-select v-model="stocktakingSheetForm.warehouseId" popper-class="spd-select-popper" placeholder="请选择库房" @change="changeStocktakingWarehouse">
                <el-option v-for="item in stocktakingOptions.warehouses" :key="item.warehouseId" :label="item.warehouseName + '（' + item.warehouseCode + '）'" :value="item.warehouseId" />
              </el-select>
            </label>
            <label>
              <span>盘点科室</span>
              <el-select v-model="stocktakingSheetForm.deptId" disabled popper-class="spd-select-popper"
                :placeholder="departmentUnavailable ? '所属科室未绑定或不可用' : '全院'" @change="loadStocktakingPreview">
                <el-option v-if="!departmentBound" label="全院" :value="0" />
                <el-option v-for="item in departmentChoices" :key="item.id" :label="item.label" :value="item.id" />
              </el-select>
            </label>
          </div>
          <div class="stocktaking-scope-picker">
            <div class="stocktaking-scope-head">
              <strong>选择商品范围（可多选）</strong>
              <span v-if="stocktakeControl">动态盘点 · 不锁库存</span>
              <div role="radiogroup" aria-label="盘点方式">
                <label><input v-model="stocktakingSheetForm.blind" type="radio" name="countMode" :value="false" @change="loadStocktakingPreview" />明盘</label>
                <label><input v-model="stocktakingSheetForm.blind" type="radio" name="countMode" :value="true" @change="loadStocktakingPreview" />盲盘</label>
              </div>
              <el-checkbox v-model="stocktakingSheetForm.includeZeroStock" @change="loadStocktakingPreview">
                包含零库存耗材
              </el-checkbox>
            </div>
            <div class="stocktaking-scope-options">
              <label v-for="option in stocktakingScopeOptions" :key="option.key" class="stocktaking-scope-option">
                <input
                  type="checkbox"
                  :checked="stocktakingSheetForm.scopes.includes(option.key)"
                  @change="toggleSheetScope(option.key)"
                />
                <span>{{ option.label }}</span>
              </label>
            </div>
            <div class="stocktaking-scope-selected">
              <span>已选范围：</span>
              <template v-if="selectedScopeLabels.length">
                <span v-for="label in selectedScopeLabels" :key="label" class="stocktaking-scope-chip">{{ label }}</span>
              </template>
              <em v-else>未选择任何范围</em>
            </div>
          </div>
          <div class="stocktaking-detail-scroll">
            <el-table
              v-loading="stocktakingPreviewLoading"
              :data="stocktakingSheetForm.scopes.length && !departmentUnavailable ? stocktakingPreviewRows : []"
              border
              class="ulc-table is-sticky spd-modal-el-table stocktaking-modal-table"
              max-height="420"
              style="width: 100%"
              :empty-text="departmentUnavailable ? '所属科室未绑定或不可用，请检查库房配置和科室权限'
                : !stocktakingSheetForm.scopes.length ? '选择商品范围后展示当前库存明细'
                : stocktakingSheetForm.includeZeroStock ? '所选范围暂无可盘点耗材'
                : '所选范围暂无非零库存耗材，可勾选“包含零库存耗材”'"
            >
              <el-table-column label="商品编码" min-width="130">
                <template #default="{ row }"><span class="ulc-wrap-text stocktaking-code-cell">{{ row.productCode }}</span></template>
              </el-table-column>
              <el-table-column label="商品名称" min-width="180">
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.productName }}</span></template>
              </el-table-column>
              <el-table-column label="规格型号" min-width="120">
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.specModel || '-' }}</span></template>
              </el-table-column>
              <el-table-column label="厂家" min-width="150">
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.manufacturerName || '-' }}</span></template>
              </el-table-column>
              <el-table-column label="单位" width="80" align="center">
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.unit || '-' }}</span></template>
              </el-table-column>
              <el-table-column v-if="!stocktakingSheetForm.blind" label="当前库存" width="110" align="right">
                <template #default="{ row }"><span class="ulc-number stocktaking-qty-cell">{{ row.systemQty }}</span></template>
              </el-table-column>
              <el-table-column v-if="!stocktakingSheetForm.blind" label="其中期初" width="110" align="right">
                <template #default="{ row }"><span class="ulc-number">{{ row.initialQty ?? '—' }}</span></template>
              </el-table-column>
            </el-table>
          </div>
        </form>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="creatingSheet" @click="stocktakingSheetOpen = false"></SpdButton>
        <SpdButton label="确认生成盘点明细" tone="primary" type="submit" form="stocktaking-sheet-form"
          :loading="creatingSheet" :disabled="creatingSheet || stocktakingPreviewLoading || !stocktakingPreviewRows.length">
          <template #icon><CheckCircle2 :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>
    <BaseModal :open="quotaCodesOpen" title="定数包唯一码" width="560px" @close="quotaCodesOpen = false">
      <template #body>
      <div class="quota-stock-code-list" role="region" aria-label="定数包唯一码列表" tabindex="0">
        <ul>
          <li v-for="code in selectedQuotaCodes" :key="code"><code>{{ code }}</code></li>
        </ul>
      </div>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="quotaCodesOpen = false"></SpdButton>
      </template>
    </BaseModal>
    <BaseModal :open="stocktakingDetailOpen" title="盘点明细" :subtitle="stocktakingDetailNo" width="1280px" body-flex
      :close-on-overlay="!detailBusy" @close="closeDetail()">
      <template #body>
            <p>盘点明细 · {{ sheetStatus ? sheetLabel(sheetStatus) : '加载中' }}</p>
            <p v-if="stocktakeControl && sheetStatus === 'draft'">动态盘点不锁库存。已扫码的耗材发生消耗后，系统会自动撤销对应扫码记录，请在提交前联网核对。</p>
            <p v-if="stocktakeControl && sheet?.blind && sheetStatus === 'draft'">盲盘请填写每条手录明细的责任、分类及原因。</p>
            <p v-if="stocktakeControl && consumedScans.length" role="status">已因盘中消耗自动撤销 {{ consumedScans.length }} 条扫码记录。最近一条为 {{ consumedScans[0]?.code }}，{{ consumedScans[0]?.revokeReason }}。</p>
            <p v-if="sheet?.rejectionReason">驳回原因：{{ sheet.rejectionReason }}</p>
        <div v-if="sheetStatus !== 'approved' && (hasLegacyCounts || needsNewSheet)" role="alert">
          <span v-if="hasLegacyCounts">历史实盘值仅供参考，请重新扫码。待复核单请先驳回。</span>
          <span v-if="needsNewSheet">缺少盘点时的库存基准，需重新建单。</span>
          <SpdButton label="新建复盘单" tone="primary" :disabled="detailBusy" @click="prepareRecount()" />
        </div>
        <div v-if="hasScanItems" class="stocktake-scan">
          <div v-if="sheetStatus === 'draft'" class="scan-line">
            <el-input ref="scanInput" v-model="scanText" autocomplete="off" maxlength="512"
              aria-label="扫码盘点" placeholder="扫描唯一码、定数包码或 UDI，回车核对"
              :disabled="stocktakingDetailSaving" @keydown.enter.prevent="enqueueScan" />
            <SpdButton label="扫码核对" tone="primary" :disabled="!scanText.trim() || stocktakingDetailSaving" @click="enqueueScan" />
            <span aria-live="polite">{{ scanning ? '核对中…' : scanFeedback || '扫码自动保存，定数包按包内数量累计' }}</span>
          </div>
          <div v-if="sheetStatus === 'draft' || sheetStatus === 'pending'" class="scan-line">
            <span>待处理 {{ scanQueue.length + Number(scanning) }} 条</span>
            <SpdButton label="联网核对记录" tone="neutral" :disabled="detailBusy" @click="reconcileScans()" />
            <SpdButton v-if="!sheet?.blind" label="未扫描实例" tone="neutral" :disabled="detailBusy" @click="showMissing" />
            <a href="/features/high-value-consumables" target="_blank" rel="noopener">核对收费耗材</a>
          </div>
          <div v-if="missing" class="scan-log">
            <span v-if="!missing.length">当前在库实例均已扫码</span>
            <div v-for="item in missing" :key="item.traceId">
              {{ scanRows.get(item.itemId)?.productName }} · {{ item.code }} · 数量 {{ item.qty }}
              <SpdButton v-if="sheetStatus === 'draft'" label="转实例盘亏核对" tone="neutral" size="small" :disabled="detailBusy" @click="prepareRecount(item)" />
            </div>
          </div>
          <div v-if="scanErrors.length" role="alert" class="scan-errors">
            <SpdButton label="清除提示" tone="neutral" size="small" @click="scanErrors = []" />
            <div v-for="(error, index) in scanErrors" :key="index">{{ error }}</div>
          </div>
          <details v-if="scanHistory.length">
            <summary>扫码记录（{{ scanHistory.length }}）</summary>
            <div class="scan-log">
              <div v-for="entry in scanHistory" :key="entry.scanId">
                {{ entry.code }} · {{ scanRows.get(entry.itemId)?.productName }} +{{ entry.quantity }}{{ scanRows.get(entry.itemId)?.unit }}
                <span v-if="entry.operatorId"> · 操作员 {{ entry.operatorId }} · {{ entry.scannedAt }}</span>
                <span v-if="entry.revokedAt">已撤销 · {{ entry.revokeReason }} · {{ entry.revokedAt }}</span>
                <SpdButton v-else-if="sheetStatus === 'draft'" label="撤销扫码" tone="neutral" size="small" :disabled="detailBusy" @click="reconcileScans(entry)" />
              </div>
            </div>
          </details>
        </div>
        <div class="stocktaking-detail-scroll">
          <el-table
            v-loading="stocktakingDetailLoading"
            :data="stocktakingDetailRows"
            border
            row-key="itemId"
            :row-class-name="countRowClass"
            class="ulc-table is-sticky spd-modal-el-table stocktaking-modal-table"
            max-height="520"
            style="width: 100%"
            empty-text="暂无盘点明细"
          >
            <el-table-column label="商品编码" min-width="130">
              <template #default="{ row }"><span :id="'count-item-' + row.itemId" class="ulc-wrap-text stocktaking-code-cell">{{ row.productCode }}</span></template>
            </el-table-column>
            <el-table-column label="商品名称" min-width="180">
              <template #default="{ row }"><span class="ulc-wrap-text">{{ row.productName }}</span></template>
            </el-table-column>
            <el-table-column label="规格型号" min-width="120">
              <template #default="{ row }"><span class="ulc-wrap-text">{{ row.specModel || '-' }}</span></template>
            </el-table-column>
            <el-table-column label="厂家" min-width="150">
              <template #default="{ row }"><span class="ulc-wrap-text">{{ row.manufacturerName || '-' }}</span></template>
            </el-table-column>
            <el-table-column label="单位" width="80" align="center">
              <template #default="{ row }"><span class="ulc-wrap-text">{{ row.unit || '-' }}</span></template>
            </el-table-column>
            <el-table-column v-if="!sheet?.blind" label="库存数量" width="110" align="right">
              <template #default="{ row }"><span class="ulc-number">{{ row.systemQty }}</span></template>
            </el-table-column>
            <el-table-column v-if="!sheet?.blind" label="其中期初" width="110" align="right">
              <template #default="{ row }"><span class="ulc-number">{{ row.initialQty ?? '—' }}</span></template>
            </el-table-column>
            <el-table-column label="盘点数量" width="160" align="center">
              <template #default="{ row }">
                <span v-if="requiresScan(row)">
                  {{ row.scanMode === 'quota' ? '定数包' : '高值' }} · {{ row.actualQty ?? '待扫码' }}
                  <small v-if="row.priorActualQty != null">原实盘 {{ row.priorActualQty }}</small>
                </span>
                <input v-else v-integer-quantity
                  v-model.number="row.actualQty" @input="manualDirty = true"
                  :disabled="sheetStatus !== 'draft' || detailBusy"
                  class="stocktaking-qty-input"
                  type="number"
                  min="0" step="1"
                  placeholder="待盘点"
                />
              </template>
            </el-table-column>
            <el-table-column v-if="!sheet?.blind" label="差异数量" width="110" align="right">
              <template #default="{ row }">
                <span class="ulc-number stocktaking-diff-value" :class="{ 'stocktaking-diff-loss': stocktakingRowDiff(row) !== null && Number(stocktakingRowDiff(row)) < 0, 'stocktaking-diff-profit': stocktakingRowDiff(row) !== null && Number(stocktakingRowDiff(row)) > 0 }">
                  {{ stocktakingRowDiff(row) == null ? '-' : stocktakingRowDiff(row) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column v-if="stocktakeControl" label="手录处理信息" min-width="290">
              <template #default="{ row }">
                  <template v-if="!requiresScan(row) && sheetStatus === 'draft'">
                    <div class="count-handling">
                      <select v-model="row.responsibility" aria-label="盘亏责任" :disabled="detailBusy" @change="manualDirty = true">
                        <option :value="null">盘亏责任</option>
                        <option v-for="(label, key) in responsibilityLabels" :key="key" :value="key">{{ label }}</option>
                      </select>
                      <select v-model="row.profitType" aria-label="盘盈分类" :disabled="detailBusy" @change="manualDirty = true">
                        <option :value="null">盘盈分类</option>
                        <option v-for="(label, key) in profitLabels" :key="key" :value="key">{{ label }}</option>
                      </select>
                      <el-input v-model="row.varianceReason" aria-label="处理原因" placeholder="原因（200 字以内）" maxlength="200" :disabled="detailBusy" @input="manualDirty = true" />
                    </div>
                  </template>
                  <div v-else-if="!requiresScan(row)" style="white-space: normal; overflow-wrap: anywhere">
                    责任 {{ row.responsibility ? responsibilityLabels[row.responsibility] : '—' }} · 分类 {{ row.profitType ? profitLabels[row.profitType] : '—' }}
                    <div>原因 {{ row.varianceReason || '—' }}</div>
                  </div>
                  <span v-else>扫码核对</span>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </template>
      <template #footer>
          <span v-if="sheet" style="margin-right: auto">{{ differenceSummary }}</span>
          <SpdButton label="关闭" tone="neutral" :disabled="detailBusy" @click="closeDetail()" />
          <template v-if="sheetStatus === 'draft'">
            <SpdButton v-if="stocktakeControl && auth.canWrite('stocktaking-management')" label="作废草稿" tone="neutral" :disabled="detailBusy" @click="cancelDraft" />
            <SpdButton label="暂存草稿" tone="neutral" :disabled="detailBusy" @click="processSheet('items')" />
            <SpdButton label="提交复核" tone="primary" :disabled="detailBusy || needsNewSheet" @click="processSheet('submit')" />
          </template>
          <template v-if="sheetStatus === 'pending'">
            <SpdButton label="驳回" tone="neutral" :disabled="detailBusy" @click="processSheet('reject')" />
            <SpdButton label="复核通过" tone="primary" :disabled="detailBusy || needsNewSheet" @click="processSheet('approve')" />
          </template>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
.inventory-balance-sort-table :deep(th.is-sortable > .cell) {
  position: relative;
  padding-inline: 16px;
}
.inventory-balance-sort-table :deep(th.is-sortable:hover),
.inventory-balance-sort-table :deep(th.is-sortable:is(.ascending, .descending, [aria-sort='ascending'], [aria-sort='descending'])) {
  box-shadow: inset 0 0 0 100vmax rgb(255 255 255 / 12%);
}
.inventory-balance-sort-table :deep(.caret-wrapper) {
  position: absolute;
  inset-inline-end: 4px;
  top: 50%;
  width: 10px;
  transform: translateY(-50%);
}
.inventory-balance-sort-table :deep(.caret-wrapper:focus-visible) {
  outline: 2px solid currentColor;
}
.inventory-balance-sort-table :deep(.sort-caret) {
  inset-inline-start: 1px;
  opacity: .6;
}
.inventory-balance-sort-table :deep(.sort-caret.ascending) { border-bottom-color: currentColor; }
.inventory-balance-sort-table :deep(.sort-caret.descending) { border-top-color: currentColor; }
.inventory-balance-sort-table :deep(th.ascending .sort-caret.ascending),
.inventory-balance-sort-table :deep(th.descending .sort-caret.descending),
.inventory-balance-sort-table :deep(th[aria-sort='ascending'] .sort-caret.ascending),
.inventory-balance-sort-table :deep(th[aria-sort='descending'] .sort-caret.descending) {
  opacity: 1;
}

.stocktaking-workspace :deep(.el-table__row) { height:56px; }
.stocktaking-workspace :deep(.ulc-actions) { flex-wrap:nowrap !important; gap:5px; }
.stocktaking-workspace :deep(.ulc-action) { white-space:nowrap; min-height:26px; }

/* 盘点管理操作列：允许换行（窄列时按钮自动到下一行，不被截断/挤压）；弹窗表格宿主去双边框 */
.stocktaking-workspace :deep(.ulc-actions.stocktaking-row-actions) { flex-wrap: wrap !important; justify-content: center; }
.stocktaking-workspace :deep(.ulc-actions.stocktaking-row-actions .ulc-action) { white-space: nowrap; flex: 0 0 auto; }
.stocktaking-detail-scroll {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  min-height: 0 !important;
}
.stocktaking-scope-picker {
  border: 0 !important;
  background: transparent !important;
  padding: 0 !important;
  border-radius: 0 !important;
}
.stocktaking-modal-table :deep(.stocktaking-qty-input) {
  width: 100%;
  max-width: 110px;
  height: 30px;
  padding: 0 8px;
  border: 1px solid var(--spd-p-field-border, var(--spd-p-border));
  border-radius: 5px;
  background: var(--spd-p-bg, #fff);
  text-align: right;
  font-variant-numeric: tabular-nums;
}
.stocktaking-modal-table :deep(.stocktaking-qty-input:focus) {
  border-color: var(--spd-p-field-focus-border, var(--spd-p-primary));
  outline: none;
}
/* 「新增盘点表」内容层：外壳由 BaseModal 统一提供，这里只补页面级排版。 */
.stocktaking-sheet-form {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
  gap: 12px;
  overflow: hidden;
}

.stocktaking-sheet-form .spd-modal-form-grid--2 > label {
  gap: 5px;
}

.stocktaking-scope-picker {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg);
}

.stocktaking-scope-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.stocktaking-scope-head strong {
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  color: var(--spd-p-info-strong);
}

.stocktaking-scope-head span {
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-secondary);
}

.stocktaking-scope-options {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.stocktaking-scope-option {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border: 1px solid var(--spd-p-info-border);
  border-radius: 999px;
  background: var(--spd-p-bg);
  font-size: var(--spd-font-size-sm);
  /* 选项文字：深色（此前误用浅色底令牌作文字，对比度仅 1.12:1） */
  color: var(--spd-p-text);
  cursor: pointer;
  transition: all 0.15s ease;
}

.stocktaking-scope-option:hover {
  border-color: var(--spd-p-info);
  color: var(--spd-p-info-strong);
  background: var(--spd-p-info-bg);
}

.stocktaking-scope-option input[type="checkbox"] {
  width: 14px;
  height: 14px;
  accent-color: var(--spd-p-info);
  cursor: pointer;
}

.stocktaking-scope-selected {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-height: 22px;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-secondary);
}

.stocktaking-scope-selected > span:first-child {
  font-weight: 500;
  color: var(--spd-p-text-secondary);
}

.stocktaking-scope-selected em {
  font-style: normal;
  color: var(--spd-p-text-muted);
}

.stocktaking-scope-chip {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
  color: var(--spd-p-info-strong);
  background: var(--spd-p-border);
  border: 1px solid var(--spd-p-info-border);
  border-radius: 999px;
}

.stocktaking-modal-table :deep(.el-table__row.last-counted td) { background: var(--el-color-primary-light-9); }
.count-handling { display: grid; grid-template-columns: 1fr 1fr; gap: 5px; min-width: 260px; }
.count-handling select { height: 32px; background: var(--el-bg-color); color: var(--el-text-color-primary); border: 1px solid var(--el-border-color); border-radius: 4px; }
.count-handling .el-input { grid-column: 1 / -1; }
.stocktake-scan button { color: var(--el-color-primary); cursor: pointer; background: transparent; border: 0; }
.stocktake-scan button:disabled { opacity: .55; cursor: wait; }
.stocktake-scan {
  padding: 8px 16px;
  display: grid;
  gap: 6px;
}
.scan-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.scan-line .el-input {
  flex: 1 1 320px;
  width: auto;
}
.stocktaking-loss-panel { flex: 0 0 auto; }
.stocktaking-loss-panel summary {
  cursor: pointer;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}
.stocktaking-loss-panel form { margin-top: 8px; margin-bottom: 12px; align-items: end; grid-template-columns: repeat(3, minmax(0, 1fr)) auto; }
.stocktaking-loss-panel label { display: flex; flex-direction: column; gap: 5px; }
.scan-log, .scan-errors {
  max-height: 90px;
  overflow: auto;
  overflow-wrap: anywhere;
}
.scan-errors { color: var(--el-color-danger); }
.scan-errors button { float: right; }
.stocktake-scan summary { cursor: pointer; }

.stocktaking-detail-scroll {
  flex: 1 1 auto;
  min-height: 360px;
  max-height: 100%;
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg);
  scrollbar-width: thin;
  scrollbar-color: var(--spd-p-border-strong) transparent;
}

.stocktaking-detail-scroll::-webkit-scrollbar {
  width: 8px;
  height: 8px;
}

.stocktaking-detail-scroll::-webkit-scrollbar-thumb {
  background: var(--spd-p-border-strong);
  border-radius: 4px;
}

.stocktaking-detail-scroll::-webkit-scrollbar-thumb:hover {
  background: var(--spd-p-text-muted);
}

.stocktaking-detail-table {
  width: 100%;
  min-width: 1200px;
  border-collapse: separate;
  border-spacing: 0;
  font-size: var(--spd-font-size-base) !important;
}

.stocktaking-detail-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  padding: 10px 14px !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  /* 表头文字：深色强调文字（深字浅底，保证可读）。
     此前误用 --spd-p-bg-muted（浅灰）配浅蓝底，导致表头文字几乎不可见。 */
  color: var(--spd-p-text-strong) !important;
  background: var(--spd-p-bg-subtle) !important;
  border-bottom: 1px solid var(--spd-p-border) !important;
  text-align: left;
  white-space: nowrap;
}

.stocktaking-detail-table tbody td {
  padding: 9px 14px !important;
  border-bottom: 1px solid var(--spd-p-text-strong) !important;
  color: var(--spd-p-text-secondary) !important;
  font-size: var(--spd-font-size-base) !important;
  background: var(--spd-p-bg);
  vertical-align: middle;
}

.stocktaking-detail-table tbody tr:nth-child(even) td {
  background: var(--spd-p-row-stripe) !important;
}

.stocktaking-detail-table tbody tr:hover td {
  background: var(--spd-p-info-bg) !important;
}

.stocktaking-detail-table .stocktaking-qty-cell {
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--spd-p-info-strong) !important;
}

.stocktaking-detail-table .stocktaking-code-cell {
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-base) !important;
  color: var(--spd-p-text-secondary) !important;
  white-space: nowrap;
}

.stocktaking-detail-table .approval-empty {
  padding: 56px 16px !important;
  text-align: center;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-base);
}

</style>

<style scoped>
/* ---------- 数字列：居中 + 等宽数字 ----------
   与统一列表标准一致：金额 / 数量类单元格与普通列一样**居中**，
   数字使用等宽字体便于纵向比对。
   具体样式统一由 styles/list/unified-list.css 的 .ulc-number 提供，
   这里不再重复定义，避免各页面出现不同的对齐口径。 */

/* =====================================================================
   「新增盘点表」弹窗（BaseModal + 标准内容层）
   ---------------------------------------------------------------------
   外壳（遮罩 / 浅色渐变头部 + 3px 主色竖条 / 纯白主体 / 标准底栏右对齐）
   全部由 components/common/BaseModal.vue 提供；
   内容层使用全局 styles/components/spd-modal-template.css 的标准类：
     · .spd-modal-split / .spd-modal-split__form / .spd-modal-split__table
     · .spd-modal-form-grid--2   基本信息两个筛选条件同排一行
     · .spd-modal-form            表单区（控件单层描边、34px 等高）
     · .spd-modal-table           待盘点商品预览（浅灰表头 + 纯白行 + Hover）
     · .spd-modal-section-title   小节标题

   ⚠️ 【消除嵌套边框】
     本文件**不再**给表单区 / 勾选组 / 列表容器加任何 border / box-shadow：
       · 基本信息栅格直接用全局 .spd-modal-form-grid--2（自带无外框 + 2 列）；
       · 勾选项自身只有一圈描边（Element el-checkbox[border] 自带），
         外层 .stocktaking-scope-field 保持透明，不画框；
       · 预览列表用 .spd-modal-table（表格线本身就是唯一那一圈）。
     因此弹窗内不存在「框套框」。

   这里只补页面级的三处排版：
     1) 表单区内的栅格与标准栅格的微调（标签字重、行距）；
     2) 盘点商品范围的多选框排布（横向可勾选项 + 单层描边 + 已选摘要）；
     3) 盘点明细弹窗的表格宿主与差异色。
   ===================================================================== */

/* 表单区：与全局标准栅格对齐（标签在上、控件在下、间距统一） */
.stocktaking-sheet-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

/* 标准栅格内的标签：字重与行距对齐全站字段口径 */
.stocktaking-sheet-form .spd-modal-form-grid--2 > label {
  gap: 5px;
}

/* 标准栅格内的下拉：与全站字段同高（34px）+ 单层描边。
   ⚠️ 全局 styles/components/spd-input.css 已经给 .el-select__wrapper
   写了 height: var(--spd-p-field-height) 与单层 inset 描边，
   这里再显式写一遍是为了**在弹窗内锁定口径**：
     · 高度严格等于 --spd-p-field-height；
     · 描边只有 wrapper 那一圈（去掉可能残留的实体 border）；
     · hover / focus 同样只有一圈。
   ⚠️ el-select 是子组件，内部的 .el-select / .el-select__wrapper
      不带本组件的 scoped 标记，必须用 :deep() 才能命中。 */
.stocktaking-sheet-form .spd-modal-form-grid--2 :deep(.el-select) {
  width: 100%;
  min-width: 0;
  border: 0;
  background: transparent;
  box-shadow: none;
}

.stocktaking-sheet-form .spd-modal-form-grid--2 :deep(.el-select__wrapper) {
  box-sizing: border-box;
  width: 100%;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  border: 0;
  border-radius: var(--spd-p-field-radius);
  background: var(--spd-p-field-bg);
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset;
}

.stocktaking-sheet-form .spd-modal-form-grid--2 :deep(.el-select__wrapper:hover) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border-hover) inset;
}

.stocktaking-sheet-form .spd-modal-form-grid--2 :deep(.el-select__wrapper.is-focused) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-focus-border) inset,
    0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring);
}

/* 必填星号：红色（与基准弹窗同一口径）。
   ⚠️ 这里只在 .is-required 上补星号前缀，
      而基本信息里的「盘点库房」用的是标准的
      <b class="required-mark">*</b> 写法（见模板），
      两者都是红色，不会出现黑色星号。 */
.stocktaking-sheet-form label.is-required > span::before {
  content: "*";
  color: var(--spd-p-danger-strong, #c0392b);
  font-weight: 700;
  margin-right: 2px;
}

/* 分块分隔线：浅色横线（基本信息 | 盘点商品范围） */
.stocktaking-divider {
  margin: 0 !important;
}

.stocktaking-divider :deep(.el-divider__text) {
  display: none;
}

/* 盘点商品范围：可勾选多选框组（横向排列）
   —— 外层保持**无边框、无背景**，只做布局，不形成第二层描边。 */
.stocktaking-scope-field {
  gap: 8px;
}

.stocktaking-scope-group {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

/* 每个可勾选项：单层描边 + 与全站字段同高。
   ⚠️ el-checkbox[border] 自身就带一圈描边（Element 原生），
      这里只统一几何（高度 / 圆角 / 内边距 / 底色），
      **不再额外画第二圈边框**，避免「框套框」。
   ⚠️ el-checkbox 是子组件：根元素带本组件的 scoped 标记（可直接命中），
      但内部的 .el-checkbox__label 必须用 :deep()。 */
.stocktaking-scope-check.el-checkbox {
  height: var(--spd-p-field-height, 34px);
  margin-right: 0;
  padding: 0 14px;
  border-radius: var(--spd-p-field-radius, 6px);
  background: var(--spd-p-field-bg, #fff);
}

.stocktaking-scope-check.el-checkbox :deep(.el-checkbox__label) {
  padding-left: 8px;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
}

/* 勾选态：主色浅底 + 主色描边（仍然只有一层边框） */
.stocktaking-scope-check.el-checkbox.is-checked {
  border-color: var(--spd-p-primary);
  background: var(--spd-p-primary-bg);
}

.stocktaking-scope-check.el-checkbox.is-checked :deep(.el-checkbox__label) {
  color: var(--spd-p-primary);
  font-weight: 600;
}

/* 已选范围摘要：弱化文字，不加边框 / 背景（保持只有一层描边） */
.stocktaking-scope-summary {
  margin: 0;
  color: var(--spd-p-text-muted, #6b7b86);
  font-size: var(--spd-p-font-size-sm, var(--spd-font-size-sm));
  line-height: var(--spd-lh-base);
}

.stocktaking-scope-summary strong {
  color: var(--spd-p-primary);
  font-weight: 700;
}

/* 预览列表：弹窗内列表规格（浅灰表头 + 纯白行 + Hover 高亮） */
.stocktaking-preview-table {
  min-width: 620px;
}

/* =====================================================================
   「盘点明细」弹窗：弹窗内列表标准规格
   ---------------------------------------------------------------------
   表格本体用全局 .spd-modal-el-table（浅灰表头 + 纯白行 + 无斑马纹 + Hover），
   这里只补表格宿主的排版（吃满剩余高度、表体独立滚动）。
   ⚠️ 宿主**不画边框**（.ulc-table-wrap 自带 1px 边框 + 圆角 + 阴影，
      与弹窗内容区叠在一起会变成「框套框」），所以这里 border: 0。 */
.stocktaking-detail-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  background: transparent;
}

/* 单元格长文本：自动换行不截断（与全站统一列表同一口径）。
   之前这一段用的是页面级 .ulc-wrap-text，
   换成弹窗标准表后该类不再命中，这里在弹窗内补齐等价规则。 */
.stocktaking-detail-table-wrap :deep(.el-table__cell .cell) {
  white-space: normal;
  overflow-wrap: anywhere;
  word-break: break-word;
}

/* 数值：等宽数字 + 居中（与全站统一列表同一口径） */
.stocktaking-detail-table-wrap :deep(.cell-stack--num .cell-stack__main) {
  font-variant-numeric: tabular-nums;
}

/* 商品编码（次级说明行）：等宽字体弱化显示 */
.stocktaking-detail-table-wrap :deep(.cell-stack__sub) {
  font-family: var(--spd-p-field-font-family, var(--spd-font-family-mono, ui-monospace, monospace));
  font-variant-numeric: tabular-nums;
}

/* 差异数值：正数盘盈 / 负数盘亏（口径 = 实盘 - 库存，与后端 diff_qty 一致） */
.stocktaking-diff-value {
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  white-space: nowrap;
}

.stocktaking-diff-profit {
  color: var(--spd-p-success, #1f6f6d);
}

.stocktaking-diff-loss {
  color: var(--spd-p-danger, #c0392b);
}

/* 差异数值后面的「盘盈 / 盘亏」小标签 */
.stocktaking-diff-tag {
  margin-left: 4px;
  padding: 1px 5px;
  border-radius: 3px;
  background: var(--spd-p-bg-page, #f7fafb);
  color: var(--spd-p-text-muted, #6b7b86);
  font-size: var(--spd-font-size-xs, 13px);
  font-style: normal;
  font-weight: 500;
  vertical-align: 1px;
}

.quota-stock-code-list {
  max-height: min(45vh, 400px);
  overflow: auto;
  overflow-wrap: anywhere;
}

.quota-stock-code-list ul {
  display: grid;
  gap: 8px;
  margin: 0;
  padding-inline-start: 24px;
}

/* =====================================================================
   库存管理 样式优化
   ---------------------------------------------------------------------
   范围：仅 inventory-management（库存汇总 / 定数包 / 唯一码 三个查询页签）。
   盘点管理、批次调价、库存交易流水沿用各自原有结构与样式，未做改动。

   与采购管理、收货验收保持同一套 md 设计语言：
   1. 页头改用 MdPageHeader（由 breadcrumb-line + detail-heading 替换）
   2. 工作区单卡片：页签 / 查询区 / 表格 三段式
   3. 表格 md 密度：表头 12px、表体 13px、sticky 表头、斑马纹
   4. 编码/数量/金额列统一等宽数字与右对齐，便于纵向比对

   注意优先级：.master-table 的 padding / font-size / color 由
   spd-override.css 以 !important 统一设定；本页规则统一加
   .inventory-page 前缀提高特指度，确保覆盖生效。
   ===================================================================== */

/* ---------- 工作区卡片 ---------- */
.inventory-page {
  padding: 20px 20px 24px;
  background: var(--spd-p-bg) !important;
  background-image: none !important;
}

/* 医院目录标准：不要最外层大边框，只保留内部 MdDataTableCard 一圈边框 */
.inventory-page .inventory-workspace {
  display: flex !important;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  padding: 0 !important;
  background: transparent !important;
  background-image: none !important;
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
}

/* ---------- 页签 ---------- */
.inventory-page .inventory-query-tabs {
  gap: 6px;
  padding: 0 0 10px;
  border-bottom: 1px solid var(--md-border-soft, var(--spd-border-subtle));
}

.inventory-page .inventory-query-tabs button {
  min-height: 30px;
  padding: 0 14px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  border-radius: var(--md-radius, 6px);
}

/* ---------- 查询区 ----------
   筛选区已统一改用 SpdFilterBar 组件，
   栅格列数 / 换行规则 / 控件高度 / 操作区位置全部由
   styles/components/spd-filter-bar.css 的「标准规则」统一控制，
   因此本页不再另写一套查询区样式。 */

/* ---------- 列表滚动容器 ---------- */
.inventory-page .inventory-list-scroll {
  max-height: max(300px, calc(100dvh - 420px));
  overflow: auto;
  border: 1px solid var(--md-border-soft, var(--spd-border-subtle));
  border-radius: var(--md-radius, 6px);
  background: var(--md-bg-card, var(--spd-p-bg));
  scrollbar-width: thin;
  scrollbar-color: var(--md-border, var(--spd-border-default)) transparent;
}

.inventory-page .inventory-list-scroll::-webkit-scrollbar {
  width: 8px;
  height: 8px;
}

.inventory-page .inventory-list-scroll::-webkit-scrollbar-thumb {
  background: var(--md-border, var(--spd-border-default));
  border-radius: 4px;
}

/* ---------- 表格：md 密度 ---------- */
.inventory-page .inventory-table {
  min-width: 100%;
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: var(--spd-font-size-base) !important;
}

.inventory-page .inventory-table thead th {
  position: sticky;
  top: 0;
  z-index: 3;
  padding: 9px 12px !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  letter-spacing: 0.2px;
  white-space: nowrap;
  color: var(--md-text-heading) !important;
  background: var(--inventory-table-heading-bg) !important;
  border-bottom: 1px solid var(--md-border, var(--spd-border-default)) !important;
}

.inventory-page .inventory-table tbody td {
  padding: 8px 12px !important;
  font-size: var(--spd-font-size-base) !important;
  color: var(--md-text) !important;
  border-bottom: 1px solid var(--md-border-soft, var(--spd-border-subtle)) !important;
  vertical-align: middle;
}

.inventory-page .inventory-table tbody tr:nth-child(even) td {
  background: var(--md-bg-muted, var(--spd-p-row-stripe)) !important;
}

.inventory-page .inventory-table tbody tr:hover td {
  background: var(--md-primary-soft, var(--spd-p-primary-bg)) !important;
}

/* ---------- 盘点管理 ---------- */
.inventory-page .stocktaking-workspace {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* 【单边框】去掉盘点管理的外层面板边框。
   ---------------------------------------------------------------
   .hospital-catalog-panel 在全局样式里带有 1px 边框 + 阴影 + 内边距
   （styles/main.css、styles/master-data/master-data-all.override.css、
   styles/master-data/master-data-list.override.css、styles/theme.css 等），
   而盘点管理的列表本身已经是一张自带 1px 边框的
   .md-table-card（标准列表卡片），两者叠加就会出现「套了两个边框」。

   这里把盘点管理的外壳改成**扁平透明容器** —— 与标准页「医院目录 /
   待审批目录」的 .master-table-card-flat 同一套写法：
     · border: 0        → 去掉外圈边框，只剩列表卡片那一圈
     · background       → 透明，不再出现「卡片里的卡片」底色差
     · padding: 0       → 内边距交给 .md-table-card 自己
     · box-shadow: none → 去掉外壳阴影
   列表卡片（.md-table-card）保持标准外观：白底 + 1px 边框 + 圆角 + 浅阴影，
   因此盘点管理最终只看得见**一圈**边框。

   ⚠️ 【为什么要写两遍选择器】
     全局 .hospital-catalog-panel 的边框 / 底色 / 阴影都带 !important，
     单靠本页这一条 (0,2,0)+[data-v] 的规则能压住它，但那是**靠特指度
     险胜**，一旦全局那边再叠一条更高特指度的规则就会回退成「框套框」。
     这里额外补一条 `.inventory-page .stocktaking-workspace-flat`
     ——它与页面壳 .inventory-page 组合后特指度更高，
     两条规则作用完全相同，互为兜底。
   --------------------------------------------------------------- */
.inventory-page .stocktaking-workspace.stocktaking-workspace-flat,
.inventory-page .stocktaking-workspace-flat {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
  margin-bottom: 0 !important;
  gap: 0;
  overflow: visible !important;
}

/* 【单边框】去掉列表外层（.ulc-table-wrap）多余的边框。
   ---------------------------------------------------------------
   统一列表的表格外壳 .ulc-table-wrap 自带
   `border: 1px solid var(--ulc-border)` + `border-radius: 12px`
   + `box-shadow`（styles/list/unified-list.css 第 64 行）。
   它被放在 .md-table-card（本身已有 1px 边框 + 圆角 + 浅阴影）内部，
   于是盘点管理出现「卡片边框 + 表格外壳边框」两圈嵌套描边。

   这里只去掉**外层描边**，不动表格自身的网格线：
     · border: 0        → 外壳不再画框，表格的单元格网格线保留
     · border-radius: 0 → 与卡片的圆角对齐，避免双圆角错位
     · box-shadow: none → 去掉外壳阴影，只留卡片那一层
   ⚠️ 只改边框，不改 flex / min-height / display：
   高度链（.md-table-card > .md-table-wrap > .ulc-table-wrap 的
   flex: 1 1 auto，以及 useFillHeightTable 读取宿主的 clientHeight）
   完全不受影响，表格仍按可用高度撑满。 */
.inventory-page .stocktaking-workspace.stocktaking-workspace-flat .ulc-table-wrap,
.inventory-page .stocktaking-workspace-flat .ulc-table-wrap {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}

/* 【无外框】去掉盘点管理列表的**最外层卡片边框**
   ---------------------------------------------------------------
   用户诉求：「盘点管理的列表外面不要再有一个边框」。

   现状：.stocktaking-workspace（外壳）已经拍平（border:0 / 透明 / 无阴影），
   .ulc-table-wrap（表格外壳）也已经拍平，
   但两者中间还夹着一张 **.md-table-card** —— 标准列表卡片，
   它自带 `border: 1px solid var(--md-border)` + `border-radius: 12px`
   + `box-shadow`（styles/master-data.theme.css 第 1029 行）。
   正是这一圈让列表外面仍然「套着一个边框卡片」。

   这里把 .md-table-card 也拍平，列表就**直接坐在页面底色上**：
     · border: 0        → 去掉外圈描边
     · border-radius: 0 → 去掉圆角，避免与表格自身圆角错位
     · box-shadow: none → 去掉卡片阴影
     · background       → 保持白底（表格区仍需可读的白底）

   ⚠️ 只去掉**外圈**描边，不动表格自身的网格线：
   .el-table 的 border 属性与单元格边框线保持原样，
   表格依旧有完整的行 / 列分隔线，可读性不受影响。

   ⚠️ 高度链不受影响：.md-table-card 的 display:flex / flex-direction:column
   / flex: 1 1 auto 保持原样，useFillHeightTable 读取宿主的 clientHeight
   依然正常，表格仍按可用高度撑满。

   写法与本页 .stocktaking-workspace-flat / .ulc-table-wrap 的兜底思路一致：
   两条选择器作用完全相同，靠「.inventory-page + 更深层级」提高特指度，
   防止全局再叠规则时回退成「框套框」。 */
.inventory-page .stocktaking-workspace.stocktaking-workspace-flat .md-table-card,
.inventory-page .stocktaking-workspace-flat .md-table-card {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
}

.inventory-page .stocktaking-title {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0;
}

.inventory-page .stocktaking-title h3 {
  margin: 0;
  color: var(--md-text-heading);
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
}


/* 工具条里的「新增盘点表」：靠左，与其它主操作按钮一致 */
.md-table-toolbar-main > .stocktaking-create-btn {
  margin-left: 0;
}

.inventory-page .stocktaking-hint {
  margin: 0;
  padding: 9px 12px;
  color: var(--md-text-secondary);
  background: var(--md-bg-muted, var(--spd-p-row-stripe));
  border: 1px solid var(--md-border-soft, var(--spd-border-subtle));
  border-radius: var(--md-radius, 6px);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
}

.inventory-page .stocktaking-list-scroll {
  max-height: max(300px, calc(100dvh - 400px));
  overflow: auto;
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border-soft, var(--spd-border-subtle));
  border-radius: var(--md-radius, 6px);
  scrollbar-width: thin;
  scrollbar-color: var(--md-border, var(--spd-border-default)) transparent;
}

.inventory-page .stocktaking-table {
  width: 100%;
  min-width: 980px;
  border-collapse: separate;
  border-spacing: 0;
  font-size: var(--spd-font-size-base) !important;
}

.inventory-page .stocktaking-table thead th {
  position: sticky;
  top: 0;
  z-index: 3;
  padding: 9px 12px !important;
  color: var(--md-text-heading) !important;
  background: var(--inventory-table-heading-bg) !important;
  border-bottom: 1px solid var(--md-border, var(--spd-border-default)) !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  letter-spacing: 0.2px;
  white-space: nowrap;
}

.inventory-page .stocktaking-table tbody td {
  padding: 8px 12px !important;
  color: var(--md-text) !important;
  background: var(--md-bg-card, var(--spd-p-bg));
  border-bottom: 1px solid var(--md-border-soft, var(--spd-border-subtle)) !important;
  font-size: var(--spd-font-size-base) !important;
  vertical-align: middle;
}

.inventory-page .stocktaking-table tbody tr:nth-child(even) td {
  background: var(--md-bg-muted, var(--spd-p-row-stripe)) !important;
}

.inventory-page .stocktaking-table tbody tr:hover td {
  background: var(--md-primary-soft, var(--spd-p-primary-bg)) !important;
}

.inventory-page .stocktaking-no-cell {
  color: var(--md-primary) !important;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.inventory-page .stocktaking-diff-cell {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.inventory-page .stocktaking-state-cell {
  height: 140px;
  color: var(--md-text-muted) !important;
  text-align: center;
}

:deep(.hospital-pagination) {
  margin: 0;
  padding: 12px 4px 0;
  border-top: 1px solid var(--md-border-soft, var(--spd-border-subtle));
}

/* ---------- 编码列 ---------- */
.inventory-page .inventory-table .inventory-code-cell {
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-base) !important;
  color: var(--md-text-secondary, var(--spd-text-secondary)) !important;
  white-space: nowrap;
}

/* 商品名称：过长时省略，避免单行撑爆列宽 */
.inventory-page .inventory-table .inventory-product-cell {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--md-text-heading) !important;
  font-weight: 500;
}

/* ---------- 库存查询长文本 ---------- */
.inventory-page .inventory-table .inventory-wrap-cell {
  min-width: 140px;
  max-width: 220px;
  white-space: normal;
  overflow-wrap: anywhere;
  text-overflow: clip;
}

/* ---------- 数量 / 金额列 ---------- */
.inventory-page .inventory-table .inventory-qty-cell {
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--md-text-heading) !important;
  white-space: nowrap;
}

.inventory-page .inventory-table .inventory-money-cell {
  text-align: right;
  font-family: var(--spd-font-family-mono);
  font-variant-numeric: tabular-nums;
  color: var(--md-text) !important;
  white-space: nowrap;
}

/* ---------- 加载 / 空状态 ---------- */
.inventory-page .inventory-table .inventory-state-cell {
  padding: 48px 16px !important;
  text-align: center;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-base);
}

/* ---------- 提示条 ---------- */
.inventory-page .inline-message {
  margin: 0;
  padding: 10px 14px;
  border: 1px solid var(--spd-primary-border);
  border-radius: var(--md-radius, 6px);
  color: var(--spd-primary-text);
  background: var(--spd-primary-bg);
  font-size: var(--spd-font-size-sm);
}

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .inventory-page .inventory-workspace {
    padding: 12px 12px 14px;
  }

  .inventory-page .inventory-list-scroll {
    max-height: max(240px, calc(100dvh - 380px));
  }
}

/* =====================================================================
   批量调价 price-adjust-page
   ---------------------------------------------------------------------
   与结算对账 / 红冲管理同处"结算与财务"模块，统一使用渐变 md-header
   （与 UDI / 唯一码追溯 / 高值耗材页面一致），页面外壳对齐到
   其他 financial 页面的 padding / gap。
   ===================================================================== */
.price-adjust-page {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  max-width: none;
  gap: 14px !important;
  padding: 16px 20px 24px;
}

.price-adjust-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

.price-adjust-page > .hospital-catalog-panel {
  border-radius: var(--spd-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

/* 批次调价表单区已统一改用 SpdFilterBar，
   控件高度 / 圆角 / 边框走 --spd-p-field-* 令牌，不再单独写死 32px。 */

/* =====================================================================
   盘点弹窗（新增盘点表 / 盘点明细）
   ---------------------------------------------------------------------
   两个弹窗均已迁移到全站唯一外壳 components/common/BaseModal.vue
   （居中 / 浅色渐变头 + 3px 主色竖条 / 纯白主体 / 1px 上边框底栏右对齐），
   内容层用全局 styles/components/spd-modal-template.css 的标准类。

   ⚠️ BaseModal 通过 <Teleport to="body"> 渲染，
   但**调用方模板里的内容节点**（.spd-modal-split / 表格 / 表单）
   仍然带本组件的 scoped 标记（data-v-xxx），
   因此本文件 scoped 样式可以直接命中这些内容节点 —— 不必再写 :global()。

   这里只保留**页面内**的少量补充规则（数量输入框、差异色）。
   ===================================================================== */

/* 盘点数量输入框：与弹窗内其它控件同高（字段令牌），单边框。 */
.stocktaking-qty-input {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  padding: 0 8px;
  border: 1px solid var(--spd-p-field-border, #d5e0e5);
  border-radius: var(--spd-p-field-radius, 6px);
  background: var(--spd-p-field-bg, #fff);
  color: var(--spd-p-text-strong, #101820);
  font-family: var(--spd-font-family-mono, ui-monospace, monospace);
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-base);
  text-align: center;
}

.stocktaking-qty-input:focus {
  outline: none;
  border-color: var(--spd-p-field-focus-border, var(--spd-p-primary));
  box-shadow: 0 0 0 var(--spd-focus-width, 2px) var(--spd-p-field-focus-ring, rgba(31, 111, 109, 0.16));
}

.stocktaking-qty-input::placeholder {
  color: var(--spd-p-field-placeholder, var(--spd-text-muted));
}
</style>
