package com.ecampus.model;

import jakarta.persistence.*;

/**
 * JPA entity mapped to ec2.termcourses_sections.
 * Surrogate PK is tcsid, with UNIQUE (tcrid, section).
 * Uses section = 'X' for unsectioned offerings and 'A', 'B', ... for multi-section offerings.
 */
@Entity
@Table(
        name = "termcourses_sections",
        schema = "ec2",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_termcourses_sections_tcrid_section",
                columnNames = {"tcrid", "section"}
        )
)
public class TermCoursesSections {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "tcsid", nullable = false)
    private Long tcsid;

    @Column(name = "tcrid", nullable = false)
    private Long tcrid;

    @Column(name = "section", length = 2, nullable = false)
    private String section;

    @Column(name = "slot")
    private Long slot;

    @Column(name = "tcrfacultyid")
    private Long tcrfacultyid;

    @Column(name = "room_no", length = 10)
    private String roomNo;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "tcrid", referencedColumnName = "tcrid", insertable = false, updatable = false)
    private TermCourses termCourse;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "tcrfacultyid", referencedColumnName = "uid", insertable = false, updatable = false)
    private Users faculty;

    public Long getTcsid() {
        return tcsid;
    }

    public void setTcsid(Long tcsid) {
        this.tcsid = tcsid;
    }

    public Long getTcrid() {
        return tcrid;
    }

    public void setTcrid(Long tcrid) {
        this.tcrid = tcrid;
    }

    public String getSection() {
        return section;
    }

    public void setSection(String section) {
        this.section = section;
    }

    public Long getSlot() {
        return slot;
    }

    public void setSlot(Long slot) {
        this.slot = slot;
    }

    public Long getTcrfacultyid() {
        return tcrfacultyid;
    }

    public void setTcrfacultyid(Long tcrfacultyid) {
        this.tcrfacultyid = tcrfacultyid;
    }

    public String getRoomNo() {
        return roomNo;
    }

    public void setRoomNo(String roomNo) {
        this.roomNo = roomNo;
    }

    public TermCourses getTermCourse() {
        return termCourse;
    }

    public void setTermCourse(TermCourses termCourse) {
        this.termCourse = termCourse;
    }

    public Users getFaculty() {
        return faculty;
    }

    public void setFaculty(Users faculty) {
        this.faculty = faculty;
    }
}
