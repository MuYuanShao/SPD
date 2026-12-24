<script setup lang="ts">
import ChargeCostDialog from './ChargeCostDialog.vue'
import JobWatchDialog from '../system/JobWatchDialog.vue'
import DepartmentPolicyDialog from '../../components/supply-chain/DepartmentPolicyDialog.vue'
/**
 * 系统配置（系统管理 / 系统配置）
 * ---------------------------------------------------------------------
 * 标准列表页结构：筛选区（SpdFilterBar）→ 列表（MdDataTableCard）→ 分页。
 * 新增 / 编辑统一走 BaseModal，动作按钮带 Lucide 图标与语义色。
 */
import { computed, onMounted, ref, watch } from 'vue'
import {
  CheckCircle2,
  Columns3,
  Pencil,
  Plus,
  Power,
  RefreshCw,
  Search
} from '@lucide/vue'
import McpConnectionSettings from '../../components/system/McpConnectionSettings.vue'
import { formatStatusText } from '../../utils/chineseDisplay'
import {
  createSystemConfig,
  fetchSystemConfigs,
  updateSystemConfig,
  updateSystemConfigStatus,
  type SystemConfigPayload,
  type SystemConfigRow
} from '../../api/systemConfig'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'

const configTypes = [
  { code: '',          label: '全部配置'     },
  { code: 'base',      label: '基础配置'     },
  { code: 'workflow',  label: '业务流程配置' },
  { code: 'permission',label: '权限配置'     },
  { code: 'parameter', label: '参数配置'     },
  { code: 'audit',     label: '日志审计'     },
  { code: 'data',      label: '数据管理'     },
  { code: 'integration', label: '系统集成'   }
]

const rows = ref<SystemConfigRow[]>([])
const loading = ref(false)
const error = ref('')
const actionMessage = ref('')
const actionError = ref('')
const activeType = ref('')
const keyword = ref('')
const status = ref('')
const dialogOpen = ref(false)
const dialogMode = ref<'create' | 'edit'>('create')
const editingId = ref<number | null>(null)

/* ===== 分页：页码 / 每页条数由页面持有，切换后重新发起列表请求 ===== */
const total = ref(0)
const page = ref(1)
const size = ref(20)

const form = ref<SystemConfigPayload>({
  configType: 'base',
  scopeType: 'global',
  scopeId: 'default',
  configKey: '',
  configValue: '{}',
  effectiveMode: 'realtime',
  expireTime: '',
  riskLevel: 'low',
  status: 1
})

/* ===== 列表列配置 ===== */
const SYSTEM_CONFIG_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'configType', label: '配置类型', width: 110, visible: true, weight: 4, minWidth: 100, maxWidth: 190 },
  { key: 'configName', label: '配置名称', width: 160, visible: true, flexible: true, idealWidth: 220, weight: 8, minWidth: 130, maxWidth: 320 },
  { key: 'scopeType', label: '适用范围', width: 100, visible: true, weight: 3, minWidth: 90, maxWidth: 160 },
  { key: 'scopeId', label: '适用对象', width: 110, visible: true, weight: 4, minWidth: 95, maxWidth: 220 },
  { key: 'configKey', label: '配置键', width: 150, visible: true, flexible: true, idealWidth: 210, weight: 6, minWidth: 120, maxWidth: 300 },
  { key: 'configValue', label: '配置值', width: 170, visible: true, flexible: true, idealWidth: 260, weight: 6, minWidth: 130, maxWidth: 380 },
  { key: 'effectiveMode', label: '生效方式', width: 100, visible: true, weight: 3, minWidth: 90, maxWidth: 170 },
  { key: 'riskLevel', label: '风险', width: 80, visible: true, weight: 2, minWidth: 72, maxWidth: 130 },
  { key: 'status', label: '状态', width: 80, visible: true, weight: 2, minWidth: 72, maxWidth: 130 },
  { key: 'createTime', label: '创建时间', width: 140, visible: true, weight: 4, minWidth: 125, maxWidth: 200 },
  { key: 'updateTime', label: '更新时间', width: 140, visible: true, weight: 4, minWidth: 125, maxWidth: 200 },
  // 「操作」列是最后一列，用 fill 标记吃掉表格右侧剩余空白。
  { key: 'actions', label: '操作', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 400, fill: true }
]

const systemConfigCols = useListColumns({
  storageKey: 'spd-system-config-cols-v1',
  defaults: SYSTEM_CONFIG_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const systemConfigTableRef = systemConfigCols.tableRef
const isSystemConfigColVisible = (key: string) => systemConfigCols.isColumnVisible(key)
const systemConfigColBinding = (key: string) => systemConfigCols.columnBinding(key)

/** 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。 */
const systemConfigActionFix = useActionColumnFix()
const systemConfigActionFixed = computed(() => systemConfigActionFix.actionFixedBinding.value)

watch(
  [systemConfigTableRef],
  () => {
    systemConfigActionFix.observe(systemConfigTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const systemConfigColSettingsAnchorRef = ref<HTMLElement | null>(null)
const systemConfigColSettingsPopRef = ref<HTMLElement | null>(null)
const systemConfigColSettingsPop = useColSettingsPopover({
  open: systemConfigCols.settingsOpen,
  anchorRef: systemConfigColSettingsAnchorRef,
  popRef: systemConfigColSettingsPopRef
})

function labelFor(code: string) {
  return configTypes.find(t => t.code === code)?.label ?? code
}

/**
 * 载入系统配置列表（分页）。
 *
 * 请求始终带上 page / size；响应统一规整为标准分页结构
 * `rows` / `total` / `page` / `size`：
 *   - 后端已按页返回分页结构 → 直接取 rows / total（服务端分页）；
 *   - 后端仍返回整份数组 → 在本页按页切片，total 取整份长度。
 */
async function loadConfigs() {
  loading.value = true
  error.value = ''
  actionError.value = ''

  try {
    const query = {
      configType: activeType.value,
      keyword: keyword.value,
      status: status.value,
      page: page.value,
      size: size.value
    }
    const data = await fetchSystemConfigs(query)
    if (Array.isArray(data)) {
      const all = data as SystemConfigRow[]
      total.value = all.length
      const start = (page.value - 1) * size.value
      rows.value = all.slice(start, start + size.value)
    } else {
      const paged = data as unknown as { rows?: SystemConfigRow[]; total?: number; page?: number; size?: number }
      const list = paged.rows ?? []
      rows.value = list
      total.value = Number(paged.total ?? list.length)
      if (paged.page && paged.page !== page.value) page.value = paged.page
    }
  } catch (err) {
    error.value = err instanceof Error ? err.message : '系统配置加载失败'
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

/** 关键字查询：回到第一页再请求。 */
function onSearch() {
  page.value = 1
  loadConfigs()
}

/** 切换页码：筛选条件不变，重新发起请求。 */
function changePage(next: number) {
  page.value = next
  loadConfigs()
}

/** 切换每页条数：回到第一页重新请求。 */
function changePageSize(next: number) {
  size.value = Math.min(200, Math.max(1, Math.floor(next)))
  page.value = 1
  loadConfigs()
}

function resetQuery() {
  keyword.value = ''
  status.value = ''
  page.value = 1
  loadConfigs()
}

function selectType(type: string) {
  activeType.value = type
  page.value = 1
  loadConfigs()
}

function emptyForm() {
  form.value = {
    configType: activeType.value || 'base',
    scopeType: 'global',
    scopeId: 'default',
    configKey: '',
    configValue: '{}',
    effectiveMode: 'realtime',
    expireTime: '',
    riskLevel: 'low',
    status: 1
  }
}

function openCreate() {
  actionError.value = ''
  actionMessage.value = ''
  dialogMode.value = 'create'
  editingId.value = null
  emptyForm()
  dialogOpen.value = true
}

function openEdit(row: SystemConfigRow) {
  actionError.value = ''
  actionMessage.value = ''
  dialogMode.value = 'edit'
  editingId.value = row.configId
  form.value = {
    configType: row.configType,
    scopeType: row.scopeType,
    scopeId: row.scopeId,
    configKey: row.configKey,
    configValue: row.configValue,
    effectiveMode: row.effectiveMode,
    expireTime: row.expireTime === '-' ? '' : row.expireTime,
    riskLevel: row.riskLevel === '-' ? 'low' : row.riskLevel,
    status: row.status === '启用' ? 1 : 0
  }
  dialogOpen.value = true
}

async function saveConfig() {
  actionError.value = ''
  actionMessage.value = ''

  try {
    if (!['inventory.issue_strategy','settlement.campus_basis','settlement.campus_grouping'].includes(form.value.configKey)) JSON.parse(form.value.configValue)
    if (dialogMode.value === 'create') {
      await createSystemConfig(form.value)
      actionMessage.value = '系统配置已新增'
    } else if (editingId.value != null) {
      await updateSystemConfig(editingId.value, form.value)
      actionMessage.value = '系统配置已更新'
    }
    dialogOpen.value = false
    await loadConfigs()
  } catch (err) {
    actionError.value = err instanceof SyntaxError ? '配置值必须是合法 JSON' : err instanceof Error ? err.message : '保存失败'
  }
}

async function toggleStatus(row: SystemConfigRow) {
  actionError.value = ''
  actionMessage.value = ''
  try {
    await updateSystemConfigStatus(row.configId, row.status === '启用' ? 0 : 1)
    actionMessage.value = `${row.configName} 已${row.status === '启用' ? '停用' : '启用'}`
    await loadConfigs()
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : '状态更新失败'
  }
}

onMounted(loadConfigs)
</script>

<template>
  <div class="sys-page spd-unified-list">

    <MdPageHeader
      title="系统配置"
      :loading="loading"
      :show-refresh="false"
      @refresh="loadConfigs"
    />

    <!-- 类型导航 Tab -->
    <div class="sys-tabs">
      <button
        v-for="item in configTypes"
        :key="item.code"
        type="button"
        :class="['sys-tab', { active: activeType === item.code }]"
        @click="selectType(item.code)"
      >
        {{ item.label }}
      </button>
    </div>

    <McpConnectionSettings v-if="activeType === 'integration'" @saved="loadConfigs" />

    <!-- 筛选区 -->
    <SpdFilterBar :loading="loading" @submit="onSearch" @reset="resetQuery">
      <label>
        <span>关键字</span>
        <input v-model.trim="keyword" class="md-input" type="search" placeholder="配置键 / 配置名" autocomplete="off" @keyup.enter="onSearch" />
      </label>
      <label>
        <span>状态</span>
        <el-select v-model="status" popper-class="spd-select-popper" placeholder="全部" @change="onSearch">
          <el-option label="全部" value="" />
          <el-option label="启用" value="启用" />
          <el-option label="停用" value="停用" />
        </el-select>
      </label>
    </SpdFilterBar>

    <!-- 消息 -->
    <div v-if="actionMessage" class="sys-msg" role="alert">{{ actionMessage }}</div>
    <div v-if="actionError" class="sys-error" role="alert">{{ actionError }}</div>

    <!-- 配置表 -->
    <MdDataTableCard :loading="loading">
      <template #toolbar>
        <JobWatchDialog />
        <ChargeCostDialog />
        <DepartmentPolicyDialog />
          <SpdButton label="新增配置" tone="primary" @click="openCreate">
          <template #icon><Plus :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="systemConfigColSettingsAnchorRef"
            @click="systemConfigCols.settingsOpen.value = !systemConfigCols.settingsOpen.value">
            <template #icon><Columns3 :size="16" /></template>
          </SpdButton>
          <SpdColumnSettings
            v-if="systemConfigCols.settingsOpen.value"
            ref="systemConfigColSettingsPopRef"
            :class="{ 'is-align-right': systemConfigColSettingsPop.align.value === 'right', 'is-align-up': systemConfigColSettingsPop.vertical.value === 'up' }"
            :style="systemConfigColSettingsPop.popStyle.value"
            :columns="systemConfigCols.columns.value"
            :visible-column-count="systemConfigCols.visibleColumnCount.value"
            @toggle="systemConfigCols.setColumnVisible"
            @move="systemConfigCols.moveColumn"
            @reset="systemConfigCols.resetColumns()"
            @confirm="systemConfigCols.settingsOpen.value = false"
          />
        </div>
      </template>

      <div class="ulc-table-wrap">
        <el-table
          ref="systemConfigTableRef"
          v-loading="loading"
          :data="rows"
          stripe
          border
          row-key="configId"
          class="ulc-table is-sticky"
          max-height="560"
          style="width: 100%"
          :empty-text="loading ? '正在加载系统配置…' : '暂无配置'"
          @header-dragend="(width: number, oldWidth: number, column: any) => systemConfigCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
          <el-table-column
            column-key="configType"
            v-if="isSystemConfigColVisible('configType')"
            prop="configType"
            v-bind="systemConfigColBinding('configType')"
          >
            <template #header>
              <span class="ulc-th-text">配置类型</span>
            </template>
            <template #default="{ row }">
              <span class="sys-tag">{{ labelFor(row.configType) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="configName"
            v-if="isSystemConfigColVisible('configName')"
            prop="configName"
            v-bind="systemConfigColBinding('configName')"
          >
            <template #header>
              <span class="ulc-th-text">配置名称</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-strong ulc-wrap-text">{{ row.configName }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="scopeType"
            v-if="isSystemConfigColVisible('scopeType')"
            prop="scopeType"
            v-bind="systemConfigColBinding('scopeType')"
          >
            <template #header>
              <span class="ulc-th-text">适用范围</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.scopeType }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="scopeId"
            v-if="isSystemConfigColVisible('scopeId')"
            prop="scopeId"
            v-bind="systemConfigColBinding('scopeId')"
          >
            <template #header>
              <span class="ulc-th-text">适用对象</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.scopeId }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="configKey"
            v-if="isSystemConfigColVisible('configKey')"
            prop="configKey"
            v-bind="systemConfigColBinding('configKey')"
          >
            <template #header>
              <span class="ulc-th-text">配置键</span>
            </template>
            <template #default="{ row }">
              <span class="sys-tag is-code ulc-wrap-text">{{ row.configKey }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="configValue"
            v-if="isSystemConfigColVisible('configValue')"
            prop="configValue"
            v-bind="systemConfigColBinding('configValue')"
          >
            <template #header>
              <span class="ulc-th-text">配置值</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-mono ulc-wrap-text">{{ row.configValue }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="effectiveMode"
            v-if="isSystemConfigColVisible('effectiveMode')"
            prop="effectiveMode"
            v-bind="systemConfigColBinding('effectiveMode')"
          >
            <template #header>
              <span class="ulc-th-text">生效方式</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.effectiveMode }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="riskLevel"
            v-if="isSystemConfigColVisible('riskLevel')"
            prop="riskLevel"
            v-bind="systemConfigColBinding('riskLevel')"
          >
            <template #header>
              <span class="ulc-th-text">风险</span>
            </template>
            <template #default="{ row }">
              <span :class="['sys-chip', `is-risk-${row.riskLevel}`]">
                {{ row.riskLevel === 'high' ? '高' : row.riskLevel === 'medium' ? '中' : '低' }}
              </span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="status"
            v-if="isSystemConfigColVisible('status')"
            prop="status"
            v-bind="systemConfigColBinding('status')"
          >
            <template #header>
              <span class="ulc-th-text">状态</span>
            </template>
            <template #default="{ row }">
              <span :class="['sys-badge', row.status === '启用' ? 'is-active' : 'is-stopped']">
                {{ formatStatusText(row.status) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="createTime"
            v-if="isSystemConfigColVisible('createTime')"
            prop="createTime"
            v-bind="systemConfigColBinding('createTime')"
          >
            <template #header>
              <span class="ulc-th-text">创建时间</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-time">{{ row.createTime || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="updateTime"
            v-if="isSystemConfigColVisible('updateTime')"
            prop="updateTime"
            v-bind="systemConfigColBinding('updateTime')"
          >
            <template #header>
              <span class="ulc-th-text">更新时间</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-time">{{ row.updateTime }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="actions"
            v-if="isSystemConfigColVisible('actions')"
            label="操作"
            v-bind="systemConfigColBinding('actions')"
            :fixed="systemConfigActionFixed"
          >
            <template #header>
              <span class="ulc-th-text">操作</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-actions">
                <button class="ulc-action" type="button" @click="openEdit(row)"><Pencil :size="13" /> 编辑</button>
                <button class="ulc-action" :class="row.status === '启用' ? 'is-danger' : 'is-success'" type="button" @click="toggleStatus(row)">
                  <Power :size="13" /> {{ row.status === '启用' ? '停用' : '启用' }}
                </button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>
      <template #pagination>
        <MdPagination
          :page="page"
          :total-pages="Math.max(1, Math.ceil(total / size))"
          :total="total"
          :size="size"
          :loading="loading"
          @update:page="changePage"
          @update:size="changePageSize"
        />
      </template>
    </MdDataTableCard>

    <!-- 弹窗 -->
    <BaseModal
      :open="dialogOpen"
      :title="dialogMode === 'create' ? '新增配置' : '编辑配置'"
      subtitle="系统配置"
      width="640px"
      @close="dialogOpen = false"
    >
      <template #body>
        <div class="sys-form-grid">
          <label><span>配置类型</span>
            <el-select v-model="form.configType" popper-class="spd-select-popper" placeholder="请选择配置类型">
              <el-option v-for="t in configTypes.filter(t => t.code)" :key="t.code" :label="t.label" :value="t.code" />
            </el-select>
          </label>
          <label><span>适用范围</span>
            <el-select v-model="form.scopeType" popper-class="spd-select-popper" placeholder="请选择适用范围">
              <el-option label="全局" value="global" />
              <el-option label="科室" value="department" />
              <el-option label="库房" value="warehouse" />
              <el-option label="角色" value="role" />
            </el-select>
          </label>
          <label><span>适用对象</span><input v-model.trim="form.scopeId" class="md-input" /></label>
          <label><span>配置键</span><input v-model.trim="form.configKey" class="md-input" /></label>
          <label><span>生效方式</span>
            <el-select v-model="form.effectiveMode" popper-class="spd-select-popper" placeholder="请选择生效方式">
              <el-option label="实时生效" value="realtime" />
              <el-option label="定时生效" value="scheduled" />
              <el-option label="手动发布" value="manual" />
            </el-select>
          </label>
          <label><span>风险等级</span>
            <el-select v-model="form.riskLevel" popper-class="spd-select-popper" placeholder="请选择风险等级">
              <el-option label="低" value="low" />
              <el-option label="中" value="medium" />
              <el-option label="高" value="high" />
            </el-select>
          </label>
          <label><span>失效日期</span><el-date-picker v-model="form.expireTime" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择日期" clearable class="md-input" popper-class="spd-select-popper" /></label>
          <label><span>状态</span>
            <el-select v-model="form.status" popper-class="spd-select-popper" placeholder="请选择状态">
              <el-option label="启用" :value="1" />
              <el-option label="停用" :value="0" />
            </el-select>
          </label>
          <label v-if="form.configKey === 'inventory.issue_strategy'" class="wide"><span>散货出库策略</span>
            <el-select v-model="form.configValue" placeholder="请选择出库策略">
              <el-option label="近效期先出（默认）" value="FEFO" />
              <el-option label="先进先出" value="FIFO" />
            </el-select>
          </label>
          <label v-else-if="form.configKey === 'settlement.campus_basis'" class="wide"><span>结算院区归属</span>
            <el-select v-model="form.configValue">
              <el-option label="采购院区（采购订单归属科室）" value="purchase" />
              <el-option label="原入库院区（验收仓库）" value="receipt" />
              <el-option label="触发院区（签收、消耗或计费仓库）" value="trigger" />
            </el-select>
            <small>仅影响新出单的明细。无法追溯的院区显示为未归属。</small>
          </label>
          <label v-else-if="form.configKey === 'settlement.campus_grouping'" class="wide"><span>院区结算出单方式</span>
            <el-select v-model="form.configValue">
              <el-option label="按归属院区拆单" value="campus" />
              <el-option label="合并出单，保留明细院区" value="combined" />
            </el-select>
          </label>
          <label v-else class="wide"><span>配置值 JSON</span><textarea v-model.trim="form.configValue" class="md-textarea" rows="3" /></label>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="dialogOpen = false" />
        <SpdButton label="保存" tone="success" @click="saveConfig">
          <template #icon><CheckCircle2 :size="15" /></template>
        </SpdButton>
      </template>
    </BaseModal>

  </div>
</template>

<style scoped>
/* =====================================================================
   系统管理 · 系统配置
   ---------------------------------------------------------------------
   紧凑白底布局；表格外观统一由 .ulc-table 提供，本页只补特有样式。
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

/* ---------- Tab ---------- */
.sys-tabs {
  display: flex;
  align-items: center;
  gap: 4px;
  overflow-x: auto;
  padding: 0 4px;
}

.sys-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s;
  border-radius: 6px 6px 0 0;
  white-space: nowrap;
}

.sys-tab:hover {
  color: var(--spd-primary);
  background: var(--spd-p-primary-bg);
}

.sys-tab.active {
  color: var(--spd-primary);
  border-bottom-color: var(--spd-primary);
  background: var(--spd-p-primary-bg);
  font-weight: 600;
}

/* ---------- 列表卡片占满剩余高度 ---------- */
.sys-page > .md-table-card {
  flex: 1 1 auto;
  min-height: 320px;
}

/* ---------- 消息条 ---------- */
.sys-msg {
  display: flex;
  align-items: center;
  padding: 8px 14px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  box-shadow: var(--spd-p-shadow-1);
}

.sys-error {
  display: flex;
  align-items: center;
  padding: 8px 14px;
  background: var(--spd-p-danger-bg);
  border: 1px solid var(--spd-p-danger-border);
  border-radius: 8px;
  color: var(--spd-p-danger-strong);
  font-size: var(--spd-font-size-sm);
  box-shadow: var(--spd-p-shadow-1);
}

/* ---------- Tag / Chip / Badge ---------- */
.sys-tag {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--spd-p-border);
  border-radius: 999px;
  padding: 2px 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  text-align: center;
  max-width: 100%;
  min-width: 0;
  white-space: normal;
  overflow-wrap: anywhere;
}

.sys-tag.is-code {
  border-radius: 6px;
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-sm);
  word-break: break-word;
}

/* 风险等级（语义色：高红 / 中橙 / 低绿） */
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

.sys-chip.is-risk-high {
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
  border-color: var(--spd-p-danger-border);
}

.sys-chip.is-risk-medium {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
  border-color: var(--spd-p-warning-border);
}

.sys-chip.is-risk-low {
  color: var(--spd-p-primary-strong);
  background: var(--spd-p-success-bg);
  border-color: var(--spd-p-success);
}

/* 状态 badge */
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

/* ---------- 表单 ---------- */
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
  .sys-form-grid { grid-template-columns: 1fr; }
}
@media (max-width: 640px) {
  .sys-page { padding: 12px; }
}
</style>
