package com.ecampus.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.ecampus.model.*;

@Repository
public interface CoursePreferencesRepository extends JpaRepository<CoursePreferences, Long> {

    @Modifying
    @Transactional
    @Query(value = "DELETE FROM ec2.coursepreferences crspref WHERE crspref.SID = :sid", nativeQuery = true)
    int deleteBySid(@Param("sid") Long sid);

    @Query(value = "SELECT COALESCE(MAX(crspref.cp_id), 0) FROM ec2.coursepreferences crspref", nativeQuery = true)
    Long findMaxId();

    @Query(value = "SELECT * FROM ec2.coursepreferences crspref WHERE crspref.SID = :sid", nativeQuery = true)
    List<CoursePreferences> getBySid(@Param("sid") Long sid);

    @Query(value = "SELECT st.stdinstid, cp.slot, crs.crscode, cp.pref_index FROM ec2.students st RIGHT JOIN ec2.coursepreferences cp ON st.stdid = cp.sid LEFT JOIN ec2.termcourses tc ON cp.tcrid = tc.tcrid LEFT JOIN ec2.courses crs ON tc.tcrcrsid = crs.crsid", nativeQuery = true)
    List<Object[]> getCrsPrefForElectiveRegistration();

    @Query(value = """
        SELECT cp.*
        FROM ec2.coursepreferences cp
        JOIN ec2.students s ON s.stdid = cp.sid
        JOIN ec2.termcourses tc ON tc.tcrid = cp.tcrid
        WHERE s.stdbchid = :batchId
          AND s.stdrowstate > 0
          AND tc.tcrtrmid = :termId
          AND tc.tcrrowstate > 0
        ORDER BY cp.sid ASC, cp.slot ASC, cp.pref_index ASC, cp.cp_id ASC
        """, nativeQuery = true)
    List<CoursePreferences> findByBatchIdAndTermId(
            @Param("batchId") Long batchId,
            @Param("termId") Long termId);

    @Query(value = """
        SELECT cp.*
        FROM ec2.coursepreferences cp
        JOIN ec2.termcourses tc ON tc.tcrid = cp.tcrid
        WHERE cp.sid = :sid
          AND tc.tcrtrmid = :termId
          AND tc.tcrrowstate > 0
        ORDER BY cp.slot ASC, cp.pref_index ASC, cp.cp_id ASC
        """, nativeQuery = true)
    List<CoursePreferences> getBySidAndTermId(
            @Param("sid") Long sid,
            @Param("termId") Long termId);

    @Query(value = """
        SELECT st.stdinstid, cp.slot, crs.crscode, cp.pref_index
        FROM ec2.coursepreferences cp
        JOIN ec2.students st ON st.stdid = cp.sid
        JOIN ec2.termcourses tc ON cp.tcrid = tc.tcrid
        JOIN ec2.courses crs ON tc.tcrcrsid = crs.crsid
        WHERE st.stdbchid = :batchId
          AND st.stdrowstate > 0
          AND tc.tcrtrmid = :termId
          AND tc.tcrrowstate > 0
        ORDER BY st.stdinstid ASC, cp.slot ASC, cp.pref_index ASC
        """, nativeQuery = true)
    List<Object[]> getCrsPrefForBatchAndTerm(
            @Param("batchId") Long batchId,
            @Param("termId") Long termId);

}
