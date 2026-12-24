<script setup lang="ts">
import { computed, ref, reactive } from 'vue'
import { ElMessage } from 'element-plus'
import { getData, postData } from '../../api/http'
import { useAuthStore } from '../../stores/auth'
import SpdButton from '../../components/common/SpdButton.vue'
interface Bottle {
  code: string; triggerPoint: string; productName: string; remaining: number; capacity: number
  usedCost: number; qcCost: number; openedAt?: string; loadedAt?: string
}
interface Rule extends Bottle { enabled: boolean; openHours: number; machineHours: number }
const url = '/operational-closure/cold-chain/reagents'
const auth = useAuthStore()
const canWrite = computed(() => auth.hasPermission('cold-chain-monitoring:write'))
const open = ref(false)
const busy = ref(false)
const keyword = ref('')
const selected = ref('')
const instrument = ref('')
const amount = ref(1)
const points: Record<string,string> = { sign: '签收', open: '开瓶', load: '上机', use: '首次消耗（含质控）' }
const data = ref<{ rows: Bottle[]; rules: Rule[]; canConfigure: boolean }>({ rows: [], rules: [], canConfigure: false })
const rule = reactive({ code: '', trigger: 'open', quantity: 100, openHours: 24, machineHours: 8, enabled: false })
const current = computed(() => data.value.rows.find(r => r.code === selected.value))
function edit(r: Rule) {
  Object.assign(rule,{ code:r.code, trigger:r.triggerPoint, quantity:Number(r.capacity), openHours:r.openHours, machineHours:r.machineHours, enabled:Boolean(r.enabled) })
}
function select(row: Bottle) {
  selected.value = row.code
  instrument.value = ''
  amount.value = 1
}
let retry: { body:string; key:string } | undefined
async function run(action = '') {
  if (busy.value) return
  busy.value = true
  try {
    if (action) {
      const fields = action === 'configure' ? { ...rule } : { code:selected.value, instrument:instrument.value, quantity:amount.value }
      const body = JSON.stringify([action, fields])
      if (retry?.body !== body) retry = { body, key:crypto.randomUUID() }
      await postData(url + '/' + action, { ...fields, requestKey:retry.key })
      retry = undefined
      ElMessage.success('试剂记录已保存')
    }
    data.value = await getData(url,{ params:{keyword:keyword.value} })
    if (!action && data.value.rows.length === 1) select(data.value.rows[0])
    open.value = true
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '试剂操作失败')
  } finally { busy.value = false }
}
</script>
<template>
  <SpdButton label="试剂管理" tone="neutral" :loading="busy" @click="run()" />
  <el-dialog v-model="open" title="检验试剂管理" append-to-body width="min(1200px,96vw)">
    <el-tabs>
      <el-tab-pane label="试剂瓶与成本">
        <div class="controls">
          <el-input v-model.trim="keyword" clearable placeholder="扫描瓶码、输入耗材编码或名称" style="width:300px" @keyup.enter="run()" />
          <el-button :loading="busy" @click="run()">查询</el-button>
          <span>显示最近 300 瓶，选择一行操作。签收锁定，开瓶扣库。</span>
        </div>
        <el-table :data="data.rows" highlight-current-row max-height="370" @row-click="select" empty-text="没有匹配的已签收试剂瓶">
          <el-table-column prop="code" label="瓶码" fixed width="160" />
          <el-table-column prop="productName" label="试剂" width="135" />
          <el-table-column prop="warehouseName" label="库房" width="115" />
          <el-table-column prop="lot" label="批号" width="100" />
          <el-table-column prop="remaining" label="余量" width="90" />
          <el-table-column prop="capacity" label="容量" width="90" />
          <el-table-column prop="instrument" label="仪器" width="115" />
          <el-table-column prop="effectiveExpiry" label="最早失效时间" width="175" />
          <el-table-column prop="expiry" label="原效期" width="115" />
          <el-table-column prop="openExpiry" label="开瓶失效时间" width="175" />
          <el-table-column prop="machineExpiry" label="上机失效时间" width="175" />
          <el-table-column prop="usedQty" label="使用量" width="90" />
          <el-table-column prop="qcQty" label="质控损耗" width="100" />
          <el-table-column prop="usedCost" label="使用成本（元）" width="130" />
          <el-table-column prop="qcCost" label="质控成本（元）" width="130" />
          <el-table-column label="结算时点" width="180"><template #default="{ row }">{{ points[row.triggerPoint] }}</template></el-table-column>
          <el-table-column label="结算明细" width="105"><template #default="{ row }">{{ row.settlementItem || '未触发' }}</template></el-table-column>
        </el-table>
        <div v-if="current && canWrite" class="controls">
          <strong>{{ current.code }}</strong>
          <el-button :disabled="busy || !!current.openedAt" @click="run('open')">开瓶</el-button>
          <el-input v-model.trim="instrument" placeholder="仪器编号" maxlength="100" style="width:155px"/>
          <el-button :disabled="busy || !current.openedAt || !!current.loadedAt || !instrument" @click="run('load')">上机</el-button>
          <el-input-number v-model="amount" :min="0.0001" :precision="4" aria-label="本次数量"/>
          <el-button :disabled="busy || !current.openedAt" @click="run('qc')">登记质控损耗</el-button>
          <el-button type="primary" :disabled="busy || !current.openedAt" @click="run('use')">登记消耗</el-button>
        </div>
      </el-tab-pane>
      <el-tab-pane v-if="data.canConfigure && canWrite" label="试剂规则">
        <p>按目录编码启用，仅适用于新验收的非高值、非定数寄售试剂。容量与消耗使用同一计量单位，结算按整瓶一次触发。</p>
        <el-form inline label-position="top">
          <el-form-item label="院内耗材编码"><el-input v-model.trim="rule.code" /></el-form-item>
          <el-form-item label="结算时点"><el-select v-model="rule.trigger" style="width:195px"><el-option v-for="(label,key) in points" :key="key" :value="key" :label="label" /></el-select></el-form-item>
          <el-form-item label="每瓶容量"><el-input-number v-model="rule.quantity" :min="0.0001" :precision="4" /></el-form-item>
          <el-form-item label="开瓶有效小时"><el-input-number v-model="rule.openHours" :min="1" :max="87600" :precision="0" /></el-form-item>
          <el-form-item label="上机有效小时"><el-input-number v-model="rule.machineHours" :min="1" :max="87600" :precision="0" /></el-form-item>
          <el-form-item label="启用"><el-switch v-model="rule.enabled" /></el-form-item>
          <el-form-item label="操作"><el-button type="primary" :disabled="!rule.code || busy" @click="run('configure')">保存规则</el-button></el-form-item>
        </el-form>
        <el-table :data="data.rules" max-height="300">
          <el-table-column prop="code" label="编码"/><el-table-column prop="productName" label="试剂"/>
          <el-table-column label="结算时点"><template #default="{ row }">{{ points[row.triggerPoint] }}</template></el-table-column>
          <el-table-column prop="capacity" label="容量"/><el-table-column prop="openHours" label="开瓶时长"/><el-table-column prop="machineHours" label="上机时长"/>
          <el-table-column label="状态"><template #default="{ row }">{{ row.enabled ? '启用' : '停用' }}</template></el-table-column>
          <el-table-column label="操作"><template #default="{ row }"><el-button link @click="edit(row)">修改</el-button></template></el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </el-dialog>
</template>
<style scoped>
.controls { display:flex; align-items:center; gap:10px; flex-wrap:wrap; margin:12px 0; }
</style>
