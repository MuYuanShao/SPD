<script setup lang="ts">
import { ref } from 'vue'
import { ElButton, ElDialog, ElMessage, ElSwitch } from 'element-plus'
import { subscription, subscribe, generate, download, type Subscription } from '../../api/reporting'

const props = defineProps<{ code: string; title: string }>()
const visible = ref(false)
const busy = ref(false)
const status = ref<Subscription>()
async function run(action: 'open' | 'subscribe' | 'generate' | 'download') {
  if (busy.value) return
  busy.value = true
  try {
    if (action === 'subscribe') await subscribe(props.code, !status.value?.enabled)
    if (action === 'generate') await generate(props.code)
    if (action === 'download') {
      const file = await download(props.code)
      const link = document.createElement('a')
      link.href = URL.createObjectURL(file)
      link.download = props.title + '_' + status.value?.generatedOn + '.xlsx'
      link.click()
      URL.revokeObjectURL(link.href)
    }
    status.value = await subscription(props.code)
    visible.value = true
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '请检查报表权限后重试')
  } finally { busy.value = false }
}
</script>

<template>
  <SpdButton label="我的订阅" tone="neutral" :disabled="busy" @click="run('open')" />
  <ElDialog v-model="visible" title="我的报表订阅" width="min(460px, 94vw)" append-to-body>
    <strong>{{ title }}</strong>
    <p>每天 06:30 按本人最新权限生成前 30 个完整自然日的报表，仅保留最新文件。页面筛选条件不影响订阅。</p>
    <ElSwitch :model-value="!!status?.enabled" active-text="开启每日订阅" :disabled="busy" @change="run('subscribe')" />
    <p v-if="status?.enabled">{{ status.ready ? '最近生成日期 ' + status.generatedOn : '暂无可下载的文件，可立即生成。' }}</p>
    <template #footer>
      <ElButton :disabled="busy || !status?.enabled" @click="run('generate')">立即生成</ElButton>
      <ElButton type="primary" :disabled="busy || !status?.ready" @click="run('download')">下载 Excel</ElButton>
    </template>
  </ElDialog>
</template>
