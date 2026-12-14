<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  authorizeSupply, revokeSupply, supplyGrants, supplyOptions,
  type SupplyGrant, type SupplyOptions, type SupplyScope
} from '../../api/campusSupply'

const open = ref(false)
const editing = ref(false)
const busy = ref(false)
const page = ref(1)
const size = 10
const total = ref(0)
const rows = ref<SupplyGrant[]>([])
const options = ref<SupplyOptions>({ sources: [], campuses: [], departments: [], warehouses: [] })
const scopes = { warehouse: '指定库房', department: '整个科室', campus: '整个院区' }
function emptyForm() {
  return { source: 0, campus: 0, scope: 'warehouse' as SupplyScope, dept: 0, warehouse: 0,
    from: '', until: '', approval: '' }
}
const form = ref(emptyForm())
const source = computed(() => options.value.sources.find(s => s.id === form.value.source))
const campuses = computed(() => options.value.campuses.filter(c => c.id !== source.value?.campusId))
const departments = computed(() => options.value.departments.filter(d => d.campusId === form.value.campus))
const warehouses = computed(() => options.value.warehouses.filter(w => w.deptId === form.value.dept))
const ready = computed(() => source.value && form.value.campus && form.value.from && form.value.until &&
  form.value.approval.trim() && (form.value.scope === 'campus' || form.value.dept) &&
  (form.value.scope !== 'warehouse' || form.value.warehouse))

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  try { await action() }
  catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(e instanceof Error ? e.message : '供货授权操作失败')
  } finally { busy.value = false }
}

async function load(n: number) {
  const data = await supplyGrants(n, size)
  rows.value = data.rows
  total.value = data.total
  page.value = n
}

function show() {
  editing.value = false
  open.value = true
  rows.value = []
  total.value = 0
  run(() => load(1))
}

function startGrant() {
  run(async () => {
    options.value = await supplyOptions()
    form.value = emptyForm()
    editing.value = true
  })
}

function submit() {
  const f = form.value
  const src = source.value
  if (!src || !ready.value) return
  if (f.until < f.from) return ElMessage.warning('结束日期不得早于开始日期')
  const target = [campuses.value.find(c => c.id === f.campus)?.name,
    departments.value.find(d => d.id === f.dept)?.name, warehouses.value.find(w => w.id === f.warehouse)?.name]
    .filter(Boolean).join(' / ')
  run(async () => {
    await ElMessageBox.confirm(
      `允许【${src.campus} / ${src.name}】向【${target}】供货，范围为${scopes[f.scope]}，有效期从 ${f.from} 至 ${f.until}。确认授权？`,
      '确认跨院区供货', { confirmButtonText: '确认授权', cancelButtonText: '取消' })
    await authorizeSupply({ sourceWarehouseId: src.id, sourceCampusId: src.campusId,
      targetCampusId: f.campus, scope: f.scope, targetDeptId: f.dept || null,
      targetWarehouseId: f.warehouse || null, validFrom: f.from, validUntil: f.until,
      approvalRef: f.approval.trim() })
    ElMessage.success('已新增供货授权')
    editing.value = false
    await load(1)
  })
}

function revoke(row: SupplyGrant) {
  run(async () => {
    await ElMessageBox.confirm(
      `撤销【${row.sourceName} → ${row.targetCampus} ${row.department || ''} ${row.warehouse || ''}】后，依赖该授权的未完成申领、拣配和签收将被拦截。历史记录保留。`,
      '撤销供货授权', { type: 'warning', confirmButtonText: '确认撤销', cancelButtonText: '取消' })
    await revokeSupply(row.id)
    ElMessage.success('已撤销供货授权')
    await load(page.value)
  })
}
</script>

<template>
  <SpdButton label="跨院区供货授权" tone="neutral" @click="show" />
  <el-dialog v-model="open" append-to-body align-center class="campus-supply-dialog"
    :title="editing ? '新增跨院区供货授权' : '跨院区供货授权'" :close-on-click-modal="false"
    :close-on-press-escape="!busy" :show-close="!busy" width="min(1160px, 96vw)">
    <div v-if="!editing" class="supply-head">
      <span>默认仅限同院区供货。授权仅用于申领配送，出库和签收按各自库房独立记账。</span>
      <SpdButton label="新增授权" tone="primary" :disabled="busy" @click="startGrant" />
    </div>
    <el-table v-if="!editing" :data="rows" v-loading="busy" border max-height="52vh"
      empty-text="暂无跨院区供货授权" row-key="id">
      <el-table-column label="供货院区 / 库房" min-width="165">
        <template #default="{ row }">{{ row.sourceCampus }}<br>{{ row.sourceName }} · {{ row.sourceCode }}</template>
      </el-table-column>
      <el-table-column label="收货范围" min-width="180">
        <template #default="{ row }">{{ row.targetCampus }} · {{ scopes[row.scope as SupplyScope] }}<br>
          {{ [row.department, row.warehouse].filter(Boolean).join(' / ') }}</template>
      </el-table-column>
      <el-table-column label="有效期（含首尾日）" min-width="188">
        <template #default="{ row }">{{ row.validFrom }} 至 {{ row.validUntil }}</template>
      </el-table-column>
      <el-table-column prop="approvalRef" label="审批依据" min-width="145" show-overflow-tooltip />
      <el-table-column prop="state" label="状态" width="100" />
      <el-table-column label="操作" width="84" fixed="right">
        <template #default="{ row }">
          <SpdButton v-if="!['已到期','已撤销'].includes(row.state)" variant="text" tone="danger"
            label="撤销" :disabled="busy" @click="revoke(row)" />
        </template>
      </el-table-column>
    </el-table>
    <div v-else class="supply-form">
      <label>供货一级库 / 中心库
        <select v-model="form.source" @change="form.campus = form.dept = form.warehouse = 0">
          <option disabled :value="0">请选择供货库房</option>
          <option v-for="s in options.sources" :key="s.id" :value="s.id">{{ s.campus }} / {{ s.name }} · {{ s.code }}</option>
        </select>
      </label>
      <label>收货院区
        <select v-model="form.campus" :disabled="!source" @change="form.dept = form.warehouse = 0">
          <option disabled :value="0">请选择其他院区</option>
          <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
      </label>
      <label>授权范围
        <select v-model="form.scope" @change="form.dept = form.warehouse = 0">
          <option v-for="(name, key) in scopes" :key="key" :value="key">{{ name }}</option>
        </select>
      </label>
      <label>收货科室
        <select v-model="form.dept" :disabled="!form.campus || form.scope === 'campus'" @change="form.warehouse = 0">
          <option disabled :value="0">{{ form.scope === 'campus' ? '全部科室' : '请选择收货科室' }}</option>
          <option v-for="d in departments" :key="d.id" :value="d.id">{{ d.name }} · {{ d.code }}</option>
        </select>
      </label>
      <label>收货库房
        <select v-model="form.warehouse" :disabled="!form.dept || form.scope !== 'warehouse'">
          <option disabled :value="0">{{ form.scope !== 'warehouse' ? '全部收货库房' : '请选择收货库房' }}</option>
          <option v-for="w in warehouses" :key="w.id" :value="w.id">{{ w.name }} · {{ w.code }}</option>
        </select>
      </label>
      <label>审批依据<input v-model.trim="form.approval" maxlength="200" placeholder="填写批准文件编号或审批单号"></label>
      <label>开始日期<input v-model="form.from" type="date"></label>
      <label>结束日期（含当日）<input v-model="form.until" type="date" :min="form.from"></label>
      <p>按科室或院区授权时，范围内后续新增的合规收货库也可申领。到期后未完成业务须重新取得授权。</p>
    </div>
    <template #footer>
      <div class="supply-foot">
        <el-pagination v-if="!editing" :current-page="page" :page-size="size" :total="total"
          layout="total, prev, pager, next" :disabled="busy" @current-change="(n: number) => run(() => load(n))" />
        <SpdButton :label="editing ? '取消' : '关闭'" tone="neutral" :disabled="busy"
          @click="editing ? editing = false : open = false" />
        <SpdButton v-if="editing" label="提交授权" tone="primary" :disabled="busy || !ready" @click="submit" />
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.supply-head,.supply-foot { display:flex; align-items:center; gap:12px; flex-wrap:wrap; }
.supply-head { justify-content:space-between; margin-bottom:12px; }
.supply-foot { justify-content:flex-end; }
.supply-foot .el-pagination { margin-right:auto; }
.supply-form { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr)); gap:16px; max-height:60vh; overflow:auto; }
.supply-form label { display:grid; gap:6px; min-width:0; }
.supply-form input,.supply-form select { width:100%; min-width:0; height:36px; padding:0 9px; border:1px solid var(--el-border-color); border-radius:4px; color:var(--el-text-color-primary); background:var(--el-fill-color-blank); font:inherit; }
.supply-form select:disabled { color:var(--el-text-color-secondary); background:var(--el-fill-color-light); }
.supply-form p { grid-column:1/-1; color:var(--el-text-color-regular); margin:0; }
</style>
