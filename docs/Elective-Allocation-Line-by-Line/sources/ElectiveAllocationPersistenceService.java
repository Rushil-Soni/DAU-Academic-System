package com.ecampus.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ecampus.model.Semesters;
import com.ecampus.model.StudentRegistrationCourses;
import com.ecampus.model.StudentRegistrations;
import com.ecampus.model.TermCourseAvailableFor;
import com.ecampus.model.TermCourses;
import com.ecampus.repository.SemestersRepository;
import com.ecampus.repository.StudentRegistrationCoursesRepository;
import com.ecampus.repository.StudentRegistrationsRepository;
import com.ecampus.repository.TermCourseAvailableForRepository;
import com.ecampus.repository.TermCoursesRepository;
import com.ecampus.service.ElectiveAllocationAlgorithm.Allocation;
import jakarta.persistence.EntityManager;

@Service
public class ElectiveAllocationPersistenceService {

    private static final long PERSISTENCE_LOCK_KEY = 7_314_902_117L;
    private final SemestersRepository semestersRepository;
    private final StudentRegistrationsRepository registrationsRepository;
    private final StudentRegistrationCoursesRepository registrationCoursesRepository;
    private final TermCourseAvailableForRepository availabilityRepository;
    private final TermCoursesRepository termCoursesRepository;
    private final EntityManager entityManager;

    public ElectiveAllocationPersistenceService(SemestersRepository semestersRepository,
            StudentRegistrationsRepository registrationsRepository,
            StudentRegistrationCoursesRepository registrationCoursesRepository,
            TermCourseAvailableForRepository availabilityRepository,
            TermCoursesRepository termCoursesRepository,
            EntityManager entityManager) {
        this.semestersRepository = semestersRepository;
        this.registrationsRepository = registrationsRepository;
        this.registrationCoursesRepository = registrationCoursesRepository;
        this.availabilityRepository = availabilityRepository;
        this.termCoursesRepository = termCoursesRepository;
        this.entityManager = entityManager;
    }

    @Transactional
    public PersistedAllocation persist(List<Allocation> allocations, Long adminUserId, boolean phaseOne) {
        if (adminUserId == null) throw new IllegalArgumentException("Administrator identity is required.");
        List<Allocation> work = allocations == null ? List.of() : List.copyOf(allocations);
        if (work.isEmpty()) return new PersistedAllocation(0, 0);

        acquireCrossInstanceLock();
        RegistrationCourseIdGenerator idGenerator = new RegistrationCourseIdGenerator();
        Map<Long, List<Allocation>> byBatch = work.stream()
                .collect(java.util.stream.Collectors.groupingBy(Allocation::batchId, LinkedHashMap::new,
                        java.util.stream.Collectors.toList()));
        List<StudentRegistrationCourses> toInsert = new ArrayList<>();
        Map<Long, TermCourseAvailableFor> availabilityToUpdate = new LinkedHashMap<>();
        Map<Long, Long> incrementsByTcaId = new HashMap<>();

        for (Map.Entry<Long, List<Allocation>> batchEntry : byBatch.entrySet()) {
            Long batchId = batchEntry.getKey();
            List<Allocation> batchAllocations = batchEntry.getValue();
            Set<Long> semesterIds = batchAllocations.stream().map(Allocation::semesterId).collect(java.util.stream.Collectors.toSet());
            if (semesterIds.size() != 1) throw new IllegalArgumentException("A batch allocation must use one semester.");
            Long semesterId = semesterIds.iterator().next();
            Semesters semester = semestersRepository.findById(semesterId)
                    .orElseThrow(() -> new IllegalArgumentException("Semester was not found: " + semesterId));
            if (!Objects.equals(semester.getStrbchid(), batchId)
                    || semester.getStrrowstate() == null || semester.getStrrowstate() <= 0) {
                throw new IllegalStateException("Semester no longer belongs to batch " + batchId + ".");
            }
            Long actualTermId = semester.getStrtrmid();
            String allocationMarker = phaseOne ? "ELECTIVE_ALLOCATION_PHASE_1" : "ELECTIVE_ALLOCATION_PHASE_2";
            if (registrationCoursesRepository.countPriorElectiveAllocationRows(batchId, actualTermId, allocationMarker) > 0) {
                throw new IllegalStateException("This allocation phase has already been committed for batch "
                        + batchId + " in term " + actualTermId + ". Existing registrations were retained.");
            }
            if (batchAllocations.stream().anyMatch(a -> !Objects.equals(a.semesterId(), semesterId))) {
                throw new IllegalArgumentException("Allocation contains mixed semesters.");
            }

            List<TermCourseAvailableFor> lockedAvailability =
                    availabilityRepository.lockElectiveAvailabilityForAllocation(actualTermId, batchId);
            Map<Long, TermCourseAvailableFor> availabilityByOffering = new HashMap<>();
            for (TermCourseAvailableFor availability : lockedAvailability) {
                if (availabilityByOffering.put(availability.getTcatcrid(), availability) != null) {
                    throw new IllegalStateException("Multiple active seat records exist for offering "
                            + availability.getTcatcrid() + " in batch " + batchId + ".");
                }
            }

            List<StudentRegistrations> registrations = registrationsRepository
                    .findBySemesterOrderByStudentInstId(semesterId);
            Map<Long, StudentRegistrations> registrationByStudent = new HashMap<>();
            registrations.stream()
                    .filter(r -> r.getSrgrowstate() == null || r.getSrgrowstate() > 0)
                    .filter(r -> r.getStudent() != null && r.getStudent().getStdrowstate() != null
                            && r.getStudent().getStdrowstate() > 0
                            && Objects.equals(r.getStudent().getStdbchid(), batchId))
                    .forEach(r -> registrationByStudent.putIfAbsent(r.getSrgstdid(), r));

            List<TermCourses> offerings = termCoursesRepository.findAllById(batchAllocations.stream()
                    .map(Allocation::courseOfferingId).distinct().toList());
            Map<Long, TermCourses> termCourseById = new HashMap<>();
            offerings.forEach(tc -> termCourseById.put(tc.getTcrid(), tc));

            Map<Long, Long> allocationsPerCourse = new HashMap<>();
            Set<String> studentSlotPairs = new HashSet<>();
            Set<String> studentCoursePairs = new HashSet<>();
            for (Allocation allocation : batchAllocations) {
                if (!Objects.equals(allocation.batchId(), batchId)
                        || !Objects.equals(allocation.semesterId(), semesterId)) {
                    throw new IllegalStateException("Allocation scope changed before persistence.");
                }
                StudentRegistrations registration = registrationByStudent.get(allocation.studentId());
                if (registration == null) {
                    throw new IllegalStateException("Student " + allocation.studentId()
                            + " no longer has an active semester registration.");
                }
                TermCourseAvailableFor availability = availabilityByOffering.get(allocation.courseOfferingId());
                TermCourses offering = termCourseById.get(allocation.courseOfferingId());
                if (availability == null || offering == null
                        || !Objects.equals(offering.getTcrtrmid(), actualTermId)
                        || offering.getTcrrowstate() == null || offering.getTcrrowstate() <= 0
                        || !"ELECTIVE".equalsIgnoreCase(offering.getCrstype())
                        || !Objects.equals(offering.getTcrslot(), allocation.slot())
                        || availability.getTcaelectivetype() == null
                        || !availability.getTcaelectivetype().trim().equalsIgnoreCase(allocation.electiveCategory())) {
                    throw new IllegalStateException("Offering " + allocation.courseOfferingId()
                            + " is no longer open for this batch, term, slot, or elective category.");
                }
                String slotKey = allocation.studentId() + ":" + allocation.slot();
                if (!studentSlotPairs.add(slotKey)) {
                    throw new IllegalStateException("Student " + allocation.studentId()
                            + " has more than one allocation in slot " + allocation.slot() + ".");
                }
                String courseKey = registration.getSrgid() + ":" + allocation.courseOfferingId();
                if (!studentCoursePairs.add(courseKey)) {
                    throw new IllegalStateException("Duplicate simulated offering for student " + allocation.studentId());
                }
                allocationsPerCourse.merge(allocation.courseOfferingId(), 1L, Long::sum);
            }

            Set<String> existingStudentSlots = registrationCoursesRepository
                    .findExistingElectiveAllocations(batchId, actualTermId, semesterId).stream()
                    .filter(row -> row[0] != null && row[4] != null)
                    .map(row -> row[0] + ":" + row[4])
                    .collect(java.util.stream.Collectors.toSet());
            if (batchAllocations.stream().anyMatch(a -> existingStudentSlots
                    .contains(a.studentId() + ":" + a.slot()))) {
                throw new IllegalStateException("An existing elective registration occupies a requested slot. "
                        + "No rows were written.");
            }

            List<Long> registrationIds = registrationByStudent.values().stream()
                    .map(StudentRegistrations::getSrgid).distinct().toList();
            List<Long> offeringIds = batchAllocations.stream().map(Allocation::courseOfferingId).distinct().toList();
            if (!registrationIds.isEmpty() && !offeringIds.isEmpty()) {
                Set<String> existingPairs = registrationCoursesRepository
                        .findActiveRegistrationOfferingPairs(registrationIds, offeringIds).stream()
                        .map(row -> row[0] + ":" + row[1]).collect(java.util.stream.Collectors.toSet());
                if (studentCoursePairs.stream().anyMatch(existingPairs::contains)) {
                    throw new IllegalStateException("An allocation already exists for a student and offering. No rows were written.");
                }
            }

            for (Map.Entry<Long, Long> entry : allocationsPerCourse.entrySet()) {
                TermCourseAvailableFor availability = availabilityByOffering.get(entry.getKey());
                long seats = availability.getTca_seats() == null ? 0L : availability.getTca_seats();
                long booked = availability.getTca_booked() == null ? 0L : availability.getTca_booked();
                if (booked < 0 || seats < booked || booked + entry.getValue() > seats) {
                    throw new IllegalStateException("Seat capacity changed for offering " + entry.getKey()
                            + "; the allocation was not committed.");
                }
                availability.setTca_booked(booked + entry.getValue());
                availability.setTcalastupdatedat(LocalDateTime.now());
                availability.setTcalastupdatedby(adminUserId);
                availabilityToUpdate.put(availability.getTcaid(), availability);
                incrementsByTcaId.put(availability.getTcaid(), entry.getValue());
            }

            for (Allocation allocation : batchAllocations) {
                StudentRegistrations registration = registrationByStudent.get(allocation.studentId());
                TermCourseAvailableFor availability = availabilityByOffering.get(allocation.courseOfferingId());
                StudentRegistrationCourses row = new StudentRegistrationCourses();
                row.setSrcid(idGenerator.next());
                row.setSrcsrgid(registration.getSrgid());
                row.setSrctcrid(allocation.courseOfferingId());
                row.setSrctype("REGULARADD");
                row.setSrcscrid(null);
                row.setSrcstatus("ACTIVE");
                row.setSrcfield1(null);
                row.setSrcfield2(allocationMarker);
                row.setSrcfield3(null);
                row.setSrccreatedat(LocalDateTime.now());
                row.setSrccreatedby(adminUserId);
                row.setSrclastupdatedat(null);
                row.setSrclastupdatedby(null);
                row.setSrcrowstate(1L);
                row.setOrigCtpid(availability.getCtpid());
                row.setCurrCtpid(availability.getCtpid());
                toInsert.add(row);
            }
        }

        registrationCoursesRepository.saveAll(toInsert);
        availabilityRepository.saveAll(availabilityToUpdate.values());
        entityManager.flush();
        return new PersistedAllocation(toInsert.size(), incrementsByTcaId.size());
    }

    private void acquireCrossInstanceLock() {
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:lockKey)")
                .setParameter("lockKey", PERSISTENCE_LOCK_KEY)
                .getSingleResult();
    }

    private final class RegistrationCourseIdGenerator {
        private final String sequence;
        private long fallbackId;

        private RegistrationCourseIdGenerator() {
            Object value = entityManager.createNativeQuery(
                    "SELECT pg_get_serial_sequence('ec2.studentregistrationcourses', 'srcid')").getSingleResult();
            sequence = value == null || value.toString().isBlank() ? null : value.toString();
            if (sequence == null) {
                Number max = (Number) entityManager.createNativeQuery(
                        "SELECT COALESCE(MAX(srcid), 0) FROM ec2.studentregistrationcourses").getSingleResult();
                fallbackId = max.longValue();
            }
        }

        private Long next() {
            if (sequence != null) {
                Object value = entityManager.createNativeQuery("SELECT nextval(CAST(?1 AS regclass))")
                        .setParameter(1, sequence).getSingleResult();
                return ((Number) value).longValue();
            }
            return ++fallbackId;
        }
    }

    public record PersistedAllocation(int registrationsCreated, int seatRowsUpdated) { }
}
