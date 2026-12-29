package com.ecampus.dto;

import java.util.List;

/**
 * Top-level printable schedule DTO containing Slot-Wise and Batch-Wise views for a term.
 */
public record PrintableSlotScheduleDTO(
        Long termId,
        String termDisplayName,
        String generatedAt,
        int totalAssignedSlots,
        int totalCourseSections,
        int totalBatches,
        List<SlotGroup> slotGroups,
        List<BatchGroup> batchGroups
) {
    public record BatchChip(
            Long bchid,
            String bchname,
            String prgname,
            String tcaSection,
            String courseCategory,
            String typeCode,
            Integer semNo
    ) {}

    public record SlotCourseEntry(
            Long tcrid,
            String courseCode,
            String courseTitle,
            String offeredSection,
            Long slot,
            Long facultyId,
            String facultyName,
            String roomNo,
            List<BatchChip> batches
    ) {}

    public record SlotGroup(
            Long slot,
            String slotLabel,
            List<SlotCourseEntry> courses
    ) {}

    public record BatchCourseEntry(
            Long slot,
            String slotLabel,
            Long tcrid,
            String courseCode,
            String courseTitle,
            String courseCategory,
            String typeCode,
            Integer semNo,
            String offeredSection,
            String tcaSection,
            Long facultyId,
            String facultyName,
            String roomNo
    ) {}

    public record BatchGroup(
            Long bchid,
            String bchname,
            String prgname,
            String displayLabel,
            List<BatchCourseEntry> entries
    ) {}
}
