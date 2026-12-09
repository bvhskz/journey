package com.journey.domain.enums;

/**
 * 校验判定级别，对应契约 {@code FindingLevel}。
 *
 * <p>unknown 不扣分、不计 pass 且必须带原因码；NA（显示 N-A）表示前置条件不满足，
 * 不参与统计与评分。
 */
public enum FindingLevel {
    PASS,
    WARN,
    FAIL,
    UNKNOWN,
    NA
}
