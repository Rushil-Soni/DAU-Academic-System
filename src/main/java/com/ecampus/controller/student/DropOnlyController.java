package com.ecampus.controller.student;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.model.RegistrationOpenFor;
import com.ecampus.model.StudentRegistrationCourses;
import com.ecampus.model.StudentRegistrations;
import com.ecampus.model.Students;
import com.ecampus.repository.RegistrationOpenForRepository;
import com.ecampus.repository.SemestersRepository;
import com.ecampus.repository.StudentRegistrationCoursesRepository;
import com.ecampus.repository.StudentRegistrationsRepository;
import com.ecampus.repository.TermCourseAvailableForRepository;
import com.ecampus.repository.TermCoursesRepository;
import com.ecampus.repository.TermsRepository;
import com.ecampus.service.GlobalConstantsService;
import com.ecampus.service.StudentRegistrationService;
import com.ecampus.session.SessionConstants;
import com.ecampus.util.LoggedUser;
import com.ecampus.util.UnAuthorisedUserException;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpSession;

@Controller
public class DropOnlyController {

    private static final DateTimeFormatter DEADLINE_FMT =
            DateTimeFormatter.ofPattern("HH:mm 'hrs on' dd MMMM yyyy");
    private static final DateTimeFormatter DROPPED_AT_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm");

    private final GlobalConstantsService globalConstantsService;
    private final StudentRegistrationService registrationService;
    private final TermsRepository termRepo;
    private final SemestersRepository semRepo;
    private final StudentRegistrationsRepository stdRegRepo;
    private final StudentRegistrationCoursesRepository stdRegCrsRepo;
    private final TermCoursesRepository trmCrsRepo;
    private final TermCourseAvailableForRepository trmCrsAvailableForRepo;
    private final RegistrationOpenForRepository registrationOpenForRepo;

    @PersistenceContext
    private EntityManager entityManager;

    public DropOnlyController(
            GlobalConstantsService globalConstantsService,
            StudentRegistrationService registrationService,
            TermsRepository termRepo,
            SemestersRepository semRepo,
            StudentRegistrationsRepository stdRegRepo,
            StudentRegistrationCoursesRepository stdRegCrsRepo,
            TermCoursesRepository trmCrsRepo,
            TermCourseAvailableForRepository trmCrsAvailableForRepo,
            RegistrationOpenForRepository registrationOpenForRepo) {
        this.globalConstantsService = globalConstantsService;
        this.registrationService = registrationService;
        this.termRepo = termRepo;
        this.semRepo = semRepo;
        this.stdRegRepo = stdRegRepo;
        this.stdRegCrsRepo = stdRegCrsRepo;
        this.trmCrsRepo = trmCrsRepo;
        this.trmCrsAvailableForRepo = trmCrsAvailableForRepo;
        this.registrationOpenForRepo = registrationOpenForRepo;
    }

    @GetMapping({"/student/drop", "/student/dropOnly", "/student/drop-only"})
    public String showDropOnlyPage(HttpSession session, Model model, RedirectAttributes redirectAttributes) {
        Long studentId = resolveStudentId(session);
        if (studentId == null) {
            redirectAttributes.addFlashAttribute("error", "Unable to resolve student account.");
            return "redirect:/student/dashboard";
        }

        Students st = registrationService.getStudentById(studentId);
        if (st == null) {
            redirectAttributes.addFlashAttribute("error", "Student record not found.");
            return "redirect:/student/dashboard";
        }

        Long trmid = resolveCurrentTermId(st.getStdbchid());
        RegistrationOpenFor rof = trmid != null
                ? registrationOpenForRepo.getRofByTrmBch(trmid, st.getStdbchid(), "DropOnly")
                : null;
        String windowError = validateDropWindow(trmid, rof);
        if (windowError != null) {
            redirectAttributes.addFlashAttribute("error", windowError);
            return "redirect:/student/dashboard";
        }

        Long strid = resolveSemesterId(st.getStdbchid(), trmid);
        StudentRegistrations stdReg = strid != null
                ? stdRegRepo.findByStudentIdAndSemesterId(studentId, strid)
                : null;
        if (stdReg == null) {
            redirectAttributes.addFlashAttribute("error", "No active semester registration found for the current term.");
            return "redirect:/student/dashboard";
        }

        List<Long> electRegistered = new ArrayList<>(stdRegCrsRepo.findElectivesForStud(stdReg.getSrgid()));
        electRegistered.retainAll(fetchActiveTcrids(stdReg.getSrgid()));

        List<Object[]> canDrop = electRegistered.isEmpty()
                ? List.of()
                : trmCrsRepo.findCrsByListTcrids(electRegistered);

        List<DroppedCourseView> droppedCourses = fetchDroppedCourses(stdReg.getSrgid());
        String windowEnd = (rof != null && rof.getEnddate() != null)
                ? rof.getEnddate().format(DEADLINE_FMT)
                : null;

        model.addAttribute("canDrop", canDrop);
        model.addAttribute("droppedCourses", droppedCourses);
        model.addAttribute("windowEnd", windowEnd);

        return "student/dropOnly";
    }

    @PostMapping("/student/drop/submit")
    @Transactional
    public String submitDrops(
            @RequestParam(value = "dropCodes", required = false) List<String> dropCodes,
            HttpSession session,
            RedirectAttributes redirectAttributes) {

        Long studentId = resolveStudentId(session);
        if (studentId == null) {
            redirectAttributes.addFlashAttribute("error", "Unable to resolve student account.");
            return "redirect:/student/dashboard";
        }

        Students st = registrationService.getStudentById(studentId);
        if (st == null) {
            redirectAttributes.addFlashAttribute("error", "Student record not found.");
            return "redirect:/student/dashboard";
        }

        Long trmid = resolveCurrentTermId(st.getStdbchid());
        RegistrationOpenFor rof = trmid != null
                ? registrationOpenForRepo.getRofByTrmBch(trmid, st.getStdbchid(), "DropOnly")
                : null;
        String windowError = validateDropWindow(trmid, rof);
        if (windowError != null) {
            redirectAttributes.addFlashAttribute("error", windowError);
            return "redirect:/student/dashboard";
        }

        Set<String> cleanedCodes = new LinkedHashSet<>();
        if (dropCodes != null) {
            for (String raw : dropCodes) {
                if (raw != null && !raw.trim().isEmpty()) {
                    cleanedCodes.add(raw.trim());
                }
            }
        }
        if (cleanedCodes.isEmpty()) {
            redirectAttributes.addFlashAttribute("error", "Please select at least one elective course to drop.");
            return "redirect:/student/drop";
        }

        Long strid = resolveSemesterId(st.getStdbchid(), trmid);
        StudentRegistrations stdReg = strid != null
                ? stdRegRepo.findByStudentIdAndSemesterId(studentId, strid)
                : null;
        if (stdReg == null) {
            redirectAttributes.addFlashAttribute("error", "No active semester registration found for the current term.");
            return "redirect:/student/dashboard";
        }

        Set<Long> activeElectiveTcrids = new LinkedHashSet<>(stdRegCrsRepo.findElectivesForStud(stdReg.getSrgid()));
        activeElectiveTcrids.retainAll(fetchActiveTcrids(stdReg.getSrgid()));

        LocalDateTime now = LocalDateTime.now();
        int droppedCount = 0;

        for (String code : cleanedCodes) {
            List<Object[]> match = trmCrsRepo.findForElectiveRegSave(st.getStdbchid(), trmid, code);
            if (match == null || match.isEmpty()) {
                continue;
            }
            Long tcrid = ((Number) match.get(0)[0]).longValue();
            if (!activeElectiveTcrids.contains(tcrid)) {
                continue;
            }

            StudentRegistrationCourses src = stdRegCrsRepo.findBySrgidTcrid(stdReg.getSrgid(), tcrid);
            if (src == null || "DROPPED".equalsIgnoreCase(src.getSrcstatus())) {
                continue;
            }

            trmCrsAvailableForRepo.decrementBookedCount(tcrid, st.getStdbchid());
            src.setSrcstatus("DROPPED");
            src.setSrclastupdatedat(now);
            src.setSrclastupdatedby(studentId);
            stdRegCrsRepo.save(src);
            droppedCount++;
        }

        if (droppedCount == 0) {
            redirectAttributes.addFlashAttribute("error", "No eligible active elective courses were dropped.");
        } else {
            redirectAttributes.addFlashAttribute(
                    "success",
                    "Successfully dropped " + droppedCount + " elective course" + (droppedCount > 1 ? "s" : "") + ".");
        }

        return "redirect:/student/drop";
    }

    @SuppressWarnings("unchecked")
    private Set<Long> fetchActiveTcrids(Long srgid) {
        List<Object> rows = entityManager.createNativeQuery(
                "SELECT DISTINCT src.srctcrid " +
                "FROM ec2.studentregistrationcourses src " +
                "WHERE src.srcsrgid = :srgid " +
                "  AND src.srcrowstate > 0 " +
                "  AND UPPER(COALESCE(src.srcstatus, 'ACTIVE')) <> 'DROPPED'")
                .setParameter("srgid", srgid)
                .getResultList();

        Set<Long> activeIds = new LinkedHashSet<>();
        for (Object row : rows) {
            if (row instanceof Number num) {
                activeIds.add(num.longValue());
            }
        }
        return activeIds;
    }

    @SuppressWarnings("unchecked")
    private List<DroppedCourseView> fetchDroppedCourses(Long srgid) {
        List<Object[]> rows = entityManager.createNativeQuery(
                "SELECT c.crscode, c.crsname, tc.tcrslot, src.srclastupdatedat " +
                "FROM ec2.studentregistrationcourses src " +
                "JOIN ec2.termcourses tc ON tc.tcrid = src.srctcrid " +
                "JOIN ec2.courses c ON c.crsid = tc.tcrcrsid " +
                "WHERE src.srcsrgid = :srgid " +
                "  AND src.srcrowstate > 0 " +
                "  AND UPPER(src.srcstatus) = 'DROPPED' " +
                "ORDER BY src.srclastupdatedat DESC NULLS LAST, c.crscode ASC")
                .setParameter("srgid", srgid)
                .getResultList();

        List<DroppedCourseView> result = new ArrayList<>();
        for (Object[] row : rows) {
            String code = row[0] != null ? row[0].toString() : "-";
            String name = row[1] != null ? row[1].toString() : "-";
            String slot = row[2] != null ? "Slot " + row[2] : "-";
            String droppedAt = formatTimestamp(row[3]);
            result.add(new DroppedCourseView(code, name, slot, droppedAt));
        }
        return result;
    }

    private String formatTimestamp(Object value) {
        if (value == null) {
            return "-";
        }
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime().format(DROPPED_AT_FMT);
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt.format(DROPPED_AT_FMT);
        }
        return value.toString();
    }

    private String validateDropWindow(Long termId, RegistrationOpenFor rof) {
        if (termId == null) {
            return "No active term configured for Drop-Only.";
        }
        LocalDateTime now = LocalDateTime.now();
        if (rof == null || rof.getStartdate() == null || now.isBefore(rof.getStartdate())) {
            return "Drop-Only window is not yet open.";
        }
        if (rof.getEnddate() != null && now.isAfter(rof.getEnddate())) {
            return "Drop-Only window has ended.";
        }
        return null;
    }

    private Long resolveCurrentTermId(Long batchId) {
        Long configured = globalConstantsService.getCurrentTermId();
        if (configured != null && termRepo.existsById(configured)) {
            return configured;
        }
        Long batchMax = semRepo.findMaxTrmIdByBchId(batchId);
        return batchMax != null ? batchMax : termRepo.findMaxTrmid();
    }

    private Long resolveSemesterId(Long batchId, Long termId) {
        Long strid = semRepo.findActiveSemByBchAndTrm(batchId, termId);
        return strid != null ? strid : semRepo.findSemByBchAndTrm(batchId, termId);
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

    public record DroppedCourseView(String code, String name, String slot, String droppedAt) {
    }
}