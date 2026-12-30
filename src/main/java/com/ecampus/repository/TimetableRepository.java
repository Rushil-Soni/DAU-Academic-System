package com.ecampus.repository;

import com.ecampus.model.Timetable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface TimetableRepository extends JpaRepository<Timetable, Long> {

    List<Timetable> findByTrmidOrderByDayOfWeekAscStartTimeAsc(Long trmid);

    /**
     * Distinct non-null slots assigned to courses in ec2.termcourses_sections for this term.
     */
    @Query(value = """
            SELECT DISTINCT tcs.slot
            FROM ec2.termcourses_sections tcs
            JOIN ec2.termcourses tc ON tc.tcrid = tcs.tcrid
            WHERE tc.tcrtrmid = :termId
              AND tcs.slot IS NOT NULL
            ORDER BY tcs.slot
            """, nativeQuery = true)
    List<Long> findAssignedSlotsInTermCoursesSections(@Param("termId") Long termId);

    /**
     * Batches associated with term courses via ec2.termcourseavailablefor for optional grid filtering.
     * Columns: [0]=bchid, [1]=bchname, [2]=prgname
     */
    @Query(value = """
            SELECT DISTINCT
                b.bchid,
                b.bchname,
                p.prgname
            FROM ec2.termcourseavailablefor tca
            JOIN ec2.termcourses tc ON tc.tcrid = tca.tcatcrid
            JOIN ec2.batches b ON b.bchid = tca.tcabchid
            JOIN ec2.programs p ON p.prgid = b.bchprgid
            WHERE tc.tcrtrmid = :termId
              AND tca.tcabchid IS NOT NULL
            ORDER BY p.prgname, b.bchname
            """, nativeQuery = true)
    List<Object[]> findAvailableBatchesForTerm(@Param("termId") Long termId);

    /**
     * Fetches slotted course-sections enriched with faculty, room & batch availability for populating timetable cells.
     * Faculty is read strictly from ec2.termcourses_sections.tcrfacultyid.
     * Columns: [0]=slot, [1]=tcrid, [2]=crscode, [3]=crstitle, [4]=offered_section,
     *          [5]=tcrfacultyid, [6]=faculty_name, [7]=bchid, [8]=bchname, [9]=prgname,
     *          [10]=tca_section, [11]=room_no
     */
    @Query(value = """
            SELECT
                tcs.slot,
                tc.tcrid,
                c.crscode,
                c.crstitle,
                UPPER(TRIM(tcs.section)) AS offered_section,
                tcs.tcrfacultyid,
                COALESCE(u.ufullname, u.uemail) AS faculty_name,
                b.bchid,
                b.bchname,
                p.prgname,
                UPPER(TRIM(tca.section)) AS tca_section,
                tcs.room_no
            FROM ec2.termcourses_sections tcs
            JOIN ec2.termcourses tc
              ON tc.tcrid = tcs.tcrid
            JOIN ec2.courses c
              ON c.crsid = tc.tcrcrsid
            LEFT JOIN ec2.users u
              ON u.uid = tcs.tcrfacultyid
            LEFT JOIN ec2.termcourseavailablefor tca
              ON tca.tcatcrid = tc.tcrid
             AND (
                   UPPER(TRIM(COALESCE(tca.section, 'X'))) = 'X'
                   OR UPPER(TRIM(tcs.section)) = UPPER(TRIM(tca.section))
                 )
            LEFT JOIN ec2.batches b
              ON b.bchid = tca.tcabchid
            LEFT JOIN ec2.programs p
              ON p.prgid = b.bchprgid
            WHERE tc.tcrtrmid = :termId
              AND tcs.slot IS NOT NULL
            ORDER BY tcs.slot, c.crscode, UPPER(TRIM(tcs.section)), p.prgname, b.bchname
            """, nativeQuery = true)
    List<Object[]> findSlottedCourseOfferingsForTerm(@Param("termId") Long termId);
}
