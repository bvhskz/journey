package com.journey.infra.converter;

import com.journey.domain.enums.RuleCode;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * RuleCode 与库中字符串互转。
 *
 * <p>库中 {@code validation_finding.rule_code} 存契约值（如 {@code "R1.1"}），
 * 而 Java 枚举常量为 {@code R1_1}，故不能用 {@code @Enumerated(STRING)}。
 */
@Converter(autoApply = true)
public class RuleCodeConverter implements AttributeConverter<RuleCode, String> {

    @Override
    public String convertToDatabaseColumn(RuleCode attribute) {
        return attribute == null ? null : attribute.getCode();
    }

    @Override
    public RuleCode convertToEntityAttribute(String dbData) {
        return dbData == null ? null : RuleCode.fromCode(dbData);
    }
}