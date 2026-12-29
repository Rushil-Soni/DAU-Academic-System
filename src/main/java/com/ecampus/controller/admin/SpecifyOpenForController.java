package com.ecampus.controller.admin;

import java.util.*;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.model.*;
import com.ecampus.repository.*;
import com.ecampus.service.SpecifyOpenForService;

@Controller
@RequestMapping("/admin/openfor")
public class SpecifyOpenForController {

    @Autowired
    private BatchesRepository BatchRepo;

    @Autowired
    private SchemeDetailsRepository SchemeDetailsRepo;

    @Autowired
    private SpecifyOpenForService OpenForService;

    @GetMapping
    public String bchAndprg(@RequestParam("termId") Long currTermId, Model model) {
        List<String> programs = SchemeDetailsRepo.findProgramsByTrm(currTermId);
        List<String> batches = BatchRepo.findBatchesByTrmId(currTermId);

        model.addAttribute("programs", programs);
        model.addAttribute("batches", batches);
        model.addAttribute("currTermId", currTermId);
        return "admin/openfor";
    }

    @GetMapping("/getBatches")
    @ResponseBody
    public List<String> getBatches(@RequestParam String prgname, @RequestParam Long currTermId) {
        return BatchRepo.findBatchBySplnTrm(prgname, currTermId);
    }

    @PostMapping("/load")
    public String loadData(@RequestParam String batch,
                           @RequestParam String program,
                           @RequestParam Long termId,
                           Model model) {
        prepareCourseData(batch, program, termId, model);
        model.addAttribute("selectedBatch", batch);
        model.addAttribute("selectedProgram", program);
        model.addAttribute("selectedTermId", termId);
        return "admin/openfor :: coursesSection";
    }

    @PostMapping("/assignCore")
    public String assignCoreCourseSections(@RequestParam String batch,
                                           @RequestParam String program,
                                           @RequestParam Long termId,
                                           @RequestParam Long tcrid,
                                           @RequestParam(value = "sections", required = false) List<String> sections,
                                           Model model) {
        try {
            Long BchId = resolveBatchId(batch, program);
            OpenForService.assignSectionsToBatch(termId, BchId, tcrid, sections, null, null);
            model.addAttribute("fragmentSuccess", "Assigned course section(s) to batch successfully.");
        } catch (Exception ex) {
            model.addAttribute("fragmentError", ex.getMessage());
        }

        prepareCourseData(batch, program, termId, model);
        model.addAttribute("selectedBatch", batch);
        model.addAttribute("selectedProgram", program);
        model.addAttribute("selectedTermId", termId);
        return "admin/openfor :: coursesSection";
    }

    @PostMapping("/chooseElective")
    public String chooseElective(@RequestParam String batch,
                                 @RequestParam String program,
                                 @RequestParam Long termId,
                                 @RequestParam String electiveCode,
                                 @RequestParam String electiveName,
                                 @RequestParam Long ctpid,
                                 Model model) {

        Long BchId = resolveBatchId(batch, program);

        List<TermCourses> termElectives = OpenForService.getTermCoursesByTerm(termId).stream()
                .filter(tc -> "ELECTIVE".equalsIgnoreCase(tc.getCrstype()))
                .toList();
        Map<Long, List<TermCoursesSections>> sectionsByTcrId = OpenForService.getTermSectionsMap(termId);

        List<TermCourseAvailableFor> existingForBatch = OpenForService.getAllCrsForBch(termId, BchId);
        Map<Long, String> existingSummaryByTcrId = new HashMap<>();
        for (TermCourseAvailableFor tca : existingForBatch) {
            String sec = (tca.getSection() == null || tca.getSection().isBlank()) ? "X" : tca.getSection().trim().toUpperCase(Locale.ROOT);
            String tag = "Sec " + sec + (tca.getTcaelectivetype() != null ? " (" + tca.getTcaelectivetype() + ")" : " (Uncategorized)");
            existingSummaryByTcrId.merge(tca.getTcatcrid(), tag, (a, b) -> a + ", " + b);
        }

        model.addAttribute("termElectives", termElectives);
        model.addAttribute("sectionsByTcrId", sectionsByTcrId);
        model.addAttribute("existingSummaryByTcrId", existingSummaryByTcrId);
        model.addAttribute("batch", batch);
        model.addAttribute("program", program);
        model.addAttribute("termId", termId);
        model.addAttribute("electiveCode", electiveCode);
        model.addAttribute("electiveName", electiveName);
        model.addAttribute("ctpid", ctpid);

        return "admin/chooseElective";
    }

    @PostMapping("/saveElective")
    public String saveElective(@RequestParam String batch,
                               @RequestParam String program,
                               @RequestParam Long termId,
                               @RequestParam String electiveCode,
                               @RequestParam Long ctpid,
                               @RequestParam(value = "secSelection", required = false) List<String> secSelections,
                               @RequestParam(value = "selectedTcaIds", required = false) List<Long> selectedTcaIds,
                               RedirectAttributes redirectAttributes) {

        try {
            Long BchId = resolveBatchId(batch, program);
            int savedCount = 0;

            if (secSelections != null && !secSelections.isEmpty()) {
                Map<Long, List<String>> secsByTcrId = new LinkedHashMap<>();
                for (String token : secSelections) {
                    if (token == null || !token.contains("|")) continue;
                    String[] parts = token.split("\\|", 2);
                    Long tcrid = Long.parseLong(parts[0].trim());
                    String sec = parts[1].trim();
                    secsByTcrId.computeIfAbsent(tcrid, k -> new ArrayList<>()).add(sec);
                }
                for (Map.Entry<Long, List<String>> entry : secsByTcrId.entrySet()) {
                    OpenForService.assignSectionsToBatch(termId, BchId, entry.getKey(), entry.getValue(), electiveCode, ctpid);
                    savedCount++;
                }
            } else if (selectedTcaIds != null && !selectedTcaIds.isEmpty()) {
                OpenForService.updateElectiveType(selectedTcaIds, electiveCode, ctpid);
                savedCount = selectedTcaIds.size();
            }

            if (savedCount > 0) {
                redirectAttributes.addFlashAttribute("success", "Saved elective course section mapping(s) for " + electiveCode + ".");
            } else {
                redirectAttributes.addFlashAttribute("info", "No course sections were selected.");
            }
        } catch (Exception ex) {
            redirectAttributes.addFlashAttribute("error", ex.getMessage());
        }

        redirectAttributes.addAttribute("batch", batch);
        redirectAttributes.addAttribute("program", program);
        redirectAttributes.addAttribute("termId", termId);

        return "redirect:/admin/openfor/reload";
    }

    @GetMapping("/reload")
    public String reloadPage(@RequestParam(value = "batch", required = false) String batch,
                             @RequestParam(value = "program", required = false) String program,
                             @RequestParam(value = "termId", required = false) Long currTermId,
                             Model model) {
        List<String> programs = SchemeDetailsRepo.findProgramsByTrm(currTermId);
        model.addAttribute("programs", programs);
        model.addAttribute("currTermId", currTermId);

        if (program != null && !program.isBlank() && currTermId != null) {
            model.addAttribute("batches", BatchRepo.findBatchBySplnTrm(program, currTermId));
        }

        if (batch != null && !batch.isBlank() && program != null && !program.isBlank() && currTermId != null) {
            prepareCourseData(batch, program, currTermId, model);
            model.addAttribute("selectedBatch", batch);
            model.addAttribute("selectedProgram", program);
            model.addAttribute("selectedTermId", currTermId);
            model.addAttribute("preSelectedBatch", batch);
            model.addAttribute("preSelectedProgram", program);
        }

        return "admin/openfor";
    }

    @PostMapping("/reload")
    public String reloadPost(String batch,
                             String program,
                             Long termId,
                             RedirectAttributes redirectAttributes) {
        redirectAttributes.addAttribute("batch", batch);
        redirectAttributes.addAttribute("program", program);
        redirectAttributes.addAttribute("termId", termId);
        return "redirect:/admin/openfor/reload";
    }

    @PostMapping("/updateSeats")
    public String updateSeats(@RequestParam Long tcaId,
                              @RequestParam Long seats,
                              @RequestParam String batch,
                              @RequestParam String program,
                              @RequestParam Long termId,
                              Model model) {
        OpenForService.updateTcaSeats(tcaId, seats);
        model.addAttribute("fragmentSuccess", "Updated seat capacity for entry #" + tcaId + ".");

        prepareCourseData(batch, program, termId, model);
        model.addAttribute("selectedBatch", batch);
        model.addAttribute("selectedProgram", program);
        model.addAttribute("selectedTermId", termId);
        return "admin/openfor :: coursesSection";
    }

    @PostMapping("/updateSlot")
    public String updateSlot(@RequestParam Long tcrid,
                             @RequestParam Long slot,
                             @RequestParam String batch,
                             @RequestParam String program,
                             @RequestParam Long termId,
                             Model model) {
        OpenForService.updateTermCourseSlot(tcrid, slot);
        prepareCourseData(batch, program, termId, model);
        model.addAttribute("selectedBatch", batch);
        model.addAttribute("selectedProgram", program);
        model.addAttribute("selectedTermId", termId);
        return "admin/openfor :: coursesSection";
    }

    @PostMapping("/remove")
    public String removeCourse(@RequestParam Long tcaId,
                               @RequestParam String batch,
                               @RequestParam String program,
                               @RequestParam Long termId,
                               Model model) {
        try {
            OpenForService.removeTcaEntry(tcaId);
            model.addAttribute("fragmentSuccess", "Removed course availability entry #" + tcaId + ".");
        } catch (Exception ex) {
            model.addAttribute("fragmentError", ex.getMessage());
        }

        prepareCourseData(batch, program, termId, model);
        model.addAttribute("selectedBatch", batch);
        model.addAttribute("selectedProgram", program);
        model.addAttribute("selectedTermId", termId);
        return "admin/openfor :: coursesSection";
    }

    private Long resolveBatchId(String batch, String program) {
        Long SchemeId = OpenForService.getSchemeIdFromSplName(program);
        Long SplId = OpenForService.getSplIdFromSplName(program);
        Long BchId = OpenForService.getBchIdFromBchSchSpl(batch, SchemeId, SplId);
        if (BchId == null) {
            throw new IllegalArgumentException("Batch not found for program '" + program + "', batch '" + batch + "'.");
        }
        return BchId;
    }

    private void prepareCourseData(String batch, String program, Long termId, Model model) {
        Long SchemeId = OpenForService.getSchemeIdFromSplName(program);
        Long SplId = OpenForService.getSplIdFromSplName(program);
        Long BchId = OpenForService.getBchIdFromBchSchSpl(batch, SchemeId, SplId);

        List<TermCourseAvailableFor> allTca = BchId != null
                ? OpenForService.getAllCrsForBch(termId, BchId)
                : Collections.emptyList();

        List<TermCourses> allTermCourses = OpenForService.getTermCoursesByTerm(termId);
        Map<Long, List<TermCoursesSections>> sectionsByTcrId = OpenForService.getTermSectionsMap(termId);

        Map<Long, String> slotSummaryByTcaId = new HashMap<>();
        List<TermCourseAvailableFor> coreOpenForList = new ArrayList<>();
        List<TermCourseAvailableFor> electiveTcaList = new ArrayList<>();

        for (TermCourseAvailableFor tca : allTca) {
            slotSummaryByTcaId.put(tca.getTcaid(), OpenForService.formatSlotSummaryForTca(tca, sectionsByTcrId));
            TermCourses tc = tca.getTermCourse();
            if (tc != null && "ELECTIVE".equalsIgnoreCase(tc.getCrstype())) {
                electiveTcaList.add(tca);
            } else {
                coreOpenForList.add(tca);
            }
        }

        List<TermCourses> termCoreCourses = allTermCourses.stream()
                .filter(tc -> !"ELECTIVE".equalsIgnoreCase(tc.getCrstype()))
                .toList();

        Long semNo = OpenForService.getSemNoByBchTrm(batch, termId);
        List<Object[]> electiveType = OpenForService.getTypeElectBySchSplSem(SchemeId, SplId, semNo);
        electiveType.sort(Comparator.comparing(o -> ((String) o[0])));

        Map<String, List<TermCourseAvailableFor>> groupedByCode = electiveTcaList.stream()
                .collect(Collectors.groupingBy(
                        c -> c.getTcaelectivetype() == null ? "NULL" : c.getTcaelectivetype()
                ));

        Map<Object[], List<TermCourseAvailableFor>> finalCoursesMap = new LinkedHashMap<>();
        for (Object[] type : electiveType) {
            String code = (String) type[0];
            List<TermCourseAvailableFor> matches = groupedByCode.getOrDefault(code, new ArrayList<>());
            finalCoursesMap.put(type, matches);
        }

        List<TermCourseAvailableFor> coursesNULL = groupedByCode.getOrDefault("NULL", new ArrayList<>());

        model.addAttribute("coreOpenForList", coreOpenForList);
        model.addAttribute("termCoreCourses", termCoreCourses);
        model.addAttribute("sectionsByTcrId", sectionsByTcrId);
        model.addAttribute("slotSummaryByTcaId", slotSummaryByTcaId);
        model.addAttribute("electiveGroupedMap", finalCoursesMap);
        model.addAttribute("coursesNULL", coursesNULL);
        model.addAttribute("semNo", semNo);
        model.addAttribute("selectedBchId", BchId);
    }
}
