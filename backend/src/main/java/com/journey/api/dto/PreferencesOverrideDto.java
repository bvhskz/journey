package com.journey.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 已确认偏好的覆盖项，对应契约 {@code PreferencesOverride}。
 *
 * <p>所有字段可为空，缺省字段沿用行程默认值。
 *
 * <p>错误码口径（v3.2）：单字段格式/范围（budget 0–5000、单个 tag ≤32 字）由
 * Bean Validation 返回 40001；tags 数量 &gt;5、budgetMin&gt;budgetMax 等业务约束
 * 由 service 返回 42201。因此 tags 外层不声明 {@code @Size(max=5)}。
 */
public record PreferencesOverrideDto(

        String pace,

        @Min(value = 0, message = "预算下限不得小于 0")
        @Max(value = 5000, message = "预算下限不得超过 5000")
        Integer budgetMin,

        @Min(value = 0, message = "预算上限不得小于 0")
        @Max(value = 5000, message = "预算上限不得超过 5000")
        Integer budgetMax,

        List<@Size(max = 32, message = "单个标签长度不得超过 32") String> tags
) {
}