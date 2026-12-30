package com.ecampus.service;

import com.ecampus.dto.PrintableSlotScheduleDTO;
import com.ecampus.dto.PrintableSlotScheduleDTO.BatchChip;
import com.ecampus.dto.PrintableSlotScheduleDTO.BatchCourseEntry;
import com.ecampus.dto.PrintableSlotScheduleDTO.BatchGroup;
import com.ecampus.dto.PrintableSlotScheduleDTO.SlotCourseEntry;
import com.ecampus.dto.PrintableSlotScheduleDTO.SlotGroup;
import com.ecampus.dto.SlotValidationReportDTO;
import com.ecampus.dto.SlotValidationReportDTO.Issue;
import com.ecampus.dto.SlotValidationReportDTO.SectionRow;
import com.ecampus.dto.TermViewDTO;
import com.ecampus.repository.TermCoursesSectionsRepository;
import com.ecampus.repository.TermsRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Generates term-scoped Slot Validation Reports (Checks 1-4) and Printable Slot Schedules:
 *   Check 1: TermCourse presence, non-null slot, exclusive 'X' vs 'A'/'B'... in termcourses_sections
 *            AND termcourseavailablefor, plus termcourseavailablefor.section compatibility
 *   Check 2: Per-batch CORE slot conflict check honoring termcourseavailablefor.section and 'X' overlap rules
 *   Check 3: Faculty slot conflicts (strictly ec2.termcourses_sections.tcrfacultyid) + Same-slot Room conflicts (room_no)
 *   Check 4: Previous-semester vs Sem+2 CORE conflict check (unrestricted sem vs tca.section-filtered sem+2)
 */
@Service
public class SlotValidationService {

    public static final String SEVERITY_ERROR = "ERROR";
    public static final String SEVERITY_WARNING = "WARNING";

    @Autowired
    private TermCoursesSectionsRepository termCoursesSectionsRepo;

    @Autowired
    private TermsRepository termsRepo;

    private record TermCourseRow(Long tcrid, String courseCode, String courseTitle, String courseType) {}

    private record AvailabilitySectionRow(Long tcaid, Long tcrid, String courseCode, String courseTitle,
                                          Long bchid, String batchName, String section) {}

    private record BatchCoreSectionRow(Long bchid, String bchname, Long prgid, String prgname,
                                       Long schemeId, Long splid, Integer semNo,
                                       Long tcrid, Long crsid, String courseCode, String courseTitle,
                                       Long ctpid, String ctpcode, String crscat,
                                       String section, Long slot) {}

    /**
     * Returns all terms joined with academic years ordered newest first for the report selector.
     */
    public List<TermViewDTO> getAllTermOptions() {
        List<Object[]> rawTerms = termsRepo.getAllTermsDetailsRaw();
        List<TermViewDTO> options = new ArrayList<>();
        for (Object[] row : rawTerms) {
            Long trmid = asLong(row[0]);
            String trmname = asStr(row[1]);
            String ayrname = asStr(row[2]);
            Date starts = row.length > 3 && row[3] instanceof Date d ? d : null;
            Date ends = row.length > 4 && row[4] instanceof Date d ? d : null;
            if (trmid != null) {
                options.add(new TermViewDTO(trmid, trmname, ayrname, starts, ends));
            }
        }
        return options;
    }

    /**
     * Runs Checks 1-4 for the selected term and builds the consolidated report DTO.
     */
    public SlotValidationReportDTO generateValidationReport(Long termId) {
        if (termId == null) {
            throw new IllegalArgumentException("Term ID is required to generate slot validation report.");
        }

        String termDisplayName = resolveTermDisplayName(termId);

        List<TermCourseRow> termCourses = loadTermCourses(termId);
        List<SectionRow> allSectionRows = loadSectionRows(termId);
        List<AvailabilitySectionRow> availabilityRows = loadAvailabilityRows(termId);
        List<BatchCoreSectionRow> batchCoreRows = loadBatchCoreRows(termId);

        List<Issue> check1Issues = runCheck1(termId, termCourses, allSectionRows, availabilityRows);
        List<Issue> check2Issues = runCheck2(termId, batchCoreRows);
        List<Issue> check3Issues = runCheck3(termId, allSectionRows);
        List<Issue> check4Issues = runCheck4(termId, batchCoreRows, allSectionRows);

        List<Issue> allIssues = new ArrayList<>();
        allIssues.addAll(check1Issues);
        allIssues.addAll(check2Issues);
        allIssues.addAll(check3Issues);
        allIssues.addAll(check4Issues);

        int errorCount = (int) allIssues.stream().filter(i -> SEVERITY_ERROR.equals(i.severity())).count();
        int warningCount = (int) allIssues.stream().filter(i -> SEVERITY_WARNING.equals(i.severity())).count();
        int distinctSlotsUsed = (int) allSectionRows.stream()
                .map(SectionRow::slot)
                .filter(Objects::nonNull)
                .distinct()
                .count();

        return new SlotValidationReportDTO(
                termId,
                termDisplayName,
                termCourses.size(),
                allSectionRows.size(),
                distinctSlotsUsed,
                hasNoErrors(check1Issues),
                hasNoErrors(check2Issues),
                hasNoErrors(check3Issues),
                hasNoErrors(check4Issues),
                errorCount == 0,
                errorCount,
                warningCount,
                check1Issues,
                check2Issues,
                check3Issues,
                check4Issues,
                allSectionRows
        );
    }

    private List<Issue> runCheck1(
            Long termId,
            List<TermCourseRow> termCourses,
            List<SectionRow> allSectionRows,
            List<AvailabilitySectionRow> availabilityRows) {

        List<Issue> issues = new ArrayList<>();
        Map<Long, List<SectionRow>> sectionsByTcrId = new LinkedHashMap<>();
        for (SectionRow row : allSectionRows) {
            sectionsByTcrId.computeIfAbsent(row.tcrid(), k -> new ArrayList<>()).add(row);
        }

        for (TermCourseRow tc : termCourses) {
            List<SectionRow> rows = sectionsByTcrId.getOrDefault(tc.tcrid(), Collections.emptyList());

            // Case 1A: Missing from ec2.termcourses_sections
            if (rows.isEmpty()) {
                issues.add(new Issue(
                        "CHECK_1_MISSING_SECTION_ENTRY", SEVERITY_ERROR, termId,
                        tc.tcrid(), null, null, null, null, null,
                        tc.courseCode(), tc.courseTitle(),
                        tc.courseCode() + " - " + tc.courseTitle(),
                        "Course " + tc.courseCode() + " (" + tc.courseTitle()
                                + ", tcrid=" + tc.tcrid() + ") has no entry in termcourses_sections.",
                        List.of(tc.tcrid())
                ));
                continue;
            }

            // Case 1B: One or more sections have slot == null
            List<String> nullSlotSections = rows.stream()
                    .filter(r -> r.slot() == null)
                    .map(r -> normalizeSection(r.section()))
                    .sorted()
                    .toList();
            if (!nullSlotSections.isEmpty()) {
                issues.add(new Issue(
                        "CHECK_1_NULL_SLOT", SEVERITY_ERROR, termId,
                        tc.tcrid(), null, null, String.join(", ", nullSlotSections), null, null,
                        tc.courseCode(), tc.courseTitle(),
                        tc.courseCode() + " - " + tc.courseTitle(),
                        "Course " + tc.courseCode() + " has NULL slot in termcourses_sections for section(s): "
                                + String.join(", ", nullSlotSections) + ".",
                        List.of(tc.tcrid())
                ));
            }

            // Case 1C: 'X' and named sections ('A', 'B', ...) must not coexist on the same tcrid
            Set<String> sectionCodes = new TreeSet<>();
            for (SectionRow r : rows) {
                sectionCodes.add(normalizeSection(r.section()));
            }
            if (sectionCodes.contains("X") && sectionCodes.size() > 1) {
                List<String> otherSections = sectionCodes.stream().filter(s -> !"X".equals(s)).toList();
                issues.add(new Issue(
                        "CHECK_1_MIXED_X_AND_SECTIONS", SEVERITY_ERROR, termId,
                        tc.tcrid(), null, null, String.join(", ", sectionCodes), null, null,
                        tc.courseCode(), tc.courseTitle(),
                        tc.courseCode() + " - " + tc.courseTitle(),
                        "Invalid section configuration for " + tc.courseCode() + " (tcrid=" + tc.tcrid()
                                + "): unsectioned 'X' cannot coexist with section(s) ["
                                + String.join(", ", otherSections) + "].",
                        List.of(tc.tcrid())
                ));
            }
        }

        // Case 1D: Compatibility between termcourseavailablefor.section and termcourses_sections.section
        // + Case 1E: Per-(tcrid, bchid) exclusivity between 'X' and named sections ('A', 'B', ...) in termcourseavailablefor
        record TcaBatchCourseKey(Long tcrid, Long bchid) {}
        Map<TcaBatchCourseKey, List<AvailabilitySectionRow>> tcaByCourseAndBatch = new LinkedHashMap<>();

        for (AvailabilitySectionRow tca : availabilityRows) {
            String reqSec = normalizeSectionOrDefaultX(tca.section());
            if (tca.bchid() != null) {
                tcaByCourseAndBatch
                        .computeIfAbsent(new TcaBatchCourseKey(tca.tcrid(), tca.bchid()), k -> new ArrayList<>())
                        .add(tca);
            }

            if ("X".equals(reqSec)) {
                continue;
            }

            List<SectionRow> rows = sectionsByTcrId.getOrDefault(tca.tcrid(), Collections.emptyList());
            Set<String> availableSecs = new TreeSet<>();
            for (SectionRow r : rows) {
                availableSecs.add(normalizeSection(r.section()));
            }
            if (!availableSecs.contains(reqSec)) {
                String batchDesc = tca.batchName() != null
                        ? tca.batchName() + " (bchid=" + tca.bchid() + ")"
                        : (tca.bchid() != null ? "Batch#" + tca.bchid() : "Unassigned Batch");
                issues.add(new Issue(
                        "CHECK_1_TCA_SECTION_MISMATCH", SEVERITY_ERROR, termId,
                        tca.tcrid(), tca.bchid(), null, reqSec, null, null,
                        tca.courseCode(), tca.courseTitle(),
                        batchDesc + " | " + tca.courseCode(),
                        "Incompatible section in termcourseavailablefor (tcaid=" + tca.tcaid()
                                + ", " + batchDesc + "): requires section '" + reqSec + "' for " + tca.courseCode()
                                + ", but termcourses_sections only has ["
                                + (availableSecs.isEmpty() ? "NONE" : String.join(", ", availableSecs)) + "].",
                        List.of(tca.tcrid())
                ));
            }
        }

        // Case 1E: A batch cannot have both 'X' and specific named section(s) ('A', 'B', ...) for the same tcrid
        for (Map.Entry<TcaBatchCourseKey, List<AvailabilitySectionRow>> entry : tcaByCourseAndBatch.entrySet()) {
            List<AvailabilitySectionRow> batchCourseRows = entry.getValue();
            if (batchCourseRows.size() <= 1) {
                continue;
            }
            Set<String> tcaSecCodes = new TreeSet<>();
            for (AvailabilitySectionRow r : batchCourseRows) {
                tcaSecCodes.add(normalizeSectionOrDefaultX(r.section()));
            }
            if (tcaSecCodes.contains("X") && tcaSecCodes.size() > 1) {
                AvailabilitySectionRow sample = batchCourseRows.get(0);
                List<String> otherSecs = tcaSecCodes.stream().filter(s -> !"X".equals(s)).toList();
                List<String> tcaIds = batchCourseRows.stream().map(r -> String.valueOf(r.tcaid())).toList();
                String batchDesc = sample.batchName() != null
                        ? sample.batchName() + " (bchid=" + sample.bchid() + ")"
                        : "Batch#" + sample.bchid();
                issues.add(new Issue(
                        "CHECK_1_TCA_MIXED_X_AND_SECTIONS", SEVERITY_ERROR, termId,
                        sample.tcrid(), sample.bchid(), null, String.join(", ", tcaSecCodes), null, null,
                        sample.courseCode(), sample.courseTitle(),
                        batchDesc + " | " + sample.courseCode(),
                        "Invalid section entries in termcourseavailablefor for " + sample.courseCode()
                                + " (tcrid=" + sample.tcrid() + ", " + batchDesc + ", tcaids=["
                                + String.join(", ", tcaIds) + "]): unsectioned 'X' cannot coexist with section(s) ["
                                + String.join(", ", otherSecs) + "].",
                        List.of(sample.tcrid())
                ));
            }
        }

        return issues;
    }

    private List<Issue> runCheck2(Long termId, List<BatchCoreSectionRow> batchCoreRows) {
        List<Issue> issues = new ArrayList<>();
        Map<Long, List<BatchCoreSectionRow>> rowsByBatch = new LinkedHashMap<>();
        for (BatchCoreSectionRow row : batchCoreRows) {
            rowsByBatch.computeIfAbsent(row.bchid(), k -> new ArrayList<>()).add(row);
        }

        for (Map.Entry<Long, List<BatchCoreSectionRow>> batchEntry : rowsByBatch.entrySet()) {
            Long bchid = batchEntry.getKey();
            List<BatchCoreSectionRow> batchRows = batchEntry.getValue();
            String batchLabel = batchRows.get(0).prgname() + " - Batch " + batchRows.get(0).bchname() + " (bchid=" + bchid + ")";

            Map<Long, List<BatchCoreSectionRow>> rowsBySlot = new TreeMap<>();
            for (BatchCoreSectionRow r : batchRows) {
                rowsBySlot.computeIfAbsent(r.slot(), k -> new ArrayList<>()).add(r);
            }

            for (Map.Entry<Long, List<BatchCoreSectionRow>> slotEntry : rowsBySlot.entrySet()) {
                Long slot = slotEntry.getKey();
                List<BatchCoreSectionRow> slotRows = slotEntry.getValue();
                if (slotRows.size() < 2) {
                    continue;
                }

                Map<Long, BatchCoreSectionRow> unsectionedByTcr = new LinkedHashMap<>();
                Map<String, Map<Long, BatchCoreSectionRow>> namedBySecThenTcr = new TreeMap<>();
                for (BatchCoreSectionRow r : slotRows) {
                    String sec = normalizeSection(r.section());
                    if ("X".equals(sec)) {
                        unsectionedByTcr.putIfAbsent(r.tcrid(), r);
                    } else {
                        namedBySecThenTcr
                                .computeIfAbsent(sec, k -> new LinkedHashMap<>())
                                .putIfAbsent(r.tcrid(), r);
                    }
                }

                // Case A: Multiple distinct 'X' CORE courses in the same slot
                if (unsectionedByTcr.size() > 1) {
                    List<String> desc = unsectionedByTcr.values().stream()
                            .map(r -> r.courseCode() + " [X]")
                            .toList();
                    String codes = String.join(", ", unsectionedByTcr.values().stream().map(BatchCoreSectionRow::courseCode).toList());
                    issues.add(new Issue(
                            "CHECK_2_BATCH_CORE_CONFLICT", SEVERITY_ERROR, termId,
                            null, bchid, slot, "X", null, null,
                            codes, null, batchLabel,
                            batchLabel + ": Multiple unsectioned ('X') CORE courses in Slot "
                                    + slot + ": " + String.join(", ", desc) + ".",
                            new ArrayList<>(unsectionedByTcr.keySet())
                    ));
                }

                // Case B: Any 'X' CORE course colliding with a named section ('A', 'B', ...) of another CORE course
                if (!unsectionedByTcr.isEmpty() && !namedBySecThenTcr.isEmpty()) {
                    for (BatchCoreSectionRow rX : unsectionedByTcr.values()) {
                        for (Map.Entry<String, Map<Long, BatchCoreSectionRow>> secEntry : namedBySecThenTcr.entrySet()) {
                            String secCode = secEntry.getKey();
                            for (BatchCoreSectionRow rSec : secEntry.getValue().values()) {
                                if (Objects.equals(rX.tcrid(), rSec.tcrid())) {
                                    continue;
                                }
                                issues.add(new Issue(
                                        "CHECK_2_BATCH_CORE_CONFLICT", SEVERITY_ERROR, termId,
                                        null, bchid, slot, secCode, null, null,
                                        rX.courseCode() + " vs " + rSec.courseCode(), null, batchLabel,
                                        batchLabel + ": Unsectioned CORE course " + rX.courseCode()
                                                + " [Section X] conflicts with " + rSec.courseCode()
                                                + " [Section " + secCode + "] in Slot " + slot
                                                + " (Section 'X' applies to all students in the batch).",
                                        List.of(rX.tcrid(), rSec.tcrid())
                                ));
                            }
                        }
                    }
                }

                // Case C: Multiple distinct CORE courses sharing the SAME named section ('A' & 'A', 'B' & 'B', ...)
                for (Map.Entry<String, Map<Long, BatchCoreSectionRow>> secEntry : namedBySecThenTcr.entrySet()) {
                    String secCode = secEntry.getKey();
                    Map<Long, BatchCoreSectionRow> tcrMap = secEntry.getValue();
                    if (tcrMap.size() > 1) {
                        List<String> desc = tcrMap.values().stream()
                                .map(r -> r.courseCode() + " [Sec " + secCode + "]")
                                .toList();
                        String codes = String.join(", ", tcrMap.values().stream().map(BatchCoreSectionRow::courseCode).toList());
                        issues.add(new Issue(
                                "CHECK_2_BATCH_CORE_CONFLICT", SEVERITY_ERROR, termId,
                                null, bchid, slot, secCode, null, null,
                                codes, null, batchLabel,
                                batchLabel + ": Multiple CORE courses assigned to Slot " + slot
                                        + " for Section '" + secCode + "': " + String.join(", ", desc) + ".",
                                new ArrayList<>(tcrMap.keySet())
                        ));
                    }
                }
            }
        }

        return issues;
    }

    private List<Issue> runCheck3(Long termId, List<SectionRow> allSectionRows) {
        List<Issue> issues = new ArrayList<>();
        record FacultySlotKey(Long facultyId, Long slot) {}
        record RoomSlotKey(String normalizedRoom, Long slot) {}

        Map<FacultySlotKey, List<SectionRow>> byFacultyAndSlot = new LinkedHashMap<>();
        Map<RoomSlotKey, List<SectionRow>> byRoomAndSlot = new LinkedHashMap<>();

        for (SectionRow row : allSectionRows) {
            String sec = normalizeSection(row.section());

            if (row.slot() != null && row.roomNo() != null && !row.roomNo().isBlank()) {
                byRoomAndSlot
                        .computeIfAbsent(new RoomSlotKey(normalizeSection(row.roomNo()), row.slot()), k -> new ArrayList<>())
                        .add(row);
            }

            if (row.facultyId() == null || row.facultyId() <= 0) {
                issues.add(new Issue(
                        "CHECK_3_FACULTY_NOT_ASSIGNED", SEVERITY_WARNING, termId,
                        row.tcrid(), null, row.slot(), sec, null, null,
                        row.courseCode(), row.courseTitle(),
                        row.courseCode() + " [Sec " + sec + "]",
                        "Course " + row.courseCode() + " [Section " + sec
                                + "] has no faculty assigned in termcourses_sections (tcrfacultyid is null/0).",
                        List.of(row.tcrid())
                ));
                continue;
            }

            if (row.slot() == null) {
                continue;
            }

            byFacultyAndSlot
                    .computeIfAbsent(new FacultySlotKey(row.facultyId(), row.slot()), k -> new ArrayList<>())
                    .add(row);
        }

        for (Map.Entry<FacultySlotKey, List<SectionRow>> entry : byFacultyAndSlot.entrySet()) {
            List<SectionRow> rows = entry.getValue();
            if (rows.size() <= 1) {
                continue;
            }

            Long facultyId = entry.getKey().facultyId();
            Long slot = entry.getKey().slot();
            String facultyName = rows.get(0).facultyName() != null && !rows.get(0).facultyName().isBlank()
                    ? rows.get(0).facultyName()
                    : "Faculty#" + facultyId;

            List<String> offerings = rows.stream()
                    .map(r -> r.courseCode() + " [Sec " + normalizeSection(r.section()) + "]")
                    .toList();

            issues.add(new Issue(
                    "CHECK_3_FACULTY_SLOT_CONFLICT", SEVERITY_ERROR, termId,
                    null, null, slot, null, facultyId, facultyName,
                    String.join(", ", offerings), null, facultyName,
                    "Faculty " + facultyName + " (uid=" + facultyId + ") has multiple sections assigned in Slot "
                            + slot + ": " + String.join(", ", offerings) + ".",
                    rows.stream().map(SectionRow::tcrid).distinct().toList()
            ));
        }

        for (Map.Entry<RoomSlotKey, List<SectionRow>> entry : byRoomAndSlot.entrySet()) {
            List<SectionRow> rows = entry.getValue();
            if (rows.size() <= 1) {
                continue;
            }

            String roomLabel = rows.get(0).roomNo() != null ? rows.get(0).roomNo().trim() : entry.getKey().normalizedRoom();
            Long slot = entry.getKey().slot();
            List<String> offerings = rows.stream()
                    .map(r -> r.courseCode() + " [Sec " + normalizeSection(r.section()) + "]")
                    .toList();

            issues.add(new Issue(
                    "CHECK_3_ROOM_SLOT_CONFLICT", SEVERITY_ERROR, termId,
                    null, null, slot, null, null, null,
                    String.join(", ", offerings), null, "Room " + roomLabel,
                    "Room " + roomLabel + " is assigned to multiple course sections in Slot "
                            + slot + ": " + String.join(", ", offerings) + ".",
                    rows.stream().map(SectionRow::tcrid).distinct().toList()
            ));
        }

        return issues;
    }

    private List<Issue> runCheck4(
            Long termId,
            List<BatchCoreSectionRow> batchCoreRows,
            List<SectionRow> allSectionRows) {

        List<Issue> issues = new ArrayList<>();
        List<BatchCoreSectionRow> rowsWithSem = batchCoreRows.stream()
                .filter(r -> r.semNo() != null)
                .toList();
        if (rowsWithSem.isEmpty()) {
            return issues;
        }

        Map<Long, List<SectionRow>> allSectionsByTcrId = new LinkedHashMap<>();
        for (SectionRow row : allSectionRows) {
            if (row.slot() != null) {
                allSectionsByTcrId.computeIfAbsent(row.tcrid(), k -> new ArrayList<>()).add(row);
            }
        }

        record ProgSchemeKey(Long prgid, Long schemeId) {}
        record ConflictDedupKey(Long prgid, Long schemeId, Long targetSplId, Integer semNo, Integer nextSemNo, Long prevTcrId) {}

        Map<ProgSchemeKey, List<BatchCoreSectionRow>> rowsByProgScheme = new LinkedHashMap<>();
        for (BatchCoreSectionRow r : rowsWithSem) {
            rowsByProgScheme.computeIfAbsent(new ProgSchemeKey(r.prgid(), r.schemeId()), k -> new ArrayList<>()).add(r);
        }

        Set<ConflictDedupKey> reportedConflicts = new HashSet<>();

        for (Map.Entry<ProgSchemeKey, List<BatchCoreSectionRow>> psEntry : rowsByProgScheme.entrySet()) {
            Long prgid = psEntry.getKey().prgid();
            Long schemeId = psEntry.getKey().schemeId();
            List<BatchCoreSectionRow> psRows = psEntry.getValue();
            String prgName = psRows.get(0).prgname();

            List<Long> specificSplIds = psRows.stream()
                    .map(BatchCoreSectionRow::splid)
                    .filter(s -> s != null && s != 0L)
                    .distinct()
                    .toList();
            List<Long> targetSplIds = !specificSplIds.isEmpty() ? specificSplIds : List.of(0L);

            for (Long targetSplId : targetSplIds) {
                List<BatchCoreSectionRow> scopedRows = psRows.stream()
                        .filter(r -> r.splid() == null || r.splid() == 0L || Objects.equals(r.splid(), targetSplId))
                        .toList();

                Map<Integer, List<BatchCoreSectionRow>> rowsBySemNo = new TreeMap<>();
                for (BatchCoreSectionRow r : scopedRows) {
                    rowsBySemNo.computeIfAbsent(r.semNo(), k -> new ArrayList<>()).add(r);
                }

                for (Integer semNo : rowsBySemNo.keySet()) {
                    Integer nextSemNo = semNo + 2;
                    List<BatchCoreSectionRow> nextSemRows = rowsBySemNo.get(nextSemNo);
                    if (nextSemRows == null || nextSemRows.isEmpty()) {
                        continue;
                    }

                    List<BatchCoreSectionRow> prevSemRows = rowsBySemNo.get(semNo);
                    Map<Long, BatchCoreSectionRow> prevSampleByTcrId = new LinkedHashMap<>();
                    for (BatchCoreSectionRow pr : prevSemRows) {
                        prevSampleByTcrId.putIfAbsent(pr.tcrid(), pr);
                    }

                    for (Map.Entry<Long, BatchCoreSectionRow> prevEntry : prevSampleByTcrId.entrySet()) {
                        Long prevTcrId = prevEntry.getKey();
                        BatchCoreSectionRow prevSample = prevEntry.getValue();

                        ConflictDedupKey dedupKey = new ConflictDedupKey(
                                prgid, schemeId, targetSplId, semNo, nextSemNo, prevTcrId);
                        if (reportedConflicts.contains(dedupKey)) {
                            continue;
                        }

                        List<SectionRow> unrestrictedPrevRows =
                                allSectionsByTcrId.getOrDefault(prevTcrId, Collections.emptyList());
                        if (unrestrictedPrevRows.isEmpty()) {
                            continue;
                        }

                        Map<String, Long> prevSectionToSlot = new TreeMap<>();
                        for (SectionRow r : unrestrictedPrevRows) {
                            prevSectionToSlot.putIfAbsent(normalizeSection(r.section()), r.slot());
                        }

                        Map<Long, Set<String>> nextSlotToCourses = new TreeMap<>();
                        for (BatchCoreSectionRow nr : nextSemRows) {
                            if (Objects.equals(nr.tcrid(), prevTcrId)) {
                                continue;
                            }
                            nextSlotToCourses
                                    .computeIfAbsent(nr.slot(), k -> new TreeSet<>())
                                    .add(nr.courseCode() + " [Sec " + normalizeSection(nr.section()) + "]");
                        }

                        Set<Long> nextOccupiedSlots = nextSlotToCourses.keySet();
                        boolean hasFreeSection = prevSectionToSlot.values().stream()
                                .anyMatch(slot -> !nextOccupiedSlots.contains(slot));

                        if (!hasFreeSection) {
                            reportedConflicts.add(dedupKey);
                            List<String> conflictDetails = new ArrayList<>();
                            Set<Long> blockingTcrIds = new LinkedHashSet<>();
                            blockingTcrIds.add(prevTcrId);

                            for (Map.Entry<String, Long> secSlot : prevSectionToSlot.entrySet()) {
                                String sec = secSlot.getKey();
                                Long slot = secSlot.getValue();
                                Set<String> blockers = nextSlotToCourses.getOrDefault(slot, Collections.emptySet());
                                conflictDetails.add("Sec " + sec + " (Slot " + slot + ") clashes with "
                                        + String.join(" & ", blockers));
                                for (BatchCoreSectionRow nr : nextSemRows) {
                                    if (Objects.equals(nr.slot(), slot) && !Objects.equals(nr.tcrid(), prevTcrId)) {
                                        blockingTcrIds.add(nr.tcrid());
                                    }
                                }
                            }

                            String splLabel = (targetSplId != null && targetSplId > 0)
                                    ? ", Spl " + targetSplId
                                    : "";
                            issues.add(new Issue(
                                    "CHECK_4_PREV_SEM_CORE_CONFLICT", SEVERITY_ERROR, termId,
                                    prevTcrId, null, null, null, null, null,
                                    prevSample.courseCode(), prevSample.courseTitle(),
                                    prgName + " (Sem " + semNo + " vs Sem " + nextSemNo + splLabel + ")",
                                    prgName + " (Scheme " + schemeId + splLabel + "): Sem " + semNo
                                            + " CORE course " + prevSample.courseCode()
                                            + " has NO conflict-free section against Sem " + nextSemNo
                                            + " CORE courses — " + String.join("; ", conflictDetails) + ".",
                                    new ArrayList<>(blockingTcrIds)
                            ));
                        }
                    }
                }
            }
        }

        return issues;
    }

    /**
     * Builds a print-ready Slot-Wise and Batch-Wise schedule for the selected term.
     */
    public PrintableSlotScheduleDTO generatePrintableSlotSchedule(Long termId) {
        if (termId == null) {
            throw new IllegalArgumentException("Term ID is required to generate printable slot schedule.");
        }

        String termDisplayName = resolveTermDisplayName(termId);
        List<Object[]> rawRows = termCoursesSectionsRepo.findPrintableSlotScheduleRowsByTermId(termId);

        Map<Long, SlotGroup> slotGroupMap = new TreeMap<>();
        Map<String, SlotCourseEntry> slotCourseEntryMap = new LinkedHashMap<>();
        Map<String, Set<String>> seenBatchChipPerEntry = new HashMap<>();

        Map<Long, BatchGroup> batchGroupMap = new LinkedHashMap<>();
        Map<String, Set<String>> seenCoursePerBatch = new HashMap<>();

        Set<Long> assignedSlots = new TreeSet<>();
        Set<String> distinctCourseSections = new LinkedHashSet<>();

        for (Object[] r : rawRows) {
            Long slot = asLong(r[0]);
            Long tcrid = asLong(r[1]);
            String crscode = asStr(r[2]);
            String crstitle = asStr(r[3]);
            String crstype = asStr(r[4]);
            String offeredSection = asStr(r[5]);
            Long facultyId = asLong(r[6]);
            String facultyName = asStr(r[7]);
            Long bchid = asLong(r[8]);
            String bchname = asStr(r[9]);
            String prgname = asStr(r[10]);
            String tcaSection = asStr(r[11]);
            String courseCategory = asStr(r[12]);
            String typeCode = asStr(r[13]);
            Integer semNo = asInt(r[14]);
            String roomNo = r.length > 16 ? asStr(r[16]) : null;
            if (roomNo != null && roomNo.isBlank()) {
                roomNo = null;
            }

            String displayOfferedSec = offeredSection != null && !offeredSection.isBlank() ? offeredSection : "UNASSIGNED";
            String slotLabel = slot != null ? "Slot " + slot : "Unassigned / Null Slot";
            if (slot != null) {
                assignedSlots.add(slot);
            }
            distinctCourseSections.add(tcrid + ":" + displayOfferedSec);

            Long slotSortKey = slot != null ? slot : Long.MAX_VALUE;
            SlotGroup slotGroup = slotGroupMap.computeIfAbsent(slotSortKey,
                    k -> new SlotGroup(slot, slotLabel, new ArrayList<>()));

            String entryKey = slotSortKey + "|" + tcrid + "|" + displayOfferedSec;
            SlotCourseEntry courseEntry = slotCourseEntryMap.get(entryKey);
            if (courseEntry == null) {
                courseEntry = new SlotCourseEntry(
                        tcrid, crscode, crstitle, displayOfferedSec,
                        slot, facultyId, facultyName, roomNo, new ArrayList<>());
                slotCourseEntryMap.put(entryKey, courseEntry);
                slotGroup.courses().add(courseEntry);
            }

            if (bchid != null) {
                String normTcaSec = tcaSection != null && !tcaSection.isBlank() ? tcaSection : "X";
                String effectiveCategory = courseCategory != null ? courseCategory : crstype;
                String chipKey = bchid + "|" + normTcaSec + "|" + (effectiveCategory != null ? effectiveCategory : "");
                if (seenBatchChipPerEntry.computeIfAbsent(entryKey, k -> new HashSet<>()).add(chipKey)) {
                    courseEntry.batches().add(new BatchChip(
                            bchid, bchname, prgname, normTcaSec, effectiveCategory, typeCode, semNo));
                }

                BatchGroup batchGroup = batchGroupMap.computeIfAbsent(bchid, k -> new BatchGroup(
                        bchid,
                        bchname,
                        prgname,
                        (prgname != null ? prgname : "Program") + " — Batch " + (bchname != null ? bchname : bchid),
                        new ArrayList<>()
                ));

                String batchCourseKey = bchid + "|" + slotSortKey + "|" + tcrid + "|" + displayOfferedSec + "|" + normTcaSec;
                if (seenCoursePerBatch.computeIfAbsent("B" + bchid, k -> new HashSet<>()).add(batchCourseKey)) {
                    batchGroup.entries().add(new BatchCourseEntry(
                            slot, slotLabel, tcrid, crscode, crstitle, effectiveCategory,
                            typeCode, semNo, displayOfferedSec, normTcaSec, facultyId, facultyName, roomNo));
                }
            }
        }

        List<BatchGroup> sortedBatches = new ArrayList<>(batchGroupMap.values());
        sortedBatches.sort(Comparator.comparing(BatchGroup::displayLabel, Comparator.nullsLast(String::compareToIgnoreCase)));
        for (BatchGroup bg : sortedBatches) {
            bg.entries().sort(Comparator
                    .comparing((BatchCourseEntry e) -> e.slot() == null ? Long.MAX_VALUE : e.slot())
                    .thenComparing(e -> e.courseCode() == null ? "" : e.courseCode())
                    .thenComparing(e -> e.offeredSection() == null ? "" : e.offeredSection()));
        }

        return new PrintableSlotScheduleDTO(
                termId,
                termDisplayName,
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a")),
                assignedSlots.size(),
                distinctCourseSections.size(),
                sortedBatches.size(),
                new ArrayList<>(slotGroupMap.values()),
                sortedBatches
        );
    }

    private String resolveTermDisplayName(Long termId) {
        return getAllTermOptions().stream()
                .filter(t -> Objects.equals(t.trmid(), termId))
                .map(t -> (t.ayrname() != null ? t.ayrname() : "") + " - " + (t.trmname() != null ? t.trmname() : ""))
                .findFirst()
                .orElse("Term #" + termId);
    }

    private List<TermCourseRow> loadTermCourses(Long termId) {
        List<Object[]> raw = termCoursesSectionsRepo.findTermCoursesWithCourseByTermId(termId);
        List<TermCourseRow> result = new ArrayList<>(raw.size());
        for (Object[] r : raw) {
            result.add(new TermCourseRow(asLong(r[0]), asStr(r[1]), asStr(r[2]), asStr(r[3])));
        }
        return result;
    }

    private List<SectionRow> loadSectionRows(Long termId) {
        List<Object[]> raw = termCoursesSectionsRepo.findSectionSlotsWithCourseAndFacultyByTermId(termId);
        List<SectionRow> result = new ArrayList<>(raw.size());
        for (Object[] r : raw) {
            Long tcsid = r.length > 8 ? asLong(r[8]) : null;
            String roomNo = r.length > 9 ? asStr(r[9]) : null;
            if (roomNo != null && roomNo.isBlank()) {
                roomNo = null;
            }
            result.add(new SectionRow(
                    tcsid, asLong(r[0]), asStr(r[1]), asStr(r[2]), asStr(r[7]),
                    normalizeSection(asStr(r[3])), asLong(r[4]), asLong(r[5]), asStr(r[6]), roomNo));
        }
        return result;
    }

    private List<AvailabilitySectionRow> loadAvailabilityRows(Long termId) {
        List<Object[]> raw = termCoursesSectionsRepo.findTermCourseAvailabilitySectionsByTermId(termId);
        List<AvailabilitySectionRow> result = new ArrayList<>(raw.size());
        for (Object[] r : raw) {
            result.add(new AvailabilitySectionRow(
                    asLong(r[0]), asLong(r[1]), asStr(r[2]), asStr(r[3]),
                    asLong(r[4]), asStr(r[5]), asStr(r[6])));
        }
        return result;
    }

    private List<BatchCoreSectionRow> loadBatchCoreRows(Long termId) {
        List<Object[]> raw = termCoursesSectionsRepo.findBatchCoreSectionSlotsForTerm(termId);
        List<BatchCoreSectionRow> result = new ArrayList<>(raw.size());
        for (Object[] r : raw) {
            result.add(new BatchCoreSectionRow(
                    asLong(r[0]), asStr(r[1]), asLong(r[2]), asStr(r[3]),
                    asLong(r[4]), asLong(r[5]), asInt(r[6]), asLong(r[7]),
                    asLong(r[8]), asStr(r[9]), asStr(r[10]), asLong(r[11]),
                    asStr(r[12]), asStr(r[13]), normalizeSection(asStr(r[14])), asLong(r[15])));
        }
        return result;
    }

    private static boolean hasNoErrors(List<Issue> list) {
        return list.stream().noneMatch(i -> SEVERITY_ERROR.equals(i.severity()));
    }

    private static String normalizeSection(String sec) {
        return sec == null ? "" : sec.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeSectionOrDefaultX(String sec) {
        return (sec == null || sec.isBlank()) ? "X" : sec.trim().toUpperCase(Locale.ROOT);
    }

    private static Long asLong(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }

    private static Integer asInt(Object o) {
        return o == null ? null : ((Number) o).intValue();
    }

    private static String asStr(Object o) {
        return o == null ? null : o.toString().trim();
    }
}
