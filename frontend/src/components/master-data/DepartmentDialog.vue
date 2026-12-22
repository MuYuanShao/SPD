<script setup lang="ts">
import { Landmark, ReceiptText, UserRound } from '@lucide/vue'
import type { CampusOption, DepartmentPayload } from '../../api/masterData'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: DepartmentPayload
  campusOptions: CampusOption[]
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
    :title="mode === 'create' ? '新增科室' : '编辑科室'"
    subtitle="科室组织档案"
    @close="emit('close')"
  >
    <template #body>
      <form class="supplier-form-grid department-dialog-form" @submit.prevent="emit('save')">
        <section class="department-form-section" aria-labelledby="department-basic-heading">
          <div id="department-basic-heading" class="department-form-section-title">
            <Landmark :size="17" aria-hidden="true" />
            组织归属
          </div>
          <label>
            <span>科室编码 <b class="required-mark" aria-hidden="true">*</b></span>
            <input
              v-model.trim="form.deptCode"
              name="deptCode"
              autocomplete="off"
              :readonly="mode === 'edit'"
              :autofocus="mode === 'create'"
              aria-required="true"
              required
            />
            <small v-if="mode === 'edit'" class="department-form-hint">编码为稳定组织标识，编辑时不可修改</small>
          </label>
          <label>
            <span>科室名称 <b class="required-mark" aria-hidden="true">*</b></span>
            <input
              v-model.trim="form.deptName"
              name="deptName"
              autocomplete="organization"
              :autofocus="mode === 'edit'"
              aria-required="true"
              required
            />
          </label>
          <label>
            <span>所属院区</span>
            <el-select v-model.trim="form.campusName" name="campusName" placeholder="请选择院区" clearable popper-class="spd-select-popper">
              <el-option v-for="campus in campusOptions" :key="campus.code" :label="campus.name" :value="campus.name" />
            </el-select>
            <small class="department-form-hint">院区选项来源于启用中的院区档案</small>
          </label>
          <label>
            <span>科室状态</span>
            <el-select v-model.number="form.status" name="status" popper-class="spd-select-popper">
              <el-option label="正常" :value="1" />
              <el-option label="停用" :value="0" />
            </el-select>
          </label>
        </section>

        <section class="department-form-section" aria-labelledby="department-finance-heading">
          <div id="department-finance-heading" class="department-form-section-title">
            <ReceiptText :size="17" aria-hidden="true" />
            财务科室映射
          </div>
          <label>
            <span>财务科室编码</span>
            <input v-model.trim="form.financeDeptCode" name="financeDeptCode" autocomplete="off" />
          </label>
          <label>
            <span>财务科室名称</span>
            <input v-model.trim="form.financeDeptName" name="financeDeptName" autocomplete="off" />
          </label>
        </section>

        <section class="department-form-section" aria-labelledby="department-manager-heading">
          <div id="department-manager-heading" class="department-form-section-title">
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
            <span>显示排序</span>
            <input v-model.number="form.sortOrder" name="sortOrder" type="number" min="0" inputmode="numeric" />
            <small class="department-form-hint">数值越小，在科室选项中越靠前</small>
          </label>
          <label>
            <span>科室地址</span>
            <input v-model.trim="form.address" name="address" autocomplete="street-address" />
          </label>
        </section>
      </form>
    </template>

    <template #foot-hint>
      带 <span class="required-mark">*</span> 的字段为必填项，院区和财务映射会影响后续业务归属。
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" @click="emit('close')"></SpdButton>
      <SpdButton tone="primary" type="button" @click="emit('save')">
        {{ mode === 'create' ? '创建科室' : '保存修改' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>
