<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { insuranceFields, lookupInsurance, type InsuranceValues, type InsuranceRow } from '../../api/insuranceDictionary'

const props = defineProps<{ modelValue?: InsuranceValues | null; readonly?: boolean; trial?: number }>()
const emit = defineEmits<{ 'update:modelValue': [value: InsuranceValues] }>()
type Field = typeof insuranceFields[number]
const full = 'insuranceClassCode'
const levels = [3, 5, 7, 10, 12, 15]
const options = ref<InsuranceRow[]>([])
const active = ref('')
const prefix = ref('')
const search = ref('')
const page = ref(1)
const total = ref(0)
const batch = ref(0)
const loading = ref(false)
const resolving = ref(false)
const note = ref('')
const values = computed(() => props.modelValue || {})
const medical = computed(() => values.value.medicalInsuranceCode || '')
let lookupTimer: ReturnType<typeof setTimeout> | undefined
onBeforeUnmount(() => { clearTimeout(lookupTimer); requestId++ })
const legacy = computed(() => !values.value.insuranceBatch && insuranceFields.some(f => values.value[f.key]))
let requestId = 0
let ownUpdate: InsuranceValues | undefined
watch(() => props.modelValue, value => {
  if (value && ownUpdate && value.medicalInsuranceCode === ownUpdate.medicalInsuranceCode && value.insuranceBatch === ownUpdate.insuranceBatch && insuranceFields.every(f => value[f.key] === ownUpdate?.[f.key])) return
  clearTimeout(lookupTimer)
  ownUpdate = undefined
  prefix.value = value?.insuranceClassCode || ''
  note.value = ''
  active.value = ''
  requestId++
  loading.value = resolving.value = false
}, { immediate: true })

function changeMedical(raw: string, retry = false) {
  const code = raw.trim().replace(/^c/, 'C')
  const head = code.slice(0, 15)
  const samePrefix = head.length === 15 && head === medical.value.slice(0, 15)
  const patch: InsuranceValues = { ...values.value, medicalInsuranceCode: code }
  if (!retry && samePrefix) {
    ownUpdate = patch
    emit('update:modelValue', patch)
    return
  }
  clearTimeout(lookupTimer)
  const id = ++requestId
  active.value = prefix.value = ''
  options.value = []
  loading.value = resolving.value = false
  patch.insuranceBatch = ''
  for (const field of insuranceFields) patch[field.key] = ''
  ownUpdate = patch
  emit('update:modelValue', patch)
  if (!code) { note.value = ''; return }
  if (code.length < 15) { note.value = '输入满 15 位后自动匹配'; return }
  if (!/^C[0-9]{14}$/.test(head)) { note.value = '前 15 位应为 C 加 14 位数字'; return }
  note.value = '正在匹配 ' + head
  lookupTimer = setTimeout(async () => {
    try {
      const result = await lookupInsurance(15, head, '', 1, undefined, props.trial)
      if (id !== requestId || props.readonly || medical.value.slice(0,15) !== head) return
      const row = result.rows[0]
      if (!result.batch) {
        note.value = '暂无生效字典，请先在字段管理中发布医保耗材分类批次。'
      } else if (result.total !== 1 || row?.insuranceClassCode !== head) {
        note.value = head + ' 未匹配到有效分类，请核对医保编码。'
      } else {
        batch.value = result.batch
        apply(row, 15)
        note.value = '已按前 15 位回填全部分类字段'
      }
    } catch (err) {
      if (id === requestId) note.value = err instanceof Error ? err.message : '匹配失败，请重试'
    }
  }, retry ? 0 : 220)
}

function parent(field: Field) {
  if (field.key === full) return ''
  const limit = levels[levels.indexOf(field.level) - 1] || 0
  return prefix.value.slice(0, limit)
}

function optionLabel(row: InsuranceRow, field: Field) {
  const code = row.insuranceClassCode
  const path = [row.insuranceCategory1, row.insuranceCategory2, row.insuranceCategory3]
  if (field.level <= 7) return code.slice(0,field.level) + ' · ' + path.slice(0,levels.indexOf(field.level)+1).join(' / ')
  const parts = [code.slice(0,field.level), ...path, row.insuranceGenericName]
  if (field.level >= 12) parts.push(row.insuranceMaterial)
  if (field.level === 15) parts.push(row.insuranceSpec)
  return parts.join(' · ')
}

async function query(field: Field, term = '', next = 1) {
  if (medical.value || resolving.value || (loading.value && active.value === field.key && search.value === term && page.value === next)) return
  const id = ++requestId
  active.value = field.key
  search.value = term
  page.value = next
  loading.value = true
  options.value = []
  total.value = 0
  try {
    const result = await lookupInsurance(field.level, parent(field), term, next, undefined, props.trial)
    if (id !== requestId) return
    options.value = result.rows
    total.value = result.total
    batch.value = result.batch
    note.value = values.value.insuranceBatch && String(result.batch) !== values.value.insuranceBatch && result.batch
      ? '当前批次已变更，请重新选择分类。' : !result.batch ? '暂无已发布的医保分类字典，原有字段保留。'
      : !result.total ? '当前分类或关键词下无有效记录，请修改搜索条件。' : ''
  } catch (err) {
    if (id === requestId) note.value = err instanceof Error ? err.message : '字典查询失败'
  } finally {
    if (id === requestId) loading.value = false
  }
}

function apply(row?: InsuranceRow, depth = 0) {
  const patch = { ...values.value, insuranceBatch: row ? String(batch.value) : '' } as InsuranceValues
  for (const f of insuranceFields) patch[f.key] = row && f.level <= depth ? row[f.key] : ''
  prefix.value = row?.insuranceClassCode.slice(0,depth) || ''
  ownUpdate = patch
  emit('update:modelValue', patch)
}

async function select(field: Field, code: string) {
  let row = options.value.find(o => o.insuranceClassCode === code)
  if (!row || resolving.value) return
  const id = ++requestId
  resolving.value = true
  active.value = ''
  try {
    let depth = Number(field.level)
    const old = values.value
    const previous = prefix.value
    let cleared = false
    // Keep only descendants that exist with the same code and name on the new path.
    for (const level of levels.filter(n => n > field.level && n <= previous.length)) {
      const candidate: string = row.insuranceClassCode.slice(0, depth) + previous.slice(depth, level)
      const result = await lookupInsurance(level, candidate, '', 1, batch.value, props.trial)
      if (id !== requestId) return
      const hit = result.rows[0]
      const names = insuranceFields.filter(f => f.level === level && f.key !== full && f.key !== 'insuranceCategoryCode')
      if (!hit || names.some(f => hit[f.key] !== old[f.key])) { cleared = true; break }
      row = hit
      depth = level
    }
    if (depth < 15) {
      const matches = await lookupInsurance(15, row.insuranceClassCode.slice(0,depth), '', 1, batch.value, props.trial)
      if (id !== requestId) return
      if (!matches.total) throw new Error('当前路径已失效，请重新选择')
      if (matches.total === 1) { row = matches.rows[0]; depth = 15 }
    }
    note.value = [cleared ? '已清除不兼容的下级选项。' : '', depth < 15 ? '仍有多条记录，请继续选择或直接选码。' : ''].join('')
    apply(row, depth)
  } catch (err) {
    if (id === requestId) note.value = err instanceof Error ? err.message : '分类核对失败'
  } finally {
    if (id === requestId) resolving.value = false
  }
}

function reset() {
  if (!window.confirm('清空本次编辑中的医保分类及关联字段？')) return
  requestId++
  active.value = ''
  note.value = ''
  loading.value = false
  apply()
}
</script>

<template>
  <div class="insurance-picker">
    <div class="insurance-caption">
      <strong>医保耗材分类</strong>
      <span v-if="legacy">历史值待核对</span>
      <span v-else-if="values.insuranceBatch">批次 #{{ values.insuranceBatch }}</span>
      <span v-else>可按 15 位码、分类或通用名检索</span>
      <span role="status">{{ note }}</span>
      <button v-if="!readonly && !medical && (legacy || values.insuranceBatch)" type="button" :disabled="resolving" @click="reset">清空分类</button>
    </div>
    <div class="insurance-code">
      <span>商品医保编码</span>
      <span v-if="readonly">{{ medical || '—' }}</span>
      <template v-else>
        <input aria-label="商品医保编码" :value="medical" maxlength="80" autocomplete="off"
          placeholder="输入完整医保编码，按前 15 位自动回填" :disabled="resolving"
          @input="changeMedical(($event.target as HTMLInputElement).value)"
          @keydown.enter.prevent="medical && changeMedical(medical,true)" />
        <button v-if="medical" type="button" @click="changeMedical(medical,true)">重新匹配</button>
      </template>
    </div>
    <div v-for="field in insuranceFields" :key="field.key" class="insurance-control">
      <span>{{ field.label }}</span>
      <span v-if="readonly || medical">{{ values[field.key] || '—' }}</span>
      <el-select v-else :aria-label="field.label" :model-value="values[field.key] ? 'snapshot-' + values[field.key] : undefined"
        :disabled="resolving" filterable remote remote-show-suffix :remote-method="(term: string) => query(field,term)"
        :loading="loading && active === field.key" placeholder="搜索或选择" :no-data-text="note || '暂无候选'"
        :no-match-text="note || '无匹配项'" @focus="query(field)"
        @change="(code: string) => select(field,code)">
        <template #label>{{ values[field.key] }}</template>
        <el-option v-for="row in active === field.key ? options : []" :key="row.insuranceClassCode"
          :label="optionLabel(row,field)" :value="row.insuranceClassCode" />
        <template v-if="active === field.key && total > 30" #footer>
          <div class="insurance-pager" @mousedown.prevent>
            <button type="button" :disabled="page === 1" @click.stop="query(field,search,page-1)">上一页</button>
            {{ page }} / {{ Math.ceil(total/30) }} · 共 {{ total }} 项
            <button type="button" :disabled="page*30 >= total" @click.stop="query(field,search,page+1)">下一页</button>
          </div>
        </template>
      </el-select>
    </div>
  </div>
</template>

<style scoped>
.insurance-picker { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(180px,100%),1fr)); gap:10px 14px; grid-column:1/-1; padding:10px 0; }
.insurance-code { grid-column:1/-1; display:flex; gap:10px; align-items:center; flex-wrap:wrap; overflow-wrap:anywhere; }
.insurance-code input { flex:1 1 300px; min-width:0; border:1px solid var(--el-border-color); border-radius:4px; background:var(--el-bg-color); color:inherit; padding:6px 10px; font:inherit; }
.insurance-caption,.insurance-pager { display:flex; align-items:center; flex-wrap:wrap; gap:10px; grid-column:1/-1; color:var(--el-text-color-secondary); }
.insurance-control { display:grid; align-content:start; gap:4px; min-width:0; overflow-wrap:anywhere; }
.insurance-control > span:first-child { color:var(--el-text-color-secondary); font-size:.9em; }
.insurance-picker button,.insurance-pager button { color:var(--el-color-primary); background:transparent; border:0; cursor:pointer; }
.insurance-pager button:disabled { color:var(--el-text-color-disabled); }
</style>
