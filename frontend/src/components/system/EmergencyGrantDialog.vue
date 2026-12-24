<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { decideEmergencyGrant, fetchGrantRegister, requestEmergencyGrant,
  type EmergencyGrant, type GrantRegister } from '../../api/emergencyGrants'
import { useAuthStore } from '../../stores/auth'
import { useNotify } from '../../composables/useNotify'
import BaseModal from '../common/BaseModal.vue'
import BaseConfirmModal from '../common/BaseConfirmModal.vue'
import SpdButton from '../common/SpdButton.vue'

const auth = useAuthStore()
const notify = useNotify()
const labels = { pending: '待审批', active: '已生效', rejected: '已驳回', revoked: '已撤销', expired: '已到期' }
const actions = { approve: '批准授权', reject: '驳回申请', revoke: '撤销授权' }
const open = ref(false)
const busy = ref(false)
const confirmOpen = ref(false)
const pending = ref<{ row: EmergencyGrant; action: keyof typeof actions }>()
const register = ref<GrantRegister>()
const roles = computed(() => register.value?.roles.filter(role => role.duty === 'business') ?? [])
const defaults = () => ({ userId: 0, roleId: 0, minutes: 30, reason: '' })
const form = reactive(defaults())

function canReview(row: EmergencyGrant) {
  const user = auth.currentUser
  return user && user.userId !== Number(row.requesterId) && user.userId !== Number(row.userId)
    && user.username !== row.username && row.status === 'pending'
}
async function run(operation: () => Promise<GrantRegister>, success?: string) {
  if (busy.value || !auth.hasPermission('user:assign-role')) return
  busy.value = true
  try {
    register.value = await operation()
    if (success) notify.success(success)
  } catch (error) {
    notify.error(error instanceof Error ? error.message : '操作失败，请刷新后重试')
  } finally {
    busy.value = false
    confirmOpen.value = false
    pending.value = undefined
  }
}
function show() {
  register.value = undefined
  Object.assign(form, defaults())
  open.value = true
  void run(fetchGrantRegister)
}
function apply() {
  if (!form.userId || !form.roleId || !form.reason.trim()) return notify.warning('请选择用户和业务角色并填写申请原因')
  if (!Number.isInteger(form.minutes) || form.minutes < 1 || form.minutes > 1440)
    return notify.warning('授权时长须为 1 至 1440 分钟的整数')
  const payload = { ...form, reason: form.reason.trim() }
  void run(async () => {
    const result = await requestEmergencyGrant(payload)
    Object.assign(form, defaults())
    return result
  }, '已提交紧急授权申请')
}
function ask(row: EmergencyGrant, action: keyof typeof actions) {
  pending.value = { row, action }
  confirmOpen.value = true
}
function confirm() {
  if (!pending.value) return
  const { row, action } = pending.value
  void run(() => decideEmergencyGrant(row.grantId, action), actions[action] + '成功')
}
</script>

<template>
  <SpdButton label="岗位冲突与紧急授权" tone="neutral" @click="show" />
  <BaseModal :open="open" title="岗位冲突与紧急授权" width="1100px" :close-on-overlay="false"
    @close="!busy && !confirmOpen && (open = false)">
    <template #body>
      <div class="grant-panel" v-if="register">
        <strong>岗位冲突清单（{{ register.conflicts.length }}）</strong>
        <div class="grant-scroll" v-if="register.conflicts.length">
          <table class="spd-modal-table">
            <thead><tr><th>用户</th><th>冲突角色</th></tr></thead>
            <tbody><tr v-for="row in register.conflicts" :key="row.userId">
              <td>{{ row.username }}</td><td>{{ Array.isArray(row.roleNames) ? row.roleNames.join('、') : row.roleNames }}</td>
            </tr></tbody>
          </table>
        </div>
        <strong>申请紧急授权 · 仅限业务角色，申请人和受益人不能审批</strong>
        <form class="grant-form" @submit.prevent="apply">
          <label>受益人<select class="md-input" v-model.number="form.userId" :disabled="busy">
            <option :value="0">请选择用户</option>
            <option v-for="u in register.users" :value="u.userId" :key="u.userId">{{ u.username }}</option>
          </select></label>
          <label>业务角色<select class="md-input" v-model.number="form.roleId" :disabled="busy">
            <option :value="0">请选择角色</option>
            <option v-for="r in roles" :value="r.roleId" :key="r.roleId">{{ r.roleName }}</option>
          </select></label>
          <label>时长（分钟）<input v-model.number="form.minutes" class="md-input" type="number" min="1" max="1440" required :disabled="busy" /></label>
          <label>申请原因<input v-model="form.reason" class="md-input" maxlength="500" required :disabled="busy" /></label>
          <SpdButton label="提交申请" tone="primary" type="submit" :disabled="busy" />
        </form>
        <strong>授权记录</strong>
        <div class="grant-scroll">
          <table class="spd-modal-table">
            <thead><tr><th>受益人</th><th>业务角色</th><th>申请人</th><th>原因</th><th>分钟</th><th>到期时间</th><th>状态</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="row in register.grants" :key="row.grantId">
                <td>{{ row.username }}</td><td>{{ row.roleName }}</td><td>{{ row.requesterName || row.requesterId }}</td><td>{{ row.reason }}</td>
                <td>{{ row.minutes }}</td><td>{{ row.expiresAt || '—' }}</td><td>{{ labels[row.status] }}</td>
                <td>
                  <template v-if="canReview(row)">
                    <SpdButton label="批准" :disabled="busy" @click="ask(row, 'approve')" />
                    <SpdButton label="驳回" :disabled="busy" @click="ask(row, 'reject')" />
                  </template>
                  <SpdButton v-else-if="row.status === 'active'" label="撤销" :disabled="busy" @click="ask(row, 'revoke')" />
                  <span v-else>—</span>
                </td>
              </tr>
              <tr v-if="!register.grants.length"><td colspan="8">暂无授权记录</td></tr>
            </tbody>
          </table>
        </div>
      </div>
      <span v-else>{{ busy ? '加载中…' : '未能加载授权信息，请刷新重试' }}</span>
    </template>
    <template #footer>
      <SpdButton label="刷新记录" :disabled="busy" @click="run(fetchGrantRegister)" />
      <SpdButton label="关闭" :disabled="busy || confirmOpen" @click="open = false" />
    </template>
  </BaseModal>
  <BaseConfirmModal v-if="pending" v-model:open="confirmOpen" :title="actions[pending.action]"
    :description="pending.row.username + ' · ' + pending.row.roleName + ' · ' + pending.row.minutes + ' 分钟\n' + pending.row.reason"
    :loading="busy" confirm-text="确认执行" @confirm="confirm" />
</template>

<style scoped>
.grant-panel { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; }
.grant-form { display: flex; align-items: flex-end; gap: 10px; flex-wrap: wrap; }
.grant-form label { display: grid; gap: 6px; flex: 1 1 140px; }
.grant-form .md-input { min-width: 0; width: 100%; }
.grant-scroll { overflow: auto; max-height: 240px; }
.grant-scroll table { width: 100%; }
.grant-scroll td { overflow-wrap: anywhere; }
</style>
