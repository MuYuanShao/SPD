<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  AlertTriangle,
  Check,
  CheckCircle2,
  CopyPlus,
  Eye,
  Package,
  ScanLine,
  PackagePlus,
  Pencil,
  Plus,
  Save,
  Search,
  Trash2,
  X,
  XCircle
} from '@lucide/vue'
import {
  fetchReceivingOptions,
  fetchReceivingOrders,
  fetchPurchaseOrderReceivingItems,
  searchReceivingOrders,
  type ReceivingPurchaseOrder,
  fetchReceivingSupplierProducts,
  updateReceivingAction,
  type ReceivingOptionRow,
  type ReceivingOrderRow,
  type SupplierOption
} from '../../api/receivingOrders'
import StatusMessage from '../../components/common/StatusMessage.vue'
import type { SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import ProcurementControlPanel from './ProcurementControlPanel.vue'
import DeliveryOcr from './DeliveryOcr.vue'
import { useAuthStore } from '../../stores/auth'
import { useReceivingOrderCreateActions } from '../../composables/useReceivingOrderCreateActions'
import { useReceivingOrderDetail } from '../../composables/useReceivingOrderDetail'
import { useReceivingOrderForm } from '../../composables/useReceivingOrderForm'
import { useReceivingOrderPagination } from '../../composables/useReceivingOrderPagination'
import { batchOwnershipLabel, formatStatusText, settlementPointLabel } from '../../utils/chineseDisplay'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import BaseModal from '../../components/common/BaseModal.vue'

import {
  Columns3,
  ChevronDown
} from '@lucide/vue'
import { useNotify } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()


type ReceivingTab = 'pending' | 'completed'

interface ItemDraft {
  productCode: string
  purchaseOrderItemId: number | undefined
  productionBatchNo: string
  udiCode: string
  productionDate: string
  expireDate: string
  quantity: number
  qualifiedQuantity: number
  unqualifiedQuantity: number
}

function createEmptyItemDraft(): ItemDraft {
  return {
    productCode: '',
    purchaseOrderItemId: undefined,
    productionBatchNo: '',
    udiCode: '',
    productionDate: '',
    expireDate: '',
    quantity: 1,
    qualifiedQuantity: 1,
    unqualifiedQuantity: 0
  }
}

function getProductName(code: string) {
  if (!code) return '-'
  const product = products.value.find((item) => item.productCode === code)
  return product?.productName || code
}

const rows = ref<ReceivingOrderRow[]>([])
const warehouses = ref<ReceivingOptionRow[]>([])
const products = ref<ReceivingOptionRow[]>([])
const suppliers = ref<SupplierOption[]>([])
const summary = ref<Record<string, number>>({})
const authStore = useAuthStore()
const optionsLoaded = ref(false)
const optionsLoading = ref(false)
const selectedItemIndexes = ref<number[]>([])
const scanCode = ref('')
const canCreate = computed(() => authStore.hasPermission('receiving-order:create'))
const canUpdate = computed(() => authStore.hasPermission('receiving-order:update'))
const canApprove = computed(() => authStore.hasPermission('receiving-order:approve'))
const canReject = computed(() => authStore.hasPermission('receiving-order:reject'))
const quantityMismatch = computed(() => form.items.some(item =>
  !Number.isInteger(item.quantity) || item.quantity < 1 ||
  !Number.isInteger(item.qualifiedQuantity) || item.qualifiedQuantity < 0 ||
  !Number.isInteger(item.unqualifiedQuantity) || item.unqualifiedQuantity < 0 ||
  item.qualifiedQuantity + item.unqualifiedQuantity !== item.quantity
))
const loading = ref(true)
const listError = ref('')
const hasAppliedFilters = ref(false)
let listRequestId = 0
const auditTarget = ref<ReceivingOrderRow | null>(null)
const auditOpen = ref(false)
const auditError = ref('')
const rejectOpen = ref(false)
const rejectTarget = ref<ReceivingOrderRow | null>(null)
const rejectReason = ref('')
const rejectSubmitting = computed(() => !!rejectTarget.value && actionLoadingNo.value === `${rejectTarget.value.receivingNo}:reject`)
const auditSubmitting = computed(() => !!auditTarget.value && actionLoadingNo.value === `${auditTarget.value.receivingNo}:approve`)
const showCreateModal = ref(false)
const editingReceivingNo = ref('')
const actionLoadingNo = ref('')
const activeTab = ref<ReceivingTab>('pending')
const tabPageState = reactive<Record<ReceivingTab, { page: number; size: number }>>({
  pending: { page: 1, size: 20 },
  completed: { page: 1, size: 20 }
})
const query = reactive({
  receivingNo: '',
  purchaseOrderNo: '',
  supplierName: '',
  warehouseName: '',
  startDate: '',
  endDate: '',
  status: ''
})
function resetReceivingSearch() {
  Object.assign(query, { receivingNo: '', purchaseOrderNo: '', supplierName: '', warehouseName: '', startDate: '', endDate: '', status: '' })
  void searchOrders()
}

const {
  form,
  supplierSearchQuery,
  filteredSuppliers,
  supplierSearchLoading,
  supplierSearchError,
  searchSuppliers,
  createTotals,
  selectSupplier,
  clearSupplier,
  resetForm,
  openCreateModal: openCreateForm,
  closeCreateModal,
  closeSupplierDropdown,
  addItem,
  removeItem,
  syncQualifiedQuantity
} = useReceivingOrderForm({ suppliers, showCreateModal, editingReceivingNo })
const {
  detail,
  detailLoading,
  detailPage,
  detailSize,
  detailQuery,
  openDetail,
  searchDetailItems,
  changeDetailPage,
  changeDetailPageSize
} = useReceivingOrderDetail()
const { currentPage, pageSize, totalItems, changePage, changePageSize, searchOrders } =
  useReceivingOrderPagination({ reload: loadData })

const { submitting, submitCreate, submitCreateAndContinue, openEditModal: openEditForm } =
  useReceivingOrderCreateActions({
    form,
    supplierSearchQuery,
    showCreateModal,
    editingReceivingNo,
    resetForm,
    addItem,
    reload: loadData,
    notify
  })
const statusOptions = [
  { value: '', label: '全部已完成' },
  { value: 'accepted', label: '待入库' },
  { value: 'approved', label: '已入库' },
  { value: 'rejected', label: '已拒收' }
]

const tabs = computed(() => [
  { key: 'pending' as const, label: '待收货', count: summary.value.draftCount ?? 0 },
  { key: 'completed' as const, label: '已验收', count: summary.value.completedCount ?? 0 }
])

function statusLabel(status: string) {
  return statusOptions.find((item) => item.value === status)?.label ?? formatStatusText(status)
}

/**
 * 收货验收状态 → 全站通用状态条色调（SpdStatusChip 的 tone）。
 * 已验收 → success；已驳回 → danger；其余（待收货等）→ warning。
 */
function statusTone(status: string): SpdStatusChipTone {
  if (status === 'approved') return 'success'
  if (status === 'rejected') return 'danger'
  return 'warning'
}

const appliedStatus = ref('')
async function loadData() {
  const requestId = ++listRequestId
  const tab = activeTab.value
  const filters = { ...query }
  loading.value = true
  listError.value = ''
  try {
    const listData = await fetchReceivingOrders({
        ...filters,
        statusGroup: tab,
        page: String(currentPage.value),
        size: String(pageSize.value)
      })
    if (requestId !== listRequestId) return
    hasAppliedFilters.value = Object.values(filters).some(value => value.trim().length > 0)
    appliedStatus.value = filters.status
    rows.value = listData.rows
    totalItems.value = listData.total
    tabPageState[tab] = { page: currentPage.value, size: pageSize.value }
    summary.value = listData.summary ?? {}
  } catch (error) {
    if (requestId === listRequestId) {
      listError.value = error instanceof Error ? error.message : '收货单加载失败'
    }
  } finally {
    if (requestId === listRequestId) loading.value = false
  }
}

async function ensureOptions() {
  if (optionsLoaded.value || optionsLoading.value) return
  optionsLoading.value = true
  try {
    const optionData = await fetchReceivingOptions()
    warehouses.value = optionData.warehouses
    products.value = optionData.products
    suppliers.value = optionData.suppliers
    optionsLoaded.value = true
  } finally {
    optionsLoading.value = false
  }
}

const receivableOrders = ref<ReceivingPurchaseOrder[]>([])
const orderLines = ref(new Map<number, { remaining: number; name: string; minimum: number; high: boolean }>())
const orderLoading = ref(false)
const orderReadFailed = ref(false)
let orderLookup = 0
let lineLookup = 0
async function lookupOrders(keyword = '') {
  const id = ++orderLookup
  try {
    const page = await searchReceivingOrders(keyword)
    if (id === orderLookup) receivableOrders.value = page.rows
  } catch (error) {
    if (id === orderLookup) notify.error(error instanceof Error ? error.message : '采购订单查询失败')
  }
}

function resetOrderLines() {
  ++lineLookup
  orderReadFailed.value = false
  orderLoading.value = false
  orderLines.value.clear()
  form.items = []
  selectedItemIndexes.value = []
  clearSupplier()
}

function switchSource() {
  form.purchaseOrderNo = ''
  resetOrderLines()
  if (form.sourceType === 'purchase_order') void lookupOrders()
}

watch(showCreateModal, open => {
  ++lineLookup
  orderReadFailed.value = false
  orderLoading.value = false
  orderLines.value.clear()
  if (open && !editingReceivingNo.value) void lookupOrders()
}, { flush: 'sync' })

async function loadOrderLines(orderNo: string, preserveDraft = false) {
  if (!preserveDraft) resetOrderLines()
  orderReadFailed.value = false
  if (!orderNo) return
  const id = ++lineLookup
  orderLoading.value = true
  try {
    const { order, items } = await fetchPurchaseOrderReceivingItems(orderNo)
    if (id !== lineLookup) return
    if (!items.length) throw new Error('该订单已无可收数量，请重新选择')
    if (!preserveDraft) {
      form.supplierId = Number(order.supplierId)
      form.supplierName = supplierSearchQuery.value = String(order.supplierName)
    }
    orderLines.value.clear()
    for (const row of items) {
      const lineId = Number(row.purchaseOrderItemId)
      const quantity = Number(row.pendingQuantity)
      orderLines.value.set(lineId, {
        remaining: quantity, name: String(row.productName), minimum: Number(row.minPurchaseQty || 1),
        high: Number(row.highValue) === 1
      })
    }
    if (!preserveDraft) {
      form.items = items.map(row => ({
        ...createEmptyItemDraft(), productCode: String(row.productCode),
        purchaseOrderItemId: Number(row.purchaseOrderItemId),
        quantity: Number(row.pendingQuantity), qualifiedQuantity: Number(row.pendingQuantity)
      }))
    }
  } catch (error) {
    if (id !== lineLookup) return
    if (preserveDraft) orderReadFailed.value = true
    else form.purchaseOrderNo = ''
    notify.error(error instanceof Error ? error.message : '订单明细加载失败')
  } finally {
    if (id === lineLookup) orderLoading.value = false
  }
}

const orderLimitExceeded = computed(() => {
  const totals = new Map<number, number>()
  return form.items.some(item => {
    const id = item.purchaseOrderItemId
    if (!id) return false
    const total = (totals.get(id) || 0) + Number(item.quantity)
    totals.set(id, total)
    return total > (orderLines.value.get(id)?.remaining ?? 0)
  })
})
const saveDisabled = computed(() => submitting.value || orderLoading.value || orderReadFailed.value || !form.items.length ||
  quantityMismatch.value || orderLimitExceeded.value || (form.sourceType === 'purchase_order' && !form.purchaseOrderNo))

async function openCreateModal() {
  await ensureOptions()
  selectedItemIndexes.value = []
  openCreateForm()
}

async function openEditModal(row: ReceivingOrderRow) {
  await ensureOptions()
  selectedItemIndexes.value = []
  await openEditForm(row)
  if (form.sourceType === 'purchase_order' && form.purchaseOrderNo) {
    await loadOrderLines(form.purchaseOrderNo, true)
  }
}

const supplierSelectOptions = computed<SupplierOption[]>(() => {
  const base = filteredSuppliers.value.length ? filteredSuppliers.value : suppliers.value
  const merged = new Map<number, SupplierOption>()
  for (const item of base) merged.set(item.supplierId, item)
  if (form.supplierId && form.supplierName && !merged.has(form.supplierId)) {
    merged.set(form.supplierId, { supplierId: form.supplierId, supplierName: form.supplierName })
  }
  return [...merged.values()]
})

function onSupplierChange(supplierId: number | undefined) {
  if (!supplierId) {
    clearSupplier()
    return
  }
  const supplier = supplierSelectOptions.value.find((item) => item.supplierId === supplierId)
    ?? suppliers.value.find((item) => item.supplierId === supplierId)
  if (supplier) selectSupplier(supplier)
}

function onSupplierVisibleChange(visible: boolean) {
  if (!visible) closeSupplierDropdown()
  if (visible && !form.purchaseOrderNo) void searchSuppliers('')
}

function toggleItemCheck(index: number, checked: boolean | string | number) {
  const isChecked = checked === true
  const exists = selectedItemIndexes.value.includes(index)
  if (isChecked && !exists) selectedItemIndexes.value = [...selectedItemIndexes.value, index]
  if (!isChecked && exists) selectedItemIndexes.value = selectedItemIndexes.value.filter((value) => value !== index)
}

watch(() => form.items, () => {
  selectedItemIndexes.value = []
}, { flush: 'sync' })

const supplierPickerOpen = ref(false)
const supplierPickerKeyword = ref('')
const supplierPickerAppliedKeyword = ref('')
const supplierPickerRows = ref<Array<ReceivingOptionRow & { productCode: string }>>([])
const supplierPickerSelected = reactive(new Map<string, ReceivingOptionRow & { productCode: string }>())
const supplierPickerPage = reactive({ page: 1, size: 20, total: 0 })
const supplierPickerBusy = ref(false)
const supplierPickerError = ref('')
let supplierPickerRequest = 0

function receivingHasProduct(code: string) {
  return form.items.some(item => item.productCode === code)
}

const supplierPickerAvailable = computed(() => supplierPickerRows.value.filter(row => !receivingHasProduct(row.productCode)))
const supplierPickerAll = computed(() => supplierPickerAvailable.value.length > 0 &&
  supplierPickerAvailable.value.every(row => supplierPickerSelected.has(row.productCode)))

function closeSupplierPicker() {
  supplierPickerRequest++
  supplierPickerOpen.value = false
  supplierPickerBusy.value = false
  supplierPickerSelected.clear()
}

watch([showCreateModal, () => form.supplierId, () => form.purchaseOrderNo, () => form.sourceType], closeSupplierPicker)

async function loadSupplierPicker(page = 1) {
  const supplierId = form.supplierId
  if (!supplierId || !supplierPickerOpen.value) return
  const request = ++supplierPickerRequest
  supplierPickerBusy.value = true
  supplierPickerError.value = ''
  supplierPickerRows.value = []
  try {
    const result = await fetchReceivingSupplierProducts({
      supplierId, purchaseOrderNo: form.sourceType === 'purchase_order' ? form.purchaseOrderNo : undefined,
      keyword: supplierPickerAppliedKeyword.value, page, size: supplierPickerPage.size
    })
    if (request !== supplierPickerRequest) return
    supplierPickerRows.value = result.rows
    supplierPickerPage.page = result.page ?? page
    supplierPickerPage.total = result.total
  } catch (error) {
    if (request !== supplierPickerRequest) return
    supplierPickerError.value = error instanceof Error ? error.message : '配送商商品目录加载失败'
    supplierPickerPage.total = 0
  } finally {
    if (request === supplierPickerRequest) supplierPickerBusy.value = false
  }
}

function searchSupplierPicker() {
  supplierPickerAppliedKeyword.value = supplierPickerKeyword.value
  void loadSupplierPicker()
}

function openSupplierPicker() {
  if (form.sourceType === 'purchase_order' && !form.purchaseOrderNo) {
    notify.warning('请先选择采购订单')
    return
  }
  if (!form.supplierId || (form.sourceType === 'temporary' && supplierSearchQuery.value !== form.supplierName)) {
    notify.warning('请先选择配送商')
    return
  }
  supplierPickerOpen.value = true
  supplierPickerKeyword.value = ''
  supplierPickerPage.total = 0
  searchSupplierPicker()
}

function toggleSupplierPickerProduct(row: ReceivingOptionRow & { productCode: string }, checked: boolean) {
  if (checked) supplierPickerSelected.set(row.productCode, row)
  else supplierPickerSelected.delete(row.productCode)
}

function toggleSupplierPickerPage(checked: boolean) {
  for (const row of supplierPickerAvailable.value) toggleSupplierPickerProduct(row, checked)
}

function addSupplierPickerProducts() {
  if (supplierPickerBusy.value || supplierPickerError.value) return
  for (const row of supplierPickerSelected.values()) {
    if (receivingHasProduct(row.productCode)) continue
    if (!products.value.some(product => product.productCode === row.productCode)) products.value.push(row)
    form.items.push({ ...createEmptyItemDraft(), productCode: row.productCode })
  }
  closeSupplierPicker()
}

function removeReceivingItem(index: number) {
  const previousLength = form.items.length
  removeItem(index)
  if (form.items.length === previousLength) return
  selectedItemIndexes.value = selectedItemIndexes.value
    .filter(selected => selected !== index)
    .map(selected => selected > index ? selected - 1 : selected)
}

function deleteSelectedItems() {
  const selected = new Set(selectedItemIndexes.value)
  form.items = form.items.filter((_, index) => !selected.has(index))
}

function splitLot() {
  const index = selectedItemIndexes.value[0]
  if (index === undefined) return
  const item = form.items[index]
  if (!item || item.qualifiedQuantity < 2) return
  item.quantity -= 1
  syncQualifiedQuantity(index)
  form.items.splice(index + 1, 0, { ...createEmptyItemDraft(), productCode: item.productCode, purchaseOrderItemId: item.purchaseOrderItemId })
  selectedItemIndexes.value = []
}

function copySelectedItems() {
  const firstIndex = selectedItemIndexes.value[0]
  if (typeof firstIndex !== 'number') return
  const source = form.items[firstIndex]
  if (!source) return
  form.items.push({ ...createEmptyItemDraft(), productCode: source.productCode, purchaseOrderItemId: source.purchaseOrderItemId })
  selectedItemIndexes.value = []
}

function scanProduct() {
  const code = scanCode.value.trim()
  if (!code) return
  const product = products.value.find((item) => item.productCode === code)
  if (!product) {
    notify.success(`未找到启用的商品编码：${code}`)
    return
  }
  const existing = form.items.findIndex((item) => item.productCode === code)
  if (existing >= 0) {
    selectedItemIndexes.value = [existing]
    scanCode.value = ''
    return
  }
  form.items.push({ ...createEmptyItemDraft(), productCode: code })
  scanCode.value = ''
}

async function confirmCloseCreateModal() {
  closeCreateModal()
}

async function switchTab(tab: ReceivingTab) {
  if (tab === activeTab.value) return
  tabPageState[activeTab.value] = { page: currentPage.value, size: pageSize.value }
  activeTab.value = tab
  rows.value = []
  totalItems.value = 0
  query.status = ''
  currentPage.value = tabPageState[tab].page
  pageSize.value = tabPageState[tab].size
  await loadData()
}

function openAudit(row: ReceivingOrderRow) {
  if (actionLoadingNo.value) return
  auditTarget.value = row
  auditError.value = ''
  auditOpen.value = true
}

async function confirmAudit() {
  const row = auditTarget.value
  if (!row || actionLoadingNo.value) return
  actionLoadingNo.value = `${row.receivingNo}:approve`
  auditError.value = ''
  try {
    const result = await updateReceivingAction(row.receivingNo, row.receivingStatus === 'accepted' ? 'post' : 'approve', '验收通过')
    if (result.status === 'approved') {
      notify.success(`${row.receivingNo} 已审核入库`)
    } else if (result.status === 'accepted') {
      notify.success(`${row.receivingNo} 验收通过，等待单独入库`)
    } else if (result.status === 'rejected') {
      notify.success(`${row.receivingNo} 已整单拒收`)
    } else {
      notify.success(`${row.receivingNo} 本级审核通过，等待后续审核`)
    }
    auditOpen.value = false
    await loadData()
  } catch (error) {
    auditError.value = error instanceof Error ? error.message : '审核失败，请重试'
  } finally {
    actionLoadingNo.value = ''
  }
}

async function rejectReceiving(row: ReceivingOrderRow) {
  if (actionLoadingNo.value) return
  rejectTarget.value = row
  rejectReason.value = ''
  rejectOpen.value = true
}

async function confirmReject() {
  const row = rejectTarget.value
  const reason = rejectReason.value.trim()
  if (!row || !reason || actionLoadingNo.value) return
  actionLoadingNo.value = `${row.receivingNo}:reject`
  try {
    await updateReceivingAction(row.receivingNo, 'reject', reason)
    notify.success(`${row.receivingNo} 已拒收`)
    rejectOpen.value = false
    rejectTarget.value = null
    await loadData()
  } catch (error) {
    notify.error(error instanceof Error ? error.message : `${row.receivingNo} 操作失败`)
  } finally {
    actionLoadingNo.value = ''
  }
}

onMounted(() => {
  loadData()
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const RECEIVINGLIST_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'receiptNo', label: '收货单号', width: 180, visible: true, weight: 4, minWidth: 140, maxWidth: 280 },
  { key: 'purchaseOrder', label: '采购订单', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'supplierName', label: '供应商', width: 170, visible: true, weight: 5, minWidth: 120, maxWidth: 300 },
  { key: 'warehouseName', label: '入库库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 240 },
  { key: 'detailCount', label: '明细数', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'receiptQty', label: '收货数量', width: 100, visible: true, weight: 2, minWidth: 80, maxWidth: 140 },
  { key: 'amount', label: '入库金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'receiptTime', label: '收货时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'updateTime', label: '修改时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 170, visible: true, fill: true, minWidth: 140, maxWidth: 300 }
]

const receivingListCols = useListColumns({
  storageKey: 'spd-receiving-list-cols-v1',
  defaults: RECEIVINGLIST_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const receivingListTableRef = receivingListCols.tableRef
const fillHeightReceivingList = useFillHeightTable({ tableRef: receivingListTableRef })
const isReceivingListColVisible = (key: string) => receivingListCols.isColumnVisible(key)
const receivingListColBinding = (key: string) => receivingListCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const receivingListActionFix = useActionColumnFix()
const receivingListActionFixed = computed(() => receivingListActionFix.actionFixedBinding.value)

watch(
  [receivingListTableRef],
  () => {
    receivingListActionFix.observe(receivingListTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const receivingListColSettingsAnchorRef = ref<HTMLElement | null>(null)
const receivingListColSettingsPopRef = ref<HTMLElement | null>(null)
const receivingListColSettingsPop = useColSettingsPopover({
  open: receivingListCols.settingsOpen,
  anchorRef: receivingListColSettingsAnchorRef,
  popRef: receivingListColSettingsPopRef
})

</script>

<template><section class="md-page receiving-page spd-unified-list">
    <MdPageHeader
      crumb="供应链业务"
      title="收货验收"
      :loading="loading"
      @refresh="loadData"
    />

    <!-- 消息：操作反馈统一走顶部 ElMessage 弹层 -->

    <section class="receiving-workspace">
      <div class="subnav-tabs receiving-status-tabs" role="tablist" aria-label="收货验收状态">
        <button
          v-for="tab in tabs"
          :id="`receiving-tab-${tab.key}`"
          :key="tab.key"
          type="button"
          role="tab"
          :aria-selected="activeTab === tab.key"
          :aria-controls="`receiving-panel-${tab.key}`"
          :class="{ active: activeTab === tab.key }"
          @click="switchTab(tab.key)"
        >
          <span>{{ tab.label }}</span>
          <span class="receiving-tab-count">{{ tab.count }}</span>
        </button>
      </div>

      <SpdFilterBar class="receiving-filters" @submit="searchOrders" @reset="resetReceivingSearch">
        <label><span>收货单号</span><input v-model="query.receivingNo" class="md-input" placeholder="收货 / 配送 / 随货单号" /></label>
        <label><span>采购订单</span><input v-model="query.purchaseOrderNo" class="md-input" placeholder="CG2026..." /></label>
        <label><span>供应商</span><input v-model="query.supplierName" class="md-input" placeholder="模糊查询供应商" /></label>
        <label><span>收货库房</span><input v-model="query.warehouseName" class="md-input" placeholder="库房名称" /></label>
        <label><span>创建日期从</span><input v-model="query.startDate" type="date" :max="query.endDate" class="md-input" /></label>
        <label><span>至</span><input v-model="query.endDate" type="date" :min="query.startDate" class="md-input" /></label>
        <label v-if="activeTab === 'completed'">
          <span>状态</span>
          <el-select v-model="query.status" popper-class="spd-select-popper">
            <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </label>
      </SpdFilterBar>

      <MdDataTableCard
        :id="`receiving-panel-${activeTab}`"
        class="receiving-list-card"
        :class="{ 'receiving-list-card--empty': !rows.length || listError }"
        role="tabpanel"
        :aria-labelledby="`receiving-tab-${activeTab}`"
        :aria-busy="loading"
      >
        <template #toolbar>
          <ProcurementControlPanel shelf />
          <SpdButton v-if="canCreate" label="新增收货" tone="primary" :disabled="optionsLoading" @click="openCreateModal">
            <template #icon><PackagePlus :size="18" /></template>
          </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="receivingListColSettingsAnchorRef"
            @click="receivingListCols.settingsOpen.value = !receivingListCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="receivingListCols.settingsOpen.value"
ref="receivingListColSettingsPopRef"
:class="{ 'is-align-right': receivingListColSettingsPop.align.value === 'right', 'is-align-up': receivingListColSettingsPop.vertical.value === 'up' }"
:style="receivingListColSettingsPop.popStyle.value"
:columns="receivingListCols.columns.value"
:visible-column-count="receivingListCols.visibleColumnCount.value"
@toggle="receivingListCols.setColumnVisible"
@move="receivingListCols.moveColumn"
@reset="receivingListCols.resetColumns()"
@confirm="receivingListCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div v-if="listError" class="receiving-list-empty" role="alert">
          <p>{{ listError }}</p>
          <SpdButton label="重试" tone="primary" @click="loadData" />
        </div>
        <div v-else-if="!rows.length" class="receiving-list-empty">
          <p v-if="loading" role="status">正在加载收货单…</p>
          <template v-else>
            <Package :size="34" aria-hidden="true" />
            <strong>{{ hasAppliedFilters ? '暂无符合条件的收货单' : activeTab === 'pending' ? '暂无待收货单' : '暂无已验收单' }}</strong>
            <SpdButton v-if="hasAppliedFilters" label="清除筛选" tone="neutral" @click="resetReceivingSearch" />
            <SpdButton v-else-if="activeTab === 'pending' && canCreate" label="新增收货" tone="primary" :disabled="optionsLoading" @click="openCreateModal">
              <template #icon><Plus :size="16" /></template>
            </SpdButton>
          </template>
        </div>
        <div v-else class="ulc-table-wrap">
          <el-table
            ref="receivingListTableRef"
            :data="rows"
            row-key="receivingNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightReceivingList.maxHeight"
            style="width: 100%"
            :empty-text="'暂无收货单'"
            @header-dragend="(width: number, oldWidth: number, column: any) => receivingListCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="receiptNo"
              v-if="isReceivingListColVisible('receiptNo')"
              label="收货单号"
              v-bind="receivingListColBinding('receiptNo')"
            >
              <template #header>
                <span class="ulc-th-text">收货单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.receivingNo }}<small v-if="row.deliveryNoteNo" style="display:block">配送 {{ row.deliveryNoteNo }} · 随货 {{ row.originalNoteNo }}</small><small v-if="Number(row.initialStock) === 1"> · 期初</small><small v-if="row.sourceSystem === 'MCP-UI'" style="display:block">MCP供货：{{ row.externalSupplyNo }}</small></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="purchaseOrder"
              v-if="isReceivingListColVisible('purchaseOrder')"
              label="采购订单"
              v-bind="receivingListColBinding('purchaseOrder')"
            >
              <template #header>
                <span class="ulc-th-text">采购订单</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.purchaseOrderNo || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="supplierName"
              v-if="isReceivingListColVisible('supplierName')"
              label="供应商"
              v-bind="receivingListColBinding('supplierName')"
            >
              <template #header>
                <span class="ulc-th-text">供应商</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.supplierName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="warehouseName"
              v-if="isReceivingListColVisible('warehouseName')"
              label="入库库房"
              v-bind="receivingListColBinding('warehouseName')"
            >
              <template #header>
                <span class="ulc-th-text">入库库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.warehouseName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="detailCount"
              v-if="isReceivingListColVisible('detailCount')"
              label="明细数"
              v-bind="receivingListColBinding('detailCount')"
            >
              <template #header>
                <span class="ulc-th-text">明细数</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.itemCount }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="receiptQty"
              v-if="isReceivingListColVisible('receiptQty')"
              label="收货数量"
              v-bind="receivingListColBinding('receiptQty')"
            >
              <template #header>
                <span class="ulc-th-text">收货数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.receiveQuantity }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="amount"
              v-if="isReceivingListColVisible('amount')"
              label="入库金额"
              v-bind="receivingListColBinding('amount')"
            >
              <template #header>
                <span class="ulc-th-text">入库金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">¥ {{ Number(row.receiveAmount).toFixed(2) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isReceivingListColVisible('status')"
              label="状态"
              v-bind="receivingListColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="statusTone(row.receivingStatus)" :label="statusLabel(row.receivingStatus)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="receiptTime"
              v-if="isReceivingListColVisible('receiptTime')"
              label="收货时间"
              v-bind="receivingListColBinding('receiptTime')"
            >
              <template #header>
                <span class="ulc-th-text">收货时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.receiveTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isReceivingListColVisible('createTime')"
              label="创建时间"
              v-bind="receivingListColBinding('createTime')"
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
              v-if="isReceivingListColVisible('updateTime')"
              label="修改时间"
              v-bind="receivingListColBinding('updateTime')"
            >
              <template #header>
                <span class="ulc-th-text">修改时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.updateTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isReceivingListColVisible('actions')"
              label="操作"
              v-bind="receivingListColBinding('actions')"
              :fixed="receivingListActionFixed"
              align="left"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button @click="openDetail(row)" class="ulc-action is-info" type="button"><Eye :size="15" /> 查看</button>
                <SpdButton v-if="canUpdate && row.receivingStatus === 'draft'" label="修改" tone="info" @click="openEditModal(row)">
                  <template #icon><Pencil :size="15" /></template>
                </SpdButton>
                <SpdButton v-if="canApprove && ['draft','accepted'].includes(row.receivingStatus)" :label="row.receivingStatus === 'accepted' ? '确认入库' : '审核入库'" tone="success"
                    :disabled="Boolean(actionLoadingNo)" :loading="actionLoadingNo === `${row.receivingNo}:approve`" @click="openAudit(row)">
                  <template #icon><CheckCircle2 :size="15" /></template>
                </SpdButton>
                <SpdButton v-if="canReject && row.receivingStatus === 'draft'" label="拒收" tone="danger"
                    :disabled="Boolean(actionLoadingNo)" :loading="actionLoadingNo === `${row.receivingNo}:reject`" @click="rejectReceiving(row)">
                  <template #icon><XCircle :size="15" /></template>
                </SpdButton>
              </div>
              </template>
            </el-table-column>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            v-if="totalItems > 0 && !listError"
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
    </section>

    <BaseModal :open="auditOpen" title="确认审核收货单？" width="480px"
      :close-on-overlay="!auditSubmitting" :show-close="!auditSubmitting" @close="auditOpen = false">
      <template #body>
        <div v-if="auditTarget" class="receiving-audit-content">
          <code>{{ auditTarget.receivingNo }}</code><strong v-if="Number(auditTarget.initialStock) === 1">期初库存</strong>
          <div class="receiving-audit-warning">
            <AlertTriangle :size="18" aria-hidden="true" />
            <div>
              <strong>审核后仅合格数量入库</strong>
              <p>若全部不合格，系统将自动整单拒收，该收货单不可再次提交。</p>
            </div>
          </div>
          <p>审核完成后，可在「收货验收 → 已验收」中查看结果。</p>
          <StatusMessage v-if="auditError" :message="auditError" tone="error" />
        </div>
      </template>
      <template #footer>
        <div class="receiving-audit-actions">
          <SpdButton label="取消" tone="neutral" :disabled="auditSubmitting" @click="auditOpen = false" />
          <SpdButton label="确认审核" tone="success" :loading="auditSubmitting" :disabled="auditSubmitting" @click="confirmAudit">
            <template #icon><Check :size="17" /></template>
          </SpdButton>
        </div>
      </template>
    </BaseModal>

    <BaseModal :open="rejectOpen" title="拒收收货单" width="480px"
      :loading="rejectSubmitting" :close-on-overlay="!rejectSubmitting" @close="rejectOpen = false">
      <template #body>
        <div v-if="rejectTarget" class="receiving-reject-body">
          <p>单据 <code>{{ rejectTarget.receivingNo }}</code> 将被整单拒收，请填写拒收原因。</p>
          <label class="receiving-reject-field">
            <span>拒收原因 <em>*</em></span>
            <textarea v-model="rejectReason" rows="4" placeholder="请填写拒收原因，将写入单据与审计日志" :disabled="rejectSubmitting" />
          </label>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="rejectSubmitting" @click="rejectOpen = false" />
        <SpdButton label="确认拒收" tone="danger" :loading="rejectSubmitting" :disabled="rejectSubmitting || !rejectReason.trim()" @click="confirmReject">
          <template #icon><XCircle :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <BaseModal :open="showCreateModal" :title="editingReceivingNo ? `修改 ${editingReceivingNo}` : '新增收货单'"
      width="1180px" body-flex :close-on-overlay="!supplierPickerOpen"
      @close="confirmCloseCreateModal">
      <template #body>
        <div class="receiving-create-body">
          <div class="receiving-form-grid receiving-entry-fields">
            <label v-if="!editingReceivingNo">
              <span>收货来源</span>
              <el-select aria-label="收货来源" v-model="form.sourceType" @change="switchSource">
                <el-option label="采购收货" value="purchase_order" />
                <el-option label="临时收货" value="temporary" />
              </el-select>
            </label>
            <label v-if="form.sourceType === 'purchase_order'" class="required">
              <span>采购订单</span>
              <el-select aria-label="采购订单" v-model="form.purchaseOrderNo" filterable remote :remote-method="lookupOrders"
                placeholder="搜索订单号或配送商" :disabled="!!editingReceivingNo" :loading="orderLoading"
                @change="loadOrderLines(form.purchaseOrderNo)" @visible-change="(open: boolean) => open && lookupOrders()">
                <el-option v-for="po in receivableOrders" :key="po.orderNo" :value="po.orderNo"
                  :label="po.orderNo + ' · ' + po.supplierName" />
              </el-select>
            </label>
            <label class="required">
              <span>收货类型</span>
              <el-select v-model="form.receivingType">
                <el-option label="正常收货" value="normal" />
                <el-option label="代理商直送" value="agent" />
              </el-select>
            </label>
            <label class="required">
              <span>备注或紧急凭证</span>
              <el-input v-model="form.remark" placeholder="紧急配送#发货凭证号" />
            </label>
            <label class="required">
              <span>期初库存</span>
              <el-select v-model="form.initialStock" aria-label="期初库存">
                <el-option label="否" :value="false" />
                <el-option label="是" :value="true" />
              </el-select>
            </label>
            <label class="required">
              <span>收货库房</span>
              <el-select aria-label="收货库房" v-model="form.warehouseCode" popper-class="spd-select-popper" placeholder="请选择收货库房" clearable filterable>
                <el-option v-for="warehouse in warehouses" :key="warehouse.warehouseCode" :label="warehouse.warehouseName" :value="warehouse.warehouseCode" />
              </el-select>
            </label>
            <label class="required supplier-field">
              <span>配送商</span>
              <el-select aria-label="配送商" :model-value="form.supplierId" popper-class="spd-select-popper" placeholder="输入供应商名称或编码"
                :no-data-text="supplierSearchError || '暂无供应商'" :disabled="form.sourceType === 'purchase_order'" :loading="supplierSearchLoading" filterable remote reserve-keyword clearable
                :remote-method="(keyword: string) => void searchSuppliers(keyword)"
                loading-text="正在查询…"
                @visible-change="onSupplierVisibleChange" @change="onSupplierChange">
                <el-option v-for="supplier in supplierSelectOptions" :key="supplier.supplierId"
                  :label="supplier.supplierCode ? `${supplier.supplierName}（${supplier.supplierCode}）` : supplier.supplierName"
                  :value="supplier.supplierId" />
              </el-select>
            </label>
            <label><span>原始随货单号</span><el-input v-model="form.originalNoteNo" maxlength="80" placeholder="按原单录入" /></label>
            <label><span>原始金额（元）</span><el-input v-model="form.originalNoteAmount" inputmode="decimal" placeholder="原单总额" /></label>
            <label><span>统一配送单号</span><el-input v-model="form.deliveryNoteNo" maxlength="80" placeholder="按配送单录入" /></label>
            <label><span>发货金额（元）</span><el-input v-model="form.shipmentAmount" inputmode="decimal" placeholder="含拒收部分" /></label>
            <label v-if="editingReceivingNo && form.purchaseOrderNo">
              <span>关联采购订单</span>
              <input :value="form.purchaseOrderNo" readonly />
            </label>
          </div>
          <div class="receiving-create-main">
          <div class="receiving-entry-toolbar">
            <SpdButton v-if="form.sourceType === 'temporary'" label="新增明细" tone="primary" @click="openSupplierPicker">
              <template #icon><Plus :size="16" /></template>
            </SpdButton>
            <SpdButton v-else-if="!editingReceivingNo" label="重新带入订单" :disabled="!form.purchaseOrderNo || orderLoading" @click="loadOrderLines(form.purchaseOrderNo)">
              <template #icon><Plus :size="16" /></template>
            </SpdButton>
            <SpdButton label="删除勾选" tone="danger" :disabled="!selectedItemIndexes.length" title="请先勾选明细" @click="deleteSelectedItems">
              <template #icon><Trash2 :size="16" /></template>
            </SpdButton>
            <DeliveryOcr v-if="canCreate && !editingReceivingNo && authStore.supports('delivery-ocr')" :items="form.items" :selected="selectedItemIndexes" @applied="syncQualifiedQuantity" />
            <SpdButton label="拆分批次" tone="neutral" variant="ghost"
              :disabled="selectedItemIndexes.length !== 1 || !(form.items[selectedItemIndexes[0]]?.qualifiedQuantity >= 2)"
              title="勾选一行，将一件合格品拆到新批次，再填写批号和数量" @click="splitLot" />
            <SpdButton label="复制细单" tone="neutral" variant="ghost" :disabled="!selectedItemIndexes.length" title="请先勾选明细" @click="copySelectedItems">
              <template #icon><CopyPlus :size="16" /></template>
            </SpdButton>
            <label v-if="form.sourceType === 'temporary'" class="barcode-field">
              <span>商品码扫描</span>
              <span class="receiving-scan-input">
                <ScanLine :size="15" aria-hidden="true" />
                <input v-model="scanCode" placeholder="扫描或录入商品码" @keyup.enter="scanProduct" />
              </span>
            </label>
          </div>

          <section class="receiving-detail-sheet">
            <div class="sheet-scroll">
              <table>
                <thead>
                  <tr>
                    <th class="check-col" scope="col">选择</th>
                    <th scope="col">商品编码</th>
                    <th scope="col">商品名称</th>
                    <th>生产批号</th>
                    <th>UDI</th>
                    <th>生产日期</th>
                    <th>失效日期</th>
                    <th class="num-col">收货数量</th>
                    <th class="num-col">合格数量</th>
                    <th class="num-col">不合格数量</th>
                    <th class="op-col">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(item, index) in form.items" :key="index">
                    <td><el-checkbox :model-value="selectedItemIndexes.includes(index)" :aria-label="`选择明细 ${index + 1}`" @change="(checked: boolean | string | number) => toggleItemCheck(index, checked)" /></td>
                    <td :class="{ 'text-muted': !item.productCode }">{{ item.productCode || '—' }}</td>
                    <td :class="{ 'text-muted': !item.productCode }">
                      {{ orderLines.get(item.purchaseOrderItemId || 0)?.name || getProductName(item.productCode) }}
                      <div v-if="orderLines.has(item.purchaseOrderItemId || 0)" class="text-muted">
                        待收 {{ orderLines.get(item.purchaseOrderItemId || 0)?.remaining }} · 起订 {{ orderLines.get(item.purchaseOrderItemId || 0)?.minimum }}
                        <span v-if="orderLines.get(item.purchaseOrderItemId || 0)?.high"> · 高值，请核对 UDI</span>
                      </div>
                    </td>
                    <td><input v-model.trim="item.productionBatchNo" :aria-label="`生产批号 ${index + 1}`" /></td>
                    <td><input v-model.trim="item.udiCode" :aria-label="`UDI ${index + 1}`" /></td>
                    <td><el-date-picker v-model="item.productionDate" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="生产日期" :aria-label="'生产日期 ' + (index + 1)" popper-class="spd-select-popper" /></td>
                    <td><el-date-picker v-model="item.expireDate" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="失效日期" :aria-label="'失效日期 ' + (index + 1)" popper-class="spd-select-popper" /></td>
                    <td class="num-cell"><input v-integer-quantity v-model.number="item.quantity" type="number" min="1" :aria-label="`收货数量 ${index + 1}`" @input="syncQualifiedQuantity(index)" /></td>
                    <td class="num-cell"><input :value="item.qualifiedQuantity" type="number" readonly :aria-label="`合格数量 ${index + 1}`" /></td>
                    <td class="num-cell"><input v-integer-quantity v-model.number="item.unqualifiedQuantity" type="number" min="0" :aria-label="`不合格数量 ${index + 1}`" @input="syncQualifiedQuantity(index)" /></td>
                    <td class="op-col">
                      <div class="row-op-group">
                        <button type="button" class="op-link danger" title="删除" @click="removeReceivingItem(index)">
                          <Trash2 :size="14" />
                          <span>删除</span>
                        </button>
                      </div>
                    </td>
                  </tr>
                  <tr v-if="!form.items.length">
                    <td colspan="11">
                      <div class="empty-detail">
                        <Package :size="22" aria-hidden="true" />
                        <strong>暂无收货明细</strong>
                        <p>{{ form.sourceType === 'purchase_order' ? '从关联采购订单选择可收货商品。' : '从配送商目录选择商品，或扫描商品码添加。' }}</p>
                        <SpdButton v-if="form.sourceType === 'temporary'" label="新增明细" tone="primary" variant="ghost" @click="openSupplierPicker">
                          <template #icon><Plus :size="15" /></template>
                        </SpdButton>
                      </div>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <SpdButton v-if="orderReadFailed" label="重试加载订单余量" @click="loadOrderLines(form.purchaseOrderNo, true)" />
            <StatusMessage v-if="!orderLoading && !orderReadFailed && orderLimitExceeded" message="同一采购行的累计实收数量不能超过待收数量" tone="error" />
            <StatusMessage v-if="quantityMismatch" message="请输入有效整数，合格数量与不合格数量之和必须等于收货数量" tone="error" />
          </section>
          </div>
        </div>
      </template>
      <template #footer>
        <div class="receiving-create-footer">
          <div class="receiving-footer-actions">
            <SpdButton label="取消" tone="neutral" @click="confirmCloseCreateModal" />
            <SpdButton v-if="!editingReceivingNo" label="保存并继续" tone="neutral" variant="ghost" :disabled="saveDisabled" @click="submitCreateAndContinue">
              <template #icon><Save :size="16" /></template>
            </SpdButton>
            <SpdButton label="保存" tone="success" :disabled="saveDisabled" :loading="submitting" @click="submitCreate">
              <template #icon><Save :size="16" /></template>
            </SpdButton>
          </div>
        </div>
      </template>
    </BaseModal>

    <BaseModal :open="showCreateModal && supplierPickerOpen" title="配送商商品目录"
      width="980px" body-flex @close="closeSupplierPicker">
      <template #body>
        <form class="receiving-picker-search" @submit.prevent="searchSupplierPicker">
          <label for="receiving-picker-keyword">商品检索</label>
          <input id="receiving-picker-keyword" v-model.trim="supplierPickerKeyword" class="md-input" placeholder="商品编码、名称或规格" />
          <SpdButton label="查询" type="submit" tone="primary" :loading="supplierPickerBusy" />
        </form>
        <StatusMessage v-if="supplierPickerError" :message="supplierPickerError" tone="error" />
        <div class="receiving-picker-table">
          <table class="master-table">
            <thead><tr>
              <th scope="col"><input type="checkbox" aria-label="全选本页商品"
                :checked="supplierPickerAll" :disabled="supplierPickerBusy || !supplierPickerAvailable.length"
                :indeterminate="!supplierPickerAll && supplierPickerAvailable.some(row => supplierPickerSelected.has(row.productCode))"
                @change="toggleSupplierPickerPage(($event.target as HTMLInputElement).checked)" /></th>
              <th scope="col">商品编码</th><th scope="col">商品名称</th><th scope="col">规格型号</th>
              <th scope="col">单位</th><th scope="col">目录采购价</th>
            </tr></thead>
            <tbody>
              <tr v-if="supplierPickerBusy"><td colspan="6">正在加载商品目录…</td></tr>
              <tr v-else-if="!supplierPickerRows.length && !supplierPickerError"><td colspan="6">暂无符合条件的商品</td></tr>
              <tr v-for="row in supplierPickerRows" :key="row.productCode">
                <td><input type="checkbox" :aria-label="`选择商品 ${row.productCode}`"
                  :checked="receivingHasProduct(row.productCode) || supplierPickerSelected.has(row.productCode)"
                  :disabled="receivingHasProduct(row.productCode)"
                  @change="toggleSupplierPickerProduct(row, ($event.target as HTMLInputElement).checked)" /></td>
                <td>{{ row.productCode }}</td><td>{{ row.productName }}</td><td>{{ row.specModel || '—' }}</td>
                <td>{{ row.unit || '—' }}</td><td>{{ row.purchasePrice == null ? '—' : '¥ ' + Number(row.purchasePrice).toFixed(6) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <MdPagination v-if="supplierPickerPage.total > 0" :page="supplierPickerPage.page" :size="supplierPickerPage.size"
          :total="supplierPickerPage.total" :total-pages="Math.ceil(supplierPickerPage.total / supplierPickerPage.size)"
          :loading="supplierPickerBusy" @update:page="loadSupplierPicker" @update:size="supplierPickerPage.size = $event; loadSupplierPicker()" />
      </template>
      <template #foot-hint>
        <span>已选 {{ supplierPickerSelected.size }} 项，支持跨页勾选</span>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="closeSupplierPicker" />
        <SpdButton label="加入收货明细" tone="primary"
          :disabled="!supplierPickerSelected.size || supplierPickerBusy || !!supplierPickerError" @click="addSupplierPickerProducts" />
      </template>
    </BaseModal>

    <BaseModal :open="!!detail" :title="detail?.order.receivingNo ?? ''"
      width="1180px" body-flex @close="detail = null">
      <template #body>
        <div v-if="detail" class="receiving-detail-body">
          <div class="receiving-detail-meta">
            <div class="receiving-detail-meta__item"><span>原始随货单号</span><strong>{{ detail.order.originalNoteNo || '未登记' }}</strong></div>
            <div class="receiving-detail-meta__item"><span>原始金额（元）</span><strong>{{ detail.order.originalNoteAmount ?? '—' }}</strong></div>
            <div class="receiving-detail-meta__item"><span>统一配送单号</span><strong>{{ detail.order.deliveryNoteNo || '未登记' }}</strong></div>
            <div class="receiving-detail-meta__item"><span>发货金额（元）</span><strong>{{ detail.order.shipmentAmount ?? '—' }}</strong></div>
            <div class="receiving-detail-meta__item"><span>实际入库金额（元）</span><strong>{{ detail.order.postedAmount == null ? '待审核' : Number(detail.order.postedAmount).toFixed(2) }}</strong></div>
            <div class="receiving-detail-meta__item"><span>期初库存</span><strong>{{ Number(detail.order.initialStock) === 1 ? '是' : '否' }}</strong></div>
            <div class="receiving-detail-meta__item">
              <span>供应商</span>
              <strong :title="detail.order.supplierName">{{ detail.order.supplierName }}</strong>
            </div>
            <div class="receiving-detail-meta__item">
              <span>入库库房</span>
              <strong :title="detail.order.warehouseName">{{ detail.order.warehouseName }}</strong>
            </div>
            <div class="receiving-detail-meta__item">
              <span>状态</span>
              <SpdStatusChip :tone="statusTone(detail.order.receivingStatus)" :label="statusLabel(detail.order.receivingStatus)" />
            </div>
            <div class="receiving-detail-meta__item">
              <span>收货时间</span>
              <strong>{{ detail.order.receiveTime || '-' }}</strong>
            </div>
            <div class="receiving-detail-meta__item">
              <span>创建时间</span>
              <strong>{{ detail.order.createTime || '-' }}</strong>
            </div>
            <div class="receiving-detail-meta__item">
              <span>修改时间</span>
              <strong>{{ detail.order.updateTime || '-' }}</strong>
            </div>
          </div>

          <div class="receiving-detail-toolbar">
            <label class="receiving-detail-search">
              <Search :size="16" aria-hidden="true" />
              <input v-model="detailQuery" placeholder="商品编码 / 名称 / 生产批号 / 系统批次" @keyup.enter="searchDetailItems" />
            </label>
            <SpdButton label="查询" tone="primary" :disabled="detailLoading" @click="searchDetailItems">
              <template #icon><Search :size="16" /></template>
            </SpdButton>
          </div>

          <div class="receiving-detail-table-wrap">
            <el-table
              :data="detail.items"
              border
              class="ulc-table is-sticky spd-modal-el-table receiving-detail-table"
              style="width: 100%"
              height="100%"
              :empty-text="detailLoading ? '正在加载明细…' : '暂无验收明细'"
              v-loading="detailLoading"
              element-loading-text="正在加载明细…"
            >
              <el-table-column type="index" label="序号" width="40" align="center" :index="(i: number) => (detail!.page - 1) * detail!.size + i + 1" />
              <el-table-column prop="productCode" label="商品编码" min-width="84" show-overflow-tooltip>
                <template #header><span class="ulc-th-text">商品编码</span></template>
              </el-table-column>
              <el-table-column prop="productName" label="商品名称" min-width="104" show-overflow-tooltip>
                <template #header><span class="ulc-th-text">商品名称</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.productName }}</span></template>
              </el-table-column>
              <el-table-column prop="specModel" label="规格型号" min-width="64" show-overflow-tooltip>
                <template #header><span class="ulc-th-text">规格型号</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.specModel || '-' }}</span></template>
              </el-table-column>
              <el-table-column prop="productionBatchNo" label="生产批号" min-width="64" show-overflow-tooltip>
                <template #header><span class="ulc-th-text">生产批号</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.productionBatchNo || '-' }}</span></template>
              </el-table-column>
              <el-table-column prop="udiCode" label="UDI" min-width="72" show-overflow-tooltip>
                <template #header><span class="ulc-th-text">UDI</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.udiCode || '-' }}</span></template>
              </el-table-column>
              <el-table-column prop="productionDate" label="生产日期" min-width="92" align="center">
                <template #header><span class="ulc-th-text">生产日期</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text receiving-detail-nowrap">{{ row.productionDate || '-' }}</span></template>
              </el-table-column>
              <el-table-column prop="expireDate" label="有效期" min-width="84" align="center">
                <template #header><span class="ulc-th-text">有效期</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text receiving-detail-nowrap">{{ row.expireDate || '-' }}</span></template>
              </el-table-column>
              <el-table-column prop="quantity" label="收货数量" min-width="84" align="right">
                <template #header><span class="ulc-th-text">收货数量</span></template>
                <template #default="{ row }"><span class="ulc-number receiving-detail-nowrap">{{ row.quantity }}</span></template>
              </el-table-column>
              <el-table-column prop="qualifiedQuantity" label="合格数量" min-width="84" align="right">
                <template #header><span class="ulc-th-text">合格数量</span></template>
                <template #default="{ row }"><span class="ulc-number receiving-detail-nowrap">{{ row.qualifiedQuantity }}</span></template>
              </el-table-column>
              <el-table-column prop="unqualifiedQuantity" label="不合格数量" min-width="96" align="right">
                <template #header><span class="ulc-th-text">不合格数量</span></template>
                <template #default="{ row }"><span class="ulc-number receiving-detail-nowrap" :class="{ 'receiving-detail-num--bad': Number(row.unqualifiedQuantity || 0) > 0 }">{{ row.unqualifiedQuantity }}</span></template>
              </el-table-column>
              <el-table-column prop="orderUnitPrice" label="原订单单价" min-width="112" align="right">
                <template #default="{ row }">{{ row.orderUnitPrice == null ? '—' : '¥ ' + Number(row.orderUnitPrice).toFixed(6) }}</template>
              </el-table-column>
              <el-table-column prop="batchUnitPrice" :label="detail.order.receivingStatus === 'approved' ? '验收入库单价' : '收货预览单价'" min-width="126" align="right">
                <template #default="{ row }"><span class="ulc-number receiving-detail-nowrap">{{ row.batchUnitPrice == null ? '—' : '¥ ' + Number(row.batchUnitPrice).toFixed(6) }}</span></template>
              </el-table-column>
              <el-table-column prop="ownershipType" label="批次货权来源" min-width="124">
                <template #default="{ row }">{{ batchOwnershipLabel(row.ownershipType) }}</template>
              </el-table-column>
              <el-table-column prop="settlementMode" label="结算节点" min-width="110">
                <template #default="{ row }">{{ settlementPointLabel(row.settlementMode) }}</template>
              </el-table-column>
              <el-table-column prop="amount" label="金额" min-width="84" align="right">
                <template #header><span class="ulc-th-text">金额</span></template>
                <template #default="{ row }"><span class="ulc-number receiving-detail-nowrap">¥ {{ Number(row.amount).toFixed(2) }}</span></template>
              </el-table-column>
              <el-table-column prop="systemBatchNo" label="系统批次" min-width="76" show-overflow-tooltip>
                <template #header><span class="ulc-th-text">系统批次</span></template>
                <template #default="{ row }"><span v-if="row.systemBatchNo" class="ulc-wrap-text">{{ row.systemBatchNo }}</span><span v-else class="receiving-detail-muted">待审核生成</span></template>
              </el-table-column>
            </el-table>
          </div>

          <MdPagination
            :page="detail.page"
            :total-pages="Math.max(1, Math.ceil(detail.total / Math.max(detailSize, 1)))"
            :total="detail.total"
            :size="detailSize"
            :loading="detailLoading"
            @update:page="changeDetailPage"
            @update:size="changeDetailPageSize"
          />
        </div>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="detail = null" />
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
.receiving-audit-content { display: grid; gap: 12px; }
.receiving-audit-content code { justify-self: start; padding: 5px 9px; border-radius: 5px; background: var(--spd-p-bg-muted); color: var(--spd-p-text-secondary); overflow-wrap: anywhere; }
.receiving-audit-content p { margin: 0; color: var(--spd-p-text-muted); line-height: 1.5; }
.receiving-audit-warning { display: flex; align-items: flex-start; gap: 10px; padding: 12px; border: 1px solid var(--spd-p-warning-border); border-radius: 8px; background: var(--spd-p-warning-bg); color: var(--spd-p-warning-strong); }
.receiving-audit-warning svg { flex-shrink: 0; }
.receiving-audit-warning p { margin-top: 4px; color: inherit; }
.receiving-audit-actions { display: flex; justify-content: flex-end; gap: 8px; }
.receiving-audit-actions :deep(.spd-btn) { min-width: 88px; }


.receiving-picker-search { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.receiving-picker-search input { flex: 1 1 190px; }
.receiving-picker-table { min-height: 0; overflow: auto; border: 1px solid var(--spd-p-border); border-radius: 6px; }
.receiving-picker-table table { width: 100%; min-width: 560px; }
.receiving-picker-table :is(td, th):first-child { text-align: center; width: 60px; }

.receiving-reject-body { display: grid; gap: 12px; }
.receiving-reject-body p { margin: 0; color: var(--spd-p-text-secondary); line-height: 1.5; }
.receiving-reject-body code { padding: 2px 6px; border-radius: 4px; background: var(--spd-p-bg-muted); color: var(--spd-p-text-strong); }
.receiving-reject-field { display: grid; gap: 6px; color: var(--spd-p-text-strong); font-size: var(--spd-font-size-sm); font-weight: 600; }
.receiving-reject-field em { color: var(--spd-p-danger-strong); font-style: normal; }
.receiving-reject-field textarea {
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

.receiving-page .receiving-workspace {
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}

.receiving-workspace .receiving-status-tabs {
  gap: 20px;
  padding-bottom: 0;
}

.receiving-workspace .receiving-status-tabs button {
  position: relative;
  min-height: 38px;
  padding: 0 3px;
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}

.receiving-workspace .receiving-status-tabs button.active {
  color: var(--spd-p-primary);
}

.receiving-status-tabs button.active::after {
  position: absolute;
  inset: auto 0 -1px;
  height: 2px;
  background: currentColor;
  content: '';
}

.receiving-page .receiving-workspace .receiving-list-card--empty {
  flex: 0 0 auto !important;
}

.receiving-list-card :deep(.md-table-toolbar) {
  padding: 10px 16px;
  border-bottom: 1px solid var(--spd-p-border-subtle);
}

.receiving-list-card :deep(.md-table-toolbar-main) {
  flex-wrap: wrap;
  width: 100%;
}

.receiving-filters :deep(.spd-filter-bar__fields) {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}

.receiving-list-empty p {
  color: var(--spd-p-text-muted);
}

.receiving-list-empty {
  min-height: clamp(240px, 34vh, 304px);
  display: grid;
  align-content: center;
  justify-items: center;
  gap: 12px;
  padding: 24px 16px;
  text-align: center;
}

.receiving-list-empty > svg {
  color: color-mix(in srgb, var(--spd-p-primary) 60%, var(--spd-p-bg));
}

.receiving-list-empty p,
.receiving-create-body .empty-detail p {
  margin: 0;
  max-width: 42ch;
  font-size: var(--spd-font-size-sm);
  line-height: 1.6;
}

.receiving-list-empty > div {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  align-items: center;
  gap: 12px;
}

.receiving-list-empty-link {
  padding: 4px;
  border: 0;
  background: transparent;
  color: var(--spd-p-primary);
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.receiving-list-empty-link:hover {
  text-decoration: underline;
}

.receiving-create-body {
  display: grid;
  gap: 10px;
  padding: 14px 18px 12px;
  overflow: auto;
}

.receiving-create-main {
  display: grid;
  gap: 10px;
  min-width: 0;
}

.receiving-create-body .receiving-form-grid label > span {
  color: var(--spd-p-text-strong);
  font-weight: 600;
}

.receiving-form-grid label.required > span::before {
  content: none;
}

.receiving-form-grid label.required > span::after {
  content: ' *';
  color: var(--spd-p-danger-strong);
}

.receiving-create-body .receiving-form-grid {
  --spd-p-field-height: 34px;
}

.receiving-create-body .receiving-form-grid .required input:not(.el-select__input):not(:focus) {
  border-color: var(--spd-p-field-border);
}

.receiving-create-body .receiving-form-grid .required :deep(.el-select__wrapper:not(.is-focused)) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset !important;
}

.receiving-create-body :is(.receiving-entry-toolbar, .receiving-footer-actions) :deep(.spd-btn) {
  min-height: 34px;
}

.receiving-create-body .receiving-entry-fields { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.receiving-create-body .sheet-scroll td > input {
  width: 100%;
  min-width: 0;
  box-sizing: border-box;
  min-height: 32px;
  padding-inline: 4px;
  border: 1px solid var(--spd-p-field-border);
  border-radius: 4px;
  background: var(--spd-p-field-bg);
  color: var(--spd-p-field-text);
  font: inherit;
}
.receiving-create-body .sheet-scroll td > input[type='date'] { min-width: 118px; }
.receiving-create-body .sheet-scroll td > input[type='number'] { min-width: 55px; text-align: end; }
.receiving-create-body .sheet-scroll td > input:focus { outline: 2px solid var(--spd-p-primary); outline-offset: -1px; }

.receiving-entry-toolbar {
  --spd-p-field-height: 34px;
}

.receiving-create-body .barcode-field {
  grid-template-columns: auto minmax(0, 240px);
  min-width: min(100%, 320px);
}

.receiving-scan-input {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  height: var(--spd-p-field-height, 34px);
  padding: 0 10px;
  border: 1px solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius, 6px);
  background: var(--spd-p-field-bg);
}

.receiving-scan-input:focus-within {
  border-color: var(--spd-p-primary);
  box-shadow: var(--spd-p-shadow-1);
}

.receiving-scan-input svg {
  flex: none;
  color: var(--spd-p-text-muted);
  pointer-events: none;
}

.receiving-create-body .receiving-scan-input input {
  flex: 1;
  min-width: 0;
  height: auto !important;
  min-height: 0 !important;
  max-height: none !important;
  padding: 0 !important;
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  outline: none !important;
}

.receiving-create-body .receiving-detail-sheet {
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
}

.receiving-create-body .sheet-scroll table {
  width: 100%;
  min-width: 0;
  table-layout: auto;
}

.receiving-create-body .sheet-scroll :is(th, td) {
  height: 38px;
  padding-inline: 6px;
}

.receiving-create-body .sheet-scroll td {
  overflow-wrap: anywhere;
  white-space: normal;
}

.receiving-create-body .sheet-scroll td .el-date-picker {
  width: 100% !important;
  min-width: 0 !important;
}

.receiving-create-body .sheet-scroll td .el-date-picker .el-input__wrapper {
  min-height: 32px;
}

.receiving-create-body .sheet-scroll td .el-checkbox {
  display: flex;
  justify-content: center;
}

.receiving-page .ulc-actions {
  justify-content: flex-start;
}

.receiving-page .ulc-action {
  padding: 0 10px;
}

.receiving-create-body .sheet-scroll .check-col {
  width: 54px;
}

.receiving-create-body .sheet-scroll .op-col {
  width: 102px;
}

.receiving-item-check {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
}

.receiving-create-body .empty-detail {
  min-height: 142px;
  display: grid;
  justify-items: center;
  align-content: center;
  gap: 7px;
  color: var(--spd-p-text-muted);
}

.receiving-create-body .empty-detail strong {
  color: var(--spd-p-text-strong);
}

.receiving-create-body .empty-detail p {
  max-width: none;
}

.receiving-create-footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  width: 100%;
}

.receiving-total {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.receiving-footer-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-inline-start: auto;
}

.receiving-total > span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 24px;
  padding: 1px 9px;
  border: 1px solid var(--spd-p-border);
  border-radius: 999px;
  background: var(--spd-p-bg-subtle);
  font-size: var(--spd-font-size-sm);
}

.receiving-total > span:nth-child(2) strong {
  color: var(--spd-p-success-text);
}

.receiving-total > span:nth-child(3) strong {
  color: var(--spd-p-danger-strong);
}

@media (max-width: 1000px) {
  .receiving-filters :deep(.spd-filter-bar__fields) { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

@media (max-width: 720px) {
  .receiving-create-body .receiving-form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .receiving-create-body .barcode-field { margin-inline-start: 0; grid-template-columns: auto minmax(0, 1fr); }
}

@media (max-width: 460px) {
  .receiving-filters :deep(.spd-filter-bar__fields) { grid-template-columns: minmax(0, 1fr); }
  .receiving-create-body .receiving-form-grid { grid-template-columns: minmax(0, 1fr); }
  .receiving-create-body .receiving-footer-actions { flex-wrap: wrap; }
}

/* ============================================================
 * 【新增收货弹窗 · 明细列表】标准 el-table 适配
 * ------------------------------------------------------------
 * 改造前：自绘 <table class="spd-modal-table">，
 *   被全局 styles/supply-chain/receiving-acceptance.css 强制
 *   `min-width: 1320px` + `table-layout: fixed`，
 *   列宽与内容不匹配时整表被撑到 1320px，弹窗内出现横向滚动条、
 *   文字被截断 —— 用户报的「列表样式乱 / 数据乱」。
 *
 * 改造后：标准 <el-table class="ulc-table is-sticky spd-modal-el-table">。
 *   下面这些规则只做**本页内的适配**，不重新定义表格观感：
 *   观感（浅灰表头 / 纯白行 / Hover 高亮）由全局
 *   styles/components/spd-modal-template.css 的
 *   `.base-modal .spd-modal-el-table` 提供，本页不重复画。
 * ============================================================ */

/* 明细区不再需要自绘表格的强制最小宽度：
   el-table 自身按 min-width 分配列宽，容器多宽就铺多宽，
   不会再出现 1320px 的横向滚动条。 */
.receiving-detail-sheet .sheet-scroll {
  overflow: auto;
  /* el-table 宿主不加边框，避免与表格自身的行分隔线叠成「双层边框」 */
  border: 0;
  background: var(--spd-p-bg);
}

/* el-table 外层容器：去掉任何额外描边 / 阴影，
   只有表格自身的分隔线（单一来源，避免框套框）。 */
.receiving-detail-sheet .sheet-scroll .el-table {
  border: 0;
  box-shadow: none;
  background: var(--spd-p-bg);
}

/* 单元格内的多行合并内容（.cell-stack）宽度自适应，
   避免长商品名把列撑破（列宽由 min-width 控制，
   内容溢出时统一走 show-overflow-tooltip）。 */
.receiving-detail-sheet .cell-stack {
  min-width: 0;
  max-width: 100%;
}

/* 数字列：右对齐 + 等宽数字，便于纵向比对 */
.receiving-detail-sheet .cell-stack--num {
  align-items: flex-end;
  text-align: right;
}

/* 行内多选框：与弹窗内其它勾选框同尺寸，不撑高行 */
.receiving-detail-sheet .el-checkbox,
.receiving-detail-sheet input[type='checkbox'] {
  width: 14px;
  height: 14px;
  min-width: 14px;
  max-width: 14px;
  margin: 0;
  cursor: pointer;
}

/* 空态：占满整行、居中 */
.receiving-detail-sheet .empty-detail {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 32px 16px;
}

/* 行内操作按钮：编辑 / 删除（与旧自绘表格同一套语义样式） */
.receiving-detail-sheet .row-op-group {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
}

.receiving-detail-sheet .op-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  min-height: 24px;
  padding: 0 6px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--spd-p-primary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.receiving-detail-sheet .op-link:hover {
  background: color-mix(in srgb, var(--spd-p-primary) 12%, transparent);
}

.receiving-detail-sheet .op-link.danger {
  color: var(--spd-p-danger-strong);
}

.receiving-detail-sheet .op-link.danger:hover {
  background: color-mix(in srgb, var(--spd-p-danger-strong) 12%, transparent);
}

.receiving-detail-sheet .text-muted {
  color: var(--spd-p-text-muted);
}

/* 收货库房选择浮层使用全站弹窗层级。 */
:global(body > .el-select-dropdown.spd-select-popper),
:global(body > .el-popper.spd-select-popper) {
  z-index: var(--spd-popper-z, 100200) !important;
}

/* ============================================================
 * 弹窗内容层（查看详情 BaseModal）
 * ------------------------------------------------------------
 * 弹窗外壳（遮罩 / 头部 / 底部操作条）由 BaseModal 提供，
 * 这里只保留本页自有内容元素的排版规则。
 * ============================================================ */
.receiving-detail-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  height: 100%;
}

/* 摘要信息条：紧凑两行（标签在上、值在下），无外边框、靠下边距与工具条分隔 */
.receiving-detail-meta {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 8px 16px;
  flex: none;
}

.receiving-detail-meta__item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.receiving-detail-meta__item > span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  line-height: 1.4;
}

.receiving-detail-meta__item > strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.receiving-detail-body .receiving-detail-toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  flex: none;
}

.receiving-detail-search {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1 1 320px;
  min-width: 0;
  min-height: var(--spd-p-field-height);
  padding: 0 10px;
  border: 1px solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius, 6px);
  background: var(--spd-p-field-bg);
  color: var(--spd-p-text-muted);
}

/* 内层输入框不画边框（全局 spd-input.css 的通用 input 规则特指度极高，
   不带 !important 会压过上面的 border: 0，与外层 .receiving-detail-search
   的边框叠成「框中框」；与新增弹窗扫描框同款写法，只保留外层一圈）。 */
.receiving-detail-search input {
  width: 100%;
  min-width: 0;
  height: auto !important;
  min-height: 0 !important;
  max-height: none !important;
  border: 0 !important;
  border-radius: 0 !important;
  outline: 0 !important;
  padding: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  color: var(--spd-p-field-text);
  font: inherit;
}

.receiving-detail-search:focus-within {
  border-color: var(--spd-p-primary);
  outline: 2px solid color-mix(in srgb, var(--spd-p-primary) 12%, transparent);
}

.receiving-detail-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  overflow: auto;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
  background: var(--spd-p-bg);
}

.receiving-detail-table-wrap :deep(.el-table) {
  border: 0;
  box-shadow: none;
}

.receiving-detail-table-wrap :deep(.el-table__empty-text) {
  color: var(--spd-p-text-muted);
}

.receiving-detail-num--bad {
  color: var(--spd-p-danger-strong);
  font-weight: 600;
}

.receiving-detail-muted {
  color: var(--spd-p-text-muted);
}

.receiving-detail-nowrap {
  white-space: nowrap;
  overflow-wrap: normal;
}

.receiving-detail-table-wrap :deep(.receiving-detail-table th.el-table__cell .cell) {
  white-space: nowrap;
}

.receiving-detail-table-wrap :deep(.receiving-detail-table td.el-table__cell .cell) {
  min-width: 0;
}

@media (max-width: 900px) {
  .receiving-detail-meta { grid-template-columns: repeat(3, minmax(0, 1fr)); }
}

@media (max-width: 560px) {
  .receiving-detail-meta { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
