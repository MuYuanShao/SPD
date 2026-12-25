import { ref, type ComputedRef, type Ref } from 'vue'
import {
  createManufacturer,
  createSupplier,
  updateManufacturer,
  updateManufacturerStatus,
  updateSupplier,
  updateSupplierStatus,
  type ManufacturerPayload,
  type SupplierPayload
} from '../api/masterData'

interface PartnerMasterDataDeps {
  selectedCodes: Ref<string[]>
  selectedSupplier: ComputedRef<Record<string, unknown> | undefined>
  selectedManufacturer: ComputedRef<Record<string, unknown> | undefined>
  supplierDialogOpen: Ref<boolean>
  supplierDialogMode: Ref<'create' | 'edit'>
  manufacturerDialogOpen: Ref<boolean>
  manufacturerDialogMode: Ref<'create' | 'edit'>
  actionError: Ref<string>
  actionMessage: Ref<string>
  clearActionState: () => void
  loadPage: () => Promise<void>
}

export function usePartnerMasterData(deps: PartnerMasterDataDeps) {
  const supplierForm = ref<SupplierPayload>(emptySupplierForm())
  const manufacturerForm = ref<ManufacturerPayload>(emptyManufacturerForm())

  // 停用确认弹窗状态（供应商 / 厂家共用一份）
  const statusConfirmOpen = ref(false)
  const statusConfirmLoading = ref(false)
  const statusConfirmKind = ref<'supplier' | 'manufacturer'>('supplier')
  const statusConfirmTarget = ref<0 | 1>(0)
  const statusConfirmCodes = ref<string[]>([])

  function openCreateSupplier() {
    deps.clearActionState()
    deps.supplierDialogMode.value = 'create'
    supplierForm.value = emptySupplierForm()
    deps.supplierDialogOpen.value = true
  }

  function openEditSupplier(row = deps.selectedSupplier.value, requireSelected = true) {
    deps.clearActionState()
    if (!row || (requireSelected && deps.selectedCodes.value.length !== 1)) {
      deps.actionError.value = '请选择一条供应商记录后再修改'
      return
    }

    deps.supplierDialogMode.value = 'edit'
    supplierForm.value = {
      supplierCode: String(row.code ?? ''),
      supplierName: String(row.name ?? ''),
      creditCode: String(row.creditCode ?? ''),
      businessLicenseNo: String(row.businessLicenseNo === '-' ? '' : row.businessLicenseNo ?? ''),
      supplierType: String(row.type ?? ''),
      grade: String(row.grade === '-' ? '' : row.grade ?? ''),
      contactName: String(row.contactName ?? ''),
      contactPhone: String(row.contactPhone ?? ''),
      email: String(row.email === '-' ? '' : row.email ?? ''),
      address: String(row.address === '-' ? '' : row.address ?? '')
    }
    deps.supplierDialogOpen.value = true
  }

  async function saveSupplier() {
    deps.clearActionState()
    if (!String(supplierForm.value.supplierType ?? '').trim()) {
      deps.actionError.value = '供应商类型为必填项'
      return
    }
    if (!String(supplierForm.value.supplierName ?? '').trim()) {
      deps.actionError.value = '供应商名称为必填项'
      return
    }
    try {
      if (deps.supplierDialogMode.value === 'create') {
        await createSupplier(supplierForm.value)
        deps.actionMessage.value = '供应商已新增'
      } else {
        await updateSupplier(supplierForm.value.supplierCode, supplierForm.value)
        deps.actionMessage.value = '供应商已修改'
      }
      deps.supplierDialogOpen.value = false
      await deps.loadPage()
    } catch (err) {
      deps.actionError.value = err instanceof Error ? err.message : '供应商保存失败'
    }
  }

  function openStatusConfirm(kind: 'supplier' | 'manufacturer', codes: string[], target: 0 | 1) {
    if (statusConfirmLoading.value) return
    deps.clearActionState()
    if (!codes.length) {
      const label = kind === 'supplier' ? '供应商' : '厂家'
      deps.actionError.value = `请选择需要${target === 1 ? '启用' : '停用'}的${label}`
      return
    }
    statusConfirmKind.value = kind
    statusConfirmTarget.value = target
    statusConfirmCodes.value = [...codes]
    statusConfirmOpen.value = true
  }

  function disableSuppliers(codes = deps.selectedCodes.value) {
    openStatusConfirm('supplier', codes, 0)
  }

  function disableManufacturers(codes = deps.selectedCodes.value) {
    openStatusConfirm('manufacturer', codes, 0)
  }

  async function confirmStatusChange() {
    if (statusConfirmLoading.value || !statusConfirmCodes.value.length) return
    const status = statusConfirmTarget.value
    const action = status === 1 ? '启用' : '停用'
    deps.clearActionState()
    statusConfirmLoading.value = true
    try {
      if (statusConfirmKind.value === 'supplier') {
        const result = await updateSupplierStatus({ supplierCodes: statusConfirmCodes.value, status })
        deps.actionMessage.value = `已${action} ${result.updatedRows} 条供应商`
      } else {
        const result = await updateManufacturerStatus({ manufacturerCodes: statusConfirmCodes.value, status })
        deps.actionMessage.value = `已${action} ${result.updatedRows} 条厂家`
      }
      statusConfirmOpen.value = false
      statusConfirmCodes.value = []
      await deps.loadPage()
    } catch (err) {
      const kindLabel = statusConfirmKind.value === 'supplier' ? '供应商' : '厂家'
      deps.actionError.value = err instanceof Error ? err.message : `${kindLabel}${action}失败`
    } finally {
      statusConfirmLoading.value = false
    }
  }

  function cancelStatusChange() {
    if (statusConfirmLoading.value) return
    statusConfirmOpen.value = false
    statusConfirmCodes.value = []
  }

  function openCreateManufacturer() {
    deps.clearActionState()
    deps.manufacturerDialogMode.value = 'create'
    manufacturerForm.value = emptyManufacturerForm()
    deps.manufacturerDialogOpen.value = true
  }

  function openEditManufacturer(row = deps.selectedManufacturer.value, requireSelected = true) {
    deps.clearActionState()
    if (!row || (requireSelected && deps.selectedCodes.value.length !== 1)) {
      deps.actionError.value = '请选择一条厂家记录后再修改'
      return
    }

    deps.manufacturerDialogMode.value = 'edit'
    manufacturerForm.value = {
      manufacturerCode: String(row.code ?? ''),
      manufacturerName: String(row.name ?? ''),
      creditCode: String(row.creditCode === '-' ? '' : row.creditCode ?? ''),
      licenseNo: String(row.licenseNo === '-' ? '' : row.licenseNo ?? ''),
      contactName: String(row.contactName === '-' ? '' : row.contactName ?? ''),
      contactPhone: String(row.contactPhone === '-' ? '' : row.contactPhone ?? ''),
      address: String(row.address === '-' ? '' : row.address ?? '')
    }
    deps.manufacturerDialogOpen.value = true
  }

  async function saveManufacturer() {
    deps.clearActionState()
    try {
      if (deps.manufacturerDialogMode.value === 'create') {
        await createManufacturer(manufacturerForm.value)
        deps.actionMessage.value = '厂家已新增'
      } else {
        await updateManufacturer(manufacturerForm.value.manufacturerCode, manufacturerForm.value)
        deps.actionMessage.value = '厂家已修改'
      }
      deps.manufacturerDialogOpen.value = false
      await deps.loadPage()
    } catch (err) {
      deps.actionError.value = err instanceof Error ? err.message : '厂家保存失败'
    }
  }


  return {
    supplierForm,
    manufacturerForm,
    openCreateSupplier,
    openEditSupplier,
    saveSupplier,
    disableSuppliers,
    openCreateManufacturer,
    openEditManufacturer,
    saveManufacturer,
    disableManufacturers,
    openStatusConfirm,
    confirmStatusChange,
    cancelStatusChange,
    statusConfirmOpen,
    statusConfirmLoading,
    statusConfirmKind,
    statusConfirmTarget,
    statusConfirmCodes
  }
}

function emptySupplierForm(): SupplierPayload {
  return {
    supplierCode: '',
    supplierName: '',
    creditCode: '',
    businessLicenseNo: '',
    supplierType: '',
    grade: '',
    contactName: '',
    contactPhone: '',
    email: '',
    address: ''
  }
}

function emptyManufacturerForm(): ManufacturerPayload {
  return {
    manufacturerCode: '',
    manufacturerName: '',
    creditCode: '',
    licenseNo: '',
    contactName: '',
    contactPhone: '',
    address: ''
  }
}
