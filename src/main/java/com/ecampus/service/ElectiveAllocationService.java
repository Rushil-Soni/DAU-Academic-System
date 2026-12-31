package com.ecampus.service;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ecampus.dto.ElectiveAllocationDTO.AllocationRow;
import com.ecampus.dto.ElectiveAllocationDTO.AllocationRunPreview;
import com.ecampus.dto.ElectiveAllocationDTO.AuditLogRow;
import com.ecampus.dto.ElectiveAllocationDTO.BatchReadiness;
import com.ecampus.dto.ElectiveAllocationDTO.BatchRunSummary;
import com.ecampus.dto.ElectiveAllocationDTO.SeatSummaryRow;
import com.ecampus.dto.ElectiveAllocationDTO.TermOption;
import com.ecampus.model.Batches;
import com.ecampus.model.CoursePreferences;
import com.ecampus.model.CourseTypes;
import com.ecampus.model.Courses;
import com.ecampus.model.Semesters;
import com.ecampus.model.SlotPreferences;
import com.ecampus.model.StudentCourseRequirements;
import com.ecampus.model.StudentRegistrationCourses;
import com.ecampus.model.StudentRegistrations;
import com.ecampus.model.Students;
import com.ecampus.model.TermCourseAvailableFor;
import com.ecampus.model.TermCourses;
import com.ecampus.model.Terms;
import com.ecampus.repository.BatchesRepository;
import com.ecampus.repository.CoursePreferencesRepository;
import com.ecampus.repository.CourseTypesRepository;
import com.ecampus.repository.SchemeCoursesRepository;
import com.ecampus.repository.SemestersRepository;
import com.ecampus.repository.SlotPreferencesRepository;
import com.ecampus.repository.StudentCourseRequirementsRepository;
import com.ecampus.repository.StudentRegistrationCoursesRepository;
import com.ecampus.repository.StudentRegistrationsRepository;
import com.ecampus.repository.TermCourseAvailableForRepository;
import com.ecampus.repository.TermCoursesRepository;
import com.ecampus.repository.TermsRepository;
import com.ecampus.service.ElectiveAllocationAlgorithm.BatchData;
import com.ecampus.service.ElectiveAllocationAlgorithm.BatchExecutionResult;
import com.ecampus.service.ElectiveAllocationAlgorithm.CourseOffering;
import com.ecampus.service.ElectiveAllocationAlgorithm.CoursePref;
import com.ecampus.service.ElectiveAllocationAlgorithm.ExistingElective;
import com.ecampus.service.ElectiveAllocationAlgorithm.SlotPref;
import com.ecampus.service.ElectiveAllocationAlgorithm.StudentProfile;

import jakarta.persistence.EntityManager;

@Service
public class ElectiveAllocationService {

    public static final String MARKER_PHASE_1 = "ELECTIVE_ALLOCATION_PHASE_1";
    public static final String MARKER_PHASE_2 = "ELECTIVE_ALLOCATION_PHASE_2";
    private static final long COMMIT_ADVISORY_LOCK_KEY = 7_314_902_117L;

    private final GlobalConstantsService globalConstantsService;
    private final TermsRepository termsRepository;
    private final BatchesRepository batchesRepository;
    private final SemestersRepository semestersRepository;
    private final CourseTypesRepository courseTypesRepository;
    private final StudentRegistrationsRepository registrationsRepository;
    private final StudentRegistrationCoursesRepository registrationCoursesRepository;
    private final StudentCourseRequirementsRepository requirementsRepository;
    private final SlotPreferencesRepository slotPreferencesRepository;
    private final CoursePreferencesRepository coursePreferencesRepository;
    private final SchemeCoursesRepository schemeCoursesRepository;
    private final TermCourseAvailableForRepository availabilityRepository;
    private final TermCoursesRepository termCoursesRepository;
    private final ElectiveAllocationAlgorithm algorithm;
    private final EntityManager entityManager;

    public ElectiveAllocationService(
            GlobalConstantsService globalConstantsService,
            TermsRepository termsRepository,
            BatchesRepository batchesRepository,
            SemestersRepository semestersRepository,
            CourseTypesRepository courseTypesRepository,
            StudentRegistrationsRepository registrationsRepository,
            StudentRegistrationCoursesRepository registrationCoursesRepository,
            StudentCourseRequirementsRepository requirementsRepository,
            SlotPreferencesRepository slotPreferencesRepository,
            CoursePreferencesRepository coursePreferencesRepository,
            SchemeCoursesRepository schemeCoursesRepository,
            TermCourseAvailableForRepository availabilityRepository,
            TermCoursesRepository termCoursesRepository,
            ElectiveAllocationAlgorithm algorithm,
            EntityManager entityManager) {
        this.globalConstantsService = globalConstantsService;
        this.termsRepository = termsRepository;
        this.batchesRepository = batchesRepository;
        this.semestersRepository = semestersRepository;
        this.courseTypesRepository = courseTypesRepository;
        this.registrationsRepository = registrationsRepository;
        this.registrationCoursesRepository = registrationCoursesRepository;
        this.requirementsRepository = requirementsRepository;
        this.slotPreferencesRepository = slotPreferencesRepository;
        this.coursePreferencesRepository = coursePreferencesRepository;
        this.schemeCoursesRepository = schemeCoursesRepository;
        this.availabilityRepository = availabilityRepository;
        this.termCoursesRepository = termCoursesRepository;
        this.algorithm = algorithm;
        this.entityManager = entityManager;
    }

    public Long resolveDefaultTermId() {
        Long configuredTermId = globalConstantsService.getCurrentTermId();
        if (configuredTermId != null && termsRepository.existsById(configuredTermId)) {
            return configuredTermId;
        }
        return termsRepository.findMaxTrmid();
    }

    @Transactional(readOnly = true)
    public List<TermOption> getSelectableTerms() {
        return termsRepository.findAll().stream()
                .filter(t -> t.getTrmrowstate() == null || t.getTrmrowstate() > 0)
                .sorted(Comparator.comparing(Terms::getTrmid).reversed())
                .map(t -> new TermOption(t.getTrmid(), formatTermLabel(t)))
                .toList();
    }

    @Transactional(readOnly = true)
    public String getTermLabel(Long termId) {
        if (termId == null) {
            return "";
        }
        return termsRepository.findById(termId)
                .map(this::formatTermLabel)
                .orElse("Term " + termId);
    }

    @Transactional(readOnly = true)
    public List<BatchReadiness> getBatchReadiness(Long termId) {
        if (termId == null) {
            return List.of();
        }

        List<BatchReadiness> readinessList = new ArrayList<>();
        for (Batches batch : batchesRepository.findBatchesForTerm(termId)) {
            Long batchId = batch.getBchid();
            Long semesterId = semestersRepository.findActiveSemByBchAndTrm(batchId, termId);
            if (semesterId == null) {
                continue;
            }

            String semesterName = semestersRepository.findById(semesterId)
                    .map(Semesters::getStrname)
                    .orElse("Semester " + semesterId);

            List<StudentRegistrations> regs = registrationsRepository.findBySemesterOrderByStudentInstId(semesterId);
            Set<Long> registeredStudentIds = regs.stream()
                    .filter(this::isActiveRegistration)
                    .map(r -> r.getStudent().getStdid())
                    .collect(Collectors.toSet());

            Set<Long> withReq = requirementsRepository.findByBatchId(batchId).stream()
                    .filter(r -> r.getCount() != null && r.getCount() > 0)
                    .map(StudentCourseRequirements::getSid)
                    .collect(Collectors.toSet());
            Set<Long> withSlots = slotPreferencesRepository.findByBatchId(batchId).stream()
                    .map(SlotPreferences::getSid)
                    .collect(Collectors.toSet());
            Set<Long> withCourses = coursePreferencesRepository.findByBatchIdAndTermId(batchId, termId).stream()
                    .map(CoursePreferences::getSid)
                    .collect(Collectors.toSet());

            Set<Long> allCompleteSubmitters = new HashSet<>(withReq);
            allCompleteSubmitters.retainAll(withSlots);
            allCompleteSubmitters.retainAll(withCourses);

            int submittedRegistered = (int) allCompleteSubmitters.stream()
                    .filter(registeredStudentIds::contains)
                    .count();
            int unregisteredSubmitted = allCompleteSubmitters.size() - submittedRegistered;

            List<TermCourseAvailableFor> availability =
                    availabilityRepository.findElectiveAvailabilityForAllocation(termId, batchId);
            int openCourses = (int) availability.stream().filter(tca -> remainingSeats(tca) > 0).count();
            long availableSeats = availability.stream().mapToLong(this::remainingSeats).sum();

            Map<String, Integer> instReqs = loadInstitutionalRequirements(batchId, termId);

            boolean phase1Done = registrationCoursesRepository
                    .countPriorElectiveAllocationRows(batchId, termId, MARKER_PHASE_1) > 0;
            boolean phase2Done = registrationCoursesRepository
                    .countPriorElectiveAllocationRows(batchId, termId, MARKER_PHASE_2) > 0;

            readinessList.add(new BatchReadiness(
                    batchId,
                    formatBatchLabel(batch),
                    semesterId,
                    semesterName,
                    registeredStudentIds.size(),
                    submittedRegistered,
                    unregisteredSubmitted,
                    openCourses,
                    availableSeats,
                    instReqs,
                    phase1Done,
                    phase2Done));
        }
        return readinessList;
    }

    /**
     * Runs the 10-iteration allocation algorithm in memory without mutating any DB table.
     */
    @Transactional(readOnly = true)
    public AllocationRunPreview generatePreview(Long termId, List<Long> selectedBatchIds, boolean phaseOne, Long shuffleSeed) {
        if (termId == null || termId <= 0) {
            throw new IllegalArgumentException("Please select a valid academic term.");
        }
        List<Long> batchIds = selectedBatchIds == null ? List.of() : selectedBatchIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        if (batchIds.isEmpty()) {
            throw new IllegalArgumentException("Please select at least one batch to allocate.");
        }

        Terms term = termsRepository.findById(termId)
                .orElseThrow(() -> new IllegalArgumentException("Selected term was not found."));
        String termLabel = formatTermLabel(term);
        long effectiveSeed = shuffleSeed != null ? shuffleSeed : new SecureRandom().nextLong();
        String marker = phaseOne ? MARKER_PHASE_1 : MARKER_PHASE_2;

        Map<Long, Batches> activeBatchesById = batchesRepository.findBatchesForTerm(termId).stream()
                .collect(Collectors.toMap(Batches::getBchid, b -> b, (a, b) -> a));

        List<BatchRunSummary> batchSummaries = new ArrayList<>();
        List<AllocationRow> allAllocations = new ArrayList<>();
        List<SeatSummaryRow> allSeats = new ArrayList<>();
        List<AuditLogRow> allAuditLogs = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (Long batchId : batchIds) {
            Batches batch = activeBatchesById.get(batchId);
            if (batch == null) {
                throw new IllegalArgumentException("Batch " + batchId + " is not open for electives in " + termLabel + ".");
            }
            String batchLabel = formatBatchLabel(batch);
            if (registrationCoursesRepository.countPriorElectiveAllocationRows(batchId, termId, marker) > 0) {
                throw new IllegalStateException((phaseOne ? "Phase 1" : "Phase 2")
                        + " has already been committed for " + batchLabel + " in " + termLabel + ".");
            }

            LoadedBatch loaded = loadBatchData(termId, batch, batchLabel, warnings);
            BatchExecutionResult result = algorithm.allocateBatch(loaded.batchData(), phaseOne, effectiveSeed);

            allAllocations.addAll(result.allocations());
            allSeats.addAll(result.seatSummaries());
            allAuditLogs.addAll(result.auditLogs());
            batchSummaries.add(new BatchRunSummary(
                    batchId,
                    batchLabel,
                    loaded.batchData().students().size(),
                    loaded.skippedStudents(),
                    loaded.batchData().courses().size(),
                    result.allocations().size()));
        }

        return new AllocationRunPreview(
                UUID.randomUUID().toString(),
                termId,
                termLabel,
                phaseOne,
                phaseOne ? "Phase 1 (Institutional Cap)" : "Phase 2 (Student Request)",
                effectiveSeed,
                ElectiveAllocationAlgorithm.NITER,
                LocalDateTime.now(),
                false,
                List.copyOf(batchSummaries),
                List.copyOf(allAllocations),
                List.copyOf(allSeats),
                List.copyOf(allAuditLogs),
                List.copyOf(warnings));
    }

    /**
     * Atomically commits the exact reviewed preview snapshot into studentregistrationcourses
     * and increments booked seats in termcourseavailablefor under row-level locks.
     */
    @Transactional
    public AllocationRunPreview commitAllocation(AllocationRunPreview preview, Long adminUserId) {
        if (preview == null) {
            throw new IllegalArgumentException("No allocation preview is available. Run preview first.");
        }
        if (preview.committed()) {
            throw new IllegalStateException("This allocation preview has already been committed.");
        }
        if (adminUserId == null) {
            throw new IllegalStateException("Administrator session expired. Please log in again.");
        }
        if (preview.allocations().isEmpty()) {
            throw new IllegalStateException("Preview produced 0 allocations; nothing was written to the database.");
        }

        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:lockKey)")
                .setParameter("lockKey", COMMIT_ADVISORY_LOCK_KEY)
                .getSingleResult();

        String marker = preview.phaseOne() ? MARKER_PHASE_1 : MARKER_PHASE_2;
        Map<Long, List<AllocationRow>> allocationsByBatch = preview.allocations().stream()
                .collect(Collectors.groupingBy(AllocationRow::batchId, LinkedHashMap::new, Collectors.toList()));

        long nextSrcId = registrationCoursesRepository.findMaxSrcId();
        LocalDateTime now = LocalDateTime.now();
        List<StudentRegistrationCourses> rowsToInsert = new ArrayList<>();
        List<TermCourseAvailableFor> seatsToUpdate = new ArrayList<>();

        for (Map.Entry<Long, List<AllocationRow>> entry : allocationsByBatch.entrySet()) {
            Long batchId = entry.getKey();
            List<AllocationRow> batchRows = entry.getValue();
            Long semesterId = batchRows.get(0).semesterId();

            if (registrationCoursesRepository.countPriorElectiveAllocationRows(batchId, preview.termId(), marker) > 0) {
                throw new IllegalStateException("Allocation phase was already committed for "
                        + batchRows.get(0).batchLabel() + ". Commit aborted.");
            }

            List<TermCourseAvailableFor> lockedSeats =
                    availabilityRepository.lockElectiveAvailabilityForAllocation(preview.termId(), batchId);
            Map<Long, TermCourseAvailableFor> seatByTcrId = new HashMap<>();
            for (TermCourseAvailableFor tca : lockedSeats) {
                seatByTcrId.put(tca.getTcatcrid(), tca);
            }

            Set<String> existingStudentSlots = registrationCoursesRepository
                    .findExistingElectiveAllocations(batchId, preview.termId(), semesterId).stream()
                    .filter(r -> r[0] != null && r[4] != null)
                    .map(r -> r[0] + ":" + r[4])
                    .collect(Collectors.toSet());

            List<Long> srgIds = batchRows.stream().map(AllocationRow::srgId).distinct().toList();
            List<Long> tcrIds = batchRows.stream().map(AllocationRow::tcrId).distinct().toList();
            Set<String> existingPairs = (!srgIds.isEmpty() && !tcrIds.isEmpty())
                    ? registrationCoursesRepository.findActiveRegistrationOfferingPairs(srgIds, tcrIds).stream()
                            .map(r -> r[0] + ":" + r[1])
                            .collect(Collectors.toSet())
                    : Set.of();

            Map<Long, Long> incrementPerTcr = new HashMap<>();
            for (AllocationRow row : batchRows) {
                if (existingStudentSlots.contains(row.studentId() + ":" + row.slot())) {
                    throw new IllegalStateException("Slot conflict detected for student " + row.studentInstId()
                            + " in Slot " + row.slot() + ". Re-run preview before committing.");
                }
                if (existingPairs.contains(row.srgId() + ":" + row.tcrId())) {
                    throw new IllegalStateException("Student " + row.studentInstId() + " is already registered in "
                            + row.courseCode() + ". Re-run preview before committing.");
                }
                incrementPerTcr.merge(row.tcrId(), 1L, Long::sum);
            }

            for (Map.Entry<Long, Long> seatInc : incrementPerTcr.entrySet()) {
                TermCourseAvailableFor tca = seatByTcrId.get(seatInc.getKey());
                if (tca == null) {
                    throw new IllegalStateException("Course offering " + seatInc.getKey()
                            + " is no longer open. Re-run preview.");
                }
                long total = tca.getTca_seats() == null ? 0L : tca.getTca_seats();
                long booked = tca.getTca_booked() == null ? 0L : tca.getTca_booked();
                if (booked + seatInc.getValue() > total) {
                    throw new IllegalStateException("Seat capacity changed for offering " + seatInc.getKey()
                            + " (remaining: " + Math.max(0, total - booked) + ", needed: " + seatInc.getValue()
                            + "). Re-run preview.");
                }
                tca.setTca_booked(booked + seatInc.getValue());
                tca.setTcalastupdatedat(now);
                tca.setTcalastupdatedby(adminUserId);
                seatsToUpdate.add(tca);
            }

            for (AllocationRow row : batchRows) {
                StudentRegistrationCourses src = new StudentRegistrationCourses();
                src.setSrcid(++nextSrcId);
                src.setSrcsrgid(row.srgId());
                src.setSrctcrid(row.tcrId());
                src.setSrctype("REGULARADD");
                src.setSrcscrid(null);
                src.setSrcstatus("ACTIVE");
                src.setSrcfield1("Elective Allocation");
                src.setSrcfield2(marker);
                src.setSrcfield3(preview.runId());
                src.setSrccreatedat(now);
                src.setSrccreatedby(adminUserId);
                src.setSrcrowstate(1L);
                src.setOrigCtpid(row.ctpid());
                src.setCurrCtpid(row.ctpid());
                rowsToInsert.add(src);
            }
        }

        registrationCoursesRepository.saveAll(rowsToInsert);
        availabilityRepository.saveAll(seatsToUpdate);
        entityManager.flush();

        return preview.markCommitted();
    }

    /**
     * Loads permanently committed elective allocations directly from PostgreSQL for a term.
     */
    @Transactional(readOnly = true)
    public List<AllocationRow> getCommittedAllocations(Long termId) {
        if (termId == null) {
            return List.of();
        }
        Map<Long, String> batchLabels = new HashMap<>();
        for (Batches b : batchesRepository.findBatchesForTerm(termId)) {
            batchLabels.put(b.getBchid(), formatBatchLabel(b));
        }

        List<AllocationRow> rows = new ArrayList<>();
        for (Object[] r : registrationCoursesRepository.findCommittedElectiveAllocationsByTerm(termId)) {
            Long batchId = r[0] == null ? null : ((Number) r[0]).longValue();
            Long semesterId = r[1] == null ? null : ((Number) r[1]).longValue();
            Long srgId = r[2] == null ? null : ((Number) r[2]).longValue();
            Long studentId = r[3] == null ? null : ((Number) r[3]).longValue();
            String studentInstId = r[4] == null ? "" : r[4].toString();
            String studentName = r[5] == null ? "" : r[5].toString();
            Long tcrId = r[6] == null ? null : ((Number) r[6]).longValue();
            Long ctpid = r[7] == null ? null : ((Number) r[7]).longValue();
            String courseCode = r[8] == null ? "" : r[8].toString();
            String courseName = r[9] == null ? "" : r[9].toString();
            String electiveType = r[10] == null ? "" : r[10].toString();
            Long slot = r[11] == null ? null : ((Number) r[11]).longValue();
            String marker = r[12] == null ? "" : r[12].toString();
            String phaseTag = MARKER_PHASE_1.equals(marker) ? "Phase 1" : "Phase 2";

            rows.add(new AllocationRow(
                    batchId,
                    batchLabels.getOrDefault(batchId, "Batch " + batchId),
                    semesterId, srgId, studentId, studentInstId, studentName,
                    tcrId, ctpid, courseCode, courseName, electiveType,
                    slot, 0, 0L, phaseTag));
        }
        return rows;
    }

    /**
     * Loads live seat utilization for all batches in the term (used for committed Excel exports).
     */
    @Transactional(readOnly = true)
    public List<SeatSummaryRow> getLiveSeatSummary(Long termId) {
        if (termId == null) {
            return List.of();
        }
        List<SeatSummaryRow> summaries = new ArrayList<>();
        for (Batches batch : batchesRepository.findBatchesForTerm(termId)) {
            String batchLabel = formatBatchLabel(batch);
            List<TermCourseAvailableFor> availabilities =
                    availabilityRepository.findElectiveAvailabilityForAllocation(termId, batch.getBchid());
            Map<Long, TermCourses> tcMap = termCoursesRepository.findAllById(
                    availabilities.stream().map(TermCourseAvailableFor::getTcatcrid).distinct().toList())
                    .stream().collect(Collectors.toMap(TermCourses::getTcrid, tc -> tc));

            for (TermCourseAvailableFor tca : availabilities) {
                TermCourses tc = tcMap.get(tca.getTcatcrid());
                if (tc == null) {
                    continue;
                }
                Courses c = tc.getCourse();
                String code = c != null && c.getCrscode() != null ? c.getCrscode().trim() : "TCR-" + tc.getTcrid();
                String name = c != null && c.getCrsname() != null ? c.getCrsname().trim() : "";
                long total = tca.getTca_seats() == null ? 0L : tca.getTca_seats();
                long booked = tca.getTca_booked() == null ? 0L : tca.getTca_booked();
                summaries.add(new SeatSummaryRow(
                        batch.getBchid(), batchLabel, tca.getTcaid(), tc.getTcrid(),
                        code, name, tca.getTcaelectivetype(), tc.getTcrslot(),
                        total, booked, 0L, Math.max(0L, total - booked)));
            }
        }
        return summaries;
    }

    /**
     * Safely rolls back a committed phase for one batch (soft-deletes rows and restores tca_booked).
     */
    @Transactional
    public int rollbackPhase(Long termId, Long batchId, boolean phaseOne, Long adminUserId) {
        if (adminUserId == null) {
            throw new IllegalStateException("Administrator session expired.");
        }
        if (phaseOne && registrationCoursesRepository
                .countPriorElectiveAllocationRows(batchId, termId, MARKER_PHASE_2) > 0) {
            throw new IllegalStateException("Rollback Phase 2 before rolling back Phase 1 for this batch.");
        }

        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:lockKey)")
                .setParameter("lockKey", COMMIT_ADVISORY_LOCK_KEY)
                .getSingleResult();

        String marker = phaseOne ? MARKER_PHASE_1 : MARKER_PHASE_2;
        List<StudentRegistrationCourses> rows = registrationCoursesRepository
                .findActiveAllocationRowsForRollback(batchId, termId, marker);
        if (rows.isEmpty()) {
            return 0;
        }

        List<TermCourseAvailableFor> lockedSeats =
                availabilityRepository.lockElectiveAvailabilityForAllocation(termId, batchId);
        Map<Long, TermCourseAvailableFor> seatByTcrId = new HashMap<>();
        for (TermCourseAvailableFor tca : lockedSeats) {
            seatByTcrId.put(tca.getTcatcrid(), tca);
        }

        Map<Long, Long> decrementPerTcr = new HashMap<>();
        LocalDateTime now = LocalDateTime.now();
        for (StudentRegistrationCourses src : rows) {
            src.setSrcrowstate(0L);
            src.setSrcstatus("DROPPED");
            src.setSrclastupdatedat(now);
            src.setSrclastupdatedby(adminUserId);
            decrementPerTcr.merge(src.getSrctcrid(), 1L, Long::sum);
        }

        List<TermCourseAvailableFor> seatsToUpdate = new ArrayList<>();
        for (Map.Entry<Long, Long> dec : decrementPerTcr.entrySet()) {
            TermCourseAvailableFor tca = seatByTcrId.get(dec.getKey());
            if (tca != null) {
                long booked = tca.getTca_booked() == null ? 0L : tca.getTca_booked();
                tca.setTca_booked(Math.max(0L, booked - dec.getValue()));
                tca.setTcalastupdatedat(now);
                tca.setTcalastupdatedby(adminUserId);
                seatsToUpdate.add(tca);
            }
        }

        registrationCoursesRepository.saveAll(rows);
        availabilityRepository.saveAll(seatsToUpdate);
        entityManager.flush();
        return rows.size();
    }

    // ---- Internal Helpers ----

    private LoadedBatch loadBatchData(Long termId, Batches batch, String batchLabel, List<String> warnings) {
        Long batchId = batch.getBchid();
        Long semesterId = semestersRepository.findActiveSemByBchAndTrm(batchId, termId);
        if (semesterId == null) {
            throw new IllegalStateException("No active semester found for " + batchLabel + " in this term.");
        }

        Map<String, Long> fallbackCtpidByCode = loadFallbackCtpidMap(batch);

        List<TermCourseAvailableFor> availabilities =
                availabilityRepository.findElectiveAvailabilityForAllocation(termId, batchId);
        Map<Long, TermCourses> termCourseById = termCoursesRepository.findAllById(
                availabilities.stream().map(TermCourseAvailableFor::getTcatcrid).distinct().toList())
                .stream().collect(Collectors.toMap(TermCourses::getTcrid, tc -> tc));

        List<CourseOffering> courses = new ArrayList<>();
        Map<Long, CourseOffering> offeringByTcrId = new HashMap<>();
        Set<Long> openSlots = new HashSet<>();

        for (TermCourseAvailableFor tca : availabilities) {
            TermCourses tc = termCourseById.get(tca.getTcatcrid());
            if (tc == null || tc.getTcrslot() == null || tca.getTcaelectivetype() == null) {
                continue;
            }
            Courses course = tc.getCourse();
            String code = course != null && course.getCrscode() != null
                    ? course.getCrscode().trim() : "TCR-" + tc.getTcrid();
            String name = course != null
                    ? (course.getCrsname() != null ? course.getCrsname().trim() : Objects.toString(course.getCrstitle(), ""))
                    : "";
            String normalizedType = tca.getTcaelectivetype().trim().toUpperCase(Locale.ROOT);
            Long resolvedCtpid = tca.getCtpid() != null
                    ? tca.getCtpid()
                    : fallbackCtpidByCode.get(normalizedType);

            long seats = tca.getTca_seats() == null ? 0L : tca.getTca_seats();
            long booked = tca.getTca_booked() == null ? 0L : tca.getTca_booked();

            CourseOffering offering = new CourseOffering(
                    tca.getTcaid(), tc.getTcrid(), resolvedCtpid,
                    code, name, normalizedType, tc.getTcrslot(), seats, booked);
            courses.add(offering);
            offeringByTcrId.put(tc.getTcrid(), offering);
            openSlots.add(tc.getTcrslot());
        }

        if (courses.isEmpty()) {
            throw new IllegalStateException("No open elective courses with slots found for " + batchLabel + ".");
        }

        Map<String, Integer> institutionalRequirements = loadInstitutionalRequirements(batchId, termId);

        Map<Long, StudentRegistrations> regByStudentId = new LinkedHashMap<>();
        for (StudentRegistrations reg : registrationsRepository.findBySemesterOrderByStudentInstId(semesterId)) {
            if (isActiveRegistration(reg) && Objects.equals(reg.getStudent().getStdbchid(), batchId)) {
                regByStudentId.putIfAbsent(reg.getStudent().getStdid(), reg);
            }
        }

        Map<Long, Map<String, Integer>> reqsByStudent = new HashMap<>();
        for (StudentCourseRequirements req : requirementsRepository.findByBatchId(batchId)) {
            if (!regByStudentId.containsKey(req.getSid()) || req.getElectType() == null || req.getCount() == null) {
                continue;
            }
            int count = req.getCount().intValue();
            if (count > 0) {
                reqsByStudent.computeIfAbsent(req.getSid(), ignored -> new LinkedHashMap<>())
                        .put(req.getElectType().trim().toUpperCase(Locale.ROOT), count);
            }
        }

        Map<Long, List<SlotPreferences>> slotsByStudent = new HashMap<>();
        for (SlotPreferences sp : slotPreferencesRepository.findByBatchId(batchId)) {
            if (regByStudentId.containsKey(sp.getSid())) {
                slotsByStudent.computeIfAbsent(sp.getSid(), ignored -> new ArrayList<>()).add(sp);
            }
        }

        Map<Long, List<CoursePreferences>> prefsByStudent = new HashMap<>();
        for (CoursePreferences cp : coursePreferencesRepository.findByBatchIdAndTermId(batchId, termId)) {
            if (regByStudentId.containsKey(cp.getSid())) {
                prefsByStudent.computeIfAbsent(cp.getSid(), ignored -> new ArrayList<>()).add(cp);
            }
        }

        Map<Long, List<ExistingElective>> existingByStudent = new HashMap<>();
        for (Object[] row : registrationCoursesRepository.findExistingElectiveAllocations(batchId, termId, semesterId)) {
            if (row[0] == null) {
                continue;
            }
            Long sid = ((Number) row[0]).longValue();
            Long tcrId = row[2] == null ? null : ((Number) row[2]).longValue();
            String eType = row[3] == null ? null : row[3].toString().trim().toUpperCase(Locale.ROOT);
            Long slot = row[4] == null ? null : ((Number) row[4]).longValue();
            existingByStudent.computeIfAbsent(sid, ignored -> new ArrayList<>())
                    .add(new ExistingElective(tcrId, eType, slot));
        }

        List<StudentProfile> profiles = new ArrayList<>();
        int skipped = 0;

        for (Map.Entry<Long, StudentRegistrations> entry : regByStudentId.entrySet()) {
            Long sid = entry.getKey();
            StudentRegistrations reg = entry.getValue();
            Students st = reg.getStudent();

            Map<String, Integer> reqs = reqsByStudent.getOrDefault(sid, Map.of());
            List<SlotPreferences> rawSlots = slotsByStudent.getOrDefault(sid, List.of());
            List<CoursePreferences> rawPrefs = prefsByStudent.getOrDefault(sid, List.of());

            if (reqs.isEmpty() && rawSlots.isEmpty() && rawPrefs.isEmpty()) {
                continue;
            }

            List<SlotPref> validSlots = rawSlots.stream()
                    .filter(sp -> sp.getSlot() != null && sp.getPrefIndex() != null
                            && sp.getPrefIndex() > 0 && openSlots.contains(sp.getSlot()))
                    .sorted(Comparator.comparingLong(SlotPreferences::getPrefIndex)
                            .thenComparingLong(SlotPreferences::getSlot))
                    .map(sp -> new SlotPref(sp.getSlot(), sp.getPrefIndex()))
                    .toList();

            Map<Long, List<CoursePref>> validCoursePrefs = new LinkedHashMap<>();
            for (CoursePreferences cp : rawPrefs) {
                if (cp.getSlot() == null || cp.getPrefIndex() == null || cp.getPrefIndex() <= 0) {
                    continue;
                }
                CourseOffering offering = offeringByTcrId.get(cp.getTcrid());
                if (offering != null && Objects.equals(offering.slot(), cp.getSlot())) {
                    validCoursePrefs.computeIfAbsent(cp.getSlot(), ignored -> new ArrayList<>())
                            .add(new CoursePref(cp.getSlot(), cp.getPrefIndex(), cp.getTcrid()));
                }
            }
            validCoursePrefs.values().forEach(list -> list.sort(
                    Comparator.comparingLong(CoursePref::prefIndex).thenComparingLong(CoursePref::tcrId)));

            if (reqs.isEmpty() || validSlots.isEmpty() || validCoursePrefs.isEmpty()) {
                skipped++;
                warnings.add(batchLabel + " - Skipped " + st.getStdinstid()
                        + ": incomplete or mismatched preferences for the selected term.");
                continue;
            }

            profiles.add(new StudentProfile(
                    sid,
                    reg.getSrgid(),
                    st.getStdinstid(),
                    buildStudentName(st),
                    reqs,
                    validSlots,
                    validCoursePrefs,
                    existingByStudent.getOrDefault(sid, List.of())));
        }

        if (profiles.isEmpty()) {
            throw new IllegalStateException("No registered students with valid elective preferences found for " + batchLabel + ".");
        }

        return new LoadedBatch(
                new BatchData(batchId, batchLabel, semesterId, institutionalRequirements, profiles, courses),
                skipped);
    }

    private Map<String, Integer> loadInstitutionalRequirements(Long batchId, Long termId) {
        Map<String, Integer> instReqs = new LinkedHashMap<>();
        for (Object[] row : schemeCoursesRepository.findElectiveRequirementCounts(batchId, termId)) {
            if (row[0] != null && row[1] != null) {
                instReqs.put(
                        row[0].toString().trim().toUpperCase(Locale.ROOT),
                        ((Number) row[1]).intValue());
            }
        }
        return instReqs;
    }

    private Map<String, Long> loadFallbackCtpidMap(Batches batch) {
        Map<String, Long> map = new HashMap<>();
        if (batch.getSchemeId() == null) {
            return map;
        }
        List<Long> splids = (batch.getSplid() == null || batch.getSplid() <= 0)
                ? List.of(0L)
                : Arrays.asList(0L, batch.getSplid());
        for (CourseTypes ct : courseTypesRepository.findBySchemeIdAndSplidIn(batch.getSchemeId(), splids)) {
            if (ct.getCtpcode() != null && ct.getCtpid() != null) {
                map.putIfAbsent(ct.getCtpcode().trim().toUpperCase(Locale.ROOT), ct.getCtpid());
            }
        }
        return map;
    }

    private boolean isActiveRegistration(StudentRegistrations reg) {
        return reg != null
                && (reg.getSrgrowstate() == null || reg.getSrgrowstate() > 0)
                && reg.getStudent() != null
                && reg.getStudent().getStdrowstate() != null
                && reg.getStudent().getStdrowstate() > 0;
    }

    private long remainingSeats(TermCourseAvailableFor tca) {
        long seats = tca.getTca_seats() == null ? 0L : tca.getTca_seats();
        long booked = tca.getTca_booked() == null ? 0L : tca.getTca_booked();
        return Math.max(0L, seats - booked);
    }

    private String formatTermLabel(Terms term) {
        String year = term.getAcademicYear() != null ? term.getAcademicYear().getAyrname() : "";
        return year.isBlank() ? term.getTrmname() : term.getTrmname() + " (" + year + ")";
    }

    private String formatBatchLabel(Batches batch) {
        String program = batch.getSchemeDetails() != null && batch.getSchemeDetails().getSplname() != null
                ? batch.getSchemeDetails().getSplname()
                : (batch.getPrograms() != null ? batch.getPrograms().getPrgname() : "");
        String name = batch.getBchname() != null ? batch.getBchname() : ("Batch " + batch.getBchid());
        return program.isBlank() ? name : program + " - " + name;
    }

    private String buildStudentName(Students st) {
        return String.join(" ",
                st.getStdfirstname() == null ? "" : st.getStdfirstname().trim(),
                st.getStdmiddlename() == null ? "" : st.getStdmiddlename().trim(),
                st.getStdlastname() == null ? "" : st.getStdlastname().trim())
                .replaceAll("\\s+", " ")
                .trim();
    }

    private record LoadedBatch(BatchData batchData, int skippedStudents) {
    }
}