<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Save } from '@lucide/vue'
import type {
  DepartmentWarehouseCatalogBatchPayload,
  DepartmentWarehouseRelation
} from '../../api/masterData'
import type { ClosureOptions } from '../../api/operationalClosure'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

const props = defineProps<{
  open: boolean
  form: DepartmentWarehouseCatalogBatchPayload
  options: ClosureOptions
  warehouses: DepartmentWarehouseRelation[]
  saving: boolean
}>()

const emit = defineEmits<{
  close: []
  save: []
  changeDept: [deptName: string]
  changeWarehouse: [warehouseName: string]
  searchProducts: [keyword: string]
}>()

/** 商品搜索：远程过滤，输入停止 300ms 后才发请求，避免每次按键都打后端 */
const productSearchTimer = ref<number | undefined>(undefined)
const productSearching = ref(false)

const filteredDepartments = computed(() => props.options.departments)

const filteredProducts = computed(() => props.options.products)

/** 商品搜索关键词（仅前端状态，不进入保存载荷） */
const productKeyword = ref('')

watch(
  () => props.open,
  (open) => {
    if (open) {
      productSearching.value = false
      productKeyword.value = ''
    } else {
      clearTimeout(productSearchTimer.value)
      productSearchTimer.value = undefined
    }
  }
)

onBeforeUnmount(() => {
  clearTimeout(productSearchTimer.value)
  productSearchTimer.value = undefined
})

function handleDeptChange(deptName: string) {
  emit('changeDept', deptName)
}

function handleWarehouseChange(warehouseName: string) {
  emit('changeWarehouse', warehouseName)
}

function handleProductSearch(keyword: string) {
  clearTimeout(productSearchTimer.value)
  productSearching.value = true
  productSearchTimer.value = window.setTimeout(() => {
    emit('searchProducts', keyword.trim())
    productSearching.value = false
  }, 300)
}

function toggleAllFiltered() {
  const filteredCodes = filteredProducts.value
    .filter((product) => product.selectable !== 0)
    .map((product) => product.productCode)
  const selected = new Set(props.form.productCodes)
  const allSelected = filteredCodes.length > 0 && filteredCodes.every((code) => selected.has(code))
  filteredCodes.forEach((code) => {
    if (allSelected) selected.delete(code)
    else if (selected.size < 500) selected.add(code)
  })
  props.form.productCodes = [...selected]
}
</script>

<template>
  <BaseModal
    :open="open"
    size="lg"
    title="批量目录维护"
    subtitle="科室库房目录"
    :loading="saving"
    @close="!saving && emit('close')"
  >
    <template #body>
      <form class="product-dialog-form" @submit.prevent="emit('save')">
        <div class="product-dialog-scroll">
          <section class="product-dialog-section catalog-dialog-section" aria-labelledby="batch-scope-heading">
            <h4 id="batch-scope-heading">申领范围</h4>
            <div class="supplier-form-grid compact">
              <label>
                <span>科室 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-select
                  v-model="form.deptName"
                  filterable
                  popper-class="spd-select-popper"
                  placeholder="搜索并选择科室"
                  aria-label="科室"
                  :disabled="saving"
                  @change="handleDeptChange"
                >
                  <el-option
                    v-for="dept in filteredDepartments"
                    :key="dept.deptCode"
                    :label="`${dept.deptName}（${dept.deptCode}）`"
                    :value="dept.deptName"
                  />
                </el-select>
              </label>
              <label>
                <span>关联库房 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-select
                  v-model="form.warehouseName"
                  popper-class="spd-select-popper"
                  placeholder="请选择关联库房"
                  aria-label="关联库房"
                  :disabled="saving || !form.deptName"
                  @change="handleWarehouseChange"
                >
                  <!-- 【修复】删除原来的 <el-option label="" value="" />：
                       它在下拉里渲染成一条空白选项（用户看到的“空数据”）。
                       未选择时由 placeholder「请选择关联库房」表示。 -->
                  <el-option
                    v-for="warehouse in warehouses"
                    :key="warehouse.code"
                    :label="warehouse.name"
                    :value="warehouse.name"
                  />
                </el-select>
              </label>
              <label>
                <span>目录状态</span>
                <el-select v-model.number="form.status" popper-class="spd-select-popper" aria-label="目录状态" :disabled="saving">
                  <el-option label="启用" :value="1" />
                  <el-option label="停用" :value="0" />
                </el-select>
              </label>
            </div>
          </section>

          <section class="product-dialog-section catalog-dialog-section" aria-labelledby="batch-product-heading">
            <h4 id="batch-product-heading">选择目录商品</h4>

            <div class="catalog-picker-toolbar">
              <el-input
                v-model="productKeyword"
                :placeholder="productSearching ? '正在搜索…' : '输入商品编码 / 名称 / 规格搜索医院目录'"
                aria-label="搜索目录商品"
                clearable
                :disabled="saving || !form.warehouseName"
                @input="handleProductSearch"
                @keyup.enter="handleProductSearch(productKeyword)"
              />
              <SpdButton
                label="全选/取消当前结果"
                tone="primary"
                :disabled="saving || !filteredProducts.length"
                @click="toggleAllFiltered"
              >
                <template #icon><Layers3 :size="16" /></template>
              </SpdButton>
              <strong class="catalog-picker-count" aria-live="polite">已选 {{ form.productCodes.length }} 项</strong>
            </div>

            <div class="catalog-product-options">
              <label
                v-for="product in filteredProducts"
                :key="product.productCode"
                class="catalog-product-option"
                :class="{ 'is-disabled': product.selectable === 0 }"
              >
                <input
                  v-model="form.productCodes"
                  type="checkbox"
                  :value="product.productCode"
                  :disabled="saving || product.selectable === 0 || (form.productCodes.length >= 500 && !form.productCodes.includes(product.productCode))"
                />
                <span class="catalog-product-code">{{ product.productCode }}</span>
                <span class="catalog-product-name">
                  {{ product.productName }}
                  <em v-if="product.selectable === 0" class="catalog-product-flag is-muted">未绑定库房</em>
                  <em v-else-if="product.maintained === 1" class="catalog-product-flag is-maintained">已维护</em>
                </span>
                <span class="catalog-product-spec">{{ product.specModel || '-' }}</span>
              </label>
              <p v-if="!filteredProducts.length" class="catalog-product-empty">
                该库房尚未绑定可维护的目录商品，请先在「库房 / 货位管理」中维护商品绑定
              </p>
            </div>
            <p class="catalog-product-hint">已存在目录会更新状态，已删除目录会恢复；单次最多维护 500 项。</p>
          </section>
        </div>
      </form>
    </template>

    <template #foot-hint>
      为一个科室库房一次维护多种可申领商品；已存在目录会更新状态，已删除目录会恢复；单次最多维护 500 项。
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" :disabled="saving" @click="emit('close')"></SpdButton>
      <SpdButton tone="primary" type="button" :disabled="saving || !form.productCodes.length" :loading="saving" @click="emit('save')">
        <template #icon><Save :size="16" /></template>
        {{ saving ? '正在保存...' : `保存 ${form.productCodes.length} 项目录` }}
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ===== 分区 ===== */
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

/* ===== 商品选择工具栏 ===== */
.catalog-picker-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.catalog-picker-toolbar .el-input {
  flex: 1 1 260px;
  min-width: 200px;
}

.catalog-picker-count {
  display: inline-flex;
  align-items: center;
  min-height: 30px;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary);
  font-size: var(--spd-font-size-sm);
  white-space: nowrap;
}

/* ===== 商品列表 ===== */
.catalog-product-options {
  max-height: 320px;
  overflow: auto;
  /* 只保留上下分隔线，避免「外框内又套一框」 */
  border-top: 1px solid var(--spd-p-border-subtle);
  border-bottom: 1px solid var(--spd-p-border-subtle);
}

.catalog-product-option {
  display: grid;
  grid-template-columns: 24px minmax(110px, 0.8fr) minmax(170px, 1.4fr) minmax(130px, 1fr);
  align-items: center;
  gap: 8px;
  min-height: 40px;
  padding: 6px 4px;
  color: var(--spd-p-text-secondary);
  cursor: pointer;
}

.catalog-product-option + .catalog-product-option {
  border-top: 1px solid var(--spd-p-border-subtle);
}

.catalog-product-option:hover {
  background: var(--spd-p-primary-bg);
}

.catalog-product-option input {
  width: 16px;
  height: 16px;
  accent-color: var(--spd-p-primary);
}

.catalog-product-code {
  color: var(--spd-p-primary);
  font-weight: 700;
}

.catalog-product-name {
  color: var(--spd-p-text);
  font-weight: 600;
}

.catalog-product-option.is-disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.catalog-product-flag {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: var(--spd-font-size-sm);
  font-style: normal;
  font-weight: 600;
  vertical-align: middle;
}

.catalog-product-flag.is-muted {
  background: var(--spd-p-bg-muted);
  color: var(--spd-p-text-muted);
}

.catalog-product-flag.is-maintained {
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary);
}

.catalog-product-spec {
  color: var(--spd-p-text-muted);
}

.catalog-product-empty {
  margin: 0;
  padding: 36px 12px;
  color: var(--spd-p-text-muted);
  text-align: center;
}

.catalog-product-hint {
  margin: 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

@media (max-width: 760px) {
  .catalog-product-option {
    grid-template-columns: 24px 110px 1fr;
  }

  .catalog-product-spec {
    display: none;
  }
}
</style>
