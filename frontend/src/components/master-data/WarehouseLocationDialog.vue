<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Save, Search, Trash2 } from '@lucide/vue'
import BaseModal from '../common/BaseModal.vue'
import type {
  WarehouseLocation,
  WarehouseLocationPayload,
  WarehouseProductOption
} from '../../api/masterData'

const props = defineProps<{
  open: boolean
  warehouse: Record<string, unknown> | null
  rows: WarehouseLocation[]
  form: WarehouseLocationPayload
  editingId: number | null
  loading: boolean
  saving: boolean
  productOptions: WarehouseProductOption[]
}>()

const LOCATION_TYPES = ['整件货位', '散货货位', '试剂货位', '待上架'] as const

const productResultsOpen = ref(false)
const locationKeyword = ref('')
const locationTypeFilter = ref('')
const locationCodeInputRef = ref<HTMLInputElement | null>(null)
const formSectionRef = ref<HTMLElement | null>(null)
let createFocusTimer: ReturnType<typeof setTimeout> | undefined

const locationTypeOptions = computed(() => {
  const current = String(props.form.locationType ?? '').trim()
  if (current && !LOCATION_TYPES.includes(current as (typeof LOCATION_TYPES)[number])) {
    return [...LOCATION_TYPES, current]
  }
  return LOCATION_TYPES
})

const filteredProducts = computed(() => {
  const keyword = String(props.form.productCode ?? '').trim().toLowerCase()
  if (!keyword) return props.productOptions.slice(0, 50)
  return props.productOptions
    .filter((product) =>
      [product.productCode, product.productName, product.specModel]
        .some((value) => String(value ?? '').toLowerCase().includes(keyword))
    )
    .slice(0, 50)
})

/** 货位明细的本地筛选：编码 / 商品编码 / 商品名称 + 货位类型 */
const filteredRows = computed(() => {
  const keyword = locationKeyword.value.trim().toLowerCase()
  const type = locationTypeFilter.value
  return props.rows.filter((row) => {
    if (type && row.locationType !== type) return false
    if (!keyword) return true
    return [row.locationCode, row.productCode, row.productName]
      .some((value) => String(value ?? '').toLowerCase().includes(keyword))
  })
})

watch(() => props.open, (open) => {
  if (open) {
    productResultsOpen.value = false
  } else {
    locationKeyword.value = ''
    locationTypeFilter.value = ''
  }
})

watch(() => props.editingId, (editingId, prevEditingId) => {
  if (editingId == null && prevEditingId != null) {
    focusLocationCode()
  }
})

function focusLocationCode() {
  if (createFocusTimer) clearTimeout(createFocusTimer)
  createFocusTimer = setTimeout(async () => {
    formSectionRef.value?.scrollIntoView({ block: 'nearest' })
    await nextTick()
    locationCodeInputRef.value?.focus()
    locationCodeInputRef.value?.select()
  }, 60)
}

function searchProducts() {
  productResultsOpen.value = true
}

function pickProduct(product: WarehouseProductOption) {
  props.form.productCode = product.productCode
  productResultsOpen.value = false
}

const emit = defineEmits<{
  close: []
  refresh: []
  create: []
  edit: [row: WarehouseLocation]
  save: []
  remove: [row: WarehouseLocation]
}>()
</script>

<template>
  <BaseModal
    :open="open"
    size="xl"
    title="维护货位"
    :subtitle="warehouse?.name ? `库房 / 货位管理 · ${warehouse.name}（${warehouse.code || '-'}）` : '库房 / 货位管理'"
    body-flex
    body-max-height="min(88vh, calc(100vh - 195px))"
    @close="emit('close')"
  >
    <template #status>
      <span v-if="editingId != null" class="location-editing-tag">正在编辑</span>
    </template>
    <template #body>
      <div class="spd-modal-split">
        <!-- 表单在上 -->
        <div
          ref="formSectionRef"
          class="spd-modal-split__form warehouse-location-form-section"
          :class="{ 'is-product-search-open': productResultsOpen }"
        >
          <div class="warehouse-location-form-head">
            <div class="warehouse-location-form-head__text">
              <h4>{{ editingId != null ? '编辑货位' : '新增货位' }}</h4>
              <small>带 * 为必填项；固定商品可留空搜索医院目录</small>
            </div>
          </div>
          <div class="spd-modal-form-grid warehouse-location-form-grid">
            <label>
              <span>货位编码 <i class="required-mark" aria-hidden="true">*</i></span>
              <input ref="locationCodeInputRef" v-model.trim="form.locationCode" placeholder="如：A-01-01-01" required />
            </label>
            <label>
              <span>货位类型 <i class="required-mark" aria-hidden="true">*</i></span>
              <el-select
                v-model.trim="form.locationType"
                class="warehouse-location-select"
                placeholder="请选择货位类型"
                clearable
                popper-class="spd-select-popper spd-location-select-popper"
              >
                <el-option v-for="type in locationTypeOptions" :key="type" :label="type" :value="type" />
              </el-select>
            </label>
            <label>
              <span>容量上限</span>
              <input v-model="form.capacityLimit" type="number" min="0" step="0.0001" placeholder="可选" />
            </label>
            <label class="location-product-field warehouse-location-product">
              <span>固定商品编码</span>
              <div class="product-search">
                <div class="product-search-input">
                  <input
                    v-model.trim="form.productCode"
                    placeholder="输入编码，回车或点击放大镜搜索医院目录"
                    @keyup.enter="searchProducts"
                    @input="searchProducts"
                    @focus="searchProducts"
                  />
                  <SpdButton label="" tone="primary" aria-label="搜索固定商品" @click="searchProducts">
                    <template #icon><Search :size="16" /></template>
                  </SpdButton>
                </div>
                <div v-if="productResultsOpen" class="product-results">
                  <button
                    v-for="product in filteredProducts"
                    :key="product.productCode"
                    type="button"
                    class="product-result-option"
                    :class="{ active: form.productCode === product.productCode }"
                    @click="pickProduct(product)"
                  >
                    <span class="product-code">{{ product.productCode }}</span>
                    <span class="product-name">{{ product.productName }}</span>
                    <span class="product-spec">{{ product.specModel || '-' }}</span>
                  </button>
                  <p v-if="!filteredProducts.length" class="product-results-empty">医院目录中未找到匹配商品</p>
                </div>
              </div>
            </label>
            <label>
              <span>状态</span>
              <el-select
                v-model.number="form.status"
                class="warehouse-location-select"
                popper-class="spd-select-popper spd-location-select-popper"
              >
                <el-option label="启用" :value="1" />
                <el-option label="停用" :value="0" />
              </el-select>
            </label>
          </div>
        </div>

        <!-- 列表在下 -->
        <div class="spd-modal-split__table">
          <div class="warehouse-location-list-head">
            <h4>货位列表</h4>
            <small v-if="!loading && rows.length">共 {{ filteredRows.length }} 个货位</small>
          </div>
          <div class="spd-modal-filter-grid warehouse-location-filter">
            <label>
              <span>货位筛选</span>
              <input v-model.trim="locationKeyword" type="search" placeholder="搜索货位编码 / 商品编码 / 商品名称" aria-label="筛选货位" />
            </label>
            <label>
              <span>货位类型</span>
              <el-select v-model="locationTypeFilter" class="warehouse-location-select" aria-label="按货位类型筛选" placeholder="全部类型" clearable popper-class="spd-select-popper spd-location-select-popper">
                <el-option v-for="type in LOCATION_TYPES" :key="type" :label="type" :value="type" />
              </el-select>
            </label>
          </div>
          <table class="spd-modal-table warehouse-location-table">
            <colgroup>
              <col class="wl-col-index" /><col class="wl-col-code" /><col class="wl-col-type" /><col class="wl-col-num" />
              <col class="wl-col-product-code" /><col class="wl-col-product-name" /><col class="wl-col-status" />
              <col class="wl-col-time" /><col class="wl-col-time" /><col class="wl-col-actions" />
            </colgroup>
            <thead>
              <tr>
                <th class="col-index">序号</th>
                <th>货位编码</th>
                <th>货位类型</th>
                <th class="col-num">容量上限</th>
                <th>固定商品编码</th>
                <th>商品名称</th>
                <th>状态</th>
                <th>创建时间</th>
                <th>修改时间</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading">
                <td colspan="10" class="approval-empty">正在加载...</td>
              </tr>
              <tr v-else-if="!rows.length">
                <td colspan="10" class="approval-empty">暂无货位，请先新增</td>
              </tr>
              <tr v-else-if="!filteredRows.length">
                <td colspan="10" class="approval-empty">没有符合筛选条件的货位</td>
              </tr>
              <template v-else>
                <tr v-for="(row, index) in filteredRows" :key="row.locationId">
                  <td class="col-index">{{ index + 1 }}</td>
                  <td>{{ row.locationCode }}</td>
                  <td>
                    <span class="type-chip" :class="`type-${row.locationType}`">
                      {{ row.locationType || '-' }}
                    </span>
                  </td>
                  <td class="col-num">{{ row.capacityLimit ?? '-' }}</td>
                  <td>{{ row.productCode || '-' }}</td>
                  <td>{{ row.productName || '-' }}</td>
                  <td>
                    <SpdStatusChip
                      :tone="row.status !== 1 ? 'warning' : 'success'"
                      :label="row.statusLabel"
                    />
                  </td>
                  <td class="md-audit-time">{{ row.createTime || '-' }}</td>
                  <td class="md-audit-time">{{ row.updateTime || '-' }}</td>
                  <td class="col-actions warehouse-action-cell">
                    <div class="warehouse-action-inner">
                      <SpdButton label="编辑" type="button" @click="emit('edit', row)" />
                      <SpdButton label="删除" type="button" @click="emit('remove', row)">
                        <template #icon><Trash2 :size="14" /></template>
                      </SpdButton>
                    </div>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>
      </div>
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" @click="emit('close')" />
      <SpdButton tone="primary" :disabled="saving" @click="emit('save')">
        <template #icon><Save :size="16" /></template>
        {{ saving ? '保存中' : '保存货位' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ============================================================
   本文件只描述**内容层**的补充样式。
   表单控件 / 列表 / 两段式布局 / 必填星号的规格
   全部来自全局 styles/components/spd-modal-template.css
   （.spd-modal-form / .spd-modal-table / .spd-modal-split），
   弹窗外壳来自 components/common/BaseModal.vue。
   ============================================================ */

/* ---------- 列表筛选行 ---------- */
.warehouse-location-filter {
  padding-bottom: 12px;
}

/* ---------- 编辑态标记（标题栏 status 槽） ---------- */
.location-editing-tag {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-text);
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
}

/* ---------- 商品检索下拉项：编码 / 名称 / 规格 三列 ---------- */
.location-product-field {
  position: relative;
}

.product-search {
  position: relative;
  display: grid;
  gap: 4px;
}

.product-search-input {
  display: flex;
  align-items: center;
  gap: 6px;
}

.product-search-input input {
  flex: 1;
  min-width: 0;
}

.product-results {
  position: absolute;
  top: calc(100% + 4px);
  left: 0;
  right: 0;
  /* 与 el-select 等全局浮层同级：盖住弹窗遮罩与下方列表区，不被遮盖 */
  z-index: var(--spd-popper-z, 100200) !important;
  max-height: 240px;
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-3);
}

.product-result-option {
  display: grid;
  grid-template-columns: minmax(110px, 0.8fr) minmax(150px, 1.2fr) minmax(110px, 1fr);
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 12px;
  border: none;
  border-bottom: 1px solid var(--spd-p-bg-muted);
  background: var(--spd-p-bg);
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.product-result-option:hover,
.product-result-option.active {
  background: var(--spd-p-primary-bg);
}

.product-result-option .product-code {
  color: var(--spd-p-primary);
  font-weight: 700;
}

.product-result-option .product-name {
  color: var(--spd-p-text);
}

.product-result-option .product-spec {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.product-results-empty {
  margin: 0;
  padding: 12px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base);
  text-align: center;
}

/* ---------- 表格补充列样式 ---------- */
.warehouse-location-table {
  min-width: 640px;
}

.warehouse-location-table .col-index {
  width: 56px;
  text-align: center;
}

.warehouse-location-table .col-num {
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  white-space: nowrap;
}

.warehouse-location-table .col-actions {
  width: 168px;
  min-width: 168px;
  text-align: left;
  white-space: normal;
}

.warehouse-location-table td.col-actions {
  overflow: visible;
}

.type-chip {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: 999px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  border: 1px solid transparent;
}

.type-chip.type-整件货位 {
  background: color-mix(in srgb, var(--spd-p-primary) 12%, transparent);
  color: var(--spd-p-primary-hover);
  border-color: color-mix(in srgb, var(--spd-p-primary) 30%, transparent);
}

.type-chip.type-散货货位 {
  background: color-mix(in srgb, var(--spd-p-warning) 12%, transparent);
  color: var(--spd-p-warning-text);
  border-color: color-mix(in srgb, var(--spd-p-warning) 30%, transparent);
}

.type-chip.type-试剂货位 {
  background: color-mix(in srgb, var(--spd-p-primary-strong) 12%, transparent);
  color: var(--spd-p-primary-strong);
  border-color: color-mix(in srgb, var(--spd-p-primary-strong) 30%, transparent);
}

/* ============================================================
   Row action buttons (in table)
   ============================================================
   td 保持默认的 table-cell 布局（不能改成 inline-flex）：
   内部用 flex 容器把按钮排成一行并垂直居中。 */
.warehouse-action-cell {
  display: table-cell;
  vertical-align: middle !important;
  text-align: left;
}

.warehouse-action-cell .warehouse-action-inner {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 8px;
  flex-wrap: wrap;
  min-height: 32px;
}

.warehouse-action-cell .spd-btn {
  flex: 0 0 auto;
  white-space: nowrap;
}

.spd-modal-split__form {
  border: 1px solid var(--spd-p-border);
  border-radius: 12px;
  background: var(--spd-p-bg);
  padding: 14px;
}

.spd-modal-split__table {
  border: 1px solid var(--spd-p-border);
  border-radius: 12px;
  background: var(--spd-p-bg);
  padding: 12px;
  overflow: auto;
}

.spd-modal-split__table .warehouse-location-filter {
  margin-bottom: 4px;
}

.warehouse-location-table th.col-actions,
.warehouse-location-table td.col-actions {
  text-align: left;
}

/* ===== 常用弹窗样式收口：分区卡片 + 工具栏 + 固定列宽表格 ===== */
.warehouse-location-form-head,
.warehouse-location-list-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--spd-p-border-subtle);
}
.warehouse-location-form-head h4,
.warehouse-location-list-head h4 {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  line-height: 1.4;
}
.warehouse-location-form-head h4::before,
.warehouse-location-list-head h4::before {
  content: '';
  width: 3px;
  height: 18px;
  border-radius: 3px;
  background: var(--spd-p-primary);
  flex: 0 0 auto;
}
.warehouse-location-form-head small,
.warehouse-location-list-head small {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: 1.5;
}
.warehouse-location-form-head {
  justify-content: space-between;
  align-items: center;
}
.warehouse-location-form-head__text {
  display: flex; align-items: baseline; gap: 10px; flex-wrap: wrap; min-width: 0;
}
.warehouse-location-form-head h4 { flex: 0 0 auto; }
.warehouse-location-form-grid {
  --spd-p-field-height-local: 44px;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px 18px;
}
.warehouse-location-form-grid > label > span,
.warehouse-location-filter > label > span { font-size: var(--spd-font-size-base); font-weight: 600; }
.warehouse-location-form-grid input:not([type='checkbox']):not([type='radio']):not([type='hidden']),
.warehouse-location-filter input:not([type='checkbox']):not([type='radio']):not([type='hidden']) {
  height: 44px; min-height: 44px; max-height: 44px; padding: 0 12px; border-radius: 8px;
}
.warehouse-location-form-grid :deep(.el-select),
.warehouse-location-filter :deep(.el-select) { width: 100%; height: 44px; }
.warehouse-location-form-grid :deep(.el-select__wrapper),
.warehouse-location-filter :deep(.el-select__wrapper) {
  height: 44px; min-height: 44px; max-height: 44px; padding: 0 12px; border-radius: 8px;
}
.warehouse-location-form-grid :deep(.el-select__selected-item),
.warehouse-location-filter :deep(.el-select__selected-item) { font-size: var(--spd-font-size-base); line-height: 44px; }
.warehouse-location-product { grid-column: span 2; }
.product-search-input { min-height: 44px; height: 44px; border-radius: 8px; }
.product-search-input .spd-btn { height: 40px; min-height: 40px; }
.product-result-option { min-height: 48px; padding: 10px 14px; }
.spd-modal-split__form {
  padding: 16px 18px 18px;
  box-shadow: 0 1px 2px color-mix(in srgb, var(--spd-p-text) 4%, transparent);
}
.spd-modal-split__table {
  padding: 16px 18px 18px;
  box-shadow: 0 1px 2px color-mix(in srgb, var(--spd-p-text) 4%, transparent);
}
.warehouse-location-filter {
  grid-template-columns: minmax(0, 1.6fr) minmax(200px, 1fr);
  gap: 12px 16px;
  margin-bottom: 14px;
  padding: 12px;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 10px;
  background: var(--spd-p-bg-subtle);
}
.warehouse-location-table {
  table-layout: fixed;
  min-width: 980px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  overflow: hidden;
}
.warehouse-location-table thead th {
  position: sticky;
  top: 0;
  z-index: 1;
  background: var(--spd-p-table-head-bg, #f5f7fa);
  color: var(--spd-p-text-strong);
  font-weight: 700;
  white-space: nowrap;
}
.warehouse-location-table tbody td {
  vertical-align: middle;
  overflow-wrap: anywhere;
}
.warehouse-location-table tbody tr:hover td { background: var(--spd-p-primary-bg); }
.wl-col-index { width: 52px; }
.wl-col-code { width: 124px; }
.wl-col-type { width: 104px; }
.wl-col-num { width: 92px; }
.wl-col-product-code { width: 132px; }
.wl-col-product-name { width: auto; }
.wl-col-status { width: 84px; }
.wl-col-time { width: 150px; }
.wl-col-actions { width: 168px; }
.warehouse-location-table .md-audit-time { white-space: nowrap; font-variant-numeric: tabular-nums; color: var(--spd-p-text-secondary); }
.product-search-input {
  min-height: var(--spd-p-field-height, 34px);
  padding-right: 2px;
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  background: var(--spd-p-bg);
}
.product-search-input:focus-within { border-color: var(--spd-p-primary); box-shadow: 0 0 0 3px var(--spd-p-primary-soft); }
.product-search-input input { border: 0 !important; box-shadow: none !important; background: transparent; height: 100%; }
.product-result-option { border-bottom-color: var(--spd-p-border-subtle); }
/* 固定商品下拉打开时：表单区不再裁剪浮层，并整体抬到下方列表区之上，
   避免下拉被列表区/弹窗内容遮盖（层级与全局 --spd-popper-z 同级） */
.warehouse-location-form-section.is-product-search-open {
  overflow: visible !important;
  position: relative;
  z-index: var(--spd-popper-z, 100200) !important;
}
.warehouse-location-form-section.is-product-search-open .location-product-field,
.warehouse-location-form-section.is-product-search-open .product-search {
  overflow: visible;
  z-index: var(--spd-popper-z, 100200) !important;
}
@media (max-width: 1100px) { .warehouse-location-form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 720px) { .warehouse-location-form-grid, .warehouse-location-filter { grid-template-columns: minmax(0, 1fr); } .warehouse-location-product { grid-column: auto; } }
:global(.spd-location-select-popper .el-select-dropdown__item) {
  min-height: 44px;
  height: auto;
  padding: 0 16px;
  display: flex;
  align-items: center;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-tight);
}
:global(.spd-location-select-popper .el-select-dropdown__list) { padding: 6px; }
:global(.spd-location-select-popper .el-select-dropdown__item.is-hovering),
:global(.spd-location-select-popper .el-select-dropdown__item:hover) { background: var(--spd-p-primary-bg); }
</style>
