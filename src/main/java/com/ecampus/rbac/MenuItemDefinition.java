package com.ecampus.rbac;

public record MenuItemDefinition(
        String menuId,
        String label,
        String url,
        String parentMenuId,
        String description
) {
}
