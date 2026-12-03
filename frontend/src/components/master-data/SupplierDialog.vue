<script setup lang="ts">
import { ref, watch } from 'vue'
import { FileText, UserRound } from '@lucide/vue'
import { fetchFieldOptions, type FieldOption } from '../../api/fieldOptions'
import BaseModal from '../common/BaseModal.vue'
import SpdButton from '../common/SpdButton.vue'

type SupplierForm = {
  supplierCode: string
  supplierName: string
  creditCode: string
  businessLicenseNo: string
  supplierType: string
  grade: string
  contactName: string
  contactPhone: string
  email: string
  address: string
}

const props = defineProps<{
  open: boolean
  mode: 'create' | 'edit'
  form: SupplierForm
}>()

const emit = defineEmits<{
  close: []
  save: []
}>()

const supplierTypeOptions = ref<FieldOption[]>([])
const supplierGradeOptions = ref<FieldOption[]>([])

function activeOptions(options: FieldOption[], currentValue: string) {
  const active = options.filter((item) => item.status === 1)
  if (currentValue && !active.some((item) => item.optionValue === currentValue)) {
    const retained = options.find((item) => item.optionValue === currentValue)
    if (retained) {
      active.push(retained)
    }
  }
  return active
}

watch(
  () => props.open,
  async (open) => {
    if (!open) return
    try {
      const [types, grades] = await Promise.all([
        fetchFieldOptions('supplier_type'),
        fetchFieldOptions('supplier_grade'),
      ])
      supplierTypeOptions.value = types
      supplierGradeOptions.value = grades
    } catch (err) {
      console.error('供应商下拉选项加载失败', err)
      supplierTypeOptions.value = []
      supplierGradeOptions.value = []
    }
  },
)

function clearCreditCodeValidity(event: Event) {
  const input = event.target as HTMLInputElement
  input.setCustomValidity('')
}

function showCreditCodeValidationMessage(event: Event) {
  const input = event.target as HTMLInputElement
  input.setCustomValidity(
    input.value.trim() ? '统一社会信用代码必须为18位标准代码（大写字母或数字）' : '请输入统一社会信用代码',
  )
}
</script>

<template>
  <BaseModal
    :open="open"
    size="lg"
    :title="mode === 'create' ? '新增供应商' : '修改供应商'"
    subtitle="供应商档案"
    @close="emit('close')"
  >
    <template #body>
      <form class="supplier-form-grid supplier-dialog-form" @submit.prevent="emit('save')">
        <section class="supplier-form-section" aria-labelledby="supplier-basic-heading">
          <div id="supplier-basic-heading" class="supplier-form-section-title">
            <FileText :size="17" aria-hidden="true" />
            基本资料
          </div>
          <label>
            <span>供应商编码</span>
            <input
              v-model.trim="form.supplierCode"
              name="supplierCode"
              autocomplete="off"
              readonly
              :placeholder="mode === 'create' ? '保存后系统自动生成' : undefined"
              aria-readonly="true"
            />
            <small class="supplier-form-hint">
              {{ mode === 'create' ? '系统按 SUP + 日期 + 流水号自动生成' : '编码为稳定业务标识，不可修改' }}
            </small>
          </label>
          <label>
            <span>供应商名称 <b class="required-mark" aria-hidden="true">*</b></span>
            <input
              v-model.trim="form.supplierName"
              name="supplierName"
              autocomplete="organization"
              autofocus
              aria-required="true"
              required
            />
          </label>
          <label class="wide">
            <span>统一社会信用代码 <b class="required-mark" aria-hidden="true">*</b></span>
            <input
              v-model.trim="form.creditCode"
              name="creditCode"
              autocomplete="off"
              minlength="18"
              maxlength="18"
              pattern="[0-9A-HJ-NPQRTUWXY]{18}"
              placeholder="请输入18位统一社会信用代码"
              title="请输入18位标准代码，仅使用大写字母或数字"
              aria-required="true"
              required
              @input="clearCreditCodeValidity"
              @invalid="showCreditCodeValidationMessage"
            />
            <small class="supplier-form-hint">18位标准代码，仅支持大写字母和数字</small>
          </label>
          <label>
            <span>经营许可证号</span>
            <input
              v-model.trim="form.businessLicenseNo"
              name="businessLicenseNo"
              autocomplete="off"
              placeholder="如：沪食药监械经营许20260001号"
            />
          </label>
          <label>
            <span>供应商类型 <b class="required-mark" aria-hidden="true">*</b></span>
            <el-select
              v-model="form.supplierType"
              popper-class="spd-select-popper"
              placeholder="请选择供应商类型"
              aria-label="供应商类型"
            >
              <el-option
                v-for="item in activeOptions(supplierTypeOptions, form.supplierType)"
                :key="item.optionId"
                :label="`${item.optionLabel}${item.status === 1 ? '' : ' · 已停用'}`"
                :value="item.optionValue"
                :disabled="item.status !== 1"
              />
            </el-select>
          </label>
          <label>
            <span>供应商等级</span>
            <el-select
              v-model="form.grade"
              popper-class="spd-select-popper"
              placeholder="请选择供应商等级"
              aria-label="供应商等级"
            >
              <el-option
                v-for="item in activeOptions(supplierGradeOptions, form.grade)"
                :key="item.optionId"
                :label="`${item.optionLabel}${item.status === 1 ? '' : ' · 已停用'}`"
                :value="item.optionValue"
                :disabled="item.status !== 1"
              />
            </el-select>
          </label>
        </section>

        <section class="supplier-form-section" aria-labelledby="supplier-contact-heading">
          <div id="supplier-contact-heading" class="supplier-form-section-title">
            <UserRound :size="17" aria-hidden="true" />
            联系信息
          </div>
          <label>
            <span>联系人 <b class="required-mark" aria-hidden="true">*</b></span>
            <input v-model.trim="form.contactName" name="contactName" autocomplete="name" aria-required="true" required />
          </label>
          <label>
            <span>联系电话 <b class="required-mark" aria-hidden="true">*</b></span>
            <input
              v-model.trim="form.contactPhone"
              name="contactPhone"
              type="tel"
              inputmode="tel"
              autocomplete="tel"
              aria-required="true"
              required
            />
          </label>
          <label class="wide">
            <span>邮箱</span>
            <input v-model.trim="form.email" name="email" type="email" inputmode="email" autocomplete="email" />
          </label>
          <label class="wide">
            <span>联系地址</span>
            <input v-model.trim="form.address" name="address" autocomplete="street-address" />
          </label>
        </section>
      </form>
    </template>

    <template #foot-hint>
      带 <span class="required-mark">*</span> 的字段为必填项，保存后将用于采购、收货与结算业务。
    </template>

    <template #footer>
      <SpdButton label="取消" tone="neutral" @click="emit('close')"></SpdButton>
      <SpdButton tone="primary" type="button" @click="emit('save')">
        {{ mode === 'create' ? '创建供应商' : '保存修改' }}
      </SpdButton>
    </template>
  </BaseModal>
</template>
