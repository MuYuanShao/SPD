<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { CheckCircle2, Columns3, Plus, RefreshCw } from '@lucide/vue'
import BaseModal from '../../components/common/BaseModal.vue'
import BaseConfirmModal from '../../components/common/BaseConfirmModal.vue'
import InvoiceFinanceDialog from '../../components/supply-chain/InvoiceFinanceDialog.vue'
import SpdButton from '../../components/common/SpdButton.vue'
import SpdStatusChip from '../../components/common/SpdStatusChip.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import type { SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import {
  createInvoice,
  fetchInvoiceOptions,
  fetchInvoicePayables,
  type InvoicePayable,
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

import { useNotify } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

import { useAuthStore } from '../../stores/auth'

const auth = useAuthStore()
const canWrite = computed(() => auth.canWrite('invoice-management'))
const notify = useNotify()


const loading = ref(false)
const saving = ref(false)
const registerDialogOpen = ref(false)
const verifyConfirmOpen = ref(false)
const verifying = ref(false)
const pendingVerifyRow = ref<InvoiceRow | null>(null)
const rows = ref<InvoiceRow[]>([])
const suppliers = ref<Array<{ supplierId: number; supplierName: string }>>([])
const page = ref(1)
const size = ref(20)
const total = ref(0)
const query = reactive({ keyword: '', status: '' })
const form = reactive({
  confirmRounding: false,
  groupingMode: 'campus' as 'campus' | 'combined',
  supplierConfirmation: '',
  confirmationDate: '',
  supplierId: 0,
  invoiceCode: '',
  invoiceNumber: '',
  invoiceDate: new Date().toISOString().slice(0, 10),
  amount: 0,
  taxAmount: 0,
  remark: '',
})

const payables = ref<Array<InvoicePayable & { amount?: number }>>([])
const campus = ref('')
const online = computed(() => !!payables.value[0]?.collaborationEnabled)
const periodStart = ref('')
const periodEnd = ref('')
const campuses = computed(() => [...new Set(payables.value.map(line => line.campus))])
const visiblePayables = computed(() => payables.value.filter(line =>
  (form.groupingMode === 'combined' || line.campus === campus.value) &&
  (!periodStart.value || line.period >= periodStart.value) && (!periodEnd.value || line.period <= periodEnd.value)))
const allocated = computed(() => visiblePayables.value.reduce((sum, line) => sum + Math.round(Number(line.amount || 0) * 10000), 0) / 10000)
const fetchingPayables = ref(false)
let payableVersion = 0
watch([registerDialogOpen, () => form.supplierId], async ([open, supplier]) => {
  const version = ++payableVersion
  payables.value = []
  form.supplierConfirmation = ''
  form.confirmationDate = ''
  if (!open || !supplier) return
  fetchingPayables.value = true
  try {
    const data = await fetchInvoicePayables(supplier)
    if (version !== payableVersion) return
    payables.value = data
    campus.value = data[0]?.campus || ''
  } catch (error) {
    if (version === payableVersion) flash(error instanceof Error ? error.message : '读取结算余额失败', 'error')
  } finally {
    if (version === payableVersion) fetchingPayables.value = false
  }
})
watch([allocated, () => form.amount, () => form.supplierConfirmation], () => { form.confirmRounding = false })
watch([campus, periodStart, periodEnd, () => form.groupingMode], () => {
  payables.value.forEach(row => { row.amount = undefined })
})



function flash(text: string, tone: 'info' | 'success' | 'error' = 'info') {
  notify.show(tone === 'error' ? 'error' : tone === 'success' ? 'success' : 'info', text)
}

let listVersion = 0
async function load() {
  const version = ++listVersion
  loading.value = true
  notify.success('')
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
    if (version !== listVersion) return
    rows.value = result.rows
    total.value = result.total
    suppliers.value = options
    if (!form.supplierId && options[0]) form.supplierId = options[0].supplierId
  } catch (error) {
    if (version === listVersion) flash(error instanceof Error ? error.message : '发票数据加载失败', 'error')
  } finally {
    if (version === listVersion) loading.value = false
  }
}

async function submit() {
  if (!canWrite.value || saving.value || !registerDialogOpen.value) return
  if (
    !form.supplierId ||
    !form.invoiceCode.trim() ||
    !form.invoiceNumber.trim() ||
    !form.invoiceDate
  ) {
    flash('请完整填写供应商、发票代码、号码和日期', 'error')
    return
  }
  if (online.value && visiblePayables.value.some(row => row.amount && (!row.confirmedOn || row.confirmedOn > form.invoiceDate))) {
    flash('请选择已由供应商确认且确认日期不晚于开票日期的结算单', 'error')
    return
  }
  if (!online.value && (!form.supplierConfirmation.trim() || !form.confirmationDate || form.confirmationDate > form.invoiceDate)) {
    flash('请填写供应商确认凭据，确认日期不得晚于开票日期', 'error')
    return
  }
  const rounding = allocated.value !== form.amount
  if (!form.amount || (rounding && (!form.confirmRounding || Math.floor((Math.round(allocated.value * 10000) + 50) / 100) !== Math.round(form.amount * 100))) ||
      visiblePayables.value.some(row => Number(row.amount) > row.remaining || Number(row.amount) < 0 || (rounding && row.amount && row.amount !== Number(row.remaining)))) {
    flash('请核对分配金额，合计应等于含税金额且各行不得超过余额', 'error')
    return
  }
  saving.value = true
  try {
    const result = await createInvoice({
      ...form,
      allocations: visiblePayables.value.filter(row => row.amount).map(row => ({
        settlementId: row.settlementId, campus: row.campus, amount: Number(row.amount),
      })),
      invoiceCode: form.invoiceCode.trim(),
      invoiceNumber: form.invoiceNumber.trim(),
    })
    flash(`发票 ${result.invoiceNo} 已登记`, 'success')
    registerDialogOpen.value = false
    resetForm()
    page.value = 1
    await load()
  } catch (error) {
    flash(error instanceof Error ? error.message : '发票登记失败', 'error')
  } finally {
    saving.value = false
  }
}

async function verify(row: InvoiceRow) {
  if (!canWrite.value || verifying.value || row.status !== 'pending_verification' || !verifyConfirmOpen.value) return
  verifying.value = true
  try {
    await verifyInvoice(row.invoiceNo)
    flash(`发票 ${row.invoiceNo} 已核验`, 'success')
    verifyConfirmOpen.value = false
    pendingVerifyRow.value = null
    await load()
  } catch (error) {
    flash(error instanceof Error ? error.message : '核验失败', 'error')
  } finally {
    verifying.value = false
  }
}

function openVerifyConfirm(row: InvoiceRow) {
  if (!canWrite.value || verifying.value || row.status !== 'pending_verification') return
  pendingVerifyRow.value = row
  verifyConfirmOpen.value = true
}

function cancelVerifyConfirm() {
  verifyConfirmOpen.value = false
  pendingVerifyRow.value = null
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

function openRegisterDialog() {
  if (!canWrite.value || saving.value) return
  form.invoiceCode = ''
  form.invoiceNumber = ''
  form.amount = 0
  form.taxAmount = 0
  form.remark = ''
  periodStart.value = ''
  periodEnd.value = ''
  registerDialogOpen.value = true
}

function resetForm() {
  form.supplierConfirmation = ''
  form.confirmationDate = ''
  payables.value.forEach(row => { row.amount = undefined })
  form.invoiceCode = ''
  form.invoiceNumber = ''
  form.amount = 0
  form.taxAmount = 0
  form.remark = ''
}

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
      :show-refresh="false"
      @refresh="load"
    />

    <!-- 消息：操作反馈统一走顶部 ElMessage 弹层 -->

    <BaseModal :open="registerDialogOpen" title="登记供应商发票" subtitle="登记后可在列表中核验" width="760px" @close="!saving && (registerDialogOpen = false)">
      <template #body>
        <form class="invoice-form" @submit.prevent="submit">
          <label><span>供应商<b class="req-mark">*</b></span>
            <el-select v-model="form.supplierId" popper-class="spd-select-popper" placeholder="请选择供应商">
              <el-option v-for="item in suppliers" :key="item.supplierId" :label="item.supplierName" :value="item.supplierId" />
            </el-select>
          </label>
          <label><span>结算范围</span><el-select v-model="form.groupingMode">
            <el-option label="分院区" value="campus" /><el-option label="汇总" value="combined" />
          </el-select></label>
          <label v-if="form.groupingMode === 'campus'" class="wide"><span>结算归属院区</span>
            <el-select v-model="campus"><el-option v-for="name in campuses" :key="name" :value="name" :label="name" /></el-select>
          </label>
          <div v-if="online" class="wide">协同确认已启用。仅供应商已确认的当前版本结算单可分配。</div>
          <template v-else>
            <label><span>供应商确认凭据<b class="req-mark">*</b></span><input v-model.trim="form.supplierConfirmation" maxlength="120" placeholder="填写供应商对账确认单号" /></label>
            <label><span>供应商确认日期<b class="req-mark">*</b></span><input v-model="form.confirmationDate" type="date" :max="form.invoiceDate" /></label>
          </template>
          <label><span>发票代码<b class="req-mark">*</b></span><input v-model="form.invoiceCode" placeholder="如 011002100311" /></label>
          <label><span>发票号码<b class="req-mark">*</b></span><input v-model="form.invoiceNumber" placeholder="8 位 / 20 位数字" /></label>
          <label><span>开票日期<b class="req-mark">*</b></span><el-date-picker v-model="form.invoiceDate" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择开票日期" popper-class="spd-select-popper" /></label>
          <label><span>含税金额（元）</span><input v-model.number="form.amount" type="number" min="0" step="0.01" /></label>
          <label><span>税额（元）</span><input v-model.number="form.taxAmount" type="number" min="0" step="0.01" /></label>
          <label><span>起始期间（选填）</span><input v-model="periodStart" type="month" :max="periodEnd" /></label>
          <label><span>截止期间（选填）</span><input v-model="periodEnd" type="month" :min="periodStart" /></label>
          <div class="wide">
            <div>结算分配（元）　合计 {{ allocated.toFixed(4) }}　差额 {{ (form.amount - allocated).toFixed(4) }}</div>
            <el-checkbox v-if="allocated && allocated !== form.amount" v-model="form.confirmRounding">已核对分位舍入尾差（仅限所选行全部结清）</el-checkbox>
            <el-table v-loading="fetchingPayables" :data="visiblePayables" max-height="200" empty-text="当前供应商暂无可分配结算单">
              <el-table-column prop="settlementNo" label="结算单号" min-width="160" />
              <el-table-column prop="period" label="期间" width="86" />
              <el-table-column v-if="online" label="供应商确认" width="110">
                <template #default="{ row }">{{ row.confirmedOn || '待确认' }}</template>
              </el-table-column>
              <el-table-column prop="campus" label="结算归属院区" min-width="110" />
              <el-table-column prop="remaining" label="院区余额" align="right" min-width="100" />
              <el-table-column label="本票分配" width="145">
                <template #default="{ row }"><input v-model.number="row.amount" :disabled="online && !row.confirmationMessage" type="number" min="0" step="0.0001" :max="row.remaining" :aria-label="row.settlementNo + row.campus + '分配金额'" /></template>
              </el-table-column>
            </el-table>
          </div>
          <label class="wide"><span>备注</span><input v-model="form.remark" placeholder="选填，可记录业务背景" /></label>
        </form>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="saving" @click="registerDialogOpen = false" />
        <SpdButton label="重置" tone="neutral" :disabled="saving" @click="resetForm">
          <template #icon><RefreshCw :size="16" /></template>
        </SpdButton>
        <SpdButton v-if="canWrite" label="登记发票" tone="primary" :loading="saving" @click="submit">
          <template #icon><Plus :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <BaseConfirmModal
      v-model:open="verifyConfirmOpen"
      title="核验供应商发票"
      subtitle="核验后将标记为已核验"
      :description="`确认核验发票 ${pendingVerifyRow?.invoiceNo || ''}，金额 ${pendingVerifyRow?.amount} 元，尾差 ${pendingVerifyRow?.roundingDifference || 0} 元？\n${pendingVerifyRow?.settlementNo || '未绑定结算单'}`"
      tone="primary"
      confirm-text="确认核验"
      :loading="verifying"
      @confirm="pendingVerifyRow && verify(pendingVerifyRow)"
      @cancel="cancelVerifyConfirm"
    />

    <!-- 发票列表 -->
    <SpdFilterBar class="invoice-filter-bar" role="search" aria-label="发票管理查询" :fields-per-row="2" :loading="loading" @submit="page = 1; load()" @reset="query.keyword = ''; query.status = ''; page = 1; load()">
        <label><span>关键字</span><input v-model="query.keyword" class="md-input" placeholder="发票编号 / 代码 / 号码 / 供应商" @keyup.enter="page = 1; load()" /></label>
        <label><span>状态</span>
          <el-select v-model="query.status" popper-class="spd-select-popper" placeholder="全部状态">
            <el-option label="全部状态" value="" />
            <el-option label="待核验" value="pending_verification" />
            <el-option label="已核验" value="verified" />
          </el-select>
        </label>
      </SpdFilterBar>
      <MdDataTableCard>
        <template #meta-extra>
          <span class="md-chip">待核验 {{ rows.filter(row => row.status === 'pending_verification').length }}</span>
          <span class="md-chip">已核验 {{ rows.filter(row => row.status === 'verified').length }}</span>
        </template>
        <template #toolbar>
        <div class="invoice-table-actions">
          <InvoiceFinanceDialog @changed="load" />
          <SpdButton v-if="canWrite" label="登记发票" tone="primary" :disabled="loading" @click="openRegisterDialog">
            <template #icon><Plus :size="16" /></template>
          </SpdButton>
          <div class="ulc-col-settings">
          <SpdButton label="列设置" variant="ghost" ref="invoiceDetailColSettingsAnchorRef"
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
                <button v-if="canWrite && row.status === 'pending_verification'" @click="openVerifyConfirm(row)" class="ulc-action is-success" type="button">
                  <CheckCircle2 :size="14" />核验
                </button>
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
  background: var(--spd-p-bg) !important;
  background-image: none !important;
}

.invoice-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

/* ---------- 登记表单（位于标准弹窗 BaseModal 内） ----------
   弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）统一由 BaseModal 提供，
   本页只描述表单内容排版，不再自绘任何弹窗样式。 */
.invoice-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
  align-items: end;
}

.invoice-form label {
  display: grid;
  gap: 6px;
  min-width: 0;
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

/* 控件高度统一走 --spd-p-field-height（34px），与筛选栏 / 表格控件同高。 */
.invoice-form input {
  box-sizing: border-box;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  border: var(--spd-p-field-border-width) solid var(--spd-p-field-border);
  border-radius: var(--spd-p-field-radius);
  padding: 0 var(--spd-p-field-padding-x);
  background: var(--spd-p-field-bg);
  font-size: var(--spd-font-size-base);
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
  color: var(--spd-p-field-text);
}

.invoice-form input:focus {
  outline: none;
  border-color: var(--spd-p-field-focus-border);
  box-shadow: 0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring);
}

/* 【标准化】el-select 单层边框：
   外层 .el-select 不画边框，只有 .el-select__wrapper 画 1px inset 描边，
   杜绝「框中框」的双层框线。 */
.invoice-form :deep(.el-select) {
  width: 100%;
}

.invoice-form :deep(.el-select__wrapper) {
  box-sizing: border-box;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  border-radius: var(--spd-p-field-radius);
  background: var(--spd-p-field-bg);
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset;
}

.invoice-form :deep(.el-select__wrapper:hover) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border-hover) inset;
}

.invoice-form :deep(.el-select__wrapper.is-focused) {
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-focus-border) inset,
    0 0 0 var(--spd-p-focus-width) var(--spd-p-field-focus-ring);
}

/* el-date-picker 与 el-select 同高、同单层描边 */
.invoice-form :deep(.el-date-editor.el-input__wrapper),
.invoice-form :deep(.el-date-editor .el-input__wrapper) {
  box-sizing: border-box;
  height: var(--spd-p-field-height);
  min-height: var(--spd-p-field-height);
  max-height: var(--spd-p-field-height);
  border-radius: var(--spd-p-field-radius);
  background: var(--spd-p-field-bg);
  box-shadow: 0 0 0 var(--spd-p-field-border-width) var(--spd-p-field-border) inset;
}

.invoice-form .wide {
  grid-column: span 2;
}

/* 页面主体只保留筛选栏和列表卡片各自的标准边框，不再叠加外层面板。 */
.invoice-page > .invoice-filter-bar,
.invoice-page > .md-table-card {
  flex: 0 0 auto;
}
.invoice-page > .md-table-card {
  min-height: 0;
  flex: 1 1 auto;
}
.invoice-filter-bar {
  margin-bottom: 16px;
}

.invoice-table-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

/* 结算类页面沿用 Element Plus 表格与共享列设置，不再保留旧版自定义表格 CSS。 */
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
