package com.journey.api.dto;

/**
 * 异步任务受理结果，对应契约 {@code JobAccepted}。
 */
public record JobAcceptedDto(
        Long jobId
) {
}
