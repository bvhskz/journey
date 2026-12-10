package com.journey.infra.entity;

import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;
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
 * 校验任务实体，对应表 {@code validation_job}。
 *
 * <p>状态机见 {@link JobStatus}，阶段见 {@link JobStage}。{@code inputHash} 用于 10 秒幂等复用；
 * {@code errorCode} 仅在 FAILED 时非空。{@code progress} 为 TINYINT，显式声明 JdbcType
 * 以通过 {@code ddl-auto=validate}。
 */
@Entity
@Table(name = "validation_job")
public class ValidationJobEntity {

    public static final String RULESET_VERSION = "1.0.0";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "trip_id", nullable = false)
    private Long tripId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 16)
    private JobType type;

    @Enumerated(EnumType.STRING)
    @Column(name = "stage", nullable = false, length = 16)
    private JobStage stage;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private JobStatus status;

    /** 进度百分比 0–100，库中为 TINYINT。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "progress", nullable = false)
    private Integer progress;

    /** 入参哈希（幂等），SHA-256 十六进制。 */
    @Column(name = "input_hash", length = 64)
    private String inputHash;

    @Column(name = "error_code", length = 32)
    private String errorCode;

    @Column(name = "ruleset_version", nullable = false, length = 16)
    private String rulesetVersion;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    protected ValidationJobEntity() {
    }

    public ValidationJobEntity(Long tripId, JobType type, String inputHash, LocalDateTime createdAt) {
        this.tripId = tripId;
        this.type = type;
        this.stage = JobStage.DATA;
        this.status = JobStatus.QUEUED;
        this.progress = 0;
        this.inputHash = inputHash;
        this.rulesetVersion = RULESET_VERSION;
        this.createdAt = createdAt;
    }

    /** 进入运行态：QUEUED → RUNNING。 */
    public void markRunning(JobStage stage, int progress) {
        this.status = JobStatus.RUNNING;
        this.stage = stage;
        this.progress = progress;
    }

    /** 推进阶段与进度，保持 RUNNING。 */
    public void advance(JobStage stage, int progress) {
        this.stage = stage;
        this.progress = Math.max(this.progress == null ? 0 : this.progress, progress);
    }

    /** 正常完成：→ DONE，阶段推进到 DONE，进度 100。 */
    public void markDone(LocalDateTime finishedAt) {
        this.status = JobStatus.DONE;
        this.stage = JobStage.DONE;
        this.progress = 100;
        this.finishedAt = finishedAt;
    }

    /** 部分可用：→ PARTIAL，保留已有结果。 */
    public void markPartial(LocalDateTime finishedAt) {
        this.status = JobStatus.PARTIAL;
        this.progress = 100;
        this.finishedAt = finishedAt;
    }

    /** 失败：→ FAILED，记录错误码，不生成报告。 */
    public void markFailed(String errorCode, LocalDateTime finishedAt) {
        this.status = JobStatus.FAILED;
        this.errorCode = errorCode;
        this.finishedAt = finishedAt;
    }

    /** 取消：→ CANCELLED。 */
    public void markCancelled(LocalDateTime finishedAt) {
        this.status = JobStatus.CANCELLED;
        this.finishedAt = finishedAt;
    }

    /** 是否处于可被新任务取代的终态。 */
    public boolean isFinished() {
        return status == JobStatus.DONE
                || status == JobStatus.PARTIAL
                || status == JobStatus.FAILED
                || status == JobStatus.CANCELLED;
    }

    public Long getId() {
        return id;
    }

    public Long getTripId() {
        return tripId;
    }

    public JobType getType() {
        return type;
    }

    public JobStage getStage() {
        return stage;
    }

    public JobStatus getStatus() {
        return status;
    }

    public Integer getProgress() {
        return progress;
    }

    public String getInputHash() {
        return inputHash;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getRulesetVersion() {
        return rulesetVersion;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getFinishedAt() {
        return finishedAt;
    }
}