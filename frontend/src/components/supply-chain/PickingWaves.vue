<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { allocatePicking, bindTask, changeWave, getWaves, type PickingWaves, type WaveLine } from '../../api/pickingWaves'

const emit = defineEmits<{ pick: [itemId: number] }>()
const queue = ref<PickingWaves>({ tasks: [], sources: [], lines: [] })
const mode = ref('lines')
const filter = ref('')
const search = ref('')
const selected = ref<WaveLine[]>([])
const sources = ref<Record<string, number>>({})
const busy = ref(false)
const table = ref<{ clearSelection(): void }>()
const mine = (row: WaveLine) => Number(row.mine) === 1
const matches = (...values: unknown[]) => values.join(' ').toLowerCase().includes(search.value.trim().toLowerCase())
const tasks = computed(() => queue.value.tasks.filter(t => matches(t.taskNo, t.deptName, t.productCode, t.productName, t.warehouseName)))
const lines = computed(() => queue.value.lines.filter(row =>
  matches(row.taskNo, row.deptName, row.requisitionNo, row.waveNo, row.productCode, row.productName, row.sourceWarehouseName, row.claimant)
  && (!filter.value || (filter.value === 'free' ? !row.waveNo : filter.value === 'open' ? row.waveNo && !row.claimant : mine(row)))))
const summaries = computed(() => {
  const groups = new Map<string, { warehouse: string; code: string; name: string; qty: number; lines: WaveLine[] }>()
  for (const row of lines.value) {
    const key = JSON.stringify([row.sourceWarehouseId, row.productCode, row.itemType, row.templateId, row.templateVersion, row.packageQuantity, row.packageUnit])
    const group = groups.get(key) ?? { warehouse: row.sourceWarehouseName, code: row.productCode, name: row.productName, qty: 0, lines: [] as WaveLine[] }
    group.qty += Number(row.remainingQty)
    group.lines.push(row)
    groups.set(key, group)
  }
  return Array.from(groups.values())
})
const candidates = (list: WaveLine[]) => list.filter(row => !row.waveNo || mine(row))
const scanOpen = ref(false)
const scanLines = ref<WaveLine[]>([])
const scanned = ref('')
const scanQty = ref(1)
const scanCodes = computed(() => scanned.value.split(/\r?\n/).map(c => c.trim()).filter(Boolean))
const loose = computed(() => scanLines.value[0]?.itemType === 'loose')
const scanTotal = computed(() => loose.value ? scanQty.value :
  scanCodes.value.length * Number(scanLines.value[0]?.packageQuantity || 1))
const capacity = computed(() => scanLines.value.reduce((sum, row) => sum + Number(row.remainingQty), 0))
const preview = computed(() => {
  let left = scanTotal.value || 0
  return scanLines.value.map(row => {
    const quantity = Math.min(left, Number(row.remainingQty))
    left -= quantity
    return { ...row, quantity }
  })
})
function startScan(list: WaveLine[]) {
  scanLines.value = candidates(list)
  if (!scanLines.value.length || scanLines.value.length > 100) return ElMessage.warning('请筛选至1至100条可拣明细')
  scanned.value = ''
  scanQty.value = 1
  scanOpen.value = true
}
async function submitScan() {
  if (busy.value || !scanCodes.value.length || !scanTotal.value || scanTotal.value > capacity.value) return
  busy.value = true
  try {
    const result = await allocatePicking(scanLines.value, scanCodes.value, loose.value ? scanQty.value : undefined)
    scanOpen.value = false
    ElMessage.success('已拣配 ' + result.quantity + ' 件，生成 ' + result.allocations.length + ' 张配送单')
    clearSelection()
    queue.value = await getWaves()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '请刷新并核对配送单')
  } finally { busy.value = false }
}
const eligible = (action: 'create' | 'claim' | 'release') => selected.value.length > 0 && selected.value.every(row =>
  action === 'create' ? !row.waveNo : action === 'claim' ? row.waveNo && !row.claimant : row.waveNo && mine(row))
function clearSelection() {
  selected.value = []
  table.value?.clearSelection()
}
watch([search, mode, filter], clearSelection)
async function run(request: () => Promise<PickingWaves>, success?: string) {
  if (busy.value) return
  busy.value = true
  try {
    queue.value = await request()
    clearSelection()
    if (success) ElMessage.success(success)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '队列更新失败，请刷新后重试')
  } finally { busy.value = false }
}
function load() { return run(getWaves) }
async function bind(taskNo: string) {
  const sourceId = sources.value[taskNo]
  const source = queue.value.sources.find(s => s.id === sourceId)
  if (!source) return
  try { await ElMessageBox.confirm('将补货任务 ' + taskNo + ' 分配至 ' + source.name + ' 并生成待拣明细？', '确认分配') }
  catch { return }
  await run(() => bindTask(taskNo, sourceId), '已生成待拣明细')
}
function update(action: 'create' | 'claim' | 'release') {
  if (!eligible(action)) return
  const ids = selected.value.map(row => row.itemId)
  return run(() => changeWave(action, ids), { create: '已创建波次', claim: '已认领', release: '已释放认领' }[action])
}
onMounted(load)
defineExpose({ load })
</script>
<template>
  <section v-loading="busy" class="wave-panel" role="tabpanel" id="delivery-panel-waves" aria-labelledby="delivery-tab-waves">
    <el-space wrap>
      <el-radio-group v-model="mode">
        <el-radio-button value="lines">待拣明细</el-radio-button>
        <el-radio-button value="summary">按仓库和耗材汇总</el-radio-button>
        <el-radio-button value="tasks">独立补货（{{ queue.tasks.length }}）</el-radio-button>
      </el-radio-group>
      <el-input v-model="search" clearable placeholder="单号、库房、科室或耗材" style="width:240px" />
      <el-select v-if="mode !== 'tasks'" v-model="filter" clearable placeholder="全部分工" style="width:140px">
        <el-option label="未组波" value="free" /><el-option label="待认领" value="open" /><el-option label="我已认领" value="mine" />
      </el-select>
      <el-button @click="load">刷新</el-button>
    </el-space>
    <el-table v-if="mode === 'tasks'" :data="tasks" border stripe max-height="480" row-key="taskNo" empty-text="暂无匹配的独立补货任务">
      <el-table-column prop="taskNo" label="补货任务号" min-width="175" />
      <el-table-column prop="deptName" label="科室" min-width="110" />
      <el-table-column prop="warehouseName" label="收货库" min-width="120" />
      <el-table-column prop="productCode" label="耗材编码" min-width="130" />
      <el-table-column prop="productName" label="耗材名称" min-width="145" />
      <el-table-column prop="remainingQty" label="待补量" width="100" />
      <el-table-column label="供货库" width="210">
        <template #default="{ row }"><el-select v-model="sources[row.taskNo]" filterable placeholder="选择供货库">
          <el-option v-for="s in queue.sources" :key="s.id" :value="s.id" :label="s.name" />
        </el-select></template>
      </el-table-column>
      <el-table-column label="操作" width="120"><template #default="{ row }">
        <el-button link type="primary" :disabled="!sources[row.taskNo]" @click="bind(row.taskNo)">转入待拣</el-button>
      </template></el-table-column>
    </el-table>
    <el-table v-else-if="mode === 'summary'" :data="summaries" border stripe max-height="480">
      <el-table-column type="expand"><template #default="{ row }">
        <el-table :data="row.lines" size="small">
          <el-table-column prop="requisitionNo" label="申领单号" /><el-table-column prop="taskNo" label="补货任务号" />
          <el-table-column prop="waveNo" label="波次" /><el-table-column prop="deptName" label="科室" />
          <el-table-column prop="claimant" label="认领人" /><el-table-column prop="remainingQty" label="待拣量" />
        </el-table>
      </template></el-table-column>
      <el-table-column prop="warehouse" label="供货库" /><el-table-column prop="code" label="耗材编码" />
      <el-table-column label="拣货方式" min-width="160"><template #default="{ row }">
        {{ row.lines[0].itemType === 'unique_code' ? '唯一码' : row.lines[0].itemType === 'quota_package'
            ? '定数包 · ' + row.lines[0].packageQuantity + ' 件/包 · V' + row.lines[0].templateVersion : '散货' }}
      </template></el-table-column>
      <el-table-column prop="name" label="耗材名称" /><el-table-column prop="lines.length" label="明细数" />
      <el-table-column prop="qty" label="合计待拣量" />
      <el-table-column label="操作" width="110" fixed="right"><template #default="{ row }">
        <el-button link type="primary" :disabled="!candidates(row.lines).length || busy" @click="startScan(row.lines)">扫码分摊</el-button>
      </template></el-table-column>
    </el-table>
    <template v-else>
      <el-space wrap>
        <el-button type="primary" :disabled="!eligible('create')" @click="update('create')">创建波次</el-button>
        <el-button :disabled="!eligible('claim')" @click="update('claim')">认领明细</el-button>
        <el-button :disabled="!eligible('release')" @click="update('release')">释放认领</el-button>
        <el-text>已选 {{ selected.length }} 行。未组波可按单拣配，组波后请先认领。认领不占用库存。</el-text>
      </el-space>
      <el-table ref="table" :data="lines" border stripe max-height="460" row-key="itemId" @selection-change="(rows: WaveLine[]) => selected = rows">
        <el-table-column type="selection" width="46" :selectable="(row: WaveLine) => !row.claimant || mine(row)" />
        <el-table-column prop="waveNo" label="波次号" min-width="160" />
        <el-table-column prop="claimant" label="认领人" min-width="105" />
        <el-table-column prop="requisitionNo" label="申领单号" min-width="170" />
        <el-table-column label="来源" min-width="160"><template #default="{ row }">{{ row.taskNo || '科室申领' }}</template></el-table-column>
        <el-table-column prop="sourceWarehouseName" label="供货库" min-width="130" />
        <el-table-column prop="deptName" label="科室" min-width="120" />
        <el-table-column prop="productCode" label="耗材编码" min-width="125" />
        <el-table-column prop="productName" label="耗材名称" min-width="150" />
        <el-table-column prop="remainingQty" label="待拣量" width="90" />
        <el-table-column label="操作" fixed="right" width="105"><template #default="{ row }">
          <el-button link type="primary" :disabled="!!row.waveNo && !mine(row)" @click="emit('pick',row.itemId)">去拣配</el-button>
        </template></el-table-column>
      </el-table>
    </template>
    <el-dialog v-model="scanOpen" title="汇总拣货扫码分摊" append-to-body width="min(800px, 95vw)"
      :close-on-click-modal="false" :show-close="!busy" :close-on-press-escape="!busy">
      <template v-if="scanLines.length">
        <p>{{ scanLines[0].sourceWarehouseName }} · {{ scanLines[0].productName }}（{{ scanLines[0].productCode }}）</p>
        <p>按审批先后分摊到当前筛选范围内未组波或本人认领的明细，其他明细不参与。</p>
        <el-form label-width="100px" :disabled="busy" @submit.prevent>
          <el-form-item v-if="loose" label="耗材编码"><el-input v-model="scanned" placeholder="请扫描耗材编码" /></el-form-item>
          <el-form-item v-if="loose" label="拣货数量">
            <el-input-number v-model="scanQty" :min="1" :max="capacity" step-strictly />
          </el-form-item>
          <el-form-item v-else :label="scanLines[0].itemType === 'quota_package' ? '定数包码' : '唯一码 / UDI'">
            <el-input v-model="scanned" type="textarea" :rows="3" placeholder="每行一个实物码，按扫码顺序分配" />
          </el-form-item>
        </el-form>
        <el-table :data="preview" border max-height="260">
          <el-table-column prop="requisitionNo" label="申领单号" min-width="150" />
          <el-table-column prop="taskNo" label="补货任务" min-width="120" />
          <el-table-column prop="deptName" label="科室" min-width="120" />
          <el-table-column prop="remainingQty" label="待拣量" width="90" />
          <el-table-column prop="quantity" label="本次分摊" width="95" />
        </el-table>
      </template>
      <template #footer>
        <el-text :type="scanTotal > capacity ? 'danger' : 'info'">本次 {{ scanTotal || 0 }} 件 / 可拣 {{ capacity }} 件　</el-text>
        <el-button :disabled="busy" @click="scanOpen = false">取消</el-button>
        <el-button type="primary" :loading="busy" :disabled="!scanCodes.length || !scanTotal || scanTotal > capacity" @click="submitScan">确认分摊并拣货</el-button>
      </template>
    </el-dialog>
  </section>
</template>
<style scoped>
.wave-panel { display: grid; grid-template-columns: minmax(0,1fr); gap: 12px; min-width: 0; }
</style>
