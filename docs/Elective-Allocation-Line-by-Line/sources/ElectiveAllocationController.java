package com.ecampus.controller.admin;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.repository.TermsRepository;
import com.ecampus.service.ElectiveAllocationAuditWorkbookService;
import com.ecampus.service.ElectiveAllocationRunService;
import com.ecampus.session.SessionConstants;
import com.ecampus.util.LoggedUser;

import jakarta.servlet.http.HttpSession;

@Controller
@RequestMapping("/admin/electiveAllocation")
@PreAuthorize("hasAuthority('ADMIN')")
public class ElectiveAllocationController {

    private static final String PENDING_RUN_SESSION_KEY = ElectiveAllocationController.class.getName() + ".pendingRunId";

    private final TermsRepository termsRepository;
    private final ElectiveAllocationRunService allocationRunService;
    private final ElectiveAllocationAuditWorkbookService auditWorkbookService;

    public ElectiveAllocationController(TermsRepository termsRepository,
                                        ElectiveAllocationRunService allocationRunService,
                                        ElectiveAllocationAuditWorkbookService auditWorkbookService) {
        this.termsRepository = termsRepository;
        this.allocationRunService = allocationRunService;
        this.auditWorkbookService = auditWorkbookService;
    }

    @GetMapping
    public String showAllocationPage(@RequestParam(value = "termId", required = false) Long termId,
                                     Model model, HttpSession session) {
        Long selectedTermId = termId == null ? termsRepository.findMaxTrmid() : termId;
        model.addAttribute("termId", selectedTermId);
        model.addAttribute("batchSummaries", allocationRunService.getBatchSummaries(selectedTermId));
        String pendingRunId = (String) session.getAttribute(PENDING_RUN_SESSION_KEY);
        if (pendingRunId != null) {
            var pending = allocationRunService.getPendingRun(pendingRunId, currentAdminId(session));
            if (pending == null) session.removeAttribute(PENDING_RUN_SESSION_KEY);
            else model.addAttribute("allocationResult", pending);
        }
        return "admin/electiveAllocation";
    }

    @PostMapping("/run")
    public String runAllocation(@RequestParam("termId") Long termId,
                                @RequestParam(value = "selectedBatchIds", required = false) List<Long> batchIds,
                                @RequestParam("phaseOne") boolean phaseOne,
                                @RequestParam(value = "shuffleSeed", required = false) Long shuffleSeed,
                                HttpSession session,
                                RedirectAttributes redirectAttributes) {
        try {
            ElectiveAllocationRunService.AllocationRunResult result = allocationRunService.previewAllocation(
                    termId, batchIds, phaseOne, shuffleSeed, currentAdminId(session));
            session.setAttribute(PENDING_RUN_SESSION_KEY, result.runId());
            redirectAttributes.addFlashAttribute("allocationResult", result);
            redirectAttributes.addFlashAttribute("success", "Simulation finished. Review the allocation preview and Excel workbook, "
                    + "then commit it when ready. Nothing has been written to the database yet.");
        } catch (ElectiveAllocationRunService.AllocationRunException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
            if (ex.getRunId() != null) {
                redirectAttributes.addFlashAttribute("failedRunId", ex.getRunId());
            }
        } catch (RuntimeException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage() == null
                    ? "Elective allocation could not be completed." : ex.getMessage());
        }
        return "redirect:/admin/electiveAllocation?termId=" + termId;
    }

    @PostMapping("/commit")
    public String commitAllocation(@RequestParam("runId") String runId,
                                   @RequestParam(value = "termId", required = false) Long termId,
                                   HttpSession session,
                                   RedirectAttributes redirectAttributes) {
        try {
            ElectiveAllocationRunService.AllocationRunResult result = allocationRunService.commitAllocation(
                    runId, currentAdminId(session));
            termId = result.termId();
            if (runId.equals(session.getAttribute(PENDING_RUN_SESSION_KEY))) {
                session.removeAttribute(PENDING_RUN_SESSION_KEY);
            }
            redirectAttributes.addFlashAttribute("allocationResult", result);
            redirectAttributes.addFlashAttribute("success", "Elective allocation committed: "
                    + result.totalSaved() + " registration(s) saved after " + result.iterations() + " iterations.");
        } catch (ElectiveAllocationRunService.AllocationRunException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        } catch (RuntimeException ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage() == null
                    ? "Elective allocation could not be committed." : ex.getMessage());
        }
        return "redirect:/admin/electiveAllocation" + (termId == null ? "" : "?termId=" + termId);
    }

    @GetMapping("/audit/{runId}")
    public ResponseEntity<InputStreamResource> downloadAudit(@PathVariable String runId) throws IOException {
        var path = auditWorkbookService.findWorkbook(runId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .contentLength(Files.size(path))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + path.getFileName() + "\"")
                .body(new InputStreamResource(Files.newInputStream(path)));
    }

    private Long currentAdminId(HttpSession session) {
        LoggedUser user = session == null ? null
                : (LoggedUser) session.getAttribute(SessionConstants.CURRENT_USER);
        if (user == null || user.getUID() == null) {
            throw new IllegalStateException("Administrator session is no longer available. Sign in again.");
        }
        return user.getUID();
    }
}
