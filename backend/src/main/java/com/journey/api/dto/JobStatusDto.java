package com.journey.api.dto;

import com.journey.domain.enums.JobStage;
import com.journey.domain.enums.JobStatus;
import com.journey.domain.enums.JobType;

/**
 * 异步任务状态投影，对应契约 {@code JobStatusDto}。
 *
 * <p>{@code runId} 仅在任务完成后给出，可直接用于 {@code GET /api/trips/{id}/report}；
 * {@code errorCode} 仅在失败时非空。状态与阶段枚举见 {@link JobStatus} / {@link JobStage}。
 */
public record JobStatusDto(
        Long jobId,
        JobType type,
        JobStage stage,
        JobStatus status,
        Integer progress,
        Long runId,
        String resultSummary,
        String errorCode
) {
}
