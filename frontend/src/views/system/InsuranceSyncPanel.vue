<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { getInsuranceSync, runInsuranceSync, saveInsuranceSync, type SyncSettings } from '../../api/insuranceDictionary'
import { useAuthStore } from '../../stores/auth'

defineEmits<{ 'show-batch': [id: number] }>()
const auth = useAuthStore()
const writable = computed(() => auth.canWrite('field-option-management'))
const settings = ref<SyncSettings>()
const snapshot = ref('')
const dirty = computed(() => JSON.stringify(settings.value) !== snapshot.value)
const history = ref<Awaited<ReturnType<typeof getInsuranceSync>>>()
const busy = ref(false)
const page = ref(1)
const message = ref('')
const error = ref('')

async function perform(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = message.value = ''
  try { await action() }
  catch (e) { error.value = e instanceof Error ? e.message : '同步操作失败' }
  finally { busy.value = false }
}

async function load(next = 1, reset = false) {
  const result = await getInsuranceSync(next)
  history.value = result
  page.value = next
  if (reset || !settings.value) {
    const c = result.config
    settings.value = { enabled: !!c.enabled, folder: c.folder, frequency: c.frequency, runTime: c.runTime, notifyAdmin: !!c.notifyAdmin }
    snapshot.value = JSON.stringify(settings.value)
  }
}
onMounted(() => perform(() => load()))

function save() {
  return perform(async () => {
    if (!settings.value) return
    await saveInsuranceSync(settings.value)
    await load(1,true)
    message.value = settings.value.enabled ? '自动同步已开启' : '设置已保存，自动同步已关闭'
  })
}

function run() {
  return perform(async () => {
    const result = await runInsuranceSync()
    message.value = result.outcome + ' · ' + result.detail
    await load()
  })
}
</script>

<template>
  <div class="sync-panel">
    <form v-if="settings && history" @submit.prevent="save">
      <fieldset :disabled="busy || !writable">
        <label><input v-model="settings.enabled" type="checkbox" /> 启用自动同步</label>
        <label>同步周期
          <select class="md-select" v-model="settings.frequency" aria-label="同步周期">
            <option value="daily">每天</option>
            <option value="weekly">每周一</option>
            <option value="monthly">每月1日</option>
          </select>
        </label>
        <label>执行时间（北京时间） <input class="md-input" v-model="settings.runTime" type="time" required /></label>
        <label><input v-model="settings.notifyAdmin" type="checkbox" /> 通知管理员复核及处理异常</label>
        <label class="directory">服务器目录 <code>{{ history.root }}</code>
          <input class="md-input" v-model.trim="settings.folder" aria-label="子目录" placeholder="子目录（可选）" maxlength="160" />
        </label>
      </fieldset>
      <p>读取最新维护日期的 .xlsx 文件，例如 2026-01-15_医保分类.xlsx。同日只保留一个文件，增量请按顺序逐批放入并复核。</p>
      <p>只暂存，不自动发布。到达执行时间后当日补跑一次，关闭定时任务仍可立即同步。</p>
      <div v-if="writable" class="actions">
        <SpdButton label="保存设置" tone="primary" type="submit" :disabled="busy || !dirty" />
        <SpdButton label="立即同步" tone="neutral" type="button" :disabled="busy || dirty" @click="run" />
        <span v-if="dirty">请先保存设置</span>
      </div>
    </form>
    <div role="status">{{ busy ? '处理中…' : message }}</div>
    <div v-if="error" role="alert">{{ error }}</div>
    <div class="actions">
      <strong>同步日志</strong>
      <SpdButton label="刷新日志" tone="neutral" :disabled="busy" @click="perform(() => load())" />
      <template v-if="history && history.total > 10">
        <SpdButton label="上一页" tone="neutral" :disabled="busy || page===1" @click="perform(() => load(page-1))" />
        {{ page }} / {{ Math.ceil(history.total/10) }}
        <SpdButton label="下一页" tone="neutral" :disabled="busy || page*10>=history.total" @click="perform(() => load(page+1))" />
      </template>
    </div>
    <div v-if="history" class="sync-log">
      <table>
        <thead><tr><th>执行时间</th><th>触发方式</th><th>操作人</th><th>文件名</th><th>结果</th><th>说明</th><th>批次</th></tr></thead>
        <tbody>
          <tr v-for="row in history.rows" :key="row.id">
            <td>{{ row.executedAt }}</td><td>{{ row.triggerType }}</td><td>{{ row.operatorName }}</td>
            <td>{{ row.fileName || '—' }}</td><td>{{ row.outcome }}</td><td>{{ row.detail }}</td>
            <td><button class="ulc-action" v-if="row.batchId" type="button" @click="$emit('show-batch',row.batchId)">#{{ row.batchId }}</button></td>
          </tr>
          <tr v-if="!history.total"><td colspan="7">暂无同步记录</td></tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.sync-panel { max-height:68vh; overflow:auto; }
fieldset,.actions,.directory { display:flex; align-items:center; gap:12px; flex-wrap:wrap; }
fieldset { border:none; padding:8px 0; margin:0; }
.directory { width:100%; }
label { display:inline-flex; align-items:center; gap:6px; flex-wrap:wrap; min-width:0; }
input[type=checkbox] { accent-color:var(--spd-p-primary); }
.directory code { overflow-wrap:anywhere; }
p { margin:6px 0; color:var(--spd-p-text-secondary); }
.actions { margin:10px 0; }
[role=alert] { color:var(--el-color-danger); }
.sync-log { overflow:auto; }
th { background:var(--spd-p-bg-muted); color:var(--spd-p-text-strong); font-weight:600; }
tbody tr:hover { background:var(--spd-p-primary-bg); }
table { font-size:var(--spd-font-size-base); background:var(--spd-p-bg); width:100%; border-collapse:collapse; }
th,td { text-align:left; padding:7px; white-space:nowrap; border-bottom:1px solid var(--spd-p-border); }
td:nth-child(4),td:nth-child(6) { max-width:300px; overflow-wrap:anywhere; white-space:normal; }
button { cursor:pointer; color:var(--spd-p-primary); border:0; background:transparent; }
</style>
