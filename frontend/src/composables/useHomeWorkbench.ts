import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { fetchHomeWorkbench, type HomeWorkbench } from '../api/dashboard'
import { useCatalogApprovalRefreshStore } from '../stores/catalogApprovalRefresh'
import type { TrendSeries } from '../components/business/TrendChart.vue'

/** Data adapter only: retains the existing home components and presentation. */
export function useHomeWorkbench() {
  const refreshStore = useCatalogApprovalRefreshStore()
  const active = ref(true)
  let needsReload = true
  const data = ref<HomeWorkbench>()
  const loading = ref(false)
  const error = ref('')
  let homeRequest: AbortController | undefined
  let homeSequence = 0, disposed = false
  let interval: ReturnType<typeof setInterval> | undefined
  async function loadHome() {
    const sequence = ++homeSequence
    homeRequest?.abort()
    const request = homeRequest = new AbortController()
    loading.value = true; error.value = ''
    try {
      const result = await fetchHomeWorkbench(request.signal)
      if (!disposed && active.value && sequence === homeSequence) { data.value = result; needsReload = false }
    } catch (cause) {
      if (!disposed && sequence === homeSequence && !request.signal.aborted) {
        data.value = undefined
        error.value = cause instanceof Error ? cause.message : '首页汇总加载失败'
      }
    } finally { if (!disposed && sequence === homeSequence) loading.value = false }
  }
  function refresh() { void loadHome() }
  onMounted(() => {
    refresh()
    interval = setInterval(() => { if (active.value && !document.hidden) refresh() }, 60_000)
  })
  onActivated(() => {
    active.value = true
    if (needsReload && !loading.value) refresh()
  })
  onDeactivated(() => {
    active.value = false
    if (loading.value) needsReload = true
    homeSequence++
    homeRequest?.abort()
    loading.value = false
  })
  watch(() => refreshStore.workbenchVersion, () => {
    needsReload = true
    if (active.value) refresh()
  })
  onBeforeUnmount(() => {
    disposed = true; homeRequest?.abort()
    if (interval) clearInterval(interval)
  })
  const labels = computed(() => data.value?.trend.map(day => day.date.slice(5)) || [])
  const movementSeries = computed<TrendSeries[]>(() => [
    { name: '入库', color: '#2bbcaf', values: data.value?.trend.map(day => day.inboundAmount / 10000) || [] },
    { name: '出库', color: '#66a8ec', values: data.value?.trend.map(day => day.outboundAmount / 10000) || [] }
  ])
  const usageSeries = computed<TrendSeries[]>(() => [
    { name: '耗用', type: 'line', color: '#009688', values: data.value?.trend.map(day => day.salesAmount / 10000) || [] },
    { name: '采购', type: 'line', color: '#edac60', values: data.value?.trend.map(day => day.purchaseAmount / 10000) || [] }
  ])
  const alertDefinitions = [
    { key: 'lowStock', title: '库存下限预警', tone: 'orange' }, { key: 'expiry', title: '批次效期预警', tone: 'purple' },
    { key: 'quality', title: '不良品待处理', tone: 'blue' }, { key: 'shortage', title: '缺货提醒', tone: 'teal' },
    { key: 'license', title: '证照到期预警', tone: 'purple' }, { key: 'stagnant', title: '滞销库存提醒', tone: 'orange' }
  ] as const
  const alerts = computed(() => data.value ? alertDefinitions.map(item => ({ title: item.title, tone: item.tone, value: data.value!.alerts[item.key] })) : [])
  const todoGroup = ref('')
  const todoGroups = computed(() => Object.keys(data.value?.todos.groups ?? {}))
  watch(todoGroups, names => { if (!names.includes(todoGroup.value)) todoGroup.value = '' })
  const activeTodos = computed(() => data.value?.todos.groups?.[todoGroup.value] ?? data.value?.todos)
  const todos = computed(() => activeTodos.value?.rows || [])
  const todoTotal = computed(() => activeTodos.value?.total ?? 0)
  const notices = computed(() => data.value?.notices || [])
  const status = computed(() => error.value ? '加载失败 · 点击重试'
    : loading.value ? '正在加载真实数据…' : '实时数据 · ' + (data.value?.date || '—'))
  const statusDetail = computed(() => error.value ||
    '销售指标按已确认耗用统计；效期预警' + (data.value?.definitions?.expiryWarningDays ?? 30) +
    '天，滞销90天')
  function metric(key: 'salesAmount' | 'salesQuantity' | 'inboundQuantity' | 'outboundQuantity') {
    if (!data.value) return '—'
    return data.value.metrics[key].toLocaleString('zh-CN', { minimumFractionDigits: key === 'salesAmount' ? 2 : 0, maximumFractionDigits: key === 'salesAmount' ? 2 : 4 })
  }
  return { loading, error, refresh,
    labels, movementSeries, usageSeries, alerts, todoGroup, todoGroups, todos, todoTotal, notices, status, statusDetail, metric }
}


