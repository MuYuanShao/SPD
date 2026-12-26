<script setup lang="ts">
/**
 * 工作台 DashboardRealtimeView
 *
 * 按 2026-12-04 的整改稿重做首屏结构：
 *   ① 去掉营销式 Hero（渐变 + 光斑 + 流光 + 欢迎语），改紧凑头部；
 *   ② 5 项内联指标条，低库存标注「定数安全量」口径；
 *   ③ 六类预警合并为一条 chip 栏（此前后端已算但未展示）；
 *   ④ 全页单一「数据截至」时间与单一刷新入口；
 *   ⑤ 7 日无记录时给明确空态，不再画 0 值平线；
 *   ⑥ 术语统一为 入库 / 出库 / 耗用 / 采购；
 *   ⑦ 异常展示「已列 N · 共 M」，不再把 LIMIT 当总数。
 */
import { computed, onActivated, onDeactivated, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  AlertCircle, ArrowRight, BarChart3, Bell, Box, ChevronLeft, ChevronRight, ClipboardCheck,
  ClipboardList, Database, FileCheck2, Grid2X2, Layers, ListChecks, PackageCheck, Pause, Play,
  QrCode, ScanLine, ShieldAlert, ShoppingCart, Truck, UserRound, WalletCards
} from '@lucide/vue'
import { fetchDashboard, type DashboardData } from '../api/dashboard'
import { publishSystemNotice } from '../api/systemNotices'
import { useAuthStore } from '../stores/auth'
import { formatBusinessText, formatStatusText } from '../utils/chineseDisplay'
import BaseModal from '../components/common/BaseModal.vue'
import SpdButton from '../components/common/SpdButton.vue'
import StatusMessage from '../components/common/StatusMessage.vue'
import type { TodoItem } from '../components/business/TodoList.vue'
import TrendChart from '../components/business/TrendChart.vue'
import { useHomeWorkbench } from '../composables/useHomeWorkbench'
import { useLayoutNavigation } from '../layout/useLayoutNavigation'
import { flattenMenu } from '../config/menu'
import { featureRouteTarget, findFeature } from '../config/featureCatalog'

/* =========================================================
 * 数据：两个接口一次刷新、一个时间戳
 * ========================================================= */
const authStore = useAuthStore()
const { auth, groups } = useLayoutNavigation()
const {
  error: homeError, refresh: refreshHome, loading: homeLoading,
  todoGroup, todoGroups, todos, todoTotal, notices, labels, movementSeries, usageSeries, alerts
} = useHomeWorkbench()

const loading = ref(false)
const error = ref('')
const updatedAt = ref('')
const data = ref<DashboardData>({
  metrics: { productCount: 0, todayOrders: 0, lowStockCount: 0, monthlyPurchaseAmount: 0 },
  trend: [], departments: [], exceptions: [], notices: []
})

async function refreshAll() {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    data.value = await fetchDashboard()
    updatedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '首页数据加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(refreshAll)

/* =========================================================
 * 指标条
 * ========================================================= */
const ALERT_TONES: Record<string, string> = {
  '库存下限预警': 'warn',
  '批次效期预警': 'warn',
  '不良品待处理': 'danger',
  '缺货提醒': 'danger',
  '证照到期预警': 'info',
  '滞销库存提醒': 'warn'
}

/** 六类预警：补上稳定的 key 与语义色调，供 chip 栏使用。 */
const alertChips = computed(() => alerts.value.map(item => ({
  ...item,
  key: item.title,
  tone: ALERT_TONES[item.title] ?? 'info'
})))

const lowStockValue = computed(() =>
  alerts.value.find(item => item.title === '库存下限预警')?.value ?? data.value.metrics.lowStockCount
)

const metricCards = computed(() => {
  const m = data.value.metrics
  return [
    { key: 'product', label: '在库品种', value: formatInt(m.productCount), unit: '个', sub: '有可用库存的品规' },
    { key: 'orders', label: '今日订单', value: formatInt(m.todayOrders), unit: '单', sub: '采购订单当日新增' },
    { key: 'low', label: '低库存预警', value: formatInt(lowStockValue.value), unit: '项', sub: '按定数安全量', warn: true },
    { key: 'todo', label: '待处理待办', value: formatInt(todoTotal.value), unit: '项', sub: '采购 · 验收 · 申领' },
    { key: 'amount', label: '本月采购额', value: formatMoney(m.monthlyPurchaseAmount), unit: '元', sub: '月初至今' }
  ]
})

/* =========================================================
 * 六类预警
 * ========================================================= */
const alertTotal = computed(() => alerts.value.reduce((sum, item) => sum + item.value, 0))

/* =========================================================
 * 7 日趋势（空态判定）
 * ========================================================= */
const hasTrend7 = computed(() => data.value.trend.some(item =>
  Number(item.receivingAmount) > 0 || Number(item.consumptionAmount) > 0
))

const trend7Max = computed(() => Math.max(1, ...data.value.trend.flatMap(item => [
  Number(item.receivingAmount) || 0,
  Number(item.consumptionAmount) || 0
])))

/** 30 天趋势是否有数据：无数据时不画空坐标轴，改给空态。 */
const hasTrend30 = computed(() =>
  [...movementSeries.value, ...usageSeries.value].some(series => series.values.some(value => Number(value) > 0))
)

/** 7 日折线取点：x 均分 600 宽，y 映射到 200 高（与 svg viewBox 一致）。 */
function spark7(kind: 'in' | 'out') {
  const values = data.value.trend.map(item =>
    Number(kind === 'in' ? item.receivingAmount : item.consumptionAmount) || 0)
  const step = values.length > 1 ? 600 / (values.length - 1) : 0
  return values
    .map((value, index) =>
      `${(index * step).toFixed(1)},${(200 - (value / trend7Max.value) * 168 - 14).toFixed(1)}`)
    .join(' ')
}

/* =========================================================
 * 业务异常
 * ========================================================= */
const exceptionsTotal = computed(() => data.value.exceptionTotal ?? data.value.exceptions.length)
/** 列表只放前 5 条，避免把三栏行高撑到失衡；真实总数由 exceptionsTotal 表达。 */
const listedExceptions = computed(() => data.value.exceptions.slice(0, 8))

function exceptionReasonText(item: DashboardData['exceptions'][number]) {
  const reason = String(item.reason ?? '').trim()
  if (!reason) return '暂无异常说明'
  if (item.riskEvents === 'cold_chain') {
    const temperature = reason.match(/^temperature\s+([-+]?\d+(?:\.\d+)?)\s*\/\s*(.+)$/i)
    if (temperature) {
      const severity: Record<string, string> = { high: '高', medium: '中', low: '低' }
      const level = severity[temperature[2].trim().toLowerCase()] ?? '未知等级'
      return `温度：${temperature[1]}℃；风险等级：${level}`
    }
  }
  return reason
}

/* =========================================================
 * 业务链路
 * ========================================================= */
const processRows = [
  { key: 'master', label: '主数据 · 采购', theme: 'primary', steps: [
    { label: '商品准入', icon: Database,       to: '/features/hospital-product-catalog' },
    { label: '目录审核', icon: FileCheck2,     to: '/features/pending-product-catalog' },
    { label: '采购订单', icon: ShoppingCart,   to: '/features/purchase-management' },
    { label: '到货验收', icon: Truck,          to: '/features/receiving-acceptance' },
    { label: '批次库存', icon: QrCode,         to: '/features/inventory-management' }
  ]},
  { key: 'stock', label: '库存 · 定数', theme: 'success', steps: [
    { label: '库存余额', icon: Box,             to: '/features/inventory-management' },
    { label: '模板维护', icon: Grid2X2,         to: '/features/quota-template-maintenance' },
    { label: '打包任务', icon: ClipboardList,   to: '/features/packing-task-confirmation' },
    { label: '定数安全量', icon: PackageCheck, Pause, Play,  to: '/features/quota-safety-stock' }
  ]},
  { key: 'clinic', label: '临床 · 结算', theme: 'info', steps: [
    { label: '科室申领', icon: ClipboardCheck,  to: '/features/department-requisition' },
    { label: '配送签收', icon: Truck,           to: '/features/picking-delivery' },
    { label: '扫码消耗', icon: ScanLine,        to: '/features/department-consumption' },
    { label: '结算对账', icon: WalletCards,     to: '/features/settlement-reconciliation' },
    { label: '发票管理', icon: FileCheck2,      to: '/features/invoice-management' }
  ]}
]

const visibleProcessRows = computed(() => processRows
  .map(row => ({ ...row, steps: row.steps.filter(step => authStore.canAccessMenu(step.to.split('/').pop() ?? '')) }))
  .filter(row => row.steps.length > 0))

const processOpen = ref(false)

/* =========================================================
 * 常用功能（保持原有本地偏好逻辑）
 * ========================================================= */
const availablePages = computed(() => flattenMenu(groups.value).filter(item => !item.children?.length))
const configuring = ref(false)
const detail = ref<{ title: string; content: string }>()
// 仅改变已授权菜单的展示次序，岗位来自服务端授权后的待办分组。
const postEntries: Record<string, string[]> = {
  采购岗: ['purchase-management', 'shortage-reminder', 'hospital-product-catalog', 'receiving-acceptance'],
  验收岗: ['receiving-acceptance', 'inventory-management', 'cold-chain-monitoring', 'recall-isolation'],
  申领岗: ['department-requisition', 'picking-delivery', 'picking-records', 'inventory-management']
}
const postKey = computed(() => `spd-workbench-shortcuts-v1:${auth.currentUser?.userId}:${todoGroup.value || 'all'}`)
const preference = ref<string[]>()
watch(postKey, key => {
  configuring.value = false
  detail.value = undefined
  preference.value = undefined
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(key) ?? 'null')
    if (Array.isArray(saved) && saved.every(code => typeof code === 'string')) preference.value = saved
  } catch { /* 禁用本地存储时仍可切换岗位 */ }
}, { immediate: true })
const selectedCodes = computed<string[]>({
  get() {
    const allowed = new Set(availablePages.value.map(item => item.code))
    if (preference.value) return preference.value.filter(code => allowed.has(code))
    const entries = postEntries[todoGroup.value]
    return entries ? entries.filter(code => allowed.has(code)) : [...allowed].slice(0, 6)
  },
  set(codes) {
    preference.value = codes
    try { localStorage.setItem(postKey.value, JSON.stringify(codes)) } catch { /* 本次会话继续可用 */ }
  }
})
const shortcuts = computed(() => selectedCodes.value.flatMap(code =>
  availablePages.value.filter(item => item.code === code)))

/* =========================================================
 * 公告发布
 * ========================================================= */
const noticeEditorOpen = ref(false)
const noticeTitle = ref('')
const noticeContent = ref('')
const noticeSaving = ref(false)
const noticeError = ref('')
const noticeFeedback = ref('')

function openNoticeEditor() {
  noticeTitle.value = ''
  noticeContent.value = ''
  noticeError.value = ''
  noticeFeedback.value = ''
  noticeEditorOpen.value = true
}

async function submitNotice() {
  if (noticeSaving.value) return
  const title = noticeTitle.value.trim()
  const content = noticeContent.value.trim()
  if (!title || !content) {
    noticeError.value = '请输入公告标题和正文'
    return
  }
  noticeSaving.value = true
  noticeError.value = ''
  try {
    await publishSystemNotice(title, content)
    noticeEditorOpen.value = false
    noticeFeedback.value = '公告已发布'
    refreshHome()
  } catch (cause) {
    noticeError.value = cause instanceof Error ? cause.message : '公告发布失败，请重试'
  } finally {
    noticeSaving.value = false
  }
}

/* =========================================================
 * 详情弹窗
 * ========================================================= */
const noticeOpen = ref(false)
const noticePaused = ref(false)
const noticeActive = ref(false)
const noticeIndex = ref(0)
const currentNotice = computed(() => notices.value[noticeIndex.value])

function stepNotice(direction: number) {
  const count = notices.value.length
  if (count) noticeIndex.value = (noticeIndex.value + direction + count) % count
}

onMounted(() => { noticeActive.value = true })
onActivated(() => { noticeActive.value = true })
onDeactivated(() => { noticeActive.value = false })

watch(() => notices.value.length, count => {
  if (noticeIndex.value >= count) noticeIndex.value = 0
})

watch([noticeActive, noticeOpen, noticeEditorOpen, noticePaused, () => notices.value.length], ([active, open, editing, paused, count], _, cleanup) => {
  if (!active || open || editing || paused || count < 2) return
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return
  const timer = window.setInterval(() => {
    if (!document.hidden) stepNotice(1)
  }, 6000)
  cleanup(() => window.clearInterval(timer))
})

function showTodo(item: TodoItem) {
  detail.value = { title: item.title, content: '单据编号：' + item.id + '；当前状态：' + item.status + '。请在对应业务模块处理。' }
}

/* =========================================================
 * 格式化
 * ========================================================= */
const intFormatter = new Intl.NumberFormat('zh-CN')
const moneyFormatter = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY', maximumFractionDigits: 2 })

function formatInt(value: number) {
  return intFormatter.format(Number(value) || 0)
}
function formatMoney(value: number) {
  return moneyFormatter.format(Number(value) || 0)
}

/* =========================================================
 * 科室耗材成本 TOP 5
 * ========================================================= */
const deptTop = computed(() => (data.value.departments ?? []).slice(0, 5))
const deptMax = computed(() => Math.max(1, ...deptTop.value.map(item => Number(item.amount) || 0)))
const deptTotal = computed(() => deptTop.value.reduce((sum, item) => sum + (Number(item.amount) || 0), 0))

const todoShortcut = computed(() => {
  const code = (todoGroup.value ? (postEntries[todoGroup.value] ?? []).slice(0, 1) : ['purchase-management', 'receiving-acceptance', 'department-requisition'])
    .find(item => authStore.canAccessMenu(item))
  return code ? findFeature(code) : undefined
})

/* =========================================================
 * 图表高度跟随视口：canvas 无法用 CSS clamp，只能按窗口宽度换算
 * ========================================================= */
const viewportWidth = ref(typeof window === 'undefined' ? 1440 : window.innerWidth)
const chartHeight = computed(() => Math.min(380, Math.max(220, Math.round(viewportWidth.value * 0.15))))

function syncViewport() {
  viewportWidth.value = window.innerWidth
}
onMounted(() => window.addEventListener('resize', syncViewport))
onBeforeUnmount(() => window.removeEventListener('resize', syncViewport))
</script>

<template>
  <div class="wb">
    <!-- 头部：标题 + 单一时间 + 单一刷新 -->
    <header class="wb-head">
      <div class="wb-head-main">
        <div class="wb-head-copy">
          <strong class="wb-head-label">工作台</strong>
          <span>数据截至 <b class="wb-num">{{ updatedAt || '—' }}</b> · 口径：低库存按「定数安全量」，耗用按「已确认结算」</span>
          <span v-if="loading" class="wb-loading">正在刷新…</span>
        </div>
      </div>
      <div class="wb-head-actions">
        <SpdButton label="刷新数据" tone="primary" :loading="loading || homeLoading"
          @click="refreshAll(); refreshHome()" />
        <div class="wb-notice-ticker" aria-label="系统公告轮播">
          <button class="wb-notice-entry" type="button" @click="noticeOpen = true">
            <Bell :size="14" aria-hidden="true" />
            <strong>系统公告</strong>
            <span class="wb-notice-title">{{ currentNotice?.title || '暂无公告' }}</span>
          </button>
          <template v-if="notices.length > 1">
            <span class="wb-notice-index">{{ noticeIndex + 1 }} / {{ notices.length }}</span>
            <button type="button" aria-label="上一条公告" @click="stepNotice(-1)"><ChevronLeft :size="14" /></button>
            <button type="button" aria-label="下一条公告" @click="stepNotice(1)"><ChevronRight :size="14" /></button>
            <button type="button" :aria-label="noticePaused ? '继续公告轮播' : '暂停公告轮播'" @click="noticePaused = !noticePaused">
              <Play v-if="noticePaused" :size="14" /><Pause v-else :size="14" />
            </button>
          </template>
        </div>
      </div>
    </header>

    <p v-if="error || homeError" class="wb-banner-error">{{ error || homeError }}</p>

    <div class="wb-shell" :data-post="todoGroup">
      <!-- ============ 左侧栏：入口与上下文 ============ -->
      <aside class="wb-rail" aria-label="快捷入口与公告">
        <section class="wb-card">
          <div class="wb-card-body wb-profile">
            <span class="wb-avatar"><UserRound :size="18" /></span>
            <div class="wb-profile-copy">
              <strong>{{ auth.currentUser?.realName || auth.username }}</strong>
              <span>医用耗材精益管理平台</span>
            </div>
          </div>
          <header class="wb-card-head">
            <div class="wb-card-title"><h2>常用功能</h2><p>{{ todoGroup || '全部岗位' }}</p></div>
            <button class="wb-link" type="button" @click="configuring = true">设置</button>
          </header>
          <div class="wb-card-body">
            <ul class="wb-shortcut-list">
              <li v-for="item in shortcuts" :key="item.code">
                <RouterLink :to="featureRouteTarget(item.code)">
                  <span>{{ item.title }}</span><ChevronRight :size="13" />
                </RouterLink>
              </li>
              <li v-if="!shortcuts.length" class="wb-empty-inline">暂无已选功能</li>
            </ul>
          </div>
        </section>

        <section class="wb-card wb-post-todos">
          <header class="wb-card-head">
            <div class="wb-card-title">
              <span class="wb-pill"><ListChecks :size="13" /></span>
              <h2>待办事项</h2>
              <select v-if="todoGroups.length" v-model="todoGroup" aria-label="待办岗位" style="background:inherit;color:inherit;border:1px solid currentColor;border-radius:4px;max-width:7em">
                <option value="">全部岗位</option>
                <option v-for="name in todoGroups" :key="name" :value="name">{{ name }}</option>
              </select><p>{{ todoTotal }} 项</p>
            </div>
          </header>
          <div class="wb-card-body">
            <ul v-if="todos.length" class="wb-rail-todos">
              <li v-for="item in todos" :key="item.title + ':' + item.id">
                <button type="button" @click="showTodo(item)">
                  <span class="wb-rail-todo-title" :title="item.title + ' ' + item.id">{{ todoGroup ? item.id : item.title }}</span>
                  <span class="wb-rail-todo-status">{{ item.status }}</span>
                </button>
              </li>
            </ul>
            <p v-else class="wb-empty">暂无待办事项</p>
            <div class="wb-rail-foot">
              <span>共 {{ todoTotal }} 项待处理</span>
              <RouterLink v-if="todoShortcut" class="wb-link" :to="todoShortcut.routeTarget">查看全部 →</RouterLink>
            </div>
          </div>
        </section>

        <section class="wb-card">
          <header class="wb-card-head">
            <div class="wb-card-title">
              <span class="wb-pill" data-tone="warn"><ShieldAlert :size="13" /></span>
              <h2>待关注</h2><p>合计 {{ alertTotal }} 项</p>
            </div>
          </header>
          <div class="wb-card-body">
            <ul class="wb-chips">
              <li
                v-for="item in alertChips" :key="item.key" class="wb-chip"
                :data-tone="item.value ? item.tone : 'zero'"
              >{{ item.title }}<b>{{ item.value }}</b></li>
            </ul>
          </div>
        </section>

      </aside>

      <!-- ============ 主区：指标 → 链路 → 趋势 → 队列 → 科室 ============ -->
      <div class="wb-main">
        <section class="wb-metrics" aria-label="核心指标">
          <article v-for="m in metricCards" :key="m.key" class="wb-metric" :class="{ 'is-warn': m.warn }">
            <span class="wb-metric-label">{{ m.label }}</span>
            <strong class="wb-metric-value">{{ m.value }}<em>{{ m.unit }}</em></strong>
            <span class="wb-metric-sub">{{ m.sub }}</span>
          </article>
        </section>

        <section class="wb-card wb-card--process">
          <header class="wb-card-head">
            <div class="wb-card-title">
              <span class="wb-pill"><Layers :size="13" /></span>
              <h2>核心业务链路</h2>
              <p>{{ visibleProcessRows.length }} 条链路 · {{ visibleProcessRows.reduce((s, r) => s + r.steps.length, 0) }} 个节点</p>
            </div>
            <button class="wb-link" type="button" @click="processOpen = true">查看全部流程</button>
          </header>
          <div class="wb-card-body wb-card-body--flush">
            <div v-if="visibleProcessRows.length" class="wb-ribbon">
              <div v-for="row in visibleProcessRows" :key="row.key" class="wb-ribbon-item" :data-tone="row.theme">
                <b>{{ row.label }}</b>
                <div class="wb-ribbon-nodes">
                  <template v-for="(step, i) in row.steps" :key="step.label">
                    <RouterLink :to="step.to">{{ step.label }}</RouterLink>
                    <span v-if="i < row.steps.length - 1" class="wb-ribbon-sep" aria-hidden="true">›</span>
                  </template>
                </div>
              </div>
            </div>
            <p v-else class="wb-empty">当前账号暂无可见的业务链路</p>
          </div>
        </section>

        <div class="wb-duo">
          <section class="wb-card">
            <header class="wb-card-head">
              <div class="wb-card-title">
                <span class="wb-pill" data-tone="info">30</span>
                <h2>近 30 日出入库金额</h2><p>单位：万元</p>
              </div>
            </header>
            <div class="wb-card-body">
              <TrendChart
                v-if="hasTrend30" :labels="labels" :series="movementSeries"
                title="近 30 日出入库金额" :height="chartHeight"
              />
              <div v-else class="wb-empty-block">
                <BarChart3 :size="22" />
                <strong>近 30 日无出入库数据</strong>
                <p>统计口径为已验收入库与已出库金额，近 30 天暂无记录。</p>
              </div>
            </div>
          </section>

          <section class="wb-card">
            <header class="wb-card-head">
              <div class="wb-card-title">
                <span class="wb-pill" data-tone="success">7</span>
                <h2>近 7 日入库 / 出库</h2><p>单位：万元</p>
              </div>
              <div class="wb-legend">
                <span><i class="dot in"></i>入库</span><span><i class="dot out"></i>出库</span>
              </div>
            </header>
            <div class="wb-card-body">
              <div v-if="hasTrend7" class="wb-spark">
                <svg viewBox="0 0 600 200" preserveAspectRatio="none" role="img" aria-label="近 7 日入库与出库金额">
                  <g class="wb-spark-grid">
                    <line v-for="y in [40, 90, 140, 190]" :key="y" x1="0" :y1="y" x2="600" :y2="y" />
                  </g>
                  <polyline :points="spark7('in')" class="wb-spark-line in" />
                  <polyline :points="spark7('out')" class="wb-spark-line out" />
                  <g class="wb-spark-axis">
                    <text
                      v-for="(item, i) in data.trend" :key="item.date"
                      :x="i * (600 / Math.max(1, data.trend.length - 1))" y="196" text-anchor="middle"
                    >{{ item.label }}</text>
                  </g>
                </svg>
              </div>
              <div v-else class="wb-empty-block">
                <BarChart3 :size="22" />
                <strong>近 7 日无入库 / 出库记录</strong>
                <p>验收与出库单据产生后，这里会自动显示每日金额走势。</p>
                <RouterLink v-if="authStore.canAccessMenu('inventory-events')" class="wb-link" :to="featureRouteTarget('inventory-events')">查看库存流水 →</RouterLink>
              </div>
            </div>
          </section>
        </div>

        <div class="wb-duo wb-duo--queue">
          <section class="wb-card">
            <header class="wb-card-head">
              <div class="wb-card-title">
                <span class="wb-pill" data-tone="warn"><AlertCircle :size="13" /></span>
                <h2>业务异常</h2><p>召回隔离 / 冷链</p>
              </div>
              <el-tag v-if="listedExceptions.length" size="small" type="danger" effect="plain" round>
                已列 {{ listedExceptions.length }} · 共 {{ exceptionsTotal }}
              </el-tag>
            </header>
            <div class="wb-card-body">
              <ul v-if="listedExceptions.length" class="wb-alert-list">
                <li v-for="item in listedExceptions" :key="item.bizNo">
                  <span class="wb-alert-type">{{ formatBusinessText(item.riskEvents) }}</span>
                  <span class="wb-alert-reason">{{ exceptionReasonText(item) }}</span>
                  <span class="wb-alert-no">{{ item.bizNo }}</span>
                  <el-tag size="small" type="danger" effect="plain">{{ formatStatusText(item.status) }}</el-tag>
                </li>
              </ul>
              <p v-else class="wb-empty">暂无业务异常</p>
            </div>
          </section>

          <section class="wb-card">
            <header class="wb-card-head">
              <div class="wb-card-title">
                <span class="wb-pill" data-tone="info">科</span>
                <h2>科室耗材成本 TOP 5</h2><p>本月 · 万元</p>
              </div>
              <RouterLink v-if="authStore.canAccessMenu('department-consumption')" class="wb-link" :to="featureRouteTarget('department-consumption')">全部科室</RouterLink>
            </header>
            <div class="wb-card-body">
              <ul v-if="deptTop.length" class="wb-dept-list">
                <li v-for="(item, i) in deptTop" :key="item.deptName">
                  <span class="wb-dept-rank">{{ String(i + 1).padStart(2, '0') }}</span>
                  <span class="wb-dept-name">{{ item.deptName }}</span>
                  <span class="wb-dept-track"><i :style="{ width: (Number(item.amount) / deptMax * 100) + '%' }"></i></span>
                  <b class="wb-dept-amount">{{ formatMoney(item.amount) }}</b>
                </li>
              </ul>
              <p v-else class="wb-empty">暂无科室消耗数据</p>
              <div v-if="deptTop.length" class="wb-dept-foot">
                <span>合计 <b class="wb-num">{{ formatMoney(deptTotal) }}</b> 元</span>
                <RouterLink v-if="authStore.canAccessMenu('department-consumption')" class="wb-link" :to="featureRouteTarget('department-consumption')">查看全部科室 →</RouterLink>
              </div>
            </div>
          </section>
        </div>
      </div>
    </div>

    <BaseModal
      :open="Boolean(detail)"
      :title="detail?.title || '待办详情'"
      width="560px"
      @close="detail = undefined"
    >
      <template #body>
        <p class="wb-modal-text">{{ detail?.content }}</p>
      </template>
      <template #footer>
        <SpdButton label="知道了" tone="primary" @click="detail = undefined" />
      </template>
    </BaseModal>

    <BaseModal
      :open="noticeOpen"
      title="系统公告"
      subtitle="院内通知"
      width="560px"
      @close="noticeOpen = false"
    >
      <template #body>
        <StatusMessage :message="noticeFeedback" tone="success" role="status" />
        <article v-if="currentNotice" class="wb-notice-article">
          <h2 class="wb-notice-heading">{{ currentNotice.title }}</h2>
          <p class="wb-notice-date">{{ currentNotice.date }}</p>
          <p class="wb-notice-content">{{ currentNotice.content }}</p>
        </article>
        <p v-else class="wb-modal-empty">暂无公告</p>
      </template>
      <template #footer>
        <div class="wb-notice-footer">
          <div v-if="notices.length > 1" class="wb-notice-navigation">
            <SpdButton label="上一条" tone="neutral" @click="stepNotice(-1)" />
            <span>{{ noticeIndex + 1 }} / {{ notices.length }}</span>
            <SpdButton label="下一条" tone="neutral" @click="stepNotice(1)" />
          </div>
          <div class="wb-notice-dialog-actions">
            <SpdButton v-if="authStore.hasRole('ROLE_ADMIN')" label="新增" tone="neutral" @click="openNoticeEditor" />
            <SpdButton label="关闭" tone="primary" @click="noticeOpen = false" />
          </div>
        </div>
      </template>
    </BaseModal>

    <BaseModal
      :open="noticeEditorOpen"
      title="新增系统公告"
      subtitle="院内通知"
      width="560px"
      :show-close="!noticeSaving"
      :close-on-overlay="!noticeSaving"
      @close="noticeEditorOpen = false"
    >
      <template #body>
        <form class="wb-modal-form" @submit.prevent="submitNotice">
          <label for="system-notice-title">公告标题</label>
          <el-input id="system-notice-title" v-model="noticeTitle" maxlength="120" show-word-limit :disabled="noticeSaving" />
          <label for="system-notice-content">公告正文</label>
          <el-input
            id="system-notice-content" v-model="noticeContent" type="textarea" :rows="6"
            maxlength="5000" show-word-limit :disabled="noticeSaving"
          />
          <StatusMessage :message="noticeError" tone="error" role="alert" />
        </form>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" :disabled="noticeSaving" @click="noticeEditorOpen = false" />
        <SpdButton label="发布公告" tone="primary" :loading="noticeSaving" @click="submitNotice" />
      </template>
    </BaseModal>

    <BaseModal
      :open="configuring"
      title="选择常用功能"
      subtitle="按角色推荐"
      width="1280px"
      body-max-height="min(72vh, calc(100vh - 240px))"
      @close="configuring = false"
    >
      <template #body>
        <div class="wb-shortcut-options">
          <label v-for="item in availablePages" :key="item.code" class="wb-shortcut-option">
            <input v-model="selectedCodes" type="checkbox" :value="item.code" />
            <span>{{ item.title }}</span>
          </label>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="configuring = false" />
        <SpdButton label="完成" @click="configuring = false" />
      </template>
    </BaseModal>

    <BaseModal
      :open="processOpen"
      title="核心业务链路"
      subtitle="全链路节点"
      width="1080px"
      @close="processOpen = false"
    >
      <template #body>
        <div v-if="visibleProcessRows.length" class="wb-process-list">
          <section v-for="row in visibleProcessRows" :key="row.key" class="wb-process-row">
            <h3>{{ row.label }}</h3>
            <div class="wb-process-steps">
              <template v-for="(step, i) in row.steps" :key="step.label">
                <RouterLink :to="step.to">{{ step.label }}</RouterLink>
                <span v-if="i < row.steps.length - 1" aria-hidden="true">›</span>
              </template>
            </div>
          </section>
        </div>
        <p v-else class="wb-modal-empty">当前账号暂无可见的业务链路</p>
      </template>
      <template #footer>
        <SpdButton label="关闭" tone="primary" @click="processOpen = false" />
      </template>
    </BaseModal>
  </div>
</template>


<style scoped>
/* 样式优化：保持原布局与信息顺序，只统一视觉语言。 */
.wb {
  /* 流式：左右留白随视口在 12–34px 间变化，内容始终占 96% 以上 */
  --wb-gut: clamp(12px, 1.6vw, 34px);
  width: calc(100% - var(--wb-gut) * 2);
  max-width: 2320px;
  margin-inline: auto;
  padding: 10px 0 18px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}

/* ---------- 头部 ---------- */
.wb-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  min-height: 34px;
  padding: 2px 2px 0;
}
.wb-head-main { display: flex; align-items: center; min-width: 0; }
.wb-head-copy {
  display: inline-flex; align-items: center; gap: 8px;
  min-height: 30px; padding: 0 11px; border-radius: 7px;
  border: 1px solid var(--spd-p-border-subtle);
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-text-muted);
  font-size: 11.5px; line-height: 1.4;
}
.wb-head-label {
  flex: 0 0 auto; padding-right: 8px;
  border-right: 1px solid var(--spd-p-border);
  font-size: 13px; font-weight: 700; color: var(--spd-p-text-strong);
}
.wb-meta b { color: var(--spd-p-text-secondary); font-weight: 600; }
.wb-num { font-variant-numeric: tabular-nums; }
.wb-loading { color: var(--spd-p-primary-text); }
.wb-head-actions { display: flex; align-items: center; gap: 8px; flex: 0 0 auto; padding-top: 2px; }
.wb-notice-ticker, .wb-notice-entry, .wb-notice-navigation, .wb-notice-dialog-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}
.wb-notice-ticker {
  min-width: 0;
  border: 1px solid var(--spd-border-default);
  border-radius: 6px;
  padding: 0 6px;
  background: var(--spd-bg-container);
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-xs);
}
.wb-notice-ticker button {
  display: inline-flex;
  align-items: center;
  min-height: 28px;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  cursor: pointer;
}
.wb-notice-ticker button:hover { color: var(--spd-p-primary-strong); }
.wb-notice-entry { min-width: 0; white-space: nowrap; }
.wb-notice-entry > * { flex-shrink: 0; }
.wb-notice-title {
  flex-shrink: 1;
  padding-left: 8px;
  max-width: 14em;
  overflow: hidden;
  text-overflow: ellipsis;
}
.wb-notice-index { white-space: nowrap; }
.wb-notice-article { margin: 0; }
.wb-notice-heading { margin: 0 0 4px; font-size: var(--spd-font-size-lg); }
.wb-notice-date { color: var(--spd-text-secondary); }
.wb-notice-content { white-space: pre-wrap; overflow-wrap: anywhere; }
.wb-modal-text { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.wb-modal-empty { margin: 0; padding: 24px 0; text-align: center; color: var(--spd-p-text-muted); font-size: 12.5px; }
.wb-modal-form { display: flex; flex-direction: column; gap: 8px; }
.wb-modal-form label { font-size: 12px; color: var(--spd-p-text-secondary); }
.wb-process-list { display: flex; flex-direction: column; gap: 12px; }
.wb-process-row { padding: 10px 12px; border: 1px solid var(--spd-p-border-subtle); border-radius: 8px; background: var(--spd-p-bg-subtle); }
.wb-process-row h3 { margin: 0 0 8px; font-size: 13px; color: var(--spd-p-text-strong); }
.wb-process-steps { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; font-size: 12px; }
.wb-process-steps a { color: var(--spd-p-primary-text); text-decoration: none; }
.wb-process-steps a:hover { text-decoration: underline; }
.wb-process-steps span { color: var(--spd-p-border-strong); }
.wb-notice-footer { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px; }
.wb-notice-dialog-actions { margin-left: auto; }
@media (max-width: 900px) {
  .wb-head { flex-wrap: wrap; }
  .wb-head .wb-head-actions { flex-wrap: wrap; min-width: 0; max-width: 100%; }
  .wb-notice-title { max-width: 10em; }
}


.wb-btn {
  height: 32px; padding: 0 12px; border-radius: 7px;
  border: 1px solid var(--spd-p-border); background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary); font-size: 13px; font-family: inherit;
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease;
}
.wb-btn:hover { border-color: var(--spd-p-primary); color: var(--spd-p-primary-text); }
.wb-btn:focus-visible { outline: 2px solid var(--spd-p-primary); outline-offset: 2px; }

.wb-banner-error {
  margin: 0; padding: 8px 12px; border-radius: 8px; font-size: 12.5px;
  color: var(--spd-p-danger-text);
  background: var(--spd-p-danger-bg);
  border: 1px solid var(--spd-p-danger-border);
}

/* ---------- 外壳 ---------- */
.wb-shell {
  display: grid;
  grid-template-columns: clamp(272px, 14.5vw, 360px) minmax(0, 1fr);
  gap: 10px;
  align-items: start;
}
.wb-rail {
  display: flex;
  flex-direction: column;
  gap: 10px;
  position: sticky;
  top: 12px;
  min-width: 0;
}
/* 采购侧重趋势，验收侧重业务异常，申领侧重科室成本。 */
.wb-shell:not([data-post=""]) .wb-post-todos { order: -1; }
.wb-shell:is([data-post="验收岗"], [data-post="申领岗"]) .wb-duo--queue { order: -1; }
.wb-shell[data-post="申领岗"] .wb-duo--queue > :last-child { order: -1; }
.wb-main { display: flex; flex-direction: column; gap: 10px; min-width: 0; }

/* ---------- 卡片 ---------- */
.wb-card {
  display: flex; flex-direction: column; min-width: 0;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
  box-shadow: 0 1px 2px rgba(16, 24, 32, 0.04);
}
.wb-card-head {
  display: flex; align-items: center; justify-content: space-between; gap: 10px;
  min-height: 40px; padding: 0 12px;
  background: var(--spd-p-bg-subtle);
  border-bottom: 1px solid var(--spd-p-border-subtle);
  flex: 0 0 auto;
}
.wb-card-title { display: flex; align-items: center; gap: 8px; min-width: 0; }
.wb-card-title h2 {
  margin: 0; font-size: 13.5px; font-weight: 600; line-height: 1;
  color: var(--spd-p-text-strong); white-space: nowrap;
}
.wb-card-title p {
  margin: 0; font-size: 11px; line-height: 1; color: var(--spd-p-text-muted); white-space: nowrap;
}
.wb-pill {
  display: inline-flex; align-items: center; justify-content: center;
  min-width: 22px; height: 22px; padding: 0 6px; border-radius: 5px;
  font-size: 11px; font-weight: 700; line-height: 1;
  color: var(--spd-p-primary-text); background: var(--spd-p-primary-bg);
  border: 1px solid transparent;
  flex: 0 0 auto;
}
.wb-pill[data-tone='success'] { color: var(--spd-p-success-text); background: var(--spd-p-success-bg); border-color: var(--spd-p-success-border); }
.wb-pill[data-tone='warn'] { color: var(--spd-p-warning-text); background: var(--spd-p-warning-bg); border-color: var(--spd-p-warning-border); }
.wb-pill[data-tone='info'] { color: var(--spd-p-info-text); background: var(--spd-p-info-bg); border-color: var(--spd-p-info-border); }
.wb-card-body { flex: 1; min-width: 0; padding: 10px 12px; display: flex; flex-direction: column; }
.wb-card-body--flush { padding: 9px 12px 10px; }

.wb-link {
  padding: 0; border: none; background: none; font-size: 12px; font-family: inherit;
  line-height: 1; color: var(--spd-p-primary-text); cursor: pointer; white-space: nowrap;
}
.wb-link:hover { text-decoration: underline; }

/* ---------- 左栏：身份 / 常用功能 ---------- */
.wb-profile {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
}
.wb-avatar {
  position: relative;
  display: block;
  width: 34px; height: 34px; border-radius: 9px;
  color: var(--spd-p-primary-text); background: var(--spd-p-primary-bg);
  flex: 0 0 auto;
}
.wb-avatar > svg {
  position: absolute;
  top: 50%; left: 50%;
  display: block;
  transform: translate(-50%, -50%);
}
.wb-profile-copy { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.wb-profile strong { display: block; font-size: 12.5px; line-height: 1.3; color: var(--spd-p-text-strong); }
.wb-profile span { display: block; font-size: 10.5px; line-height: 1.3; color: var(--spd-p-text-muted); }
.wb-shortcut-list { display: flex; flex-direction: column; gap: 6px; margin: 0; padding: 0; list-style: none; }
.wb-shortcut-list a {
  display: flex; align-items: center; justify-content: space-between; gap: 6px;
  min-height: 30px; padding: 0 10px; border-radius: 7px;
  border: 1px solid var(--spd-p-border-subtle);
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-text-secondary); font-size: 12.5px; line-height: 1;
  text-decoration: none;
  transition: border-color 0.15s ease, color 0.15s ease, background 0.15s ease;
}
.wb-shortcut-list a:hover {
  border-color: var(--spd-p-primary);
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary-text);
}
.wb-empty-inline { font-size: 12px; color: var(--spd-p-text-muted); }

/* ---------- 左栏：待关注 ---------- */
.wb-chips { display: flex; flex-wrap: wrap; gap: 6px; margin: 0; padding: 0; list-style: none; }
.wb-chip {
  display: inline-flex; align-items: center; gap: 6px;
  height: 24px; padding: 0 8px; border-radius: 5px;
  font-size: 11.5px; line-height: 1; white-space: nowrap;
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-subtle);
  border: 1px solid var(--spd-p-border-subtle);
}
.wb-chip b { font-variant-numeric: tabular-nums; font-weight: 700; color: var(--spd-p-text-strong); }
.wb-chip[data-tone='warn'] { background: var(--spd-p-warning-bg); border-color: var(--spd-p-warning-border); color: var(--spd-p-warning-text); }
.wb-chip[data-tone='warn'] b { color: var(--spd-p-warning-text); }
.wb-chip[data-tone='danger'] { background: var(--spd-p-danger-bg); border-color: var(--spd-p-danger-border); color: var(--spd-p-danger-text); }
.wb-chip[data-tone='danger'] b { color: var(--spd-p-danger-text); }
.wb-chip[data-tone='info'] { background: var(--spd-p-info-bg); border-color: var(--spd-p-info-border); color: var(--spd-p-info-text); }
.wb-chip[data-tone='info'] b { color: var(--spd-p-info-text); }
.wb-chip[data-tone='zero'] { opacity: 0.7; }

/* ---------- 指标条 ---------- */
.wb-metrics {
  display: grid; grid-template-columns: repeat(5, minmax(0, 1fr));
  background: var(--spd-p-bg-subtle);
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
  overflow: hidden;
}
.wb-metric {
  position: relative; display: flex; flex-direction: column; justify-content: center; gap: 3px;
  min-height: 78px; padding: 9px clamp(12px, 0.8vw, 18px);
  border-left: 1px solid var(--spd-p-border-subtle);
}
.wb-metric:first-child { border-left: none; }
.wb-metric-label { font-size: 11.5px; line-height: 1.3; color: var(--spd-p-text-muted); }
.wb-metric-value {
  display: flex; align-items: baseline; gap: 4px;
  font-size: clamp(20px, 1.25vw, 28px);
  font-weight: 700; line-height: 1.15; letter-spacing: -0.3px;
  font-variant-numeric: tabular-nums;
  color: var(--spd-p-text-strong);
}
.wb-metric-value em { font-size: 11px; font-style: normal; font-weight: 500; color: var(--spd-p-text-muted); }
.wb-metric-sub { font-size: 10.5px; line-height: 1.3; color: var(--spd-p-text-muted); }
.wb-metric.is-warn { background: var(--spd-p-warning-bg); }
.wb-metric.is-warn .wb-metric-value,
.wb-metric.is-warn .wb-metric-sub { color: var(--spd-p-warning-text); }

/* ---------- 链路 ribbon ---------- */
.wb-ribbon { display: grid; grid-template-columns: repeat(auto-fit, minmax(380px, 1fr)); gap: 8px 12px; }
.wb-ribbon-item { display: flex; align-items: center; gap: 8px; min-width: 0; }
.wb-ribbon-item > b { flex: 0 0 auto; font-size: 11.5px; font-weight: 600; color: var(--spd-p-text-secondary); white-space: nowrap; }
.wb-ribbon-nodes { display: flex; align-items: center; gap: 4px; overflow: hidden; min-width: 0; }
.wb-ribbon-nodes a {
  font-size: 11px; color: var(--spd-p-text-muted); white-space: nowrap;
  text-decoration: none; padding: 2px 5px; border-radius: 4px;
  transition: color 0.15s ease, background 0.15s ease;
}
.wb-ribbon-nodes a:hover { color: var(--spd-p-primary-text); background: var(--spd-p-primary-bg); }
.wb-ribbon-sep { color: var(--spd-p-border-strong); font-size: 11px; }

/* ---------- 双列区 ---------- */
.wb-duo { display: grid; grid-template-columns: minmax(0, 1.35fr) minmax(0, 1fr); gap: 10px; align-items: stretch; }
.wb-duo--queue { grid-template-columns: minmax(0, 1.45fr) minmax(0, 1fr); }

/* ---------- 图表 ---------- */
.wb-spark { flex: 1; min-height: clamp(180px, 12vw, 330px); }
.wb-spark svg { width: 100%; height: 100%; }
.wb-spark-grid line { stroke: var(--spd-p-border-subtle); stroke-dasharray: 3 4; }
.wb-spark-line { fill: none; stroke-width: 1.8; vector-effect: non-scaling-stroke; }
.wb-spark-line.in { stroke: var(--spd-p-primary); }
.wb-spark-line.out { stroke: var(--spd-p-info); }
.wb-spark-axis text { font-size: 10px; fill: var(--spd-p-text-muted); }
.wb-legend { display: flex; align-items: center; gap: 12px; font-size: 11px; line-height: 1; color: var(--spd-p-text-muted); }
.wb-legend .dot { display: inline-block; width: 8px; height: 8px; border-radius: 2px; margin-right: 5px; }
.wb-legend .dot.in { background: var(--spd-p-primary); }
.wb-legend .dot.out { background: var(--spd-p-info); }

/* ---------- 空态 ---------- */
.wb-empty {
  display: grid; place-items: center; flex: 1; min-height: 120px; margin: 0;
  font-size: 12.5px; color: var(--spd-p-text-muted);
}
.wb-empty-block {
  flex: 1; min-height: 180px;
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px;
  padding: 16px; border: 1px dashed var(--spd-p-border); border-radius: 10px;
  background: var(--spd-p-bg-subtle); color: var(--spd-p-text-muted); text-align: center;
}
.wb-empty-block strong { font-size: 13px; color: var(--spd-p-text-secondary); }
.wb-empty-block p { margin: 0; max-width: 260px; font-size: 11.5px; line-height: 1.65; }

/* ---------- 异常 ---------- */
.wb-alert-list { flex: 1; display: flex; flex-direction: column; gap: 5px; margin: 0; padding: 0; list-style: none; }
.wb-alert-list li {
  display: grid; grid-template-columns: 72px minmax(0, 1fr) auto auto;
  align-items: center; gap: 8px; padding: 6px 9px; min-width: 0;
  border-radius: 6px;
  background: var(--spd-p-warning-bg);
  border: 1px solid var(--spd-p-warning-border);
}
.wb-alert-type {
  font-size: var(--spd-list-font-size, 11.5px); font-weight: 600; line-height: 1.2; letter-spacing: -0.02em;
  color: var(--spd-p-warning-text); white-space: nowrap;
  min-width: 0; overflow: hidden; text-overflow: ellipsis;
}
.wb-alert-reason {
  font-size: var(--spd-list-font-size, 12px); line-height: 1.2; color: var(--spd-p-text-secondary);
  min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.wb-alert-no {
  font-size: var(--spd-list-font-size, 10.5px); line-height: 1.2;
  color: var(--spd-p-text-secondary); font-variant-numeric: tabular-nums; white-space: nowrap;
}

/* ---------- 科室 TOP5 ---------- */
.wb-dept-list { display: flex; flex-direction: column; gap: 2px; margin: 0; padding: 0; list-style: none; }
.wb-dept-list li { display: flex; align-items: center; gap: 8px; padding: 3px 0; font-size: 11.5px; }
.wb-dept-rank { flex: 0 0 18px; color: var(--spd-p-text-muted); font-variant-numeric: tabular-nums; }
.wb-dept-name {
  flex: 0 0 86px; color: var(--spd-p-text-secondary);
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.wb-dept-track { flex: 1; height: 6px; border-radius: 3px; background: var(--spd-p-bg-subtle); overflow: hidden; }
.wb-dept-track i {
  display: block; height: 100%; border-radius: 3px;
  background: var(--spd-p-primary);
  transition: width 0.6s ease;
}
.wb-dept-amount { flex: 0 0 78px; text-align: right; font-size: 11.5px; font-weight: 600; color: var(--spd-p-text); font-variant-numeric: tabular-nums; }

/* ---------- 待办：对齐全局 .fli-todo ---------- */
.wb-card :deep(.fli-todos) { display: flex; flex-direction: column; gap: 6px; }
.wb-card :deep(.fli-todo) {
  width: 100%; margin: 0; padding: 7px 11px;
  border: 1px solid var(--spd-p-border-subtle); border-radius: 8px;
  background: var(--spd-p-bg-subtle);
  transition: border-color 0.15s ease, background 0.15s ease;
}
.wb-card :deep(.fli-todo:last-child) { margin: 0; padding-bottom: 7px; }
.wb-card :deep(.fli-todo:hover) { border-color: var(--spd-p-primary); background: var(--spd-p-primary-bg); }
.wb-card :deep(.fli-todo-title) { font-size: 12.5px; }
.wb-card :deep(.fli-todo-id) { margin: 2px 0 5px; }
.wb-card :deep(.fli-todo .el-progress) { margin: 0; }

/* ---------- 常用功能设置 ---------- */
.wb-shortcut-options {
  display: grid; grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 8px 16px; max-height: 52vh; overflow: auto;
}
.wb-shortcut-option { display: flex; align-items: center; gap: 8px; font-size: 13px; color: var(--spd-p-text-secondary); cursor: pointer; }

/* ---------- 左栏待办 ---------- */
.wb-rail-todos { display: flex; flex-direction: column; gap: 6px; margin: 0; padding: 0; list-style: none; }
.wb-rail-todos button {
  width: 100%; display: flex; align-items: center; justify-content: space-between; gap: 8px;
  min-height: 32px; padding: 6px 10px; border-radius: 7px;
  border: 1px solid var(--spd-p-border-subtle);
  background: var(--spd-p-bg-subtle);
  font-family: inherit; font-size: 12.5px; line-height: 1.2;
  color: var(--spd-p-text); text-align: left; cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}
.wb-rail-todos button:hover { border-color: var(--spd-p-primary); background: var(--spd-p-primary-bg); }
.wb-rail-todos button:focus-visible { outline: 2px solid var(--spd-p-primary); outline-offset: 2px; }
.wb-rail-todo-title { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.wb-rail-todo-status {
  flex: 0 0 auto; display: inline-flex; align-items: center; height: 20px; padding: 0 7px;
  border-radius: 4px; font-size: 11px; white-space: nowrap;
  color: var(--spd-p-info-text); background: var(--spd-p-info-bg);
  border: 1px solid var(--spd-p-info-border);
}
.wb-rail-foot { display: flex; align-items: center; justify-content: space-between; margin-top: 6px; font-size: 10.5px; color: var(--spd-p-text-muted); }
.wb-dept-foot { display: flex; align-items: center; justify-content: space-between; margin-top: 7px; padding-top: 7px; border-top: 1px solid var(--spd-p-border-subtle); font-size: 11px; color: var(--spd-p-text-muted); }
.wb-dept-foot b { color: var(--spd-p-text-strong); font-weight: 600; }

/* ---------- 响应式 ---------- */
@media (max-width: 1500px) {
  .wb-shell { grid-template-columns: minmax(240px, 264px) minmax(0, 1fr); }
  .wb-duo { grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); }
  .wb-ribbon { grid-template-columns: minmax(0, 1fr); gap: 8px; }
}
@media (max-width: 1360px) {
  .wb-shell { grid-template-columns: minmax(0, 1fr); }
  .wb-rail { position: static; display: grid; grid-template-columns: repeat(auto-fit, minmax(230px, 1fr)); }
  .wb-duo { grid-template-columns: minmax(0, 1fr); }
  .wb-ribbon { grid-template-columns: minmax(0, 1fr); gap: 8px; }
  .wb-metrics { grid-template-columns: repeat(5, minmax(0, 1fr)); }
  .wb-metric-value { font-size: clamp(18px, 1.5vw, 26px); }
}

@media (prefers-reduced-motion: reduce) {
  .wb-shortcut-list a, .wb-btn, .wb-dept-track i { transition: none; }
}
</style>










