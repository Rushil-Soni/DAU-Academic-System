package com.ecampus.controller.admin;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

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
@RequestMapping("/admin/electiveRegistrationSave")
public class ElectiveRegistrationSaveController {

    private final GlobalConstantsService globalConstantsService;
    private final StudentsRepository studRepo;
    private final TermsRepository termRepo;
    private final SemestersRepository semRepo;
    private final StudentRegistrationsRepository stdRegRepo;
    private final TermCoursesRepository termCrsRepo;
    private final TermCourseAvailableForRepository termCrsAvailableForRepo;
    private final StudentRegistrationCoursesRepository studRegCrsRepo;
    private final TransactionTemplate transactionTemplate;

    public ElectiveRegistrationSaveController(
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
        return "admin/electiveRegistrationSave";
    }

    @PostMapping("/process")
    public String processExcel(
            @RequestParam("file") MultipartFile file,
            HttpSession session,
            RedirectAttributes ra) {

        if (file == null || file.isEmpty()) {
            ra.addFlashAttribute("error", "Please select an Excel file to upload.");
            return "redirect:/admin/electiveRegistrationSave";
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
            int[] cols = detectColumns(sheet.getRow(0), formatter);
            int studentCol = cols[0];
            int courseCol = cols[1];

            int[] stats = transactionTemplate.execute(status -> {
                int inserted = 0;
                int skippedDuplicates = 0;
                long nextSrcId = studRegCrsRepo.findMaxSrcId();
                LocalDateTime now = LocalDateTime.now();

                for (Row row : sheet) {
                    if (row.getRowNum() == 0) {
                        continue;
                    }
                    String stdinstid = readTrimmed(row.getCell(studentCol), formatter);
                    String crscode = readTrimmed(row.getCell(courseCol), formatter);
                    if (stdinstid.isEmpty() && crscode.isEmpty()) {
                        continue; // Skip blank trailing rows
                    }
                    if (stdinstid.isEmpty() || crscode.isEmpty()) {
                        throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                + " is missing Student ID or Course Code.");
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

                    List<Object[]> tcrctp = termCrsRepo.findForElectiveRegSave(bchid, trmid, crscode);
                    if (tcrctp == null || tcrctp.isEmpty()) {
                        throw new IllegalArgumentException("Row " + (row.getRowNum() + 1)
                                + ": Elective course " + crscode + " is not open for student " + stdinstid + "'s batch.");
                    }

                    Object[] value = tcrctp.get(0);
                    Long tcrid = ((Number) value[0]).longValue();
                    Long ctpid = value[1] == null ? null : ((Number) value[1]).longValue();

                    if (!studRegCrsRepo.findActiveRegistrationOfferingPairs(
                            List.of(stdReg.getSrgid()), List.of(tcrid)).isEmpty()) {
                        skippedDuplicates++;
                        continue;
                    }

                    termCrsAvailableForRepo.incrementBookedCount(tcrid, bchid);

                    StudentRegistrationCourses src = new StudentRegistrationCourses();
                    src.setSrcid(++nextSrcId);
                    src.setSrcsrgid(stdReg.getSrgid());
                    src.setSrctcrid(tcrid);
                    src.setSrctype("REGULARADD");
                    src.setSrcscrid(null);
                    src.setSrcstatus("ACTIVE");
                    src.setSrcfield1("Manual Elective Excel Upload");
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
                    inserted++;
                }
                return new int[]{inserted, skippedDuplicates};
            });

            int inserted = stats != null ? stats[0] : 0;
            int duplicates = stats != null ? stats[1] : 0;
            ra.addFlashAttribute("success",
                    "Excel processed successfully: " + inserted + " allocation(s) saved"
                            + (duplicates > 0 ? ", " + duplicates + " duplicate(s) skipped." : "."));

        } catch (Exception ex) {
            ra.addFlashAttribute("error", "Error processing Excel file: " + ex.getMessage());
        }

        return "redirect:/admin/electiveRegistrationSave";
    }

    private int[] detectColumns(Row headerRow, DataFormatter formatter) {
        int studentCol = 0;
        int courseCol = 4;
        if (headerRow == null) {
            return new int[]{studentCol, courseCol};
        }
        for (Cell cell : headerRow) {
            String h = readTrimmed(cell, formatter).toLowerCase(Locale.ROOT);
            if (h.contains("student inst id") || h.equals("studentid") || h.equals("stdinstid")) {
                studentCol = cell.getColumnIndex();
            } else if (h.contains("course code") || h.equals("courseid") || h.equals("crscode") || h.contains("(cno)")) {
                courseCol = cell.getColumnIndex();
            }
        }
        return new int[]{studentCol, courseCol};
    }

    private String readTrimmed(Cell cell, DataFormatter formatter) {
        return cell == null ? "" : formatter.formatCellValue(cell).trim();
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