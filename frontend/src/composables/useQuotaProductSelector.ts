import { reactive, ref } from 'vue'
import { fetchQuotaManagedProducts } from '../api/quotaPackages'

type TemplateProductForm = {
  productCode: string
  quantity: number
  unit: string
}

export type SelectedQuotaProductInfo = {
  productName: string
  specModel: string
  brand: string
  manufacturerName: string
  unit: string
  purchasePrice: string
  middlePackageQty: string
}

export function useQuotaProductSelector(templateForm: TemplateProductForm) {
  const productSelectorOpen = ref(false)
  const productLoading = ref(false)
  const productPage = ref(1)
  const productSize = ref(10)
  const productTotal = ref(0)
  const productQuery = reactive({ productCode: '', productName: '' })
  const quotaProducts = ref<Record<string, unknown>[]>([])
  const selectedProductInfo = ref<SelectedQuotaProductInfo | null>(null)
  const productSearchError = ref('')
  let requestVersion = 0

  async function searchQuotaProducts(page = 1) {
    const request = ++requestVersion
    productPage.value = page
    productLoading.value = true
    productSearchError.value = ''
    try {
      const result = await fetchQuotaManagedProducts({
        page: String(productPage.value),
        size: String(productSize.value),
        productCode: productQuery.productCode,
        productName: productQuery.productName
      })
      if (request !== requestVersion) return
      quotaProducts.value = result.rows
      productTotal.value = result.total
    } catch {
      if (request !== requestVersion) return
      quotaProducts.value = []
      productTotal.value = 0
      productSearchError.value = '商品列表加载失败，请重新查询'
    } finally {
      if (request === requestVersion) productLoading.value = false
    }
  }

  function openProductSelector() {
    productQuery.productCode = ''
    productQuery.productName = ''
    quotaProducts.value = []
    productTotal.value = 0
    productSelectorOpen.value = true
    searchQuotaProducts()
  }

  function selectProduct(row: Record<string, unknown>) {
    templateForm.productCode = String(row.code || '')
    selectedProductInfo.value = {
      productName: String(row.name || ''),
      specModel: String(row.spec || ''),
      brand: String(row.brand || ''),
      manufacturerName: String(row.manufacturer || ''),
      unit: String(row.unit || ''),
      purchasePrice: row.price == null ? '' : String(row.price),
      middlePackageQty: String(row.conversionRate ?? '')
    }
    // 包内数量取医院目录中的中包装数量回填，支持编辑
    const middlePackage = Number(row.conversionRate)
    templateForm.quantity = Number.isFinite(middlePackage) && middlePackage > 0 ? middlePackage : 1
    templateForm.unit = String(row.unit || '')
    productSelectorOpen.value = false
  }

  return {
    productSelectorOpen,
    productLoading,
    productSearchError,
    productPage,
    productSize,
    productTotal,
    productQuery,
    quotaProducts,
    selectedProductInfo,
    searchQuotaProducts,
    openProductSelector,
    selectProduct
  }
}
