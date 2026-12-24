<script setup lang="ts">
import {ref} from 'vue'
import {ElMessage} from 'element-plus'
import {getData,postData} from '../../api/http'
import {useAuthStore} from '../../stores/auth'
type Rule={scenario:string;basis:string}
const auth=useAuthStore()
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
</script>
<template>
  <el-button v-if="auth.supports('charge-cost')" @click="show">计费成本归属</el-button>
  <el-dialog v-model="visible" title="计费成本归属" append-to-body width="min(540px,94vw)">
    <p>有手术号时按手术场景处理。实际使用科室缺省时沿用计费科室。其他指定科室缺失时需补传。历史记录保持原归属。</p>
    <el-form label-width="90px">
      <el-form-item v-for="r in rules" :key="r.scenario" :label="r.scenario==='surgery'?'手术计费':'普通计费'">
        <el-select style="width:200px;margin-right:10px" v-model="r.basis" :disabled="!auth.canWrite('system-config')">
          <el-option v-for="(name,key) in {actual:'实际使用科室',patient:'患者所属科室',ordering:'开单科室',executing:'执行科室'}" :key="key" :value="key" :label="name"/>
        </el-select>
        <el-button v-if="auth.canWrite('system-config')" @click="save(r)">保存</el-button>
      </el-form-item>
    </el-form>
  </el-dialog>
</template>
