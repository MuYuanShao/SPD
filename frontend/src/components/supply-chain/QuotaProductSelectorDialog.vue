<script setup lang="ts">
import { computed } from 'vue'
import { Check, Search } from '@lucide/vue'
import BaseModal from '../common/BaseModal.vue'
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
  <!--
    【标准化】弹窗外壳统一由 common/BaseModal.vue 提供
    （浅色遮罩 + 浅色渐变头部 + 深色标题 + 3px 主色竖条 +
      纯白可滚动内容区 + 纯白底部操作条）。
    本组件只描述**内容**：关键字搜索 + 商品表格 + 分页。
  -->
  <BaseModal
    :open="isOpen"
    title="选择商品"
    subtitle="定数包模板维护"
    size="lg"
    body-flex
    cancel-text="关闭"
    @close="closeDialog"
  >
    <template #body>
      <div class="spd-modal-split">
        <!-- 【筛选区在上】两个筛选项 + 「查询」按钮在同一行 -->
        <div class="spd-modal-split__form">
          <div class="spd-modal-filter-grid qps-filter-row">
            <label>
              <span>商品编码</span>
              <input v-model="productQuery.productCode" placeholder="商品编码" @keyup.enter="emit('search')" />
            </label>
            <label>
              <span>商品名称</span>
              <input v-model="productQuery.productName" placeholder="商品名称" @keyup.enter="emit('search')" />
            </label>
            <div class="qps-filter-actions">
              <SpdButton label="查询" tone="primary" @click="emit('search')">
                <template #icon><Search :size="15" /></template>
              </SpdButton>
            </div>
          </div>
        </div>

        <div class="spd-modal-split__table">
          <!-- 【列表精简到 6 列】原为 7 列（编码 / 名称 / 规格 / 厂家 / 单价 / 单位 / 操作），
               规格型号合并进「商品」单元格的上行/下行展示。 -->
          <table class="spd-modal-table qps-table">
            <thead>
              <tr>
                <th>商品编码</th>
                <th>商品</th>
                <th>厂家</th>
                <th>单价</th>
                <th>单位</th>
                <th class="col-action">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading">
                <td colspan="6" class="qps-empty">正在加载商品列表...</td>
              </tr>
              <tr
                v-for="row in products"
                v-else
                :key="String(row.code)"
                class="qps-row"
                @dblclick="emit('select', row)"
              >
                <td><span class="cell-code">{{ row.code }}</span></td>
                <td>
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.name }}</span>
                    <span class="cell-stack__sub">{{ row.spec || '-' }}</span>
                  </div>
                </td>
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
                <td colspan="6" class="qps-empty">没有找到已启用定数管理的商品</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>

    <template #footer>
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
    </template>
  </BaseModal>
</template>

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
