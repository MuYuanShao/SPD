<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Box, CheckSquare, Save, Search, Square, Warehouse } from '@lucide/vue'
import SectionTitle from '../common/SectionTitle.vue'
import type {
  CampusOption,
  WarehouseDepartmentOption,
  WarehousePayload,
  WarehouseProductOption
} from '../../api/masterData'

const props = defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: WarehousePayload
  campusOptions: CampusOption[]
  departmentOptions: WarehouseDepartmentOption[]
  productOptions: WarehouseProductOption[]
  productsLoading: boolean
  saving: boolean
}>()

const WAREHOUSE_TYPES = ['一级库', '二级库', '三级库'] as const
const BINDING_LIMIT = 500
const title = computed(() => props.mode === 'create' ? '新增库房' : '编辑库房')
const warehouseToggles = [
  { key: 'status', label: '库房状态', options: [
    { value: 1, label: '启用', select: () => { props.form.status = 1 } },
    { value: 0, label: '停用', select: () => { props.form.status = 0 } }
  ] },
  { key: 'participateStats', label: '是否参与统计', options: [
    { value: true, label: '参与', select: () => { props.form.participateStats = true } },
    { value: false, label: '不参与', select: () => { props.form.participateStats = false } }
  ] },
  { key: 'receivingEnabled', label: '允许收货', options: [
    { value: true, label: '允许', select: () => { props.form.receivingEnabled = true } },
    { value: false, label: '不允许', select: () => { props.form.receivingEnabled = false } }
  ] }
] as const

const productKeyword = ref('')
const productPage = ref(1)
const productPageSize = ref(10)
const deptResultsOpen = ref(false)

const filteredDepartments = computed(() => {
  if (!props.form.campusName) return []
  const keyword = String(props.form.deptName ?? '').trim().toLowerCase()
  return props.departmentOptions.filter(dept => dept.campusName === props.form.campusName &&
    (dept.deptName.toLowerCase().includes(keyword) || dept.deptCode.toLowerCase().includes(keyword)))
})

const filteredProducts = computed(() => {
  const keyword = productKeyword.value.trim().toLowerCase()
  if (!keyword) return props.productOptions
  return props.productOptions.filter((product) =>
    [product.productCode, product.productName, product.specModel]
      .some((value) => String(value ?? '').toLowerCase().includes(keyword))
  )
})

const visibleProducts = computed(() => {
  const start = (productPage.value - 1) * productPageSize.value
  return filteredProducts.value.slice(start, start + productPageSize.value)
})

watch([productKeyword, productPageSize], () => { productPage.value = 1 })

watch(() => props.open, (open) => {
  if (open) {
    productKeyword.value = ''
    productPage.value = 1
    productPageSize.value = 10
    deptResultsOpen.value = false
  }
})

function searchDepartments() {
  deptResultsOpen.value = Boolean(props.form.campusName)
}

function changeCampus() {
  props.form.deptCode = ''
  props.form.deptName = ''
  deptResultsOpen.value = false
}

function handleDepartmentInput() {
  props.form.deptCode = ''
  searchDepartments()
}

function pickDepartment(dept: { deptCode: string; deptName: string }) {
  props.form.deptCode = dept.deptCode
  props.form.deptName = dept.deptName
  deptResultsOpen.value = false
}

function toggleAllFiltered() {
  if (props.saving || props.productsLoading || allSelectionDisabled.value) return
  const filteredCodes = filteredProducts.value.map((product) => product.productCode)
  const selected = new Set(props.form.productCodes)
  const allSelected = filteredCodes.length > 0 && filteredCodes.every((code) => selected.has(code))
  filteredCodes.forEach((code) => {
    if (allSelected) selected.delete(code)
    else if (selected.size < BINDING_LIMIT) selected.add(code)
  })
  props.form.productCodes = [...selected]
}

const isAllFilteredSelected = computed(() => {
  const codes = filteredProducts.value.map((p) => p.productCode)
  if (!codes.length) return false
  const selected = new Set(props.form.productCodes)
  return codes.every((code) => selected.has(code))
})
const someFilteredSelected = computed(() => !isAllFilteredSelected.value
  && filteredProducts.value.some(product => isProductSelected(product.productCode)))
const atBindingLimit = computed(() => props.form.productCodes.length >= BINDING_LIMIT)
const allSelectionDisabled = computed(() => !filteredProducts.value.length || (atBindingLimit.value && !isAllFilteredSelected.value))
const requiresDepartment = computed(() => ['二级库', '三级库', '科室库'].some(type => props.form.warehouseType.includes(type)))

function isProductSelected(code: string): boolean {
  return props.form.productCodes.includes(code)
}

function toggleProduct(code: string) {
  if (props.saving || props.productsLoading) return
  if (isProductSelected(code)) {
    props.form.productCodes = props.form.productCodes.filter((c) => c !== code)
  } else if (!atBindingLimit.value) {
    props.form.productCodes = [...props.form.productCodes, code]
  }
}

const emit = defineEmits<{
  close: []
  save: []
}>()

function updateVisibility(open: boolean) {
  if (!open && !props.saving) emit('close')
}

function submit() {
  if (!props.saving && !props.productsLoading) emit('save')
}
</script>

<template>
  <el-dialog :model-value="open" :title="title" append-to-body align-center
    class="warehouse-editor" width="min(1080px, calc(100vw - 32px))"
    :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving"
    @update:model-value="updateVisibility">
    <template #header="{ titleId }">
      <div class="warehouse-editor-heading">
        <span><Warehouse :size="14" /> 库房 / 货位管理</span>
        <h3 :id="titleId">{{ title }}</h3>
        <p>库房参与库存扣减、收货与统计口径，编码保存后不可修改。</p>
      </div>
    </template>
    <form id="warehouse-editor-form" @submit.prevent="submit">
      <fieldset class="warehouse-editor-fields" :disabled="saving">
        <section class="warehouse-editor-section" aria-label="基本信息">
          <SectionTitle title="基本信息" :level="4"><template #icon><Warehouse :size="16" /></template></SectionTitle>
        <div class="warehouse-dialog-form-grid">
          <label class="field-cell">
            <span>库房编码 <em>*</em></span>
            <input v-model.trim="form.warehouseCode" :readonly="mode === 'edit'" placeholder="如 ZX-01" required />
            <small>保存后不可修改</small>
          </label>
          <label class="field-cell">
            <span>库房名称 <em>*</em></span>
            <input v-model.trim="form.warehouseName" placeholder="如 中心库房" required />
          </label>
          <label class="field-cell">
            <span>库房类型 <em>*</em></span>
            <select v-model.trim="form.warehouseType" required>
              <option value="">请选择库房类型</option>
              <option v-for="type in WAREHOUSE_TYPES" :key="type" :value="type">{{ type }}</option>
            </select>
          </label>
          <label class="field-cell">
            <span>所属院区 <em>*</em></span>
            <select v-model.trim="form.campusName" required @change="changeCampus">
              <option value="">请选择院区</option>
              <option v-for="campus in campusOptions" :key="campus.code" :value="campus.name">
                {{ campus.name }}
              </option>
            </select>
          </label>
          <label class="field-cell warehouse-dept-field">
            <span>关联科室 <em v-if="requiresDepartment">*</em></span>
            <div class="dept-search">
              <div class="dept-search-input">
                <input
                  v-model.trim="form.deptName"
                  :placeholder="form.campusName ? '输入科室名称或编码' : '请先选择所属院区'"
                  :disabled="!form.campusName"
                  :required="requiresDepartment"
                  @keydown.enter.prevent="searchDepartments"
                  @input="handleDepartmentInput"
                  @focus="searchDepartments"
                />
                <SpdButton label="" tone="primary" icon-only aria-label="搜索科室"
                  :disabled="!form.campusName" @click="searchDepartments">
          <template #icon><Search :size="16" /></template>
        </SpdButton>
              </div>
              <div v-if="deptResultsOpen" class="dept-results">
                <button
                  v-for="dept in filteredDepartments"
                  :key="dept.deptCode"
                  type="button"
                  class="dept-result-option"
                  :class="{ active: form.deptName === dept.deptName }"
                  @click="pickDepartment(dept)"
                >
                  <span>{{ dept.deptName }}</span>
                  <small>{{ dept.deptCode }}</small>
                </button>
                <p v-if="!filteredDepartments.length" class="dept-results-empty">未找到匹配科室</p>
              </div>
            </div>
          </label>
          <div v-for="toggle in warehouseToggles" :key="toggle.key" class="field-cell">
            <span :id="'warehouse-' + toggle.key">{{ toggle.label }}</span>
            <div class="warehouse-editor-toggle" role="radiogroup" :aria-labelledby="'warehouse-' + toggle.key">
              <label v-for="option in toggle.options" :key="String(option.value)">
                <input type="radio" :name="'warehouse-' + toggle.key" :checked="form[toggle.key] === option.value"
                  @change="option.select()" />
                <span>{{ option.label }}</span>
              </label>
            </div>
          </div>
          <label class="field-cell">
            <span>统计分类</span>
            <input v-model.trim="form.statsCategories" placeholder="耗材、试剂、高值" />
            <small>用逗号分隔，用于报表口径</small>
          </label>
        </div>

        </section>
        <section class="warehouse-editor-section warehouse-product-picker" aria-label="商品绑定">
          <SectionTitle title="商品绑定" :level="4"><template #icon><Box :size="16" /></template></SectionTitle>
          <div class="warehouse-product-toolbar">
            <div class="warehouse-product-toolbar-text">
              <span>选择该库房允许管理的商品，可按编码、名称或规格搜索</span>
            </div>
            <div class="warehouse-product-toolbar-right">
              <span class="warehouse-product-counter" aria-live="polite">
                已选 <b>{{ form.productCodes.length }}</b> / {{ BINDING_LIMIT }} 项
              </span>
            </div>
          </div>

          <div class="warehouse-product-controls">
            <label class="warehouse-product-search">
              <input v-model.trim="productKeyword" type="search" aria-label="搜索绑定商品" placeholder="搜索商品编码、名称或规格" />
            </label>
            <SpdButton tone="primary" variant="ghost" :disabled="productsLoading || allSelectionDisabled"
              @click="toggleAllFiltered">
          <template #icon><component :is="isAllFilteredSelected ? CheckSquare : Square" :size="16" /></template>
          {{ isAllFilteredSelected ? '取消当前结果' : '全选当前结果' }}
        </SpdButton>
          </div>

          <div class="warehouse-product-options-wrap">
            <table class="warehouse-product-table" aria-label="绑定商品">
              <thead>
                <tr>
                  <th class="col-check" scope="col">
                    <input type="checkbox" aria-label="切换当前搜索结果全选" :checked="isAllFilteredSelected"
                      :indeterminate.prop="someFilteredSelected" :disabled="productsLoading || allSelectionDisabled" @change="toggleAllFiltered" />
                  </th>
                  <th>商品编码</th>
                  <th>商品名称</th>
                  <th>规格型号</th>
                  <th class="col-unit">单位</th>
                  <th class="col-qty">可选数量</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="product in visibleProducts"
                  :key="product.productCode"
                  class="warehouse-product-row"
                  :class="{ selected: isProductSelected(product.productCode) }"
                  @click="toggleProduct(product.productCode)"
                >
                  <td class="col-check">
                    <input type="checkbox" :aria-label="'选择商品 ' + product.productCode" :checked="isProductSelected(product.productCode)"
                      :disabled="productsLoading || (atBindingLimit && !isProductSelected(product.productCode))"
                      @click.stop @change="toggleProduct(product.productCode)" />
                  </td>
                  <td><span class="product-code">{{ product.productCode }}</span></td>
                  <td><span class="product-name">{{ product.productName }}</span></td>
                  <td><span class="product-spec">{{ product.specModel || '-' }}</span></td>
                  <td class="col-unit"><span class="product-unit">{{ product.unit || '-' }}</span></td>
                  <td class="col-qty">
                    <span
                      v-if="product.selectable != null"
                      class="product-qty-badge"
                      :class="{ zero: product.selectable === 0 }"
                    >
                      {{ product.selectable }}
                    </span>
                    <span v-else class="product-qty-none">—</span>
                  </td>
                </tr>
              </tbody>
            </table>
            <p v-if="productsLoading" class="warehouse-product-empty" role="status">正在加载可用商品…</p>
          </div>
          <el-pagination v-if="!productsLoading && filteredProducts.length" class="warehouse-product-pagination"
            v-model:current-page="productPage" v-model:page-size="productPageSize"
            :page-sizes="[10, 20, 50]" :total="filteredProducts.length"
            layout="total, sizes, prev, pager, next" :pager-count="5" small />
          <p v-if="atBindingLimit" class="warehouse-product-hint" role="status">已达到 {{ BINDING_LIMIT }} 项上限。取消已选商品后可继续选择。</p>
          <p v-else class="warehouse-product-hint">商品绑定可后续编辑，单个库房最多绑定 {{ BINDING_LIMIT }} 项。</p>
        </section>

      </fieldset>
    </form>
    <template #footer>
      <SpdButton label="取消" tone="neutral" :disabled="saving" @click="emit('close')" />
      <SpdButton tone="success" type="submit" form="warehouse-editor-form" :loading="saving" :disabled="productsLoading">
        <template #icon><Save :size="16" /></template>
        {{ saving ? '保存中…' : '保存' }}
      </SpdButton>
    </template>
  </el-dialog>
</template>

<style scoped>
:global(.el-dialog.warehouse-editor) {
  width: var(--el-dialog-width) !important;
  max-width: calc(100vw - 32px) !important;
  max-height: 92dvh !important;
}
:global(.warehouse-editor .el-dialog__header) { padding: 0 !important; }
:global(.warehouse-editor .el-dialog__body) { min-height: 0; overflow: auto; padding: 14px 18px !important; }
:global(.warehouse-editor .el-dialog__footer) {
  display: flex; flex-shrink: 0; justify-content: flex-end; gap: 10px;
  padding: 12px 18px !important; border-top: 1px solid var(--spd-p-border-subtle);
}
:global(.warehouse-editor .el-dialog__footer .spd-btn) { min-width: 92px; }
.warehouse-editor-heading { padding: 14px 64px 14px 18px; }
.warehouse-editor-heading > span { display: inline-flex; align-items: center; gap: 5px; color: var(--spd-p-primary-strong); font-weight: 600; }
.warehouse-editor-heading h3 { margin: 5px 0; }
.warehouse-editor-heading p { margin: 0; }
.warehouse-editor-fields { margin: 0; padding: 0; border: 0; min-width: 0; }
.warehouse-editor-section { min-width: 0; padding: 12px 14px; border: 1px solid var(--spd-p-primary-border); border-radius: 9px; }
.warehouse-editor-section + .warehouse-editor-section { margin-top: 12px; }
.warehouse-editor-section :deep(.section-title) { display: flex; gap: 8px; align-items: center; padding-bottom: 10px; margin-bottom: 12px; border-bottom: 1px solid var(--spd-p-border-subtle); }
.warehouse-editor-section :deep(.section-title h4) { margin: 0; font-size: var(--spd-font-size-base); }
.warehouse-editor-section :deep(.section-title svg) { color: var(--spd-p-primary); }
.warehouse-dialog-form-grid { display: grid; grid-template-columns: repeat(3,minmax(0,1fr)); gap: 12px 16px; }
.field-cell { display: grid; min-width: 0; align-content: start; gap: 4px; font-weight: 600; }
.field-cell em { color: var(--spd-p-danger-strong); font-style: normal; }
.field-cell small { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); font-weight: 400; }
.warehouse-dialog-form-grid input:not([type='radio']), .warehouse-dialog-form-grid select, .warehouse-product-search input { width: 100%; min-width: 0; }
.dept-search { position: relative; }
.dept-search-input { display: flex; gap: 4px; }
.dept-search-input input { flex: 1; }
.dept-results {
  position: absolute; z-index: 5; inset: 100% 0 auto; max-height: 180px; overflow: auto; padding: 4px;
  border: 1px solid var(--spd-p-border); border-radius: 6px; background: var(--spd-p-bg); box-shadow: var(--spd-p-shadow-3);
}
.dept-result-option { display: flex; justify-content: space-between; gap: 8px; width: 100%; padding: 6px 8px; color: inherit; background: transparent; border: 0; font: inherit; cursor: pointer; }
.dept-result-option:hover { background: var(--spd-p-primary-bg); }
.warehouse-editor-toggle { display: flex; justify-self: start; border: 1px solid var(--spd-p-border); border-radius: 4px; }
.warehouse-editor-toggle label { position: relative; cursor: pointer; }
.warehouse-editor-toggle label + label { border-inline-start: 1px solid var(--spd-p-border); }
.warehouse-editor-toggle input { position: absolute; margin: 0; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: inherit; }
.warehouse-editor-toggle span { display: grid; place-items: center; min-width: 64px; min-height: 32px; padding: 0 8px; font-weight: 400; }
.warehouse-editor-toggle input:checked + span { background: var(--spd-p-primary); color: var(--spd-p-text-on-primary); font-weight: 600; }
.warehouse-editor-toggle input:focus-visible + span { outline: 2px solid var(--spd-p-primary); outline-offset: 2px; }
.warehouse-product-toolbar, .warehouse-product-controls { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-bottom: 10px; }
.warehouse-product-toolbar { justify-content: space-between; }
.warehouse-product-toolbar-text, .warehouse-product-hint, .warehouse-product-empty { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); }
.warehouse-product-search { flex: 1; min-width: min(200px, 100%); }
.warehouse-product-counter { padding: 3px 10px; border: 1px solid var(--spd-p-primary-border); border-radius: 999px; background: var(--spd-p-primary-bg); color: var(--spd-p-primary-strong); white-space: nowrap; font-size: var(--spd-font-size-sm); }
.warehouse-product-options-wrap { max-height: 252px; overflow: auto; border: 1px solid var(--spd-p-border-subtle); border-radius: 8px; }
.warehouse-product-table { width: 100%; min-width: 620px; border-collapse: separate; border-spacing: 0; }
.warehouse-product-table :is(th, td) { height: 44px; padding: 5px 10px; text-align: left; border-bottom: 1px solid var(--spd-p-border-subtle); }
.warehouse-product-table th { position: sticky; z-index: 1; top: 0; background: var(--spd-p-bg-muted); color: var(--spd-p-text-secondary); }
.warehouse-product-table .col-check { width: 60px; text-align: center; }
.warehouse-product-table :is(.col-unit, .col-qty) { width: 92px; text-align: center; }
.warehouse-product-table tbody tr { cursor: pointer; }
.warehouse-product-table tbody tr:hover { background: color-mix(in srgb, var(--spd-p-primary) 5%, var(--spd-p-bg)); }
.warehouse-product-table tbody tr.selected { background: color-mix(in srgb, var(--spd-p-primary) 9%, var(--spd-p-bg)); }
.warehouse-product-table input { width: 16px; height: 16px; margin: 0; accent-color: var(--spd-p-primary); vertical-align: middle; }
.product-code, .product-qty-none { color: var(--spd-p-text-muted); font-variant-numeric: tabular-nums; }
.product-qty-badge { padding: 2px 7px; border-radius: 4px; background: var(--spd-p-primary-bg); color: var(--spd-p-primary-strong); font-variant-numeric: tabular-nums; }
.warehouse-product-pagination { margin-top: 8px; flex-wrap: wrap; }
.warehouse-product-hint { margin: 8px 0 0; }
.warehouse-product-empty { margin: 0; padding: 10px; }
@media (max-width: 1100px) { .warehouse-dialog-form-grid { grid-template-columns: repeat(2,minmax(0,1fr)); } }
@media (max-width: 700px) { .warehouse-dialog-form-grid { grid-template-columns: minmax(0,1fr); } }
</style>
