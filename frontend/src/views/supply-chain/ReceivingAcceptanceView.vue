<script setup lang="ts">
import { computed, onMounted, reactive, ref, Teleport, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import {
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
  fetchReceivingSupplierProducts,
  updateReceivingAction,
  type ReceivingOptionRow,
  type ReceivingOrderRow,
  type SupplierOption
} from '../../api/receivingOrders'
import StatusMessage from '../../components/common/StatusMessage.vue'
import type { SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import { useAuthStore } from '../../stores/auth'
import { fetchFieldOptions, type FieldOption } from '../../api/fieldOptions'
import { useReceivingOrderCreateActions } from '../../composables/useReceivingOrderCreateActions'
import { useReceivingOrderDetail } from '../../composables/useReceivingOrderDetail'
import { useReceivingOrderForm } from '../../composables/useReceivingOrderForm'
import { useReceivingOrderPagination } from '../../composables/useReceivingOrderPagination'
import { formatStatusText } from '../../utils/chineseDisplay'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'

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

const itemDialogVisible = ref(false)
const itemDialogMode = ref<'create' | 'edit' | 'copy'>('create')
const editingItemIndex = ref<number | null>(null)
const itemDraft = reactive<ItemDraft>(createEmptyItemDraft())
const itemDialogError = ref('')

function getProductName(code: string) {
  if (!code) return '-'
  const product = products.value.find((item) => item.productCode === code)
  return product?.productName || code
}

function openEditItemDialog(index: number) {
  const source = form.items[index]
  if (!source) return
  itemDialogMode.value = 'edit'
  editingItemIndex.value = index
  Object.assign(itemDraft, {
    productCode: source.productCode || '',
    purchaseOrderItemId: source.purchaseOrderItemId,
    productionBatchNo: source.productionBatchNo || '',
    udiCode: source.udiCode || '',
    productionDate: source.productionDate || '',
    expireDate: source.expireDate || '',
    quantity: Number(source.quantity || 0),
    qualifiedQuantity: Number(source.qualifiedQuantity || 0),
    unqualifiedQuantity: Number(source.unqualifiedQuantity || 0)
  })
  itemDialogError.value = ''
  itemDialogVisible.value = true
}

function openCopyItemDialog(index: number) {
  const source = form.items[index]
  if (!source) return
  itemDialogMode.value = 'copy'
  editingItemIndex.value = null
  Object.assign(itemDraft, {
    productCode: source.productCode || '',
    purchaseOrderItemId: source.purchaseOrderItemId,
    productionBatchNo: '',
    udiCode: '',
    productionDate: '',
    expireDate: '',
    quantity: Number(source.quantity || 0) || 1,
    qualifiedQuantity: Number(source.qualifiedQuantity || 0) || 1,
    unqualifiedQuantity: 0
  })
  itemDialogError.value = ''
  itemDialogVisible.value = true
}

function closeItemDialog() {
  itemDialogVisible.value = false
  itemDialogError.value = ''
  editingItemIndex.value = null
}

function saveItemDialog() {
  if (!itemDraft.productCode) {
    itemDialogError.value = '请选择商品'
    return
  }
  const quantity = Number(itemDraft.quantity || 0)
  const qualifiedQuantity = Number(itemDraft.qualifiedQuantity || 0)
  const unqualifiedQuantity = Number(itemDraft.unqualifiedQuantity || 0)
  if (quantity <= 0) {
    itemDialogError.value = '收货数量必须大于 0'
    return
  }
  if (qualifiedQuantity + unqualifiedQuantity !== quantity) {
    itemDialogError.value = '合格数量 + 不合格数量 必须等于收货数量'
    return
  }
  const next: ItemDraft = {
    productCode: itemDraft.productCode,
    purchaseOrderItemId: itemDraft.purchaseOrderItemId,
    productionBatchNo: itemDraft.productionBatchNo.trim(),
    udiCode: itemDraft.udiCode.trim(),
    productionDate: itemDraft.productionDate,
    expireDate: itemDraft.expireDate,
    quantity,
    qualifiedQuantity,
    unqualifiedQuantity
  }
  if (itemDialogMode.value === 'edit' && editingItemIndex.value !== null) {
    form.items.splice(editingItemIndex.value, 1, next)
  } else {
    form.items.push(next)
  }
  closeItemDialog()
}

const rows = ref<ReceivingOrderRow[]>([])
const purchaseOrders = ref<ReceivingOptionRow[]>([])
const warehouses = ref<ReceivingOptionRow[]>([])
const products = ref<ReceivingOptionRow[]>([])
const suppliers = ref<SupplierOption[]>([])
const summary = ref<Record<string, number>>({})
const receivingTypeOptions = ref<FieldOption[]>([
  { optionId: -1, fieldKey: 'receiving_type', fieldLabel: '收货类型', optionLabel: '正常收货', optionValue: 'normal', sortOrder: 1, status: 1 },
  { optionId: -2, fieldKey: 'receiving_type', fieldLabel: '收货类型', optionLabel: '代理商直送', optionValue: 'agent', sortOrder: 2, status: 1 }
])
const authStore = useAuthStore()
const optionsLoaded = ref(false)
const optionsLoading = ref(false)
const selectedItemIndexes = ref<number[]>([])
const scanCode = ref('')
const canCreate = computed(() => authStore.hasPermission('receiving-order:create'))
const canUpdate = computed(() => authStore.hasPermission('receiving-order:update'))
const canApprove = computed(() => authStore.hasPermission('receiving-order:approve'))
const canReject = computed(() => authStore.hasPermission('receiving-order:reject'))
const quantityMismatch = computed(() => form.items.some((item) =>
  Number(item.qualifiedQuantity || 0) + Number(item.unqualifiedQuantity || 0) !== Number(item.quantity || 0)
))

async function loadReceivingTypeOptions() {
  try {
    const options = await fetchFieldOptions('receiving_type')
    receivingTypeOptions.value = options.filter((item) => item.status === 1 && ['normal', 'agent'].includes(item.optionValue))
  } catch {
    receivingTypeOptions.value = [
      { optionId: -1, fieldKey: 'receiving_type', fieldLabel: '收货类型', optionLabel: '正常收货', optionValue: 'normal', sortOrder: 1, status: 1 },
      { optionId: -2, fieldKey: 'receiving_type', fieldLabel: '收货类型', optionLabel: '代理商直送', optionValue: 'agent', sortOrder: 2, status: 1 }
    ]
  }
}
const loading = ref(true)
const listError = ref('')
const hasAppliedFilters = ref(false)
let listRequestId = 0
const message = ref('')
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
  status: ''
})
function resetReceivingSearch() {
  Object.assign(query, { receivingNo: '', purchaseOrderNo: '', supplierName: '', status: '' })
  void searchOrders()
}

const {
  form,
  supplierSearchQuery,
  showSupplierDropdown,
  filteredSuppliers,
  createTotals,
  currentCreateTime,
  selectSupplier,
  clearSupplier,
  resetForm,
  openCreateModal: openCreateForm,
  closeCreateModal,
  closeSupplierDropdown,
  addItem,
  removeItem,
  syncQualifiedQuantity,
  syncUnqualifiedQuantity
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

const { submitting, fillFromPurchaseOrder, submitCreate, submitCreateAndContinue, openEditModal: openEditForm } =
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
const scopeLabel = computed(() => activeTab.value === 'pending' ? '待验收（草稿）' : '已验收 · 已拒收')
const listOrderLabel = computed(() => activeTab.value === 'completed' && !appliedStatus.value
  ? '按处理时间倒序'
  : '按创建时间倒序')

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
    const [optionData] = await Promise.all([fetchReceivingOptions(), loadReceivingTypeOptions()])
    purchaseOrders.value = optionData.purchaseOrders
    warehouses.value = optionData.warehouses
    products.value = optionData.products
    suppliers.value = optionData.suppliers
    optionsLoaded.value = true
  } finally {
    optionsLoading.value = false
  }
}

async function openCreateModal() {
  await ensureOptions()
  selectedItemIndexes.value = []
  openCreateForm()
}

async function openEditModal(row: ReceivingOrderRow) {
  await ensureOptions()
  selectedItemIndexes.value = []
  await openEditForm(row)
}

function changeSourceType() {
  form.items.forEach(item => { item.purchaseOrderItemId = undefined })
  form.purchaseOrderNo = ''
  clearSupplier()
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

function copySelectedItems() {
  const firstIndex = selectedItemIndexes.value[0]
  if (typeof firstIndex !== 'number') return
  openCopyItemDialog(firstIndex)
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
  itemDialogMode.value = 'create'
  editingItemIndex.value = null
  Object.assign(itemDraft, createEmptyItemDraft(), { productCode: code })
  itemDialogError.value = ''
  itemDialogVisible.value = true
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

async function runAction(row: ReceivingOrderRow, action: string) {
  actionLoadingNo.value = `${row.receivingNo}:${action}`
  notify.success('')
  try {
    const opinion = action === 'reject'
      ? (await ElMessageBox.prompt('请填写拒收原因', `拒收 ${row.receivingNo}`, { inputPattern: /\S+/, inputErrorMessage: '拒收原因不能为空', confirmButtonText: '确认拒收', cancelButtonText: '取消' })).value
      : (await ElMessageBox.confirm('审核后仅合格数量入库；若全部不合格，系统将自动整单拒收。', `审核 ${row.receivingNo}`, { confirmButtonText: '确认审核', cancelButtonText: '取消', type: 'warning' }), '验收通过')
    const result = await updateReceivingAction(row.receivingNo, action, opinion)
    message.value =
      result.status === 'approved'
        ? `${row.receivingNo} 已审核入库，系统批次和库存余额已生成`
        : `${row.receivingNo} 已拒收`
    await loadData()
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    message.value = error instanceof Error ? error.message : `${row.receivingNo} 操作失败`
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
        <label><span>收货单号</span><input v-model="query.receivingNo" class="md-input" placeholder="RK2026..." /></label>
        <label><span>采购订单</span><input v-model="query.purchaseOrderNo" class="md-input" placeholder="CG2026..." /></label>
        <label><span>供应商</span><input v-model="query.supplierName" class="md-input" placeholder="模糊查询供应商" /></label>
        <label v-if="activeTab === 'completed'">
          <span>状态</span>
          <el-select v-model="query.status" popper-class="spd-select-popper">
            <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </label>
        <label v-else><span>当前范围</span><input class="md-input" :value="scopeLabel" readonly /></label>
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
          <div class="receiving-list-summary">
            <strong>收货单列表</strong>
            <span class="md-chip primary">共 {{ totalItems }} 条</span>
            <small>{{ scopeLabel }} · {{ listOrderLabel }}</small>
          </div>
          <SpdButton v-if="canCreate" label="新增收货" tone="primary" :disabled="optionsLoading" @click="openCreateModal">
            <template #icon><PackagePlus :size="18" /></template>
          </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" ref="receivingListColSettingsAnchorRef"
           
           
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
            <template v-else-if="activeTab === 'pending'">
              <p>{{ canCreate ? '新增收货后可在这里继续验收。' : '' }}已处理的单据可在「已验收」中查看。</p>
              <div>
                <SpdButton v-if="canCreate" label="立即新增收货" tone="primary" :disabled="optionsLoading" @click="openCreateModal">
                  <template #icon><Plus :size="16" /></template>
                </SpdButton>
                <button class="receiving-list-empty-link" type="button" @click="switchTab('completed')">查看已验收 {{ summary.completedCount ?? 0 }} 条 <span aria-hidden="true">→</span></button>
              </div>
            </template>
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
                <span class="ulc-wrap-text">{{ row.receivingNo }}<small v-if="row.sourceSystem === 'MCP-UI'" style="display:block">MCP供货：{{ row.externalSupplyNo }}</small></span>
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
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button @click="openDetail(row)" class="ulc-action" type="button"><Eye :size="15" /> 查看</button>
                <button v-if="canUpdate && row.receivingStatus === 'draft'" @click="openEditModal(row)" class="ulc-action" type="button"><Pencil :size="15" />
                    修改</button>
                <button v-if="canApprove && row.receivingStatus === 'draft'"
                    :disabled="Boolean(actionLoadingNo)"
                    @click="runAction(row, 'approve')" class="ulc-action" type="button"><CheckCircle2 :size="15" />
                    {{ actionLoadingNo === `${row.receivingNo}:approve` ? '处理中' : '审核入库' }}</button>
                <button v-if="canReject && row.receivingStatus === 'draft'"
                    :disabled="Boolean(actionLoadingNo)"
                    @click="runAction(row, 'reject')" class="ulc-action" type="button"><XCircle :size="15" />
                    {{ actionLoadingNo === `${row.receivingNo}:reject` ? '处理中' : '拒收' }}</button>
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

    <Teleport to="body">
    <div v-if="showCreateModal" class="modal-mask receiving-modal-mask" :inert="supplierPickerOpen" @click.self="confirmCloseCreateModal">
      <section class="supplier-modal purchase-modal receiving-create-modal" role="dialog" aria-modal="true" aria-labelledby="receiving-create-title" @keydown.esc="confirmCloseCreateModal">
        <div class="receiving-create-titlebar">
          <div class="receiving-create-heading"><small><Package :size="14" aria-hidden="true" /> 收货验收</small><strong id="receiving-create-title">{{ editingReceivingNo ? `修改 ${editingReceivingNo}` : '新增收货单' }}</strong></div>
          <SpdButton icon-only variant="ghost" tone="neutral" type="button" aria-label="关闭" @click="confirmCloseCreateModal">
            <template #icon><X :size="18" /></template>
          </SpdButton>
        </div>

        <div class="receiving-create-body">
          <div class="receiving-form-grid" :class="{ 'receiving-form-grid--temporary': form.sourceType === 'temporary' }">
            <label class="required">
              <span>收货来源</span>
              <el-select v-model="form.sourceType" popper-class="spd-select-popper" @change="changeSourceType">
                <el-option label="采购订单收货" value="purchase_order" />
                <el-option label="临时收货" value="temporary" />
              </el-select>
            </label>
            <label class="required">
              <span>收货库房</span>
              <el-select v-model="form.warehouseCode" popper-class="spd-select-popper" placeholder="请选择收货库房">
                <el-option label="" value="" />
                <el-option v-for="warehouse in warehouses" :key="warehouse.warehouseCode" :label="warehouse.warehouseName" :value="warehouse.warehouseCode" />
              </el-select>
            </label>
            <label class="required supplier-field">
              <span>配送商</span>
              <div class="supplier-select-wrapper">
                <input v-model="supplierSearchQuery" :disabled="form.sourceType === 'purchase_order'" placeholder="输入供应商名称搜索" @focus="showSupplierDropdown = true" @blur="closeSupplierDropdown()" />
                <button v-if="form.supplierName" type="button" class="supplier-clear" @click="clearSupplier">&times;</button>
                <ul v-if="showSupplierDropdown && filteredSuppliers.length" class="supplier-dropdown">
                  <li v-for="s in filteredSuppliers" :key="s.supplierName"
                    :class="{ active: s.supplierName === form.supplierName }"
                    @mousedown.prevent="selectSupplier(s.supplierName)">
                    {{ s.supplierName }}
                  </li>
                </ul>
              </div>
            </label>
            <label v-if="form.sourceType === 'purchase_order'" class="receiving-order-field">
              <span>采购订单</span>
              <el-select v-model="form.purchaseOrderNo" popper-class="spd-select-popper" data-testid="receiving-purchase-order" placeholder="请选择采购订单" @change="fillFromPurchaseOrder">
                <el-option label="" value="" />
                <el-option
                  v-for="order in purchaseOrders"
                  :key="order.orderNo"
                  :label="`${order.orderNo} · ${order.supplierName}`"
                  :value="order.orderNo"
                />
              </el-select>
            </label>
            <label class="receiving-type-field">
              <span>收货类型</span>
              <el-select v-model="form.receivingType" popper-class="spd-select-popper" placeholder="请选择收货类型">
                <el-option label="" value="" />
                <el-option v-for="option in receivingTypeOptions" :key="option.optionId" :label="option.optionLabel" :value="option.optionValue" />
              </el-select>
            </label>
            <label class="receiving-remark-field">
              <span>备注</span>
              <input v-model="form.remark" placeholder="填写本次收货备注" />
            </label>
          </div>

          <div class="receiving-entry-toolbar">
            <SpdButton label="新增明细" tone="primary" @click="openSupplierPicker">
              <template #icon><Plus :size="16" /></template>
            </SpdButton>
            <SpdButton label="删除勾选" tone="danger" :disabled="!selectedItemIndexes.length" title="请先勾选明细" @click="deleteSelectedItems">
              <template #icon><Trash2 :size="16" /></template>
            </SpdButton>
            <SpdButton label="复制细单" tone="neutral" variant="ghost" :disabled="!selectedItemIndexes.length" title="请先勾选明细" @click="copySelectedItems">
              <template #icon><CopyPlus :size="16" /></template>
            </SpdButton>
            <label class="barcode-field">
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
                    <td><label class="receiving-item-check">
                      <input v-model="selectedItemIndexes" type="checkbox" :value="index" :aria-label="`选择明细 ${index + 1}`" />
                    </label></td>
                    <td :class="{ 'text-muted': !item.productCode }">{{ item.productCode || '—' }}</td>
                    <td :class="{ 'text-muted': !item.productCode }">{{ getProductName(item.productCode) }}</td>
                    <td :class="{ 'text-muted': !item.productionBatchNo }">{{ item.productionBatchNo || '-' }}</td>
                    <td :class="{ 'text-muted': !item.udiCode }">{{ item.udiCode || '-' }}</td>
                    <td :class="{ 'text-muted': !item.productionDate }">{{ item.productionDate || '-' }}</td>
                    <td :class="{ 'text-muted': !item.expireDate }">{{ item.expireDate || '-' }}</td>
                    <td class="num-cell">{{ Number(item.quantity || 0).toString() }}</td>
                    <td class="num-cell">{{ Number(item.qualifiedQuantity || 0).toString() }}</td>
                    <td class="num-cell">{{ Number(item.unqualifiedQuantity || 0).toString() }}</td>
                    <td class="op-col">
                      <div class="row-op-group">
                        <button type="button" class="op-link" title="编辑明细" @click="openEditItemDialog(index)">
                          <Pencil :size="14" />
                          <span>编辑</span>
                        </button>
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
                        <p>{{ form.sourceType === 'purchase_order' ? '选择采购订单可自动带入明细。' : '从配送商目录选择商品，或扫描商品码添加。' }}</p>
                        <SpdButton label="新增明细" tone="primary" variant="ghost" @click="openSupplierPicker">
                          <template #icon><Plus :size="15" /></template>
                        </SpdButton>
                      </div>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <StatusMessage v-if="quantityMismatch" message="每条明细的合格数量与不合格数量之和必须等于收货数量" tone="error" />
          </section>
        </div>

        <div class="receiving-create-footer">
          <div class="receiving-total">
            <span>总数量 <strong>{{ createTotals.quantity }}</strong></span>
            <span>合格 <strong>{{ createTotals.qualifiedQuantity }}</strong></span>
            <span>不合格 <strong>{{ createTotals.unqualifiedQuantity }}</strong></span>
          </div>
          <div class="receiving-footer-actions">
            <SpdButton label="取消" tone="neutral" @click="confirmCloseCreateModal" />
            <SpdButton v-if="!editingReceivingNo" label="保存并继续" tone="neutral" variant="ghost" :disabled="submitting || quantityMismatch" @click="submitCreateAndContinue">
              <template #icon><Save :size="16" /></template>
            </SpdButton>
            <SpdButton label="保存" tone="success" :disabled="submitting || quantityMismatch" :loading="submitting" @click="submitCreate">
              <template #icon><Save :size="16" /></template>
            </SpdButton>
          </div>
        </div>
      </section>
    </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="showCreateModal && supplierPickerOpen" class="modal-mask receiving-supplier-picker-mask" @click.self="closeSupplierPicker" @keydown.esc.stop="closeSupplierPicker">
        <section class="supplier-modal receiving-supplier-picker" role="dialog" aria-modal="true" aria-labelledby="receiving-supplier-picker-title">
          <header>
            <div>
              <h3 id="receiving-supplier-picker-title">配送商商品目录</h3>
              <p>{{ form.supplierName }}<span v-if="form.sourceType === 'purchase_order'"> · 仅显示所选采购订单的未收商品</span></p>
            </div>
            <SpdButton icon-only tone="neutral" variant="ghost" aria-label="关闭商品目录" @click="closeSupplierPicker">
              <template #icon><X :size="18" /></template>
            </SpdButton>
          </header>
          <form class="receiving-picker-search" @submit.prevent="searchSupplierPicker">
            <label for="receiving-picker-keyword">商品检索</label>
            <input id="receiving-picker-keyword" v-model.trim="supplierPickerKeyword" class="md-input" placeholder="商品编码、名称或规格" />
            <SpdButton label="查询" type="submit" tone="primary" :loading="supplierPickerBusy" />
          </form>
          <p v-if="supplierPickerError" class="receiving-picker-message" role="alert">{{ supplierPickerError }}</p>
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
                  <td>{{ row.unit || '—' }}</td><td>{{ row.purchasePrice == null ? '—' : '¥ ' + Number(row.purchasePrice).toFixed(2) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <MdPagination v-if="supplierPickerPage.total > 0" :page="supplierPickerPage.page" :size="supplierPickerPage.size"
            :total="supplierPickerPage.total" :total-pages="Math.ceil(supplierPickerPage.total / supplierPickerPage.size)"
            :loading="supplierPickerBusy" @update:page="loadSupplierPicker" @update:size="supplierPickerPage.size = $event; loadSupplierPicker()" />
          <footer>
            <span>已选 {{ supplierPickerSelected.size }} 项，支持跨页勾选</span>
            <SpdButton label="取消" tone="neutral" @click="closeSupplierPicker" />
            <SpdButton label="加入收货明细" tone="primary"
              :disabled="!supplierPickerSelected.size || supplierPickerBusy || !!supplierPickerError" @click="addSupplierPickerProducts" />
          </footer>
        </section>
      </div>
    </Teleport>

    <Teleport to="body">
    <div v-if="showCreateModal && itemDialogVisible" class="modal-mask item-dialog-mask" @click.self="closeItemDialog">
      <section class="supplier-modal purchase-modal item-dialog" role="dialog" aria-modal="true" aria-labelledby="item-dialog-title" @keydown.esc="closeItemDialog">
        <div class="item-dialog-titlebar">
          <strong id="item-dialog-title">
            {{ itemDialogMode === 'edit' ? '编辑收货明细' : itemDialogMode === 'copy' ? '复制收货明细' : '新增收货明细' }}
          </strong>
          <SpdButton icon-only variant="ghost" tone="neutral" type="button" aria-label="关闭" @click="closeItemDialog">
            <template #icon><X :size="18" /></template>
          </SpdButton>
        </div>
        <div class="item-dialog-body">
          <div class="item-form-grid">
            <label class="required">
              <span>商品</span>
              <el-select v-model="itemDraft.productCode" popper-class="spd-select-popper" placeholder="请选择商品" @change="itemDraft.purchaseOrderItemId = undefined">
                <el-option label="" value="" />
                <el-option
                  v-for="product in products"
                  :key="product.productCode"
                  :label="`${product.productName} (${product.productCode})`"
                  :value="product.productCode"
                />
              </el-select>
            </label>
            <label>
              <span>生产批号</span>
              <input v-model="itemDraft.productionBatchNo" placeholder="填写生产批号" />
            </label>
            <label>
              <span>UDI</span>
              <input v-model.trim="itemDraft.udiCode" placeholder="录入 UDI（独立于唯一码）" />
            </label>
            <label>
              <span>生产日期</span>
              <input v-model="itemDraft.productionDate" type="date" />
            </label>
            <label>
              <span>失效日期</span>
              <input v-model="itemDraft.expireDate" type="date" />
            </label>
            <label class="required">
              <span>收货数量</span>
              <input v-integer-quantity v-model.number="itemDraft.quantity" type="number" min="1" />
            </label>
            <label class="required">
              <span>合格数量</span>
              <input v-integer-quantity v-model.number="itemDraft.qualifiedQuantity" type="number" min="0" />
            </label>
            <label>
              <span>不合格数量</span>
              <input v-integer-quantity v-model.number="itemDraft.unqualifiedQuantity" type="number" min="0" />
            </label>
          </div>
          <StatusMessage v-if="itemDialogError" :message="itemDialogError" tone="error" />
        </div>
        <div class="item-dialog-footer">
          <SpdButton label="取消" tone="neutral" @click="closeItemDialog">
            <template #icon><X :size="16" /></template>
          </SpdButton>
          <SpdButton label="保存明细" tone="success" @click="saveItemDialog">
            <template #icon><Save :size="16" /></template>
          </SpdButton>
        </div>
      </section>
    </div>
    </Teleport>

    <Teleport to="body">
    <div v-if="detail" class="modal-mask receiving-detail-mask">
      <section class="supplier-modal purchase-modal receiving-detail-modal" role="dialog" aria-modal="true" aria-labelledby="receiving-detail-title" @keydown.esc="detail = null">
        <header class="receiving-detail-header">
          <div>
            <p>收货验收单</p>
            <h3 id="receiving-detail-title">{{ detail.order.receivingNo }}</h3>
          </div>
          <SpdButton label="关闭" @click="detail = null">
          <template #icon><X :size="18" /></template>
        </SpdButton>
        </header>

        <div class="receiving-detail-meta">
          <article>
            <span>供应商</span>
            <strong>{{ detail.order.supplierName }}</strong>
          </article>
          <article>
            <span>入库库房</span>
            <strong>{{ detail.order.warehouseName }}</strong>
          </article>
          <article>
            <span>状态</span>
            <strong>{{ statusLabel(detail.order.receivingStatus) }}</strong>
          </article>
          <article>
            <span>收货时间</span>
            <strong>{{ detail.order.receiveTime || '-' }}</strong>
          </article>
          <article><span>创建时间</span><strong>{{ detail.order.createTime || '-' }}</strong></article>
          <article><span>修改时间</span><strong>{{ detail.order.updateTime || '-' }}</strong></article>
        </div>

        <div class="receiving-detail-toolbar">
          <label class="receiving-detail-search">
            <Search :size="17" />
            <input
              v-model="detailQuery"
              placeholder="输入商品编码、商品名称、生产批号或系统批次"
              @keyup.enter="searchDetailItems"
            />
          </label>
          <SpdButton label="查询" class="receiving-detail-search-button" :disabled="detailLoading" @click="searchDetailItems">
          <template #icon><Search :size="16" /></template>
        </SpdButton>
          <span class="receiving-detail-count">
            共 {{ detail.total }} 个品种，第 {{ detail.page }} / {{ Math.max(Math.ceil(detail.total / detailSize), 1) }} 页
          </span>
        </div>

        <div class="receiving-detail-table-wrap">
          <table class="receiving-detail-table">
            <thead>
              <tr>
                <th>序号</th>
                <th>商品编码</th>
                <th>商品名称</th>
                <th>规格型号</th>
                <th>生产批号</th>
                <th>UDI</th>
                <th>生产日期</th>
                <th>有效期</th>
                <th>收货数量</th>
                <th>合格数量</th>
                <th>不合格数量</th>
                <th>批次单价</th>
                <th>金额</th>
                <th>系统批次</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="detailLoading">
                <td colspan="14" class="sheet-empty">正在加载明细...</td>
              </tr>
              <tr v-for="(item, index) in detail.items" v-else :key="`${item.productCode}-${index}`">
                <td>{{ (detail.page - 1) * detail.size + index + 1 }}</td>
                <td>{{ item.productCode }}</td>
                <td>{{ item.productName }}</td>
                <td>{{ item.specModel || '-' }}</td>
                <td>{{ item.productionBatchNo || '-' }}</td>
                <td>{{ item.udiCode || '-' }}</td>
                <td>{{ item.productionDate || '-' }}</td>
                <td>{{ item.expireDate || '-' }}</td>
                <td>{{ item.quantity }}</td>
                <td>{{ item.qualifiedQuantity }}</td>
                <td>{{ item.unqualifiedQuantity }}</td>
                <td>¥ {{ Number(item.batchUnitPrice).toFixed(2) }}</td>
                <td>¥ {{ Number(item.amount).toFixed(2) }}</td>
                <td>{{ item.systemBatchNo || '待审核生成' }}</td>
              </tr>
              <tr v-if="!detailLoading && !detail.items.length">
                <td colspan="14" class="sheet-empty">暂无验收明细</td>
              </tr>
            </tbody>
          </table>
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
      </section>
    </div>
    </Teleport>
  </section>
</template>

<style scoped>
.modal-mask.receiving-supplier-picker-mask { z-index: 100000 !important; padding: 16px; }
.supplier-modal.receiving-supplier-picker { width: min(980px, 100%); max-height: 92dvh; display: flex; flex-direction: column; gap: 12px; padding: 16px; }
.receiving-supplier-picker header, .receiving-supplier-picker footer, .receiving-picker-search { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.receiving-supplier-picker header { justify-content: space-between; align-items: flex-start; }
.receiving-supplier-picker :is(h3, p) { margin: 0; }
.receiving-supplier-picker header p { margin-top: 4px; color: var(--spd-p-text-muted); }
.receiving-picker-search input { flex: 1 1 190px; }
.receiving-picker-table { min-height: 0; overflow: auto; border: 1px solid var(--spd-p-border); border-radius: 6px; }
.receiving-picker-table table { width: 100%; min-width: 560px; }
.receiving-picker-table :is(td, th):first-child { text-align: center; width: 60px; }
.receiving-supplier-picker footer span { margin-inline-end: auto; }
.receiving-picker-message { color: var(--spd-p-danger-strong); }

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

.receiving-list-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-inline-end: auto;
}

.receiving-list-summary small,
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
.receiving-create-modal .empty-detail p {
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

.supplier-modal.purchase-modal.receiving-create-modal {
  width: min(1180px, calc(100vw - 48px)) !important;
  max-height: min(92dvh, calc(100dvh - 48px));
  border-color: var(--spd-p-primary);
  border-radius: 14px;
}

.receiving-create-modal .receiving-create-titlebar {
  align-items: flex-start;
  padding: 14px 18px;
  background-image: linear-gradient(var(--spd-p-bg-subtle), var(--spd-p-bg)) !important;
}

.receiving-create-modal .receiving-create-titlebar::before,
.receiving-create-modal .receiving-create-titlebar::after {
  display: none;
}

.receiving-create-heading {
  display: grid;
  gap: 8px;
  text-align: start;
}

.receiving-create-heading small {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--spd-p-primary);
  font-weight: 700;
}

.receiving-create-heading strong {
  font-size: 1.25rem !important;
  font-weight: 700;
}

.receiving-create-titlebar > :deep(.spd-btn) {
  min-width: 32px;
  min-height: 32px;
}

.receiving-create-modal .receiving-create-body {
  height: auto;
  padding: 14px 18px 12px;
  grid-template-rows: auto auto auto;
  overflow: auto;
}

.receiving-create-modal .receiving-form-grid label > span {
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

.receiving-create-modal .receiving-form-grid {
  --spd-p-field-height: 34px;
}

.receiving-create-modal .receiving-form-grid .required input:not(.el-select__input):not(:focus) {
  border-color: var(--spd-p-field-border);
}

.receiving-create-modal .receiving-form-grid .required :deep(.el-select__wrapper:not(.is-focused)) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset !important;
}

.receiving-create-modal :is(.receiving-entry-toolbar, .receiving-footer-actions) :deep(.spd-btn) {
  min-height: 34px;
}

.receiving-form-grid--temporary .receiving-type-field {
  grid-column: 2;
}

.receiving-entry-toolbar {
  --spd-p-field-height: 34px;
}

.receiving-create-modal .barcode-field {
  grid-template-columns: auto minmax(0, 240px);
  min-width: min(100%, 320px);
}

.receiving-scan-input {
  position: relative;
  min-width: 0;
}

.receiving-scan-input svg {
  position: absolute;
  inset-inline-start: 9px;
  top: 50%;
  transform: translateY(-50%);
  color: var(--spd-p-text-muted);
  pointer-events: none;
}

.receiving-create-modal .receiving-scan-input input {
  padding-inline-start: 31px;
}

.receiving-create-modal .receiving-detail-sheet {
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
}

.receiving-create-modal .sheet-scroll table {
  width: 100%;
  min-width: 0;
}

.receiving-create-modal .sheet-scroll :is(th, td) {
  height: 38px;
  padding-inline: 6px;
}

.receiving-create-modal .sheet-scroll td {
  overflow-wrap: anywhere;
  white-space: normal;
}

.receiving-create-modal .sheet-scroll .check-col {
  width: 54px;
}

.receiving-create-modal .sheet-scroll .op-col {
  width: 102px;
}

.receiving-item-check {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
}

.receiving-create-modal .empty-detail {
  min-height: 142px;
  display: grid;
  justify-items: center;
  align-content: center;
  gap: 7px;
  color: var(--spd-p-text-muted);
}

.receiving-create-modal .empty-detail strong {
  color: var(--spd-p-text-strong);
}

.receiving-create-modal .empty-detail p {
  max-width: none;
}

.receiving-create-modal .receiving-create-footer {
  flex-wrap: wrap;
  background: var(--spd-p-bg);
}

.receiving-create-modal .receiving-total {
  gap: 8px;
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
  .receiving-create-modal .sheet-scroll table { min-width: 865px; }
}

@media (max-width: 720px) {
  .receiving-create-modal .receiving-form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .receiving-form-grid--temporary .receiving-type-field { grid-column: auto; }
  .receiving-create-modal .barcode-field { margin-inline-start: 0; grid-template-columns: auto minmax(0, 1fr); }
}

@media (max-width: 460px) {
  .receiving-filters :deep(.spd-filter-bar__fields) { grid-template-columns: minmax(0, 1fr); }
  .receiving-create-modal .receiving-form-grid { grid-template-columns: minmax(0, 1fr); }
  .receiving-create-modal .receiving-footer-actions { flex-wrap: wrap; }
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

/* ============================================================
 * 【下拉浮层不被弹窗盖住】层级兜底
 * ------------------------------------------------------------
 * 全局 tokens 已经把浮层抬到 --spd-popper-z（100200），
 * 弹窗遮罩档位上限 --spd-modal-z-max（100099），理论上一层高于一层。
 *
 * 但本页是**父子两层弹窗叠加**（新增收货单 → 新增收货明细），
 * 子弹窗的遮罩也是 BaseModal（同样落在 99999~100099 档位内）。
 * 为了让「子弹窗里的商品下拉」稳定浮在**子弹窗自身遮罩**之上，
 * 这里给本页的 select popper 再加一条**同值兜底**（用 :global 逃出 scoped，
 * 因为 popper 被 teleport 到 body，不带本页的 data-v 标记）：
 *   - 层级与全局令牌一致（100200），不改变体系，只是显式声明本页也遵守；
 *   - 显式 position: fixed 不改（Element 的 absolute 定位依赖 body 作为
 *     包含块，改成 fixed 会让定位偏移）。
 * ============================================================ */
:global(body > .el-select-dropdown.spd-select-popper),
:global(body > .el-popper.spd-select-popper) {
  z-index: var(--spd-popper-z, 100200) !important;
}

/* 子弹窗（新增/编辑/复制收货明细）里的表单控件：
   .item-form-grid 是本页 scoped 元素，其内部是 Element 控件，
   补上「单层描边 + 34px 字段高度」的收口，
   消除与原生 input 并排时的高度 / 边框不一致。 */
.item-form-grid .el-select {
  width: 100%;
  border: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}

.item-form-grid .el-select__wrapper {
  width: 100%;
  height: var(--spd-p-field-height, 34px) !important;
  min-height: var(--spd-p-field-height, 34px) !important;
  max-height: var(--spd-p-field-height, 34px) !important;
}

.item-form-grid .el-select__input {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
}

/* 必填星号：统一红色加粗（与全站弹窗标准一致） */
.item-form-grid label.required > span::before {
  content: "*";
  color: var(--spd-p-danger-strong);
  font-weight: 700;
  margin-right: 2px;
}

/* ---------- 数字列：居中 + 等宽数字 ----------
   与统一列表标准一致：金额 / 数量类单元格与普通列一样**居中**，
   数字使用等宽字体便于纵向比对。
   具体样式统一由 styles/list/unified-list.css 的 .ulc-number 提供，
   这里不再重复定义，避免各页面出现不同的对齐口径。 */

/* ---------- 明细编辑子弹窗（新增 / 编辑 / 复制收货明细） ----------
   共享样式表 styles/components/modal.css 里有一条全局规则：
     .supplier-modal, .purchase-modal, ... {
       width: min(1280px, calc(100vw - 64px)) !important;
       max-height: min(60vh, calc(100vh - 48px)) !important;
       ...
     }
   它带 !important，会盖掉 styles/supply-chain/receiving-acceptance.css 里
   为本子弹窗准备的 width: min(720px, ...)，导致子弹窗被拉成整屏宽：
   两列表单被撑到 1280px，标签与输入框之间出现巨大空档，右侧留白，
   视觉上完全不像一个「明细编辑」弹窗。

   共享样式表不属于本页的改动范围，因此在这里用本页 scoped 样式把子弹窗
   拉回既定规格（720px / 90vh），只影响本页，不影响其他弹窗。 */
.item-dialog {
  width: min(720px, calc(100vw - 32px)) !important;
  max-height: min(720px, 90vh) !important;
  /* 与正文区同色，避免头部渐变与白色正文之间出现色带割裂 */
  background: var(--spd-p-bg) !important;
}

/* 标题栏：改用平台统一的「弱渐变 + 底部描边」观感，
   避免共享的 --spd-p-info-bg → --spd-p-danger-bg 渐变在浅色方案下
   近乎纯白、标题文字看起来像没渲染出来。 */
.item-dialog-titlebar {
  background: var(--spd-p-bg-subtle) !important;
  border-bottom: 1px solid var(--spd-p-border) !important;
}

/* 关闭按钮：共享样式只写了 .item-dialog-titlebar .btn-icon，
   但 SpdButton 渲染出来的类名是 .spd-btn--icon-only，原规则从未命中，
   关闭按钮一直是无背景的 ghost 态，在浅色标题栏上几乎看不见。
   这里补一条命中 SpdButton 实际类名的规则，用 token 描边 + 文字色。 */
.item-dialog-titlebar .spd-btn--icon-only {
  background: var(--spd-p-bg) !important;
  border: 1px solid var(--spd-p-border) !important;
  color: var(--spd-p-text-secondary) !important;
}

.item-dialog-titlebar .spd-btn--icon-only:hover {
  border-color: var(--spd-p-primary) !important;
  color: var(--spd-p-primary) !important;
}

/* 表单栅格：弹窗收窄到 720px 后，两列各约 320px，
   88px 固定标签列会把输入框压得过窄，这里压缩标签列并让标签左对齐，
   与全站筛选栏 / 表单栅格的「标签在上、控件在下」之外的双列表单保持一致。 */
.item-form-grid {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
}

.item-form-grid label {
  grid-template-columns: 72px minmax(0, 1fr);
  gap: 8px;
}

.item-form-grid label > span {
  text-align: left;
}

/* 控件高度对齐全站标准 --spd-p-field-height（34px） */
.item-form-grid input,
.item-form-grid select {
  height: var(--spd-p-field-height, 34px);
  min-height: var(--spd-p-field-height, 34px);
  background: var(--spd-p-bg);
  color: var(--spd-p-text);
  border-color: var(--spd-p-border);
}

/* 底部操作条：与正文同底色，仅用一条顶部描边分隔，
   避免共享的 --md-bg-muted 灰底在三种配色方案下与正文割裂。 */
.item-dialog-footer {
  background: var(--spd-p-bg) !important;
  border-top: 1px solid var(--spd-p-border) !important;
}

/* ============================================================
 * 标准弹窗（查看详情 / 审核入库）
 * -----------------------------------------------------------------
 * 【标准化·修复】这两个弹窗改用标准 <el-dialog> 后，
 * 头部 / 主体 / 底部三条带的视觉规格统一交给
 * styles/global-standards.override.css 处理：
 *   - 头部：浅色渐变底 + 深色字 + 3px 主色竖条（::after 装饰）；
 *   - 主体：纯白底；
 *   - 底部：白底 + 1px 上边框 + 按钮右对齐。
 *
 * ============================================================ */

/* ⚠️ 弹窗本体（宽度 / 高度 / 居中）与 Element Plus 内部结构
   （.el-dialog__body / .el-dialog__header / .el-dialog__footer）的样式
   **不能**写在这个 scoped 块里：
   <el-dialog> 默认 append-to-body，弹窗根节点被 teleport 到 body，
   Vue 的 scoped 标记（data-v-xxx）不会加到子组件根节点上，
   形如 `.receiving-approve-dialog.el-dialog[data-v-xxx]` 的选择器
   永远匹配不到弹窗本体（写进样式表也不生效）。
   这些规则已移到全局样式表
   styles/supply-chain/receiving-acceptance.css（按本页专有类名限定作用域）。

   本 scoped 块只保留**插槽内容**上的规则：
   #header 插槽里的自有头部容器、主体容器、表格宿主与审核意见输入框
   —— 这些元素由本组件模板直接书写，带有作用域标记，scoped 规则有效。 */
.receiving-dialog-body {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
  overflow: hidden;
  background: var(--spd-p-bg);
}

/* 弹窗头：标准规格（浅底 + 深色字 + 3px 主色竖条）。
   3px 主色竖条的唯一来源是**全局样式表**
   styles/supply-chain/receiving-acceptance.css 的
   `.receiving-standard-dialog .receiving-dialog-head::after`
   （与标准页 .approval-create-head::after 同规格：
    left:-1px / top:10px / bottom:10px / width:3px /
    linear-gradient(rgb(31,111,109), rgb(23,90,88))）。
   ⚠️ 这里**不再**重复画竖条 —— <el-dialog> 默认 append-to-body，
   弹窗根节点被 teleport 到 body，dialog 本体的样式必须走全局表；
   重复画两遍会出现两条竖条 / 位置漂移。
   背景渐变仍需自带：插槽外层 .el-dialog__header 虽有渐变，
   但本页给 .receiving-dialog-head 加了 padding 之外还需要自身底色，
   否则「浅色渐变」会与插槽容器的 padding 区域叠出两层底色。 */
.receiving-dialog-head {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  width: 100%;
  padding: 14px 18px 14px 22px;
  background-image: linear-gradient(var(--spd-p-bg-page, #f7fafb) 0%, var(--spd-p-bg, #fff) 100%);
  background-color: var(--spd-p-bg, #fff);
  color: var(--spd-p-text-strong, #101820);
}

.receiving-dialog-head p {
  margin: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
}

.receiving-dialog-head h3 {
  margin: 2px 0 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-2xl);
  font-weight: 700;
  font-family: var(--spd-font-family-mono);
}

/* 明细表宿主：吃满剩余高度，表体成为唯一滚动区，
   不在表格内部再套一层滚动条。 */
.receiving-dialog-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  overflow: hidden;
  border-top: 0;
  border-radius: 0;
  box-shadow: none;
}

/* 审核意见输入框：与标准弹窗内的其它输入框同高（字段令牌） */
.receiving-approve-opinion {
  display: inline-flex;
  align-items: center;
  flex: 1 1 auto;
  gap: 8px;
  min-width: 0;
  margin-right: auto;
}

.receiving-approve-opinion > span {
  flex-shrink: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.receiving-approve-opinion .el-input {
  flex: 1 1 auto;
  min-width: 0;
}

.receiving-approve-opinion .el-input__wrapper {
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  border-radius: var(--spd-p-field-radius);
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset;
}

/* 详情弹窗里的搜索框：与「查询」按钮同高（字段令牌） */
.receiving-detail-search-input {
  flex: 1 1 320px;
  max-width: 520px;
  min-width: 0;
}

.receiving-detail-search-input .el-input__wrapper {
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  border-radius: var(--spd-p-field-radius);
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset;
}
</style>
