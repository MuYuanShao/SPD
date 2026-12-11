<script setup lang="ts">
import { X } from '@lucide/vue'
import type { PartnerOption } from '../../api/masterData'
import CatalogCreateEditor from './CatalogCreateEditor.vue'

defineProps<{
  open: boolean
  saving?: boolean
  form: Record<string, unknown> & { additionalFields?: Record<string, string | null> }
  manufacturerOptions: PartnerOption[]
  supplierOptions: PartnerOption[]
}>()

defineEmits<{
  close: []
  save: []
}>()
</script>

<template>
  <div v-if="open" class="attachment-preview-mask" @click.self="!saving && $emit('close')">
    <section class="supplier-dialog product-dialog hospital-create-dialog" role="dialog"
      aria-modal="true" aria-labelledby="hospital-create-title">
      <header>
        <div>
          <p>医院目录</p>
          <h3 id="hospital-create-title">新增商品</h3>
        </div>
        <div class="catalog-detail-actions">
          <SpdButton label="取消" tone="neutral" type="button" :disabled="saving" @click="$emit('close')" />
          <SpdButton tone="primary" type="submit" form="hospital-create-product-form" :loading="saving">
            {{ saving ? '提交中...' : '保存' }}
          </SpdButton>
          <SpdButton icon-only variant="ghost" tone="neutral" type="button" aria-label="关闭"
            :disabled="saving" @click="$emit('close')">
            <template #icon><X :size="18" /></template>
          </SpdButton>
        </div>
      </header>
      <form id="hospital-create-product-form" class="hospital-create-form" @submit.prevent="!saving && $emit('save')">
        <CatalogCreateEditor :form="form" :saving="saving"
          :manufacturer-options="manufacturerOptions" :supplier-options="supplierOptions" />
      </form>
    </section>
  </div>
</template>

<style scoped src="../../styles/master-data/catalog-record-editor.css"></style>

<style scoped>
.supplier-dialog.product-dialog.hospital-create-dialog {
  display: flex;
  flex-direction: column;
  width: min(1320px, 96vw) !important;
  overflow: hidden;
}
.hospital-create-form {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px 12px 16px;
  background: var(--spd-bg-page-gradient, var(--spd-bg-page));
}
</style>
