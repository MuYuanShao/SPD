<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Columns3,
  Database,
  KeyRound,
  LayoutList,
  Pencil,
  Plus,
  RefreshCw,
  Save,
  Search,
  ShieldCheck,
  Trash2,
  UserCheck
} from '@lucide/vue'
import MdPageHeader from '../../components/master-data/MdPageHeader.vue'
import MdPagination from '../../components/master-data/MdPagination.vue'
import RolePermissionTree from './RolePermissionTree.vue'
import MdDataTableCard from '../../components/master-data/MdDataTableCard.vue'
import BaseModal from '../../components/common/BaseModal.vue'
import BaseConfirmModal from '../../components/common/BaseConfirmModal.vue'
import {
  assignRolePermissions,
  assignUserRoles,
  createRole,
  createUser,
  deleteRoles,
  deleteUsers,
  fetchAssignmentOptions,
  fetchDepartmentOptions,
  fetchPermissions,
  fetchRoles,
  fetchUsers,
  resetUserPasswords,
  updateDataPermission,
  updateRole,
  updateUser,
  type AssignmentRole,
  type DepartmentOption,
  type PermissionRow,
  type RoleRow,
  type UserRow,
  type UserPayload
} from '../../api/foundation'
import { useAuthStore } from '../../stores/auth'
import StaffProfileDialog from '../../components/system/StaffProfileDialog.vue'
import EmergencyGrantDialog from '../../components/system/EmergencyGrantDialog.vue'
import { useListColumns, type ListColumnConfig } from '../../composables/useListColumns'
import { useActionColumnFix } from '../../composables/useActionColumnFix'
import { useColSettingsPopover } from '../../composables/useColSettingsPopover'
import { useNotify } from '../../composables/useNotify'
import { useFillHeightTable } from '../../composables/useFillHeightTable'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const notify = useNotify()
const pageMode = computed(() => (String(route.params.code) === 'role-permission' ? 'role' : 'user'))
const users = ref<UserRow[]>([])
const roles = ref<RoleRow[]>([])
const permissions = ref<PermissionRow[]>([])
const departments = ref<DepartmentOption[]>([])
const selectedUserIds = ref<number[]>([])
const selectedRoleIds = ref<number[]>([])
const loading = ref(false)
const userFormError = ref('')
const userPagination = reactive({ page: 1, size: 20, total: 0 })
const rolePagination = reactive({ page: 1, size: 20, total: 0 })
const modal = ref<'user' | 'role' | 'user-role' | 'role-permission' | 'data-permission' | null>(null)
const editingUserId = ref<number | null>(null)
const editingRoleId = ref<number | null>(null)

const userQuery = reactive({ username: '', realName: '', status: '', deptName: '' })
const roleQuery = reactive({ roleName: '', roleCode: '', status: '' })
const userForm = reactive<UserPayload & { password: string; roleIds: number[] }>({
  username: '',
  password: '',
  realName: '',
  phone: '',
  email: '',
  gender: 0,
  deptId: 0,
  status: 1,
  roleIds: []
} as UserPayload & { password: string; roleIds: number[] })
const roleForm = reactive({
  roleName: '', roleCode: '', description: '',
  dataScope: 1, status: 1, sortOrder: 99
})
const permissionForm = reactive({
  roleId: '', permissionIds: [] as number[], dataScope: 1, deptIds: [] as number[]
})

const selectedUser = computed(() => users.value.find(item => item.userId === selectedUserIds.value[0]))
const selectedRole = computed(() => roles.value.find(item => item.roleId === selectedRoleIds.value[0]))
const title = computed(() => pageMode.value === 'role' ? '角色权限' : '用户管理')

const roleSearch = ref('')
const canAssignRoles = computed(() => authStore.hasPermission('user:assign-role'))
const assignmentRoles = ref<AssignmentRole[]>([])
const roleLoadState = ref<'loading' | 'ready' | 'error'>('loading')
const matchingRoles = computed(() => {
  const keyword = roleSearch.value.trim().toLowerCase()
  return assignmentRoles.value.filter(role =>
    [role.roleName, role.roleCode].some(value => value.toLowerCase().includes(keyword))
  )
})

watch([modal, canAssignRoles], async ([mode, allowed], _, onCleanup) => {
  assignmentRoles.value = []
  if (!allowed || (mode !== 'user' && mode !== 'user-role')) return
  roleSearch.value = ''
  roleLoadState.value = 'loading'
  let cancelled = false
  onCleanup(() => { cancelled = true })
  try {
    const options = await fetchAssignmentOptions()
    if (cancelled) return
    assignmentRoles.value = options
    roleLoadState.value = 'ready'
  } catch {
    if (!cancelled) roleLoadState.value = 'error'
  }
})

const modalTitle = computed(() => {
  switch (modal.value) {
    case 'user': return editingUserId.value ? '编辑用户' : '新增用户'
    case 'role': return editingRoleId.value ? '编辑角色' : '新增角色'
    case 'user-role': return `为 ${selectedUser.value?.realName ?? ''} 分配角色`
    case 'role-permission': return `为 ${selectedRole.value?.roleName ?? ''} 分配菜单与按钮权限`
    default: return '数据权限'
  }
})

/* ===== 二次确认（统一 BaseConfirmModal） ===== */
const confirmOpen = ref(false)
const confirmTitle = ref('')
const confirmDescription = ref('')
const confirmTone = ref<'danger' | 'warning'>('danger')
const confirmText = ref('确认')
let pendingConfirm: (() => Promise<void>) | null = null

function askConfirm(options: { title: string; description: string; tone?: 'danger' | 'warning'; confirmText?: string }, action: () => Promise<void>) {
  confirmTitle.value = options.title
  confirmDescription.value = options.description
  confirmTone.value = options.tone ?? 'danger'
  confirmText.value = options.confirmText ?? '确认'
  pendingConfirm = action
  confirmOpen.value = true
}

async function runConfirm() {
  const action = pendingConfirm
  pendingConfirm = null
  confirmOpen.value = false
  if (action) await action()
}

function roleIdsFrom(row?: UserRow) {
  return row?.roleIds ? row.roleIds.split(',').map(Number).filter(Boolean) : []
}
function permissionIdsFrom(row?: RoleRow) {
  return row?.permissionIds ? row.permissionIds.split(',').map(Number).filter(Boolean) : []
}

let loadSequence = 0
async function loadAll() {
  const sequence = ++loadSequence
  selectedUserIds.value = []
  selectedRoleIds.value = []
  loading.value = true
  userFormError.value = ''
  try {
    if (pageMode.value === 'user') {
      const [result, options] = await Promise.all([
        fetchUsers({ ...userQuery, page: String(userPagination.page), size: String(userPagination.size) }),
        fetchDepartmentOptions()
      ])
      if (sequence !== loadSequence) return
      users.value = result.rows
      userPagination.total = result.total
      departments.value = options
    } else {
      const [result, options] = await Promise.all([
        fetchRoles({ ...roleQuery, page: String(rolePagination.page), size: String(rolePagination.size) }),
        fetchPermissions()
      ])
      if (sequence !== loadSequence) return
      roles.value = result.rows
      rolePagination.total = result.total
      permissions.value = options
    }
  } catch (err: any) {
    if (sequence !== loadSequence) return
    users.value = []
    roles.value = []
    notify.error(err?.message || '数据加载失败')
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}

function changeUserPage(p: number, s?: number) { if (s !== undefined) userPagination.size = s; userPagination.page = p; loadAll() }
function changeRolePage(p: number, s?: number) { if (s !== undefined) rolePagination.size = s; rolePagination.page = p; loadAll() }
function changeUserPageSize(s: number) { changeUserPage(1, s) }
function changeRolePageSize(s: number) { changeRolePage(1, s) }

function resetQuery() {
  if (pageMode.value === 'user') {
    Object.assign(userQuery, { username: '', realName: '', status: '', deptName: '' })
    userPagination.page = 1
  } else {
    Object.assign(roleQuery, { roleName: '', roleCode: '', status: '' })
    rolePagination.page = 1
  }
  loadAll()
}

function openUserCreate() {
  userFormError.value = ''
  editingUserId.value = null
  Object.assign(userForm, { username: '', password: '', realName: '', phone: '', email: '', gender: 0, deptId: 0, status: 1, roleIds: [] })
  modal.value = 'user'
}
function openUserEdit(row?: UserRow) {
  if (loading.value || !authStore.hasPermission('user:update')) return
  userFormError.value = ''
  if (row) selectedUserIds.value = [row.userId]
  if (selectedUserIds.value.length !== 1) { notify.warning('请选择一个用户进行编辑'); return }
  const u = selectedUser.value
  if (!u) return
  editingUserId.value = u.userId
  Object.assign(userForm, { username: u.username, password: '', realName: u.realName, phone: u.phone || '', email: u.email || '', gender: u.gender || 0, deptId: Number(u.deptId) || 0, status: u.status, roleIds: roleIdsFrom(u) })
  modal.value = 'user'
}
function openRoleCreate() {
  editingRoleId.value = null
  Object.assign(roleForm, { roleName: '', roleCode: '', description: '', dataScope: 1, status: 1, sortOrder: 99 })
  modal.value = 'role'
}
function openRoleEdit() {
  if (!selectedRoleIds.value.length) { notify.warning('请先勾选要编辑的角色'); return }
  const r = selectedRole.value
  if (!r) return
  editingRoleId.value = r.roleId
  Object.assign(roleForm, { roleName: r.roleName, roleCode: r.roleCode, description: r.description || '', dataScope: r.dataScope || 1, status: r.status, sortOrder: r.sortOrder || 99 })
  modal.value = 'role'
}
const savingPermissions = ref(false)
function openPermissionAssign() {
  if (!selectedRoleIds.value.length) { notify.warning('请先勾选要分配权限的角色'); return }
  if (selectedRoleIds.value.length !== 1) { notify.warning('请一次选择一个角色分配权限'); return }
  const r = selectedRole.value
  if (!r) return
  const ids = permissionIdsFrom(r)
  if (!permissions.value.length || ids.length !== Number(r.permissionCount)) {
    notify.error('权限数据不完整，请刷新后重试')
    return
  }
  permissionForm.roleId = String(r.roleId)
  permissionForm.permissionIds = ids
  modal.value = 'role-permission'
}
function openDataPermission() {
  if (!selectedRoleIds.value.length) { notify.warning('请先勾选角色'); return }
  const r = selectedRole.value
  if (!r) return
  permissionForm.roleId = String(r.roleId)
  permissionForm.dataScope = r.dataScope || 1
  permissionForm.deptIds = []
  modal.value = 'data-permission'
}
function openUserRoleAssign() {
  if (loading.value || !authStore.hasPermission('user:assign-role')) return
  if (selectedUserIds.value.length !== 1 || !selectedUser.value) {
    notify.warning('请选择一个用户分配角色')
    return
  }
  editingUserId.value = selectedUser.value.userId
  userForm.roleIds = roleIdsFrom(selectedUser.value)
  modal.value = 'user-role'
}

function validUserTarget() {
  if (loading.value || selectedUserIds.value.length !== 1 || selectedUser.value?.userId !== editingUserId.value) {
    notify.warning('所选用户已变更，请重新选择')
    return false
  }
  return true
}

async function saveUser() {
  if (canAssignRoles.value && roleLoadState.value !== 'ready') return
  if (!authStore.hasPermission(editingUserId.value === null ? 'user:create' : 'user:update')) return
  if (editingUserId.value !== null && !validUserTarget()) return
  if (!userForm.username?.trim()) { userFormError.value = '用户名为必填项'; return }
  try {
    const payload: UserPayload = { ...userForm }
    if (!canAssignRoles.value) delete payload.roleIds
    if (editingUserId.value === null) {
      if (!userForm.password?.trim()) { userFormError.value = '新增用户需填写初始密码'; return }
      await createUser(payload)
    } else { await updateUser(editingUserId.value, payload) }
    modal.value = null
    notify.success('用户已保存')
    await loadAll()
  } catch (err: any) { userFormError.value = err?.message || '保存失败' }
}

function removeUsers() {
  if (!selectedUserIds.value.length) { notify.warning('请勾选要删除的用户'); return }
  askConfirm({
    title: '删除用户',
    description: `确认删除选中的 ${selectedUserIds.value.length} 个用户？删除后不可恢复。`,
    confirmText: '确认删除'
  }, async () => {
    try {
      await deleteUsers(selectedUserIds.value)
      notify.success('用户已删除')
      selectedUserIds.value = []
      await loadAll()
    } catch (err: any) { notify.error(err?.message || '删除失败') }
  })
}

function resetPasswords() {
  if (!selectedUserIds.value.length) { notify.warning('请勾选要重置密码的用户'); return }
  askConfirm({
    title: '重置密码',
    description: `确认重置 ${selectedUserIds.value.length} 个用户的密码？`,
    tone: 'warning',
    confirmText: '确认重置'
  }, async () => {
    try {
      await resetUserPasswords(selectedUserIds.value)
      notify.success('密码已重置为默认密码')
    } catch (err: any) { notify.error(err?.message || '重置失败') }
  })
}

async function saveUserRoles() {
  if (!authStore.hasPermission('user:assign-role') || roleLoadState.value !== 'ready') return
  if (editingUserId.value === null || !validUserTarget()) return
  try {
    await assignUserRoles(editingUserId.value, userForm.roleIds)
    modal.value = null
    notify.success('角色分配已保存')
    await loadAll()
  } catch (err: any) { notify.error(err?.message || '保存失败') }
}

async function saveRole() {
  if (!roleForm.roleName.trim()) { notify.warning('角色名称为必填项'); return }
  if (!roleForm.roleCode.trim()) { notify.warning('角色编码为必填项'); return }
  try {
    if (editingRoleId.value === null) { await createRole(roleForm) }
    else { await updateRole(editingRoleId.value, roleForm) }
    modal.value = null
    notify.success('角色已保存')
    await loadAll()
  } catch (err: any) { notify.error(err?.message || '保存失败') }
}

function removeRoles() {
  if (!selectedRoleIds.value.length) { notify.warning('请勾选要删除的角色'); return }
  askConfirm({
    title: '删除角色',
    description: `确认删除选中的 ${selectedRoleIds.value.length} 个角色？删除后不可恢复。`,
    confirmText: '确认删除'
  }, async () => {
    try {
      await deleteRoles(selectedRoleIds.value)
      notify.success('角色已删除')
      selectedRoleIds.value = []
      await loadAll()
    } catch (err: any) { notify.error(err?.message || '删除失败') }
  })
}

async function saveRolePermissions() {
  if (savingPermissions.value) return
  savingPermissions.value = true
  try {
    await assignRolePermissions(Number(permissionForm.roleId), permissionForm.permissionIds)
    modal.value = null
    notify.success('权限分配已保存')
    await loadAll()
  } catch (err: any) { notify.error(err?.message || '保存失败') }
  finally { savingPermissions.value = false }
}

async function saveDataPermission() {
  try {
    await updateDataPermission(Number(permissionForm.roleId), permissionForm.dataScope, permissionForm.deptIds)
    modal.value = null
    notify.success('数据权限已保存')
    await loadAll()
  } catch (err: any) { notify.error(err?.message || '保存失败') }
}

function dataScopeName(scope: number) {
  return ['-', '全部数据', '本部门数据', '本部门及子部门', '仅本人数据', '自定义部门'][scope] ?? '全部数据'
}
function onUserCheckbox(id: number, e: Event) {
  if (loading.value) return
  const checked = (e.target as HTMLInputElement).checked
  selectedUserIds.value = checked ? [...selectedUserIds.value, id] : selectedUserIds.value.filter(x => x !== id)
}
function onRoleCheckbox(id: number, e: Event) {
  if (loading.value) return
  const checked = (e.target as HTMLInputElement).checked
  selectedRoleIds.value = checked ? [...selectedRoleIds.value, id] : selectedRoleIds.value.filter(x => x !== id)
}

function switchToUser() { router.push('/features/user-management') }
function switchToRole() { router.push('/features/role-permission') }

onMounted(loadAll)
watch(pageMode, () => {
  selectedUserIds.value = []
  selectedRoleIds.value = []
  userPagination.page = 1
  rolePagination.page = 1
  loadAll()
})

/* ===== 统一列表：列宽拖拽 + 列设置 + localStorage 持久化 ===== */
const USERLIST_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '', width: 48, visible: true, weight: 0, minWidth: 48, maxWidth: 48 },
  { key: 'username', label: '用户名', width: 140, visible: true, weight: 4, minWidth: 110, maxWidth: 210 },
  { key: 'realName', label: '真实姓名', width: 120, visible: true, weight: 3, minWidth: 100, maxWidth: 180 },
  { key: 'deptName', label: '所属科室', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 210 },
  { key: 'roleNames', label: '角色', width: 190, visible: true, weight: 5, minWidth: 130, maxWidth: 280 },
  { key: 'phone', label: '手机', width: 130, visible: true, weight: 3, minWidth: 110, maxWidth: 190 },
  { key: 'email', label: '邮箱', width: 190, visible: true, weight: 4, minWidth: 140, maxWidth: 280 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'createTime', label: '创建时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'updateTime', label: '更新时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  // 「操作」列必须出现在 defaults 里：isColumnVisible() 只查 defaults。
  { key: 'actions', label: '操作', width: 150, visible: true, weight: 3, minWidth: 130, maxWidth: 220, fill: true }
]

const userListCols = useListColumns({
  storageKey: 'spd-user-list-cols-v1',
  defaults: USERLIST_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const userListTableRef = userListCols.tableRef
const fillHeightUserList = useFillHeightTable({ tableRef: userListTableRef })
const isUserListColVisible = (key: string) => userListCols.isColumnVisible(key)
const userListColBinding = (key: string) => userListCols.columnBinding(key)

/** 操作列固定规则：出现横向滚动条才固定右侧，没有则不固定。 */
const userListActionFix = useActionColumnFix()
const userListActionFixed = computed(() => userListActionFix.actionFixedBinding.value)

watch(
  [userListTableRef],
  () => {
    userListActionFix.observe(userListTableRef.value)
  },
  { flush: 'post' }
)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const userListColSettingsAnchorRef = ref<HTMLElement | null>(null)
const userListColSettingsPopRef = ref<HTMLElement | null>(null)
const userListColSettingsPop = useColSettingsPopover({
  open: userListCols.settingsOpen,
  anchorRef: userListColSettingsAnchorRef,
  popRef: userListColSettingsPopRef
})

const ROLELIST_COL_DEFAULTS: ListColumnConfig[] = [
  { key: 'selection', label: '', width: 48, visible: true, weight: 0, minWidth: 48, maxWidth: 48 },
  { key: 'roleName', label: '角色名称', width: 150, visible: true, weight: 5, minWidth: 110, maxWidth: 220 },
  { key: 'roleCode', label: '角色编码', width: 160, visible: true, weight: 4, minWidth: 120, maxWidth: 230 },
  { key: 'dataScope', label: '数据权限', width: 140, visible: true, weight: 3, minWidth: 110, maxWidth: 200 },
  { key: 'userCount', label: '用户数', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'permissionCount', label: '权限点', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'status', label: '状态', width: 90, visible: true, weight: 2, minWidth: 80, maxWidth: 130 },
  { key: 'description', label: '说明', width: 220, visible: true, flexible: true, idealWidth: 280, weight: 6, minWidth: 130, maxWidth: 380 },
  { key: 'createTime', label: '创建时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220 },
  { key: 'updateTime', label: '修改时间', width: 170, visible: true, weight: 3, minWidth: 140, maxWidth: 220, fill: true }
]

const roleListCols = useListColumns({
  storageKey: 'spd-role-list-cols-v1',
  defaults: ROLELIST_COL_DEFAULTS,
  fitMode: 'hybrid',
  reservedWidth: 0
})

const roleListTableRef = roleListCols.tableRef
const fillHeightRoleList = useFillHeightTable({ tableRef: roleListTableRef })
const isRoleListColVisible = (key: string) => roleListCols.isColumnVisible(key)
const roleListColBinding = (key: string) => roleListCols.columnBinding(key)

/** 「列设置」浮层的视口定位（右侧空间不足时自动改为右对齐） */
const roleListColSettingsAnchorRef = ref<HTMLElement | null>(null)
const roleListColSettingsPopRef = ref<HTMLElement | null>(null)
const roleListColSettingsPop = useColSettingsPopover({
  open: roleListCols.settingsOpen,
  anchorRef: roleListColSettingsAnchorRef,
  popRef: roleListColSettingsPopRef
})

</script>

<template>
  <div class="sys-page spd-unified-list">

    <MdPageHeader
      :title="title"
      :loading="loading"
      :show-refresh="false"
      @refresh="loadAll"
    />

    <!-- Tab -->
    <div class="sys-tabs">
      <button type="button" :class="['sys-tab', { active: pageMode === 'user' }]" @click="switchToUser">
        <LayoutList :size="14" /> 用户管理
      </button>
      <button type="button" :class="['sys-tab', { active: pageMode === 'role' }]" @click="switchToRole">
        <ShieldCheck :size="14" /> 角色权限
      </button>
    </div>

    <!-- 筛选区 -->
    <SpdFilterBar :loading="loading" @submit="loadAll" @reset="resetQuery">
      <label v-if="pageMode === 'user'">
        <span>用户</span>
        <input v-model="userQuery.username" class="md-input" type="search" placeholder="用户名 / 姓名 / 科室" autocomplete="off" @keyup.enter="loadAll" />
      </label>
      <label v-else>
        <span>角色</span>
        <input v-model="roleQuery.roleName" class="md-input" type="search" placeholder="角色名称 / 编码" autocomplete="off" @keyup.enter="loadAll" />
      </label>
    </SpdFilterBar>

    <!-- 内容 -->
    <div class="sys-content">

      <!-- 用户列表 -->
      <MdDataTableCard v-if="pageMode === 'user'" class="master-table-card">
        <template #toolbar>
          <StaffProfileDialog :departments="departments" />
          <EmergencyGrantDialog v-if="canAssignRoles" />
          <SpdButton label="新增用户" tone="primary" v-if="authStore.hasPermission('user:create')" @click="openUserCreate">
            <template #icon><Plus :size="16" /></template>
          </SpdButton>
          <SpdButton label="编辑" tone="primary" v-if="authStore.hasPermission('user:update')" @click="openUserEdit()">
            <template #icon><Pencil :size="16" /></template>
          </SpdButton>
          <SpdButton label="删除" tone="danger" v-if="authStore.hasPermission('user:delete')" @click="removeUsers">
            <template #icon><Trash2 :size="16" /></template>
          </SpdButton>
          <SpdButton label="重置密码" tone="warning" v-if="authStore.hasPermission('user:reset-password')" @click="resetPasswords">
            <template #icon><KeyRound :size="16" /></template>
          </SpdButton>
          <SpdButton label="分配角色" tone="primary" v-if="canAssignRoles" @click="openUserRoleAssign">
            <template #icon><UserCheck :size="16" /></template>
          </SpdButton>
          <div class="ulc-col-settings">
            <SpdButton
              label="列设置"
              tone="neutral"
              variant="ghost"
              ref="userListColSettingsAnchorRef"
              @click="userListCols.settingsOpen.value = !userListCols.settingsOpen.value">
              <template #icon><Columns3 :size="16" /></template>
            </SpdButton>
            <SpdColumnSettings
              v-if="userListCols.settingsOpen.value"
              ref="userListColSettingsPopRef"
              :class="{ 'is-align-right': userListColSettingsPop.align.value === 'right', 'is-align-up': userListColSettingsPop.vertical.value === 'up' }"
              :style="userListColSettingsPop.popStyle.value"
              :columns="userListCols.columns.value"
              :visible-column-count="userListCols.visibleColumnCount.value"
              @toggle="userListCols.setColumnVisible"
              @move="userListCols.moveColumn"
              @reset="userListCols.resetColumns()"
              @confirm="userListCols.settingsOpen.value = false"
            />
          </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="userListTableRef"
            v-loading="loading"
            :data="users"
            row-key="userId"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightUserList.maxHeight"
            style="width: 100%"
            :empty-text="'暂无用户数据'"
            @header-dragend="(width: number, oldWidth: number, column: any) => userListCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="selection"
              v-if="isUserListColVisible('selection')"
              label=""
              v-bind="userListColBinding('selection')"
            >
              <template #header>
                <span class="ulc-th-text"></span>
              </template>
              <template #default="{ row }">
                <input type="checkbox" :checked="selectedUserIds.includes(row.userId)" @change="onUserCheckbox(row.userId, $event)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="username"
              v-if="isUserListColVisible('username')"
              label="用户名"
              v-bind="userListColBinding('username')"
            >
              <template #header>
                <span class="ulc-th-text">用户名</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-mono ulc-wrap-text">{{ row.username }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="realName"
              v-if="isUserListColVisible('realName')"
              label="真实姓名"
              v-bind="userListColBinding('realName')"
            >
              <template #header>
                <span class="ulc-th-text">真实姓名</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ row.realName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="deptName"
              v-if="isUserListColVisible('deptName')"
              label="所属科室"
              v-bind="userListColBinding('deptName')"
            >
              <template #header>
                <span class="ulc-th-text">所属科室</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.deptName || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="roleNames"
              v-if="isUserListColVisible('roleNames')"
              label="角色"
              v-bind="userListColBinding('roleNames')"
            >
              <template #header>
                <span class="ulc-th-text">角色</span>
              </template>
              <template #default="{ row }">
                <span class="sys-tag is-role ulc-wrap-text">{{ row.roleNames || '未分配' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="phone"
              v-if="isUserListColVisible('phone')"
              label="手机"
              v-bind="userListColBinding('phone')"
            >
              <template #header>
                <span class="ulc-th-text">手机</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.phone || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="email"
              v-if="isUserListColVisible('email')"
              label="邮箱"
              v-bind="userListColBinding('email')"
            >
              <template #header>
                <span class="ulc-th-text">邮箱</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.email || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isUserListColVisible('status')"
              label="状态"
              v-bind="userListColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <span :class="['sys-badge', row.status === 1 ? 'is-active' : 'is-stopped']">{{ row.status === 1 ? '启用' : '停用' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isUserListColVisible('createTime')"
              label="创建时间"
              v-bind="userListColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">创建时间</span>
              </template>
              <template #default="{ row }">
                <span class="md-audit-time">
                  {{ row.createTime || '-' }}
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="updateTime"
              v-if="isUserListColVisible('updateTime')"
              label="更新时间"
              v-bind="userListColBinding('updateTime')"
            >
              <template #header>
                <span class="ulc-th-text">更新时间</span>
              </template>
              <template #default="{ row }">
                {{ row.updateTime || '-' }}
              </template>
            </el-table-column>
            <el-table-column
              column-key="actions"
              v-if="isUserListColVisible('actions')"
              label="操作"
              v-bind="userListColBinding('actions')"
              :fixed="userListActionFixed"
              align="center"
            >
              <template #header>
                <span class="ulc-th-text">操作</span>
              </template>
              <template #default="{ row }">
                <div class="ulc-actions">
                  <button v-if="authStore.hasPermission('user:update')" class="ulc-action" type="button" @click="openUserEdit(row)"><Pencil :size="13" /> 编辑</button>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="userPagination.page"
            :total-pages="Math.max(1, Math.ceil(userPagination.total / userPagination.size))"
            :total="userPagination.total"
            :size="userPagination.size"
            :loading="loading"
            @update:page="changeUserPage"
            @update:size="changeUserPageSize"
          />
        </template>
      </MdDataTableCard>

      <!-- 角色列表 -->
      <MdDataTableCard v-else class="master-table-card">
        <template #toolbar>
          <SpdButton label="新增角色" tone="primary" v-if="authStore.hasPermission('role:create')" @click="openRoleCreate">
            <template #icon><Plus :size="16" /></template>
          </SpdButton>
          <SpdButton label="编辑" tone="primary" v-if="authStore.hasPermission('role:update')" @click="openRoleEdit()">
            <template #icon><Pencil :size="16" /></template>
          </SpdButton>
          <SpdButton label="删除" tone="danger" v-if="authStore.hasPermission('role:delete')" @click="removeRoles">
            <template #icon><Trash2 :size="16" /></template>
          </SpdButton>
          <SpdButton label="分配权限" tone="primary" v-if="authStore.hasPermission('role:assign-permission')" @click="openPermissionAssign">
            <template #icon><ShieldCheck :size="16" /></template>
          </SpdButton>
          <SpdButton label="数据权限" tone="primary" v-if="authStore.hasPermission('role:data-permission')" @click="openDataPermission">
            <template #icon><Database :size="16" /></template>
          </SpdButton>
          <div class="ulc-col-settings">
            <SpdButton
              label="列设置"
              tone="neutral"
              variant="ghost"
              ref="roleListColSettingsAnchorRef"
              @click="roleListCols.settingsOpen.value = !roleListCols.settingsOpen.value">
              <template #icon><Columns3 :size="16" /></template>
            </SpdButton>
            <SpdColumnSettings
              v-if="roleListCols.settingsOpen.value"
              ref="roleListColSettingsPopRef"
              :class="{ 'is-align-right': roleListColSettingsPop.align.value === 'right', 'is-align-up': roleListColSettingsPop.vertical.value === 'up' }"
              :style="roleListColSettingsPop.popStyle.value"
              :columns="roleListCols.columns.value"
              :visible-column-count="roleListCols.visibleColumnCount.value"
              @toggle="roleListCols.setColumnVisible"
              @move="roleListCols.moveColumn"
              @reset="roleListCols.resetColumns()"
              @confirm="roleListCols.settingsOpen.value = false"
            />
          </div>
        </template>
        <div class="ulc-table-wrap">
          <el-table
            ref="roleListTableRef"
            v-loading="loading"
            :data="roles"
            row-key="roleId"
            border
            stripe
            class="ulc-table is-sticky"
            :max-height="fillHeightRoleList.maxHeight"
            style="width: 100%"
            :empty-text="'暂无角色数据'"
            @header-dragend="(width: number, oldWidth: number, column: any) => roleListCols.handleHeaderDragEnd(width, oldWidth, column)"
          >
            <el-table-column
              column-key="selection"
              v-if="isRoleListColVisible('selection')"
              label=""
              v-bind="roleListColBinding('selection')"
            >
              <template #header>
                <span class="ulc-th-text"></span>
              </template>
              <template #default="{ row }">
                <input type="checkbox" :checked="selectedRoleIds.includes(row.roleId)" @change="onRoleCheckbox(row.roleId, $event)" />
              </template>
            </el-table-column>
            <el-table-column
              column-key="roleName"
              v-if="isRoleListColVisible('roleName')"
              label="角色名称"
              v-bind="roleListColBinding('roleName')"
            >
              <template #header>
                <span class="ulc-th-text">角色名称</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-strong ulc-wrap-text">{{ row.roleName }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="roleCode"
              v-if="isRoleListColVisible('roleCode')"
              label="角色编码"
              v-bind="roleListColBinding('roleCode')"
            >
              <template #header>
                <span class="ulc-th-text">角色编码</span>
              </template>
              <template #default="{ row }">
                <span class="sys-tag is-code ulc-wrap-text">{{ row.roleCode }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="dataScope"
              v-if="isRoleListColVisible('dataScope')"
              label="数据权限"
              v-bind="roleListColBinding('dataScope')"
            >
              <template #header>
                <span class="ulc-th-text">数据权限</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ dataScopeName(row.dataScope) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="userCount"
              v-if="isRoleListColVisible('userCount')"
              label="用户数"
              v-bind="roleListColBinding('userCount')"
            >
              <template #header>
                <span class="ulc-th-text">用户数</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.userCount }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="permissionCount"
              v-if="isRoleListColVisible('permissionCount')"
              label="权限点"
              v-bind="roleListColBinding('permissionCount')"
            >
              <template #header>
                <span class="ulc-th-text">权限点</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text ulc-number">{{ row.permissionCount }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="status"
              v-if="isRoleListColVisible('status')"
              label="状态"
              v-bind="roleListColBinding('status')"
            >
              <template #header>
                <span class="ulc-th-text">状态</span>
              </template>
              <template #default="{ row }">
                <span :class="['sys-badge', row.status === 1 ? 'is-active' : 'is-stopped']">{{ row.status === 1 ? '启用' : '停用' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="description"
              v-if="isRoleListColVisible('description')"
              label="说明"
              v-bind="roleListColBinding('description')"
            >
              <template #header>
                <span class="ulc-th-text">说明</span>
              </template>
              <template #default="{ row }">
                <span class="ulc-wrap-text">{{ row.description || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="createTime"
              v-if="isRoleListColVisible('createTime')"
              label="创建时间"
              v-bind="roleListColBinding('createTime')"
            >
              <template #header>
                <span class="ulc-th-text">创建时间</span>
              </template>
              <template #default="{ row }">
                <span class="md-audit-time">
                  {{ row.createTime || '-' }}
                </span>
              </template>
            </el-table-column>
            <el-table-column
              column-key="updateTime"
              v-if="isRoleListColVisible('updateTime')"
              label="修改时间"
              v-bind="roleListColBinding('updateTime')"
            >
              <template #header>
                <span class="ulc-th-text">修改时间</span>
              </template>
              <template #default="{ row }">
                <span class="md-audit-time">
                  {{ row.updateTime || '-' }}
                </span>
              </template>
            </el-table-column>
          </el-table>
        </div>
        <template #pagination>
          <MdPagination
            :page="rolePagination.page"
            :total-pages="Math.max(1, Math.ceil(rolePagination.total / rolePagination.size))"
            :total="rolePagination.total"
            :size="rolePagination.size"
            :loading="loading"
            @update:page="changeRolePage"
            @update:size="changeRolePageSize"
          />
        </template>
      </MdDataTableCard>
    </div>

    <!-- 弹窗 -->
    <BaseModal
      :open="modal !== null"
      :title="modalTitle"
      subtitle="系统管理"
      :width="modal === 'role-permission' ? '1040px' : '720px'"
      @close="modal = null"
    >
      <template #body>

        <!-- 用户表单 -->
        <div v-if="modal === 'user'" class="sys-form-grid">
          <label><span>用户名</span><input v-model="userForm.username" class="md-input" /></label>
          <label v-if="!editingUserId"><span>初始密码</span><input v-model="userForm.password" type="password" class="md-input" /></label>
          <label><span>真实姓名</span><input v-model="userForm.realName" class="md-input" /></label>
          <label><span>手机号</span><input v-model="userForm.phone" class="md-input" /></label>
          <label><span>邮箱</span><input v-model="userForm.email" class="md-input" /></label>
          <label><span>性别</span><el-select v-model="userForm.gender" popper-class="spd-select-popper" placeholder="请选择性别"><el-option label="未知" :value="0" /><el-option label="男" :value="1" /><el-option label="女" :value="2" /></el-select></label>
          <label><span>所属科室</span><el-select v-model="userForm.deptId" popper-class="spd-select-popper" placeholder="请选择科室"><el-option label="未选择" :value="0" /><el-option v-for="d in departments" :key="d.deptId" :label="d.deptName" :value="d.deptId" /></el-select></label>
          <label><span>状态</span><el-select v-model="userForm.status" popper-class="spd-select-popper" placeholder="请选择状态"><el-option label="启用" :value="1" /><el-option label="停用" :value="0" /></el-select></label>
          <p v-if="userFormError" class="sys-error wide">{{ userFormError }}</p>
        </div>

        <!-- 角色表单 -->
        <div v-if="modal === 'role'" class="sys-form-grid">
          <label><span>角色名称</span><input v-model="roleForm.roleName" class="md-input" /></label>
          <label><span>角色编码</span><input v-model="roleForm.roleCode" class="md-input" :disabled="Boolean(editingRoleId)" /></label>
          <label><span>数据权限</span><el-select v-model="roleForm.dataScope" popper-class="spd-select-popper" placeholder="请选择数据权限"><el-option label="全部数据" :value="1" /><el-option label="本部门数据" :value="2" /><el-option label="本部门及子部门" :value="3" /><el-option label="仅本人数据" :value="4" /><el-option label="自定义部门" :value="5" /></el-select></label>
          <label><span>状态</span><el-select v-model="roleForm.status" popper-class="spd-select-popper" placeholder="请选择状态"><el-option label="启用" :value="1" /><el-option label="停用" :value="0" /></el-select></label>
          <label><span>排序</span><input v-model.number="roleForm.sortOrder" type="number" class="md-input" /></label>
          <label class="wide"><span>角色说明</span><textarea v-model="roleForm.description" class="md-textarea" rows="2" /></label>
        </div>

          <!-- 分配角色 -->
          <div v-else-if="canAssignRoles && (modal === 'user-role' || modal === 'user')" class="role-picker">
            <label for="role-search">角色分配（已选 {{ userForm.roleIds.length }}）</label>
            <input id="role-search" v-model="roleSearch" type="search" class="md-input"
              placeholder="搜索角色名称或编码" @keydown.enter.prevent />
            <div class="sys-perm-checkboxes">
              <span v-if="roleLoadState === 'loading'">正在加载角色…</span>
              <span v-else-if="roleLoadState === 'error'" class="sys-error">角色加载失败，请重新打开弹窗</span>
              <span v-else-if="!matchingRoles.length">{{ roleSearch.trim() ? '未找到匹配的角色' : '暂无角色' }}</span>
              <template v-else>
                <label v-for="r in matchingRoles" :key="r.roleId">
                  <input v-model="userForm.roleIds" type="checkbox" :value="r.roleId" />
                  {{ r.roleName }} <small>{{ r.roleCode }}</small>
                </label>
              </template>
            </div>
          </div>

          <!-- 分配权限 -->
          <RolePermissionTree v-else-if="modal === 'role-permission'"
            v-model="permissionForm.permissionIds" :permissions="permissions" />

        <!-- 数据权限 -->
        <div v-else-if="modal === 'data-permission'" class="sys-form-grid">
          <label><span>数据权限范围</span><el-select v-model="permissionForm.dataScope" popper-class="spd-select-popper" placeholder="请选择数据权限范围"><el-option label="全部数据" :value="1" /><el-option label="本部门数据" :value="2" /><el-option label="本部门及子部门" :value="3" /><el-option label="仅本人数据" :value="4" /><el-option label="自定义部门" :value="5" /></el-select></label>
          <div v-if="permissionForm.dataScope === 5" class="sys-perm-checkboxes wide">
            <label v-for="d in departments" :key="d.deptId"><input v-model="permissionForm.deptIds" type="checkbox" :value="d.deptId" /> {{ d.deptName }}</label>
          </div>
        </div>

      </template>
      <template #footer>
        <SpdButton label="取消" tone="neutral" @click="modal = null" />
        <SpdButton label="保存" tone="success" v-if="modal === 'user'" :disabled="canAssignRoles && roleLoadState !== 'ready'" @click="saveUser">
          <template #icon><Save :size="15" /></template>
        </SpdButton>
        <SpdButton label="保存" tone="success" v-else-if="modal === 'role'" @click="saveRole">
          <template #icon><Save :size="15" /></template>
        </SpdButton>
          <SpdButton label="保存" tone="success" v-else-if="modal === 'user-role'" :disabled="roleLoadState !== 'ready'" @click="saveUserRoles">
          <template #icon><Save :size="15" /></template>
        </SpdButton>
          <SpdButton label="保存" tone="success" v-else-if="modal === 'role-permission'" :loading="savingPermissions" @click="saveRolePermissions">
          <template #icon><Save :size="15" /></template>
        </SpdButton>
        <SpdButton label="保存" tone="success" v-else @click="saveDataPermission">
          <template #icon><Save :size="15" /></template>
        </SpdButton>
      </template>
    </BaseModal>

    <BaseConfirmModal
      v-model:open="confirmOpen"
      :title="confirmTitle"
      :description="confirmDescription"
      :tone="confirmTone"
      :confirm-text="confirmText"
      @confirm="runConfirm"
    />

  </div>
</template>

<style scoped>
/* =====================================================================
   系统管理 · 用户管理 / 角色权限
   ---------------------------------------------------------------------
   紧凑白底：筛选区（SpdFilterBar）→ 列表（MdDataTableCard）。
   ===================================================================== */
.sys-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 100%;
  min-width: 0;
  padding: 16px 20px 24px;
  box-sizing: border-box;
  flex: 1 1 0%;
  min-height: 0;
}

.sys-tabs {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 0 4px;
}

.sys-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 16px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--spd-text-secondary);
  font-size: var(--spd-font-size-base);
  font-weight: 500;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s;
  border-radius: 6px 6px 0 0;
}

.sys-tab:hover {
  color: var(--spd-primary);
  background: var(--spd-p-primary-bg);
}

.sys-tab.active {
  color: var(--spd-primary);
  border-bottom-color: var(--spd-primary);
  background: var(--spd-p-primary-bg);
  font-weight: 600;
}

.sys-content {
  display: flex;
  flex-direction: column;
  gap: 12px;
  flex: 1 1 auto;
  min-height: 0;
}

.sys-content > .md-table-card {
  flex: 1 1 auto;
  min-height: 0;
}

.sys-form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px 16px;
}

.sys-form-grid label {
  display: grid;
  gap: 5px;
  font-size: var(--spd-font-size-sm);
  font-weight: 600;
  color: var(--spd-p-text-secondary);
}

.sys-form-grid label.wide { grid-column: 1 / -1; }

.sys-error {
  color: var(--spd-p-danger-strong);
  font-size: var(--spd-font-size-sm);
  font-weight: 500;
  margin: 0;
}

/* 权限 checkbox 列表 */
.role-picker { display: grid; gap: 8px; margin-top: 10px; }
.role-picker small { color: var(--spd-p-text-muted); }
.sys-perm-checkboxes {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 220px;
  overflow-y: auto;
  padding: 10px;
  background: var(--spd-p-bg-muted);
  border: 1px solid var(--spd-p-border);
  border-radius: 8px;
}

.sys-perm-checkboxes.wide { grid-column: 1 / -1; }

.sys-perm-checkboxes label {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 5px 8px;
  border-radius: 5px;
  font-size: var(--spd-font-size-base);
  color: var(--spd-p-text-secondary);
  font-weight: 500;
  cursor: pointer;
  transition: background 0.12s;
}

.sys-perm-checkboxes label:hover { background: var(--spd-p-primary-bg); color: var(--spd-p-primary); }
.sys-perm-checkboxes label input[type="checkbox"] { accent-color: var(--spd-p-primary); width: 15px; height: 15px; }

/* 角色 pill / 编码 tag（语义色：角色信息蓝 / 编码中性） */
.sys-tag {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid;
  border-radius: 999px;
  padding: 2px 8px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
  text-align: center;
  max-width: 100%;
  min-width: 0;
  white-space: normal;
  overflow-wrap: anywhere;
}

.sys-tag.is-role {
  color: var(--spd-p-primary);
  background: var(--spd-p-info-bg);
  border-color: var(--spd-p-info-border);
}

.sys-tag.is-code {
  color: var(--spd-p-text-secondary);
  background: var(--spd-p-bg-muted);
  border-color: var(--spd-p-border);
  border-radius: 6px;
  font-family: var(--spd-font-family-mono);
  font-size: var(--spd-font-size-sm);
  word-break: break-word;
}

/* 状态 badge（语义色：启用绿 / 停用红） */
.sys-badge {
  display: inline-flex;
  align-items: center;
  border-radius: 999px;
  padding: 2px 10px;
  font-size: var(--spd-font-size-base);
  font-weight: 600;
}

.sys-badge.is-active {
  color: var(--spd-p-primary-strong);
  background: var(--spd-p-success-bg);
  border: 1px solid var(--spd-p-success);
}

.sys-badge.is-stopped {
  color: var(--spd-p-danger-strong);
  background: var(--spd-p-danger-bg);
  border: 1px solid var(--spd-p-danger-border);
}

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .sys-form-grid { grid-template-columns: 1fr; }
}
@media (max-width: 640px) {
  .sys-page { padding: 12px; }
}
</style>
