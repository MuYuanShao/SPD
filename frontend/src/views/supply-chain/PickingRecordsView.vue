<script setup lang="ts">
import DepartmentPolicyDialog from '../../components/supply-chain/DepartmentPolicyDialog.vue'
import { getData, postData, putData } from '../../api/http'
import { onMounted, reactive, ref, watch, computed } from 'vue'
import { Check, Eye } from '@lucide/vue'
import BaseModal from '../../components/common/BaseModal.vue'
import EmptyState from '../../components/common/EmptyState.vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import StatusMessage from '../../components/common/StatusMessage.vue'
import { fetchPickingRecords, signDelivery, verifyDeliveryReturn } from '../../api/operationalClosure'
import { formatStatusText } from '../../utils/chineseDisplay'
import { formatDateTime } from '../../utils/dateTime'
import { useNotify } from '../../composables/useNotify'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'

import {
  Columns3
} from '@lucide/vue'
import { useAuthStore } from '../../stores/auth'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()
const auth = useAuthStore()


const loading = ref(false)
const message = ref('')
const signingNo = ref('')
const canCancelPick = computed(() => auth.supports('pick-cancel') && auth.hasPermission('department-requisition:pick'))
const cancelPickForm = reactive({ open: false, busy: false, deliveryNo: '', scanned: '', quantity: '', reason: '', expected: 0 })
function openCancelPick(row: PickingRecord) {
  if (!canCancelPick.value || row.status !== 'picked' || row.handoffBy || row.handoffRoute || !row.bizNo) return
  Object.assign(cancelPickForm, { open: true, deliveryNo: String(row.bizNo), scanned: '', quantity: '', reason: '', expected: Number(row.quantity) })
}
async function cancelPick() {
  if (!canCancelPick.value || cancelPickForm.busy) return
  const { deliveryNo, scanned, reason, expected } = cancelPickForm
  const quantity = Number(cancelPickForm.quantity)
  if (scanned !== deliveryNo) return notify.error('扫描单号与当前配送单不一致')
  if (!/^\d+$/.test(cancelPickForm.quantity) || !Number.isSafeInteger(quantity) || quantity <= 0 || quantity !== expected)
    return notify.error('核实数量必须为正整数且与整单配送数量一致')
  if (!reason.trim() || reason.length > 200) return notify.error('请填写 200 字以内的取消原因')
  cancelPickForm.busy = true
  try {
    await postData('/operational-closure/picking-cancel', { deliveryNo, scanned, quantity, reason: reason.trim() })
    cancelPickForm.open = false
    notify.success('已取消整单拣货')
    await loadRecords()
  } catch (e) {
    notify.error(e instanceof Error ? e.message : '取消拣货失败，请刷新后重试')
  } finally {
    cancelPickForm.busy = false
  }
}
const returnForm = reactive({ open: false, no: '', code: '', quantity: 1, busy: false })
async function verifyPhysicalReturn() {
  if (returnForm.busy || !returnForm.code.trim() || !Number.isSafeInteger(returnForm.quantity) || returnForm.quantity < 1) return
  returnForm.busy = true
  try {
    await verifyDeliveryReturn(returnForm.no, returnForm.code.trim(), returnForm.quantity)
    returnForm.open = false
    await loadRecords()
    notify.success('返仓实物已核验')
  } catch (e) {
    notify.error(e instanceof Error ? e.message : '返仓核验失败')
  } finally {
    returnForm.busy = false
  }
}
const showMoreFilters = ref(false)
type PickingRecord = Record<string, unknown> & { labelCodes: string[] }

const rows = ref<PickingRecord[]>([])
const labelDetailOpen = ref(false)
const labelDetail = ref<PickingRecord>()
const signDialogOpen = ref(false)
const signRow = ref<PickingRecord>()
const signQuantity = ref(1)
const signLabelNos = ref<string[]>([])
const signUniqueCodes = ref<string[]>([])
const signSubmitting = ref(false)
const page = ref(1)
const size = ref(20)
const total = ref(0)

const query = reactive({
  deliveryNo: '',
  requisitionNo: '',
  deptName: '',
  warehouseName: '',
  productKeyword: '',
  labelNo: '',
  status: '',
  dateType: 'picking',
  dateFrom: '',
  dateTo: ''
})

function normalizedParams() {
  return Object.fromEntries(
    Object.entries(query)
      .map(([key, value]) => [key, value.trim()])
      .filter(([, value]) => value)
  ) as Record<string, string>
}

async function loadRecords() {
  if (query.dateFrom && query.dateTo && query.dateFrom > query.dateTo) {
    notify.warning('开始日期不能晚于结束日期')
    return
  }
  loading.value = true
  message.value = ''
  notify.success('')
  try {
    const result = await fetchPickingRecords({
      ...normalizedParams(),
      page: String(page.value),
      size: String(size.value)
    })
    rows.value = result.rows.map(row => ({
      ...row,
      labelCodes: Array.isArray(row.labelCodes)
        ? row.labelCodes.filter((code): code is string => typeof code === 'string' && Boolean(code))
        : typeof row.labelNos === 'string' ? row.labelNos.split(',').map(code => code.trim()).filter(Boolean) : []
    }))
    total.value = result.total
  } catch (error) {
    rows.value = []
    total.value = 0
    message.value = error instanceof Error ? error.message : '拣配记录加载失败'
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  void loadRecords()
}

function reset() {
  Object.assign(query, {
    deliveryNo: '',
    requisitionNo: '',
    deptName: '',
    warehouseName: '',
    productKeyword: '',
    labelNo: '',
    status: '',
    dateType: 'picking',
    dateFrom: '',
    dateTo: ''
  })
  page.value = 1
  void loadRecords()
}

function changePage(nextPage: number) {
  page.value = nextPage
  void loadRecords()
}

function changeSize(nextSize: number) {
  size.value = nextSize
  page.value = 1
  void loadRecords()
}

function quantityText(value: unknown) {
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed.toLocaleString('zh-CN') : '-'
}

function showLabelDetail(row: PickingRecord) {
  labelDetail.value = row
  labelDetailOpen.value = true
}

interface Handoff { mode: string; sender?: number; proxyName?: string; grantUntil?: string; route?: string; box?: string; canConfigure?: boolean }
const handoff = ref<Handoff>({ mode: 'single' })
const initialForm = () => ({ route: '', box: '', boxCode: '', username: '', reason: '', signature: '', refusalReason: '', refusalAction: '', mode: 'single' })
const transfer = reactive(initialForm())
const pathFor = (no: string) => '/operational-closure/deliveries/' + encodeURIComponent(no) + '/handoff'
async function updateHandoff(action: string) {
  signSubmitting.value = true
  try {
    handoff.value = await putData<Handoff>(pathFor(String(signRow.value?.bizNo)), { ...transfer, action })
    notify.success('交接信息已更新')
  } catch (e) { notify.error(e instanceof Error ? e.message : '交接操作失败') }
  finally { signSubmitting.value = false }
}
async function confirmReceipt(row: PickingRecord) {
  const deliveryNo = String(row.bizNo || '')
  if (!deliveryNo || row.status !== 'picked' || signingNo.value || !auth.canWrite('picking-delivery')) return
  try {
    handoff.value = auth.supports('delivery-handoff') ? await getData<Handoff>(pathFor(deliveryNo)) : { mode: 'single' }
    Object.assign(transfer, initialForm(), { mode: handoff.value.mode })
  } catch (e) { notify.error(e instanceof Error ? e.message : '交接资料读取失败'); return }
  signRow.value = row
  signQuantity.value = Number(row.quantity || 1)
  signLabelNos.value = [...(row.labelCodes || [])]
  signUniqueCodes.value = [...((row.uniqueCodes as string[] | undefined) || [])]
  signDialogOpen.value = true
}

async function submitSign() {
  const row = signRow.value
  if (!row) return
  const deliveryNo = String(row.bizNo || '')
  if (!deliveryNo) return
  const type = String(row.deliveryType || '')
  const payload: Record<string, unknown> = { operationId: 'delivery:' + deliveryNo }
  if (handoff.value.box) payload.boxCode = transfer.boxCode
  if (handoff.value.mode === 'electronic') payload.signature = transfer.signature
  if (transfer.refusalAction) {
    Object.assign(payload, { signMode: 'refuse', refusalAction: transfer.refusalAction, refusalReason: transfer.refusalReason })
  } else if (type === 'loose') {
    const quantity = Number(signQuantity.value)
    if (!Number.isInteger(quantity) || quantity <= 0 || quantity > Number(row.quantity || 0)) {
      notify.error('签收数量必须为正整数，且不能超过配送数量')
      return
    }
    payload.signedQuantity = quantity
  } else if (type === 'package') {
    if (signLabelNos.value.length === 0) {
      notify.error('请至少选择一个签收的定数包标签')
      return
    }
    payload.labelNos = signLabelNos.value
  } else if (type === 'unique_code') {
    if (signUniqueCodes.value.length === 0) {
      notify.error('请至少选择一个签收的高值唯一码')
      return
    }
    payload.uniqueCodes = signUniqueCodes.value
  }
  if (signingNo.value) return
  signingNo.value = deliveryNo
  signSubmitting.value = true
  try {
    const result = await signDelivery(deliveryNo, payload)
    signDialogOpen.value = false
    await loadRecords()
    notify.success(transfer.refusalAction ? '已拒收，请返仓核验实物' : `配送已签收 ${result.deliveryNo}，数量 ${result.signedQuantity}`)
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '配送签收失败，请重试')
  } finally {
    signingNo.value = ''
    signSubmitting.value = false
  }
}

onMounted(loadRecords)

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   ---------------------------------------------------------------------
   与其它统一列表页共用同一套列宽机制（useListColumns）：
     - fitMode 'hybrid'：按权重把容器宽度分配给所有列，表格 100% 铺满内容区；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const PICKINGRECORDS_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'deliveryNo', label: '配送单号', width: 190, visible: true, weight: 5, minWidth: 140, maxWidth: 280 },
  { key: 'requisitionNo', label: '申领单号', width: 190, visible: true, weight: 5, minWidth: 140, maxWidth: 280 },
  { key: 'requisitionType', label: '申领类型', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'requisitionCreateTime', label: '申领单创建时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'deptName', label: '科室', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'warehouseName', label: '出库库房', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'product', label: '商品信息', width: 200, visible: true, flexible: true, idealWidth: 250, weight: 6, minWidth: 140, maxWidth: 340 },
  { key: 'quantity', label: '数量', width: 100, visible: true, weight: 2, minWidth: 90, maxWidth: 150 },
  { key: 'packageCode', label: '定数包码', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'pickingTime', label: '配送单拣配时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'partialPickingTime', label: '部分拣配完成时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'pickingFinishTime', label: '拣配完成时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'signTime', label: '签收时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'actions', label: '操作', width: 170, visible: true, fill: true, minWidth: 140, maxWidth: 300 }
]

const pickingRecordsCols = useListColumns({
  storageKey: 'spd-picking-records-cols-v1',
  defaults: PICKINGRECORDS_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const pickingRecordsTableRef = pickingRecordsCols.tableRef
const fillHeightPickingRecords = useFillHeightTable({ tableRef: pickingRecordsTableRef })
const isPickingRecordsColVisible = (key: string) => pickingRecordsCols.isColumnVisible(key)
const pickingRecordsColBinding = (key: string) => pickingRecordsCols.columnBinding(key)

/**
 * 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。
 * 必须在 setup 顶层展平成 computed —— 模板不会自动解包普通对象里的 computed。
 */
const pickingRecordsActionFix = useActionColumnFix()
const pickingRecordsActionFixed = computed(() => pickingRecordsActionFix.actionFixedBinding.value)

watch(
  [pickingRecordsTableRef],
  () => {
    pickingRecordsActionFix.observe(pickingRecordsTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const pickingRecordsColSettingsAnchorRef = ref<HTMLElement | null>(null)
const pickingRecordsColSettingsPopRef = ref<HTMLElement | null>(null)
const pickingRecordsColSettingsPop = useColSettingsPopover({
  open: pickingRecordsCols.settingsOpen,
  anchorRef: pickingRecordsColSettingsAnchorRef,
  popRef: pickingRecordsColSettingsPopRef
})

</script>

<template>
  <section class="picking-record-page spd-unified-list">
    <MdPageHeader
      crumb="供应链业务"
      title="拣配记录"
      :loading="loading"
      @refresh="loadRecords"
    />

    <StatusMessage :message="message" tone="error" />

    <section class="record-workspace" aria-label="拣配记录查询与列表">
      <SpdFilterBar class="record-query-grid" role="search" collapsible :expanded="showMoreFilters" :loading="loading" @submit="search" @reset="reset" @toggle="(v: boolean) => { showMoreFilters = v }">
        <label><span>配送单号</span><input v-model.trim="query.deliveryNo" class="md-input" placeholder="请输入配送单号" /></label>
        <label><span>申领单号</span><input v-model.trim="query.requisitionNo" class="md-input" placeholder="请输入申领单号" /></label>
        <label><span>科室</span><input v-model.trim="query.deptName" class="md-input" placeholder="请输入科室名称" /></label>
        <label>
          <span>状态</span>
          <el-select v-model="query.status" popper-class="spd-select-popper" placeholder="全部状态">
            <el-option label="全部状态" value="" />
            <el-option label="待签收" value="picked" />
            <el-option label="已签收" value="signed" />
            <el-option label="拒收" value="refused" />
            <el-option label="已释放（含拒收补送）" value="released" />
          </el-select>
        </label>
        <label><span>开始日期</span><el-date-picker v-model="query.dateFrom" class="md-input" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择开始日期" clearable :disabled-date="(d: Date) => query.dateTo ? d.getTime() > new Date(query.dateTo).getTime() : false" popper-class="spd-select-popper" /></label>
        <label><span>结束日期</span><el-date-picker v-model="query.dateTo" class="md-input" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" placeholder="请选择结束日期" clearable :disabled-date="(d: Date) => query.dateFrom ? d.getTime() < new Date(query.dateFrom).getTime() : false" popper-class="spd-select-popper" /></label>
        <template v-if="showMoreFilters">
          <label><span>库房</span><input v-model.trim="query.warehouseName" class="md-input" placeholder="请输入库房名称" /></label>
          <label><span>商品</span><input v-model.trim="query.productKeyword" class="md-input" placeholder="商品编码 / 名称" /></label>
          <label><span>定数包码</span><input v-model.trim="query.labelNo" class="md-input" placeholder="请输入定数包码" /></label>
          <label>
            <span>时间口径</span>
            <el-select v-model="query.dateType" popper-class="spd-select-popper" placeholder="请选择时间口径">
              <el-option label="配送单拣配时间" value="picking" />
              <el-option label="申领单审批通过时间" value="approval" />
            </el-select>
          </label>
        </template>
      </SpdFilterBar>

      <MdDataTableCard>
        <template #toolbar>
        <DepartmentPolicyDialog picking />
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="neutral" variant="ghost" ref="pickingRecordsColSettingsAnchorRef"
           
           
            @click="pickingRecordsCols.settingsOpen.value = !pickingRecordsCols.settingsOpen.value">
          <template #icon><Columns3 :size="16" /></template>
        </SpdButton>
          <SpdColumnSettings
v-if="pickingRecordsCols.settingsOpen.value"
ref="pickingRecordsColSettingsPopRef"
:class="{ 'is-align-right': pickingRecordsColSettingsPop.align.value === 'right', 'is-align-up': pickingRecordsColSettingsPop.vertical.value === 'up' }"
:style="pickingRecordsColSettingsPop.popStyle.value"
:columns="pickingRecordsCols.columns.value"
:visible-column-count="pickingRecordsCols.visibleColumnCount.value"
@toggle="pickingRecordsCols.setColumnVisible"
@move="pickingRecordsCols.moveColumn"
@reset="pickingRecordsCols.resetColumns()"
@confirm="pickingRecordsCols.settingsOpen.value = false"
          />
        </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="pickingRecordsTableRef"
            v-loading="loading"
            :data="rows"
            row-key="deliveryNo"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightPickingRecords.maxHeight"
            style="width: 100%"
            :empty-text="'暂无拣配记录'"
            @header-dragend="(width: number, oldWidth: number, column: any) => pickingRecordsCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="deliveryNo"
              v-if="isPickingRecordsColVisible('deliveryNo')"
              label="配送单号"
              v-bind="pickingRecordsColBinding('deliveryNo')"
            >
              <template #header>
                <span class="ulc-th-text">配送单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.bizNo || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="requisitionNo"
              v-if="isPickingRecordsColVisible('requisitionNo')"
              label="申领单号"
              v-bind="pickingRecordsColBinding('requisitionNo')"
            >
              <template #header>
                <span class="ulc-th-text">申领单号</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.sourceNo || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="requisitionType"
              v-if="isPickingRecordsColVisible('requisitionType')"
              label="申领类型"
              v-bind="pickingRecordsColBinding('requisitionType')"
            >
              <template #header>
                <span class="ulc-th-text">申领类型</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.requisitionTypeLabel || row.requisitionType || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="requisitionCreateTime"
              v-if="isPickingRecordsColVisible('requisitionCreateTime')"
              label="申领单创建时间"
              v-bind="pickingRecordsColBinding('requisitionCreateTime')"
            >
              <template #header>
                <span class="ulc-th-text">申领单创建时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatDateTime(row.requisitionCreatedAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="deptName"
              v-if="isPickingRecordsColVisible('deptName')"
              label="科室"
              v-bind="pickingRecordsColBinding('deptName')"
            >
              <template #header>
                <span class="ulc-th-text">科室</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.deptName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="warehouseName"
              v-if="isPickingRecordsColVisible('warehouseName')"
              label="出库库房"
              v-bind="pickingRecordsColBinding('warehouseName')"
            >
              <template #header>
                <span class="ulc-th-text">出库库房</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.warehouseName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="product"
              v-if="isPickingRecordsColVisible('product')"
              label="商品信息"
              v-bind="pickingRecordsColBinding('product')"
            >
              <template #header>
                <span class="ulc-th-text">商品信息</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-cell-stack picking-product-cell">
                  <strong>{{ row.productName || '-' }}</strong>
                  <small>{{ row.productCode || '-' }}</small>
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="quantity"
              v-if="isPickingRecordsColVisible('quantity')"
              label="数量"
              v-bind="pickingRecordsColBinding('quantity')"
              align="right"
            >
              <template #header>
                <span class="ulc-th-text">数量</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ quantityText(row.quantity) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="packageCode"
              v-if="isPickingRecordsColVisible('packageCode')"
              label="定数包码"
              v-bind="pickingRecordsColBinding('packageCode')"
            >
              <template #header>
                <span class="ulc-th-text">定数包码</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text"><SpdButton tone="info" size="small" v-if="row.labelCodes.length" @click="showLabelDetail(row)">
          <template #icon><Eye :size="14" /></template>查看详情（{{ row.labelCodes.length }}）
        </SpdButton>
                <span v-else>-</span></span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isPickingRecordsColVisible('status')"
              label="状态"
              v-bind="pickingRecordsColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <SpdStatusChip
                  :tone="row.status === 'signed' ? 'success' : 'warning'"
                  :label="row.refusalAction ? (row.verifiedAt ? (row.refusalAction === 'close' ? '拒收关闭' : '已退待补送') : '拒收待返仓') : row.status === 'released' ? '已释放' : formatStatusText(row.status)"
                />
                <div v-if="row.refusalReason">{{ row.refusalReason }}</div>
                <div v-if="row.actualSigner">经办人 #{{ row.actualSigner }}</div>
                <div v-if="row.handoffRoute">{{ row.handoffRoute }} / {{ row.handoffBox }}</div>
              </template>
            </el-table-column>
            <el-table-column
              column-key="pickingTime"
              v-if="isPickingRecordsColVisible('pickingTime')"
              label="配送单拣配时间"
              v-bind="pickingRecordsColBinding('pickingTime')"
            >
              <template #header>
                <span class="ulc-th-text">配送单拣配时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="partialPickingTime"
              v-if="isPickingRecordsColVisible('partialPickingTime')"
              label="部分拣配完成时间"
              v-bind="pickingRecordsColBinding('partialPickingTime')"
            >
              <template #header>
                <span class="ulc-th-text">部分拣配完成时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatDateTime(row.partialPickingCompletedAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="pickingFinishTime"
              v-if="isPickingRecordsColVisible('pickingFinishTime')"
              label="拣配完成时间"
              v-bind="pickingRecordsColBinding('pickingFinishTime')"
            >
              <template #header>
                <span class="ulc-th-text">拣配完成时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ formatDateTime(row.pickingCompletedAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="signTime"
              v-if="isPickingRecordsColVisible('signTime')"
              label="签收时间"
              v-bind="pickingRecordsColBinding('signTime')"
            >
              <template #header>
                <span class="ulc-th-text">签收时间</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.finishTime || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isPickingRecordsColVisible('actions')"
              label="操作"
              v-bind="pickingRecordsColBinding('actions')"
              :fixed="pickingRecordsActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
              <div class="ulc-actions" style="flex-wrap: wrap">
                <SpdButton v-if="canCancelPick && row.status === 'picked' && !row.handoffBy && !row.handoffRoute"
                  label="取消拣货" tone="neutral" :disabled="loading || Boolean(signingNo) || cancelPickForm.busy"
                  @click="openCancelPick(row)" />
                <SpdButton v-if="Number(row.returnPending) && auth.canWrite('picking-delivery')"
                  label="返仓核验" tone="neutral" :disabled="returnForm.busy"
                  @click="Object.assign(returnForm, { open: true, no: row.bizNo, code: '', quantity: 1 })" />
                <SpdButton v-if="row.status === 'picked' && auth.canWrite('picking-delivery')"
                  :label="signingNo === row.bizNo ? '签收中…' : '确认签收'" tone="success"
                  :disabled="loading || Boolean(signingNo)" @click="confirmReceipt(row)" />
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无拣配记录" />
            </template>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="page"
            :total-pages="Math.max(1, Math.ceil(total / Math.max(size, 1)))"
            :total="total"
            :size="size"
            :loading="loading"
            @update:page="changePage"
            @update:size="changeSize"
          />
        </template>
      </MdDataTableCard>
    </section>

    <BaseModal :open="cancelPickForm.open" title="取消整单拣货" width="480px"
      :loading="cancelPickForm.busy" :close-on-overlay="false" @close="!cancelPickForm.busy && (cancelPickForm.open = false)">
      <p class="label-detail-summary">配送单 {{ cancelPickForm.deliveryNo }} · 请核对全部实物仍在来源库，取消后将释放整单占用。</p>
      <label class="sign-field">扫描配送单号<el-input v-model.trim="cancelPickForm.scanned" :disabled="cancelPickForm.busy" @keydown.enter.prevent /></label>
      <label class="sign-field">核实件数（整包填包内件数）<el-input v-model.trim="cancelPickForm.quantity" inputmode="numeric" placeholder="手动输入实际清点数量" :disabled="cancelPickForm.busy" /></label>
      <label class="sign-field">取消原因（必填）<el-input v-model="cancelPickForm.reason" type="textarea" maxlength="200" show-word-limit :rows="3" :disabled="cancelPickForm.busy" /></label>
      <template #footer>
        <SpdButton label="返回" tone="neutral" :disabled="cancelPickForm.busy" @click="cancelPickForm.open = false" />
        <SpdButton label="确认取消拣货" tone="primary" :loading="cancelPickForm.busy"
          :disabled="!cancelPickForm.scanned || !cancelPickForm.quantity || !cancelPickForm.reason.trim()" @click="cancelPick" />
      </template>
    </BaseModal>
    <BaseModal :open="returnForm.open" title="返仓实物核验" width="480px"
      :loading="returnForm.busy" :close-on-overlay="false" @close="!returnForm.busy && (returnForm.open = false)">
      <p class="label-detail-summary">配送单 {{ returnForm.no }} · 仅在实物已回到来源库后核验。</p>
      <label class="sign-field">系统批号、标签号或唯一码<el-input v-model.trim="returnForm.code" :disabled="returnForm.busy" /></label>
      <label class="sign-field">实收件数（整包填包内件数）<el-input-number v-model="returnForm.quantity" :disabled="returnForm.busy" :min="1" :step="1" step-strictly /></label>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="returnForm.busy" @click="returnForm.open = false" />
        <SpdButton label="核验并恢复可用" tone="primary" :loading="returnForm.busy" :disabled="!returnForm.code" @click="verifyPhysicalReturn" />
      </template>
    </BaseModal>
    <BaseModal :open="signDialogOpen" title="确认签收" width="560px"
      :loading="signSubmitting" :close-on-overlay="false" @close="!signSubmitting && (signDialogOpen = false)">
      <template v-if="signRow">
        <p class="label-detail-summary">配送单 {{ signRow.bizNo }} · {{ signRow.productName || '' }} · 配送数量 {{ signRow.quantity }}</p>
        <p v-if="auth.supports('delivery-handoff')">当前模式 {{ handoff.mode === 'dual' ? '双人交接' : handoff.mode === 'electronic' ? '电子签名' : '单方签收' }}</p>
        <details v-if="auth.supports('delivery-handoff')">
          <summary>路线、装箱及授权代签</summary>
          <el-space wrap v-if="handoff.canConfigure && auth.canWrite('system-config')">
            <el-select v-model="transfer.mode" style="width:150px">
              <el-option label="单方签收" value="single" /><el-option label="双人交接" value="dual" /><el-option label="电子签名" value="electronic" />
            </el-select>
            <el-button @click="updateHandoff('policy')">保存收货库签收模式</el-button>
          </el-space>
          <div v-if="!handoff.sender">
            <el-input v-model="transfer.route" placeholder="配送路线" /><el-input v-model="transfer.box" placeholder="配送箱码" />
            <el-button @click="updateHandoff('send')">登记交接</el-button>
          </div>
          <el-input v-model="transfer.username" placeholder="代签人账号" /><el-input v-model="transfer.reason" placeholder="代签原因" />
          <el-button @click="updateHandoff('grant')">授权本单代签 24 小时</el-button>
          <el-button v-if="handoff.proxyName" @click="updateHandoff('revoke')">撤销授权</el-button>
        </details>
        <p v-if="handoff.proxyName">授权 {{ handoff.proxyName }} 至 {{ handoff.grantUntil }}</p>
        <p v-if="handoff.sender">配送路线 {{ handoff.route }}，交接人 #{{ handoff.sender }}</p>
        <el-input v-if="handoff.box" v-model="transfer.boxCode" placeholder="请扫描配送箱码" />
        <el-input v-if="handoff.mode === 'electronic'" v-model="transfer.signature" placeholder="电子签名，请输入当前登录账号" />
        <el-select v-if="auth.supports('delivery-handoff')" v-model="transfer.refusalAction" placeholder="正常签收">
          <el-option label="正常签收" value="" /><el-option label="整单拒收，核验后补送" value="resend" /><el-option label="整单拒收，核验后关闭" value="close" />
        </el-select>
        <el-input v-if="transfer.refusalAction" v-model="transfer.refusalReason" placeholder="填写拒收原因" />
        <label v-else-if="signRow.deliveryType === 'loose'" class="sign-field">
          <span>本次签收数量</span>
          <input class="md-input" v-model.number="signQuantity" type="number" min="1" step="1" />
        </label>
        <div v-else-if="signRow.deliveryType === 'package'" class="sign-options">
          <p>选择本次签收的定数包标签：</p>
          <label v-for="code in signRow.labelCodes" :key="code" class="sign-check">
            <input v-model="signLabelNos" type="checkbox" :value="code" /> <code>{{ code }}</code>
          </label>
        </div>
        <div v-else-if="signRow.deliveryType === 'unique_code'" class="sign-options">
          <p>选择本次签收的高值唯一码：</p>
          <label v-for="code in (signRow.uniqueCodes as string[] | undefined) || []" :key="code" class="sign-check">
            <input v-model="signUniqueCodes" type="checkbox" :value="code" /> <code>{{ code }}</code>
          </label>
        </div>
      </template>
      <template #footer>
        <div class="sign-footer">
          <SpdButton label="取消" tone="neutral" :disabled="signSubmitting" @click="signDialogOpen = false"></SpdButton>
          <SpdButton :label="transfer.refusalAction ? '确认拒收' : '确认签收'" tone="primary" :disabled="signSubmitting" @click="submitSign"></SpdButton>
        </div>
      </template>
    </BaseModal>

    <BaseModal :open="labelDetailOpen" title="定数包码详情" width="560px" @close="labelDetailOpen = false">
      <template #body>
        <template v-if="labelDetail">
          <p class="label-detail-summary">配送单号 {{ labelDetail.bizNo || '-' }} · 共 {{ labelDetail.labelCodes.length }} 个</p>
          <div class="label-detail-scroll" role="region" aria-label="完整定数包码列表" tabindex="0">
            <ol class="label-detail-list">
              <li v-for="code in labelDetail.labelCodes" :key="code"><code>{{ code }}</code></li>
            </ol>
          </div>
        </template>
      </template>
      <template #footer><SpdButton label="关闭" tone="neutral" @click="labelDetailOpen = false"></SpdButton></template>
    </BaseModal>
  </section>
</template>

<style scoped>
.sign-field { display: grid; gap: 6px; margin: 12px 0; }
.sign-field input { width: 160px; height: 34px; padding: 0 8px; border: 1px solid var(--el-border-color); border-radius: 4px; }
.sign-options { display: grid; gap: 8px; max-height: 320px; overflow: auto; }
.sign-options p { margin: 0 0 4px; color: var(--el-text-color-regular); }
.sign-check { display: flex; align-items: center; gap: 8px; }
.sign-footer { display: flex; justify-content: flex-end; gap: 8px; }
.record-table-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  color: var(--md-primary, var(--primary));
}

/* =====================================================================
   拣配记录 picking-record-page
   ---------------------------------------------------------------------
   视觉沿用采购管理 / 收货验收 / 库存管理的 md-* 设计语言：
     1. 页头用 MdPageHeader（渐变底 + 白色标题）
     2. 查询区与表格合并为单张工作区卡片，避免两层卡片割裂
     3. 表格 md 密度：表头 12px、表体 13px、sticky 表头
   ===================================================================== */

/* ---------- 数字列：居中 + 等宽数字 ----------
   与统一列表标准一致：金额 / 数量类单元格与普通列一样**居中**，
   数字使用等宽字体便于纵向比对。
   具体样式统一由 styles/list/unified-list.css 的 .ulc-number 提供，
   这里不再重复定义，避免各页面出现不同的对齐口径。 */

/* ---------- 商品信息列：名称 + 编码（两行堆叠，整体超宽才换行） ---------- */
.picking-product-cell {
  gap: 2px;
}

.picking-product-cell strong {
  font-weight: 600;
  line-height: 1.35;
}

.picking-product-cell small {
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm, 13px);
  font-weight: 400;
}

.picking-record-page {
  background: var(--spd-p-bg, #fff) !important;
  background-image: none !important;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  min-width: 0;
  max-width: none;
  padding: 16px 20px 24px;
  container-type: inline-size;
}

.picking-record-page > .md-header {
  border-radius: var(--spd-radius-md, 10px);
}

/* ---------- 工作区：查询 + 列表 ----------
   【标准化 / T2 · 单边框】
   原先 .record-workspace 自己画了一圈 1px 边框 + 阴影 + 白底，
   里面又挂着 .md-table-card（自带 1px 边框）与 SpdFilterBar（自带 1px 边框），
   形成「框中框」的多层嵌套。

   收敛后的边框层级只有两圈，且互不嵌套：
     1) SpdFilterBar —— 筛选卡片，1px 边框（保留）
     2) .md-table-card —— 列表卡片，1px 边框（保留）
   .record-workspace 退化为**纯布局容器**（只负责纵向排列与间距），
   不再有自己的边框 / 阴影 / 背景。 */
.record-workspace {
  box-sizing: border-box;
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 14px;
  min-height: 420px;
  padding: 0;
  background: transparent;
  border: 0;
  border-radius: 0;
  box-shadow: none;
}

/* 筛选框单边框：外层工作区不描边，只留 SpdFilterBar 自身一圈；
   el-select 根节点不描边，只由内部 wrapper 承担一圈内边框。 */
.picking-record-page .record-workspace > .spd-filter-bar {
  border: 1px solid var(--spd-p-border, var(--md-border, #d5e0e5)) !important;
  border-radius: 8px !important;
  background: var(--spd-p-bg, #fff) !important;
  box-shadow: none !important;
}
.picking-record-page .spd-filter-bar .el-select {
  border: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
}

/* 表格宿主不再自己画外边框 —— 列表卡片（.md-table-card）已提供唯一边框，
   避免出现「卡片边框 + 表格边框」的紧邻双线。 */
.record-workspace .md-table-wrap > .ulc-table-wrap {
  border: 0;
  border-radius: 0;
  box-shadow: none;
}

/* ---------- 查询区 ----------
   筛选区已统一改用 SpdFilterBar 组件，
   栅格列数 / 换行规则 / 控件高度 / 操作区位置全部由
   styles/components/spd-filter-bar.css 的「标准规则」统一控制，
   本页不再覆写列数与间距（避免各页各写一套换行规则）。 */

/* ---------- 表格：md 密度 + sticky ---------- */
.record-table-viewport {
  flex: 1;
  min-height: 240px;
  overflow: auto;
  border: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
}

.record-table {
  width: 100%;
  min-width: 1280px;
  border-collapse: separate;
  border-spacing: 0;
}

.record-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  height: 36px;
  padding: 9px 12px !important;
  background: var(--md-bg-subtle, var(--spd-p-bg-subtle)) !important;
  color: var(--md-text-secondary, var(--spd-text-secondary)) !important;
  font-size: var(--spd-font-size-table-head) !important;
  font-weight: 600 !important;
  white-space: nowrap;
  border-bottom: 1px solid var(--md-border, var(--spd-border-subtle)) !important;
}

.record-table tbody td {
  height: 40px;
  padding: 9px 12px !important;
  color: var(--md-text, var(--spd-text-primary)) !important;
  font-size: var(--spd-font-size-base) !important;
  vertical-align: middle;
  background: var(--md-bg-card, var(--spd-p-bg)) !important;
  border-bottom: 1px solid var(--md-border-subtle, var(--spd-border-subtle)) !important;
}

.record-table tbody tr:nth-child(even) td {
  background: color-mix(in srgb, var(--md-bg-subtle, var(--spd-p-bg-subtle)) 46%, var(--spd-p-bg)) !important;
}

.record-table tbody tr:hover td {
  background: color-mix(in srgb, var(--md-primary, var(--primary)) 6%, var(--spd-p-bg)) !important;
}

.record-table td strong,
.record-table td small {
  display: block;
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.record-table td small {
  margin-top: 3px;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
}

.record-table .primary-cell {
  color: var(--md-primary, var(--primary));
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.record-table .numeric-cell {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.label-detail-summary {
  margin: 0 0 10px;
  color: var(--spd-text-secondary);
}

.label-detail-scroll {
  max-height: min(50vh, 420px);
  overflow: auto;
  border: 1px solid var(--spd-border-subtle);
  border-radius: var(--spd-radius-md, 8px);
}

.label-detail-list {
  margin: 0;
  padding: 6px 12px 6px 40px;
}

.label-detail-list li {
  padding: 6px 0;
  overflow-wrap: anywhere;
}

.record-empty {
  height: 180px !important;
  color: var(--md-text-muted, var(--spd-text-tertiary)) !important;
  text-align: center !important;
}

:deep(.hospital-pagination) {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--md-border-subtle, var(--spd-border-subtle));
}

/* ---------- 响应式 ---------- */
@media (max-width: 760px) {
  .picking-record-page {
    padding: 12px 12px 20px;
  }

  .record-workspace {
    padding: 0;
  }
}
</style>
