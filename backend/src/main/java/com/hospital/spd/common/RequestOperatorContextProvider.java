package com.hospital.spd.common;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

@Component
public class RequestOperatorContextProvider implements OperatorContextProvider {

    @Override
    public OperatorContext current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            Long userId = attributeAsLong(request, "currentUserId");
            String username = attributeAsString(request, "currentUsername");
            Long deptId = attributeAsLong(request, "currentDeptId");
            Integer dataScope = attributeAsInteger(request, "currentDataScope");
            if (userId != null && username != null && !username.isBlank()) {
                List<OperatorContext.RoleScope> scopes = operationScopes(request);
                // Consumers that only understand a single scope must not use an unrelated role's scope.
                if (scopes != null) {
                    var scopeTypes = scopes.stream().map(OperatorContext.RoleScope::scope).distinct().toList();
                    dataScope = scopeTypes.size() == 1 ? scopeTypes.get(0) : OperatorContext.DATA_SCOPE_SELF;
                }
                return new OperatorContext(userId, username, clientIp(request), roles(request), deptId, dataScope, scopes);
            }
        }
        return OperatorContext.system();
    }

    private static List<OperatorContext.RoleScope> operationScopes(HttpServletRequest request) {
        Object value = request.getAttribute("currentOperationScopes");
        if (!(value instanceof List<?> scopes)) return null;
        return scopes.stream().filter(OperatorContext.RoleScope.class::isInstance)
                .map(OperatorContext.RoleScope.class::cast).toList();
    }

    private static Long attributeAsLong(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer attributeAsInteger(HttpServletRequest request, String name) {
        Long value = attributeAsLong(request, name);
        return value == null ? null : value.intValue();
    }

    private static String attributeAsString(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        return value == null ? null : String.valueOf(value);
    }

    private static List<String> roles(HttpServletRequest request) {
        Object value = request.getAttribute("currentRoles");
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of("ROLE_USER");
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
