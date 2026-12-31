package com.ecampus.controller.student;

import java.util.Map;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.service.ElectiveRegistrationService;
import com.ecampus.service.ElectiveRegistrationService.ElectiveRegistrationClosedException;
import com.ecampus.service.ElectiveRegistrationService.ElectiveRegistrationNotFoundException;
import com.ecampus.service.ElectiveRegistrationService.ElectiveRegistrationPageData;
import com.ecampus.service.ElectiveRegistrationService.ElectiveRegistrationViewData;
import com.ecampus.session.SessionConstants;
import com.ecampus.util.LoggedUser;
import com.ecampus.util.UnAuthorisedUserException;

import jakarta.servlet.http.HttpSession;

@Controller
public class ElectiveRegistrationController {

    private final ElectiveRegistrationService electiveRegistrationService;

    public ElectiveRegistrationController(ElectiveRegistrationService electiveRegistrationService) {
        this.electiveRegistrationService = electiveRegistrationService;
    }

    @GetMapping("/student/electiveRegistration")
    public String showRegistrationPage(HttpSession session, Model model, RedirectAttributes redirectAttributes) {
        Long studentId = resolveStudentId(session);
        try {
            ElectiveRegistrationPageData page = electiveRegistrationService.buildRegistrationPage(studentId);
            model.addAttribute("semesterId", page.semesterId());
            model.addAttribute("slotMap", page.slotMap());
            model.addAttribute("electiveTypes", page.electiveTypes());
            model.addAttribute("hasSubmittedPreferences", page.hasSubmittedPreferences());
            model.addAttribute("savedCoursePrefs", page.savedCoursePrefs());
            model.addAttribute("savedSlotPrefs", page.savedSlotPrefs());
            model.addAttribute("savedRequirements", page.savedRequirements());
            return "student/electiveRegistration";
        } catch (ElectiveRegistrationClosedException ex) {
            if (electiveRegistrationService.hasSubmittedOrAllocated(studentId)) {
                redirectAttributes.addFlashAttribute("error", ex.getMessage() + " Showing your saved/allocated electives.");
                return "redirect:/student/electiveRegistration/view";
            }
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
            return "redirect:/student/dashboard";
        } catch (ElectiveRegistrationNotFoundException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
            return "redirect:/student/dashboard";
        }
    }

    @PostMapping("/student/submitPreference")
    public String handleSubmission(
            @RequestParam Map<String, String> allParams,
            HttpSession session,
            RedirectAttributes redirectAttributes) {
        Long studentId = resolveStudentId(session);
        try {
            electiveRegistrationService.submitPreferences(studentId, allParams);
            redirectAttributes.addFlashAttribute("success", "Elective preferences submitted successfully.");
            return "redirect:/student/electiveRegistration/view";
        } catch (IllegalArgumentException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
            return "redirect:/student/electiveRegistration";
        } catch (ElectiveRegistrationClosedException | ElectiveRegistrationNotFoundException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
            return "redirect:/student/dashboard";
        }
    }

    @GetMapping("/student/electiveRegistration/view")
    public String viewRegistration(HttpSession session, Model model, RedirectAttributes redirectAttributes) {
        Long studentId = resolveStudentId(session);
        try {
            ElectiveRegistrationViewData view = electiveRegistrationService.buildRegistrationView(studentId);
            model.addAttribute("groupedCoursePref", view.groupedCoursePreferences());
            model.addAttribute("slotPref", view.slotPreferences());
            model.addAttribute("requirements", view.requirements());
            model.addAttribute("allocatedElectives", view.allocatedElectives());
            return "student/viewElectiveRegistration";
        } catch (ElectiveRegistrationNotFoundException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
            return "redirect:/student/dashboard";
        }
    }

    private Long resolveStudentId(HttpSession session) {
        if (session == null) {
            throw new UnAuthorisedUserException();
        }
        LoggedUser user = (LoggedUser) session.getAttribute(SessionConstants.CURRENT_USER);
        if (user == null) {
            throw new UnAuthorisedUserException();
        }
        return user.getStdId();
    }
}