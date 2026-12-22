<script setup lang="ts">
/**
 * BaseModal — 全站唯一标准弹窗组件（全局底层重构）
 * =====================================================================
 * 产品硬约束（用户诉求）：
 *   「立刻基于『医院目录 -> 详情』点击后的弹窗，抽离封装成一个全局公共组件
 *     （如 BaseModal / StandardDialog）。全系统所有的弹窗必须统一引用该公共组件，
 *     以后只需传入 title、body 和 footer 即可，不得再手写弹窗样式。」
 *
 * 本组件是**唯一**的弹窗外壳来源，视觉规格完全对齐
 * frontend/src/components/master-data/HospitalProductDetailDialog.vue
 * （医院目录「详情」弹窗）——即原始标杆：
 *   1. 遮罩层：--spd-p-overlay（标准半透明遮罩，绝不出现纯黑背景）
 *   2. 弹窗外壳：纯白底 var(--spd-p-bg)、1px 细边框、12px 圆角、柔和阴影
 *   3. 标题栏：浅色渐变背景 + 深色加粗标题 + 左侧 3px 主色渐变竖条
 *   4. 内容区：可滚动，内边距统一，禁止「框套框」双层边框卡片
 *   5. 底部操作条：纯白底 + 1px 上边框，操作按钮右对齐
 *
 * 用法（**全系统标准模板**）：
 *   <BaseModal :open="open" width="800px" title="新增货位" subtitle="库房 / 货位管理" @close="open = false">
 *     <template #status><SpdStatusChip ... /></template>
 *     <template #body>
 *       <!-- 「表单在上、列表在下」的标准两段式 -->
 *       <div class="spd-modal-split">
 *         <div class="spd-modal-split__form">
 *           <div class="spd-modal-form"> …表单项… </div>
 *         </div>
 *         <div class="spd-modal-split__table">
 *           <table class="spd-modal-table"> … </table>
 *         </div>
 *       </div>
 *     </template>
 *     <template #footer>
 *       <SpdButton label="关闭" tone="neutral" @click="open = false" />
 *       <SpdButton label="确定" tone="primary" @click="save" />
 *     </template>
 *   </BaseModal>
 *
 * 【内容层标准类】（styles/components/spd-modal-template.css）
 *   BaseModal 只负责**外壳**，内容层规格由下列全局类提供，
 *   其它页面照抄结构即可得到与本组件完全一致的弹窗：
 *     .spd-modal-split           「表单在上、列表在下」两段式容器
 *     .spd-modal-split__form     表单段（内部可滚动）
 *     .spd-modal-split__table    列表段（内部可滚动）
 *     .spd-modal-form            表单区（控件单层描边、34px 高、红色必填星号）
 *     .spd-modal-table           列表区（浅灰表头 + 纯白行 + Hover 高亮、无斑马纹）
 *     .spd-modal-section-title   小节标题
 *
 * 设计约束：
 *   - body 插槽默认渲染；若调用方传了 footer 插槽则完全替换默认底部按钮。
 *   - 默认 footer 提供「取消 / 确定」两个按钮（可分别关闭），可通过
 *     `cancel-text` / `confirm-text` 覆盖文案，`hide-footer` 隐藏。
 *   - 关闭按钮、ESC 关闭、点击遮罩关闭均已内置，调用方无需重复实现。
 *   - `width` 传固定宽度（如 '800px'）时覆盖 `size` 预设；
 *     `body-flex` 用于「表单在上、列表在下」的两段式弹窗。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { X } from '@lucide/vue'
import SpdButton from './SpdButton.vue'

const props = withDefaults(
  defineProps<{
    /** 是否显示 */
    open: boolean
    /** 标题（深色加粗） */
    title: string
    /** 副标题 / 眉标（浅色小字） */
    subtitle?: string
    /** 弹窗宽度预设 */
    size?: 'sm' | 'md' | 'lg' | 'xl'
    /**
     * 显式宽度（CSS 长度，如 '800px'）。
     * 传了它就覆盖 size 预设 —— 全局基准模板常用固定宽度，
     * 避免各页面靠 size 预设「凑」出想要的宽度。
     */
    width?: string
    /** 内容区最大高度（vh），默认 76vh */
    bodyMaxHeight?: string
    /**
     * 内容区是否为 flex 列容器。
     * 表单在上、列表在下的弹窗需要它：这样内层子项的 flex:1
     * 才有 flex 上下文可依附，高度约束才能真正生效（否则会撑破弹窗）。
     */
    bodyFlex?: boolean
    /** 默认底部「取消」按钮文案 */
    cancelText?: string
    /** 默认底部「确定」按钮文案 */
    confirmText?: string
    /** 是否隐藏底部操作条 */
    hideFooter?: boolean
    /** 底部确定按钮是否处于 loading */
    loading?: boolean
    /** 点击遮罩是否关闭，默认 true */
    closeOnOverlay?: boolean
    /** 是否显示右上角关闭按钮，默认 true */
    showClose?: boolean
    /** 语义色，映射到调色板 */
    tone?: 'primary' | 'info' | 'success' | 'warning' | 'danger'
    /**
     * 遮罩层 z-index。
     *
     * 【默认自动递增 —— 修复「子弹窗被父弹窗盖住」】
     *   弹窗之间会出现「父子叠加」：
     *     例如「新建打包任务」弹窗里再弹出「选择定数包模板」弹窗。
     *   两者都 Teleport 到 body，默认 z-index 相同时，
     *   **后打开的弹窗不一定在最上层** —— 它在模板里的位置可能更靠前，
     *   Teleport 插入 body 的顺序决定了绘制顺序，结果新弹窗被旧弹窗整个盖住，
     *   用户看到的就是「弹窗盖住了列表，什么都看不见」。
     *
     *   解决办法：每个弹窗在**打开时**向全局计数器取一个号，
     *   计数器只增不减，因此「后打开的一定更大」，
     *   天然保证子弹窗永远在父弹窗之上，**调用方无需手动传 z-index**。
     *
     * 显式传值时仍然生效（用于极少数需要固定层级的场景）。
     */
    zIndex?: number
  }>(),
  {
    subtitle: '',
    size: 'md',
    width: '',
    bodyMaxHeight: 'min(76vh, calc(100vh - 240px))',
    bodyFlex: false,
    cancelText: '取消',
    confirmText: '确定',
    hideFooter: false,
    loading: false,
    closeOnOverlay: true,
    showClose: true,
    tone: 'primary',
    zIndex: undefined
  }
)

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'confirm'): void
  (e: 'cancel'): void
}>()

const maskRef = ref<HTMLElement | null>(null)
const bodyRef = ref<HTMLElement | null>(null)

/* ============================================================
 * 弹窗层级：全局自增计数器（**有上限的档位区间**）
 * ------------------------------------------------------------
 * 每个弹窗**打开时**取一个号，号只增不减。
 * 因此「后打开的弹窗」z-index 一定更大，
 * 子弹窗天然盖在父弹窗之上 —— 无论它在模板里写在前面还是后面。
 *
 * 起点 99999 是为了盖住普通页面内容（topbar / 抽屉等通常 < 99999）。
 *
 * 【为什么必须有上限】—— 修复「弹窗里下拉框点不到」
 *   浮层（el-select / el-date-picker 等）被 teleport 到 body，
 *   靠全局 --spd-popper-z 抬到弹窗遮罩之上才能被点击。
 *   但本计数器原先**没有上限**：每打开一次弹窗就 +1，
 *   打开第 N 次后遮罩的 z-index 就是 99999 + N，
 *   一旦 N ≥ 1，遮罩就已经追平/超过浮层的固定层级
 *   （浮层 --spd-popper-z 固定为 100000，遮罩第 2 次打开即 100001），
 *   结果就是「下拉面板看得见、但被遮罩整个盖住，点选项没反应」。
 *
 *   现在把弹窗的层级**限制在 [99999, 99999 + MODAL_Z_STEP] 这一档区间内**
 *   （最多支持 100 层同屏弹窗），并把浮层层级整体抬到
 *   --spd-modal-z-max 之上，两者不再互相追赶。
 * ============================================================ */
const MODAL_Z_BASE = 99999
/** 同屏弹窗层级档位上限（弹窗 z-index 落在 99999 ~ 99999+100） */
const MODAL_Z_STEP = 100
/**
 * 当前已打开弹窗占用的层级集合。
 * 原实现用单调计数器并封顶：计数器到达上限后，后开的子弹窗与父弹窗
 * 拿到同一个 z-index（如同为 100000），两者平级时靠 DOM 顺序决定
 * 显隐 —— 子弹窗在模板中位于父弹窗之后尚可，一旦顺序相反就被父弹窗
 * 整个盖住（采购管理「新增商品」弹窗即此症状）。
 * 改为「占用集合 + 取最小空闲号」：任何时刻同屏弹窗层级互不重复，
 * 且新开的弹窗必然大于所有已打开弹窗；关闭即释放，可无限次开关。
 */
const activeModalZIndexes = new Set<number>()

/** 本弹窗当前占用的层级；关闭时释放（但计数器不回退） */
const ownedZIndex = ref<number | null>(null)

/**
 * 实际使用的 z-index：
 *  - 调用方显式传了 zIndex → 用它（允许固定层级）
 *  - 否则 → 用打开时分配的自增号（**封顶在档位区间内**）
 */
const effectiveZIndex = computed(() => {
  if (props.zIndex != null) return props.zIndex
  return ownedZIndex.value ?? MODAL_Z_BASE
})

/**
 * 取下一个弹窗层级号。
 * 封顶在 MODAL_Z_BASE + MODAL_Z_STEP，
 * 保证弹窗遮罩**永远低于**全局浮层层级（--spd-popper-z），
 * 弹窗里的下拉框 / 日期选择器始终可点。
 */
function nextModalZIndex(): number {
  // 同时以 DOM 中已打开遮罩的实际层级为准取最大值 +1：
  // 即使出现模块多实例（热更新后新旧实例并存）也不会重复分配，
  // 保证后打开的弹窗层级必然大于所有已打开弹窗。
  let maxZIndex = MODAL_Z_BASE
  for (const value of activeModalZIndexes) maxZIndex = Math.max(maxZIndex, value)
  if (typeof document !== 'undefined') {
    document.querySelectorAll<HTMLElement>('.base-modal-mask').forEach((el) => {
      const parsed = Number.parseInt(el.style.zIndex || getComputedStyle(el).zIndex, 10)
      if (Number.isFinite(parsed)) maxZIndex = Math.max(maxZIndex, parsed)
    })
  }
  const zIndex = Math.min(maxZIndex + 1, MODAL_Z_BASE + MODAL_Z_STEP)
  activeModalZIndexes.add(zIndex)
  return zIndex
}

/** 释放本弹窗占用的层级号（关闭 / 卸载时调用） */
function releaseModalZIndex(zIndex: number | null) {
  if (zIndex != null) activeModalZIndexes.delete(zIndex)
}

const sizeClass = computed(() => `base-modal--${props.size}`)

/**
 * 显式宽度优先于 size 预设。
 * 用内联 style 而不是额外 class，便于每个页面传任意 CSS 长度，
 * 同时保留 size 预设作为默认。
 */
const widthStyle = computed(() => {
  if (!props.width) return undefined
  return { width: `min(${props.width}, calc(100vw - 48px))` }
})

/** 关闭：统一出口，保证 ESC / 遮罩 / 按钮行为一致 */
function requestClose() {
  emit('close')
}

function onCancel() {
  emit('cancel')
  requestClose()
}

function onConfirm() {
  emit('confirm')
}

/**
 * ESC 关闭：弹窗通过 Teleport 渲染到 body，键盘事件不会冒泡回页面，
 * 因此在 document 上监听（仅在打开时生效）。
 */
function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape' || event.defaultPrevented || event.repeat || !props.open) return
  // 多个弹窗共用 document，只有最上层处理本次按键。同层级时后渲染的遮罩在前。
  const masks = Array.from(document.querySelectorAll<HTMLElement>('.base-modal-mask'))
  const top = masks.reduce<HTMLElement | null>((current, mask) =>
    !current || Number(mask.style.zIndex) >= Number(current.style.zIndex) ? mask : current, null)
  if (!top || top !== maskRef.value) return
  event.preventDefault()
  event.stopPropagation()
  requestClose()
}

watch(
  () => props.open,
  (open) => {
    if (open) {
      // 【层级】每次打开都取一个更大的号（封顶在弹窗档位区间内），
      // 保证「后打开的弹窗」一定盖在先前打开的弹窗之上，
      // 同时保证遮罩永远低于全局浮层层级（弹窗里的下拉框可点）。
      // 显式传了 zIndex 的调用方不受影响。
      if (props.zIndex == null) {
        ownedZIndex.value = nextModalZIndex()
      }
      document.addEventListener('keydown', onKeydown)
      // 每次打开都从顶部开始查阅
      void nextTick(() => {
        if (bodyRef.value) bodyRef.value.scrollTop = 0
      })
    } else {
      releaseModalZIndex(ownedZIndex.value)
      ownedZIndex.value = null
      document.removeEventListener('keydown', onKeydown)
    }
  }
)

onMounted(() => {
  if (props.open) {
    if (props.zIndex == null) {
      ownedZIndex.value = nextModalZIndex()
    }
    document.addEventListener('keydown', onKeydown)
  }
})
onBeforeUnmount(() => {
  document.removeEventListener('keydown', onKeydown)
  releaseModalZIndex(ownedZIndex.value)
  ownedZIndex.value = null
})
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      ref="maskRef"
      class="base-modal-mask"
      :class="[`base-modal-mask--${tone}`]"
      :style="{ zIndex: effectiveZIndex }"
      role="presentation"
      tabindex="-1"
      @click.self="closeOnOverlay && requestClose()"
    >
      <section
        class="base-modal"
        :class="[sizeClass, { 'base-modal--body-flex': bodyFlex }]"
        :style="widthStyle"
        role="dialog"
        aria-modal="true"
        :aria-label="title"
      >
        <header class="base-modal__head">
          <div class="base-modal__head-text">
            <p v-if="subtitle" class="base-modal__kicker">{{ subtitle }}</p>
            <h3 class="base-modal__title">{{ title }}</h3>
          </div>
          <div class="base-modal__head-side">
            <slot name="status" />
            <SpdButton
              v-if="showClose"
              icon-only
              variant="text"
              tone="neutral"
              type="button"
              class="base-modal__close"
              :aria-label="`关闭${title}`"
              @click="requestClose"
            >
              <template #icon><X :size="18" /></template>
            </SpdButton>
          </div>
        </header>

        <div ref="bodyRef" class="base-modal__body" :style="{ maxHeight: bodyMaxHeight }">
          <slot name="body">
            <slot />
          </slot>
        </div>

        <footer v-if="!hideFooter" class="base-modal__foot">
          <div class="base-modal__foot-hint">
            <slot name="foot-hint" />
          </div>
          <div class="base-modal__foot-actions">
            <slot name="footer">
              <SpdButton :label="cancelText" tone="neutral" :disabled="loading" @click="onCancel" />
              <SpdButton :label="confirmText" tone="primary" :loading="loading" @click="onConfirm" />
            </slot>
          </div>
        </footer>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
/* ================================================================
   BaseModal · 全站唯一标准弹窗外壳
   ------------------------------------------------------------
   视觉规格来源：医院目录「详情」弹窗（HospitalProductDetailDialog）
   所有规则都基于全局设计令牌，三套配色方案自动适配。
   ================================================================ */

/* ---------- 遮罩层：标准半透明，绝不纯黑 ---------- */
.base-modal-mask {
  position: fixed;
  inset: 0;
  z-index: 99999;
  display: flex;
  align-items: center;
  justify-content: center;
  /* 【绝对居中 · 关键修复】
     旧写法是 `padding: 72px 24px 24px`（上 72 / 下 24）。
     在 align-items: center 的 flex 容器里，上下内边距不相等时，
     内容盒的高度 = 视口高 - 72 - 24，居中基准落在**内缩后**的内容盒上，
     于是弹窗实际比视口中心低了 (72 - 24) / 2 = 24px。
     现在上下内边距完全一致（24px），弹窗才真正落在视口正中。
     需要「顶部留白更多」的场景请改用 .base-modal-mask--top 变体。 */
  padding: 24px;
  background: var(--spd-p-overlay);
  backdrop-filter: blur(3px);
  -webkit-backdrop-filter: blur(3px);
  isolation: isolate;
  animation: base-modal-mask-in 0.18s ease-out;
}

/* 顶部对齐变体：大内容弹窗需要贴近顶部时使用（仍保持水平居中） */
.base-modal-mask--top {
  align-items: flex-start;
  padding-top: 48px;
}

@keyframes base-modal-mask-in {
  from { opacity: 0; }
  to { opacity: 1; }
}

/* ---------- 弹窗外壳 ---------- */
.base-modal {
  display: flex;
  flex-direction: column;
  width: min(1180px, calc(100vw - 48px));
  max-height: calc(100vh - 96px);
  overflow: hidden;
  /* 纯白底：杜绝黑底 */
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 12px;
  box-shadow: var(--spd-p-shadow-3);
  animation: base-modal-in 0.2s ease;
}

@keyframes base-modal-in {
  from { transform: translateY(-12px) scale(0.985); }
  to { transform: translateY(0) scale(1); }
}

.base-modal--sm { width: min(520px, calc(100vw - 48px)); }
.base-modal--md { width: min(900px, calc(100vw - 48px)); }
.base-modal--lg { width: min(1180px, calc(100vw - 48px)); }
.base-modal--xl { width: min(1440px, calc(100vw - 48px)); }

/* ---------- 标题栏：浅色渐变 + 深色字 + 3px 主色竖条 ---------- */
.base-modal__head {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px 20px;
  background: linear-gradient(120deg,
    color-mix(in srgb, var(--spd-p-primary) 12%, var(--spd-p-bg)) 0%,
    var(--spd-p-bg) 100%);
  border-bottom: 1px solid var(--spd-p-border-subtle);
  flex-shrink: 0;
}

.base-modal__head-text {
  min-width: 0;
  flex: 1;
}

.base-modal__kicker {
  margin: 0;
  color: var(--spd-p-primary-text);
  font-size: var(--spd-font-size-xs);
  font-weight: 700;
  letter-spacing: 0.08em;
}

.base-modal__title {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 2px 0 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-lg);
  font-weight: 700;
  line-height: 1.25;
  overflow-wrap: anywhere;
}

/* 左侧 3px 主色渐变竖条（标杆的核心装饰） */
.base-modal__title::before {
  content: "";
  display: inline-block;
  width: 3px;
  height: 18px;
  background: var(--spd-p-accent-bar-gradient);
  border-radius: 2px;
  flex-shrink: 0;
}

.base-modal__head-side {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

/* 右上角关闭按钮：干净整洁 —— **无边框、无背景**，
   只有图标，hover 时才给一层极浅的底色提示可点击。 */
.base-modal__close,
.base-modal__close.spd-btn {
  border: 0 !important;
  background: transparent !important;
  box-shadow: none !important;
  color: var(--spd-p-text-secondary);
}

.base-modal__close:hover:not(:disabled):not(.is-loading) {
  background: var(--spd-p-bg-muted) !important;
  color: var(--spd-p-text-strong);
}

/* ---------- 内容区 ---------- */
.base-modal__body {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 18px 20px 20px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-strong);
}

/* 内容区作为 flex 列容器（「表单在上、列表在下」的两段式弹窗）：
   内层子项的 flex:1 才有 flex 上下文可依附，
   高度约束才能真正生效 —— 否则内容会撑破弹窗或把列表挤出可视区。 */
.base-modal--body-flex .base-modal__body {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

/* ---------- 底部操作条：纯白 + 1px 上边框 + 按钮右对齐 ---------- */
.base-modal__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 20px;
  background: var(--spd-p-bg);
  border-top: 1px solid var(--spd-p-border);
  flex-shrink: 0;
}

.base-modal__foot-hint {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

.base-modal__foot-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

@media (max-width: 900px) {
  .base-modal__foot {
    flex-direction: column;
    align-items: stretch;
  }
  .base-modal__foot-actions {
    justify-content: flex-end;
    margin-left: 0;
  }
}
</style>
