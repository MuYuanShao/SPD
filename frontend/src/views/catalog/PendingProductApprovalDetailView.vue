<script setup lang="ts">
import { useAuthStore } from '../../stores/auth'
import CatalogAdditionalFields from "../../components/master-data/CatalogAdditionalFields.vue"
import { computed, nextTick, onActivated, onDeactivated, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElIcon } from 'element-plus'
import {
  ArrowLeft as EpArrowLeft,
  Calendar,
  Check,
  CircleCheck,
  Close,
  Document,
  Edit,
  Files,
  FolderOpened,
  Postcard,
  Refresh,
  Select as SelectIcon,
  Stamp,
  Tickets
} from '@element-plus/icons-vue'
import {
  approvePendingProductApplication,
  fetchPendingProductApplicationDetail,
  fetchPendingProductPartnerOptions,
  resubmitPendingProductApplication,
  updatePendingProductApplication,
  type PendingProductApplicationDetail
} from '../../api/pendingProductApplications'
import { useCatalogApprovalRefreshStore } from '../../stores/catalogApprovalRefresh'
import { useNotify } from '../../composables/useNotify'
import PendingProductQualificationAttachments from '../../components/catalog/PendingProductQualificationAttachments.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import type { PartnerOption } from '../../api/masterData'
import type { SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'

const route = useRoute()
const router = useRouter()
const catalogAuth = useAuthStore()
const canWriteCatalog = computed(() => catalogAuth.canWrite('pending-product-catalog'))
const refreshStore = useCatalogApprovalRefreshStore()
const notify = useNotify()
const active = ref(true)
const submitting = ref(false)
let detailRequestVersion = 0
const detail = ref<PendingProductApplicationDetail | null>(null)
const loading = ref(false)
const error = ref('')
const opinion = ref('')
const resubmitModalOpen = ref(false)
const decisionModalOpen = ref(false)
const decisionAction = ref<'return' | 'reject'>('return')
const decisionOpinion = ref('')
const decisionReasonKey = ref('')
const decisionApplicationNo = ref('')
const resubmitCleanSnapshot = ref('')
const resubmitForm = reactive({
  applicationType: '',
  productCode: '',
  productName: '',
  genericName: null as string | null,
  additionalFields: undefined as Record<string, string | null> | undefined,
  aliasName: null as string | null,
  specModel: '',
  brand: '',
  manufacturerName: '',
  supplierName: '',
  unit: '',
  purchasePrice: 0,
  retailPrice: null as number | null,
  minPurchaseQty: 1,
  purchaseUnit: '',
  conversionRate: 1,
  purchasePackageQty: 1 as number | null,
  udiCode: '',
  registrationNo: '',
  registrationExpireDate: '',
  productionLicenseNo: '',
  businessLicenseNo: '',
  volumeBased: false,
  centralizedProcurement: false,
  domestic: true,
  contractCode: '',
  firstCategory: '',
  secondCategory: '',
  thirdCategory: '',
  chargeable: true,
  tenderSubCode: '',
  qualificationAttachmentCount: 0,
  highValue: false,
  coldChain: false,
  quotaManaged: false,
  keyMonitored: false,
  storageCondition: '',
  changeReason: ''
})

/* ── Edit mode state ──
   用户诉求：「查看是不允许修改的，是把信息展示出来看」。
   页面模式由路由参数 mode 决定：
     mode=view   → 纯查看：字段只读、不出现审批动作按钮、不显示保存按钮；
     mode=approve→ 审批：按 canApprove 权限内联编辑并执行审批动作。 */
const pageMode = computed<'view' | 'approve'>(() =>
  !canWriteCatalog.value || route.query.mode === 'view' ? 'view' : 'approve'
)

/** 是否为纯查看模式（不允许修改，也不显示审批动作） */
const isViewOnly = computed(() => pageMode.value === 'view')

const isEditing = computed(() =>
  !isViewOnly.value
  && isPendingApprovalStatus(detail.value?.approvalStatus)
  && detail.value?.canApprove === true
  && !detail.value.enableOnly
)

function canChangeField(key?: string) {
  if (!key) return false
  switch (detail.value?.applicationType) {
    case '价格调整': return ['purchasePrice', 'retailPrice'].includes(key)
    case '资质更新': return ['registrationNo', 'registrationExpireDate', 'productionLicenseNo', 'businessLicenseNo'].includes(key)
    case '停用申请': return false
    default: return true
  }
}

const currentApprovalNode = computed(() =>
  detail.value?.timeline.find((node) => node.status === 'active')?.title ?? '审批'
)

const approveButtonText = computed(() => `${currentApprovalNode.value}通过`)

/**
 * 审批状态 → 全站通用状态条色调（SpdStatusChip 的 tone）。
 * 待审批（pending_initial / pending_final / pending_step_N / routing）→ warning；
 * 审批通过 → success；驳回 → danger；退回修改 → neutral。
 */
const approvalStatusChipTone = (status: unknown): SpdStatusChipTone => {
  const s = String(status || '')
  if (s === 'approved') return 'success'
  if (s === 'rejected') return 'danger'
  if (s === 'returned') return 'neutral'
  if (s.startsWith('pending') || s === 'routing') return 'warning'
  return 'neutral'
}

const editForm = reactive({
  applicationType: '',
  productCode: '',
  productName: '',
  genericName: null as string | null,
  additionalFields: undefined as Record<string, string | null> | undefined,
  aliasName: null as string | null,
  specModel: '',
  brand: '',
  manufacturerName: '',
  supplierName: '',
  unit: '',
  purchasePrice: 0,
  retailPrice: null as number | null,
  minPurchaseQty: 1,
  purchaseUnit: '',
  conversionRate: 1,
  purchasePackageQty: 1 as number | null,
  udiCode: '',
  registrationNo: '',
  registrationExpireDate: '',
  productionLicenseNo: '',
  businessLicenseNo: '',
  volumeBased: false,
  centralizedProcurement: false,
  domestic: true,
  contractCode: '',
  firstCategory: '',
  secondCategory: '',
  thirdCategory: '',
  chargeable: true,
  tenderSubCode: '',
  qualificationAttachmentCount: 0,
  highValue: false,
  coldChain: false,
  quotaManaged: false,
  keyMonitored: false,
  storageCondition: ''
})

const cleanSnapshot = ref('')
const isDirty = computed(() => {
  if (!detail.value) return false
  return JSON.stringify(extractFormValues()) !== cleanSnapshot.value
})
const saving = ref(false)

function extractFormValues() {
  const { ...rest } = editForm
  return rest
}

function captureCleanSnapshot() {
  cleanSnapshot.value = JSON.stringify(extractFormValues())
}

function initEditForm() {
  if (!detail.value) return
  const d = detail.value
  editForm.applicationType = d.applicationType
  editForm.productCode = d.productCode
  editForm.productName = d.productName
  editForm.genericName = d.genericName ?? null
  editForm.additionalFields = detail.value?.additionalFields
  editForm.aliasName = d.aliasName ?? null
  editForm.specModel = d.specModel
  editForm.brand = d.brand || ''
  editForm.manufacturerName = d.manufacturerName || ''
  editForm.supplierName = d.supplierName || ''
  editForm.unit = d.unit
  editForm.purchasePrice = Number(d.purchasePrice || 0)
  editForm.retailPrice = d.retailPrice != null ? Number(d.retailPrice) : null
  editForm.minPurchaseQty = Number(d.minPurchaseQty || 1)
  editForm.purchaseUnit = d.purchaseUnit || ''
  editForm.conversionRate = Number(d.conversionRate || 1)
  editForm.purchasePackageQty = Number(d.purchasePackageQty ?? 1)
  editForm.udiCode = d.udiCode || ''
  editForm.registrationNo = d.registrationNo || ''
  editForm.registrationExpireDate = d.registrationExpireDate === '-' ? '' : d.registrationExpireDate
  editForm.productionLicenseNo = d.productionLicenseNo || ''
  editForm.businessLicenseNo = d.businessLicenseNo || ''
  editForm.volumeBased = d.volumeBased
  editForm.centralizedProcurement = d.centralizedProcurement
  editForm.domestic = d.domestic
  editForm.contractCode = d.contractCode || ''
  editForm.firstCategory = d.firstCategory || ''
  editForm.secondCategory = d.secondCategory || ''
  editForm.thirdCategory = d.thirdCategory || ''
  editForm.chargeable = d.chargeable
  editForm.tenderSubCode = d.tenderSubCode || ''
  editForm.qualificationAttachmentCount = d.qualificationAttachmentCount
  editForm.highValue = d.highValue
  editForm.coldChain = d.coldChain
  editForm.quotaManaged = d.quotaManaged
  editForm.keyMonitored = d.keyMonitored
  editForm.storageCondition = d.storageCondition || ''
  captureCleanSnapshot()
}

function buildPayload() {
  return { ...editForm }
}

async function saveChanges() {
  if (!detail.value || !isDirty.value || saving.value || submitting.value) return
  saving.value = true
  try {
    await updatePendingProductApplication(detail.value.applicationNo, buildPayload())
    refreshStore.changed()
    // 保存成功统一以 Element Plus message 播报，不在页面上内联渲染提示条。
    notify.success('修改已保存')
    captureCleanSnapshot()
    await loadDetail()
  } catch (err) {
    // 保存失败同样以 message 播报。
    notify.error(err instanceof Error ? err.message : '保存失败')
  } finally {
    saving.value = false
  }
}

const applicationNo = computed(() => String(route.params.applicationNo ?? ''))

function splitFields<T>(fields: T[], sizes: number[]) {
  const sections: T[][] = []
  let cursor = 0
  for (const size of sizes) {
    sections.push(fields.slice(cursor, cursor + size))
    cursor += size
  }
  if (cursor < fields.length) {
    sections.push(fields.slice(cursor))
  }
  return sections
}

/* ── New grouped info sections (3-column layout) ── */
const approvalInfoGroups = computed(() => {
  const item = detail.value
  if (!item) return []

  return [
    {
      title: '商品基础信息',
      icon: Files,
      iconClass: 'blue',
      fields: [
        { label: '商品名称', value: item.productName, key: 'productName', highlight: true, full: false },
        { label: '商品通用名', value: item.genericName || '-', key: 'genericName', highlight: false, full: false },
        { label: '商品别名', value: item.aliasName || '-', key: 'aliasName', highlight: false, full: false },
        { label: '商品编码', value: item.productCode, key: 'productCode', highlight: false, full: false },
        { label: '规格型号', value: item.specModel, key: 'specModel', highlight: false, full: false },
        { label: '品牌', value: item.brand || '-', key: 'brand', highlight: false, full: false },
        { label: '单位', value: item.unit, key: 'unit', highlight: false, full: false },
        { label: '生产厂家', value: item.manufacturerName || '-', key: 'manufacturerName', highlight: false, full: false },
        { label: '供应商', value: item.supplierName || '-', key: 'supplierName', highlight: false, full: true },
      ]
    },
    {
      title: '价格与采购',
      icon: Stamp,
      iconClass: 'orange',
      fields: [
        { label: '采购价', value: `¥ ${item.purchasePrice}`, key: 'purchasePrice', highlight: true, full: false, inputType: 'number' },
        { label: '零售价', value: item.retailPrice != null ? `¥ ${item.retailPrice}` : '-', key: 'retailPrice', highlight: false, full: false, inputType: 'number' },
        { label: '最小采购量', value: item.minPurchaseQty, key: 'minPurchaseQty', highlight: false, full: false },
        { label: '采购单位', value: item.purchaseUnit || '-', key: 'purchaseUnit', highlight: false, full: false },
        { label: '中包装数量', value: item.conversionRate, key: 'conversionRate', highlight: false, full: false },
        { label: '采购包装数量', value: item.purchasePackageQty ?? '-', key: 'purchasePackageQty', highlight: false, full: false },
        { label: '合同编码', value: item.contractCode || '-', key: 'contractCode', highlight: false, full: false },
        { label: '招采子编码', value: item.tenderSubCode || '-', key: 'tenderSubCode', highlight: false, full: false },
      ]
    },
    {
      title: '业务属性',
      icon: Tickets,
      iconClass: 'green',
      type: 'tags',
      booleans: [
        { label: '带量', value: item.volumeBased, field: 'volumeBased' },
        { label: '集采', value: item.centralizedProcurement, field: 'centralizedProcurement' },
        { label: '国产', value: item.domestic, field: 'domestic' },
        { label: '收费', value: item.chargeable, field: 'chargeable' },
        { label: '高值耗材', value: item.highValue, field: 'highValue' },
        { label: '冷链', value: item.coldChain, field: 'coldChain' },
        { label: '定数管理', value: item.quotaManaged, field: 'quotaManaged' },
        { label: '重点监控', value: item.keyMonitored, field: 'keyMonitored' },
      ],
      storage: item.storageCondition || '未填写',
      categories: [item.firstCategory, item.secondCategory, item.thirdCategory].filter(Boolean).join(' > ') || '-'
    }
  ]
})

/* ── Qualification / certificate info ── */
const qualificationInfo = computed(() => {
  const item = detail.value
  if (!item) return null
  return [
    { icon: Postcard, label: '注册证号', value: item.registrationNo || '-', key: 'registrationNo', extra: '' },
    { icon: Calendar, label: '注册证有效期', value: item.registrationExpireDate === '-' ? '-' : (item.registrationExpireDate || '-'), key: 'registrationExpireDate', extra: '' },
    { icon: Stamp, label: '生产许可证号', value: item.productionLicenseNo || '-', key: 'productionLicenseNo', extra: '' },
    { icon: Tickets, label: '经营许可证号', value: item.businessLicenseNo || '-', key: 'businessLicenseNo', extra: '' },
    { icon: Document, label: 'UDI 编码', value: item.udiCode || '-', key: 'udiCode', extra: '' },
  ]
})

const sectionCompletion = (fields?: Array<{ value?: unknown }> | null) => {
  const list = Array.isArray(fields) ? fields : []
  const filled = list.filter(field => {
    const value = field.value
    return value !== undefined && value !== null && String(value).trim() !== '' && String(value).trim() !== '-'
  }).length
  const total = list.length
  return { filled, total, percent: total ? Math.round((filled / total) * 100) : 0 }
}

const applicationMetrics = computed(() => {
  const item = detail.value
  if (!item) return []
  return [
    { label: '申请类型', value: item.applicationType || '-' },
    { label: '申请单号', value: item.applicationNo || '-' },
    { label: '申请人', value: item.applicant || '-' },
    { label: '当前节点', value: currentApprovalNode.value || '-' }
  ]
})

const changeItems = computed(() => detail.value?.changeItems ?? [])
const showChangeDiff = computed(() => detail.value && detail.value.applicationType !== '新品准入')

const manufacturerOptions = ref<PartnerOption[]>([])
const supplierOptions = ref<PartnerOption[]>([])

function withRetainedOption(list: PartnerOption[], current: string) {
  if (!current || list.some((item) => item.name === current)) {
    return list
  }
  return [...list, { code: '-', name: current, status: 0 }]
}

/**
 * 选择厂家/供应商时自动回填对应许可证号（内联编辑与重新提交表单共用）。
 * 厂家 -> 生产许可证号；供应商 -> 经营许可证号。
 */
function handlePartnerSelectChange(target: 'edit' | 'resubmit', fieldKey: string) {
  const formRef = target === 'edit' ? editForm : resubmitForm
  const name = String((formRef as Record<string, unknown>)[fieldKey] ?? '')
  if (fieldKey === 'manufacturerName') {
    const option = manufacturerOptions.value.find((item) => item.name === name)
    if (option) (formRef as Record<string, unknown>).productionLicenseNo = option.licenseNo ?? ''
  } else if (fieldKey === 'supplierName') {
    const option = supplierOptions.value.find((item) => item.name === name)
    if (option) (formRef as Record<string, unknown>).businessLicenseNo = option.businessLicenseNo ?? ''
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

async function loadDetail() {
  if (!active.value || route.name !== 'pending-product-approval-detail' || !applicationNo.value) return
  const request = ++detailRequestVersion
  const expectedNo = applicationNo.value
  if (detail.value?.applicationNo !== expectedNo) {
    opinion.value = ''
    resubmitModalOpen.value = false
  }
  loading.value = true
  detail.value = null
  error.value = ''

  try {
    const response = await fetchPendingProductApplicationDetail(expectedNo)
    if (request !== detailRequestVersion || !active.value || expectedNo !== applicationNo.value) return
    detail.value = response
    initEditForm()
    // Re-apply form values after DOM render to override Chrome autofill
    await nextTick()
    if (request !== detailRequestVersion || !active.value) return
    captureCleanSnapshot()
    openReturnedEditFromRoute()
  } catch (err) {
    if (request === detailRequestVersion && active.value) {
      const text = err instanceof Error ? err.message : '审批明细加载失败'
      error.value = text
      // 明细加载失败以 Element Plus message 播报；
      // 页面上的空态只保留一个占位说明，不再内联渲染错误提示条。
      notify.error(text)
    }
  } finally {
    if (request === detailRequestVersion) loading.value = false
  }
}

function returnToCatalog() {
  const { edit, ...query } = route.query
  void router.push({ name: 'pending-product-catalog', query })
}

function openReturnedEditFromRoute() {
  if (canWriteCatalog.value && route.query.edit === '1' && detail.value?.canResubmit) {
    openResubmitModal()
  }
}

const decisionPresets = {
  return: [
    { label: '资料不完整', value: '提交资料不完整，请补充缺失的证照或附件后重新提交。' },
    { label: '信息需核对', value: '商品信息与证照信息不一致，请核对后重新提交。' },
    { label: '证照已过期', value: '资质证照已过期，请更新有效证照后重新提交。' }
  ],
  reject: [
    { label: '不符合准入要求', value: '该商品资料不符合当前准入要求，本次申请不予通过。' },
    { label: '证照无效', value: '资质证照无效或无法核验，本次申请不予通过。' },
    { label: '价格依据不足', value: '价格依据不足，本次申请不予通过。' }
  ]
} as const

const decisionConfig = computed(() => decisionAction.value === 'return'
  ? {
      title: '退回修改',
      kicker: '退回申请人补充资料',
      message: '退回后，申请人可在「我发起的」中修改并重新提交，当前审批流程将重新开始。',
      label: '退回原因',
      placeholder: '请说明需要补充或修改的内容，例如：注册证附件不清晰，请重新上传。',
      confirmText: '确认退回',
      tone: 'warning' as const,
      presets: decisionPresets.return
    }
  : {
      title: '驳回申请',
      kicker: '终止当前审批',
      message: '驳回后本次申请将终止，申请人不能继续修改当前单据。请填写明确、可追溯的驳回理由。',
      label: '驳回理由',
      placeholder: '请说明驳回依据，例如：资质不符合准入要求，且无法补充有效证明。',
      confirmText: '确认驳回',
      tone: 'danger' as const,
      presets: decisionPresets.reject
    })

const decisionReasonValid = computed(() => decisionOpinion.value.trim().length > 0)

const decisionFooterHint = computed(() => {
  const count = decisionOpinion.value.trim().length
  return count ? `已填写 ${count} 字` : `${decisionConfig.value.label}必填`
})

function applyDecisionPreset(value: string) {
  decisionReasonKey.value = decisionReasonKey.value === value ? '' : value
  if (decisionReasonKey.value) decisionOpinion.value = value
}

function resetDecisionForm() {
  decisionOpinion.value = ''
  decisionReasonKey.value = ''
}

function closeDecisionModal() {
  if (submitting.value) return
  decisionModalOpen.value = false
  resetDecisionForm()
}

function openDecisionModal(action: 'return' | 'reject') {
  if (!detail.value?.canApprove || submitting.value || saving.value || loading.value) return
  decisionAction.value = action
  decisionApplicationNo.value = detail.value.applicationNo
  decisionOpinion.value = opinion.value.trim()
  decisionReasonKey.value = ''
  decisionModalOpen.value = true
}

async function submitDecision() {
  if (isViewOnly.value || submitting.value || saving.value || loading.value) return
  if (!detail.value?.canApprove) {
    notify.warning('当前账号无此节点审批权限')
    return
  }
  if (!decisionReasonValid.value) {
    notify.warning(`请先填写${decisionConfig.value.label}`)
    return
  }
  if (detail.value?.applicationNo !== decisionApplicationNo.value) {
    notify.warning('审批单已变更，请重新确认')
    closeDecisionModal()
    return
  }
  opinion.value = decisionOpinion.value.trim()
  const action = decisionAction.value
  const applicationNoAtSubmit = decisionApplicationNo.value

  submitting.value = true
  try {
    if (isEditing.value && isDirty.value) {
      await updatePendingProductApplication(applicationNoAtSubmit, buildPayload())
      refreshStore.changed()
      captureCleanSnapshot()
    }
    const result = await approvePendingProductApplication(applicationNoAtSubmit, action, opinion.value)
    refreshStore.changed({ catalogChanged: result.status === 'approved' })
    notify.success(
      action === 'return'
        ? '已退回修改，申请人可在「我发起的」中修改后重新提交'
        : '已驳回'
    )
    opinion.value = ''
    decisionModalOpen.value = false
    resetDecisionForm()
    await loadDetail()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '审批操作失败')
  } finally {
    submitting.value = false
  }
}

async function submitAction(action: 'approve') {
  if (!detail.value || submitting.value || saving.value || loading.value) return
  if (!detail.value.canApprove) {
    // 校验失败统一以 Element Plus message 播报，不在页面上内联渲染提示条。
    notify.warning('当前账号无此节点审批权限')
    return
  }
  submitting.value = true
  try {
    // Save form data first if dirty
    if (isEditing.value && isDirty.value) {
      await updatePendingProductApplication(detail.value.applicationNo, buildPayload())
      refreshStore.changed()
      captureCleanSnapshot()
    }
    const result = await approvePendingProductApplication(detail.value.applicationNo, action, opinion.value)
    refreshStore.changed({ catalogChanged: result.status === 'approved' })
    // 审批结果统一以 Element Plus message 播报，不在页面上内联渲染提示条。
    notify.success(
      action === 'approve'
        ? result.status === 'approved'
          ? '审批通过，已同步到医院目录'
          : `${currentApprovalNode.value}通过，已进入下一审批节点`
        : '审批完成'
    )
    opinion.value = ''
    await loadDetail()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '审批操作失败')
  } finally {
    submitting.value = false
  }
}

function isPendingApprovalStatus(status?: string) {
  return Boolean(status && (status === 'pending_initial' || status === 'pending_final' || status.startsWith('pending_step_')))
}

function openResubmitModal() {
  if (!detail.value?.canResubmit) return
  loadPartnerOptions()
  Object.assign(resubmitForm, {
    applicationType: detail.value.applicationType,
    productCode: detail.value.productCode,
    productName: detail.value.productName,
    genericName: detail.value.genericName,
    additionalFields: detail.value.additionalFields,
    aliasName: detail.value.aliasName,
    specModel: detail.value.specModel,
    brand: detail.value.brand || '',
    manufacturerName: detail.value.manufacturerName || '',
    supplierName: detail.value.supplierName || '',
    unit: detail.value.unit,
    purchasePrice: Number(detail.value.purchasePrice || 0),
    retailPrice: detail.value.retailPrice != null ? Number(detail.value.retailPrice) : null,
    minPurchaseQty: Number(detail.value.minPurchaseQty || 1),
    purchaseUnit: detail.value.purchaseUnit || '',
    conversionRate: Number(detail.value.conversionRate || 1),
    purchasePackageQty: Number(detail.value.purchasePackageQty ?? 1),
    udiCode: detail.value.udiCode || '',
    registrationNo: detail.value.registrationNo || '',
    registrationExpireDate: detail.value.registrationExpireDate === '-' ? '' : detail.value.registrationExpireDate,
    productionLicenseNo: detail.value.productionLicenseNo || '',
    businessLicenseNo: detail.value.businessLicenseNo || '',
    volumeBased: detail.value.volumeBased,
    centralizedProcurement: detail.value.centralizedProcurement,
    domestic: detail.value.domestic,
    contractCode: detail.value.contractCode || '',
    firstCategory: detail.value.firstCategory || '',
    secondCategory: detail.value.secondCategory || '',
    thirdCategory: detail.value.thirdCategory || '',
    chargeable: detail.value.chargeable,
    tenderSubCode: detail.value.tenderSubCode || '',
    qualificationAttachmentCount: detail.value.qualificationAttachmentCount,
    highValue: detail.value.highValue,
    coldChain: detail.value.coldChain,
    quotaManaged: detail.value.quotaManaged,
    keyMonitored: detail.value.keyMonitored,
    storageCondition: detail.value.storageCondition || '',
    changeReason: ''
  })
  captureResubmitSnapshot()
  resubmitModalOpen.value = true
}

function captureResubmitSnapshot() {
  resubmitCleanSnapshot.value = JSON.stringify(resubmitForm)
}

const isResubmitDirty = computed(() =>
  resubmitModalOpen.value && resubmitCleanSnapshot.value !== JSON.stringify(resubmitForm)
)

function closeResubmitModal() {
  if (submitting.value || saving.value) return
  if (isResubmitDirty.value && !window.confirm('当前修改尚未重新提交，确定关闭吗？')) {
    return
  }
  resubmitModalOpen.value = false
}

async function submitResubmitForm() {
  if (!detail.value?.canResubmit || submitting.value || saving.value) return
  if (!detail.value.enableOnly && resubmitForm.quotaManaged && (resubmitForm.highValue || resubmitForm.coldChain)) {
    notify.warning('高值耗材或冷链耗材不能设置为定数管理')
    return
  }
  submitting.value = true
  try {
    await resubmitPendingProductApplication(detail.value.applicationNo,
      detail.value.enableOnly ? { changeReason: resubmitForm.changeReason } : resubmitForm)
    refreshStore.changed()
    // 重新提交结果统一以 Element Plus message 播报。
    notify.success('已重新提交，按最新审批流从第一步开始审批')
    resubmitModalOpen.value = false
    captureResubmitSnapshot()
    await loadDetail()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '重新提交失败')
  } finally {
    submitting.value = false
  }
}

function canLeaveDetail() {
  if (submitting.value || saving.value) {
    notify.warning('正在提交操作，请稍候再离开')
    return false
  }
  if ((isDirty.value || isResubmitDirty.value) && !window.confirm('有未保存的修改，确定要离开吗？')) return false
  return true
}
onBeforeRouteLeave(canLeaveDetail)
onBeforeRouteUpdate((to, from) => {
  if (to.params.applicationNo !== from.params.applicationNo) return canLeaveDetail()
})
watch(applicationNo, no => {
  if (active.value && route.name === 'pending-product-approval-detail' && no && no !== detail.value?.applicationNo) {
    opinion.value = ''
    resubmitModalOpen.value = false
    void loadDetail()
  }
})
onActivated(() => {
  active.value = true
  if (!loading.value) void loadDetail()
})
onDeactivated(() => {
  active.value = false
  detailRequestVersion++
  loading.value = false
  resubmitModalOpen.value = false
})

onMounted(() => {
  loadDetail()
  loadPartnerOptions()
  window.addEventListener('beforeunload', handleBeforeUnload)
})
onUnmounted(() => {
  window.removeEventListener('beforeunload', handleBeforeUnload)
})

function handleBeforeUnload(e: BeforeUnloadEvent) {
  if (active.value && (isDirty.value || isResubmitDirty.value || submitting.value || saving.value)) {
    e.preventDefault()
  }
}
</script>

<template>
  <section class="approval-detail-page spd-catalog-detail">
    <header class="approval-detail-header">
      <div class="approval-detail-toolbar">
        <span>基础数据管理 / 待审批目录 / 审批详情</span>
        <SpdButton variant="solid" tone="primary" :disabled="submitting || saving" @click="returnToCatalog">
          <template #icon><ElIcon><EpArrowLeft /></ElIcon></template>
          返回待审批目录
        </SpdButton>
      </div>
      <p v-if="loading" class="approval-empty">正在加载审批明细...</p>
      <p v-else-if="error" class="approval-empty">{{ error }}</p>
      <template v-else-if="detail">
        <div class="approval-header-top-row">
          <div class="approval-heading">
            <div class="approval-identity">
              <h2 class="approval-product-title">{{ detail.productName }}</h2>
              <p class="approval-product-subtitle">
                <span>{{ detail.productCode || '无商品编码' }}</span>
                <span class="sep">·</span>
                <span>{{ detail.specModel || '无规格型号' }}</span>
              </p>
            </div>
            <div class="approval-heading-tags">
              <span class="approval-type-badge">{{ detail.applicationType }}</span>
              <SpdStatusChip :tone="approvalStatusChipTone(detail.approvalStatus)" :label="detail.statusLabel" dot />
            </div>
          </div>
          <!-- 审批动作区：图标统一走 Element Plus，与弹窗操作区语言一致。
               查看模式下完全不渲染任何动作按钮（只展示信息，不可修改）。 -->
          <div v-if="!isViewOnly" class="approval-actions">
            <SpdButton tone="primary" v-if="detail.canResubmit" @click="openResubmitModal">
              <template #icon><ElIcon><Edit /></ElIcon></template>
              {{ detail.enableOnly ? '重新提交启用申请' : '修改后重新提交' }}
            </SpdButton>
            <SpdButton label="驳回" tone="danger" variant="solid" v-if="isPendingApprovalStatus(detail.approvalStatus)"
              @click="openDecisionModal('reject')"
              :disabled="submitting || saving || !detail.canApprove">
              <template #icon><ElIcon><Close /></ElIcon></template>
            </SpdButton>
            <SpdButton label="退回修改" tone="warning" variant="solid" v-if="isPendingApprovalStatus(detail.approvalStatus)"
              @click="openDecisionModal('return')"
              :disabled="submitting || saving || !detail.canApprove">
              <template #icon><ElIcon><Refresh /></ElIcon></template>
            </SpdButton>
            <SpdButton tone="primary" variant="solid" class="save-btn" v-if="isEditing && isDirty"
              @click="saveChanges"
              :disabled="saving || submitting">
              <template #icon><ElIcon><Check /></ElIcon></template>
              {{ saving ? '保存中...' : '保存修改' }}
            </SpdButton>
            <SpdButton tone="success" variant="solid" v-if="isPendingApprovalStatus(detail.approvalStatus)"
              @click="submitAction('approve')"
              :disabled="submitting || saving || !detail.canApprove">
              <template #icon><ElIcon><CircleCheck /></ElIcon></template>
              {{ approveButtonText }}
            </SpdButton>
          </div>
        </div>
        <div class="approval-header-meta">
          <span><strong>审批单号</strong>{{ detail.applicationNo }}</span>
          <span><strong>申请人</strong>{{ detail.applicant }}</span>
          <span><strong>提交时间</strong>{{ detail.submitTime }}</span>
          <span><strong>创建时间</strong>{{ detail.createTime || '-' }}</span>
          <span><strong>修改时间</strong>{{ detail.updateTime || '-' }}</span>
        </div>
        <nav class="approval-detail-section-nav" aria-label="审批详情分区">
          <span>商品档案</span>
          <span>资质证照</span>
          <span>审批进度</span>
          <span>扩展信息</span>
        </nav>
      </template>
    </header>

    <template v-if="detail && !loading && !error">
      <div class="approval-detail-workspace">
        <div class="approval-detail-column">
          <section v-if="showChangeDiff" class="change-diff-section">
            <div class="approval-info-title">
              <ElIcon><Document /></ElIcon>
              <h4>字段变更对比</h4>
              <span v-if="changeItems.length" class="change-diff-count">共 {{ changeItems.length }} 项变更</span>
            </div>
            <p v-if="detail?.comparisonUnavailable" class="muted">历史申请缺少提交记录，医院目录中也找不到原商品，无法核对变更。</p>
            <p v-else-if="detail?.currentCatalogComparison" class="muted">历史申请缺少提交时的变更记录，以下按当前医院目录核对。</p>
            <div v-if="changeItems.length" class="change-diff-table-wrap">
              <table class="change-diff-table">
                <thead>
                  <tr>
                    <th scope="col">变更字段</th>
                    <th scope="col">变更前</th>
                    <th scope="col">变更后</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="item in changeItems" :key="item.fieldName">
                    <td>{{ item.fieldName }}</td>
                    <td>{{ item.beforeValue || '（空）' }}</td>
                    <td :class="{ 'change-diff-empty-value': !item.afterValue || item.afterValue === '（空）' }">{{ item.afterValue || '（空）' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
            <p v-else-if="!detail?.comparisonUnavailable" class="muted">未检测到字段变更。</p>
          </section>
          <div class="approval-info-grid">
            <div v-for="(group, groupIndex) in approvalInfoGroups.filter(group => group.type !== 'tags')" :key="group.title" class="approval-info-card">
              <header class="info-card-header">
                <span class="approval-section-index" aria-hidden="true">{{ String(groupIndex + 1).padStart(2, '0') }}</span>
                <div class="approval-section-copy">
                  <h4>{{ group.title }}</h4>
                  <p>{{ sectionCompletion(group.fields).filled }} / {{ sectionCompletion(group.fields).total }} 项已填写 · {{ sectionCompletion(group.fields).percent }}%</p>
                </div>
                <span class="icn" :class="group.iconClass" aria-hidden="true">
                  <ElIcon><component :is="group.icon" /></ElIcon>
                </span>
              </header>
              <div class="approval-section-progress" aria-hidden="true">
                <span :style="{ width: `${sectionCompletion(group.fields).percent}%` }" />
              </div>
              <div class="approval-info-fields">
                <div
                  v-for="f in group.fields"
                  :key="f.label"
                  class="field"
                  :class="{ highlight: f.highlight, full: f.full }"
                >
                  <span class="flabel">{{ f.label }}</span>
                  <span v-if="!isEditing || !f.key || !canChangeField(f.key)" class="fvalue">{{ f.value }}</span>
                  <el-select
                    v-else-if="f.key === 'manufacturerName' || f.key === 'supplierName'"
                    :disabled="submitting || saving" v-model="(editForm as any)[f.key]"
                    popper-class="spd-select-popper"
                    :placeholder="`请选择${f.label}`"
                    @change="handlePartnerSelectChange('edit', f.key)"
                  >
                    <el-option
                      v-for="item in withRetainedOption(
                        f.key === 'manufacturerName' ? manufacturerOptions : supplierOptions,
                        String((editForm as any)[f.key] || '')
                      )"
                      :key="item.code + item.name"
                      :label="`${item.name}（${item.code}）${item.status === 1 ? '' : ' · 已停用'}`"
                      :value="item.name"
                      :disabled="item.status !== 1"
                    />
                  </el-select>
                  <input
                    v-else
                    v-integer-quantity="['minPurchaseQty', 'conversionRate', 'purchasePackageQty'].includes(f.key)"
                    :disabled="submitting || saving" v-model="(editForm as any)[f.key]"
                    class="edit-input"
                    autocomplete="off"
                    :type="f.inputType || 'text'"
                    :maxlength="f.key === 'genericName' ? 100 : f.key === 'aliasName' ? 150 : undefined"
                    :step="f.inputType === 'number' ? (['minPurchaseQty', 'conversionRate', 'purchasePackageQty'].includes(f.key) ? '1' : '0.000001') : undefined"
                    :min="f.inputType === 'number' && ['minPurchaseQty', 'conversionRate', 'purchasePackageQty'].includes(f.key) ? 1 : undefined"
                  />
                </div>
              </div>
            </div>
          </div>
          <!-- ═══ Qualification / Certificate Hero Card ═══ -->
          <div v-if="qualificationInfo" class="qualification-card">
            <header class="info-card-header">
              <span class="approval-section-index" aria-hidden="true">03</span>
              <div class="approval-section-copy">
                <h4>资质证照信息</h4>
                <p>{{ sectionCompletion(qualificationInfo).filled }} / {{ sectionCompletion(qualificationInfo).total }} 项已填写 · {{ sectionCompletion(qualificationInfo).percent }}%</p>
              </div>
              <span class="icn green" aria-hidden="true"><ElIcon><FolderOpened /></ElIcon></span>
            </header>
            <div class="approval-section-progress" aria-hidden="true">
              <span :style="{ width: `${sectionCompletion(qualificationInfo).percent}%` }" />
            </div>
            <div class="qual-grid">
              <div v-for="q in qualificationInfo" :key="q.label" class="qual-item">
                <span class="q-icon"><ElIcon><component :is="q.icon" /></ElIcon></span>
                <div class="q-body">
                  <span class="qlabel">{{ q.label }}</span>
                  <span v-if="!isEditing || !q.key || !canChangeField(q.key)" class="qvalue">{{ q.value }}</span>
                  <!-- 注册证有效期：编辑态用 Element Plus 日历选择器（值仍是 YYYY-MM-DD 字符串） -->
                  <el-date-picker
                    v-else-if="q.key === 'registrationExpireDate'"
                    :disabled="submitting || saving"
                    v-model="(editForm as any)[q.key]"
                    type="date"
                    value-format="YYYY-MM-DD"
                    format="YYYY-MM-DD"
                    placeholder="请选择日期"
                    :clearable="true"
                    popper-class="spd-select-popper"
                    class="approval-date-picker"
                  />
                  <input
                    v-else
                    :disabled="submitting || saving" v-model="(editForm as any)[q.key]"
                    class="edit-input"
                    type="text"
                  />
                  <span v-if="q.extra && !isEditing" class="qextra">{{ q.extra }}</span>
                </div>
              </div>
              <PendingProductQualificationAttachments :application-no="applicationNo" />
            </div>
          </div>

        </div>
        <div class="approval-detail-column approval-detail-sidebar">
          <section class="approval-progress-card" aria-label="审批进度">
            <header class="info-card-header">
              <span class="approval-section-index" aria-hidden="true">04</span>
              <div class="approval-section-copy">
                <h3>审批进度</h3>
                <p>按节点查看当前审批流转</p>
              </div>
            </header>
            <div class="timeline-row">
              <div
                v-for="(node, index) in detail.timeline"
                :key="index"
                class="timeline-node"
                :class="node.status"
                :aria-current="node.status === 'active' ? 'step' : undefined"
              >
                <div class="dot" aria-hidden="true">{{ node.status === 'done' ? '✓' : node.status === 'active' ? '●' : '○' }}</div>
                <div class="connector"></div>
                <div class="node-info">
                  <div class="node-title">{{ node.title }}</div>
                  <div class="node-sub">{{ node.operator }} · {{ node.time }}</div>
                  <div v-if="node.opinion" class="node-sub">{{ node.opinion }}</div>
                </div>
              </div>
            </div>
          </section>
          <div v-for="group in approvalInfoGroups.filter(group => group.type === 'tags')" :key="group.title" class="approval-info-card">
            <header class="info-card-header">
              <span class="approval-section-index" aria-hidden="true">05</span>
              <div class="approval-section-copy">
                <h4>{{ group.title }}</h4>
                <p>{{ (group.booleans || []).filter(item => item.value).length }} / {{ (group.booleans || []).length }} 项已启用</p>
              </div>
            </header>
            <div class="tag-cloud">
              <template v-if="!isEditing || !canChangeField('storageCondition')">
                <span
                  v-for="b in group.booleans"
                  :key="b.label"
                  class="tag-pill"
                  :class="b.value ? 'yes' : 'no'"
                >
                  {{ b.value ? '✓' : '✗' }} {{ b.label }}
                </span>
                <span class="tag-pill storage"><ElIcon><Calendar /></ElIcon>{{ group.storage }}</span>
              </template>
              <template v-else>
                <label v-for="b in group.booleans" :key="b.label" class="edit-checkbox-label">
                  <input type="checkbox" :disabled="submitting || saving" v-model="(editForm as any)[b.field]" />
                  {{ b.label }}
                </label>
                <label class="edit-checkbox-label storage-label">
                  <span>储存条件</span>
                  <input :disabled="submitting || saving" v-model="editForm.storageCondition" class="edit-input" />
                </label>
              </template>
            </div>
            <div v-if="group.categories" class="approval-category-path">
              <div class="clabel">目录分类</div>
              <div v-if="!isEditing || !canChangeField('firstCategory')" class="cvalue">{{ group.categories }}</div>
              <div v-else class="category-edit-row">
                <input :disabled="submitting || saving" v-model="editForm.firstCategory" placeholder="一级分类" class="edit-input" />
                <input :disabled="submitting || saving" v-model="editForm.secondCategory" placeholder="二级分类" class="edit-input" />
                <input :disabled="submitting || saving" v-model="editForm.thirdCategory" placeholder="三级分类" class="edit-input" />
              </div>
            </div>
          </div>
          <!-- ═══ Approval Opinion（查看模式下不显示填写入口） ═══ -->
          <section v-if="!isViewOnly" class="approval-opinion-card">
            <header class="approval-section-title">
              <span class="approval-section-index" aria-hidden="true">06</span>
              <div class="approval-section-copy">
                <h3>审批意见</h3>
                <p>填写后将随当前审批节点留痕</p>
              </div>
            </header>
            <textarea
              v-model="opinion"
              aria-label="审批意见"
              rows="2"
              :disabled="submitting || saving || !detail.canApprove"
              placeholder="填写审批意见"
            ></textarea>
            <!-- 无权限提示：这是常驻说明（不是一次性报错），用普通 div + 次级文字样式呈现，
                 不再使用 <p class="inline-message"> 内联提示条。 -->
            <div v-if="isPendingApprovalStatus(detail.approvalStatus) && !detail.canApprove" class="opinion-tip">
              当前账号无此节点审批权限，仅可查看审批明细。
            </div>
            <!--
              驳回 / 退回修改 / 审批通过 三个按钮仅在 header 顶部出现一次。
              意见卡片只承载 textarea，避免重复操作。
            -->
            <p v-if="detail.canApprove" class="opinion-tip">
              审批通过时意见可留空，退回修改和驳回时请在弹窗中确认原因。
            </p>
          </section>
        </div>
        <CatalogAdditionalFields v-model="editForm.additionalFields" :readonly="!isEditing || !canChangeField('additionalFields') || saving || submitting" />
      </div>


      <!-- 【说明】原先这里用 <p class="inline-message"> / <p class="inline-message error">
           内联渲染「保存成功 / 保存失败 / 审批结果 / 审批报错」。
           这些都是**瞬时反馈**，现已统一改为 Element Plus message 弹层播报
           （见 composables/useNotify.ts 的 notify.success / notify.error / notify.warning），
           不再以 <p> 留在页面上占位、也不再挤压下方信息卡片。
           下面只保留「退回原因 / 驳回原因」——它们是审批流留存的**业务记录**，
           需要长期可见，因此以结构化卡片呈现，而不是一次性提示。 -->
      <section v-if="detail.initialReviewOpinion || detail.finalReviewOpinion || detail.approveOpinion || detail.returnReason || detail.rejectReason" class="approval-reason-card">
        <header class="approval-section-title">
          <span class="approval-section-index" aria-hidden="true">07</span>
          <div class="approval-section-copy">
            <h3>审批意见记录</h3>
            <p>审批流程中已留存的意见与原因</p>
          </div>
        </header>
        <div v-if="detail.initialReviewOpinion" class="approval-reason-item"><span class="reason-label">初审意见</span><span class="reason-text">{{ detail.initialReviewOpinion }}</span></div>
        <div v-if="detail.finalReviewOpinion" class="approval-reason-item"><span class="reason-label">终审意见</span><span class="reason-text">{{ detail.finalReviewOpinion }}</span></div>
        <div v-if="detail.approveOpinion && ![detail.finalReviewOpinion, detail.returnReason, detail.rejectReason].includes(detail.approveOpinion)" class="approval-reason-item"><span class="reason-label">审批意见</span><span class="reason-text">{{ detail.approveOpinion }}</span></div>
        <div v-if="detail.returnReason" class="approval-reason-item is-warning">
          <span class="reason-label">退回原因</span>
          <span class="reason-text">{{ detail.returnReason }}</span>
        </div>
        <div v-if="detail.rejectReason" class="approval-reason-item is-danger">
          <span class="reason-label">驳回原因</span>
          <span class="reason-text">{{ detail.rejectReason }}</span>
        </div>
      </section>

      <!-- 驳回 / 退回修改：统一使用 BaseModal，避免 Element Plus prompt 的定位与样式割裂。 -->
      <BaseModal
        :open="decisionModalOpen"
        :title="decisionConfig.title"
        :subtitle="`${decisionConfig.kicker} · ${decisionApplicationNo || '待审批目录'}`"
        width="600px"
        body-max-height="min(62vh, calc(100vh - 220px))"
        :tone="decisionConfig.tone"
        :close-on-overlay="!submitting"
        :show-close="!submitting"
        :loading="submitting"
        @close="closeDecisionModal"
      >
        <template #status>
          <span class="approval-decision-icon" :class="`is-${decisionConfig.tone}`">
            <ElIcon><component :is="decisionAction === 'return' ? Refresh : Close" /></ElIcon>
          </span>
        </template>
        <template #body>
          <div class="approval-decision-modal">
            <div class="approval-decision-alert" :class="`is-${decisionConfig.tone}`">
              <strong>{{ decisionAction === 'return' ? '此操作将退回申请人' : '此操作将终止当前审批' }}</strong>
              <span>{{ decisionConfig.message }}</span>
            </div>

            <div class="approval-decision-field">
              <div class="approval-decision-label-row">
                <label for="approval-decision-reason">{{ decisionConfig.label }}</label>
                <span class="required-mark">必填</span>
              </div>
              <textarea
                id="approval-decision-reason"
                v-model="decisionOpinion"
                :class="`is-${decisionConfig.tone}`"
                :placeholder="decisionConfig.placeholder"
                :disabled="submitting"
                rows="5"
                maxlength="300"
                autofocus
              ></textarea>
              <div class="approval-decision-counter">{{ decisionOpinion.length }} / 300</div>
            </div>

            <div class="approval-decision-presets">
              <p>常用说明（点击可快速填入，也可手动修改）</p>
              <div class="approval-decision-preset-list">
                <button
                  v-for="preset in decisionConfig.presets"
                  :key="preset.label"
                  type="button"
                  :class="{ active: decisionReasonKey === preset.value }"
                  :disabled="submitting"
                  @click="applyDecisionPreset(preset.value)"
                >
                  {{ preset.label }}
                </button>
              </div>
            </div>
          </div>
        </template>
        <template #foot-hint>{{ decisionFooterHint }}</template>
        <template #footer>
          <button class="approval-decision-btn" type="button" :disabled="submitting" @click="closeDecisionModal">取消</button>
          <button class="approval-decision-btn is-primary" :class="`is-${decisionConfig.tone}`" type="button" :disabled="submitting || !decisionReasonValid" @click="submitDecision">
            {{ submitting ? '处理中...' : decisionConfig.confirmText }}
          </button>
        </template>
      </BaseModal>

      <!-- ═══ Resubmit Modal ═══ -->
      <BaseModal
        :open="resubmitModalOpen"
        :title="detail?.enableOnly ? '重新提交启用申请' : '修改后重新提交'"
        :subtitle="detail?.applicationNo || '待审批目录'"
        width="1080px"
        body-max-height="70vh"
        @close="closeResubmitModal"
      >
      <template #body>
          <form id="resubmit-form" class="approval-create-form" @submit.prevent="submitResubmitForm">
            <div class="approval-create-scroll">
            <section class="approval-create-section">
            <h4>商品信息</h4>
            <div class="supplier-form-grid compact">
            <template v-if="!detail?.enableOnly">
            <label><span>申请类型</span><input :disabled="submitting || saving || !canChangeField('applicationType')" v-model="resubmitForm.applicationType" readonly /></label>
            <label><span>商品编码</span><input :disabled="submitting || saving || !canChangeField('productCode')" v-model.trim="resubmitForm.productCode" required /></label>
            <label><span>商品名称</span><input :disabled="submitting || saving || !canChangeField('productName')" v-model.trim="resubmitForm.productName" required /></label>
            <label><span>商品通用名</span><input v-model.trim="resubmitForm.genericName" maxlength="100" :disabled="submitting || saving || !canChangeField('genericName')" /></label>
            <label><span>商品别名</span><input v-model.trim="resubmitForm.aliasName" maxlength="150" :disabled="submitting || saving || !canChangeField('aliasName')" /></label>
            <label><span>规格型号</span><input :disabled="submitting || saving || !canChangeField('specModel')" v-model.trim="resubmitForm.specModel" required /></label>
            <label>
              <span>生产厂家</span>
              <el-select
                :disabled="submitting || saving || !canChangeField('manufacturerName')" v-model="resubmitForm.manufacturerName"
                popper-class="spd-select-popper"
                placeholder="请选择生产厂家"
                @change="handlePartnerSelectChange('resubmit', 'manufacturerName')"
              >
                <el-option
                  v-for="item in withRetainedOption(manufacturerOptions, resubmitForm.manufacturerName)"
                  :key="item.code + item.name"
                  :label="`${item.name}（${item.code}）${item.status === 1 ? '' : ' · 已停用'}`"
                  :value="item.name"
                  :disabled="item.status !== 1"
                />
              </el-select>
            </label>
            <label>
              <span>供应商</span>
              <el-select
                :disabled="submitting || saving || !canChangeField('supplierName')" v-model="resubmitForm.supplierName"
                popper-class="spd-select-popper"
                placeholder="请选择供应商"
                @change="handlePartnerSelectChange('resubmit', 'supplierName')"
              >
                <el-option
                  v-for="item in withRetainedOption(supplierOptions, resubmitForm.supplierName)"
                  :key="item.code + item.name"
                  :label="`${item.name}（${item.code}）${item.status === 1 ? '' : ' · 已停用'}`"
                  :value="item.name"
                  :disabled="item.status !== 1"
                />
              </el-select>
            </label>
            <label><span>单位</span><input :disabled="submitting || saving || !canChangeField('unit')" v-model.trim="resubmitForm.unit" required /></label>
            <label><span>采购价</span><input :disabled="submitting || saving || !canChangeField('purchasePrice')" v-model.number="resubmitForm.purchasePrice" type="number" min="0" step="0.000001" /></label>
            <label><span>中包装数量</span><input v-integer-quantity :disabled="submitting || saving || !canChangeField('conversionRate')" v-model.number="resubmitForm.conversionRate" type="number" min="1" step="1" /></label>
            <label><span>采购包装数量</span><input v-integer-quantity :disabled="submitting || saving || !canChangeField('purchasePackageQty')" v-model.number="resubmitForm.purchasePackageQty" type="number" min="1" step="1" /></label>
            <label><span>注册证号</span><input :disabled="submitting || saving || !canChangeField('registrationNo')" v-model.trim="resubmitForm.registrationNo" /></label>
            <label>
              <span>注册证有效期</span>
              <el-date-picker
                :disabled="submitting || saving || !canChangeField('registrationExpireDate')"
                v-model="resubmitForm.registrationExpireDate"
                type="date"
                value-format="YYYY-MM-DD"
                format="YYYY-MM-DD"
                placeholder="请选择日期"
                :clearable="true"
                popper-class="spd-select-popper"
                class="approval-date-picker"
              />
            </label>
            <label><span>一级分类</span><input :disabled="submitting || saving || !canChangeField('firstCategory')" v-model.trim="resubmitForm.firstCategory" /></label>
            <label><span>二级分类</span><input :disabled="submitting || saving || !canChangeField('secondCategory')" v-model.trim="resubmitForm.secondCategory" /></label>
            <label><span>三级分类</span><input :disabled="submitting || saving || !canChangeField('thirdCategory')" v-model.trim="resubmitForm.thirdCategory" /></label>
            <label><span>附件数量</span><input :disabled="submitting || saving || !canChangeField('qualificationAttachmentCount')" v-model.number="resubmitForm.qualificationAttachmentCount" type="number" min="0" /></label>
            <div class="dialog-toggle-row">
              <label><input :disabled="submitting || saving || !canChangeField('volumeBased')" v-model="resubmitForm.volumeBased" type="checkbox" /> 是否带量</label>
              <label><input :disabled="submitting || saving || !canChangeField('domestic')" v-model="resubmitForm.domestic" type="checkbox" /> 是否国产</label>
              <label><input :disabled="submitting || saving || !canChangeField('chargeable')" v-model="resubmitForm.chargeable" type="checkbox" /> 是否收费</label>
              <label><input :disabled="submitting || saving || !canChangeField('highValue')" v-model="resubmitForm.highValue" type="checkbox" /> 高值耗材</label>
              <label><input :disabled="submitting || saving || !canChangeField('coldChain')" v-model="resubmitForm.coldChain" type="checkbox" /> 冷链</label>
              <label><input :disabled="submitting || saving || !canChangeField('quotaManaged')" v-model="resubmitForm.quotaManaged" type="checkbox" /> 定数管理</label>
              <label><input :disabled="submitting || saving || !canChangeField('keyMonitored')" v-model="resubmitForm.keyMonitored" type="checkbox" /> 重点监控</label>
            </div>
            </template>
            </div>
            </section>

            <section class="approval-create-section">
            <CatalogAdditionalFields v-if="!detail?.enableOnly" v-model="resubmitForm.additionalFields" :readonly="!canChangeField('additionalFields') || saving || submitting" />
            <h4>说明</h4>
            <div class="supplier-form-grid compact">
            <label class="wide"><span>{{ detail?.enableOnly ? '重新提交说明' : '修改说明' }}</span><textarea :disabled="submitting || saving" v-model="resubmitForm.changeReason" placeholder="选填" /></label>
            </div>
            </section>
            </div>
          </form>
      </template>
      <template #footer>
              <SpdButton label="取消" tone="neutral" :disabled="submitting || saving" @click="closeResubmitModal"></SpdButton>
              <SpdButton label="重新提交" tone="primary" type="submit" form="resubmit-form" :disabled="submitting || saving">
                <template #icon><ElIcon><SelectIcon /></ElIcon></template>
              </SpdButton>
      </template>
      </BaseModal>

      <!-- ═══ Attachment Preview Modal ═══ -->

    </template>
  </section>
</template>

<style scoped src="../../styles/master-data/catalog-record-editor.css"></style>
<style scoped>
/* 详情页（查看 / 审批）内联编辑输入
   ---------------------------------------------------------------------
   审批模式下值是 .edit-input，查看模式下值是 .fvalue / .qvalue。
   两者必须看起来一致，否则「查看」和「审批」两个页面切换时字号、字重会跳变。

   【字重统一为不加粗】
   用户要求：商品基础信息 / 价格与采购 / 资质证照信息 / 业务属性
   这几块里的**值**一律不要加粗，保持加粗一致。
   标签（.flabel / .qlabel）保持 600 加粗以区分层级，
   值（.fvalue / .qvalue / .edit-input）统一 400 常规字重。 */
.edit-input {
  width: 100%;
  padding: 4px 8px;
  border: 1px solid var(--spd-p-border-strong);
  border-radius: 6px;
  font-size: var(--spd-font-size-base);
  font-weight: 400;
  line-height: 1.5;
  /* 输入文字：深色（此前误用浅色作文字，几乎不可见） */
  color: var(--spd-p-text-strong);
  background: var(--spd-p-bg);
  transition: border-color .2s;
  box-sizing: border-box;
}
.edit-input:focus {
  outline: none;
  border-color: var(--spd-p-info);
  box-shadow: var(--spd-p-shadow-1);
}
/* 数字输入（采购价 / 零售价 / 采购量等）一律左对齐，
   与同区块其它字段（商品编码、采购单位等）的文字起始位置保持一致。 */
.edit-input[type="number"] {
  text-align: left;
}

.edit-checkbox-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 400;
  border-radius: 4px;
  border: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg-muted);
  cursor: pointer;
  user-select: none;
}
.edit-checkbox-label input[type="checkbox"] {
  margin: 0;
}
.edit-checkbox-label.storage-label {
  display: inline-flex;
  gap: 6px;
  align-items: center;
}
.edit-checkbox-label.storage-label .edit-input {
  width: 120px;
  padding: 2px 6px;
  font-size: var(--spd-font-size-base);
}

.category-edit-row {
  display: flex;
  gap: 8px;
  align-items: center;
}
.category-edit-row .edit-input {
  flex: 1;
  min-width: 0;
}

.save-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.qual-item .edit-input {
  width: 100%;
  max-width: 200px;
}

.opinion-tip {
  margin: 4px 0 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: 1.5;
}

/* 审批意见记录（退回原因 / 驳回原因）
   ---------------------------------------------------------------------
   这两条是审批流留存的业务记录，需要长期可见，
   因此用结构化卡片承载，而不是一次性的 .inline-message 提示条。 */
.approval-reason-card {
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--surface);
  box-shadow: var(--spd-p-shadow-1);
  padding: 18px;
}

.approval-reason-item {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-top: 10px;
  border: 1px solid var(--spd-p-bg-muted);
  border-radius: 8px;
  background: var(--spd-p-bg);
  padding: 10px 12px;
}

.approval-reason-item .reason-label {
  flex-shrink: 0;
  border-radius: 6px;
  padding: 2px 8px;
  font-size: var(--spd-font-size-sm);
  font-weight: 700;
}

.approval-reason-item .reason-text {
  flex: 1;
  min-width: 0;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  line-height: 1.6;
  overflow-wrap: anywhere;
  white-space: normal;
}

.approval-reason-item.is-warning {
  border-color: var(--spd-p-warning-border);
  background: var(--spd-p-warning-bg);
}
.approval-reason-item.is-warning .reason-label {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-strong);
}

.approval-reason-item.is-danger {
  border-color: var(--spd-p-danger-border);
  background: var(--spd-p-danger-bg);
}
.approval-reason-item.is-danger .reason-label {
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
}

/* ── 审批详情：决策优先的信息架构 ── */
.approval-detail-page {
  gap: 14px;
}

.approval-detail-page :is(.approval-detail-header, .approval-info-card, .qualification-card, .change-diff-section, .approval-progress-card, .approval-opinion-card, .approval-reason-card, .catalog-additional) {
  /* 继承全局字体栈（--spd-font-family），不再写死系统字体 */
  font-family: inherit;
}

.approval-detail-toolbar {
  padding-bottom: 10px;
  color: var(--spd-text-secondary);
  /* 工具栏辅助文字：--spd-font-size-sm */
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.approval-detail-page .approval-detail-header {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px 22px 16px;
  background: var(--el-bg-color);
}

.approval-detail-toolbar,
.approval-header-top-row,
.approval-header-meta,
.approval-detail-section-nav {
  width: 100%;
}

.approval-heading {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 16px;
}

.approval-heading-tags {
  justify-content: flex-end;
}

.approval-current-node {
  display: none;
}

.approval-header-meta {
  display: grid !important;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 8px 18px;
  padding: 12px 0 0;
  border-top: 1px solid var(--spd-border-subtle);
}

.approval-header-meta > span {
  min-width: 0;
  overflow-wrap: anywhere;
}

.approval-detail-section-nav {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 10px 0 0;
  border-top: 1px solid var(--spd-border-subtle);
}

.approval-detail-section-nav span {
  padding: 4px 10px;
  border: 1px solid var(--spd-border-subtle);
  border-radius: 6px;
  color: var(--spd-text-secondary);
  /* 分节导航辅助标签：--spd-font-size-xs */
  font-size: var(--spd-font-size-xs);
  font-weight: 500;
  line-height: var(--spd-lh-tight);
}

.approval-detail-workspace {
  grid-template-columns: minmax(0, 1fr) minmax(260px, 22%);
  gap: 12px;
}

.approval-detail-column {
  gap: 12px;
}

.approval-detail-page .approval-info-card,
.approval-detail-page .qualification-card,
.approval-detail-page .approval-progress-card,
.approval-detail-page .approval-opinion-card,
.approval-detail-page .approval-reason-card,
.approval-detail-page .change-diff-section {
  border-radius: 10px !important;
  background: var(--el-bg-color) !important;
}

.approval-detail-page .info-card-header,
.approval-detail-page .approval-section-title {
  display: grid;
  grid-template-columns: 26px minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  position: static;
  margin: 0;
  padding: 10px 14px;
  border-bottom: 1px solid var(--spd-border-subtle);
}

.approval-detail-page .info-card-header::before,
.approval-detail-page .approval-section-title::before {
  content: none !important;
}

.approval-section-copy {
  min-width: 0;
}

.approval-section-copy h4,
.approval-section-copy h3 {
  margin: 0;
  color: var(--spd-text-heading);
  /* 区块标题：--spd-font-size-lg / --spd-lh-tight */
  font-size: var(--spd-font-size-lg);
  font-weight: 700;
  letter-spacing: -0.01em;
  line-height: var(--spd-lh-tight);
  white-space: nowrap;
}

.approval-section-copy p {
  margin: 2px 0 0;
  color: var(--spd-text-secondary);
  /* 次级说明：--spd-font-size-sm / --spd-lh-base */
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
  line-height: var(--spd-lh-base);
}

.approval-section-index {
  display: inline-grid;
  place-items: center;
  width: 26px;
  height: 26px;
  border: 1px solid rgba(31, 111, 109, 0.22);
  border-radius: 8px;
  background: #f2f7f7;
  color: #1f6f6d;
  font-family: var(--spd-font-family-mono);
  /* 序号角标：辅助信息 --spd-font-size-xs */
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
  letter-spacing: -0.04em;
}

.approval-section-progress {
  height: 4px;
  margin: 0 14px;
  border-radius: 999px;
  background: var(--el-fill-color-light);
  overflow: hidden;
}

.approval-section-progress > span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: #1f6f6d;
  transition: width 0.2s ease;
}

.info-card-header .icn {
  justify-self: end;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  background: var(--spd-p-info-bg);
  color: var(--spd-p-info);
  font-size: 14px;
}

.info-card-header .icn.green {
  background: var(--spd-p-success-bg);
  color: var(--spd-p-success);
}

.info-card-header .icn.orange {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-strong);
}

.approval-info-fields {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 20px;
  padding: 10px 14px 14px;
}

.approval-info-fields .field {
  gap: 3px;
}

.approval-info-fields .field .flabel,
.qual-item .q-body .qlabel {
  /* 字段标签：--spd-font-size-sm / --spd-lh-base */
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  line-height: var(--spd-lh-base);
}

.approval-info-fields .field .fvalue,
.qual-item .q-body .qvalue {
  /* 字段值：--spd-font-size-base / --spd-lh-base */
  font-size: var(--spd-font-size-base);
  font-weight: 400;
  line-height: var(--spd-lh-base);
}

.qual-grid {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 20px;
  padding: 6px 14px 12px;
}

.qual-item {
  padding: 8px 0 !important;
}

.approval-product-title {
  margin: 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-xl);
  font-weight: 700;
  line-height: 1.3;
  overflow-wrap: anywhere;
}

.approval-product-subtitle {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin: 4px 0 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.approval-heading-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.approval-current-node {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.approval-header-meta {
  display: grid !important;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 8px 16px;
}

.approval-header-meta > span {
  display: flex;
  align-items: baseline;
  gap: 6px;
  min-width: 0;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-sm);
}

.approval-header-meta strong {
  flex-shrink: 0;
  color: var(--spd-p-text-muted);
  font-weight: 600;
}

/* ── 驳回 / 退回修改弹窗 ── */
.approval-decision-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 9px;
  flex-shrink: 0;
}

.approval-decision-icon.is-warning {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-strong);
}

.approval-decision-icon.is-danger {
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
}

.approval-decision-modal {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.approval-decision-alert {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 11px 13px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg-muted);
}

.approval-decision-alert strong {
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

.approval-decision-alert span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: 1.6;
}

.approval-decision-alert.is-warning {
  border-color: var(--spd-p-warning-border);
  background: var(--spd-p-warning-bg);
}

.approval-decision-alert.is-warning strong {
  color: var(--spd-p-warning-strong);
}

.approval-decision-alert.is-danger {
  border-color: var(--spd-p-danger-border);
  background: var(--spd-p-danger-bg);
}

.approval-decision-alert.is-danger strong {
  color: var(--spd-p-danger-strong);
}

.approval-decision-label-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 7px;
}

.approval-decision-label-row label {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

.required-mark {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
}

#approval-decision-reason {
  display: block;
  width: 100%;
  box-sizing: border-box;
  padding: 10px 12px;
  border: 1px solid var(--spd-p-border-strong);
  border-radius: 8px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-strong);
  font: inherit;
  font-size: var(--spd-font-size-base);
  line-height: 1.65;
  resize: vertical;
  outline: none;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

#approval-decision-reason::placeholder {
  color: var(--spd-p-text-muted);
}

#approval-decision-reason.is-warning:focus {
  border-color: var(--spd-p-warning-strong);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--spd-p-warning) 16%, transparent);
}

#approval-decision-reason.is-danger:focus {
  border-color: var(--spd-p-danger-strong);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--spd-p-danger) 16%, transparent);
}

.approval-decision-counter {
  margin-top: 4px;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
  text-align: right;
}

.approval-decision-presets {
  padding-top: 12px;
  border-top: 1px solid var(--spd-p-border);
}

.approval-decision-presets > p {
  margin: 0 0 8px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.approval-decision-preset-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.approval-decision-preset-list button {
  min-height: 30px;
  padding: 0 10px;
  border: 1px solid var(--spd-p-border-strong);
  border-radius: 6px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  cursor: pointer;
  transition: all 0.15s ease;
}

.approval-decision-preset-list button:hover:not(:disabled) {
  border-color: var(--spd-p-primary);
  color: var(--spd-p-primary-text);
}

.approval-decision-preset-list button.active {
  border-color: var(--spd-p-primary);
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary-text);
  font-weight: 600;
}

.approval-decision-btn {
  min-width: 96px;
  min-height: 34px;
  padding: 0 18px;
  border: 1px solid var(--spd-p-border-strong);
  border-radius: var(--spd-p-control-radius, 6px);
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  cursor: pointer;
}

.approval-decision-btn:hover:not(:disabled) {
  background: var(--spd-p-bg-muted);
  color: var(--spd-p-text-strong);
}

.approval-decision-btn.is-primary.is-warning {
  border-color: var(--spd-p-warning-strong);
  background: var(--spd-p-warning);
  color: var(--spd-p-bg);
}

.approval-decision-btn.is-primary.is-danger {
  border-color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger);
  color: var(--spd-p-bg);
}

.approval-decision-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
</style>
