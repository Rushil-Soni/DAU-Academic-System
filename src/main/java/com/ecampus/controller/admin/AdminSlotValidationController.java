package com.ecampus.controller.admin;

import com.ecampus.dto.PrintableSlotScheduleDTO;
import com.ecampus.dto.SlotValidationReportDTO;
import com.ecampus.dto.TermViewDTO;
import com.ecampus.service.SlotValidationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@Controller
@RequestMapping("/admin/slots")
public class AdminSlotValidationController {

    @Autowired
    private SlotValidationService slotValidationService;

    @GetMapping({"", "/", "/validation-report"})
    public String showValidationReport(
            @RequestParam(value = "termId", required = false) Long termId,
            Model model) {

        List<TermViewDTO> terms = slotValidationService.getAllTermOptions();
        model.addAttribute("terms", terms);
        model.addAttribute("selectedTermId", termId);

        if (termId != null) {
            try {
                SlotValidationReportDTO report = slotValidationService.generateValidationReport(termId);
                model.addAttribute("report", report);
            } catch (Exception ex) {
                model.addAttribute("error", "Failed to generate slot validation report: " + ex.getMessage());
            }
        }

        return "admin/slot-validation-report";
    }

    @GetMapping("/printable-schedule")
    public String showPrintableSchedule(
            @RequestParam(value = "termId", required = false) Long termId,
            @RequestParam(value = "viewMode", defaultValue = "BOTH") String viewMode,
            Model model) {

        List<TermViewDTO> terms = slotValidationService.getAllTermOptions();
        model.addAttribute("terms", terms);
        model.addAttribute("selectedTermId", termId);
        model.addAttribute("viewMode", viewMode);

        if (termId != null) {
            try {
                PrintableSlotScheduleDTO schedule = slotValidationService.generatePrintableSlotSchedule(termId);
                model.addAttribute("schedule", schedule);
            } catch (Exception ex) {
                model.addAttribute("error", "Failed to build printable slot schedule: " + ex.getMessage());
            }
        }

        return "admin/slot-printable-schedule";
    }
}
