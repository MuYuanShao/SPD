<script setup lang="ts">
/**
 * QuotaSafetyDialog — 定数包安全量「新增 / 维护」弹窗
 * =====================================================================
 * 【本组件是全系统标准弹窗模板的样板间之一】
 *   外壳：components/common/BaseModal.vue（全站唯一弹窗外壳）
 *   内容层：styles/components/spd-modal-template.css 的标准类
 *           （.spd-modal-split / .spd-modal-form / .spd-modal-table）
 *
 * 【本次标准化改造要点（用户诉求）】
 *   1. 弹窗外壳改为标准 BaseModal（绝对居中 + 浅色渐变头 + 深色粗标题 +
 *      3px 主色竖条 + 无边框关闭按钮 + 纯白底部操作条）；
 *   2. 「关联库房」从**自绘下拉浮层**改为 Element Plus 标准 <el-select>
 *      （单层描边，彻底消除「框中框」与图标落在框外的问题）；
 *   3. 安全上下限改用标准 <el-input-number>，控件高度与全站筛选栏一致；
 *   4. 必填项加**红色星号**（.required-mark）；
 *   5. 定数包目录的筛选按钮「搜索」不再单独占一行 —— 改用标准
 *      <SpdFilterBar>，按钮落在字段栅格右侧的独立操作区；
 *   6. 内嵌列表沿用 .spd-modal-table（浅灰表头 + 纯白行 + 去斑马纹 +
 *      保留 Hover 高亮），分页改用标准 <MdPagination>。
 * =====================================================================
 */
import { computed, ref, watch } from 'vue'
import { Check, Search } from '@lucide/vue'
import { formatStatusText } from '../../utils/chineseDisplay'
import BaseModal from '../common/BaseModal.vue'
import MdPagination from '../master-data/MdPagination.vue'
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

/**
 * 已选库房的下拉列表项。
 *
 * 【为什么要自己做 label 而不是直接用 name】
 *   el-option 的 label 必须是**纯文本**（用于过滤与回显），
 *   科室信息要用「一格两行」展示就只能放在 #default 插槽里；
 *   而过滤时 el-select 拿的是 label，因此这里把「库房名 + 科室」
 *   拼成 label，既能过滤又能回显完整信息。
 */
const warehouseOptions = computed(() =>
  props.warehouses
    .filter((warehouse) => warehouse.name)
    .map((warehouse) => ({
      value: warehouse.name,
      label: warehouse.dept && warehouse.dept !== '-'
        ? `${warehouse.name}（${warehouse.dept}）`
        : warehouse.name,
      warehouse
    }))
)

/** 当前选中的库房（用于在下拉里回显科室副信息） */
const selectedWarehouse = computed(
  () => props.warehouses.find((warehouse) => warehouse.name === props.safetyForm.warehouseName) ?? null
)

/** 目录筛选是否已填条件（用于禁用「重置」） */
const hasCatalogQuery = computed(() =>
  ['templateCode', 'templateName', 'deptName', 'productName'].some((key) =>
    String((props.catalogQuery as Record<string, unknown>)[key] ?? '').trim()
  )
)

/** 目录筛选：回第一页并触发刷新 */
function searchCatalog() {
  emit('change-page', 1)
}

/** 目录筛选：清空条件并回第一页 */
function resetCatalogQuery() {
  props.catalogQuery.templateCode = ''
  props.catalogQuery.templateName = ''
  props.catalogQuery.deptName = ''
  props.catalogQuery.productName = ''
  emit('change-page', 1)
}

/** 选择库房（标准 el-select 选中回调） */
function handleWarehouseChange(name: string) {
  const hit = props.warehouses.find((warehouse) => warehouse.name === name)
  if (hit) emit('select-warehouse', hit)
}

// 弹窗打开 / 切换模式时，目录筛选分页回到第一页
watch(
  () => props.mode,
  () => {
    emit('change-page', 1)
  }
)
</script>

<template>
  <BaseModal
    :open="true"
    :title="mode === 'create' ? '新增科室安全量' : '编辑科室安全量'"
    subtitle="定数安全量"
    width="1080px"
    body-max-height="78vh"
    body-flex
    cancel-text="取消"
    :confirm-text="mode === 'create' ? '保存安全量' : '保存修改'"
    @close="emit('close')"
    @confirm="emit('submit')"
  >
    <template #status>
      <span v-if="mode !== 'create'" class="qs-dialog-tag">编辑模式</span>
    </template>

    <template #body>
      <!-- 【标准两段式】表单 / 筛选在上，列表在下 -->
      <div class="spd-modal-split">
        <div class="spd-modal-split__form">
          <div class="spd-modal-section-title">安全量设置</div>
          <div class="spd-modal-form-grid">
            <label class="spd-modal-form-grid__full">
              <span>定数包（先选择）</span>
              <el-input
                :model-value="safetyForm.templateCode ? `${safetyForm.templateCode} / ${safetyForm.productCode}` : ''"
                readonly
                placeholder="在下方定数包目录中选择一条"
                aria-label="已选定数包"
              />
            </label>

            <label class="spd-modal-form-grid__full">
              <span>关联库房 <b class="required-mark" aria-hidden="true">*</b></span>
              <!-- 【Element 标准组件】用 el-select + filterable 做库房检索，
                   不再使用自绘下拉浮层（避免「框中框」与图标落在框外）。 -->
              <el-select
                v-model="safetyForm.warehouseName"
                popper-class="spd-select-popper"
                filterable
                clearable
                placeholder="输入库房名称检索"
                aria-label="关联库房"
                @change="handleWarehouseChange"
              >
                <el-option
                  v-for="option in warehouseOptions"
                  :key="option.value"
                  :label="option.label"
                  :value="option.value"
                >
                  <div class="qs-warehouse-option">
                    <span class="qs-warehouse-option__name">{{ option.warehouse.name }}</span>
                    <span class="qs-warehouse-option__dept">
                      {{ option.warehouse.dept && option.warehouse.dept !== '-' ? option.warehouse.dept : '未关联科室' }}
                    </span>
                  </div>
                </el-option>
              </el-select>
              <!-- 已选库房提示：与「科室」同源，避免用户看不全库房名 -->
              <span v-if="selectedWarehouse" class="qs-warehouse-hint">
                <Check :size="12" />
                已选：{{ selectedWarehouse.name }}，科室：{{ safetyForm.deptName || '未关联科室' }}
              </span>
            </label>

            <label>
              <span>安全下限 <b class="required-mark" aria-hidden="true">*</b></span>
              <el-input-number
                v-model="safetyForm.minQty"
                :min="0"
                :step="1"
                :precision="0"
                controls-position="right"
                placeholder="0"
                aria-label="安全下限"
              />
            </label>

            <label>
              <span>安全上限 <b class="required-mark" aria-hidden="true">*</b></span>
              <el-input-number
                v-model="safetyForm.maxQty"
                :min="0"
                :step="1"
                :precision="0"
                controls-position="right"
                placeholder="0"
                aria-label="安全上限"
              />
            </label>
          </div>
        </div>

        <div class="spd-modal-split__table">
          <div class="spd-modal-section-title">定数包目录</div>

          <!-- 【标准化】目录筛选改用标准 <SpdFilterBar>：
               「重置 / 查询」落在字段栅格右侧的**独立操作区**，
               不再单独占一行（用户诉求：「搜索按钮不要单独一行」）。 -->
          <SpdFilterBar
            class="qs-catalog-filter"
            aria-label="定数包目录检索"
            :loading="loading"
            :reset-disabled="!hasCatalogQuery"
            @submit="searchCatalog"
            @reset="resetCatalogQuery"
          >
            <label>
              <span>模板编码</span>
              <input v-model.trim="catalogQuery.templateCode" placeholder="模板编码" @keyup.enter="searchCatalog" />
            </label>
            <label>
              <span>模板名称</span>
              <input v-model.trim="catalogQuery.templateName" placeholder="模板名称" @keyup.enter="searchCatalog" />
            </label>
            <label>
              <span>商品名称</span>
              <input v-model.trim="catalogQuery.productName" placeholder="商品名称" @keyup.enter="searchCatalog" />
            </label>
          </SpdFilterBar>

          <!-- 【列表精简到 6 列】原为 8 列（模板编码 / 模板名称 / 商品编码 /
               商品名称 / 规格 / 包内数量 / 状态 / 操作），
               模板编码与名称并入「模板」格，商品编码与名称并入「商品」格。 -->
          <table class="spd-modal-table qs-catalog-table">
            <thead>
              <tr>
                <th>模板</th>
                <th>商品</th>
                <th>规格</th>
                <th>包内数量</th>
                <th>状态</th>
                <th class="col-action">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in templates"
                :key="`${row.templateId}:${row.productCode}`"
                class="qs-catalog-row"
                :class="{ selected: isSelectedTemplate(row) }"
                @dblclick="emit('select-template', row)"
              >
                <td :title="`${row.templateCode} ${row.templateName}`">
                  <div class="cell-stack">
                    <span class="cell-stack__main"><span class="cell-code">{{ row.templateCode }}</span></span>
                    <span class="cell-stack__sub">{{ row.templateName }}</span>
                  </div>
                </td>
                <td :title="`${row.productCode} ${row.productName}`">
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.productName }}</span>
                    <span class="cell-stack__sub">{{ row.productCode || '-' }}</span>
                  </div>
                </td>
                <td :title="row.specModel">{{ row.specModel || '-' }}</td>
                <td><span class="cell-qty">{{ row.quantity }} {{ row.unit }}</span></td>
                <td>
                  <SpdStatusChip
                    :tone="row.status === '禁用' || row.status === 'disabled' ? 'neutral' : 'success'"
                    :label="formatStatusText(row.status)"
                  />
                </td>
                <td class="col-action">
                  <SpdButton label="选择" @click="emit('select-template', row)">
                    <template #icon><Check :size="12" /></template>
                  </SpdButton>
                </td>
              </tr>
              <tr v-if="!filteredCount">
                <td colspan="6" class="is-empty">没有找到匹配的定数包目录</td>
              </tr>
            </tbody>
          </table>

          <!-- 【标准化】分页器改用标准 <MdPagination>，与页面级列表一致 -->
          <div class="qs-catalog-pagination">
            <MdPagination
              :page="page"
              :total-pages="Math.max(1, Math.ceil(filteredCount / Math.max(size, 1)))"
              :total="filteredCount"
              :size="size"
              :loading="loading"
              @update:page="emit('change-page', $event)"
              @update:size="emit('change-size', $event)"
            />
          </div>
        </div>
      </div>
    </template>
  </BaseModal>
</template>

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
.qs-dialog-tag {
  padding: 3px 10px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--spd-p-success) 30%, transparent);
  color: var(--spd-p-primary-bg);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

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
