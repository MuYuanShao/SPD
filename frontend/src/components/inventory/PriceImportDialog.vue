<script setup lang="ts">
import { ref } from 'vue'
import { importPriceDrafts, previewPriceDrafts, type PricePreviewLine } from '../../api/inventory'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'
import { useNotify } from '../../composables/useNotify'

const emit = defineEmits<{ saved: [] }>()
const notify = useNotify()
const open = ref(false)
const busy = ref(false)
const source = ref('')
const error = ref('')
const rows = ref<PricePreviewLine[]>([])

function millionths(value: string) {
  const [whole, fraction = ''] = String(value).split('.')
  return BigInt(whole + fraction.padEnd(6, '0'))
}

function displayPrice(value: bigint) {
  const digits = (value < 0n ? -value : value).toString().padStart(7, '0')
  return (value < 0n ? '-' : '') + digits.slice(0, -6) + '.' + digits.slice(-6)
}

function reset() {
  rows.value = []
  error.value = ''
}

async function readFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  reset()
  source.value = ''
  if (file.size > 256 * 1024) {
    error.value = '文件不能超过 256 KB'
    return
  }
  busy.value = true
  try {
    source.value = new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer())
  } catch {
    error.value = '请使用 UTF-8 编码的文本文件'
  } finally { busy.value = false }
}

async function preview() {
  if (busy.value) return
  reset()
  busy.value = true
  try {
    const lines = source.value.split(/\r?\n/).filter(line => line.trim())
    if (!lines.length || lines.length > 100) throw new Error('请填写 1 至 100 行数据')
    const items = lines.map((line, i) => {
      const fields = line.split(line.includes('\t') ? '\t' : ',').map(field => field.trim())
      const [systemBatchNo, newUnitPrice, reason = ''] = fields
      if (!systemBatchNo || fields.length > 3 || !/^\d{1,14}(\.\d{1,6})?$/.test(newUnitPrice) || Number(newUnitPrice) <= 0)
        throw new Error('第 ' + (i + 1) + ' 行格式无效，请核对批次和正数单价，最多六位小数')
      return { systemBatchNo, newUnitPrice, reason }
    })
    const previewRows = await previewPriceDrafts(items)
    rows.value = previewRows.map((row, index) => ({ ...row, newUnitPrice: items[index].newUnitPrice }))
  } catch (e) { error.value = e instanceof Error ? e.message : '调价预览失败' }
  finally { busy.value = false }
}

async function save() {
  if (busy.value || !rows.value.length) return
  busy.value = true
  try {
    const created = await importPriceDrafts(rows.value)
    notify.success('已创建 ' + created.length + ' 张调价草稿，请逐单审批')
    open.value = false
    source.value = ''
    emit('saved')
  } catch (e) { error.value = e instanceof Error ? e.message : '请重新核对调价单' }
  finally { rows.value = []; busy.value = false }
}
</script>

<template>
  <SpdButton label="批量导入" tone="neutral" @click="reset(); open = true" />
  <BaseModal :open="open" title="批量调价预览" width="840px" @close="!busy && (open = false)">
    <template #body>
      <p>每行填写系统批次、新单价、调价原因（可选）。不含表头，以制表符或英文逗号分隔。最多 100 行。</p>
      <input type="file" accept=".csv,.txt,.tsv" aria-label="导入调价文件" :disabled="busy" @change="readFile" />
      <textarea v-model="source" aria-label="批量调价明细" rows="5" placeholder="PC001,12.000001,合同调价" :disabled="busy" @input="reset" />
      <p v-if="error" role="alert">{{ error }}</p>
      <template v-if="rows.length">
        <p>每批生成一张草稿，审批后生效。库存数量含锁定、隔离和在途，实际影响以审批时为准。</p>
        <table>
          <thead><tr><th>系统批次</th><th>原价</th><th>新价</th><th>单价差额</th><th>库存数量</th><th>原因</th></tr></thead>
          <tbody><tr v-for="r in rows" :key="r.systemBatchNo">
            <td>{{ r.systemBatchNo }}</td><td>{{ displayPrice(millionths(r.oldUnitPrice)) }}</td>
            <td>{{ displayPrice(millionths(r.newUnitPrice)) }}</td><td>{{ displayPrice(millionths(r.newUnitPrice) - millionths(r.oldUnitPrice)) }}</td>
            <td>{{ r.affectedQty }}</td><td>{{ r.reason }}</td>
          </tr></tbody>
        </table>
      </template>
    </template>
    <template #footer>
      <SpdButton label="预览" :disabled="busy || !source.trim()" @click="preview" />
      <SpdButton label="确认生成草稿" tone="primary" :disabled="busy || !rows.length" @click="save" />
    </template>
  </BaseModal>
</template>

<style scoped>
textarea, table { width: 100%; margin-top: 10px; color: inherit; background: transparent; }
textarea, td, th { padding: 6px; border: 1px solid var(--el-border-color); }
table { border-collapse: collapse; text-align: right; }
td:first-child, td:last-child { text-align: left; overflow-wrap: anywhere; }
[role=alert] { color: var(--el-color-danger); }
</style>
