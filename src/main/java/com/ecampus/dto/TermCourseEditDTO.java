package com.ecampus.dto;

import java.util.List;

public record TermCourseEditDTO(
        Long tcrid,
        Long tcrcrsid,
        String crscode,
        String crstitle,
        String credithours,
        Long tcrmarks,
        String crstype,
        List<SectionItem> sections
) {
    public record SectionItem(
            Long tcsid,
            String section,
            Long slot,
            Long tcrfacultyid,
            String facultyName,
            String roomNo
    ) {}
}
