import { createRouter, createWebHistory, type RouteLocationNormalized } from 'vue-router'
import {
  featureCatalogRedirects,
  featureCodesByViewFamily,
  featureMenuPermissionCode,
  featureRouteTarget,
  type FeatureViewFamily
} from '../config/featureCatalog'
import { useAuthStore } from '../stores/auth'

const DashboardView = () => import('../views/DashboardRealtimeView.vue')
const FeatureView = () => import('../views/FeatureView.vue')
const LoginView = () => import('../views/LoginView.vue')
const AccessDeniedView = () => import('../views/AccessDeniedView.vue')
const PendingProductCatalogView = () => import('../views/catalog/PendingProductCatalogView.vue')
const PendingProductApprovalDetailView = () => import('../views/catalog/PendingProductApprovalDetailView.vue')
const MasterDataListView = () => import('../views/master-data/MasterDataListView.vue')
const ProductDetailView = () => import('../views/master-data/ProductDetailView.vue')
const DepartmentRequisitionView = () => import('../views/supply-chain/DepartmentRequisitionView.vue')
const PurchaseManagementView = () => import('../views/supply-chain/PurchaseManagementView.vue')
const ReceivingAcceptanceView = () => import('../views/supply-chain/ReceivingAcceptanceView.vue')
const InventoryWorkbenchView = () => import('../views/supply-chain/InventoryWorkbenchView.vue')
const QuotaPackageView = () => import('../views/supply-chain/QuotaPackageView.vue')
const OperationalClosureView = () => import('../views/supply-chain/OperationalClosureView.vue')
const PickingRecordsView = () => import('../views/supply-chain/PickingRecordsView.vue')
const StockReturnView = () => import('../views/supply-chain/StockReturnView.vue')
const InvoiceManagementView = () => import('../views/supply-chain/InvoiceManagementView.vue')
const UdiTraceabilityView = () => import('../views/supply-chain/UdiTraceabilityView.vue')
const HighValueChargeDetailView = () => import('../views/supply-chain/HighValueChargeDetailView.vue')
const ColdChainMonitoringView = () => import('../views/supply-chain/ColdChainMonitoringView.vue')
const ConfigHitExplanationView = () => import('../views/system/ConfigHitExplanationView.vue')
const LicenseManagementView = () => import('../views/master-data/LicenseManagementView.vue')
const PrintTemplateSettingsView = () => import('../views/system/PrintTemplateSettingsView.vue')
const SystemConfigView = () => import('../views/system/SystemConfigView.vue')
const FieldOptionManagementView = () => import('../views/system/FieldOptionManagementView.vue')
const ApprovalFlowSettingsView = () => import('../views/system/ApprovalFlowSettingsView.vue')
const UserRoleManagementView = () => import('../views/system/UserRoleManagementView.vue')
const AuditLogView = () => import('../views/system/AuditLogView.vue')
const OperationCockpitView = () => import('../views/operations/OperationCockpitView.vue')
const SpdHisReconciliationReportView = () => import('../views/operations/SpdHisReconciliationReportView.vue')
const RegulatoryReportView = () => import('../views/operations/RegulatoryReportView.vue')
const DataTableDemoView = () => import('../views/common/DataTableDemoView.vue')

function featureCodePattern(viewFamily: FeatureViewFamily): string {
  return featureCodesByViewFamily(viewFamily).join('|')
}

export const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      name: 'dashboard',
      component: DashboardView,
      meta: { requiresAuth: true, title: '首页工作台', featureCode: 'dashboard' }
    },
    {
      path: '/login',
      name: 'login',
      component: LoginView
    },
    {
      path: '/forbidden',
      name: 'forbidden',
      component: AccessDeniedView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('pending-product-catalog'),
      name: 'pending-product-catalog',
      component: PendingProductCatalogView,
      meta: { requiresAuth: true, tabPath: '/features/pending-product-catalog' }
    },
    {
      path: '/features/pending-product-catalog/:applicationNo',
      name: 'pending-product-approval-detail',
      component: PendingProductApprovalDetailView,
      meta: { requiresAuth: true, tabPath: '/features/pending-product-catalog' }
    },
    {
      path: '/features/hospital-product-catalog/new',
      name: 'hospital-product-new',
      redirect: to => ({ path: '/features/hospital-product-catalog', query: { ...to.query, productAction: 'new' } })
    },
    {
      path: '/features/hospital-product-catalog/:productCode/edit',
      name: 'hospital-product-edit',
      redirect: to => ({
        name: 'hospital-product-detail',
        params: { productCode: to.params.productCode },
        query: { ...to.query, edit: '1' }
      })
    },
    {
      path: '/features/hospital-product-catalog/batch-edit',
      name: 'hospital-product-batch-edit',
      redirect: to => ({ path: '/features/hospital-product-catalog', query: { ...to.query, productAction: 'batch' } })
    },
    {
      path: '/features/hospital-product-catalog/:productCode',
      name: 'hospital-product-detail',
      component: ProductDetailView,
      meta: { requiresAuth: true, tabPath: '/features/hospital-product-catalog' }
    },
    ...featureCatalogRedirects.map(({ from, to }) => ({
      path: `/features/${from}`,
      redirect: to.startsWith('/') ? to : featureRouteTarget(to)
    })),
    // 供应商/厂家管理已合并为“供应商厂家管理”，旧地址重定向到合并页对应页签
    {
      path: '/features/supplier-management',
      redirect: { path: '/features/supplier-manufacturer-management', query: { tab: 'supplier' } }
    },
    {
      path: '/features/manufacturer-management',
      redirect: { path: '/features/supplier-manufacturer-management', query: { tab: 'manufacturer' } }
    },
    {
      path: '/features/department-requisition/high-value',
      name: 'high-value-department-requisition',
      component: OperationalClosureView,
      meta: { requiresAuth: true, operationalType: 'department-requisition' }
    },
    {
      path: featureRouteTarget('department-requisition'),
      name: 'department-requisition',
      component: DepartmentRequisitionView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('purchase-management'),
      name: 'purchase-management',
      component: PurchaseManagementView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('receiving-acceptance'),
      name: 'receiving-acceptance',
      component: ReceivingAcceptanceView,
      meta: { requiresAuth: true }
    },
    {
      path: `/features/:code(${featureCodePattern('inventory-workbench')})`,
      name: 'inventory-workbench',
      component: InventoryWorkbenchView,
      meta: { requiresAuth: true }
    },
    {
      path: `/features/:code(${featureCodePattern('quota-package')})`,
      name: 'quota-package',
      component: QuotaPackageView,
      meta: { requiresAuth: true }
    },
    {
      path: '/features/high-value-consumables/operations',
      redirect: { path: featureRouteTarget('high-value-consumables'), query: { tab: 'operations' } }
    },
    {
      path: featureRouteTarget('high-value-consumables'),
      name: 'high-value-charge-detail',
      component: HighValueChargeDetailView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('cold-chain-monitoring'),
      name: 'cold-chain-monitoring',
      component: ColdChainMonitoringView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('invoice-management'),
      name: 'invoice-management',
      component: InvoiceManagementView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('stock-return'),
      name: 'stock-return',
      component: StockReturnView,
      meta: { requiresAuth: true, featureCode: 'stock-return' }
    },
    {
      path: featureRouteTarget('picking-records'),
      name: 'picking-records',
      component: PickingRecordsView,
      meta: { requiresAuth: true, featureCode: 'picking-records' }
    },
    {
      path: `/features/:code(${featureCodePattern('operational-closure')})`,
      name: 'operational-closure',
      component: OperationalClosureView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('udi-traceability'),
      name: 'udi-traceability',
      component: UdiTraceabilityView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('system-config'),
      name: 'system-config',
      component: SystemConfigView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('field-option-management'),
      name: 'field-option-management',
      component: FieldOptionManagementView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('config-hit-explanation'),
      name: 'config-hit-explanation',
      component: ConfigHitExplanationView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('approval-flow-settings'),
      name: 'approval-flow-settings',
      component: ApprovalFlowSettingsView,
      meta: { requiresAuth: true }
    },
    {
      path: `/features/:code(${featureCodePattern('system-user-role-management')})`,
      name: 'user-role-management',
      component: UserRoleManagementView,
      meta: { requiresAuth: true }
    },
    {
      path: `/features/:code(${featureCodePattern('master-data-list')})`,
      name: 'master-data-list',
      component: MasterDataListView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('license-management'),
      name: 'license-management',
      component: LicenseManagementView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('print-template-settings'),
      name: 'print-template-settings',
      component: PrintTemplateSettingsView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('audit-log'),
      name: 'audit-log',
      component: AuditLogView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('operation-display'),
      name: 'operation-display',
      component: () => import('../views/operations/OperationDisplayView.vue'),
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('operation-cockpit'),
      name: 'operation-cockpit',
      component: OperationCockpitView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('spd-his-reconciliation-report'),
      name: 'spd-his-reconciliation-report',
      component: SpdHisReconciliationReportView,
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('supplier-performance'),
      name: 'supplier-performance',
      component: () => import('../views/operations/SupplierPerformanceView.vue'),
      meta: { requiresAuth: true }
    },
    {
      path: featureRouteTarget('supplier-delivery-ledger-report'),
      name: 'supplier-delivery-ledger-report',
      component: RegulatoryReportView,
      meta: { requiresAuth: true, reportType: 'supplier' }
    },
    {
      path: featureRouteTarget('centralized-procurement-progress-report'),
      name: 'centralized-procurement-progress-report',
      component: RegulatoryReportView,
      meta: { requiresAuth: true, reportType: 'centralized' }
    },
    {
      path: featureRouteTarget('inventory-movement-summary-report'),
      name: 'inventory-movement-summary-report',
      component: RegulatoryReportView,
      meta: { requiresAuth: true, reportType: 'inventory' }
    },
    {
      path: featureRouteTarget('inventory-product-detail-report'),
      name: 'inventory-product-detail-report',
      component: () => import('../views/operations/InventoryProductDetailView.vue'),
      meta: { requiresAuth: true }
    },
    {
      path: '/features/data-table-demo',
      name: 'data-table-demo',
      component: DataTableDemoView,
      meta: { requiresAuth: true }
    },
    {
      path: '/features/:code',
      name: 'feature',
      component: FeatureView,
      meta: { requiresAuth: true }
    }
  ]
})

function permissionCodeForRoute(to: RouteLocationNormalized) {
  if (to.name === 'forbidden' || to.name === 'login') return null
  if (to.name === 'dashboard' || to.name === 'dashboard-realtime') return 'dashboard'
  if (String(to.name).startsWith('hospital-product-')) return 'hospital-product-catalog'
  if (to.name === 'pending-product-approval-detail') return 'pending-product-catalog'
  if (to.params.code) return featureMenuPermissionCode(String(to.params.code))
  const featureMatch = to.path.match(/^\/features\/([^/]+)/)
  return featureMatch ? featureMenuPermissionCode(featureMatch[1]) : null
}

router.beforeEach(async (to) => {
  const authStore = useAuthStore()

  if (to.meta.requiresAuth) {
    if (!authStore.isAuthenticated) {
      // 尝试从 localStorage 恢复（页面刷新场景）
      await authStore.init()
      if (!authStore.isAuthenticated) {
        return { name: 'login', query: { redirect: to.fullPath } }
      }
    }
  }

  if (authStore.displayOnly && to.name !== 'operation-display') {
    return { name: 'operation-display', replace: true }
  }
  if (to.name === 'login' && authStore.isAuthenticated) {
    return { name: 'dashboard' }
  }

  const requiredPermission = permissionCodeForRoute(to)
  if (requiredPermission === 'operation-display' && !authStore.hasPermission('operation-display:read')) {
    return { name: 'forbidden' }
  }
  if (requiredPermission === 'supplier-manufacturer-management') {
    const supplier = authStore.canAccessMenu('supplier-management')
    const manufacturer = authStore.canAccessMenu('manufacturer-management')
    if (!supplier && manufacturer && !to.query.tab) {
      return { path: to.path, query: { ...to.query, tab: 'manufacturer' }, replace: true }
    }
    if (to.query.tab === 'manufacturer' ? !manufacturer : !supplier) {
      return { name: 'forbidden' }
    }
    return true
  }
  if (requiredPermission === 'picking-records') {
    return authStore.canAccessMenu('picking-delivery') ? true : { name: 'forbidden' }
  }
  if (requiredPermission && !authStore.canAccessMenu(requiredPermission)) {
    return { name: 'forbidden' }
  }

  return true
})
