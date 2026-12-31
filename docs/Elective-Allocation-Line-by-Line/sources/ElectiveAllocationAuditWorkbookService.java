package com.ecampus.service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.ecampus.service.ElectiveAllocationAlgorithm.AllocationResult;
import com.ecampus.service.ElectiveAllocationAlgorithm.AuditEvent;
import com.ecampus.service.ElectiveAllocationAlgorithm.BatchResult;
import com.ecampus.service.ElectiveAllocationAlgorithm.SeatSummary;
import com.ecampus.service.ElectiveAllocationAlgorithm.StudentSummary;

@Service
public class ElectiveAllocationAuditWorkbookService {

    private final Path auditDirectory;
    private final long retentionDays;

    public ElectiveAllocationAuditWorkbookService(
            @Value("${elective.allocation.audit-directory:uploads/elective-allocation-audit}") String directory,
            @Value("${elective.allocation.audit-retention-days:0}") long retentionDays) {
        this.auditDirectory = Path.of(directory).toAbsolutePath().normalize();
        this.retentionDays = Math.max(0, retentionDays);
    }

    public RunWorkbook start(String runId, Long termId, boolean phaseOne, Long shuffleSeed) throws IOException {
        UUID.fromString(runId);
        Files.createDirectories(auditDirectory);
        pruneExpiredFiles();
        return new RunWorkbook(runId, termId, phaseOne, shuffleSeed);
    }

    public Path findWorkbook(String runId) throws IOException {
        UUID.fromString(runId);
        Path path = auditDirectory.resolve(runId + ".xlsx").normalize();
        if (!path.getParent().equals(auditDirectory) || !Files.isRegularFile(path)) {
            throw new IOException("Audit workbook was not found.");
        }
        return path;
    }

    private void pruneExpiredFiles() throws IOException {
        if (retentionDays <= 0) return;
        Instant threshold = Instant.now().minusSeconds(retentionDays * 24 * 60 * 60);
        try (var paths = Files.list(auditDirectory)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().endsWith(".xlsx")).toList()) {
                if (Files.getLastModifiedTime(path).toInstant().isBefore(threshold)) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    public final class RunWorkbook implements AutoCloseable {
        private final String runId;
        private final Long termId;
        private final boolean phaseOne;
        private final Long shuffleSeed;
        private final Instant startedAt = Instant.now();
        private final Workbook workbook = new XSSFWorkbook();
        private final Sheet log = workbook.createSheet("Allocation Log");
        private final Sheet seats = workbook.createSheet("Course Seat Summary");
        private final Sheet students = workbook.createSheet("Student Allocation Summary");
        private final Sheet metadata = workbook.createSheet("Run Metadata");
        private final Path temporaryPath;
        private final Path finalPath;
        private int logRow = 1;
        private boolean simulationFinalized;
        private boolean closed;

        private RunWorkbook(String runId, Long termId, boolean phaseOne, Long shuffleSeed) throws IOException {
            this.runId = runId;
            this.termId = termId;
            this.phaseOne = phaseOne;
            this.shuffleSeed = shuffleSeed;
            this.temporaryPath = auditDirectory.resolve(runId + ".xlsx.part");
            this.finalPath = auditDirectory.resolve(runId + ".xlsx");
            createHeaders();
            writeMetadata("RUNNING", null, null, 0, 0, 0);
            flush(temporaryPath);
        }

        public synchronized void append(AuditEvent event) {
            ensureOpen();
            Row row = log.createRow(logRow++);
            cell(row, 0, event.runId());
            cell(row, 1, event.iteration());
            cell(row, 2, event.phase());
            cell(row, 3, event.batchId());
            cell(row, 4, event.studentId());
            cell(row, 5, event.electiveCategory());
            cell(row, 6, event.slot());
            cell(row, 7, event.courseOfferingId());
            cell(row, 8, event.preferenceIndex());
            cell(row, 9, event.priorityBefore());
            cell(row, 10, event.priorityAfter());
            cell(row, 11, event.cumulativePriorityBefore());
            cell(row, 12, event.cumulativePriorityAfter());
            cell(row, 13, event.availableSeatsBefore());
            cell(row, 14, event.availableSeatsAfter());
            cell(row, 15, event.outcome());
            cell(row, 16, event.reason());
            cell(row, 17, event.timestamp() == null ? null : event.timestamp().toString());
            if ("ITERATION_SUMMARY".equals(event.outcome())) {
                try {
                    flush(simulationFinalized ? finalPath : temporaryPath);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException("Could not append the audit iteration.", e);
                }
            }
        }

        public synchronized Path finalizeSimulation(AllocationResult result) throws IOException {
            ensureOpen();
            populateSummaries(result);
            writeMetadata("READY_TO_COMMIT", null, null, result.iterations(),
                    result.batches().size(), result.allocations().size());
            flush(temporaryPath);
            moveIntoPlace(temporaryPath, finalPath);
            simulationFinalized = true;
            return finalPath;
        }

        public synchronized void markRunFailed(String failureReason) throws IOException {
            ensureOpen();
            writeMetadata("FAILED", failureReason, Instant.now(), 0, 0, 0);
            flush(temporaryPath);
            moveIntoPlace(temporaryPath, finalPath);
        }

        public Path path() { return finalPath; }

        private void createHeaders() {
            headers(log, "Run ID", "Iteration", "Phase", "Batch", "Student ID", "Elective Category",
                    "Slot", "Offering ID", "Preference Index", "Priority Before", "Priority After",
                    "Cumulative Before", "Cumulative After", "Seats Before", "Seats After", "Outcome",
                    "Reason", "Timestamp");
            headers(seats, "Batch", "Offering ID", "Elective Category", "Slot", "Total Seats",
                    "Initial Available Seats", "Final Available Seats", "Simulated Allocations");
            headers(students, "Student ID", "Batch", "Programme", "Semester", "Elective Category",
                    "Required Count", "Allocated Count", "Remaining Count", "Allocated Offering IDs", "Outcome");
        }

        private void populateSummaries(AllocationResult result) {
            int seatRow = 1;
            int studentRow = 1;
            for (BatchResult batch : result.batches()) {
                for (SeatSummary summary : batch.courses()) {
                    Row row = seats.createRow(seatRow++);
                    cell(row, 0, summary.batchId());
                    cell(row, 1, summary.courseOfferingId());
                    cell(row, 2, summary.electiveCategory());
                    cell(row, 3, summary.slot());
                    cell(row, 4, summary.totalSeats());
                    cell(row, 5, summary.initialAvailableSeats());
                    cell(row, 6, summary.finalAvailableSeats());
                    cell(row, 7, summary.simulatedAllocations());
                }
                for (StudentSummary student : batch.students()) {
                    for (Map.Entry<String, Integer> requirement : student.requirements().entrySet()) {
                        int allocated = student.allocatedByCategory().getOrDefault(requirement.getKey(), 0);
                        Row row = students.createRow(studentRow++);
                        cell(row, 0, student.studentId());
                        cell(row, 1, student.batchId());
                        cell(row, 2, student.programId());
                        cell(row, 3, student.semesterId());
                        cell(row, 4, requirement.getKey());
                        cell(row, 5, requirement.getValue());
                        cell(row, 6, allocated);
                        cell(row, 7, Math.max(0, requirement.getValue() - allocated));
                        cell(row, 8, student.allocatedCourses().toString());
                        cell(row, 9, allocated >= requirement.getValue() ? "REQUIREMENT_MET" : "PARTIAL");
                    }
                }
            }
        }

        private void writeMetadata(String status, String failure, Instant completedAt,
                                   int iterations, int batchCount, int allocations) {
            String[][] values = {
                    {"Run ID", runId}, {"Term ID", String.valueOf(termId)},
                    {"Phase", phaseOne ? "PHASE_1" : "PHASE_2"},
                    {"Shuffle Seed", String.valueOf(shuffleSeed)},
                    {"Started At", startedAt.toString()},
                    {"Completed At", completedAt == null ? "" : completedAt.toString()},
                    {"Iterations", String.valueOf(iterations)}, {"Batches Processed", String.valueOf(batchCount)},
                    {"Allocations Simulated", String.valueOf(allocations)}, {"Final Status", status},
                    {"Failure Reason", failure == null ? "" : failure}
            };
            for (int i = 0; i < values.length; i++) {
                Row row = metadata.getRow(i);
                if (row == null) row = metadata.createRow(i);
                cell(row, 0, values[i][0]);
                cell(row, 1, values[i][1]);
            }
        }

        private void flush(Path destination) throws IOException {
            Path writing = destination.resolveSibling(destination.getFileName() + ".writing");
            try (OutputStream out = Files.newOutputStream(writing)) {
                workbook.write(out);
            }
            moveIntoPlace(writing, destination);
        }

        private void moveIntoPlace(Path source, Path destination) throws IOException {
            try {
                Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        private void ensureOpen() {
            if (closed) throw new IllegalStateException("Audit workbook is closed.");
        }

        @Override
        public synchronized void close() throws IOException {
            if (!closed) {
                closed = true;
                workbook.close();
            }
        }
    }

    public void updatePersistenceResult(String runId, AllocationResult result, boolean committed,
                                        String failureReason) throws IOException {
        Path path = findWorkbook(runId);
        Path writing = path.resolveSibling(path.getFileName() + ".writing");
        try (InputStream in = Files.newInputStream(path); Workbook existing = new XSSFWorkbook(in)) {
            Sheet metadata = existing.getSheet("Run Metadata");
            if (metadata == null) throw new IOException("Run metadata sheet was not found in the workbook.");
            setMetadataValue(metadata, 5, Instant.now().toString());
            setMetadataValue(metadata, 9, committed ? "COMMITTED" : "PERSISTENCE_FAILED");
            setMetadataValue(metadata, 10, failureReason == null ? "" : failureReason);
            try (OutputStream out = Files.newOutputStream(writing)) {
                existing.write(out);
            }
        } catch (IOException failure) {
            Files.deleteIfExists(writing);
            throw failure;
        }
        try {
            Files.move(writing, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(writing, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void setMetadataValue(Sheet metadata, int rowIndex, String value) {
        Row row = metadata.getRow(rowIndex);
        if (row == null) row = metadata.createRow(rowIndex);
        cell(row, 1, value);
    }

    private static void headers(Sheet sheet, String... values) {
        Row row = sheet.createRow(0);
        for (int i = 0; i < values.length; i++) cell(row, i, values[i]);
        sheet.createFreezePane(0, 1);
    }

    private static void cell(Row row, int index, Object value) {
        if (value == null) return;
        var cell = row.getCell(index) == null ? row.createCell(index) : row.getCell(index);
        if (value instanceof Number number) cell.setCellValue(number.doubleValue());
        else if (value instanceof Boolean bool) cell.setCellValue(bool);
        else cell.setCellValue(value.toString());
    }
}
