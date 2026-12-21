<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RefreshCw, Save, Search } from '@lucide/vue'
import { formatStatusText } from '../../utils/chineseDisplay'
import type { DepartmentWarehouseRelation } from '../../api/masterData'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

const props = defineProps<{
  open: boolean
  department: Record<string, unknown> | null
  rows: DepartmentWarehouseRelation[]
  selectedCodes: string[]
  loading: boolean
  saving: boolean
}>()

const emit = defineEmits<{
  close: []
  refresh: []
  save: []
  toggle: [warehouseCode: string, checked: boolean]
}>()

const warehouseNameKeyword = ref('')
const filteredRows = computed(() => {
  const keyword = warehouseNameKeyword.value.trim().toLowerCase()
  if (!keyword) return props.rows
  return props.rows.filter((row) => row.name.toLowerCase().includes(keyword))
})

watch(() => props.open, (open) => {
  if (open) warehouseNameKeyword.value = ''
})
</script>

<template>
  <BaseModal
    :open="open"
    size="xl"
    title="关联库房"
    :subtitle="`科室管理 · ${department?.name || '-'} / ${department?.code || '-'}`"
    body-flex
    @close="emit('close')"
  >
    <template #body>
      <div class="spd-modal-split">
        <div class="spd-modal-split__form">
          <div class="spd-modal-filter-grid">
            <label class="spd-modal-filter-grid__full">
              <span>可关联库房</span>
              <div class="spd-search-field">
                <input
                  v-model.trim="warehouseNameKeyword"
                  type="search"
                  placeholder="搜索库房名称"
                  aria-label="搜索库房名称"
                />
                <Search :size="16" aria-hidden="true" />
              </div>
            </label>
          </div>
        </div>

        <div class="spd-modal-split__table">
          <table class="spd-modal-table department-warehouse-table">
            <thead>
              <tr>
                <th class="selection-cell">选择</th>
                <th>库房编码</th>
                <th>库房名称</th>
                <th>库房类型</th>
                <th>所属院区</th>
                <th>当前关联科室</th>
                <th>状态</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading">
                <td colspan="7" class="approval-empty">正在加载...</td>
              </tr>
              <tr v-else-if="!filteredRows.length">
                <td colspan="7" class="approval-empty">暂无可关联库房</td>
              </tr>
              <tr v-for="row in filteredRows" v-else :key="row.code">
                <td class="selection-cell">
                  <input
                    type="checkbox"
                    :checked="selectedCodes.includes(row.code)"
                    @change="emit('toggle', row.code, ($event.target as HTMLInputElement).checked)"
                  />
                </td>
                <td>{{ row.code }}</td>
                <td>{{ row.name }}</td>
                <td>{{ row.type || '-' }}</td>
                <td>{{ row.campus || '-' }}</td>
                <td>{{ row.relatedDepartment || '-' }}</td>
                <td>
                  <SpdStatusChip
                    :tone="row.status !== '启用' ? 'warning' : 'success'"
                    :label="formatStatusText(row.status)"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>

    <template #footer>
      <SpdButton label="刷新" tone="neutral" @click="emit('refresh')">
        <template #icon><RefreshCw :size="16" /></template>
      </SpdButton>
      <SpdButton tone="primary" :disabled="saving" @click="emit('save')">
        <template #icon><Save :size="16" /></template>
        {{ saving ? '保存中' : '保存关联' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>
