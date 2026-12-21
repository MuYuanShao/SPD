<script setup lang="ts">
/**
 * 配置命中说明（系统管理 / 配置命中说明）
 * ---------------------------------------------------------------------
 * 标准列表页结构：筛选区（SpdFilterBar）→ 命中摘要 → 详情 → 候选配置表。
 */
import { computed, onMounted, ref, watch } from 'vue'
import {
  CheckCircle2,
  Columns3,
  RefreshCw,
  Search
} from '@lucide/vue'
import { fetchConfigHitExplanation, fetchConfigKeyOptions, type ConfigHitExplanation, type ConfigKeyOption } from '../../api/systemConfig'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 ===== */
const CONFIG_HIT_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'hit', label: '命中', width: 110, visible: true, weight: 3, minWidth: 95, maxWidth: 150 },
  { key: 'priority', label: '优先级', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'sourceLevel', label: '来源层级', width: 120, visible: true, weight: 3, minWidth: 95, maxWidth: 180 },
  { key: 'configId', label: '配置编号', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'configName', label: '配置名称', width: 190, visible: true, flexible: true, idealWidth: 230, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'scope', label: '适用对象', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'configValue', label: '配置值', width: 200, visible: true, flexible: true, idealWidth: 260, weight: 7, minWidth: 130, maxWidth: 380 },
  { key: 'effectiveTime', label: '生效时间', width: 160, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'expireTime', label: '失效时间', width: 160, visible: true, weight: 3, minWidth: 130, maxWidth: 210 },
  { key: 'riskLevel', label: '风险', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'approvalStatus', label: '匹配状态', width: 110, visible: true, weight: 3, minWidth: 95, maxWidth: 160 },
  { key: 'matchReason', label: '匹配原因', width: 200, visible: true, flexible: true, idealWidth: 260, weight: 7, minWidth: 130, maxWidth: 380, fill: true }
]

const configHitCols = useListColumns({
  storageKey: 'spd-config-hit-cols-v1',
  defaults: CONFIG_HIT_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const configHitTableRef = configHitCols.tableRef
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

// ── 辅助函数 ───────────────────────────────────────────────────────────────────
function labelFor(code: string) {
  return configTypes.find(t => t.code === code)?.label ?? code
}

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

    <MdPageHeader
      title="配置命中说明"
      :loading="loading"
      :show-refresh="false"
      @refresh="loadExplanation"
    />

    <!-- 筛选区 -->
    <SpdFilterBar :loading="loading" @submit="loadExplanation" @reset="resetQuery">
      <label><span>业务页面</span><input v-model.trim="query.businessPage" class="md-input" /></label>
      <label><span>配置类型</span>
        <el-select v-model="query.configType" popper-class="spd-select-popper">
          <el-option v-for="t in configTypes" :key="t.code" :label="t.label" :value="t.code" />
        </el-select>
      </label>
      <label><span>配置项</span>
        <el-select v-model="query.configKey" popper-class="spd-select-popper" :disabled="keysLoading || !keyOptions.length" :placeholder="keysLoading ? '正在加载配置项' : '请选择配置项'">
          <el-option v-for="option in keyOptions" :key="option.configKey" :label="`${option.configName}（${option.configKey}）`" :value="option.configKey" />
        </el-select>
      </label>
      <label><span>用户</span><input v-model.trim="query.userId" class="md-input" /></label>
      <label><span>模块</span><input v-model.trim="query.moduleId" class="md-input" /></label>
      <label><span>库房</span><input v-model.trim="query.warehouseId" class="md-input" /></label>
      <label><span>科室</span><input v-model.trim="query.departmentId" class="md-input" /></label>
      <label><span>院区</span><input v-model.trim="query.campusId" class="md-input" /></label>
      <label><span>医院</span><input v-model.trim="query.hospitalId" class="md-input" /></label>
    </SpdFilterBar>

    <p v-if="!keysLoading && !keyOptions.length && !error" class="sys-inline-message">当前配置类型没有可查询的配置项</p>

    <!-- 加载 / 错误 -->
    <div v-if="loading" class="sys-loading-card" role="status">
      <i class="sys-loading-icon"><Search :size="20" /></i>
      <p>正在计算配置命中...</p>
    </div>
    <div v-else-if="error" class="sys-inline-message is-error" role="alert">{{ error }}</div>

    <!-- 命中结果 -->
    <template v-else-if="explanation">
      <!-- 命中结果摘要：与统一列表卡片一致的单层细边框提示条 -->
      <div :class="['config-hit-summary', { 'is-error': explanation.conflict }]" role="status">
        <CheckCircle2 v-if="!explanation.conflict" :size="16" class="config-hit-summary-icon" aria-hidden="true" />
        <div class="config-hit-summary-text">
          <strong>{{ explanation.matchReason }}</strong>
          <p>{{ explanation.executionNote }}</p>
        </div>
      </div>

      <!-- 最终结果优先：候选链路表紧随摘要，用户无需滚动即可查看命中链路。 -->
      <MdDataTableCard class="master-table-card">
        <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" variant="ghost" ref="configHitColSettingsAnchorRef"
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

        <div class="ulc-table-wrap">
          <el-table
            ref="configHitTableRef"
            v-loading="loading"
            :data="explanation.candidates"
            row-key="configId"
            border
            stripe
            class="ulc-table is-sticky"
            max-height="360"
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
              column-key="sourceLevel"
              v-if="isConfigHitColVisible('sourceLevel')"
              label="来源层级"
              v-bind="configHitColBinding('sourceLevel')"
            >
              <template #header>
                <span class="ulc-th-text">来源层级</span>
              </template>
              <template #default="{ row }">
                <span class="sys-tag is-level">{{ row.sourceLevel }}</span>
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
              column-key="approvalStatus"
              v-if="isConfigHitColVisible('approvalStatus')"
              label="匹配状态"
              v-bind="configHitColBinding('approvalStatus')"
            >
              <template #header>
                <span class="ulc-th-text">匹配状态</span>
              </template>
              <template #default="{ row }">
                <span :class="['sys-badge', row.conflict ? 'is-pending' : 'is-approved']">
                  {{ row.approvalStatus }}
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

      <!-- 辅助信息：命中表格已能一屏展示，详情与规则作为补充说明继续展示。 -->
      <div class="sys-two-col">
        <!-- 最终命中配置详情 -->
        <article class="sys-detail-card">
          <div class="sys-detail-card-header">
            <h4>最终命中配置</h4>
            <span class="sys-detail-card-meta">当前生效值</span>
          </div>
          <div class="sys-detail-body">
            <dl class="sys-detail-dl">
              <div class="sys-detail-row config-hit-primary-row is-wide">
                <dt>匹配值</dt>
                <dd class="sys-json-inline">{{ explanation.finalValue }}</dd>
              </div>
              <div class="sys-detail-row">
                <dt>业务页面</dt>
                <dd>{{ explanation.businessPage || '-' }}</dd>
              </div>
              <div class="sys-detail-row">
                <dt>配置类型</dt>
                <dd>
                  <span class="sys-tag is-type">{{ labelFor(explanation.configType) }}</span>
                </dd>
              </div>
              <div class="sys-detail-row">
                <dt>配置键</dt><dd>{{ explanation.configKey }}</dd>
              </div>
              <div class="sys-detail-row">
                <dt>来源层级</dt>
                <dd>{{ explanation.sourceLevel || '-' }}</dd>
              </div>
              <div class="sys-detail-row">
                <dt>来源配置编号</dt>
                <dd>
                  <span class="sys-tag is-code">{{ explanation.sourceConfigId ? `CFG-${explanation.sourceConfigId}` : '-' }}</span>
                </dd>
              </div>
              <div class="sys-detail-row">
                <dt>适用对象</dt>
                <dd>{{ explanation.scopeType }} / {{ explanation.scopeId }}</dd>
              </div>
              <div class="sys-detail-row">
                <dt>生效时间</dt>
                <dd>{{ explanation.effectiveTime || '-' }}</dd>
              </div>
              <div class="sys-detail-row">
                <dt>失效时间</dt>
                <dd>{{ explanation.expireTime || '-' }}</dd>
              </div>
              <div class="sys-detail-row is-wide">
                <dt>继承来源</dt>
                <dd>{{ explanation.parentConfigId ? `CFG-${explanation.parentConfigId} / ${explanation.parentSourceLevel}` : '无继承配置' }}</dd>
              </div>
              <div class="sys-detail-row is-wide">
                <dt>上级配置值</dt>
                <dd class="sys-json-inline is-parent">{{ explanation.parentValue || '-' }}</dd>
              </div>
              <div class="sys-detail-row is-wide">
                <dt>最近变更人</dt>
                <dd>{{ explanation.lastChangedBy || '-' }}</dd>
              </div>
            </dl>
          </div>
        </article>

        <!-- 优先级规则 -->
        <article class="sys-detail-card">
          <div class="sys-detail-card-header">
            <h4>优先级规则</h4>
            <span class="sys-detail-card-meta">由高到低</span>
          </div>
          <div class="sys-detail-body">
            <ol class="sys-rule-list">
              <li v-for="(rule, i) in explanation.priorityRules" :key="i" class="sys-rule-item">
                <i class="sys-rule-num">{{ i + 1 }}</i>
                <span>{{ rule }}</span>
              </li>
            </ol>
          </div>
        </article>
      </div>

    </template>

  </div>
</template>

<style scoped>
/* =====================================================================
   系统管理 · 配置命中说明
   ---------------------------------------------------------------------
   紧凑白底布局：筛选区（SpdFilterBar）→ 命中摘要 → 详情 → 候选配置表。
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

/* ---------- 列表卡片占满剩余高度 ---------- */
.sys-page > .md-table-card {
  flex: 1 1 auto;
  min-height: 320px;
}

/* ---------- 行内提示（无可查询配置项 / 加载失败 / 命中摘要） ---------- */
.sys-inline-message {
  display: grid;
  gap: 4px;
  margin: 0;
  padding: 10px 14px;
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}
.sys-inline-message strong { color: var(--spd-p-text-strong); font-size: var(--spd-font-size-base); }
.sys-inline-message p { margin: 0; }

.sys-inline-message.is-error {
  background: var(--spd-p-danger-bg);
  border-color: var(--spd-p-danger-border);
  color: var(--spd-p-danger-strong);
}
.sys-inline-message.is-error strong { color: var(--spd-p-danger-strong); }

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
  text-align: center;
  max-width: 100%;
  min-width: 0;
  white-space: normal;
  overflow-wrap: anywhere;
  gap: 4px;
}

.sys-tag.is-code {
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  border-color: var(--spd-p-border);
  font-family: var(--spd-p-family-mono, var(--spd-p-font-family-mono));
  font-size: var(--spd-font-size-sm);
  word-break: break-word;
}

.sys-tag.is-priority {
  color: var(--spd-p-info-strong);
  background: var(--spd-p-info-bg);
  border-color: var(--spd-p-info-border);
  font-family: var(--spd-p-font-family-mono);
}

.sys-tag.is-level {
  color: var(--spd-p-primary);
  background: var(--spd-p-info-bg);
  border-color: var(--spd-p-info-border);
}

.sys-tag.is-scope {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
  border-color: var(--spd-p-warning-border);
}

.sys-tag.is-type {
  color: var(--spd-p-success-strong);
  background: var(--spd-p-success-bg);
  border-color: var(--spd-p-success);
  font-size: var(--spd-font-size-base);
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

.sys-badge.is-approved {
  color: var(--spd-p-primary-strong);
  background: var(--spd-p-success-bg);
  border: 1px solid var(--spd-p-success);
}

/* ---------- 加载卡片 ---------- */
.sys-loading-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 48px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-radius-md, 10px);
  color: var(--spd-p-text-secondary);
}

.sys-loading-icon {
  display: inline-flex;
  color: var(--spd-p-success);
  animation: spin 1.2s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to   { transform: rotate(360deg); }
}

.sys-loading-card p { margin: 0; font-size: var(--spd-font-size-base); }

/* ---------- 左右双面板 ---------- */
.sys-two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  align-items: start;
}

.sys-detail-card {
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-radius-md, 10px);
  overflow: hidden;
  box-shadow: var(--spd-p-shadow-1);
  display: flex;
  flex-direction: column;
}

.sys-detail-card-header {
  display: flex;
  align-items: center;
  padding: 12px 16px;
  border-bottom: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg);
}

.sys-detail-card-header h4 {
  margin: 0;
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  color: var(--spd-text-heading);
}

.sys-detail-body { padding: 12px 16px; }

.sys-detail-dl {
  display: grid;
  grid-template-columns: 1fr;
  gap: 0;
}

.sys-detail-row {
  display: grid;
  grid-template-columns: 100px minmax(0, 1fr);
  gap: 8px 14px;
  padding: 7px 0;
  border-bottom: 1px solid var(--spd-p-border);
  align-items: start;
}

.sys-detail-row:last-child { border-bottom: none; }
.sys-detail-row.is-wide { grid-column: 1 / -1; }

.sys-detail-row dt {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  padding-top: 2px;
  flex-shrink: 0;
}

.sys-detail-row dd {
  margin: 0;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  word-break: break-all;
}

.sys-json-inline {
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  padding: 6px 10px;
  word-break: break-all;
  white-space: pre-wrap;
  max-height: 100px;
  overflow: auto;
}

/* 上级配置值：继承来源的语义高亮（浅橙底，非装饰渐变） */
.sys-json-inline.is-parent {
  background: var(--spd-p-warning-bg);
  border-color: var(--spd-p-warning-border);
  color: var(--spd-p-warning-strong);
}

.sys-rule-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sys-rule-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 8px 10px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-secondary);
  line-height: var(--spd-lh-base);
}

.sys-rule-item:hover { background: var(--spd-p-primary-bg); }

.sys-rule-num {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 999px;
  background: var(--spd-p-success);
  color: var(--spd-p-bg);
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
  flex-shrink: 0;
}

/* 命中摘要：取代原先的灰色提示块，使用统一卡片边框和语义图标。 */
.config-hit-summary {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 14px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-p-field-radius, 8px);
  box-shadow: var(--spd-p-shadow-1);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.config-hit-summary-icon {
  margin-top: 2px;
  color: var(--spd-p-primary);
  flex-shrink: 0;
}

.config-hit-summary-text {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.config-hit-summary strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

.config-hit-summary p { margin: 0; }

.config-hit-summary.is-error {
  background: var(--spd-p-danger-bg);
  border-color: var(--spd-p-danger-border);
  color: var(--spd-p-danger-strong);
}

.config-hit-summary.is-error strong { color: var(--spd-p-danger-strong); }

/* 最终命中值优先展示，避免用户在一长串元数据里寻找结论。 */
.config-hit-primary-row {
  background: var(--spd-p-primary-bg);
  border-radius: 6px;
  padding-left: 8px;
  padding-right: 8px;
}

.config-hit-primary-row dt { color: var(--spd-p-primary-text); }
.config-hit-primary-row dd { color: var(--spd-p-text-strong); font-weight: 700; }

.sys-detail-card {
  box-shadow: none;
}

.sys-detail-card-header {
  min-height: 42px;
  padding: 9px 16px;
}

.sys-detail-card-header h4 {
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-strong);
}

.sys-detail-card-meta {
  margin-left: auto;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
  font-weight: 500;
  white-space: nowrap;
}

.sys-detail-body { padding: 12px 16px 14px; }

.sys-detail-row {
  align-items: center;
  padding: 6px 0;
}

.sys-detail-row.is-wide { align-items: start; }

.sys-json-inline {
  max-height: 112px;
  background: var(--spd-p-bg-muted);
}

.sys-rule-item {
  padding: 7px 10px;
  background: var(--spd-p-bg-muted);
}

.sys-rule-item:hover {
  background: var(--spd-p-primary-bg);
}

.sys-rule-num {
  background: var(--spd-p-primary);
  color: var(--spd-p-text-on-primary);
}

/* ---------- 响应式 ---------- */
@media (max-width: 1000px) {
  .sys-two-col { grid-template-columns: 1fr; }
}

@media (max-width: 640px) {
  .sys-page { padding: 12px; }
}
</style>
