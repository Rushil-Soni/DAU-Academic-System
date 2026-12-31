package com.ecampus.controller.admin;

import java.io.IOException;
import java.util.List;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import com.ecampus.model.Batches;
import com.ecampus.repository.BatchesRepository;
import com.ecampus.repository.CoursePreferencesRepository;
import com.ecampus.repository.SchemeCoursesRepository;
import com.ecampus.repository.SchemeDetailsRepository;
import com.ecampus.repository.SlotPreferencesRepository;
import com.ecampus.repository.StudentCourseRequirementsRepository;
import com.ecampus.repository.StudentsRepository;
import com.ecampus.repository.TermCourseAvailableForRepository;
import com.ecampus.repository.TermCoursesRepository;
import com.ecampus.repository.TermsRepository;
import com.ecampus.service.ExportToExcel;
import com.ecampus.service.GlobalConstantsService;

import jakarta.servlet.http.HttpServletResponse;

@Controller
@RequestMapping("/admin/electiveRegistrationDownload")
public class ElectiveRegistrationDownloadController {

    private final GlobalConstantsService globalConstantsService;
    private final TermsRepository termRepo;
    private final BatchesRepository batchRepo;
    private final SchemeDetailsRepository schemeDetailsRepo;
    private final StudentsRepository studRepo;
    private final TermCoursesRepository termCoursesRepo;
    private final TermCourseAvailableForRepository termCourseAvailableForRepo;
    private final SchemeCoursesRepository schemeCoursesRepo;
    private final StudentCourseRequirementsRepository studCrsReqRepo;
    private final CoursePreferencesRepository crsPrefRepo;
    private final SlotPreferencesRepository slotPrefRepo;
    private final ExportToExcel exportToExcel;

    public ElectiveRegistrationDownloadController(
            GlobalConstantsService globalConstantsService,
            TermsRepository termRepo,
            BatchesRepository batchRepo,
            SchemeDetailsRepository schemeDetailsRepo,
            StudentsRepository studRepo,
            TermCoursesRepository termCoursesRepo,
            TermCourseAvailableForRepository termCourseAvailableForRepo,
            SchemeCoursesRepository schemeCoursesRepo,
            StudentCourseRequirementsRepository studCrsReqRepo,
            CoursePreferencesRepository crsPrefRepo,
            SlotPreferencesRepository slotPrefRepo,
            ExportToExcel exportToExcel) {
        this.globalConstantsService = globalConstantsService;
        this.termRepo = termRepo;
        this.batchRepo = batchRepo;
        this.schemeDetailsRepo = schemeDetailsRepo;
        this.studRepo = studRepo;
        this.termCoursesRepo = termCoursesRepo;
        this.termCourseAvailableForRepo = termCourseAvailableForRepo;
        this.schemeCoursesRepo = schemeCoursesRepo;
        this.studCrsReqRepo = studCrsReqRepo;
        this.crsPrefRepo = crsPrefRepo;
        this.slotPrefRepo = slotPrefRepo;
        this.exportToExcel = exportToExcel;
    }

    @GetMapping
    public String chooseBchAndPrg(Model model) {
        Long currTermId = resolveCurrentTermId();
        model.addAttribute("programs", schemeDetailsRepo.findMainProgramsByTrm(currTermId));
        model.addAttribute("batches", batchRepo.findBatchesByTrmId(currTermId));
        model.addAttribute("currTermId", currTermId);
        return "admin/electiveRegistrationDownload";
    }

    @GetMapping("/getBatches")
    @ResponseBody
    public List<String> getBatches(@RequestParam String prgname) {
        Long currTermId = resolveCurrentTermId();
        return batchRepo.findBatchBySplnTrm(prgname, currTermId);
    }

    @GetMapping("/giveExcel")
    public void giveExcel(
            @RequestParam String batch,
            @RequestParam String program,
            @RequestParam Long termId,
            HttpServletResponse response) throws IOException {

        List<Object[]> studentDetails = studRepo.findStudentRegistrationDetails(batch, program, termId);
        List<Object[]> courseData = termCoursesRepo.findElectiveCoursesByTerm(termId);
        List<Object[]> openFor = termCourseAvailableForRepo.findAvailableElectivesDetails(termId, batch, program);
        List<Object[]> instRequirements = schemeCoursesRepo.findRequirementsForPrgInSem(batch, program, termId);

        Batches resolvedBatch = batchRepo.findBatchByNameProgramAndTerm(batch, program, termId);
        List<Object[]> studentRequirements;
        List<Object[]> coursePreferences;
        List<Object[]> slotPreferences;

        if (resolvedBatch != null) {
            Long batchId = resolvedBatch.getBchid();
            studentRequirements = studCrsReqRepo.getStudReqForBatch(batchId);
            coursePreferences = crsPrefRepo.getCrsPrefForBatchAndTerm(batchId, termId);
            slotPreferences = slotPrefRepo.getSlotPrefForBatch(batchId);
        } else {
            studentRequirements = List.of();
            coursePreferences = List.of();
            slotPreferences = List.of();
        }

        String safeFileName = ("Elective_Registration_" + program + "_" + batch)
                .replaceAll("[^a-zA-Z0-9._-]", "_") + ".xlsx";
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + safeFileName + "\"");

        exportToExcel.save(
                studentDetails, courseData, openFor,
                studentRequirements, coursePreferences, slotPreferences,
                instRequirements, response.getOutputStream());
    }

    private Long resolveCurrentTermId() {
        Long configured = globalConstantsService.getCurrentTermId();
        if (configured != null && termRepo.existsById(configured)) {
            return configured;
        }
        return termRepo.findMaxTrmid();
    }
}