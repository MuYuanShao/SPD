<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { conversionWarehouses, convertDemands, type ConversionWarehouse, type PurchaseDemandRow } from '../../api/purchaseOrders'
import { fetchPurchaseSourceOptions, fetchPurchaseSelectableProducts, type PurchaseProductOption } from '../../api/purchaseOrders'
import {
  Ban,
  Check,
  CheckCircle2,
  Copy,
  Download,
  Eye,
  FileText,
  FileCheck2,
  List,
  MessageSquare,
  ShoppingCart,
  ClipboardList,
  PackagePlus,
  Paperclip,
  Plus,
  RefreshCw,
  Save,
  Search,
  Send,
  Trash2,
  Upload,
  X
} from '@lucide/vue'
import type { FieldOption } from '../../api/fieldOptions'
import { csvCell, downloadCsvContent } from '../../utils/downloadCsv'
import { useNotify } from '../../composables/useNotify'
import { usePurchaseManagement } from '../../composables/usePurchaseManagement'
import { useAuthStore } from '../../stores/auth'
import EmptyState from '../../components/common/EmptyState.vue'
import SpdStatusChip from '../../components/common/SpdStatusChip.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import ProcurementControlPanel from './ProcurementControlPanel.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'

import {
  Columns3
} from '@lucide/vue'
import { formatBusinessText, formatRemarkText, formatStatusText } from '../../utils/chineseDisplay'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const {
  activeTab,
  rows,
  smartRows,
  smartPeriods,
  smartSelectedPeriod,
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
  loading,
  message,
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
  showDemandDetailDialog,
  selectedDemandGroup,
  tabs,
  statusOptions,
  actionQueryLabel,
  resetQuery,
  demandValidItemCount,
  demandEstimatedAmount,
  productByCode,
  openDemandDetail,
  statusLabel,
  statusTone,
  appliedDemandStatus,
  remainingQty,
  canCloseOrder,
  orderVoidBlockedReason,
  removeItem,
  resetOrderForm,
  resetDemandForm,
  loadData,
  selectTab,
  runSmartAnalysis,
  updateSmartRecommendedQty,
  createDemandFromSmartAnalysis,
  changePurchasePage,
  changePurchasePageSize,
  submitCreate,
  submitDemand,
  removeDemandItem,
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
  closeOrderAttachmentDialog
} = usePurchaseManagement()
const authStore = useAuthStore()
const notify = useNotify()
const warehouseOptions = ref<ConversionWarehouse[]>([])
const conversionLines = ref<(PurchaseDemandRow & { warehouseId: number; remaining: number; amountToOrder: number })[]>([])
const selectedDemands = ref<string[]>([])
const hasConvertedItems = (rows: PurchaseDemandRow[]) => rows.some(row => Number(row.convertedQty) > 0)
const converting = ref(false)
watch(demandGroups, () => { selectedDemands.value = [] })

function roundPackage(item: { productCode: string; quantity: number }) {
  const product = productByCode(item.productCode)
  const minimum = Number(product?.minPurchaseQty || 1)
  const pack = Number(product?.purchasePackageQty || 1)
  const gcd = (a: number, b: number): number => b ? gcd(b, a % b) : a
  const step = minimum / gcd(minimum, pack) * pack
  item.quantity = Math.ceil(Math.max(1, item.quantity || 1) / step) * step
}

async function prepareConversion(numbers: string[]) {
  if (converting.value) return
  converting.value = true
  try {
    warehouseOptions.value = await conversionWarehouses()
    if (!warehouseOptions.value.length) return notify.warning('没有启用收货的仓库')
    conversionLines.value = demandGroups.value
      .filter(group => group.demandStatus === 'approved' && numbers.includes(group.demandNo))
      .flatMap(group => group.items).map(item => {
        const remaining = Number(item.approvedQuantity) - Number(item.convertedQty)
        return { ...item, remaining, warehouseId: 0, amountToOrder: remaining }
      }).filter(item => item.remaining > 0)
    if (!conversionLines.value.length) notify.warning('没有剩余可转数量，请刷新需求池')
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '收货仓加载失败')
  } finally { converting.value = false }
}

async function submitConversion() {
  if (converting.value) return
  const selected = conversionLines.value.filter(line => line.amountToOrder !== 0)
  if (!selected.length || selected.some(line => !line.supplierId || !line.warehouseId ||
    !Number.isInteger(line.amountToOrder) || line.amountToOrder < 1 || line.amountToOrder > line.remaining ||
    line.amountToOrder % Number(line.minPurchaseQty || 1) !== 0)) {
    notify.warning('请核对供应商、收货仓、剩余数量及最小采购量倍数')
    return
  }
  converting.value = true
  try {
    const result = await convertDemands(selected.map(line => ({
      demandId: line.demandId, warehouseId: line.warehouseId, supplierId: Number(line.supplierId),
      quantity: line.amountToOrder, expectedConvertedQty: Number(line.convertedQty)
    })))
    conversionLines.value = []
    notify.success('已生成采购订单 ' + result.orderNos.join('、'))
    await loadData()
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '转单失败，请刷新后重试')
  } finally { converting.value = false }
}

const orderItemCount = computed(() => new Set(form.items.map(item => item.productCode).filter(Boolean)).size)
const orderTotalQuantity = computed(() => form.items.reduce((sum, item) => sum + (item.productCode ? Number(item.quantity || 0) : 0), 0))
const orderTotalAmount = computed(() => form.items.reduce((sum, item) =>
  sum + (item.productCode ? Number(item.quantity || 0) * Number(item.estimatedUnitPrice || 0) : 0), 0))




/**
 * 动作条右侧是否真的有按钮。
 *
 * 「订单跟踪」页签在未选中订单时右侧没有任何动作，
 * 若无条件渲染右侧动作区，会留下一段空的空白区域。
 * 这里用计算属性把关：有按钮才渲染，无按钮整块不渲染。
 */
const hasAsideActions = computed(() => {
  if (activeTab.value === 'smart') return true
  if (activeTab.value === 'orders') return true
  if (activeTab.value === 'tracking') return Boolean(detail.value)
  return false
})

const purchaseSourceOptions = ref<FieldOption[]>([])
const purchaseSourcesLoading = ref(false)
const purchaseSourceError = ref('')
let purchaseSourceRequest = 0

async function loadPurchaseSources() {
  const request = ++purchaseSourceRequest
  purchaseSourcesLoading.value = true
  purchaseSourceError.value = ''
  purchaseSourceOptions.value = []
  try {
    const options = await fetchPurchaseSourceOptions()
    if (request !== purchaseSourceRequest || !showDemandModal.value) return
    purchaseSourceOptions.value = options
    if (!options.some(option => option.optionValue === demandForm.demandSource)) {
      demandForm.demandSource = options.find(option => option.optionValue === '临时采购')?.optionValue ?? options[0]?.optionValue ?? ''
    }
  } catch {
    if (request === purchaseSourceRequest) purchaseSourceError.value = '采购来源加载失败，请重试'
  } finally {
    if (request === purchaseSourceRequest) purchaseSourcesLoading.value = false
  }
}

const showProductPicker = ref(false)
const pickerScope = ref<'hospital' | 'department' | 'order'>('hospital')
const pickerDeptCode = ref('')
const pickerKeyword = ref('')
const pickerRows = ref<PurchaseProductOption[]>([])
const pickerSelected = reactive(new Map<string, PurchaseProductOption>())
const pickerLoading = ref(false)
const pickerError = ref('')
const entryMessage = ref('')
const pickerPagination = reactive({ page: 1, size: 20, total: 0 })
let pickerRequestId = 0
const pickerAddedItems = computed(() => pickerScope.value === 'order' ? form.items : demandForm.items)
const pickerAvailableRows = computed(() => pickerRows.value.filter(product =>
  !pickerAddedItems.value.some(item => item.productCode === product.productCode)))
const pickerPageSelected = computed(() => pickerAvailableRows.value.length > 0 &&
  pickerAvailableRows.value.every(product => pickerSelected.has(product.productCode)))
// reactive Map 的 size 读取不一定触发更新，用 keys 迭代计数保证按钮文案实时刷新
const pickerSelectedCount = computed(() => Array.from(pickerSelected.keys()).length)

function togglePickerPage(checked: boolean) {
  for (const product of pickerAvailableRows.value) togglePickerProduct(product, checked)
}

const visibleDemandItems = computed(() => demandForm.items
  .map((item, index) => ({ item, index }))
  .filter(({ item }) => {
    const product = productByCode(item.productCode)
    const keyword = demandProductSearchQuery.value.trim().toLowerCase()
    return !keyword || [product?.productCode, product?.productName, product?.specModel]
      .some(value => value?.toLowerCase().includes(keyword))
  }))

watch(showDemandModal, (open) => {
  showProductPicker.value = false
  entryMessage.value = ''
  if (open) void loadPurchaseSources()
})
watch(showCreateModal, open => {
  if (!open && pickerScope.value === 'order') showProductPicker.value = false
})
watch(() => demandForm.deptCode, () => {
  entryMessage.value = ''
  if (pickerScope.value === 'department') showProductPicker.value = false
})
watch(showProductPicker, value => {
  if (!value) {
    pickerRequestId++
    pickerLoading.value = false
    pickerSelected.clear()
  }
})

async function loadPickerProducts(page = 1) {
  const requestId = ++pickerRequestId
  pickerLoading.value = true
  pickerError.value = ''
  pickerRows.value = []
  pickerPagination.page = page
  try {
    const result = await fetchPurchaseSelectableProducts({
      scope: pickerScope.value,
      deptCode: pickerScope.value === 'department' ? pickerDeptCode.value : '',
      supplierName: pickerScope.value === 'order' ? form.supplierName : '',
      keyword: pickerKeyword.value,
      page: String(page), size: String(pickerPagination.size)
    })
    if (requestId !== pickerRequestId) return
    pickerRows.value = result.rows
    pickerPagination.total = result.total
  } catch (error) {
    if (requestId !== pickerRequestId) return
    pickerError.value = error instanceof Error ? error.message : '商品目录加载失败'
    notify.error(pickerError.value)
    pickerPagination.total = 0
  } finally {
    if (requestId === pickerRequestId) pickerLoading.value = false
  }
}

function openProductPicker(scope: 'hospital' | 'department' | 'order') {
  if (scope === 'order' && !form.supplierName) {
    notify.warning('请先选择供应商')
    return
  }
  if (scope === 'department' && !demandForm.deptCode) {
    notify.warning('目前没有选择发起科室，请先选择发起科室')
    return
  }
  entryMessage.value = ''
  pickerRequestId++
  pickerScope.value = scope
  pickerDeptCode.value = scope === 'department' ? demandForm.deptCode : ''
  pickerKeyword.value = scope === 'order' ? productSearchQuery.value.trim() : ''
  pickerSelected.clear()
  pickerPagination.total = 0
  showProductPicker.value = true
  void loadPickerProducts()
}

function togglePickerProduct(product: PurchaseProductOption, checked: boolean) {
  if (checked) pickerSelected.set(product.productCode, product)
  else pickerSelected.delete(product.productCode)
}

function addSelectedProducts() {
  if (pickerLoading.value || pickerError.value) return
  if (pickerScope.value === 'department' && pickerDeptCode.value !== demandForm.deptCode) return
  for (const product of pickerSelected.values()) {
    if (!productByCode(product.productCode)) products.value.push(product)
    if (pickerAddedItems.value.some(item => item.productCode === product.productCode)) continue
    if (pickerScope.value === 'order') {
      form.items.push({ productCode: product.productCode, quantity: 1, unit: product.unit, estimatedUnitPrice: Number(product.purchasePrice) })
    } else {
      demandForm.items.push({ productCode: product.productCode, quantity: 1 })
    }
  }
  showProductPicker.value = false
}

const orderAttachmentInput = ref<HTMLInputElement | null>(null)

function chooseOrderAttachment() {
  if (!selectedOrder.value) {
    notify.warning('请先选择一条采购订单')
    return
  }
  orderAttachmentInput.value?.click()
}

async function handleOrderAttachmentUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  await uploadSelectedOrderAttachment(file)
  input.value = ''
}

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const PURCHASEORDER_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '选择', width: 56, visible: true, weight: 1, minWidth: 48, maxWidth: 72 },
  { key: 'orderNo', label: '订单编号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'supplierName', label: '供应商', width: 170, visible: true, weight: 5, minWidth: 120, maxWidth: 300 },
  { key: 'source', label: '来源', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'detailCount', label: '明细数', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'purchaseQty', label: '采购数量', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'fulfillProgress', label: '履约进度', width: 120, visible: true, weight: 2, minWidth: 100, maxWidth: 170 },
  { key: 'remainingQty', label: '剩余数量', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'totalAmount', label: '总金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'expectedArrival', label: '预计到货', width: 120, visible: true, weight: 2, minWidth: 100, maxWidth: 170 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'updateTime', label: '修改时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'actions', label: '操作', width: 300, visible: true, fill: true, minWidth: 260, maxWidth: 380 }
]

const purchaseOrderCols = useListColumns({
  storageKey: 'spd-purchase-order-cols-v1',
  defaults: PURCHASEORDER_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const purchaseOrderTableRef = purchaseOrderCols.tableRef
const fillHeightPurchaseOrder = useFillHeightTable({ tableRef: purchaseOrderTableRef })
const isPurchaseOrderColVisible = (key: string) => purchaseOrderCols.isColumnVisible(key)
const purchaseOrderColBinding = (key: string) => purchaseOrderCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const purchaseOrderActionFix = useActionColumnFix()
const purchaseOrderActionFixed = computed(() => purchaseOrderActionFix.actionFixedBinding.value)

watch(
  [purchaseOrderTableRef],
  () => {
    purchaseOrderActionFix.observe(purchaseOrderTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const purchaseOrderColSettingsAnchorRef = ref<HTMLElement | null>(null)
const purchaseOrderColSettingsPopRef = ref<HTMLElement | null>(null)
const purchaseOrderColSettingsPop = useColSettingsPopover({
  open: purchaseOrderCols.settingsOpen,
  anchorRef: purchaseOrderColSettingsAnchorRef,
  popRef: purchaseOrderColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const PURCHASEDEMAND_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'demandNo', label: '需求编号', width: 210, visible: true, weight: 4, minWidth: 184, maxWidth: 260 },
  { key: 'source', label: '来源', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'deptName', label: '科室', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'productSummary', label: '商品明细', width: 220, visible: true, weight: 5, minWidth: 140, maxWidth: 320 },
  { key: 'requiredQty', label: '需求总数', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'suggestedQty', label: '建议采购量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'urgency', label: '紧急程度', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 190, visible: true, fill: true, minWidth: 180, maxWidth: 300 }
]

const purchaseDemandCols = useListColumns({
  storageKey: 'spd-purchase-demand-cols-v1',
  defaults: PURCHASEDEMAND_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const purchaseDemandTableRef = purchaseDemandCols.tableRef
const fillHeightPurchaseDemand = useFillHeightTable({ tableRef: purchaseDemandTableRef })
const isPurchaseDemandColVisible = (key: string) => purchaseDemandCols.isColumnVisible(key)
const purchaseDemandColBinding = (key: string) => purchaseDemandCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const purchaseDemandActionFix = useActionColumnFix()
const purchaseDemandActionFixed = computed(() => purchaseDemandActionFix.actionFixedBinding.value)

watch(
  [purchaseDemandTableRef],
  () => {
    purchaseDemandActionFix.observe(purchaseDemandTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const purchaseDemandColSettingsAnchorRef = ref<HTMLElement | null>(null)
const purchaseDemandColSettingsPopRef = ref<HTMLElement | null>(null)
const purchaseDemandColSettingsPop = useColSettingsPopover({
  open: purchaseDemandCols.settingsOpen,
  anchorRef: purchaseDemandColSettingsAnchorRef,
  popRef: purchaseDemandColSettingsPopRef
})

type OrderDetailLine = NonNullable<typeof detail.value>['items'][number]
type OrderDetailColumn = { key: keyof OrderDetailLine; label: string; numeric?: boolean; currency?: boolean }
const mainOrderDetailColumns: OrderDetailColumn[] = [
  { key: 'productCode', label: '商品编码' }, { key: 'productName', label: '商品名称' },
  { key: 'specModel', label: '规格型号' }, { key: 'registrationNo', label: '注册证号' },
  { key: 'manufacturerName', label: '厂家' }, { key: 'unit', label: '单位' },
  { key: 'quantity', label: '数量', numeric: true },
  { key: 'estimatedUnitPrice', label: '单价', numeric: true, currency: true },
  { key: 'amount', label: '金额', numeric: true, currency: true }
]
const optionalOrderDetailColumns: OrderDetailColumn[] = [
  { key: 'middlePackageQuantity', label: '中包装数量', numeric: true },
  { key: 'purchasePackageQuantity', label: '采购包装数量', numeric: true },
  { key: 'tenderSubCode', label: '招采子编码' }, { key: 'contractCode', label: '合同编码' },
  { key: 'udiCode', label: 'UDI' }, { key: 'supplierName', label: '供应商' }
]
const shownOrderDetailColumns = ref<string[]>([])
const orderDetailColumns = computed(() => [
  ...mainOrderDetailColumns, ...optionalOrderDetailColumns.filter(column => shownOrderDetailColumns.value.includes(column.label))
])
const orderDetailTotal = computed(() => (detail.value?.items ?? []).reduce((total, line) => ({
  quantity: total.quantity + Number(line.quantity || 0), amount: total.amount + Number(line.amount || 0)
}), { quantity: 0, amount: 0 }))
function formatOrderDetailCell(line: OrderDetailLine, column: OrderDetailColumn) {
  const value = line[column.key]
  if (column.currency) return value == null ? '—' : `¥ ${Number(value).toFixed(column.key === 'estimatedUnitPrice' ? 6 : 2)}`
  return value ?? (column.key === 'supplierName' ? detail.value?.order.supplierName : null) ?? '—'
}
function exportOrderDetail() {
  if (!detail.value) return
  const columns = orderDetailColumns.value
  const lines = detail.value.items.map(line => columns.map(column => csvCell(formatOrderDetailCell(line, column))).join(','))
  downloadCsvContent(`${detail.value.order.orderNo}-订单明细.csv`, [columns.map(column => csvCell(column.label)).join(','), ...lines].join('\n'))
}
</script>

<template>
  <section class="md-page purchase-page spd-unified-list">
    <MdPageHeader
      crumb="供应链业务"
      title="采购管理"
      :loading="loading"
      @refresh="loadData"
    />

    <section class="purchase-workspace">
      <div class="subnav-tabs purchase-tabs">
        <button
          v-for="tab in tabs"
          :key="tab.key"
          type="button"
          :class="{ active: activeTab === tab.key }"
          @click="selectTab(tab.key)"
        >
          <ClipboardList v-if="tab.key === 'smart'" :size="15" />
          <List v-else-if="tab.key === 'demands'" :size="15" />
          <ShoppingCart v-else-if="tab.key === 'orders'" :size="15" />
          <FileText v-else :size="15" />
          {{ tab.label }}
        </button>
      </div>

      <!-- 动作条：左侧「业务动作」标题 + 分析周期，右侧动作按钮同行左右分列
           （flex space-between）。用户诉求：「智能补货分析这个按钮不要单独一行，
           和业务动作在一行，使用 flex 布局的 space-between 分别在两边对齐就好，
           很多出现这种情况的页面都要这么调整，使得整体样式统一，
           然后删掉这个边框背景」。
           基础布局由 styles/components/spd-filter-bar.css 的 .spd-action-bar 提供。 -->
      <div v-if="activeTab !== 'demands' && activeTab !== 'orders'" class="spd-action-bar" :class="`action-row--${activeTab}`">
        <div class="spd-action-bar__main">
          <label v-if="activeTab === 'smart'" class="inline-field">
            <span>分析周期</span>
            <el-select v-model="smartSelectedPeriod" class="inline-select md-select" popper-class="md-select-popper" placeholder="请选择分析周期">
              <el-option v-for="period in smartPeriods" :key="period" :label="`近${period}天`" :value="period" />
            </el-select>
          </label>
        </div>
        <div v-if="hasAsideActions" class="spd-action-bar__aside">
        <SpdButton label="智能补货分析" tone="primary" v-if="activeTab === 'smart'" @click="runSmartAnalysis">
          <template #icon><Search :size="17" /></template>
        </SpdButton>
        <SpdButton label="清空跟踪" tone="danger" v-if="activeTab === 'tracking' && detail" @click="detail = null">
          <template #icon><X :size="17" /></template>
        </SpdButton>
        </div>
      </div>

      <SpdFilterBar v-if="activeTab !== 'smart'" class="purchase-query-grid" @submit="loadData" @reset="resetQuery">
        <label v-if="activeTab === 'orders'"><span>订单编号</span><input v-model="query.orderNo" class="md-input" placeholder="CG2026..." /></label>
        <label v-if="activeTab === 'demands'"><span>需求编号</span><input v-model="query.demandNo" class="md-input" placeholder="XQ2026..." /></label>
        <label v-if="activeTab === 'demands'"><span>科室</span><el-select v-model="query.deptCode" class="md-select" popper-class="md-select-popper" placeholder="全部授权科室"><el-option label="全部授权科室" value="" /><el-option v-for="dept in departments" :key="dept.deptCode" :label="dept.deptName" :value="dept.deptCode" /></el-select></label>
        <label v-if="activeTab === 'orders' && query.demandNo"><span>来源需求</span><input v-model="query.demandNo" class="md-input" /></label>
        <label v-if="activeTab === 'orders'"><span>供应商</span><input v-model="query.supplierName" class="md-input" placeholder="模糊查询供应商" /></label>
        <label v-if="activeTab !== 'tracking'"><span>商品</span><input v-model="query.keyword" class="md-input" placeholder="商品编码/名称/规格" /></label>
        <label>
          <span>状态</span>
          <el-select v-model="query.status" class="md-select" popper-class="md-select-popper" placeholder="全部状态">
            <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </label>
        <template #actions>
          <SpdButton label="重置" tone="neutral" @click="resetQuery">
            <template #icon><X :size="16" /></template>
          </SpdButton>
          <SpdButton :label="actionQueryLabel" tone="primary" @click="loadData">
            <template #icon><Search :size="16" /></template>
          </SpdButton>
        </template>
      </SpdFilterBar>

      <MdDataTableCard v-if="activeTab === 'demands'" class="purchase-demand-list">
        <template #toolbar>
          <div class="purchase-demand-buttons">
            <ProcurementControlPanel />
            <span class="purchase-demand-summary md-chip primary">共 {{ purchasePagination.demands.total }} 条</span>
            <SpdButton v-if="authStore.hasPermission('purchase-order:create')" label="合并转单" :disabled="converting || !selectedDemands.length" @click="prepareConversion(selectedDemands)" />
        <SpdButton label="新增采购" tone="primary" v-if="authStore.hasPermission('purchase-demand:create')" @click="resetDemandForm(); showDemandModal = true">
          <template #icon><PackagePlus :size="18" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="purchaseDemandColSettingsAnchorRef"
            @click="purchaseDemandCols.settingsOpen.value = !purchaseDemandCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="purchaseDemandCols.settingsOpen.value"
ref="purchaseDemandColSettingsPopRef"
:class="{ 'is-align-right': purchaseDemandColSettingsPop.align.value === 'right', 'is-align-up': purchaseDemandColSettingsPop.vertical.value === 'up' }"
:style="purchaseDemandColSettingsPop.popStyle.value"
:columns="purchaseDemandCols.columns.value"
:visible-column-count="purchaseDemandCols.visibleColumnCount.value"
@toggle="purchaseDemandCols.setColumnVisible"
@move="purchaseDemandCols.moveColumn"
@reset="purchaseDemandCols.resetColumns()"
@confirm="purchaseDemandCols.settingsOpen.value = false"
          />
        </div>
          </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="purchaseDemandTableRef"
            :data="demandGroups"
            row-key="demandNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightPurchaseDemand.maxHeight"
            style="width: 100%"
            :empty-text="'暂无需求单'"
            @header-dragend="(width: number, oldWidth: number, column: any) => purchaseDemandCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="demandNo"
              v-if="isPurchaseDemandColVisible('demandNo')"
              label="需求编号"
              v-bind="purchaseDemandColBinding('demandNo')"
            >
              <template #header>
                <span class="ulc-th-text">需求编号</span>
              </template>
              <template #default="{ row }">
                <span class="purchase-demand-inline">
                  <input v-if="row.demandStatus === 'approved' && authStore.hasPermission('purchase-order:create')" v-model="selectedDemands" type="checkbox" :value="row.demandNo" :aria-label="'选择需求 ' + row.demandNo" />
                  <span class="ulc-mono">{{ row.demandNo }}</span>
                  <span class="purchase-demand-item-count">{{ row.itemCount }} 项</span>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="source"
              v-if="isPurchaseDemandColVisible('source')"
              label="来源"
              v-bind="purchaseDemandColBinding('source')"
            >
              <template #header>
                <span class="ulc-th-text">来源</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatBusinessText(row.demandSource) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="deptName"
              v-if="isPurchaseDemandColVisible('deptName')"
              label="科室"
              v-bind="purchaseDemandColBinding('deptName')"
            >
              <template #header>
                <span class="ulc-th-text">科室</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.deptName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="productSummary"
              v-if="isPurchaseDemandColVisible('productSummary')"
              label="商品明细"
              v-bind="purchaseDemandColBinding('productSummary')"
            >
              <template #header>
                <span class="ulc-th-text">商品明细</span>
              </template>
              <template #default="{ row }">
                <span class="purchase-demand-inline">
                  <span class="item-summary">{{ row.itemCount }} 种商品</span>
                  <SpdButton variant="link" label="查看明细" @click="openDemandDetail(row)"><template #icon><Eye :size="14" /></template></SpdButton>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="requiredQty"
              v-if="isPurchaseDemandColVisible('requiredQty')"
              label="需求总数"
              v-bind="purchaseDemandColBinding('requiredQty')"
            >
              <template #header>
                <span class="ulc-th-text">需求总数</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.totalQuantity }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="suggestedQty"
              v-if="isPurchaseDemandColVisible('suggestedQty')"
              label="建议采购量"
              v-bind="purchaseDemandColBinding('suggestedQty')"
            >
              <template #header>
                <span class="ulc-th-text">建议采购量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.totalSuggestedQty }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="amount"
              v-if="isPurchaseDemandColVisible('amount')"
              label="金额"
              v-bind="purchaseDemandColBinding('amount')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">¥ {{ row.totalAmount.toFixed(2) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="urgency"
              v-if="isPurchaseDemandColVisible('urgency')"
              label="紧急程度"
              v-bind="purchaseDemandColBinding('urgency')"
            >
              <template #header>
                <span class="ulc-th-text">紧急程度</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip size="sm" dot
                  :tone="row.urgentLevel === 'urgent' ? 'danger' : formatBusinessText(row.urgentLevel) === '系统操作' ? 'info' : 'neutral'"
                  :label="row.urgentLevel === 'urgent' ? '紧急' : formatBusinessText(row.urgentLevel)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isPurchaseDemandColVisible('status')"
              label="状态"
              v-bind="purchaseDemandColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="row.demandStatus === 'approved' ? 'info' : statusTone(row.demandStatus)" :label="statusLabel(row.demandStatus)" size="sm" dot />
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isPurchaseDemandColVisible('createTime')"
              label="创建时间"
              v-bind="purchaseDemandColBinding('createTime')"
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
              v-if="isPurchaseDemandColVisible('actions')"
              label="操作"
              v-bind="purchaseDemandColBinding('actions')"
              :fixed="purchaseDemandActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions purchase-demand-row-actions">
                <button type="button" class="ulc-action is-info" @click="openDemandDetail(row)"><Eye :size="14" />查看</button>
                <button v-if="row.demandStatus === 'draft' && authStore.hasPermission('purchase-demand:submit')" @click="runDemandAction(row, 'submit')" class="ulc-action" type="button"><Send :size="14" />提交</button>
                <button v-if="row.demandStatus === 'pending_review' && authStore.hasPermission('purchase-demand:review')" :disabled="pendingDemandActions.has(row.demandNo)" @click="runDemandAction(row, 'approve')" class="ulc-action is-success" type="button"><CheckCircle2 :size="14" />审核通过</button>
                <button v-if="row.demandStatus === 'approved' && authStore.hasPermission('purchase-order:create')" :disabled="converting" @click="prepareConversion([row.demandNo])" class="ulc-action is-success" type="button"><ShoppingCart :size="14" />转单</button>
                <button v-if="row.demandStatus === 'approved' && hasConvertedItems(row.items)" @click="showOrdersForDemand(row.demandNo)" class="ulc-action is-info" type="button">已转订单</button>
                <button v-if="row.demandStatus === 'ordered'" @click="showOrdersForDemand(row.demandNo)" class="ulc-action is-info" type="button"><List :size="14" />查看订单</button>
                <button v-if="row.demandStatus === 'pending_review' && authStore.hasPermission('purchase-demand:reject')" @click="runDemandAction(row, 'reject')" class="ulc-action is-danger" type="button"><Ban :size="14" />驳回</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无需求单" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="purchasePagination.demands.page"
            :total-pages="Math.max(1, Math.ceil(purchasePagination.demands.total / Math.max(purchasePagination.demands.size, 1)))"
            :total="purchasePagination.demands.total"
            :size="purchasePagination.demands.size"
            :loading="loading"
            @update:page="changePurchasePage('demands', $event)"
            @update:size="changePurchasePageSize('demands', $event)"
          />
        </template>
      </MdDataTableCard>

            <MdDataTableCard v-if="activeTab === 'orders'" class="purchase-orders-list">
        <template #toolbar>
        <SpdButton label="新增订单" tone="primary" v-if="authStore.hasPermission('purchase-order:create')" @click="resetOrderForm(); showCreateModal = true">
          <template #icon><PackagePlus :size="18" /></template>
        </SpdButton>

          <SpdButton label="提交" tone="primary" v-if="authStore.hasPermission('purchase-order:submit')" :disabled="orderActionPending || selectedOrder?.orderStatus !== 'draft'" title="仅草稿订单可提交" @click="runSelectedOrderAction('submit')">
          <template #icon><Send :size="16" /></template>
        </SpdButton>
          <SpdButton label="审批" tone="success" v-if="authStore.hasPermission('purchase-order:approve')" :disabled="orderActionPending || selectedOrder?.orderStatus !== 'pending_approval'" title="仅待审批订单可审批" @click="runSelectedOrderAction('approve')">
          <template #icon><CheckCircle2 :size="16" /></template>
        </SpdButton>
          <SpdButton label="作废" tone="danger" v-if="authStore.hasPermission('purchase-order:void')"


            :disabled="!selectedOrder || !!orderVoidBlockedReason(selectedOrder)"
            :title="orderVoidBlockedReason(selectedOrder) || '作废采购订单'"
            @click="openOrderOperation('void')">
          <template #icon><Ban :size="16" /></template>
        </SpdButton>
          <SpdButton label="复制订单" tone="neutral" v-if="authStore.hasPermission('purchase-order:create')" :disabled="!selectedOrder" @click="copySelectedOrder">
          <template #icon><Copy :size="16" /></template>
        </SpdButton>
          <SpdButton label="上传附件" tone="success" v-if="authStore.hasPermission('purchase-order:attachment')" :disabled="!selectedOrder" @click="chooseOrderAttachment">
          <template #icon><Upload :size="16" /></template>
        </SpdButton>
          <input ref="orderAttachmentInput" type="file" hidden @change="handleOrderAttachmentUpload" />
          <SpdButton label="附件阅览" tone="info" :disabled="!selectedOrder" @click="openOrderAttachments">
          <template #icon><Paperclip :size="16" /></template>
        </SpdButton>
          <SpdButton label="添加备注" tone="warning" v-if="authStore.hasPermission('purchase-order:remark')" :disabled="!selectedOrder" @click="openOrderOperation('remark')">
          <template #icon><MessageSquare :size="16" /></template>
        </SpdButton>

        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="purchaseOrderColSettingsAnchorRef"
            @click="purchaseOrderCols.settingsOpen.value = !purchaseOrderCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="purchaseOrderCols.settingsOpen.value"
ref="purchaseOrderColSettingsPopRef"
:class="{ 'is-align-right': purchaseOrderColSettingsPop.align.value === 'right', 'is-align-up': purchaseOrderColSettingsPop.vertical.value === 'up' }"
:style="purchaseOrderColSettingsPop.popStyle.value"
:columns="purchaseOrderCols.columns.value"
:visible-column-count="purchaseOrderCols.visibleColumnCount.value"
@toggle="purchaseOrderCols.setColumnVisible"
@move="purchaseOrderCols.moveColumn"
@reset="purchaseOrderCols.resetColumns()"
@confirm="purchaseOrderCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="purchaseOrderTableRef"
            :data="rows"
            row-key="orderNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightPurchaseOrder.maxHeight"
            style="width: 100%"
            :empty-text="'暂无采购订单'"
            @header-dragend="(width: number, oldWidth: number, column: any) => purchaseOrderCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="selection"
              v-if="isPurchaseOrderColVisible('selection')"
              label="选择"
              v-bind="purchaseOrderColBinding('selection')"
            >
              <template #header>
                <span class="ulc-th-text">选择</span>
              </template>
              <template #default="{ row }">
                <el-checkbox
                  class="purchase-order-check"
                  :model-value="selectedOrder?.orderNo === row.orderNo"
                  :aria-label="`选择订单 ${row.orderNo}`"
                  @change="(checked: boolean) => { if (checked) selectOrder(row) }"
                />
              </template>
            </el-table-column>
            <el-table-column
              column-key="orderNo"
              v-if="isPurchaseOrderColVisible('orderNo')"
              label="订单编号"
              v-bind="purchaseOrderColBinding('orderNo')"
            >
              <template #header>
                <span class="ulc-th-text">订单编号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.orderNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="supplierName"
              v-if="isPurchaseOrderColVisible('supplierName')"
              label="供应商"
              v-bind="purchaseOrderColBinding('supplierName')"
            >
              <template #header>
                <span class="ulc-th-text">供应商</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.supplierName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="source"
              v-if="isPurchaseOrderColVisible('source')"
              label="来源"
              v-bind="purchaseOrderColBinding('source')"
            >
              <template #header>
                <span class="ulc-th-text">来源</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatBusinessText(row.orderSource) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="detailCount"
              v-if="isPurchaseOrderColVisible('detailCount')"
              label="明细数"
              v-bind="purchaseOrderColBinding('detailCount')"
            >
              <template #header>
                <span class="ulc-th-text">明细数</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.itemCount }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="purchaseQty"
              v-if="isPurchaseOrderColVisible('purchaseQty')"
              label="采购数量"
              v-bind="purchaseOrderColBinding('purchaseQty')"
            >
              <template #header>
                <span class="ulc-th-text">采购数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.orderQuantity }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="fulfillProgress"
              v-if="isPurchaseOrderColVisible('fulfillProgress')"
              label="履约进度"
              v-bind="purchaseOrderColBinding('fulfillProgress')"
            >
              <template #header>
                <span class="ulc-th-text">履约进度</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-cell-stack fulfillment-cell">
                  <span>{{ row.receivedQuantity }} / {{ row.orderQuantity }}</span>
                  <i>
                    <b :style="{ width: `${Math.min(100, Math.round((Number(row.receivedQuantity || 0) / Math.max(1, Number(row.orderQuantity || 0))) * 100))}%` }" />
                  </i>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="remainingQty"
              v-if="isPurchaseOrderColVisible('remainingQty')"
              label="剩余数量"
              v-bind="purchaseOrderColBinding('remainingQty')"
            >
              <template #header>
                <span class="ulc-th-text">剩余数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">
                  <span :class="['quantity-gap', remainingQty(row) > 0 ? 'pending' : 'done']">
                    {{ remainingQty(row) }}
                  </span>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="totalAmount"
              v-if="isPurchaseOrderColVisible('totalAmount')"
              label="总金额"
              v-bind="purchaseOrderColBinding('totalAmount')"
            >
              <template #header>
                <span class="ulc-th-text">总金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.totalAmount).toFixed(2) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="expectedArrival"
              v-if="isPurchaseOrderColVisible('expectedArrival')"
              label="预计到货"
              v-bind="purchaseOrderColBinding('expectedArrival')"
            >
              <template #header>
                <span class="ulc-th-text">预计到货</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.expectedArrivalDate || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isPurchaseOrderColVisible('createTime')"
              label="创建时间"
              v-bind="purchaseOrderColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">创建时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="updateTime"
              v-if="isPurchaseOrderColVisible('updateTime')"
              label="修改时间"
              v-bind="purchaseOrderColBinding('updateTime')"
            >
              <template #header>
                <span class="ulc-th-text">修改时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.updateTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isPurchaseOrderColVisible('status')"
              label="状态"
              v-bind="purchaseOrderColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="statusTone(row.orderStatus)" :label="statusLabel(row.orderStatus)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isPurchaseOrderColVisible('actions')"
              label="操作"
              v-bind="purchaseOrderColBinding('actions')"
              :fixed="purchaseOrderActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions purchase-order-row-actions">
                <button @click="openDetail(row)" class="ulc-action is-info" type="button"><Eye :size="14" /> 查看</button>
                <button @click="openTracking(row)" class="ulc-action is-info" type="button"><List :size="14" /> 跟踪</button>
                <button v-if="row.orderStatus === 'approved' && authStore.hasPermission('purchase-order:send')" :disabled="orderActionPending" @click="runOrderAction(row, 'send')" class="ulc-action is-success" type="button"><Send :size="14" /> 发送</button>
                <button v-if="['approved', 'sent'].includes(row.orderStatus) && authStore.hasPermission('purchase-order:close')"
                  :class="canCloseOrder(row) ? 'ulc-action is-warning' : 'ulc-action is-neutral'"
                  :title="canCloseOrder(row) ? '填写关闭原因后关闭订单' : '需先完成收货验收'"
                  @click="requestClose(row)" type="button"><Ban v-if="canCloseOrder(row)" :size="14" />{{ canCloseOrder(row) ? '关闭' : '待收货' }}</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无采购订单" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="purchasePagination.orders.page"
            :total-pages="Math.max(1, Math.ceil(purchasePagination.orders.total / Math.max(purchasePagination.orders.size, 1)))"
            :total="purchasePagination.orders.total"
            :size="purchasePagination.orders.size"
            :loading="loading"
            @update:page="changePurchasePage('orders', $event)"
            @update:size="changePurchasePageSize('orders', $event)"
          />
        </template>
      </MdDataTableCard>

      <div v-if="activeTab === 'tracking'" class="tracking-panel">
        <div v-if="!detail" class="tracking-empty">
          <List :size="36" />
          <strong>尚未选择采购订单</strong>
          <span>请在「采购订单」页签点击订单的「跟踪」按钮进入订单跟踪。</span>
        </div>
        <template v-else>
          <section class="tracking-overview">
            <div class="tracking-overview-main">
              <div class="tracking-overview-title">
                <span class="tracking-overview-label">采购订单</span>
                <strong class="tracking-overview-no">{{ detail.order.orderNo }}</strong>
                <SpdStatusChip :tone="statusTone(detail.order.orderStatus)" :label="statusLabel(detail.order.orderStatus)" size="sm" dot />
              </div>
              <div class="tracking-overview-supplier">{{ detail.order.supplierName || '-' }}</div>
              <div class="tracking-progress">
                <span>收货进度 {{ detail.order.receivedQuantity || 0 }} / {{ detail.order.orderQuantity || 0 }}</span>
                <i><b :style="{ width: `${Math.min(100, Math.round((Number(detail.order.receivedQuantity || 0) / Math.max(1, Number(detail.order.orderQuantity || 0))) * 100))}%` }" /></i>
              </div>
            </div>
            <div class="tracking-metrics">
              <div><span>订单金额</span><strong>¥ {{ Number(detail.order.totalAmount).toFixed(2) }}</strong></div>
              <div><span>已收货</span><strong>{{ detail.order.receivedQuantity || 0 }}</strong></div>
              <div><span>剩余数量</span><strong>{{ remainingQty(detail.order) }}</strong></div>
              <div><span>明细项数</span><strong>{{ detail.items.length }}</strong></div>
            </div>
          </section>
          <div class="tracking-layout">
            <section class="tracking-card tracking-items-card">
              <div class="tracking-card-head"><h4>订单明细</h4><span>共 {{ detail.items.length }} 项</span></div>
              <div class="table-scroll tracking-table-wrap">
                <table class="master-table purchase-table tracking-items-table">
                  <thead>
                    <tr>
                      <th>商品</th>
                      <th class="trk-num">订单数量</th>
                      <th class="trk-num">订单价</th>
                      <th class="trk-num">最新目录价</th>
                      <th class="trk-num">价差（目录价减订单价）</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="item in detail.items" :key="String(item.itemId)">
                      <td>{{ item.productName }}</td>
                      <td class="trk-num">{{ item.quantity }} {{ item.unit }}</td>
                      <td class="trk-num">{{ item.estimatedUnitPrice == null ? '—' : '¥ ' + Number(item.estimatedUnitPrice).toFixed(6) }}</td>
                      <td class="trk-num">{{ item.latestCatalogPrice == null ? '—' : '¥ ' + Number(item.latestCatalogPrice).toFixed(6) }}</td>
                      <td class="trk-num">{{ item.latestCatalogPrice == null || item.estimatedUnitPrice == null ? '—' : (item.latestCatalogPrice - item.estimatedUnitPrice).toFixed(6) }}</td>
                    </tr>
                    <tr v-if="!detail.items.length"><td colspan="5" class="tracking-empty-cell">暂无明细</td></tr>
                  </tbody>
                </table>
              </div>
            </section>
            <section class="tracking-card tracking-trace-card2">
              <div class="tracking-card-head"><h4>履约轨迹</h4><span>共 {{ detail.tracking.length }} 条</span></div>
              <div class="tracking-timeline">
                <article v-for="item in detail.tracking" :key="String(item.trackingId)">
                  <i class="tracking-dot" />
                  <div>
                    <strong>{{ formatBusinessText(item.eventType) }}</strong>
                    <span>{{ formatStatusText(item.eventStatus) }} · {{ item.createTime }}</span>
                    <small v-if="formatRemarkText(item.remark)">{{ formatRemarkText(item.remark) }}</small>
                  </div>
                </article>
                <p v-if="!detail.tracking.length" class="tracking-empty-cell">暂无履约轨迹</p>
              </div>
            </section>
          </div>
        </template>
      </div>
    </section>

    <BaseModal :open="showSmartAnalysisDialog" title="智能补货分析" width="1100px" body-flex
      :close-on-overlay="!demandSubmitting" @close="showSmartAnalysisDialog = false">
      <template #body>
        <div class="analysis-summary">
          <span>{{ smartAnalysisNo || '正在生成分析' }}</span>
          <span>分析周期：近{{ smartSelectedPeriod }}天</span>
          <span>公式总量：{{ smartTotalFormulaQty }}</span>
          <span>建议总量：{{ smartTotalRecommendedQty }}</span>
          <span>结果：{{ smartRows.length }} 条</span>
        </div>
        <div class="table-scroll">
          <table class="master-table purchase-table smart-replenishment-table">
            <thead>
              <tr>
                <th>一级库</th>
                <th>供应商</th>
                <th>商品</th>
                <th>当前库存</th>
                <th>5天</th>
                <th>15天</th>
                <th>30天</th>
                <th>45天</th>
                <th>60天</th>
                <th>建议采购</th>
                <th>公式</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="smartAnalysisLoading">
                <td colspan="11" class="approval-empty"><EmptyState message="正在分析一级库实际拣配出库数据..." /></td>
              </tr>
              <tr v-for="row in smartRows" v-else :key="`${row.warehouseCode}-${row.productCode}`">
                <td>{{ row.warehouseName }}</td>
                <td>{{ row.supplierName || '-' }}</td>
                <td>
                  <strong>{{ row.productName }}</strong>
                  <span class="muted-cell">{{ row.productCode }} / {{ row.specModel || '-' }}</span>
                </td>
                <td>{{ row.currentQty }}</td>
                <td>{{ row.issue5 }}</td>
                <td>{{ row.issue15 }}</td>
                <td>{{ row.issue30 }}</td>
                <td>{{ row.issue45 }}</td>
                <td>{{ row.issue60 }}</td>
                <td>
                  <input
                    class="analysis-qty-input"
                    type="number"
                    min="0"
                    :value="row.recommendedQty"
                    @input="updateSmartRecommendedQty(row, $event)"
                  />
                </td>
                <td>{{ row.formulaText }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
      <template #footer>
          <label class="inline-field">
            <span>发起科室</span>
            <el-select aria-label="发起科室" v-model="smartDeptCode" class="md-select" popper-class="md-select-popper" :disabled="demandSubmitting" :placeholder="departments.length ? '请选择授权范围内科室' : '当前账号暂无可选科室'">
              <el-option :label="departments.length ? '请选择授权范围内科室' : '当前账号暂无可选科室'" value="" />
              <el-option v-for="dept in departments" :key="dept.deptCode" :label="dept.deptName" :value="dept.deptCode" />
            </el-select>
          </label>
          <SpdButton label="关闭" tone="neutral" :disabled="demandSubmitting" @click="showSmartAnalysisDialog = false"><template #icon><X :size="16" /></template></SpdButton>
          <SpdButton label="生成采购需求" tone="primary" :disabled="smartAnalysisLoading || demandSubmitting || !smartDeptCode || smartRows.length === 0" @click="createDemandFromSmartAnalysis">
          <template #icon><PackagePlus :size="18" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <!-- 需求明细弹窗 -->
    <BaseModal :open="conversionLines.length > 0" title="确认采购转单" width="1100px" @close="!converting && (conversionLines = [])">
      <template #body>
        <p>同科室、同供应商、同收货仓合并下单。填 0 跳过本行，超出核准量的增量须另提需求审批。</p>
        <el-table :data="conversionLines" max-height="420" border>
          <el-table-column prop="demandNo" label="需求编号" width="175" />
          <el-table-column prop="deptName" label="科室" />
          <el-table-column prop="productName" label="耗材" />
          <el-table-column prop="productCode" label="编码" />
          <el-table-column prop="supplierName" label="供应商" />
          <el-table-column prop="remaining" label="可转" width="72" />
          <el-table-column prop="minPurchaseQty" label="最小量" width="75" />
          <el-table-column label="本次转单" width="110">
            <template #default="{ row }"><input v-integer-quantity v-model.number="row.amountToOrder" type="number" min="0" :max="row.remaining" :step="row.minPurchaseQty" class="md-input" style="width: 100%" /></template>
          </el-table-column>
          <el-table-column label="收货仓" width="205">
            <template #default="{ row }">
              <el-select v-model="row.warehouseId" filterable>
                <el-option label="请选择" :value="0" />
                <el-option v-for="w in warehouseOptions" :key="w.warehouseId" :value="w.warehouseId" :label="[w.campusName, w.warehouseName].filter(Boolean).join(' / ')" />
              </el-select>
            </template>
          </el-table-column>
        </el-table>
      </template>
      <template #footer>
        <SpdButton label="取消" :disabled="converting" @click="conversionLines = []" />
        <SpdButton label="确认生成订单" tone="primary" :disabled="converting" @click="submitConversion" />
      </template>
    </BaseModal>

    <BaseModal :open="showDemandDetailDialog" :title="`需求明细 - ${selectedDemandGroup?.demandNo ?? ''}`" width="900px" @close="showDemandDetailDialog = false">
      <template #body>
        <div class="detail-summary-bar">
          <span>来源: {{ selectedDemandGroup?.demandSource }}</span>
          <span>科室: {{ selectedDemandGroup?.deptName || '-' }}</span>
          <span>商品数: {{ selectedDemandGroup?.itemCount }}项</span>
          <span>总数量: {{ selectedDemandGroup?.totalQuantity }}</span>
        </div>
        <div class="table-scroll detail-table-wrap">
        <table class="master-table purchase-detail-table-fluid">
          <thead>
            <tr>
              <th>商品编码</th>
              <th>商品名称</th>
              <th>规格型号</th>
              <th>数量</th>
              <th>单价</th>
              <th>金额</th>
              <th>注册证号</th>
              <th>厂家</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in selectedDemandGroup?.items" :key="item.demandId">
              <td>{{ item.productCode }}</td>
              <td>{{ item.productName }}</td>
              <td>{{ item.specModel }}</td>
              <td>{{ item.quantity }}</td>
              <td>¥ {{ Number(item.unitPrice || 0).toFixed(6) }}</td>
              <td>¥ {{ Number(item.lineAmount ?? 0).toFixed(2) }}</td>
              <td>{{ item.registrationNo || '-' }}</td>
              <td>{{ item.manufacturerName || '-' }}</td>
            </tr>
          </tbody>
        </table>
        </div>
      </template>
      <template #footer>
          <SpdButton label="关闭" tone="neutral" @click="showDemandDetailDialog = false"><template #icon><X :size="16" /></template></SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="showOrderDetailDialog && !!detail" :title="`订单明细 ${detail?.order.orderNo ?? ''}`" width="1180px" body-flex @close="showOrderDetailDialog = false">
      <template #body>
        <div v-if="detail" class="order-detail-body">
          <section class="purchase-detail-summary order-detail-summary">
            <span>供应商：<strong>{{ detail.order.supplierName }}</strong></span>
            <span>指定收货仓：<strong>{{ detail.order.receivingWarehouseName || '未指定' }}</strong></span>
            <span>归属部门：<strong>{{ detail.order.deptName || '-' }}</strong></span>
            <span>状态：<strong>{{ statusLabel(detail.order.orderStatus) }}</strong></span>
            <span>订单金额：<strong>¥ {{ Number(detail.order.totalAmount || 0).toFixed(2) }}</strong></span>
            <span>创建时间：<strong>{{ detail.order.createTime || '-' }}</strong></span>
            <span>修改时间：<strong>{{ detail.order.updateTime || '-' }}</strong></span>
            <span>预计到货：<strong>{{ detail.order.expectedArrivalDate || '-' }}</strong></span>
          </section>
          <details class="order-detail-options">
            <summary class="ulc-action">列设置</summary>
            <div>
              <label v-for="column in optionalOrderDetailColumns" :key="column.label">
                <input v-model="shownOrderDetailColumns" type="checkbox" :value="column.label" /> {{ column.label }}
              </label>
            </div>
          </details>
          <div class="table-scroll order-detail-table-wrap">
            <table class="master-table purchase-table order-detail-table">
              <thead><tr><th v-for="column in orderDetailColumns" :key="column.label" scope="col" :class="{ 'order-detail-number': column.numeric }">{{ column.label }}</th></tr></thead>
              <tbody>
                <tr v-for="item in detail.items" :key="item.itemId">
                  <td v-for="column in orderDetailColumns" :key="column.label" :class="{ 'order-detail-number': column.numeric }">
                    {{ formatOrderDetailCell(item, column) }}
                  </td>
                </tr>
              </tbody>
              <tfoot><tr><td :colspan="orderDetailColumns.length">
                合计 {{ detail.items.length }} 项 · 数量 {{ orderDetailTotal.quantity }} · 金额 ¥ {{ orderDetailTotal.amount.toFixed(2) }}
              </td></tr></tfoot>
            </table>
          </div>
        </div>
      </template>
      <template #footer>
          <div class="order-detail-footer-actions">
            <SpdButton label="导出明细" tone="neutral" @click="exportOrderDetail">
              <template #icon><Download :size="16" /></template>
            </SpdButton>
            <SpdButton label="关闭" tone="neutral" @click="showOrderDetailDialog = false"><template #icon><X :size="16" /></template></SpdButton>
          </div>
      </template>
    </BaseModal>

    <BaseModal :open="!!orderOperationMode && !!selectedOrder" :title="orderOperationMode === 'void' ? '作废采购订单' : '添加订单备注'" width="640px" @close="orderOperationMode = null">
      <template #body>
        <div v-if="selectedOrder" class="order-operation-body">
          <div class="order-operation-order">
            <span>订单编号</span>
            <strong>{{ selectedOrder.orderNo }}</strong>
          </div>
          <label>
            <span>{{ orderOperationMode === 'void' ? '作废原因' : '备注内容' }}</span>
            <textarea
              v-model="orderOperationText"
              rows="5"
              :placeholder="orderOperationMode === 'void' ? '请填写作废原因，作废后不可继续流转' : '请输入需要记录在订单跟踪中的备注'"
            />
          </label>
        </div>
      </template>
      <template #footer>
          <SpdButton label="取消" tone="neutral" @click="orderOperationMode = null"><template #icon><X :size="16" /></template></SpdButton>
          <SpdButton tone="primary" :class="{ 'btn-danger-soft': orderOperationMode === 'void', 'btn-primary': orderOperationMode === 'remark' }" @click="submitOrderOperation">
            <template #icon><Ban v-if="orderOperationMode === 'void'" :size="16" /><Check v-else :size="16" /></template>
            {{ orderOperationMode === 'void' ? '确认作废' : '保存备注' }}
          </SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="showOrderAttachmentDialog && !!selectedOrder" :title="`采购订单附件 ${selectedOrder?.orderNo ?? ''}`" width="1180px" body-flex @close="closeOrderAttachmentDialog">
      <template #body>
        <div class="order-attachment-body">
          <aside class="order-attachment-list">
            <SpdButton label="上传附件" tone="primary" @click="chooseOrderAttachment">
          <template #icon><Upload :size="15" /></template>
        </SpdButton>
            <p v-if="orderAttachmentsLoading" class="approval-empty">正在加载附件...</p>
            <p v-else-if="orderAttachments.length === 0" class="approval-empty">暂无订单附件</p>
            <ul v-else>
              <li v-for="attachment in orderAttachments" :key="attachment.id">
                <div>
                  <strong>{{ attachment.fileName }}</strong>
                  <small>{{ attachment.createTime }} · {{ (attachment.size / 1024).toFixed(1) }} KB</small>
                </div>
                <SpdButton label="阅览" tone="info" @click="previewOrderAttachment(attachment)">
                  <template #icon><Eye :size="14" /></template>
                </SpdButton>
              </li>
            </ul>
          </aside>
          <section class="order-attachment-preview">
            <template v-if="orderAttachmentPreviewUrl">
              <img v-if="orderAttachmentPreviewType.startsWith('image/')" :src="orderAttachmentPreviewUrl" :alt="orderAttachmentPreviewName" />
              <iframe v-else-if="orderAttachmentPreviewType.includes('pdf')" :src="orderAttachmentPreviewUrl" :title="orderAttachmentPreviewName" />
              <div v-else class="approval-empty">
                <FileText :size="32" />
                <span>该文件类型不支持在线预览：{{ orderAttachmentPreviewName }}</span>
              </div>
            </template>
            <div v-else class="approval-empty">
              <Paperclip :size="32" />
              <span>请从左侧选择附件阅览</span>
            </div>
          </section>
        </div>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="closeOrderAttachmentDialog"><template #icon><X :size="16" /></template></SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="showDemandModal" title="新增采购" width="900px" body-flex
      :close-on-overlay="!demandSubmitting" @close="showDemandModal = false">
      <template #body>
        <div class="purchase-entry-body">
          <section class="form-section purchase-entry-section">
            <div class="purchase-entry-section-heading">
              <h4>采购信息</h4>
            </div>
            <div class="purchase-entry-meta-grid">
              <label>
                <span><em>*</em> 发起科室</span>
                <el-select v-model="demandForm.deptCode" popper-class="md-select-popper" placeholder="请选择授权范围内科室" @change="demandForm.deptName = departments.find((item) => item.deptCode === demandForm.deptCode)?.deptName || ''">
                  <el-option label="请选择授权范围内科室" value="" />
                  <el-option v-for="dept in departments" :key="dept.deptCode" :label="dept.deptName" :value="dept.deptCode" />
                </el-select>
              </label>
              <label>
                <span><em>*</em> 采购来源</span>
                <el-select v-model="demandForm.demandSource" aria-label="采购来源"
                  :loading="purchaseSourcesLoading" :disabled="!purchaseSourceOptions.length"
                  :placeholder="purchaseSourcesLoading ? '加载中…' : '未配置采购来源'"
                >
                  <el-option v-for="option in purchaseSourceOptions" :key="option.optionId"
                    :value="option.optionValue" :label="option.optionLabel" />
                </el-select>
                <small v-if="!purchaseSourceError">{{ !purchaseSourcesLoading && !purchaseSourceOptions.length ? '请先在字段管理维护采购来源' : '选项来自字段管理 · 采购来源' }}</small>
                <button v-else type="button" class="purchase-source-retry" @click="loadPurchaseSources">{{ purchaseSourceError }}</button>
              </label>
              <div class="purchase-urgency" role="group" aria-labelledby="purchase-urgency-label">
                <span id="purchase-urgency-label">紧急程度</span>
                <div>
                  <label><input v-model="demandForm.urgentLevel" type="radio" value="normal" name="purchase-urgency" /><span>普通</span></label>
                  <label><input v-model="demandForm.urgentLevel" type="radio" value="urgent" name="purchase-urgency" /><span>紧急</span></label>
                </div>
              </div>
              <label class="pm-field-wide">
                <span>备注</span>
                <input v-model="demandForm.remark" placeholder="可填写采购说明或补充要求" />
              </label>
            </div>
          </section>

          <section class="form-section purchase-entry-section purchase-entry-detail-section">
            <div class="purchase-entry-section-heading">
              <div>
                <h4>采购明细</h4>
              </div>
              <div class="purchase-entry-summary">
                <span>已选 <strong>{{ demandValidItemCount }}</strong> 项</span>
                <span>预计金额 <strong>¥ {{ demandEstimatedAmount.toFixed(2) }}</strong></span>
              </div>
            </div>

            <div class="purchase-entry-toolbar">
              <SpdButton label="新增" tone="primary" @click="openProductPicker('hospital')">
          <template #icon><Plus :size="17" /></template>
        </SpdButton>
              <SpdButton label="科室目录新增" tone="neutral" @click="openProductPicker('department')">
          <template #icon><List :size="17" /></template>
        </SpdButton>
              <label class="purchase-entry-search">
                <Search :size="16" />
                <input v-model="demandProductSearchQuery" aria-label="商品检索" placeholder="商品编码、名称或规格" />
              </label>
            </div>

            <p v-if="entryMessage" class="inline-message" role="alert">{{ entryMessage }}</p>

            <div class="purchase-entry-table-wrap">
              <table class="master-table purchase-entry-table spd-modal-table">
                <thead>
                  <tr>
                    <th>商品编码</th>
                    <th>商品名称</th>
                    <th>规格型号</th>
                    <th>单位</th>
                    <th>采购数量</th>
                    <th>参考单价</th>
                    <th>预计金额</th>
                    <th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-if="!visibleDemandItems.length">
                    <td colspan="8">
                      <div class="purchase-entry-empty">
                        <PackagePlus :size="26" aria-hidden="true" />
                        <strong>{{ demandForm.items.length ? '没有匹配的商品' : '尚未添加商品' }}</strong>
                        <small>{{ demandForm.items.length ? '请调整检索条件' : '点击「新增」从医院目录选择，或用「科室目录新增」批量加入' }}</small>
                      </div>
                    </td>
                  </tr>
                  <tr v-for="{ item, index } in visibleDemandItems" :key="item.productCode || index">
                    <td class="purchase-code-cell">{{ productByCode(item.productCode)?.productCode || '-' }}</td>
                    <td class="purchase-product-cell">
                      {{ productByCode(item.productCode)?.productName || '-' }}
                    </td>
                    <td>{{ productByCode(item.productCode)?.specModel || '-' }}</td>
                    <td>{{ productByCode(item.productCode)?.unit || '-' }}</td>
                    <td class="purchase-quantity-cell">
                      <input v-integer-quantity v-model.number="item.quantity" type="number" min="1" step="1" :aria-label="`第 ${index + 1} 行采购数量`" />
                      <button class="ulc-action" type="button" @click="roundPackage(item)">整包取整</button>
                    </td>
                    <td>¥ {{ Number(productByCode(item.productCode)?.purchasePrice || 0).toFixed(6) }}</td>
                    <td class="purchase-amount-cell">
                      ¥ {{ (Number(item.quantity || 0) * Number(productByCode(item.productCode)?.purchasePrice || 0)).toFixed(2) }}
                    </td>
                    <td>
                      <button class="purchase-row-delete" type="button" @click="removeDemandItem(index)">
                        <Trash2 :size="15" />
                        删除
                      </button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </section>
        </div>
      </template>
      <template #footer>
          <div class="purchase-entry-footer-actions">
            <SpdButton label="取消" tone="neutral" :disabled="demandSubmitting" @click="showDemandModal = false"><template #icon><X :size="16" /></template></SpdButton>
            <SpdButton tone="neutral" :disabled="demandSubmitting || !purchaseSourceOptions.length" @click="submitDemand(true)">
          <template #icon><Plus :size="16" /></template>
          {{ demandSubmitting ? '保存中…' : '保存并新建' }}
        </SpdButton>
            <SpdButton tone="success" :disabled="demandSubmitting || !purchaseSourceOptions.length" @click="submitDemand(false)">
          <template #icon><Save :size="17" /></template>
          {{ demandSubmitting ? '保存中…' : '保存并关闭' }}
        </SpdButton>
          </div>
      </template>
    </BaseModal>

    <BaseModal :open="showCreateModal" title="新增采购订单" width="1100px" body-flex @close="showCreateModal = false">
      <template #body>
        <div class="purchase-create-body" :inert="showProductPicker && pickerScope === 'order'">
          <section class="purchase-create-panel">
            <div class="purchase-create-panel-header">
              <h4>订单信息</h4>
            </div>
            <div class="purchase-create-form-grid">
              <label>
                <span>供应商 <em>*</em></span>
                <el-select aria-label="供应商" v-model="form.supplierName" :disabled="orderItemCount > 0" :title="orderItemCount > 0 ? '清空明细后可更换供应商' : ''" popper-class="md-select-popper" placeholder="请选择供应商">
                  <el-option label="请选择供应商" value="" />
                  <el-option v-for="supplier in suppliers" :key="supplier.supplierName" :label="supplier.supplierName" :value="supplier.supplierName" />
                </el-select>
              </label>
              <label>
                <span>归属部门 <em>*</em></span>
                <select v-model="form.deptId" required>
                  <option :value="null">{{ departments.length ? '请选择订单归属部门' : '当前账号暂无可选部门' }}</option>
                  <option v-for="department in departments" :key="department.deptId" :value="department.deptId">{{ department.deptName }}</option>
                </select>
              </label>
              <label>
                <span>采购类型</span>
                <el-select v-model="form.purchaseType" popper-class="md-select-popper" placeholder="请选择采购类型">
                  <el-option label="常规采购" value="regular" />
                  <el-option label="临时采购" value="temporary" />
                  <el-option label="紧急采购" value="urgent" />
                </el-select>
              </label>
              <label>
                <span>预计到货日期</span>
                <el-date-picker v-model="form.expectedArrivalDate" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择预计到货日期" clearable popper-class="spd-select-popper" />
              </label>
              <label>
                <span>备注</span>
                <input v-model="form.remark" placeholder="如：到货地点、付款条款、质量要求等" />
              </label>
            </div>
          </section>

          <section class="purchase-create-panel">
            <div class="purchase-create-panel-header">
              <h4>耗材明细</h4>
              <span class="md-chip primary">已选 {{ orderItemCount }} 项</span>
            </div>
            <div class="purchase-create-items">
              <div class="purchase-create-search">
                <button type="button" aria-label="打开供应商商品目录" @click="openProductPicker('order')">
                  <Search :size="16" aria-hidden="true" />
                </button>
                <input v-model="productSearchQuery" aria-label="搜索商品" placeholder="搜索商品编码 / 名称 / 规格" @keydown.enter.prevent="openProductPicker('order')" />
              </div>
              <div class="purchase-create-table-wrap">
                <table class="purchase-create-table">
                  <thead><tr>
                    <th scope="col">商品编码</th><th scope="col">商品名称</th><th scope="col">规格型号</th><th scope="col">单位</th>
                    <th scope="col">采购数量</th><th scope="col">单价</th><th scope="col">金额</th><th scope="col">操作</th>
                  </tr></thead>
                  <tbody>
                    <tr v-for="(item, index) in form.items" :key="index">
                      <td>{{ item.productCode || '—' }}</td>
                      <td>
                        {{ productByCode(item.productCode)?.productName || item.productCode || '—' }}
                      </td>
                      <td>{{ productByCode(item.productCode)?.specModel || '—' }}</td>
                      <td>{{ item.unit || '—' }}</td>
                      <td><input v-integer-quantity v-model.number="item.quantity" :aria-label="`采购数量 ${index + 1}`" type="number" min="1" step="1" /></td>
                      <td>{{ item.productCode ? '¥ ' + Number(item.estimatedUnitPrice).toFixed(6) : '—' }}</td>
                      <td>{{ item.productCode ? '¥ ' + (Number(item.quantity) * Number(item.estimatedUnitPrice)).toFixed(2) : '—' }}</td>
                      <td><SpdButton icon-only tone="danger" :aria-label="`删除明细 ${index + 1}`" @click="removeItem(index)">
                        <template #icon><Trash2 :size="15" /></template>
                      </SpdButton></td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <button type="button" class="purchase-create-add" @click="openProductPicker('order')">
                <Plus :size="16" aria-hidden="true" />
                <strong>添加商品</strong>
              </button>
            </div>
            <div class="purchase-create-summary">
              <div><span>商品种类</span><strong>{{ orderItemCount }} 种</strong></div>
              <div><span>采购总数量</span><strong>{{ orderTotalQuantity }}</strong></div>
              <div><span>合计金额</span><strong>¥ {{ orderTotalAmount.toFixed(2) }}</strong></div>
            </div>
          </section>
        </div>
      </template>
      <template #footer>
          <div class="purchase-create-footer-actions">
            <SpdButton label="取消" tone="neutral" @click="showCreateModal = false"><template #icon><X :size="16" /></template></SpdButton>
            <SpdButton tone="primary" :disabled="orderSubmitting" @click="submitCreate">
              <template #icon><Save :size="15" /></template>
              {{ orderSubmitting ? '保存中…' : '保存采购订单' }}
            </SpdButton>
          </div>
      </template>
    </BaseModal>

    <BaseModal :open="showProductPicker && (pickerScope === 'order' ? showCreateModal : showDemandModal)"
      :title="pickerScope === 'order' ? '供应商商品目录' : pickerScope === 'department' ? '科室目录新增' : '新增商品'"
      width="1080px" body-flex @close="showProductPicker = false">
      <template #body>
        <p v-if="pickerScope === 'department'" class="purchase-picker-dept">发起科室：<strong>{{ demandForm.deptName }}</strong></p>
        <p v-if="pickerScope === 'order'" class="purchase-picker-dept">供应商：<strong>{{ form.supplierName }}</strong></p>
        <form class="purchase-picker-search-form" @submit.prevent="loadPickerProducts()">
          <label class="purchase-picker-search-field">
            <span>商品检索</span>
            <input v-model.trim="pickerKeyword" class="md-input" placeholder="商品编码、名称或规格" />
          </label>
          <SpdButton type="submit" label="查询" tone="primary" :disabled="pickerLoading">
            <template #icon><Search :size="16" /></template>
          </SpdButton>
        </form>
        <p v-if="pickerError" class="inline-message" role="alert">{{ pickerError }}</p>

        <div class="table-scroll purchase-picker-table-wrap">
          <table class="master-table purchase-picker-table">
            <colgroup>
              <col class="purchase-picker-select-col" />
              <col class="purchase-picker-code-col" /><col class="purchase-picker-name-col" /><col class="purchase-picker-spec-col" /><col class="purchase-picker-maker-col" /><col class="purchase-picker-unit-col" /><col class="purchase-picker-price-col" />
            </colgroup>
            <thead><tr><th scope="col">
              <input type="checkbox" class="purchase-check-input" aria-label="全选本页商品"
                :checked="pickerPageSelected" :indeterminate="!pickerPageSelected && pickerAvailableRows.some(product => pickerSelected.has(product.productCode))"
                :disabled="pickerLoading || !pickerAvailableRows.length" @change="togglePickerPage(($event.target as HTMLInputElement).checked)" />
            </th><th scope="col">商品编码</th><th scope="col">商品名称</th><th scope="col">规格型号</th><th scope="col">厂家</th><th scope="col">单位</th><th scope="col">参考单价</th></tr></thead>
            <tbody>
              <tr v-if="pickerLoading"><td colspan="7">正在加载商品目录...</td></tr>
              <tr v-for="product in pickerRows" v-else :key="product.productCode" :class="{ 'is-picked': pickerAddedItems.some(item => item.productCode === product.productCode) }">
                <td><input type="checkbox" class="picker-checkbox purchase-check-input" :aria-label="`选择商品 ${product.productCode}`" :checked="pickerSelected.has(product.productCode) || pickerAddedItems.some(item => item.productCode === product.productCode)" :disabled="pickerAddedItems.some(item => item.productCode === product.productCode)" :title="pickerAddedItems.some(item => item.productCode === product.productCode) ? '该商品已添加至当前明细' : ''" @change="togglePickerProduct(product, ($event.target as HTMLInputElement).checked)" /></td>
                <td>{{ product.productCode }}</td><td>{{ product.productName }}</td><td>{{ product.specModel || '-' }}</td>
                <td>{{ product.manufacturerName || '—' }}</td><td>{{ product.unit }}</td><td>¥ {{ Number(product.purchasePrice || 0).toFixed(6) }}</td>
              </tr>
            <tr v-if="!pickerLoading && !pickerRows.length && !pickerError"><td colspan="7">暂无符合条件的商品</td></tr>
            </tbody>
          </table>
        </div>
        <MdPagination
          :page="pickerPagination.page"
          :total-pages="Math.max(1, Math.ceil(pickerPagination.total / Math.max(pickerPagination.size, 1)))"
          :total="pickerPagination.total"
          :size="pickerPagination.size"
          :loading="pickerLoading"
          @update:page="loadPickerProducts"
          @update:size="pickerPagination.size = $event; loadPickerProducts()"
        />
      </template>
      <template #footer>
          <div class="purchase-picker-actions">
            <SpdButton label="取消" tone="neutral" @click="showProductPicker = false"><template #icon><X :size="16" /></template></SpdButton>
            <SpdButton :label="`加入采购明细${pickerSelectedCount ? `（${pickerSelectedCount}）` : ''}`" tone="primary" :disabled="!pickerSelectedCount || pickerLoading || !!pickerError" @click="addSelectedProducts"><template #icon><Plus :size="16" /></template></SpdButton>
          </div>
      </template>
    </BaseModal>

    <BaseModal :open="!!closeTarget" title="关闭采购订单" width="560px" @close="closeTarget = null">
      <template #body>
        <div v-if="closeTarget" class="close-target-body">
        <div class="close-check-panel">
          <article>
            <span>订单编号</span>
            <strong>{{ closeTarget.orderNo }}</strong>
          </article>
          <article>
            <span>数量履约</span>
            <strong>{{ closeTarget.receivedQuantity }} / {{ closeTarget.orderQuantity }}</strong>
          </article>
          <article>
            <span>剩余数量</span>
            <strong>{{ remainingQty(closeTarget) }}</strong>
          </article>
        </div>
        <label class="pm-field-block">
          <span>关闭原因</span>
          <textarea v-model="closeReason" rows="4" placeholder="请填写关闭原因，系统将写入订单跟踪和审计日志" />
        </label>
        </div>
      </template>
      <template #footer>
          <SpdButton label="取消" tone="neutral" @click="closeTarget = null"><template #icon><X :size="16" /></template></SpdButton>
          <SpdButton label="确认关闭" tone="warning" :disabled="!closeReason.trim()" @click="submitClose"><template #icon><Ban :size="16" /></template></SpdButton>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
.purchase-orders-list :deep(.md-table-toolbar-main) { flex-wrap: wrap; width: 100%; }
.purchase-orders-list :deep(.el-table__row) { height:64px; }
.purchase-orders-list :deep(.ulc-actions) { flex-wrap:nowrap !important; gap:6px; }
.purchase-row-menu { display:grid; gap:4px; padding:6px; }
.order-detail-summary { display:grid; grid-template-columns:repeat(auto-fit,minmax(125px,1fr)); gap:8px; margin-bottom:10px; }
.order-detail-summary > span { display:grid; gap:4px; padding:8px; border:1px solid var(--spd-p-border); }
.order-detail-table { width:100%; min-width:720px; }
.order-detail-table :is(th,td) { padding-inline:6px; overflow-wrap:anywhere; }
.order-detail-number { text-align:right; font-variant-numeric:tabular-nums; white-space:nowrap; }
.order-detail-table tfoot { background:var(--spd-p-bg-muted); font-weight:600; text-align:right; }
.order-detail-options { margin:0 0 8px; }
.order-detail-options > div { display:flex; flex-wrap:wrap; gap:10px; padding:6px 0; }
.order-detail-footer-actions { margin-inline-start:auto; }

.purchase-demand-heading { margin: 8px 0 12px; }
.purchase-demand-heading h3 { margin: 0 0 4px; font-size: var(--spd-font-size-xl); }
.purchase-demand-heading p { margin: 0; color: var(--spd-p-text-muted); font-size: var(--spd-font-size-sm); }
.purchase-demand-list :deep(.md-table-toolbar-main) {
  flex: 1 1 100%;
  justify-content: space-between;
  min-width: 0;
}
.purchase-demand-buttons {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.purchase-demand-inline { display: inline-flex; align-items: center; gap: 6px; white-space: nowrap; }
.purchase-demand-inline :deep(button) { min-height: 26px; padding: 0 2px; }
.purchase-demand-item-count {
  padding: 2px 5px;
  border-radius: 4px;
  background: var(--spd-p-bg-muted);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
}
.purchase-demand-list :deep(.el-table__row) { height: 64px; }
.purchase-demand-list :deep(.spd-status-chip__label) { white-space: nowrap; }
.purchase-demand-list :deep(.purchase-demand-row-actions) { flex-wrap: nowrap !important; gap: 5px; }
.purchase-demand-row-actions .ulc-action { min-height: 26px; min-width: 0; padding-inline: 5px; white-space: nowrap; }
.purchase-entry-search { width: auto; flex: 1 1 180px; min-width: 0; }
.purchase-entry-toolbar { flex-wrap: wrap; }
.purchase-entry-table input { width: 64px; }
.purchase-entry-table th,
.purchase-entry-table td { padding-inline: 8px; }
.purchase-entry-empty {
  display: grid;
  min-height: 132px;
  align-content: center;
  justify-items: center;
  gap: 7px;
}
.purchase-entry-empty small,
.purchase-entry-empty svg,
.purchase-entry-meta-grid small { color: var(--spd-p-text-muted); }
.purchase-source-retry {
  border: 0;
  padding: 0;
  background: transparent;
  color: var(--spd-p-danger-strong);
  text-align: start;
  cursor: pointer;
}
.purchase-urgency { display: grid; gap: 6px; min-width: 0; }
.purchase-urgency > div { display: flex; }
.purchase-urgency label { position: relative; }
.purchase-urgency input[type='radio'] { position: absolute; opacity: 0; width: 1px; height: 1px; }
.purchase-urgency label > span {
  display: grid;
  place-items: center;
  height: var(--purchase-info-control-height);
  box-sizing: border-box;
  min-width: 68px;
  border: 1px solid var(--spd-p-border);
  cursor: pointer;
}
.purchase-urgency input:checked + span { background: var(--spd-p-primary); color: white; }
.purchase-urgency input:focus-visible + span { outline: 2px solid var(--spd-p-primary); outline-offset: 2px; }

@media (max-width: 680px) {
  .purchase-entry-meta-grid { grid-template-columns: minmax(0, 1fr); }
}

.order-operation-body { display: grid; gap: 12px; }
.order-operation-order { display: flex; align-items: center; gap: 8px; color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); }
.order-operation-order strong { color: var(--spd-p-text-strong); font-family: var(--spd-font-family-mono); }
.order-operation-body label { display: grid; gap: 6px; color: var(--spd-p-text-strong); font-size: var(--spd-font-size-sm); font-weight: 600; }
.order-operation-body textarea {
  width: 100%;
  box-sizing: border-box;
  padding: 8px 10px;
  border: 1px solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius, 6px);
  background: var(--spd-p-field-bg);
  color: var(--spd-p-field-text);
  font: inherit;
  resize: vertical;
}

.close-target-body { display: grid; gap: 12px; }

.tracking-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.purchase-picker-dept {
  margin: 0 0 10px;
  padding: 7px 12px;
  border-radius: 6px;
  /* 浅底深字（此前误用近黑底配深灰字，几乎不可见） */
  background: var(--spd-p-bg-muted);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
  flex-shrink: 0;
}

.purchase-picker-dept strong {
  color: var(--spd-p-primary);
  margin-left: 4px;
  font-weight: 600;
}

.purchase-picker-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.purchase-entry-search > span {
  flex-shrink: 0;
  white-space: nowrap;
}

.purchase-entry-section {
  margin: 0 0 16px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 16px;
  background: var(--spd-p-bg);
}

.purchase-entry-detail-section {
  margin-bottom: 0;
}

.purchase-entry-section-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 14px;
}

.purchase-entry-section-heading h4,
.purchase-entry-section-heading small {
  display: block;
  margin: 0;
}

.purchase-entry-section-heading h4 {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-lg);
}

.purchase-entry-section-heading small {
  margin-top: 4px;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.purchase-entry-meta-grid {
  --purchase-info-control-height: var(--spd-p-field-height, 34px);
  display: grid;
  grid-template-columns: repeat(3, minmax(180px, 1fr));
  gap: 14px;
  align-items: start;
}

.purchase-entry-meta-grid > label,
.purchase-urgency {
  display: grid;
  gap: 6px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.purchase-entry-meta-grid > label > span:first-child,
.purchase-urgency > span {
  line-height: 20px;
}

.purchase-entry-meta-grid > label > .el-select,
.purchase-entry-meta-grid > label > input,
.purchase-entry-meta-grid :deep(.el-select__wrapper) {
  height: var(--purchase-info-control-height);
  min-height: var(--purchase-info-control-height);
  box-sizing: border-box;
}

.purchase-entry-meta-grid em {
  color: var(--spd-p-danger);
  font-style: normal;
}

.purchase-entry-meta-grid input,
.purchase-entry-meta-grid .el-select,
.purchase-entry-table input,
.purchase-entry-table .el-select {
  min-height: 38px;
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  padding: 0 10px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font: inherit;
}

.purchase-entry-meta-grid input:focus,
.purchase-entry-meta-grid .el-select:focus,
.purchase-entry-table input:focus,
.purchase-entry-table .el-select:focus,
.purchase-entry-search:focus-within {
  border-color: var(--spd-p-primary);
  outline: 2px solid color-mix(in srgb, var(--spd-p-primary) 12%, transparent);
  outline-offset: 0;
}

.purchase-entry-remark {
  grid-column: span 3;
}

.purchase-entry-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.purchase-entry-summary span {
  border: 1px solid var(--spd-p-primary-border);
  border-radius: 999px;
  padding: 5px 10px;
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-base);
}

.purchase-entry-summary strong {
  color: var(--spd-p-primary);
}

.purchase-entry-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}

.purchase-entry-search {
  display: flex;
  align-items: center;
  width: min(360px, 100%);
  min-height: 38px;
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  padding: 0 10px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-muted);
}

.purchase-entry-search input {
  width: 100%;
  border: 0;
  outline: 0;
  padding: 0 0 0 8px;
  background: transparent;
  font: inherit;
}

.purchase-entry-table-wrap {
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
}

.purchase-entry-table {
  min-width: 780px;
  width: 100%;
}

.purchase-entry-table th {
  white-space: nowrap;
  background: var(--spd-p-bg-subtle);
}

.purchase-entry-table td {
  vertical-align: middle;
}

.purchase-entry-table .el-select {
  width: 100%;
  min-width: 250px;
}

.purchase-entry-table input {
  width: 88px;
}

.purchase-row-delete {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 0;
  padding: 5px 2px;
  background: transparent;
  color: var(--spd-p-danger);
  cursor: pointer;
  font: inherit;
}

.purchase-row-delete:disabled {
  color: var(--spd-p-text-secondary);
  cursor: not-allowed;
}

.purchase-entry-footer {
  padding: 14px 22px;
  border-top: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg);
}

.purchase-entry-footer > span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.purchase-entry-footer > div {
  display: flex;
  align-items: center;
  gap: 10px;
}

.close-check-panel {
  display: grid;
  grid-template-columns: repeat(3, minmax(120px, 1fr));
  gap: 12px;
  margin: 18px 0;
}

.close-check-panel article {
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 12px;
  background: var(--spd-p-bg-muted);
}

.close-check-panel span,
.close-check-panel strong {
  display: block;
}

.close-check-panel span {
  color: var(--spd-p-text-secondary);
}

.close-reason-field {
  display: grid;
  gap: 8px;
  margin-bottom: 18px;
}

.close-reason-field textarea {
  width: 100%;
  resize: vertical;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 10px;
  font: inherit;
}

.purchase-smart-modal {
  width: min(1280px, 94vw);
}

.purchase-smart-modal header p {
  margin: 0 0 4px;
  color: var(--spd-p-text-secondary);
}

.purchase-detail-modal {
  max-width: 1100px;
  width: 92vw;
}

.purchase-detail-modal table {
  margin: 0;
}

</style>

<style scoped>
/* =====================================================================
   采购管理 样式优化
   ---------------------------------------------------------------------
   目标：整体切到主数据 md-* 设计语言（页头 + 卡片工作区 + md 表格）。
   1. 页面外壳：md-page 纵向 flex，去掉原 breadcrumb/detail-heading 双段标题
   2. 工作区卡片：页签 / 工具条 / 查询区 / 表格 四段式，与其他菜单一致
   3. 表格：md-table 密度（13px / 10px 12px）、sticky 表头、卡片化滚动容器
   4. 业务列强化：单据号等宽、金额右对齐、选中行主色条、状态徽标收敛
   ===================================================================== */

/* ---------- 数字列：居中 + 等宽数字 ----------
   与统一列表标准一致：金额 / 数量类单元格与普通列一样**居中**，
   数字使用等宽字体便于纵向比对。
   具体样式统一由 styles/list/unified-list.css 的 .ulc-number 提供，
   这里不再重复定义，避免各页面出现不同的对齐口径。 */

.purchase-page.md-page {
  /* md-page 自带 padding-bottom 40px，这里只收紧顶部间距 */
  padding: 16px 20px 24px;
  gap: 14px;
}

/* ---------- 工作区卡片 ---------- */
.purchase-workspace {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  background: transparent;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  padding: 0;
}

/* ---------- 页签 ---------- */
.purchase-tabs {
  gap: 6px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--md-border-soft, var(--spd-border-subtle));
}

.purchase-tabs button {
  min-height: 30px;
  padding: 0 14px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  border-radius: var(--md-radius, 6px);
}

/* ---------- 动作条 ----------
   用户诉求（2026-12）：删除「业务动作」标题区块，
   所有操作按钮与「列设置」放在同一行（工具条右侧同排）。

   本页动作区不再使用带边框 / 背景的 .hospital-action-row.purchase-toolbar，
   改用全站统一的 .spd-action-bar（flex + space-between + align-items:center）。
   基础布局由 styles/components/spd-filter-bar.css 提供，这里只做本页微调。 */
.purchase-page .spd-action-bar {
  margin-bottom: 12px;
}

/* ---------- 列表工具条：业务动作按钮 + 列设置 同一行 ----------
   .md-table-toolbar-main 是 MdDataTableCard 的工具条容器，
   这里把「业务动作按钮 + 列设置」并排放进同一个 flex 行，
   列设置靠右（margin-left:auto），与「待审批目录」「医院目录」一致。 */
.pm-toolbar-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  width: 100%;
  min-width: 0;
}

.pm-toolbar-row .ulc-col-settings {
  margin-left: auto;
  position: relative;
}

.purchase-page .spd-action-bar .section-title {
  margin-bottom: 0;
  padding-bottom: 0;
  border-bottom: 0;
}

.purchase-page .spd-action-bar .inline-select {
  min-width: 140px;
}

.purchase-query-actions {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  min-height: 50px;
  padding-bottom: 2px;
}

.purchase-product-picker tr.is-picked {
  background: var(--spd-success-bg, var(--spd-p-primary-bg));
}

.purchase-product-picker tr.is-picked td {
  color: var(--spd-text-secondary, var(--spd-p-text-secondary));
}

.purchase-product-picker .picker-checkbox {
  cursor: pointer;
}

.purchase-product-picker .picker-checkbox:checked:disabled,
.purchase-product-picker .picker-checkbox:disabled:checked {
  accent-color: var(--spd-success, var(--spd-p-success));
  cursor: not-allowed;
}

.purchase-picker-table .master-table {
  font-size: var(--spd-font-size-base) !important;
  line-height: var(--spd-lh-base);
}

.purchase-picker-table .master-table thead th {
  font-size: var(--spd-font-size-table-head) !important;
  padding: 10px 12px !important;
}

.purchase-picker-table .master-table tbody td {
  font-size: var(--spd-font-size-base) !important;
  padding: 10px 12px !important;
  line-height: var(--spd-lh-base);
}

.purchase-query-actions .btn {
  min-height: 30px;
  padding: 0 14px;
  font-size: var(--spd-font-size-base);
}

.purchase-query-actions .btn svg {
  width: 15px;
  height: 15px;
  flex-shrink: 0;
}

.inline-message {
  margin: 0;
  padding: 10px 14px;
  border: 1px solid var(--spd-primary-border);
  border-radius: var(--md-radius, 6px);
  color: var(--spd-primary-text);
  background: var(--spd-primary-bg);
  font-size: var(--spd-font-size-sm);
}

.inline-select {
  min-height: 30px;
  font-size: var(--spd-font-size-base);
}

.inline-field {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

/* =====================================================================
   采购管理 · 弹窗内部共享样式（配合 BaseModal 标准弹窗组件）
   ---------------------------------------------------------------------
   约定：
   1. 弹窗外壳完全交给 BaseModal，本文件只负责「内容区」排版。
   2. 严禁「框套框」：分区用 .pm-section（无边框、仅标题带竖条），
      表单控件一律只有一层边框（.pm-field-grid / .pm-search 内层透明）。
   ===================================================================== */

/* ---------- 业务场景切换（新增采购） ---------- */
.pm-mode-switch {
  margin-bottom: 14px;
  padding: 12px 14px;
  background: var(--spd-p-bg-subtle);
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
}

.pm-mode-switch-title {
  margin: 0 0 8px;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 700;
}

.pm-mode-radio {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.pm-mode-radio :deep(.el-radio-button__inner) {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 14px;
  border: 1px solid var(--spd-p-border) !important;
  border-radius: 6px !important;
  box-shadow: none !important;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
}

.pm-mode-radio :deep(.el-radio-button__original-radio:checked + .el-radio-button__inner) {
  background: var(--spd-p-primary);
  border-color: var(--spd-p-primary) !important;
  color: #fff;
}

.pm-mode-option {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.pm-mode-switch-hint {
  margin: 8px 0 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
  line-height: 1.6;
}

/* ---------- 扁平分区（无嵌套边框） ---------- */
.pm-section {
  margin-bottom: 16px;
}

.pm-section:last-child {
  margin-bottom: 0;
}

.pm-section-heading {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
  padding-left: 10px;
  border-left: 3px solid var(--spd-p-accent-bar-gradient);
}

.pm-section-heading h4 {
  margin: 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

.pm-section-heading small {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

.pm-section-summary {
  display: inline-flex;
  align-items: center;
  gap: 14px;
  margin-left: auto;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.pm-section-summary strong {
  color: var(--spd-p-primary-strong);
  font-weight: 700;
}

/* ---------- 表单栅格：控件只有一层边框 ---------- */
.pm-field-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 12px 16px;
}

.pm-field-grid label {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.pm-field-grid label > span {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.pm-field-grid label > span em {
  color: var(--spd-p-danger);
  font-style: normal;
}

.pm-field-grid input,
.pm-field-grid select,
.pm-field-block textarea {
  width: 100%;
  padding: 7px 10px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-family: inherit;
}

.pm-field-grid input:focus,
.pm-field-grid select:focus,
.pm-field-block textarea:focus {
  outline: none;
  border-color: var(--spd-p-primary);
}

.pm-field-wide {
  grid-column: 1 / -1;
}

.pm-field-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 12px;
}

.pm-field-block > span {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

/* ---------- 工具条 + 单边框检索框 ---------- */
.pm-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.pm-search {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex: 1 1 240px;
  min-width: 0;
  padding: 6px 10px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
}

.pm-search > span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  white-space: nowrap;
}

/* 内层输入框必须完全透明，否则与 .pm-search 外框叠成「框套框」。
   注意：全局表单样式给 input/select 加了高特异性边框规则，
   这里用 .pm-search .pm-search__input 提升特异性把它压掉。 */
.pm-search .pm-search__input {
  flex: 1 1 auto;
  min-width: 0;
  padding: 0;
  background: transparent;
  border: none !important;
  outline: none;
  box-shadow: none;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-family: inherit;
}

.pm-search:focus-within {
  border-color: var(--spd-p-primary);
}

/* =====================================================================
   标准弹窗内容层补充样式
   ---------------------------------------------------------------------
   弹窗外壳来自 components/common/BaseModal.vue，
   内容层基础规格来自 styles/components/spd-modal-template.css
   （.spd-modal-split / .spd-modal-form / .spd-modal-table）。
   本节只补充本页特有的补充规则。
   ===================================================================== */

/* ---------- 弹窗内检索框：高度与「查询」按钮对齐 ----------
   用户诉求：「输入框、按钮的高度必须与『查询』按钮高度对齐
   （用 --spd-p-field-height / --spd-p-control-height，当前值 34px）」。
   .pm-search 是带外框的检索容器，需要整体锁死为字段高度，
   内层 input 撑满并去掉自身边框，避免「框套框」。 */
.pm-search-field {
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  padding: 0 var(--spd-p-field-padding-x);
  border-radius: var(--spd-p-field-radius);
  flex: 1 1 260px;
}

.pm-search-field > span {
  font-size: var(--spd-font-size-sm);
}

.pm-search-field .pm-search__input {
  height: 100%;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-base);
}

/* 工具条内的按钮同样锁死高度，保证与检索框同一水平线 */
.pm-toolbar .spd-btn,
.pm-picker-toolbar .spd-btn {
  min-height: var(--spd-p-field-height);
  height: var(--spd-p-field-height);
}

/* ---------- 弹窗内表格补充列样式 ----------
   【注意】scoped 样式把作用域属性加到选择器最后一个元素上，
   表头 / 单元格是后代元素，必须用 :deep() 才能命中。 */
.pm-demand-table,
.pm-order-table,
.pm-picker-table {
  min-width: 100%;
}

.pm-demand-table :deep(.col-num),
.pm-order-table :deep(.col-num),
.pm-picker-table :deep(.col-num) {
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  white-space: nowrap;
}

.pm-demand-table :deep(.col-actions),
.pm-order-table :deep(.col-actions) {
  text-align: center;
  white-space: nowrap;
}

.pm-demand-table :deep(.col-check),
.pm-picker-table :deep(.col-check) {
  width: 46px;
  text-align: center;
}

/* ---------- 弹窗内数字输入框：与字段高度一致 ---------- */
.pm-qty-input-native {
  box-sizing: border-box;
  width: 92px;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  padding: 0 8px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-size: var(--spd-font-size-base);
  background: var(--spd-p-field-bg);
  border: var(--spd-p-field-border-width) solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius);
  color: var(--spd-p-field-text);
  font-family: inherit;
}

.pm-qty-input-native:focus {
  outline: none;
  border-color: var(--spd-p-field-focus-border);
  box-shadow: 0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring);
}

/* ---------- 采购需求表单：两列栅格 ---------- */
.pm-demand-form,
.pm-order-form {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px 16px;
}

.pm-demand-form .pm-field-wide {
  grid-column: 1 / -1;
}

.pm-order-form .pm-field-wide {
  grid-column: 1 / -1;
}

/* 日期选择器在表单栅格里占满一列 */
.pm-date-picker {
  width: 100%;
}

/* ---------- 订单明细：商品选择下拉 + 编码提示 ---------- */
.pm-order-product-select {
  width: 100%;
  min-width: 220px;
}

.pm-order-item-meta {
  display: block;
  margin-top: 2px;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

.pm-order-item-meta.is-placeholder {
  color: var(--spd-p-text-muted);
}

/* ---------- 订单跟踪：标准列表（页面级） ----------
   ---------------------------------------------------------------------
   订单跟踪的明细表与履约轨迹表都已改为标准 <el-table class="ulc-table">，
   因此表头主色实底 + 白字、行底纯白无斑马纹、保留 Hover 高亮、
   粘性表头、横向滚动条轨道等全部由全局 unified-list.css 承担，
   这里**不再**重复画一遍（原先针对原生 <table> 的覆盖规则已随之删除）。

   只保留本页特有的两条：
     1. 表格外壳必须再撑满一次（孙级选择器，见下方高度链）；
     2. 履约轨迹卡片不与明细表争剩余高度。 */
.pm-tracking-table-wrap,
.pm-tracking-trace-wrap {
  flex: 1 1 auto;
  min-height: 0;
}

/* 明细表外壳（.ulc-table-wrap）撑满卡片内剩余高度 */
.pm-tracking-card > .md-table-wrap > .ulc-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* ---------- 商品选择器：已加入明细的行做淡化处理 ---------- */
.pm-picker-table :deep(tr.is-picked td) {
  color: var(--spd-p-text-muted);
}

/* ---------- 表格 ---------- */
.pm-table-wrap {
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 6px;
  overflow: hidden;
}

.pm-table {
  width: 100%;
}

.pm-table th,
.pm-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--spd-p-border-subtle);
  font-size: var(--spd-font-size-sm);
}

.pm-table th {
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-text-strong);
  font-weight: 700;
  text-align: left;
}

/* ---------- 事实网格（关闭订单 / 驳回等） ---------- */
.pm-fact-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 10px;
}

.pm-fact-grid article {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  background: var(--spd-p-bg-subtle);
  border-radius: 6px;
}

.pm-fact-grid span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

.pm-fact-grid strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

/* ---------- 提示文案 ---------- */
.pm-action-prompt {
  margin: 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  line-height: 1.7;
}

.pm-picker-dept {
  margin: 0 0 10px;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.pm-foot-hint {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

/* =====================================================================
   智能补货分析弹窗内容排版（标准弹窗 BaseModal 内）
   ---------------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）由
   frontend/src/components/common/BaseModal.vue 提供，
   本页只描述弹窗**内容**的排版规则：
     - pm-body         内容区纵向节奏
     - pm-fact-grid    扁平化指标条（单行横向，不叠卡片边框）
     - pm-table-wrap   表格容器（1px 细边框，无「框中框」）
     - pm-table        主色实底表头 + 斑马纹 + 吸顶
     - pm-qty-input    建议采购数量（el-input-number，无微调箭头）
   ===================================================================== */
.pm-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* 扁平化指标条：同一行等距对齐，无卡片边框包裹 */
.pm-fact-grid-4 {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}
.pm-fact-grid-4 > div {
  min-width: 0;
  padding: 6px 10px;
  border-radius: 6px;
  background: var(--spd-p-bg-subtle);
  /* 单行横向排布（标签与数值同行），保持业务页密集可扫读 */
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex-wrap: wrap;
}
.pm-fact-grid-4 dt {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
  white-space: nowrap;
}
.pm-fact-grid-4 dd {
  margin: 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  overflow-wrap: anywhere;
}

/* 表格容器：1px 细边框，避免「框中框」 */
.pm-table-wrap {
  overflow-x: auto;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
  background: var(--spd-p-bg);
}
.pm-table {
  width: 100%;
  min-width: 1380px;
}
.pm-table-wide {
  min-width: 2200px;
}
/* 表头：主色实底 + 加粗白字（与标准页「待审批目录」一致） */
.pm-table thead th {
  position: sticky;
  top: 0;
  z-index: 3;
  background: var(--spd-p-primary, #1f6f6d) !important;
  color: var(--spd-p-text-on-primary, #ffffff) !important;
  font-weight: 700 !important;
  letter-spacing: 0.2px;
  border-right-color: color-mix(in srgb, var(--spd-p-bg) 32%, var(--spd-p-primary, #1f6f6d)) !important;
}
.pm-table th,
.pm-table td {
  border-bottom: 1px solid var(--spd-p-border-subtle, var(--spd-border-subtle)) !important;
}
.pm-table tbody td {
  padding: 14px 12px !important;
  vertical-align: middle;
}
.pm-table tbody tr:nth-child(even) td {
  background: var(--spd-p-bg-page, var(--ulc-row-stripe)) !important;
}
.pm-table tbody tr:hover td {
  background: var(--spd-p-primary-bg, var(--ulc-row-hover)) !important;
}
.pm-empty {
  padding: 24px 12px !important;
  text-align: center;
}

/* 商品单元格：名称 + 编码/规格 两行 */
.pm-product-cell {
  display: grid;
  gap: 2px;
}
.pm-product-cell strong {
  color: var(--spd-p-text-strong) !important;
  font-weight: 600;
}
.pm-product-cell small {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

/* 建议采购数量：单层边框、无微调箭头 */
.pm-quantity-cell {
  text-align: center;
}
.pm-qty-input {
  width: 92px;
}
.pm-qty-input :deep(.el-input__wrapper) {
  padding: 0 8px;
  text-align: center;
}
.pm-qty-input :deep(.el-input__inner) {
  text-align: center;
  font-weight: 600;
}

.pm-dialog-footer-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.action-hint {
  color: var(--spd-text-tertiary);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
  margin-left: auto;
}

.action-row--orders .inline-select,
.action-row--tracking .inline-select {
  display: none;
}

/* ---------- 查询区 ----------
   筛选区已统一改用 SpdFilterBar 组件，
   栅格列数 / 换行规则 / 控件高度 / 操作区位置全部由
   styles/components/spd-filter-bar.css 的「标准规则」统一控制，
   本页不再覆写列数与间距（避免各页各写一套换行规则）。 */

/* ---------- 列表滚动容器 ---------- */
.purchase-list-scroll {
  max-height: max(300px, calc(100dvh - 420px));
  border: 1px solid var(--md-border-soft, var(--spd-border-subtle));
  border-radius: var(--md-radius, 6px);
  background: var(--md-bg-card, var(--spd-p-bg));
  scrollbar-width: thin;
  scrollbar-color: var(--md-border, var(--spd-border-default)) transparent;
}

.purchase-list-scroll::-webkit-scrollbar {
  width: 8px;
  height: 8px;
}

.purchase-list-scroll::-webkit-scrollbar-thumb {
  background: var(--md-border, var(--spd-border-default));
  border-radius: 4px;
}

/* ---------- 表格：md 密度 ---------- */
/* .master-table 的 padding / font-size 由 spd-override.css 以 !important
   统一设定，覆盖时需同级 !important 才能进入同一优先级层级 */
.purchase-table {
  min-width: 100%;
  width: 100%;
  font-size: var(--spd-font-size-base) !important;
  line-height: var(--spd-lh-base);
}

.purchase-table thead th {
  position: sticky;
  top: 0;
  z-index: 3;
  padding: 10px 12px !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700;
  letter-spacing: 0.2px;
  white-space: nowrap;
  color: var(--md-text-heading) !important;
  background: var(--spd-p-bg-subtle) !important;
  border-bottom: 1px solid var(--md-border, var(--spd-border-default)) !important;
}

.purchase-table tbody td {
  padding: 10px 12px !important;
  font-size: var(--spd-font-size-base) !important;
  line-height: var(--spd-lh-base);
  color: var(--md-text) !important;
  border-bottom: 1px solid var(--md-border-soft, var(--spd-border-subtle)) !important;
  vertical-align: middle;
}

.purchase-table tbody tr:nth-child(even) td {
  background: var(--md-bg-muted, var(--spd-p-row-stripe));
}

.purchase-table tbody tr:hover td {
  background: var(--md-primary-soft, var(--spd-bg-active)) !important;
}

.purchase-table tbody td strong {
  color: var(--md-text-heading) !important;
  font-weight: 600;
}

.purchase-table tbody td small {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
  margin-top: 1px;
}

/* ---------- 单据号 / 金额 ---------- */
.document-no-cell {
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-base) !important;
  font-weight: 600;
  color: var(--md-text-heading) !important;
  white-space: nowrap;
}

/* ---------- 选择列 ---------- */
.order-select-column {
  width: 44px;
  text-align: center;
}

.order-select-column input {
  width: 14px;
  height: 14px;
  accent-color: var(--md-primary, var(--spd-primary));
  cursor: pointer;
  vertical-align: middle;
  margin: 0;
}

/* 选中订单：淡背景 + 左侧主色条 */
.selected-order-row td {
  background: var(--md-primary-soft, var(--spd-primary-bg)) !important;
}

.selected-order-row td:first-child {
  box-shadow: inset 3px 0 0 var(--md-primary, var(--spd-primary));
}

/* 【已移除】.purchase-table .status-badge 局部样式（20px 高 / 999px 圆角）。
   列表状态条统一改用 <SpdStatusChip>（styles/components/spd-status-chip.css），
   全站共享同一套高度 / 内边距 / 圆角 / 浅底深字配色。 */

/* ---------- 行内操作 ---------- */
.row-actions {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  flex-wrap: wrap;
}

.row-actions .btn-text {
  min-height: 24px;
  padding: 0 8px;
  font-size: var(--spd-font-size-base);
}

/* ---------- 履约进度 ---------- */
.fulfillment-cell {
  display: grid;
  gap: 3px;
  min-width: 88px;
}

.fulfillment-cell span {
  font-variant-numeric: tabular-nums;
  font-size: var(--spd-font-size-sm);
  color: var(--md-text-muted, var(--spd-text-tertiary));
}

.fulfillment-cell i {
  display: block;
  height: 3px;
  border-radius: 2px;
  background: var(--md-border-soft, var(--spd-border-subtle));
  overflow: hidden;
}

.fulfillment-cell b {
  display: block;
  height: 100%;
  border-radius: 2px;
  background: var(--md-primary, var(--spd-primary));
  transition: width 0.2s ease;
}

/* ---------- 剩余数量 ---------- */
.quantity-gap {
  display: inline-flex;
  align-items: center;
  min-height: 20px;
  padding: 0 8px;
  border-radius: var(--md-radius-sm, 4px);
  font-variant-numeric: tabular-nums;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.quantity-gap.pending {
  color: var(--spd-warning-text, var(--spd-p-warning-text));
  background: var(--spd-warning-bg, var(--spd-p-warning-bg));
}

.quantity-gap.done {
  color: var(--spd-success-text, var(--spd-p-success-text));
  background: var(--spd-success-bg, var(--spd-p-success-bg));
}

/* ---------- 明细角标 ---------- */
.item-count-badge {
  display: inline-flex;
  align-items: center;
  margin-left: 5px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--md-bg-muted, var(--spd-bg-page));
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
}

.item-summary {
  color: var(--md-text-secondary, var(--spd-text-secondary));
  font-size: var(--spd-font-size-sm);
}

.demand-group-items-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* ---------- 空状态 ---------- */
.purchase-table .approval-empty {
  padding: 52px 16px;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-base);
  text-align: center;
}

.btn-danger-soft {
  border-color: var(--spd-danger-border) !important;
  background: var(--spd-danger-bg) !important;
  color: var(--spd-danger-text) !important;
}

.btn-danger-soft:hover:not(:disabled) {
  border-color: var(--spd-danger) !important;
  background: color-mix(in srgb, var(--spd-danger) 12%, var(--spd-p-bg)) !important;
  color: var(--spd-danger-text) !important;
}

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .purchase-page.md-page {
    padding: 12px 12px 20px;
  }

  .purchase-workspace {
    padding: 12px 12px 14px;
  }

  .purchase-list-scroll {
    max-height: max(240px, calc(100dvh - 380px));
  }
}

.order-detail-body {
  min-height: 0;
  overflow: auto;
  padding: 18px 22px;
  background: var(--spd-p-bg-page);
}

.order-detail-summary {
  margin-bottom: 14px;
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
  padding: 12px 14px;
  background: var(--spd-p-bg);
}

.order-detail-summary strong {
  color: var(--spd-p-success-text);
}

.order-detail-table-wrap {
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
  background: var(--spd-p-bg);
}

.order-detail-table {
  min-width: 2400px;
}

.order-detail-table th {
  white-space: nowrap;
}

.order-detail-table td {
  min-width: 110px;
  vertical-align: middle;
}

.order-detail-table td:nth-child(3),
.order-detail-table td:nth-child(4),
.order-detail-table td:nth-child(5),
.order-detail-table td:nth-child(6),
.order-detail-table td:nth-child(13),
.order-detail-table td:nth-child(14),
.order-detail-table td:nth-child(15) {
  min-width: 160px;
}

.order-operation-body {
  display: grid;
  gap: 16px;
  margin: 18px 0;
}

.order-operation-order,
.order-operation-body label {
  display: grid;
  gap: 6px;
}

.order-operation-order {
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
  padding: 12px;
  background: var(--spd-p-bg-page);
}

.order-operation-order span,
.order-operation-body label > span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.order-operation-body textarea {
  resize: vertical;
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
  padding: 10px;
  color: var(--spd-p-text);
  font: inherit;
}

.order-attachment-body {
  display: grid;
  grid-template-columns: 340px minmax(0, 1fr);
  gap: 16px;
  min-height: 0;
  padding: 16px;
  background: var(--spd-p-bg-page);
}

.order-attachment-list,
.order-attachment-preview {
  min-height: 0;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
}

.order-attachment-list {
  overflow: auto;
  padding: 12px;
}

.order-attachment-list ul {
  list-style: none;
  margin: 12px 0 0;
  padding: 0;
}

.order-attachment-list li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  border-bottom: 1px solid var(--spd-p-bg-muted);
  padding: 10px 2px;
}

.order-attachment-list li > div {
  display: grid;
  min-width: 0;
  gap: 3px;
}

.order-attachment-list strong {
  overflow: hidden;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.order-attachment-list small {
  color: var(--spd-p-text-muted);
}

.order-attachment-preview {
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background: var(--spd-p-text-strong);
}

.order-attachment-preview img,
.order-attachment-preview iframe {
  width: 100%;
  height: 100%;
  max-width: 100%;
  border: 0;
  object-fit: contain;
}

.order-attachment-preview .approval-empty {
  display: flex;
  align-items: center;
  flex-direction: column;
  justify-content: center;
  gap: 10px;
}

.smart-replenishment-table {
  min-width: 1380px;
}

.smart-replenishment-table th,
.smart-replenishment-table td {
  border-bottom: 1px solid var(--spd-p-text);
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}


.fulfillment-cell {
  min-width: 120px;
}

.fulfillment-cell span {
  display: block;
  margin-bottom: 6px;
  color: var(--spd-p-text-secondary);
}

.fulfillment-cell i {
  display: block;
  width: 100%;
  height: 6px;
  overflow: hidden;
  border-radius: 999px;
  background: var(--spd-p-bg-muted);
}

.fulfillment-cell b {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--spd-p-primary);
}

.quantity-gap {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 54px;
  min-height: 30px;
  border-radius: 8px;
  font-weight: 700;
}

.quantity-gap.pending {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
}

.quantity-gap.done {
  color: var(--spd-p-primary);
  background: var(--spd-p-primary-bg);
}

/* ============================================================
   订单跟踪 · 标准页布局
   ------------------------------------------------------------
   用户诉求：筛选在上、列表在下（与「医院目录」等标准页同构）。
   高度链（与其它标准列表页一致）：
     .purchase-workspace        flex column，剩余高度分给 .tracking-panel
       .tracking-panel          flex column
         .pm-tracking-filter    flex: 0 0 auto   筛选区按内容高度
         .pm-tracking-card      flex: 1 1 auto   列表卡片吃掉剩余高度
           .md-table-wrap        flex: 1 1 auto   表格宿主，内部滚动
             .pm-tracking-table-wrap  表格容器
   ============================================================ */

/* 【高度链补齐 · 列表卡片必须吃满剩余高度】
   ---------------------------------------------------------------------
   全站标准规则是
     .spd-content-inner > .purchase-page > :has(> .md-table-card) { flex: 1 1 auto }
   —— 只有当**页面壳的直接子级**里直接挂着 .md-table-card 时才生效。

   订单跟踪页签的结构多了一层：
     .purchase-page > .purchase-workspace > .tracking-panel > .md-table-card
   列表卡片藏在 .tracking-panel 里，:has(> .md-table-card) 匹配不到
   .purchase-workspace，于是它保持 flex: 0 1 auto（按内容高度），
   结果：列表卡片停在 320px 的下限，页面下方留出大片空白。

   这里显式让工作区在订单跟踪页签下吃满剩余高度，
   与「采购订单」等页签（列表卡片直接挂在工作区下）的表现一致。 */
.purchase-page:has(> .purchase-workspace > .tracking-panel) > .purchase-workspace {
  flex: 1 1 auto;
  min-height: 0;
}

.tracking-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  flex: 1 1 auto;
  min-height: 0;
}

/* 筛选区：状态 + 跟踪订单，同一行。
   高度按内容走（flex: 0 0 auto），不与下方列表卡片争剩余高度。 */
.pm-tracking-filter {
  flex: 0 0 auto;
}

/* 跟踪订单下拉：宽度收敛，不随容器拉伸。
   ⚠️ 这里**不能**再加 .md-select —— Element Plus 的 el-select 根元素
   自带 .el-select__wrapper 的 inset 描边，根元素再画一圈实体边框
   就是「框套框」（用户报：跟踪订单有两个边框）。
   宽度由 .spd-filter-bar .el-select { width: 100% } 之外的
   这一条收敛即可，与标准页的 el-select 保持同一套规则。 */
.pm-tracking-select {
  width: 320px;
  max-width: 100%;
}

/* 宽度收敛需要压过筛选栏标准的 `.spd-filter-bar .el-select { width: 100% }`
   （两者特指度相同，必须提高一级才能确定生效）。 */
.tracking-panel .spd-filter-bar .pm-tracking-select {
  width: 320px;
  max-width: 100%;
}

/* 列表卡片：吃掉剩余高度 */
.pm-tracking-card {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* 表格宿主必须有确定高度，内部才能滚动 */
.pm-tracking-card > .md-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

/* 【履约轨迹】独立卡片：不与上方明细表争剩余高度，
   自身限高，超出部分在表体内滚动。 */
.pm-tracking-trace-card {
  flex: 0 0 auto;
  max-height: 32vh;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

/* 履约轨迹卡片的表格外壳撑满卡片内剩余高度 */
.pm-tracking-trace-card > .md-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.pm-tracking-trace-card > .md-table-wrap > .ulc-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* 卡片标题（工具条左侧） */
.pm-tracking-timeline__title {
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  color: var(--spd-p-text-strong);
}

/* 工具条：左边的关键指标 + 右边的操作按钮 */
.pm-tracking-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  width: 100%;
}

/* 右侧操作区：新增订单 / 清除 */
.pm-tracking-toolbar__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.pm-tracking-empty {
  padding: 40px 12px;
  text-align: center;
}

/* 关键指标条（状态 / 金额 / 收货 / 剩余） */
.tracking-facts {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.tracking-facts strong {
  color: var(--spd-p-text-strong);
  font-weight: 700;
}

.tracking-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.purchase-detail-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  color: var(--spd-p-text-secondary);
}

.timeline-list {
  display: grid;
  gap: 10px;
}

.timeline-list article {
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 12px;
  background: var(--spd-p-bg);
}

.timeline-list span,
.timeline-list small {
  display: block;
  color: var(--spd-p-text-secondary);
}

.purchase-picker-search-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: end;
  gap: 10px;
  margin: 0 0 10px;
  flex-shrink: 0;
}

.purchase-picker-search-field {
  display: grid;
  gap: 4px;
  min-width: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.purchase-picker-search-field input { width: 100%; min-width: 0; }
.purchase-picker-table { width: 100%; min-width: 700px; table-layout: fixed; }
.purchase-picker-select-col, .purchase-picker-unit-col { width: 60px; }
.purchase-picker-name-col { width: 24%; }
.purchase-picker-table :is(th, td):first-child { text-align: center; }
.purchase-picker-table :is(th, td):last-child { text-align: right; font-variant-numeric: tabular-nums; }
.purchase-picker-table td { overflow-wrap: anywhere; }

.purchase-picker-table-wrap {
  flex: 1;
  min-height: 0;
  max-height: none;
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
}

.purchase-code-cell {
  width: 130px;
  color: var(--spd-p-text-secondary);
  font-family: var(--spd-font-family-mono);
}

.purchase-product-cell {
  min-width: 270px;
}

.purchase-quantity-cell {
  width: 110px;
}

.purchase-amount-cell {
  color: var(--spd-p-primary);
  font-weight: 700;
  white-space: nowrap;
}

.item-editor article {
  display: grid;
  gap: 6px;
}

.item-editor input,
.item-editor select {
  min-height: 40px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 0 10px;
  font: inherit;
}

.item-editor {
  display: grid;
  gap: 10px;
  margin-bottom: 18px;
}

.item-editor article {
  grid-template-columns: minmax(220px, 1fr) 90px 90px 110px 60px;
  align-items: end;
}

/* 新增采购订单 */
.purchase-create-body { min-height: 0; display: grid; gap: 12px; padding: 14px 18px 12px; overflow: auto; }
.purchase-create-panel { min-width: 0; border: 1px solid var(--spd-p-border); border-radius: 9px; background: var(--spd-p-bg); overflow: hidden; }
.purchase-create-panel-header { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; padding: 10px 14px; border-bottom: 1px solid var(--spd-p-border-subtle); }
.purchase-create-panel-header h4 { margin: 0; color: var(--spd-p-text-strong); }
.purchase-create-panel-header small { color: var(--spd-p-text-muted); }
.purchase-create-panel-header > h4 + small { margin-inline-start: auto; }
.purchase-create-form-grid { display: grid; grid-template-columns: minmax(0, 260px) minmax(0, 190px) minmax(0, 210px) minmax(0, 1fr); gap: 12px 16px; padding: 14px; }
.purchase-create-form-grid label { display: grid; gap: 6px; min-width: 0; font-size: var(--spd-font-size-sm); font-weight: 600; }
.purchase-create-panel em { color: var(--spd-p-danger-strong); font-style: normal; }
.purchase-create-panel :is(input, select) { width: 100%; min-width: 0; min-height: 34px; padding: 0 9px; border: 1px solid var(--spd-p-field-border); border-radius: 4px; background: var(--spd-p-field-bg); color: var(--spd-p-field-text); font: inherit; }
.purchase-create-items { display: grid; gap: 10px; padding: 10px 14px 16px; }
.purchase-create-search { display: flex; align-items: center; gap: 8px; padding-inline: 10px; border: 1px solid var(--spd-p-field-border); border-radius: 4px; color: var(--spd-p-text-muted); }
.purchase-create-search:focus-within { outline: 1px solid var(--spd-p-primary); }
.purchase-create-search button { display: grid; place-items: center; min-width: 30px; align-self: stretch; padding: 0; border: 0; background: transparent; color: var(--spd-p-primary); cursor: pointer; }
.purchase-create-search input { padding: 0; border: 0; outline: none; }
.purchase-create-table-wrap { overflow: auto; }
.purchase-create-table { width: 100%; min-width: 670px; border-collapse: collapse; }
.purchase-create-table :is(th, td) { padding: 8px; border-bottom: 1px solid var(--spd-p-border-subtle); text-align: start; }
.purchase-create-table th { background: var(--spd-p-bg-subtle); color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); white-space: nowrap; }
.purchase-create-table :is(th, td):nth-child(n + 5):nth-child(-n + 7) { text-align: end; white-space: nowrap; font-variant-numeric: tabular-nums; }
.purchase-create-table :is(th, td):last-child { width: 62px; text-align: center; }
.purchase-create-table td:nth-child(2) { min-width: 160px; }
.purchase-create-table input[type='number'] { width: 76px; text-align: end; }
.purchase-create-add { display: flex; flex-wrap: wrap; align-items: center; justify-content: center; gap: 8px; min-height: 44px; padding: 8px; border: 1px dashed var(--spd-p-field-border); border-radius: 6px; background: var(--spd-p-bg); color: var(--spd-p-primary); font: inherit; cursor: pointer; }
.purchase-create-add:hover { background: var(--spd-p-primary-bg); }
.purchase-create-add span { color: var(--spd-p-text-muted); font-size: var(--spd-font-size-sm); }
.purchase-create-summary { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); border-top: 1px solid var(--spd-p-border-subtle); background: var(--spd-p-bg-subtle); }
.purchase-create-summary > div { display: grid; gap: 5px; padding: 10px 14px; }
.purchase-create-summary > div + div { border-inline-start: 1px solid var(--spd-p-border-subtle); }
.purchase-create-summary span { color: var(--spd-p-text-muted); font-size: var(--spd-font-size-sm); }
.purchase-create-summary strong { font-variant-numeric: tabular-nums; }
.purchase-create-summary > div:last-child strong { color: var(--spd-p-primary); }

@media (max-width: 960px) {
  .purchase-create-form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 540px) {
  .purchase-create-form-grid { grid-template-columns: minmax(0, 1fr); }
}

.analysis-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  padding: 12px 0;
  color: var(--spd-p-text-secondary);
}

.analysis-error {
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
  border-color: var(--spd-p-danger-border);
}

.analysis-qty-input {
  width: 96px;
  min-height: 36px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 0 10px;
  font: inherit;
}

.muted-cell {
  display: block;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.form-section {
  margin: 16px 0;
}

.form-section-title {
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  color: var(--spd-p-text);
  margin: 0 0 10px 0;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--spd-p-border);
}

.product-search-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}

.product-search-input {
  min-height: 38px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 0 12px;
  font: inherit;
  width: min(320px, 100%);
}

.product-search-hint {
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-muted);
}

.item-editor-header {
  display: grid;
  grid-template-columns: minmax(220px, 1fr) 80px 80px 100px 60px;
  gap: 8px;
  padding: 0 2px;
  margin-bottom: 4px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  color: var(--spd-p-text-secondary);
}

.demand-item-header {
  grid-template-columns: minmax(220px, 1fr) 100px 60px;
}

.demand-item-editor {
  display: grid;
  gap: 10px;
  margin-bottom: 18px;
}

.demand-item-editor article {
  display: grid;
  grid-template-columns: minmax(220px, 1fr) 100px 60px;
  gap: 8px;
  align-items: end;
}

.demand-item-editor input,
.demand-item-editor select {
  min-height: 40px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 0 10px;
  font: inherit;
}

.item-editor-header span {
  padding: 0 2px;
}

.add-item-btn {
  justify-self: start;
}

/* ── Demand group table ── */
.purchase-demand-table {
  min-width: 1400px;
}

.demand-group-row td {
  vertical-align: top;
}

.demand-group-items-cell {
  min-width: 160px;
  padding: 8px 14px !important;
}

.demand-group-items-cell .item-summary {
  display: block;
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  line-height: var(--spd-lh-tight);
  margin-bottom: 4px;
}

.detail-summary-bar {
  display: flex;
  gap: 20px;
  padding: 12px 16px;
  background: var(--spd-p-bg-muted);
  border-bottom: 1px solid var(--spd-p-border);
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-secondary);
}

.detail-summary-bar span {
  white-space: nowrap;
}

.item-count-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 30px;
  height: 22px;
  border-radius: 999px;
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary);
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
  padding: 0 7px;
  margin-left: 6px;
  vertical-align: middle;
}

@media (max-width: 860px) {
  .item-editor article {
    grid-template-columns: 1fr;
  }
  .demand-item-editor article {
    grid-template-columns: 1fr;
  }
  .order-attachment-body {
    grid-template-columns: 1fr;
    overflow: auto;
  }
  .order-attachment-list {
    max-height: 240px;
  }
  .order-attachment-preview {
    min-height: 360px;
  }}

@media (max-width: 560px) {
  .item-editor article {
    grid-template-columns: 1fr;
  }
}
/* =====================================================================
   采购管理 · 统一按钮 / 状态条 / 弹窗下拉（本页最终口径，后置覆盖）
   - 按钮：横向 padding 固定 10px，图标与文字同行不换行（icon-only 除外）
   - 状态条：固定 padding（2px 10px）+ box-sizing，文字在边框内换行，
     不超出边框、不截断（允许增高，title 保留全文）
   - 弹窗下拉：el-select 根元素不画边框，只保留 wrapper 一层 inset 描边
   ⚠️ BaseModal 通过 Teleport 挂到 body，弹窗内元素不再是 .purchase-page
      的子孙，故弹窗相关规则不带页面父级、只按本页元素类命中（scoped
      data-v 属性在 Teleport 后仍保留）。
   ===================================================================== */
.spd-btn:not(.spd-btn--icon-only) {
  padding: 0 10px !important;
  white-space: nowrap;
}
.spd-btn__icon svg { flex-shrink: 0; }
.purchase-tabs button { display: inline-flex; align-items: center; gap: 6px; padding: 0 10px; }
.purchase-tabs button svg { flex-shrink: 0; }

/* 操作列：按钮整体可换行，单个按钮文字不拆行 */
.purchase-page .ulc-actions { flex-wrap: wrap !important; }
.purchase-page .ulc-action { padding: 0 10px !important; white-space: nowrap !important; overflow-wrap: normal !important; }
.purchase-demand-row-actions .ulc-action { padding-inline: 10px !important; }

/* 状态条：固定内边距，宽度不超过列宽，文字在框内换行完整显示 */
.purchase-page .spd-status-chip {
  box-sizing: border-box;
  padding: var(--spd-p-chip-padding-y, 2px) var(--spd-p-chip-padding-x, 10px) !important;
  max-width: 100%;
  min-width: 0;
}
.purchase-page .spd-status-chip__label {
  min-width: 0;
  max-width: 100%;
  white-space: normal !important;
  overflow-wrap: anywhere;
  word-break: break-word;
}
.purchase-demand-list :deep(.spd-status-chip__label) { white-space: normal !important; }
.purchase-page .quantity-gap {
  box-sizing: border-box;
  padding: 2px 10px;
  max-width: 100%;
  white-space: normal;
  overflow-wrap: anywhere;
}

/* 弹窗内下拉：去掉根元素外边框，只保留 wrapper 一层描边 */
.purchase-entry-meta-grid .el-select,
.purchase-create-form-grid .el-select,
.pm-field-grid .el-select,
.inline-field .el-select,
.purchase-picker-search-form .el-select {
  border: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}
.purchase-entry-meta-grid :deep(.el-select__wrapper),
.purchase-create-form-grid :deep(.el-select__wrapper),
.pm-field-grid :deep(.el-select__wrapper),
.inline-field :deep(.el-select__wrapper),
.purchase-picker-search-form :deep(.el-select__wrapper) {
  border: 0 !important;
  border-radius: var(--spd-p-field-radius, 6px) !important;
  background: var(--spd-p-field-bg) !important;
  box-shadow: 0 0 0 var(--spd-p-field-border-width, 1px) var(--spd-p-field-border) inset !important;
}
.purchase-entry-meta-grid :deep(.el-select__wrapper.is-focused),
.purchase-create-form-grid :deep(.el-select__wrapper.is-focused),
.pm-field-grid :deep(.el-select__wrapper.is-focused),
.inline-field :deep(.el-select__wrapper.is-focused),
.purchase-picker-search-form :deep(.el-select__wrapper.is-focused) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width, 1px) var(--spd-p-field-focus-border) inset,
    0 0 0 var(--spd-focus-width, 2px) var(--spd-p-field-focus-ring) !important;
}

/* el-select 带 md-select 时根元素不画外框，只保留 wrapper 一层 */
.el-select.md-select{border:0 !important;background:transparent !important;box-shadow:none !important}
.el-select.md-select:hover{border-color:transparent !important}
.el-select.md-select:focus{box-shadow:none !important}

/* 采购需求池 · 搜索复合框只保留外层一圈边框，内层 input 不再描边
   （全局 input 规则会给内层 input 再画一圈，形成双边框） */
.purchase-entry-search input,
.purchase-create-search input {
  border: 0 !important;
  box-shadow: none !important;
  outline: none !important;
  background: transparent !important;
}
/* 新增采购弹窗底部三个按钮之间留间距 */
.purchase-entry-footer-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
}
.purchase-picker-actions { gap: 12px; }

/* ===== 弹窗列表文字换行（覆盖 master-table 的 nowrap，防重叠/溢出） ===== */
/* 科室目录新增 / 新增商品 / 供应商商品目录 共用选择表 */
.purchase-picker-table { table-layout: fixed !important; }
.purchase-picker-table :is(th, td) {
  white-space: normal !important;
  overflow-wrap: anywhere !important;
  word-break: break-word !important;
  vertical-align: top !important;
}
.purchase-picker-select-col { width: 48px; }
.purchase-picker-code-col { width: 15%; }
.purchase-picker-name-col { width: 26%; }
.purchase-picker-spec-col { width: 17%; }
.purchase-picker-maker-col { width: 22%; }
.purchase-picker-unit-col { width: 56px; }
.purchase-picker-price-col { width: 11%; }
.purchase-picker-table td:last-child { white-space: nowrap !important; }

/* 查看弹窗（需求明细 / 订单明细）列表：容器滚动 + 单元格内换行 */
.detail-table-wrap, .order-detail-table-wrap {
  overflow: auto !important;
  max-width: 100%;
}
.purchase-detail-table-fluid { width: 100%; min-width: 760px; }
.purchase-detail-table-fluid :is(th, td),
.order-detail-table :is(th, td) {
  white-space: normal !important;
  overflow-wrap: anywhere !important;
  word-break: break-word !important;
}
.order-detail-table { min-width: 900px; }
.order-detail-table td { min-width: 0 !important; }
.order-detail-number { white-space: nowrap !important; }

/* 新增采购订单弹窗底部按钮间距 */
.purchase-create-footer-actions {
  display: flex; align-items: center; justify-content: flex-end; gap: 12px;
}
.order-detail-footer-actions {
  display: flex; align-items: center; gap: 12px;
}

/* ===== 勾选框统一（订单选择 / 商品选择与全站 el-checkbox 同尺寸同主色） ===== */
.purchase-order-check { display: inline-flex; align-items: center; justify-content: center; }
.purchase-order-check :deep(.el-checkbox__inner) { width: 16px; height: 16px; border-radius: 4px; }
.purchase-order-check :deep(.el-checkbox__input.is-checked .el-checkbox__inner) { background: var(--spd-p-primary) !important; border-color: var(--spd-p-primary) !important; }
.purchase-check-input { width: 16px; height: 16px; margin: 0; vertical-align: middle; accent-color: var(--spd-p-primary); cursor: pointer; flex-shrink: 0; }
.purchase-check-input:disabled { cursor: not-allowed; }

/* ===== 附件预览：浅色背景 ===== */
.order-attachment-preview { background: var(--spd-p-bg-subtle) !important; padding: 12px; }
.order-attachment-preview img, .order-attachment-preview iframe { background: var(--spd-p-bg); border: 1px solid var(--spd-p-border); border-radius: 6px; }
.order-attachment-preview .approval-empty { width:100%; height:100%; background: var(--spd-p-bg); border:1px dashed var(--spd-p-border); border-radius:6px; color: var(--spd-p-text-secondary); }

/* ===== 订单跟踪整页布局 ===== */
.tracking-empty { display:flex; flex-direction:column; align-items:center; justify-content:center; gap:8px; padding:56px 16px; text-align:center; border:1px dashed var(--spd-p-border); border-radius:8px; background:var(--spd-p-bg); color:var(--spd-p-text-secondary); }
.tracking-empty svg { color: var(--spd-p-primary); }
.tracking-empty strong { color: var(--spd-p-text-strong); font-size: var(--spd-font-size-lg); }
.tracking-overview { display:flex; flex-wrap:wrap; align-items:stretch; gap:16px 24px; padding:16px 18px; border:1px solid var(--spd-p-border); border-radius:8px; background:var(--spd-p-bg); }
.tracking-overview-main { flex:1 1 320px; min-width:0; display:grid; gap:8px; align-content:start; }
.tracking-overview-title { display:flex; align-items:center; flex-wrap:wrap; gap:8px 10px; }
.tracking-overview-label { color:var(--spd-p-text-muted); font-size:var(--spd-font-size-sm); }
.tracking-overview-no { font-family:var(--spd-font-family-mono); font-size:var(--spd-font-size-lg); color:var(--spd-p-text-strong); overflow-wrap:anywhere; }
.tracking-overview-supplier { color:var(--spd-p-text-secondary); overflow-wrap:anywhere; }
.tracking-progress { display:grid; gap:5px; color:var(--spd-p-text-secondary); font-size:var(--spd-font-size-sm); }
.tracking-progress i { display:block; height:6px; border-radius:999px; background:var(--spd-p-bg-muted); overflow:hidden; }
.tracking-progress b { display:block; height:100%; border-radius:inherit; background:var(--spd-p-primary); transition:width .2s ease; }
.tracking-metrics { display:grid; grid-template-columns:repeat(4,minmax(96px,1fr)); gap:8px; flex:0 1 auto; }
.tracking-metrics > div { display:grid; gap:4px; align-content:start; padding:10px 12px; border:1px solid var(--spd-p-border-subtle); border-radius:8px; background:var(--spd-p-bg-subtle); }
.tracking-metrics span { color:var(--spd-p-text-muted); font-size:var(--spd-font-size-sm); white-space:nowrap; }
.tracking-metrics strong { color:var(--spd-p-text-strong); font-size:var(--spd-font-size-lg); font-variant-numeric:tabular-nums; white-space:nowrap; }
.tracking-layout { display:grid; grid-template-columns:minmax(0,2fr) minmax(280px,1fr); gap:16px; align-items:start; min-height:0; }
.tracking-card { min-width:0; border:1px solid var(--spd-p-border); border-radius:8px; background:var(--spd-p-bg); overflow:hidden; }
.tracking-card-head { display:flex; align-items:center; justify-content:space-between; gap:10px; padding:10px 14px; border-bottom:1px solid var(--spd-p-border-subtle); }
.tracking-card-head h4 { margin:0; color:var(--spd-p-text-strong); }
.tracking-card-head span { color:var(--spd-p-text-muted); font-size:var(--spd-font-size-sm); }
.tracking-table-wrap { overflow:auto; max-width:100%; }
.tracking-items-table { width:100%; min-width:560px; }
.tracking-items-table :is(th,td) { white-space:normal !important; overflow-wrap:anywhere; word-break:break-word; vertical-align:top; }
.tracking-items-table .trk-num { text-align:right; font-variant-numeric:tabular-nums; white-space:nowrap !important; }
.tracking-timeline { display:grid; gap:0; padding:12px 14px; max-height:52vh; overflow:auto; }
.tracking-timeline article { position:relative; display:flex; gap:10px; padding:0 0 16px 2px; }
.tracking-timeline article::before { content:""; position:absolute; left:8px; top:16px; bottom:0; width:1px; background:var(--spd-p-border); }
.tracking-timeline article:last-child::before { display:none; }
.tracking-dot { flex:0 0 auto; width:13px; height:13px; margin-top:2px; border-radius:50%; border:2px solid var(--spd-p-primary); background:var(--spd-p-bg); z-index:1; }
.tracking-timeline article > div { display:grid; gap:3px; min-width:0; }
.tracking-timeline strong { color:var(--spd-p-text-strong); overflow-wrap:anywhere; }
.tracking-timeline span, .tracking-timeline small { color:var(--spd-p-text-secondary); overflow-wrap:anywhere; }
.tracking-empty-cell { text-align:center; color:var(--spd-p-text-muted); padding:18px 10px !important; }
.purchase-order-row-actions { flex-wrap:wrap !important; justify-content:flex-start; }
@media (max-width:1080px){ .tracking-layout{grid-template-columns:minmax(0,1fr);} .tracking-metrics{grid-template-columns:repeat(2,minmax(120px,1fr)); flex:1 1 100%;} }
</style>
