import { computed, reactive, ref, type Ref } from 'vue'
import type { ReceivingOptionRow, SupplierOption } from '../api/receivingOrders'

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
  warehouses: Ref<ReceivingOptionRow[]>
  showCreateModal: Ref<boolean>
  editingReceivingNo: Ref<string>
}) {
  const supplierSearchQuery = ref('')
  const showSupplierDropdown = ref(false)
  const form = reactive({
    sourceType: 'purchase_order' as 'purchase_order' | 'temporary',
    purchaseOrderNo: '',
    supplierId: undefined as number | undefined,
    supplierName: '',
    warehouseCode: '',
    warehouseName: '',
    receivingType: 'normal',
    isAgent: false,
    remark: '',
    items: [createEmptyReceivingItem()]
  })

  const filteredSuppliers = computed(() => {
    const query = supplierSearchQuery.value.trim().toLowerCase()
    if (!query) return options.suppliers.value
    return options.suppliers.value.filter((supplier) => supplier.supplierName.toLowerCase().includes(query))
  })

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

  /**
   * 选择配送商（Element 标准 el-select 的 change 回调）。
   *
   * 【为什么要改】
   *   原来这里是一套**自绘**下拉（原生 input + 绝对定位 ul/li），
   *   与弹窗内其它 el-select 的高度、边框、清空按钮全部对不上，
   *   正是用户说的「排版混乱 / 控件不一致」。
   *   现在统一改成 <el-select filterable allow-create>，
   *   交互与视觉都走 Element 标准控件。
   */
  function selectSupplier(name: string) {
    const supplier = options.suppliers.value.find((item) => item.supplierName === name)
    form.supplierId = supplier?.supplierId
    form.supplierName = name
    supplierSearchQuery.value = name
    showSupplierDropdown.value = false
  }

  /**
   * 选择收货库房后回填库房名称。
   *
   * 收货单体的 payload 同时带 warehouseCode 与 warehouseName：
   * 后端 ReceivingOrderService.findWarehouseId 先按编码精确匹配，
   * 编码为空时才退回按名称匹配（名称重名会直接报错）。
   * 因此这里必须把名称一起回填 —— 只回填编码会让提交载荷里的
   * warehouseName 一直是空串，一旦将来改库房编码就会失去兜底。
   */
  function selectWarehouse(code: string) {
    const warehouse = options.warehouses.value.find((item) => item.warehouseCode === code)
    form.warehouseCode = code
    form.warehouseName = warehouse?.warehouseName ?? ''
  }

  function clearSupplier() {
    form.supplierName = ''
    form.supplierId = undefined
    supplierSearchQuery.value = ''
  }

  function resetForm() {
    form.sourceType = 'purchase_order'
    form.purchaseOrderNo = ''
    form.supplierId = undefined
    form.supplierName = ''
    form.warehouseCode = ''
    form.warehouseName = ''
    form.receivingType = 'normal'
    form.isAgent = false
    form.remark = ''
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
    showSupplierDropdown.value = false
    options.editingReceivingNo.value = ''
  }

  function closeSupplierDropdown() {
    setTimeout(() => {
      showSupplierDropdown.value = false
    }, 200)
  }

  function addItem() {
    form.items.push(createEmptyReceivingItem())
  }

  function removeItem(index: number) {
    if (form.items.length > 1) {
      form.items.splice(index, 1)
    }
  }

  function syncQualifiedQuantity(index: number) {
    const item = form.items[index]
    if (!item) return
    const quantity = Number(item.quantity || 0)
    item.qualifiedQuantity = quantity
    item.unqualifiedQuantity = 0
  }

  function syncUnqualifiedQuantity(index: number) {
    const item = form.items[index]
    if (!item) return
    const quantity = Number(item.quantity || 0)
    const qualifiedQuantity = Number(item.qualifiedQuantity || 0)
    item.unqualifiedQuantity = Math.max(quantity - qualifiedQuantity, 0)
  }

  return {
    form,
    supplierSearchQuery,
    showSupplierDropdown,
    filteredSuppliers,
    createTotals,
    currentCreateTime,
    selectSupplier,
    selectWarehouse,
    clearSupplier,
    resetForm,
    openCreateModal,
    closeCreateModal,
    closeSupplierDropdown,
    addItem,
    removeItem,
    syncQualifiedQuantity,
    syncUnqualifiedQuantity
  }
}
