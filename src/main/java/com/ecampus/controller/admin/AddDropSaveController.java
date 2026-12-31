package com.ecampus.controller.admin;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.List;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.model.StudentRegistrationCourses;
import com.ecampus.model.StudentRegistrations;
import com.ecampus.repository.SemestersRepository;
import com.ecampus.repository.StudentRegistrationCoursesRepository;
import com.ecampus.repository.StudentRegistrationsRepository;
import com.ecampus.repository.StudentsRepository;
import com.ecampus.repository.TermCourseAvailableForRepository;
import com.ecampus.repository.TermCoursesRepository;
import com.ecampus.repository.TermsRepository;
import com.ecampus.service.GlobalConstantsService;
import com.ecampus.session.SessionConstants;
import com.ecampus.util.LoggedUser;

import jakarta.servlet.http.HttpSession;

@Controller
@RequestMapping("/admin/addDropSave")
public class AddDropSaveController {

    private final GlobalConstantsService globalConstantsService;
    private final StudentsRepository studRepo;
    private final TermsRepository termRepo;
    private final SemestersRepository semRepo;
    private final StudentRegistrationsRepository stdRegRepo;
    private final TermCoursesRepository termCrsRepo;
    private final TermCourseAvailableForRepository termCrsAvailableForRepo;
    private final StudentRegistrationCoursesRepository studRegCrsRepo;
    private final TransactionTemplate transactionTemplate;

    public AddDropSaveController(
            GlobalConstantsService globalConstantsService,
            StudentsRepository studRepo,
            TermsRepository termRepo,
            SemestersRepository semRepo,
            StudentRegistrationsRepository stdRegRepo,
            TermCoursesRepository termCrsRepo,
            TermCourseAvailableForRepository termCrsAvailableForRepo,
            StudentRegistrationCoursesRepository studRegCrsRepo,
            TransactionTemplate transactionTemplate) {
        this.globalConstantsService = globalConstantsService;
        this.studRepo = studRepo;
        this.termRepo = termRepo;
        this.semRepo = semRepo;
        this.stdRegRepo = stdRegRepo;
        this.termCrsRepo = termCrsRepo;
        this.termCrsAvailableForRepo = termCrsAvailableForRepo;
        this.studRegCrsRepo = studRegCrsRepo;
        this.transactionTemplate = transactionTemplate;
    }

    @GetMapping
    public String showUploadPage() {
        return "admin/addDropSave";
    }

    @PostMapping("/process")
    public String processExcel(
            @RequestParam("file") MultipartFile file,
            HttpSession session,
            RedirectAttributes ra) {

        if (file == null || file.isEmpty()) {
            ra.addFlashAttribute("error", "Please select an Excel file to upload.");
            return "redirect:/admin/addDropSave";
        }

        Long adminUserId = resolveAdminUserId(session);
        Long trmid = resolveCurrentTermId();

        try (InputStream is = file.getInputStream();
             Workbook workbook = WorkbookFactory.create(is)) {

            Sheet sheet = workbook.getSheetAt(0);
            if (sheet == null) {
                throw new IllegalArgumentException("Uploaded workbook does not contain any sheet.");
            }

            DataFormatter formatter = new DataFormatter();

            int[] stats = transactionTemplate.execute(status -> {
                int dropsApplied = 0;
                int addsApplied = 0;
                int skipped = 0;
                long nextSrcId = studRegCrsRepo.findMaxSrcId();
                LocalDateTime now = LocalDateTime.now();

                for (Row row : sheet) {
                    if (row.getRowNum() == 0) {
                        continue;
                    }

                    String stdinstid = readClean(row.getCell(0), formatter);
                    String dropcrscode = readCourseCode(row.getCell(1), formatter);
                    String addcrscode = readCourseCode(row.getCell(2), formatter);

                    if (stdinstid.isEmpty() && dropcrscode.isEmpty() && addcrscode.isEmpty()) {
                        continue;
                    }
                    if (stdinstid.isEmpty()) {
                        throw new IllegalArgumentException("Row " + (row.getRowNum() + 1) + ": Missing Student ID.");
                    }
                    if (dropcrscode.isEmpty() && addcrscode.isEmpty()) {
                        skipped++;
                        continue;
                    }

                    Long stdid = studRepo.findStdid(stdinstid);
                    Long bchid = studRepo.findBatchIdByStudentId(stdinstid);
                    if (stdid == null || bchid == null) {
                        throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                + ": Student not found for ID " + stdinstid);
                    }

                    Long strid = semRepo.findActiveSemByBchAndTrm(bchid, trmid);
                    if (strid == null) {
                        strid = semRepo.findSemByBchAndTrm(bchid, trmid);
                    }
                    if (strid == null) {
                        throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                + ": No active semester found for student " + stdinstid + " in term " + trmid);
                    }

                    StudentRegistrations stdReg = stdRegRepo.findByStudentIdAndSemesterId(stdid, strid);
                    if (stdReg == null) {
                        throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                + ": Student " + stdinstid + " is not registered for semester " + strid);
                    }

                    if (!dropcrscode.isEmpty()) {
                        List<Object[]> droptcrctp = termCrsRepo.findForElectiveRegSave(bchid, trmid, dropcrscode);
                        if (droptcrctp == null || droptcrctp.isEmpty()) {
                            throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                    + ": Drop course " + dropcrscode + " not found for batch in term " + trmid);
                        }
                        Long dropTcrid = ((Number) droptcrctp.get(0)[0]).longValue();
                        StudentRegistrationCourses src = studRegCrsRepo.findBySrgidTcrid(stdReg.getSrgid(), dropTcrid);
                        if (src == null) {
                            throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                    + ": Student " + stdinstid + " is not actively enrolled in " + dropcrscode);
                        }
                        if (!"DROPPED".equalsIgnoreCase(src.getSrcstatus())) {
                            termCrsAvailableForRepo.decrementBookedCount(dropTcrid, bchid);
                            src.setSrcstatus("DROPPED");
                            src.setSrclastupdatedat(now);
                            src.setSrclastupdatedby(adminUserId);
                            studRegCrsRepo.save(src);
                            dropsApplied++;
                        } else {
                            skipped++;
                        }
                    }

                    if (!addcrscode.isEmpty()) {
                        List<Object[]> addtcrctp = termCrsRepo.findForElectiveRegSave(bchid, trmid, addcrscode);
                        if (addtcrctp == null || addtcrctp.isEmpty()) {
                            throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                    + ": Add course " + addcrscode + " is not open for student " + stdinstid + "'s batch.");
                        }
                        Object[] value = addtcrctp.get(0);
                        Long addTcrid = ((Number) value[0]).longValue();
                        Long ctpid = value[1] == null ? null : ((Number) value[1]).longValue();

                        if (!studRegCrsRepo.findActiveRegistrationOfferingPairs(
                                List.of(stdReg.getSrgid()), List.of(addTcrid)).isEmpty()) {
                            skipped++;
                            continue;
                        }

                        termCrsAvailableForRepo.incrementBookedCount(addTcrid, bchid);

                        StudentRegistrationCourses src = new StudentRegistrationCourses();
                        src.setSrcid(++nextSrcId);
                        src.setSrcsrgid(stdReg.getSrgid());
                        src.setSrctcrid(addTcrid);
                        src.setSrctype("REGULARADD");
                        src.setSrcscrid(null);
                        src.setSrcstatus("ACTIVE");
                        src.setSrcfield1("Add/Drop Upload");
                        src.setSrcfield2(null);
                        src.setSrcfield3(null);
                        src.setSrccreatedat(now);
                        src.setSrccreatedby(adminUserId);
                        src.setSrclastupdatedat(null);
                        src.setSrclastupdatedby(null);
                        src.setSrcrowstate(1L);
                        src.setOrigCtpid(ctpid);
                        src.setCurrCtpid(ctpid);
                        studRegCrsRepo.save(src);
                        addsApplied++;
                    }
                }
                return new int[]{dropsApplied, addsApplied, skipped};
            });

            int drops = stats != null ? stats[0] : 0;
            int adds = stats != null ? stats[1] : 0;
            int skipped = stats != null ? stats[2] : 0;
            ra.addFlashAttribute("success",
                    "Add/Drop file committed: " + drops + " drop(s), " + adds + " add(s)"
                            + (skipped > 0 ? " (" + skipped + " skipped)." : "."));

        } catch (Exception e) {
            ra.addFlashAttribute("error", "Error processing Excel file: " + e.getMessage());
        }

        return "redirect:/admin/addDropSave";
    }

    private String readClean(Cell cell, DataFormatter formatter) {
        return cell == null ? "" : formatter.formatCellValue(cell).trim();
    }

    private String readCourseCode(Cell cell, DataFormatter formatter) {
        String val = readClean(cell, formatter);
        if (val.isEmpty() || val.equalsIgnoreCase("N/A") || val.equalsIgnoreCase("null") || val.equals("-")) {
            return "";
        }
        return val;
    }

    private Long resolveCurrentTermId() {
        Long configured = globalConstantsService.getCurrentTermId();
        if (configured != null && termRepo.existsById(configured)) {
            return configured;
        }
        return termRepo.findMaxTrmid();
    }

    private Long resolveAdminUserId(HttpSession session) {
        LoggedUser user = session == null
                ? null
                : (LoggedUser) session.getAttribute(SessionConstants.CURRENT_USER);
        return (user != null && user.getUID() != null) ? user.getUID() : 1L;
    }
}