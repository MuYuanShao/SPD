<script setup lang="ts">
import { computed } from 'vue'
import { Check, Search, X } from '@lucide/vue'
import PaginationControls from '../common/PaginationControls.vue'

const props = defineProps<{
  open: boolean
  loading: boolean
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

function closeDialog() {
  isOpen.value = false
}

function priceText(value: unknown) {
  return value ? `¥ ${Number(value).toFixed(2)}` : '-'
}
</script>

<template>
  <div v-if="isOpen" class="attachment-preview-mask" @click.self="closeDialog">
    <section class="qps-dialog" role="dialog" aria-modal="true">
      <header class="qps-dialog-header">
        <div class="qps-dialog-title">
          <p>定数包模板维护</p>
          <h3>选择商品</h3>
        </div>
        <SpdButton label="" tone="primary" aria-label="关闭" @click="closeDialog">
          <template #icon><X :size="18" /></template>
        </SpdButton>
      </header>

      <div class="qps-dialog-body">
        <div class="qps-toolbar">
          <div class="qps-search-group">
            <input v-model="productQuery.productCode" placeholder="商品编码" @keyup.enter="emit('search')" />
            <input v-model="productQuery.productName" placeholder="商品名称" @keyup.enter="emit('search')" />
          </div>
          <SpdButton label="查询" tone="primary" @click="emit('search')">
          <template #icon><Search :size="15" /></template>
        </SpdButton>
        </div>

        <div class="qps-table-wrap">
          <table class="qps-table">
            <thead>
              <tr>
                <th>商品编码</th>
                <th>商品名称</th>
                <th>规格型号</th>
                <th>厂家</th>
                <th>单价</th>
                <th>单位</th>
                <th class="col-action">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading">
                <td colspan="7" class="qps-empty">正在加载商品列表...</td>
              </tr>
              <tr
                v-for="row in products"
                v-else
                :key="String(row.code)"
                class="qps-row"
                @dblclick="emit('select', row)"
              >
                <td><span class="cell-code">{{ row.code }}</span></td>
                <td><strong>{{ row.name }}</strong></td>
                <td>{{ row.spec || '-' }}</td>
                <td>{{ row.manufacturer || '-' }}</td>
                <td>{{ priceText(row.price) }}</td>
                <td>{{ row.unit || '-' }}</td>
                <td class="col-action">
                  <SpdButton label="选择" @click="emit('select', row)">
          <template #icon><Check :size="13" /></template>
        </SpdButton>
                </td>
              </tr>
              <tr v-if="!loading && !products.length">
                <td colspan="7" class="qps-empty">没有找到已启用定数管理的商品</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="qps-pagination">
          <PaginationControls
            :page="page"
            :size="size"
            :total="total"
            :loading="loading"
            @change-page="emit('change-page', $event)"
            @change-size="emit('change-size', $event)"
          />
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.qps-dialog {
  width: min(1280px, calc(100vw - 32px)) !important;
  max-height: 92vh !important;
  display: flex !important;
  flex-direction: column;
  background: var(--spd-p-bg);
  border: 0 !important;
  border-radius: 16px !important;
  box-shadow: var(--spd-p-shadow-dialog);
  overflow: hidden;
}

.qps-dialog-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 18px 24px;
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  color: var(--spd-p-bg);
}

.qps-dialog-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.qps-dialog-title p {
  width: 100%;
  margin: 0 0 4px;
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
  letter-spacing: 0.5px;
  opacity: 0.85;
}

.qps-dialog-title h3 {
  margin: 0;
  font-size: var(--spd-font-size-xl);
  font-weight: 600;
  color: var(--spd-p-bg);
}

.qps-table tbody td {
  padding: 9px 14px;
  border-bottom: 1px solid var(--spd-p-bg-muted);
  vertical-align: middle;
}

.qps-table tbody tr:nth-child(even) td {
  background: var(--spd-p-bg-muted);
}

.qps-table tbody tr:hover td {
  background: var(--spd-p-primary-bg);
}
.qps-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 36px;
  padding: 5px 14px;
  border: 1px solid transparent;
  border-radius: 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  cursor: pointer;
  transition: background 0.18s, transform 0.18s, box-shadow 0.18s, color 0.18s;
  font-family: inherit;
}

.qps-btn:hover { transform: translateY(-1px); }
.qps-btn:active { transform: translateY(0); }
.qps-btn:disabled { opacity: 0.6; cursor: not-allowed; transform: none; }

.qps-btn-sm {
  min-height: 28px;
  padding: 3px 12px;
  font-size: var(--spd-font-size-sm);
}

.qps-btn-primary {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.qps-btn-primary:hover:not(:disabled) {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  box-shadow: var(--spd-p-shadow-2);
}

.qps-btn-ghost {
  width: 32px;
  min-height: 32px;
  padding: 0;
  justify-content: center;
  background: color-mix(in srgb, var(--spd-p-bg) 18%, transparent);
  color: var(--spd-p-bg);
  border-color: color-mix(in srgb, var(--spd-p-bg) 30%, transparent);
}

.qps-btn-ghost:hover {
  background: color-mix(in srgb, var(--spd-p-bg) 30%, transparent);
}

</style>

<style scoped>
/* ============================================================
   商品选择弹窗 · 内容层
   ------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部操作条 / 滚动区）已统一由
   frontend/src/components/common/BaseModal.vue 提供，
   本文件只描述弹窗**内容**的排版。
   ============================================================ */
.qps-dialog-body {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

/* ============================================================
   筛选区
   ------------------------------------------------------------
   「查询」按钮与筛选框**同一行**（用户明确要求）。
   ============================================================ */
.qps-filter-row {
  /* 三列：商品编码 | 商品名称 | 操作区 */
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  align-items: end;
}

.qps-filter-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  padding-bottom: 1px;
  white-space: nowrap;
}

@media (max-width: 720px) {
  .qps-filter-row {
    grid-template-columns: minmax(0, 1fr);
  }
}

.qps-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  background: var(--spd-p-bg-subtle);
  border-bottom: 1px solid var(--spd-p-border);
  flex-wrap: wrap;
}

.qps-search-group {
  display: flex;
  gap: 8px;
  flex: 1;
  flex-wrap: wrap;
}

.qps-search-group input {
  min-height: 36px;
  padding: 5px 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  transition: border-color 0.18s, box-shadow 0.18s;
  min-width: 140px;
}

.qps-search-group input:focus {
  outline: none;
  border-color: var(--spd-p-primary);
  box-shadow: var(--spd-p-shadow-1);
}

.qps-table-wrap {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

/* ============================================================
   商品选择弹窗 · 列表排版
   ------------------------------------------------------------
   【重要】表格的**配色与斑马纹规则由全局 .spd-modal-table 统一提供**：
     浅灰表头 #F5F7FA + 700 加粗 + 深色字、行底纯白、无斑马纹、保留 Hover。
   本文件早期版本用 scoped 选择器重写了 thead 背景（深色渐变 + 白字），
   但变量 --spd-p-text-secondary 在部分配色下解析不到，
   导致表头变成「透明底 + 白字」——整行表头直接看不见。
   现在不再覆盖配色，只保留本弹窗特有的**列宽与交互**。
   ============================================================ */
.qps-table {
  table-layout: auto;
}

.qps-table thead th {
  white-space: nowrap;
}

.qps-table thead th.col-action {
  text-align: center;
  width: 90px;
}

.qps-table tbody tr {
  cursor: pointer;
}

.qps-table tbody td.col-action {
  text-align: center;
}

.cell-code {
  color: var(--spd-p-primary);
  font-weight: 700;
  font-size: var(--spd-font-size-base);
}

.qps-empty {
  padding: 32px 14px;
  text-align: center;
  color: var(--spd-p-text-secondary);
}

.qps-pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  width: 100%;
}
</style>
