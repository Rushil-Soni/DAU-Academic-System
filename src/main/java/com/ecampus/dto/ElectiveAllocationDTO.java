package com.ecampus.dto;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public final class ElectiveAllocationDTO {

    private ElectiveAllocationDTO() {
    }

    public record TermOption(Long termId, String label) implements Serializable {
    }

    public record BatchReadiness(
            Long batchId,
            String batchLabel,
            Long semesterId,
            String semesterName,
            int registeredStudents,
            int submittedStudents,
            int unregisteredSubmittedStudents,
            int openCourses,
            long availableSeats,
            Map<String, Integer> institutionalRequirements,
            boolean phase1Committed,
            boolean phase2Committed
    ) implements Serializable {
    }

    public record AllocationRow(
            Long batchId,
            String batchLabel,
            Long semesterId,
            Long srgId,
            Long studentId,
            String studentInstId,
            String studentName,
            Long tcrId,
            Long ctpid,
            String courseCode,
            String courseName,
            String electiveType,
            Long slot,
            int iteration,
            long preferenceIndex,
            String phaseTag
    ) implements Serializable {
    }

    public record SeatSummaryRow(
            Long batchId,
            String batchLabel,
            Long tcaId,
            Long tcrId,
            String courseCode,
            String courseName,
            String electiveType,
            Long slot,
            long totalSeats,
            long bookedBefore,
            long allocatedNow,
            long remainingSeats
    ) implements Serializable {
    }

    public record AuditLogRow(
            int iteration,
            String batchLabel,
            String studentInstId,
            String courseCode,
            String electiveType,
            Long slot,
            Long preferenceIndex,
            long priorityBefore,
            long priorityAfter,
            long cumulativeBefore,
            long cumulativeAfter,
            String outcome,
            String reason
    ) implements Serializable {
    }

    public record BatchRunSummary(
            Long batchId,
            String batchLabel,
            int eligibleStudents,
            int skippedStudents,
            int openCourses,
            int allocationsCount
    ) implements Serializable {
    }

    public record AllocationRunPreview(
            String runId,
            Long termId,
            String termLabel,
            boolean phaseOne,
            String phaseLabel,
            long shuffleSeed,
            int iterations,
            LocalDateTime generatedAt,
            boolean committed,
            List<BatchRunSummary> batchSummaries,
            List<AllocationRow> allocations,
            List<SeatSummaryRow> seatSummaries,
            List<AuditLogRow> auditLogs,
            List<String> warnings
    ) implements Serializable {

        public AllocationRunPreview markCommitted() {
            return new AllocationRunPreview(
                    runId, termId, termLabel, phaseOne, phaseLabel, shuffleSeed,
                    iterations, generatedAt, true, batchSummaries, allocations,
                    seatSummaries, auditLogs, warnings
            );
        }
    }

    public record StudentAllocatedElectiveDTO(
            String courseCode,
            String courseName,
            String ltpc,
            String electiveType,
            Long slot,
            String phaseLabel
    ) implements Serializable {
    }
}