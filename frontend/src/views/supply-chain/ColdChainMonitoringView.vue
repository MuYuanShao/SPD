<script setup lang="ts">
/**
 * 冷链监控（供应链业务 → 冷链监控）
 * =====================================================================
 * 页面边界：登记并查看冷链异常记录（冷链库温度偏离的异常事件）。
 *
 * 视觉标准（全站唯一出处，页面不另立规则）：
 *   - 筛选区：components/common/SpdFilterBar.vue
 *     + styles/components/spd-filter-bar.css
 *   - 按钮：components/common/SpdButton.vue
 *   - 状态标签：components/common/SpdStatusChip.vue
 *   - 列表卡片 / 分页：components/master-data/MdDataTableCard.vue、MdPagination.vue
 *   - 表格排版：styles/list/unified-list.css（.ulc-table 体系）
 *   - 列宽：composables/useListColumns.ts
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { Columns3, Thermometer } from '@lucide/vue'
import BaseModal from '../../components/common/BaseModal.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'
import SpdButton from '../../components/common/SpdButton.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import SpdColumnSettings from '../../components/common/SpdColumnSettings.vue'
import {
  createColdChainException,
  fetchClosureList,
  fetchClosureOptions,
  type ClosureOptions
} from '../../api/operationalClosure'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { useFillHeightTable } from '../../composables/useFillHeightTable'
import { useNotify } from '../../composables/useNotify'

const notify = useNotify()

const loading = ref(false)
const submitting = ref(false)
const exceptionOpen = ref(false)
const rows = ref<Record<string, unknown>[]>([])
const options = ref<ClosureOptions>({
  departments: [],
  warehouses: [],
  products: [],
  balances: []
})
const currentPage = ref(1)
const pageSize = ref(20)
/** 服务端返回的冷链异常总条数（分页口径） */
const totalItems = ref(0)

const filterForm = reactive({
  warehouseName: '',
  severity: '',
  status: ''
})

const form = reactive({
  warehouseName: '',
  productCode: '',
  temperature: '',
  severity: 'high',
  note: ''
})

const selectedProduct = computed(() =>
  options.value.products.find((product) => product.productCode === form.productCode)
)

/** 严重程度：中文文案 */
function severityText(value: unknown) {
  const status = String(value || '')
  const labels: Record<string, string> = {
    low: '低',
    medium: '中',
    high: '高'
  }
  return labels[status] || status || '-'
}

/**
 * 严重程度 → 全站通用状态条色调（SpdStatusChip 的 tone）。
 * 页面只负责语义映射，浅色底 + 深色字由组件统一提供。
 */
function severityTone(value: unknown): SpdStatusChipTone {
  const v = String(value || '').toLowerCase()
  if (v === 'high') return 'danger'
  if (v === 'medium') return 'warning'
  if (v === 'low') return 'success'
  return 'neutral'
}

/** 处置状态：中文文案 */
function statusText(value: unknown) {
  const status = String(value || '')
  const labels: Record<string, string> = {
    pending_dispose: '待处置',
    disposed: '已处置',
    closed: '已关闭'
  }
  return labels[status] || status || '-'
}

/**
 * 冷链处置状态 → 全站通用状态条色调（SpdStatusChip 的 tone）。
 * 浅色底 + 深色字由组件统一提供，页面只负责语义映射。
 */
function statusTone(value: unknown): SpdStatusChipTone {
  const v = String(value || '').toLowerCase()
  if (v === 'pending_dispose') return 'warning'
  if (v === 'disposed') return 'info'
  return 'neutral'
}

async function loadOptions() {
  options.value = await fetchClosureOptions()
  if (!form.warehouseName) form.warehouseName = options.value.warehouses[0]?.warehouseName || ''
  if (!form.productCode) form.productCode = options.value.products[0]?.productCode || ''
  /* 【筛选默认「全部」】筛选区不再预填第一个库房。
   * 原因：冷链异常数据集中在「冷链库」，而下拉选项的第一个通常是
   * 「SPD中心库」；预填后 visibleRows 会把所有记录都过滤掉，
   * 页面出现「共 12 条」但表格空白的假象（计数取自服务端 total，
   * 行取自前端过滤结果，两者口径不一致）。
   * 「登记异常」表单仍保留预填默认值（新增时需要明确的库房与商品）。 */
}

async function loadData() {
  loading.value = true
  try {
    const page = await fetchClosureList('cold-chain', {
      page: String(currentPage.value),
      size: String(pageSize.value)
    })
    rows.value = page.rows
    totalItems.value = page.total
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '冷链异常记录加载失败')
    rows.value = []
    totalItems.value = 0
  } finally {
    loading.value = false
  }
}

async function refresh() {
  await loadData()
}

/**
 * 筛选（库房 / 严重程度 / 状态）在**当前页数据**上生效。
 *
 * 为什么不走服务端：冷链异常列表接口（/operational-closure/lists/cold-chain）
 * 只接受 page / size，筛选维度由前端在已加载的异常记录上判定，
 * 避免页面出现「筛选控件存在但查询结果没变化」的假交互。
 * 因此查询 / 重置都只刷新本页视图，不重新请求服务端。
 */
const visibleRows = computed(() => {
  const warehouse = filterForm.warehouseName
  const severity = filterForm.severity
  const status = filterForm.status
  return rows.value.filter((row) => {
    if (warehouse && String(row.warehouseName || '') !== warehouse) return false
    if (severity && String(row.severity || '') !== severity) return false
    if (status && String(row.status || '') !== status) return false
    return true
  })
})

async function applyFilter() {
  currentPage.value = 1
  await loadData()
}

async function resetFilter() {
  filterForm.warehouseName = ''
  filterForm.severity = ''
  filterForm.status = ''
  currentPage.value = 1
  await loadData()
}

async function resetForm() {
  form.warehouseName = options.value.warehouses[0]?.warehouseName || ''
  form.productCode = options.value.products[0]?.productCode || ''
  form.temperature = ''
  form.severity = 'high'
  form.note = ''
}

function openExceptionDialog() {
  resetForm()
  exceptionOpen.value = true
}

async function submitException() {
  if (!form.warehouseName || !form.productCode || !form.temperature) {
    notify.warning('请填写库房、商品和温度')
    return
  }
  submitting.value = true
  try {
    const result = await createColdChainException({
      warehouseName: form.warehouseName,
      productCode: form.productCode,
      temperature: form.temperature,
      severity: form.severity
    })
    exceptionOpen.value = false
    currentPage.value = 1
    await loadData()
    notify.success(`冷链异常已登记：${result.eventNo || ''}`)
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '冷链异常登记失败')
  } finally {
    submitting.value = false
  }
}

async function changePage(page: number) {
  const totalPages = Math.max(Math.ceil(totalItems.value / Math.max(pageSize.value, 1)), 1)
  const nextPage = Math.min(Math.max(page, 1), totalPages)
  if (nextPage === currentPage.value) return
  currentPage.value = nextPage
  await loadData()
}

async function changePageSize(size: number) {
  if (size === pageSize.value) return
  pageSize.value = size
  currentPage.value = 1
  await loadData()
}

onMounted(async () => {
  await loadOptions()
  await loadData()
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把内容区宽度铺满给所有列；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。

   列宽配比（实测内容自然宽度换算）：
     异常编号 5 · 库房 4 · 商品信息 6 · 温度 2 · 严重程度 3 · 状态 3 · 登记时间 4
   「温度」权重压到 2：它的内容只有一个数字 + 单位，
   不需要 180px 那么多宽度，之前是整列被拉宽导致右侧留白。
   「商品信息」权重 6 + idealWidth 240：名称与编码两行单行可读。
   ===================================================================== */
const COLDCHAIN_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'exceptionNo', label: '异常编号', width: 170, visible: true, weight: 5, minWidth: 140, maxWidth: 240 },
  { key: 'warehouseName', label: '库房', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 200 },
  { key: 'product', label: '商品信息', width: 220, visible: true, flexible: true, idealWidth: 240, weight: 6, minWidth: 160, maxWidth: 300 },
  { key: 'temperature', label: '温度', width: 100, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'severity', label: '严重程度', width: 110, visible: true, weight: 3, minWidth: 100, maxWidth: 160 },
  { key: 'status', label: '状态', width: 110, visible: true, weight: 3, minWidth: 100, maxWidth: 160 },
  { key: 'recordTime', label: '登记时间', width: 170, visible: true, weight: 4, minWidth: 140, maxWidth: 220, fill: true }
]

const coldChainCols = useListColumns({
  storageKey: 'spd-cold-chain-cols-v1',
  defaults: COLDCHAIN_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const coldChainTableRef = coldChainCols.tableRef
const fillHeightColdChain = useFillHeightTable({ tableRef: coldChainTableRef })
const isColdChainColVisible = (key: string) => coldChainCols.isColumnVisible(key)
const coldChainColBinding = (key: string) => coldChainCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const coldChainColSettingsAnchorRef = ref<HTMLElement | null>(null)
const coldChainColSettingsPopRef = ref<HTMLElement | null>(null)
const coldChainColSettingsPop = useColSettingsPopover({
  open: coldChainCols.settingsOpen,
  anchorRef: coldChainColSettingsAnchorRef,
  popRef: coldChainColSettingsPopRef
})

/** 库房下拉选项（供筛选区使用） */
const warehouseOptions = computed(() =>
  options.value.warehouses.map((warehouse) => warehouse.warehouseName).filter(Boolean)
)

/** 弹窗里的商品下拉选项（名称 + 编码） */
const productOptions = computed(() =>
  options.value.products.map((product) => ({
    code: product.productCode,
    name: product.productName
  }))
)
</script>

<template>
  <main class="cold-chain-page spd-unified-list">
    <MdPageHeader
      crumb="供应链业务"
      title="冷链监控"
      :loading="loading"
      @refresh="refresh"
    />

    <!-- ============ 筛选区 ============
         统一使用 SpdFilterBar（标准规则见 styles/components/spd-filter-bar.css）：
         标签在控件上方、控件高度 = --spd-p-field-height、操作区独立靠右。
         三个筛选字段用「固定宽度」布局，不再平均铺满整屏。
         筛选栏与下方列表之间留 16px 呼吸间距（标准页口径）。 -->
    <SpdFilterBar class="cold-filter-bar" @submit="applyFilter" @reset="resetFilter">
      <label class="cold-filter-field">
        <span>库房</span>
        <el-select
          v-model="filterForm.warehouseName"
          placeholder="全部库房"
          clearable
          popper-class="spd-select-popper"
          aria-label="库房"
        >
          <el-option v-for="name in warehouseOptions" :key="name" :label="name" :value="name" />
        </el-select>
      </label>
      <label class="cold-filter-field">
        <span>严重程度</span>
        <el-select
          v-model="filterForm.severity"
          placeholder="全部程度"
          clearable
          popper-class="spd-select-popper"
          aria-label="严重程度"
        >
          <el-option label="高" value="high" />
          <el-option label="中" value="medium" />
          <el-option label="低" value="low" />
        </el-select>
      </label>
      <label class="cold-filter-field">
        <span>状态</span>
        <el-select
          v-model="filterForm.status"
          placeholder="全部状态"
          clearable
          popper-class="spd-select-popper"
          aria-label="状态"
        >
          <el-option label="待处置" value="pending_dispose" />
          <el-option label="已处置" value="disposed" />
          <el-option label="已关闭" value="closed" />
        </el-select>
      </label>
    </SpdFilterBar>

    <!-- ============ 列表卡片 ============
         操作栏与表格合并在同一张卡片里：
         左侧业务动作「登记异常」，右侧次要动作「列设置」（一行内左右分列）。
         顺序与全站标准页一致：业务动作在左，列设置在右。 -->
    <MdDataTableCard>
      <template #toolbar>
        <div class="cold-action-bar">
          <div class="cold-action-bar__main">
            <SpdButton tone="primary" class="cold-register-btn" @click="openExceptionDialog">
              <template #icon><Thermometer :size="16" /></template>
              登记异常
            </SpdButton>
          </div>
          <div class="cold-action-bar__aside">
            <div class="ulc-col-settings">
              <SpdButton label="列设置" tone="warning" variant="ghost" ref="coldChainColSettingsAnchorRef" @click="coldChainCols.settingsOpen.value = !coldChainCols.settingsOpen.value">
                <template #icon><Columns3 :size="16" /></template>
              </SpdButton>
              <SpdColumnSettings
                v-if="coldChainCols.settingsOpen.value"
                ref="coldChainColSettingsPopRef"
                :class="{ 'is-align-right': coldChainColSettingsPop.align.value === 'right', 'is-align-up': coldChainColSettingsPop.vertical.value === 'up' }"
                :style="coldChainColSettingsPop.popStyle.value"
                :columns="coldChainCols.columns.value"
                :visible-column-count="coldChainCols.visibleColumnCount.value"
                @toggle="coldChainCols.setColumnVisible"
                @move="coldChainCols.moveColumn"
                @reset="coldChainCols.resetColumns()"
                @confirm="coldChainCols.settingsOpen.value = false"
              />
            </div>
          </div>
        </div>
      </template>
      <template #meta-extra>
        <span class="md-chip primary">共 {{ totalItems.toLocaleString('zh-CN') }} 条</span>
      </template>

      <div class="ulc-table-wrap">
        <el-table
          ref="coldChainTableRef"
          v-loading="loading"
          :data="visibleRows"
          row-key="exceptionNo"
          border
          stripe
          class="ulc-table is-sticky"
          :max-height="fillHeightColdChain.maxHeight"
          style="width: 100%"
          empty-text="暂无冷链异常记录"
          @header-dragend="(width: number, oldWidth: number, column: any) => coldChainCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
          <el-table-column
            column-key="exceptionNo"
            v-if="isColdChainColVisible('exceptionNo')"
            label="异常编号"
            v-bind="coldChainColBinding('exceptionNo')"
          >
            <template #header>
              <span class="ulc-th-text">异常编号</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-mono ulc-wrap-text">{{ row.bizNo || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="warehouseName"
            v-if="isColdChainColVisible('warehouseName')"
            label="库房"
            v-bind="coldChainColBinding('warehouseName')"
          >
            <template #header>
              <span class="ulc-th-text">库房</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-wrap-text">{{ row.warehouseName || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="product"
            v-if="isColdChainColVisible('product')"
            label="商品信息"
            v-bind="coldChainColBinding('product')"
          >
            <template #header>
              <span class="ulc-th-text">商品信息</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-strong ulc-wrap-text">{{ row.productName || '-' }}</span>
                <span class="ulc-mono ulc-wrap-text">{{ row.productCode || '-' }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="temperature"
            v-if="isColdChainColVisible('temperature')"
            label="温度"
            v-bind="coldChainColBinding('temperature')"
          >
            <template #header>
              <span class="ulc-th-text">温度</span>
            </template>
            <template #default="{ row }">
              <span class="cold-temp ulc-number">
                <strong>{{ row.temperature || '-' }}</strong>
                <em>℃</em>
              </span>
            </template>
          </el-table-column>
          <el-table-column
            column-key="severity"
            v-if="isColdChainColVisible('severity')"
            label="严重程度"
            v-bind="coldChainColBinding('severity')"
          >
            <template #header>
              <span class="ulc-th-text">严重程度</span>
            </template>
            <template #default="{ row }">
              <SpdStatusChip :tone="severityTone(row.severity)" :label="severityText(row.severity)" />
            </template>
          </el-table-column>
          <el-table-column
            column-key="status"
            v-if="isColdChainColVisible('status')"
            label="状态"
            v-bind="coldChainColBinding('status')"
          >
            <template #header>
              <span class="ulc-th-text">状态</span>
            </template>
            <template #default="{ row }">
              <SpdStatusChip :tone="statusTone(row.status)" :label="statusText(row.status)" />
            </template>
          </el-table-column>
          <el-table-column
            column-key="recordTime"
            v-if="isColdChainColVisible('recordTime')"
            label="登记时间"
            v-bind="coldChainColBinding('recordTime')"
          >
            <template #header>
              <span class="ulc-th-text">登记时间</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-time ulc-wrap-text">{{ row.createTime || '-' }}</span>
            </template>
          </el-table-column>
          <template #empty>
            <MdEmptyState text="暂无冷链异常记录" hint="调整上方筛选条件，或点击右上角「登记异常」新增记录" />
          </template>
        </el-table>
      </div>

      <template #pagination>
        <MdPagination
          :page="currentPage"
          :total-pages="Math.max(1, Math.ceil(totalItems / pageSize))"
          :total="totalItems"
          :size="pageSize"
          :loading="loading"
          @update:page="changePage"
          @update:size="changePageSize"
        />
      </template>
    </MdDataTableCard>

    <!-- ============ 登记冷链异常弹窗 ============
         标准页面弹窗形态：居中、单层输入边框、底部按钮右对齐。 -->
    <BaseModal
      :open="exceptionOpen"
      title="登记冷链异常"
      subtitle="冷链监控"
      size="md"
      cancel-text="取消"
      confirm-text="保存异常"
      :loading="submitting"
      @close="exceptionOpen = false"
      @confirm="submitException"
    >
      <template #body>
      <div class="cold-chain-form">
        <label>
          <span>库房</span>
          <el-select v-model="form.warehouseName" popper-class="spd-select-popper" placeholder="请选择库房">
            <el-option v-for="name in warehouseOptions" :key="name" :label="name" :value="name" />
          </el-select>
        </label>
        <label>
          <span>商品</span>
          <el-select v-model="form.productCode" filterable popper-class="spd-select-popper" placeholder="请选择商品">
            <el-option
              v-for="item in productOptions"
              :key="item.code"
              :label="`${item.name} / ${item.code}`"
              :value="item.code"
            />
          </el-select>
        </label>
        <label>
          <span>当前温度（℃）</span>
          <input v-model="form.temperature" type="number" step="0.1" placeholder="例如 9.5" />
        </label>
        <label>
          <span>严重程度</span>
          <el-select v-model="form.severity" popper-class="spd-select-popper">
            <el-option label="高" value="high" />
            <el-option label="中" value="medium" />
            <el-option label="低" value="low" />
          </el-select>
        </label>
      </div>
      <p v-if="selectedProduct" class="cold-chain-product">
        当前商品：{{ selectedProduct.productName }}，规格 {{ selectedProduct.specModel || '-' }}，单位 {{ selectedProduct.unit || '-' }}
      </p>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="submitting" @click="exceptionOpen = false"></SpdButton>
        <SpdButton tone="primary" :loading="submitting" @click="submitException">
          <template #icon><Thermometer :size="16" /></template>
          {{ submitting ? '保存中...' : '保存异常' }}
        </SpdButton>
      </template>
    </BaseModal>
  </main>
</template>

<style scoped>
/* =====================================================================
 * 冷链监控 —— 页面私有样式
 * ---------------------------------------------------------------------
 * 规则：凡是全站已有的标准（筛选栏、按钮、状态条、表格、分页、弹窗）
 * 一律复用全局样式，本文件只补本页特有的三处：
 *   1) 筛选字段的固定宽度（不让字段平均铺满整屏）；
 *   2) 筛选区与列表之间的呼吸间距（标准页口径）；
 *   3) 温度单元格的紧凑排版。
 * ===================================================================== */

.cold-chain-page {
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

.cold-chain-page h3,
.cold-chain-page p {
  margin: 0;
}

/* ---------- 筛选区 ----------
   筛选栏外壳（底色 / 边框 / 内边距 / 操作区位置）与字段栅格
   全部由 styles/components/spd-filter-bar.css 提供，本页不覆盖。
   这里只做两件事：
     1) 让三个字段**填满各自的栅格列**（与标准页「待审批目录」一致），
        不再给 label 写死 200px 宽度 —— 写死宽度会让控件右侧留出
        一大片空白，字段之间的视觉间距被拉大，与标准页紧凑度不符；
     2) 把筛选栏与下方列表之间的间距调到标准页口径（16px 呼吸间距）。 */
.cold-filter-field {
  min-width: 0;
}

.cold-filter-field .el-select {
  width: 100%;
}

/* 筛选栏与列表卡片之间的呼吸间距：
   与标准页「待审批目录」一致（筛选栏 margin-bottom: 16px），
   避免筛选栏描边与列表卡片描边贴在一起形成双线。 */
.cold-filter-bar {
  margin-bottom: 16px;
}

/* ---------- 列表占满剩余高度 ----------
   页面壳（.cold-chain-page）是纵向 flex 列：
     · 筛选栏按内容高度（flex: 0 0 auto），不参与拉伸；
     · 列表卡片吃掉全部剩余高度（flex: 1 1 auto; min-height: 0），
       表格宿主（.ulc-table-wrap）随之撑开，
       useFillHeightTable 读到的就是真实可用高度，表格铺满列表区。 */
.cold-chain-page > .cold-filter-bar {
  flex: 0 0 auto;
}

.cold-chain-page > .md-table-card {
  flex: 1 1 auto;
  min-height: 0;
}

/* ---------- 操作栏 ----------
   筛选区与表格之间唯一的一条操作栏：
   左侧业务动作「登记异常」，右侧次要动作「列设置」，同一行左右分列。 */
.cold-action-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  min-width: 0;
}

.cold-action-bar__main {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.cold-action-bar__aside {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 0 0 auto;
  margin-left: auto;
}

/* 「登记异常」按钮：服从 SpdButton 的统一几何与配色，
   这里只保留图标与文字之间的间距。 */
.cold-register-btn {
  gap: 5px;
}

/* ---------- 表格内的温度 ----------
   温度只用「数字 + 单位」两段，不再是彩色大色块，
   严重程度已经由状态条表达，颜色语义不重复。 */
.cold-temp {
  display: inline-flex;
  align-items: baseline;
  justify-content: center;
  gap: 2px;
  white-space: nowrap;
}

.cold-temp strong {
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  line-height: var(--spd-lh-tight);
}

.cold-temp em {
  font-size: var(--spd-font-size-sm);
  font-style: normal;
  color: var(--spd-p-text-muted);
}

/* ---------- 登记异常弹窗 ----------
   弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）已统一由
   frontend/src/components/common/BaseModal.vue 提供，
   本页只描述弹窗**内容**的排版规则。 */

.cold-chain-form {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 12px 16px;
}

.cold-chain-form label {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.cold-chain-form label > span {
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  line-height: var(--spd-lh-base);
}

.cold-chain-form .el-select {
  width: 100%;
}

/* 原生数字输入：与全站输入框同一套规格（34px / 4px 圆角 / 1px 描边） */
.cold-chain-form input {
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
  font-weight: 400;
  line-height: var(--spd-lh-base);
}

.cold-chain-form input:focus {
  outline: none;
  border-color: var(--spd-p-field-focus-border);
  box-shadow: 0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring);
}

.cold-chain-product {
  margin-top: 14px;
  padding: 10px 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-loose);
}

/* 弹窗底部按钮由 BaseModal 统一右对齐，本页不再重复定义。 */

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .cold-chain-page {
    padding: 12px 12px 20px;
  }
}
</style>
