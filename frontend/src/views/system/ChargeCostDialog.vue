<script setup lang="ts">
import {computed, ref} from 'vue'
import {ElForm, ElFormItem, ElMessage, ElPagination, ElPopconfirm} from 'element-plus'
import {getData,getServerPage,postData,type PageResult} from '../../api/http'
import {useAuthStore} from '../../stores/auth'
type Rule={scenario:string;basis:string}
type Pending={id:number;chargeNo:string;productName:string;actualDept:string;basis:string;deptCode?:string}
const scenarios:Record<string,string>={routine:'普通高值',surgery:'手术高值',low_value:'低值计费'}
const bases:Record<string,string>={actual:'实际使用科室',patient:'患者所属科室',ordering:'开单科室',executing:'执行科室'}
const pending=ref<Pending[]>([])
const page=ref(1)
const size=20
const total=ref(0)
const queried=ref(false)
let generation=0
const busy=ref(false)
const auth=useAuthStore()
const canManage=computed(()=>auth.currentUser?.dataScope===1 && auth.canWrite('system-config'))
const rules=ref<Rule[]>([])
const visible=ref(false)
const path='/system-config/charge-cost'
async function show(){
  rules.value=await getData<Rule[]>(path)
  visible.value=true
}
async function save(rule:Rule){
  await postData(path,rule)
  ElMessage.success('已保存，后续计费按新规则归属')
}
function resetPending(){
  generation++
  pending.value=[]
  page.value=1
  total.value=0
  queried.value=false
}
async function loadPending(target:number):Promise<void>{
  const request=++generation
  const result=await getServerPage<PageResult<Pending>>(path+'/pending',{params:{page:target,size}})
  if(request!==generation)return
  const last=Math.max(1,Math.ceil(result.total/size))
  if(target>last)return await loadPending(last)
  pending.value=result.rows
  page.value=result.page
  total.value=result.total
  queried.value=true
}
async function refresh(target:number){
  if(busy.value||!canManage.value)return
  busy.value=true
  try{await loadPending(target)}finally{busy.value=false}
}
async function complete(row:Pending){
  if(busy.value||!canManage.value||!row.deptCode?.trim())return
  const request=generation
  busy.value=true
  try{
    await postData(path+'/complete',{id:row.id,deptCode:row.deptCode.trim()})
    ElMessage.success('已补录归属科室')
    if(request===generation){
      pending.value=pending.value.filter(item=>item.id!==row.id)
      total.value=Math.max(0,total.value-1)
      await loadPending(pending.value.length?page.value:Math.max(1,page.value-1))
    }
  }finally{busy.value=false}
}
</script>
<template>
  <el-button v-if="auth.supports('charge-cost')" @click="show">计费成本归属</el-button>
  <el-dialog v-model="visible" title="计费成本归属" append-to-body width="min(820px,94vw)" @closed="resetPending">
    <p>高值有手术号时按手术处理，实际科室缺省时沿用计费科室。低值首次绑定原消耗时确定规则，指定科室缺失时挂起待补，不自动分摊。历史归属保持不变。</p>
    <el-form label-width="90px">
      <el-form-item v-for="r in rules" :key="r.scenario" :label="scenarios[r.scenario]">
        <el-select style="width:200px;margin-right:10px" v-model="r.basis" :disabled="!canManage">
          <el-option v-for="(name,key) in bases" :key="key" :value="key" :label="name"/>
        </el-select>
        <el-button v-if="canManage" @click="save(r)">保存</el-button>
      </el-form-item>
    </el-form>
    <template v-if="canManage">
      <el-button :disabled="busy" @click="refresh(1)">查询低值待补归属</el-button>
      <p v-if="queried && !total && !busy" role="status">暂无低值待补归属</p>
      <el-table v-if="pending.length" :data="pending" row-key="id" max-height="300">
        <el-table-column prop="chargeNo" label="收费单号"/>
        <el-table-column prop="productName" label="商品"/>
        <el-table-column prop="actualDept" label="实际科室"/>
        <el-table-column label="待补项目"><template #default="{row}">{{ bases[row.basis] }}</template></el-table-column>
        <el-table-column label="归属科室编码" width="150"><template #default="{row}"><el-input v-model="row.deptCode" maxlength="80"/></template></el-table-column>
        <el-table-column label="操作" width="90"><template #default="{row}">
          <el-popconfirm :title="'确认将 '+row.chargeNo+' 归属到 '+row.deptCode+'？'" @confirm="complete(row)">
            <template #reference><el-button :disabled="busy||!row.deptCode?.trim()">补录</el-button></template>
          </el-popconfirm>
        </template></el-table-column>
      </el-table>
      <el-pagination v-if="queried && total" :current-page="page" :page-size="size" :total="total"
        :disabled="busy" layout="total, prev, pager, next" @current-change="refresh"/>
    </template>
  </el-dialog>
</template>
