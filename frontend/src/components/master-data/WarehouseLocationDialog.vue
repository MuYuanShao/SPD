<script setup lang="ts">
/**
 * WarehouseLocationDialog — 库房货位维护弹窗
 * =====================================================================
 * 【本组件是全系统标准弹窗模板的样板间】
 *   它使用全站唯一的外壳组件 BaseModal，
 *   内容层使用 styles/components/spd-modal-template.css 的标准类
 *   （.spd-modal-split / .spd-modal-form / .spd-modal-table）。
 *
 *   后续任何页面要新增「新增 / 编辑 / 详情」弹窗时，
 *   照抄本文件的结构即可：
 *     <BaseModal :open="open" width="800px" title="…" subtitle="…">
 *       <template #body>
 *         <div class="spd-modal-split">
 *           <div class="spd-modal-split__form">
 *             <div class="spd-modal-form"> …表单项… </div>
 *           </div>
 *           <div class="spd-modal-split__table">
 *             <table class="spd-modal-table"> … </table>
 *           </div>
 *         </div>
 *       </template>
 *       <template #footer> …操作按钮… </template>
 *     </BaseModal>
 *
 * 【规格来源（用户诉求）】
 *   1. 弹窗绝对居中，固定标准宽度 800px，超出内容内部滚动；
 *   2. Header 干净整洁：统一标题 + 右上角无边框关闭按钮；
 *   3. 布局「表单在上、列表在下」；
 *   4. 彻底消除双层边框（控件单层描边，祖先容器不再描边）；
 *   5. 必填星号强制红色；
 *   6. 全部使用 Element 标准组件（el-select / el-input / el-date-picker），
 *      不使用任何自定义非标下拉框；
 *   7. 控件高度与全局筛选栏一致（--spd-p-field-height = 34px）；
 *   8. 内嵌列表精简到 6 列、浅灰表头加粗、纯白行底、取消斑马纹、
 *      保留 Hover 行高亮。
 */
import { computed, ref, watch } from 'vue'
import { Pencil, Save, Search, Trash2 } from '@lucide/vue'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../common/SpdStatusChip.vue'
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

const LOCATION_TYPES = ['整件货位', '散货货位', '试剂货位'] as const

/**
 * 货位类型状态条色调。
 *
 * 【为什么要用 SpdStatusChip】
 *   原来这里自绘了一个 `.type-chip` 胶囊徽标（border-radius: 999px），
 *   与全站唯一的状态条实现 SpdStatusChip（4px 圆角 / 24px 高 / 1px 边框）
 *   完全不同形，密集表格里两排状态条对不齐。
 *   现在直接改用共享的 SpdStatusChip，几何与配色全部走令牌，
 *   与「医院目录」等标准页的状态条完全一致。
 *
 * 色调映射（与语义保持一致）：
 *   整件货位 → primary（常规整箱存放）
 *   散货货位 → warning（拆零存放，需要更醒目的辨识）
 *   试剂货位 → info（试剂类，通常有冷链等特殊要求）
 */
function locationTypeChipTone(type?: string): SpdStatusChipTone {
  const map: Record<string, SpdStatusChipTone> = {
    整件货位: 'primary',
    散货货位: 'warning',
    试剂货位: 'info'
  }
  return map[String(type ?? '').trim()] ?? 'neutral'
}

const notify = useNotify()

const productResultsOpen = ref(false)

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

watch(() => props.open, (open) => {
  if (open) {
    productResultsOpen.value = false
  }
})

function searchProducts() {
  productResultsOpen.value = true
}

function pickProduct(product: WarehouseProductOption) {
  props.form.productCode = product.productCode
  productResultsOpen.value = false
}

const emit = defineEmits<{
  close: []
  edit: [row: WarehouseLocation]
  save: []
  remove: [row: WarehouseLocation]
}>()

/**
 * 「保存货位」按钮。
 *
 * 【原问题：点了没反应】
 *   表单里的「货位编码」带 HTML5 `required`，
 *   浏览器原生校验会**静默阻止** submit 事件 → @submit.prevent 根本不触发
 *   → 父组件的 save 处理器永远收不到事件 → 用户看不到任何提示。
 *
 * 【现在的做法】
 *   提交前先在组件内做一次轻量校验，缺字段时用 notify.warning 直接提示；
 *   校验通过再 emit('save')。这样两条链路都有明确反馈。
 *
 * 【刷新链路】
 *   「刷新」按钮已按用户要求删除。保存成功后由父组件
 *   （useOrganizationMasterData.saveWarehouseLocation）重新加载货位列表，
 *   因此列表会自动刷新，用户无需手动点「刷新」。
 */
function handleSubmit() {
  if (!String(props.form.locationCode ?? '').trim()) {
    notify.warning('请先填写货位编码')
    return
  }
  if (!String(props.form.locationType ?? '').trim()) {
    notify.warning('请先选择货位类型')
    return
  }
  emit('save')
}
</script>

<template>
  <BaseModal
    :open="open"
    width="800px"
    :body-max-height="'72vh'"
    :body-flex="true"
    :title="editingId == null ? '新增货位' : '编辑货位'"
    :subtitle="`库房 / 货位管理 · ${warehouse?.name || '-'} · ${warehouse?.code || '-'}`"
    :loading="saving"
    @close="emit('close')"
  >
    <template #body>
      <!-- 【标准两段式】表单在上、列表在下 -->
      <div class="spd-modal-split">
        <div class="spd-modal-split__form">
          <div class="spd-modal-section-title">
            {{ editingId == null ? '新增货位' : '编辑货位' }}
          </div>
          <div class="spd-modal-form">
            <label>
              <span>货位编码 <b class="required-mark" aria-hidden="true">*</b></span>
              <el-input
                v-model.trim="form.locationCode"
                placeholder="如：A-01-01-01"
                aria-label="货位编码"
                clearable
              />
            </label>
            <label>
              <span>货位类型 <b class="required-mark" aria-hidden="true">*</b></span>
              <el-select
                v-model.trim="form.locationType"
                popper-class="spd-select-popper"
                placeholder="请选择货位类型"
                aria-label="货位类型"
              >
                <el-option
                  v-for="type in locationTypeOptions"
                  :key="type"
                  :label="type"
                  :value="type"
                />
              </el-select>
            </label>
            <label>
              <span>容量上限</span>
              <el-input
                v-model="form.capacityLimit"
                type="number"
                :min="0"
                :step="0.0001"
                placeholder="可选"
                aria-label="容量上限"
              />
            </label>
            <label class="location-product-field">
              <span>固定商品编码</span>
              <!-- 【Element 标准组件】用 el-input + el-select 组合做商品检索，
                   不使用任何自定义非标下拉框。 -->
              <el-select
                v-model.trim="form.productCode"
                popper-class="spd-select-popper"
                filterable
                allow-create
                default-first-option
                reserve-keyword
                clearable
                placeholder="输入编码或名称检索医院目录"
                aria-label="固定商品编码"
                @visible-change="(visible: boolean) => { if (visible) productResultsOpen = true }"
              >
                <el-option
                  v-for="product in filteredProducts"
                  :key="product.productCode"
                  :label="`${product.productCode} ${product.productName}`"
                  :value="product.productCode"
                >
                  <div class="product-option">
                    <span class="product-code">{{ product.productCode }}</span>
                    <span class="product-name">{{ product.productName }}</span>
                    <span class="product-spec">{{ product.specModel || '-' }}</span>
                  </div>
                </el-option>
              </el-select>
            </label>
            <label>
              <span>状态</span>
              <el-select
                v-model.number="form.status"
                popper-class="spd-select-popper"
                aria-label="货位状态"
              >
                <el-option label="启用" :value="1" />
                <el-option label="停用" :value="0" />
              </el-select>
            </label>
          </div>
        </div>

        <!-- 【内嵌列表 · 精简到 6 列】 -->
        <div class="spd-modal-split__table">
          <div class="warehouse-location-tools">
            <strong>货位明细</strong>
            <span class="warehouse-location-count">{{ rows.length }} 个货位</span>
            <!-- 「刷新」按钮已删除：保存货位成功后父组件会自动重新加载货位列表 -->
          </div>
          <table class="spd-modal-table warehouse-location-table">
            <thead>
              <tr>
                <th>货位编码</th>
                <th>货位类型</th>
                <th class="col-num">容量上限</th>
                <th>固定商品</th>
                <th>状态</th>
                <th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading">
                <td colspan="6" class="approval-empty">正在加载...</td>
              </tr>
              <tr v-else-if="!rows.length">
                <td colspan="6" class="approval-empty">暂无货位，请先新增</td>
              </tr>
              <template v-else>
                <tr v-for="row in rows" :key="row.locationId">
                  <td>{{ row.locationCode }}</td>
                  <td>
                    <SpdStatusChip
                      :tone="locationTypeChipTone(row.locationType)"
                      :label="row.locationType || '-'"
                    />
                  </td>
                  <td class="col-num">{{ row.capacityLimit ?? '-' }}</td>
                  <td>
                    <span class="cell-product-code">{{ row.productCode || '-' }}</span>
                    <span v-if="row.productName" class="cell-product-name">{{ row.productName }}</span>
                  </td>
                  <td>
                    <SpdStatusChip
                      :tone="row.status !== 1 ? 'warning' : 'success'"
                      :label="row.statusLabel"
                    />
                  </td>
                  <td class="col-actions warehouse-action-cell">
                    <div class="warehouse-action-inner">
                      <button
                        type="button"
                        class="warehouse-table-btn warehouse-table-btn-edit"
                        @click="emit('edit', row)"
                      >
                        <Pencil :size="14" />
                        编辑
                      </button>
                      <button
                        type="button"
                        class="warehouse-table-btn warehouse-table-btn-danger"
                        @click="emit('remove', row)"
                      >
                        <Trash2 :size="14" />
                        删除
                      </button>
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
      <SpdButton tone="primary" type="button" :disabled="saving" :loading="saving" @click="handleSubmit">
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

/* ---------- 商品检索下拉项：编码 / 名称 / 规格 三列 ---------- */
.product-option {
  display: grid;
  grid-template-columns: minmax(96px, 0.8fr) minmax(140px, 1.2fr) minmax(96px, 1fr);
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.product-option > * {
  min-width: 0;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.product-option .product-code {
  color: var(--spd-p-primary);
  font-weight: 700;
}

.product-option .product-name {
  color: var(--spd-p-text);
}

.product-option .product-spec {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

/* ---------- 列表工具条 ---------- */
.warehouse-location-tools {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 0 10px;
}

.warehouse-location-tools strong {
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  color: var(--spd-p-text);
}

.warehouse-location-count {
  padding: 2px 10px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--spd-p-info) 12%, transparent);
  color: var(--spd-p-primary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  margin-right: auto;
}

/* ---------- 表格补充列样式 ---------- */
.warehouse-location-table {
  min-width: 640px;
}

.warehouse-location-table .col-num {
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  white-space: nowrap;
}

.warehouse-location-table .col-actions {
  text-align: center;
  white-space: nowrap;
}

/* 「固定商品」列：编码 + 名称 两行显示（列数精简后仍要能看出商品） */
.cell-product-code {
  display: block;
  color: var(--spd-p-primary);
  font-weight: 600;
}

.cell-product-name {
  display: block;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

/* ============================================================
   Row action buttons (in table)
   ============================================================
   【关键】td 必须保持默认的 table-cell 布局（不能改成 inline-flex）：
   td 一旦脱离表格行的匿名单元格布局，行高就不再由它参与计算，
   兄弟列文字换行变高时，操作列的高度不会跟着变高，
   按钮会被挤到上一行 / 下一行之间。
   这里用内部 flex 容器把按钮排成一行并垂直居中。 */
.warehouse-action-cell {
  display: table-cell;
  vertical-align: middle !important;
}

.warehouse-action-cell .warehouse-action-inner {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  flex-wrap: nowrap;
  min-height: 28px;
}

.warehouse-table-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 28px;
  padding: 3px 12px;
  border: 1px solid transparent;
  border-radius: 8px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  cursor: pointer;
  transition: background 0.18s, transform 0.18s, box-shadow 0.18s, color 0.18s;
  font-family: inherit;
}

.warehouse-table-btn:hover {
  transform: translateY(-1px);
}

.warehouse-table-btn-edit {
  background: color-mix(in srgb, var(--spd-p-info) 12%, transparent);
  color: var(--spd-p-primary);
  border-color: color-mix(in srgb, var(--spd-p-info) 20%, transparent);
}

.warehouse-table-btn-edit:hover {
  background: linear-gradient(135deg, var(--spd-p-primary), var(--spd-p-primary-strong));
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.warehouse-table-btn-danger {
  background: color-mix(in srgb, var(--spd-p-danger) 12%, transparent);
  color: var(--spd-p-danger);
  border-color: color-mix(in srgb, var(--spd-p-danger) 20%, transparent);
}

.warehouse-table-btn-danger:hover {
  background: linear-gradient(135deg, var(--spd-p-danger), var(--spd-p-danger));
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}
</style>
