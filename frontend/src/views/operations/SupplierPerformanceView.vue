<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton, ElDatePicker, ElDialog, ElForm, ElFormItem, ElInput, ElInputNumber, ElMessage, ElMessageBox,
  ElOption, ElSelect, ElSwitch, ElTable, ElTableColumn, ElTag } from 'element-plus'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import { changePerformance, performances, type PerformanceList, type Performance } from '../../api/reporting'

const stateLabel = { pending: '待审核', published: '已发布', rejected: '已驳回' }
const data = ref<PerformanceList>({ rows: [], suppliers: [], recipients: [], write: false, staff: false })
const busy = ref(false)
const keyword = ref('')
const rows = computed(() => data.value.rows.filter(row => row.supplierName.includes(keyword.value.trim())))
const open = ref(false)
function emptyForm() {
  return { supplierId: undefined as number | undefined, period: '', score: undefined as number | undefined,
    explanation: '', external: false, recipientId: undefined as number | undefined, appealEnabled: false }
}
const form = ref(emptyForm())
async function load(action?: 'draft' | 'review' | 'appeal', body?: object) {
  if (busy.value) return
  busy.value = true
  try {
    if (action && body) {
      await changePerformance(action, body)
      open.value = false
      ElMessage.success(action === 'draft' ? '已提交审核' : action === 'appeal' ? '已提交申诉' : '审核完成')
    }
    data.value = await performances()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '绩效数据处理失败')
  } finally { busy.value = false }
}
function submit() {
  const { supplierId, period, score, explanation, external, recipientId, appealEnabled } = form.value
  if (!supplierId || !period || score == null || !explanation.trim() || (external && !recipientId)) {
    ElMessage.warning('请填写考核信息，并确认发布范围和接收账号')
    return
  }
  void load('draft', { supplierId, period, score, explanation,
    audience: external ? 'supplier' : 'internal', recipientId: external ? recipientId : null, appealEnabled: external && appealEnabled })
}
function audience(row: Performance) {
  return row.audience === 'internal' ? '仅院内' : '指定账号 ' + (row.recipient ?? '')
}
async function review(row: Performance, publish: boolean) {
  try {
    await ElMessageBox.confirm(row.period + ' · ' + row.supplierName + ' · ' + row.score + ' 分。' + audience(row)
      + (row.appealEnabled ? '，允许申诉' : '，不允许申诉'), publish ? '确认审核通过并发布？' : '确认驳回？')
    await load('review', { id: row.id, publish })
  } catch { /* 取消审核 */ }
}
async function appeal(row: Performance) {
  try {
    const result = await ElMessageBox.prompt('请填写申诉理由。每条结果仅可提交一次。', row.period + ' 绩效申诉', {
      inputType: 'textarea', inputValidator: value => !!value?.trim() && value.length <= 500 || '请输入1至500字的理由'
    })
    await load('appeal', { id: row.id, reason: result.value })
  } catch { /* 取消申诉 */ }
}
onMounted(() => load())
</script>

<template>
  <main class="spd-unified-list performance-page">
    <MdPageHeader title="供应商绩效" crumb="运营与决策" :loading="busy" @refresh="load()">
      <template #actions>
        <SpdButton v-if="data.write" label="提报绩效" :disabled="busy" @click="form = emptyForm(); open = true" />
      </template>
    </MdPageHeader>
    <MdDataTableCard :loading="busy" :meta-count="'显示 ' + rows.length + ' 条'">
      <template #toolbar>
        <ElInput v-model="keyword" clearable placeholder="按供应商筛选" style="width: 16em" />
        <span v-if="data.rows.length === 300">仅展示最近 300 条，待审核优先</span>
      </template>
      <ElTable :data="rows" row-key="id" border height="100%" empty-text="暂无可查看的绩效结果">
        <ElTableColumn prop="period" label="考核月份" width="115" />
        <ElTableColumn prop="supplierName" label="供应商" min-width="180" />
        <ElTableColumn prop="score" label="评分" width="82" align="right" />
        <ElTableColumn prop="explanation" label="考核说明" min-width="220" />
        <ElTableColumn v-if="data.staff" label="发布范围" min-width="155">
          <template #default="{ row }">{{ audience(row as Performance) }}</template>
        </ElTableColumn>
        <ElTableColumn label="状态" width="105">
          <template #default="{ row }">
            <ElTag :type="row.state === 'pending' ? 'warning' : row.state === 'published' ? 'success' : 'info'">
              {{ stateLabel[row.state as Performance['state']] }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn label="申诉" min-width="150">
          <template #default="{ row }">{{ row.appealText || (row.appealEnabled ? '允许申诉' : '未开启') }}</template>
        </ElTableColumn>
        <ElTableColumn label="操作" fixed="right" min-width="155">
          <template #default="{ row }">
            <template v-if="row.canReview && row.state === 'pending'">
              <ElButton link type="primary" :disabled="busy" @click="review(row as Performance, true)">审核发布</ElButton>
              <ElButton link type="danger" :disabled="busy" @click="review(row as Performance, false)">驳回</ElButton>
            </template>
            <ElButton v-else-if="!data.staff && row.appealEnabled && !row.appealText" link type="primary" :disabled="busy" @click="appeal(row as Performance)">提交申诉</ElButton>
            <span v-else>—</span>
          </template>
        </ElTableColumn>
      </ElTable>
    </MdDataTableCard>
    <ElDialog v-model="open" title="提报供应商绩效" width="min(540px, 95vw)" append-to-body>
      <ElForm label-width="7em">
        <ElFormItem label="供应商" required>
          <ElSelect v-model="form.supplierId" filterable>
            <ElOption v-for="s in data.suppliers" :key="s.id" :label="s.name" :value="s.id" />
          </ElSelect>
        </ElFormItem>
        <ElFormItem label="考核月份" required><ElDatePicker v-model="form.period" type="month" value-format="YYYY-MM" /></ElFormItem>
        <ElFormItem label="评分" required><ElInputNumber v-model="form.score" :min="0" :max="100" :precision="0" /></ElFormItem>
        <ElFormItem label="考核说明" required><ElInput v-model="form.explanation" type="textarea" :maxlength="500" show-word-limit /></ElFormItem>
        <ElFormItem label="发布范围"><ElSwitch v-model="form.external" inactive-text="仅院内" active-text="指定供应商账号" /></ElFormItem>
        <template v-if="form.external">
          <ElFormItem label="接收账号" required>
            <ElSelect v-model="form.recipientId" filterable placeholder="请核对该供应商的绩效接收账号">
              <ElOption v-for="r in data.recipients" :key="r.id" :label="r.name" :value="r.id" />
            </ElSelect>
          </ElFormItem>
          <ElFormItem label="允许申诉"><ElSwitch v-model="form.appealEnabled" /></ElFormItem>
        </template>
      </ElForm>
      <template #footer>
        <ElButton @click="open = false">取消</ElButton>
        <ElButton type="primary" :loading="busy" @click="submit">提交审核</ElButton>
      </template>
    </ElDialog>
  </main>
</template>

<style scoped>
.performance-page { display: flex; flex-direction: column; height: 100%; min-height: 0; gap: 12px; }
.performance-page :deep(.md-table-card) { flex: 1; min-height: 0; }
</style>
