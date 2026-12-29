package com.ecampus.service;

import java.time.LocalDateTime;
import java.util.*;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ecampus.model.*;
import com.ecampus.repository.*;

@Service
public class SpecifyOpenForService {

    @Autowired
    private SchemeDetailsRepository SchemeDetailsRepo;

    @Autowired
    private BatchesRepository BatchesRepo;

    @Autowired
    private TermCourseAvailableForRepository TermCourseAvailableForRepo;

    @Autowired
    private TermCoursesRepository TermCoursesRepo;

    @Autowired
    private TermCoursesSectionsRepository TermCoursesSectionsRepo;

    @Autowired
    private CourseTypesRepository CourseTypesRepo;

    @Autowired
    private TermsRepository TermsRepo;

    @Autowired
    private AcademicYearsRepository AcademicYearsRepo;

    public Long getSchemeIdFromSplName(String SplName) {
        return SchemeDetailsRepo.getSchIdFromSpl(SplName);
    }

    public Long getSplIdFromSplName(String SplName) {
        return SchemeDetailsRepo.getSplIdFromSpl(SplName);
    }

    public Long getBchIdFromBchSchSpl(String BchName, Long SchId, Long SplId) {
        return BatchesRepo.getIdFromBchSchSpl(BchName, SchId, SplId);
    }

    public List<TermCourseAvailableFor> getCrsForBch(Long termId, Long BchId) {
        return TermCourseAvailableForRepo.getCrsByBch(termId, BchId);
    }

    public List<TermCourseAvailableFor> getAllCrsForBch(Long termId, Long batchId) {
        return TermCourseAvailableForRepo.findAllByTermAndBatch(termId, batchId);
    }

    public List<TermCourses> getTermCoursesByTerm(Long termId) {
        return TermCoursesRepo.findByTcrtrmidOrderByTcrid(termId);
    }

    public Map<Long, List<TermCoursesSections>> getTermSectionsMap(Long termId) {
        List<TermCoursesSections> sections = TermCoursesSectionsRepo.findAllByTermIdOrderByTcridAndSection(termId);
        Map<Long, List<TermCoursesSections>> map = new LinkedHashMap<>();
        for (TermCoursesSections s : sections) {
            map.computeIfAbsent(s.getTcrid(), k -> new ArrayList<>()).add(s);
        }
        return map;
    }

    /**
     * Formats slot and room info from ec2.termcourses_sections matching a termcourseavailablefor row.
     */
    public String formatSlotSummaryForTca(TermCourseAvailableFor tca, Map<Long, List<TermCoursesSections>> sectionsByTcrId) {
        List<TermCoursesSections> tcsList = sectionsByTcrId.getOrDefault(tca.getTcatcrid(), Collections.emptyList());
        if (tcsList.isEmpty()) {
            return "Missing in termcourses_sections";
        }
        String tcaSec = normalizeSectionOrX(tca.getSection());
        if ("X".equals(tcaSec)) {
            List<String> parts = new ArrayList<>();
            for (TermCoursesSections s : tcsList) {
                parts.add(formatSingleSectionSlot(s, tcsList.size() > 1));
            }
            return String.join("; ", parts);
        }
        for (TermCoursesSections s : tcsList) {
            if (tcaSec.equalsIgnoreCase(s.getSection() != null ? s.getSection().trim() : "")) {
                return formatSingleSectionSlot(s, false);
            }
        }
        return "Mismatch: Sec " + tcaSec + " not in termcourses_sections";
    }

    private String formatSingleSectionSlot(TermCoursesSections s, boolean includeSecPrefix) {
        String slotTxt = s.getSlot() != null ? "Slot " + s.getSlot() : "Slot NULL";
        String roomTxt = (s.getRoomNo() != null && !s.getRoomNo().isBlank()) ? " (" + s.getRoomNo().trim() + ")" : "";
        return (includeSecPrefix ? "Sec " + s.getSection() + ": " : "") + slotTxt + roomTxt;
    }

    @Transactional
    public void addTCAfromTCR(Long termId, Long BatchId) {
        List<Long> termCourseIds = TermCoursesRepo.getElectiveIdByTrmId(termId);
        Batches batch = BatchesRepo.findById(BatchId).orElse(null);
        Long prgId = (batch != null && batch.getBchprgid() != null) ? batch.getBchprgid() : 1L;

        Long maxVal = TermCourseAvailableForRepo.findMaxTcaid();
        long currtcaId = maxVal != null ? maxVal : 0L;
        for (Long tcid : termCourseIds) {
            if (!TermCourseAvailableForRepo.findAllByTcridAndBchid(tcid, BatchId).isEmpty()) {
                continue;
            }
            currtcaId++;
            TermCourseAvailableFor TCAFor = new TermCourseAvailableFor();
            TCAFor.setTcaid(currtcaId);
            TCAFor.setTcatcrid(tcid);
            TCAFor.setTcaprgid(prgId);
            TCAFor.setTcastatus("T");
            TCAFor.setTcacreatedby(1150L);
            TCAFor.setTcacreatedat(LocalDateTime.now());
            TCAFor.setTcalastupdatedby(null);
            TCAFor.setTcalastupdatedat(null);
            TCAFor.setTcarowstate(1L);
            TCAFor.setTcabchid(BatchId);
            TCAFor.setTcaelectivetype(null);
            TCAFor.setCtpid(null);
            TCAFor.setTca_seats(0L);
            TCAFor.setTca_booked(0L);
            TCAFor.setSection("X");

            TermCourseAvailableForRepo.save(TCAFor);
        }
    }

    /**
     * Assigns one or more sections ('X' OR ['A', 'B', ...]) of a term course (CORE or ELECTIVE)
     * to a batch in ec2.termcourseavailablefor, enforcing 'X' exclusivity and section compatibility.
     */
    @Transactional
    public void assignSectionsToBatch(
            Long termId,
            Long batchId,
            Long tcrid,
            List<String> rawSections,
            String electiveCode,
            Long ctpid) {

        if (batchId == null || tcrid == null) {
            throw new IllegalArgumentException("Batch and Course are required.");
        }
        if (rawSections == null || rawSections.isEmpty()) {
            throw new IllegalArgumentException("Select at least one section (X or A/B...).");
        }

        Set<String> targetSections = new LinkedHashSet<>();
        for (String rs : rawSections) {
            String norm = normalizeSectionOrX(rs);
            targetSections.add(norm);
        }

        if (targetSections.contains("X") && targetSections.size() > 1) {
            throw new IllegalArgumentException("Cannot combine section 'X' with named sections (A, B...) for the same batch and course.");
        }

        TermCourses tc = TermCoursesRepo.findByTcrid(tcrid);
        if (tc == null || !Objects.equals(tc.getTcrtrmid(), termId)) {
            throw new IllegalArgumentException("Selected course (tcrid=" + tcrid + ") does not belong to Term " + termId + ".");
        }

        List<TermCoursesSections> tcsList = TermCoursesSectionsRepo.findByTcridOrderBySectionAsc(tcrid);
        if (tcsList.isEmpty()) {
            throw new IllegalArgumentException("Course has no entries in termcourses_sections yet. Add sections on Edit Term Courses first.");
        }

        Set<String> offeredSections = new HashSet<>();
        for (TermCoursesSections s : tcsList) {
            if (s.getSection() != null) {
                offeredSections.add(s.getSection().trim().toUpperCase(Locale.ROOT));
            }
        }
        for (String reqSec : targetSections) {
            if (!"X".equals(reqSec) && !offeredSections.contains(reqSec)) {
                throw new IllegalArgumentException("Section '" + reqSec + "' does not exist in termcourses_sections for this course (only " + offeredSections + ").");
            }
        }

        List<TermCourseAvailableFor> existing = TermCourseAvailableForRepo.findAllByTcridAndBchid(tcrid, batchId);
        // Clean up unused legacy uncategorized elective placeholders (tcaelectivetype == null, booked == 0) when assigning an elective category
        if (electiveCode != null && "ELECTIVE".equalsIgnoreCase(tc.getCrstype())) {
            Iterator<TermCourseAvailableFor> it = existing.iterator();
            while (it.hasNext()) {
                TermCourseAvailableFor ex = it.next();
                String exSec = normalizeSectionOrX(ex.getSection());
                boolean isUnusedPlaceholder = ex.getTcaelectivetype() == null
                        && (ex.getTca_booked() == null || ex.getTca_booked() == 0L);
                boolean wouldConflict = !targetSections.contains(exSec)
                        && ("X".equals(exSec) || targetSections.contains("X"));
                if (isUnusedPlaceholder && wouldConflict) {
                    TermCourseAvailableForRepo.deleteById(ex.getTcaid());
                    it.remove();
                }
            }
        }

        Set<String> combinedSecs = new HashSet<>(targetSections);
        for (TermCourseAvailableFor ex : existing) {
            combinedSecs.add(normalizeSectionOrX(ex.getSection()));
        }
        if (combinedSecs.contains("X") && combinedSecs.size() > 1) {
            throw new IllegalArgumentException("Conflict: this batch already has conflicting section rows ('X' vs named section) for this course. Remove the existing row first.");
        }

        Map<String, TermCourseAvailableFor> existingBySec = new HashMap<>();
        for (TermCourseAvailableFor ex : existing) {
            existingBySec.put(normalizeSectionOrX(ex.getSection()), ex);
        }

        Batches batch = BatchesRepo.findById(batchId).orElse(null);
        Long prgId = (batch != null && batch.getBchprgid() != null) ? batch.getBchprgid() : 1L;

        Long maxVal = TermCourseAvailableForRepo.findMaxTcaid();
        long nextTcaId = maxVal != null ? maxVal : 0L;

        for (String sec : targetSections) {
            TermCourseAvailableFor row = existingBySec.get(sec);
            if (row != null) {
                if (electiveCode != null) {
                    row.setTcaelectivetype(electiveCode);
                    row.setCtpid(ctpid);
                }
                row.setTcalastupdatedby(1150L);
                row.setTcalastupdatedat(LocalDateTime.now());
                TermCourseAvailableForRepo.save(row);
            } else {
                nextTcaId++;
                TermCourseAvailableFor newRow = new TermCourseAvailableFor();
                newRow.setTcaid(nextTcaId);
                newRow.setTcatcrid(tcrid);
                newRow.setTcaprgid(prgId);
                newRow.setTcastatus("T");
                newRow.setTcacreatedby(1150L);
                newRow.setTcacreatedat(LocalDateTime.now());
                newRow.setTcarowstate(1L);
                newRow.setTcabchid(batchId);
                newRow.setTcaelectivetype(electiveCode);
                newRow.setCtpid(ctpid);
                newRow.setTca_seats(0L);
                newRow.setTca_booked(0L);
                newRow.setSection(sec);
                TermCourseAvailableForRepo.save(newRow);
            }
        }
    }

    @Transactional
    public void removeTcaEntry(Long tcaId) {
        TermCourseAvailableFor tca = TermCourseAvailableForRepo.findById(tcaId).orElse(null);
        if (tca == null) {
            return;
        }
        if (tca.getTca_booked() != null && tca.getTca_booked() > 0L) {
            throw new IllegalStateException("Cannot remove: " + tca.getTca_booked() + " student booking(s) already recorded on this entry.");
        }
        TermCourseAvailableForRepo.deleteById(tcaId);
    }

    public Long getSemNoByBchTrm(String batch, Long termId) {
        String acadYear = AcademicYearsRepo.getYrByTrmId(termId);  // Eg. 2022-2023
        String term = TermsRepo.getTrmById(termId);                // Autumn or Winter

        Long acadStartYear = Long.parseLong(acadYear.split("-")[0]);
        Long batchYear = Long.parseLong(batch);

        Long semNo = (acadStartYear - batchYear) * 2;
        return "Autumn".equalsIgnoreCase(term) ? semNo + 1 : semNo + 2;
    }

    public List<Object[]> getTypeElectBySchSplSem(Long schemeId, Long splId, Long semNo) {
        return CourseTypesRepo.getElectiveTypeBySchSplSem(schemeId, splId, semNo);
    }

    @Transactional
    public void updateElectiveType(List<Long> selectedTcaIds, String electiveCode, Long ctpid) {
        if (selectedTcaIds == null || selectedTcaIds.isEmpty()) {
            return;
        }

        for (Long currTcaId : selectedTcaIds) {
            TermCourseAvailableFor TCA = TermCourseAvailableForRepo.findById(currTcaId)
                    .orElseThrow(() -> new RuntimeException("Course record not found for ID: " + currTcaId));

            TCA.setTcalastupdatedby(1150L);
            TCA.setTcalastupdatedat(LocalDateTime.now());
            TCA.setTcaelectivetype(electiveCode);
            TCA.setCtpid(ctpid);
            if (TCA.getTca_seats() == null) TCA.setTca_seats(0L);
            if (TCA.getTca_booked() == null) TCA.setTca_booked(0L);

            TermCourseAvailableForRepo.save(TCA);
        }
    }

    @Transactional
    public void updateTcaSeats(Long tcaId, Long seats) {
        TermCourseAvailableFor tca = TermCourseAvailableForRepo.findById(tcaId).orElse(null);
        if (tca != null) {
            tca.setTca_seats(seats != null ? seats : 0L);
            tca.setTcalastupdatedat(LocalDateTime.now());
            TermCourseAvailableForRepo.save(tca);
        }
    }

    @Transactional
    public void updateTermCourseSlot(Long tcrid, Long slot) {
        TermCourses tc = TermCoursesRepo.findById(tcrid).orElse(null);
        if (tc != null) {
            tc.setTcrslot(slot);
            TermCoursesRepo.save(tc);
        }
    }

    private static String normalizeSectionOrX(String sec) {
        return (sec == null || sec.isBlank()) ? "X" : sec.trim().toUpperCase(Locale.ROOT);
    }
}
