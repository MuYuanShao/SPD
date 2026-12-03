<script setup lang="ts">
/**
 * UDI / 唯一码追溯（含扫码追溯工作台）
 * =====================================================================
 * 标准化改造（对齐「待审批目录」标准页）：
 *   1. 筛选区：单一 SpdFilterBar（白底、无外框嵌套），字段等宽等高自适应，
 *      查询 / 重置按钮位于字段区右侧；「更多」采用 SpdFilterBar 自带的
 *      `collapsible` 折叠能力，与「医院商品目录」标准页**完全同款**
 *      （次要字段放在默认插槽的 <template v-if="showMoreFilters"> 里，
 *      与主字段共用同一个 auto-fit 栅格，不再使用弹窗）。
 *   2. 操作栏：筛选区与表格之间**唯一一条**动作条。
 *      左侧业务动作（扫码追溯 / 定数包签收 / 定数包消耗 / 导出 / 列设置），
 *      右侧次要动作（刷新 / 打印）。
 *   3. 表格：沿用统一列表标准（主色表头、等高行、居中数值、长文本换行），
 *      状态值全部走 SpdStatusChip，操作列宽度足够，按钮单行不裁切。
 *   4. 弹窗：扫码追溯详情、定数包作业均为居中标准弹窗（主色竖条头 + 右对齐底部）。
 *   5. 列表组织：原「时间线 + 单件详情」左右两块改为 el-tabs 页签切换。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  AlertTriangle,
  Boxes,
  Building2,
  Calendar,
  CheckCircle2,
  ClipboardList,
  Columns3,
  Download,
  Package,
  PackageCheck,
  Printer,
  RefreshCw,
  ScanLine,
  ShieldCheck,
  Tag,
  Truck,
  User,
  Warehouse
} from '@lucide/vue'
import { Close } from '@element-plus/icons-vue'
import { ElIcon } from 'element-plus'
import BaseModal from '../../components/common/BaseModal.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import EmptyState from '../../components/common/EmptyState.vue'
import SpdButton from '../../components/common/SpdButton.vue'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'
import SpdColumnSettings from '../../components/common/SpdColumnSettings.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import {
  consumeQuotaPackageByCode,
  fetchUdiTraceDetail,
  fetchUdiTraceOptions,
  fetchUdiTraceRecords,
  signQuotaPackageByCode,
  type UdiTraceDetail,
  type UdiTraceEvent,
  type UdiTraceOption,
  type UdiTraceRecord
} from '../../api/udiTraceability'
import { formatRemarkText, formatStatusText } from '../../utils/chineseDisplay'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { useNotify } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()

const loading = ref(false)
const detailLoading = ref(false)
const records = ref<UdiTraceRecord[]>([])
const selected = ref<UdiTraceDetail | null>(null)
const statusOptions = ref<UdiTraceOption[]>([])
const traceScopeOptions = ref<UdiTraceOption[]>([])
const eventTypeOptions = ref<UdiTraceOption[]>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)

/** 筛选条件：keyword 对应扫码输入框，其余为下拉条件 */
const query = reactive({
  keyword: '',
  traceScope: '',
  status: '',
  eventType: '',
  batchNo: '',
  department: ''
})

/**
 * 「更多」筛选项的行内展开状态（对齐「医院商品目录」标准页）。
 *
 * 医院目录（MasterDataListView.vue）的做法是使用 SpdFilterBar 自带的
 * `collapsible` 折叠能力：`:expanded` + `@toggle`，次要字段用
 * `<template v-if="showMore">` 放在**默认插槽**里，与主字段共用同一个
 * auto-fit 栅格（不另起一套布局、不换弹窗）。
 *
 * 本页原先把「更多」做成 BaseModal 弹窗，与标准页不一致，
 * 现改为与医院目录同款的行内展开。
 */
const showMoreFilters = ref(false)

/** 切换「更多」筛选项的展开 / 收起 */
function toggleMoreFilters() {
  showMoreFilters.value = !showMoreFilters.value
}

/** 定数包作业弹窗 */
const quotaDialogOpen = ref(false)
const packageActionLoading = ref(false)
const packageAction = reactive({
  code: '',
  deptName: ''
})

/** 追溯详情弹窗（点击行 / 操作列「追溯」打开） */
const traceDialogOpen = ref(false)

/** 当前详情页签 */
const detailTab = ref<'timeline' | 'detail'>('timeline')

const statusText: Record<string, string> = {
  in_stock: '在库',
  putaway: '已上架',
  requisitioned: '已申领',
  delivery_picked: '已拣配',
  patient_bound: '已绑定患者',
  delivered: '已配送',
  signed: '科室签收',
  consumed: '已消耗',
  settled: '已结算',
  isolated: '隔离'
}

/**
 * 追溯状态 → 全站通用状态条色调（SpdStatusChip 的 tone）。
 * 浅色底 + 深色字由组件统一提供，页面只负责语义映射。
 */
const statusTone: Record<string, SpdStatusChipTone> = {
  in_stock: 'info',
  putaway: 'info',
  delivered: 'warning',
  requisitioned: 'warning',
  delivery_picked: 'warning',
  patient_bound: 'warning',
  signed: 'warning',
  consumed: 'success',
  settled: 'success',
  isolated: 'danger'
}

const statusIcon: Record<string, typeof Package> = {
  in_stock: Warehouse,
  putaway: Warehouse,
  delivered: Truck,
  requisitioned: ClipboardList,
  delivery_picked: Package,
  patient_bound: User,
  signed: CheckCircle2,
  consumed: PackageCheck,
  settled: CheckCircle2,
  isolated: AlertTriangle
}

const scopeText: Record<string, string> = {
  high_value: '高值耗材',
  low_value_quota_pack: '低值定数包'
}

const eventText = computed(() =>
  eventTypeOptions.value.reduce<Record<string, string>>((acc, item) => {
    acc[item.value] = item.label
    return acc
  }, {})
)

/**
 * 【T2 / 2026-12】汇总指标（追溯对象 / 高值耗材 / 低值定数包 / 在库 / 已消耗 / 异常隔离）
 * 已按用户要求整体下线，不再在动作条上展示。
 * 后端返回的 summary 字段保留在类型里（不影响契约），但不再渲染。
 */
const activeRecord = computed(() => selected.value?.record ?? records.value[0])
const timeline = computed(() => selected.value?.timeline ?? [])

const isHighValue = computed(() => activeRecord.value?.traceScope === 'high_value')

function labelStatus(value?: string) {
  if (!value) return '-'
  return statusText[value] ?? formatStatusText(value)
}

function pushMessage(text: string, tone: 'info' | 'success' | 'warning' | 'error' = 'info') {
  if (!text) return
  // 业务消息统一走顶部 ElMessage 弹层，避免占用布局、不与表单争抢高度。
  notify.show(tone, text)
}

async function loadOptions() {
  const options = await fetchUdiTraceOptions()
  statusOptions.value = options.statuses
  traceScopeOptions.value = options.traceScopes
  eventTypeOptions.value = options.eventTypes
}

async function loadRecords() {
  loading.value = true
  try {
    const data = await fetchUdiTraceRecords({
      keyword: query.keyword,
      traceScope: query.traceScope,
      status: query.status,
      eventType: query.eventType,
      batchNo: query.batchNo,
      department: query.department,
      page: String(page.value),
      size: String(size.value)
    })
    records.value = data.rows
    total.value = data.total
    if (records.value.length > 0) {
      await loadDetail(records.value[0].uniqueCode)
    } else {
      selected.value = null
    }
  } catch (error) {
    pushMessage(error instanceof Error ? error.message : '加载 UDI 追溯数据失败', 'error')
  } finally {
    loading.value = false
  }
}

async function loadDetail(code: string) {
  detailLoading.value = true
  try {
    selected.value = await fetchUdiTraceDetail(code)
  } catch (error) {
    pushMessage(error instanceof Error ? error.message : '追溯详情加载失败', 'error')
  } finally {
    detailLoading.value = false
  }
}

/** 查询：回到第一页并重新加载 */
function submitSearch() {
  page.value = 1
  loadRecords()
}

/** 重置：清空全部筛选条件（含「更多」展开区里的字段） */
function resetSearch() {
  query.keyword = ''
  query.traceScope = ''
  query.status = ''
  query.eventType = ''
  query.batchNo = ''
  query.department = ''
  // 重置时收起「更多」次要筛选项，保持筛选区回到初始高度（与医院目录一致）
  showMoreFilters.value = false
  page.value = 1
  loadRecords()
}

/** 「更多」区字段变化后触发查询（字段区已展开，无需关闭弹窗） */
function applyMoreFilters() {
  page.value = 1
  loadRecords()
}

function changePage(nextPage: number) {
  page.value = nextPage
  loadRecords()
}

function changeSize(nextSize: number) {
  size.value = nextSize
  page.value = 1
  loadRecords()
}

/** 打开某条记录的追溯详情弹窗 */
async function openTraceDialog(code: string) {
  traceDialogOpen.value = true
  detailTab.value = 'timeline'
  await loadDetail(code)
}

async function signQuotaPackage() {
  if (!packageAction.code.trim()) {
    pushMessage('请扫描或输入定数包唯一码', 'warning')
    return
  }
  packageActionLoading.value = true
  try {
    const result = await signQuotaPackageByCode(packageAction.code.trim())
    query.keyword = packageAction.code.trim()
    quotaDialogOpen.value = false
    await loadRecords()
    pushMessage(`定数包已签收入库：${result.deliveryNo}`, 'success')
  } catch (error) {
    pushMessage(error instanceof Error ? error.message : '定数包签收入库失败', 'error')
  } finally {
    packageActionLoading.value = false
  }
}

async function consumeQuotaPackage() {
  if (!packageAction.code.trim()) {
    pushMessage('请扫描或输入定数包唯一码', 'warning')
    return
  }
  packageActionLoading.value = true
  try {
    const result = await consumeQuotaPackageByCode({
      code: packageAction.code.trim(),
      deptName: packageAction.deptName.trim() || undefined
    })
    query.keyword = packageAction.code.trim()
    quotaDialogOpen.value = false
    await loadRecords()
    pushMessage(
      `定数包已消耗并进入结算：${result.consumptionNo}，金额 ¥${Number(result.amount).toFixed(2)}`,
      'success'
    )
  } catch (error) {
    pushMessage(error instanceof Error ? error.message : '定数包扫码消耗失败', 'error')
  } finally {
    packageActionLoading.value = false
  }
}

function exportRecords() {
  if (!records.value.length) {
    pushMessage('暂无可导出的追溯记录', 'warning')
    return
  }
  const header = ['唯一码', 'UDI', '对象类型', '商品编码', '商品名称', '规格', '厂家', '批次', '状态', '当前位置', '最近节点', '最近时间']
  const escape = (val: unknown) => {
    const s = val === null || val === undefined ? '' : String(val)
    if (/[",\n]/.test(s)) return '"' + s.replace(/"/g, '""') + '"'
    return s
  }
  const lines = records.value.map((row) => [
    row.uniqueCode,
    row.udiCode,
    scopeText[row.traceScope] || row.traceScope,
    row.productCode,
    row.productName,
    row.specModel,
    row.manufacturerName,
    row.batchNo,
    labelStatus(row.currentStatus),
    row.currentLocation,
    row.lastEventName,
    row.lastEventTime
  ].map(escape).join(','))
  const csv = '\uFEFF' + header.join(',') + '\n' + lines.join('\n')
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  const stamp = new Date().toISOString().replace(/[:T]/g, '-').slice(0, 19)
  a.href = url
  a.download = `UDI追溯记录-${stamp}.csv`
  a.click()
  URL.revokeObjectURL(url)
  pushMessage(`已导出 ${records.value.length} 条追溯记录`, 'success')
}

function printDetail() {
  if (!activeRecord.value) {
    pushMessage('请先选择追溯对象', 'warning')
    return
  }
  window.print()
}

onMounted(async () => {
  await loadOptions()
  await loadRecords()
})

const eventDotTone: Record<string, string> = {
  sign: 'green',
  putaway: 'blue',
  requisition: 'blue',
  pick: 'blue',
  deliver: 'amber',
  sign_in: 'amber',
  consume: 'green',
  settle: 'green',
  isolate: 'red',
  recall: 'red',
  reverse: 'red'
}

function eventTone(event: UdiTraceEvent) {
  if (eventDotTone[event.eventType]) return eventDotTone[event.eventType]
  const status = String(event.status || '').toLowerCase()
  if (status === 'failed' || status === 'reversed') return 'red'
  if (status === 'warning') return 'amber'
  return 'blue'
}

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把内容区宽度铺满给所有列；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const UDITRACE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'traceCode', label: '唯一码 / UDI', width: 190, visible: true, weight: 5, minWidth: 150, maxWidth: 280 },
  { key: 'objectType', label: '对象类型', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 190 },
  { key: 'product', label: '商品', width: 200, visible: true, weight: 6, minWidth: 150, maxWidth: 320 },
  { key: 'batchNo', label: '批次', width: 150, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 3, minWidth: 110, maxWidth: 180 },
  { key: 'currentLocation', label: '当前位置', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'lastNode', label: '最近节点', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 230 },
  { key: 'createTime', label: '创建时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'updateTime', label: '修改时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  /* 操作列：单个「追溯」按钮，宽度足够，按钮单行完整显示不裁切。
     fill: true —— 空间富余时该列吃掉右侧空白，表格始终 100% 铺满。 */
  { key: 'actions', label: '操作', width: 120, visible: true, weight: 2, minWidth: 110, maxWidth: 200, fill: true }
]

const udiTraceCols = useListColumns({
  storageKey: 'spd-udi-trace-cols-v1',
  defaults: UDITRACE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0,
  maxWidth: 560
})

const udiTraceTableRef = udiTraceCols.tableRef
const fillHeightUdiTrace = useFillHeightTable({ tableRef: udiTraceTableRef })
const isUdiTraceColVisible = (key: string) => udiTraceCols.isColumnVisible(key)
const udiTraceColBinding = (key: string) => udiTraceCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const udiTraceActionFix = useActionColumnFix()
const udiTraceActionFixed = computed(() => udiTraceActionFix.actionFixedBinding.value)

watch(
  [udiTraceTableRef],
  () => {
    udiTraceActionFix.observe(udiTraceTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const udiTraceColSettingsAnchorRef = ref<HTMLElement | null>(null)
const udiTraceColSettingsPopRef = ref<HTMLElement | null>(null)
const udiTraceColSettingsPop = useColSettingsPopover({
  open: udiTraceCols.settingsOpen,
  anchorRef: udiTraceColSettingsAnchorRef,
  popRef: udiTraceColSettingsPopRef
})
</script>

<template>
  <main class="udi-page spd-unified-list">
    <MdPageHeader
      crumb="专项与合规"
      title="UDI / 唯一码追溯"
      :loading="loading"
      @refresh="loadRecords"
    />

    <!-- ============ 筛选区（标准筛选栏） ============
         单一 SpdFilterBar：白底、无外层框套框；
         字段自适应等宽等高（栅格 auto-fit minmax(160px,1fr)）；
         「更多」采用 SpdFilterBar 自带的 collapsible 折叠能力
         （与「医院商品目录」标准页同款）：次要字段放在默认插槽的
         <template v-if="showMoreFilters"> 里，与主字段共用同一个栅格，
         「更多 / 收起」按钮由组件按标准顺序（最左 → 重置 → 查询）渲染。 -->
    <SpdFilterBar
      class="udi-filter-bar"
      aria-label="追溯筛选条件"
      :expanded="showMoreFilters"
      :loading="loading"
      collapsible
      @submit="submitSearch"
      @reset="resetSearch"
      @toggle="showMoreFilters = !showMoreFilters"
    >
      <label>
        <span>UDI / 唯一码</span>
        <input
          v-model.trim="query.keyword"
          class="md-input"
          type="text"
          placeholder="扫描或输入 UDI / 唯一码"
          aria-label="UDI 或唯一码"
          autocomplete="off"
          @keyup.enter="submitSearch"
        />
      </label>
      <label>
        <span>对象类型</span>
        <el-select v-model="query.traceScope" popper-class="spd-select-popper" placeholder="全部对象" aria-label="对象类型">
          <el-option label="全部对象" value="" />
          <el-option v-for="item in traceScopeOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </label>
      <label>
        <span>当前状态</span>
        <el-select v-model="query.status" popper-class="spd-select-popper" placeholder="全部状态" aria-label="当前状态">
          <el-option label="全部状态" value="" />
          <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </label>
      <label>
        <span>事件类型</span>
        <el-select v-model="query.eventType" popper-class="spd-select-popper" placeholder="全部事件" aria-label="事件类型">
          <el-option label="全部事件" value="" />
          <el-option v-for="item in eventTypeOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </label>
      <!-- 次要筛选项：「更多」按钮行内展开（与医院商品目录同款） -->
      <template v-if="showMoreFilters">
        <label>
          <span>批号</span>
          <input
            v-model.trim="query.batchNo"
            class="md-input"
            type="text"
            placeholder="精确 / 模糊批号"
            aria-label="批号"
            autocomplete="off"
            @keyup.enter="applyMoreFilters"
          />
        </label>
        <label>
          <span>当前科室</span>
          <input
            v-model.trim="query.department"
            class="md-input"
            type="text"
            placeholder="当前所在科室"
            aria-label="当前科室"
            autocomplete="off"
            @keyup.enter="applyMoreFilters"
          />
        </label>
      </template>
    </SpdFilterBar>

    <!-- ============ 操作栏（唯一一条） ============
         所有按钮（业务动作 + 次要动作 刷新 / 打印 + 列设置）
         统一放在**左侧同一行**（用户诉求：「把刷新和打印也放在左边，
         和左边按钮放在一起」），右侧不再放任何内容。
         统计口径由列表卡片的 meta-extra（「共 N 条」）承载。 -->
    <div class="spd-action-bar">
      <div class="spd-action-bar__main">
        <SpdButton tone="primary" @click="openTraceDialog(records[0]?.uniqueCode || '')">
          <template #icon><ScanLine :size="16" /></template>
          扫码追溯
        </SpdButton>
        <SpdButton tone="info" @click="quotaDialogOpen = true">
          <template #icon><Boxes :size="16" /></template>
          定数包作业
        </SpdButton>
        <SpdButton tone="info" :disabled="!records.length" @click="exportRecords">
          <template #icon><Download :size="16" /></template>
          导出
        </SpdButton>
        <SpdButton label="刷新" tone="neutral" :disabled="loading" @click="loadRecords">
          <template #icon><RefreshCw :size="16" /></template>
        </SpdButton>
        <SpdButton label="打印" tone="neutral" :disabled="!activeRecord" @click="printDetail">
          <template #icon><Printer :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="udiTraceColSettingsAnchorRef"
            @click="udiTraceCols.settingsOpen.value = !udiTraceCols.settingsOpen.value">
            <template #icon><Columns3 :size="16" /></template>
          </SpdButton>
          <SpdColumnSettings
            v-if="udiTraceCols.settingsOpen.value"
            ref="udiTraceColSettingsPopRef"
            :class="{ 'is-align-right': udiTraceColSettingsPop.align.value === 'right', 'is-align-up': udiTraceColSettingsPop.vertical.value === 'up' }"
            :style="udiTraceColSettingsPop.popStyle.value"
            :columns="udiTraceCols.columns.value"
            :visible-column-count="udiTraceCols.visibleColumnCount.value"
            @toggle="udiTraceCols.setColumnVisible"
            @move="udiTraceCols.moveColumn"
            @reset="udiTraceCols.resetColumns()"
            @confirm="udiTraceCols.settingsOpen.value = false"
          />
        </div>
      </div>
    </div>

    <!-- ============ 唯一码记录表 ============ -->
    <MdDataTableCard class="udi-records-card">
      <template #meta-extra>
        <span class="md-chip primary">共 {{ total.toLocaleString('zh-CN') }} 条</span>
      </template>
      <div class="ulc-table-wrap">
        <el-table
          ref="udiTraceTableRef"
          v-loading="loading"
          :data="records"
          row-key="uniqueCode"
          border
          stripe
          class="ulc-table is-sticky"
          :max-height="fillHeightUdiTrace.maxHeight"
          style="width: 100%"
          :empty-text="'暂无追溯记录'"
          @header-dragend="(width: number, oldWidth: number, column: any) => udiTraceCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
          <el-table-column
            column-key="traceCode"
            v-if="isUdiTraceColVisible('traceCode')"
            label="唯一码 / UDI"
            v-bind="udiTraceColBinding('traceCode')"
          >
            <template #header>
              <span class="ulc-th-text">唯一码 / UDI</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-mono ulc-wrap-text">{{ row.uniqueCode }}</span>
                <span class="ulc-mono ulc-wrap-text">{{ row.udiCode }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="objectType"
            v-if="isUdiTraceColVisible('objectType')"
            label="对象类型"
            v-bind="udiTraceColBinding('objectType')"
          >
            <template #header>
              <span class="ulc-th-text">对象类型</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <SpdStatusChip
                  :tone="row.traceScope === 'high_value' ? 'warning' : 'success'"
                  :label="scopeText[row.traceScope] || '-'"
                />
                <span class="ulc-mono ulc-wrap-text" v-if="row.packageLabelNo">{{ row.packageLabelNo }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="product"
            v-if="isUdiTraceColVisible('product')"
            label="商品"
            v-bind="udiTraceColBinding('product')"
          >
            <template #header>
              <span class="ulc-th-text">商品</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-strong ulc-wrap-text">{{ row.productName }}</span>
                <span class="ulc-mono ulc-wrap-text">{{ row.productCode }} · {{ row.specModel || '-' }}</span>
                <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.templateName">{{ row.templateName }} · {{ row.packageQuantity || '-' }}{{ row.packageUnit || '' }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="batchNo"
            v-if="isUdiTraceColVisible('batchNo')"
            label="批次"
            v-bind="udiTraceColBinding('batchNo')"
          >
            <template #header>
              <span class="ulc-th-text">批次</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.batchNo || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="status"
            v-if="isUdiTraceColVisible('status')"
            label="状态"
            v-bind="udiTraceColBinding('status')"
          >
            <template #header>
              <span class="ulc-th-text">状态</span>
            </template>
            <template #default="{ row }">
              <SpdStatusChip :tone="statusTone[row.currentStatus] || 'neutral'">
                <component :is="statusIcon[row.currentStatus] || ShieldCheck" :size="12" />
                {{ labelStatus(row.currentStatus) }}
              </SpdStatusChip>
            </template>
          </el-table-column>
          <el-table-column
            column-key="currentLocation"
            v-if="isUdiTraceColVisible('currentLocation')"
            label="当前位置"
            v-bind="udiTraceColBinding('currentLocation')"
          >
            <template #header>
              <span class="ulc-th-text">当前位置</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.currentLocation || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="lastNode"
            v-if="isUdiTraceColVisible('lastNode')"
            label="最近节点"
            v-bind="udiTraceColBinding('lastNode')"
          >
            <template #header>
              <span class="ulc-th-text">最近节点</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-strong ulc-wrap-text">{{ row.lastEventName || '-' }}</span>
                <span class="ulc-time">{{ row.lastEventTime || '-' }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="createTime"
            v-if="isUdiTraceColVisible('createTime')"
            label="创建时间"
            v-bind="udiTraceColBinding('createTime')"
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
            v-if="isUdiTraceColVisible('updateTime')"
            label="修改时间"
            v-bind="udiTraceColBinding('updateTime')"
          >
            <template #header>
              <span class="ulc-th-text">修改时间</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-time">{{ row.updateTime || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="actions"
            v-if="isUdiTraceColVisible('actions')"
            label="操作"
            v-bind="udiTraceColBinding('actions')"
            :fixed="udiTraceActionFixed"
            align="center"
          >
            <template #header>
              <span class="ulc-th-text">操作</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-actions">
                <button class="ulc-action" type="button" @click.stop="openTraceDialog(row.uniqueCode)">追溯</button>
              </div>
            </template>
          </el-table-column>
          <template #empty>
            <MdEmptyState text="暂无追溯记录" hint="调整筛选条件或扫描 UDI / 唯一码后重试" />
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
          @update:size="changeSize"
        />
      </template>
    </MdDataTableCard>

    <!-- ============ 定数包扫码作业（弹窗） ============ -->
    <BaseModal
      :open="quotaDialogOpen"
      title="定数包扫码作业"
      subtitle="低值定数包"
      size="md"
      cancel-text="取消"
      confirm-text="签收入库"
      @close="quotaDialogOpen = false"
      @confirm="signQuotaPackage"
    >
      <template #body>
        <p class="udi-dialog-note">签收入库后可整包消耗并进入结算，支持 UDI / 唯一码 / 定数包码。</p>
        <div class="udi-form-grid">
          <label>
            <span>扫描码 <i class="udi-req">*</i></span>
            <input v-model.trim="packageAction.code" type="text" placeholder="UDI / 唯一码 / 定数包码" @keyup.enter="signQuotaPackage" />
          </label>
          <label>
            <span>消耗科室</span>
            <input v-model.trim="packageAction.deptName" type="text" placeholder="可自动识别，留空将按规则推导" />
          </label>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="quotaDialogOpen = false"></SpdButton>
        <SpdButton label="扫码消耗" tone="info" :disabled="packageActionLoading" @click="consumeQuotaPackage">
          <template #icon><PackageCheck :size="16" /></template>
        </SpdButton>
        <SpdButton label="签收入库" tone="primary" :disabled="packageActionLoading" @click="signQuotaPackage">
          <template #icon><Truck :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <!-- ============ 追溯详情（弹窗 + 页签） ============ -->
    <BaseModal
      :open="traceDialogOpen"
      :title="activeRecord?.uniqueCode || '未选择追溯对象'"
      subtitle="追溯详情"
      size="lg"
      cancel-text="关闭"
      confirm-text="打印"
      @close="traceDialogOpen = false"
      @confirm="printDetail"
    >
      <template #body>
        <div class="udi-trace-head-meta">
          <SpdStatusChip
            v-if="activeRecord"
            :tone="statusTone[activeRecord.currentStatus] || 'neutral'"
          >
            <component :is="statusIcon[activeRecord.currentStatus] || ShieldCheck" :size="13" />
            {{ labelStatus(activeRecord.currentStatus) }}
          </SpdStatusChip>
          <SpdStatusChip
            v-if="activeRecord"
            :tone="activeRecord.traceScope === 'high_value' ? 'warning' : 'success'"
            :label="scopeText[activeRecord.traceScope] || '-'"
          />
          <span class="udi-trace-code">{{ activeRecord?.udiCode || '-' }}</span>
        </div>

        <el-tabs v-model="detailTab" class="udi-trace-tabs">
          <el-tab-pane label="追溯时间线" name="timeline">
            <ol v-if="timeline.length" class="timeline" :class="{ loading: detailLoading }">
              <li
                v-for="(event, idx) in timeline"
                :key="event.traceEventId"
                :class="[`tone-${eventTone(event)}`, { last: idx === timeline.length - 1 }]"
              >
                <span class="timeline-dot">
                  <ShieldCheck :size="14" />
                </span>
                <div class="timeline-content">
                  <div class="timeline-head">
                    <strong>{{ event.eventName || eventText[event.eventType] || event.eventType }}</strong>
                    <small>{{ event.eventTime }}</small>
                  </div>
                  <p class="timeline-meta">
                    <span v-if="event.locationName"><Building2 :size="12" /> {{ event.locationName }}</span>
                    <span v-if="event.operatorName"><User :size="12" /> {{ event.operatorName }}</span>
                    <span v-if="event.bizNo"><Tag :size="12" /> {{ event.bizNo }}</span>
                  </p>
                  <em v-if="event.remark">{{ formatRemarkText(event.remark) }}</em>
                </div>
              </li>
            </ol>
            <EmptyState v-else message="暂无追溯节点" />
          </el-tab-pane>
          <el-tab-pane label="单件详情" name="detail">
            <dl v-if="activeRecord" class="detail-list">
              <dt>对象类型</dt>
              <dd>
                <SpdStatusChip
                  :tone="isHighValue ? 'warning' : 'success'"
                  :label="scopeText[activeRecord.traceScope] || '-'"
                />
              </dd>
              <dt>商品</dt>
              <dd>
                <strong>{{ activeRecord.productName }}</strong>
                <small>{{ activeRecord.productCode }} · {{ activeRecord.specModel || '-' }}</small>
              </dd>
              <dt>UDI</dt>
              <dd class="detail-mono">{{ activeRecord.udiCode }}</dd>
              <dt>唯一码</dt>
              <dd class="detail-mono detail-strong">{{ activeRecord.uniqueCode }}</dd>
              <template v-if="activeRecord.traceScope === 'low_value_quota_pack'">
                <dt>定数包码</dt>
                <dd>{{ activeRecord.packageLabelNo || '-' }}</dd>
                <dt>定数模板</dt>
                <dd>{{ activeRecord.templateName || '-' }} <small>{{ activeRecord.templateCode || '' }}</small></dd>
                <dt>包内数量</dt>
                <dd>{{ activeRecord.packageQuantity || '-' }} {{ activeRecord.packageUnit || '' }}</dd>
              </template>
              <dt>创建时间</dt>
              <dd class="detail-mono">{{ activeRecord.createTime || '-' }}</dd>
              <dt>修改时间</dt>
              <dd class="detail-mono">{{ activeRecord.updateTime || '-' }}</dd>
              <dt>系统批次</dt>
              <dd>{{ activeRecord.batchNo || '-' }}</dd>
              <dt>当前库位</dt>
              <dd>
                <Warehouse :size="12" />
                {{ activeRecord.currentLocation || '-' }}
              </dd>
              <dt>当前科室</dt>
              <dd>
                <Building2 :size="12" />
                {{ activeRecord.currentDepartment || '-' }}
              </dd>
              <dt>有效期</dt>
              <dd>
                <Calendar :size="12" />
                {{ activeRecord.expireDate || '-' }}
              </dd>
              <dt>厂家 / 供应商</dt>
              <dd>{{ activeRecord.manufacturerName || '-' }} <small>/ {{ activeRecord.supplierName || '-' }}</small></dd>
              <template v-if="isHighValue">
                <dt>患者</dt>
                <dd>
                  <User :size="12" />
                  {{ activeRecord.patientNo || '-' }} {{ activeRecord.patientNameMasked || '' }}
                </dd>
              </template>
              <template v-else>
                <dt>包状态</dt>
                <dd>{{ formatStatusText(activeRecord.packageStatus) }}</dd>
              </template>
            </dl>
            <EmptyState v-else message="请选择追溯记录" />
          </el-tab-pane>
        </el-tabs>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="neutral" @click="traceDialogOpen = false"></SpdButton>
        <SpdButton label="打印" tone="neutral" :disabled="!activeRecord" @click="printDetail">
          <template #icon><Printer :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>
  </main>
</template>

<style scoped>
/* =====================================================================
   UDI / 唯一码追溯（标准化版）
   - 单一标准筛选栏（白底、无框套框）
   - 唯一一条动作条（业务动作左、次要动作右）
   - 统一列表表格（主色表头、状态条、等高行）
   - 居中标准弹窗（主色竖条头 + 右对齐底部）
   ===================================================================== */
.udi-page {
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 12px;
  width: 100%;
  min-width: 0;
  margin: 0 !important;
  padding: 16px 20px 24px;
  border: 0 !important;
  background: transparent;
  overflow: visible;
}

.udi-page h3,
.udi-page p {
  margin: 0;
}

/* ---------- 筛选区 ----------
   SpdFilterBar 组件自带白底 + 1px 外框；这里只做页面级微调，
   不重画边框，避免出现「框套框」。 */
.udi-filter-bar {
  background: var(--spd-p-bg);
}

/* ---------- 操作栏 ----------
   所有动作（业务动作 / 刷新 / 打印 / 列设置）统一排在左侧同一行，
   与标准页的动作条一致；右侧留空。 */

/* ---------- 记录表卡片 ---------- */
.udi-records-card {
  min-height: 0;
}

/* ---------- 弹窗 ----------
   弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）已统一由
   frontend/src/components/common/BaseModal.vue 提供，
   本页只描述弹窗**内容**的排版规则。 */

/* 弹窗表单网格：等宽两列，控件单层边框、等高 */
.udi-form-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr));
  gap: 12px 14px;
}

.udi-form-grid label {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.udi-form-grid label > span {
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.udi-form-grid input {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  padding: 0 var(--spd-p-field-padding-x);
  border: var(--spd-p-field-border-width) solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius);
  background: var(--spd-p-field-bg);
  color: var(--spd-p-field-text);
  font-family: inherit;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-base);
}

.udi-form-grid input:focus {
  outline: none;
  border-color: var(--spd-p-field-focus-border);
  box-shadow: 0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring);
}

.udi-req {
  color: var(--spd-p-danger);
  font-style: normal;
}

.udi-dialog-note {
  margin: 0 0 12px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

/* ---------- 追溯详情弹窗 ---------- */
.udi-trace-head-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 10px;
}

.udi-trace-code {
  color: var(--spd-p-text-secondary);
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-sm);
  overflow-wrap: anywhere;
}

.udi-trace-tabs {
  --el-color-primary: var(--spd-p-primary);
}

:deep(.udi-trace-tabs .el-tabs__header) {
  margin-bottom: 12px;
}

:deep(.udi-trace-tabs .el-tabs__item) {
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

:deep(.udi-trace-tabs .el-tabs__content) {
  max-height: 52vh;
  overflow-y: auto;
}

/* ---------- 时间线 ---------- */
.timeline {
  display: flex;
  flex-direction: column;
  margin: 0;
  padding: 4px 0 0;
  list-style: none;
  transition: opacity 0.15s ease;
}

.timeline.loading {
  opacity: 0.55;
}

.timeline li {
  display: grid;
  grid-template-columns: 32px minmax(0, 1fr);
  position: relative;
  padding-bottom: 16px;
}

.timeline li:not(.last)::before {
  content: '';
  position: absolute;
  top: 28px;
  bottom: 0;
  left: 15px;
  width: 2px;
  background: var(--spd-p-border);
}

.timeline-dot {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: 2px solid var(--spd-p-bg);
  border-radius: 50%;
  background: var(--spd-p-border);
  color: var(--spd-p-info);
  z-index: 1;
  box-shadow: var(--spd-p-shadow-1);
}

.timeline li.tone-blue .timeline-dot {
  background: var(--spd-p-border);
  color: var(--spd-p-info-strong);
  box-shadow: var(--spd-p-shadow-1);
}
.timeline li.tone-blue:not(.last)::before {
  background: linear-gradient(180deg, var(--spd-p-info-border) 0%, var(--spd-p-border) 100%);
}

.timeline li.tone-green .timeline-dot {
  background: var(--spd-p-success-bg);
  color: var(--spd-p-success-strong);
  box-shadow: var(--spd-p-shadow-1);
}
.timeline li.tone-green:not(.last)::before {
  background: linear-gradient(180deg, var(--spd-p-success-border) 0%, var(--spd-p-border) 100%);
}

.timeline li.tone-amber .timeline-dot {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-text);
  box-shadow: var(--spd-p-shadow-1);
}
.timeline li.tone-amber:not(.last)::before {
  background: linear-gradient(180deg, var(--spd-p-warning-border) 0%, var(--spd-p-border) 100%);
}

.timeline li.tone-red .timeline-dot {
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
  box-shadow: var(--spd-p-shadow-1);
}
.timeline li.tone-red:not(.last)::before {
  background: linear-gradient(180deg, var(--spd-p-danger-border) 0%, var(--spd-p-border) 100%);
}

.timeline-content {
  min-width: 0;
  padding: 0 0 0 4px;
}

.timeline-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}

.timeline-head strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.timeline-head small {
  color: var(--spd-p-text-tertiary);
  font-size: var(--spd-font-size-xs);
  font-variant-numeric: tabular-nums;
}

.timeline-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin: 4px 0 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.timeline-meta span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.timeline em {
  display: block;
  margin-top: 4px;
  padding: 4px 8px;
  color: var(--spd-p-text-tertiary);
  font-size: var(--spd-font-size-sm);
  font-style: normal;
  background: var(--spd-p-bg-muted);
  border-left: 2px solid var(--spd-p-border-strong);
  border-radius: 0 4px 4px 0;
}

.timeline li.tone-red em {
  background: var(--spd-p-danger-bg);
  border-left-color: var(--spd-p-danger-border);
  color: var(--spd-p-danger-strong);
}

/* ---------- 单件详情 ---------- */
.detail-list {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  gap: 8px 10px;
  margin: 0;
}

.detail-list dt {
  display: flex;
  align-items: center;
  min-height: 28px;
  padding: 4px 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.detail-list dd {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  min-width: 0;
  min-height: 28px;
  margin: 0;
  padding: 4px 0;
  color: var(--spd-p-text-primary);
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  overflow-wrap: anywhere;
}

.detail-list dd > svg {
  color: var(--spd-p-text-muted);
  flex-shrink: 0;
}

.detail-list dd small {
  color: var(--spd-p-text-tertiary);
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
}

.detail-list dd strong {
  display: block;
  width: 100%;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.detail-mono {
  font-family: var(--spd-font-family-mono) !important;
  font-size: var(--spd-font-size-sm) !important;
  color: var(--spd-p-text-secondary) !important;
}

.detail-strong {
  color: var(--spd-p-info-strong) !important;
  font-weight: 600 !important;
}

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .udi-page {
    padding: 12px 12px 20px;
  }
}
</style>
