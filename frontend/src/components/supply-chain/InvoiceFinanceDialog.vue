<script setup lang="ts">
import { computed, ref } from 'vue'
import { applyInvoiceFinance, fetchInvoiceFinance, type FinanceAction, type FinanceCommand,
  type InvoiceFinance, type PostingStrategy } from '../../api/invoiceFinance'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'
import BaseConfirmModal from '../common/BaseConfirmModal.vue'
import SpdButton from '../common/SpdButton.vue'

const emit = defineEmits<{ changed: [] }>()
const auth = useAuthStore()
const notify = useNotify()
const writable = computed(() => auth.canWrite('invoice-management'))
const statuses = { open: '开放', closed: '业务已关账', pending_reopen: '反关账待审批', finance_closed: '财务已关账' }
const strategies = { consumption: '消耗记账', estimate: '结算暂估', invoice: '票据核对后记账' }
const kinds = { ...strategies, offset: '暂估核销' }
const due = ref('')
const actions = { 'due-date': '保存到期日', configure: '保存记账方式', post: '整期记账', pay: '登记付款', close: '业务关账',
  'finance-close': '财务关账', 'request-reopen': '申请反关账', 'approve-reopen': '同意反关账', 'reject-reopen': '驳回申请' }
const now = new Date()
const period = ref(now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0'))
const open = ref(false)
const busy = ref(false)
const state = ref<InvoiceFinance>()
const strategy = ref<PostingStrategy>('invoice')
const invoiceNo = ref('')
const amount = ref('')
const reference = ref('')
const reason = ref('')
const error = ref('')
const selected = computed(() => state.value?.invoices.find(i => i.invoiceNo === invoiceNo.value))
const units = (n: number) => Math.round(Number(n) * 10000)
const remaining = (i: InvoiceFinance['invoices'][number]) => (units(i.amount) - units(i.paid)) / 10000
const blocked = computed(() => state.value?.payments.length ? '已付款，不能反关账'
  : state.value?.entries.some(e => e.kind === 'invoice' || e.kind === 'consumption') ? '已正式记账，不能反关账' : '')
const money = (n: number) => Number(n).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 4 })
const review = computed(() => state.value?.canReview && auth.canWrite('settlement-reconciliation')
  && Number(state.value.requesterId) !== auth.currentUser?.userId)
const confirmOpen = ref(false)
const pending = ref<{ action: FinanceAction; body: FinanceCommand; description: string }>()

function show(data: InvoiceFinance) {
  state.value = data
  strategy.value = data.strategy
  invoiceNo.value = amount.value = reference.value = reason.value = ''
}

async function load() {
  if (busy.value) return
  open.value = true
  state.value = undefined
  error.value = ''
  invoiceNo.value = amount.value = reference.value = reason.value = ''
  if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(period.value)) {
    error.value = '请选择有效账月'
    return
  }
  busy.value = true
  try {
    show(await fetchInvoiceFinance(period.value))
  } catch (e) {
    error.value = e instanceof Error ? e.message : '账月数据加载失败，请重试'
  } finally {
    busy.value = false
  }
}

function ask(action: FinanceAction) {
  const data = state.value
  if (!data || busy.value || !writable.value || confirmOpen.value) return
  const body: FinanceCommand = { period: data.period }
  let detail = ''
  if (action === 'due-date') {
    if (!selected.value) return
    body.invoiceNo = selected.value.invoiceNo
    body.reference = due.value
    detail = body.invoiceNo + (due.value ? ' 到期日 ' + due.value : ' 清除到期提醒')
  } else if (action === 'pay') {
    const bill = selected.value
    if (!bill) return notify.warning('请选择发票')
    const value = Number(amount.value)
    if (!/^\d+(\.\d{1,2})?$/.test(amount.value) || value <= 0 || value > remaining(bill))
      return notify.warning('付款金额须大于零、不超过未付金额，最多两位小数')
    if (!reference.value.trim()) return notify.warning('请填写付款凭证号')
    body.invoiceNo = bill.invoiceNo
    body.amount = value
    body.reference = reference.value.trim()
    detail = `${bill.supplierName} · ${bill.invoiceNo}\n凭证 ${body.reference}，登记 ${money(value)} 元。仅记录已付款结果，不发起资金支付。`
  } else if (action === 'configure') {
    body.strategy = strategy.value
    detail = strategies[strategy.value]
  } else if (action === 'request-reopen' || action === 'reject-reopen') {
    body.reason = reason.value.trim()
    if (!body.reason) return notify.warning('请填写原因')
    detail = body.reason
  } else if (action === 'post') detail = '按已保存的方式执行整期记账 · ' + strategies[data.strategy]
  else if (action === 'finance-close') detail = '财务关账后不能通过反关账重新开放。'
  else if (action === 'close') detail = '关账后停止本期记账及付款登记。'
  else detail = data.reason || ''
  pending.value = { action, body, description: `确认对 ${data.period} 执行「${actions[action]}」？\n${detail}` }
  confirmOpen.value = true
}

async function submit() {
  const command = pending.value
  if (!command || busy.value || !writable.value) return
  busy.value = true
  try {
    show(await applyInvoiceFinance(command.action, command.body))
    notify.success(actions[command.action] + '成功')
    emit('changed')
  } catch (e) {
    notify.error(e instanceof Error ? e.message : '操作失败，请刷新账月核对结果')
  } finally {
    busy.value = false
    confirmOpen.value = false
    pending.value = undefined
  }
}
</script>

<template>
  <SpdButton label="记账与付款" tone="neutral" @click="load" />
  <BaseModal :open="open" title="记账与付款" subtitle="发票管理" width="1060px"
    :close-on-overlay="false" @close="!busy && !confirmOpen && (open = false)">
    <template #body>
      <div class="finance-body">
        <div class="finance-line">
          <label>账月 <input v-model="period" class="md-input" type="month" :disabled="busy" @change="load" /></label>
          <SpdButton label="刷新账月" tone="neutral" :disabled="busy" @click="load" />
          <strong v-if="state">{{ statuses[state.status] }} · {{ strategies[state.strategy] }}</strong>
          <span v-if="busy">处理中…</span>
        </div>
        <p v-if="error" role="alert">{{ error }}</p>
        <template v-if="state">
          <div v-if="writable && state.status === 'open'" class="finance-line">
            <label>记账方式
              <select v-model="strategy" class="md-input" :disabled="busy">
                <option v-for="(name, key) in strategies" :key="key" :value="key">{{ name }}</option>
              </select>
            </label>
            <SpdButton label="保存记账方式" :disabled="busy || strategy === state.strategy" @click="ask('configure')" />
            <SpdButton label="整期记账" :disabled="busy || strategy !== state.strategy" @click="ask('post')" />
            <SpdButton label="业务关账" :disabled="busy || strategy !== state.strategy" @click="ask('close')" />
          </div>
          <p v-if="state.reason">流程原因　{{ state.reason }}</p>
          <div v-if="writable && state.status === 'closed'" class="finance-line">
            <span v-if="blocked">{{ blocked }}</span>
            <input v-else v-model="reason" class="md-input" maxlength="500" placeholder="反关账申请原因" aria-label="反关账申请原因" />
            <SpdButton label="申请反关账" :disabled="busy || !!blocked" @click="ask('request-reopen')" />
            <SpdButton v-if="auth.canWrite('settlement-reconciliation')" label="财务关账" :disabled="busy" @click="ask('finance-close')" />
          </div>
          <div v-if="writable && review && state.status === 'pending_reopen'" class="finance-line">
            <input v-model="reason" class="md-input" maxlength="500" placeholder="驳回原因" aria-label="驳回原因" />
            <SpdButton label="驳回申请" :disabled="busy" @click="ask('reject-reopen')" />
            <SpdButton label="同意反关账" :disabled="busy" @click="ask('approve-reopen')" />
          </div>
          <details v-if="state.dueInvoices?.length" open>
            <summary>全部月份到期发票 · {{ state.dueInvoices.length }} 张</summary>
            <p>提醒金额按已核验票面金额减去已登记付款计算。发生退费或冲销时，请核对最新结算明细后再登记付款。</p>
            <div class="finance-scroll">
              <div v-for="i in state.dueInvoices" :key="i.invoiceNo">{{ i.dueDate }} 到期 · {{ i.period }} 开票 · {{ i.supplierName }} · {{ i.invoiceNo }} · 票面未付 {{ money(i.unpaid) }} 元</div>
            </div>
          </details>
          <strong>发票付款 · 按发票日期归月，仅登记财务已支付的金额</strong>
          <div v-if="writable && state.status === 'open' && selected" class="finance-line">
            <span>{{ selected.invoiceNo }} · 未付 {{ money(remaining(selected)) }} 元</span>
            <input v-model="due" type="date" class="md-input" aria-label="付款到期日（可选）" />
            <SpdButton label="保存到期日" :disabled="busy" @click="ask('due-date')" />
            <input v-model.trim="amount" class="md-input" inputmode="decimal" aria-label="付款金额" placeholder="付款金额（元）" />
            <input v-model="reference" class="md-input" maxlength="80" aria-label="付款凭证号" placeholder="付款凭证号" />
            <SpdButton label="登记付款" tone="primary" :disabled="busy" @click="ask('pay')" />
          </div>
          <div class="finance-scroll">
            <table class="spd-modal-table">
              <thead><tr><th>发票编号</th><th>供应商</th><th>到期日</th><th>票面金额</th><th>已付</th><th>未付</th><th v-if="writable && state.status === 'open'">操作</th></tr></thead>
              <tbody>
                <tr v-for="bill in state.invoices" :key="bill.invoiceNo">
                  <td>{{ bill.invoiceNo }}</td><td>{{ bill.supplierName }}</td><td>{{ bill.dueDate || '未设置' }}</td><td>{{ money(bill.amount) }}</td>
                  <td>{{ money(bill.paid) }}</td><td>{{ money(remaining(bill)) }}</td>
                  <td v-if="writable && state.status === 'open'">
                    <SpdButton label="选择发票" :disabled="busy || remaining(bill) <= 0" @click="invoiceNo = bill.invoiceNo; due = bill.dueDate || ''; amount = reference = ''" />
                  </td>
                </tr>
                <tr v-if="!state.invoices.length"><td colspan="6">本月暂无发票</td></tr>
              </tbody>
            </table>
          </div>
          <strong>付款登记记录</strong>
          <div class="finance-scroll">
            <table class="spd-modal-table">
              <thead><tr><th>发票编号</th><th>凭证号</th><th>金额（元）</th><th>登记时间</th></tr></thead>
              <tbody>
                <tr v-for="item in state.payments" :key="item.reference">
                  <td>{{ item.invoiceNo }}</td><td>{{ item.reference }}</td><td>{{ money(item.amount) }}</td><td>{{ item.createTime }}</td>
                </tr>
                <tr v-if="!state.payments.length"><td colspan="4">本月暂无付款记录</td></tr>
              </tbody>
            </table>
          </div>
          <strong>记账记录 · 暂估按结算月归集</strong>
          <div class="finance-scroll">
            <table class="spd-modal-table">
              <thead><tr><th>类型</th><th>来源单号</th><th>金额（元）</th><th>记账时间</th></tr></thead>
              <tbody>
                <tr v-for="item in state.entries" :key="item.kind + item.sourceNo">
                  <td>{{ kinds[item.kind] }}</td><td>{{ item.sourceNo }}</td><td>{{ money(item.amount) }}</td><td>{{ item.createTime }}</td>
                </tr>
                <tr v-if="!state.entries.length"><td colspan="4">本月暂无记账记录</td></tr>
              </tbody>
            </table>
          </div>
        </template>
      </div>
    </template>
    <template #footer><SpdButton label="关闭" :disabled="busy || confirmOpen" @click="open = false" /></template>
  </BaseModal>
  <BaseConfirmModal v-model:open="confirmOpen" :title="pending ? actions[pending.action] : '确认操作'"
    :description="pending?.description" :loading="busy" confirm-text="确认执行" @confirm="submit" />
</template>

<style scoped>
.finance-body { display: grid; gap: 12px; grid-template-columns: minmax(0, 1fr); }
.finance-line { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.finance-line .md-input { width: 176px; max-width: 100%; }
.finance-body p { margin: 0; overflow-wrap: anywhere; }
.finance-scroll { max-height: 210px; overflow: auto; }
.finance-scroll table { min-width: 620px; width: 100%; }
.finance-scroll td { overflow-wrap: anywhere; }
</style>
