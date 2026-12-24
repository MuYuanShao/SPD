package com.hospital.spd.common;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RbacAuthorizationServiceTest {
    @Test
    void specialtyActionsRequireTheirOwnPermission() {
        var roles=List.of("ROLE_OPERATOR");
        stubPermissions(171L,List.of("high-value-consumables","receiving-order:read","supplier-performance",
                "supplier-performance:write","cold-chain-monitoring","supplier-delivery-ledger-report"));
        assertThat(service.isAllowed(171L,roles,"GET","/api/surgery")).isTrue();
        assertThat(service.isAllowed(171L,roles,"POST","/api/report-center/supplier-delivery-ledger/subscriptions/generate")).isTrue();
        for(String path:List.of("/api/surgery/use","/api/receiving-orders/ocr","/api/receiving-orders/ocr/12/confirm",
                "/api/supplier-performance/review","/api/operational-closure/cold-chain/reagents/open",
                "/api/report-center/inventory-movement-summary/subscriptions"))
            assertThat(service.isAllowed(171L,roles,"POST",path)).as(path).isFalse();
        assertThat(service.isAllowed(171L,roles,"GET","/api/receiving-orders/ocr/12")).isFalse();
        stubPermissions(172L,List.of("high-value-consumables:write","supplier-performance:review",
                "cold-chain-monitoring:write","receiving-order:create"));
        for(String path:List.of("/api/surgery/use","/api/receiving-orders/ocr","/api/receiving-orders/ocr/12/confirm",
                "/api/supplier-performance/review","/api/operational-closure/cold-chain/reagents/open"))
            assertThat(service.isAllowed(172L,roles,"POST",path)).as(path).isTrue();
    }

    @Test
    void sharedDashboardDoesNotGrantBusinessPermissions() {
        stubPermissions(71L, List.of("dashboard", "supply-chain", "inventory-management"));
        stubPermissions(72L, List.of("supply-chain", "udi-traceability", "udi-traceability:write"));
        for (String path : List.of("/api/dashboard", "/api/inventory/balances",
                "/api/udi-traceability/records", "/api/users")) {
            assertThat(service.isAllowed(70L, List.of("ROLE_ADMIN"), "GET", path)).isTrue();
            assertThat(service.isAllowed(71L, List.of("ROLE_OPERATOR"), "GET", path))
                    .as("operator %s", path).isEqualTo(path.equals("/api/dashboard") || path.equals("/api/inventory/balances"));
            assertThat(service.isAllowed(72L, List.of("ROLE_DEPT_USER"), "GET", path))
                    .as("department %s", path).isEqualTo(path.equals("/api/dashboard") || path.equals("/api/udi-traceability/records"));
        }
    }

    @Test
    void signedInUsersCanReadWorkbenchWithoutReportPermissions() {
        for (String path : List.of("/api/dashboard", "/api/dashboard/workbench")) {
            assertThat(service.isAllowed(50L, List.of(), "GET", path)).isTrue();
            assertThat(service.isAllowed(null, List.of(), "GET", path)).isFalse();
            assertThat(service.isAllowed(50L, List.of(), "POST", path)).isFalse();
        }
        assertThat(service.isAllowed(50L, List.of(), "GET", "/api/dashboard/products")).isFalse();
    }

    @Test
    void inventoryScopeUsesOnlyRolesGrantingInventoryRead() {
        var eligible = new OperatorContext.RoleScope(12L, OperatorContext.DATA_SCOPE_CUSTOM);
        when(jdbcTemplate.query(org.mockito.ArgumentMatchers.contains("p.perm_code IN (?)"),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<OperatorContext.RoleScope>>any(),
                eq(50L), eq("inventory-management"))).thenReturn(List.of(eligible));

        assertThat(service.operationScopes(50L, "GET", "/api/inventory/balances")).containsExactly(eligible);
    }

    @Test void noticesAreReadableBySignedInUsersAndPublishableOnlyByAdministrators() {
        var service = new RbacAuthorizationService(mock(JdbcTemplate.class));
        assertThat(service.isAllowed(50L, List.of("ROLE_USER"), "POST", "/api/system-notices/login-delivery")).isTrue();
        assertThat(service.isAllowed(50L, List.of("ROLE_USER"), "PUT", "/api/system-notices/1/read")).isTrue();
        assertThat(service.isAllowed(null, List.of(), "POST", "/api/system-notices/login-delivery")).isFalse();
        assertThat(service.isAllowed(50L, List.of("ROLE_USER"), "POST", "/api/system-notices")).isFalse();
        assertThat(service.isAllowed(50L, List.of("ROLE_ADMIN"), "POST", "/api/system-notices")).isTrue();
    }
    @Test
    void authenticatedUsersCanChangeTheirOwnPasswordWithoutAnAdminPermission() {
        assertThat(service.isAllowed(50L, List.of("ROLE_USER"), "PUT", "/api/auth/password")).isTrue();
        assertThat(service.isAllowed(null, List.of(), "PUT", "/api/auth/password")).isFalse();
        assertThat(service.isAllowed(50L, List.of("ROLE_USER"), "GET", "/api/auth/password")).isFalse();
    }

    @Test
    void assistantRequiresAuthenticatedUserAndOnlyAllowsKnownOperations() {
        assertThat(service.isAllowed(50L, List.of(), "POST", "/api/ai-assistant/chat")).isTrue();
        assertThat(service.isAllowed(50L, List.of(), "GET", "/api/ai-assistant/models")).isTrue();
        assertThat(service.isAllowed(null, List.of(), "POST", "/api/ai-assistant/chat")).isFalse();
        assertThat(service.isAllowed(50L, List.of(), "DELETE", "/api/ai-assistant/chat")).isFalse();
    }

    @Test
    void mobileSigningRoutesRequireSigningPermissionAndDenyUnknownRoutes() {
        stubPermissions(50L, List.of("picking-delivery:write"));
        stubPermissions(51L, List.of("department-consumption:write"));
        assertThat(service.isAllowed(50L, List.of(), "POST", "/api/mobile/operations")).isTrue();
        assertThat(service.isAllowed(51L, List.of(), "POST", "/api/mobile/operations")).isFalse();
        assertThat(service.isAllowed(50L, List.of(), "DELETE", "/api/mobile/operations")).isFalse();
        assertThat(service.isAllowed(50L, List.of(), "GET", "/api/mobile/unknown")).isFalse();
        assertThat(service.isAllowed(51L, List.of(), "GET", "/api/mobile/context")).isTrue();
        assertThat(service.isAllowed(null, List.of(), "GET", "/api/mobile/context")).isFalse();
    }

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final RbacAuthorizationService service = new RbacAuthorizationService(jdbcTemplate);

    @Test
    void warehouseEditingDoesNotGrantCrossCampusAuthorization() {
        String path = "/api/master-data/warehouses/supply-grants";
        stubPermissions(50L, List.of("warehouse-location-management", "warehouse-location-management:write"));
        stubPermissions(51L, List.of("warehouse-location-management:authorize"));
        assertThat(service.isAllowed(50L, List.of(), "GET", path + "/options")).isFalse();
        assertThat(service.isAllowed(50L, List.of(), "POST", path)).isFalse();
        assertThat(service.isAllowed(50L, List.of(), "PUT", path + "/1/revoke")).isFalse();
        assertThat(service.isAllowed(51L, List.of(), "GET", path)).isTrue();
        assertThat(service.isAllowed(51L, List.of(), "POST", path)).isTrue();
        assertThat(service.isAllowed(51L, List.of(), "PUT", path + "/1/revoke")).isTrue();
    }

    @Test
    void labelPrinterCanReadActiveTemplatesAndPrintWithoutTemplateManagementPermission() {
        stubPermissions(50L, List.of("quota-label-unpack", "quota-package-label:print"));
        stubPermissions(51L, List.of("quota-label-unpack"));
        assertThat(service.isAllowed(50L, List.of(), "GET", "/api/print-templates/label-print")).isTrue();
        assertThat(service.isAllowed(50L, List.of(), "PUT", "/api/quota-packages/labels/QA/print")).isTrue();
        assertThat(service.isAllowed(50L, List.of(), "GET", "/api/print-templates")).isFalse();
        assertThat(service.isAllowed(50L, List.of(), "POST", "/api/print-templates")).isFalse();
        assertThat(service.isAllowed(51L, List.of(), "GET", "/api/print-templates/label-print")).isFalse();
        assertThat(service.isAllowed(51L, List.of(), "PUT", "/api/quota-packages/labels/QA/print")).isFalse();
    }

    @Test
    void coldChainOptionsAndRegistrationUseColdChainPermissions() {
        stubPermissions(50L, List.of("cold-chain-monitoring", "cold-chain-monitoring:write"));
        stubPermissions(51L, List.of("cold-chain-monitoring"));
        String prefix = "/api/operational-closure/cold-chain";
        assertThat(service.isAllowed(50L, List.of(), "GET", prefix + "/options")).isTrue();
        assertThat(service.isAllowed(50L, List.of(), "POST", prefix + "/exceptions")).isTrue();
        assertThat(service.isAllowed(51L, List.of(), "GET", prefix + "/options")).isTrue();
        assertThat(service.isAllowed(51L, List.of(), "POST", prefix + "/exceptions")).isFalse();
    }

    @Test
    void recallReceiptQueueAndConfirmationRequirePickingWritePermission() {
        stubPermissions(50L, List.of("picking-delivery:write"));
        stubPermissions(51L, List.of("picking-delivery", "recall-isolation:write"));
        String queue = "/api/operational-closure/picking/recall-receipts";
        assertThat(service.isAllowed(50L, List.of(), "GET", queue)).isTrue();
        assertThat(service.isAllowed(50L, List.of(), "PUT", queue + "/ZH-1")).isTrue();
        assertThat(service.isAllowed(51L, List.of(), "GET", queue)).isFalse();
        assertThat(service.isAllowed(51L, List.of(), "PUT", queue + "/ZH-1")).isFalse();
        for (String page : List.of(queue + "/page", "/api/stock-returns/picking-queue/page")) {
            assertThat(service.isAllowed(50L, List.of(), "GET", page)).isTrue();
            assertThat(service.isAllowed(51L, List.of(), "GET", page)).isFalse();
        }
    }

    @Test
    void inventory_product_report_uses_its_own_permission_for_both_urls() {
        stubPermissions(41L, List.of("inventory-product-detail-report"));
        stubPermissions(42L, List.of("dashboard"));
        for (String path : List.of("/api/report-center/inventory-products", "/api/dashboard/products")) {
            assertThat(service.isAllowed(41L, List.of("ROLE_USER"), "GET", path)).isTrue();
            assertThat(service.isAllowed(42L, List.of("ROLE_USER"), "GET", path)).isFalse();
        }
    }

    @Test
    void user_without_role_permissions_cannot_access_user_management() {
        stubPermissions(8L, List.of());

        assertThat(service.isAllowed(8L, List.of("ROLE_USER"), "GET", "/api/users")).isFalse();
    }

    @Test
    void menu_permission_allows_read_but_not_create_without_button_permission() {
        stubPermissions(9L, List.of("user-management"));

        assertThat(service.isAllowed(9L, List.of("ROLE_OPERATOR"), "GET", "/api/users")).isTrue();
        assertThat(service.isAllowed(9L, List.of("ROLE_OPERATOR"), "POST", "/api/users")).isFalse();
    }

    @Test
    void matching_button_permission_allows_create() {
        stubPermissions(9L, List.of("user-management", "user:create"));

        assertThat(service.isAllowed(9L, List.of("ROLE_OPERATOR"), "POST", "/api/users")).isTrue();
    }
    @Test
    void assignment_options_require_assignment_permission_and_do_not_expose_role_management() {
        stubPermissions(9L, List.of("user-management", "role-permission", "user:update"));
        assertThat(service.isAllowed(9L, List.of(), "GET", "/api/users/assignment-options")).isFalse();
        stubPermissions(10L, List.of("user:assign-role"));
        assertThat(service.isAllowed(10L, List.of(), "GET", "/api/users/assignment-options")).isTrue();
        assertThat(service.isAllowed(10L, List.of(), "GET", "/api/users/roles")).isFalse();
        assertThat(service.isAllowed(10L, List.of(), "POST", "/api/users/assignment-options")).isFalse();
    }

    @Test
    void assigning_roles_to_a_user_requires_user_assign_role_permission() {
        stubPermissions(9L, List.of("role:create"));
        assertThat(service.isAllowed(9L, List.of("ROLE_OPERATOR"), "PUT", "/api/users/roles")).isFalse();

        stubPermissions(10L, List.of("user:assign-role"));
        assertThat(service.isAllowed(10L, List.of("ROLE_OPERATOR"), "PUT", "/api/users/roles")).isTrue();
    }


    @Test
    void administrator_bypasses_permission_lookup() {
        assertThat(service.isAllowed(1L, List.of("ROLE_ADMIN"), "DELETE", "/api/inventory/events/1")).isTrue();
    }

    @Test
    void current_user_endpoint_remains_available_to_every_authenticated_user() {
        assertThat(service.isAllowed(8L, List.of("ROLE_USER"), "GET", "/api/auth/me")).isTrue();
    }

    @Test
    void specific_inventory_feature_is_not_shadowed_by_generic_inventory_prefix() {
        stubPermissions(11L, List.of("batch-price-adjustment"));

        assertThat(service.isAllowed(
                11L,
                List.of("ROLE_OPERATOR"),
                "GET",
                "/api/inventory/batch-price-adjustments"
        )).isTrue();
    }

    @Test
    void operationalClosureCommandsRequireSpecificFeaturePermissions() {
        stubPermissions(12L, List.of("department-consumption:write"));
        assertThat(service.isAllowed(12L, List.of("ROLE_DEPT_USER"), "POST", "/api/operational-closure/consumptions")).isTrue();
        assertThat(service.isAllowed(12L, List.of("ROLE_DEPT_USER"), "POST", "/api/operational-closure/deliveries")).isFalse();
        assertThat(service.isAllowed(12L, List.of("ROLE_DEPT_USER"), "PUT", "/api/operational-closure/settlements/JS001/confirm")).isFalse();
    }

    @Test
    void departmentMenusAllowOnlyTheirOwnReads() {
        var roles = List.of("ROLE_DOCTOR");
        stubPermissions(81L, List.of("department-requisition"));
        stubPermissions(82L, List.of("department-consumption"));
        stubPermissions(83L, List.of("supply-chain"));
        for (String path : List.of("/operational-closure/lists/requisition",
                "/operational-closure/lists/department-requisition", "/operational-closure/requisitions/R1/items",
                "/operational-closure/requisitions/options", "/operational-closure/requisitions/departments/D1/warehouses",
                "/quota-packages/requisition-catalog")) {
            assertThat(service.isAllowed(81L, roles, "GET", "/api" + path)).as(path).isTrue();
            assertThat(service.isAllowed(82L, roles, "GET", "/api" + path)).as(path).isFalse();
            assertThat(service.isAllowed(83L, roles, "GET", "/api" + path)).as(path).isFalse();
        }
        String root = "/api/operational-closure/";
        assertThat(service.isAllowed(81L, roles, "GET", root + "lists/consumption")).isFalse();
        assertThat(service.isAllowed(82L, roles, "GET", root + "lists/consumption")).isTrue();
        stubPermissions(84L, List.of("supply-chain", "department-requisition", "department-consumption"));
        for (String path : List.of("requisitions", "requisitions/smart-analysis",
                "requisitions/from-smart-analysis", "picking/confirm", "consumptions")) {
            assertThat(service.isAllowed(84L, roles, "POST", root + path)).as(path).isFalse();
        }
        for (String path : List.of("requisitions/R1/action", "consumptions/C1/reverse")) {
            assertThat(service.isAllowed(84L, roles, "PUT", root + path)).as(path).isFalse();
        }
        for (String path : List.of("overview", "options", "lists/settlement", "consumptions/options")) {
            assertThat(service.isAllowed(84L, roles, "GET", root + path)).as(path).isFalse();
        }
        stubPermissions(85L, List.of("department-consumption", "department-consumption:write"));
        assertThat(service.isAllowed(85L, roles, "GET", root + "consumptions/options")).isTrue();
        assertThat(service.isAllowed(85L, roles, "POST", root + "consumptions")).isTrue();
        assertThat(service.isAllowed(85L, roles, "PUT", root + "consumptions/C1/reverse")).isFalse();
    }

    @Test
    void requisitionScopeUsesBothReadGrantsButNeverInheritsThemForCreation() {
        service.operationScopes(81L, "GET", "/api/operational-closure/lists/requisition");
        service.operationScopes(81L, "POST", "/api/operational-closure/requisitions");
        org.mockito.Mockito.verify(jdbcTemplate).query(anyString(),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<OperatorContext.RoleScope>>any(),
                eq(81L), eq("department-requisition:read"), eq("department-requisition"));
        org.mockito.Mockito.verify(jdbcTemplate).query(anyString(),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<OperatorContext.RoleScope>>any(),
                eq(81L), eq("department-requisition:create"));
    }

    @Test
    void operationalClosureReadsRequireRequestedListPermission() {
        stubPermissions(13L, List.of("department-requisition:read"));
        assertThat(service.isAllowed(13L, List.of("ROLE_DEPT_USER"), "GET", "/api/operational-closure/lists/department-requisition")).isTrue();
        assertThat(service.isAllowed(13L, List.of("ROLE_DEPT_USER"), "GET", "/api/operational-closure/lists/settlement-reconciliation")).isFalse();
    }

    @Test
    void departmentRequisitionRoutesRequireTheirFineGrainedPermission() {
        stubPermissions(14L, List.of("department-requisition:read", "department-requisition:create"));
        assertThat(service.isAllowed(14L, List.of("ROLE_DEPT_USER"), "GET",
                "/api/operational-closure/requisitions/options")).isTrue();
        assertThat(service.isAllowed(14L, List.of("ROLE_DEPT_USER"), "POST",
                "/api/operational-closure/requisitions")).isTrue();
        assertThat(service.isAllowed(14L, List.of("ROLE_DEPT_USER"), "POST",
                "/api/operational-closure/requisitions/smart-analysis")).isFalse();
        assertThat(service.isAllowed(14L, List.of("ROLE_DEPT_USER"), "POST",
                "/api/operational-closure/picking/confirm-high-value")).isFalse();

        stubPermissions(15L, List.of("department-requisition:smart-analysis", "department-requisition:pick"));
        assertThat(service.isAllowed(15L, List.of("ROLE_OPERATOR"), "POST",
                "/api/operational-closure/requisitions/from-smart-analysis")).isTrue();
        assertThat(service.isAllowed(15L, List.of("ROLE_OPERATOR"), "GET",
                "/api/operational-closure/picking/unique-codes")).isTrue();
    }

    @Test
    void receivingRoutesRequireMatchingActionPermission() {
        stubPermissions(16L, List.of("receiving-order:read", "receiving-order:create", "receiving-order:approve"));

        assertThat(service.isAllowed(16L, List.of("ROLE_OPERATOR"), "GET", "/api/receiving-orders/options/warehouses")).isTrue();
        assertThat(service.isAllowed(16L, List.of("ROLE_OPERATOR"), "POST", "/api/receiving-orders")).isTrue();
        assertThat(service.isAllowed(16L, List.of("ROLE_OPERATOR"), "PUT", "/api/receiving-orders/RK001/approve")).isTrue();
        assertThat(service.isAllowed(16L, List.of("ROLE_OPERATOR"), "PUT", "/api/receiving-orders/RK001/reject")).isFalse();
        assertThat(service.isAllowed(16L, List.of("ROLE_OPERATOR"), "PUT", "/api/receiving-orders/RK001")).isFalse();
    }

    private void stubPermissions(Long userId, List<String> permissions) {
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), eq(userId))).thenReturn(permissions);
    }
    @Test
    void purchaseCreationDoesNotRequireUnrelatedBroadWritePermission() {
        stubPermissions(70L, List.of("purchase-management", "purchase-order:create"));
        assertThat(service.isAllowed(70L, List.of(), "POST", "/api/purchase-orders")).isTrue();
        assertThat(service.isAllowed(70L, List.of(), "PUT", "/api/purchase-orders/PO1/action")).isFalse();
        assertThat(service.isAllowed(70L, List.of(), "POST", "/api/purchase-orders/PO1/attachments")).isFalse();
    }

    @Test
    void purchaseActionGateAcceptsActionRightsAndKeepsDocumentFamiliesSeparate() {
        stubPermissions(71L, List.of("purchase-order:approve"));
        assertThat(service.isAllowed(71L, List.of(), "PUT", "/api/purchase-orders/PO1/action")).isTrue();
        assertThat(service.isAllowed(71L, List.of(), "PUT", "/api/purchase-orders/demands/D1/action")).isFalse();
        assertThat(service.isAllowed(71L, List.of(), "PUT", "/api/purchase-orders/plans/P1/action")).isFalse();
    }

    @Test
    void systemOperationRecordsRequireAuditPermissionAndRemainReadOnly() {
        stubPermissions(80L, List.of("audit-log"));
        stubPermissions(81L, List.of("dashboard"));
        for (String path : List.of("/api/audit-logs", "/api/audit-logs/operation-types", "/api/audit-logs/biz-types", "/api/audit-logs/1")) {
            assertThat(service.isAllowed(80L, List.of(), "GET", path)).isTrue();
            assertThat(service.isAllowed(81L, List.of(), "GET", path)).isFalse();
            assertThat(service.isAllowed(80L, List.of(), "DELETE", path)).isFalse();
        }
    }

}
