package com.journey.api.dto;

import jakarta.validation.Valid;

/**
 * 生成候选的可选请求体，对应契约 {@code GenerateReq}。
 *
 * <p>缺省或字段为空时沿用行程默认偏好。
 */
public record GenerateReq(

        @Valid
        PreferencesOverrideDto preferences
) {
}