<script setup lang="ts">
import { Edit3, Save } from '@lucide/vue'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

defineProps<{
  open: boolean
  saving?: boolean
  form: Record<string, unknown>
}>()

defineEmits<{
  (event: 'close'): void
  (event: 'save'): void
}>()
</script>

<template>
  <BaseModal
    :open="open"
    size="lg"
    title="批量修改"
    subtitle="医院商品目录"
    :loading="saving"
    @close="!saving && $emit('close')"
  >
    <template #body>
      <form class="batch-product-form" @submit.prevent="$emit('save')">
        <section class="batch-product-section" aria-labelledby="batch-product-fields-heading">
          <div class="batch-product-section-heading">
            <Edit3 :size="19" aria-hidden="true" />
            <div>
              <strong id="batch-product-fields-heading">待修改字段</strong>
              <span>只填写需要变更的字段，其余保持原值</span>
            </div>
          </div>

          <label>
            <span>是否带量</span>
            <el-select :disabled="saving" v-model="form.volumeBased" popper-class="spd-select-popper" aria-label="是否带量">
              <el-option label="不修改" value="" />
              <el-option label="是" value="是" />
              <el-option label="否" value="否" />
            </el-select>
          </label>
          <label>
            <span>是否国产</span>
            <el-select :disabled="saving" v-model="form.domestic" popper-class="spd-select-popper" aria-label="是否国产">
              <el-option label="不修改" value="" />
              <el-option label="是" value="是" />
              <el-option label="否" value="否" />
            </el-select>
          </label>
          <label>
            <span>单价</span>
            <input :disabled="saving" v-model="form.purchasePrice" type="number" min="0" step="0.0001" />
          </label>
          <label>
            <span>单位</span>
            <input :disabled="saving" v-model.trim="form.unit" />
          </label>
          <label>
            <span>注册证号</span>
            <input :disabled="saving" v-model.trim="form.registrationNo" />
          </label>
          <label>
            <span>合同编码</span>
            <input :disabled="saving" v-model.trim="form.contractCode" />
          </label>
          <label>
            <span>一级分类</span>
            <input :disabled="saving" v-model.trim="form.firstCategory" />
          </label>
          <label>
            <span>二级分类</span>
            <input :disabled="saving" v-model.trim="form.secondCategory" />
          </label>
          <label>
            <span>三级分类</span>
            <input :disabled="saving" v-model.trim="form.thirdCategory" />
          </label>
          <label>
            <span>是否收费</span>
            <el-select :disabled="saving" v-model="form.chargeable" popper-class="spd-select-popper" aria-label="是否收费">
              <el-option label="不修改" value="" />
              <el-option label="是" value="是" />
              <el-option label="否" value="否" />
            </el-select>
          </label>
        </section>
      </form>
    </template>

    <template #foot-hint>
      一次修改多条商品属性，留空的字段表示不修改
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" :disabled="saving" @click="$emit('close')"></SpdButton>
      <SpdButton label="保存" tone="success" type="button" :disabled="saving" :loading="saving" @click="$emit('save')">
        <template #icon><Save :size="16" /></template>
        {{ saving ? '正在保存...' : '保存' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ============================================================
   批量修改弹窗 —— 内容区样式
   ------------------------------------------------------------
   外壳（遮罩 / 头部 / 底部操作条）已迁移到
   frontend/src/components/common/BaseModal.vue，与全站标准弹窗一致。
   本文件只保留字段区与分组标题的样式。
   ============================================================ */

/* 关闭按钮 */
.batch-product-header .btn-icon {
  flex: none;
  width: 32px;
  height: 32px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--spd-p-border);
  border-radius: 6px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text-muted);
  cursor: pointer;
  transition: all 160ms ease;
}

.batch-product-header .btn-icon:hover:not(:disabled) {
  border-color: var(--spd-p-success-text);
  color: var(--spd-p-success-text);
  background: var(--spd-p-primary-bg);
}

/* ===== 表单 ===== */
.batch-product-form {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  gap: 12px;
  padding: 14px 18px 16px;
  overflow-y: auto;
}

/* ===== 字段区：浅底卡片 ===== */
.batch-product-section {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px 12px;
  padding: 12px;
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
  background: var(--spd-p-bg);
}

.batch-product-section-heading {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  gap: 8px;
  padding-bottom: 4px;
  border-bottom: 1px dashed var(--spd-p-border);
}

.batch-product-section-heading svg {
  flex: none;
  color: var(--spd-p-success-text);
}

.batch-product-section-heading strong {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  font-weight: 700;
}

.batch-product-section-heading span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
}

/* 标签：字号走令牌，随大/中/小三档同步缩放 */
.batch-product-section label {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.batch-product-section label > span {
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
}

.batch-product-section input,
.batch-product-section select {
  min-width: 0;
  max-width: 100%;
  height: 38px;
  padding: 0 10px;
  border: 1px solid var(--spd-p-primary-border);
  border-radius: 7px;
  background: var(--spd-p-bg);
  color: var(--spd-p-text);
  font-family: inherit;
  font-size: var(--spd-font-size-base);
  line-height: var(--spd-lh-tight);
}

.batch-product-section input:focus,
.batch-product-section select:focus {
  outline: none;
  border-color: var(--spd-primary);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--spd-primary) 14%, transparent);
}

.batch-product-section input:disabled,
.batch-product-section select:disabled {
  background: var(--spd-p-bg-subtle);
  color: var(--spd-p-text-muted);
  cursor: not-allowed;
}

/* ===== 底部按钮 ===== */
.batch-product-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding-top: 4px;
}

@media (max-width: 1100px) {
  .batch-product-section {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 760px) {
  .batch-product-section {
    grid-template-columns: 1fr;
  }
}
</style>
