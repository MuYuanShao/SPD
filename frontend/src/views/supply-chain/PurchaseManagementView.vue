<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { fetchPurchaseSelectableProducts, type PurchaseProductOption } from '../../api/purchaseOrders'
import {
  Ban,
  Building2,
  Check,
  CheckCircle2,
  Copy,
  Eye,
  FileText,
  FileCheck2,
  List,
  ListChecks,
  MessageSquare,
  PackagePlus,
  Paperclip,
  PencilLine,
  Plus,
  RefreshCw,
  Save,
  Search,
  Send,
  Trash2,
  Upload,
  X
} from '@lucide/vue'
import { useNotify } from '../../composables/useNotify'
import { usePurchaseManagement } from '../../composables/usePurchaseManagement'
import { useAuthStore } from '../../stores/auth'
import EmptyState from '../../components/common/EmptyState.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import SpdStatusChip from '../../components/common/SpdStatusChip.vue'
import { ElInputNumber } from 'element-plus/es/components/input-number/index.mjs'
import { ElRadioGroup, ElRadioButton } from 'element-plus/es/components/radio/index.mjs'
import PurchasePlanDetailDialog from '../../components/purchase/PurchasePlanDetailDialog.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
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
import { formatBusinessText, formatRemarkText, formatStatusText } from '../../utils/chineseDisplay'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const {
  activeTab,
  rows,
  plans,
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
  actionQueryLabel,
  resetQuery,
  filteredProducts,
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
  runSmartAnalysis,
  updateSmartRecommendedQty,
  createDemandFromSmartAnalysis,
  changePurchasePage,
  changePurchasePageSize,
  submitCreate,
  submitDemand,
  removeDemandItem,
  generatePlans,
  runOrderAction,
  requestClose,
  submitClose,
  runDemandAction,
  runPlanAction,
  addDemandItem,
  openPlanAction,
  closePlanAction,
  submitPlanAction,
  demandEntryMode,
  trackingOrderOptions,
  trackingStatusOptions,
  trackingLoading,
  reloadTracking,
  resetTrackingQuery,
  submitTrackingQuery,
  switchTrackingOrder,
  planActionTarget,
  planActionName,
  planActionText,
  planActionPending,
  openDetail,
  openTracking,
  openOrderDetail,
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
const planDetailNo = ref('')
const authStore = useAuthStore()
const notify = useNotify()

/**
 * 动作条右侧是否真的有按钮。
 *
 * 「订单跟踪」页签在未选中订单时右侧没有任何动作，
 * 若无条件渲染右侧动作区，会留下一段空的空白区域。
 * 这里用计算属性把关：有按钮才渲染，无按钮整块不渲染。
 */
const hasAsideActions = computed(() => {
  if (activeTab.value === 'smart') return true
  if (activeTab.value === 'demands') {
    return authStore.hasPermission('purchase-demand:create')
      || authStore.hasPermission('purchase-demand:convert-plan')
  }
  if (activeTab.value === 'orders') return true
  if (activeTab.value === 'tracking') return Boolean(detail.value)
  return false
})

const showProductPicker = ref(false)
const pickerScope = ref<'hospital' | 'department'>('hospital')
const pickerDeptCode = ref('')
const pickerKeyword = ref('')
const pickerRows = ref<PurchaseProductOption[]>([])
const pickerSelected = reactive(new Map<string, PurchaseProductOption>())
const pickerLoading = ref(false)
const pickerError = ref('')
const entryMessage = ref('')
const pickerPagination = reactive({ page: 1, size: 20, total: 0 })
let pickerRequestId = 0
const visibleDemandItems = computed(() => demandForm.items
  .map((item, index) => ({ item, index }))
  .filter(({ item }) => {
    const product = productByCode(item.productCode)
    const keyword = demandProductSearchQuery.value.trim().toLowerCase()
    return !keyword || [product?.productCode, product?.productName, product?.specModel]
      .some(value => value?.toLowerCase().includes(keyword))
  }))

watch(showDemandModal, () => {
  showProductPicker.value = false
  entryMessage.value = ''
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

function openProductPicker(scope: 'hospital' | 'department') {
  if (scope === 'department' && !demandForm.deptCode) {
    notify.warning('目前没有选择发起科室，请先选择发起科室')
    return
  }
  entryMessage.value = ''
  pickerRequestId++
  pickerScope.value = scope
  pickerDeptCode.value = scope === 'department' ? demandForm.deptCode : ''
  pickerKeyword.value = ''
  pickerSelected.clear()
  pickerPagination.total = 0
  showProductPicker.value = true
  void loadPickerProducts()
}

function togglePickerProduct(product: PurchaseProductOption, checked: boolean) {
  if (checked) pickerSelected.set(product.productCode, product)
  else pickerSelected.delete(product.productCode)
}

/**
 * 该商品是否已经加入本次采购明细（已加入的行不可再重复勾选）。
 */
function isProductInDemand(productCode: string) {
  return demandForm.items.some((item) => item.productCode === productCode)
}

/**
 * 当前筛选结果里「可勾选」的商品（排除已经加入本次明细的行）。
 * 全选只针对这些行，避免把已占用的商品重复加入。
 */
const pickerSelectableRows = computed(() =>
  pickerRows.value.filter((product) => !isProductInDemand(product.productCode))
)

/** 全选状态：当前页可勾选商品是否全部被选中。 */
const pickerAllSelected = computed(() =>
  pickerSelectableRows.value.length > 0 &&
  pickerSelectableRows.value.every((product) => pickerSelected.has(product.productCode))
)

/** 半选状态：勾选了一部分（用于表头复选框的 indeterminate）。 */
const pickerPartiallySelected = computed(() =>
  !pickerAllSelected.value &&
  pickerSelectableRows.value.some((product) => pickerSelected.has(product.productCode))
)

/**
 * 「全选」切换：选中 / 取消当前筛选结果里的全部可选商品。
 * 已跨页选中的其它商品不受影响（保持「支持跨页多选」）。
 */
function toggleSelectAllPickerRows() {
  if (pickerAllSelected.value) {
    for (const product of pickerSelectableRows.value) pickerSelected.delete(product.productCode)
    return
  }
  for (const product of pickerSelectableRows.value) pickerSelected.set(product.productCode, product)
}

function addSelectedProducts() {
  if (pickerLoading.value || pickerError.value) return
  if (pickerScope.value === 'department' && pickerDeptCode.value !== demandForm.deptCode) return
  for (const product of pickerSelected.values()) {
    if (!productByCode(product.productCode)) products.value.push(product)
    if (demandForm.items.some(item => item.productCode === product.productCode)) continue
    const blank = demandForm.items.find(item => !item.productCode)
    if (blank) Object.assign(blank, { productCode: product.productCode, quantity: 1 })
    else demandForm.items.push({ productCode: product.productCode, quantity: 1 })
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

/**
 * 【更多】下拉命令分发。
 * 采购订单工具条只保留「新增订单」「发送」两个主按钮，
 * 其余次级动作收进「更多」下拉，避免工具条横着一排按钮。
 */
function handleOrderMoreCommand(command: string) {
  switch (command) {
    case 'submit':
    case 'approve':
      void runSelectedOrderAction(command)
      break
    case 'copy':
      void copySelectedOrder()
      break
    case 'upload':
      chooseOrderAttachment()
      break
    case 'attachments':
      void openOrderAttachments()
      break
    case 'remark':
      openOrderOperation('remark')
      break
    case 'void':
      openOrderOperation('void')
      break
    default:
      break
  }
}

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const PURCHASEORDER_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '选择', width: 70, visible: true, weight: 1, minWidth: 56, maxWidth: 90 },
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
  { key: 'actions', label: '操作', width: 200, visible: true, fill: true, minWidth: 150, maxWidth: 320 }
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
 * 订单跟踪页的明细表与履约轨迹表。
 * ---------------------------------------------------------------------
 * 【为什么改成标准 <el-table class="ulc-table">】
 *   原先是**原生 <table>**，只有表头主色 + 白字这一条像标准页，
 *   其余（列宽自适应、列设置、斑马纹去除、Hover、粘性表头、
 *   横向滚动条轨道、表头/数据行分隔线对齐）全都不在标准列表规范内，
 *   视觉上与「采购订单」等页签明显不是一套。
 *   现在与其它标准列表页完全同构：
 *     MdDataTableCard → .md-table-wrap → .ulc-table-wrap → el-table.ulc-table.is-sticky
 *   并接入 useListColumns（列宽自适应 + 列设置 + 持久化）。
 */
const TRACKINGITEM_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'productName', label: '商品名称', width: 200, visible: true, weight: 6, minWidth: 140, maxWidth: 360, flexible: true, idealWidth: 220 },
  { key: 'productCode', label: '商品编码', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'specModel', label: '规格型号', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240, flexible: true, idealWidth: 160 },
  { key: 'quantity', label: '订单数量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'estimatedUnitPrice', label: '订单价', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'latestCatalogPrice', label: '最新目录价', width: 130, visible: true, weight: 2, minWidth: 100, maxWidth: 180 },
  { key: 'priceDiff', label: '价差', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 }
]

const trackingItemCols = useListColumns({
  storageKey: 'spd-purchase-tracking-item-cols-v1',
  defaults: TRACKINGITEM_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const trackingItemTableRef = trackingItemCols.tableRef
const fillHeightTrackingItem = useFillHeightTable({ tableRef: trackingItemTableRef, minHeight: 160 })
const isTrackingItemColVisible = (key: string) => trackingItemCols.isColumnVisible(key)
const trackingItemColBinding = (key: string) => trackingItemCols.columnBinding(key)

/** 履约轨迹表列配置（同样接入列宽自适应与列设置）。 */
const TRACKINGTRACE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'eventType', label: '事件', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 260 },
  { key: 'eventStatus', label: '状态', width: 120, visible: true, weight: 2, minWidth: 90, maxWidth: 170 },
  { key: 'createTime', label: '发生时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 230 },
  { key: 'remark', label: '备注', width: 320, visible: true, weight: 7, minWidth: 180, maxWidth: 560, flexible: true, idealWidth: 300 }
]

const trackingTraceCols = useListColumns({
  storageKey: 'spd-purchase-tracking-trace-cols-v1',
  defaults: TRACKINGTRACE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const trackingTraceTableRef = trackingTraceCols.tableRef
const fillHeightTrackingTrace = useFillHeightTable({ tableRef: trackingTraceTableRef, minHeight: 120 })
const isTrackingTraceColVisible = (key: string) => trackingTraceCols.isColumnVisible(key)
const trackingTraceColBinding = (key: string) => trackingTraceCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const trackingItemColSettingsAnchorRef = ref<HTMLElement | null>(null)
const trackingItemColSettingsPopRef = ref<HTMLElement | null>(null)
const trackingItemColSettingsPop = useColSettingsPopover({
  open: trackingItemCols.settingsOpen,
  anchorRef: trackingItemColSettingsAnchorRef,
  popRef: trackingItemColSettingsPopRef
})

const trackingTraceColSettingsAnchorRef = ref<HTMLElement | null>(null)
const trackingTraceColSettingsPopRef = ref<HTMLElement | null>(null)
const trackingTraceColSettingsPop = useColSettingsPopover({
  open: trackingTraceCols.settingsOpen,
  anchorRef: trackingTraceColSettingsAnchorRef,
  popRef: trackingTraceColSettingsPopRef
})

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
const PURCHASEPLAN_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'planNo', label: '计划编号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'detailCount', label: '商品明细数', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'orderCount', label: '已生成订单数', width: 120, visible: true, weight: 2, minWidth: 100, maxWidth: 170 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'supplierCount', label: '配送商数', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'sourceDept', label: '发起科室', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 200, visible: true, fill: true, minWidth: 150, maxWidth: 320 }
]

const purchasePlanCols = useListColumns({
  storageKey: 'spd-purchase-plan-cols-v1',
  defaults: PURCHASEPLAN_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const purchasePlanTableRef = purchasePlanCols.tableRef
const fillHeightPurchasePlan = useFillHeightTable({ tableRef: purchasePlanTableRef })
const isPurchasePlanColVisible = (key: string) => purchasePlanCols.isColumnVisible(key)
const purchasePlanColBinding = (key: string) => purchasePlanCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const purchasePlanActionFix = useActionColumnFix()
const purchasePlanActionFixed = computed(() => purchasePlanActionFix.actionFixedBinding.value)

watch(
  [purchasePlanTableRef],
  () => {
    purchasePlanActionFix.observe(purchasePlanTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const purchasePlanColSettingsAnchorRef = ref<HTMLElement | null>(null)
const purchasePlanColSettingsPopRef = ref<HTMLElement | null>(null)
const purchasePlanColSettingsPop = useColSettingsPopover({
  open: purchasePlanCols.settingsOpen,
  anchorRef: purchasePlanColSettingsAnchorRef,
  popRef: purchasePlanColSettingsPopRef
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const PURCHASEDEMAND_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '选择', width: 70, visible: true, weight: 1, minWidth: 56, maxWidth: 90 },
  { key: 'demandNo', label: '需求编号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'source', label: '来源', width: 110, visible: true, weight: 2, minWidth: 80, maxWidth: 150 },
  { key: 'deptName', label: '科室', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'productSummary', label: '商品明细', width: 220, visible: true, weight: 5, minWidth: 140, maxWidth: 320 },
  { key: 'requiredQty', label: '需求总数', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'suggestedQty', label: '建议采购量', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'amount', label: '金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'urgency', label: '紧急程度', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 170, visible: true, fill: true, minWidth: 140, maxWidth: 300 }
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
          {{ tab.label }}
        </button>
      </div>

      <!-- 【智能补货】分析周期选择：留在筛选行上方一行，
           其余页签的业务动作按钮一律并入下方列表卡片的工具条（与「列设置」同行）。
           用户诉求：删除「业务动作」标题区块 + 所有操作按钮与「列设置」同排。 -->
      <div v-if="activeTab === 'smart'" class="spd-action-bar">
        <label class="inline-field">
          <span>分析周期</span>
          <select v-model.number="smartSelectedPeriod" class="inline-select md-select" aria-label="智能补货分析周期">
            <option v-for="period in smartPeriods" :key="period" :value="period">近{{ period }}天</option>
          </select>
        </label>
        <div v-if="hasAsideActions" class="spd-action-bar__aside">
          <SpdButton label="智能补货分析" tone="primary" @click="runSmartAnalysis">
            <template #icon><Search :size="17" /></template>
          </SpdButton>
        </div>
      </div>

      <!-- 【订单跟踪页签不使用本筛选条】
           订单跟踪自带筛选区（状态 + 跟踪订单 + 刷新跟踪），
           见下方 .tracking-panel，避免同一个页面出现两条筛选行。 -->
      <SpdFilterBar v-if="activeTab !== 'smart' && activeTab !== 'tracking'" class="purchase-query-grid" @submit="loadData" @reset="resetQuery">
        <label v-if="activeTab === 'orders'"><span>订单编号</span><input v-model="query.orderNo" class="md-input" placeholder="CG2026..." /></label>
        <label v-if="activeTab === 'demands'"><span>需求编号</span><input v-model="query.demandNo" class="md-input" placeholder="XQ2026..." /></label>
        <label v-if="activeTab === 'demands'"><span>科室</span><select v-model="query.deptCode" class="md-select"><option value="">全部授权科室</option><option v-for="dept in departments" :key="dept.deptCode" :value="dept.deptCode">{{ dept.deptName }}</option></select></label>
        <label v-if="activeTab === 'plans'"><span>计划编号</span><input v-model="query.planNo" class="md-input" placeholder="JH2026..." /></label>
        <label v-if="activeTab === 'plans' || activeTab === 'orders'"><span>供应商</span><input v-model="query.supplierName" class="md-input" placeholder="模糊查询供应商" /></label>
        <label><span>商品</span><input v-model="query.keyword" class="md-input" placeholder="商品编码/名称/规格" /></label>
        <label>
          <span>状态</span>
          <select v-model="query.status" class="md-select">
            <option v-for="item in statusOptions" :key="item.value" :value="item.value">{{ item.label }}</option>
          </select>
        </label>        <template #actions>
          <SpdButton label="重置" tone="neutral" @click="resetQuery">
            <template #icon><X :size="16" /></template>
          </SpdButton>
          <SpdButton :label="actionQueryLabel" tone="primary" @click="loadData">
            <template #icon><Search :size="16" /></template>
          </SpdButton>
        </template>
      </SpdFilterBar>

            <MdDataTableCard v-if="activeTab === 'demands'">
        <template #toolbar>
        <!-- 【标准工具条】业务动作按钮与「列设置」同一行（同排右侧）。
             用户诉求：「所有操作按钮必须和『列设置』放在同一行」。 -->
        <div class="pm-toolbar-row">
          <SpdButton label="新增采购" tone="primary" v-if="authStore.hasPermission('purchase-demand:create')" @click="resetDemandForm(); showDemandModal = true">
            <template #icon><PackagePlus :size="16" /></template>
          </SpdButton>
          <SpdButton label="需求转计划" tone="primary" v-if="authStore.hasPermission('purchase-demand:convert-plan')" :disabled="selectedDemandNos.length === 0" :title="selectedDemandNos.length === 0 ? '请先勾选已审核需求' : ''" @click="generatePlans">
            <template #icon><FileCheck2 :size="16" /></template>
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
              column-key="selection"
              v-if="isPurchaseDemandColVisible('selection')"
              label="选择"
              v-bind="purchaseDemandColBinding('selection')"
            >
              <template #header>
                <span class="ulc-th-text">选择</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text"><input v-model="selectedDemandNos" type="checkbox" :value="row.demandNo" :disabled="row.demandStatus !== 'approved'" :aria-label="`选择需求 ${row.demandNo}`" /></span>
              </template>
            </el-table-column>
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
                <span class="ulc-joined">
                  <span class="ulc-joined-part">{{ row.demandNo }}</span>
                  <span class="ulc-joined-part">{{ row.itemCount }}项</span>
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
                <span class="ulc-cell-stack">
                  <span class="item-summary">共 {{ row.itemCount }} 种商品</span>
                  <SpdButton variant="link" label="查看明细" @click="openDemandDetail(row)" />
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
                <span class="ulc-wrap-text">{{ formatBusinessText(row.urgentLevel) }}</span>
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
                <SpdStatusChip :tone="statusTone(row.demandStatus)" :label="statusLabel(row.demandStatus)" />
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
              <div class="ulc-actions">
                <button v-if="row.demandStatus === 'draft' && authStore.hasPermission('purchase-demand:submit')" @click="runDemandAction(row, 'submit')" class="ulc-action" type="button">提交</button>
                <button v-if="row.demandStatus === 'pending_review' && authStore.hasPermission('purchase-demand:review')" @click="runDemandAction(row, 'approve')" class="ulc-action" type="button">审核通过</button>
                <button v-if="row.demandStatus === 'pending_review' && authStore.hasPermission('purchase-demand:reject')" @click="runDemandAction(row, 'reject')" class="ulc-action" type="button">驳回</button>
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

            <MdDataTableCard v-if="activeTab === 'plans'">
        <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="purchasePlanColSettingsAnchorRef"
           
           
            @click="purchasePlanCols.settingsOpen.value = !purchasePlanCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="purchasePlanCols.settingsOpen.value"
ref="purchasePlanColSettingsPopRef"
:class="{ 'is-align-right': purchasePlanColSettingsPop.align.value === 'right', 'is-align-up': purchasePlanColSettingsPop.vertical.value === 'up' }"
:style="purchasePlanColSettingsPop.popStyle.value"
:columns="purchasePlanCols.columns.value"
:visible-column-count="purchasePlanCols.visibleColumnCount.value"
@toggle="purchasePlanCols.setColumnVisible"
@move="purchasePlanCols.moveColumn"
@reset="purchasePlanCols.resetColumns()"
@confirm="purchasePlanCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="purchasePlanTableRef"
            :data="plans"
            row-key="planNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightPurchasePlan.maxHeight"
            style="width: 100%"
            :empty-text="'暂无采购计划'"
            @header-dragend="(width: number, oldWidth: number, column: any) => purchasePlanCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="planNo"
              v-if="isPurchasePlanColVisible('planNo')"
              label="计划编号"
              v-bind="purchasePlanColBinding('planNo')"
            >
              <template #header>
                <span class="ulc-th-text">计划编号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.planNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="detailCount"
              v-if="isPurchasePlanColVisible('detailCount')"
              label="商品明细数"
              v-bind="purchasePlanColBinding('detailCount')"
            >
              <template #header>
                <span class="ulc-th-text">商品明细数</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.itemCount }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="orderCount"
              v-if="isPurchasePlanColVisible('orderCount')"
              label="已生成订单数"
              v-bind="purchasePlanColBinding('orderCount')"
            >
              <template #header>
                <span class="ulc-th-text">已生成订单数</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.orderCount }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="amount"
              v-if="isPurchasePlanColVisible('amount')"
              label="金额"
              v-bind="purchasePlanColBinding('amount')"
            >
              <template #header>
                <span class="ulc-th-text">金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.amount == null ? '历史未记录' : `¥ ${Number(row.amount).toFixed(2)}` }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="supplierCount"
              v-if="isPurchasePlanColVisible('supplierCount')"
              label="配送商数"
              v-bind="purchasePlanColBinding('supplierCount')"
            >
              <template #header>
                <span class="ulc-th-text">配送商数</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.supplierCount }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="sourceDept"
              v-if="isPurchasePlanColVisible('sourceDept')"
              label="发起科室"
              v-bind="purchasePlanColBinding('sourceDept')"
            >
              <template #header>
                <span class="ulc-th-text">发起科室</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.initiatingDeptName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isPurchasePlanColVisible('status')"
              label="状态"
              v-bind="purchasePlanColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="statusTone(row.planStatus)" :label="statusLabel(row.planStatus)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isPurchasePlanColVisible('createTime')"
              label="创建时间"
              v-bind="purchasePlanColBinding('createTime')"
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
              v-if="isPurchasePlanColVisible('actions')"
              label="操作"
              v-bind="purchasePlanColBinding('actions')"
              :fixed="purchasePlanActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button @click="planDetailNo = row.planNo" class="ulc-action" type="button">明细/配送商</button>
                <button v-if="row.planStatus === 'draft' && authStore.hasPermission('purchase-plan:approve')" @click="openPlanAction(row, 'approve')" class="ulc-action" type="button">计划审核</button>
                <button v-if="row.planStatus === 'approved' && authStore.hasPermission('purchase-plan:execute')" @click="openPlanAction(row, 'execute')" class="ulc-action" type="button">转订单</button>
                <button v-if="row.planStatus === 'draft' && authStore.hasPermission('purchase-plan:reject')" @click="openPlanAction(row, 'reject')" class="ulc-action" type="button">驳回</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无采购计划" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="purchasePagination.plans.page"
            :total-pages="Math.max(1, Math.ceil(purchasePagination.plans.total / Math.max(purchasePagination.plans.size, 1)))"
            :total="purchasePagination.plans.total"
            :size="purchasePagination.plans.size"
            :loading="loading"
            @update:page="changePurchasePage('plans', $event)"
            @update:size="changePurchasePageSize('plans', $event)"
          />
        </template>
      </MdDataTableCard>

            <MdDataTableCard v-if="activeTab === 'orders'">
        <template #toolbar>
        <!-- 【标准工具条 · 精简到只保留「发送」】
             用户诉求：「采购管理中的采购订单……只要保留发送按钮，
             因为查看、跟踪、待收货都是去订单跟踪，不要那么多按钮」。
             因此工具条只留：
               - 「发送」：对**勾选的订单**批量发送（配合表格全选功能）；
               - 「列设置」：仍在最后一位，与操作按钮同一行。
             「查看 / 跟踪 / 待收货」不再做按钮 —— 它们都跳订单跟踪页，
             行内操作列也只剩「发送」（见下方 actions 列）。
             「新增订单」下沉到订单跟踪页 / 由其它入口创建，工具条不再堆按钮。 -->
        <div class="pm-toolbar-row">
          <SpdButton label="发送" tone="primary"
            v-if="authStore.hasPermission('purchase-order:send')"
            :disabled="orderActionPending || !selectedOrderCount"
            :title="selectedOrderCount ? `将发送已勾选的 ${selectedOrderCount} 张订单` : '请先勾选要发送的订单'"
            @click="sendSelectedOrders">
            <template #icon><Send :size="15" /></template>
            <span>{{ selectedOrderCount ? `发送 (${selectedOrderCount})` : '发送' }}</span>
          </SpdButton>
          <input ref="orderAttachmentInput" type="file" hidden @change="handleOrderAttachmentUpload" />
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
                <!-- 【全选】表头复选框一键选中 / 取消选中当前页全部订单。
                     半选态（indeterminate）表示只勾了一部分。 -->
                <el-checkbox
                  :model-value="allOrdersSelected"
                  :indeterminate="someOrdersSelected"
                  aria-label="全选当前页采购订单"
                  @change="(checked: boolean | string | number) => toggleSelectAllOrders(Boolean(checked))"
                />
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">
                  <!-- 【多选】行内复选框：可独立勾选多张订单，
                       勾选后「发送」按钮对全部勾选订单批量生效。 -->
                  <el-checkbox
                    :model-value="selectedOrderNos.includes(row.orderNo)"
                    :aria-label="`选择订单 ${row.orderNo}`"
                    @change="(checked: boolean | string | number) => toggleOrderSelection(row, Boolean(checked))"
                  />
                </span>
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
              <div class="ulc-actions">
                <!-- 【精简】采购订单行内只保留「发送」一个动作按钮。
                     「查看 / 跟踪」都跳订单跟踪页（内容重复），
                     「关闭 / 待收货」属于收货验收环节的动作，
                     都移到订单跟踪页顶部工具条里，行内不再堆按钮。 -->
                <button v-if="row.orderStatus === 'approved' && authStore.hasPermission('purchase-order:send')" :disabled="orderActionPending" @click="runOrderAction(row, 'send')" class="ulc-action" type="button"><Send :size="15" /> 发送</button>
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

      <!-- 【订单跟踪 · 标准页布局】
           用户诉求：筛选在上、列表在下（与「医院目录」「待审批目录」等标准页同构），
           状态筛选与「跟踪订单」下拉放在同一行，
           「刷新跟踪」真正重新拉取当前订单的明细与轨迹（之前那个按钮调的是 loadData，等于没作用）。
           订单跟踪**不是弹窗**，因此列表用页面级表格规范：
           表头主色实底 + 白字、行底纯白、无斑马纹、保留 Hover 高亮。

           【筛选区标准化 · 与标准页完全同款】
             1. 两个下拉都改用标准 <el-select>（不再混用原生 <select>），
                两者等高 34px、同圆角、同描边色，视觉上是一套控件；
             2. <el-select> 根元素**不能带 .md-select** ——
                该类给根元素画一圈实体边框，而 Element Plus 内部
                .el-select__wrapper 已经用 inset box-shadow 画了描边，
                两者叠加就出现「两个边框」（且内外宽度不匹配）。
                标准页（待审批目录 / 医院目录）的 el-select 一律不带此类；
             3. 操作区恢复标准规则：默认插槽自带「重置 → 查询」，
                「刷新跟踪」下沉到列表卡片工具条（与标准页业务按钮同位置）。 -->
      <div v-if="activeTab === 'tracking'" class="tracking-panel">
        <!-- 筛选区在上 -->
        <SpdFilterBar
          class="purchase-query-grid pm-tracking-filter"
          :loading="trackingLoading"
          @submit="submitTrackingQuery"
          @reset="resetTrackingQuery"
        >
          <label>
            <span>状态</span>
            <el-select
              v-model="query.status"
              placeholder="全部状态"
              clearable
              popper-class="spd-select-popper"
              aria-label="订单跟踪状态筛选"
            >
              <el-option
                v-for="item in trackingStatusOptions"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </label>
          <label>
            <span>跟踪订单</span>
            <el-select
              :model-value="selectedOrder?.orderNo ?? ''"
              class="pm-tracking-select"
              placeholder="选择要跟踪的采购订单"
              filterable
              popper-class="spd-select-popper"
              aria-label="选择要跟踪的采购订单"
              @change="switchTrackingOrder"
            >
              <el-option
                v-for="option in trackingOrderOptions"
                :key="option.orderNo"
                :label="option.label"
                :value="option.orderNo"
              />
            </el-select>
          </label>
        </SpdFilterBar>

        <!-- 列表在下 -->
        <MdDataTableCard class="pm-tracking-card">
          <template #toolbar>
            <div class="pm-tracking-toolbar">
              <div class="tracking-facts">
                <span>状态：<strong>{{ detail ? statusLabel(detail.order.orderStatus) : '-' }}</strong></span>
                <span>金额：<strong>¥ {{ detail ? Number(detail.order.totalAmount).toFixed(2) : '0.00' }}</strong></span>
                <span>收货：<strong>{{ detail?.order.receivedQuantity || 0 }} / {{ detail?.order.orderQuantity || 0 }}</strong></span>
                <span>剩余：<strong>{{ detail ? remainingQty(detail.order) : 0 }}</strong></span>
              </div>
              <!-- 【订单跟踪页的动作区】
                   采购订单列表工具条已精简到只保留「发送」，
                   因此「新增订单」入口下沉到这里 —— 订单跟踪是采购订单的
                   唯一详情/操作页，把「建单」放在这里符合作业动线。
                   其它次级动作（查看 / 跟踪 / 待收货）都跳本页，故不再重复做按钮。

                   「刷新跟踪」原先放在筛选栏的操作区插槽里，
                   会顶掉标准页固定的「重置 / 查询」位置与顺序。
                   现下沉到列表卡片工具条，与标准页的业务按钮同位置。 -->
              <div class="pm-tracking-toolbar__actions">
                <SpdButton
                  label="刷新跟踪"
                  tone="neutral"
                  :loading="trackingLoading"
                  :disabled="!selectedOrder"
                  @click="reloadTracking"
                >
                  <template #icon><RefreshCw :size="15" /></template>
                </SpdButton>
                <SpdButton
                  label="新增订单"
                  tone="primary"
                  v-if="authStore.hasPermission('purchase-order:create')"
                  @click="resetOrderForm(); showCreateModal = true"
                >
                  <template #icon><PackagePlus :size="15" /></template>
                </SpdButton>
                <SpdButton
                  v-if="detail"
                  label="清除"
                  tone="neutral"
                  @click="detail = null; selectedOrder = null"
                />
                <!-- 【列设置】与标准页一致：放在工具条主区最后一位 -->
                <div class="ulc-col-settings">
                  <SpdButton label="列设置" tone="warning" variant="ghost" ref="trackingItemColSettingsAnchorRef"
                    @click="trackingItemCols.settingsOpen.value = !trackingItemCols.settingsOpen.value">
                    <template #icon><Columns3 :size="16" /></template>
                  </SpdButton>
                  <SpdColumnSettings
                    v-if="trackingItemCols.settingsOpen.value"
                    ref="trackingItemColSettingsPopRef"
                    :class="{ 'is-align-right': trackingItemColSettingsPop.align.value === 'right', 'is-align-up': trackingItemColSettingsPop.vertical.value === 'up' }"
                    :style="trackingItemColSettingsPop.popStyle.value"
                    :columns="trackingItemCols.columns.value"
                    :visible-column-count="trackingItemCols.visibleColumnCount.value"
                    @toggle="trackingItemCols.setColumnVisible"
                    @move="trackingItemCols.moveColumn"
                    @reset="trackingItemCols.resetColumns()"
                    @confirm="trackingItemCols.settingsOpen.value = false"
                  />
                </div>
              </div>
            </div>
          </template>

          <div v-if="!detail" class="pm-tracking-empty">
            <MdEmptyState text="请选择要跟踪的采购订单" hint="可在上方「跟踪订单」下拉中选择订单" />
          </div>
          <template v-else>
            <!-- 【标准列表】与「采购订单」等页签完全同构：
                 MdDataTableCard → .md-table-wrap → .ulc-table-wrap → el-table.ulc-table.is-sticky
                 表头主色实底 + 白字、行底纯白无斑马纹、保留 Hover 高亮。 -->
            <div class="ulc-table-wrap pm-tracking-table-wrap">
              <el-table
                ref="trackingItemTableRef"
                :data="detail.items"
                row-key="itemId"
                border
                stripe
                class="ulc-table is-sticky"
                :max-height="fillHeightTrackingItem.maxHeight"
                style="width: 100%"
                :empty-text="'该订单暂无商品明细'"
                @header-dragend="(width: number, oldWidth: number, column: any) => trackingItemCols.handleHeaderDragEnd(width, oldWidth, column)"
              >
                <el-table-column
                  column-key="productName"
                  v-if="isTrackingItemColVisible('productName')"
                  label="商品名称"
                  v-bind="trackingItemColBinding('productName')"
                >
                  <template #header>
                    <span class="ulc-th-text">商品名称</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-cell-stack">
                      <span class="ulc-wrap-text">{{ row.productName || '-' }}</span>
                      <small class="ulc-wrap-text">{{ row.manufacturerName || '-' }}</small>
                    </span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="productCode"
                  v-if="isTrackingItemColVisible('productCode')"
                  label="商品编码"
                  v-bind="trackingItemColBinding('productCode')"
                >
                  <template #header>
                    <span class="ulc-th-text">商品编码</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.productCode || '-' }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="specModel"
                  v-if="isTrackingItemColVisible('specModel')"
                  label="规格型号"
                  v-bind="trackingItemColBinding('specModel')"
                >
                  <template #header>
                    <span class="ulc-th-text">规格型号</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.specModel || '-' }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="quantity"
                  v-if="isTrackingItemColVisible('quantity')"
                  label="订单数量"
                  v-bind="trackingItemColBinding('quantity')"
                >
                  <template #header>
                    <span class="ulc-th-text">订单数量</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text">{{ row.quantity }} {{ row.unit }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="estimatedUnitPrice"
                  v-if="isTrackingItemColVisible('estimatedUnitPrice')"
                  label="订单价"
                  v-bind="trackingItemColBinding('estimatedUnitPrice')"
                >
                  <template #header>
                    <span class="ulc-th-text">订单价</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.estimatedUnitPrice || 0).toFixed(2) }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="latestCatalogPrice"
                  v-if="isTrackingItemColVisible('latestCatalogPrice')"
                  label="最新目录价"
                  v-bind="trackingItemColBinding('latestCatalogPrice')"
                >
                  <template #header>
                    <span class="ulc-th-text">最新目录价</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.latestCatalogPrice || 0).toFixed(2) }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  column-key="priceDiff"
                  v-if="isTrackingItemColVisible('priceDiff')"
                  label="价差"
                  v-bind="trackingItemColBinding('priceDiff')"
                >
                  <template #header>
                    <span class="ulc-th-text">价差</span>
                  </template>
                  <template #default="{ row }">
                    <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.priceDiff || 0).toFixed(2) }}</span>
                  </template>
                </el-table-column>
                <template #empty>
                  <MdEmptyState text="该订单暂无商品明细" />
                </template>
              </el-table>
            </div>
          </template>
        </MdDataTableCard>

        <!-- 【履约轨迹】明细列表下方，按时间倒序展示订单流转记录。
             同样采用标准列表规范（el-table.ulc-table），与上方明细表同款。 -->
        <MdDataTableCard v-if="detail && (detail.tracking ?? []).length" class="pm-tracking-trace-card">
          <template #toolbar>
            <div class="pm-tracking-toolbar">
              <span class="pm-tracking-timeline__title">履约轨迹</span>
              <div class="ulc-col-settings">
                <SpdButton label="列设置" tone="warning" variant="ghost" ref="trackingTraceColSettingsAnchorRef"
                  @click="trackingTraceCols.settingsOpen.value = !trackingTraceCols.settingsOpen.value">
                  <template #icon><Columns3 :size="16" /></template>
                </SpdButton>
                <SpdColumnSettings
                  v-if="trackingTraceCols.settingsOpen.value"
                  ref="trackingTraceColSettingsPopRef"
                  :class="{ 'is-align-right': trackingTraceColSettingsPop.align.value === 'right', 'is-align-up': trackingTraceColSettingsPop.vertical.value === 'up' }"
                  :style="trackingTraceColSettingsPop.popStyle.value"
                  :columns="trackingTraceCols.columns.value"
                  :visible-column-count="trackingTraceCols.visibleColumnCount.value"
                  @toggle="trackingTraceCols.setColumnVisible"
                  @move="trackingTraceCols.moveColumn"
                  @reset="trackingTraceCols.resetColumns()"
                  @confirm="trackingTraceCols.settingsOpen.value = false"
                />
              </div>
            </div>
          </template>
          <div class="ulc-table-wrap pm-tracking-trace-wrap">
            <el-table
              ref="trackingTraceTableRef"
              :data="detail.tracking"
              row-key="trackingId"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightTrackingTrace.maxHeight"
              style="width: 100%"
              :empty-text="'暂无履约轨迹'"
              @header-dragend="(width: number, oldWidth: number, column: any) => trackingTraceCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="eventType"
                v-if="isTrackingTraceColVisible('eventType')"
                label="事件"
                v-bind="trackingTraceColBinding('eventType')"
              >
                <template #header>
                  <span class="ulc-th-text">事件</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ formatBusinessText(row.eventType) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="eventStatus"
                v-if="isTrackingTraceColVisible('eventStatus')"
                label="状态"
                v-bind="trackingTraceColBinding('eventStatus')"
              >
                <template #header>
                  <span class="ulc-th-text">状态</span>
                </template>
                <template #default="{ row }">
                  <SpdStatusChip :tone="statusTone(row.eventStatus)" :label="formatStatusText(row.eventStatus)" />
                </template>
              </el-table-column>
              <el-table-column
                column-key="createTime"
                v-if="isTrackingTraceColVisible('createTime')"
                label="发生时间"
                v-bind="trackingTraceColBinding('createTime')"
              >
                <template #header>
                  <span class="ulc-th-text">发生时间</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="remark"
                v-if="isTrackingTraceColVisible('remark')"
                label="备注"
                v-bind="trackingTraceColBinding('remark')"
              >
                <template #header>
                  <span class="ulc-th-text">备注</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ formatRemarkText(row.remark) }}</span>
                </template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无履约轨迹" />
              </template>
            </el-table>
          </div>
        </MdDataTableCard>
      </div>
    </section>

    <!-- 智能补货分析弹窗（标准弹窗组件） -->
    <BaseModal
      :open="showSmartAnalysisDialog"
      title="智能补货分析"
      :subtitle="smartAnalysisNo || '正在生成分析'"
      size="xl"
      body-max-height="70vh"
      @close="showSmartAnalysisDialog = false"
    >
      <template #body>
        <div class="pm-body">
          <!-- 概览区：扁平化指标条（无卡片包裹），与标准页的标签式信息条同构 -->
          <dl class="pm-fact-grid pm-fact-grid-4">
            <div><dt>分析周期</dt><dd>近{{ smartSelectedPeriod }}天</dd></div>
            <div><dt>公式总量</dt><dd>{{ smartTotalFormulaQty }}</dd></div>
            <div><dt>建议总量</dt><dd>{{ smartTotalRecommendedQty }}</dd></div>
            <div><dt>结果</dt><dd>{{ smartRows.length }} 条</dd></div>
          </dl>

          <div class="pm-table-wrap">
            <table class="master-table pm-table pm-table-wide">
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
                  <td colspan="11" class="pm-empty"><EmptyState message="正在分析一级库实际拣配出库数据..." /></td>
                </tr>
                <tr v-else-if="smartRows.length === 0">
                  <td colspan="11" class="pm-empty"><EmptyState message="暂无可补货建议" /></td>
                </tr>
                <tr v-for="row in smartRows" v-else :key="`${row.warehouseCode}-${row.productCode}`">
                  <td>{{ row.warehouseName }}</td>
                  <td>{{ row.supplierName || '-' }}</td>
                  <td>
                    <span class="pm-product-cell">
                      <strong>{{ row.productName }}</strong>
                      <small>{{ row.productCode }} / {{ row.specModel || '-' }}</small>
                    </span>
                  </td>
                  <td>{{ row.currentQty }}</td>
                  <td>{{ row.issue5 }}</td>
                  <td>{{ row.issue15 }}</td>
                  <td>{{ row.issue30 }}</td>
                  <td>{{ row.issue45 }}</td>
                  <td>{{ row.issue60 }}</td>
                  <td class="pm-quantity-cell">
                    <ElInputNumber
                      class="pm-qty-input"
                      :model-value="row.recommendedQty"
                      :min="0"
                      :step="1"
                      :precision="0"
                      :controls="false"
                      :disabled="demandSubmitting"
                      @change="updateSmartRecommendedQty(row, $event)"
                    />
                  </td>
                  <td>{{ row.formulaText }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <label class="pm-field pm-field-block">
            <span>发起科室</span>
            <el-select
              v-model="smartDeptCode"
              class="pm-select"
              popper-class="spd-select-popper"
              :disabled="demandSubmitting"
              :placeholder="departments.length ? '请选择授权范围内科室' : '当前账号暂无可选科室'"
            >
              <el-option v-for="dept in departments" :key="dept.deptCode" :label="dept.deptName" :value="dept.deptCode" />
            </el-select>
          </label>
        </div>
      </template>
      <template #foot-hint>确认科室后可一键生成采购需求。</template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" :disabled="demandSubmitting" @click="showSmartAnalysisDialog = false"></SpdButton>
        <SpdButton label="生成采购需求" tone="primary" :disabled="smartAnalysisLoading || demandSubmitting || !smartDeptCode || smartRows.length === 0" @click="createDemandFromSmartAnalysis">
          <template #icon><PackagePlus :size="18" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <!-- 需求明细弹窗（标准弹窗组件） -->
    <BaseModal
      :open="showDemandDetailDialog"
      :title="`需求明细 - ${selectedDemandGroup?.demandNo ?? ''}`"
      subtitle="采购需求池 · 需求明细"
      size="lg"
      cancel-text="关闭"
      @close="showDemandDetailDialog = false"
    >
      <template #body>
        <div class="detail-summary-bar">
          <span>来源: {{ selectedDemandGroup?.demandSource }}</span>
          <span>科室: {{ selectedDemandGroup?.deptName || '-' }}</span>
          <span>商品数: {{ selectedDemandGroup?.itemCount }}项</span>
          <span>总数量: {{ selectedDemandGroup?.totalQuantity }}</span>
        </div>
        <table class="master-table">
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
              <td>¥ {{ Number(item.unitPrice || 0).toFixed(2) }}</td>
              <td>¥ {{ Number(item.lineAmount ?? 0).toFixed(2) }}</td>
              <td>{{ item.registrationNo || '-' }}</td>
              <td>{{ item.manufacturerName || '-' }}</td>
            </tr>
          </tbody>
        </table>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="showDemandDetailDialog = false"></SpdButton>
      </template>
    </BaseModal>

    <!-- 订单明细弹窗（标准弹窗组件） -->
    <BaseModal
      :open="showOrderDetailDialog && !!detail"
      :title="detail?.order.orderNo ?? '订单明细'"
      subtitle="采购订单明细"
      size="xl"
      body-max-height="72vh"
      cancel-text="关闭"
      @close="showOrderDetailDialog = false"
    >
      <template #body>
        <section class="purchase-detail-summary order-detail-summary">
          <span>供应商：<strong>{{ detail?.order.supplierName }}</strong></span>
          <span>状态：<strong>{{ statusLabel(detail?.order.orderStatus ?? '') }}</strong></span>
          <span>订单金额：<strong>¥ {{ Number(detail?.order.totalAmount || 0).toFixed(2) }}</strong></span>
          <span>创建时间：<strong>{{ detail?.order.createTime || '-' }}</strong></span>
          <span>修改时间：<strong>{{ detail?.order.updateTime || '-' }}</strong></span>
          <span>预计到货：<strong>{{ detail?.order.expectedArrivalDate || '-' }}</strong></span>
        </section>
        <div class="table-scroll order-detail-table-wrap">
          <table class="master-table purchase-table order-detail-table">
            <thead>
              <tr>
                <th>供应商</th>
                <th>商品编码</th>
                <th>商品名称</th>
                <th>规格型号</th>
                <th>注册证号</th>
                <th>厂家</th>
                <th>单位</th>
                <th>单价</th>
                <th>数量</th>
                <th>金额</th>
                <th>中包装数量</th>
                <th>采购包装数量</th>
                <th>招采子编码</th>
                <th>合同编码</th>
                <th>UDI</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in detail?.items ?? []" :key="item.itemId">
                <td>{{ item.supplierName || detail?.order.supplierName || '-' }}</td>
                <td>{{ item.productCode || '-' }}</td>
                <td>{{ item.productName || '-' }}</td>
                <td>{{ item.specModel || '-' }}</td>
                <td>{{ item.registrationNo || '-' }}</td>
                <td>{{ item.manufacturerName || '-' }}</td>
                <td>{{ item.unit || '-' }}</td>
                <td>¥ {{ Number(item.estimatedUnitPrice || 0).toFixed(2) }}</td>
                <td>{{ item.quantity }}</td>
                <td class="purchase-plan-amount">¥ {{ Number(item.amount || 0).toFixed(2) }}</td>
                <td>{{ item.middlePackageQuantity ?? '-' }}</td>
                <td>{{ item.purchasePackageQuantity ?? '-' }}</td>
                <td>{{ item.tenderSubCode || '-' }}</td>
                <td>{{ item.contractCode || '-' }}</td>
                <td>{{ item.udiCode || '-' }}</td>
              </tr>
              <tr v-if="(detail?.items ?? []).length === 0">
                <td colspan="15" class="approval-empty">该订单暂无商品明细</td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
      <template #footer>
        <span class="pm-foot-hint">订单商品价格与包装信息取创建订单时的业务数据及当前商品目录字段。</span>
        <SpdButton label="关闭" tone="neutral" @click="showOrderDetailDialog = false"></SpdButton>
      </template>
    </BaseModal>

    <!-- 订单作废 / 添加备注弹窗（标准弹窗组件） -->
    <BaseModal
      :open="!!orderOperationMode && !!selectedOrder"
      :title="orderOperationMode === 'void' ? '作废采购订单' : '添加订单备注'"
      :subtitle="orderOperationMode === 'void' ? '订单状态处理' : '订单业务记录'"
      size="sm"
      :confirm-text="orderOperationMode === 'void' ? '确认作废' : '保存备注'"
      :loading="orderActionPending"
      tone="danger"
      @close="orderOperationMode = null"
      @confirm="submitOrderOperation"
    >
      <template #body>
        <div class="order-operation-body">
          <div class="order-operation-order">
            <span>订单编号</span>
            <strong>{{ selectedOrder?.orderNo }}</strong>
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
    </BaseModal>

    <!-- 订单附件弹窗（标准弹窗组件） -->
    <BaseModal
      :open="showOrderAttachmentDialog && !!selectedOrder"
      :title="selectedOrder?.orderNo ?? '订单附件'"
      subtitle="采购订单附件"
      size="lg"
      hide-footer
      @close="closeOrderAttachmentDialog"
    >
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
                <SpdButton label="阅览" @click="previewOrderAttachment(attachment)">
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
    </BaseModal>

    <!-- 新增采购（需求）弹窗 —— 全站标准弹窗模板
         BaseModal 外壳 + .spd-modal-split 两段式（表单在上、列表在下）。
         Header 与「库房货位管理 - 新增弹窗」完全一致。 -->
    <BaseModal
      :open="showDemandModal"
      width="1080px"
      title="新增采购"
      subtitle="采购需求池 · 采购需求录入"
      body-max-height="74vh"
      :body-flex="true"
      cancel-text="取消"
      @close="showDemandModal = false"
    >
      <template #body>
        <!-- 【标准两段式】表单在上、列表在下 -->
        <div class="spd-modal-split">
          <div class="spd-modal-split__form">
            <!-- 业务场景选择：把原先两个「新增」按钮合并为一个入口后的场景区分 -->
            <div class="pm-mode-switch">
              <p class="pm-mode-switch-title">业务场景</p>
              <ElRadioGroup v-model="demandEntryMode" class="pm-mode-radio">
                <ElRadioButton value="hospital">
                  <span class="pm-mode-option"><List :size="16" />按医院目录选商品</span>
                </ElRadioButton>
                <ElRadioButton value="department">
                  <span class="pm-mode-option"><Building2 :size="16" />按科室目录选商品</span>
                </ElRadioButton>
                <ElRadioButton value="manual">
                  <span class="pm-mode-option"><PencilLine :size="16" />自由录入</span>
                </ElRadioButton>
              </ElRadioGroup>
              <p class="pm-mode-switch-hint">
                <template v-if="demandEntryMode === 'hospital'">从全院启用商品目录中检索并选择商品，适用于跨科室通用采购。</template>
                <template v-else-if="demandEntryMode === 'department'">仅可选择当前发起科室已授权的目录商品，适用于科室专属耗材。</template>
                <template v-else>目录中暂无商品时，可直接在明细行内手工录入商品编码、名称与单价。</template>
              </p>
            </div>

            <div class="spd-modal-section-title">采购信息</div>
            <div class="spd-modal-form pm-demand-form">
              <label>
                <span>发起科室 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-select
                  v-model="demandForm.deptCode"
                  popper-class="spd-select-popper"
                  placeholder="请选择授权范围内科室"
                  aria-label="发起科室"
                  @change="demandForm.deptName = departments.find((item) => item.deptCode === demandForm.deptCode)?.deptName || ''"
                >
                  <el-option v-for="dept in departments" :key="dept.deptCode" :label="dept.deptName" :value="dept.deptCode" />
                </el-select>
              </label>
              <label>
                <span>采购来源 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-input v-model.trim="demandForm.demandSource" placeholder="例如：临时采购" aria-label="采购来源" />
              </label>
              <label>
                <span>紧急程度</span>
                <el-select v-model="demandForm.urgentLevel" popper-class="spd-select-popper" aria-label="紧急程度">
                  <el-option label="普通" value="normal" />
                  <el-option label="紧急" value="urgent" />
                </el-select>
              </label>
              <label class="pm-field-wide">
                <span>备注</span>
                <el-input v-model.trim="demandForm.remark" placeholder="可填写采购说明或补充要求" aria-label="备注" />
              </label>
            </div>
          </div>

          <div class="spd-modal-split__table">
            <div class="pm-section-heading">
              <h4>采购明细</h4>
              <div class="pm-section-summary">
                <span>已选 <strong>{{ demandValidItemCount }}</strong> 项</span>
                <span>预计金额 <strong>¥ {{ demandEstimatedAmount.toFixed(2) }}</strong></span>
              </div>
            </div>

            <div class="pm-toolbar">
              <SpdButton
                v-if="demandEntryMode !== 'manual'"
                label="选择商品"
                tone="primary"
                @click="openProductPicker(demandEntryMode === 'department' ? 'department' : 'hospital')"
              >
                <template #icon><Plus :size="17" /></template>
              </SpdButton>
              <SpdButton
                v-else
                label="添加明细行"
                tone="primary"
                @click="addDemandItem"
              >
                <template #icon><Plus :size="17" /></template>
              </SpdButton>
              <label class="pm-search">
                <Search :size="16" />
                <span>商品检索</span>
                <input class="pm-search__input" v-model="demandProductSearchQuery" aria-label="商品检索" placeholder="商品编码、名称或规格" />
              </label>
            </div>

            <p v-if="entryMessage" class="inline-message" role="alert">{{ entryMessage }}</p>

            <table class="spd-modal-table pm-demand-table">
              <thead>
                <tr>
                  <th>商品编码</th>
                  <th>商品名称</th>
                  <th>规格型号</th>
                  <th>单位</th>
                  <th class="col-num">采购数量</th>
                  <th class="col-num">参考单价</th>
                  <th class="col-num">预计金额</th>
                  <th class="col-actions">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="{ item, index } in visibleDemandItems" :key="item.productCode || index">
                  <td class="purchase-code-cell">{{ productByCode(item.productCode)?.productCode || '-' }}</td>
                  <td class="purchase-product-cell">
                    {{ productByCode(item.productCode)?.productName || '请选择商品' }}
                  </td>
                  <td>{{ productByCode(item.productCode)?.specModel || '-' }}</td>
                  <td>{{ productByCode(item.productCode)?.unit || '-' }}</td>
                  <td class="col-num">
                    <input v-integer-quantity v-model.number="item.quantity" class="pm-qty-input-native" type="number" min="1" step="1" :aria-label="`第 ${index + 1} 行采购数量`" />
                  </td>
                  <td class="col-num">¥ {{ Number(productByCode(item.productCode)?.purchasePrice || 0).toFixed(2) }}</td>
                  <td class="col-num">
                    ¥ {{ (Number(item.quantity || 0) * Number(productByCode(item.productCode)?.purchasePrice || 0)).toFixed(2) }}
                  </td>
                  <td class="col-actions">
                    <button class="purchase-row-delete" type="button" @click="removeDemandItem(index)">
                      <Trash2 :size="15" />
                      删除
                    </button>
                  </td>
                </tr>
                <tr v-if="visibleDemandItems.length === 0">
                  <td colspan="8" class="approval-empty">请先选择商品，或切换到「自由录入」手工添加明细行</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>
      <template #footer>
        <span class="pm-foot-hint">保存后可继续审核和生成采购计划。</span>
        <div class="pm-dialog-footer-actions">
          <SpdButton label="取消" tone="neutral" @click="showDemandModal = false"></SpdButton>
          <SpdButton tone="primary" :disabled="demandSubmitting" @click="submitDemand(true)">
          <template #icon><Plus :size="16" /></template>
          {{ demandSubmitting ? '保存中…' : '保存并新建' }}
        </SpdButton>
          <SpdButton tone="primary" :disabled="demandSubmitting" @click="submitDemand(false)">
          <template #icon><Save :size="17" /></template>
          {{ demandSubmitting ? '保存中…' : '保存并关闭' }}
        </SpdButton>
        </div>
      </template>
    </BaseModal>

    <!-- 商品选择器弹窗 —— 全站标准弹窗模板（嵌套在新增采购弹窗之上）
         BaseModal 外壳 + .spd-modal-split 两段式（检索在上、列表在下）。
         修复项：
           1. 选完商品必须有可点击的确认按钮（底部「加入采购明细」常驻可见）；
           2. 表头「全选」复选框 —— 选中当前筛选结果的全部商品；
           3. 检索输入框与「查询」按钮高度对齐 --spd-p-field-height。

         【注意】这里**不能**加 hide-footer：
           BaseModal 的 hideFooter 会连同底部操作条一起隐藏，
           即使传了 #footer 插槽也不会渲染 —— 那正是「选完商品没有确认按钮」
           这个 Bug 的根因。传自定义 #footer 时必须让底部条正常渲染。 -->
    <BaseModal
      :open="showProductPicker && showDemandModal"
      width="960px"
      :title="pickerScope === 'department' ? '按科室目录选商品' : '按医院目录选商品'"
      subtitle="采购需求池 · 商品选择器"
      body-max-height="72vh"
      :body-flex="true"
      @close="showProductPicker = false"
    >
      <template #body>
        <div class="spd-modal-split">
          <div class="spd-modal-split__form">
            <div class="spd-modal-section-title">商品检索</div>
            <form class="pm-toolbar pm-picker-toolbar" @submit.prevent="loadPickerProducts()">
              <label class="pm-search pm-search-field">
                <span>商品检索</span>
                <input class="pm-search__input" v-model="pickerKeyword" aria-label="选择商品检索" placeholder="商品编码、名称或规格" />
              </label>
              <SpdButton label="查询" tone="primary" :disabled="pickerLoading" type="submit">
                <template #icon><Search :size="16" /></template>
              </SpdButton>
              <SpdButton
                label="全选本页"
                tone="neutral"
                :disabled="pickerLoading || !pickerSelectableRows.length"
                :title="pickerSelectableRows.length ? '选中当前筛选结果的全部商品' : '当前没有可选商品'"
                @click="toggleSelectAllPickerRows"
              >
                <template #icon><ListChecks :size="16" /></template>
              </SpdButton>
            </form>
            <p v-if="pickerScope === 'department'" class="pm-picker-dept">发起科室：<strong>{{ demandForm.deptName }}</strong></p>
            <p v-if="pickerError" class="inline-message" role="alert">{{ pickerError }}</p>
          </div>

          <div class="spd-modal-split__table">
            <table class="spd-modal-table pm-picker-table">
              <thead>
                <tr>
                  <th class="col-check">
                    <el-checkbox
                      :model-value="pickerAllSelected"
                      :indeterminate="pickerPartiallySelected"
                      :disabled="pickerLoading || !pickerSelectableRows.length"
                      aria-label="全选当前筛选结果"
                      @change="toggleSelectAllPickerRows"
                    />
                  </th>
                  <th>商品编码</th>
                  <th>商品名称</th>
                  <th>规格型号</th>
                  <th>单位</th>
                  <th class="col-num">参考单价</th>
                </tr>
              </thead>
              <tbody>
                <tr v-if="pickerLoading"><td colspan="6" class="approval-empty">正在加载商品目录...</td></tr>
              <tr v-for="product in pickerRows" v-else :key="product.productCode" :class="{ 'is-picked': demandForm.items.some(item => item.productCode === product.productCode) }">
                <td class="col-check">
                    <el-checkbox
                      :model-value="pickerSelected.has(product.productCode) || isProductInDemand(product.productCode)"
                      :disabled="isProductInDemand(product.productCode)"
                      :aria-label="`选择商品 ${product.productCode}`"
                      :title="isProductInDemand(product.productCode) ? '该商品已添加至本次需求' : ''"
                      @change="(checked: boolean | string | number) => togglePickerProduct(product, Boolean(checked))"
                    />
                  </td>
                  <td>{{ product.productCode }}</td><td>{{ product.productName }}</td><td>{{ product.specModel || '-' }}</td><td>{{ product.unit }}</td><td class="col-num">¥ {{ Number(product.purchasePrice || 0).toFixed(2) }}</td>
                </tr>
                <tr v-if="!pickerLoading && !pickerError && !pickerRows.length"><td colspan="6"><EmptyState :message="pickerScope === 'department' ? '当前发起科室暂无匹配的启用目录商品' : '暂无匹配商品'" /></td></tr>
              </tbody>
            </table>
          </div>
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
        <span class="pm-foot-hint">已选 {{ pickerSelected.size }} 项（支持跨页多选）</span>
        <div class="pm-dialog-footer-actions">
          <SpdButton label="取消" tone="neutral" @click="showProductPicker = false"></SpdButton>
          <!-- 【确认按钮】选完商品后必须能提交；此按钮常驻可见，未选时禁用并给出原因 -->
          <SpdButton
            tone="primary"
            :disabled="!pickerSelected.size || pickerLoading || !!pickerError"
            :title="pickerSelected.size ? '' : '请先勾选要加入采购明细的商品'"
            @click="addSelectedProducts"
          >
            <template #icon><Check :size="16" /></template>
            加入采购明细（{{ pickerSelected.size }}）
          </SpdButton>
        </div>
      </template>
    </BaseModal>

    <!-- 新增采购订单弹窗 —— 全站标准弹窗模板（推倒重写）
         BaseModal 外壳 + .spd-modal-split 两段式（表单在上、明细列表在下）。
         旧版是自绘的「概要卡 + 左右双栏 + 商品行卡」结构，
         与全站标准弹窗完全不一致，本次整体替换为标准模板结构。 -->
    <BaseModal
      :open="showCreateModal"
      width="1080px"
      title="新增采购订单"
      subtitle="采购订单 · 采购订单录入"
      body-max-height="74vh"
      :body-flex="true"
      cancel-text="取消"
      @close="showCreateModal = false"
    >
      <template #body>
        <div class="spd-modal-split">
          <div class="spd-modal-split__form">
            <div class="spd-modal-section-title">采购信息</div>
            <div class="spd-modal-form pm-order-form">
              <label>
                <span>供应商 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-select
                  v-model="form.supplierName"
                  popper-class="spd-select-popper"
                  filterable
                  placeholder="请选择供应商"
                  aria-label="供应商"
                >
                  <el-option
                    v-for="supplier in suppliers"
                    :key="supplier.supplierName"
                    :label="supplier.supplierName"
                    :value="supplier.supplierName"
                  />
                </el-select>
              </label>
              <label>
                <span>订单来源</span>
                <el-select v-model="form.orderSource" popper-class="spd-select-popper" aria-label="订单来源">
                  <el-option label="手工创建" value="manual" />
                  <el-option label="采购计划" value="plan" />
                  <el-option label="采购需求" value="demand" />
                </el-select>
              </label>
              <label>
                <span>采购类型</span>
                <el-select v-model="form.purchaseType" popper-class="spd-select-popper" aria-label="采购类型">
                  <el-option label="常规采购" value="regular" />
                  <el-option label="临时采购" value="temporary" />
                  <el-option label="紧急采购" value="urgent" />
                </el-select>
              </label>
              <label>
                <span>预计到货日期</span>
                <el-date-picker
                  v-model="form.expectedArrivalDate"
                  type="date"
                  value-format="YYYY-MM-DD"
                  format="YYYY-MM-DD"
                  placeholder="请选择预计到货日期"
                  class="pm-date-picker"
                  aria-label="预计到货日期"
                />
              </label>
              <label class="pm-field-wide">
                <span>订单备注</span>
                <el-input
                  v-model="form.remark"
                  type="textarea"
                  :rows="2"
                  placeholder="如：到货地点、付款条款、质量要求等"
                  aria-label="订单备注"
                />
              </label>
            </div>
          </div>

          <div class="spd-modal-split__table">
            <div class="pm-section-heading">
              <h4>采购明细</h4>
              <div class="pm-section-summary">
                <span>商品种类 <strong>{{ form.items.filter((i) => i.productCode).length }}</strong> 种</span>
                <span>总数量 <strong>{{ form.items.reduce((s, i) => s + (Number(i.quantity) || 0), 0) }}</strong></span>
                <span>合计金额 <strong>¥ {{ form.items.reduce((s, i) => s + (Number(i.quantity) || 0) * (Number(i.estimatedUnitPrice) || 0), 0).toFixed(2) }}</strong></span>
              </div>
            </div>

            <div class="pm-toolbar">
              <label class="pm-search pm-search-field">
                <Search :size="16" />
                <input class="pm-search__input" v-model="productSearchQuery" aria-label="商品检索" placeholder="商品编码 / 名称 / 规格" />
              </label>
              <SpdButton label="添加商品" tone="primary" :disabled="filteredProducts.length === 0" @click="addItem">
                <template #icon><Plus :size="16" /></template>
              </SpdButton>
            </div>

            <table class="spd-modal-table pm-order-table">
              <thead>
                <tr>
                  <th>商品</th>
                  <th class="col-num">采购数量</th>
                  <th>单位</th>
                  <th class="col-num">单价</th>
                  <th class="col-num">金额</th>
                  <th class="col-actions">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(item, index) in form.items" :key="index">
                  <td>
                    <el-select
                      v-model="item.productCode"
                      popper-class="spd-select-popper"
                      filterable
                      placeholder="请选择商品"
                      class="pm-order-product-select"
                      aria-label="选择商品"
                      @change="fillProduct(index)"
                    >
                      <el-option
                        v-for="product in filteredProducts"
                        :key="product.productCode"
                        :label="`${product.productName} · ${product.specModel || ''}`"
                        :value="product.productCode"
                      />
                    </el-select>
                    <small v-if="item.productCode" class="pm-order-item-meta">
                      编码 {{ productByCode(item.productCode)?.productCode || '-' }}
                    </small>
                    <small v-else class="pm-order-item-meta is-placeholder">请从商品目录选择一项</small>
                  </td>
                  <td class="col-num">
                    <input v-integer-quantity v-model.number="item.quantity" class="pm-qty-input-native" type="number" min="1" step="1" :aria-label="`第 ${index + 1} 行采购数量`" />
                  </td>
                  <td>{{ item.unit || '-' }}</td>
                  <td class="col-num">
                    <input v-model.number="item.estimatedUnitPrice" class="pm-qty-input-native" type="number" min="0" step="0.01" placeholder="0.00" :aria-label="`第 ${index + 1} 行单价`" />
                  </td>
                  <td class="col-num">¥ {{ ((Number(item.quantity) || 0) * (Number(item.estimatedUnitPrice) || 0)).toFixed(2) }}</td>
                  <td class="col-actions">
                    <button class="purchase-row-delete" type="button" :disabled="form.items.length === 1" @click="removeItem(index)">
                      <Trash2 :size="15" />
                      删除
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>
      <template #footer>
        <span class="pm-foot-hint">保存后可在「采购订单」中继续提交、审批、发送与收货验收。</span>
        <div class="pm-dialog-footer-actions">
          <SpdButton label="取消" tone="neutral" @click="showCreateModal = false"></SpdButton>
          <SpdButton tone="primary" :disabled="orderSubmitting" @click="submitCreate">
          <template #icon><Save :size="15" /></template>
          {{ orderSubmitting ? '保存中…' : '保存采购订单' }}
        </SpdButton>
        </div>
      </template>
    </BaseModal>

    <!-- 关闭采购订单弹窗（标准弹窗组件） -->
    <BaseModal
      :open="!!closeTarget"
      title="关闭采购订单"
      subtitle="订单关闭登记"
      size="sm"
      confirm-text="确认关闭"
      @close="closeTarget = null"
      @confirm="submitClose"
    >
      <template #body>
        <div class="pm-fact-grid">
          <article>
            <span>订单编号</span>
            <strong>{{ closeTarget?.orderNo }}</strong>
          </article>
          <article>
            <span>数量履约</span>
            <strong>{{ closeTarget?.receivedQuantity }} / {{ closeTarget?.orderQuantity }}</strong>
          </article>
          <article>
            <span>剩余数量</span>
            <strong>{{ closeTarget ? remainingQty(closeTarget) : 0 }}</strong>
          </article>
        </div>
        <label class="pm-field-block">
          <span>关闭原因</span>
          <textarea v-model="closeReason" rows="4" placeholder="请填写关闭原因，系统将写入订单跟踪和审计日志" />
        </label>
      </template>
    </BaseModal>

    <!-- 采购计划行操作（审核 / 驳回 / 转订单）确认弹窗（标准弹窗组件） -->
    <BaseModal
      :open="!!planActionTarget"
      :title="planActionName === 'approve' ? '采购计划审核' : planActionName === 'reject' ? '驳回采购计划' : '采购计划转订单'"
      :subtitle="planActionTarget?.planNo ?? ''"
      size="sm"
      :confirm-text="planActionName === 'approve' ? '确认审核' : planActionName === 'reject' ? '确认驳回' : '确认转订单'"
      :loading="planActionPending"
      :tone="planActionName === 'reject' ? 'danger' : 'primary'"
      @close="closePlanAction"
      @confirm="submitPlanAction"
    >
      <template #body>
        <p class="pm-action-prompt">
          <template v-if="planActionName === 'approve'">确认审核通过该采购计划？审核后可继续生成采购订单。</template>
          <template v-else-if="planActionName === 'reject'">确认驳回该采购计划？驳回后计划将退回发起环节。</template>
          <template v-else>确认按明细配送商生成采购订单？生成后进入「采购订单」列表。</template>
        </p>
        <label class="pm-field-block">
          <span>{{ planActionName === 'reject' ? '驳回原因' : '操作意见' }}</span>
          <textarea
            v-model="planActionText"
            rows="4"
            :placeholder="planActionName === 'reject' ? '请填写驳回原因，将写入计划跟踪与审计日志' : '可填写操作意见（选填）'"
          />
        </label>
      </template>
    </BaseModal>
  </section>
  <PurchasePlanDetailDialog :plan-no="planDetailNo" @close="planDetailNo = ''" @updated="loadData" />
</template>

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
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
  padding: 14px 16px 16px;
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

.purchase-product-picker-mask .master-table {
  font-size: var(--spd-font-size-base) !important;
  line-height: var(--spd-lh-base);
}

.purchase-product-picker-mask .master-table thead th {
  font-size: var(--spd-font-size-table-head) !important;
  padding: 10px 12px !important;
}

.purchase-product-picker-mask .master-table tbody td {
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

.action-row--plans .inline-select,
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
  background: linear-gradient(180deg, var(--spd-p-bg-subtle) 0%, var(--spd-p-success-bg) 100%) !important;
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

.purchase-plan-amount {
  font-family: var(--spd-font-family-mono);
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--md-primary-strong, var(--spd-text-heading));
  white-space: nowrap;
  text-align: right;
}

/* 采购计划仅 8 列，保留适度最小宽度避免字段挤压 */
.purchase-plan-table {
  min-width: 1080px;
}

.purchase-plan-table td {
  vertical-align: middle;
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

.purchase-product-picker-mask header {
  margin: 0 0 10px;
  padding: 0;
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 8px;
}

.purchase-product-picker-mask header h3 {
  margin: 0;
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
  color: var(--spd-p-text);
  line-height: var(--spd-lh-tight);
}

.purchase-product-picker-mask header .btn-icon {
  margin-left: auto;
}

.purchase-product-picker-mask .purchase-entry-toolbar {
  margin: 0 0 10px;
  flex-shrink: 0;
}

.purchase-product-picker-mask .table-scroll {
  flex: 1;
  min-height: 0;
  max-height: none;
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
}

.purchase-product-picker-mask .pagination-controls,
.purchase-product-picker-mask .master-pagination {
  flex-shrink: 0;
  margin-top: 10px;
}

.purchase-product-picker-mask footer {
  flex-shrink: 0;
  margin-top: 12px;
  padding: 12px 0 0;
  border-top: 1px solid var(--spd-p-info-bg);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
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

.modal-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(180px, 1fr));
  gap: 14px;
  margin: 18px 0;
}

.modal-grid label,
.item-editor article {
  display: grid;
  gap: 6px;
}

.modal-grid input,
.modal-grid select,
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

/* ── Purchase create modal ─────────────────────────────────────────────
   双栏布局：左 = 采购信息（基本字段 + 提示卡）
              右 = 采购明细（行卡 + 合计）
   顶部 4 张概要卡，底部固定操作区。
   ─────────────────────────────────────────────────────────────────── */
.purchase-create-mask {
  padding: 24px;
}

/* ---------- 头部 ---------- */
.purchase-create-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 18px 24px;
  border-bottom: 1px solid var(--spd-p-border);
  background: linear-gradient(180deg, var(--spd-p-bg) 0%, var(--spd-p-bg-muted) 100%);
}

/* ---------- 顶部 4 张概要卡 ---------- */
.purchase-create-overview {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  padding: 14px 24px;
  border-bottom: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg);
}

/* ---------- 主体：左右双栏 ---------- */
.purchase-create-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.4fr);
  gap: 14px;
  min-height: 0;
  padding: 14px 24px;
  overflow: hidden;
}

/* ---------- 左栏：采购信息表单 ---------- */
.purchase-create-form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px 14px;
  padding: 16px;
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

/* ---------- 右栏：采购明细 ---------- */
.purchase-create-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg);
}

/* ---------- 合计 ---------- */
.purchase-create-summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  padding: 12px 14px;
  border-top: 1px solid var(--spd-p-border);
  background: linear-gradient(180deg, var(--spd-p-bg) 0%, var(--spd-p-primary-bg) 100%);
}

/* ---------- 底部 ---------- */
.purchase-create-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 24px;
  border-top: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg);
}

/* ---------- 响应式 ---------- */
@media (max-width: 1100px) {
  .purchase-create-body { grid-template-columns: 1fr; }
  .purchase-create-overview { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .purchase-create-item-row {
    grid-template-columns: minmax(0, 1.4fr) 80px 80px 100px 100px 60px;
  }
}

@media (max-width: 720px) {}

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
  .purchase-create-modal .modal-grid,
  .item-editor article {
    grid-template-columns: 1fr;
  }}</style>
