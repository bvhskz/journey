package com.journey.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * 创建行程请求，对应契约 {@code docs/openapi.yaml#/components/schemas/TripCreateReq}。
 *
 * <p>此处只做单字段格式校验；跨字段业务约束（budgetMin ≤ budgetMax、开始日期窗口）
 * 在 {@code TripAppService} 中判定并抛 42201。
 *
 * <p>{@code pace}、{@code transportMode} 采用契约固定枚举，非法值直接 40001，
 * 避免阶段二的节奏预算 / 交通方式逻辑拿到非法输入。
 */
public record TripCreateReq(

        @NotBlank(message = "目的地不能为空")
        @Size(max = 64, message = "目的地长度不得超过 64")
        String destinationCity,

        @NotNull(message = "开始日期不能为空")
        LocalDate startDate,

        @NotNull(message = "天数不能为空")
        @Min(value = 1, message = "天数最少 1 天")
        @Max(value = 7, message = "天数最多 7 天")
        Integer days,

        @NotBlank(message = "节奏不能为空")
        @Pattern(regexp = "EASY|STANDARD|COMPACT",
                message = "节奏只能是 EASY / STANDARD / COMPACT")
        String pace,

        @NotNull(message = "预算下限不能为空")
        @Min(value = 0, message = "预算下限不得小于 0")
        @Max(value = 5000, message = "预算下限不得超过 5000")
        Integer budgetMin,

        @NotNull(message = "预算上限不能为空")
        @Min(value = 0, message = "预算上限不得小于 0")
        @Max(value = 5000, message = "预算上限不得超过 5000")
        Integer budgetMax,

        @Size(max = 5, message = "偏好标签最多 5 个")
        List<@Size(max = 32, message = "单个标签长度不得超过 32") String> tags,

        @Valid
        OriginDto origin,

        /** 空值允许，由 TripAppService 兜底为 TRANSIT；非空时必须是契约三值之一。 */
        @Pattern(regexp = "WALKING|DRIVING|TRANSIT|",
                message = "交通方式只能是 WALKING / DRIVING / TRANSIT")
        String transportMode
) {
}