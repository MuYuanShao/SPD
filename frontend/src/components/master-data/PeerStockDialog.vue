<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { peerOptions, postPeerStock, type PeerStockData } from '../../api/peerStock'

const props = defineProps<{ exchange?: boolean }>()
const title = computed(() => props.exchange ? '等量免费换货' : '同级科室调拨与借调')
const open = ref(false)
const busy = ref(false)
const data = ref<PeerStockData>({ sites: [], rows: [] })
const initial = () => ({ kind: 'transfer', sourceId: undefined as number | undefined,
  targetId: undefined as number | undefined, quantity: 1, productCode: '', uniqueCode: '', packageCode: '',
  batchNo: '', replacementLot: '', expiry: '', replacementUdi: '' })
const form = reactive(initial())
const sources = computed(() => data.value.sites.filter(w => props.exchange || (w.dept && w.tier > 1)))
const targets = computed(() => {
  const from = sources.value.find(w => w.id === form.sourceId)
  return sources.value.filter(w => from && w.dept !== from.dept && w.tier === from.tier && w.org === from.org)
})
let retry: { body: string; key: string } | undefined
async function run(submit = false) {
  if (busy.value) return
  busy.value = true
  try {
    if (submit) {
      if (!form.sourceId || !(form.quantity > 0) || (props.exchange
        ? !form.batchNo || !form.replacementLot || !form.expiry : !form.productCode || !form.targetId)) {
        ElMessage.warning('请填写完整的库存信息')
        return
      }
      const { sourceId, targetId, kind, productCode, uniqueCode, packageCode, quantity, batchNo, replacementLot, expiry } = form
      if (props.exchange && uniqueCode && !form.replacementUdi) {
        ElMessage.warning('高值换货请扫描换入实物的新 UDI')
        return
      }
      const payload = props.exchange ? { sourceId, quantity, batchNo, replacementLot, expiry, uniqueCode, packageCode, replacementUdi: uniqueCode ? form.replacementUdi : '' }
        : { sourceId, targetId, kind, quantity, productCode, uniqueCode, packageCode }
      await ElMessageBox.confirm(`确认立即更新库存，共 ${quantity} 个最小单位？`, title.value)
      const body = JSON.stringify(payload)
      if (!retry || retry.body !== body) retry = { body, key: crypto.randomUUID() }
      const id = await postPeerStock(!!props.exchange, { ...payload, requestKey: retry.key })
      retry = undefined
      Object.assign(form, initial())
      ElMessage.success(`已完成，单号 ${props.exchange ? 'EX' : 'PT'}-${id}`)
    }
    data.value = await peerOptions(!!props.exchange)
    open.value = true
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(e instanceof Error ? e.message : '库存操作失败')
  } finally { busy.value = false }
}
</script>

<template>
  <el-button :loading="busy" @click="run()">{{ title }}</el-button>
  <el-dialog v-model="open" :title="title" width="min(1050px,95vw)" append-to-body>
    <p>{{ exchange ? '同供应商同品等量换货。散货无需扫码，高值逐件扫描，整包需同一系统批次。保留院内追溯码及原结算。' :
      '支持同机构同级科室间散货、定数包与高值单件调拨。借调只提示归还，已结算成本保留在原科室。' }}</p>
    <el-form label-position="top" :disabled="busy" class="peer-form">
      <el-form-item v-if="!exchange" label="业务">
        <el-radio-group v-model="form.kind"><el-radio-button value="transfer">调拨</el-radio-button><el-radio-button value="loan">借调</el-radio-button></el-radio-group>
      </el-form-item>
      <el-form-item :label="exchange ? '换货库房' : '调出库房'">
        <el-select v-model="form.sourceId" filterable @change="form.targetId=undefined">
          <el-option v-for="w in sources" :key="w.id" :label="w.campus+' · '+w.name" :value="w.id" />
        </el-select>
      </el-form-item>
      <template v-if="exchange">
        <el-form-item label="原系统批号"><el-input v-model.trim="form.batchNo" /></el-form-item>
        <el-form-item label="高值院内唯一码"><el-input v-model.trim="form.uniqueCode" :disabled="!!form.packageCode" @input="form.quantity=1" /></el-form-item>
        <el-form-item v-if="form.uniqueCode" label="换入实物新 UDI"><el-input v-model.trim="form.replacementUdi" maxlength="100" /></el-form-item>
        <el-form-item label="整包码（须填整包数量）"><el-input v-model.trim="form.packageCode" :disabled="!!form.uniqueCode" /></el-form-item>
        <el-form-item label="新生产批号"><el-input v-model.trim="form.replacementLot" maxlength="50" /></el-form-item>
        <el-form-item label="新有效期"><el-date-picker v-model="form.expiry" value-format="YYYY-MM-DD" /></el-form-item>
      </template>
      <template v-else>
        <el-form-item label="调入库房"><el-select v-model="form.targetId" filterable>
          <el-option v-for="w in targets" :key="w.id" :label="w.campus+' · '+w.name" :value="w.id" />
        </el-select></el-form-item>
        <el-form-item label="耗材编码"><el-input v-model.trim="form.productCode" /></el-form-item>
        <el-form-item label="高值唯一码（散货留空）"><el-input v-model.trim="form.uniqueCode" :disabled="!!form.packageCode" @input="form.quantity=1" /></el-form-item>
        <el-form-item label="定数包码（需填写整包数量）"><el-input v-model.trim="form.packageCode" :disabled="!!form.uniqueCode" /></el-form-item>
      </template>
      <el-form-item label="数量（最小单位）"><el-input-number v-model="form.quantity" :min="1" :precision="0" :disabled="!!form.uniqueCode" /></el-form-item>
      <el-form-item label="库存操作"><el-button type="primary" @click="run(true)">确认{{ exchange ? '换货' : form.kind==='loan' ? '借调' : '调拨' }}</el-button></el-form-item>
    </el-form>
    <h4>最近 200 单</h4>
    <el-table :data="data.rows" max-height="320">
      <el-table-column label="单号" width="96"><template #default="{ row }">{{ exchange ? 'EX' : 'PT' }}-{{ row.id }}</template></el-table-column>
      <el-table-column prop="sourceName" label="来源库房" />
      <el-table-column prop="productName" label="耗材" />
      <el-table-column prop="quantity" label="数量" width="86" />
      <template v-if="exchange">
        <el-table-column prop="batchNo" label="原系统批号" />
        <el-table-column prop="uniqueCode" label="院内追溯码" />
        <el-table-column prop="originalUdi" label="原 UDI" />
        <el-table-column prop="replacementUdi" label="换入 UDI" />
        <el-table-column prop="newBatch" label="新系统批号" />
        <el-table-column prop="newLot" label="新生产批号" />
        <el-table-column prop="originalItem" label="原结算行" />
      </template>
      <template v-else>
        <el-table-column prop="targetName" label="调入库房" />
        <el-table-column prop="uniqueCode" label="唯一码" />
        <el-table-column label="业务" width="182"><template #default="{ row }">{{ row.kind==='loan' ? '借调 · 请协商实物归还' : '调拨' }}</template></el-table-column>
      </template>
      <el-table-column prop="createdAt" label="操作时间" width="165" />
    </el-table>
  </el-dialog>
</template>
<style scoped>
.peer-form { display: grid; grid-template-columns: repeat(auto-fit,minmax(200px,1fr)); gap: 0 12px; }
</style>
