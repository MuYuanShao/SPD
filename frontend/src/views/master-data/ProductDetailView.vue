<script setup lang="ts">
import InsuranceClassification from '../../components/master-data/InsuranceClassification.vue'
import SpdStatusChip from '../../components/common/SpdStatusChip.vue'
import { useHospitalProductManagement } from '../../composables/useHospitalProductManagement'
import { catalogAdditionalColumns } from '../../config/catalogAdditionalFields'
import { notifyError, notifySuccess } from '../../composables/useNotify'
import { formatDateTime } from '../../utils/dateTime'
import { computed, onActivated, onDeactivated, onUnmounted, ref, watch } from 'vue'
import { Teleport } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ArrowRight, Copy, Eye, FileText, Pencil, X } from '@lucide/vue'
import { formatStatusText } from '../../utils/chineseDisplay'
import {
  fetchHospitalProductDetail,
  fetchProductAttachmentBlob,
  type ProductAttachment,
  type ProductDetail
} from '../../api/masterData'
import type { ProductCreatePayload } from '../../api/masterData'
import { useAuthStore } from '../../stores/auth'

type EditableKey = Exclude<keyof ProductCreatePayload, 'additionalFields'>
type EditorType = 'text' | 'number' | 'date' | 'boolean' | 'partner'

interface DetailField {
  key?: EditableKey
  extraKey?: string
  editor?: EditorType
  step?: string
  max?: number
  maxlength?: number
  label: string
  value: string
  tone?: 'success' | 'danger' | 'primary' | 'neutral'
  copyable?: boolean
  placeholder?: boolean
}

interface DetailSection {
  id: string
  title: string
  fields: DetailField[]
}

const route = useRoute()
const auth = useAuthStore()
const router = useRouter()
const detail = ref<ProductDetail | null>(null)
const loading = ref(false)
const error = ref('')
const previewFile = ref<ProductAttachment | null>(null)
const previewUrl = ref('')
const previewType = ref('')
const previewLoading = ref(false)
const previewError = ref('')
let previewRequest = 0

let requestVersion = 0
let active = false

function returnToCatalog() {
  void router.push({ name: 'master-data-list', params: { code: 'hospital-product-catalog' }, query: { ...route.query } })
}

const productCode = computed(() => String(route.params.productCode ?? ''))
const editOpen = ref(false)
const editError = ref('')
const editMessage = ref('')
const {
  productForm,
  manufacturerOptions,
  supplierOptions,
  productOpening,
  productSaving,
  openEditProduct,
  closeProductDialog,
  saveProduct
} = useHospitalProductManagement({
  selectedCodes: computed(() => [productCode.value]),
  productDialogOpen: editOpen,
  batchProductDialogOpen: ref(false),
  actionError: editError,
  actionMessage: editMessage,
  queryParams: ref({}),
  clearActionState: () => {
    editError.value = ''
    editMessage.value = ''
  },
  loadPage: loadDetail
})

function displayValue(value: unknown) {
  const text = String(value ?? '').trim()
  return text === '' || text === '-' || text === '—' ? '' : text
}

async function editProduct() {
  if (!auth.canWrite('hospital-product-catalog') || productOpening.value) return
  await openEditProduct(productCode.value)
  if (editError.value) notifyError(editError.value)
}

async function submitEdit() {
  await saveProduct()
  if (editMessage.value) notifySuccess(editMessage.value)
}

function showCredentials() {
  document.getElementById('catalog-credentials')?.focus()
}

async function copyValue(field: DetailField) {
  try {
    await navigator.clipboard.writeText(field.value)
    notifySuccess('已复制' + field.label)
  } catch {
    notifyError('复制失败，请手动选择复制')
  }
}

function closeAttachment() {
  previewRequest++
  if (previewUrl.value) URL.revokeObjectURL(previewUrl.value)
  previewUrl.value = ''; previewType.value = ''; previewError.value = ''; previewLoading.value = false; previewFile.value = null
}
async function openAttachment(file: ProductAttachment) {
  closeAttachment()
  const request = ++previewRequest
  previewFile.value = file
  if (!file.fileUrl) { previewError.value = '未配置预览文件'; return }
  previewLoading.value = true
  try {
    const blob = await fetchProductAttachmentBlob(file.fileUrl)
    if (request !== previewRequest) return
    previewType.value = blob.type.split(';')[0].toLowerCase()
    previewUrl.value = URL.createObjectURL(blob)
  } catch (error) {
    if (request === previewRequest) previewError.value = error instanceof Error ? error.message : '附件读取失败'
  } finally { if (request === previewRequest) previewLoading.value = false }
}

function money(value: ProductDetail['purchasePrice'] | null) {
  const text = displayValue(value)
  const amount = Number(text)
  return text && Number.isFinite(amount) ? `¥ ${amount.toFixed(6)}` : ''
}

function yesNo(label: string, value: boolean): DetailField {
  return { label, value: value ? '是' : '否', tone: value ? 'primary' : 'neutral' }
}

function field(label: string, value: unknown, copyable = false): DetailField {
  return { label, value: displayValue(value), copyable }
}

function editable(label: string, key: EditableKey, value: unknown, editor: EditorType = 'text', copyable = false): DetailField {
  const quantity = ['minPurchaseQty', 'conversionRate', 'purchasePackageQty'].includes(key)
  return {
    ...field(label, value, copyable),
    key,
    editor,
    step: editor === 'number' ? (quantity ? '1' : '0.000001') : undefined,
    maxlength: key === 'genericName' ? 100 : key === 'aliasName' ? 150 : undefined
  }
}

const draftSummary = computed(() => editOpen.value ? productForm.value : detail.value)

function setField(item: DetailField, event: Event) {
  setFieldValue(item, (event.target as HTMLInputElement).value)
}
function setFieldValue(item: DetailField, value: string) {
  if (item.extraKey) {
    productForm.value.additionalFields = { ...productForm.value.additionalFields, [item.extraKey]: value }
    return
  }
  if (!item.key) return
  if (item.editor === 'number') {
    Object.assign(productForm.value, { [item.key]: value === '' ? null : Number(value) })
  } else if (item.editor === 'boolean') {
    Object.assign(productForm.value, { [item.key]: value === 'true' })
  } else {
    Object.assign(productForm.value, { [item.key]: value })
  }
  if (item.key === 'manufacturerName') {
    const partner = manufacturerOptions.value.find(option => option.name === value)
    if (partner) productForm.value.productionLicenseNo = partner.licenseNo ?? ''
  }
  if (item.key === 'supplierName') {
    const partner = supplierOptions.value.find(option => option.name === value)
    if (partner) productForm.value.businessLicenseNo = partner.licenseNo ?? ''
  }
}

function draftValue(item: DetailField) {
  const value = item.extraKey ? productForm.value.additionalFields?.[item.extraKey]
    : item.key ? productForm.value[item.key] : ''
  return String(value ?? '')
}

function partners(item: DetailField) {
  return item.key === 'manufacturerName' ? manufacturerOptions.value : supplierOptions.value
}

const statusTone = computed(() => detail.value?.statusLabel === '启用' ? 'success' : 'danger')
const copyableFields = ['hisProductCode', 'mcpProductCode']

function additional(key: string, values: ProductDetail['additionalFields']): DetailField {
  const definition = catalogAdditionalColumns.find(column => column.key === key)!
  const value = displayValue(values?.[key])
  if (value && definition.type === 'b') return yesNo(definition.label, value === 'true')
  if (definition.type === 'n') return field('限额支付标准', money(value))
  if (definition.type === 'p') {
    return field(definition.label.replace('（%）', ''), value ? `${Number(value).toFixed(2)}%` : '')
  }
  const copyable = copyableFields.includes(key)
  return {
    ...field(definition.label, value, copyable),
    placeholder: !copyable && /^V124-(?:browser-save|[0-9a-f]{8,}-\d{2})$/i.test(value)
  }
}

function sectionCompletion(section: DetailSection) {
  const filled = section.fields.filter(item => item.value).length
  return { filled, total: section.fields.length, percent: section.fields.length ? Math.round(filled * 100 / section.fields.length) : 0 }
}

const detailSections = computed<DetailSection[]>(() => {
  const item = detail.value
  if (!item) return []
  const extra = (key: string): DetailField => {
    const definition = catalogAdditionalColumns.find(column => column.key === key)!
    return {
      ...additional(key, item.additionalFields),
      extraKey: key,
      editor: definition.type === 'b' ? 'boolean' : definition.type === 'text' ? 'text' : 'number',
      step: '0.0001',
      max: definition.type === 'p' ? 100 : undefined,
      maxlength: definition.type === 'text' ? 500 : undefined
    }
  }

  return [
    {
      id: 'basic', title: '基础信息',
      fields: [
        field('商品编码', item.productCode, true), editable('商品名称', 'productName', item.productName, 'text'),
        editable('商品通用名', 'genericName', item.genericName, 'text'), editable('商品别名', 'aliasName', item.aliasName, 'text'),
        editable('规格型号', 'specModel', item.specModel, 'text'), editable('品牌', 'brand', item.brand, 'text'),
        field('商品分类', item.categoryName), editable('基本单位', 'unit', item.unit, 'text'),
        editable('生产厂家', 'manufacturerName', item.manufacturerName, 'partner'), editable('供应商', 'supplierName', item.supplierName, 'partner'),
        editable('一级分类', 'firstCategory', item.firstCategory, 'text'), editable('二级分类', 'secondCategory', item.secondCategory, 'text'),
        editable('三级分类', 'thirdCategory', item.thirdCategory, 'text'),
        { ...field('状态', item.statusLabel), tone: statusTone.value },
        editable('注册证号', 'registrationNo', item.registrationNo, 'text'), editable('注册证有效期', 'registrationExpireDate', item.registrationExpireDate, 'date'),
        extra('materialCategory')
      ]
    },
    {
      id: 'purchase', title: '采购与价格',
      fields: [
        editable('采购价', 'purchasePrice', money(item.purchasePrice), 'number'), editable('零售价', 'retailPrice', money(item.retailPrice), 'number'),
        editable('最小采购量', 'minPurchaseQty', item.minPurchaseQty, 'number'), editable('采购单位', 'purchaseUnit', item.purchaseUnit, 'text'),
        editable('中包装数量', 'conversionRate', item.conversionRate, 'number'), editable('采购包装数量', 'purchasePackageQty', item.purchasePackageQty, 'number'),
        editable('合同编码', 'contractCode', item.contractCode, 'text'), editable('招采子编码', 'tenderSubCode', item.tenderSubCode, 'text'),
        field('附件数量', `${item.attachments.length} 份`),
        extra('spotPurchase'), extra('centralizedProjectName'), extra('serviceFeeRate')
      ]
    },
    {
      id: 'insurance', title: '医保分类与支付',
      fields: [
        extra('paymentLimit'), extra('selfPayRatio'), extra('chargeType'),
        extra('expenseMajorCategory'), extra('medicalRecordCategory'), extra('insuranceRemark'),
        extra('insuranceExpenseType')
      ]
    },
    {
      id: 'finance', title: '物资与财务分类',
      fields: [
        extra('financeCategory1'), extra('financeCategory2'), extra('financeCategory3'),
        extra('consumableRatioIncluded'), extra('settlementTerm'), extra('insuranceFundSettlement')
      ]
    },
    {
      id: 'attributes', title: '商品属性与外部编码',
      fields: [
        extra('hisProductCode'), extra('productRemark'), extra('featureParameters'), extra('material'),
        extra('manufacturerItemCode'), extra('udiValidationRequired'), extra('mcpProductCode')
      ]
    },
    {
      id: 'management', title: '管理属性',
      fields: [
        { ...yesNo('定数管理', item.quotaManaged), key: 'quotaManaged', editor: 'boolean' }, { ...yesNo('带量采购', item.volumeBased), key: 'volumeBased', editor: 'boolean' },
        { ...yesNo('集中采购', item.centralizedProcurement), key: 'centralizedProcurement', editor: 'boolean' }, { ...yesNo('国产产品', item.domestic), key: 'domestic', editor: 'boolean' },
        { ...yesNo('收费项目', item.chargeable), key: 'chargeable', editor: 'boolean' }, { ...yesNo('高值耗材', item.highValue), key: 'highValue', editor: 'boolean' },
        { ...yesNo('重点监控', item.keyMonitored), key: 'keyMonitored', editor: 'boolean' }, { ...yesNo('冷链管理', item.coldChain), key: 'coldChain', editor: 'boolean' },
        editable('储存条件', 'storageCondition', item.storageCondition, 'text')
      ]
    },
    {
      id: 'qualification', title: '资质与注册',
      fields: [
        editable('UDI 编码', 'udiCode', item.udiCode, 'text', true), editable('生产许可证号', 'productionLicenseNo', item.productionLicenseNo, 'text'),
        editable('经营许可证号', 'businessLicenseNo', item.businessLicenseNo, 'text')
      ]
    }
  ]
})

function placeholderCount(fields: DetailField[]) {
  return fields.filter(item => item.placeholder).length
}

const totalPlaceholders = computed(() => detailSections.value.reduce((count, section) => count + placeholderCount(section.fields), 0))

const activeSection = ref('basic')

function scrollToSection(id: string) {
  activeSection.value = id
  document.getElementById(`catalog-section-${id}`)?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

async function loadDetail() {
  if (!active || route.name !== 'hospital-product-detail') return
  const request = ++requestVersion
  const expectedCode = productCode.value
  closeAttachment()
  detail.value = null
  loading.value = true
  error.value = ''

  try {
    const result = await fetchHospitalProductDetail(expectedCode)
    if (active && request === requestVersion && productCode.value === expectedCode) detail.value = result
  } catch (err) {
    if (active && request === requestVersion) error.value = err instanceof Error ? err.message : '商品详情加载失败'
  } finally {
    if (request === requestVersion) loading.value = false
  }
}

async function enterRequestedEdit() {
  if (!active || route.name !== 'hospital-product-detail' || route.query.edit !== '1') return
  const { edit, ...query } = route.query
  const expectedCode = productCode.value
  const failure = await router.replace({ query })
  if (!failure && active && productCode.value === expectedCode) await editProduct()
}

onActivated(() => {
  active = true
  void loadDetail()
  void enterRequestedEdit()
})
onDeactivated(() => { active = false; requestVersion++; loading.value = false; closeAttachment() })
onUnmounted(closeAttachment)
watch(productCode, () => { if (active) void loadDetail() })
watch(() => route.query.edit, () => { void enterRequestedEdit() })
</script>

<template>
  <main class="approval-detail-page product-detail-page spd-catalog-detail">
    <p v-if="loading" class="approval-empty" role="status" aria-live="polite">
      正在加载商品详情...
    </p>
    <div v-else-if="error" class="product-detail-error" role="alert">
      <strong>商品详情加载失败</strong>
      <span>{{ error }}</span>
      <SpdButton label="重新加载" @click="loadDetail"></SpdButton>
    </div>

    <template v-else-if="detail">
      <header class="catalog-detail-header">
        <nav aria-label="面包屑" class="catalog-detail-breadcrumb">
          <span>基础数据管理</span><span aria-hidden="true">/</span>
          <button type="button" @click="returnToCatalog">医院目录</button><span aria-hidden="true">/</span>
          <strong aria-current="page">商品详情</strong>
        </nav>

        <section class="catalog-detail-hero" aria-label="商品概览">
          <div class="catalog-detail-hero__main">
            <span class="catalog-detail-hero__eyebrow">医院目录 · 商品档案</span>
            <div class="catalog-detail-title">
              <h1>{{ detail.productName }}</h1>
              <span class="catalog-detail-code">{{ detail.productCode }}</span>
            </div>
            <p class="catalog-detail-hero__summary">
              {{ detail.categoryName || '未分类' }}
              <span aria-hidden="true">·</span>
              {{ detail.specModel || '暂无规格' }}
              <span aria-hidden="true">·</span>
              {{ detail.manufacturerName || '暂无厂家' }}
            </p>
            <div class="catalog-detail-tags">
              <SpdStatusChip v-if="detail.statusLabel" :tone="statusTone" :label="detail.statusLabel" dot />
              <SpdStatusChip tone="neutral" :label="detail.domestic ? '国产产品' : '进口产品'" />
              <SpdStatusChip v-if="detail.chargeable" tone="neutral" label="收费项目" />
              <SpdStatusChip v-if="detail.categoryName" tone="neutral" :label="detail.categoryName" />
              <SpdStatusChip v-if="totalPlaceholders" tone="warning" :label="`${totalPlaceholders} 项疑似占位值`" />
            </div>
          </div>

          <div class="catalog-detail-hero__metrics" aria-label="关键指标">
            <div>
              <span>目录单价</span>
              <strong>{{ money(detail.purchasePrice) || '未填写' }}</strong>
            </div>
            <div>
              <span>库存属性</span>
              <strong>{{ detail.quotaManaged ? '定数管理' : '普通管理' }}</strong>
            </div>
            <div>
              <span>附件资料</span>
              <strong>{{ detail.attachments.length }} 份</strong>
            </div>
          </div>

          <div class="catalog-detail-actions">
            <SpdButton label="返回列表" tone="neutral" variant="soft" @click="returnToCatalog">
              <template #icon><ArrowLeft :size="15" aria-hidden="true" /></template>
            </SpdButton>
            <template v-if="editOpen">
              <SpdButton label="取消编辑" tone="neutral" variant="soft" :disabled="productSaving" @click="closeProductDialog" />
              <SpdButton label="提交审批" tone="primary" type="submit" form="catalog-detail-edit-form" :disabled="productSaving" />
            </template>
            <SpdButton v-else-if="auth.canWrite('hospital-product-catalog')" label="编辑商品" tone="primary" :disabled="productOpening" @click="editProduct">
              <template #icon><Pencil :size="15" aria-hidden="true" /></template>
            </SpdButton>
          </div>
        </section>

        <nav class="catalog-detail-section-nav" aria-label="详情分区">
          <button
            v-for="section in detailSections"
            :key="section.id"
            type="button"
            :class="{ 'is-active': activeSection === section.id }"
            @click="scrollToSection(section.id)"
          >
            {{ section.title }}
          </button>
        </nav>
      </header>

      <div class="catalog-detail-layout">
        <form id="catalog-detail-edit-form" class="catalog-detail-record" @submit.prevent="submitEdit">
          <p v-if="editOpen && editError" class="catalog-detail-edit-error" role="alert">{{ editError }}</p>
          <section v-for="section in detailSections" :id="`catalog-section-${section.id}`" :key="section.id" :aria-labelledby="`${section.id}-heading`">
            <header class="catalog-detail-section-heading">
              <div class="catalog-detail-section-title">
                <span class="catalog-detail-section-index" aria-hidden="true">{{ String(detailSections.indexOf(section) + 1).padStart(2, '0') }}</span>
                <div class="catalog-detail-section-copy">
                  <h2 :id="`${section.id}-heading`">{{ section.title }}</h2>
                  <p>{{ sectionCompletion(section).filled }} / {{ sectionCompletion(section).total }} 项已填写 · {{ sectionCompletion(section).percent }}%</p>
                </div>
              </div>
              <div class="catalog-detail-section-progress" aria-hidden="true">
                <span :style="{ width: `${sectionCompletion(section).percent}%` }" />
              </div>
              <div class="catalog-detail-tags">
                <SpdStatusChip v-if="placeholderCount(section.fields)" tone="warning" :label="`${placeholderCount(section.fields)} 项疑似占位`" />
              </div>
            </header>
            <InsuranceClassification v-if="section.id === 'insurance'" :readonly="!editOpen || productSaving"
              :model-value="editOpen ? productForm.additionalFields : detail?.additionalFields"
              @update:model-value="productForm.additionalFields = $event" />
            <dl class="catalog-detail-fields">
              <div v-for="item in section.fields" :key="item.label" class="catalog-detail-field">
                <dt>{{ item.label }}</dt>
                <dd v-if="editOpen && item.editor" class="catalog-detail-editor">
                  <el-select v-if="item.editor === 'boolean'" :aria-label="item.label" :model-value="draftValue(item)" :disabled="productSaving" popper-class="spd-select-popper" @change="(value: string) => setFieldValue(item, value)">
                    <el-option v-if="item.extraKey" label="未填写" value="" />
                    <el-option label="是" value="true" />
                    <el-option label="否" value="false" />
                  </el-select>
                  <el-select v-else-if="item.editor === 'partner'" :aria-label="item.label" :model-value="draftValue(item)" :disabled="productSaving" placeholder="请选择" popper-class="spd-select-popper" @change="(value: string) => setFieldValue(item, value)">
                    <el-option v-if="draftValue(item) && !partners(item).some(option => option.name === draftValue(item))" :label="draftValue(item)" :value="draftValue(item)" />
                    <el-option v-for="option in partners(item)" :key="option.code" :label="option.name" :value="option.name" :disabled="option.status !== 1" />
                  </el-select>
                  <el-date-picker v-else-if="item.editor === 'date'" :aria-label="item.label" :model-value="draftValue(item)"
                    type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择日期"
                    :disabled="productSaving" @update:model-value="(value: string) => setFieldValue(item, value ?? '')" />
                  <input v-else :aria-label="item.label" :type="item.editor" :value="draftValue(item)"
                    :disabled="productSaving" :step="item.step" :max="item.max" :maxlength="item.maxlength"
                    :min="item.editor === 'number' ? (item.step === '1' ? 1 : 0) : undefined"
                    :required="item.key === 'productName' || item.key === 'specModel' || item.key === 'unit'"
                    @input="setField(item, $event)" />
                </dd>
                <dd v-else>
                  <SpdStatusChip v-if="item.value && item.tone" :tone="item.tone" :label="item.value" dot />
                  <span v-else :class="{ 'catalog-detail-empty': !item.value, 'catalog-detail-mono': item.copyable || item.placeholder }">{{ item.value || '未填写' }}</span>
                  <SpdStatusChip v-if="item.placeholder" tone="warning" label="疑似占位" />
                  <button v-if="item.copyable && item.value" class="catalog-detail-copy" type="button"
                    :aria-label="'复制' + item.label" :title="'复制' + item.label" @click="copyValue(item)">
                    <Copy :size="14" aria-hidden="true" />
                  </button>
                </dd>
              </div>
            </dl>
          </section>
        </form>
        <aside class="catalog-detail-sidebar" aria-label="商品辅助信息">
          <section class="catalog-detail-side-card">
            <h2>商品速览</h2>
            <dl>
              <div><dt>目录单价</dt><dd>{{ money(draftSummary!.purchasePrice) || '未填写' }}{{ draftSummary!.unit && money(draftSummary!.purchasePrice) ? ' / ' + draftSummary!.unit : '' }}</dd></div>
              <div><dt>采购单位</dt><dd>{{ displayValue(draftSummary!.purchaseUnit) || '未填写' }}</dd></div>
              <div><dt>中包装数量</dt><dd>{{ displayValue(draftSummary!.conversionRate) || '未填写' }}</dd></div>
              <div><dt>附件</dt><dd>{{ detail.attachments.length }} 份</dd></div>
              <div><dt>注册证有效期</dt><dd>{{ displayValue(draftSummary!.registrationExpireDate) || '未填写' }}</dd></div>
            </dl>
          </section>
          <section class="catalog-detail-side-card">
            <h2>快捷操作</h2>
            <div class="catalog-detail-shortcuts">
              <button v-if="!editOpen && auth.canWrite('hospital-product-catalog')" type="button" :disabled="productOpening" @click="editProduct">
                编辑商品 <ArrowRight :size="16" aria-hidden="true" />
              </button>
              <button type="button" @click="showCredentials">查看证照 <ArrowRight :size="16" aria-hidden="true" /></button>
              <RouterLink v-if="auth.canAccessMenu('inventory-management')"
                :to="{ path: '/features/inventory-management', query: { productCode: detail.productCode } }">
                查看库存 <ArrowRight :size="16" aria-hidden="true" />
              </RouterLink>
            </div>
          </section>
          <section class="catalog-detail-side-card">
            <h2>操作记录</h2>
            <dl>
              <div><dt>创建时间</dt><dd>{{ displayValue(formatDateTime(detail.createTime)) || '未填写' }}</dd></div>
              <div><dt>更新时间</dt><dd>{{ displayValue(formatDateTime(detail.updateTime)) || '未填写' }}</dd></div>
            </dl>
          </section>
        </aside>
      </div>

      <section id="catalog-credentials" class="product-detail-section" aria-labelledby="attachments-heading" tabindex="-1">
        <header class="product-detail-section-heading">
          <div>
            <h3 id="attachments-heading">附件信息</h3>
            <p>商品注册、授权及合规资料</p>
          </div>
          <span>{{ detail.attachments.length }} 份</span>
        </header>

        <div v-if="detail.attachments.length" class="product-attachment-table-wrap">
          <table class="product-attachment-table">
            <thead>
              <tr>
                <th scope="col">文件名称</th>
                <th scope="col">资料分类</th>
                <th scope="col">状态</th>
                <th scope="col">有效期</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="file in detail.attachments" :key="file.fileName">
                <td data-label="文件名称">
                  <span class="product-attachment-name">
                    <FileText :size="17" aria-hidden="true" />
                    {{ file.fileName }}
                  </span>
                </td>
                <td data-label="资料分类">{{ file.category || '-' }}</td>
                <td data-label="状态">{{ formatStatusText(file.status) }}</td>
                <td data-label="有效期">{{ file.validDate || '-' }}</td>
                <td data-label="操作">
                  <button
                    class="btn-text"
                    type="button"
                    @click="openAttachment(file)"
                  >
                    <Eye :size="16" aria-hidden="true" />
                    查看
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="product-detail-empty-state">暂无附件</p>
      </section>

      <Teleport to="body">
      <div v-if="previewFile" class="attachment-preview-mask" @click.self="closeAttachment">
        <section class="attachment-preview-dialog" role="dialog" aria-modal="true" aria-label="附件预览">
          <header>
            <div>
              <p>{{ previewFile.category }}</p>
              <h3>{{ previewFile.fileName }}</h3>
            </div>
            <SpdButton icon-only variant="ghost" tone="neutral" type="button" aria-label="关闭附件预览" @click="closeAttachment">
              <template #icon><X :size="18" /></template>
            </SpdButton>
          </header>
          <p v-if="previewLoading" role="status">正在读取附件...</p>
          <p v-else-if="previewError" role="alert">{{ previewError }}</p>
          <img v-else-if="previewUrl && previewType.startsWith('image/')" class="product-attachment-image" :src="previewUrl" :alt="previewFile.fileName" />
          <iframe
            v-else-if="previewUrl && previewType === 'application/pdf'"
            class="attachment-preview-frame"
            :src="previewUrl"
            title="附件预览"
          ></iframe>
          <div v-else class="attachment-preview-empty">
            <FileText :size="36" aria-hidden="true" />
            <strong>{{ previewFile.fileName }}</strong>
            <span>该格式不支持在线预览</span>
          </div>
        </section>
      </div>
      </Teleport>
    </template>
  </main>
</template>

<style scoped src="../../styles/master-data/catalog-record-editor.css"></style>

<style scoped>
.approval-detail-page.product-detail-page {
  align-content: start;
  padding: 8px 12px 24px !important;
  background: var(--spd-bg-page-gradient, var(--spd-bg-page)) !important;
}

.catalog-detail-header {
  display: grid;
  gap: 12px;
}

.catalog-detail-hero {
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 24px;
  min-height: 152px;
  padding: 22px 24px;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 14px;
  background:
    radial-gradient(circle at 8% 0%, color-mix(in srgb, var(--spd-p-primary) 9%, transparent), transparent 38%),
    linear-gradient(120deg, color-mix(in srgb, var(--spd-p-primary-bg) 60%, var(--spd-p-bg)) 0%, var(--spd-p-bg) 62%);
  box-shadow: var(--spd-p-shadow-2);
  overflow: hidden;
}

.catalog-detail-hero::after {
  content: '';
  position: absolute;
  right: 0;
  top: 0;
  width: 180px;
  height: 100%;
  background: radial-gradient(circle at 100% 0%, color-mix(in srgb, var(--spd-p-primary) 12%, transparent), transparent 70%);
  pointer-events: none;
}

.catalog-detail-hero__main {
  position: relative;
  min-width: 0;
}

.catalog-detail-hero__eyebrow {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  margin-bottom: 8px;
  border: 1px solid color-mix(in srgb, var(--spd-p-primary) 24%, transparent);
  border-radius: 999px;
  background: var(--spd-p-bg);
  color: var(--spd-p-primary-text);
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
  letter-spacing: 0.04em;
}

.catalog-detail-hero__summary {
  margin: 8px 0 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.catalog-detail-hero__summary span {
  margin: 0 6px;
  color: var(--spd-p-text-muted);
}

.catalog-detail-hero__metrics {
  position: relative;
  display: grid;
  grid-template-columns: repeat(3, minmax(96px, 1fr));
  gap: 1px;
  padding: 1px;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 10px;
  background: var(--spd-p-border-subtle);
  overflow: hidden;
}

.catalog-detail-hero__metrics > div {
  display: grid;
  align-content: center;
  gap: 5px;
  min-width: 100px;
  padding: 12px 16px;
  background: var(--spd-p-bg);
}

.catalog-detail-hero__metrics span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
}

.catalog-detail-hero__metrics strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-lg);
  font-weight: 650;
  white-space: nowrap;
}

.catalog-detail-actions {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.catalog-detail-section-nav {
  position: sticky;
  top: 0;
  z-index: 12;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 10px;
  background: color-mix(in srgb, var(--spd-p-bg) 94%, transparent);
  box-shadow: var(--spd-p-shadow-1);
  backdrop-filter: blur(8px);
  overflow-x: auto;
}

.catalog-detail-section-nav button {
  flex: 0 0 auto;
  min-height: 30px;
  padding: 0 12px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  color: var(--spd-p-text-secondary);
  font: inherit;
  font-size: var(--spd-font-size-sm);
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
}

.catalog-detail-section-nav button:hover {
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-text-strong);
}

.catalog-detail-section-nav button.is-active {
  border-color: color-mix(in srgb, var(--spd-p-primary) 28%, transparent);
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary-text);
  font-weight: 650;
}

.catalog-detail-breadcrumb,
.catalog-detail-field dt,
.catalog-detail-side-card dt,
.catalog-detail-empty {
  color: var(--spd-text-secondary);
}

.catalog-detail-breadcrumb button {
  font: inherit;
  padding: 0;
  background: transparent;
  border: 0;
  color: inherit;
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 3px;
}

.catalog-detail-breadcrumb {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.catalog-detail-title {
  min-width: 0;
  overflow-wrap: anywhere;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.catalog-detail-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.catalog-detail-heading,
.catalog-detail-section-heading {
  justify-content: space-between;
}

.catalog-detail-title h1 {
  margin: 0;
  color: var(--spd-p-text-strong);
  font-size: 1.5rem;
  font-weight: 650;
  line-height: 1.25;
  letter-spacing: -0.01em;
}

.catalog-detail-code,
.catalog-detail-mono {
  font-family: ui-monospace, Consolas, monospace;
}

.catalog-detail-code {
  padding: 4px 9px;
  border: 1px solid color-mix(in srgb, var(--spd-p-primary) 26%, transparent);
  border-radius: 6px;
  background: var(--spd-p-bg);
  color: var(--spd-p-primary-text);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.catalog-detail-edit-error {
  margin: 0;
  padding: 8px 14px;
  color: var(--el-color-danger);
}

.catalog-detail-copy,
.catalog-detail-shortcuts > :is(button, a) {
  font: inherit;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: var(--el-bg-color);
  color: inherit;
  cursor: pointer;
}

.catalog-detail-copy {
  display: inline-grid;
  place-items: center;
  width: 24px;
  height: 24px;
}

.catalog-detail-copy:hover,
.catalog-detail-shortcuts > :is(button, a):hover {
  background: var(--el-fill-color-light);
}

.catalog-detail-shortcuts {
  display: grid;
  gap: 8px;
  margin-top: 10px;
}

.catalog-detail-shortcuts > :is(button, a) {
  min-height: 36px;
  padding: 4px 9px;
  text-decoration: none;
  text-align: start;
}

.product-attachment-image { display: block; max-width: 100%; max-height: 70vh; object-fit: contain; margin: 0 auto; }
/* 注：详细样式由 master-data-all.override.css 统一控制 */
.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

button:focus-visible {
  outline: 3px solid color-mix(in srgb, var(--spd-p-primary-strong) 28%, transparent);
  outline-offset: 2px;
}

@media (prefers-reduced-motion: reduce) {
  *,
  *::before,
  *::after {
    scroll-behavior: auto !important;
    transition-duration: 0.01ms !important;
  }
}
</style>
