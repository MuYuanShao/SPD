<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ClipboardCheck, FileCheck2, RefreshCw } from '@lucide/vue'
import BaseModal from '../common/BaseModal.vue'
import MdDataTableCard from '../master-data/MdDataTableCard.vue'
import MdPagination from '../master-data/MdPagination.vue'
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

const bindOpen = ref(false)
const chargeOpen = ref(false)

const emptyForm = () => ({
  patientNo: '',
  patientNameMasked: '',
  uniqueCodes: '',
  codeType: 'uniqueCode',
  externalChargeNo: ''
})

const form = reactive(emptyForm())

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / Math.max(pageSize.value, 1))))

function notifyError(text: string) { actionError.value = text }
function notifyOk(text: string) { actionOk.value = text; actionError.value = '' }

let listVersion = 0
async function loadData() {
  const version = ++listVersion
  loading.value = true
  try {
    const result = await fetchClosureList('high-value', {
      page: String(currentPage.value),
      size: String(pageSize.value)
    })
    if (version !== listVersion) return
    rows.value = result.rows ?? []
    total.value = result.total ?? 0
  } catch (error) {
    if (version === listVersion) notifyError(formatApiErrorText(error, '高值计费记录加载失败'))
  } finally {
    if (version === listVersion) loading.value = false
  }
}

function openBindDialog() {
  if (action.busy) return
  Object.assign(form, emptyForm())
  actionError.value = ''
  actionOk.value = ''
  bindOpen.value = true
}

function openChargeDialog() {
  if (action.busy) return
  Object.assign(form, emptyForm())
  actionError.value = ''
  actionOk.value = ''
  chargeOpen.value = true
}

async function bindPatient() {
  if (!bindOpen.value || action.busy) return
  if (!form.patientNo.trim() || !form.uniqueCodes.trim()) {
    notifyError('请填写患者号和高值耗材码')
    return
  }
  if (!window.confirm('确认将 ' + form.uniqueCodes + ' 绑定患者 ' + form.patientNo + '？绑定不扣库，计费回传后扣库。')) return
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
    bindOpen.value = false
    await loadData()
  } catch (error) {
    notifyError(formatApiErrorText(error, '高值患者绑定失败'))
  } finally {
    action.busy = ''
  }
}

async function submitCharge() {
  if (!chargeOpen.value || action.busy) return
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
    chargeOpen.value = false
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
    <p v-if="actionError && !bindOpen && !chargeOpen" class="inline-message is-error" role="alert">{{ actionError }}</p>
    <p v-if="actionOk" class="inline-message is-ok" role="status">{{ actionOk }}</p>

    <MdDataTableCard class="hv-ops-list" :loading="loading">
      <template #toolbar>
        <SpdButton label="绑定患者" tone="primary" :disabled="!!action.busy || loading" @click="openBindDialog">
          <template #icon><ClipboardCheck :size="16" /></template>
        </SpdButton>
        <SpdButton label="计费回传" tone="success" :disabled="!!action.busy || loading" @click="openChargeDialog">
          <template #icon><FileCheck2 :size="16" /></template>
        </SpdButton>
        <SpdButton label="刷新" tone="neutral" :disabled="loading" @click="loadData">
          <template #icon><RefreshCw :size="16" /></template>
        </SpdButton>
      </template>

      <div class="hv-ops-table-scroll">
        <table class="master-table compact-table">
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

      <template #pagination>
        <MdPagination
          :page="currentPage"
          :total-pages="totalPages"
          :total="total"
          :size="pageSize"
          :loading="loading"
          @update:page="changePage"
          @update:size="changeSize"
        />
      </template>
    </MdDataTableCard>

    <BaseModal
      :open="bindOpen"
      title="高值患者绑定"
      width="640px"
      confirm-text="绑定患者"
      :loading="action.busy === 'bind'"
      @close="!action.busy && (bindOpen = false)"
      @confirm="bindPatient"
    >
      <template #body>
        <p v-if="actionError" class="inline-message is-error" role="alert">{{ actionError }}</p>
        <p class="hv-ops-dialog-hint">扫描唯一码并指定患者号，把高值耗材与具体患者绑定后再回传计费。</p>
        <div class="hv-ops-dialog-grid">
          <label>
            <span>患者号 <em>*</em></span>
            <input :disabled="!!action.busy" v-model.trim="form.patientNo" class="md-input" placeholder="门诊 / 住院号" />
          </label>
          <label>
            <span>患者姓名</span>
            <input :disabled="!!action.busy" v-model.trim="form.patientNameMasked" class="md-input" placeholder="脱敏姓名" />
          </label>
          <label class="is-wide">
            <span>高值唯一码 <em>*</em></span>
            <el-select :disabled="!!action.busy" v-model="form.codeType" aria-label="码类型" popper-class="spd-select-popper"><el-option label="唯一码" value="uniqueCode" /><el-option label="UDI码" value="udiCode" /></el-select>
            <input :disabled="!!action.busy" v-model.trim="form.uniqueCodes" class="md-input" placeholder="每次扫描一个码" />
          </label>
        </div>
      </template>
    </BaseModal>

    <BaseModal
      :open="chargeOpen"
      title="计费回传并扣减"
      width="640px"
      confirm-text="计费回传并扣减"
      :loading="action.busy === 'charge'"
      @close="!action.busy && (chargeOpen = false)"
      @confirm="submitCharge"
    >
      <template #body>
        <p v-if="actionError" class="inline-message is-error" role="alert">{{ actionError }}</p>
        <p class="hv-ops-dialog-hint">收到 HIS、AIMS、手麻系统计费流水后，按唯一码扣减高值库存并写入计费事件。</p>
        <div class="hv-ops-dialog-grid">
          <label>
            <span>患者号</span>
            <input :disabled="!!action.busy" v-model.trim="form.patientNo" class="md-input" placeholder="门诊 / 住院号" />
          </label>
          <label>
            <span>患者姓名</span>
            <input :disabled="!!action.busy" v-model.trim="form.patientNameMasked" class="md-input" placeholder="脱敏姓名" />
          </label>
          <label class="is-wide">
            <span>高值唯一码 <em>*</em></span>
            <el-select :disabled="!!action.busy" v-model="form.codeType" aria-label="码类型" popper-class="spd-select-popper"><el-option label="唯一码" value="uniqueCode" /><el-option label="UDI码" value="udiCode" /></el-select>
            <input :disabled="!!action.busy" v-model.trim="form.uniqueCodes" class="md-input" placeholder="每次扫描一个码" />
          </label>
          <label class="is-wide">
            <span>外部计费流水 <em>*</em></span>
            <input :disabled="!!action.busy" v-model.trim="form.externalChargeNo" class="md-input" placeholder="HIS / AIMS / 手麻 计费流水号" />
          </label>
        </div>
      </template>
    </BaseModal>
  </div>
</template>

<style scoped>
.hv-ops-panel {
  display: grid;
  gap: 12px;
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

/* ---------- 弹窗内容 ----------
   弹窗外壳（遮罩 / 头部 / 底部操作条 / 滚动区）统一由 BaseModal 提供，
   这里只保留弹窗内容的排版规则。 */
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

@media (max-width: 640px) {
  .hv-ops-dialog-grid {
    grid-template-columns: 1fr;
  }
  .hv-ops-dialog-grid label.is-wide {
    grid-column: auto;
  }
}
</style>
