package com.hospital.spd.common;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves every authenticated API request to a persisted RBAC permission code.
 */
@Service
public class RbacAuthorizationService {

    private static final Map<String, String> FEATURE_BY_PREFIX = featurePrefixes();

    private final JdbcTemplate jdbcTemplate;

    public RbacAuthorizationService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Display-only accounts must not inherit shared workbench and announcement APIs. */
    static boolean displaySessionAllows(List<String> roles, List<String> permissions, String method, String requestPath) {
        if (roles.contains("ROLE_ADMIN") || !permissions.contains("operation-display")
                || permissions.stream().anyMatch(code -> !code.contains(":")
                    && !List.of("operation-display", "operations-decision", "dashboard").contains(code))) return true;
        String path = normalizePath(requestPath);
        return ("GET".equalsIgnoreCase(method) && (path.equals("/operation-cockpit/display") || path.equals("/auth/me")))
                || ("PUT".equalsIgnoreCase(method) && path.equals("/auth/password"));
    }

    public boolean isAllowed(Long userId, List<String> roles, String method, String requestPath) {
        String path = normalizePath(requestPath);
        if (path.equals("/operation-cockpit/display")) {
            if (userId == null || !"GET".equalsIgnoreCase(method)) return false;
            if (roles != null && roles.contains("ROLE_ADMIN")) return true;
            return permissionCodes(userId).containsAll(List.of("operation-display", "operation-display:read"));
        }
        if (path.equals("/dashboard") || path.equals("/dashboard/workbench")) {
            return userId != null && "GET".equalsIgnoreCase(method);
        }
        if (roles != null && roles.contains("ROLE_ADMIN")) {
            return true;
        }

        if (path.equals("/system-notices/login-delivery")) {
            return userId != null && "POST".equalsIgnoreCase(method);
        }
        if (path.matches("/system-notices/[0-9]+/read")) {
            return userId != null && "PUT".equalsIgnoreCase(method);
        }
        if ((path.equals("/ai-assistant/models") && "GET".equalsIgnoreCase(method))
                || (path.equals("/ai-assistant/chat") && "POST".equalsIgnoreCase(method))) {
            return userId != null;
        }
        if ("/auth/me".equals(path)) {
            return true;
        }
        if ("/auth/password".equals(path)) {
            return userId != null && "PUT".equalsIgnoreCase(method);
        }
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }

        if (path.equals("/mobile/context")) {
            return userId != null && "GET".equalsIgnoreCase(method);
        }
        if ("GET".equalsIgnoreCase(method) && path.matches("/mobile/operations/[0-9a-fA-F-]{36}")) {
            List<String> permissions=permissionCodes(userId);
            return userId!=null && (permissions.contains("picking-delivery:write") || permissions.contains("department-requisition:pick") || permissions.contains("department-consumption:write"));
        }

        if (path.equals("/purchase-orders") || path.startsWith("/purchase-orders/")) {
            if (userId == null) return false;
            List<String> permissions = permissionCodes(userId);
            return purchasePermissions(method, path).stream().anyMatch(permissions::contains);
        }

        String requiredPermission = requiredPermission(method, path);
        if (requiredPermission == null || userId == null) {
            return false;
        }
        List<String> permissions = permissionCodes(userId);
        return acceptedGrants(requiredPermission).stream().anyMatch(permissions::contains);
    }

    /** A requisition menu grants reads only. Keep explicit legacy read grants and their role scopes. */
    public static List<String> acceptedGrants(String permission) {
        if ("insurance-dictionary:read".equals(permission))
            return List.of("hospital-product-catalog", "pending-product-catalog", "field-option-management",
                    "hospital-product-catalog:write", "pending-product-catalog:write", "field-option-management:write");
        if ("department-requisition:read".equals(permission)) {
            return List.of(permission, "department-requisition");
        }
        return permission == null ? List.of() : List.of(permission);
    }

    public List<String> permissionCodes(Long userId) {
        if (userId == null) {
            return List.of();
        }
        return jdbcTemplate.queryForList("""
                SELECT DISTINCT p.perm_code
                  FROM sys_user_role_effective ur
                  JOIN sys_role r ON r.role_id = ur.role_id AND r.deleted = 0 AND r.status = 1
                  JOIN sys_role_perm rp ON rp.role_id = r.role_id
                  JOIN sys_permission p ON p.perm_id = rp.perm_id AND p.deleted = 0 AND p.status = 1
                 WHERE ur.user_id = ?
                 ORDER BY p.perm_code
                """, String.class, userId);
    }

    List<OperatorContext.RoleScope> operationScopes(Long userId, String method, String requestPath) {
        String path = normalizePath(requestPath);
        List<String> required;
        if (path.equals("/purchase-orders") || path.startsWith("/purchase-orders/")) {
            required = purchasePermissions(method, path);
        } else if ("GET".equalsIgnoreCase(method) && path.matches("/mobile/operations/[0-9a-fA-F-]{36}")) {
            required = List.of("picking-delivery:write", "department-requisition:pick", "department-consumption:write");
        } else {
            String code = requiredPermission(method, path);
            required = acceptedGrants(code);
        }
        if (required.isEmpty()) return List.of();
        var args = new java.util.ArrayList<Object>();
        args.add(userId);
        args.addAll(required);
        return jdbcTemplate.query("""
                SELECT DISTINCT r.role_id, r.data_scope
                  FROM sys_user_role_effective ur
                  JOIN sys_role r ON r.role_id = ur.role_id AND r.deleted = 0 AND r.status = 1
                  JOIN sys_role_perm rp ON rp.role_id = r.role_id
                  JOIN sys_permission p ON p.perm_id = rp.perm_id AND p.deleted = 0 AND p.status = 1
                 WHERE ur.user_id = ? AND p.perm_code IN (%s)
                """.formatted(String.join(",", java.util.Collections.nCopies(required.size(), "?"))),
                (rs, row) -> new OperatorContext.RoleScope(rs.getLong("role_id"), rs.getInt("data_scope")),
                args.toArray());
    }

    private static String requiredPermission(String method, String path) {
        String verb = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (path.equals("/operation-cockpit/display")) return "GET".equals(verb) ? "operation-display:read" : null;
        if (path.equals("/surgery") || path.startsWith("/surgery/"))
            return isRead(verb) ? "high-value-consumables" : "high-value-consumables:write";
        if (path.startsWith("/receiving-orders/ocr/") || path.equals("/receiving-orders/ocr"))
            return "receiving-order:create";
        if (path.equals("/supplier-performance") || path.startsWith("/supplier-performance/")) {
            if (isRead(verb) || path.equals("/supplier-performance/appeal")) return "supplier-performance";
            if (path.equals("/supplier-performance/review")) return "supplier-performance:review";
            return "supplier-performance:write";
        }
        if (path.matches("/report-center/(supplier-delivery-ledger|centralized-procurement-progress|inventory-movement-summary)/subscriptions(/.*)?"))
            return path.split("/")[2] + "-report";
        if ("GET".equals(verb) && path.equals("/system/field-options/insurance/options")) return "insurance-dictionary:read";
        if (path.equals("/master-data/warehouses/supply-grants") || path.startsWith("/master-data/warehouses/supply-grants/")) {
            return "warehouse-location-management:authorize";
        }
        if ("PUT".equals(verb) && path.matches("/quota-packages/labels/[^/]+/repack")) {
            return "quota-packing-task:create";
        }
        if (path.equals("/quota-packages/requisition-catalog") && "GET".equals(verb)) {
            return "department-requisition:read";
        }
        if (("/print-templates/label-print".equals(path) && "GET".equals(verb))
                || ("PUT".equals(verb) && path.matches("/quota-packages/labels/[^/]+/print"))) {
            return "quota-package-label:print";
        }
        if (path.equals("/stock-returns") || path.startsWith("/stock-returns/")) {
            if (("/stock-returns/picking-queue".equals(path) || "/stock-returns/picking-queue/page".equals(path)) && "GET".equals(verb)) return "picking-delivery:write";
            if ("PUT".equals(verb) && path.matches("/stock-returns/(periods/[^/]+|[^/]+/credit)")) return "settlement-reconciliation:write";
            if (path.matches("/stock-returns/[^/]+/warehouse-confirm") && "PUT".equals(verb)) return "picking-delivery:write";
            return "GET".equals(verb) ? "stock-return" : "stock-return:write";
        }

        if (path.startsWith("/mobile/")) {
            if(path.startsWith("/mobile/picking/")) {
                boolean read="GET".equals(verb) && (path.equals("/mobile/picking/tasks") || path.matches("/mobile/picking/tasks/[0-9]+") || path.equals("/mobile/picking/orders") || path.matches("/mobile/picking/orders/[0-9]+"));
                boolean write="POST".equals(verb) && (List.of("/mobile/picking/scans/resolve","/mobile/picking/operations/validate","/mobile/picking/operations/recover","/mobile/picking/operations").contains(path) || path.matches("/mobile/picking/orders/[0-9]+/scans/resolve"));
                return read||write?"department-requisition:pick":null;
            }
            if(path.startsWith("/mobile/consumption/")) return "POST".equals(verb) && List.of("/mobile/consumption/packages/resolve","/mobile/consumption/operations/validate","/mobile/consumption/operations/recover","/mobile/consumption/operations").contains(path)?"department-consumption:write":null;
            boolean signingRead = "GET".equals(verb) && (path.equals("/mobile/tasks")
                    || path.matches("/mobile/tasks/SIGN_DELIVERY/[0-9]+")
                    || path.matches("/mobile/operations/[0-9a-fA-F-]{36}"));
            boolean signingWrite = "POST".equals(verb) && List.of("/mobile/scans/resolve",
                    "/mobile/operations/validate", "/mobile/operations/recover", "/mobile/operations").contains(path);
            return signingRead || signingWrite ? "picking-delivery:write" : null;
        }

        if (path.startsWith("/users")) {
            return userManagementPermission(verb, path);
        }
        if (path.startsWith("/operational-closure")) {
            return operationalClosurePermission(verb, path);
        }
        if (path.startsWith("/receiving-orders")) {
            return receivingOrderPermission(verb, path);
        }
        if (path.startsWith("/features/")) {
            String featureCode = path.substring("/features/".length()).split("/")[0];
            return isRead(verb) ? featureCode : featureCode + ":write";
        }

        String featureCode = FEATURE_BY_PREFIX.entrySet().stream()
                .filter(entry -> path.equals(entry.getKey()) || path.startsWith(entry.getKey() + "/"))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
        if (featureCode == null) {
            return null;
        }
        return isRead(verb) ? featureCode : featureCode + ":write";
    }

    // Action endpoints share a URL; the service still checks the exact action from the request body.
    private static List<String> purchasePermissions(String method, String path) {
        String verb = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (isRead(verb)) {
            return path.equals("/purchase-orders/smart-replenishment-analysis")
                    ? List.of("purchase-demand:create") : List.of("purchase-management");
        }
        if ("POST".equals(verb)) {
            if (path.equals("/purchase-orders/control/approve")) return List.of("purchase-demand:review");
            if (path.startsWith("/purchase-orders/control/")) return List.of("purchase-demand:create");
            if (path.equals("/purchase-orders") || path.equals("/purchase-orders/demand-conversions")) return List.of("purchase-order:create");
            if (path.equals("/purchase-orders/demands")) return List.of("purchase-demand:create");
            if (path.matches("/purchase-orders/[^/]+/remarks")) return List.of("purchase-order:remark");
            if (path.matches("/purchase-orders/[^/]+/attachments")) return List.of("purchase-order:attachment");
        }
        if ("PUT".equals(verb)) {
            if (path.matches("/purchase-orders/demands/[^/]+/action")) {
                return List.of("purchase-demand:submit", "purchase-demand:review", "purchase-demand:reject");
            }
            if (path.matches("/purchase-orders/[^/]+/action")) {
                return List.of("purchase-order:submit", "purchase-order:approve", "purchase-order:reject",
                        "purchase-order:send", "purchase-order:close", "purchase-order:void");
            }
        }
        return List.of();
    }

    private static String operationalClosurePermission(String verb, String path) {
        if (path.equals("/operational-closure/department-policy") || path.startsWith("/operational-closure/department-policy/"))
            return "system-config:write";
        if (path.equals("/operational-closure/picking-cancel") || path.equals("/operational-closure/picking-timeouts") || path.startsWith("/operational-closure/picking-timeouts/"))
            return "department-requisition:pick";
        if (path.startsWith("/operational-closure/requisitions/smart-analysis")
                || path.startsWith("/operational-closure/requisitions/from-smart-analysis")) {
            return "department-requisition:smart-analysis";
        }
        if (path.startsWith("/operational-closure/requisitions/") && path.endsWith("/action")) {
            return "department-requisition:approve";
        }
        if (path.equals("/operational-closure/requisitions")) {
            return isRead(verb) ? "department-requisition:read" : "department-requisition:create";
        }
        if (path.startsWith("/operational-closure/requisitions/")) {
            return isRead(verb) ? "department-requisition:read" : null;
        }
        if (path.equals("/operational-closure/consumptions/options")) {
            return isRead(verb) ? "department-consumption:write" : null;
        }
        if (path.equals("/operational-closure/picking/recall-receipts")
                || path.startsWith("/operational-closure/picking/recall-receipts/")) {
            return ("GET".equals(verb) && (path.equals("/operational-closure/picking/recall-receipts")
                    || path.equals("/operational-closure/picking/recall-receipts/page")))
                    || ("PUT".equals(verb) && path.matches("/operational-closure/picking/recall-receipts/[^/]+"))
                    ? "picking-delivery:write" : null;
        }
        if (path.startsWith("/operational-closure/picking")) {
            return "department-requisition:pick";
        }
        String featureCode;
        if (path.equals("/operational-closure/overview") || path.equals("/operational-closure/options")) {
            featureCode = "operational-closure";
        } else if (path.matches("/operational-closure/red-flush/[^/]+") && "GET".equals(verb)) {
            featureCode = "red-flush-management";
        } else if (path.startsWith("/operational-closure/lists/")) {
            if (!isRead(verb)) return null;
            String type = path.substring("/operational-closure/lists/".length()).split("/")[0];
            if ("requisition".equals(type) || "department-requisition".equals(type)) {
                return "department-requisition:read";
            }
            featureCode = switch (type) {
                case "shortage" -> "shortage-reminder";
                case "delivery" -> "picking-delivery";
                case "consumption" -> "department-consumption";
                case "red-flush" -> "red-flush-management";
                case "settlement", "settlement-reconciliation" -> "settlement-reconciliation";
                case "pda" -> "pda-offline-record";
                case "cold-chain", "risk" -> "cold-chain-monitoring";
                case "recall" -> "recall-isolation";
                case "high-value" -> "high-value-consumables";
                default -> null;
            };
        } else if (path.startsWith("/operational-closure/shortage/smart-analysis")) {
            featureCode = "replenishment-task";
        } else if (path.startsWith("/operational-closure/shortage")) {
            featureCode = "shortage-reminder";
        } else if (path.startsWith("/operational-closure/requisitions")) {
            featureCode = "department-requisition";
        } else if (path.startsWith("/operational-closure/deliveries") || path.startsWith("/operational-closure/picking")) {
            featureCode = "picking-delivery";
        } else if (path.contains("/reverse")) {
            featureCode = "reverse-consumption";
        } else if (path.startsWith("/operational-closure/consumptions")) {
            featureCode = "department-consumption";
        } else if (path.startsWith("/operational-closure/settlements")) {
            featureCode = "settlement-reconciliation";
        } else if (path.startsWith("/operational-closure/pda")) {
            featureCode = "pda-offline-record";
        } else if (path.startsWith("/operational-closure/cold-chain")) {
            featureCode = "cold-chain-monitoring";
        } else if (path.startsWith("/operational-closure/recalls")) {
            featureCode = "recall-isolation";
        } else if (path.startsWith("/operational-closure/high-value")) {
            featureCode = "high-value-consumables";
        } else {
            featureCode = null;
        }
        return featureCode == null ? null : isRead(verb) ? featureCode : featureCode + ":write";
    }

    private static String receivingOrderPermission(String verb, String path) {
        if (isRead(verb)) return "receiving-order:read";
        if ("POST".equals(verb) && path.startsWith("/receiving-orders/putaway/")) return "receiving-acceptance:write";
        if (path.endsWith("/approve")) return "receiving-order:approve";
        if (path.endsWith("/reject")) return "receiving-order:reject";
        if (path.endsWith("/action")) return "receiving-acceptance:write";
        if ("POST".equals(verb) && "/receiving-orders".equals(path)) return "receiving-order:create";
        if ("PUT".equals(verb) && path.matches("/receiving-orders/[^/]+")) return "receiving-order:update";
        return "receiving-order:read";
    }

    private static String userManagementPermission(String verb, String path) {
        if (path.startsWith("/users/emergency-grants")) return "user:assign-role";
        if (path.equals("/users/assignment-options")) {
            return "GET".equals(verb) ? "user:assign-role" : null;
        }
        if (path.equals("/users/roles") && "PUT".equals(verb)) {
            return "user:assign-role";
        }
        if (path.startsWith("/users/roles")) {
            if (isRead(verb)) return "role-permission";
            if (path.equals("/users/roles/permissions")) return "role:assign-permission";
            if (path.equals("/users/roles/data-permission")) return "role:data-permission";
            if (path.equals("/users/roles/delete")) return "role:delete";
            if (path.matches("/users/roles/\\d+")) return "role:update";
            return "role:create";
        }
        if (path.equals("/users/permissions")) return "role-permission";
        if (path.equals("/users/departments/options")) return "user-management";
        if (isRead(verb)) return "user-management";
        if (path.equals("/users/reset-password")) return "user:reset-password";
        if (path.equals("/users/delete")) return "user:delete";
        if (path.equals("/users/roles")) return "user:assign-role";
        if (path.matches("/users/staff/\\d+")) return "user:update";
        if (path.matches("/users/\\d+")) return "user:update";
        return "user:create";
    }

    private static boolean isRead(String method) {
        return "GET".equals(method) || "HEAD".equals(method);
    }

    private static String normalizePath(String requestPath) {
        String path = requestPath == null || requestPath.isBlank() ? "/" : requestPath;
        int queryIndex = path.indexOf('?');
        if (queryIndex >= 0) path = path.substring(0, queryIndex);
        return path.startsWith("/api/") ? path.substring(4) : path;
    }

    private static Map<String, String> featurePrefixes() {
        Map<String, String> prefixes = new LinkedHashMap<>();
        prefixes.put("/master-data/department-warehouse-catalogs", "department-warehouse-catalog");
        prefixes.put("/master-data/hospital-products", "hospital-product-catalog");
        prefixes.put("/master-data/manufacturers", "manufacturer-management");
        prefixes.put("/master-data/departments", "department-management");
        prefixes.put("/master-data/warehouses", "warehouse-location-management");
        prefixes.put("/master-data/suppliers", "supplier-management");
        prefixes.put("/master-data/campuses", "campus-management");
        prefixes.put("/pending-product-applications", "pending-product-catalog");
        prefixes.put("/purchase-orders", "purchase-management");
        prefixes.put("/receiving-orders", "receiving-acceptance");
        prefixes.put("/inventory/batch-price-adjustments", "batch-price-adjustment");
        prefixes.put("/inventory/stocktaking", "stocktaking-management");
        prefixes.put("/inventory/events", "inventory-events");
        prefixes.put("/inventory", "inventory-management");
        prefixes.put("/quota-packages/templates", "quota-template-maintenance");
        prefixes.put("/quota-packages/safety", "quota-safety-stock");
        prefixes.put("/quota-packages/packing-tasks", "packing-task-confirmation");
        prefixes.put("/quota-packages/labels", "quota-label-unpack");
        prefixes.put("/quota-packages/packable-loose-stock", "packable-loose-snapshot");
        prefixes.put("/quota-packages/events", "quota-package-events");
        prefixes.put("/quota-packages", "quota-package-template");
        prefixes.put("/udi-traceability", "udi-traceability");
        prefixes.put("/invoices", "invoice-management");
        prefixes.put("/licenses", "license-management");
        prefixes.put("/print-templates", "print-template-settings");
        prefixes.put("/audit-logs", "audit-log");
        prefixes.put("/operational-closure", "operational-closure");
        prefixes.put("/approval-flows", "approval-flow-settings");
        prefixes.put("/system/field-options", "field-option-management");
        prefixes.put("/mcp-phase3", "system-config");
        prefixes.put("/system-config", "system-config");
        prefixes.put("/config-hit-explanation", "config-hit-explanation");
        prefixes.put("/report-center/supplier-delivery-ledger", "supplier-delivery-ledger-report");
        prefixes.put("/report-center/centralized-procurement-progress", "centralized-procurement-progress-report");
        prefixes.put("/report-center/inventory-movement-summary", "inventory-movement-summary-report");
        prefixes.put("/report-center/inventory-products", "inventory-product-detail-report");
        prefixes.put("/dashboard/products", "inventory-product-detail-report");
        prefixes.put("/report-center", "spd-his-reconciliation-report");
        prefixes.put("/operation-cockpit", "operation-cockpit");
        prefixes.put("/dashboard", "dashboard");
        prefixes.put("/modules", "dashboard");
        // Prefixes are deliberately ordered from most specific to least specific.
        // Map.copyOf does not guarantee iteration order, which could make a broad
        // prefix such as /inventory shadow /inventory/batch-price-adjustments.
        return java.util.Collections.unmodifiableMap(prefixes);
    }
}
