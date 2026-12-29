package com.ecampus.dto;

import java.util.List;

/**
 * Aggregated slot validation report for a selected term across Checks 1-4.
 */
public record SlotValidationReportDTO(
        Long termId,
        String termDisplayName,
        int totalTermCourses,
        int totalSectionEntries,
        int distinctSlotsUsed,
        boolean check1Passed,
        boolean check2Passed,
        boolean check3Passed,
        boolean check4Passed,
        boolean overallValid,
        int errorCount,
        int warningCount,
        List<Issue> check1Issues,
        List<Issue> check2Issues,
        List<Issue> check3Issues,
        List<Issue> check4Issues,
        List<SectionRow> sectionAssignments
) {
    /**
     * Single validation error or warning produced by Checks 1-4.
     */
    public record Issue(
            String ruleCode,
            String severity,
            Long termId,
            Long tcrid,
            Long bchid,
            Long slot,
            String section,
            Long facultyId,
            String facultyName,
            String courseCode,
            String courseTitle,
            String scopeLabel,
            String message,
            List<Long> involvedTcrIds
    ) {}

    /**
     * Row from ec2.termcourses_sections enriched with course, faculty & room info.
     */
    public record SectionRow(
            Long tcsid,
            Long tcrid,
            String courseCode,
            String courseTitle,
            String courseType,
            String section,
            Long slot,
            Long facultyId,
            String facultyName,
            String roomNo
    ) {}
}
