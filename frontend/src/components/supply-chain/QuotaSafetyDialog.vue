<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Check, Search } from '@lucide/vue'
import { formatStatusText } from '../../utils/chineseDisplay'
import BaseModal from '../common/BaseModal.vue'
import PaginationControls from '../common/PaginationControls.vue'
import { notifyWarning } from '../../composables/useNotify'
import type { QuotaTemplateRow } from '../../api/quotaPackages'

const props = defineProps<{
  mode: 'create' | 'edit'
  safetyForm: {
    deptCode: string
    deptName: string
    warehouseName: string
    templateCode: string
    templateId?: number
    productCode: string
    minQty: number
    maxQty: number
  }
  catalogQuery: {
    templateCode: string
    templateName: string
    deptName: string
    productName: string
  }
  templates: QuotaTemplateRow[]
  warehouses: Array<{ name: string; dept: string; deptCode: string }>
  filteredCount: number
  page: number
  size: number
  loading: boolean
  submitting?: boolean
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'submit'): void
  (event: 'select-template', row: QuotaTemplateRow): void
  (event: 'select-warehouse', warehouse: { name: string; dept: string; deptCode: string }): void
  (event: 'change-page', page: number): void
  (event: 'change-size', size: number): void
}>()

function isSelectedTemplate(row: QuotaTemplateRow) {
  const sameTemplate = props.safetyForm.templateId != null
    ? row.templateId === props.safetyForm.templateId
    : row.templateCode === props.safetyForm.templateCode
  return sameTemplate && row.productCode === props.safetyForm.productCode
}

const warehouseKeyword = ref('')
const warehouseDropdownOpen = ref(false)

watch(
  () => props.mode,
  () => {
    warehouseKeyword.value = props.mode === 'edit' ? props.safetyForm.warehouseName : ''
    warehouseDropdownOpen.value = false
  }
)

const filteredWarehouses = computed(() => {
  const keyword = warehouseKeyword.value.trim()
  if (!keyword) return props.warehouses
  return props.warehouses.filter(
    (warehouse) => warehouse.name.includes(keyword) || (warehouse.dept || '').includes(keyword)
  )
})

function selectTemplate(row: QuotaTemplateRow) {
  emit('select-template', row)
}

function selectWarehouse(warehouse: { name: string; dept: string; deptCode: string }) {
  warehouseDropdownOpen.value = false
  warehouseKeyword.value = warehouse.name
  emit('select-warehouse', warehouse)
}

/**
 * 唯一提交出口：由 BaseModal 底部标准操作条的「确定」触发。
 * 校验不通过时只用消息弹层提示（不渲染页面内联错误块），且不发出 submit。
 */
function handleSubmit() {
  if (props.submitting) return
  const min = Number(props.safetyForm.minQty)
  const max = Number(props.safetyForm.maxQty)
  if (!props.safetyForm.templateCode || !props.safetyForm.productCode) {
    notifyWarning('请先在右侧定数包目录中选择一条定数包', { duration: 4000, showClose: true })
    return
  }
  if (!props.safetyForm.deptCode && !props.safetyForm.deptName) {
    notifyWarning('请选择关联库房（需已关联科室的库房），科室不能为空', { duration: 4000, showClose: true })
    return
  }
  if (!Number.isFinite(min) || !Number.isFinite(max) || min < 0 || max < 0) {
    notifyWarning('安全下限和安全上限必须为非负数', { duration: 4000, showClose: true })
    return
  }
  if (min > max) {
    notifyWarning('安全下限不能大于安全上限', { duration: 4000, showClose: true })
    return
  }
  emit('submit')
}
</script>

<template>
  <BaseModal
    :open="true"
    width="1280px"
    :title="mode === 'create' ? '新增科室安全量' : '编辑科室安全量'"
    body-flex
    :loading="submitting"
    @close="$emit('close')"
  >
    <template #body>
      <div class="qs-dialog-body">
        <!-- 左侧表单 -->
        <div class="qs-form-section">
          <div class="qs-form-header">
            <strong>安全量设置</strong>
          </div>

          <div class="qs-form-fields">
            <label class="qs-field qs-field-wide">
              <span>定数包（先选择）</span>
              <input
                :value="safetyForm.templateCode ? `${safetyForm.templateCode} / ${safetyForm.productCode}` : ''"
                readonly
                placeholder="在右侧定数包列表中选择一条"
                class="qs-input-readonly"
              />
            </label>

            <label class="qs-field qs-field-wide qs-warehouse-field">
              <span>关联库房</span>
              <div class="qs-warehouse-search">
                <input
                  v-model.trim="warehouseKeyword"
                  type="search"
                  placeholder="输入库房名称"
                  aria-label="搜索库房"
                  @keydown.enter.prevent="warehouseDropdownOpen = true"
                  @focus="warehouseDropdownOpen = true"
                />
                <SpdButton label="" tone="primary" icon-only title="搜索库房" @click="warehouseDropdownOpen = true">
          <template #icon><Search :size="15" /></template>
        </SpdButton>
              </div>
              <ul v-if="warehouseDropdownOpen" class="qs-warehouse-results">
                <li v-for="warehouse in filteredWarehouses" :key="warehouse.name">
                  <button type="button" @click="selectWarehouse(warehouse)">
                    {{ warehouse.name }}
                    <small>{{ warehouse.dept && warehouse.dept !== '-' ? warehouse.dept : '未关联科室' }}</small>
                  </button>
                </li>
                <li v-if="!filteredWarehouses.length" class="qs-warehouse-empty">没有匹配的库房</li>
              </ul>
              <div v-if="safetyForm.warehouseName" class="qs-warehouse-hint">
                <Check :size="12" />
                已选：{{ safetyForm.warehouseName }}，科室：{{ safetyForm.deptName || '未关联科室' }}
              </div>
            </label>

            <label class="qs-field">
              <span>安全下限</span>
              <input v-model.number="safetyForm.minQty" type="number" min="0" />
            </label>

            <label class="qs-field">
              <span>安全上限</span>
              <input v-model.number="safetyForm.maxQty" type="number" min="0" />
            </label>
          </div>

        </div>

        <!-- 右侧目录表 -->
        <div class="qs-catalog-section">
          <div class="qs-form-header">
            <strong>定数包目录</strong>
          </div>

          <div class="qs-catalog-toolbar">
            <input v-model="catalogQuery.templateCode" placeholder="模板编码" @keydown.enter="$emit('change-page', 1)" />
            <input v-model="catalogQuery.templateName" placeholder="模板名称" @keydown.enter="$emit('change-page', 1)" />
            <input v-model="catalogQuery.productName" placeholder="商品名称" @keydown.enter="$emit('change-page', 1)" />
            <SpdButton label="搜索" @click="$emit('change-page', 1)">
          <template #icon><Search :size="14" /></template>
        </SpdButton>
          </div>

          <div class="qs-catalog-table-wrap">
            <table class="spd-modal-table qs-catalog-table">
              <colgroup>
                <col style="width: 15%" />
                <col style="width: 18%" />
                <col style="width: 15%" />
                <col style="width: 20%" />
                <col style="width: 12%" />
                <col style="width: 9%" />
                <col style="width: 8%" />
                <col style="width: 11%" />
              </colgroup>
              <thead>
                <tr>
                  <th scope="col">模板编码</th>
                  <th scope="col">模板名称</th>
                  <th scope="col">商品编码</th>
                  <th scope="col">商品名称</th>
                  <th scope="col">规格</th>
                  <th scope="col" class="is-num">包内数量</th>
                  <th scope="col">状态</th>
                  <th scope="col" class="col-action">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="row in templates"
                  :key="`${row.templateId}:${row.productCode}`"
                  class="qs-catalog-row"
                  :class="{ selected: isSelectedTemplate(row) }"
                  @dblclick="selectTemplate(row)"
                >
                  <td :title="row.templateCode"><span class="cell-code">{{ row.templateCode }}</span></td>
                  <td :title="row.templateName"><strong>{{ row.templateName }}</strong></td>
                  <td :title="row.productCode">{{ row.productCode }}</td>
                  <td :title="row.productName">{{ row.productName }}</td>
                  <td :title="row.specModel">{{ row.specModel || '-' }}</td>
                  <td class="is-num"><span class="cell-qty">{{ row.quantity }} {{ row.unit }}</span></td>
                  <td>
                    <SpdStatusChip
                      :tone="row.status === '禁用' || row.status === 'disabled' ? 'neutral' : 'success'"
                      :label="formatStatusText(row.status)"
                    />
                  </td>
                  <td class="col-action">
                    <SpdButton label="选择" tone="primary" @click="selectTemplate(row)">
          <template #icon><Check :size="12" /></template>
        </SpdButton>
                  </td>
                </tr>
                <tr v-if="!filteredCount">
                  <td colspan="8" class="is-empty">没有找到匹配的定数包目录</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div class="qs-catalog-pagination">
            <PaginationControls
              :page="page"
              :size="size"
              :total="filteredCount"
              :loading="loading"
              :page-size-options="[5, 10, 20, 50]"
              @change-page="$emit('change-page', $event)"
              @change-size="$emit('change-size', $event)"
            />
          </div>
        </div>
      </div>
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" :disabled="submitting" @click="$emit('close')" />
      <SpdButton tone="primary" :loading="submitting" @click="handleSubmit">
        <template #icon><Check :size="15" /></template>
        {{ mode === 'create' ? '保存安全量' : '保存修改' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ============================================================
   科室安全量弹窗 · 内容层
   ------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部操作条 / 滚动区）由
   components/common/BaseModal.vue 统一提供；
   表单控件规格来自全局 spd-modal-template.css。
   本文件只描述本弹窗特有的两栏布局与目录表。
   ============================================================ */
.qs-dialog-body {
  display: grid;
  grid-template-columns: 340px 1fr;
  flex: 1;
  min-height: 0;
  overflow: hidden;
  gap: 16px;
  padding: 16px;
  background: var(--spd-p-bg-subtle, #f6f8f9);
  box-sizing: border-box;
}

@media (max-width: 900px) {
  .qs-dialog-body {
    grid-template-columns: 1fr;
    overflow-y: auto;
  }
}
.qs-form-section {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--spd-p-border-subtle, #e5ecec);
  border-radius: 12px;
  background: #fff;
  overflow: hidden;
  box-shadow: 0 1px 4px rgba(31,111,109,.06);
}
.qs-catalog-section {
  border: 1px solid var(--spd-p-border-subtle, #e5ecec);
  border-radius: 12px;
  background: #fff;
  overflow: hidden;
  box-shadow: 0 1px 4px rgba(31,111,109,.06);
}
.qs-form-header {
  padding: 14px 18px;
  border-bottom: 1px solid var(--spd-p-border-subtle, #e5ecec);
  background: #fff;
  flex-shrink: 0;
  border-top: 3px solid var(--spd-p-primary, #1f6f6d);
  border-radius: 12px 12px 0 0;
}
.qs-form-header strong {
  font-size: var(--spd-font-size-lg);
  font-weight: 700;
  color: var(--spd-p-text, #1f2d3d);
  letter-spacing: .02em;
}

.qs-form-fields {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px 12px;
  padding: 18px;
  flex: 1;
  overflow-y: auto;
  overflow-x: visible;
  align-content: start;
}
.qs-warehouse-field { overflow: visible; z-index: 40; }
.qs-form-section { overflow: visible; }
.qs-form-fields > :not(.qs-field-wide) { min-width: 0; }

.qs-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-muted, #5b6b7a);
  font-weight: 600;
}
.qs-field > span { line-height: 1.4; }

.qs-field-wide {
  grid-column: 1 / -1;
}

.qs-field input {
  min-height: 42px;
  height: 42px;
  padding: 0 12px;
  border: 1px solid var(--spd-p-border, #d7e0e3);
  border-radius: 8px;
  background: #fff;
  color: var(--spd-p-text, #1f2d3d);
  font-size: var(--spd-font-size-base);
  transition: border-color 0.18s, box-shadow 0.18s;
  box-sizing: border-box;
  width: 100%;
}
.qs-field input:focus {
  outline: none;
  border-color: var(--spd-p-primary, #1f6f6d);
  box-shadow: 0 0 0 3px rgba(31,111,109,.14);
}
.qs-input-readonly {
  background: #f2f6f6 !important;
  color: #33565a !important;
  cursor: default;
  font-weight: 600;
}
.qs-warehouse-field {
  position: relative;
}

.qs-warehouse-search {
  display: flex;
  gap: 6px;
  align-items: center;
}

.qs-warehouse-search input {
  flex: 1;
  min-width: 0;
}

.qs-warehouse-results {
  position: absolute;
  z-index: var(--spd-popper-z, 100200) !important;
  top: calc(100% - 2px);
  left: 0;
  right: 0;
  max-height: 200px;
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-3);
  padding: 4px;
  list-style: none;
  margin: 0;
}

.qs-warehouse-results li button {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--spd-p-text);
  padding: 8px 10px;
  text-align: left;
  font: inherit;
  font-size: var(--spd-font-size-base);
  cursor: pointer;
}

.qs-warehouse-results li button:hover {
  background: var(--spd-p-primary-bg);
}

.qs-warehouse-results li button small {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.qs-warehouse-empty {
  color: var(--spd-p-text-secondary);
  padding: 8px 10px;
  font-size: var(--spd-font-size-sm);
}
.qs-catalog-section {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

.qs-catalog-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 14px;
  background: var(--spd-p-bg);
  border-bottom: 1px solid var(--spd-p-border);
  flex-wrap: wrap;
  flex-shrink: 0;
}

.qs-catalog-toolbar input {
  min-height: 38px;
  padding: 0 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  height: 38px;
  box-sizing: border-box;
  background: var(--spd-p-bg);
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  transition: border-color 0.18s, box-shadow 0.18s;
  min-width: 110px;
}

.qs-catalog-toolbar input:focus {
  outline: none;
  border-color: var(--spd-p-primary);
  box-shadow: var(--spd-p-shadow-1);
}

.qs-catalog-table-wrap {
  flex: 1;
  min-height: 0;
  overflow: auto;
  border-top: 1px solid var(--spd-p-border-subtle);
  background: var(--spd-p-bg);
}
/* 本表只补列宽容器；表头/行底/hover 全部走全局 .spd-modal-table 标准
   （浅灰表头 #F5F7FA + 深色加粗字、纯白行、无斑马纹、hover 高亮），
   不再在此覆盖颜色，避免再次出现深色表头与标准弹窗不一致。 */
.qs-catalog-table {
  table-layout: fixed;
  min-width: 760px;
}
.qs-catalog-table tbody td.col-action {
  text-align: right;
  white-space: nowrap;
}
.qs-catalog-table tbody td.col-action .qs-btn {
  white-space: nowrap;
  flex-shrink: 0;
}

.qs-empty {
  padding: 32px 14px;
  text-align: center;
  color: var(--spd-p-text-secondary);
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
.qs-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 32px;
  padding: 5px 14px;
  border: 1px solid transparent;
  border-radius: 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  cursor: pointer;
  transition: background 0.18s, transform 0.18s, box-shadow 0.18s, color 0.18s;
  font-family: inherit;
}

.qs-btn:hover { transform: translateY(-1px); }
.qs-btn:active { transform: translateY(0); }
.qs-btn:disabled { opacity: 0.6; cursor: not-allowed; transform: none; }

.qs-btn-icon {
  width: 32px; min-height: 32px; padding: 0; justify-content: center;
}

.qs-btn-sm {
  min-height: 28px; padding: 3px 12px; font-size: var(--spd-font-size-sm);
}

.qs-btn-primary {
  background: var(--spd-p-primary);
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.qs-btn-primary:hover:not(:disabled) {
  background: var(--spd-p-primary-hover);
  box-shadow: var(--spd-p-shadow-2);
}

.qs-btn-secondary {
  background: color-mix(in srgb, var(--spd-p-primary) 10%, transparent);
  color: var(--spd-p-primary-hover);
  border-color: color-mix(in srgb, var(--spd-p-primary) 20%, transparent);
}

.qs-btn-secondary:hover:not(:disabled) {
  background: var(--spd-p-primary);
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.qs-btn-info {
  background: color-mix(in srgb, var(--spd-p-success-text) 10%, transparent);
  color: var(--spd-p-primary-hover);
  border-color: color-mix(in srgb, var(--spd-p-success-text) 20%, transparent);
}

.qs-btn-info:hover:not(:disabled) {
  background: var(--spd-p-primary);
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.qs-btn-ghost {
  width: 32px; min-height: 32px; padding: 0; justify-content: center;
  background: color-mix(in srgb, var(--spd-p-bg) 18%, transparent);
  color: var(--spd-p-bg);
  border-color: color-mix(in srgb, var(--spd-p-bg) 30%, transparent);
}

.qs-btn-ghost:hover { background: color-mix(in srgb, var(--spd-p-bg) 30%, transparent); }

</style>

<style scoped>
/* ============================================================
   Dialog content layer
   ------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部操作条 / 滚动区）已统一由
   frontend/src/components/common/BaseModal.vue 提供；
   表单控件 / 列表 / 两段式布局 / 必填星号的规格全部来自
   全局 styles/components/spd-modal-template.css。
   本文件只描述本弹窗**特有**的补充样式。
   ============================================================ */
/* ---------- 表单区补充 ---------- */
/* el-input-number 撑满字段宽度（否则 Element 默认只有 150px） */
.spd-modal-form-grid :deep(.el-input-number) {
  width: 100%;
}

/* ---------- 库房下拉项：库房名 + 科室 两列 ---------- */
.qs-warehouse-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-width: 0;
}

.qs-warehouse-option__name {
  color: var(--spd-p-text);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.qs-warehouse-option__dept {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  white-space: nowrap;
}

/* 已选库房提示 */
.qs-warehouse-hint {
  display: flex;
  align-items: center;
  gap: 4px;
  color: var(--spd-p-primary-hover);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

/* ---------- 目录筛选栏 ----------
   弹窗内的标准筛选栏：与页面级筛选栏同一套规格（白底 + 12px 圆角），
   但去掉外层多余留白，让它与下方表格贴得更紧。 */
.qs-catalog-filter {
  margin-bottom: 12px;
}

/* ---------- 定数包目录表 ---------- */
.qs-catalog-table {
  min-width: 720px;
}

/* 已选中行：左侧 3px 主色竖条 + 主色浅底 */
.qs-catalog-row {
  cursor: pointer;
  transition: background 0.15s;
}

.qs-catalog-row.selected td {
  background: color-mix(in srgb, var(--spd-p-primary) 8%, var(--spd-p-bg));
}

.qs-catalog-row.selected td:first-child {
  border-left: 3px solid var(--spd-p-primary);
}

/* ---------- 分页 ---------- */
.qs-catalog-pagination {
  padding-top: 10px;
}
</style>
