package com.journey.domain.enums;

/**
 * 校验任务阶段，对应契约 {@code JobStage}。
 *
 * <p>顺序固定为 DATA → LOCAL → NETWORK → DONE；阶段二只实现 LOCAL 规则，
 * DATA/NETWORK 阶段仍按状态机流转。
 */
public enum JobStage {
    DATA,
    LOCAL,
    NETWORK,
    DONE
}
