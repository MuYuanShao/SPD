import { computed, onActivated, onDeactivated, onMounted, onUnmounted, ref, watch, type Ref } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { useCatalogApprovalRefreshStore } from '../stores/catalogApprovalRefresh'
import { useAuthStore } from '../stores/auth'
import { csvCell, downloadCsvContent } from '../utils/downloadCsv'
import { catalogAdditionalColumns, displayCatalogAdditionalField } from '../config/catalogAdditionalFields'
import {
  batchUpdateHospitalProducts,
  createHospitalProduct,
  exportAllHospitalProducts,
  fetchHospitalProductDetail,
  fetchHospitalProductPartnerOptions,
  stopHospitalProductPurchase,
  submitHospitalProducts,
  updateHospitalProduct,
  updateHospitalProductStatus,
  type ProductCreatePayload,
  type PartnerOption,
} from '../api/masterData'

type ProductDialogMode = 'create' | 'edit'

/**
 * 医院目录导出的列顺序与中文表头。
 *
 * 与 `ProductService.hospitalProducts` 返回的字段一一对应，
 * 保证导出文件与列表展示的字段一致（导出的价格保留原始数值，不做展示格式化）。
 */
const HOSPITAL_EXPORT_COLUMNS: Array<{ prop: string; label: string }> = [
  { prop: 'code', label: '商品编码' },
  { prop: 'name', label: '商品名称' },
  { prop: 'genericName', label: '商品通用名' },
  { prop: 'aliasName', label: '商品别名' },
  { prop: 'spec', label: '规格型号' },
  { prop: 'brand', label: '品牌' },
  { prop: 'manufacturer', label: '厂家' },
  { prop: 'supplier', label: '供应商' },
  { prop: 'registrationNo', label: '注册证号' },
  { prop: 'contractCode', label: '合同编码' },
  { prop: 'firstCategory', label: '一级分类' },
  { prop: 'secondCategory', label: '二级分类' },
  { prop: 'thirdCategory', label: '三级分类' },
  { prop: 'quotaManaged', label: '是否定数管理' },
  { prop: 'volumeBased', label: '是否带量' },
  { prop: 'centralized', label: '是否集采' },
  { prop: 'domestic', label: '是否国产' },
  { prop: 'chargeable', label: '是否收费' },
  { prop: 'keyMonitored', label: '重点监控' },
  { prop: 'tenderSubCode', label: '招采子编码' },
  { prop: 'unit', label: '单位' },
  { prop: 'price', label: '采购价' },
  { prop: 'status', label: '状态' },
  { prop: 'purchaseStopped', label: '停采状态' },
  { prop: 'purchaseStoppedAt', label: '停采时间' },
  { prop: 'createTime', label: '创建时间' },
  { prop: 'updateTime', label: '修改时间' }
]

function emptyProductForm(cleared = false): ProductCreatePayload {
  if (cleared) {
    return {
      productCode: '', productName: '', genericName: '', additionalFields: undefined, aliasName: '',
      specModel: '', brand: '', manufacturerName: '', supplierName: '', unit: '', purchasePrice: '',
      retailPrice: null, minPurchaseQty: '', purchaseUnit: '', conversionRate: '', purchasePackageQty: null,
      udiCode: '', registrationNo: '', registrationExpireDate: '', productionLicenseNo: '', businessLicenseNo: '',
      volumeBased: false, centralizedProcurement: false, domestic: true, contractCode: '', firstCategory: '',
      secondCategory: '', thirdCategory: '', chargeable: true, tenderSubCode: '', highValue: false,
      coldChain: false, quotaManaged: false, keyMonitored: false, storageCondition: ''
    }
  }
  return {
    productCode: '',
    productName: '',
    genericName: '',
    additionalFields: undefined,
    aliasName: '',
    specModel: '',
    brand: '',
    manufacturerName: '',
    supplierName: '',
    unit: '支',
    purchasePrice: '',
    retailPrice: null,
    minPurchaseQty: 1,
    purchaseUnit: '包',
    conversionRate: 1,
    purchasePackageQty: 1,
    udiCode: '',
    registrationNo: '',
    registrationExpireDate: '',
    productionLicenseNo: '',
    businessLicenseNo: '',
    volumeBased: false,
    centralizedProcurement: false,
    domestic: true,
    contractCode: '',
    firstCategory: '',
    secondCategory: '',
    thirdCategory: '',
    chargeable: true,
    tenderSubCode: '',
    highValue: false,
    coldChain: false,
    quotaManaged: false,
    keyMonitored: false,
    storageCondition: '常温'
  }
}

function exampleProductForm(firstManufacturer?: PartnerOption, firstSupplier?: PartnerOption): ProductCreatePayload {
  const form = emptyProductForm()
  form.productCode = ''
  form.productName = '一次性使用无菌注射器'
  form.genericName = '一次性使用无菌注射器'
  form.aliasName = '无菌注射器'
  form.specModel = '5ml 带针'
  form.brand = '示例品牌'
  if (firstManufacturer) form.manufacturerName = firstManufacturer.name
  if (firstSupplier) form.supplierName = firstSupplier.name
  form.unit = '支'
  form.purchasePrice = 0.85
  form.retailPrice = 1.20
  form.minPurchaseQty = 100
  form.purchaseUnit = '包'
  form.conversionRate = 100
  form.purchasePackageQty = 1000
  form.udiCode = '06971234567890'
  form.registrationNo = '国械注准20250000001'
  form.registrationExpireDate = '2030-12-31'
  form.productionLicenseNo = firstManufacturer?.licenseNo ?? ''
  form.businessLicenseNo = firstSupplier?.businessLicenseNo ?? ''
  form.volumeBased = false
  form.centralizedProcurement = false
  form.domestic = true
  form.contractCode = 'HT2026-001'
  form.firstCategory = '医疗耗材'
  form.secondCategory = '注射穿刺类'
  form.thirdCategory = '注射器'
  form.chargeable = true
  form.tenderSubCode = 'ZC2026-001'
  form.highValue = false
  form.coldChain = false
  form.quotaManaged = false
  form.keyMonitored = false
  form.storageCondition = '常温'
  // 附加字段示例：只填常用示例项，其余保持为空便于用户看清哪些是可选
  form.additionalFields = {
    materialCategory: '注射类耗材',
    hisProductCode: 'HIS-SYR-5ML',
    financeCategory1: '低值耗材',
    settlementTerm: '月结',
    productRemark: '示例数据，提交前请按实际商品修改'
  }
  return form
}

function emptyBatchProductForm() {
  return {
    volumeBased: '',
    domestic: '',
    purchasePrice: '',
    unit: '',
    registrationNo: '',
    contractCode: '',
    firstCategory: '',
    secondCategory: '',
    thirdCategory: '',
    chargeable: ''
  }
}

function normalizeProductNumber(value: string | number | null) {
  if (value === '' || value === null) return null
  return Number(value)
}

export function useHospitalProductManagement(options: {
  selectedCodes: Ref<string[]>
  productDialogOpen: Ref<boolean>
  batchProductDialogOpen: Ref<boolean>
  actionError: Ref<string>
  actionMessage: Ref<string>
  queryParams: Ref<Record<string, string>>
  clearActionState: () => void
  loadPage: () => Promise<void>
}) {
  const route = useRoute()
  const router = useRouter()
  const auth = useAuthStore()
  const refreshStore = useCatalogApprovalRefreshStore()
  const productSaving = ref(false)
  const batchProductSaving = ref(false)
  const productOpening = ref(false)
  const stopPurchaseOpen = ref(false)
  const stopPurchaseLoading = ref(false)
  const stopPurchaseTarget = ref({ code: '', name: '', supplier: '' })
  const stopPurchaseError = ref('')
  const submittedApplicationNo = ref('')
  let productDialogMode: ProductDialogMode = 'create'
  const isCreateProductDialog = ref(true)
  let active = true
  let openRequest = 0
  let productSnapshot = ''
  let batchSnapshot = ''
  let batchCodes: string[] = []
  let originalQuotaManaged = false
  const busy = computed(() => productSaving.value || batchProductSaving.value || stopPurchaseLoading.value)
  const dirty = computed(() =>
    (options.productDialogOpen.value && productSnapshot !== JSON.stringify(productForm.value)) ||
    (options.batchProductDialogOpen.value && batchSnapshot !== JSON.stringify(batchProductForm.value)))

  function canLeave() {
    if (busy.value) return false
    return !dirty.value || window.confirm('有未保存的修改，确定要离开吗？')
  }
  async function clearEditorQuery() {
    if (route.name !== 'master-data-list' || route.params.code !== 'hospital-product-catalog') return
    const { editProduct, productAction, codes, ...query } = route.query
    if (editProduct || productAction) await router.replace({ query })
  }
  function closeProductDialog() {
    if (!canLeave()) return
    options.productDialogOpen.value = false
    void clearEditorQuery()
  }
  function closeBatchProductDialog() {
    if (!canLeave()) return
    options.batchProductDialogOpen.value = false
    void clearEditorQuery()
  }
  onBeforeRouteLeave(canLeave)
  onBeforeRouteUpdate((to, from) => {
    if (to.params.code !== from.params.code || to.params.productCode !== from.params.productCode) {
      if (!canLeave()) return false
      stopPurchaseOpen.value = false
      openRequest++
      productOpening.value = false
      options.productDialogOpen.value = false
      options.batchProductDialogOpen.value = false
    }
  })
  function beforeUnload(event: BeforeUnloadEvent) {
    if (active && (dirty.value || busy.value)) event.preventDefault()
  }
  onMounted(() => window.addEventListener('beforeunload', beforeUnload))
  onUnmounted(() => window.removeEventListener('beforeunload', beforeUnload))
  onDeactivated(() => {
    active = false
    stopPurchaseOpen.value = false
    openRequest++
    productOpening.value = false
    options.productDialogOpen.value = false
    options.batchProductDialogOpen.value = false
  })
  async function openFromRoute() {
    if (!active || route.name !== 'master-data-list' || route.params.code !== 'hospital-product-catalog') return
    if (!auth.canWrite('hospital-product-catalog')) return
    if (typeof route.query.editProduct === 'string' && route.query.editProduct.trim()) {
      const { editProduct, ...query } = route.query
      await router.replace({ name: 'hospital-product-edit', params: { productCode: editProduct }, query })
    } else if (route.query.productAction === 'new') await openCreateProduct()
    else if (route.query.productAction === 'batch') {
      options.selectedCodes.value = String(route.query.codes ?? '').split(',').map(code => code.trim()).filter(Boolean)
      batchEditSelectedProducts()
    }
  }
  onActivated(() => { active = true; void openFromRoute() })
  watch(() => [route.query.editProduct, route.query.productAction, route.query.codes], () => { void openFromRoute() })

  const productForm = ref<ProductCreatePayload>(emptyProductForm())
  const batchProductForm = ref(emptyBatchProductForm())
  const manufacturerOptions = ref<PartnerOption[]>([])
  const supplierOptions = ref<PartnerOption[]>([])
  const productStatusConfirmOpen = ref(false)
  const productStatusConfirmLoading = ref(false)
  const productStatusConfirmCodes = ref<string[]>([])
  const productStatusConfirmCount = ref(0)
  const productStatusAction = ref<0 | 1>(0)
  const productStatusError = ref('')

  async function loadPartnerOptions() {
    const partnerOptions = await fetchHospitalProductPartnerOptions()
    manufacturerOptions.value = partnerOptions.manufacturers
    supplierOptions.value = partnerOptions.suppliers
  }

  function fillProductForm(detail: Awaited<ReturnType<typeof fetchHospitalProductDetail>>) {
    productForm.value = {
      productCode: detail.productCode,
      productName: detail.productName,
      genericName: detail.genericName ?? '',
      additionalFields: detail.additionalFields,
      aliasName: detail.aliasName ?? '',
      specModel: detail.specModel,
      brand: detail.brand === '-' ? '' : detail.brand,
      manufacturerName: detail.manufacturerName === '-' ? '' : detail.manufacturerName,
      supplierName: detail.supplierName === '-' ? '' : detail.supplierName,
      unit: detail.unit,
      purchasePrice: detail.purchasePrice,
      retailPrice: detail.retailPrice,
      minPurchaseQty: detail.minPurchaseQty,
      purchaseUnit: detail.purchaseUnit === '-' ? '' : detail.purchaseUnit,
      conversionRate: detail.conversionRate,
      purchasePackageQty: detail.purchasePackageQty,
      udiCode: detail.udiCode === '-' ? '' : detail.udiCode,
      registrationNo: detail.registrationNo === '-' ? '' : detail.registrationNo,
      registrationExpireDate: detail.registrationExpireDate === '-' ? '' : detail.registrationExpireDate,
      productionLicenseNo: detail.productionLicenseNo === '-' ? '' : detail.productionLicenseNo,
      businessLicenseNo: detail.businessLicenseNo === '-' ? '' : detail.businessLicenseNo,
      volumeBased: detail.volumeBased,
      centralizedProcurement: detail.centralizedProcurement,
      domestic: detail.domestic,
      contractCode: detail.contractCode === '-' ? '' : detail.contractCode,
      firstCategory: detail.firstCategory === '-' ? '' : detail.firstCategory,
      secondCategory: detail.secondCategory === '-' ? '' : detail.secondCategory,
      thirdCategory: detail.thirdCategory === '-' ? '' : detail.thirdCategory,
      chargeable: detail.chargeable,
      tenderSubCode: detail.tenderSubCode === '-' ? '' : detail.tenderSubCode,
      highValue: detail.highValue,
      coldChain: detail.coldChain,
      quotaManaged: detail.quotaManaged,
      keyMonitored: detail.keyMonitored,
      storageCondition: detail.storageCondition === '-' ? '' : detail.storageCondition
    }
  }

  async function openCreateProduct() {
    if (busy.value || productOpening.value || !canLeave()) return
    const request = ++openRequest
    productOpening.value = true
    options.clearActionState()
    try {
      await loadPartnerOptions()
      if (!active || request !== openRequest) return
      productDialogMode = 'create'
      isCreateProductDialog.value = true
      productForm.value = emptyProductForm()
      originalQuotaManaged = false
      productSnapshot = JSON.stringify(productForm.value)
      options.productDialogOpen.value = true
    } catch (err) {
      if (active && request === openRequest) options.actionError.value = err instanceof Error ? err.message : '厂家和供应商选项加载失败'
    } finally {
      if (request === openRequest) productOpening.value = false
    }
  }

  async function openEditProduct(rowCode: string) {
    if (busy.value || productOpening.value || !canLeave() || !rowCode) return
    options.clearActionState()
    const request = ++openRequest
    productOpening.value = true
    try {
      const [detail] = await Promise.all([fetchHospitalProductDetail(rowCode), loadPartnerOptions()])
      if (!active || request !== openRequest) return
      productDialogMode = 'edit'
      isCreateProductDialog.value = false
      fillProductForm(detail)
      originalQuotaManaged = detail.quotaManaged
      productSnapshot = JSON.stringify(productForm.value)
      options.productDialogOpen.value = true
    } catch (err) {
      if (active && request === openRequest) options.actionError.value = err instanceof Error ? err.message : '商品信息加载失败'
    } finally {
      if (request === openRequest) productOpening.value = false
    }
  }

  function fillExampleProduct() {
    if (busy.value || productDialogMode !== 'create' || !options.productDialogOpen.value) return
    const manufacturer = manufacturerOptions.value.find(option => option.status === 1)
    const supplier = supplierOptions.value.find(option => option.status === 1)
    productForm.value = exampleProductForm(manufacturer, supplier)
    originalQuotaManaged = false
    options.actionMessage.value = '已填写示例数据，请按实际商品修改后保存'
  }

  function clearProductForm() {
    if (busy.value || productDialogMode !== 'create' || !options.productDialogOpen.value) return
    productForm.value = emptyProductForm(true)
    originalQuotaManaged = false
    options.actionMessage.value = '已清空新增商品表单'
  }

  async function saveProduct() {
    if (busy.value || !options.productDialogOpen.value) return
    options.clearActionState()
    const form = productForm.value
    if (!form.productName.trim() || !form.specModel.trim() || !form.unit.trim()) {
      options.actionError.value = '商品名称、规格型号、单位为必填项'
      return
    }
    if (form.quotaManaged && (form.highValue || form.coldChain)) {
      options.actionError.value = '高值耗材或冷链耗材不能设置为定数管理'
      return
    }

    if (productDialogMode === 'edit' && originalQuotaManaged && !form.quotaManaged &&
        !window.confirm('是否定数管理改为“否”后，将禁止后续新增定数包业务，历史已打包库存继续流转。确认提交审批吗？')) return
    productSaving.value = true
    const payload = {
      ...form,
      purchasePrice: normalizeProductNumber(form.purchasePrice) ?? 0,
      retailPrice: normalizeProductNumber(form.retailPrice),
      minPurchaseQty: normalizeProductNumber(form.minPurchaseQty) ?? 1,
      conversionRate: normalizeProductNumber(form.conversionRate) ?? 1,
      purchasePackageQty: normalizeProductNumber(form.purchasePackageQty) ?? 1
    }

    try {
      const result =
        productDialogMode === 'edit'
          ? await updateHospitalProduct(form.productCode, payload)
          : await createHospitalProduct(payload)
      submittedApplicationNo.value = result.applicationNo
      refreshStore.changed()
      options.actionMessage.value = `已生成审批单 ${result.applicationNo}，最终审批通过后生效`
      options.productDialogOpen.value = false
      await clearEditorQuery()
    } catch (err) {
      options.actionError.value = err instanceof Error ? err.message : '保存商品失败'
    } finally {
      productSaving.value = false
    }
  }

  function batchEditSelectedProducts() {
    if (busy.value || !canLeave()) return
    options.clearActionState()
    if (!options.selectedCodes.value.length) {
      options.actionError.value = '请选择需要批量修改的商品'
      return
    }

    batchCodes = [...options.selectedCodes.value]
    batchProductForm.value = emptyBatchProductForm()
    batchSnapshot = JSON.stringify(batchProductForm.value)
    options.batchProductDialogOpen.value = true
  }

  async function saveBatchProductEdit() {
    if (busy.value || !options.batchProductDialogOpen.value) return
    options.clearActionState()
    const hasValue = Object.values(batchProductForm.value).some((value) => String(value).trim() !== '')
    if (!hasValue) {
      options.actionError.value = '请至少填写一个批量修改字段'
      return
    }
    batchProductSaving.value = true
    try {
      const result = await batchUpdateHospitalProducts({
        productCodes: batchCodes,
        ...batchProductForm.value,
        purchasePrice: batchProductForm.value.purchasePrice === '' ? null : Number(batchProductForm.value.purchasePrice)
      })
      if (result.updatedRows > 0) refreshStore.changed()
      options.actionMessage.value = `已生成 ${result.updatedRows} 条批量修改审批单，最终审批通过后生效`
      options.batchProductDialogOpen.value = false
      options.selectedCodes.value = []
      await clearEditorQuery()
    } catch (err) {
      options.actionError.value = err instanceof Error ? err.message : '批量修改失败'
    } finally {
      batchProductSaving.value = false
    }
  }

  function purchaseStopLabel(value: unknown) {
    if (value === true || value === 1) return '已停采'
    if (value === false || value === 0) return '未停采'
    return '—'
  }

  function canStopPurchase(row: Record<string, unknown>) {
    return auth.canWrite('hospital-product-catalog') && !!row.code && row.status === '启用' &&
      (row.purchaseStopped === false || row.purchaseStopped === 0)
  }

  function prepareStopPurchase(row: Record<string, unknown>) {
    if (stopPurchaseLoading.value || !canStopPurchase(row)) return
    options.clearActionState()
    stopPurchaseError.value = ''
    stopPurchaseTarget.value = { code: String(row.code), name: String(row.name ?? ''), supplier: String(row.supplier ?? '') }
    stopPurchaseOpen.value = true
  }

  async function confirmStopPurchase() {
    if (!stopPurchaseOpen.value || stopPurchaseLoading.value || !auth.canWrite('hospital-product-catalog')) return
    stopPurchaseError.value = ''
    stopPurchaseLoading.value = true
    try {
      const result = await stopHospitalProductPurchase(stopPurchaseTarget.value.code)
      stopPurchaseOpen.value = false
      await options.loadPage()
      options.actionMessage.value = result.disabled
        ? '已停止采购，库存已清零且无在途订单，商品已自动停用'
        : '已停止采购，剩余库存可继续流转和消耗'
    } catch (err) {
      stopPurchaseError.value = err instanceof Error ? err.message : '停止采购失败，请核对商品状态'
    } finally {
      stopPurchaseLoading.value = false
    }
  }

  function prepareProductStatus(productCodes: string[], status: 0 | 1) {
    options.clearActionState()
    if (!productCodes.length) {
      options.actionError.value = status === 1 ? '请选择需要启用的商品' : '请选择需要停用的商品'
      return
    }
    productStatusAction.value = status
    productStatusError.value = ''
    productStatusConfirmOpen.value = true
    productStatusConfirmCount.value = productCodes.length
    productStatusConfirmCodes.value = [...productCodes]
  }

  function disableProducts(productCodes = options.selectedCodes.value) {
    prepareProductStatus(productCodes, 0)
  }

  function enableProducts(productCodes: string[]) {
    prepareProductStatus(productCodes, 1)
  }

  async function confirmProductStatusChange() {
    if (productStatusConfirmLoading.value) return
    const productCodes = productStatusConfirmCodes.value
    productStatusError.value = ''
    productStatusConfirmLoading.value = true
    try {
      await updateHospitalProductStatus({ productCodes, status: productStatusAction.value })
      productStatusConfirmOpen.value = false
      productStatusConfirmCodes.value = []
      await options.loadPage()
      options.actionMessage.value = '已提交商品状态变更申请，审批通过后生效'
    } catch (err) {
      productStatusError.value = err instanceof Error ? err.message : '商品状态变更提交失败'
    } finally {
      productStatusConfirmLoading.value = false
    }
  }

  function cancelProductStatusChange() {
    if (productStatusConfirmLoading.value) return
    productStatusConfirmOpen.value = false
    productStatusConfirmCodes.value = []
  }

  async function submitSelectedProducts() {
    options.clearActionState()
    if (!options.selectedCodes.value.length) {
      options.actionError.value = '请选择需要提交的商品'
      return
    }

    try {
      const result = await submitHospitalProducts({ productCodes: options.selectedCodes.value })
      options.actionMessage.value = `已生成 ${result.submittedRows} 条商品变更审批单`
      options.selectedCodes.value = []
    } catch (err) {
      options.actionError.value = err instanceof Error ? err.message : '提交失败'
    }
  }

  async function exportHospitalCatalog() {
    options.clearActionState()
    try {
      // 只保留筛选条件，去掉列表分页参数：导出要的是当前筛选下的全部数据，而不是当前页。
      const { page, size, ...filters } = options.queryParams.value
      const rows = await exportAllHospitalProducts(filters)
      const header = [
        ...HOSPITAL_EXPORT_COLUMNS.map(({ label }) => label),
        ...catalogAdditionalColumns.map(({ label }) => label)
      ]
      const lines = rows.map((row) => [
        ...HOSPITAL_EXPORT_COLUMNS.map(({ prop }) => prop === 'purchaseStopped' ? purchaseStopLabel(row[prop]) : row[prop]),
        ...catalogAdditionalColumns.map(({ key, type }) => displayCatalogAdditionalField(row.additionalFields, key, type, ''))
      ].map(csvCell).join(','))
      downloadCsvContent('医院目录导出.csv', [header.map(csvCell).join(','), ...lines].join('\n'))
      options.actionMessage.value = `已导出 ${rows.length} 条医院目录数据`
    } catch (err) {
      options.actionError.value = err instanceof Error ? err.message : '导出失败'
    }
  }

  return {
    productSaving,
    productOpening,
    batchProductSaving,
    submittedApplicationNo,
    closeProductDialog,
    closeBatchProductDialog,
    productForm,
    batchProductForm,
    manufacturerOptions,
    supplierOptions,
    openCreateProduct,
    openEditProduct,
    saveProduct,
    isCreateProductDialog,
    fillExampleProduct,
    clearProductForm,
    batchEditSelectedProducts,
    saveBatchProductEdit,
    disableProducts,
    enableProducts,
    purchaseStopLabel,
    canStopPurchase,
    prepareStopPurchase,
    confirmStopPurchase,
    stopPurchaseOpen,
    stopPurchaseLoading,
    stopPurchaseTarget,
    stopPurchaseError,
    productStatusAction,
    productStatusError,
    confirmProductStatusChange,
    cancelProductStatusChange,
    productStatusConfirmOpen,
    productStatusConfirmLoading,
    productStatusConfirmCount,
    submitSelectedProducts,
    exportHospitalCatalog
  }
}
