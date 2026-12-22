<script setup lang="ts">
import InsuranceClassification from './InsuranceClassification.vue'
import { dictionaryKeys } from '../../api/insuranceDictionary'
import { useId } from 'vue'
import { catalogAdditionalFieldGroups, displayCatalogAdditionalField } from '../../config/catalogAdditionalFields'

const fields = defineModel<Record<string, string | null> | undefined>()
defineProps<{ readonly?: boolean }>()
const labelPrefix = useId()

function update(key: string, value: string) {
  fields.value = { ...fields.value, [key]: value }
}
</script>

<template>
  <section class="catalog-additional" aria-label="商品扩展信息">
    <h3 class="catalog-additional-title">商品扩展信息</h3>
    <fieldset v-for="group in catalogAdditionalFieldGroups" :key="group.label" class="catalog-additional-group">
      <legend>{{ group.label }}</legend>
      <InsuranceClassification v-if="group.label === '医保分类与支付'" v-model="fields" :readonly="readonly" />
      <label v-for="field in group.fields.filter(f => f.key !== 'medicalInsuranceCode' && !dictionaryKeys.has(f.key))" :key="field.key">
        <span :id="`${labelPrefix}-${field.key}`">{{ field.label }}</span>
        <span v-if="readonly" class="catalog-additional-value">{{ displayCatalogAdditionalField(fields, field.key, field.type) }}</span>
        <el-select v-else-if="field.type === 'b'" :aria-labelledby="`${labelPrefix}-${field.key}`"
          :model-value="fields?.[field.key] ?? ''" popper-class="spd-select-popper"
          @change="(value: string) => update(field.key, value)">
          <el-option label="未填写" value="" />
          <el-option label="是" value="true" />
          <el-option label="否" value="false" />
        </el-select>
        <input
          v-else
          :value="fields?.[field.key] ?? ''"
          :type="field.type === 'text' ? 'text' : 'number'"
          :maxlength="field.type === 'text' ? 500 : undefined"
          :min="field.type === 'text' ? undefined : 0"
          :max="field.type === 'p' ? 100 : undefined"
          :step="field.type === 'text' ? undefined : 0.0001"
          @input="update(field.key, ($event.target as HTMLInputElement).value)"
        />
      </label>
    </fieldset>
  </section>
</template>

<style scoped>
.catalog-additional {
  grid-column: 1 / -1;
  min-width: 0;
  padding: 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  background: var(--el-bg-color);
}

.catalog-additional-title {
  margin: 0;
  font-size: inherit;
  font-weight: 600;
}

.catalog-additional-group {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr));
  gap: 12px;
  min-width: 0;
  margin: 12px 0 0;
  padding: 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
}

.catalog-additional-group label {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.catalog-additional-group :is(input, select) {
  box-sizing: border-box;
  width: 100%;
  min-height: 34px;
  padding: 4px 8px;
  color: var(--el-text-color-primary);
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
}

.catalog-additional-value {
  overflow-wrap: anywhere;
}
</style>
