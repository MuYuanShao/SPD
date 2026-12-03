<script setup lang="ts">
/**
 * 高值耗材计费操作
 * ---------------------------------------------------------------------
 * 【T2 / 2026-12 标准化重构】用户诉求：
 *   1. 「将绑定患者和计费回传并扣减设计为按钮，点击出现弹窗，减少冗余」
 *      —— 原先两段表单（高值患者绑定 / HIS 麻醉手麻计费回传）常驻在页面上，
 *         字段多且占空间。现在收敛为**动作条上的两个按钮**，
 *         点击后弹出标准弹窗填写参数。
 *   2. 「加入列设置按钮，和标准页一样」
 *      —— 高值计费记录表补上「列设置」，与其它统一列表页一致。
 *   3. 「刷新也和按钮放在一起」
 *      —— 刷新并入左侧动作条，不再单独漂在别处。
 *
 * 页面结构（与标准页一致）：
 *   操作条（业务动作 + 刷新 / 列设置） → 列表卡片（表格 + 分页）
 */
import { onMounted, reactive, ref, watch, computed } from 'vue'
import { Columns3, FileCheck2, ClipboardCheck, RefreshCw } from '@lucide/vue'
import PaginationControls from '../common/PaginationControls.vue'
import BaseModal from '../common/BaseModal.vue'
import SpdColumnSettings from '../common/SpdColumnSettings.vue'
import MdDataTableCard from '../master-data/MdDataTableCard.vue'
import MdEmptyState from '../master-data/MdEmptyState.vue'
import {
  bindHighValuePatient,
  fetchClosureList,
  receiveHighValueBillingCallback
} from '../../api/operationalClosure'
import { formatApiErrorText, formatStatusText } from '../../utils/chineseDisplay'
import { notifyError, notifySuccess } from '../../composables/useNotify'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'

const loading = ref(false)
const rows = ref<Record<string, unknown>[]>([])
const total = ref(0)
const currentPage = ref(1)
const pageSize = ref(20)

/* ===== 弹窗状态 ===== */
const bindDialogOpen = ref(false)
const chargeDialogOpen = ref(false)
const submitting = ref<'bind' | 'charge' | ''>('')

const form = reactive({
  patientNo: 'MZ-0001',
  patientNameMasked: '',
  uniqueCodes: '',
  externalChargeNo: ''
})

function openBindDialog() {
  bindDialogOpen.value = true
}

function openChargeDialog() {
  chargeDialogOpen.value = true
}

async function bindPatient() {
  if (!form.patientNo.trim() || !form.uniqueCodes.trim()) {
    notifyError('请填写患者号和高值唯一码')
    return
  }
  submitting.value = 'bind'
  try {
    const result = await bindHighValuePatient({
      patientNo: form.patientNo.trim(),
      patientNameMasked: form.patientNameMasked.trim(),
      uniqueCodes: form.uniqueCodes.trim()
    })
    const code = (result as Record<string, unknown>)?.uniqueCode || form.uniqueCodes.split(/[,，\s]+/).find(Boolean) || ''
    notifySuccess(`唯一码 ${code} 已绑定患者 ${form.patientNo}`)
    bindDialogOpen.value = false
    await loadData()
  } catch (error) {
    notifyError(formatApiErrorText(error, '高值患者绑定失败'))
  } finally {
    submitting.value = ''
  }
}

async function submitCharge() {
  if (!form.uniqueCodes.trim() || !form.externalChargeNo.trim()) {
    notifyError('请填写高值唯一码和外部计费流水号')
    return
  }
  submitting.value = 'charge'
  try {
    const uniqueCode = form.uniqueCodes.split(/[,，\s]+/).find(Boolean) || ''
    const result = await receiveHighValueBillingCallback({
      patientNo: form.patientNo.trim(),
      patientNameMasked: form.patientNameMasked.trim(),
      uniqueCode,
      quantity: 1,
      externalChargeNo: form.externalChargeNo.trim()
    })
    const chargeNo = (result as Record<string, unknown>)?.chargeNo || (result as Record<string, unknown>)?.recordNo || ''
    notifySuccess(`高值耗材已按唯一码计费扣减：${chargeNo}`)
    form.externalChargeNo = ''
    chargeDialogOpen.value = false
    await loadData()
  } catch (error) {
    notifyError(formatApiErrorText(error, '高值计费回传失败'))
  } finally {
    submitting.value = ''
  }
}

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

function changePage(value: number) { currentPage.value = value; loadData() }
function changeSize(value: number) {
  if (value === pageSize.value) return
  pageSize.value = value
  currentPage.value = 1
  loadData()
}

onMounted(loadData)

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 =====
   与其它统一列表页共用同一套机制（useListColumns），
   使「高值计费记录」表的列宽 / 列显隐行为与标准页完全一致。 */
const HV_CHARGE_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'chargeNo', label: '计费单号', width: 200, visible: true, weight: 5, minWidth: 150, maxWidth: 280 },
  { key: 'patient', label: '患者', width: 150, visible: true, weight: 4, minWidth: 110, maxWidth: 220 },
  { key: 'uniqueCode', label: '唯一码', width: 200, visible: true, weight: 5, minWidth: 150, maxWidth: 280 },
  { key: 'product', label: '商品', width: 180, visible: true, weight: 5, minWidth: 130, maxWidth: 260 },
  { key: 'quantity', label: '数量 / 金额', width: 130, visible: true, weight: 3, minWidth: 100, maxWidth: 200 },
  { key: 'status', label: '状态', width: 110, visible: true, weight: 2, minWidth: 90, maxWidth: 160 },
  { key: 'createTime', label: '时间', width: 170, visible: true, weight: 4, minWidth: 140, maxWidth: 240 }
]

const hvChargeCols = useListColumns({
  storageKey: 'spd-high-value-charge-cols-v1',
  defaults: HV_CHARGE_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const isHvChargeColVisible = (key: string) => hvChargeCols.isColumnVisible(key)
const hvChargeColBinding = (key: string) => hvChargeCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const hvChargeColSettingsAnchorRef = ref<HTMLElement | null>(null)
const hvChargeColSettingsPopRef = ref<HTMLElement | null>(null)
const hvChargeColSettingsPop = useColSettingsPopover({
  open: hvChargeCols.settingsOpen,
  anchorRef: hvChargeColSettingsAnchorRef,
  popRef: hvChargeColSettingsPopRef
})

/** 弹窗内「患者号」是否必填：计费回传可以只填唯一码 + 流水号 */
const bindFormReady = computed(() => !!form.patientNo.trim() && !!form.uniqueCodes.trim())
const chargeFormReady = computed(() => !!form.uniqueCodes.trim() && !!form.externalChargeNo.trim())

/** 关闭弹窗时清掉残留的提交态，避免下次打开按钮还是「提交中…」 */
watch([bindDialogOpen, chargeDialogOpen], () => {
  if (!bindDialogOpen.value && !chargeDialogOpen.value) submitting.value = ''
})
</script>

<template>
  <div class="hv-ops-panel spd-unified-list" aria-label="高值耗材计费操作">
    <!-- ============ 操作栏（唯一一条） ============
         业务动作（绑定患者 / 计费回传并扣减）+ 刷新 + 列设置，
         全部排在左侧同一行，与标准页的动作条一致。 -->
    <div class="spd-action-bar">
      <div class="spd-action-bar__main">
        <SpdButton tone="primary" @click="openBindDialog">
          <template #icon><ClipboardCheck :size="16" /></template>
          绑定患者
        </SpdButton>
        <SpdButton tone="info" @click="openChargeDialog">
          <template #icon><FileCheck2 :size="16" /></template>
          计费回传并扣减
        </SpdButton>
        <SpdButton label="刷新" tone="neutral" :disabled="loading" @click="loadData">
          <template #icon><RefreshCw :size="16" /></template>
        </SpdButton>
        <div class="ulc-col-settings">
          <SpdButton label="列设置" tone="warning" variant="ghost" ref="hvChargeColSettingsAnchorRef"
            @click="hvChargeCols.settingsOpen.value = !hvChargeCols.settingsOpen.value">
            <template #icon><Columns3 :size="16" /></template>
          </SpdButton>
          <SpdColumnSettings
            v-if="hvChargeCols.settingsOpen.value"
            ref="hvChargeColSettingsPopRef"
            :class="{ 'is-align-right': hvChargeColSettingsPop.align.value === 'right', 'is-align-up': hvChargeColSettingsPop.vertical.value === 'up' }"
            :style="hvChargeColSettingsPop.popStyle.value"
            :columns="hvChargeCols.columns.value"
            :visible-column-count="hvChargeCols.visibleColumnCount.value"
            @toggle="hvChargeCols.setColumnVisible"
            @move="hvChargeCols.moveColumn"
            @reset="hvChargeCols.resetColumns()"
            @confirm="hvChargeCols.settingsOpen.value = false"
          />
        </div>
      </div>
    </div>

    <!-- ============ 高值计费记录表 ============ -->
    <MdDataTableCard class="hv-ops-card" :meta-count="`共 ${total} 条`">
      <MdEmptyState v-if="loading" text="正在加载高值计费记录..." :loading="true" />
      <div v-else class="ulc-table-wrap">
        <el-table
          :data="rows"
          row-key="bizNo"
          border
          stripe
          class="ulc-table is-sticky"
          style="width: 100%"
          :empty-text="'暂无高值计费记录'"
          @header-dragend="(width: number, oldWidth: number, column: any) => hvChargeCols.handleHeaderDragEnd(width, oldWidth, column)"
        >
          <el-table-column
            column-key="chargeNo"
            v-if="isHvChargeColVisible('chargeNo')"
            label="计费单号"
            v-bind="hvChargeColBinding('chargeNo')"
          >
            <template #header>
              <span class="ulc-th-text">计费单号</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-strong ulc-wrap-text">{{ row.bizNo || row.chargeNo || row.recordNo || '-' }}</span>
                <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.externalChargeNo">{{ row.externalChargeNo }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="patient"
            v-if="isHvChargeColVisible('patient')"
            label="患者"
            v-bind="hvChargeColBinding('patient')"
          >
            <template #header>
              <span class="ulc-th-text">患者</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-strong ulc-wrap-text">{{ row.patientNo || row.deptName || '-' }}</span>
                <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.patientNameMasked">{{ row.patientNameMasked }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="uniqueCode"
            v-if="isHvChargeColVisible('uniqueCode')"
            label="唯一码"
            v-bind="hvChargeColBinding('uniqueCode')"
          >
            <template #header>
              <span class="ulc-th-text">唯一码</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-mono ulc-wrap-text">{{ row.uniqueCode || row.uid || '-' }}</span>
                <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.udiCode">UDI: {{ row.udiCode }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="product"
            v-if="isHvChargeColVisible('product')"
            label="商品"
            v-bind="hvChargeColBinding('product')"
          >
            <template #header>
              <span class="ulc-th-text">商品</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-strong ulc-wrap-text">{{ row.productName || '-' }}</span>
                <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.productCode">{{ row.productCode }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="quantity"
            v-if="isHvChargeColVisible('quantity')"
            label="数量 / 金额"
            v-bind="hvChargeColBinding('quantity')"
            align="right"
          >
            <template #header>
              <span class="ulc-th-text">数量 / 金额</span>
            </template>
            <template #default="{ row }">
              <div class="ulc-cell-stack">
                <span class="ulc-number ulc-wrap-text">{{ row.quantity ?? 1 }}</span>
                <span class="ulc-sub ulc-wrap-text is-sub" v-if="row.amount">¥ {{ Number(row.amount).toFixed(2) }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            column-key="status"
            v-if="isHvChargeColVisible('status')"
            label="状态"
            v-bind="hvChargeColBinding('status')"
            align="center"
          >
            <template #header>
              <span class="ulc-th-text">状态</span>
            </template>
            <template #default="{ row }">
              <SpdStatusChip
                :tone="row.status === 'pending_confirm' ? 'warning' : 'success'"
                :label="formatStatusText(row.status)"
              />
            </template>
          </el-table-column>
          <el-table-column
            column-key="createTime"
            v-if="isHvChargeColVisible('createTime')"
            label="时间"
            v-bind="hvChargeColBinding('createTime')"
          >
            <template #header>
              <span class="ulc-th-text">时间</span>
            </template>
            <template #default="{ row }">
              <span class="ulc-mono ulc-wrap-text">{{ row.createTime || row.settlementTime || '-' }}</span>
            </template>
          </el-table-column>
        </el-table>
      </div>
      <template #pagination>
        <PaginationControls
          :page="currentPage"
          :size="pageSize"
          :total="total"
          :loading="loading"
          @change-page="changePage"
          @change-size="changeSize"
        />
      </template>
    </MdDataTableCard>

    <!-- ============ 绑定患者（弹窗） ============ -->
    <BaseModal
      :open="bindDialogOpen"
      title="绑定患者"
      subtitle="高值耗材计费"
      size="sm"
      cancel-text="取消"
      confirm-text="确认绑定"
      @close="bindDialogOpen = false"
      @confirm="bindPatient"
    >
      <template #body>
        <p class="hv-ops-dialog-hint">
          扫描唯一码并指定患者号，把高值耗材与具体患者绑定后再回传计费。
        </p>
        <div class="hv-ops-dialog-grid">
          <label>
            <span>患者号 <em>*</em></span>
            <input v-model.trim="form.patientNo" placeholder="门诊 / 住院号" />
          </label>
          <label>
            <span>患者姓名</span>
            <input v-model.trim="form.patientNameMasked" placeholder="脱敏姓名" />
          </label>
          <label class="is-wide">
            <span>高值唯一码 <em>*</em></span>
            <input v-model.trim="form.uniqueCodes" placeholder="扫描或输入唯一码；多码用逗号分隔" />
          </label>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="bindDialogOpen = false"></SpdButton>
        <SpdButton tone="primary" :disabled="submitting === 'bind'" @click="bindPatient">
          <template #icon><ClipboardCheck :size="16" /></template>
          {{ submitting === 'bind' ? '绑定中…' : '确认绑定' }}
        </SpdButton>
      </template>
    </BaseModal>

    <!-- ============ 计费回传并扣减（弹窗） ============ -->
    <BaseModal
      :open="chargeDialogOpen"
      title="计费回传并扣减"
      subtitle="高值耗材计费"
      size="sm"
      cancel-text="取消"
      confirm-text="确认回传并扣减"
      @close="chargeDialogOpen = false"
      @confirm="submitCharge"
    >
      <template #body>
        <p class="hv-ops-dialog-hint">
          收到 HIS、AIMS、手麻系统计费流水后，按唯一码扣减高值库存并写入计费事件。
        </p>
        <div class="hv-ops-dialog-grid">
          <label class="is-wide">
            <span>外部计费流水 <em>*</em></span>
            <input v-model.trim="form.externalChargeNo" placeholder="HIS / AIMS / 手麻 计费流水号" />
          </label>
          <label>
            <span>患者号</span>
            <input v-model.trim="form.patientNo" placeholder="门诊 / 住院号" />
          </label>
          <label>
            <span>患者姓名</span>
            <input v-model.trim="form.patientNameMasked" placeholder="脱敏姓名" />
          </label>
          <label class="is-wide">
            <span>高值唯一码 <em>*</em></span>
            <input v-model.trim="form.uniqueCodes" placeholder="扫描或输入唯一码；多码用逗号分隔" />
          </label>
        </div>
      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="chargeDialogOpen = false"></SpdButton>
        <SpdButton tone="primary" :disabled="submitting === 'charge'" @click="submitCharge">
          <template #icon><FileCheck2 :size="16" /></template>
          {{ submitting === 'charge' ? '回传中…' : '确认回传并扣减' }}
        </SpdButton>
      </template>
    </BaseModal>
  </div>
</template>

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
