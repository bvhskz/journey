package com.journey.api.dto;

import java.util.List;

/**
 * 偏好解析结果，对应契约 {@code PreferencesParseResult}。
 *
 * <p>{@code degraded=true} 时 {@code pace} / {@code budgetMin} / {@code budgetMax} 均为 null、
 * {@code tags} 为空列表，由用户手动选择；<b>不返回 5xx</b>。
 *
 * @param pace      节奏；未解析或降级时为 null
 * @param budgetMin 预算下限；未解析时为 null
 * @param budgetMax 预算上限；未解析时为 null
 * @param tags      偏好标签，最多 5 个
 * @param degraded  大模型不可用或输出不合法时为 true
 */
public record PreferencesParseResultDto(
        String pace,
        Integer budgetMin,
        Integer budgetMax,
        List<String> tags,
        boolean degraded
) {

    public PreferencesParseResultDto {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /** 降级结果：全部为空，供用户手动选择。 */
    public static PreferencesParseResultDto ofDegraded() {
        return new PreferencesParseResultDto(null, null, null, List.of(), true);
    }

    /** 解析为空结果（LLM 可用但没解析出内容）。 */
    public static PreferencesParseResultDto ofEmpty() {
        return new PreferencesParseResultDto(null, null, null, List.of(), false);
    }
}