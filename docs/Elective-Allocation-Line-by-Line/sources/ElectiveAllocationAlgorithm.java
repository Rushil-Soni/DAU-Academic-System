package com.ecampus.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

import org.springframework.stereotype.Component;
    public AllocationResult allocate(AllocationRequest request, Consumer<AuditEvent> auditSink) {
        Objects.requireNonNull(request, "request is required");
        Consumer<AuditEvent> sink = auditSink == null ? ignored -> { } : auditSink;
        List<AuditEvent> events = new ArrayList<>();
        List<BatchResult> batchResults = new ArrayList<>();
        for (BatchInput batch : request.batches()) {
            batchResults.add(allocationPhase(request, batch, sink, events));
        }
        List<Allocation> allocations = batchResults.stream()
                .flatMap(result -> result.allocations().stream())
                .toList();
        return new AllocationResult(request.runId(), request.termId(), request.phaseOne(),
                ITERATION_LIMIT, batchResults, allocations, events);
    }

    private BatchResult allocationPhase(AllocationRequest request, BatchInput batch,
                                        Consumer<AuditEvent> sink, List<AuditEvent> allEvents) {
        validateBatchInput(request.phaseOne(), batch);
        Map<Long, CourseState> courses = new LinkedHashMap<>();
        SeatMatrix seatMatrix = new SeatMatrix();
        for (CourseInput course : batch.courses().stream()
                .sorted(Comparator.comparing(CourseInput::courseOfferingId)).toList()) {
            if (courses.containsKey(course.courseOfferingId())) {
                throw new IllegalArgumentException("Duplicate offering " + course.courseOfferingId()
                        + " in batch " + batch.batchId());
            }
            CourseState state = new CourseState(course, seatMatrix);
            courses.put(course.courseOfferingId(), state);
            seatMatrix.initialize(new BatchCourseKey(batch.batchId(), course.courseOfferingId()),
                    state.initialAvailableSeats);
        }

        List<StudentState> students = batch.students().stream()
                .sorted(Comparator.comparing(StudentInput::studentId))
                .map(StudentState::new)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        if (request.shuffleSeed() == null) {
            Collections.shuffle(students);
        } else {
            Collections.shuffle(students, new java.util.Random(request.shuffleSeed() ^ batch.batchId()));
        }

        List<Allocation> allocations = new ArrayList<>();
        for (int iteration = 1; iteration <= ITERATION_LIMIT; iteration++) {
            PriorityGroups groups = computePriorityGroups(students);
            int allocatedThisIteration = 0;
            for (List<StudentState> group : groups.groupsInDescendingPriority()) {
                for (StudentState student : group) {
                    if (allocateStudent(request, batch, student, courses, seatMatrix,
                            iteration, sink, allEvents, allocations)) {
                        allocatedThisIteration++;
                    }
                }
            }
            emit(request.runId(), request.termId(), batch.batchId(), iteration, request.phaseOne(), null,
                    null, null, null, null, null, null, null, null,
                    "ITERATION_SUMMARY", allocatedThisIteration == 0
                            ? "No allocations were made in this iteration."
                            : allocatedThisIteration + " allocation(s) were made.", sink, allEvents);
        }

        return new BatchResult(batch.batchId(), batch.programId(), batch.semesterId(),
                List.copyOf(allocations), students.stream().map(StudentState::summary).toList(),
                courses.values().stream().map(CourseState::summary).toList(), seatMatrix.snapshot());
    }

    private boolean allocateStudent(AllocationRequest request, BatchInput batch, StudentState student,
                                    Map<Long, CourseState> courses, SeatMatrix seatMatrix, int iteration,
                                    Consumer<AuditEvent> sink, List<AuditEvent> allEvents,
                                    List<Allocation> allocations) {
        for (Long courseRank : student.coursePreferenceRanks()) {
            for (SlotPreference slotPreference : student.slotPreferences()) {
                Long slot = slotPreference.slot();
                if (student.allocatedSlots.contains(slot)) {
                    continue;
                }
                List<CoursePreference> rankedCourses = student.input.coursePreferencesBySlot()
                        .getOrDefault(slot, List.of()).stream()
                        .filter(pref -> pref.preferenceIndex() == courseRank)
                        .sorted(Comparator.comparing(CoursePreference::courseOfferingId))
                        .toList();
                if (rankedCourses.isEmpty()) {
                    continue;
                }
                CoursePreference preference = rankedCourses.get(0);
                CourseState course = courses.get(preference.courseOfferingId());
                String rejection = canAllocateCourse(student, course, batch, request.phaseOne());
                Long seatsBefore = course == null ? null : course.availableSeats();
                Long priorityBefore = student.priority;
                Long cumulativeBefore = student.cumulativePriority;
                if (rejection != null) {
                    emit(request.runId(), request.termId(), batch.batchId(), iteration, request.phaseOne(), student,
                            course == null ? preference.courseOfferingId() : course.input.courseOfferingId(),
                            course == null ? student.categoryForPreference(preference.courseOfferingId(), batch)
                                    : course.input.electiveCategory(),
                            slot, courseRank, priorityBefore, student.priority, cumulativeBefore,
                            student.cumulativePriority, "COURSE_REJECTED", rejection, sink, allEvents);
                    continue;
                }

                long availableBefore = Objects.requireNonNull(seatsBefore);
                long cumulativeAfter = cumulativeBefore + courseRank;
                long availableAfter = availableBefore - 1;
                course.allocate(student);
                seatMatrix.decrement(new BatchCourseKey(batch.batchId(), course.input.courseOfferingId()));
                student.priority = courseRank;
                student.cumulativePriority = cumulativeAfter;
                Allocation allocation = new Allocation(batch.batchId(), batch.programId(), batch.semesterId(),
                        student.input.studentId(), course.input.courseOfferingId(),
                        course.input.electiveCategory(), course.input.slot(), iteration, courseRank,
                        availableBefore, availableAfter);
                allocations.add(allocation);
                emit(request.runId(), request.termId(), batch.batchId(), iteration, request.phaseOne(), student,
                        course.input.courseOfferingId(), course.input.electiveCategory(), course.input.slot(),
                        courseRank, priorityBefore, student.priority, cumulativeBefore,
                        student.cumulativePriority, "ALLOCATED", "Course allocated.", sink, allEvents,
                        availableBefore, availableAfter);
                return true;
            }
        }
        emit(request.runId(), request.termId(), batch.batchId(), iteration, request.phaseOne(), student,
                null, null, null, null, student.priority, student.priority,
                student.cumulativePriority, student.cumulativePriority,
                "NO_ALLOCATION", "No eligible preferred course was found in this iteration.", sink, allEvents);
        return false;
    }

    private String canAllocateCourse(StudentState student, CourseState course, BatchInput batch,
                                     boolean phaseOne) {
        if (course == null) {
            return "Course offering is not open for this batch, term, or semester.";
        }
        CourseInput offering = course.input;
        if (student.allocatedCourses.contains(offering.courseOfferingId())) {
            return "The student is already registered in this offering.";
        }
        if (!Objects.equals(offering.batchId(), batch.batchId())
                || !Objects.equals(offering.programId(), student.input.programId())
                || !Objects.equals(offering.termId(), batch.termId())
                || !Objects.equals(offering.semesterId(), student.input.semesterId())) {
            return "Course offering is outside the student's programme, batch, term, or semester.";
        }
        if (course.availableSeats() <= 0) {
            return "No seats remain for this offering.";
        }
        String category = offering.electiveCategory();
        Integer studentRequirement = student.input.requirements().get(category);
        if (studentRequirement == null) {
            return "Student requirement is missing for elective category " + category + ".";
        }
        int requiredCount = studentRequirement;
        if (phaseOne) {
            Integer instituteRequirement = batch.institutionalRequirements().get(category);
            if (instituteRequirement == null) {
                return "Institution requirement is missing for elective category " + category + ".";
            }
            requiredCount = Math.min(studentRequirement, instituteRequirement);
        }
        if (student.allocatedCategoryCounts.getOrDefault(category, 0) >= requiredCount) {
            return "The student's requirement for elective category " + category + " is already met.";
        }
        return null;
    }

    private PriorityGroups computePriorityGroups(Collection<StudentState> students) {
        TreeMap<Long, List<StudentState>> data = new TreeMap<>(Comparator.reverseOrder());
        for (StudentState student : students) {
            data.computeIfAbsent(student.priority, ignored -> new ArrayList<>()).add(student);
        }
        data.values().forEach(list -> list.sort(
                Comparator.comparingLong((StudentState s) -> s.cumulativePriority).reversed()));
        return new PriorityGroups(data);
    }

    private void validateBatchInput(boolean phaseOne, BatchInput batch) {
        for (StudentInput student : batch.students()) {
            if (!Objects.equals(student.batchId(), batch.batchId())
                    || !Objects.equals(student.programId(), batch.programId())
                    || !Objects.equals(student.semesterId(), batch.semesterId())) {
                throw new IllegalArgumentException("Student scope does not match batch " + batch.batchId());
            }
            if (student.requirements().isEmpty()) {
                throw new IllegalArgumentException("Student " + student.studentId()
                        + " has preferences but no elective requirements.");
            }
            if (phaseOne) {
                for (String category : student.requirements().keySet()) {
                    if (!batch.institutionalRequirements().containsKey(category)) {
                        throw new IllegalArgumentException("Institution requirement is missing for category "
                                + category + " in batch " + batch.batchId());
                    }
                }
            }
            for (Map.Entry<Long, List<CoursePreference>> entry : student.coursePreferencesBySlot().entrySet()) {
                for (CoursePreference preference : entry.getValue()) {
                    if (!Objects.equals(preference.slot(), entry.getKey())) {
                        throw new IllegalArgumentException("Course preference slot mismatch for student "
                                + student.studentId());
                    }
                }
            }
        }
        for (CourseInput course : batch.courses()) {
            if (!Objects.equals(course.batchId(), batch.batchId())
                    || !Objects.equals(course.programId(), batch.programId())
                    || !Objects.equals(course.termId(), batch.termId())
                    || !Objects.equals(course.semesterId(), batch.semesterId())) {
                throw new IllegalArgumentException("Course offering scope does not match batch " + batch.batchId());
            }
        }
    }

    private void emit(String runId, Long termId, Long batchId, int iteration, boolean phaseOne, StudentState student,
                      Long courseId, String category, Long slot, Long preferenceIndex,
                      Long priorityBefore, Long priorityAfter, Long cumulativeBefore, Long cumulativeAfter,
                      String outcome, String reason, Consumer<AuditEvent> sink, List<AuditEvent> events) {
        emit(runId, termId, batchId, iteration, phaseOne, student, courseId, category, slot, preferenceIndex,
                priorityBefore, priorityAfter, cumulativeBefore, cumulativeAfter, outcome, reason,
                sink, events, null, null);
    }

    private void emit(String runId, Long termId, Long batchId, int iteration, boolean phaseOne, StudentState student,
                      Long courseId, String category, Long slot, Long preferenceIndex,
                      Long priorityBefore, Long priorityAfter, Long cumulativeBefore, Long cumulativeAfter,
                      String outcome, String reason, Consumer<AuditEvent> sink, List<AuditEvent> events,
                      Long seatsBefore, Long seatsAfter) {
        AuditEvent event = new AuditEvent(runId, termId, batchId, iteration,
                phaseOne ? "PHASE_1" : "PHASE_2", student == null ? null : student.input.studentId(),
                courseId, category, slot, preferenceIndex, priorityBefore, priorityAfter,
                cumulativeBefore, cumulativeAfter, seatsBefore, seatsAfter, outcome, reason, Instant.now());
        events.add(event);
        sink.accept(event);
    }

    public record AllocationRequest(String runId, Long termId, boolean phaseOne, Long shuffleSeed,
                                    List<BatchInput> batches) {
        public AllocationRequest {
            requireText(runId, "runId");
            Objects.requireNonNull(termId, "termId is required");
            batches = List.copyOf(Objects.requireNonNull(batches, "batches are required"));
        }
    }

    public record BatchInput(Long batchId, Long programId, Long termId, Long semesterId,
                             Map<String, Integer> institutionalRequirements, List<StudentInput> students,
                             List<CourseInput> courses) {
        public BatchInput {
            Objects.requireNonNull(batchId, "batchId is required");
            Objects.requireNonNull(programId, "programId is required");
            Objects.requireNonNull(termId, "termId is required");
            Objects.requireNonNull(semesterId, "semesterId is required");
            institutionalRequirements = normalizeRequirements(institutionalRequirements, "institution");
            students = List.copyOf(Objects.requireNonNull(students, "students are required"));
            courses = List.copyOf(Objects.requireNonNull(courses, "courses are required"));
        }
    }

    public record StudentInput(Long studentId, Long programId, Long batchId, Long semesterId,
                               Map<String, Integer> requirements, List<SlotPreference> slotPreferences,
                               Map<Long, List<CoursePreference>> coursePreferencesBySlot,
                               List<ExistingAllocation> existingAllocations) {
        public StudentInput {
            Objects.requireNonNull(studentId, "studentId is required");
            Objects.requireNonNull(programId, "programId is required");
            Objects.requireNonNull(batchId, "batchId is required");
            Objects.requireNonNull(semesterId, "semesterId is required");
            requirements = normalizeRequirements(requirements, "student");
            slotPreferences = slotPreferences == null ? List.of() : slotPreferences.stream()
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparingLong(SlotPreference::preferenceIndex)
                            .thenComparingLong(SlotPreference::slot))
                    .toList();
            Map<Long, List<CoursePreference>> normalized = new TreeMap<>();
            if (coursePreferencesBySlot != null) {
                coursePreferencesBySlot.forEach((slot, preferences) -> {
                    Objects.requireNonNull(slot, "course preference slot is required");
                    List<CoursePreference> sorted = preferences == null ? List.of() : preferences.stream()
                            .filter(Objects::nonNull)
                            .sorted(Comparator.comparingLong(CoursePreference::preferenceIndex)
                                    .thenComparingLong(CoursePreference::courseOfferingId))
                            .toList();
                    normalized.put(slot, sorted);
                });
            }
            coursePreferencesBySlot = Map.copyOf(normalized);
            existingAllocations = existingAllocations == null ? List.of() : List.copyOf(existingAllocations);
        }
    }

    public record CourseInput(Long courseOfferingId, Long termId, Long batchId, Long programId,
                              Long semesterId, String electiveCategory, Long slot,
                              long totalSeats, long bookedSeats) {
        public CourseInput {
            Objects.requireNonNull(courseOfferingId, "courseOfferingId is required");
            Objects.requireNonNull(termId, "termId is required");
            Objects.requireNonNull(batchId, "batchId is required");
            Objects.requireNonNull(programId, "programId is required");
            Objects.requireNonNull(semesterId, "semesterId is required");
            electiveCategory = normalizeText(electiveCategory, "electiveCategory");
            Objects.requireNonNull(slot, "slot is required");
            if (totalSeats < 0 || bookedSeats < 0 || bookedSeats > totalSeats) {
                throw new IllegalArgumentException("Invalid seats for course offering " + courseOfferingId);
            }
        }
    }

    public record SlotPreference(Long slot, long preferenceIndex) {
        public SlotPreference {
            Objects.requireNonNull(slot, "slot is required");
            if (preferenceIndex <= 0) throw new IllegalArgumentException("Slot rank must be positive.");
        }
    }

    public record CoursePreference(Long slot, long preferenceIndex, Long courseOfferingId) {
        public CoursePreference {
            Objects.requireNonNull(slot, "slot is required");
            Objects.requireNonNull(courseOfferingId, "courseOfferingId is required");
            if (preferenceIndex <= 0) throw new IllegalArgumentException("Course rank must be positive.");
        }
    }

    public record ExistingAllocation(Long courseOfferingId, String electiveCategory, Long slot) {
        public ExistingAllocation {
            if (courseOfferingId == null && (electiveCategory == null || slot == null)) {
                throw new IllegalArgumentException("Existing allocation requires a course or category and slot.");
            }
            electiveCategory = electiveCategory == null ? null : electiveCategory.trim();
        }
    }

    public record Allocation(Long batchId, Long programId, Long semesterId, Long studentId,
                             Long courseOfferingId, String electiveCategory, Long slot,
                             int iteration, long preferenceIndex, long availableSeatsBefore,
                             long availableSeatsAfter) { }

    public record AuditEvent(String runId, Long termId, Long batchId, int iteration, String phase,
                             Long studentId, Long courseOfferingId, String electiveCategory, Long slot,
                             Long preferenceIndex, Long priorityBefore, Long priorityAfter,
                             Long cumulativePriorityBefore, Long cumulativePriorityAfter,
                             Long availableSeatsBefore, Long availableSeatsAfter,
                             String outcome, String reason, Instant timestamp) { }

    public record SeatSummary(Long batchId, Long courseOfferingId, String electiveCategory, Long slot,
                              long totalSeats, long initialAvailableSeats, long finalAvailableSeats,
                              long simulatedAllocations) { }

    public record StudentSummary(Long studentId, Long batchId, Long programId, Long semesterId,
                                 Map<String, Integer> requirements, Map<String, Integer> allocatedByCategory,
                                 Set<Long> allocatedCourses, Set<Long> allocatedSlots,
                                 long priority, long cumulativePriority) { }

    public record BatchResult(Long batchId, Long programId, Long semesterId,
                              List<Allocation> allocations, List<StudentSummary> students,
                              List<SeatSummary> courses, Map<BatchCourseKey, Long> finalSeatMatrix) { }

    public record AllocationResult(String runId, Long termId, boolean phaseOne, int iterations,
                                   List<BatchResult> batches, List<Allocation> allocations,
                                   List<AuditEvent> auditEvents) {
        public AllocationResult {
            batches = List.copyOf(batches);
            allocations = List.copyOf(allocations);
            auditEvents = List.copyOf(auditEvents);
        }
    }

    public record BatchCourseKey(Long batchId, Long courseOfferingId) { }

    private static final class StudentState {
        private final StudentInput input;
        private final Set<Long> allocatedCourses = new LinkedHashSet<>();
        private final Set<Long> allocatedSlots = new LinkedHashSet<>();
        private final Map<String, Integer> allocatedCategoryCounts = new LinkedHashMap<>();
        private long priority = 1;
        private long cumulativePriority;

        private StudentState(StudentInput input) {
            this.input = input;
            for (ExistingAllocation existing : input.existingAllocations()) {
                if (existing.courseOfferingId() != null) allocatedCourses.add(existing.courseOfferingId());
                if (existing.slot() != null) allocatedSlots.add(existing.slot());
                if (existing.electiveCategory() != null && !existing.electiveCategory().isBlank()) {
                    allocatedCategoryCounts.merge(existing.electiveCategory(), 1, Integer::sum);
                }
            }
        }

        private List<SlotPreference> slotPreferences() { return input.slotPreferences(); }

        private List<Long> coursePreferenceRanks() {
            return input.coursePreferencesBySlot().values().stream().flatMap(List::stream)
                    .map(CoursePreference::preferenceIndex).collect(java.util.stream.Collectors.toCollection(TreeSet::new))
                    .stream().toList();
        }

        private String categoryForPreference(Long offeringId, BatchInput batch) {
            return batch.courses().stream().filter(c -> Objects.equals(c.courseOfferingId(), offeringId))
                    .map(CourseInput::electiveCategory).findFirst().orElse(null);
        }

        private StudentSummary summary() {
            return new StudentSummary(input.studentId(), input.batchId(), input.programId(), input.semesterId(),
                    input.requirements(), Map.copyOf(allocatedCategoryCounts), Set.copyOf(allocatedCourses),
                    Set.copyOf(allocatedSlots), priority, cumulativePriority);
        }
    }

    private static final class CourseState {
        private final CourseInput input;
        private final SeatMatrix seatMatrix;
        private final long initialAvailableSeats;
        private long simulatedAllocations;

        private CourseState(CourseInput input, SeatMatrix seatMatrix) {
            this.input = input;
            this.seatMatrix = seatMatrix;
            this.initialAvailableSeats = input.totalSeats() - input.bookedSeats();
        }

        private long availableSeats() {
            return seatMatrix.availableSeats(new BatchCourseKey(input.batchId(), input.courseOfferingId()));
        }

        private void allocate(StudentState student) {
            if (availableSeats() <= 0) throw new IllegalStateException("Seat matrix underflow.");
            student.allocatedCourses.add(input.courseOfferingId());
            student.allocatedSlots.add(input.slot());
            student.allocatedCategoryCounts.merge(input.electiveCategory(), 1, Integer::sum);
            simulatedAllocations++;
        }

        private SeatSummary summary() {
            return new SeatSummary(input.batchId(), input.courseOfferingId(), input.electiveCategory(),
                    input.slot(), input.totalSeats(), initialAvailableSeats, availableSeats(), simulatedAllocations);
        }
    }

    private static final class SeatMatrix {
        private final Map<BatchCourseKey, Long> availableSeats = new LinkedHashMap<>();

        private void initialize(BatchCourseKey key, long seats) { availableSeats.put(key, seats); }

        private long availableSeats(BatchCourseKey key) {
            Long seats = availableSeats.get(key);
            if (seats == null) throw new IllegalArgumentException("Offering is missing from seat matrix: " + key);
            return seats;
        }

        private void decrement(BatchCourseKey key) {
            long seats = availableSeats(key);
            if (seats <= 0) throw new IllegalStateException("Seat matrix underflow for " + key);
            availableSeats.put(key, seats - 1);
        }

        private Map<BatchCourseKey, Long> snapshot() { return Map.copyOf(availableSeats); }
    }

    private static final class PriorityGroups {
        private final TreeMap<Long, List<StudentState>> data;
        private PriorityGroups(TreeMap<Long, List<StudentState>> data) { this.data = data; }
        private List<List<StudentState>> groupsInDescendingPriority() { return List.copyOf(data.values()); }
    }

    private static Map<String, Integer> normalizeRequirements(Map<String, Integer> values, String owner) {
        if (values == null) return Map.of();
        Map<String, Integer> normalized = new LinkedHashMap<>();
        values.forEach((category, count) -> {
            String key = normalizeText(category, owner + " elective category");
            if (count == null || count < 0) throw new IllegalArgumentException("Invalid " + owner
                    + " requirement for category " + key);
            normalized.merge(key, count, Integer::sum);
        });
        return Map.copyOf(normalized);
    }

    private static String normalizeText(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required.");
        return value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required.");
    }
}
