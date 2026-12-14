package com.journey.infra.entity;

import com.journey.domain.enums.RunStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/**
 * 校验运行实体，对应表 {@code validation_run}。
 *
 * <p>一次任务生成一条运行记录，承载 input_snapshot 与（可空的）评分与状态。
 * 报告只读本表与 {@code validation_finding}，不重算。
 * {@code iterations} 为 TINYINT，显式声明 JdbcType 以通过 {@code ddl-auto=validate}。
 */
@Entity
@Table(name = "validation_run")
public class ValidationRunEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "trip_id", nullable = false)
    private Long tripId;

    @Column(name = "job_id", nullable = false)
    private Long jobId;

    @Column(name = "ruleset_version", nullable = false, length = 16)
    private String rulesetVersion;

    @Column(name = "config_hash", nullable = false, length = 64)
    private String configHash;

    /** 输入快照 JSON：完整 TripInput（trip/days/items）。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "input_snapshot", nullable = false)
    private String inputSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "report_snapshot")
    private String reportSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "datasource_versions")
    private String datasourceVersions;

    /** 可行性评分 0–100；评分接入前为 null。库中为 SMALLINT，显式声明以通过 ddl-auto=validate。 */
    @JdbcTypeCode(SqlTypes.SMALLINT)
    @Column(name = "score")
    private Integer score;

    /** 修正迭代次数，库中为 TINYINT。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "iterations", nullable = false)
    private Integer iterations;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20)
    private RunStatus status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected ValidationRunEntity() {
    }

    public ValidationRunEntity(Long tripId, Long jobId, String rulesetVersion, String configHash,
                               String inputSnapshot, LocalDateTime createdAt) {
        this.tripId = tripId;
        this.jobId = jobId;
        this.rulesetVersion = rulesetVersion;
        this.configHash = configHash;
        this.inputSnapshot = inputSnapshot;
        this.iterations = 0;
        this.createdAt = createdAt;
    }

    public void setReportSnapshot(String reportSnapshot) {
        this.reportSnapshot = reportSnapshot;
    }

    public void setDatasourceVersions(String datasourceVersions) {
        this.datasourceVersions = datasourceVersions;
    }

    public void setScore(Integer score) {
        this.score = score;
    }

    /** 修正迭代轮数（≤3）；普通校验为 0。 */
    public void setIterations(Integer iterations) {
        this.iterations = iterations == null ? 0 : iterations;
    }

    public void setStatus(RunStatus status) {
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public Long getTripId() {
        return tripId;
    }

    public Long getJobId() {
        return jobId;
    }

    public String getRulesetVersion() {
        return rulesetVersion;
    }

    public String getConfigHash() {
        return configHash;
    }

    public String getInputSnapshot() {
        return inputSnapshot;
    }

    public String getReportSnapshot() {
        return reportSnapshot;
    }

    public String getDatasourceVersions() {
        return datasourceVersions;
    }

    public Integer getScore() {
        return score;
    }

    public Integer getIterations() {
        return iterations;
    }

    public RunStatus getStatus() {
        return status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}