<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Building2,
  Calendar,
  Download,
  Hash,
  Search,
  ShieldCheck,
  Tag,
  User
} from '@lucide/vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import HighValueOperationsPanel from '../../components/supply-chain/HighValueOperationsPanel.vue'
import SurgeryPanel from '../../components/supply-chain/SurgeryPanel.vue'
import { useChargeDetailQuery } from '../../composables/useChargeDetailQuery'
import { notifyError } from '../../composables/useNotify'
import { useAuthStore } from '../../stores/auth'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import { Eye, ClipboardCheck } from '@lucide/vue'

import { Columns3 } from '@lucide/vue'
import { chargeLoose, internalEnabled, pendingCaptures, saveCapture, type Capture, lowValueRefund, refundTestCharge, refundTestCharges, type HighValueChargeDetail } from '../../api/highValueCharges'
import BaseConfirmModal from '../../components/common/BaseConfirmModal.vue'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
type ChargeTab = 'detail' | 'operations' | 'surgery'
const activeTab = computed<ChargeTab>(() => {
  if (auth.supports('surgery') && route.query.tab === 'surgery') return 'surgery'
  return auth.canWrite('high-value-consumables') && route.query.tab === 'operations' ? 'operations' : 'detail'
})

function switchTab(tab: ChargeTab) {
  if (tab === activeTab.value) return
  router.replace({ path: route.path, query: tab === 'detail' ? {} : { tab } })
}

/** 默认只展示常用条件，UDI/供应商/厂家/注册证折叠 */
const showAllFilters = ref(false)
const detailOpen = ref(false)
const detailRow = ref<HighValueChargeDetail | null>(null)
function openDetail(row: HighValueChargeDetail) { detailRow.value = row; detailOpen.value = true }
const copiedKey = ref('')
let copiedTimer: ReturnType<typeof setTimeout> | undefined
async function copyText(text?: string | null, key = '') {
  if (!text) return
  let copied = false
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      copied = true
    }
  } catch {
    copied = false
  }
  if (!copied) {
    // 兜底：非安全上下文 / 剪贴板权限被拒时走 textarea + execCommand
    try {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.focus()
      ta.select()
      copied = document.execCommand('copy')
      ta.remove()
    } catch {
      copied = false
    }
  }
  if (key) {
    copiedKey.value = copied ? key : ''
    if (copiedTimer) clearTimeout(copiedTimer)
    if (copied) copiedTimer = setTimeout(() => { copiedKey.value = '' }, 1800)
  }
  // 提示写在按钮本身（弹窗内）：ElMessage 的默认层级低于弹窗遮罩，会被盖住看不见
  if (!copied) notify('error', '复制失败，请手动选择复制')
}

const { filters, rows, loading, currentPage, pageSize, totalItems, summary: chargeSummary,
  loadData, search, reset, changePage, changePageSize, notify, confirm } = useChargeDetailQuery()

const refundRow = ref<HighValueChargeDetail>()
const refundOpen = ref(false)
const refundBusy = ref(false)
function canRefund(row: HighValueChargeDetail) {
  return row.refundTestEnabled === true && row.status === 'charged' && row.sourceSystem?.toUpperCase() === 'HIS'
    && !!row.bizNo?.trim() && auth.canWrite('high-value-consumables')
}

const refundLimit = 50
const refundSelection = ref<string[]>([])
const batchRefundOpen = ref(false)
const captureOpen = ref(false)
const captureBusy = ref(false)
const pending = ref<Capture[]>([])
function freshCapture():Capture {
  return {requestKey:Array.from(crypto.getRandomValues(new Uint8Array(16)), b=>b.toString(16).padStart(2,'0')).join(''),
    version:0, patientNo:'', uniqueCode:'', udiCode:''}
}
const capture = ref(freshCapture())
const allowInternal = ref(false)
const looseNo = ref('')
async function postLoose() {
  if (captureBusy.value || !window.confirm('按原消耗单全部数量和目录零售价计费，沿用已有扣库，不推送 HIS。确认继续？')) return
  captureBusy.value = true
  try {
    const result = await chargeLoose(looseNo.value, capture.value.patientNo)
    notify('success', '低值院内计费 ' + result.chargeNo + '，金额 ' + result.amount + ' 元')
    looseNo.value = ''
    capture.value = freshCapture()
    captureOpen.value = false
    await loadData()
  } catch (e) {
    notifyError(e instanceof Error ? e.message : '低值计费失败')
  } finally { captureBusy.value = false }
}
async function editCapture(submit?:boolean,internal=false) {
  if (captureBusy.value) return
  if (submit !== undefined && looseNo.value) return notify('warning','请使用低值院内计费按钮或清空低值原消耗单')
  captureBusy.value = true
  try {
    if (submit !== undefined) {
      if (internal && !window.confirm('确认按医院目录零售价院内计费 1 件？将扣减库存，不推送 HIS。')) return
      const result = await saveCapture(capture.value,submit,internal)
      if (result.state === 'exception') notify('warning','患者或实物码未匹配，请从异常待办补采')
      else if (result.state === 'charged') {
        notify('success','已院内计费 '+result.chargeNo+'，金额 '+result.amount+' 元')
        capture.value = freshCapture()
        await loadData()
      }
      else notify('success',result.state === 'bound' ? '已绑定，等待计费回执' : '已暂存')
    }
    capture.value = freshCapture()
    looseNo.value = ''
    allowInternal.value = false
    pending.value = await pendingCaptures()
    allowInternal.value = await internalEnabled()
    captureOpen.value = true
  } catch (e) {
    notifyError(e instanceof Error ? e.message : '计费采集失败')
  } finally { captureBusy.value = false }
}
const lowOpen = ref(false)
const externalNo = ref('')
const consumptionNo = ref('')
const refundNo = ref('')
const refundQty = ref<Record<number,number>>({})
const original = ref<Awaited<ReturnType<typeof lowValueRefund>>>()
watch([externalNo, consumptionNo], () => { original.value = undefined })
async function lowAction(action: 'check'|'bind'|'refund') {
  if (refundBusy.value || !chargeSummary.value.lowValueRefundTestEnabled) return
  refundBusy.value = true
  try {
    const items = (original.value?.items ?? []).map(i => ({itemId:i.itemId, quantity:refundQty.value[i.itemId] ?? 0})).filter(i => i.quantity > 0)
    if (action === 'refund' && (!refundNo.value.trim() || !items.length)) {
      notify('warning','请填写退费流水号和各批次实际退回数量')
      return
    }
    original.value = await lowValueRefund(action, externalNo.value.trim(), consumptionNo.value.trim(),
      action === 'refund' ? {refundNo:refundNo.value.trim(),items} : undefined)
    refundQty.value = {}
    refundNo.value = ""
    if (action === 'refund') await loadData()
  } catch (e) {
    original.value = undefined
    notifyError(e instanceof Error ? e.message : '请重新核对原单')
  } finally {
    refundBusy.value = false
  }
}
const refundableRows = computed(() => rows.value.filter(canRefund))
const selectedRefundRows = computed(() => refundableRows.value.filter(row => refundSelection.value.includes(row.bizNo)))
watch([rows, activeTab], () => {
  refundSelection.value = []
  batchRefundOpen.value = false
})

async function confirmBatchRefund() {
  if (!batchRefundOpen.value || refundBusy.value || loading.value) return
  const chargeNos = selectedRefundRows.value.map(row => row.bizNo)
  if (!chargeNos.length || chargeNos.length > refundLimit || chargeNos.length !== refundSelection.value.length ||
      new Set(chargeNos).size !== chargeNos.length) {
    batchRefundOpen.value = false
    notify('warning', '可退记录已变化，请重新查询并勾选')
    return
  }
  refundBusy.value = true
  try {
    const result = await refundTestCharges(chargeNos)
    notify('success', `已处理 ${result.total} 笔，恢复库存 ${result.restored} 笔，已退费跳过 ${result.replayed} 笔`)
    await loadData()
  } catch (error) {
    notifyError(error instanceof Error ? error.message : '批量退费请求失败，请刷新核对单据状态')
  } finally {
    refundBusy.value = false
    batchRefundOpen.value = false
  }
}
async function confirmRefund() {
  const row = refundRow.value
  if (!row || refundBusy.value || !canRefund(row) || !rows.value.includes(row)) return
  refundBusy.value = true
  try {
    const result = await refundTestCharge(row.bizNo)
    notify('success', result.idempotent ? '该单已退费，未重复处理' : '退费成功')
    await loadData()
  } catch (error) {
    notifyError(error instanceof Error ? error.message : '退费请求失败，请刷新核对单据状态')
  } finally {
    refundBusy.value = false
    refundOpen.value = false
    refundRow.value = undefined
  }
}


/**
 * 提交收费明细查询。
 * 开始日期晚于结束日期时，用通用消息接口（ElMessage）提示并终止，
 * 不触发任何请求。
 */
function submitChargeSearch() {
  if (filters.dateFrom && filters.dateTo && filters.dateFrom > filters.dateTo) {
    notifyError('开始日期不能晚于结束日期')
    return
  }
  void search()
}

function money(value: number | null, digits = 2) {
  return value == null ? '-' : value.toLocaleString('zh-CN', { minimumFractionDigits: digits, maximumFractionDigits: digits })
}

const summary = computed(() => [
  { label: '收费总金额', value: '¥' + money(chargeSummary.value.totalAmount) },
  { label: '收费总数量', value: String(chargeSummary.value.totalQuantity) },
  { label: '总条数', value: String(totalItems.value) }
])

function priceSource(row: HighValueChargeDetail) {
  switch (row.unitPriceSource) {
    case 'recorded': return '原始单价'
    case 'zero': return '记录为零'
    case 'derived': return '按金额和数量反算'
    case 'unavailable': return '数量为零，无法反算'
    default: return ''
  }
}

function exportRows() {
  if (!rows.value.length) {
    return
  }
  const header = ['计费单号', '外部单号', '患者号', '患者姓名', '科室', '商品编码', '商品名称', '规格', '单位', '供应商', '厂家', '注册证', '注册证到期', '唯一码', 'UDI', '收费数量', '单价', '金额', '计费时间', '单价来源', '原始记录单价']
  const escape = (val: unknown) => {
    const s = val === null || val === undefined ? '' : String(val)
    if (/[",\n]/.test(s)) return '"' + s.replace(/"/g, '""') + '"'
    return s
  }
  const lines = rows.value.map((row) => [
    row.bizNo,
    row.externalChargeNo,
    row.patientNo,
    row.patientName,
    row.deptName,
    row.productCode,
    row.productName,
    row.specModel,
    row.unit,
    row.supplierName,
    row.manufacturerName,
    row.registrationNo,
    row.registrationExpireDate,
    row.uniqueCode,
    row.udiCode,
    row.chargeQuantity,
    row.unitPriceSource === 'unavailable' ? '' : row.unitPrice,
    row.chargeAmount,
    row.chargeTime || row.createTime,
    priceSource(row),
    row.recordedUnitPrice
  ].map(escape).join(','))
  const csv = '\uFEFF' + header.join(',') + '\n' + lines.join('\n')
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  const stamp = new Date().toISOString().replace(/[:T]/g, '-').slice(0, 19)
  a.href = url
  a.download = `收费耗材明细-${stamp}.csv`
  a.click()
  URL.revokeObjectURL(url)
}

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 默认 'fixed'：每列宽度互相独立，拖拽某一列不影响其它列；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const HVCHARGEDETAIL_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'chargeNo', label: '计费单号', width: 180, visible: true, weight: 5, minWidth: 140, maxWidth: 280 },
  { key: 'patient', label: '患者信息', width: 200, visible: true, flexible: true, idealWidth: 240, weight: 8, minWidth: 140, maxWidth: 340 },
  { key: 'product', label: '商品信息', width: 220, visible: true, flexible: true, idealWidth: 260, weight: 9, minWidth: 150, maxWidth: 380 },
  { key: 'col3', label: '供应商 / 厂家', width: 170, visible: true, flexible: true, idealWidth: 210, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'registrationNo', label: '注册证', width: 170, visible: true, flexible: true, idealWidth: 210, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'col5', label: 'UDI / 唯一码', width: 180, visible: true, flexible: true, idealWidth: 220, weight: 6, minWidth: 130, maxWidth: 320 },
  { key: 'quantity', label: '数量', width: 110, visible: true, weight: 3, minWidth: 95, maxWidth: 170 },
  { key: 'unitPrice', label: '单价', width: 110, visible: true, weight: 3, minWidth: 95, maxWidth: 170 },
  { key: 'amount', label: '金额', width: 120, visible: true, weight: 4, minWidth: 100, maxWidth: 180 },
  { key: 'chargeTime', label: '计费时间', width: 170, visible: true, weight: 4, minWidth: 140, maxWidth: 240 },
  { key: 'actions', label: '操作', width: 168, visible: true, weight: 3, minWidth: 156, maxWidth: 210, fill: true }
]

const hvChargeDetailCols = useListColumns({
  storageKey: 'spd-hv-charge-detail-cols-v1',
  defaults: HVCHARGEDETAIL_COL_DEFAULTS,
  // 混合策略：按权重把内容区宽度铺满给所有列，
  // 「患者信息 / 商品信息 / 供应商厂家」等长文本列额外享有「理想宽度优先」调剂。
  fitMode: 'hybrid',
  reservedWidth: 0
})

const hvChargeDetailTableRef = hvChargeDetailCols.tableRef
const fillHeightHvChargeDetail = useFillHeightTable({ tableRef: hvChargeDetailTableRef })
const isHvChargeDetailColVisible = (key: string) => hvChargeDetailCols.isColumnVisible(key)
const hvChargeDetailColBinding = (key: string) => hvChargeDetailCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const hvChargeDetailColSettingsAnchorRef = ref<HTMLElement | null>(null)
const hvChargeDetailColSettingsPopRef = ref<HTMLElement | null>(null)
const hvChargeDetailColSettingsPop = useColSettingsPopover({
  open: hvChargeDetailCols.settingsOpen,
  anchorRef: hvChargeDetailColSettingsAnchorRef,
  popRef: hvChargeDetailColSettingsPopRef
})

</script>

<template><section class="charge-detail-page spd-unified-list" aria-label="收费耗材明细查询">
    <MdPageHeader
      crumb="供应链业务"
      title="收费耗材明细查询"
      :loading="loading"
      @refresh="loadData"
    />

    <div class="charge-tab-strip" role="tablist" aria-label="高值耗材计费模块">
      <button
        type="button"
        role="tab"
        :aria-selected="activeTab === 'detail'"
        :class="['charge-tab', { 'is-active': activeTab === 'detail' }]"
        @click="switchTab('detail')"
      >
        <Search :size="16" />
        计费明细查询
      </button>
      <button
        type="button"
        role="tab"
        v-if="auth.canWrite('high-value-consumables')"
        :aria-selected="activeTab === 'operations'"
        :class="['charge-tab', { 'is-active': activeTab === 'operations' }]"
        @click="switchTab('operations')"
      >
        <ClipboardCheck :size="16" />
        高值耗材计费操作
      </button>
      <button v-if="auth.supports('surgery')" type="button" role="tab" :aria-selected="activeTab === 'surgery'"
        :class="['charge-tab', { 'is-active': activeTab === 'surgery' }]" @click="switchTab('surgery')">手术跟台</button>
    </div>

    <SurgeryPanel v-if="activeTab === 'surgery'" :can-write="auth.canWrite('high-value-consumables')" />
    <HighValueOperationsPanel v-else-if="activeTab === 'operations'" />

    <template v-else>
      <!-- ============ 工作台：常用条件 + 更多条件 + 操作 ============ -->
      <form class="charge-filters" :class="{ 'is-expanded': showAllFilters }" @submit.prevent="submitChargeSearch">
        <SpdFilterBar
          class="charge-query-grid"
          role="search"
          collapsible
          :expanded="showAllFilters"
          :aria-busy="loading"
          @reset="reset"
          @toggle="(v: boolean) => { showAllFilters = v }"
        >
          <label class="charge-filter-primary">
            <span>患者号 / 住院号</span>
            <input v-model.trim="filters.patientNo" placeholder="患者号、住院号" />
          </label>
          <label class="charge-filter-primary">
            <span>患者姓名</span>
            <input v-model.trim="filters.patientName" placeholder="支持脱敏姓名" />
          </label>
          <label class="charge-filter-primary">
            <span>商品编码</span>
            <input v-model.trim="filters.productCode" placeholder="医院目录编码" />
          </label>
          <label class="charge-filter-primary">
            <span>商品名称</span>
            <input v-model.trim="filters.productName" placeholder="耗材名称" />
          </label>
          <label class="charge-filter-primary">
            <span>开始日期</span>
            <el-date-picker
              v-model="filters.dateFrom"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="开始日期"
              clearable
              class="charge-date-picker"
            />
          </label>
          <label class="charge-filter-primary">
            <span>结束日期</span>
            <el-date-picker
              v-model="filters.dateTo"
              type="date"
              format="YYYY-MM-DD"
              value-format="YYYY-MM-DD"
              placeholder="结束日期"
              clearable
              class="charge-date-picker"
            />
          </label>
          <label class="charge-filter-primary">
            <span>唯一码</span>
            <input v-model.trim="filters.uid" placeholder="唯一码" />
          </label>
          <template v-if="showAllFilters">
          <label>
            <span>UDI / DI</span>
            <input v-model.trim="filters.udi" placeholder="UDI-DI / UDI" />
          </label>
          <label>
            <span>供应商</span>
            <input v-model.trim="filters.supplierName" placeholder="供应商名称" />
          </label>
          <label>
            <span>生产厂家</span>
            <input v-model.trim="filters.manufacturerName" placeholder="生产厂家" />
          </label>
          <label>
            <span>耗材类别</span><select v-model="filters.chargeKind"><option value="">全部</option><option value="high">高值</option><option value="low">低值</option></select>
          </label>
          <label><span>计费来源</span><input v-model.trim="filters.sourceSystem" placeholder="HIS / AIMS / SPD_INTERNAL" /></label>
          <label><span>收费状态</span><select v-model="filters.chargeStatus"><option value="">全部</option><option value="charged">已收费</option><option value="partial_refund">部分退费</option><option value="refunded">已退费</option></select></label>
          <label>
            <span>注册证号</span>
            <input v-model.trim="filters.registrationNo" placeholder="注册证号" />
          </label>
          </template>
        </SpdFilterBar>
      </form>

      <!-- ============ 收费明细表 ============ -->
      <section class="charge-table-panel" :aria-busy="loading">
        <MdDataTableCard>
          <template #toolbar>
            <SpdButton v-if="auth.canWrite('high-value-consumables')" tone="info" label="计费采集与补采" @click="editCapture()" />
            <SpdButton v-if="chargeSummary.lowValueRefundTestEnabled && auth.canWrite('high-value-consumables')"
              label="低值退费测试" tone="info" @click="externalNo = ''; consumptionNo = ''; original = undefined; lowOpen = true" />
            <SpdButton v-if="refundableRows.length" tone="danger"
              :label="`批量退费测试（${refundSelection.length}/${refundLimit}）`"
              :disabled="!refundSelection.length || refundBusy || loading" @click="batchRefundOpen = true" />
            <SpdButton label="导出 CSV" tone="info" :disabled="!rows.length" @click="exportRows">
              <template #icon><Download :size="16" /></template>
            </SpdButton>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" ref="hvChargeDetailColSettingsAnchorRef"
             
             
              @click="hvChargeDetailCols.settingsOpen.value = !hvChargeDetailCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
            <SpdColumnSettings
v-if="hvChargeDetailCols.settingsOpen.value"
ref="hvChargeDetailColSettingsPopRef"
:class="{ 'is-align-right': hvChargeDetailColSettingsPop.align.value === 'right', 'is-align-up': hvChargeDetailColSettingsPop.vertical.value === 'up' }"
:style="hvChargeDetailColSettingsPop.popStyle.value"
:columns="hvChargeDetailCols.columns.value"
:visible-column-count="hvChargeDetailCols.visibleColumnCount.value"
@toggle="hvChargeDetailCols.setColumnVisible"
@move="hvChargeDetailCols.moveColumn"
@reset="hvChargeDetailCols.resetColumns()"
@confirm="hvChargeDetailCols.settingsOpen.value = false"
          />
          </div>
          </template>
          <template #meta-extra>
            <span v-for="item in summary" :key="item.label" class="md-chip">{{ item.label }} <strong>{{ item.value }}</strong></span>
          </template>
          <div class="ulc-table-wrap">
            <el-table
              ref="hvChargeDetailTableRef"
              :data="rows"
              row-key="bizNo"
              border
              stripe
              class="ulc-table is-sticky"
              :max-height="fillHeightHvChargeDetail.maxHeight"
              style="width: 100%"
              v-loading="loading"
              :empty-text="'暂无计费明细'"
              @row-click="(row: HighValueChargeDetail) => openDetail(row)"
              @header-dragend="(width: number, oldWidth: number, column: any) => hvChargeDetailCols.handleHeaderDragEnd(width, oldWidth, column)"
            >
              <el-table-column v-if="refundableRows.length" label="勾选" width="54" align="center">
                <template #default="{ row }">
                  <input v-if="canRefund(row)" type="checkbox" class="charge-refund-select" v-model="refundSelection" :value="row.bizNo"
                    :aria-label="`选择退费 ${row.bizNo}`" @click.stop
                    :disabled="refundBusy || loading || (refundSelection.length >= refundLimit && !refundSelection.includes(row.bizNo))" />
                </template>
              </el-table-column>
              <el-table-column
                column-key="chargeNo"
                v-if="isHvChargeDetailColVisible('chargeNo')"
                label="计费单号"
                v-bind="hvChargeDetailColBinding('chargeNo')"
              >
                <template #header>
                  <span class="ulc-th-text">计费单号</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <span class="ulc-strong ulc-wrap-text">{{ row.bizNo || '-' }}</span>
                    <span v-if="row.chargeKind">{{ row.chargeKind === 'low' ? '低值' : '高值' }} · {{ row.sourceSystem }} · {{ row.status === 'refunded' ? '已退费' : row.status === 'partial_refund' ? '部分退费' : row.status === 'charged' ? '已收费' : row.status }}</span>
                    <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.externalChargeNo">外单 {{ row.externalChargeNo }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="patient"
                v-if="isHvChargeDetailColVisible('patient')"
                label="患者信息"
                v-bind="hvChargeDetailColBinding('patient')"
              >
                <template #header>
                  <span class="ulc-th-text">患者信息</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <span class="ulc-strong ulc-wrap-text">{{ row.patientName || '-' }}</span>
                    <span class="ulc-sub ulc-wrap-text is-sub">
                      <User :size="11" />
                      {{ row.patientNo || '-' }}
                    </span>
                    <span class="ulc-sub ulc-wrap-text is-sub">
                      <Building2 :size="11" />
                      {{ row.deptName || '-' }}
                    </span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="product"
                v-if="isHvChargeDetailColVisible('product')"
                label="商品信息"
                v-bind="hvChargeDetailColBinding('product')"
              >
                <template #header>
                  <span class="ulc-th-text">商品信息</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <span class="ulc-strong ulc-wrap-text">{{ row.productName || '-' }}</span>
                    <span class="ulc-mono ulc-wrap-text">
                      <Hash :size="11" />
                      {{ row.productCode || '-' }}
                    </span>
                    <span class="ulc-sub ulc-wrap-text is-sub">
                      {{ row.specModel || '-' }} · {{ row.unit || '-' }}
                    </span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="col3"
                v-if="isHvChargeDetailColVisible('col3')"
                label="供应商 / 厂家"
                v-bind="hvChargeDetailColBinding('col3')"
              >
                <template #header>
                  <span class="ulc-th-text">供应商 / 厂家</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <span class="ulc-strong ulc-wrap-text">{{ row.supplierName || '-' }}</span>
                    <span class="ulc-sub ulc-wrap-text is-sub">{{ row.manufacturerName || '-' }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="registrationNo"
                v-if="isHvChargeDetailColVisible('registrationNo')"
                label="注册证"
                v-bind="hvChargeDetailColBinding('registrationNo')"
              >
                <template #header>
                  <span class="ulc-th-text">注册证</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <span class="ulc-strong ulc-wrap-text">{{ row.registrationNo || '-' }}</span>
                    <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.registrationExpireDate">
                      到期 {{ row.registrationExpireDate }}
                    </span>
                    <span v-else class="ulc-sub ulc-wrap-text is-sub">—</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="col5"
                v-if="isHvChargeDetailColVisible('col5')"
                label="UDI / 唯一码"
                v-bind="hvChargeDetailColBinding('col5')"
              >
                <template #header>
                  <span class="ulc-th-text">UDI / 唯一码</span>
                </template>
                <template #default="{ row }">
                  <div class="ulc-cell-stack">
                    <span class="ulc-mono ulc-wrap-text" data-testid="charge-unique-code">
                      <Tag :size="11" />
                      {{ row.uniqueCode || '-' }}
                    </span>
                    <span class="ulc-mono ulc-wrap-text">
                      <ShieldCheck :size="11" />
                      {{ row.udiCode || '-' }}
                    </span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                column-key="quantity"
                v-if="isHvChargeDetailColVisible('quantity')"
                label="数量"
                v-bind="hvChargeDetailColBinding('quantity')"
                align="right"
              >
                <template #header>
                  <span class="ulc-th-text">数量</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number ulc-wrap-text"><strong>{{ row.chargeQuantity ?? '-' }}</strong></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="unitPrice"
                v-if="isHvChargeDetailColVisible('unitPrice')"
                label="单价"
                v-bind="hvChargeDetailColBinding('unitPrice')"
                align="right"
              >
                <template #header>
                  <span class="ulc-th-text">单价</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number ulc-wrap-text">
                    <span>{{ row.unitPriceSource === 'unavailable' ? '—' : money(row.unitPrice, 6) }}</span>
                    <small v-if="row.unitPriceSource === 'derived'">反算</small>
                  </span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="amount"
                v-if="isHvChargeDetailColVisible('amount')"
                label="金额"
                v-bind="hvChargeDetailColBinding('amount')"
                align="right"
              >
                <template #header>
                  <span class="ulc-th-text">金额</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-number ulc-wrap-text"><strong>¥{{ money(row.chargeAmount) }}</strong></span>
                </template>
              </el-table-column>
              <el-table-column
                column-key="chargeTime"
                v-if="isHvChargeDetailColVisible('chargeTime')"
                label="计费时间"
                v-bind="hvChargeDetailColBinding('chargeTime')"
              >
                <template #header>
                  <span class="ulc-th-text">计费时间</span>
                </template>
                <template #default="{ row }">
                  <span class="ulc-wrap-text">{{ row.chargeTime || row.createTime || '-' }}</span>
                </template>
              </el-table-column>
              <el-table-column column-key="actions" v-if="isHvChargeDetailColVisible('actions')" label="操作" v-bind="hvChargeDetailColBinding('actions')" align="center">
                <template #header><span class="ulc-th-text">操作</span></template>
                <template #default="{ row }">
                  <div class="ulc-actions">
                    <button @click.stop="openDetail(row)" class="ulc-action is-info" type="button"><Eye :size="14" />详情</button>
                    <button v-if="canRefund(row)" class="ulc-action is-danger" type="button" :disabled="refundBusy || loading"
                      @click.stop="refundRow = row; refundOpen = true">退费测试</button>
                  </div>
                </template>
              </el-table-column>
              <template #empty><MdEmptyState text="暂无计费明细" /></template>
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
      </section>
    <el-dialog v-model="captureOpen" title="计费采集与补采" width="min(700px,95vw)" :close-on-click-modal="false">
      <p>可先扫患者号或实物码。补采时请重新核对患者号。仅绑定时等待实际计费回执。</p>
      <el-form label-width="110px" :disabled="captureBusy" @submit.prevent>
        <el-form-item label="患者号"><el-input v-model.trim="capture.patientNo" maxlength="50" placeholder="扫码或手工录入" /></el-form-item>
        <el-form-item v-if="allowInternal" label="低值原消耗单">
          <el-input v-model.trim="looseNo" :disabled="!!capture.uniqueCode || !!capture.udiCode" placeholder="单一低值散货耗材，支持多批次">
            <template #append><el-button :disabled="!capture.patientNo || !looseNo || !!capture.uniqueCode || !!capture.udiCode" @click="postLoose">低值院内计费</el-button></template>
          </el-input>
        </el-form-item>
        <el-form-item label="高值唯一码"><el-input v-model.trim="capture.uniqueCode" maxlength="128" /></el-form-item>
        <el-form-item label="UDI"><el-input v-model.trim="capture.udiCode" maxlength="256" placeholder="可代替唯一码" /></el-form-item>
      </el-form>
      <el-table :data="pending" max-height="240" empty-text="暂无待补采记录">
        <el-table-column label="状态" width="100"><template #default="{row}">{{ row.state==='draft'?'暂存':'异常待办' }}</template></el-table-column>
        <el-table-column prop="patientHint" label="患者号尾号" width="105" />
        <el-table-column label="实物码"><template #default="{row}">{{ row.uniqueCode || row.udiCode || '待补采' }}</template></el-table-column>
        <el-table-column width="90"><template #default="{row}"><el-button link :disabled="captureBusy" @click="capture={...row,patientNo:''}">补采</el-button></template></el-table-column>
      </el-table>
      <template #footer>
        <el-button :disabled="captureBusy" @click="capture=freshCapture()">新建</el-button>
        <el-button :disabled="captureBusy" @click="editCapture(false)">暂存</el-button>
        <el-button v-if="allowInternal" type="warning" :disabled="captureBusy || !capture.patientNo || (!capture.uniqueCode && !capture.udiCode)" @click="editCapture(true,true)">院内独立计费</el-button>
        <el-button type="primary" :loading="captureBusy" @click="editCapture(true)">核验并绑定</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="lowOpen" title="低值散货退费测试" width="min(520px, 95vw)" :close-on-click-modal="false" :show-close="!refundBusy">
      <el-form label-width="120px" :disabled="refundBusy">
        <el-form-item label="HIS 收费明细号"><el-input v-model="externalNo" maxlength="100" /></el-form-item>
        <el-form-item label="原消耗单号"><el-input v-model="consumptionNo" maxlength="50" /></el-form-item>
      </el-form>
      <template v-if="original">
        <p>{{ original.productName }} · {{ original.quantity }} 件</p>
        <p>原库房 {{ original.warehouseName }}　剩余可退 {{ original.remainingQuantity ?? original.quantity }}</p>
        <el-table :data="original.items || []" max-height="240">
          <el-table-column prop="batchNo" label="原批次" />
          <el-table-column prop="remainingQuantity" label="可退数量" width="90" />
          <el-table-column v-if="original.status === 'bound'" label="本次退回" width="170">
            <template #default="{row}"><el-input-number v-model="refundQty[row.itemId]" :min="0" :max="Number(row.remainingQuantity)" :disabled="refundBusy" step-strictly size="small" /></template>
          </el-table-column>
        </el-table>
        <el-input v-if="original.status === 'bound'" v-model="refundNo" maxlength="64" :disabled="refundBusy" placeholder="退费流水号，重试请使用同一流水号" />
        <p>{{ original.status === 'refunded' ? '已退费，库存已恢复' : original.status === 'bound' ? '已绑定。确认退费将恢复原批次库存。' : '请核对原单，绑定后须通过本入口退费。' }}</p>
      </template>
      <template #footer>
        <el-button :disabled="refundBusy" @click="lowOpen = false">关闭</el-button>
        <el-button v-if="!original" type="primary" :disabled="!externalNo.trim() || !consumptionNo.trim()" :loading="refundBusy" @click="lowAction('check')">核对原单</el-button>
        <el-button v-else-if="original.status === 'unbound'" type="primary" :loading="refundBusy" @click="lowAction('bind')">绑定原明细</el-button>
        <el-button v-else-if="original.status === 'bound'" type="danger" :loading="refundBusy" @click="lowAction('refund')">确认退费并恢复库存</el-button>
      </template>
    </el-dialog>
    <BaseConfirmModal v-model:open="batchRefundOpen" title="确认批量退费测试" tone="danger" confirm-text="确认批量退费"
      :description="`共 ${selectedRefundRows.length} 笔 HIS 计费单。确认后将真实恢复库存并调整相关结算，任一笔处理失败将整批回滚。`"
      :loading="refundBusy" @confirm="confirmBatchRefund">
      <template #body>
        <ol class="charge-batch-refund">
          <li v-for="row in selectedRefundRows" :key="row.bizNo">{{ row.bizNo }} · {{ row.productName || row.productCode }} · 数量 {{ row.chargeQuantity }} {{ row.unit }}</li>
        </ol>
      </template>
    </BaseConfirmModal>
    <BaseConfirmModal v-model:open="refundOpen" title="确认退费测试" tone="danger" confirm-text="确认退费"
      :description="`HIS 计费单 ${refundRow?.bizNo} · ${refundRow?.productName || refundRow?.productCode || ''}\n此操作会真实恢复库存并调整相关结算数据，确认继续？`"
      :loading="refundBusy" @cancel="refundRow = undefined" @confirm="confirmRefund" />
    <BaseModal :open="detailOpen" title="收费耗材明细" width="920px" @close="detailOpen = false">
      <template #body>
        <div v-if="detailRow" class="charge-detail-sections">
          <section class="charge-detail-section">
            <h4 class="charge-detail-section-title">计费与患者</h4>
            <dl class="charge-detail-modal-grid">
              <div><dt>计费单号</dt><dd>{{ detailRow.bizNo || '-' }}<small v-if="detailRow.externalChargeNo">外单 {{ detailRow.externalChargeNo }}</small></dd></div>
              <div><dt>患者</dt><dd>{{ detailRow.patientName || '-' }}<small>{{ detailRow.patientNo || '-' }} · {{ detailRow.deptName || '-' }}</small></dd></div>
              <div><dt>患者所属科室</dt><dd>{{ detailRow.patientDept || '-' }}</dd></div>
              <div><dt>开单科室</dt><dd>{{ detailRow.orderingDept || '-' }}</dd></div>
              <div><dt>执行科室</dt><dd>{{ detailRow.executingDept || '-' }}</dd></div>
              <div><dt>实际使用科室</dt><dd>{{ detailRow.actualDept || '-' }}</dd></div>
              <div><dt>成本归属</dt><dd>{{ detailRow.costPending ? '挂起待补' : detailRow.costDept || '-' }}</dd></div>
              <div><dt>扣减仓库</dt><dd>{{ detailRow.deductionWarehouse || '-' }}</dd></div>
              <div><dt>计费时间</dt><dd>{{ detailRow.chargeTime || detailRow.createTime || '-' }}</dd></div>
            </dl>
          </section>
          <section class="charge-detail-section">
            <h4 class="charge-detail-section-title">商品与注册</h4>
            <dl class="charge-detail-modal-grid">
              <div><dt>商品</dt><dd>{{ detailRow.productName || '-' }}<small>{{ detailRow.productCode || '-' }} · {{ detailRow.specModel || '-' }} · {{ detailRow.unit || '-' }}</small></dd></div>
              <div><dt>供应商 / 厂家</dt><dd>{{ detailRow.supplierName || '-' }}<small>{{ detailRow.manufacturerName || '-' }}</small></dd></div>
              <div><dt>注册证</dt><dd>{{ detailRow.registrationNo || '-' }}<small v-if="detailRow.registrationExpireDate">到期 {{ detailRow.registrationExpireDate }}</small></dd></div>
            </dl>
          </section>
          <section class="charge-detail-section">
            <h4 class="charge-detail-section-title">追溯码</h4>
            <dl class="charge-detail-modal-grid">
              <div><dt>唯一码</dt><dd class="charge-mono">{{ detailRow.uniqueCode || '-' }}<button v-if="detailRow.uniqueCode" type="button" class="charge-copy-btn" :class="{ 'is-copied': copiedKey === 'unique' }" @click="copyText(detailRow.uniqueCode, 'unique')">{{ copiedKey === 'unique' ? '已复制' : '复制' }}</button></dd></div>
              <div><dt>UDI</dt><dd class="charge-mono">{{ detailRow.udiCode || '-' }}<button v-if="detailRow.udiCode" type="button" class="charge-copy-btn" :class="{ 'is-copied': copiedKey === 'udi' }" @click="copyText(detailRow.udiCode, 'udi')">{{ copiedKey === 'udi' ? '已复制' : '复制' }}</button></dd></div>
            </dl>
          </section>
          <section class="charge-detail-section">
            <h4 class="charge-detail-section-title">收费金额</h4>
            <dl class="charge-detail-modal-grid">
              <div><dt>数量</dt><dd>{{ detailRow.chargeQuantity ?? '-' }}</dd></div>
              <div><dt>单价</dt><dd>{{ detailRow.unitPriceSource === 'unavailable' ? '—' : '¥' + money(detailRow.unitPrice, 6) }}</dd></div>
              <div v-if="priceSource(detailRow)"><dt>单价来源</dt><dd>{{ priceSource(detailRow) }}</dd></div>
              <div v-if="detailRow.recordedUnitPrice != null"><dt>原始记录单价</dt><dd>¥{{ money(detailRow.recordedUnitPrice, 6) }}</dd></div>
              <div><dt>金额</dt><dd class="charge-amount-strong">¥{{ money(detailRow.chargeAmount) }}</dd></div>
            </dl>
          </section>
        </div>
        <MdEmptyState v-else text="暂无明细" />
      </template>
      <template #footer><SpdButton label="关闭" tone="primary" @click="detailOpen = false" /></template>
    </BaseModal>
    </template>
  </section>
</template>

<style scoped>
/* =====================================================================
   收费耗材明细查询（重制版）
   - 三段式工作台：查询条件卡 / 汇总条 / 明细表
   - 条件折叠：常用 7 项 + 「更多」行内展开 4 项
     （SpdFilterBar 的 collapsible，与「医院商品目录」标准页同款）
   - 表格行可点击展开单条详情
   - 金额/数量/UDI 字段带语义色调
   - 保留横向滚动条
   ===================================================================== */
.charge-refund-select {
  width: 1em;
  height: 1em;
  margin: 0;
  vertical-align: middle;
  accent-color: var(--spd-p-primary);
}
.charge-batch-refund {
  margin: 12px 0 0;
  max-height: 34vh;
  overflow: auto;
  overflow-wrap: anywhere;
  padding-inline-start: 24px;
  line-height: 1.8;
}
.charge-detail-page {
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  min-width: 0;
  margin: 0 !important;
  padding: 16px 20px 24px;
  border: 0 !important;
  background: transparent;
  overflow: visible;
}

.charge-detail-page h3,
.charge-detail-page p {
  margin: 0;
}

/* ---------- Tab 切换 ---------- */
.charge-tab-strip {
  display: flex;
  align-items: stretch;
  gap: 4px;
  margin: -2px 0 0;
  padding: 0 4px;
  border-bottom: 1px solid var(--spd-border-subtle);
  background: transparent;
}

.charge-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 38px;
  padding: 0 14px;
  border: 0;
  border-bottom: 2px solid transparent;
  border-radius: 6px 6px 0 0;
  background: transparent;
  color: var(--spd-text-secondary, var(--spd-p-info));
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  cursor: pointer;
  transition: color 0.12s ease, border-color 0.12s ease, background 0.12s ease;
}

.charge-tab:hover {
  color: var(--spd-text-heading, var(--spd-p-text));
  background: color-mix(in srgb, var(--spd-p-primary-strong) 5%, transparent);
}

.charge-tab.is-active {
  color: var(--spd-p-info);
  border-bottom-color: var(--spd-p-info);
  background: color-mix(in srgb, var(--spd-p-info) 8%, transparent);
}

.charge-tab:focus-visible {
  outline: 2px solid color-mix(in srgb, var(--spd-p-info) 35%, transparent);
  outline-offset: 2px;
}

/* ---------- 面板通用 ---------- */
.charge-panel {
  box-sizing: border-box;
  min-width: 0;
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}



/* ---------- 查询条件卡 ---------- */
.charge-filters {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* ---------- 筛选条 ----------
   本页筛选区走统一筛选栏组件 <SpdFilterBar>：
   外壳底色 / 边框 / 字段高度 / 标签排版 / 操作区位置全部由
   styles/components/spd-filter-bar.css 提供，本页只保留
   「常用条件 / 更多条件」的显隐逻辑。 */

.charge-query-grid label {
  display: grid;
  gap: 5px;
  min-width: 0;
  margin: 0;
}

.charge-query-grid label > span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.charge-query-grid label > span :deep(svg) {
  color: var(--spd-p-text-muted);
}

/* ---------- Element Plus 中文日期选择器 ----------
   el-date-picker 外壳是 .el-input__wrapper，共享样式表
   styles/components/spd-input.css 已把高度 / 圆角 / 边框 / 字号
   统一到字段令牌（34px / --spd-p-field-radius / 1px 内阴影环 / 基础字号）。
   这里只补两件事：
     1) 选择器撑满栅格列宽（EP 默认是 inline-block，不会跟着 label 走）；
     2) 兜住共享样式表里「原生 input 统一规格」那条通用规则，
        避免内层 input 被画成第二层小框（框中框）。
   三套配色方案都走同一批令牌，无需额外适配。 */
.charge-date-picker {
  width: 100%;
}

.charge-date-picker .el-input__wrapper {
  width: 100%;
}

.charge-filters .charge-filter-extra {
  display: none;
}

.charge-filters.is-expanded .charge-filter-extra {
  display: grid;
}

/* 收费明细查询区按钮：完全服从 SpdButton 统一几何与配色，
   不再覆盖高度 / 内边距 / 字号 / 颜色（此前使用了调色板之外的蓝色渐变，
   与全站青玉主色不一致）。这里只保留图标间距与靠右布局。 */
.charge-action-search,
.charge-action-reset,
.charge-action-toggle {
  gap: 4px;
}

/* ---------- 汇总 chips ---------- */
.charge-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.charge-summary-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 150px;
  padding: 6px 12px;
  border: 1px solid;
  border-radius: 999px;
  background: var(--spd-p-bg);
  font-size: var(--spd-font-size-sm);
  transition: transform 0.1s ease;
}

.charge-summary-item:hover {
  transform: translateY(-1px);
}

.charge-summary-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 50%;
}

.charge-summary-label {
  color: var(--spd-text-secondary);
}

.charge-summary-value {
  margin-left: auto;
  color: var(--spd-text-heading);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.charge-summary-item.tone-blue {
  border-color: var(--spd-p-info-border);
  background: var(--spd-p-info-bg);
}
.charge-summary-item.tone-blue .charge-summary-icon {
  color: var(--spd-p-info-strong);
  background: var(--spd-p-border);
}
.charge-summary-item.tone-blue .charge-summary-value {
  color: var(--spd-p-info-strong);
}

.charge-summary-item.tone-green {
  border-color: var(--spd-p-success-border);
  background: var(--spd-p-primary-bg);
}
.charge-summary-item.tone-green .charge-summary-icon {
  color: var(--spd-p-success-strong);
  background: var(--spd-p-success-bg);
}
.charge-summary-item.tone-green .charge-summary-value {
  color: var(--spd-p-primary-strong);
}

.charge-summary-item.tone-amber {
  border-color: var(--spd-p-warning-border);
  background: var(--spd-p-warning-bg);
}
.charge-summary-item.tone-amber .charge-summary-icon {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
}
.charge-summary-item.tone-amber .charge-summary-value {
  color: var(--spd-p-warning-text);
}

.charge-summary-item.tone-cyan {
  border-color: var(--spd-p-success-border);
  background: var(--spd-p-info-bg);
}
.charge-summary-item.tone-cyan .charge-summary-icon {
  color: var(--spd-p-success-text);
  background: var(--spd-p-info-bg);
}
.charge-summary-item.tone-cyan .charge-summary-value {
  color: var(--spd-p-info);
}

.charge-summary-item.tone-purple {
  border-color: var(--spd-p-info-border);
  background: var(--spd-p-bg-subtle);
}
.charge-summary-item.tone-purple .charge-summary-icon {
  color: var(--spd-p-primary);
  background: var(--spd-p-info-bg);
}
.charge-summary-item.tone-purple .charge-summary-value {
  color: var(--spd-p-primary-strong);
}

.charge-summary-item.tone-red {
  border-color: var(--spd-p-danger-border);
  background: var(--spd-p-danger-bg);
}
.charge-summary-item.tone-red .charge-summary-icon {
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
}
.charge-summary-item.tone-red .charge-summary-value {
  color: var(--spd-p-danger-strong);
}

/* ---------- 明细表面板 ----------
   动作按钮全部在 MdDataTableCard 的 #toolbar 中，面板本身不再画卡片边框。 */
.charge-table-panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.tool-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 30px;
  padding: 0 12px;
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
  border-radius: 6px;
  transition: all 0.15s ease;
}

.tool-refresh {
  color: var(--spd-p-text-secondary);
  /* 浅底深字（此前误用近黑底配深灰字，几乎不可见） */
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
}
.tool-refresh:hover:not(:disabled) {
  color: var(--spd-p-text-strong);
  background: var(--spd-p-border);
  border-color: var(--spd-p-border-strong);
}

.tool-export {
  color: var(--spd-p-success-strong);
  background: var(--spd-p-primary-bg);
  border: 1px solid var(--spd-p-success-border);
}
.tool-export:hover:not(:disabled) {
  color: var(--spd-p-success-strong);
  background: var(--spd-p-success-bg);
  border-color: var(--spd-p-success);
}

.tool-print {
  color: var(--spd-p-primary);
  background: var(--spd-p-bg-subtle);
  border: 1px solid var(--spd-p-info-border);
}
.tool-print:hover:not(:disabled) {
  color: var(--spd-p-primary-strong);
  background: var(--spd-p-info-bg);
  border-color: var(--spd-p-primary-strong);
}

.charge-scroll-actions {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding-left: 6px;
  margin-left: 2px;
  border-left: 1px solid var(--spd-p-border);
}

.charge-scroll-actions .btn-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  cursor: pointer;
  transition: all 0.15s ease;
}

.charge-scroll-actions .btn-icon:hover:not(:disabled) {
  border-color: var(--spd-p-info);
  color: var(--spd-p-info);
  background: var(--spd-p-info-bg);
}

.charge-scroll-actions .btn-icon:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

/* ---------- 表格 ---------- */
.charge-detail-scroll {
  width: 100%;
  overflow-x: auto;
  overflow-y: hidden;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  scrollbar-width: thin;
  scrollbar-color: var(--spd-p-border-strong) transparent;
}

.charge-detail-scroll::-webkit-scrollbar {
  height: 8px;
}

.charge-detail-scroll::-webkit-scrollbar-thumb {
  background: var(--spd-p-border-strong);
  border-radius: 999px;
}

.charge-detail-scroll::-webkit-scrollbar-thumb:hover {
  background: var(--spd-p-text-muted);
}

.charge-detail-scroll::-webkit-scrollbar-track {
  background: transparent;
}

.charge-detail-table {
  width: 100%;
  min-width: 1780px;
  border-collapse: separate;
  border-spacing: 0;
  font-size: var(--spd-font-size-base);
}

.charge-detail-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  padding: 10px 14px !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 700 !important;
  /* 表头文字：深色强调文字（深字浅底，保证可读）。
     此前误用 --spd-p-bg-muted（浅灰）配浅蓝底，导致表头文字几乎不可见。 */
  color: var(--spd-p-text-strong) !important;
  background: var(--spd-p-bg-subtle) !important;
  border-bottom: 1px solid var(--spd-p-border) !important;
  text-align: left;
  white-space: nowrap;
  vertical-align: middle;
}

.charge-detail-table tbody td {
  padding: 10px 14px !important;
  border-bottom: 1px solid var(--spd-p-text-strong) !important;
  color: var(--spd-p-text-secondary) !important;
  font-size: var(--spd-font-size-base) !important;
  background: var(--spd-p-bg);
  vertical-align: top;
}

.charge-data-row {
  cursor: pointer;
  transition: background 0.12s ease;
}

.charge-data-row td {
  background: var(--spd-p-bg);
}

.charge-data-row:nth-child(even) td {
  background: var(--spd-p-row-stripe);
}

.charge-data-row:hover td {
  background: var(--spd-p-info-bg) !important;
}

.charge-data-row.selected td {
  background: var(--spd-p-info-bg) !important;
  box-shadow: var(--spd-p-shadow-1);
}

.charge-data-row.selected:hover td {
  background: var(--spd-p-info-bg) !important;
}

.charge-cell-stack {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.charge-cell-stack strong {
  color: var(--spd-text-heading);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.charge-biz-no {
  font-family: var(--spd-font-family-mono);
  color: var(--spd-p-info-strong) !important;
  font-size: var(--spd-font-size-base) !important;
  font-weight: 600 !important;
}

.muted-cell {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  margin-top: 1px;
  color: var(--spd-text-tertiary);
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
}

.muted-cell :deep(svg) {
  color: var(--spd-p-text-muted);
  flex-shrink: 0;
}

.charge-mono {
  font-family: var(--spd-font-family-mono) !important;
  color: var(--spd-p-text-secondary) !important;
  font-size: var(--spd-font-size-base) !important;
}

.numeric-cell {
  text-align: right;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.numeric-cell strong {
  color: var(--spd-text-heading);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.charge-money {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base) !important;
}

.charge-amount strong {
  color: var(--spd-p-danger-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

.charge-time {
  margin-top: 4px;
}

.time-pill {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border-radius: 4px;
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
  white-space: nowrap;
}

.time-pill.tone-green {
  color: var(--spd-p-success-strong);
  background: var(--spd-p-success-bg);
  border: 1px solid var(--spd-p-success-border);
}

.time-pill.tone-blue {
  color: var(--spd-p-info-strong);
  background: var(--spd-p-border);
  border: 1px solid var(--spd-p-info-border);
}

.time-pill.tone-amber {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
  border: 1px solid var(--spd-p-warning-border);
}

.time-pill.tone-gray {
  /* 浅底深字（此前误用近黑底配深灰字，几乎不可见） */
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
}

/* ---------- 状态行 ---------- */
.charge-state-row td {
  padding: 0 !important;
  border-bottom: 0 !important;
}

.charge-state-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  height: 200px;
  padding: 32px 16px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base);
  background: var(--spd-p-row-stripe);
}

.charge-state-cell.is-loading {
  color: var(--spd-p-info-strong);
}

.charge-state-cell.is-error {
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
}

.charge-state-cell.is-empty {
  color: var(--spd-p-text-muted);
}

.charge-state-cell .spin {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

/* ---------- 行详情展开 ---------- */
.charge-detail-row td {
  padding: 0 !important;
  border-bottom: 1px solid var(--spd-p-info-border) !important;
  background: var(--spd-p-info-bg) !important;
}

.charge-detail-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 10px 18px;
  padding: 14px 18px;
}

.charge-detail-item {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.charge-detail-label {
  flex: 0 0 auto;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.charge-detail-value {
  min-width: 0;
  color: var(--spd-text-primary);
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  overflow-wrap: anywhere;
}

.charge-amount-strong {
  color: var(--spd-p-danger-strong) !important;
  font-size: var(--spd-font-size-base) !important;
  font-weight: 700 !important;
}

/* ---------- 响应式 ---------- */
@media (max-width: 1280px) {
  .charge-detail-table {
    min-width: 1600px;
  }
}

@media (max-width: 900px) {
  .charge-detail-page {
    padding: 12px 12px 20px;
  }
  .charge-summary-item {
    min-width: 0;
    flex: 1 1 45%;
  }
}

/* ===== 标准化追加 ===== */
.charge-detail-page :deep(.el-table__body tr) { cursor: pointer; }
.charge-detail-sections { display: grid; gap: 0; }
.charge-detail-section { padding: 16px 18px; background: var(--spd-p-bg-subtle, #f5f7fa); }
.charge-detail-section + .charge-detail-section { border-top: 1px solid var(--spd-p-border, #dcdfe6); }
.charge-detail-section-title { margin: 0 0 12px; color: var(--spd-p-text-heading, #1f2937); font-size: var(--spd-font-size-base); font-weight: 700; }
.charge-detail-modal-grid { display: grid; grid-template-columns: repeat(2, minmax(0,1fr)); gap: 14px 24px; margin: 0; }
.charge-detail-modal-grid div { display: grid; gap: 4px; padding: 10px 12px; border: 1px solid var(--spd-p-border-subtle, #e5e7eb); border-radius: 6px; background: var(--spd-p-bg, #fff); }
.charge-detail-modal-grid dt { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); font-weight: 600; }
.charge-detail-modal-grid dd { margin: 0; overflow-wrap: anywhere; }
.charge-detail-modal-grid dd small { display: block; color: var(--spd-p-text-muted); font-size: var(--spd-font-size-sm); margin-top: 2px; }
.charge-copy-btn { margin-left: 8px; padding: 1px 8px; border: 1px solid var(--spd-p-border); border-radius: 4px; background: var(--spd-p-bg); color: var(--spd-p-info-strong); font-size: var(--spd-font-size-sm); cursor: pointer; }
.charge-copy-btn.is-copied { border-color: var(--spd-p-success-border, #a7d8b7); background: var(--spd-p-success-bg, #e9f7ee); color: var(--spd-p-success-strong, #137333); }
@media (max-width: 700px) { .charge-detail-modal-grid { grid-template-columns: 1fr; } }
</style>
