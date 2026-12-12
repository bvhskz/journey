package com.journey.domain.validation.data;

import com.journey.domain.enums.UnknownReason;

/**
 * 一段通勤的调度结果。
 *
 * <p>{@code minutes != null} 表示路径可用；{@code minutes == null} 表示路径失败。
 * 失败原因可为空：阶段二 fixture 缺 leg 属于「本地路径不可用」，规则记
 * {@code reason=PATH_FAILED}；联网适配器失败必须带 {@link UnknownReason}，
 * 规则写 {@code evidence.unknownReason}。
 */
public record CommuteOutcome(
        Integer minutes,
        UnknownReason failure
) {

    public static CommuteOutcome ok(int minutes) {
        return new CommuteOutcome(minutes, null);
    }

    public static CommuteOutcome failed(UnknownReason failure) {
        return new CommuteOutcome(null, failure);
    }

    public boolean failed() {
        return minutes == null;
    }
}
