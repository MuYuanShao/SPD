<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Box, Building2, Check, CircleAlert, Save, Search } from '@lucide/vue'
import { fetchMasterDataPage, type MasterDataPage, type DepartmentWarehouseCatalogPayload, type DepartmentWarehouseRelation } from '../../api/masterData'
import type { ClosureOptions } from '../../api/operationalClosure'
import SectionTitle from '../common/SectionTitle.vue'
import BaseModal from '../common/BaseModal.vue'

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
  removeExisting?: (codes: string[]) => Promise<boolean>
}>()
const emit = defineEmits<{
  close: []
  save: [productCodes: string[]]
  changeDept: [deptName: string]
  changeWarehouse: [warehouseName: string]
  searchProducts: [keyword: string, page: number]
}>()

const deptKeyword = ref('')
const deptDropdownOpen = ref(false)
const productKeyword = ref('')
const previewKeyword = ref('')
const productPage = ref(1)
const searchedKeyword = ref('')
const previewProducts = ref<Product[]>([])
const selectedProduct = ref<Product>()
const selectedCodes = ref<string[]>([])
const existingRows = ref<MasterDataPage["rows"]>([])
const existingLoading = ref(false)
const existingError = ref(false)
const existingOpen = ref(false)
const productBox = ref<HTMLElement>()
const existingPage = ref(1)
const existingKeyword = ref('')
const existingQuery = ref('')
const existingSelection = ref<string[]>([])
const allExistingChecked = computed(() => existingRows.value.length > 0 &&
  existingRows.value.every(row => existingSelection.value.includes(String(row.code))))
const someExistingChecked = computed(() => existingRows.value.some(
  row => existingSelection.value.includes(String(row.code))
))
const removingExisting = ref(false)
const existingRevision = ref(0)
const existingPageSize = 10
const existingTotal = ref(0)
const submitted = ref(false)
const formElement = ref<HTMLFormElement>()
const busy = computed(() => props.loading || props.warehousesLoading || props.saving)
const title = computed(() => props.mode === 'create' ? '新增可申领商品' : '编辑目录关系')
const department = computed(() => props.options.departments.find(dept => props.form.deptCode ? dept.deptCode === props.form.deptCode : dept.deptName === props.form.deptName))
const departments = computed(() => {
  const keyword = deptKeyword.value.trim().toLowerCase()
  return props.options.departments.filter(dept =>
    dept.deptName.toLowerCase().includes(keyword) || dept.deptCode.toLowerCase().includes(keyword))
})
const products = computed(() => props.form.warehouseName ? props.options.products.slice(0, 50) : previewProducts.value.filter(product =>
  [product.productCode, product.productName, product.specModel].some(value =>
    value?.toLowerCase().includes(previewKeyword.value))))
const missing = computed(() => ({
  dept: !props.form.deptName,
  warehouse: Boolean(props.form.deptName) && !props.form.warehouseName,
  product: props.mode === 'create' ? !selectedCodes.value.length : !props.form.productCode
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
  productPage.value = 1
  searchedKeyword.value = ''
  previewProducts.value = props.form.warehouseName ? [] : props.options.products
  selectedProduct.value = props.options.products.find(product => product.productCode === props.form.productCode)
  submitted.value = false
})
watch([() => props.open, () => props.form.deptName, () => props.form.warehouseName], () => {
  selectedCodes.value = []
})
watch(() => props.form.productCode, code => {
  if (!code) selectedProduct.value = undefined
})

watch(() => [props.open, department.value?.deptCode] as const, () => {
  existingPage.value = 1
  existingOpen.value = false
  existingKeyword.value = ''
  existingQuery.value = ''
  existingSelection.value = []
})

watch(() => [props.open, props.mode, department.value?.deptCode, existingPage.value, existingRevision.value, existingQuery.value] as const,
  async ([open, mode, deptCode, page, , keyword], _, onCleanup) => {
    existingRows.value = []
    existingError.value = false
    existingLoading.value = false
    if (!open || mode !== 'create' || !deptCode) return

    let stale = false
    onCleanup(() => { stale = true })
    existingLoading.value = true
    try {
      const result = await fetchMasterDataPage('department-warehouse-catalog', {
        deptCode, page: String(page), size: String(existingPageSize), productKeyword: keyword
      })
      if (stale) return
      existingRows.value = result.rows
      existingTotal.value = result.total
    } catch {
      if (!stale) existingError.value = true
    } finally {
      if (!stale) existingLoading.value = false
    }
  }
)

async function toggleExistingCatalog() {
  existingOpen.value = !existingOpen.value
  if (existingOpen.value) {
    await nextTick()
    productBox.value?.scrollIntoView({ block: 'nearest' })
  }
}

function searchExistingProducts() {
  existingPage.value = 1
  existingQuery.value = existingKeyword.value.trim()
}

function toggleExistingPage(event: Event) {
  const checked = (event.target as HTMLInputElement).checked
  const pageCodes = existingRows.value.map(row => String(row.code))
  existingSelection.value = checked
    ? [...new Set([...existingSelection.value, ...pageCodes])]
    : existingSelection.value.filter(code => !pageCodes.includes(code))
}

async function removeExistingProducts(codes: string[]) {
  if (!props.removeExisting || removingExisting.value) return
  removingExisting.value = true
  try {
    if (!await props.removeExisting(codes)) return
    if (!props.open) return
    existingSelection.value = existingSelection.value.filter(code => !codes.includes(code))
    if (existingPage.value > 1 && existingRows.value.every(row => codes.includes(String(row.code)))) {
      existingPage.value -= 1
    } else {
      existingRevision.value += 1
    }
    if (props.form.warehouseName) changeProductPage(1)
  } finally {
    removingExisting.value = false
  }
}

function changeDepartment(name: string, code: string) {
  props.form.deptCode = code
  props.form.deptName = name
  deptKeyword.value = name
  deptDropdownOpen.value = false
  productKeyword.value = ''
  previewKeyword.value = ''
  productPage.value = 1
  searchedKeyword.value = ''
  emit('changeDept', name)
}

function onDeptInput() {
  if (props.form.deptName && deptKeyword.value !== props.form.deptName) {
    props.form.deptCode = ''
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
  productPage.value = 1
  searchedKeyword.value = ''
  emit('changeWarehouse', props.form.warehouseName)
}

function searchProducts() {
  if (busy.value) return
  if (props.form.warehouseName) {
    searchedKeyword.value = productKeyword.value.trim()
    changeProductPage(1)
  }
  else previewKeyword.value = productKeyword.value.trim().toLowerCase()
}

function changeProductPage(page: number) {
  productPage.value = page
  emit('searchProducts', searchedKeyword.value, page)
}

function selectable() {
  return Boolean(props.form.warehouseName)
}

function chooseProduct(product: Product) {
  if (busy.value || !selectable()) return
  if (props.mode === 'create') {
    const code = product.productCode
    if (selectedCodes.value.includes(code)) {
      selectedCodes.value = selectedCodes.value.filter(selected => selected !== code)
    } else if (selectedCodes.value.length < 500) {
      selectedCodes.value = [...selectedCodes.value, code]
    }
    return
  }
  selectedProduct.value = product
  props.form.productCode = product.productCode
}

function productStatus(product: Product) {
  if (!props.form.warehouseName) return '待选库房'
  return product.maintained === 1 ? '已维护' : '可选'
}

async function submit() {
  if (busy.value) return
  submitted.value = true
  if (missingFields.value.length) {
    await nextTick()
    formElement.value?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus()
    return
  }
  emit('save', selectedCodes.value)
}
</script>

<template>
  <BaseModal
    :open="open"
    width="1000px"
    :title="title"
    subtitle="科室库房目录"
    body-flex
    :close-on-overlay="false"
    @close="!saving && emit('close')"
  >
    <template #body>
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
                <button type="button" @click="changeDepartment(dept.deptName, dept.deptCode)">{{ dept.deptName }}（{{ dept.deptCode }}）</button>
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
            <el-select id="dept-catalog-warehouse" v-model="form.warehouseName" aria-required="true" :disabled="!department || warehousesLoading || saving"
              :placeholder="warehousesLoading ? '正在加载库房…' : department ? '请选择关联库房' : '请先选择科室'"
              clearable popper-class="spd-select-popper"
              :aria-invalid="submitted && missing.warehouse"
              :aria-describedby="submitted && missing.warehouse ? 'dept-catalog-warehouse-error dept-catalog-warehouse-hint' : 'dept-catalog-warehouse-hint'"
              @change="changeWarehouse">
              <el-option v-for="warehouse in warehouses" :key="warehouse.code" :label="warehouse.name" :value="warehouse.name" />
            </el-select>
            <small v-if="submitted && missing.warehouse" id="dept-catalog-warehouse-error" class="dept-catalog-error">请选择关联库房</small>
            <small id="dept-catalog-warehouse-hint">仅显示该科室在科室管理中已关联的库房</small>
          </div>
        </div>
      </section>

      <section class="dept-catalog-section" aria-label="目录商品">
        <SectionTitle title="目录商品" :level="4">
          <template #icon><Box :size="16" /></template>
        </SectionTitle>
        <div v-if="!existingOpen" class="dept-catalog-product-toolbar">
          <div class="dept-catalog-search">
            <input v-model="productKeyword" type="search" aria-label="搜索商品" :disabled="saving"
              placeholder="输入商品编码 / 名称 / 规格搜索" @keydown.enter.prevent="searchProducts" />
            <SpdButton icon-only variant="text" tone="primary" type="button" aria-label="查找商品" :disabled="busy" @click="searchProducts">
              <template #icon><Search :size="16" /></template>
            </SpdButton>
          </div>
          <small v-if="loading" role="status">正在加载商品…</small>
          <small v-else-if="!form.warehouseName">请选择医院目录中的启用商品</small>
        </div>
        <small v-if="submitted && missing.product && !existingOpen" id="dept-catalog-product-error" class="dept-catalog-error dept-catalog-product-error-above">请选择目录商品</small>
        <div ref="productBox" class="dept-catalog-product-box" :class="{ 'has-error': submitted && missing.product }"
          role="group" aria-label="选择目录商品" :tabindex="submitted && missing.product ? -1 : undefined"
          :aria-invalid="submitted && missing.product" :aria-describedby="submitted && missing.product ? 'dept-catalog-product-error' : undefined">
          <div v-if="existingOpen" id="dept-catalog-existing" aria-label="科室已有目录">
            <div class="dept-catalog-product-toolbar dept-catalog-existing-toolbar">
              <div class="dept-catalog-search">
                <input v-model="existingKeyword" type="search" aria-label="搜索科室已有目录"
                  placeholder="输入商品编码 / 名称 / 规格搜索" @keydown.enter.prevent="searchExistingProducts" />
                <SpdButton icon-only variant="text" tone="primary" type="button" aria-label="查找科室已有目录"
                  @click="searchExistingProducts">
                  <template #icon><Search :size="16" /></template>
                </SpdButton>
              </div>
              <SpdButton v-if="removeExisting" type="button" tone="danger" variant="outline"
                :label="`移除已选（${existingSelection.length}）`"
                :disabled="!existingSelection.length || removingExisting || saving"
                @click="removeExistingProducts(existingSelection)" />
            </div>
            <small v-if="existingLoading" role="status">正在加载科室已有目录…</small>
            <small v-else-if="existingError" role="alert">科室已有目录加载失败</small>
            <small v-else-if="!existingRows.length">{{ existingQuery ? '未找到匹配的目录商品' : '该科室暂无已有目录' }}</small>
            <template v-else>
              <div class="dept-catalog-product-scroll">
                <table class="dept-catalog-existing-table" aria-label="科室已有目录">
                  <colgroup>
                    <col v-if="removeExisting" class="dept-catalog-col-check" />
                    <col /><col /><col /><col /><col />
                    <col v-if="removeExisting" class="dept-catalog-col-operation" />
                  </colgroup>
                  <thead><tr>
                    <th v-if="removeExisting">
                      <input type="checkbox" aria-label="全选本页已有目录" :checked="allExistingChecked"
                        :indeterminate="someExistingChecked && !allExistingChecked" :disabled="removingExisting"
                        @change="toggleExistingPage" />
                    </th>
                    <th>库房</th><th>商品编码</th><th>商品名称</th><th>规格型号</th><th>状态</th><th v-if="removeExisting" class="dept-catalog-operation-head">操作</th></tr></thead>
                  <tbody>
                    <tr v-for="row in existingRows" :key="String(row.code)" class="existing-catalog-row">
                      <td v-if="removeExisting">
                        <input v-model="existingSelection" type="checkbox" :value="String(row.code)"
                          :aria-label="`选择已有目录 ${row.productCode} ${row.warehouseName}`" :disabled="removingExisting" />
                      </td>
                      <td>{{ row.warehouseName }}</td>
                      <td>{{ row.productCode }}</td>
                      <td>{{ row.productName }}</td>
                      <td>{{ row.specModel }}</td>
                      <td>{{ row.status }}</td>
                      <td v-if="removeExisting" class="dept-catalog-actions-cell">
                        <div class="dept-catalog-actions-inner">
                          <SpdButton type="button" label="移除"
                            :aria-label="`移除 ${row.productCode}`" :disabled="saving || removingExisting"
                            @click="removeExistingProducts([String(row.code)])" />
                        </div>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </template>
            <el-pagination v-if="existingTotal > existingPageSize" v-model:current-page="existingPage"
              :page-size="existingPageSize" :total="existingTotal" layout="total, prev, pager, next" small />
          </div>
          <template v-else>
            <div class="dept-catalog-product-scroll" :aria-busy="loading">
              <table class="dept-catalog-product-table" aria-label="目录商品">
                <colgroup>
                  <col class="dept-catalog-col-select" />
                  <col class="dept-catalog-col-code" />
                  <col class="dept-catalog-col-name" />
                  <col class="dept-catalog-col-spec" />
                  <col class="dept-catalog-col-unit" />
                  <col class="dept-catalog-col-price" />
                </colgroup>
                <thead><tr><th scope="col">选择</th><th scope="col">商品编码</th><th scope="col">商品名称</th><th scope="col">规格型号</th><th scope="col" class="dept-catalog-th-unit">单位</th><th scope="col" class="dept-catalog-price">采购价</th></tr></thead>
                <tbody>
                  <tr v-for="product in products" :key="product.productCode"
                    :class="{ 'is-selected': (mode === 'create' ? selectedCodes.includes(product.productCode) : form.productCode === product.productCode), 'is-unavailable': !selectable() }"
                    @click="chooseProduct(product)">
                    <td class="dept-catalog-cell-select"><input :type="mode === 'create' ? 'checkbox' : 'radio'" name="dept-catalog-product" :aria-label="`选择商品 ${product.productCode}`"
                      :checked="(mode === 'create' ? selectedCodes.includes(product.productCode) : form.productCode === product.productCode)" :disabled="busy || !selectable() || (mode === 'create' && selectedCodes.length >= 500 && !selectedCodes.includes(product.productCode))"
                      @click.stop @change="chooseProduct(product)" /></td>
                    <td class="dept-catalog-product-code">{{ product.productCode }}</td>
                    <td>
                      <span class="dept-catalog-product-main">{{ product.productName }}</span>
                      <span class="dept-catalog-tag" :class="{ 'is-maintained': product.maintained === 1 && selectable() }">{{ productStatus(product) }}</span>
                    </td>
                    <td>{{ product.specModel || '—' }}</td>
                    <td class="dept-catalog-cell-unit">{{ product.unit || '—' }}</td>
                    <td class="dept-catalog-price">{{ product.purchasePrice == null ? '—' : `¥ ${Number(product.purchasePrice).toFixed(2)}` }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div v-if="form.warehouseName" class="dept-catalog-product-toolbar">
              <SpdButton type="button" label="上一页" :disabled="busy || productPage === 1" @click="changeProductPage(productPage - 1)" />
              <small>第 {{ productPage }} 页</small>
              <SpdButton type="button" label="下一页" :disabled="busy || options.products.length <= 50" @click="changeProductPage(productPage + 1)" />
            </div>
          </template>
          <div class="dept-catalog-summary">
            <span v-if="mode === 'create'" aria-live="polite">已选 {{ selectedCodes.length }} 项（最多 500 项）</span>
            <span v-else-if="form.productCode" aria-live="polite">已选：<strong>{{ form.productCode }}</strong> {{ selectedProduct?.productName }}{{ selectedProduct?.specModel ? ` · ${selectedProduct.specModel}` : '' }}</span>
            <span v-else>尚未选择商品：在上方表格中选中一行</span>
            <div class="dept-catalog-status">
              <span id="dept-catalog-status-label">新建目录状态</span>
              <div class="dept-catalog-status-options" role="radiogroup" aria-labelledby="dept-catalog-status-label" aria-label="新建目录状态：启用或停用">
                <label v-for="option in [{ value: 1, text: '启用' }, { value: 0, text: '停用' }]" :key="option.value">
                  <input v-model="form.status" type="radio" name="dept-catalog-status" :value="option.value" :disabled="saving" :aria-label="option.text" />
                  <span>{{ option.text }}</span>
                </label>
              </div>
              <small class="dept-catalog-status-hint">所选商品新建后的目录关系状态</small>
              <SpdButton v-if="mode === 'create' && department" type="button" :label="existingOpen ? '返回可选商品' : '科室已有目录'"
                variant="outline" tone="neutral" :aria-expanded="existingOpen"
                :aria-controls="existingOpen ? 'dept-catalog-existing' : undefined" @click="toggleExistingCatalog" />
            </div>
          </div>
        </div>
      </section>
    </form>
    </template>

    <template #foot-hint>
      带 <em>*</em> 的字段为必填项，库房选项来自科室管理中已建立的「科室—库房」关联。
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" :disabled="saving" @click="emit('close')" />
      <SpdButton tone="primary" type="button" :loading="saving" :disabled="busy" @click="submit">
        <template #icon><Save :size="16" /></template>
        {{ saving ? (mode === 'create' ? '创建中…' : '保存中…') : (mode === 'create' ? '创建目录' : '保存修改') }}
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* 常用标准弹窗内容层：浅灰页底 + 白色圆角分区卡（无框套框） */
#dept-catalog-form { display: flex; flex-direction: column; gap: 14px; padding: 2px; background: transparent; }
.dept-catalog-section { padding: 16px 18px 18px; border: 1px solid var(--spd-p-border); border-radius: 12px; background: var(--spd-p-bg); box-shadow: 0 1px 2px color-mix(in srgb, var(--spd-p-text) 4%, transparent); }
.dept-catalog-section + .dept-catalog-section { margin-top: 0; }
.dept-catalog-section :deep(.section-title) { display: flex; align-items: center; gap: 8px; margin-bottom: 14px; padding: 0 0 10px; border-bottom: 1px solid var(--spd-p-border-subtle); }
.dept-catalog-section :deep(.section-title::before) { width: 3px; height: 18px; border-radius: 3px; background: var(--spd-p-primary); content: ''; flex: 0 0 auto; }
.dept-catalog-section :deep(.section-title svg) { color: var(--spd-p-primary); flex: 0 0 auto; }
.dept-catalog-section :deep(.section-title h4) { margin: 0; color: var(--spd-p-text-strong); font-size: var(--spd-font-size-base); font-weight: 700; line-height: 1.4; }

.dept-catalog-scope { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px 20px; }
.dept-catalog-field { position: relative; display: grid; align-content: start; gap: 6px; min-width: 0; }
.dept-catalog-field label { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); font-weight: 600; line-height: 1.4; }
.dept-catalog-field em { color: var(--spd-p-danger-strong); font-style: normal; font-weight: 700; }
.dept-catalog-section small { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); line-height: 1.5; }

.dept-catalog-search { display: flex; align-items: center; gap: 4px; min-height: var(--spd-p-field-height, 34px); padding-right: 2px; border: 1px solid var(--spd-p-border); border-radius: 6px; background: var(--spd-p-bg); color: var(--spd-p-text); transition: border-color .18s, box-shadow .18s; }
.dept-catalog-search:focus-within { outline: none; border-color: var(--spd-p-primary); box-shadow: 0 0 0 3px var(--spd-p-primary-soft); }
.dept-catalog-search input { flex: 1; min-width: 0; height: 100%; padding: 6px 10px; border: 0 !important; box-shadow: none !important; background: transparent; color: inherit; font: inherit; outline: none; }
.dept-catalog-field .el-select { width: 100%; }
.dept-catalog-field :deep(.el-select__wrapper) { min-height: var(--spd-p-field-height, 34px); border-radius: 6px; }
.dept-catalog-field :deep(.el-select__wrapper.is-focused) { box-shadow: 0 0 0 1px var(--spd-p-primary) inset, 0 0 0 3px var(--spd-p-primary-soft); }
.dept-catalog-search.has-error { border-color: var(--spd-p-danger-strong); }
.dept-catalog-selected-icon { color: var(--spd-p-primary); flex: 0 0 auto; }

.dept-catalog-departments { position: absolute; z-index: 30; top: calc(100% - 22px); inset-inline: 0; margin: 0; padding: 6px; max-height: 220px; overflow: auto; list-style: none; border: 1px solid var(--spd-p-border); border-radius: 10px; background: var(--spd-p-bg); box-shadow: var(--spd-p-shadow-3); }
.dept-catalog-departments button { width: 100%; border: 0; border-radius: 6px; padding: 8px 10px; color: inherit; background: none; font: inherit; text-align: left; cursor: pointer; }
.dept-catalog-departments button:hover { background: var(--spd-p-primary-bg); }

/* 商品区：搜索工具栏在左，表格为主体，底部汇总/状态条收口 */
.dept-catalog-product-toolbar { display: flex; align-items: center; justify-content: flex-start; gap: 10px; flex-wrap: wrap; margin-bottom: 12px; }
.dept-catalog-product-toolbar .dept-catalog-search { width: min(420px, 100%); flex: 0 1 420px; }
.dept-catalog-existing-toolbar { padding: 0; }
.dept-catalog-product-box { overflow: hidden; border: 1px solid var(--spd-p-border); border-radius: 10px; background: var(--spd-p-bg); }
.dept-catalog-product-box.has-error { border-color: var(--spd-p-danger-strong); box-shadow: 0 0 0 3px color-mix(in srgb, var(--spd-p-danger) 12%, transparent); }
.dept-catalog-product-scroll { overflow: auto; max-height: 300px; }
.dept-catalog-product-scroll table { width: 100%; min-width: 680px; border-collapse: separate; border-spacing: 0; font-size: var(--spd-font-size-base); }
.dept-catalog-product-scroll :is(th, td) { min-height: 40px; padding: 9px 12px; border-bottom: 1px solid var(--spd-p-border-subtle); text-align: left; vertical-align: middle; line-height: 1.5; overflow-wrap: anywhere; }
.dept-catalog-product-scroll th { position: sticky; top: 0; z-index: 1; background: var(--spd-p-table-head-bg, #f5f7fa); color: var(--spd-p-text-strong); font-size: var(--spd-font-size-table-head, var(--spd-font-size-sm)); font-weight: 700; }
.dept-catalog-product-scroll :is(th, td):first-child { width: 52px; text-align: center; }
.dept-catalog-product-scroll :is(th, td):last-child { white-space: normal; text-align: left; }
.dept-catalog-product-scroll tbody td { background: var(--spd-p-bg); }
.dept-catalog-product-scroll tbody tr:hover td { background: var(--spd-p-primary-bg); }
.dept-catalog-product-scroll tbody tr.is-selected td { background: color-mix(in srgb, var(--spd-p-primary) 9%, var(--spd-p-bg)); }
.dept-catalog-product-scroll tbody tr:not(.is-unavailable, .existing-catalog-row) { cursor: pointer; }
.dept-catalog-product-scroll .is-unavailable { color: var(--spd-p-text-muted); }
.dept-catalog-product-scroll .is-unavailable td { background: var(--spd-p-bg-muted); }
.dept-catalog-product-scroll input[type='checkbox'], .dept-catalog-product-scroll input[type='radio'] { width: 16px; height: 16px; margin: 0; vertical-align: middle; accent-color: var(--spd-p-primary); cursor: pointer; }
.dept-catalog-product-code { font-variant-numeric: tabular-nums; color: var(--spd-p-text-strong); font-weight: 600; white-space: nowrap; }
.dept-catalog-product-table { table-layout: fixed; }
.dept-catalog-col-select { width: 52px; }
.dept-catalog-col-code { width: 132px; }
.dept-catalog-col-name { width: auto; }
.dept-catalog-col-spec { width: 168px; }
.dept-catalog-col-unit { width: 64px; }
.dept-catalog-col-price { width: 108px; }
.dept-catalog-cell-select { text-align: center !important; }
.dept-catalog-th-unit, .dept-catalog-cell-unit { text-align: center !important; white-space: nowrap !important; }
.dept-catalog-product-main { color: var(--spd-p-text-strong); overflow-wrap: anywhere; word-break: break-word; vertical-align: middle; }
.dept-catalog-price, .dept-catalog-product-table .dept-catalog-price { text-align: right !important; font-variant-numeric: tabular-nums; white-space: nowrap !important; }
.dept-catalog-product-table th.dept-catalog-price { text-align: right !important; }
.dept-catalog-product-error-above { display: block; margin: 0 0 10px; }
.dept-catalog-status-hint { color: var(--spd-p-text-muted); white-space: normal; }
.dept-catalog-tag { display: inline-flex; align-items: center; margin-inline-start: 6px; padding: 1px 7px; border: 1px solid var(--spd-p-border-subtle); border-radius: 999px; color: var(--spd-p-text-secondary); background: var(--spd-p-bg-muted); font-size: var(--spd-font-size-sm); line-height: 1.5; white-space: nowrap; vertical-align: middle; }
.dept-catalog-tag.is-maintained { color: var(--spd-p-primary-strong); background: var(--spd-p-primary-bg); border-color: color-mix(in srgb, var(--spd-p-primary) 25%, transparent); }

/* 操作列：左对齐、允许换行、按钮不截断（新增“已有目录移除”与编辑共用） */
.dept-catalog-col-check { width: 44px; }
.dept-catalog-col-operation { width: 176px; min-width: 148px; }
.dept-catalog-operation-head { white-space: normal; text-align: left; }
.dept-catalog-actions-cell { min-width: 148px; white-space: normal !important; overflow: visible; text-align: left !important; vertical-align: middle; }
.dept-catalog-actions-inner { display: flex; align-items: center; justify-content: flex-start; gap: 8px; flex-wrap: wrap; min-height: 32px; max-width: 100%; }
.dept-catalog-actions-inner .spd-btn { flex: 0 1 auto; max-width: 100%; white-space: nowrap; overflow: visible; }
.dept-catalog-existing-table th:last-child, .dept-catalog-existing-table td:last-child { min-width: 148px; white-space: normal; text-align: left; }
.dept-catalog-existing-toolbar .spd-btn, .dept-catalog-product-toolbar > .spd-btn, .dept-catalog-status .spd-btn { flex: 0 1 auto; max-width: 100%; white-space: normal; }

/* 底部汇总条：已选信息在左，目录状态与切换按钮在右，窄宽自动换行 */
.dept-catalog-summary { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; padding: 10px 12px; border-top: 1px solid var(--spd-p-border-subtle); border-radius: 0 0 10px 10px; background: var(--spd-p-bg-muted); color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); line-height: 1.5; }
.dept-catalog-summary strong { color: var(--spd-p-text-strong); }
.dept-catalog-status { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-left: auto; }
.dept-catalog-status-options { display: flex; overflow: hidden; border: 1px solid var(--spd-p-border); border-radius: 6px; background: var(--spd-p-bg); }
.dept-catalog-status-options label { position: relative; cursor: pointer; }
.dept-catalog-status-options label + label { border-inline-start: 1px solid var(--spd-p-border); }
.dept-catalog-status-options input { position: absolute; inset: 0; width: 100%; height: 100%; margin: 0; opacity: 0; cursor: inherit; }
.dept-catalog-status-options span { display: block; min-width: 56px; padding: 6px 12px; text-align: center; line-height: 1.4; }
.dept-catalog-status-options input:checked + span { background: var(--spd-p-primary); color: var(--spd-p-text-on-primary); font-weight: 600; }
.dept-catalog-status-options input:focus-visible + span { outline: 2px solid var(--spd-p-primary); outline-offset: 2px; }
.dept-catalog-status-options input:disabled { cursor: not-allowed; }

.dept-catalog-product-hint, .dept-catalog-section .dept-catalog-error { display: block; margin-top: 8px; }
.dept-catalog-section .dept-catalog-error, .dept-catalog-alert { color: var(--spd-p-danger-strong); }
.dept-catalog-alert { display: flex; align-items: center; gap: 8px; padding: 10px 12px; border: 1px solid var(--spd-p-danger-border); border-radius: 10px; background: var(--spd-p-danger-bg); line-height: 1.5; }
.dept-catalog-field :deep(.el-select[aria-invalid='true'] .el-select__wrapper) { box-shadow: 0 0 0 1px var(--spd-p-danger-strong) inset; }
@media (max-width: 900px) { .dept-catalog-scope { grid-template-columns: minmax(0, 1fr); } .dept-catalog-summary { align-items: stretch; } .dept-catalog-status { margin-left: 0; } }
</style>
