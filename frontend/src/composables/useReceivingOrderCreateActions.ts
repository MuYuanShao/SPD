import type { Ref } from 'vue'
import { ref } from 'vue'
import {
  createReceivingOrder,
  fetchReceivingOrderDetail,
  updateReceivingOrder,
  type ReceivingOrderRow
} from '../api/receivingOrders'
import { useNotify, type UseNotify } from './useNotify'

type ReceivingForm = {
  sourceType: 'purchase_order' | 'temporary'
  purchaseOrderNo: string
  supplierId?: number
  supplierName: string
  warehouseCode: string
  warehouseName: string
  receivingType: string
  initialStock: boolean
  isAgent?: boolean
  remark: string
  deliveryNoteNo?: string
  originalNoteNo?: string
  originalNoteAmount?: string
  shipmentAmount?: string
  items: Array<{
    purchaseOrderItemId?: number
    productCode: string
    productionBatchNo: string
    udiCode: string
    productionDate: string
    expireDate: string
    quantity: number
    qualifiedQuantity: number
    unqualifiedQuantity: number
  }>
}

export function useReceivingOrderCreateActions(options: {
  form: ReceivingForm
  supplierSearchQuery: Ref<string>
  showCreateModal: Ref<boolean>
  editingReceivingNo: Ref<string>
  resetForm: () => void
  addItem: () => void
  reload: () => Promise<void>
  notify?: UseNotify
}) {
  const submitting = ref(false)
  const notify: UseNotify = options.notify ?? useNotify()

  function payload() {
    const { deliveryNoteNo, originalNoteNo, originalNoteAmount, shipmentAmount } = options.form
    const hasDocuments = deliveryNoteNo || originalNoteNo || originalNoteAmount || shipmentAmount
    const validAmount = (value?: string) => /^\d{1,16}(?:\.\d{1,2})?$/.test(value?.trim() ?? '')
    if (hasDocuments && (!deliveryNoteNo?.trim() || !originalNoteNo?.trim()
        || !validAmount(originalNoteAmount) || !validAmount(shipmentAmount))) {
      throw new Error('请填写两张单号及其非负金额，金额最多两位小数')
    }
    return { ...options.form, isAgent: options.form.receivingType === 'agent',
      originalNoteAmount: originalNoteAmount?.trim() || undefined, shipmentAmount: shipmentAmount?.trim() || undefined }
  }

  async function submitCreate() {
    if (submitting.value) return
    submitting.value = true
    try {
      const result = options.editingReceivingNo.value
        ? await updateReceivingOrder(options.editingReceivingNo.value, payload())
        : await createReceivingOrder(payload())
      if (options.editingReceivingNo.value) {
        notify.success(`${options.editingReceivingNo.value} 已修改`)
      } else {
        notify.success(`收货验收单已创建：${result.receivingNo}`)
      }
      options.showCreateModal.value = false
      options.editingReceivingNo.value = ''
      await options.reload()
    } catch (error) {
      notify.error(error instanceof Error ? error.message : '收货单保存失败')
    } finally {
      submitting.value = false
    }
  }

  async function submitCreateAndContinue() {
    if (submitting.value) return
    submitting.value = true
    try {
      const result = await createReceivingOrder(payload())
      notify.success(`收货验收单已创建：${result.receivingNo}`)
      options.resetForm()
      await options.reload()
    } catch (error) {
      notify.error(error instanceof Error ? error.message : '收货单保存失败')
    } finally {
      submitting.value = false
    }
  }

  async function openEditModal(row: ReceivingOrderRow) {
    const data = await fetchReceivingOrderDetail(row.receivingNo, { page: 1, size: 200 })
    const allItems = [...data.items]
    const pages = Math.ceil(data.total / 200)
    for (let page = 2; page <= pages; page += 1) {
      const next = await fetchReceivingOrderDetail(row.receivingNo, { page, size: 200 })
      allItems.push(...next.items)
    }
    const order = data.order
    const orderExtra = order as unknown as Record<string, unknown>
    options.editingReceivingNo.value = row.receivingNo
    options.form.sourceType = String(orderExtra.sourceType ?? (order.purchaseOrderNo ? 'purchase_order' : 'temporary')) as 'purchase_order' | 'temporary'
    options.form.purchaseOrderNo = order.purchaseOrderNo || ''
    options.form.supplierId = Number(orderExtra.supplierId) || undefined
    options.form.supplierName = order.supplierName
    options.form.warehouseCode = String(orderExtra.warehouseCode ?? '')
    options.form.warehouseName = order.warehouseName
    options.form.receivingType = String(orderExtra.receivingType ?? '')
    options.form.initialStock = Number(order.initialStock) === 1
    options.form.isAgent = Boolean(Number(orderExtra.isAgent ?? 0) === 1)
    options.form.remark = String(orderExtra.remark ?? '')
    options.form.deliveryNoteNo = order.deliveryNoteNo ?? ''
    options.form.originalNoteNo = order.originalNoteNo ?? ''
    options.form.originalNoteAmount = order.originalNoteAmount ?? ''
    options.form.shipmentAmount = order.shipmentAmount ?? ''
    options.supplierSearchQuery.value = order.supplierName
    options.form.items = allItems.map((item) => {
      const quantity = Number(item.quantity ?? 1)
      const qualifiedQuantity = Number(item.qualifiedQuantity ?? quantity)
      return {
        purchaseOrderItemId: Number(item.purchaseOrderItemId) || undefined,
        productCode: String(item.productCode ?? ''),
        productionBatchNo: String(item.productionBatchNo ?? ''),
        udiCode: String(item.udiCode ?? ''),
        productionDate: String(item.productionDate ?? ''),
        expireDate: String(item.expireDate ?? ''),
        quantity,
        qualifiedQuantity,
        unqualifiedQuantity: Number(item.unqualifiedQuantity ?? Math.max(quantity - qualifiedQuantity, 0))
      }
    })
    if (!options.form.items.length) {
      options.addItem()
    }
    options.showCreateModal.value = true
  }

  return {
    submitting,
    submitCreate,
    submitCreateAndContinue,
    openEditModal
  }
}
