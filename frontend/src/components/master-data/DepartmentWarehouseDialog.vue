<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RefreshCw, Save, Search, X } from '@lucide/vue'
import { formatStatusText } from '../../utils/chineseDisplay'
import type { DepartmentWarehouseRelation } from '../../api/masterData'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'
import SpdStatusChip from '../common/SpdStatusChip.vue'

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
        <!-- 【筛选区在上】只有一个筛选项 —— 按需求「为了美观才允许一个一行」 -->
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
                <!-- 【清除按钮】浏览器原生 input[type=search] 自带的清除（×）按钮
                     已由全局样式隐藏（见 styles/components/spd-modal-template.css
                     第 5.1 节），否则它会和放大镜叠在同一个位置。
                     这里自绘一个，两者左右分开：清除在左、放大镜在右。 -->
                <button
                  v-if="warehouseNameKeyword"
                  type="button"
                  class="spd-search-clear"
                  aria-label="清空搜索关键词"
                  @click="warehouseNameKeyword = ''"
                >
                  <X :size="14" />
                </button>
                <!-- 放大镜图标放在输入框**内部右侧**（不再是 input 外面的独立元素） -->
                <Search :size="16" aria-hidden="true" />
              </div>
            </label>
          </div>
        </div>

        <div class="spd-modal-split__table">
          <!-- 【列表精简到 6 列】原为 7 列（选择 / 库房编码 / 库房名称 / 库房类型 /
               所属院区 / 当前关联科室 / 状态），
               库房编码与名称并入「库房」格（上下两行）。 -->
          <table class="spd-modal-table department-warehouse-table">
            <thead>
              <tr>
                <th class="selection-cell">选择</th>
                <th>库房</th>
                <th>库房类型</th>
                <th>所属院区</th>
                <th>当前关联科室</th>
                <th>状态</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading">
                <td colspan="6" class="approval-empty">正在加载...</td>
              </tr>
              <tr v-else-if="!filteredRows.length">
                <td colspan="6" class="approval-empty">暂无可关联库房</td>
              </tr>
              <tr v-for="row in filteredRows" v-else :key="row.code">
                <td class="selection-cell">
                  <input
                    type="checkbox"
                    :checked="selectedCodes.includes(row.code)"
                    @change="emit('toggle', row.code, ($event.target as HTMLInputElement).checked)"
                  />
                </td>
                <td>
                  <div class="cell-stack">
                    <span class="cell-stack__main">{{ row.name }}</span>
                    <span class="cell-stack__sub">{{ row.code }}</span>
                  </div>
                </td>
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
