<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { getData, postData } from '../../api/http'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

interface Option { id: number; name: string }
interface Policies {
  kinds: {kind: string; receipt: boolean | number}[]
  departments: (Option & {kind: string; qty: number; amount: number; mode: string})[]
  warehouses: (Option & {mode: string; manager: number; minutes: number})[]
  users: Option[]
}
interface Timeout { deliveryNo: string; productName: string; deptName: string; quantity: number; pickedAt: string }
const props = defineProps<{ picking?: boolean }>()
const auth = useAuthStore()
const notify = useNotify()
const replenishPath = '/operational-closure/department-policy/replenish'
const rule = reactive({dept:0,warehouse:0,code:'',method:'manual',confirmation:'manual',qty:1,days:7})
type RuleRow = typeof rule & { deptName:string; warehouseName:string }
const rules = ref<RuleRow[]>([])
async function replenish(save=false) {
  if (busy.value) return
  busy.value=true
  try {
    rules.value=save ? await postData<RuleRow[]>(replenishPath,{...rule}) : await getData<RuleRow[]>(replenishPath)
    if(save) notify.success('已保存补货规则')
  } catch(e) { notify.error(e instanceof Error ? e.message : '补货规则处理失败') }
  finally { busy.value=false }
}
function selectRule(row:RuleRow) {
  const {dept,warehouse,code,method,confirmation,qty,days}=row
  Object.assign(rule,{dept,warehouse,code,method,confirmation,qty:qty||1,days:days||7})
}
const title = computed(() => props.picking ? '拣货超时处理' : '科室与库房规则')
const url = computed(() => '/operational-closure/' + (props.picking ? 'picking-timeouts' : 'department-policy'))
const open = ref(false)
const busy = ref(false)
const options = ref<Policies>()
const rows = ref<Timeout[]>([])
const type = reactive({ target: 'kind', kind: '', receipt: false })
const department = reactive({ target: 'department', id: 0, kind: '', mode: 'none', qty: '', amount: '' })
const warehouse = reactive({ target: 'warehouse', id: 0, mode: 'inherit', manager: 0, minutes: 120 })
const release = reactive({ deliveryNo: '', scanned: '', quantity: '' })

function readDepartment() {
  const d = options.value?.departments.find(i => i.id === department.id)
  Object.assign(department, { kind: d?.kind || '', mode: d?.mode || 'none', qty: d?.qty ?? '', amount: d?.amount ?? '' })
}
function readWarehouse() {
  const w = options.value?.warehouses.find(i => i.id === warehouse.id)
  Object.assign(warehouse, { mode: w?.mode || 'inherit', manager: w?.manager || 0, minutes: w?.minutes || 120 })
}
async function run(payload?: object) {
  if (busy.value) return
  busy.value = true
  open.value = true
  try {
    if (props.picking) {
      if (payload) {
        await postData(url.value, payload)
        notify.success('已核实并释放占用')
      }
      Object.assign(release, { deliveryNo: '', scanned: '', quantity: '' })
      rows.value = await getData<Timeout[]>(url.value)
    } else {
      options.value = payload ? await postData<Policies>(url.value, payload, { freeTextFields: ['kind'] })
        : await getData<Policies>(url.value)
      readDepartment()
      readWarehouse()
      if (payload) notify.success('已保存规则')
    }
  } catch (e) {
    notify.error(e instanceof Error ? e.message : '操作失败，请刷新后重试')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <SpdButton v-if="auth.hasPermission(picking ? 'department-requisition:pick' : 'system-config:write')" :label="title" tone="neutral" @click="run()" />
  <BaseModal :open="open" :title="title" width="980px" :close-on-overlay="false" @close="!busy && (open = false)">
    <template #body>
      <div v-if="picking" class="policy">
        <strong>系统仅提醒。核实整单实物已返仓后，扫描配送单号并输入实收总量。</strong>
        <table class="spd-modal-table">
          <thead><tr><th>配送单号</th><th>科室</th><th>商品</th><th>占用量</th><th>拣货时间</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="row in rows" :key="row.deliveryNo">
              <td>{{ row.deliveryNo }}</td><td>{{ row.deptName }}</td><td>{{ row.productName }}</td>
              <td>{{ row.quantity }}</td><td>{{ row.pickedAt }}</td>
              <td><SpdButton label="核实实物" :disabled="busy" @click="Object.assign(release,{ deliveryNo:row.deliveryNo, scanned:'', quantity:'' })" /></td>
            </tr>
            <tr v-if="!busy && !rows.length"><td colspan="6">暂无超时配送单</td></tr>
          </tbody>
        </table>
        <form v-if="release.deliveryNo" @submit.prevent="run(release)">
          <strong>{{ release.deliveryNo }}</strong>
          <label>扫描配送单号<input v-model.trim="release.scanned" class="md-input" required /></label>
          <label>实收数量<input v-model="release.quantity" class="md-input" type="number" min="1" required /></label>
          <SpdButton type="submit" label="已核实，释放整单占用" :disabled="busy || release.scanned !== release.deliveryNo" />
        </form>
      </div>
      <div v-else-if="options" class="policy">
        <strong>科室类型字典 · 选择已有类型修改默认方式，或输入新类型</strong>
        <form @submit.prevent="run(type)">
          <label>类型名称<input v-model.trim="type.kind" class="md-input" maxlength="60" required /></label>
          <label>默认消耗方式<select v-model="type.receipt" class="md-input">
            <option :value="false">扫码消耗</option><option :value="true">签收即消耗</option>
          </select></label>
          <SpdButton label="保存类型" type="submit" :disabled="busy" />
        </form>
        <div class="types">
          <SpdButton v-for="k in options.kinds" :key="k.kind" :label="k.kind + ' · ' + (Number(k.receipt) ? '签收即消耗' : '扫码消耗')"
            @click="type.kind = k.kind; type.receipt = !!Number(k.receipt)" />
        </div>
        <strong>实际接收科室 · 单张申领单按最小单位合计数量和采购金额，任一超过上限即触发</strong>
        <form @submit.prevent="run({ ...department, qty: department.qty || null, amount: department.amount || null })">
          <label>科室<select class="md-input" v-model.number="department.id" @change="readDepartment">
            <option :value="0">请选择</option><option v-for="d in options.departments" :key="d.id" :value="d.id">{{ d.name }} #{{ d.id }}</option>
          </select></label>
          <label>科室类型<select class="md-input" v-model="department.kind" required>
            <option value="">请选择</option><option v-for="k in options.kinds" :key="k.kind">{{ k.kind }}</option>
          </select></label>
          <label>数量上限<input class="md-input" type="number" min="1" v-model="department.qty" /></label>
          <label>金额上限（元）<input class="md-input" type="number" min="0.0001" step="0.0001" v-model="department.amount" /></label>
          <label>超限处理<select class="md-input" v-model="department.mode">
            <option value="none">不限</option><option value="warn">预警</option><option value="block">强制拦截</option><option value="review">追加审批</option>
          </select></label>
          <SpdButton label="保存科室" type="submit" :disabled="busy || !department.id" />
        </form>
        <details v-if="auth.supports('replenish-rule') && auth.currentUser?.dataScope===1" @toggle="($event.target as HTMLDetailsElement).open && replenish()">
          <summary>共享库补货规则 · 按科室、库房和耗材分别设置</summary>
          <form @submit.prevent="replenish(true)">
            <label>接收科室<select v-model.number="rule.dept" class="md-input"><option :value="0">请选择</option><option v-for="d in options.departments" :key="d.id" :value="d.id">{{ d.name }} #{{d.id}}</option></select></label>
            <label>库房<select v-model.number="rule.warehouse" class="md-input"><option :value="0">请选择</option><option v-for="w in options.warehouses" :key="w.id" :value="w.id">{{w.name}} #{{w.id}}</option></select></label>
            <label>耗材编码<input class="md-input" v-model.trim="rule.code" required /></label>
            <label>补货方式<select class="md-input" v-model="rule.method"><option value="inherit">沿用默认</option><option value="manual">人工</option><option value="smart">智能</option><option value="fixed">定期定量</option></select></label>
            <label>确认方式<select class="md-input" v-model="rule.confirmation"><option value="manual">人工确认</option><option value="auto">自动确认</option></select></label>
            <template v-if="rule.method==='fixed'">
              <label>间隔天数<input class="md-input" type="number" required min="1" max="365" v-model.number="rule.days"/></label>
              <label>固定数量<input class="md-input" type="number" required min="1" v-model.number="rule.qty"/></label>
            </template>
            <SpdButton type="submit" label="保存补货规则" :disabled="busy || !rule.dept || !rule.warehouse"/>
          </form>
          <label>已有规则<select class="md-input" @change="selectRule(rules[Number(($event.target as HTMLSelectElement).value)])">
            <option selected disabled>选择以编辑</option><option v-for="(r,i) in rules" :key="i" :value="i">{{r.deptName}} / {{r.warehouseName}} / {{r.code}}</option>
          </select></label>
        </details>
        <strong>库房覆盖 · 仅直接使用的不收费耗材签收时自动消耗，收费及三级库中转物资保留库存。拣货超时按来源库提醒。</strong>
        <form @submit.prevent="run(warehouse)">
          <label>库房<select class="md-input" v-model.number="warehouse.id" @change="readWarehouse">
            <option :value="0">请选择</option><option v-for="w in options.warehouses" :key="w.id" :value="w.id">{{ w.name }} #{{ w.id }}</option>
          </select></label>
          <label>消耗方式<select class="md-input" v-model="warehouse.mode">
            <option value="inherit">按接收科室</option><option value="scan">扫码消耗</option><option value="receipt">签收即消耗</option>
          </select></label>
          <label>库房负责人<select class="md-input" v-model.number="warehouse.manager">
            <option :value="0">请选择</option><option v-for="u in options.users" :key="u.id" :value="u.id">{{ u.name }}</option>
          </select></label>
          <label>拣货超时（分钟）<input class="md-input" type="number" min="1" v-model="warehouse.minutes" required /></label>
          <SpdButton label="保存库房" type="submit" :disabled="busy || !warehouse.id || !warehouse.manager" />
        </form>
      </div>
    </template>
    <template #footer>
      <SpdButton label="刷新" :disabled="busy" @click="run()" />
      <SpdButton label="关闭" :disabled="busy" @click="open = false" />
    </template>
  </BaseModal>
</template>

<style scoped>
.policy { display: grid; gap: 14px; }
.policy form, .types { display: flex; gap: 10px; align-items: flex-end; flex-wrap: wrap; }
.policy label { display: grid; gap: 4px; flex: 1 1 125px; min-width: 0; }
.policy .md-input { width: 100%; min-width: 0; }
</style>
