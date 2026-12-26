<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { convertFactory, getFactoryData, publishFactoryData, type FactoryConversion, type FactoryData, type FactoryVersion } from '../../api/factoryPackaging'
import { resolveErrorMessage, useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'

const props = defineProps<{ productCode: string; writable: boolean }>()
const emit = defineEmits<{ close: [] }>()
const notify = useNotify()
const data = ref<FactoryData>()
const dept = ref('')
const history = ref<FactoryVersion>()
const busy = ref(false)
const error = ref('')
const reason = ref('')
const partial = ref(false)
const barcode = ref('')
const quantity = ref('')
const result = ref<FactoryConversion>()
const levels = ref<Array<{ unit: string; factor: number; codes: string }>>([])
const current = computed(() => data.value?.versions.find(v => v.active && (v.deptCode || '') === dept.value))
const effective = computed(() => current.value ?? data.value?.versions.find(v => v.active && !v.deptCode))
const selected = computed(() => history.value ?? effective.value)
const editable = computed(() => props.writable && !history.value && !busy.value)
const base = computed(() => levels.value.map((_, i) => levels.value.slice(0, i+1).reduce((n, l) => n * l.factor, 1)))

function reset(v?: FactoryVersion) {
  history.value = v
  error.value = reason.value = barcode.value = quantity.value = ''
  result.value = undefined
  const source = selected.value
  partial.value = source?.allowPartial ?? false
  levels.value = source?.levels.map(l => ({ unit: l.unit, factor: l.factor, codes: l.barcodes.join('，') }))
    ?? [{ unit: data.value?.unit ?? '', factor: 1, codes: '' }]
}
watch([barcode, quantity], () => { result.value = undefined })
async function load() {
  busy.value = true
  try {
    data.value = await getFactoryData(props.productCode)
    reset()
  } catch (e) {
    data.value = undefined
    error.value = resolveErrorMessage(e, '原厂包装加载失败')
  } finally { busy.value = false }
}
onMounted(load)
async function publish() {
  if (!data.value || !editable.value) return
  const rows = levels.value.map(l => ({
    unit: l.unit.trim(), factor: Number(l.factor), barcodes: l.codes.split(/[,，\s]+/).filter(Boolean)
  }))
  if (rows[0]?.unit !== data.value.unit) return notify.warning('最小单位已变化，请核对商品资料')
  if (!reason.value.trim()) return notify.warning('请填写变更原因')
  if (rows.some((r, i) => !r.unit || !Number.isSafeInteger(r.factor) || r.factor < (i ? 2 : 1)
      || !Number.isSafeInteger(base.value[i]) || r.barcodes.length < 1 || r.barcodes.length > 10))
    return notify.warning('请填写各层单位、整数倍数和 1 至 10 个条码')
  const codes = rows.flatMap(r => r.barcodes)
  if (new Set(codes).size !== codes.length) return notify.warning('包装条码重复')
  busy.value = true
  error.value = ''
  try {
    await publishFactoryData(props.productCode, { deptCode: dept.value, expectedVersion: current.value?.versionNo ?? 0,
      reason: reason.value.trim(), allowPartial: partial.value, levels: rows })
    notify.success('已发布原厂包装新版本')
    await load()
  } catch (e) { error.value = resolveErrorMessage(e, '发布失败，请重新核对版本') }
  finally { busy.value = false }
}

async function convert() {
  if (busy.value || !barcode.value.trim()) return
  busy.value = true
  error.value = ''
  result.value = undefined
  try {
    result.value = await convertFactory(props.productCode, {
      deptCode: history.value ? history.value.deptCode || '' : dept.value,
      barcode: barcode.value.trim(), quantity: quantity.value ? Number(quantity.value) : undefined,
      versionId: history.value?.versionId
    })
  } catch (e) { error.value = resolveErrorMessage(e, '条码换算失败') }
  finally { busy.value = false }
}
</script>

<template>
  <BaseModal :open="true" title="原厂包装管理" :subtitle="productCode" width="1060px" :close-on-overlay="false"
    @close="!busy && emit('close')">
    <template #body>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="!data"> {{ busy ? '正在加载原厂包装…' : '未获取包装资料' }} </p>
      <div v-else class="factory">
        <aside>
          <strong>版本记录</strong>
          <button v-for="v in data.versions" :key="v.versionId" type="button" :disabled="busy"
            :class="{ active: v.versionId === history?.versionId }" @click="reset(v)">
            {{ v.deptName || '全院' }} · V{{ v.versionNo }}
            <small>{{ v.active ? '生效中' : '历史' }}　{{ v.createdAt }}</small>
          </button>
          <p v-if="!data.versions.length">暂无版本</p>
        </aside>
        <section>
          <div class="line">
            <template v-if="history">
              <strong>{{ history.deptName || '全院' }} · V{{ history.versionNo }}（只读）</strong>
              <SpdButton label="返回当前配置" :disabled="busy" @click="reset()" />
            </template>
            <template v-else>
              <span>适用范围</span>
              <el-select v-model="dept" aria-label="适用范围" filterable :disabled="busy" style="width: 200px" @change="reset()">
                <el-option value="" label="全院" />
                <el-option v-for="d in data.departments" :key="d.deptCode" :value="d.deptCode" :label="d.deptName" />
              </el-select>
              <span>{{ current ? '当前 V' + current.versionNo : effective ? '沿用全院 V' + effective.versionNo : '未配置' }}</span>
            </template>
            <el-checkbox v-model="partial" :disabled="!editable">允许非整包申领</el-checkbox>
          </div>
          <p>最小单位单价 ¥{{ Number(history?.unitPrice ?? data.unitPrice).toFixed(6) }} / {{ history?.unit || data.unit }}。每层最多 10 个条码，用逗号或空格分隔。</p>
          <table class="spd-modal-table">
            <thead><tr><th>包装单位</th><th>上一级倍数</th><th>最小单位数</th><th>原厂条码</th></tr></thead>
            <tbody>
              <tr v-for="(l,i) in levels" :key="i">
                <td><el-input v-model="l.unit" :disabled="!editable || i===0" :aria-label="'第'+(i+1)+'层单位'" /></td>
                <td><el-input v-model.number="l.factor" type="number" min="2" step="1" :disabled="!editable || i===0" :aria-label="'第'+(i+1)+'层倍数'" /></td>
                <td>{{ base[i] }}</td>
                <td><el-input v-model="l.codes" type="textarea" :autosize="{minRows:1,maxRows:4}" :readonly="!editable" :aria-label="'第'+(i+1)+'层条码'" /></td>
              </tr>
            </tbody>
          </table>
          <p v-if="history">变更原因　{{ history.reason }}</p>
          <div v-else-if="writable" class="line">
            <SpdButton label="增加层级" :disabled="!editable || levels.length >= 6" @click="levels.push({unit:'',factor:2,codes:''})" />
            <SpdButton label="移除末层" :disabled="!editable || levels.length < 2" @click="levels.pop()" />
            <el-input v-model="reason" style="flex:1" placeholder="填写变更原因" :disabled="busy" maxlength="200" />
          </div>
          <template v-if="selected">
            <strong>扫码换算 · {{ history ? '历史版本' : '已发布版本' }}</strong>
            <div class="line">
              <el-input v-model="barcode" :disabled="busy" placeholder="扫码或输入条码" style="flex:1" @keyup.enter="convert" />
              <span>最小单位数量</span>
              <el-input v-model="quantity" :disabled="busy" type="number" min="1" step="1" placeholder="默认整包" style="width:130px" @keyup.enter="convert" />
              <SpdButton label="换算" :disabled="busy || !barcode.trim()" @click="convert" />
            </div>
            <output v-if="result">V{{ result.versionNo }}　1 {{ result.packageUnit }} = {{ result.baseQty }} {{ result.unit }}　
              {{ result.quantity }} {{ result.unit }} × ¥{{ Number(result.unitPrice).toFixed(6) }} = ¥{{ Number(result.amount).toFixed(2) }}</output>
          </template>
        </section>
      </div>
    </template>
    <template #footer>
      <SpdButton label="关闭" :disabled="busy" @click="emit('close')" />
      <SpdButton v-if="!data && !busy" label="重新加载" @click="load" />
      <SpdButton v-if="data && writable && !history" label="发布新版本" tone="primary" :loading="busy" @click="publish" />
    </template>
  </BaseModal>
</template>

<style scoped>
.factory { display:grid; grid-template-columns:190px minmax(0,1fr); gap:18px; }
aside { display:flex; flex-direction:column; gap:6px; max-height:55vh; overflow:auto; }
aside button { background:transparent; color:inherit; text-align:left; border:1px solid var(--el-border-color); border-radius:5px; padding:8px; overflow-wrap:anywhere; cursor:pointer; }
aside button.active, aside button:hover { color:var(--el-color-primary); border-color:currentColor; }
small { display:block; margin-top:4px; }
p, small { color:var(--el-text-color-secondary); overflow-wrap:anywhere; }
[role=alert] { color:var(--el-color-danger); }
.line { display:flex; align-items:center; gap:10px; flex-wrap:wrap; margin:10px 0; }
section { min-width:0; overflow:auto; }
table { min-width:620px; width:100%; table-layout:fixed; }
th:not(:last-child) { width:116px; }
@media(max-width:900px){.factory { grid-template-columns:1fr; } aside { max-height:130px; }}
</style>
