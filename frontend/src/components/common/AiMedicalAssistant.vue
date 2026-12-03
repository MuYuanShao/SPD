<script setup lang="ts">
import { chatWithAi } from '../../api/aiAssistant'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  BarChart3,
  Boxes,
  ChevronRight,
  GripVertical,
  Image,
  Minus,
  Pause,
  ScanLine,
  Search,
  Send,
  Sparkles,
  Square,
  Stethoscope,
  X
} from '@lucide/vue'
import {
  assistantQuickActions,
  assistantReplyForPrompt,
  type AssistantActionKey,
  type AssistantReply
} from '../../config/aiMedicalAssistant'

interface ConversationMessage {
  id: number
  role: 'user' | 'assistant'
  text?: string
  time?: string
  image?: string
  failed?: boolean
  reply?: AssistantReply
}

interface DragState {
  pointerId: number
  // 指针按下时的坐标。
  startClientX: number
  startClientY: number
  // 【抓取偏移】指针按下点相对于元素左上角的距离。
  //   拖动时目标位置 = 指针位置 - 抓取偏移，
  //   这样元素会严格跟随指针（1:1），不会把左上角吸附到光标上。
  grabOffsetX: number
  grabOffsetY: number
  // 拖动开始时元素的基准位置（不含避让偏移）。
  startLeft: number
  startTop: number
  // 上一帧落定的锚点位置，用来判断分页避让的修正方向（保持连续）。
  lastAnchorTop: number
  rectWidth: number
  rectHeight: number
  target: HTMLElement
  kind: 'fab' | 'panel'
  // Whether the pointer has moved past the drag threshold.
  started: boolean
  // Whether the synthetic click event should be suppressed (true after a real drag).
  suppressClick: boolean
  // Optional callback fired once the user crosses the drag threshold.
  onActivate?: () => void
  // Optional callback fired after a drag finishes (whether dragged or not).
  onAfter?: (state: { dragged: boolean }) => void
}

const PANEL_WIDTH = 420
const PANEL_GAP = 18
// Top app-navbar is sticky with z-index: 100 and 56px tall. The assistant panel
// must stay clear of it so its header isn't covered, and the drag clamp must
// never let the panel slide above this offset. If the layout changes the
// topnav height, update this constant to match.
const TOPNAV_HEIGHT = 56
const TOPNAV_OFFSET = TOPNAV_HEIGHT + PANEL_GAP
const STORAGE_KEY = 'spd-ai-assistant-position'
// 悬浮球与分页控件之间要保留的间隙（像素）。
const FAB_DODGE_GAP = 10
// 参与「避让」计算的分页容器选择器：
//   .md-pagination         —— 标准页分页条（内部是 Element Plus 的 el-pagination）
//   .hospital-pagination   —— 统一列表分页条
//   .el-pagination         —— 卡片内直接渲染的 Element Plus 分页
// 这里只读取它们的矩形做重叠判定，**不修改**它们的任何样式，
// 因此分页条的位置永远只由列表本身决定（静态布局）。
const PAGINATION_SELECTORS = ['.md-pagination', '.hospital-pagination', '.el-pagination']

const router = useRouter()
const open = ref(false)
const prompt = ref('')
const messageList = ref<HTMLElement | null>(null)
let nextMessageId = 4

const fabPosition = ref<{ left: number; top: number } | null>(null)
const panelPosition = ref<{ left: number; top: number; width: number; height: number } | null>(null)
const activeDrag = ref<DragState | null>(null)

/**
 * 悬浮球的「避让偏移」。
 *
 * 分页条的布局必须是静态的（不能跟着悬浮球重排），
 * 所以当悬浮球压到分页控件上时，由悬浮球自己让开。
 * 这里把让开量记成一个**渲染偏移**，而不是改写 fabPosition：
 *   - fabPosition 仍然是用户选定的锚点（会被持久化）；
 *   - 偏移只影响这一次渲染，用户下次拖动时重新计算。
 * 这样拖拽不会和避让互相打架（不会出现「拖下去又被顶上来」的抖动）。
 */
const fabDodgeOffset = ref(0)

const fabStyle = computed(() => {
  const pos = fabPosition.value
  if (!pos) return undefined
  return {
    left: `${pos.left}px`,
    top: `${pos.top + fabDodgeOffset.value}px`,
    right: 'auto',
    bottom: 'auto'
  } as Record<string, string>
})

const panelStyle = computed(() => {
  const pos = panelPosition.value
  if (!pos) return undefined
  return {
    left: `${pos.left}px`,
    top: `${pos.top}px`,
    width: `${pos.width}px`,
    height: `${pos.height}px`,
    right: 'auto',
    bottom: 'auto'
  } as Record<string, string>
})

function loadStoredPosition(): void {
  if (typeof window === 'undefined') return
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY)
    if (!raw) return
    const parsed = JSON.parse(raw) as {
      fab?: { left: number; top: number }
      panel?: { left: number; top: number; width: number; height: number }
    }
    if (parsed.fab && Number.isFinite(parsed.fab.left) && Number.isFinite(parsed.fab.top)) {
      fabPosition.value = parsed.fab
    }
    if (
      parsed.panel &&
      Number.isFinite(parsed.panel.left) &&
      Number.isFinite(parsed.panel.top) &&
      Number.isFinite(parsed.panel.width) &&
      Number.isFinite(parsed.panel.height)
    ) {
      panelPosition.value = parsed.panel
    }
  } catch {
    // ignore corrupted storage
  }
}

function persistPosition(): void {
  if (typeof window === 'undefined') return
  try {
    window.localStorage.setItem(
      STORAGE_KEY,
      JSON.stringify({ fab: fabPosition.value, panel: panelPosition.value })
    )
  } catch {
    // ignore quota errors
  }
}

function getViewportBounds() {
  if (typeof window === 'undefined') return { width: 1024, height: 768 }
  return { width: window.innerWidth, height: window.innerHeight }
}

function getElementRect(target: HTMLElement) {
  const rect = target.getBoundingClientRect()
  return { left: rect.left, top: rect.top, width: rect.width, height: rect.height }
}

/**
 * 读取页面上所有可见的分页控件矩形。
 *
 * 覆盖全站三种分页形态：
 *   .md-pagination        标准页分页条（内部是 Element Plus 的 el-pagination）
 *   .hospital-pagination  统一列表分页条
 *   .el-pagination        卡片内直接渲染的 Element Plus 分页
 */
function collectPaginationRects(): DOMRect[] {
  if (typeof document === 'undefined') return []
  const rects: DOMRect[] = []
  const seen = new Set<Element>()
  for (const selector of PAGINATION_SELECTORS) {
    document.querySelectorAll(selector).forEach((el) => {
      if (seen.has(el)) return
      seen.add(el)
      const rect = el.getBoundingClientRect()
      // 不可见 / 没有尺寸的（例如 v-if 未渲染、display:none）直接忽略
      if (rect.width <= 0 || rect.height <= 0) return
      const style = window.getComputedStyle(el)
      if (style.visibility === 'hidden' || style.display === 'none') return
      rects.push(rect)
    })
  }
  return rects
}

/**
 * 悬浮球相对分页条的**连续避让量**。
 *
 * 【为什么必须是「连续」的】
 * ------------------------------------------------------------------
 * 渲染位置 = 锚点 + 避让偏移。
 * 如果避让偏移随锚点一起变（例如「偏移 = 固定目标位置 - 锚点」），
 * 渲染位置就会被吸附到某个绝对坐标上：指针继续动，元素却不动，
 * 指针↔元素不再 1:1 —— 这正是旧实现「点一下跳很远 / 拖起来发飘」的根源。
 *
 * 【连续的定义】
 * ------------------------------------------------------------------
 * 这里把避让量定义成「锚点矩形侵入分页带的深度」：
 *   锚点矩形完全在分页带上方 → 避让量 0
 *   锚点矩形陷入分页带 d 像素 → 避让量 -d（向上让出 d 像素）
 *   锚点矩形完全在分页带下方 → 避让量 0
 * 它关于锚点位置是分段线性的，因此**连续**（没有跳变），
 * 只是在边界处斜率会变（贴着分页带上沿滑动会「顶住」，
 * 这正是期望的物理手感）。
 *
 * 【为什么不写进锚点】
 * ------------------------------------------------------------------
 * 避让量是**渲染量**：它不属于用户选定的位置，
 * 既不写进 fabPosition，也不写进 localStorage。
 * 锚点始终是「用户想放的位置」，避让只负责「别压住分页条」。
 *
 * @returns 避让量（<= 0，表示需要向上让出的像素数）
 */
function computeFabDodgeAmount(anchorTop: number, height: number, anchorLeft: number, width: number): number {
  const paginationRects = collectPaginationRects()
  if (!paginationRects.length) return 0

  // 只处理与悬浮球「横向有交集」的分页条：
  // 分页条在左侧、悬浮球在右侧时本来就不冲突，没必要挪。
  const overlapping = paginationRects.filter(
    r =>
      anchorLeft < r.right + FAB_DODGE_GAP &&
      anchorLeft + width + FAB_DODGE_GAP > r.left
  )
  if (!overlapping.length) return 0

  const barTop = Math.min(...overlapping.map(r => r.top))
  const barBottom = Math.max(...overlapping.map(r => r.bottom))

  // 【整像素化】
  // 分页条的几何可能带半像素（例如 top = 800.5），
  // 而列表重新渲染时又可能变成 800。若直接用原始值算避让，
  // 锚点就会在 733 / 733.5 之间来回跳，表现为刷新后位置漂移半像素。
  // 这里统一取整到整像素，让避让结果与亚像素抖动无关。
  const safeTop = Math.floor(barTop - height - FAB_DODGE_GAP - 1)
  const safeBottom = Math.ceil(barBottom + FAB_DODGE_GAP + 1)

  // 锚点矩形底边已经在分页带上沿之上 → 不需要避让
  if (anchorTop + height <= safeTop) return 0
  // 锚点矩形顶边已经在分页带下沿之下 → 不需要避让
  if (anchorTop >= safeBottom) return 0

  // 陷进了分页带 → 向上让出侵入深度。
  // 这里用「投影」而不是「吸附到固定目标」：
  // 投影是连续的（越界越深、让得越多），不会让渲染位置跳变。
  if (anchorTop > safeTop) return safeTop - anchorTop
  if (anchorTop < safeBottom) return safeBottom - anchorTop
  return 0
}

/**
 * 把悬浮球的**锚点**约束到「渲染后不压住分页条」的范围。
 *
 * 【为什么还需要这一层】
 * ------------------------------------------------------------------
 * 避让偏移 fabDodgeOffset 在拖动过程中必须保持**恒定**：
 * 只有恒定，「渲染位置 = 锚点 + 偏移」才会与指针保持 1:1 对应，
 * 拖拽才不会发飘、松手也不会跳变（这正是本次修复的核心）。
 *
 * 偏移恒定的前提下，「不压住分页条」这件事就只能由**锚点**来保证：
 * 若允许锚点落进分页带，恒定偏移就挡不住覆盖。
 *
 * 所以这里把锚点投影到安全范围（分页带上方或下方）。
 * 投影是连续的：贴着分页带上沿滑动时，锚点会被「顶住」，
 * 悬浮球沿着分页条边缘走 —— 正好是期望的物理手感，
 * 而且不会出现「跳一下」。
 *
 * @param offset 拖动期间保持恒定的渲染偏移
 * @param previousTop 上一帧的锚点位置，用来判断是从上方还是下方进入分页带，
 *        保证修正方向连续（不会在穿越分页带时突然换边）。
 */
function clampFabAnchorAwayFromPagination(
  pos: { left: number; top: number },
  width: number,
  height: number,
  offset: number,
  previousTop?: number
): { left: number; top: number } {
  const paginationRects = collectPaginationRects()
  if (!paginationRects.length) return pos

  const overlapping = paginationRects.filter(
    r =>
      pos.left < r.right + FAB_DODGE_GAP &&
      pos.left + width + FAB_DODGE_GAP > r.left
  )
  if (!overlapping.length) return pos

  const barTop = Math.min(...overlapping.map(r => r.top))
  const barBottom = Math.max(...overlapping.map(r => r.bottom))
  // 【整像素化】
  // 与 computeFabDodgeAmount() 保持一致：分页条的几何可能带半像素，
  // 列表重渲染时又会变。这里统一取整，避让结果就与亚像素抖动无关，
  // 刷新后位置不会再漂移半像素。
  const safeTop = Math.floor(barTop - height - FAB_DODGE_GAP - 1)
  const safeBottom = Math.ceil(barBottom + FAB_DODGE_GAP + 1)

  // 渲染位置（锚点 + 恒定偏移）与分页带的关系
  const renderedTop = pos.top + offset
  const renderedBottom = renderedTop + height

  // 渲染矩形完整地在分页带上方 → 无需修正
  if (renderedBottom <= safeTop) return pos
  // 渲染矩形完整地在分页带下方 → 无需修正
  if (renderedTop >= safeBottom) return pos

  // 渲染矩形压住了分页带 → 把锚点推出去。
  // 优先推到分页带上方（与原避让策略一致），上方放不下才放下方。
  const { height: vh } = getViewportBounds()
  const minTop = PANEL_GAP
  const maxTop = Math.max(minTop, vh - height - PANEL_GAP)
  const aboveAnchorTop = safeTop - offset
  const belowAnchorTop = safeBottom - offset

  // 【修正方向要连续】
  // 上一帧已经在分页带上方 → 继续往上推（悬浮球沿着分页带上沿滑）；
  // 上一帧已经在分页带下方 → 继续往下推。
  // 这样从上方拖进来时被顶在上沿、从下方拖进来时被顶在下沿，
  // 不会出现「穿过分页带时突然换边」的跳变。
  let targetTop: number
  if (previousTop !== undefined) {
    const previousRendered = previousTop + offset
    if (previousRendered + height <= barTop + FAB_DODGE_GAP) {
      targetTop = aboveAnchorTop
    } else if (previousRendered >= barBottom - FAB_DODGE_GAP) {
      targetTop = belowAnchorTop
    } else {
      targetTop = aboveAnchorTop
    }
  } else {
    targetTop = aboveAnchorTop
  }
  if (targetTop < minTop) targetTop = belowAnchorTop
  const clampedTop = Math.min(Math.max(targetTop, minTop), maxTop)
  return { left: pos.left, top: clampedTop }
}

/**
 * 拖动过程中的「保位移」投影。
 *
 * 拖动时指针位移是权威的，投影只能决定「往哪个方向让开」，
 * 不能改变「移动了多少」。这里把锚点相对拖动起点的**位移**原样保留，
 * 只在需要避让时整体平移，不吞掉任何位移。
 *
 * @param startAnchorTop 拖动起点的锚点位置
 * @param anchorTop 当前算出的锚点位置（已被投影移动过）
 * @param safeTop 投影后的安全锚点位置
 */
function preserveDragDelta(
  startAnchorTop: number,
  anchorTop: number,
  safeTop: number
): number {
  // 当前锚点若已经安全 → 原样保留（位移不动）
  if (anchorTop <= safeTop) return anchorTop
  // 否则整体平移到安全位置，但**保留位移**：
  // 位移 = anchorTop - startAnchorTop，平移后仍然是这个位移。
  return safeTop + (anchorTop - startAnchorTop)
}

/**
 * 让悬浮球避开分页控件（「下一页」点不到的问题）。
 *
 * 【为什么不再让分页条让位】
 * ------------------------------------------------------------------
 * 旧实现把悬浮球的占位写进 :root 的 --spd-ai-fab-reserved-space，
 * 分页条据此增加右内边距。分页条因此是**跟着悬浮球实时重排**的：
 * 用户拖动悬浮球时「上一页 / 下一页 / 跳至」整组控件会在页面上左右滑动。
 * 分页条的布局必须是静态的 —— 控件位置只能由列表本身决定。
 *
 * 【现在的做法：悬浮球单方面避让】
 * ------------------------------------------------------------------
 * 悬浮球仍然可拖动，但每次落位后都会检查自己是否压住了某个分页控件；
 * 如果压住了，就把悬浮球**竖直方向**挪到分页控件的上方（留出间隙），
 * 而不是让分页控件移动。这样：
 *   - 分页条的位置永远不变（静态布局）；
 *   - 「下一页」永远可点、不会被悬浮球盖住；
 *   - 悬浮球仍然可以拖到任意位置、位置仍然持久化。
 *
 * 【避让在「锚点」层面完成，偏移只是残余渲染量】
 * ------------------------------------------------------------------
 * 渲染位置 = 锚点 + fabDodgeOffset。
 * 只要 fabDodgeOffset 在拖动过程中会变，渲染位置就不再与指针 1:1 对应
 * （这正是旧实现「点一下跳很远 / 拖起来发飘」的根源）。
 *
 * 所以这里采用两级策略：
 *   1) **锚点投影（主力）**：把锚点推到分页带之外，
 *      投影是连续的 —— 贴着分页带上沿滑动时悬浮球会被「顶住」，
 *      沿着分页条边缘走，不会跳变；
 *   2) **残余渲染偏移（兜底）**：只有当锚点投影后仍然压住分页条
 *      （例如上方/下方都放不下）才用渲染偏移补救。
 *      正常情况下这个偏移是 0，因此拖动全程渲染位置严格跟随指针。
 *
 * @param anchor 传入/传出锚点；投影后的锚点会被写回
 */
function dodgePaginationControls(
  anchor?: { left: number; top: number },
  previousTop?: number
): void {
  const fab = fabRef.value
  if (!fab || open.value) return
  const pos = anchor ?? fabPosition.value
  if (!pos) return

  const domRect = fab.getBoundingClientRect()
  if (domRect.width <= 0 || domRect.height <= 0) return
  const width = domRect.width
  const height = domRect.height

  // 【第一步：锚点投影】把锚点推到分页带之外
  const projected = clampFabAnchorAwayFromPagination(pos, width, height, 0, previousTop)
  if (anchor) {
    anchor.left = projected.left
    anchor.top = projected.top
  } else if (fabPosition.value) {
    // 投影改变了锚点 → 写回并持久化，
    // 这样刷新后恢复的是同一个位置（不会出现半像素的漂移）。
    if (projected.top !== fabPosition.value.top || projected.left !== fabPosition.value.left) {
      fabPosition.value = projected
      persistPosition()
    }
  }

  // 【第二步：残余渲染偏移】投影后仍压住分页条时才需要
  // 投影成功时这个偏移恒为 0，渲染位置就等于锚点 —— 与指针严格 1:1。
  fabDodgeOffset.value = computeFabDodgeAmount(projected.top, height, projected.left, width)
}

function ensureFabPosition(): { left: number; top: number } {
  if (fabPosition.value) {
    const { width, height } = getElementRect(fabRef.value!)
    // 已存位置：夹紧后写回，保证锚点与视口一致
    // （避让偏移是独立的渲染偏移，不参与这里的计算）
    fabPosition.value = clampPosition(fabPosition.value, width, height, 'fab')
    return fabPosition.value
  }
  if (fabRef.value) {
    const rect = getElementRect(fabRef.value)
    fabPosition.value = clampPosition({ left: rect.left, top: rect.top }, rect.width, rect.height, 'fab')
  } else {
    const { width, height } = getViewportBounds()
    fabPosition.value = clampPosition({ left: width - 220, top: height - 88 }, 200, 56, 'fab')
  }
  persistPosition()
  return fabPosition.value!
}

function ensurePanelPosition(): { left: number; top: number; width: number; height: number } {
  const { width: vw, height: vh } = getViewportBounds()
  const availableHeight = Math.max(360, vh - TOPNAV_OFFSET - PANEL_GAP)
  const width = Math.min(PANEL_WIDTH, vw - PANEL_GAP * 2)
  const height = availableHeight
  if (panelPosition.value) {
    panelPosition.value = clampPosition(panelPosition.value, width, height, 'panel')
  } else {
    panelPosition.value = clampPosition(
      { left: vw - width - PANEL_GAP, top: TOPNAV_OFFSET, width, height },
      width,
      height,
      'panel'
    )
  }
  persistPosition()
  return panelPosition.value!
}

function clampPosition<T extends { left: number; top: number; width?: number; height?: number }>(
  pos: T,
  width: number,
  height: number,
  kind: 'fab' | 'panel'
): T {
  const { width: vw, height: vh } = getViewportBounds()
  const w = kind === 'panel' ? width : Math.min(width, vw - PANEL_GAP * 2)
  const h = kind === 'panel' ? height : Math.min(height, vh - TOPNAV_OFFSET - PANEL_GAP)
  const maxLeft = Math.max(PANEL_GAP, vw - w - PANEL_GAP)
  const maxTop = Math.max(TOPNAV_OFFSET, vh - h - PANEL_GAP)
  const minTop = kind === 'panel' ? TOPNAV_OFFSET : PANEL_GAP
  const left = Math.min(Math.max(pos.left, PANEL_GAP), maxLeft)
  const top = Math.min(Math.max(pos.top, minTop), maxTop)
  return { ...pos, left, top, width: w, height: h } as T
}

const fabRef = ref<HTMLElement | null>(null)
const panelRef = ref<HTMLElement | null>(null)

const DRAG_THRESHOLD_PX = 5

/**
 * 当前活动的拖拽清理函数。
 *
 * 【为什么要单独跟踪】
 * beginDrag 每次都会往 window 上挂 pointermove / pointerup / pointercancel。
 * 如果不保证「同一时刻只有一组监听器」，后一次拖拽会叠加在前一次之上，
 * 一次物理移动会被应用多次 —— 表现就是「点一下就飘出去很远」。
 * 这里用一个模块级变量持有上一组监听器的清理函数：
 *   - 新的拖拽开始前先调用它，把上一组摘干净；
 *   - 组件卸载时也调用它，确保不会泄漏。
 */
let dragCleanup: (() => void) | null = null

function beginDrag(
  event: PointerEvent,
  kind: 'fab' | 'panel',
  options: { onAfter?: DragState['onAfter'] } = {}
) {
  if (event.button !== undefined && event.button !== 0) return
  // 只处理主键（鼠标左键 / 触屏主指针）。
  if (event.isPrimary === false) return

  const target = kind === 'fab' ? fabRef.value : panelRef.value
  if (!target) return

  // 【同一时刻只允许一个拖拽】
  // 如果已经有拖拽在进行，先把它收尾（摘掉旧监听器），
  // 否则两组监听器会同时响应同一次物理移动，导致位移被累加。
  if (dragCleanup) {
    dragCleanup()
    dragCleanup = null
  }

  // 【拖拽基准 = 锚点，不是渲染位置】
  // ------------------------------------------------------------------
  // 悬浮球的渲染位置 = 锚点(fabPosition) + 避让偏移(fabDodgeOffset)。
  // 避让偏移是**纯渲染量**：它把悬浮球抬到分页条上方，但不属于用户
  // 选定的位置，既不写进 fabPosition，也不写进 localStorage。
  //
  // 【旧实现的 Bug（点一下就跳很远）】
  // 旧实现先把 fabDodgeOffset 清零，再立刻 getBoundingClientRect()。
  // 但 Vue 的 DOM 更新是异步的，此刻元素**仍然渲染在旧偏移的位置**，
  // 于是量到的 rect.top = 锚点 + 旧偏移，
  // 再用「指针 - 抓取偏移」反推锚点，就会把整段避让偏移一次性
  // 写进锚点 —— 按下的瞬间悬浮球就跳了「一整段偏移」（实测 13.5px）。
  // 而拖动中再次调用 dodgePaginationControls() 又会让偏移变一次，
  // 指针与元素就不再是 1:1 关系（Bug B），拖拽手感发飘。
  //
  // 【现在的做法：增量式（delta-based）拖拽】
  // 只跟踪「指针相对按下点的位移」，再把这个位移加到**锚点**上：
  //   锚点 = 起始锚点 + 指针位移
  // 避让偏移是渲染量，天然不参与锚点计算，
  // 因此它既不会污染锚点，也不会在拖动中改变指针↔元素的关系。
  // 渲染位置 = 锚点 + 偏移，仍然严格跟随指针（1:1）。
  const rect = getElementRect(target)
  let startAnchor =
    kind === 'fab'
      ? (fabPosition.value ?? { left: rect.left, top: rect.top })
      : (panelPosition.value ?? { left: rect.left, top: rect.top })
  // 【拖动起点先做一次投影】
  // 若拖动起点就落在分页带里，第一帧的投影会把锚点整体挪走，
  // 表现为「按下后第一步就偏了一段」。所以在按下瞬间先把锚点投影到
  // 安全位置，让拖动从安全位置出发，后续每一步只保留位移。
  if (kind === 'fab') {
    const projected = clampFabAnchorAwayFromPagination(
      { left: startAnchor.left, top: startAnchor.top },
      rect.width,
      rect.height,
      fabDodgeOffset.value
    )
    if (projected.top !== startAnchor.top || projected.left !== startAnchor.left) {
      startAnchor = projected
      fabPosition.value = { left: projected.left, top: projected.top }
    }
  }
  // 【拖动期间冻结的渲染偏移】
  // 避让偏移是渲染量。为了让「渲染位置 = 锚点 + 偏移」与指针保持 1:1，
  // 偏移在整个拖动过程中必须**恒定**。
  // 因此这里在按下瞬间把它固定下来，拖动中不再重算
  // （旧实现每次 pointermove 都重算，偏移一变，指针↔元素就失去 1:1）。
  // 「不压住分页条」改由 dodgePaginationControls() 在锚点层面保证。
  const frozenDodgeOffset = kind === 'fab' ? fabDodgeOffset.value : 0
  const state: DragState = {
    pointerId: event.pointerId,
    startClientX: event.clientX,
    startClientY: event.clientY,
    // 【抓取偏移】指针按下点 - 元素左上角。
    // 拖动时位置 = 指针 - 偏移，元素严格跟随指针，不会吸附到光标。
    grabOffsetX: event.clientX - rect.left,
    grabOffsetY: event.clientY - rect.top,
    startLeft: startAnchor.left,
    startTop: startAnchor.top,
    lastAnchorTop: startAnchor.top,
    rectWidth: rect.width,
    rectHeight: rect.height,
    target,
    kind,
    started: false,
    suppressClick: false,
    onAfter: options.onAfter
  }
  activeDrag.value = state

  // Try to capture the pointer on the target so we keep getting pointermove
  // even if the cursor briefly leaves the element (e.g. over a child button).
  try {
    target.setPointerCapture(event.pointerId)
  } catch {
    // setPointerCapture is not available for every element; fall back to window listeners below.
  }

  // Note: we intentionally do NOT call event.preventDefault() on pointerdown.
  // That would prevent the button from being focusable / cancel touch scrolling
  // in odd ways. Instead, we suppress the synthetic click later on pointerup
  // (only when an actual drag happened) by calling upEvent.preventDefault().

  // 【rAF 批处理】pointermove 的触发频率可能远高于渲染帧率。
  // 这里把最后一次指针位置记下来，在下一帧统一应用一次，
  // 既避免高频写状态造成掉帧，也让「指针 → 位置」的换算只做一次。
  let pendingX = event.clientX
  let pendingY = event.clientY
  let hasPendingMove = false
  let rafId = 0

  const applyMove = (clientX: number, clientY: number) => {
    const dx = clientX - state.startClientX
    const dy = clientY - state.startClientY
    if (!state.started) {
      // 【拖拽阈值】必须先移动超过阈值才算拖拽。
      // 阈值以下直接忽略：不移动、不改位置、不触发点击抑制。
      if (Math.abs(dx) < DRAG_THRESHOLD_PX && Math.abs(dy) < DRAG_THRESHOLD_PX) {
        return
      }
      state.started = true
      state.suppressClick = true
    }

    // 【跟随指针】锚点 = 起始锚点 + 指针位移。
    // 用增量而不是「指针 - 抓取偏移」反推，避让偏移就不会污染锚点，
    // 拖动中偏移怎么变都不会让指针与元素失去 1:1 的关系。
    const nextLeft = state.startLeft + dx
    const nextTop = state.startTop + dy

    if (state.kind === 'fab') {
      // 悬浮球的「锚点」是持久化的用户位置，不含避让偏移。
      // 避让偏移是独立的渲染偏移，不能混进锚点，
      // 否则下一次拖拽会把偏移当成基准，用户就会「跳一格」。
      //
      // 【锚点投影 + 恒定渲染偏移】
      // dodgePaginationControls() 会把锚点投影到分页带之外（连续修正），
      // 并把渲染偏移收敛到 0（只有兜底情况才非 0）。
      // 因为偏移在拖动期间保持恒定，
      // 渲染位置 = 锚点 + 恒定偏移 = 起始渲染位置 + 指针位移，
      // 与指针严格 1:1，不会有跳变，也不会发飘。
      const clamped = clampPosition(
        { left: nextLeft, top: nextTop },
        state.rectWidth,
        state.rectHeight,
        'fab'
      )
      const anchor = { left: clamped.left, top: clamped.top }
      dodgePaginationControls(anchor, state.lastAnchorTop)
      // 把被投影吃掉的位移补回来（只在锚点被推离原位时生效）。
      if (anchor.top !== clamped.top) {
        anchor.top = preserveDragDelta(state.startTop, clamped.top, anchor.top)
      }
      fabPosition.value = { left: anchor.left, top: anchor.top }
      state.lastAnchorTop = anchor.top
      // 拖动期间渲染偏移保持不变（正常为 0）。
      fabDodgeOffset.value = frozenDodgeOffset
    } else {
      panelPosition.value = clampPosition(
        {
          left: nextLeft,
          top: nextTop,
          width: state.rectWidth,
          height: state.rectHeight
        },
        state.rectWidth,
        state.rectHeight,
        'panel'
      )
    }
  }

  const flushMove = () => {
    rafId = 0
    if (hasPendingMove) {
      hasPendingMove = false
      applyMove(pendingX, pendingY)
    }
  }

  const handleMove = (moveEvent: PointerEvent) => {
    if (moveEvent.pointerId !== state.pointerId) return
    pendingX = moveEvent.clientX
    pendingY = moveEvent.clientY
    hasPendingMove = true
    if (!rafId) {
      rafId = requestAnimationFrame(flushMove)
    }
  }

  const handleUp = (upEvent: PointerEvent) => {
    if (upEvent.pointerId !== state.pointerId) return
    // 指针抬起前先把最后一帧的位置应用掉，避免「松手时少走一段」。
    if (rafId) {
      cancelAnimationFrame(rafId)
      flushMove()
    }
    teardown()
    try {
      state.target.releasePointerCapture(state.pointerId)
    } catch {
      // ignore
    }
    if (activeDrag.value?.pointerId === state.pointerId) {
      activeDrag.value = null
    }
    if (state.suppressClick) {
      upEvent.preventDefault()
      upEvent.stopPropagation()
      persistPosition()
    }
    state.onAfter?.({ dragged: state.started })
  }

  const teardown = () => {
    if (rafId) {
      cancelAnimationFrame(rafId)
      rafId = 0
    }
    hasPendingMove = false
    window.removeEventListener('pointermove', handleMove)
    window.removeEventListener('pointerup', handleUp)
    window.removeEventListener('pointercancel', handleUp)
    if (dragCleanup === teardown) dragCleanup = null
  }
  dragCleanup = teardown

  window.addEventListener('pointermove', handleMove)
  window.addEventListener('pointerup', handleUp)
  window.addEventListener('pointercancel', handleUp)
}

function handleWindowResize() {
  if (fabPosition.value && fabRef.value) {
    const rect = getElementRect(fabRef.value)
    fabPosition.value = clampPosition(fabPosition.value, rect.width, rect.height, 'fab')
  }
  if (panelPosition.value && panelRef.value) {
    const rect = getElementRect(panelRef.value)
    panelPosition.value = clampPosition(panelPosition.value, rect.width, rect.height, 'panel')
  }
  // 视口尺寸变了，悬浮球与分页条的相对位置也变了，重新避让
  dodgePaginationControls()
}

function onFabPointerDown(event: PointerEvent) {
  // If the user actually drags, beginDrag will suppress the synthetic click and
  // call onAfter({ dragged: true }). On a non-drag click, open the panel here.
  beginDrag(event, 'fab', {
    onAfter: ({ dragged }) => {
      if (!dragged) openAssistant()
    }
  })
}

const actionIcons = {
  inventory: Search,
  consumption: BarChart3,
  replenishment: Boxes,
  udi: ScanLine
}
const quickActions = assistantQuickActions.map(action => ({ ...action, icon: actionIcons[action.key] }))

const messages = ref<ConversationMessage[]>([])
const busy = ref(false)
const isGenerating = ref(false)
const selectedImage = ref('')
const imageError = ref('')
const uploadInputRef = ref<HTMLInputElement | null>(null)
const promptRef = ref<HTMLTextAreaElement | null>(null)
let abortController: AbortController | null = null

// Mirrors the 豆包 / ChatGPT composer: the textarea auto-grows with the
// user's typing up to MAX_TEXTAREA_HEIGHT and shrinks back on delete.
const MAX_TEXTAREA_HEIGHT = 220

function autoResizeTextarea() {
  const el = promptRef.value
  if (!el) return
  // Reset to 0 so shrink works; then measure scrollHeight and clamp.
  el.style.height = '0px'
  const next = Math.min(el.scrollHeight, MAX_TEXTAREA_HEIGHT)
  el.style.height = `${next}px`
  el.style.overflowY = el.scrollHeight > MAX_TEXTAREA_HEIGHT ? 'auto' : 'hidden'
}

watch(prompt, () => autoResizeTextarea())

async function selectImage(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  imageError.value = ''
  if (!['image/png', 'image/jpeg', 'image/webp'].includes(file.type) || file.size > 2 * 1024 * 1024) {
    imageError.value = '请选择不超过2MB的PNG、JPEG或WebP图片'
    return
  }
  try {
    selectedImage.value = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result))
      reader.onerror = reject
      reader.readAsDataURL(file)
    })
  } catch {
    imageError.value = '图片读取失败，请重新选择'
  }
}

function currentTime() {
  return new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false }).format(new Date())
}

function scrollToLatest() {
  void nextTick(() => {
    if (messageList.value) {
      messageList.value.scrollTop = messageList.value.scrollHeight
    }
  })
}

function openAssistant() {
  open.value = true
  // Make sure the panel has a usable starting position before mount.
  void nextTick(() => {
    if (panelRef.value) {
      ensurePanelPosition()
      scrollToLatest()
    }
  })
}

function closeAssistant() {
  open.value = false
}

async function submitPrompt(value = prompt.value) {
  const normalized = value.trim() || (selectedImage.value ? '请识别这张图片中的耗材信息。' : '')
  if (!normalized || busy.value) return
  const image = selectedImage.value || undefined
  messages.value.push({ id: nextMessageId++, role: 'user', text: normalized, image, time: currentTime() })
  prompt.value = ''
  selectedImage.value = ''
  // Reset textarea to its initial rows after sending — autoResizeTextarea
  // will be triggered by the `watch(prompt, ...)` above.
  busy.value = true
  isGenerating.value = true
  scrollToLatest()
  abortController = new AbortController()
  try {
    const history = messages.value.filter(message => message.text && !message.failed).slice(-20)
    // Keep recent image context within the backend's three-image limit.
    let imageCount = 0
    const payload = history.slice().reverse().map(message => ({
      role: message.role,
      text: message.text!,
      image: message.image && ++imageCount <= 3 ? message.image : undefined
    })).reverse()
    const response = await chatWithAi(payload, { signal: abortController.signal })
    const guidance = assistantReplyForPrompt(normalized)
    messages.value.push({ id: nextMessageId++, role: 'assistant', text: response.text,
      reply: guidance.actionRoute ? { ...guidance, title: '', lines: [] } : undefined })
  } catch (error) {
    // Ignore AbortError — it means the user cancelled intentionally.
    if (error instanceof Error && (error.name === 'CanceledError' || error.name === 'AbortError')) return
    messages.value.push({ id: nextMessageId++, role: 'assistant', failed: true,
      text: error instanceof Error ? error.message : 'AI服务暂时不可用，请重试' })
    prompt.value = normalized
    selectedImage.value = image || ''
  } finally {
    busy.value = false
    isGenerating.value = false
    abortController = null
    scrollToLatest()
  }
}

function stopGeneration() {
  if (abortController) {
    abortController.abort()
  }
}

function runQuickAction(_key: AssistantActionKey, label: string) {
  void submitPrompt(label)
}

function navigateTo(route?: string) {
  if (!route) return
  closeAssistant()
  void router.push(route)
}

function handleKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && open.value) closeAssistant()
}

watch(open, isOpen => {
  if (isOpen) {
    void nextTick(() => {
      if (panelRef.value) ensurePanelPosition()
      scrollToLatest()
    })
  }
  // 面板展开时悬浮球隐藏（v-if），不需要避让；
  // 面板关闭时悬浮球会重新挂载，等 DOM 更新完成后再做一次避让，
  // 否则这一刻 fabRef 还是 null，避让判断拿不到悬浮球矩形。
  if (isOpen) {
    fabDodgeOffset.value = 0
    return
  }
  void nextTick(dodgePaginationControls)
})

/**
 * 页面布局变化后重新做一次避让。
 *
 * 【为什么需要监听 DOM】
 *   组件挂载时列表还没渲染出来，`.md-pagination` / `.hospital-pagination`
 *   根本不存在，此时算不出重叠，避让自然不生效；
 *   等列表异步加载完、分页条出现时，如果没有再触发一次，
 *   悬浮球就会停在分页条上面（把「下一页」盖住）。
 *   因此这里监听 body 的子树变化与尺寸变化，任何会改变分页条位置的
 *   布局变化（列表加载、筛选栏展开、窗口缩放）都会重新避让。
 */
let layoutObserver: MutationObserver | null = null
let layoutResizeObserver: ResizeObserver | null = null
let dodgeScheduled = false

function scheduleDodge() {
  if (dodgeScheduled) return
  dodgeScheduled = true
  requestAnimationFrame(() => {
    dodgeScheduled = false
    dodgePaginationControls()
  })
}

function startLayoutWatchers() {
  if (typeof document === 'undefined') return
  if (!layoutObserver) {
    layoutObserver = new MutationObserver(() => scheduleDodge())
    layoutObserver.observe(document.body, { childList: true, subtree: true, characterData: true })
  }
  if (!layoutResizeObserver && typeof ResizeObserver !== 'undefined') {
    layoutResizeObserver = new ResizeObserver(() => scheduleDodge())
    layoutResizeObserver.observe(document.body)
  }
}

function stopLayoutWatchers() {
  layoutObserver?.disconnect()
  layoutObserver = null
  layoutResizeObserver?.disconnect()
  layoutResizeObserver = null
}

onMounted(() => {
  loadStoredPosition()
  window.addEventListener('keydown', handleKeydown)
  window.addEventListener('resize', handleWindowResize)
  // Make sure FAB and panel stay inside the viewport after layout settles.
  if (fabRef.value) ensureFabPosition()
  // 布局稳定后再测一次，避免首帧尺寸尚未确定导致避让算错
  void nextTick(dodgePaginationControls)
  // 列表是异步加载的：分页条出现 / 位置变化时重新避让
  startLayoutWatchers()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('resize', handleWindowResize)
  stopLayoutWatchers()
  // Cancel any in-flight chat request so a pending server-side stream
  // does not survive panel unmount.
  abortController?.abort()
  // 摘掉可能还在生效的拖拽监听器，避免组件卸载后仍然响应指针事件。
  dragCleanup?.()
  dragCleanup = null
  // If a drag is still in progress when the component unmounts, drop the
  // reference.
  activeDrag.value = null
})
</script>

<template>
  <Teleport to="body">
    <button
      v-if="!open"
      ref="fabRef"
      class="ai-medical-fab is-draggable"
      type="button"
      :style="fabStyle"
      aria-label="打开AI医护助手（可拖拽移动）"
      @pointerdown="onFabPointerDown"
    >
      <span class="ai-medical-fab-icon">
        <Stethoscope :size="25" stroke-width="2.4" />
        <Sparkles :size="14" stroke-width="2.6" />
      </span>
      <span>AI医护助手</span>
    </button>

    <Transition name="ai-medical-drawer">
      <aside
        v-if="open"
        ref="panelRef"
        class="ai-medical-panel is-draggable"
        :style="panelStyle"
        role="dialog"
        aria-modal="false"
        aria-label="AI医护助手"
      >
        <header class="ai-medical-header">
          <button
            type="button"
            class="ai-medical-drag-handle"
            aria-label="拖拽移动AI医护助手窗口"
            @pointerdown="beginDrag($event, 'panel')"
          >
            <GripVertical :size="18" />
            <span class="ai-medical-drag-title">
              <strong>AI医护助手</strong>
              <span>院内SPD智能协作</span>
            </span>
          </button>
          <div class="ai-medical-window-actions">
            <button type="button" aria-label="最小化AI医护助手" @click="closeAssistant">
              <Minus :size="19" />
            </button>
            <button type="button" aria-label="关闭AI医护助手" @click="closeAssistant">
              <X :size="19" />
            </button>
          </div>
        </header>

        <div ref="messageList" class="ai-medical-content" aria-live="polite">
          <section class="ai-medical-welcome">
            <span class="ai-medical-avatar"><Sparkles :size="20" fill="currentColor" /></span>
            <strong>您好，我是您的AI医护助手</strong>
          </section>

          <div class="ai-medical-quick-grid" aria-label="快捷问题">
            <button
              v-for="action in quickActions"
              :key="action.key"
              type="button"
              :disabled="busy"
              @click="runQuickAction(action.key, action.label)"
            >
              <component :is="action.icon" :size="22" stroke-width="2.2" />
              <span>{{ action.label }}</span>
            </button>
          </div>

          <article v-for="message in messages" :key="message.id" class="ai-medical-message" :class="message.role">
            <template v-if="message.role === 'user'">
              <div class="ai-medical-user-bubble">
                <span class="ai-medical-user-icon"><Stethoscope :size="18" /></span>
                <p>{{ message.text }}</p>
                <img v-if="message.image" :src="message.image" class="ai-image-preview" alt="上传的耗材图片" />
              </div>
              <time>{{ message.time }}</time>
            </template>

            <template v-else>
              <div class="ai-medical-answer">
                <span class="ai-medical-avatar compact"><Sparkles :size="16" fill="currentColor" /></span>
                <div>
                  <p class="ai-response-text">{{ message.text }}</p>
                  <p v-if="message.reply?.title">{{ message.reply.title }}</p>
                  <ul v-if="message.reply?.lines.length">
                    <li v-for="line in message.reply.lines" :key="line">{{ line }}</li>
                  </ul>
                  <button
                    v-if="message.reply?.actionLabel"
                    class="ai-medical-link"
                    type="button"
                    @click="navigateTo(message.reply.actionRoute)"
                  >
                    {{ message.reply.actionLabel }}
                    <ChevronRight :size="16" />
                  </button>
                </div>
              </div>
            </template>
          </article>
          <p v-if="busy" role="status">正在识别和思考，请稍候…</p>
        </div>

        <footer class="ai-medical-composer">
          <div v-if="selectedImage" class="ai-image-pending">
            <img :src="selectedImage" class="ai-image-preview" alt="待发送图片" />
            <button type="button" class="ai-image-remove" @click="selectedImage = ''">移除</button>
          </div>
          <p v-if="imageError" role="alert" class="ai-image-error">{{ imageError }}</p>
          <div class="ai-medical-input-wrap" :class="{ 'is-generating': isGenerating }">
            <button type="button" class="ai-upload-btn" aria-label="上传耗材图片" :disabled="busy" @click="uploadInputRef?.click()">
              <Image :size="18" />
            </button>
            <input ref="uploadInputRef" type="file" class="ai-hidden-upload" accept="image/png,image/jpeg,image/webp" :disabled="busy" @change="selectImage" />
            <textarea
              ref="promptRef"
              v-model="prompt"
              rows="3"
              maxlength="8000"
              placeholder="输入SPD业务问题，或上传耗材图片进行识别…"
              aria-label="向AI医护助手提问"
              @keydown.enter.exact.prevent="submitPrompt()"
              @input="autoResizeTextarea"
            ></textarea>
            <!-- 发送 / 停止按钮：豆包风格，按需切换。生成中显示停止按钮，用户可随时中断。 -->
            <button
              v-if="!isGenerating"
              type="button"
              class="ai-send-btn"
              aria-label="发送问题"
              :disabled="busy || (!prompt.trim() && !selectedImage)"
              @click="submitPrompt()"
            >
              <Send :size="18" fill="currentColor" />
            </button>
            <button
              v-else
              type="button"
              class="ai-stop-btn"
              aria-label="停止生成"
              @click="stopGeneration"
            >
              <Square :size="14" fill="currentColor" />
            </button>
          </div>
          <small>AI可识别图片及解答流程；实时业务数据请通过业务页面查询</small>
        </footer>
      </aside>
    </Transition>
  </Teleport>
</template>

<style scoped>
.ai-response-text { white-space: pre-wrap; overflow-wrap: anywhere; }
.ai-image-preview { max-width: 120px; max-height: 100px; object-fit: contain; border-radius: 8px; }

.ai-image-pending {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 8px 0 4px;
  padding: 6px 8px 6px 6px;
  border: 1px dashed var(--spd-p-border-strong);
  border-radius: 10px;
  background: linear-gradient(135deg, var(--spd-p-bg-subtle) 0%, var(--spd-p-info-bg) 100%);
}

.ai-image-remove {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 28px;
  border: 0;
  border-radius: 999px;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-1);
  padding: 0 12px;
  color: var(--spd-p-danger-text);
  font: inherit;
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
  cursor: pointer;
  transition: background-color 0.18s ease, box-shadow 0.18s ease, color 0.18s ease;
}

.ai-image-remove:hover {
  background: linear-gradient(135deg, var(--spd-p-danger-bg) 0%, var(--spd-p-danger-bg) 100%);
  color: var(--spd-p-danger-text);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-panel button:disabled { opacity: 0.45; cursor: not-allowed; }

.ai-medical-fab.is-draggable {
  cursor: grab;
  touch-action: none;
}

.ai-medical-fab.is-draggable:active {
  cursor: grabbing;
}

.ai-medical-fab {
  position: fixed;
  right: 34px;
  /* 【默认停靠位置要避开底部的分页条】
     列表页的分页条（.md-pagination / .hospital-pagination）固定在
     内容区底部，默认高度约 58px；悬浮球若停在 bottom: 32px，
     它的矩形（56px 高）会与分页条重叠，把「下一页」盖住。
     这里把默认 bottom 抬到 96px，悬浮球停在分页条上方；
     用户仍然可以把它拖到任何位置 —— 真压到分页条时，
     AiMedicalAssistant 的避让逻辑（dodgePaginationControls）会把它挪开，
     而分页条本身**不会**移动。 */
  bottom: 96px;
  /* Above the sticky top navbar (z-index 100) so the FAB stays clickable
     even when the page content scrolls beneath it. */
  z-index: 200;
  display: inline-flex;
  align-items: center;
  gap: 10px;
  min-height: 56px;
  border: 2px solid color-mix(in srgb, var(--spd-p-bg) 92%, transparent);
  border-radius: 999px;
  background: linear-gradient(105deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-3);
  padding: 0 24px 0 18px;
  color: var(--spd-p-bg);
  font: inherit;
  font-size: var(--spd-font-size-lg);
  font-weight: 800;
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}

.ai-medical-fab:hover {
  transform: translateY(-2px);
  box-shadow: var(--spd-p-shadow-3);
}

.ai-medical-fab:focus-visible,
.ai-medical-panel button:focus-visible,
.ai-medical-panel textarea:focus-visible {
  outline: 3px solid color-mix(in srgb, var(--spd-p-info) 32%, transparent);
  outline-offset: 2px;
}

.ai-medical-fab-icon {
  position: relative;
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
}

.ai-medical-fab-icon svg:last-child {
  position: absolute;
  top: -4px;
  right: -6px;
}

.ai-medical-panel {
  position: fixed;
  /* Default sits below the sticky top navbar (56px) with an 18px gap. The
     ensurePanelPosition() / clampPosition() helpers keep the panel pinned
     inside that safe area when the user drags it. */
  top: 74px;
  right: 18px;
  bottom: 18px;
  /* Above the sticky top navbar (z-index 100) so the panel can never be
     covered by it, but below modal masks (z-index 99999). */
  z-index: 200;
  display: grid;
  grid-template-rows: auto minmax(0, 1fr) auto;
  width: min(420px, calc(100vw - 28px));
  border: 1px solid var(--spd-p-border);
  border-radius: 12px;
  background: linear-gradient(180deg, var(--spd-p-bg) 0%, var(--spd-p-bg-subtle) 100%);
  box-shadow: var(--spd-p-shadow-dialog);
  color: var(--spd-p-text);
  overflow: hidden;
}

.ai-medical-panel.is-draggable {
  touch-action: none;
}

.ai-medical-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 86px;
  border-bottom: 1px solid var(--spd-p-info-bg);
  /* Subtle gradient anchors the header visually and matches the FAB / CTA. */
  background: linear-gradient(135deg, var(--spd-p-bg-subtle) 0%, var(--spd-p-info-bg) 60%, var(--spd-p-bg) 100%);
  padding: 18px 20px;
  cursor: default;
  -webkit-user-select: none;
  user-select: none;
}

.ai-medical-drag-handle {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: 1 1 auto;
  min-width: 0;
  min-height: 44px;
  border: 0;
  border-radius: 10px;
  background: transparent;
  padding: 6px 10px;
  color: var(--spd-p-text-secondary);
  font: inherit;
  text-align: left;
  cursor: grab;
  transition: background-color 0.18s ease, box-shadow 0.18s ease;
}

.ai-medical-drag-handle:hover {
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-drag-handle:active {
  cursor: grabbing;
  background: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-drag-handle .ai-medical-drag-title {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.ai-medical-drag-handle .ai-medical-drag-title strong {
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-xl);
  line-height: var(--spd-lh-tight);
}

.ai-medical-drag-handle .ai-medical-drag-title span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.ai-medical-window-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ai-medical-window-actions button {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  cursor: pointer;
  box-shadow: var(--spd-p-shadow-1);
  transition: background-color 0.18s ease, border-color 0.18s ease, color 0.18s ease,
    box-shadow 0.18s ease, transform 0.18s ease;
}

.ai-medical-window-actions button:hover {
  background: linear-gradient(135deg, var(--spd-p-info-bg) 0%, var(--spd-p-info-bg) 100%);
  border-color: var(--spd-p-info-border);
  color: var(--spd-p-info);
  box-shadow: var(--spd-p-shadow-2);
  transform: translateY(-1px);
}

/* Close button on hover gets a destructive tint for affordance. */
.ai-medical-window-actions button[aria-label="关闭AI医护助手"]:hover {
  background: linear-gradient(135deg, var(--spd-p-danger-bg) 0%, var(--spd-p-danger-bg) 100%);
  border-color: var(--spd-p-danger-border);
  color: var(--spd-p-danger-text);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-window-actions button:active {
  transform: translateY(0);
  box-shadow: var(--spd-p-shadow-1);
}

.ai-medical-content {
  min-height: 0;
  overflow-y: auto;
  padding: 18px 20px 24px;
  scrollbar-color: var(--spd-p-border-strong) transparent;
}

.ai-medical-welcome {
  display: flex;
  align-items: center;
  gap: 11px;
  margin-bottom: 18px;
  padding: 12px 14px;
  border: 1px solid var(--spd-p-info-bg);
  border-radius: 12px;
  background: linear-gradient(135deg, var(--spd-p-bg-subtle) 0%, var(--spd-p-info-bg) 100%);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-welcome strong {
  font-size: var(--spd-font-size-base);
  /* 强调文字：深色（此前误用浅色作文字，几乎不可见） */
  color: var(--spd-p-text);
}

.ai-medical-avatar {
  display: grid;
  place-items: center;
  flex: 0 0 auto;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  background: linear-gradient(135deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  color: var(--spd-p-bg);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-avatar.compact {
  width: 30px;
  height: 30px;
  border-radius: 10px;
  box-shadow: var(--spd-p-shadow-1);
}

.ai-medical-quick-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 24px;
}

.ai-medical-quick-grid button {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  min-height: 64px;
  border: 1px solid transparent;
  border-radius: 12px;
  background: linear-gradient(135deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-2);
  padding: 12px 14px;
  color: var(--spd-p-bg);
  font: inherit;
  font-size: var(--spd-font-size-sm);
  font-weight: 700;
  text-align: left;
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease, background 0.18s ease;
}

.ai-medical-quick-grid button :deep(svg) {
  flex: 0 0 auto;
  color: var(--spd-p-bg);
  filter: drop-shadow(0 1px 1px color-mix(in srgb, var(--spd-p-text-strong) 18%, transparent));
}

.ai-medical-quick-grid button:hover {
  transform: translateY(-2px);
  background: linear-gradient(135deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-3);
}

.ai-medical-quick-grid button:active {
  transform: translateY(0);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-quick-grid button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
  transform: none;
}

.ai-medical-quick-grid button span {
  min-width: 0;
  color: var(--spd-p-bg);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.ai-medical-message {
  margin-top: 16px;
}

.ai-medical-message.user {
  display: grid;
  justify-items: end;
}

.ai-medical-user-bubble {
  display: flex;
  align-items: center;
  gap: 9px;
  max-width: 100%;
  border: 1px solid var(--spd-p-info-bg);
  border-radius: 10px 10px 2px 10px;
  background: linear-gradient(135deg, var(--spd-p-info-bg) 0%, var(--spd-p-info-bg) 100%);
  box-shadow: var(--spd-p-shadow-2);
  padding: 10px 12px;
  color: var(--spd-p-text-secondary);
}

.ai-medical-user-bubble p {
  margin: 0;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-base);
}

.ai-medical-user-icon {
  display: grid;
  place-items: center;
  flex: 0 0 auto;
  width: 27px;
  height: 27px;
  border-radius: 999px;
  background: var(--spd-p-bg);
  color: var(--spd-p-info);
}

.ai-medical-message time {
  margin-top: 6px;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

.ai-medical-answer {
  display: grid;
  grid-template-columns: 30px minmax(0, 1fr);
  gap: 10px;
}

.ai-medical-answer p {
  margin: 1px 0 10px;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-loose);
}

.ai-medical-answer ul {
  margin: 0;
  border: 1px solid var(--spd-p-bg-muted);
  border-radius: 8px;
  background: var(--spd-p-bg);
  padding: 0;
  list-style: none;
  overflow: hidden;
}

.ai-medical-answer li {
  padding: 11px 12px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
}

.ai-medical-answer li + li {
  border-top: 1px solid var(--spd-p-bg-muted);
}

.ai-medical-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  min-height: 36px;
  margin-top: 12px;
  border: 0;
  border-radius: 999px;
  background: linear-gradient(105deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-2);
  padding: 0 18px;
  color: var(--spd-p-bg);
  font: inherit;
  font-size: var(--spd-font-size-sm);
  font-weight: 700;
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease, background 0.18s ease;
}

.ai-medical-link:hover {
  transform: translateY(-1px);
  background: linear-gradient(105deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-3);
}

.ai-medical-link:active {
  transform: translateY(0);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-composer {
  border-top: 1px solid var(--spd-p-info-bg);
  background: var(--spd-p-bg);
  padding: 14px 16px 12px;
}

.ai-medical-input-wrap {
  display: grid;
  /* Upload | textarea | send/stop. The middle column stretches, the action
     buttons stay at the right edge and align to the bottom. */
  grid-template-columns: 40px minmax(0, 1fr) 40px;
  align-items: end;
  column-gap: 8px;
  border: 1px solid var(--spd-p-border);
  border-radius: 14px;
  background: var(--spd-p-bg);
  padding: 8px 8px 8px 6px;
  box-shadow: var(--spd-p-shadow-2);
  transition: border-color 0.18s ease, box-shadow 0.18s ease, background 0.18s ease;
}

.ai-medical-input-wrap:focus-within {
  border-color: var(--spd-p-info-border);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-medical-input-wrap.is-generating {
  background: var(--spd-p-bg-subtle);
  border-color: var(--spd-p-info-border);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-upload-btn {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-info);
  cursor: pointer;
  transition: background-color 0.18s ease, border-color 0.18s ease, color 0.18s ease, box-shadow 0.18s ease;
}

.ai-upload-btn:hover:not(:disabled) {
  background: linear-gradient(135deg, var(--spd-p-info-bg) 0%, var(--spd-p-info-bg) 100%);
  border-color: var(--spd-p-info-border);
  color: var(--spd-p-info);
  box-shadow: var(--spd-p-shadow-1);
}

.ai-upload-btn:active:not(:disabled) {
  background: var(--spd-p-info-bg);
}

.ai-upload-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.ai-hidden-upload {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  border: 0;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

.ai-medical-input-wrap textarea {
  /* Auto-resize driven by autoResizeTextarea() — see MAX_TEXTAREA_HEIGHT. */
  min-height: 84px;
  max-height: 220px;
  resize: none;
  border: 0;
  outline: 0;
  background: transparent;
  padding: 6px 4px 4px;
  color: var(--spd-p-text-secondary);
  font: inherit;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-base);
  overflow-y: hidden;
}

.ai-medical-input-wrap textarea::placeholder {
  color: var(--spd-p-text-muted);
}

.ai-send-btn {
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  border: 0;
  border-radius: 12px;
  background: linear-gradient(135deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-2);
  color: var(--spd-p-bg);
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease, background 0.18s ease, opacity 0.18s ease;
}

.ai-send-btn:hover:not(:disabled) {
  transform: translateY(-1px);
  background: linear-gradient(135deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-2);
}

.ai-send-btn:active:not(:disabled) {
  transform: translateY(0);
  box-shadow: var(--spd-p-shadow-1);
}

.ai-send-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
  background: linear-gradient(135deg, var(--spd-p-text-secondary) 0%, var(--spd-p-text-muted) 100%);
  box-shadow: none;
}

/* Stop button mirrors the 豆包 pattern: 圆形实心背景，hover 时从主色切到
   红色，提示这是破坏性操作。生成中始终保持可点击。 */
.ai-stop-btn {
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  border: 0;
  border-radius: 999px;
  background: linear-gradient(135deg, var(--spd-p-info) 0%, var(--spd-p-info) 100%);
  box-shadow: var(--spd-p-shadow-2);
  color: var(--spd-p-bg);
  cursor: pointer;
  animation: ai-stop-pulse 1.4s ease-in-out infinite;
  transition: transform 0.18s ease, background 0.18s ease, box-shadow 0.18s ease;
}

.ai-stop-btn:hover {
  transform: scale(1.06);
  background: linear-gradient(135deg, var(--spd-p-danger) 0%, var(--spd-p-danger) 100%);
  box-shadow: var(--spd-p-shadow-2);
  animation: none;
}

.ai-stop-btn:active {
  transform: scale(0.96);
}

@keyframes ai-stop-pulse {
  0%, 100% {
    box-shadow: var(--spd-p-shadow-2);
  }
  50% {
    box-shadow: var(--spd-p-shadow-2);
  }
}

.ai-medical-composer small {
  display: block;
  margin-top: 9px;
  color: var(--spd-p-text-muted);
  /* D-04：免责声明属辅助信息（G-10 白名单），取 --spd-font-size-xs 跟随字号档位 */
  font-size: var(--spd-font-size-xs);
  text-align: center;
}

.ai-medical-drawer-enter-active,
.ai-medical-drawer-leave-active {
  transition: transform 0.24s ease, opacity 0.2s ease;
}

.ai-medical-drawer-enter-from,
.ai-medical-drawer-leave-to {
  transform: translateX(28px);
  opacity: 0;
}

@media (max-width: 620px) {
  .ai-medical-fab {
    right: 18px;
    bottom: 18px;
    min-height: 50px;
    padding: 0 18px 0 14px;
    font-size: var(--spd-font-size-sm);
  }

  .ai-medical-panel {
    top: 8px;
    right: 8px;
    bottom: 8px;
    left: 8px;
    width: auto;
  }
}

@media (prefers-reduced-motion: reduce) {
  .ai-medical-fab,
  .ai-medical-drawer-enter-active,
  .ai-medical-drawer-leave-active,
  .ai-stop-btn {
    transition: none;
    animation: none;
  }
}
</style>
