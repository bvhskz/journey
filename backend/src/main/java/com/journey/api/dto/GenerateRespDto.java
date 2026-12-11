package com.journey.api.dto;

import java.util.List;

/**
 * 生成结果，对应契约 {@code GenerateResp}。
 *
 * @param preferences 本次生成实际采用的偏好（请求覆盖 + 行程默认值合并后）
 * @param candidates  按 dayNo/orderNo 排序的候选；每天最多 10 项，总计最多 70
 * @param degraded    大模型不可用或超时（30 秒）时为 true，返回模板候选
 */
public record GenerateRespDto(
        PreferencesDto preferences,
        List<CandidateItemDto> candidates,
        boolean degraded
) {

    public GenerateRespDto {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }
}