import { computed, reactive, ref, type Ref } from 'vue'
import { searchReceivingSuppliers, type SupplierOption } from '../api/receivingOrders'

function createEmptyReceivingItem() {
  return {
    productCode: '',
    purchaseOrderItemId: undefined as number | undefined,
    productionBatchNo: '',
    udiCode: '',
    productionDate: '',
    expireDate: '',
    quantity: 1,
    qualifiedQuantity: 1,
    unqualifiedQuantity: 0
  }
}

export function useReceivingOrderForm(options: {
  suppliers: Ref<SupplierOption[]>
  showCreateModal: Ref<boolean>
  editingReceivingNo: Ref<string>
}) {
  const supplierSearchQuery = ref('')
  const showSupplierDropdown = ref(false)
  const form = reactive({
    sourceType: 'temporary' as 'purchase_order' | 'temporary',
    purchaseOrderNo: '',
    supplierId: undefined as number | undefined,
    supplierName: '',
    warehouseCode: '',
    warehouseName: '',
    receivingType: 'normal',
    initialStock: false,
    isAgent: false,
    remark: '',
    deliveryNoteNo: '',
    originalNoteNo: '',
    originalNoteAmount: '',
    shipmentAmount: '',
    items: [createEmptyReceivingItem()]
  })

  const filteredSuppliers = ref<SupplierOption[]>([])
  const supplierSearchLoading = ref(false)
  const supplierSearchError = ref('')
  let supplierRequest = 0

  async function searchSuppliers(keyword: string) {
    const request = ++supplierRequest
    showSupplierDropdown.value = true
    supplierSearchError.value = ''
    supplierSearchLoading.value = true
    filteredSuppliers.value = keyword ? [] : options.suppliers.value.slice(0, 50)
    try {
      const result = await searchReceivingSuppliers(keyword.trim())
      if (request === supplierRequest) filteredSuppliers.value = result.rows
    } catch (error) {
      if (request === supplierRequest) supplierSearchError.value = error instanceof Error ? error.message : '配送商查询失败'
    } finally {
      if (request === supplierRequest) supplierSearchLoading.value = false
    }
  }

  const createTotals = computed(() =>
    form.items.reduce(
      (totals, item) => ({
        quantity: totals.quantity + Number(item.quantity || 0),
        qualifiedQuantity: totals.qualifiedQuantity + Number(item.qualifiedQuantity || 0),
        unqualifiedQuantity: totals.unqualifiedQuantity + Number(item.unqualifiedQuantity || 0)
      }),
      { quantity: 0, qualifiedQuantity: 0, unqualifiedQuantity: 0 }
    )
  )

  const currentCreateTime = computed(() => new Date().toLocaleString('zh-CN', { hour12: false }))

  function selectSupplier(supplier: SupplierOption) {
    form.supplierId = supplier.supplierId
    form.supplierName = supplier.supplierName
    supplierSearchQuery.value = supplier.supplierName
    closeSupplierDropdown()
  }

  function clearSupplier() {
    form.supplierName = ''
    form.supplierId = undefined
    supplierSearchQuery.value = ''
    closeSupplierDropdown()
  }

  function resetForm() {
    form.sourceType = 'purchase_order'
    form.purchaseOrderNo = ''
    form.supplierId = undefined
    form.supplierName = ''
    form.warehouseCode = ''
    form.warehouseName = ''
    form.receivingType = 'normal'
    form.initialStock = false
    form.isAgent = false
    form.remark = ''
    form.deliveryNoteNo = ''
    form.originalNoteNo = ''
    form.originalNoteAmount = ''
    form.shipmentAmount = ''
    supplierSearchQuery.value = ''
    form.items = []
  }

  function openCreateModal() {
    options.editingReceivingNo.value = ''
    resetForm()
    options.showCreateModal.value = true
  }

  function closeCreateModal() {
    options.showCreateModal.value = false
    closeSupplierDropdown()
    options.editingReceivingNo.value = ''
  }

  function closeSupplierDropdown() {
    supplierRequest++
    supplierSearchLoading.value = false
    showSupplierDropdown.value = false
    supplierSearchQuery.value = form.supplierName
  }

  function addItem() {
    form.items.push(createEmptyReceivingItem())
  }

  function removeItem(index: number) {
    form.items.splice(index, 1)
  }

  function syncQualifiedQuantity(index: number) {
    const item = form.items[index]
    if (!item) return
    item.qualifiedQuantity = Math.max(Number(item.quantity || 0) - Number(item.unqualifiedQuantity || 0), 0)
  }

  return {
    form,
    supplierSearchQuery,
    showSupplierDropdown,
    filteredSuppliers,
    supplierSearchLoading,
    supplierSearchError,
    searchSuppliers,
    createTotals,
    currentCreateTime,
    selectSupplier,
    clearSupplier,
    resetForm,
    openCreateModal,
    closeCreateModal,
    closeSupplierDropdown,
    addItem,
    removeItem,
    syncQualifiedQuantity
  }
}
