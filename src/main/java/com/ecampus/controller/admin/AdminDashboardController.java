package com.ecampus.controller.admin;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.model.Users;
import com.ecampus.repository.UserRepository;

@Controller
@RequestMapping("/admin")
public class AdminDashboardController {

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private UserRepository userRepo;

    @GetMapping("/dashboard")
    public String dashboard(@RequestParam(required = false) String denied,
                            @RequestParam(required = false) String viewOnly,
                            Model model) {
        if (denied != null && !denied.isBlank()) {
            model.addAttribute("rbacError", "Access Denied: Your admin role does not have permission to access " + denied + ".");
        }
        if (viewOnly != null && !viewOnly.isBlank()) {
            model.addAttribute("rbacWarning", "Read-Only Restriction: Your admin role only has VIEW permission for " + viewOnly + ". Edit/Write actions are blocked.");
        }
        return "admin-dashboard";
    }

    @GetMapping("/change-password")
    public String changePassword() {
        return "admin/change-password";
    }

    @PostMapping("/change-password")
    public String changePassword(@RequestParam String newPassword,
                                @RequestParam String confirmPassword,
                                Authentication authentication,
                                RedirectAttributes redirectAttributes) {

        String pattern = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[@$!%*?&]).{8,}$";

        // Check match
        if (!newPassword.equals(confirmPassword)) {
            redirectAttributes.addFlashAttribute("error", "Passwords do not match");
            return "redirect:/admin/change-password";
        }

        // Check strength
        if (!newPassword.matches(pattern)) {
            redirectAttributes.addFlashAttribute("error",
                    "Password must have 8+ chars, uppercase, lowercase, number and special character");
            return "redirect:/admin/change-password";
        }

        // Encrypt password using BCrypt
        String encodedPassword = passwordEncoder.encode(newPassword);

        String username = authentication.getName();
        Users user = userRepo.findByUname(username).orElseThrow(() -> new RuntimeException("User not found"));

        // Save password
        user.setPassword(encodedPassword);
        userRepo.save(user);

        redirectAttributes.addFlashAttribute("success", "Password changed successfully");

        return "redirect:/admin/change-password";
    }
}
