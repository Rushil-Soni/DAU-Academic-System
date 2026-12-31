package com.ecampus.controller.student;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.ecampus.model.AddDropPreferences;
import com.ecampus.model.RegistrationOpenFor;
import com.ecampus.model.StudentRegistrations;
import com.ecampus.model.Students;
import com.ecampus.repository.AddDropPreferencesRepository;
import com.ecampus.repository.CoursesRepository;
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
public class AddDropController {

    private static final DateTimeFormatter DEADLINE_FMT =
            DateTimeFormatter.ofPattern("HH:mm 'hrs on' dd MMMM yyyy");

    private final GlobalConstantsService globalConstantsService;
    private final StudentRegistrationService registrationService;
    private final TermsRepository termRepo;
    private final SemestersRepository semRepo;
    private final StudentRegistrationsRepository stdRegRepo;
    private final StudentRegistrationCoursesRepository stdRegCrsRepo;
    private final TermCourseAvailableForRepository trmCrsAvailableForRepo;
    private final TermCoursesRepository trmCrsRepo;
    private final AddDropPreferencesRepository addDropPrefRepo;
    private final CoursesRepository crsRepo;
    private final RegistrationOpenForRepository registrationOpenForRepo;

    @PersistenceContext
    private EntityManager entityManager;

    public AddDropController(
            GlobalConstantsService globalConstantsService,
            StudentRegistrationService registrationService,
            TermsRepository termRepo,
            SemestersRepository semRepo,
            StudentRegistrationsRepository stdRegRepo,
            StudentRegistrationCoursesRepository stdRegCrsRepo,
            TermCourseAvailableForRepository trmCrsAvailableForRepo,
            TermCoursesRepository trmCrsRepo,
            AddDropPreferencesRepository addDropPrefRepo,
            CoursesRepository crsRepo,
            RegistrationOpenForRepository registrationOpenForRepo) {
        this.globalConstantsService = globalConstantsService;
        this.registrationService = registrationService;
        this.termRepo = termRepo;
        this.semRepo = semRepo;
        this.stdRegRepo = stdRegRepo;
        this.stdRegCrsRepo = stdRegCrsRepo;
        this.trmCrsAvailableForRepo = trmCrsAvailableForRepo;
        this.trmCrsRepo = trmCrsRepo;
        this.addDropPrefRepo = addDropPrefRepo;
        this.crsRepo = crsRepo;
        this.registrationOpenForRepo = registrationOpenForRepo;
    }

    @GetMapping({"/student/addDrop", "/student/add-drop"})
    public String getcourses(HttpSession session, Model model, RedirectAttributes redirectAttributes) {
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
                ? registrationOpenForRepo.getRofByTrmBch(trmid, st.getStdbchid(), "AddDrop")
                : null;
        String windowError = validateAddDropWindow(trmid, rof);
        if (windowError != null) {
            AddDropPreferences existing = addDropPrefRepo.findBySid(studentId);
            if (existing != null) {
                redirectAttributes.addFlashAttribute("error", windowError + " Showing your saved Add/Drop preferences.");
                return "redirect:/student/addDrop/view";
            }
            redirectAttributes.addFlashAttribute("error", windowError);
            return "redirect:/student/dashboard";
        }

        Long strid = semRepo.findActiveSemByBchAndTrm(st.getStdbchid(), trmid);
        if (strid == null) {
            strid = semRepo.findSemByBchAndTrm(st.getStdbchid(), trmid);
        }
        StudentRegistrations stdReg = strid != null
                ? stdRegRepo.findByStudentIdAndSemesterId(studentId, strid)
                : null;
        if (stdReg == null) {
            redirectAttributes.addFlashAttribute("error", "No active semester registration found for the current term.");
            return "redirect:/student/dashboard";
        }

        List<Long> electRegistered = new ArrayList<>(stdRegCrsRepo.findElectivesForStud(stdReg.getSrgid()));
        electRegistered.retainAll(fetchActiveTcrids(stdReg.getSrgid()));

        List<Long> remainingCrs = new ArrayList<>(trmCrsAvailableForRepo.findByTrmAndBch(trmid, st.getStdbchid()));
        remainingCrs.removeAll(electRegistered);

        List<Object[]> canDrop = electRegistered.isEmpty() ? List.of() : trmCrsRepo.findCrsByListTcrids(electRegistered);
        List<Object[]> canAdd = remainingCrs.isEmpty() ? List.of() : trmCrsRepo.findCrsByListTcrids(remainingCrs);

        String windowEnd = (rof != null && rof.getEnddate() != null)
                ? rof.getEnddate().format(DEADLINE_FMT)
                : null;

        model.addAttribute("canDrop", canDrop);
        model.addAttribute("canAdd", canAdd);
        model.addAttribute("existingPrefs", addDropPrefRepo.findBySid(studentId));
        model.addAttribute("windowEnd", windowEnd);

        return "student/addDrop";
    }

    @PostMapping("/student/submitAddDrop")
    @Transactional
    public String processAddDrop(
            @RequestParam(value = "addCount", defaultValue = "0") Long addCount,
            @RequestParam(value = "addTcrids", required = false) List<String> addTcrids,
            @RequestParam(value = "dropId1", required = false) String dropId1,
            @RequestParam(value = "replaceIds1", required = false) List<String> replaceIds1,
            @RequestParam(value = "dropId2", required = false) String dropId2,
            @RequestParam(value = "replaceIds2", required = false) List<String> replaceIds2,
            @RequestParam(value = "dropId3", required = false) String dropId3,
            @RequestParam(value = "replaceIds3", required = false) List<String> replaceIds3,
            HttpSession session,
            RedirectAttributes redirectAttributes) {

        Long studentId = resolveStudentId(session);
        if (studentId == null) {
            redirectAttributes.addFlashAttribute("error", "Unable to resolve student account.");
            return "redirect:/student/dashboard";
        }

        Students st = registrationService.getStudentById(studentId);
        Long trmid = resolveCurrentTermId(st.getStdbchid());
        RegistrationOpenFor rof = trmid != null
                ? registrationOpenForRepo.getRofByTrmBch(trmid, st.getStdbchid(), "AddDrop")
                : null;
        String windowError = validateAddDropWindow(trmid, rof);
        if (windowError != null) {
            redirectAttributes.addFlashAttribute("error", windowError);
            return "redirect:/student/dashboard";
        }

        long safeAddCount = Math.max(0L, Math.min(4L, addCount == null ? 0L : addCount));
        String d1 = blankToNull(dropId1);
        String d2 = blankToNull(dropId2);
        String d3 = blankToNull(dropId3);

        AddDropPreferences pref = addDropPrefRepo.findBySid(studentId);
        if (pref == null) {
            pref = new AddDropPreferences();
            pref.setSid(studentId);
        }

        pref.setAddcount(safeAddCount);
        pref.setAddp1(safeAddCount > 0 ? itemAt(addTcrids, 0) : null);
        pref.setAddp2(safeAddCount > 0 ? itemAt(addTcrids, 1) : null);
        pref.setAddp3(safeAddCount > 0 ? itemAt(addTcrids, 2) : null);
        pref.setAddp4(safeAddCount > 0 ? itemAt(addTcrids, 3) : null);

        pref.setDrop1(d1);
        pref.setDrop1_p1(d1 != null ? itemAt(replaceIds1, 0) : null);
        pref.setDrop1_p2(d1 != null ? itemAt(replaceIds1, 1) : null);
        pref.setDrop1_p3(d1 != null ? itemAt(replaceIds1, 2) : null);

        pref.setDrop2(d2);
        pref.setDrop2_p1(d2 != null ? itemAt(replaceIds2, 0) : null);
        pref.setDrop2_p2(d2 != null ? itemAt(replaceIds2, 1) : null);
        pref.setDrop2_p3(d2 != null ? itemAt(replaceIds2, 2) : null);

        pref.setDrop3(d3);
        pref.setDrop3_p1(d3 != null ? itemAt(replaceIds3, 0) : null);
        pref.setDrop3_p2(d3 != null ? itemAt(replaceIds3, 1) : null);
        pref.setDrop3_p3(d3 != null ? itemAt(replaceIds3, 2) : null);

        addDropPrefRepo.save(pref);
        redirectAttributes.addFlashAttribute("success", "Add/Drop preferences saved successfully.");
        return "redirect:/student/addDrop/view";
    }

    @GetMapping({"/student/addDrop/view", "/student/add-drop/view"})
    public String viewAddDropPreferences(Model model, HttpSession session, RedirectAttributes redirectAttributes) {
        Long studentId = resolveStudentId(session);
        if (studentId == null) {
            redirectAttributes.addFlashAttribute("error", "Unable to resolve student account.");
            return "redirect:/student/dashboard";
        }

        AddDropPreferences prefs = addDropPrefRepo.findBySid(studentId);
        if (prefs == null) {
            redirectAttributes.addFlashAttribute("error", "No Add/Drop record found.");
            return "redirect:/student/dashboard";
        }

        Map<String, Object[]> courseDetails = getCourseDetailMap(prefs);

        List<CourseItemView> addChoices = new ArrayList<>();
        addCourseItem(addChoices, 1, prefs.getAddp1(), courseDetails);
        addCourseItem(addChoices, 2, prefs.getAddp2(), courseDetails);
        addCourseItem(addChoices, 3, prefs.getAddp3(), courseDetails);
        addCourseItem(addChoices, 4, prefs.getAddp4(), courseDetails);

        List<DropRequestView> dropRequests = List.of(
                buildDropRequest(1, prefs.getDrop1(), prefs.getDrop1_p1(), prefs.getDrop1_p2(), prefs.getDrop1_p3(), courseDetails),
                buildDropRequest(2, prefs.getDrop2(), prefs.getDrop2_p1(), prefs.getDrop2_p2(), prefs.getDrop2_p3(), courseDetails),
                buildDropRequest(3, prefs.getDrop3(), prefs.getDrop3_p1(), prefs.getDrop3_p2(), prefs.getDrop3_p3(), courseDetails)
        );

        model.addAttribute("prefs", prefs);
        model.addAttribute("addChoices", addChoices);
        model.addAttribute("dropRequests", dropRequests);
        return "student/viewAddDrop";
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

    private void addCourseItem(List<CourseItemView> target, int rank, String code, Map<String, Object[]> details) {
        CourseItemView item = toCourseItem(rank, code, details);
        if (item != null) {
            target.add(item);
        }
    }

    private DropRequestView buildDropRequest(
            int index, String dropCode, String r1, String r2, String r3, Map<String, Object[]> details) {
        CourseItemView dropCourse = toCourseItem(0, dropCode, details);
        List<CourseItemView> replacements = new ArrayList<>();
        addCourseItem(replacements, 1, r1, details);
        addCourseItem(replacements, 2, r2, details);
        addCourseItem(replacements, 3, r3, details);
        return new DropRequestView(index, dropCourse, replacements);
    }

    private CourseItemView toCourseItem(int rank, String rawCode, Map<String, Object[]> details) {
        String code = blankToNull(rawCode);
        if (code == null) {
            return null;
        }
        Object[] row = details.get(code);
        if (row == null) {
            return new CourseItemView(rank, code, "-", "-");
        }
        String crsCode = row.length > 0 && row[0] != null ? row[0].toString() : code;
        String crsName = row.length > 1 && row[1] != null ? row[1].toString() : "-";
        String ltpc = row.length > 2 && row[2] != null ? row[2].toString() : "-";
        return new CourseItemView(rank, crsCode, crsName, ltpc);
    }

    private Map<String, Object[]> getCourseDetailMap(AddDropPreferences p) {
        Set<String> allIds = new LinkedHashSet<>();
        addIfPresent(allIds, p.getAddp1());
        addIfPresent(allIds, p.getAddp2());
        addIfPresent(allIds, p.getAddp3());
        addIfPresent(allIds, p.getAddp4());
        addIfPresent(allIds, p.getDrop1());
        addIfPresent(allIds, p.getDrop1_p1());
        addIfPresent(allIds, p.getDrop1_p2());
        addIfPresent(allIds, p.getDrop1_p3());
        addIfPresent(allIds, p.getDrop2());
        addIfPresent(allIds, p.getDrop2_p1());
        addIfPresent(allIds, p.getDrop2_p2());
        addIfPresent(allIds, p.getDrop2_p3());
        addIfPresent(allIds, p.getDrop3());
        addIfPresent(allIds, p.getDrop3_p1());
        addIfPresent(allIds, p.getDrop3_p2());
        addIfPresent(allIds, p.getDrop3_p3());

        if (allIds.isEmpty()) {
            return Map.of();
        }

        List<Object[]> details = crsRepo.findCrsByListTcrids(new ArrayList<>(allIds));
        Map<String, Object[]> map = new HashMap<>();
        for (Object[] row : details) {
            if (row != null && row[0] != null) {
                map.put(row[0].toString(), row);
            }
        }
        return map;
    }

    private String validateAddDropWindow(Long termId, RegistrationOpenFor rof) {
        if (termId == null) {
            return "No active term configured for Add/Drop.";
        }
        LocalDateTime now = LocalDateTime.now();
        if (rof == null || rof.getStartdate() == null || now.isBefore(rof.getStartdate())) {
            return "Add/Drop is not yet open.";
        }
        if (rof.getEnddate() != null && now.isAfter(rof.getEnddate())) {
            return "Add/Drop has ended.";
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

    private String itemAt(List<String> list, int index) {
        if (list == null || index < 0 || index >= list.size()) {
            return null;
        }
        return blankToNull(list.get(index));
    }

    private String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private void addIfPresent(Set<String> target, String value) {
        String clean = blankToNull(value);
        if (clean != null) {
            target.add(clean);
        }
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

    public record CourseItemView(int rank, String code, String name, String ltpc) {
    }

    public record DropRequestView(int index, CourseItemView dropCourse, List<CourseItemView> replacements) {
        public boolean active() {
            return dropCourse != null;
        }
    }
}