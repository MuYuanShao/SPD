export const insuranceFields = [
  { key: 'insuranceClassCode', label: '15位医用耗材分类代码', level: 15 },
  { key: 'insuranceCategory1', label: '一级医保分类', level: 3 },
  { key: 'insuranceCategory2', label: '二级医保分类', level: 5 },
  { key: 'insuranceCategory3', label: '三级医保分类', level: 7 },
  { key: 'insuranceCategoryCode', label: '三级分类代码', level: 7 },
  { key: 'insuranceGenericCode', label: '医保通用名代码', level: 10 },
  { key: 'insuranceGenericName', label: '医保通用名', level: 10 },
  { key: 'insuranceMaterialCode', label: '材质代码', level: 12 },
  { key: 'insuranceMaterial', label: '耗材材质', level: 12 },
  { key: 'insuranceSpecCode', label: '规格代码', level: 15 },
  { key: 'insuranceSpec', label: '规格特征参数', level: 15 },
] as const

export const dictionaryKeys = new Set<string>(['insuranceBatch', ...insuranceFields.map(f => f.key)])
