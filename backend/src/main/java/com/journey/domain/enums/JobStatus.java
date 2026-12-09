package com.journey.domain.enums;

/**
 * 校验任务状态，对应契约 {@code JobStatus}。
 *
 * <p>PARTIAL 表示部分阶段失败但仍有有效结果可用；FAILED 不生成报告。
 */
public enum JobStatus {
    QUEUED,
    RUNNING,
    PARTIAL,
    DONE,
    FAILED,
    CANCELLED
}
