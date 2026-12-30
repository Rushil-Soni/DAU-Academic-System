package com.ecampus.model;

import jakarta.persistence.*;
import java.time.LocalTime;

/**
 * JPA entity mapped to ec2.timetable.
 * Defines weekly (day_of_week, start_time, end_time) time blocks for each slot in a term.
 * day_of_week uses 1 = Monday .. 7 = Sunday.
 */
@Entity
@Table(name = "timetable", schema = "ec2")
public class Timetable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "tt_id")
    private Long ttId;

    @Column(name = "trmid", nullable = false)
    private Long trmid;

    @Column(name = "day_of_week", nullable = false)
    private Short dayOfWeek;

    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;

    @Column(name = "end_time", nullable = false)
    private LocalTime endTime;

    @Column(name = "slot", nullable = false)
    private Long slot;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "trmid", referencedColumnName = "trmid", insertable = false, updatable = false)
    private Terms term;

    public Long getTtId() {
        return ttId;
    }

    public void setTtId(Long ttId) {
        this.ttId = ttId;
    }

    public Long getTrmid() {
        return trmid;
    }

    public void setTrmid(Long trmid) {
        this.trmid = trmid;
    }

    public Short getDayOfWeek() {
        return dayOfWeek;
    }

    public void setDayOfWeek(Short dayOfWeek) {
        this.dayOfWeek = dayOfWeek;
    }

    public LocalTime getStartTime() {
        return startTime;
    }

    public void setStartTime(LocalTime startTime) {
        this.startTime = startTime;
    }

    public LocalTime getEndTime() {
        return endTime;
    }

    public void setEndTime(LocalTime endTime) {
        this.endTime = endTime;
    }

    public Long getSlot() {
        return slot;
    }

    public void setSlot(Long slot) {
        this.slot = slot;
    }

    public Terms getTerm() {
        return term;
    }

    public void setTerm(Terms term) {
        this.term = term;
    }
}
