<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Boxes, Building2, Save, Search, X } from '@lucide/vue'
import type {
  DepartmentWarehouseCatalogPayload,
  DepartmentWarehouseRelation
} from '../../api/masterData'
import type { ClosureOptions } from '../../api/operationalClosure'

const props = defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: DepartmentWarehouseCatalogPayload
  options: ClosureOptions
  warehouses: DepartmentWarehouseRelation[]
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
const productDropdownOpen = ref(false)

watch(
  () => props.open,
  (open) => {
    if (open) {
      deptKeyword.value = props.form.deptName
      const selected = props.options.products.find(product => product.productCode === props.form.productCode)
      productKeyword.value = selected ? `${selected.productName}（${selected.productCode}）` : props.form.productCode
    } else {
      deptKeyword.value = ''
      productKeyword.value = ''
      deptDropdownOpen.value = false
      productDropdownOpen.value = false
    }
  }
)

const filteredDepartments = computed(() => {
  const keyword = deptKeyword.value.trim()
  if (!keyword) return props.options.departments
  return props.options.departments.filter(
    (dept) => dept.deptName.includes(keyword) || dept.deptCode.includes(keyword)
  )
})

const filteredProducts = computed(() => props.options.products)

function selectDept(deptName: string) {
  props.form.deptName = deptName
  deptDropdownOpen.value = false
  deptKeyword.value = deptName
  emit('changeDept', deptName)
}

function submitProductSearch() {
  productDropdownOpen.value = true
  emit('searchProducts', productKeyword.value.trim())
}

function selectProduct(productCode: string) {
  props.form.productCode = productCode
  const selected = props.options.products.find(product => product.productCode === productCode)
  productKeyword.value = selected ? `${selected.productName}（${selected.productCode}）` : productCode
  productDropdownOpen.value = false
}
</script>

<template>
  <div
    v-if="open"
    class="attachment-preview-mask"
    @click.self="emit('close')"
    @keydown.esc="emit('close')"
  >
    <section
      class="catalog-dialog"
      role="dialog"
      aria-modal="true"
      aria-labelledby="catalog-dialog-title"
      aria-describedby="catalog-dialog-description"
    >
      <header class="catalog-dialog-header">
        <div>
          <p class="catalog-dialog-kicker"><Boxes :size="15" /> 科室库房目录</p>
          <h3 id="catalog-dialog-title">{{ mode === 'create' ? '新增可申领商品' : '编辑目录关系' }}</h3>
          <span id="catalog-dialog-description">设置科室在指定关联库房下可以申领的商品</span>
        </div>
        <SpdButton icon-only variant="ghost" tone="neutral" type="button" aria-label="关闭" @click="emit('close')">
          <template #icon><X :size="18" /></template>
        </SpdButton>
      </header>

      <form class="catalog-dialog-form" @submit.prevent="emit('save')">
        <section class="catalog-dialog-section" aria-labelledby="catalog-scope-heading">
          <div class="catalog-dialog-section-heading">
            <Building2 :size="19" aria-hidden="true" />
            <div>
              <strong id="catalog-scope-heading">申领范围</strong>
              <span>输入科室名称回车或点击放大镜搜索，再选择该科室已经关联的库房</span>
            </div>
          </div>
          <label class="catalog-search-field">
            <span>科室 *</span>
            <div class="catalog-search-box">
              <input
                v-model.trim="deptKeyword"
                type="search"
                placeholder="输入科室名称/编码搜索"
                aria-label="搜索科室"
                @keydown.enter.prevent="deptDropdownOpen = true"
                @focus="deptDropdownOpen = true"
              />
              <SpdButton icon-only variant="ghost" tone="neutral" class="search-trigger" type="button" title="搜索科室" @click="deptDropdownOpen = true">
                <template #icon><Search :size="16" /></template>
              </SpdButton>
            </div>
            <ul v-if="deptDropdownOpen" class="catalog-search-results" role="listbox">
              <li v-for="dept in filteredDepartments" :key="dept.deptCode">
                <button type="button" role="option" @click="selectDept(dept.deptName)">
                  {{ dept.deptName }}（{{ dept.deptCode }}）
                </button>
              </li>
              <li v-if="!filteredDepartments.length" class="catalog-search-empty">未找到匹配科室</li>
            </ul>
          </label>
          <label>
            <span>关联库房 *</span>
            <select
              v-model="form.warehouseName"
              required
              :disabled="!form.deptName"
              @change="emit('changeWarehouse', form.warehouseName)"
            >
              <option value="">请选择关联库房</option>
              <option v-for="warehouse in warehouses" :key="warehouse.code" :value="warehouse.name">
                {{ warehouse.name }}
              </option>
            </select>
            <small class="catalog-field-hint">库房列表直接来自科室管理中的科室库房关联关系</small>
          </label>
        </section>

        <section class="catalog-dialog-section" aria-labelledby="catalog-product-heading">
          <div class="catalog-dialog-section-heading">
            <Boxes :size="19" aria-hidden="true" />
            <div>
              <strong id="catalog-product-heading">目录商品</strong>
              <span>搜索医院目录；未绑定库房或已维护的商品仅供查看</span>
            </div>
          </div>
          <label class="catalog-search-field">
            <span>商品 *</span>
            <div class="catalog-search-box">
              <input
                v-model.trim="productKeyword"
                type="search"
                placeholder="输入商品编码/名称/规格回车或点击放大镜搜索"
                aria-label="搜索商品"
                @keydown.enter.prevent="submitProductSearch"
                @focus="productDropdownOpen = true"
              />
              <SpdButton icon-only variant="ghost" tone="neutral" class="search-trigger" type="button" title="搜索商品" @click="submitProductSearch">
                <template #icon><Search :size="16" /></template>
              </SpdButton>
            </div>
            <ul v-if="productDropdownOpen" class="catalog-search-results" role="listbox">
              <li v-for="product in filteredProducts" :key="product.productCode">
                <button type="button" role="option" :disabled="product.selectable === 0" @click="selectProduct(product.productCode)">
                  {{ product.productCode }} - {{ product.productName }}（{{ product.specModel || '-' }}）{{ product.selectable === 0 ? ' · 未绑定库房' : product.maintained === 1 ? ' · 已维护' : '' }}
                </button>
              </li>
              <li v-if="!filteredProducts.length" class="catalog-search-empty">没有匹配的可用商品</li>
            </ul>
          </label>
          <label>
            <span>目录状态</span>
            <select v-model.number="form.status">
              <option :value="1">启用</option>
              <option :value="0">停用</option>
            </select>
          </label>
        </section>

        <div class="catalog-dialog-actions">
          <SpdButton label="取消" tone="neutral" @click="emit('close')"></SpdButton>
          <SpdButton tone="primary" type="submit">
          <template #icon><Save :size="16" /></template>
          {{ mode === 'create' ? '创建目录' : '保存修改' }}
        </SpdButton>
        </div>
      </form>
    </section>
  </div>
</template>

<style scoped>
.catalog-search-field {
  position: relative;
}

.catalog-search-box {
  display: flex;
  align-items: center;
  gap: 6px;
}

.catalog-search-box input {
  flex: 1;
  min-width: 0;
}
.catalog-search-box .search-trigger {
  flex: 0 0 auto;
}

.catalog-search-results {
  position: absolute;
  z-index: 30;
  top: 100%;
  left: 0;
  right: 0;
  margin: 4px 0 0;
  max-height: 220px;
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 7px;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-3);
  padding: 4px;
  list-style: none;
}

.catalog-search-results li button {
  display: block;
  width: 100%;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--spd-p-text);
  padding: 8px 10px;
  text-align: left;
  font: inherit;
  cursor: pointer;
}

.catalog-search-results li button:hover {
  background: var(--spd-p-primary-bg);
}

.catalog-search-empty {
  color: var(--spd-p-text-secondary);
  padding: 8px 10px;
}

</style>

<style scoped>
/* 科室 / 商品下拉：撑满字段宽度，与同区域原生 input 同高同形 */
.catalog-dialog-section .supplier-form-grid label {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.catalog-dialog-section .el-select,
.catalog-dialog-section .el-select__wrapper {
  width: 100%;
}

.catalog-field-hint {
  margin: 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
}

/* 商品字段占满整行，避免长商品名在两列网格里被挤窄 */
.catalog-product-field {
  grid-column: 1 / -1;
}
</style>
