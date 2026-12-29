package com.ecampus.service;

import com.ecampus.dto.TimetableViewDTO;
import com.ecampus.dto.TimetableViewDTO.BatchOption;
import com.ecampus.dto.TimetableViewDTO.CourseChip;
import com.ecampus.dto.TimetableViewDTO.DayColumn;
import com.ecampus.dto.TimetableViewDTO.EntryRow;
import com.ecampus.dto.TimetableViewDTO.GridCell;
import com.ecampus.dto.TimetableViewDTO.TimeBandRow;
import com.ecampus.model.Timetable;
import com.ecampus.repository.TimetableRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.*;

/**
 * Service managing ec2.timetable CRUD, time-overlap validation, slot coverage diagnostics,
 * and Weekly Printable Grid construction (with optional per-batch filtering).
 */
@Service
public class TimetableService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    @Autowired
    private TimetableRepository timetableRepo;

    @Autowired
    private SlotValidationService slotValidationService;

    public TimetableViewDTO buildTermTimetable(Long termId, Long filterBatchId) {
        if (termId == null) {
            throw new IllegalArgumentException("Term ID is required.");
        }

        String termDisplayName = slotValidationService.getAllTermOptions().stream()
                .filter(t -> Objects.equals(t.trmid(), termId))
                .map(t -> (t.ayrname() != null ? t.ayrname() : "") + " - " + (t.trmname() != null ? t.trmname() : ""))
                .findFirst()
                .orElse("Term #" + termId);

        List<Timetable> rawEntries = timetableRepo.findByTrmidOrderByDayOfWeekAscStartTimeAsc(termId);
        List<Long> assignedCourseSlots = timetableRepo.findAssignedSlotsInTermCoursesSections(termId);

        // Batch dropdown options
        List<BatchOption> batchOptions = new ArrayList<>();
        String filterBatchLabel = "All Batches";
        for (Object[] row : timetableRepo.findAvailableBatchesForTerm(termId)) {
            Long bchid = asLong(row[0]);
            String bchname = asStr(row[1]);
            String prgname = asStr(row[2]);
            if (bchid != null) {
                String label = (prgname != null ? prgname : "Program") + " — Batch " + (bchname != null ? bchname : bchid);
                batchOptions.add(new BatchOption(bchid, label));
                if (Objects.equals(filterBatchId, bchid)) {
                    filterBatchLabel = label;
                }
            }
        }

        // Load slotted offerings grouped by slot
        Map<Long, List<CourseChip>> chipsBySlot = loadCourseChipsBySlot(termId, filterBatchId);

        // Build EntryRows & detect any overlapping intervals in DB
        List<EntryRow> entryRows = new ArrayList<>(rawEntries.size());
        Set<Long> timetableDefinedSlots = new TreeSet<>();
        Map<Short, List<Timetable>> byDay = new TreeMap<>();

        for (Timetable tt : rawEntries) {
            timetableDefinedSlots.add(tt.getSlot());
            byDay.computeIfAbsent(tt.getDayOfWeek(), k -> new ArrayList<>()).add(tt);

            String rangeLabel = formatTimeRange(tt.getStartTime(), tt.getEndTime());
            int count = chipsBySlot.getOrDefault(tt.getSlot(), Collections.emptyList()).size();
            entryRows.add(new EntryRow(
                    tt.getTtId(),
                    tt.getTrmid(),
                    tt.getDayOfWeek(),
                    dayFullName(tt.getDayOfWeek()),
                    tt.getStartTime(),
                    tt.getEndTime(),
                    rangeLabel,
                    tt.getSlot(),
                    count
            ));
        }

        List<String> overlapWarnings = detectDayOverlaps(byDay);

        // Coverage comparisons against ec2.termcourses_sections
        List<Long> unscheduledAssignedSlots = assignedCourseSlots.stream()
                .filter(s -> !timetableDefinedSlots.contains(s))
                .toList();
        List<Long> unusedTimetableSlots = timetableDefinedSlots.stream()
                .filter(s -> !assignedCourseSlots.contains(s))
                .toList();

        // Day columns: always Mon-Fri (1..5), plus Sat (6) / Sun (7) if scheduled
        boolean hasSat = byDay.containsKey((short) 6);
        boolean hasSun = byDay.containsKey((short) 7);
        List<DayColumn> dayColumns = new ArrayList<>();
        for (short d = 1; d <= 5; d++) {
            dayColumns.add(new DayColumn(d, dayFullName(d), dayShortName(d)));
        }
        if (hasSat || hasSun) {
            dayColumns.add(new DayColumn((short) 6, dayFullName((short) 6), dayShortName((short) 6)));
        }
        if (hasSun) {
            dayColumns.add(new DayColumn((short) 7, dayFullName((short) 7), dayShortName((short) 7)));
        }

        // Distinct (startTime, endTime) bands ordered chronologically
        record TimeBandKey(LocalTime start, LocalTime end) implements Comparable<TimeBandKey> {
            @Override
            public int compareTo(TimeBandKey o) {
                int cmp = this.start.compareTo(o.start);
                return cmp != 0 ? cmp : this.end.compareTo(o.end);
            }
        }

        Map<TimeBandKey, Map<Short, GridCell>> gridMap = new TreeMap<>();
        for (Timetable tt : rawEntries) {
            TimeBandKey band = new TimeBandKey(tt.getStartTime(), tt.getEndTime());
            List<CourseChip> courses = chipsBySlot.getOrDefault(tt.getSlot(), Collections.emptyList());
            gridMap.computeIfAbsent(band, k -> new LinkedHashMap<>())
                    .put(tt.getDayOfWeek(), new GridCell(tt.getTtId(), tt.getSlot(), courses));
        }

        List<TimeBandRow> timeBandRows = new ArrayList<>(gridMap.size());
        for (Map.Entry<TimeBandKey, Map<Short, GridCell>> bandEntry : gridMap.entrySet()) {
            TimeBandKey k = bandEntry.getKey();
            timeBandRows.add(new TimeBandRow(
                    formatTimeRange(k.start(), k.end()),
                    k.start(),
                    k.end(),
                    bandEntry.getValue()
            ));
        }

        return new TimetableViewDTO(
                termId,
                termDisplayName,
                filterBatchId,
                filterBatchLabel,
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a")),
                batchOptions,
                entryRows,
                dayColumns,
                timeBandRows,
                unscheduledAssignedSlots,
                unusedTimetableSlots,
                overlapWarnings
        );
    }

    public Timetable getEntryById(Long ttId) {
        return timetableRepo.findById(ttId).orElse(null);
    }

    @Transactional
    public Timetable saveEntry(
            Long trmid,
            Long ttId,
            Short dayOfWeek,
            LocalTime startTime,
            LocalTime endTime,
            Long slot) {

        if (trmid == null) {
            throw new IllegalArgumentException("Term ID is required.");
        }
        if (dayOfWeek == null || dayOfWeek < 1 || dayOfWeek > 7) {
            throw new IllegalArgumentException("Day of week must be between 1 (Monday) and 7 (Sunday).");
        }
        if (startTime == null || endTime == null) {
            throw new IllegalArgumentException("Start time and end time are required.");
        }
        if (!endTime.isAfter(startTime)) {
            throw new IllegalArgumentException("End time (" + endTime + ") must be strictly after start time (" + startTime + ").");
        }
        if (slot == null || slot <= 0) {
            throw new IllegalArgumentException("Slot must be a positive number.");
        }

        // Prevent time overlaps on the same (trmid, dayOfWeek)
        List<Timetable> existingInTerm = timetableRepo.findByTrmidOrderByDayOfWeekAscStartTimeAsc(trmid);
        for (Timetable existing : existingInTerm) {
            if (ttId != null && Objects.equals(existing.getTtId(), ttId)) {
                continue;
            }
            if (!Objects.equals(existing.getDayOfWeek(), dayOfWeek)) {
                continue;
            }
            boolean overlaps = existing.getStartTime().isBefore(endTime) && startTime.isBefore(existing.getEndTime());
            if (overlaps) {
                throw new IllegalArgumentException(
                        "Time overlap on " + dayFullName(dayOfWeek) + ": conflicts with existing Slot "
                                + existing.getSlot() + " (" + formatTimeRange(existing.getStartTime(), existing.getEndTime()) + ").");
            }
        }

        Timetable entity;
        if (ttId != null) {
            entity = timetableRepo.findById(ttId)
                    .orElseThrow(() -> new IllegalArgumentException("Timetable entry not found: " + ttId));
        } else {
            entity = new Timetable();
        }
        entity.setTrmid(trmid);
        entity.setDayOfWeek(dayOfWeek);
        entity.setStartTime(startTime);
        entity.setEndTime(endTime);
        entity.setSlot(slot);
        return timetableRepo.save(entity);
    }

    @Transactional
    public void deleteEntry(Long ttId) {
        if (ttId != null && timetableRepo.existsById(ttId)) {
            timetableRepo.deleteById(ttId);
        }
    }

    @Transactional
    public int copyTimetableFromTerm(Long sourceTermId, Long targetTermId) {
        if (sourceTermId == null || targetTermId == null) {
            throw new IllegalArgumentException("Both source and target terms are required.");
        }
        if (Objects.equals(sourceTermId, targetTermId)) {
            throw new IllegalArgumentException("Source and target terms cannot be the same.");
        }

        List<Timetable> sourceRows = timetableRepo.findByTrmidOrderByDayOfWeekAscStartTimeAsc(sourceTermId);
        if (sourceRows.isEmpty()) {
            throw new IllegalArgumentException("Source term has no timetable entries to copy.");
        }

        List<Timetable> existingTarget = new ArrayList<>(timetableRepo.findByTrmidOrderByDayOfWeekAscStartTimeAsc(targetTermId));
        int copied = 0;
        for (Timetable src : sourceRows) {
            boolean overlaps = existingTarget.stream().anyMatch(ex ->
                    Objects.equals(ex.getDayOfWeek(), src.getDayOfWeek())
                            && ex.getStartTime().isBefore(src.getEndTime())
                            && src.getStartTime().isBefore(ex.getEndTime()));
            if (overlaps) {
                continue;
            }
            Timetable copy = new Timetable();
            copy.setTrmid(targetTermId);
            copy.setDayOfWeek(src.getDayOfWeek());
            copy.setStartTime(src.getStartTime());
            copy.setEndTime(src.getEndTime());
            copy.setSlot(src.getSlot());
            Timetable saved = timetableRepo.save(copy);
            existingTarget.add(saved);
            copied++;
        }
        return copied;
    }

    private Map<Long, List<CourseChip>> loadCourseChipsBySlot(Long termId, Long filterBatchId) {
        List<Object[]> raw = timetableRepo.findSlottedCourseOfferingsForTerm(termId);

        record SlotSectionKey(Long slot, Long tcrid, String offeredSection) {}

        Map<SlotSectionKey, List<Object[]>> grouped = new LinkedHashMap<>();
        for (Object[] row : raw) {
            Long slot = asLong(row[0]);
            Long tcrid = asLong(row[1]);
            String sec = asStr(row[4]);
            if (slot == null || tcrid == null) {
                continue;
            }
            grouped.computeIfAbsent(new SlotSectionKey(slot, tcrid, sec != null ? sec : "X"), k -> new ArrayList<>()).add(row);
        }

        Map<Long, List<CourseChip>> chipsBySlot = new TreeMap<>();
        for (Map.Entry<SlotSectionKey, List<Object[]>> entry : grouped.entrySet()) {
            SlotSectionKey key = entry.getKey();
            List<Object[]> rows = entry.getValue();

            if (filterBatchId != null) {
                boolean matchesFilter = rows.stream().anyMatch(r -> Objects.equals(asLong(r[7]), filterBatchId));
                if (!matchesFilter) {
                    continue;
                }
            }

            Object[] first = rows.get(0);
            String crscode = asStr(first[2]);
            String crstitle = asStr(first[3]);
            Long facultyId = asLong(first[5]);
            String facultyName = asStr(first[6]);
            String roomNo = first.length > 11 ? asStr(first[11]) : null;
            String effectiveFaculty = (facultyId != null && facultyId > 0)
                    ? (facultyName != null && !facultyName.isBlank() ? facultyName : "Faculty#" + facultyId)
                    : null;

            Set<String> batchTags = new LinkedHashSet<>();
            for (Object[] r : rows) {
                Long bchid = asLong(r[7]);
                if (bchid == null) {
                    continue;
                }
                if (filterBatchId != null && !Objects.equals(bchid, filterBatchId)) {
                    continue;
                }
                String bchname = asStr(r[8]);
                String prgname = asStr(r[9]);
                String tcaSec = asStr(r[10]);
                String tag = (prgname != null ? prgname : "Prog") + " " + (bchname != null ? bchname : bchid);
                if (tcaSec != null && !tcaSec.isBlank() && !"X".equals(tcaSec)) {
                    tag += " [" + tcaSec + "]";
                }
                batchTags.add(tag);
            }

            CourseChip chip = new CourseChip(
                    key.tcrid(),
                    crscode,
                    crstitle,
                    key.offeredSection(),
                    effectiveFaculty,
                    (roomNo != null && !roomNo.isBlank()) ? roomNo : null,
                    batchTags.isEmpty() ? null : String.join(", ", batchTags)
            );
            chipsBySlot.computeIfAbsent(key.slot(), k -> new ArrayList<>()).add(chip);
        }

        return chipsBySlot;
    }

    private List<String> detectDayOverlaps(Map<Short, List<Timetable>> byDay) {
        List<String> warnings = new ArrayList<>();
        for (Map.Entry<Short, List<Timetable>> entry : byDay.entrySet()) {
            List<Timetable> dayRows = entry.getValue();
            for (int i = 0; i < dayRows.size(); i++) {
                Timetable a = dayRows.get(i);
                for (int j = i + 1; j < dayRows.size(); j++) {
                    Timetable b = dayRows.get(j);
                    if (a.getStartTime().isBefore(b.getEndTime()) && b.getStartTime().isBefore(a.getEndTime())) {
                        warnings.add(dayFullName(entry.getKey()) + ": Slot " + a.getSlot() + " ("
                                + formatTimeRange(a.getStartTime(), a.getEndTime()) + ") overlaps with Slot "
                                + b.getSlot() + " (" + formatTimeRange(b.getStartTime(), b.getEndTime()) + ").");
                    }
                }
            }
        }
        return warnings;
    }

    private static String formatTimeRange(LocalTime start, LocalTime end) {
        return (start != null ? start.format(TIME_FMT) : "?") + " - " + (end != null ? end.format(TIME_FMT) : "?");
    }

    private static String dayFullName(Short dayOfWeek) {
        if (dayOfWeek == null || dayOfWeek < 1 || dayOfWeek > 7) {
            return "Day " + dayOfWeek;
        }
        return DayOfWeek.of(dayOfWeek).getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }

    private static String dayShortName(Short dayOfWeek) {
        if (dayOfWeek == null || dayOfWeek < 1 || dayOfWeek > 7) {
            return "D" + dayOfWeek;
        }
        return DayOfWeek.of(dayOfWeek).getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
    }

    private static Long asLong(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }

    private static String asStr(Object o) {
        return o == null ? null : o.toString().trim();
    }
}
