<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Save } from '@lucide/vue'
import type {
  DepartmentWarehouseCatalogPayload,
  DepartmentWarehouseRelation
} from '../../api/masterData'
import type { ClosureOptions } from '../../api/operationalClosure'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

const props = defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: DepartmentWarehouseCatalogPayload
  options: ClosureOptions
  warehouses: DepartmentWarehouseRelation[]
  saving?: boolean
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

watch(
  () => props.open,
  (open) => {
    if (open) {
      productSearching.value = false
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

/** 科室：本地过滤即可（科室数量有限） */
const filteredDepartments = computed(() => props.options.departments)

/** 商品：由后端按关键词过滤后回填 */
const filteredProducts = computed(() => props.options.products)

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
</script>

<template>
  <BaseModal
    :open="open"
    size="lg"
    :title="mode === 'create' ? '新增目录关系' : '编辑目录关系'"
    subtitle="科室库房目录"
    :loading="saving"
    @close="!saving && emit('close')"
  >
    <template #body>
      <form class="product-dialog-form" @submit.prevent="emit('save')">
        <div class="product-dialog-scroll">
          <section class="product-dialog-section catalog-dialog-section" aria-labelledby="catalog-scope-heading">
            <h4 id="catalog-scope-heading">申领范围</h4>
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
                <small class="catalog-field-hint">科室选项来自科室管理档案</small>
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
                  <!-- 【修复】原来这里有一条 <el-option label="" value="" />，
                       它在下拉里渲染成一条「空白选项」（用户看到的“空数据”）。
                       这里删除；未选择时由 placeholder「请选择关联库房」表示。 -->
                  <el-option
                    v-for="warehouse in warehouses"
                    :key="warehouse.code"
                    :label="warehouse.name"
                    :value="warehouse.name"
                  />
                </el-select>
                <small class="catalog-field-hint">库房列表直接来自科室管理中的科室库房关联关系</small>
              </label>
            </div>
          </section>

          <section class="product-dialog-section catalog-dialog-section" aria-labelledby="catalog-product-heading">
            <h4 id="catalog-product-heading">目录商品</h4>
            <div class="supplier-form-grid compact">
              <label class="catalog-product-field">
                <span>商品 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-select
                  v-model="form.productCode"
                  filterable
                  remote
                  :remote-method="handleProductSearch"
                  :loading="productSearching"
                  popper-class="spd-select-popper"
                  placeholder="输入商品编码 / 名称 / 规格搜索"
                  aria-label="目录商品"
                  :disabled="saving || !form.warehouseName"
                >
                  <el-option
                    v-for="product in filteredProducts"
                    :key="product.productCode"
                    :label="`${product.productCode} - ${product.productName}（${product.specModel || '-'}）`"
                    :value="product.productCode"
                    :disabled="product.selectable === 0"
                  />
                </el-select>
                <small class="catalog-field-hint">未绑定库房或已维护的商品不可选</small>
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
        </div>
      </form>
    </template>

    <template #foot-hint>
      设置科室在指定关联库房下可以申领的商品
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" :disabled="saving" @click="emit('close')"></SpdButton>
      <SpdButton tone="primary" type="button" :disabled="saving" :loading="saving" @click="emit('save')">
        <template #icon><Save :size="16" /></template>
        {{ saving ? '保存中...' : (mode === 'create' ? '创建目录' : '保存修改') }}
      </SpdButton>
    </template>
  </BaseModal>
</template>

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
