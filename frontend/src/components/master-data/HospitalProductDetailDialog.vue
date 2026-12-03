<script setup lang="ts">
/**
 * HospitalProductDetailDialog — 医院目录「详情」居中弹窗
 * =====================================================================
 * 产品诉求：
 *   1. 详情不再用右侧窄抽屉（470px），改为**居中大弹窗**，宽度加大；
 *   2. 内容区可滚动查阅（头部固定、底部操作固定）；
 *   3. 整体样式美化：分区卡片 + 字段栅格 + 状态标签 + 属性标签。
 *
 * 数据来源：医院目录列表行（page.rows），因此不额外请求接口。
 * 完整档案（含附件、UDI、许可证）仍通过「查看完整详情」进入独立详情页。
 *
 * ⚠️ 弹窗外壳（遮罩 / 头部 / 内容区 / 底部操作条）全部由
 *    frontend/src/components/common/BaseModal.vue 提供，
 *    本组件只负责**内容**（分区卡片 + 字段栅格 + 属性标签）。
 *    本弹窗是全站标准弹窗的视觉标杆，迁移后外观与原实现保持一致。
 */
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { Boxes, FileText, ShieldCheck, Tag } from '@lucide/vue'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'
import SpdStatusChip, { type SpdStatusChipTone } from '../common/SpdStatusChip.vue'
import { formatDateTime } from '../../utils/dateTime'

const props = defineProps<{
  open: boolean
  row: Record<string, unknown> | null
}>()

const emit = defineEmits<{
  (e: 'close'): void
}>()

const router = useRouter()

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

const statusText = computed(() => text(props.row?.status))
const statusTone = computed<SpdStatusChipTone>(() =>
  statusText.value.includes('停') || statusText.value.includes('禁用')
    ? 'danger'
    : statusText.value.includes('启用') || statusText.value.includes('正常')
      ? 'success'
      : 'neutral'
)

/** 属性标签：名称 + 是否命中（后端以「是 / 否」返回） */
const attrTags = computed(() => {
  const row = props.row ?? {}
  const source: Array<{ key: string; text: string }> = [
    { key: 'centralized', text: '集采' },
    { key: 'domestic', text: '国产' },
    { key: 'chargeable', text: '收费' },
    { key: 'keyMonitored', text: '重点监控' },
    { key: 'volumeBased', text: '带量' },
    { key: 'quotaManaged', text: '定数' }
  ]
  return source.map((item) => ({
    ...item,
    hit: String(row[item.key] ?? '') === '是'
  }))
})

const baseFields = computed(() => {
  const row = props.row ?? {}
  return [
    { label: '商品编码', value: text(row.code), mono: true },
    { label: '商品名称', value: text(row.name), strong: true },
    { label: '规格型号', value: text(row.spec) },
    { label: '品牌', value: text(row.brand) },
    { label: '计量单位', value: text(row.unit) },
    { label: '目录单价', value: price(row.price), strong: true }
  ]
})

const partnerFields = computed(() => {
  const row = props.row ?? {}
  return [
    { label: '生产厂家', value: text(row.manufacturer) },
    { label: '供应商', value: text(row.supplier) },
    { label: '创建时间', value: formatDateTime(row.createTime) },
    { label: '最近修改', value: formatDateTime(row.updateTime) }
  ]
})

const classifyFields = computed(() => {
  const row = props.row ?? {}
  return [
    { label: '一级分类', value: text(row.firstCategory) },
    { label: '二级分类', value: text(row.secondCategory) },
    { label: '三级分类', value: text(row.thirdCategory), full: true },
    { label: '注册证号', value: text(row.registrationNo), mono: true },
    { label: '招采子编码', value: text(row.tenderSubCode), mono: true },
    { label: '合同编码', value: text(row.contractCode), mono: true, full: true }
  ]
})

function openFullDetail() {
  const code = text(props.row?.code, '')
  if (!code) return
  emit('close')
  void router.push({ name: 'hospital-product-detail', params: { productCode: code } })
}
</script>

<template>
  <BaseModal
    :open="open && !!row"
    size="lg"
    title="商品详情"
    subtitle="医院目录 · 商品详情"
    @close="emit('close')"
  >
    <template #status>
      <SpdStatusChip :tone="statusTone" :label="statusText" />
    </template>

    <template #body>
      <div class="hpd-content">
        <section class="hpd-section">
          <header class="hpd-section-head">
            <Boxes :size="17" aria-hidden="true" />
            <div>
              <strong>基本信息</strong>
              <span>商品身份、计量单位与价格</span>
            </div>
          </header>
          <dl class="hpd-grid">
            <div v-for="field in baseFields" :key="field.label" class="hpd-field" :class="{ 'is-strong': field.strong }">
              <dt>{{ field.label }}</dt>
              <dd :class="{ mono: field.mono }">{{ field.value }}</dd>
            </div>
          </dl>
        </section>

        <section class="hpd-section">
          <header class="hpd-section-head">
            <FileText :size="17" aria-hidden="true" />
            <div>
              <strong>厂商与时效</strong>
              <span>生产厂家、供应商及维护时间</span>
            </div>
          </header>
          <dl class="hpd-grid">
            <div v-for="field in partnerFields" :key="field.label" class="hpd-field">
              <dt>{{ field.label }}</dt>
              <dd>{{ field.value }}</dd>
            </div>
          </dl>
        </section>

        <section class="hpd-section">
          <header class="hpd-section-head">
            <ShieldCheck :size="17" aria-hidden="true" />
            <div>
              <strong>分类与证照</strong>
              <span>目录分类、注册证与合同信息</span>
            </div>
          </header>
          <dl class="hpd-grid">
            <div v-for="field in classifyFields" :key="field.label" class="hpd-field" :class="{ 'is-full': field.full }">
              <dt>{{ field.label }}</dt>
              <dd :class="{ mono: field.mono }">{{ field.value }}</dd>
            </div>
          </dl>
        </section>

        <section class="hpd-section">
          <header class="hpd-section-head">
            <Tag :size="17" aria-hidden="true" />
            <div>
              <strong>属性标签</strong>
              <span>采购、收费与监控类管理属性</span>
            </div>
          </header>
          <div class="hpd-tags">
            <SpdStatusChip
              v-for="tag in attrTags"
              :key="tag.key"
              :tone="tag.hit ? 'primary' : 'neutral'"
              :label="`${tag.text} · ${tag.hit ? '是' : '否'}`"
              size="sm"
            />
          </div>
        </section>
      </div>
    </template>

    <template #foot-hint>
      附件、UDI 与许可证等完整档案请进入商品详情页查阅
    </template>

    <template #footer>
      <SpdButton label="关闭" tone="neutral" @click="emit('close')"></SpdButton>
      <SpdButton label="查看完整详情" tone="primary" @click="openFullDetail">
        <template #icon><FileText :size="16" /></template>
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ================================================================
   HospitalProductDetailDialog · 内容区样式
   ------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部操作条）已全部迁移到
   frontend/src/components/common/BaseModal.vue，
   本文件只保留**内容**（分区卡片 + 字段栅格 + 属性标签）的样式。
   ================================================================ */

/* 内容容器：纵向排列分区卡片，卡片之间留白（不是「框套框」） */
.hpd-content {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.hpd-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px 16px;
  background: var(--spd-p-bg);
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 10px;
}

.hpd-section-head {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--spd-p-primary-text);
}

.hpd-section-head strong {
  display: block;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

.hpd-section-head span {
  display: block;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}

.hpd-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px 18px;
  margin: 0;
}

.hpd-field {
  min-width: 0;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--spd-p-bg-subtle);
  border: 1px solid transparent;
}

.hpd-field.is-full {
  grid-column: 1 / -1;
}

.hpd-field.is-strong {
  background: color-mix(in srgb, var(--spd-p-primary) 7%, var(--spd-p-bg));
  border-color: color-mix(in srgb, var(--spd-p-primary) 22%, transparent);
}

.hpd-field dt {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
  font-weight: 600;
}

.hpd-field dd {
  margin: 3px 0 0;
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.hpd-field dd.mono {
  font-family: var(--spd-font-family-mono);
}

.hpd-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

@media (max-width: 900px) {
  .hpd-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
