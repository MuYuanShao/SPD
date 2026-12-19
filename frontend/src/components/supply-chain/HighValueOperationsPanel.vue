<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ClipboardCheck, FileCheck2, RefreshCw, Search } from '@lucide/vue'
import PaginationControls from '../common/PaginationControls.vue'
import {
  bindHighValuePatient,
  fetchClosureList,
  receiveHighValueBillingCallback
} from '../../api/operationalClosure'
import { formatApiErrorText, formatStatusText } from '../../utils/chineseDisplay'

const loading = ref(false)
const actionError = ref('')
const actionOk = ref('')
const rows = ref<Record<string, unknown>[]>([])
const total = ref(0)
const currentPage = ref(1)
const pageSize = ref(20)
const action = reactive<{ busy: 'bind' | 'charge' | '' }>({ busy: '' })

const form = reactive({
  patientNo: '',
  patientNameMasked: '',
  uniqueCodes: '',
  codeType: 'uniqueCode',
  externalChargeNo: ''
})

function notifyError(text: string) { actionError.value = text }
function notifyOk(text: string) { actionOk.value = text; actionError.value = '' }
function clearMessages() { actionError.value = ''; actionOk.value = '' }

async function loadData() {
  loading.value = true
  try {
    const result = await fetchClosureList('high-value', {
      page: String(currentPage.value),
      size: String(pageSize.value)
    })
    rows.value = result.rows ?? []
    total.value = result.total ?? 0
  } catch (error) {
    notifyError(formatApiErrorText(error, '高值计费记录加载失败'))
  } finally {
    loading.value = false
  }
}

async function bindPatient() {
  if (!form.patientNo.trim() || !form.uniqueCodes.trim()) {
    notifyError('请填写患者号和高值耗材码')
    return
  }
  if (action.busy || !window.confirm('确认将 ' + form.uniqueCodes + ' 绑定患者 ' + form.patientNo + '？绑定不扣库，计费回传后扣库。')) return
  action.busy = 'bind'
  try {
    const uniqueCode = form.uniqueCodes.trim()
    const result = await bindHighValuePatient({
      patientNo: form.patientNo.trim(),
      patientNameMasked: form.patientNameMasked.trim(),
      [form.codeType]: uniqueCode
    })
    const code = (result as Record<string, unknown>)?.uniqueCode || uniqueCode || ''
    notifyOk(`唯一码 ${code} 已绑定患者 ${form.patientNo}`)
    await loadData()
  } catch (error) {
    notifyError(formatApiErrorText(error, '高值患者绑定失败'))
  } finally {
    action.busy = ''
  }
}

async function submitCharge() {
  if (!form.uniqueCodes.trim() || !form.externalChargeNo.trim()) {
    notifyError('请填写高值耗材码和外部计费流水号')
    return
  }
  action.busy = 'charge'
  try {
    const uniqueCode = form.uniqueCodes.trim()
    const result = await receiveHighValueBillingCallback({
      patientNo: form.patientNo.trim(),
      patientNameMasked: form.patientNameMasked.trim(),
      [form.codeType]: uniqueCode,
      quantity: 1,
      externalChargeNo: form.externalChargeNo.trim()
    })
    const chargeNo = (result as Record<string, unknown>)?.chargeNo || (result as Record<string, unknown>)?.recordNo || ''
    notifyOk(`已登记高值计费回执：${chargeNo}`)
    form.externalChargeNo = ''
    await loadData()
  } catch (error) {
    notifyError(formatApiErrorText(error, '高值计费回传失败'))
  } finally {
    action.busy = ''
  }
}

function changePage(value: number) { currentPage.value = value; loadData() }
function changeSize(value: number) {
  if (value === pageSize.value) return
  pageSize.value = value
  currentPage.value = 1
  loadData()
}

onMounted(loadData)
</script>

<template>
  <div class="hv-ops-panel" aria-label="高值耗材计费操作">
    <p v-if="actionError" class="inline-message is-error" role="alert">{{ actionError }}</p>
    <p v-if="actionOk" class="inline-message is-ok" role="status">{{ actionOk }}</p>

    <section class="hv-ops-card">
      <div class="section-title">
        <ClipboardCheck :size="20" />
        <div>
          <h3>高值患者绑定</h3>
          <p class="hv-ops-section-description">绑定仅记录患者关联。首次有效计费回传后扣库一件并生成实销应付。</p>
        </div>
      </div>
      <div class="hv-ops-form">
        <label><span>患者号</span><input v-model.trim="form.patientNo" placeholder="门诊 / 住院号" /></label>
        <label><span>码类型</span><select v-model="form.codeType"><option value="uniqueCode">唯一码</option><option value="udiCode">UDI码</option></select></label>
        <label class="wide-field"><span>高值耗材码</span>
          <input v-model.trim="form.uniqueCodes" placeholder="每次扫描一个码" />
        </label>
        <label><span>患者姓名</span><input v-model.trim="form.patientNameMasked" placeholder="脱敏姓名" /></label>
        <div class="hv-ops-actions">
          <SpdButton label="绑定患者" tone="primary" :disabled="!!action.busy || loading" @click="bindPatient">
          <template #icon><ClipboardCheck :size="18" /></template>
        </SpdButton>
        </div>
      </div>
    </section>

    <section class="hv-ops-card">
      <div class="section-title">
        <FileCheck2 :size="20" />
        <div>
          <h3>HIS / 麻醉 / 手麻计费回传</h3>
          <p class="hv-ops-section-description">已绑定扣库的实例仅登记计费回执，未扣库的实例首次计费时扣库。</p>
        </div>
      </div>
      <div class="hv-ops-form">
        <label class="wide-field"><span>外部计费流水</span>
          <input v-model.trim="form.externalChargeNo" placeholder="HIS / AIMS / 手麻 计费流水号" />
        </label>
        <div class="hv-ops-actions">
          <SpdButton tone="primary" :disabled="!!action.busy || loading" @click="submitCharge">
          <template #icon><FileCheck2 :size="18" /></template>
          {{ action.busy === 'charge' ? '回传中…' : '登记计费回执' }}
        </SpdButton>
          <SpdButton label="刷新列表" tone="primary" :disabled="loading" @click="loadData">
          <template #icon><RefreshCw :size="16" /></template>
        </SpdButton>
        </div>
      </div>
    </section>

    <section class="hv-ops-card">
      <div class="section-title">
        <Search :size="20" />
        <h3>高值计费记录</h3>
      </div>
      <div class="table-scroll hv-ops-table-scroll">
        <table class="master-table purchase-table">
          <thead>
            <tr>
              <th>计费单号</th>
              <th>患者</th>
              <th>唯一码</th>
              <th>商品</th>
              <th>数量 / 金额</th>
              <th>状态</th>
              <th>时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading">
              <td colspan="7" class="approval-empty">正在加载高值计费记录…</td>
            </tr>
            <tr v-else-if="!rows.length">
              <td colspan="7" class="approval-empty">暂无高值计费记录</td>
            </tr>
            <tr v-for="row in rows" v-else :key="String(row.bizNo || row.chargeNo || row.id)">
              <td>{{ row.bizNo || row.chargeNo || row.recordNo || '-' }}</td>
              <td>
                <strong>{{ row.patientNo || row.deptName || '-' }}</strong>
                <span v-if="row.patientNameMasked" class="muted-cell">{{ row.patientNameMasked }}</span>
              </td>
              <td>
                <strong>{{ row.uniqueCode || row.uid || '-' }}</strong>
                <span v-if="row.udiCode" class="muted-cell">UDI: {{ row.udiCode }}</span>
              </td>
              <td>
                <strong>{{ row.productName || '-' }}</strong>
                <span class="muted-cell">{{ row.productCode || '' }}</span>
              </td>
              <td>
                <strong>{{ row.chargeQuantity ?? row.quantity ?? 1 }}</strong>
                <span class="muted-cell">{{ row.chargeAmount !== undefined && row.chargeAmount !== null ? `¥ ${Number(row.chargeAmount).toFixed(2)}` : row.amount ? `¥ ${Number(row.amount).toFixed(2)}` : '' }}</span>
              </td>
              <td>
                <SpdStatusChip
                  :tone="row.status === 'pending_confirm' ? 'warning' : 'success'"
                  :label="formatStatusText(row.status)"
                />
              </td>
              <td>{{ row.createTime || row.settlementTime || '-' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <PaginationControls
        :page="currentPage"
        :size="pageSize"
        :total="total"
        :loading="loading"
        @change-page="changePage"
        @change-size="changeSize"
      />
    </section>
  </div>
</template>

<style scoped>
.hv-ops-card {
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--spd-radius-md, 10px);
  background: var(--md-bg-card, var(--spd-p-bg));
  box-shadow: var(--spd-p-shadow-1);
  padding: 18px 20px 20px;
  display: grid;
  gap: 14px;
}

.hv-ops-card .section-title {
  display: flex;
  align-items: center;
  gap: 12px;
}

.hv-ops-card .section-title h3 {
  margin: 0;
  font-size: var(--spd-font-size-lg);
  font-weight: 600;
  color: var(--spd-text-heading, var(--spd-p-text));
}

.hv-ops-section-description {
  margin: 2px 0 0;
  color: var(--md-text-secondary, var(--spd-p-info));
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
}

.hv-ops-form {
  display: grid;
  grid-template-columns: repeat(4, minmax(160px, 1fr));
  gap: 12px 14px;
  align-items: end;
}

.hv-ops-form label {
  display: grid;
  gap: 6px;
  min-width: 0;
  color: var(--md-text-secondary, var(--spd-p-info));
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.hv-ops-form input {
  min-height: 32px;
  height: 32px;
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--spd-radius-sm, 6px);
  padding: 0 11px;
  background: var(--md-bg-card, var(--spd-p-bg));
  color: var(--spd-text-primary, var(--spd-p-info-bg));
  font-size: var(--spd-font-size-base);
}

.hv-ops-form .wide-field {
  grid-column: span 2;
}

.hv-ops-actions {
  grid-column: span 4;
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  border-top: 1px dashed var(--md-border-soft, var(--spd-border-subtle));
  padding-top: 12px;
}

.hv-ops-table-scroll {
  max-height: 60vh;
  overflow: auto;
}

.inline-message {
  margin: 0;
  padding: 10px 14px;
  border: 1px solid var(--md-border, var(--spd-border-subtle));
  border-radius: var(--md-radius, 6px);
  background: var(--md-bg-card, var(--spd-p-bg));
  color: var(--spd-text-primary, var(--spd-p-info-bg));
  font-size: var(--spd-font-size-base);
}

.inline-message.is-error {
  border-color: var(--spd-p-danger-border);
  background: var(--spd-p-danger-bg);
  color: var(--spd-p-danger-strong);
}

.inline-message.is-ok {
  border-color: var(--spd-p-success-border);
  background: var(--spd-p-success-bg);
  color: var(--spd-p-success-text);
}

.muted-cell {
  display: block;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  font-size: var(--spd-font-size-sm);
  font-weight: 400;
}

.approval-empty {
  text-align: center;
  color: var(--md-text-muted, var(--spd-text-tertiary));
  padding: 18px 12px;
}

@media (max-width: 1080px) {
  .hv-ops-form { grid-template-columns: repeat(2, minmax(160px, 1fr)); }
  .hv-ops-form .wide-field { grid-column: span 2; }
  .hv-ops-actions { grid-column: span 2; }
}

@media (max-width: 720px) {
  .hv-ops-form { grid-template-columns: 1fr; }
  .hv-ops-form .wide-field { grid-column: span 1; }
  .hv-ops-actions { grid-column: span 1; }
}

</style>

<style scoped>
/* =====================================================================
   高值耗材计费操作 — 标准化重构
   ---------------------------------------------------------------------
   结构与标准页一致：
     操作条（spd-action-bar） → 列表卡片（MdDataTableCard，含表格 + 分页）
   业务表单收敛进弹窗，页面不再常驻大段输入区。
   ===================================================================== */
.hv-ops-panel {
  display: grid;
  gap: 12px;
}

/* ---------- 列表卡片 ----------
   卡片自带 1px 外框（MdDataTableCard 标准），
   这里只压平内部表格包裹层，避免「框套框」。 */
.hv-ops-card :deep(.ulc-table-wrap) {
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
}

/* ---------- 弹窗 ----------
   弹窗外壳（遮罩 / 头部 / 底部操作条 / 滚动区）统一由
   frontend/src/components/common/BaseModal.vue 提供；
   本页只保留弹窗**内容**的排版规则。 */
.hv-ops-dialog-hint {
  margin: 0 0 14px;
  color: var(--spd-p-text-secondary);
  font-size: var(--spd-font-size-sm);
  line-height: var(--spd-lh-base);
}

.hv-ops-dialog-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 14px;
}

.hv-ops-dialog-grid label {
  display: grid;
  gap: 6px;
  min-width: 0;
}

.hv-ops-dialog-grid label.is-wide {
  grid-column: 1 / -1;
}

.hv-ops-dialog-grid label > span {
  color: var(--spd-p-field-label);
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
}

.hv-ops-dialog-grid label > span em {
  color: var(--spd-p-danger);
  font-style: normal;
}

.hv-ops-dialog-grid input {
  box-sizing: border-box;
  min-height: var(--spd-p-field-height);
  height: var(--spd-p-field-height);
  border: 1px solid var(--spd-p-border);
  border-radius: var(--spd-p-field-radius, 6px);
  padding: 0 11px;
  background: var(--spd-p-field-bg);
  color: var(--spd-p-text-primary);
  font-size: var(--spd-font-size-base);
}

.hv-ops-dialog-grid input:focus {
  border-color: var(--spd-p-primary);
  outline: none;
}

.hv-ops-dialog-foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 640px) {
  .hv-ops-dialog-grid {
    grid-template-columns: 1fr;
  }
  .hv-ops-dialog-grid label.is-wide {
    grid-column: auto;
  }
}
</style>
