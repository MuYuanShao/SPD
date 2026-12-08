<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Box, Building2, Check, CircleAlert, Save, Search } from '@lucide/vue'
import type { DepartmentWarehouseCatalogPayload, DepartmentWarehouseRelation } from '../../api/masterData'
import type { ClosureOptions } from '../../api/operationalClosure'
import SectionTitle from '../common/SectionTitle.vue'

type Product = ClosureOptions['products'][number]
const props = defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: DepartmentWarehouseCatalogPayload
  options: ClosureOptions
  warehouses: DepartmentWarehouseRelation[]
  loading: boolean
  warehousesLoading: boolean
  saving: boolean
  error: string
}>()
const emit = defineEmits<{
  close: []
  save: []
  changeDept: [deptName: string]
  changeWarehouse: [warehouseName: string]
  searchProducts: [keyword: string]
}>()

const deptKeyword = ref('')
const deptDropdownOpen = ref(false)
const productKeyword = ref('')
const previewKeyword = ref('')
const previewProducts = ref<Product[]>([])
const selectedProduct = ref<Product>()
const submitted = ref(false)
const formElement = ref<HTMLFormElement>()
const busy = computed(() => props.loading || props.warehousesLoading || props.saving)
const title = computed(() => props.mode === 'create' ? '新增可申领商品' : '编辑目录关系')
const department = computed(() => props.options.departments.find(dept => dept.deptName === props.form.deptName))
const departments = computed(() => {
  const keyword = deptKeyword.value.trim().toLowerCase()
  return props.options.departments.filter(dept =>
    dept.deptName.toLowerCase().includes(keyword) || dept.deptCode.toLowerCase().includes(keyword))
})
const products = computed(() => props.form.warehouseName ? props.options.products : previewProducts.value.filter(product =>
  [product.productCode, product.productName, product.specModel].some(value =>
    value?.toLowerCase().includes(previewKeyword.value))))
const missing = computed(() => ({
  dept: !props.form.deptName,
  warehouse: Boolean(props.form.deptName) && !props.form.warehouseName,
  product: !props.form.productCode
}))
const missingFields = computed(() => [
  missing.value.dept && '科室', missing.value.warehouse && '关联库房', missing.value.product && '商品'
].filter(Boolean))

watch(() => props.open, open => {
  if (!open) return
  deptKeyword.value = props.form.deptName
  deptDropdownOpen.value = false
  productKeyword.value = ''
  previewKeyword.value = ''
  previewProducts.value = props.form.warehouseName ? [] : props.options.products
  selectedProduct.value = props.options.products.find(product => product.productCode === props.form.productCode)
  submitted.value = false
})
watch(() => props.form.productCode, code => {
  if (!code) selectedProduct.value = undefined
})

function changeDepartment(name: string) {
  props.form.deptName = name
  deptKeyword.value = name
  deptDropdownOpen.value = false
  productKeyword.value = ''
  previewKeyword.value = ''
  emit('changeDept', name)
}

function onDeptInput() {
  if (props.form.deptName && deptKeyword.value !== props.form.deptName) {
    props.form.deptName = ''
    emit('changeDept', '')
  }
  deptDropdownOpen.value = true
}

function onDepartmentFocusOut(event: FocusEvent) {
  if (!(event.currentTarget as HTMLElement).contains(event.relatedTarget as Node | null)) deptDropdownOpen.value = false
}

function changeWarehouse() {
  productKeyword.value = ''
  previewKeyword.value = ''
  emit('changeWarehouse', props.form.warehouseName)
}

function searchProducts() {
  if (busy.value) return
  if (props.form.warehouseName) emit('searchProducts', productKeyword.value.trim())
  else previewKeyword.value = productKeyword.value.trim().toLowerCase()
}

function selectable(product: Product) {
  return Boolean(props.form.warehouseName) && product.selectable !== 0
}

function chooseProduct(product: Product) {
  if (busy.value || !selectable(product)) return
  selectedProduct.value = product
  props.form.productCode = product.productCode
}

function productStatus(product: Product) {
  if (!props.form.warehouseName) return '待选库房'
  if (!selectable(product)) return '未绑定库房'
  return product.maintained === 1 ? '已维护' : '可选'
}

function onVisibilityChange(open: boolean) {
  if (!open && !props.saving) emit('close')
}

async function submit() {
  if (busy.value) return
  submitted.value = true
  if (missingFields.value.length) {
    await nextTick()
    formElement.value?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus()
    return
  }
  emit('save')
}
</script>

<template>
  <el-dialog
    :model-value="open"
    :title="title"
    append-to-body
    class="dept-catalog-editor"
    modal-class="dept-catalog-editor-mask"
    width="min(1000px, calc(100vw - 32px))"
    align-center
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @update:model-value="onVisibilityChange"
  >
    <template #header="{ titleId }">
      <div class="dept-catalog-heading">
        <span class="dept-catalog-kicker"><Box :size="14" /> 科室库房目录</span>
        <h3 :id="titleId">{{ title }}</h3>
        <p>带 <em>*</em> 的字段为必填项，库房选项来自科室管理中已建立的「科室—库房」关联。</p>
      </div>
    </template>

    <form id="dept-catalog-form" ref="formElement" novalidate @submit.prevent="submit">
      <div v-if="(submitted && missingFields.length) || error" class="dept-catalog-alert" role="alert">
        <CircleAlert :size="16" />
        {{ error || `还有 ${missingFields.length} 项必填内容未完成：${missingFields.join('、')}` }}
      </div>
      <section class="dept-catalog-section" aria-label="申领范围">
        <SectionTitle title="申领范围" :level="4">
          <template #icon><Building2 :size="16" /></template>
        </SectionTitle>
        <div class="dept-catalog-scope">
          <div class="dept-catalog-field" @focusout="onDepartmentFocusOut">
            <label for="dept-catalog-department">科室 <em>*</em></label>
            <div class="dept-catalog-search" :class="{ 'has-error': submitted && missing.dept }">
              <input id="dept-catalog-department" v-model="deptKeyword" type="text" aria-label="搜索科室"
                placeholder="输入科室名称或编码" :disabled="saving" autocomplete="off" aria-required="true"
                :aria-invalid="submitted && missing.dept"
                :aria-describedby="submitted && missing.dept ? 'dept-catalog-dept-error dept-catalog-dept-hint' : 'dept-catalog-dept-hint'"
                @input="onDeptInput" @keydown.enter.prevent="deptDropdownOpen = true"
                @keydown.down.prevent="deptDropdownOpen = true">
              <Check v-if="department" :size="16" class="dept-catalog-selected-icon" aria-hidden="true" />
              <SpdButton icon-only variant="text" tone="primary" type="button" aria-label="查找科室"
                :disabled="saving" @click="deptDropdownOpen = true">
                <template #icon><Search :size="16" /></template>
              </SpdButton>
            </div>
            <ul v-if="deptDropdownOpen" class="dept-catalog-departments">
              <li v-for="dept in departments" :key="dept.deptCode">
                <button type="button" @click="changeDepartment(dept.deptName)">{{ dept.deptName }}（{{ dept.deptCode }}）</button>
              </li>
              <li v-if="!departments.length"><small>未找到匹配科室</small></li>
            </ul>
            <small v-if="submitted && missing.dept" id="dept-catalog-dept-error" class="dept-catalog-error">请选择科室</small>
            <small id="dept-catalog-dept-hint">
              <template v-if="department">已选：{{ department.deptName }}（{{ department.deptCode }}），{{ warehousesLoading ? '正在加载关联库房' : `已加载 ${warehouses.length} 个库房` }}</template>
              <template v-else>支持名称/编码搜索，选中科室后自动加载该科室已关联的库房</template>
            </small>
          </div>
          <div class="dept-catalog-field">
            <label for="dept-catalog-warehouse">关联库房 <em>*</em></label>
            <select id="dept-catalog-warehouse" v-model="form.warehouseName" aria-required="true" :disabled="!department || warehousesLoading || saving"
              :aria-invalid="submitted && missing.warehouse"
              :aria-describedby="submitted && missing.warehouse ? 'dept-catalog-warehouse-error dept-catalog-warehouse-hint' : 'dept-catalog-warehouse-hint'"
              @change="changeWarehouse">
              <option value="">{{ warehousesLoading ? '正在加载库房…' : department ? '请选择关联库房' : '请先选择科室' }}</option>
              <option v-for="warehouse in warehouses" :key="warehouse.code" :value="warehouse.name">{{ warehouse.name }}</option>
            </select>
            <small v-if="submitted && missing.warehouse" id="dept-catalog-warehouse-error" class="dept-catalog-error">请选择关联库房</small>
            <small id="dept-catalog-warehouse-hint">仅显示该科室在科室管理中已关联的库房</small>
          </div>
        </div>
      </section>

      <section class="dept-catalog-section" aria-label="目录商品">
        <SectionTitle title="目录商品" :level="4">
          <template #icon><Box :size="16" /></template>
        </SectionTitle>
        <div class="dept-catalog-product-toolbar">
          <div class="dept-catalog-search">
            <input v-model="productKeyword" type="search" aria-label="搜索商品" :disabled="saving"
              placeholder="输入商品编码 / 名称 / 规格搜索" @keydown.enter.prevent="searchProducts" />
            <SpdButton icon-only variant="text" tone="primary" type="button" aria-label="查找商品" :disabled="busy" @click="searchProducts">
              <template #icon><Search :size="16" /></template>
            </SpdButton>
          </div>
          <small role="status">{{ loading ? '正在加载商品…' : `共 ${products.length} 条` }}</small>
        </div>
        <div class="dept-catalog-product-box" :class="{ 'has-error': submitted && missing.product }"
          role="group" aria-label="选择目录商品" :tabindex="submitted && missing.product ? -1 : undefined"
          :aria-invalid="submitted && missing.product" :aria-describedby="submitted && missing.product ? 'dept-catalog-product-error' : undefined">
          <div class="dept-catalog-product-scroll" :aria-busy="loading">
            <table aria-label="目录商品">
              <thead><tr><th scope="col">选择</th><th scope="col">商品编码</th><th scope="col">商品名称</th><th scope="col">规格型号</th><th scope="col">单位</th><th scope="col">采购价</th></tr></thead>
              <tbody>
                <tr v-for="product in products" :key="product.productCode"
                  :class="{ 'is-selected': form.productCode === product.productCode, 'is-unavailable': !selectable(product) }"
                  @click="chooseProduct(product)">
                  <td><input type="radio" name="dept-catalog-product" :aria-label="`选择商品 ${product.productCode}`"
                    :checked="form.productCode === product.productCode" :disabled="busy || !selectable(product)"
                    @click.stop @change="chooseProduct(product)" /></td>
                  <td class="dept-catalog-product-code">{{ product.productCode }}</td>
                  <td>{{ product.productName }} <span class="dept-catalog-tag" :class="{ 'is-maintained': product.maintained === 1 && selectable(product) }">{{ productStatus(product) }}</span></td>
                  <td>{{ product.specModel || '—' }}</td>
                  <td>{{ product.unit || '—' }}</td>
                  <td>{{ product.purchasePrice == null ? '—' : `¥ ${Number(product.purchasePrice).toFixed(2)}` }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="dept-catalog-summary">
            <span v-if="form.productCode" aria-live="polite">已选：<strong>{{ form.productCode }}</strong> {{ selectedProduct?.productName }}{{ selectedProduct?.specModel ? ` · ${selectedProduct.specModel}` : '' }}</span>
            <span v-else>尚未选择商品：在上方表格中选中一行</span>
            <div class="dept-catalog-status">
              <span id="dept-catalog-status-label">目录状态</span>
              <div class="dept-catalog-status-options" role="radiogroup" aria-labelledby="dept-catalog-status-label">
                <label v-for="option in [{ value: 1, text: '启用' }, { value: 0, text: '停用' }]" :key="option.value">
                  <input v-model="form.status" type="radio" name="dept-catalog-status" :value="option.value" :disabled="saving" />
                  <span>{{ option.text }}</span>
                </label>
              </div>
            </div>
          </div>
        </div>
        <small v-if="submitted && missing.product" id="dept-catalog-product-error" class="dept-catalog-error">请选择目录商品</small>
        <small class="dept-catalog-product-hint">选择关联库房后可选择已绑定商品，已维护的商品会标注「已维护」。</small>
      </section>
    </form>
    <template #footer>
      <SpdButton label="取消" tone="neutral" :disabled="saving" @click="emit('close')" />
      <SpdButton tone="primary" type="submit" form="dept-catalog-form" :loading="saving" :disabled="busy">
        <template #icon><Save :size="16" /></template>
        {{ saving ? (mode === 'create' ? '创建中…' : '保存中…') : (mode === 'create' ? '创建目录' : '保存修改') }}
      </SpdButton>
    </template>
  </el-dialog>
</template>

<style scoped>
:global(.dept-catalog-editor-mask) { backdrop-filter: blur(3px); }
:global(.el-dialog.dept-catalog-editor) {
  --el-dialog-padding-primary: 0px;
  width: var(--el-dialog-width) !important;
  max-width: calc(100vw - 32px) !important;
  max-height: 92dvh !important;
}
:global(.dept-catalog-editor .el-dialog__header) { padding: 0 !important; }
:global(.dept-catalog-editor .el-dialog__body) { overflow: auto; min-height: 0; padding: 16px 18px 8px !important; }
:global(.dept-catalog-editor .el-dialog__footer) {
  display: flex;
  flex-shrink: 0;
  justify-content: flex-end;
  gap: 10px;
  padding: 12px 18px;
  border-top: 1px solid var(--spd-p-border-subtle);
}
.dept-catalog-heading {
  padding: 14px 64px 14px 18px;
  color: var(--spd-p-text);
}
.dept-catalog-kicker { display: inline-flex; align-items: center; gap: 5px; color: var(--spd-p-primary-strong); font-weight: 600; }
.dept-catalog-heading h3 { margin: 5px 0; font-size: var(--spd-font-size-lg, 20px); }
.dept-catalog-heading p { margin: 0; color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); }
.dept-catalog-heading em, .dept-catalog-field em { color: var(--spd-p-danger-strong); font-style: normal; }
.dept-catalog-section { padding: 12px 14px; border: 1px solid var(--spd-p-primary-border); border-radius: 9px; }
.dept-catalog-section + .dept-catalog-section { margin-top: 8px; }
.dept-catalog-section :deep(.section-title) {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  padding: 4px 0 8px;
  border-bottom: 1px solid var(--spd-p-border-subtle);
}
.dept-catalog-section :deep(.section-title::before) { width: 3px; height: 22px; border-radius: 3px; background: var(--spd-p-primary); content: ''; }
.dept-catalog-section :deep(.section-title svg) { color: var(--spd-p-primary); }
.dept-catalog-section :deep(.section-title h4) { margin: 0; color: var(--spd-p-text); font-size: var(--spd-font-size-base); }
.dept-catalog-scope { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px 16px; }
.dept-catalog-field { position: relative; display: grid; align-content: start; gap: 4px; min-width: 0; }
.dept-catalog-field label { color: var(--spd-p-text-secondary); font-weight: 600; }
.dept-catalog-section small { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); }
.dept-catalog-search, .dept-catalog-field select {
  min-height: 34px;
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-radius-sm, 4px);
  background: var(--spd-p-bg);
  color: var(--spd-p-text);
}
.dept-catalog-field select { width: 100%; padding: 0 10px; font: inherit; }
.dept-catalog-field select:disabled { border-style: dashed; background: var(--spd-p-bg-muted); color: var(--spd-p-text-muted); }
.dept-catalog-search { display: flex; align-items: center; gap: 4px; padding-right: 3px; }
.dept-catalog-search input { flex: 1; min-width: 0; padding: 5px 10px; border: 0 !important; box-shadow: none !important; background: transparent; color: inherit; font: inherit; }
.dept-catalog-search input:focus { outline: 0; }
.dept-catalog-search:focus-within, .dept-catalog-field select:focus-visible { outline: 2px solid var(--spd-p-primary); outline-offset: 1px; }
.dept-catalog-selected-icon { color: var(--spd-p-primary); }
.dept-catalog-departments {
  position: absolute; z-index: 2; top: 56px; inset-inline: 0;
  margin: 0; padding: 4px; max-height: 180px; overflow: auto;
  list-style: none; border: 1px solid var(--spd-p-border); border-radius: 6px;
  background: var(--spd-p-bg); box-shadow: var(--spd-p-shadow-3);
}
.dept-catalog-departments button { width: 100%; border: 0; padding: 8px; color: inherit; background: none; font: inherit; text-align: left; cursor: pointer; }
.dept-catalog-departments button:hover { background: var(--spd-p-primary-bg); }
.dept-catalog-product-toolbar, .dept-catalog-summary, .dept-catalog-status { display: flex; align-items: center; gap: 8px; }
.dept-catalog-product-toolbar, .dept-catalog-summary { justify-content: space-between; }
.dept-catalog-product-toolbar { margin-bottom: 10px; }
.dept-catalog-product-toolbar .dept-catalog-search { width: min(340px, 75%); }
.dept-catalog-product-box { overflow: hidden; border: 1px solid var(--spd-p-border-subtle); border-radius: 8px; }
.dept-catalog-product-scroll { overflow: auto; max-height: 240px; }
.dept-catalog-product-scroll table { width: 100%; min-width: 620px; border-collapse: separate; border-spacing: 0; }
.dept-catalog-product-scroll :is(th, td) { height: 38px; padding: 6px 10px; border-bottom: 1px solid var(--spd-p-border-subtle); text-align: left; }
.dept-catalog-product-scroll th { position: sticky; top: 0; background: var(--spd-p-bg-muted); color: var(--spd-p-text-secondary); }
.dept-catalog-product-scroll :is(th, td):first-child { width: 58px; text-align: center; }
.dept-catalog-product-scroll :is(th, td):last-child { white-space: nowrap; text-align: right; }
.dept-catalog-product-scroll tbody tr:not(.is-unavailable) { cursor: pointer; }
.dept-catalog-product-scroll tbody tr:not(.is-unavailable):hover { background: color-mix(in srgb, var(--spd-p-primary) 5%, var(--spd-p-bg)); }
.dept-catalog-product-scroll tbody tr.is-selected { background: color-mix(in srgb, var(--spd-p-primary) 9%, var(--spd-p-bg)); }
.dept-catalog-product-scroll .is-unavailable { color: var(--spd-p-text-muted); background: var(--spd-p-bg-muted); }
.dept-catalog-product-scroll input { width: 15px; height: 15px; margin: 0; vertical-align: middle; accent-color: var(--spd-p-primary); }
.dept-catalog-product-code { font-variant-numeric: tabular-nums; }
.dept-catalog-tag { display: inline-block; margin-inline-start: 4px; padding: 1px 5px; border-radius: 4px; color: var(--spd-p-text-secondary); background: var(--spd-p-bg-muted); font-size: var(--spd-font-size-sm); }
.dept-catalog-tag.is-maintained { color: var(--spd-p-primary-strong); background: var(--spd-p-primary-bg); }
.dept-catalog-summary { flex-wrap: wrap; padding: 8px 10px; background: var(--spd-p-bg-muted); color: var(--spd-p-text-secondary); }
.dept-catalog-status { margin-left: auto; }
.dept-catalog-status-options { display: flex; border: 1px solid var(--spd-p-border); border-radius: 4px; }
.dept-catalog-status-options label { position: relative; cursor: pointer; }
.dept-catalog-status-options label + label { border-inline-start: 1px solid var(--spd-p-border); }
.dept-catalog-status-options input { position: absolute; inset: 0; width: 100%; height: 100%; margin: 0; opacity: 0; cursor: inherit; }
.dept-catalog-status-options span { display: block; min-width: 54px; padding: 3px 8px; text-align: center; }
.dept-catalog-status-options input:checked + span { background: var(--spd-p-primary); color: var(--spd-p-text-on-primary); font-weight: 600; }
.dept-catalog-status-options input:focus-visible + span { outline: 2px solid var(--spd-p-primary); outline-offset: 2px; }
.dept-catalog-status-options input:disabled { cursor: not-allowed; }
.dept-catalog-product-hint, .dept-catalog-section .dept-catalog-error { display: block; margin-top: 6px; }
.dept-catalog-section .dept-catalog-error, .dept-catalog-alert { color: var(--spd-p-danger-strong); }
.dept-catalog-alert {
  display: flex; align-items: center; gap: 8px; margin-bottom: 8px; padding: 8px 10px;
  border: 1px solid var(--spd-p-danger-border); border-radius: 6px; background: var(--spd-p-danger-bg);
}
.has-error, .dept-catalog-field select[aria-invalid='true'] { border-color: var(--spd-p-danger-strong); }
@media (max-width: 900px) { .dept-catalog-scope { grid-template-columns: minmax(0, 1fr); } }
</style>
