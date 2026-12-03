<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import {
  FileSpreadsheet,
} from '@lucide/vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import type { SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import {
  createInvoice,
  fetchInvoiceOptions,
  fetchInvoices,
  verifyInvoice,
  type InvoiceRow,
} from '../../api/invoices'
import { formatStatusText } from '../../utils/chineseDisplay'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import SpdFilterBar from '../../components/common/SpdFilterBar.vue'

import {
  Columns3,
  ChevronDown
} from '@lucide/vue'
import { useNotify } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()


const loading = ref(false)
const saving = ref(false)
const rows = ref<InvoiceRow[]>([])
const suppliers = ref<Array<{ supplierId: number; supplierName: string }>>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const query = reactive({ keyword: '', status: '' })
/** 「登记发票」弹窗开关 */
const registerOpen = ref(false)
const form = reactive({
  supplierId: 0,
  invoiceCode: '',
  invoiceNumber: '',
  invoiceDate: new Date().toISOString().slice(0, 10),
  amount: 0,
  taxAmount: 0,
  remark: '',
})

const invoiceTotalCount = computed(() => total.value)
const invoiceVerifiedCount = computed(() => rows.value.filter((row) => row.status === 'verified').length)
const invoicePendingCount = computed(() => rows.value.filter((row) => row.status === 'pending_verification').length)
const invoiceVerifiedAmount = computed(() =>
  rows.value
    .filter((row) => row.status === 'verified')
    .reduce((sum, row) => sum + Number(row.amount || 0), 0)
)
const invoiceTotalAmount = computed(() =>
  rows.value.reduce((sum, row) => sum + Number(row.amount || 0), 0)
)
const invoiceSupplierCount = computed(() => {
  const set = new Set<string>()
  for (const row of rows.value) {
    if (row.supplierName) set.add(row.supplierName)
  }
  return set.size
})

/**
 * 操作反馈统一走 Element Plus ElMessage 弹层（useNotify）。
 *
 * 【缺陷修复】原先这里只写 `message.value` / `messageTone.value` 两个 ref，
 * 而模板早已不再渲染 <StatusMessage>，导致：
 *   - 登记成功后的「发票 XXX 已登记」提示**完全不可见**；
 *   - 必填校验失败（提交空表单）时弹窗原地不动、**没有任何提示**；
 *   - 后端返回的错误信息（发票登记失败 / 发票数据加载失败）同样被静默吞掉。
 * 而 load() 里的 `notify.success('')` 因 useNotify.show() 对空串提前返回，也是空操作。
 * 现在统一由 notify 抛出，调用方无需再关心渲染。
 */
function flash(text: string, tone: 'info' | 'success' | 'error' = 'info') {
  if (!text) return
  if (tone === 'success') notify.success(text)
  else if (tone === 'error') notify.error(text)
  else notify.info(text)
}

async function load() {
  loading.value = true
  try {
    const [result, options] = await Promise.all([
      fetchInvoices({
        page: String(page.value),
        size: String(size.value),
        keyword: query.keyword,
        status: query.status,
      }),
      fetchInvoiceOptions(),
    ])
    rows.value = result.rows
    total.value = result.total
    suppliers.value = options
    if (!form.supplierId && options[0]) form.supplierId = options[0].supplierId
  } catch (error) {
    flash(error instanceof Error ? error.message : '发票数据加载失败', 'error')
  } finally {
    loading.value = false
  }
}

/** 打开「登记发票」弹窗。 */
function openRegister() {
  flash('')
  registerOpen.value = true
}

async function submit() {
  if (
    !form.supplierId ||
    !form.invoiceCode.trim() ||
    !form.invoiceNumber.trim() ||
    !form.invoiceDate
  ) {
    flash('请完整填写供应商、发票代码、号码和日期', 'error')
    return
  }
  saving.value = true
  try {
    const result = await createInvoice({
      ...form,
      invoiceCode: form.invoiceCode.trim(),
      invoiceNumber: form.invoiceNumber.trim(),
    })
    flash(`发票 ${result.invoiceNo} 已登记`, 'success')
    form.invoiceCode = ''
    form.invoiceNumber = ''
    form.amount = 0
    form.taxAmount = 0
    form.remark = ''
    // 登记成功后关闭弹窗并刷新列表
    registerOpen.value = false
    page.value = 1
    await load()
  } catch (error) {
    flash(error instanceof Error ? error.message : '发票登记失败', 'error')
  } finally {
    saving.value = false
  }
}

async function verify(row: InvoiceRow) {
  try {
    await verifyInvoice(row.invoiceNo)
    flash(`发票 ${row.invoiceNo} 已核验`, 'success')
    await load()
  } catch (error) {
    flash(error instanceof Error ? error.message : '核验失败', 'error')
  }
}

function changePage(value: number) {
  page.value = value
  load()
}

function changeSize(value: number) {
  size.value = value
  page.value = 1
  load()
}

/** 【T7】发票列表查询：回到第一页并重新拉取。 */
function searchInvoices() {
  page.value = 1
  void load()
}

/** 【T7】发票列表筛选重置：清空关键词与状态后重新查询。 */
function resetInvoiceFilters() {
  query.keyword = ''
  query.status = ''
  searchInvoices()
}

/**
 * 页面只保留「发票明细」列表；「登记发票」改为标准弹窗（BaseModal）。
 * 原先的 el-tabs 页签切换已移除。
 */
function statusTone(status: string): SpdStatusChipTone {
  return status === 'verified' ? 'success' : 'warning'
}

onMounted(load)

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 默认 'fixed'：每列宽度互相独立，拖拽某一列不影响其它列；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const INVOICEDETAIL_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'invoiceNo', label: 'SPD 发票编号', width: 190, visible: true, weight: 5, minWidth: 140, maxWidth: 280 },
  { key: 'supplierName', label: '供应商', width: 170, visible: true, weight: 5, minWidth: 130, maxWidth: 260 },
  { key: 'invoiceCode', label: '发票代码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'invoiceNumber', label: '发票号码', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'invoiceDate', label: '开票日期', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'taxIncludedAmount', label: '含税金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'taxAmount', label: '税额', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'settlementNo', label: '结算单', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'actions', label: '操作', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200, fill: true }
]

const invoiceDetailCols = useListColumns({
  storageKey: 'spd-invoice-detail-cols-v1',
  defaults: INVOICEDETAIL_COL_DEFAULTS,
  // 混合策略：按权重把内容区宽度铺满给所有列。
  fitMode: 'hybrid',
  reservedWidth: 0
})

const invoiceDetailTableRef = invoiceDetailCols.tableRef
const fillHeightInvoiceDetail = useFillHeightTable({ tableRef: invoiceDetailTableRef })
const isInvoiceDetailColVisible = (key: string) => invoiceDetailCols.isColumnVisible(key)
const invoiceDetailColBinding = (key: string) => invoiceDetailCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const invoiceDetailActionFix = useActionColumnFix()
const invoiceDetailActionFixed = computed(() => invoiceDetailActionFix.actionFixedBinding.value)

watch(
  [invoiceDetailTableRef],
  () => {
    invoiceDetailActionFix.observe(invoiceDetailTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const invoiceDetailColSettingsAnchorRef = ref<HTMLElement | null>(null)
const invoiceDetailColSettingsPopRef = ref<HTMLElement | null>(null)
const invoiceDetailColSettingsPop = useColSettingsPopover({
  open: invoiceDetailCols.settingsOpen,
  anchorRef: invoiceDetailColSettingsAnchorRef,
  popRef: invoiceDetailColSettingsPopRef
})

</script>

<template>
  <section class="invoice-page spd-unified-list">
    <MdPageHeader
      crumb="结算与财务"
      title="发票管理"
      :loading="loading"
      @refresh="load"
    />

    <!-- 消息：操作反馈统一走顶部 ElMessage 弹层 -->

    <!-- 【标准化 T5】登记表单原为与发票列表上下堆叠的页签，
         现改为「登记发票」按钮 + 标准弹窗（BaseModal），
         首屏只保留筛选区 + 列表，列表占满剩余高度。 -->
    <!-- 【T7】列表筛选条件统一改用标准筛选栏：
         按钮顺序「重置 → 查询」由 SpdFilterBar 保证。 -->
    <SpdFilterBar class="invoice-filter-bar" aria-label="发票明细查询" @submit="searchInvoices" @reset="resetInvoiceFilters">
      <label><span>发票编号 / 代码 / 供应商</span>
        <input v-model="query.keyword" class="md-input" placeholder="发票编号 / 代码 / 号码 / 供应商" @keyup.enter="searchInvoices" />
      </label>
      <label><span>状态</span>
        <el-select v-model="query.status" popper-class="spd-select-popper" placeholder="全部状态" clearable>
          <el-option label="全部状态" value="" />
          <el-option label="待核验" value="pending_verification" />
          <el-option label="已核验" value="verified" />
        </el-select>
      </label>
    </SpdFilterBar>
    <MdDataTableCard>
      <template #meta-extra>
        <span class="md-chip primary">共 {{ total }} 张发票</span>
        <span class="md-chip">待核验 {{ invoicePendingCount }}</span>
        <span class="md-chip">已核验 {{ invoiceVerifiedCount }}</span>
        <span class="md-chip">含税 ¥ {{ invoiceTotalAmount.toFixed(2) }}</span>
      </template>
      <template #toolbar>
        <!-- 「登记发票」排在「列设置」之前；「列设置」固定为工具条最后一个元素。 -->
        <SpdButton label="登记发票" tone="primary" @click="openRegister">
          <template #icon><FileSpreadsheet :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="invoiceDetailColSettingsAnchorRef"


            @click="invoiceDetailCols.settingsOpen.value = !invoiceDetailCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="invoiceDetailCols.settingsOpen.value"
ref="invoiceDetailColSettingsPopRef"
:class="{ 'is-align-right': invoiceDetailColSettingsPop.align.value === 'right', 'is-align-up': invoiceDetailColSettingsPop.vertical.value === 'up' }"
:style="invoiceDetailColSettingsPop.popStyle.value"
:columns="invoiceDetailCols.columns.value"
:visible-column-count="invoiceDetailCols.visibleColumnCount.value"
@toggle="invoiceDetailCols.setColumnVisible"
@move="invoiceDetailCols.moveColumn"
@reset="invoiceDetailCols.resetColumns()"
@confirm="invoiceDetailCols.settingsOpen.value = false"
          />
        </div>
      </template>
      <div class="ulc-table-wrap">
        <el-table
          ref="invoiceDetailTableRef"
          :data="rows"
          row-key="invoiceNo"
          border
          stripe
          class="ulc-table is-sticky"
          :max-height="fillHeightInvoiceDetail.maxHeight"
          style="width: 100%"
          :empty-text="'暂无发票记录'"
          @header-dragend="(width: number, oldWidth: number, column: any) => invoiceDetailCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
            <el-table-column
              column-key="invoiceNo"
              v-if="isInvoiceDetailColVisible('invoiceNo')"
              label="SPD 发票编号"
              v-bind="invoiceDetailColBinding('invoiceNo')"
            >
              <template #header>
                <span class="ulc-th-text">SPD 发票编号</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-cell-stack">
                  <span class="ulc-strong ulc-wrap-text">{{ row.invoiceNo }}</span>
                  <span class="ulc-sub ulc-wrap-text is-sub">登记：{{ row.createTime || '-' }}</span>
                  <span class="ulc-sub ulc-wrap-text is-sub">修改：{{ row.updateTime || '-' }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="supplierName"
              v-if="isInvoiceDetailColVisible('supplierName')"
              label="供应商"
              v-bind="invoiceDetailColBinding('supplierName')"
            >
              <template #header>
                <span class="ulc-th-text">供应商</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.supplierName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="invoiceCode"
              v-if="isInvoiceDetailColVisible('invoiceCode')"
              label="发票代码"
              v-bind="invoiceDetailColBinding('invoiceCode')"
            >
              <template #header>
                <span class="ulc-th-text">发票代码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.invoiceCode || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="invoiceNumber"
              v-if="isInvoiceDetailColVisible('invoiceNumber')"
              label="发票号码"
              v-bind="invoiceDetailColBinding('invoiceNumber')"
            >
              <template #header>
                <span class="ulc-th-text">发票号码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.invoiceNumber || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="invoiceDate"
              v-if="isInvoiceDetailColVisible('invoiceDate')"
              label="开票日期"
              v-bind="invoiceDetailColBinding('invoiceDate')"
            >
              <template #header>
                <span class="ulc-th-text">开票日期</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.invoiceDate || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="taxIncludedAmount"
              v-if="isInvoiceDetailColVisible('taxIncludedAmount')"
              label="含税金额"
              v-bind="invoiceDetailColBinding('taxIncludedAmount')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">含税金额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number ulc-wrap-text">{{ row.amount ?? '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="taxAmount"
              v-if="isInvoiceDetailColVisible('taxAmount')"
              label="税额"
              v-bind="invoiceDetailColBinding('taxAmount')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">税额</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-number ulc-wrap-text">{{ row.taxAmount ?? '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="settlementNo"
              v-if="isInvoiceDetailColVisible('settlementNo')"
              label="结算单"
              v-bind="invoiceDetailColBinding('settlementNo')"
            >
              <template #header>
                <span class="ulc-th-text">结算单</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.settlementNo || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isInvoiceDetailColVisible('status')"
              label="状态"
              v-bind="invoiceDetailColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip :tone="statusTone(row.status)" :label="formatStatusText(row.status)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isInvoiceDetailColVisible('actions')"
              label="操作"
              v-bind="invoiceDetailColBinding('actions')"
              :fixed="invoiceDetailActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions">
                <button v-if="row.status === 'pending_verification'" @click="verify(row)" class="ulc-action btn-sm btn-primary" type="button">核验</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无发票记录" />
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

    <!-- 「登记发票」标准弹窗：外壳统一由 BaseModal 提供，
         本页只描述表单内容排版；底部按钮固定为「取消 / 提交」。 -->
    <BaseModal
      :open="registerOpen"
      title="登记发票"
      subtitle="结算与财务"
      size="lg"
      :loading="saving"
      @close="registerOpen = false"
    >
      <template #body>
        <form class="invoice-form" @submit.prevent="submit">
          <label><span>供应商</span>
            <el-select v-model.number="form.supplierId" popper-class="spd-select-popper" placeholder="请选择供应商">
              <el-option v-for="item in suppliers" :key="item.supplierId" :label="item.supplierName" :value="item.supplierId" />
            </el-select>
          </label>
          <label><span>发票代码</span><input v-model="form.invoiceCode" placeholder="如 011002100311" /></label>
          <label><span>发票号码</span><input v-model="form.invoiceNumber" placeholder="8 位 / 20 位数字" /></label>
          <!-- 【T1】开票日期改用 Element Plus 中文日历。
               value-format="YYYY-MM-DD" 与后端 InvoiceService 的
               Date.valueOf(body.invoiceDate) 契约一致（supplier_invoice.invoice_date 是 DATE 列）。 -->
          <label><span>开票日期</span>
            <el-date-picker
              v-model="form.invoiceDate"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="选择开票日期"
              clearable
              popper-class="spd-select-popper"
              class="invoice-date-picker"
            />
          </label>
          <label><span>含税金额（元）</span><input v-model.number="form.amount" type="number" min="0" step="0.01" /></label>
          <label><span>税额（元）</span><input v-model.number="form.taxAmount" type="number" min="0" step="0.01" /></label>
          <label class="wide"><span>备注</span><input v-model="form.remark" placeholder="选填，可记录业务背景" /></label>
        </form>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="saving" @click="registerOpen = false"></SpdButton>
        <SpdButton label="提交" tone="primary" :loading="saving" @click="submit"></SpdButton>
      </template>
    </BaseModal>
  </section>
</template>

<style scoped>
/* =====================================================================
   发票管理 InvoiceManagementView 样式（沿用结算对账 finance 主题）
   ===================================================================== */

.invoice-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  max-width: none;
  padding: 16px 20px 24px;
}

/* ---------- 筛选区与列表之间的间距（按标准页：略大） ---------- */
.invoice-page > .spd-filter-bar {
  margin-bottom: 6px;
}

/* 列表卡片占满剩余高度 */
.invoice-page > .md-table-card {
  flex: 1 1 auto;
  min-height: 320px;
}

.invoice-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

/* ---------- 登记表单（位于标准弹窗 BaseModal 内） ----------
   弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）统一由 BaseModal 提供，
   本页只描述表单内容排版，不再自绘任何弹窗样式。 */
.invoice-form {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
  align-items: end;
}

.invoice-form label {
  display: grid;
  gap: 6px;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

/* 控件高度统一走 --spd-p-field-height（34px），与筛选栏 / 表格控件同高。 */
.invoice-form input,
.invoice-form select {
  box-sizing: border-box;
  min-height: var(--spd-p-field-height, 34px);
  height: var(--spd-p-field-height, 34px);
  border: 1px solid var(--spd-p-border-strong);
  border-radius: 6px;
  padding: 0 11px;
  background: var(--spd-p-bg);
  font-size: var(--spd-font-size-base);
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
  color: var(--spd-text-primary);
}

.invoice-form input:focus,
.invoice-form select:focus {
  outline: none;
  border-color: var(--spd-p-border-strong);
  box-shadow: none;
}

/* 【标准化】el-select 单层边框：
   外层 .el-select 不画边框，只有 .el-select__wrapper 画 1px inset 描边，
   杜绝「框中框」的双层框线。 */
.invoice-form :deep(.el-select) {
  width: 100%;
}

.invoice-form :deep(.el-select__wrapper) {
  box-sizing: border-box;
  height: var(--spd-p-field-height, 34px);
  min-height: var(--spd-p-field-height, 34px);
  max-height: var(--spd-p-field-height, 34px);
  border-radius: 6px;
  background: var(--spd-p-bg);
  box-shadow: 0 0 0 1px var(--spd-p-border-strong) inset;
}

/* el-date-picker 与 el-select 同高、同单层描边 */
.invoice-form :deep(.el-date-editor.el-input__wrapper),
.invoice-form :deep(.el-date-editor .el-input__wrapper) {
  box-sizing: border-box;
  height: var(--spd-p-field-height, 34px);
  min-height: var(--spd-p-field-height, 34px);
  max-height: var(--spd-p-field-height, 34px);
  border-radius: 6px;
  background: var(--spd-p-bg);
  box-shadow: 0 0 0 1px var(--spd-p-border-strong) inset;
}

.invoice-form .wide {
  grid-column: span 3;
}

/* ---------- 表格：financial 绿色主题 ---------- */
.invoice-detail-scroll {
  max-height: min(72vh, 820px);
  overflow: auto;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  scrollbar-width: thin;
  scrollbar-color: var(--spd-p-border-strong) transparent;
}

.invoice-detail-scroll::-webkit-scrollbar {
  width: 8px;
  height: 8px;
}

.invoice-detail-scroll::-webkit-scrollbar-thumb {
  background: var(--spd-p-border-strong);
  border-radius: 999px;
}

.invoice-detail-scroll::-webkit-scrollbar-thumb:hover {
  background: var(--spd-p-text-muted);
}

.invoice-detail-table {
  width: 100%;
  min-width: 1200px;
  border-collapse: separate;
  border-spacing: 0;
}

.invoice-detail-table th,
.invoice-detail-table td {
  padding: 9px 12px;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-tight);
  border-bottom: 1px solid var(--spd-p-text-strong);
  text-align: left;
  white-space: nowrap;
}

.invoice-detail-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  padding: 10px 12px;
  background: linear-gradient(180deg, var(--spd-p-primary-bg) 0%, var(--spd-p-success-bg) 100%);
  color: var(--spd-p-primary-strong);
  font-size: var(--spd-font-size-table-head);
  font-weight: 700;
  letter-spacing: 0.2px;
  border-bottom: 1px solid var(--spd-p-success);
}

.invoice-detail-table tbody td {
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
}

.invoice-detail-table tbody tr:nth-child(even) td {
  background: var(--spd-p-bg);
}

.invoice-detail-table tbody tr:hover td {
  background: var(--spd-p-primary-bg);
}

.invoice-empty-row td {
  min-height: min(500px, 60vh);
  padding: 0 !important;
  text-align: center !important;
  vertical-align: middle !important;
}

.invoice-empty-row .empty-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: min(500px, 60vh);
  color: var(--spd-text-tertiary);
  font-size: var(--spd-font-size-base);
}

.invoice-cell-stack {
  display: grid;
  gap: 2px;
  line-height: var(--spd-lh-tight);
}

.invoice-cell-stack > strong {
  font-weight: 700;
  color: var(--spd-text-primary);
  font-size: var(--spd-font-size-base);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.invoice-cell-meta {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-xs);
  font-weight: 400;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.invoice-mono {
  font-family: var(--spd-font-family-mono);
  color: var(--spd-p-text-secondary);
}

.invoice-detail-table .numeric-cell {
  font-variant-numeric: tabular-nums;
  text-align: right;
  white-space: nowrap;
  color: var(--spd-p-text-secondary);
}

.invoice-detail-table .amount-cell {
  color: var(--spd-p-success-strong);
  font-weight: 800;
  font-size: var(--spd-font-size-base);
}

.invoice-detail-table .col-invoice-no,
.invoice-detail-table .col-supplier,
.invoice-detail-table .col-code,
.invoice-detail-table .col-number,
.invoice-detail-table .col-date,
.invoice-detail-table .col-settlement,
.invoice-detail-table .col-status,
.invoice-detail-table .col-action {
  vertical-align: top;
}

.invoice-detail-table .col-supplier,
.invoice-detail-table .col-settlement {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 【已移除】本文件原有的 .status-badge 局部样式（22px 高 / 999px 圆角）。
   列表状态条统一改用 <SpdStatusChip>（styles/components/spd-status-chip.css），
   全站共享同一套高度 / 内边距 / 圆角 / 浅底深字配色。 */

/* 按钮 */
.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 32px;
  height: 32px;
  padding: 0 14px;
  border: 1px solid var(--spd-p-border-strong);
  border-radius: 6px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  line-height: 1;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}

.btn:hover:not(:disabled) {
  background: var(--spd-p-bg-muted);
  border-color: var(--spd-p-text-muted);
}

.btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.btn-primary {
  background: linear-gradient(180deg, var(--spd-p-success) 0%, var(--spd-p-success) 100%);
  border-color: var(--spd-p-success-strong);
  color: var(--spd-p-bg);
}

.btn-primary:hover:not(:disabled) {
  background: linear-gradient(180deg, var(--spd-p-success) 0%, var(--spd-p-success-strong) 100%);
  border-color: var(--spd-p-primary-strong);
  color: var(--spd-p-bg);
}

.btn-sm {
  min-height: 26px;
  height: 26px;
  padding: 0 10px;
  font-size: var(--spd-font-size-sm);
}

/* 状态消息 */
.invoice-page :deep(.status-message) {
  border-radius: 8px;
}

/* 响应式 */
@media (max-width: 1100px) {
  .invoice-form {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .invoice-form .wide {
    grid-column: span 2;
  }
}

@media (max-width: 720px) {
  .invoice-page {
    padding: 12px;
  }
  .invoice-form {
    grid-template-columns: minmax(0, 1fr);
  }
  .invoice-form .wide {
    grid-column: span 1;
  }
}
</style>
