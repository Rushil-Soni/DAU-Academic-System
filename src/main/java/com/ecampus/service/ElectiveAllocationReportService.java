package com.ecampus.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import com.ecampus.dto.ElectiveAllocationDTO.AllocationRow;
import com.ecampus.dto.ElectiveAllocationDTO.AllocationRunPreview;
import com.ecampus.dto.ElectiveAllocationDTO.AuditLogRow;
import com.ecampus.dto.ElectiveAllocationDTO.SeatSummaryRow;

@Service
public class ElectiveAllocationReportService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public byte[] buildPreviewWorkbookBytes(AllocationRunPreview preview) throws IOException {
        try (Workbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {

            CellStyle headerStyle = createHeaderStyle(workbook);

            writeStudentAllocationsSheet(workbook, headerStyle, preview.allocations(), true);
            writeRemainingSeatsSheet(workbook, headerStyle, preview.seatSummaries());
            writeAuditLogSheet(workbook, headerStyle, preview.auditLogs());
            writeRunSummarySheet(workbook, headerStyle, preview);

            workbook.write(out);
            return out.toByteArray();
        }
    }

    public byte[] buildCommittedWorkbookBytes(
            Long termId,
            String termLabel,
            List<AllocationRow> allocations,
            List<SeatSummaryRow> seats) throws IOException {
        try (Workbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {

            CellStyle headerStyle = createHeaderStyle(workbook);

            writeStudentAllocationsSheet(workbook, headerStyle, allocations, false);
            writeRemainingSeatsSheet(workbook, headerStyle, seats);

            Sheet meta = workbook.createSheet("Export Info");
            writeHeaderRow(meta, headerStyle, new String[]{"Field", "Value"});
            Object[][] rows = {
                    {"Term", termLabel + " (ID: " + termId + ")"},
                    {"Status", "COMMITTED DATABASE RECORDS"},
                    {"Total Allocations", allocations.size()},
                    {"Exported At", LocalDateTime.now().format(TS_FMT)}
            };
            for (int i = 0; i < rows.length; i++) {
                Row row = meta.createRow(i + 1);
                setCell(row, 0, rows[i][0]);
                setCell(row, 1, rows[i][1]);
            }
            autoSizeColumns(meta, 2);

            workbook.write(out);
            return out.toByteArray();
        }
    }

    private void writeStudentAllocationsSheet(
            Workbook wb, CellStyle headerStyle, List<AllocationRow> allocations, boolean includeIterationDetails) {
        Sheet sheet = wb.createSheet("Student Allocations");
        String[] headers = includeIterationDetails
                ? new String[]{
                        "Student Inst ID", "SID", "Student Name", "Batch",
                        "Elective Type (ETYPE)", "Course Code (CNO)", "Course Name",
                        "Slot", "Phase", "Iteration", "Preference Index"
                }
                : new String[]{
                        "Student Inst ID", "SID", "Student Name", "Batch",
                        "Elective Type (ETYPE)", "Course Code (CNO)", "Course Name",
                        "Slot", "Phase"
                };
        writeHeaderRow(sheet, headerStyle, headers);

        int r = 1;
        for (AllocationRow row : allocations) {
            Row excelRow = sheet.createRow(r++);
            setCell(excelRow, 0, row.studentInstId());
            setCell(excelRow, 1, row.studentId());
            setCell(excelRow, 2, row.studentName());
            setCell(excelRow, 3, row.batchLabel());
            setCell(excelRow, 4, row.electiveType());
            setCell(excelRow, 5, row.courseCode());
            setCell(excelRow, 6, row.courseName());
            setCell(excelRow, 7, row.slot());
            setCell(excelRow, 8, row.phaseTag());
            if (includeIterationDetails) {
                setCell(excelRow, 9, row.iteration());
                setCell(excelRow, 10, row.preferenceIndex());
            }
        }
        autoSizeColumns(sheet, headers.length);
    }

    private void writeRemainingSeatsSheet(Workbook wb, CellStyle headerStyle, List<SeatSummaryRow> seats) {
        Sheet sheet = wb.createSheet("Remaining Seats");
        String[] headers = {
                "Course Code (CNO)", "Course Name", "Batch", "Elective Type",
                "Slot", "Total Seats", "Booked Before", "Allocated Now", "Remaining Seats"
        };
        writeHeaderRow(sheet, headerStyle, headers);

        int r = 1;
        for (SeatSummaryRow seat : seats) {
            Row excelRow = sheet.createRow(r++);
            setCell(excelRow, 0, seat.courseCode());
            setCell(excelRow, 1, seat.courseName());
            setCell(excelRow, 2, seat.batchLabel());
            setCell(excelRow, 3, seat.electiveType());
            setCell(excelRow, 4, seat.slot());
            setCell(excelRow, 5, seat.totalSeats());
            setCell(excelRow, 6, seat.bookedBefore());
            setCell(excelRow, 7, seat.allocatedNow());
            setCell(excelRow, 8, seat.remainingSeats());
        }
        autoSizeColumns(sheet, headers.length);
    }

    private void writeAuditLogSheet(Workbook wb, CellStyle headerStyle, List<AuditLogRow> auditLogs) {
        Sheet sheet = wb.createSheet("Iteration Audit Log");
        String[] headers = {
                "Iteration", "Batch", "Student Inst ID", "Course Code", "Elective Type",
                "Slot", "Pref Index", "Priority Before", "Priority After",
                "Cumulative Before", "Cumulative After", "Outcome", "Reason"
        };
        writeHeaderRow(sheet, headerStyle, headers);

        int r = 1;
        for (AuditLogRow log : auditLogs) {
            Row excelRow = sheet.createRow(r++);
            setCell(excelRow, 0, log.iteration());
            setCell(excelRow, 1, log.batchLabel());
            setCell(excelRow, 2, log.studentInstId());
            setCell(excelRow, 3, log.courseCode());
            setCell(excelRow, 4, log.electiveType());
            setCell(excelRow, 5, log.slot());
            setCell(excelRow, 6, log.preferenceIndex());
            setCell(excelRow, 7, log.priorityBefore());
            setCell(excelRow, 8, log.priorityAfter());
            setCell(excelRow, 9, log.cumulativeBefore());
            setCell(excelRow, 10, log.cumulativeAfter());
            setCell(excelRow, 11, log.outcome());
            setCell(excelRow, 12, log.reason());
        }
        autoSizeColumns(sheet, headers.length);
    }

    private void writeRunSummarySheet(Workbook wb, CellStyle headerStyle, AllocationRunPreview preview) {
        Sheet sheet = wb.createSheet("Run Summary");
        writeHeaderRow(sheet, headerStyle, new String[]{"Field", "Value"});

        Object[][] meta = {
                {"Run ID", preview.runId()},
                {"Term", preview.termLabel() + " (ID: " + preview.termId() + ")"},
                {"Phase", preview.phaseLabel()},
                {"Status", preview.committed() ? "COMMITTED TO DATABASE" : "PREVIEW ONLY (NOT YET COMMITTED)"},
                {"Shuffle Seed", preview.shuffleSeed()},
                {"Iterations", preview.iterations()},
                {"Generated At", preview.generatedAt().format(TS_FMT)},
                {"Total Allocations", preview.allocations().size()},
                {"Warnings", preview.warnings().isEmpty() ? "None" : String.join("; ", preview.warnings())}
        };
        for (int i = 0; i < meta.length; i++) {
            Row row = sheet.createRow(i + 1);
            setCell(row, 0, meta[i][0]);
            setCell(row, 1, meta[i][1]);
        }
        autoSizeColumns(sheet, 2);
    }

    private CellStyle createHeaderStyle(Workbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return style;
    }

    private void writeHeaderRow(Sheet sheet, CellStyle style, String[] headers) {
        Row header = sheet.createRow(0);
        for (int i = 0; i < headers.length; i++) {
            Cell cell = header.createCell(i);
            cell.setCellValue(headers[i]);
            cell.setCellStyle(style);
        }
        sheet.createFreezePane(0, 1);
    }

    private void setCell(Row row, int col, Object value) {
        Cell cell = row.createCell(col);
        if (value == null) {
            cell.setCellValue("");
        } else if (value instanceof Number num) {
            cell.setCellValue(num.doubleValue());
        } else {
            cell.setCellValue(value.toString());
        }
    }

    private void autoSizeColumns(Sheet sheet, int count) {
        for (int i = 0; i < count; i++) {
            sheet.autoSizeColumn(i);
        }
    }
}