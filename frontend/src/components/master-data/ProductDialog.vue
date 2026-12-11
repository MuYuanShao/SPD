<script setup lang="ts">
import CatalogAdditionalFields from "./CatalogAdditionalFields.vue"
import { X } from '@lucide/vue'
import type { PartnerOption } from '../../api/masterData'

const props = defineProps<{
  open: boolean
  saving?: boolean
  form: Record<string, unknown> & { additionalFields?: Record<string, string | null> }
  manufacturerOptions: PartnerOption[]
  supplierOptions: PartnerOption[]
}>()

defineEmits<{
  (event: 'close'): void
  (event: 'save'): void
}>()

/**
 * 选择厂家时自动回填该厂家的生产许可证号。
 */
function handleManufacturerChange() {
  const name = String(props.form.manufacturerName ?? '')
  const option = props.manufacturerOptions.find((item) => item.name === name)
  if (option) {
    props.form.productionLicenseNo = option.licenseNo ?? ''
  }
}

/**
 * 选择供应商时自动回填该供应商的经营许可证号。
 */
function handleSupplierChange() {
  const name = String(props.form.supplierName ?? '')
  const option = props.supplierOptions.find((item) => item.name === name)
  if (option) {
    props.form.businessLicenseNo = option.businessLicenseNo ?? ''
  }
}
</script>

<template>
  <div v-if="open" class="attachment-preview-mask" @click.self="!saving && $emit('close')">
    <section class="supplier-dialog product-dialog" role="dialog" aria-modal="true">
      <header>
        <div>
          <p>医院目录</p>
          <h3>新增商品</h3>
        </div>
        <SpdButton icon-only variant="ghost" tone="neutral" type="button" aria-label="关闭" :disabled="saving" @click="$emit('close')">
          <template #icon><X :size="18" /></template>
        </SpdButton>
      </header>
      <form class="product-dialog-form" @submit.prevent="$emit('save')">
        <div class="product-dialog-scroll">
          <section class="product-dialog-section">
            <h4>基础信息</h4>
            <div class="supplier-form-grid compact">
              <label>
                <span>商品编码</span>
                <input :disabled="saving" v-model.trim="form.productCode" placeholder="留空时使用招采子编码或系统自动编码" />
              </label>
              <label>
                <span>商品名称</span>
                <input :disabled="saving" v-model.trim="form.productName" required />
              </label>
              <label><span>商品通用名</span><input v-model.trim="form.genericName" maxlength="100" :disabled="saving" /></label>
              <label><span>商品别名</span><input v-model.trim="form.aliasName" maxlength="150" :disabled="saving" /></label>
              <label>
                <span>规格型号</span>
                <input :disabled="saving" v-model.trim="form.specModel" required />
              </label>
              <label><span>品牌</span><input :disabled="saving" v-model.trim="form.brand" /></label>
              <label>
                <span>生产厂家</span>
                <el-select :disabled="saving" v-model="form.manufacturerName" popper-class="spd-select-popper" placeholder="请选择生产厂家" @change="handleManufacturerChange">
                  <el-option label="" value="" />
                  <el-option
                    v-for="item in manufacturerOptions"
                    :key="item.code"
                    :label="`${item.name}（${item.code}）${item.status === 1 ? '' : ' · 已停用'}`"
                    :value="item.name"
                    :disabled="item.status !== 1"
                  />
                </el-select>
              </label>
              <label>
                <span>供应商</span>
                <el-select :disabled="saving" v-model="form.supplierName" popper-class="spd-select-popper" placeholder="请选择供应商" @change="handleSupplierChange">
                  <el-option label="" value="" />
                  <el-option
                    v-for="item in supplierOptions"
                    :key="item.code"
                    :label="`${item.name}（${item.code}）${item.status === 1 ? '' : ' · 已停用'}`"
                    :value="item.name"
                    :disabled="item.status !== 1"
                  />
                </el-select>
              </label>
              <label>
                <span>单位</span>
                <input :disabled="saving" v-model.trim="form.unit" required />
              </label>
              <label><span>储存条件</span><input :disabled="saving" v-model.trim="form.storageCondition" /></label>
            </div>
          </section>

          <section class="product-dialog-section">
            <h4>价格采购与分类</h4>
            <div class="supplier-form-grid compact">
              <label><span>单价</span><input :disabled="saving" v-model="form.purchasePrice" type="number" min="0" step="0.0001" /></label>
              <label><span>零售价</span><input :disabled="saving" v-model="form.retailPrice" type="number" min="0" step="0.0001" /></label>
              <label><span>最小采购量</span><input :disabled="saving" v-model="form.minPurchaseQty" type="number" min="0" step="0.0001" /></label>
              <label><span>采购单位</span><input :disabled="saving" v-model.trim="form.purchaseUnit" /></label>
              <label><span>中包装数量</span><input :disabled="saving" v-model="form.conversionRate" type="number" min="0" step="0.000001" /></label>
              <label><span>采购包装数量</span><input :disabled="saving" v-model="form.purchasePackageQty" type="number" min="0" step="0.0001" /></label>
              <label><span>合同编码</span><input :disabled="saving" v-model.trim="form.contractCode" /></label>
              <label><span>一级分类</span><input :disabled="saving" v-model.trim="form.firstCategory" /></label>
              <label><span>二级分类</span><input :disabled="saving" v-model.trim="form.secondCategory" /></label>
              <label><span>三级分类</span><input :disabled="saving" v-model.trim="form.thirdCategory" /></label>
              <label><span>招采子编码</span><input :disabled="saving" v-model.trim="form.tenderSubCode" /></label>
            </div>
          </section>

          <section class="product-dialog-section">
            <h4>资质信息</h4>
            <div class="supplier-form-grid compact">
              <label><span>UDI编码</span><input :disabled="saving" v-model.trim="form.udiCode" /></label>
              <label><span>注册证号</span><input :disabled="saving" v-model.trim="form.registrationNo" /></label>
              <label><span>注册证有效期</span><input :disabled="saving" v-model="form.registrationExpireDate" type="date" /></label>
              <label><span>生产许可证号</span><input :disabled="saving" v-model.trim="form.productionLicenseNo" /></label>
              <label><span>经营许可证号</span><input :disabled="saving" v-model.trim="form.businessLicenseNo" /></label>
            </div>
          </section>

          <section class="product-dialog-section">
            <h4>业务属性</h4>
            <div class="dialog-toggle-row">
              <label><input :disabled="saving" v-model="form.volumeBased" type="checkbox" /> 是否带量</label>
              <label><input :disabled="saving" v-model="form.centralizedProcurement" type="checkbox" /> 是否集采</label>
              <label><input :disabled="saving" v-model="form.domestic" type="checkbox" /> 是否国产</label>
              <label><input :disabled="saving" v-model="form.chargeable" type="checkbox" /> 是否收费</label>
              <label><input :disabled="saving" v-model="form.highValue" type="checkbox" /> 是否高值</label>
              <label><input :disabled="saving" v-model="form.coldChain" type="checkbox" /> 是否冷链</label>
              <label><input :disabled="saving" v-model="form.quotaManaged" type="checkbox" /> 是否定数管理</label>
              <label><input :disabled="saving" v-model="form.keyMonitored" type="checkbox" /> 重点监控</label>
            </div>
          </section>
          <CatalogAdditionalFields v-model="form.additionalFields" :readonly="saving" />
        </div>

        <div class="product-dialog-actions">
          <SpdButton label="取消" tone="neutral" :disabled="saving" @click="$emit('close')"></SpdButton>
          <SpdButton tone="success" type="submit" :disabled="saving">
          {{ saving ? '提交中...' : '保存' }}
        </SpdButton>
        </div>
      </form>
    </section>
  </div>
</template>

<style scoped>
.product-dialog {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.product-dialog-actions {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 10px;
  flex: none;
  border-top: 1px solid var(--line);
  background: var(--spd-p-bg);
  padding: 10px 18px;
  position: sticky;
  bottom: 0;
  z-index: 2;
  box-shadow: var(--spd-p-shadow-1);
}

.product-dialog-actions .btn {
  min-height: 32px !important;
  height: 32px !important;
  padding: 0 16px !important;
  font-size: var(--spd-font-size-base) !important;
  border-radius: var(--spd-radius, 6px) !important;
  border: 1px solid var(--spd-border-default, var(--spd-p-border)) !important;
  background: var(--spd-bg-container, var(--spd-p-bg)) !important;
  color: var(--spd-text-primary, var(--spd-p-text-secondary)) !important;
  font-weight: 500 !important;
  display: inline-flex !important;
  align-items: center !important;
  gap: 6px;
  cursor: pointer;
  box-shadow: none !important;
  box-sizing: border-box;
}

.product-dialog-actions .btn:hover {
  border-color: var(--primary, var(--spd-p-info)) !important;
  color: var(--primary, var(--spd-p-info)) !important;
  background: var(--spd-primary-bg, var(--spd-p-info-bg)) !important;
}

.product-dialog-actions .btn.btn-primary {
  background: var(--primary, var(--spd-p-info)) !important;
  border-color: var(--primary, var(--spd-p-info)) !important;
  color: var(--spd-p-bg) !important;
  box-shadow: var(--spd-p-shadow-1);
}

.product-dialog-actions .btn.btn-primary:hover {
  background: var(--primary-strong, var(--spd-p-info-text)) !important;
  border-color: var(--primary-strong, var(--spd-p-info-text)) !important;
  color: var(--spd-p-bg) !important;
}

</style>

<style scoped>
/* ================================================================
   ProductDialog · 内容区样式
   ------------------------------------------------------------
   弹窗外壳（遮罩 / 头部 / 底部操作条）已迁移到
   frontend/src/components/common/BaseModal.vue，
   与「详情」弹窗（HospitalProductDetailDialog）**完全同一套外壳**，
   保证「详情」与「修改」内外样式毫无差别。
   本文件只保留**表单内容**的样式。
   ================================================================ */

.product-dialog-form {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

/* 表单内容：白色底，分组之间只用一条细分隔线（不套卡片） */
.product-dialog-scroll {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 0;
  padding: 0;
  background: var(--spd-p-bg);
}

/* 分组标题：左侧 3px 主色竖条 + 标题下方细分隔线（与标准弹窗同款） */
.product-dialog-section h4 {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  padding: 12px 0 10px 10px;
  border-bottom: 1px solid var(--spd-p-border-subtle);
  color: var(--spd-p-text-strong);
  font-size: var(--spd-font-size-base);
  font-weight: 700;
}

.product-dialog-section h4::before {
  content: "";
  position: absolute;
  left: 0;
  top: 14px;
  bottom: 12px;
  width: 3px;
  border-radius: 3px;
  background: var(--spd-p-accent-bar-gradient);
}

/* 分组之间：一条细分隔线，而不是各自的边框框 */
.product-dialog-section + .product-dialog-section {
  border-top: 1px solid var(--spd-p-border-subtle);
}

.product-dialog-section .supplier-form-grid {
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 10px 12px;
  padding: 12px 0 14px;
}

.product-dialog-section .dialog-toggle-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 0 4px;
}

.product-dialog-section .dialog-toggle-row label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 28px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--spd-border-default, var(--spd-p-border));
  border-radius: var(--spd-radius, 6px);
  background: var(--spd-bg-container, var(--spd-p-bg));
  color: var(--spd-text-primary, var(--spd-p-text-secondary));
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  cursor: pointer;
  box-sizing: border-box;
  white-space: nowrap;
}

.product-dialog-section .dialog-toggle-row label:hover {
  border-color: var(--primary, var(--spd-p-info));
  color: var(--primary, var(--spd-p-info));
  background: var(--spd-primary-bg, var(--spd-p-info-bg));
}

.product-dialog-section .dialog-toggle-row input[type="checkbox"] {
  width: 14px;
  height: 14px;
  cursor: pointer;
  accent-color: var(--primary, var(--spd-p-info));
}

/* 底部操作条由 BaseModal 提供（纯白底 + 1px 上边框 + 按钮右对齐），
   这里不再重复定义，避免与公共组件产生两套样式。 */

/* 表单输入 32px 统一 */
.product-dialog-section .supplier-form-grid label {
  display: flex !important;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.product-dialog-section .supplier-form-grid label > span {
  color: var(--spd-text-secondary, var(--spd-p-text-muted)) !important;
  font-size: var(--spd-font-size-sm) !important;
  font-weight: 500 !important;
}

.product-dialog-section .supplier-form-grid input,
.product-dialog-section .supplier-form-grid select {
  min-height: 32px !important;
  height: 32px !important;
  border: 1px solid var(--spd-border-default, var(--spd-p-border)) !important;
  border-radius: var(--spd-radius, 6px) !important;
  padding: 0 10px !important;
  background: var(--spd-bg-container, var(--spd-p-bg)) !important;
  color: var(--spd-text-primary, var(--spd-p-text-secondary)) !important;
  font-size: var(--spd-font-size-base) !important;
  transition: all 0.18s ease;
  box-sizing: border-box;
  width: 100%;
}

.product-dialog-section .supplier-form-grid input:focus,
.product-dialog-section .supplier-form-grid select:focus {
  border-color: var(--primary, var(--spd-p-info)) !important;
  outline: 0 !important;
  box-shadow: var(--spd-p-shadow-1);
}

.product-dialog-section .supplier-form-grid input[readonly] {
  background: var(--spd-bg-page, var(--spd-p-bg-muted)) !important;
  color: var(--spd-text-tertiary, var(--spd-p-text-muted)) !important;
  cursor: not-allowed;
}

.product-dialog-section .supplier-form-grid select:disabled {
  background: var(--spd-bg-page, var(--spd-p-bg-muted)) !important;
  color: var(--spd-text-tertiary, var(--spd-p-text-muted)) !important;
  cursor: not-allowed;
}
</style>
