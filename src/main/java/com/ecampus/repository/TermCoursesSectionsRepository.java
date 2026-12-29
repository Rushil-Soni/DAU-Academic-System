package com.ecampus.repository;

import com.ecampus.model.TermCoursesSections;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public interface TermCoursesSectionsRepository extends JpaRepository<TermCoursesSections, Long> {

    List<TermCoursesSections> findByTcridOrderBySectionAsc(Long tcrid);

    Optional<TermCoursesSections> findByTcridAndSection(Long tcrid, String section);

    @Query("SELECT s FROM TermCoursesSections s JOIN TermCourses tc ON tc.tcrid = s.tcrid WHERE tc.tcrtrmid = :termId ORDER BY s.tcrid ASC, s.section ASC")
    List<TermCoursesSections> findAllByTermIdOrderByTcridAndSection(@Param("termId") Long termId);

    @Modifying
    @Transactional
    void deleteByTcrid(Long tcrid);

    /**
     * All termcourses offered in the selected term (no rowstate filter, matching TermCoursesRepository convention).
     * Columns: [0]=tcrid, [1]=crscode, [2]=crstitle, [3]=crstype
     */
    @Query(value = """
            SELECT
                tc.tcrid,
                c.crscode,
                c.crstitle,
                tc.crstype
            FROM ec2.termcourses tc
            JOIN ec2.courses c ON c.crsid = tc.tcrcrsid
            WHERE tc.tcrtrmid = :termId
            ORDER BY c.crscode, tc.tcrid
            """, nativeQuery = true)
    List<Object[]> findTermCoursesWithCourseByTermId(@Param("termId") Long termId);

    /**
     * All section-slot-faculty-room rows in ec2.termcourses_sections for the selected term.
     * Faculty is read strictly from termcourses_sections.tcrfacultyid (never termcourses.tcrfacultyid).
     * Columns: [0]=tcrid, [1]=crscode, [2]=crstitle, [3]=section, [4]=slot,
     *          [5]=tcrfacultyid, [6]=faculty_name, [7]=crstype, [8]=tcsid, [9]=room_no
     */
    @Query(value = """
            SELECT
                tc.tcrid,
                c.crscode,
                c.crstitle,
                UPPER(TRIM(tcs.section)) AS section,
                tcs.slot,
                tcs.tcrfacultyid,
                COALESCE(u.ufullname, u.uemail) AS faculty_name,
                tc.crstype,
                tcs.tcsid,
                tcs.room_no
            FROM ec2.termcourses_sections tcs
            JOIN ec2.termcourses tc ON tc.tcrid = tcs.tcrid
            JOIN ec2.courses c ON c.crsid = tc.tcrcrsid
            LEFT JOIN ec2.users u ON u.uid = tcs.tcrfacultyid
            WHERE tc.tcrtrmid = :termId
            ORDER BY c.crscode, UPPER(TRIM(tcs.section))
            """, nativeQuery = true)
    List<Object[]> findSectionSlotsWithCourseAndFacultyByTermId(@Param("termId") Long termId);

    /**
     * Availability entries from ec2.termcourseavailablefor for section compatibility checking (Check 1D).
     * Columns: [0]=tcaid, [1]=tcrid, [2]=crscode, [3]=crstitle, [4]=tcabchid, [5]=bchname, [6]=tca_section
     */
    @Query(value = """
            SELECT
                tca.tcaid,
                tc.tcrid,
                c.crscode,
                c.crstitle,
                tca.tcabchid,
                b.bchname,
                UPPER(TRIM(tca.section)) AS tca_section
            FROM ec2.termcourseavailablefor tca
            JOIN ec2.termcourses tc ON tc.tcrid = tca.tcatcrid
            JOIN ec2.courses c ON c.crsid = tc.tcrcrsid
            LEFT JOIN ec2.batches b ON b.bchid = tca.tcabchid
            WHERE tc.tcrtrmid = :termId
            ORDER BY c.crscode, b.bchname, tca.tcaid
            """, nativeQuery = true)
    List<Object[]> findTermCourseAvailabilitySectionsByTermId(@Param("termId") Long termId);

    /**
     * Query 2 (+ sem_no for Check 4):
     * Resolves batch -> scheme_id -> schemecourses -> coursetypes (crscat = 'CORE')
     * joined with termcourses_sections honoring termcourseavailablefor.section ('X' = all sections, else exact match).
     * Columns: [0]=bchid, [1]=bchname, [2]=bchprgid, [3]=prgname, [4]=scheme_id, [5]=splid, [6]=sem_no,
     *          [7]=tcrid, [8]=crsid, [9]=crscode, [10]=crstitle, [11]=ctpid, [12]=ctpcode, [13]=crscat,
     *          [14]=section, [15]=slot
     */
    @Query(value = """
            SELECT DISTINCT
                b.bchid,
                b.bchname,
                b.bchprgid,
                p.prgname,
                b.scheme_id,
                COALESCE(b.splid, 0) AS splid,
                sc.sem_no,
                tc.tcrid,
                c.crsid,
                c.crscode,
                c.crstitle,
                sc.ctpid,
                ct.ctpcode,
                ct.crscat,
                UPPER(TRIM(tcs.section)) AS section,
                tcs.slot
            FROM ec2.termcourseavailablefor tca
            JOIN ec2.termcourses tc
              ON tc.tcrid = tca.tcatcrid
            JOIN ec2.courses c
              ON c.crsid = tc.tcrcrsid
            JOIN ec2.batches b
              ON b.bchid = tca.tcabchid
            JOIN ec2.programs p
              ON p.prgid = b.bchprgid
            JOIN ec2.schemecourses sc
              ON sc.scheme_id = b.scheme_id
             AND sc.crsid = tc.tcrcrsid
             AND (b.splid IS NULL OR sc.splid = 0 OR sc.splid = b.splid)
            JOIN ec2.coursetypes ct
              ON ct.ctpid = sc.ctpid
            JOIN ec2.termcourses_sections tcs
              ON tcs.tcrid = tc.tcrid
             AND (
                   UPPER(TRIM(COALESCE(tca.section, 'X'))) = 'X'
                   OR UPPER(TRIM(tcs.section)) = UPPER(TRIM(tca.section))
                 )
            WHERE tc.tcrtrmid = :termId
              AND tca.tcabchid IS NOT NULL
              AND UPPER(ct.crscat) = 'CORE'
              AND tcs.slot IS NOT NULL
            ORDER BY b.bchid, sc.sem_no, tcs.slot, UPPER(TRIM(tcs.section)), c.crscode
            """, nativeQuery = true)
    List<Object[]> findBatchCoreSectionSlotsForTerm(@Param("termId") Long termId);

    /**
     * Printable Slot-Wise & Batch-Wise schedule rows for a selected term.
     * Faculty is read strictly from termcourses_sections.tcrfacultyid.
     * Columns: [0]=slot, [1]=tcrid, [2]=crscode, [3]=crstitle, [4]=crstype,
     *          [5]=offered_section, [6]=tcrfacultyid, [7]=faculty_name,
     *          [8]=bchid, [9]=bchname, [10]=prgname, [11]=tca_section,
     *          [12]=course_category, [13]=type_code, [14]=sem_no, [15]=tcsid, [16]=room_no
     */
    @Query(value = """
            SELECT
                tcs.slot,
                tc.tcrid,
                c.crscode,
                c.crstitle,
                tc.crstype,
                UPPER(TRIM(tcs.section)) AS offered_section,
                tcs.tcrfacultyid,
                COALESCE(u.ufullname, u.uemail) AS faculty_name,
                b.bchid,
                b.bchname,
                p.prgname,
                UPPER(TRIM(tca.section)) AS tca_section,
                COALESCE(ct.crscat, CASE WHEN tca.tcaelectivetype IS NOT NULL THEN 'ELECTIVE' ELSE tc.crstype END) AS course_category,
                COALESCE(ct.ctpcode, tca.tcaelectivetype) AS type_code,
                sc.sem_no,
                tcs.tcsid,
                tcs.room_no
            FROM ec2.termcourses tc
            JOIN ec2.courses c
              ON c.crsid = tc.tcrcrsid
            LEFT JOIN ec2.termcourses_sections tcs
              ON tcs.tcrid = tc.tcrid
            LEFT JOIN ec2.users u
              ON u.uid = tcs.tcrfacultyid
            LEFT JOIN ec2.termcourseavailablefor tca
              ON tca.tcatcrid = tc.tcrid
             AND (
                   tcs.section IS NULL
                   OR UPPER(TRIM(COALESCE(tca.section, 'X'))) = 'X'
                   OR UPPER(TRIM(tcs.section)) = UPPER(TRIM(tca.section))
                 )
            LEFT JOIN ec2.batches b
              ON b.bchid = tca.tcabchid
            LEFT JOIN ec2.programs p
              ON p.prgid = b.bchprgid
            LEFT JOIN ec2.schemecourses sc
              ON sc.scheme_id = b.scheme_id
             AND sc.crsid = tc.tcrcrsid
             AND (b.splid IS NULL OR sc.splid = 0 OR sc.splid = b.splid)
            LEFT JOIN ec2.coursetypes ct
              ON ct.ctpid = COALESCE(tca.ctpid, sc.ctpid)
            WHERE tc.tcrtrmid = :termId
            ORDER BY tcs.slot NULLS LAST, c.crscode, UPPER(TRIM(tcs.section)), p.prgname, b.bchname
            """, nativeQuery = true)
    List<Object[]> findPrintableSlotScheduleRowsByTermId(@Param("termId") Long termId);
}
