package com.journey.infra.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 行程实体，对应表 {@code trip}。
 *
 * <p>字段与《详设工作底稿》§7 一一对应；tags / origin 在库中为 JSON，
 * 此处以原始 JSON 字符串承载，转换在应用层完成，避免实体耦合具体序列化实现。
 *
 * <p>{@code days} 在库中为 TINYINT，Java 侧用 Integer 承载并显式声明
 * {@code @JdbcTypeCode(SqlTypes.TINYINT)}，否则 {@code ddl-auto=validate} 会判定类型不一致。
 */
@Entity
@Table(name = "trip")
public class TripEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "user_id")
    private Long userId;

    /** 目的地城市，MVP 仅支持单城市。 */
    @Column(name = "destination", nullable = false, length = 64)
    private String destination;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    /** 天数，业务约束 1–7。库中列为 TINYINT，显式声明 JdbcType 以通过 ddl-auto=validate。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "days", nullable = false)
    private Integer days;

    /** 节奏：EASY / STANDARD / COMPACT。 */
    @Column(name = "pace", nullable = false, length = 16)
    private String pace;

    @Column(name = "budget_min", nullable = false)
    private Integer budgetMin;

    @Column(name = "budget_max", nullable = false)
    private Integer budgetMax;

    /** 偏好标签数组的 JSON 文本。 */
    @Column(name = "tags", columnDefinition = "json")
    private String tags;

    /** 出发地 JSON：{name,lng,lat}，可空。 */
    @Column(name = "origin", columnDefinition = "json")
    private String origin;

    /** 交通方式：WALKING / DRIVING / TRANSIT，默认 TRANSIT。 */
    @Column(name = "transport_mode", nullable = false, length = 16)
    private String transportMode;

    /** 行程状态：DRAFT / READY / VALIDATED，创建时为 DRAFT。 */
    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @OneToMany(mappedBy = "trip", cascade = CascadeType.ALL, orphanRemoval = true,
            fetch = FetchType.LAZY)
    @OrderBy("orderNo ASC")
    private List<TripDayEntity> dayPlans = new ArrayList<>();

    public TripEntity() {
    }

    public void addDayPlan(TripDayEntity day) {
        day.setTrip(this);
        this.dayPlans.add(day);
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getDestination() {
        return destination;
    }

    public void setDestination(String destination) {
        this.destination = destination;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    public Integer getDays() {
        return days;
    }

    public void setDays(Integer days) {
        this.days = days;
    }

    public String getPace() {
        return pace;
    }

    public void setPace(String pace) {
        this.pace = pace;
    }

    public Integer getBudgetMin() {
        return budgetMin;
    }

    public void setBudgetMin(Integer budgetMin) {
        this.budgetMin = budgetMin;
    }

    public Integer getBudgetMax() {
        return budgetMax;
    }

    public void setBudgetMax(Integer budgetMax) {
        this.budgetMax = budgetMax;
    }

    public String getTags() {
        return tags;
    }

    public void setTags(String tags) {
        this.tags = tags;
    }

    public String getOrigin() {
        return origin;
    }

    public void setOrigin(String origin) {
        this.origin = origin;
    }

    public String getTransportMode() {
        return transportMode;
    }

    public void setTransportMode(String transportMode) {
        this.transportMode = transportMode;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public List<TripDayEntity> getDayPlans() {
        return dayPlans;
    }
}