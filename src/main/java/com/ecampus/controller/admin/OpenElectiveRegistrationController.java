package com.ecampus.controller.admin;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.repository.BatchesRepository;
import com.ecampus.repository.TermsRepository;
import com.ecampus.service.GlobalConstantsService;
import com.ecampus.service.OpenRegistrationService;

@Controller
@RequestMapping("/admin/electiveregistrationopen")
public class OpenElectiveRegistrationController {

    private final GlobalConstantsService globalConstantsService;
    private final TermsRepository termRepo;
    private final BatchesRepository batchRepo;
    private final OpenRegistrationService openRegistrationService;

    public OpenElectiveRegistrationController(
            GlobalConstantsService globalConstantsService,
            TermsRepository termRepo,
            BatchesRepository batchRepo,
            OpenRegistrationService openRegistrationService) {
        this.globalConstantsService = globalConstantsService;
        this.termRepo = termRepo;
        this.batchRepo = batchRepo;
        this.openRegistrationService = openRegistrationService;
    }

    @GetMapping
    public String openRegistrationFor(Model model) {
        Long currTermId = resolveCurrentTermId();
        List<String> batches = batchRepo.findBatchesByTrmId(currTermId);

        Map<String, List<Object[]>> ugPgMap = new LinkedHashMap<>();
        if (batches != null && !batches.isEmpty()) {
            List<Object[]> bchSpl = openRegistrationService.getBatchSpl(batches, currTermId, "Elective");
            ugPgMap = bchSpl.stream()
                    .collect(Collectors.groupingBy(
                            row -> {
                                Long schemeId = ((Number) row[2]).longValue();
                                String level = openRegistrationService.getUGPG(schemeId);
                                return level != null ? level : "Other";
                            },
                            LinkedHashMap::new,
                            Collectors.toList()));
        }

        model.addAttribute("currTermId", currTermId);
        model.addAttribute("ugPgMap", ugPgMap);
        return "admin/electiveOpenFor";
    }

    @PostMapping("/saveelectiveregistrationdate")
    public String saveRegistrationDate(
            @RequestParam("startDate") String startDateStr,
            @RequestParam("endDate") String endDateStr,
            @RequestParam(value = "selectedBchIds", required = false) List<Long> bchIds,
            RedirectAttributes redirectAttributes) {

        if (bchIds == null || bchIds.isEmpty()) {
            redirectAttributes.addFlashAttribute("error", "Please select at least one batch.");
            return "redirect:/admin/electiveregistrationopen";
        }
        if (startDateStr == null || startDateStr.isBlank() || endDateStr == null || endDateStr.isBlank()) {
            redirectAttributes.addFlashAttribute("error", "Please select both start and end dates.");
            return "redirect:/admin/electiveregistrationopen";
        }

        LocalDateTime startDate;
        LocalDateTime endDate;
        try {
            startDate = LocalDateTime.parse(startDateStr);
            endDate = LocalDateTime.parse(endDateStr);
        } catch (DateTimeParseException ex) {
            redirectAttributes.addFlashAttribute("error", "Invalid date/time format provided.");
            return "redirect:/admin/electiveregistrationopen";
        }

        if (!endDate.isAfter(startDate)) {
            redirectAttributes.addFlashAttribute("error", "Start Date must be before End Date.");
            return "redirect:/admin/electiveregistrationopen";
        }
        if (endDate.isBefore(LocalDateTime.now())) {
            redirectAttributes.addFlashAttribute("error", "End Date must be after the current date and time.");
            return "redirect:/admin/electiveregistrationopen";
        }

        Long currTermId = resolveCurrentTermId();
        openRegistrationService.saveRegistrationDate(startDate, endDate, currTermId, bchIds, "Elective");

        redirectAttributes.addFlashAttribute("success", "Elective Registration dates saved successfully!");
        return "redirect:/admin/electiveregistrationopen";
    }

    private Long resolveCurrentTermId() {
        Long configured = globalConstantsService.getCurrentTermId();
        if (configured != null && termRepo.existsById(configured)) {
            return configured;
        }
        return termRepo.findMaxTrmid();
    }
}