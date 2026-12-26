<script setup lang="ts">
import InsuranceClassification from './InsuranceClassification.vue'
import { computed, useId } from 'vue'
import type { PartnerOption } from '../../api/masterData'
import { catalogAdditionalColumns } from '../../config/catalogAdditionalFields'
import SpdStatusChip from '../common/SpdStatusChip.vue'

const props = defineProps<{
  form: object & { additionalFields?: Record<string, string | null> }
  manufacturerOptions: PartnerOption[]
  supplierOptions: PartnerOption[]
  applicationType?: string
  saving?: boolean
  attachmentCount?: number
  onlyRequired?: boolean
}>()

const record = computed(() => props.form as Record<string, unknown>)
const headingId = useId()
const isNew = computed(() => !props.applicationType || props.applicationType === '新品准入')
const canEditInformation = computed(() => isNew.value || props.applicationType === '信息变更')
const canEditPrice = computed(() => canEditInformation.value || props.applicationType === '价格调整')
const canEditQualification = computed(() => canEditInformation.value || props.applicationType === '资质更新')

type CreateEditorField = {
  label: string
  key: string
  type: 'text' | 'number' | 'date' | 'boolean' | 'partner'
  extraKey?: string
  step?: string
  max?: number
  maxlength?: number
  required?: boolean
  locked?: () => boolean
}
const infoLocked = () => !canEditInformation.value
const priceLocked = () => !canEditPrice.value
const qualificationLocked = () => !canEditQualification.value
function textField(label: string, key: string, options: Partial<CreateEditorField> = {}): CreateEditorField {
  return { label, key, type: 'text', ...options }
}
function extraField(key: string): CreateEditorField {
  const definition = catalogAdditionalColumns.find(column => column.key === key)!
  return textField(definition.label, 'additionalFields', {
    extraKey: key,
    type: definition.type === 'b' ? 'boolean' : definition.type === 'text' ? 'text' : 'number',
    max: definition.type === 'p' ? 100 : undefined,
    maxlength: definition.type === 'text' ? 500 : undefined,
    step: '0.0001',
    locked: infoLocked
  })
}
const editorSections = [
  { title: '基础信息', fields: [
    textField('商品编码', 'productCode', { locked: () => !isNew.value }),
    textField('商品名称', 'productName', { required: true, locked: infoLocked }),
    textField('商品通用名', 'genericName', { maxlength: 100, locked: infoLocked }),
    textField('商品别名', 'aliasName', { maxlength: 150, locked: infoLocked }),
    textField('规格', 'specModel', { required: true, locked: infoLocked }),
    textField('型号', 'catalogModel', { locked: infoLocked }),
    textField('品牌', 'brand', { locked: infoLocked }),
    textField('基本单位', 'unit', { required: true, locked: infoLocked }),
    textField('生产厂家', 'manufacturerName', { required: true, type: 'partner', locked: infoLocked }),
    textField('供应商', 'supplierName', { required: true, type: 'partner', locked: infoLocked }),
    textField('一级分类', 'firstCategory'), textField('二级分类', 'secondCategory'), textField('三级分类', 'thirdCategory'),
    textField('注册证号', 'registrationNo', { required: true, locked: qualificationLocked }),
    textField('注册证有效期', 'registrationExpireDate', { required: true, type: 'date', locked: qualificationLocked }),
    extraField('materialCategory')
  ] },
  { title: '采购与价格', fields: [
    textField('采购价', 'purchasePrice', { type: 'number', step: '0.000001', locked: priceLocked }),
    textField('零售价', 'retailPrice', { type: 'number', step: '0.000001' }),
    textField('最小采购量', 'minPurchaseQty', { type: 'number', step: '1' }),
    textField('采购单位', 'purchaseUnit'),
    textField('中包装数量', 'conversionRate', { type: 'number', step: '1' }),
    textField('采购包装数量', 'purchasePackageQty', { type: 'number', step: '1' }),
    textField('合同编码', 'contractCode'), textField('招采子编码', 'tenderSubCode'),
    ...['spotPurchase', 'centralizedProjectName', 'serviceFeeRate'].map(extraField)
  ] },
  { title: '医保分类与支付', fields: [
    'paymentLimit',
    'selfPayRatio', 'chargeType', 'expenseMajorCategory', 'medicalRecordCategory', 'insuranceRemark', 'insuranceExpenseType'
  ].map(extraField) },
  { title: '物资与财务分类', fields: [
    'financeCategory1', 'financeCategory2', 'financeCategory3', 'consumableRatioIncluded', 'settlementTerm', 'insuranceFundSettlement'
  ].map(extraField) },
  { title: '商品属性与外部编码', fields: [
    'hisProductCode', 'productRemark', 'featureParameters', 'material', 'manufacturerItemCode', 'udiValidationRequired', 'mcpProductCode'
  ].map(extraField) },
  { title: '管理属性', fields: [
    textField('定数管理', 'quotaManaged', { type: 'boolean' }),
    textField('带量采购', 'volumeBased', { type: 'boolean', locked: infoLocked }),
    textField('集中采购', 'centralizedProcurement', { type: 'boolean', locked: infoLocked }),
    textField('国产产品', 'domestic', { type: 'boolean', locked: infoLocked }),
    textField('收费项目', 'chargeable', { type: 'boolean' }),
    textField('高值耗材', 'highValue', { type: 'boolean' }),
    textField('重点监控', 'keyMonitored', { type: 'boolean' }),
    textField('冷链管理', 'coldChain', { type: 'boolean' }),
    textField('储存条件', 'storageCondition', { locked: infoLocked })
  ] },
  { title: '资质与注册', fields: [
    textField('UDI 编码', 'udiCode'),
    textField('生产许可证号', 'productionLicenseNo', { locked: qualificationLocked }),
    textField('经营许可证号', 'businessLicenseNo', { locked: qualificationLocked })
  ] }
]
const visibleSections = computed(() => {
  const sections = props.onlyRequired
    ? editorSections
      .map(group => ({ ...group, fields: group.fields.filter(field => field.required) }))
      .filter(group => group.fields.length)
    : editorSections
  return sections.map(group => {
    const filled = group.fields.filter(item => fieldValue(item) !== '').length
    return {
      ...group,
      filled,
      total: group.fields.length,
      percent: group.fields.length ? Math.round(filled * 100 / group.fields.length) : 0
    }
  })
})
const modelMarker = '【型号】'
function fieldValue(item: CreateEditorField) {
  if (item.key === 'specModel' || item.key === 'catalogModel') {
    const combined = String(record.value.specModel ?? '')
    const split = combined.indexOf(modelMarker)
    if (item.key === 'catalogModel') return split < 0 ? '' : combined.slice(split + modelMarker.length)
    return split < 0 ? combined : combined.slice(0, split)
  }
  const value = item.extraKey ? props.form.additionalFields?.[item.extraKey] : record.value[item.key]
  return value == null ? '' : String(value)
}
function updateField(item: CreateEditorField, event: Event) {
  applyField(item, (event.target as HTMLInputElement).value)
}
function applyField(item: CreateEditorField, value: string) {
  if (item.key === 'specModel' || item.key === 'catalogModel') {
    const spec = item.key === 'specModel' ? value : fieldValue({ ...item, key: 'specModel' })
    const model = item.key === 'catalogModel' ? value : fieldValue({ ...item, key: 'catalogModel' })
    record.value.specModel = model ? spec + modelMarker + model : spec
    return
  }
  if (item.extraKey) {
    props.form.additionalFields = { ...props.form.additionalFields, [item.extraKey]: value || null }
    return
  }
  const nextValue = item.type === 'boolean' ? value === 'true'
    : item.type === 'number' && value !== '' ? Number(value) : value
  Object.assign(props.form, { [item.key]: nextValue })
  if (item.key === 'manufacturerName') {
    const partner = props.manufacturerOptions.find(option => option.name === value)
    if (partner) record.value.productionLicenseNo = partner.licenseNo ?? ''
  }
  if (item.key === 'supplierName') {
    const partner = props.supplierOptions.find(option => option.name === value)
    if (partner) record.value.businessLicenseNo = partner.businessLicenseNo ?? ''
  }
}
function fieldPartners(item: CreateEditorField) {
  const choices = item.key === 'manufacturerName' ? props.manufacturerOptions : props.supplierOptions
  const current = fieldValue(item)
  return current && !choices.some(option => option.name === current)
    ? [...choices, { code: '-', name: current, status: 0 }]
    : choices
}

function fieldStep(item: CreateEditorField) {
  if (props.applicationType || item.step !== '1') return item.step
  return item.key === 'conversionRate' ? '0.000001' : '0.0001'
}
</script>

<template>
  <div class="catalog-detail-layout">
    <div class="catalog-detail-record">
      <slot name="before-fields" />
      <section v-for="(group, index) in visibleSections" :key="group.title" :aria-labelledby="headingId + '-group-' + index">
        <div class="catalog-detail-section-heading">
          <div class="catalog-detail-section-title">
            <span class="catalog-detail-section-index" aria-hidden="true">{{ String(index + 1).padStart(2, '0') }}</span>
            <div class="catalog-detail-section-copy">
              <h2 :id="headingId + '-group-' + index">{{ group.title }}</h2>
              <p>{{ group.filled }} / {{ group.total }} 项已填写 · {{ group.percent }}%</p>
            </div>
          </div>
          <div class="catalog-detail-section-progress" aria-hidden="true">
            <span :style="{ width: `${group.percent}%` }" />
          </div>
          <SpdStatusChip tone="primary" :label="`${group.filled}/${group.total}`" />
        </div>
        <InsuranceClassification v-if="group.title === '医保分类与支付'" v-model="form.additionalFields"
          :readonly="!canEditInformation || saving" />
        <dl class="catalog-detail-fields">
          <div v-for="item in group.fields" :key="item.extraKey || item.key" class="catalog-detail-field">
            <dt>{{ item.label }}<i v-if="item.required" class="req-mark" aria-hidden="true"> *</i></dt>
            <dd class="catalog-detail-editor">
              <el-select v-if="item.type === 'boolean'" :aria-label="item.label" :model-value="fieldValue(item)"
                :disabled="saving || item.locked?.()" popper-class="spd-select-popper" @change="(value: string) => applyField(item, value)">
                <el-option v-if="item.extraKey" label="未填写" value="" />
                <el-option label="是" value="true" />
                <el-option label="否" value="false" />
              </el-select>
              <el-select v-else-if="item.type === 'partner'" :aria-label="item.label" :model-value="fieldValue(item)"
                :disabled="saving || item.locked?.()" placeholder="请选择" popper-class="spd-select-popper"
                @change="(value: string) => applyField(item, value)">
                <el-option v-for="option in fieldPartners(item)" :key="option.code + option.name"
                  :label="option.name" :value="option.name" :disabled="option.status !== 1" />
              </el-select>
              <el-date-picker v-else-if="item.type === 'date'" :aria-label="item.label" :model-value="fieldValue(item)"
                type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择日期"
                :disabled="saving" :readonly="item.locked?.()"
                @update:model-value="(value: string) => applyField(item, value ?? '')" />
              <input v-else :aria-label="item.label" :type="item.type" :value="fieldValue(item)"
                :disabled="saving" :readonly="item.locked?.()" :required="item.required" :step="fieldStep(item)" :max="item.max"
                :min="item.type === 'number' ? (['minPurchaseQty', 'conversionRate', 'purchasePackageQty'].includes(item.key) ? 1 : 0) : undefined" :maxlength="item.maxlength"
                :placeholder="item.key === 'productCode' ? '留空时使用招采子编码或系统自动编码' : undefined"
                @input="updateField(item, $event)" />
            </dd>
          </div>
        </dl>
      </section>
      <slot name="after-fields" />
    </div>
    <aside class="catalog-detail-sidebar" aria-label="商品辅助信息">
      <section class="catalog-detail-side-card">
        <h2>商品速览</h2>
        <dl>
          <div><dt>目录单价</dt><dd>{{ String(record.purchasePrice ?? '') ? `¥ ${record.purchasePrice}` : '未填写' }}</dd></div>
          <div><dt>采购单位</dt><dd>{{ record.purchaseUnit || '未填写' }}</dd></div>
          <div><dt>中包装数量</dt><dd>{{ record.conversionRate || '未填写' }}</dd></div>
          <div v-if="attachmentCount !== undefined"><dt>附件</dt><dd>{{ attachmentCount }} 份</dd></div>
          <div><dt>注册证有效期</dt><dd>{{ record.registrationExpireDate || '未填写' }}</dd></div>
        </dl>
      </section>
    </aside>
  </div>
</template>

<style scoped src="../../styles/master-data/catalog-record-editor.css"></style>
