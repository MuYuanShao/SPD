<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { bindTask, changeWave, getWaves, type PickingWaves, type WaveLine } from '../../api/pickingWaves'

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
    const key = JSON.stringify([row.sourceWarehouseId, row.productCode, row.itemType, row.templateId, row.templateVersion, row.packageQuantity])
    const group = groups.get(key) ?? { warehouse: row.sourceWarehouseName, code: row.productCode, name: row.productName, qty: 0, lines: [] as WaveLine[] }
    group.qty += Number(row.remainingQty)
    group.lines.push(row)
    groups.set(key, group)
  }
  return Array.from(groups.values())
})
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
  </section>
</template>
<style scoped>
.wave-panel { display: grid; grid-template-columns: minmax(0,1fr); gap: 12px; min-width: 0; }
</style>
