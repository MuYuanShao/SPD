/**
 * 表格铺满可用高度（统一列表页共用）
 * =============================================================================
 * 目标：列表页的**主数据表格**不再被硬编码的 `max-height="560"` 截断，
 *      而是随视口高度伸展到「内容区底部 - 分页条」为止。
 *
 * 为什么需要一个共享 composable：
 * ------------------------------------------------------------------
 * 早期每个页面各自写了一份「测量内容区高度 -> 减去表格上方占用 -> 减去分页预留」
 * 的逻辑，既重复又容易各自算错（有的用 window.innerHeight，有的用
 * document.body.clientHeight），不同分辨率下出现大片留白或表格被压扁。
 * 这里把测量规则收敛成一份，各页面只声明「我要哪个表格 ref」。
 *
 * ---------------------------------------------------------------------
 * 【根因修复：为什么以前会出现「列表有时未占满高度、刷新后又正常」】
 * ---------------------------------------------------------------------
 * 旧实现把「表格顶部相对内容区顶部的偏移」一次性量出来再相减：
 *
 *   available = 容器可视高度 - 表格偏移量 - 分页预留
 *
 * 这个公式有两个先天缺陷：
 *
 * 1) **偏移量是一次性快照**。
 *    表格上方还有筛选栏（可展开/收起）、页签条、统计条等元素，
 *    它们的高度会随数据加载、字体加载、字号档位切换而变化。
 *    一旦测量发生在这些变化之前，算出来的 `available` 就是陈旧的，
 *    表格因此比可用空间矮一截 —— 表现为「列表没占满」。
 *    刷新时数据已就绪、布局已稳定，重新量一次就正常了，
 *    这正是「刷新后又正常」的现象来源。
 *
 * 2) **测量对象是「页面内容区」而不是「表格自己的宿主」**。
 *    内容区里还塞着分页条、批量操作条等元素，
 *    它们的出现/消失会改变表格偏移，却不一定触发内容区的尺寸变化，
 *    于是观察器不会重新测量。
 *
 * ---------------------------------------------------------------------
 * 【现在的做法：宿主元素测量（确定性）】
 * ---------------------------------------------------------------------
 * 现在不再做「相减」，而是直接测量**表格宿主的可视高度**：
 *
 *   宿主 = 表格外层那层已经由 CSS flex/grid 撑满的滚动容器
 *        （统一列表是 .ulc-table-wrap / .md-table-wrap）
 *   maxHeight = 宿主.clientHeight
 *
 * 这样做的好处：
 *   - CSS（flex/grid）负责「谁占剩余空间」，JS 只负责「把这个高度告诉表格」；
 *     布局职责清晰，JS 测量退化为滚动容器的兜底。
 *   - 宿主的可视高度**不依赖表格自身的偏移**，
 *     表格上方元素高度变化不会让结果失真。
 *   - ResizeObserver 直接观察宿主，宿主尺寸一变就重算，
 *     不存在「观察的是别的东西」的时序问题。
 *
 * 兜底：找不到宿主时退回旧的「内容区 - 偏移 - 分页预留」算法，
 *       保证在自定义布局里也不会把表格压成一条缝。
 *
 * 重新测量的时机：
 * ------------------------------------------------------------------
 * 1. ResizeObserver 观察宿主（视口/侧边栏/筛选栏展开收起都会传导到它）；
 * 2. ResizeObserver 观察表格自身（行数变化导致表体高度变化）；
 * 3. window resize；
 * 4. 字号档位变化 —— 应用把档位写在 `<html data-font-size>` 上，
 *    行高随之改变，因此监听该属性的 MutationObserver。
 *
 * 清理：组件卸载时断开所有观察器与监听，避免 keep-alive 之外的内存泄漏。
 */
import { onBeforeUnmount, onMounted, reactive, ref, watch, type Ref } from 'vue'

export interface FillHeightTableOptions {
  /**
   * el-table 的组件实例 ref。
   * 通过 `$el` 拿到真实 DOM 节点，用于测量与观察。
   *
   * 也可以直接传**原生 DOM 元素**的 ref（HTMLElement）——
   * 订单跟踪页用的是原生 `<table>`，不是 el-table，
   * 传 DOM ref 即可复用同一套测量规则，不必再写一份。
   */
  tableRef?: Ref<any>
  /**
   * 最小可用高度（px）。
   * 低于此值时不再压缩，避免表格只剩一两行。
   * 默认 260。
   */
  minHeight?: number
  /**
   * 表格下方分页区预留高度（px）：分页条 + 间距。
   * 仅在**兜底测量**（找不到宿主）时生效。
   * 默认 76。
   */
  paginationReserve?: number
  /**
   * 是否启用测量。返回 false 时保持当前高度不变。
   * 用于「表格尚未渲染 / 页面处于隐藏态」等场景。
   * 默认恒为 true。
   */
  enabled?: () => boolean
}

/** 最小可用高度（px）默认值 */
const DEFAULT_MIN_HEIGHT = 260
/** 分页区预留高度（px）默认值 */
const DEFAULT_PAGINATION_RESERVE = 76

/**
 * 在给定的元素里向上查找最近的内容滚动容器。
 * 优先 `.spd-content`（应用主内容区），其次 `.main-area`，最后回退到自身。
 */
function resolveContentContainer(el: HTMLElement | null): HTMLElement | null {
  if (!el) return null
  const fromTable = el.closest('.spd-content, .main-area') as HTMLElement | null
  if (fromTable) return fromTable
  return el.parentElement
}

/**
 * 查找表格的「宿主滚动容器」。
 *
 * 宿主 = 包住 el-table、并且由 CSS flex/grid 撑满剩余高度的那一层。
 * 统一列表页的标准结构是：
 *   .md-table-card (flex column)
 *     └─ .md-table-wrap / .ulc-table-wrap  (flex:1 1 auto; min-height:0)
 *          └─ el-table
 *
 * 优先在 el-table 的祖先链上找带这些标记的元素；
 * 找不到就退回到 el-table 的直接父元素（多数情况下就是宿主）。
 */
const HOST_SELECTOR = '.ulc-table-wrap, .md-table-wrap, .approval-wide-table-shell'

function resolveHeightHost(tableEl: HTMLElement): HTMLElement | null {
  // 1) 祖先链上找标准宿主标记
  const marked = tableEl.closest(HOST_SELECTOR) as HTMLElement | null
  if (marked) return marked
  // 2) 退回到直接父元素
  return tableEl.parentElement
}

export function useFillHeightTable(options: FillHeightTableOptions = {}) {
  const minHeight = options.minHeight ?? DEFAULT_MIN_HEIGHT
  const paginationReserve = options.paginationReserve ?? DEFAULT_PAGINATION_RESERVE

  /**
   * 表格最大高度（px），由 measure() 更新。
   * 初值取 minHeight：在首次测量完成前（表格尚未渲染 / 容器尚未布局），
   * 表格仍有一个合理的高度，而不是被 max-height=0 压成一条缝。
   */
  const maxHeight = ref(minHeight)

  let hostResizeObserver: ResizeObserver | undefined
  let containerResizeObserver: ResizeObserver | undefined
  let tableResizeObserver: ResizeObserver | undefined
  let fontSizeObserver: MutationObserver | undefined
  let observedHost: HTMLElement | null = null
  let observedContainer: HTMLElement | null = null
  let observedTable: HTMLElement | null = null
  let frame = 0

  /** 读取表格根 DOM 节点 */
  function resolveTableEl(): HTMLElement | null {
    const value = options.tableRef?.value
    if (!value) return null
    // el-table 组件实例 → 取 $el
    // 原生 DOM 元素 → 直接用
    const el = (value as { $el?: HTMLElement }).$el ?? (value as HTMLElement)
    return el instanceof HTMLElement ? el : null
  }

  /**
   * 重新计算表格可用高度。
   * 任何一步拿不到必要节点时都不抛异常，只保持当前值。
   */
  function measure() {
    if (typeof document === 'undefined') return
    if (options.enabled && options.enabled() === false) return

    const tableEl = resolveTableEl()
    if (!tableEl) return

    const host = resolveHeightHost(tableEl)

    // ---- 主路径：宿主元素测量（确定性，与表格偏移无关） ----
    if (host) {
      const hostClientH = host.clientHeight
      if (hostClientH) {
        const next = Math.max(minHeight, Math.round(hostClientH))
        if (next !== maxHeight.value) {
          maxHeight.value = next
        }
        return
      }
      // 宿主高度为 0（隐藏页签 / 尚未布局）时继续走兜底路径。
    }

    // ---- 兜底路径：内容区高度 - 表格偏移 - 分页预留 ----
    const container = resolveContentContainer(tableEl)
    if (!container) return

    // 容器可视高度；为 0 说明容器尚未布局（例如隐藏页签），跳过本轮
    const containerClientH = container.clientHeight
    if (!containerClientH) return

    const containerRect = container.getBoundingClientRect()
    const tableRect = tableEl.getBoundingClientRect()
    const offsetTop = Math.max(0, Math.round(tableRect.top - containerRect.top + container.scrollTop))

    const available = containerClientH - offsetTop - paginationReserve
    const next = Math.max(minHeight, Math.round(available))
    if (next !== maxHeight.value) {
      maxHeight.value = next
    }
  }

  /**
   * 合并到下一帧执行，避免同一轮布局里重复测量（表格自身高度变化会再次触发观察器）。
   */
  function scheduleMeasure() {
    if (frame) return
    frame = requestAnimationFrame(() => {
      frame = 0
      measure()
    })
  }

  /** 挂载观察器：宿主尺寸变化 + 容器尺寸变化 + 表格尺寸变化 + 字号档位变化 */
  function setupObservers() {
    const tableEl = resolveTableEl()
    if (!tableEl) return

    if (typeof ResizeObserver !== 'undefined') {
      // 宿主变化：CSS flex/grid 分配给表格区域的高度变化（视口、侧栏、
      // 筛选栏展开收起、字号档位都会传导到宿主），这是最主要的变化来源。
      const host = resolveHeightHost(tableEl)
      if (host && observedHost !== host) {
        hostResizeObserver?.disconnect()
        hostResizeObserver = new ResizeObserver(() => scheduleMeasure())
        hostResizeObserver.observe(host)
        observedHost = host
      }

      // 容器变化：视口尺寸、侧边栏展开收起等（兜底路径依赖它）
      const container = resolveContentContainer(tableEl)
      if (container && observedContainer !== container) {
        containerResizeObserver?.disconnect()
        containerResizeObserver = new ResizeObserver(() => scheduleMeasure())
        containerResizeObserver.observe(container)
        observedContainer = container
      }

      // 表格变化：行数变化导致表体高度变化时重新计算偏移
      if (observedTable !== tableEl) {
        tableResizeObserver?.disconnect()
        tableResizeObserver = new ResizeObserver(() => scheduleMeasure())
        tableResizeObserver.observe(tableEl)
        observedTable = tableEl
      }
    }

    // 字号档位写在 <html data-font-size> 上，切换后行高变化需要重算
    if (typeof MutationObserver !== 'undefined' && !fontSizeObserver) {
      fontSizeObserver = new MutationObserver(() => scheduleMeasure())
      fontSizeObserver.observe(document.documentElement, {
        attributes: true,
        attributeFilter: ['data-font-size']
      })
    }
  }

  function onWindowResize() {
    scheduleMeasure()
  }

  /**
   * 表格可能延迟渲染（例如列表区用 `v-if="page"` 等数据到位后才挂载 el-table）。
   * 挂载那一刻 tableRef 还是 null，setupObservers 直接返回，之后就再也没人重试 ——
   * 结果 max-height 永远停留在 minHeight（表格不铺满高度）。
   * 这里监听 tableRef，一旦拿到实例就重新测量并挂上观察器。
   */
  watch(
    () => options.tableRef?.value,
    (instance) => {
      if (!instance) return
      setupObservers()
      measure()
    },
    { flush: 'post' }
  )

  onMounted(() => {
    // 表格可能尚未渲染完成，先测一轮，延后再测一轮
    measure()
    setupObservers()
    requestAnimationFrame(() => {
      setupObservers()
      measure()
    })
    // 兜底：字体 / 数据加载等异步变化可能在两帧之后才稳定，
    // 再补一次测量，保证首屏高度正确。
    setTimeout(() => {
      setupObservers()
      measure()
    }, 300)
    window.addEventListener('resize', onWindowResize, { passive: true })
  })

  onBeforeUnmount(() => {
    hostResizeObserver?.disconnect()
    hostResizeObserver = undefined
    containerResizeObserver?.disconnect()
    containerResizeObserver = undefined
    tableResizeObserver?.disconnect()
    tableResizeObserver = undefined
    fontSizeObserver?.disconnect()
    fontSizeObserver = undefined
    observedHost = null
    observedContainer = null
    observedTable = null
    if (frame) {
      cancelAnimationFrame(frame)
      frame = 0
    }
    window.removeEventListener('resize', onWindowResize)
  })

  return reactive({
    /** 表格 max-height（px），绑定到 el-table 的 :max-height */
    maxHeight,
    /** 立即重新测量 */
    measure
  })
}
