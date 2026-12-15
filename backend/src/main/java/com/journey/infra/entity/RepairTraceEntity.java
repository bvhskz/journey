package com.journey.infra.entity;

import com.journey.domain.enums.ActionCode;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 修正轨迹实体，对应表 {@code repair_trace}。
 *
 * <p>每轮修正（含被回滚/拒绝的轮次）写一行；{@code accepted=false} 表示该轮动作被
 * 收敛护栏回滚，或只是降级建议（ActionCode 3/6/7 不自动执行）。
 *
 * <p><b>targetItem 用坐标列而不是 target_item_id</b>：修正完成后会新建 run，
 * 旧 trip_item 可能被替换或删除；契约的 {@code targetItem{dayNo,orderNo}} 是
 * 「修正前坐标」，必须由 {@code target_day_no}/{@code target_order_no} 直接提供，
 * 不能 join 当前 {@code trip_item} 反查。
 *
 * <p>{@code stateHash} 只作护栏内部使用，<b>不暴露到报告契约</b>。
 */
@Entity
@Table(name = "repair_trace")
public class RepairTraceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "run_id", nullable = false)
    private Long runId;

    /** 轮次 1–3。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "iteration", nullable = false)
    private Integer iteration;

    @Enumerated(EnumType.STRING)
    @Column(name = "action_code", nullable = false, length = 32)
    private ActionCode actionCode;

    /** 目标项主键；无具体项（trip 级建议）时为 null。 */
    @Column(name = "target_item_id")
    private Long targetItemId;

    /** 目标项所在天（修正前坐标）。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "target_day_no")
    private Integer targetDayNo;

    /** 目标项当天序号（修正前坐标）。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "target_order_no")
    private Integer targetOrderNo;

    /** 状态哈希，护栏内部使用，不进报告。 */
    @Column(name = "state_hash", length = 64)
    private String stateHash;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "fail_count_before")
    private Integer failCountBefore;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "fail_count_after")
    private Integer failCountAfter;

    @Column(name = "weighted_penalty_before", precision = 10, scale = 4)
    private BigDecimal weightedPenaltyBefore;

    @Column(name = "weighted_penalty_after", precision = 10, scale = 4)
    private BigDecimal weightedPenaltyAfter;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "score_before")
    private Integer scoreBefore;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "score_after")
    private Integer scoreAfter;

    /** false = 回滚或降级建议（不写 accepted=true）。 */
    @Column(name = "accepted", nullable = false)
    private Boolean accepted;

    /** 动作说明 / 未接受原因（≤500）。 */
    @Column(name = "reason", length = 500)
    private String reason;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected RepairTraceEntity() {
    }

    public RepairTraceEntity(Long runId, Integer iteration, ActionCode actionCode,
                             Long targetItemId, Integer targetDayNo, Integer targetOrderNo,
                             String stateHash,
                             Integer failCountBefore, Integer failCountAfter,
                             BigDecimal weightedPenaltyBefore, BigDecimal weightedPenaltyAfter,
                             Integer scoreBefore, Integer scoreAfter,
                             Boolean accepted, String reason,
                             LocalDateTime createdAt) {
        this.runId = runId;
        this.iteration = iteration;
        this.actionCode = actionCode;
        this.targetItemId = targetItemId;
        this.targetDayNo = targetDayNo;
        this.targetOrderNo = targetOrderNo;
        this.stateHash = stateHash;
        this.failCountBefore = failCountBefore;
        this.failCountAfter = failCountAfter;
        this.weightedPenaltyBefore = weightedPenaltyBefore;
        this.weightedPenaltyAfter = weightedPenaltyAfter;
        this.scoreBefore = scoreBefore;
        this.scoreAfter = scoreAfter;
        this.accepted = accepted == null ? Boolean.FALSE : accepted;
        this.reason = reason;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public Long getRunId() {
        return runId;
    }

    public Integer getIteration() {
        return iteration;
    }

    public ActionCode getActionCode() {
        return actionCode;
    }

    public Long getTargetItemId() {
        return targetItemId;
    }

    public Integer getTargetDayNo() {
        return targetDayNo;
    }

    public Integer getTargetOrderNo() {
        return targetOrderNo;
    }

    public String getStateHash() {
        return stateHash;
    }

    public Integer getFailCountBefore() {
        return failCountBefore;
    }

    public Integer getFailCountAfter() {
        return failCountAfter;
    }

    public BigDecimal getWeightedPenaltyBefore() {
        return weightedPenaltyBefore;
    }

    public BigDecimal getWeightedPenaltyAfter() {
        return weightedPenaltyAfter;
    }

    public Integer getScoreBefore() {
        return scoreBefore;
    }

    public Integer getScoreAfter() {
        return scoreAfter;
    }

    public Boolean getAccepted() {
        return accepted;
    }

    public String getReason() {
        return reason;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}