<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, Teleport, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import {
  CheckCircle2,
  CopyPlus,
  Eye,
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
  fetchReceivingOrderItems,
  updateReceivingAction,
  type ReceivingOptionRow,
  type ReceivingOrderRow,
  type SupplierOption
} from '../../api/receivingOrders'
import StatusMessage from '../../components/common/StatusMessage.vue'
import EmptyState from '../../components/common/EmptyState.vue'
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
import BaseModal from '../../components/common/BaseModal.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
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

function openCreateItemDialog() {
  itemDialogMode.value = 'create'
  editingItemIndex.value = null
  Object.assign(itemDraft, createEmptyItemDraft())
  itemDialogError.value = ''
  itemDialogVisible.value = true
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

/* ============================================================
 * 下拉选项清洗 —— 保证「下拉第一条绝不是空白项」
 * ------------------------------------------------------------
 * 【根因回顾】
 *   历史版本在这几个 el-select 里手写过 `<el-option label="" value="" />`
 *   作为占位项，用户展开后第一行是空的，看起来像「数据没加载出来」。
 *   占位项已从模板移除，但**数据侧仍可能带进空行**：
 *     - 后端 warehouse / product / supplier 表里存在
 *       name 为空串或 NULL 的历史脏数据（deleted=0 / status=1 仍会被查出）；
 *     - 接口返回的 rows 里混有空 label 的记录。
 *   只要有一条空名记录被排到最前面，下拉「第一条」就又是空白。
 *
 * 【修法】
 *   在数据进入模板前统一过滤：**必须有可显示的文案**才保留，
 *   并对展示文案做 trim。过滤后列表为空时，
 *   el-select 会显示 placeholder（而不是一条空白选项）。
 * ============================================================ */

/**
 * 去掉「显示文案为空」的行 —— 下拉里不允许出现空白项。
 *
 * 【为什么用 key 参数而不是写死 label】
 *   下拉数据源有两种形状：
 *     · 库房 / 商品 / 供应商 —— { label, value, ... }
 *     · 字典选项 field_options —— { optionLabel, optionValue, ... }
 *   之前这个 helper 固定读 `label`，套到字典选项上就变成
 *   「标签全空 → 全被过滤掉」，反而让下拉彻底没数据。
 *   改为按 key 取文案，两种形状都能复用同一个清洗函数。
 *
 * 【泛型约束】
 *   返回类型保持 T 不变 —— 否则会被拓宽成 Record<string, unknown>，
 *   调用方再访问 optionId / optionLabel / optionValue 就会报 TS2339。
 */
function dropBlankLabel<T extends object>(rows: T[], key: string = 'label'): T[] {
  return rows.filter((row) => {
    const text = (row as Record<string, unknown>)[key]
    return typeof text === 'string' && text.trim().length > 0
  })
}

/** 收货库房下拉项：编码 + 名称都非空才保留 */
const warehouseOptions = computed(() =>
  warehouses.value
    .filter((row) => (row.warehouseCode ?? '').trim() && (row.warehouseName ?? '').trim())
    .map((row) => ({
      ...row,
      warehouseCode: row.warehouseCode!.trim(),
      warehouseName: row.warehouseName!.trim()
    }))
)

/** 商品下拉项：编码 + 名称都非空才保留 */
const productOptions = computed(() =>
  products.value
    .filter((row) => (row.productCode ?? '').trim() && (row.productName ?? '').trim())
    .map((row) => ({
      ...row,
      productCode: row.productCode!.trim(),
      productName: row.productName!.trim()
    }))
)

/** 配送商下拉项：名称非空才保留 */
const supplierOptions = computed(() =>
  suppliers.value
    .filter((row) => (row.supplierName ?? '').trim())
    .map((row) => ({ ...row, supplierName: row.supplierName!.trim() }))
)

/** 采购订单下拉项：单号非空才保留 */
const purchaseOrderOptions = computed(() =>
  purchaseOrders.value.filter((row) => (row.orderNo ?? '').trim())
)

/** 收货类型下拉项：文案非空才保留 */
const receivingTypeOptionList = computed(() =>
  dropBlankLabel(receivingTypeOptions.value, 'optionLabel')
    .filter((item) => (item.optionValue ?? '').trim())
)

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
const loading = ref(false)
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
const {
  form,
  supplierSearchQuery,
  showSupplierDropdown,
  filteredSuppliers,
  createTotals,
  currentCreateTime,
  selectSupplier,
  selectWarehouse,
  clearSupplier,
  resetForm,
  openCreateModal: openCreateForm,
  closeCreateModal,
  closeSupplierDropdown,
  addItem,
  removeItem,
  syncQualifiedQuantity,
  syncUnqualifiedQuantity
} = useReceivingOrderForm({ suppliers, warehouses, showCreateModal, editingReceivingNo })
const {
  detail,
  detailLoading,
  detailPage,
  detailSize,
  detailQuery,
  openDetail: fetchDetail,
  searchDetailItems,
  changeDetailPage,
  changeDetailPageSize
} = useReceivingOrderDetail()
const { currentPage, pageSize, totalItems, changePage, changePageSize, searchOrders } =
  useReceivingOrderPagination({ reload: loadData })

/* ============================================================
 * 「查看」详情弹窗（标准 el-dialog）
 * -----------------------------------------------------------------
 * 【标准化】详情弹窗改用标准 <el-dialog> 后，弹窗的开关由 el-dialog
 * 自己的 v-model 管理，而数据仍由 useReceivingOrderDetail 持有。
 * 这里用一个独立的 detailDialogOpen 承接 v-model：
 *   - 打开：先置 true（弹窗立即出现，避免等待接口导致空白感），
 *     再拉取明细；
 *   - 关闭：置 false 并清空 detail，避免下次打开时闪现上一单的数据。
 * ============================================================ */
const detailDialogOpen = ref(false)

async function openDetail(row: ReceivingOrderRow) {
  detailDialogOpen.value = true
  await fetchDetail(row)
  // 等弹窗完成布局后再测量表格可用高度（否则拿不到真实可视高度）
  await nextTick()
  requestAnimationFrame(() => measureDetailTableHeight())
}

function closeDetailDialog() {
  detailDialogOpen.value = false
  detail.value = null
}

/**
 * 详情弹窗内明细表的最大高度（px）。
 * 【标准化·修复·根因】之前用「视口高 × 0.86 - 420px」硬估算，
 * 但弹窗真实高度取决于视口，且头部 / 摘要 / 工具条 / 分页占位
 * 与估算值并不一致，结果是表格要么留一大片空白、
 * 要么超出可用空间把弹窗主体顶出第二根滚动条。
 * 这里改成**打开后按实际可用区域测量**：弹窗主体的可视高度
 * 减去摘要条 / 工具条占用，表格刚好填满、不留空也不溢出。
 */
const detailTableMaxHeight = ref(420)

/** 明细表宿主（.receiving-dialog-table-wrap）的 DOM 引用 */
const detailTableWrapRef = ref<HTMLElement | null>(null)

/** 测量明细表可用高度：弹窗主体可视高度 - 表格宿主上方的兄弟块高度 */
function measureDetailTableHeight() {
  const wrap = detailTableWrapRef.value
  if (!wrap) return
  const body = wrap.closest('.el-dialog__body') as HTMLElement | null
  if (!body) return
  let reserved = 0
  let sibling = wrap.previousElementSibling
  while (sibling) {
    reserved += (sibling as HTMLElement).offsetHeight
    sibling = sibling.previousElementSibling
  }
  const available = body.clientHeight - reserved
  // 留出分页条（约 48px）与一点余量，最小 220px 保证表头 + 若干行可见
  detailTableMaxHeight.value = Math.max(220, Math.floor(available - 56))
}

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

async function loadData() {
  loading.value = true
  try {
    const listData = await fetchReceivingOrders({
        ...query,
        statusGroup: activeTab.value,
        page: String(currentPage.value),
        size: String(pageSize.value)
      })
    rows.value = listData.rows
    totalItems.value = listData.total
    tabPageState[activeTab.value] = { page: currentPage.value, size: pageSize.value }
    summary.value = listData.summary ?? {}
  } catch (error) {
    message.value = error instanceof Error ? error.message : '收货单加载失败'
  } finally {
    loading.value = false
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

/**
 * 【标准化】筛选栏「重置」：清空筛选条件并回到第一页重新查询。
 *
 * 与标准页一致：重置 = 清空条件 + 立即按默认条件刷新列表，
 * 而不是只清空输入框（那样列表还是旧数据，用户会以为没生效）。
 */
function resetFilter() {
  query.receivingNo = ''
  query.purchaseOrderNo = ''
  query.supplierName = ''
  query.status = ''
  currentPage.value = 1
  void loadData()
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

function deleteSelectedItems() {
  const selected = new Set(selectedItemIndexes.value)
  form.items = form.items.filter((_, index) => !selected.has(index))
  selectedItemIndexes.value = []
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
  query.status = ''
  currentPage.value = tabPageState[tab].page
  pageSize.value = tabPageState[tab].size
  await loadData()
}

async function runAction(row: ReceivingOrderRow, action: string) {
  if (action === 'approve') {
    await openApproveDialog(row)
    return
  }
  actionLoadingNo.value = `${row.receivingNo}:${action}`
  notify.success('')
  try {
    const opinion = (await ElMessageBox.prompt('请填写拒收原因', `拒收 ${row.receivingNo}`, { inputPattern: /\S+/, inputErrorMessage: '拒收原因不能为空', confirmButtonText: '确认拒收', cancelButtonText: '取消' })).value
    const result = await updateReceivingAction(row.receivingNo, action, opinion)
    message.value = `${row.receivingNo} 已拒收`
    await loadData()
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    message.value = error instanceof Error ? error.message : `${row.receivingNo} 操作失败`
  } finally {
    actionLoadingNo.value = ''
  }
}

/* ============================================================
 * 「审核入库」明细弹窗（标准 el-dialog · 大尺寸）
 * -----------------------------------------------------------------
 * 【标准化·修复】
 *   - 宽度 min(1600px, 96vw)、高度 min(88vh, 1000px)：
 *     验收明细整表可见，表体不需要再套一层滚动条；
 *   - 明细表用标准 .ulc-table is-sticky（主色实底 + 加粗白字表头）；
 *   - 底部为标准操作条（白底 + 1px 上边框 + 右对齐按钮）。
 * ============================================================ */
const approveDialogOpen = ref(false)
const approveDialogRow = ref<ReceivingOrderRow | null>(null)
const approveItems = ref<Record<string, unknown>[]>([])
const approveItemsTotal = ref(0)
const approveItemsLoading = ref(false)
const approveSubmitting = ref(false)
const approveOpinion = ref('')

/**
 * 审核弹窗内明细表的最大高度（px）。
 * 【标准化·修复·根因】之前用「弹窗高 - 400px」硬估算，
 * 但弹窗真实高度取决于视口，且头部 / 摘要 / 工具条 / 页脚的实测高度
 * 与估算值并不一致，结果是表格要么留一大片空白、
 * 要么超出可用空间把弹窗主体顶出第二根滚动条。
 * 这里改成**打开后按实际可用区域测量**：
 * 弹窗主体的可视高度减去摘要条 / 工具条 / 分页占位，
 * 得到表格宿主真正能用的高度，表格刚好填满、不留空也不溢出。
 */
const approveTableMaxHeight = ref(520)

/** 明细表宿主（.receiving-dialog-table-wrap）的 DOM 引用 */
const approveTableWrapRef = ref<HTMLElement | null>(null)

/** 测量明细表可用高度：弹窗主体可视高度 - 表格宿主上方的兄弟块高度 */
function measureApproveTableHeight() {
  const wrap = approveTableWrapRef.value
  if (!wrap) return
  const body = wrap.closest('.el-dialog__body') as HTMLElement | null
  if (!body) return
  // 表格宿主之前的所有兄弟块（摘要条 / 工具条）占掉的高度
  let reserved = 0
  let sibling = wrap.previousElementSibling
  while (sibling) {
    reserved += (sibling as HTMLElement).offsetHeight
    sibling = sibling.previousElementSibling
  }
  const available = body.clientHeight - reserved
  // 留出分页条（约 48px）与一点余量，最小 240px 保证表头 + 若干行可见
  approveTableMaxHeight.value = Math.max(240, Math.floor(available - 56))
}

async function openApproveDialog(row: ReceivingOrderRow) {
  approveDialogRow.value = row
  approveOpinion.value = ''
  approveItems.value = []
  approveItemsTotal.value = 0
  approveDialogOpen.value = true
  await loadApproveItems()
  // 等弹窗完成布局后再测量，否则拿不到真实可视高度
  await nextTick()
  requestAnimationFrame(() => measureApproveTableHeight())
}

async function loadApproveItems() {
  const row = approveDialogRow.value
  if (!row) return
  approveItemsLoading.value = true
  try {
    const page = await fetchReceivingOrderItems(row.receivingNo, { page: 1, size: 200 })
    approveItems.value = page.rows ?? []
    approveItemsTotal.value = page.total ?? approveItems.value.length
  } catch (error) {
    message.value = error instanceof Error ? error.message : '验收明细加载失败'
  } finally {
    approveItemsLoading.value = false
  }
}

async function confirmApprove() {
  const row = approveDialogRow.value
  if (!row) return
  approveSubmitting.value = true
  try {
    const result = await updateReceivingAction(row.receivingNo, 'approve', approveOpinion.value.trim())
    message.value =
      result.status === 'approved'
        ? `${row.receivingNo} 已审核入库，系统批次和库存余额已生成`
        : `${row.receivingNo} 已拒收`
    approveDialogOpen.value = false
    await loadData()
  } catch (error) {
    message.value = error instanceof Error ? error.message : `${row.receivingNo} 审核入库失败`
  } finally {
    approveSubmitting.value = false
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
  /* 【G6】操作列：本表最多 4 个按钮（查看 / 修改 / 审核入库 / 拒收）。
     标准口径 4 个按钮 → 下限 340px；这里取 380px 留出余量，
     保证按钮保持同一行、不折行、不溢出列宽。 */
  { key: 'actions', label: '操作', width: 380, visible: true, fill: true, minWidth: 380, maxWidth: 520 }
]

const receivingListCols = useListColumns({
  storageKey: 'spd-receiving-list-cols-v3',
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

/* =====================================================================
 * 弹窗内列表的列宽配置（列宽拖拽 + localStorage 持久化）
 * ---------------------------------------------------------------------
 * 【为什么弹窗内的列表也需要列宽拖拽】
 *   用户诉求：弹窗里的列表也要能拖拽表头调节列宽。
 *   收货验收页有 3 个弹窗内表格（新增收货明细 / 验收明细 / 审核入库），
 *   各列内容长短差异极大（商品名、批号 UDI、数量、金额、系统批次），
 *   固定列宽必然出现「有的列挤成一团、有的列大片留白」。
 *
 * 【复用全站既有能力，不自造一套】
 *   直接复用 composables/useListColumns.ts：
 *   - Element Plus 原生的表头边框拖拽（resizable + @header-dragend）；
 *   - 拖拽结果写回本地列配置并持久化到 localStorage；
 *   - 拖拽某一列时冻结其它列的当前宽度（拖一列不影响其它列）。
 *   该 composable 是全站共用的唯一来源，本页不新增样式逻辑。
 *
 * 【⚠️ border 属性不能省】
 *   Element Plus 的表头拖拽手柄**只在表格启用 border 时才渲染**
 *   （element-plus/es/components/table/src/table-header/event-helper.mjs
 *    的 handleMouseDown 里判断 `props.border`，没有 border 就不会挂
 *    mousemove 拖拽逻辑），于是 @header-dragend 永远不触发 ——
 *   表现就是「表头拖不动、列宽调不了」。
 *
 * 【fitMode 统一用 'fixed'】
 *   弹窗内表格宽度固定（不做自适应铺满）：拖拽结果不会被自适应分配改写，
 *   「拖到多少就是多少」，刷新后依然生效。
 * ===================================================================== */

/* ---- 弹窗①：新增收货单 · 明细列表（选择 / 商品 / 批号 UDI / 日期 / 数量 / 操作）---- */
const RECEIVING_CREATE_ITEMS_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'select', label: '', width: 48, visible: true, minWidth: 40, maxWidth: 90 },
  { key: 'product', label: '商品', width: 200, visible: true, minWidth: 140, maxWidth: 420 },
  { key: 'batchUdi', label: '批号 / UDI', width: 170, visible: true, minWidth: 130, maxWidth: 360 },
  { key: 'dateRange', label: '生产 / 失效日期', width: 160, visible: true, minWidth: 120, maxWidth: 320 },
  { key: 'quantity', label: '数量（收货 / 合格 / 不合格）', width: 200, visible: true, minWidth: 150, maxWidth: 360 },
  { key: 'actions', label: '操作', width: 140, visible: true, minWidth: 110, maxWidth: 280 }
]

const createItemsCols = useListColumns({
  storageKey: 'spd-receiving-create-items-cols-v1',
  defaults: RECEIVING_CREATE_ITEMS_COL_DEFAULTS,
  fitMode: 'fixed',
  minWidth: 40,
  maxWidth: 420
})

/** 取列宽绑定（width + minWidth），供 el-table-column 使用 */
const createItemsColBinding = (key: string) => createItemsCols.columnBinding(key)

/* ---- 弹窗②③：验收明细 / 审核入库（商品 / 批号 UDI / 日期 / 数量 / 金额 / 系统批次）---- */
const RECEIVING_DETAIL_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'product', label: '商品', width: 200, visible: true, minWidth: 150, maxWidth: 460 },
  { key: 'batchUdi', label: '批号 / UDI', width: 160, visible: true, minWidth: 120, maxWidth: 360 },
  { key: 'dateRange', label: '生产 / 有效期', width: 140, visible: true, minWidth: 110, maxWidth: 300 },
  { key: 'quantity', label: '数量（收货 / 合格 / 不合格）', width: 180, visible: true, minWidth: 140, maxWidth: 340 },
  { key: 'amount', label: '单价 / 金额', width: 150, visible: true, minWidth: 120, maxWidth: 320 },
  { key: 'systemBatch', label: '系统批次', width: 150, visible: true, minWidth: 110, maxWidth: 320 }
]

/** 验收明细弹窗列配置 */
const detailItemsCols = useListColumns({
  storageKey: 'spd-receiving-detail-items-cols-v1',
  defaults: RECEIVING_DETAIL_COL_DEFAULTS,
  fitMode: 'fixed',
  minWidth: 110,
  maxWidth: 460
})

const detailItemsColBinding = (key: string) => detailItemsCols.columnBinding(key)

/** 审核入库弹窗列配置（列结构与验收明细一致，独立存储） */
const approveItemsCols = useListColumns({
  storageKey: 'spd-receiving-approve-items-cols-v1',
  defaults: RECEIVING_DETAIL_COL_DEFAULTS,
  fitMode: 'fixed',
  minWidth: 110,
  maxWidth: 460
})

const approveItemsColBinding = (key: string) => approveItemsCols.columnBinding(key)

/* ---- 弹窗④：供应商 ----
   【说明 · 无需列宽拖拽】
   本页的「配送商」选择器当前是 Element 标准
   <el-select filterable allow-create>（可搜索下拉），
   **不是**一张独立的弹窗内列表表格 —— 没有 el-table，
   自然也没有表头可拖拽，列宽拖拽对它不适用。
   （旧的自绘「原生 input + 绝对定位 ul/li」供应商下拉已被 Element 标准下拉取代，
     见 useReceivingOrderForm.selectSupplier 的注释。）
   若后续把该选择器升级成「弹窗内可拖拽宽度的列表」，
   届时再新建一份 spd-receiving-supplier-cols-v1 配置即可。 */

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

      <!-- 【标准化·修复】筛选栏控件统一改成标准 el-input / el-select。
           原来这里用的是原生 <input class="md-input">，
           而 .md-input 被全局 input 规则额外画了一圈描边，
           外面 SpdFilterBar 的 label 容器又是一层 → 出现「框中框」。
           现在改用 Element Plus 控件（wrapper 自带唯一一圈 inset 描边），
           高度由 styles/components/spd-filter-bar.css 统一锁到
           var(--spd-p-field-height)，与「查询 / 重置」按钮同高、同一行。 -->
      <SpdFilterBar @submit="searchOrders" @reset="resetFilter">
        <label>
          <span>收货单号</span>
          <el-input
            v-model.trim="query.receivingNo"
            placeholder="RK2026..."
            popper-class="spd-select-popper"
            aria-label="收货单号"
            clearable
          />
        </label>
        <label>
          <span>采购订单</span>
          <el-input
            v-model.trim="query.purchaseOrderNo"
            placeholder="CG2026..."
            popper-class="spd-select-popper"
            aria-label="采购订单"
            clearable
          />
        </label>
        <label>
          <span>供应商</span>
          <el-input
            v-model.trim="query.supplierName"
            placeholder="模糊查询供应商"
            popper-class="spd-select-popper"
            aria-label="供应商"
            clearable
          />
        </label>
        <label v-if="activeTab === 'completed'">
          <span>状态</span>
          <el-select v-model="query.status" popper-class="spd-select-popper" placeholder="全部状态" aria-label="状态">
            <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </label>
        <label v-else>
          <span>当前范围</span>
          <el-input model-value="待验收（草稿）" disabled aria-label="当前范围" />
        </label>
      </SpdFilterBar>

            <MdDataTableCard
              :id="`receiving-panel-${activeTab}`"
              role="tabpanel"
              :aria-labelledby="`receiving-tab-${activeTab}`"
            >
        <!-- ============ 工具条：新增收货 + 列设置同一行 ============
             【标准化·修复】原来这两个按钮分装在 .spd-action-bar 的
             __main / __aside 两个包装层里，flex space-between 会把它们
             推到行的两端，「新增收货」和「列设置」被强行拉开。
             标准页（待审批目录 / 医院目录）统一把它们放进
             .md-table-toolbar-main 的同一个 flex 行、靠左排列，
             这里改为直接使用 MdDataTableCard 的 #toolbar 插槽。 -->
        <template #toolbar>
          <div class="md-table-toolbar-main">
            <SpdButton label="新增收货" tone="primary" v-if="canCreate" :disabled="optionsLoading" @click="openCreateModal">
              <template #icon><PackagePlus :size="16" /></template>
            </SpdButton>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="warning" variant="ghost" ref="receivingListColSettingsAnchorRef"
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
          </div>
        </template>
        <template #meta-extra>
          <span class="md-chip primary">共 {{ totalItems.toLocaleString('zh-CN') }} 条</span>
        </template>
        <div class="ulc-table-wrap">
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
            <template #empty>
              <MdEmptyState text="暂无收货单" />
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
    </section>

    <Teleport to="body">
      <BaseModal
        :open="showCreateModal"
        :title="editingReceivingNo ? `修改 ${editingReceivingNo}` : '新增收货单'"
        subtitle="收货验收"
        size="lg"
        body-max-height="80vh"
        cancel-text="取消"
        confirm-text="保存"
        :loading="submitting"
        @close="confirmCloseCreateModal"
        @confirm="submitCreate"
      >
        <template #body>

        <div class="receiving-create-body">
          <!-- 【筛选/表单区在上】用全局 .spd-modal-filter-grid 做 2 列排布 -->
          <div class="spd-modal-filter-grid">
            <label class="required">
              <span>收货来源 <b class="required-mark" aria-hidden="true">*</b></span>
              <el-select v-model="form.sourceType" popper-class="spd-select-popper" @change="changeSourceType">
                <el-option label="采购订单收货" value="purchase_order" />
                <el-option label="临时收货" value="temporary" />
              </el-select>
            </label>
            <label class="required">
              <span>收货库房 <b class="required-mark" aria-hidden="true">*</b></span>
              <!-- 【修复·根因】收货库房下拉的第一条曾经是一个空 option
                   （label="" value=""），用户展开后第一行是空白，
                   看起来像「数据没加载出来」。
                   现在下拉里**只有真实库房**（来自
                   GET /receiving-orders/options/warehouses，
                   后端只返回 deleted=0 / status=1 / receiving_enabled=1 的库房），
                   未选择时由 placeholder「请选择收货库房」提示。
                   选中后同时回填 warehouseName（见 useReceivingOrderForm.selectWarehouse）。

                   另加两层保险：
                     1) warehouseOptions 已在数据层剔除「编码或名称为空」的行，
                        即使库房表里有 name 为空的脏数据，也不会出现空白选项；
                     2) filterable 让库房多时可直接搜索定位，
                        且 Element 会据此收敛下拉面板高度，避免面板被视口裁掉
                        （用户报的「弹窗被盖住」）。 -->
              <el-select
                v-model="form.warehouseCode"
                popper-class="spd-select-popper"
                filterable
                placeholder="请选择收货库房"
                :disabled="submitting"
                @change="selectWarehouse"
              >
                <el-option
                  v-for="warehouse in warehouseOptions"
                  :key="warehouse.warehouseCode"
                  :label="warehouse.warehouseName"
                  :value="warehouse.warehouseCode"
                />
              </el-select>
            </label>
            <label class="required">
              <span>配送商 <b class="required-mark" aria-hidden="true">*</b></span>
              <!-- 【标准化】统一改成 Element 标准 <el-select filterable allow-create>：
                   原先是「原生 input + 绝对定位 ul/li」自绘下拉，
                   与相邻 el-select 的高度 / 边框 / 清空按钮全都不一致，
                   是「排版混乱」的主要来源。现在全部走标准控件。 -->
              <el-select
                v-model="form.supplierName"
                popper-class="spd-select-popper"
                filterable
                allow-create
                default-first-option
                reserve-keyword
                clearable
                :disabled="form.sourceType === 'purchase_order'"
                placeholder="请选择或输入配送商"
                aria-label="配送商"
                @change="selectSupplier"
              >
                <el-option
                  v-for="supplier in supplierOptions"
                  :key="supplier.supplierId || supplier.supplierName"
                  :label="supplier.supplierName"
                  :value="supplier.supplierName"
                />
              </el-select>
            </label>
            <label v-if="form.sourceType === 'purchase_order'">
              <span>采购订单</span>
              <el-select v-model="form.purchaseOrderNo" popper-class="spd-select-popper" filterable data-testid="receiving-purchase-order" placeholder="请选择采购订单" @change="fillFromPurchaseOrder">
                <el-option
                  v-for="order in purchaseOrderOptions"
                  :key="order.orderNo"
                  :label="`${order.orderNo} · ${order.supplierName}`"
                  :value="order.orderNo"
                />
              </el-select>
            </label>
            <label>
              <span>收货类型</span>
              <el-select v-model="form.receivingType" popper-class="spd-select-popper" placeholder="请选择收货类型">
                <el-option v-for="option in receivingTypeOptionList" :key="option.optionId" :label="option.optionLabel" :value="option.optionValue" />
              </el-select>
            </label>
            <label class="spd-modal-filter-grid__full">
              <span>备注</span>
              <input v-model="form.remark" placeholder="填写本次收货备注" />
            </label>
          </div>

          <div class="receiving-entry-toolbar">
            <SpdButton label="新增明细" tone="primary" @click="openCreateItemDialog">
              <template #icon><Plus :size="16" /></template>
            </SpdButton>
            <SpdButton label="删除勾选" tone="danger" :disabled="!selectedItemIndexes.length" title="请先勾选明细" @click="deleteSelectedItems">
              <template #icon><Trash2 :size="16" /></template>
            </SpdButton>
            <SpdButton label="复制细单" tone="primary" :disabled="!selectedItemIndexes.length" title="请先勾选明细" @click="copySelectedItems">
              <template #icon><CopyPlus :size="16" /></template>
            </SpdButton>
            <label class="barcode-field">
              <span>商品码扫描</span>
              <input v-model="scanCode" placeholder="扫描或录入商品码" @keyup.enter="scanProduct" />
            </label>
          </div>

          <section class="receiving-detail-sheet">
            <div class="sheet-scroll">
              <!-- 【标准化·改为标准 el-table】
                   原为自绘 <table class="spd-modal-table">，问题：
                     1) 全局 styles/supply-chain/receiving-acceptance.css 给
                        .receiving-detail-sheet table 强制
                        `min-width: 1320px` + `table-layout: fixed`，
                        列宽与内容不匹配时整表被撑到 1320px，
                        弹窗内出现横向滚动条、文字被截断 —— 用户报的「样式乱」。
                     2) 自绘表格没有列宽语义，长文本（商品名 / 批号 / UDI）
                        串到相邻列，行高随内容漂移。
                     3) 表头 / 行底靠自绘 CSS 维持，和本文件另外两个弹窗里
                        已经在用的标准 el-table 不是同一套规格。

                   现在统一改成 Element Plus 标准 <el-table>：
                     - class = "ulc-table is-sticky spd-modal-el-table"
                       （与本页「验收明细」「审核入库」两个弹窗完全一致）；
                     - 不加 stripe（弹窗内列表标准：纯白行 + 保留 Hover 高亮）；
                     - 6 列：选择 | 商品 | 批号 / UDI | 生产 / 失效日期 | 数量 | 操作；
                     - 长文本列 show-overflow-tooltip，列宽由 useListColumns 统一下发；
                     - 数量列 align="right"，操作列固定右侧；
                     - **border 必加 + @header-dragend**：
                       Element Plus 的表头拖拽手柄只在启用 border 时才渲染，
                       没有 border 就不会触发拖拽，列宽就调不了；
                       列宽由 useListColumns（spd-receiving-create-items-cols-v1）
                       统一管理并持久化到 localStorage，拖一列不影响其它列。
                   弹窗内只读列表上限 6 列，本表正好 6 列，
                   次要字段（商品编码 / 明细序号 / UDI）合并进同一格的多行呈现。 -->
              <el-table
                :data="form.items"
                row-key="index"
                border
                class="ulc-table is-sticky spd-modal-el-table"
                style="width: 100%"
                :empty-text="'暂无收货明细，请点击「新增明细」按钮添加'"
                @header-dragend="(width: number, oldWidth: number, column: any) => createItemsCols.handleHeaderDragEnd(width, oldWidth, column)"
              >
                <el-table-column column-key="select" label="" align="center" fixed="left" resizable v-bind="createItemsColBinding('select')">
                  <template #default="{ $index }">
                    <input
                      v-model="selectedItemIndexes"
                      type="checkbox"
                      :value="$index"
                      :aria-label="`选择明细 ${$index + 1}`"
                    />
                  </template>
                </el-table-column>
                <el-table-column column-key="product" prop="productCode" label="商品" show-overflow-tooltip resizable v-bind="createItemsColBinding('product')">
                  <template #header><span class="ulc-th-text">商品</span></template>
                  <template #default="{ row, $index }">
                    <div class="cell-stack">
                      <span class="cell-stack__main">{{ getProductName(row.productCode) }}</span>
                      <span class="cell-stack__sub">
                        {{ row.productCode || '-' }} · 明细 {{ $index + 1 }}
                      </span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column column-key="batchUdi" prop="productionBatchNo" label="批号 / UDI" show-overflow-tooltip resizable v-bind="createItemsColBinding('batchUdi')">
                  <template #header><span class="ulc-th-text">批号 / UDI</span></template>
                  <template #default="{ row }">
                    <div class="cell-stack">
                      <span class="cell-stack__main" :class="{ 'text-muted': !row.productionBatchNo }">
                        生产批号 {{ row.productionBatchNo || '-' }}
                      </span>
                      <span class="cell-stack__sub" :class="{ 'text-muted': !row.udiCode }">
                        UDI {{ row.udiCode || '-' }}
                      </span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column column-key="dateRange" prop="productionDate" label="生产 / 失效日期" show-overflow-tooltip resizable v-bind="createItemsColBinding('dateRange')">
                  <template #header><span class="ulc-th-text">生产 / 失效日期</span></template>
                  <template #default="{ row }">
                    <div class="cell-stack">
                      <span class="cell-stack__main" :class="{ 'text-muted': !row.productionDate }">
                        生产 {{ row.productionDate || '-' }}
                      </span>
                      <span class="cell-stack__sub" :class="{ 'text-muted': !row.expireDate }">
                        失效 {{ row.expireDate || '-' }}
                      </span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column column-key="quantity" prop="quantity" label="数量（收货 / 合格 / 不合格）" align="right" resizable v-bind="createItemsColBinding('quantity')">
                  <template #header><span class="ulc-th-text">数量（收货 / 合格 / 不合格）</span></template>
                  <template #default="{ row }">
                    <div class="cell-stack cell-stack--num">
                      <span class="cell-stack__main">{{ Number(row.quantity || 0).toString() }}</span>
                      <span class="cell-stack__sub">
                        合格 {{ Number(row.qualifiedQuantity || 0).toString() }} ·
                        不合格 {{ Number(row.unqualifiedQuantity || 0).toString() }}
                      </span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column column-key="actions" label="操作" align="center" fixed="right" resizable v-bind="createItemsColBinding('actions')">
                  <template #default="{ $index }">
                    <div class="row-op-group">
                      <button type="button" class="op-link" title="编辑明细" @click="openEditItemDialog($index)">
                        <Pencil :size="14" />
                        <span>编辑</span>
                      </button>
                      <button type="button" class="op-link danger" title="删除" @click="removeItem($index)">
                        <Trash2 :size="14" />
                        <span>删除</span>
                      </button>
                    </div>
                  </template>
                </el-table-column>
                <template #empty>
                  <div class="empty-detail">
                    <EmptyState message="暂无收货明细，请点击「新增明细」按钮添加" />
                    <SpdButton label="立即新增" tone="primary" @click="openCreateItemDialog">
                      <template #icon><Plus :size="16" /></template>
                    </SpdButton>
                  </div>
                </template>
              </el-table>
            </div>
            <StatusMessage v-if="quantityMismatch" message="每条明细的合格数量与不合格数量之和必须等于收货数量" tone="error" />
          </section>
        </div>

        </template>

        <template #foot-hint>
          <span class="receiving-total">
            <span>总数量:{{ createTotals.quantity.toString() }}</span>
            <span>合格:{{ createTotals.qualifiedQuantity.toString() }}</span>
            <span>不合格:{{ createTotals.unqualifiedQuantity.toString() }}</span>
          </span>
        </template>

        <template #footer>
          <SpdButton label="取消" tone="neutral" @click="confirmCloseCreateModal">
            <template #icon><X :size="16" /></template>
          </SpdButton>
          <SpdButton v-if="!editingReceivingNo" label="保存并继续" tone="success" :disabled="submitting || quantityMismatch" @click="submitCreateAndContinue">
            <template #icon><Save :size="16" /></template>
          </SpdButton>
          <SpdButton label="保存" tone="success" :disabled="submitting || quantityMismatch" :loading="submitting" @click="submitCreate">
            <template #icon><Save :size="16" /></template>
          </SpdButton>
        </template>
      </BaseModal>
    </Teleport>

    <Teleport to="body">
      <BaseModal
        :open="showCreateModal && itemDialogVisible"
        :title="itemDialogMode === 'edit' ? '编辑收货明细' : itemDialogMode === 'copy' ? '复制收货明细' : '新增收货明细'"
        subtitle="收货验收"
        size="md"
        cancel-text="取消"
        confirm-text="保存明细"
        @close="closeItemDialog"
        @confirm="saveItemDialog"
      >
        <template #body>
        <div class="item-dialog-body">
          <div class="item-form-grid">
            <label class="required">
              <span>商品 <b class="required-mark" aria-hidden="true">*</b></span>
              <!-- 【修复·根因「选商品时弹窗被盖住」】
                   原来的商品下拉：
                     - 没有 filterable，商品有上百个时面板很长，
                       Element 的翻转（flip）逻辑算不出合适位置，
                       面板会被视口底边裁掉一半 —— 看起来就是「被盖住」；
                     - 用的是未经清洗的 products 数据，
                       若库里存在 product_name 为空的脏数据，
                       下拉第一条就是一条空白项（用户报的「第一条为空」）。
                   现在：
                     1) productOptions 已在数据层剔除「编码或名称为空」的行；
                     2) 加 filterable，支持按编码 / 名称搜索，
                        面板长度收敛，同时 Element 会重新定位避免被裁切；
                     3) popper-class="spd-select-popper" 命中全局
                        --spd-popper-z（100200）层级令牌，
                        浮层稳定浮在弹窗遮罩（≤100099）之上，可正常点选。 -->
              <el-select
                v-model="itemDraft.productCode"
                popper-class="spd-select-popper"
                filterable
                placeholder="请选择商品"
                @change="itemDraft.purchaseOrderItemId = undefined"
              >
                <el-option
                  v-for="product in productOptions"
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
            <!-- 【T1】生产 / 失效日期改用 Element Plus 中文日历。
                 value-format="YYYY-MM-DD" 与后端 ReceivingOrderService.parseDate
                 （LocalDate.parse）契约一致。 -->
            <label>
              <span>生产日期</span>
              <el-date-picker
                v-model="itemDraft.productionDate"
                type="date"
                format="YYYY-MM-DD"
                value-format="YYYY-MM-DD"
                placeholder="选择生产日期"
                clearable
                popper-class="spd-select-popper"
                class="receiving-date-picker"
              />
            </label>
            <label>
              <span>失效日期</span>
              <el-date-picker
                v-model="itemDraft.expireDate"
                type="date"
                format="YYYY-MM-DD"
                value-format="YYYY-MM-DD"
                placeholder="选择失效日期"
                clearable
                popper-class="spd-select-popper"
                class="receiving-date-picker"
              />
            </label>
            <label class="required">
              <span>收货数量 <b class="required-mark" aria-hidden="true">*</b></span>
              <input v-integer-quantity v-model.number="itemDraft.quantity" type="number" min="1" />
            </label>
            <label class="required">
              <span>合格数量 <b class="required-mark" aria-hidden="true">*</b></span>
              <input v-integer-quantity v-model.number="itemDraft.qualifiedQuantity" type="number" min="0" />
            </label>
            <label>
              <span>不合格数量</span>
              <input v-integer-quantity v-model.number="itemDraft.unqualifiedQuantity" type="number" min="0" />
            </label>
          </div>
          <StatusMessage v-if="itemDialogError" :message="itemDialogError" tone="error" />
        </div>
        </template>

        <template #footer>
          <SpdButton label="取消" tone="neutral" @click="closeItemDialog">
            <template #icon><X :size="16" /></template>
          </SpdButton>
          <SpdButton label="保存明细" tone="success" @click="saveItemDialog">
            <template #icon><Save :size="16" /></template>
          </SpdButton>
        </template>
      </BaseModal>
    </Teleport>

    <!-- ============ 查看（收货验收单详情） ============
         【标准化·修复】原来这里是自绘的 .modal-mask + .supplier-modal：
           - 弹窗被 .supplier-modal.purchase-modal 的 !important 规则接管，
             宽高与头部都不是标准规格；
           - 头部是「深色渐变 + 白字」，违反「浅底深字」原则；
           - 明细表用原生 <table> + 自定义表头，与统一列表标准表头不一致。
         现在改用标准 <el-dialog>（align-center 居中 + 标准头 + 纯白主体
         + 标准底部按钮条），明细表改用标准 .ulc-table is-sticky。

         ⚠️ class 上的 spd-unified-list 不能省：
         el-dialog 会 teleport 到 body，脱离页面的 .spd-unified-list 祖先，
         而标准表头规则是 `.spd-unified-list .ulc-table .el-table__header ...`
         —— 少了这一层，弹窗内的表格就会退回 Element Plus 默认的浅灰表头，
         与列表页的主色实底表头不一致。这里把同一个类挂到弹窗根节点上，
         让弹窗内的表格同样命中标准表头规格。 -->
    <BaseModal
      :open="detailDialogOpen"
      :title="detail?.order.receivingNo || '-'"
      subtitle="收货验收单"
      size="xl"
      body-max-height="78vh"
      body-flex
      cancel-text="关闭"
      @close="closeDetailDialog"
    >
      <template #body>

      <div class="spd-modal-split">
        <div class="spd-modal-split__form">
          <!-- 【只读摘要区】原本被摊平成表格列的抬头信息收在这里 -->
          <div class="receiving-detail-meta">
            <article>
              <span>供应商</span>
              <strong>{{ detail?.order.supplierName || '-' }}</strong>
            </article>
            <article>
              <span>入库库房</span>
              <strong>{{ detail?.order.warehouseName || '-' }}</strong>
            </article>
            <article>
              <span>状态</span>
              <strong>{{ statusLabel(detail?.order.receivingStatus ?? '') }}</strong>
            </article>
            <article>
              <span>收货时间</span>
              <strong>{{ detail?.order.receiveTime || '-' }}</strong>
            </article>
            <article><span>创建时间</span><strong>{{ detail?.order.createTime || '-' }}</strong></article>
            <article><span>修改时间</span><strong>{{ detail?.order.updateTime || '-' }}</strong></article>
          </div>

          <!-- 【筛选区在上】输入 + 查询按钮 -->
          <div class="spd-modal-filter-grid">
            <label class="spd-modal-filter-grid__full">
              <span>验收明细搜索</span>
              <el-input
                v-model="detailQuery"
                class="receiving-detail-search-input"
                placeholder="输入商品编码、商品名称、生产批号或系统批次"
                aria-label="验收明细搜索"
                clearable
                @keyup.enter="searchDetailItems"
              >
                <template #prefix><Search :size="15" /></template>
              </el-input>
            </label>
          </div>

          <div class="receiving-detail-toolbar">
            <SpdButton label="查询" :disabled="detailLoading" @click="searchDetailItems">
              <template #icon><Search :size="16" /></template>
            </SpdButton>
            <span class="receiving-detail-count">
              共 {{ detail?.total ?? 0 }} 个品种，第 {{ detail?.page ?? 1 }} / {{ Math.max(Math.ceil((detail?.total ?? 0) / Math.max(detailSize, 1)), 1) }} 页
            </span>
          </div>
        </div>

        <!-- 明细表：标准统一列表规格（.ulc-table + is-sticky 主色表头） -->
        <div class="spd-modal-split__table">
          <div ref="detailTableWrapRef" class="ulc-table-wrap receiving-dialog-table-wrap">
            <el-table
              :data="detail?.items ?? []"
              row-key="productCode"
              border
              class="ulc-table is-sticky spd-modal-el-table"
              :max-height="detailTableMaxHeight"
              style="width: 100%"
              :empty-text="'暂无验收明细'"
              @header-dragend="(width: number, oldWidth: number, column: any) => detailItemsCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <!-- 【列表精简到 6 列】原为 14 列；按决策维度合并为多行单元格 -->
              <el-table-column column-key="product" prop="productName" label="商品" resizable v-bind="detailItemsColBinding('product')">
                <template #header><span class="ulc-th-text">商品</span></template>
                <template #default="{ row }">
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productName }}</span>
                    <span class="cell-stack__sub">{{ row.productCode || '-' }} · {{ row.specModel || '-' }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="batchUdi" prop="productionBatchNo" label="批号 / UDI" resizable v-bind="detailItemsColBinding('batchUdi')">
                <template #header><span class="ulc-th-text">批号 / UDI</span></template>
                <template #default="{ row }">
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productionBatchNo || '-' }}</span>
                    <span class="cell-stack__sub">UDI {{ row.udiCode || '-' }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="dateRange" prop="productionDate" label="生产 / 有效期" resizable v-bind="detailItemsColBinding('dateRange')">
                <template #header><span class="ulc-th-text">生产 / 有效期</span></template>
                <template #default="{ row }">
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productionDate || '-' }}</span>
                    <span class="cell-stack__sub">至 {{ row.expireDate || '-' }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="quantity" prop="quantity" label="数量（收货 / 合格 / 不合格）" align="center" resizable v-bind="detailItemsColBinding('quantity')">
                <template #header><span class="ulc-th-text">数量（收货 / 合格 / 不合格）</span></template>
                <template #default="{ row }">
                  <div class="cell-stack cell-stack--num">
                    <span class="cell-stack__main">{{ row.quantity }}</span>
                    <span class="cell-stack__sub">合格 {{ row.qualifiedQuantity }} · 不合格 {{ row.unqualifiedQuantity }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="amount" prop="amount" label="单价 / 金额" align="center" resizable v-bind="detailItemsColBinding('amount')">
                <template #header><span class="ulc-th-text">单价 / 金额</span></template>
                <template #default="{ row }">
                  <div class="cell-stack cell-stack--num">
                    <span class="cell-stack__main">¥ {{ Number(row.amount ?? 0).toFixed(2) }}</span>
                    <span class="cell-stack__sub">单价 ¥ {{ Number(row.batchUnitPrice ?? 0).toFixed(2) }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="systemBatch" prop="systemBatchNo" label="系统批次" resizable v-bind="detailItemsColBinding('systemBatch')">
                <template #header><span class="ulc-th-text">系统批次</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.systemBatchNo || '待审核生成' }}</span></template>
              </el-table-column>
              <template #empty>
                <MdEmptyState text="暂无验收明细" />
              </template>
            </el-table>
          </div>

          <MdPagination
            :page="detail?.page ?? 1"
            :total-pages="Math.max(1, Math.ceil((detail?.total ?? 0) / Math.max(detailSize, 1)))"
            :total="detail?.total ?? 0"
            :size="detailSize"
            :loading="detailLoading"
            @update:page="changeDetailPage"
            @update:size="changeDetailPageSize"
          />
        </div>
      </div>
        </template>

      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="closeDetailDialog"></SpdButton>
      </template>
    </BaseModal>

    <!-- ============ 审核入库 ============
         【标准化·修复】原来这里是自绘弹窗 + 原生 <table>，
         宽 1180px / 高 78vh，验收明细被压成窄条、内部还要再滚一次，
         表头也是自定义写法（与统一列表标准表头不一致）。
         现在改为标准 <el-dialog>：
           - align-center 居中（垂直 + 水平）；
           - 宽 min(1600px, 96vw) / 高 min(88vh, 1000px)，
             验收明细整表可见，不需要表内二次滚动；
           - 明细表改用标准 .ulc-table is-sticky（主色实底 + 加粗白字表头）；
           - 底部为标准操作条（白底 + 1px 上边框 + 右对齐按钮）。 -->
    <BaseModal
      :open="approveDialogOpen"
      :title="approveDialogRow?.receivingNo || '-'"
      subtitle="审核入库"
      size="xl"
      body-max-height="82vh"
      body-flex
      cancel-text="取消"
      confirm-text="确认入库"
      :loading="approveSubmitting"
      :close-on-overlay="!approveSubmitting"
      @close="approveDialogOpen = false"
      @confirm="confirmApprove"
    >
      <template #body>

      <div class="spd-modal-split">
        <div class="spd-modal-split__form">
          <!-- 【只读摘要区】原被摊平成表格列的抬头信息收在这里 -->
          <div class="receiving-detail-meta">
            <article>
              <span>供应商</span>
              <strong>{{ approveDialogRow?.supplierName || '-' }}</strong>
            </article>
            <article>
              <span>入库库房</span>
              <strong>{{ approveDialogRow?.warehouseName || '-' }}</strong>
            </article>
            <article>
              <span>收货数量</span>
              <strong>{{ approveDialogRow?.receiveQuantity ?? '-' }}</strong>
            </article>
            <article>
              <span>入库金额</span>
              <strong>¥ {{ Number(approveDialogRow?.receiveAmount ?? 0).toFixed(2) }}</strong>
            </article>
            <article>
              <span>明细品种</span>
              <strong>{{ approveItemsTotal }}</strong>
            </article>
          </div>

          <div class="receiving-detail-toolbar">
            <span class="receiving-approve-hint">审核后仅合格数量入库；若全部不合格，系统将自动整单拒收。</span>
          </div>
        </div>

        <!-- 明细表：标准统一列表规格；整表在弹窗内一次显示，无需表内二次滚动 -->
        <div class="spd-modal-split__table">
          <div ref="approveTableWrapRef" class="ulc-table-wrap receiving-dialog-table-wrap">
            <el-table
              :data="approveItems"
              row-key="productCode"
              border
              class="ulc-table is-sticky spd-modal-el-table"
              :max-height="approveTableMaxHeight"
              style="width: 100%"
              :empty-text="'暂无验收明细'"
              @header-dragend="(width: number, oldWidth: number, column: any) => approveItemsCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <!-- 【列表精简到 6 列】原为 14 列；按决策维度合并为多行单元格 -->
              <el-table-column column-key="product" prop="productName" label="商品" resizable v-bind="approveItemsColBinding('product')">
                <template #header><span class="ulc-th-text">商品</span></template>
                <template #default="{ row }">
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productName }}</span>
                    <span class="cell-stack__sub">{{ row.productCode || '-' }} · {{ row.specModel || '-' }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="batchUdi" prop="productionBatchNo" label="批号 / UDI" resizable v-bind="approveItemsColBinding('batchUdi')">
                <template #header><span class="ulc-th-text">批号 / UDI</span></template>
                <template #default="{ row }">
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productionBatchNo || '-' }}</span>
                    <span class="cell-stack__sub">UDI {{ row.udiCode || '-' }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="dateRange" prop="productionDate" label="生产 / 有效期" resizable v-bind="approveItemsColBinding('dateRange')">
                <template #header><span class="ulc-th-text">生产 / 有效期</span></template>
                <template #default="{ row }">
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productionDate || '-' }}</span>
                    <span class="cell-stack__sub">至 {{ row.expireDate || '-' }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="quantity" prop="quantity" label="数量（收货 / 合格 / 不合格）" align="center" resizable v-bind="approveItemsColBinding('quantity')">
                <template #header><span class="ulc-th-text">数量（收货 / 合格 / 不合格）</span></template>
                <template #default="{ row }">
                  <div class="cell-stack cell-stack--num">
                    <span class="cell-stack__main">{{ row.quantity }}</span>
                    <span class="cell-stack__sub">合格 {{ row.qualifiedQuantity }} · 不合格 {{ row.unqualifiedQuantity }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="amount" prop="amount" label="单价 / 金额" align="center" resizable v-bind="approveItemsColBinding('amount')">
                <template #header><span class="ulc-th-text">单价 / 金额</span></template>
                <template #default="{ row }">
                  <div class="cell-stack cell-stack--num">
                    <span class="cell-stack__main">¥ {{ Number(row.amount ?? 0).toFixed(2) }}</span>
                    <span class="cell-stack__sub">单价 ¥ {{ Number(row.batchUnitPrice ?? 0).toFixed(2) }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column column-key="systemBatch" prop="systemBatchNo" label="系统批次" resizable v-bind="approveItemsColBinding('systemBatch')">
                <template #header><span class="ulc-th-text">系统批次</span></template>
                <template #default="{ row }"><span class="ulc-wrap-text">{{ row.systemBatchNo || '待审核生成' }}</span></template>
              </el-table-column>
              <template #empty>
                <MdEmptyState :loading="approveItemsLoading" text="暂无验收明细" />
              </template>
            </el-table>
          </div>
        </div>
      </div>

      </template>

      <template #foot-hint>
        <label class="receiving-approve-opinion">
          <span>审核意见</span>
          <el-input
            v-model.trim="approveOpinion"
            placeholder="选填，例如：外观验收合格"
            aria-label="审核意见"
            :disabled="approveSubmitting"
          />
        </label>
      </template>

      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="approveSubmitting" @click="approveDialogOpen = false">
          <template #icon><X :size="16" /></template>
        </SpdButton>
        <SpdButton label="确认入库" tone="primary" :disabled="approveSubmitting" :loading="approveSubmitting" @click="confirmApprove">
          <template #icon><CheckCircle2 :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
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
