package com.ecampus.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.stereotype.Service;

import com.ecampus.model.Batches;
import com.ecampus.model.CoursePreferences;
import com.ecampus.model.Semesters;
import com.ecampus.model.SlotPreferences;
import com.ecampus.model.StudentCourseRequirements;
import com.ecampus.model.StudentRegistrationCourses;
import com.ecampus.model.StudentRegistrations;
import com.ecampus.model.Students;
import com.ecampus.model.TermCourseAvailableFor;
import com.ecampus.model.TermCourses;
import com.ecampus.repository.BatchesRepository;
import com.ecampus.repository.CoursePreferencesRepository;
import com.ecampus.repository.SchemeCoursesRepository;
import com.ecampus.repository.SemestersRepository;
import com.ecampus.repository.SlotPreferencesRepository;
import com.ecampus.repository.StudentCourseRequirementsRepository;
import com.ecampus.repository.StudentRegistrationCoursesRepository;
import com.ecampus.repository.StudentRegistrationsRepository;
import com.ecampus.repository.TermCourseAvailableForRepository;
import com.ecampus.repository.TermCoursesRepository;
import com.ecampus.service.ElectiveAllocationAlgorithm.Allocation;
import com.ecampus.service.ElectiveAllocationAlgorithm.AllocationRequest;
import com.ecampus.service.ElectiveAllocationAlgorithm.AllocationResult;
import com.ecampus.service.ElectiveAllocationAlgorithm.BatchInput;
import com.ecampus.service.ElectiveAllocationAlgorithm.BatchResult;
import com.ecampus.service.ElectiveAllocationAlgorithm.CourseInput;
import com.ecampus.service.ElectiveAllocationAlgorithm.CoursePreference;
import com.ecampus.service.ElectiveAllocationAlgorithm.ExistingAllocation;
import com.ecampus.service.ElectiveAllocationAlgorithm.SlotPreference;
import com.ecampus.service.ElectiveAllocationAlgorithm.StudentInput;

@Service
public class ElectiveAllocationRunService {

    private static final ConcurrentHashMap<Long, ReentrantLock> BATCH_LOCKS = new ConcurrentHashMap<>();
    private static final Duration PENDING_RUN_RETENTION = Duration.ofHours(24);
    private final ConcurrentHashMap<String, PendingAllocation> pendingRuns = new ConcurrentHashMap<>();

    private final BatchesRepository batchesRepository;
    private final SemestersRepository semestersRepository;
    private final StudentRegistrationsRepository registrationsRepository;
    private final StudentRegistrationCoursesRepository registrationCoursesRepository;
    private final StudentCourseRequirementsRepository requirementsRepository;
    private final SlotPreferencesRepository slotPreferencesRepository;
    private final CoursePreferencesRepository coursePreferencesRepository;
    private final SchemeCoursesRepository schemeCoursesRepository;
    private final TermCourseAvailableForRepository availabilityRepository;
    private final TermCoursesRepository termCoursesRepository;
    private final ElectiveAllocationAlgorithm algorithm;
    private final ElectiveAllocationAuditWorkbookService auditService;
    private final ElectiveAllocationPersistenceService persistenceService;

    public ElectiveAllocationRunService(BatchesRepository batchesRepository,
            SemestersRepository semestersRepository,
            StudentRegistrationsRepository registrationsRepository,
            StudentRegistrationCoursesRepository registrationCoursesRepository,
            StudentCourseRequirementsRepository requirementsRepository,
            SlotPreferencesRepository slotPreferencesRepository,
            CoursePreferencesRepository coursePreferencesRepository,
            SchemeCoursesRepository schemeCoursesRepository,
            TermCourseAvailableForRepository availabilityRepository,
            TermCoursesRepository termCoursesRepository,
            ElectiveAllocationAlgorithm algorithm,
            ElectiveAllocationAuditWorkbookService auditService,
            ElectiveAllocationPersistenceService persistenceService) {
        this.batchesRepository = batchesRepository;
        this.semestersRepository = semestersRepository;
        this.registrationsRepository = registrationsRepository;
        this.registrationCoursesRepository = registrationCoursesRepository;
        this.requirementsRepository = requirementsRepository;
        this.slotPreferencesRepository = slotPreferencesRepository;
        this.coursePreferencesRepository = coursePreferencesRepository;
        this.schemeCoursesRepository = schemeCoursesRepository;
        this.availabilityRepository = availabilityRepository;
        this.termCoursesRepository = termCoursesRepository;
        this.algorithm = algorithm;
        this.auditService = auditService;
        this.persistenceService = persistenceService;
    }

    public List<BatchSummary> getBatchSummaries(Long termId) {
        if (termId == null) return List.of();
        List<BatchSummary> summaries = new ArrayList<>();
        for (Batches batch : batchesRepository.findBatchesForTerm(termId)) {
            Long semesterId = semestersRepository.findActiveSemByBchAndTrm(batch.getBchid(), termId);
            if (semesterId == null) continue;
            List<StudentRegistrations> registrations = registrationsRepository.findBySemesterOrderByStudentInstId(semesterId);
            Set<Long> withRequirements = requirementsRepository.findByBatchId(batch.getBchid()).stream()
                    .map(StudentCourseRequirements::getSid).collect(java.util.stream.Collectors.toSet());
            Set<Long> withSlotPreferences = slotPreferencesRepository.findByBatchId(batch.getBchid()).stream()
                    .map(SlotPreferences::getSid).collect(java.util.stream.Collectors.toSet());
            Set<Long> withCoursePreferences = coursePreferencesRepository.findByBatchId(batch.getBchid()).stream()
                    .map(CoursePreferences::getSid).collect(java.util.stream.Collectors.toSet());
            int submitted = 0;
            for (StudentRegistrations registration : registrations) {
                Students student = registration.getStudent();
                if (student == null || student.getStdrowstate() == null || student.getStdrowstate() <= 0) continue;
                if (withRequirements.contains(student.getStdid()) && withSlotPreferences.contains(student.getStdid())
                        && withCoursePreferences.contains(student.getStdid())) submitted++;
            }
            List<TermCourseAvailableFor> availability = availabilityRepository
                    .findElectiveAvailabilityForAllocation(termId, batch.getBchid());
            long availableCourses = availability.stream().filter(this::hasOpenSeats).count();
            long availableSeats = availability.stream().mapToLong(this::openSeats).sum();
            summaries.add(new BatchSummary(batch.getBchid(), batchName(batch), submitted,
                    Math.toIntExact(availableCourses), availableSeats));
        }
        return List.copyOf(summaries);
    }

    public AllocationRunResult previewAllocation(Long termId, List<Long> selectedBatchIds,
                                                  boolean phaseOne, Long shuffleSeed, Long adminUserId) {
        if (termId == null || termId <= 0) throw new IllegalArgumentException("Select a valid term.");
        if (adminUserId == null) throw new IllegalArgumentException("Administrator identity is required.");
        List<Long> batchIds = selectedBatchIds == null ? List.of() : selectedBatchIds.stream()
                .filter(id -> id != null).distinct().sorted().toList();
        if (batchIds.isEmpty()) throw new IllegalArgumentException("Select at least one batch.");

        List<ReentrantLock> locks = acquireBatchLocks(batchIds);
        String runId = UUID.randomUUID().toString();
        long effectiveSeed = shuffleSeed == null ? new java.security.SecureRandom().nextLong() : shuffleSeed;
        ElectiveAllocationAuditWorkbookService.RunWorkbook workbook = null;
        AllocationResult result = null;
        try {
            List<Batches> termBatches = batchesRepository.findBatchesForTerm(termId);
            Map<Long, Batches> byId = new HashMap<>();
            termBatches.forEach(batch -> byId.put(batch.getBchid(), batch));
            if (!byId.keySet().containsAll(batchIds)) {
                throw new IllegalArgumentException("One or more selected batches are not active in the selected term.");
            }

            List<BatchInput> inputs = new ArrayList<>();
            for (Long batchId : batchIds) inputs.add(loadBatch(termId, byId.get(batchId)));
            workbook = auditService.start(runId, termId, phaseOne, effectiveSeed);
            result = algorithm.allocate(new AllocationRequest(runId, termId, phaseOne, effectiveSeed, inputs), workbook::append);
            validateResult(result, inputs);
            Path auditPath = workbook.finalizeSimulation(result);
            cleanupExpiredPendingRuns();
            List<BatchRunResult> batchResults = result.batches().stream().map(batch -> new BatchRunResult(
                    batch.batchId(), batchName(byId.get(batch.batchId())), batch.students().size(),
                    batch.courses().size(), batch.allocations().size(), 0, 0, null)).toList();
            List<AllocationPreview> allocationPreviews = result.allocations().stream().map(allocation ->
                    new AllocationPreview(allocation.batchId(), batchName(byId.get(allocation.batchId())),
                            allocation.studentId(), allocation.semesterId(), allocation.courseOfferingId(),
                            allocation.electiveCategory(), allocation.slot(), allocation.iteration(),
                            allocation.preferenceIndex())).toList();
            AllocationRunResult preview = new AllocationRunResult(runId, termId,
                    phaseOne ? "PHASE_1" : "PHASE_2", effectiveSeed, result.iterations(),
                    result.allocations().size(), 0, auditPath.getFileName().toString(), batchResults,
                    allocationPreviews, false);
            pendingRuns.put(runId, new PendingAllocation(result, adminUserId, preview, Instant.now()));
            return preview;
        } catch (RuntimeException | IOException failure) {
            if (workbook != null) {
                try { workbook.markRunFailed(safeMessage(failure)); }
                catch (IOException auditFailure) { failure.addSuppressed(auditFailure); }
            }
            if (failure instanceof AllocationRunException runException) throw runException;
            throw new AllocationRunException(safeMessage(failure), runId,
                    workbook == null ? null : workbook.path(), failure);
        } finally {
            if (workbook != null) {
                try { workbook.close(); } catch (IOException ignored) { }
            }
            for (int i = locks.size() - 1; i >= 0; i--) locks.get(i).unlock();
        }
    }

    public AllocationRunResult getPendingRun(String runId, Long adminUserId) {
        cleanupExpiredPendingRuns();
        PendingAllocation pending = pendingRuns.get(runId);
        if (pending == null || !java.util.Objects.equals(pending.adminUserId, adminUserId)) return null;
        return pending.preview;
    }

    public AllocationRunResult commitAllocation(String runId, Long adminUserId) {
        PendingAllocation pending = pendingRuns.get(runId);
        if (pending == null || !java.util.Objects.equals(pending.adminUserId, adminUserId)) {
            throw new IllegalArgumentException("This allocation preview is no longer available. Run the algorithm again.");
        }
        if (!pending.commitLock.tryLock()) {
            throw new IllegalStateException("This allocation preview is already being committed.");
        }
        try {
            if (pendingRuns.get(runId) != pending) {
                throw new IllegalArgumentException("This allocation preview has already been committed.");
            }
            ElectiveAllocationPersistenceService.PersistedAllocation persisted = persistenceService.persist(
                    pending.result.allocations(), adminUserId, pending.result.phaseOne());
            pendingRuns.remove(runId, pending);
            try {
                auditService.updatePersistenceResult(runId, pending.result, true, null);
            } catch (IOException auditFailure) {
                throw new AllocationRunException("Database commit succeeded, but the Excel workbook status could not be updated. "
                        + "Run ID: " + runId, runId, null, auditFailure);
            }
            List<BatchRunResult> rows = pending.preview.batchResults().stream().map(row -> new BatchRunResult(
                    row.batchId(), row.batchName(), row.consideredStudents(), row.availableCourses(),
                    row.algorithmAllocations(), row.algorithmAllocations(), 0, null)).toList();
            return new AllocationRunResult(runId, pending.preview.termId(), pending.preview.phase(),
                    pending.preview.shuffleSeed(), pending.preview.iterations(), pending.preview.totalAllocated(),
                    persisted.registrationsCreated(), pending.preview.auditFile(), rows,
                    pending.preview.allocations(), true);
        } catch (RuntimeException persistenceFailure) {
            if (!(persistenceFailure instanceof AllocationRunException)) {
                try { auditService.updatePersistenceResult(runId, pending.result, false, safeMessage(persistenceFailure)); }
                catch (IOException auditFailure) { persistenceFailure.addSuppressed(auditFailure); }
            }
            throw persistenceFailure;
        } finally {
            pending.commitLock.unlock();
        }
    }

    private void cleanupExpiredPendingRuns() {
        Instant expiration = Instant.now().minus(PENDING_RUN_RETENTION);
        pendingRuns.entrySet().removeIf(entry -> entry.getValue().createdAt.isBefore(expiration)
                && !entry.getValue().commitLock.isLocked());
    }

    private static final class PendingAllocation {
        private final AllocationResult result;
        private final Long adminUserId;
        private final AllocationRunResult preview;
        private final Instant createdAt;
        private final ReentrantLock commitLock = new ReentrantLock();

        private PendingAllocation(AllocationResult result, Long adminUserId,
                                  AllocationRunResult preview, Instant createdAt) {
            this.result = result;
            this.adminUserId = adminUserId;
            this.preview = preview;
            this.createdAt = createdAt;
        }
    }

    private BatchInput loadBatch(Long termId, Batches batch) {
        Long batchId = batch.getBchid();
        Long programId = batch.getPrograms() == null ? batch.getBchprgid() : batch.getPrograms().getPrgid();
        Long semesterId = semestersRepository.findActiveSemByBchAndTrm(batchId, termId);
        if (programId == null || semesterId == null) throw new IllegalArgumentException(
                "Could not resolve the active programme and semester for batch " + batchName(batch) + ".");

        Map<Long, TermCourseAvailableFor> tcaByOffering = new LinkedHashMap<>();
        for (TermCourseAvailableFor availability : availabilityRepository
                .findElectiveAvailabilityForAllocation(termId, batchId)) {
            if (tcaByOffering.put(availability.getTcatcrid(), availability) != null) {
                throw new IllegalArgumentException("Multiple active seat rows exist for offering "
                        + availability.getTcatcrid() + " in batch " + batchName(batch) + ".");
            }
        }
        Map<Long, TermCourses> offeringById = new HashMap<>();
        termCoursesRepository.findAllById(tcaByOffering.keySet()).forEach(tc -> offeringById.put(tc.getTcrid(), tc));
        List<CourseInput> courses = new ArrayList<>();
        Set<Long> activeSlots = new HashSet<>();
        for (Map.Entry<Long, TermCourseAvailableFor> entry : tcaByOffering.entrySet()) {
            TermCourses offering = offeringById.get(entry.getKey());
            TermCourseAvailableFor availability = entry.getValue();
            if (offering == null || !java.util.Objects.equals(offering.getTcrtrmid(), termId)
                    || offering.getTcrrowstate() == null || offering.getTcrrowstate() <= 0
                    || offering.getTcrslot() == null || availability.getTcaelectivetype() == null
                    || availability.getTca_seats() == null || availability.getTca_booked() == null) {
                throw new IllegalArgumentException("An active elective offering has incomplete scope or seat data in batch "
                        + batchName(batch) + ".");
            }
            long booked = availability.getTca_booked();
            long seats = availability.getTca_seats();
            if (booked < 0 || seats < booked) throw new IllegalArgumentException(
                    "Invalid seat totals for offering " + offering.getTcrid() + ".");
            activeSlots.add(offering.getTcrslot());
            courses.add(new CourseInput(offering.getTcrid(), termId, batchId, programId, semesterId,
                    category(availability.getTcaelectivetype()), offering.getTcrslot(), seats, booked));
        }

        Map<String, Integer> instituteRequirements = new LinkedHashMap<>();
        for (Object[] row : schemeCoursesRepository.findElectiveRequirementCounts(batchId, termId)) {
            if (row.length < 2 || row[0] == null || row[1] == null) continue;
            String category = category(String.valueOf(row[0]));
            int count = ((Number) row[1]).intValue();
            if (instituteRequirements.put(category, count) != null) throw new IllegalArgumentException(
                    "Duplicate institutional requirement rows for " + category + " in batch " + batchName(batch) + ".");
        }

        List<StudentRegistrations> registrations = registrationsRepository.findBySemesterOrderByStudentInstId(semesterId);
        Map<Long, StudentRegistrations> registrationByStudent = new LinkedHashMap<>();
        for (StudentRegistrations registration : registrations) {
            Students student = registration.getStudent();
            if (student == null || student.getStdrowstate() == null || student.getStdrowstate() <= 0
                    || !java.util.Objects.equals(student.getStdbchid(), batchId)) continue;
            registrationByStudent.putIfAbsent(student.getStdid(), registration);
        }
        List<Long> studentIds = List.copyOf(registrationByStudent.keySet());
        Map<Long, Map<String, Integer>> requirementsByStudent = new HashMap<>();
        if (!studentIds.isEmpty()) {
            for (StudentCourseRequirements requirement : requirementsRepository.findByBatchId(batchId)) {
                if (!registrationByStudent.containsKey(requirement.getSid())) continue;
                if (requirement.getElectType() == null || requirement.getCount() == null
                        || requirement.getCount() < 0 || requirement.getCount() > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Invalid student elective requirement for student "
                            + requirement.getSid() + ".");
                }
                String category = category(requirement.getElectType());
                Integer old = requirementsByStudent.computeIfAbsent(requirement.getSid(), ignored -> new LinkedHashMap<>())
                        .putIfAbsent(category, Math.toIntExact(requirement.getCount()));
                if (old != null) throw new IllegalArgumentException("Duplicate student requirement category " + category
                        + " for student " + requirement.getSid() + ".");
            }
        }

        Map<Long, List<SlotPreferences>> slotsByStudent = new HashMap<>();
        Map<Long, Map<Long, List<CoursePreferences>>> preferencesByStudent = new HashMap<>();
        for (SlotPreferences preference : slotPreferencesRepository.findByBatchId(batchId)) {
            if (registrationByStudent.containsKey(preference.getSid()))
                slotsByStudent.computeIfAbsent(preference.getSid(), ignored -> new ArrayList<>()).add(preference);
        }
        for (CoursePreferences preference : coursePreferencesRepository.findByBatchId(batchId)) {
            if (registrationByStudent.containsKey(preference.getSid()))
                preferencesByStudent.computeIfAbsent(preference.getSid(), ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(preference.getSlot(), ignored -> new ArrayList<>()).add(preference);
        }

        Map<Long, List<ExistingAllocation>> existingByStudent = new HashMap<>();
        for (Object[] row : registrationCoursesRepository.findExistingElectiveAllocations(batchId, termId, semesterId)) {
            if (row.length < 5 || row[0] == null || !registrationByStudent.containsKey(((Number) row[0]).longValue())) continue;
            Long studentId = ((Number) row[0]).longValue();
            Long offeringId = row[2] == null ? null : ((Number) row[2]).longValue();
            String electiveCategory = row[3] == null ? null : category(String.valueOf(row[3]));
            Long slot = row[4] == null ? null : ((Number) row[4]).longValue();
            existingByStudent.computeIfAbsent(studentId, ignored -> new ArrayList<>())
                    .add(new ExistingAllocation(offeringId, electiveCategory, slot));
        }

        Map<Long, CourseInput> courseInputsById = new HashMap<>();
        courses.forEach(course -> courseInputsById.put(course.courseOfferingId(), course));
        List<StudentInput> students = new ArrayList<>();
        for (Map.Entry<Long, StudentRegistrations> entry : registrationByStudent.entrySet()) {
            Long studentId = entry.getKey();
            Map<String, Integer> requirements = requirementsByStudent.getOrDefault(studentId, Map.of());
            List<SlotPreferences> rawSlots = slotsByStudent.getOrDefault(studentId, List.of());
            Map<Long, List<CoursePreferences>> rawCoursePrefs = preferencesByStudent.getOrDefault(studentId, Map.of());
            boolean anySubmission = !requirements.isEmpty() || !rawSlots.isEmpty() || !rawCoursePrefs.isEmpty();
            if (!anySubmission) continue;
            if (requirements.isEmpty() || rawSlots.isEmpty() || rawCoursePrefs.isEmpty()) {
                throw new IllegalArgumentException("Student " + studentId + " has an incomplete elective submission. "
                        + "Requirements, slot preferences, and course preferences are all required.");
            }
            Set<Long> preferredSlots = new HashSet<>();
            List<SlotPreference> slotPrefs = new ArrayList<>();
            for (SlotPreferences raw : rawSlots) {
                if (raw.getSlot() == null || raw.getPrefIndex() == null || raw.getPrefIndex() <= 0
                        || !preferredSlots.add(raw.getSlot()) || !activeSlots.contains(raw.getSlot())) {
                    throw new IllegalArgumentException("Invalid or unavailable slot preference for student " + studentId + ".");
                }
                slotPrefs.add(new SlotPreference(raw.getSlot(), raw.getPrefIndex()));
            }
            Map<Long, List<CoursePreference>> coursePrefs = new LinkedHashMap<>();
            for (Map.Entry<Long, List<CoursePreferences>> slotEntry : rawCoursePrefs.entrySet()) {
                Long slot = slotEntry.getKey();
                if (slot == null || !preferredSlots.contains(slot)) throw new IllegalArgumentException(
                        "Course preference uses an unselected slot for student " + studentId + ".");
                for (CoursePreferences raw : slotEntry.getValue()) {
                    CourseInput course = courseInputsById.get(raw.getTcrid());
                    if (raw.getPrefIndex() == null || raw.getPrefIndex() <= 0 || course == null
                            || !java.util.Objects.equals(course.slot(), slot)) {
                        throw new IllegalArgumentException("A saved course preference is not an open elective for this term, "
                                + "batch, and slot (student " + studentId + "). Re-submit preferences for the current term.");
                    }
                    coursePrefs.computeIfAbsent(slot, ignored -> new ArrayList<>()).add(
                            new CoursePreference(slot, raw.getPrefIndex(), raw.getTcrid()));
                }
            }
            for (Long slot : preferredSlots) {
                if (coursePrefs.getOrDefault(slot, List.of()).isEmpty()) throw new IllegalArgumentException(
                        "Student " + studentId + " has no course preferences for slot " + slot + ".");
            }
            Students student = entry.getValue().getStudent();
            students.add(new StudentInput(studentId, programId, batchId, semesterId, requirements, slotPrefs,
                    coursePrefs, existingByStudent.getOrDefault(studentId, List.of())));
        }
        if (students.isEmpty()) throw new IllegalArgumentException("No students with complete elective preferences were found in batch "
                + batchName(batch) + ".");
        if (courses.isEmpty()) throw new IllegalArgumentException("No active elective course offerings are open in batch "
                + batchName(batch) + ".");
        return new BatchInput(batchId, programId, termId, semesterId, instituteRequirements, students, courses);
    }

    private static String category(String value) { return value == null ? null : value.trim().toUpperCase(java.util.Locale.ROOT); }

    private boolean hasOpenSeats(TermCourseAvailableFor availability) { return openSeats(availability) > 0; }
    private long openSeats(TermCourseAvailableFor availability) {
        long seats = availability.getTca_seats() == null ? 0 : availability.getTca_seats();
        long booked = availability.getTca_booked() == null ? 0 : availability.getTca_booked();
        return Math.max(0, seats - booked);
    }

    private static String batchName(Batches batch) {
        if (batch == null) return "Batch";
        return batch.getBchname() == null ? "Batch " + batch.getBchid() : batch.getBchname();
    }

    private static String safeMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && (cause.getMessage() == null || cause.getMessage().isBlank())) cause = cause.getCause();
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }

    private static List<ReentrantLock> acquireBatchLocks(Collection<Long> batchIds) {
        List<ReentrantLock> acquired = new ArrayList<>();
        for (Long id : batchIds.stream().distinct().sorted().toList()) {
            ReentrantLock lock = BATCH_LOCKS.computeIfAbsent(id, ignored -> new ReentrantLock());
            if (!lock.tryLock()) {
                for (int i = acquired.size() - 1; i >= 0; i--) acquired.get(i).unlock();
                throw new IllegalStateException("An elective allocation is already running for one of the selected batches.");
            }
            acquired.add(lock);
        }
        return acquired;
    }

    private static void validateResult(AllocationResult result, List<BatchInput> inputs) {
        if (result.iterations() != ElectiveAllocationAlgorithm.ITERATION_LIMIT
                || result.batches().size() != inputs.size()) throw new IllegalStateException("Algorithm result failed validation.");
        Map<Long, BatchInput> batchById = new HashMap<>();
        inputs.forEach(batch -> batchById.put(batch.batchId(), batch));
        Map<Long, Set<Long>> assignedSlots = new HashMap<>();
        Map<String, Long> assignedCourses = new HashMap<>();
        for (Allocation allocation : result.allocations()) {
            BatchInput batch = batchById.get(allocation.batchId());
            if (batch == null || !java.util.Objects.equals(batch.semesterId(), allocation.semesterId()))
                throw new IllegalStateException("Algorithm produced an allocation outside the selected scope.");
            StudentInput student = batch.students().stream().filter(s -> s.studentId().equals(allocation.studentId())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Algorithm allocated an unknown student."));
            CourseInput course = batch.courses().stream().filter(c -> c.courseOfferingId().equals(allocation.courseOfferingId())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Algorithm allocated an unavailable course."));
            if (!java.util.Objects.equals(course.slot(), allocation.slot())
                    || !java.util.Objects.equals(course.electiveCategory(), allocation.electiveCategory()))
                throw new IllegalStateException("Algorithm result does not match course offering metadata.");
            if (!assignedSlots.computeIfAbsent(student.studentId(), ignored -> new HashSet<>()).add(allocation.slot())
                    || assignedSlots.get(student.studentId()).stream().filter(slot -> slot.equals(allocation.slot())).count() != 1)
                throw new IllegalStateException("Algorithm allocated multiple courses in one student slot.");
            String pair = student.studentId() + ":" + allocation.courseOfferingId();
            if (assignedCourses.putIfAbsent(pair, allocation.batchId()) != null)
                throw new IllegalStateException("Algorithm duplicated a student-course registration.");
        }
    }

    public record BatchSummary(Long batchId, String batchName, int submittedStudents,
                               int availableCourses, long availableSeats) { }

    public record BatchRunResult(Long batchId, String batchName, int consideredStudents, int availableCourses,
                                 int algorithmAllocations, int allocatedCount, int skippedCount, String message) { }

    public record AllocationPreview(Long batchId, String batchName, Long studentId, Long semesterId,
                                    Long courseOfferingId, String electiveCategory, Long slot,
                                    int iteration, long preferenceIndex) { }

    public record AllocationRunResult(String runId, Long termId, String phase, long shuffleSeed, int iterations,
                                      int totalAllocated, int totalSaved, String auditFile,
                                      List<BatchRunResult> batchResults, List<AllocationPreview> allocations,
                                      boolean committed) {
        public AllocationRunResult {
            batchResults = List.copyOf(batchResults);
            allocations = List.copyOf(allocations);
        }
        public int totalSkipped() { return Math.max(0, totalAllocated - totalSaved); }
    }

    public static final class AllocationRunException extends RuntimeException {
        private final String runId;
        private final Path auditPath;
        public AllocationRunException(String message, String runId, Path auditPath, Throwable cause) {
            super(message, cause); this.runId = runId; this.auditPath = auditPath;
        }
        public String getRunId() { return runId; }
        public Path getAuditPath() { return auditPath; }
    }
}
