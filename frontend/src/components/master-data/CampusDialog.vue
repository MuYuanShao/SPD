<script setup lang="ts">
import { Landmark, UserRound } from '@lucide/vue'
import type { CampusPayload } from '../../api/masterData'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: CampusPayload
}>()

const emit = defineEmits<{
  close: []
  save: []
}>()
</script>

<template>
  <BaseModal
    :open="open"
    size="md"
    :title="mode === 'create' ? '新增院区' : '编辑院区'"
    subtitle="组织基础档案"
    @close="emit('close')"
  >
    <template #body>
      <form class="supplier-form-grid campus-dialog-form" @submit.prevent="emit('save')">
        <section class="campus-form-section" aria-labelledby="campus-basic-heading">
          <div id="campus-basic-heading" class="campus-form-section-title">
            <Landmark :size="17" aria-hidden="true" />
            院区资料
          </div>
          <label>
            <span>院区编码</span>
            <input
              v-model.trim="form.campusCode"
              name="campusCode"
              autocomplete="off"
              :readonly="mode === 'edit'"
              :disabled="mode === 'create'"
              placeholder="保存后自动生成（XQ 开头）"
              :autofocus="mode === 'edit'"
            />
            <small v-if="mode === 'create'" class="campus-form-hint">编码由系统自动生成，无需填写</small>
            <small v-else class="campus-form-hint">编码为稳定组织标识，编辑时不可修改</small>
          </label>
          <label>
            <span>院区名称 <b class="required-mark" aria-hidden="true">*</b></span>
            <input
              v-model.trim="form.campusName"
              name="campusName"
              autocomplete="organization"
              :autofocus="mode === 'edit'"
              aria-required="true"
              required
            />
          </label>
          <label class="wide">
            <span>院区地址</span>
            <input v-model.trim="form.address" name="address" autocomplete="street-address" />
          </label>
        </section>

        <section class="campus-form-section" aria-labelledby="campus-operation-heading">
          <div id="campus-operation-heading" class="campus-form-section-title">
            <UserRound :size="17" aria-hidden="true" />
            管理信息
          </div>
          <label>
            <span>负责人</span>
            <input v-model.trim="form.managerName" name="managerName" autocomplete="name" />
          </label>
          <label>
            <span>联系电话</span>
            <input
              v-model.trim="form.phone"
              name="phone"
              type="tel"
              inputmode="tel"
              autocomplete="tel"
            />
          </label>

          <label>
            <span>启停状态</span>
            <el-select v-model.number="form.status" name="status" popper-class="spd-select-popper">
              <el-option label="启用" :value="1" />
              <el-option label="停用" :value="0" />
            </el-select>
            <small class="campus-form-hint">停用后不再出现在新增科室和库房的可选项中</small>
          </label>
        </section>
      </form>
    </template>

    <template #foot-hint>
      带 <span class="required-mark">*</span> 的字段为必填项，院区将用于科室和库房归属。
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" @click="emit('close')"></SpdButton>
      <SpdButton tone="primary" type="button" @click="emit('save')">
        {{ mode === 'create' ? '创建院区' : '保存修改' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>
