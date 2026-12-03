<script setup lang="ts">
/**
 * InventoryEventDetailDialog — 库存交易流水「详情」弹窗
 * =====================================================================
 * 产品诉求：
 *   「将『详情』按钮的弹窗替换为 BaseModal 标准组件，
 *     去掉现在多余的嵌套和排版混乱问题。」
 *
 * 因此本组件：
 *   1. **只负责内容**，弹窗外壳完全交给全局标准组件 BaseModal
 *      （components/common/BaseModal.vue）——不再手写遮罩 / 头部 / 底部样式；
 *   2. 正文按语义分区（SectionTitle），字段用**无边框**栅格排布，
 *      不再有「框套框」双层边框的小方块；
 *   3. 全部字段与原右侧抽屉保持一致，信息不丢失。
 *
 * 数据来源：库存交易流水列表行 → fetchInventoryEventDetail(eventNo)，
 *   事件明细由父组件通过 :detail 传入（父组件负责加载与错误处理）。
 */
import { computed } from 'vue'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../common/SpdStatusChip.vue'
import SectionTitle from '../common/SectionTitle.vue'
import EmptyState from '../common/EmptyState.vue'
import StatusMessage from '../common/StatusMessage.vue'
import type { InventoryEventDetail } from '../../api/inventory'

const props = defineProps<{
  open: boolean
  /** 事件明细；为空表示仍在加载 */
  detail?: InventoryEventDetail | null
  /** 是否正在加载明细 */
  loading?: boolean
  /** 备注展示文案（由父组件归一化后传入） */
  remark?: string
  /** 来源单据是否可跳转（权限判断结果） */
  canOpenSource?: boolean
  /** 来源单据跳转回调 */
  onOpenSource?: () => void
}>()

const emit = defineEmits<{
  (e: 'close'): void
}>()

function text(value: unknown, fallback = '-') {
  if (value === null || value === undefined) return fallback
  const raw = String(value).trim()
  return raw === '' ? fallback : raw
}

function price(value: unknown) {
  if (value === null || value === undefined || String(value).trim() === '') return '-'
  const amount = Number(value)
  return Number.isFinite(amount) ? `¥ ${amount.toFixed(2)}` : text(value)
}

function number(value: unknown, digits = 2) {
  if (value === null || value === undefined || value === '') return '-'
  const amount = Number(value)
  return Number.isFinite(amount) ? amount.toFixed(digits) : text(value)
}

function signed(value: unknown, digits = 2) {
  if (value === null || value === undefined || value === '') return '-'
  const amount = Number(value)
  if (!Number.isFinite(amount)) return text(value)
  return `${amount > 0 ? '+' : ''}${amount.toFixed(digits)}`
}

/** 事件类别 → 状态条色调：数量类主色，调价类警示色 */
const categoryTone = computed<SpdStatusChipTone>(() =>
  props.detail?.eventCategory === 'valuation' ? 'warning' : 'primary'
)

const categoryLabel = computed(() =>
  props.detail?.eventCategory === 'valuation' ? '调价事件' : '数量事件'
)

/** 弹窗标题：交易类型名称；加载中用固定文案 */
const modalTitle = computed(() =>
  props.detail ? text(props.detail.transactionTypeName) : '库存流水详情'
)

/** 弹窗副标题：事件号 + 商品 + 库房 */
const modalSubtitle = computed(() => {
  const d = props.detail
  if (!d) return '库存交易流水 · 事件详情'
  return [text(d.eventNo), text(d.productName), text(d.warehouseName)].join(' · ')
})

/** 事件基本字段（事件身份 / 归属 / 数量） */
const eventFields = computed(() => {
  const d = props.detail
  if (!d) return []
  return [
    { label: '事件号', value: text(d.eventNo), mono: true },
    { label: '交易类型', value: text(d.transactionTypeName) },
    { label: '科室', value: text(d.deptName, '无科室归属') },
    { label: '库房', value: text(d.warehouseName) },
    { label: '发生时间', value: text(d.eventTime) },
    { label: '数量变动', value: d.eventCategory === 'valuation' ? '0.0000' : signed(d.qtyChange, 4), mono: true }
  ]
})

/** 商品字段（商品身份 / 批次 / 证照） */
const productFields = computed(() => {
  const d = props.detail
  if (!d) return []
  return [
    { label: '商品名称', value: text(d.productName) },
    { label: '商品编码', value: text(d.productCode), mono: true },
    { label: '规格型号', value: text(d.specModel) },
    { label: '计量单位', value: text(d.unit) },
    { label: '系统批次', value: text(d.batchNo), mono: true },
    { label: '生产批号', value: text(d.productionBatchNo), mono: true },
    { label: '注册证号', value: text(d.registrationNo), mono: true },
    { label: '结存数量', value: number(d.qtyAfter, 4), mono: true }
  ]
})

/** 厂商与价格字段 */
const partnerFields = computed(() => {
  const d = props.detail
  if (!d) return []
  return [
    { label: '生产厂家', value: text(d.manufacturerName) },
    { label: '供应商', value: text(d.supplierName) },
    { label: '事件单价', value: price(d.unitPrice), mono: true },
    { label: '事件金额', value: price(d.amount), mono: true }
  ]
})

/** 调价事件专有字段（调价前 / 调价后 / 影响数量 / 价值变化） */
const valuationFields = computed(() => {
  const d = props.detail
  if (!d || d.eventCategory !== 'valuation') return []
  return [
    { label: '调价前单价', value: price(d.oldUnitPrice), mono: true },
    { label: '调价后单价', value: price(d.newUnitPrice), mono: true },
    { label: '影响数量', value: number(d.affectedQty, 4), mono: true },
    { label: '价值变化', value: `¥ ${signed(d.valueChange)}`, mono: true }
  ]
})

/** 来源单据 */
const sourceNo = computed(() => text(props.detail?.sourceBizNo))
const sourceLinkable = computed(() =>
  Boolean(props.canOpenSource && props.detail?.sourceBizNo)
)

/**
 * 点击来源单据：先执行跳转，再关闭弹窗。
 *
 * ⚠️ 顺序很重要：跳转必须**先于** emit('close')，
 *    否则父组件的 closeDetail() 会把 detail 置空，
 *    随后的 onOpenSource 回调就拿不到事件数据，跳转会被静默跳过。
 */
function openSource() {
  if (!sourceLinkable.value) return
  props.onOpenSource?.()
  emit('close')
}
</script>

<template>
  <BaseModal
    :open="open"
    :title="modalTitle"
    :subtitle="modalSubtitle"
    size="lg"
    @close="emit('close')"
  >
    <template #status>
      <SpdStatusChip :tone="categoryTone" :label="categoryLabel" />
    </template>

    <template #body>
      <StatusMessage v-if="loading" message="正在加载流水详情..." tone="info" />

      <div v-else-if="detail" class="ied-content">
        <!-- 事件信息 -->
        <section class="ied-section">
          <SectionTitle title="事件信息" :level="4" />
          <dl class="ied-fields">
            <div v-for="field in eventFields" :key="field.label" class="ied-field">
              <dt>{{ field.label }}</dt>
              <dd :class="{ mono: field.mono }">{{ field.value }}</dd>
            </div>
          </dl>
        </section>

        <!-- 商品与批次 -->
        <section class="ied-section">
          <SectionTitle title="商品与批次" :level="4" />
          <dl class="ied-fields">
            <div v-for="field in productFields" :key="field.label" class="ied-field">
              <dt>{{ field.label }}</dt>
              <dd :class="{ mono: field.mono }">{{ field.value }}</dd>
            </div>
          </dl>
        </section>

        <!-- 厂商与计价 -->
        <section class="ied-section">
          <SectionTitle title="厂商与计价" :level="4" />
          <dl class="ied-fields">
            <div v-for="field in partnerFields" :key="field.label" class="ied-field">
              <dt>{{ field.label }}</dt>
              <dd :class="{ mono: field.mono }">{{ field.value }}</dd>
            </div>
          </dl>
        </section>

        <!-- 调价信息（仅调价事件） -->
        <section v-if="valuationFields.length" class="ied-section">
          <SectionTitle title="调价信息" :level="4" />
          <dl class="ied-fields">
            <div v-for="field in valuationFields" :key="field.label" class="ied-field">
              <dt>{{ field.label }}</dt>
              <dd :class="{ mono: field.mono }">{{ field.value }}</dd>
            </div>
          </dl>
        </section>

        <!-- 来源单据 -->
        <section class="ied-section">
          <SectionTitle title="来源单据" :level="4" />
          <dl class="ied-fields">
            <div class="ied-field">
              <dt>来源单据</dt>
              <dd>
                <button v-if="sourceLinkable" class="ied-source-link" type="button" @click="openSource">
                  {{ sourceNo }}
                </button>
                <template v-else>{{ sourceNo }}</template>
              </dd>
            </div>
            <div class="ied-field">
              <dt>快照来源</dt>
              <dd>{{ detail.snapshotOrigin === 'captured' ? '事件发生时固化' : '历史迁移补录' }}</dd>
            </div>
          </dl>
        </section>

        <!-- 追溯对象 -->
        <section class="ied-section">
          <SectionTitle title="追溯对象" :level="4" />
          <div v-if="detail.traceCodes?.length" class="ied-trace-list">
            <div v-for="trace in detail.traceCodes" :key="trace.traceCodeId" class="ied-trace-item">
              <strong class="mono">{{ trace.packageLabelNo || trace.udiCode || trace.uniqueCode || trace.traceCodeId }}</strong>
              <span>{{ trace.traceType }} · 数量 {{ trace.linkedQuantity }}</span>
            </div>
          </div>
          <EmptyState v-else message="该事件未关联唯一码或定数包标签" align="left" />
        </section>

        <!-- 备注 -->
        <section class="ied-section">
          <SectionTitle title="备注" :level="4" />
          <p class="ied-remark">{{ remark || detail.remark || '无' }}</p>
        </section>
      </div>

      <EmptyState v-else message="暂无流水详情" align="left" />
    </template>

    <template #footer>
      <div class="ied-foot-actions">
        <SpdButton label="关闭" tone="neutral" @click="emit('close')" />
      </div>
    </template>

    <template #foot-hint>
      库存流水为只读记录，如需调整请到对应业务单据处理
    </template>
  </BaseModal>
</template>

<style scoped>
/* ================================================================
   库存交易流水 · 详情弹窗（内容层）
   ----------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部 / 滚动）全部由 BaseModal 提供，
   本文件**只描述正文内容的排版**，不再手写弹窗样式：
     - 字段栅格无边框（不再画小方块框，避免框套框）；
     - 分区之间靠留白 + SectionTitle 标题分隔；
     - 文字统一深色（--spd-p-text-strong），底色纯白由 BaseModal 保证。
   ================================================================ */
.ied-content {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.ied-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

/* 字段栅格：只留间距，不画任何边框 */
.ied-fields {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px 20px;
  margin: 0;
}

.ied-field {
  min-width: 0;
}

.ied-field dt {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
  line-height: var(--spd-lh-tight);
}

.ied-field dd {
  margin: 2px 0 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.ied-field dd.mono {
  font-family: var(--spd-font-family-mono);
}

/* 来源单据跳转链接 */
.ied-source-link {
  border: 0;
  padding: 0;
  background: none;
  color: var(--spd-p-primary);
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.ied-source-link:hover {
  text-decoration: underline;
}

/* 追溯对象：条目靠留白 + 浅底分隔，不叠边框 */
.ied-trace-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ied-trace-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  padding: 7px 10px;
  border-radius: 8px;
  background: var(--spd-p-bg-subtle);
}

.ied-trace-item strong {
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-sm);
}

.ied-trace-item span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  white-space: nowrap;
}

.ied-remark {
  margin: 0;
  padding: 9px 12px;
  border-radius: 8px;
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-text);
  font-size: var(--spd-font-size-base);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

/* 底部操作区：BaseModal 已右对齐，这里只补一个与 footer 插槽的对齐 */
.ied-foot-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

@media (max-width: 900px) {
  .ied-fields {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
