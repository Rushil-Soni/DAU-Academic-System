package com.ecampus.controller.admin;

import com.ecampus.dto.TermCourseEditDTO;
import com.ecampus.dto.TermCourseEditDTO.SectionItem;
import com.ecampus.dto.TermCoursesViewDTO;
import com.ecampus.model.AcademicYears;
import com.ecampus.model.Courses;
import com.ecampus.model.TermCourses;
import com.ecampus.model.TermCoursesSections;
import com.ecampus.model.Terms;
import com.ecampus.model.Users;
import com.ecampus.repository.AcademicYearsRepository;
import com.ecampus.repository.CoursesRepository;
import com.ecampus.repository.TermCoursesRepository;
import com.ecampus.repository.TermCoursesSectionsRepository;
import com.ecampus.repository.TermsRepository;
import com.ecampus.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;
import java.util.stream.Collectors;

@Controller
@RequestMapping("/admin/term-courses")
public class TermCoursesController {

    @Autowired
    private TermCoursesRepository termCourseRepository;

    @Autowired
    private TermCoursesSectionsRepository termCoursesSectionsRepository;

    @Autowired
    private TermsRepository termRepository;

    @Autowired
    private AcademicYearsRepository academicYearRepository;

    @Autowired
    private CoursesRepository coursesRepository;

    @Autowired
    private UserRepository userRepository;

    // LIST TERM COURSES (DESC ORDER BY termId, then courseCode)
    @GetMapping
    public String listTermCourses(Model model) {
        List<Object[]> rows = termCourseRepository.getAllTermCoursesDetailsRaw();

        List<TermCoursesViewDTO> termcourses = rows.stream()
                .map(r -> new TermCoursesViewDTO(
                        (String) r[0],
                        (String) r[1],
                        (String) r[2],
                        (String) r[3],
                        (String) r[4],
                        (String) r[5]
                )).toList();

        Map<String, Map<String, List<TermCoursesViewDTO>>> coursesByAcademicYearThenTerm =
                termcourses.stream()
                        .collect(Collectors.groupingBy(
                                TermCoursesViewDTO::ayrname,
                                LinkedHashMap::new,
                                Collectors.groupingBy(
                                        TermCoursesViewDTO::term,
                                        LinkedHashMap::new,
                                        Collectors.toList()
                                )
                        ));

        Map<String, Map<String, Long>> termIdMap = new LinkedHashMap<>();
        List<Object[]> termDetails = termRepository.getAllTermsDetailsRaw();
        for (Object[] row : termDetails) {
            Long trmid = ((Number) row[0]).longValue();
            String trmname = (String) row[1];
            String ayrname = (String) row[2];

            termIdMap.computeIfAbsent(ayrname, k -> new LinkedHashMap<>()).put(trmname, trmid);
        }

        Map<String, Long> maxTrmidByType = new HashMap<>();
        for (Map<String, Long> termNameToId : termIdMap.values()) {
            for (Map.Entry<String, Long> entry : termNameToId.entrySet()) {
                maxTrmidByType.merge(entry.getKey(), entry.getValue(), Long::max);
            }
        }
        Set<Long> latestTermIds = new HashSet<>(maxTrmidByType.values());

        Map<String, Map<String, List<TermCoursesViewDTO>>> orderedCoursesByAyrThenTerm = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Long>> ayrEntry : termIdMap.entrySet()) {
            String ayrname = ayrEntry.getKey();
            Map<String, List<TermCoursesViewDTO>> termMap = new LinkedHashMap<>();
            for (Map.Entry<String, Long> trmEntry : ayrEntry.getValue().entrySet()) {
                String trmname = trmEntry.getKey();
                Long trmid = trmEntry.getValue();
                Map<String, List<TermCoursesViewDTO>> existing = coursesByAcademicYearThenTerm.get(ayrname);
                boolean hasCourses = existing != null && existing.containsKey(trmname);
                if (hasCourses || latestTermIds.contains(trmid)) {
                    List<TermCoursesViewDTO> courses = hasCourses ? existing.get(trmname) : new ArrayList<>();
                    termMap.put(trmname, courses);
                }
            }
            if (!termMap.isEmpty()) {
                orderedCoursesByAyrThenTerm.put(ayrname, termMap);
            }
        }

        model.addAttribute("coursesByAcademicYearThenTerm", orderedCoursesByAyrThenTerm);
        model.addAttribute("termIdMap", termIdMap);
        model.addAttribute("latestTermIds", latestTermIds);

        return "admin/termcourses";
    }

    // PULL ELECTIVES from previous year's same term
    @PostMapping("/pull-electives")
    @Transactional
    public String pullElectives(
            @RequestParam("termId") Long termId,
            RedirectAttributes redirectAttributes) {

        Terms currentTerm = termRepository.findById(termId)
                .orElseThrow(() -> new RuntimeException("Term not found: " + termId));

        String termName = currentTerm.getTrmname();
        Long currentAyrid = currentTerm.getTrmayrid();
        Long previousAyrid = currentAyrid - 1;

        AcademicYears previousAcademicYear = academicYearRepository.findById(previousAyrid).orElse(null);
        if (previousAcademicYear == null) {
            redirectAttributes.addFlashAttribute("error", "No previous academic year found");
            return "redirect:/admin/term-courses";
        }

        Terms previousTerm = termRepository.findByTrmayridAndTrmname(previousAyrid, termName);
        if (previousTerm == null) {
            redirectAttributes.addFlashAttribute("error",
                    "No " + termName + " term found in previous academic year (" + previousAcademicYear.getAyrname() + ")");
            return "redirect:/admin/term-courses";
        }

        List<TermCourses> previousElectives = termCourseRepository.findByTcrtrmidAndCrstype(
                previousTerm.getTrmid(), "ELECTIVE");

        if (previousElectives.isEmpty()) {
            redirectAttributes.addFlashAttribute("warning",
                    "No electives found in " + termName + " of " + previousAcademicYear.getAyrname());
            return "redirect:/admin/term-courses";
        }

        int addedCount = 0;
        for (TermCourses prevTc : previousElectives) {
            Long crsid = prevTc.getTcrcrsid();
            boolean exists = termCourseRepository.existsByTcrtrmidAndTcrcrsid(termId, crsid);
            if (!exists) {
                Long maxTcrid = termCourseRepository.findMaxTcrid();
                Long newTcrid = (maxTcrid == null ? 0 : maxTcrid) + 1;

                TermCourses newTc = new TermCourses();
                newTc.setTcrid(newTcrid);
                newTc.setTcrtrmid(termId);
                newTc.setTcrcrsid(crsid);
                newTc.setTcrtype(prevTc.getTcrtype());
                newTc.setTcrfacultyid(prevTc.getTcrfacultyid());
                newTc.setTcrroundlogic(prevTc.getTcrroundlogic());
                newTc.setTcrmarks(prevTc.getTcrmarks());
                newTc.setTcrstatus("AVAILABLE");
                newTc.setTcraccessstatus(prevTc.getTcraccessstatus());
                newTc.setCrstype("ELECTIVE");
                newTc.setTcrslot(prevTc.getTcrslot());
                newTc.setTcrrowstate(1L);
                newTc.setTcrcreatedat(LocalDateTime.now());
                termCourseRepository.save(newTc);

                List<TermCoursesSections> prevSections = termCoursesSectionsRepository.findByTcridOrderBySectionAsc(prevTc.getTcrid());
                if (prevSections.isEmpty()) {
                    TermCoursesSections sec = new TermCoursesSections();
                    sec.setTcrid(newTcrid);
                    sec.setSection("X");
                    sec.setSlot(prevTc.getTcrslot());
                    sec.setTcrfacultyid(prevTc.getTcrfacultyid());
                    termCoursesSectionsRepository.save(sec);
                } else {
                    for (TermCoursesSections prevSec : prevSections) {
                        TermCoursesSections sec = new TermCoursesSections();
                        sec.setTcrid(newTcrid);
                        sec.setSection(prevSec.getSection());
                        sec.setSlot(prevSec.getSlot());
                        sec.setTcrfacultyid(prevSec.getTcrfacultyid());
                        sec.setRoomNo(prevSec.getRoomNo());
                        termCoursesSectionsRepository.save(sec);
                    }
                }
                addedCount++;
            }
        }

        if (addedCount > 0) {
            redirectAttributes.addFlashAttribute("success",
                    addedCount + " elective(s) pulled from " + termName + " of " + previousAcademicYear.getAyrname());
        } else {
            redirectAttributes.addFlashAttribute("info",
                    "All electives from previous year already exist in current term");
        }

        return "redirect:/admin/term-courses";
    }

    // EDIT TERM COURSES PAGE (now backed by ec2.termcourses_sections per section)
    @GetMapping("/edit")
    public String editTermCourses(@RequestParam("termId") Long termId, Model model) {
        Terms term = termRepository.findById(termId)
                .orElseThrow(() -> new RuntimeException("Term not found: " + termId));

        AcademicYears academicYear = academicYearRepository.findById(term.getTrmayrid())
                .orElseThrow(() -> new RuntimeException("Academic Year not found"));

        List<Users> allFaculty = userRepository.findAllFacultyList();
        Map<Long, String> facultyMap = allFaculty.stream()
                .collect(Collectors.toMap(Users::getUid, Users::getUfullname, (a, b) -> a));

        List<TermCourses> allTermCourses = termCourseRepository.findByTcrtrmidOrderByTcrid(termId);
        List<TermCoursesSections> allSections = termCoursesSectionsRepository.findAllByTermIdOrderByTcridAndSection(termId);
        Map<Long, List<TermCoursesSections>> sectionsByTcrId = allSections.stream()
                .collect(Collectors.groupingBy(TermCoursesSections::getTcrid, LinkedHashMap::new, Collectors.toList()));

        List<TermCourseEditDTO> electives = new ArrayList<>();
        List<TermCourseEditDTO> coreAndIP = new ArrayList<>();

        for (TermCourses tc : allTermCourses) {
            Courses course = tc.getCourse();
            if (course == null) continue;

            String credithours = course.getCrscreditpoints() + " (" +
                    course.getCrslectures() + " + " +
                    course.getCrstutorials() + " + " +
                    course.getCrspracticals() + ")";

            List<SectionItem> sectionItems = new ArrayList<>();
            for (TermCoursesSections s : sectionsByTcrId.getOrDefault(tc.getTcrid(), Collections.emptyList())) {
                String facultyName = (s.getTcrfacultyid() != null && s.getTcrfacultyid() > 0)
                        ? facultyMap.get(s.getTcrfacultyid())
                        : null;
                sectionItems.add(new SectionItem(
                        s.getTcsid(),
                        s.getSection(),
                        s.getSlot(),
                        s.getTcrfacultyid(),
                        facultyName,
                        s.getRoomNo()
                ));
            }

            TermCourseEditDTO dto = new TermCourseEditDTO(
                    tc.getTcrid(),
                    tc.getTcrcrsid(),
                    course.getCrscode(),
                    course.getCrstitle(),
                    credithours,
                    tc.getTcrmarks(),
                    tc.getCrstype(),
                    sectionItems
            );

            if ("ELECTIVE".equalsIgnoreCase(tc.getCrstype())) {
                electives.add(dto);
            } else {
                coreAndIP.add(dto);
            }
        }

        List<Courses> allCourses = coursesRepository.findAll();

        model.addAttribute("term", term);
        model.addAttribute("academicYear", academicYear);
        model.addAttribute("electives", electives);
        model.addAttribute("coreAndIP", coreAndIP);
        model.addAttribute("allCourses", allCourses);
        model.addAttribute("allFaculty", allFaculty);
        model.addAttribute("termId", termId);

        return "admin/edit-termcourses";
    }

    // SAVE TERM COURSES (marks on ec2.termcourses + slot/faculty/room_no per section in ec2.termcourses_sections)
    @PostMapping("/save")
    @Transactional
    public String saveTermCourses(
            @RequestParam("termId") Long termId,
            @RequestParam(value = "tcrid", required = false) List<Long> tcrids,
            @RequestParam(value = "tcsid", required = false) List<Long> tcsids,
            HttpServletRequest request,
            RedirectAttributes redirectAttributes) {

        Set<Long> touchedTcrIds = new HashSet<>();

        if (tcrids != null) {
            for (Long tcrid : tcrids) {
                TermCourses tc = termCourseRepository.findByTcrid(tcrid);
                if (tc == null) continue;
                String marksStr = request.getParameter("marks_" + tcrid);
                if (marksStr != null && !marksStr.isBlank()) {
                    tc.setTcrmarks(Long.parseLong(marksStr.trim()));
                }
                tc.setTcrlastupdatedat(LocalDateTime.now());
                termCourseRepository.save(tc);
                touchedTcrIds.add(tcrid);
            }
        }

        if (tcsids != null) {
            for (Long tcsid : tcsids) {
                TermCoursesSections sec = termCoursesSectionsRepository.findById(tcsid).orElse(null);
                if (sec == null) continue;

                String slotStr = request.getParameter("slot_" + tcsid);
                String facStr = request.getParameter("faculty_" + tcsid);
                String roomStr = request.getParameter("room_" + tcsid);

                sec.setSlot(parseOptionalLong(slotStr));
                sec.setTcrfacultyid(parseOptionalLong(facStr));
                sec.setRoomNo(normalizeRoomNo(roomStr));
                termCoursesSectionsRepository.save(sec);
                touchedTcrIds.add(sec.getTcrid());
            }
        }

        for (Long tcrid : touchedTcrIds) {
            syncLegacyTermCourseFromSections(tcrid);
        }

        redirectAttributes.addFlashAttribute("success", "Term course(s) and section slots saved successfully.");
        return "redirect:/admin/term-courses/edit?termId=" + termId;
    }

    // ADD SECTION TO A TERM COURSE (ec2.termcourses_sections)
    @PostMapping("/sections/add")
    @Transactional
    public String addSection(
            @RequestParam("termId") Long termId,
            @RequestParam("tcrid") Long tcrid,
            @RequestParam("section") String sectionRaw,
            @RequestParam(value = "slot", required = false) Long slot,
            @RequestParam(value = "tcrfacultyid", required = false) Long tcrfacultyid,
            @RequestParam(value = "roomNo", required = false) String roomNoRaw,
            RedirectAttributes redirectAttributes) {

        TermCourses tc = termCourseRepository.findByTcrid(tcrid);
        if (tc == null) {
            redirectAttributes.addFlashAttribute("error", "Term course not found (tcrid=" + tcrid + ").");
            return "redirect:/admin/term-courses/edit?termId=" + termId;
        }

        String section = sectionRaw == null ? "" : sectionRaw.trim().toUpperCase(Locale.ROOT);
        if (section.isEmpty() || section.length() > 2 || !section.matches("[A-Z0-9]{1,2}")) {
            redirectAttributes.addFlashAttribute("error", "Section code must be 1-2 letters/digits (e.g. X, A, B).");
            return "redirect:/admin/term-courses/edit?termId=" + termId;
        }

        List<TermCoursesSections> existing = termCoursesSectionsRepository.findByTcridOrderBySectionAsc(tcrid);
        for (TermCoursesSections s : existing) {
            String exSec = s.getSection() == null ? "" : s.getSection().trim().toUpperCase(Locale.ROOT);
            if (Objects.equals(exSec, section)) {
                redirectAttributes.addFlashAttribute("error",
                        "Section '" + section + "' already exists for this course.");
                return "redirect:/admin/term-courses/edit?termId=" + termId;
            }
            if ("X".equals(exSec) && !"X".equals(section)) {
                redirectAttributes.addFlashAttribute("error",
                        "Cannot add section '" + section + "' while unsectioned 'X' exists. Remove 'X' first.");
                return "redirect:/admin/term-courses/edit?termId=" + termId;
            }
            if (!"X".equals(exSec) && "X".equals(section)) {
                redirectAttributes.addFlashAttribute("error",
                        "Cannot add unsectioned 'X' while named sections exist. Remove named sections first.");
                return "redirect:/admin/term-courses/edit?termId=" + termId;
            }
        }

        TermCoursesSections newSec = new TermCoursesSections();
        newSec.setTcrid(tcrid);
        newSec.setSection(section);
        newSec.setSlot(slot);
        newSec.setTcrfacultyid(tcrfacultyid);
        newSec.setRoomNo(normalizeRoomNo(roomNoRaw));
        termCoursesSectionsRepository.save(newSec);

        syncLegacyTermCourseFromSections(tcrid);

        redirectAttributes.addFlashAttribute("success", "Added section '" + section + "' successfully.");
        return "redirect:/admin/term-courses/edit?termId=" + termId;
    }

    // DELETE SECTION FROM A TERM COURSE
    @PostMapping("/sections/delete")
    @Transactional
    public String deleteSection(
            @RequestParam("tcsid") Long tcsid,
            @RequestParam("termId") Long termId,
            RedirectAttributes redirectAttributes) {

        TermCoursesSections sec = termCoursesSectionsRepository.findById(tcsid).orElse(null);
        if (sec == null) {
            redirectAttributes.addFlashAttribute("error", "Section entry not found.");
            return "redirect:/admin/term-courses/edit?termId=" + termId;
        }

        Long tcrid = sec.getTcrid();
        String secCode = sec.getSection();
        termCoursesSectionsRepository.deleteById(tcsid);
        syncLegacyTermCourseFromSections(tcrid);

        redirectAttributes.addFlashAttribute("success", "Removed section '" + secCode + "'.");
        return "redirect:/admin/term-courses/edit?termId=" + termId;
    }

    // DELETE TERM COURSE (only for electives)
    @PostMapping("/delete")
    @Transactional
    public String deleteTermCourse(
            @RequestParam("tcrid") Long tcrid,
            @RequestParam("termId") Long termId,
            RedirectAttributes redirectAttributes) {

        TermCourses tc = termCourseRepository.findByTcrid(tcrid);
        if (tc == null) {
            redirectAttributes.addFlashAttribute("error", "Term course not found");
            return "redirect:/admin/term-courses/edit?termId=" + termId;
        }

        if (!"ELECTIVE".equalsIgnoreCase(tc.getCrstype())) {
            redirectAttributes.addFlashAttribute("error", "Only elective courses can be deleted");
            return "redirect:/admin/term-courses/edit?termId=" + termId;
        }

        termCoursesSectionsRepository.deleteByTcrid(tcrid);
        termCourseRepository.deleteByTcrid(tcrid);
        redirectAttributes.addFlashAttribute("success", "Elective course deleted successfully");

        return "redirect:/admin/term-courses/edit?termId=" + termId;
    }

    // ADD ELECTIVE (also seeds default 'X' section in ec2.termcourses_sections)
    @PostMapping("/add-elective")
    @Transactional
    public String addElective(
            @RequestParam("termId") Long termId,
            @RequestParam("crsid") Long crsid,
            RedirectAttributes redirectAttributes) {

        boolean exists = termCourseRepository.existsByTcrtrmidAndTcrcrsid(termId, crsid);
        if (exists) {
            redirectAttributes.addFlashAttribute("error", "This course already exists in this term");
            return "redirect:/admin/term-courses/edit?termId=" + termId;
        }

        Long maxTcrid = termCourseRepository.findMaxTcrid();
        Long newTcrid = (maxTcrid == null ? 0 : maxTcrid) + 1;

        TermCourses newTc = new TermCourses();
        newTc.setTcrid(newTcrid);
        newTc.setTcrtrmid(termId);
        newTc.setTcrcrsid(crsid);
        newTc.setTcrtype("REGULAR");
        newTc.setTcrroundlogic("ROUND");
        newTc.setTcrmarks(100L);
        newTc.setTcrstatus("AVAILABLE");
        newTc.setTcrcreatedby(0L);
        newTc.setTcrcreatedat(LocalDateTime.now());
        newTc.setTcrrowstate(1L);
        newTc.setCrstype("ELECTIVE");
        termCourseRepository.save(newTc);

        TermCoursesSections defaultSec = new TermCoursesSections();
        defaultSec.setTcrid(newTcrid);
        defaultSec.setSection("X");
        termCoursesSectionsRepository.save(defaultSec);

        redirectAttributes.addFlashAttribute("success", "Elective course added successfully (default section 'X' created).");
        return "redirect:/admin/term-courses/edit?termId=" + termId;
    }

    private void syncLegacyTermCourseFromSections(Long tcrid) {
        TermCourses tc = termCourseRepository.findByTcrid(tcrid);
        if (tc == null) return;
        List<TermCoursesSections> secs = termCoursesSectionsRepository.findByTcridOrderBySectionAsc(tcrid);
        if (secs.isEmpty()) {
            tc.setTcrslot(null);
            tc.setTcrfacultyid(null);
        } else {
            TermCoursesSections primary = secs.stream()
                    .filter(s -> "X".equalsIgnoreCase(s.getSection()))
                    .findFirst()
                    .orElse(secs.get(0));
            tc.setTcrslot(primary.getSlot());
            tc.setTcrfacultyid(primary.getTcrfacultyid());
        }
        tc.setTcrlastupdatedat(LocalDateTime.now());
        termCourseRepository.save(tc);
    }

    private static Long parseOptionalLong(String s) {
        if (s == null || s.isBlank()) return null;
        return Long.parseLong(s.trim());
    }

    private static String normalizeRoomNo(String roomRaw) {
        if (roomRaw == null || roomRaw.isBlank()) return null;
        String trimmed = roomRaw.trim().toUpperCase(Locale.ROOT);
        return trimmed.length() > 10 ? trimmed.substring(0, 10) : trimmed;
    }
}
