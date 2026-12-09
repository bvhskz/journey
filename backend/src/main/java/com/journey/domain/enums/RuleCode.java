package com.journey.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 规则码，对应契约 {@code RuleCode}。
 *
 * <p>Java 枚举常量不能含点号，因此常量名用下划线（{@code R1_1}），
 * 对外序列化统一走 {@link #getCode()} 的契约值（如 {@code "R1.1"}）。
 */
public enum RuleCode {

    R1_1("R1.1"),
    R1_2("R1.2"),
    R2_1("R2.1"),
    R2_2("R2.2"),
    R2_3("R2.3"),
    R2_4("R2.4"),
    R3_1("R3.1"),
    R3_2("R3.2"),
    R4_1("R4.1"),
    R4_2("R4.2"),
    W1("W1"),
    UNKNOWN_CATEGORY("UNKNOWN_CATEGORY"),
    MISSING_ORIGIN("MISSING_ORIGIN"),
    MISSING_MEAL("MISSING_MEAL");

    private final String code;

    RuleCode(String code) {
        this.code = code;
    }

    @JsonValue
    public String getCode() {
        return code;
    }

    @JsonCreator
    public static RuleCode fromCode(String code) {
        for (RuleCode value : values()) {
            if (value.code.equals(code)) {
                return value;
            }
        }
        throw new IllegalArgumentException("未知规则码: " + code);
    }
}
