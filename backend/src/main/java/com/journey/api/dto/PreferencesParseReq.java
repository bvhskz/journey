package com.journey.api.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 自然语言偏好解析请求，对应契约 {@code PreferencesParseReq}。
 */
public record PreferencesParseReq(

        @NotBlank(message = "偏好描述不能为空")
        String text
) {
}