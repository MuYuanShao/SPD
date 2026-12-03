<script setup lang="ts">
/**
 * BaseConfirmModal — 全站标准「二次确认」弹窗（基于 BaseModal）
 * =====================================================================
 * 【为什么需要它】
 *   上一轮统一弹窗外壳时，发现**大量实质性操作**（终止 / 核销 / 确认 / 停用 …）
 *   仍然走 Element Plus 的 `ElMessageBox.confirm`。而 `ElMessageBox` 在本项目里
 *   被 `styles/components/modal.css` 覆写后**定位失效**：
 *   `.el-overlay-message-box` 变成 `position: static; display: block`，
 *   弹窗被挤到视口左上角（实测 dCenterX = -160px、dCenterY = -329px），
 *   完全不居中、不可用。
 *   本组件让所有二次确认都改走 `BaseModal` 这一个**绝对居中**的外壳。
 *
 * 【与 SpdConfirmDialog 的区别】
 *   - `SpdConfirmDialog.vue`：自绘外壳（旧标准），已被本组件取代；
 *   - `BaseConfirmModal.vue`：直接复用 `BaseModal` 的外壳 + 标准内容层，
 *     视觉与全站其它弹窗（详情 / 新增 / 编辑）完全一致。
 *
 * 【用法】
 *   <BaseConfirmModal
 *     v-model:open="terminateConfirmOpen"
 *     title="终止打包任务"
 *     description="确认终止打包任务 PT2026...? 仅未进入配送、签收、消耗或结算的标签可回退。"
 *     tone="danger"
 *     confirm-text="确认终止"
 *     @confirm="doTerminate"
 *   />
 */
import { computed } from 'vue'
import { AlertOctagon, AlertTriangle, Info, ShieldAlert } from '@lucide/vue'
import BaseModal from './BaseModal.vue'

type ConfirmTone = 'danger' | 'warning' | 'primary' | 'info'

const props = withDefaults(
  defineProps<{
    /** 是否显示 */
    open: boolean
    /** 标题 */
    title: string
    /** 副标题 / 眉标（浅色小字） */
    subtitle?: string
    /** 说明文字（支持换行，用 \n 分段） */
    description?: string
    /** 语义色：danger=破坏性 / warning=注意 / primary=主操作 / info=信息 */
    tone?: ConfirmTone
    /** 确定按钮文案 */
    confirmText?: string
    /** 取消按钮文案 */
    cancelText?: string
    /** 提交中（确定按钮 loading 且禁用其它交互） */
    loading?: boolean
  }>(),
  {
    subtitle: '',
    description: '',
    tone: 'warning',
    confirmText: '确定',
    cancelText: '取消',
    loading: false
  }
)

const emit = defineEmits<{
  (e: 'update:open', value: boolean): void
  (e: 'confirm'): void
  (e: 'cancel'): void
}>()

const toneIcon = computed(() => {
  switch (props.tone) {
    case 'danger':
      return AlertOctagon
    case 'primary':
      return ShieldAlert
    case 'info':
      return Info
    case 'warning':
    default:
      return AlertTriangle
  }
})

/** 说明文字按换行拆成多段，避免长句挤成一行 */
const descriptionLines = computed(() =>
  props.description ? props.description.split('\n').map(line => line.trim()).filter(Boolean) : []
)

function close() {
  if (props.loading) return
  emit('update:open', false)
  emit('cancel')
}

function confirm() {
  if (props.loading) return
  emit('confirm')
}
</script>

<template>
  <BaseModal
    :open="open"
    :title="title"
    :subtitle="subtitle"
    width="460px"
    :tone="tone === 'primary' ? 'primary' : tone === 'info' ? 'info' : tone"
    :loading="loading"
    :close-on-overlay="!loading"
    @close="close"
  >
    <template #status>
      <span class="base-confirm-modal__icon" :class="`is-${tone}`">
        <component :is="toneIcon" :size="18" />
      </span>
    </template>

    <template #body>
      <div class="base-confirm-modal__body">
        <p v-for="(line, index) in descriptionLines" :key="index" class="base-confirm-modal__line">
          {{ line }}
        </p>
        <p v-if="!descriptionLines.length" class="base-confirm-modal__line is-empty">请确认是否继续。</p>
        <!-- 【可选扩展内容区】
             供调用方补充说明文字之外的表单 / 明细（例如「退货原因」输入框）。
             默认不渲染任何内容，纯文字确认的用法完全不受影响。 -->
        <slot name="body" />
      </div>
    </template>

    <template #footer>
      <button class="base-confirm-modal__btn" type="button" :disabled="loading" @click="close">
        {{ cancelText }}
      </button>
      <button
        class="base-confirm-modal__btn is-primary"
        :class="`is-${tone}`"
        type="button"
        :disabled="loading"
        @click="confirm"
      >
        {{ loading ? '处理中...' : confirmText }}
      </button>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ================================================================
   BaseConfirmModal · 内容层
   ------------------------------------------------------------
   外壳（遮罩 / 头部 / 底部操作条）全部来自 BaseModal，
   这里只负责「图标 + 说明文字 + 底部两个按钮」的排版。
   颜色一律走 CSS 令牌，三套配色方案自动适配。
   ================================================================ */

.base-confirm-modal__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  flex-shrink: 0;
}

.base-confirm-modal__icon.is-danger {
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
}

.base-confirm-modal__icon.is-warning {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-strong);
}

.base-confirm-modal__icon.is-primary {
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary-text);
}

.base-confirm-modal__icon.is-info {
  background: var(--spd-p-info-bg);
  color: var(--spd-p-info-strong);
}

.base-confirm-modal__body {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.base-confirm-modal__line {
  margin: 0;
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-loose);
  white-space: pre-line;
}

.base-confirm-modal__line.is-empty {
  color: var(--spd-p-text-muted);
}

/* ---------- 底部按钮 ---------- */
.base-confirm-modal__btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 34px;
  padding: 0 18px;
  border: 1px solid var(--spd-p-border-strong);
  border-radius: var(--spd-p-control-radius, 6px);
  background: var(--spd-p-bg);
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  line-height: 1;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}

.base-confirm-modal__btn:hover:not(:disabled) {
  background: var(--spd-p-bg-muted);
  border-color: var(--spd-p-text-muted);
  color: var(--spd-p-text-strong);
}

.base-confirm-modal__btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.base-confirm-modal__btn.is-primary {
  border-color: var(--spd-p-primary-strong);
  background: var(--spd-p-primary);
  color: var(--spd-p-bg);
}

.base-confirm-modal__btn.is-primary:hover:not(:disabled) {
  background: var(--spd-p-primary-strong);
  border-color: var(--spd-p-primary-strong);
  color: var(--spd-p-bg);
}

.base-confirm-modal__btn.is-danger {
  border-color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger);
  color: var(--spd-p-bg);
}

.base-confirm-modal__btn.is-danger:hover:not(:disabled) {
  background: var(--spd-p-danger-strong);
  border-color: var(--spd-p-danger-strong);
  color: var(--spd-p-bg);
}

.base-confirm-modal__btn.is-warning {
  border-color: var(--spd-p-warning-strong);
  background: var(--spd-p-warning);
  color: var(--spd-p-bg);
}

.base-confirm-modal__btn.is-warning:hover:not(:disabled) {
  background: var(--spd-p-warning-strong);
  border-color: var(--spd-p-warning-strong);
  color: var(--spd-p-bg);
}
</style>
