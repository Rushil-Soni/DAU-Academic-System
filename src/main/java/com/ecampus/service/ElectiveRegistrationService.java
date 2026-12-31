package com.ecampus.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ecampus.dto.ElectiveAllocationDTO.StudentAllocatedElectiveDTO;
import com.ecampus.model.CoursePreferences;
import com.ecampus.model.RegistrationOpenFor;
import com.ecampus.model.SlotPreferences;
import com.ecampus.model.StudentCourseRequirements;
import com.ecampus.model.Students;
import com.ecampus.repository.CoursePreferencesRepository;
import com.ecampus.repository.RegistrationOpenForRepository;
import com.ecampus.repository.SemestersRepository;
import com.ecampus.repository.SlotPreferencesRepository;
import com.ecampus.repository.StudentCourseRequirementsRepository;
import com.ecampus.repository.StudentRegistrationCoursesRepository;
import com.ecampus.repository.TermCoursesRepository;

@Service
public class ElectiveRegistrationService {

    private final GlobalConstantsService globalConstantsService;
    private final StudentRegistrationService registrationService;
    private final SemestersRepository semestersRepo;
    private final RegistrationOpenForRepository registrationOpenForRepo;
    private final TermCoursesRepository termCoursesRepo;
    private final CoursePreferencesRepository coursePrefRepo;
    private final SlotPreferencesRepository slotPrefRepo;
    private final StudentCourseRequirementsRepository studCourseReqRepo;
    private final StudentRegistrationCoursesRepository studRegCoursesRepo;

    public ElectiveRegistrationService(
            GlobalConstantsService globalConstantsService,
            StudentRegistrationService registrationService,
            SemestersRepository semestersRepo,
            RegistrationOpenForRepository registrationOpenForRepo,
            TermCoursesRepository termCoursesRepo,
            CoursePreferencesRepository coursePrefRepo,
            SlotPreferencesRepository slotPrefRepo,
            StudentCourseRequirementsRepository studCourseReqRepo,
            StudentRegistrationCoursesRepository studRegCoursesRepo) {
        this.globalConstantsService = globalConstantsService;
        this.registrationService = registrationService;
        this.semestersRepo = semestersRepo;
        this.registrationOpenForRepo = registrationOpenForRepo;
        this.termCoursesRepo = termCoursesRepo;
        this.coursePrefRepo = coursePrefRepo;
        this.slotPrefRepo = slotPrefRepo;
        this.studCourseReqRepo = studCourseReqRepo;
        this.studRegCoursesRepo = studRegCoursesRepo;
    }

    @Transactional(readOnly = true)
    public ElectiveRegistrationPageData buildRegistrationPage(Long studentId) {
        Students student = requireStudent(studentId);
        Long batchId = student.getStdbchid();
        TermSemester context = resolveTermAndSemester(batchId);

        validateRegistrationWindow(context.termId(), batchId);

        List<Object[]> courses = termCoursesRepo.findCoursesBySlot(context.termId(), "ELECTIVE", batchId);
        List<String> electiveTypes = courses.stream()
                .map(row -> row[6] == null ? null : row[6].toString().trim().toUpperCase(Locale.ROOT))
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();

        Map<Long, List<Object[]>> slotMap = new TreeMap<>();
        for (Object[] row : courses) {
            if (row[7] != null) {
                Long slot = ((Number) row[7]).longValue();
                slotMap.computeIfAbsent(slot, ignored -> new ArrayList<>()).add(row);
            }
        }

        // Pre-load existing preferences so students can edit cleanly
        List<CoursePreferences> existingCoursePrefs = coursePrefRepo.getBySidAndTermId(studentId, context.termId());
        Map<Long, List<Long>> savedCoursePrefs = new LinkedHashMap<>();
        for (CoursePreferences cp : existingCoursePrefs) {
            if (cp.getSlot() != null && cp.getTcrid() != null) {
                savedCoursePrefs.computeIfAbsent(cp.getSlot(), ignored -> new ArrayList<>()).add(cp.getTcrid());
            }
        }

        List<Object[]> existingSlots = slotPrefRepo.getBySid(studentId);
        existingSlots.sort(Comparator.comparing(row ->
                row[1] == null ? Long.MAX_VALUE : ((Number) row[1]).longValue()));
        List<Long> savedSlotPrefs = existingSlots.stream()
                .filter(row -> row[0] != null)
                .map(row -> ((Number) row[0]).longValue())
                .toList();

        Map<String, Long> savedRequirements = new LinkedHashMap<>();
        for (StudentCourseRequirements req : studCourseReqRepo.findBySid(studentId)) {
            if (req.getElectType() != null && req.getCount() != null) {
                savedRequirements.put(req.getElectType().trim().toUpperCase(Locale.ROOT), req.getCount());
            }
        }

        boolean hasSubmitted = !existingCoursePrefs.isEmpty() || !savedRequirements.isEmpty();

        return new ElectiveRegistrationPageData(
                context.semesterId(),
                slotMap,
                electiveTypes,
                hasSubmitted,
                savedCoursePrefs,
                savedSlotPrefs,
                savedRequirements);
    }

    @Transactional
    public void submitPreferences(Long studentId, Map<String, String> allParams) {
        Students student = requireStudent(studentId);
        Long batchId = student.getStdbchid();
        TermSemester context = resolveTermAndSemester(batchId);

        // Enforce window on POST as well as GET
        validateRegistrationWindow(context.termId(), batchId);

        List<Object[]> openCourses = termCoursesRepo.findCoursesBySlot(context.termId(), "ELECTIVE", batchId);
        Map<Long, Long> openTcrToSlot = new HashMap<>();
        Set<String> validElectiveTypes = new HashSet<>();
        for (Object[] row : openCourses) {
            if (row[0] != null && row[7] != null) {
                openTcrToSlot.put(((Number) row[0]).longValue(), ((Number) row[7]).longValue());
            }
            if (row[6] != null) {
                validElectiveTypes.add(row[6].toString().trim().toUpperCase(Locale.ROOT));
            }
        }

        ParsedPreferences parsed = parsePreferences(allParams);
        validateSubmittedPreferences(parsed, openTcrToSlot, validElectiveTypes);

        // Always clear all 3 preference tables atomically before saving
        coursePrefRepo.deleteBySid(studentId);
        slotPrefRepo.deleteBySid(studentId);
        studCourseReqRepo.deleteBySid(studentId);

        studCourseReqRepo.saveAll(buildStudentCourseRequirements(studentId, parsed.electiveRequirements()));
        slotPrefRepo.saveAll(buildSlotPreferences(studentId, parsed.slotPriorities()));
        coursePrefRepo.saveAll(buildCoursePreferences(studentId, parsed.coursePreferencesBySlot()));
    }

    @Transactional(readOnly = true)
    public ElectiveRegistrationViewData buildRegistrationView(Long studentId) {
        Students student = requireStudent(studentId);
        TermSemester context = resolveTermAndSemester(student.getStdbchid());

        List<Object[]> requirements = studCourseReqRepo.getBySid(studentId);
        List<Object[]> slotPreferences = slotPrefRepo.getBySid(studentId);
        List<CoursePreferences> coursePreferences = context.termId() != null
                ? coursePrefRepo.getBySidAndTermId(studentId, context.termId())
                : coursePrefRepo.getBySid(studentId);
        if (coursePreferences.isEmpty()) {
            coursePreferences = coursePrefRepo.getBySid(studentId);
        }

        List<StudentAllocatedElectiveDTO> allocatedElectives = loadAllocatedElectives(studentId, context.semesterId());

        boolean hasPrefs = (requirements != null && !requirements.isEmpty())
                || (slotPreferences != null && !slotPreferences.isEmpty())
                || (coursePreferences != null && !coursePreferences.isEmpty());

        if (!hasPrefs && allocatedElectives.isEmpty()) {
            throw new ElectiveRegistrationNotFoundException("No Elective Registration record found.");
        }

        Map<Long, List<CoursePreferences>> groupedCoursePreferences = new TreeMap<>();
        if (coursePreferences != null) {
            for (CoursePreferences cp : coursePreferences) {
                if (cp.getSlot() != null) {
                    groupedCoursePreferences.computeIfAbsent(cp.getSlot(), ignored -> new ArrayList<>()).add(cp);
                }
            }
            groupedCoursePreferences.values()
                    .forEach(list -> list.sort(Comparator.comparing(CoursePreferences::getPrefIndex)));
        }

        List<Object[]> sortedSlotPrefs = slotPreferences == null ? List.of() : new ArrayList<>(slotPreferences);
        sortedSlotPrefs.sort(Comparator.comparing(row ->
                row[1] == null ? Long.MAX_VALUE : ((Number) row[1]).longValue()));

        return new ElectiveRegistrationViewData(
                groupedCoursePreferences,
                sortedSlotPrefs,
                requirements == null ? List.of() : requirements,
                allocatedElectives);
    }

    @Transactional(readOnly = true)
    public boolean hasSubmittedOrAllocated(Long studentId) {
        if (studentId == null) {
            return false;
        }
        Students student = registrationService.getStudentById(studentId);
        if (student == null) {
            return false;
        }
        TermSemester context = resolveTermAndSemester(student.getStdbchid());
        if (!coursePrefRepo.getBySid(studentId).isEmpty() || !studCourseReqRepo.findBySid(studentId).isEmpty()) {
            return true;
        }
        return !loadAllocatedElectives(studentId, context.semesterId()).isEmpty();
    }

    private List<StudentAllocatedElectiveDTO> loadAllocatedElectives(Long studentId, Long semesterId) {
        if (semesterId == null) {
            return List.of();
        }
        List<StudentAllocatedElectiveDTO> result = new ArrayList<>();
        for (Object[] r : studRegCoursesRepo.findAllocatedElectivesForStudent(studentId, semesterId)) {
            String code = r[0] == null ? "" : r[0].toString();
            String name = r[1] == null ? "" : r[1].toString();
            String ltpc = r[2] == null ? "" : r[2].toString();
            String type = r[3] == null ? "ELECTIVE" : r[3].toString();
            Long slot = r[4] == null ? null : ((Number) r[4]).longValue();
            String marker = r[5] == null ? "" : r[5].toString();
            String phase = ElectiveAllocationService.MARKER_PHASE_1.equals(marker)
                    ? "Phase 1"
                    : (ElectiveAllocationService.MARKER_PHASE_2.equals(marker) ? "Phase 2" : "Allocated");
            result.add(new StudentAllocatedElectiveDTO(code, name, ltpc, type, slot, phase));
        }
        return result;
    }

    private TermSemester resolveTermAndSemester(Long batchId) {
        Long configuredTermId = globalConstantsService.getCurrentTermId();
        if (configuredTermId != null) {
            Long semId = semestersRepo.findActiveSemByBchAndTrm(batchId, configuredTermId);
            if (semId != null) {
                return new TermSemester(configuredTermId, semId);
            }
        }
        Long fallbackTermId = semestersRepo.findMaxTrmIdByBchId(batchId);
        Long fallbackSemId = fallbackTermId != null
                ? semestersRepo.findActiveSemByBchAndTrm(batchId, fallbackTermId)
                : null;
        if (fallbackSemId == null) {
            fallbackSemId = registrationService.getMaxSemesterId(batchId);
        }
        return new TermSemester(fallbackTermId, fallbackSemId);
    }

    private void validateRegistrationWindow(Long termId, Long batchId) {
        if (termId == null) {
            throw new ElectiveRegistrationClosedException("No active term is configured for your batch.");
        }
        RegistrationOpenFor window = registrationOpenForRepo.getRofByTrmBch(termId, batchId, "Elective");
        LocalDateTime now = LocalDateTime.now();
        if (window == null || window.getStartdate() == null || now.isBefore(window.getStartdate())) {
            throw new ElectiveRegistrationClosedException("Elective Registration is not yet open.");
        }
        if (window.getEnddate() != null && now.isAfter(window.getEnddate())) {
            throw new ElectiveRegistrationClosedException("Elective Registration has ended.");
        }
    }

    private void validateSubmittedPreferences(
            ParsedPreferences parsed,
            Map<Long, Long> openTcrToSlot,
            Set<String> validElectiveTypes) {

        if (parsed.coursePreferencesBySlot().isEmpty()) {
            throw new IllegalArgumentException("Please select at least one elective course.");
        }

        for (Map.Entry<Long, Map<Long, Long>> entry : parsed.coursePreferencesBySlot().entrySet()) {
            Long slot = entry.getKey();
            if (!parsed.slotPriorities().containsKey(slot)) {
                throw new IllegalArgumentException("Please assign a priority rank for Slot " + slot + ".");
            }
            for (Long tcrId : entry.getValue().values()) {
                Long expectedSlot = openTcrToSlot.get(tcrId);
                if (expectedSlot == null || !expectedSlot.equals(slot)) {
                    throw new IllegalArgumentException("One or more selected courses are not open in Slot " + slot + ".");
                }
            }
        }

        // Only keep slot priorities for slots that actually have chosen courses
        parsed.slotPriorities().keySet().retainAll(parsed.coursePreferencesBySlot().keySet());

        Set<Long> uniqueRanks = new HashSet<>();
        for (Long rank : parsed.slotPriorities().values()) {
            if (rank == null || rank <= 0 || !uniqueRanks.add(rank)) {
                throw new IllegalArgumentException("Slot priorities must be unique positive numbers.");
            }
        }

        long totalRequired = 0;
        for (Map.Entry<String, Long> req : parsed.electiveRequirements().entrySet()) {
            if (!validElectiveTypes.isEmpty() && !validElectiveTypes.contains(req.getKey())) {
                continue;
            }
            if (req.getValue() == null || req.getValue() < 0) {
                throw new IllegalArgumentException("Elective counts must be non-negative whole numbers.");
            }
            totalRequired += req.getValue();
        }
        if (totalRequired <= 0) {
            throw new IllegalArgumentException("Please request at least 1 course in one or more elective types.");
        }
    }

    private ParsedPreferences parsePreferences(Map<String, String> allParams) {
        Map<Long, Map<Long, Long>> coursePreferencesBySlot = new HashMap<>();
        Map<Long, Long> slotPriorities = new HashMap<>();
        Map<String, Long> electiveRequirements = new LinkedHashMap<>();

        allParams.forEach((key, value) -> {
            if (value == null || value.trim().isEmpty()) {
                return;
            }
            try {
                if (key.startsWith("pref_")) {
                    String[] parts = key.split("_");
                    if (parts.length == 3) {
                        Long slotNo = Long.parseLong(parts[1]);
                        Long tcrId = Long.parseLong(parts[2]);
                        Long rank = Long.parseLong(value.trim());
                        if (rank > 0) {
                            coursePreferencesBySlot.computeIfAbsent(slotNo, ignored -> new TreeMap<>()).put(rank, tcrId);
                        }
                    }
                } else if (key.startsWith("slotPriority_")) {
                    String[] parts = key.split("_");
                    if (parts.length == 2) {
                        Long slotNo = Long.parseLong(parts[1]);
                        slotPriorities.put(slotNo, Long.parseLong(value.trim()));
                    }
                } else if (key.startsWith("count_")) {
                    String type = key.substring("count_".length()).trim().toUpperCase(Locale.ROOT);
                    electiveRequirements.put(type, Long.parseLong(value.trim()));
                }
            } catch (NumberFormatException ignored) {
                // Skip non-numeric form fields such as _csrf
            }
        });

        return new ParsedPreferences(coursePreferencesBySlot, slotPriorities, electiveRequirements);
    }

    private List<StudentCourseRequirements> buildStudentCourseRequirements(
            Long studentId, Map<String, Long> electiveRequirements) {
        List<StudentCourseRequirements> list = new ArrayList<>();
        for (Map.Entry<String, Long> entry : electiveRequirements.entrySet()) {
            StudentCourseRequirements scr = new StudentCourseRequirements();
            scr.setSid(studentId);
            scr.setElectType(entry.getKey());
            scr.setCount(entry.getValue());
            list.add(scr);
        }
        return list;
    }

    private List<SlotPreferences> buildSlotPreferences(Long studentId, Map<Long, Long> slotPriorities) {
        List<SlotPreferences> list = new ArrayList<>();
        for (Map.Entry<Long, Long> entry : slotPriorities.entrySet()) {
            SlotPreferences sp = new SlotPreferences();
            sp.setSid(studentId);
            sp.setSlot(entry.getKey());
            sp.setPrefIndex(entry.getValue());
            list.add(sp);
        }
        return list;
    }

    private List<CoursePreferences> buildCoursePreferences(
            Long studentId, Map<Long, Map<Long, Long>> coursePreferencesBySlot) {
        List<CoursePreferences> list = new ArrayList<>();
        for (Map.Entry<Long, Map<Long, Long>> slotEntry : coursePreferencesBySlot.entrySet()) {
            Long slot = slotEntry.getKey();
            for (Map.Entry<Long, Long> prefEntry : slotEntry.getValue().entrySet()) {
                CoursePreferences cp = new CoursePreferences();
                cp.setSid(studentId);
                cp.setSlot(slot);
                cp.setPrefIndex(prefEntry.getKey());
                cp.setTcrid(prefEntry.getValue());
                list.add(cp);
            }
        }
        return list;
    }

    private Students requireStudent(Long studentId) {
        if (studentId == null) {
            throw new ElectiveRegistrationNotFoundException("Unable to resolve student account.");
        }
        Students student = registrationService.getStudentById(studentId);
        if (student == null) {
            throw new ElectiveRegistrationNotFoundException("Student record was not found.");
        }
        return student;
    }

    private record TermSemester(Long termId, Long semesterId) {
    }

    private record ParsedPreferences(
            Map<Long, Map<Long, Long>> coursePreferencesBySlot,
            Map<Long, Long> slotPriorities,
            Map<String, Long> electiveRequirements) {
    }

    public record ElectiveRegistrationPageData(
            Long semesterId,
            Map<Long, List<Object[]>> slotMap,
            List<String> electiveTypes,
            boolean hasSubmittedPreferences,
            Map<Long, List<Long>> savedCoursePrefs,
            List<Long> savedSlotPrefs,
            Map<String, Long> savedRequirements) {
    }

    public record ElectiveRegistrationViewData(
            Map<Long, List<CoursePreferences>> groupedCoursePreferences,
            List<Object[]> slotPreferences,
            List<Object[]> requirements,
            List<StudentAllocatedElectiveDTO> allocatedElectives) {
    }

    public static class ElectiveRegistrationClosedException extends RuntimeException {
        public ElectiveRegistrationClosedException(String message) {
            super(message);
        }
    }

    public static class ElectiveRegistrationNotFoundException extends RuntimeException {
        public ElectiveRegistrationNotFoundException(String message) {
            super(message);
        }
    }
}