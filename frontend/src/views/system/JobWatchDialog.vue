<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getData, postData } from '../../api/http'
import { useAuthStore } from '../../stores/auth'

const props = defineProps<{loss?: boolean}>()
const auth = useAuthStore()
const canEdit = computed(() => auth.canWrite(props.loss ? 'stocktaking-management' : 'system-config'))
const path = props.loss ? '/inventory/stocktaking/expiry-loss' : '/system-config/job-watch'
const open = ref(false)
const busy = ref(false)
const tab = ref(props.loss ? 'stock' : 'tasks')
type Row = Record<string, any>
const data = ref<Record<string, Row[]>>({})
const tabs = props.loss ? {stock:'过期散货',losses:'报损与调查'} : {tasks:'健康监控',runs:'任务运行',messages:'通知记录'}
const labels: Record<string,string> = {success:'成功',failed:'失败',running:'执行中',hospital:'医院承担',investigation:'待调查',reviewed:'已调查',
  failure:'执行失败',expiry:'临期提醒',alarm:'告警',escalation:'升级',recovery:'恢复'}
const columns: Record<string,Record<string,string>> = {
  tasks:{label:'任务',heartbeat:'最近心跳或成功时间',alarm_at:'异常开始',last_escalation:'最近升级'},
  runs:{label:'任务',period_key:'业务周期',state:'状态',attempts:'执行次数',started_at:'开始时间',ended_at:'结束时间',error_at:'最近报错时间',error_text:'报错原因'},
  messages:{created_at:'通知时间',label:'任务',kind:'类型',message:'通知内容',recipient:'接收人',read_at:'已读时间'},
  stock:{warehouse_name:'所在库房',location_code:'货位',product_name:'耗材名称',system_batch_no:'系统批次',expire_date:'有效期至',available_qty:'可报损数量'},
  losses:{created_at:'报损时间',warehouse_name:'库房',location_code:'货位',product_name:'耗材名称',system_batch_no:'系统批次',quantity:'数量',reason:'报损原因',evidence_count:'到期前已读天数',responsibility:'责任处理',conclusion:'调查结论'}
}
async function load(action?:string,body?:Row) {
  if (busy.value) return
  busy.value = true
  try {
    if (action) {
      await postData(path + '/' + action,body,{freeTextFields:['reason']})
      ElMessage.success('操作已完成')
    }
    data.value = await getData<Record<string,Row[]>>(path)
    open.value = true
  } catch (e) { ElMessage.error(e instanceof Error ? e.message : '操作失败') }
  finally { busy.value = false }
}
async function decide(row:Row,report:boolean) {
  const answer = await ElMessageBox.prompt(report
    ? '确认报损 ' + row.warehouse_name + '（货位 ' + row.location_code + '）' + row.product_name + ' 批次 ' + row.system_batch_no + ' 的散货 ' + row.available_qty + ' 件？将扣减库存并保留原结算。'
    : '请核对提醒送达情况和实物，填写调查结论。',report ? '过期报损' : '调查结论',
    {inputType:'textarea',inputPattern:/^[\s\S]{1,300}$/,inputErrorMessage:'请输入1至300字'}).catch(()=>null)
  if (answer) await load(report ? 'report':'conclude',{id:report ? row.balance_id:row.loss_id,
    reason:answer.value.trim(),quantity:row.available_qty,event:row.last_event_id})
}
</script>
<template>
  <el-button :loading="busy" @click="load()">{{ loss ? '过期报损' : '任务监控' }}</el-button>
  <el-dialog v-model="open" append-to-body width="92%" :title="loss ? '过期报损与责任调查' : '定时任务与健康监控'">
    <el-button class="refresh" size="small" @click="load()">刷新</el-button>
    <el-tabs v-model="tab">
      <el-tab-pane v-for="(label,key) in tabs" :key="key" :name="key" :label="label" />
    </el-tabs>
    <p v-if="tab==='tasks'">调度心跳中断超过 3 分钟触发告警。异常持续 15 分钟后通知升级联系人。临期通知优先发送给仓库负责人。</p>
    <p v-if="tab==='stock'">仅显示过期散货。提醒证据不足时仍可报损，系统自动转入调查。</p>
    <el-table v-loading="busy" :data="data[tab] || []" border max-height="480">
      <el-table-column v-for="(label,key) in columns[tab]" :key="key" :label="label" :min-width="key.endsWith('_at') || key==='heartbeat' ? 175:120">
        <template #default="{row}">{{ ['state','kind','responsibility'].includes(key) ? labels[row[key]] || row[key] : row[key] ?? '—' }}</template>
      </el-table-column>
      <template v-if="tab==='tasks'">
        <el-table-column v-for="field in ['recipient_id','escalation_id']" :key="field" :label="field==='recipient_id'?'指定通知人':'升级联系人'" width="190">
          <template #default="{row}">
            <el-select v-model="row[field]" filterable :disabled="!canEdit" placeholder="默认管理员">
              <el-option v-for="u in data.users" :key="u.user_id" :value="u.user_id" :label="u.real_name+' / '+u.username" />
            </el-select>
          </template>
        </el-table-column>
      </template>
      <el-table-column v-if="tab==='messages'" label="发送状态" width="100">
        <template #default="{row}">{{ !row.notice_id?'未送达':row.read_at?'已读':'已发送' }}</template>
      </el-table-column>
      <el-table-column v-else-if="canEdit" label="操作" width="105" fixed="right">
        <template #default="{row}">
          <el-button v-if="tab==='tasks'" link type="primary" :disabled="!row.recipient_id || !row.escalation_id" @click="load('settings',{key:row.job_key,recipient:row.recipient_id,escalation:row.escalation_id})">保存</el-button>
          <el-button v-if="tab==='runs' && row.state==='failed'" link type="primary" @click="load('retry',{key:row.job_key,period:row.period_key})">补偿执行</el-button>
          <el-button v-if="tab==='stock'" link type="danger" @click="decide(row,true)">报损</el-button>
          <el-button v-if="tab==='losses' && row.responsibility==='investigation'" link type="primary" @click="decide(row,false)">登记调查</el-button>
        </template>
      </el-table-column>
    </el-table>
  </el-dialog>
</template>
<style scoped>.refresh{float:right;position:relative;z-index:1}</style>
