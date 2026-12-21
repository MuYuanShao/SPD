<script setup lang="ts">
import { computed } from 'vue'
import { Check, Search } from '@lucide/vue'
import BaseModal from '../common/BaseModal.vue'
import MdPagination from '../master-data/MdPagination.vue'

const props = defineProps<{
  open: boolean
  loading: boolean
  error: string
  page: number
  size: number
  total: number
  productQuery: {
    productCode: string
    productName: string
  }
  products: Record<string, unknown>[]
}>()

const emit = defineEmits<{
  (event: 'update:open', value: boolean): void
  (event: 'search'): void
  (event: 'change-page', page: number): void
  (event: 'change-size', size: number): void
  (event: 'select', row: Record<string, unknown>): void
}>()

const isOpen = computed({
  get: () => props.open,
  set: (value) => emit('update:open', value)
})

function resetQuery() {
  props.productQuery.productCode = ''
  props.productQuery.productName = ''
  emit('search')
}

function priceText(value: unknown) {
  return value != null && value !== '' && Number.isFinite(Number(value)) ? `¥ ${Number(value).toFixed(2)}` : '-'
}
</script>

<template>
  <BaseModal :open="isOpen" width="1040px" title="选择商品" body-flex @close="isOpen = false">
    <template #body>
    <form class="qps-toolbar" @submit.prevent="emit('search')">
      <label>商品编码<input v-model.trim="productQuery.productCode" placeholder="商品编码" /></label>
      <label>商品名称<input v-model.trim="productQuery.productName" placeholder="商品名称" /></label>
      <div class="qps-buttons">
        <SpdButton label="重置" tone="neutral" @click="resetQuery" />
        <SpdButton label="查询" tone="primary" type="submit">
          <template #icon><Search :size="15" /></template>
        </SpdButton>
      </div>
    </form>

    <p v-if="error" class="qps-error" role="alert">{{ error }}</p>
    <div class="qps-table-wrap">
      <table class="spd-modal-table qps-table">
        <colgroup>
          <col style="width: 14%" /><col style="width: 25%" /><col style="width: 13%" />
          <col style="width: 17%" /><col style="width: 12%" /><col style="width: 8%" /><col style="width: 11%" />
        </colgroup>
        <thead>
          <tr>
            <th scope="col">商品编码</th><th scope="col">商品名称</th><th scope="col">规格型号</th>
            <th scope="col">厂家</th><th scope="col" class="qps-price">单价</th>
            <th scope="col" class="qps-center">单位</th><th scope="col" class="qps-center">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-if="loading"><td colspan="7" class="qps-empty">正在加载商品列表...</td></tr>
          <template v-else>
            <tr v-for="row in products" :key="String(row.code)" class="qps-row" @click="emit('select', row)">
              <td class="qps-code">{{ row.code }}</td><td><strong>{{ row.name }}</strong></td>
              <td>{{ row.spec || '-' }}</td><td>{{ row.manufacturer || '-' }}</td>
              <td class="qps-price">{{ priceText(row.price) }}</td><td class="qps-center">{{ row.unit || '-' }}</td>
              <td class="qps-center">
                <SpdButton label="选择" tone="primary" class="qps-select" @click.stop="emit('select', row)">
                  <template #icon><Check :size="13" /></template>
                </SpdButton>
              </td>
            </tr>
            <tr v-if="!products.length"><td colspan="7"></td></tr>
          </template>
        </tbody>
      </table>
    </div>
    </template>

    <template #footer>
      <MdPagination
        :page="page" :size="size" :total="total" :total-pages="Math.max(1, Math.ceil(total / size))"
        :loading="loading" @update:page="emit('change-page', $event)" @update:size="emit('change-size', $event)"
      />
    </template>
  </BaseModal>
</template>

<style scoped>
/* 弹窗体为 flex 列：筛选区固定、表格区内滚动，底部不截断 */
.qps-toolbar {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr)) auto;
  align-items: end;
  gap: 12px 16px;
  padding: 14px 16px;
  margin-bottom: 14px;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 12px;
  background: var(--spd-p-bg-subtle);
  flex: 0 0 auto;
}

.qps-toolbar label { display: grid; gap: 6px; min-width: 0; font-weight: 600; font-size: var(--spd-font-size-base); color: var(--spd-p-text-strong); }
.qps-toolbar input {
  min-width: 0;
  height: 40px;
  min-height: 40px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text);
  padding: 7px 12px;
  font-size: var(--spd-font-size-base);
}
.qps-toolbar input:focus { outline: none; border-color: var(--spd-p-primary); box-shadow: 0 0 0 3px var(--spd-p-primary-soft); }

.qps-buttons { display: flex; gap: 8px; align-items: center; flex-wrap: nowrap; }
.qps-buttons :deep(.spd-btn) { min-height: 40px; }
.qps-error { margin: 0 0 12px; padding: 10px 14px; border-radius: 10px; border: 1px solid var(--spd-p-danger); background: color-mix(in srgb, var(--spd-p-danger) 8%, transparent); color: var(--spd-p-danger-strong); font-size: var(--spd-font-size-sm); flex: 0 0 auto; }
.qps-table-wrap { overflow: auto; flex: 1 1 auto; min-height: 220px; border: 1px solid var(--spd-p-border-subtle); border-radius: 12px; background: var(--spd-p-bg); }
.qps-table { border-collapse: separate; border-spacing: 0; table-layout: fixed; width: 100%; min-width: 680px; }
.qps-table th, .qps-table td { padding: 10px 12px; text-align: left; }
.qps-table th { position: sticky; top: 0; z-index: 1; background: var(--spd-p-table-head-bg, #f5f7fa); color: var(--spd-p-text-strong); font-weight: 700; white-space: nowrap; border-bottom: 1px solid var(--spd-p-border); }
.qps-table td { height: 53px; border-bottom: 1px solid var(--spd-p-border); overflow-wrap: anywhere; }
.qps-table tbody tr:last-child td { border-bottom: 0; }
.qps-row { cursor: pointer; }
.qps-table .qps-row:hover td, .qps-table .qps-row:focus-within td { background: var(--spd-p-primary-bg); }
.qps-code { font-family: var(--spd-font-family-mono); }
.qps-table .qps-price { text-align: right; font-variant-numeric: tabular-nums; }
.qps-table .qps-center, .qps-table .qps-empty { text-align: center; }
.qps-table .qps-select { min-height: 26px; white-space: nowrap; }

@media (max-width: 640px) {
  .qps-toolbar { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .qps-buttons { grid-column: 1 / -1; justify-content: flex-end; }
}
</style>
