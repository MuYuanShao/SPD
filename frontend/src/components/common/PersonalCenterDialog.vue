<script setup lang="ts">
/**
 * PersonalCenterDialog — 个人中心（修改密码）
 *
 * 挂在顶部导航栏的用户下拉菜单中，供当前登录用户自助修改初始密码。
 * 走 /auth/password 接口：需校验原密码，新密码与确认密码必须一致。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { KeyRound, ShieldCheck } from '@lucide/vue'
import BaseModal from './BaseModal.vue'
import { changeOwnPassword } from '../../api/foundation'
import { useAuthStore } from '../../stores/auth'

const props = defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'saved'): void }>()

const auth = useAuthStore()
const oldPassword = ref('')
const newPassword = ref('')
const confirmPassword = ref('')
const submitting = ref(false)
const errorMessage = ref('')

const accountName = computed(() => auth.currentUser?.realName || auth.username || '-')
const accountUsername = computed(() => auth.currentUser?.username || '-')
const accountDept = computed(() => auth.currentUser?.deptId ? `科室编号 ${auth.currentUser.deptId}` : '未分配科室')

/** 新密码强度提示：长度、大小写字母、数字、符号。 */
const passwordChecks = computed(() => [
  { label: '至少 8 位', passed: newPassword.value.length >= 8 },
  { label: '包含字母', passed: /[A-Za-z]/.test(newPassword.value) },
  { label: '包含数字', passed: /\d/.test(newPassword.value) },
])

const canSubmit = computed(() =>
  Boolean(oldPassword.value.trim())
  && newPassword.value.length >= 8
  && newPassword.value === confirmPassword.value
  && newPassword.value !== oldPassword.value
  && !submitting.value,
)

function resetForm() {
  oldPassword.value = ''
  newPassword.value = ''
  confirmPassword.value = ''
  errorMessage.value = ''
}

function close() {
  resetForm()
  emit('close')
}

async function submit() {
  if (!canSubmit.value) return
  submitting.value = true
  errorMessage.value = ''
  try {
    await changeOwnPassword({
      oldPassword: oldPassword.value,
      newPassword: newPassword.value,
      confirmPassword: confirmPassword.value,
    })
    ElMessage.success('密码修改成功，请牢记新密码')
    emit('saved')
    close()
  } catch (error: any) {
    errorMessage.value = error?.message || '密码修改失败，请稍后重试'
  } finally {
    submitting.value = false
  }
}

watch(() => props.open, (open) => {
  if (!open) resetForm()
})
</script>

<template>
  <BaseModal
    :open="open"
    width="520px"
    :body-max-height="'76vh'"
    title="个人中心"
    subtitle="维护当前登录账号信息与登录密码"
    :loading="submitting"
    @close="close"
  >
    <template #body>
      <div class="pc-body">
        <section class="pc-profile">
          <div class="pc-avatar">{{ accountName.slice(0, 1) }}</div>
          <div class="pc-profile-fields">
            <div class="pc-profile-row">
              <span>真实姓名</span>
              <strong>{{ accountName }}</strong>
            </div>
            <div class="pc-profile-row">
              <span>登录账号</span>
              <strong>{{ accountUsername }}</strong>
            </div>
            <div class="pc-profile-row">
              <span>所属科室</span>
              <strong>{{ accountDept }}</strong>
            </div>
          </div>
        </section>

        <section class="pc-section">
          <h4><KeyRound :size="14" /> 修改登录密码</h4>
          <div class="spd-modal-form pc-form">
            <label>
              <span>原密码</span>
              <el-input v-model="oldPassword" type="password" autocomplete="current-password" placeholder="请输入当前使用的密码" aria-label="原密码" />
            </label>
            <label>
              <span>新密码</span>
              <el-input v-model="newPassword" type="password" autocomplete="new-password" placeholder="请输入新的登录密码" aria-label="新密码" />
            </label>
            <label>
              <span>确认新密码</span>
              <el-input v-model="confirmPassword" type="password" autocomplete="new-password" placeholder="请再次输入新密码" aria-label="确认新密码" />
            </label>
          </div>

          <ul class="pc-checks">
            <li v-for="item in passwordChecks" :key="item.label" :class="{ 'is-passed': item.passed }">
              <ShieldCheck :size="12" /> {{ item.label }}
            </li>
          </ul>

          <p v-if="confirmPassword && newPassword !== confirmPassword" class="pc-error">两次输入的新密码不一致</p>
          <p v-if="errorMessage" class="pc-error">{{ errorMessage }}</p>
        </section>
      </div>
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" @click="close"></SpdButton>
      <SpdButton label="确认修改" tone="primary" :disabled="!canSubmit || submitting" :loading="submitting" @click="submit"></SpdButton>
    </template>
  </BaseModal>
</template>

<style scoped>
/* ============================================================
   个人中心弹窗（内容层）
   ------------------------------------------------------------
   外壳（遮罩 / 头部 / 底部操作条）由 BaseModal 统一提供，
   这里只描述**内容层**的补充样式。
   ============================================================ */
.pc-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.pc-profile {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 14px;
  border: 1px solid var(--spd-p-border);
  border-radius: 10px;
  background: var(--spd-p-bg-muted);
}

.pc-avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 50%;
  background: linear-gradient(180deg, var(--spd-p-border) 0%, var(--spd-p-info-border) 100%);
  border: 1px solid var(--spd-p-info-border);
  color: var(--spd-p-info-strong);
  font-size: var(--spd-font-size-lg);
  font-weight: 700;
  flex-shrink: 0;
}

.pc-profile-fields { display: grid; gap: 4px; min-width: 0; flex: 1; }
.pc-profile-row { display: flex; align-items: baseline; gap: 8px; font-size: var(--spd-font-size-base); }
.pc-profile-row span { color: var(--spd-p-text-secondary); min-width: 62px; }
.pc-profile-row strong { color: var(--spd-p-text); font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.pc-section { display: grid; gap: 10px; }
.pc-section h4 {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: var(--spd-font-size-sm);
  font-weight: 700;
  color: var(--spd-p-text-secondary);
}

.pc-form { display: grid; gap: 10px; }

.pc-checks { display: flex; flex-wrap: wrap; gap: 6px; margin: 0; padding: 0; list-style: none; }
.pc-checks li {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid var(--spd-p-border);
  background: var(--spd-p-bg-muted);
  color: var(--spd-p-text-muted);
  font-size: var(--spd-font-size-xs);
}
.pc-checks li.is-passed { color: var(--spd-p-success-strong); border-color: var(--spd-p-success); background: var(--spd-p-primary-bg); }

.pc-error { margin: 0; color: var(--spd-p-danger-strong); font-size: var(--spd-font-size-sm); font-weight: 500; }
</style>
