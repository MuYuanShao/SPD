<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { Teleport } from 'vue'
import { Check, Columns3, ChevronDown, Eye, FileText, History, Plus, Search, Trash2, Upload, X, Pencil, Download } from '@lucide/vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import { useNotify } from '../../composables/useNotify'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { formatDateTime } from '../../utils/dateTime'
import {
  createLicense,
  fetchLicenseDetail,
  fetchLicenseOwnerOptions,
  fetchLicenseHistory,
  renewLicense,
  type LicenseOwnerOption,
  type LicenseRevision,
  fetchLicenseAttachmentBlob,
  fetchLicenseAttachments,
  fetchLicenses,
  removeLicense,
  updateLicense,
  uploadLicenseAttachment,
  type LicenseAttachment,
  type LicensePayload,
  type LicenseRow,
  type LicenseType
} from '../../api/licenses'
import { useFillHeightTable } from '../../composables/useFillHeightTable'
import { useAuthStore } from '../../stores/auth'

const authStore = useAuthStore()
const canWrite = computed(() => authStore.canWrite('license-management'))

const tabs: Array<{ type: LicenseType; label: string; ownerLabel: string }> = [
  { type: 'product', label: '商品证照', ownerLabel: '商品' },
  { type: 'supplier', label: '供应商证照', ownerLabel: '供应商' },
  { type: 'manufacturer', label: '厂家证照', ownerLabel: '厂家' },
  { type: 'contract', label: '合同管理', ownerLabel: '合同对象' }
]

const activeTab = ref<LicenseType>('product')
const activeTabInfo = computed(() => tabs.find((tab) => tab.type === activeTab.value) ?? tabs[0])

const notify = useNotify()

const rows = ref<LicenseRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const keyword = ref('')
const loading = ref(false)

const showFormModal = ref(false)
const editId = ref<number | null>(null)
const form = ref<LicensePayload>(emptyForm())
const saving = ref(false)
const formLoading = ref(false)
const renewalMode = ref(false)
const previousExpiry = ref('')
const formAttachmentFiles = ref<File[]>([])
const createdFormLicenseId = ref<number | null>(null)
const uploadedFormAttachmentCount = ref(0)
const ownerKeyword = ref('')
const ownerOptions = ref<LicenseOwnerOption[]>([])
const ownerLoading = ref(false)
const ownerPage = ref(1)
const ownerTotal = ref(0)
const historyOpen = ref(false)
const historyLoading = ref(false)
const historyError = ref(false)
const revisions = ref<Array<LicenseRevision & { snapshot: Record<string, any> }>>([])
const historyTitle = ref('')
const historyLicenseId = ref<number | null>(null)
const historyFileOpen = ref(false)
const ownerSearched = ref(false)
const ownerValidationRequested = ref(false)
const ownerInvalid = computed(() => !form.value.ownerId && (editId.value !== null || ownerValidationRequested.value))

async function searchOwners(pageNumber = 1) {
  ownerLoading.value = true
  try {
    const data = await fetchLicenseOwnerOptions(form.value.ownerType || activeTab.value, ownerKeyword.value, pageNumber)
    ownerSearched.value = true
    ownerOptions.value = data.rows
    ownerPage.value = pageNumber
    ownerTotal.value = data.total
  } catch (err) { notify.error(err instanceof Error ? err.message : '主体搜索失败') }
  finally { ownerLoading.value = false }
}
function selectOwner(owner: LicenseOwnerOption) {
  form.value.ownerId = owner.id
  form.value.ownerCode = owner.code
  form.value.ownerName = owner.name
  ownerKeyword.value = `${owner.name}（${owner.code}）`
  ownerOptions.value = []
}
function onOwnerInput() { form.value.ownerId = null; form.value.ownerCode = ''; form.value.ownerName = '' }
function resetOwner() {
  ownerSearched.value = false
  form.value.ownerId = null; form.value.ownerCode = ''; form.value.ownerName = ''
  ownerKeyword.value = ''; ownerOptions.value = []
}
async function openHistory(row: LicenseRow) {
  historyError.value = false
  historyLicenseId.value = row.id
  historyOpen.value = true; historyLoading.value = true; revisions.value = []; historyTitle.value = row.licenseName
  try {
    const data = await fetchLicenseHistory(row.id)
    revisions.value = data.history.map(item => ({ ...item, snapshot: JSON.parse(item.snapshotJson) }))
  } catch { historyError.value = true }
  finally { historyLoading.value = false }
}
function operationText(value: string) {
  return ({ create: '新增', update: '编辑', renew: '续证', attachment: '附件上传', baseline: '历史原版本', delete: '删除', mcp_import: 'MCP审批发布' } as Record<string, string>)[value] || value
}

const showAttachmentModal = ref(false)
const attachmentLicense = ref<LicenseRow | null>(null)
const attachments = ref<LicenseAttachment[]>([])
const attachmentsLoading = ref(false)
const previewBlobUrl = ref('')
const previewContentType = ref('')
const previewName = ref('')
const activeAttachmentId = ref<number>()
const attachmentImages = ref<Record<number, string | null>>({})
const imageViewer = ref<HTMLDialogElement | null>(null)
const enlargedImage = ref<{ url: string; name: string } | null>(null)
let attachmentRequest = 0
const activeAttachment = computed(() => attachments.value.find(item => item.id === activeAttachmentId.value))
const previewing = ref(false)
let previewRequest = 0
const attachmentDisplayNames = computed(() => {
  const counts = new Map<string, number>()
  return new Map(attachments.value.map(item => {
    const count = (counts.get(item.fileName) ?? 0) + 1
    counts.set(item.fileName, count)
    return [item.id, count === 1 ? item.fileName : `${item.fileName}（${count}）`] as const
  }))
})

function emptyForm(): LicensePayload {
  return {
    licenseType: activeTab.value,
    licenseName: '',
    licenseNo: '',
    ownerType: activeTab.value === 'contract' ? 'supplier' : activeTab.value,
    ownerId: null,
    ownerCode: '',
    ownerName: '',
    partyA: '',
    partyB: '',
    contractAmount: null,
    issueDate: '',
    expireDate: '',
    status: 1,
    remark: ''
  }
}

function typeLabel(type: LicenseType) {
  return tabs.find((tab) => tab.type === type)?.label ?? type
}

function statusText(row: LicenseRow) {
  const labels: Record<string, string> = { invalid: '失效', expired: '已过期', not_effective: '尚未生效', valid: '有效' }
  if (row.effectiveStatus) return labels[row.effectiveStatus] || row.effectiveStatus
  if (row.status === 0) return '失效'
  if (row.expireDate && row.expireDate < today()) return '已过期'
  return row.status === 1 ? '有效' : '失效'
}

function today() {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}

async function loadList() {
  loading.value = true
  try {
    const result = await fetchLicenses(activeTab.value, keyword.value, page.value, size.value)
    rows.value = result.rows
    total.value = result.total
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '证照列表加载失败')
  } finally {
    loading.value = false
  }
}

/** 翻页（MdPagination） */
function changePage(next: number) {
  page.value = next
  loadList()
}

/** 修改每页条数（MdPagination） */
function changeSize(next: number) {
  size.value = next
  page.value = 1
  loadList()
}

function switchTab(type: LicenseType) {
  activeTab.value = type
  page.value = 1
  keyword.value = ''
  loadList()
}

function onSearch() {
  page.value = 1
  loadList()
}

function resetFormAttachments() {
  formAttachmentFiles.value = []
  createdFormLicenseId.value = null
  uploadedFormAttachmentCount.value = 0
}

function closeFormModal() {
  if (saving.value) return
  showFormModal.value = false
  resetFormAttachments()
}

function selectFormAttachments(event: Event) {
  const input = event.target as HTMLInputElement
  const selected = Array.from(input.files ?? [])
  const invalid: string[] = []
  for (const file of selected) {
    if (!/\.(pdf|png|jpe?g|gif|webp)$/i.test(file.name) || file.size === 0) {
      invalid.push(file.name)
      continue
    }
    if (file.size > 20 * 1024 * 1024) {
      invalid.push(`${file.name}（超过20MB）`)
      continue
    }
    if (!formAttachmentFiles.value.some(existing => existing.name === file.name
        && existing.size === file.size && existing.lastModified === file.lastModified)) {
      formAttachmentFiles.value.push(file)
    }
  }
  input.value = ''
  if (invalid.length) notify.warning(`以下文件为空、超过20MB或格式不支持：${invalid.join('、')}。请选择 PDF 或图片文件。`)
}

function openCreateModal() {
  resetFormAttachments()
  renewalMode.value = false
  ownerKeyword.value = ''; ownerOptions.value = []; ownerSearched.value = false; ownerValidationRequested.value = false
  editId.value = null
  form.value = emptyForm()
  form.value.licenseType = activeTab.value
  showFormModal.value = true
}

async function openEditModal(row: LicenseRow, renewal = false) {
  if (formLoading.value) return
  formLoading.value = true
  try {
    const detail = await fetchLicenseDetail(row.id)
    resetFormAttachments()
    editId.value = row.id
    renewalMode.value = renewal
    previousExpiry.value = detail.expireDate || ''
    form.value = { ...detail, ownerType: detail.ownerType || (detail.licenseType === 'contract' ? 'supplier' : detail.licenseType),
      ownerId: detail.ownerId ?? null, revisionNo: detail.revisionNo,
      status: renewal ? 1 : detail.status, expireDate: renewal ? '' : detail.expireDate }
    ownerKeyword.value = detail.ownerName ? `${detail.ownerName}（${detail.ownerCode || ''}）` : ''
    ownerOptions.value = []; ownerSearched.value = false
    showFormModal.value = true
  } catch (err) { notify.error(err instanceof Error ? err.message : '证照详情加载失败') }
  finally { formLoading.value = false }
}

async function submitForm() {
  if (saving.value) return
  if (!form.value.licenseName.trim()) {
    notify.warning('证照名称为必填项')
    return
  }
  if (!form.value.ownerId) {
    ownerValidationRequested.value = true
    document.getElementById('license-owner-search')?.focus()
    return
  }
  saving.value = true
  try {
    if (editId.value === null) {
      if (createdFormLicenseId.value === null) {
        const result = await createLicense(form.value)
        createdFormLicenseId.value = result.id
        form.value.revisionNo = 1
      } else {
        await updateLicense(createdFormLicenseId.value, form.value)
        form.value.revisionNo = (form.value.revisionNo ?? 1) + 1
      }
      // Remove only acknowledged uploads so retries keep the same license and remaining files.
      while (formAttachmentFiles.value.length) {
        const file = formAttachmentFiles.value[0]
        await uploadLicenseAttachment(createdFormLicenseId.value, file, 'license')
        formAttachmentFiles.value.shift()
        uploadedFormAttachmentCount.value += 1
        form.value.revisionNo = (form.value.revisionNo ?? 1) + 1
      }
      notify.success(uploadedFormAttachmentCount.value ? '证照已新增，附件上传成功' : '证照已新增')
    } else if (renewalMode.value) {
      await renewLicense(editId.value, form.value)
      notify.success('续证已保存，到期联动按最新有效期自动恢复')
    } else {
      await updateLicense(editId.value, form.value)
      notify.success('证照已保存')
    }
    showFormModal.value = false
    resetFormAttachments()
    await loadList()
  } catch (err) {
    const detail = err instanceof Error ? err.message : '证照保存失败'
    if (createdFormLicenseId.value !== null) {
      notify.warning(`证照已保存，当前还有 ${formAttachmentFiles.value.length} 个附件未上传。本次保存未完成：${detail}。请重试保存。`)
      await loadList()
    } else {
      notify.error(detail)
    }
  } finally {
    saving.value = false
  }
}

async function confirmRemove(row: LicenseRow) {
  if (!window.confirm(`确认删除证照「${row.licenseName}」？删除后其附件一并失效。`)) return
  try {
    await removeLicense(row.id)
    notify.success('证照已删除')
    await loadList()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '证照删除失败')
  }
}

async function openAttachments(row: LicenseRow) {
  attachmentLicense.value = row
  attachments.value = []
  closePreview()
  showAttachmentModal.value = true
  await loadAttachments()
}

function clearAttachmentImages() {
  attachmentRequest += 1
  imageViewer.value?.close()
  enlargedImage.value = null
  Object.values(attachmentImages.value).forEach(url => { if (url) URL.revokeObjectURL(url) })
  attachmentImages.value = {}
}

function closeAttachments() {
  showAttachmentModal.value = false
  clearAttachmentImages()
  closePreview()
}

function isImageAttachment(item: LicenseAttachment) {
  return item.fileType?.startsWith('image/') || /\.(png|jpe?g|gif|webp)$/i.test(item.fileName)
}

function enlargeAttachment(item: LicenseAttachment) {
  const url = attachmentImages.value[item.id]
  if (!url || !imageViewer.value) return
  enlargedImage.value = { url, name: item.fileName }
  imageViewer.value.showModal()
}

async function loadAttachments() {
  if (!attachmentLicense.value) return
  clearAttachmentImages()
  const request = attachmentRequest
  attachmentsLoading.value = true
  try {
    const items = await fetchLicenseAttachments(attachmentLicense.value.id)
    if (request !== attachmentRequest) return
    attachments.value = items
    attachmentsLoading.value = false
    await Promise.all(items.filter(isImageAttachment).map(async item => {
      try {
        const { blob } = await fetchLicenseAttachmentBlob(item.id)
        if (request === attachmentRequest) attachmentImages.value[item.id] = URL.createObjectURL(blob)
      } catch {
        if (request === attachmentRequest) attachmentImages.value[item.id] = null
      }
    }))
  } catch (err) {
    if (request === attachmentRequest) notify.error(err instanceof Error ? err.message : '附件加载失败')
  } finally {
    if (request === attachmentRequest) attachmentsLoading.value = false
  }
}

async function handleUpload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || !attachmentLicense.value) return
  const licenseId = attachmentLicense.value.id
  try {
    await uploadLicenseAttachment(licenseId, file)
    input.value = ''
    if (showAttachmentModal.value && attachmentLicense.value.id === licenseId) await loadAttachments()
    await loadList()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '附件上传失败')
  }
}

async function previewAttachment(attachment: LicenseAttachment, revision?: number) {
  const request = ++previewRequest
  previewing.value = true
  try {
    const { blob, contentType } = await fetchLicenseAttachmentBlob(attachment.id, revision !== undefined && historyLicenseId.value !== null ? { licenseId: historyLicenseId.value, revision } : undefined)
    if (request !== previewRequest) return
    if (previewBlobUrl.value) URL.revokeObjectURL(previewBlobUrl.value)
    previewBlobUrl.value = URL.createObjectURL(blob)
    previewContentType.value = contentType
    previewName.value = attachment.fileName
    activeAttachmentId.value = attachment.id
  } catch (err) {
    if (request === previewRequest) notify.error(err instanceof Error ? err.message : '附件预览失败')
  } finally {
    if (request === previewRequest) previewing.value = false
  }
}

function closePreview() {
  previewRequest += 1
  previewing.value = false
  if (previewBlobUrl.value) URL.revokeObjectURL(previewBlobUrl.value)
  previewBlobUrl.value = ''
  previewContentType.value = ''
  previewName.value = ''
  activeAttachmentId.value = undefined
}

async function downloadAttachment(attachment: LicenseAttachment) {
  try {
    const { blob } = await fetchLicenseAttachmentBlob(attachment.id)
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = attachment.fileName
    link.click()
    URL.revokeObjectURL(url)
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '附件下载失败')
  }
}

const isContract = computed(() => activeTab.value === 'contract')

// ===== 统一列表：列宽拖拽 + 列设置 + 统一斑马纹表格 =====
const LICENSE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'licenseName', label: '证照名称', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 300 },
  { key: 'licenseNo', label: '证照编号', width: 170, visible: true, weight: 4, minWidth: 130, maxWidth: 240 },
  { key: 'owner', label: '所属主体', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 260 },
  { key: 'issueDate', label: '签发日期', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 180 },
  { key: 'expireDate', label: '有效期至', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 180 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 70, maxWidth: 130 },
  { key: 'attachmentCount', label: '附件', width: 80, visible: true, weight: 2, minWidth: 70, maxWidth: 120 },
  { key: 'createTime', label: '创建时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'updateTime', label: '修改时间', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 200 },
  { key: 'actions', label: '操作', width: 200, visible: true, fill: true, minWidth: 150, maxWidth: 280 }
]

const licenseCols = useListColumns({
  storageKey: 'spd-license-cols-v1',
  defaults: LICENSE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})
const licenseTableRef = licenseCols.tableRef
const fillHeightLicense = useFillHeightTable({ tableRef: licenseTableRef })

const isLicenseColVisible = (key: string) => licenseCols.isColumnVisible(key)
const licenseColWidth = (key: string) => licenseCols.columnWidth(key)
const licenseColBinding = (key: string) => licenseCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const licenseColSettingsAnchorRef = ref<HTMLElement | null>(null)
const licenseColSettingsPopRef = ref<HTMLElement | null>(null)
const licenseColSettingsPop = useColSettingsPopover({
  open: licenseCols.settingsOpen,
  anchorRef: licenseColSettingsAnchorRef,
  popRef: licenseColSettingsPopRef
})

/**
 * 「操作」列统一固定规则（与其它基础数据管理页一致）：
 * **表格出现横向滚动条时才固定；没有滚动条时不固定。**
 */
const licenseActionFix = useActionColumnFix()

/**
 * 绑定到 el-table-column 的 fixed 属性。
 *
 * 注意：必须摊平成顶层 computed。
 * setup 返回的普通对象不会被 Vue 模板自动解包，
 * 模板里写 licenseActionFix.actionFixedBinding 拿到的是
 * ComputedRef 对象本身而不是值，Element Plus 会当成「不固定」。
 */
const licenseActionFixed = computed(() => licenseActionFix.actionFixedBinding.value)

/** 表格渲染完成后开始观察横向溢出 */
watch(licenseTableRef, (tableRef) => licenseActionFix.observe(tableRef), { flush: 'post' })

/** 证照状态条配色：有效为成功色，其余（失效 / 已过期 / 尚未生效）为警示色 */
function licenseStatusChipTone(row: LicenseRow): SpdStatusChipTone {
  return statusText(row) === '有效' ? 'success' : 'warning'
}

/** 所属主体展示文案：合同展示双方，其余展示名称 + 编码 */
function licenseOwnerText(row: LicenseRow) {
  if (isContract.value) {
    return [row.partyA, row.partyB].filter(Boolean).join(' / ') || '-'
  }
  return [row.ownerName, row.ownerCode].filter(Boolean).join(' / ') || '-'
}

/** 所属主体副标题：合同展示所属主体，其余展示主体编码 */
function licenseOwnerSubText(row: LicenseRow) {
  if (isContract.value) {
    return `所属：${row.ownerName || '未关联'} / ${row.ownerCode || '-'}`
  }
  return row.ownerCode || ''
}

/** 签发日期 / 合同金额列的动态表头与内容 */
function licenseIssueHeader() {
  return isContract.value ? '合同金额' : '签发日期'
}

function licenseIssueValue(row: LicenseRow) {
  if (isContract.value) {
    return row.contractAmount != null ? `¥${row.contractAmount}` : '-'
  }
  return row.issueDate || '-'
}

/** 日期统一为 YYYY-MM-DD HH:MM:SS */
function formatListDateTime(value: unknown) {
  return formatDateTime(value)
}

onMounted(loadList)
onUnmounted(closePreview)
onUnmounted(clearAttachmentImages)
</script>

<template>
  <div class="license-page spd-unified-list">
    <MdPageHeader
      crumb="基础数据管理"
      title="证照管理"
    />

    <div class="license-tabs">
      <button
        v-for="tab in tabs"
        :key="tab.type"
        type="button"
        :class="['license-tab', { active: activeTab === tab.type }]"
        @click="switchTab(tab.type)"
      >
        {{ tab.label }}
      </button>
    </div>

    <div class="license-toolbar md-table-toolbar">
      <div class="license-search md-table-toolbar-main">
        <input
          v-model.trim="keyword"
          :placeholder="`搜索证照名称、编号、${activeTabInfo.ownerLabel}名称或编码`"
          @keyup.enter="onSearch"
        />
        <SpdButton label="查询" tone="primary" @click="onSearch">
          <template #icon><Search :size="16" /></template>
        </SpdButton>
      </div>
      <div class="md-table-toolbar-main">
        <SpdButton v-if="canWrite" tone="primary" @click="openCreateModal">
          <template #icon><Plus :size="16" /></template>
          新增{{ activeTabInfo.label }}
        </SpdButton>
      </div>
    </div>

    <!-- 请求失败统一由通用消息接口（Element Plus 消息弹层）抛出，
         不再在页面上方渲染内联错误条。 -->

    <MdDataTableCard>
      <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" ref="licenseColSettingsAnchorRef"
           
           
            @click="licenseCols.settingsOpen.value = !licenseCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="licenseCols.settingsOpen.value"
ref="licenseColSettingsPopRef"
:class="{ 'is-align-right': licenseColSettingsPop.align.value === 'right', 'is-align-up': licenseColSettingsPop.vertical.value === 'up' }"
:style="licenseColSettingsPop.popStyle.value"
:columns="licenseCols.columns.value"
:visible-column-count="licenseCols.visibleColumnCount.value"
@toggle="licenseCols.setColumnVisible"
@move="licenseCols.moveColumn"
@reset="licenseCols.resetColumns()"
@confirm="licenseCols.settingsOpen.value = false"
          />
        </div>
      </template>
      <template #meta-extra>
        <span class="md-chip primary">共 {{ total }} 条</span>
      </template>

      <div class="ulc-table-wrap">
        <el-table
          ref="licenseTableRef"
          v-loading="loading"
          class="ulc-table is-sticky"
          :data="rows"
          row-key="id"
          border
          stripe
          :max-height="fillHeightLicense.maxHeight" style="width: 100%"
          :empty-text="`暂无${activeTabInfo.label}数据，点击右上角新增`"

          @header-dragend="(width: number, oldWidth: number, column: any) => licenseCols.handleHeaderDragEnd(width, oldWidth, column)">
        <el-table-column
            column-key="licenseName"
          v-if="isLicenseColVisible('licenseName')"
          label="证照名称"
          v-bind="licenseColBinding('licenseName')"
        >
          <template #header>
            <span class="ulc-th-text">证照名称</span>
          </template>
          <template #default="{ row }">
            <div class="ulc-cell-stack">
              <span class="ulc-wrap-text ulc-strong">{{ row.licenseName }}</span>
              <span v-if="row.sourceSystem === 'MCP-UI'" class="ulc-sub ulc-wrap-text is-sub">MCP审批同步</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column
            column-key="licenseNo"
          v-if="isLicenseColVisible('licenseNo')"
          :label="isContract ? '合同编号' : '证照编号'"
          v-bind="licenseColBinding('licenseNo')"
        >
          <template #header>
            <span class="ulc-th-text">{{ isContract ? '合同编号' : '证照编号' }}</span>
          </template>
          <template #default="{ row }">
            <span class="ulc-wrap-text ulc-mono">{{ row.licenseNo || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column
            column-key="owner"
          v-if="isLicenseColVisible('owner')"
          :label="isContract ? '合同双方' : activeTabInfo.ownerLabel"
          v-bind="licenseColBinding('owner')"
        >
          <template #header>
            <span class="ulc-th-text">{{ isContract ? '合同双方' : activeTabInfo.ownerLabel }}</span>
          </template>
          <template #default="{ row }">
            <div class="ulc-cell-stack">
              <span class="ulc-strong ulc-wrap-text">{{ licenseOwnerText(row) }}</span>
              <span v-if="licenseOwnerSubText(row)" class="ulc-sub ulc-wrap-text is-sub">{{ licenseOwnerSubText(row) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column
            column-key="issueDate"
          v-if="isLicenseColVisible('issueDate')"
          :label="licenseIssueHeader()"
          v-bind="licenseColBinding('issueDate')"
          align="center"
        >
          <template #header>
            <span class="ulc-th-text">{{ licenseIssueHeader() }}</span>
          </template>
          <template #default="{ row }">
            <span class="ulc-wrap-text ulc-strong">{{ licenseIssueValue(row) }}</span>
          </template>
        </el-table-column>
        <el-table-column
            column-key="expireDate"
          v-if="isLicenseColVisible('expireDate')"
          label="有效期至"
          v-bind="licenseColBinding('expireDate')"
          align="center"
        >
          <template #header>
            <span class="ulc-th-text">有效期至</span>
          </template>
          <template #default="{ row }">
            <span class="ulc-time">{{ row.expireDate || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column column-key="createTime"v-if="isLicenseColVisible('createTime')" label="创建时间" v-bind="licenseColBinding('createTime')">
          <template #header>
            <span class="ulc-th-text">创建时间</span>
          </template>
          <template #default="{ row }">
            <span class="ulc-time">{{ row.createTime || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column column-key="updateTime"v-if="isLicenseColVisible('updateTime')" label="修改时间" v-bind="licenseColBinding('updateTime')">
          <template #header>
            <span class="ulc-th-text">修改时间</span>
          </template>
          <template #default="{ row }">
            <span class="ulc-time">{{ row.updateTime || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column
            column-key="status"
          v-if="isLicenseColVisible('status')"
          label="状态"
          v-bind="licenseColBinding('status')"
          align="center"
        >
          <template #header>
            <span class="ulc-th-text">状态</span>
          </template>
          <template #default="{ row }">
            <SpdStatusChip :tone="licenseStatusChipTone(row)" :label="statusText(row)" />
          </template>
        </el-table-column>
        <el-table-column
            column-key="attachmentCount"
          v-if="isLicenseColVisible('attachmentCount')"
          label="附件"
          v-bind="licenseColBinding('attachmentCount')"
          align="center"
        >
          <template #header>
            <span class="ulc-th-text">附件</span>
          </template>
          <template #default="{ row }">
            <span class="ulc-tag">{{ row.attachmentCount ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column column-key="actions"
 v-if="isLicenseColVisible('actions')"
 label="操作"
 v-bind="licenseColBinding('actions')"
 :fixed="licenseActionFixed">

          <template #header>

            <span class="ulc-th-text">操作</span>

          </template>

          <template #default="{ row }">
            <div class="ulc-actions">
              <button
                v-if="canWrite && row.sourceSystem !== 'MCP-UI'"
                type="button"
                class="ulc-action"
                :disabled="formLoading"
                @click="openEditModal(row)"
              >
                <Pencil :size="14" /> 编辑
              </button>
              <button
                v-if="canWrite && row.sourceSystem !== 'MCP-UI'"
                type="button"
                class="ulc-action"
                :disabled="formLoading"
                @click="openEditModal(row, true)"
              >
                续证
              </button>
              <button type="button" class="ulc-action" @click="openHistory(row)">
                历史
              </button>
              <button type="button" class="ulc-action" @click="openAttachments(row)">
                <FileText :size="14" /> 附件
              </button>
              <button
                v-if="canWrite && row.sourceSystem !== 'MCP-UI'"
                type="button"
                class="ulc-action is-danger"
                @click="confirmRemove(row)"
              >
                <Trash2 :size="14" /> 删除
              </button>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <MdEmptyState :text="`暂无${activeTabInfo.label}数据`" hint="点击右上角新增" />
        </template>
      </el-table>
      </div>
      <template #pagination>
        <MdPagination
          :page="page"
          :total-pages="Math.max(1, Math.ceil(total / size))"
          :total="total"
          :size="size"
          :loading="loading"
          @update:page="changePage"
          @update:size="changeSize"
        />
      </template>
    </MdDataTableCard>

    <!-- 新增 / 编辑证照 -->
    <Teleport to="body">
    <div v-if="showFormModal" class="attachment-preview-mask" @click.self="closeFormModal">
      <section class="license-form-dialog" role="dialog" aria-modal="true">
        <header class="lf-dialog-header">
          <div class="lf-dialog-title">
            <p>{{ activeTabInfo.label }}</p>
            <h3>{{ renewalMode ? '续证' : editId === null ? '新增' : '编辑' }}{{ activeTabInfo.label }}</h3>
            <span v-if="renewalMode" class="lf-dialog-tag lf-dialog-tag-renew">续证模式</span>
            <span v-else-if="editId !== null" class="lf-dialog-tag lf-dialog-tag-edit">编辑模式</span>
          </div>
          <SpdButton label="" tone="primary" aria-label="关闭" :disabled="saving" @click="closeFormModal">
          <template #icon><X :size="18" /></template>
        </SpdButton>
        </header>
        <form class="lf-dialog-form" @submit.prevent="submitForm">
          <div class="lf-dialog-scroll">
            <div class="spd-modal-form lf-dialog-form-grid">
              <label class="lf-field">
                <span>证照名称 <i class="lf-required" aria-hidden="true">*</i></span>
                <input v-model.trim="form.licenseName" required />
              </label>
              <label class="lf-field">
                <span>{{ isContract ? '合同编号' : '证照编号' }}</span>
                <input v-model.trim="form.licenseNo" />
              </label>
              <label v-if="isContract" class="lf-field">
                <span>所属主体类型</span>
                <el-select v-model="form.ownerType" :disabled="renewalMode && Boolean(form.ownerId)" popper-class="spd-select-popper" @change="resetOwner">
                  <el-option label="供应商" value="supplier" />
                  <el-option label="厂家" value="manufacturer" />
                  <el-option label="商品" value="product" />
                </el-select>
              </label>
              <div class="lf-field wide lf-owner-picker">
                <label for="license-owner-search"><span>所属主体 <i class="lf-required" aria-hidden="true">*</i></span></label>
                <div class="lf-owner-search" :class="{ 'lf-invalid': ownerInvalid }">
                  <input id="license-owner-search" v-model="ownerKeyword" placeholder="搜索名称或编码后选择主体" :aria-invalid="ownerInvalid" :aria-describedby="ownerInvalid ? 'license-owner-feedback' : undefined" @input="onOwnerInput" :disabled="renewalMode && Boolean(form.ownerId)" @keydown.enter.prevent="searchOwners()" />
                  <SpdButton aria-label="搜索所属主体" type="button" variant="text" tone="primary" icon-only :disabled="ownerLoading || (renewalMode && Boolean(form.ownerId))" @click="searchOwners()">
            <template #icon><Search :size="16" /></template>
          </SpdButton>
                </div>
                <div v-if="ownerOptions.length" class="lf-owner-options">
                  <button v-for="owner in ownerOptions" :key="owner.id" type="button" class="lf-owner-option-btn" @click="selectOwner(owner)">
                    {{ owner.name }}（{{ owner.code }}）
                  </button>
                  <div class="lf-owner-pager">
                    <SpdButton label="上一页" :disabled="ownerPage <= 1 || ownerLoading" @click="searchOwners(ownerPage - 1)"></SpdButton>
                    <span>{{ ownerPage }} / {{ Math.ceil(ownerTotal / 10) || 1 }}</span>
                    <SpdButton label="下一页" :disabled="ownerPage * 10 >= ownerTotal || ownerLoading" @click="searchOwners(ownerPage + 1)"></SpdButton>
                  </div>
                </div>
                <p v-if="ownerSearched && !ownerLoading && ownerTotal === 0" class="lf-owner-empty">没有匹配的有效主体</p>
                <p id="license-owner-feedback" v-if="ownerInvalid" class="lf-owner-error">
                  未关联有效主体，请选择后保存
                </p>
              </div>
              <template v-if="!isContract">
                <label class="lf-field">
                  <span>主体编码</span>
                  <input :value="form.ownerId ? form.ownerCode : ''" placeholder="选择主体后自动填入" readonly />
                </label>
              <label class="lf-field">
                <span>状态</span>
                <el-select v-model="form.status" popper-class="spd-select-popper">
                  <el-option label="有效" :value="1" />
                  <el-option label="失效" :value="0" />
                </el-select>
              </label>
                <label class="lf-field">
                  <span>签发日期</span>
                  <input v-model="form.issueDate" type="date" />
                </label>
              </template>
              <template v-else>
                <label class="lf-field">
                  <span>甲方</span>
                  <input v-model.trim="form.partyA" placeholder="医院/甲方名称" />
                </label>
                <label class="lf-field">
                  <span>乙方</span>
                  <input v-model.trim="form.partyB" placeholder="供应商/乙方名称" />
                </label>
                <label class="lf-field">
                  <span>合同金额</span>
                  <input v-model.number="form.contractAmount" type="number" step="0.01" min="0" placeholder="可选" />
                </label>
                <label class="lf-field">
                  <span>签订日期</span>
                  <input v-model="form.issueDate" type="date" />
                </label>
              </template>
              <label class="lf-field">
                <span>有效期至</span>
                <input v-model="form.expireDate" type="date" :required="renewalMode" />
                <small v-if="renewalMode">原有效期：{{ previousExpiry || '未维护' }}；续证须填写新有效期</small>
              </label>
              <template v-if="isContract">
              <label class="lf-field">
                <span>状态</span>
                <el-select v-model="form.status" popper-class="spd-select-popper">
                  <el-option label="有效" :value="1" />
                  <el-option label="失效" :value="0" />
                </el-select>
              </label>
              </template>
              <label class="lf-field wide lf-remark">
                <span>备注</span>
                <textarea v-model.trim="form.remark" rows="2" placeholder="可选，记录证照变更说明或续证进度" />
              </label>
            </div>
            <div v-if="editId === null" class="lf-dialog-upload">
              <div class="lf-upload-header">
                <div class="lf-upload-copy"><strong>证照附件</strong><small>支持多选 PDF 与图片，保存后上传</small></div>
                <label class="lf-btn lf-btn-secondary">
                  <Upload :size="15" /> 选择附件
                  <input type="file" hidden multiple aria-label="选择证照附件" accept=".pdf,.png,.jpg,.jpeg,.gif,.webp" @change="selectFormAttachments" />
                </label>
              </div>
              <p v-if="uploadedFormAttachmentCount" class="lf-upload-success">
                <Check :size="14" /> 已上传 {{ uploadedFormAttachmentCount }} 个附件
              </p>
              <ul v-if="formAttachmentFiles.length" class="lf-file-list">
                <li v-for="(file, index) in formAttachmentFiles" :key="`${file.name}-${file.size}-${file.lastModified}`">
                  <span class="lf-file-name" :title="file.name">{{ file.name }}</span>
                  <span class="lf-file-size">{{ (file.size / 1024).toFixed(1) }} KB</span>
                  <SpdButton label="移除" @click="formAttachmentFiles.splice(index, 1)">
            <template #icon><X :size="14" /></template>
          </SpdButton>
                </li>
              </ul>
            </div>
          </div>

          <div class="lf-dialog-actions">
            <SpdButton label="取消" tone="neutral" :disabled="saving" @click="closeFormModal"></SpdButton>
            <SpdButton class="lf-save" tone="primary" variant="solid" type="submit" :disabled="saving">
          <template #icon><Check :size="16" /></template>
          {{ saving ? '保存中...' : '保存' }}
        </SpdButton>
          </div>
        </form>
      </section>
    </div>
    </Teleport>

    <!-- 证照历史 -->
    <Teleport to="body">
    <div v-if="historyOpen" class="attachment-preview-mask" @click.self="historyOpen = false">
      <section class="lh-dialog" role="dialog" aria-modal="true">
        <header class="lh-dialog-header">
          <div class="lh-dialog-title">
            <p>历史记录</p>
            <h3>证照历史：{{ historyTitle }}</h3>
          </div>
          <SpdButton label="" tone="primary" aria-label="关闭" @click="historyOpen = false">
          <template #icon><X :size="18" /></template>
        </SpdButton>
        </header>
        <div class="lh-dialog-body">
          <p v-if="historyLoading" class="approval-empty">正在加载历史...</p>
          <p v-else-if="historyError" class="approval-empty" role="alert">历史记录加载失败，请关闭后重试</p>
          <div v-else-if="!revisions.length" class="lh-empty">
            <History :size="24" aria-hidden="true" />
            <strong>暂无历史版本</strong>
            <p>首次编辑或续证时会保留原版本。之后可按时间查看名称、编号、有效期和附件的变更。</p>
          </div>
          <article v-for="revision in revisions" :key="revision.revisionNo" class="lh-revision-item">
            <div class="lh-revision-header">
              <span class="lh-revision-badge">
                <FileText :size="13" />
                版本 {{ revision.revisionNo }}
              </span>
              <span class="lh-revision-type">{{ operationText(revision.operationType) }}</span>
              <span class="lh-revision-op">操作人：{{ revision.operatorName }}</span>
              <span class="lh-revision-time">{{ revision.createTime }}</span>
            </div>
            <div class="lh-revision-detail">
              <div class="lh-rev-row">
                <span class="lh-rev-label">证照名称</span>
                <span class="lh-rev-value">{{ revision.snapshot.licenseName }}</span>
              </div>
              <div class="lh-rev-row">
                <span class="lh-rev-label">证照编号</span>
                <span class="lh-rev-value">{{ revision.snapshot.licenseNo || '-' }}</span>
              </div>
              <div class="lh-rev-row">
                <span class="lh-rev-label">主体</span>
                <span class="lh-rev-value">{{ revision.snapshot.ownerName || '-' }}（{{ revision.snapshot.ownerCode || '-' }}）</span>
              </div>
              <div class="lh-rev-row">
                <span class="lh-rev-label">有效期</span>
                <span class="lh-rev-value">
                  {{ revision.snapshot.issueDate || '-' }} ~ {{ revision.snapshot.expireDate || '-' }}
                </span>
              </div>
              <div class="lh-rev-row">
                <span class="lh-rev-label">状态</span>
                <span class="lh-rev-value">
                  <SpdStatusChip
                    :tone="revision.snapshot.status === 1 ? 'success' : 'warning'"
                    :label="revision.snapshot.status === 1 ? '有效' : '失效'"
                  />
                </span>
              </div>
              <div class="lh-rev-row">
                <span class="lh-rev-label">备注</span>
                <span class="lh-rev-value">{{ revision.snapshot.remark || '-' }}</span>
              </div>
              <div class="lh-rev-row">
                <span class="lh-rev-label">当时附件</span>
                <span class="lh-rev-value lh-rev-files">
                  <template v-if="revision.snapshot.attachments?.length">
                    <SpdButton tone="primary" size="small" v-for="file in revision.snapshot.attachments"
                      :key="file.id"
                     
                     
                      @click="historyFileOpen = true; closePreview(); previewAttachment(file, revision.revisionNo)">
          <template #icon><Eye :size="13" /></template>
          {{ file.fileName }}
        </SpdButton>
                  </template>
                  <span v-else class="lh-rev-no-files">无</span>
                </span>
              </div>
            </div>
          </article>
        </div>
      </section>
    </div>
    </Teleport>

    <!-- 历史附件阅览 -->
    <Teleport to="body">
    <div v-if="historyFileOpen" class="attachment-preview-mask" @click.self="historyFileOpen = false; closePreview()">
      <section class="license-attachment-dialog" role="dialog" aria-modal="true">
        <header class="la-dialog-header">
          <div class="la-dialog-title">
            <p>历史附件</p>
            <h3>{{ previewName || '历史附件阅览' }}</h3>
          </div>
          <SpdButton label="" tone="primary" aria-label="关闭" @click="historyFileOpen = false; closePreview()">
          <template #icon><X :size="18" /></template>
        </SpdButton>
        </header>
        <div class="la-dialog-body">
          <div class="la-attachment-preview la-full-preview">
            <p v-if="previewing" class="approval-empty">正在加载附件...</p>
            <img
              v-else-if="previewBlobUrl && previewContentType.startsWith('image/')"
              :src="previewBlobUrl" :alt="previewName"
            />
            <iframe
              v-else-if="previewBlobUrl && previewContentType.includes('pdf')"
              :src="previewBlobUrl" :title="previewName"
            />
            <p v-else class="approval-empty">该格式请从历史记录中下载查看</p>
          </div>
        </div>
      </section>
    </div>
    </Teleport>

    <!-- 附件阅览 -->
    <Teleport to="body">
    <div v-if="showAttachmentModal" class="attachment-preview-mask" @click.self="closeAttachments">
      <section class="license-attachment-dialog" role="dialog" aria-modal="true">
        <header class="la-dialog-header">
          <div class="la-dialog-title">
            <p>附件预览</p>
            <h3>{{ attachmentLicense?.licenseName }}</h3>
          </div>
            <div v-if="canWrite && attachmentLicense?.sourceSystem !== 'MCP-UI'" class="la-upload-row">
              <label class="lf-btn lf-btn-secondary">
                <Upload :size="15" /> 上传附件
                <input type="file" hidden accept=".pdf,.png,.jpg,.jpeg,.gif,.webp" @change="handleUpload" />
              </label>
            </div>
          <SpdButton label="" tone="primary" aria-label="关闭" @click="closeAttachments">
          <template #icon><X :size="18" /></template>
        </SpdButton>
        </header>
        <div class="la-dialog-body la-gallery-body" :class="{ 'la-with-document': activeAttachment }">
          <div class="la-attachment-list">
            <strong class="la-attachment-count">附件 {{ attachments.length }} 个</strong>
            <p v-if="attachmentLicense?.sourceSystem === 'MCP-UI'">来源证照由MCP下发并经院内审批生效，变更请在MCP-UI发起。</p>
            <p v-if="attachmentsLoading" class="approval-empty">正在加载附件...</p>
            <p v-else-if="!attachments.length" class="approval-empty">暂无附件，请上传证照扫描件</p>
            <ul v-else class="la-attachment-items">
              <li v-for="item in attachments" :key="item.id" class="la-attachment-item" :class="{ 'la-active': item.id === activeAttachmentId }">
                <button v-if="attachmentImages[item.id]" type="button" class="la-image-thumbnail"
                  :aria-label="`放大 ${item.fileName}`" @click="enlargeAttachment(item)">
                  <img :src="attachmentImages[item.id] ?? undefined" :alt="item.fileName" />
                </button>
                <p v-else-if="isImageAttachment(item)" class="la-image-status" role="status">
                  {{ attachmentImages[item.id] === null ? '图片加载失败，可下载查看' : '正在加载图片…' }}
                </p>
                <div class="la-attachment-info">
                  <strong>{{ attachmentDisplayNames.get(item.id) }}</strong>
                  <span>{{ item.createTime }} · {{ item.size >= 1048576 ? `${(item.size / 1048576).toFixed(1)} MB` : `${(item.size / 1024).toFixed(1)} KB` }}</span>
                </div>
                <div class="la-attachment-actions">
                  <SpdButton v-if="!isImageAttachment(item)" label="预览" :aria-pressed="item.id === activeAttachmentId" :disabled="previewing" @click="previewAttachment(item)">
          <template #icon><Eye :size="14" /></template>
        </SpdButton>
                  <SpdButton label="下载" @click="downloadAttachment(item)">
          <template #icon><Download :size="14" /></template>
        </SpdButton>
                </div>
              </li>
            </ul>
          </div>
          <div v-if="activeAttachment" class="la-attachment-preview la-current-preview">
            <div v-if="activeAttachment" class="la-preview-tools">
              <span>{{ attachmentDisplayNames.get(activeAttachment.id) }}</span>
              <SpdButton label="下载" @click="downloadAttachment(activeAttachment)" />
              <SpdButton label="关闭预览" @click="closePreview" />
            </div>
            <template v-if="previewBlobUrl">
              <img v-if="previewContentType.startsWith('image/')" :src="previewBlobUrl" :alt="previewName" />
              <iframe v-else-if="previewContentType.includes('pdf')" :src="previewBlobUrl" :title="previewName" />
              <p v-else class="approval-empty">该文件类型不支持在线预览，请下载后查看：{{ previewName }}</p>
            </template>
          </div>
        </div>
        <dialog ref="imageViewer" class="la-image-viewer" aria-label="附件图片大图"
          @click.self="imageViewer?.close()">
          <div v-if="enlargedImage" class="la-image-viewer-content">
            <SpdButton label="关闭大图" @click="imageViewer?.close()" />
            <img :src="enlargedImage.url" :alt="enlargedImage.name" />
          </div>
        </dialog>
      </section>
    </div>
    </Teleport>
  </div>
</template>

<style scoped>
.license-toolbar {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 0;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 12px 16px;
  align-items: center;
  flex-wrap: wrap;
}
.license-search {
  display: flex;
  gap: 8px;
  align-items: center;
  flex: 1;
  max-width: 520px;
}
.license-search input {
  flex: 1;
  min-width: 0;
  /* 与标准列表页一致：控件总高 38px（box-sizing 统一后由 min-height 决定） */
  box-sizing: border-box;
  min-height: 38px;
  padding: 0 12px;
  /* 与标准列表页（科室库房目录）一致：边框走 --ulc-border 令牌 */
  border: 1px solid var(--ulc-border, var(--spd-p-border));
  border-radius: var(--ulc-radius, 4px);
  background: var(--ulc-bg-container, var(--spd-p-bg));
  color: var(--spd-text-primary);
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-base);
}
.license-search input:focus {
  outline: none;
  border-color: var(--ulc-primary, var(--spd-p-primary));
  box-shadow: var(--spd-p-shadow-1);
}
.license-form-dialog {
  width: min(1080px, calc(100vw - 32px)) !important;
  max-height: 92vh !important;
  display: flex !important;
  flex-direction: column;
  background: var(--spd-p-bg);
  border: 0 !important;
  border-radius: 16px !important;
  box-shadow: var(--spd-p-shadow-dialog);
  overflow: hidden;
}

.lf-dialog-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 18px 24px;
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  color: var(--spd-p-bg);
}

.lf-dialog-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.lf-dialog-title p {
  width: 100%;
  margin: 0 0 4px;
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
  letter-spacing: 0.5px;
  opacity: 0.85;
}

.lf-dialog-title h3 {
  margin: 0;
  font-size: var(--spd-font-size-xl);
  font-weight: 600;
  color: var(--spd-p-bg);
}

.lf-dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding: 14px 24px 18px;
  background: var(--spd-p-bg-subtle);
  border-top: 1px solid var(--spd-p-border);
}
.license-attachment-dialog {
  width: min(920px, calc(100vw - 32px)) !important;
  max-height: 92vh !important;
  display: flex !important;
  flex-direction: column;
  background: var(--spd-p-bg);
  border: 0 !important;
  border-radius: 16px !important;
  box-shadow: var(--spd-p-shadow-dialog);
  overflow: hidden;
}

.la-dialog-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 18px 24px;
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-hover));
  color: var(--spd-p-bg);
}

.la-dialog-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.la-dialog-title p {
  width: 100%;
  margin: 0 0 4px;
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
  letter-spacing: 0.5px;
  opacity: 0.85;
}
.la-dialog-title h3 {
  margin: 0;
  font-size: var(--spd-font-size-xl);
  font-weight: 600;
  color: var(--spd-p-bg);
}
.lh-dialog {
  width: min(760px, calc(100vw - 32px)) !important;
  max-height: 92vh !important;
  display: flex !important;
  flex-direction: column;
  background: var(--spd-p-bg);
  border: 0 !important;
  border-radius: 16px !important;
  box-shadow: var(--spd-p-shadow-dialog);
  overflow: hidden;
}

.lh-dialog-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 18px 24px;
  background: linear-gradient(135deg, var(--spd-p-text-secondary), var(--spd-p-text-secondary));
  color: var(--spd-p-bg);
}

.lh-dialog-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.lh-dialog-title p {
  width: 100%;
  margin: 0 0 4px;
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
  letter-spacing: 0.5px;
  opacity: 0.85;
}
.lh-dialog-title h3 {
  margin: 0;
  font-size: var(--spd-font-size-xl);
  font-weight: 600;
  color: var(--spd-p-bg);
}

</style>

<style scoped>
/* ============================================================
   Shared button system
   ============================================================ */
.lf-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  /* 与字段令牌同高（34px），与标准页弹窗里的次要按钮一致 */
  min-height: var(--spd-p-field-height);
  padding: 0 var(--spd-p-field-padding-x);
  border: 1px solid transparent;
  border-radius: var(--spd-p-field-radius);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  cursor: pointer;
  transition: background 0.18s, transform 0.18s, box-shadow 0.18s, color 0.18s;
  font-family: inherit;
}

.lf-btn:hover { transform: translateY(-1px); }
.lf-btn:active { transform: translateY(0); }
.lf-btn:disabled { opacity: 0.6; cursor: not-allowed; transform: none; }

.lf-btn-icon {
  width: 32px; min-height: 32px; padding: 0; justify-content: center;
}

.lf-btn-sm {
  min-height: 26px; padding: 2px 10px; font-size: var(--spd-font-size-sm); border-radius: 6px;
}

.lf-btn-primary {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}
.lf-btn-primary:hover:not(:disabled) {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  box-shadow: var(--spd-p-shadow-2);
}

/* 「选择附件 / 上传附件」按钮：外层用 <label> 包着隐藏的 file input，
   不能换成 SpdButton 组件（那样点击不到 input），
   但配色必须与标准页弹窗里的次要按钮一致：
   浅底 + 1px 描边 + 深色文字，hover 走主色（不再是旧的渐变实心）。 */
.lf-btn-secondary {
  background: var(--spd-p-btn-neutral-bg);
  color: var(--spd-p-btn-neutral-text);
  border-color: var(--spd-p-btn-neutral-border);
}

.lf-btn-secondary:hover:not(:disabled) {
  background: var(--spd-p-btn-neutral-hover-bg);
  color: var(--spd-p-primary);
  border-color: var(--spd-p-primary-border);
  box-shadow: none;
  transform: none;
}

.lf-btn-info {
  background: linear-gradient(135deg, color-mix(in srgb, var(--spd-p-success-text) 10%, transparent), color-mix(in srgb, var(--spd-p-info) 10%, transparent));
  color: var(--spd-p-primary-hover); border-color: color-mix(in srgb, var(--spd-p-success-text) 20%, transparent);
}
.lf-btn-info:hover:not(:disabled) {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-info));
  color: var(--spd-p-bg); box-shadow: var(--spd-p-shadow-2);
}

.lf-btn-danger {
  background: linear-gradient(135deg, color-mix(in srgb, var(--spd-p-danger) 10%, transparent), color-mix(in srgb, var(--spd-p-danger) 10%, transparent));
  color: var(--spd-p-danger); border-color: color-mix(in srgb, var(--spd-p-danger) 20%, transparent);
}
.lf-btn-danger:hover:not(:disabled) {
  background: linear-gradient(135deg, var(--spd-p-danger), var(--spd-p-danger));
  color: var(--spd-p-bg); box-shadow: var(--spd-p-shadow-2);
}

.lf-btn-ghost {
  width: 32px; min-height: 32px; padding: 0; justify-content: center;
  background: color-mix(in srgb, var(--spd-p-bg) 18%, transparent);
  color: var(--spd-p-bg); border-color: color-mix(in srgb, var(--spd-p-bg) 30%, transparent);
}
.lf-btn-ghost:hover { background: color-mix(in srgb, var(--spd-p-bg) 30%, transparent); }

/* ============================================================
   Page layout
   ============================================================ */
.license-page {
  max-width: 100%;
  margin: 0;
  padding: 24px 32px 40px;
  display: grid;
  gap: 16px;
  box-sizing: border-box;
  width: 100%;
  background: var(--md-bg-page, var(--spd-p-bg-subtle));
  color: var(--md-text, var(--spd-p-text));
  font-family: var(--spd-font-family);
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-base);
}

.license-tabs {
  display: flex;
  gap: 4px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 6px;
  background: var(--spd-p-bg);
  margin-bottom: 0;
  box-shadow: var(--spd-p-shadow-1);
}

.license-tab {
  border: none;
  background: transparent;
  padding: 0 16px;
  min-height: 34px;
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-secondary);
  cursor: pointer;
  border-radius: 6px;
  font-weight: 500;
  transition: color 0.18s ease, background 0.18s ease;
}
/* 页签高亮使用系统主题色，不再使用绿色 */
.license-tab:hover {
  color: var(--primary, var(--spd-p-info));
  background: color-mix(in srgb, var(--primary, var(--spd-p-info)) 10%, transparent);
}
.license-tab.active {
  color: var(--primary, var(--spd-p-info));
  background: color-mix(in srgb, var(--primary, var(--spd-p-info)) 12%, transparent);
  font-weight: 700;
}

/* ============================================================
   筛选区与工具条
   ------------------------------------------------------------
   筛选区已迁移为统一组件 <SpdFilterBar>，
   「新增」按钮已移入 MdDataTableCard 的 #toolbar 插槽，
   因此本页不再需要 .license-toolbar / .license-search 这两套局部样式
   （旧的 .license-search 还带 38px 控件高度与独立描边，
     与 styles/components/spd-input.css 的 34px 字段令牌不一致，
     正是「框中框」的来源之一，已随模板一并移除）。
   ============================================================ */

.license-message { color: var(--spd-p-success-strong); font-size: var(--spd-font-size-sm); margin: 0 0 8px; }
.license-error { color: var(--spd-p-danger-strong); font-size: var(--spd-font-size-sm); margin: 0 0 8px; }

/* ============================================================
   新增/编辑证照弹窗（内容层）
   ------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部操作条）由 BaseModal 统一提供，
   这里只描述**内容层**的补充样式。
   ============================================================ */
.lf-dialog-tag {
  padding: 3px 10px;
  border-radius: 999px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}
.lf-dialog-tag-renew {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-text);
}
.lf-dialog-tag-edit {
  background: var(--spd-p-success-bg);
  color: var(--spd-p-success-text);
}

.lf-dialog-form {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.lf-dialog-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
  padding: 16px 24px;
  background: var(--spd-p-bg);
  overflow-y: auto;
}

@media (max-width: 900px) {
  .lf-dialog-form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 600px) {
  .lf-dialog-form-grid { grid-template-columns: 1fr; }
}

.lf-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-muted);
  font-weight: 600;
}

.lf-field.wide { grid-column: 1 / -1; }

/* 字段控件统一到 styles/components/spd-input.css 的字段令牌
   （34px 高 / 字段圆角 / 1px 描边 / 0 var(--spd-p-field-padding-x) 内边距），
   与标准页弹窗里的输入框完全同款。 */
.lf-field input,
.lf-field select,
.lf-field textarea {
  box-sizing: border-box;
  min-height: var(--spd-p-field-height);
  height: var(--spd-p-field-height);
  padding: 0 var(--spd-p-field-padding-x);
  border: var(--spd-p-field-border-width) solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius);
  background: var(--spd-p-field-bg);
  color: var(--spd-p-field-text);
  font-size: var(--spd-font-size-base);
  transition: border-color 0.18s, box-shadow 0.18s;
}
.lf-field input:focus,
.lf-field select:focus,
.lf-field textarea:focus {
  outline: none;
  border-color: var(--spd-p-primary);
  box-shadow: var(--spd-p-shadow-1);
}
.lf-field input[readonly] { background: var(--spd-p-bg-muted); color: var(--spd-p-text-secondary); cursor: not-allowed; }
.lf-field textarea {
  height: auto;
  min-height: 72px;
  padding: 8px var(--spd-p-field-padding-x);
  line-height: var(--spd-lh-base);
  resize: vertical;
}
.lf-field small { color: var(--spd-p-text-muted); font-size: var(--spd-font-size-xs); }

/* el-select：只把**外层 .el-select** 撑满字段宽度，
   .el-select__wrapper 必须保持 Element Plus 原生的 display:flex
   （写成 display:block 会破坏 EP 的横向 flex 布局：
     占位文字上移溢出边框、下拉箭头跑到左上角）。
   详见 styles/master-data/master-dialog-standard.override.css 第 4 节。 */
.lf-dialog-form-grid .el-select {
  display: block;
  width: 100%;
}

.lf-dialog-form-grid .el-select__wrapper {
  display: flex;
  width: 100%;
}

.lf-dialog-form-grid .el-select__placeholder,
.lf-dialog-form-grid .el-select__selected-item {
  font-size: var(--spd-font-size-base) !important;
}

/* ============================================================
   Element Plus 中文日期选择器（el-date-picker）
   ------------------------------------------------------------
   原来用的是原生 <input type="date">：浏览器按**本地格式**渲染
   （中文系统下可能是 2026/11/30，英文系统下是 11/30/2026），
   与全站其它页面的中文日历不一致。

   换成 el-date-picker 后：
     - 面板是 Element Plus 的**中文日历**（星期名 / 月份名 / 每周起始日）
       （中文语言包由 main.ts 的 dayjs/locale/zh-cn + App.vue 的
        <el-config-provider :locale="zhCn"> 提供）；
     - value-format="YYYY-MM-DD" 保证 v-model 仍是 'YYYY-MM-DD' 字符串，
       与后端契约（license_document.issue_date / expire_date 是 DATE）完全一致；
     - format="YYYY-MM-DD" 保证输入框里显示的也是同一套格式。

   【弹窗内只保留一层边框】
     el-date-picker 的 DOM 是三层：
       外层 .el-input.el-date-editor   容器（不画边框）
       中层 .el-input__wrapper         唯一那一圈描边
       内层 .el-input__inner           真实输入层（**不能画边框**）
     若外层也画边框，就会出现「框里还有框」。
     这里把外层清空、描边交给 wrapper、内层彻底透明化。

   【弹层不被弹窗裁掉】
     日期面板被 teleport 到 body（popper-layer.css 已把 z-index 抬到遮罩之上），
     弹窗 body 的 overflow 只影响弹窗内部滚动，不会裁掉 body 上的浮层。
   ============================================================ */
.lf-dialog-form-grid .el-date-editor.el-input {
  display: block;
  width: 100%;
  /* 外层容器不画任何描边 */
  border: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 !important;
}

.lf-dialog-form-grid .el-date-editor .el-input__wrapper,
.lf-dialog-form-grid .el-date-editor.el-input__wrapper {
  display: flex;
  width: 100%;
  box-sizing: border-box;
  height: var(--spd-p-field-height) !important;
  min-height: var(--spd-p-field-height) !important;
  max-height: var(--spd-p-field-height) !important;
  /* 唯一那一圈描边 */
  border: 0 !important;
  border-radius: var(--spd-p-field-radius) !important;
  background: var(--spd-p-field-bg) !important;
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset !important;
  padding: 0 var(--spd-p-field-padding-x) !important;
  font-size: var(--spd-font-size-base) !important;
}

.lf-dialog-form-grid .el-date-editor .el-input__wrapper:hover {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border-hover) inset !important;
}

.lf-dialog-form-grid .el-date-editor .el-input__wrapper.is-focus {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-focus-border) inset,
    0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring) !important;
}

/* 内层输入层：彻底排除在实体边框之外（“框中框”的关键防线） */
.lf-dialog-form-grid .el-date-editor .el-input__inner,
.lf-dialog-form-grid .el-date-editor input {
  border: 0 !important;
  border-radius: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  outline: none !important;
  padding: 0 !important;
  height: 100% !important;
  min-height: 0 !important;
  max-height: none !important;
  color: var(--spd-p-field-text) !important;
  font-size: var(--spd-font-size-base) !important;
}

/* 占位文字颜色 */
.lf-dialog-form-grid .el-date-editor .el-input__inner::placeholder {
  color: var(--spd-p-field-placeholder, var(--spd-p-text-muted)) !important;
}

/* 日期选择器撑满字段宽度 */
.lf-date-picker {
  display: block;
  width: 100%;
}

.lf-remark { }

/* Owner picker */
.lf-owner-picker {
  grid-column: 1 / -1;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.lf-owner-search {
  display: flex;
  gap: 8px;
  align-items: center;
}

/* 主体搜索框同样走字段令牌（34px / 字段圆角 / 1px 描边） */
.lf-owner-search input {
  flex: 1;
  min-width: 0;
  box-sizing: border-box;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  padding: 0 var(--spd-p-field-padding-x);
  border: var(--spd-p-field-border-width) solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius);
  background: var(--spd-p-field-bg);
  color: var(--spd-p-field-text);
  font-size: var(--spd-font-size-base);
  transition: border-color 0.18s, box-shadow 0.18s;
}

.lf-owner-search input:focus {
  outline: none;
  border-color: var(--spd-p-primary);
  box-shadow: var(--spd-p-shadow-1);
}

.lf-owner-options {
  display: grid;
  gap: 6px;
  max-height: 200px;
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  padding: 10px;
  background: var(--spd-p-bg);
}

.lf-owner-option-btn {
  display: block;
  width: 100%;
  text-align: left;
  padding: 6px 10px;
  border: none;
  border-radius: 6px;
  background: transparent;
  font: inherit;
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text);
  cursor: pointer;
  transition: background 0.15s;
}
.lf-owner-option-btn:hover { background: var(--spd-p-primary-bg); }

.lf-owner-pager {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-top: 6px;
  border-top: 1px solid var(--spd-p-bg-muted);
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-muted);
}

.lf-owner-empty {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  margin: 0;
}

.lf-owner-selected { }

.lf-owner-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  background: color-mix(in srgb, var(--spd-p-success) 12%, transparent);
  color: var(--spd-p-success-text);
}

.lf-owner-tag-warn {
  background: color-mix(in srgb, var(--spd-p-warning) 12%, transparent);
  color: var(--spd-p-warning-text);
}

/* Upload section */
.lf-dialog-upload {
  display: grid;
  gap: 8px;
  padding: 14px 24px;
  background: var(--spd-p-bg);
  border-bottom: 1px solid var(--spd-p-border);
}

.lf-upload-header {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.lf-upload-header > span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}
.lf-upload-header > small { color: var(--spd-p-text-muted); font-size: var(--spd-font-size-sm); }

.lf-upload-success {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-success-text);
  margin: 0;
}

.lf-file-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 6px;
}

.lf-file-list li {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 12px;
  /* 附件行：纯白底 + 细分隔线边框，不再是灰底卡片（去掉框中框） */
  background: var(--spd-p-bg);
  border-radius: 8px;
  border: 1px solid var(--spd-p-border-subtle);
}

/* 「移除」按钮：常态浅底 + 深色图标，hover 才转危险红
   （绝不能用纯黑 / 黑底黑字，浅色弹窗底上会看不清）。 */
.lf-file-remove {
  border-color: var(--spd-p-border) !important;
  background: var(--spd-p-bg) !important;
  color: var(--spd-p-text-secondary) !important;
}

.lf-file-remove:hover:not(:disabled):not(.is-loading) {
  border-color: var(--spd-p-danger-border) !important;
  background: var(--spd-p-danger-bg) !important;
  color: var(--spd-p-danger) !important;
}

.lf-file-remove .spd-btn__icon,
.lf-file-remove svg {
  color: currentColor;
}

.lf-file-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text);
}

.lf-file-size {
  font-size: var(--spd-font-size-xs);
  color: var(--spd-p-text-muted);
  white-space: nowrap;
  flex-shrink: 0;
}

.lf-upload-hint {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.lf-dialog-message {
  padding: 0 24px;
  margin: 0;
}

/* ============================================================
   附件阅览弹窗（内容层）
   ------------------------------------------------------------
   外壳由 BaseModal 提供。
   ============================================================ */
.la-dialog-body {
  display: grid;
  grid-template-columns: 264px minmax(0, 1fr);
  gap: 0;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

@media (max-width: 800px) {
  .la-dialog-body { grid-template-columns: 1fr; }
}

.la-attachment-list {
  display: flex;
  flex-direction: column;
  border-right: 1px solid var(--spd-p-border);
  overflow: hidden;
  background: var(--spd-p-bg-muted);
}

.la-upload-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--spd-p-bg-muted);
  background: var(--spd-p-bg);
}
.la-upload-row span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.la-attachment-items {
  list-style: none;
  margin: 0;
  padding: 0;
  flex: 1;
  overflow-y: auto;
}

.la-attachment-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--spd-p-bg-muted);
  background: var(--spd-p-bg);
  transition: background 0.15s;
}
.la-attachment-item:hover { background: var(--spd-p-primary-bg); }

.la-attachment-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.la-attachment-info strong {
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.la-attachment-info span {
  font-size: var(--spd-font-size-xs);
  color: var(--spd-p-text-muted);
}

.la-attachment-actions {
  display: flex;
  gap: 6px;
  flex-shrink: 0;
}

.la-attachment-preview {
  flex: 1;
  min-height: 0;
  /* 内容区可滚动：整图超出时内部滚动，不再被裁掉 */
  overflow: auto;
  background: var(--spd-p-bg-muted);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 16px;
}

.la-full-preview {
  width: 100%;
  height: 100%;
  min-height: 500px;
  border-radius: 0;
}

.la-attachment-preview img,
.la-attachment-preview iframe {
  max-width: 100%;
  max-height: 100%;
  width: 100%;
  height: 100%;
  border: none;
  object-fit: contain;
}

/* 预览图片：可点击放大 */
.la-preview-image {
  cursor: zoom-in;
  border-radius: 6px;
  background: var(--spd-p-bg);
}

.la-preview-tip {
  margin: 0;
  flex-shrink: 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.la-preview-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  color: var(--spd-p-text-secondary);
}
.la-preview-placeholder p {
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-muted);
}

/* ============================================================
   附件大图查看器（内容层）
   ---------------------------------------------------------------------
   参照标准页「待审批目录 → 资质阅览」的 .qual-viewer 结构：
     内容区（大图区）
   用户要求：放大查看界面**只保留下载相关的按钮**，其它按钮去掉，
   因此这里没有左右翻看导航，只有「下载」与「关闭」。
   外壳（遮罩 / 头部 / 底部条）由 BaseModal 统一提供。
   ============================================================ */
.la-viewer-head-text {
  display: grid;
  gap: 2px;
  min-width: 0;
  margin-bottom: 8px;
}

.la-viewer-head-text strong {
  overflow: hidden;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.la-viewer-head-text span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
}

.la-viewer-body {
  position: relative;
  flex: 1 1 auto;
  min-height: 0;
  display: grid;
  place-items: center;
  padding: 16px;
  background: var(--spd-p-bg);
  overflow: auto;
}

.la-viewer-image {
  display: block;
  max-width: 100%;
  max-height: calc(100vh - 220px);
  object-fit: contain;
}

.la-viewer-pdf {
  display: block;
  width: 100%;
  height: calc(100vh - 220px);
  border: 0;
}

/* 底部：一条上边框 + 纯白底，右下角只放「下载」 */
.la-viewer-foot-label {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

/* ============================================================
   证照历史弹窗（内容层）
   ============================================================ */
.lh-dialog-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 0;
  /* 内容区纯白底 */
  background: var(--spd-p-bg);
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.lh-revision-item {
  border: 1px solid var(--spd-p-border);
  border-radius: 12px;
  overflow: hidden;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-1);
}

.lh-revision-header {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 16px;
  background: linear-gradient(135deg, var(--spd-p-bg-muted), var(--spd-p-bg-muted));
  border-bottom: 1px solid var(--spd-p-border);
}

.lh-revision-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 10px;
  border-radius: 999px;
  background: linear-gradient(135deg, color-mix(in srgb, var(--spd-p-info) 15%, transparent), color-mix(in srgb, var(--spd-p-primary-strong) 15%, transparent));
  color: var(--spd-p-primary);
  font-size: var(--spd-font-size-sm);
  font-weight: 700;
}

.lh-revision-type {
  padding: 2px 10px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--spd-p-warning) 12%, transparent);
  color: var(--spd-p-warning-text);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.lh-revision-op,
.lh-revision-time {
  font-size: var(--spd-font-size-sm);
  color: var(--spd-p-text-secondary);
}

.lh-revision-detail {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 8px 16px;
  padding: 14px 16px;
}

.lh-rev-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.lh-rev-label {
  font-size: var(--spd-font-size-xs);
  color: var(--spd-p-text-muted);
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.5px;
}

.lh-rev-value {
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text);
  font-weight: 500;
}

.lh-rev-files {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
}

/* 「查看附件」按钮：
   旧写法把文件名（.png 等长文本）直接塞进按钮，
   SpdButton 的 icon 槽与文字槽在窄列里会挤在一起 → 图标与文字重叠、
   文案溢出按钮。改为固定文案「查看附件」，
   并约束图标不收缩 + 文字省略号，保证图标与文字不重叠。
   ⚠️ 按钮几何（高度 / 圆角 / 字号）一律由 SpdButton + palette.css 提供，
      这里不覆写 display / height，避免与全站统一几何漂移。 */
.lh-rev-file-btn {
  gap: 4px;
  white-space: nowrap;
  max-width: 100%;
}

.lh-rev-file-btn .spd-btn__icon,
.lh-rev-file-btn svg {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: currentColor;
}

/* 文字槽（SpdButton 的默认插槽直接落在 button 上，这里约束其内的文本节点） */
.lh-rev-file-btn > span:not(.spd-btn__icon):not(.spd-btn__spinner) {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  min-width: 0;
}

.lh-rev-no-files {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

/* 【已移除】本文件原有的 .status-badge 局部样式（圆角 999px + 自定义配色）。
   列表状态条统一改用 <SpdStatusChip>（styles/components/spd-status-chip.css），
   全站共享同一套高度 / 内边距 / 圆角 / 浅底深字配色。 */

/* Legacy overrides */
.license-owner-search { display: flex; gap: 8px; }
.license-owner-search input { flex: 1; min-width: 0; }
.license-owner-options { display: grid; gap: 6px; max-height: 230px; overflow: auto; border: 1px solid var(--spd-p-border); padding: 10px; }
.license-owner-options > button { text-align: left; }
.lf-dialog-scroll { flex: 1; min-height: 0; overflow-y: auto; }
.lf-dialog-actions .lf-save { background: var(--spd-p-primary) !important; color: var(--spd-p-text-on-primary) !important; }
.lf-required, .lf-owner-error { color: var(--spd-p-danger-strong); }
.lf-owner-error { margin: 0; font-size: var(--spd-font-size-sm); }
.lf-owner-search { position: relative; }
body .license-form-dialog .lf-owner-search input { padding-inline-end: 48px !important; }
body .license-form-dialog .lf-owner-search.lf-invalid input { border-color: var(--spd-p-danger-strong) !important; }
body .license-form-dialog .lf-field input[readonly] { background: var(--spd-p-bg-muted) !important; color: var(--spd-p-text-muted) !important; }
.lf-owner-search > .spd-btn { position: absolute; inset-inline-end: 2px; }
.lf-owner-search input:focus-visible { outline: 2px solid var(--spd-p-primary); outline-offset: 1px; }
.lf-upload-copy { display: grid; gap: 4px; }
.lf-upload-copy small { color: var(--spd-p-text-secondary); }
.lf-upload-header { justify-content: space-between; }
.la-attachment-count { margin-bottom: 8px; }
.la-dialog-header .la-upload-row { margin: 0 8px 0 auto; padding: 0; border: 0; background: transparent; }
.la-attachment-item.la-active { border-color: var(--spd-p-primary); background: var(--spd-p-primary-bg); }
.la-current-preview { justify-content: flex-start; }
.la-preview-tools { display: flex; align-items: center; gap: 8px; width: 100%; flex-wrap: wrap; }
.la-preview-tools span { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.la-current-preview img, .la-current-preview iframe { flex: 1; min-height: 0; }
.la-gallery-body { overflow: auto; }
.la-gallery-body:not(.la-with-document) { grid-template-columns: minmax(0, 1fr); }
.la-gallery-body .la-attachment-list { padding: 12px; }
.la-gallery-body .la-attachment-items {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 210px), 1fr));
  gap: 10px;
}
.la-gallery-body .la-attachment-item {
  display: grid;
  align-content: start;
  padding: 10px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
}
.la-gallery-body .la-current-preview { min-height: min(55vh, 520px); }
.la-image-thumbnail, .la-image-status {
  width: 100%;
  height: 150px;
  margin: 0;
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  background: var(--spd-p-bg-muted);
}
.la-image-thumbnail { cursor: zoom-in; }
.la-image-thumbnail img { width: 100%; height: 100%; object-fit: contain; }
.la-image-status { display: grid; place-items: center; color: var(--spd-p-text-secondary); }
.la-image-viewer {
  max-width: 94vw;
  max-height: 94vh;
  padding: 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
}
.la-image-viewer::backdrop { background: rgb(0 0 0 / 70%); }
.la-image-viewer-content { display: grid; gap: 8px; justify-items: end; }
.la-image-viewer-content img {
  width: min(85vw, 1400px);
  height: 78vh;
  object-fit: contain;
}
.lh-empty { min-height: 220px; display: grid; place-content: center; justify-items: center; gap: 12px; text-align: center; }
.lh-empty svg { width: 44px; height: 44px; padding: 10px; border-radius: 50%; background: var(--spd-p-primary-bg); color: var(--spd-p-primary); }
.lh-empty p { max-width: 440px; margin: 0; color: var(--spd-p-text-secondary); }
</style>
