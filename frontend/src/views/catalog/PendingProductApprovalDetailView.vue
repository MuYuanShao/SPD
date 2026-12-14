<script setup lang="ts">
import { useAuthStore } from '../../stores/auth'
import CatalogAdditionalFields from "../../components/master-data/CatalogAdditionalFields.vue"
import { computed, nextTick, onActivated, onDeactivated, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { Teleport } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElIcon, ElMessageBox } from 'element-plus'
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
  purchasePackageQty: null as number | null,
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
  purchasePackageQty: null as number | null,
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
  editForm.purchasePackageQty = d.purchasePackageQty === null || d.purchasePackageQty === undefined ? null : Number(d.purchasePackageQty)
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

async function promptRequiredOpinion(action: 'return' | 'reject') {
  const applicationNo = detail.value?.applicationNo
  if (!detail.value?.canApprove || submitting.value || saving.value || loading.value) return
  const label = action === 'return' ? '退回' : '驳回'
  const title = action === 'return' ? '退回修改' : '驳回'

  try {
    const { value } = await ElMessageBox.prompt(`请填写${label}原因，申请人将看到这段说明。`, title, {
      inputType: 'textarea',
      inputValue: opinion.value,
      inputPattern: /\S/,
      inputErrorMessage: `请输入${label}原因`,
      confirmButtonText: `确认${label}`,
      cancelButtonText: '取消',
      showClose: false,
      closeOnClickModal: false
    })
    if (detail.value?.applicationNo === applicationNo && !isViewOnly.value) {
      opinion.value = value.trim()
      await submitAction(action)
    }
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') {
      notify.error(err instanceof Error ? err.message : `无法打开${label}原因弹窗`)
    }
  }
}

async function submitAction(action: 'approve' | 'return' | 'reject') {
  if (!detail.value || submitting.value || saving.value || loading.value) return
  if (!detail.value.canApprove) {
    // 校验失败统一以 Element Plus message 播报，不在页面上内联渲染提示条。
    notify.warning('当前账号无此节点审批权限')
    return
  }
  if ((action === 'return' || action === 'reject') && !opinion.value.trim()) {
    notify.warning(action === 'return' ? '退回修改必须填写退回原因' : '驳回必须填写审批意见')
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
        : action === 'return'
          ? '已退回修改，申请人可在"我发起的"中修改后重新提交'
          : '已驳回'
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
    purchasePackageQty:
      detail.value.purchasePackageQty === null || detail.value.purchasePackageQty === undefined
        ? null
        : Number(detail.value.purchasePackageQty),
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
  <section class="approval-detail-page">
    <header class="approval-detail-header">
      <div class="approval-detail-toolbar">
        <span>待审批目录 / 审批详情</span>
        <SpdButton variant="link" tone="primary" :disabled="submitting || saving" @click="returnToCatalog">
          <template #icon><ElIcon><EpArrowLeft /></ElIcon></template>
          返回待审批目录
        </SpdButton>
      </div>
      <p v-if="loading" class="approval-empty">正在加载审批明细...</p>
      <p v-else-if="error" class="approval-empty">{{ error }}</p>
      <template v-else-if="detail">
        <div class="approval-header-top-row">
          <div class="approval-heading">
            <span class="approval-type-badge">{{ detail.applicationType }}</span>
            <SpdStatusChip :tone="approvalStatusChipTone(detail.approvalStatus)" :label="detail.statusLabel" />
          </div>
          <!-- 审批动作区：图标统一走 Element Plus，与弹窗操作区语言一致。
               查看模式下完全不渲染任何动作按钮（只展示信息，不可修改）。 -->
          <div v-if="!isViewOnly" class="approval-actions">
            <SpdButton tone="primary" v-if="detail.canResubmit" @click="openResubmitModal">
              <template #icon><ElIcon><Edit /></ElIcon></template>
              {{ detail.enableOnly ? '重新提交启用申请' : '修改后重新提交' }}
            </SpdButton>
            <SpdButton label="驳回" tone="danger" variant="text" v-if="isPendingApprovalStatus(detail.approvalStatus)"
              @click="promptRequiredOpinion('reject')"
              :disabled="submitting || saving || !detail.canApprove">
              <template #icon><ElIcon><Close /></ElIcon></template>
            </SpdButton>
            <SpdButton label="退回修改" tone="neutral" variant="ghost" v-if="isPendingApprovalStatus(detail.approvalStatus)"
              @click="promptRequiredOpinion('return')"
              :disabled="submitting || saving || !detail.canApprove">
              <template #icon><ElIcon><Refresh /></ElIcon></template>
            </SpdButton>
            <SpdButton tone="primary" variant="ghost" class="save-btn" v-if="isEditing && isDirty"
              @click="saveChanges"
              :disabled="saving || submitting">
              <template #icon><ElIcon><Check /></ElIcon></template>
              {{ saving ? '保存中...' : '保存修改' }}
            </SpdButton>
            <SpdButton tone="primary" variant="solid" v-if="isPendingApprovalStatus(detail.approvalStatus)"
              @click="submitAction('approve')"
              :disabled="submitting || saving || !detail.canApprove">
              <template #icon><ElIcon><CircleCheck /></ElIcon></template>
              {{ approveButtonText }}
            </SpdButton>
          </div>
        </div>
        <div class="approval-header-meta">
          <span>{{ detail.applicationNo }}</span>
          <span class="sep">·</span>
          <span>{{ detail.applicant }}</span>
          <span class="sep">·</span>
          <span>{{ detail.submitTime }}</span>
          <span class="sep">·</span>
          <span>创建时间 {{ detail.createTime || '-' }}</span>
          <span class="sep">·</span>
          <span>修改时间 {{ detail.updateTime || '-' }}</span>
        </div>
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
            <div v-for="group in approvalInfoGroups.filter(group => group.type !== 'tags')" :key="group.title" class="approval-info-card">
              <div class="info-card-header">
                <span class="icn" :class="group.iconClass">
                  <ElIcon><component :is="group.icon" /></ElIcon>
                </span>
                <h4>{{ group.title }}</h4>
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
                    :step="f.inputType === 'number' ? (['minPurchaseQty', 'conversionRate', 'purchasePackageQty'].includes(f.key) ? '1' : '0.0001') : undefined"
                  />
                </div>
              </div>
            </div>
          </div>
          <!-- ═══ Qualification / Certificate Hero Card ═══ -->
          <div v-if="qualificationInfo" class="qualification-card">
            <div class="info-card-header">
              <span class="icn green"><ElIcon><FolderOpened /></ElIcon></span>
              <h4>资质证照信息</h4>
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
            <h3>审批进度</h3>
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
          <div class="info-card-header">
            <span class="icn" :class="group.iconClass">
              <ElIcon><component :is="group.icon" /></ElIcon>
            </span>
            <h4>{{ group.title }}</h4>
          </div>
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
                <span class="tag-pill storage">🌡 {{ group.storage }}</span>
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
            <div class="approval-section-title">
              <span class="swrap blue"><ElIcon><Document /></ElIcon></span>
              <h3>审批意见</h3>
            </div>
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
        <div class="approval-section-title">
          <span class="swrap blue"><ElIcon><Document /></ElIcon></span>
          <h3>审批意见记录</h3>
        </div>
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

      <!-- ═══ Resubmit Modal ═══ -->
      <Teleport to="body">
      <div v-if="resubmitModalOpen" class="attachment-preview-mask">
        <section class="supplier-dialog product-dialog approval-create-dialog" role="dialog" aria-modal="true">
          <header class="approval-create-head">
            <div>
              <p>{{ detail?.applicationNo }}</p>
              <h3>{{ detail?.enableOnly ? '重新提交启用申请' : '修改后重新提交' }}</h3>
            </div>
            <SpdButton icon-only variant="ghost" tone="neutral" type="button" aria-label="关闭" :disabled="submitting || saving" @click="closeResubmitModal">
          <template #icon><ElIcon><Close /></ElIcon></template>
        </SpdButton>
          </header>
          <form class="approval-create-form" @submit.prevent="submitResubmitForm">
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
            <label><span>采购价</span><input :disabled="submitting || saving || !canChangeField('purchasePrice')" v-model.number="resubmitForm.purchasePrice" type="number" min="0" step="0.0001" /></label>
            <label><span>中包装数量</span><input v-integer-quantity :disabled="submitting || saving || !canChangeField('conversionRate')" v-model.number="resubmitForm.conversionRate" type="number" min="0" step="1" /></label>
            <label><span>采购包装数量</span><input v-integer-quantity :disabled="submitting || saving || !canChangeField('purchasePackageQty')" v-model.number="resubmitForm.purchasePackageQty" type="number" min="0" step="1" /></label>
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
            <div class="dialog-actions approval-create-actions">
              <SpdButton label="取消" tone="neutral" :disabled="submitting || saving" @click="closeResubmitModal"></SpdButton>
              <SpdButton label="重新提交" tone="primary" type="submit" :disabled="submitting || saving">
                <template #icon><ElIcon><SelectIcon /></ElIcon></template>
              </SpdButton>
            </div>
          </form>
        </section>
      </div>
      </Teleport>

      <!-- ═══ Attachment Preview Modal ═══ -->

    </template>
  </section>
</template>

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
</style>
