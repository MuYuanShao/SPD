<script setup lang="ts">
/**
 * PurchasePlanDetailDialog — 采购计划「明细 / 配送商」弹窗
 * =====================================================================
 * 【修复】原先这里手写弹窗外壳，遮罩用了 var(--spd-p-text-strong)
 * （深色/纯黑），弹窗底色用了 var(--spd-p-text-on-primary)，
 * 导致「明细/配送商」弹窗出现整片黑底。
 * 【现在】改用全站唯一标准弹窗组件 BaseModal：
 *   - 遮罩 --spd-p-overlay（标准半透明灰）
 *   - 外壳纯白底、1px 细边框、12px 圆角
 *   - 标题栏浅色渐变 + 深色加粗标题 + 3px 主色竖条
 *   - 底部纯白操作条 + 1px 上边框
 */
import { ref, watch } from 'vue'
import { fetchPurchasePlanDetail, updatePurchasePlanSupplier, type PurchasePlanDetail } from '../../api/purchaseOrders'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

const props = defineProps<{ planNo: string }>()
const emit = defineEmits<{ close: []; updated: [] }>()
const auth = useAuthStore()
const notify = useNotify()
const detail = ref<PurchasePlanDetail | null>(null)
const error = ref('')
const loading = ref(false)
const saving = ref(false)
let requestId = 0
watch(() => props.planNo, async (no) => {
  const current = ++requestId
  detail.value = null
  error.value = ''
  if (!no) return
  loading.value = true
  try {
    const result = await fetchPurchasePlanDetail(no)
    if (current === requestId) detail.value = result
  } catch (e) {
    if (current === requestId) error.value = e instanceof Error ? e.message : '采购计划加载失败'
  } finally {
    if (current === requestId) loading.value = false
  }
})
async function save(itemId: number, supplierId: number) {
  const no = props.planNo
  const current = requestId
  saving.value = true
  try {
    const result = await updatePurchasePlanSupplier(no, itemId, supplierId)
    if (props.planNo === no && current === requestId) detail.value = result
    notify.success('明细配送商已保存')
    emit('updated')
  } catch (e) {
    notify.error(e instanceof Error ? e.message : '配送商保存失败')
    if (props.planNo === no && current === requestId) {
      try {
        const result = await fetchPurchasePlanDetail(no)
        if (current === requestId) detail.value = result
      } catch { error.value = '配送商保存失败，请关闭后重新加载计划' }
    }
  } finally { saving.value = false }
}
</script>

<template>
  <BaseModal
    :open="!!planNo"
    :title="`采购计划 ${planNo}`"
    subtitle="采购计划 · 明细与配送商"
    size="lg"
    body-max-height="68vh"
    @close="emit('close')"
  >
    <template #status>
      <span v-if="detail" class="ppd-status">{{ detail.orderNos.length ? `已生成 ${detail.orderNos.length} 张订单` : '尚未生成订单' }}</span>
    </template>
    <template #body>
      <div class="spd-modal-split">
        <div class="spd-modal-split__form">
          <p class="ppd-note">计划支持混合耗材。最终审批通过后，按明细配送商自动生成采购订单。</p>
          <p v-if="loading" class="ppd-empty">正在加载...</p>
          <p v-if="error" class="ppd-error" role="alert">{{ error }}</p>
          <template v-if="detail">
            <p v-if="!detail.canEditSupplier" class="ppd-note">审批已开始或计划已完成，配送商不可修改。</p>
          </template>
        </div>

        <div class="spd-modal-split__table">
          <template v-if="detail">
            <!-- 【列表精简到 6 列】原为 8 列（商品编码 / 商品名称 / 规格 / 数量 /
                 单位 / 计划估价单价 / 计划估价金额 / 配送商），
                 商品编码与名称并入「商品」格，单位并入「数量」格。 -->
            <table class="spd-modal-table ppd-table">
              <thead><tr><th>商品</th><th>规格</th><th>数量</th><th>计划估价单价</th><th>计划估价金额</th><th>配送商</th></tr></thead>
              <tbody><tr v-for="item in detail.items" :key="item.planItemId">
                <td>
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ item.productName }}</span>
                    <span class="cell-stack__sub">{{ item.productCode }}</span>
                  </div>
                </td>
                <td>{{ item.specModel }}</td>
                <td><span class="cell-stack cell-stack--num"><span class="cell-stack__main">{{ item.quantity }}</span><span class="cell-stack__sub">{{ item.unit }}</span></span></td>
                <td>{{ item.unitPrice == null ? '历史未记录' : Number(item.unitPrice).toFixed(4) }}</td><td>{{ item.amount == null ? '历史未记录' : Number(item.amount).toFixed(4) }}</td>
                <td class="ppd-supplier-cell"><template v-if="detail.canEditSupplier && auth.hasPermission('purchase-demand:convert-plan')"><el-select v-model.number="item.supplierId" popper-class="spd-select-popper" :aria-label="`${item.productCode}配送商`" :disabled="saving"><el-option v-for="supplier in detail.suppliers" :key="supplier.supplierId" :label="supplier.supplierName" :value="supplier.supplierId" /></el-select><SpdButton label="保存" tone="success" :disabled="saving" @click="save(item.planItemId,item.supplierId)"></SpdButton></template><span v-else>{{ item.supplierName }}</span></td>
              </tr></tbody>
            </table>
          </template>
          <p v-if="detail && detail.orderNos.length" class="ppd-note">已生成订单：{{ detail.orderNos.join('、') }}</p>
          <p v-else-if="detail" class="ppd-note">尚未生成订单，需完成计划最终审批。</p>
        </div>
      </div>
    </template>
    <template #footer>
      <SpdButton label="关闭" tone="neutral" @click="emit('close')"></SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
.ppd-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ppd-status {
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.ppd-note {
  margin: 0;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
}

.ppd-empty {
  margin: 0;
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-sm);
}

.ppd-error {
  margin: 0;
  color: var(--spd-p-danger-text);
  font-size: var(--spd-font-size-sm);
}

.ppd-table-wrap {
  overflow-x: auto;
  border: 1px solid var(--spd-p-border-subtle);
  border-radius: 8px;
}

.ppd-table {
  min-width: 1000px;
  width: 100%;
}

.ppd-table td {
  white-space: nowrap;
}

.ppd-supplier-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ppd-supplier-cell :deep(.el-select) {
  width: 200px;
}
</style>
