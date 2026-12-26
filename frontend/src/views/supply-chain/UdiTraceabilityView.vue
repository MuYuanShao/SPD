<script setup lang="ts">
import { computed, onActivated, onMounted, reactive, ref, watch } from 'vue'
import { ElRadioButton, ElRadioGroup } from 'element-plus/es/components/radio/index.mjs'
import 'element-plus/theme-chalk/el-radio-group.css'
import 'element-plus/theme-chalk/el-radio-button.css'
import {
  AlertTriangle,
  ArrowRight,
  Boxes,
  Building2,
  Calendar,
  CheckCircle2,
  ClipboardList,
  Columns3,
  Download,
  FileSearch,
  History,
  Package,
  PackageCheck,
  ShieldCheck,
  Tag,
  Truck,
  User,
  Warehouse
} from '@lucide/vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import EmptyState from '../../components/common/EmptyState.vue'
import type { SpdStatusChipTone } from '../../components/common/SpdStatusChip.vue'
import {
  consumeQuotaPackageByCode,
  fetchUdiTraceDetail,
  fetchUdiTraceOptions,
  fetchUdiTraceRecords,
  signQuotaPackageByCode,
  type UdiTraceDetail,
  type UdiTraceEvent,
  type UdiTraceOption,
  type UdiTraceRecord,
  type UdiTraceSummary
} from '../../api/udiTraceability'
import { formatRemarkText, formatStatusText } from '../../utils/chineseDisplay'
import { registerChildren, requestCorrection, pendingCorrections, reviewCorrection, type UnitCorrection } from '../../api/udiTraceability'
import { useAuthStore } from '../../stores/auth'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import MdEmptyState from '../../components/master-data/MdEmptyState.vue'
import BaseModal from '../../components/common/BaseModal.vue'
const auth = useAuthStore()

import { useNotify } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const notify = useNotify()


const loading = ref(false)
const detailLoading = ref(false)
const message = ref('')
const messageTone = ref<'info' | 'success' | 'warning' | 'error'>('info')
const records = ref<UdiTraceRecord[]>([])
const selected = ref<UdiTraceDetail | null>(null)
const statusOptions = ref<UdiTraceOption[]>([])
const traceScopeOptions = ref<UdiTraceOption[]>([])
const eventTypeOptions = ref<UdiTraceOption[]>([])
const summary = ref<UdiTraceSummary>({
  totalCodes: 0,
  highValueCodes: 0,
  quotaPackageCodes: 0,
  exceptionCodes: 0,
  inStockCodes: 0,
  consumedCodes: 0
})
const page = ref(1)
const size = ref(20)
const total = ref(0)
const query = reactive({
  keyword: '',
  traceScope: '',
  status: '',
  eventType: ''
})
const packageActionLoading = ref(false)
const detailOpen = ref(false)
const quotaOpen = ref(false)
const quotaMode = ref<'sign' | 'consume'>('sign')
const showMoreFilters = ref(false)
const quotaCodeInputRef = ref<HTMLInputElement | null>(null)
const packageAction = reactive({
  boxCode: '',
  signature: '',
  code: '',
  deptName: ''
})

const statusText: Record<string, string> = {
  in_stock: '在库',
  putaway: '已上架',
  requisitioned: '已申领',
  delivery_picked: '已拣配',
  patient_bound: '已绑定患者',
  bound_deducted: '已绑定扣库',
  bound_settled: '已绑定结算',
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
  bound_deducted: 'warning',
  bound_settled: 'success',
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
  bound_deducted: User,
  bound_settled: User,
  signed: CheckCircle2,
  consumed: PackageCheck,
  settled: CheckCircle2,
  isolated: AlertTriangle
}

const scopeText: Record<string, string> = {
  high_value: '高值耗材',
  low_value_quota_pack: '低值定数包',
  low_value_unit: '低值单件'
}

const eventText = computed(() =>
  eventTypeOptions.value.reduce<Record<string, string>>((acc, item) => {
    acc[item.value] = item.label
    return acc
  }, {})
)

const activeRecord = computed(() => selected.value?.record)
const timeline = computed(() => selected.value?.timeline ?? [])

const isHighValue = computed(() => activeRecord.value?.traceScope === 'high_value')

function labelStatus(value?: string) {
  if (!value) return '-'
  return statusText[value] ?? formatStatusText(value)
}

function pushMessage(text: string, tone: 'info' | 'success' | 'warning' | 'error' = 'info') {
  if (!text) return
  // 业务消息统一走顶部 ElMessage 弹层，避免占用布局、不与表单争抢高度，
  // 同时脱离 .main-area / 弹窗遮罩的 stacking context。
  notify.show(tone, text)
  // 兼容历史 inline-message 引用：保留本地状态以便模板或 watch 还能读取。
  message.value = text
  messageTone.value = tone
}

async function loadOptions() {
  const options = await fetchUdiTraceOptions()
  statusOptions.value = options.statuses
  traceScopeOptions.value = options.traceScopes
  eventTypeOptions.value = options.eventTypes
}

let listVersion = 0
async function loadRecords() {
  const version = ++listVersion
  loading.value = true
  try {
    const data = await fetchUdiTraceRecords({
      keyword: query.keyword,
      traceScope: query.traceScope,
      status: query.status,
      eventType: query.eventType,
      page: String(page.value),
      size: String(size.value)
    })
    if (version !== listVersion) return
    records.value = data.rows
    total.value = data.total
    summary.value = {
      ...summary.value,
      ...(data.summary as UdiTraceSummary | undefined)
    }
  } catch (error) {
    if (version === listVersion) pushMessage(error instanceof Error ? error.message : '加载 UDI 追溯数据失败', 'error')
  } finally {
    if (version === listVersion) loading.value = false
  }
}

const unitMode = ref<'register'|'correct'|'review'|''>('')
const unitBusy = ref(false)
const scans = ref('')
const unitReason = ref('')
const applications = ref<UnitCorrection[]>([])
async function showUnit(mode: 'register'|'correct'|'review') {
  if (unitBusy.value) return
  scans.value = unitReason.value = ''
  if (mode === 'review') {
    unitBusy.value = true
    try { applications.value = await pendingCorrections() }
    catch (e) { pushMessage(e instanceof Error ? e.message : '读取失败', 'error'); return }
    finally { unitBusy.value = false }
  }
  unitMode.value = mode
}
async function saveUnits(id?: number, approved = false) {
  const item = activeRecord.value
  if (unitBusy.value || !unitMode.value) return
  unitBusy.value = true
  try {
    if (unitMode.value === 'review' && id) {
      await reviewCorrection(id, approved)
      applications.value = await pendingCorrections()
    } else if (item && unitMode.value === 'register') {
      await registerChildren(item.traceCodeId, scans.value.split(/\r?\n/).map(x => x.trim()).filter(Boolean))
      unitMode.value = ''
      await loadDetail(item.uniqueCode)
    } else if (item && unitMode.value === 'correct') {
      await requestCorrection(item.traceCodeId, scans.value, unitReason.value)
      unitMode.value = ''
      await loadDetail(item.uniqueCode)
    } else return
    pushMessage('处理成功', 'success')
    await loadRecords()
  } catch (e) { pushMessage(e instanceof Error ? e.message : '处理失败，请重新核对', 'error') }
  finally { unitBusy.value = false }
}

let detailVersion = 0
function closeDetail() {
  detailVersion++
  detailOpen.value = false
  selected.value = null
  detailLoading.value = false
}

async function loadDetail(code: string) {
  const version = ++detailVersion
  selected.value = null
  detailLoading.value = true
  try {
    const data = await fetchUdiTraceDetail(code)
    if (version !== detailVersion) return
    if (data?.record?.uniqueCode !== code) throw new Error("追溯详情与所选唯一码不一致")
    selected.value = data
  } catch (error) {
    if (version !== detailVersion) return
    pushMessage(error instanceof Error ? error.message : '追溯详情加载失败', 'error')
  } finally {
    if (version === detailVersion) detailLoading.value = false
  }
}

async function openDetail(code: string) {
  detailOpen.value = true
  await loadDetail(code)
}
function copyText(text: string) {
  if (!text) return
  navigator.clipboard?.writeText(text).then(() => pushMessage('已复制', 'success')).catch(() => pushMessage(text, 'info'))
}
function openQuota(mode: 'sign' | 'consume') {
  if (packageActionLoading.value || !auth.hasPermission('udi-traceability:write')) return
  packageAction.code = ''
  packageAction.boxCode = ''
  packageAction.signature = ''
  quotaMode.value = mode
  quotaOpen.value = true
}
function submitQuotaAction() {
  if (quotaMode.value === 'sign') void signQuotaPackage()
  else void consumeQuotaPackage()
}
function submitSearch() {
  page.value = 1
  loadRecords()
}

function resetSearch() {
  query.keyword = ''
  query.traceScope = ''
  query.status = ''
  query.eventType = ''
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

async function signQuotaPackage() {
  if (!quotaOpen.value || quotaMode.value !== 'sign' || packageActionLoading.value || !auth.hasPermission('udi-traceability:write')) return
  const code = packageAction.code.trim()
  if (!code) {
    pushMessage('请扫描或输入定数包唯一码', 'warning')
    return
  }
  packageActionLoading.value = true
  try {
    const result = await signQuotaPackageByCode(code, packageAction.boxCode, packageAction.signature)
    query.keyword = code
    page.value = 1
    await loadRecords()
    pushMessage(`定数包已签收入库：${result.deliveryNo}`, 'success')
    quotaOpen.value = false
    packageAction.code = ''
  } catch (error) {
    pushMessage(error instanceof Error ? error.message : '定数包签收入库失败', 'error')
  } finally {
    packageActionLoading.value = false
  }
}

async function consumeQuotaPackage() {
  if (!quotaOpen.value || quotaMode.value !== 'consume' || packageActionLoading.value || !auth.hasPermission('udi-traceability:write')) return
  const code = packageAction.code.trim()
  if (!code) {
    pushMessage('请扫描或输入定数包唯一码', 'warning')
    return
  }
  packageActionLoading.value = true
  try {
    const result = await consumeQuotaPackageByCode({ code })
    query.keyword = code
    page.value = 1
    await loadRecords()
    pushMessage(
      `定数包已消耗并进入结算：${result.consumptionNo}，金额 ¥${Number(result.amount).toFixed(2)}`,
      'success'
    )
    quotaOpen.value = false
    packageAction.code = ''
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

onMounted(loadOptions)
onActivated(loadRecords)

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
     - fitMode 默认 'fixed'：每列宽度互相独立，拖拽某一列不影响其它列；
     - 列宽与列显隐持久化到 localStorage；
     - max-height 让表体成为独立滚动区，表头天然固定。
   ===================================================================== */
const UDITRACE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'traceCode', label: '唯一码 / UDI', width: 180, visible: true, weight: 5, minWidth: 140, maxWidth: 280 },
  { key: 'objectType', label: '对象类型', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 190 },
  { key: 'product', label: '商品', width: 190, visible: true, weight: 5, minWidth: 140, maxWidth: 300 },
  { key: 'batchNo', label: '批次', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 240 },
  { key: 'status', label: '状态', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'currentLocation', label: '当前位置', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'lastNode', label: '最近节点', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 230 },
  { key: 'createTime', label: '创建时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'updateTime', label: '修改时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'actions', label: '操作', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 200, fill: true }
]

const udiTraceCols = useListColumns({
  storageKey: 'spd-udi-trace-cols-v1',
  defaults: UDITRACE_COL_DEFAULTS,
  // 混合策略：按权重把内容区宽度铺满给所有列。
  fitMode: 'hybrid',
  reservedWidth: 0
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

    <section class="udi-filter-bar">
      <SpdFilterBar role="search" collapsible :expanded="showMoreFilters" :loading="loading" @submit="submitSearch" @reset="resetSearch" @toggle="(v: boolean) => { showMoreFilters = v }">
        <label>
          <span>追溯关键字</span>
          <input
            v-model.trim="query.keyword"
            type="search"
            placeholder="UDI / 完整旧码 / 唯一码 / 定数包码 / 批号 / 商品"
            @keyup.enter="submitSearch"
          />
        </label>
        <label>
          <span>对象类型</span>
          <el-select v-model="query.traceScope" popper-class="spd-select-popper" placeholder="全部对象" @change="submitSearch">
            <el-option label="全部对象" value="" />
            <el-option v-for="item in traceScopeOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </label>
        <label>
          <span>当前状态</span>
          <el-select v-model="query.status" popper-class="spd-select-popper" placeholder="全部状态" @change="submitSearch">
            <el-option label="全部状态" value="" />
            <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </label>
        <template v-if="showMoreFilters">
          <label>
            <span>事件类型</span>
            <el-select v-model="query.eventType" popper-class="spd-select-popper" placeholder="全部事件" @change="submitSearch">
              <el-option label="全部事件" value="" />
              <el-option v-for="item in eventTypeOptions" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </label>
        </template>
      </SpdFilterBar>
    </section>

    <!-- ============ 追溯详情弹窗：时间线 + 单件详情 ============ -->
    <BaseModal :open="detailOpen" title="追溯详情" :subtitle="activeRecord ? activeRecord.uniqueCode : ''" width="1080px" body-flex @close="closeDetail">
      <template #body>
        <div v-if="activeRecord" class="udi-detail-modal-head">
          <span class="scope-pill" :class="isHighValue ? 'is-hv' : 'is-quota'">{{ scopeText[activeRecord.traceScope] || '追溯对象' }}</span>
          <strong>{{ activeRecord.productName }}</strong>
          <span>{{ activeRecord.productCode }}</span>
          <SpdStatusChip :tone="statusTone[activeRecord.currentStatus] || 'neutral'">
            <component :is="statusIcon[activeRecord.currentStatus] || ShieldCheck" :size="13" />
            {{ labelStatus(activeRecord.currentStatus) }}
          </SpdStatusChip>
        </div>
        <p v-if="!activeRecord" role="status">{{ detailLoading ? '加载中…' : '追溯详情加载失败，请关闭后重试' }}</p>
        <div v-else class="trace-layout udi-detail-modal-body">
          <div class="trace-main">
            <template v-if="selected?.relations?.length">
              <strong>{{ isHighValue ? '' : activeRecord.traceScope === 'low_value_unit' ? '组包历史' : '包内单件' }}</strong>
              <el-table :data="selected.relations" max-height="190">
                <el-table-column label="关联编码" min-width="180"><template #default="{row}">
                  <el-button link type="primary" @click="loadDetail(row.uniqueCode)">{{ activeRecord?.traceScope === 'low_value_unit' ? row.uniqueCode : row.udiCode }}</el-button>
                </template></el-table-column>
                <el-table-column prop="boundAt" label="组包时间" width="150" />
                <el-table-column prop="releasedAt" label="解包时间" width="150" />
              </el-table>
            </template>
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
        <EmptyState v-else message="暂无追溯节点" /></div>
          <aside class="trace-detail"><dl v-if="activeRecord" class="detail-list">
          <dt>对象类型</dt>
          <dd>
            <span class="scope-pill" :class="isHighValue ? 'is-hv' : 'is-quota'">
              {{ scopeText[activeRecord.traceScope] || '-' }}
            </span>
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
          <template v-if="isHighValue && (activeRecord.patientNo || activeRecord.patientNameMasked)">
            <dt>患者</dt>
            <dd>
              <User :size="12" />
              {{ activeRecord.patientNo || '-' }} {{ activeRecord.patientNameMasked || '' }}
            </dd>
          </template>
          <template v-else-if="activeRecord.traceScope === 'low_value_quota_pack'">
            <dt>包状态</dt>
            <dd>{{ formatStatusText(activeRecord.packageStatus) }}</dd>
          </template>
        </dl>
        <EmptyState v-else message="请选择追溯记录" /></aside>
        </div>
      </template>
      <template #footer>
        <template v-if="auth.hasPermission('udi-traceability:write')">
          <SpdButton v-if="activeRecord?.traceScope === 'low_value_quota_pack' && !selected?.relations?.length && ['pending_print','available'].includes(activeRecord.packageStatus || '')" label="登记包内单件" @click="showUnit('register')" />
          <SpdButton v-if="activeRecord?.traceScope === 'low_value_unit'" label="申请修正单件码" @click="showUnit('correct')" />
          <SpdButton v-if="isHighValue && activeRecord?.udiCode && activeRecord.riskLevel === 'normal' && ['in_stock', 'signed'].includes(activeRecord.currentStatus)"
            label="申请修正高值 UDI" @click="showUnit('correct')" />
        </template>
        <SpdButton v-if="activeRecord" label="复制唯一码" tone="neutral" @click="copyText(activeRecord.uniqueCode)" />
        <SpdButton label="关闭" tone="primary" @click="closeDetail" />
      </template>
    </BaseModal>

    <!-- ============ 定数包作业弹窗 ============ -->
    <BaseModal :open="quotaOpen" title="定数包作业" width="560px" :close-on-overlay="false" @close="!packageActionLoading && (quotaOpen = false)">
      <template #body>
        <div class="udi-quota-form">
          <div class="quota-mode">
            <span>作业方式</span>
            <el-radio-group v-model="quotaMode" aria-label="作业方式" :disabled="packageActionLoading" @update:model-value="packageAction.code = ''">
              <el-radio-button value="sign">签收入库</el-radio-button>
              <el-radio-button value="consume">扫码消耗</el-radio-button>
            </el-radio-group>
          </div>
          <label>
            <span>{{ quotaMode === 'sign' ? '定数包码 / 唯一码' : '定数包码 / UDI / 唯一码' }}</span>
            <el-input ref="quotaCodeInputRef" :disabled="packageActionLoading" v-model.trim="packageAction.code" placeholder="扫码或输入定数包码" clearable @keyup.enter="submitQuotaAction" />
          </label>
          <template v-if="quotaMode === 'sign'">
            <label><span>配送箱码（选填）</span><el-input v-model.trim="packageAction.boxCode" :disabled="packageActionLoading" maxlength="100" placeholder="已装箱时请扫描配送箱码" clearable /></label>
            <label><span>电子签名（选填）</span><el-input v-model.trim="packageAction.signature" :disabled="packageActionLoading" maxlength="50" placeholder="电子签名模式请填写当前登录账号" clearable /></label>
          </template>
          <label v-if="quotaMode === 'consume'">
            <span>消耗科室</span>
            <el-input v-model.trim="packageAction.deptName" readonly placeholder="按定数包绑定科室自动识别" @keyup.enter="submitQuotaAction" />
          </label>
          <p class="udi-quota-hint">{{ quotaMode === 'sign' ? '签收入库后，定数包将进入科室库房库存。' : '扫码消耗后将扣减库存并进入结算，请确认科室无误。' }}</p>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="packageActionLoading" @click="quotaOpen = false" />
        <SpdButton v-if="quotaMode === 'sign'" label="确认签收入库" tone="primary" :loading="packageActionLoading" :disabled="!packageAction.code.trim()" @click="signQuotaPackage">
          <template #icon><Truck :size="16" /></template>
        </SpdButton>
        <SpdButton v-else label="确认扫码消耗" tone="primary" :loading="packageActionLoading" :disabled="!packageAction.code.trim()" @click="consumeQuotaPackage">
          <template #icon><PackageCheck :size="16" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <!-- ============ 唯一码记录表 ============ -->
    <BaseModal :open="!!unitMode"
      :title="unitMode === 'review' ? '单件码修正审核' : unitMode === 'register' ? '登记包内单件' : isHighValue ? '申请修正高值 UDI' : '申请修正单件码'"
      width="760px" @close="!unitBusy && (unitMode = '')">
      <template #body>
      <el-table v-if="unitMode === 'review'" :data="applications" max-height="360" empty-text="暂无待审核申请">
        <el-table-column label="类型" width="100"><template #default="{row}">{{ row.traceScope === 'high_value' ? '高值 UDI' : '低值单件' }}</template></el-table-column>
        <el-table-column prop="productName" label="耗材" />
        <el-table-column prop="oldCode" label="原码" />
        <el-table-column prop="proposedCode" label="新码" />
        <el-table-column prop="reason" label="原因" />
        <el-table-column label="处理" width="130"><template #default="{row}">
          <el-button link type="primary" :disabled="unitBusy" @click="saveUnits(row.correctionId,true)">通过</el-button>
          <el-button link type="danger" :disabled="unitBusy" @click="saveUnits(row.correctionId,false)">驳回</el-button>
        </template></el-table-column>
      </el-table>
      <template v-else-if="unitMode === 'register'">
        <p>{{ activeRecord?.uniqueCode }} · 每行扫描一个唯一单件码，共 {{ activeRecord?.packageQuantity }} 件</p>
        <el-input v-model="scans" type="textarea" :rows="8" aria-label="单件码清单" />
      </template>
      <template v-else>
        <p>原码 {{ activeRecord?.udiCode }} · 审核通过后生效</p>
        <p v-if="isHighValue">仅限在库、未使用、未计费且未占用的耗材。由另一人审核，院内唯一码不变，保留原码历史。</p>
        <el-input v-model="scans" placeholder="修正后的单件码" maxlength="120" />
        <el-input v-model="unitReason" type="textarea" placeholder="修正原因" maxlength="200" />
      </template>
      </template>
      <template #footer>
        <el-button :disabled="unitBusy" @click="unitMode = ''">关闭</el-button>
        <el-button v-if="unitMode !== 'review'" type="primary" :disabled="!scans.trim() || (unitMode === 'correct' && !unitReason.trim())" :loading="unitBusy" @click="saveUnits()">提交</el-button>
      </template>
    </BaseModal>
    <section class="record-table">
      <MdDataTableCard>
        <template #toolbar>
          <SpdButton label="导出 CSV" tone="info" :disabled="!records.length" @click="exportRecords">
            <template #icon><Download :size="16" /></template>
          </SpdButton>
          <template v-if="auth.hasPermission('udi-traceability:write')">
            <SpdButton label="单件码审核" tone="neutral" @click="showUnit('review')" />
            <SpdButton label="定数包签收" tone="success" class="quota-action-sign" @click="openQuota('sign')">
              <template #icon><Truck :size="16" /></template>
            </SpdButton>
            <SpdButton label="定数包消耗" tone="primary" class="quota-action-consume" @click="openQuota('consume')">
              <template #icon><PackageCheck :size="16" /></template>
            </SpdButton>
          </template>
          <div class="ulc-col-settings">
            <SpdButton label="列设置" tone="neutral" variant="ghost" ref="udiTraceColSettingsAnchorRef"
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
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="udiTraceTableRef"
            :data="records"
            row-key="uniqueCode"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightUdiTrace.maxHeight"
            style="width: 100%"
            v-loading="loading"
            :empty-text="'暂无追溯记录'"
            @row-click="(row: UdiTraceRecord) => openDetail(row.uniqueCode)"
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
                  <span class="scope-pill" :class="row.traceScope === 'high_value' ? 'is-hv' : 'is-quota'">
                    {{ scopeText[row.traceScope] || '-' }}
                  </span>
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
                <span class="last-event">{{ row.lastEventName || '-' }}</span>
                <small>{{ row.lastEventTime || '-' }}</small>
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
                <span class="ulc-wrap-text">{{ row.createTime || '-' }}</span>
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
                <span class="ulc-wrap-text">{{ row.updateTime || '-' }}</span>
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
                <button @click.stop="openDetail(row.uniqueCode)" class="ulc-action is-info" type="button"><ArrowRight :size="14" />追溯</button>
              </div>
              </template>
            </el-table-column>
            <template #empty>
              <MdEmptyState text="暂无追溯记录" />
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
  </main>
</template>

<style scoped>
.trace-main,
.trace-detail {
  border: 1px solid var(--spd-border-subtle);
  border-radius: var(--spd-radius-md, 10px);
  background: var(--spd-bg-container);
  box-shadow: var(--spd-shadow-1);
}

.quota-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 0;
  border: 0;
  background: transparent;
  box-shadow: none;
}

.udi-panel-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
  margin-bottom: 12px;
}

.udi-panel-header.compact {
  align-items: center;
}

.udi-panel-title {
  display: flex;
  align-items: center;
  gap: 8px;
}

.udi-panel-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  color: var(--spd-p-info);
  background: var(--spd-p-border);
  border-radius: 6px;
}

.udi-panel-header h3 {
  margin: 0;
  color: var(--spd-text-heading);
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
}

.udi-panel-header p {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.trace-code {
  font-family: var(--spd-font-family-mono);
  color: var(--spd-text-heading);
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.detail-loading-tag {
  padding: 2px 8px;
  color: var(--spd-p-info-strong);
  font-size: var(--spd-font-size-sm);
  background: var(--spd-p-border);
  border-radius: 999px;
}

.trace-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 14px;
  align-items: start;
}

.trace-main {
  padding: 16px;
}
.trace-detail {
  padding: 16px;
}
.scope-pill {
  display: inline-flex;
  align-items: center;
  min-height: 22px;
  padding: 0 8px;
  border: 1px solid;
  border-radius: 999px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  white-space: nowrap;
}

.scope-pill.is-hv {
  color: var(--spd-p-warning-text);
  background: var(--spd-p-warning-bg);
  border-color: var(--spd-p-warning-border);
}

.scope-pill.is-quota {
  color: var(--spd-p-success-strong);
  background: var(--spd-p-success-bg);
  border-color: var(--spd-p-success-border);
}

td small {
  display: block;
  margin-top: 3px;
  color: var(--spd-text-tertiary);
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
}

.last-event {
  display: block;
  color: var(--spd-text-heading);
  font-size: var(--spd-font-size-base);
  font-weight: 500;
}

@media (max-width: 1280px) {
  .trace-layout {
    grid-template-columns: 1fr;
  }
}

</style>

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

/* ---------- 弹窗 ----------
   弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）已统一由
   frontend/src/components/common/BaseModal.vue 提供，
   本页只描述弹窗**内容**的排版规则。 */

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

/* ===== UDI 追溯标准化追加：单边框、弹窗内容层 ===== */
.udi-page .el-select { border: 0 !important; box-shadow: none !important; background: transparent !important; }
.udi-page .el-select__wrapper { background: var(--spd-p-bg, #fff) !important; }
.udi-detail-modal-head {
  display: flex; align-items: center; flex-wrap: wrap; gap: 8px 12px;
  padding: 0 0 12px; color: var(--spd-p-text-secondary);
}
.udi-detail-modal-head strong { color: var(--spd-p-text-strong); }
.udi-detail-modal-body { flex: 1 1 auto; min-height: 0; overflow: auto; }
.udi-detail-modal-body .trace-main, .udi-detail-modal-body .trace-detail {
  border: 0 !important; box-shadow: none !important; background: transparent !important; padding: 0 !important;
}
.udi-quota-form { display: flex; flex-direction: column; gap: 16px; padding: 4px 0; }
.udi-quota-form > label, .udi-quota-form > .quota-mode { display: flex; flex-direction: column; gap: 6px; }
.udi-quota-form label > span { color: var(--spd-p-text-secondary); font-size: var(--spd-font-size-sm); font-weight: 600; }
.udi-quota-hint { margin: 0; color: var(--spd-p-text-muted); font-size: var(--spd-font-size-sm); }
.udi-page :deep(.el-table__body tr) { cursor: pointer; }
</style>
