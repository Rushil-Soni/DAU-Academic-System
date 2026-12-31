package com.ecampus.controller.admin;

import java.io.IOException;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.dto.ElectiveAllocationDTO.AllocationRow;
import com.ecampus.dto.ElectiveAllocationDTO.AllocationRunPreview;
import com.ecampus.dto.ElectiveAllocationDTO.SeatSummaryRow;
import com.ecampus.service.ElectiveAllocationReportService;
import com.ecampus.service.ElectiveAllocationService;
import com.ecampus.session.SessionConstants;
import com.ecampus.util.LoggedUser;

import jakarta.servlet.http.HttpSession;

@Controller
@RequestMapping("/admin/electiveAllocation")
@PreAuthorize("hasAuthority('ADMIN')")
public class ElectiveAllocationController {

    private static final String SESSION_PREVIEW_KEY = "ELECTIVE_ALLOCATION_PREVIEW";

    private final ElectiveAllocationService allocationService;
    private final ElectiveAllocationReportService reportService;

    public ElectiveAllocationController(
            ElectiveAllocationService allocationService,
            ElectiveAllocationReportService reportService) {
        this.allocationService = allocationService;
        this.reportService = reportService;
    }

    @GetMapping
    public String showPage(
            @RequestParam(value = "termId", required = false) Long termId,
            Model model,
            HttpSession session) {

        Long selectedTermId = termId != null ? termId : allocationService.resolveDefaultTermId();
        model.addAttribute("terms", allocationService.getSelectableTerms());
        model.addAttribute("selectedTermId", selectedTermId);
        model.addAttribute("batches", allocationService.getBatchReadiness(selectedTermId));
        model.addAttribute("committedAllocations", allocationService.getCommittedAllocations(selectedTermId));

        AllocationRunPreview preview = getSessionPreview(session);
        if (preview != null && preview.termId().equals(selectedTermId)) {
            model.addAttribute("preview", preview);
        }
        return "admin/electiveAllocation";
    }

    @PostMapping("/preview")
    public String generatePreview(
            @RequestParam("termId") Long termId,
            @RequestParam(value = "selectedBatchIds", required = false) List<Long> selectedBatchIds,
            @RequestParam("phaseOne") boolean phaseOne,
            @RequestParam(value = "shuffleSeed", required = false) Long shuffleSeed,
            HttpSession session,
            RedirectAttributes ra) {
        try {
            AllocationRunPreview preview = allocationService.generatePreview(
                    termId, selectedBatchIds, phaseOne, shuffleSeed);
            session.setAttribute(SESSION_PREVIEW_KEY, preview);
            ra.addFlashAttribute("success",
                    "Preview generated (" + preview.allocations().size()
                            + " allocation(s)). Download and review the Excel sheet, then click Allocate to commit to the database.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/admin/electiveAllocation?termId=" + termId;
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> exportPreviewExcel(
            @RequestParam("runId") String runId,
            HttpSession session) throws IOException {

        AllocationRunPreview preview = getSessionPreview(session);
        if (preview == null || !preview.runId().equals(runId)) {
            return ResponseEntity.notFound().build();
        }

        byte[] xlsxBytes = reportService.buildPreviewWorkbookBytes(preview);
        String phaseTag = preview.phaseOne() ? "Phase1" : "Phase2";
        String statusTag = preview.committed() ? "Committed" : "Preview";
        String fileName = "Elective_Allocation_" + phaseTag + "_" + statusTag + "_Term" + preview.termId() + ".xlsx";

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .contentLength(xlsxBytes.length)
                .body(xlsxBytes);
    }

    @GetMapping("/export-committed")
    public ResponseEntity<byte[]> exportCommittedExcel(@RequestParam("termId") Long termId) throws IOException {
        List<AllocationRow> allocations = allocationService.getCommittedAllocations(termId);
        List<SeatSummaryRow> seats = allocationService.getLiveSeatSummary(termId);
        String termLabel = allocationService.getTermLabel(termId);
        byte[] xlsxBytes = reportService.buildCommittedWorkbookBytes(termId, termLabel, allocations, seats);
        String fileName = "Elective_Allocations_Committed_Term" + termId + ".xlsx";

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .contentLength(xlsxBytes.length)
                .body(xlsxBytes);
    }

    @PostMapping("/commit")
    public String commitAllocation(
            @RequestParam("runId") String runId,
            @RequestParam("termId") Long termId,
            HttpSession session,
            RedirectAttributes ra) {
        try {
            AllocationRunPreview preview = getSessionPreview(session);
            if (preview == null || !preview.runId().equals(runId)) {
                throw new IllegalStateException("Allocation preview expired or does not match. Generate a fresh preview.");
            }
            AllocationRunPreview committed = allocationService.commitAllocation(preview, currentAdminId(session));
            session.setAttribute(SESSION_PREVIEW_KEY, committed);
            ra.addFlashAttribute("success",
                    "Database updated: " + committed.allocations().size()
                            + " student elective course(s) allocated and seat counts incremented.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/admin/electiveAllocation?termId=" + termId;
    }

    @PostMapping("/rollback")
    public String rollbackPhase(
            @RequestParam("termId") Long termId,
            @RequestParam("batchId") Long batchId,
            @RequestParam("phaseOne") boolean phaseOne,
            HttpSession session,
            RedirectAttributes ra) {
        try {
            int removed = allocationService.rollbackPhase(termId, batchId, phaseOne, currentAdminId(session));
            session.removeAttribute(SESSION_PREVIEW_KEY);
            ra.addFlashAttribute("success",
                    "Rolled back " + (phaseOne ? "Phase 1" : "Phase 2") + ": "
                            + removed + " allocation row(s) deactivated and booked seats restored.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("error", ex.getMessage());
        }
        return "redirect:/admin/electiveAllocation?termId=" + termId;
    }

    @PostMapping("/clear")
    public String clearPreview(@RequestParam("termId") Long termId, HttpSession session) {
        session.removeAttribute(SESSION_PREVIEW_KEY);
        return "redirect:/admin/electiveAllocation?termId=" + termId;
    }

    private AllocationRunPreview getSessionPreview(HttpSession session) {
        if (session == null) {
            return null;
        }
        Object attr = session.getAttribute(SESSION_PREVIEW_KEY);
        return attr instanceof AllocationRunPreview preview ? preview : null;
    }

    private Long currentAdminId(HttpSession session) {
        LoggedUser user = session == null
                ? null
                : (LoggedUser) session.getAttribute(SessionConstants.CURRENT_USER);
        if (user == null || user.getUID() == null) {
            throw new IllegalStateException("Administrator session expired. Please sign in again.");
        }
        return user.getUID();
    }
}