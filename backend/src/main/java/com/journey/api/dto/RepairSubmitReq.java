package com.journey.api.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 修正提交请求，对应契约 {@code RepairSubmitReq}。
 *
 * <p>{@code runId} 必填（int64，≥1），且必须属于路径中的行程；
 * 缺失或格式错误由 Bean Validation 拦成 40001。
 *
 * @param runId 源校验运行 ID
 */
public record RepairSubmitReq(
        @NotNull(message = "runId 必填")
        @Min(value = 1, message = "runId 必须大于等于 1")
        Long runId
) {
}