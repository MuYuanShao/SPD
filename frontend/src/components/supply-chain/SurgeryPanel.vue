<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getData, postData } from '../../api/http'

defineProps<{ canWrite: boolean }>()
interface Option { id: number; name: string }
interface Admission {
  id: number; patientNo: string; surgeryNo: string; closedAt?: string; held: number
  temporaryEntry: boolean; productName: string; specModel: string; chargeable: boolean
}
interface Unit { scanCode: string; state: 'used' | 'returned' | 'held' | 'pending'; stage: string; balanceId?: number }
interface Result { rows: Admission[]; units: Unit[]; warehouses: Option[]; suppliers: Option[]; categories: Option[] }
const data = ref<Result>({ rows: [], units: [], warehouses: [], suppliers: [], categories: [] })
const query = ref('')
const selected = ref<Admission>()
const busy = ref(false)
const dialog = ref(false)
const empty = () => ({
  surgeryNo: '', patientNo: '', validUntil: '', warehouseId: undefined as number | undefined,
  temporaryEntry: false, chargeable: true, productCode: '', productName: '', specModel: '', categoryId: undefined as number | undefined,
  supplierId: undefined as number | undefined, unit: '件', price: undefined as number | undefined
})
const form = reactive(empty())
const scan = reactive({ patientNo: '', surgeryNo: '', scanCode: '', productionLot: '', expireDate: '' })
const labels = { prepare: '备台', add: '术中追加', use: '确认使用', return: '扫码交还', close: '术后核对完成' }
const states = { held: '待核对', pending: '待计费', used: '已使用', returned: '已交还' }
const used = computed(() => data.value.units.filter(row => row.state === 'used').length)
const returned = computed(() => data.value.units.filter(row => row.state === 'returned').length)
async function load(id?: number) {
  if (selected.value?.id !== id) Object.assign(scan, { patientNo: '', surgeryNo: '', scanCode: '', productionLot: '', expireDate: '' })
  data.value = await getData<Result>('/surgery', { params: { admissionId: id, surgeryNo: query.value } })
  selected.value = data.value.rows.find(row => row.id === id)
}
function error(e: unknown) {
  if (e !== 'cancel' && e !== 'close') ElMessage.error(e instanceof Error ? e.message : '操作失败，请核对跟台资料')
}
async function run(action: keyof typeof labels | 'admit' | 'query', id?: number) {
  if (busy.value) return
  busy.value = true
  try {
    if (action === 'query') return await load(id)
    if (action === 'admit') {
      const key = await postData<number>('/surgery/admit', form)
      query.value = form.surgeryNo
      dialog.value = false
      await load(key)
      return
    }
    const current = selected.value
    if (!current || current.closedAt) return
    if (!scan.patientNo.trim() || !scan.surgeryNo.trim() || (action !== 'close' && !scan.scanCode.trim())) {
      ElMessage.warning('请核对患者号、手术号并扫描唯一码')
      return
    }
    if (action === 'use' || action === 'close' || action === 'return') {
      const impact = action === 'use' ? (current.chargeable
        ? '本次只登记待计费，保留现有库存占用。收到匹配的实际计费回传后才会扣库和结算。'
        : '按实际使用扣减库存并生成结算数据，跟台暂存件会先正式入库。')
        : action === 'return' ? '请确认实物已交还，院内备台件将释放占用。' : '完成核对后本单将停止追加和使用。'
      await ElMessageBox.confirm(impact, labels[action] + ' ' + (action === 'close' ? current.surgeryNo : scan.scanCode), { type: 'warning' })
    }
    await postData('/surgery/' + action, { ...scan, expireDate: scan.expireDate || null, admissionId: current.id })
    scan.scanCode = ''
    await load(current.id)
  } catch (e) { error(e) }
  finally { busy.value = false }
}
onMounted(() => run('query'))
</script>

<template>
  <section class="surgery" v-loading="busy">
    <el-space wrap>
      <el-input v-model.trim="query" clearable placeholder="手术号精确查询" @keyup.enter="run('query')" />
      <el-button @click="run('query')">查询</el-button>
      <el-button v-if="canWrite" type="primary" @click="Object.assign(form, empty()); dialog = true">新增准入</el-button>
      <el-text type="info">显示最近 200 条准入记录，点击行查看逐码明细</el-text>
    </el-space>
    <el-table :data="data.rows" max-height="260" row-key="id" highlight-current-row @row-click="(row: Admission) => run('query', row.id)">
      <el-table-column prop="id" label="准入单" width="90" />
      <el-table-column prop="surgeryNo" label="手术号" min-width="120" />
      <el-table-column prop="patientNo" label="患者号" min-width="120" />
      <el-table-column prop="warehouseName" label="库房" min-width="120" />
      <el-table-column label="准入" width="90"><template #default="{ row }">{{ row.temporaryEntry ? '临时' : '正式' }}</template></el-table-column>
      <el-table-column label="收费" width="80"><template #default="{ row }">{{ row.chargeable ? '是' : '否' }}</template></el-table-column>
      <el-table-column prop="productName" label="耗材" min-width="150" />
      <el-table-column prop="specModel" label="规格" min-width="100" />
      <el-table-column prop="validUntil" label="准入截止" width="130" />
      <el-table-column prop="held" label="待核对" width="90" />
      <el-table-column label="状态" width="110"><template #default="{ row }">{{ row.closedAt ? '已核对' : '进行中' }}</template></el-table-column>
    </el-table>
    <template v-if="selected">
      <strong>准入单 {{ selected.id }} · {{ selected.productName }} {{ selected.specModel }}　待核对 {{ selected.held }}　已使用 {{ used }}　已交还 {{ returned }}</strong>
      <template v-if="canWrite && !selected.closedAt">
        <el-text>请重新录入患者号与手术号。供应商带入件备台或追加时须填写生产批号和有效期，院内已签收件按原批次占用。</el-text>
        <el-space wrap>
          <el-input v-model.trim="scan.patientNo" placeholder="核对患者号" />
          <el-input v-model.trim="scan.surgeryNo" placeholder="核对手术号" />
          <el-input v-model.trim="scan.scanCode" placeholder="扫描唯一码" clearable />
          <el-input v-model.trim="scan.productionLot" placeholder="生产批号" />
          <el-date-picker v-model="scan.expireDate" value-format="YYYY-MM-DD" placeholder="耗材有效期至" />
        </el-space>
        <el-space wrap>
          <el-button v-for="(name, action) in labels" :key="action" :type="action === 'use' ? 'primary' : 'default'"
            :disabled="action === 'close' && Number(selected.held) > 0" @click="run(action)">{{ action === 'use' && selected.chargeable ? '登记待计费' : name }}</el-button>
        </el-space>
      </template>
      <el-table :data="data.units" max-height="320">
        <el-table-column prop="scanCode" label="唯一码" min-width="180" />
        <el-table-column label="来源"><template #default="{ row }">{{ row.balanceId ? '院内库存' : '供应商跟台' }}</template></el-table-column>
        <el-table-column label="阶段"><template #default="{ row }">{{ row.stage === 'add' ? '术中追加' : '备台' }}</template></el-table-column>
        <el-table-column prop="productionLot" label="生产批号" />
        <el-table-column prop="expireDate" label="有效期至" min-width="130" />
        <el-table-column label="核对结果"><template #default="{ row }">{{ states[(row as Unit).state] }}</template></el-table-column>
        <el-table-column prop="consumptionId" label="消耗记录" />
        <el-table-column prop="chargeId" label="计费记录" />
      </el-table>
    </template>
    <el-dialog v-model="dialog" title="跟台准入" width="min(620px,95vw)" append-to-body>
      <el-form label-width="120px" :disabled="busy">
        <el-form-item label="患者号"><el-input v-model.trim="form.patientNo" maxlength="64" /></el-form-item>
        <el-form-item label="手术号"><el-input v-model.trim="form.surgeryNo" maxlength="64" /></el-form-item>
        <el-form-item label="使用库房"><el-select v-model="form.warehouseId" filterable><el-option v-for="w in data.warehouses" :key="w.id" :label="w.name" :value="w.id" /></el-select></el-form-item>
        <el-form-item label="准入截止"><el-date-picker v-model="form.validUntil" value-format="YYYY-MM-DD" /></el-form-item>
        <el-form-item label="准入方式"><el-switch v-model="form.temporaryEntry" inactive-text="正式目录" active-text="临时准入" /></el-form-item>
        <el-form-item v-if="!form.temporaryEntry" label="院内高值编码"><el-input v-model.trim="form.productCode" /></el-form-item>
        <template v-else>
          <el-form-item label="是否收费"><el-switch v-model="form.chargeable" inactive-text="不收费" active-text="收费" /></el-form-item>
          <el-form-item label="耗材名称"><el-input v-model.trim="form.productName" /></el-form-item>
          <el-form-item label="规格型号"><el-input v-model.trim="form.specModel" /></el-form-item>
          <el-form-item label="分类"><el-select v-model="form.categoryId" filterable><el-option v-for="w in data.categories" :key="w.id" :label="w.name" :value="w.id" /></el-select></el-form-item>
          <el-form-item label="供应商"><el-select v-model="form.supplierId" filterable><el-option v-for="w in data.suppliers" :key="w.id" :label="w.name" :value="w.id" /></el-select></el-form-item>
          <el-form-item label="最小单位"><el-input v-model.trim="form.unit" /></el-form-item>
          <el-form-item label="最小单位单价"><el-input-number v-model="form.price" :precision="4" :min="0.0001" /></el-form-item>
        </template>
      </el-form>
      <template #footer><el-button @click="dialog = false">取消</el-button><el-button type="primary" :loading="busy" @click="run('admit')">确认准入</el-button></template>
    </el-dialog>
  </section>
</template>

<style scoped>
.surgery { display: grid; gap: 12px; min-width: 0; overflow: auto; align-content: start; }
.surgery .el-input { width: 185px; }
</style>
