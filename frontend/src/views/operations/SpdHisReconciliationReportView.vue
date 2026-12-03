<script setup lang="ts">
/**
 * SPD 消耗 - HIS 收费核对对账报表
 * =====================================================================
 * 标准化改造（对齐标准页「待审批目录」/「系统操作记录」）：
 *   1. 精简页面：删除可见标题卡、查询条件小标题、风险汇总卡等展示型卡片，
 *      只保留「筛选区 + 列表」两块内容。
 *   2. 按钮位置：除「重置 / 查询 / 更多」留在筛选栏外，其余按钮
 *      （导出 Excel / 导出 PDF / 列设置）统一放在列表卡片工具条同一行，
 *      与标准页按钮栏对齐。
 *   3. 控件与边框：筛选区改用统一 SpdFilterBar（字段栅格自适应 + 单层边框），
 *      风险类型下拉改用标准 el-select；页面不再出现双层边框与多余外框。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Columns3, Download, FileSpreadsheet, RefreshCw, Search } from '@lucide/vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import SpdButton from '../../components/common/SpdButton.vue'
import SpdColumnSettings from '../../components/common/SpdColumnSettings.vue'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { notifyError } from '../../composables/useNotify'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import {
  exportSpdHisReconciliationExcel,
  fetchSpdHisReconciliation,
  recordSpdHisPdfExport,
  type ReconciliationQuery,
  type SpdHisReconciliationRow,
} from '../../api/reportCenter'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const today = new Date()
const thirtyDaysAgo = new Date(today)
thirtyDaysAgo.setDate(today.getDate() - 29)

const query = reactive<ReconciliationQuery>({
  dateFrom: formatInputDate(thirtyDaysAgo),
  dateTo: formatInputDate(today),
  department: '',
  productKeyword: '',
  patientKeyword: '',
  riskType: 'ALL',
  onlyExceptions: false,
  page: 1,
  size: 20,
})
const rows = ref<SpdHisReconciliationRow[]>([])
const total = ref(0)
const loading = ref(false)
const exporting = ref(false)
const error = ref('')

/* ===== 列表列配置 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 使用默认的 'fixed'：每列宽度互相独立，
       拖拽某一列不会因为容器宽度变化而影响其它列；
     - 列宽与列显隐持久化到 localStorage。
   ===================================================================== */
const RECONCILIATION_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'index', label: '序号', width: 64, visible: true, weight: 1, minWidth: 56, maxWidth: 90 },
  { key: 'reconciliationDate', label: '核对日期', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 160 },
  { key: 'productCode', label: '耗材编码', width: 130, visible: true, weight: 4, minWidth: 100, maxWidth: 200 },
  { key: 'medicalInsuranceCode', label: '医保编码', width: 130, visible: true, weight: 4, minWidth: 100, maxWidth: 200 },
  { key: 'hisMedicalInsuranceCode', label: 'HIS 医保编码', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 210 },
  { key: 'productName', label: '耗材名称', width: 200, visible: true, flexible: true, idealWidth: 240, weight: 9, minWidth: 150, maxWidth: 380 },
  { key: 'specModel', label: '规格', width: 120, visible: true, weight: 4, minWidth: 100, maxWidth: 200 },
  { key: 'departmentName', label: '科室', width: 130, visible: true, weight: 4, minWidth: 100, maxWidth: 200 },
  { key: 'patient', label: '患者 / 住院号', width: 180, visible: true, flexible: true, idealWidth: 220, weight: 7, minWidth: 140, maxWidth: 300 },
  { key: 'spdConsumptionQuantity', label: 'SPD 消耗数量', width: 130, visible: true, weight: 4, minWidth: 110, maxWidth: 190 },
  { key: 'hisChargeQuantity', label: 'HIS 计费数量', width: 130, visible: true, weight: 4, minWidth: 110, maxWidth: 190 },
  { key: 'differenceQuantity', label: '差异数量', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 170 },
  { key: 'differenceAmount', label: '差异金额', width: 130, visible: true, weight: 4, minWidth: 110, maxWidth: 190 },
  { key: 'chargeTime', label: '收费时间', width: 160, visible: true, weight: 5, minWidth: 130, maxWidth: 240 },
  { key: 'differenceReason', label: '差异原因标记', width: 160, visible: true, weight: 5, minWidth: 130, maxWidth: 240 },
  { key: 'riskLevel', label: '风险标记', width: 110, visible: true, weight: 3, minWidth: 90, maxWidth: 160, fill: true }
]

const reconciliationCols = useListColumns({
  storageKey: 'spd-his-reconciliation-cols-v1',
  defaults: RECONCILIATION_COL_DEFAULTS,
  // 混合策略：按权重把内容区宽度铺满给所有列，
  // 「耗材名称 / 患者」等长文本列额外享有「理想宽度优先」调剂。
  fitMode: 'hybrid',
  reservedWidth: 0
})

const reconciliationTableRef = reconciliationCols.tableRef
const fillHeightReconciliation = useFillHeightTable({ tableRef: reconciliationTableRef })
const isReconciliationColVisible = (key: string) => reconciliationCols.isColumnVisible(key)
const reconciliationColBinding = (key: string) => reconciliationCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const reconciliationActionFix = useActionColumnFix()
const reconciliationActionFixed = computed(() => reconciliationActionFix.actionFixedBinding.value)

watch(
  [reconciliationTableRef],
  () => {
    reconciliationActionFix.observe(reconciliationTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const reconciliationColSettingsAnchorRef = ref<HTMLElement | null>(null)
const reconciliationColSettingsPopRef = ref<HTMLElement | null>(null)
const reconciliationColSettingsPop = useColSettingsPopover({
  open: reconciliationCols.settingsOpen,
  anchorRef: reconciliationColSettingsAnchorRef,
  popRef: reconciliationColSettingsPopRef
})

function formatInputDate(value: Date) {
  const year = value.getFullYear()
  const month = String(value.getMonth() + 1).padStart(2, '0')
  const day = String(value.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

function amount(value: number) {
  return Number(value || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

function quantity(value: number) {
  return Number(value || 0).toLocaleString('zh-CN', { maximumFractionDigits: 4 })
}

function readableError(reason: unknown, fallback: string) {
  if (!(reason instanceof Error)) return fallback
  return reason.message && reason.message !== 'Request failed' ? reason.message : fallback
}

function difference(value: number) {
  const normalized = Number(value || 0)
  return `${normalized > 0 ? '+' : ''}${quantity(normalized)}`
}

async function loadReport() {
  loading.value = true
  error.value = ''
  try {
    const result = await fetchSpdHisReconciliation({ ...query })
    rows.value = result.rows
    total.value = result.total
  } catch (reason) {
    rows.value = []
    total.value = 0
    error.value = readableError(reason, '对账报表加载失败，请稍后重试')
    ElMessage.error(error.value)
  } finally {
    loading.value = false
  }
}

function resetQuery() {
  query.dateFrom = formatInputDate(thirtyDaysAgo)
  query.dateTo = formatInputDate(today)
  query.department = ''
  query.productKeyword = ''
  query.patientKeyword = ''
  query.riskType = 'ALL'
  query.onlyExceptions = false
  query.page = 1
  void loadReport()
}

function changePage(page: number) {
  if (page === query.page) return
  query.page = page
  void loadReport()
}

/* ---------------------------------------------------------------------
 * 结算日期区间约束：开始日期不能晚于结束日期
 * ---------------------------------------------------------------------
 * 两层保障：
 *   1) disabled-date —— 日历面板里把非法日期置灰；
 *   2) applyQuery() 里的显式校验 —— 即便绕过置灰，也要拦下来并提示，绝不发请求。
 * 绑定值是 value-format="YYYY-MM-DD" 的纯字符串，可直接按字典序比较。
 * ------------------------------------------------------------------- */
function toDayStart(value: string) {
  if (!value) return null
  const parsed = new Date(`${value}T00:00:00`)
  return Number.isNaN(parsed.getTime()) ? null : parsed
}

/** 开始日期：禁用晚于结束日期的日期 */
function disableAfterEnd(date: Date) {
  const end = toDayStart(query.dateTo)
  if (!end) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  return target.getTime() > end.getTime()
}

/** 结束日期：禁用早于开始日期的日期 */
function disableBeforeStart(date: Date) {
  const start = toDayStart(query.dateFrom)
  if (!start) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  return target.getTime() < start.getTime()
}

/**
 * 执行查询：开始日期晚于结束日期时提示并终止，不发请求。
 */
function applyQuery() {
  if (query.dateFrom && query.dateTo && query.dateFrom > query.dateTo) {
    notifyError('开始日期不能晚于结束日期')
    return
  }
  query.page = 1
  void loadReport()
}

function changeSize(size: number) {
  query.size = size
  query.page = 1
  void loadReport()
}

async function exportExcel() {
  exporting.value = true
  try {
    const blob = await exportSpdHisReconciliationExcel({ ...query, page: undefined, size: undefined })
    const href = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = href
    link.download = `SPD-HIS收费核对对账报表_${query.dateFrom}_${query.dateTo}.xlsx`
    link.click()
    URL.revokeObjectURL(href)
    ElMessage.success('Excel 已开始下载')
  } catch (reason) {
    error.value = readableError(reason, 'Excel 导出失败，请稍后重试')
    ElMessage.error(error.value)
  } finally {
    exporting.value = false
  }
}

async function exportPdf() {
  try {
    await recordSpdHisPdfExport()
    window.print()
  } catch (reason) {
    error.value = readableError(reason, 'PDF 导出准备失败，请稍后重试')
    ElMessage.error(error.value)
  }
}

onMounted(() => void loadReport())
</script>

<template>
  <main class="report-page reconciliation-page spd-unified-list">
    <!-- 标题仅保留无障碍语义（视觉隐藏），页面不再显示标题卡片。 -->
    <MdPageHeader
      crumb="运营与决策 / 报表中心 / 医保合规与 DRG"
      title="SPD 消耗 - HIS 收费核对对账报表"
      :loading="loading"
      :show-refresh="false"
      @refresh="loadReport"
    />

    <StatusMessage :message="error" tone="error" role="alert" />

    <!-- ============ 筛选区（标准筛选栏） ============
         单一 SpdFilterBar：字段栅格自适应等宽等高、单层边框，
         「重置 / 查询」固定在字段区右侧（标准规则 2）。 -->
    <SpdFilterBar
      class="reconciliation-filter-bar"
      aria-label="对账查询条件"
      :loading="loading"
      @submit="applyQuery"
      @reset="resetQuery"
    >
      <label>
        <span>结算日期</span>
        <div class="date-range">
          <el-date-picker
            v-model="query.dateFrom"
            type="date"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            placeholder="开始日期"
            clearable
            class="report-date-picker"
            :disabled-date="disableAfterEnd"
          />
          <i>至</i>
          <el-date-picker
            v-model="query.dateTo"
            type="date"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            placeholder="结束日期"
            clearable
            class="report-date-picker"
            :disabled-date="disableBeforeStart"
          />
        </div>
      </label>
      <label>
        <span>科室</span>
        <input
          v-model.trim="query.department"
          class="md-input"
          type="search"
          placeholder="全部科室"
          aria-label="科室"
          @keyup.enter="applyQuery"
        />
      </label>
      <label>
        <span>耗材</span>
        <input
          v-model.trim="query.productKeyword"
          class="md-input"
          type="search"
          placeholder="编码 / 名称 / 医保编码"
          aria-label="耗材"
          @keyup.enter="applyQuery"
        />
      </label>
      <label>
        <span>患者</span>
        <input
          v-model.trim="query.patientKeyword"
          class="md-input"
          type="search"
          placeholder="姓名 / 住院号"
          aria-label="患者"
          @keyup.enter="applyQuery"
        />
      </label>
      <label>
        <span>风险类型</span>
        <el-select
          v-model="query.riskType"
          placeholder="全部风险"
          popper-class="spd-select-popper"
          aria-label="风险类型"
        >
          <el-option label="全部风险" value="ALL" />
          <el-option label="漏计费" value="MISSING_CHARGE" />
          <el-option label="重复计费" value="DUPLICATE_CHARGE" />
          <el-option label="疑似串换" value="SUSPECTED_SWAP" />
          <el-option label="一致" value="CONSISTENT" />
        </el-select>
      </label>
      <label class="switch-field">
        <span>仅看异常</span>
        <el-checkbox v-model="query.onlyExceptions" aria-label="仅看异常" />
      </label>
    </SpdFilterBar>

    <!-- ============ 列表 ============ -->
    <MdDataTableCard :loading="loading" class="reconciliation-table-card">
      <template #toolbar>
        <!-- 除「重置 / 查询」外，其余按钮统一放在这里，
             与「列设置」同一行，与标准页按钮栏对齐。 -->
        <SpdButton label="导出 Excel" tone="info" :disabled="loading || exporting" @click="exportExcel">
          <template #icon><FileSpreadsheet :size="16" /></template>
        </SpdButton>
        <SpdButton label="导出 PDF" tone="info" :disabled="loading" @click="exportPdf">
          <template #icon><Download :size="16" /></template>
        </SpdButton>
        <SpdButton label="刷新" tone="neutral" :disabled="loading" @click="loadReport">
          <template #icon><RefreshCw :size="16" :class="{ 'md-spin': loading }" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="reconciliationColSettingsAnchorRef"
            @click="reconciliationCols.settingsOpen.value = !reconciliationCols.settingsOpen.value">
            <template #icon><Columns3 :size="16" /></template>
          </SpdButton>
          <SpdColumnSettings
            v-if="reconciliationCols.settingsOpen.value"
            ref="reconciliationColSettingsPopRef"
            :class="{ 'is-align-right': reconciliationColSettingsPop.align.value === 'right', 'is-align-up': reconciliationColSettingsPop.vertical.value === 'up' }"
            :style="reconciliationColSettingsPop.popStyle.value"
            :columns="reconciliationCols.columns.value"
            :visible-column-count="reconciliationCols.visibleColumnCount.value"
            @toggle="reconciliationCols.setColumnVisible"
            @move="reconciliationCols.moveColumn"
            @reset="reconciliationCols.resetColumns()"
            @confirm="reconciliationCols.settingsOpen.value = false"
          />
        </div>
      </template>
      <template #meta-extra>
        <span class="md-chip primary">共 {{ total.toLocaleString('zh-CN') }} 条</span>
      </template>

      <div class="ulc-table-wrap">
        <el-table
          ref="reconciliationTableRef"
          v-loading="loading"
          :data="rows"
          stripe
          border
          row-key="reconciliationDate"
          class="ulc-table is-sticky"
          :max-height="fillHeightReconciliation.maxHeight"
          style="width: 100%"
          :empty-text="loading ? '正在加载…' : '当前筛选条件下暂无对账数据'"
          @header-dragend="(width: number, oldWidth: number, column: any) => reconciliationCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
          <el-table-column
            column-key="index"
            v-if="isReconciliationColVisible('index')"
            type="index"
            align="center"
            v-bind="reconciliationColBinding('index')"
            :index="(i: number) => (Number(query.page) - 1) * Number(query.size) + i + 1"
          >
            <template #header>
              <span class="ulc-th-text">序号</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="reconciliationDate"
            v-if="isReconciliationColVisible('reconciliationDate')"
            prop="reconciliationDate"
            v-bind="reconciliationColBinding('reconciliationDate')"
          >
            <template #header>
              <span class="ulc-th-text">核对日期</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="productCode"
            v-if="isReconciliationColVisible('productCode')"
            prop="productCode"
            v-bind="reconciliationColBinding('productCode')"
          >
            <template #header>
              <span class="ulc-th-text">耗材编码</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="medicalInsuranceCode"
            v-if="isReconciliationColVisible('medicalInsuranceCode')"
            prop="medicalInsuranceCode"
            v-bind="reconciliationColBinding('medicalInsuranceCode')"
          >
            <template #header>
              <span class="ulc-th-text">医保编码</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="hisMedicalInsuranceCode"
            v-if="isReconciliationColVisible('hisMedicalInsuranceCode')"
            prop="hisMedicalInsuranceCode"
            v-bind="reconciliationColBinding('hisMedicalInsuranceCode')"
          >
            <template #header>
              <span class="ulc-th-text">HIS 医保编码</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="productName"
            v-if="isReconciliationColVisible('productName')"
            prop="productName"
            v-bind="reconciliationColBinding('productName')"
          >
            <template #header>
              <span class="ulc-th-text">耗材名称</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="specModel"
            v-if="isReconciliationColVisible('specModel')"
            prop="specModel"
            v-bind="reconciliationColBinding('specModel')"
          >
            <template #header>
              <span class="ulc-th-text">规格</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="departmentName"
            v-if="isReconciliationColVisible('departmentName')"
            prop="departmentName"
            v-bind="reconciliationColBinding('departmentName')"
          >
            <template #header>
              <span class="ulc-th-text">科室</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="patient"
            v-if="isReconciliationColVisible('patient')"
            v-bind="reconciliationColBinding('patient')"
          >
            <template #header>
              <span class="ulc-th-text">患者 / 住院号</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-strong ulc-wrap-text">{{ row.patientName }}</span>
                <span class="ulc-sub ulc-wrap-text is-sub">{{ row.patientNo }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="spdConsumptionQuantity"
            v-if="isReconciliationColVisible('spdConsumptionQuantity')"
            prop="spdConsumptionQuantity"
            v-bind="reconciliationColBinding('spdConsumptionQuantity')"
          >
            <template #header>
              <span class="ulc-th-text">SPD 消耗数量</span>
            </template>
            <template #default="{ row }">{{ quantity(row.spdConsumptionQuantity) }}</template>
          </el-table-column>
          <el-table-column
            column-key="hisChargeQuantity"
            v-if="isReconciliationColVisible('hisChargeQuantity')"
            prop="hisChargeQuantity"
            v-bind="reconciliationColBinding('hisChargeQuantity')"
          >
            <template #header>
              <span class="ulc-th-text">HIS 计费数量</span>
            </template>
            <template #default="{ row }">{{ quantity(row.hisChargeQuantity) }}</template>
          </el-table-column>
          <el-table-column
            column-key="differenceQuantity"
            v-if="isReconciliationColVisible('differenceQuantity')"
            prop="differenceQuantity"
            :cell-class-name="'diff-cell'"
            v-bind="reconciliationColBinding('differenceQuantity')"
          >
            <template #header>
              <span class="ulc-th-text">差异数量</span>
            </template>
            <template #default="{ row }">{{ difference(row.differenceQuantity) }}</template>
          </el-table-column>
          <el-table-column
            column-key="differenceAmount"
            v-if="isReconciliationColVisible('differenceAmount')"
            prop="differenceAmount"
            :cell-class-name="'diff-cell'"
            v-bind="reconciliationColBinding('differenceAmount')"
          >
            <template #header>
              <span class="ulc-th-text">差异金额</span>
            </template>
            <template #default="{ row }">¥{{ amount(row.differenceAmount) }}</template>
          </el-table-column>
          <el-table-column
            column-key="chargeTime"
            v-if="isReconciliationColVisible('chargeTime')"
            prop="chargeTime"
            v-bind="reconciliationColBinding('chargeTime')"
          >
            <template #header>
              <span class="ulc-th-text">收费时间</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="differenceReason"
            v-if="isReconciliationColVisible('differenceReason')"
            prop="differenceReason"
            v-bind="reconciliationColBinding('differenceReason')"
          >
            <template #header>
              <span class="ulc-th-text">差异原因标记</span>
            </template>
            <template #default="{ row }"><span class="reason-tag" :class="row.riskCode.toLowerCase()">{{ row.differenceReason }}</span></template>
          </el-table-column>
          <el-table-column
            column-key="riskLevel"
            v-if="isReconciliationColVisible('riskLevel')"
            prop="riskLevel"
            :fixed="reconciliationActionFixed"
            v-bind="reconciliationColBinding('riskLevel')"
          >
            <template #header>
              <span class="ulc-th-text">风险标记</span>
            </template>
            <template #default="{ row }"><span class="risk-tag" :class="row.riskCode.toLowerCase()">{{ row.riskLevel }}</span></template>
          </el-table-column>
        </el-table>
      </div>
      <template #pagination>
        <MdPagination
          :page="Number(query.page)"
          :total-pages="Math.max(1, Math.ceil(total / Number(query.size)))"
          :total="total"
          :size="Number(query.size)"
          :loading="loading"
          @update:page="changePage"
          @update:size="changeSize"
        />
      </template>
    </MdDataTableCard>
  </main>
</template>

<style scoped>
/* =====================================================================
   报表中心 / 医保合规与 DRG · SPD-HIS 收费核对对账报表
   ---------------------------------------------------------------------
   标准化后本页只保留两块内容：
     1. 筛选区（SpdFilterBar，自带白底 + 单层外框）
     2. 列表卡片（MdDataTableCard）
   不再自绘标题卡 / 汇总卡 / 额外外框，避免双层边框。
   ===================================================================== */
.report-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  width: 100%;
  min-width: 0;
  padding: 16px 20px 24px;
  box-sizing: border-box;
}

/* ---------- 筛选区 ----------
   SpdFilterBar 组件自带白底 + 1px 外框与字段规格，
   这里只做页面级微调，不重画边框（避免「框套框」）。 */
.reconciliation-filter-bar {
  background: var(--spd-p-bg);
}

/* 日期区间：两个日期选择器 + 连接符 */
.date-range {
  display: grid;
  grid-template-columns: minmax(112px, 1fr) auto minmax(112px, 1fr);
  align-items: center;
  gap: 6px;
}

.date-range i {
  color: var(--spd-p-text-muted);
  font-style: normal;
}

/* ---------- Element Plus 日期选择器 ----------
   el-date-picker 外壳是 .el-input__wrapper，共享样式表
   styles/components/spd-input.css 已把高度 / 圆角 / 边框 / 字号
   统一到字段令牌（34px / --spd-p-field-radius / 1px 内阴影环 / 基础字号）。
   这里只补两件事：
     1) 选择器撑满 .date-range 的两列（EP 默认是 inline-block，不会撑开栅格）；
     2) 兜住共享样式表里「原生 input 统一规格」那条通用规则，
        避免内层 input 被画成第二层小框（框中框）。
   三套配色方案都走同一批令牌，无需额外适配。 */
.report-date-picker {
  width: 100%;
}

.report-date-picker .el-input__wrapper {
  width: 100%;
}

/* 「仅看异常」：复选框与标签同行，垂直方向与其它控件底对齐 */
.switch-field :deep(.el-checkbox) {
  height: var(--spd-p-field-height);
  margin-right: 0;
}

.switch-field :deep(.el-checkbox__label) {
  font-size: var(--spd-font-size-base);
  font-weight: 400;
  color: var(--spd-p-text);
}

/* ---------- 列表卡片 ----------
   卡片外框由 MdDataTableCard 提供，这里不额外加边框。 */
.reconciliation-table-card {
  min-height: 0;
}

/* ---------- 表格 ----------
   表头 / 斑马纹 / 拖拽热区等通用外观由 unified-list.css 的
   .spd-unified-list .ulc-table 提供，这里只保留本页特有的
   差异列与风险标签样式。 */

/* 差异列：红字加粗 */
.ulc-table :deep(.diff-cell) {
  color: var(--spd-p-danger-strong);
  font-weight: 800;
  font-variant-numeric: tabular-nums;
}

/* 风险 / 原因 tag */
.ulc-table :deep(.reason-tag),
.ulc-table :deep(.risk-tag) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 24px;
  border: 1px solid;
  border-radius: 999px;
  padding: 0 10px;
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  white-space: nowrap;
}

.ulc-table :deep(.reason-tag.missing_charge),
.ulc-table :deep(.risk-tag.missing_charge) {
  border-color: var(--spd-p-danger-border);
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
}

.ulc-table :deep(.reason-tag.duplicate_charge),
.ulc-table :deep(.risk-tag.duplicate_charge) {
  border-color: var(--spd-p-warning-border);
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
}

.ulc-table :deep(.reason-tag.suspected_swap),
.ulc-table :deep(.risk-tag.suspected_swap) {
  border-color: var(--spd-p-info-border);
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-border);
}

.ulc-table :deep(.reason-tag.consistent),
.ulc-table :deep(.risk-tag.consistent) {
  border-color: var(--spd-p-success);
  color: var(--spd-p-primary);
  background: var(--spd-p-success-bg);
}

@media print {
  .sidebar,
  .topbar,
  .reconciliation-filter-bar,
  .report-page > .md-header,
  .hospital-pagination {
    display: none !important;
  }
  .app-shell {
    display: block !important;
    height: auto !important;
  }
  .main-area {
    overflow: visible !important;
    padding: 0 !important;
    background: var(--spd-p-bg) !important;
  }
  .report-page {
    padding: 0 !important;
  }
  .md-table-card {
    box-shadow: none;
    border-color: var(--spd-p-text-secondary);
  }
}
</style>
