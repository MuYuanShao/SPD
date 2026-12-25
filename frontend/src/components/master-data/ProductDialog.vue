<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Eraser, ListFilter, Sparkles } from '@lucide/vue'
import type { PartnerOption } from '../../api/masterData'
import CatalogCreateEditor from './CatalogCreateEditor.vue'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

const props = withDefaults(defineProps<{
  open: boolean
  saving?: boolean
  isCreate?: boolean
  form: Record<string, unknown> & { additionalFields?: Record<string, string | null> }
  manufacturerOptions: PartnerOption[]
  supplierOptions: PartnerOption[]
}>(), {
  saving: false,
  isCreate: true
})

defineEmits<{
  close: []
  save: []
  'fill-example': []
  'clear-form': []
}>()

const onlyRequired = ref(false)
watch(() => props.open, (open) => { if (!open || !props.isCreate) onlyRequired.value = false })
watch(() => props.isCreate, (v) => { if (!v) onlyRequired.value = false })

const requiredFields = [
  { key: 'productName', label: '商品名称' },
  { key: 'specModel', label: '规格型号' },
  { key: 'unit', label: '基本单位' }
] as const
const missingRequired = computed(() => requiredFields.filter(f => !String(props.form[f.key] ?? '').trim()))
const requiredProgress = computed(() => `${requiredFields.length - missingRequired.value.length}/${requiredFields.length} 已填写`)
const requiredHint = computed(() => missingRequired.value.length
  ? `还差：${missingRequired.value.map(f => f.label).join('、')}`
  : '必填项已全部填写')
</script>

<template>
  <BaseModal
    :open="open"
    width="1320px"
    title="新增商品"
    subtitle="医院目录"
    body-flex
    :close-on-overlay="!saving"
    @close="!saving && $emit('close')"
  >
    <template #body>
      <form id="hospital-create-product-form" class="hospital-create-form" @submit.prevent="!saving && $emit('save')">
        <div v-if="isCreate" class="hospital-create-tools">
          <div class="hospital-create-tools__hint">
            <strong>填写辅助</strong>
            <span>先集中填必填项，填完再展开补充其他字段；示例数据提交前请按实际商品修改。</span>
          </div>
          <div class="hospital-create-tools__actions">
            <SpdButton tone="success" type="button" :disabled="saving" @click="$emit('fill-example')">
              <template #icon><Sparkles :size="16" /></template>
              一键填写示例数据
            </SpdButton>
            <SpdButton :tone="onlyRequired ? 'primary' : 'info'" type="button" :disabled="saving" :aria-pressed="onlyRequired" @click="onlyRequired = !onlyRequired">
              <template #icon><ListFilter :size="16" /></template>
              {{ onlyRequired ? '查看全部字段' : '只看必填项' }}
            </SpdButton>
            <SpdButton tone="danger" type="button" :disabled="saving" @click="$emit('clear-form')">
              <template #icon><Eraser :size="16" /></template>
              一键清空
            </SpdButton>
          </div>
        </div>

        <div v-if="isCreate && onlyRequired" class="hospital-create-required-bar" role="status">
          <strong>必填项 {{ requiredProgress }}</strong>
          <span :class="{ 'is-complete': !missingRequired.length }">{{ requiredHint }}</span>
          <span class="hospital-create-required-bar__keys">
            <span v-for="f in requiredFields" :key="f.key" :class="{ 'is-done': String(form[f.key] ?? '').trim() }">{{ f.label }}</span>
          </span>
        </div>

        <div class="hospital-create-scroll">
          <CatalogCreateEditor :form="form" :saving="saving" :only-required="isCreate && onlyRequired"
            :manufacturer-options="manufacturerOptions" :supplier-options="supplierOptions" />
        </div>
      </form>
    </template>

    <template #foot-hint>
      <span v-if="isCreate">* 为必填项（商品名称、规格型号、基本单位）；商品编码可留空，系统会自动编码。</span>
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" type="button" :disabled="saving" @click="$emit('close')" />
      <SpdButton tone="primary" type="submit" form="hospital-create-product-form" :loading="saving">
        {{ saving ? '提交中...' : '保存' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped src="../../styles/master-data/catalog-record-editor.css"></style>

<style scoped>
.hospital-create-form {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  overflow: hidden;
  padding: 0;
  background: var(--spd-p-bg);
}

.hospital-create-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 8px 12px 16px;
  background: var(--spd-p-bg);
}

.hospital-create-tools {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  flex-shrink: 0;
  margin: 12px 12px 0;
  padding: 10px 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg-subtle);
}

.hospital-create-tools__hint {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 240px;
}

.hospital-create-tools__hint strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
}

.hospital-create-tools__hint span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.hospital-create-tools__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.hospital-create-required-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  flex-shrink: 0;
  margin: 10px 12px 0;
  padding: 10px 12px;
  border: 1px solid var(--spd-p-warning-border, var(--spd-p-border));
  border-left: 3px solid var(--spd-p-warning, var(--spd-p-primary));
  border-radius: 8px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.hospital-create-required-bar strong { color: var(--spd-p-text-strong); }
.hospital-create-required-bar .is-complete { color: var(--spd-p-success, var(--spd-p-primary-text)); font-weight: 700; }
.hospital-create-required-bar__keys { display: inline-flex; gap: 6px; margin-left: auto; }
.hospital-create-required-bar__keys span {
  padding: 2px 8px;
  border: 1px solid var(--spd-p-border);
  border-radius: 999px;
}
.hospital-create-required-bar__keys span.is-done {
  border-color: var(--spd-p-primary);
  background: var(--spd-p-primary-soft);
  color: var(--spd-p-primary-text);
  font-weight: 700;
}

.hospital-create-form :deep(.catalog-detail-record) {
  border-color: var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg);
}

.hospital-create-form :deep(.catalog-detail-section-heading) {
  background: var(--spd-p-bg-subtle);
  border-bottom: 1px solid var(--spd-p-border);
}

.hospital-create-form :deep(.catalog-detail-field) {
  padding: 10px 12px;
  background: var(--spd-p-bg);
}

.hospital-create-form :deep(.catalog-detail-field:focus-within) {
  background: var(--spd-p-primary-bg);
}

.hospital-create-form :deep(.catalog-detail-editor :is(input, select, .el-select, .el-date-editor)) {
  min-height: 34px;
  border-radius: 6px;
}

.hospital-create-form :deep(.catalog-detail-editor input:focus),
.hospital-create-form :deep(.catalog-detail-editor .el-select__wrapper.is-focused),
.hospital-create-form :deep(.catalog-detail-editor .el-date-editor:focus-within) {
  border-color: var(--spd-p-primary);
  box-shadow: 0 0 0 3px var(--spd-p-primary-soft);
}

.hospital-create-form :deep(.req-mark) {
  color: var(--spd-p-danger);
  font-style: normal;
  font-weight: 700;
}

@media (max-width: 760px) {
  .hospital-create-scroll { padding: 8px; }
  .hospital-create-tools { align-items: stretch; }
  .hospital-create-tools__actions { width: 100%; }
  .hospital-create-required-bar__keys { margin-left: 0; }
}
</style>
