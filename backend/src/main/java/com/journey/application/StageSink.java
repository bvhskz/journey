package com.journey.application;

import com.journey.domain.enums.JobStage;

/**
 * 校验阶段推进回调，由 {@code ValidationJobRunner} 提供、编排器按真实步骤调用。
 *
 * <p>阶段枚举保持 DATA / LOCAL / NETWORK / DONE 四值；界面五节点由
 * {@code status} / {@code stage} / {@code progress} 推导，不扩展枚举。
 *
 * <p>实现方需保证：回调立即落库（独立事务），使轮询能观测到中间状态。
 */
@FunctionalInterface
public interface StageSink {

    /**
     * 推进到指定阶段与进度。
     *
     * @param stage    目标阶段
     * @param progress 进度百分比 0–100
     */
    void advance(JobStage stage, int progress);

    /** 无操作实现，供单测与无需阶段上报的场景使用。 */
    StageSink NOOP = (stage, progress) -> {
    };
}