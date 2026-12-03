<script setup lang="ts">
import { computed } from 'vue'
import { Check, CheckSquare, Search, Square } from '@lucide/vue'
import { formatStatusText } from '../../utils/chineseDisplay'
import BaseModal from '../common/BaseModal.vue'
import type { QuotaTemplateRow } from '../../api/quotaPackages'

const props = defineProps<{
  open: boolean
  loading: boolean
  error: string
  templateQuery: {
    templateCode: string
    templateName: string
  }
  showAll: boolean
  templates: QuotaTemplateRow[]
}>()

const emit = defineEmits<{
    (event: 'update:open', value: boolean): void
  (event: 'update:showAll', value: boolean): void
  (event: 'select', row: QuotaTemplateRow): void
  (event: 'retry'): void
}>()

const isOpen = computed({
  get: () => props.open,
  set: (value) => emit('update:open', value)
})

const includeDisabled = computed({
  get: () => props.showAll,
  set: (value) => emit('update:showAll', value)
})

function closeDialog() {
  isOpen.value = false
}
</script>

<template>
  <!--
    【标准化】弹窗外壳统一由 common/BaseModal.vue 提供
    （浅色遮罩 + 浅色渐变头部 + 深色标题 + 3px 主色竖条 +
      纯白可滚动内容区 + 纯白底部操作条）。
    本组件只描述**内容**：关键字搜索 + 模板表格。
  -->
  <BaseModal
    :open="isOpen"
    title="选择定数包模板"
    subtitle="打包任务确认"
    size="lg"
    body-flex
    cancel-text="关闭"
    @close="closeDialog"
  >
    <template #body>
      <div class="spd-modal-split">
        <!-- 【筛选区在上】两个筛选项 + 「查询」按钮在同一行；
             「显示已停用」开关放在同一行的末尾。 -->
        <div class="spd-modal-split__form">
          <div class="spd-modal-filter-grid qts-filter-row">
            <label>
              <span>模板编码</span>
              <input v-model="templateQuery.templateCode" placeholder="模板编码" @keyup.enter="emit('retry')" />
            </label>
            <label>
              <span>模板名称</span>
              <input v-model="templateQuery.templateName" placeholder="模板名称" @keyup.enter="emit('retry')" />
            </label>
            <div class="qts-filter-actions">
              <SpdButton label="查询" tone="primary" @click="emit('retry')">
                <template #icon><Search :size="15" /></template>
              </SpdButton>
              <label class="qts-toggle">
                <span class="qts-toggle-box" :class="{ on: includeDisabled }">
                  <Check v-if="includeDisabled" :size="11" />
                </span>
                <span>显示已停用</span>
              </label>
            </div>
          </div>
        </div>

        <div class="spd-modal-split__table">
          <!-- 【列表精简到 6 列】原为 8 列（模板编码 / 模板名称 / 商品名称 / 规格 /
               厂家 / 包内数量 / 状态 / 操作），
               模板编码并入「模板」格、商品名称与规格并入「商品」格。 -->
          <table class="spd-modal-table qts-table">
            <thead>
              <tr>
                <th>模板</th>
                <th>商品</th>
                <th>厂家</th>
                <th>包内数量</th>
                <th>状态</th>
                <th class="col-action">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in templates"
                :key="row.templateId"
                class="qts-row"
                @dblclick="emit('select', row)"
              >
                <td>
                  <div class="cell-stack">
                    <span class="cell-stack__main"><span class="cell-code">{{ row.templateCode }}</span></span>
                    <span class="cell-stack__sub">{{ row.templateName }}</span>
                  </div>
                </td>
                <td>
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productName }}</span>
                    <span class="cell-stack__sub">{{ row.specModel || '-' }}</span>
                  </div>
                </td>
                <td>{{ row.manufacturerName || '-' }}</td>
                <td><span class="cell-qty">{{ row.quantity }} {{ row.unit }}</span></td>
                <td>
                  <SpdStatusChip
                    :tone="row.status === '禁用' || row.status === 'disabled' ? 'neutral' : 'success'"
                    :label="formatStatusText(row.status)"
                  />
                </td>
                <td class="col-action">
                  <SpdButton label="选择" @click="emit('select', row)">
                    <template #icon><Check :size="13" /></template>
                  </SpdButton>
                </td>
              </tr>
              <tr v-if="loading">
                <td colspan="6" class="qts-empty">正在加载打包模板…</td>
              </tr>
              <tr v-else-if="error">
                <td colspan="6" class="qts-empty" role="alert">
                  {{ error }}
                  <SpdButton label="重试" @click="emit('retry')"></SpdButton>
                </td>
              </tr>
              <tr v-else-if="!templates.length">
                <td colspan="6" class="qts-empty">没有找到匹配的定数包模板</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ============================================================
   模板选择弹窗 · 内容层
   ------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部操作条 / 滚动区）已统一由
   frontend/src/components/common/BaseModal.vue 提供，
   本文件只描述弹窗**内容**的排版。
   ============================================================ */
.qts-dialog-body {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

/* ============================================================
   筛选区
   ------------------------------------------------------------
   「查询」按钮与筛选框**同一行**（用户明确要求）：
   筛选项占前两格，按钮与开关占第三格，垂直方向对齐筛选项的控件行。
   ============================================================ */
.qts-filter-row {
  /* 三列：模板编码 | 模板名称 | 操作区 */
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  align-items: end;
}

.qts-filter-actions {
  display: flex;
  align-items: center;
  gap: 14px;
  padding-bottom: 1px;
  white-space: nowrap;
}

@media (max-width: 720px) {
  .qts-filter-row {
    grid-template-columns: minmax(0, 1fr);
  }
}

.qts-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 14px;
  background: var(--spd-p-bg-subtle);
  border-bottom: 1px solid var(--spd-p-border);
  flex-wrap: wrap;
}

.qts-search-group {
  display: flex;
  gap: 8px;
  flex: 1;
  flex-wrap: wrap;
}

.qts-search-group input {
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

.qts-search-group input:focus {
  outline: none;
  border-color: var(--spd-p-primary);
  box-shadow: var(--spd-p-shadow-1);
}

.qts-toggle {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-muted);
  font-weight: 500;
  white-space: nowrap;
  user-select: none;
}

.qts-toggle-box {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border: 1.5px solid var(--spd-p-border-strong);
  border-radius: 4px;
  background: var(--spd-p-bg);
  color: transparent;
  transition: background 0.18s, border-color 0.18s, color 0.18s;
  flex-shrink: 0;
}

.qts-toggle-box.on {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  border-color: transparent;
  color: var(--spd-p-bg);
}

.qts-table-wrap {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

/* ============================================================
   模板选择弹窗 · 列表排版
   ------------------------------------------------------------
   【重要】表格的**配色与斑马纹规则由全局 .spd-modal-table 统一提供**：
     浅灰表头 #F5F7FA + 700 加粗 + 深色字、行底纯白、无斑马纹、保留 Hover。
   本文件早期版本用 scoped 选择器重写了 thead 背景（深色渐变 + 白字），
   但变量 --spd-p-text-secondary 在部分配色下解析不到，
   导致表头变成「透明底 + 白字」——整行表头直接看不见。
   现在不再覆盖配色，只保留本弹窗特有的**列宽与交互**。
   ============================================================ */
.qts-table {
  table-layout: fixed;
}

.qts-table thead th {
  white-space: nowrap;
}

.qts-table thead th.col-action {
  text-align: center;
  width: 120px;
}

.qts-table tbody tr {
  cursor: pointer;
}

.qts-table tbody td.col-action {
  text-align: center;
  white-space: nowrap;
}

.qts-table tbody td.col-action .qts-btn {
  white-space: nowrap;
  flex-shrink: 0;
}

.cell-code {
  color: var(--spd-p-primary);
  font-weight: 700;
  font-size: var(--spd-font-size-base);
}

.cell-qty {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--spd-p-info) 10%, transparent);
  color: var(--spd-p-primary);
  font-weight: 700;
  font-size: var(--spd-font-size-base);
}

.qts-empty {
  padding: 32px 14px;
  text-align: center;
  color: var(--spd-p-text-secondary);
}

.qts-row {
  font-size: var(--spd-font-size-base);
}
</style>
