package com.ecampus.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.springframework.stereotype.Component;

import com.ecampus.dto.ElectiveAllocationDTO.AllocationRow;
import com.ecampus.dto.ElectiveAllocationDTO.AuditLogRow;
import com.ecampus.dto.ElectiveAllocationDTO.SeatSummaryRow;

/**
 * Stateless implementation of the Priority-Group Elective Allocation Algorithm
 * specified in ereg-algorithm-ec2-v2.pdf.
 */
@Component
public class ElectiveAllocationAlgorithm {

    public static final int NITER = 10;

    public BatchExecutionResult allocateBatch(BatchData batch, boolean phaseOne, long shuffleSeed) {
        Map<Long, CourseState> courses = new LinkedHashMap<>();
        for (CourseOffering offering : batch.courses()) {
            courses.put(offering.tcrId(), new CourseState(offering));
        }

        List<StudentState> students = new ArrayList<>();
        for (StudentProfile profile : batch.students()) {
            students.add(new StudentState(profile));
        }
        Collections.shuffle(students, new Random(shuffleSeed ^ batch.batchId()));

        List<AllocationRow> allocations = new ArrayList<>();
        List<AuditLogRow> auditLogs = new ArrayList<>();
        String phaseTag = phaseOne ? "Phase 1" : "Phase 2";

        for (int iter = 1; iter <= NITER; iter++) {
            Map<Long, List<StudentState>> priorityGroups = computePriorityGroups(students);
            int allocatedInIteration = 0;

            for (List<StudentState> group : priorityGroups.values()) {
                for (StudentState student : group) {
                    if (allocateStudent(batch, student, courses, phaseOne, phaseTag, iter, allocations, auditLogs)) {
                        allocatedInIteration++;
                    }
                }
            }

            auditLogs.add(new AuditLogRow(
                    iter, batch.batchLabel(), null, null, null, null, null,
                    0L, 0L, 0L, 0L,
                    "ITERATION_SUMMARY",
                    allocatedInIteration + " course(s) allocated in iteration " + iter));
        }

        List<SeatSummaryRow> seatSummaries = courses.values().stream()
                .map(cs -> cs.toSeatSummary(batch.batchId(), batch.batchLabel()))
                .toList();

        return new BatchExecutionResult(allocations, seatSummaries, auditLogs);
    }

    /**
     * Groups students by priority DESC, then sorts within each group by cumulativePriority DESC.
     * Java's TimSort is stable, preserving the shuffled order for ties.
     */
    private Map<Long, List<StudentState>> computePriorityGroups(Collection<StudentState> students) {
        Map<Long, List<StudentState>> groups = new TreeMap<>(Comparator.reverseOrder());
        for (StudentState student : students) {
            groups.computeIfAbsent(student.priority, ignored -> new ArrayList<>()).add(student);
        }
        for (List<StudentState> list : groups.values()) {
            list.sort(Comparator.comparingLong((StudentState s) -> s.cumulativePriority).reversed());
        }
        return groups;
    }

    /**
     * Outer loop: student's course preference ranks (1..max).
     * Inner loop: student's preferred slots (1..max), skipping already allocated slots.
     */
    private boolean allocateStudent(
            BatchData batch,
            StudentState student,
            Map<Long, CourseState> courses,
            boolean phaseOne,
            String phaseTag,
            int iteration,
            List<AllocationRow> allocations,
            List<AuditLogRow> auditLogs) {

        for (Long prefIndex : student.distinctPreferenceRanks()) {
            for (SlotPref slotPref : student.profile.slotPrefs()) {
                Long slot = slotPref.slot();
                if (student.allocatedSlots.contains(slot)) {
                    continue;
                }

                List<CoursePref> slotCourses = student.profile.coursePrefsBySlot()
                        .getOrDefault(slot, List.of());
                CoursePref match = slotCourses.stream()
                        .filter(cp -> cp.prefIndex() == prefIndex)
                        .findFirst()
                        .orElse(null);

                if (match == null) {
                    continue;
                }

                CourseState course = courses.get(match.tcrId());
                long priorityBefore = student.priority;
                long cumulativeBefore = student.cumulativePriority;

                String rejection = checkEligibility(batch, student, course, phaseOne);
                if (rejection != null) {
                    auditLogs.add(new AuditLogRow(
                            iteration,
                            batch.batchLabel(),
                            student.profile.studentInstId(),
                            course != null ? course.offering.courseCode() : String.valueOf(match.tcrId()),
                            course != null ? course.offering.electiveType() : null,
                            slot,
                            prefIndex,
                            priorityBefore,
                            student.priority,
                            cumulativeBefore,
                            student.cumulativePriority,
                            "REJECTED",
                            rejection));
                    continue;
                }

                allocateCourse(student, course);
                student.priority = prefIndex;
                student.cumulativePriority += student.priority;

                allocations.add(new AllocationRow(
                        batch.batchId(),
                        batch.batchLabel(),
                        batch.semesterId(),
                        student.profile.srgId(),
                        student.profile.studentId(),
                        student.profile.studentInstId(),
                        student.profile.studentName(),
                        course.offering.tcrId(),
                        course.offering.ctpid(),
                        course.offering.courseCode(),
                        course.offering.courseName(),
                        course.offering.electiveType(),
                        course.offering.slot(),
                        iteration,
                        prefIndex,
                        phaseTag));

                auditLogs.add(new AuditLogRow(
                        iteration,
                        batch.batchLabel(),
                        student.profile.studentInstId(),
                        course.offering.courseCode(),
                        course.offering.electiveType(),
                        course.offering.slot(),
                        prefIndex,
                        priorityBefore,
                        student.priority,
                        cumulativeBefore,
                        student.cumulativePriority,
                        "ALLOCATED",
                        "Course allocated"));
                return true;
            }
        }
        return false;
    }

    private String checkEligibility(
            BatchData batch,
            StudentState student,
            CourseState course,
            boolean phaseOne) {

        if (course == null) {
            return "Course is not open for this batch in the selected term.";
        }
        if (student.allocatedCourses.contains(course.offering.tcrId())) {
            return "Student is already allocated to this course.";
        }
        if (course.availableSeats <= 0) {
            return "No seats remaining.";
        }

        String category = course.offering.electiveType();
        int studentReq = student.profile.requirements().getOrDefault(category, 0);
        int requiredCount = phaseOne
                ? Math.min(studentReq, batch.institutionalRequirements().getOrDefault(category, 0))
                : studentReq;

        int alreadyAllocated = student.allocatedCategoryCounts.getOrDefault(category, 0);
        if (requiredCount <= 0 || alreadyAllocated >= requiredCount) {
            return "Elective requirement met for category " + category + ".";
        }
        return null;
    }

    private void allocateCourse(StudentState student, CourseState course) {
        student.allocatedCourses.add(course.offering.tcrId());
        student.allocatedSlots.add(course.offering.slot());
        student.allocatedCategoryCounts.merge(course.offering.electiveType(), 1, Integer::sum);
        course.availableSeats--;
        course.allocatedNow++;
    }

    // ---- Input / Output Records ----

    public record BatchData(
            Long batchId,
            String batchLabel,
            Long semesterId,
            Map<String, Integer> institutionalRequirements,
            List<StudentProfile> students,
            List<CourseOffering> courses
    ) {
    }

    public record StudentProfile(
            Long studentId,
            Long srgId,
            String studentInstId,
            String studentName,
            Map<String, Integer> requirements,
            List<SlotPref> slotPrefs,
            Map<Long, List<CoursePref>> coursePrefsBySlot,
            List<ExistingElective> existingElectives
    ) {
    }

    public record SlotPref(Long slot, long prefIndex) {
    }

    public record CoursePref(Long slot, long prefIndex, Long tcrId) {
    }

    public record ExistingElective(Long tcrId, String electiveType, Long slot) {
    }

    public record CourseOffering(
            Long tcaId,
            Long tcrId,
            Long ctpid,
            String courseCode,
            String courseName,
            String electiveType,
            Long slot,
            long totalSeats,
            long bookedSeats
    ) {
        public CourseOffering {
            electiveType = electiveType == null ? "" : electiveType.trim().toUpperCase(Locale.ROOT);
        }
    }

    public record BatchExecutionResult(
            List<AllocationRow> allocations,
            List<SeatSummaryRow> seatSummaries,
            List<AuditLogRow> auditLogs
    ) {
    }

    // ---- Internal Mutable State ----

    private static final class StudentState {
        private final StudentProfile profile;
        private final Set<Long> allocatedCourses = new LinkedHashSet<>();
        private final Set<Long> allocatedSlots = new LinkedHashSet<>();
        private final Map<String, Integer> allocatedCategoryCounts = new HashMap<>();
        private long priority = 1L;
        private long cumulativePriority = 0L;

        private StudentState(StudentProfile profile) {
            this.profile = profile;
            for (ExistingElective existing : profile.existingElectives()) {
                if (existing.tcrId() != null) {
                    allocatedCourses.add(existing.tcrId());
                }
                if (existing.slot() != null) {
                    allocatedSlots.add(existing.slot());
                }
                if (existing.electiveType() != null && !existing.electiveType().isBlank()) {
                    allocatedCategoryCounts.merge(
                            existing.electiveType().trim().toUpperCase(Locale.ROOT), 1, Integer::sum);
                }
            }
        }

        private List<Long> distinctPreferenceRanks() {
            TreeSet<Long> ranks = new TreeSet<>();
            for (List<CoursePref> prefs : profile.coursePrefsBySlot().values()) {
                for (CoursePref pref : prefs) {
                    ranks.add(pref.prefIndex());
                }
            }
            return new ArrayList<>(ranks);
        }
    }

    private static final class CourseState {
        private final CourseOffering offering;
        private long availableSeats;
        private long allocatedNow = 0L;

        private CourseState(CourseOffering offering) {
            this.offering = offering;
            this.availableSeats = Math.max(0L, offering.totalSeats() - offering.bookedSeats());
        }

        private SeatSummaryRow toSeatSummary(Long batchId, String batchLabel) {
            return new SeatSummaryRow(
                    batchId,
                    batchLabel,
                    offering.tcaId(),
                    offering.tcrId(),
                    offering.courseCode(),
                    offering.courseName(),
                    offering.electiveType(),
                    offering.slot(),
                    offering.totalSeats(),
                    offering.bookedSeats(),
                    allocatedNow,
                    availableSeats
            );
        }
    }
}