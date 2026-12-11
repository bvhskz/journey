package com.journey.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 已确认偏好的覆盖项，对应契约 {@code PreferencesOverride}。
 *
 * <p>所有字段可为空，缺省字段沿用行程默认值。
 */
public record PreferencesOverrideDto(

        String pace,

        @Min(value = 0, message = "预算下限不得小于 0")
        @Max(value = 5000, message = "预算下限不得超过 5000")
        Integer budgetMin,

        @Min(value = 0, message = "预算上限不得小于 0")
        @Max(value = 5000, message = "预算上限不得超过 5000")
        Integer budgetMax,

        @Size(max = 5, message = "偏好标签最多 5 个")
        List<@Size(max = 32, message = "单个标签长度不得超过 32") String> tags
) {
}