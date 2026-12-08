package com.journey.infra.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 行程分天实体，对应表 {@code trip_day}。
 *
 * <p>唯一约束 (trip_id, order_no) 由 V1__init.sql 保证；orderNo 从 1 开始。
 * {@code order_no} 在库中为 TINYINT，显式声明 JdbcType 以通过 {@code ddl-auto=validate}。
 */
@Entity
@Table(name = "trip_day")
public class TripDayEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "trip_id", nullable = false)
    private TripEntity trip;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    /** 当天起始时刻，默认 09:00:00。 */
    @Column(name = "day_start_time", nullable = false)
    private LocalTime dayStartTime;

    /** 天序号，从 1 开始。库中列为 TINYINT。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "order_no", nullable = false)
    private Integer orderNo;

    @OneToMany(mappedBy = "day", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    @OrderBy("orderNo ASC")
    private List<TripItemEntity> items = new ArrayList<>();

    protected TripDayEntity() {
    }

    public TripDayEntity(LocalDate date, LocalTime dayStartTime, Integer orderNo) {
        this.date = date;
        this.dayStartTime = dayStartTime;
        this.orderNo = orderNo;
    }

    public void addItem(TripItemEntity item) {
        item.setDay(this);
        this.items.add(item);
    }

    public Long getId() {
        return id;
    }

    public TripEntity getTrip() {
        return trip;
    }

    public void setTrip(TripEntity trip) {
        this.trip = trip;
    }

    public LocalDate getDate() {
        return date;
    }

    public void setDate(LocalDate date) {
        this.date = date;
    }

    public LocalTime getDayStartTime() {
        return dayStartTime;
    }

    public void setDayStartTime(LocalTime dayStartTime) {
        this.dayStartTime = dayStartTime;
    }

    public Integer getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(Integer orderNo) {
        this.orderNo = orderNo;
    }

    public List<TripItemEntity> getItems() {
        return items;
    }
}