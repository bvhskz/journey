package com.journey.infra.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * 行程项实体，对应表 {@code trip_item}。
 *
 * <p>本阶段（M1/M2 最小链路）只承载用户录入与回显所需字段；
 * 调度计算结果（earliest/computed 时刻、commuteMin 等）由阶段二 M3 写入，故均可空。
 *
 * <p>{@code order_no} 在库中为 TINYINT，显式声明 JdbcType 以通过 {@code ddl-auto=validate}。
 */
@Entity
@Table(name = "trip_item")
public class TripItemEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "day_id", nullable = false)
    private TripDayEntity day;

    /** 当天序号，从 1 开始。库中列为 TINYINT。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "order_no", nullable = false)
    private Integer orderNo;

    @Column(name = "amap_poi_id", length = 64)
    private String amapPoiId;

    @Column(name = "poi_name_snapshot", nullable = false, length = 128)
    private String poiNameSnapshot;

    @Column(name = "lng_snapshot", precision = 10, scale = 6)
    private BigDecimal lngSnapshot;

    @Column(name = "lat_snapshot", precision = 10, scale = 6)
    private BigDecimal latSnapshot;

    @Column(name = "category_rule_id")
    private Long categoryRuleId;

    @Column(name = "duration_min", nullable = false)
    private Integer durationMin;

    /** 时长来源：poi_category_rule@v1 / fallback_rule。 */
    @Column(name = "duration_source", nullable = false, length = 32)
    private String durationSource;

    /** 环境：INDOOR / OUTDOOR / UNKNOWN。 */
    @Column(name = "environment", nullable = false, length = 16)
    private String environment;

    @Column(name = "environment_source", length = 32)
    private String environmentSource;

    @Column(name = "requested_start_time")
    private LocalTime requestedStartTime;

    @Column(name = "earliest_start_time")
    private LocalTime earliestStartTime;

    @Column(name = "computed_start_time")
    private LocalTime computedStartTime;

    @Column(name = "computed_end_time")
    private LocalTime computedEndTime;

    @Column(name = "commute_min")
    private Integer commuteMin;

    /** 项目间缓冲（分钟），默认 10。 */
    @Column(name = "buffer_min", nullable = false)
    private Integer bufferMin;

    @Column(name = "declared_commute_min")
    private Integer declaredCommuteMin;

    @Column(name = "transport_mode", length = 16)
    private String transportMode;

    /** 开放时段快照 JSON。 */
    @Column(name = "open_period_snapshot", columnDefinition = "json")
    private String openPeriodSnapshot;

    @Column(name = "poi_source", length = 32)
    private String poiSource;

    @Column(name = "poi_fetched_at")
    private LocalDateTime poiFetchedAt;

    /** 固定预约项，不可移动或删除。 */
    @Column(name = "fixed_booking", nullable = false)
    private Boolean fixedBooking;

    /** 必去项，修正时不可删除。 */
    @Column(name = "must_visit", nullable = false)
    private Boolean mustVisit;

    @Column(name = "ruleset_version", nullable = false, length = 16)
    private String rulesetVersion;

    protected TripItemEntity() {
    }

    public TripItemEntity(String poiNameSnapshot, Integer orderNo, Integer durationMin,
                          String durationSource, String environment, String rulesetVersion) {
        this.poiNameSnapshot = poiNameSnapshot;
        this.orderNo = orderNo;
        this.durationMin = durationMin;
        this.durationSource = durationSource;
        this.environment = environment;
        this.rulesetVersion = rulesetVersion;
        this.bufferMin = 10;
        this.fixedBooking = Boolean.FALSE;
        this.mustVisit = Boolean.FALSE;
    }

    public Long getId() {
        return id;
    }

    public TripDayEntity getDay() {
        return day;
    }

    public void setDay(TripDayEntity day) {
        this.day = day;
    }

    public Integer getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(Integer orderNo) {
        this.orderNo = orderNo;
    }

    public String getAmapPoiId() {
        return amapPoiId;
    }

    public void setAmapPoiId(String amapPoiId) {
        this.amapPoiId = amapPoiId;
    }

    public String getPoiNameSnapshot() {
        return poiNameSnapshot;
    }

    public void setPoiNameSnapshot(String poiNameSnapshot) {
        this.poiNameSnapshot = poiNameSnapshot;
    }

    public BigDecimal getLngSnapshot() {
        return lngSnapshot;
    }

    public void setLngSnapshot(BigDecimal lngSnapshot) {
        this.lngSnapshot = lngSnapshot;
    }

    public BigDecimal getLatSnapshot() {
        return latSnapshot;
    }

    public void setLatSnapshot(BigDecimal latSnapshot) {
        this.latSnapshot = latSnapshot;
    }

    public Long getCategoryRuleId() {
        return categoryRuleId;
    }

    public void setCategoryRuleId(Long categoryRuleId) {
        this.categoryRuleId = categoryRuleId;
    }

    public Integer getDurationMin() {
        return durationMin;
    }

    public void setDurationMin(Integer durationMin) {
        this.durationMin = durationMin;
    }

    public String getDurationSource() {
        return durationSource;
    }

    public void setDurationSource(String durationSource) {
        this.durationSource = durationSource;
    }

    public String getEnvironment() {
        return environment;
    }

    public void setEnvironment(String environment) {
        this.environment = environment;
    }

    public String getEnvironmentSource() {
        return environmentSource;
    }

    public void setEnvironmentSource(String environmentSource) {
        this.environmentSource = environmentSource;
    }

    public LocalTime getRequestedStartTime() {
        return requestedStartTime;
    }

    public void setRequestedStartTime(LocalTime requestedStartTime) {
        this.requestedStartTime = requestedStartTime;
    }

    public LocalTime getEarliestStartTime() {
        return earliestStartTime;
    }

    public void setEarliestStartTime(LocalTime earliestStartTime) {
        this.earliestStartTime = earliestStartTime;
    }

    public LocalTime getComputedStartTime() {
        return computedStartTime;
    }

    public void setComputedStartTime(LocalTime computedStartTime) {
        this.computedStartTime = computedStartTime;
    }

    public LocalTime getComputedEndTime() {
        return computedEndTime;
    }

    public void setComputedEndTime(LocalTime computedEndTime) {
        this.computedEndTime = computedEndTime;
    }

    public Integer getCommuteMin() {
        return commuteMin;
    }

    public void setCommuteMin(Integer commuteMin) {
        this.commuteMin = commuteMin;
    }

    public Integer getBufferMin() {
        return bufferMin;
    }

    public void setBufferMin(Integer bufferMin) {
        this.bufferMin = bufferMin;
    }

    public Integer getDeclaredCommuteMin() {
        return declaredCommuteMin;
    }

    public void setDeclaredCommuteMin(Integer declaredCommuteMin) {
        this.declaredCommuteMin = declaredCommuteMin;
    }

    public String getTransportMode() {
        return transportMode;
    }

    public void setTransportMode(String transportMode) {
        this.transportMode = transportMode;
    }

    public String getOpenPeriodSnapshot() {
        return openPeriodSnapshot;
    }

    public void setOpenPeriodSnapshot(String openPeriodSnapshot) {
        this.openPeriodSnapshot = openPeriodSnapshot;
    }

    public String getPoiSource() {
        return poiSource;
    }

    public void setPoiSource(String poiSource) {
        this.poiSource = poiSource;
    }

    public LocalDateTime getPoiFetchedAt() {
        return poiFetchedAt;
    }

    public void setPoiFetchedAt(LocalDateTime poiFetchedAt) {
        this.poiFetchedAt = poiFetchedAt;
    }

    public Boolean getFixedBooking() {
        return fixedBooking;
    }

    public void setFixedBooking(Boolean fixedBooking) {
        this.fixedBooking = fixedBooking;
    }

    public Boolean getMustVisit() {
        return mustVisit;
    }

    public void setMustVisit(Boolean mustVisit) {
        this.mustVisit = mustVisit;
    }

    public String getRulesetVersion() {
        return rulesetVersion;
    }

    public void setRulesetVersion(String rulesetVersion) {
        this.rulesetVersion = rulesetVersion;
    }
}