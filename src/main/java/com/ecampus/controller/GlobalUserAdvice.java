package com.ecampus.controller;

import com.ecampus.service.AdminPermissionService;
import com.ecampus.service.GlobalConstantsService;
import com.ecampus.session.SessionConstants;
import com.ecampus.util.LoggedUser;
import jakarta.servlet.http.HttpSession;

import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
public class GlobalUserAdvice {

    private final GlobalConstantsService globalConstantsService;
    private final AdminPermissionService adminPermissionService;

    public GlobalUserAdvice(GlobalConstantsService globalConstantsService,
                            AdminPermissionService adminPermissionService) {
        this.globalConstantsService = globalConstantsService;
        this.adminPermissionService = adminPermissionService;
    }

    @ModelAttribute
    public void addGlobalAttributes(Model model,HttpSession session) {

        LoggedUser currentUser = session == null
                ? null
                : (LoggedUser) session.getAttribute(SessionConstants.CURRENT_USER);

        model.addAttribute("currentUser", currentUser);
        if (currentUser != null && currentUser.isAdmin()) {
            model.addAttribute("adminRoleLabel", adminPermissionService.getCurrentAdminRoleLabel());
            model.addAttribute("adminMenuPermissions", adminPermissionService.getAllPermissionsForCurrentUser());
            model.addAttribute("adminMenuDefs", adminPermissionService.getAllMenuDefinitions());
        }
        model.addAttribute(
                "currentAcademicYearName",
                getDisplayValue(globalConstantsService.getCurrentAcademicYearName()));

        model.addAttribute(
                "currentTermName",
                getDisplayValue(globalConstantsService.getCurrentTermName()));
    }

    private String getDisplayValue(String value) {
        if (value == null || value.isBlank()) {
            return "Not Set";
        }
        return value;
    }
}
