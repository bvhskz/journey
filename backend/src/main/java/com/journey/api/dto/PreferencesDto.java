package com.journey.api.dto;

/**
 * 完整偏好，对应契约 {@code Preferences}。
 *
 * <p>{@code POST /generate} 的响应中，这里是「请求覆盖项与行程默认值合并后」的实际取值。
 * 四项均非空。
 */
public record PreferencesDto(
        String pace,
        Integer budgetMin,
        Integer budgetMax,
        java.util.List<String> tags
) {
}