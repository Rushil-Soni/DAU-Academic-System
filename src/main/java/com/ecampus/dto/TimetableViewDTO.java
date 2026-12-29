package com.ecampus.dto;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * Consolidated page/grid DTO for Term Weekly Slot Timetable management and printable grid.
 */
public record TimetableViewDTO(
        Long termId,
        String termDisplayName,
        Long filterBatchId,
        String filterBatchLabel,
        String generatedAt,
        List<BatchOption> batchOptions,
        List<EntryRow> entries,
        List<DayColumn> dayColumns,
        List<TimeBandRow> timeBandRows,
        List<Long> unscheduledAssignedSlots,
        List<Long> unusedTimetableSlots,
        List<String> overlapWarnings
) {
    public record BatchOption(Long bchid, String label) {}

    public record EntryRow(
            Long ttId,
            Long trmid,
            Short dayOfWeek,
            String dayName,
            LocalTime startTime,
            LocalTime endTime,
            String timeRangeLabel,
            Long slot,
            int courseSectionCount
    ) {}

    public record DayColumn(Short dayOfWeek, String dayName, String shortName) {}

    public record CourseChip(
            Long tcrid,
            String courseCode,
            String courseTitle,
            String offeredSection,
            String facultyName,
            String roomNo,
            String batchSummary
    ) {}

    public record GridCell(
            Long ttId,
            Long slot,
            List<CourseChip> courses
    ) {}

    public record TimeBandRow(
            String timeRangeLabel,
            LocalTime startTime,
            LocalTime endTime,
            Map<Short, GridCell> cellsByDay
    ) {}
}
