<script setup lang="ts">
import InsuranceDictionaryDialog from './InsuranceDictionaryDialog.vue'
/**
 * 字段管理（系统管理 / 下拉字段与选项）
 * ---------------------------------------------------------------------
 * 标准列表页结构：筛选区（SpdFilterBar）→ 左字段侧栏 + 右选项表（MdDataTableCard）。
 * 新增 / 编辑 / 删除统一走 BaseModal / BaseConfirmModal。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  Columns3,
  ListTree,
  Pencil,
  Plus,
  RefreshCw,
  Save,
  Search,
  Trash2
} from '@lucide/vue'
import {
  createFieldOption,
  fetchFieldOptionFields,
  fetchFieldOptions,
  removeFieldOption,
  updateFieldOption,
  type FieldOption,
  type FieldOptionField
} from '../../api/fieldOptions'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import BaseConfirmModal from '../../components/common/BaseConfirmModal.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { useNotify } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()

const fields = ref<FieldOptionField[]>([])
const options = ref<FieldOption[]>([])
const activeFieldKey = ref('')
const filterText = ref('')
const loading = ref(false)
const error = ref('')
const message = ref('')

const dialogOpen = ref(false)
const dialogMode = ref<'new-field' | 'new-option' | 'edit-option'>('new-option')
const editingOptionId = ref<number | null>(null)
const saving = ref(false)

const deleteTarget = ref<FieldOption | null>(null)
const deleteOpen = computed({
  get: () => deleteTarget.value !== null,
  set: (value: boolean) => { if (!value) deleteTarget.value = null }
})

const filteredFields = computed(() => {
  const q = filterText.value.trim().toLowerCase()
  if (!q) return fields.value
  return fields.value.filter(f =>
    f.fieldLabel.toLowerCase().includes(q) || f.fieldKey.toLowerCase().includes(q)
  )
})

function filterFields() { /* computed is reactive; this is just for keyup.enter. */ }
function resetFilter() {
  filterText.value = ''
}

const dialogForm = reactive({
  fieldKey: '',
  fieldLabel: '',
  optionValue: '',
  optionLabel: '',
  sortOrder: 0,
  status: 1,
  remark: ''
})

const activeField = computed(
  () => fields.value.find((item) => item.fieldKey === activeFieldKey.value) ?? null
)

async function loadFields(keepSelection = true) {
  loading.value = true
  error.value = ''
  try {
    fields.value = await fetchFieldOptionFields()
    if (!keepSelection || !fields.value.some((item) => item.fieldKey === activeFieldKey.value)) {
      activeFieldKey.value = fields.value[0]?.fieldKey ?? ''
    }
    await loadOptions()
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '字段列表加载失败')
  } finally {
    loading.value = false
  }
}

async function loadOptions() {
  if (!activeFieldKey.value) {
    options.value = []
    return
  }
  try {
    options.value = await fetchFieldOptions(activeFieldKey.value)
  } catch (err) {
    options.value = []
    notify.error(err instanceof Error ? err.message : '选项加载失败')
  }
}

function selectField(fieldKey: string) {
  activeFieldKey.value = fieldKey
  loadOptions()
}

function openNewFieldDialog() {
  dialogMode.value = 'new-field'
  editingOptionId.value = null
  Object.assign(dialogForm, {
    fieldKey: '',
    fieldLabel: '',
    optionValue: '',
    optionLabel: '',
    sortOrder: 0,
    status: 1,
    remark: ''
  })
  dialogOpen.value = true
}

function openNewOptionDialog() {
  if (!activeField.value) {
    error.value = '请先选择左侧字段'
    return
  }
  dialogMode.value = 'new-option'
  editingOptionId.value = null
  Object.assign(dialogForm, {
    fieldKey: activeField.value.fieldKey,
    fieldLabel: activeField.value.fieldLabel,
    optionValue: '',
    optionLabel: '',
    sortOrder: 0,
    status: 1,
    remark: ''
  })
  dialogOpen.value = true
}

function openEditOptionDialog(option: FieldOption) {
  dialogMode.value = 'edit-option'
  editingOptionId.value = option.optionId
  Object.assign(dialogForm, {
    fieldKey: option.fieldKey,
    fieldLabel: option.fieldLabel,
    optionValue: option.optionValue,
    optionLabel: option.optionLabel,
    sortOrder: option.sortOrder,
    status: option.status,
    remark: option.remark ?? ''
  })
  dialogOpen.value = true
}

async function submitDialog() {
  error.value = ''
  if (!dialogForm.fieldKey.trim() || !dialogForm.fieldLabel.trim()) {
    error.value = '字段键与字段名称为必填项'
    return
  }
  if (!dialogForm.optionValue.trim() || !dialogForm.optionLabel.trim()) {
    error.value = '选项值与显示名为必填项'
    return
  }
  saving.value = true
  try {
    if (dialogMode.value === 'edit-option' && editingOptionId.value !== null) {
      await updateFieldOption(editingOptionId.value, {
        fieldLabel: dialogForm.fieldLabel,
        optionLabel: dialogForm.optionLabel,
        sortOrder: dialogForm.sortOrder,
        status: dialogForm.status,
        remark: dialogForm.remark
      })
      notify.success('选项已更新')
    } else {
      await createFieldOption({
        fieldKey: dialogForm.fieldKey,
        fieldLabel: dialogForm.fieldLabel,
        optionValue: dialogForm.optionValue,
        optionLabel: dialogForm.optionLabel,
        sortOrder: dialogForm.sortOrder,
        status: dialogForm.status,
        remark: dialogForm.remark
      })
      message.value = dialogMode.value === 'new-field' ? '字段已新增' : '选项已新增'
    }
    dialogOpen.value = false
    await loadFields(false)
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '保存失败')
  } finally {
    saving.value = false
  }
}

function requestRemoveOption(option: FieldOption) {
  deleteTarget.value = option
}

async function handleRemoveOption() {
  const option = deleteTarget.value
  if (!option) return
  error.value = ''
  try {
    await removeFieldOption(option.optionId)
    notify.success('选项已删除')
    deleteTarget.value = null
    await loadFields(false)
  } catch (err) {
    notify.error(err instanceof Error ? err.message : '删除失败')
  }
}

onMounted(() => loadFields(true))

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 ===== */
const FIELDOPTION_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'optionValue', label: '选项值', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'optionLabel', label: '显示名', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'sortOrder', label: '排序', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'remark', label: '备注', width: 220, visible: true, flexible: true, idealWidth: 280, weight: 6, minWidth: 130, maxWidth: 380 },
  { key: 'createTime', label: '创建时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'updateTime', label: '修改时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  // 「操作」列必须出现在 defaults 里：isColumnVisible() 只查 defaults。
  { key: 'actions', label: '操作', width: 140, visible: true, weight: 3, minWidth: 120, maxWidth: 200, fill: true }
]

const fieldOptionCols = useListColumns({
  storageKey: 'spd-field-option-cols-v1',
  defaults: FIELDOPTION_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const fieldOptionTableRef = fieldOptionCols.tableRef
const fillHeightFieldOption = useFillHeightTable({ tableRef: fieldOptionTableRef })
const isFieldOptionColVisible = (key: string) => fieldOptionCols.isColumnVisible(key)
const fieldOptionColBinding = (key: string) => fieldOptionCols.columnBinding(key)

/** 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。 */
const fieldOptionActionFix = useActionColumnFix()
const fieldOptionActionFixed = computed(() => fieldOptionActionFix.actionFixedBinding.value)

watch(
  [fieldOptionTableRef],
  () => {
    fieldOptionActionFix.observe(fieldOptionTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const fieldOptionColSettingsAnchorRef = ref<HTMLElement | null>(null)
const fieldOptionColSettingsPopRef = ref<HTMLElement | null>(null)
const fieldOptionColSettingsPop = useColSettingsPopover({
  open: fieldOptionCols.settingsOpen,
  anchorRef: fieldOptionColSettingsAnchorRef,
  popRef: fieldOptionColSettingsPopRef
})

const dialogTitle = computed(() =>
  dialogMode.value === 'edit-option' ? '编辑选项' : dialogMode.value === 'new-field' ? '新增字段' : '新增选项'
)
</script>

<template>
  <div class="sys-page spd-unified-list">

    <MdPageHeader
      title="字段管理"
      :loading="loading"
      :show-refresh="false"
      @refresh="loadFields(false)"
    />

    <!-- 筛选区 -->
    <SpdFilterBar :loading="loading" submit-label="筛选" @submit="filterFields" @reset="resetFilter">
      <label>
        <span>字段</span>
        <input v-model="filterText" class="md-input" type="search" placeholder="搜索字段名称 / 字段键" autocomplete="off" @keyup.enter="filterFields" />
      </label>
    </SpdFilterBar>

    <!-- 左：字段列表；右：选项表 -->
    <div class="sys-field-layout">

      <aside class="sys-field-side">
        <div class="sys-field-side-header">
          <i class="sys-field-side-icon"><ListTree :size="14" /></i>
          <h4>下拉字段</h4>
          <span class="sys-field-side-count">{{ fields.length }}</span>
        </div>
        <div class="sys-field-side-list">
          <button
            v-for="field in filteredFields"
            :key="field.fieldKey"
            type="button"
            :class="['sys-field-side-item', { active: field.fieldKey === activeFieldKey }]"
            @click="selectField(field.fieldKey)"
          >
            <span class="sys-field-side-name">{{ field.fieldLabel }}</span>
            <span class="sys-field-side-meta">{{ field.fieldKey }} · {{ field.optionCount }} 项</span>
          </button>
          <p v-if="!filteredFields.length" class="sys-muted">暂无匹配的字段</p>
        </div>
      </aside>

      <section class="sys-table-card">
        <MdDataTableCard class="master-table-card" :loading="loading">
          <template #toolbar>
            <InsuranceDictionaryDialog />
            <SpdButton label="新增字段" tone="primary" @click="openNewFieldDialog">
              <template #icon><Plus :size="16" /></template>
            </SpdButton>
            <SpdButton v-if="activeField" label="新增选项" tone="primary" @click="openNewOptionDialog">
              <template #icon><Plus :size="16" /></template>
            </SpdButton>
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="neutral" variant="ghost" ref="fieldOptionColSettingsAnchorRef"
                @click="fieldOptionCols.settingsOpen.value = !fieldOptionCols.settingsOpen.value">
                <template #icon><Columns3 :size="16" /></template>
              </SpdButton>
              <SpdColumnSettings
                v-if="fieldOptionCols.settingsOpen.value"
                ref="fieldOptionColSettingsPopRef"
                :class="{ 'is-align-right': fieldOptionColSettingsPop.align.value === 'right', 'is-align-up': fieldOptionColSettingsPop.vertical.value === 'up' }"
                :style="fieldOptionColSettingsPop.popStyle.value"
                :columns="fieldOptionCols.columns.value"
                :visible-column-count="fieldOptionCols.visibleColumnCount.value"
                @toggle="fieldOptionCols.setColumnVisible"
                @move="fieldOptionCols.moveColumn"
                @reset="fieldOptionCols.resetColumns()"
                @confirm="fieldOptionCols.settingsOpen.value = false"
              />
            </div>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="fieldOptionTableRef"
              v-loading="loading"
              :data="options"
              row-key="optionId"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightFieldOption.maxHeight"
              style="width: 100%"
              :empty-text="activeField ? '该字段暂无选项' : '请选择左侧字段查看选项'"
              @header-dragend="(width: number, oldWidth: number, column: any) => fieldOptionCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column
                column-key="optionValue"
                v-if="isFieldOptionColVisible('optionValue')"
                label="选项值"
                v-bind="fieldOptionColBinding('optionValue')"
              >
                <template #header>
                  <span class="ulc-th-text">选项值</span>
                </template>
                <template #default="{ row }">
                  <span class="sys-tag is-code ulc-wrap-text">{{ row.optionValue === '' ? '（空值）' : row.optionValue }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="optionLabel"
                v-if="isFieldOptionColVisible('optionLabel')"
                label="显示名"
                v-bind="fieldOptionColBinding('optionLabel')"
              >
                <template #header>
                  <span class="ulc-th-text">显示名</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-strong ulc-wrap-text">{{ row.optionLabel }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="sortOrder"
                v-if="isFieldOptionColVisible('sortOrder')"
                label="排序"
                v-bind="fieldOptionColBinding('sortOrder')"
              >
                <template #header>
                  <span class="ulc-th-text">排序</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text ulc-number">{{ row.sortOrder }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="status"
                v-if="isFieldOptionColVisible('status')"
                label="状态"
                v-bind="fieldOptionColBinding('status')"
              >
                <template #header>
                  <span class="ulc-th-text">状态</span>
                </template>
                <template #default="{ row }">
                  <span :class="['sys-badge', row.status === 1 ? 'is-active' : 'is-stopped']">
                    {{ row.status === 1 ? '启用' : '停用' }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="remark"
                v-if="isFieldOptionColVisible('remark')"
                label="备注"
                v-bind="fieldOptionColBinding('remark')"
              >
                <template #header>
                  <span class="ulc-th-text">备注</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.remark || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="createTime"
                v-if="isFieldOptionColVisible('createTime')"
                label="创建时间"
                v-bind="fieldOptionColBinding('createTime')"
              >
                <template #header>
                  <span class="ulc-th-text">创建时间</span>
                </template>
                <template #default="{ row }">
                  <span class="md-audit-time">{{ row.createTime || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="updateTime"
                v-if="isFieldOptionColVisible('updateTime')"
                label="修改时间"
                v-bind="fieldOptionColBinding('updateTime')"
              >
                <template #header>
                  <span class="ulc-th-text">修改时间</span>
                </template>
                <template #default="{ row }">
                  <span class="md-audit-time">{{ row.updateTime || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="actions"
                v-if="isFieldOptionColVisible('actions')"
                label="操作"
                v-bind="fieldOptionColBinding('actions')"
                :fixed="fieldOptionActionFixed"
                align="center"
              >
                <template #header>
                  <span class="ulc-th-text">操作</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-actions">
                    <button class="ulc-action" type="button" @click="openEditOptionDialog(row)"><Pencil :size="13" /> 编辑</button>
                    <button class="ulc-action is-danger" type="button" @click="requestRemoveOption(row)"><Trash2 :size="13" /> 删除</button>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </MdDataTableCard>
      </section>

    </div>

    <!-- 弹窗 -->
    <BaseModal
      :open="dialogOpen"
      :title="dialogTitle"
      subtitle="字段管理"
      width="640px"
      :loading="saving"
      @close="!saving && (dialogOpen = false)"
    >
      <template #body>
        <div class="sys-form-grid">
          <label v-if="dialogMode === 'new-field'">
            <span>字段键</span>
            <input v-model.trim="dialogForm.fieldKey" class="md-input" placeholder="如 supplier_type" />
          </label>
          <label>
            <span>字段名称</span>
            <input v-model.trim="dialogForm.fieldLabel" class="md-input" placeholder="如 供应商类型" />
          </label>
          <label>
            <span>选项值</span>
            <input v-model="dialogForm.optionValue" :readonly="dialogMode === 'edit-option'" class="md-input" placeholder="保存到数据库的值" />
          </label>
          <label>
            <span>显示名</span>
            <input v-model.trim="dialogForm.optionLabel" class="md-input" placeholder="界面展示的文字" />
          </label>
          <label>
            <span>排序</span>
            <input v-model.number="dialogForm.sortOrder" type="number" min="0" step="1" class="md-input" />
          </label>
          <label>
            <span>状态</span>
            <el-select v-model="dialogForm.status" popper-class="spd-select-popper">
              <el-option label="启用" :value="1" />
              <el-option label="停用" :value="0" />
            </el-select>
          </label>
          <label class="wide">
            <span>备注</span>
            <input v-model.trim="dialogForm.remark" class="md-input" placeholder="选项说明（可选）" />
          </label>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="saving" @click="dialogOpen = false" />
        <SpdButton label="保存" tone="success" :loading="saving" @click="submitDialog">
          <template #icon><Save :size="15" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <BaseConfirmModal
      v-model:open="deleteOpen"
      title="删除选项"
      :description="`确认删除选项「${deleteTarget?.optionLabel ?? ''}」吗？删除后不可恢复。`"
      tone="danger"
      confirm-text="确认删除"
      @confirm="handleRemoveOption"
    />

  </div>
</template>

<style scoped>
/* =====================================================================
   系统管理 · 字段管理
   ---------------------------------------------------------------------
   紧凑白底：筛选区 → 左字段侧栏 + 右选项表。
   ===================================================================== */
.sys-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  min-width: 0;
  padding: 16px 20px 24px;
  box-sizing: border-box;
  flex: 1 1 0%;
  min-height: 0;
}

/* ---------- 左右双栏：吃掉页面剩余高度 ---------- */
.sys-field-layout {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 12px;
  align-items: stretch;
  flex: 1 1 auto;
  min-height: 0;
}

.sys-field-side {
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  min-height: 0;
}

.sys-field-side-header {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 14px;
  border-bottom: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg);
}

.sys-field-side-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 6px;
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary);
}

.sys-field-side-header h4 {
  margin: 0;
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  color: var(--spd-text-heading);
  flex: 1;
}

.sys-field-side-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 22px;
  border-radius: 999px;
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary);
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
  padding: 0 6px;
}

.sys-field-side-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px;
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
}

.sys-field-side-item {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  width: 100%;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  padding: 9px 10px;
  text-align: left;
  cursor: pointer;
  color: var(--spd-p-text-secondary);
  transition: background 0.15s, border-color 0.15s, color 0.15s;
}

.sys-field-side-item:hover {
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary);
}

.sys-field-side-item.active {
  background: var(--spd-p-primary-bg);
  border-color: var(--spd-p-primary);
  color: var(--spd-p-primary);
  font-weight: 600;
}

.sys-field-side-name {
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.sys-field-side-meta {
  font-size: var(--spd-font-size-xs);
  color: var(--spd-p-text-muted);
  font-family: var(--spd-font-family-mono);
}

.sys-muted { color: var(--spd-p-text-muted); padding: 16px 8px; font-size: var(--spd-font-size-base); text-align: center; }

/* ---------- 右侧：单一卡片 ---------- */
.sys-table-card {
  background: transparent;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  overflow: visible;
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}

.sys-table-card > .master-table-card {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.sys-table-card > .master-table-card > .md-table-wrap,
.sys-table-card > .master-table-card > .md-table-wrap > .ulc-table-wrap {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.sys-table-card > .master-table-card .ulc-table-wrap > .el-table {
  flex: 1 1 auto;
  min-height: 0;
}

/* ---------- 表格单元格自动换行 ---------- */
.sys-table-card .ulc-table td.el-table__cell,
.sys-table-card .ulc-table th.el-table__cell {
  white-space: normal !important;
  overflow: visible !important;
  text-overflow: clip !important;
  overflow-wrap: anywhere !important;
  word-break: break-word !important;
  vertical-align: top;
}

.sys-table-card .ulc-table td.el-table__cell .cell {
  white-space: normal !important;
  overflow: visible !important;
  text-overflow: clip !important;
  overflow-wrap: anywhere !important;
  word-break: break-word !important;
  line-height: var(--spd-lh-base, 1.5);
}

.sys-table-card .ulc-table td.el-table__cell .cell .ulc-wrap-text,
.sys-table-card .ulc-table td.el-table__cell .cell .ulc-strong,
.sys-table-card .ulc-table td.el-table__cell .cell .sys-tag,
.sys-table-card .ulc-table td.el-table__cell .cell .md-audit-time {
  white-space: normal !important;
  overflow: visible !important;
  text-overflow: clip !important;
  overflow-wrap: anywhere !important;
  word-break: break-word !important;
  max-width: 100%;
  min-width: 0;
}

.sys-table-card .ulc-table th.el-table__cell .cell,
.sys-table-card .ulc-table th.el-table__cell .ulc-th-text {
  white-space: normal !important;
  overflow-wrap: anywhere !important;
  word-break: break-word !important;
  text-overflow: clip !important;
}

/* 选项值 monospace tag（自动换行，不超出列宽） */
.sys-tag.is-code {
  display: inline-block;
  max-width: 100%;
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  padding: 1px 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  white-space: normal;
  overflow-wrap: anywhere;
  word-break: break-word;
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  font-family: var(--spd-font-family-mono);
}

/* 状态 badge（语义色：启用绿 / 停用红） */
.sys-badge {
  display: inline-flex;
  align-items: center;
  border-radius: 999px;
  padding: 2px 10px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.sys-badge.is-active {
  color: var(--spd-p-primary-strong);
  background: var(--spd-p-success-bg);
  border: 1px solid var(--spd-p-success);
}

.sys-badge.is-stopped {
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
  border: 1px solid var(--spd-p-danger-border);
}

/* ---------- 弹窗表单 ---------- */
.sys-form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px 16px;
}

.sys-form-grid label {
  display: grid;
  gap: 5px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  color: var(--spd-p-text-secondary);
}

.sys-form-grid label.wide { grid-column: 1 / -1; }

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .sys-field-layout { grid-template-columns: 1fr; }
  .sys-form-grid { grid-template-columns: 1fr; }
}
@media (max-width: 640px) {
  .sys-page { padding: 12px; }
}
</style>
