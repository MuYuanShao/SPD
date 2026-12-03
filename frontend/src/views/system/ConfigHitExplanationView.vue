<script setup lang="ts">
/**
 * 配置命中说明（系统管理 / 配置命中说明）
 * ---------------------------------------------------------------------
 * 【标准化】页面结构与其它系统管理页一致：
 *   - 筛选区：SpdFilterBar（业务页面 / 配置类型 / 配置项 / 上下文）
 *   - 列表  ：MdDataTableCard + el-table（候选配置链路）
 *
 * 【已移除的冗余内容】
 *   - 顶部提示语「该配置键当前未接入业务执行；本页仅显示配置记录匹配结果……」；
 *   - 命中结果 KPI 卡（最终来源层级 / 来源配置编号 / 覆盖上级配置 / 匹配状态）；
 *   - 左右双面板（最终命中配置详情 / 优先级规则）中的说明性文案；
 *   - 列表列「最终来源层级」「来源配置编号」「覆盖上级配置」「匹配状态」。
 */
import { computed, onMounted, ref, watch } from 'vue'
import {
  CheckCircle2,
  Columns3,
  RefreshCw,
  Search
} from '@lucide/vue'
import { fetchConfigHitExplanation, fetchConfigKeyOptions, type ConfigHitExplanation, type ConfigKeyOption } from '../../api/systemConfig'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 默认 'fixed'：每列宽度互相独立，拖拽某一列不影响其它列；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const CONFIG_HIT_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'hit', label: '命中', width: 110, visible: true, weight: 3, minWidth: 95, maxWidth: 150 },
  { key: 'priority', label: '优先级', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'configId', label: '配置编号', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'configName', label: '配置名称', width: 190, visible: true, flexible: true, idealWidth: 230, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'scope', label: '适用对象', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'configValue', label: '配置值', width: 200, visible: true, flexible: true, idealWidth: 260, weight: 7, minWidth: 130, maxWidth: 380 },
  { key: 'effectiveTime', label: '生效时间', width: 160, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'expireTime', label: '失效时间', width: 160, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'riskLevel', label: '风险', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'matchReason', label: '匹配原因', width: 200, visible: true, flexible: true, idealWidth: 260, weight: 7, minWidth: 130, maxWidth: 380, fill: true }
]

const configHitCols = useListColumns({
  storageKey: 'spd-config-hit-cols-v1',
  defaults: CONFIG_HIT_COL_DEFAULTS,
  // 混合策略：按权重把内容区宽度铺满给所有列，
  // 「配置值 / 匹配原因」等长文本列额外享有「理想宽度优先」调剂。
  fitMode: 'hybrid',
  reservedWidth: 0
})

const configHitTableRef = configHitCols.tableRef
const fillHeightConfigHit = useFillHeightTable({ tableRef: configHitTableRef })
const isConfigHitColVisible = (key: string) => configHitCols.isColumnVisible(key)
const configHitColBinding = (key: string) => configHitCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const configHitColSettingsAnchorRef = ref<HTMLElement | null>(null)
const configHitColSettingsPopRef = ref<HTMLElement | null>(null)
const configHitColSettingsPop = useColSettingsPopover({
  open: configHitCols.settingsOpen,
  anchorRef: configHitColSettingsAnchorRef,
  popRef: configHitColSettingsPopRef
})

// ── 查询上下文字段 ──────────────────────────────────────────────────────────
interface ConfigType {
  code: string
  label: string
}

const configTypes: ConfigType[] = [
  { code: 'workflow',  label: '业务流程配置' },
  { code: 'permission', label: '权限配置'   },
  { code: 'parameter', label: '参数配置'   },
  { code: 'base',      label: '基础配置'   },
  { code: 'audit',     label: '日志审计'   },
  { code: 'data',      label: '数据管理'   },
  { code: 'integration', label: '系统集成'  }
]

const query = ref({
  businessPage: '采购订单',
  configType: 'workflow',
  configKey: 'approval.purchase.order',
  userId: '',
  moduleId: 'purchase_order',
  warehouseId: '',
  departmentId: '',
  campusId: '',
  hospitalId: 'default',
  tenantId: ''
})

// ── 数据 ─────────────────────────────────────────────────────────────────────
const explanation = ref<ConfigHitExplanation | null>(null)
const loading = ref(false)
const keysLoading = ref(false)
const keyOptions = ref<ConfigKeyOption[]>([])
let explanationRequest = 0
let keyRequest = 0
const error = ref('')

/** 候选配置链路（列表数据源）。 */
const candidates = computed(() => explanation.value?.candidates ?? [])

// ── 辅助函数 ───────────────────────────────────────────────────────────────────
function riskChipType(level?: string): 'high' | 'medium' | 'low' | 'default' {
  if (level === 'high')   return 'high'
  if (level === 'medium') return 'medium'
  if (level === 'low')    return 'low'
  return 'default'
}

// ── 动作 ─────────────────────────────────────────────────────────────────────
async function loadExplanation() {
  if (!query.value.configKey || keysLoading.value) return
  const request = ++explanationRequest
  const snapshot = { ...query.value }
  loading.value = true
  error.value = ''
  explanation.value = null
  try {
    const result = await fetchConfigHitExplanation(snapshot)
    if (request === explanationRequest) explanation.value = result
  } catch (err) {
    if (request === explanationRequest) error.value = err instanceof Error ? err.message : '配置命中说明加载失败'
  } finally {
    if (request === explanationRequest) loading.value = false
  }
}

async function loadKeys() {
  const request = ++keyRequest
  const configType = query.value.configType
  let loaded = false
  keysLoading.value = true
  keyOptions.value = []
  error.value = ''
  explanation.value = null
  ++explanationRequest
  loading.value = false
  try {
    const options = await fetchConfigKeyOptions(configType)
    if (request !== keyRequest) return
    keyOptions.value = options
    loaded = true
    if (!options.some(option => option.configKey === query.value.configKey)) {
      query.value.configKey = options[0]?.configKey || ''
    }
  } catch (err) {
    if (request === keyRequest) {
      query.value.configKey = ''
      error.value = err instanceof Error ? err.message : '配置项加载失败'
    }
  } finally {
    if (request === keyRequest) keysLoading.value = false
  }
  if (request === keyRequest && loaded && query.value.configKey) await loadExplanation()
}

function resetQuery() {
  const sameType = query.value.configType === 'workflow'
  query.value = {
    businessPage: '采购订单', configType: 'workflow', configKey: 'approval.purchase.order',
    userId: '', moduleId: 'purchase_order', warehouseId: '', departmentId: '', campusId: '',
    hospitalId: 'default', tenantId: ''
  }
  // Changing type is handled by the watcher; otherwise reload this type's options.
  if (sameType) loadKeys()
}

watch(() => query.value.configType, loadKeys)
watch(() => query.value.configKey, () => {
  ++explanationRequest
  explanation.value = null
  loading.value = false
}, { flush: 'sync' })
onMounted(loadKeys)
</script>

<template>
  <div class="sys-page spd-unified-list">

    <!-- 筛选区：统一使用 SpdFilterBar
         （字段栅格自适应 + 右侧操作区：重置 → 查询）。 -->
    <SpdFilterBar
      :loading="loading || keysLoading"
      @submit="loadExplanation"
      @reset="resetQuery"
    >
      <label>
        <span>业务页面</span>
        <input v-model.trim="query.businessPage" class="md-input" placeholder="业务页面" aria-label="业务页面" />
      </label>
      <label>
        <span>配置类型</span>
        <el-select v-model="query.configType" popper-class="spd-select-popper" placeholder="全部类型" aria-label="配置类型">
          <el-option v-for="t in configTypes" :key="t.code" :label="t.label" :value="t.code" />
        </el-select>
      </label>
      <label>
        <span>配置项</span>
        <el-select
          v-model="query.configKey"
          popper-class="spd-select-popper"
          :disabled="keysLoading || !keyOptions.length"
          :placeholder="keysLoading ? '正在加载配置项' : '请选择配置项'"
          aria-label="配置项"
        >
          <el-option label="" value="" />
          <el-option v-for="option in keyOptions" :key="option.configKey" :label="`${option.configName}（${option.configKey}）`" :value="option.configKey" />
        </el-select>
      </label>
      <label>
        <span>用户</span>
        <input v-model.trim="query.userId" class="md-input" placeholder="用户标识" aria-label="用户" />
      </label>
      <label>
        <span>模块</span>
        <input v-model.trim="query.moduleId" class="md-input" placeholder="模块标识" aria-label="模块" />
      </label>
      <label>
        <span>库房</span>
        <input v-model.trim="query.warehouseId" class="md-input" placeholder="库房标识" aria-label="库房" />
      </label>
      <label>
        <span>科室</span>
        <input v-model.trim="query.departmentId" class="md-input" placeholder="科室标识" aria-label="科室" />
      </label>
      <label>
        <span>院区</span>
        <input v-model.trim="query.campusId" class="md-input" placeholder="院区标识" aria-label="院区" />
      </label>
      <label>
        <span>医院</span>
        <input v-model.trim="query.hospitalId" class="md-input" placeholder="医院标识" aria-label="医院" />
      </label>
    </SpdFilterBar>

    <!-- 列表：候选配置链路 -->
    <MdDataTableCard>
      <template #toolbar>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="configHitColSettingsAnchorRef"


            @click="configHitCols.settingsOpen.value = !configHitCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="configHitCols.settingsOpen.value"
ref="configHitColSettingsPopRef"
:class="{ 'is-align-right': configHitColSettingsPop.align.value === 'right', 'is-align-up': configHitColSettingsPop.vertical.value === 'up' }"
:style="configHitColSettingsPop.popStyle.value"
:columns="configHitCols.columns.value"
:visible-column-count="configHitCols.visibleColumnCount.value"
@toggle="configHitCols.setColumnVisible"
@move="configHitCols.moveColumn"
@reset="configHitCols.resetColumns()"
@confirm="configHitCols.settingsOpen.value = false"
          />
        </div>
      </template>
      <template #meta-extra>
        <span class="md-chip primary">共 {{ candidates.length }} 条</span>
      </template>

      <!-- 加载 / 错误提示 -->
      <p v-if="!keysLoading && !keyOptions.length && !error" class="sys-inline-message">当前配置类型没有可查询的配置项</p>
      <div v-else-if="error" class="sys-inline-message is-error" role="alert">{{ error }}</div>

      <div class="ulc-table-wrap">
        <el-table
          ref="configHitTableRef"
          v-loading="loading"
          :data="candidates"
          row-key="configId"
          border
          stripe
          class="ulc-table is-sticky"
          :max-height="fillHeightConfigHit.maxHeight"
          style="width: 100%"
          :empty-text="'当前上下文未命中已生效配置'"
          @header-dragend="(width: number, oldWidth: number, column: any) => configHitCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
            <el-table-column
              column-key="hit"
              v-if="isConfigHitColVisible('hit')"
              label="命中"
              v-bind="configHitColBinding('hit')"
            >
              <template #header>
                <span class="ulc-th-text">命中</span>
              </template>
              <template #default="{ row }">
                <span v-if="row.conflict" class="sys-badge is-pending">配置冲突</span>
                <span v-else-if="row.hit" class="sys-badge is-hit">
                  <CheckCircle2 :size="11" /> 最终命中
                </span>
                <span v-else-if="row.overridden" class="sys-badge is-overridden">被覆盖</span>
                <span v-else class="sys-badge is-none">—</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="priority"
              v-if="isConfigHitColVisible('priority')"
              label="优先级"
              v-bind="configHitColBinding('priority')"
            >
              <template #header>
                <span class="ulc-th-text">优先级</span>
              </template>
              <template #default="{ row }">
                <span class="sys-tag is-priority">#{{ row.priority }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="configId"
              v-if="isConfigHitColVisible('configId')"
              label="配置编号"
              v-bind="configHitColBinding('configId')"
            >
              <template #header>
                <span class="ulc-th-text">配置编号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text">CFG-{{ row.configId }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="configName"
              v-if="isConfigHitColVisible('configName')"
              label="配置名称"
              v-bind="configHitColBinding('configName')"
            >
              <template #header>
                <span class="ulc-th-text">配置名称</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack">
                  <span class="ulc-strong ulc-wrap-text">{{ row.configName || '-' }}</span>
                  <span class="ulc-mono ulc-wrap-text">{{ row.configKey }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="scope"
              v-if="isConfigHitColVisible('scope')"
              label="适用对象"
              v-bind="configHitColBinding('scope')"
            >
              <template #header>
                <span class="ulc-th-text">适用对象</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack">
                  <span class="sys-tag is-scope ulc-wrap-text">{{ row.scopeType }}</span>
                  <span class="sys-tag is-code ulc-wrap-text">{{ row.scopeId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="configValue"
              v-if="isConfigHitColVisible('configValue')"
              label="配置值"
              v-bind="configHitColBinding('configValue')"
            >
              <template #header>
                <span class="ulc-th-text">配置值</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text" :title="row.configValue">{{ row.configValue }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="effectiveTime"
              v-if="isConfigHitColVisible('effectiveTime')"
              label="生效时间"
              v-bind="configHitColBinding('effectiveTime')"
            >
              <template #header>
                <span class="ulc-th-text">生效时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-time">{{ row.effectiveTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="expireTime"
              v-if="isConfigHitColVisible('expireTime')"
              label="失效时间"
              v-bind="configHitColBinding('expireTime')"
            >
              <template #header>
                <span class="ulc-th-text">失效时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-time">{{ row.expireTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="riskLevel"
              v-if="isConfigHitColVisible('riskLevel')"
              label="风险"
              v-bind="configHitColBinding('riskLevel')"
            >
              <template #header>
                <span class="ulc-th-text">风险</span>
              </template>
              <template #default="{ row }">
                <span :class="['sys-chip', `is-risk-${riskChipType(row.riskLevel)}`]">
                  {{ row.riskLevel === 'high' ? '高' : row.riskLevel === 'medium' ? '中' : row.riskLevel === 'low' ? '低' : '—' }}
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="matchReason"
              v-if="isConfigHitColVisible('matchReason')"
              label="匹配原因"
              v-bind="configHitColBinding('matchReason')"
            >
              <template #header>
                <span class="ulc-th-text">匹配原因</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.matchReason }}</span>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="当前上下文未命中已生效配置" />
            </template>
          </el-table>
        </div>
    </MdDataTableCard>
  </div>
</template>

<style scoped>
/* =====================================================================
   系统管理 · 配置命中说明
   ---------------------------------------------------------------------
   【标准化】页面结构：筛选区（SpdFilterBar）→ 列表（MdDataTableCard）。
   - 顶部标题、命中结果 KPI 卡、左右双面板（最终配置 / 优先级规则）已移除；
   - 筛选区与列表之间**不留嵌套边框**，只靠背景色区分；
   - 列表卡片吃掉页面剩余高度，表格独立滚动。
   ===================================================================== */
.sys-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  min-width: 0;
  padding: 16px 20px 24px;
  box-sizing: border-box;
}

/* ---------- 筛选区与列表之间的间距（按标准页：略大） ---------- */
.sys-page > .spd-filter-bar {
  margin-bottom: 6px;
}

/* ---------- 列表卡片占满剩余高度 ---------- */
.sys-page > .md-table-card {
  flex: 1 1 auto;
  min-height: 320px;
}

/* ---------- 行内提示（无可查询配置项 / 加载失败） ---------- */
.sys-inline-message {
  margin: 0;
  padding: 10px 14px;
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.sys-inline-message.is-error {
  background: var(--spd-p-danger-bg);
  border-color: var(--spd-p-danger-border);
  color: var(--spd-p-danger-strong);
}

/* ---------- 通用 tag / chip / badge ---------- */
.sys-tag {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid;
  border-radius: 6px;
  padding: 2px 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  /* 文字居中于色块内；宽度不足时换行而不是横向溢出侵占相邻列 */
  text-align: center;
  max-width: 100%;
  min-width: 0;
  white-space: normal;
  overflow-wrap: anywhere;
  gap: 4px;
}

.sys-tag.is-code {
  color: var(--spd-p-text-secondary);
  /* 浅底深字 */
  background: var(--spd-p-bg-muted);
  border-color: var(--spd-p-border);
  font-family: var(--spd-p-family-mono, var(--spd-p-font-family-mono));
  font-size: var(--spd-font-size-sm);
  /* 配置键是长英文标识，需要在断点处折行 */
  word-break: break-word;
}

.sys-tag.is-priority {
  color: var(--spd-p-info-strong);
  background: var(--spd-p-border);
  border-color: var(--spd-p-info-border);
  font-family: var(--spd-p-font-family-mono);
}

.sys-tag.is-scope {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
  border-color: var(--spd-p-warning-border);
}

/* 风险 chip */
.sys-chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  padding: 2px 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  border: 1px solid;
  /* 文字居中于色块内；宽度不足时换行而不是横向溢出侵占相邻列 */
  text-align: center;
  max-width: 100%;
  min-width: 0;
  white-space: normal;
  overflow-wrap: anywhere;
}

.sys-chip.is-risk-high   { color: var(--spd-p-danger-strong); background: var(--spd-p-danger-bg); border-color: var(--spd-p-danger-border); }
.sys-chip.is-risk-medium { color: var(--spd-p-warning-text); background: var(--spd-p-warning-bg); border-color: var(--spd-p-warning-border); }
.sys-chip.is-risk-low    { color: var(--spd-p-primary-strong); background: var(--spd-p-success-bg); border-color: var(--spd-p-success); }
.sys-chip.is-risk-default { color: var(--spd-p-text-secondary); background: var(--spd-p-bg-muted); border-color: var(--spd-p-border); }

/* 状态 badge */
.sys-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border-radius: 999px;
  padding: 2px 10px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.sys-badge.is-hit {
  color: var(--spd-p-primary-strong);
  background: var(--spd-p-success-bg);
  border: 1px solid var(--spd-p-success);
}

.sys-badge.is-overridden {
  /* 浅底深字 */
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
}

.sys-badge.is-none {
  color: var(--spd-p-text-muted);
  background: transparent;
  border: 1px solid var(--spd-p-border);
}

.sys-badge.is-pending {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
  border: 1px solid var(--spd-p-warning-border);
}

/* ---------- 响应式 ---------- */
@media (max-width: 640px) {
  .sys-page { padding: 12px; }
}
</style>