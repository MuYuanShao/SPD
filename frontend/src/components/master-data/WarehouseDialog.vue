<script setup lang="ts">
/**
 * WarehouseDialog — 新增 / 编辑库房弹窗
 * =====================================================================
 * 【全系统标准弹窗模板 · 样板间之一】
 *   外壳：components/common/BaseModal.vue（弹窗外壳唯一来源）
 *   内容层：styles/components/spd-modal-template.css 的标准类
 *          （.spd-modal-split / .spd-modal-form / .spd-modal-table）
 *
 * 【本次修复的用户反馈】
 *   1. 「输入框还是双层的边框」
 *      → 原 .warehouse-product-picker 是一个**带 1px 边框 + 12px 圆角 + 阴影**的卡片，
 *        把里面的 .warehouse-product-search（本身也有 1px 边框）再套一层，
 *        形成「框套框」；表单区的原生 input 又各自描边。
 *      现在：picker 卡片**去掉外框与阴影**，控件全部走标准令牌，
 *        每个控件只有单层描边。
 *   2. 「表头颜色还没变」
 *      → 原 .warehouse-product-table thead th 是
 *        `linear-gradient(135deg, rgb(74,90,102))`（深灰实底 + 白字），
 *        与标准要求的「浅灰表头 + 深色加粗字」不符。
 *      现在：改用 .spd-modal-table 的标准表头（--spd-p-table-head-bg = #F5F7FA + 700 字重）。
 *   3. 取消斑马纹：tbody 全部纯白，仅保留 Hover 高亮。
 *   4. 必填星号红色、控件高度 34px（与全局筛选栏一致）。
 */
import { computed, ref, watch } from 'vue'
import { Check, CheckSquare, Search, Square } from '@lucide/vue'
import type {
  CampusOption,
  WarehouseDepartmentOption,
  WarehousePayload,
  WarehouseProductOption
} from '../../api/masterData'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

const props = defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: WarehousePayload
  campusOptions: CampusOption[]
  departmentOptions: WarehouseDepartmentOption[]
  productOptions: WarehouseProductOption[]
  productsLoading: boolean
}>()

const WAREHOUSE_TYPES = ['一级库', '二级库', '三级库'] as const

const productKeyword = ref('')

const warehouseTypeOptions = computed(() => {
  const current = props.form.warehouseType?.trim()
  if (current && !WAREHOUSE_TYPES.includes(current as (typeof WAREHOUSE_TYPES)[number])) {
    return [...WAREHOUSE_TYPES, current]
  }
  return WAREHOUSE_TYPES
})

const filteredProducts = computed(() => {
  const keyword = productKeyword.value.trim().toLowerCase()
  if (!keyword) return props.productOptions
  return props.productOptions.filter((product) =>
    [product.productCode, product.productName, product.specModel]
      .some((value) => String(value ?? '').toLowerCase().includes(keyword))
  )
})

watch(() => props.open, (open) => {
  if (open) {
    productKeyword.value = ''
  }
})

const emit = defineEmits<{
  close: []
  save: []
}>()

/**
 * 关联科室选择。
 *
 * 【为什么不能只绑 deptName】
 *   父组件 saveWarehouse 的校验是
 *   「二级库、三级库和科室库必须从有效科室列表中选择关联科室」，
 *   它检查的是 **deptCode**，不是 deptName。
 *   原实现用自定义下拉面板的 pickDepartment 同时写 deptCode + deptName；
 *   改用 el-select 后必须保持这个联动，否则二级库/三级库永远保存失败。
 *
 * 【实现】
 *   el-select 绑定 deptCode（稳定标识），
 *   通过 change 事件把 deptName 一并写回，保证两个字段始终一致。
 */
function onDepartmentChange(deptCode: string) {
  const dept = props.departmentOptions.find((item) => item.deptCode === deptCode)
  props.form.deptCode = deptCode
  props.form.deptName = dept ? dept.deptName : ''
}

function toggleAllFiltered() {
  const filteredCodes = filteredProducts.value.map((product) => product.productCode)
  const selected = new Set(props.form.productCodes)
  const allSelected = filteredCodes.length > 0 && filteredCodes.every((code) => selected.has(code))
  filteredCodes.forEach((code) => {
    if (allSelected) selected.delete(code)
    else if (selected.size < 500) selected.add(code)
  })
  props.form.productCodes = [...selected]
}

const isAllFilteredSelected = computed(() => {
  const codes = filteredProducts.value.map((p) => p.productCode)
  if (!codes.length) return false
  const selected = new Set(props.form.productCodes)
  return codes.every((code) => selected.has(code))
})

function isProductSelected(code: string): boolean {
  return props.form.productCodes.includes(code)
}

function toggleProduct(code: string) {
  if (isProductSelected(code)) {
    props.form.productCodes = props.form.productCodes.filter((c) => c !== code)
  } else if (props.form.productCodes.length < 500) {
    props.form.productCodes = [...props.form.productCodes, code]
  }
}
</script>

<template>
  <BaseModal
    :open="open"
    size="xl"
    :body-max-height="'78vh'"
    :body-flex="true"
    :title="mode === 'create' ? '新增库房' : '编辑库房'"
    subtitle="库房 / 货位管理"
    @close="emit('close')"
  >
    <template #status>
      <span v-if="mode === 'edit'" class="warehouse-dialog-editing-tag">正在编辑</span>
    </template>

    <template #body>
      <form class="warehouse-dialog-form" @submit.prevent="emit('save')">
        <!-- 【标准两段式】表单在上、列表在下 -->
        <div class="spd-modal-split">
          <div class="spd-modal-split__form">
            <div class="spd-modal-form warehouse-dialog-form-grid">
              <label class="field-cell">
                <span>库房编码 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-input
                  v-model.trim="form.warehouseCode"
                  :readonly="mode === 'edit'"
                  placeholder="请输入库房编码"
                  aria-label="库房编码"
                  clearable
                />
              </label>
              <label class="field-cell">
                <span>库房名称 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-input
                  v-model.trim="form.warehouseName"
                  placeholder="请输入库房名称"
                  aria-label="库房名称"
                  clearable
                />
              </label>
              <label class="field-cell">
                <span>库房类型 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-select
                  v-model.trim="form.warehouseType"
                  popper-class="spd-select-popper"
                  placeholder="请选择库房类型"
                  aria-label="库房类型"
                >
                  <el-option
                    v-for="type in warehouseTypeOptions"
                    :key="type"
                    :label="type"
                    :value="type"
                  />
                </el-select>
              </label>
              <label class="field-cell">
                <span>所属院区 <b class="required-mark" aria-hidden="true">*</b></span>
                <el-select
                  v-model.trim="form.campusName"
                  popper-class="spd-select-popper"
                  placeholder="请选择院区"
                  aria-label="所属院区"
                >
                  <el-option
                    v-for="campus in campusOptions"
                    :key="campus.code"
                    :label="campus.name"
                    :value="campus.name"
                  />
                </el-select>
              </label>
              <label class="field-cell">
                <span>关联科室</span>
                <!-- 【Element 标准组件】用 el-select 选择科室，
                     不使用任何自定义非标下拉框。
                     绑定 deptCode（稳定标识），change 时同步写回 deptName。 -->
                <el-select
                  :model-value="form.deptCode ?? ''"
                  popper-class="spd-select-popper"
                  filterable
                  allow-create
                  default-first-option
                  reserve-keyword
                  clearable
                  placeholder="请选择关联科室"
                  aria-label="关联科室"
                  @change="onDepartmentChange"
                >
                  <el-option
                    v-for="dept in departmentOptions"
                    :key="dept.deptCode"
                    :label="dept.deptName"
                    :value="dept.deptCode"
                  >
                    <div class="dept-option">
                      <span class="dept-name">{{ dept.deptName }}</span>
                      <span class="dept-code">{{ dept.deptCode }}</span>
                    </div>
                  </el-option>
                </el-select>
              </label>
              <label class="field-cell">
                <span>库房状态</span>
                <el-select
                  v-model.number="form.status"
                  popper-class="spd-select-popper"
                  aria-label="库房状态"
                >
                  <el-option label="启用" :value="1" />
                  <el-option label="停用" :value="0" />
                </el-select>
              </label>
              <label class="field-cell">
                <span>是否参与统计</span>
                <el-select
                  v-model="form.participateStats"
                  popper-class="spd-select-popper"
                  aria-label="是否参与统计"
                >
                  <el-option label="参与" :value="true" />
                  <el-option label="不参与" :value="false" />
                </el-select>
              </label>
              <label class="field-cell">
                <span>允许收货</span>
                <el-select
                  v-model="form.receivingEnabled"
                  popper-class="spd-select-popper"
                  aria-label="是否允许收货"
                >
                  <el-option label="允许" :value="true" />
                  <el-option label="不允许" :value="false" />
                </el-select>
              </label>
              <label class="field-cell">
                <span>统计分类</span>
                <el-input
                  v-model.trim="form.statsCategories"
                  placeholder="耗材、试剂、高值"
                  aria-label="统计分类"
                  clearable
                />
              </label>
            </div>
          </div>

          <!-- 【商品绑定】列表在下 -->
          <div class="spd-modal-split__table">
            <div class="warehouse-product-picker">
              <div class="warehouse-product-toolbar">
                <div class="warehouse-product-toolbar-text">
                  <strong>商品绑定</strong>
                  <span>选择该库房允许管理的商品，可按编码、名称或规格搜索</span>
                </div>
                <div class="warehouse-product-toolbar-right">
                  <span class="warehouse-product-counter">
                    已选 <b>{{ form.productCodes.length }}</b> / 500 项
                  </span>
                </div>
              </div>

              <div class="warehouse-product-controls">
                <el-input
                  v-model.trim="productKeyword"
                  class="warehouse-product-search"
                  placeholder="搜索商品编码、名称或规格"
                  aria-label="搜索商品编码、名称或规格"
                  clearable
                >
                  <template #prefix><Search :size="16" /></template>
                </el-input>
                <SpdButton
                  tone="primary"
                  :disabled="productsLoading || !filteredProducts.length"
                  @click="toggleAllFiltered"
                >
                  <template #icon><component :is="isAllFilteredSelected ? CheckSquare : Square" :size="16" /></template>
                  {{ isAllFilteredSelected ? '取消当前结果' : '全选当前结果' }}
                </SpdButton>
              </div>

              <div class="warehouse-product-options-wrap">
                <table v-if="filteredProducts.length" class="spd-modal-table warehouse-product-table">
                  <thead>
                    <tr>
                      <th class="col-check">选择</th>
                      <th>商品编码</th>
                      <th>商品名称</th>
                      <th>规格型号</th>
                      <th class="col-unit">单位</th>
                      <th class="col-qty">可选数量</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="product in filteredProducts"
                      :key="product.productCode"
                      class="warehouse-product-row"
                      :class="{ selected: isProductSelected(product.productCode) }"
                      @click="toggleProduct(product.productCode)"
                    >
                      <td class="col-check">
                        <span class="check-box" :class="{ on: isProductSelected(product.productCode) }">
                          <Check v-if="isProductSelected(product.productCode)" :size="12" />
                        </span>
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
                        <span v-else class="product-qty-none">-</span>
                      </td>
                    </tr>
                  </tbody>
                </table>
                <p v-else-if="productsLoading" class="warehouse-product-empty">正在加载可用商品...</p>
                <p v-else class="warehouse-product-empty">没有匹配的可用商品</p>
              </div>
              <p class="warehouse-product-hint">商品绑定可后续编辑，单个库房最多绑定 500 项。</p>
            </div>
          </div>
        </div>
      </form>
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" @click="emit('close')"></SpdButton>
      <SpdButton label="保存" tone="success" type="button" @click="emit('save')">
        <template #icon><Check :size="16" /></template>
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ============================================================
   本文件只描述**内容层**的补充样式。
   表单控件 / 列表表头 / 行底色 / 两段式布局 / 必填星号
   全部来自全局 styles/components/spd-modal-template.css，
   弹窗外壳来自 components/common/BaseModal.vue。
   ============================================================ */

.warehouse-dialog-editing-tag {
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--spd-p-primary-bg);
  border: 1px solid var(--spd-p-primary-border);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  color: var(--spd-p-primary);
}

.warehouse-dialog-form {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

/* 表单区：三列栅格
   【注意】.spd-modal-form 默认是 flex 列容器（label 纵向排列），
   这里需要**多列**排布，因此显式覆盖 display 为 grid。
   显式写出来（而不是靠 scoped 权重碰巧压过），
   避免以后有人调整 .spd-modal-form 时这里悄悄变形。 */
.warehouse-dialog-form-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px 18px;
  align-content: start;
}

@media (max-width: 1100px) {
  .warehouse-dialog-form-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 720px) {
  .warehouse-dialog-form-grid {
    grid-template-columns: 1fr;
  }
}

/* 科室下拉项：名称 + 编码 */
.dept-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-width: 0;
}

.dept-option > * {
  min-width: 0;
  overflow-wrap: anywhere;
}

.dept-option .dept-name {
  color: var(--spd-p-text);
  font-weight: 600;
}

.dept-option .dept-code {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

/* ============================================================
   商品绑定区
   ============================================================
   【关键 · 去掉「框套框」】
   旧写法给 .warehouse-product-picker 加了
   `1px 边框 + 12px 圆角 + 阴影`，
   把里面的搜索框（本身也有 1px 边框）再套进一层边框里，
   形成用户反馈的「输入框双层边框」。
   现在 picker 本身**不画外框、不加阴影**，
   只靠工具条底色与分隔线划分区块，控件保持单层描边。 */
.warehouse-product-picker {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  margin: 0;
  border: 0;
  border-radius: 0;
  background: var(--spd-p-bg);
  overflow: hidden;
  box-shadow: none;
}

.warehouse-product-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 0 12px;
}

.warehouse-product-toolbar-text {
  display: grid;
  gap: 3px;
}

.warehouse-product-toolbar-text strong {
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.warehouse-product-toolbar-text span {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.warehouse-product-counter {
  padding: 4px 12px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--spd-p-info) 12%, transparent);
  color: var(--spd-p-primary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  white-space: nowrap;
}

.warehouse-product-counter b {
  font-weight: 700;
  color: var(--spd-p-primary);
}

/* 搜索栏：控件本身单层描边（走 .spd-modal-form / el-input 标准令牌） */
.warehouse-product-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 0 10px;
}

.warehouse-product-search {
  flex: 1;
  min-width: 200px;
}

/* ============================================================
   商品表格
   ============================================================
   表头 / 行底色 / Hover 全部由 .spd-modal-table 提供：
     表头 = --spd-p-table-head-bg (#F5F7FA) + 700 字重 + 深色字
     行底 = 纯白，**取消斑马纹**
     Hover = 主色浅底高亮 */
.warehouse-product-table {
  min-width: 620px;
}

.warehouse-product-table .col-check {
  width: 72px;
  text-align: center;
}

.warehouse-product-table .col-unit {
  width: 80px;
  text-align: center;
}

.warehouse-product-table .col-qty {
  width: 96px;
  text-align: center;
}

.warehouse-product-table tbody td {
  padding: 8px 14px;
  vertical-align: middle;
}

.warehouse-product-table tbody tr {
  cursor: pointer;
}

/* 选中行：与 Hover 高亮区分开（选中态更明确） */
.warehouse-product-table tbody tr.selected td {
  background: color-mix(in srgb, var(--spd-p-primary) 10%, var(--spd-p-bg));
}

.check-box {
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
}

.check-box.on {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  border-color: transparent;
  color: var(--spd-p-bg);
}

.product-code {
  color: var(--spd-p-primary);
  font-weight: 700;
}

.product-name {
  color: var(--spd-p-text);
  font-weight: 600;
}

.product-spec {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.product-unit {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--spd-p-primary) 12%, transparent);
  color: var(--spd-p-primary-hover);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.product-qty-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 32px;
  padding: 1px 8px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--spd-p-success) 12%, transparent);
  color: var(--spd-p-success-text);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.product-qty-badge.zero {
  background: color-mix(in srgb, var(--spd-p-warning) 12%, transparent);
  color: var(--spd-p-warning-text);
}

.product-qty-none {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-base);
}

.warehouse-product-empty {
  margin: 0;
  padding: 32px 16px;
  color: var(--spd-p-text-secondary);
  text-align: center;
}

.warehouse-product-hint {
  margin: 0;
  padding: 8px 0 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

@media (max-width: 720px) {
  .warehouse-product-controls {
    align-items: stretch;
    flex-wrap: wrap;
  }

  .warehouse-product-search {
    flex-basis: 100%;
  }
}
</style>
