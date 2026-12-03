<script setup lang="ts">
/**
 * 系统操作记录（审计日志）—— 专项与合规模块组。
 *
 * 页面职责：按操作人 / 操作类型 / 业务类型 / 单据号 / 关键字 / 时间范围检索
 * 审计记录，查看单条记录的变更前 / 变更后快照，并导出当前页数据。
 *
 * 视觉标准（与标准页「待审批目录」一致）：
 *   - 筛选区：SpdFilterBar（唯一筛选栏实现，栅格自适应 + 右侧操作区）；
 *     「更多」为**行内展开**次要筛选条件，采用 SpdFilterBar 自带的
 *     `collapsible` 折叠能力（与「医院商品目录」标准页完全同款）；
 *   - 动作条：MdDataTableCard 的 toolbar 插槽，业务动作靠左、「列设置」最右；
 *   - 表格  ：ulc-table 统一表格 + SpdStatusChip 状态条 + useActionColumnFix；
 *   - 弹窗  ：统一使用 BaseModal（主色竖条 + 主副标题 + 关闭按钮 + 右对齐底部按钮）。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { Columns3, Download, Eye, RefreshCw, Search, X } from '@lucide/vue'
import { useFillHeightTable } from '../../composables/useFillHeightTable'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { notifyError, notifySuccess, resolveErrorMessage } from '../../composables/useNotify'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import SpdButton from '../../components/common/SpdButton.vue'
import SpdColumnSettings from '../../components/common/SpdColumnSettings.vue'
import {
  fetchAuditLogBizTypes,
  fetchAuditLogDetail,
  fetchAuditLogOperationTypes,
  fetchAuditLogs,
  type AuditLogBizTypeFacet,
  type AuditLogFacet,
  type AuditLogRow
} from '../../api/auditLogs'

/* =============================================================================
 * 操作类型 / 业务类型的中文名称
 * -----------------------------------------------------------------------------
 * 审计记录里的 operation_type / biz_type 是后端写入的英文枚举。
 * 通用 formatBusinessText 会把未登记的英文枚举统一显示为「系统操作」，
 * 导致筛选下拉里出现 20 多个同名选项（"系统操作 (610)" / "系统操作 (45)" …），
 * 用户根本无法区分、也无法有效筛选。
 *
 * 因此本页在本地维护一份**面向审计域**的枚举中文表：
 *   - 下拉选项、表格状态条、详情弹窗共用同一份名称；
 *   - 查不到映射时回退到通用 formatBusinessText。
 * ============================================================================= */
const AUDIT_OPERATION_TEXT: Record<string, string> = {
  view_report: '查看报表',
  submit: '提交',
  create: '新建',
  update: '修改',
  delete: '删除',
  approve: '审批通过',
  reject: '驳回',
  return: '退回',
  publish: '发布',
  renew: '续期',
  export_report: '导出报表',
  analyze: '分析',
  auto_generate: '系统自动生成',
  manual_generate: '人工生成',
  create_demand: '新建采购需求',
  confirm_loose_picking: '确认散货拣配',
  print_quota_label: '打印定数包标签',
  reverse_consumption: '反消耗',
  isolate_in_place: '就地隔离',
  create_stocktaking_sheet: '新建盘点单',
  create_quota_pack_task: '新建定数包打包任务',
  confirm_quota_pack_task: '确认定数包打包',
  recalculate_quota_pack_task: '重算定数包打包预留',
  create_quota_template: '新建定数包模板',
  billing_callback: '收费回调'
}

const AUDIT_BIZ_TEXT: Record<string, string> = {
  supplier_delivery_ledger_report: '供应商供货明细台账',
  spd_his_reconciliation_report: 'SPD消耗-HIS收费核对对账',
  inventory_movement_summary_report: '全院物资进销存汇总',
  centralized_procurement_progress_report: '集采执行进度',
  pending_product_application: '待审批目录',
  quota_package: '定数包',
  delivery: '配送单',
  department_requisition: '科室申领单',
  department_requisition_analysis: '科室申领分析',
  operational_closure: '运营闭环',
  settlement_bill: '结算单',
  license: '证照',
  purchase_demand: '采购需求',
  purchase_order: '采购订单',
  receiving_order: '收货单',
  recall: '召回隔离',
  high_value_charge: '高值耗材收费',
  inventory: '库存',
  system_notice: '系统通知'
}

/** 操作类型中文名（查不到时回退到通用映射） */
function operationText(value?: string | null): string {
  const raw = String(value ?? '').trim()
  if (!raw) return '-'
  return AUDIT_OPERATION_TEXT[raw] ?? raw
}

/** 业务类型中文名 */
function bizText(value?: string | null): string {
  const raw = String(value ?? '').trim()
  if (!raw) return '-'
  return AUDIT_BIZ_TEXT[raw] ?? raw
}

/**
 * 操作类型 → 状态条色调。
 * 语义与 SpdStatusChip 的建议映射保持一致：
 *   写操作（新建 / 修改 / 删除 / 提交）→ primary
 *   审批结果（通过 / 驳回 / 退回）→ success / danger
 *   查询与查看 → info
 *   系统自动生成 → neutral
 */
function operationTone(value?: string | null): SpdStatusChipTone {
  const raw = String(value ?? '').trim()
  if (/^(approve|publish|confirm_)/.test(raw)) return 'success'
  if (/^(reject|return|delete|revoke)/.test(raw)) return 'danger'
  if (/^(view_report|export_report|analyze)/.test(raw)) return 'info'
  if (/^(auto_generate|manual_generate)/.test(raw)) return 'neutral'
  if (/^(create|update|submit|renew|reverse_consumption|isolate_in_place|create_|confirm_|recalculate_)/.test(raw)) {
    return 'primary'
  }
  return 'neutral'
}

/* =============================================================================
 * 统一列表：列宽拖拽 + 列设置 + localStorage 持久化
 * ============================================================================= */
const AUDIT_LOG_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'operatorName', label: '操作人', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'operationType', label: '操作类型', width: 150, visible: true, weight: 4, minWidth: 120, maxWidth: 220 },
  { key: 'bizType', label: '业务类型', width: 180, visible: true, weight: 5, minWidth: 140, maxWidth: 260 },
  { key: 'bizNo', label: '业务单据', width: 190, visible: true, weight: 5, minWidth: 140, maxWidth: 280 },
  { key: 'bizId', label: '业务 ID', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'ipAddress', label: 'IP 地址', width: 150, visible: true, weight: 3, minWidth: 120, maxWidth: 200 },
  { key: 'operationTime', label: '操作时间', width: 170, visible: true, weight: 4, minWidth: 140, maxWidth: 220 },
  { key: 'remark', label: '备注', width: 220, visible: true, flexible: true, idealWidth: 260, weight: 6, minWidth: 150, maxWidth: 360 },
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
  auditLogTableRef,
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

/* =============================================================================
 * 数据与筛选
 * ============================================================================= */
const rows = ref<AuditLogRow[]>([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)

const operationTypeFacets = ref<AuditLogFacet[]>([])
const bizTypeFacets = ref<AuditLogBizTypeFacet[]>([])

/** 筛选条件：SpdFilterBar 的字段 */
const query = ref({
  operatorName: '',
  operationType: '',
  bizType: '',
  bizNo: '',
  keyword: '',
  fromDate: '',
  toDate: ''
})

/** 是否有任意筛选条件（用于「重置」按钮的可用态提示） */
const hasFilter = computed(() =>
  Object.values(query.value).some((value) => String(value ?? '').trim() !== '')
)

/**
 * 「更多」按钮的行内展开状态。
 *
 * 用户诉求：「更多」应该是**展开更多筛选条件（行内展开）**，而不是弹窗。
 * 因此次要筛选条件（业务单据号 / 关键字 / 起止日期）直接放在筛选栏字段区，
 * 点击「更多」在其下方展开，再次点击收起。
 *
 * 实现方式与「医院商品目录」标准页一致：使用 SpdFilterBar 自带的
 * `collapsible` 折叠能力（`:expanded` + `@toggle`），
 * 次要字段放在默认插槽的 <template v-if="moreFilterExpanded"> 里，
 * 与主字段共用同一个 auto-fit 栅格。
 */
const moreFilterExpanded = ref(false)

/** 切换「更多」筛选条件的行内展开 / 收起。 */
function toggleMoreFilters() {
  moreFilterExpanded.value = !moreFilterExpanded.value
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
  } catch (err) {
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
  void loadList()
}

function onReset() {
  query.value = { operatorName: '', operationType: '', bizType: '', bizNo: '', keyword: '', fromDate: '', toDate: '' }
  // 重置时收起「更多」次要筛选条件，保持筛选区回到初始高度
  moreFilterExpanded.value = false
  page.value = 1
  void loadList()
}

function changePage(p: number) {
  page.value = p
  void loadList()
}

function changePageSize(s: number) {
  size.value = Math.min(200, Math.max(1, Math.floor(s)))
  page.value = 1
  void loadList()
}

/* ---------------------------------------------------------------------
 * 日期区间约束：开始日期不能晚于结束日期
 * --------------------------------------------------------------------- */
function disableAfterEnd(date: Date) {
  if (!query.value.toDate) return false
  const end = new Date(`${query.value.toDate}T00:00:00`)
  return date.getTime() > end.getTime()
}

function disableBeforeStart(date: Date) {
  if (!query.value.fromDate) return false
  const start = new Date(`${query.value.fromDate}T00:00:00`)
  return date.getTime() < start.getTime()
}

/* =============================================================================
 * 详情弹窗
 * ============================================================================= */
const detailOpen = ref(false)
const detailLoading = ref(false)
const detailRow = ref<AuditLogRow | null>(null)
const detailError = ref('')
const activeTab = ref<'diff' | 'before' | 'after'>('diff')

/** 是否存在变更快照（存在时才显示「变更对比 / 变更前 / 变更后」页签） */
const showBeforeAfter = computed(
  () => Boolean(detailRow.value && (detailRow.value.beforeData || detailRow.value.afterData))
)

/** 变更对比表数据：字段 → 变更前 / 变更后 / 是否变化 */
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

async function openDetail(row: AuditLogRow) {
  detailOpen.value = true
  detailLoading.value = true
  detailRow.value = row
  detailError.value = ''
  activeTab.value = 'diff'
  try {
    const data = await fetchAuditLogDetail(row.auditId)
    if (data.audit) detailRow.value = data.audit
  } catch (err) {
    detailError.value = resolveErrorMessage(err, '系统操作记录详情加载失败')
  } finally {
    detailLoading.value = false
  }
}

function closeDetail() {
  detailOpen.value = false
  detailRow.value = null
  detailError.value = ''
}

/* =============================================================================
 * 导出当前页
 * ============================================================================= */
function exportJson() {
  if (!rows.value.length) {
    notifyError('当前页没有可导出的系统操作记录')
    return
  }
  const exportRows = rows.value.map((row) => ({
    auditId: row.auditId,
    operatorName: row.operatorName,
    operationType: operationText(row.operationType),
    bizType: bizText(row.bizType),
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
  notifySuccess(`已导出当前页 ${exportRows.length} 条系统操作记录`)
}

/** 单元格文本：空值统一显示占位符 */
function cellText(value?: string | number | null): string {
  if (value === null || value === undefined) return '-'
  const text = String(value).trim()
  return text === '' ? '-' : text
}

/** 变更值预览：对象 / 数组转 JSON 字符串 */
function valuePreview(v: unknown): string {
  if (v === null || v === undefined) return '—'
  if (typeof v === 'string') return v
  try {
    return JSON.stringify(v)
  } catch {
    return String(v)
  }
}

onMounted(() => {
  void loadFacets()
  void loadList()
})
</script>

<template>
  <section class="audit-log-page spd-unified-list">
    <MdPageHeader
      crumb="专项与合规"
      title="系统操作记录"
      :loading="loading"
      :show-refresh="false"
      @refresh="loadList"
    />

    <!-- 筛选区：统一使用 SpdFilterBar
         （字段栅格自适应 + 右侧独立操作区：更多 → 重置 → 查询）。
         次要筛选条件（业务单据号 / 关键字 / 起止日期）由「更多」按钮
         **行内展开**在其下方，采用 SpdFilterBar 自带的 `collapsible`
         折叠能力，与「医院商品目录」标准页完全同款。 -->
    <SpdFilterBar
      :loading="loading"
      :expanded="moreFilterExpanded"
      collapsible
      @submit="onSearch"
      @reset="onReset"
      @toggle="toggleMoreFilters"
    >
      <label>
        <span>操作人</span>
        <input
          v-model.trim="query.operatorName"
          class="md-input"
          type="text"
          placeholder="模糊查询操作人姓名"
          aria-label="操作人"
          autocomplete="off"
          @keyup.enter="onSearch"
        />
      </label>
      <label>
        <span>操作类型</span>
        <el-select
          v-model="query.operationType"
          placeholder="全部类型"
          clearable
          popper-class="spd-select-popper"
          aria-label="操作类型"
        >
          <el-option
            v-for="f in operationTypeFacets"
            :key="f.operationType"
            :label="`${operationText(f.operationType)} (${f.total})`"
            :value="f.operationType"
          />
        </el-select>
      </label>
      <label>
        <span>业务类型</span>
        <el-select
          v-model="query.bizType"
          placeholder="全部类型"
          clearable
          popper-class="spd-select-popper"
          aria-label="业务类型"
        >
          <el-option
            v-for="f in bizTypeFacets"
            :key="f.bizType"
            :label="`${bizText(f.bizType)} (${f.total})`"
            :value="f.bizType"
          />
        </el-select>
      </label>
      <!-- 次要筛选条件：「更多」按钮行内展开
           （与「医院商品目录」标准页同款：字段直接放进筛选栏的默认插槽，
             与主字段共用同一个 auto-fit 栅格，不再另起一套布局） -->
      <template v-if="moreFilterExpanded">
        <label>
          <span>业务单据号</span>
          <input
            v-model.trim="query.bizNo"
            class="md-input"
            type="text"
            placeholder="模糊查询业务单据号"
            aria-label="业务单据号"
            autocomplete="off"
            @keyup.enter="onSearch"
          />
        </label>
        <label>
          <span>关键字</span>
          <input
            v-model.trim="query.keyword"
            class="md-input"
            type="text"
            placeholder="备注 / IP 地址"
            aria-label="关键字"
            autocomplete="off"
            @keyup.enter="onSearch"
          />
        </label>
        <label>
          <span>开始日期</span>
          <el-date-picker
            v-model="query.fromDate"
            type="date"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            placeholder="选择日期"
            clearable
            popper-class="spd-select-popper"
            aria-label="开始日期"
            :disabled-date="disableAfterEnd"
          />
        </label>
        <label>
          <span>结束日期</span>
          <el-date-picker
            v-model="query.toDate"
            type="date"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            placeholder="选择日期"
            clearable
            popper-class="spd-select-popper"
            aria-label="结束日期"
            :disabled-date="disableBeforeStart"
          />
        </label>
      </template>
    </SpdFilterBar>

    <!-- 动作条：业务动作（导出 / 刷新）与次要动作（列设置）同在
         MdDataTableCard 的 toolbar 行内，按钮顺序「导出 → 刷新 → 列设置」，
         「列设置」固定为最后一个。 -->
    <MdDataTableCard>
      <template #toolbar>
        <SpdButton label="导出" tone="info" :disabled="!rows.length" @click="exportJson">
          <template #icon><Download :size="16" /></template>
        </SpdButton>
        <SpdButton label="刷新" tone="neutral" :disabled="loading" @click="loadList">
          <template #icon><RefreshCw :size="16" :class="{ 'md-spin': loading }" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton
            label="列设置"
            tone="warning"
            variant="ghost"
            ref="auditLogColSettingsAnchorRef"
            @click="auditLogCols.settingsOpen.value = !auditLogCols.settingsOpen.value"
          >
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
      <template #meta-extra>
        <span class="md-chip primary">共 {{ total.toLocaleString('zh-CN') }} 条</span>
      </template>

      <div class="ulc-table-wrap">
        <el-table
          ref="auditLogTableRef"
          v-loading="loading"
          class="ulc-table is-sticky"
          :data="rows"
          row-key="auditId"
          border
          stripe
          :max-height="fillHeightAuditLog.maxHeight"
          style="width: 100%"
          empty-text="暂无系统操作记录"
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
              <span class="ulc-strong ulc-wrap-text">{{ cellText(row.operatorName) }}</span>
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
              <SpdStatusChip
                :tone="operationTone(row.operationType)"
                :label="operationText(row.operationType)"
                :title="row.operationType"
              />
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
              <span class="ulc-wrap-text" :title="row.bizType">{{ bizText(row.bizType) }}</span>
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
              <span class="ulc-strong ulc-wrap-text">{{ cellText(row.bizNo) }}</span>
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
              <span class="ulc-mono ulc-wrap-text">{{ cellText(row.bizId) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="ipAddress"
            v-if="isAuditLogColVisible('ipAddress')"
            label="IP 地址"
            v-bind="auditLogColBinding('ipAddress')"
          >
            <template #header>
              <span class="ulc-th-text">IP 地址</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-mono ulc-wrap-text">{{ cellText(row.ipAddress) }}</span>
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
              <span class="ulc-time">{{ cellText(row.operationTime) }}</span>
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
              <span class="ulc-wrap-text" :title="row.remark || ''">{{ cellText(row.remark) }}</span>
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
            <MdEmptyState
              text="暂无系统操作记录"
              :hint="hasFilter ? '调整筛选条件后重新查询' : '系统产生业务操作后会在此记录'"
            />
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

    <!-- 详情弹窗：居中显示，标准弹窗头（主色竖条 + 主副标题 + 关闭按钮），
         底部按钮右对齐。变更对比 / 变更前 / 变更后用页签切换，
         不并排摆放多个列表。 -->
    <BaseModal
      :open="detailOpen"
      :title="`记录详情 · #${detailRow?.auditId ?? ''}`"
      subtitle="系统操作记录"
      size="lg"
      @close="closeDetail"
    >
      <template #body>
          <div class="audit-detail-body">
            <p v-if="detailLoading" class="audit-detail-message">正在加载详情...</p>
            <p v-else-if="detailError" class="audit-detail-message is-error">{{ detailError }}</p>
            <template v-else-if="detailRow">
              <div class="audit-detail-grid">
                <article>
                  <span>操作人</span>
                  <strong>{{ cellText(detailRow.operatorName) }}</strong>
                </article>
                <article>
                  <span>操作类型</span>
                  <strong>
                    <SpdStatusChip
                      :tone="operationTone(detailRow.operationType)"
                      :label="operationText(detailRow.operationType)"
                    />
                  </strong>
                </article>
                <article>
                  <span>业务类型</span>
                  <strong>{{ bizText(detailRow.bizType) }}</strong>
                </article>
                <article>
                  <span>业务单据号</span>
                  <strong>{{ cellText(detailRow.bizNo) }}</strong>
                </article>
                <article>
                  <span>业务 ID</span>
                  <strong>{{ cellText(detailRow.bizId) }}</strong>
                </article>
                <article>
                  <span>IP 地址</span>
                  <strong>{{ cellText(detailRow.ipAddress) }}</strong>
                </article>
                <article>
                  <span>操作时间</span>
                  <strong>{{ cellText(detailRow.operationTime) }}</strong>
                </article>
                <article class="wide">
                  <span>备注</span>
                  <strong>{{ cellText(detailRow.remark) }}</strong>
                </article>
              </div>

              <div v-if="showBeforeAfter" class="audit-diff-tabs">
                <button type="button" :class="{ 'is-active': activeTab === 'diff' }" @click="activeTab = 'diff'">
                  变更对比
                </button>
                <button type="button" :class="{ 'is-active': activeTab === 'before' }" @click="activeTab = 'before'">
                  变更前
                </button>
                <button type="button" :class="{ 'is-active': activeTab === 'after' }" @click="activeTab = 'after'">
                  变更后
                </button>
              </div>

              <template v-if="showBeforeAfter && activeTab === 'diff'">
                <table class="audit-diff-table">
                  <thead>
                    <tr>
                      <th>字段</th>
                      <th>变更前</th>
                      <th>变更后</th>
                      <th>状态</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="entry in beforeAfterEntries" :key="entry.key" :class="{ 'is-changed': entry.changed }">
                      <td><code>{{ entry.key }}</code></td>
                      <td><code>{{ valuePreview(entry.before) }}</code></td>
                      <td><code>{{ valuePreview(entry.after) }}</code></td>
                      <td>
                        <SpdStatusChip
                          :tone="entry.changed ? 'warning' : 'neutral'"
                          :label="entry.changed ? '变更' : '无变化'"
                        />
                      </td>
                    </tr>
                  </tbody>
                </table>
              </template>

              <div v-else-if="activeTab === 'before'" class="audit-json">
                <pre>{{ valuePreview(detailRow.beforeData) }}</pre>
              </div>
              <div v-else-if="activeTab === 'after'" class="audit-json">
                <pre>{{ valuePreview(detailRow.afterData) }}</pre>
              </div>
            </template>
          </div>
      </template>

      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="closeDetail"></SpdButton>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
@import "../../styles/system/audit-log.css";

/* 说明：
   「更多条件」原为弹窗，现已改为 SpdFilterBar 的 `collapsible` 行内展开
   （与「医院商品目录」标准页完全同款）：次要筛选条件直接放在筛选栏的
   默认插槽里，与主字段共用同一个 auto-fit 栅格，
   因此原先手写的 .audit-more-fields 栅格样式已整体移除；
   弹窗外壳（BaseModal）与详情弹窗内容样式统一由
   frontend/src/styles/system/audit-log.css 提供。 */
</style>
