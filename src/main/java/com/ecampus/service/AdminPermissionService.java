package com.ecampus.service;

import com.ecampus.rbac.AccessLevel;
import com.ecampus.rbac.MenuItemDefinition;

import java.util.List;
import java.util.Map;

public interface AdminPermissionService {

    AccessLevel getPermission(String roleCode, String menuId);

    AccessLevel getPermission(String menuId);

    boolean canView(String menuId);

    boolean canEdit(String menuId);

    boolean isViewOnly(String menuId);

    List<MenuItemDefinition> getAllMenuDefinitions();

    Map<String, AccessLevel> getAllPermissionsForCurrentUser();

    String getCurrentAdminRoleLabel();
}
