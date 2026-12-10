package com.journey.infra.entity;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.infra.converter.RuleCodeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 校验发现实体，对应表 {@code validation_finding}。
 *
 * <p>{@code itemDayNo} / {@code itemOrderNo} 构成对外的 itemRef，trip 级规则（如 R4.1）二者为空。
 * {@code evidence} 为 JSON facts。
 *
 * <p>类型对齐说明：{@code rule_code} 存契约值（{@code "R1.1"}）而非枚举名，用
 * {@link RuleCodeConverter} 转换；{@code item_day_no} / {@code item_order_no} / {@code capped}
 * 在库中分别为 TINYINT / TINYINT(1)，{@code penalty} 为 SMALLINT，均显式声明 JdbcType
 * 以通过 {@code ddl-auto=validate}。
 */
@Entity
@Table(name = "validation_finding")
public class ValidationFindingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "run_id", nullable = false)
    private Long runId;

    /** 关联行程项主键；trip 级规则为空。 */
    @Column(name = "item_id")
    private Long itemId;

    /** itemRef 天序号，库中为 TINYINT。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "item_day_no")
    private Integer itemDayNo;

    /** itemRef 当天序号，库中为 TINYINT。 */
    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(name = "item_order_no")
    private Integer itemOrderNo;

    @Convert(converter = RuleCodeConverter.class)
    @Column(name = "rule_code", nullable = false, length = 16)
    private RuleCode ruleCode;

    @Column(name = "rule_version", nullable = false, length = 16)
    private String ruleVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "level", nullable = false, length = 16)
    private FindingLevel level;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", nullable = false)
    private String evidence;

    @Column(name = "suggestion", length = 500)
    private String suggestion;

    /** 原始扣分，库中为 SMALLINT。 */
    @JdbcTypeCode(SqlTypes.SMALLINT)
    @Column(name = "penalty", nullable = false)
    private Integer penalty;

    /**
     * 布尔列，库中为 TINYINT(1)。
     *
     * <p><b>不要加 {@code @JdbcTypeCode(TINYINT)}</b>：MySQL Connector/J 9.x 把
     * {@code TINYINT(1)} 的元数据报告为 {@code BIT}，显式声明 TINYINT 会让
     * {@code ddl-auto=validate} 报 wrong column type。保持默认 Boolean 映射
     * （期望 BIT）才与 JDBC 读数一致，与 {@code trip_item.fixed_booking} 同理。
     */
    @Column(name = "capped", nullable = false)
    private Boolean capped;

    @Column(name = "duration_source", length = 32)
    private String durationSource;

    protected ValidationFindingEntity() {
    }

    public ValidationFindingEntity(Long runId, Long itemId, Integer itemDayNo, Integer itemOrderNo,
                                   RuleCode ruleCode, String ruleVersion, FindingLevel level,
                                   String evidence, String suggestion, Integer penalty,
                                   Boolean capped, String durationSource) {
        this.runId = runId;
        this.itemId = itemId;
        this.itemDayNo = itemDayNo;
        this.itemOrderNo = itemOrderNo;
        this.ruleCode = ruleCode;
        this.ruleVersion = ruleVersion;
        this.level = level;
        this.evidence = evidence;
        this.suggestion = suggestion;
        this.penalty = penalty == null ? 0 : penalty;
        this.capped = Boolean.TRUE.equals(capped);
        this.durationSource = durationSource;
    }

    public Long getId() {
        return id;
    }

    public Long getRunId() {
        return runId;
    }

    public Long getItemId() {
        return itemId;
    }

    public Integer getItemDayNo() {
        return itemDayNo;
    }

    public Integer getItemOrderNo() {
        return itemOrderNo;
    }

    public RuleCode getRuleCode() {
        return ruleCode;
    }

    public String getRuleVersion() {
        return ruleVersion;
    }

    public FindingLevel getLevel() {
        return level;
    }

    public String getEvidence() {
        return evidence;
    }

    public String getSuggestion() {
        return suggestion;
    }

    public Integer getPenalty() {
        return penalty;
    }

    public Boolean getCapped() {
        return capped;
    }

    public String getDurationSource() {
        return durationSource;
    }
}