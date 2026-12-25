<script setup lang="ts">
import { reactive, ref, computed } from 'vue'
import { getData, postData } from '../../api/http'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../../components/common/BaseModal.vue'
import SpdButton from '../../components/common/SpdButton.vue'
const props = defineProps<{ shelf?: boolean }>()
const auth = useAuthStore()
const notify = useNotify()
const open = ref(false)
const busy = ref(false)
const canEdit = computed(() => props.shelf ? auth.canWrite('receiving-acceptance') : auth.hasPermission('purchase-demand:create'))
const path = props.shelf ? '/receiving-orders/putaway' : '/purchase-orders/control'
const title = props.shelf ? '上架管理' : '采购预警与紧急配送'
interface Row {
  separate_receipt?: boolean | number
  id: number; name: string; mode: string; location_code: string; warehouse_id: number
  warehouse_name: string; product_code: string; policy: string; risk_level: string; idle_days: number
  low_qty: number; high_qty: number; qty: number; idle?: number
}
const data = ref<Record<string, Row[]>>({})
const form = reactive({ warehouse: undefined as number | undefined, product: '', low: 10, high: 30, days: 90,
  level: '中', policy: 'warn', quantity: 1, reason: '', reference: '', mode: 'none', location: '' })
const separate = ref(false)
function disposition(action: string, item: number) {
  if (!window.confirm('确认本次拒收处置？保存后不能重复处理。')) return
  void run(action,item)
}
async function run(action = '', id?: number) {
  if (busy.value) return
  busy.value = true
  try {
    data.value = action ? await postData(path + '/' + action, { ...form, id }) : await getData(path)
    open.value = true
    if (action) notify.show('success', '操作已保存')
  } catch (e) { notify.show('error', e instanceof Error ? e.message : '操作失败') }
  finally { busy.value = false }
}
const policies: Record<string,string> = { warn: '提醒', block: '限制', review: '审批' }
const modes: Record<string,string> = { direct: '入库即上架', later: '入库后上架', none: '无货位管理' }
const states: Record<string,string> = { pending: '待审批', approved: '已批准', used: '已使用' }
function selectWarehouse(id: number) {
  const row = data.value.warehouses?.find(item => item.id === id)
  separate.value = Boolean(Number(row?.separate_receipt))
  form.location = row?.location_code || ''
  form.mode = row?.mode || 'none'
}
</script>
<template>
  <SpdButton :label="title" tone="neutral" :loading="busy" @click="run()" />
  <BaseModal :open="open" :title="title" width="1000px" @close="open = false">
    <template #body>
      <el-form label-position="top" inline :disabled="busy">
        <el-form-item label="一级库">
          <el-select v-model="form.warehouse" filterable style="width:190px" @change="selectWarehouse">
            <el-option v-for="w in data.warehouses" :key="w.id" :value="w.id" :label="w.name" />
          </el-select>
        </el-form-item>
        <template v-if="shelf">
          <el-form-item label="分离验收与入库">
            <el-switch v-model="separate" :disabled="!canEdit || !form.warehouse"/>
            <el-button v-if="canEdit" :disabled="!form.warehouse" @click="run(separate ? 'separate' : 'combined')">保存入库方式</el-button>
          </el-form-item>
          <el-form-item label="本次分批数量"><el-input-number v-model="form.quantity" :min="1" :precision="0"/></el-form-item>
          <el-form-item label="分批上架流水号或补送凭证号"><el-input v-model.trim="form.reference" maxlength="80"/></el-form-item>
          <el-form-item label="收货上架方式"><el-select v-model="form.mode" style="width:150px">
            <el-option v-for="(text, key) in modes" :key="key" :label="text" :value="key" />
          </el-select></el-form-item>
          <el-form-item label="默认货位或本次上架货位"><el-input v-model.trim="form.location" placeholder="货位编码" /></el-form-item>
          <el-form-item label="仓库策略"><el-button v-if="canEdit" @click="run('mode')">保存策略</el-button></el-form-item>
        </template>
        <template v-else>
          <el-form-item label="院内耗材编码"><el-input v-model.trim="form.product" /></el-form-item>
          <el-form-item label="库存下限"><el-input-number v-model="form.low" :min="0" :precision="0" /></el-form-item>
          <el-form-item label="库存上限"><el-input-number v-model="form.high" :min="form.low" :precision="0" /></el-form-item>
          <el-form-item label="无出入库天数"><el-input-number v-model="form.days" :min="1" :precision="0" /></el-form-item>
          <el-form-item label="滞销等级"><el-select v-model="form.level" style="width:90px"><el-option v-for="v in ['低','中','高']" :key="v" :value="v" /></el-select></el-form-item>
          <el-form-item label="再采购处理"><el-select v-model="form.policy" style="width:105px">
            <el-option v-for="(text,key) in policies" :key="key" :value="key" :label="text" />
          </el-select></el-form-item>
          <el-form-item label="每日 04:15 检查"><el-button v-if="canEdit" @click="run('rule')">保存预警规则</el-button></el-form-item>
          <el-divider />
          <el-form-item label="申请或本次发货数量"><el-input-number v-model="form.quantity" :min="1" :precision="0" /></el-form-item>
          <el-form-item label="申请原因"><el-input v-model.trim="form.reason" maxlength="500" /></el-form-item>
          <el-form-item label="使用上方库房和耗材" v-if="canEdit"><el-button @click="run('urgent')">申请紧急配送</el-button><el-button @click="run('stagnant')">申请滞销再采购</el-button></el-form-item>
          <el-form-item label="发货凭证号"><el-input v-model.trim="form.reference" maxlength="80" /></el-form-item>
        </template>
      </el-form>
      <template v-if="shelf">
      <el-table :data="data.tasks" max-height="220">
        <el-table-column prop="warehouse_name" label="库房" /><el-table-column prop="product_code" label="耗材编码" />
        <el-table-column prop="system_batch_no" label="批次" /><el-table-column prop="quantity" label="数量" />
        <el-table-column prop="location_code" label="货位" />
        <el-table-column prop="remaining" label="待上架"/>
        <el-table-column label="上架" width="230"><template #default="{row}">
          <span v-if="row.completed_at">已完成</span>
          <el-button v-else-if="canEdit" :disabled="form.warehouse !== row.warehouse_id || !form.location || busy" @click="run('complete',row.batch_id)">全部剩余</el-button>
          <span v-else>待上架</span>
          <el-button v-if="canEdit && !row.completed_at" :disabled="form.warehouse !== row.warehouse_id || !form.location || !form.reference || form.quantity > row.remaining || busy" @click="run('allocate',row.batch_id)">分批上架</el-button>
        </template></el-table-column>
      </el-table>
      <h4>拒收处置</h4>
      <el-table :data="data.refusals" max-height="200">
        <el-table-column prop="receiving_no" label="收货单"/>
        <el-table-column prop="warehouse_name" label="库房"/>
        <el-table-column prop="product_code" label="耗材编码"/>
        <el-table-column prop="rejected" label="拒收数量"/>
        <el-table-column prop="reference_no" label="处置凭证"/>
        <el-table-column label="处置" width="250"><template #default="{row}">
          <span v-if="row.outcome">{{ row.outcome === 'redeliver' ? '已登记补送' : row.outcome === 'repool' ? '已回池' : '已关闭' }}</span>
          <template v-else-if="canEdit && form.warehouse === row.warehouse_id">
            <el-button :disabled="busy || !form.reference" @click="disposition('redeliver',row.item_id)">补送</el-button>
            <el-button :disabled="busy" @click="disposition('repool',row.item_id)">回池</el-button>
            <el-button :disabled="busy" @click="disposition('closed',row.item_id)">关闭</el-button>
          </template><span v-else>待处理</span>
        </template></el-table-column>
      </el-table>
      </template>
      <el-tabs v-else>
        <el-tab-pane label="审批与发货">
          <el-table :data="data.requests" max-height="295">
            <el-table-column prop="id" label="单号" width="65"/><el-table-column prop="warehouse_name" label="库房"/>
            <el-table-column prop="product_code" label="耗材编码"/><el-table-column prop="reason" label="原因"/>
            <el-table-column label="申请类型"><template #default="{row}">{{ row.kind === 'urgent' ? '紧急配送' : '滞销再采购' }}</template></el-table-column>
            <el-table-column prop="quantity" label="申请量"/><el-table-column prop="shipped" label="已发"/><el-table-column prop="received" label="已收"/>
            <el-table-column label="状态"><template #default="{row}">{{ states[row.state] }}</template></el-table-column>
            <el-table-column label="操作"><template #default="{row}">
              <el-button link v-if="row.state==='pending' && auth.hasPermission('purchase-demand:review')" @click="run('approve',row.id)">批准</el-button>
              <el-button link v-if="canEdit && row.kind==='urgent' && row.state==='approved' && row.shipped<row.quantity" @click="run('ship',row.id)">登记发货</el-button>
            </template></el-table-column>
          </el-table>
        </el-tab-pane>
        <el-tab-pane label="库存规则">
          <el-table :data="data.rules" max-height="295">
            <el-table-column prop="warehouse_name" label="库房"/><el-table-column prop="product_code" label="耗材编码"/>
            <el-table-column prop="qty" label="可用量"/><el-table-column prop="low_qty" label="下限"/><el-table-column prop="high_qty" label="上限"/>
            <el-table-column prop="idle_days" label="滞销天数"/><el-table-column prop="risk_level" label="等级"/>
            <el-table-column label="策略"><template #default="{row}">{{ policies[row.policy] }}</template></el-table-column>
          </el-table>
        </el-tab-pane>
        <el-tab-pane label="预警记录">
          <el-table :data="data.scans" max-height="295">
            <el-table-column prop="run_day" label="日期"/><el-table-column prop="warehouse_name" label="库房"/>
            <el-table-column prop="product_code" label="耗材编码"/><el-table-column prop="result" label="预警"/>
            <el-table-column prop="demand_no" label="需求单号"/>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </template>
  </BaseModal>
</template>
