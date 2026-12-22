<script setup lang='ts'>
import BaseModal from '../../components/common/BaseModal.vue'
import InsuranceSyncPanel from './InsuranceSyncPanel.vue'
import InsuranceClassification from '../../components/master-data/InsuranceClassification.vue'
import { computed, ref } from 'vue'
import { activateInsurance, insuranceBatches, insuranceFields, previewInsurance, stageInsurance,
  type DictionaryBatch, type DictionaryPage } from '../../api/insuranceDictionary'
import { notifySuccess, notifyWarning } from '../../composables/useNotify'

const open = ref(false)
const syncOpen = ref(false)
const trialAllowed = ref(false)
const trialOpen = ref(false)
const trialValues = ref<Record<string, string | null>>()
function showBatch(id?: number) {
  syncOpen.value = false
  void refresh(id)
}
const file = ref<File>()
const maintained = ref('')
const batches = ref<DictionaryBatch[]>([])
const active = ref(0)
const selected = ref<number>()
const current = computed(() => batches.value.find(b => b.id === selected.value))
const rollback = computed(() => !!current.value?.publishedAt && current.value.id < active.value)
const data = ref<DictionaryPage>()
const before = computed(() => new Map(data.value?.before?.map(r => [r.insuranceClassCode,r])))
const kind = ref('')
const keyword = ref('')
const page = ref(1)
const busy = ref(false)
const review = ref('')
const error = ref('')
const canSwitch = computed(() => !!data.value && current.value && current.value.id !== active.value &&
  !current.value.referenceOnly && !current.value.conflicts && (rollback.value || current.value.baseId === active.value))
let serial = 0

function fail(e: unknown) {
  error.value = e instanceof Error ? e.message : '医保分类操作失败'
}

async function preview(next = 1) {
  const id = ++serial
  data.value = undefined
  error.value = ''
  if (!selected.value) return
  try {
    const rows = await previewInsurance(selected.value, kind.value, keyword.value, next)
    if (serial === id) { data.value = rows; page.value = next }
  } catch (e) { if (serial === id) fail(e) }
}

function changeBatch() {
  trialOpen.value = false
  trialValues.value = undefined
  review.value = kind.value = keyword.value = ''
  return preview()
}

async function refresh(id?: number) {
  busy.value = true
  error.value = ''
  try {
    const result = await insuranceBatches()
    trialAllowed.value = result.trialAllowed
    batches.value = result.rows
    active.value = result.active
    selected.value = id || result.active || result.rows[0]?.id
    await changeBatch()
  } catch (e) { fail(e) } finally { busy.value = false }
}

async function stage() {
  if (!file.value || !maintained.value) return notifyWarning('请选择工作簿并填写官方维护日期')
  const form = new FormData()
  form.append('file', file.value)
  form.append('maintained', maintained.value)
  busy.value = true
  try {
    const result = await stageInsurance(form)
    notifySuccess(result.existing ? '同一文件已存在，已打开原批次' : '已暂存，请核对差异')
    await refresh(result.id)
  } catch (e) { fail(e) } finally { busy.value = false }
}

async function activate() {
  if (!canSwitch.value || !current.value || !review.value.trim()) return
  const action = rollback.value ? '回滚至' : '发布'
  if (!window.confirm('确认' + action + '批次 #' + current.value.id + '？新选择将使用该批次，历史快照保持不变。')) return
  busy.value = true
  try {
    await activateInsurance(current.value.id, active.value, rollback.value, review.value)
    notifySuccess('已切换当前医保分类批次')
    await refresh()
  } catch (e) { fail(e) } finally { busy.value = false }
}
</script>

<template>
  <SpdButton label="医保耗材分类字典" tone="neutral" @click="open=true; showBatch()" />
  <BaseModal :open="open" title="医保耗材分类字典" width="min(1240px, 95vw)" hide-footer :close-on-overlay="false" @close="open=false">
    <div class="dict-bar dict-tabs">
      <SpdButton label="字典批次" :tone="syncOpen ? 'neutral' : 'primary'" @click="showBatch(selected)" />
      <SpdButton label="定时同步设置与日志" :tone="syncOpen ? 'primary' : 'neutral'" @click="syncOpen=true" />
    </div>
    <InsuranceSyncPanel v-if="syncOpen && open" @show-batch="showBatch" />
    <div v-else class="insurance-admin">
      <strong>{{ active ? '生效批次 #' + active : '暂无生效批次' }}</strong>
      <span>首次发布须核实完整目录，后续仅使用签核的全量或连续增量。未覆盖的条目沿用上批状态。</span>
      <form class="dict-bar" @submit.prevent="stage">
        <input type="file" aria-label="字典工作簿" accept=".xlsx" @change="file=($event.target as HTMLInputElement).files?.[0]" />
        <label>官方维护日期 <input class="md-input" v-model="maintained" type="date" /></label>
        <SpdButton type="submit" label="暂存并预览" tone="primary" :disabled="busy" />
      </form>
      <details>
        <summary>导入格式与停用规则</summary>
        仅读取首张表，按以下顺序填写列名，编码使用文本并保留前导零。可追加“状态”列填写“启用”或“停用”，缺列默认启用。
        <p>15位医用耗材分类代码、三级分类代码、一级医保分类、二级医保分类、三级医保分类、医保通用名代码、医保通用名、材质代码、耗材材质、规格代码、规格特征参数</p>
      </details>
      <p v-if="error" role="alert">{{ error }}</p>
      <div v-if="batches.length" class="dict-bar">
        <select class="md-select" v-model="selected" aria-label="选择批次" :disabled="busy" @change="changeBatch">
          <option v-for="b in batches" :key="b.id" :value="b.id">
            #{{ b.id }} · {{ b.maintained }} · {{ b.source }} · {{ b.id === active ? '生效' : b.referenceOnly ? '仅参考' : b.publishedAt ? '历史' : '暂存' }}
          </option>
        </select>
        <select class="md-select" v-model="kind" aria-label="差异类型" @change="preview()">
          <option value="">全部差异类型</option>
          <option v-for="k in ['新增','内容变更','冲突','明确停用','本批未覆盖','未变']" :key="k">{{ k }}</option>
        </select>
        <input class="md-input" v-model="keyword" placeholder="分类代码、名称、材质" aria-label="查询字典" @keyup.enter="preview()" />
        <SpdButton label="查询" tone="neutral" @click="preview()" />
      </div>
      <template v-if="current && data">
        <div>基准批次 {{ current.baseId || '无' }} · {{ current.importer }} 于 {{ current.importedAt }} 导入
          <span v-if="current.publisher"> · {{ current.publisher }} 于 {{ current.publishedAt }} 发布</span>
          <details><summary>文件 SHA-256</summary>{{ current.fileHash }}</details>
        </div>
        <div class="dict-bar">
          <span v-for="s in data.summary" :key="s.kind">{{ s.kind }} {{ s.amount }}</span>
          <span>重复 {{ current.duplicates }} · 冲突 {{ current.conflicts }}</span>
          <strong v-if="current.referenceOnly || current.conflicts">参考或冲突批次不可发布</strong>
          <strong v-else-if="!canSwitch && current.id !== active">基准已变更，请重新暂存</strong>
        </div>
        <div v-if="trialAllowed && !current.conflicts">
          <SpdButton :label="trialOpen ? '收起试选' : '测试本批次联动'" tone="neutral" @click="trialOpen=!trialOpen" />
          <span v-if="trialOpen"> 仅试选，不写入商品或切换生效批次</span>
          <InsuranceClassification v-if="trialOpen" :key="current.id" v-model="trialValues" :trial="current.id" />
        </div>
        <div class="dict-scroll">
          <table>
            <thead><tr><th>差异</th><th>状态</th><th v-for="f in insuranceFields" :key="f.key">{{ f.label }}</th></tr></thead>
            <tbody>
              <tr v-for="row in data.rows" :key="row.insuranceClassCode">
                <td>{{ row.change_kind }}</td><td>{{ row.enabled ? '启用' : '停用' }}</td>
                <td v-for="f in insuranceFields" :key="f.key">
                  <del v-if="before.has(row.insuranceClassCode) && before.get(row.insuranceClassCode)?.[f.key] !== row[f.key]">{{ before.get(row.insuranceClassCode)?.[f.key] }}</del>
                  {{ row[f.key] }}
                </td>
              </tr>
              <tr v-if="!data.total"><td colspan="13">无匹配记录</td></tr>
            </tbody>
          </table>
        </div>
        <div class="dict-bar">
          <SpdButton tone="neutral" label="上一页" :disabled="page===1" @click="preview(page-1)" />
          {{ page }} / {{ Math.max(1,Math.ceil(data.total/30)) }} · {{ data.total }} 条
          <SpdButton tone="neutral" label="下一页" :disabled="page*30>=data.total" @click="preview(page+1)" />
          <template v-if="canSwitch">
            <input class="md-input" v-model.trim="review" maxlength="200" :placeholder="rollback ? '回滚原因' : '来源与覆盖范围签核依据'" aria-label="复核依据" />
            <SpdButton tone="primary" :label="rollback ? '回滚至该批次' : '复核发布'" :disabled="busy || !review" @click="activate" />
          </template>
        </div>
      </template>
    </div>
  </BaseModal>
</template>

<style scoped>
.dict-tabs { margin-bottom:12px; }
.insurance-admin { display:grid; gap:10px; grid-template-columns:minmax(0,1fr); max-height:72vh; overflow:auto; }
.dict-bar { display:flex; gap:10px; align-items:center; flex-wrap:wrap; }
.dict-bar input,.dict-bar select { min-width:0; max-width:100%; }
.dict-bar input[type=file] { font:inherit; color:var(--spd-p-text-secondary); }
.dict-scroll { overflow:auto; max-height:34vh; min-height:100px; }
.dict-scroll table { width:100%; font-size:var(--spd-font-size-base); background:var(--spd-p-bg); border-collapse:separate; border-spacing:0; white-space:nowrap; }
.dict-scroll th { position:sticky; top:0; background:var(--spd-p-bg-muted); color:var(--spd-p-text-strong); font-weight:600; }
.dict-scroll th,.dict-scroll td { padding:7px 10px; text-align:left; border-bottom:1px solid var(--spd-p-border); }
.dict-scroll tbody tr:hover { background:var(--spd-p-primary-bg); }
del,[role=alert] { color:var(--el-color-danger); }
del { display:block; }
summary { cursor:pointer; color:var(--spd-p-primary); }
</style>
