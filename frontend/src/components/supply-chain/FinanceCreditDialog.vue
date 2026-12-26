<script setup lang="ts">
import { computed, ref } from 'vue'
import { fetchCredits, requestCredit, reviewCredit, type FinanceCredit } from '../../api/financeCredit'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

interface Source {
  settlementItemId: number
  settlementNo: string
  productName: string
  settlementQuantity: number
  settlementAmount: number
  settlementSupplier?: string
  unit?: string
}

const emit = defineEmits<{ changed: [] }>()
const auth = useAuthStore()
const notify = useNotify()
const open = ref(false)
const busy = ref(false)
const error = ref('')
const source = ref<Source>()
const review = ref<FinanceCredit>()
const reason = ref('')
const quantity = ref('')
const page = ref(1)
const size = 20
const total = ref(0)
const records = ref<FinanceCredit[]>([])
const labels = { pending: '待审批', approved: '已通过', rejected: '已驳回' }
const title = computed(() => source.value ? '申请财务冲销' : review.value ? '审批财务冲销' : '财务冲销记录')

function apply(row: Source) {
  if (busy.value) return
  source.value = row
  review.value = undefined
  error.value = quantity.value = reason.value = ''
  open.value = true
}
defineExpose({ apply })

async function list(target: number) {
  if (busy.value) return
  source.value = review.value = undefined
  error.value = ''
  records.value = []
  open.value = busy.value = true
  try {
    const result = await fetchCredits(target, size)
    records.value = result.rows
    total.value = result.total
    page.value = target
  } catch (e) {
    error.value = e instanceof Error ? e.message : '冲销记录加载失败'
  } finally { busy.value = false }
}

function canReview(row: FinanceCredit) {
  const actor = auth.currentUser?.userId
  return !!actor && !!row.applicantId && Number(actor) !== Number(row.applicantId) && row.status === 'pending'
}
function select(row: FinanceCredit) {
  if (!canReview(row) || busy.value) return
  reason.value = error.value = ''
  review.value = row
}

async function save(approve?: boolean) {
  if (busy.value) return
  const item = source.value
  const selected = review.value
  if (item && (!/^[1-9]\d*$/.test(quantity.value) || Number(quantity.value) > item.settlementQuantity)) {
    error.value = '冲销数量须为正整数且不得超过原明细数量'
    return
  }
  if (!reason.value.trim()) {
    error.value = item ? '请填写冲销原因' : '请填写审批意见'
    return
  }
  error.value = ''
  busy.value = true
  try {
    if (item) await requestCredit(item.settlementItemId, quantity.value, reason.value.trim())
    else if (selected && canReview(selected) && approve !== undefined) await reviewCredit(selected.id, approve, reason.value.trim())
    else return
  } catch (e) {
    error.value = e instanceof Error ? e.message : '操作失败，请刷新核对结果'
    return
  } finally { busy.value = false }
  notify.success(item ? '冲销申请已提交' : approve ? '冲销已生效' : '申请已驳回')
  emit('changed')
  await list(item ? 1 : page.value)
}
</script>

<template>
  <SpdButton label="财务冲销" tone="neutral" @click="list(1)" />
  <BaseModal :title="title" :open="open" subtitle="结算对账" :width="source || review ? '600px' : '1100px'"
    :show-close="!busy" :close-on-overlay="false" @close="!busy && (open = false)">
    <template #body>
      <p v-if="error" role="alert">{{ error }}</p>
      <div v-if="source || review" class="credit-form">
        <template v-if="source">
          <strong>{{ source.settlementNo }} · 明细 {{ source.settlementItemId }} · {{ source.productName }}</strong>
          <span>{{ source.settlementSupplier }} · 原数量 {{ source.settlementQuantity }} {{ source.unit }} · 原金额 {{ source.settlementAmount }} 元</span>
          <el-input v-model.trim="quantity" aria-label="冲销数量" inputmode="numeric" placeholder="冲销数量（正整数）" :disabled="busy" />
        </template>
        <template v-else-if="review">
          <strong>{{ review.settlementNo }} · 明细 {{ review.settlementItemId }} · {{ review.productName }}</strong>
          <span>{{ review.supplierName }} · 冲销数量 {{ review.quantity }} · 冲销金额 {{ review.amount }} 元</span>
          <span>申请人 {{ review.applicantName }} · {{ review.reason }}</span>
        </template>
        <el-input v-model="reason" type="textarea" :rows="3" maxlength="300" show-word-limit :disabled="busy"
          :aria-label="source ? '冲销原因' : '审批意见'" :placeholder="source ? '冲销原因（必填）' : '审批意见（必填）'" />
        <span>仅限未开票且未付款的原明细。由其他人员审批通过后生成本期负单，库存不变。</span>
      </div>
      <el-table v-else v-loading="busy" :data="records" max-height="460" empty-text="暂无冲销记录">
        <el-table-column label="原结算单 / 明细" min-width="175">
          <template #default="{ row }">{{ row.settlementNo }} / {{ row.settlementItemId }}</template>
        </el-table-column>
        <el-table-column prop="productName" label="商品" min-width="150" />
        <el-table-column prop="supplierName" label="供应商" min-width="160" />
        <el-table-column prop="quantity" label="冲销数量" width="100" />
        <el-table-column prop="unitPrice" label="单价" width="100" />
        <el-table-column prop="amount" label="冲销金额" width="110" />
        <el-table-column prop="applicantName" label="申请人" width="110" />
        <el-table-column prop="reason" label="冲销原因" min-width="160" />
        <el-table-column prop="createdAt" label="申请时间" width="175" />
        <el-table-column prop="reviewerName" label="审批人" width="110" />
        <el-table-column prop="reviewReason" label="审批意见" min-width="160" />
        <el-table-column prop="creditNo" label="负单号" width="180" />
        <el-table-column label="状态" fixed="right" width="110">
          <template #default="{ row }">
            <SpdButton v-if="canReview(row)" label="审批" @click="select(row)" />
            <span v-else>{{ labels[row.status as FinanceCredit['status']] }}</span>
          </template>
        </el-table-column>
      </el-table>
    </template>
    <template #footer>
      <el-pagination v-if="!source && !review" :current-page="page" :page-size="size" :total="total" :disabled="busy"
        layout="total, prev, pager, next" @current-change="list" />
      <SpdButton label="关闭" tone="neutral" :disabled="busy" @click="open = false" />
      <SpdButton v-if="source" label="提交申请" tone="primary" :disabled="busy" @click="save()" />
      <template v-else-if="review">
        <SpdButton label="返回记录" tone="neutral" :disabled="busy" @click="list(page)" />
        <SpdButton label="驳回" tone="neutral" :disabled="busy" @click="save(false)" />
        <SpdButton label="通过并生成负单" tone="primary" :disabled="busy" @click="save(true)" />
      </template>
      <SpdButton v-else label="刷新记录" tone="neutral" :disabled="busy" @click="list(page)" />
    </template>
  </BaseModal>
</template>

<style scoped>
.credit-form { display: grid; gap: 12px; overflow-wrap: anywhere; }
[role="alert"] { color: var(--el-color-danger); }
</style>
