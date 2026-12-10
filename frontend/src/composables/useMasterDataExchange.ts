import type { ComputedRef, Ref } from 'vue'
import {
  exportDepartments,
  exportManufacturers,
  exportSuppliers,
  exportWarehouses,
  importDepartments,
  importManufacturers,
  importSuppliers,
  importWarehouses,
  type MasterDataQuery
} from '../api/masterData'
import { downloadCsv, type CsvColumn } from '../utils/downloadCsv'

type ExchangeKind = 'supplier' | 'manufacturer' | 'department' | 'warehouse'

interface ExchangeDeps {
  queryParams: ComputedRef<MasterDataQuery>
  importInput: Ref<HTMLInputElement | null>
  manufacturerImportInput: Ref<HTMLInputElement | null>
  departmentImportInput: Ref<HTMLInputElement | null>
  warehouseImportInput: Ref<HTMLInputElement | null>
  actionError: Ref<string>
  actionMessage: Ref<string>
  clearActionState: () => void
  loadPage: () => Promise<void>
}

const templates: Record<ExchangeKind, { fileName: string; rows: Record<string, unknown>[] }> = {
  supplier: {
    fileName: '供应商导入模板.csv',
    rows: [{
      code: 'SUP-001',
      name: '示例供应商',
      creditCode: '913100000000000000',
      type: '配送商',
      grade: 'A',
      contactName: '张三',
      contactPhone: '13800000000',
      email: 'demo@example.com',
      address: '示例地址'
    }]
  },
  manufacturer: {
    fileName: '厂家导入模板.csv',
    rows: [{
      code: 'MFR-001',
      name: '示例厂家',
      creditCode: '913100000000000000',
      licenseNo: '沪械生产备20260001',
      contactName: '张三',
      contactPhone: '13800000000',
      address: '示例地址'
    }]
  },
  department: {
    fileName: '科室导入模板.csv',
    rows: [{
      code: 'DEPT-001',
      name: '示例科室',
      financeDeptCode: 'FIN-001',
      financeDept: '示例财务科室',
      campus: '主院区',
      address: '门诊三楼',
      manager: '张三',
      phone: '13800000000'
    }]
  },
  warehouse: {
    fileName: '库房导入模板.csv',
    rows: [{
      code: 'WH-001',
      name: '示例中心库',
      type: '一级库',
      campus: '主院区',
      dept: '骨科',
      participateStats: '参与',
      statsCategories: '耗材',
      locationCode: 'A-01-01',
      locationType: '整件位',
      capacityLimit: '1000',
      productCode: '',
      locationStatus: '启用'
    }]
  }
}

const labels: Record<ExchangeKind, string> = {
  supplier: '供应商',
  manufacturer: '厂家',
  department: '科室',
  warehouse: '库房'
}

const exportFileNames: Record<ExchangeKind, string> = {
  supplier: '供应商管理导出.csv',
  manufacturer: '厂家管理导出.csv',
  department: '科室管理导出.csv',
  warehouse: '库房货位管理导出.csv'
}

const templateColumns: Record<ExchangeKind, CsvColumn[]> = {
  supplier: [
    { key: 'code', label: '供应商编码' }, { key: 'name', label: '供应商名称' },
    { key: 'creditCode', label: '统一社会信用代码' }, { key: 'type', label: '类型' },
    { key: 'grade', label: '等级' }, { key: 'contactName', label: '联系人' },
    { key: 'contactPhone', label: '联系电话' }, { key: 'email', label: '邮箱' }, { key: 'address', label: '地址' }
  ],
  manufacturer: [
    { key: 'code', label: '厂家编码' }, { key: 'name', label: '厂家名称' },
    { key: 'creditCode', label: '统一社会信用代码' }, { key: 'licenseNo', label: '生产许可证号' },
    { key: 'contactName', label: '联系人' }, { key: 'contactPhone', label: '联系电话' }, { key: 'address', label: '地址' }
  ],
  department: [
    { key: 'code', label: '科室编码' }, { key: 'name', label: '科室名称' },
    { key: 'financeDeptCode', label: '财务科室编码' }, { key: 'financeDept', label: '财务科室名称' },
    { key: 'campus', label: '所属院区' }, { key: 'address', label: '科室地址' },
    { key: 'manager', label: '负责人' }, { key: 'phone', label: '联系电话' }
  ],
  warehouse: [
    { key: 'code', label: '库房编码' }, { key: 'name', label: '库房名称' }, { key: 'type', label: '库房类型' },
    { key: 'campus', label: '所属院区' }, { key: 'dept', label: '关联科室' },
    { key: 'participateStats', label: '是否参与统计' }, { key: 'statsCategories', label: '统计分类' },
    { key: 'locationCode', label: '货位编码' }, { key: 'locationType', label: '货位类型' },
    { key: 'capacityLimit', label: '容量上限' }, { key: 'productCode', label: '固定商品编码' },
    { key: 'locationStatus', label: '货位状态' }
  ]
}

const exportColumns: Record<ExchangeKind, CsvColumn[]> = {
  supplier: [
    { key: 'code', label: '供应商编码' }, { key: 'name', label: '供应商名称' },
    { key: 'creditCode', label: '统一社会信用代码' }, { key: 'businessLicenseNo', label: '经营许可证号' },
    { key: 'type', label: '类型' }, { key: 'grade', label: '等级' },
    { key: 'contactName', label: '联系人' }, { key: 'contactPhone', label: '联系电话' },
    { key: 'email', label: '邮箱' }, { key: 'address', label: '地址' }, { key: 'status', label: '状态' }
  ],
  manufacturer: [
    { key: 'code', label: '厂家编码' }, { key: 'name', label: '厂家名称' },
    { key: 'creditCode', label: '统一社会信用代码' }, { key: 'licenseNo', label: '生产许可证号' },
    { key: 'contactName', label: '联系人' }, { key: 'contactPhone', label: '联系电话' },
    { key: 'address', label: '地址' }, { key: 'status', label: '状态' }
  ],
  department: [
    { key: 'code', label: '科室编码' }, { key: 'name', label: '科室名称' },
    { key: 'financeDeptCode', label: '财务科室编码' }, { key: 'financeDept', label: '财务科室名称' },
    { key: 'status', label: '科室状态' }, { key: 'address', label: '科室地址' },
    { key: 'campus', label: '所属院区' }, { key: 'manager', label: '负责人' },
    { key: 'phone', label: '联系电话' }, { key: 'relatedWarehouse', label: '关联库房' }
  ],
  warehouse: [
    { key: 'code', label: '库房编码' }, { key: 'name', label: '库房名称' }, { key: 'type', label: '库房类型' },
    { key: 'campus', label: '所属院区' }, { key: 'dept', label: '关联科室' },
    { key: 'participateStats', label: '统计' }, { key: 'receivingEnabled', label: '允许收货' },
    { key: 'statsCategories', label: '统计分类' }, { key: 'status', label: '状态' },
    { key: 'locationCount', label: '货位数量' }, { key: 'updateTime', label: '修改时间' }
  ]
}

export function useMasterDataExchange(deps: ExchangeDeps) {
  const importInputs: Record<ExchangeKind, Ref<HTMLInputElement | null>> = {
    supplier: deps.importInput,
    manufacturer: deps.manufacturerImportInput,
    department: deps.departmentImportInput,
    warehouse: deps.warehouseImportInput
  }

  const exporters: Record<ExchangeKind, (query: MasterDataQuery) => Promise<Record<string, unknown>[]>> = {
    supplier: exportSuppliers,
    manufacturer: exportManufacturers,
    department: exportDepartments,
    warehouse: exportWarehouses
  }

  const importers: Record<
    ExchangeKind,
    (file: File) => Promise<{ importedRows: number; importedLocations?: number }>
  > = {
    supplier: importSuppliers,
    manufacturer: importManufacturers,
    department: importDepartments,
    warehouse: importWarehouses
  }

  function downloadTemplate(kind: ExchangeKind) {
    const template = templates[kind]
    downloadCsv(template.fileName, template.rows, template.rows[0], templateColumns[kind])
  }

  async function exportRows(kind: ExchangeKind) {
    deps.clearActionState()
    try {
      const rows = await exporters[kind](deps.queryParams.value)
      downloadCsv(exportFileNames[kind], rows, templates[kind].rows[0], exportColumns[kind])
      deps.actionMessage.value = `已导出 ${rows.length} 条${labels[kind]}`
    } catch (err) {
      deps.actionError.value = err instanceof Error ? err.message : `${labels[kind]}导出失败`
    }
  }

  function triggerImport(kind: ExchangeKind) {
    importInputs[kind].value?.click()
  }

  async function handleImport(kind: ExchangeKind, event: Event) {
    deps.clearActionState()
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    if (!file) return

    try {
      const result = await importers[kind](file)
      const locationMessage = kind === 'warehouse'
        ? `，其中货位 ${result.importedLocations ?? 0} 条`
        : ''
      deps.actionMessage.value = `已导入 ${result.importedRows} 条${labels[kind]}${locationMessage}`
      await deps.loadPage()
    } catch (err) {
      deps.actionError.value = err instanceof Error ? err.message : `${labels[kind]}导入失败`
    } finally {
      input.value = ''
    }
  }

  return {
    downloadSupplierTemplate: () => downloadTemplate('supplier'),
    exportSupplierRows: () => exportRows('supplier'),
    triggerSupplierImport: () => triggerImport('supplier'),
    handleSupplierImport: (event: Event) => handleImport('supplier', event),
    downloadManufacturerTemplate: () => downloadTemplate('manufacturer'),
    exportManufacturerRows: () => exportRows('manufacturer'),
    triggerManufacturerImport: () => triggerImport('manufacturer'),
    handleManufacturerImport: (event: Event) => handleImport('manufacturer', event),
    downloadDepartmentTemplate: () => downloadTemplate('department'),
    exportDepartmentRows: () => exportRows('department'),
    triggerDepartmentImport: () => triggerImport('department'),
    handleDepartmentImport: (event: Event) => handleImport('department', event),
    downloadWarehouseTemplate: () => downloadTemplate('warehouse'),
    exportWarehouseRows: () => exportRows('warehouse'),
    triggerWarehouseImport: () => triggerImport('warehouse'),
    handleWarehouseImport: (event: Event) => handleImport('warehouse', event)
  }
}
