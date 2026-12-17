export const catalogAdditionalFieldGroups = [
  {
    label: '物资与财务分类',
    fields: [
      { key: 'materialCategory', label: '物资类别', type: 'text' },
      { key: 'financeCategory1', label: '财务一级分类', type: 'text' },
      { key: 'financeCategory2', label: '财务二级分类', type: 'text' },
      { key: 'financeCategory3', label: '财务三级分类', type: 'text' },
      { key: 'consumableRatioIncluded', label: '是否耗占比', type: 'b' },
      { key: 'expenseMajorCategory', label: '费用大类', type: 'text' },
      { key: 'medicalRecordCategory', label: '病案首页分类', type: 'text' }
    ]
  },
  {
    label: '商品属性与外部编码',
    fields: [
      { key: 'hisProductCode', label: 'HIS商品编码', type: 'text' },
      { key: 'productRemark', label: '备注', type: 'text' },
      { key: 'chargeType', label: '收费类型', type: 'text' },
      { key: 'featureParameters', label: '特征参数', type: 'text' },
      { key: 'material', label: '材质', type: 'text' },
      { key: 'manufacturerItemCode', label: '厂家货号', type: 'text' },
      { key: 'udiValidationRequired', label: '是否校验UDI码', type: 'b' },
      { key: 'mcpProductCode', label: 'MCP商品编码', type: 'text' }
    ]
  },
  {
    label: '医保分类与支付',
    fields: [
      { key: 'medicalInsuranceCode', label: '商品医保编码', type: 'text' },
      { key: 'insuranceBatch', label: '医保分类批次', type: 'text' },
      { key: 'insuranceClassCode', label: '15位医用耗材分类代码', type: 'text' },
      { key: 'insuranceCategoryCode', label: '三级分类代码', type: 'text' },
      { key: 'insuranceGenericCode', label: '医保通用名代码', type: 'text' },
      { key: 'insuranceGenericName', label: '医保通用名', type: 'text' },
      { key: 'insuranceMaterialCode', label: '材质代码', type: 'text' },
      { key: 'insuranceSpecCode', label: '规格代码', type: 'text' },
      { key: 'insuranceSpec', label: '规格特征参数', type: 'text' },
      { key: 'insuranceMaterial', label: '材质（医保）', type: 'text' },
      { key: 'insuranceCategory1', label: '一级医保分类', type: 'text' },
      { key: 'insuranceCategory2', label: '二级医保分类', type: 'text' },
      { key: 'insuranceCategory3', label: '三级医保分类', type: 'text' },
      { key: 'paymentLimit', label: '限额支付标准（元）', type: 'n' },
      { key: 'selfPayRatio', label: '自付比例（%）', type: 'p' },
      { key: 'insuranceRemark', label: '医保备注', type: 'text' },
      { key: 'insuranceExpenseType', label: '医保费用类型', type: 'text' },
      { key: 'insuranceFundSettlement', label: '医保基金结算', type: 'text' }
    ]
  },
  {
    label: '采购与结算',
    fields: [
      { key: 'spotPurchase', label: '是否临采', type: 'b' },
      { key: 'centralizedProjectName', label: '集采项目名称', type: 'text' },
      { key: 'settlementTerm', label: '结算账期', type: 'text' },
      { key: 'serviceFeeRate', label: '服务费率（%）', type: 'p' }
    ]
  }
]

export const catalogAdditionalColumns = catalogAdditionalFieldGroups.flatMap(group => group.fields.map(field => ({
  ...field,
  visible: false,
  width: 150,
  minWidth: 110
})))

export function displayCatalogAdditionalField(fields: unknown, key: string, type: string, emptyValue = '—') {
  const value = (fields as Record<string, string | null> | undefined)?.[key]
  if (!value) return emptyValue
  return type === 'b' ? (value === 'true' ? '是' : '否') : value
}
