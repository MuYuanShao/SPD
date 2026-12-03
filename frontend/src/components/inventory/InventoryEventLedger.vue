<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Columns3, Eye } from '@lucide/vue'
import MdPageHeader from '../master-data/MdPageHeader.vue'
import MdDataTableCard from '../master-data/MdDataTableCard.vue'
import MdPagination from '../master-data/MdPagination.vue'
import SpdFilterBar from '../common/SpdFilterBar.vue'
import SectionTitle from '../common/SectionTitle.vue'
import StatusMessage from '../common/StatusMessage.vue'
import InventoryEventDetailDialog from './InventoryEventDetailDialog.vue'
import {
  fetchInventoryEventDetail,
  fetchInventoryEvents,
  fetchInventoryTransactionTypes,
  type InventoryEventDetail,
  type InventoryEventQuery,
  type InventoryEventRow,
  type InventoryEventSummary,
  type InventoryTransactionTypeOption
} from '../../api/inventory'
import { useAuthStore } from '../../stores/auth'
import { notifyError } from '../../composables/useNotify'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'

const router = useRouter()
const authStore = useAuthStore()

/* ===== 列表列配置 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 默认 'fixed'：各列宽度互相独立，拖拽一列不影响其它列；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const LEDGER_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'eventNo', label: '事件号', width: 170, visible: true, weight: 6, minWidth: 140, maxWidth: 280 },
  { key: 'scope', label: '科室 / 库房', width: 170, visible: true, flexible: true, idealWidth: 220, weight: 7, minWidth: 130, maxWidth: 320 },
  { key: 'product', label: '商品', width: 190, visible: true, flexible: true, idealWidth: 240, weight: 8, minWidth: 140, maxWidth: 340 },
  { key: 'transactionType', label: '交易类型', width: 120, visible: true, weight: 4, minWidth: 100, maxWidth: 200 },
  { key: 'qtyChange', label: '数量', width: 110, visible: true, weight: 4, minWidth: 95, maxWidth: 180 },
  { key: 'unitPrice', label: '事件单价', width: 110, visible: true, weight: 4, minWidth: 95, maxWidth: 180 },
  { key: 'amount', label: '金额', width: 120, visible: true, weight: 4, minWidth: 100, maxWidth: 190 },
  { key: 'qtyAfter', label: '结存', width: 110, visible: true, weight: 4, minWidth: 95, maxWidth: 180 },
  { key: 'eventTime', label: '发生时间', width: 150, visible: true, weight: 5, minWidth: 130, maxWidth: 230 },
  // 「操作」列是最后一列，用 fill 标记吃掉表格右侧剩余空白，
  // 使整张表铺满内容区（100%）；按钮单行排列，不换行。
  { key: 'actions', label: '操作', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 320, fill: true }
]

const ledgerCols = useListColumns({
  storageKey: 'spd-inventory-event-ledger-cols-v1',
  defaults: LEDGER_COL_DEFAULTS,
  // 混合策略：按权重把内容区宽度铺满给所有列，
  // 「商品 / 科室库房」等长文本列额外享有「理想宽度优先」调剂。
  fitMode: 'hybrid',
  reservedWidth: 0
})

const ledgerTableRef = ledgerCols.tableRef
const isLedgerColVisible = (key: string) => ledgerCols.isColumnVisible(key)
const ledgerColBinding = (key: string) => ledgerCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const ledgerActionFix = useActionColumnFix()
const ledgerActionFixed = computed(() => ledgerActionFix.actionFixedBinding.value)

watch(
  [ledgerTableRef],
  () => {
    ledgerActionFix.observe(ledgerTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const ledgerColSettingsAnchorRef = ref<HTMLElement | null>(null)
const ledgerColSettingsPopRef = ref<HTMLElement | null>(null)
const ledgerColSettingsPop = useColSettingsPopover({
  open: ledgerCols.settingsOpen,
  anchorRef: ledgerColSettingsAnchorRef,
  popRef: ledgerColSettingsPopRef
})

const rows = ref<InventoryEventRow[]>([])
const types = ref<InventoryTransactionTypeOption[]>([])
const loading = ref(false)
const error = ref('')
const advancedOpen = ref(false)
const page = ref(1)
const size = ref(20)
const total = ref(0)
const summary = ref<InventoryEventSummary>()
const detailOpen = ref(false)
const detailLoading = ref(false)
const detail = ref<InventoryEventDetail>()
/**
 * 备注展示文案：
 * 定数包「解包回散货」的内部提示语对业务人员无意义，
 * 统一置空，由弹窗显示「无」。
 */
const detailRemark = computed(() => {
  const remark = detail.value?.remark
  if (detail.value?.eventType === 'quota_unpack_in' && (
    remark === 'unpack package label back to loose stock' || remark === '页面操作解包回散货'
  )) return ''
  return remark
})

const query = reactive({
  startTime: '', endTime: '', transactionTypeCode: '', warehouseName: '', productName: '',
  deptName: '', productCode: '', batchNo: '', productionBatchNo: '', manufacturerName: '',
  supplierName: '', sourceBizNo: ''
})

const hasAdvancedFilter = computed(() => Boolean(query.deptName || query.productCode || query.batchNo ||
  query.productionBatchNo || query.manufacturerName || query.supplierName || query.sourceBizNo))

/** 「更多」按钮是否需要保持展开态（高级条件有值时不自动收起，避免用户看不到已生效的筛选） */
watch(hasAdvancedFilter, (active) => {
  if (active) advancedOpen.value = true
})

/* ---------------------------------------------------------------------
 * 日期区间约束：开始日期不能晚于结束日期
 * ---------------------------------------------------------------------
 * 两层保障：
 *   1) disabled-date —— 在日历面板里把非法日期**置灰**，
 *      开始日期禁掉「晚于结束日期」的那些天，结束日期禁掉「早于开始日期」的那些天；
 *   2) search() 里的显式校验 —— 即便通过键盘输入等方式绕过了置灰，
 *      也要拦下来并提示，绝不带着非法区间发请求。
 * 绑定值是 value-format="YYYY-MM-DD" 的纯字符串，可直接按字典序比较。
 * ------------------------------------------------------------------- */
function toDayStart(value: string) {
  if (!value) return null
  const parsed = new Date(`${value}T00:00:00`)
  return Number.isNaN(parsed.getTime()) ? null : parsed
}

/** 开始日期：禁用晚于结束日期的日期 */
function disableAfterEnd(date: Date) {
  const end = toDayStart(query.endTime)
  if (!end) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  return target.getTime() > end.getTime()
}

/** 结束日期：禁用早于开始日期的日期 */
function disableBeforeStart(date: Date) {
  const start = toDayStart(query.startTime)
  if (!start) return false
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  return target.getTime() < start.getTime()
}

function requestQuery(): InventoryEventQuery {
  return { page: page.value, size: size.value, ...query }
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const result = await fetchInventoryEvents(requestQuery())
    rows.value = result.rows
    total.value = result.total
    summary.value = result.summary
  } catch (err) {
    error.value = err instanceof Error ? err.message : '库存交易流水加载失败'
  } finally {
    loading.value = false
  }
}

function search() {
  // 开始日期不能晚于结束日期：非法区间直接提示并终止，不发请求
  if (query.startTime && query.endTime && query.startTime > query.endTime) {
    notifyError('开始日期不能晚于结束日期')
    return
  }
  page.value = 1
  void load()
}

function reset() {
  Object.keys(query).forEach((key) => { query[key as keyof typeof query] = '' })
  page.value = 1
  advancedOpen.value = false
  void load()
}

async function openDetail(row: InventoryEventRow) {
  detailOpen.value = true
  detailLoading.value = true
  detail.value = undefined
  try {
    detail.value = await fetchInventoryEventDetail(row.eventNo)
  } catch (err) {
    error.value = err instanceof Error ? err.message : '流水详情加载失败'
    detailOpen.value = false
  } finally {
    detailLoading.value = false
  }
}

/** 关闭详情弹窗：清空已加载的明细，避免下次打开时闪现旧数据 */
function closeDetail() {
  detailOpen.value = false
  detail.value = undefined
}

function changePage(next: number) {
  page.value = next
  void load()
}

function changeSize(next: number) {
  size.value = next
  page.value = 1
  void load()
}

function number(value: unknown, digits = 2) {
  if (value === null || value === undefined || value === '') return '-'
  return Number(value).toFixed(digits)
}

function signed(value: unknown) {
  const amount = Number(value || 0)
  return `${amount > 0 ? '+' : ''}${number(amount, 4)}`
}

const sourceTargets: Record<string, { path: string; permission: string }> = {
  receiving_order: { path: '/features/receiving-acceptance', permission: 'receiving-order:read' },
  inventory_stocktaking: { path: '/features/stocktaking-management', permission: 'stocktaking-management:read' },
  batch_price_adjustment: { path: '/features/batch-price-adjustment', permission: 'batch-price-adjustment:read' },
  spd_delivery_order: { path: '/features/picking-delivery', permission: 'picking-delivery:read' },
  department_consumption: { path: '/features/department-consumption', permission: 'department-consumption:read' },
  quota_packing_task: { path: '/features/packing-task-confirmation', permission: 'quota-packing-task:read' }
}

function canOpenSource(event: InventoryEventDetail) {
  const target = event.sourceBizType ? sourceTargets[event.sourceBizType] : undefined
  return Boolean(target && authStore.hasPermission(target.permission))
}

function openSource(event: InventoryEventDetail) {
  const target = event.sourceBizType ? sourceTargets[event.sourceBizType] : undefined
  if (target && canOpenSource(event)) void router.push({ path: target.path, query: { sourceNo: event.sourceBizNo } })
}

/** 当前明细的来源单据是否可跳转（权限 + 单号齐备） */
const detailSourceLinkable = computed(() => Boolean(detail.value && canOpenSource(detail.value)))

/** 点击来源单据时跳转（弹窗内部已确认可跳转） */
function openDetailSource() {
  if (!detail.value) return
  openSource(detail.value)
}

/**
 * 行级样式类名：调价事件（valuation）整行用橙色系底色标记，
 * 与主色区分 —— 迁移到 el-table 后通过 row-class-name 实现。
 */
function ledgerRowClassName({ row }: { row: InventoryEventRow }) {
  return row.eventCategory === 'valuation' ? 'valuation-row' : ''
}

onMounted(async () => {
  const [options] = await Promise.allSettled([fetchInventoryTransactionTypes(), load()])
  if (options.status === 'fulfilled') types.value = options.value.rows
})
</script>

<template>
  <section class="md-page inventory-ledger-page spd-unified-list">
    <MdPageHeader
      crumb="供应链业务 / 库存账务"
      title="库存交易流水"
      :loading="loading"
      @refresh="load"
    />

    <StatusMessage v-if="error" :message="error" tone="error" />

    <section class="hospital-catalog-panel ledger-panel">
      <!-- 【G3】筛选栏统一改用 SpdFilterBar：
           - 底色为标准白（var(--spd-p-bg)，不再用 var(--md-bg-muted) 灰底）；
           - 「查询」「重置」与字段同行（由 SpdFilterBar 的操作区负责）；
           - 「高级筛选」改为标准的「更多 / 收起」折叠，按钮顺序为
             「更多 / 收起」→「重置」→「查询」；
           - 折叠字段放在同一栅格内（v-if 控制），不再另起一块灰底区域。 -->
      <SpdFilterBar
        class="ledger-filter"
        role="search"
        aria-label="库存交易流水筛选"
        collapsible
        :expanded="advancedOpen"
        :loading="loading"
        @submit="search"
        @reset="reset"
        @toggle="advancedOpen = !advancedOpen"
      >
        <label><span>开始日期</span>
          <el-date-picker
            v-model="query.startTime"
            type="date"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            placeholder="选择日期"
            clearable
            popper-class="spd-select-popper"
            class="ledger-date-picker"
            :disabled-date="disableAfterEnd"
          />
        </label>
        <label><span>结束日期</span>
          <el-date-picker
            v-model="query.endTime"
            type="date"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            placeholder="选择日期"
            clearable
            popper-class="spd-select-popper"
            class="ledger-date-picker"
            :disabled-date="disableBeforeStart"
          />
        </label>
        <label><span>交易类型</span><el-select v-model="query.transactionTypeCode" popper-class="spd-select-popper" placeholder="全部类型" aria-label="交易类型"><el-option label="全部类型" value="" /><el-option v-for="type in types" :key="type.code" :label="type.label" :value="type.code" /></el-select></label>
        <label><span>库房</span><input v-model.trim="query.warehouseName" class="md-input" placeholder="库房名称" /></label>
        <label><span>商品</span><input v-model.trim="query.productName" class="md-input" placeholder="商品名称" /></label>
        <template v-if="advancedOpen">
          <label><span>科室</span><input v-model.trim="query.deptName" class="md-input" placeholder="科室名称" /></label>
          <label><span>商品编码</span><input v-model.trim="query.productCode" class="md-input" placeholder="商品编码" /></label>
          <label><span>系统批次</span><input v-model.trim="query.batchNo" class="md-input" placeholder="系统批次号" /></label>
          <label><span>生产批号</span><input v-model.trim="query.productionBatchNo" class="md-input" placeholder="生产批号" /></label>
          <label><span>厂家</span><input v-model.trim="query.manufacturerName" class="md-input" placeholder="生产厂家" /></label>
          <label><span>供应商</span><input v-model.trim="query.supplierName" class="md-input" placeholder="供应商" /></label>
          <label><span>来源单据</span><input v-model.trim="query.sourceBizNo" class="md-input" placeholder="来源单号" /></label>
        </template>
      </SpdFilterBar>

      <div v-if="summary" class="ledger-summary" aria-label="当前筛选汇总">
        <span>入库 <strong>{{ number(summary.inboundQty, 4) }}</strong></span>
        <span>出库 <strong>{{ number(summary.outboundQty, 4) }}</strong></span>
        <span>净变动 <strong>{{ signed(summary.netQty) }}</strong></span>
        <span>交易金额 <strong>¥ {{ number(summary.movementAmount) }}</strong></span>
        <span>调价价值变化 <strong>¥ {{ signed(summary.valuationChange) }}</strong></span>
      </div>

      <!-- 【标准化 · 流水明细标题不再带事件计数】
           原先这里渲染 <span class="muted-hint">共 {{ total }} 条事件</span>，
           标题右侧挂着一串与业务无关的条数（用户报「共 95 条事件」不要）。
           现在标题只保留语义，条数由下方分页器统一显示。 -->
      <SectionTitle title="流水明细" :level="3" />
      <StatusMessage v-if="loading" message="正在加载库存交易流水..." tone="info" />

      <MdDataTableCard class="ledger-table-card">
        <template #toolbar>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="warning" variant="ghost" ref="ledgerColSettingsAnchorRef"
             
             
              @click="ledgerCols.settingsOpen.value = !ledgerCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="ledgerCols.settingsOpen.value"
ref="ledgerColSettingsPopRef"
:class="{ 'is-align-right': ledgerColSettingsPop.align.value === 'right', 'is-align-up': ledgerColSettingsPop.vertical.value === 'up' }"
:style="ledgerColSettingsPop.popStyle.value"
:columns="ledgerCols.columns.value"
:visible-column-count="ledgerCols.visibleColumnCount.value"
@toggle="ledgerCols.setColumnVisible"
@move="ledgerCols.moveColumn"
@reset="ledgerCols.resetColumns()"
@confirm="ledgerCols.settingsOpen.value = false"
          />
          </div>
        </template>
        <!-- 【标准化 · 去掉事件计数】
             原先这里有一个 #meta-extra 计数条「共 N 条」（即用户报的
             「共 95 条事件」），它与下方 MdPagination 自带的「共 N 条」
             重复表达了同一件事：用户在同一屏里会看到两次条数。
             现在删除该计数条，只保留分页器自己的总条数显示。
             ⚠️ 分页器的总数显示**不能删** —— 那是唯一的总条数出口。 -->

        <div class="ulc-table-wrap">
          <el-table
            ref="ledgerTableRef"
            v-loading="loading"
            :data="rows"
            row-key="eventNo"
            border
            stripe
            class="ulc-table is-sticky"
            max-height="560"
            style="width: 100%"
            :empty-text="loading ? '正在加载库存交易流水…' : '当前筛选条件下暂无库存交易流水'"
            :row-class-name="ledgerRowClassName"
            @header-dragend="(width: number, oldWidth: number, column: any) => ledgerCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="eventNo"
              v-if="isLedgerColVisible('eventNo')"
              label="事件号"
              v-bind="ledgerColBinding('eventNo')"
            >
              <template #header>
                <span class="ulc-th-text">事件号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text ledger-event-no">{{ row.eventNo }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="scope"
              v-if="isLedgerColVisible('scope')"
              label="科室 / 库房"
              v-bind="ledgerColBinding('scope')"
            >
              <template #header>
                <span class="ulc-th-text">科室 / 库房</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack ledger-pair-cell">
                  <span class="ulc-strong ulc-wrap-text">{{ row.warehouseName || '-' }}</span>
                  <span class="ulc-sub ulc-wrap-text is-sub">{{ row.deptName || '无科室归属' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="product"
              v-if="isLedgerColVisible('product')"
              label="商品"
              v-bind="ledgerColBinding('product')"
            >
              <template #header>
                <span class="ulc-th-text">商品</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack sticky-product">
                  <span class="ulc-strong ulc-wrap-text">{{ row.productName }}</span>
                  <span class="ulc-mono ulc-wrap-text">{{ row.productCode }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="transactionType"
              v-if="isLedgerColVisible('transactionType')"
              label="交易类型"
              v-bind="ledgerColBinding('transactionType')"
            >
              <template #header>
                <span class="ulc-th-text">交易类型</span>
              </template>
              <template #default="{ row }">
                <span class="event-type-chip" :class="row.eventCategory">{{ row.transactionTypeName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="qtyChange"
              v-if="isLedgerColVisible('qtyChange')"
              label="数量"
              v-bind="ledgerColBinding('qtyChange')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number" :class="{ 'qty-out': Number(row.qtyChange) < 0 }">{{ row.eventCategory === 'valuation' ? '0.0000' : signed(row.qtyChange) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="unitPrice"
              v-if="isLedgerColVisible('unitPrice')"
              label="事件单价"
              v-bind="ledgerColBinding('unitPrice')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">事件单价</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number">¥ {{ number(row.unitPrice) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="amount"
              v-if="isLedgerColVisible('amount')"
              label="金额"
              v-bind="ledgerColBinding('amount')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number">¥ {{ number(row.eventCategory === 'valuation' ? row.valueChange : row.amount) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="qtyAfter"
              v-if="isLedgerColVisible('qtyAfter')"
              label="结存"
              v-bind="ledgerColBinding('qtyAfter')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">结存</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number">{{ number(row.qtyAfter, 4) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="eventTime"
              v-if="isLedgerColVisible('eventTime')"
              label="发生时间"
              v-bind="ledgerColBinding('eventTime')"
            >
              <template #header>
                <span class="ulc-th-text">发生时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-time time-cell">{{ row.eventTime }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isLedgerColVisible('actions')"
              label="操作"
              v-bind="ledgerColBinding('actions')"
              :fixed="ledgerActionFixed"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-actions ledger-actions">
                  <button class="ulc-action" type="button" @click="openDetail(row)">
                    <Eye :size="15" />详情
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
            @update:size="changeSize"
          />
        </template>
      </MdDataTableCard>
    </section>

    <!-- 【标准化 · 详情由右侧抽屉改为居中弹窗】
         样式基准为全站标准弹窗（医院目录「详情」HospitalProductDetailDialog.vue）：
           - 浅色遮罩（var(--spd-p-overlay)），不再是黑色蒙层；
           - 头部浅渐变 + 深色粗体标题 + 标题前 3px 主色竖条；
           - 正文纯白、可滚动，分区之间只留白（不套第二层描边）；
           - 底部纯白操作条 + 1px 上边框 + 右对齐按钮。 -->
    <InventoryEventDetailDialog
      :open="detailOpen"
      :detail="detail"
      :loading="detailLoading"
      :remark="detailRemark"
      :can-open-source="detailSourceLinkable"
      :on-open-source="openDetailSource"
      @close="closeDetail"
    />
  </section>
</template>

<style scoped>
/* ================================================================
   库存交易流水 ledger
   ----------------------------------------------------------------
   与采购管理 / 收货验收 / 库存管理 统一到 md 设计语言：
   1. 页头改用 MdPageHeader
   2. 面板 md 卡片化，查询区紧凑
   3. 表格改用 Element Plus（ulc-table / is-sticky），
      外观统一由 unified-list.css 提供，
      本页只补充事件号 / 商品 / 科室库房等本页特有语义
   4. 汇总条去掉硬编码蓝色，改用主色令牌
   5. 调价事件（valuation）整行橙色系标记

   说明：原先的原生 <table class="master-table ledger-table">
   相关样式（表头吸顶、斑马纹、吸附列）已全部移除 ——
   这些能力改由 el-table + unified-list.css 承担。
   ================================================================ */

/* ---------- 页面外壳 ---------- */
.inventory-ledger-page {
  display: flex !important;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  padding: 0 20px;
}

/* ---------- 面板卡片 ---------- */
.inventory-ledger-page .ledger-panel {
  display: flex !important;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  padding: 14px 16px 16px;
  background: var(--md-bg-card, var(--spd-p-bg));
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius-md, 10px);
  box-shadow: var(--spd-p-shadow-1);
}

/* 表格卡片与外层面板之间留出呼吸感 */
.inventory-ledger-page .ledger-table-card {
  width: 100%;
  min-width: 0;
}

/* ---------- 查询区 ----------
   【G3】筛选栏已统一改用 SpdFilterBar：
     - 外观（白底 / 1px 描边 / 圆角 / 字段栅格 / 高度 / 操作区）
       全部由 styles/components/spd-filter-bar.css 负责，这里不再重复定义，
       只保留本页特有的语义：
         1) 标签颜色对齐全站标准（--spd-p-field-label，字重 600）；
         2) 日期选择器撑满字段宽度；
         3) 汇总条与表格卡片之间的间距。
   ⚠️ 不要再给 .ledger-filter 画第二层边框或另设灰底 ——
      那正是之前「筛选区不是标准白 + 双层边框」的来源。 */
.ledger-filter label {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.ledger-filter label > span {
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  line-height: var(--spd-lh-base);
}

.ledger-filter .md-input,
.ledger-filter .md-select {
  font-size: var(--spd-font-size-base);
}

/* ---------- 日期选择器（Element Plus 中文日期选择器） ----------
   el-date-picker 的外壳是 .el-input__wrapper，共享样式表
   styles/components/spd-input.css 已经把它的高度 / 圆角 / 边框 / 字号
   统一到字段令牌（34px / --spd-p-field-radius / 1px 内阴影环 / 基础字号），
   这里只做一件事：让选择器撑满栅格列宽
   （否则它是 inline-block，宽度不跟着 label 走）。
   三套配色方案（标准白 / 静墨宣纸 / 暗夜黑）都走同一批令牌，无需额外适配。 */
.ledger-filter .ledger-date-picker {
  width: 100%;
}

.ledger-filter .ledger-date-picker .el-input__wrapper {
  width: 100%;
}

/* ---------- 汇总条 ---------- */
.ledger-summary {
  display: flex;
  gap: 8px 22px;
  flex-wrap: wrap;
  align-items: center;
  padding: 9px 12px;
  border: 1px solid var(--md-border-soft, var(--spd-border-subtle));
  border-left: 3px solid var(--md-primary, var(--spd-primary));
  border-radius: var(--md-radius, 6px);
  background: var(--md-bg-muted, var(--spd-bg-page));
  color: var(--md-text-secondary, var(--spd-text-secondary));
  font-size: var(--spd-font-size-sm);
}

.ledger-summary strong {
  margin-left: 5px;
  color: var(--md-text-heading, var(--spd-text-heading));
  font-family: var(--spd-font-family-mono);
  font-variant-numeric: tabular-nums;
  font-weight: 600;
}

.muted-hint {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
}

/* ---------- 表格 ----------
   表格本身（表头吸顶 / 斑马纹 / 列宽拖拽 / 右对齐）
   由 unified-list.css 的 .ulc-table 统一提供，
   这里只补充本页特有的语义样式。 */

/* 事件号列：等宽字体，保持单行不换行 */
.ledger-event-no {
  white-space: nowrap;
}

/* 库房 / 科室 两行结构：与 ulc-cell-stack 叠加使用 */
.ledger-pair-cell {
  width: 100%;
  max-width: 100%;
  min-width: 0;
}

/* 商品列不参与吸附（与事件号列同为 left:0 会互相叠压），
   仅保留最小宽度；事件号列已足够作为定位锚点。 */
.sticky-product {
  min-width: 180px;
}

/* 数字列：居中 + 等宽字体 + 等宽数字（tabular-nums）
   与统一列表标准一致：数值列与普通列一样居中。 */
.ulc-number {
  display: inline-block;
  text-align: center;
  font-family: var(--spd-font-family-mono);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  font-size: var(--spd-font-size-base, 14px);
  font-weight: 400;
  line-height: var(--spd-lh-tight, 1.35);
}

/* 时间列 */
.time-cell {
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

/* ---------- 出库 / 调价 标识 ---------- */
.qty-out {
  color: var(--md-danger, var(--ulc-danger, var(--spd-danger))) !important;
  font-weight: 600;
}

.event-type-chip {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--md-primary-soft, var(--spd-p-primary-bg));
  color: var(--md-primary-strong, var(--md-primary, var(--spd-p-primary)));
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
  white-space: nowrap;
}

/* 调价事件：橙色系，与主色区分 */
.event-type-chip.valuation {
  background: var(--spd-warning-bg, var(--spd-p-warning-bg));
  color: var(--spd-warning-text, var(--spd-p-warning-text));
}

/* 调价事件整行标记：橙色系底色，与主色区分。
   el-table 的斑马纹与 hover 也需要一并压过，因此用 !important。 */
.inventory-ledger-page .ulc-table .el-table__row.valuation-row td.el-table__cell {
  background: color-mix(in srgb, var(--spd-warning-bg, var(--spd-p-warning-bg)) 45%, var(--spd-p-bg)) !important;
}

.inventory-ledger-page .ulc-table .el-table__row.valuation-row:hover td.el-table__cell {
  background: color-mix(in srgb, var(--spd-warning-bg, var(--spd-p-warning-bg)) 70%, var(--spd-p-bg)) !important;
}

/* 操作列：按钮单行不换行 */
.ledger-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  /* 宽度不足时允许换行，避免按钮横向溢出侵占相邻列 */
  flex-wrap: wrap;
  gap: 6px;
  white-space: nowrap;
  max-width: 100%;
  min-width: 0;
}

.ledger-actions .ulc-action {
  flex-shrink: 0;
}

/* ---------- 响应式 ----------
   ⚠️ 筛选栏的栅格换行由 styles/components/spd-filter-bar.css 统一负责
      （auto-fit + minmax(160px, 1fr)，窄屏强制单列），
      这里**不再**重复声明列数，避免两套规则互相覆盖。 */
@media (max-width: 760px) {
  .inventory-ledger-page {
    padding: 12px 12px 20px;
  }

  .ledger-summary {
    display: grid;
    grid-template-columns: 1fr 1fr;
  }
}
</style>

