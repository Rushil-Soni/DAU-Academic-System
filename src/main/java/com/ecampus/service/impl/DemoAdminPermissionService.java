package com.ecampus.service.impl;

import com.ecampus.rbac.AccessLevel;
import com.ecampus.rbac.MenuItemDefinition;
import com.ecampus.service.AdminPermissionService;
import com.ecampus.session.SessionConstants;
import com.ecampus.util.LoggedUser;
import com.ecampus.util.UserRoles;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service("adminPerm")
public class DemoAdminPermissionService implements AdminPermissionService {

    private static final List<MenuItemDefinition> MENU_DEFINITIONS = List.of(
            new MenuItemDefinition("MENU-01", "Dashboard", "/admin/dashboard", null, "Primary admin landing workspace"),
            new MenuItemDefinition("MENU-02", "Master Maintenance", "/admin/master-maintenance", null, "Centralized maintenance hub"),
            new MenuItemDefinition("MENU-03", "Faculty Management", "/admin/master-maintenance/faculty", "MENU-02", "Manage faculty accounts"),
            new MenuItemDefinition("MENU-04", "Batches & Student Import", "/admin/master-maintenance/batches", "MENU-02", "Manage batches and CSV student import"),
            new MenuItemDefinition("MENU-05", "User Management", "/admin/master-maintenance/users", "MENU-02", "Manage non-student operators"),
            new MenuItemDefinition("MENU-06", "Role Master", "/admin/master-maintenance/roles", "MENU-02", "Manage RBAC roles"),
            new MenuItemDefinition("MENU-07", "Masters", "#", null, "Programs and courses dropdown"),
            new MenuItemDefinition("MENU-08", "Programs", "/admin/programs", "MENU-07", "Degree programs and schemes"),
            new MenuItemDefinition("MENU-09", "Courses", "/admin/courses/master-list", "MENU-07", "Master course catalog"),
            new MenuItemDefinition("MENU-10", "Terms", "#", null, "Academic lifecycle dropdown"),
            new MenuItemDefinition("MENU-11", "Define Next Acad-Year", "/admin/academicyears/add", "MENU-10", "Initialize next academic year"),
            new MenuItemDefinition("MENU-12", "Add Next Term", "/admin/terms/add", "MENU-10", "Activate Autumn/Winter/Summer term"),
            new MenuItemDefinition("MENU-13", "Term Courses", "/admin/term-courses", "MENU-10", "Configure term course offerings"),
            new MenuItemDefinition("MENU-14", "Move to Next Acad-Year", "#", "MENU-10", "Year-end rollover action"),
            new MenuItemDefinition("MENU-15", "Registration", "#", null, "Enrollment windows dropdown"),
            new MenuItemDefinition("MENU-16", "Open Registration", "#", "MENU-15", "Nested registration windows"),
            new MenuItemDefinition("MENU-17", "Semester Registration", "/admin/registrationopen", "MENU-16", "Schedule semester registration"),
            new MenuItemDefinition("MENU-18", "Elective Registration", "/admin/electiveregistrationopen", "MENU-16", "Schedule elective registration"),
            new MenuItemDefinition("MENU-19", "Open Add/Drop", "/admin/adddropopen", "MENU-15", "Schedule Add/Drop window"),
            new MenuItemDefinition("MENU-20", "Open Drop Only", "/admin/droponlyopen", "MENU-15", "Schedule Drop-Only window"),
            new MenuItemDefinition("MENU-21", "Result", "#", null, "Examination & results dropdown"),
            new MenuItemDefinition("MENU-22", "Upload Grade", "#", "MENU-21", "Grade intake console"),
            new MenuItemDefinition("MENU-23", "Revise I-Grade", "#", "MENU-21", "Incomplete grade revision"),
            new MenuItemDefinition("MENU-24", "Modify Grade", "#", "MENU-21", "Grade modification processing"),
            new MenuItemDefinition("MENU-25", "Compute SPI[/CPI]", "#", "MENU-21", "Compute SPI/CPI"),
            new MenuItemDefinition("MENU-26", "Compute Final CPI", "#", "MENU-21", "Compute graduating CPI"),
            new MenuItemDefinition("MENU-27", "Reports", "#", null, "Institutional reports dropdown"),
            new MenuItemDefinition("MENU-28", "Results Report", "#", "MENU-27", "Result broadsheets"),
            new MenuItemDefinition("MENU-29", "Registrations Report", "#", "MENU-27", "Enrollment manifests"),
            new MenuItemDefinition("MENU-30", "Students Data Report", "#", "MENU-27", "Student demographic exports"),
            new MenuItemDefinition("MENU-31", "Course Data Report", "#", "MENU-27", "Course allocation summaries"),
            new MenuItemDefinition("MENU-32", "Utilities", "#", null, "Admin account utilities"),
            new MenuItemDefinition("MENU-33", "Change Password", "/admin/change-password", "MENU-32", "Update own password"),
            new MenuItemDefinition("MENU-34", "Logout", "/logout", "MENU-32", "End authenticated session")
    );

    private final Map<String, Map<String, AccessLevel>> roleMatrix = new LinkedHashMap<>();

    public DemoAdminPermissionService() {
        initRoleMatrix();
    }

    private void initRoleMatrix() {
        // 901: Super Admin - Full EDIT access on every menu
        Map<String, AccessLevel> superAdmin = new LinkedHashMap<>();
        for (MenuItemDefinition item : MENU_DEFINITIONS) {
            superAdmin.put(item.menuId(), AccessLevel.EDIT);
        }
        roleMatrix.put(UserRoles.ADMIN, superAdmin);

        // 920: Limited Power Admin - Academic setup EDIT, Courses/Registration/Reports VIEW, Master Maintenance/Result NONE
        Map<String, AccessLevel> limitedAdmin = new LinkedHashMap<>();
        for (MenuItemDefinition item : MENU_DEFINITIONS) {
            limitedAdmin.put(item.menuId(), AccessLevel.NONE);
        }
        limitedAdmin.put("MENU-01", AccessLevel.EDIT);
        limitedAdmin.put("MENU-07", AccessLevel.EDIT);
        limitedAdmin.put("MENU-08", AccessLevel.EDIT);
        limitedAdmin.put("MENU-09", AccessLevel.VIEW);
        limitedAdmin.put("MENU-10", AccessLevel.EDIT);
        limitedAdmin.put("MENU-11", AccessLevel.EDIT);
        limitedAdmin.put("MENU-12", AccessLevel.EDIT);
        limitedAdmin.put("MENU-13", AccessLevel.EDIT);
        limitedAdmin.put("MENU-15", AccessLevel.VIEW);
        limitedAdmin.put("MENU-16", AccessLevel.VIEW);
        limitedAdmin.put("MENU-17", AccessLevel.VIEW);
        limitedAdmin.put("MENU-18", AccessLevel.VIEW);
        limitedAdmin.put("MENU-19", AccessLevel.VIEW);
        limitedAdmin.put("MENU-20", AccessLevel.VIEW);
        limitedAdmin.put("MENU-27", AccessLevel.VIEW);
        limitedAdmin.put("MENU-28", AccessLevel.VIEW);
        limitedAdmin.put("MENU-29", AccessLevel.VIEW);
        limitedAdmin.put("MENU-30", AccessLevel.VIEW);
        limitedAdmin.put("MENU-31", AccessLevel.VIEW);
        limitedAdmin.put("MENU-32", AccessLevel.EDIT);
        limitedAdmin.put("MENU-33", AccessLevel.EDIT);
        limitedAdmin.put("MENU-34", AccessLevel.EDIT);
        roleMatrix.put(UserRoles.ADMIN_LIMITED, limitedAdmin);

        // 921: Viewer Admin - Strictly VIEW-only on Dashboard, Masters, Term Courses, Reports; NONE on writes/maintenance
        Map<String, AccessLevel> viewerAdmin = new LinkedHashMap<>();
        for (MenuItemDefinition item : MENU_DEFINITIONS) {
            viewerAdmin.put(item.menuId(), AccessLevel.NONE);
        }
        viewerAdmin.put("MENU-01", AccessLevel.VIEW);
        viewerAdmin.put("MENU-07", AccessLevel.VIEW);
        viewerAdmin.put("MENU-08", AccessLevel.VIEW);
        viewerAdmin.put("MENU-09", AccessLevel.VIEW);
        viewerAdmin.put("MENU-10", AccessLevel.VIEW);
        viewerAdmin.put("MENU-13", AccessLevel.VIEW);
        viewerAdmin.put("MENU-27", AccessLevel.VIEW);
        viewerAdmin.put("MENU-28", AccessLevel.VIEW);
        viewerAdmin.put("MENU-29", AccessLevel.VIEW);
        viewerAdmin.put("MENU-30", AccessLevel.VIEW);
        viewerAdmin.put("MENU-31", AccessLevel.VIEW);
        viewerAdmin.put("MENU-32", AccessLevel.EDIT);
        viewerAdmin.put("MENU-33", AccessLevel.EDIT);
        viewerAdmin.put("MENU-34", AccessLevel.EDIT);
        roleMatrix.put(UserRoles.ADMIN_VIEWER, viewerAdmin);
    }

    @Override
    public AccessLevel getPermission(String roleCode, String menuId) {
        if (roleCode == null || menuId == null) {
            return AccessLevel.NONE;
        }
        Map<String, AccessLevel> permissions = roleMatrix.get(roleCode);
        if (permissions == null) {
            return AccessLevel.NONE;
        }
        return permissions.getOrDefault(menuId, AccessLevel.NONE);
    }

    @Override
    public AccessLevel getPermission(String menuId) {
        return getPermission(resolveCurrentRoleCode(), menuId);
    }

    @Override
    public boolean canView(String menuId) {
        return getPermission(menuId).canView();
    }

    @Override
    public boolean canEdit(String menuId) {
        return getPermission(menuId).canEdit();
    }

    @Override
    public boolean isViewOnly(String menuId) {
        return getPermission(menuId) == AccessLevel.VIEW;
    }

    @Override
    public List<MenuItemDefinition> getAllMenuDefinitions() {
        return MENU_DEFINITIONS;
    }

    @Override
    public Map<String, AccessLevel> getAllPermissionsForCurrentUser() {
        String roleCode = resolveCurrentRoleCode();
        Map<String, AccessLevel> permissions = roleMatrix.get(roleCode);
        if (permissions == null) {
            return Map.of();
        }
        return new LinkedHashMap<>(permissions);
    }

    @Override
    public String getCurrentAdminRoleLabel() {
        String roleCode = resolveCurrentRoleCode();
        if (UserRoles.ADMIN.equals(roleCode)) {
            return "Super Admin (901)";
        }
        if (UserRoles.ADMIN_LIMITED.equals(roleCode)) {
            return "Limited Power Admin (920)";
        }
        if (UserRoles.ADMIN_VIEWER.equals(roleCode)) {
            return "Viewer Admin (921)";
        }
        return "Non-Admin";
    }

    private String resolveCurrentRoleCode() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            HttpSession session = attrs.getRequest().getSession(false);
            if (session != null) {
                Object obj = session.getAttribute(SessionConstants.CURRENT_USER);
                if (obj instanceof LoggedUser loggedUser && loggedUser.getRoleCode() != null) {
                    return loggedUser.getRoleCode();
                }
            }
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null) {
            for (GrantedAuthority authority : auth.getAuthorities()) {
                String role = authority.getAuthority();
                if ("ADMIN".equals(role)) return UserRoles.ADMIN;
                if ("ADMINLIMITED".equals(role)) return UserRoles.ADMIN_LIMITED;
                if ("ADMINVIEWER".equals(role)) return UserRoles.ADMIN_VIEWER;
            }
        }
        return null;
    }
}
