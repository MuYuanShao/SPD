<script setup lang="ts">
import { ref } from 'vue'
import type { DepartmentOption } from '../../api/foundation'
import { fetchStaffProfiles, saveStaffProfile, type StaffProfile } from '../../api/staffProfiles'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

defineProps<{ departments: DepartmentOption[] }>()
const auth = useAuthStore()
const notify = useNotify()
const open = ref(false)
const busy = ref(false)
const keyword = ref('')
const page = ref(1)
const size = 10
const total = ref(0)
const rows = ref<StaffProfile[]>([])
const form = ref<StaffProfile>()

function edit(row?: StaffProfile) {
  form.value = row ? { ...row } : { staffNo: '', staffName: '', jobTitle: '', version: 0 }
}

async function load(next = 1) {
  if (busy.value) return
  busy.value = true
  try {
    const result = await fetchStaffProfiles(keyword.value.trim(), next, size)
    rows.value = result.rows
    total.value = result.total
    page.value = next
  } catch (error) {
    rows.value = []
    total.value = 0
    notify.error(error instanceof Error ? error.message : '人员档案查询失败')
  } finally {
    busy.value = false
  }
}

function show() {
  open.value = true
  keyword.value = ''
  form.value = undefined
  void load()
}

async function save() {
  const row = form.value
  if (!row || busy.value || !auth.hasPermission(row.staffId ? 'user:update' : 'user:create')) return
  if (!row.staffNo.trim() || !row.staffName.trim() || !row.deptId || !row.jobTitle.trim()) {
    notify.warning('请填写工号、姓名、科室和岗位')
    return
  }
  busy.value = true
  try {
    await saveStaffProfile(row)
    notify.success('人员档案已保存')
    form.value = undefined
    keyword.value = row.staffNo.trim()
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '人员档案保存失败')
    return
  } finally {
    busy.value = false
  }
  await load()
}
</script>

<template>
  <SpdButton label="人员档案" tone="neutral" :disabled="busy" @click="show" />
  <BaseModal :open="open" title="人员档案" width="1020px" :close-on-overlay="false" @close="!busy && (open = false)">
    <template #body>
      <form v-if="form" class="profile-editor" @submit.prevent="save">
        <label>工号<el-input v-model="form.staffNo" maxlength="50" :disabled="!!form.staffId" /></label>
        <label>姓名<el-input v-model="form.staffName" maxlength="50" /></label>
        <label>所属科室
          <el-select v-model="form.deptId" filterable placeholder="选择科室">
            <el-option v-for="dept in departments" :key="dept.deptId" :value="dept.deptId" :label="dept.deptName" />
          </el-select>
        </label>
        <label>岗位<el-input v-model="form.jobTitle" maxlength="100" placeholder="如库管员、拣货员" /></label>
        <label>关联账号（选填）<el-input v-model="form.username" maxlength="50" clearable placeholder="输入已有登录名，留空不关联" /></label>
        <span>岗位仅用于登记，不授予系统权限。清空关联账号不会停用原账号。</span>
        <div class="profile-actions">
          <SpdButton label="保存档案" type="submit" tone="primary" :disabled="busy" />
          <SpdButton label="取消" type="button" :disabled="busy" @click="form = undefined" />
        </div>
      </form>
      <template v-else>
        <div class="profile-actions">
          <el-input v-model="keyword" clearable placeholder="工号、姓名、岗位、科室或账号" @keyup.enter="load()" @clear="load()" />
          <SpdButton label="查询" :disabled="busy" @click="load()" />
          <SpdButton v-if="auth.hasPermission('user:create')" label="新增人员" tone="primary" :disabled="busy" @click="edit()" />
        </div>
        <el-table :aria-busy="busy" :data="rows" max-height="430" row-key="staffId" :empty-text="busy ? '加载中…' : '暂无人员档案'">
          <el-table-column label="工号" prop="staffNo" min-width="130" show-overflow-tooltip />
          <el-table-column label="姓名" prop="staffName" min-width="110" show-overflow-tooltip />
          <el-table-column label="所属科室" prop="deptName" min-width="140" show-overflow-tooltip />
          <el-table-column label="岗位" prop="jobTitle" min-width="140" show-overflow-tooltip />
          <el-table-column label="关联账号" min-width="130" show-overflow-tooltip>
            <template #default="{ row }">{{ row.username || '未关联' }}</template>
          </el-table-column>
          <el-table-column v-if="auth.hasPermission('user:update')" label="操作" width="88">
            <template #default="{ row }"><el-button link type="primary" @click="edit(row)">编辑</el-button></template>
          </el-table-column>
        </el-table>
        <el-pagination layout="total, prev, pager, next" :total="total" :page-size="size" :current-page="page" @current-change="load" />
      </template>
    </template>
  </BaseModal>
</template>

<style scoped>
.profile-editor { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 250px), 1fr)); gap: 16px; align-items: end; }
.profile-editor label { display: grid; gap: 6px; }
.profile-actions { display: flex; gap: 10px; margin-bottom: 12px; grid-column: 1 / -1; }
.profile-actions .el-input { max-width: 360px; }
.el-pagination { justify-content: end; margin-top: 12px; }
</style>
