package com.ecampus.config;

import com.ecampus.rbac.AccessLevel;
import com.ecampus.service.AdminPermissionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class AdminMenuInterceptor implements HandlerInterceptor {

    private final AdminPermissionService adminPermissionService;
    private final Map<String, String> routeToMenuMap = new LinkedHashMap<>();

    public AdminMenuInterceptor(AdminPermissionService adminPermissionService) {
        this.adminPermissionService = adminPermissionService;

        // Most specific prefixes first
        routeToMenuMap.put("/admin/master-maintenance/faculty", "MENU-03");
        routeToMenuMap.put("/admin/master-maintenance/batches", "MENU-04");
        routeToMenuMap.put("/admin/master-maintenance/users", "MENU-05");
        routeToMenuMap.put("/admin/master-maintenance/roles", "MENU-06");
        routeToMenuMap.put("/admin/master-maintenance", "MENU-02");

        routeToMenuMap.put("/admin/programs", "MENU-08");
        routeToMenuMap.put("/admin/courses", "MENU-09");
        routeToMenuMap.put("/admin/academicyears", "MENU-11");
        routeToMenuMap.put("/admin/terms", "MENU-12");
        routeToMenuMap.put("/admin/term-courses", "MENU-13");

        routeToMenuMap.put("/admin/registrationopen", "MENU-17");
        routeToMenuMap.put("/admin/saveregistrationdate", "MENU-17");
        routeToMenuMap.put("/admin/electiveregistrationopen", "MENU-18");
        routeToMenuMap.put("/admin/saveelectiveregistrationdate", "MENU-18");
        routeToMenuMap.put("/admin/adddropopen", "MENU-19");
        routeToMenuMap.put("/admin/saveadddropdate", "MENU-19");
        routeToMenuMap.put("/admin/droponlyopen", "MENU-20");
        routeToMenuMap.put("/admin/savedroponlydate", "MENU-20");

        routeToMenuMap.put("/admin/change-password", "MENU-33");
        routeToMenuMap.put("/admin/dashboard", "MENU-01");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String contextPath = request.getContextPath();
        String uri = request.getRequestURI();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }

        String menuId = resolveMenuId(uri);
        if (menuId == null) {
            return true;
        }

        AccessLevel accessLevel = adminPermissionService.getPermission(menuId);
        if (!accessLevel.canView()) {
            response.sendRedirect(contextPath + "/admin/dashboard?denied=" + menuId);
            return false;
        }

        if (accessLevel == AccessLevel.VIEW && isMutatingRequest(request.getMethod(), uri)) {
            response.sendRedirect(contextPath + "/admin/dashboard?viewOnly=" + menuId);
            return false;
        }

        return true;
    }

    private String resolveMenuId(String uri) {
        for (Map.Entry<String, String> entry : routeToMenuMap.entrySet()) {
            if (uri.startsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean isMutatingRequest(String method, String uri) {
        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            return true;
        }
        String lower = uri.toLowerCase();
        return lower.contains("/add")
                || lower.contains("/new")
                || lower.contains("/edit")
                || lower.contains("/save")
                || lower.contains("/update")
                || lower.contains("/delete")
                || lower.contains("/archive")
                || lower.contains("/restore")
                || lower.contains("/pull")
                || lower.contains("/import");
    }
}
