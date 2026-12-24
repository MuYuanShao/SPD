<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import BaseModal from '../../components/common/BaseModal.vue'
import { getData, postData } from '../../api/http'

type Line = { productCode:string; productionBatchNo:string; udiCode:string; productionDate:string; expireDate:string; quantity:number }
type Doc = { id:number; state:string; created_at:string; mime:string; original?:string; pages?:string; reviews:{product_code:string;page_no:number;source_line:string;fields:string}[] }
const props=defineProps<{items:Line[];selected:number[]}>()
const emit=defineEmits<{applied:[index:number]}>()
const path='/receiving-orders/ocr'
const docs=ref<Doc[]>([]), current=ref<Doc>(), preview=ref(''), open=ref(false), busy=ref(false)
const page=ref(1), index=ref(0), source=ref('')
const pages=computed(()=>current.value?.pages?.split('\f')??[])
const blank=()=>({productionBatchNo:'',udiCode:'',productionDate:'',expireDate:'',quantity:''})
const draft=ref(blank())
const states:Record<string,string>={queued:'排队中',running:'识别中',ready:'待核对',failed:'识别失败'}
let generation=0, timer:number|undefined
function reset(){
  ++generation
  clearTimeout(timer)
  if(preview.value)URL.revokeObjectURL(preview.value)
  preview.value=''
  current.value=undefined
  draft.value=blank()
  source.value=''
  page.value=1
}
onUnmounted(reset)
async function show(){
  index.value=props.selected[0]??0
  open.value=true
  docs.value=await getData<Doc[]>(path)
}
function fill(line=''){
  source.value=line
  const text=(line||pages.value[page.value-1]||'').replace(/：/g,':')
  const date=(s?:string)=>s?.replace(/[./]/g,'-')??''
  draft.value={
    productionBatchNo:text.match(/(?:LOT|批\s*号)\s*[:#]?\s*([A-Z0-9._-]+)/i)?.[1]??'',
    udiCode:text.match(/UDI\s*[:#]?\s*([^\s]+)/i)?.[1]??'',
    productionDate:date(text.match(/(?:MFG|生产日期)\s*:?\s*(\d{4}[-./]\d{2}[-./]\d{2})/i)?.[1]),
    expireDate:date(text.match(/(?:EXP|有效期至|失效日期)\s*:?\s*(\d{4}[-./]\d{2}[-./]\d{2})/i)?.[1]),
    quantity:text.match(/(?:QTY|数\s*量)\s*:?\s*(\d+)(?![\d.])/i)?.[1]??''
  }
}
async function load(id:number){
  reset()
  const token=generation
  const doc=await getData<Doc>(path+'/'+id)
  if(token!==generation)return
  current.value=doc
  const entry=docs.value.find(row=>row.id===id)
  if(entry)entry.state=doc.state
  if(doc.state==='queued'||doc.state==='running'){
    timer=window.setTimeout(()=>load(id),2000)
  }else if(doc.original){
    preview.value=URL.createObjectURL(new Blob([Uint8Array.from(atob(doc.original),c=>c.charCodeAt(0))],{type:doc.mime}))
    fill()
  }
}
async function upload(e:Event){
  const input=e.target as HTMLInputElement
  const file=input.files?.[0]
  input.value=''
  if(!file)return
  if(file.size>8388608)return ElMessage.warning('原件不能超过8MB')
  busy.value=true
  try{
    const data=new FormData()
    data.append('file',file)
    const id=await postData<number>(path,data)
    docs.value=await getData<Doc[]>(path)
    await load(id)
  }finally{busy.value=false}
}
async function confirm(){
  const row=props.items[index.value], doc=current.value
  if(!row?.productCode||doc?.state!=='ready')return
  const v={...draft.value}
  const qty=v.quantity?Number(v.quantity):null
  if(qty!==null&&(!Number.isSafeInteger(qty)||qty<1))return ElMessage.warning('请输入正整数数量')
  if(!Object.values(v).some(Boolean))return ElMessage.warning('请核对并填写至少一个字段')
  busy.value=true
  try{
    await postData(path+'/'+doc.id+'/confirm',{...v,product:row.productCode,source:source.value,page:page.value,
      productionDate:v.productionDate||null,expireDate:v.expireDate||null,quantity:qty},{freeTextFields:['source','udiCode','productionBatchNo']})
    for(const k of ['productionDate','expireDate','productionBatchNo','udiCode'] as const)if(v[k])row[k]=v[k]
    if(qty!==null)row.quantity=qty
    emit('applied',index.value)
    ElMessage.success('已填入草稿，请核对后保存收货单')
    open.value=false
    reset()
  }finally{busy.value=false}
}
</script>
<template>
  <el-button native-type="button" @click="show">配送单识别</el-button>
  <BaseModal :open="open" title="配送单识别与核对" width="1080px" :close-on-overlay="false" @close="open=false;reset()">
    <template #body>
      <div class="ocr-tools">
        <label>图片或 PDF<input type="file" accept="image/jpeg,image/png,application/pdf" :disabled="busy" @change="upload"></label>
        <label>拍照<input type="file" capture="environment" accept="image/*" :disabled="busy" @change="upload"></label>
        <select aria-label="最近的原件" :value="current?.id||''" @change="load(Number(($event.target as HTMLSelectElement).value))">
          <option disabled value="">本人最近的原件</option>
          <option v-for="d in docs" :key="d.id" :value="d.id">#{{ d.id }} {{d.created_at}} · {{states[d.state]}}</option>
        </select>
      </div>
      <p v-if="!current">支持 JPG、PNG 和最多 20 页的 PDF，文件不超过 8MB。可在另一台设备登录同一账号继续核对。</p>
      <p v-else-if="!preview">{{states[current.state]}} {{current.state==='failed'?'请检查原件是否清晰、未加密，并确认服务器已安装本地识别语言包。':''}}</p>
      <div v-else class="ocr-content">
        <iframe v-if="current.mime==='application/pdf'" :src="preview+'#page='+page" title="配送单原件"/>
        <img v-else :src="preview" alt="配送单原件">
        <section>
          <label>核对页<select v-model.number="page" @change="fill()"><option v-for="n in pages.length" :key="n" :value="n">第 {{n}} 页</option></select></label>
          <label>填入明细<select v-model.number="index" @change="fill()"><option v-for="(item,i) in items" :key="i" :value="i">{{i+1}} · {{item.productCode||'请先选择商品'}}</option></select></label>
          <div class="ocr-text"><button type="button" v-for="(line,i) in pages[page-1]?.split(/\r?\n/)" :key="i" @click="fill(line.slice(0,500))">{{line}}</button></div>
          <button type="button" @click="fill()">重新提取本页</button>
          <button v-for="(r,i) in current.reviews.filter(r=>r.page_no===page&&r.product_code===items[index]?.productCode)" :key="i" type="button" @click="draft=JSON.parse(r.fields);source=r.source_line">上次核对 {{JSON.parse(r.fields).productionBatchNo}}</button>
          <label>生产批号<input v-model.trim="draft.productionBatchNo"></label>
          <label>UDI<input v-model.trim="draft.udiCode"></label>
          <label>生产日期<input type="date" v-model="draft.productionDate"></label>
          <label>失效日期<input type="date" v-model="draft.expireDate"></label>
          <label>收货数量<input inputmode="numeric" v-model.trim="draft.quantity"></label>
        </section>
      </div>
    </template>
    <template #footer>
      <span>非空字段将覆盖所选行，确认后仍需保存收货单。</span>
      <el-button type="primary" :loading="busy" :disabled="!preview||!items[index]?.productCode" @click="confirm">确认填入草稿</el-button>
    </template>
  </BaseModal>
</template>
<style scoped>
.ocr-tools,.ocr-content{display:flex;gap:12px;flex-wrap:wrap}
.ocr-tools label,.ocr-text button{cursor:pointer;color:var(--el-color-primary)}
.ocr-tools input{display:none}
.ocr-content{margin-top:12px}
.ocr-content section,.ocr-content iframe,.ocr-content img{flex:1 1 320px;min-width:0;width:100%}
.ocr-content iframe,.ocr-content img{height:52vh;object-fit:contain;border:1px solid var(--el-border-color)}
.ocr-content label{display:grid;grid-template-columns:6em 1fr;align-items:center;margin:6px 0}
.ocr-content input,select,button{padding:5px;color:inherit;background:var(--el-bg-color);border:1px solid var(--el-border-color);min-width:0}
.ocr-text{max-height:17vh;overflow:auto;margin-bottom:6px}
.ocr-text button{display:block;text-align:left;width:100%;overflow-wrap:anywhere}
</style>
