<script setup lang="ts">
import { useAuthStore } from '../../stores/auth'
import CatalogCreateEditor from "../../components/master-data/CatalogCreateEditor.vue"
import { catalogAdditionalColumns, displayCatalogAdditionalField } from "../../config/catalogAdditionalFields"
import { computed, nextTick, onActivated, onDeactivated, onMounted, onUnmounted, ref, watch } from 'vue'
import { usePersistentSelection } from '../../composables/usePersistentSelection'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { AlertTriangle, ArrowRight, Ban, CheckCircle2, ChevronDown, ClipboardCheck, Clock3, Columns3, Download, Eraser, FileDown, FileUp, ListFilter, Plus, Search, Send, Sparkles, Undo2, Upload, UserRound, XCircle } from '@lucide/vue'
import { ElIcon } from 'element-plus'
import {
  Check,
  Close,
  FolderOpened,
  Postcard,
  Select as SelectIcon,
  View
} from '@element-plus/icons-vue'
import PendingProductQualificationAttachments from '../../components/catalog/PendingProductQualificationAttachments.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import EmptyState from '../../components/common/EmptyState.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import { usePendingProductBatchApproval } from '../../composables/usePendingProductBatchApproval'
import { usePendingProductCreateForm } from '../../composables/usePendingProductCreateForm'
import { usePendingProductImportExport } from '../../composables/usePendingProductImportExport'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { formatDateTime } from '../../utils/dateTime'
import {
  approvalRiskLabels,
  approvalWideField
} from '../../composables/usePendingProductCatalogDisplay'
import { usePendingProductCatalogNavigation } from '../../composables/usePendingProductCatalogNavigation'
import { usePendingProductCatalogPagination } from '../../composables/usePendingProductCatalogPagination'
import {
  fetchPendingProductApplications,
  fetchPendingProductApplicationDetail,
  fetchPendingProductPartnerOptions,
  fetchPendingProductSourceDetail,
  fetchPendingProductSourceProducts,
  batchApprovePendingProductApplications,
  toPendingProductPayload,
  type PendingProductApplicationRow,
  type PendingProductQuery,
  type PendingProductSourceRow,
  type PendingProductTypeCount
} from '../../api/pendingProductApplications'
import type { PartnerOption } from '../../api/masterData'
import { useNotify, notifyError } from '../../composables/useNotify'
import { useCatalogApprovalRefreshStore } from '../../stores/catalogApprovalRefresh'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()


const route = useRoute()
const router = useRouter()
const catalogAuth = useAuthStore()
const canWriteCatalog = computed(() => catalogAuth.canWrite('pending-product-catalog'))
const refreshStore = useCatalogApprovalRefreshStore()
const catalogQuery = ref({ ...route.query })
const active = ref(true)
let needsReload = true
let requestVersion = 0
let scrollPosition = 0
watch(() => route.fullPath, () => {
  if (route.name === 'pending-product-catalog') catalogQuery.value = { ...route.query }
})
const importMenuRef = ref<HTMLDetailsElement | null>(null)
const qualificationApplicationNo = ref('')
const qualificationModalOpen = ref(false)
const { selectType, selectScope, selectMineStatus } = usePendingProductCatalogNavigation({ route, router })

const approvalTypes = [
  {
    key: 'new',
    label: '新品准入',

    description: '审核新商品首次进入医院目录的准入资料、价格、资质与仓储属性。',
    columns: ['商品基础信息', '供应商资质', '注册证有效期', '采购价', '是否定数管理']
  },
  {
    key: 'change',
    label: '信息变更',

    description: '审核已入库商品的名称、规格、单位、厂家、供应商等字段变更。',
    columns: ['变更字段', '变更前', '变更后', '变更原因', '影响范围']
  },
  {
    key: 'qualification',
    label: '资质更新',

    description: '审核注册证、生产许可证、经营许可证、授权文件等资质材料更新。',
    columns: ['资质类型', '原有效期', '新有效期', '附件数量', '到期风险']
  },
  {
    key: 'price',
    label: '价格调整',
    description: '审核医院目录商品采购价调整及变更原因。',
    columns: ['商品信息', '原采购价', '新采购价', '变更原因']
  },
  {
    key: 'disable',
    label: '停用申请',
    description: '审核启用商品的停用申请及影响范围。',
    columns: ['商品信息', '当前状态', '停用原因']
  }
]

const activeTypeKey = computed(() => {
  const value = typeof catalogQuery.value.type === 'string' ? catalogQuery.value.type : 'new'
  return approvalTypes.some((item) => item.key === value) ? value : 'new'
})
const activeScope = computed(() => {
  const value = typeof catalogQuery.value.scope === 'string' ? catalogQuery.value.scope : 'todo'
  return value === 'mine' || value === 'handled' ? value : 'todo'
})
const mineStatusOptions = [
  {
    key: 'pending',
    label: '待审批目录',
    description: '查看当前用户发起且仍在初审或复审中的审批单据。'
  },
  {
    key: 'returned',
    label: '退回修改目录',
    description: '查看被退回修改、需要补充资料后重新提交的审批单据。'
  },
  {
    key: 'approved',
    label: '审批通过目录',
    description: '查看当前用户发起且已经审批通过的单据。'
  }
]
const activeMineStatus = computed(() => {
  const value = typeof catalogQuery.value.mineStatus === 'string' ? catalogQuery.value.mineStatus : 'pending'
  return mineStatusOptions.some((item) => item.key === value) ? value : 'pending'
})
const activeMineOption = computed(
  () => mineStatusOptions.find((item) => item.key === activeMineStatus.value) ?? mineStatusOptions[0]
)

const onlyRequired = ref(false)
const pendingRequiredFields = [
  { key: 'productName', label: '商品名称' },
  { key: 'specModel', label: '规格型号' },
  { key: 'unit', label: '基本单位' }
] as const
const missingRequired = computed(() =>
  pendingRequiredFields.filter(field => !String(createForm[field.key] ?? '').trim())
)
const requiredProgress = computed(() => `${pendingRequiredFields.length - missingRequired.value.length}/${pendingRequiredFields.length} 已填写`)
const requiredHint = computed(() => missingRequired.value.length
  ? `还差：${missingRequired.value.map(field => field.label).join('、')}`
  : '必填项已全部填写')

const activeType = computed(() => approvalTypes.find((item) => item.key === activeTypeKey.value) ?? approvalTypes[0])
const isReturnedMineDirectory = computed(() => activeScope.value === 'mine' && activeMineStatus.value === 'returned')

const rows = ref<PendingProductApplicationRow[]>([])
const typeCounts = ref<PendingProductTypeCount[]>([])
const loading = ref(false)
const error = ref('')
const keyword = ref('')
/** 申请类型筛选：与左侧审批队列联动 */
const approvalTypeFilter = ref('')
const approvalStatusFilter = ref('')
const approvalStatusOptions = ref<string[]>([])
const message = ref('')
const showCreateModal = ref(false)
const totalItems = ref(0)
const selectedNos = ref<string[]>([])
/** 跨分页勾选状态保留（纯状态记录，不改动表格属性/样式） */
const persistentSelection = usePersistentSelection<string>()
const appliedApprovalQuery = ref<PendingProductQuery | null>(null)
const {
  createForm,
  createAttachments,
  createAttachmentPreviews,
  attachmentInput,
  resetCreateForm: resetPendingCreateForm,
  handleCreateAttachments,
  removeCreateAttachment,
  submitCreateForm
} = usePendingProductCreateForm({
  message,
  showCreateModal,
  reload: loadApplications
})

const manufacturerOptions = ref<PartnerOption[]>([])
const supplierOptions = ref<PartnerOption[]>([])
const sourceKeyword = ref('')
const sourceRows = ref<PendingProductSourceRow[]>([])
const sourceLoading = ref(false)
const sourceSelected = ref(false)
const isNewApplication = computed(() => createForm.applicationType === '新品准入')
const canEditInformation = computed(() => isNewApplication.value || createForm.applicationType === '信息变更')
const canEditQualification = computed(() => canEditInformation.value || createForm.applicationType === '资质更新')

async function searchSourceProducts() {
  if (isNewApplication.value) return
  sourceLoading.value = true
  try {
    const page = await fetchPendingProductSourceProducts(sourceKeyword.value)
    sourceRows.value = page.rows
  } catch (err) {
    // 请求失败统一以 Element Plus message 抛出，不在页面上内联渲染
    notifyError(err instanceof Error ? err.message : '医院目录商品搜索失败')
    sourceRows.value = []
  } finally {
    sourceLoading.value = false
  }
}

async function selectSourceProduct(row: PendingProductSourceRow) {
  try {
    const type = createForm.applicationType
    const detail = await fetchPendingProductSourceDetail(row.productCode)
    Object.assign(createForm, toPendingProductPayload(detail), {
      applicationType: type,
      qualificationAttachmentCount: 0
    })
    sourceSelected.value = true
    sourceKeyword.value = `${row.productCode} ${row.productName}`
    sourceRows.value = []
  } catch (err) {
    // 请求失败统一以 Element Plus message 抛出，不在页面上内联渲染
    notifyError(err instanceof Error ? err.message : '医院目录商品详情加载失败')
  }
}

async function loadPartnerOptions() {
  try {
    const options = await fetchPendingProductPartnerOptions()
    manufacturerOptions.value = options.manufacturers
    supplierOptions.value = options.suppliers
  } catch (err) {
    console.error('厂家与供应商选项加载失败', err)
    manufacturerOptions.value = []
    supplierOptions.value = []
  }
}

function triggerAttachmentPicker() {
  const input = attachmentInput.value as HTMLInputElement | null
  if (!input || input.disabled) return
  input.click()
}

function resetCreateFormAndHelpers() {
  resetPendingCreateForm()
  sourceKeyword.value = ''
  sourceRows.value = []
  sourceSelected.value = false
  onlyRequired.value = false
}

async function openCreateModal() {
  notify.success('')
  resetCreateFormAndHelpers()
  showCreateModal.value = true
  sourceSelected.value = true
  await loadPartnerOptions()
}

function handleImportMenuToggle(e: Event) {
  /* 关闭其他打开的 menu（虽然这里只有一个，但保持模式一致） */
  if ((e.target as HTMLDetailsElement).open) {
    const all = document.querySelectorAll('.import-menu')
    all.forEach((el) => { if (el !== e.target) (el as HTMLDetailsElement).open = false })
  }
}

function handleOutsideClick(e: MouseEvent) {
  if (!importMenuRef.value) return
  if (!importMenuRef.value.contains(e.target as Node)) {
    importMenuRef.value.open = false
  }
}

function examplePendingForm(manufacturer?: PartnerOption, supplier?: PartnerOption) {
  return {
    productName: '一次性使用无菌注射器',
    genericName: '一次性使用无菌注射器',
    aliasName: '无菌注射器',
    specModel: '5ml 带针',
    brand: '示例品牌',
    manufacturerName: manufacturer?.name || '',
    supplierName: supplier?.name || '',
    unit: '支',
    purchasePrice: 0.85,
    retailPrice: 1.2,
    minPurchaseQty: 100,
    purchaseUnit: '包',
    conversionRate: 100,
    purchasePackageQty: 1000,
    udiCode: '06971234567890',
    registrationNo: '国械注准20250000001',
    registrationExpireDate: '2030-12-31',
    productionLicenseNo: manufacturer?.licenseNo || '',
    businessLicenseNo: supplier?.businessLicenseNo || '',
    contractCode: 'HT2026-001',
    firstCategory: '医疗耗材',
    secondCategory: '注射穿刺类',
    thirdCategory: '注射器',
    tenderSubCode: 'ZC2026-001',
    storageCondition: '常温',
    additionalFields: {
      materialCategory: '注射类耗材',
      hisProductCode: 'HIS-SYR-5ML',
      financeCategory1: '低值耗材',
      settlementTerm: '月结',
      productRemark: '示例数据，提交前请按实际商品修改'
    },
    changeReason: '示例数据，提交前请按实际商品修改'
  }
}

function fillExampleCreateForm() {
  if (!showCreateModal.value) return
  const manufacturer = manufacturerOptions.value.find(item => item.status === 1)
  const supplier = supplierOptions.value.find(item => item.status === 1)
  Object.assign(createForm, examplePendingForm(manufacturer, supplier))
  sourceSelected.value = true
  sourceRows.value = []
  sourceKeyword.value = ''
  createAttachments.value = []
  createForm.qualificationAttachmentCount = 0
  notify.success('已填写示例数据，请按实际商品修改后提交')
}

function clearCreateForm() {
  if (!showCreateModal.value) return
  resetCreateFormAndHelpers()
  notify.success('已清空新增表单')
}

async function handleCreateSubmit() {
  if (!isNewApplication.value && !sourceSelected.value) {
    notify.warning('请先搜索并选择医院目录商品')
    return
  }
  if (missingRequired.value.length) {
    notify.warning(`请填写必填项：${missingRequired.value.map(field => field.label).join('、')}`)
    return
  }
  try {
    await submitCreateForm()
  } catch (err) {
    const text = err instanceof Error ? err.message : ''
    if (text.includes('商品目录已存在')) {
      // 重复目录：只弹一条 Element Plus message，
      // 弹窗保持打开，用户可以直接改字段再提交。
      notify.warning('该商品目录已存在，请核对后修改或直接使用现有目录')
    } else if (text.includes('附件上传失败')) {
      // 附件上传失败：submitCreateForm 内部已用 notifyWarning 抛出具体原因，
      // 这里不再重复弹一次错误，避免同一错误弹两条。
    } else {
      // 其余失败统一以 Element Plus message 抛出，不在页面上内联渲染。
      if (text) notify.error(text)
    }
  }
}

const {
  importInput,
  downloadTemplate,
  handleImportFile,
  exportRows
} = usePendingProductImportExport({
  exportParams: () => appliedApprovalQuery.value,
  message,
  error,
  reload: loadApplications
})

const typeCountMap = computed(() => new Map(typeCounts.value.map((item) => [item.key, item.count])))

const taskGroups = computed(() => [
  {
    label: '待我审批',
    count: approvalTypes.reduce((total, item) => total + (typeCountMap.value.get(item.key) ?? 0), 0),
    icon: Clock3,
    tone: 'orange',
    children: approvalTypes.map((item) => ({
      ...item,
      count: typeCountMap.value.get(item.key) ?? 0,
      mineStatus: ''
    }))
  },
  {
    label: '我发起的',
    count:
      (typeCountMap.value.get('mine-pending') ?? 0) +
      (typeCountMap.value.get('mine-returned') ?? 0) +
      (typeCountMap.value.get('mine-approved') ?? 0),
    icon: UserRound,
    tone: 'blue',
    scope: 'mine',
    children: mineStatusOptions.map((item) => ({
      ...item,
      count: typeCountMap.value.get(`mine-${item.key}`) ?? 0,
      mineStatus: item.key
    }))
  },
  {
    label: '已处理/抄送',
    count: typeCountMap.value.get('handled') ?? 0,
    icon: CheckCircle2,
    tone: 'green',
    scope: 'handled'
  }
])

function onApprovalRowSelect(selection: PendingProductApplicationRow[], row: PendingProductApplicationRow) {
  const selected = selection.some(item => item.no === row.no)
  persistentSelection.toggle(row.no, selected)
  selectedNos.value = persistentSelection.codes.value
}

/** 把 `selectedNos` 的状态回灌到表格勾选列 */
function syncTableSelection() {
  const table = approvalTableRef.value
  if (!table) return
  table.clearSelection()
  if (selectedNos.value.length) {
    const visible = filteredRows.value
    visible.forEach((row) => {
      if (selectedNos.value.includes(row.no)) table.toggleRowSelection(row, true)
    })
  }
}

watch([selectedNos, rows], () => {
  nextTick(syncTableSelection)
}, { flush: 'post' })

const { currentPage, pageSize, changePage, changePageSize, resetPage } =
  usePendingProductCatalogPagination({
    totalItems,
    reload: loadApplications
  })

function onApprovalSelectAll(selection: PendingProductApplicationRow[]) {
  persistentSelection.syncVisible(filteredRows.value.map(row => row.no), selection.map(row => row.no))
  selectedNos.value = persistentSelection.codes.value
}

const {
  batchApproveLoading,
  showBatchApproveModal,
  batchApproveAction,
  batchApproveOpinion,
  batchApproveError,
  uncertainNos,
  checkingStatuses,
  checkedStatuses,
  checkBatchStatuses,
  openBatchApprove,
  confirmBatchApprove
} = usePendingProductBatchApproval({
  selectedNos,
  error,
  message,
  batchApprove: batchApprovePendingProductApplications,
  readStatus: fetchPendingProductApplicationDetail,
  reload: loadApplications
})

// ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
// 固定列（不允许隐藏）：审批单号、商品名称 / 规格、操作
const APPROVAL_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'no', label: '审批单号', width: 150, visible: true, weight: 3, minWidth: 120, maxWidth: 220 },
  { key: 'product', label: '商品名称', width: 200, visible: true, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'genericName', label: '商品通用名', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 220 },
  { key: 'aliasName', label: '商品别名', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 220 },
  { key: 'type', label: '申请类型', width: 110, visible: true, weight: 3, minWidth: 90, maxWidth: 160 },
  { key: 'applicant', label: '申请人', width: 100, visible: true, weight: 3, minWidth: 85, maxWidth: 160 },
  { key: 'time', label: '提交时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'updateTime', label: '修改时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'productCode', label: '商品编码', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'supplier', label: '供应商', width: 160, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'manufacturer', label: '厂家', width: 160, visible: true, weight: 4, minWidth: 130, maxWidth: 260 },
  { key: 'registrationNo', label: '注册证号', width: 160, visible: true, weight: 4, minWidth: 130, maxWidth: 240 },
  { key: 'contractCode', label: '合同编码', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'firstCategory', label: '一级分类', width: 110, visible: true, weight: 3, minWidth: 90, maxWidth: 160 },
  { key: 'secondCategory', label: '二级分类', width: 110, visible: true, weight: 3, minWidth: 90, maxWidth: 160 },
  { key: 'thirdCategory', label: '三级分类', width: 110, visible: true, weight: 3, minWidth: 90, maxWidth: 160 },
  { key: 'volumeBased', label: '是否带量', width: 100, visible: true, weight: 2, minWidth: 85, maxWidth: 140 },
  { key: 'centralized', label: '是否集采', width: 100, visible: true, weight: 2, minWidth: 85, maxWidth: 140 },
  { key: 'domestic', label: '是否国产', width: 100, visible: true, weight: 2, minWidth: 85, maxWidth: 140 },
  { key: 'chargeable', label: '是否收费', width: 100, visible: true, weight: 2, minWidth: 85, maxWidth: 140 },
  { key: 'keyMonitored', label: '重点监控', width: 100, visible: true, weight: 2, minWidth: 85, maxWidth: 140 },
  { key: 'purchasePrice', label: '采购价', width: 100, visible: true, weight: 2, minWidth: 85, maxWidth: 140 },
  { key: 'udiCode', label: 'UDI 编码', width: 160, visible: true, weight: 4, minWidth: 130, maxWidth: 240 },
  { key: 'risk', label: '风险标签', width: 160, visible: true, weight: 4, minWidth: 130, maxWidth: 240 },
  { key: 'wait', label: '节点 / 等待', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 190 },
  { key: 'changeSummary', label: '变更记录', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 300 },
  /* 操作列：三个动作按钮（资质阅览 / 查看 / 审批）必须完整显示、不被截断。
     之前 minWidth 只有 250px，在「大」字号档位（18px）下按钮总宽度（约 295px，
     含单元格左右内边距）会超过列宽，最后一个按钮被表格右缘裁掉。
     现在：
       - 放宽下限到 340px，保证任何字号档位都放得下；
       - **去掉 maxWidth 上限**，允许用户继续拉宽该列（用户明确要求不限制最大宽度）；
       - 保留 fill: true —— 空间富余时该列吃掉右侧空白，表格始终 100% 铺满，
         且列宽永不低于 minWidth（Element Plus 的 flex 列按 minWidth 兜底）。 */
  ...catalogAdditionalColumns,
  { key: 'actions', label: '操作', width: 340, visible: true, fill: true, minWidth: 340 }
]

const approvalCols = useListColumns({
  storageKey: 'spd-pending-product-approval-cols-v1',
  defaults: APPROVAL_COL_DEFAULTS,
  fitMode: 'hybrid',
  // 预留勾选列宽度（<el-table-column type="selection" width="48" />）：
  // 该列不在列配置里，但会占用表格宽度，必须先扣掉，
  // 否则数据列按完整容器宽度分配，把表格顶出横向滚动条。
  reservedWidth: 48,
  // 单列宽度上限：默认 560px 对「操作」列偏紧（用户要能继续拉宽），
  // 这里放宽到 900px。
  maxWidth: 900
})

const batchLeadingWidths = {
  type: 108, applicant: 78, time: 168, productCode: 112, supplier: 125, purchasePrice: 82, risk: 120
}
const batchLeadingColumns = Object.keys(batchLeadingWidths) as Array<keyof typeof batchLeadingWidths>
const batchColumns = [
  ...batchLeadingColumns.map(key => ({
    ...APPROVAL_COL_DEFAULTS.find(column => column.key === key)!,
    width: batchLeadingWidths[key]
  })),
  ...APPROVAL_COL_DEFAULTS.filter(column =>
    !['no', 'product', 'actions'].includes(column.key) && !Object.hasOwn(batchLeadingWidths, column.key)
  )
]
const batchActionText = computed(() => ({
  approve: '通过', return: '退回修改', reject: '驳回'
}[batchApproveAction.value]))

const selectedApprovalRows = ref(new Map<string, PendingProductApplicationRow>())
watch([selectedNos, rows], ([numbers, visibleRows]) => {
  const selected = new Set(numbers)
  const next = new Map(selectedApprovalRows.value)
  for (const no of next.keys()) {
    if (!selected.has(no)) next.delete(no)
  }
  for (const row of visibleRows) {
    if (selected.has(row.no)) next.set(row.no, row)
  }
  selectedApprovalRows.value = next
})
const batchRows = computed(() => selectedNos.value.map(no => ({
  no,
  row: selectedApprovalRows.value.get(no)
})))

function batchApprovalCell(row: PendingProductApplicationRow, key: string) {
  switch (key) {
    case 'type': return row.type
    case 'time': return approvalTimeText(row)
    case 'createTime': return formatDateTime(row.createTime)
    case 'updateTime': return formatDateTime(row.updateTime)
    case 'changeSummary': return row.changeSummary || '-'
    default: return approvalWideField(row, key)
  }
}

const isColVisible = (key: string) => approvalCols.isColumnVisible(key)
const sortableColumns = new Map(APPROVAL_COL_DEFAULTS
  .filter(column => column.key !== 'actions')
  .map(column => [column.key, column.label]))
type SortOrder = 'ascending' | 'descending'
const sortOrders: (SortOrder | null)[] = ['ascending', 'descending', null]
const requestedSortKey = computed(() => {
  const { sort, order } = catalogQuery.value
  return typeof sort === 'string' && sortableColumns.has(sort) && (order === 'asc' || order === 'desc') ? sort : ''
})
const sortKey = computed(() => isColVisible(requestedSortKey.value) ? requestedSortKey.value : '')
const sortDirection = computed(() => catalogQuery.value.order === 'asc' ? 'asc' : 'desc')
const tableSort = computed<{ prop: string; order: SortOrder }>(() => ({
  prop: sortKey.value || 'time',
  order: sortKey.value && sortDirection.value === 'asc' ? 'ascending' : 'descending'
}))
const sortAnnouncement = ref('')
const approvalColBinding = (key: string) => ({
  ...approvalCols.columnBinding(key),
  ...(sortableColumns.has(key) ? { prop: key, sortable: 'custom' as const, sortOrders } : {})
})

/** 操作列固定：出现横向滚动条时才固定右侧 */
const approvalActionFix = useActionColumnFix()
const approvalActionFixed = computed(() => approvalActionFix.actionFixedBinding.value)
const approvalTableRef = approvalCols.tableRef
const fillHeightApproval = useFillHeightTable({ tableRef: approvalTableRef })
let syncingTableSort = false

function updateSortQuery(key?: string, order?: 'asc' | 'desc') {
  if (route.name !== 'pending-product-catalog') return
  const query = { ...route.query }
  delete query.sort
  delete query.order
  if (key && order) {
    query.sort = key
    query.order = order
  }
  void router.push({ name: 'pending-product-catalog', query })
}

function clearApprovalSort() {
  updateSortQuery()
}

function onApprovalSortChange({ prop, order }: { prop: string; order: SortOrder | null }) {
  if (syncingTableSort || !sortableColumns.has(prop)) return
  if (!order && !sortKey.value && prop === 'time') {
    updateSortQuery(prop, 'asc')
    return
  }
  if (!order) clearApprovalSort()
  else updateSortQuery(prop, order === 'ascending' ? 'asc' : 'desc')
}

watch([tableSort, approvalTableRef, () => isColVisible(tableSort.value.prop)], () => {
  const table = approvalTableRef.value
  if (!table) return
  syncingTableSort = true
  try {
    const { prop, order } = tableSort.value
    if (isColVisible(prop)) table.sort(prop, order)
    else table.clearSort()
  } finally {
    syncingTableSort = false
  }
}, { flush: 'post' })

watch([requestedSortKey, sortKey], ([requested, visible]) => {
  if (requested && !visible && route.name === 'pending-product-catalog') {
    const query = { ...route.query }
    delete query.sort
    delete query.order
    void router.replace({ name: 'pending-product-catalog', query })
  }
}, { immediate: true })
watch(approvalTableRef, (el) => {
  if (el) approvalActionFix.observe(el)
}, { immediate: true })

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const approvalColSettingsAnchorRef = ref<HTMLElement | null>(null)
const approvalColSettingsPopRef = ref<HTMLElement | null>(null)
const approvalColSettingsPop = useColSettingsPopover({
  open: approvalCols.settingsOpen,
  anchorRef: approvalColSettingsAnchorRef,
  popRef: approvalColSettingsPopRef
})

/** 提交时间统一输出 YYYY-MM-DD HH:MM:SS */
function approvalTimeText(row: PendingProductApplicationRow) {
  return formatDateTime(row.time)
}

/** 重置筛选条件 */
function resetApprovalFilter() {
  keyword.value = ''
  approvalStatusFilter.value = ''
  approvalTypeFilter.value = ''
  applyApprovalFilter()
}

function applyApprovalFilter() {
  selectedNos.value = []; persistentSelection.clear()
  currentPage.value = 1
  void loadApplications()
}

/** 申请类型状态条配色 */
function approvalTypeChipTone(type: string): SpdStatusChipTone {
  const map: Record<string, SpdStatusChipTone> = {
    新品准入: 'primary',
    信息变更: 'info',
    资质更新: 'warning',
    价格调整: 'success',
    停用申请: 'danger'
  }
  return map[type] ?? 'neutral'
}

/** 风险标签状态条色调 */
function approvalRiskChipTone(label: string): SpdStatusChipTone {
  if (label.includes('临期') || label.includes('价格') || label.includes('库房') || label.includes('重点')) return 'warning'
  if (label.includes('冷链') || label.includes('高值')) return 'danger'
  if (label.includes('变更')) return 'info'
  return 'success'
}

/** 审批节点状态条色调 */
function approvalStatusChipTone(tone?: string): SpdStatusChipTone {
  const map: Record<string, SpdStatusChipTone> = {
    orange: 'warning',
    blue: 'info',
    red: 'danger',
    green: 'success'
  }
  return map[tone ?? ''] ?? 'neutral'
}

/** 服务端已按 approvalStep 过滤，这里不再重复按行状态过滤。 */
const filteredRows = computed(() => rows.value)

/** 本地过滤后的总数（状态筛选不改变分页总数口径） */
const displayTotal = computed(() => totalItems.value)

async function loadApplications() {
  if (!active.value || route.name !== 'pending-product-catalog') { needsReload = true; return }
  const request = ++requestVersion
  loading.value = true
  error.value = ''

  try {
    const query: PendingProductQuery = {
      type: activeTypeKey.value,
      scope: activeScope.value,
      keyword: keyword.value,
      mineStatus: activeMineStatus.value,
      approvalStep: approvalStatusFilter.value,
      applicationTypeFilter: approvalTypeFilter.value,
      ...(sortKey.value && { sortBy: sortKey.value, sortDirection: sortDirection.value })
    }
    const data = await fetchPendingProductApplications({ ...query, page: currentPage.value, size: pageSize.value })
    if (request !== requestVersion || !active.value) return
    const lastPage = Math.max(1, Math.ceil(data.total / pageSize.value))
    if (currentPage.value > lastPage) {
      currentPage.value = lastPage
      await loadApplications()
      return
    }
    needsReload = false
    appliedApprovalQuery.value = query
    rows.value = data.rows
    typeCounts.value = data.summary?.typeCounts ?? data.typeCounts
    totalItems.value = data.total
    const { prop, order } = tableSort.value
    sortAnnouncement.value = `已按${sortableColumns.get(prop)}${order === 'ascending' ? '升序' : '降序'}排列，共 ${data.total} 条`
    approvalStatusOptions.value = data.summary?.statusOptions ?? []
  } catch (err) {
    if (request !== requestVersion || !active.value) return
    needsReload = true
    rows.value = []
    typeCounts.value = []
    totalItems.value = 0
    const text = err instanceof Error ? err.message : '待审批目录加载失败'
    error.value = text
    // 加载失败统一以 Element Plus message 播报；
    // 表格空态只保留占位说明，不再内联渲染错误提示条。
    notify.error(text)
  } finally {
    if (request === requestVersion) loading.value = false
  }
}

function rowPrimaryActionLabel() {
  if (isReturnedMineDirectory.value) return '修改'
  if (activeScope.value !== 'todo') return '查看'
  return '审批'
}

/**
 * 页面模式：
 * - 'view'  ：纯查看。信息只读展示，不允许任何修改，也不出现审批动作按钮。
 * - 'approve'：审批。可以按权限内联编辑字段，也可以执行通过 / 退回 / 驳回。
 *
 * 用户诉求：「查看是不允许修改的，是把信息展示出来看」。
 * 因此「查看」按钮必须带 mode=view，「审批」按钮带 mode=approve，
 * 否则审批员点「查看」时页面会直接进入可编辑态。
 */
const pageMode = computed<'view' | 'approve'>(() =>
  route.query.mode === 'view' ? 'view' : 'approve'
)

/** 是否为纯查看模式 */
const isViewOnly = computed(() => pageMode.value === 'view')

function rowDetailRoute(row: PendingProductApplicationRow) {
  return {
    name: 'pending-product-approval-detail',
    params: { applicationNo: row.no },
    query: { ...catalogQuery.value, mode: 'view' }
  }
}

function rowEditRoute(row: PendingProductApplicationRow) {
  return {
    name: 'pending-product-approval-detail',
    params: { applicationNo: row.no },
    query: { ...catalogQuery.value, mode: 'approve', ...(isReturnedMineDirectory.value ? { edit: '1' } : {}) }
  }
}

onMounted(() => {
  void loadApplications()
  document.addEventListener('click', handleOutsideClick)
})
watch([activeTypeKey, activeScope, activeMineStatus, sortKey, sortDirection], (next, previous) => {
  resetPage()
  if (next.slice(0, 3).some((value, index) => value !== previous[index])) {
    selectedNos.value = []; persistentSelection.clear()
    approvalStatusFilter.value = ''
    approvalTypeFilter.value = ''
  }
  void loadApplications()
})
watch([keyword, approvalStatusFilter], () => { selectedNos.value = []; persistentSelection.clear() })
watch(() => refreshStore.applicationsVersion, () => {
  needsReload = true
  if (active.value && route.name === 'pending-product-catalog' && !batchApproveLoading.value) void loadApplications()
})
onBeforeRouteLeave(() => {
  if (batchApproveLoading.value) return false
  scrollPosition = document.querySelector('.spd-content')?.scrollTop ?? 0
})
onActivated(async () => {
  active.value = true
  if (needsReload && !loading.value) await loadApplications()
  await nextTick()
  if (!active.value || route.name !== 'pending-product-catalog') return
  const container = document.querySelector('.spd-content')
  if (container) container.scrollTop = scrollPosition
})
onDeactivated(() => {
  active.value = false
  requestVersion++
  if (loading.value) needsReload = true
  loading.value = false
})
onUnmounted(() => document.removeEventListener('click', handleOutsideClick))
</script>

<template>
  <section class="approval-page spd-unified-list">
    <MdPageHeader
      title="待审批目录"
      :loading="loading"
      @refresh="loadApplications"
    />

    <div class="approval-workspace">
      <aside class="approval-sidebar-card">
        <div class="approval-sidebar-title">
          <ClipboardCheck :size="22" />
          <div>
            <h3>审批队列</h3>
            <p>按处理责任和任务类型筛选。</p>
          </div>
        </div>

        <div class="approval-task-list">
          <section v-for="group in taskGroups" :key="group.label" class="approval-task-group">
            <button
              v-if="group.scope"
              type="button"
              class="approval-task-item scope-button"
              :class="[group.tone, { active: activeScope === group.scope }]"
              @click="selectScope(group.scope)"
            >
              <div>
                <component :is="group.icon" :size="18" />
                <span>{{ group.label }}</span>
              </div>
              <strong>{{ group.count }}</strong>
            </button>
            <div v-else class="approval-task-item" :class="group.tone">
              <div>
                <component :is="group.icon" :size="18" />
                <span>{{ group.label }}</span>
              </div>
              <strong>{{ group.count }}</strong>
            </div>

            <div v-if="group.children" class="approval-sub-list">
              <button
                v-for="child in group.children"
                :key="child.key"
                type="button"
                :class="{ active: group.scope === 'mine' ? child.mineStatus === activeMineStatus && activeScope === 'mine' : child.key === activeTypeKey && activeScope === 'todo' }"
                @click="group.scope === 'mine' ? selectMineStatus(child.mineStatus) : selectType(child.key)"
              >
                <span>{{ child.label }}</span>
                <em>{{ child.count }}</em>
              </button>
            </div>
          </section>
        </div>
      </aside>

      <main class="approval-list-card">
        <!-- 【说明】原先这里渲染 <StatusMessage :message="message" />，
             把「新增成功 / 导入结果 / 批量审批结果」直接显示在页面上。
             现在这些结果统一改为 Element Plus message 弹层提示
             （见 composables/useNotify.ts 的 notifySuccess / notifyError），
             不再占用页面布局、也不会把内容挤到列表上方。 -->

        <!-- 筛选区：统一使用 SpdFilterBar（与全站筛选标准规则一致）
             「审批单号 / 商品名称」在服务端就是**一个** keyword 参数，
             因此这里只渲染一个输入框（而不是两个叠在一起的框），
             外观与旁边的 el-select 完全一致（等高、同圆角、同边框色）。 -->
        <SpdFilterBar @submit="currentPage = 1; loadApplications()" @reset="resetApprovalFilter">
          <label>
            <span>审批单号 / 商品名称</span>
            <input
              v-model.trim="keyword"
              class="md-input approval-keyword-input"
              type="text"
              placeholder="输入审批单号、商品名称、通用名或别名"
              aria-label="审批单号或商品名称"
              autocomplete="off"
            />
          </label>
          <label>
            <span>申请类型</span>
            <el-select
              v-model="approvalTypeFilter"
              placeholder="全部类型"
              clearable
              popper-class="spd-select-popper"
              aria-label="申请类型"
              @change="applyApprovalFilter"
            >
              <el-option
                v-for="item in approvalTypes"
                :key="item.key"
                :label="item.label"
                :value="item.key"
              />
            </el-select>
          </label>
          <label>
            <span>审批状态</span>
            <el-select v-model="approvalStatusFilter" placeholder="全部状态" clearable popper-class="spd-select-popper" aria-label="审批状态">
              <el-option v-for="option in approvalStatusOptions" :key="option" :label="option" :value="option" />
            </el-select>
          </label>
        </SpdFilterBar>

        <MdDataTableCard>
          <template #toolbar>
            <div class="md-table-toolbar-main">
              <template v-if="activeScope === 'todo' && canWriteCatalog">
                <SpdButton label="新增" tone="primary" @click="openCreateModal">
          <template #icon><Plus :size="16" /></template>
        </SpdButton>
                <details class="import-menu" ref="importMenuRef" @toggle="handleImportMenuToggle">
                  <summary class="md-btn md-btn-success" tabindex="0">
                    <FileUp :size="16" />
                    <span>导入</span>
                    <ChevronDown :size="14" />
                  </summary>
                  <div>
                    <SpdButton label="模板导出" variant="text" tone="info" @click="downloadTemplate">
                      <template #icon><FileDown :size="15" /></template>
                    </SpdButton>
                    <SpdButton label="按模板导入" variant="text" tone="success" @click="importInput?.click()">
                      <template #icon><FileUp :size="15" /></template>
                    </SpdButton>
                  </div>
                </details>
                <input ref="importInput" type="file" accept=".xlsx" hidden @change="handleImportFile" />
              </template>
              <SpdButton label="导出" tone="info" :disabled="loading || Boolean(error) || !appliedApprovalQuery" @click="exportRows">
          <template #icon><Download :size="16" /></template>
        </SpdButton>
              <div class="ulc-col-settings">
                <SpdButton label="列设置" tone="neutral" variant="ghost" ref="approvalColSettingsAnchorRef"
                  @click="approvalCols.settingsOpen.value = !approvalCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
                <SpdColumnSettings
v-if="approvalCols.settingsOpen.value"
ref="approvalColSettingsPopRef"
:class="{ 'is-align-right': approvalColSettingsPop.align.value === 'right', 'is-align-up': approvalColSettingsPop.vertical.value === 'up' }"
:style="approvalColSettingsPop.popStyle.value"
:columns="approvalCols.columns.value"
:visible-column-count="approvalCols.visibleColumnCount.value"
@toggle="approvalCols.setColumnVisible"
@move="approvalCols.moveColumn"
@reset="approvalCols.resetColumns()"
@confirm="approvalCols.settingsOpen.value = false"
          />
              </div>
            </div>
          </template>
          <template #meta-extra>
            <span v-if="sortKey" class="md-chip approval-sort-chip">
              排序：{{ sortableColumns.get(sortKey) }} {{ sortDirection === 'asc' ? '↑' : '↓' }}
              <button type="button" aria-label="清除排序" @click="clearApprovalSort" @keydown.esc.stop.prevent="clearApprovalSort">×</button>
            </span>
            <span class="approval-sort-announcement" aria-live="polite">{{ sortAnnouncement }}</span>
          </template>
          <div class="approval-wide-table-shell">
            <div class="ulc-table-wrap">
              <el-table
                ref="approvalTableRef"
                v-loading="loading"
                class="ulc-table is-sticky"
                :data="filteredRows"
                :default-sort="tableSort"
                row-key="no"
                border
                stripe
                :max-height="fillHeightApproval.maxHeight"
                style="width: 100%"
                empty-text="当前分类暂无待审批任务"
                @select="onApprovalRowSelect"
                @select-all="onApprovalSelectAll"
                @sort-change="onApprovalSortChange"
                @header-dragend="(width: number, oldWidth: number, column: any) => approvalCols.handleHeaderDragEnd(width, oldWidth, column)"
              >
            <el-table-column
              v-if="canWriteCatalog && activeScope === 'todo'"
              column-key="selection"
              type="selection"
              width="48"
              align="center"
              :reserve-selection="false"
            />
            <el-table-column
              column-key="no"
              v-if="isColVisible('no')"
              label="审批单号"
              v-bind="approvalColBinding('no')"
            >
              <template #header>
                <span class="ulc-th-text">审批单号</span>
              </template>
              <template #default="{ row }">
                <div class="approval-no">
                  <AlertTriangle v-if="row.warning" :size="15" />
                  <span class="ulc-wrap-text">{{ row.no }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="product"
              v-if="isColVisible('product')"
              label="商品名称"
              v-bind="approvalColBinding('product')"
            >
              <template #header>
                <span class="ulc-th-text">商品名称</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text" :title="row.product">{{ row.product }}</span>
                <span class="ulc-sub ulc-wrap-text">{{ row.specModel || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="isColVisible('genericName')" column-key="genericName" label="商品通用名" v-bind="approvalColBinding('genericName')">
              <template #default="{ row }"><span class="ulc-wrap-text">{{ row.genericName || '-' }}</span></template>
            </el-table-column>
            <el-table-column v-if="isColVisible('aliasName')" column-key="aliasName" label="商品别名" v-bind="approvalColBinding('aliasName')">
              <template #default="{ row }"><span class="ulc-wrap-text">{{ row.aliasName || '-' }}</span></template>
            </el-table-column>
            <el-table-column
              column-key="type"
              v-if="isColVisible('type')"
              label="申请类型"
              v-bind="approvalColBinding('type')"
            >
              <template #header>
                <span class="ulc-th-text">申请类型</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="approvalTypeChipTone(row.type)" :label="row.type" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="applicant"
              v-if="isColVisible('applicant')"
              label="申请人"
              v-bind="approvalColBinding('applicant')"
            >
              <template #header>
                <span class="ulc-th-text">申请人</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ approvalWideField(row, 'applicant') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="time"
              v-if="isColVisible('time')"
              label="提交时间"
              v-bind="approvalColBinding('time')"
            >
              <template #header>
                <span class="ulc-th-text">提交时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-time">{{ approvalTimeText(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isColVisible('createTime')"
              label="创建时间"
              v-bind="approvalColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">创建时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-time">{{ formatDateTime(row.createTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="updateTime"
              v-if="isColVisible('updateTime')"
              label="修改时间"
              v-bind="approvalColBinding('updateTime')"
            >
              <template #header>
                <span class="ulc-th-text">修改时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-time">{{ formatDateTime(row.updateTime) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="productCode"
              v-if="isColVisible('productCode')"
              label="商品编码"
              v-bind="approvalColBinding('productCode')"
            >
              <template #header>
                <span class="ulc-th-text">商品编码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text">{{ approvalWideField(row, 'productCode') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="supplier"
              v-if="isColVisible('supplier')"
              label="供应商"
              v-bind="approvalColBinding('supplier')"
            >
              <template #header>
                <span class="ulc-th-text">供应商</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ approvalWideField(row, 'supplier') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="manufacturer"
              v-if="isColVisible('manufacturer')"
              label="厂家"
              v-bind="approvalColBinding('manufacturer')"
            >
              <template #header>
                <span class="ulc-th-text">厂家</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ approvalWideField(row, 'manufacturer') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="registrationNo"
              v-if="isColVisible('registrationNo')"
              label="注册证号"
              v-bind="approvalColBinding('registrationNo')"
            >
              <template #header>
                <span class="ulc-th-text">注册证号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text">{{ approvalWideField(row, 'registrationNo') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="contractCode"
              v-if="isColVisible('contractCode')"
              label="合同编码"
              v-bind="approvalColBinding('contractCode')"
            >
              <template #header>
                <span class="ulc-th-text">合同编码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text">{{ approvalWideField(row, 'contractCode') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="firstCategory"
              v-if="isColVisible('firstCategory')"
              label="一级分类"
              v-bind="approvalColBinding('firstCategory')"
            >
              <template #header>
                <span class="ulc-th-text">一级分类</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ approvalWideField(row, 'firstCategory') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="secondCategory"
              v-if="isColVisible('secondCategory')"
              label="二级分类"
              v-bind="approvalColBinding('secondCategory')"
            >
              <template #header>
                <span class="ulc-th-text">二级分类</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ approvalWideField(row, 'secondCategory') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="thirdCategory"
              v-if="isColVisible('thirdCategory')"
              label="三级分类"
              v-bind="approvalColBinding('thirdCategory')"
            >
              <template #header>
                <span class="ulc-th-text">三级分类</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ approvalWideField(row, 'thirdCategory') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="volumeBased"
              v-if="isColVisible('volumeBased')"
              label="是否带量"
              v-bind="approvalColBinding('volumeBased')"
            >
              <template #header>
                <span class="ulc-th-text">是否带量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-tag">{{ approvalWideField(row, 'volumeBased') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="centralized"
              v-if="isColVisible('centralized')"
              label="是否集采"
              v-bind="approvalColBinding('centralized')"
            >
              <template #header>
                <span class="ulc-th-text">是否集采</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-tag">{{ approvalWideField(row, 'centralized') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="domestic"
              v-if="isColVisible('domestic')"
              label="是否国产"
              v-bind="approvalColBinding('domestic')"
            >
              <template #header>
                <span class="ulc-th-text">是否国产</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-tag">{{ approvalWideField(row, 'domestic') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="chargeable"
              v-if="isColVisible('chargeable')"
              label="是否收费"
              v-bind="approvalColBinding('chargeable')"
            >
              <template #header>
                <span class="ulc-th-text">是否收费</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-tag">{{ approvalWideField(row, 'chargeable') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="keyMonitored"
              v-if="isColVisible('keyMonitored')"
              label="重点监控"
              v-bind="approvalColBinding('keyMonitored')"
            >
              <template #header>
                <span class="ulc-th-text">重点监控</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-tag">{{ approvalWideField(row, 'keyMonitored') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="purchasePrice"
              v-if="isColVisible('purchasePrice')"
              label="采购价"
              v-bind="approvalColBinding('purchasePrice')"
            >
              <template #header>
                <span class="ulc-th-text">采购价</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ approvalWideField(row, 'purchasePrice') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="udiCode"
              v-if="isColVisible('udiCode')"
              label="UDI 编码"
              v-bind="approvalColBinding('udiCode')"
            >
              <template #header>
                <span class="ulc-th-text">UDI 编码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text">{{ approvalWideField(row, 'udiCode') }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="risk"
              v-if="isColVisible('risk')"
              label="风险标签"
              v-bind="approvalColBinding('risk')"
            >
              <template #header>
                <span class="ulc-th-text">风险标签</span>
              </template>
              <template #default="{ row }">
                <!-- 多值标签：整体作为一个块，超宽时整体换行，不逐个标签单独折行 -->
                <span class="ulc-inline-tags">
                  <SpdStatusChip
                    v-for="label in approvalRiskLabels(row)"
                    :key="label"
                    :tone="approvalRiskChipTone(label)"
                    :label="label"
                  />
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="wait"
              v-if="isColVisible('wait')"
              label="节点 / 等待"
              v-bind="approvalColBinding('wait')"
            >
              <template #header>
                <span class="ulc-th-text">节点 / 等待</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="approvalStatusChipTone(row.statusTone)">
                  <Clock3 v-if="row.statusTone === 'orange'" :size="12" />
                  <Send v-else-if="row.statusTone === 'blue'" :size="12" />
                  <XCircle v-else :size="12" />
                  {{ approvalWideField(row, 'wait') }}
                </SpdStatusChip>
              </template>
            </el-table-column>
            <el-table-column
              column-key="changeSummary"
              v-if="isColVisible('changeSummary')"
              label="变更记录"
              v-bind="approvalColBinding('changeSummary')"
            >
              <template #header>
                <span class="ulc-th-text">变更记录</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ row.changeSummary || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              v-for="field in catalogAdditionalColumns.filter(column => isColVisible(column.key))"
              :key="field.key"
              :column-key="field.key"
              :label="field.label"
              v-bind="approvalColBinding(field.key)"
            >
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ displayCatalogAdditionalField(row.additionalFields, field.key, field.type) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isColVisible('actions')"
              label="操作"
              v-bind="approvalColBinding('actions')"
              :fixed="approvalActionFixed"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-actions">
                  <!-- 资质阅览 / 查看 / 审批：图标统一走 Element Plus，
                       与弹窗、详情页的图标语言保持一致。 -->
                  <button class="ulc-action is-info" type="button" @click="qualificationApplicationNo = row.no; qualificationModalOpen = true">
                    <ElIcon><FolderOpened /></ElIcon>资质阅览
                  </button>
                  <RouterLink
                    v-if="!canWriteCatalog || (activeScope !== 'todo' && !isReturnedMineDirectory)"
                    class="ulc-action is-info"
                    :to="rowDetailRoute(row)"
                  >
                    <ElIcon><View /></ElIcon>查看
                  </RouterLink>
                  <template v-else>
                    <RouterLink
                      class="ulc-action is-info"
                      :to="rowDetailRoute(row)"
                    >
                      <ElIcon><View /></ElIcon>查看
                    </RouterLink>
                    <RouterLink
                      class="ulc-action is-success"
                      :to="rowEditRoute(row)"
                    >
                      <ElIcon><SelectIcon /></ElIcon>{{ rowPrimaryActionLabel() }}
                    </RouterLink>
                  </template>
                </div>
              </template>
            </el-table-column>
                <template #empty>
                  <MdEmptyState v-if="error" show-notice text="待审批目录加载失败" hint="请检查网络后点击右上角「刷新数据」重试" />
                </template>
              </el-table>
            </div>
          </div>

        <div v-if="canWriteCatalog && activeScope === 'todo' && selectedNos.length" class="approval-batch-bar">
          <span>已选择 {{ selectedNos.length }} 条</span>
          <SpdButton label="批量通过" tone="success" :disabled="batchApproveLoading" @click="openBatchApprove('approve')">
            <template #icon><CheckCircle2 :size="14" /></template>
          </SpdButton>
          <SpdButton label="批量退回" tone="warning" :disabled="batchApproveLoading" @click="openBatchApprove('return')">
            <template #icon><Undo2 :size="14" /></template>
          </SpdButton>
          <SpdButton label="批量驳回" tone="danger" :disabled="batchApproveLoading" @click="openBatchApprove('reject')">
            <template #icon><Ban :size="14" /></template>
          </SpdButton>
          <SpdButton label="清除选择" tone="neutral" class="approval-batch-clear" :disabled="batchApproveLoading" @click="selectedNos = []"></SpdButton>
        </div>

          <template #pagination>
            <MdPagination
              :page="currentPage"
              :total-pages="Math.max(1, Math.ceil(totalItems / pageSize))"
              :total="totalItems"
              :size="pageSize"
              :loading="loading"
              @update:page="changePage"
              @update:size="changePageSize"
            />
          </template>
        </MdDataTableCard>
      </main>
    </div>

    <!-- 资质阅览弹窗：统一走 BaseModal（全站唯一标准弹窗外壳）。 -->
    <BaseModal
      :open="qualificationModalOpen"
      title="资质证照附件"
      :subtitle="qualificationApplicationNo ? `审批单 ${qualificationApplicationNo}` : '待审批目录'"
      width="1280px"
      body-max-height="70vh"
      @close="qualificationModalOpen = false"
    >
      <!-- 只保留「图片预览」网格（两两一行），
           下方冗余的附件清单整段去掉，查看大图 / 下载由网格点击进入大图查看器承担。 -->
      <template #body>
        <PendingProductQualificationAttachments v-if="qualificationModalOpen" :application-no="qualificationApplicationNo" two-column />
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="qualificationModalOpen = false"></SpdButton>
      </template>
    </BaseModal>

    <BaseModal
      :open="showBatchApproveModal"
      :title="`批量${batchActionText}`"
      subtitle="批量审批"
      width="1720px"
      body-max-height="60vh"
      :close-on-overlay="!batchApproveLoading"
      @close="!batchApproveLoading && (showBatchApproveModal = false)"
    >
      <template #body>
        <form id="batch-approval-form" class="approval-create-form" @submit.prevent="confirmBatchApprove">
          <div class="approval-create-scroll">
          <div class="approval-create-section">
            <p style="margin:0 0 12px;color:var(--spd-p-text-secondary);">已选择 <strong>{{ uncertainNos.length || selectedNos.length }}</strong> 条审批单</p>
            <div v-if="uncertainNos.length" aria-live="polite">
              <p role="alert">{{ batchApproveError }}</p>
              <p v-if="checkingStatuses">正在核对审批单状态…</p>
              <ul><li v-for="item in checkedStatuses" :key="item.no">{{ item.no }} · {{ item.status }} {{ item.updateTime }}</li></ul>
            </div>
            <template v-else>
              <div class="batch-approval-scroll" style="overflow: auto; max-height: 35vh" role="region" aria-label="所选审批单" tabindex="0">
                <table class="batch-approval-table" aria-label="批量审批明细">
                  <thead>
                    <tr>
                      <th scope="col">审批单号</th>
                      <th scope="col">商品名称 / 规格</th>
                      <th v-for="column in batchColumns" :key="column.key" scope="col" :style="{ minWidth: column.width + 'px' }">
                        {{ column.label }}
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="{ no, row } in batchRows" :key="no">
                      <th scope="row">{{ no }}</th>
                      <template v-if="row">
                        <td>{{ row.product }} / {{ row.specModel || '-' }}</td>
                        <td v-for="column in batchColumns" :key="column.key">
                          <span v-if="column.key === 'type'" class="ulc-chip" >{{ row.type }}</span>
                          <template v-else-if="column.key === 'risk'">
                            <span v-for="label in approvalRiskLabels(row)" :key="label" class="ulc-chip" >{{ label }}</span>
                          </template>
                          <template v-else>{{ batchApprovalCell(row, column.key) }}</template>
                        </td>
                      </template>
                      <template v-else>
                        <td>暂无商品信息</td>
                        <td v-for="column in batchColumns" :key="column.key">—</td>
                      </template>
                    </tr>
                  </tbody>
                </table>
              </div>
            <label>
              <span>审批意见</span>
              <textarea
                v-model="batchApproveOpinion"
                :disabled="batchApproveLoading"
                :placeholder="batchApproveAction === 'return' ? '请填写退回修改原因（必填）' : batchApproveAction === 'reject' ? '请填写驳回理由（必填）' : '填写审批意见（选填）'"
                rows="4"
                :required="batchApproveAction !== 'approve'"
              />
            </label>
            </template>
          </div>
          </div>
        </form>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="batchApproveLoading" @click="showBatchApproveModal = false"></SpdButton>
        <SpdButton v-if="uncertainNos.length" label="刷新核对" type="button" :disabled="checkingStatuses" @click="checkBatchStatuses" />
        <SpdButton
          v-else
          :tone="batchApproveAction === 'approve' ? 'success' : batchApproveAction === 'return' ? 'warning' : 'danger'"
          type="submit"
          form="batch-approval-form"
          :disabled="batchApproveLoading"
        >
          <template #icon><ElIcon><Check /></ElIcon></template>
          {{ batchApproveLoading ? '提交中...' : `确认${batchActionText} ${selectedNos.length} 条` }}
        </SpdButton>
      </template>
    </BaseModal>

    <BaseModal
      :open="showCreateModal"
      title="新增待审批目录"
      :subtitle="`${createForm.applicationType} · 待审批目录`"
      width="1320px"
      body-max-height="70vh"
      @close="showCreateModal = false"
    >
      <template #body>
        <form id="pending-product-editor" class="approval-create-form" @submit.prevent="handleCreateSubmit">
          <div class="pending-create-tools">
            <div class="pending-create-tools__hint">
              <strong>填写辅助</strong>
              <span>先集中填必填项，填完再展开补充其他字段；示例数据提交前请按实际商品修改。</span>
            </div>
            <div class="pending-create-tools__actions">
              <SpdButton tone="success" type="button" @click="fillExampleCreateForm">
                <template #icon><Sparkles :size="16" /></template>
                一键填写示例数据
              </SpdButton>
              <SpdButton :tone="onlyRequired ? 'primary' : 'info'" type="button" :aria-pressed="onlyRequired" @click="onlyRequired = !onlyRequired">
                <template #icon><ListFilter :size="16" /></template>
                {{ onlyRequired ? '查看全部字段' : '只看必填项' }}
              </SpdButton>
              <SpdButton tone="danger" type="button" @click="clearCreateForm">
                <template #icon><Eraser :size="16" /></template>
                一键清空
              </SpdButton>
            </div>
          </div>
          <div v-if="onlyRequired" class="pending-create-required-bar" role="status">
            <strong>必填项 {{ requiredProgress }}</strong>
            <span :class="{ 'is-complete': !missingRequired.length }">{{ requiredHint }}</span>
            <span class="pending-create-required-bar__keys">
              <span v-for="field in pendingRequiredFields" :key="field.key" :class="{ 'is-done': String(createForm[field.key] ?? '').trim() }">{{ field.label }}</span>
            </span>
          </div>
          <div class="approval-create-scroll pending-create-scroll">
            <CatalogCreateEditor :form="createForm" :application-type="createForm.applicationType"
              :manufacturer-options="manufacturerOptions" :supplier-options="supplierOptions"
              :attachment-count="createAttachments.length" :only-required="onlyRequired">
              <template #before-fields>
<section v-if="!isNewApplication" class="approval-create-section">
            <div class="approval-source-picker">
              <label class="wide">
                <span>来源医院目录商品</span>
                <div class="approval-source-search">
                  <input v-model="sourceKeyword" placeholder="输入商品编码、名称或规格" @keyup.enter.prevent="searchSourceProducts" />
                  <SpdButton tone="primary" :disabled="sourceLoading" @click="searchSourceProducts">
          <template #icon><Search :size="15" /></template>
          {{ sourceLoading ? '搜索中' : '搜索' }}
        </SpdButton>
                </div>
              </label>
              <div v-if="sourceRows.length" class="approval-source-results">
                <button v-for="item in sourceRows" :key="item.productCode" type="button"
                  :disabled="createForm.applicationType === '停用申请' && item.status !== 1" @click="selectSourceProduct(item)">
                  <strong>{{ item.productCode }} · {{ item.productName }}</strong>
                  <span>{{ item.specModel }} · {{ item.manufacturerName || '未维护厂家' }} · {{ item.status === 1 ? '启用' : '停用' }}</span>
                </button>
              </div>
              <p v-if="sourceSelected" class="approval-source-selected">已载入服务器目录快照：{{ createForm.productCode }} · {{ createForm.productName }}</p>
            </div>
          </section>
              </template>
              <template #after-fields>
                <section aria-labelledby="pending-editor-attachments">
                  <div class="catalog-detail-section-heading"><h2 id="pending-editor-attachments">资质附件与审批备注</h2></div>
                  <div class="pending-editor-attachments">
<div class="approval-attach-field">
                  <input
                    ref="attachmentInput"
                    class="approval-attach-native"
                    :disabled="!canEditQualification"
                    type="file"
                    multiple
                    accept="image/*,.pdf"
                    @change="handleCreateAttachments"
                  />
                  <SpdButton label="选择文件" tone="primary" class="approval-attach-btn" :disabled="!canEditQualification"
                    @click="triggerAttachmentPicker">
          <template #icon><Upload :size="15" /></template>
        </SpdButton>
                  <span class="approval-attach-hint">支持图片与 PDF（可多选）</span>
                </div>
<div class="approval-attachment-summary">
              <strong>附件数量：{{ createAttachments.length }}</strong>
              <span>根据上传图片或 PDF 自动统计，无需人工填写。可多次点击「选择文件」继续追加。</span>
              <!-- 已选附件：图片自然排布成网格（可横向滚动），PDF 走文件条 -->
              <div v-if="createAttachments.length" class="approval-upload-grid">
                <figure
                  v-for="(item, index) in createAttachmentPreviews"
                  :key="`${item.file.name}-${index}`"
                  class="approval-upload-card"
                >
                  <span class="approval-upload-thumb">
                    <img
                      v-if="item.isImage && item.url"
                      :src="item.url"
                      :alt="item.file.name"
                    />
                    <span v-else class="approval-upload-thumb-fallback">
                      <ElIcon><Postcard /></ElIcon>
                    </span>
                  </span>
                  <figcaption :title="item.file.name">{{ item.file.name }}</figcaption>
                  <button
                    type="button"
                    class="approval-upload-remove"
                    :aria-label="`移除 ${item.file.name}`"
                    @click="removeCreateAttachment(index)"
                  >
                    <ElIcon><Close /></ElIcon>
                  </button>
                </figure>
              </div>
            </div>
                    <label class="catalog-detail-editor pending-editor-note">
                      <span>审批备注</span><textarea v-model="createForm.changeReason" />
                    </label>
                  </div>
                </section>
              </template>
            </CatalogCreateEditor>
          </div>
        </form>
      </template>
      <template #foot-hint>* 为必填项（商品名称、规格型号、基本单位）；新品准入的商品编码可留空，系统会自动编码。</template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" type="button" @click="showCreateModal = false" />
        <SpdButton label="提交审批" tone="primary" type="submit" form="pending-product-editor">
          <template #icon><ElIcon><Check /></ElIcon></template>
        </SpdButton>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped src="../../styles/master-data/catalog-record-editor.css"></style>

<style scoped>
.pending-create-dialog .pending-create-scroll {
  padding: 8px 12px 16px;
  background: var(--spd-p-bg);
}

.pending-create-tools {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin: 12px 12px 0;
  padding: 10px 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg-subtle);
}

.pending-create-tools__hint {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 240px;
}

.pending-create-tools__hint strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
}

.pending-create-tools__hint span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.pending-create-tools__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.pending-create-required-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 10px 12px 0;
  padding: 10px 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.pending-create-required-bar strong { color: var(--spd-p-text-strong); }
.pending-create-required-bar .is-complete { color: var(--spd-p-success, var(--spd-p-primary-text)); font-weight: 700; }
.pending-create-required-bar__keys { display: inline-flex; gap: 6px; margin-left: auto; }
.pending-create-required-bar__keys span {
  padding: 2px 8px;
  border: 1px solid var(--spd-p-border);
  border-radius: 999px;
}
.pending-create-required-bar__keys span.is-done {
  border-color: var(--spd-p-primary);
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary-text);
  font-weight: 700;
}

.pending-editor-attachments { display: grid; gap: 8px; padding: 10px 14px; }
.pending-editor-note { display: grid; gap: 4px; }
.pending-editor-note textarea {
  width: 100%;
  min-height: 64px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  padding: 4px 8px;
  background: var(--el-bg-color);
  color: inherit;
  font: inherit;
}

.supplier-dialog.product-dialog.batch-approval-dialog {
  width: min(94vw, 1720px);
  max-width: 100%;
}

.batch-approval-form {
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.batch-approval-body {
  overflow: auto;
  padding: 16px clamp(12px, 2vw, 32px) 20px;
  /* 批量审批列表正文：--spd-font-size-base */
  font-size: var(--spd-font-size-base);
}

.batch-approval-count {
  margin: 0 0 16px;
}

.batch-approval-scroll {
  --number-width: 160px;
  --product-width: 230px;
  max-height: 45vh;
  overflow: auto;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  scrollbar-color: #94a3b8 #f1f5f9;
}

.batch-approval-table {
  border-spacing: 0;
  min-width: 100%;
  text-align: left;
}

.batch-approval-table :is(th, td) {
  box-sizing: border-box;
  padding: 10px 14px;
  border-bottom: 1px solid #e9edf2;
  background: #fff;
  white-space: pre-wrap;
}

.batch-approval-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  background: var(--spd-p-bg-muted);
}

.batch-approval-table tr > :first-child {
  position: sticky;
  left: 0;
  min-width: var(--number-width);
  max-width: var(--number-width);
}

.batch-approval-table tr > :nth-child(2) {
  position: sticky;
  left: var(--number-width);
  min-width: var(--product-width);
  max-width: var(--product-width);
  overflow-wrap: anywhere;
  box-shadow: 3px 0 4px #0f172a12;
}

.batch-approval-table tbody tr > :nth-child(-n + 2) {
  z-index: 1;
}

.batch-approval-table thead tr > :nth-child(-n + 2) {
  z-index: 3;
}

.batch-approval-table tbody th {
  font-weight: normal;
  overflow-wrap: anywhere;
}

.batch-approval-hint {
  margin: 8px 0 16px;
  color: #475569;
}

.batch-approval-opinion {
  display: grid;
  gap: 6px;
}

.batch-approval-opinion textarea {
  box-sizing: border-box;
  width: 100%;
  padding: 8px 10px;
  border: 1px solid #cbd5e1;
  border-radius: 5px;
  font: inherit;
  resize: vertical;
}

@media (max-width: 640px) {
  .batch-approval-scroll {
    --number-width: 125px;
    --product-width: 135px;
  }

  .batch-approval-table tr > :nth-child(2) {
    left: auto;
    box-shadow: none;
  }
}

.batch-approval-status-list {
  max-height: 40vh;
  overflow: auto;
}
</style>
