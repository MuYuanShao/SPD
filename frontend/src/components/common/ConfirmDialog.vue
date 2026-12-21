<script setup lang="ts">
/**
 * SpdConfirmDialog — 通用确认弹窗
 *
 * 用于所有"危险/重要操作"前需要二次确认的场景（停用、删除、驳回等）。
 *
 * 【外壳统一】
 *   本组件的**外壳**（遮罩 / 标题 / 底部按钮条）全部复用全站唯一标准组件
 *   `BaseModal`，因此天然满足：绝对居中、浅色遮罩（绝不纯黑）、
 *   纯白内容区、按钮右对齐、ESC / 点击遮罩关闭。
 *   之前这里是自绘外壳（`.spd-confirm-mask` + `.spd-confirm-panel`），
 *   与标准弹窗不是一套视觉系统，已在「全系统弹窗统一」中收敛掉。
 *
 * 【与 BaseConfirmModal 的区别】
 *   - `BaseConfirmModal.vue`：只做「图标 + 说明 + 两按钮」的精简确认；
 *   - `SpdConfirmDialog.vue`（本组件）：额外支持 `details` 高亮明细列表
 *     与 `hideCancel` 提示型用法，能力更强，是本组件存在的理由。
 *
 * 用法：
 *   <SpdConfirmDialog
 *     v-model:open="confirmOpen"
 *     title="停用商品"
 *     description="停用后该商品不可用于新订单，是否继续？"
 *     confirm-text="确认停用"
 *     tone="danger"
 *     :loading="loading"
 *     @confirm="handleConfirm"
 *   />
 *
 * Props:
 *   - open:        是否显示（v-model:open）
 *   - title:       弹窗标题（默认"请确认"）
 *   - description: 描述/原因（支持字符串或数组分段）
 *   - details:     可选高亮信息（数组或对象），如"共 3 个商品将被停用"
 *   - tone:        'danger' | 'warning' | 'primary' | 'success' | 'info'
 *                  决定确认按钮颜色、图标、强调色
 *   - confirmText: 确认按钮文字（默认"确认"）
 *   - cancelText:  取消按钮文字（默认"取消"）
 *   - loading:     提交中状态（按钮置 loading 并 disable）
 *   - hideCancel:  隐藏取消按钮（仅用于提示型弹窗）
 *   - width:       弹窗宽度（默认 460px）
 *
 * Emits:
 *   - confirm: 用户点击确认
 *   - cancel:  用户点击取消/关闭
 *   - update:open
 */
import { AlertTriangle, AlertOctagon, Check, CheckCircle2, Info, ShieldAlert } from '@lucide/vue'
import { computed } from 'vue'
import BaseModal from './BaseModal.vue'

const props = withDefaults(
  defineProps<{
    open: boolean
    title?: string
    description?: string | string[]
    details?: string | string[]
    tone?: 'danger' | 'warning' | 'primary' | 'success' | 'info'
    confirmText?: string
    cancelText?: string
    loading?: boolean
    hideCancel?: boolean
    width?: string
  }>(),
  {
    title: '请确认操作',
    description: '',
    details: undefined,
    tone: 'warning',
    confirmText: '确认',
    cancelText: '取消',
    loading: false,
    hideCancel: false,
    width: '460px'
  }
)

const emit = defineEmits<{
  (e: 'confirm'): void
  (e: 'cancel'): void
  (e: 'update:open', value: boolean): void
}>()

const toneIcon = computed(() => {
  switch (props.tone) {
    case 'danger':
      return AlertOctagon
    case 'warning':
      return AlertTriangle
    case 'success':
      return CheckCircle2
    case 'primary':
      return ShieldAlert
    case 'info':
    default:
      return Info
  }
})

const descriptionLines = computed<string[]>(() => {
  if (Array.isArray(props.description)) return props.description
  if (typeof props.description === 'string' && props.description) return [props.description]
  return []
})

const detailLines = computed<string[]>(() => {
  if (!props.details) return []
  if (Array.isArray(props.details)) return props.details
  if (typeof props.details === 'string') return [props.details]
  return []
})

function handleConfirm() {
  if (props.loading) return
  emit('confirm')
}

function handleCancel() {
  if (props.loading) return
  emit('cancel')
  emit('update:open', false)
}
</script>

<template>
  <BaseModal
    :open="open"
    :title="title"
    :width="width"
    :tone="tone === 'primary' ? 'primary' : tone === 'success' ? 'success' : tone === 'info' ? 'info' : tone"
    :loading="loading"
    :close-on-overlay="!loading"
    @close="handleCancel"
  >
    <template #status>
      <span class="spd-confirm-icon" :class="`is-${tone}`">
        <component :is="toneIcon" :size="18" />
      </span>
    </template>

    <template #body>
      <div v-if="descriptionLines.length || detailLines.length" class="spd-confirm-body">
        <p v-for="(line, idx) in descriptionLines" :key="idx" class="spd-confirm-desc">
          {{ line }}
        </p>
        <ul v-if="detailLines.length" class="spd-confirm-details">
          <li v-for="(line, idx) in detailLines" :key="`d-${idx}`">{{ line }}</li>
        </ul>
        <slot name="extra" />
      </div>
    </template>

    <template #footer>
      <SpdButton
        v-if="!hideCancel"
        tone="neutral"
        :disabled="loading"
        @click="handleCancel"
      >
        {{ cancelText }}
      </SpdButton>
      <SpdButton
        :tone="tone === 'primary' ? 'primary' : tone"
        :label="loading ? '处理中...' : confirmText"
        :loading="loading"
        :disabled="loading"
        @click="handleConfirm">
        <template v-if="tone === 'danger'" #icon>
          <AlertOctagon :size="16" />
        </template>
        <template v-else-if="tone === 'success'" #icon>
          <CheckCircle2 :size="16" />
        </template>
        <template v-else-if="tone === 'warning'" #icon>
          <AlertTriangle :size="16" />
        </template>
        <template v-else-if="tone === 'info'" #icon>
          <Info :size="16" />
        </template>
        <template v-else #icon>
          <Check :size="16" />
        </template>
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ================================================================
   SpdConfirmDialog · 内容层
   ------------------------------------------------------------
   外壳（遮罩 / 头部 / 底部操作条）全部来自 BaseModal，
   这里只负责「图标 + 说明文字 + 明细列表」的排版。
   颜色一律走 CSS 令牌，三套配色方案自动适配。
   ================================================================ */

.spd-confirm-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  flex-shrink: 0;
}

.spd-confirm-icon.is-danger {
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
}

.spd-confirm-icon.is-warning {
  background: var(--spd-p-warning-bg);
  color: var(--spd-p-warning-strong);
}

.spd-confirm-icon.is-primary {
  background: var(--spd-p-primary-bg);
  color: var(--spd-p-primary-text);
}

.spd-confirm-icon.is-success {
  background: var(--spd-p-success-bg);
  color: var(--spd-p-success-strong);
}

.spd-confirm-icon.is-info {
  background: var(--spd-p-info-bg);
  color: var(--spd-p-info-strong);
}

.spd-confirm-body {
  display: grid;
  gap: 10px;
}

.spd-confirm-desc {
  margin: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-loose);
}

.spd-confirm-details {
  margin: 0;
  padding: 10px 14px;
  list-style: none;
  background: linear-gradient(135deg, var(--spd-p-warning-bg) 0%, var(--spd-p-warning-bg) 100%);
  border-left: 3px solid var(--spd-p-warning);
  border-radius: 8px;
  display: grid;
  gap: 4px;
}

.spd-confirm-details li {
  color: var(--spd-p-danger-text);
  font-size: var(--spd-font-size-sm);
  line-height: 1.5;
}

.spd-confirm-details li::before {
  content: '•';
  margin-right: 6px;
  color: var(--spd-p-warning-strong);
  font-weight: 700;
}

.is-danger .spd-confirm-details {
  background: linear-gradient(135deg, var(--spd-p-danger-bg) 0%, var(--spd-p-danger-bg) 100%);
  border-left-color: var(--spd-p-danger);
}
.is-danger .spd-confirm-details li { color: var(--spd-p-danger-strong); }
.is-danger .spd-confirm-details li::before { color: var(--spd-p-danger); }

.is-success .spd-confirm-details {
  background: linear-gradient(135deg, var(--spd-p-primary-bg) 0%, var(--spd-p-success-bg) 100%);
  border-left-color: var(--spd-p-success);
}
.is-success .spd-confirm-details li { color: var(--spd-p-success-strong); }
.is-success .spd-confirm-details li::before { color: var(--spd-p-success); }

.is-info .spd-confirm-details {
  background: linear-gradient(135deg, var(--spd-p-info-bg) 0%, var(--spd-p-border) 100%);
  border-left-color: var(--spd-p-info);
}
.is-info .spd-confirm-details li { color: var(--spd-p-info-strong); }
.is-info .spd-confirm-details li::before { color: var(--spd-p-info); }
</style>
