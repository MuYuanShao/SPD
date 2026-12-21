<script setup lang="ts">
/** 专项与合规下的系统操作记录，提供日志筛选、分页和变更详情。 */
import { computed, onMounted, ref, watch } from 'vue'
import { Clock, Columns3, Download, Eye, User } from '@lucide/vue'
import { useFillHeightTable } from '../../composables/useFillHeightTable'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { formatBusinessText } from '../../utils/chineseDisplay'
import { notifyError, resolveErrorMessage } from '../../composables/useNotify'
import {
  fetchAuditLogBizTypes,
  fetchAuditLogDetail,
  fetchAuditLogOperationTypes,
  fetchAuditLogs,
  type AuditLogFacet,
  type AuditLogBizTypeFacet,
  type AuditLogRow
} from '../../api/auditLogs'

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
   - fitMode 默认 'fixed'：每列宽度互相独立，拖拽某一列不影响其它列；
   - 列宽与列显隐持久化到 localStorage；
   - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const AUDIT_LOG_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'operatorName', label: '操作人', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'operationType', label: '操作类型', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 200 },
  { key: 'bizType', label: '业务类型', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'bizNo', label: '业务单据', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 280 },
  { key: 'bizId', label: '业务 ID', width: 140, visible: true, weight: 3, minWidth: 100, maxWidth: 220 },
  { key: 'ipAddress', label: 'IP', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'operationTime', label: '操作时间', width: 170, visible: true, weight: 4, minWidth: 140, maxWidth: 220 },
  { key: 'remark', label: '备注', width: 200, visible: true, flexible: true, idealWidth: 240, weight: 6, minWidth: 130, maxWidth: 340 },
  { key: 'actions', label: '操作', width: 110, visible: true, weight: 3, minWidth: 100, maxWidth: 180, fill: true }
]

const auditLogCols = useListColumns({
  storageKey: 'spd-audit-log-cols-v1',
  defaults: AUDIT_LOG_COL_DEFAULTS,
  // 混合策略：按权重把内容区宽度铺满给所有列，
  // 「备注」列额外享有「理想宽度优先」调剂。
  fitMode: 'hybrid',
  reservedWidth: 0
})

const auditLogTableRef = auditLogCols.tableRef
const fillHeightAuditLog = useFillHeightTable({ tableRef: auditLogTableRef })
const isAuditLogColVisible = (key: string) => auditLogCols.isColumnVisible(key)
const auditLogColBinding = (key: string) => auditLogCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const auditLogActionFix = useActionColumnFix()
const auditLogActionFixed = computed(() => auditLogActionFix.actionFixedBinding.value)

watch(
  [auditLogTableRef],
  () => {
    auditLogActionFix.observe(auditLogTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const auditLogColSettingsAnchorRef = ref<HTMLElement | null>(null)
const auditLogColSettingsPopRef = ref<HTMLElement | null>(null)
const auditLogColSettingsPop = useColSettingsPopover({
  open: auditLogCols.settingsOpen,
  anchorRef: auditLogColSettingsAnchorRef,
  popRef: auditLogColSettingsPopRef
})

const rows = ref<AuditLogRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)

const operationTypeFacets = ref<AuditLogFacet[]>([])
const bizTypeFacets = ref<AuditLogBizTypeFacet[]>([])

const query = ref({
  operatorName: '',
  operationType: '',
  bizType: '',
  bizNo: '',
  keyword: '',
  fromDate: '',
  toDate: ''
})

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailRow = ref<AuditLogRow | null>(null)
const detailError = ref('')
const activeTab = ref<'overview' | 'before' | 'after'>('overview')

const showBeforeAfter = computed(() => detailRow.value && (detailRow.value.beforeData || detailRow.value.afterData))
const beforeAfterEntries = computed(() => {
  const row = detailRow.value
  if (!row) return [] as Array<{ key: string; before: unknown; after: unknown; changed: boolean }>
  const before = (row.beforeData ?? {}) as Record<string, unknown>
  const after = (row.afterData ?? {}) as Record<string, unknown>
  const keys = new Set([...Object.keys(before), ...Object.keys(after)])
  return Array.from(keys)
    .sort()
    .map((key) => {
      const bv = before[key]
      const av = after[key]
      return {
        key,
        before: bv === undefined ? null : bv,
        after: av === undefined ? null : av,
        changed: JSON.stringify(bv ?? null) !== JSON.stringify(av ?? null)
      }
    })
})

function operationChipType(op?: string): 'create' | 'update' | 'delete' | 'export' | 'import' | 'login' | 'logout' | 'query' | 'approve' | 'default' {
  const o = (op ?? '').toUpperCase()
  if (/CREATE|新增|添加|创建/.test(o)) return 'create'
  if (/UPDATE|修改|编辑|更新/.test(o)) return 'update'
  if (/DELETE|REMOVE|删除|移除/.test(o)) return 'delete'
  if (/EXPORT|导出/.test(o)) return 'export'
  if (/IMPORT|导入/.test(o)) return 'import'
  if (/LOGIN|登录|登入/.test(o)) return 'login'
  if (/LOGOUT|登出|注销/.test(o)) return 'logout'
  if (/QUERY|查询|检索/.test(o)) return 'query'
  if (/APPROVE|REVIEW|审批|审核/.test(o)) return 'approve'
  return 'default'
}

async function loadList() {
  loading.value = true
  try {
    const data = await fetchAuditLogs({
      ...query.value,
      page: page.value,
      size: size.value
    })
    rows.value = data.rows
    total.value = data.total
  } catch (err: any) {
    notifyError(resolveErrorMessage(err, '系统操作记录加载失败'))
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

async function loadFacets() {
  try {
    const [ops, biz] = await Promise.all([
      fetchAuditLogOperationTypes(),
      fetchAuditLogBizTypes()
    ])
    operationTypeFacets.value = ops.operationTypes ?? []
    bizTypeFacets.value = biz.bizTypes ?? []
  } catch (err) {
    // Facets are advisory; non-blocking.
    operationTypeFacets.value = []
    bizTypeFacets.value = []
  }
}

function onSearch() {
  page.value = 1
  loadList()
}

function onReset() {
  query.value = { operatorName: '', operationType: '', bizType: '', bizNo: '', keyword: '', fromDate: '', toDate: '' }
  page.value = 1
  loadList()
}

function changePage(p: number) {
  page.value = p
  loadList()
}

function changePageSize(s: number) {
  size.value = Math.min(200, Math.max(1, Math.floor(s)))
  page.value = 1
  loadList()
}

async function openDetail(row: AuditLogRow) {
  detailOpen.value = true
  detailLoading.value = true
  detailRow.value = row
  detailError.value = ''
  activeTab.value = 'overview'
  try {
    const data = await fetchAuditLogDetail(row.auditId)
    if (data.audit) detailRow.value = data.audit
  } catch (err: any) {
    detailError.value = err?.message || '系统操作记录详情加载失败'
  } finally {
    detailLoading.value = false
  }
}

function closeDetail() {
  detailOpen.value = false
  detailRow.value = null
  detailError.value = ''
}

function exportJson() {
  if (!rows.value.length) return
  const exportRows = rows.value.map((row) => ({
    auditId: row.auditId,
    operatorName: row.operatorName,
    operationType: row.operationType,
    bizType: row.bizType,
    bizId: row.bizId,
    bizNo: row.bizNo,
    ipAddress: row.ipAddress,
    operationTime: row.operationTime,
    remark: row.remark
  }))
  const blob = new Blob([JSON.stringify(exportRows, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `audit-log-${new Date().toISOString().slice(0, 10)}.json`
  link.click()
  URL.revokeObjectURL(url)
}

function valuePreview(v: unknown): string {
  if (v === null || v === undefined) return '—'
  if (typeof v === 'string') return v
  try { return JSON.stringify(v) } catch { return String(v) }
}

onMounted(() => {
  loadFacets()
  loadList()
})

watch(() => query.value.bizType, (v) => {
  // 业务类型由下拉直接选定后即时查询（保持原有交互）
  if (v) {
    page.value = 1
    loadList()
  }
})
</script>

<template>
  <div class="audit-log-page spd-unified-list">
    <MdPageHeader title="系统操作记录" :loading="loading" @refresh="loadList" />

    <SpdFilterBar @submit="onSearch" @reset="onReset" :reset-disabled="loading" :loading="loading">
      <label>
        <span>操作人</span>
        <input v-model.trim="query.operatorName" class="md-input" type="search" placeholder="模糊查询操作人姓名" autocomplete="off" @keyup.enter="onSearch" />
      </label>
      <label>
        <span>操作类型</span>
        <el-select v-model="query.operationType" popper-class="spd-select-popper" placeholder="全部">
          <el-option label="全部" value="" />
          <el-option v-for="f in operationTypeFacets" :key="f.operationType" :label="`${formatBusinessText(f.operationType)} (${f.total})`" :value="f.operationType" />
        </el-select>
      </label>
      <label>
        <span>业务类型</span>
        <el-select v-model="query.bizType" popper-class="spd-select-popper" placeholder="全部">
          <el-option label="全部" value="" />
          <el-option v-for="f in bizTypeFacets" :key="f.bizType" :label="`${formatBusinessText(f.bizType)} (${f.total})`" :value="f.bizType" />
        </el-select>
      </label>
      <label>
        <span>业务单据号</span>
        <input v-model.trim="query.bizNo" class="md-input" type="search" placeholder="模糊查询业务单据号" autocomplete="off" @keyup.enter="onSearch" />
      </label>
      <label>
        <span>关键字</span>
        <input v-model.trim="query.keyword" class="md-input" type="search" placeholder="备注 / IP" autocomplete="off" @keyup.enter="onSearch" />
      </label>
      <label>
        <span>开始日期</span>
        <el-date-picker v-model="query.fromDate" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择开始日期" clearable class="md-input" popper-class="spd-select-popper" />
      </label>
      <label>
        <span>结束日期</span>
        <el-date-picker v-model="query.toDate" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择结束日期" clearable class="md-input" popper-class="spd-select-popper" />
      </label>
    </SpdFilterBar>

    <MdDataTableCard :loading="loading">
      <template #toolbar>
        <SpdButton label="导出当前页" tone="info" :disabled="!rows.length" @click="exportJson">
          <template #icon><Download :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="auditLogColSettingsAnchorRef"
            @click="auditLogCols.settingsOpen.value = !auditLogCols.settingsOpen.value">
            <template #icon><Columns3 :size="16" /></template>
          </SpdButton>
          <SpdColumnSettings
            v-if="auditLogCols.settingsOpen.value"
            ref="auditLogColSettingsPopRef"
            :class="{
              'is-align-right': auditLogColSettingsPop.align.value === 'right',
              'is-align-up': auditLogColSettingsPop.vertical.value === 'up'
            }"
            :style="auditLogColSettingsPop.popStyle.value"
            :columns="auditLogCols.columns.value"
            :visible-column-count="auditLogCols.visibleColumnCount.value"
            @toggle="auditLogCols.setColumnVisible"
            @move="auditLogCols.moveColumn"
            @reset="auditLogCols.resetColumns()"
            @confirm="auditLogCols.settingsOpen.value = false"
          />
        </div>
      </template>

      <div class="ulc-table-wrap">
        <el-table
          ref="auditLogTableRef"
          v-loading="loading"
          :data="rows"
          row-key="auditId"
          border
          stripe
          class="ulc-table is-sticky"
          :max-height="fillHeightAuditLog.maxHeight"
          style="width: 100%"
          :empty-text="'暂无系统操作记录'"
          @header-dragend="(width: number, oldWidth: number, column: any) => auditLogCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
          <el-table-column
            column-key="operatorName"
            v-if="isAuditLogColVisible('operatorName')"
            label="操作人"
            v-bind="auditLogColBinding('operatorName')"
          >
            <template #header>
              <span class="ulc-th-text">操作人</span>
            </template>
            <template #default="{ row }">
              <i class="sys-cell-icon"><User :size="13" /></i>
              <span class="ulc-strong ulc-wrap-text">{{ row.operatorName || '系统' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="operationType"
            v-if="isAuditLogColVisible('operationType')"
            label="操作类型"
            v-bind="auditLogColBinding('operationType')"
          >
            <template #header>
              <span class="ulc-th-text">操作类型</span>
            </template>
            <template #default="{ row }">
              <span :class="['sys-chip', `is-op-${operationChipType(row.operationType)}`]" :title="row.operationType">
                {{ formatBusinessText(row.operationType) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="bizType"
            v-if="isAuditLogColVisible('bizType')"
            label="业务类型"
            v-bind="auditLogColBinding('bizType')"
          >
            <template #header>
              <span class="ulc-th-text">业务类型</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text" :title="row.bizType">{{ formatBusinessText(row.bizType) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="bizNo"
            v-if="isAuditLogColVisible('bizNo')"
            label="业务单据"
            v-bind="auditLogColBinding('bizNo')"
          >
            <template #header>
              <span class="ulc-th-text">业务单据</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-strong ulc-wrap-text">{{ row.bizNo || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="bizId"
            v-if="isAuditLogColVisible('bizId')"
            label="业务 ID"
            v-bind="auditLogColBinding('bizId')"
          >
            <template #header>
              <span class="ulc-th-text">业务 ID</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-mono ulc-wrap-text">{{ row.bizId ?? '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="ipAddress"
            v-if="isAuditLogColVisible('ipAddress')"
            label="IP"
            v-bind="auditLogColBinding('ipAddress')"
          >
            <template #header>
              <span class="ulc-th-text">IP</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-mono ulc-wrap-text">{{ row.ipAddress || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="operationTime"
            v-if="isAuditLogColVisible('operationTime')"
            label="操作时间"
            v-bind="auditLogColBinding('operationTime')"
          >
            <template #header>
              <span class="ulc-th-text">操作时间</span>
            </template>
            <template #default="{ row }">
              <i class="sys-cell-icon is-muted"><Clock :size="13" /></i>
              <span class="ulc-time">{{ row.operationTime || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="remark"
            v-if="isAuditLogColVisible('remark')"
            label="备注"
            v-bind="auditLogColBinding('remark')"
          >
            <template #header>
              <span class="ulc-th-text">备注</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text" :title="row.remark || ''">{{ row.remark || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="actions"
            v-if="isAuditLogColVisible('actions')"
            label="操作"
            v-bind="auditLogColBinding('actions')"
            align="center"
            :fixed="auditLogActionFixed"
          >
            <template #header>
              <span class="ulc-th-text">操作</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-actions">
                <button class="ulc-action is-info" type="button" @click="openDetail(row)">
                  <Eye :size="14" /> 详情
                </button>
              </div>
            </template>
          </el-table-column>
          <template #empty>
            <MdEmptyState text="暂无系统操作记录" hint="调整筛选条件或稍后重试" />
          </template>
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

    <BaseModal
      :open="detailOpen"
      title="系统操作记录详情"
      subtitle="专项与合规"
      width="880px"
      body-flex
      @close="closeDetail"
    >
      <template #body>
        <div v-if="detailLoading" class="audit-detail-message">正在加载详情…</div>
        <div v-else-if="detailError" class="audit-detail-message is-error" role="alert">{{ detailError }}</div>
        <template v-else-if="detailRow">
          <div class="audit-detail-grid">
            <article>
              <span>操作人</span>
              <strong>{{ detailRow.operatorName || '系统' }}</strong>
            </article>
            <article>
              <span>操作类型</span>
              <strong>
                <span :class="['sys-chip', `is-op-${operationChipType(detailRow.operationType)}`]">
                  {{ formatBusinessText(detailRow.operationType) }}
                </span>
              </strong>
            </article>
            <article>
              <span>业务类型</span>
              <strong>{{ formatBusinessText(detailRow.bizType) }}</strong>
            </article>
            <article>
              <span>业务单据号</span>
              <strong>{{ detailRow.bizNo || '-' }}</strong>
            </article>
            <article>
              <span>业务 ID</span>
              <strong>{{ detailRow.bizId ?? '-' }}</strong>
            </article>
            <article>
              <span>IP 地址</span>
              <strong>{{ detailRow.ipAddress || '-' }}</strong>
            </article>
            <article>
              <span>操作时间</span>
              <strong>{{ detailRow.operationTime || '-' }}</strong>
            </article>
            <article class="wide">
              <span>备注</span>
              <strong>{{ detailRow.remark || '-' }}</strong>
            </article>
          </div>

          <div v-if="showBeforeAfter" class="audit-diff-tabs">
            <button type="button" :class="{ 'is-active': activeTab === 'overview' }" @click="activeTab = 'overview'">变更对比</button>
            <button type="button" :class="{ 'is-active': activeTab === 'before' }" @click="activeTab = 'before'">变更前</button>
            <button type="button" :class="{ 'is-active': activeTab === 'after' }" @click="activeTab = 'after'">变更后</button>
          </div>

          <div v-if="showBeforeAfter && activeTab === 'overview'" class="audit-diff-wrap">
            <table class="audit-diff-table">
              <thead>
                <tr>
                  <th style="width:160px">字段</th>
                  <th>变更前</th>
                  <th>变更后</th>
                  <th style="width:90px">状态</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="entry in beforeAfterEntries" :key="entry.key" :class="{ 'is-changed': entry.changed }">
                  <td><code>{{ entry.key }}</code></td>
                  <td><code>{{ valuePreview(entry.before) }}</code></td>
                  <td><code>{{ valuePreview(entry.after) }}</code></td>
                  <td>
                    <span :class="['sys-badge', entry.changed ? 'is-changed' : 'is-unchanged']">
                      {{ entry.changed ? '变更' : '无变化' }}
                    </span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <div v-else-if="showBeforeAfter && activeTab === 'before'" class="audit-json">
            <pre>{{ valuePreview(detailRow.beforeData) }}</pre>
          </div>
          <div v-else-if="showBeforeAfter && activeTab === 'after'" class="audit-json">
            <pre>{{ valuePreview(detailRow.afterData) }}</pre>
          </div>
        </template>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="closeDetail" />
      </template>
    </BaseModal>
  </div>
</template>

<style scoped>
/* 本页只补充「标准件覆盖不到」的内容层样式：
   详情弹窗内容、变更对比表、JSON 视图与操作类型状态条。
   页面外壳 / 筛选栏 / 按钮 / 表格均走全站标准。 */
.sys-cell-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: 4px;
  background: var(--spd-p-bg-muted);
  color: var(--spd-p-text-secondary);
  margin-right: 6px;
  vertical-align: -3px;
}

.sys-cell-icon.is-muted {
  background: transparent;
  color: var(--spd-p-text-muted);
}

/* 操作类型状态条：颜色编码语义（新增 / 修改 / 删除 …） */
.sys-chip {
  display: inline-flex;
  align-items: center;
  border: 1px solid;
  border-radius: 6px;
  padding: 2px 10px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  white-space: nowrap;
}

.sys-chip.is-op-create  { color: var(--spd-p-primary-strong); background: var(--spd-p-success-bg); border-color: var(--spd-p-success); }
.sys-chip.is-op-update  { color: var(--spd-p-info-strong); background: var(--spd-p-border); border-color: var(--spd-p-info-border); }
.sys-chip.is-op-delete  { color: var(--spd-p-danger-strong); background: var(--spd-p-danger-bg); border-color: var(--spd-p-danger-border); }
.sys-chip.is-op-export  { color: var(--spd-p-primary); background: var(--spd-p-info-bg); border-color: var(--spd-p-info-border); }
.sys-chip.is-op-import  { color: var(--spd-p-warning-text); background: var(--spd-p-warning-bg); border-color: var(--spd-p-warning-border); }
.sys-chip.is-op-login   { color: var(--spd-p-success-text); background: var(--spd-p-info-bg); border-color: var(--spd-p-success); }
.sys-chip.is-op-logout  { color: var(--spd-p-text-secondary); background: var(--spd-p-bg-muted); border-color: var(--spd-p-border-strong); }
.sys-chip.is-op-query   { color: var(--spd-p-primary); background: var(--spd-p-primary-bg); border-color: var(--spd-p-primary-hover); }
.sys-chip.is-op-approve { color: var(--spd-p-success-strong); background: var(--spd-p-success-bg); border-color: var(--spd-p-success-border); }
.sys-chip.is-op-default { color: var(--spd-p-text-secondary); background: var(--spd-p-bg-muted); border-color: var(--spd-p-border-strong); }

.sys-badge {
  display: inline-flex;
  align-items: center;
  border-radius: 999px;
  padding: 2px 10px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.sys-badge.is-changed {
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
  border: 1px solid var(--spd-p-danger-border);
}

.sys-badge.is-unchanged {
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
}

.audit-diff-wrap {
  margin-top: 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  overflow: auto;
}
</style>

<style scoped>
@import "../../styles/system/audit-log.css";
</style>
