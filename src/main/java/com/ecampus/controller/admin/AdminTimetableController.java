package com.ecampus.controller.admin;

import com.ecampus.dto.TermViewDTO;
import com.ecampus.dto.TimetableViewDTO;
import com.ecampus.model.Timetable;
import com.ecampus.service.SlotValidationService;
import com.ecampus.service.TimetableService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalTime;
import java.util.List;

@Controller
@RequestMapping("/admin/timetable")
public class AdminTimetableController {

    @Autowired
    private TimetableService timetableService;

    @Autowired
    private SlotValidationService slotValidationService;

    @GetMapping({"", "/"})
    public String viewTimetable(
            @RequestParam(value = "termId", required = false) Long termId,
            @RequestParam(value = "bchid", required = false) Long bchid,
            @RequestParam(value = "editId", required = false) Long editId,
            Model model) {

        List<TermViewDTO> terms = slotValidationService.getAllTermOptions();
        model.addAttribute("terms", terms);
        model.addAttribute("selectedTermId", termId);
        model.addAttribute("selectedBatchId", bchid);

        if (editId != null) {
            Timetable editEntry = timetableService.getEntryById(editId);
            if (editEntry != null) {
                model.addAttribute("editEntry", editEntry);
                if (termId == null) {
                    termId = editEntry.getTrmid();
                    model.addAttribute("selectedTermId", termId);
                }
            }
        }

        if (termId != null) {
            try {
                TimetableViewDTO view = timetableService.buildTermTimetable(termId, bchid);
                model.addAttribute("timetable", view);
            } catch (Exception ex) {
                model.addAttribute("error", "Failed to load timetable: " + ex.getMessage());
            }
        }

        return "admin/timetable";
    }

    @PostMapping("/save")
    public String saveTimetableEntry(
            @RequestParam("termId") Long termId,
            @RequestParam(value = "ttId", required = false) Long ttId,
            @RequestParam(value = "bchid", required = false) Long bchid,
            @RequestParam("dayOfWeek") Short dayOfWeek,
            @RequestParam("startTime") @DateTimeFormat(pattern = "HH:mm") LocalTime startTime,
            @RequestParam("endTime") @DateTimeFormat(pattern = "HH:mm") LocalTime endTime,
            @RequestParam("slot") Long slot,
            RedirectAttributes redirectAttributes) {

        try {
            timetableService.saveEntry(termId, ttId, dayOfWeek, startTime, endTime, slot);
            redirectAttributes.addFlashAttribute("success",
                    ttId != null ? "Timetable block updated successfully." : "Timetable block added successfully.");
        } catch (Exception ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        }

        redirectAttributes.addAttribute("termId", termId);
        if (bchid != null) {
            redirectAttributes.addAttribute("bchid", bchid);
        }
        return "redirect:/admin/timetable";
    }

    @PostMapping("/delete")
    public String deleteTimetableEntry(
            @RequestParam("ttId") Long ttId,
            @RequestParam("termId") Long termId,
            @RequestParam(value = "bchid", required = false) Long bchid,
            RedirectAttributes redirectAttributes) {

        try {
            timetableService.deleteEntry(ttId);
            redirectAttributes.addFlashAttribute("success", "Timetable block removed.");
        } catch (Exception ex) {
            redirectAttributes.addFlashAttribute("error", "Could not delete entry: " + ex.getMessage());
        }

        redirectAttributes.addAttribute("termId", termId);
        if (bchid != null) {
            redirectAttributes.addAttribute("bchid", bchid);
        }
        return "redirect:/admin/timetable";
    }

    @PostMapping("/copy")
    public String copyFromTerm(
            @RequestParam("sourceTermId") Long sourceTermId,
            @RequestParam("targetTermId") Long targetTermId,
            RedirectAttributes redirectAttributes) {

        try {
            int copied = timetableService.copyTimetableFromTerm(sourceTermId, targetTermId);
            redirectAttributes.addFlashAttribute("success",
                    "Copied " + copied + " non-overlapping timetable block(s) into this term.");
        } catch (Exception ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        }

        redirectAttributes.addAttribute("termId", targetTermId);
        return "redirect:/admin/timetable";
    }
}
