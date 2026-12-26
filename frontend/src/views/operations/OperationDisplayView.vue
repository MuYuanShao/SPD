<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { isAxiosError } from 'axios'
import { Monitor, ChevronLeft, ChevronRight, RefreshCw, Maximize, Minimize } from '@lucide/vue'
import { fetchOperationDisplay, type OperationDisplayData } from '../../api/operationCockpit'
import { useAuthStore } from '../../stores/auth'
import { useThemeStore } from '../../stores/theme'

const auth = useAuthStore()
const router = useRouter()
useThemeStore().init()
const screen = ref<HTMLElement>()
const snapshot = ref<OperationDisplayData>()
const error = ref('')
const busy = ref(false)
const paused = ref(false)
const fullscreen = ref(false)
const fullscreenError = ref(false)
const slide = ref(0)
const allowed = computed(() => auth.isAuthenticated && auth.canAccessMenu('operation-display')
  && auth.hasPermission('operation-display:read'))
let rotation: number
let refresh: number
let request: AbortController | undefined

function clearDisplay() {
  request?.abort()
  snapshot.value = undefined
  busy.value = false
  error.value = '暂无大屏查看权限'
}

async function reload() {
  if (!allowed.value) return clearDisplay()
  if (busy.value) return
  busy.value = true
  const pending = new AbortController()
  request = pending
  try {
    const result = await fetchOperationDisplay(pending.signal)
    if (pending.signal.aborted || !allowed.value) return
    snapshot.value = result
    error.value = ''
  } catch (cause) {
    if (pending.signal.aborted) return
    snapshot.value = undefined
    if (isAxiosError(cause) && [401, 403].includes(cause.response?.status ?? 0)) clearDisplay()
    else error.value = '数据刷新失败，将在下次刷新时重试'
  } finally {
    if (request === pending) busy.value = false
  }
}

function changeSlide(step: number) {
  slide.value = (slide.value + step + 2) % 2
}

function syncFullscreen() {
  fullscreen.value = document.fullscreenElement === screen.value
}
async function toggleFullscreen() {
  fullscreenError.value = false
  try {
    if (fullscreen.value) await document.exitFullscreen()
    else await screen.value?.requestFullscreen()
  } catch {
    fullscreenError.value = true
  }
}

function logout() {
  auth.logout()
  void router.replace({ name: 'login' })
}

watch(allowed, value => value ? reload() : clearDisplay())
onMounted(() => {
  void reload()
  rotation = window.setInterval(() => {
    if (!paused.value && snapshot.value) changeSlide(1)
  }, 20_000)
  refresh = window.setInterval(reload, 60_000)
  document.addEventListener('fullscreenchange', syncFullscreen)
})
onBeforeUnmount(() => {
  request?.abort()
  window.clearInterval(rotation)
  window.clearInterval(refresh)
  document.removeEventListener('fullscreenchange', syncFullscreen)
})
</script>

<template>
  <main class="display" ref="screen" data-testid="operation-display">
    <header>
      <h1><Monitor aria-hidden="true" />运营只读大屏</h1>
      <span v-if="snapshot">{{ snapshot.month }} · 统计截至 {{ snapshot.statisticsDate || '暂无快照' }}</span>
      <div class="tools">
        <SpdButton label="立即刷新" tone="neutral" :disabled="busy" @click="reload">
          <template #icon><RefreshCw :size="16" /></template>
        </SpdButton>
        <SpdButton :label="fullscreen ? '退出全屏' : '全屏展示'" tone="primary" @click="toggleFullscreen">
          <template #icon><Minimize v-if="fullscreen" :size="16" /><Maximize v-else :size="16" /></template>
        </SpdButton>
        <SpdButton v-if="!auth.displayOnly" label="返回首页" variant="ghost" @click="router.push('/')" />
        <SpdButton v-else label="退出登录" variant="ghost" @click="logout" />
      </div>
    </header>
    <p v-if="fullscreenError" role="alert">浏览器未允许全屏，请检查全屏设置。</p>
    <p v-if="!snapshot" role="status" class="empty">{{ error || '正在获取运营数据…' }}</p>
    <template v-else>
      <div class="summary">
        <span>统计科室 <strong>{{ snapshot.departmentCount }}</strong></span>
        <span>预警数量 <strong>{{ snapshot.warningCount }}</strong></span>
        <small>快照生成时间 {{ snapshot.generatedAt || '暂无快照' }}</small>
      </div>
      <section v-if="slide === 0" data-testid="display-categories">
        <h2>耗材分类占比</h2>
        <p>按当月各类正消耗金额计算</p>
        <div v-if="snapshot.categories.length" class="categories">
          <div v-for="item in snapshot.categories" :key="item.category" class="category">
            <span>{{ item.category }}</span>
            <div class="track"><div class="bar" :style="{ width: item.share + '%' }" /></div>
            <strong>{{ item.share }}%</strong>
          </div>
        </div>
        <p v-else class="empty">暂无分类数据</p>
      </section>
      <section v-else data-testid="display-trend">
        <h2>月度消耗金额指数</h2>
        <p>近 12 个月最高正值为 100，净冲销月份按 0 显示</p>
        <div v-if="snapshot.trend.length" class="trend">
          <div v-for="item in snapshot.trend" :key="item.month" class="column">
            <div class="plot"><div class="bar" :style="{ height: item.index + '%' }"><strong>{{ item.index }}</strong></div></div>
            <span>{{ item.month }}</span>
          </div>
        </div>
        <p v-else class="empty">暂无趋势数据</p>
      </section>
    </template>
    <footer>
      <span>{{ paused ? '轮播已暂停' : '每 20 秒轮播' }} · 每 60 秒刷新快照</span>
      <div class="tools" v-if="snapshot">
        <SpdButton label="上一屏" tone="neutral" @click="changeSlide(-1)">
          <template #icon><ChevronLeft :size="16" /></template>
        </SpdButton>
        <span>{{ slide + 1 }} / 2</span>
        <SpdButton label="下一屏" tone="neutral" @click="changeSlide(1)">
          <template #icon><ChevronRight :size="16" /></template>
        </SpdButton>
        <SpdButton :label="paused ? '继续轮播' : '暂停轮播'" tone="primary" @click="paused = !paused" />
      </div>
    </footer>
  </main>
</template>

<style scoped>
.display {
  height: 100dvh;
  overflow: auto;
  box-sizing: border-box;
  padding: clamp(1rem, 3vw, 4rem);
  display: flex;
  flex-direction: column;
  gap: 2.5vh;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-strong);
  font-variant-numeric: tabular-nums;
  font-size: clamp(1rem, 1.3vw, 2rem);
}
header, footer, .tools, .summary, h1 { display: flex; align-items: center; flex-wrap: wrap; gap: .7rem; }
header, footer, p, small { color: var(--spd-p-text-muted); }
header { padding-bottom: 1rem; border-bottom: 1px solid var(--spd-p-border); }
footer { padding-top: 1rem; border-top: 1px solid var(--spd-p-border); }
.tools, small { margin-left: auto; }
h1, h2 { margin: 0; color: var(--spd-p-text-strong); font-size: 1.55em; }
h1 svg, strong { color: var(--spd-p-primary); }
.summary { column-gap: 2em; }
.summary strong { font-size: 1.7em; margin-left: .4em; }
section, .empty { flex: 1; display: flex; flex-direction: column; }
section { padding-block: 1vh; }
.empty { justify-content: center; text-align: center; }
p { margin: .4em 0; }
.categories { display: grid; align-content: space-evenly; gap: 1.4em; flex: 1; }
.category { display: grid; align-items: center; grid-template-columns: 8em 1fr 5em; gap: 1em; font-size: 1.25em; }
.category strong { text-align: right; }
.track { height: 1.25em; background: var(--spd-p-bg-muted); border-radius: .2rem; }
.bar { border-radius: .2rem; background: var(--spd-p-primary); height: 100%; }
.trend { display: flex; gap: 1%; flex: 1; padding-top: 2.5em; min-height: 12em; }
.column { display: flex; flex-direction: column; text-align: center; flex: 1; min-width: 0; font-size: .85em; }
.plot { flex: 1; display: flex; align-items: flex-end; border-bottom: 1px solid var(--spd-p-border); margin-bottom: .6em; }
.plot .bar { width: 56%; position: relative; margin-inline: auto; }
.plot strong { position: absolute; bottom: 100%; left: 50%; transform: translateX(-50%); padding-bottom: .35em; }
@media (max-width: 1040px) {
  .tools, small { margin-left: 0; }
  .trend { display: grid; grid-template-columns: repeat(auto-fit, minmax(5em,1fr)); gap: 2.5em .6em; }
  .column { min-height: 8em; }
  .category { grid-template-columns: 1fr auto; gap: .5rem; font-size: 1em; }
  .track { grid-column: 1 / -1; grid-row: 2; }
}
</style>
